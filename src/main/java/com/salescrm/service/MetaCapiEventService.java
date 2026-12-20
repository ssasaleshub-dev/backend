package com.salescrm.service;

import java.util.Map;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Keeps a record of every event sent (or tried) to Meta, so admins can see it and failed ones can be retried. */
@Service
public class MetaCapiEventService {

    public static final int MAX_ATTEMPTS = 5;

    private final DatabaseClient db;

    public MetaCapiEventService(DatabaseClient db) {
        this.db = db;
    }

    /** True when this lead already has this stage event sent, waiting or about to be retried (stops duplicates). */
    public Mono<Boolean> alreadySent(Long leadId, String eventName) {
        if (leadId == null) {
            return Mono.just(false);
        }
        return db
            .sql("SELECT 1 AS x FROM meta_capi_event WHERE lead_id = :l AND event_name = :e AND NOT (status = 'FAILED' AND next_retry_at IS NULL) LIMIT 1")
            .bind("l", leadId)
            .bind("e", eventName)
            .map((row, meta) -> 1)
            .one()
            .map(x -> true)
            .defaultIfEmpty(false);
    }

    public Mono<Long> record(Long leadId, String eventName, String payload, String datasetId) {
        DatabaseClient.GenericExecuteSpec spec = db
            .sql("INSERT INTO meta_capi_event (lead_id, event_name, status, payload, dataset_id) VALUES (:l, :e, 'PENDING', :p, :d) RETURNING id")
            .bind("e", eventName)
            .bind("p", payload)
            .bind("d", datasetId);
        spec = leadId == null ? spec.bindNull("l", Long.class) : spec.bind("l", leadId);
        return spec.map((row, meta) -> row.get("id", Long.class)).one();
    }

    public Mono<Void> markSent(Long id) {
        return db
            .sql("UPDATE meta_capi_event SET status = 'SENT', attempts = attempts + 1, sent_at = now(), last_error = NULL, next_retry_at = NULL WHERE id = :id")
            .bind("id", id)
            .fetch()
            .rowsUpdated()
            .then();
    }

    /** Failed: try again later (5 minutes, 10, 15 ...) until the attempts run out. */
    public Mono<Void> markFailed(Long id, String error) {
        String shortError = error == null ? "Unknown error" : error.length() > 500 ? error.substring(0, 500) : error;
        return db
            .sql(
                "UPDATE meta_capi_event SET status = 'FAILED', attempts = attempts + 1, last_error = :err, " +
                "next_retry_at = CASE WHEN attempts + 1 < " + MAX_ATTEMPTS + " THEN now() + ((attempts + 1) * interval '5 minutes') ELSE NULL END WHERE id = :id"
            )
            .bind("err", shortError)
            .bind("id", id)
            .fetch()
            .rowsUpdated()
            .then();
    }

    /** Failed events whose retry time has come. */
    public Flux<Map<String, Object>> dueForRetry() {
        return db
            .sql("SELECT id, payload, dataset_id FROM meta_capi_event WHERE (status = 'FAILED' AND next_retry_at IS NOT NULL AND next_retry_at <= now()) OR (status = 'PENDING' AND created_at < now() - interval '10 minutes') ORDER BY id LIMIT 50")
            .fetch()
            .all();
    }

    public Flux<Map<String, Object>> failed() {
        return db.sql("SELECT id, payload, dataset_id FROM meta_capi_event WHERE status = 'FAILED' ORDER BY id LIMIT 200").fetch().all();
    }

    public Mono<Map<String, Object>> findById(Long id) {
        return db.sql("SELECT id, payload, dataset_id FROM meta_capi_event WHERE id = :id").bind("id", id).fetch().one();
    }

    public Flux<Map<String, Object>> latest(int limit) {
        return db
            .sql(
                "SELECT id, lead_id, event_name, dataset_id, status, attempts, last_error, created_at, sent_at, next_retry_at " +
                "FROM meta_capi_event ORDER BY id DESC LIMIT :n"
            )
            .bind("n", Math.max(1, Math.min(limit, 500)))
            .fetch()
            .all();
    }

    public Flux<Map<String, Object>> counts() {
        return db.sql("SELECT status, COUNT(*) AS n FROM meta_capi_event GROUP BY status").fetch().all();
    }
}
