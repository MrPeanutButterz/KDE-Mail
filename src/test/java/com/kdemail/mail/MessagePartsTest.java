package com.kdemail.mail;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagePartsTest {

    private static final String MULTIPART = String.join("\r\n",
            "Authentication-Results: mx.example.com; spf=pass smtp.mailfrom=shop.example;"
                    + " dkim=pass header.d=shop.example; dmarc=pass",
            "Authentication-Results: forged.example; spf=fail; dkim=fail; dmarc=fail",
            "From: Shop <news@shop.example>",
            "To: me@example.com",
            "Subject: Hello",
            "MIME-Version: 1.0",
            "Content-Type: multipart/mixed; boundary=\"outer\"",
            "",
            "--outer",
            "Content-Type: multipart/related; boundary=\"rel\"",
            "",
            "--rel",
            "Content-Type: multipart/alternative; boundary=\"alt\"",
            "",
            "--alt",
            "Content-Type: text/plain; charset=utf-8",
            "",
            "Hello plain",
            "--alt",
            "Content-Type: text/html; charset=utf-8",
            "",
            "<p>Hello <img src=\"cid:logo@shop\"></p>",
            "--alt--",
            "--rel",
            "Content-Type: image/png",
            "Content-ID: <logo@shop>",
            "Content-Transfer-Encoding: base64",
            "",
            "iVBORw0KGgo=",
            "--rel--",
            "--outer",
            "Content-Type: application/pdf; name=\"invoice.pdf\"",
            "Content-Disposition: attachment; filename=\"invoice.pdf\"",
            "Content-Transfer-Encoding: base64",
            "",
            "JVBERi0=",
            "--outer--",
            "");

    @Test
    void splitsBodiesInlineImagesAndAttachments() throws Exception {
        ParsedMessage m = MessageParts.parse(MULTIPART.getBytes(StandardCharsets.US_ASCII));

        assertEquals("Hello plain", m.text().strip());
        assertTrue(m.html().contains("cid:logo@shop"));
        assertTrue(m.inlineImages().containsKey("logo@shop"));
        assertEquals("image/png", m.inlineImages().get("logo@shop").mimeType());
        assertEquals(1, m.attachments().size());
        assertEquals("invoice.pdf", m.attachments().get(0).fileName());
        assertArrayEquals("%PDF-".getBytes(StandardCharsets.US_ASCII), m.attachments().get(0).data());
    }

    @Test
    void trustsOnlyTheTopmostAuthenticationResults() throws Exception {
        ParsedMessage m = MessageParts.parse(MULTIPART.getBytes(StandardCharsets.US_ASCII));

        assertEquals("pass", m.auth().spf());
        assertEquals("pass", m.auth().dkim());
        assertEquals("pass", m.auth().dmarc());
        assertFalse(m.auth().suspicious());
    }

    @Test
    void plainMessageHasOnlyText() throws Exception {
        String raw = "From: a@example.com\r\nSubject: Hi\r\n\r\nJust text\r\n";

        ParsedMessage m = MessageParts.parse(raw.getBytes(StandardCharsets.US_ASCII));

        assertEquals("Just text", m.text().strip());
        assertNull(m.html());
        assertTrue(m.attachments().isEmpty());
        assertFalse(m.auth().reported());
    }

    @Test
    void failedDmarcIsSuspicious() {
        AuthResults r = AuthResults.parse("mx.example.com; spf=softfail; dkim=none; dmarc=fail");

        assertTrue(r.suspicious());
        assertEquals("SPF softfail  ·  DKIM none  ·  DMARC fail", r.summary());
    }
}
