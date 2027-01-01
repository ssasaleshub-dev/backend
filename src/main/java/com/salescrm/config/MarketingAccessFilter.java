package com.salescrm.config;

import static org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.pathMatchers;

import com.salescrm.security.SecurityUtils;
import com.salescrm.service.MarketingTeamService;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * The marketing team reaches only the addresses listed here, which are those of their pages: Leads with the page of one lead
 * (where they change its details), Board, Campaigns and Weekly Report (to look at), Calendar, Team Chat and My Profile. When they get another page, the
 * addresses it needs are added. Nobody else is affected.
 */
class MarketingAccessFilter implements WebFilter {

    private static final ServerWebExchangeMatcher OWN = pathMatchers(
        "/api/authenticate",
        "/api/account",
        "/api/account/**",
        "/api/user-settings",
        "/api/user-settings/**",
        "/api/user-activity",
        "/api/user-activity/**",
        "/api/notifications/fcm-token",
        "/api/notifications/fcm-token/**",
        "/api/notifications/test-push",
        // Calendar: only their own reminders
        "/api/events",
        "/api/events/**",
        // Team Chat, and photos and files
        "/api/messages",
        "/api/messages/**",
        "/api/files/upload",
        // My Profile: own attendance and reminder tone
        "/api/attendance/today",
        "/api/attendance/my-history",
        "/api/attendance/check-in",
        "/api/attendance/check-out",
        "/api/attendance/verification",
        "/api/attendance/verification/**",
        "/api/attendance/biometric/enroll",
        "/api/attendance/biometric/user/*",
        "/api/reminder-tones/preference"
    );

    private static final ServerWebExchangeMatcher READ = pathMatchers(
        HttpMethod.GET,
        "/api/leads/detailed",
        "/api/leads/follow-ups",
        "/api/leads/next-activities",
        "/api/leads/*/overview",
        "/api/leads/*/call-logs",
        "/api/leads/*/call-texts",
        "/api/call-waves",
        "/api/leads/*/documents",
        "/api/leads/*/emails",
        "/api/lead-people",
        "/api/support-staff",
        "/api/users",
        "/api/reminder-tones",
        // Their own Google account, for the buttons below
        "/api/integrations/google/status",
        "/api/integrations/google/auth-url"
    );

    /**
     * What the Edit buttons on the page of one lead save, and its line in the history; and its Send Email and Google Meet buttons.
     * Not who is responsible for the lead.
     */
    private static final ServerWebExchangeMatcher CHANGE = new OrServerWebExchangeMatcher(
        pathMatchers(
            HttpMethod.PATCH,
            "/api/leads/*/status",
            "/api/leads/*/quality",
            "/api/leads/*/source",
            "/api/leads/*/personal",
            "/api/lead-preferences/*",
            "/api/customers/*"
        ),
        pathMatchers(HttpMethod.PUT, "/api/leads/*/follow-ups"),
        pathMatchers(HttpMethod.POST, "/api/lead-preferences", "/api/leads/*/activities", "/api/leads/*/call-texts/*"),
        pathMatchers(HttpMethod.POST, "/api/leads/*/emails", "/api/integrations/google/send", "/api/integrations/google/meet"),
        // The Create button on the Leads page; the server picks the responsible person
        pathMatchers(HttpMethod.POST, "/api/leads", "/api/customers")
    );

    private static final ServerWebExchangeMatcher OPEN = new OrServerWebExchangeMatcher(OWN, READ, CHANGE);

    private final MarketingTeamService marketingTeam;

    MarketingAccessFilter(MarketingTeamService marketingTeam) {
        this.marketingTeam = marketingTeam;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return SecurityUtils.getCurrentUserLogin()
            .flatMap(marketingTeam::isMarketing)
            .defaultIfEmpty(false)
            .flatMap(marketing -> marketing ? OPEN.matches(exchange).map(match -> !match.isMatch()) : Mono.just(false))
            .flatMap(refused ->
                refused ? Mono.<Void>error(new AccessDeniedException("The marketing team has no access to this")) : chain.filter(exchange)
            );
    }
}
