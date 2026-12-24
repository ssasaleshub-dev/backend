package com.salescrm.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** App-wide settings an admin can change (stored in the app_setting table). */
@Service
public class AppSettingService {

    public static final String STAFF_LEAD_CUTOFF = "staff_lead_cutoff";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long CACHE_MILLIS = 30_000;

    private final DatabaseClient db;
    private volatile Instant cachedCutoff;
    private volatile boolean cachedLoaded;
    private volatile long cachedAt;

    public AppSettingService(DatabaseClient db) {
        this.db = db;
    }

    /** A saved setting; empty text when it was never saved. */
    public Mono<String> get(String key) {
        return db
            .sql("SELECT setting_value FROM app_setting WHERE setting_key = :k")
            .bind("k", key)
            .map((row, meta) -> row.get("setting_value", String.class))
            .one()
            .defaultIfEmpty("");
    }

    public Mono<Void> put(String key, String value) {
        return db
            .sql(
                "INSERT INTO app_setting (setting_key, setting_value, updated_at) VALUES (:k, :v, now()) " +
                "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now()"
            )
            .bind("k", key)
            .bind("v", value)
            .then();
    }

    /** The date (yyyy-MM-dd) from which staff see leads; empty when staff see every lead. */
    public Mono<String> getStaffLeadCutoffDate() {
        return db
            .sql("SELECT setting_value FROM app_setting WHERE setting_key = :k")
            .bind("k", STAFF_LEAD_CUTOFF)
            .map((row, meta) -> row.get("setting_value", String.class))
            .one()
            .defaultIfEmpty("");
    }

    /** First moment (India time) of the cut-off date; empty when staff see every lead. Cached briefly. */
    public Mono<Instant> staffLeadCutoff() {
        if (cachedLoaded && System.currentTimeMillis() - cachedAt < CACHE_MILLIS) {
            return cachedCutoff == null ? Mono.empty() : Mono.just(cachedCutoff);
        }
        return getStaffLeadCutoffDate()
            .map(AppSettingService::toInstant)
            .doOnNext(i -> remember(i))
            .switchIfEmpty(Mono.fromRunnable(() -> remember(null)));
    }

    private static Instant toInstant(String date) {
        if (date == null || date.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return LocalDate.parse(date.trim()).atStartOfDay(IST).toInstant();
        } catch (Exception e) {
            return Instant.EPOCH;
        }
    }

    private void remember(Instant value) {
        cachedCutoff = value == null || Instant.EPOCH.equals(value) ? null : value;
        cachedLoaded = true;
        cachedAt = System.currentTimeMillis();
    }

    /** Saves the cut-off date (blank = no cut-off, staff see every lead). */
    public Mono<String> setStaffLeadCutoffDate(String date) {
        String value = date == null ? "" : date.trim();
        if (!value.isEmpty()) {
            LocalDate.parse(value); // throws for a bad date
        }
        return db
            .sql(
                "INSERT INTO app_setting (setting_key, setting_value, updated_at) VALUES (:k, :v, now()) " +
                "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now()"
            )
            .bind("k", STAFF_LEAD_CUTOFF)
            .bind("v", value)
            .fetch()
            .rowsUpdated()
            .doOnSuccess(n -> remember(value.isEmpty() ? null : toInstant(value)))
            .thenReturn(value);
    }
}
