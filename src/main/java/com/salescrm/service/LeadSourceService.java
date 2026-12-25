package com.salescrm.service;

import com.salescrm.domain.enumeration.LeadSource;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The sources that people picked for leads. They are read apart from the lead itself, so a problem
 * here never stops the leads from loading: the source then follows from the platform.
 */
@Service
public class LeadSourceService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadSourceService.class);

    private final DatabaseClient db;

    public LeadSourceService(DatabaseClient db) {
        this.db = db;
    }

    private record Picked(Long leadId, LeadSource source) {}

    private static Flux<Picked> read(DatabaseClient.GenericExecuteSpec sql) {
        return sql
            .map((row, meta) -> new Picked(row.get("id", Long.class), LeadSource.of(row.get("lead_source", String.class))))
            .all();
    }

    /** Lead id and picked source, only for leads that have one. */
    public Mono<Map<Long, LeadSource>> byLead() {
        return read(db.sql("SELECT id, lead_source FROM lead WHERE lead_source IS NOT NULL"))
            .collectMap(Picked::leadId, Picked::source)
            .onErrorResume(e -> {
                LOG.warn("Lead sources could not be read: {}", e.getMessage());
                return Mono.just(Map.of());
            });
    }

    /** The picked source of one lead, or empty. */
    public Mono<LeadSource> ofLead(Long leadId) {
        return read(db.sql("SELECT id, lead_source FROM lead WHERE id = :id AND lead_source IS NOT NULL").bind("id", leadId))
            .next()
            .map(Picked::source)
            .onErrorResume(e -> {
                LOG.warn("Source of lead {} could not be read: {}", leadId, e.getMessage());
                return Mono.empty();
            });
    }

    public Mono<Void> save(Long leadId, LeadSource source) {
        return db
            .sql("UPDATE lead SET lead_source = NULLIF(:source, '') WHERE id = :id")
            .bind("source", source == null ? "" : source.name())
            .bind("id", leadId)
            .then();
    }
}
