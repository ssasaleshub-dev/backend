package com.salescrm.web.rest;

import com.salescrm.domain.CrmEvent;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.CrmEmailService;
import com.salescrm.service.CrmEventService;
import com.salescrm.service.FirebasePushNotificationService;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadActivityService;
import com.salescrm.service.dto.LeadActivityDTO;
import com.salescrm.service.util.LeadIdCrypto;
import jakarta.validation.Valid;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import tech.jhipster.web.util.reactive.ResponseUtil;

/**
 * REST controller for managing {@link CrmEvent} (Calendar events, reminders, callback schedules).
 */
@RestController
@RequestMapping("/api/events")
public class EventResource {

    private static final Logger LOG = LoggerFactory.getLogger(EventResource.class);
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("MMM dd, yyyy").withZone(DEFAULT_ZONE);
    private static final DateTimeFormatter TIME_12H_FORMATTER = DateTimeFormatter.ofPattern("hh:mm a").withZone(DEFAULT_ZONE);

    private final CrmEventService crmEventService;
    private final LeadActivityService leadActivityService;
    private final FirebasePushNotificationService firebasePushNotificationService;
    private final LeadAccessService leadAccessService;
    private final CrmEmailService crmEmailService;
    private final UserRepository userRepository;
    private final com.salescrm.service.GoogleIntegrationService googleIntegrationService;

    @Autowired
    public EventResource(
        CrmEventService crmEventService,
        @Autowired(required = false) LeadActivityService leadActivityService,
        @Autowired(required = false) FirebasePushNotificationService firebasePushNotificationService,
        LeadAccessService leadAccessService,
        @Autowired(required = false) CrmEmailService crmEmailService,
        @Autowired(required = false) UserRepository userRepository,
        @Autowired(required = false) com.salescrm.service.GoogleIntegrationService googleIntegrationService
    ) {
        this.crmEventService = crmEventService;
        this.leadActivityService = leadActivityService;
        this.firebasePushNotificationService = firebasePushNotificationService;
        this.leadAccessService = leadAccessService;
        this.crmEmailService = crmEmailService;
        this.userRepository = userRepository;
        this.googleIntegrationService = googleIntegrationService;
    }

    public EventResource(
        CrmEventService crmEventService,
        LeadActivityService leadActivityService,
        FirebasePushNotificationService firebasePushNotificationService,
        LeadAccessService leadAccessService
    ) {
        this(crmEventService, leadActivityService, firebasePushNotificationService, leadAccessService, null, null, null);
    }

    @Autowired(required = false)
    private com.salescrm.service.SupportStaffService supportStaffService;

    /**
     * The owner's reminders, plus those of the leads they share with a support person (or, for a support person, of the
     * leads given to them). A support person no longer sees reminders of a lead that was taken back.
     */
    private Mono<List<CrmEvent>> withShared(String owner, LeadAccessScope scope, List<CrmEvent> own) {
        if (supportStaffService == null) {
            return Mono.just(own);
        }
        boolean supportSelf = scope.isSupport() && owner.equalsIgnoreCase(scope.getLogin());
        Mono<java.util.Set<Long>> shared = supportSelf ? Mono.just(scope.getSupportLeads()) : supportStaffService.sharedLeads(owner);
        return shared.flatMap(leads -> {
            List<CrmEvent> mine = supportSelf
                ? own.stream().filter(e -> e.getCandidateId() == null || leads.contains(e.getCandidateId())).toList()
                : own;
            if (leads.isEmpty()) {
                return Mono.just(mine);
            }
            return crmEventService
                .getEventsOfLeads(leads)
                .collectList()
                .map(others -> {
                    Map<UUID, CrmEvent> all = new java.util.LinkedHashMap<>();
                    mine.forEach(e -> all.put(e.getId(), e));
                    others.forEach(e -> all.putIfAbsent(e.getId(), e));
                    return all.values().stream().sorted(BY_TIME).toList();
                });
        });
    }

    private static final java.util.Comparator<CrmEvent> BY_TIME = java.util.Comparator
        .comparing(CrmEvent::getEventDate, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
        .thenComparing(CrmEvent::getEventTime, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()));

    @Autowired(required = false)
    private com.salescrm.service.LeadTaskService leadTaskService;

    /** A task that the marketing team gives to somebody of the staff. Everything else stays a plain reminder. */
    private boolean isTask(CrmEvent event) {
        return leadTaskService != null && com.salescrm.service.LeadTaskService.isTask(event);
    }

