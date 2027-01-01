package com.salescrm.service.impl;

import com.salescrm.domain.CallLog;
import com.salescrm.domain.Customer;
import com.salescrm.domain.Lead;
import com.salescrm.repository.CallLogRepository;
import com.salescrm.repository.CustomerRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.CallLogService;
import com.salescrm.service.CallRecordingDownloadService;
import com.salescrm.service.FileStorageService;
import com.salescrm.service.LeadActivityService;
import com.salescrm.service.PrivateFileLinks;
import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import com.salescrm.service.dto.LeadActivityDTO;
import com.salescrm.service.util.LeadIdCrypto;
import com.salescrm.service.util.PhoneNormalizer;
import com.salescrm.service.util.RecordingNames;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Implementation of {@link CallLogService} handling SIM call log syncing,
 * phone-number-to-lead matching, deduplication, and Cloudflare R2 recording uploads.
 */
@Service
@Transactional
public class CallLogServiceImpl implements CallLogService {

    private static final Logger LOG = LoggerFactory.getLogger(CallLogServiceImpl.class);

    /** Starts the device call id of an entry made from a recording alone. */
    private static final String FOUND = "recording-";
    /** Dialled at once after the tap on Call, or with its number in the phone's call log; other calls may have been with somebody else. */
    private static final Pattern SURELY_THIS_NUMBER = Pattern.compile("android-(direct|call)-");

    private final CallLogRepository callLogRepository;
    private final CustomerRepository customerRepository;
    private final LeadRepository leadRepository;
    private final UserRepository userRepository;
    private final FileStorageService fileStorageService;
    private final LeadActivityService leadActivityService;
    private final PhoneNormalizer phoneNormalizer;
    private final PrivateFileLinks fileLinks;

    public CallLogServiceImpl(
        CallLogRepository callLogRepository,
        CustomerRepository customerRepository,
        LeadRepository leadRepository,
        UserRepository userRepository,
        @Autowired(required = false) FileStorageService fileStorageService,
        @Autowired(required = false) LeadActivityService leadActivityService,
        PhoneNormalizer phoneNormalizer,
        PrivateFileLinks fileLinks
    ) {
        this.callLogRepository = callLogRepository;
        this.customerRepository = customerRepository;
        this.leadRepository = leadRepository;
        this.userRepository = userRepository;
        this.fileStorageService = fileStorageService;
        this.leadActivityService = leadActivityService;
        this.phoneNormalizer = phoneNormalizer;
        this.fileLinks = fileLinks;
    }

    @Override
    public Mono<CallLogDTO> syncCallLog(CallLogSyncRequest request, String agentLogin) {
        String normalizedLogin = agentLogin != null && !agentLogin.isBlank() ? agentLogin.trim().toLowerCase(Locale.ROOT) : "system";
        String deviceCallId = request.getDeviceCallId() != null && !request.getDeviceCallId().isBlank()
            ? request.getDeviceCallId().trim()
            : null;

        Mono<CallLog> existingCheck = deviceCallId != null
            ? callLogRepository.findFirstByAgentLoginAndDeviceCallId(normalizedLogin, deviceCallId)
            : Mono.empty();

        return existingCheck
            .map(this::toDto)
            .switchIfEmpty(Mono.defer(() -> createNewCallLog(request, normalizedLogin, deviceCallId)));
    }

    private Mono<CallLogDTO> createNewCallLog(CallLogSyncRequest request, String agentLogin, String deviceCallId) {
        String normalizedPhone = normalizePhone(request.getPhoneNumber());
        String direction = normalizeUpper(request.getDirection(), "OUTGOING");
        int duration = request.getDurationSeconds() != null && request.getDurationSeconds() >= 0 ? request.getDurationSeconds() : 0;
        String defaultStatus = "MISSED".equals(direction) ? "MISSED" : (duration > 0 ? "CONNECTED" : "NOT_ANSWERED");
        String status = normalizeUpper(request.getStatus(), defaultStatus);
        Instant endedAt = request.getEndedAt() != null ? request.getEndedAt() : Instant.now();
        Instant startedAt = request.getStartedAt() != null ? request.getStartedAt() : endedAt.minusSeconds(duration);

        Mono<LeadMatch> leadMatchMono = resolveLeadMatch(request.getLeadId(), normalizedPhone);

        return Mono.zip(leadMatchMono, agentName(agentLogin)).flatMap(tuple -> {
            LeadMatch match = tuple.getT1();
            String agentName = tuple.getT2();

            CallLog entity = new CallLog();
            entity.setLeadId(match.leadId());
            entity.setCustomerId(match.customerId());
            entity.setPhoneNumber(normalizedPhone);
            entity.setDirection(direction);
            entity.setStatus(status);
            entity.setDurationSeconds(duration);
            entity.setStartedAt(startedAt);
            entity.setEndedAt(endedAt);
            entity.setNotes(request.getNotes());
            entity.setAgentLogin(agentLogin);
            entity.setAgentName(agentName);
            entity.setDeviceCallId(deviceCallId);
            entity.setRecordingUrl(fileLinks.toSave(request.getRecordingUrl()));
            entity.setRecordingKey(request.getRecordingKey());
            entity.setRecordingFileName(request.getRecordingFileName());
            entity.setRecordingSize(request.getRecordingSize());
            entity.setCreatedAt(Instant.now());

            return callLogRepository
                .save(entity)
                .flatMap(saved -> recordLeadActivityIfMatched(saved).thenReturn(saved))
                .map(this::toDto);
        });
    }

