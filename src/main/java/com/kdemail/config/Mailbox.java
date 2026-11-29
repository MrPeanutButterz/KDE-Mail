package com.kdemail.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

/**
 * A TransIP mailbox as stored in the app (H2). The password is never part of it: that
 * lives in the operating system's keychain, see {@link PasswordStore}.
 */
public record Mailbox(
        String email,
        String displayName,
        String username,
        String imapHost,
        int imapPort,
        String smtpHost,
        int smtpPort) {

    public Mailbox {
        email = email.strip().toLowerCase(Locale.ROOT);
        displayName = displayName == null ? "" : displayName.strip();
        // TransIP logs in with the address itself: keep it identical to the (lower-cased) email.
        username = username == null || username.isBlank() || username.strip().equalsIgnoreCase(email)
                ? email : username.strip();
    }

    /** A TransIP mailbox with the standard servers. */
    public static Mailbox transip(String email, String displayName) {
        return new Mailbox(email, displayName, email, AccountConfig.TRANSIP_IMAP, 993, AccountConfig.TRANSIP_SMTP, 465);
    }

    public Mailbox withDisplayName(String name) {
        return new Mailbox(email, name, username, imapHost, imapPort, smtpHost, smtpPort);
    }

    /** Everything needed to connect. */
    public AccountConfig withPassword(char[] password) {
        return new AccountConfig(email, displayName, username, imapHost, imapPort, smtpHost, smtpPort, password);
    }

    /** "Jane Doe" or, without a name, the address. */
    public String label() {
        return displayName.isBlank() ? email : displayName;
    }

    /** The old single-account file ({@code ~/.kdemail/account.properties}), for the one-time move into the app. */
    public static Mailbox fromProperties(Path file) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        String email = p.getProperty("email");
        if (email == null || email.isBlank()) {
            throw new IOException("No email in " + file);
        }
        return new Mailbox(email, p.getProperty("name", ""), p.getProperty("username", email),
                p.getProperty("imap.host", AccountConfig.TRANSIP_IMAP).strip(),
                Integer.parseInt(p.getProperty("imap.port", "993").strip()),
                p.getProperty("smtp.host", AccountConfig.TRANSIP_SMTP).strip(),
                Integer.parseInt(p.getProperty("smtp.port", "465").strip()));
    }
}
