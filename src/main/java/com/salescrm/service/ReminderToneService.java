package com.salescrm.service;

import com.salescrm.domain.ReminderTone;
import com.salescrm.domain.UserTonePreference;
import com.salescrm.repository.ReminderToneRepository;
import com.salescrm.repository.UserTonePreferenceRepository;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reminder notification sounds: the admin-managed catalog ({@link ReminderTone}) and each staff
 * member's own pick from it ({@link UserTonePreference}).
 */
@Service
public class ReminderToneService {

    private final ReminderToneRepository toneRepository;
    private final UserTonePreferenceRepository preferenceRepository;

    public ReminderToneService(ReminderToneRepository toneRepository, UserTonePreferenceRepository preferenceRepository) {
        this.toneRepository = toneRepository;
        this.preferenceRepository = preferenceRepository;
    }

    public Flux<ReminderTone> findAll() {
        return toneRepository.findAllByOrderByCreatedAtAsc();
    }

    /** Registers a file already uploaded via {@code POST /api/files/upload?folder=tones}. */
    public Mono<ReminderTone> create(String name, String fileKey, String url, String uploadedBy) {
        ReminderTone tone = new ReminderTone();
        tone.setName(name);
        tone.setFileKey(fileKey);
        tone.setUrl(url);
        tone.setUploadedBy(uploadedBy);
        tone.setCreatedAt(Instant.now());

        return toneRepository
            .findFirstByIsDefaultTrue()
            .hasElement()
            .flatMap(hasDefault -> {
                // The very first tone an admin ever uploads becomes the default automatically
                tone.setIsDefault(!hasDefault);
                return toneRepository.save(tone);
            });
    }

    public Mono<ReminderTone> setDefault(Long id) {
        return toneRepository
            .findById(id)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Tone not found")))
            .flatMap(target ->
                toneRepository
                    .findAllByOrderByCreatedAtAsc()
                    .filter(t -> Boolean.TRUE.equals(t.getIsDefault()) && !t.getId().equals(id))
                    .flatMap(t -> {
                        t.setIsDefault(false);
                        return toneRepository.save(t);
                    })
                    .then(Mono.defer(() -> {
                        target.setIsDefault(true);
                        return toneRepository.save(target);
                    }))
            );
    }

    public Mono<Void> delete(Long id) {
        return toneRepository
            .findById(id)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Tone not found")))
            .flatMap(target ->
                toneRepository
                    .deleteById(id)
                    .then(Mono.defer(() -> {
                        if (!Boolean.TRUE.equals(target.getIsDefault())) {
                            return Mono.empty();
                        }
                        // Keep exactly one default tone whenever any remain
                        return toneRepository
                            .findAllByOrderByCreatedAtAsc()
                            .next()
                            .flatMap(nextTone -> {
                                nextTone.setIsDefault(true);
                                return toneRepository.save(nextTone);
                            });
                    }))
            )
            .then();
    }

    /** The tone a user should hear: their own pick, or the admin's default if they haven't chosen one. */
    public Mono<ReminderTone> resolveForUser(String login) {
        return preferenceRepository
            .findById(login.trim().toLowerCase())
            .filter(pref -> pref.getToneId() != null)
            .map(UserTonePreference::getToneId)
            .flatMap(toneRepository::findById)
            .switchIfEmpty(toneRepository.findFirstByIsDefaultTrue());
    }

    public Mono<UserTonePreference> getPreference(String login) {
        return preferenceRepository.findById(login.trim().toLowerCase());
    }

    /** {@code toneId} null means "go back to following the admin's default". */
    public Mono<UserTonePreference> setPreference(String login, Long toneId) {
        String key = login.trim().toLowerCase();
        Mono<Void> verify = toneId == null
            ? Mono.empty()
            : toneRepository
                .findById(toneId)
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "That tone no longer exists")))
                .then();

        return verify.then(
            preferenceRepository
                .findById(key)
                .map(UserTonePreference::markNotNew) // existing row: update it
                .defaultIfEmpty(new UserTonePreference()) // no row yet: insert one
                .flatMap(pref -> {
                    pref.setLogin(key);
                    pref.setToneId(toneId);
                    pref.setUpdatedAt(Instant.now());
                    return preferenceRepository.save(pref);
                })
        );
    }
}
