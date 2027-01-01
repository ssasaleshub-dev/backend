package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.domain.CrmEvent;
import com.salescrm.domain.CrmNotification;
import com.salescrm.repository.CrmEventRepository;
import com.salescrm.repository.CrmNotificationRepository;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class ReminderNotificationSchedulerTest {

    private static CrmEvent due(long leadId, String title) {
        LocalDateTime when = LocalDateTime.now(ZoneId.of("Asia/Kolkata")).minusMinutes(1);
        CrmEvent e = new CrmEvent();
        e.setId(UUID.randomUUID());
        e.setUserId("ranjani");
        e.setCandidateId(leadId);
        e.setTitle(title);
        e.setEventDate(when.toLocalDate());
        e.setEventTime(when.toLocalTime());
        e.setRemindBeforeMinutes(0);
        e.setNotificationSent(false);
        e.setIsCompleted(false);
        return e;
    }

    @Test
    void everyReminderForTheSameLeadProducesItsOwnNotification() {
        CrmEventRepository events = mock(CrmEventRepository.class);
        CrmNotificationService notifications = mock(CrmNotificationService.class);
        FirebasePushNotificationService push = mock(FirebasePushNotificationService.class);
        CrmEvent first = due(42L, "Call back");
        CrmEvent second = due(42L, "Collect documents");
        when(events.findPendingReminders(any())).thenReturn(Flux.just(first, second));
        when(events.claimForDispatch(any())).thenReturn(Mono.just(1));
        when(notifications.createNotification(any())).thenAnswer(i -> Mono.just(i.getArgument(0)));

        new ReminderNotificationScheduler(events, mock(CrmNotificationRepository.class), notifications, push, null, null, null)
            .scanAndDispatchReminders();

        ArgumentCaptor<CrmNotification> captor = ArgumentCaptor.forClass(CrmNotification.class);
        verify(notifications, times(2)).createNotification(captor.capture());
        assertThat(captor.getAllValues()).extracting(CrmNotification::getReferenceId)
            .containsExactlyInAnyOrder(first.getId().toString(), second.getId().toString());
        verify(events).claimForDispatch(first.getId());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Map<String, String>> data = ArgumentCaptor.forClass(java.util.Map.class);
        verify(push, times(2)).sendPushNotification(org.mockito.ArgumentMatchers.eq("ranjani"), any(), any(), data.capture());
        assertThat(data.getAllValues()).extracting(d -> d.get("eventId"))
            .containsExactlyInAnyOrder(first.getId().toString(), second.getId().toString());
    }

    @Test
    void aSharedLeadReminderReachesEveryoneEvenWhenOnePersonFails() {
        CrmEventRepository events = mock(CrmEventRepository.class);
        CrmNotificationService notifications = mock(CrmNotificationService.class);
        FirebasePushNotificationService push = mock(FirebasePushNotificationService.class);
        SupportStaffService support = mock(SupportStaffService.class);
        CrmEvent event = due(42L, "Call back");
        when(events.findPendingReminders(any())).thenReturn(Flux.just(event));
        when(events.claimForDispatch(any())).thenReturn(Mono.just(1));
        when(support.reminderPeople(event.getId(), 42L, "ranjani")).thenReturn(Mono.just(java.util.List.of("boss", "ranjani", "sam")));
        when(notifications.createNotification(any())).thenAnswer(i -> {
            CrmNotification n = i.getArgument(0);
            return "boss".equals(n.getUserId()) ? Mono.error(new IllegalStateException("x")) : Mono.just(n);
        });
        ReminderNotificationScheduler scheduler = new ReminderNotificationScheduler(
            events, mock(CrmNotificationRepository.class), notifications, push, null, null, null
        );
        org.springframework.test.util.ReflectionTestUtils.setField(scheduler, "supportStaffService", support);

        scheduler.scanAndDispatchReminders();

        verify(events, times(1)).claimForDispatch(any());
        verify(push).sendPushNotification(org.mockito.ArgumentMatchers.eq("ranjani"), any(), any(), any());
        verify(push).sendPushNotification(org.mockito.ArgumentMatchers.eq("sam"), any(), any(), any());
        verify(push, times(2)).sendPushNotification(any(), any(), any(), any());
    }

    @Test
    void aTaskIsRemindedBeforeItsDeadlineAndTheMessageSaysWhenThatIs() {
        CrmEventRepository events = mock(CrmEventRepository.class);
        CrmNotificationService notifications = mock(CrmNotificationService.class);
        CrmEvent near = due(42L, "Task: Near");
        CrmEvent later = due(42L, "Task: Later");
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Kolkata"));
        for (CrmEvent task : java.util.List.of(near, later)) {
            LocalDateTime deadline = now.plusMinutes(task == near ? 50 : 70);
            task.setEventType("TASK");
            task.setDescription("Call the parents");
            task.setEventDate(deadline.toLocalDate());
            task.setEventTime(deadline.toLocalTime());
            task.setRemindBeforeMinutes(60);
        }
        when(events.findPendingReminders(any())).thenReturn(Flux.just(near, later));
        when(events.claimForDispatch(any())).thenReturn(Mono.just(1));
        when(notifications.createNotification(any())).thenAnswer(i -> Mono.just(i.getArgument(0)));

        new ReminderNotificationScheduler(events, mock(CrmNotificationRepository.class), notifications, null, null, null, null)
            .scanAndDispatchReminders();

        ArgumentCaptor<CrmNotification> sent = ArgumentCaptor.forClass(CrmNotification.class);
        verify(notifications, times(1)).createNotification(sent.capture());
        assertThat(sent.getValue().getTitle()).isEqualTo("Task: Near");
        assertThat(sent.getValue().getMessage()).startsWith("Deadline ").endsWith("Call the parents");
    }

    @Test
    void aReminderAlreadyClaimedElsewhereIsNotSentAgain() {
        CrmEventRepository events = mock(CrmEventRepository.class);
        CrmNotificationService notifications = mock(CrmNotificationService.class);
        FirebasePushNotificationService push = mock(FirebasePushNotificationService.class);
        when(events.findPendingReminders(any())).thenReturn(Flux.just(due(42L, "Call back")));
        when(events.claimForDispatch(any())).thenReturn(Mono.just(0));

        new ReminderNotificationScheduler(events, mock(CrmNotificationRepository.class), notifications, push, null, null, null)
            .scanAndDispatchReminders();

        verify(notifications, times(0)).createNotification(any());
        verify(push, times(0)).sendPushNotification(any(), any(), any(), any());
    }

    @Test
    void aUserWithoutADeviceNeverGetsOtherPeoplesTokens() {
        FirebasePushNotificationService push = new FirebasePushNotificationService();
        assertThat(push.countDevices("someone-without-a-device").block()).isZero();
    }
}
