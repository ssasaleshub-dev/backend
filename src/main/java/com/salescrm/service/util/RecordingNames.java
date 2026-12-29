package com.salescrm.service.util;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Phones name the recording of a call after the contact, and after the number only when it is not saved in the phone. */
public final class RecordingNames {

    private static final String TIME =
        "((?:20)?[2-9][0-9])[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12][0-9]|3[01])[ _.T-]{0,3}" +
        "([01][0-9]|2[0-3])[-_.:]?([0-5][0-9])(?:[-_.:]?([0-5][0-9]))?";
    private static final Pattern NAME_AND_TIME = Pattern.compile("^(.+?)[ _-]+" + TIME + "(?:\\.(?:3gp|[A-Za-z][A-Za-z0-9]{1,3}))?$");
    /** A recording called only by these does not say who it was with. */
    private static final Set<String> NOBODY = new HashSet<>(
        Arrays.asList(
            ("call calls phone voice audio sound recording recordings recorder record recorded rec incoming outgoing in out missed " +
                "unknown private number no caller id hidden withheld conference contact name sim sim1 sim2").split(" ")
        )
    );

    private RecordingNames() {}

    /** Who the recording is with, the same for every recording of that contact on that phone; null when its name does not say it. */
    public static String contactOf(String fileName) {
        Matcher named = NAME_AND_TIME.matcher(fileName == null ? "" : fileName);
        if (!named.find()) return null;
        String contact = named.group(1).replaceFirst("(?i)^(incoming|outgoing)[ _-]+", "").trim();
        for (String word : contact.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{M}\\p{N}\\p{So}]+")) {
            if (!word.matches("[\\p{N}\\p{M}]*") && !NOBODY.contains(word)) return contact;
        }
        return null;
    }
}
