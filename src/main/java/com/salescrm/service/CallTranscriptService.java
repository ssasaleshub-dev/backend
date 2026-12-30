package com.salescrm.service;

import com.salescrm.service.client.GroqClient;
import com.salescrm.service.client.OwnCallTextClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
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
 * reads the calls: saving or showing a call never waits for it. Our own program does it while it is there; Groq, when it
 * has a key, does the calls that our own program could not. Does nothing without both.
 */
@Service
public class CallTranscriptService {

    private static final Logger LOG = LoggerFactory.getLogger(CallTranscriptService.class);
    private static final int MAX_TRIES = 4;
    /** Database connections that reading the texts may use at once; the rest stay free for everything else. */
    private static final int MAX_READERS = 4;
    /** What Groq's free plan takes at once: half an hour of audio, 25 MB. A longer call would be refused again and again. */
    private static final int GROQ_SECONDS = 1800;
    private static final long GROQ_BYTES = 25L * 1024 * 1024;
    /** What our own program takes; the app does not send bigger recordings. */
    private static final int OWN_SECONDS = 3600;
    private static final long OWN_BYTES = 50L * 1024 * 1024;

    /** One call: when it ended, who called and what was said, in English. edited: corrected by hand. */
    public record CallText(Long callId, Instant endedAt, String agentName, String text, boolean edited) {}

    /**
     * waiting: a call of the last minutes gets its text soon.
     * states: of every recording. NONE, WAITING, LIMIT (Groq takes no more for now), RETRY (went wrong, tried again later),
     * DONE, EMPTY (nobody spoke), DELETED (by hand; only the button brings it back), SKIPPED (this file cannot be written down) or
     * FAILED. Null when they cannot be read.
     */
    public record CallTexts(List<CallText> texts, boolean waiting, Map<Long, String> states) {}

    private record Row(CallText call, String state, boolean recent) {}

    private record Waiting(Long callId, String url, String spoken, int tries, boolean fitsGroq) {}

    private final DatabaseClient db;
    private final GroqClient groq;
    private final OwnCallTextClient own;
    private final TransactionalOperator transaction;
    private final AtomicBoolean working = new AtomicBoolean();
    private final AtomicInteger readers = new AtomicInteger();
    /** Calls whose text somebody asked for with the button */
    private final Queue<Long> asked = new ConcurrentLinkedQueue<>();
    private volatile Instant pausedUntil = Instant.EPOCH;

    public CallTranscriptService(DatabaseClient db, GroqClient groq, OwnCallTextClient own, ReactiveTransactionManager transactions) {
        this.db = db;
        this.groq = groq;
        this.own = own;
        this.transaction = TransactionalOperator.create(transactions);
    }

    @Scheduled(fixedDelayString = "${application.groq.pause-ms:60000}", initialDelayString = "${application.groq.pause-ms:60000}")
    public void run() {
        if (!working.compareAndSet(false, true)) return;
        own
            .check()
            .flatMap(up -> {
                if (!isOn()) asked.clear();
                boolean paused = !up && asked.isEmpty() && Instant.now().isBefore(pausedUntil);
                return isOn() && !paused ? workOnce(asked.poll()) : Mono.empty();
            })
            .doFinally(end -> {
                working.set(false);
                if (!asked.isEmpty()) run();
            })
            .subscribe(done -> {}, e -> LOG.warn("Call texts: this run failed: {}", e.getMessage()));
    }

    private boolean isOn() {
        return groq.isOn() || own.isUp();
    }

    /** Of call_log c */
    private String firstState() {
        return (
            "CASE WHEN c.recording_url ~* '[.](flac|mp3|mp4|mpeg|mpga|m4a|ogg|wav|webm)$' " +
            "AND coalesce(c.duration_seconds, 0) <= " +
            (own.isUp() ? OWN_SECONDS : GROQ_SECONDS) +
            " AND coalesce(c.recording_size, 0) <= " +
            (own.isUp() ? OWN_BYTES : GROQ_BYTES) +
            " THEN 'WAITING' ELSE 'SKIPPED' END "
        );
    }

    private Mono<Void> workOnce(Long askedCall) {
        Mono<Waiting> call = askedCall != null ? waiting(askedCall) : queueNewRecordings().then(Mono.defer(() -> waiting(null)));
        return call.flatMap(c -> write(c).onErrorResume(e -> later(c, e)));
    }

