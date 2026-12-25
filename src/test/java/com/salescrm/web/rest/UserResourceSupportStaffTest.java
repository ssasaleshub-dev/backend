package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.salescrm.service.SupportStaffService;
import com.salescrm.service.UserService;
import com.salescrm.service.dto.AdminUserDTO;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

class UserResourceSupportStaffTest {

    private final UserService users = mock(UserService.class);
    private final UserRepository repository = mock(UserRepository.class);
    private final SupportStaffService support = mock(SupportStaffService.class);
    private final LeadAutoAssignService leads = mock(LeadAutoAssignService.class);
    private final UserResource resource = new UserResource(users, repository, mock(MailService.class));

    private static <T> T as(Mono<T> mono, String... roles) {
        return mono
            .contextWrite(
                ReactiveSecurityContextHolder.withAuthentication(
                    new UsernamePasswordAuthenticationToken("boss", "n/a", AuthorityUtils.createAuthorityList(roles))
                )
            )
            .block();
    }

    private static <T> T asSuper(Mono<T> mono) {
        return as(mono, AuthoritiesConstants.ADMIN, AuthoritiesConstants.SUPER_ADMIN);
    }

    private static User user(String login, String... roles) {
        User u = new User();
        u.setId(5L);
        u.setLogin(login);
        Set<Authority> authorities = new HashSet<>();
        for (String role : roles) {
            Authority a = new Authority();
            a.setName(role);
            authorities.add(a);
        }
        u.setAuthorities(authorities);
        return u;
    }

    private static AdminUserDTO dto(String login, String staff, String... roles) {
        AdminUserDTO dto = new AdminUserDTO();
        dto.setLogin(login);
        dto.setEmail(login + "@example.test");
        dto.setStaffLogin(staff);
        dto.setAuthorities(new HashSet<>(Set.of(roles)));
        return dto;
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(resource, "supportStaffService", support);
        ReflectionTestUtils.setField(resource, "leadAutoAssignService", leads);
        when(repository.findOneByLogin(anyString())).thenReturn(Mono.empty());
        when(repository.findOneByEmailIgnoreCase(anyString())).thenReturn(Mono.empty());
        when(users.createUser(any())).thenAnswer(i -> Mono.just(user(((AdminUserDTO) i.getArgument(0)).getLogin())));
        when(users.updateUser(any())).thenAnswer(i -> Mono.just(i.<AdminUserDTO>getArgument(0)));
        when(users.deleteUser(anyString())).thenReturn(Mono.empty());
        when(leads.handOver(anyString(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(Mono.just(0L));
        when(support.canHaveSupport("ranjani")).thenReturn(Mono.just(true));
        when(support.canHaveSupport("boss")).thenReturn(Mono.just(false));
        when(support.hasSupport(anyString())).thenReturn(Mono.just(false));
        when(support.rename(anyString(), anyString())).thenReturn(Mono.empty());
        when(support.saveStaffOf(anyString(), anyString())).thenReturn(Mono.empty());
        when(support.forgetSupport(anyString())).thenReturn(Mono.empty());
        when(support.forgetUser(anyString())).thenReturn(Mono.empty());
    }

    private void existing(User current) {
        when(repository.findById(5L)).thenReturn(Mono.just(current));
        when(users.getUserWithAuthoritiesByLogin(current.getLogin())).thenReturn(Mono.just(current));
    }

    @Test
    void onlyASuperAdminCreatesSupportStaffAndTheyHoldOnlyThatRole() {
        AdminUserDTO sam = dto("sam", "ranjani", AuthoritiesConstants.SUPPORT_STAFF, AuthoritiesConstants.WORK_VISA);

        assertThatThrownBy(() -> as(resource.createUser(sam), AuthoritiesConstants.ADMIN)).isInstanceOf(ResponseStatusException.class);
        verify(users, never()).createUser(any());

        asSuper(resource.createUser(sam));
        assertThat(sam.getAuthorities()).containsExactly(AuthoritiesConstants.SUPPORT_STAFF);
        verify(support).saveStaffOf("sam", "ranjani");
    }

    @Test
    void supportStaffNeedAStaffMemberToWorkUnder() {
        for (String staff : new String[] { null, " ", "sam", "boss" }) {
            assertThatThrownBy(() -> asSuper(resource.createUser(dto("sam", staff, AuthoritiesConstants.SUPPORT_STAFF)))).isInstanceOf(
                ResponseStatusException.class
            );
        }
        verify(users, never()).createUser(any());
    }

    @Test
    void anAdminStillCreatesAndChangesNormalStaff() {
        as(resource.createUser(dto("ravi", null, AuthoritiesConstants.WORK_VISA)), AuthoritiesConstants.ADMIN);
        verify(users).createUser(any());

        existing(user("ravi", AuthoritiesConstants.WORK_VISA));
        AdminUserDTO change = dto("ravi", null, AuthoritiesConstants.LLB);
        change.setId(5L);
        as(resource.updateUser("ravi", change), AuthoritiesConstants.ADMIN);
        verify(users).updateUser(change);
        verify(support, never()).saveStaffOf(any(), any());
        verify(support, never()).forgetSupport(any());
        verify(leads, never()).handOver(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void onlyASuperAdminChangesOrDeletesSupportStaff() {
        existing(user("sam", AuthoritiesConstants.SUPPORT_STAFF));
        AdminUserDTO change = dto("sam", null, AuthoritiesConstants.WORK_VISA);
        change.setId(5L);

        assertThatThrownBy(() -> as(resource.updateUser("sam", change), AuthoritiesConstants.ADMIN)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> as(resource.deleteUser("sam"), AuthoritiesConstants.ADMIN)).isInstanceOf(ResponseStatusException.class);
        verify(users, never()).updateUser(any());
        verify(users, never()).deleteUser(any());

        asSuper(resource.updateUser("sam", change));
        verify(support).forgetSupport("sam");
        asSuper(resource.deleteUser("sam"));
        verify(users).deleteUser("sam");
        verify(support).forgetUser("sam");
    }

    @Test
    void aStaffMemberWhoBecomesSupportStaffHandsOverTheirLeads() {
        existing(user("ravi", AuthoritiesConstants.WORK_VISA));
        AdminUserDTO change = dto("ravi", "ranjani", AuthoritiesConstants.SUPPORT_STAFF);
        change.setId(5L);

        when(support.hasSupport("ravi")).thenReturn(Mono.just(true));
        assertThatThrownBy(() -> asSuper(resource.updateUser("ravi", change))).isInstanceOf(ResponseStatusException.class);
        verify(users, never()).updateUser(any());

        when(support.hasSupport("ravi")).thenReturn(Mono.just(false));
        asSuper(resource.updateUser("ravi", change));
        verify(support).saveStaffOf("ravi", "ranjani");
        verify(leads).handOver("ravi", true);
    }
}
