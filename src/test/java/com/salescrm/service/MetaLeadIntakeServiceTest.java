package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salescrm.config.FacebookProperties;
import com.salescrm.domain.Lead;
import com.salescrm.service.MetaLeadInboxService.Item;
import com.salescrm.service.client.FacebookGraphApiClient;
import com.salescrm.service.dto.facebook.FacebookWebhookPayloadDTO;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class MetaLeadIntakeServiceTest {

    private final MetaLeadInboxService inbox = mock(MetaLeadInboxService.class);
    private final FacebookLeadService leads = mock(FacebookLeadService.class);
    private final FacebookGraphApiClient meta = mock(FacebookGraphApiClient.class);
    private final FacebookProperties props = new FacebookProperties();
    private MetaLeadIntakeService service;

    @BeforeEach
    void setUp() {
        props.setPageAccessToken("tok");
        when(inbox.nextDue()).thenReturn(Mono.empty());
        when(inbox.markDone(anyString(), anyString())).thenReturn(Mono.empty());
        when(inbox.markFailed(anyString(), anyString())).thenReturn(Mono.empty());
        when(inbox.moment(anyString())).thenReturn(Mono.empty());
        when(inbox.saveMoment(anyString(), any())).thenReturn(Mono.empty());
        when(inbox.add(any(), any(), any(), any(), any())).thenReturn(Mono.just(true));
        service = new MetaLeadIntakeService(inbox, leads, meta, props, null, null, null, true);
    }

    @Test
    void storesTheIdsOfAWebhookCall() throws Exception {
        String json =
            """
            {"object":"page","entry":[{"id":"77777","changes":[
              {"field":"leadgen","value":{"leadgen_id":"1001","form_id":"5"}},
              {"field":"feed","value":{}}]}]}
            """;
        service.store(new ObjectMapper().readValue(json, FacebookWebhookPayloadDTO.class)).block();
        verify(inbox).add("1001", "77777", null, "5", "WEBHOOK");
    }

    @Test
    void aFailedLeadIsKeptAndTheNextOnesAreStillSaved() {
        when(inbox.nextDue()).thenReturn(
            Mono.just(new Item("1", "p", null, null, 0)),
            Mono.just(new Item("2", "p", null, null, 0)),
            Mono.just(new Item("3", "p", null, null, 0)),
            Mono.empty()
        );
        when(leads.processLead(eq("1"), any(), any(), any())).thenReturn(
            Mono.error(new IllegalStateException("400 {\"error\":{\"message\":\"Session has expired\"}}"))
        );
        when(leads.processLead(eq("2"), any(), any(), any())).thenReturn(Mono.just(new Lead()));
        when(leads.processLead(eq("3"), any(), any(), any())).thenReturn(Mono.empty());

        service.saveWaiting().block(Duration.ofSeconds(5));

        verify(inbox).markFailed("1", "Session has expired");
        verify(inbox, never()).markDone(eq("1"), anyString());
        verify(inbox).markDone("2", "SAVED");
        verify(inbox).markDone("3", "SKIPPED");
    }

    @Test
    void theCheckUsesKnownFormsWhenListingIsNotAllowed() {
        when(inbox.knownPages()).thenReturn(Flux.just("77777"));
        when(inbox.recentForms("77777")).thenReturn(Flux.just("55555"));
        when(meta.getActiveFormIds("77777", "tok")).thenReturn(Flux.error(new IllegalStateException("no permission")));
        when(meta.getLeadsSince(eq("55555"), any(), eq("tok"))).thenReturn(Flux.just(new FacebookGraphApiClient.FormLead("1001", "9")));

        assertThat(service.findMissed().block(Duration.ofSeconds(5))).isEmpty();

        verify(inbox).add("1001", "77777", "9", "55555", "CHECK");
        verify(inbox).saveMoment(eq(MetaLeadInboxService.LAST_CHECK), any());
    }

    @Test
    void aFailedCheckIsReportedAndNotCountedAsGood() {
        when(inbox.knownPages()).thenReturn(Flux.just("77777"));
        when(inbox.recentForms("77777")).thenReturn(Flux.just("55555"));
        when(meta.getActiveFormIds("77777", "tok")).thenReturn(Flux.empty());
        when(meta.getLeadsSince(any(), any(), any())).thenReturn(Flux.error(new IllegalStateException("token expired")));

        assertThat(service.findMissed().block(Duration.ofSeconds(5))).isEqualTo("token expired");
        verify(inbox, never()).saveMoment(anyString(), any());
    }

    @Test
    void looksBackToTheLastGoodCheckButNeverBeforeTheStart() {
        Instant now = Instant.parse("2027-01-20T00:00:00Z");
        Instant start = Instant.parse("2026-12-17T00:00:00Z");
        Instant tenDaysAgo = now.minus(Duration.ofDays(10));
        assertThat(MetaLeadIntakeService.since(now, start, now)).isEqualTo(now.minus(Duration.ofDays(3)));
        assertThat(MetaLeadIntakeService.since(now, start, tenDaysAgo)).isEqualTo(tenDaysAgo.minus(Duration.ofHours(1)));
        assertThat(MetaLeadIntakeService.since(now, now.minusSeconds(60), tenDaysAgo)).isEqualTo(now.minusSeconds(60));
    }

    @Test
    void readsEveryPageOfAMetaListAndEscapesTheFilter() throws Exception {
        List<String> asked = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String query = ex.getRequestURI().getQuery();
            asked.add(ex.getRequestURI().getPath() + "?" + query);
            String body = query.contains("after=C1")
                ? "{\"data\":[{\"id\":\"2\"}],\"paging\":{\"cursors\":{\"after\":\"C2\"}}}"
                : "{\"data\":[{\"id\":\"1\",\"ad_id\":\"9\"}],\"paging\":{\"cursors\":{\"after\":\"C1\"},\"next\":\"x\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        try {
            props.setGraphApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            List<FacebookGraphApiClient.FormLead> found = new FacebookGraphApiClient(props, WebClient.builder())
                .getLeadsSince("55555", Instant.ofEpochSecond(1000), "to|k+n")
                .collectList()
                .block(Duration.ofSeconds(10));
            assertThat(found).extracting(FacebookGraphApiClient.FormLead::id).containsExactly("1", "2");
            assertThat(asked).hasSize(2);
            assertThat(asked.get(0))
                .startsWith("/v21.0/55555/leads?")
                .contains("access_token=to|k+n")
                .contains("filtering=[{\"field\":\"time_created\",\"operator\":\"GREATER_THAN\",\"value\":1000}]");
        } finally {
            server.stop(0);
        }
    }
}
