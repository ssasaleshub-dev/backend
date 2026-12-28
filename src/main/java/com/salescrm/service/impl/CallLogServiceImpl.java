package com.salescrm.service.impl;

import com.salescrm.domain.CallLog;
import com.salescrm.domain.Customer;
import com.salescrm.domain.Lead;
import com.salescrm.repository.CallLogRepository;
import com.salescrm.repository.CustomerRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.CallLogService;
import com.salescrm.service.FileStorageService;
import com.salescrm.service.LeadActivityService;
import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import com.salescrm.service.dto.LeadActivityDTO;
import com.salescrm.service.util.LeadIdCrypto;
import com.salescrm.service.util.PhoneNormalizer;
import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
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

    private final CallLogRepository callLogRepository;
    private final CustomerRepository customerRepository;
    private final LeadRepository leadRepository;
    private final UserRepository userRepository;
    private final FileStorageService fileStorageService;
    private final LeadActivityService leadActivityService;
    private final PhoneNormalizer phoneNormalizer;

    public CallLogServiceImpl(
        CallLogRepository callLogRepository,
        CustomerRepository customerRepository,
        LeadRepository leadRepository,
        UserRepository userRepository,
        @Autowired(required = false) FileStorageService fileStorageService,
        @Autowired(required = false) LeadActivityService leadActivityService,
        PhoneNormalizer phoneNormalizer
    ) {
        this.callLogRepository = callLogRepository;
        this.customerRepository = customerRepository;
        this.leadRepository = leadRepository;
        this.userRepository = userRepository;
        this.fileStorageService = fileStorageService;
        this.leadActivityService = leadActivityService;
        this.phoneNormalizer = phoneNormalizer;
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
        Mono<String> agentNameMono = userRepository
            .findOneByLogin(agentLogin)
            .map(u -> {
                String name = ((u.getFirstName() != null ? u.getFirstName() : "") + " " + (u.getLastName() != null ? u.getLastName() : "")).trim();
                return name.isEmpty() ? agentLogin : name;
            })
            .defaultIfEmpty(agentLogin);

        return Mono.zip(leadMatchMono, agentNameMono).flatMap(tuple -> {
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
            entity.setRecordingUrl(request.getRecordingUrl());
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
                return fileStorageService
                    .uploadFile(filePart, "call-recordings")
                    .flatMap(upload -> {
                        callLog.setRecordingUrl(upload.url());
                        callLog.setRecordingKey(upload.key());
                        callLog.setRecordingFileName(upload.fileName());
                        callLog.setRecordingSize(upload.fileSize());
                        return callLogRepository.save(callLog);
                    })
                    .map(this::toDto);
            });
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
        if (url != null) {
            int idx = url.indexOf("call-recordings/");
            if (idx >= 0) {
                return url.substring(idx);
            }
        }
        return null;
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
            String.format(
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
        dto.setRecordingUrl(entity.getRecordingUrl());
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
