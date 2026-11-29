package com.kdemail.ui;

import com.kdemail.app.MailService;
import com.kdemail.mail.Draft;
import com.kdemail.mail.ParsedMessage;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * A separate window for writing a message, in the same Linear style: borderless fields
 * for To, Cc and Subject, a plain-text body, attachment chips and a footer with Send.
 * Ctrl/Cmd+Enter sends, Esc closes (asking first if something was written).
 */
final class ComposeWindow {

    /** Attachments over this size get a warning: many servers refuse mails above ~25 MB. */
    private static final long LARGE = 20L * 1024 * 1024;

    private final MailService service;
    private final Consumer<String> onDone;
    private final Stage stage = new Stage();

    private final TextField to = new TextField();
    private final TextField cc = new TextField();
    private final HBox ccRow;
    private final Button showCc = new Button("Cc");
    private final TextField subject = new TextField();
    private final TextArea body = new TextArea();
    private final FlowPane attachmentsPane = new FlowPane(8, 8);
    private final Label error = new Label();
    private final Button send = new Button("Send");
    private final List<ParsedMessage.Attachment> attachments = new ArrayList<>();
    private final Draft initial;
    private boolean sending;

    /**
     * @param onDone called on the JavaFX thread with a short message for a toast
     *               ("Sent", or that it waits in the Outbox) once the window closed
     */
    ComposeWindow(MailService service, Draft draft, Window owner, boolean dark, Consumer<String> onDone) {
        this.service = service;
        this.onDone = onDone;
        this.initial = draft;

        to.setText(draft.to());
        cc.setText(draft.cc());
        subject.setText(draft.subject());
        body.setText(draft.body());
        attachments.addAll(draft.attachments());

        to.setPromptText("Recipients");
        cc.setPromptText("Cc");
        subject.setPromptText("Subject");
        body.setPromptText("Write your message…");
        body.setWrapText(true);
        for (TextField f : List.of(to, cc, subject)) {
            f.getStyleClass().add("compose-field");
            HBox.setHgrow(f, Priority.ALWAYS);
        }
        subject.getStyleClass().add("compose-subject");
        body.getStyleClass().add("compose-body");
        VBox.setVgrow(body, Priority.ALWAYS);

        showCc.getStyleClass().add("compose-link");
        showCc.setFocusTraversable(false);
        HBox toRow = row("To", to);
        toRow.getChildren().add(showCc);
        ccRow = row("Cc", cc);
        boolean hasCc = !draft.cc().isBlank();
        show(ccRow, hasCc);
        show(showCc, !hasCc);
        showCc.setOnAction(e -> {
            show(ccRow, true);
            show(showCc, false);
            cc.requestFocus();
        });
        HBox subjectRow = new HBox(subject);
        subjectRow.getStyleClass().add("compose-row");

        attachmentsPane.getStyleClass().add("attachments");
        refreshAttachments();

        Button attach = new Button("Attach…");
        attach.getStyleClass().add("compose-secondary");
        attach.setOnAction(e -> attachFiles());
        Button discard = new Button("Discard");
        discard.getStyleClass().add("compose-secondary");
        discard.setOnAction(e -> close(true));
        send.getStyleClass().addAll("accent", "compose-send");
        send.setDefaultButton(false);
        send.setOnAction(e -> send());
        error.getStyleClass().add("compose-error");
        error.setWrapText(true);
        error.setMaxWidth(360);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label hint = new Label("Ctrl+Enter to send");
        hint.getStyleClass().add("compose-hint");
        HBox footer = new HBox(8, error, spacer, hint, attach, discard, send);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("compose-footer");

        VBox content = new VBox(toRow, ccRow, subjectRow, body, attachmentsPane, footer);
        content.getStyleClass().add("compose");

        Scene scene = new Scene(content, 680, 560);
        scene.getStylesheets().add(owner.getScene().getStylesheets().get(0));
        if (dark) {
            content.getStyleClass().add("dark");
        }
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER && e.isShortcutDown()) {
                send();
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                close(true);
                e.consume();
            }
        });
        stage.setOnCloseRequest(e -> {
            e.consume();
            close(true);
        });

        stage.setTitle(draft.subject().isBlank() ? "New message" : draft.subject());
        subject.textProperty().addListener((obs, old, s) -> stage.setTitle(s.isBlank() ? "New message" : s));
        stage.initOwner(owner);
        stage.setScene(scene);
        stage.setMinWidth(480);
        stage.setMinHeight(360);
    }

    void show() {
        stage.show();
        if (to.getText().isBlank()) {
            to.requestFocus();
        } else {
            body.requestFocus();
            body.positionCaret(0); // replies: start writing above the quote
        }
    }

    private static HBox row(String label, TextField field) {
        Label l = new Label(label);
        l.getStyleClass().add("compose-label");
        l.setMinWidth(48);
        HBox row = new HBox(8, l, field);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("compose-row");
        return row;
    }

    private Draft current() {
        return new Draft(to.getText(), cc.getText(), subject.getText(), body.getText(),
                List.copyOf(attachments), initial.inReplyTo(), initial.references());
    }

    private void send() {
        if (sending) {
            return;
        }
        Draft draft = current();
        if (draft.subject().isBlank() && !confirm("Send without a subject?", "This message has no subject.")) {
            return;
        }
        sending = true;
        send.setDisable(true);
        send.setText("Sending…");
        error.setText("");
        service.send(draft).whenComplete((result, err) -> Platform.runLater(() -> {
            sending = false;
            send.setDisable(false);
            send.setText("Send");
            if (err != null) {
                error.setText(reason(err)); // e.g. a typo in an address: keep the window open
                return;
            }
            stage.close();
            onDone.accept(result.sent() ? "Message sent"
                    : "Couldn't send now, waiting in the Outbox · " + result.problem());
        }));
    }

    private void attachFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Attach files");
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files == null) {
            return;
        }
        for (File f : files) {
            try {
                if (f.length() > LARGE && !confirm("Large attachment",
                        f.getName() + " is " + ReaderPane.humanSize((int) Math.min(Integer.MAX_VALUE, f.length()))
                                + ". Many mail servers refuse messages over 20–25 MB. Attach it anyway?")) {
                    continue;
                }
                String type = Files.probeContentType(f.toPath());
                attachments.add(new ParsedMessage.Attachment(f.getName(),
                        type == null ? "application/octet-stream" : type, Files.readAllBytes(f.toPath())));
            } catch (IOException e) {
                error.setText("Couldn't read " + f.getName() + ": " + e.getMessage());
            }
        }
        refreshAttachments();
    }

    private void refreshAttachments() {
        attachmentsPane.getChildren().clear();
        for (ParsedMessage.Attachment a : List.copyOf(attachments)) {
            Button chip = new Button(a.fileName() + "  ·  " + ReaderPane.humanSize(a.size()) + "   ×");
            chip.getStyleClass().add("attachment-chip");
            chip.setOnAction(e -> {
                attachments.remove(a);
                refreshAttachments();
            });
            attachmentsPane.getChildren().add(chip);
        }
        show(attachmentsPane, !attachments.isEmpty());
    }

    private void close(boolean ask) {
        if (sending) {
            return;
        }
        Draft now = current();
        boolean changed = !now.equals(initial) && !now.isBlank();
        if (ask && changed && !confirm("Discard this message?", "What you wrote will be lost.")) {
            return;
        }
        stage.close();
    }

    private boolean confirm(String header, String text) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.CANCEL, ButtonType.OK);
        a.setHeaderText(header);
        a.initOwner(stage);
        Optional<ButtonType> answer = a.showAndWait();
        return answer.isPresent() && answer.get() == ButtonType.OK;
    }

    private static void show(javafx.scene.Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }

    private static String reason(Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
