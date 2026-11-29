package com.kdemail.app;

import com.kdemail.config.AccountConfig;
import com.kdemail.config.Mailbox;
import com.kdemail.config.PasswordStore;
import com.kdemail.mail.IdleWatcher;
import com.kdemail.mail.ImapMailSource;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MessageBuilder;
import com.kdemail.mail.SmtpTransport;
import com.kdemail.mail.Draft;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The open mailboxes. Each one gets its own {@link MailService} (its own IMAP connection
 * and threads) and its own {@link IdleWatcher}, so every mailbox gets new mail live, not
 * just the one on screen. They share one H2 database and message cache, keyed by address.
 */
public final class Accounts implements AutoCloseable {

    /** Live-mail events, tagged with the mailbox they're about. Called from background threads. */
    public interface Listener {
        void onChange(Session session);

        void onState(Session session, IdleWatcher.State state, String detail);
    }

    /** One open mailbox. */
    public final class Session {
        private final Mailbox mailbox;
        private final MailService service;
        private final IdleWatcher watcher;

        private Session(Mailbox mailbox, AccountConfig config) {
            this.mailbox = mailbox;
            this.service = new MailService(config.email(), new ImapMailSource(config), repository, cache,
                    new SmtpTransport(config), composer(config));
            this.watcher = new IdleWatcher(config, "INBOX", new IdleWatcher.Listener() {
                @Override
                public void onChange() {
                    Listener l = listener;
                    if (l != null) {
                        l.onChange(Session.this);
                    }
                }

                @Override
                public void onState(IdleWatcher.State state, String detail) {
                    Listener l = listener;
                    if (l != null) {
                        l.onState(Session.this, state, detail);
                    }
                }
            });
        }

        public Mailbox mailbox() {
            return mailbox;
        }

        public MailService service() {
            return service;
        }

        private void close() {
            watcher.close();
            service.close();
        }
    }

    private final MailRepository repository;
    private final MessageCache cache;
    private final PasswordStore passwords;
    private final List<Session> sessions = new CopyOnWriteArrayList<>();
    private volatile Listener listener;
    private boolean started;

    public Accounts(MailRepository repository, MessageCache cache, PasswordStore passwords) {
        this.repository = repository;
        this.cache = cache;
        this.passwords = passwords;
    }

    public PasswordStore passwords() {
        return passwords;
    }

    public List<Session> sessions() {
        return List.copyOf(sessions);
    }

    /** Saved mailboxes, in the order they were added. */
    public List<Mailbox> saved() throws SQLException {
        return repository.mailboxes();
    }

    /** Opens a saved mailbox with its password. Live mail starts once {@link #start} was called. */
    public Session open(Mailbox mailbox, char[] password) {
        Session s = new Session(mailbox, mailbox.withPassword(password));
        sessions.add(s);
        if (started) {
            s.watcher.start();
        }
        return s;
    }

    /** Saves a new or changed mailbox and its password, then opens it (replacing an open one). */
    public Session add(Mailbox mailbox, char[] password) throws SQLException {
        repository.saveMailbox(mailbox);
        passwords.put(mailbox.email(), password);
        for (Session s : sessions) {
            if (s.mailbox.email().equals(mailbox.email())) {
                sessions.remove(s);
                s.close();
            }
        }
        return open(mailbox, password);
    }

    /** A new display name; no reconnect needed for reading, but sending uses it, so reopen. */
    public Session rename(Session session, String displayName) throws SQLException {
        char[] pw = passwords.get(session.mailbox.email());
        return add(session.mailbox.withDisplayName(displayName), pw == null ? new char[0] : pw);
    }

    /**
     * Closes a mailbox and deletes it from this computer: settings, password, cached mail,
     * drafts and outbox. The mail on the TransIP server is not touched.
     */
    public void remove(Session session) throws SQLException, IOException {
        sessions.remove(session);
        session.close();
        String email = session.mailbox.email();
        List<Long> folders = repository.folderIds(email);
        repository.deleteMailbox(email);
        cache.deleteFolders(folders);
        passwords.delete(email);
    }

    /** Starts live mail for every open mailbox, reporting to the listener. */
    public void start(Listener listener) {
        this.listener = listener;
        this.started = true;
        for (Session s : sessions) {
            s.watcher.start();
        }
    }

    /**
     * Logs in to IMAP and SMTP without changing anything, so a typo in the password is
     * caught when the mailbox is added instead of at the first sync.
     */
    public static void checkLogin(AccountConfig config) throws MailException {
        try (ImapMailSource imap = new ImapMailSource(config)) {
            imap.connect();
        }
        new SmtpTransport(config).checkLogin();
    }

    private static Composer composer(AccountConfig config) {
        return new Composer() {
            @Override
            public byte[] build(Draft draft) throws MailException {
                return MessageBuilder.build(config, draft);
            }

            @Override
            public MessageBuilder.Built buildDraft(Draft draft) throws MailException {
                return MessageBuilder.buildDraft(config, draft);
            }
        };
    }

    @Override
    public void close() {
        for (Session s : new ArrayList<>(sessions)) {
            s.close();
        }
        sessions.clear();
    }
}
