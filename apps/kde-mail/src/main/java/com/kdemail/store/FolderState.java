package com.kdemail.store;

/** What the cache knows about a folder: enough to ask the server only for what's new. */
public record FolderState(long id, String fullName, long uidValidity, long highestUid, int unreadCount) {
}
