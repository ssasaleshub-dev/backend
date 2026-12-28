package com.salescrm.service;

import java.io.Serializable;
import java.time.Instant;
import java.util.Map;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** When each person last used the CRM, and the Android app they use, for the Users page. */
@Service
public class UserActivityService {

    private static final String SAVE = "INSERT INTO user_activity (user_id, app_version, app_signed_in_until)";
    private static final String OF_USER = " FROM jhi_user WHERE LOWER(login) = LOWER(:login) ON CONFLICT (user_id) DO UPDATE SET last_active_at = now()";

    private final DatabaseClient db;

    public UserActivityService(DatabaseClient db) {
        this.db = db;
    }

    /** The version is null for an app from before 1.0.81, which does not tell it. */
    public record Activity(Instant lastActiveAt, boolean appSignedIn, String appVersion) implements Serializable {}

    public Mono<Void> usedWebsite(String login) {
        return db.sql(SAVE + " SELECT id, NULL, NULL" + OF_USER).bind("login", login).then();
    }

    /** Without signing out they stay signed in until their token ends. */
    public Mono<Void> usedApp(String login, String version, Instant tokenEnds) {
        return db
            .sql(
                SAVE +
                " SELECT id, CAST(:version AS VARCHAR), CAST(:ends AS TIMESTAMP WITH TIME ZONE)" +
                OF_USER +
                ", app_version = EXCLUDED.app_version, app_signed_in_until = EXCLUDED.app_signed_in_until"
            )
            .bind("login", login)
            .bind("version", version)
            .bind("ends", tokenEnds)
            .then();
    }

    public Mono<Void> signedOutOfApp(String login) {
        return db.sql(SAVE + " SELECT id, NULL, NULL" + OF_USER + ", app_signed_in_until = NULL").bind("login", login).then();
    }

    /**
     * By login in lower case. Apps from before 1.0.81 report nothing, but they do register their phone for push alerts
     * each time they start and take it off when signing out. A sign-in lasts 30 days.
     */
    public Mono<Map<String, Activity>> byLogin() {
        return db
            .sql(
                "SELECT LOWER(u.login) AS login, a.app_version, GREATEST(a.last_active_at, d.opened_at) AS last_active_at," +
                " COALESCE(CASE WHEN a.app_version IS NULL THEN d.app_opened_at > now() - INTERVAL '30 days'" +
                " ELSE a.app_signed_in_until > now() END, FALSE) AS app_signed_in" +
                " FROM jhi_user u LEFT JOIN user_activity a ON a.user_id = u.id" +
                " LEFT JOIN (SELECT user_id, MAX(updated_at) AT TIME ZONE 'UTC' AS opened_at," +
                " MAX(updated_at) FILTER (WHERE device_type = 'ANDROID') AT TIME ZONE 'UTC' AS app_opened_at" +
                " FROM user_device_tokens GROUP BY user_id) d ON d.user_id = LOWER(u.login)"
            )
            .map((row, meta) ->
                Map.entry(
                    row.get("login", String.class),
                    new Activity(
                        row.get("last_active_at", Instant.class),
                        Boolean.TRUE.equals(row.get("app_signed_in", Boolean.class)),
                        row.get("app_version", String.class)
                    )
                )
            )
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }
}
