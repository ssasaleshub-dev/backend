package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FirebasePushNotificationServiceTest {

    private final FirebasePushNotificationService push = new FirebasePushNotificationService();

    @Test
    void keepsPunctuationAndStripsEmoji() {
        assertThat(push.cleanText("Follow-up: Anne-Marie \uD83D\uDD14")).isEqualTo("Follow-up: Anne-Marie");
        String tamil = "\u0BA8\u0BBF\u0BA9\u0BC8\u0BB5\u0BC2\u0B9F\u0BCD\u0B9F\u0BB2\u0BCD";
        assertThat(push.cleanText(tamil)).isEqualTo(tamil);
    }
}
