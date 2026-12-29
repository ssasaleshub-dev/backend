package com.salescrm.service;

import com.salescrm.service.dto.LeadFollowUpDTO;
import io.r2dbc.spi.Readable;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Follow-ups 1 to 6 of a lead. Everyone who can open the lead sees and changes the same ones.
 * One with a date in the future and feedback has a reminder, which is moved or removed together with it.
 */
@Service
public class LeadFollowUpService {

    public static final int STEPS = 6;
    public static final int MAX_FEEDBACK = 4000;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime DEFAULT_TIME = LocalTime.of(10, 0);

    private final DatabaseClient db;
    private final Clock clock;

    @Autowired
    public LeadFollowUpService(DatabaseClient db) {
        this(db, Clock.systemUTC());
    }

    LeadFollowUpService(DatabaseClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** What is stored now. {@code reminderId} stays when somebody deleted that reminder; {@code reminderExists} is then false. */
    private record Stored(LocalDate date, LocalTime time, UUID reminderId, boolean reminderExists) {}

    private static final String READ =
        "SELECT f.lead_id, f.step, f.follow_up_date, f.follow_up_time, f.feedback, " +
        "COALESCE(NOT e.is_completed AND NOT e.notification_sent, FALSE) AS reminder " +
        "FROM lead_follow_up f LEFT JOIN crm_events_reminders e ON e.id = f.reminder_id ";

    private static LeadFollowUpDTO toDto(Readable row) {
        return new LeadFollowUpDTO(
            row.get("step", Integer.class),
            row.get("follow_up_date", LocalDate.class),
            row.get("follow_up_time", LocalTime.class),
            row.get("feedback", String.class),
            Boolean.TRUE.equals(row.get("reminder", Boolean.class))
        );
    }

    /** The filled-in follow-ups, in order. */
    public Flux<LeadFollowUpDTO> findByLead(Long leadId) {
        return db.sql(READ + "WHERE f.lead_id = :lead ORDER BY f.step").bind("lead", leadId).map(LeadFollowUpService::toDto).all();
    }

    /** The filled-in follow-ups of every lead that has any, by lead id. */
    public Mono<Map<Long, List<LeadFollowUpDTO>>> findAll() {
        return db
            .sql(READ + "ORDER BY f.lead_id, f.step")
            .map(row -> Map.entry(row.get("lead_id", Long.class), toDto(row)))
            .all()
            .collect(
                Collectors.groupingBy(Map.Entry::getKey, LinkedHashMap::new, Collectors.mapping(Map.Entry::getValue, Collectors.toList()))
            );
    }

    /** The reminder a lead is waiting for: when, what, and whose it is. */
    public record NextActivity(LocalDate date, LocalTime time, String title, String person) {}

    /** One open reminder for every lead that has any: the nearest one to come, or else the last one that is overdue. By lead id. */
    public Mono<Map<Long, NextActivity>> nextActivities() {
        return db
            .sql(
                "SELECT DISTINCT ON (e.candidate_id) e.candidate_id, e.event_date, e.event_time, e.title, " +
                "COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), u.login, e.user_id) AS person " +
                "FROM (SELECT r.*, r.event_date + COALESCE(r.event_time, TIME '09:00') AS due FROM crm_events_reminders r " +
                "WHERE r.candidate_id IS NOT NULL AND r.is_completed IS NOT TRUE) e " +
                "LEFT JOIN jhi_user u ON LOWER(u.login) = LOWER(TRIM(e.user_id)) " +
                "ORDER BY e.candidate_id, (e.due >= :now) DESC, CASE WHEN e.due >= :now THEN e.due END, e.due DESC, e.id"
            )
            .bind("now", LocalDateTime.now(clock.withZone(IST)))
            .map(row ->
                Map.entry(
                    row.get("candidate_id", Long.class),
                    new NextActivity(
                        row.get("event_date", LocalDate.class),
                        row.get("event_time", LocalTime.class),
                        row.get("title", String.class),
                        row.get("person", String.class)
                    )
                )
            )
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    /**
     * Saves only the follow-ups in the list, all or none; the others stay as they are.
     *
     * @param login who saves; gets the reminder when the lead has no responsible person
     */
    @Transactional
    public Mono<Void> save(Long leadId, List<LeadFollowUpDTO> changes, String login) {
        return Flux.fromIterable(changes).concatMap(c -> saveOne(leadId, c, login)).then();
    }

    private Mono<Void> saveOne(Long leadId, LeadFollowUpDTO change, String login) {
        String feedback = change.feedback() == null || change.feedback().isBlank() ? null : change.feedback().trim();
        LocalDate date = change.date();
        LocalTime time = date == null ? null : change.time() == null ? DEFAULT_TIME : change.time().truncatedTo(ChronoUnit.MINUTES);
        return db
            .sql(
                "SELECT f.follow_up_date, f.follow_up_time, f.reminder_id, e.id IS NOT NULL AS reminder_exists " +
                "FROM lead_follow_up f LEFT JOIN crm_events_reminders e ON e.id = f.reminder_id WHERE f.lead_id = :lead AND f.step = :step"
            )
            .bind("lead", leadId)
            .bind("step", change.step())
            .map(row ->
                new Stored(
                    row.get("follow_up_date", LocalDate.class),
                    row.get("follow_up_time", LocalTime.class),
                    row.get("reminder_id", UUID.class),
                    Boolean.TRUE.equals(row.get("reminder_exists", Boolean.class))
                )
            )
            .one()
            .defaultIfEmpty(new Stored(null, null, null, false))
            .flatMap(old ->
                saveReminder(leadId, change.step(), date, time, feedback, old, login)
                    .map(Optional::of)
                    .defaultIfEmpty(Optional.empty())
                    .flatMap(reminder -> store(leadId, change.step(), date, time, feedback, reminder.orElse(null)))
            );
    }

    private Mono<Void> store(Long leadId, int step, LocalDate date, LocalTime time, String feedback, UUID reminderId) {
        if (date == null && feedback == null) {
            return db
                .sql("DELETE FROM lead_follow_up WHERE lead_id = :lead AND step = :step")
                .bind("lead", leadId)
                .bind("step", step)
                .then();
        }
        DatabaseClient.GenericExecuteSpec sql = db
            .sql(
                "INSERT INTO lead_follow_up (lead_id, step, follow_up_date, follow_up_time, feedback, reminder_id) " +
                "VALUES (:lead, :step, :date, :time, :feedback, :reminder) " +
                "ON CONFLICT (lead_id, step) DO UPDATE SET follow_up_date = EXCLUDED.follow_up_date, " +
                "follow_up_time = EXCLUDED.follow_up_time, feedback = EXCLUDED.feedback, reminder_id = EXCLUDED.reminder_id"
            )
            .bind("lead", leadId)
            .bind("step", step);
        sql = date == null ? sql.bindNull("date", LocalDate.class) : sql.bind("date", date);
        sql = time == null ? sql.bindNull("time", LocalTime.class) : sql.bind("time", time);
        sql = feedback == null ? sql.bindNull("feedback", String.class) : sql.bind("feedback", feedback);
        sql = reminderId == null ? sql.bindNull("reminder", UUID.class) : sql.bind("reminder", reminderId);
        return sql.then();
    }

    /** The reminder belongs to the responsible person; who set it is kept beside it. */
    private Mono<Void> noteSetter(UUID id, String login) {
        return db
            .sql(
                "INSERT INTO lead_reminder_setter (event_id, login) SELECT e.id, LOWER(:login) FROM crm_events_reminders e WHERE e.id = :id " +
                "ON CONFLICT (event_id) DO UPDATE SET login = EXCLUDED.login"
            )
            .bind("login", login)
            .bind("id", id)
            .then();
    }

    /** Makes, moves or removes the reminder; gives the id to keep with the follow-up, or nothing. */
    private Mono<UUID> saveReminder(Long leadId, int step, LocalDate date, LocalTime time, String feedback, Stored old, String login) {
        boolean moved = !Objects.equals(date, old.date()) || !Objects.equals(time, old.time());
        boolean wanted = date != null && feedback != null && date.atTime(time).isAfter(LocalDateTime.now(clock.withZone(IST)));
        Mono<UUID> keep = Mono.justOrEmpty(old.reminderId());

        if (!wanted) {
            // Feedback written after the reminder rang: nothing to do
            boolean stillValid = !moved && date != null && feedback != null;
            if (stillValid || !old.reminderExists()) return stillValid ? keep : Mono.empty();
            return db
                .sql("DELETE FROM crm_events_reminders WHERE id = :id AND is_completed = FALSE AND notification_sent = FALSE")
                .bind("id", old.reminderId())
                .then()
                .then(Mono.empty());
        }
        if (!moved && old.reminderExists()) {
            return db
                .sql("UPDATE crm_events_reminders SET description = :text, updated_at = now() WHERE id = :id")
                .bind("text", feedback)
                .bind("id", old.reminderId())
                .then()
                .then(keep);
        }
        // Somebody deleted the reminder on purpose; it comes back only with a new date or time
        if (!moved && old.reminderId() != null) return keep;

        UUID id = old.reminderExists() ? old.reminderId() : UUID.randomUUID();
        return db
            .sql(
                "INSERT INTO crm_events_reminders (id, user_id, title, description, event_date, event_time, event_type, priority, " +
                "candidate_id, candidate_name, is_completed, notification_sent, remind_before_minutes, created_at, updated_at) " +
                "SELECT :id, CASE WHEN LOWER(COALESCE(TRIM(p.assigned_to), '')) IN ('', 'unassigned', 'general pool') THEN :login ELSE p.assigned_to END, " +
                "LEFT(:title || ' with ' || COALESCE(NULLIF(TRIM(c.full_name), ''), 'Candidate'), 255), :text, :date, :time, 'FOLLOWUP', 'MEDIUM', " +
                "l.id, LEFT(c.full_name, 255), FALSE, FALSE, 0, now(), now() " +
                "FROM lead l LEFT JOIN customer c ON c.id = l.customer_id LEFT JOIN lead_preference p ON p.lead_id = l.id WHERE l.id = :lead LIMIT 1 " +
                "ON CONFLICT (id) DO UPDATE SET user_id = EXCLUDED.user_id, title = EXCLUDED.title, description = EXCLUDED.description, " +
                "event_date = EXCLUDED.event_date, event_time = EXCLUDED.event_time, is_completed = FALSE, notification_sent = FALSE, updated_at = now()"
            )
            .bind("id", id)
            .bind("login", login)
            .bind("title", "Follow-up " + step)
            .bind("text", feedback)
            .bind("date", date)
            .bind("time", time)
            .bind("lead", leadId)
            .then()
            .then(noteSetter(id, login))
            .thenReturn(id);
    }
}
