package com.salescrm.service;

import com.salescrm.domain.Authority;
import com.salescrm.domain.LeadPreference;
import com.salescrm.domain.User;
import com.salescrm.repository.LeadPreferenceRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.LeadAccessScope;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Who may be told about a lead: the same people who can open it. Admins always, staff only for
 * leads in their categories or assigned to them.
 */
@Service
public class LeadAudienceService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadAudienceService.class);

    /** A new lead's category is saved just after the lead itself, so wait before looking it up. */
    private static final Duration SETTLE = Duration.ofSeconds(15);

    private static final int MAX_USERS = 1000;

    private final UserRepository userRepository;
    private final LeadRepository leadRepository;
    private final LeadPreferenceRepository preferenceRepository;
    private final AppSettingService appSettingService;
    private final FirebasePushNotificationService pushNotificationService;

    public LeadAudienceService(
        UserRepository userRepository,
        LeadRepository leadRepository,
        LeadPreferenceRepository preferenceRepository,
        AppSettingService appSettingService,
        FirebasePushNotificationService pushNotificationService
    ) {
        this.userRepository = userRepository;
        this.leadRepository = leadRepository;
        this.preferenceRepository = preferenceRepository;
        this.appSettingService = appSettingService;
        this.pushNotificationService = pushNotificationService;
    }

    /** One active user and which of the asked leads they can see. */
    public record Recipient(String login, boolean admin, Set<Long> leadIds) {
        public boolean canSee(Long leadId) {
            return admin || (leadId != null && leadIds.contains(leadId));
        }
    }

    private record LeadFacts(Long id, String visaType, String assignedTo, Instant created) {}

    /** Recipients for leads that may have been saved a moment ago. */
    public Flux<Recipient> recipientsForNew(Collection<Long> leadIds) {
        return Mono.delay(SETTLE).thenMany(Flux.defer(() -> recipientsFor(leadIds)));
    }

    /** Every active admin, and each active staff member who can see at least one of the leads. */
    public Flux<Recipient> recipientsFor(Collection<Long> leadIds) {
        Mono<List<LeadFacts>> facts = Flux.fromIterable(new HashSet<>(leadIds)).concatMap(this::factsOf).collectList();
        Mono<Instant> cutoff = appSettingService.staffLeadCutoff().defaultIfEmpty(Instant.EPOCH);
        return Mono.zip(facts, cutoff).flatMapMany(t ->
            userRepository
                .findAllWithAuthorities(PageRequest.of(0, MAX_USERS))
                .filter(User::isActivated)
                .map(user -> toRecipient(user, t.getT1(), Instant.EPOCH.equals(t.getT2()) ? null : t.getT2()))
                .filter(r -> r.admin() || !r.leadIds().isEmpty())
        );
    }

    /** Push to the people who can see this lead. Runs in the background. */
    public void pushAboutLead(Long leadId, String title, String body, Map<String, String> data) {
        recipientsForNew(leadId == null ? Set.of() : Set.of(leadId)).subscribe(
            r -> pushNotificationService.sendPushNotification(r.login(), title, body, data),
            err -> LOG.warn("Could not notify staff about lead {}: {}", leadId, err.getMessage())
        );
    }

    private Mono<LeadFacts> factsOf(Long leadId) {
        return Mono.zip(
            leadRepository.findById(leadId),
            preferenceRepository.findOneByLeadId(leadId).defaultIfEmpty(new LeadPreference())
        ).map(t -> new LeadFacts(leadId, t.getT2().getVisaType(), t.getT2().getAssignedTo(), LeadAccessService.createdOf(t.getT1())));
    }

    private static Recipient toRecipient(User user, List<LeadFacts> leads, Instant cutoff) {
        Set<String> roles = user.getAuthorities().stream().map(Authority::getName).collect(Collectors.toSet());
        LeadAccessScope scope = new LeadAccessScope(user.getLogin(), roles, cutoff);
        Set<Long> visible = leads
            .stream()
            .filter(l -> l.created() == null ? scope.canAccess(l.visaType(), l.assignedTo()) : scope.canAccess(l.visaType(), l.assignedTo(), l.created()))
            .map(LeadFacts::id)
            .collect(Collectors.toSet());
        return new Recipient(user.getLogin(), scope.isAdmin(), visible);
    }
}
