package com.salescrm.web.rest;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadBackupService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/** Settings of the daily lead backup email. Admins only: the file has every customer's details. */
@RestController
@RequestMapping("/api/app-settings/lead-backup")
public class LeadBackupResource {

    public record SaveRequest(boolean enabled, List<String> emails) {}

    private final LeadBackupService service;
    private final LeadAccessService leadAccessService;

    public LeadBackupResource(LeadBackupService service, LeadAccessService leadAccessService) {
        this.service = service;
        this.leadAccessService = leadAccessService;
    }

    @GetMapping
    public Mono<LeadBackupService.Settings> get() {
        return leadAccessService.requireAdmin().then(Mono.defer(service::getSettings));
    }

    @PutMapping
    public Mono<LeadBackupService.Settings> save(@RequestBody SaveRequest body) {
        return leadAccessService
            .requireAdmin()
            .then(Mono.defer(() -> service.saveSettings(body.enabled(), body.emails())))
            .onErrorMap(IllegalArgumentException.class, LeadBackupResource::badRequest);
    }

    @PostMapping("/send-now")
    public Mono<LeadBackupService.Entry> sendNow() {
        return leadAccessService
            .requireAdmin()
            .then(Mono.defer(service::sendNow))
            .onErrorMap(IllegalArgumentException.class, LeadBackupResource::badRequest);
    }

    private static ResponseStatusException badRequest(IllegalArgumentException e) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
