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

    /** "INBOX" becomes "Inbox"; "[Gmail]/Sent Mail" becomes "Sent Mail". */
    public static String displayName(String fullName) {
        if (fullName.equalsIgnoreCase("INBOX")) {
            return "Inbox";
        }
        int slash = fullName.lastIndexOf('/');
        return slash >= 0 && slash < fullName.length() - 1 ? fullName.substring(slash + 1) : fullName;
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
