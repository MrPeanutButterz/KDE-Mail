# KDE Mail

A desktop email client in Java for **TransIP mail**. It talks straight to TransIP's mail servers over IMAP and SMTP — no backend, no API — and keeps a local H2 cache so it opens instantly.

**Stack:** Java 21 · Angus Mail (IMAP/SMTP) · H2 (embedded) · JavaFX 21 + AtlantaFX (UI) · jsoup (HTML sanitising)

The app lives in `apps/kde-mail`. This file is the documentation; build scripts are in `infra`.

## Status

Milestones 1–8 of the spec (installers still to come): IMAP sync, H2 cache, a Linear-style desktop window, live mail, safe HTML, sending, several TransIP mailboxes with passwords in the OS keychain, and search and organising.

**One window**

Everything happens in the main window, Linear-style: writing a message opens on the right where the reader was (the list stays in view), Drafts show in the list, Settings is a page, and confirmations or the folder picker are cards over the window. The only exception is choosing or saving a file, which uses your operating system's own file dialog.

**Window (milestone 2)**

- Grey sidebar with your folders (Inbox first) and unread counts
- White card with a breadcrumb, sync status, the message list grouped by day (Today, Yesterday, This week, This month, Older) and a reader
- Opens instantly from the cache, then syncs in the background
- Opening a message doesn't mark it read on the server yet
- Light and dark theme: the ☾ / ☀ button in the header or `Ctrl+Shift+L` (`Cmd+Shift+L` on macOS); your choice is remembered in `~/.kdemail/settings.properties`. In dark mode the whole app goes dark, mail included: HTML mail is smart-inverted (colours flipped, photos and logos flipped back), like the big mail apps do
- Shortcuts: `J` / `K` next and previous message, `F5` sync (and the ones under milestone 6 and 8)

**Search and organising (milestone 8)**

- **Search**: `/` jumps to the search box; results appear as you type (subject, sender, recipients of the cached mail in this folder). **Enter** also searches on the server, in the message text and in older mail that isn't cached yet; those hits are kept. `Esc` clears it
- **Read and star**: opening a message marks it read. `U` toggles read/unread, `S` stars
- **Archive** `E`, **Delete** `#` or `Delete`, **Move to…** `V` (a quick folder picker: type, arrows, Enter). The message disappears at once, the next one is selected, and a toast offers **Undo** for five seconds before anything reaches the server. In Trash, Delete asks and then deletes for good
- Archive and Trash are the folders TransIP marks as such (or called Archive/Archief, Trash/Prullenbak); Archive is created the first time if there is none
- The same actions are on the buttons above an open message and on right-click in the list
- **Changes made elsewhere** (read on your phone, starred or deleted in webmail) now show here too: each sync brings flags in line and drops messages that are gone from the server, and live mail also reacts to flag changes

**Writing and sending (milestone 6)**

- **New message** in the sidebar or `C`; **Reply** `R`, **Reply all** `A`, **Forward** `F`, or the buttons above an open message
- Writing happens on the right, in place of the reader: To, Cc, Subject, plain-text body, attachments; `Ctrl+Enter` (`Cmd+Enter`) sends, `Esc` or × closes and keeps it as a draft. Opening another message while writing also keeps the draft
- Replies quote the original and keep the thread (`In-Reply-To`, `References`); Reply all leaves you out; Forward includes the attachments
- Addresses are checked before sending, so a typo is caught instead of bouncing
- Sent over SMTP with TLS: port 587 must upgrade with STARTTLS, port 465 is TLS from the start; plain-text sending is never allowed
- A copy goes into your Sent folder (found by its IMAP `\Sent` flag or its name)
- Server unreachable? The message waits in the **Outbox** (shown in the header) and is sent automatically when you're back online, or when you click it
- Set `name=` in `account.properties` to choose the name people see
- **Drafts**: saved locally three seconds after you stop typing, so nothing is lost if the app crashes. Closing (×, `Esc`, or opening something else) keeps it as a draft and puts a copy in the server's Drafts folder, so your phone sees it too; **Discard** throws it away; sending removes it. **Drafts** in the sidebar lists them in the message list; pick one to continue. A draft from another device in the Drafts folder gets **Edit draft**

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

