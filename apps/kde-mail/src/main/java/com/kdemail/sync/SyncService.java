package com.kdemail.sync;

import com.kdemail.mail.FolderSnapshot;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MailSource;
import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Brings the local cache up to date with the server, folder by folder.
 *
 * <p>Per folder: compare UIDVALIDITY (if it changed, the cached UIDs mean nothing and the
 * folder is resynced), then fetch only messages with a UID above the highest one cached.
 * A failing folder is reported and skipped so the others still sync.
 *
 * <p>Runs on a background thread; never call it from the UI thread.
 */
public final class SyncService {

    private final String accountEmail;
    private final MailSource source;
    private final MailRepository repository;

    public SyncService(String accountEmail, MailSource source, MailRepository repository) {
        this.accountEmail = accountEmail;
        this.source = source;
        this.repository = repository;
    }

    public SyncReport syncAll() throws MailException, SQLException {
        List<SyncReport.FolderResult> results = new ArrayList<>();
        for (String folder : source.listFolders()) {
            results.add(syncFolder(folder));
        }
        return new SyncReport(results);
    }

    /**
     * Brings read/unread and stars of the cached messages in line with the server, and drops
     * the ones deleted elsewhere. Best effort: a failure here doesn't fail the folder.
     */
    private void syncFlags(String folder, long folderId) throws SQLException {
        long fromUid = repository.minCachedUid(folderId);
        if (fromUid <= 0) {
            return;
        }
        try {
            Map<Long, MailSource.FlagState> flags = source.fetchFlags(folder, fromUid);
            if (flags != null) {
                repository.reconcile(folderId, fromUid, flags);
            }
        } catch (MailException e) {
            // next sync tries again
        }
    }

    public SyncReport.FolderResult syncFolder(String folder) throws SQLException {
        FolderState state = repository.ensureFolder(accountEmail, folder);
        try {
            FolderSnapshot snap = source.fetchNewHeaders(folder, state.uidValidity(), state.highestUid());
            repository.applySync(state.id(), snap.uidValidity(), snap.uidValidityChanged(),
                    snap.newMessages(), snap.unreadCount());
            if (!snap.uidValidityChanged()) {
                syncFlags(folder, state.id());
            }
            return SyncReport.FolderResult.ok(folder, snap.newMessages().size(), snap.uidValidityChanged());
        } catch (MailException e) {
            return SyncReport.FolderResult.failed(folder, e.getMessage());
        }
    }
}
