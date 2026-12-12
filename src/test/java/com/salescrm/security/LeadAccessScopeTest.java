package com.salescrm.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class LeadAccessScopeTest {

    private static LeadAccessScope scope(String login, String... authorities) {
        return new LeadAccessScope(login, Set.of(authorities));
    }

    @Test
    void adminSeesEverythingAndFilterNarrows() {
        LeadAccessScope admin = scope("admin", AuthoritiesConstants.ADMIN);
        assertThat(admin.canAccess("STUDY_VISA", null)).isTrue();
        assertThat(admin.canAccess(null, null)).isTrue();
        assertThat(admin.isVisible("STUDY_VISA", null, "WORK_VISA")).isFalse();
        assertThat(admin.isVisible("WORK_VISA", null, "WORK_VISA")).isTrue();
    }

    @Test
    void everySignedInStaffMemberSeesEveryLead() {
        LeadAccessScope work = scope("ravi", AuthoritiesConstants.WORK_VISA);
        assertThat(work.canAccess("WORK_VISA", null)).isTrue();
        assertThat(work.canAccess("STUDY_VISA", null)).isTrue();
        assertThat(work.canAccess("STUDY_VISA", "someone-else")).isTrue();

        LeadAccessScope domestic = scope("meena", AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION);
        assertThat(domestic.canAccess("WORK_VISA", null)).isTrue();
        assertThat(domestic.canAccess(null, null)).isTrue();
    }

    @Test
    void theListFilterOnlyNarrowsForStaff() {
        LeadAccessScope work = scope("ravi", AuthoritiesConstants.WORK_VISA);
        assertThat(work.isVisible("STUDY_VISA", null, "STUDY_VISA")).isTrue();
        assertThat(work.isVisible("WORK_VISA", null, "STUDY_VISA")).isFalse();
        assertThat(work.isVisible("STUDY_VISA", null, "ALL")).isTrue();
    }

    @Test
    void llbAndMbaAreSeparateListsButBothInTheAdmissionDesk() {
        LeadAccessScope admin = scope("boss", AuthoritiesConstants.ADMIN);
        assertThat(admin.isVisible("LLB_ADMISSION", null, "LLB_ADMISSION")).isTrue();
        assertThat(admin.isVisible("MBA_ADMISSION", null, "LLB_ADMISSION")).isFalse();
        assertThat(admin.isVisible("MBA_ADMISSION", null, "MBA_ADMISSION")).isTrue();
        assertThat(admin.isVisible("LLB_ADMISSION", null, "MBA_ADMISSION")).isFalse();

        LeadAccessScope admission = scope("asha", AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION);
        assertThat(admission.canAccess("LLB_ADMISSION", null)).isTrue();
        assertThat(admission.canAccess("MBA_ADMISSION", null)).isTrue();
        assertThat(admission.canAccess("WORK_VISA", null)).isTrue();
    }

    @Test
    void plainUsersSeeEverythingButSignedOutUsersSeeNothing() {
        LeadAccessScope plain = scope("guest", AuthoritiesConstants.USER);
        assertThat(plain.canAccess("WORK_VISA", null)).isTrue();

        LeadAccessScope anonymous = scope("", AuthoritiesConstants.ANONYMOUS);
        assertThat(anonymous.canAccess("WORK_VISA", null)).isFalse();
        assertThat(anonymous.canAccess("WORK_VISA", "")).isFalse();
    }
}
