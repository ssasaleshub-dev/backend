package com.salescrm.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.salescrm.domain.CallLog;
import com.salescrm.domain.Customer;
import com.salescrm.domain.Lead;
import com.salescrm.domain.User;
import com.salescrm.repository.CallLogRepository;
import com.salescrm.repository.CustomerRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.FileStorageService;
import com.salescrm.service.LeadActivityService;
import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import com.salescrm.service.FileStorageService.FileUploadResponse;
import com.salescrm.service.util.PhoneNormalizer;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.Assertions;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class CallLogServiceImplTest {

    @Mock private CallLogRepository callLogRepository;
    @Mock private CustomerRepository customerRepository;
    @Mock private LeadRepository leadRepository;
    @Mock private UserRepository userRepository;
    @Mock private FileStorageService fileStorageService;
    @Mock private LeadActivityService leadActivityService;
    @Mock private FilePart filePart;

    private CallLogServiceImpl callLogService;

    @BeforeEach
    void setUp() {
        callLogService = new CallLogServiceImpl(
            callLogRepository,
            customerRepository,
            leadRepository,
            userRepository,
            fileStorageService,
            leadActivityService,
            new PhoneNormalizer()
        );
    }

    // ─────────────────────────── syncCallLog ────────────────────────────

    @Test
    void syncCallLog_matchesLeadByPhone_andLogsActivity() {
        Customer customer = customer(55L, "+919876543210");
        Lead lead = lead(101L, 55L);
        User user = user("perumal", "Perumal", "P");

        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("perumal", "dev-1")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber("+919876543210")).thenReturn(Mono.just(customer));
        when(leadRepository.findByCustomer(55L)).thenReturn(Flux.just(lead));
        when(userRepository.findOneByLogin("perumal")).thenReturn(Mono.just(user));
        when(callLogRepository.save(any(CallLog.class))).thenAnswer(inv -> savedWith(inv.getArgument(0), 900L));
        when(leadActivityService.logActivity(any())).thenReturn(Mono.empty());

        CallLogSyncRequest req = syncRequest("9876543210", "OUTGOING", 125, "dev-1");

        CallLogDTO result = callLogService.syncCallLog(req, "perumal").block();

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(900L);
        assertThat(result.getLeadId()).isEqualTo(101L);
        assertThat(result.getCustomerId()).isEqualTo(55L);
        assertThat(result.getStatus()).isEqualTo("CONNECTED");
        assertThat(result.getAgentName()).isEqualTo("Perumal P");
        verify(leadActivityService, times(1)).logActivity(any());
    }

    @Test
    void findLeadsByPhone_givesAllLeadsNewestFirst_andSavesNothing() {
        when(customerRepository.findByPhoneNumber("+919876543210")).thenReturn(Mono.just(customer(55L, "+919876543210")));
        when(leadRepository.findByCustomer(55L)).thenReturn(Flux.just(lead(101L, 55L), lead(205L, 55L)));

        assertThat(callLogService.findLeadsByPhone("9876543210").map(l -> l.leadId()).collectList().block()).containsExactly(205L, 101L);
        verify(callLogRepository, never()).save(any());
    }

    @Test
    void findLeadsByPhone_otherNumber_isEmpty_andSavesNothing() {
        when(customerRepository.findByPhoneNumber(any())).thenReturn(Mono.empty());

        assertThat(callLogService.findLeadsByPhone("9000000000").collectList().block()).isEmpty();
        verify(callLogRepository, never()).save(any());
    }

    @Test
    void syncCallLog_deduplicatesByDeviceCallId() {
        CallLog existing = callLog(777L, 101L, "+919876543210", "dev-dup", "perumal");
        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("perumal", "dev-dup")).thenReturn(Mono.just(existing));

        CallLogSyncRequest req = syncRequest("+919876543210", null, null, "dev-dup");

        CallLogDTO result = callLogService.syncCallLog(req, "perumal").block();

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(777L);
        verify(callLogRepository, never()).save(any());
    }

    @Test
    void syncCallLog_phoneMatchesCustomer_butNoLead_savesWithCustomerIdOnly() {
        Customer customer = customer(55L, "+919876543210");
        User user = user("agent1", "Agent", "One");

        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("agent1", "dev-x")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber("+919876543210")).thenReturn(Mono.just(customer));
        when(leadRepository.findByCustomer(55L)).thenReturn(Flux.empty());
        when(userRepository.findOneByLogin("agent1")).thenReturn(Mono.just(user));
        when(callLogRepository.save(any(CallLog.class))).thenAnswer(inv -> savedWith(inv.getArgument(0), 800L));

        CallLogSyncRequest req = syncRequest("+919876543210", "OUTGOING", 60, "dev-x");

        CallLogDTO result = callLogService.syncCallLog(req, "agent1").block();

        assertThat(result.getLeadId()).isNull();
        assertThat(result.getCustomerId()).isEqualTo(55L);
        verify(leadActivityService, never()).logActivity(any()); // no lead → no activity
    }

    @Test
    void syncCallLog_noPhoneMatch_savesWithNullLeadAndCustomer() {
        User user = user("agent1", "Agent", "One");

        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("agent1", "dev-y")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber("+919000000000")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber("9000000000")).thenReturn(Mono.empty());
        when(userRepository.findOneByLogin("agent1")).thenReturn(Mono.just(user));
        when(callLogRepository.save(any(CallLog.class))).thenAnswer(inv -> savedWith(inv.getArgument(0), 801L));

        CallLogSyncRequest req = syncRequest("+919000000000", "OUTGOING", 0, "dev-y");

        CallLogDTO result = callLogService.syncCallLog(req, "agent1").block();

        assertThat(result.getLeadId()).isNull();
        assertThat(result.getCustomerId()).isNull();
        verify(leadActivityService, never()).logActivity(any());
    }

    @Test
    void syncCallLog_missedDirection_setsStatusMissed() {
        User user = user("agent1", "Agent", "One");

        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("agent1", "dev-miss")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber(any())).thenReturn(Mono.empty());
        when(userRepository.findOneByLogin("agent1")).thenReturn(Mono.just(user));
        when(callLogRepository.save(any(CallLog.class))).thenAnswer(inv -> savedWith(inv.getArgument(0), 802L));

        CallLogSyncRequest req = syncRequest("+910000000001", "MISSED", 0, "dev-miss");

        CallLogDTO result = callLogService.syncCallLog(req, "agent1").block();

        assertThat(result.getStatus()).isEqualTo("MISSED");
        assertThat(result.getDirection()).isEqualTo("MISSED");
    }

    @Test
    void syncCallLog_negativeDuration_defaultsToZeroAndNotAnswered() {
        User user = user("agent1", "Agent", "One");

        when(callLogRepository.findFirstByAgentLoginAndDeviceCallId("agent1", "dev-neg")).thenReturn(Mono.empty());
        when(customerRepository.findByPhoneNumber(any())).thenReturn(Mono.empty());
        when(userRepository.findOneByLogin("agent1")).thenReturn(Mono.just(user));
        when(callLogRepository.save(any(CallLog.class))).thenAnswer(inv -> savedWith(inv.getArgument(0), 803L));

        CallLogSyncRequest req = syncRequest("+910000000002", "OUTGOING", -5, "dev-neg");

        CallLogDTO result = callLogService.syncCallLog(req, "agent1").block();

        assertThat(result.getDurationSeconds()).isEqualTo(0);
        assertThat(result.getStatus()).isEqualTo("NOT_ANSWERED");
    }

    // ─────────────────────────── attachRecording ────────────────────────

    @Test
    void attachRecording_success_uploadsAndUpdatesUrl() {
        CallLog callLog = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        FileUploadResponse upload = new FileUploadResponse("https://r2.example.com/recording.mp3", "call-recordings/recording.mp3", "recording.mp3", "FILE", 102400L);

        when(callLogRepository.findById(10L)).thenReturn(Mono.just(callLog));
        when(fileStorageService.uploadFile(filePart, "call-recordings")).thenReturn(Mono.just(upload));
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 10L));

        CallLogDTO result = callLogService.attachRecording(10L, filePart, "agent1", false).block();

        assertThat(result.getRecordingUrl()).isEqualTo("https://r2.example.com/recording.mp3");
        assertThat(result.getRecordingKey()).isEqualTo("call-recordings/recording.mp3");
        assertThat(result.getRecordingFileName()).isEqualTo("recording.mp3");
    }

    @Test
    void attachRecording_wrongAgent_throwsAccessDenied() {
        CallLog callLog = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        when(callLogRepository.findById(10L)).thenReturn(Mono.just(callLog));

        Assertions.assertThrows(AccessDeniedException.class,
            () -> callLogService.attachRecording(10L, filePart, "other-agent", false).block());
    }

    @Test
    void attachRecording_adminCanAttachAnyAgentRecording() {
        CallLog callLog = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        FileUploadResponse upload = new FileUploadResponse("https://r2.example.com/rec2.mp3", "call-recordings/rec2.mp3", "rec2.mp3", "FILE", 50000L);

        when(callLogRepository.findById(10L)).thenReturn(Mono.just(callLog));
        when(fileStorageService.uploadFile(filePart, "call-recordings")).thenReturn(Mono.just(upload));
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 10L));

        CallLogDTO result = callLogService.attachRecording(10L, filePart, "admin-user", true).block();
        assertThat(result.getRecordingUrl()).contains("rec2.mp3");
    }

    @Test
    void attachRecording_callLogNotFound_throwsIllegalArgument() {
        when(callLogRepository.findById(999L)).thenReturn(Mono.empty());

        Assertions.assertThrows(IllegalArgumentException.class,
            () -> callLogService.attachRecording(999L, filePart, "agent1", false).block());
    }

    // ─────────────────────────── deleteRecording ────────────────────────

    @Test
    void deleteRecording_admin_deletesStorageFileAndClearsFields() {
        CallLog callLog = callLog(11L, 101L, "+91999", "dev-del", "agent1");
        callLog.setRecordingUrl("https://r2.example.com/call-recordings/rec.mp3");
        callLog.setRecordingKey("call-recordings/rec.mp3");
        callLog.setRecordingFileName("rec.mp3");
        callLog.setRecordingSize(2048L);

        when(callLogRepository.findById(11L)).thenReturn(Mono.just(callLog));
        when(fileStorageService.deleteFile("call-recordings/rec.mp3")).thenReturn(Mono.empty());
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 11L));

        CallLogDTO result = callLogService.deleteRecording(11L, true).block();

        verify(fileStorageService, times(1)).deleteFile("call-recordings/rec.mp3");
        assertThat(result).isNotNull();
        assertThat(result.getRecordingUrl()).isNull();
        assertThat(result.getRecordingKey()).isNull();
        assertThat(result.getRecordingFileName()).isNull();
        assertThat(result.getRecordingSize()).isNull();
    }

    @Test
    void deleteRecording_nonAdmin_throwsAccessDenied() {
        Assertions.assertThrows(AccessDeniedException.class,
            () -> callLogService.deleteRecording(11L, false).block());
        verifyNoInteractions(callLogRepository, fileStorageService);
    }

    @Test
    void deleteRecording_notFound_throwsNotFoundStatus() {
        when(callLogRepository.findById(999L)).thenReturn(Mono.empty());

        Assertions.assertThrows(ResponseStatusException.class,
            () -> callLogService.deleteRecording(999L, true).block());
    }

    // ─────────────────────────── updateCallLog ───────────────────────────

    @Test
    void updateCallLog_success_updatesStatusAndNotes() {
        CallLog callLog = callLog(20L, 101L, "+91999", "dev-u", "agent1");
        when(callLogRepository.findById(20L)).thenReturn(Mono.just(callLog));
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 20L));

        CallLogDTO result = callLogService.updateCallLog(20L, "CONNECTED", "Great call", "agent1", false).block();

        assertThat(result.getStatus()).isEqualTo("CONNECTED");
        assertThat(result.getNotes()).isEqualTo("Great call");
    }

    @Test
    void updateCallLog_wrongAgent_throwsAccessDenied() {
        CallLog callLog = callLog(20L, 101L, "+91999", "dev-u", "agent1");
        when(callLogRepository.findById(20L)).thenReturn(Mono.just(callLog));

        Assertions.assertThrows(AccessDeniedException.class,
            () -> callLogService.updateCallLog(20L, "CONNECTED", null, "other-agent", false).block());
    }

    @Test
    void updateCallLog_adminCanUpdateAnyLog() {
        CallLog callLog = callLog(20L, 101L, "+91999", "dev-u", "agent1");
        when(callLogRepository.findById(20L)).thenReturn(Mono.just(callLog));
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 20L));

        CallLogDTO result = callLogService.updateCallLog(20L, "NOT_ANSWERED", null, "admin-user", true).block();
        assertThat(result.getStatus()).isEqualTo("NOT_ANSWERED");
    }

    @Test
    void updateCallLog_callLogNotFound_throwsIllegalArgument() {
        when(callLogRepository.findById(404L)).thenReturn(Mono.empty());

        Assertions.assertThrows(IllegalArgumentException.class,
            () -> callLogService.updateCallLog(404L, "CONNECTED", null, "agent1", false).block());
    }

    // ─────────────────────────── getCallLogsForLead ──────────────────────

    @Test
    void getCallLogsForLead_returnsDtosInOrder() {
        CallLog c1 = callLog(1L, 101L, "+91111", "d1", "a1");
        CallLog c2 = callLog(2L, 101L, "+91111", "d2", "a1");
        when(callLogRepository.findByLeadIdOrderByEndedAtDesc(101L)).thenReturn(Flux.just(c1, c2));

        java.util.List<CallLogDTO> results = callLogService.getCallLogsForLead(101L).collectList().block();
        assertThat(results).hasSize(2);
        assertThat(results.get(0).getId()).isEqualTo(1L);
        assertThat(results.get(1).getId()).isEqualTo(2L);
    }

    // ─────────────────────────── getAllRecentCallLogs ─────────────────────

    @Test
    void getAllRecentCallLogs_capsLimitAt200() {
        when(callLogRepository.findAllRecent(200, 0)).thenReturn(Flux.empty());

        callLogService.getAllRecentCallLogs(9999, 0).blockFirst();

        verify(callLogRepository).findAllRecent(200, 0);
    }

    @Test
    void getAllRecentCallLogs_negativeLimitDefaultsTo1() {
        when(callLogRepository.findAllRecent(1, 0)).thenReturn(Flux.empty());

        callLogService.getAllRecentCallLogs(-10, 0).blockFirst();

        verify(callLogRepository).findAllRecent(1, 0);
    }

    @Test
    void getAllRecentCallLogs_negativeOffsetDefaultsTo0() {
        when(callLogRepository.findAllRecent(10, 0)).thenReturn(Flux.empty());

        callLogService.getAllRecentCallLogs(10, -5).blockFirst();

        verify(callLogRepository).findAllRecent(10, 0);
    }

    // ─────────────────────────── helpers ─────────────────────────────────

    private static Customer customer(Long id, String phone) {
        Customer c = new Customer();
        c.setId(id);
        c.setPhoneNumber(phone);
        return c;
    }

    private static Lead lead(Long id, Long customerId) {
        Lead l = new Lead();
        l.setId(id);
        l.setCustomerId(customerId);
        return l;
    }

    private static User user(String login, String first, String last) {
        User u = new User();
        u.setLogin(login);
        u.setFirstName(first);
        u.setLastName(last);
        return u;
    }

    private static CallLog callLog(Long id, Long leadId, String phone, String deviceCallId, String agentLogin) {
        CallLog c = new CallLog();
        c.setId(id);
        c.setLeadId(leadId);
        c.setPhoneNumber(phone);
        c.setDeviceCallId(deviceCallId);
        c.setAgentLogin(agentLogin);
        c.setDirection("OUTGOING");
        c.setStatus("CONNECTED");
        c.setDurationSeconds(60);
        c.setEndedAt(Instant.now());
        return c;
    }

    private static CallLogSyncRequest syncRequest(String phone, String direction, Integer duration, String deviceCallId) {
        CallLogSyncRequest r = new CallLogSyncRequest();
        r.setPhoneNumber(phone);
        r.setDirection(direction);
        r.setDurationSeconds(duration);
        r.setDeviceCallId(deviceCallId);
        r.setEndedAt(Instant.now());
        return r;
    }

    private static Mono<CallLog> savedWith(CallLog entity, Long id) {
        entity.setId(id);
        return Mono.just(entity);
    }
}
