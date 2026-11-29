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
     * Loads an account from a properties file with keys {@code email}, {@code name}
     * (shown as the sender, optional), {@code username}
     * (defaults to email), {@code imap.host}, {@code imap.port} (default 993),
     * {@code smtp.host} and {@code smtp.port} (default 587).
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
                    "Set the " + PASSWORD_ENV + " environment variable (an app password for IMAP).");
        }
        return new AccountConfig(
                email,
                p.getProperty("name", "").trim(),
                p.getProperty("username", email).trim(),
                required(p, "imap.host", file),
                Integer.parseInt(p.getProperty("imap.port", "993").trim()),
                p.getProperty("smtp.host", "").trim(),
                Integer.parseInt(p.getProperty("smtp.port", "587").trim()),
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
