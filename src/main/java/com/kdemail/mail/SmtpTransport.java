package com.kdemail.mail;

import com.kdemail.config.AccountConfig;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;

import java.io.ByteArrayInputStream;
import java.util.Properties;

/**
 * SMTP with Angus Mail. Port 465 uses TLS from the first byte (SMTPS); any other port,
 * normally 587, must upgrade with STARTTLS: plain-text sending is never allowed.
 * One connection per send.
 */
public final class SmtpTransport implements MailTransport {

    private final AccountConfig account;

    public SmtpTransport(AccountConfig account) {
        this.account = account;
    }

    @Override
    public void send(byte[] raw) throws SendException {
        Session session = session();
        Transport transport = null;
        try {
            // Parsed from the bytes as they are: sendMessage doesn't call saveChanges(),
            // so the Message-ID stays the one stored in Sent and the Outbox.
            MimeMessage message = new MimeMessage(session, new ByteArrayInputStream(raw));
            transport = connect(session);
            transport.sendMessage(message, message.getAllRecipients());
        } catch (AuthenticationFailedException e) {
            throw new SendException("The SMTP server refused the login. Check the password.", true, e);
        } catch (SendFailedException e) {
            throw new SendException("The server didn't accept the recipients: " + e.getMessage(), false, e);
        } catch (MessagingException e) {
            throw new SendException("Couldn't reach the SMTP server: " + e.getMessage(), true, e);
        } finally {
            closeQuietly(transport);
        }
    }

    /** Logs in and out without sending anything, to check the settings when adding a mailbox. */
    public void checkLogin() throws SendException {
        Transport transport = null;
        try {
            transport = connect(session());
        } catch (AuthenticationFailedException e) {
            throw new SendException("The SMTP server refused the login. Check the password.", false, e);
        } catch (MessagingException e) {
            throw new SendException("Couldn't reach " + account.smtpHost() + ": " + e.getMessage(), true, e);
        } finally {
            closeQuietly(transport);
        }
    }

    private Transport connect(Session session) throws MessagingException {
        Transport transport = session.getTransport(protocol());
        transport.connect(account.smtpHost(), account.smtpPort(), account.username(), new String(account.password()));
        return transport;
    }

    private String protocol() {
        return account.smtpPort() == 465 ? "smtps" : "smtp";
    }

    private Session session() throws SendException {
        if (account.smtpHost() == null || account.smtpHost().isBlank()) {
            throw new SendException("No SMTP server set for " + account.email() + ".", false, null);
        }
        boolean smtps = account.smtpPort() == 465;
        String protocol = smtps ? "smtps" : "smtp";
        String prefix = "mail." + protocol + ".";

        Properties props = new Properties();
        props.put(prefix + "host", account.smtpHost());
        props.put(prefix + "port", String.valueOf(account.smtpPort()));
        props.put(prefix + "auth", "true");
        props.put(prefix + "ssl.checkserveridentity", "true");
        props.put(prefix + "connectiontimeout", "15000");
        props.put(prefix + "timeout", "60000");
        props.put(prefix + "writetimeout", "60000");
        if (!smtps) {
            props.put(prefix + "starttls.enable", "true");
            props.put(prefix + "starttls.required", "true");
        }

        return Session.getInstance(props);
    }

    private static void closeQuietly(Transport transport) {
        if (transport != null) {
            try {
                transport.close();
            } catch (MessagingException ignored) {
                // already sent or already failed
            }
        }
    }
}
