package com.kdemail.store;

import java.time.OffsetDateTime;

/** One line in the Drafts list. */
public record DraftSummary(long id, String to, String subject, OffsetDateTime updatedAt) {
}
