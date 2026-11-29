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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppLogicTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);

    @Test
    void groupsByDayWithCounts() {
        List<CachedMessage> msgs = List.of(
                msg(5, TODAY), msg(4, TODAY), msg(3, TODAY.minusDays(1)),
                msg(2, TODAY.minusDays(3)), msg(1, TODAY.minusDays(40)));

        List<DateGroups.Row> rows = DateGroups.group(msgs, TODAY, UTC);

        assertEquals(new DateGroups.Header("Today", 2), rows.get(0));
        assertEquals(new DateGroups.Header("Yesterday", 1), rows.get(3));
        assertEquals(new DateGroups.Header("This week", 1), rows.get(5));
        assertEquals(new DateGroups.Header("Older", 1), rows.get(7));
        assertEquals(9, rows.size());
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

    private static CachedMessage msg(long uid, LocalDate day) {
        return new CachedMessage(uid, "s", "a@example.com", "me@example.com",
                day.atTime(12, 0).atOffset(ZoneOffset.UTC), false, false, false);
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
                    OffsetDateTime.now(), 10, false, false, false, false);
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
