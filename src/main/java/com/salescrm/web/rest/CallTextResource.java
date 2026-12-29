package com.salescrm.web.rest;

import com.salescrm.service.CallTranscriptService;
import com.salescrm.service.CallTranscriptService.CallTexts;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.util.LeadIdCrypto;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** What was said in the recorded calls of a lead. Kept apart from the calls, so a problem here leaves them alone. */
@RestController
@RequestMapping("/api")
public class CallTextResource {

    private final CallTranscriptService transcripts;
    private final LeadAccessService leadAccessService;

    public CallTextResource(CallTranscriptService transcripts, LeadAccessService leadAccessService) {
        this.transcripts = transcripts;
        this.leadAccessService = leadAccessService;
    }

    /** {@code GET /api/leads/{id}/call-texts} : For everyone who can open the lead. */
    @GetMapping(value = "/leads/{id}/call-texts", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<CallTexts> getCallTexts(@PathVariable("id") String id) {
        Long leadId = LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(new CallTexts(List.of(), false, Map.of()));
        }
        return leadAccessService.checkLeadAccess(leadId).then(Mono.defer(() -> transcripts.textsOf(leadId)));
    }

    /** {@code POST /api/leads/{id}/call-texts/{callId}} : Write this call down now. Answers with its state. */
    @PostMapping(value = "/leads/{id}/call-texts/{callId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Map<String, String>> askForText(@PathVariable("id") String id, @PathVariable("callId") Long callId) {
        Long leadId = LeadIdCrypto.decrypt(id);
        if (leadId == null) {
            return Mono.just(Map.of("state", "NONE"));
        }
        return leadAccessService
            .checkLeadAccess(leadId)
            .then(Mono.defer(() -> transcripts.ask(leadId, callId)))
            .map(state -> Map.of("state", state));
    }
}
