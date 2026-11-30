package com.kdemail.app;

import com.kdemail.mail.Draft;
import com.kdemail.mail.Envelope;
import com.kdemail.mail.ParsedMessage;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Builds the draft for Reply, Reply all and Forward. */
public final class Replies {

    private static final Pattern REPLY_PREFIX = Pattern.compile("(?i)^\\s*(re|aw|antw|sv)\\s*:.*");
    private static final Pattern FORWARD_PREFIX = Pattern.compile("(?i)^\\s*(fwd?|doorst|wg)\\s*:.*");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE d MMM yyyy 'at' HH:mm", Locale.ENGLISH);

    private static final String LINE_MARK = "[[kd-newline]]";

    private Replies() {
    }

    /**
     * @param self the account's own address, left out of Reply all
     * @param all  Reply all: everyone in To and Cc goes in Cc, except you
     */
    public static Draft reply(ParsedMessage m, String self, boolean all) {
        Envelope e = m.envelope();
        List<String> to = e.replyTo().isEmpty() && e.from() != null ? List.of(e.from()) : e.replyTo();

        String cc = "";
        if (all) {
            Map<String, String> others = new LinkedHashMap<>();
            for (String a : concat(e.to(), e.cc())) {
                String email = Addresses.email(a);
                if (email != null && !email.equalsIgnoreCase(self) && !containsEmail(to, email)) {
                    others.putIfAbsent(email, a);
                }
            }
            cc = String.join(", ", others.values());
        }

        String quote = quote(plainText(m));
        String header = "On " + (e.date() == null ? "an earlier date"
                : WHEN.format(e.date().atZoneSameInstant(ZoneId.systemDefault())))
                + ", " + (e.from() == null ? "the sender" : e.from()) + " wrote:";

        return new Draft(
                String.join(", ", to),
                cc,
                reSubject(e.subject()),
                "\n\n" + header + "\n" + quote,
                List.of(),
                e.messageId(),
                references(e));
    }

    /** Forward with the original's text quoted underneath and its attachments included. */
    public static Draft forward(ParsedMessage m) {
        Envelope e = m.envelope();
        StringBuilder body = new StringBuilder("\n\n---------- Forwarded message ----------\n");
        if (e.from() != null) {
            body.append("From: ").append(e.from()).append('\n');
        }
        if (e.date() != null) {
            body.append("Date: ").append(WHEN.format(e.date().atZoneSameInstant(ZoneId.systemDefault()))).append('\n');
        }
        body.append("Subject: ").append(e.subject() == null ? "" : e.subject()).append('\n');
        if (!e.to().isEmpty()) {
            body.append("To: ").append(String.join(", ", e.to())).append('\n');
        }
        body.append('\n').append(plainText(m));
        return new Draft("", "", fwdSubject(e.subject()), body.toString(), m.attachments(), null, null);
    }

    static String reSubject(String subject) {
        String s = subject == null ? "" : subject.strip();
        return REPLY_PREFIX.matcher(s).matches() ? s : "Re: " + s;
    }

    static String fwdSubject(String subject) {
        String s = subject == null ? "" : subject.strip();
        return FORWARD_PREFIX.matcher(s).matches() ? s : "Fwd: " + s;
    }

    /** The original's References plus its own Message-ID, so mail apps thread the reply. */
    static String references(Envelope e) {
        String refs = e.references() == null ? "" : e.references().strip();
        if (e.messageId() == null) {
            return refs.isEmpty() ? null : refs;
        }
        return refs.isEmpty() ? e.messageId().strip() : refs + " " + e.messageId().strip();
    }

    static String quote(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.strip().split("\\r?\\n", -1)) {
            sb.append(line.startsWith(">") ? ">" : "> ").append(line).append('\n');
        }
        return sb.toString();
    }

    /** The message as plain text: its text part, or its HTML reduced to text. */
    public static String plainText(ParsedMessage m) {
        if (m.text() != null && !m.text().isBlank()) {
            return m.text().replace("\r\n", "\n");
        }
        if (m.html() == null) {
            return "";
        }
        Document doc = Jsoup.parse(m.html());
        doc.select("script, style, head").remove();
        // text() collapses the HTML's own line wrapping; the markers bring back real line breaks.
        doc.select("br").after(LINE_MARK);
        doc.select("p, div, tr, li, h1, h2, h3, h4, h5, h6, blockquote, table").after(LINE_MARK);
        String text = doc.body().text().replace(LINE_MARK, "\n");
        return text.replaceAll("[ \\t\\u00A0]+", " ")
                .replaceAll(" *\\n *", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    private static boolean containsEmail(List<String> list, String email) {
        for (String a : list) {
            if (email.equalsIgnoreCase(Addresses.email(a))) {
                return true;
            }
        }
        return false;
    }
}
