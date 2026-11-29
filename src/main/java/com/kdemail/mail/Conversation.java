package com.kdemail.mail;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which messages belong to one conversation. A message points at its parent with
 * In-Reply-To; References on the opened message lists the older ones.
 */
public final class Conversation {

    private static final Pattern ID = Pattern.compile("<[^>\\s>]+>");
    private static final int HOPS = 8;

    private Conversation() {
    }

    /** The first Message-ID in {@code raw}, lower-cased, or null. */
    public static String normalize(String raw) {
        List<String> ids = ids(raw);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** The message this one replies to: the last id in References. */
    public static String parent(String references) {
        List<String> ids = ids(references);
        return ids.isEmpty() ? null : ids.get(ids.size() - 1);
    }

    /** Every {@code <id>} in a header, in order, lower-cased, without duplicates. */
    public static List<String> ids(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Matcher matcher = ID.matcher(raw);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        while (matcher.find()) {
            out.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(out);
    }

    /**
     * Walks parent and child links from {@code seeds}. {@code lookup} returns every cached
     * message whose id or parent is in the set it is given.
     * Newest message first.
     */
    public static List<ThreadMessage> collect(Collection<String> seeds,
                                               Function<Set<String>, List<ThreadMessage>> lookup) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String seed : seeds) {
            if (seed == null) {
                continue;
            }
            ids.addAll(ids(seed));
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<String, ThreadMessage> found = new LinkedHashMap<>();
        for (int hop = 0; hop < HOPS; hop++) {
            boolean grew = false;
            List<ThreadMessage> batch = lookup.apply(Set.copyOf(ids));
            if (batch == null) {
                break;
            }
            for (ThreadMessage message : batch) {
                String key = message.folderId() + ":" + message.uid();
                if (!found.containsKey(key)) {
                    found.put(key, message);
                    grew = true;
                }
                String messageId = normalize(message.messageId());
                String parent = normalize(message.inReplyTo());
                if (messageId != null && ids.add(messageId)) {
                    grew = true;
                }
                if (parent != null && ids.add(parent)) {
                    grew = true;
                }
            }
            if (!grew) {
                break;
            }
        }
        List<ThreadMessage> out = new ArrayList<>(found.values());
        out.sort(Comparator.comparing(ThreadMessage::sentAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Comparator.comparingLong(ThreadMessage::uid).reversed()));
        return out;
    }
}
