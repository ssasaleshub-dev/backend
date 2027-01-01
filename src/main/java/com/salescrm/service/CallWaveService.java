package com.salescrm.service;

import com.salescrm.service.client.OwnCallTextClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * How loud recorded calls are, for the wave that the player draws. Our own call text program measures each recording once, in the
 * background. Without it, or when something goes wrong here, only the wave is missing: the recording plays as always.
 */
@Service
public class CallWaveService {

    private static final Logger LOG = LoggerFactory.getLogger(CallWaveService.class);
    private static final int MAX_TRIES = 4;
    /** Then the texts get their turn; the rest is measured a minute later. */
    private static final Duration ONE_RUN = Duration.ofSeconds(40);

    private record Recording(Long callId, String url, int tries) {}

    private record Measured(String levels, int tries, boolean goOn) {}

    private record Wave(Long callId, Long leadId, String agent, String levels) {}

    private final DatabaseClient db;
    private final OwnCallTextClient own;
    private final PrivateFileLinks fileLinks;
    private final LeadAccessService leadAccess;

    public CallWaveService(DatabaseClient db, OwnCallTextClient own, PrivateFileLinks fileLinks, LeadAccessService leadAccess) {
        this.db = db;
        this.own = own;
        this.fileLinks = fileLinks;
        this.leadAccess = leadAccess;
    }

    /** The waves of these calls by call id; those not measured yet, and those of leads the user may not open, are left out. */
    public Mono<Map<Long, String>> wavesOf(List<Long> callIds) {
        if (callIds.isEmpty()) return Mono.just(Map.of());
        Flux<Wave> waves = db
            .sql(
                "SELECT c.id, c.lead_id, c.agent_login, w.wave FROM call_wave w " +
                "JOIN call_log c ON c.id = w.call_log_id AND c.recording_url = w.recording_url WHERE w.wave IS NOT NULL AND c.id IN (:ids)"
            )
            .bind("ids", callIds)
            .map(row ->
                new Wave(
                    row.get("id", Long.class),
                    row.get("lead_id", Long.class),
                    row.get("agent_login", String.class),
                    row.get("wave", String.class)
                )
            )
            .all();
        return Mono.zip(leadAccess.currentScope(), waves.collectList())
            .flatMap(t ->
                Flux.fromIterable(t.getT2())
                    .mapNotNull(Wave::leadId)
                    .distinct()
                    .filterWhen(lead -> leadAccess.canAccessLead(t.getT1(), lead))
                    .collectList()
                    .map(leads ->
                        t
                            .getT2()
                            .stream()
                            .filter(w -> leads.contains(w.leadId()) || t.getT1().isAdmin() || t.getT1().getLogin().equals(w.agent()))
                            .collect(Collectors.toMap(Wave::callId, Wave::levels))
                    )
            )
            .onErrorResume(e -> {
                LOG.warn("The waves of calls cannot be read: {}", e.getMessage());
                return Mono.just(Map.of());
            });
    }

    /** Measures recordings that have no wave yet, one after the other and the newest first, until some time is over or stop says so. */
    public Mono<Void> measureNew(BooleanSupplier stop) {
        return Mono.defer(() -> {
            Instant end = Instant.now().plus(ONE_RUN);
            return next()
                .flatMap(this::measure)
                .defaultIfEmpty(false)
                .repeat(() -> Instant.now().isBefore(end) && !stop.getAsBoolean())
                .takeWhile(goOn -> goOn)
                .then();
        });
    }

    private Mono<Recording> next() {
        return db
            .sql(
                "SELECT c.id, c.recording_url, COALESCE(w.tries, 0) AS tries FROM call_log c " +
                "LEFT JOIN call_wave w ON w.call_log_id = c.id AND w.recording_url = c.recording_url " +
                "WHERE c.recording_url IS NOT NULL AND (w.call_log_id IS NULL OR (w.wave IS NULL AND w.tries < " +
                MAX_TRIES +
                " AND w.next_try_at <= now())) ORDER BY c.ended_at DESC, c.id DESC LIMIT 1"
            )
            .map(row -> new Recording(row.get("id", Long.class), row.get("recording_url", String.class), row.get("tries", Integer.class)))
            .one();
    }

    /** Whether to go on with the next one. */
    private Mono<Boolean> measure(Recording recording) {
        return Mono.defer(() -> own.wave(fileLinks.toOpen(recording.url())))
            .map(levels -> new Measured(levels, levels.isEmpty() ? MAX_TRIES : 0, true))
            .onErrorResume(e -> {
                if (e instanceof OwnCallTextClient.Refused refused && refused.isBusy()) return Mono.empty();
                boolean forGood = e instanceof OwnCallTextClient.Refused refused && refused.isForGood();
                LOG.warn("Call {} has no wave{}: {}", recording.callId(), forGood ? "" : " yet", e.getMessage());
                return Mono.just(new Measured("", forGood ? MAX_TRIES : recording.tries() + 1, forGood));
            })
            .flatMap(m -> save(recording, m.levels(), m.tries()).thenReturn(m.goOn()));
    }

    private Mono<Void> save(Recording recording, String levels, int tries) {
        return db
            .sql(
                "INSERT INTO call_wave (call_log_id, recording_url, wave, tries, next_try_at) " +
                "SELECT c.id, c.recording_url, NULLIF(CAST(:wave AS text), ''), CAST(:tries AS integer), CAST(:next AS timestamptz) " +
                "FROM call_log c WHERE c.id = :id AND c.recording_url = :url " +
                "ON CONFLICT (call_log_id) DO UPDATE SET recording_url = EXCLUDED.recording_url, wave = EXCLUDED.wave, " +
                "tries = EXCLUDED.tries, next_try_at = EXCLUDED.next_try_at"
            )
            .bind("wave", levels)
            .bind("tries", tries)
            .bind("next", Instant.now().plus(Duration.ofMinutes(30L * tries)))
            .bind("id", recording.callId())
            .bind("url", recording.url())
            .then();
    }
}
