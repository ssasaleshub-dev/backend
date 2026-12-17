package com.salescrm.service.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Meta lead forms do not ask which visa a candidate wants, so the type is worked out from the
 * campaign, ad set, ad and form names. The same rule is used by the one-time database fix
 * (see the 20261212000000 changelog), so keep the two in step.
 */
public final class VisaTypeInference {

    public static final String WORK_VISA = "WORK_VISA";
    public static final String STUDY_VISA = "STUDY_VISA";
    public static final String LLB_ADMISSION = "LLB_ADMISSION";
    public static final String MBA_ADMISSION = "MBA_ADMISSION";
    public static final String MPHARM_ADMISSION = "MPHARM_ADMISSION";
    public static final String MPT_ADMISSION = "MPT_ADMISSION";
    public static final String DOMESTIC_COLLEGE_ADMISSION = "DOMESTIC_COLLEGE_ADMISSION";

    // A word must start at the beginning or after a non-letter, so "network" does not count as "work"
    private static final Pattern WORK = Pattern.compile("(^|[^a-z])(work|employ|job)");
    // STUDY_VISA is the "USA Visa" desk
    private static final Pattern STUDY = Pattern.compile("(^|[^a-z])(study|student|usa)([^a-z]|$)");
    private static final Pattern LLB = Pattern.compile("(^|[^a-z])llb");
    private static final Pattern MBA = Pattern.compile("(^|[^a-z])mba");
    private static final Pattern MPHARM = Pattern.compile("(^|[^a-z])m\\.?\\s*pharm");
    private static final Pattern MPT = Pattern.compile("(^|[^a-z])mpt([^a-z]|$)");
    private static final Pattern DOMESTIC = Pattern.compile("(^|[^a-z])(domestic|college|admission)");

    private VisaTypeInference() {}

    /**
     * The visa type the names point to, or null when they say nothing. Names are checked in the order
     * given (campaign first), and the first name that says something wins, so an ad set called
     * "WorkPro" cannot override a campaign called "USA-DS".
     */
    public static String fromNames(String... names) {
        for (String name : names) {
            String type = fromName(name);
            if (type != null) {
                return type;
            }
        }
        return null;
    }

    private static String fromName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String text = name.toLowerCase(Locale.ROOT).trim();
        if (WORK.matcher(text).find()) {
            return WORK_VISA;
        }
        if (STUDY.matcher(text).find()) {
            return STUDY_VISA;
        }
        if (LLB.matcher(text).find()) {
            return LLB_ADMISSION;
        }
        if (MBA.matcher(text).find()) {
            return MBA_ADMISSION;
        }
        if (MPHARM.matcher(text).find()) {
            return MPHARM_ADMISSION;
        }
        if (MPT.matcher(text).find()) {
            return MPT_ADMISSION;
        }
        if (DOMESTIC.matcher(text).find()) {
            return DOMESTIC_COLLEGE_ADMISSION;
        }
        return null;
    }
}
