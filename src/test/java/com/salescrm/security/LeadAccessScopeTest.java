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
    void theMarketingTeamOpensEveryLeadButHasNoneOfItsOwn() {
        LeadAccessScope marketing = scope("maya", AuthoritiesConstants.MARKETING);
        assertThat(marketing.canAccess("WORK_VISA", null)).isFalse();
        assertThat(marketing.canAccess("WORK_VISA", "maya")).isFalse();
        assertThat(marketing.isVisible("WORK_VISA", "maya", null)).isFalse();
        assertThat(marketing.canAccess(7L, null, "ravi", null)).isTrue();
        assertThat(marketing.canAccess(null, "WORK_VISA", "maya", null)).isFalse();
        assertThat(marketing.seesAllLeads()).isTrue();
        assertThat(scope("ravi", AuthoritiesConstants.WORK_VISA).seesAllLeads()).isFalse();
        assertThat(scope("sam", AuthoritiesConstants.SUPPORT_STAFF).seesAllLeads()).isFalse();
        assertThat(scope("boss", AuthoritiesConstants.ADMIN, AuthoritiesConstants.MARKETING).canAccess("WORK_VISA", null)).isTrue();
    }

    @Test
    void staffSeeOnlyTheirCategories() {
        LeadAccessScope work = scope("ravi", AuthoritiesConstants.WORK_VISA);
        assertThat(work.canAccess("WORK_VISA", null)).isTrue();
        assertThat(work.canAccess("WORK_VISA", "someone-else")).isTrue();
        assertThat(work.canAccess("STUDY_VISA", null)).isFalse();
        assertThat(work.canAccess("MPT_ADMISSION", null)).isFalse();
        assertThat(work.canAccess(null, null)).isFalse();
        assertThat(work.canAccess("", "")).isFalse();
    }

    @Test
    void oneStaffMemberCanHoldSeveralCategories() {
        LeadAccessScope both = scope("meena", AuthoritiesConstants.MBA, AuthoritiesConstants.MPHARM);
        assertThat(both.canAccess("MBA_ADMISSION", null)).isTrue();
        assertThat(both.canAccess("MPHARM_ADMISSION", null)).isTrue();
        assertThat(both.canAccess("LLB_ADMISSION", null)).isFalse();
        assertThat(both.canAccess("DOMESTIC_COLLEGE_ADMISSION", null)).isFalse();
        assertThat(both.isVisible("MPHARM_ADMISSION", null, "MBA_ADMISSION")).isFalse();
    }

    @Test
    void aLeadAssignedToTheStaffMemberStaysVisible() {
        LeadAccessScope work = scope("ravi", AuthoritiesConstants.WORK_VISA);
        assertThat(work.canAccess("LLB_ADMISSION", "Ravi")).isTrue();
        assertThat(work.canAccess(null, "ravi")).isTrue();
    }

    @Test
    void staffOnlySeeLeadsFromTheCutoffDateButAdminsSeeAll() {
        java.time.Instant cutoff = java.time.Instant.parse("2026-12-10T18:30:00Z");
        LeadAccessScope staff = new LeadAccessScope("ravi", Set.of(AuthoritiesConstants.WORK_VISA), cutoff);
        LeadAccessScope admin = new LeadAccessScope("boss", Set.of(AuthoritiesConstants.ADMIN), cutoff);
        java.time.Instant oldLead = java.time.Instant.parse("2026-12-05T10:00:00Z");
        java.time.Instant newLead = java.time.Instant.parse("2026-12-11T03:00:00Z");

        assertThat(staff.canAccess("WORK_VISA", "ravi", oldLead)).isFalse();
        assertThat(staff.canAccess("WORK_VISA", null, newLead)).isTrue();
        assertThat(staff.canAccess("WORK_VISA", null, cutoff)).isTrue();
        assertThat(staff.canAccess("WORK_VISA", null, null)).isFalse();
        assertThat(staff.isVisible("WORK_VISA", null, "ALL", oldLead)).isFalse();
        assertThat(admin.canAccess("WORK_VISA", null, oldLead)).isTrue();
        assertThat(admin.canAccess("WORK_VISA", null, null)).isTrue();
        assertThat(new LeadAccessScope("ravi", Set.of(AuthoritiesConstants.WORK_VISA)).canAccess("WORK_VISA", null, oldLead)).isTrue();
    }

    @Test
    void theListFilterOnlyNarrowsForStaff() {
        LeadAccessScope work = scope("ravi", AuthoritiesConstants.WORK_VISA);
        assertThat(work.isVisible("STUDY_VISA", null, "STUDY_VISA")).isFalse();
        assertThat(work.isVisible("WORK_VISA", null, "STUDY_VISA")).isFalse();
        assertThat(work.isVisible("STUDY_VISA", null, "ALL")).isFalse();
        assertThat(work.isVisible("WORK_VISA", null, "ALL")).isTrue();
    }

    @Test
    void everyProgramIsItsOwnCategory() {
        LeadAccessScope admin = scope("boss", AuthoritiesConstants.ADMIN);
        assertThat(admin.isVisible("LLB_ADMISSION", null, "LLB_ADMISSION")).isTrue();
        assertThat(admin.isVisible("MBA_ADMISSION", null, "LLB_ADMISSION")).isFalse();
        assertThat(admin.isVisible("MBA_ADMISSION", null, "MBA_ADMISSION")).isTrue();
        assertThat(admin.isVisible("LLB_ADMISSION", null, "MBA_ADMISSION")).isFalse();

        LeadAccessScope admission = scope("asha", AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION);
        assertThat(admission.canAccess("DOMESTIC_COLLEGE_ADMISSION", null)).isTrue();
        assertThat(admission.canAccess("LLB_ADMISSION", null)).isFalse();
        assertThat(admission.canAccess("WORK_VISA", null)).isFalse();
    }

    @Test
    void supportStaffSeeOnlyTheLeadsGivenToThem() {
        java.time.Instant cutoff = java.time.Instant.parse("2026-12-01T00:00:00Z");
        java.time.Instant old = cutoff.minusSeconds(60);
        LeadAccessScope support = new LeadAccessScope(
            "sam",
            java.util.Set.of(AuthoritiesConstants.SUPPORT_STAFF, AuthoritiesConstants.WORK_VISA),
            cutoff,
            java.util.Set.of(7L)
        );

        assertThat(support.canAccess(7L, "LLB_ADMISSION", "ranjani", old)).isTrue();
        assertThat(support.canAccess(8L, "WORK_VISA", "sam", cutoff)).isFalse();
        assertThat(support.canAccess(null, "WORK_VISA", "sam", cutoff)).isFalse();
        assertThat(support.isVisible(7L, "LLB_ADMISSION", "ranjani", "WORK_VISA", old)).isFalse();
        assertThat(support.isVisible(7L, "LLB_ADMISSION", "ranjani", "ALL", old)).isTrue();
        // A check that knows no lead id never lets them in
        assertThat(support.canAccess("WORK_VISA", "sam")).isFalse();
        assertThat(support.canAccess("WORK_VISA", "sam", cutoff)).isFalse();
        assertThat(support.isVisible("WORK_VISA", "sam", null)).isFalse();
    }

    @Test
    void supportLeadsChangeNothingForStaffAndAdmins() {
        LeadAccessScope staff = new LeadAccessScope("ravi", java.util.Set.of(AuthoritiesConstants.WORK_VISA), null, java.util.Set.of(7L));
        assertThat(staff.isSupport()).isFalse();
        assertThat(staff.canAccess(7L, "LLB_ADMISSION", null, null)).isFalse();
        assertThat(staff.canAccess(8L, "WORK_VISA", null, null)).isTrue();
        LeadAccessScope admin = scope("boss", AuthoritiesConstants.ADMIN, AuthoritiesConstants.SUPPORT_STAFF);
        assertThat(admin.isSupport()).isFalse();
        assertThat(admin.canAccess(9L, null, null, null)).isTrue();
    }

    @Test
    void usersWithoutACategoryAndSignedOutUsersSeeNothing() {
        LeadAccessScope plain = scope("guest", AuthoritiesConstants.USER);
        assertThat(plain.canAccess("WORK_VISA", null)).isFalse();

        LeadAccessScope anonymous = scope("", AuthoritiesConstants.ANONYMOUS);
        assertThat(anonymous.canAccess("WORK_VISA", null)).isFalse();
        assertThat(anonymous.canAccess("WORK_VISA", "")).isFalse();
    }
}
