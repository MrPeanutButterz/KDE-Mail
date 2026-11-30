package com.kdemail.mail;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * The headers a reply or forward needs.
 *
 * @param from       sender, e.g. {@code "Jane" <jane@example.com>}
 * @param replyTo    where replies go: the Reply-To addresses, or the sender when there are none
 * @param to         To addresses
 * @param cc         Cc addresses
 * @param subject    decoded subject, may be null
 * @param messageId  e.g. {@code <abc@example.com>}, may be null
 * @param references the References header, may be null
 * @param date       when it was sent, may be null
 */
public record Envelope(
        String from,
        List<String> replyTo,
        List<String> to,
        List<String> cc,
        String subject,
        String messageId,
        String references,
        OffsetDateTime date) {

    public static final Envelope EMPTY = new Envelope(null, List.of(), List.of(), List.of(), null, null, null, null);
}
