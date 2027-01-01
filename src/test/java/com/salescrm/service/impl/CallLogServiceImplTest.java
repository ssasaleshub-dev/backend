package com.salescrm.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
import com.salescrm.service.PrivateFileLinksTest;
import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import com.salescrm.service.CallLogService.FoundRecording;
import com.salescrm.service.FileStorageService.FileUploadResponse;
import com.salescrm.service.FileStorageService.UploadCheck;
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
            new PhoneNormalizer(),
            PrivateFileLinksTest.example()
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

    /** The storage as the service sees it: asks the check first, then stores or not. */
    private void storageGives(FileUploadResponse upload, String hash) {
        when(fileStorageService.uploadFile(eq(filePart), eq("call-recordings"), any(UploadCheck.class))).thenAnswer(inv ->
            inv.<UploadCheck>getArgument(2).store(hash, upload.fileSize()).flatMap(store -> store ? Mono.just(upload) : Mono.empty())
        );
    }

    @Test
    void attachRecording_success_uploadsAndUpdatesUrl() {
        CallLog callLog = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        FileUploadResponse upload = new FileUploadResponse("https://r2.example.com/recording.mp3", "call-recordings/recording.mp3", "recording.mp3", "FILE", 102400L);

        when(callLogRepository.findById(10L)).thenReturn(Mono.just(callLog));
        storageGives(upload, "h1");
        when(callLogRepository.findByRecordingHash("h1")).thenReturn(Flux.just(callLog));
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 10L));

        CallLogDTO result = callLogService.attachRecording(10L, filePart, "agent1", false).block();
        assertThat(callLog.getRecordingHash()).isEqualTo("h1");
        verify(callLogRepository, never()).delete(any());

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
        storageGives(upload, "h2");
        when(callLogRepository.findByRecordingHash("h2")).thenReturn(Flux.empty());
        when(callLogRepository.save(any())).thenAnswer(inv -> savedWith(inv.getArgument(0), 10L));

        CallLogDTO result = callLogService.attachRecording(10L, filePart, "admin-user", true).block();
        assertThat(result.getRecordingUrl()).contains("rec2.mp3");
    }

    @Test
    void attachRecording_keepsAnOutcomeSavedDuringTheUpload() {
        CallLog before = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        CallLog during = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        during.setStatus("BUSY");
        during.setNotes("Call back at 5");
        when(callLogRepository.findById(10L)).thenReturn(Mono.just(before), Mono.just(during));
        storageGives(new FileUploadResponse("u", "k", "r.mp3", "FILE", 5L), "h3");
        when(callLogRepository.findByRecordingHash("h3")).thenReturn(Flux.empty());
        when(callLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        CallLogDTO result = callLogService.attachRecording(10L, filePart, "agent1", false).block();

        assertThat(result.getStatus()).isEqualTo("BUSY");
        assertThat(result.getNotes()).isEqualTo("Call back at 5");
        assertThat(result.getRecordingUrl()).isEqualTo("u");
    }

    @Test
    void attachRecording_replacesTheEntryMadeFromTheSameRecordingOnly() {
        CallLog call = callLog(10L, 101L, "+91999", "dev-r", "agent1");
        CallLog copy = withRecording(callLog(11L, 101L, "+91999", "recording-h4", "agent1"), "copy-key", "h4");
        CallLog otherLead = withRecording(callLog(12L, 202L, "+91999", "recording-h4", "agent1"), "other-key", "h4");
        CallLog realCall = withRecording(callLog(13L, 101L, "+91999", "dev-z", "agent1"), "real-key", "h4");
        when(callLogRepository.findById(10L)).thenReturn(Mono.just(call));
        storageGives(new FileUploadResponse("u", "k", "r.mp3", "FILE", 5L), "h4");
        when(callLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(callLogRepository.findByRecordingHash("h4")).thenReturn(Flux.just(call, copy, otherLead, realCall));
        when(callLogRepository.delete(copy)).thenReturn(Mono.empty());
        when(fileStorageService.deleteFile("copy-key")).thenReturn(Mono.empty());

        callLogService.attachRecording(10L, filePart, "agent1", false).block();

        verify(callLogRepository, times(1)).delete(any());
        verify(fileStorageService, times(1)).deleteFile(any());
    }

    // ─────────────────────────── addFoundRecording ──────────────────────

    private static final Instant ENDED = Instant.parse("2026-12-20T10:00:00Z");
    private static final String NAME = "Call recording 98765 43210_20261220.m4a";

    private static CallLog withRecording(CallLog c, String key, String hash) {
        c.setRecordingUrl("https://r2.example.com/" + key);
        c.setRecordingKey(key);
        c.setRecordingHash(hash);
        return c;
    }

    private static CallLog callEnding(long id, Instant ended, int seconds, String agent) {
        CallLog c = callLog(id, 101L, "+919876543210", "dev-" + id, agent);
        c.setEndedAt(ended);
        c.setDurationSeconds(seconds);
        return c;
    }

    /** What the server answers for a recording of 300 s that ended at ENDED, when the lead already has these calls. */
    private CallLogDTO found(String fileName, CallLog... calls) {
        when(filePart.filename()).thenReturn(fileName);
        when(leadRepository.findById(101L)).thenReturn(Mono.just(lead(101L, 55L)));
        when(customerRepository.findById(55L)).thenReturn(Mono.just(customer(55L, "+919876543210")));
        lenient()
            .doAnswer(inv ->
                inv
                    .<UploadCheck>getArgument(2)
                    .store("hash", 5000L)
                    .flatMap(store -> store ? Mono.just(new FileUploadResponse("u", "k", fileName, "FILE", 5000L)) : Mono.empty())
            )
            .when(fileStorageService)
            .uploadFile(eq(filePart), eq("call-recordings"), any(UploadCheck.class));
        lenient().when(callLogRepository.findByRecordingHash("hash")).thenReturn(Flux.just(calls).filter(c -> "hash".equals(c.getRecordingHash())));
        lenient().when(callLogRepository.findByLeadIdOrderByEndedAtDesc(101L)).thenReturn(Flux.just(calls));
        lenient().doAnswer(inv -> Flux.just(calls).filter(c -> c.getId().equals(inv.getArgument(0))).next()).when(callLogRepository).findById(any(Long.class));
        lenient().doAnswer(inv -> Mono.just(inv.getArgument(0))).when(callLogRepository).save(any());
        lenient().when(userRepository.findOneByLogin("agent1")).thenReturn(Mono.just(user("agent1", "Agent", "One")));
        lenient().when(leadActivityService.logActivity(any())).thenReturn(Mono.empty());
        return callLogService.addFoundRecording(new FoundRecording(101L, ENDED, 300, null), filePart, "Agent1").block();
    }

    @Test
    void found_withoutACall_isANewEntryOfThisLead() {
        CallLogDTO saved = found(NAME, callEnding(1L, ENDED.minusSeconds(900), 60, "agent1"));

        assertThat(saved.getId()).isNull(); // new
        assertThat(saved.getLeadId()).isEqualTo(101L);
        assertThat(saved.getCustomerId()).isEqualTo(55L);
        assertThat(saved.getDirection()).isEqualTo("UNKNOWN");
        assertThat(saved.getStatus()).isEqualTo("CONNECTED");
        assertThat(saved.getStartedAt()).isEqualTo(ENDED.minusSeconds(300));
        assertThat(saved.getEndedAt()).isEqualTo(ENDED);
        assertThat(saved.getAgentName()).isEqualTo("Agent One");
        assertThat(saved.getRecordingUrl()).isEqualTo("u");
        assertThat(saved.getDeviceCallId()).isEqualTo("recording-hash");
        verify(leadActivityService).logActivity(argThat(a -> "Call recording added (5m 00s)".equals(a.getSummary())));
    }

    @Test
    void found_goesToTheNearestCallOfThisPersonThatHasNoRecording() {
        CallLogDTO saved = found(
            NAME,
            callEnding(1L, ENDED.plusSeconds(30), 200, "agent1"),
            callEnding(2L, ENDED.minusSeconds(3), 297, "agent1"),
            callEnding(3L, ENDED, 300, "someone-else"),
            callEnding(4L, ENDED, 0, "agent1")
        );

        assertThat(saved.getId()).isEqualTo(2L);
        assertThat(saved.getDirection()).isEqualTo("OUTGOING");
        assertThat(saved.getRecordingUrl()).isEqualTo("u");
        verify(leadActivityService, never()).logActivity(any());
    }

    @Test
    void found_sameContent_evenRenamed_isNotSavedAgain() {
        assertThat(found("renamed 9876543210.mp3", withRecording(callEnding(1L, ENDED, 300, "agent1"), "key", "hash"))).isNull();
        verify(callLogRepository, never()).save(any());
    }

    @Test
    void found_savedBeforeHashes_isKnownByNameAndSize() {
        CallLog old = withRecording(callEnding(1L, ENDED.minusSeconds(5000), 300, "agent1"), "key", null);
        old.setRecordingFileName(NAME);
        old.setRecordingSize(5000L);
        assertThat(found(NAME, old)).isNull();

        old.setRecordingSize(4999L);
        assertThat(found(NAME, old)).isNotNull();
    }

    @Test
    void found_deletedByAnAdmin_doesNotComeBack() {
        CallLog deleted = callEnding(1L, ENDED, 300, "agent1");
        deleted.setRecordingHash("hash");
        assertThat(found(NAME, deleted)).isNull();

        deleted.setRecordingHash("deleted"); // the recording was saved before hashes were kept
        assertThat(found(NAME, deleted)).isNull();
        verify(callLogRepository, never()).save(any());
    }

    @Test
    void found_ofAnotherNumber_isRefusedBeforeItIsStored() {
        for (String name : new String[] { "Somebody_20261220100000.m4a", "Call 9876500000.m4a" }) {
            assertThat(Assertions.assertThrows(ResponseStatusException.class, () -> found(name)).getStatusCode().value()).isEqualTo(400);
        }
        verifyNoInteractions(fileStorageService);
    }

    @Test
    void found_underTheContactsName_isKnownByARecordedCallOfThisPersonToTheLead() {
        String incoming = "Call Anna Example😎_261220_152500.m4a";
        CallLog made = withRecording(callEnding(1L, ENDED.minusSeconds(5000), 300, "agent1"), "key", "other");
        made.setRecordingFileName("Call Anna Example😎_261220_130500.m4a");
        made.setDeviceCallId("android-direct-1");
        assertThat(found(incoming, made)).isNotNull();

        assertThatIsRefused(() -> found("Call Another Example_261220_152500.m4a", made));
        assertThatIsRefused(() -> found("Call_261220_152500.m4a", made));

        made.setAgentLogin("someone-else"); // their phone may have another person under this name
        assertThatIsRefused(() -> found(incoming, made));

        made.setAgentLogin("agent1");
        // Found by its name alone, or dialled long after the tap on Call and so perhaps with somebody else
        for (String notSure : new String[] { "recording-other", "android-fallback-1", null }) {
            made.setDeviceCallId(notSure);
            assertThatIsRefused(() -> found(incoming, made));
        }
    }

    @Test
    void found_underTheContactsName_isKnownByTwoCallsOfAnOlderApp() {
        String incoming = "Call Anna Example_261220_152500.m4a";
        CallLog one = withRecording(callEnding(1L, ENDED.minusSeconds(5000), 300, "agent1"), "key", "other");
        one.setRecordingFileName("Call Anna Example_261220_130500.m4a");
        one.setDeviceCallId("android-fallback-1");
        CallLog two = withRecording(callEnding(2L, ENDED.minusSeconds(9000), 300, "agent1"), "key2", "other2");
        two.setDeviceCallId("android-fallback-2");

        two.setRecordingFileName("Call Another Example_261220_120500.m4a");
        assertThatIsRefused(() -> found(incoming, one, two));
        two.setRecordingFileName(one.getRecordingFileName()); // the same recording twice is one proof
        assertThatIsRefused(() -> found(incoming, one, two));

        two.setRecordingFileName("Call Anna Example_261220_120500.m4a");
        assertThat(found(incoming, one, two)).isNotNull();
    }

    private static void assertThatIsRefused(org.junit.jupiter.api.function.Executable upload) {
        assertThat(Assertions.assertThrows(ResponseStatusException.class, upload).getStatusCode().value()).isEqualTo(400);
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
        assertThat(callLog.getRecordingHash()).isEqualTo("deleted");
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
