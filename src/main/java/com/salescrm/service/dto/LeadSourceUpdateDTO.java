package com.salescrm.service.dto;

import com.salescrm.domain.enumeration.LeadSource;

/**
 * The source picked for one lead; null goes back to the one that follows from the platform.
 */
public record LeadSourceUpdateDTO(LeadSource source) {}
