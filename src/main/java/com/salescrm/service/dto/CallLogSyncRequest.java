package com.salescrm.service.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

/**
 * Request payload for syncing a device SIM call log from the mobile/web CRM app.
 */
public class CallLogSyncRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Optional raw numeric lead ID or encrypted lead token. If omitted, matched by phoneNumber. */
    @Size(max = 128)
    private String leadId;

    @NotBlank(message = "phoneNumber is required")
    @Size(max = 30)
    private String phoneNumber;

    /** OUTGOING, INCOMING, MISSED */
    @Size(max = 20)
    private String direction;

    /** CONNECTED, NOT_ANSWERED, BUSY, SWITCHED_OFF, VOICEMAIL, MISSED */
    @Size(max = 30)
    private String status;

    private Integer durationSeconds;
    private Instant startedAt;
    private Instant endedAt;

    @Size(max = 4000)
    private String notes;

    @Size(max = 150)
    private String deviceCallId;

    @Size(max = 1000)
    private String recordingUrl;

    @Size(max = 500)
    private String recordingKey;

    @Size(max = 255)
    private String recordingFileName;

    private Long recordingSize;

    public String getLeadId() {
        return leadId;
    }

    public void setLeadId(String leadId) {
        this.leadId = leadId;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public void setPhoneNumber(String phoneNumber) {
        this.phoneNumber = phoneNumber;
    }

    public String getDirection() {
        return direction;
    }

    public void setDirection(String direction) {
        this.direction = direction;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(Integer durationSeconds) {
        this.durationSeconds = durationSeconds;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public void setEndedAt(Instant endedAt) {
        this.endedAt = endedAt;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public String getDeviceCallId() {
        return deviceCallId;
    }

    public void setDeviceCallId(String deviceCallId) {
        this.deviceCallId = deviceCallId;
    }

    public String getRecordingUrl() {
        return recordingUrl;
    }

    public void setRecordingUrl(String recordingUrl) {
        this.recordingUrl = recordingUrl;
    }

    public String getRecordingKey() {
        return recordingKey;
    }

    public void setRecordingKey(String recordingKey) {
        this.recordingKey = recordingKey;
    }

    public String getRecordingFileName() {
        return recordingFileName;
    }

    public void setRecordingFileName(String recordingFileName) {
        this.recordingFileName = recordingFileName;
    }

    public Long getRecordingSize() {
        return recordingSize;
    }

    public void setRecordingSize(Long recordingSize) {
        this.recordingSize = recordingSize;
    }
}
