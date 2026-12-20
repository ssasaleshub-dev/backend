package com.salescrm.service.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salescrm.config.MetaCapiProperties;
import com.salescrm.service.MetaCapiEventService;
import com.salescrm.domain.enumeration.LeadStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * Tells Meta when a lead moves to a new stage in the CRM (Conversions API for CRM), so Meta can find
 * more people like the leads that really convert. Failures are only logged: they must never block staff.
 */
@Component
public class MetaConversionsClient {

    private static final Logger LOG = LoggerFactory.getLogger(MetaConversionsClient.class);

    private final MetaCapiProperties properties;
    private final WebClient webClient;
    private final MetaCapiEventService eventLog;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MetaConversionsClient(MetaCapiProperties properties, WebClient.Builder builder, MetaCapiEventService eventLog) {
        this.properties = properties;
        this.eventLog = eventLog;
        this.webClient = builder.baseUrl(properties.getBaseUrl()).build();
    }

    /** Stage names as they appear in Meta. */
    static String eventName(LeadStatus status) {
        if (status == null) {
            return "Lead";
        }
        return switch (status) {
            case CREATED -> "Lead";
            case CONTACTED -> "Contacted";
            case QUALIFIED -> "Qualified";
            case COUNSELLING_COMPLETED -> "Counselling Completed";
            case PROPOSAL_SENT -> "Documents Received";
            case NEGOTIATION -> "Application Started";
            case CONVERTED -> "Admission Confirmed";
            case WON -> "Visa Success";
            case LOST -> "Lost";
        };
    }

    /** Lowercase, trimmed, SHA-256 in hex: the way Meta asks for contact details. */
    static String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Digits only, with the country code (10 digit Indian numbers get 91). */
    static String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() == 10 ? "91" + digits : digits;
    }

    /**
     * Sends one stage change to the Meta account the lead's page belongs to, and keeps a record of it. Does nothing when
     * that account has no token, when there is nothing to match the person with, or when Meta already has this stage.
     */
    public Mono<Void> sendStageChange(Long leadId, LeadStatus status, String metaLeadId, String phone, String email, String pageId) {
        MetaCapiProperties.Target target = properties.targetForPage(pageId);
        if (target == null) {
            return Mono.empty();
        }
        Map<String, Object> userData = new HashMap<>();
        if (metaLeadId != null && metaLeadId.matches("\\d{15,17}")) {
            userData.put("lead_id", Long.parseLong(metaLeadId));
        }
        String normalizedPhone = normalizePhone(phone);
        if (normalizedPhone != null) {
            userData.put("ph", List.of(hash(normalizedPhone)));
        }
        if (email != null && !email.isBlank()) {
            userData.put("em", List.of(hash(email.trim().toLowerCase(Locale.ROOT))));
        }
        if (userData.isEmpty()) {
            return Mono.empty();
        }

        String name = eventName(status);
        Map<String, Object> customData = new HashMap<>();
        customData.put("event_source", "crm");
        customData.put("lead_event_source", properties.getLeadEventSource());

        Map<String, Object> event = new HashMap<>();
        event.put("action_source", "system_generated");
        event.put("custom_data", customData);
        event.put("event_name", name);
        event.put("event_time", Instant.now().getEpochSecond());
        event.put("user_data", userData);

        String body;
        try {
            body = objectMapper.writeValueAsString(Map.of("data", List.of(event)));
        } catch (Exception e) {
            LOG.warn("Meta CAPI: could not build '{}': {}", name, e.getMessage());
            return Mono.empty();
        }

        return eventLog
            .alreadySent(leadId, name)
            .flatMap(sent -> {
                if (sent) {
                    LOG.debug("Meta CAPI: '{}' already sent for lead {}, skipping", name, leadId);
                    return Mono.<Void>empty();
                }
                return eventLog.record(leadId, name, body, target.datasetId()).flatMap(id -> post(target, id, name, body));
            })
            .onErrorResume(e -> {
                LOG.warn("Meta CAPI: could not record '{}': {}", name, e.getMessage());
                return Mono.empty();
            });
    }

    /** Sends a saved event again, to the same account as the first time (used by the retry job and the Retry buttons). */
    public Mono<Void> resend(Long id, String body, String datasetId) {
        if (!properties.isEnabled()) {
            return Mono.empty();
        }
        MetaCapiProperties.Target target = properties.targetForDataset(datasetId);
        if (target == null) {
            return eventLog.markFailed(id, "The Meta account for this event is not set up on the server");
        }
        return post(target, id, "retry", body);
    }

    private Mono<Void> post(MetaCapiProperties.Target target, Long id, String name, String body) {
        return webClient
            .post()
            .uri("/{version}/{dataset}/events?access_token={token}", properties.getApiVersion(), target.datasetId(), target.accessToken())
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .bodyValue(body)
            .retrieve()
            .toBodilessEntity()
            .timeout(Duration.ofSeconds(10))
            .flatMap(r -> {
                LOG.info("Meta CAPI: sent '{}' (event {})", name, id);
                return eventLog.markSent(id);
            })
            .onErrorResume(e -> {
                String reason = e instanceof WebClientResponseException w ? w.getStatusCode() + " " + w.getResponseBodyAsString() : e.getMessage();
                LOG.warn("Meta CAPI: could not send '{}' (event {}): {}", name, id, reason);
                return eventLog.markFailed(id, reason);
            });
    }
}
