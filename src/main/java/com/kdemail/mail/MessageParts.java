package com.kdemail.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimePart;
import jakarta.mail.internet.MimeUtility;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Takes a raw message apart: the HTML and plain-text bodies, attachments, inline images
 * (referenced from the HTML as {@code cid:}) and the authentication results. Works
 * offline on the cached .eml bytes.
 */
public final class MessageParts {

    private MessageParts() {
    }

    public static ParsedMessage parse(byte[] raw) throws MailException {
        try {
            MimeMessage message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(raw));
            Collector c = new Collector();
            c.walk(message);
            String[] auth = message.getHeader("Authentication-Results");
            return new ParsedMessage(c.html, c.text, List.copyOf(c.attachments), Map.copyOf(c.inline),
                    AuthResults.parse(auth == null || auth.length == 0 ? null : auth[0]),
                    envelope(message));
        } catch (MessagingException | IOException e) {
            throw new MailException("Could not read this message: " + e.getMessage(), e);
        }
    }

    private static Envelope envelope(MimeMessage m) throws MessagingException {
        java.util.Date sent = m.getSentDate();
        return new Envelope(
                first(addresses(m.getFrom())),
                addresses(m.getReplyTo()),
                addresses(m.getRecipients(jakarta.mail.Message.RecipientType.TO)),
                addresses(m.getRecipients(jakarta.mail.Message.RecipientType.CC)),
                m.getSubject(),
                m.getMessageID(),
                m.getHeader("References", " "),
                sent == null ? null : java.time.OffsetDateTime.ofInstant(sent.toInstant(), java.time.ZoneId.systemDefault()));
    }

    private static List<String> addresses(jakarta.mail.Address[] list) {
        if (list == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (jakarta.mail.Address a : list) {
            out.add(a instanceof jakarta.mail.internet.InternetAddress ia ? ia.toUnicodeString() : a.toString());
        }
        return List.copyOf(out);
    }

    private static String first(List<String> list) {
        return list.isEmpty() ? null : list.get(0);
    }

    private static final class Collector {
        String html;
        String text;
        final List<ParsedMessage.Attachment> attachments = new ArrayList<>();
        final Map<String, ParsedMessage.InlineImage> inline = new HashMap<>();

        void walk(Part p) throws MessagingException, IOException {
            if (p.isMimeType("multipart/*")) {
                Multipart mp = (Multipart) p.getContent();
                for (int i = 0; i < mp.getCount(); i++) {
                    walk(mp.getBodyPart(i));
                }
                return;
            }

            String name = fileName(p);
            if (p.isMimeType("message/rfc822")) {
                attachments.add(new ParsedMessage.Attachment(
                        name == null ? "attached-message.eml" : name, "message/rfc822", bytes(p)));
                return;
            }

            boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(p.getDisposition());
            if (!attachment && name == null && p.isMimeType("text/html") && html == null) {
                html = text(p);
                return;
            }
            if (!attachment && name == null && p.isMimeType("text/plain") && text == null) {
                text = text(p);
                return;
            }
            String cid = contentId(p);
            if (!attachment && cid != null && p.isMimeType("image/*")) {
                inline.put(cid, new ParsedMessage.InlineImage(baseType(p), bytes(p)));
                return;
            }
            attachments.add(new ParsedMessage.Attachment(
                    name == null ? "attachment" : name, baseType(p), bytes(p)));
        }
    }

    private static String fileName(Part p) throws MessagingException {
        String name = p.getFileName();
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            return MimeUtility.decodeText(name); // =?UTF-8?B?...?= style names
        } catch (IOException e) {
            return name;
        }
    }

    private static String contentId(Part p) throws MessagingException {
        if (!(p instanceof MimePart mp)) {
            return null;
        }
        String id = mp.getContentID();
        if (id == null || id.isBlank()) {
            return null;
        }
        id = id.trim();
        if (id.startsWith("<") && id.endsWith(">")) {
            id = id.substring(1, id.length() - 1);
        }
        return id;
    }

    private static String baseType(Part p) {
        try {
            return new ContentType(p.getContentType()).getBaseType().toLowerCase(java.util.Locale.ROOT);
        } catch (MessagingException | RuntimeException e) {
            return "application/octet-stream";
        }
    }

    private static String text(Part p) throws MessagingException, IOException {
        Object c = p.getContent();
        if (c instanceof String s) {
            return s;
        }
        return new String(bytes(p), StandardCharsets.UTF_8);
    }

    private static byte[] bytes(Part p) throws MessagingException, IOException {
        try (InputStream in = p.getInputStream()) {
            return in.readAllBytes();
        }
    }
}
