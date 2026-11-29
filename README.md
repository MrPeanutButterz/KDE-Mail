# KDE Mail

A desktop email client in Java for **TransIP mail**. It talks straight to TransIP's mail servers over IMAP and SMTP — no backend, no API — and keeps a local H2 cache so it opens instantly.

**Stack:** Java 21 · Angus Mail (IMAP/SMTP) · H2 (embedded) · JavaFX 21 + AtlantaFX (UI) · jsoup (HTML sanitising)

## Status

Milestones 1–6 of the spec: IMAP sync, H2 cache, a Linear-style desktop window, live mail, safe HTML and sending.

**Window (milestone 2)**

- Grey sidebar with your folders (Inbox first) and unread counts
- White card with a breadcrumb, sync status, the message list grouped by day (Today, Yesterday, This week, This month, Older) and a reader
- Opens instantly from the cache, then syncs in the background
- Opening a message doesn't mark it read on the server yet
- Light and dark theme: the ☾ / ☀ button in the header or `Ctrl+Shift+L` (`Cmd+Shift+L` on macOS); your choice is remembered in `~/.kdemail/settings.properties`. In dark mode the whole app goes dark, mail included: HTML mail is smart-inverted (colours flipped, photos and logos flipped back), like the big mail apps do
- Shortcuts: `J` / `K` next and previous message, `F5` sync

**Writing and sending (milestone 6)**

- **New message** in the sidebar or `C`; **Reply** `R`, **Reply all** `A`, **Forward** `F`, or the buttons above an open message
- Compose window in the same style: To, Cc, Subject, plain-text body, attachments; `Ctrl+Enter` (`Cmd+Enter`) sends, `Esc` closes and asks first if you wrote something
- Replies quote the original and keep the thread (`In-Reply-To`, `References`); Reply all leaves you out; Forward includes the attachments
- Addresses are checked before sending, so a typo is caught instead of bouncing
- Sent over SMTP with TLS: port 587 must upgrade with STARTTLS, port 465 is TLS from the start; plain-text sending is never allowed
- A copy goes into your Sent folder (found by its IMAP `\Sent` flag or its name)
- Server unreachable? The message waits in the **Outbox** (shown in the header) and is sent automatically when you're back online, or when you click it
- Set `name=` in `account.properties` to choose the name people see
- **Drafts**: saved locally three seconds after you stop typing, so nothing is lost if the app crashes. Closing the window (or `Esc`) keeps it as a draft and puts a copy in the server's Drafts folder, so your phone sees it too; **Discard** throws it away; sending removes it. Continue one via **Drafts** in the sidebar, or open a draft from another device in the Drafts folder and click **Edit draft**

**Safe HTML and attachments (milestone 5)**

- HTML mail is shown in a WebView with JavaScript off, after jsoup strips everything outside an allow-list: no scripts, iframes, forms, event handlers or `javascript:` links
- Styles that could load something (`url(...)`, `@import`) are dropped; the page also carries a strict Content-Security-Policy
- Remote images are blocked (tracking pixels) until you click **Show images**, or **Always show from …** for a trusted sender; images embedded in the mail show straight away
- Links never open inside the app: clicking one shows the real address and asks before opening it in your browser
- Sender check from the `Authentication-Results` header (topmost only, the one your provider added): ✓ Verified sender, or a red warning when SPF, DKIM or DMARC fails
- Attachments are listed as chips and only ever saved, never opened; programs and macro documents (`.exe`, `.js`, `.docm`, …) ask first, and file names are cleaned so they can't escape the folder or hide their extension
- The whole message is downloaded once and kept as `~/.kdemail/messages/…/*.eml`, so it opens offline afterwards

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
   email=you@yourdomain.nl
   name=Your Name
   ```

   That's all: the TransIP servers are built in (IMAP `imap.transip.email` on 993 and SMTP `smtp.transip.email` on 465, both SSL, with your email address as the username). `imap.host`, `smtp.host`, the ports and `username` can still be set if TransIP ever changes them.

2. Put your mailbox password in an environment variable (never in the file):

   ```bash
   export KDEMAIL_PASSWORD='your-mailbox-password'
   ```

3. Build, test and run:

   ```bash
   mvn test
   mvn javafx:run          # the desktop window
   ```

   The console version from milestone 1 still works:
   `mvn -q compile exec:java -Dexec.mainClass=com.kdemail.Main`

The cache lives at `~/.kdemail/mail.mv.db`. Deleting it is safe; the next run just syncs again.

> Only TransIP mail is supported: there is no Gmail or Outlook (OAuth2) support, on purpose.

## Layout

```
src/main/java/com/kdemail/
  config/   AccountConfig      account settings; password from KDEMAIL_PASSWORD
  mail/     ImapMailSource     Angus Mail: connect, list folders, fetch messages, append to Sent
            SmtpTransport      SMTP with STARTTLS or SSL; MessageBuilder turns a Draft into bytes
            IdleWatcher        IMAP IDLE on the inbox, keepalive, reconnect with Backoff
            MailSource         interface, so the sync can be tested without a server
            MessageParts       .eml to HTML/text, attachments, inline images, AuthResults
  store/    MailRepository     H2 schema and queries (folders, messages, trusted senders, outbox, drafts)
            MessageCache       downloaded .eml files on disk
  sync/     SyncService        UIDVALIDITY check + incremental fetch per folder
  app/      MailService        runs all mail and database work on one background thread
            DateGroups         Today / Yesterday / ... grouping for the list
            FolderOrder        Inbox first, display names
            HtmlSanitizer      jsoup allow-list, image blocking, CSP page
            Replies            Reply / Reply all / Forward drafts
  ui/       MailApp            JavaFX app; MainWindow, ReaderPane, ComposeWindow, DraftsWindow, FolderCell, MessageCell, DesktopNotifier
src/main/resources/com/kdemail/ui/linear.css   the Linear-style theme
  Launcher.java                desktop entry point
  Main.java                    console run: sync, then print the newest inbox messages
```

## Next


- Command menu (Ctrl+K), more shortcuts
- Flag sync and removal of messages deleted on the server
