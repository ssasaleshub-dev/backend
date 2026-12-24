package com.salescrm.security;

import java.time.Instant;
import java.util.Collections;
import java.util.Set;

/**
 * Which leads the current user may see or change.
 * <ul>
 *   <li>Admin: every lead.</li>
 *   <li>Staff: leads in the categories an admin gave them (one role per category, a person can hold
 *       several), plus any lead assigned to them personally.</li>
 *   <li>A lead with no category is admin-only until it is assigned or given one.</li>
 *   <li>Not signed in: no leads.</li>
 * </ul>
 */
public final class LeadAccessScope {

    private final String login;
    private final boolean admin;
    private final Set<String> authorities;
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
        this.authorities = Set.copyOf(auths);
    }

    public String getLogin() {
        return login;
    }

    public boolean isAdmin() {
        return admin;
    }

    /** Leads created before this moment are hidden from this user; null = no limit (always null for admins). */
    public Instant getCreatedCutoff() {
        return admin ? null : staffCutoff;
    }

    /** The role that opens a lead of this category, or null when the lead has no known category. */
    public static String roleFor(String visaType) {
        if (visaType == null || visaType.isBlank()) return null;
        String v = visaType.trim().toUpperCase();
        if (v.contains("LLB")) return AuthoritiesConstants.LLB;
        if (v.contains("MBA")) return AuthoritiesConstants.MBA;
        if (v.contains("MPHARM")) return AuthoritiesConstants.MPHARM;
        if (v.contains("MPT")) return AuthoritiesConstants.MPT;
        if (v.contains("WORK")) return AuthoritiesConstants.WORK_VISA;
        if (v.contains("STUDY") || v.contains("STUDENT")) return AuthoritiesConstants.STUDY_VISA;
        if (v.contains("DOMESTIC") || v.contains("COLLEGE") || v.contains("ADMISSION")) {
            return AuthoritiesConstants.DOMESTIC_COLLEGE_ADMISSION;
        }
        return null;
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
        if (admin) return true;
        if (login.isEmpty()) return false;
        if (assignedTo != null && login.equalsIgnoreCase(assignedTo.trim())) return true;
        String role = roleFor(visaType);
        return role != null && authorities.contains(role);
    }

    /**
     * True when the lead is visible to this user. {@code requestedVisaType} is an optional list
     * filter; for non-admins it can only narrow results, never widen them.
     */
    public boolean isVisible(String visaType, String assignedTo, String requestedVisaType) {
        boolean filtered = requestedVisaType != null && !requestedVisaType.isBlank() && !"ALL".equalsIgnoreCase(requestedVisaType);

        if (!canAccess(visaType, assignedTo)) {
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
