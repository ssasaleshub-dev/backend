package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.domain.CrmEvent;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.LeadTaskService.Assignee;
import com.salescrm.service.LeadTaskService.Person;
import com.salescrm.service.SupportStaffService.LeadRow;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LeadTaskServiceTest {

    private static final Instant CREATED = Instant.parse("2026-12-20T10:00:00Z");

    private static Person person(String login, String... roles) {
        return new Person(login, login.toUpperCase(), null, Set.of(roles));
    }

    private static List<String> logins(LeadRow lead, Instant cutoff) {
        List<Person> people = List.of(
            person("boss", AuthoritiesConstants.ADMIN, AuthoritiesConstants.USER),
            person("maya", AuthoritiesConstants.MARKETING),
            person("ranjani", AuthoritiesConstants.WORK_VISA),
            person("ravi", AuthoritiesConstants.STUDY_VISA),
            person("sam", AuthoritiesConstants.SUPPORT_STAFF, AuthoritiesConstants.WORK_VISA)
        );
        return LeadTaskService.whoCanOpen(lead, people, cutoff).stream().map(Assignee::login).toList();
    }

    @Test
    void aTaskGoesOnlyToStaffWhoCanOpenTheLead() {
        assertThat(logins(new LeadRow(1L, "A", "WORK_VISA", null, CREATED, null), null)).containsExactly("ranjani");
        // The responsible person can open it whatever its program is
        assertThat(logins(new LeadRow(1L, "A", "WORK_VISA", "Ravi", CREATED, null), null)).containsExactly("ranjani", "ravi");
        // Older than what staff may see
        assertThat(logins(new LeadRow(1L, "A", "WORK_VISA", "ranjani", CREATED, null), CREATED.plusSeconds(1))).isEmpty();
    }

    @Test
    void theSupportPersonOfTheLeadComesAfterTheStaff() {
        assertThat(logins(new LeadRow(1L, "A", "WORK_VISA", "ranjani", CREATED, "sam"), null)).containsExactly("ranjani", "sam");
        assertThat(logins(new LeadRow(1L, "A", "WORK_VISA", "ranjani", CREATED, "other"), null)).containsExactly("ranjani");
    }

    @Test
    void onlyATaskOnALeadIsATask() {
        CrmEvent event = new CrmEvent();
        event.setEventType("TASK");
        assertThat(LeadTaskService.isTask(event)).isFalse();
        event.setCandidateId(1L);
        assertThat(LeadTaskService.isTask(event)).isTrue();
        event.setEventType("REMINDER");
        assertThat(LeadTaskService.isTask(event)).isFalse();
    }
}
