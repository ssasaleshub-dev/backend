package com.salescrm.domain.enumeration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * How likely a lead is to join. Only ever chosen by a person.
 */
public enum LeadQuality {
    HOT("Hot"),
    WARM("Warm"),
    COLD("Cold");

    private final String label;

    LeadQuality(String label) {
        this.label = label;
    }

    @JsonValue
    public String getLabel() {
        return label;
    }

    @JsonCreator
    public static LeadQuality of(String text) {
        return text == null || text.isBlank() ? null : valueOf(text.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
