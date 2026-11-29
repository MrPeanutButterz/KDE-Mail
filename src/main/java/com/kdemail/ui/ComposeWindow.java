package com.kdemail.ui;

import com.kdemail.app.MailService;
import com.kdemail.mail.Draft;
import com.kdemail.mail.ParsedMessage;
import javafx.animation.PauseTransition;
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
import javafx.util.Duration;

/**
 * A separate window for writing a message, in the same Linear style: borderless fields
 * for To, Cc and Subject, a plain-text body, attachment chips and a footer with Send.
 *
 * <p>Drafts: three seconds after you stop typing the draft is saved locally. Closing the
 * window (or Esc) keeps it as a draft and puts a copy in the server's Drafts folder;
 * Discard throws it away; sending removes it.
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
    private final Label savedHint = new Label();
    private final PauseTransition autosave = new PauseTransition(Duration.seconds(3));
    private Long draftId;
    private Draft lastSaved;
    private boolean serverCopyCurrent;
    private boolean sending;
    private boolean closed;

    /**
     * @param draftId the saved draft being continued, or null for a new message
     * @param onDone  called on the JavaFX thread with a short message for a toast
     *                ("Message sent", "Draft saved", ...) once the window closed
     */
    ComposeWindow(MailService service, Draft draft, Long draftId, Window owner, boolean dark,
                  Consumer<String> onDone) {
        this.service = service;
        this.onDone = onDone;
        this.initial = draft;
        this.draftId = draftId;
        this.lastSaved = draftId == null ? null : draft;
        this.serverCopyCurrent = draftId != null;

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
        discard.setOnAction(e -> discard());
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
        savedHint.getStyleClass().add("compose-hint");
        HBox footer = new HBox(8, error, savedHint, spacer, hint, attach, discard, send);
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
                closeKeepingDraft();
                e.consume();
            }
        });
        stage.setOnCloseRequest(e -> {
            e.consume();
            closeKeepingDraft();
        });

        // Autosave a few seconds after the last change.
        autosave.setOnFinished(e -> saveDraft(false));
        for (javafx.scene.control.TextInputControl field : List.of(to, cc, subject, body)) {
            field.textProperty().addListener((obs, old, now) -> changed());
        }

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
            autosave.stop();
            if (draftId != null) {
                service.deleteDraft(draftId); // sent (or queued): the draft is done
            }
            closed = true;
            stage.close();
            onDone.accept(result.sent()
                    ? (result.problem() == null ? "Message sent" : "Message sent, but no copy in Sent · " + result.problem())
                    : "Couldn't send now, waiting in the Outbox · " + result.problem());
        }));
    }

    // ---- drafts ------------------------------------------------------------------------

    private void changed() {
        serverCopyCurrent = false;
        savedHint.setText("");
        autosave.playFromStart();
    }

    /** Saves locally; with {@code toServer} also replaces the copy in the server's Drafts folder. */
    private java.util.concurrent.CompletableFuture<Void> saveDraft(boolean toServer) {
        Draft d = current();
        if (sending || (d.isBlank() && draftId == null) || (!toServer && d.equals(lastSaved))) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        return service.saveDraft(draftId, d, toServer).thenAccept(id -> Platform.runLater(() -> {
            draftId = id;
            lastSaved = d;
            if (toServer) {
                serverCopyCurrent = true;
            }
            savedHint.setText("Draft saved");
        }));
    }

    /** Esc or the window's close button: keep what was written as a draft. */
    private void closeKeepingDraft() {
        if (sending || closed) {
            return;
        }
        autosave.stop();
        Draft d = current();
        closed = true;
        stage.close();
        if (d.isBlank()) {
            if (draftId != null) {
                service.deleteDraft(draftId); // emptied out: nothing to keep
            }
            onDone.accept(null);
            return;
        }
        if (serverCopyCurrent && d.equals(lastSaved)) {
            onDone.accept(null); // nothing changed since it was opened or saved
            return;
        }
        saveDraft(true).whenComplete((v, err) -> Platform.runLater(() ->
                onDone.accept(err == null ? "Draft saved" : "Couldn't save the draft: " + reason(err))));
    }

    private void discard() {
        if (sending || closed) {
            return;
        }
        if (!current().isBlank() && !confirm("Discard this draft?", "What you wrote will be lost.")) {
            return;
        }
        autosave.stop();
        if (draftId != null) {
            service.deleteDraft(draftId);
        }
        closed = true;
        stage.close();
        onDone.accept(null);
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
        changed();
    }

    private void refreshAttachments() {
        attachmentsPane.getChildren().clear();
        for (ParsedMessage.Attachment a : List.copyOf(attachments)) {
            Button chip = new Button(a.fileName() + "  ·  " + ReaderPane.humanSize(a.size()) + "   ×");
            chip.getStyleClass().add("attachment-chip");
            chip.setOnAction(e -> {
                attachments.remove(a);
                refreshAttachments();
                changed();
            });
            attachmentsPane.getChildren().add(chip);
        }
        show(attachmentsPane, !attachments.isEmpty());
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
