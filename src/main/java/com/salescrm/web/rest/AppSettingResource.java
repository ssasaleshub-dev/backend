package com.salescrm.web.rest;

import com.salescrm.service.AppSettingService;
import com.salescrm.service.LeadAccessService;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/** App-wide settings. Everyone signed in can read; only admins can change. */
@RestController
@RequestMapping("/api/app-settings")
public class AppSettingResource {

    private final AppSettingService service;
    private final LeadAccessService leadAccessService;

    public AppSettingResource(AppSettingService service, LeadAccessService leadAccessService) {
        this.service = service;
        this.leadAccessService = leadAccessService;
    }

    /** {"date": "2026-12-11"}: staff see only leads created on or after this date (blank = all leads). */
    @GetMapping("/staff-lead-cutoff")
    public Mono<Map<String, String>> getCutoff() {
        return service.getStaffLeadCutoffDate().map(d -> Map.of("date", d));
    }

    @PutMapping("/staff-lead-cutoff")
    public Mono<Map<String, String>> setCutoff(@RequestBody Map<String, String> body) {
        return leadAccessService
            .requireAdmin()
            .then(Mono.defer(() -> service.setStaffLeadCutoffDate(body.get("date"))))
            .map(d -> Map.of("date", d))
            .onErrorMap(DateTimeParseException.class, e -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use the format yyyy-MM-dd"));
    }
}
