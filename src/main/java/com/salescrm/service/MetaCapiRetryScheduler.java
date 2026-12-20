package com.salescrm.service;

import com.salescrm.service.client.MetaConversionsClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 5 minutes, tries again the events Meta did not accept (up to 5 attempts each). */
@Component
public class MetaCapiRetryScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(MetaCapiRetryScheduler.class);

    private final MetaCapiEventService events;
    private final MetaConversionsClient client;

    public MetaCapiRetryScheduler(MetaCapiEventService events, MetaConversionsClient client) {
        this.events = events;
        this.client = client;
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
    public void retryFailed() {
        events
            .dueForRetry()
            .concatMap(row -> client.resend(((Number) row.get("id")).longValue(), String.valueOf(row.get("payload")), (String) row.get("dataset_id")))
            .doOnError(e -> LOG.warn("Meta CAPI retry run failed: {}", e.getMessage()))
            .onErrorResume(e -> reactor.core.publisher.Mono.empty())
            .subscribe();
    }
}
