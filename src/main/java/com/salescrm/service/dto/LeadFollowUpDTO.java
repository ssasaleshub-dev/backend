package com.salescrm.service.dto;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * One of the six follow-ups of a lead. Without a date and feedback it is empty.
 *
 * @param reminder a reminder is waiting for it (only sent to the app, ignored when saving)
 */
public record LeadFollowUpDTO(int step, LocalDate date, LocalTime time, String feedback, boolean reminder) {}
