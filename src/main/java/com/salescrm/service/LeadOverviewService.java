package com.salescrm.service;

import com.salescrm.service.dto.LeadDetailedDTO;
import com.salescrm.service.dto.LeadFollowUpDTO;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * One lead with its reminders, follow-ups and history. Used by the marketing team's lead page.
 * Who may ask for it is decided by the endpoint.
 */
@Service
public class LeadOverviewService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadOverviewService.class);

    /**
     * A reminder set on the lead. {@code done} is true once somebody marked it as completed. {@code person} (with the login) has to
     * do it, {@code owner} set it.
     */
    public record Reminder(
        UUID id,
        LocalDate date,
        LocalTime time,
        String title,
        String text,
        String person,
        boolean done,
        String login,
        String owner,
        Instant created
    ) {}

    /** One line of the lead's history. Calls are in here too: every call writes its own line. */
    public record HistoryLine(Instant at, String person, String type, String title, String text, String field, String from, String to) {}

    /** {@code assignees}: who can get a task on this lead. */
    public record Overview(
        LeadDetailedDTO lead,
        List<Reminder> reminders,
        List<LeadFollowUpDTO> followUps,
        List<HistoryLine> history,
        List<LeadTaskService.Assignee> assignees
    ) {}

    private static final String NAME = "COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), ";

    private final DatabaseClient db;
    private final LeadDetailedService leads;
    private final LeadFollowUpService followUps;
    private final LeadTaskService tasks;

    public LeadOverviewService(DatabaseClient db, LeadDetailedService leads, LeadFollowUpService followUps, LeadTaskService tasks) {
        this.db = db;
        this.leads = leads;
        this.followUps = followUps;
        this.tasks = tasks;
    }

    /** Empty when there is no such lead. */
    public Mono<Overview> find(Long leadId) {
        return leads
            .findForOverview(leadId)
            .flatMap(lead ->
                Mono.zip(reminders(leadId), followUps.findByLead(leadId).collectList(), history(leadId), assignees(leadId)).map(t ->
                    new Overview(lead, t.getT1(), t.getT2(), t.getT3(), t.getT4())
                )
            );
    }

    private Mono<List<Reminder>> reminders(Long leadId) {
        return db
            .sql(
                "SELECT e.id, e.event_date, e.event_time, e.title, e.description, e.is_completed, " +
                    NAME +
                    "u.login, e.user_id) AS person, e.user_id, e.created_at, " +
                    "COALESCE(NULLIF(TRIM(CONCAT(s.first_name, ' ', s.last_name)), ''), m.login) AS owner " +
                    "FROM crm_events_reminders e LEFT JOIN jhi_user u ON LOWER(u.login) = LOWER(TRIM(e.user_id)) " +
                    "LEFT JOIN lead_reminder_setter m ON m.event_id = e.id LEFT JOIN jhi_user s ON LOWER(s.login) = m.login " +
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
                    Boolean.TRUE.equals(row.get("is_completed", Boolean.class)),
                    row.get("user_id", String.class),
                    // Without a note of who set it, the person set it for themselves
                    row.get("owner", String.class) == null ? row.get("person", String.class) : row.get("owner", String.class),
                    utc(row.get("created_at", LocalDateTime.class))
                )
            )
            .all()
            .collectList();
    }

    /** Without them the page still opens, only no new task can be given. */
    private Mono<List<LeadTaskService.Assignee>> assignees(Long leadId) {
        return tasks.assignees(leadId).onErrorResume(e -> {
            LOG.warn("Who can get a task on lead {} could not be read: {}", leadId, e.getMessage());
            return Mono.just(List.of());
        });
    }

    private static Instant utc(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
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
