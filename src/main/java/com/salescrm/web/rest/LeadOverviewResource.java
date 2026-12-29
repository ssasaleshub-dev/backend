package com.salescrm.web.rest;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadOverviewService;
import com.salescrm.service.util.LeadIdCrypto;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * One lead, only to look at.
 */
@RestController
@RequestMapping("/api/leads")
public class LeadOverviewResource {

    private final LeadOverviewService overviews;
    private final LeadAccessService access;

    public LeadOverviewResource(LeadOverviewService overviews, LeadAccessService access) {
        this.overviews = overviews;
        this.access = access;
    }

    /** {@code GET /{id}/overview} : for the marketing team and administrators, one lead by its token. */
    @GetMapping("/{id}/overview")
    public Mono<LeadOverviewService.Overview> get(@PathVariable String id) {
        Long lead = LeadIdCrypto.decrypt(id);
        Mono<LeadOverviewService.Overview> notFound = Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        return access
            .requireSeesAllLeads()
            .then(Mono.defer(() -> lead == null ? notFound : overviews.find(lead).switchIfEmpty(notFound)));
    }
}
