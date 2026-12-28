package com.salescrm.security;

/**
 * Constants for Spring Security authorities.
 */
public final class AuthoritiesConstants {

    public static final String ADMIN = "ROLE_ADMIN";

    /** Held together with ADMIN; only granted directly in the database or by another super admin. */
    public static final String SUPER_ADMIN = "ROLE_SUPER_ADMIN";

    public static final String WORK_VISA = "ROLE_WORK_VISA";

    public static final String STUDY_VISA = "ROLE_STUDY_VISA";

    public static final String DOMESTIC_COLLEGE_ADMISSION = "ROLE_DOMESTIC_COLLEGE_ADMISSION";

    public static final String LLB = "ROLE_LLB";

    public static final String MBA = "ROLE_MBA";

    public static final String MPHARM = "ROLE_MPHARM";

    public static final String MPT = "ROLE_MPT";

    /** Works under one staff member and sees only the leads given to them; held alone, without any program role. */
    public static final String SUPPORT_STAFF = "ROLE_SUPPORT_STAFF";

    /** The digital marketing team: held alone, no leads; which addresses they reach is listed in MarketingAccessFilter. */
    public static final String MARKETING = "ROLE_MARKETING";

    public static final String USER = "ROLE_USER";

    public static final String ANONYMOUS = "ROLE_ANONYMOUS";

    private AuthoritiesConstants() {}
}
