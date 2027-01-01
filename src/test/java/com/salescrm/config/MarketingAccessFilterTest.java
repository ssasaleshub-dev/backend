package com.salescrm.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.salescrm.service.MarketingTeamService;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

class MarketingAccessFilterTest {

    private final MarketingTeamService team = mock(MarketingTeamService.class);
    private final MarketingAccessFilter filter = new MarketingAccessFilter(team);

    @BeforeEach
    void setUp() {
        when(team.isMarketing(anyString())).thenAnswer(i -> Mono.just("maya".equals(i.getArgument(0))));
    }

    /** How many times the request went on to the server: 1, or 0 when it was refused. */
    private int passes(String login, String path) {
        return passes(login, HttpMethod.GET, path);
    }

    private int passes(String login, HttpMethod method, String path) {
        AtomicInteger passed = new AtomicInteger();
        WebFilterChain chain = exchange -> Mono.fromRunnable(passed::incrementAndGet);
        Mono<Void> run = filter.filter(MockServerWebExchange.from(MockServerHttpRequest.method(method, path)), chain);
        if (login != null) {
            run = run.contextWrite(
                ReactiveSecurityContextHolder.withAuthentication(new TestingAuthenticationToken(login, "x", "ROLE_USER"))
            );
        }
        try {
            run.block();
            assertThat(passed).hasPositiveValue();
        } catch (AccessDeniedException refused) {
            assertThat(passed).hasValue(0);
        }
        return passed.get();
    }

    @Test
    void theMarketingTeamReachesOnlyItsPages() {
        for (String path : new String[] {
            "/api/leads/detailed/5",
            "/api/leads/detailed/5/duplicates",
            "/api/leads/5/follow-ups",
            "/api/leads/5/activities",
            "/api/call-logs",
            "/api/call-logs/5/recording-link",
            "/api/leads/analytics",
            "/api/leads",
            "/api/customers/5",
            "/api/campaigns",
            "/api/admin/users",
            "/api/attendance/admin/all",
            "/api/attendance/biometric/pending",
            "/api/notifications",
            "/api/accounts",
            "/api/integrations/google/sheets",
            "/services/anything",
        }) {
            assertThat(passes("maya", path)).as(path).isZero();
        }
        for (String path : new String[] {
            "/api/account",
            "/api/account/change-password",
            "/api/user-settings/appearance",
            "/api/user-activity",
            "/api/leads/detailed",
            "/api/leads/follow-ups",
            "/api/leads/next-activities",
            "/api/leads/5/overview",
            "/api/leads/5/call-logs",
            "/api/leads/5/call-texts",
            "/api/call-waves",
            "/api/leads/5/documents",
            "/api/leads/5/emails",
            "/api/lead-people",
            "/api/users",
            "/api/events",
            "/api/messages/p2p/3",
            "/api/attendance/today",
            "/api/reminder-tones/preference",
            "/api/integrations/google/status",
            "/api/integrations/google/auth-url",
        }) {
            assertThat(passes("maya", path)).as(path).isEqualTo(1);
        }
    }

    @Test
    void theMarketingTeamChangesTheDetailsOfALeadAndNothingElse() {
        for (String path : new String[] {
            "/api/leads/5/status",
            "/api/leads/5/quality",
            "/api/leads/5/source",
            "/api/leads/5/personal",
            "/api/lead-preferences/7",
            "/api/customers/9",
        }) {
            assertThat(passes("maya", HttpMethod.PATCH, path)).as(path).isEqualTo(1);
            assertThat(passes("maya", HttpMethod.DELETE, path)).as(path).isZero();
        }
        assertThat(passes("maya", HttpMethod.PUT, "/api/leads/5/follow-ups")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/lead-preferences")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/leads/5/activities")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/leads/5/call-texts/3")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/leads/5/emails")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/leads")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/customers")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/integrations/google/send")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.POST, "/api/integrations/google/meet")).isEqualTo(1);

        for (String path : new String[] {
            "/api/leads/5/assign",
            "/api/leads/5",
            "/api/leads/support",
            "/api/leads/detailed",
            "/api/call-logs/3",
        }) {
            assertThat(passes("maya", HttpMethod.PATCH, path)).as(path).isZero();
        }
        for (String path : new String[] {
            "/api/leads/5",
            "/api/customers/5",
            "/api/leads/5/documents/3",
            "/api/leads/5/call-texts/3",
            "/api/call-logs/3/recording",
        }) {
            assertThat(passes("maya", HttpMethod.DELETE, path)).as(path).isZero();
        }
        for (String path : new String[] {
            "/api/leads/import/file",
            "/api/leads/5/documents",
            "/api/integrations/google/disconnect",
            "/api/integrations/google/exchange-code",
            "/api/integrations/google/sheets/x/import",
            "/api/leads/5/recordings",
            "/api/reminder-tones",
        }) {
            assertThat(passes("maya", HttpMethod.POST, path)).as(path).isZero();
        }
        assertThat(passes("maya", HttpMethod.PUT, "/api/leads/5/call-texts/3")).isZero();
        assertThat(passes("maya", HttpMethod.POST, "/api/messages")).isEqualTo(1);
        assertThat(passes("maya", HttpMethod.PATCH, "/api/events/5/toggle-complete")).isEqualTo(1);
    }

    @Test
    void everybodyElseGoesOnExactlyOnce() {
        assertThat(passes("ravi", "/api/leads/detailed")).isEqualTo(1);
        assertThat(passes(null, "/api/webhooks/facebook")).isEqualTo(1);
        assertThat(passes("boss", "/api/admin/users")).isEqualTo(1);
    }
}
