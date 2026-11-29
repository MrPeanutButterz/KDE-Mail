package com.kdemail.app;

import com.kdemail.config.AccountConfig;
import com.kdemail.mail.AuthResults;
import com.kdemail.mail.Draft;
import com.kdemail.mail.Envelope;
import com.kdemail.mail.FolderSnapshot;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MessageBuilder;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DraftsTest {

    private static final AccountConfig ACCOUNT = new AccountConfig("me@example.com", "", "me@example.com",
            "imap.example.com", 993, "smtp.example.com", 587, "secret".toCharArray());

    private static Draft draft(String to, String body) {
        return new Draft(to, "", "Plans", body, List.of(
                new ParsedMessage.Attachment("a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8))), null, null);
    }

    @Test
    void draftsAreSavedUpdatedAndDeletedLocally() throws Exception {
        try (MailRepository repo = repo()) {
            long id = repo.saveDraft(null, "me@example.com", draft("jane@", "first"));
            repo.saveDraft(id, "me@example.com", draft("jane@example.com", "second"));

            Draft loaded = repo.loadDraft(id);
            assertEquals("jane@example.com", loaded.to());
            assertEquals("second", loaded.body());
            assertEquals("a.txt", loaded.attachments().get(0).fileName());
            assertEquals(1, repo.listDrafts("me@example.com").size());

            repo.deleteDraft(id);
            assertNull(repo.loadDraft(id));
            assertEquals(0, repo.draftCount("me@example.com"));
        }
    }

    @Test
    void serverCopyIsReplacedOnEachSaveAndRemovedOnDelete(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get(); // connect

            long id = service.saveDraft(null, draft("jane@example.com", "v1"), true).get();
            String firstCopy = repo.draftServerId(id);
            service.saveDraft(id, draft("jane@example.com", "v2"), true).get();
            String secondCopy = repo.draftServerId(id);

            assertNotNull(firstCopy);
            assertNotEquals(firstCopy, secondCopy);
            assertEquals(firstCopy, server.replaced.get(1)); // the second save replaced the first copy

            service.deleteDraft(id).get();
            assertEquals(List.of(secondCopy), server.deleted);
        }
    }

    @Test
    void autosaveStaysLocal(@TempDir Path dir) throws Exception {
        FakeServer server = new FakeServer();
        try (MailRepository repo = repo(); MailService service = service(server, repo, dir)) {
            service.sync().get();
            service.saveDraft(null, draft("jane@", "typing"), false).get();

            assertTrue(server.replaced.isEmpty());
        }
    }

    @Test
    void halfTypedAddressesDontBreakTheServerCopy() throws Exception {
        MessageBuilder.Built b = MessageBuilder.buildDraft(ACCOUNT, draft("jane@example.com, bo", "x"));

        String raw = new String(b.raw(), StandardCharsets.UTF_8);
        assertTrue(raw.contains("To: jane@example.com"));
        assertNotNull(b.messageId());
    }

    @Test
    void aServerDraftOpensAsALinkedLocalDraft(@TempDir Path dir) throws Exception {
        Envelope env = new Envelope("me@example.com", List.of(), List.of("jane@example.com"), List.of(),
                "From my phone", "<d1@example.com>", null, null);
        ParsedMessage m = new ParsedMessage(null, "Started on the train", List.of(), Map.of(), AuthResults.NONE, env);
        try (MailRepository repo = repo(); MailService service = service(new FakeServer(), repo, dir)) {
            long id = service.openServerDraft(m).get();
            long again = service.openServerDraft(m).get();

            assertEquals(id, again);
            assertEquals("<d1@example.com>", repo.draftServerId(id));
            assertEquals("Started on the train", repo.loadDraft(id).body());
        }
    }

    private static MailRepository repo() throws Exception {
        return MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private static MailService service(MailSource source, MailRepository repo, Path dir) {
        return new MailService(ACCOUNT.email(), source, repo, new MessageCache(dir), raw -> { },
                new Composer() {
                    @Override
                    public byte[] build(Draft d) throws com.kdemail.mail.MailException {
                        return MessageBuilder.build(ACCOUNT, d);
                    }

                    @Override
                    public MessageBuilder.Built buildDraft(Draft d) throws com.kdemail.mail.MailException {
                        return MessageBuilder.buildDraft(ACCOUNT, d);
                    }
                });
    }

    private static final class FakeServer implements MailSource {
        final List<String> replaced = new CopyOnWriteArrayList<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();

        @Override
        public void connect() {
        }

        @Override
        public List<String> listFolders() {
            return List.of();
        }

        @Override
        public FolderSnapshot fetchNewHeaders(String folder, long knownUidValidity, long lastUid) {
            return new FolderSnapshot(1, false, List.of(), 0);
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
        public void replaceDraft(byte[] raw, String oldMessageId) {
            replaced.add(String.valueOf(oldMessageId));
        }

        @Override
        public void deleteDraft(String messageId) {
            deleted.add(messageId);
        }

        @Override
        public void close() {
        }
    }
}
