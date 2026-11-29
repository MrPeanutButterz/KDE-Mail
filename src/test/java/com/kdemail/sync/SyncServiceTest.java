package com.kdemail.sync;

import com.kdemail.mail.FolderSnapshot;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MessageHeader;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncServiceTest {

    private static final String ACCOUNT = "charlie@example.com";

    private MailRepository repo;
    private FakeServer server;
    private SyncService sync;

    @BeforeEach
    void setUp() throws Exception {
        repo = MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        server = new FakeServer();
        sync = new SyncService(ACCOUNT, server, repo);
    }

    @AfterEach
    void tearDown() throws Exception {
        repo.close();
    }

    @Test
    void firstSyncStoresEverythingAndRemembersHighestUid() throws Exception {
        server.folder("INBOX", 7, msg(1, 1), msg(2, 2), msg(5, 3));

        SyncReport report = sync.syncAll();

        assertEquals(3, report.totalNew());
        FolderState inbox = repo.findFolder(ACCOUNT, "INBOX");
        assertEquals(7, inbox.uidValidity());
        assertEquals(5, inbox.highestUid());
        assertEquals(3, repo.countMessages(inbox.id()));
    }

    @Test
    void secondSyncOnlyAsksForNewerUids() throws Exception {
        server.folder("INBOX", 7, msg(1, 1), msg(2, 2));
        sync.syncAll();

        server.add("INBOX", msg(3, 3));
        SyncReport report = sync.syncAll();

        assertEquals(1, report.totalNew());
        assertEquals(2L, (long) server.lastUidAsked.get("INBOX"));
        assertEquals(3, repo.findFolder(ACCOUNT, "INBOX").highestUid());
    }

    @Test
    void changedUidValidityDropsTheCachedFolder() throws Exception {
        server.folder("INBOX", 7, msg(1, 1), msg(2, 2), msg(3, 3));
        sync.syncAll();

        server.folder("INBOX", 8, msg(1, 10));
        SyncReport report = sync.syncAll();

        assertTrue(report.folders().get(0).wasReset());
        FolderState inbox = repo.findFolder(ACCOUNT, "INBOX");
        assertEquals(8, inbox.uidValidity());
        assertEquals(1, repo.countMessages(inbox.id()));
    }

    @Test
    void latestIsNewestFirst() throws Exception {
        server.folder("INBOX", 1, msg(1, 1), msg(2, 3), msg(3, 2));
        sync.syncAll();

        List<CachedMessage> list = repo.latest(repo.findFolder(ACCOUNT, "INBOX").id(), 10);

        assertEquals(List.of(2L, 3L, 1L), list.stream().map(CachedMessage::uid).toList());
    }

    @Test
    void oneFailingFolderDoesNotStopTheOthers() throws Exception {
        server.folder("INBOX", 1, msg(1, 1));
        server.folder("Broken", 1);
        server.failing.add("Broken");

        SyncReport report = sync.syncAll();

        assertEquals(1, report.failures().size());
        assertEquals("Broken", report.failures().get(0).folder());
        assertNotNull(repo.findFolder(ACCOUNT, "INBOX"));
        assertFalse(report.failures().get(0).error().isBlank());
    }

    private static MessageHeader msg(long uid, int hour) {
        return new MessageHeader(uid, "<" + uid + "@example.com>", "Subject " + uid, "a@example.com",
                ACCOUNT, OffsetDateTime.of(2026, 11, 28, hour, 0, 0, 0, ZoneOffset.UTC),
                100, false, false, false, false, null);
    }

    /** In-memory stand-in for an IMAP server. */
    private static final class FakeServer implements MailSource {
        final Map<String, Long> uidValidity = new HashMap<>();
        final Map<String, List<MessageHeader>> messages = new HashMap<>();
        final Map<String, Long> lastUidAsked = new HashMap<>();
        final List<String> failing = new ArrayList<>();

        void folder(String name, long validity, MessageHeader... msgs) {
            uidValidity.put(name, validity);
            messages.put(name, new ArrayList<>(List.of(msgs)));
        }

        void add(String name, MessageHeader m) {
            messages.get(name).add(m);
        }

        @Override
        public void connect() {
        }

        @Override
        public List<String> listFolders() {
            return new ArrayList<>(messages.keySet());
        }

        @Override
        public FolderSnapshot fetchNewHeaders(String folder, long knownUidValidity, long lastUid)
                throws MailException {
            if (failing.contains(folder)) {
                throw new MailException("server said no", null);
            }
            lastUidAsked.put(folder, lastUid);
            long validity = uidValidity.get(folder);
            boolean changed = knownUidValidity != 0 && knownUidValidity != validity;
            long from = changed ? 0 : lastUid;
            List<MessageHeader> fresh = messages.get(folder).stream().filter(m -> m.uid() > from).toList();
            return new FolderSnapshot(validity, changed, fresh, 0);
        }

        @Override
        public byte[] fetchRaw(String folder, long uid) {
            return new byte[0];
        }

        @Override
        public String appendToSent(byte[] raw) {
            return null;
        }

        @Override
        public void close() {
        }
    }
}
