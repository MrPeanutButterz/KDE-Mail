package com.kdemail;

import com.kdemail.ui.MailApp;
import javafx.application.Application;

/**
 * Starts the desktop app. A separate launcher (not a subclass of Application) lets the
 * app run from the plain classpath, e.g. {@code mvn exec:java} or a shaded jar.
 */
public final class Launcher {

    public static void main(String[] args) {
        Application.launch(MailApp.class, args);
    }

    private Launcher() {
    }
}
