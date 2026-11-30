package com.kdemail.ui;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * Cards shown on top of the main window instead of separate windows: confirmations,
 * short messages and pickers. The rest of the window is dimmed; Esc or a click on the dimmed
 * area closes the card (as Cancel).
 */
final class Overlay {

    private final StackPane layer = new StackPane();
    private Runnable onDismiss;

    Overlay() {
        layer.getStyleClass().add("overlay-backdrop");
        layer.setVisible(false);
        layer.setOnMouseClicked(e -> {
            if (e.getTarget() == layer) {
                dismiss();
            }
        });
        layer.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                dismiss();
                e.consume();
            }
        });
    }

    /** Goes on top of everything else in the window's StackPane. */
    Node node() {
        return layer;
    }

    boolean isOpen() {
        return layer.isVisible();
    }

    /** True while the card on screen carries this style class. */
    boolean isShowing(String styleClass) {
        return isOpen() && !layer.getChildren().isEmpty()
                && layer.getChildren().get(0).getStyleClass().contains(styleClass);
    }

    /**
     * Shows a card.
     *
     * @param onDismiss run when it's closed with Esc or a click outside (may be null)
     */
    void show(Region card, Runnable onDismiss) {
        card.getStyleClass().add("overlay-card");
        card.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(card, Pos.TOP_CENTER);
        StackPane.setMargin(card, new Insets(96, 24, 24, 24));
        layer.getChildren().setAll(card);
        layer.setVisible(true);
        this.onDismiss = onDismiss;
    }

    /** Closes the card without running the dismiss action (the card did its job). */
    void close() {
        layer.setVisible(false);
        layer.getChildren().clear();
        onDismiss = null;
    }

    private void dismiss() {
        Runnable r = onDismiss;
        close();
        if (r != null) {
            r.run();
        }
    }

    /**
     * Asks before doing something. Enter confirms, Esc cancels.
     *
     * @param danger shows the confirm button in red (deleting, discarding)
     */
    void confirm(String title, String text, String okLabel, boolean danger, Runnable onOk) {
        Button ok = new Button(okLabel);
        ok.getStyleClass().addAll(danger ? "danger" : "accent", "compose-send");
        ok.setDefaultButton(true);
        ok.setOnAction(e -> {
            close();
            onOk.run();
        });
        Button cancel = new Button("Cancel");
        cancel.getStyleClass().add("compose-secondary");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> close());
        showCard(title, text, cancel, ok);
        Platform.runLater(ok::requestFocus);
    }

    /** A short message with an OK button. */
    void message(String title, String text) {
        Button ok = new Button("OK");
        ok.getStyleClass().addAll("accent", "compose-send");
        ok.setDefaultButton(true);
        ok.setOnAction(e -> close());
        showCard(title, text, ok);
        Platform.runLater(ok::requestFocus);
    }

    private void showCard(String title, String text, Button... buttons) {
        Label heading = new Label(title);
        heading.getStyleClass().add("overlay-title");
        heading.setWrapText(true);
        Label body = new Label(text);
        body.getStyleClass().add("overlay-text");
        body.setWrapText(true);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(8);
        footer.getChildren().add(spacer);
        footer.getChildren().addAll(buttons);
        footer.setAlignment(Pos.CENTER_RIGHT);
        VBox card = new VBox(12, heading, body, footer);
        card.setPrefWidth(440);
        show(card, null);
    }
}
