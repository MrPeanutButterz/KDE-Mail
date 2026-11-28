package com.kdemail.store;

import java.time.OffsetDateTime;

/** One row of the message list, read from the local cache. */
public record CachedMessage(
        long uid,
        String subject,
        String from,
        OffsetDateTime sentAt,
        boolean seen,
        boolean flagged,
        boolean hasAttachments) {
}
