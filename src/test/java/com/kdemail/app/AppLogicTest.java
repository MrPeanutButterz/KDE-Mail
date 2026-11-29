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

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppLogicTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);

    @Test
    void groupsUnreadThenReadKeepingDateOrder() {
        CachedMessage unreadNew = msg(5, TODAY, false);
        CachedMessage readNew = msg(4, TODAY, true);
        CachedMessage unreadOld = msg(3, TODAY.minusDays(3), false);
        CachedMessage readOld = msg(1, TODAY.minusDays(40), true);

        List<DateGroups.Row> rows = DateGroups.group(List.of(unreadNew, readNew, unreadOld, readOld));

        assertEquals(List.of(
                new DateGroups.Header("Unread", 2),
                new DateGroups.Item(unreadNew),
                new DateGroups.Item(unreadOld),
                new DateGroups.Header("Read", 2),
                new DateGroups.Item(readNew),
                new DateGroups.Item(readOld)), rows);
        assertEquals(List.of(new DateGroups.Header("Read", 1), new DateGroups.Item(readNew)),
                DateGroups.group(List.of(readNew)));
    }

    @Test
    void inboxFirstThenStandardFoldersThenTheRest() {
        List<FolderState> sorted = FolderOrder.sort(List.of(
                folder("Work"), folder("Sent"), folder("Trash"), folder("INBOX")));

        assertEquals(List.of("INBOX", "Sent", "Trash", "Work"),
                sorted.stream().map(FolderState::fullName).toList());
        assertEquals("Inbox", FolderOrder.displayName("INBOX"));
        assertEquals("2025", FolderOrder.displayName("Archive/2025"));
        assertEquals("Sent", FolderOrder.displayName("INBOX.Sent"));
        assertEquals("2025", FolderOrder.displayName("INBOX.Clients.2025"));
        assertEquals(List.of("INBOX", "INBOX.Sent", "INBOX.Drafts", "INBOX.Work"),
                FolderOrder.sort(List.of(folder("INBOX.Work"), folder("INBOX.Drafts"), folder("INBOX.Sent"),
                        folder("INBOX"))).stream().map(FolderState::fullName).toList());
    }

    @Test
    void messageIsDownloadedOnceThenOpenedFromDisk(@TempDir Path dir) throws Exception {
        CountingSource source = new CountingSource();
        try (MailRepository repo = MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
             MailService service = new MailService("me@example.com", source, repo, new MessageCache(dir),
                     raw -> { }, draft -> new byte[0])) {
            service.sync().get();
            FolderState inbox = service.folders().get().get(0);

            assertEquals("body of 1", service.content(inbox, 1).get().text().strip());
            assertEquals("body of 1", service.content(inbox, 1).get().text().strip());
            assertEquals(1, source.bodyFetches);
            assertEquals(1, source.connects);
        }
    }

    @Test
    void trustedSendersAreRemembered() throws Exception {
        try (MailRepository repo = MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1")) {
            repo.trustSender("me@example.com", "News@Shop.example");

            assertTrue(repo.isTrustedSender("me@example.com", "news@shop.example"));
            assertFalse(repo.isTrustedSender("me@example.com", "other@shop.example"));
        }
    }

    private static CachedMessage msg(long uid, LocalDate day, boolean seen) {
        return new CachedMessage(uid, "s", "a@example.com", "me@example.com",
                day.atTime(12, 0).atOffset(ZoneOffset.UTC), seen, false, false);
    }

    private static FolderState folder(String name) {
        return new FolderState(0, name, 1, 0, 0);
    }

    private static final class CountingSource implements MailSource {
        int connects;
        int bodyFetches;

        @Override
        public void connect() {
            connects++;
        }

        @Override
        public List<String> listFolders() {
            return List.of("INBOX");
        }

        @Override
        public FolderSnapshot fetchNewHeaders(String folder, long knownUidValidity, long lastUid) {
            MessageHeader h = new MessageHeader(1, "<1@x>", "Hi", "a@example.com", "me@example.com",
                    OffsetDateTime.now(), 10, false, false, false, false, null);
            return new FolderSnapshot(1, false, lastUid >= 1 ? List.of() : List.of(h), 1);
        }

        @Override
        public byte[] fetchRaw(String folder, long uid) {
            bodyFetches++;
            return ("Subject: Hi\r\n\r\nbody of " + uid + "\r\n").getBytes(StandardCharsets.US_ASCII);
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
