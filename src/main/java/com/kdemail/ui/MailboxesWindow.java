package com.kdemail.ui;

import com.kdemail.app.Accounts;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Optional;

/** Manage mailboxes: add one, change its name or password, or remove it from this computer. */
final class MailboxesWindow {

    /** What the main window has to do when the list changes. */
    interface Callbacks {
        void added(Accounts.Session session);

        void replaced(Accounts.Session old, Accounts.Session now);

        void removed(Accounts.Session session);
    }

    private final Accounts accounts;
    private final boolean dark;
    private final Callbacks callbacks;
    private final Stage stage = new Stage();
    private final ListView<Accounts.Session> list = new ListView<>();
    private final Label error = new Label();

    MailboxesWindow(Accounts accounts, Window owner, boolean dark, Callbacks callbacks) {
        this.accounts = accounts;
        this.dark = dark;
        this.callbacks = callbacks;

        Label title = new Label("Mailboxes");
        title.getStyleClass().add("crumb");
        Label explain = new Label("Removing a mailbox deletes it from this computer only: your mail stays on TransIP.");
        explain.getStyleClass().add("reader-meta");
        explain.setWrapText(true);

        list.getStyleClass().add("message-list");
        list.setCellFactory(lv -> new MailboxCell());
        VBox.setVgrow(list, Priority.ALWAYS);

        Button add = button("Add…", this::add);
        Button rename = button("Rename…", this::rename);
        Button password = button("Password…", this::password);
        Button remove = button("Remove", this::remove);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button close = button("Close", stage::close);
        close.getStyleClass().addAll("accent");
        HBox footer = new HBox(8, add, rename, password, remove, spacer, close);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("compose-footer");
        error.getStyleClass().add("compose-error");
        error.setWrapText(true);

        VBox content = new VBox(10, title, explain, list, error, footer);
        content.getStyleClass().add("compose");
        if (dark) {
            content.getStyleClass().add("dark");
        }
        Scene scene = new Scene(content, 560, 420);
        scene.getStylesheets().add(owner.getScene().getStylesheets().get(0));
        stage.setTitle("Mailboxes");
        stage.initOwner(owner);
        stage.setScene(scene);
    }

    void show() {
        reload();
        stage.show();
    }

    private void reload() {
        Accounts.Session selected = list.getSelectionModel().getSelectedItem();
        list.getItems().setAll(accounts.sessions());
        if (selected != null && list.getItems().contains(selected)) {
            list.getSelectionModel().select(selected);
        } else if (!list.getItems().isEmpty()) {
            list.getSelectionModel().select(0);
        }
    }

    private void add() {
        MailboxDialog.add(stage, dark, accounts.passwords().persistent()).ifPresent(r -> {
            try {
                Accounts.Session s = accounts.add(r.mailbox(), r.password());
                callbacks.added(s);
                reload();
                list.getSelectionModel().select(s);
            } catch (Exception e) {
                error.setText("Couldn't save the mailbox: " + e.getMessage());
            }
        });
    }

    private void rename() {
        Accounts.Session s = list.getSelectionModel().getSelectedItem();
        if (s == null) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog(s.mailbox().displayName());
        dialog.setTitle("Rename");
        dialog.setHeaderText("The name people see when you write from " + s.mailbox().email());
        dialog.initOwner(stage);
        Optional<String> name = dialog.showAndWait();
        if (name.isEmpty()) {
            return;
        }
        try {
            Accounts.Session now = accounts.rename(s, name.get());
            callbacks.replaced(s, now);
            reload();
            list.getSelectionModel().select(now);
        } catch (Exception e) {
            error.setText("Couldn't rename: " + e.getMessage());
        }
    }

    private void password() {
        Accounts.Session s = list.getSelectionModel().getSelectedItem();
        if (s == null) {
            return;
        }
        MailboxDialog.password(stage, dark, s.mailbox(), "Enter the new password; it is checked with TransIP first.",
                accounts.passwords().persistent()).ifPresent(r -> {
            try {
                Accounts.Session now = accounts.add(r.mailbox(), r.password());
                callbacks.replaced(s, now);
                reload();
                list.getSelectionModel().select(now);
            } catch (Exception e) {
                error.setText("Couldn't save the password: " + e.getMessage());
            }
        });
    }

    private void remove() {
        Accounts.Session s = list.getSelectionModel().getSelectedItem();
        if (s == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                s.mailbox().email() + " and everything KDE Mail stored for it on this computer (cached mail, drafts, "
                        + "outbox and the saved password) will be removed. Your mail on TransIP is not touched.",
                ButtonType.CANCEL, ButtonType.OK);
        confirm.setHeaderText("Remove this mailbox?");
        confirm.initOwner(stage);
        Optional<ButtonType> answer = confirm.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            return;
        }
        try {
            accounts.remove(s);
            callbacks.removed(s);
            reload();
        } catch (Exception e) {
            error.setText("Couldn't remove everything: " + e.getMessage());
        }
    }

    private static Button button(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("compose-secondary");
        b.setOnAction(e -> action.run());
        return b;
    }

    private static final class MailboxCell extends ListCell<Accounts.Session> {
        private final Label name = new Label();
        private final Label address = new Label();
        private final VBox box = new VBox(2, name, address);

        MailboxCell() {
            name.getStyleClass().add("sender");
            address.getStyleClass().add("subject");
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            getStyleClass().add("item-cell");
        }

        @Override
        protected void updateItem(Accounts.Session s, boolean empty) {
            super.updateItem(s, empty);
            if (empty || s == null) {
                setGraphic(null);
                return;
            }
            name.setText(s.mailbox().label());
            address.setText(s.mailbox().email());
            setGraphic(box);
        }
    }
}