    private Mono<String> agentName(String agentLogin) {
        return userRepository
            .findOneByLogin(agentLogin)
            .map(u -> {
                String name = ((u.getFirstName() != null ? u.getFirstName() : "") + " " + (u.getLastName() != null ? u.getLastName() : "")).trim();
                return name.isEmpty() ? agentLogin : name;
            })
            .defaultIfEmpty(agentLogin);
    }

    @Override
    public Mono<CallLogDTO> attachRecording(Long callLogId, FilePart filePart, String agentLogin, boolean isAdmin) {
        if (fileStorageService == null) {
            return Mono.error(new IllegalStateException("Cloudflare R2 file storage is not configured"));
        }
        return callLogRepository
            .findById(callLogId)
            .switchIfEmpty(Mono.error(new IllegalArgumentException("CallLog not found: " + callLogId)))
            .flatMap(callLog -> {
                if (!isAdmin && !callLog.getAgentLogin().equalsIgnoreCase(agentLogin)) {
                    return Mono.error(new AccessDeniedException("You cannot attach a recording to another agent's call"));
                }
                AtomicReference<String> hash = new AtomicReference<>();
                return fileStorageService
                    .uploadFile(filePart, "call-recordings", (fileHash, size) -> {
                        hash.set(fileHash);
                        return Mono.just(true);
                    })
                    .flatMap(upload ->
                        // Read again: the outcome may have been saved while a long recording was on its way
                        callLogRepository.findById(callLogId).flatMap(fresh -> saveRecording(fresh, upload, hash.get()))
                    )
                    .flatMap(saved -> removeFoundCopy(saved).thenReturn(saved))
                    .map(this::toDto);
            });
    }

    private Mono<CallLog> saveRecording(CallLog callLog, FileStorageService.FileUploadResponse upload, String hash) {
        callLog.setRecordingUrl(upload.url());
        callLog.setRecordingKey(upload.key());
        callLog.setRecordingFileName(upload.fileName());
        callLog.setRecordingSize(upload.fileSize());
        callLog.setRecordingHash(hash);
        return callLogRepository.save(callLog);
    }

    /** The recording was found on the phone before its call reached the server: the call replaces that entry. */
    private Mono<Void> removeFoundCopy(CallLog call) {
        return callLogRepository
            .findByRecordingHash(call.getRecordingHash())
            .filter(copy ->
                !copy.getId().equals(call.getId()) &&
                copy.getRecordingUrl() != null &&
                copy.getNotes() == null &&
                call.getLeadId() != null &&
                call.getLeadId().equals(copy.getLeadId()) &&
                copy.getDeviceCallId() != null &&
                copy.getDeviceCallId().startsWith(FOUND)
            )
            .concatMap(copy -> callLogRepository.delete(copy).then(Mono.defer(() -> fileStorageService.deleteFile(copy.getRecordingKey()))))
            .then();
    }

