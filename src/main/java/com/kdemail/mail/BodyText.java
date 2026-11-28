package com.kdemail.mail;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Pulls readable plain text out of a MIME message.
 *
 * <p>Until the sanitised HTML view lands (milestone 5), HTML mail is reduced to text here.
 * The result is shown in a plain text control, so scripts, styles and remote images in the
 * mail never run or load.
 */
public final class BodyText {

    private static final Pattern SCRIPT_OR_STYLE =
            Pattern.compile("(?is)<(script|style|head)\\b.*?</\\1\\s*>");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern LINE_BREAK =
            Pattern.compile("(?i)<br\\s*/?>|</(p|div|tr|li|h[1-6]|table|blockquote)\\s*>");
    private static final Pattern TAG = Pattern.compile("(?s)<[^>]*>");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?)([0-9a-fA-F]+);");
    private static final Pattern SPACES = Pattern.compile("[ \\t\\x0B\\f\\u00A0]+");
    private static final Pattern BLANK_LINES = Pattern.compile("\\n\\s*\\n\\s*\\n+");

    private BodyText() {
    }

    /** Text of the part, or null when it holds no text (e.g. only attachments). */
    public static String extract(Part part) throws MessagingException, IOException {
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
            return null;
        }
        if (part.isMimeType("text/plain")) {
            return content(part);
        }
        if (part.isMimeType("text/html")) {
            return htmlToText(content(part));
        }
        if (part.isMimeType("multipart/alternative")) {
            Multipart mp = (Multipart) part.getContent();
            String html = null;
            for (int i = 0; i < mp.getCount(); i++) {
                BodyPart bp = mp.getBodyPart(i);
                if (bp.isMimeType("text/plain")) {
                    return content(bp);
                }
                if (html == null) {
                    html = extract(bp);
                }
            }
            return html;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) part.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                String text = extract(mp.getBodyPart(i));
                if (text != null && !text.isBlank()) {
                    return text;
                }
            }
            return null;
        }
        if (part.isMimeType("message/rfc822")) {
            return extract((Part) part.getContent());
        }
        return null;
    }

    private static String content(Part part) throws MessagingException, IOException {
        Object c = part.getContent();
        if (c instanceof String s) {
            return s;
        }
        try (InputStream in = part.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Turns HTML into readable plain text. Deliberately simple: this is a stopgap, not a renderer. */
    public static String htmlToText(String html) {
        if (html == null) {
            return null;
        }
        String s = SCRIPT_OR_STYLE.matcher(html).replaceAll("");
        s = COMMENT.matcher(s).replaceAll("");
        s = LINE_BREAK.matcher(s).replaceAll("\n");
        s = TAG.matcher(s).replaceAll("");
        s = decodeEntities(s);
        s = SPACES.matcher(s).replaceAll(" ");
        s = s.replaceAll(" *\\n *", "\n");
        s = BLANK_LINES.matcher(s).replaceAll("\n\n");
        return s.strip();
    }

    private static String decodeEntities(String s) {
        s = NUMERIC_ENTITY.matcher(s).replaceAll(r -> {
            try {
                int cp = Integer.parseInt(r.group(2), r.group(1).isEmpty() ? 10 : 16);
                return Character.isValidCodePoint(cp)
                        ? java.util.regex.Matcher.quoteReplacement(new String(Character.toChars(cp)))
                        : "";
            } catch (NumberFormatException e) {
                return "";
            }
        });
        return s.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }
}