    /** Who set a lead reminder that belongs to someone else, so that an admin gets it too. */
    private Mono<CrmEvent> noteSetter(CrmEvent saved) {
        if (supportStaffService == null || saved.getCandidateId() == null) {
            return Mono.just(saved);
        }
        return leadAccessService
            .currentScope()
            .filter(scope -> (scope.isAdmin() || isTask(saved)) && !scope.getLogin().equalsIgnoreCase(saved.getUserId()))
            .flatMap(scope -> supportStaffService.saveSetter(saved.getId(), scope.getLogin()))
            .thenReturn(saved);
    }

    /**
     * A reminder is accessible to admins, to its owner, and (when it belongs to a candidate)
     * to anyone who has access to that candidate lead.
     */
    private Mono<Void> checkEventAccess(CrmEvent event) {
        return leadAccessService.currentScope().flatMap(scope -> {
            if (scope.isAdmin()) {
                return Mono.<Void>empty();
            }
            if (scope.isSupport() && event.getCandidateId() != null) {
                return leadAccessService.checkLeadAccess(event.getCandidateId());
            }
            if (event.getUserId() != null && !scope.getLogin().isEmpty() && event.getUserId().equalsIgnoreCase(scope.getLogin())) {
                return Mono.<Void>empty();
            }
            if (event.getCandidateId() != null) {
                return leadAccessService.checkLeadAccess(event.getCandidateId());
            }
            return Mono.<Void>error(new AccessDeniedException("You do not have access to this reminder"));
        });
    }

    private Mono<CrmEvent> loadAuthorizedEvent(UUID id) {
        return crmEventService.getEventById(id).flatMap(event -> checkEventAccess(event).thenReturn(event));
    }

    /**
     * {@code GET  /api/events} : Get dynamic calendar events & counselor callback schedules.
     */
    @GetMapping("")
    public Mono<ResponseEntity<List<CrmEvent>>> getEvents(
        @RequestParam(name = "userId", required = false) String userId,
        @RequestParam(name = "candidateId", required = false) String candidateId
    ) {
        LOG.debug("REST request to get events. userId: {}, candidateId: {}", userId, candidateId);

        Long resolvedCandidateId = null;
        if (candidateId != null && !candidateId.isBlank()) {
            resolvedCandidateId = LeadIdCrypto.decrypt(candidateId);
            if (resolvedCandidateId == null) {
                try { resolvedCandidateId = Long.parseLong(candidateId.trim()); } catch (NumberFormatException ignored) {}
            }
        }

        final Long candidateFilter = resolvedCandidateId;
        final String requestedUser = userId != null && !userId.isBlank() ? userId.trim() : null;

        return leadAccessService.currentScope().flatMap(scope -> {
            boolean ownOrAdmin = requestedUser == null || scope.isAdmin() || requestedUser.equalsIgnoreCase(scope.getLogin());
            if (!ownOrAdmin) {
                return Mono.<List<CrmEvent>>error(new AccessDeniedException("You can only view your own reminders"));
            }

            if (candidateFilter != null) {
                // Reminders for a candidate are visible to anyone with access to that candidate
                return leadAccessService
                    .checkLeadAccess(candidateFilter)
                    .then(Mono.defer(() -> crmEventService.getEvents(requestedUser, candidateFilter).collectList()));
            }

            String owner = requestedUser != null ? requestedUser : scope.getLogin();
            if (owner.isEmpty()) {
                return Mono.just(List.<CrmEvent>of());
            }
            return crmEventService.getEvents(owner, null).collectList().flatMap(own -> withShared(owner, scope, own));
        }).map(ResponseEntity::ok);
    }

    /**
     * {@code GET  /api/events/:id} : Get an event by ID.
     */
    @GetMapping("/{id}")
    public Mono<ResponseEntity<CrmEvent>> getEvent(@PathVariable UUID id) {
        LOG.debug("REST request to get CrmEvent : {}", id);
        return ResponseUtil.wrapOrNotFound(loadAuthorizedEvent(id));
    }

