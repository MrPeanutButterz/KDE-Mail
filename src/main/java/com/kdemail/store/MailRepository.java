package com.kdemail.store;

import com.kdemail.config.Mailbox;
import com.kdemail.mail.Conversation;
import com.kdemail.mail.Draft;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MessageHeader;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.ThreadMessage;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Local cache in an embedded H2 database. The server stays the source of truth:
 * deleting the database file only means the next start does a fresh sync.
 *
 * <p>Methods are synchronized because the single JDBC connection is shared.
 */
public final class MailRepository implements AutoCloseable {

    private final Connection conn;

    private MailRepository(Connection conn) throws SQLException {
        this.conn = conn;
        createSchema();
    }

    /** File database at {@code ~/.kdemail/mail.mv.db}. */
    public static MailRepository openDefault() throws SQLException {
        Path base = Path.of(System.getProperty("user.home"), ".kdemail", "mail");
        return open("jdbc:h2:" + base.toAbsolutePath());
    }

    /** Any H2 URL, e.g. {@code jdbc:h2:mem:test;DB_CLOSE_DELAY=-1} in tests. */
    public static MailRepository open(String jdbcUrl) throws SQLException {
        return new MailRepository(DriverManager.getConnection(jdbcUrl, "sa", ""));
    }

    private void createSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS folder (
                        id            BIGINT AUTO_INCREMENT PRIMARY KEY,
                        account_email VARCHAR(320) NOT NULL,
                        full_name     VARCHAR(1024) NOT NULL,
                        uid_validity  BIGINT NOT NULL DEFAULT 0,
                        highest_uid   BIGINT NOT NULL DEFAULT 0,
                        unread_count  INT NOT NULL DEFAULT 0,
                        CONSTRAINT uq_folder UNIQUE (account_email, full_name)
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS message (
                        id              BIGINT AUTO_INCREMENT PRIMARY KEY,
                        folder_id       BIGINT NOT NULL REFERENCES folder(id) ON DELETE CASCADE,
                        uid             BIGINT NOT NULL,
                        message_id      VARCHAR(1000),
                        subject         VARCHAR,
                        from_addr       VARCHAR,
                        to_addrs        VARCHAR,
                        sent_at         TIMESTAMP WITH TIME ZONE,
                        size_bytes      INT NOT NULL DEFAULT 0,
                        seen            BOOLEAN NOT NULL DEFAULT FALSE,
                        flagged         BOOLEAN NOT NULL DEFAULT FALSE,
                        answered        BOOLEAN NOT NULL DEFAULT FALSE,
                        has_attachments BOOLEAN NOT NULL DEFAULT FALSE,
                        in_reply_to     VARCHAR(1000),
                        CONSTRAINT uq_message UNIQUE (folder_id, uid)
                    )""");
            ensureInReplyTo();
            st.execute("CREATE INDEX IF NOT EXISTS idx_message_folder_date ON message(folder_id, sent_at)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_message_id ON message(message_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_message_reply ON message(in_reply_to)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS trusted_sender (
                        account_email VARCHAR(320) NOT NULL,
                        address       VARCHAR(320) NOT NULL,
                        CONSTRAINT pk_trusted_sender PRIMARY KEY (account_email, address)
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS outbox (
                        id            BIGINT AUTO_INCREMENT PRIMARY KEY,
                        account_email VARCHAR(320) NOT NULL,
                        subject       VARCHAR,
                        raw           BLOB NOT NULL,
                        attempts      INT NOT NULL DEFAULT 1,
                        last_error    VARCHAR,
                        created_at    TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS mailbox (
                        email        VARCHAR(320) PRIMARY KEY,
                        display_name VARCHAR(200),
                        username     VARCHAR(320) NOT NULL,
                        imap_host    VARCHAR(255) NOT NULL,
                        imap_port    INT NOT NULL,
                        smtp_host    VARCHAR(255) NOT NULL,
                        smtp_port    INT NOT NULL,
                        added_at     TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS draft (
                        id                BIGINT AUTO_INCREMENT PRIMARY KEY,
                        account_email     VARCHAR(320) NOT NULL,
                        to_addrs          VARCHAR,
                        cc_addrs          VARCHAR,
                        subject           VARCHAR,
                        body              VARCHAR,
                        in_reply_to       VARCHAR(1000),
                        refs              VARCHAR,
                        server_message_id VARCHAR(1000),
                        updated_at        TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS draft_attachment (
                        draft_id  BIGINT NOT NULL REFERENCES draft(id) ON DELETE CASCADE,
                        pos       INT NOT NULL,
                        file_name VARCHAR,
                        mime_type VARCHAR(255),
                        data      BLOB NOT NULL
                    )""");
        }
    }

    /** Returns the folder's cached sync state, creating an empty row the first time. */
    public synchronized FolderState ensureFolder(String accountEmail, String fullName) throws SQLException {
        FolderState existing = findFolder(accountEmail, fullName);
        if (existing != null) {
            return existing;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO folder (account_email, full_name) VALUES (?, ?)")) {
            ps.setString(1, accountEmail);
            ps.setString(2, fullName);
            ps.executeUpdate();
        }
        return findFolder(accountEmail, fullName);
    }

    public synchronized FolderState findFolder(String accountEmail, String fullName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, full_name, uid_validity, highest_uid, unread_count
                FROM folder WHERE account_email = ? AND full_name = ?""")) {
            ps.setString(1, accountEmail);
            ps.setString(2, fullName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? folderState(rs) : null;
            }
        }
    }

    public synchronized List<FolderState> listFolders(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, full_name, uid_validity, highest_uid, unread_count
                FROM folder WHERE account_email = ? ORDER BY full_name""")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                List<FolderState> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(folderState(rs));
                }
                return out;
            }
        }
    }

    /**
     * Stores one folder's sync result in a single transaction. When {@code reset} is true
     * (UIDVALIDITY changed on the server) all cached messages for the folder are dropped first.
     */
    public synchronized void applySync(long folderId, long uidValidity, boolean reset,
                                       List<MessageHeader> messages, int unreadCount) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            if (reset) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM message WHERE folder_id = ?")) {
                    ps.setLong(1, folderId);
                    ps.executeUpdate();
                }
            }
            if (!messages.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        MERGE INTO message (folder_id, uid, message_id, subject, from_addr, to_addrs,
                                            sent_at, size_bytes, seen, flagged, answered, has_attachments, in_reply_to)
                        KEY (folder_id, uid)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
                    for (MessageHeader m : messages) {
                        ps.setLong(1, folderId);
                        ps.setLong(2, m.uid());
                        ps.setString(3, m.messageId());
                        ps.setString(4, m.subject());
                        ps.setString(5, m.from());
                        ps.setString(6, m.to());
                        if (m.sentAt() == null) {
                            ps.setNull(7, Types.TIMESTAMP_WITH_TIMEZONE);
                        } else {
                            ps.setObject(7, m.sentAt());
                        }
                        ps.setInt(8, m.sizeBytes());
                        ps.setBoolean(9, m.seen());
                        ps.setBoolean(10, m.flagged());
                        ps.setBoolean(11, m.answered());
                        ps.setBoolean(12, m.hasAttachments());
                        ps.setString(13, m.inReplyTo());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE folder SET uid_validity = ?, unread_count = ?,
                        highest_uid = COALESCE((SELECT MAX(uid) FROM message WHERE folder_id = ?), 0)
                    WHERE id = ?""")) {
                ps.setLong(1, uidValidity);
                ps.setInt(2, unreadCount);
                ps.setLong(3, folderId);
                ps.setLong(4, folderId);
                ps.executeUpdate();
            }
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    /** Newest messages first, for the message list. */
    public synchronized List<CachedMessage> latest(long folderId, int limit) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT uid, subject, from_addr, to_addrs, sent_at, seen, flagged, has_attachments
                FROM message WHERE folder_id = ?
                ORDER BY sent_at DESC NULLS LAST, uid DESC
                LIMIT ?""")) {
            ps.setLong(1, folderId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                List<CachedMessage> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new CachedMessage(
                            rs.getLong("uid"),
                            rs.getString("subject"),
                            rs.getString("from_addr"),
                            rs.getString("to_addrs"),
                            rs.getObject("sent_at", OffsetDateTime.class),
                            rs.getBoolean("seen"),
                            rs.getBoolean("flagged"),
                            rs.getBoolean("has_attachments")));
                }
                return out;
            }
        }
    }

    /** One cached message, or null. */
    public synchronized CachedMessage message(long folderId, long uid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT uid, subject, from_addr, to_addrs, sent_at, seen, flagged, has_attachments
                FROM message WHERE folder_id = ? AND uid = ?""")) {
            ps.setLong(1, folderId);
            ps.setLong(2, uid);
            try (ResultSet rs = ps.executeQuery()) {
                List<CachedMessage> rows = cachedMessages(rs);
                return rows.isEmpty() ? null : rows.get(0);
            }
        }
    }

    /** Fills In-Reply-To once the message body has been read, when sync did not store it. */
    public synchronized void rememberReply(long folderId, long uid, String inReplyTo) throws SQLException {
        if (inReplyTo == null || inReplyTo.isBlank()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE message SET in_reply_to = ? WHERE folder_id = ? AND uid = ? AND in_reply_to IS NULL""")) {
            ps.setString(1, inReplyTo);
            ps.setLong(2, folderId);
            ps.setLong(3, uid);
            ps.executeUpdate();
        }
    }

    /**
     * The conversation around one message: the message itself, what it replies to, and
     * replies to those, in every folder of this mailbox. Newest first.
     */
    public synchronized List<ThreadMessage> conversation(String accountEmail, long folderId, long uid,
                                                         String messageId, String references) throws SQLException {
        LinkedHashSet<String> seeds = new LinkedHashSet<>();
        if (messageId != null) {
            seeds.add(messageId);
        }
        if (references != null) {
            seeds.add(references);
        }
        ThreadMessage self = threadMessage(folderId, uid);
        if (self != null) {
            if (self.messageId() != null) {
                seeds.add(self.messageId());
            }
            if (self.inReplyTo() != null) {
                seeds.add(self.inReplyTo());
            }
        }
        return Conversation.collect(seeds, ids -> {
            try {
                return findRelated(accountEmail, ids);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private ThreadMessage threadMessage(long folderId, long uid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(THREAD_SELECT + " WHERE m.folder_id = ? AND m.uid = ?")) {
            ps.setLong(1, folderId);
            ps.setLong(2, uid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? threadRow(rs) : null;
            }
        }
    }

    private List<ThreadMessage> findRelated(String accountEmail, Collection<String> ids) throws SQLException {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> wanted = ids.stream().limit(80).toList();
        String marks = String.join(",", java.util.Collections.nCopies(wanted.size(), "?"));
        String sql = THREAD_SELECT + " WHERE f.account_email = ? AND (LOWER(m.message_id) IN ("
                + marks + ") OR LOWER(m.in_reply_to) IN (" + marks + "))";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            ps.setString(i++, accountEmail);
            for (String id : wanted) {
                ps.setString(i++, id);
            }
            for (String id : wanted) {
                ps.setString(i++, id);
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<ThreadMessage> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(threadRow(rs));
                }
                return out;
            }
        }
    }

    private static final String THREAD_SELECT = """
            SELECT f.id AS folder_id, f.full_name, f.uid_validity, m.uid, m.message_id, m.in_reply_to,
                   m.from_addr, m.subject, m.sent_at
            FROM message m JOIN folder f ON f.id = m.folder_id""";

    private static ThreadMessage threadRow(ResultSet rs) throws SQLException {
        return new ThreadMessage(
                rs.getLong("folder_id"),
                rs.getString("full_name"),
                rs.getLong("uid_validity"),
                rs.getLong("uid"),
                rs.getString("message_id"),
                rs.getString("in_reply_to"),
                rs.getString("from_addr"),
                rs.getString("subject"),
                rs.getObject("sent_at", OffsetDateTime.class));
    }

    /** Adds {@code in_reply_to} on a database created before conversations were stored. */
    private void ensureInReplyTo() throws SQLException {
        try (Statement probe = conn.createStatement();
             ResultSet rs = probe.executeQuery("SELECT in_reply_to FROM message WHERE 1 = 0")) {
            rs.next();
        } catch (SQLException missing) {
            try (Statement alter = conn.createStatement()) {
                alter.execute("ALTER TABLE message ADD COLUMN in_reply_to VARCHAR(1000)");
            }
        }
    }

    /** Senders whose remote images are always shown ("Always show images from …"). */
    public synchronized boolean isTrustedSender(String accountEmail, String address) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM trusted_sender WHERE account_email = ? AND address = ?")) {
            ps.setString(1, accountEmail);
            ps.setString(2, address.toLowerCase(java.util.Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public synchronized void trustSender(String accountEmail, String address) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "MERGE INTO trusted_sender (account_email, address) KEY (account_email, address) VALUES (?, ?)")) {
            ps.setString(1, accountEmail);
            ps.setString(2, address.toLowerCase(java.util.Locale.ROOT));
            ps.executeUpdate();
        }
    }

    // ---- organising: flags, moves, search ---------------------------------------------------

    public synchronized void setSeen(long folderId, long uid, boolean seen) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE message SET seen = ? WHERE folder_id = ? AND uid = ? AND seen <> ?""")) {
            ps.setBoolean(1, seen);
            ps.setLong(2, folderId);
            ps.setLong(3, uid);
            ps.setBoolean(4, seen);
            if (ps.executeUpdate() > 0) {
                adjustUnread(folderId, seen ? -1 : 1);
            }
        }
    }

    public synchronized void setFlagged(long folderId, long uid, boolean flagged) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE message SET flagged = ? WHERE folder_id = ? AND uid = ?")) {
            ps.setBoolean(1, flagged);
            ps.setLong(2, folderId);
            ps.setLong(3, uid);
            ps.executeUpdate();
        }
    }

    /** Removes a message from the cache (moved or deleted); its folder's unread count follows. */
    public synchronized void deleteMessage(long folderId, long uid) throws SQLException {
        boolean unread;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT seen FROM message WHERE folder_id = ? AND uid = ?")) {
            ps.setLong(1, folderId);
            ps.setLong(2, uid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                unread = !rs.getBoolean(1);
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM message WHERE folder_id = ? AND uid = ?")) {
            ps.setLong(1, folderId);
            ps.setLong(2, uid);
            ps.executeUpdate();
        }
        if (unread) {
            adjustUnread(folderId, -1);
        }
    }

    private void adjustUnread(long folderId, int delta) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE folder SET unread_count = GREATEST(0, unread_count + ?) WHERE id = ?")) {
            ps.setInt(1, delta);
            ps.setLong(2, folderId);
            ps.executeUpdate();
        }
    }

    /** Lowest UID in the cache for a folder, or 0 when it's empty. */
    public synchronized long minCachedUid(long folderId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(MIN(uid), 0) FROM message WHERE folder_id = ?")) {
            ps.setLong(1, folderId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * Applies the server's current flags to cached messages from {@code fromUid} up and drops
     * cached messages that are no longer on the server. One transaction.
     */
    public synchronized void reconcile(long folderId, long fromUid, java.util.Map<Long, MailSource.FlagState> server)
            throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            List<Long> gone = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT uid FROM message WHERE folder_id = ? AND uid >= ?")) {
                ps.setLong(1, folderId);
                ps.setLong(2, fromUid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (!server.containsKey(rs.getLong(1))) {
                            gone.add(rs.getLong(1));
                        }
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM message WHERE folder_id = ? AND uid = ?")) {
                for (long uid : gone) {
                    ps.setLong(1, folderId);
                    ps.setLong(2, uid);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE message SET seen = ?, flagged = ? WHERE folder_id = ? AND uid = ? AND (seen <> ? OR flagged <> ?)")) {
                for (java.util.Map.Entry<Long, MailSource.FlagState> e : server.entrySet()) {
                    ps.setBoolean(1, e.getValue().seen());
                    ps.setBoolean(2, e.getValue().flagged());
                    ps.setLong(3, folderId);
                    ps.setLong(4, e.getKey());
                    ps.setBoolean(5, e.getValue().seen());
                    ps.setBoolean(6, e.getValue().flagged());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    /**
     * Cached messages in a folder whose subject, sender or recipients contain the text
     * (case-insensitive), newest first.
     */
    public synchronized List<CachedMessage> search(long folderId, String text, int limit) throws SQLException {
        String like = "%" + text.toLowerCase(java.util.Locale.ROOT).replace("\\", "\\\\")
                .replace("%", "\\%").replace("_", "\\_") + "%";
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT uid, subject, from_addr, to_addrs, sent_at, seen, flagged, has_attachments
                FROM message WHERE folder_id = ?
                  AND (LOWER(subject) LIKE ? ESCAPE '\\' OR LOWER(from_addr) LIKE ? ESCAPE '\\'
                       OR LOWER(to_addrs) LIKE ? ESCAPE '\\')
                ORDER BY sent_at DESC NULLS LAST, uid DESC
                LIMIT ?""")) {
            ps.setLong(1, folderId);
            ps.setString(2, like);
            ps.setString(3, like);
            ps.setString(4, like);
            ps.setInt(5, limit);
            try (ResultSet rs = ps.executeQuery()) {
                return cachedMessages(rs);
            }
        }
    }

    /** These messages from the cache (e.g. server search results), newest first. */
    public synchronized List<CachedMessage> messagesByUid(long folderId, List<Long> uids) throws SQLException {
        if (uids.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", java.util.Collections.nCopies(uids.size(), "?"));
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT uid, subject, from_addr, to_addrs, sent_at, seen, flagged, has_attachments FROM message "
                        + "WHERE folder_id = ? AND uid IN (" + marks + ") ORDER BY sent_at DESC NULLS LAST, uid DESC")) {
            ps.setLong(1, folderId);
            for (int i = 0; i < uids.size(); i++) {
                ps.setLong(i + 2, uids.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                return cachedMessages(rs);
            }
        }
    }

    /** Adds older messages (from a server search) without touching the folder's sync state. */
    public synchronized void addOlderMessages(long folderId, List<MessageHeader> messages) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                MERGE INTO message (folder_id, uid, message_id, subject, from_addr, to_addrs,
                                    sent_at, size_bytes, seen, flagged, answered, has_attachments, in_reply_to)
                KEY (folder_id, uid)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
            for (MessageHeader m : messages) {
                ps.setLong(1, folderId);
                ps.setLong(2, m.uid());
                ps.setString(3, m.messageId());
                ps.setString(4, m.subject());
                ps.setString(5, m.from());
                ps.setString(6, m.to());
                if (m.sentAt() == null) {
                    ps.setNull(7, Types.TIMESTAMP_WITH_TIMEZONE);
                } else {
                    ps.setObject(7, m.sentAt());
                }
                ps.setInt(8, m.sizeBytes());
                ps.setBoolean(9, m.seen());
                ps.setBoolean(10, m.flagged());
                ps.setBoolean(11, m.answered());
                ps.setBoolean(12, m.hasAttachments());
                ps.setString(13, m.inReplyTo());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static List<CachedMessage> cachedMessages(ResultSet rs) throws SQLException {
        List<CachedMessage> out = new ArrayList<>();
        while (rs.next()) {
            out.add(new CachedMessage(
                    rs.getLong("uid"),
                    rs.getString("subject"),
                    rs.getString("from_addr"),
                    rs.getString("to_addrs"),
                    rs.getObject("sent_at", OffsetDateTime.class),
                    rs.getBoolean("seen"),
                    rs.getBoolean("flagged"),
                    rs.getBoolean("has_attachments")));
        }
        return out;
    }

    // ---- mailboxes --------------------------------------------------------------------------

    /** In the order they were added. */
    public synchronized List<Mailbox> mailboxes() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("""
                     SELECT email, display_name, username, imap_host, imap_port, smtp_host, smtp_port
                     FROM mailbox ORDER BY added_at, email""")) {
            List<Mailbox> out = new ArrayList<>();
            while (rs.next()) {
                out.add(new Mailbox(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6), rs.getInt(7)));
            }
            return out;
        }
    }

    /** Adds the mailbox, or updates it when the address is already there. */
    public synchronized void saveMailbox(Mailbox m) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                MERGE INTO mailbox (email, display_name, username, imap_host, imap_port, smtp_host, smtp_port)
                KEY (email) VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
            ps.setString(1, m.email());
            ps.setString(2, m.displayName());
            ps.setString(3, m.username());
            ps.setString(4, m.imapHost());
            ps.setInt(5, m.imapPort());
            ps.setString(6, m.smtpHost());
            ps.setInt(7, m.smtpPort());
            ps.executeUpdate();
        }
    }

    /**
     * Removes a mailbox and everything cached for it here (folders, messages, drafts,
     * outbox, trusted senders). Nothing on the server is touched.
     */
    public synchronized void deleteMailbox(String email) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            for (String sql : List.of(
                    "DELETE FROM folder WHERE account_email = ?", // messages go with it (ON DELETE CASCADE)
                    "DELETE FROM draft WHERE account_email = ?",
                    "DELETE FROM outbox WHERE account_email = ?",
                    "DELETE FROM trusted_sender WHERE account_email = ?",
                    "DELETE FROM mailbox WHERE email = ?")) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, email);
                    ps.executeUpdate();
                }
            }
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    /** Folder ids of a mailbox, so its downloaded .eml files can be removed too. */
    public synchronized List<Long> folderIds(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM folder WHERE account_email = ?")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
                return out;
            }
        }
    }

    // ---- drafts -----------------------------------------------------------------------------

    /**
     * Saves a draft with its attachments in one transaction.
     *
     * @param id the draft to overwrite, or null for a new one
     * @return the draft's id
     */
    public synchronized long saveDraft(Long id, String accountEmail, Draft d) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            long draftId;
            if (id == null) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO draft (account_email, to_addrs, cc_addrs, subject, body, in_reply_to, refs)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""", Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, accountEmail);
                    fillDraft(ps, 2, d);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        draftId = keys.getLong(1);
                    }
                }
            } else {
                draftId = id;
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE draft SET to_addrs = ?, cc_addrs = ?, subject = ?, body = ?, in_reply_to = ?,
                            refs = ?, updated_at = CURRENT_TIMESTAMP
                        WHERE id = ?""")) {
                    fillDraft(ps, 1, d);
                    ps.setLong(7, draftId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM draft_attachment WHERE draft_id = ?")) {
                    ps.setLong(1, draftId);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO draft_attachment (draft_id, pos, file_name, mime_type, data) VALUES (?, ?, ?, ?, ?)")) {
                int pos = 0;
                for (ParsedMessage.Attachment a : d.attachments()) {
                    ps.setLong(1, draftId);
                    ps.setInt(2, pos++);
                    ps.setString(3, a.fileName());
                    ps.setString(4, a.mimeType());
                    ps.setBytes(5, a.data());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            conn.commit();
            return draftId;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    private static void fillDraft(PreparedStatement ps, int first, Draft d) throws SQLException {
        ps.setString(first, d.to());
        ps.setString(first + 1, d.cc());
        ps.setString(first + 2, d.subject());
        ps.setString(first + 3, d.body());
        ps.setString(first + 4, d.inReplyTo());
        ps.setString(first + 5, d.references());
    }

    /** The draft, or null when it no longer exists. */
    public synchronized Draft loadDraft(long id) throws SQLException {
        Draft base;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT to_addrs, cc_addrs, subject, body, in_reply_to, refs FROM draft WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                base = new Draft(nz(rs.getString(1)), nz(rs.getString(2)), nz(rs.getString(3)), nz(rs.getString(4)),
                        List.of(), rs.getString(5), rs.getString(6));
            }
        }
        List<ParsedMessage.Attachment> attachments = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT file_name, mime_type, data FROM draft_attachment WHERE draft_id = ? ORDER BY pos")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    attachments.add(new ParsedMessage.Attachment(rs.getString(1), rs.getString(2), rs.getBytes(3)));
                }
            }
        }
        return new Draft(base.to(), base.cc(), base.subject(), base.body(), List.copyOf(attachments),
                base.inReplyTo(), base.references());
    }

    /** Newest first, for the Drafts list. */
    public synchronized List<DraftSummary> listDrafts(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, to_addrs, subject, updated_at FROM draft
                WHERE account_email = ? ORDER BY updated_at DESC, id DESC""")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                List<DraftSummary> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new DraftSummary(rs.getLong(1), nz(rs.getString(2)), nz(rs.getString(3)),
                            rs.getObject(4, OffsetDateTime.class)));
                }
                return out;
            }
        }
    }

    public synchronized void deleteDraft(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM draft WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    /** Message-ID of the copy in the server's Drafts folder, or null. */
    public synchronized String draftServerId(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT server_message_id FROM draft WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public synchronized void setDraftServerId(long id, String messageId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE draft SET server_message_id = ? WHERE id = ?")) {
            ps.setString(1, messageId);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    /** A local draft that already belongs to this server copy (opened before), or null. */
    public synchronized Long findDraftByServerId(String accountEmail, String messageId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id FROM draft WHERE account_email = ? AND server_message_id = ?")) {
            ps.setString(1, accountEmail);
            ps.setString(2, messageId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    public synchronized int draftCount(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM draft WHERE account_email = ?")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ---- outbox: messages that couldn't be sent yet ---------------------------------------

    public synchronized void addToOutbox(String accountEmail, String subject, byte[] raw, String error)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO outbox (account_email, subject, raw, last_error) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, accountEmail);
            ps.setString(2, subject);
            ps.setBytes(3, raw);
            ps.setString(4, error);
            ps.executeUpdate();
        }
    }

    /** Oldest first, so messages go out in the order they were written. */
    public synchronized List<OutboxItem> outbox(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, subject, raw, attempts, last_error FROM outbox
                WHERE account_email = ? ORDER BY id""")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                List<OutboxItem> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new OutboxItem(rs.getLong("id"), rs.getString("subject"), rs.getBytes("raw"),
                            rs.getInt("attempts"), rs.getString("last_error")));
                }
                return out;
            }
        }
    }

    public synchronized void outboxAttemptFailed(long id, String error) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE outbox SET attempts = attempts + 1, last_error = ? WHERE id = ?")) {
            ps.setString(1, error);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    public synchronized void removeFromOutbox(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM outbox WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    public synchronized int outboxCount(String accountEmail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM outbox WHERE account_email = ?")) {
            ps.setString(1, accountEmail);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    public synchronized int countMessages(long folderId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM message WHERE folder_id = ?")) {
            ps.setLong(1, folderId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static FolderState folderState(ResultSet rs) throws SQLException {
        return new FolderState(
                rs.getLong("id"),
                rs.getString("full_name"),
                rs.getLong("uid_validity"),
                rs.getLong("highest_uid"),
                rs.getInt("unread_count"));
    }

    @Override
    public synchronized void close() throws SQLException {
        conn.close();
    }
}
