package com.kdemail.app;

import com.kdemail.mail.Draft;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MailTransport;
import com.kdemail.mail.MessageParts;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.SendException;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import com.kdemail.store.OutboxItem;
import com.kdemail.sync.SyncReport;
import com.kdemail.sync.SyncService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * What the UI calls. Every call runs on a background thread and returns a future, so the
 * JavaFX thread never blocks on the network or the database. IMAP work runs on one "mail"
 * thread (so the connection is only ever used by one thread); sending runs on its own
 * "send" thread, so a slow SMTP server never holds up reading mail.
 */
public final class MailService implements AutoCloseable {

    /** How many messages the list shows per folder for now. */
    public static final int LIST_LIMIT = 500;

    private final String accountEmail;
    private final MailSource source;
    private final MailRepository repository;
    private final MessageCache messageCache;
    private final MailTransport transport;
    private final Composer composer;
    private final SyncService sync;
    private final ExecutorService mailThread = daemonThread("mail");
    private final ExecutorService sendThread = daemonThread("send");
    private boolean connected;

    private static final System.Logger LOG = System.getLogger(MailService.class.getName());

    public MailService(String accountEmail, MailSource source, MailRepository repository,
                       MessageCache messageCache, MailTransport transport, Composer composer) {
        this.accountEmail = accountEmail;
        this.source = source;
        this.repository = repository;
        this.messageCache = messageCache;
        this.transport = transport;
        this.composer = composer;
        this.sync = new SyncService(accountEmail, source, repository);
    }

    private static ExecutorService daemonThread(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    public String accountEmail() {
        return accountEmail;
    }

    /** Folders from the cache, Inbox first. */
    public CompletableFuture<List<FolderState>> folders() {
        return run(() -> FolderOrder.sort(repository.listFolders(accountEmail)));
    }

    /** Newest messages of a folder, from the cache. */
    public CompletableFuture<List<CachedMessage>> messages(long folderId) {
        return run(() -> repository.latest(folderId, LIST_LIMIT));
    }

    /** Brings the cache up to date with the server. Reconnects if the last attempt failed. */
    public CompletableFuture<SyncReport> sync() {
        return run(() -> {
            ensureConnected();
            try {
                return sync.syncAll();
            } catch (MailException e) {
                connected = false;
                throw e;
            }
        });
    }

    /** Syncs one folder only, e.g. INBOX when IDLE reports a change. */
    public CompletableFuture<SyncReport.FolderResult> syncFolder(String fullName) {
        return run(() -> {
            ensureConnected();
            SyncReport.FolderResult result = sync.syncFolder(fullName);
            if (result.error() != null) {
                // The sync connection may have gone stale (laptop slept, server timeout): reconnect once.
                connected = false;
                ensureConnected();
                result = sync.syncFolder(fullName);
                if (result.error() != null) {
                    connected = false;
                }
            }
            return result;
        });
    }

    /**
     * The whole message, taken apart. Downloaded once (with attachments) and kept as an
     * .eml file, so it opens offline afterwards.
     */
    public CompletableFuture<ParsedMessage> content(FolderState folder, long uid) {
        return run(() -> {
            byte[] raw = messageCache.read(folder, uid);
            if (raw == null) {
                ensureConnected();
                try {
                    raw = source.fetchRaw(folder.fullName(), uid);
                } catch (MailException e) {
                    connected = false;
                    throw e;
                }
                messageCache.write(folder, uid, raw);
            }
            return MessageParts.parse(raw);
        });
    }

    public CompletableFuture<Boolean> isTrustedSender(String address) {
        return run(() -> address != null && repository.isTrustedSender(accountEmail, address));
    }

    /** Always show remote images from this address. */
    public CompletableFuture<Void> trustSender(String address) {
        return run(() -> {
            repository.trustSender(accountEmail, address);
            return null;
        });
    }

    // ---- sending -----------------------------------------------------------------------

    /** {@code sent} false means it's waiting in the Outbox; {@code problem} says why. */
    public record SendResult(boolean sent, String problem) {
    }

    /**
     * Sends a draft. If the server can't be reached it goes to the Outbox and is retried
     * later; if the message itself is wrong (bad address, recipients rejected) the future
     * fails and nothing is stored, so the user can fix it.
     */
    public CompletableFuture<SendResult> send(Draft draft) {
        return runOn(sendThread, () -> {
            byte[] raw = composer.build(draft);
            try {
                transport.send(raw);
            } catch (SendException e) {
                if (!e.retryable()) {
                    throw e;
                }
                repository.addToOutbox(accountEmail, draft.subject(), raw, e.getMessage());
                return new SendResult(false, e.getMessage());
            }
            saveToSent(raw);
            return new SendResult(true, null);
        });
    }

    /** Tries everything in the Outbox again, oldest first. Returns how many are still waiting. */
    public CompletableFuture<Integer> retryOutbox() {
        return runOn(sendThread, () -> {
            for (OutboxItem item : repository.outbox(accountEmail)) {
                try {
                    transport.send(item.raw());
                } catch (SendException e) {
                    repository.outboxAttemptFailed(item.id(), e.getMessage());
                    continue;
                }
                repository.removeFromOutbox(item.id());
                saveToSent(item.raw());
            }
            return repository.outboxCount(accountEmail);
        });
    }

    public CompletableFuture<Integer> outboxCount() {
        return run(() -> repository.outboxCount(accountEmail));
    }

    /** Copy in the Sent folder. The mail already went out, so a failure here is only logged. */
    private void saveToSent(byte[] raw) {
        if (mailThread.isShutdown()) {
            return; // closing the app
        }
        run(() -> {
            ensureConnected();
            try {
                return source.appendToSent(raw);
            } catch (MailException e) {
                connected = false;
                throw e;
            }
        }).exceptionally(e -> {
            LOG.log(System.Logger.Level.WARNING, "Couldn't save a copy in Sent: {0}", e.getMessage());
            return null;
        });
    }

    private void ensureConnected() throws MailException {
        if (!connected) {
            source.close();
            source.connect();
            connected = true;
        }
    }

    private <T> CompletableFuture<T> run(Task<T> task) {
        return runOn(mailThread, task);
    }

    private static <T> CompletableFuture<T> runOn(ExecutorService thread, Task<T> task) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return task.call();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, thread);
    }

    @FunctionalInterface
    private interface Task<T> {
        T call() throws Exception;
    }

    @Override
    public void close() {
        sendThread.shutdown();
        mailThread.shutdown();
        try {
            sendThread.awaitTermination(5, TimeUnit.SECONDS);
            mailThread.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        source.close();
    }
}
