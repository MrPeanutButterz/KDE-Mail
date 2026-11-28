# KDE Mail

A desktop email client in Java. It talks straight to your mail server over IMAP and SMTP — no backend, no API — and keeps a local H2 cache so it opens instantly.

**Stack:** Java 21 · Angus Mail (IMAP/SMTP) · H2 (embedded) · JavaFX 21 + AtlantaFX (UI)

## Status

Milestones 1–4 of the spec: IMAP sync, H2 cache, a Linear-style desktop window and live mail.

**Window (milestone 2)**

- Grey sidebar with your folders (Inbox first) and unread counts
- White card with a breadcrumb, sync status, the message list grouped by day (Today, Yesterday, This week, This month, Older) and a reader
- Opens instantly from the cache, then syncs in the background
- Reader shows plain text only: HTML mail is reduced to text, so no scripts or remote images ever load (the sanitised HTML view is milestone 5)
- Opening a message doesn't mark it read on the server yet
- Shortcuts: `J` / `K` next and previous message, `F5` sync

**Live mail (milestone 4)**

- A second IMAP connection IDLEs on the inbox, so new mail shows up within seconds
- IDLE is renewed every 25 minutes (servers drop idle connections after about 29)
- Reconnects with backoff (2s, 4s, 8s … up to 5 min); servers without IDLE are checked every 2 minutes
- Header shows the state: **● Live**, Connecting…, Reconnecting
- New mail: a toast in the window, plus a system notification when the window isn't focused (Windows and most Linux desktops; macOS gets the toast only for now)

**Sync and cache (milestones 1 and 3)**

- Connects over IMAPS (993) with certificate checks
- Syncs every folder: stores UIDVALIDITY and the highest UID seen, then asks only for newer messages
- Resyncs a folder when its UIDVALIDITY changes
- First sync of a folder caches the newest 500 messages (older ones get backfilled later)
- Headers only: bodies are fetched later, when a message is opened
- Can't reach the server? It shows what's cached

## Run it

1. Create `~/.kdemail/account.properties` (see [`account.example.properties`](account.example.properties)):

   ```properties
   email=you@example.com
   imap.host=imap.example.com
   imap.port=993
   smtp.host=smtp.example.com
   smtp.port=587
   ```

2. Put an **app password** in an environment variable (never in the file):

   ```bash
   export KDEMAIL_PASSWORD='your-app-password'
   ```

3. Build, test and run:

   ```bash
   mvn test
   mvn javafx:run          # the desktop window
   ```

   The console version from milestone 1 still works:
   `mvn -q compile exec:java -Dexec.mainClass=com.kdemail.Main`

The cache lives at `~/.kdemail/mail.mv.db`. Deleting it is safe; the next run just syncs again.

> Gmail and Outlook need OAuth2 (milestone 7). Until then, use a provider that supports app passwords, or a Gmail app password with 2FA turned on.

## Layout

```
src/main/java/com/kdemail/
  config/   AccountConfig      account settings; password from KDEMAIL_PASSWORD
  mail/     ImapMailSource     Angus Mail: connect, list folders, fetch headers and body text
            IdleWatcher        IMAP IDLE on the inbox, keepalive, reconnect with Backoff
            MailSource         interface, so the sync can be tested without a server
            BodyText           MIME to plain text (HTML stripped)
  store/    MailRepository     H2 schema and queries (folders, messages, cached bodies)
  sync/     SyncService        UIDVALIDITY check + incremental fetch per folder
  app/      MailService        runs all mail and database work on one background thread
            DateGroups         Today / Yesterday / ... grouping for the list
            FolderOrder        Inbox first, display names
  ui/       MailApp            JavaFX app; MainWindow, FolderCell, MessageCell, DesktopNotifier
src/main/resources/com/kdemail/ui/linear.css   the Linear-style theme
  Launcher.java                desktop entry point
  Main.java                    console run: sync, then print the newest inbox messages
```

## Next

- Command menu (Ctrl+K), more shortcuts, dark theme
- Flag sync and removal of messages deleted on the server
