package com.salescrm.service.dto;

import com.salescrm.domain.enumeration.LeadQuality;

/**
 * Hot, Warm or Cold for one lead; null takes the mark off.
 */
public record LeadQualityUpdateDTO(LeadQuality quality) {}
