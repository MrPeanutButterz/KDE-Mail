package com.kdemail.app;

import com.kdemail.mail.FolderSnapshot;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MessageHeader;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrganizeTest {

    private static final String ME = "me@example.nl";

    @Test
    void readAndStarChangeTheCacheCountsAndServer(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        server.add(1, "Invoice", false, false);
        server.add(2, "Lunch", false, false);
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();
            FolderState inbox = inbox(service);

            service.setSeen(inbox, 1, true).get();
            service.setFlagged(inbox, 2, true).get();

            assertEquals(1, inbox(service).unreadCount());
            assertTrue(cached(service, 1).seen());
            assertTrue(cached(service, 2).flagged());
            assertEquals(List.of("INBOX:1:SEEN:true", "INBOX:2:FLAGGED:true"), server.flagChanges);
        }
    }

    @Test
    void archiveAndTrashMoveOnTheServerAndLeaveTheCache(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        server.add(1, "Old newsletter", true, false);
        server.add(2, "Spam-ish", true, false);
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();
            FolderState inbox = inbox(service);

            assertEquals("Archive", service.archive(inbox, 1).get());
            assertEquals("Trash", service.trash(inbox, 2).get());

            assertEquals(List.of("INBOX:1->Archive", "INBOX:2->Trash"), server.moves);
            assertTrue(service.messages(inbox.id()).get().isEmpty());
        }
    }

    @Test
    void changesMadeElsewhereShowUpAfterTheNextSync(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        server.add(1, "A", false, false);
        server.add(2, "B", false, false);
        server.add(3, "C", false, false);
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();

            server.flags.put(1L, new MailSource.FlagState(true, true)); // read and starred on the phone
            server.flags.remove(2L);                                    // deleted in webmail
            service.sync().get();

            List<CachedMessage> msgs = service.messages(inbox(service).id()).get();
            assertEquals(List.of(3L, 1L), msgs.stream().map(CachedMessage::uid).toList());
            assertTrue(cached(service, 1).seen());
            assertTrue(cached(service, 1).flagged());
        }
    }

    @Test
    void searchFindsCachedMailAndFetchesOlderServerHits(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        server.add(5, "Quarterly invoice", true, false);
        server.add(6, "Lunch on Friday", true, false);
        server.older.add(header(2, "Invoice from 2024", true, false)); // not cached: older than the first sync
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();
            FolderState inbox = inbox(service);

            List<CachedMessage> local = service.searchLocal(inbox, "INVOICE").get();
            assertEquals(List.of(5L), local.stream().map(CachedMessage::uid).toList());

            List<CachedMessage> remote = service.searchServer(inbox, "invoice").get();
            assertEquals(List.of(5L, 2L), remote.stream().map(CachedMessage::uid).toList());
            assertEquals(6L, inbox(service).highestUid()); // older hits don't disturb the sync state
        }
    }

    @Test
    void searchTreatsPercentAndUnderscoreLiterally(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        server.add(1, "50% off", true, false);
        server.add(2, "500 off", true, false);
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();

            assertEquals(List.of(1L), service.searchLocal(inbox(service), "50%").get().stream()
                    .map(CachedMessage::uid).toList());
            assertFalse(service.searchLocal(inbox(service), "_").get().stream().anyMatch(m -> m.uid() == 2));
        }
    }

    private static MailRepository repo() throws Exception {
        return MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private static MailService service(MailSource source, MailRepository repo, Path dir) {
        return new MailService(ME, source, repo, new MessageCache(dir), raw -> { }, d -> new byte[0]);
    }

    private static FolderState inbox(MailService service) throws Exception {
        return service.folders().get().stream().filter(f -> f.fullName().equals("INBOX")).findFirst().orElseThrow();
    }

    private static CachedMessage cached(MailService service, long uid) throws Exception {
        return service.messages(inbox(service).id()).get().stream().filter(m -> m.uid() == uid).findFirst().orElseThrow();
    }

    private static MessageHeader header(long uid, String subject, boolean seen, boolean flagged) {
        return new MessageHeader(uid, "<" + uid + "@x>", subject, "shop@example.nl", ME,
                OffsetDateTime.of(2026, 11, (int) Math.min(28, uid), 12, 0, 0, 0, ZoneOffset.UTC),
                100, seen, flagged, false, false, null);
    }

    /** An inbox on a fake server, with Archive and Trash. */
    private static final class FakeServer implements MailSource {
        final List<MessageHeader> inbox = new ArrayList<>();
        final List<MessageHeader> older = new ArrayList<>();
        final Map<Long, FlagState> flags = new HashMap<>();
        final List<String> flagChanges = new CopyOnWriteArrayList<>();
        final List<String> moves = new CopyOnWriteArrayList<>();

        void add(long uid, String subject, boolean seen, boolean flagged) {
            inbox.add(header(uid, subject, seen, flagged));
            flags.put(uid, new FlagState(seen, flagged));
        }

        @Override
        public void connect() {
        }

        @Override
        public List<String> listFolders() {
            return List.of("INBOX");
        }

        @Override
        public FolderSnapshot fetchNewHeaders(String folder, long knownUidValidity, long lastUid) {
            int unread = (int) flags.values().stream().filter(f -> !f.seen()).count();
            return new FolderSnapshot(1, false, inbox.stream().filter(m -> m.uid() > lastUid).toList(), unread);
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
        public void setFlag(String folder, long uid, Flag flag, boolean value) {
            flagChanges.add(folder + ":" + uid + ":" + flag + ":" + value);
        }

        @Override
        public void move(String folder, long uid, String target) {
            moves.add(folder + ":" + uid + "->" + target);
        }

        @Override
        public String specialFolder(Special special, boolean create) {
            return special == Special.ARCHIVE ? "Archive" : special == Special.TRASH ? "Trash" : null;
        }

        @Override
        public List<Long> search(String folder, String text) {
            List<Long> hits = new ArrayList<>();
            for (MessageHeader m : inbox) {
                if (m.subject().toLowerCase().contains(text)) {
                    hits.add(m.uid());
                }
            }
            for (MessageHeader m : older) {
                if (m.subject().toLowerCase().contains(text)) {
                    hits.add(m.uid());
                }
            }
            return hits;
        }

        @Override
        public List<MessageHeader> fetchHeaders(String folder, List<Long> uids) {
            return older.stream().filter(m -> uids.contains(m.uid())).toList();
        }

        @Override
        public Map<Long, FlagState> fetchFlags(String folder, long fromUid) {
            Map<Long, FlagState> out = new HashMap<>();
            flags.forEach((uid, f) -> {
                if (uid >= fromUid) {
                    out.put(uid, f);
                }
            });
            return out;
        }

        @Override
        public void close() {
        }
    }
}
