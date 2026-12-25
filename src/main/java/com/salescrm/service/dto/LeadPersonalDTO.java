package com.salescrm.service.dto;

import java.util.List;

/**
 * Salutation, address and district of a candidate. In an update, null leaves a value as it is and an empty text takes it off.
 */
public record LeadPersonalDTO(String salutation, String address, String district) {
    private static final List<String> SALUTATIONS = List.of("Mr", "Mrs", "Ms", "Dr");

    /** Why these values can not be saved, or null when they are fine. */
    public String problem() {
        if (salutation != null && !salutation.isEmpty() && !SALUTATIONS.contains(salutation)) return "Unknown salutation";
        if (address != null && address.length() > 500) return "The address is too long";
        if (district != null && district.length() > 60) return "The district is too long";
        return null;
    }
}
