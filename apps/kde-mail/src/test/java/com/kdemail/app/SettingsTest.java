package com.kdemail.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingsTest {

    @Test
    void savedValuesSurviveARestart(@TempDir Path dir) {
        Path file = dir.resolve("kdemail").resolve("settings.properties");
        new Settings(file).set("theme", "dark");

        assertEquals("dark", new Settings(file).get("theme", "light"));
        assertEquals("light", new Settings(dir.resolve("missing.properties")).get("theme", "light"));
    }
}
