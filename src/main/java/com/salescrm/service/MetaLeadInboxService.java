package com.salescrm.service;

import java.time.Instant;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Table of Meta lead ids waiting to be saved as CRM leads, and of those already handled. */
@Service
public class MetaLeadInboxService {

    public static final String CHECK_FROM = "meta_lead_check_from";
    public static final String LAST_CHECK = "meta_lead_last_check";
    public static final String LAST_ALERT = "meta_lead_last_alert";

    private final DatabaseClient db;

    public MetaLeadInboxService(DatabaseClient db) {
        this.db = db;
    }

    public record Item(String leadgenId, String pageId, String adId, String formId, int attempts) {}

    /** Stores a lead id once. True when it is new and still has to be saved as a lead. */
    public Mono<Boolean> add(String leadgenId, String pageId, String adId, String formId, String source) {
        // Spreadsheets exported from Meta write the same id as "l:123"
        DatabaseClient.GenericExecuteSpec spec = db
            .sql(
                "INSERT INTO meta_lead_inbox (leadgen_id, page_id, ad_id, form_id, source, status) " +
                "SELECT CAST(:id AS VARCHAR), CAST(:page AS VARCHAR), CAST(:ad AS VARCHAR), CAST(:form AS VARCHAR), CAST(:source AS VARCHAR), " +
                "CASE WHEN EXISTS (SELECT 1 FROM lead WHERE external_id IN (CAST(:id AS VARCHAR), CAST(:sheetId AS VARCHAR))) " +
                "THEN 'SAVED' ELSE 'PENDING' END " +
                "ON CONFLICT (leadgen_id) DO NOTHING RETURNING status"
            )
            .bind("id", leadgenId)
            .bind("sheetId", "l:" + leadgenId)
            .bind("source", source);
        spec = bindText(spec, "page", pageId);
        spec = bindText(spec, "ad", adId);
        spec = bindText(spec, "form", formId);
        return spec.map((row, meta) -> "PENDING".equals(row.get("status", String.class))).one().defaultIfEmpty(false);
    }

    private static DatabaseClient.GenericExecuteSpec bindText(DatabaseClient.GenericExecuteSpec spec, String name, String value) {
        return value == null ? spec.bindNull(name, String.class) : spec.bind(name, value);
    }

    /** The waiting lead whose turn it is. */
    public Mono<Item> nextDue() {
        return db
            .sql(
                "SELECT leadgen_id, page_id, ad_id, form_id, attempts FROM meta_lead_inbox " +
                "WHERE status = 'PENDING' AND next_try_at <= now() ORDER BY next_try_at LIMIT 1"
            )
            .map((row, meta) ->
                new Item(
                    row.get("leadgen_id", String.class),
                    row.get("page_id", String.class),
                    row.get("ad_id", String.class),
                    row.get("form_id", String.class),
                    row.get("attempts", Integer.class)
                )
            )
            .one();
    }

    /** SAVED, or SKIPPED when our own rules leave the lead out. */
    public Mono<Void> markDone(String leadgenId, String status) {
        return db
            .sql("UPDATE meta_lead_inbox SET status = :s, attempts = attempts + 1, last_error = NULL, done_at = now() WHERE leadgen_id = :id")
            .bind("s", status)
            .bind("id", leadgenId)
            .fetch()
            .rowsUpdated()
            .then();
    }

    /** Try again after 1, 2, 4 ... up to 60 minutes. Given up after 80 days: Meta deletes leads after 90. */
    public Mono<Void> markFailed(String leadgenId, String error) {
        return db
            .sql(
                "UPDATE meta_lead_inbox SET attempts = attempts + 1, last_error = :err, " +
                "next_try_at = now() + least(60, power(2, least(attempts, 6))) * interval '1 minute', " +
                "status = CASE WHEN received_at < now() - interval '80 days' THEN 'FAILED' ELSE 'PENDING' END WHERE leadgen_id = :id"
            )
            .bind("err", error)
            .bind("id", leadgenId)
            .fetch()
            .rowsUpdated()
            .then();
    }

    /** Error of a lead that has been waiting for 15 minutes or more; empty when none is stuck. */
    public Mono<String> stuckReason() {
        return db
            .sql(
                "SELECT last_error FROM meta_lead_inbox WHERE status = 'PENDING' AND attempts >= 3 " +
                "AND last_error IS NOT NULL AND received_at < now() - interval '15 minutes' ORDER BY received_at DESC LIMIT 1"
            )
            .map((row, meta) -> row.get("last_error", String.class))
            .one();
    }

    /** Facebook pages that sent leads in the last 90 days. */
    public Flux<String> knownPages() {
        return db
            .sql("SELECT DISTINCT meta_page_id FROM lead WHERE meta_page_id IS NOT NULL AND created_at > now() - interval '90 days'")
            .map((row, meta) -> row.get("meta_page_id", String.class))
            .all();
    }

    /** Forms of this page that brought a lead in the last 30 days. */
    public Flux<String> recentForms(String pageId) {
        return db
            .sql(
                "SELECT DISTINCT f.external_id FROM lead l JOIN lead_form f ON f.id = l.lead_form_id " +
                "WHERE l.meta_page_id = :p AND l.created_at > now() - interval '30 days'"
            )
            .bind("p", pageId)
            .map((row, meta) -> row.get("external_id", String.class))
            .all();
    }

    /** A saved moment; empty when it was never stored. */
    public Mono<Instant> moment(String key) {
        return db
            .sql("SELECT setting_value FROM app_setting WHERE setting_key = :k")
            .bind("k", key)
            .map((row, meta) -> Instant.ofEpochSecond(Long.parseLong(row.get("setting_value", String.class).trim())))
            .one();
    }

    public Mono<Void> saveMoment(String key, Instant value) {
        return db
            .sql(
                "INSERT INTO app_setting (setting_key, setting_value, updated_at) VALUES (:k, :v, now()) " +
                "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now()"
            )
            .bind("k", key)
            .bind("v", String.valueOf(value.getEpochSecond()))
            .fetch()
            .rowsUpdated()
            .then();
    }
}
