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
     * Readable text of one message: the text/plain part, or the HTML part reduced to plain
     * text. Never returns markup, so nothing in it can run. Does not mark the message as read.
     *
     * @return the text, or an empty string when the message has no text part or is gone
     */
    String fetchBodyText(String folder, long uid) throws MailException;

    @Override
    void close();
}
