package com.kdemail.app;

import com.kdemail.config.AccountConfig;
import com.kdemail.mail.Draft;
import com.kdemail.mail.FolderSnapshot;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MailTransport;
import com.kdemail.mail.MessageBuilder;
import com.kdemail.mail.MessageParts;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.SendException;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SendingTest {

    private static final AccountConfig ACCOUNT = new AccountConfig("me@example.com", "Charlie", "me@example.com",
            "imap.example.com", 993, "smtp.example.com", 587, "secret".toCharArray());

    private static Draft draft(String to) {
        return new Draft(to, "", "Hello", "Hi there", List.of(
                new ParsedMessage.Attachment("notes.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8))),
                "<orig@example.com>", "<orig@example.com>");
    }

    @Test
    void builtMessageHasHeadersBodyAndAttachment() throws Exception {
        byte[] raw = MessageBuilder.build(ACCOUNT, draft("Jane <jane@example.com>; bob@example.com"));
        String text = new String(raw, StandardCharsets.UTF_8);

        assertTrue(text.contains("From: Charlie <me@example.com>"));
        assertTrue(text.contains("In-Reply-To: <orig@example.com>"));
        assertTrue(text.contains("Message-ID: <"));
        ParsedMessage parsed = MessageParts.parse(raw);
        assertEquals("Hi there", parsed.text().strip());
        assertEquals("notes.txt", parsed.attachments().get(0).fileName());
        assertEquals(List.of("Jane <jane@example.com>", "bob@example.com"), parsed.envelope().to());
    }

    @Test
    void typosInAddressesAreCaughtBeforeSending() {
        MailException e = assertThrows(MailException.class, () -> MessageBuilder.build(ACCOUNT, draft("jane@@example")));
        assertTrue(e.getMessage().startsWith("Not a valid address"));
        assertThrows(MailException.class, () -> MessageBuilder.build(ACCOUNT, draft(" ")));
    }

    @Test
    void sentMailIsCopiedToSent(@TempDir Path dir) throws Exception {
        FakeTransport smtp = new FakeTransport();
        FakeSource imap = new FakeSource();
        try (MailRepository repo = repo(); MailService service = service(imap, repo, dir, smtp)) {
            MailService.SendResult r = service.send(draft("jane@example.com")).get();

            assertTrue(r.sent());
            assertEquals(1, smtp.sent.size());
            service.outboxCount().get(); // runs after the Sent copy on the mail thread
            assertEquals(smtp.sent, imap.appended);
        }
    }

    @Test
    void unreachableServerQueuesInOutboxAndRetryEmptiesIt(@TempDir Path dir) throws Exception {
        FakeTransport smtp = new FakeTransport();
        smtp.fail = new SendException("Couldn't reach the SMTP server", true, null);
        try (MailRepository repo = repo(); MailService service = service(new FakeSource(), repo, dir, smtp)) {
            MailService.SendResult r = service.send(draft("jane@example.com")).get();

            assertFalse(r.sent());
            assertEquals(1, (int) service.outboxCount().get());

            smtp.fail = null;
            assertEquals(0, (int) service.retryOutbox().get());
            assertEquals(1, smtp.sent.size());
        }
    }

    @Test
    void rejectedRecipientsAreNotQueued(@TempDir Path dir) throws Exception {
        FakeTransport smtp = new FakeTransport();
        smtp.fail = new SendException("The server didn't accept the recipients", false, null);
        try (MailRepository repo = repo(); MailService service = service(new FakeSource(), repo, dir, smtp)) {
            assertThrows(ExecutionException.class, () -> service.send(draft("jane@example.com")).get());
            assertEquals(0, (int) service.outboxCount().get());
        }
    }

    private static MailRepository repo() throws Exception {
        return MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private static MailService service(MailSource imap, MailRepository repo, Path dir, MailTransport smtp) {
        return new MailService(ACCOUNT.email(), imap, repo, new MessageCache(dir), smtp,
                d -> MessageBuilder.build(ACCOUNT, d));
    }

    private static final class FakeTransport implements MailTransport {
        final List<byte[]> sent = new CopyOnWriteArrayList<>();
        volatile SendException fail;

        @Override
        public void send(byte[] raw) throws SendException {
            if (fail != null) {
                throw fail;
            }
            sent.add(raw);
        }
    }

    private static final class FakeSource implements MailSource {
        final List<byte[]> appended = new ArrayList<>();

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
            appended.add(raw);
            return "Sent";
        }

        @Override
        public void close() {
        }
    }
}