    /** The texts of a lead's calls, newest first. */
    public Mono<CallTexts> textsOf(Long leadId) {
        return quick(readTexts(leadId), new CallTexts(List.of(), isOn(), null));
    }

    /** Somebody pressed the button: this call goes first and at once, also an old one. The answer is its state, or OFF or ERROR. */
    public Mono<String> ask(Long leadId, Long callId) {
        if (!isOn()) return Mono.just("OFF");
        Mono<String> queue = db
            .sql(
                "INSERT INTO call_transcript (call_log_id, state) SELECT c.id, " +
                firstState() +
                "FROM call_log c WHERE c.id = :call AND c.lead_id = :lead AND c.recording_url IS NOT NULL " +
                "ON CONFLICT (call_log_id) DO UPDATE SET state = CASE WHEN call_transcript.state = 'DONE' THEN 'DONE' ELSE EXCLUDED.state END, " +
                "spoken = NULLIF(call_transcript.spoken, ''), tries = 0, next_try_at = now(), created_at = now() RETURNING state"
            )
            .bind("call", callId)
            .bind("lead", leadId)
            .map(row -> row.get("state", String.class))
            .one()
            .defaultIfEmpty("NONE");
        return quick(queue, "ERROR")
            .doOnNext(state -> {
                if (!"WAITING".equals(state)) return;
                if (!asked.contains(callId)) asked.add(callId);
                run();
            });
    }

    /** Corrects a text by hand. Answers DONE, NONE when there is no text, or ERROR. */
    public Mono<String> edit(Long leadId, Long callId, String text) {
        return change(leadId, callId, "english = :text, edited = true", text);
    }

    /** Takes a text away; it does not come back by itself. Answers DELETED, NONE when there is no text, or ERROR. */
    public Mono<String> delete(Long leadId, Long callId) {
        return change(leadId, callId, "state = :text, spoken = NULL, english = NULL, edited = false", "DELETED");
    }

    private Mono<String> change(Long leadId, Long callId, String set, String text) {
        Mono<String> change = db
            .sql(
                "UPDATE call_transcript t SET " +
                set +
                " FROM call_log c WHERE c.id = t.call_log_id AND c.id = :call AND c.lead_id = :lead AND t.state = 'DONE' RETURNING t.state"
            )
            .bind("text", text)
            .bind("call", callId)
            .bind("lead", leadId)
            .map(row -> row.get("state", String.class))
            .one()
            .defaultIfEmpty("NONE");
        return quick(change, "ERROR");
    }

    /**
     * For the questions of a page: the database itself stops them after a second, and only a few are asked at once, so the
     * rest of the server never waits for them. When one cannot be answered, the page gets the other answer.
     */
    private <T> Mono<T> quick(Mono<T> question, T otherwise) {
        return Mono.defer(() -> {
            if (readers.incrementAndGet() > MAX_READERS) {
                readers.decrementAndGet();
                return Mono.just(otherwise);
            }
            return transaction
                .transactional(db.sql("SET LOCAL statement_timeout = 1000").then().then(question))
                .doFinally(end -> readers.decrementAndGet())
                .onErrorResume(e -> {
                    LOG.warn("The call texts cannot be read: {}", e.getMessage());
                    return Mono.just(otherwise);
                });
        });
    }

    private Mono<CallTexts> readTexts(Long leadId) {
        return db
            .sql(
                "SELECT c.id, c.ended_at AT TIME ZONE 'UTC' AS ended_at, COALESCE(NULLIF(c.agent_name, ''), c.agent_login) AS agent, t.english, t.edited, " +
                "CASE WHEN t.state IS NULL THEN 'NONE' WHEN t.state <> 'WAITING' OR t.next_try_at <= now() THEN t.state " +
                "WHEN t.tries > 0 THEN 'RETRY' ELSE 'LIMIT' END AS state, " +
                "COALESCE(t.state, 'WAITING') = 'WAITING' AND c.ended_at AT TIME ZONE 'UTC' > now() - INTERVAL '20 minutes' AS recent " +
                "FROM call_log c LEFT JOIN call_transcript t ON t.call_log_id = c.id " +
                "WHERE c.lead_id = :lead AND c.recording_url IS NOT NULL ORDER BY c.ended_at DESC, c.id DESC"
            )
            .bind("lead", leadId)
            .map(row ->
                new Row(
                    new CallText(
                        row.get("id", Long.class),
                        row.get("ended_at", Instant.class),
                        row.get("agent", String.class),
                        row.get("english", String.class),
                        Boolean.TRUE.equals(row.get("edited", Boolean.class))
                    ),
                    row.get("state", String.class),
                    Boolean.TRUE.equals(row.get("recent", Boolean.class))
                )
            )
            .all()
            .collectList()
            .map(rows ->
                new CallTexts(
                    rows.stream().map(Row::call).filter(c -> c.text() != null).toList(),
                    isOn() && rows.stream().anyMatch(Row::recent),
                    rows.stream().collect(Collectors.toMap(r -> r.call().callId(), Row::state))
                )
            );
    }

