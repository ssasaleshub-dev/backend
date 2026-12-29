package com.salescrm.web.rest;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadFollowUpService;
import com.salescrm.service.dto.LeadFollowUpDTO;
import com.salescrm.service.util.LeadIdCrypto;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * Follow-ups 1 to 6 of a lead.
 */
@RestController
@RequestMapping("/api/leads")
public class LeadFollowUpResource {

    private final LeadFollowUpService followUps;
    private final LeadAccessService access;

    public LeadFollowUpResource(LeadFollowUpService followUps, LeadAccessService access) {
        this.followUps = followUps;
        this.access = access;
    }

    /** {@code GET /follow-ups} : for administrators and the marketing team, the follow-ups of all leads that have any, by lead token. */
    @GetMapping("/follow-ups")
    public Mono<Map<String, List<LeadFollowUpDTO>>> getAll() {
        return access
            .requireSeesAllLeads()
            .then(Mono.defer(followUps::findAll))
            .map(byLead -> {
                Map<String, List<LeadFollowUpDTO>> byToken = new LinkedHashMap<>();
                byLead.forEach((lead, list) -> byToken.put(LeadIdCrypto.encrypt(lead), list));
                return byToken;
            });
    }

    /** {@code GET /next-activities} : for the marketing team and administrators, the open reminder of each lead that has one, by lead token. */
    @GetMapping("/next-activities")
    public Mono<Map<String, LeadFollowUpService.NextActivity>> getNextActivities() {
        return access
            .requireSeesAllLeads()
            .then(Mono.defer(followUps::nextActivities))
            .map(byLead -> {
                Map<String, LeadFollowUpService.NextActivity> byToken = new LinkedHashMap<>();
                byLead.forEach((lead, next) -> byToken.put(LeadIdCrypto.encrypt(lead), next));
                return byToken;
            });
    }

    /** {@code GET} : only the filled-in follow-ups. */
    @GetMapping("/{id}/follow-ups")
    public Mono<List<LeadFollowUpDTO>> get(@PathVariable String id) {
        return leadId(id).flatMap(lead -> access.checkLeadAccess(lead).then(Mono.defer(() -> followUps.findByLead(lead).collectList())));
    }

    /** {@code PUT} : saves the follow-ups in the body and answers with all of them. */
    @PutMapping("/{id}/follow-ups")
    public Mono<List<LeadFollowUpDTO>> save(@PathVariable String id, @RequestBody List<LeadFollowUpDTO> changes) {
        for (LeadFollowUpDTO c : changes) {
            if (c == null || c.step() < 1 || c.step() > LeadFollowUpService.STEPS) {
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "There are only follow-ups 1 to 6"));
            }
            if (c.feedback() != null && c.feedback().length() > LeadFollowUpService.MAX_FEEDBACK) {
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "The feedback is too long"));
            }
        }
        return leadId(id).flatMap(lead ->
            access
                .checkLeadAccess(lead)
                .then(Mono.defer(access::currentScope))
                .flatMap(scope -> followUps.save(lead, changes, scope.getLogin()))
                .then(Mono.defer(() -> followUps.findByLead(lead).collectList()))
        );
    }

    private static Mono<Long> leadId(String id) {
        Long lead = LeadIdCrypto.decrypt(id);
        return lead == null ? Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)) : Mono.just(lead);
    }
}
