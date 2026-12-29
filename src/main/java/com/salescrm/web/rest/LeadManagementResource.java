package com.salescrm.web.rest;

import com.salescrm.service.LeadChangeLogService;
import com.salescrm.service.LeadDetailedService;
import com.salescrm.service.dto.LeadDetailedDTO;
import com.salescrm.service.dto.LeadQualityUpdateDTO;
import com.salescrm.service.dto.LeadStatusUpdateDTO;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/**
 * REST controller for enriched lead views and lifecycle state transitions.
 */
@RestController
@RequestMapping("/api/leads")
public class LeadManagementResource {

    private static final Logger LOG = LoggerFactory.getLogger(LeadManagementResource.class);

    private final LeadDetailedService leadDetailedService;
    private final LeadChangeLogService changeLog;

    public LeadManagementResource(LeadDetailedService leadDetailedService, LeadChangeLogService changeLog) {
        this.leadDetailedService = leadDetailedService;
        this.changeLog = changeLog;
    }

    /**
     * {@code GET /api/leads/detailed} : Get all leads enriched with customer, attribution and preference data,
     * scoped to the authenticated user's role (or filtered by visaType for admin/unauthenticated).
     *
     * @param visaType optional visa filter (e.g. WORK_VISA, STUDY_VISA, DOMESTIC_COLLEGE_ADMISSION)
     * @return the list of detailed leads
     */
    @GetMapping("/detailed")
    public Mono<ResponseEntity<List<LeadDetailedDTO>>> getAllDetailedLeads(
        @RequestParam(name = "visaType", required = false) String visaType,
        @RequestParam(name = "offset", required = false) Integer offset,
        @RequestParam(name = "limit", required = false) Integer limit
    ) {
        LOG.debug("REST request to get enriched leads with visaType: {} offset: {} limit: {}", visaType, offset, limit);
        return leadDetailedService.findAllDetailed(visaType)
            .collectList()
            .map(all -> {
                // No offset/limit: the whole list, as before. With them: just that slice (newest first) and the total in a header.
                if (offset == null && limit == null) {
                    return ResponseEntity.ok(all);
                }
                int from = Math.min(Math.max(offset == null ? 0 : offset, 0), all.size());
                int to = limit == null || limit < 0 ? all.size() : (int) Math.min((long) from + limit, all.size());
                return ResponseEntity.ok().header("X-Total-Count", String.valueOf(all.size())).body(all.subList(from, to));
            });
    }

    /**
     * {@code GET /api/leads/detailed/:id} : Get single enriched lead by ID.
     *
     * @param id lead ID
     * @return the detailed lead
     */
    @GetMapping("/detailed/{id}")
    public Mono<ResponseEntity<LeadDetailedDTO>> getDetailedLead(@PathVariable String id) {
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        LOG.debug("REST request to get detailed lead: {}", id);
        return leadDetailedService.findDetailedById(leadId)
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code GET /api/leads/detailed/:id/duplicates} : other leads with the same phone or email, among those the user may see.
     * The phone app asks for these instead of downloading every lead.
     */
    @GetMapping("/detailed/{id}/duplicates")
    public Mono<ResponseEntity<List<LeadDetailedDTO>>> getDuplicates(@PathVariable String id) {
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return leadDetailedService
            .findDetailedById(leadId)
            .flatMap(lead ->
                leadDetailedService.findAllDetailed(null).filter(other -> !leadId.equals(other.getId()) && samePerson(lead, other)).collectList()
            )
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /** Same rule as the lead page: the last 10 digits of the phone, or the same email. */
    private static boolean samePerson(LeadDetailedDTO a, LeadDetailedDTO b) {
        String phoneA = digits(a.getPhoneNumber());
        String phoneB = digits(b.getPhoneNumber());
        boolean samePhone = phoneA.length() >= 7 && phoneB.length() >= 7 && (phoneB.endsWith(last10(phoneA)) || phoneA.endsWith(last10(phoneB)));
        String email = a.getEmail() == null ? "" : a.getEmail().trim();
        return samePhone || (!email.isEmpty() && b.getEmail() != null && email.equalsIgnoreCase(b.getEmail().trim()));
    }

    private static String digits(String phone) {
        return phone == null ? "" : phone.replaceAll("\\D", "");
    }

    private static String last10(String digits) {
        return digits.substring(Math.max(0, digits.length() - 10));
    }

    /**
     * {@code PATCH /api/leads/:id/status} : Update the status and notes of a lead.
     *
     * @param id lead ID
     * @param updateDTO status update payload
     * @return the updated detailed lead
     */
    @PatchMapping("/{id}/status")
    public Mono<ResponseEntity<LeadDetailedDTO>> updateLeadStatus(
        @PathVariable String id,
        @Valid @RequestBody LeadStatusUpdateDTO updateDTO
    ) {
        LOG.debug("REST request to update status for lead {}: {}", id, updateDTO.getStatus());
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return changeLog.track(leadId, leadDetailedService.updateStatus(leadId, updateDTO.getStatus(), updateDTO.getNotes()))
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code PATCH /api/leads/:id/quality} : Mark a lead as Hot, Warm or Cold (null takes the mark off).
     */
    @PatchMapping("/{id}/quality")
    public Mono<ResponseEntity<LeadDetailedDTO>> updateLeadQuality(@PathVariable String id, @RequestBody LeadQualityUpdateDTO update) {
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return leadDetailedService.updateQuality(leadId, update.quality())
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code PATCH /api/leads/:id/source} : Save where a lead came from (Meta Ads, Calls, Direct Walk-in ...).
     */
    @PatchMapping("/{id}/source")
    public Mono<ResponseEntity<LeadDetailedDTO>> updateLeadSource(
        @PathVariable String id,
        @RequestBody com.salescrm.service.dto.LeadSourceUpdateDTO update
    ) {
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return leadDetailedService.updateSource(leadId, update.source())
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code PATCH /api/leads/:id/personal} : Save the salutation, address and district of a candidate.
     */
    @PatchMapping("/{id}/personal")
    public Mono<ResponseEntity<LeadDetailedDTO>> updateLeadPersonal(
        @PathVariable String id,
        @RequestBody com.salescrm.service.dto.LeadPersonalDTO update
    ) {
        if (update.problem() != null) {
            return Mono.error(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, update.problem()));
        }
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return leadDetailedService.updatePersonal(leadId, update)
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    /**
     * {@code PATCH /api/leads/:id/assign} : Assign a lead to a staff member.
     *
     * @param id lead ID
     * @param payload map containing "assignedTo" staff login
     * @return the updated detailed lead
     */
    @PatchMapping("/{id}/assign")
    public Mono<ResponseEntity<LeadDetailedDTO>> assignLead(
        @PathVariable String id,
        @RequestBody java.util.Map<String, String> payload
    ) {
        String assignedTo = payload != null ? payload.get("assignedTo") : null;
        LOG.debug("REST request to assign lead {} to staff {}", id, assignedTo);
        Long leadId = com.salescrm.service.util.LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        return changeLog.track(leadId, leadDetailedService.updateAssignment(leadId, assignedTo))
            .map(ResponseEntity::ok)
            .defaultIfEmpty(ResponseEntity.notFound().build());
    }
}
