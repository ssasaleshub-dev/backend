package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.salescrm.repository.UserRepository;
import com.salescrm.service.MailService;
import com.salescrm.service.UserActivityService;
import com.salescrm.service.UserActivityService.Activity;
import com.salescrm.service.UserService;
import com.salescrm.service.dto.AdminUserDTO;
import com.salescrm.web.rest.UserActivityResource.Used;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class UserActivityResourceTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    private final UserActivityService activity = mock(UserActivityService.class);

    @Test
    void theAppTellsItsVersionAndTheWebsiteDoesNot() {
        UserActivityResource resource = new UserActivityResource(activity);
        Jwt token = Jwt.withTokenValue("t").header("alg", "HS512").subject("ravi").expiresAt(NOW).build();

        resource.used(new Used("1.0.81"), token);
        verify(activity).usedApp("ravi", "1.0.81", NOW);

        resource.used(new Used(null), token);
        resource.used(new Used("<b>no version</b>"), token);
        verify(activity, times(2)).usedWebsite("ravi");

        resource.signedOutOfApp(token);
        verify(activity).signedOutOfApp("ravi");
    }

    private AdminUserDTO firstUserInList() {
        AdminUserDTO ravi = new AdminUserDTO();
        ravi.setLogin("Ravi");
        UserService users = mock(UserService.class);
        when(users.countManagedUsers()).thenReturn(Mono.just(1L));
        when(users.getAllManagedUsers(any())).thenReturn(Flux.just(ravi));
        UserResource resource = new UserResource(users, mock(UserRepository.class), mock(MailService.class));
        ReflectionTestUtils.setField(resource, "userActivityService", activity);
        List<AdminUserDTO> list = resource
            .getAllUsers(MockServerHttpRequest.get("/api/admin/users").build(), PageRequest.of(0, 20))
            .flatMap(answer -> answer.getBody().collectList())
            .block();
        assertThat(list).hasSize(1);
        return list.get(0);
    }

    @Test
    void theUserListHasTheActivityAndIsStillThereWithoutIt() {
        Activity used = new Activity(NOW, true, "1.0.81");
        when(activity.byLogin()).thenReturn(Mono.just(Map.of("ravi", used)));
        assertThat(firstUserInList().getActivity()).isEqualTo(used);

        when(activity.byLogin()).thenReturn(Mono.error(new IllegalStateException("no table")));
        assertThat(firstUserInList().getActivity()).isNull();
    }

    @Test
    void theActivityIsSentToThePageButNeverTakenFromIt() throws Exception {
        ObjectMapper json = JsonMapper.builder().addModule(new JavaTimeModule()).build();
        AdminUserDTO ravi = new AdminUserDTO();
        assertThat(json.writeValueAsString(ravi)).doesNotContain("activity");

        ravi.setActivity(new Activity(NOW, true, "1.0.81"));
        String sent = json.writeValueAsString(ravi);
        assertThat(sent).contains("\"appSignedIn\":true", "\"appVersion\":\"1.0.81\"");
        assertThat(json.readValue(sent, AdminUserDTO.class).getActivity()).isNull();
    }
}
