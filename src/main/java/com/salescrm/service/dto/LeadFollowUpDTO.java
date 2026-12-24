package com.salescrm.service.dto;

import java.time.LocalDate;

/**
 * One of the six follow-ups of a lead. Without a date and feedback it is empty.
 */
public record LeadFollowUpDTO(int step, LocalDate date, String feedback) {}
