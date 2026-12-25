package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.SupportStaffService.LeadRow;
import com.salescrm.service.SupportStaffService.SupportPerson;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LeadSupportServiceTest {

    private static final LeadRow WORK_LEAD = new LeadRow(1L, "A", "WORK_VISA", "Ranjani", null, null);
    private static final SupportPerson HERS = new SupportPerson("sam", "Sam", null, null, "ranjani");
    private static final SupportPerson OTHERS = new SupportPerson("tom", "Tom", null, null, "parvathi");

    private static LeadAccessScope as(String login, String role) {
        return new LeadAccessScope(login, Set.of(role));
    }

    @Test
    void onlyTheResponsiblePersonAndAdminsGiveALeadAndOnlyToThatPersonsSupportStaff() {
        LeadAccessScope ranjani = as("ranjani", AuthoritiesConstants.WORK_VISA);
        LeadAccessScope colleague = as("ravi", AuthoritiesConstants.WORK_VISA);
        LeadAccessScope admin = as("boss", AuthoritiesConstants.ADMIN);

        assertThat(LeadSupportService.allowed(ranjani, WORK_LEAD, HERS)).isTrue();
        assertThat(LeadSupportService.allowed(ranjani, WORK_LEAD, null)).isTrue();
        assertThat(LeadSupportService.allowed(ranjani, WORK_LEAD, OTHERS)).isFalse();
        assertThat(LeadSupportService.allowed(colleague, WORK_LEAD, HERS)).isFalse();
        assertThat(LeadSupportService.allowed(colleague, WORK_LEAD, null)).isFalse();
        assertThat(LeadSupportService.allowed(admin, WORK_LEAD, HERS)).isTrue();
        assertThat(LeadSupportService.allowed(admin, WORK_LEAD, OTHERS)).isFalse();
    }

    @Test
    void aLeadReminderGoesToEveryoneOnThatLead() {
        assertThat(SupportStaffService.peopleOf("Ranjani", false, "ranjani", null, null)).containsExactly("Ranjani");
        assertThat(SupportStaffService.peopleOf("ravi", false, "ranjani", null, "boss")).containsExactly("ravi");
        assertThat(SupportStaffService.peopleOf("ranjani", false, "ranjani", "sam", null)).containsExactlyInAnyOrder("ranjani", "sam");
        assertThat(SupportStaffService.peopleOf("sam", true, "ranjani", "sam", null)).containsExactlyInAnyOrder("ranjani", "sam");
        assertThat(SupportStaffService.peopleOf("ranjani", false, "ranjani", "sam", "boss")).containsExactlyInAnyOrder("ranjani", "sam", "boss");
        // The lead was taken back or given to another support person
        assertThat(SupportStaffService.peopleOf("sam", true, "ranjani", null, null)).containsExactly("ranjani");
        assertThat(SupportStaffService.peopleOf("sam", true, "ranjani", "tom", null)).containsExactlyInAnyOrder("ranjani", "tom");
    }
}
