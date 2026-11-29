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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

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
        try {
            store = ImapSessions.connect(account);
            LOG.log(System.Logger.Level.INFO, "Connected to {0}", account.imapHost());
        } catch (MessagingException e) {
            throw new MailException("Could not connect to " + account.imapHost() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isAlive() {
        try {
            return store != null && store.isConnected(); // Angus pings the server with a NOOP here
        } catch (RuntimeException e) {
            return false;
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
            fp.add("In-Reply-To");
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
    public byte[] fetchRaw(String folderName, long uid) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            Message m = ((UIDFolder) folder).getMessageByUID(uid);
            if (m == null) {
                throw new MailException("Message " + uid + " is no longer on the server", null);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, m.getSize()));
            m.writeTo(out); // BODY.PEEK[]: doesn't mark the message read
            return out.toByteArray();
        } catch (MessagingException | IOException e) {
            throw new MailException("Could not load message " + uid + ": " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    @Override
    public String appendToSent(byte[] raw) throws MailException {
        try {
            Folder sent = findSpecialFolder("\\Sent", SENT_NAMES);
            if (sent == null) {
                return null;
            }
            MimeMessage copy = new MimeMessage(Session.getInstance(new java.util.Properties()),
                    new java.io.ByteArrayInputStream(raw));
            copy.setFlag(Flags.Flag.SEEN, true);
            sent.appendMessages(new Message[]{copy});
            return sent.getFullName();
        } catch (MessagingException e) {
            throw new MailException("Sent, but couldn't save a copy in Sent: " + e.getMessage(), e);
        }
    }

    private static final java.util.Set<String> SENT_NAMES = java.util.Set.of(
            "sent", "sent items", "sent mail", "sent messages", "verzonden", "verzonden items");
    private static final java.util.Set<String> DRAFT_NAMES = java.util.Set.of(
            "drafts", "draft", "concepten", "concept");

    @Override
    public String draftsFolder() throws MailException {
        try {
            Folder f = findSpecialFolder("\\Drafts", DRAFT_NAMES);
            return f == null ? null : f.getFullName();
        } catch (MessagingException e) {
            throw new MailException("Couldn't look up the Drafts folder: " + e.getMessage(), e);
        }
    }

    @Override
    public void replaceDraft(byte[] raw, String oldMessageId) throws MailException {
        try {
            Folder drafts = findSpecialFolder("\\Drafts", DRAFT_NAMES);
            if (drafts == null) {
                return; // no Drafts folder on this server: the local draft is all there is
            }
            drafts.open(Folder.READ_WRITE);
            try {
                markDeleted(drafts, oldMessageId);
                MimeMessage copy = new MimeMessage(Session.getInstance(new java.util.Properties()),
                        new java.io.ByteArrayInputStream(raw));
                copy.setFlag(Flags.Flag.DRAFT, true);
                copy.setFlag(Flags.Flag.SEEN, true);
                drafts.appendMessages(new Message[]{copy});
            } finally {
                drafts.close(true); // expunge the old copy
            }
        } catch (MessagingException e) {
            throw new MailException("Couldn't save the draft on the server: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteDraft(String messageId) throws MailException {
        if (messageId == null) {
            return;
        }
        try {
            Folder drafts = findSpecialFolder("\\Drafts", DRAFT_NAMES);
            if (drafts == null) {
                return;
            }
            drafts.open(Folder.READ_WRITE);
            try {
                markDeleted(drafts, messageId);
            } finally {
                drafts.close(true);
            }
        } catch (MessagingException e) {
            throw new MailException("Couldn't remove the draft from the server: " + e.getMessage(), e);
        }
    }

    private static void markDeleted(Folder folder, String messageId) throws MessagingException {
        if (messageId == null) {
            return;
        }
        for (Message m : folder.search(new jakarta.mail.search.MessageIDTerm(messageId))) {
            m.setFlag(Flags.Flag.DELETED, true);
        }
    }

    /**
     * The folder the server flags with a special use (RFC 6154, e.g. \\Sent or \\Drafts),
     * else the first one with one of the usual names.
     */
    private Folder findSpecialFolder(String specialUse, java.util.Set<String> names) throws MessagingException {
        Folder byName = null;
        for (Folder f : store.getDefaultFolder().list("*")) {
            if (f instanceof org.eclipse.angus.mail.imap.IMAPFolder imap) {
                for (String attr : imap.getAttributes()) {
                    if (specialUse.equalsIgnoreCase(attr)) {
                        return f;
                    }
                }
            }
            if (byName == null && names.contains(leafName(f))) {
                byName = f;
            }
        }
        return byName;
    }

    /** "Sent", "INBOX.Sent" and "INBOX/Sent" all match the name "sent". */
    private static String leafName(Folder f) {
        String name = f.getFullName();
        int cut = Math.max(name.lastIndexOf('.'), name.lastIndexOf('/'));
        String leaf = cut >= 0 && cut < name.length() - 1 ? name.substring(cut + 1) : name;
        return leaf.toLowerCase(java.util.Locale.ROOT);
    }

    // ---- organising ----------------------------------------------------------------------

    @Override
    public void setFlag(String folderName, long uid, Flag flag, boolean value) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_WRITE);
            Message m = ((UIDFolder) folder).getMessageByUID(uid);
            if (m != null) {
                m.setFlag(flag == Flag.SEEN ? Flags.Flag.SEEN : Flags.Flag.FLAGGED, value);
            }
        } catch (MessagingException e) {
            throw new MailException("Couldn't update the message on the server: " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    /** Uses IMAP MOVE when the server has it, else copy + delete. */
    @Override
    public void move(String folderName, long uid, String targetFolder) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_WRITE);
            Message m = ((UIDFolder) folder).getMessageByUID(uid);
            if (m == null) {
                return; // already gone
            }
            Message[] one = {m};
            Folder target = store.getFolder(targetFolder);
            if (hasCapability("MOVE")) {
                ((org.eclipse.angus.mail.imap.IMAPFolder) folder).moveMessages(one, target);
            } else {
                folder.copyMessages(one, target);
                m.setFlag(Flags.Flag.DELETED, true);
                expunge(folder, one);
            }
        } catch (MessagingException e) {
            throw new MailException("Couldn't move the message: " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    @Override
    public void deleteForever(String folderName, long uid) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_WRITE);
            Message m = ((UIDFolder) folder).getMessageByUID(uid);
            if (m != null) {
                m.setFlag(Flags.Flag.DELETED, true);
                expunge(folder, new Message[]{m});
            }
        } catch (MessagingException e) {
            throw new MailException("Couldn't delete the message: " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    /** Only these messages when the server can (UIDPLUS), else every message marked deleted. */
    private void expunge(Folder folder, Message[] messages) throws MessagingException {
        if (hasCapability("UIDPLUS")) {
            ((org.eclipse.angus.mail.imap.IMAPFolder) folder).expunge(messages);
        } else {
            folder.expunge();
        }
    }

    private boolean hasCapability(String name) throws MessagingException {
        return ((org.eclipse.angus.mail.imap.IMAPStore) store).hasCapability(name);
    }

    @Override
    public String specialFolder(Special special, boolean create) throws MailException {
        String use;
        java.util.Set<String> names;
        String newName;
        switch (special) {
            case TRASH -> {
                use = "\\Trash";
                names = java.util.Set.of("trash", "deleted items", "deleted messages", "prullenbak", "verwijderde items");
                newName = "Trash";
            }
            case ARCHIVE -> {
                use = "\\Archive";
                names = java.util.Set.of("archive", "archief");
                newName = "Archive";
            }
            default -> {
                use = "\\Junk";
                names = java.util.Set.of("junk", "spam", "junk e-mail", "ongewenste e-mail");
                newName = "Junk";
            }
        }
        try {
            Folder f = findSpecialFolder(use, names);
            if (f == null && create) {
                // In the personal namespace, so "INBOX.Archive" on servers that keep folders under the inbox.
                Folder[] personal = store.getPersonalNamespaces();
                Folder parent = personal.length > 0 ? personal[0] : store.getDefaultFolder();
                f = parent.getFolder(newName);
                if (!f.exists()) {
                    f.create(Folder.HOLDS_MESSAGES);
                }
            }
            return f == null ? null : f.getFullName();
        } catch (MessagingException e) {
            throw new MailException("Couldn't find the " + newName + " folder: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Long> search(String folderName, String text) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            jakarta.mail.search.SearchTerm term = new jakarta.mail.search.OrTerm(new jakarta.mail.search.SearchTerm[]{
                    new jakarta.mail.search.SubjectTerm(text),
                    new jakarta.mail.search.FromStringTerm(text),
                    new jakarta.mail.search.RecipientStringTerm(Message.RecipientType.TO, text),
                    new jakarta.mail.search.BodyTerm(text)});
            Message[] found = folder.search(term);
            FetchProfile fp = new FetchProfile();
            fp.add(UIDFolder.FetchProfileItem.UID);
            folder.fetch(found, fp);
            List<Long> uids = new ArrayList<>(found.length);
            for (Message m : found) {
                uids.add(((UIDFolder) folder).getUID(m));
            }
            uids.sort(java.util.Comparator.reverseOrder());
            return uids.size() > 200 ? uids.subList(0, 200) : uids;
        } catch (MessagingException e) {
            throw new MailException("Couldn't search on the server: " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    @Override
    public List<MessageHeader> fetchHeaders(String folderName, List<Long> uids) throws MailException {
        if (uids.isEmpty()) {
            return List.of();
        }
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            UIDFolder uidFolder = (UIDFolder) folder;
            long[] wanted = uids.stream().mapToLong(Long::longValue).toArray();
            List<Message> found = new ArrayList<>();
            for (Message m : uidFolder.getMessagesByUID(wanted)) {
                if (m != null) {
                    found.add(m);
                }
            }
            Message[] messages = found.toArray(new Message[0]);
            FetchProfile fp = new FetchProfile();
            fp.add(FetchProfile.Item.ENVELOPE);
            fp.add(FetchProfile.Item.FLAGS);
            fp.add(FetchProfile.Item.CONTENT_INFO);
            fp.add(UIDFolder.FetchProfileItem.UID);
            fp.add("In-Reply-To");
            folder.fetch(messages, fp);
            List<MessageHeader> headers = new ArrayList<>(messages.length);
            for (Message m : messages) {
                headers.add(toHeader(uidFolder.getUID(m), m));
            }
            return headers;
        } catch (MessagingException e) {
            throw new MailException("Couldn't load the search results: " + e.getMessage(), e);
        } finally {
            closeQuietly(folder);
        }
    }

    @Override
    public java.util.Map<Long, FlagState> fetchFlags(String folderName, long fromUid) throws MailException {
        Folder folder = null;
        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            UIDFolder uidFolder = (UIDFolder) folder;
            if (folder.getMessageCount() == 0) {
                return java.util.Map.of();
            }
            Message[] messages = uidFolder.getMessagesByUID(fromUid, UIDFolder.LASTUID);
            FetchProfile fp = new FetchProfile();
            fp.add(FetchProfile.Item.FLAGS);
            fp.add(UIDFolder.FetchProfileItem.UID);
            folder.fetch(messages, fp);
            java.util.Map<Long, FlagState> flags = new java.util.HashMap<>();
            for (Message m : messages) {
                long uid = uidFolder.getUID(m);
                if (uid >= fromUid) {
                    flags.put(uid, new FlagState(m.isSet(Flags.Flag.SEEN), m.isSet(Flags.Flag.FLAGGED)));
                }
            }
            return flags;
        } catch (MessagingException e) {
            throw new MailException("Couldn't check flags in " + folderName + ": " + e.getMessage(), e);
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
                m.isMimeType("multipart/mixed"),
                Conversation.normalize(header(m, "In-Reply-To")));
    }

    private static String header(Message m, String name) throws MessagingException {
        String[] values = m.getHeader(name);
        return values == null || values.length == 0 ? null : values[0];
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
