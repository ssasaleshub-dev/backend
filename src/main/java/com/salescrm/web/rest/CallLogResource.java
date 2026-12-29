package com.salescrm.web.rest;

import com.salescrm.service.CallLogService;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.dto.CallLogDTO;
import com.salescrm.service.dto.CallLogSyncRequest;
import com.salescrm.service.util.LeadIdCrypto;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * REST controller for tracking device/SIM calls and attaching call recordings.
 */
@RestController
@RequestMapping("/api")
public class CallLogResource {

    private static final Logger LOG = LoggerFactory.getLogger(CallLogResource.class);

    private final CallLogService callLogService;
    private final LeadAccessService leadAccessService;

    public CallLogResource(CallLogService callLogService, LeadAccessService leadAccessService) {
        this.callLogService = callLogService;
        this.leadAccessService = leadAccessService;
    }

    /**
     * {@code POST /api/call-logs/sync} : Sync a completed SIM/device call log from the mobile app.
     * Automatically matches the phone number to an existing CRM Lead when {@code leadId} is omitted
     * and deduplicates by {@code deviceCallId}.
     */
    @PostMapping(value = "/call-logs/sync", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CallLogDTO>> syncCallLog(@Valid @RequestBody CallLogSyncRequest request) {
        return leadAccessService
            .currentScope()
            .flatMap(scope -> {
                String login = scope.getLogin().isBlank() ? "system" : scope.getLogin();
                LOG.debug("REST request to sync CallLog for phone {} by {}", request.getPhoneNumber(), login);
                return callLogService.syncCallLog(request, login);
            })
            .map(dto -> ResponseEntity.status(HttpStatus.CREATED).body(dto));
    }

    /**
     * {@code POST /api/call-logs/match} : The newest lead with this phone number that the current user can see, if any.
     * The phone app asks this before it saves a call it found on the phone, so private calls are never stored.
     */
    @PostMapping(value = "/call-logs/match", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Map<String, Object>> matchPhone(@RequestBody Map<String, String> body) {
        String phone = body != null ? body.get("phoneNumber") : null;
        if (phone == null || phone.isBlank()) {
            return Mono.just(Map.of("matched", false));
        }
        return callLogService
            .findLeadsByPhone(phone)
            .filterWhen(lead -> leadAccessService.canAccessLead(lead.leadId()))
            .next()
            .map(lead ->
                Map.<String, Object>of(
                    "matched",
                    true,
                    "leadId",
                    LeadIdCrypto.encrypt(lead.leadId()),
                    "leadName",
                    lead.name() == null ? "" : lead.name()
                )
            )
            .defaultIfEmpty(Map.of("matched", false));
    }

    /**
     * {@code POST /api/call-logs/{id}/recording} : Upload and attach an audio recording file to a call log.
     */
    @PostMapping(value = "/call-logs/{id}/recording", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CallLogDTO>> uploadRecording(
        @PathVariable("id") Long id,
        @RequestPart("file") Mono<FilePart> filePartMono
    ) {
        return leadAccessService
            .currentScope()
            .flatMap(scope ->
                filePartMono.flatMap(filePart -> callLogService.attachRecording(id, filePart, scope.getLogin(), scope.isAdmin()))
            )
            .map(ResponseEntity::ok);
    }

    /**
     * {@code POST /api/leads/{id}/recordings} : A recording of this lead's number that a phone still had when the lead was
     * opened there. 204 when it is already saved.
     *
     * @param endedAt when the recording ended, in milliseconds.
     */
    @PostMapping(value = "/leads/{id}/recordings", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CallLogDTO>> addFoundRecording(
        @PathVariable("id") String id,
        @RequestParam("endedAt") long endedAt,
        @RequestParam(name = "duration", defaultValue = "0") int duration,
        @RequestParam(name = "direction", required = false) String direction,
        @RequestPart("file") Mono<FilePart> filePartMono
    ) {
        Long leadId = LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Lead not found"));
        }
        Instant ended = Instant.ofEpochMilli(Math.max(0, Math.min(endedAt, System.currentTimeMillis())));
        var found = new CallLogService.FoundRecording(leadId, ended, Math.max(0, Math.min(duration, 86_400)), direction);
        return leadAccessService
            .checkLeadAccess(leadId)
            .then(Mono.defer(leadAccessService::currentScope))
            .flatMap(scope -> filePartMono.flatMap(filePart -> callLogService.addFoundRecording(found, filePart, scope.getLogin())))
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.noContent().build());
    }

    /**
     * {@code DELETE /api/call-logs/{id}/recording} : Admin-only removal of an attached call recording.
     */
    @DeleteMapping(value = "/call-logs/{id}/recording", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CallLogDTO>> deleteRecording(@PathVariable("id") Long id) {
        return leadAccessService
            .requireAdmin()
            .then(Mono.defer(() -> callLogService.deleteRecording(id, true)))
            .map(ResponseEntity::ok);
    }

    /**
     * {@code PATCH /api/call-logs/{id}} : Update status or notes on a synced call log.
     */
    @PatchMapping(value = "/call-logs/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CallLogDTO>> updateCallLog(@PathVariable("id") Long id, @RequestBody Map<String, String> body) {
        String status = body != null ? body.get("status") : null;
        String notes = body != null ? body.get("notes") : null;
        return leadAccessService
            .currentScope()
            .flatMap(scope -> callLogService.updateCallLog(id, status, notes, scope.getLogin(), scope.isAdmin()))
            .map(ResponseEntity::ok);
    }

    /**
     * {@code GET /api/leads/{id}/call-logs} : Get all call logs and recordings for a lead.
     */
    @GetMapping(value = "/leads/{id}/call-logs", produces = MediaType.APPLICATION_JSON_VALUE)
    public Flux<CallLogDTO> getLeadCallLogs(@PathVariable("id") String id) {
        Long leadId = LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Flux.empty();
        }
        return leadAccessService.checkLeadAccess(leadId).thenMany(Flux.defer(() -> callLogService.getCallLogsForLead(leadId)));
    }

    /**
     * {@code GET /api/call-logs/my} : Get the current user's recent call logs.
     */
    @GetMapping(value = "/call-logs/my", produces = MediaType.APPLICATION_JSON_VALUE)
    public Flux<CallLogDTO> getMyCallLogs() {
        return leadAccessService.currentScope().flatMapMany(scope -> callLogService.getCallLogsForAgent(scope.getLogin()));
    }

    /**
     * {@code GET /api/call-logs} : Admin-only list of recent call logs across the team.
     */
    @GetMapping(value = "/call-logs", produces = MediaType.APPLICATION_JSON_VALUE)
    public Flux<CallLogDTO> getAllCallLogs(
        @RequestParam(name = "limit", defaultValue = "50") int limit,
        @RequestParam(name = "offset", defaultValue = "0") int offset
    ) {
        return leadAccessService.requireAdmin().thenMany(Flux.defer(() -> callLogService.getAllRecentCallLogs(limit, offset)));
    }
}
