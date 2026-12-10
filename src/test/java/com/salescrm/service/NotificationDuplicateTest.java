package com.salescrm.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.salescrm.domain.Lead;
import com.salescrm.repository.CrmEventRepository;
import com.salescrm.repository.CrmNotificationRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.service.dto.LeadDTO;
import com.salescrm.service.impl.LeadServiceImpl;
import com.salescrm.service.mapper.LeadMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

class NotificationDuplicateTest {

    @Test
    void editingALeadDoesNotAnnounceItAsNewAgain() {
        LeadRepository leads = mock(LeadRepository.class);
        LeadMapper mapper = mock(LeadMapper.class);
        LeadBatchNotificationService batch = mock(LeadBatchNotificationService.class);
        Lead entity = new Lead();
        when(mapper.toEntity(any(LeadDTO.class))).thenReturn(entity);
        when(mapper.toDto(entity)).thenReturn(new LeadDTO());
        when(leads.save(entity)).thenReturn(Mono.just(entity));

        new LeadServiceImpl(leads, mapper, null, null, null, null, null, batch).update(new LeadDTO()).block();

        verifyNoInteractions(batch);
    }

    @Test
    void aMilestoneClearedFromTheInboxIsNotSentAgain() {
        CrmNotificationRepository inbox = mock(CrmNotificationRepository.class);
        CrmNotificationService notifications = mock(CrmNotificationService.class);
        FirebasePushNotificationService push = mock(FirebasePushNotificationService.class);
        NotificationLogService log = mock(NotificationLogService.class);
        when(inbox.countByUserIdAndReferenceIdAndType("ranjani", "ref", "MILESTONE_50")).thenReturn(Mono.just(0L));
        when(log.countInApp("ranjani", "ref", "MILESTONE_50")).thenReturn(Mono.just(1L));
        ReminderNotificationScheduler scheduler = new ReminderNotificationScheduler(
            mock(CrmEventRepository.class), inbox, notifications, push, null, null, null);
        ReflectionTestUtils.setField(scheduler, "notificationLogService", log);

        Mono<Void> sent = ReflectionTestUtils.invokeMethod(
            scheduler, "checkAndSendMilestone", "ranjani", "ref", 42L, "MILESTONE_50", "Title", "Message");
        sent.block();

        verify(notifications, never()).createNotification(any());
        verifyNoInteractions(push);
    }
}
