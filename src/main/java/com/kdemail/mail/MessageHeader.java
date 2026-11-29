package com.kdemail.mail;

import java.time.OffsetDateTime;

/** Header-level data for one message, as fetched from the server. Bodies are fetched lazily later. */
public record MessageHeader(
        long uid,
        String messageId,
        String subject,
        String from,
        String to,
        OffsetDateTime sentAt,
        int sizeBytes,
        boolean seen,
        boolean flagged,
        boolean answered,
        boolean hasAttachments,
        String inReplyTo) {
}
