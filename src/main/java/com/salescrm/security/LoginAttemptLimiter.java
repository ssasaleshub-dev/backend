package com.salescrm.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing: after {@link #MAX_FAILURES} wrong passwords for one account within
 * {@link #WINDOW}, further attempts for that account are refused until the oldest failure ages out.
 * Keyed by username (client IPs can be spoofed behind the proxy). In memory, per server instance.
 */
@Component
public class LoginAttemptLimiter {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttemptLimiter() {
        this(Clock.systemUTC());
    }

    LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    private static String key(String username) {
        return username == null ? "" : username.trim().toLowerCase();
    }

    /** True when this account has too many recent failed logins. */
    public boolean isBlocked(String username) {
        Deque<Instant> q = failures.get(key(username));
        if (q == null) return false;
        synchronized (q) {
            prune(q);
            return q.size() >= MAX_FAILURES;
        }
    }

    /** Seconds until another attempt is allowed (0 if not blocked). */
    public long retryAfterSeconds(String username) {
        Deque<Instant> q = failures.get(key(username));
        if (q == null) return 0;
        synchronized (q) {
            prune(q);
            if (q.size() < MAX_FAILURES || q.isEmpty()) return 0;
            return Math.max(1, Duration.between(clock.instant(), q.peekFirst().plus(WINDOW)).getSeconds());
        }
    }

    public void recordFailure(String username) {
        Deque<Instant> q = failures.computeIfAbsent(key(username), k -> new ArrayDeque<>());
        synchronized (q) {
            prune(q);
            q.addLast(clock.instant());
        }
    }

    public void recordSuccess(String username) {
        failures.remove(key(username));
    }

    private void prune(Deque<Instant> q) {
        Instant cutoff = clock.instant().minus(WINDOW);
        while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
            q.pollFirst();
        }
    }
}
