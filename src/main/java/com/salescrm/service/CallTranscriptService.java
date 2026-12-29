package com.salescrm.service;

import com.salescrm.service.client.GroqClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/**
 * Writes down what was said in recorded calls, in English. Works by itself in the background, one call a minute, and only
 * reads the calls: saving or showing a call never waits for it. Does nothing until Groq has a key.
 */
@Service
public class CallTranscriptService {

    private static final Logger LOG = LoggerFactory.getLogger(CallTranscriptService.class);
    private static final int MAX_TRIES = 4;
    /** Database connections that reading the texts may use at once; the rest stay free for everything else. */
    private static final int MAX_READERS = 4;
    /** What the free plan takes at once: half an hour of audio, 25 MB. A longer call would be refused again and again. */
    private static final int MAX_SECONDS = 1800;
    private static final long MAX_BYTES = 25L * 1024 * 1024;

    /** One call: when it ended, who called and what was said, in English. */
    public record CallText(Long callId, Instant endedAt, String agentName, String text) {}

    /** waiting: a call of the last minutes gets its text soon. */
    public record CallTexts(List<CallText> texts, boolean waiting) {}

    private record Waiting(Long callId, String url, String spoken, int tries) {}

    private final DatabaseClient db;
    private final GroqClient groq;
    private final TransactionalOperator transaction;
    private final AtomicBoolean working = new AtomicBoolean();
    private final AtomicInteger readers = new AtomicInteger();
    private volatile Instant pausedUntil = Instant.EPOCH;

    public CallTranscriptService(DatabaseClient db, GroqClient groq, ReactiveTransactionManager transactions) {
        this.db = db;
        this.groq = groq;
        this.transaction = TransactionalOperator.create(transactions);
    }

    @Scheduled(fixedDelayString = "${application.groq.pause-ms:60000}", initialDelayString = "${application.groq.pause-ms:60000}")
    public void run() {
        if (!groq.isOn() || Instant.now().isBefore(pausedUntil) || !working.compareAndSet(false, true)) return;
        workOnce()
            .doFinally(end -> working.set(false))
            .subscribe(done -> {}, e -> LOG.warn("Call texts: this run failed: {}", e.getMessage()));
    }

    Mono<Void> workOnce() {
        return queueNewRecordings().then(Mono.defer(this::next)).flatMap(call -> write(call).onErrorResume(e -> later(call, e)));
    }

    /**
     * The texts of a lead's calls, newest first. None for now when they cannot be read: the database itself stops the
     * question after a second, and only a few are asked at once, so the rest of the server never waits for them.
     */
    public Mono<CallTexts> textsOf(Long leadId) {
        return Mono.defer(() -> {
            CallTexts notNow = new CallTexts(List.of(), groq.isOn());
            if (readers.incrementAndGet() > MAX_READERS) {
                readers.decrementAndGet();
                return Mono.just(notNow);
            }
            Mono<CallTexts> read = db
                .sql("SET LOCAL statement_timeout = 1000")
                .then()
                .then(Mono.defer(() -> readTexts(leadId)));
            return transaction
                .transactional(read)
                .doFinally(end -> readers.decrementAndGet())
                .onErrorResume(e -> {
                    LOG.warn("The call texts of lead {} cannot be read: {}", leadId, e.getMessage());
                    return Mono.just(notNow);
                });
        });
    }

    /** With the calls of the last minutes that have no text yet, to know if one is on its way. */
    private Mono<CallTexts> readTexts(Long leadId) {
        return db
            .sql(
                "SELECT c.id, c.ended_at AT TIME ZONE 'UTC' AS ended_at, COALESCE(NULLIF(c.agent_name, ''), c.agent_login) AS agent, t.english " +
                "FROM call_log c LEFT JOIN call_transcript t ON t.call_log_id = c.id " +
                "WHERE c.lead_id = :lead AND c.recording_url IS NOT NULL AND (t.english IS NOT NULL OR " +
                "(c.ended_at AT TIME ZONE 'UTC' > now() - INTERVAL '20 minutes' AND COALESCE(t.state, 'WAITING') = 'WAITING')) ORDER BY c.ended_at DESC, c.id DESC"
            )
            .bind("lead", leadId)
            .map(row ->
                new CallText(
                    row.get("id", Long.class),
                    row.get("ended_at", Instant.class),
                    row.get("agent", String.class),
                    row.get("english", String.class)
                )
            )
            .all()
            .collectList()
            .map(all ->
                new CallTexts(all.stream().filter(c -> c.text() != null).toList(), groq.isOn() && all.stream().anyMatch(c -> c.text() == null))
            );
    }

