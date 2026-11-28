package com.kdemail.sync;

import java.util.List;

/** Outcome of one sync run, per folder. */
public record SyncReport(List<FolderResult> folders) {

    public int totalNew() {
        return folders.stream().mapToInt(FolderResult::newMessages).sum();
    }

    public List<FolderResult> failures() {
        return folders.stream().filter(f -> f.error() != null).toList();
    }

    public record FolderResult(String folder, int newMessages, boolean wasReset, String error) {

        static FolderResult ok(String folder, int newMessages, boolean wasReset) {
            return new FolderResult(folder, newMessages, wasReset, null);
        }

        static FolderResult failed(String folder, String error) {
            return new FolderResult(folder, 0, false, error);
        }
    }
}
