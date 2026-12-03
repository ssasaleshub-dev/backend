package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.domain.ReminderTone;
import com.salescrm.domain.UserTonePreference;
import com.salescrm.repository.ReminderToneRepository;
import com.salescrm.repository.UserTonePreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class ReminderToneServiceTest {

    private ReminderToneRepository tones;
    private UserTonePreferenceRepository preferences;
    private ReminderToneService service;

    @BeforeEach
    void setUp() {
        tones = mock(ReminderToneRepository.class);
        preferences = mock(UserTonePreferenceRepository.class);
        service = new ReminderToneService(tones, preferences);
        when(tones.save(any(ReminderTone.class))).thenAnswer(i -> Mono.just(i.getArgument(0)));
        when(preferences.save(any(UserTonePreference.class))).thenAnswer(i -> Mono.just(i.getArgument(0)));
    }

    private static ReminderTone tone(long id, boolean isDefault) {
        ReminderTone t = new ReminderTone();
        t.setId(id);
        t.setName("tone " + id);
        t.setIsDefault(isDefault);
        return t;
    }

    @Test
    void firstUploadBecomesDefaultAndLaterOnesDoNot() {
        when(tones.findFirstByIsDefaultTrue()).thenReturn(Mono.empty(), Mono.just(tone(1, true)));

        assertThat(service.create("a", "tones/a.mp3", "u", "admin").block().getIsDefault()).isTrue();
        assertThat(service.create("b", "tones/b.mp3", "u", "admin").block().getIsDefault()).isFalse();
    }

    @Test
    void deletingTheDefaultPromotesAnotherTone() {
        ReminderTone remaining = tone(2, false);
        when(tones.findById(1L)).thenReturn(Mono.just(tone(1, true)));
        when(tones.deleteById(1L)).thenReturn(Mono.empty());
        when(tones.findAllByOrderByCreatedAtAsc()).thenReturn(Flux.just(remaining));

        service.delete(1L).block();

        assertThat(remaining.getIsDefault()).isTrue();
    }

    @Test
    void choosingForTheFirstTimeInsertsAndLaterUpdates() {
        when(tones.findById(5L)).thenReturn(Mono.just(tone(5, false)));
        when(preferences.findById("ranjani")).thenReturn(Mono.empty());
        UserTonePreference inserted = service.setPreference("Ranjani", 5L).block();
        assertThat(inserted.isNew()).isTrue();
        assertThat(inserted.getToneId()).isEqualTo(5L);

        UserTonePreference existing = new UserTonePreference();
        existing.setLogin("ranjani");
        when(preferences.findById("ranjani")).thenReturn(Mono.just(existing));
        assertThat(service.setPreference("ranjani", null).block().isNew()).isFalse();
    }

    @Test
    void aDeletedPickFallsBackToTheDefault() {
        UserTonePreference pref = new UserTonePreference();
        pref.setToneId(9L);
        when(preferences.findById("ranjani")).thenReturn(Mono.just(pref));
        when(tones.findById(9L)).thenReturn(Mono.empty());
        when(tones.findFirstByIsDefaultTrue()).thenReturn(Mono.just(tone(1, true)));

        assertThat(service.resolveForUser("ranjani").block().getId()).isEqualTo(1L);
    }
}
