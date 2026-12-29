package com.salescrm.service;

import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import java.time.Instant;
import org.springframework.http.codec.multipart.FilePart;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Service for tracking device/SIM phone calls and attaching call recordings to Cloudflare R2.
 */
public interface CallLogService {
    Mono<CallLogDTO> syncCallLog(CallLogSyncRequest request, String agentLogin);

    Mono<CallLogDTO> attachRecording(Long callLogId, FilePart filePart, String agentLogin, boolean isAdmin);

    /**
     * Saves a recording that a phone still had for this lead: with its call when that one has no recording yet, otherwise
     * as a new entry. Empty when the recording is already saved, or an admin deleted it.
     */
    Mono<CallLogDTO> addFoundRecording(FoundRecording found, FilePart filePart, String agentLogin);

    /** @param direction INCOMING or OUTGOING when the phone knows it */
    record FoundRecording(Long leadId, Instant endedAt, int durationSeconds, String direction) {}

    Mono<CallLogDTO> deleteRecording(Long callLogId, boolean isAdmin);

    Mono<CallLogDTO> updateCallLog(Long callLogId, String status, String notes, String agentLogin, boolean isAdmin);

    /** The leads with this phone number, newest first; empty when the number belongs to no lead. Saves nothing. */
    Flux<PhoneLead> findLeadsByPhone(String phoneNumber);

    record PhoneLead(Long leadId, String name) {}

    Flux<CallLogDTO> getCallLogsForLead(Long leadId);

    Flux<CallLogDTO> getCallLogsForAgent(String agentLogin);

    Flux<CallLogDTO> getAllRecentCallLogs(int limit, int offset);
}
