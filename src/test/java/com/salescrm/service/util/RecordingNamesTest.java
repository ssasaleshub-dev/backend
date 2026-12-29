package com.salescrm.service.util;

import static com.salescrm.service.util.RecordingNames.contactOf;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RecordingNamesTest {

    @Test
    void theContactIsWhatStandsBeforeTheTime() {
        assertThat(contactOf("Call Anna Example😎_261229_232919.m4a")).isEqualTo("Call Anna Example😎");
        assertThat(contactOf("Call recording Asha_261229_232919.m4a")).isEqualTo("Call recording Asha");
        assertThat(contactOf("Asha-2612292329.mp3")).isEqualTo("Asha");
        assertThat(contactOf("Asha 2026-12-29 23-29-19.m4a")).isEqualTo("Asha");
        assertThat(contactOf("Asha_20261229232919.3gp")).isEqualTo("Asha");
        assertThat(contactOf("Call அப்பா_261229_232919.m4a")).isEqualTo("Call அப்பா");
        assertThat(contactOf("Call ❤️_261229_232919.m4a")).isEqualTo("Call ❤️");
        assertThat(contactOf("Incoming_Asha_261229_232919.m4a")).isEqualTo(contactOf("Outgoing_Asha_261229_232920.m4a")).isEqualTo("Asha");
    }

    @Test
    void contactsThatDifferOnlyByANumberStayApart() {
        assertThat(contactOf("Call Client 2_261229_232919.m4a")).isEqualTo("Call Client 2");
        assertThat(contactOf("Call Client 12_261229_232919.m4a")).isEqualTo("Call Client 12");
        assertThat(contactOf("Call Client 20_261229_232919.m4a")).isEqualTo("Call Client 20");
        assertThat(contactOf("Client 12-2612292329.mp3")).isEqualTo("Client 12");
    }

    @Test
    void noContactInTheName() {
        for (String name : new String[] {
            null,
            "",
            "Asha.m4a",
            "Asha_261329_232919.m4a",
            "Call_261229_232919.m4a",
            "Call recording_261229_232919.m4a",
            "Recording 20261229232919.mp3",
            "Call +919876543210_261229_232919.m4a",
            "Call Unknown number_261229_232919.m4a",
            "Private number-2612292329.mp3",
            "AUD-20261229-WA0001.opus",
        }) {
            assertThat(contactOf(name)).as(name).isNull();
        }
    }
}
