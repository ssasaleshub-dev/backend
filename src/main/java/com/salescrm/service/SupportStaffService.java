package com.salescrm.service;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Support staff: people who work under one staff member and see only the leads given to them.
 * A lead counts as given to a support person only while that person is active and works under the
 * lead's responsible person, so a lead that moves to someone else needs no cleaning up.
 */
@Service
public class SupportStaffService {

    private static final Logger LOG = LoggerFactory.getLogger(SupportStaffService.class);

    /** lead_id and login of every lead that is with a support person now. */
    static final String GIVEN =
        "SELECT DISTINCT g.lead_id, g.login FROM lead_support g" +
        " JOIN support_staff s ON s.login = g.login" +
        " JOIN lead_preference sp ON sp.lead_id = g.lead_id AND LOWER(TRIM(sp.assigned_to)) = s.staff_login" +
        " JOIN jhi_user su ON LOWER(su.login) = g.login AND su.activated" +
        " JOIN jhi_user_authority sa ON sa.user_id = su.id AND sa.authority_name = 'ROLE_SUPPORT_STAFF'";

    private final DatabaseClient db;

    public SupportStaffService(DatabaseClient db) {
        this.db = db;
    }

    public record SupportPerson(String login, String firstName, String lastName, String imageUrl, String staffLogin) {
        public String name() {
            String name = ((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)).trim();
            return name.isEmpty() ? login : name;
        }
    }

    static String clean(String login) {
        return login == null ? "" : login.trim().toLowerCase(Locale.ROOT);
    }

    /** The leads this support person may see. An error is passed on: no lead is ever shown because of one. */
    public Mono<Set<Long>> leadIdsOf(String login) {
        return db
            .sql("SELECT lead_id FROM (" + GIVEN + ") x WHERE login = :login")
            .bind("login", clean(login))
            .map((row, meta) -> row.get("lead_id", Long.class))
            .all()
            .collect(Collectors.toSet());
    }

