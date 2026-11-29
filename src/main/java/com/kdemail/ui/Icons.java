package com.kdemail.ui;

import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

/**
 * Stroke icons for the reader toolbar. Paths are 24px Lucide outlines, scaled into
 * a box the size of the "Reply" font so the glyph matches those letters.
 */
final class Icons {

    static final String ARCHIVE =
            "M4 8v11a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8M2 3h20v5H2zM10 12h4";
    static final String TRASH =
            "M3 6h18M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2M10 11v6M14 11v6";
    /** Closed envelope: the action is "mark unread". */
    static final String MAIL =
            "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM22 6l-10 7L2 6";
    /** Open envelope: the action is "mark read". */
    static final String MAIL_OPEN =
            "M21.2 8.4c.5.38.8.97.8 1.6v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V10a2 2 0 0 1 .8-1.6l8-6a2 2 0 0 1 2.4 0l8 6zM22 10l-8.97 5.7a1.94 1.94 0 0 1-2.06 0L2 10";
    static final String STAR =
            "M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z";
    static final String MOVE =
            "M2 9V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H20a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-1M2 13h10M9 16l3-3-3-3";

    /** Glyph box. Updated to the Reply label's height once the toolbar is laid out. */
    private static double boxSize = 16;

    private Icons() {
    }

    static void show(SVGPath path, String content) {
        path.setContent(content);
        fit(path);
    }

    /**
     * Draws {@code content} at {@code size} pixels. Does not touch the toolbar's shared box,
     * so list rows can use the same paths without resizing the reader buttons.
     */
    static void showAt(SVGPath path, String content, double size) {
        path.setContent(content);
        place(path, size);
    }

    static SVGPath path(String content) {
        SVGPath path = new SVGPath();
        path.setContent(content);
        path.getStyleClass().add("reader-icon");
        path.setMouseTransparent(true);
        fit(path);
        StackPane box = new StackPane();
        box.setMinSize(boxSize, boxSize);
        box.setPrefSize(boxSize, boxSize);
        box.setMaxSize(boxSize, boxSize);
        box.setMouseTransparent(true);
        path.setManaged(false);
        box.getChildren().add(path);
        path.setUserData(box);
        return path;
    }

    /** The node that goes on a button. */
    static StackPane box(SVGPath path) {
        return (StackPane) path.getUserData();
    }

    /** Rescales every icon so the drawing is {@code size} pixels tall, matching the label text. */
    static void fitTo(SVGPath path, double size) {
        if (size <= 0) {
            return;
        }
        boxSize = size;
        StackPane box = box(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        fit(path);
    }

    private static void fit(SVGPath path) {
        place(path, boxSize);
    }

    private static void place(SVGPath path, double size) {
        var bounds = path.getLayoutBounds();
        double span = Math.max(bounds.getWidth(), bounds.getHeight());
        if (span <= 0 || size <= 0) {
            return;
        }
        double scale = size / span;
        path.setScaleX(scale);
        path.setScaleY(scale);
        // Stroke is in the icon's own coordinates, so divide by the scale. 0.7px is the
        // stem weight of the 12px Reply label, not the heavier 2px outline the paths ship with.
        path.setStrokeWidth(0.7 / scale);
        // The scale pivot is not the drawing's center, so measure the result and shift it
        // until that center sits in the middle of the box.
        path.setLayoutX(0);
        path.setLayoutY(0);
        var visual = path.getBoundsInParent();
        path.setLayoutX(size / 2 - (visual.getMinX() + visual.getWidth() / 2));
        path.setLayoutY(size / 2 - (visual.getMinY() + visual.getHeight() / 2));
    }
}
