package com.salescrm.service;

import com.salescrm.service.dto.LeadPersonalDTO;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Salutation, address and district of the candidates. Read apart from the lead itself, like the source,
 * so a problem here never stops the leads from loading.
 */
@Service
public class LeadPersonalService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadPersonalService.class);
    private static final String READ =
        "SELECT id, salutation, address, district FROM lead WHERE (salutation IS NOT NULL OR address IS NOT NULL OR district IS NOT NULL)";

    private final DatabaseClient db;

    public LeadPersonalService(DatabaseClient db) {
        this.db = db;
    }

    private record Saved(Long leadId, LeadPersonalDTO personal) {}

    private static Flux<Saved> read(DatabaseClient.GenericExecuteSpec sql) {
        return sql
            .map((row, meta) ->
                new Saved(
                    row.get("id", Long.class),
                    new LeadPersonalDTO(
                        row.get("salutation", String.class),
                        row.get("address", String.class),
                        row.get("district", String.class)
                    )
                )
            )
            .all();
    }

    /** Lead id and details, only for leads that have any. */
    public Mono<Map<Long, LeadPersonalDTO>> byLead() {
        return read(db.sql(READ))
            .collectMap(Saved::leadId, Saved::personal)
            .onErrorResume(e -> {
                LOG.warn("Personal details could not be read: {}", e.getMessage());
                return Mono.just(Map.of());
            });
    }

    /** The details of one lead, or empty. */
    public Mono<LeadPersonalDTO> ofLead(Long leadId) {
        return read(db.sql(READ + " AND id = :id").bind("id", leadId))
            .next()
            .map(Saved::personal)
            .onErrorResume(e -> {
                LOG.warn("Personal details of lead {} could not be read: {}", leadId, e.getMessage());
                return Mono.empty();
            });
    }

    /** Writes only the values that are not null. */
    public Mono<Void> save(Long leadId, LeadPersonalDTO changed) {
        Map<String, String> values = new LinkedHashMap<>();
        if (changed.salutation() != null) values.put("salutation", changed.salutation());
        if (changed.address() != null) values.put("address", changed.address().trim());
        if (changed.district() != null) values.put("district", changed.district().trim());
        if (values.isEmpty()) return Mono.empty();

        String set = values.keySet().stream().map(c -> c + " = NULLIF(:" + c + ", '')").collect(Collectors.joining(", "));
        DatabaseClient.GenericExecuteSpec sql = db.sql("UPDATE lead SET " + set + " WHERE id = :id").bind("id", leadId);
        for (Map.Entry<String, String> value : values.entrySet()) {
            sql = sql.bind(value.getKey(), value.getValue());
        }
        return sql.then();
    }
}
