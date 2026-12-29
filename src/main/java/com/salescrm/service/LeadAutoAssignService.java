package com.salescrm.service;

import com.salescrm.domain.Authority;
import com.salescrm.domain.LeadPreference;
import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.security.SecurityUtils;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Gives a new lead its responsible person: the one named for the lead's program in program_person.
 * Without one there (or no longer active): the active staff member whose role covers the program. When several
 * people hold the role they take turns. A lead with no program, or one that nobody has the role for,
 * goes to the person who handles the most programs. A lead that already has a person is left alone,
 * and a problem here never stops the lead from being saved.
 */
@Service
public class LeadAutoAssignService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadAutoAssignService.class);
    private static final int MAX_USERS = 1000;
    /** An import saves many leads in a row; the user list is not read again for each of them. */
    private static final Duration KEEP_STAFF = Duration.ofSeconds(30);

    private final UserRepository userRepository;
    private final DatabaseClient db;
    private static final Set<String> PROGRAM_ROLES = Set.of(
        AuthoritiesConstants.WORK_VISA,
        AuthoritiesConstants.STUDY_VISA,
        AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION,
        AuthoritiesConstants.LLB,
        AuthoritiesConstants.MBA,
        AuthoritiesConstants.MPHARM,
        AuthoritiesConstants.MPT
    );
    private volatile StaffList staffList;

    private record Staff(String login, Set<String> roles) {
        long programs() {
            return roles.stream().filter(PROGRAM_ROLES::contains).count();
        }
    }

    /** An old lead that got its person from the one-time update, and when. */
    public record OldLead(String assignedTo, Instant assignedAt) {}

    private record StaffList(Instant readAt, List<Staff> staff, Map<String, String> programPeople) {}

    public LeadAutoAssignService(UserRepository userRepository, DatabaseClient db) {
        this.userRepository = userRepository;
        this.db = db;
    }

    /** The same preference, with a responsible person when one could be found. Never empty, never an error. */
    public Mono<LeadPreference> fill(LeadPreference pref) {
        String role = LeadAccessScope.roleFor(pref.getVisaType());
        if (pref.getAssignedTo() != null && !pref.getAssignedTo().isBlank()) {
            return Mono.just(pref);
        }
        return activeStaff()
            .map(list -> peopleFor(role, list))
            .flatMap(this::nextOf)
            .doOnNext(pref::setAssignedTo)
            .thenReturn(pref)
            .onErrorResume(e -> {
                LOG.warn("No responsible person was set for a new lead: {}", e.getMessage());
                return Mono.just(pref);
            });
    }

    /**
     * The leads of someone who left go to the person of each lead's program.
     *
     * @param deleted true: the account is gone, all leads move; false: the person is now an admin, leads given to them by hand or added by them (external_id lead_...) stay
     * @return how many leads moved; a problem here is only logged
     */
    public Mono<Long> handOver(String login, boolean deleted) {
        staffList = null;
        String byHand = deleted
            ? ""
            : " AND NOT EXISTS (SELECT 1 FROM lead_activity h WHERE h.lead_id = lead_preference.lead_id" +
            " AND (h.action_type = 'ASSIGNMENT' OR h.field_name = 'assignedTo'))" +
            " AND NOT EXISTS (SELECT 1 FROM lead l WHERE l.id = lead_preference.lead_id AND LEFT(COALESCE(l.external_id, ''), 5) = 'lead_')";
        return activeStaff()
            .flatMap(list ->
                db
                    .sql(
                        "SELECT lead_id, COALESCE(visa_type, '') AS visa_type FROM lead_preference" +
                        " WHERE lead_id IS NOT NULL AND LOWER(assigned_to) = :login" +
                        byHand
                    )
                    .bind("login", login.toLowerCase(Locale.ROOT))
                    .map((row, meta) -> Map.entry(row.get("lead_id", Long.class), row.get("visa_type", String.class)))
                    .all()
                    .collectList()
                    .flatMap(leads -> {
                        Map<String, List<Long>> byPerson = new HashMap<>();
                        leads.forEach(lead ->
                            peopleFor(LeadAccessScope.roleFor(lead.getValue()), list)
                                .stream()
                                .findFirst()
                                .filter(person -> !person.equalsIgnoreCase(login))
                                .ifPresent(person -> byPerson.computeIfAbsent(person, k -> new ArrayList<>()).add(lead.getKey()))
                        );
                        return Flux.fromIterable(byPerson.entrySet())
                            .concatMap(e ->
                                Flux.fromIterable(e.getValue())
                                    .buffer(500)
                                    .concatMap(ids -> move(ids, e.getKey()).flatMap(moved -> note(ids, login, e.getKey()).thenReturn(moved)))
                            )
                            .reduce(0L, Long::sum);
                    })
            )
            .doOnNext(moved -> LOG.info("{} leads of {} went to the person of their program", moved, login))
            .onErrorResume(e -> {
                LOG.warn("Leads of {} could not be handed over: {}", login, e.getMessage());
                return Mono.just(0L);
            });
    }

    /** Both in one statement: the lead is noted too, so the new person gets no closing date alerts from before today. */
    private Mono<Long> move(List<Long> leadIds, String person) {
        return db
            .sql(
                "WITH noted AS (" +
                "INSERT INTO lead_auto_assigned (lead_id, assigned_to)" +
                " SELECT lead_id, CAST(:person AS VARCHAR) FROM lead_preference WHERE lead_id IN (:ids)" +
                " ON CONFLICT (lead_id) DO UPDATE SET assigned_to = EXCLUDED.assigned_to, assigned_at = now()" +
                " RETURNING lead_id)" +
                " UPDATE lead_preference SET assigned_to = CAST(:person AS VARCHAR) FROM noted WHERE lead_preference.lead_id = noted.lead_id"
            )
            .bind("person", person)
            .bind("ids", leadIds)
            .fetch()
            .rowsUpdated();
    }

    /**
     * Each moved lead gets a line in its history. Not as "assignedTo" or "ASSIGNMENT": those mean that somebody chose
     * the person by hand, and {@link #handOver} leaves such leads alone.
     */
    private Mono<Void> note(List<Long> leadIds, String from, String person) {
        String name =
            "COALESCE((SELECT NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), '') FROM jhi_user u" +
            " WHERE LOWER(u.login) = LOWER(%1$s) LIMIT 1), %1$s)";
        String old = "CAST(:from AS VARCHAR)";
        String now = "CAST(:person AS VARCHAR)";
        return SecurityUtils.getCurrentUserLogin()
            .defaultIfEmpty("system")
            .flatMap(by ->
                db
                    .sql(
                        "INSERT INTO lead_activity (lead_id, user_name, action_type, summary, details, field_name, old_value, new_value, created_at)" +
                        " SELECT l.id, :by, 'DATA_MODIFY', 'Responsible changed automatically', " +
                        name.formatted(old) + " || ' to ' || " + name.formatted(now) +
                        ", 'responsible', " + old + ", " + now + ", now() FROM lead l WHERE l.id IN (:ids)"
                    )
                    .bind("by", by)
                    .bind("from", from)
                    .bind("person", person)
                    .bind("ids", leadIds)
                    .then()
            )
            .onErrorResume(e -> {
                LOG.warn("Moved leads are not in their history: {}", e.getMessage());
                return Mono.empty();
            });
    }

    private static List<String> peopleFor(String role, StaffList list) {
        List<Staff> all = list.staff();
        String named = list.programPeople().get(role == null ? "OTHER" : role);
        List<String> main = all.stream().map(Staff::login).filter(l -> l.equalsIgnoreCase(named)).toList();
        if (!main.isEmpty()) {
            return main;
        }
        List<String> people = all.stream().filter(s -> role != null && s.roles().contains(role)).map(Staff::login).toList();
        if (!people.isEmpty()) {
            return people;
        }
        // Someone with a single program is not given the leads of the others
        return all
            .stream()
            .filter(s -> s.programs() > 1)
            .sorted(Comparator.comparingLong(Staff::programs).reversed())
            .limit(1)
            .map(Staff::login)
            .toList();
    }

    /** The program (its role, or OTHER) and the login of its responsible person. */
    Mono<Map<String, String>> programPeople() {
        return db
            .sql("SELECT program, login FROM program_person")
            .map((row, meta) -> Map.entry(row.get("program", String.class), row.get("login", String.class)))
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    /** The leads that got their person from the one-time update or a hand over. */
    public Mono<Map<Long, OldLead>> oldLeads() {
        return db
            .sql("SELECT lead_id, assigned_to, assigned_at FROM lead_auto_assigned")
            .map((row, meta) ->
                Map.entry(row.get("lead_id", Long.class), new OldLead(row.get("assigned_to", String.class), row.get("assigned_at", Instant.class)))
            )
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    private Mono<StaffList> activeStaff() {
        StaffList kept = staffList;
        if (kept != null && kept.readAt().plus(KEEP_STAFF).isAfter(Instant.now())) {
            return Mono.just(kept);
        }
        return userRepository
            .findAllWithAuthorities(PageRequest.of(0, MAX_USERS))
            .filter(User::isActivated)
            .map(u -> new Staff(u.getLogin(), u.getAuthorities().stream().map(Authority::getName).collect(Collectors.toSet())))
            .filter(s -> !s.roles().contains(AuthoritiesConstants.ADMIN) && !s.roles().contains(AuthoritiesConstants.SUPER_ADMIN))
            // Support staff get leads only from their staff member or an admin
            .filter(s -> !s.roles().contains(AuthoritiesConstants.SUPPORT_STAFF))
            .filter(s -> !s.roles().contains(AuthoritiesConstants.MARKETING))
            .collectList()
            .zipWith(programPeople(), (staff, people) -> new StaffList(Instant.now(), staff, people))
            .doOnNext(list -> staffList = list);
    }

    /** The one who has waited longest for a lead; someone new goes first. */
    private Mono<String> nextOf(List<String> logins) {
        if (logins.size() < 2) {
            return Mono.justOrEmpty(logins.stream().findFirst());
        }
        List<String> lower = logins.stream().map(l -> l.toLowerCase(Locale.ROOT)).toList();
        return db
            .sql("SELECT LOWER(assigned_to) AS login, MAX(id) AS last_id FROM lead_preference WHERE LOWER(assigned_to) IN (:logins) GROUP BY 1")
            .bind("logins", lower)
            .map((row, meta) -> Map.entry(row.get("login", String.class), row.get("last_id", Long.class)))
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue, HashMap::new)
            .map(last ->
                logins.stream().min(Comparator.comparingLong(l -> last.getOrDefault(l.toLowerCase(Locale.ROOT), 0L))).orElseThrow()
            );
    }
}
