package com.salescrm.web.rest;

import com.salescrm.service.CampaignProgramService;
import com.salescrm.service.LeadAccessService;
import com.salescrm.security.SecurityUtils;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** Which program each Meta campaign belongs to (admins change it; every signed-in user can read it). */
@RestController
@RequestMapping("/api/campaign-programs")
public class CampaignProgramResource {

    private final CampaignProgramService service;
    private final LeadAccessService leadAccessService;

    public CampaignProgramResource(CampaignProgramService service, LeadAccessService leadAccessService) {
        this.service = service;
        this.leadAccessService = leadAccessService;
    }

    @GetMapping("")
    public Mono<List<CampaignProgramService.Entry>> list() {
        return service.findAll().collectList();
    }

    /** Body: {"visaType": "LLB_ADMISSION"} (or "AUTO" to clear). Returns how many existing leads were moved. */
    @PutMapping("/{campaignId}")
    public Mono<ResponseEntity<Map<String, Object>>> set(@PathVariable Long campaignId, @RequestBody Map<String, String> body) {
        return leadAccessService
            .requireAdmin()
            .then(SecurityUtils.getCurrentUserLogin().defaultIfEmpty(""))
            .flatMap(login -> service.setProgram(campaignId, body.get("visaType"), login))
            .map(moved -> ResponseEntity.ok(Map.<String, Object>of("campaignId", campaignId, "visaType", String.valueOf(body.get("visaType")), "updatedLeads", moved)));
    }
}
