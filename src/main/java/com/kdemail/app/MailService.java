package com.kdemail.app;

import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MessageParts;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import com.kdemail.sync.SyncReport;
import com.kdemail.sync.SyncService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * What the UI calls. Every call runs on one background "mail" thread and returns a
 * future, so the JavaFX thread never blocks on the network or the database, and the
 * IMAP connection is only ever used by one thread.
 */
public final class MailService implements AutoCloseable {

    /** How many messages the list shows per folder for now. */
    public static final int LIST_LIMIT = 500;

    private final String accountEmail;
    private final MailSource source;
    private final MailRepository repository;
    private final MessageCache messageCache;
    private final SyncService sync;
    private final ExecutorService mailThread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mail");
        t.setDaemon(true);
        return t;
    });
    private boolean connected;

    public MailService(String accountEmail, MailSource source, MailRepository repository,
                       MessageCache messageCache) {
        this.accountEmail = accountEmail;
        this.source = source;
        this.repository = repository;
        this.messageCache = messageCache;
        this.sync = new SyncService(accountEmail, source, repository);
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

    private void ensureConnected() throws MailException {
        if (!connected) {
            source.close();
            source.connect();
            connected = true;
        }
    }

    private <T> CompletableFuture<T> run(Task<T> task) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return task.call();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, mailThread);
    }

    @FunctionalInterface
    private interface Task<T> {
        T call() throws Exception;
    }

    @Override
    public void close() {
        mailThread.shutdown();
        try {
            mailThread.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        source.close();
    }
}
