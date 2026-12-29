package com.salescrm.domain;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Domain entity representing a tracked SIM/device phone call and its optional Cloudflare R2 recording.
 */
@Table("call_log")
public class CallLog implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Id
    @Column("id")
    private Long id;

    @Column("lead_id")
    private Long leadId;

    @Column("customer_id")
    private Long customerId;

    @NotNull
    @Size(max = 30)
    @Column("phone_number")
    private String phoneNumber;

    @NotNull
    @Size(max = 20)
    @Column("direction")
    private String direction; // OUTGOING, INCOMING, MISSED

    @NotNull
    @Size(max = 30)
    @Column("status")
    private String status; // CONNECTED, NOT_ANSWERED, BUSY, SWITCHED_OFF, VOICEMAIL, MISSED

    @NotNull
    @Column("duration_seconds")
    private Integer durationSeconds = 0;

    @Column("started_at")
    private Instant startedAt;

    @NotNull
    @Column("ended_at")
    private Instant endedAt = Instant.now();

    @Size(max = 1000)
    @Column("recording_url")
    private String recordingUrl;

    @Size(max = 500)
    @Column("recording_key")
    private String recordingKey;

    @Size(max = 255)
    @Column("recording_file_name")
    private String recordingFileName;

    @Column("recording_size")
    private Long recordingSize;

    /** SHA-256 of the recording. Kept when an admin deletes the recording, so that a phone does not bring it back. */
    @Column("recording_hash")
    private String recordingHash;

    @Column("notes")
    private String notes;

    @NotNull
    @Size(max = 100)
    @Column("agent_login")
    private String agentLogin;

    @Size(max = 255)
    @Column("agent_name")
    private String agentName;

    @Size(max = 150)
    @Column("device_call_id")
    private String deviceCallId;

    @NotNull
    @Column("created_at")
    private Instant createdAt = Instant.now();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getLeadId() {
        return leadId;
    }

    public void setLeadId(Long leadId) {
        this.leadId = leadId;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public void setCustomerId(Long customerId) {
        this.customerId = customerId;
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

    public String getRecordingHash() {
        return recordingHash;
    }

    public void setRecordingHash(String recordingHash) {
        this.recordingHash = recordingHash;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public String getAgentLogin() {
        return agentLogin;
    }

    public void setAgentLogin(String agentLogin) {
        this.agentLogin = agentLogin;
    }

    public String getAgentName() {
        return agentName;
    }

    public void setAgentName(String agentName) {
        this.agentName = agentName;
    }

    public String getDeviceCallId() {
        return deviceCallId;
    }

    public void setDeviceCallId(String deviceCallId) {
        this.deviceCallId = deviceCallId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
