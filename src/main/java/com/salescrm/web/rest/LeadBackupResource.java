package com.salescrm.web.rest;

import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.LeadBackupService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/** Settings of the daily lead backup email. Super admins only: the file has every customer's details. */
@RestController
@RequestMapping("/api/app-settings/lead-backup")
@PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
public class LeadBackupResource {

    public record SaveRequest(boolean enabled, List<String> emails) {}

    private final LeadBackupService service;

    public LeadBackupResource(LeadBackupService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<LeadBackupService.Settings> get() {
        return service.getSettings();
    }

    @PutMapping
    public Mono<LeadBackupService.Settings> save(@RequestBody SaveRequest body) {
        return Mono.defer(() -> service.saveSettings(body.enabled(), body.emails()))
            .onErrorMap(IllegalArgumentException.class, LeadBackupResource::badRequest);
    }

    @PostMapping("/send-now")
    public Mono<LeadBackupService.Entry> sendNow() {
        return Mono.defer(service::sendNow)
            .onErrorMap(IllegalArgumentException.class, LeadBackupResource::badRequest);
    }

    private static ResponseStatusException badRequest(IllegalArgumentException e) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