    /** Lead id and its support person, for lists. A problem here only leaves the field empty. */
    public Mono<Map<Long, String>> byLead() {
        return db
            .sql(GIVEN)
            .map((row, meta) -> Map.entry(row.get("lead_id", Long.class), row.get("login", String.class)))
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue)
            .onErrorResume(e -> {
                LOG.warn("Support staff of the leads could not be read: {}", e.getMessage());
                return Mono.just(Map.of());
            });
    }

    /** The support person of one lead, or empty. */
    public Mono<String> ofLead(Long leadId) {
        return db
            .sql("SELECT login FROM (" + GIVEN + ") x WHERE lead_id = :lead")
            .bind("lead", leadId)
            .map((row, meta) -> row.get("login", String.class))
            .first()
            .onErrorResume(e -> {
                LOG.warn("Support staff of lead {} could not be read: {}", leadId, e.getMessage());
                return Mono.empty();
            });
    }

    /** Every active support person who works under someone. */
    public Flux<SupportPerson> people() {
        return db
            .sql(
                "SELECT s.login, u.first_name, u.last_name, u.image_url, s.staff_login FROM support_staff s" +
                " JOIN jhi_user u ON LOWER(u.login) = s.login AND u.activated" +
                " JOIN jhi_user_authority a ON a.user_id = u.id AND a.authority_name = 'ROLE_SUPPORT_STAFF'" +
                " ORDER BY u.first_name, s.login"
            )
            .map((row, meta) ->
                new SupportPerson(
                    row.get("login", String.class),
                    row.get("first_name", String.class),
                    row.get("last_name", String.class),
                    row.get("image_url", String.class),
                    row.get("staff_login", String.class)
                )
            )
            .all();
    }

    /** Someone who is on a lead: responsible for it, or its support person. */
    public record LeadPerson(String login, String firstName, String lastName, String imageUrl, boolean admin) {}

    /** Names and photos for a list of leads, without anything else about the users. */
    public Flux<LeadPerson> peopleOnLeads() {
        return db
            .sql(
                "SELECT u.login, u.first_name, u.last_name, u.image_url," +
                " EXISTS (SELECT 1 FROM jhi_user_authority a WHERE a.user_id = u.id AND a.authority_name = 'ROLE_ADMIN') AS admin" +
                " FROM jhi_user u WHERE LOWER(u.login) IN" +
                " (SELECT LOWER(TRIM(assigned_to)) FROM lead_preference UNION SELECT login FROM lead_support) ORDER BY u.first_name, u.login"
            )
            .map((row, meta) ->
                new LeadPerson(
                    row.get("login", String.class),
                    row.get("first_name", String.class),
                    row.get("last_name", String.class),
                    row.get("image_url", String.class),
                    Boolean.TRUE.equals(row.get("admin", Boolean.class))
                )
            )
            .all();
    }

    /** True when this login has the support role, active or not. */
    public Mono<Boolean> isSupport(String login) {
        return db
            .sql(
                "SELECT 1 AS one FROM jhi_user u JOIN jhi_user_authority a ON a.user_id = u.id" +
                " WHERE LOWER(u.login) = :login AND a.authority_name = 'ROLE_SUPPORT_STAFF'"
            )
            .bind("login", clean(login))
            .map((row, meta) -> Boolean.TRUE)
            .first()
            .defaultIfEmpty(false);
    }

    /** Support login and the staff member they work under, for the Users page. */
    public Mono<Map<String, String>> staffOfSupport() {
        return db
            .sql("SELECT login, staff_login FROM support_staff")
            .map((row, meta) -> Map.entry(row.get("login", String.class), row.get("staff_login", String.class)))
            .all()
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    /** True for an active staff member who can have support staff: not an admin, support staff or marketing. */
    public Mono<Boolean> canHaveSupport(String staffLogin) {
        return db
            .sql(
                "SELECT 1 AS one FROM jhi_user u WHERE LOWER(u.login) = :login AND u.activated" +
                " AND EXISTS (SELECT 1 FROM jhi_user_authority a WHERE a.user_id = u.id AND a.authority_name NOT IN ('ROLE_USER', 'ROLE_ANONYMOUS'))" +
                " AND NOT EXISTS (SELECT 1 FROM jhi_user_authority a WHERE a.user_id = u.id" +
                " AND a.authority_name IN ('ROLE_ADMIN', 'ROLE_SUPER_ADMIN', 'ROLE_SUPPORT_STAFF', 'ROLE_MARKETING'))"
            )
            .bind("login", clean(staffLogin))
            .map((row, meta) -> Boolean.TRUE)
            .first()
            .defaultIfEmpty(false);
    }

    /** True when at least one support person works under this login. */
    public Mono<Boolean> hasSupport(String staffLogin) {
        return db
            .sql("SELECT 1 AS one FROM support_staff WHERE staff_login = :login LIMIT 1")
            .bind("login", clean(staffLogin))
            .map((row, meta) -> Boolean.TRUE)
            .first()
            .defaultIfEmpty(false);
    }

    public Mono<Void> saveStaffOf(String login, String staffLogin) {
        return db
            .sql(
                "INSERT INTO support_staff (login, staff_login) VALUES (:login, :staff)" +
                " ON CONFLICT (login) DO UPDATE SET staff_login = EXCLUDED.staff_login"
            )
            .bind("login", clean(login))
            .bind("staff", clean(staffLogin))
            .then();
    }

    /** The user got a new username. */
    public Mono<Void> rename(String from, String to) {
        String old = clean(from);
        String now = clean(to);
        if (old.equals(now)) return Mono.empty();
        return Flux.just(
            "UPDATE support_staff SET login = :now WHERE login = :old",
            "UPDATE support_staff SET staff_login = :now WHERE staff_login = :old",
            "UPDATE lead_support SET login = :now WHERE login = :old"
        )
            .concatMap(sql -> db.sql(sql).bind("now", now).bind("old", old).then())
            .then();
    }

    /** The user is no longer support staff: the leads simply stay with their responsible person. */
    public Mono<Void> forgetSupport(String login) {
        return Flux.just("DELETE FROM lead_support WHERE login = :login", "DELETE FROM support_staff WHERE login = :login")
            .concatMap(sql -> db.sql(sql).bind("login", clean(login)).then())
            .then();
    }

    /** The account is gone; a new account with the same name must not get anything of the old one. */
    public Mono<Void> forgetUser(String login) {
        return forgetSupport(login).then(
            db.sql("DELETE FROM support_staff WHERE staff_login = :login").bind("login", clean(login)).then()
        );
    }

    // ---- Leads given to a support person ----

    public record LeadRow(Long id, String name, String visaType, String assignedTo, java.time.Instant created, String support) {}

    public Flux<LeadRow> leads(Collection<Long> ids) {
        return db
            .sql(
                "SELECT DISTINCT ON (l.id) l.id, c.full_name, p.visa_type, p.assigned_to, COALESCE(l.created_time, l.created_at) AS created, x.login AS support" +
                " FROM lead l LEFT JOIN customer c ON c.id = l.customer_id LEFT JOIN lead_preference p ON p.lead_id = l.id" +
                " LEFT JOIN (" + GIVEN + ") x ON x.lead_id = l.id WHERE l.id IN (:ids) ORDER BY l.id"
            )
            .bind("ids", List.copyOf(ids))
            .map((row, meta) ->
                new LeadRow(
                    row.get("id", Long.class),
                    row.get("full_name", String.class),
                    row.get("visa_type", String.class),
                    row.get("assigned_to", String.class),
                    instant(row.get("created", java.time.LocalDateTime.class)),
                    row.get("support", String.class)
                )
            )
            .all();
    }

    private static java.time.Instant instant(java.time.LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(java.time.ZoneOffset.UTC);
    }

    /** One statement, so all of these leads change or none. */
    public Mono<Void> give(Collection<Long> leadIds, String login, String by) {
        return db
            .sql(
                "INSERT INTO lead_support (lead_id, login, assigned_by) SELECT id, CAST(:login AS VARCHAR), CAST(:by AS VARCHAR) FROM lead WHERE id IN (:ids)" +
                " ON CONFLICT (lead_id) DO UPDATE SET login = EXCLUDED.login, assigned_by = EXCLUDED.assigned_by, assigned_at = now()"
            )
            .bind("login", clean(login))
            .bind("by", clean(by))
            .bind("ids", List.copyOf(leadIds))
            .then();
    }

    public Mono<Void> takeBack(Collection<Long> leadIds) {
        return db.sql("DELETE FROM lead_support WHERE lead_id IN (:ids)").bind("ids", List.copyOf(leadIds)).then();
    }

    /** An old "assigned to you" message must not stay with someone who can no longer open the lead. */
    public Mono<Void> removeAssignedMessages(Collection<Long> leadIds) {
        return db
            .sql("DELETE FROM crm_notifications WHERE type = 'LEAD_ASSIGNED' AND reference_type = 'LEAD' AND reference_id IN (:refs)")
            .bind("refs", leadIds.stream().map(String::valueOf).toList())
            .then();
    }

    // ---- Lead reminders ----

    /** Remembers who set a lead reminder that belongs to someone else. A problem here never stops the reminder. */
    public Mono<Void> saveSetter(UUID eventId, String login) {
        return db
            .sql(
                "INSERT INTO lead_reminder_setter (event_id, login) VALUES (:id, :login)" +
                " ON CONFLICT (event_id) DO UPDATE SET login = EXCLUDED.login"
            )
            .bind("id", eventId)
            .bind("login", clean(login))
            .then()
            .onErrorResume(e -> {
                LOG.warn("Who set reminder {} was not saved: {}", eventId, e.getMessage());
                return Mono.empty();
            });
    }

    /**
     * Who gets a lead reminder. Without a support person: its owner, as always. With one: the owner, the responsible
     * person, the support person, and the admin who set it. A support person who no longer has the lead gets nothing, and neither does someone who moved to marketing.
     */
    public Mono<List<String>> reminderPeople(UUID eventId, Long leadId, String owner) {
        return db
            .sql(
                "SELECT p.assigned_to, x.login AS support, a.login AS admin," +
                " EXISTS (SELECT 1 FROM jhi_user u JOIN jhi_user_authority r ON r.user_id = u.id" +
                " WHERE LOWER(u.login) = :owner AND r.authority_name IN ('ROLE_SUPPORT_STAFF', 'ROLE_MARKETING')) AS owner_support" +
                " FROM lead l LEFT JOIN lead_preference p ON p.lead_id = l.id LEFT JOIN (" + GIVEN + ") x ON x.lead_id = l.id" +
                " LEFT JOIN (SELECT m.login FROM lead_reminder_setter m JOIN jhi_user mu ON LOWER(mu.login) = m.login AND mu.activated" +
                " JOIN jhi_user_authority ma ON ma.user_id = mu.id AND ma.authority_name = 'ROLE_ADMIN' WHERE m.event_id = :event) a ON TRUE" +
                " WHERE l.id = :lead LIMIT 1"
            )
            .bind("owner", clean(owner))
            .bind("event", eventId)
            .bind("lead", leadId)
            .map((row, meta) ->
                peopleOf(
                    owner,
                    Boolean.TRUE.equals(row.get("owner_support", Boolean.class)),
                    row.get("assigned_to", String.class),
                    row.get("support", String.class),
                    row.get("admin", String.class)
                )
            )
            .first()
            .defaultIfEmpty(List.of(owner))
            .onErrorResume(e -> {
                LOG.warn("People for reminder {} could not be read, only its owner gets it: {}", eventId, e.getMessage());
                return Mono.just(List.of(owner));
            });
    }

    static List<String> peopleOf(String owner, boolean ownerIsSupport, String responsible, String support, String admin) {
        boolean ownerLeft = ownerIsSupport && !clean(owner).equals(support);
        if (support == null && !ownerLeft) return List.of(owner);
        Map<String, String> people = new TreeMap<>();
        if (!ownerLeft) people.put(clean(owner), owner);
        if (!clean(responsible).isEmpty()) people.putIfAbsent(clean(responsible), responsible.trim());
        if (support != null) {
            people.putIfAbsent(support, support);
            if (admin != null) people.putIfAbsent(clean(admin), admin);
        }
        // Nobody else to tell
        return people.isEmpty() ? List.of(owner) : List.copyOf(people.values());
    }

    /** Leads whose reminders this user shares with a support person or with the staff member they work under. */
    public Mono<Set<Long>> sharedLeads(String login) {
        return db
            .sql(
                "SELECT x.lead_id FROM (" + GIVEN + ") x JOIN support_staff t ON t.login = x.login WHERE x.login = :login OR t.staff_login = :login"
            )
            .bind("login", clean(login))
            .map((row, meta) -> row.get("lead_id", Long.class))
            .all()
            .collect(Collectors.toSet())
            .onErrorResume(e -> {
                LOG.warn("Shared reminders of {} could not be read: {}", login, e.getMessage());
                return Mono.just(Set.of());
            });
    }
}
