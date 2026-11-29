package com.kdemail.ui;

import com.kdemail.app.Accounts;
import com.kdemail.config.Mailbox;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Adds a TransIP mailbox, or asks for a password again. Only the address and password are
 * needed; the TransIP servers are filled in under "Server settings" in case they ever
 * change. "Add" first logs in to IMAP and SMTP, so a wrong password is caught right here.
 */
final class MailboxDialog {

    /** What was entered and checked. */
    record Result(Mailbox mailbox, char[] password) {
    }

    private final Stage stage = new Stage();
    private final TextField email = new TextField();
    private final TextField name = new TextField();
    private final PasswordField password = new PasswordField();
    private final TextField imapHost = new TextField();
    private final TextField imapPort = new TextField();
    private final TextField smtpHost = new TextField();
    private final TextField smtpPort = new TextField();
    private final Label error = new Label();
    private final Button ok = new Button();
    private Result result;
    private boolean checking;

    /**
     * @param existing a mailbox whose password is asked again (fields locked), or null to add one
     * @param reason   a line explaining why the dialog is shown, or null
     */
    private MailboxDialog(Window owner, boolean dark, Mailbox existing, String reason, boolean persistentPasswords) {
        Mailbox m = existing != null ? existing : Mailbox.transip("", "");
        email.setText(m.email());
        name.setText(m.displayName());
        imapHost.setText(m.imapHost());
        imapPort.setText(String.valueOf(m.imapPort()));
        smtpHost.setText(m.smtpHost());
        smtpPort.setText(String.valueOf(m.smtpPort()));
        email.setPromptText("you@yourdomain.nl");
        name.setPromptText("Shown to the people you write to");
        password.setPromptText("Mailbox password");
        if (existing != null) {
            email.setEditable(false);
            name.setEditable(false);
        }

        Label title = new Label(existing == null ? "Add a TransIP mailbox" : "Password for " + existing.email());
        title.getStyleClass().add("reader-subject");
        Label explain = new Label(reason != null ? reason
                : persistentPasswords
                ? "Your password is kept in your computer's keychain, never in a file."
                : "No keychain was found on this computer: the password is kept until you close KDE Mail.");
        explain.getStyleClass().add("reader-meta");
        explain.setWrapText(true);

        GridPane form = new GridPane();
        form.setHgap(12);
        form.setVgap(10);
        form.addRow(0, label("Email"), email);
        form.addRow(1, label("Name"), name);
        form.addRow(2, label("Password"), password);
        GridPane.setHgrow(email, Priority.ALWAYS);

        GridPane server = new GridPane();
        server.setHgap(12);
        server.setVgap(10);
        server.addRow(0, label("IMAP"), imapHost, imapPort);
        server.addRow(1, label("SMTP"), smtpHost, smtpPort);
        imapPort.setPrefColumnCount(4);
        smtpPort.setPrefColumnCount(4);
        GridPane.setHgrow(imapHost, Priority.ALWAYS);
        TitledPane advanced = new TitledPane("Server settings (TransIP)", server);
        advanced.setExpanded(false);
        advanced.setVisible(existing == null);
        advanced.setManaged(existing == null);

        error.getStyleClass().add("compose-error");
        error.setWrapText(true);
        ok.setText(existing == null ? "Add" : "Continue");
        ok.getStyleClass().addAll("accent", "compose-send");
        ok.setOnAction(e -> submit());
        Button cancel = new Button("Cancel");
        cancel.getStyleClass().add("compose-secondary");
        cancel.setOnAction(e -> stage.close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(8, spacer, cancel, ok);
        footer.setAlignment(Pos.CENTER_RIGHT);

        VBox content = new VBox(14, title, explain, form, advanced, error, footer);
        content.getStyleClass().addAll("compose", "mailbox-dialog");
        if (dark) {
            content.getStyleClass().add("dark");
        }
        Scene scene = new Scene(content, 480, existing == null ? 440 : 300);
        scene.getStylesheets().add(stylesheet());
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                submit();
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                stage.close();
                e.consume();
            }
        });
        stage.setTitle(existing == null ? "Add mailbox" : "Password");
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setScene(scene);
        stage.setOnShown(e -> (existing == null ? email : password).requestFocus());
    }

    /** Asks for a new mailbox and checks it. Empty when cancelled. */
    static Optional<Result> add(Window owner, boolean dark, boolean persistentPasswords) {
        MailboxDialog d = new MailboxDialog(owner, dark, null, null, persistentPasswords);
        d.stage.showAndWait();
        return Optional.ofNullable(d.result);
    }

    /** Asks for the password of a saved mailbox (not in the keychain, or rejected) and checks it. */
    static Optional<Result> password(Window owner, boolean dark, Mailbox mailbox, String reason,
                                     boolean persistentPasswords) {
        MailboxDialog d = new MailboxDialog(owner, dark, mailbox, reason, persistentPasswords);
        d.stage.showAndWait();
        return Optional.ofNullable(d.result);
    }

    private void submit() {
        if (checking) {
            return;
        }
        String address = email.getText().strip();
        if (!address.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            error.setText("Enter your full email address, like you@yourdomain.nl.");
            return;
        }
        if (password.getText().isEmpty()) {
            error.setText("Enter the password of this mailbox.");
            return;
        }
        Mailbox m;
        try {
            m = new Mailbox(address, name.getText(), address, imapHost.getText().strip(),
                    Integer.parseInt(imapPort.getText().strip()), smtpHost.getText().strip(),
                    Integer.parseInt(smtpPort.getText().strip()));
        } catch (NumberFormatException e) {
            error.setText("The ports must be numbers (TransIP: 993 and 465).");
            return;
        }
        char[] pw = password.getText().toCharArray();

        checking = true;
        ok.setDisable(true);
        ok.setText("Checking…");
        error.setText("");
        CompletableFuture.runAsync(() -> {
            try {
                Accounts.checkLogin(m.withPassword(pw));
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }).whenComplete((v, err) -> Platform.runLater(() -> {
            checking = false;
            ok.setDisable(false);
            ok.setText(email.isEditable() ? "Add" : "Continue");
            if (err != null) {
                Throwable t = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                error.setText("Couldn't log in: " + t.getMessage());
                return;
            }
            result = new Result(m, pw);
            stage.close();
        }));
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("compose-label");
        l.setMinWidth(64);
        return l;
    }

    private static String stylesheet() {
        return java.util.Objects.requireNonNull(MailboxDialog.class.getResource("linear.css")).toExternalForm();
    }
}
