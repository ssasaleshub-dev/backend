package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class VerificationCodeResendTest {

    @Test
    void asking_again_straight_away_sends_no_second_code() {
        UserRepository users = mock(UserRepository.class);
        User user = new User();
        user.setActivated(true);
        user.setResetKey("123456");
        user.setResetDate(Instant.now().minusSeconds(5));
        when(users.findOneByEmailIgnoreCase("a@b.c")).thenReturn(Mono.just(user));
        when(users.findOneByLogin("a@b.c")).thenReturn(Mono.empty());

        User result = new UserService(users, null, null).requestPasswordReset("a@b.c").block();

        assertThat(result).isNull();
        assertThat(user.getResetKey()).isEqualTo("123456");
        verify(users, never()).save(any());
    }
}
