package com.salescrm.service;

import com.salescrm.domain.LeadActivity;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.repository.LeadActivityRepository;
import com.salescrm.security.SecurityUtils;
import com.salescrm.service.dto.LeadActivityDTO;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Writes every change of a lead's stage and responsible person into its history, whichever page or app made it.
 * A problem here is only logged: the change itself is already saved.
 */
@Service
public class LeadChangeLogService {

    public static final String STAGE_CHANGED = "Stage changed";
    public static final String PERSON_CHANGED = "Responsible changed";

    private static final Logger LOG = LoggerFactory.getLogger(LeadChangeLogService.class);
    private static final String STATUS = "status";
    private static final String ASSIGNED_TO = "assignedTo";
    private static final String NOBODY = "Not assigned";
    /** Some pages send their own line for the same change right after it. */
    private static final Duration SAME_CHANGE = Duration.ofMinutes(1);

    /** As on the website. */
    private static final Map<LeadStatus, String> STAGES = Map.of(
        LeadStatus.CREATED,
        "New Lead",
        LeadStatus.CONTACTED,
        "Contacted",
        LeadStatus.QUALIFIED,
        "Qualified",
        LeadStatus.COUNSELLING_COMPLETED,
        "Counselling Completed",
        LeadStatus.PROPOSAL_SENT,
        "Documents Received",
        LeadStatus.NEGOTIATION,
        "Application Started",
        LeadStatus.CONVERTED,
        "Admission Confirmed",
        LeadStatus.WON,
        "Visa Success",
        LeadStatus.LOST,
        "Lost"
    );

    /** What a lead has now. {@code person} is a login, {@code personName} the name to show. */
    private record State(LeadStatus status, String person, String personName) {}

    private final DatabaseClient db;
    private final LeadActivityService activities;
    private final LeadActivityRepository activityRepository;

    public LeadChangeLogService(DatabaseClient db, LeadActivityService activities, LeadActivityRepository activityRepository) {
        this.db = db;
        this.activities = activities;
        this.activityRepository = activityRepository;
    }

    /** Runs the update and then notes what it changed. The answer, or the error, of the update stays the same. */
    public <T> Mono<T> track(Long leadId, Mono<T> update) {
        return read(leadId).flatMap(before -> update.flatMap(result -> note(leadId, before).thenReturn(result)));
    }

    /** For a stage that was changed outside {@link #track}. */
    public Mono<Void> stageChanged(Long leadId, LeadStatus from, LeadStatus to) {
        if (to == null || to == from) {
            return Mono.empty();
        }
        String old = stage(from);
        return write(leadId, "STATUS_CHANGE", STAGE_CHANGED, old + " to " + stage(to), STATUS, old, stage(to)).onErrorResume(e ->
            warn(leadId, e)
        );
    }

    /**
     * A page's own line about a change that was just noted here takes the place of that note, so the change is in the history once.
     *
     * @return the changed line, or empty when there is none and the page's line must be saved as usual
     */
    public Mono<LeadActivity> replaceOwnNote(LeadActivityDTO line, String login) {
        if (!STATUS.equals(line.getFieldName()) && !ASSIGNED_TO.equals(line.getFieldName())) {
            return Mono.empty();
        }
        Instant since = Instant.now().minus(SAME_CHANGE);
        return activityRepository
            .findAllByLeadIdOrderByCreatedAtDesc(line.getLeadId())
            .filter(a -> STAGE_CHANGED.equals(a.getSummary()) || PERSON_CHANGED.equals(a.getSummary()))
            .filter(a -> line.getFieldName().equals(a.getFieldName()) && login.equalsIgnoreCase(a.getUserName()))
            .filter(a -> a.getCreatedAt() != null && a.getCreatedAt().isAfter(since))
            .next()
            .flatMap(a -> {
                a.setSummary(line.getSummary());
                a.setDetails(line.getDetails());
                a.setOldValue(line.getOldValue());
                a.setNewValue(line.getNewValue());
                if (line.getCreatedAt() != null) {
                    a.setCreatedAt(line.getCreatedAt());
                }
                return activityRepository.save(a);
            })
            .onErrorResume(e -> warn(line.getLeadId(), e).then(Mono.empty()));
    }

    private Mono<Optional<State>> read(Long leadId) {
        return Mono.defer(() -> query(leadId))
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .onErrorResume(e -> warn(leadId, e).thenReturn(Optional.<State>empty()));
    }

    private Mono<State> query(Long leadId) {
        return db
            .sql(
                "SELECT l.status, TRIM(COALESCE(p.assigned_to, '')) AS person, " +
                "COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), TRIM(COALESCE(p.assigned_to, ''))) AS person_name " +
                "FROM lead l LEFT JOIN lead_preference p ON p.lead_id = l.id " +
                "LEFT JOIN jhi_user u ON LOWER(u.login) = LOWER(TRIM(p.assigned_to)) WHERE l.id = :lead ORDER BY p.id LIMIT 1"
            )
            .bind("lead", leadId)
            .map(row ->
                new State(
                    row.get("status", String.class) == null ? null : LeadStatus.valueOf(row.get("status", String.class)),
                    nobodyAsEmpty(row.get("person", String.class)),
                    nobodyAsEmpty(row.get("person_name", String.class))
                )
            )
            .one();
    }

    private Mono<Void> note(Long leadId, Optional<State> old) {
        if (old.isEmpty()) {
            return Mono.empty();
        }
        State before = old.get();
        return read(leadId)
            .flatMap(Mono::justOrEmpty)
            .flatMap(after ->
                stageChanged(leadId, before.status(), after.status()).then(Mono.defer(() -> personChanged(leadId, before, after)))
            )
            .onErrorResume(e -> warn(leadId, e));
    }

    private Mono<Void> personChanged(Long leadId, State before, State after) {
        if (before.person().equalsIgnoreCase(after.person())) {
            return Mono.empty();
        }
        return write(
            leadId,
            "ASSIGNMENT",
            PERSON_CHANGED,
            shown(before.personName()) + " to " + shown(after.personName()),
            ASSIGNED_TO,
            shown(before.person()),
            shown(after.person())
        );
    }

    private Mono<Void> write(Long leadId, String type, String title, String text, String field, String from, String to) {
        return SecurityUtils.getCurrentUserLogin()
            .defaultIfEmpty("system")
            .flatMap(login -> {
                LeadActivityDTO line = new LeadActivityDTO();
                line.setLeadId(leadId);
                line.setUserName(login);
                line.setActionType(type);
                line.setSummary(title);
                line.setDetails(text);
                line.setFieldName(field);
                line.setOldValue(from);
                line.setNewValue(to);
                return activities.logActivity(line);
            })
            .then();
    }

    private static String stage(LeadStatus status) {
        return status == null ? "Not set" : STAGES.get(status);
    }

    /** Older leads may have the word instead of nothing. */
    private static String nobodyAsEmpty(String person) {
        return person == null || "unassigned".equalsIgnoreCase(person) ? "" : person;
    }

    private static String shown(String person) {
        return person.isEmpty() ? NOBODY : person;
    }

    private static Mono<Void> warn(Long leadId, Throwable e) {
        LOG.warn("A change of lead {} is not in its history: {}", leadId, e.getMessage());
        return Mono.empty();
    }
}
