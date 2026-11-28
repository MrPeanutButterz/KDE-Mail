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
        // The tray notifier starts AWT, whose threads can keep the JVM alive after the window closes.
        System.exit(0);
    }

    private Launcher() {
    }
}
