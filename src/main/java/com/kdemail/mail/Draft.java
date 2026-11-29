package com.kdemail.mail;

import java.util.List;

/**
 * A message being written.
 *
 * @param to          comma-separated addresses, e.g. {@code "Jane <jane@example.com>, bob@example.com"}
 * @param cc          comma-separated addresses, may be empty
 * @param subject     the subject line
 * @param body        plain text
 * @param attachments files to attach (also the original's attachments when forwarding)
 * @param inReplyTo   Message-ID this replies to, or null
 * @param references  the References chain for threading, or null
 */
public record Draft(
        String to,
        String cc,
        String subject,
        String body,
        List<ParsedMessage.Attachment> attachments,
        String inReplyTo,
        String references) {

    public static Draft empty() {
        return new Draft("", "", "", "", List.of(), null, null);
    }

    public boolean isBlank() {
        return to.isBlank() && cc.isBlank() && subject.isBlank() && body.isBlank() && attachments.isEmpty();
    }
}
