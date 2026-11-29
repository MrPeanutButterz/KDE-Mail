package com.kdemail.ui;

import com.kdemail.app.MailService;
import com.kdemail.mail.Draft;
import com.kdemail.mail.ParsedMessage;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Writing a message, inside the main window: it takes the place of the reader on the right,
 * so the message list stays in view. Borderless To, Cc and Subject, a plain-text body,
 * attachment chips and a footer with Send.
 *
 * <p>Drafts: three seconds after you stop typing the draft is saved locally. Closing (×, Esc,
 * or opening something else) keeps it as a draft and puts a copy in the server's Drafts
 * folder; Discard throws it away; sending removes it.
 */
final class ComposeView {

    /** Attachments over this size get a warning: many servers refuse mails above ~25 MB. */
    private static final long LARGE = 20L * 1024 * 1024;

    private final MailService service;
    private final Overlay overlay;
    private final Runnable onClosed;
    private final Consumer<String> onResult;
    private final VBox root;

    private final Label title = new Label();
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
     * @param draftId  the saved draft being continued, or null for a new message
     * @param onClosed called right away when the view closes, to put the reader back
     * @param onResult called (maybe a moment later) with a line for a toast ("Message sent",
     *                 "Draft saved", ...) or null when there's nothing to say
     */
    ComposeView(MailService service, Draft draft, Long draftId, Overlay overlay,
                Runnable onClosed, Consumer<String> onResult) {
        this.service = service;
        this.overlay = overlay;
        this.onClosed = onClosed;
        this.onResult = onResult;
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

        // Title bar: what you're writing, and a close button that keeps the draft.
        title.getStyleClass().add("compose-title");
        updateTitle(draft.subject());
        subject.textProperty().addListener((obs, old, s) -> updateTitle(s));
        Button close = new Button("×");
        close.getStyleClass().add("compose-close");
        close.setFocusTraversable(false);
        close.setOnAction(e -> closeKeepingDraft());
        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);
        HBox titleBar = new HBox(8, title, titleSpacer, close);
        titleBar.setAlignment(Pos.CENTER_LEFT);
        titleBar.getStyleClass().add("compose-titlebar");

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
        send.setOnAction(e -> send());
        error.getStyleClass().add("compose-error");
        error.setWrapText(true);
        error.setMaxWidth(320);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label hint = new Label("Ctrl+Enter to send · Esc keeps a draft");
        hint.getStyleClass().add("compose-hint");
        savedHint.getStyleClass().add("compose-hint");
        HBox footer = new HBox(8, error, savedHint, spacer, hint, attach, discard, send);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("compose-footer");

        root = new VBox(titleBar, toRow, ccRow, subjectRow, body, attachmentsPane, footer);
        root.getStyleClass().addAll("compose", "compose-inline");
        root.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (overlay.isOpen()) {
                return;
            }
            if (e.getCode() == KeyCode.ENTER && e.isShortcutDown()) {
                send();
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                closeKeepingDraft();
                e.consume();
            }
        });

        // Autosave a few seconds after the last change.
        autosave.setOnFinished(e -> saveDraft(false));
        for (TextInputControl field : List.of(to, cc, subject, body)) {
            field.textProperty().addListener((obs, old, now) -> changed());
        }
    }

    Node node() {
        return root;
    }

    MailService service() {
        return service;
    }

    /** Puts the cursor where you'd start typing: To for a new message, above the quote for a reply. */
    void focus() {
        Platform.runLater(() -> {
            if (to.getText().isBlank()) {
                to.requestFocus();
            } else {
                body.requestFocus();
                body.positionCaret(0);
            }
        });
    }

    private void updateTitle(String s) {
        title.setText(s == null || s.isBlank() ? "New message" : s);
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
        if (sending || closed) {
            return;
        }
        Draft draft = current();
        if (draft.subject().isBlank()) {
            overlay.confirm("Send without a subject?", "This message has no subject.", "Send", false,
                    () -> doSend(draft));
            return;
        }
        doSend(draft);
    }

    private void doSend(Draft draft) {
        sending = true;
        send.setDisable(true);
        send.setText("Sending…");
        error.setText("");
        service.send(draft).whenComplete((result, err) -> Platform.runLater(() -> {
            sending = false;
            send.setDisable(false);
            send.setText("Send");
            if (err != null) {
                error.setText(reason(err)); // e.g. a typo in an address: keep it open
                return;
            }
            autosave.stop();
            if (draftId != null) {
                service.deleteDraft(draftId); // sent (or queued): the draft is done
            }
            finish();
            onResult.accept(result.sent()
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
    private CompletableFuture<Void> saveDraft(boolean toServer) {
        Draft d = current();
        if (sending || (d.isBlank() && draftId == null) || (!toServer && d.equals(lastSaved))) {
            return CompletableFuture.completedFuture(null);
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

    /**
     * Closes and keeps what was written as a draft (×, Esc, or the user opened something
     * else). Does nothing while sending.
     *
     * @return false when it couldn't close because a send is in progress
     */
    boolean closeKeepingDraft() {
        if (closed) {
            return true;
        }
        if (sending) {
            return false;
        }
        autosave.stop();
        Draft d = current();
        finish();
        if (d.isBlank()) {
            if (draftId != null) {
                service.deleteDraft(draftId); // emptied out: nothing to keep
            }
            onResult.accept(null);
            return true;
        }
        if (serverCopyCurrent && d.equals(lastSaved)) {
            onResult.accept(null); // nothing changed since it was opened or saved
            return true;
        }
        saveDraft(true).whenComplete((v, err) -> Platform.runLater(() ->
                onResult.accept(err == null ? "Draft saved" : "Couldn't save the draft: " + reason(err))));
        return true;
    }

    private void discard() {
        if (sending || closed) {
            return;
        }
        Runnable drop = () -> {
            autosave.stop();
            if (draftId != null) {
                service.deleteDraft(draftId);
            }
            finish();
            onResult.accept(null);
        };
        if (current().isBlank()) {
            drop.run();
        } else {
            overlay.confirm("Discard this draft?", "What you wrote will be lost.", "Discard", true, drop);
        }
    }

    private void finish() {
        closed = true;
        onClosed.run();
    }

    // ---- attachments -------------------------------------------------------------------

    /** The operating system's own file picker (the only window KDE Mail doesn't draw itself). */
    private void attachFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Attach files");
        List<File> files = chooser.showOpenMultipleDialog(root.getScene() == null ? null : root.getScene().getWindow());
        if (files == null) {
            return;
        }
        List<File> large = new ArrayList<>();
        for (File f : files) {
            if (f.length() > LARGE) {
                large.add(f);
            } else {
                attach(f);
            }
        }
        refreshAttachments();
        changed();
        if (!large.isEmpty()) {
            String names = String.join(", ", large.stream().map(File::getName).toList());
            overlay.confirm("Large attachment", names + (large.size() == 1 ? " is" : " are")
                            + " over 20 MB. Many mail servers refuse messages over 20–25 MB. Attach anyway?",
                    "Attach", false, () -> {
                        large.forEach(this::attach);
                        refreshAttachments();
                        changed();
                    });
        }
    }

    private void attach(File f) {
        try {
            String type = Files.probeContentType(f.toPath());
            attachments.add(new ParsedMessage.Attachment(f.getName(),
                    type == null ? "application/octet-stream" : type, Files.readAllBytes(f.toPath())));
        } catch (IOException e) {
            error.setText("Couldn't read " + f.getName() + ": " + e.getMessage());
        }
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

    private static void show(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }

    private static String reason(Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
