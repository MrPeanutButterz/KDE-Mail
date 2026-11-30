package com.kdemail.mail;

import java.util.List;
import java.util.Map;

/**
 * What the sync needs from a mail server. {@link ImapMailSource} is the real one;
 * tests use a fake.
 */
public interface MailSource extends AutoCloseable {

    void connect() throws MailException;

    /**
     * Whether the connection still works (an IMAP NOOP). Servers drop quiet connections, so this
     * is checked before each use instead of finding out halfway through an action.
     */
    default boolean isAlive() {
        return true;
    }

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
     * @return the folder it went into, or null when no Sent folder was found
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

    // ---- organising (milestone 8) -----------------------------------------------------

    /** The flags people change by hand. */
    enum Flag { SEEN, FLAGGED }

    /** Read/unread and star of one message, as the server has them now. */
    record FlagState(boolean seen, boolean flagged) {
    }

    /** Folders the server marks for a special use (RFC 6154), found by flag or by the usual names. */
    enum Special { TRASH, ARCHIVE, JUNK }

    /** Sets or clears a flag on one message. */
    default void setFlag(String folder, long uid, Flag flag, boolean value) throws MailException {
    }

    /** Moves one message to another folder. */
    default void move(String folder, long uid, String targetFolder) throws MailException {
    }

    /** Deletes one message for good (used in Trash). */
    default void deleteForever(String folder, long uid) throws MailException {
    }

    /**
     * Full name of a special folder, or null when the server has none.
     *
     * @param create make it (as "Archive", "Trash" or "Junk") when it doesn't exist yet
     */
    default String specialFolder(Special special, boolean create) throws MailException {
        return null;
    }

    /** UIDs of messages whose subject, sender, recipients or text contain the words (server-side search). */
    default List<Long> search(String folder, String text) throws MailException {
        return List.of();
    }

    /** Headers of specific messages, e.g. older search results that aren't cached yet. */
    default List<MessageHeader> fetchHeaders(String folder, List<Long> uids) throws MailException {
        return List.of();
    }

    /**
     * Current flags of every message from {@code fromUid} up, so changes made elsewhere
     * (read on the phone, deleted in webmail) show here. Null when not supported.
     */
    default Map<Long, FlagState> fetchFlags(String folder, long fromUid) throws MailException {
        return null;
    }

    @Override
    void close();
}
