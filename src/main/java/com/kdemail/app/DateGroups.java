package com.kdemail.app;

import com.kdemail.store.CachedMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a newest-first message list into Unread and Read. Each group keeps that
 * date order. A group with no messages is left out.
 */
public final class DateGroups {

    public sealed interface Row permits Header, Item {
    }

    public record Header(String label, int count) implements Row {
    }

    public record Item(CachedMessage message) implements Row {
    }

    private DateGroups() {
    }

    public static List<Row> group(List<CachedMessage> newestFirst) {
        List<CachedMessage> unread = new ArrayList<>();
        List<CachedMessage> read = new ArrayList<>();
        for (CachedMessage m : newestFirst) {
            (m.seen() ? read : unread).add(m);
        }
        List<Row> rows = new ArrayList<>();
        add(rows, "Unread", unread);
        add(rows, "Read", read);
        return rows;
    }

    private static void add(List<Row> rows, String label, List<CachedMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }
        rows.add(new Header(label, messages.size()));
        for (CachedMessage m : messages) {
            rows.add(new Item(m));
        }
    }
}
