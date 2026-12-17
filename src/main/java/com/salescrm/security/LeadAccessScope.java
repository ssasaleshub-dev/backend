package com.salescrm.security;

import java.time.Instant;
import java.util.Collections;
import java.util.Set;

/**
 * Which leads the current user may see or change.
 * <ul>
 *   <li>Every signed-in staff member (admin or not): every lead. An optional visa-type filter
 *       only narrows the list.</li>
 *   <li>Not signed in: no leads.</li>
 * </ul>
 * Desk roles no longer limit which leads are shown; admin-only actions still use {@link #isAdmin()}.
 */
public final class LeadAccessScope {

    private final String login;
    private final boolean admin;
    private final boolean workVisa;
    private final boolean studyVisa;
    private final boolean domesticAdmission;
    /** Staff only see leads created on or after this moment; null = no limit. Admins are never limited. */
    private final Instant staffCutoff;

    public LeadAccessScope(String login, Set<String> authorities) {
        this(login, authorities, null);
    }

    public LeadAccessScope(String login, Set<String> authorities, Instant staffCutoff) {
        this.staffCutoff = staffCutoff;
        Set<String> auths = authorities != null ? authorities : Collections.emptySet();
        this.login = login != null ? login.trim() : "";
        this.admin = auths.contains(AuthoritiesConstants.ADMIN);
        this.workVisa = auths.contains(AuthoritiesConstants.WORK_VISA);
        this.studyVisa = auths.contains(AuthoritiesConstants.STUDY_VISA);
        this.domesticAdmission = auths.contains(AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION);
    }

    public String getLogin() {
        return login;
    }

    public boolean isAdmin() {
        return admin;
    }

    /** True for every signed-in user: staff are not limited to a desk or to their own leads. */
    public boolean canViewAll() {
        return admin || !login.isEmpty();
    }

    /**
     * True when the lead's creation time is inside what this user may see. Admins see every lead;
     * staff only see leads created on or after the cut-off date (a lead with no date is hidden then).
     */
    public boolean createdVisible(Instant created) {
        if (admin || staffCutoff == null) {
            return true;
        }
        return created != null && !created.isBefore(staffCutoff);
    }

    public boolean canAccess(String visaType, String assignedTo, Instant created) {
        return createdVisible(created) && canAccess(visaType, assignedTo);
    }

    public boolean isVisible(String visaType, String assignedTo, String requestedVisaType, Instant created) {
        return createdVisible(created) && isVisible(visaType, assignedTo, requestedVisaType);
    }

    /** True when this user may access a lead with the given visa type and assignee. */
    public boolean canAccess(String visaType, String assignedTo) {
        return isVisible(visaType, assignedTo, null);
    }

    /**
     * True when the lead is visible to this user. {@code requestedVisaType} is an optional list
     * filter; for non-admins it can only narrow results, never widen them.
     */
    public boolean isVisible(String visaType, String assignedTo, String requestedVisaType) {
        boolean filtered = requestedVisaType != null && !requestedVisaType.isBlank() && !"ALL".equalsIgnoreCase(requestedVisaType);

        if (!canViewAll()) {
            return false;
        }
        return !filtered || matchesVisaType(visaType, requestedVisaType);
    }

    public static boolean matchesVisaType(String actual, String target) {
        if (actual == null || target == null) return false;
        String a = actual.trim().toUpperCase();
        String t = target.trim().toUpperCase();
        if (a.equals(t)) return true;
        if (t.contains("WORK") && a.contains("WORK")) return true;
        if (t.contains("STUDY") && (a.contains("STUDY") || a.contains("STUDENT"))) return true;
        // LLB and MBA are their own lists, even though both sit under the college-admission desk
        if (t.contains("LLB")) return a.contains("LLB");
        if (t.contains("MBA")) return a.contains("MBA");
        if (t.contains("MPHARM")) return a.contains("MPHARM");
        if (t.contains("MPT")) return a.contains("MPT");
        return (
            (t.contains("DOMESTIC") || t.contains("COLLEGE") || t.contains("ADMISSION")) &&
            (a.contains("DOMESTIC") || a.contains("COLLEGE") || a.contains("ADMISSION"))
        );
    }
}
