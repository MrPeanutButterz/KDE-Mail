package com.kdemail.ui;

import com.kdemail.app.Accounts;
import com.kdemail.config.Mailbox;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Adds a TransIP mailbox, or asks for a password again, as part of the main window (the
 * first start, the Settings page). Only the address and password are needed; the TransIP
 * servers are filled in under "Server settings". Add logs in to IMAP and SMTP first, so a
 * wrong password is caught right here.
 */
final class MailboxForm {

    /** What was entered and checked. */
    record Result(Mailbox mailbox, char[] password) {
    }

    private final VBox root;
    private final TextField email = new TextField();
    private final TextField name = new TextField();
    private final PasswordField password = new PasswordField();
    private final TextField imapHost = new TextField();
    private final TextField imapPort = new TextField();
    private final TextField smtpHost = new TextField();
    private final TextField smtpPort = new TextField();
    private final Label error = new Label();
    private final Button ok = new Button();
    private final boolean adding;
    private final Consumer<Result> onDone;
    private boolean checking;

    /**
     * @param existing  a mailbox whose password is asked again (address locked), or null to add one
     * @param heading   the form's title
     * @param reason    a line explaining why it's shown, or null
     * @param cancelText label of the cancel button, or null for none (first start)
     * @param onCancel  run on cancel (ignored without a cancel button)
     */
    MailboxForm(Mailbox existing, String heading, String reason, boolean persistentPasswords,
                String cancelText, Runnable onCancel, Consumer<Result> onDone) {
        this.adding = existing == null;
        this.onDone = onDone;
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
        if (!adding) {
            email.setEditable(false);
            name.setEditable(false);
        }

        Label title = new Label(heading);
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
        advanced.setVisible(adding);
        advanced.setManaged(adding);

        error.getStyleClass().add("compose-error");
        error.setWrapText(true);
        ok.setText(adding ? "Add mailbox" : "Continue");
        ok.getStyleClass().addAll("accent", "compose-send");
        ok.setOnAction(e -> submit());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(8, spacer);
        if (cancelText != null) {
            Button cancel = new Button(cancelText);
            cancel.getStyleClass().add("compose-secondary");
            cancel.setOnAction(e -> {
                if (!checking && onCancel != null) {
                    onCancel.run();
                }
            });
            footer.getChildren().add(cancel);
        }
        footer.getChildren().add(ok);
        footer.setAlignment(Pos.CENTER_RIGHT);

        root = new VBox(14, title, explain, form, advanced, error, footer);
        root.getStyleClass().add("mailbox-form");
        root.setMaxWidth(520);
        root.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                submit();
                e.consume();
            }
        });
    }

    Node node() {
        return root;
    }

    void focus() {
        Platform.runLater(() -> (adding ? email : password).requestFocus());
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
            ok.setText(adding ? "Add mailbox" : "Continue");
            if (err != null) {
                Throwable t = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                error.setText("Couldn't log in: " + t.getMessage());
                return;
            }
            onDone.accept(new Result(m, pw));
        }));
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("compose-label");
        l.setMinWidth(64);
        return l;
    }
}
