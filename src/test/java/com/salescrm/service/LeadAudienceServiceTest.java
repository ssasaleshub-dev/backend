package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.salescrm.domain.Authority;
import com.salescrm.domain.Lead;
import com.salescrm.domain.LeadPreference;
import com.salescrm.domain.User;
import com.salescrm.repository.LeadPreferenceRepository;
import com.salescrm.repository.LeadRepository;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class LeadAudienceServiceTest {

    private static User user(String login, boolean active, String... roles) {
        User u = new User();
        u.setLogin(login);
        u.setActivated(active);
        Set<Authority> authorities = new HashSet<>();
        for (String role : roles) {
            Authority a = new Authority();
            a.setName(role);
            authorities.add(a);
        }
        u.setAuthorities(authorities);
        return u;
    }

    @Test
    void eachPersonIsToldOnlyAboutLeadsTheyCanOpen() {
        UserRepository users = mock(UserRepository.class);
        LeadRepository leads = mock(LeadRepository.class);
        LeadPreferenceRepository prefs = mock(LeadPreferenceRepository.class);
        AppSettingService settings = mock(AppSettingService.class);
        when(settings.staffLeadCutoff()).thenReturn(Mono.empty());
        when(users.findAllWithAuthorities(any(Pageable.class))).thenReturn(
            Flux.just(
                user("boss", true, AuthoritiesConstants.ADMIN),
                user("ravi", true, AuthoritiesConstants.WORK_VISA),
                user("meena", true, AuthoritiesConstants.WORK_VISA, AuthoritiesConstants.MPT),
                user("asha", true, AuthoritiesConstants.LLB),
                // Support staff are told only when a lead is given to them, not about new leads
                user("sam", true, AuthoritiesConstants.SUPPORT_STAFF),
                user("left", false, AuthoritiesConstants.WORK_VISA)
            )
        );
        Lead lead = new Lead();
        lead.setCreatedAt(Instant.now());
        when(leads.findById(any(Long.class))).thenReturn(Mono.just(lead));
        LeadPreference work = new LeadPreference();
        work.setVisaType("WORK_VISA");
        LeadPreference mpt = new LeadPreference();
        mpt.setVisaType("MPT_ADMISSION");
        when(prefs.findOneByLeadId(1L)).thenReturn(Mono.just(work));
        when(prefs.findOneByLeadId(2L)).thenReturn(Mono.just(mpt));
        when(prefs.findOneByLeadId(3L)).thenReturn(Mono.empty());

        Map<String, LeadAudienceService.Recipient> told = new LeadAudienceService(users, leads, prefs, settings, null)
            .recipientsFor(List.of(1L, 2L, 3L))
            .collectList()
            .block()
            .stream()
            .collect(Collectors.toMap(LeadAudienceService.Recipient::login, r -> r));

        assertThat(told.keySet()).containsExactlyInAnyOrder("boss", "ravi", "meena");
        assertThat(told.get("boss").canSee(3L)).isTrue();
        assertThat(told.get("ravi").leadIds()).containsExactly(1L);
        assertThat(told.get("meena").leadIds()).containsExactlyInAnyOrder(1L, 2L);
    }
}
