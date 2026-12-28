package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.domain.Authority;
import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.LeadAutoAssignService;
import com.salescrm.service.MailService;
import com.salescrm.service.MarketingTeamService;
import com.salescrm.service.SupportStaffService;
import com.salescrm.service.UserService;
import com.salescrm.service.dto.AdminUserDTO;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

class UserResourceMarketingTest {

    private final UserService users = mock(UserService.class);
    private final UserRepository repository = mock(UserRepository.class);
    private final SupportStaffService support = mock(SupportStaffService.class);
    private final LeadAutoAssignService leads = mock(LeadAutoAssignService.class);
    private final MarketingTeamService team = mock(MarketingTeamService.class);
    private final UserResource resource = new UserResource(users, repository, mock(MailService.class));

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(resource, "supportStaffService", support);
        ReflectionTestUtils.setField(resource, "leadAutoAssignService", leads);
        ReflectionTestUtils.setField(resource, "marketingTeamService", team);
        when(repository.findOneByLogin(anyString())).thenReturn(Mono.empty());
        when(repository.findOneByEmailIgnoreCase(anyString())).thenReturn(Mono.empty());
        when(users.createUser(any())).thenAnswer(i -> Mono.just(user(((AdminUserDTO) i.getArgument(0)).getLogin())));
        when(users.updateUser(any())).thenAnswer(i -> Mono.just(i.<AdminUserDTO>getArgument(0)));
        when(leads.handOver(anyString(), anyBoolean())).thenReturn(Mono.just(0L));
        when(support.hasSupport(anyString())).thenReturn(Mono.just(false));
        when(support.rename(anyString(), anyString())).thenReturn(Mono.empty());
        when(support.forgetSupport(anyString())).thenReturn(Mono.empty());
    }

    private static User user(String login, String... roles) {
        User u = new User();
        u.setId(5L);
        u.setLogin(login);
        u.setAuthorities(
            Arrays.stream(roles)
                .map(role -> {
                    Authority a = new Authority();
                    a.setName(role);
                    return a;
                })
                .collect(Collectors.toSet())
        );
        return u;
    }

    private static AdminUserDTO dto(String... roles) {
        AdminUserDTO dto = new AdminUserDTO();
        dto.setLogin("maya");
        dto.setEmail("maya@example.test");
        dto.setAuthorities(new HashSet<>(Set.of(roles)));
        return dto;
    }

    private static <T> T asSuper(Mono<T> mono) {
        return mono
            .contextWrite(
                ReactiveSecurityContextHolder.withAuthentication(
                    new UsernamePasswordAuthenticationToken(
                        "boss",
                        "n/a",
                        AuthorityUtils.createAuthorityList(AuthoritiesConstants.ADMIN, AuthoritiesConstants.SUPER_ADMIN)
                    )
                )
            )
            .block();
    }

    private AdminUserDTO change(User current, String... roles) {
        when(repository.findById(5L)).thenReturn(Mono.just(current));
        when(users.getUserWithAuthoritiesByLogin(current.getLogin())).thenReturn(Mono.just(current));
        AdminUserDTO dto = dto(roles);
        dto.setId(5L);
        return dto;
    }

    @Test
    void aNewMarketingUserHoldsOnlyThatRole() {
        AdminUserDTO maya = dto(AuthoritiesConstants.MARKETING, AuthoritiesConstants.WORK_VISA);
        asSuper(resource.createUser(maya));
        assertThat(maya.getAuthorities()).containsExactly(AuthoritiesConstants.MARKETING);
        verify(team).forget();
    }

    @Test
    void aStaffMemberWhoMovesToMarketingHandsOverTheirLeads() {
        AdminUserDTO dto = change(user("maya", AuthoritiesConstants.WORK_VISA), AuthoritiesConstants.MARKETING);

        when(support.hasSupport("maya")).thenReturn(Mono.just(true));
        assertThatThrownBy(() -> asSuper(resource.updateUser("maya", dto))).isInstanceOf(ResponseStatusException.class);
        verify(users, never()).updateUser(any());

        when(support.hasSupport("maya")).thenReturn(Mono.just(false));
        asSuper(resource.updateUser("maya", dto));
        verify(leads).handOver("maya", true);
        verify(team, atLeastOnce()).forget();
    }

    @Test
    void savingAMarketingUserAgainMovesNoLeads() {
        AdminUserDTO dto = change(user("maya", AuthoritiesConstants.MARKETING), AuthoritiesConstants.MARKETING);
        asSuper(resource.updateUser("maya", dto));
        verify(users).updateUser(dto);
        verify(leads, never()).handOver(anyString(), anyBoolean());
    }

    @Test
    void theSuperAdminCannotBeMovedToMarketing() {
        AdminUserDTO dto = change(
            user("maya", AuthoritiesConstants.ADMIN, AuthoritiesConstants.SUPER_ADMIN),
            AuthoritiesConstants.MARKETING
        );
        assertThatThrownBy(() -> asSuper(resource.updateUser("maya", dto))).isInstanceOf(ResponseStatusException.class);
        verify(users, never()).updateUser(any());
    }
}
