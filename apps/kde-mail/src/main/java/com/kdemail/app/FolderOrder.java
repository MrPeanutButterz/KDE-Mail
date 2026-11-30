package com.kdemail.app;

import com.kdemail.store.FolderState;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Sorts and names folders the way a mail client shows them: Inbox, the standard ones, then the rest. */
public final class FolderOrder {

    private static final List<String> STANDARD =
            List.of("inbox", "starred", "flagged", "sent", "drafts", "archive", "junk", "spam", "trash");

    private FolderOrder() {
    }

    public static List<FolderState> sort(List<FolderState> folders) {
        return folders.stream()
                .sorted(Comparator.comparingInt((FolderState f) -> rank(f.fullName()))
                        .thenComparing(f -> f.fullName().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /**
     * "INBOX" becomes "Inbox"; "Archive/2025" becomes "2025". Servers that keep every folder
     * under the inbox with a dot as separator ("INBOX.Sent", "INBOX.Clients.2025") show
     * just the last part too.
     */
    public static String displayName(String fullName) {
        if (fullName.equalsIgnoreCase("INBOX")) {
            return "Inbox";
        }
        String name = fullName;
        boolean dotted = name.regionMatches(true, 0, "INBOX.", 0, 6);
        if (dotted || name.regionMatches(true, 0, "INBOX/", 0, 6)) {
            name = name.substring(6);
        }
        int cut = dotted ? Math.max(name.lastIndexOf('/'), name.lastIndexOf('.')) : name.lastIndexOf('/');
        return cut >= 0 && cut < name.length() - 1 ? name.substring(cut + 1) : name;
    }

    private static int rank(String fullName) {
        String name = displayName(fullName).toLowerCase(Locale.ROOT);
        for (int i = 0; i < STANDARD.size(); i++) {
            if (name.startsWith(STANDARD.get(i))) {
                return i;
            }
        }
        return STANDARD.size();
    }
}
