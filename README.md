# KDE Mail

A desktop email client in Java. It talks straight to your mail server over IMAP and SMTP — no backend, no API — and keeps a local H2 cache so it opens instantly.

**Stack:** Java 21 · Angus Mail (IMAP/SMTP) · H2 (embedded) · JavaFX (UI, coming in milestone 2)

## Status

Milestone 1 + 3 of the spec: connect over IMAP, sync with UIDs, cache in H2. It runs as a console app for now.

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
   mvn -q compile exec:java
   ```

The cache lives at `~/.kdemail/mail.mv.db`. Deleting it is safe; the next run just syncs again.

> Gmail and Outlook need OAuth2 (milestone 7). Until then, use a provider that supports app passwords, or a Gmail app password with 2FA turned on.

## Layout

```
src/main/java/com/kdemail/
  config/   AccountConfig      account settings; password from KDEMAIL_PASSWORD
  mail/     ImapMailSource     Angus Mail: connect, list folders, fetch new headers
            MailSource         interface, so the sync can be tested without a server
  store/    MailRepository     H2 schema and queries (folders, messages)
  sync/     SyncService        UIDVALIDITY check + incremental fetch per folder
  Main.java                    console run: sync, then print the newest inbox messages
```

## Next

- Milestone 2: JavaFX window (sidebar, message list, reader), Linear-style
- Milestone 4: IMAP IDLE for live mail
- Flag sync and removal of messages deleted on the server