    /** Without one transaction around it: a long upload would hold a database connection all the time. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Mono<CallLogDTO> addFoundRecording(FoundRecording found, FilePart filePart, String agentLogin) {
        if (fileStorageService == null) {
            return Mono.error(new IllegalStateException("Cloudflare R2 file storage is not configured"));
        }
        String login = agentLogin.trim().toLowerCase(Locale.ROOT);
        return leadRepository
            .findById(found.leadId())
            .flatMap(lead -> Mono.justOrEmpty(lead.getCustomerId()))
            .flatMap(customerRepository::findById)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Lead not found")))
            .filterWhen(customer -> isOfLead(filePart.filename(), customer, found.leadId(), login))
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "The recording is not of this lead's number")))
            .flatMap(customer -> {
                AtomicReference<String> hash = new AtomicReference<>();
                AtomicReference<Long> callId = new AtomicReference<>();
                return fileStorageService
                    .uploadFile(filePart, "call-recordings", (fileHash, size) -> {
                        hash.set(fileHash);
                        return callLogRepository
                            .findByRecordingHash(fileHash)
                            .hasElements()
                            .flatMap(known ->
                                known
                                    ? Mono.just(false)
                                    : callLogRepository
                                          .findByLeadIdOrderByEndedAtDesc(found.leadId())
                                          .collectList()
                                          .map(calls -> {
                                              if (savedBeforeHashes(calls, filePart.filename(), size)) return false;
                                              Optional<CallLog> call = callWithoutRecording(calls, found.endedAt(), login);
                                              call.ifPresent(c -> callId.set(c.getId()));
                                              return call.map(c -> c.getRecordingHash() == null).orElse(true); // a hash without a recording: deleted
                                          })
                            );
                    })
                    .flatMap(upload ->
                        callId.get() != null
                            ? callLogRepository.findById(callId.get()).flatMap(call -> saveRecording(call, upload, hash.get()))
                            : agentName(login).flatMap(name ->
                                  saveRecording(foundCall(found, customer, login, name, hash.get()), upload, hash.get()).flatMap(saved ->
                                      recordLeadActivityIfMatched(saved).thenReturn(saved)
                                  )
                              )
                    );
            })
            .map(this::toDto);
    }

    private static CallLog foundCall(FoundRecording found, Customer customer, String login, String agentName, String hash) {
        CallLog call = new CallLog();
        call.setLeadId(found.leadId());
        call.setCustomerId(customer.getId());
        call.setPhoneNumber(customer.getPhoneNumber());
        call.setDirection("INCOMING".equals(found.direction()) || "OUTGOING".equals(found.direction()) ? found.direction() : "UNKNOWN");
        call.setStatus("CONNECTED");
        call.setDurationSeconds(found.durationSeconds());
        call.setStartedAt(found.endedAt().minusSeconds(found.durationSeconds()));
        call.setEndedAt(found.endedAt());
        call.setAgentLogin(login);
        call.setAgentName(agentName);
        call.setDeviceCallId(FOUND + hash);
        return call;
    }

    /**
     * By the number in its name, or by the contact's name when calls this person made to the lead from the app were recorded
     * under it: one that was surely with the lead, or two others, as staff may have dialled somebody else once.
     */
    private Mono<Boolean> isOfLead(String fileName, Customer customer, Long leadId, String login) {
        if (namesNumber(fileName, customer.getPhoneNumber())) return Mono.just(true);
        String contact = RecordingNames.contactOf(fileName);
        if (contact == null) return Mono.just(false);
        return callLogRepository
            .findByLeadIdOrderByEndedAtDesc(leadId)
            .filter(call -> login.equalsIgnoreCase(call.getAgentLogin()))
            .filter(call -> call.getDeviceCallId() != null && call.getDeviceCallId().startsWith("android-"))
            .filter(call -> contact.equals(RecordingNames.contactOf(call.getRecordingFileName())))
            .collectList()
            .map(calls ->
                calls.stream().anyMatch(call -> SURELY_THIS_NUMBER.matcher(call.getDeviceCallId()).lookingAt()) ||
                calls.stream().map(CallLog::getRecordingFileName).distinct().count() >= 2
            );
    }

    private static boolean namesNumber(String fileName, String phoneNumber) {
        String digits = phoneNumber == null ? "" : phoneNumber.replaceAll("[^0-9]", "");
        String number = digits.substring(Math.max(0, digits.length() - 10));
        return number.length() >= 8 && fileName != null && fileName.replaceAll("[\\s().-]", "").contains(number);
    }

    /** Recordings saved before the hash was kept are known by their name and size. */
    private static boolean savedBeforeHashes(List<CallLog> calls, String fileName, long size) {
        return calls
            .stream()
            .anyMatch(c ->
                c.getRecordingHash() == null &&
                c.getRecordingSize() != null &&
                c.getRecordingSize() == size &&
                fileName.equals(c.getRecordingFileName())
            );
    }

