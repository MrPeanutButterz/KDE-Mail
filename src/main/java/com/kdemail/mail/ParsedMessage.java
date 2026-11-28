package com.kdemail.mail;

import java.util.List;
import java.util.Map;

/**
 * A message taken apart for display. Nothing here is safe to show as-is:
 * {@code html} must go through the sanitiser first.
 *
 * @param html         the text/html body, or null
 * @param text         the text/plain body, or null
 * @param attachments  files attached to the message
 * @param inlineImages images referenced from the HTML as {@code cid:...}, keyed by Content-ID without brackets
 * @param auth         SPF/DKIM/DMARC results from the receiving server, or {@link AuthResults#NONE}
 */
public record ParsedMessage(
        String html,
        String text,
        List<Attachment> attachments,
        Map<String, InlineImage> inlineImages,
        AuthResults auth) {

    public record Attachment(String fileName, String mimeType, byte[] data) {

        public int size() {
            return data.length;
        }
    }

    public record InlineImage(String mimeType, byte[] data) {
    }
}
