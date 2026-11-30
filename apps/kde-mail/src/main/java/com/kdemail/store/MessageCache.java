package com.kdemail.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Raw messages (.eml) on disk, downloaded the first time a message is opened.
 *
 * <p>Files are named {@code <folderId>/<uidValidity>-<uid>.eml}: when a folder's
 * UIDVALIDITY changes, old files simply stop matching instead of showing the wrong mail.
 */
public final class MessageCache {

    private final Path root;

    public MessageCache(Path root) {
        this.root = root;
    }

    /** {@code ~/.kdemail/messages}. */
    public static MessageCache openDefault() {
        return new MessageCache(Path.of(System.getProperty("user.home"), ".kdemail", "messages"));
    }

    /** The cached bytes, or null when not downloaded yet. */
    public byte[] read(FolderState folder, long uid) throws IOException {
        Path file = file(folder, uid);
        return Files.exists(file) ? Files.readAllBytes(file) : null;
    }

    /** Writes via a temp file and a move, so a crash never leaves half a message. */
    public void write(FolderState folder, long uid, byte[] raw) throws IOException {
        Path file = file(folder, uid);
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "msg", ".tmp");
        try {
            Files.write(tmp, raw);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Removes every downloaded message of these folders (when a mailbox is removed). */
    public void deleteFolders(java.util.List<Long> folderIds) throws IOException {
        for (long id : folderIds) {
            Path dir = root.resolve(String.valueOf(id));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (java.util.stream.Stream<Path> files = Files.list(dir)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    Files.deleteIfExists(f);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    private Path file(FolderState folder, long uid) {
        return root.resolve(String.valueOf(folder.id())).resolve(folder.uidValidity() + "-" + uid + ".eml");
    }
}
