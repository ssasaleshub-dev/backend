package com.salescrm.web.rest;

import com.salescrm.service.UserActivityService;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** The website and the Android app call this while the signed-in person uses them. */
@RestController
@RequestMapping("/api/user-activity")
public class UserActivityResource {

    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z._-]{1,20}");

    private final UserActivityService userActivityService;

    public UserActivityResource(UserActivityService userActivityService) {
        this.userActivityService = userActivityService;
    }

    public record Used(String appVersion) {}

    /** Body: {"appVersion": "1.0.81"} from the Android app, {} from the website. */
    @PostMapping("")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> used(@RequestBody Used used, @AuthenticationPrincipal Jwt token) {
        String version = used.appVersion();
        return version != null && VERSION.matcher(version).matches()
            ? userActivityService.usedApp(token.getSubject(), version, token.getExpiresAt())
            : userActivityService.usedWebsite(token.getSubject());
    }

    @PostMapping("/app-sign-out")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> signedOutOfApp(@AuthenticationPrincipal Jwt token) {
        return userActivityService.signedOutOfApp(token.getSubject());
    }
}
