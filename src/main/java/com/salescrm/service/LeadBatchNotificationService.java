package com.salescrm.service;

import com.salescrm.domain.CrmNotification;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.dto.LeadBatchItemDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;

/**
 * MNC-standard Lead Notification Batching Service.
 *
 * Groups incoming leads into batches of 10 before dispatching:
 * 1. An HTML table digest email to all CRM Admins.
 * 2. A grouped push notification via FCM.
 * 3. A consolidated in-app CrmNotification in the database.
 *
 * Push and in-app messages only name the leads that person can open (see LeadAudienceService).
 *
 * Also includes a periodic flush so that pending leads (< 10) are still
 * safely reported after an inactivity window.
 */
@Service
public class LeadBatchNotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadBatchNotificationService.class);
    private static final int BATCH_SIZE = 10;

    private final Queue<LeadBatchItemDTO> leadQueue = new ConcurrentLinkedQueue<>();

    private final CrmEmailService crmEmailService;
    private final FirebasePushNotificationService pushNotificationService;
    private final CrmNotificationService crmNotificationService;
    private final UserRepository userRepository;
    private final LeadAudienceService leadAudienceService;

    public LeadBatchNotificationService(
        @Autowired(required = false) CrmEmailService crmEmailService,
        @Autowired(required = false) FirebasePushNotificationService pushNotificationService,
        @Autowired(required = false) CrmNotificationService crmNotificationService,
        @Autowired(required = false) UserRepository userRepository,
        @Autowired(required = false) LeadAudienceService leadAudienceService
    ) {
        this.crmEmailService = crmEmailService;
        this.pushNotificationService = pushNotificationService;
        this.crmNotificationService = crmNotificationService;
        this.userRepository = userRepository;
        this.leadAudienceService = leadAudienceService;
    }

    /**
     * Enqueue a new incoming lead.
     * When 10 leads accumulate, immediately flushes and sends the batch notification.
     */
    public synchronized void queueLead(LeadBatchItemDTO item) {
        if (item == null) {
            return;
        }
        String incomingId = item.getLeadId() != null ? item.getLeadId().trim() : "";
        if (!incomingId.isEmpty() && leadQueue.stream().anyMatch(q -> incomingId.equals(q.getLeadId()))) {
            LOG.debug("[LeadBatch] Skipping duplicate leadId '{}' already in batch buffer", incomingId);
            return;
        }
        leadQueue.offer(item);
        LOG.info("[LeadBatch] Queued lead: '{}' (Current batch buffer: {}/{})",
            item.getName(), leadQueue.size(), BATCH_SIZE);

        if (leadQueue.size() >= BATCH_SIZE) {
            LOG.info("[LeadBatch] Batch size threshold reached ({} leads). Triggering dispatch!", BATCH_SIZE);
            flushBatch(BATCH_SIZE);
        }
    }

    /**
     * Periodic fallback flush (every 30 minutes) so leads never get stuck
     * if volume is low and doesn't hit 10 right away.
     */
    @Scheduled(fixedDelay = 1800000, initialDelay = 60000)
    public synchronized void scheduledFlush() {
        if (!leadQueue.isEmpty()) {
            LOG.info("[LeadBatch] Scheduled flush executing for {} pending leads", leadQueue.size());
            flushBatch(leadQueue.size());
        }
    }

    /**
     * Drains up to maxItems from queue and dispatches batch notifications.
     */
    public synchronized void flushBatch(int maxItems) {
        List<LeadBatchItemDTO> batch = new ArrayList<>();
        while (!leadQueue.isEmpty() && batch.size() < maxItems) {
            LeadBatchItemDTO lead = leadQueue.poll();
            if (lead != null) {
                batch.add(lead);
            }
        }

        if (batch.isEmpty()) {
            return;
        }

        int count = batch.size();
        LOG.info("[LeadBatch] 🚀 Dispatching grouped batch notification for {} leads", count);

        // 1. Dispatch Email to all Admins
        if (crmEmailService != null && userRepository != null) {
            userRepository.findAll()
                .filter(u -> u.getEmail() != null && !u.getEmail().isBlank()
                           && u.getAuthorities() != null
                           && u.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getName())))
                .flatMap(admin -> {
                    String adminName = null;
                    if (admin.getFirstName() != null && !admin.getFirstName().isBlank()) {
                        adminName = admin.getFirstName().trim();
                        if (admin.getLastName() != null && !admin.getLastName().isBlank()) {
                            adminName += " " + admin.getLastName().trim();
                        }
                    } else if (admin.getLogin() != null && !admin.getLogin().isBlank()) {
                        adminName = admin.getLogin().trim();
                    }
                    return crmEmailService.sendBatchLeadAlertEmail(admin.getEmail(), adminName, batch);
                })
                .subscribe(
                    v -> {},
                    err -> LOG.warn("[LeadBatchEmail] Failed to send batch email to admin: {}", err.getMessage())
                );
        }

        // 2 + 3. Push and in-app message, separately for each person
        if (leadAudienceService != null) {
            Set<Long> ids = batch.stream().map(item -> numericId(item)).filter(Objects::nonNull).collect(Collectors.toSet());
            leadAudienceService
                .recipientsForNew(ids)
                .concatMap(person -> {
                    List<LeadBatchItemDTO> own = batch.stream().filter(item -> person.canSee(numericId(item))).toList();
                    return own.isEmpty() ? Mono.<CrmNotification>empty() : notifyPerson(person.login(), own);
                })
                .subscribe(
                    saved -> LOG.debug("[LeadBatchNotification] Persisted batch notification for user: {}", saved.getUserId()),
                    err -> LOG.error("[LeadBatchNotification] Failed to notify staff: {}", err.getMessage())
                );
        }
    }

    private static Long numericId(LeadBatchItemDTO item) {
        String id = item.getLeadId() != null ? item.getLeadId().trim() : "";
        return id.matches("\\d{1,18}") ? Long.valueOf(id) : null;
    }

    private Mono<CrmNotification> notifyPerson(String login, List<LeadBatchItemDTO> leads) {
        int count = leads.size();
        String title = "🎯 " + count + (count == 1 ? " New Lead Received!" : " New Leads Received!");
        String names = leads.stream().limit(3).map(LeadBatchItemDTO::getName).collect(Collectors.joining(", "));
        if (count > 3) {
            names += " and " + (count - 3) + " more";
        }
        String body = count == 1 ? names : "Batch of " + count + " leads: " + names;

        Long singleLeadId = count == 1 ? numericId(leads.get(0)) : null;
        String refId = singleLeadId != null ? singleLeadId.toString() : ("batch-" + System.currentTimeMillis());
        String refType = singleLeadId != null ? "LEAD" : "LEAD_BATCH";

        if (pushNotificationService != null) {
            Map<String, String> data = new HashMap<>();
            data.put("type", singleLeadId != null ? "NEW_LEAD" : "NEW_LEAD_BATCH");
            data.put("batchCount", String.valueOf(count));
            data.put("referenceId", refId);
            data.put("referenceType", refType);
            if (singleLeadId != null) {
                data.put("leadId", refId);
                data.put("route", "/leads/" + refId);
            } else {
                data.put("route", "/leads");
            }
            try {
                pushNotificationService.sendPushNotification(login, title, body, data);
            } catch (Exception e) {
                LOG.error("[LeadBatchPush] Push failed: {}", e.getMessage());
            }
        }
        if (crmNotificationService == null) {
            return Mono.empty();
        }
        CrmNotification notif = new CrmNotification();
        notif.setUserId(login.toLowerCase());
        notif.setTitle(title);
        notif.setMessage(body);
        notif.setType("NEW_LEAD");
        notif.setReferenceId(refId);
        notif.setReferenceType(refType);
        notif.setIsRead(Boolean.FALSE);
        notif.setCreatedAt(Instant.now());
        return crmNotificationService
            .createNotification(notif)
            .onErrorResume(err -> {
                LOG.warn("[LeadBatchNotification] Could not save for {}: {}", login, err.getMessage());
                return Mono.empty();
            });
    }

    public int getQueueSize() {
        return leadQueue.size();
    }
}
