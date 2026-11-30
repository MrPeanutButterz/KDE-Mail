package com.kdemail.mail;

import java.time.OffsetDateTime;

/** One message in a conversation, from any folder of the same mailbox. */
public record ThreadMessage(
        long folderId,
        String folderName,
        long uidValidity,
        long uid,
        String messageId,
        String inReplyTo,
        String from,
        String subject,
        OffsetDateTime sentAt) {
}
