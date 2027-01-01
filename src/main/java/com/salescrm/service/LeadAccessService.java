package com.salescrm.service;

import com.salescrm.domain.Lead;
import com.salescrm.domain.LeadPreference;
import com.salescrm.repository.LeadPreferenceRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.security.SecurityUtils;
import java.time.Instant;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * Central server-side authorization for lead data. A lead's visa type and assignee live on its
 * {@link LeadPreference}; every endpoint that reads or changes a lead (or its preference,
 * activities or reminders) must go through here. Denials surface as HTTP 403.
 */
@Service
public class LeadAccessService {

    private final LeadPreferenceRepository preferenceRepository;

    public LeadAccessService(LeadPreferenceRepository preferenceRepository) {
        this.preferenceRepository = preferenceRepository;
    }

    @Autowired(required = false)
    private LeadRepository leadRepository;

    @Autowired(required = false)
    private AppSettingService appSettingService;

    @Autowired(required = false)
    private UserRepository userRepository;

    @Autowired(required = false)
    private SupportStaffService supportStaffService;

    @Autowired(required = false)
    private MarketingTeamService marketingTeamService;

    /** Roles are read from the database, so an admin's change applies at once and not at the next login. */
    private Mono<Set<String>> authoritiesOf(String login) {
        Mono<Set<String>> fromToken = SecurityUtils.getCurrentUserAuthorities();
        if (userRepository == null || login.isBlank()) {
            return fromToken;
        }
        return userRepository
            .findOneWithAuthoritiesByLogin(login)
            .map(user ->
                user
                    .getAuthorities()
                    .stream()
                    .map(a -> a.getName())
                    .collect(Collectors.toSet())
            )
            .switchIfEmpty(fromToken);
    }

    public Mono<LeadAccessScope> currentScope() {
        Mono<Instant> cutoff =
            appSettingService == null ? Mono.just(Instant.EPOCH) : appSettingService.staffLeadCutoff().defaultIfEmpty(Instant.EPOCH);
        return SecurityUtils.getCurrentUserLogin()
            .defaultIfEmpty("")
            .flatMap(login ->
                Mono.zip(authoritiesOf(login), cutoff).flatMap(t -> {
                    LeadAccessScope scope = new LeadAccessScope(login, t.getT1(), Instant.EPOCH.equals(t.getT2()) ? null : t.getT2());
                    return scope.isSupport() && supportStaffService != null
                        ? supportStaffService.leadIdsOf(login).map(leads -> new LeadAccessScope(login, t.getT1(), null, leads))
                        : Mono.just(scope);
                })
            );
    }

    /** When the lead was created (the Meta time when known), used for the staff date limit. */
    public static Instant createdOf(Lead lead) {
        return lead.getCreatedTime() != null ? lead.getCreatedTime() : lead.getCreatedAt();
    }

    /** Completes empty for admins; errors with AccessDeniedException otherwise. */
    public Mono<Void> requireAdmin() {
        return currentScope().flatMap(scope ->
            scope.isAdmin() ? Mono.<Void>empty() : Mono.error(new AccessDeniedException("Administrator access required"))
        );
    }

    /** Completes empty for those who work with all leads: admins and the marketing team. */
    public Mono<Void> requireSeesAllLeads() {
        return currentScope().flatMap(scope ->
            scope.seesAllLeads() ? Mono.<Void>empty() : Mono.error(new AccessDeniedException("You do not have access to all leads"))
        );
    }

    /** Support staff are never a lead's responsible person; they get leads through the support field. The marketing team has no leads of its own. */
    public Mono<Void> checkCanBeResponsible(String login) {
        if (supportStaffService == null || login == null || login.isBlank()) {
            return Mono.empty();
        }
        Mono<Void> notMarketing =
            marketingTeamService == null
                ? Mono.empty()
                : marketingTeamService
                      .isMarketing(login)
                      .flatMap(yes ->
                          yes
                              ? Mono.<Void>error(
                                    new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST,
                                        "The marketing team cannot be the responsible person"
                                    )
                                )
                              : Mono.<Void>empty()
                      );
        return supportStaffService
            .isSupport(login)
            .flatMap(yes ->
                yes
                    ? Mono.<Void>error(
                          new ResponseStatusException(HttpStatus.BAD_REQUEST, "Support staff cannot be the responsible person")
                      )
                    : notMarketing
            );
    }

    /** Support staff work only on the leads given to them, so they add no leads or contacts. */
    public Mono<Void> checkCanAddLeads() {
        return currentScope().flatMap(scope ->
            scope.isSupport() ? Mono.error(new AccessDeniedException("Support staff cannot add new leads")) : Mono.<Void>empty()
        );
    }

    /** True when the current user may access the lead. A lead without a preference is admin-only. */
    public Mono<Boolean> canAccessLead(Long leadId) {
        return currentScope().flatMap(scope -> canAccessLead(scope, leadId));
    }

    /** Same check with a scope the caller already has, for lists. */
    public Mono<Boolean> canAccessLead(LeadAccessScope scope, Long leadId) {
        if (leadId == null) {
            return Mono.just(false);
        }
        if (scope.seesAllLeads()) {
            return Mono.just(true);
        }
        if (scope.isSupport()) {
            return Mono.just(scope.getSupportLeads().contains(leadId));
        }
        return preferenceRepository
            .findOneByLeadId(leadId)
            .filter(pref -> scope.canAccess(pref.getVisaType(), pref.getAssignedTo()))
            .flatMap(pref -> createdVisible(scope, leadId, false))
            .defaultIfEmpty(false);
    }

    private Mono<Boolean> createdVisible(LeadAccessScope scope, Long leadId, boolean whenMissing) {
        if (leadRepository == null) {
            return Mono.just(true);
        }
        return leadRepository
            .findById(leadId)
            .map(lead -> scope.createdVisible(createdOf(lead)))
            .defaultIfEmpty(whenMissing);
    }

    /** Completes empty when allowed; errors with AccessDeniedException otherwise. */
    public Mono<Void> checkLeadAccess(Long leadId) {
        return canAccessLead(leadId).flatMap(allowed ->
            allowed ? Mono.<Void>empty() : Mono.error(new AccessDeniedException("You do not have access to this lead"))
        );
    }

    /**
     * Access check for creating a lead's first preference: allowed for admins, for leads the user
     * can already access, and for leads that have no preference yet (a lead a counselor has just
     * created gets its preference in a second request).
     */
    public Mono<Void> checkCanCreatePreference(Long leadId) {
        if (leadId == null) {
            return Mono.error(new AccessDeniedException("A lead is required"));
        }
        return currentScope().flatMap(scope -> {
            if (scope.seesAllLeads()) {
                return Mono.<Void>empty();
            }
            if (scope.isSupport()) {
                return scope.getSupportLeads().contains(leadId)
                    ? Mono.<Void>empty()
                    : Mono.<Void>error(new AccessDeniedException("You do not have access to this lead"));
            }
            return preferenceRepository
                .findOneByLeadId(leadId)
                .map(pref -> scope.canAccess(pref.getVisaType(), pref.getAssignedTo()))
                .defaultIfEmpty(true)
                .flatMap(allowed -> allowed ? createdVisible(scope, leadId, true) : Mono.just(false))
                .flatMap(allowed ->
                    allowed ? Mono.<Void>empty() : Mono.error(new AccessDeniedException("You do not have access to this lead"))
                );
        });
    }
}
