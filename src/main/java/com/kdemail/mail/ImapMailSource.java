package com.kdemail.mail;

import com.kdemail.config.AccountConfig;
import jakarta.mail.Address;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;

/**
 * IMAP over TLS (port 993) using Angus Mail.
 *
 * <p>One instance holds one connection and is not thread-safe: the IDLE watcher in a
 * later milestone gets its own instance.
 */
public final class ImapMailSource implements MailSource {

    /** On a first sync, only the newest messages are cached; older ones can be backfilled later. */
    static final int INITIAL_SYNC_LIMIT = 500;

    private static final System.Logger LOG = System.getLogger(ImapMailSource.class.getName());

    private final AccountConfig account;
    private Store store;

    public ImapMailSource(AccountConfig account) {
        this.account = account;
    }

    @Override
    public void connect() throws MailException {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imaps");
        props.put("mail.imaps.host", account.imapHost());
        props.put("mail.imaps.port", String.valueOf(account.imapPort()));
        props.put("mail.imaps.ssl.checkserveridentity", "true");
        props.put("mail.imaps.connectiontimeout", "15000");
        props.put("mail.imaps.timeout", "60000");
        // Fetch with BODY.PEEK so opening a message doesn't silently mark it read on the server.
        props.put("mail.imaps.peek", "true");
        try {
            Session session = Session.getInstance(props);
            store = session.getStore("imaps");
            store.connect(account.imapHost(), account.imapPort(), account.username(),
                    new String(account.password()));
            LOG.log(System.Logger.Level.INFO, "Connected to {0}", account.imapHost());
        } catch (MessagingException e) {
            throw new MailException("Could not connect to " + account.imapHost() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<String> listFolders() throws MailException {
        try {
            List<String> names = new ArrayList<>();
            for (Folder f : store.getDefaultFolder().list("*")) {
                if ((f.getType() & Folder.HOLDS_MESSAGES) != 0) {
                    names.add(f.getFullName());
                }
            }
            return names;
        } catch (MessagingException e) {
            throw new MailException("Could not list folders: " + e.getMessage(), e);
        }
    }

    @Override
    public FolderSnapshot fetchNewHeaders(String folderName, long knownUidValidity, long lastUid)
            throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            UIDFolder uidFolder = (UIDFolder) folder;

            long uidValidity = uidFolder.getUIDValidity();
            boolean changed = knownUidValidity != 0 && knownUidValidity != uidValidity;
            long fromUid = changed ? 0 : lastUid;

            Message[] messages;
            if (fromUid == 0) {
                int count = folder.getMessageCount();
                messages = count == 0
                        ? new Message[0]
                        : folder.getMessages(Math.max(1, count - INITIAL_SYNC_LIMIT + 1), count);
            } else {
                // "n:*" always includes the last message, even when its UID is below n; filtered below.
                messages = uidFolder.getMessagesByUID(fromUid + 1, UIDFolder.LASTUID);
            }

            FetchProfile fp = new FetchProfile();
            fp.add(FetchProfile.Item.ENVELOPE);
            fp.add(FetchProfile.Item.FLAGS);
            fp.add(FetchProfile.Item.CONTENT_INFO);
            fp.add(UIDFolder.FetchProfileItem.UID);
            folder.fetch(messages, fp);

            List<MessageHeader> headers = new ArrayList<>(messages.length);
            for (Message m : messages) {
                long uid = uidFolder.getUID(m);
                if (uid > fromUid) {
                    headers.add(toHeader(uid, m));
                }
            }
            return new FolderSnapshot(uidValidity, changed, headers, folder.getUnreadMessageCount());
        } catch (MessagingException e) {
            throw new MailException("Could not sync " + folderName + ": " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    @Override
    public String fetchBodyText(String folderName, long uid) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            Message m = ((UIDFolder) folder).getMessageByUID(uid);
            if (m == null) {
                return "";
            }
            String text = BodyText.extract(m);
            return text == null ? "" : text;
        } catch (MessagingException | IOException e) {
            throw new MailException("Could not load message " + uid + ": " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    private static MessageHeader toHeader(long uid, Message m) throws MessagingException {
        Date date = m.getSentDate() != null ? m.getSentDate() : m.getReceivedDate();
        return new MessageHeader(
                uid,
                m instanceof MimeMessage mime ? mime.getMessageID() : null,
                m.getSubject(),
                join(m.getFrom()),
                join(m.getRecipients(Message.RecipientType.TO)),
                date == null ? null : OffsetDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault()),
                Math.max(0, m.getSize()),
                m.isSet(Flags.Flag.SEEN),
                m.isSet(Flags.Flag.FLAGGED),
                m.isSet(Flags.Flag.ANSWERED),
                m.isMimeType("multipart/mixed"));
    }

    private static String join(Address[] addresses) {
        if (addresses == null || addresses.length == 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Address a : addresses) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(a instanceof InternetAddress ia ? ia.toUnicodeString() : a.toString());
        }
        return sb.toString();
    }

    private static void closeQuietly(Folder folder) {
        if (folder != null && folder.isOpen()) {
            try {
                folder.close(false);
            } catch (MessagingException ignored) {
                // nothing useful to do
            }
        }
    }

    @Override
    public void close() {
        if (store != null && store.isConnected()) {
            try {
                store.close();
            } catch (MessagingException ignored) {
                // closing anyway
            }
        }
    }
}