From `apps/kde-mail`:

```bash
mvn test
mvn javafx:run
```

The first time, KDE Mail opens on a welcome screen that asks for your TransIP mailbox: email address, the name people should see, and the password. It logs in to IMAP and SMTP before saving, so a wrong password is caught straight away. The TransIP servers are built in (IMAP `imap.transip.email` on 993 and SMTP `smtp.transip.email` on 465, both SSL, with your address as the username); they're under **Server settings** in case TransIP ever changes them.

**Several mailboxes**: add more via the mailbox menu at the top of the sidebar (**Add mailbox…**). Switch with that menu or `Ctrl+1` … `Ctrl+9` (`Cmd` on macOS). Every mailbox gets live mail, not just the one on screen; new mail elsewhere shows as a toast with the address. **Settings…** (in the same menu) renames one, sets a new password, or removes it from this computer (cached mail, drafts, outbox and saved password; nothing on TransIP is touched). KDE Mail opens the mailbox you used last.

**Passwords** are kept in your operating system's keychain: Windows Credential Manager, the macOS Keychain, or GNOME Secret Service / KWallet on Linux. Never in a file. On a computer without a keychain, KDE Mail keeps them until you close it and asks again next time.

**Coming from an earlier version?** An existing `~/.kdemail/account.properties` is moved into the app on the first start (with the password from `KDEMAIL_PASSWORD` if it's set), so you don't have to enter anything again. After that the file isn't read anymore by the desktop app; you can delete it.

The console version from milestone 1 still uses that file and `KDEMAIL_PASSWORD`:
`mvn -q compile exec:java -Dexec.mainClass=com.kdemail.Main`

The cache lives at `~/.kdemail/mail.mv.db`. Deleting it is safe; the next run just syncs again.

> Only TransIP mail is supported: there is no Gmail or Outlook (OAuth2) support, on purpose.

## Layout

```
apps/kde-mail/src/main/java/com/kdemail/
  config/   Mailbox            a saved TransIP mailbox (no password)
            PasswordStore      passwords in the OS keychain (java-keyring)
            AccountConfig      everything needed to connect
  mail/     ImapMailSource     Angus Mail: connect, list folders, fetch messages, append to Sent
            SmtpTransport      SMTP with STARTTLS or SSL; MessageBuilder turns a Draft into bytes
            IdleWatcher        IMAP IDLE on the inbox, keepalive, reconnect with Backoff
            MailSource         interface, so the sync can be tested without a server
            MessageParts       .eml to HTML/text, attachments, inline images, AuthResults
  store/    MailRepository     H2 schema and queries (folders, messages, trusted senders, outbox, drafts)
            MessageCache       downloaded .eml files on disk
  sync/     SyncService        UIDVALIDITY check + incremental fetch per folder
  app/      Accounts           the open mailboxes, each with its own MailService and IDLE watcher
            MailService        runs all mail and database work on one background thread
            DateGroups         Today / Yesterday / ... grouping for the list
            FolderOrder        Inbox first, display names
            HtmlSanitizer      jsoup allow-list, image blocking, CSP page
            Replies            Reply / Reply all / Forward drafts
  ui/       MailApp            JavaFX app; MainWindow, ReaderPane, ComposeView, DraftsList, SettingsPage, MailboxForm, Overlay, MovePalette, FolderCell, MessageCell, DesktopNotifier
apps/kde-mail/src/main/resources/com/kdemail/ui/linear.css   the Linear-style theme
  Launcher.java                desktop entry point
  Main.java                    console run: sync, then print the newest inbox messages
```

## Next


- Polish
- Installers (jpackage) for Windows, macOS and Linux
- Command menu (Ctrl+K)
