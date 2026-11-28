package com.kdemail.mail;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SPF, DKIM and DMARC verdicts from the {@code Authentication-Results} header.
 *
 * <p>Only the topmost header counts: that one is added by your own provider when the
 * mail arrives. Headers further down were already in the message and could be forged
 * by the sender.
 *
 * @param spf   e.g. "pass", "fail", "softfail", or null when not reported
 * @param dkim  e.g. "pass", "fail", or null
 * @param dmarc e.g. "pass", "fail", or null
 */
public record AuthResults(String spf, String dkim, String dmarc) {

    public static final AuthResults NONE = new AuthResults(null, null, null);

    private static final Pattern RESULT = Pattern.compile("(?i)\\b(spf|dkim|dmarc)\\s*=\\s*([a-z]+)");

    /** Parses the topmost header value; null or blank gives {@link #NONE}. */
    public static AuthResults parse(String topmostHeader) {
        if (topmostHeader == null || topmostHeader.isBlank()) {
            return NONE;
        }
        String spf = null;
        String dkim = null;
        String dmarc = null;
        Matcher m = RESULT.matcher(topmostHeader);
        while (m.find()) {
            String method = m.group(1).toLowerCase(Locale.ROOT);
            String result = m.group(2).toLowerCase(Locale.ROOT);
            switch (method) {
                case "spf" -> spf = spf == null ? result : spf;
                // A message can carry several DKIM signatures; one passing one is enough.
                case "dkim" -> dkim = dkim == null || "pass".equals(result) ? result : dkim;
                case "dmarc" -> dmarc = dmarc == null ? result : dmarc;
                default -> { }
            }
        }
        return new AuthResults(spf, dkim, dmarc);
    }

    public boolean reported() {
        return spf != null || dkim != null || dmarc != null;
    }

    /** True when something explicitly failed: the sender may not be who they say. */
    public boolean suspicious() {
        return isFail(dmarc) || isFail(spf) || isFail(dkim);
    }

    private static boolean isFail(String r) {
        return "fail".equals(r) || "softfail".equals(r) || "permerror".equals(r);
    }

    /** "SPF pass · DKIM pass · DMARC pass", or a note when the server reported nothing. */
    public String summary() {
        if (!reported()) {
            return "Sender not verified (no authentication results)";
        }
        StringBuilder sb = new StringBuilder();
        append(sb, "SPF", spf);
        append(sb, "DKIM", dkim);
        append(sb, "DMARC", dmarc);
        return sb.toString();
    }

    private static void append(StringBuilder sb, String name, String value) {
        if (value == null) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append("  ·  ");
        }
        sb.append(name).append(' ').append(value);
    }
}
