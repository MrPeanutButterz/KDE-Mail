package com.kdemail.mail;

import com.kdemail.config.AccountConfig;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import jakarta.mail.event.MessageCountAdapter;
import jakarta.mail.event.MessageCountEvent;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPStore;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Watches one folder (normally INBOX) with IMAP IDLE, so the server pushes new mail to us.
 *
 * <p>It has its own connection and thread, separate from the one that syncs. It:
 * <ul>
 *   <li>re-issues IDLE every 25 minutes (servers drop idle connections after about 29)
 *       by sending a NOOP, which ends the current IDLE so the loop starts a new one;</li>
 *   <li>reconnects with exponential backoff (2s, 4s, 8s ... up to 5 min) when the connection drops;</li>
 *   <li>falls back to polling every 2 minutes on servers without IDLE.</li>
 * </ul>
 *
 * <p>{@link Listener#onChange()} only says "something changed": the caller runs an
 * incremental sync to find out what. It is called from a background thread.
 */
public final class IdleWatcher implements AutoCloseable {

    public enum State { CONNECTING, LIVE, POLLING, RECONNECTING, STOPPED }

    public interface Listener {
        /** New or removed messages in the watched folder; also called once after every (re)connect. */
        void onChange();

        void onState(State state, String detail);
    }

    static final Duration IDLE_REFRESH = Duration.ofMinutes(25);
    static final Duration POLL_INTERVAL = Duration.ofMinutes(2);

    private static final System.Logger LOG = System.getLogger(IdleWatcher.class.getName());

    private final AccountConfig account;
    private final String folderName;
    private final Listener listener;
    private final Backoff backoff = new Backoff(Duration.ofSeconds(2), Duration.ofMinutes(5));
    private final ScheduledExecutorService keepAlive = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "imap-idle-keepalive");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running;
    private volatile Store store;
    private volatile IMAPFolder folder;
    private Thread thread;

    public IdleWatcher(AccountConfig account, String folderName, Listener listener) {
        this.account = account;
        this.folderName = folderName;
        this.listener = listener;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "imap-idle");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        while (running) {
            try {
                listener.onState(State.CONNECTING, null);
                watchOnce();
            } catch (MessagingException | RuntimeException e) {
                if (!running) {
                    break;
                }
                closeConnection();
                Duration wait = backoff.next();
                listener.onState(State.RECONNECTING,
                        "retrying in " + wait.toSeconds() + "s (" + e.getMessage() + ")");
                LOG.log(System.Logger.Level.INFO, "IDLE connection lost, retrying in {0}s: {1}",
                        wait.toSeconds(), e.getMessage());
                sleep(wait);
            }
        }
        closeConnection();
        listener.onState(State.STOPPED, null);
    }

    /** One connection's lifetime: returns only when stopped, throws when the connection breaks. */
    private void watchOnce() throws MessagingException {
        store = ImapSessions.connect(account);
        IMAPFolder f = (IMAPFolder) store.getFolder(folderName);
        f.open(Folder.READ_ONLY);
        f.addMessageCountListener(new MessageCountAdapter() {
            @Override
            public void messagesAdded(MessageCountEvent e) {
                listener.onChange();
            }

            @Override
            public void messagesRemoved(MessageCountEvent e) {
                listener.onChange();
            }
        });
        // Read, starred or deleted on another device: also a reason to sync.
        f.addMessageChangedListener(e -> listener.onChange());
        folder = f;
        backoff.reset();

        // Pick up anything that arrived while we weren't connected.
        listener.onChange();

        if (((IMAPStore) store).hasCapability("IDLE")) {
            listener.onState(State.LIVE, null);
            long every = IDLE_REFRESH.toMinutes();
            ScheduledFuture<?> refresh = keepAlive.scheduleAtFixedRate(this::noop, every, every, TimeUnit.MINUTES);
            try {
                while (running && f.isOpen()) {
                    f.idle(true); // returns after each server notification, or when the NOOP ends it
                }
            } finally {
                refresh.cancel(false);
            }
        } else {
            listener.onState(State.POLLING, "server has no IDLE, checking every "
                    + POLL_INTERVAL.toMinutes() + " min");
            while (running && f.isOpen()) {
                sleep(POLL_INTERVAL);
                if (running) {
                    listener.onChange();
                }
            }
        }
        if (running) {
            throw new MessagingException("folder " + folderName + " was closed by the server");
        }
    }

    /** A NOOP from another thread ends the running IDLE; the loop then starts a fresh one. */
    private void noop() {
        IMAPFolder f = folder;
        if (f == null) {
            return;
        }
        try {
            f.doCommand(protocol -> {
                protocol.simpleCommand("NOOP", null);
                return null;
            });
        } catch (MessagingException e) {
            LOG.log(System.Logger.Level.DEBUG, "NOOP failed: {0}", e.getMessage());
        }
    }

    private void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            // close() interrupts to wake us up; the loop checks `running`
        }
    }

    private void closeConnection() {
        IMAPFolder f = folder;
        folder = null;
        if (f != null && f.isOpen()) {
            try {
                f.close(false);
            } catch (MessagingException | RuntimeException ignored) {
                // closing anyway
            }
        }
        Store s = store;
        store = null;
        if (s != null) {
            try {
                s.close();
            } catch (MessagingException | RuntimeException ignored) {
                // closing anyway
            }
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        keepAlive.shutdownNow();
        if (thread != null) {
            thread.interrupt();
        }
        // End the running IDLE and close the connection off the caller's thread, so quitting
        // the app (which calls this on the JavaFX thread) never waits on the network.
        Thread closer = new Thread(() -> {
            noop();
            closeConnection();
        }, "imap-idle-close");
        closer.setDaemon(true);
        closer.start();
    }
}
