package com.kdemail.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.scene.Scene;

/**
 * Light or dark. AtlantaFX's Primer theme styles the standard controls (dialogs, buttons,
 * scroll bars); {@code linear.css} switches its own colours on the {@code dark} style class.
 */
enum Theme {
    LIGHT, DARK;

    static Theme parse(String value) {
        return "dark".equalsIgnoreCase(value) ? DARK : LIGHT;
    }

    String key() {
        return this == DARK ? "dark" : "light";
    }

    Theme other() {
        return this == DARK ? LIGHT : DARK;
    }

    void apply(Scene scene) {
        Application.setUserAgentStylesheet(this == DARK
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());
        scene.getRoot().getStyleClass().remove("dark");
        if (this == DARK) {
            scene.getRoot().getStyleClass().add("dark");
        }
    }
}