    /** This person's call that ended when the recording did, by the same limits as on the phone. */
    private static Optional<CallLog> callWithoutRecording(List<CallLog> calls, Instant recordedUntil, String login) {
        return calls
            .stream()
            .filter(c -> c.getRecordingUrl() == null && login.equalsIgnoreCase(c.getAgentLogin()))
            .filter(c -> c.getDurationSeconds() != null && c.getDurationSeconds() > 0)
            .filter(c -> !recordedUntil.isAfter(c.getEndedAt().plusSeconds(45)))
            .filter(c -> !recordedUntil.isBefore(c.getEndedAt().minusSeconds(c.getDurationSeconds() + 30L)))
            .min(Comparator.comparing(c -> Duration.between(c.getEndedAt(), recordedUntil).abs()));
    }

    @Override
    public Mono<CallLogDTO> deleteRecording(Long callLogId, boolean isAdmin) {
        if (!isAdmin) {
            return Mono.error(new AccessDeniedException("Only administrators can delete call recordings"));
        }
        return callLogRepository
            .findById(callLogId)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CallLog not found: " + callLogId)))
            .flatMap(callLog -> {
                String keyToDelete = resolveRecordingKey(callLog);
                Mono<Void> storageDelete = (fileStorageService != null && keyToDelete != null && !keyToDelete.isBlank())
                    ? fileStorageService.deleteFile(keyToDelete)
                    : Mono.empty();

                return storageDelete.then(
                    Mono.defer(() -> {
                        if (callLog.getRecordingHash() == null) callLog.setRecordingHash("deleted");
                        callLog.setRecordingUrl(null);
                        callLog.setRecordingKey(null);
                        callLog.setRecordingFileName(null);
                        callLog.setRecordingSize(null);
                        return callLogRepository.save(callLog);
                    })
                );
            })
            .map(this::toDto);
    }

    private static String resolveRecordingKey(CallLog callLog) {
        String key = callLog.getRecordingKey();
        if (key != null && !key.isBlank()) {
            return key.trim();
        }
        String url = callLog.getRecordingUrl();
        return url == null ? null : CallRecordingDownloadService.keyIn(url);
    }

    @Override
    public Mono<CallLogDTO> updateCallLog(Long callLogId, String status, String notes, String agentLogin, boolean isAdmin) {
        return callLogRepository
            .findById(callLogId)
            .switchIfEmpty(Mono.error(new IllegalArgumentException("CallLog not found: " + callLogId)))
            .flatMap(callLog -> {
                if (!isAdmin && !callLog.getAgentLogin().equalsIgnoreCase(agentLogin)) {
                    return Mono.error(new AccessDeniedException("You cannot update another agent's call log"));
                }
                if (status != null && !status.isBlank()) {
                    callLog.setStatus(status.trim().toUpperCase(Locale.ROOT));
                }
                if (notes != null) {
                    callLog.setNotes(notes);
                }
                return callLogRepository.save(callLog).map(this::toDto);
            });
    }

    @Override
    @Transactional(readOnly = true)
    public Flux<CallLogDTO> getCallLogsForLead(Long leadId) {
        return callLogRepository.findByLeadIdOrderByEndedAtDesc(leadId).map(this::toDto);
    }

    @Override
    @Transactional(readOnly = true)
    public Flux<CallLogDTO> getCallLogsForAgent(String agentLogin) {
        String normalized = agentLogin != null ? agentLogin.trim().toLowerCase(Locale.ROOT) : "";
        return callLogRepository.findByAgentLoginOrderByEndedAtDesc(normalized).map(this::toDto);
    }