    /** Only calls of the last days, so older recordings do not use up the free limit. */
    private Mono<Void> queueNewRecordings() {
        Mono<Void> add = db
            .sql(
                "INSERT INTO call_transcript (call_log_id, state) " +
                "SELECT c.id, CASE WHEN c.recording_url ~* '[.](flac|mp3|mp4|mpeg|mpga|m4a|ogg|wav|webm)$' " +
                "AND coalesce(c.duration_seconds, 0) <= :seconds AND coalesce(c.recording_size, 0) <= :bytes THEN 'WAITING' ELSE 'SKIPPED' END " +
                "FROM call_log c WHERE c.recording_url IS NOT NULL AND c.lead_id IS NOT NULL AND c.ended_at AT TIME ZONE 'UTC' > now() - INTERVAL '3 days' " +
                "AND NOT EXISTS (SELECT 1 FROM call_transcript t WHERE t.call_log_id = c.id) ON CONFLICT DO NOTHING"
            )
            .bind("seconds", MAX_SECONDS)
            .bind("bytes", MAX_BYTES)
            .then();
        Mono<Void> removeDeleted = db
            .sql("DELETE FROM call_transcript t USING call_log c WHERE c.id = t.call_log_id AND c.recording_url IS NULL")
            .then();
        Mono<Void> giveUp = db
            .sql("UPDATE call_transcript SET state = 'FAILED' WHERE state = 'WAITING' AND created_at < now() - INTERVAL '14 days'")
            .then();
        return add.then(removeDeleted).then(giveUp);
    }

    /** A call that only needs its English first, then the newest: older ones wait when the free limit is used up. */
    private Mono<Waiting> next() {
        return db
            .sql(
                "SELECT t.call_log_id, c.recording_url, t.spoken, t.tries FROM call_transcript t JOIN call_log c ON c.id = t.call_log_id " +
                "WHERE t.state = 'WAITING' AND t.next_try_at <= now() AND c.recording_url IS NOT NULL " +
                "ORDER BY (t.spoken IS NULL), c.ended_at DESC, t.call_log_id DESC LIMIT 1"
            )
            .map(row ->
                new Waiting(
                    row.get("call_log_id", Long.class),
                    row.get("recording_url", String.class),
                    row.get("spoken", String.class),
                    row.get("tries", Integer.class)
                )
            )
            .one();
    }

    /** The spoken text is saved first: a problem with the English does not use up the audio limit again. */
    private Mono<Void> write(Waiting call) {
        Mono<String> spoken = call.spoken() != null
            ? Mono.just(call.spoken())
            : groq.transcribe(call.url()).flatMap(text -> save(call, "spoken", text, text.isBlank() ? "EMPTY" : "WAITING").thenReturn(text));
        return spoken.filter(text -> !text.isBlank()).flatMap(groq::toEnglish).flatMap(text -> save(call, "english", text, "DONE"));
    }

    private Mono<Void> save(Waiting call, String column, String text, String state) {
        return db
            .sql("UPDATE call_transcript SET " + column + " = :text, state = :state WHERE call_log_id = :id")
            .bind("text", text)
            .bind("state", state)
            .bind("id", call.callId())
            .then();
    }

    private Mono<Void> later(Waiting call, Throwable e) {
        boolean notNow = e instanceof GroqClient.NotNow;
        int tries = notNow ? call.tries() : call.tries() + 1;
        Duration wait = notNow ? ((GroqClient.NotNow) e).getWait() : Duration.ofMinutes(10L * tries);
        if (notNow) pausedUntil = Instant.now().plus(wait);
        LOG.warn("Call {} has no text yet, next try in {} min: {}", call.callId(), wait.toMinutes(), e.getMessage());
        return db
            .sql("UPDATE call_transcript SET tries = :tries, state = :state, next_try_at = :next WHERE call_log_id = :id")
            .bind("tries", tries)
            .bind("state", tries >= MAX_TRIES ? "FAILED" : "WAITING")
            .bind("next", Instant.now().plus(wait))
            .bind("id", call.callId())
            .then();
    }
}
