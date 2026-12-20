package com.salescrm.web.rest;

import com.salescrm.config.MetaCapiProperties;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.MetaCapiEventService;
import com.salescrm.service.client.MetaConversionsClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** Admin view of what was sent to Meta (Conversions API): the list, the totals, and retry. */
@RestController
@RequestMapping("/api/admin/meta-capi")
public class MetaCapiResource {

    private final MetaCapiEventService events;
    private final MetaConversionsClient client;
    private final MetaCapiProperties properties;
    private final LeadAccessService leadAccessService;

    public MetaCapiResource(
        MetaCapiEventService events,
        MetaConversionsClient client,
        MetaCapiProperties properties,
        LeadAccessService leadAccessService
    ) {
        this.events = events;
        this.client = client;
        this.properties = properties;
        this.leadAccessService = leadAccessService;
    }

    @GetMapping("/summary")
    public Mono<Map<String, Object>> summary() {
        return leadAccessService
            .requireAdmin()
            .then(events.counts().collectList())
            .map(rows -> {
                Map<String, Long> counts = new HashMap<>();
                for (Map<String, Object> r : rows) {
                    counts.put(String.valueOf(r.get("status")), ((Number) r.get("n")).longValue());
                }
                Map<String, Object> out = new HashMap<>();
                out.put("enabled", properties.isEnabled());
                out.put("datasetId", properties.getDatasetId());
                // Names and dataset ids only: the tokens never leave the server
                out.put(
                    "accounts",
                    properties.targets().stream().map(t -> Map.of("name", t.name(), "datasetId", t.datasetId())).toList()
                );
                out.put("sent", counts.getOrDefault("SENT", 0L));
                out.put("failed", counts.getOrDefault("FAILED", 0L));
                out.put("pending", counts.getOrDefault("PENDING", 0L));
                return out;
            });
    }

    @GetMapping("/events")
    public Mono<List<Map<String, Object>>> list(@RequestParam(defaultValue = "100") int limit) {
        return leadAccessService.requireAdmin().then(events.latest(limit).collectList());
    }

    @PostMapping("/events/{id}/retry")
    public Mono<Map<String, String>> retry(@PathVariable Long id) {
        return leadAccessService
            .requireAdmin()
            .then(events.findById(id))
            .flatMap(row -> client.resend(((Number) row.get("id")).longValue(), String.valueOf(row.get("payload")), (String) row.get("dataset_id")))
            .thenReturn(Map.of("status", "done"));
    }

    @PostMapping("/retry-failed")
    public Mono<Map<String, String>> retryAllFailed() {
        return leadAccessService
            .requireAdmin()
            .then(
                events
                    .failed()
                    .concatMap(row -> client.resend(((Number) row.get("id")).longValue(), String.valueOf(row.get("payload")), (String) row.get("dataset_id")))
                    .then()
            )
            .thenReturn(Map.of("status", "done"));
    }
}
