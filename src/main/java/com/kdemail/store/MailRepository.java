package com.kdemail.store;

import com.kdemail.mail.MessageHeader;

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
                        CONSTRAINT uq_message UNIQUE (folder_id, uid)
                    )""");
            st.execute("CREATE INDEX IF NOT EXISTS idx_message_folder_date ON message(folder_id, sent_at)");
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
                                            sent_at, size_bytes, seen, flagged, answered, has_attachments)
                        KEY (folder_id, uid)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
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
