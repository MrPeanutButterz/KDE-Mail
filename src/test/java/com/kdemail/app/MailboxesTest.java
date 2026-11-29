package com.kdemail.app;

import com.kdemail.config.AccountConfig;
import com.kdemail.config.Mailbox;
import com.kdemail.config.PasswordStore;
import com.kdemail.mail.Draft;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MailboxesTest {

    @Test
    void aTransipMailboxNeedsOnlyTheAddress() {
        Mailbox m = Mailbox.transip(" Charlie@Example.NL ", "Charlie");

        assertEquals("charlie@example.nl", m.email());
        assertEquals("charlie@example.nl", m.username());
        assertEquals(AccountConfig.TRANSIP_IMAP, m.imapHost());
        assertEquals(993, m.imapPort());
        assertEquals(AccountConfig.TRANSIP_SMTP, m.smtpHost());
        assertEquals(465, m.smtpPort());
        assertEquals("Charlie", m.label());
    }

    @Test
    void oldAccountFileIsReadForTheMove(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("account.properties");
        Files.writeString(file, "email=me@example.nl\nname=Me\n");

        Mailbox m = Mailbox.fromProperties(file);

        assertEquals("me@example.nl", m.email());
        assertEquals("Me", m.displayName());
        assertEquals(AccountConfig.TRANSIP_SMTP, m.smtpHost());
    }

    @Test
    void addingAndRemovingAMailboxCleansUpAfterItself(@TempDir Path dir) throws Exception {
        PasswordStore passwords = PasswordStore.inMemory();
        try (MailRepository repo = MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
             Accounts accounts = new Accounts(repo, new MessageCache(dir), passwords)) {
            Accounts.Session work = accounts.add(Mailbox.transip("work@example.nl", "Work"), "pw1".toCharArray());
            accounts.add(Mailbox.transip("home@example.nl", "Home"), "pw2".toCharArray());
            repo.ensureFolder("work@example.nl", "INBOX");
            repo.saveDraft(null, "work@example.nl", Draft.empty());

            assertEquals(List.of("work@example.nl", "home@example.nl"),
                    accounts.saved().stream().map(Mailbox::email).toList());
            assertArrayEquals("pw1".toCharArray(), passwords.get("work@example.nl"));

            accounts.remove(work);

            assertEquals(1, accounts.sessions().size());
            assertEquals(List.of("home@example.nl"), accounts.saved().stream().map(Mailbox::email).toList());
            assertNull(repo.findFolder("work@example.nl", "INBOX"));
            assertEquals(0, repo.draftCount("work@example.nl"));
            assertNull(passwords.get("work@example.nl"));
        }
    }

    @Test
    void savingAgainUpdatesInsteadOfDuplicating(@TempDir Path dir) throws Exception {
        try (MailRepository repo = MailRepository.open("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
             Accounts accounts = new Accounts(repo, new MessageCache(dir), PasswordStore.inMemory())) {
            Accounts.Session s = accounts.add(Mailbox.transip("me@example.nl", "Me"), "pw".toCharArray());
            Accounts.Session renamed = accounts.rename(s, "Charlie");

            assertEquals(1, accounts.saved().size());
            assertEquals("Charlie", accounts.saved().get(0).displayName());
            assertEquals(1, accounts.sessions().size());
            assertTrue(accounts.sessions().contains(renamed));
            assertFalse(accounts.sessions().contains(s));
        }
    }
}
