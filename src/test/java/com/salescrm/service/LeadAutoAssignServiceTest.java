package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.salescrm.domain.Authority;
import com.salescrm.domain.LeadPreference;
import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class LeadAutoAssignServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private Map<String, String> programPeople = Map.of();

    private static User user(String login, boolean active, String... roles) {
        User u = new User();
        u.setLogin(login);
        u.setActivated(active);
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

    private String assign(String visaType, String already) {
        LeadPreference pref = new LeadPreference();
        pref.setVisaType(visaType);
        pref.setAssignedTo(already);
        LeadAutoAssignService service = new LeadAutoAssignService(users, null) {
            @Override
            Mono<Map<String, String>> programPeople() {
                return Mono.just(programPeople);
            }
        };
        return service.fill(pref).block().getAssignedTo();
    }

    @Test
    void newLeadGoesToTheActiveStaffMemberWithTheRole() {
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(
            Flux.just(
                user("boss", true, AuthoritiesConstants.ADMIN, AuthoritiesConstants.WORK_VISA, AuthoritiesConstants.STUDY_VISA),
                user("left", false, AuthoritiesConstants.WORK_VISA),
                user("ravi", true, AuthoritiesConstants.WORK_VISA),
                user("asha", true, AuthoritiesConstants.LLB, AuthoritiesConstants.MBA)
            )
        );
        assertThat(assign("WORK_VISA", null)).isEqualTo("ravi");
        assertThat(assign("LLB_ADMISSION", " ")).isEqualTo("asha");
        assertThat(assign("WORK_VISA", "asha")).isEqualTo("asha");
        // Nobody has the role, or no program: the one with the most programs
        assertThat(assign("STUDY_VISA", null)).isEqualTo("asha");
        assertThat(assign(null, null)).isEqualTo("asha");
    }

    @Test
    void theMarketingTeamIsNeverGivenLeads() {
        programPeople = Map.of(AuthoritiesConstants.WORK_VISA, "maya");
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(
            Flux.just(user("maya", true, AuthoritiesConstants.MARKETING), user("ravi", true, AuthoritiesConstants.WORK_VISA))
        );
        assertThat(assign("WORK_VISA", null)).isEqualTo("ravi");
        assertThat(assign("LLB_ADMISSION", null)).isNull();
    }

    @Test
    void someoneWithOneProgramIsNotGivenOtherLeads() {
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(Flux.just(user("ravi", true, AuthoritiesConstants.WORK_VISA)));
        assertThat(assign("LLB_ADMISSION", null)).isNull();
        assertThat(assign(null, null)).isNull();
    }

    @Test
    void theNamedPersonGetsAllLeadsOfTheProgramEvenWhenOthersHaveTheRole() {
        programPeople = Map.of(AuthoritiesConstants.WORK_VISA, "ravi", AuthoritiesConstants.LLB, "left", "OTHER", "asha");
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(
            Flux.just(
                user("other", true, AuthoritiesConstants.WORK_VISA, AuthoritiesConstants.LLB, AuthoritiesConstants.MBA, AuthoritiesConstants.MPT),
                user("ravi", true, AuthoritiesConstants.WORK_VISA),
                user("asha", true, AuthoritiesConstants.STUDY_VISA),
                user("left", false, AuthoritiesConstants.LLB)
            )
        );
        assertThat(assign("WORK_VISA", null)).isEqualTo("ravi");
        assertThat(assign(null, null)).isEqualTo("asha");
        // The named person is no longer active: by role
        assertThat(assign("LLB_ADMISSION", null)).isEqualTo("other");
    }

    @Test
    void leadIsStillSavedWhenTheUserListCannotBeRead() {
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(Flux.error(new IllegalStateException("down")));
        assertThat(assign("WORK_VISA", null)).isNull();
    }
}
