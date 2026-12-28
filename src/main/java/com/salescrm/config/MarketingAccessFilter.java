package com.salescrm.config;

import static org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.pathMatchers;

import com.salescrm.security.SecurityUtils;
import com.salescrm.service.MarketingTeamService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * The marketing team reaches only the addresses listed here. For now that is their own account and settings; when they
 * get a page, the addresses that page needs are added. Nobody else is affected.
 */
class MarketingAccessFilter implements WebFilter {

    private static final ServerWebExchangeMatcher OPEN = pathMatchers(
        "/api/authenticate",
        "/api/account",
        "/api/account/**",
        "/api/user-settings",
        "/api/user-settings/**",
        "/api/user-activity",
        "/api/user-activity/**",
        "/api/notifications/fcm-token",
        "/api/notifications/fcm-token/**"
    );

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