    /**
     * {@code POST  /api/events} : Dispatch newly created reminder directly to PostgreSQL.
     */
    @PostMapping("")
    public Mono<ResponseEntity<CrmEvent>> createEvent(@Valid @RequestBody CrmEvent event) {
        LOG.debug("REST request to create CrmEvent : {}", event);
        boolean explicitUser = event.getUserId() != null && !event.getUserId().isBlank() && !"current".equalsIgnoreCase(event.getUserId());
        Mono<String> userResolver = leadAccessService.currentScope().flatMap(scope -> {
            String self = scope.getLogin().isEmpty() ? "admin" : scope.getLogin();
            Mono<Void> guard = event.getCandidateId() != null ? leadAccessService.checkLeadAccess(event.getCandidateId()) : Mono.empty();
            String owner;
            if (!explicitUser) {
                owner = self;
            } else if (scope.isAdmin() || event.getUserId().equalsIgnoreCase(self) || event.getCandidateId() != null) {
                // Staff may schedule a candidate reminder for that candidate's counselor
                owner = event.getUserId();
            } else {
                owner = self;
            }
            return isTask(event)
                ? guard.then(Mono.defer(() -> leadTaskService.checkAssignee(event.getCandidateId(), owner)))
                : guard.thenReturn(owner);
        });

        return userResolver.flatMap(userId -> {
            event.setUserId(userId);
            if (isTask(event)) com.salescrm.service.LeadTaskService.remindInTime(event);

            Mono<CrmEvent> meetEnhancer = Mono.just(event);
            if (googleIntegrationService != null) {
                Instant startInstant = (event.getEventDate() != null && event.getEventTime() != null)
                    ? event.getEventDate().atTime(event.getEventTime()).atZone(DEFAULT_ZONE).toInstant()
                    : Instant.now().plusSeconds(600);
                Instant endInstant = startInstant.plusSeconds(1800);
                String type = event.getEventType() != null ? event.getEventType().toUpperCase() : "";
                String title = event.getTitle() != null ? event.getTitle().toLowerCase() : "";
                boolean wantsMeet = !isTask(event) && (event.getMeetingLink() == null || event.getMeetingLink().isBlank()) &&
                    (type.contains("MEET") || type.contains("DEMO") || type.contains("CONSULT") || title.contains("meet") || title.contains("demo"));

                if (wantsMeet) {
                    meetEnhancer = googleIntegrationService
                        .createGoogleMeet(userId, event.getTitle(), event.getDescription(), startInstant, endInstant)
                        .map(meetLink -> {
                            event.setMeetingLink(meetLink);
                            return event;
                        })
                        .defaultIfEmpty(event)
                        .onErrorReturn(event);
                } else {
                    meetEnhancer = googleIntegrationService
                        .createCalendarEvent(userId, event.getTitle(), event.getDescription(), startInstant, endInstant)
                        .thenReturn(event)
                        .onErrorReturn(event);
                }
            }

            return meetEnhancer.flatMap(ev -> crmEventService
                .createEvent(ev)
                .flatMap(this::noteSetter)
                .flatMap(result ->
                    isTask(result)
                        ? leadAccessService.currentScope().flatMap(scope -> leadTaskService.given(result, scope.getLogin())).thenReturn(result)
                        : Mono.just(result)
                )
                .map(result -> {
                    try {
                        if (leadActivityService != null && result.getCandidateId() != null && !isTask(result)) {
                            LeadActivityDTO act = new LeadActivityDTO();
                            act.setLeadId(result.getCandidateId());
                            act.setUserName(result.getUserId() != null ? result.getUserId() : "Staff");
                            act.setActionType("REMARKS_ADDED");
                            act.setSummary("Reminder Scheduled: " + result.getTitle());
                            act.setDetails("Scheduled on " + result.getEventDate() + " at " + (result.getEventTime() != null ? result.getEventTime() : "09:00") + (result.getDescription() != null ? " - " + result.getDescription() : ""));
                            leadActivityService.logActivity(act).subscribe(null, err -> LOG.warn("Could not log reminder activity: {}", err.getMessage()));
                        }

                        // Dispatch calendar reminder schedule confirmation email to user
                        if (crmEmailService != null && userRepository != null && result.getUserId() != null) {
                            userRepository.findOneByLogin(result.getUserId())
                                .switchIfEmpty(userRepository.findOneByEmailIgnoreCase(result.getUserId()))
                                .flatMap(user -> {
                                    if (user.getEmail() != null && !user.getEmail().isBlank()) {
                                        String userName = (user.getFirstName() != null && !user.getFirstName().isBlank())
                                            ? user.getFirstName()
                                            : user.getLogin();
                                        String dateStr = result.getEventDate() != null ? DATE_FORMATTER.format(result.getEventDate()) : "Today";
                                        String timeStr = result.getEventTime() != null ? TIME_12H_FORMATTER.format(result.getEventTime()) : "09:00 AM";
                                        return crmEmailService.sendCalendarReminderEmail(
                                            user.getEmail(),
                                            userName,
                                            result.getTitle(),
                                            dateStr,
                                            timeStr,
                                            result.getDescription(),
                                            result.getCandidateName(),
                                            result.getMeetingLink(),
                                            true
                                        );
                                    }
                                    return Mono.empty();
                                })
                                .onErrorResume(err -> {
                                    LOG.warn("Could not dispatch reminder schedule email for {}: {}", result.getUserId(), err.getMessage());
                                    return Mono.empty();
                                })
                                .subscribe();
                        }

                        return ResponseEntity.created(new URI("/api/events/" + result.getId())).body(result);
                    } catch (URISyntaxException e) {
                        throw new RuntimeException(e);
                    }
                }));
        });
    }

