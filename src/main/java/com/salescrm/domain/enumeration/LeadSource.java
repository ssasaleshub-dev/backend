package com.salescrm.domain.enumeration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * How a lead reached the office. Until a person picks one, it follows from the platform.
 */
public enum LeadSource {
    META_ADS("Meta Ads"),
    CALLS("Calls"),
    DIRECT_WHATSAPP("Direct WhatsApp"),
    WALK_IN("Direct Walk-in"),
    REFERRAL("Referral"),
    WEBSITE("Website"),
    OTHER("Other");

    private final String label;

    LeadSource(String label) {
        this.label = label;
    }

    @JsonValue
    public String getLabel() {
        return label;
    }

    @JsonCreator
    public static LeadSource of(String text) {
        if (text == null || text.isBlank()) return null;
        for (LeadSource source : values()) {
            if (source.label.equalsIgnoreCase(text.trim()) || source.name().equalsIgnoreCase(text.trim())) return source;
        }
        throw new IllegalArgumentException("Unknown lead source");
    }

    /** The source of a lead that nobody has picked one for. */
    public static LeadSource ofPlatform(PlatformType platform) {
        if (platform == PlatformType.IG || platform == PlatformType.FB) return META_ADS;
        return platform == PlatformType.WHATSAPP ? DIRECT_WHATSAPP : OTHER;
    }
}
