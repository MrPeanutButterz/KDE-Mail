package com.kdemail.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Small user preferences (like the theme) in {@code ~/.kdemail/settings.properties}. */
public final class Settings {

    private final Path file;
    private final Properties props = new Properties();

    public Settings(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            } catch (IOException e) {
                // unreadable settings: start from defaults
            }
        }
    }

    public static Settings loadDefault() {
        return new Settings(Path.of(System.getProperty("user.home"), ".kdemail", "settings.properties"));
    }

    public String get(String key, String fallback) {
        return props.getProperty(key, fallback);
    }

    /** Sets and saves straight away. A failed save only loses the preference, never mail. */
    public void set(String key, String value) {
        props.setProperty(key, value);
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "KDE Mail settings");
            }
        } catch (IOException e) {
            // keep going with the in-memory value
        }
    }
}