    @Override
    @Transactional(readOnly = true)
    public Flux<CallLogDTO> getAllRecentCallLogs(int limit, int offset) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        int safeOffset = Math.max(offset, 0);
        return callLogRepository.findAllRecent(safeLimit, safeOffset).map(this::toDto);
    }

    @Override
    public Flux<PhoneLead> findLeadsByPhone(String phoneNumber) {
        String phone = normalizePhone(phoneNumber);
        if (phone.isBlank()) {
            return Flux.empty();
        }
        return customerRepository
            .findByPhoneNumber(phone)
            .switchIfEmpty(Mono.defer(() -> findCustomerByDigitsSuffix(phone)))
            .flatMapMany(customer ->
                leadRepository.findByCustomer(customer.getId()).map(lead -> new PhoneLead(lead.getId(), customer.getFullName()))
            )
            .sort(Comparator.comparing(PhoneLead::leadId).reversed());
    }

    private Mono<LeadMatch> resolveLeadMatch(String rawLeadId, String normalizedPhone) {
        Long explicitId = rawLeadId != null && !rawLeadId.isBlank() ? LeadIdCrypto.decrypt(rawLeadId) : null;
        if (explicitId != null) {
            return leadRepository
                .findById(explicitId)
                .map(lead -> new LeadMatch(lead.getId(), lead.getCustomerId()))
                .defaultIfEmpty(new LeadMatch(explicitId, null));
        }
        if (normalizedPhone == null || normalizedPhone.isBlank()) {
            return Mono.just(new LeadMatch(null, null));
        }

        return customerRepository
            .findByPhoneNumber(normalizedPhone)
            .switchIfEmpty(Mono.defer(() -> findCustomerByDigitsSuffix(normalizedPhone)))
            .flatMap(customer ->
                leadRepository
                    .findByCustomer(customer.getId())
                    .sort((a, b) -> Long.compare(b.getId() != null ? b.getId() : 0L, a.getId() != null ? a.getId() : 0L))
                    .next()
                    .map(lead -> new LeadMatch(lead.getId(), customer.getId()))
                    .defaultIfEmpty(new LeadMatch(null, customer.getId()))
            )
            .defaultIfEmpty(new LeadMatch(null, null));
    }

    private Mono<Customer> findCustomerByDigitsSuffix(String phone) {
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() < 10) {
            return Mono.empty();
        }
        String last10 = digits.substring(digits.length() - 10);
        return customerRepository
            .findByPhoneNumber("+91" + last10)
            .switchIfEmpty(customerRepository.findByPhoneNumber(last10));
    }

    private Mono<Void> recordLeadActivityIfMatched(CallLog saved) {
        if (saved.getLeadId() == null || leadActivityService == null) {
            return Mono.empty();
        }
        LeadActivityDTO activity = new LeadActivityDTO();
        activity.setLeadId(saved.getLeadId());
        activity.setUserId(saved.getAgentLogin());
        activity.setUserName(saved.getAgentName() != null ? saved.getAgentName() : saved.getAgentLogin());
        activity.setActionType("OUTREACH");
        activity.setSummary(
            "UNKNOWN".equals(saved.getDirection())
                ? String.format("Call recording added (%s)", formatDuration(saved.getDurationSeconds()))
                : String.format(
                      "%s call (%s) - %s",
                      capitalize(saved.getDirection()),
                      formatDuration(saved.getDurationSeconds()),
                      saved.getStatus()
                  )
        );
        activity.setDetails(saved.getNotes());
        activity.setCreatedAt(saved.getEndedAt());

        return leadActivityService
            .logActivity(activity)
            .doOnError(err -> LOG.warn("[CALL-LOG] Failed to log LeadActivity for call {}: {}", saved.getId(), err.getMessage()))
            .onErrorResume(err -> Mono.empty())
            .then();
    }

    private String normalizePhone(String raw) {
        String normalized = phoneNormalizer != null ? phoneNormalizer.normalize(raw) : raw;
        return normalized != null ? normalized.trim() : "";
    }

    private static String normalizeUpper(String val, String fallback) {
        return (val != null && !val.isBlank()) ? val.trim().toUpperCase(Locale.ROOT) : fallback;
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String formatDuration(Integer seconds) {
        int total = seconds != null ? seconds : 0;
        int mins = total / 60;
        int secs = total % 60;
        return mins > 0 ? String.format("%dm %02ds", mins, secs) : String.format("%ds", secs);
    }

    private CallLogDTO toDto(CallLog entity) {
        CallLogDTO dto = new CallLogDTO();
        dto.setId(entity.getId());
        dto.setLeadId(entity.getLeadId());
        dto.setLeadToken(entity.getLeadId() != null ? LeadIdCrypto.encrypt(entity.getLeadId()) : null);
        dto.setCustomerId(entity.getCustomerId());
        dto.setPhoneNumber(entity.getPhoneNumber());
        dto.setDirection(entity.getDirection());
        dto.setStatus(entity.getStatus());
        dto.setDurationSeconds(entity.getDurationSeconds());
        dto.setStartedAt(entity.getStartedAt());
        dto.setEndedAt(entity.getEndedAt());
        dto.setRecordingUrl(fileLinks.toOpen(entity.getRecordingUrl()));
        dto.setRecordingKey(entity.getRecordingKey());
        dto.setRecordingFileName(entity.getRecordingFileName());
        dto.setRecordingSize(entity.getRecordingSize());
        dto.setNotes(entity.getNotes());
        dto.setAgentLogin(entity.getAgentLogin());
        dto.setAgentName(entity.getAgentName());
        dto.setDeviceCallId(entity.getDeviceCallId());
        dto.setCreatedAt(entity.getCreatedAt());
        return dto;
    }

    private record LeadMatch(Long leadId, Long customerId) {}
}
