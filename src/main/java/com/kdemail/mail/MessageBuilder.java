package com.kdemail.mail;

import com.kdemail.config.AccountConfig;
import jakarta.activation.DataHandler;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.Date;
import java.util.Properties;

/**
 * Turns a {@link Draft} into the exact bytes that get sent. The same bytes go to SMTP,
 * to the Sent folder and, when sending fails, to the Outbox, so all three match.
 */
public final class MessageBuilder {

    private MessageBuilder() {
    }

    /** The bytes of a draft copy, and its Message-ID so the copy can be replaced later. */
    public record Built(byte[] raw, String messageId) {
    }

    /** A message ready to send: every address must be valid and there must be a recipient. */
    public static byte[] build(AccountConfig account, Draft draft) throws MailException {
        InternetAddress[] to = parse(draft.to());
        InternetAddress[] cc = parse(draft.cc());
        if (to.length == 0 && cc.length == 0) {
            throw new MailException("Add at least one recipient.", null);
        }
        return build(account, draft, to, cc).raw();
    }

    /**
     * A copy for the server's Drafts folder. Half-typed addresses are fine here: anything
     * that doesn't parse yet is simply left out of the copy (it stays in the local draft).
     */
    public static Built buildDraft(AccountConfig account, Draft draft) throws MailException {
        return build(account, draft, lenient(draft.to()), lenient(draft.cc()));
    }

    private static Built build(AccountConfig account, Draft draft, InternetAddress[] to, InternetAddress[] cc)
            throws MailException {
        try {
            Properties props = new Properties();
            props.put("mail.from", account.email()); // the Message-ID uses this domain
            MimeMessage m = new MimeMessage(Session.getInstance(props));
            m.setFrom(from(account));
            if (to.length > 0) {
                m.setRecipients(Message.RecipientType.TO, to);
            }
            if (cc.length > 0) {
                m.setRecipients(Message.RecipientType.CC, cc);
            }
            m.setSubject(draft.subject() == null ? "" : draft.subject(), "UTF-8");
            m.setSentDate(new Date());
            if (draft.inReplyTo() != null && !draft.inReplyTo().isBlank()) {
                m.setHeader("In-Reply-To", draft.inReplyTo().strip());
            }
            if (draft.references() != null && !draft.references().isBlank()) {
                m.setHeader("References", draft.references().strip());
            }

            String body = draft.body() == null ? "" : draft.body();
            if (draft.attachments().isEmpty()) {
                m.setText(body, "UTF-8");
            } else {
                MimeMultipart mixed = new MimeMultipart("mixed");
                MimeBodyPart text = new MimeBodyPart();
                text.setText(body, "UTF-8");
                mixed.addBodyPart(text);
                for (ParsedMessage.Attachment a : draft.attachments()) {
                    MimeBodyPart part = new MimeBodyPart();
                    part.setDataHandler(new DataHandler(new ByteArrayDataSource(a.data(), a.mimeType())));
                    part.setFileName(a.fileName());
                    part.setDisposition(Part.ATTACHMENT);
                    mixed.addBodyPart(part);
                }
                m.setContent(mixed);
            }
            m.saveChanges(); // adds Message-ID, MIME-Version and encodings

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            m.writeTo(out);
            return new Built(out.toByteArray(), m.getMessageID());
        } catch (MessagingException | IOException e) {
            throw new MailException("Could not build the message: " + e.getMessage(), e);
        }
    }

    private static InternetAddress from(AccountConfig account) throws AddressException, UnsupportedEncodingException {
        String name = account.displayName();
        return name == null || name.isBlank()
                ? new InternetAddress(account.email(), true)
                : new InternetAddress(account.email(), name, "UTF-8");
    }

    private static InternetAddress[] lenient(String list) {
        if (list == null || list.isBlank()) {
            return new InternetAddress[0];
        }
        java.util.List<InternetAddress> ok = new java.util.ArrayList<>();
        for (String part : list.replace(';', ',').split(",")) {
            try {
                InternetAddress a = new InternetAddress(part.strip(), true);
                a.validate();
                ok.add(a);
            } catch (AddressException e) {
                // not finished yet; skip in the server copy
            }
        }
        return ok.toArray(new InternetAddress[0]);
    }

    /** Strict parsing, so a typo is caught before anything is sent. */
    static InternetAddress[] parse(String list) throws MailException {
        if (list == null || list.isBlank()) {
            return new InternetAddress[0];
        }
        try {
            InternetAddress[] parsed = InternetAddress.parse(list.replace(';', ',').strip().replaceAll("[,\\s]+$", ""), true);
            for (InternetAddress a : parsed) {
                a.validate();
            }
            return parsed;
        } catch (AddressException e) {
            throw new MailException("Not a valid address: " + list.strip(), e);
        }
    }
}
