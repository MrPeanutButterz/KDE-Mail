package com.kdemail.mail;

import java.util.List;

/**
 * Result of fetching one folder.
 *
 * @param uidValidity       the server's current UIDVALIDITY for the folder
 * @param uidValidityChanged true when it differs from what the cache knew: cached UIDs are then invalid
 * @param newMessages       messages with a UID above the last one cached (all of them after a reset)
 * @param unreadCount       server-side unread count
 */
public record FolderSnapshot(
        long uidValidity,
        boolean uidValidityChanged,
        List<MessageHeader> newMessages,
        int unreadCount) {
}
