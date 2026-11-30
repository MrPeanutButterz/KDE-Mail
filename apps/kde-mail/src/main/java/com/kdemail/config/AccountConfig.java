package com.kdemail.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Properties;

/**
 * Connection settings for one mail account.
 *
 * <p>Milestone 1 reads these from a properties file. The password comes from the
 * {@code KDEMAIL_PASSWORD} environment variable so it never sits in a file; the OS
 * keychain replaces this in a later milestone.
 */
public record AccountConfig(
        String email,
        String displayName,
        String username,
        String imapHost,
        int imapPort,
        String smtpHost,
        int smtpPort,
        char[] password) {

    public static final String PASSWORD_ENV = "KDEMAIL_PASSWORD";

    /** TransIP's mail servers: IMAP 993 and SMTP 465, both SSL, username = the email address. */
    public static final String TRANSIP_IMAP = "imap.transip.email";
    public static final String TRANSIP_SMTP = "smtp.transip.email";

    public AccountConfig {
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(imapHost, "imapHost");
        Objects.requireNonNull(password, "password");
    }

    /** Default location: {@code ~/.kdemail/account.properties}. */
    public static Path defaultPath() {
        return Path.of(System.getProperty("user.home"), ".kdemail", "account.properties");
    }

    /**
     * Loads a TransIP account from a properties file. Only {@code email} is required;
     * {@code name} is shown as the sender. The server settings default to TransIP's
     * ({@code imap.transip.email:993} and {@code smtp.transip.email:465}, SSL, the email
     * address as username) and can be overridden with {@code imap.host}, {@code imap.port},
     * {@code smtp.host}, {@code smtp.port} and {@code username}.
     */
    public static AccountConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        String email = required(p, "email", file);
        String password = System.getenv(PASSWORD_ENV);
        if (password == null || password.isBlank()) {
            throw new IllegalStateException(
                    "Set the " + PASSWORD_ENV + " environment variable to the password of your TransIP mailbox.");
        }
        return new AccountConfig(
                email,
                p.getProperty("name", "").trim(),
                p.getProperty("username", email).trim(),
                p.getProperty("imap.host", TRANSIP_IMAP).trim(),
                Integer.parseInt(p.getProperty("imap.port", "993").trim()),
                p.getProperty("smtp.host", TRANSIP_SMTP).trim(),
                Integer.parseInt(p.getProperty("smtp.port", "465").trim()),
                password.toCharArray());
    }

    private static String required(Properties p, String key, Path file) {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Missing '" + key + "' in " + file);
        }
        return v.trim();
    }

    /** Never print the password. */
    @Override
    public String toString() {
        return "AccountConfig[" + email + " imap=" + imapHost + ":" + imapPort
                + " smtp=" + smtpHost + ":" + smtpPort + "]";
    }
}
