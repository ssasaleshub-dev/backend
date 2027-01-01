package com.salescrm.service;

import com.salescrm.domain.CrmEvent;
import com.salescrm.domain.CrmNotification;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.SupportStaffService.LeadRow;
import com.salescrm.service.dto.LeadActivityDTO;
import com.salescrm.service.util.LeadIdCrypto;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * Tasks on a lead: a reminder with a deadline that the marketing team gives to somebody of the staff. That person is told at
 * once, again when the deadline is changed, and an hour before it. Who gave the task is told when it is done.
 */
@Service
public class LeadTaskService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadTaskService.class);

    /** The event type of a task, and the type of the message about it. */
    public static final String TASK = "TASK";

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    /** So long before the deadline the person is reminded. */
    private static final int REMIND_BEFORE_MINUTES = 60;

    private final DatabaseClient db;
    private final SupportStaffService leads;
    private final AppSettingService settings;
    private final LeadActivityService activities;
    private final CrmNotificationService notifications;
    private final FirebasePushNotificationService push;

    public LeadTaskService(
        DatabaseClient db,
        SupportStaffService leads,
        AppSettingService settings,
        LeadActivityService activities,
        CrmNotificationService notifications,
        FirebasePushNotificationService push
    ) {
        this.db = db;
        this.leads = leads;
        this.settings = settings;
        this.activities = activities;
        this.notifications = notifications;
        this.push = push;
    }

    public static boolean isTask(CrmEvent event) {
        return TASK.equalsIgnoreCase(event.getEventType()) && event.getCandidateId() != null;
    }

    /** Somebody a task can be given to. */
    public record Assignee(String login, String name, String imageUrl) {}

    record Person(String login, String name, String imageUrl, Set<String> roles) {}

    /** Active staff who can open this lead, and then its support person. */
    public Mono<List<Assignee>> assignees(Long leadId) {
        Mono<List<Person>> people = db
            .sql(
                "SELECT u.login, u.first_name, u.last_name, u.image_url, STRING_AGG(a.authority_name, ',') AS roles FROM jhi_user u" +
                " JOIN jhi_user_authority a ON a.user_id = u.id WHERE u.activated" +
                " GROUP BY u.id, u.login, u.first_name, u.last_name, u.image_url ORDER BY u.first_name, u.login"
            )
            .map((row, meta) ->
                new Person(
                    row.get("login", String.class),
                    name(row.get("first_name", String.class), row.get("last_name", String.class), row.get("login", String.class)),
                    row.get("image_url", String.class),
                    Set.copyOf(Arrays.asList(row.get("roles", String.class).split(",")))
                )
            )
            .all()
            .collectList();
        Mono<Instant> cutoff = settings.staffLeadCutoff().defaultIfEmpty(Instant.EPOCH);
        return leads
            .leads(List.of(leadId))
            .next()
            .flatMap(lead -> Mono.zip(people, cutoff).map(t -> whoCanOpen(lead, t.getT1(), Instant.EPOCH.equals(t.getT2()) ? null : t.getT2())))
            .defaultIfEmpty(List.of());
    }

    static List<Assignee> whoCanOpen(LeadRow lead, List<Person> people, Instant cutoff) {
        List<Assignee> staff = new ArrayList<>();
        List<Assignee> support = new ArrayList<>();
        for (Person p : people) {
            LeadAccessScope scope = new LeadAccessScope(p.login(), p.roles(), cutoff);
            // Admins and the marketing team get no tasks; support staff can open only the leads given to them
            if (scope.isAdmin() || scope.isMarketing()) continue;
            boolean canOpen = scope.isSupport()
                ? p.login().equalsIgnoreCase(lead.support())
                : scope.canAccess(lead.visaType(), lead.assignedTo(), lead.created());
            if (canOpen) (scope.isSupport() ? support : staff).add(new Assignee(p.login(), p.name(), p.imageUrl()));
        }
        staff.addAll(support);
        return staff;
    }

    private static String name(String first, String last, String login) {
        String name = (Objects.toString(first, "") + " " + Objects.toString(last, "")).trim();
        return name.isEmpty() ? login : name;
    }

    /** Gives the login as it is written in the user list, or an error when this person cannot open the lead. */
    public Mono<String> checkAssignee(Long leadId, String login) {
        return assignees(leadId)
            .flatMapIterable(all -> all)
            .filter(a -> a.login().equalsIgnoreCase(Objects.toString(login, "").trim()))
            .next()
            .map(Assignee::login)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose somebody who can open this lead")));
    }

    /** Sets when the reminder for the deadline goes out. */
    public static void remindInTime(CrmEvent task) {
        task.setRemindBeforeMinutes(remindBefore(deadline(task.getEventDate(), task.getEventTime()), LocalDateTime.now(INDIA)));
    }

    /** An hour before; for a deadline that is nearer than that, at the deadline itself. */
    static int remindBefore(LocalDateTime deadline, LocalDateTime now) {
        return deadline.isAfter(now.plusMinutes(REMIND_BEFORE_MINUTES)) ? REMIND_BEFORE_MINUTES : 0;
    }

    /** What the reminder before the deadline says. */
    static String reminderText(CrmEvent task) {
        String text = Objects.toString(task.getDescription(), "").trim();
        return "Deadline " + when(deadline(task.getEventDate(), task.getEventTime())) + (text.isEmpty() ? "" : " \u00b7 " + text);
    }

    /** A new task: for the history, and for the person who has to do it. */
    public Mono<Void> given(CrmEvent task, String by) {
        return tell(task, by, null);
    }

    /**
     * Changes a task, or a reminder of somebody else, and tells that person about a new deadline.
     *
     * @param changes what is to be saved; with a user id the task goes to that person
     * @param save saves the other changes
     */
    public Mono<CrmEvent> change(CrmEvent old, CrmEvent changes, String by, Supplier<Mono<CrmEvent>> save) {
        String person = old.getUserId();
        LocalDateTime deadline = deadline(old.getEventDate(), old.getEventTime());
        String next = Objects.toString(changes.getUserId(), "").trim();
        boolean samePerson = next.isEmpty() || next.equalsIgnoreCase(person);
        LocalDateTime wanted = deadline(
            changes.getEventDate() == null ? old.getEventDate() : changes.getEventDate(),
            changes.getEventTime() == null ? old.getEventTime() : changes.getEventTime()
        );
        // Without a new deadline the time of the reminder stays; what the page leaves out comes in as 15 minutes
        changes.setRemindBeforeMinutes(isTask(old) && !deadline.equals(wanted) ? remindBefore(wanted, LocalDateTime.now(INDIA)) : null);
        Mono<Void> give = samePerson
            ? Mono.empty()
            : checkAssignee(old.getCandidateId(), next).flatMap(login ->
                  db
                      .sql("UPDATE crm_events_reminders SET user_id = :login, updated_at = now() WHERE id = :id")
                      .bind("login", login)
                      .bind("id", old.getId())
                      .then()
              );
        return give
            .then(Mono.defer(save))
            .flatMap(saved -> {
                if (!samePerson) return given(saved, by).thenReturn(saved);
                boolean moved = !deadline.equals(deadline(saved.getEventDate(), saved.getEventTime()));
                return moved ? tell(saved, by, deadline).thenReturn(saved) : Mono.just(saved);
            });
    }

    /** The task is done: for the history, and for the person who gave it. */
    public Mono<Void> completed(CrmEvent task, String by) {
        String text = Objects.toString(task.getDescription(), "").trim();
        return names(task, by)
            .flatMap(n -> {
                LeadActivityDTO line = new LeadActivityDTO();
                line.setLeadId(task.getCandidateId());
                line.setActionType("DATA_MODIFY");
                line.setFieldName("task");
                line.setSummary("Task completed");
                line.setDetails(text);
                return log(line)
                    .then(Mono.defer(() -> giver(task)))
                    // Nobody needs a message about what they did themselves
                    .filter(giver -> !giver.equalsIgnoreCase(by))
                    .flatMap(giver -> send(task, giver, "Task completed by " + n.by(), lead(n) + (text.isEmpty() ? "" : " \u00b7 " + text)));
            })
            .onErrorResume(e -> warn("message", e));
    }

    /** Who gave the task; nobody when that person has left. */
    private Mono<String> giver(CrmEvent task) {
        return db
            .sql("SELECT u.login FROM lead_reminder_setter m JOIN jhi_user u ON LOWER(u.login) = m.login AND u.activated WHERE m.event_id = :id")
            .bind("id", task.getId())
            .map((row, meta) -> row.get("login", String.class))
            .first();
    }

    private Mono<Void> log(LeadActivityDTO line) {
        return activities.logActivity(line).then().onErrorResume(e -> warn("history", e));
    }

    private static String lead(Names n) {
        return ((n.number() == null ? "Lead" : "Lead #" + n.number()) + " " + n.lead()).trim();
    }

    private static LocalDateTime deadline(LocalDate date, LocalTime time) {
        return LocalDateTime.of(date, time == null ? LocalTime.of(9, 0) : time.withSecond(0).withNano(0));
    }

    private static String when(LocalDateTime deadline) {
        return WHEN.format(deadline).replace("AM", "am").replace("PM", "pm");
    }

    private record Names(Long number, String lead, String by, String to) {}

    private Mono<Names> names(CrmEvent task, String by) {
        String person = "(SELECT COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), u.login) FROM jhi_user u WHERE LOWER(u.login) = LOWER(TRIM(:%s)) LIMIT 1)";
        return db
            .sql(
                "SELECT l.lead_number, c.full_name, " +
                person.formatted("by") +
                " AS by_name, " +
                person.formatted("to") +
                " AS to_name FROM lead l LEFT JOIN customer c ON c.id = l.customer_id WHERE l.id = :lead"
            )
            .bind("by", by)
            .bind("to", task.getUserId())
            .bind("lead", task.getCandidateId())
            .map((row, meta) ->
                new Names(
                    row.get("lead_number", Long.class),
                    Objects.toString(row.get("full_name", String.class), "").trim(),
                    Objects.toString(row.get("by_name", String.class), by),
                    Objects.toString(row.get("to_name", String.class), task.getUserId())
                )
            )
            .first();
    }

    /** The task is saved by now; a problem here is only logged. */
    private Mono<Void> tell(CrmEvent task, String by, LocalDateTime before) {
        String deadline = when(deadline(task.getEventDate(), task.getEventTime()));
        String text = Objects.toString(task.getDescription(), "").trim();
        return names(task, by)
            .flatMap(n -> {
                LeadActivityDTO line = new LeadActivityDTO();
                line.setLeadId(task.getCandidateId());
                line.setActionType("DATA_MODIFY");
                line.setFieldName("task");
                line.setSummary(before == null ? "Task given to " + n.to() : "Deadline changed for " + n.to());
                line.setDetails(before == null ? "Deadline " + deadline + (text.isEmpty() ? "" : "\n" + text) : when(before) + " to " + deadline);
                // Nobody needs a message about what they did themselves
                if (by.equalsIgnoreCase(task.getUserId())) return log(line);
                String title = before == null ? "New task from " + n.by() : "Deadline changed by " + n.by();
                String body = lead(n) + " \u00b7 Deadline " + deadline + (text.isEmpty() ? "" : " \u00b7 " + text);
                return log(line).then(Mono.defer(() -> send(task, task.getUserId(), title, body)));
            })
            .onErrorResume(e -> warn("message", e));
    }

    private Mono<Void> send(CrmEvent task, String login, String title, String body) {
        String token = LeadIdCrypto.encrypt(task.getCandidateId());
        // The lead, and then something of its own: each change is a message of its own
        String ref = token + "." + UUID.randomUUID().toString().substring(0, 8);
        try {
            push.sendPushNotification(
                login,
                title,
                body,
                Map.of(
                    "type", TASK,
                    "referenceId", ref,
                    "referenceType", TASK,
                    "route", "/leads/" + token,
                    "leadId", String.valueOf(task.getCandidateId()),
                    "title", title,
                    "message", body
                )
            );
        } catch (Exception e) {
            LOG.warn("Task push was not sent: {}", e.getMessage());
        }
        CrmNotification message = new CrmNotification();
        message.setUserId(login);
        message.setTitle(title);
        message.setMessage(body);
        message.setType(TASK);
        message.setReferenceId(ref);
        message.setReferenceType(TASK);
        message.setIsRead(Boolean.FALSE);
        message.setCreatedAt(Instant.now());
        return notifications.createNotification(message).then().onErrorResume(e -> warn("notification", e));
    }

    private static Mono<Void> warn(String what, Throwable e) {
        LOG.warn("Task {} was not saved: {}", what, e.getMessage());
        return Mono.empty();
    }
}
