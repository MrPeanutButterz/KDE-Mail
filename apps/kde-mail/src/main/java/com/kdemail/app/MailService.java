package com.kdemail.app;

import com.kdemail.mail.Conversation;
import com.kdemail.mail.Draft;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.mail.MailTransport;
import com.kdemail.mail.MessageBuilder;
import com.kdemail.mail.MessageParts;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.ThreadMessage;
import com.kdemail.mail.SendException;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.DraftSummary;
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
    private final java.util.Map<MailSource.Special, String> specialFolders = new java.util.EnumMap<>(MailSource.Special.class);
    private boolean draftsFolderKnown;
    private String draftsFolderName;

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

    /** One cached message, or null when it is no longer in the folder. */
    public CompletableFuture<CachedMessage> message(long folderId, long uid) {
        return run(() -> repository.message(folderId, uid));
    }

    /**
     * Messages that belong to the same conversation, newest first, including mail you sent.
     * {@code messageId} and {@code references} come from the opened message.
     */
    public CompletableFuture<List<ThreadMessage>> conversation(long folderId, long uid,
                                                               String messageId, String references) {
        return run(() -> repository.conversation(accountEmail, folderId, uid, messageId, references));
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
            ParsedMessage parsed = MessageParts.parse(raw);
            repository.rememberReply(folder.id(), uid, Conversation.parent(parsed.envelope().references()));
            return parsed;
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
            return new SendResult(true, saveToSent(raw));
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

    // ---- organising -----------------------------------------------------------------------

    /**
     * Read or unread. The cache changes at once (so the list and counts update), then the
     * server. If the server can't be reached, the next sync puts the server's state back.
     */
    public CompletableFuture<Void> setSeen(FolderState folder, long uid, boolean seen) {
        return run(() -> {
            repository.setSeen(folder.id(), uid, seen);
            setFlagOnServer(folder, uid, MailSource.Flag.SEEN, seen);
            return null;
        });
    }

    /** Star or unstar; same approach as {@link #setSeen}. */
    public CompletableFuture<Void> setFlagged(FolderState folder, long uid, boolean flagged) {
        return run(() -> {
            repository.setFlagged(folder.id(), uid, flagged);
            setFlagOnServer(folder, uid, MailSource.Flag.FLAGGED, flagged);
            return null;
        });
    }

    private void setFlagOnServer(FolderState folder, long uid, MailSource.Flag flag, boolean value) {
        try {
            ensureConnected();
            source.setFlag(folder.fullName(), uid, flag, value);
        } catch (MailException e) {
            connected = false;
            LOG.log(System.Logger.Level.WARNING, "Flag not changed on the server: {0}", e.getMessage());
        }
    }

    /** Moves a message on the server, then drops it from this folder's cache. Fails loudly. */
    public CompletableFuture<Void> move(FolderState folder, long uid, String targetFolder) {
        return run(() -> {
            moveNow(folder, uid, targetFolder);
            return null;
        });
    }

    /** To the Archive folder (made on the server the first time). Returns the folder name. */
    public CompletableFuture<String> archive(FolderState folder, long uid) {
        return run(() -> {
            String archive = special(MailSource.Special.ARCHIVE);
            moveNow(folder, uid, archive);
            return archive;
        });
    }

    /** To Trash; a message already in Trash is deleted for good. Returns the Trash folder name. */
    public CompletableFuture<String> trash(FolderState folder, long uid) {
        return run(() -> {
            String trash = special(MailSource.Special.TRASH);
            if (folder.fullName().equals(trash)) {
                ensureConnected();
                try {
                    source.deleteForever(folder.fullName(), uid);
                } catch (MailException e) {
                    connected = false;
                    throw e;
                }
                repository.deleteMessage(folder.id(), uid);
            } else {
                moveNow(folder, uid, trash);
            }
            return trash;
        });
    }

    /** The Trash folder's name, or null when unknown yet (offline). */
    public CompletableFuture<String> trashFolder() {
        return run(() -> {
            try {
                return special(MailSource.Special.TRASH);
            } catch (MailException e) {
                return null;
            }
        });
    }

    private void moveNow(FolderState folder, long uid, String target) throws Exception {
        ensureConnected();
        try {
            source.move(folder.fullName(), uid, target);
        } catch (MailException e) {
            connected = false;
            throw e;
        }
        repository.deleteMessage(folder.id(), uid);
    }

    /** A special folder's name, looked up once and created on the server when missing. */
    private String special(MailSource.Special which) throws MailException {
        String known = specialFolders.get(which);
        if (known != null) {
            return known;
        }
        ensureConnected();
        String name;
        try {
            name = source.specialFolder(which, true);
        } catch (MailException e) {
            connected = false;
            throw e;
        }
        if (name == null) {
            throw new MailException("This server has no " + which.name().toLowerCase(java.util.Locale.ROOT)
                    + " folder.", null);
        }
        specialFolders.put(which, name);
        return name;
    }

    /** Instant search in the cached messages of a folder (subject, sender, recipients). */
    public CompletableFuture<List<CachedMessage>> searchLocal(FolderState folder, String text) {
        return run(() -> repository.search(folder.id(), text, LIST_LIMIT));
    }

    /**
     * Search on the server, in the message text too and in older mail that isn't cached;
     * results not cached yet are fetched and kept.
     */
    public CompletableFuture<List<CachedMessage>> searchServer(FolderState folder, String text) {
        return run(() -> {
            ensureConnected();
            List<Long> uids;
            try {
                uids = source.search(folder.fullName(), text);
                java.util.Set<Long> cached = new java.util.HashSet<>();
                for (CachedMessage m : repository.messagesByUid(folder.id(), uids)) {
                    cached.add(m.uid());
                }
                List<Long> missing = uids.stream().filter(u -> !cached.contains(u)).toList();
                if (!missing.isEmpty()) {
                    repository.addOlderMessages(folder.id(), source.fetchHeaders(folder.fullName(), missing));
                }
            } catch (MailException e) {
                connected = false;
                throw e;
            }
            return repository.messagesByUid(folder.id(), uids);
        });
    }

    // ---- drafts ------------------------------------------------------------------------

    /**
     * Saves a draft locally (instant, survives a crash) and, when {@code toServer}, also as a
     * copy in the server's Drafts folder so other devices see it. The server part is
     * best effort: offline, the local draft is kept and the copy follows on the next save.
     *
     * @param id the draft being edited, or null for a new one
     * @return the draft's id
     */
    public CompletableFuture<Long> saveDraft(Long id, Draft draft, boolean toServer) {
        return run(() -> {
            long saved = repository.saveDraft(id, accountEmail, draft);
            if (toServer) {
                mirrorDraft(saved, draft);
            }
            return saved;
        });
    }

    private void mirrorDraft(long id, Draft draft) {
        try {
            MessageBuilder.Built built = composer.buildDraft(draft);
            if (built == null) {
                return;
            }
            ensureConnected();
            source.replaceDraft(built.raw(), repository.draftServerId(id));
            repository.setDraftServerId(id, built.messageId());
        } catch (MailException | java.sql.SQLException e) {
            if (e instanceof MailException) {
                connected = false;
            }
            LOG.log(System.Logger.Level.WARNING, "Draft kept locally only: {0}", e.getMessage());
        }
    }

    /** Deletes a draft here and its copy on the server (after sending or discarding). */
    public CompletableFuture<Void> deleteDraft(long id) {
        return run(() -> {
            String serverId = repository.draftServerId(id);
            repository.deleteDraft(id);
            if (serverId != null) {
                try {
                    ensureConnected();
                    source.deleteDraft(serverId);
                } catch (MailException e) {
                    connected = false;
                    LOG.log(System.Logger.Level.WARNING, "Couldn't remove the server copy of a draft: {0}",
                            e.getMessage());
                }
            }
            return null;
        });
    }

    public CompletableFuture<Draft> loadDraft(long id) {
        return run(() -> repository.loadDraft(id));
    }

    public CompletableFuture<List<DraftSummary>> drafts() {
        return run(() -> repository.listDrafts(accountEmail));
    }

    public CompletableFuture<Integer> draftCount() {
        return run(() -> repository.draftCount(accountEmail));
    }

    /**
     * The server's Drafts folder (looked up once), or null. Only asks the server when
     * already connected, so opening a folder offline never waits on a timeout.
     */
    public CompletableFuture<String> draftsFolder() {
        return run(() -> {
            if (!draftsFolderKnown && connected) {
                try {
                    draftsFolderName = source.draftsFolder();
                    draftsFolderKnown = true;
                } catch (MailException e) {
                    connected = false;
                    return null; // try again next time
                }
            }
            return draftsFolderName;
        });
    }

    /**
     * Opens a draft from the server's Drafts folder (e.g. started on your phone) for editing:
     * it becomes a local draft linked to that server copy, so saving or sending replaces it.
     */
    public CompletableFuture<Long> openServerDraft(ParsedMessage m) {
        return run(() -> {
            String serverId = m.envelope().messageId();
            Long existing = serverId == null ? null : repository.findDraftByServerId(accountEmail, serverId);
            Draft d = new Draft(
                    String.join(", ", m.envelope().to()),
                    String.join(", ", m.envelope().cc()),
                    m.envelope().subject() == null ? "" : m.envelope().subject(),
                    Replies.plainText(m),
                    m.attachments(),
                    null,
                    m.envelope().references());
            long id = repository.saveDraft(existing, accountEmail, d);
            if (serverId != null) {
                repository.setDraftServerId(id, serverId);
            }
            return id;
        });
    }

    /**
     * Copy in the Sent folder, then sync that folder so the list shows it.
     * The mail already went out, so a failure here is reported, not thrown.
     *
     * @return null when the copy is in the cache, otherwise a short reason
     */
    private String saveToSent(byte[] raw) {
        if (mailThread.isShutdown()) {
            return "the Sent copy wasn't saved"; // closing the app
        }
        try {
            return run(() -> {
                ensureConnected();
                String folder;
                try {
                    folder = source.appendToSent(raw);
                } catch (MailException e) {
                    connected = false;
                    throw e;
                }
                if (folder == null) {
                    return "this server has no Sent folder";
                }
                SyncReport.FolderResult synced = sync.syncFolder(folder);
                return synced.error() == null ? null : "saved on the server, press F5 to see it";
            }).join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            LOG.log(System.Logger.Level.WARNING, "Couldn't save a copy in Sent: {0}", cause.getMessage());
            return cause.getMessage() == null ? "the Sent copy wasn't saved" : cause.getMessage();
        }
    }

    /** Connects, or reconnects when the server has quietly dropped the connection meanwhile. */
    private void ensureConnected() throws MailException {
        if (!connected || !source.isAlive()) {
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
