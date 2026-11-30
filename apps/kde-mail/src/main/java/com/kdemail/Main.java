package com.kdemail;

import com.kdemail.config.AccountConfig;
import com.kdemail.mail.ImapMailSource;
import com.kdemail.mail.MailException;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import com.kdemail.sync.SyncReport;
import com.kdemail.sync.SyncService;

import java.nio.file.Path;
import java.time.format.DateTimeFormatter;

/**
 * Milestone 1 entry point: a console run that syncs the account into the local cache
 * and prints the newest inbox messages. If the server can't be reached, it still shows
 * what's cached.
 *
 * <pre>
 * KDEMAIL_PASSWORD=... mvn -q compile exec:java
 * KDEMAIL_PASSWORD=... mvn -q compile exec:java -Dexec.args="/path/to/account.properties"
 * </pre>
 */
public final class Main {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM HH:mm");

    public static void main(String[] args) throws Exception {
        Path configPath = args.length > 0 ? Path.of(args[0]) : AccountConfig.defaultPath();
        AccountConfig account = AccountConfig.load(configPath);
        System.out.println("Account: " + account);

        try (MailRepository repo = MailRepository.openDefault()) {
            try (ImapMailSource imap = new ImapMailSource(account)) {
                imap.connect();
                long start = System.nanoTime();
                SyncReport report = new SyncService(account.email(), imap, repo).syncAll();
                long ms = (System.nanoTime() - start) / 1_000_000;
                System.out.printf("Synced %d folders, %d new messages in %d ms%n",
                        report.folders().size(), report.totalNew(), ms);
                for (SyncReport.FolderResult f : report.folders()) {
                    if (f.wasReset()) {
                        System.out.println("  " + f.folder() + ": UIDVALIDITY changed, folder resynced");
                    }
                }
                for (SyncReport.FolderResult f : report.failures()) {
                    System.out.println("  " + f.folder() + " failed: " + f.error());
                }
            } catch (MailException e) {
                System.out.println("Offline, showing cached mail. (" + e.getMessage() + ")");
            }
            printInbox(repo, account.email());
        }
    }

    private static void printInbox(MailRepository repo, String email) throws Exception {
        FolderState inbox = repo.findFolder(email, "INBOX");
        if (inbox == null) {
            System.out.println("No cached inbox yet.");
            return;
        }
        System.out.printf("%nINBOX  (%d cached, %d unread on server)%n",
                repo.countMessages(inbox.id()), inbox.unreadCount());
        for (CachedMessage m : repo.latest(inbox.id(), 20)) {
            System.out.printf("%s %s  %-28.28s  %s%s%n",
                    m.seen() ? " " : "*",
                    m.sentAt() == null ? "            " : DATE.format(m.sentAt()),
                    m.from() == null ? "" : m.from(),
                    m.subject() == null ? "(no subject)" : m.subject(),
                    m.hasAttachments() ? "  [att]" : "");
        }
    }

    private Main() {
    }
}