    /** Only calls of the last days, so older recordings do not use up the free limit. */
    private Mono<Void> queueNewRecordings() {
        Mono<Void> add = db
            .sql(
                "INSERT INTO call_transcript (call_log_id, state) SELECT c.id, " +
                firstState() +
                "FROM call_log c WHERE c.recording_url IS NOT NULL AND c.lead_id IS NOT NULL AND c.ended_at AT TIME ZONE 'UTC' > now() - INTERVAL '3 days' " +
                "AND NOT EXISTS (SELECT 1 FROM call_transcript t WHERE t.call_log_id = c.id) ON CONFLICT DO NOTHING"
            )
            .then();
        Mono<Void> removeDeleted = db
            .sql("DELETE FROM call_transcript t USING call_log c WHERE c.id = t.call_log_id AND c.recording_url IS NULL")
            .then();
        Mono<Void> giveUp = db
            .sql("UPDATE call_transcript SET state = 'FAILED' WHERE state = 'WAITING' AND created_at < now() - INTERVAL '14 days'")
            .then();
        return add.then(removeDeleted).then(giveUp);
    }

    /** This call, or else the next: one that only needs its English first, then the newest. Older ones wait when the free limit is used up. */
    private Mono<Waiting> waiting(Long callId) {
        return db
            .sql(
                "SELECT t.call_log_id, c.recording_url, t.spoken, t.tries, coalesce(c.duration_seconds, 0) <= " +
                GROQ_SECONDS +
                " AND coalesce(c.recording_size, 0) <= " +
                GROQ_BYTES +
                " AS fits_groq FROM call_transcript t JOIN call_log c ON c.id = t.call_log_id " +
                "WHERE t.state = 'WAITING' AND t.next_try_at <= now() AND c.recording_url IS NOT NULL " +
                (callId == null ? "" : "AND t.call_log_id = " + callId + " ") +
                "ORDER BY (t.spoken IS NULL), c.ended_at DESC, t.call_log_id DESC LIMIT 1"
            )
            .map(row ->
                new Waiting(
                    row.get("call_log_id", Long.class),
                    row.get("recording_url", String.class),
                    row.get("spoken", String.class),
                    row.get("tries", Integer.class),
                    Boolean.TRUE.equals(row.get("fits_groq", Boolean.class))
                )
            )
            .one();
    }

    private Mono<Void> write(Waiting call) {
        boolean groqTakesIt = groq.isOn() && (call.spoken() != null || call.fitsGroq());
        if (!own.isUp() || (call.spoken() != null && groqTakesIt)) {
            return groqTakesIt ? writeWithGroq(call) : Mono.error(new IllegalStateException("too long for Groq, and our own program is not there"));
        }
        return own
            .write(call.url())
            .flatMap(said -> {
                if (!said.english().isBlank()) return saveBoth(call, said);
                Mono<Void> empty = save(call, "spoken", "", "EMPTY");
                return groqTakesIt ? writeWithGroq(call).onErrorResume(e -> empty) : empty;
            })
            .onErrorResume(e -> {
                LOG.warn("Call {}: {}", call.callId(), e.getMessage());
                if (!groqTakesIt) return Mono.error(e);
                // Counts as a try also when Groq is only busy: a recording our program cannot take must not come back for ever
                return writeWithGroq(call).onErrorMap(GroqClient.NotNow.class, busy -> new IllegalStateException(busy.getMessage()));
            });
    }

    /** The spoken text is saved first: a problem with the English does not use up the audio limit again. */
    private Mono<Void> writeWithGroq(Waiting call) {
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

    private Mono<Void> saveBoth(Waiting call, OwnCallTextClient.Spoken said) {
        return db
            .sql("UPDATE call_transcript SET spoken = :spoken, english = :english, state = 'DONE' WHERE call_log_id = :id")
            .bind("spoken", said.tamil())
            .bind("english", said.english())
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
