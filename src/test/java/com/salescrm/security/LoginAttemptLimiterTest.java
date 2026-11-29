package com.salescrm.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginAttemptLimiterTest {

    /** A clock we can move forward. */
    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-11-29T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void blocksAfterTooManyFailuresAndRecoversAfterWindow() {
        MutableClock clock = new MutableClock();
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(clock);

        for (int i = 0; i < LoginAttemptLimiter.MAX_FAILURES - 1; i++) limiter.recordFailure("Ranjani");
        assertThat(limiter.isBlocked("ranjani")).isFalse();

        limiter.recordFailure("ranjani");
        assertThat(limiter.isBlocked("RANJANI")).isTrue();
        assertThat(limiter.retryAfterSeconds("ranjani")).isPositive();

        clock.advance(LoginAttemptLimiter.WINDOW.plusSeconds(1));
        assertThat(limiter.isBlocked("ranjani")).isFalse();
    }

    @Test
    void successfulLoginClearsFailuresAndOtherAccountsAreUnaffected() {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(new MutableClock());
        for (int i = 0; i < LoginAttemptLimiter.MAX_FAILURES; i++) limiter.recordFailure("ranjani");

        assertThat(limiter.isBlocked("ravi")).isFalse();

        limiter.recordSuccess("ranjani");
        assertThat(limiter.isBlocked("ranjani")).isFalse();
    }
}
