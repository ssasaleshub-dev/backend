package com.salescrm.domain;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Which {@link ReminderTone} a staff member chose for themselves. Null toneId = use the default. */
@Table("user_tone_preference")
public class UserTonePreference implements Serializable, Persistable<String> {

    @Serial
    private static final long serialVersionUID = 1L;

    @Id
    @Column("login")
    private String login;

    @Column("tone_id")
    private Long toneId;

    @Column("updated_at")
    private Instant updatedAt;

    @org.springframework.data.annotation.Transient
    private boolean isNew = true;

    @Override
    public String getId() {
        return login;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public UserTonePreference markNotNew() {
        this.isNew = false;
        return this;
    }

    public String getLogin() {
        return login;
    }

    public void setLogin(String login) {
        this.login = login;
    }

    public Long getToneId() {
        return toneId;
    }

    public void setToneId(Long toneId) {
        this.toneId = toneId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
