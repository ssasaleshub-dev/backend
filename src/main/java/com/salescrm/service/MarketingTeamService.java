package com.salescrm.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Who is in the marketing team. Read from the database, so a changed role counts without signing in again.
 * This is asked on every request, so the few names are kept for a short time. An admin is never in this list.
 */
@Service
public class MarketingTeamService {

    private static final Logger LOG = LoggerFactory.getLogger(MarketingTeamService.class);
    private static final Duration KEEP = Duration.ofSeconds(30);

    private final DatabaseClient db;
    private volatile Team team;

    private record Team(Instant readAt, Set<String> logins) {}

    public MarketingTeamService(DatabaseClient db) {
        this.db = db;
    }

    public Mono<Boolean> isMarketing(String login) {
        if (login == null || login.isBlank()) {
            return Mono.just(false);
        }
        String name = login.trim().toLowerCase(Locale.ROOT);
        return logins().map(logins -> logins.contains(name));
    }

    /** A user was saved or deleted. */
    public void forget() {
        team = null;
    }

    private Mono<Set<String>> logins() {
        Team kept = team;
        if (kept != null && kept.readAt().plus(KEEP).isAfter(Instant.now())) {
            return Mono.just(kept.logins());
        }
        return readLogins()
            .doOnNext(logins -> team = new Team(Instant.now(), logins))
            .onErrorResume(e -> {
                LOG.warn("The marketing team could not be read: {}", e.getMessage());
                return Mono.just(kept == null ? Set.of() : kept.logins());
            });
    }

    Mono<Set<String>> readLogins() {
        return db
            .sql(
                "SELECT LOWER(u.login) AS login FROM jhi_user u" +
                " JOIN jhi_user_authority m ON m.user_id = u.id AND m.authority_name = 'ROLE_MARKETING'" +
                " WHERE NOT EXISTS (SELECT 1 FROM jhi_user_authority a WHERE a.user_id = u.id AND a.authority_name = 'ROLE_ADMIN')"
            )
            .map((row, meta) -> row.get("login", String.class))
            .all()
            .collect(Collectors.toSet());
    }
}
