package com.salescrm.web.rest;

import com.salescrm.domain.ReminderTone;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.ReminderToneService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * Reminder notification sounds. Everyone signed in may list tones and choose their own;
 * only administrators may add, remove or set the default.
 */
@RestController
@RequestMapping("/api/reminder-tones")
public class ReminderToneResource {

    private final ReminderToneService toneService;
    private final LeadAccessService accessService;

    public ReminderToneResource(ReminderToneService toneService, LeadAccessService accessService) {
        this.toneService = toneService;
        this.accessService = accessService;
    }

    @GetMapping("")
    public Mono<ResponseEntity<List<ReminderTone>>> list() {
        return toneService.findAll().collectList().map(ResponseEntity::ok);
    }

    /** Register an audio file already uploaded through {@code /api/files/upload?folder=tones}. */
    @PostMapping("")
    public Mono<ResponseEntity<ReminderTone>> create(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("name", "").trim();
        String url = body.getOrDefault("url", "").trim();
        String key = body.getOrDefault("fileKey", "").trim();
        if (name.isEmpty() || url.isEmpty() || !key.startsWith("reminder-tones/")) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tone name and an uploaded audio file are required"));
        }
        String shortName = name.length() > 100 ? name.substring(0, 100) : name;
        return accessService
            .requireAdmin()
            .then(accessService.currentScope())
            .flatMap(scope -> toneService.create(shortName, key, url, scope.getLogin()))
            .map(tone -> ResponseEntity.status(HttpStatus.CREATED).body(tone));
    }

    @PatchMapping("/{id}/default")
    public Mono<ResponseEntity<ReminderTone>> setDefault(@PathVariable Long id) {
        return accessService.requireAdmin().then(Mono.defer(() -> toneService.setDefault(id))).map(ResponseEntity::ok);
    }

    @DeleteMapping("/{id}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable Long id) {
        return accessService
            .requireAdmin()
            .then(Mono.defer(() -> toneService.delete(id)))
            .thenReturn(ResponseEntity.noContent().build());
    }

    /** The signed-in user's choice (null = following the default) and the tone they will hear. */
    @GetMapping("/preference")
    public Mono<ResponseEntity<Map<String, Object>>> myPreference() {
        return currentLogin().flatMap(this::preferenceView).map(ResponseEntity::ok);
    }

    @PutMapping("/preference")
    public Mono<ResponseEntity<Map<String, Object>>> setMyPreference(@RequestBody Map<String, Long> body) {
        return currentLogin()
            .flatMap(login -> toneService.setPreference(login, body.get("toneId")).then(preferenceView(login)))
            .map(ResponseEntity::ok);
    }

    private Mono<String> currentLogin() {
        return accessService
            .currentScope()
            .map(LeadAccessScope::getLogin)
            .filter(login -> !login.isBlank())
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Login required")));
    }

    private Mono<Map<String, Object>> preferenceView(String login) {
        return Mono.zip(
            toneService.getPreference(login).map(p -> java.util.Optional.ofNullable(p.getToneId())).defaultIfEmpty(java.util.Optional.empty()),
            toneService.resolveForUser(login).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty())
        ).map(t -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("toneId", t.getT1().orElse(null));
            view.put("tone", t.getT2().orElse(null));
            return view;
        });
    }
}
