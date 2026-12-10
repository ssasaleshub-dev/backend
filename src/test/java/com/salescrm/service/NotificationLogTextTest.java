package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NotificationLogTextTest {

    @Test
    void keepsTheWordsAPersonReads() {
        String html = "<html><head><style>p{color:red}</style></head><body><p>Hi Priya,</p><table><tr><td>Lead</td>" +
            "<td>Ravi &amp; Co</td></tr></table></body></html>";
        assertThat(NotificationLogService.readableText(html)).isEqualTo("Hi Priya,\nLead Ravi & Co");
    }

    @Test
    void leavesOutPasswordsCodesAndResetLinks() {
        String html = "<tr><td>Temporary Password</td><td>Secr3t!x</td></tr>" +
            "<span class=\"code-text\" style=\"x\">482913</span>" +
            "<p>https://example.com/account/reset/finish?key=abc123XYZ</p>";
        assertThat(NotificationLogService.readableText(html))
            .doesNotContain("Secr3t!x", "482913", "abc123XYZ")
            .contains("Temporary Password [hidden]", "key=[hidden]");
    }
}
