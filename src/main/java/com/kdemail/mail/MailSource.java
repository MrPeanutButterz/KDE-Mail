package com.kdemail.mail;

import java.util.List;

/**
 * What the sync needs from a mail server. {@link ImapMailSource} is the real one;
 * tests use a fake.
 */
public interface MailSource extends AutoCloseable {

    void connect() throws MailException;

    /** Full names of all folders that can hold messages, e.g. {@code INBOX}, {@code Work/Clients}. */
    List<String> listFolders() throws MailException;

    /**
     * Fetches headers newer than {@code lastUid}.
     *
     * @param knownUidValidity UIDVALIDITY stored in the cache, or 0 when the folder was never synced
     * @param lastUid          highest UID stored in the cache, or 0
     */
    FolderSnapshot fetchNewHeaders(String folder, long knownUidValidity, long lastUid) throws MailException;

    /**
     * The complete message as sent (RFC 822 / .eml bytes), including attachments.
     * Does not mark the message as read.
     */
    byte[] fetchRaw(String folder, long uid) throws MailException;

    /**
     * Puts a copy of a sent message in the Sent folder, marked as read.
     *
     * @return the folder it went into, or null when that's not needed (Gmail saves sent
     *         mail itself) or no Sent folder was found
     */
    String appendToSent(byte[] raw) throws MailException;

    /** Full name of the server's Drafts folder, or null when there is none. */
    default String draftsFolder() throws MailException {
        return null;
    }

    /**
     * Puts a draft copy in the Drafts folder, removing the previous copy of the same draft.
     *
     * @param oldMessageId Message-ID of the copy to replace, or null for a new draft
     */
    default void replaceDraft(byte[] raw, String oldMessageId) throws MailException {
    }

    /** Removes a draft copy from the Drafts folder (after sending or discarding). */
    default void deleteDraft(String messageId) throws MailException {
    }

    @Override
    void close();
}
