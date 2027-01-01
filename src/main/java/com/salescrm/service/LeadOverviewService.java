package com.salescrm.service;

import com.salescrm.service.dto.LeadDetailedDTO;
import com.salescrm.service.dto.LeadFollowUpDTO;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * One lead with its reminders, follow-ups and history. Used by the marketing team's lead page.
 * Who may ask for it is decided by the endpoint.
 */
@Service
public class LeadOverviewService {

    /** A reminder set on the lead. {@code done} is true once somebody marked it as completed. */
    public record Reminder(UUID id, LocalDate date, LocalTime time, String title, String text, String person, boolean done) {}

    /** One line of the lead's history. Calls are in here too: every call writes its own line. */
    public record HistoryLine(Instant at, String person, String type, String title, String text, String field, String from, String to) {}

    public record Overview(LeadDetailedDTO lead, List<Reminder> reminders, List<LeadFollowUpDTO> followUps, List<HistoryLine> history) {}

    private static final String NAME = "COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), ";

    private final DatabaseClient db;
    private final LeadDetailedService leads;
    private final LeadFollowUpService followUps;

    public LeadOverviewService(DatabaseClient db, LeadDetailedService leads, LeadFollowUpService followUps) {
        this.db = db;
        this.leads = leads;
        this.followUps = followUps;
    }

    /** Empty when there is no such lead. */
    public Mono<Overview> find(Long leadId) {
        return leads
            .findForOverview(leadId)
            .flatMap(lead ->
                Mono.zip(reminders(leadId), followUps.findByLead(leadId).collectList(), history(leadId)).map(t ->
                    new Overview(lead, t.getT1(), t.getT2(), t.getT3())
                )
            );
    }

    private Mono<List<Reminder>> reminders(Long leadId) {
        return db
            .sql(
                "SELECT e.id, e.event_date, e.event_time, e.title, e.description, e.is_completed, " +
                    NAME +
                    "u.login, e.user_id) AS person " +
                    "FROM crm_events_reminders e LEFT JOIN jhi_user u ON LOWER(u.login) = LOWER(TRIM(e.user_id)) " +
                    "WHERE e.candidate_id = :lead ORDER BY e.event_date, e.event_time, e.id"
            )
            .bind("lead", leadId)
            .map(row ->
                new Reminder(
                    row.get("id", UUID.class),
                    row.get("event_date", LocalDate.class),
                    row.get("event_time", LocalTime.class),
                    row.get("title", String.class),
                    row.get("description", String.class),
                    row.get("person", String.class),
                    Boolean.TRUE.equals(row.get("is_completed", Boolean.class))
                )
            )
            .all()
            .collectList();
    }

    /** Newest first. Who the support staff are is not shown to the marketing team. */
    private Mono<List<HistoryLine>> history(Long leadId) {
        return db
            .sql(
                "SELECT a.created_at, a.action_type, a.summary, a.details, a.field_name, a.old_value, a.new_value, " +
                    NAME +
                    "a.user_name) AS person " +
                    "FROM lead_activity a LEFT JOIN jhi_user u ON LOWER(u.login) = LOWER(TRIM(a.user_name)) " +
                    "WHERE a.lead_id = :lead AND COALESCE(a.field_name, '') <> 'supportStaff' ORDER BY a.created_at DESC, a.id DESC"
            )
            .bind("lead", leadId)
            .map(row ->
                new HistoryLine(
                    row.get("created_at", Instant.class),
                    row.get("person", String.class),
                    row.get("action_type", String.class),
                    row.get("summary", String.class),
                    row.get("details", String.class),
                    row.get("field_name", String.class),
                    row.get("old_value", String.class),
                    row.get("new_value", String.class)
                )
            )
            .all()
            .collectList();
    }
}
