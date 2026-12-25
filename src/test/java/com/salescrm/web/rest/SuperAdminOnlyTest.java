package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.MailService;
import com.salescrm.service.StaffBiometricService;
import com.salescrm.service.UserService;
import com.salescrm.service.dto.AdminUserDTO;
import com.salescrm.service.dto.StaffBiometricDTO;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Users and fingerprint approvals are changed by the super admin only; ordinary admins are refused by the server too. */
class SuperAdminOnlyTest {

    @Configuration
    @EnableReactiveMethodSecurity
    static class MethodSecurity {}

    private final UserService userService = mock(UserService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final StaffBiometricService biometricService = mock(StaffBiometricService.class);
    private AnnotationConfigApplicationContext context;
    private UserResource users;
    private StaffBiometricResource biometrics;

    @BeforeEach
    void start() {
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("jhipster.clientApp.name", "crm")));
        context.register(MethodSecurity.class);
        context.registerBean(UserResource.class, () -> new UserResource(userService, userRepository, mock(MailService.class)));
        context.registerBean(StaffBiometricResource.class, () -> new StaffBiometricResource(biometricService));
        context.refresh();
        users = context.getBean(UserResource.class);
        biometrics = context.getBean(StaffBiometricResource.class);
    }

    @AfterEach
    void stop() {
        context.close();
    }

    private static <T> T as(Supplier<Mono<T>> call, String... roles) {
        return Mono.defer(call)
            .contextWrite(ReactiveSecurityContextHolder.withAuthentication(new TestingAuthenticationToken("someone", "x", roles)))
            .block();
    }

    @Test
    void ordinaryAdminIsRefused() {
        List<Supplier<Mono<?>>> calls = List.of(
            () -> users.createUser(new AdminUserDTO()),
            () -> users.updateUser("mina", new AdminUserDTO()),
            () -> users.deleteUser("mina"),
            () -> biometrics.getPendingApprovals(),
            () -> biometrics.getAllCredentials(),
            () -> biometrics.lockCredential(1L),
            () -> biometrics.revokeCredential(1L)
        );
        for (Supplier<Mono<?>> call : calls) {
            assertThatThrownBy(() -> as(() -> call.get().cast(Object.class), AuthoritiesConstants.ADMIN)).isInstanceOf(
                AccessDeniedException.class
            );
        }
        verifyNoInteractions(userService, userRepository, biometricService);
    }

    @Test
    void superAdminIsAllowed() {
        String[] roles = { AuthoritiesConstants.ADMIN, AuthoritiesConstants.SUPER_ADMIN };
        when(biometricService.lockAndApprove(any(), any())).thenReturn(Mono.just(new StaffBiometricDTO()));
        when(biometricService.getPendingApprovals()).thenReturn(Flux.empty());
        when(userService.getUserWithAuthoritiesByLogin("mina")).thenReturn(Mono.empty());
        when(userService.deleteUser("mina")).thenReturn(Mono.empty());

        assertThat(as(() -> biometrics.lockCredential(1L), roles).getStatusCode().value()).isEqualTo(200);
        assertThat(as(() -> biometrics.getPendingApprovals(), roles).getStatusCode().value()).isEqualTo(200);
        assertThat(as(() -> users.deleteUser("mina"), roles).getStatusCode().value()).isEqualTo(204);
    }

    /** Other pages show the names of the staff to every admin. */
    @Test
    void ordinaryAdminStillReadsUsers() {
        when(userService.getUserWithAuthoritiesByLogin("mina")).thenReturn(Mono.empty());

        assertThatThrownBy(() -> as(() -> users.getUser("mina"), AuthoritiesConstants.ADMIN))
            .isNotInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("404");
    }
}
