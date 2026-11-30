package com.kdemail.ui;

import com.kdemail.app.MailAi;
import com.kdemail.mail.ParsedMessage;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * A card above the open message with Claude's summary or three reply suggestions. It only
 * ever shows text: a suggestion opens as a normal reply that you read, change and send yourself.
 */
final class AiPanel {

    private final MailAi ai;
    private final java.util.function.Supplier<String> userName;
    private final Consumer<String> reply;
    private final Runnable openSettings;

    private final Label title = new Label();
    private final Button close = new Button("×");
    private final ProgressIndicator spinner = new ProgressIndicator();
    private final VBox body = new VBox(8);
    private final VBox root;
    /** Bumped on every new request or reset, so a late answer for another message is dropped. */
    private int generation;

    /**
     * @param userName     the open mailbox's name, for the sign-off of suggestions
     * @param reply        opens a reply to the open message with this text above the quote
     * @param openSettings goes to Settings (for a missing or wrong API key)
     */
    AiPanel(MailAi ai, java.util.function.Supplier<String> userName, Consumer<String> reply, Runnable openSettings) {
        this.ai = ai;
        this.userName = userName;
        this.reply = reply;
        this.openSettings = openSettings;

        title.getStyleClass().add("ai-title");
        spinner.setPrefSize(14, 14);
        spinner.setMaxSize(14, 14);
        close.getStyleClass().add("compose-close");
        close.setFocusTraversable(false);
        close.setTooltip(new Tooltip("Close"));
        close.setOnAction(e -> reset());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox head = new HBox(8, title, spinner, spacer, close);
        head.setAlignment(Pos.CENTER_LEFT);

        root = new VBox(6, head, body);
        root.getStyleClass().add("ai-panel");
        show(root, false);
    }

    Node node() {
        return root;
    }

    /** Hides the panel and forgets any answer still on its way. */
    void reset() {
        generation++;
        body.getChildren().clear();
        show(root, false);
    }

    void summarize(ParsedMessage message) {
        int g = start("Summary");
        ai.summarize(message).whenComplete((text, err) -> Platform.runLater(() -> {
            if (g != generation) {
                return;
            }
            spinner.setVisible(false);
            if (err != null) {
                showError(err);
                return;
            }
            Label summary = new Label(text);
            summary.setWrapText(true);
            summary.getStyleClass().add("ai-text");
            body.getChildren().setAll(summary, note("Written by Claude. Check important details in the message itself."));
        }));
    }

    void suggestReplies(ParsedMessage message) {
        int g = start("Suggested replies");
        ai.suggestReplies(message, userName.get()).whenComplete((list, err) -> Platform.runLater(() -> {
            if (g != generation) {
                return;
            }
            spinner.setVisible(false);
            if (err != null) {
                showError(err);
                return;
            }
            body.getChildren().setAll(suggestions(list), note("Pick one to open it as a reply. You can change it before sending."));
        }));
    }

    private Node suggestions(List<MailAi.Suggestion> list) {
        FlowPane row = new FlowPane(8, 8);
        for (MailAi.Suggestion s : list) {
            Button b = new Button(s.label());
            b.getStyleClass().add("ai-suggestion");
            Tooltip tip = new Tooltip(s.body());
            tip.setWrapText(true);
            tip.setMaxWidth(420);
            tip.setShowDelay(Duration.millis(250));
            b.setTooltip(tip);
            b.setOnAction(e -> {
                reset();
                reply.accept(s.body());
            });
            row.getChildren().add(b);
        }
        return row;
    }

    private int start(String heading) {
        generation++;
        title.setText("✦  " + heading);
        spinner.setVisible(true);
        body.getChildren().setAll(note("Asking Claude…"));
        show(root, true);
        return generation;
    }

    private void showError(Throwable err) {
        Throwable t = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
        String text = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        Label message = new Label(text);
        message.setWrapText(true);
        message.getStyleClass().add("compose-error");
        if (text.contains("Settings")) {
            Button settings = new Button("Open settings");
            settings.getStyleClass().add("compose-secondary");
            settings.setOnAction(e -> {
                reset();
                openSettings.run();
            });
            body.getChildren().setAll(message, settings);
        } else {
            body.getChildren().setAll(message);
        }
    }

    private static Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("ai-note");
        return l;
    }

    private static void show(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }
}
