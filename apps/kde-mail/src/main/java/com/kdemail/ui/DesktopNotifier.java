package com.kdemail.ui;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * Operating-system notification for new mail, through the system tray (Windows, most
 * Linux desktops). JavaFX has no notification API of its own. On macOS, and anywhere
 * the tray isn't supported, it does nothing and the in-app toast is all you get.
 */
final class DesktopNotifier {

    private TrayIcon icon;
    private boolean unavailable;

    DesktopNotifier() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        unavailable = os.contains("mac");
    }

    void notify(String title, String text) {
        if (unavailable) {
            return;
        }
        EventQueue.invokeLater(() -> {
            try {
                if (icon == null) {
                    if (!SystemTray.isSupported()) {
                        unavailable = true;
                        return;
                    }
                    icon = new TrayIcon(dot(), "KDE Mail");
                    icon.setImageAutoSize(true);
                    SystemTray.getSystemTray().add(icon);
                }
                icon.displayMessage(title, text, TrayIcon.MessageType.NONE);
            } catch (AWTException | RuntimeException e) {
                unavailable = true;
            }
        });
    }

    void close() {
        TrayIcon i = icon;
        if (i != null) {
            EventQueue.invokeLater(() -> SystemTray.getSystemTray().remove(i));
        }
    }

    /** A small accent-coloured dot as the tray icon. */
    private static BufferedImage dot() {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x5e, 0x6a, 0xd2));
        g.fillOval(2, 2, 12, 12);
        g.dispose();
        return img;
    }
}
