package com.salescrm.service;

import com.salescrm.domain.Authority;
import com.salescrm.domain.LeadPreference;
import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.security.LeadAccessScope;
import java.time.Duration;
import java.time.Instant;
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
import reactor.core.publisher.Mono;

/**
 * Gives a new lead its responsible person: the active staff member whose role covers the lead's program.
 * When several people hold the role they take turns. A lead that already has a person is left alone,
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
    private volatile StaffList staffList;

    private record Staff(String login, Set<String> roles) {}

    private record StaffList(Instant readAt, List<Staff> staff) {}

    public LeadAutoAssignService(UserRepository userRepository, DatabaseClient db) {
        this.userRepository = userRepository;
        this.db = db;
    }

    /** The same preference, with a responsible person when one could be found. Never empty, never an error. */
    public Mono<LeadPreference> fill(LeadPreference pref) {
        String role = LeadAccessScope.roleFor(pref.getVisaType());
        if (role == null || (pref.getAssignedTo() != null && !pref.getAssignedTo().isBlank())) {
            return Mono.just(pref);
        }
        return activeStaff()
            .map(all -> all.stream().filter(s -> s.roles().contains(role)).map(Staff::login).toList())
            .flatMap(this::nextOf)
            .doOnNext(pref::setAssignedTo)
            .thenReturn(pref)
            .onErrorResume(e -> {
                LOG.warn("No responsible person was set for a new lead: {}", e.getMessage());
                return Mono.just(pref);
            });
    }

    private Mono<List<Staff>> activeStaff() {
        StaffList kept = staffList;
        if (kept != null && kept.readAt().plus(KEEP_STAFF).isAfter(Instant.now())) {
            return Mono.just(kept.staff());
        }
        return userRepository
            .findAllWithAuthorities(PageRequest.of(0, MAX_USERS))
            .filter(User::isActivated)
            .map(u -> new Staff(u.getLogin(), u.getAuthorities().stream().map(Authority::getName).collect(Collectors.toSet())))
            .filter(s -> !s.roles().contains(AuthoritiesConstants.ADMIN) && !s.roles().contains(AuthoritiesConstants.SUPER_ADMIN))
            .collectList()
            .doOnNext(list -> staffList = new StaffList(Instant.now(), list));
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
