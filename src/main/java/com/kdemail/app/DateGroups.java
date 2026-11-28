package com.kdemail.app;

import com.kdemail.store.CachedMessage;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Groups a newest-first message list under Today / Yesterday / This week / This month / Older. */
public final class DateGroups {

    public sealed interface Row permits Header, Item {
    }

    public record Header(String label, int count) implements Row {
    }

    public record Item(CachedMessage message) implements Row {
    }

    private DateGroups() {
    }

    public static List<Row> group(List<CachedMessage> newestFirst, LocalDate today, ZoneId zone) {
        List<Row> rows = new ArrayList<>();
        String current = null;
        int headerIndex = -1;
        int count = 0;
        for (CachedMessage m : newestFirst) {
            String label = label(m.sentAt(), today, zone);
            if (!label.equals(current)) {
                if (headerIndex >= 0) {
                    rows.set(headerIndex, new Header(current, count));
                }
                current = label;
                headerIndex = rows.size();
                rows.add(new Header(label, 0));
                count = 0;
            }
            rows.add(new Item(m));
            count++;
        }
        if (headerIndex >= 0) {
            rows.set(headerIndex, new Header(current, count));
        }
        return rows;
    }

    static String label(OffsetDateTime sentAt, LocalDate today, ZoneId zone) {
        if (sentAt == null) {
            return "No date";
        }
        LocalDate d = sentAt.atZoneSameInstant(zone).toLocalDate();
        long days = ChronoUnit.DAYS.between(d, today);
        if (days <= 0) {
            return "Today";
        }
        if (days == 1) {
            return "Yesterday";
        }
        if (days < 7) {
            return "This week";
        }
        if (d.getYear() == today.getYear() && d.getMonth() == today.getMonth()) {
            return "This month";
        }
        return "Older";
    }
}