    /**
     * {@code PUT  /api/events/:id} : Update event/time.
     */
    @PutMapping("/{id}")
    public Mono<ResponseEntity<CrmEvent>> updateEvent(@PathVariable UUID id, @RequestBody CrmEvent event) {
        LOG.debug("REST request to update CrmEvent : {}, data: {}", id, event);
        return loadAuthorizedEvent(id)
            .flatMap(existing ->
                event.getCandidateId() != null && !event.getCandidateId().equals(existing.getCandidateId())
                    ? leadAccessService.checkLeadAccess(event.getCandidateId()).thenReturn(existing)
                    : Mono.just(existing)
            )
            .flatMap(existing -> saveChanges(existing, event))
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /** A new deadline of a task, or one that the marketing team sets for somebody else, is told to that person. */
    private Mono<CrmEvent> saveChanges(CrmEvent existing, CrmEvent event) {
        if (leadTaskService == null || existing.getCandidateId() == null) {
            return crmEventService.updateEvent(existing.getId(), event);
        }
        return leadAccessService.currentScope().flatMap(scope -> {
            if (!scope.isMarketing()) {
                event.setUserId(null); // only the marketing team gives a task to another person here
            }
            return scope.isMarketing() || isTask(existing)
                ? leadTaskService.change(existing, event, scope.getLogin(), () -> crmEventService.updateEvent(existing.getId(), event))
                : crmEventService.updateEvent(existing.getId(), event);
        });
    }

    /**
     * {@code PATCH  /api/events/:id/toggle-complete} : Mark reminder completed dynamically.
     */
    @PatchMapping("/{id}/toggle-complete")
    public Mono<ResponseEntity<CrmEvent>> toggleComplete(
        @PathVariable UUID id,
        @RequestParam(name = "completed", required = false) Boolean completed,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        LOG.debug("REST request to toggle complete for CrmEvent : {}, completed param: {}, body: {}", id, completed, body);
        Boolean targetState = completed;
        if (targetState == null && body != null) {
            if (body.containsKey("isCompleted")) {
                targetState = Boolean.valueOf(String.valueOf(body.get("isCompleted")));
            } else if (body.containsKey("completed")) {
                targetState = Boolean.valueOf(String.valueOf(body.get("completed")));
            }
        }

        final Boolean desiredState = targetState;
        return loadAuthorizedEvent(id)
            .flatMap(existing -> {
                boolean wasOpen = !Boolean.TRUE.equals(existing.getIsCompleted());
                return crmEventService
                    .toggleComplete(id, desiredState)
                    .flatMap(saved ->
                        wasOpen && Boolean.TRUE.equals(saved.getIsCompleted()) && isTask(saved)
                            ? leadAccessService.currentScope().flatMap(scope -> leadTaskService.completed(saved, scope.getLogin())).thenReturn(saved)
                            : Mono.just(saved)
                    );
            })
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code DELETE  /api/events/:id} : Delete reminder from the backend.
     */
    @DeleteMapping("/{id}")
    public Mono<ResponseEntity<Void>> deleteEvent(@PathVariable UUID id) {
        LOG.debug("REST request to delete CrmEvent : {}", id);
        return loadAuthorizedEvent(id)
            .flatMap(existing -> crmEventService.deleteEvent(id))
            .thenReturn(ResponseEntity.noContent().build());
    }
}
