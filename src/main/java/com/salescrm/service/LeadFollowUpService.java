package com.salescrm.service;

import com.salescrm.service.dto.LeadFollowUpDTO;
import java.time.LocalDate;
import java.util.List;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Follow-ups 1 to 6 of a lead. Everyone who can open the lead sees and changes the same ones.
 */
@Service
public class LeadFollowUpService {

    public static final int STEPS = 6;
    public static final int MAX_FEEDBACK = 4000;

    private final DatabaseClient db;

    public LeadFollowUpService(DatabaseClient db) {
        this.db = db;
    }

    /** The filled-in follow-ups, in order. */
    public Flux<LeadFollowUpDTO> findByLead(Long leadId) {
        return db
            .sql("SELECT step, follow_up_date, feedback FROM lead_follow_up WHERE lead_id = :lead ORDER BY step")
            .bind("lead", leadId)
            .map(row ->
                new LeadFollowUpDTO(
                    row.get("step", Integer.class),
                    row.get("follow_up_date", LocalDate.class),
                    row.get("feedback", String.class)
                )
            )
            .all();
    }

    /** Saves only the follow-ups in the list, all or none; the others stay as they are. */
    @Transactional
    public Mono<Void> save(Long leadId, List<LeadFollowUpDTO> changes) {
        return Flux.fromIterable(changes).concatMap(c -> saveOne(leadId, c)).then();
    }

    private Mono<Long> saveOne(Long leadId, LeadFollowUpDTO change) {
        String feedback = change.feedback() == null || change.feedback().isBlank() ? null : change.feedback().trim();
        if (change.date() == null && feedback == null) {
            return db
                .sql("DELETE FROM lead_follow_up WHERE lead_id = :lead AND step = :step")
                .bind("lead", leadId)
                .bind("step", change.step())
                .fetch()
                .rowsUpdated();
        }
        DatabaseClient.GenericExecuteSpec sql = db
            .sql(
                "INSERT INTO lead_follow_up (lead_id, step, follow_up_date, feedback) VALUES (:lead, :step, :date, :feedback) " +
                "ON CONFLICT (lead_id, step) DO UPDATE SET follow_up_date = EXCLUDED.follow_up_date, feedback = EXCLUDED.feedback"
            )
            .bind("lead", leadId)
            .bind("step", change.step());
        sql = change.date() == null ? sql.bindNull("date", LocalDate.class) : sql.bind("date", change.date());
        sql = feedback == null ? sql.bindNull("feedback", String.class) : sql.bind("feedback", feedback);
        return sql.fetch().rowsUpdated();
    }
}
