package com.kdemail.ui;

import com.kdemail.app.Accounts;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * Settings, as a page inside the main window (like Linear): mailboxes (add, rename, new
 * password, remove), light or dark, and the keyboard shortcuts.
 */
final class SettingsPage {

    /** What the main window does when something here changes. */
    interface Callbacks {
        void added(Accounts.Session session);

        void replaced(Accounts.Session old, Accounts.Session now);

        void removed(Accounts.Session session);

        void toggleTheme();

        boolean dark();

        void back();
    }

    private static final String[][] SHORTCUTS = {
            {"J / K", "Move through the list"},
            {"Enter", "Open the selected message"},
            {"C", "New message"},
            {"R / A / F", "Reply / Reply all / Forward"},
            {"E", "Archive"},
            {"# or Delete", "Delete (move to Trash)"},
            {"U / S", "Read or unread / Star"},
            {"V", "Move to folder"},
            {"/", "Search"},
            {"F5", "Sync"},
            {"Ctrl+1 … 9", "Switch mailbox"},
            {"Ctrl+Shift+L", "Light / dark"},
            {"Ctrl+Enter", "Send (while writing)"},
            {"Esc", "Back to the list (while reading), keep draft (while writing)"},
    };

    private final Accounts accounts;
    private final Overlay overlay;
    private final Callbacks callbacks;
    private final ScrollPane root;
    private final VBox mailboxRows = new VBox(2);
    private final VBox formArea = new VBox();
    private final Button addButton = new Button("Add mailbox");
    private final Button back = new Button("Back to mail");
    private final Button themeButton = new Button();
    private final Label error = new Label();
    private boolean mustAdd;

    SettingsPage(Accounts accounts, Overlay overlay, Callbacks callbacks) {
        this.accounts = accounts;
        this.overlay = overlay;
        this.callbacks = callbacks;

        Label title = new Label("Settings");
        title.getStyleClass().add("settings-title");
        back.getStyleClass().add("compose-secondary");
        back.setOnAction(e -> callbacks.back());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(12, title, spacer, back);
        header.setAlignment(Pos.CENTER_LEFT);

        addButton.getStyleClass().add("compose-secondary");
        addButton.setOnAction(e -> showAddForm());
        error.getStyleClass().add("compose-error");
        error.setWrapText(true);
        VBox mailboxes = section("Mailboxes",
                "Removing a mailbox deletes it from this computer only: your mail stays on TransIP.",
                mailboxRows, addButton, formArea, error);

        themeButton.getStyleClass().add("compose-secondary");
        themeButton.setOnAction(e -> {
            callbacks.toggleTheme();
            updateThemeButton();
        });
        VBox appearance = section("Appearance", null, themeButton);

        GridPane keys = new GridPane();
        keys.setHgap(24);
        keys.setVgap(6);
        for (int i = 0; i < SHORTCUTS.length; i++) {
            Label k = new Label(SHORTCUTS[i][0]);
            k.getStyleClass().add("shortcut-key");
            Label what = new Label(SHORTCUTS[i][1]);
            what.getStyleClass().add("reader-meta");
            keys.addRow(i, k, what);
        }
        VBox shortcuts = section("Keyboard shortcuts", "Cmd instead of Ctrl on macOS.", keys);

        VBox page = new VBox(28, header, mailboxes, appearance, shortcuts);
        page.getStyleClass().add("settings-page");
        page.setMaxWidth(720);
        HBox center = new HBox(page);
        center.setAlignment(Pos.TOP_CENTER);
        HBox.setHgrow(page, Priority.ALWAYS);

        root = new ScrollPane(center);
        root.setFitToWidth(true);
        root.getStyleClass().addAll("settings-scroll", "main-card");
        root.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE && !overlay.isOpen() && !mustAdd) {
                callbacks.back();
                e.consume();
            }
        });
    }

    Node node() {
        return root;
    }

    /**
     * @param startAdding open the "Add mailbox" form straight away
     * @param mustAdd     there are no mailboxes left: no way back until one is added
     */
    void show(boolean startAdding, boolean mustAdd) {
        this.mustAdd = mustAdd;
        back.setVisible(!mustAdd);
        back.setManaged(!mustAdd);
        error.setText("");
        updateThemeButton();
        reload();
        formArea.getChildren().clear();
        if (startAdding || mustAdd) {
            showAddForm();
        }
    }

    private void updateThemeButton() {
        themeButton.setText(callbacks.dark() ? "Switch to light" : "Switch to dark");
    }

    private void reload() {
        mailboxRows.getChildren().clear();
        List<Accounts.Session> sessions = accounts.sessions();
        if (sessions.isEmpty()) {
            Label none = new Label("No mailboxes yet.");
            none.getStyleClass().add("reader-meta");
            mailboxRows.getChildren().add(none);
        }
        for (Accounts.Session s : sessions) {
            mailboxRows.getChildren().add(row(s));
        }
    }

    private Node row(Accounts.Session s) {
        TextField name = new TextField(s.mailbox().displayName());
        name.setPromptText("Your name");
        name.getStyleClass().addAll("compose-field", "settings-name");
        Runnable save = () -> {
            String now = name.getText().strip();
            if (!now.equals(s.mailbox().displayName())) {
                try {
                    Accounts.Session renamed = accounts.rename(s, now);
                    callbacks.replaced(s, renamed);
                    reload();
                } catch (Exception e) {
                    error.setText("Couldn't rename: " + e.getMessage());
                }
            }
        };
        name.setOnAction(e -> save.run());
        name.focusedProperty().addListener((obs, was, is) -> {
            if (!is) {
                save.run();
            }
        });
        Label address = new Label(s.mailbox().email());
        address.getStyleClass().add("subject");
        VBox who = new VBox(2, name, address);
        HBox.setHgrow(who, Priority.ALWAYS);

        Button password = new Button("New password…");
        password.getStyleClass().add("compose-secondary");
        password.setOnAction(e -> showPasswordForm(s));
        Button remove = new Button("Remove");
        remove.getStyleClass().addAll("compose-secondary", "danger-text");
        remove.setOnAction(e -> overlay.confirm("Remove " + s.mailbox().email() + "?",
                "Everything KDE Mail stored for it on this computer (cached mail, drafts, outbox and the saved "
                        + "password) will be removed. Your mail on TransIP is not touched.",
                "Remove", true, () -> {
                    try {
                        accounts.remove(s);
                        callbacks.removed(s);
                        reload();
                    } catch (Exception ex) {
                        error.setText("Couldn't remove everything: " + ex.getMessage());
                    }
                }));

        HBox row = new HBox(8, who, password, remove);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("settings-row");
        return row;
    }

    private void showAddForm() {
        MailboxForm form = new MailboxForm(null, "Add a TransIP mailbox", null, accounts.passwords().persistent(),
                mustAdd ? null : "Cancel", () -> formArea.getChildren().clear(), r -> {
            try {
                Accounts.Session s = accounts.add(r.mailbox(), r.password());
                formArea.getChildren().clear();
                boolean wasEmpty = mustAdd;
                mustAdd = false;
                back.setVisible(true);
                back.setManaged(true);
                reload();
                callbacks.added(s);
                if (wasEmpty) {
                    callbacks.back();
                }
            } catch (Exception e) {
                error.setText("Couldn't save the mailbox: " + e.getMessage());
            }
        });
        formArea.getChildren().setAll(form.node());
        form.focus();
    }

    private void showPasswordForm(Accounts.Session s) {
        MailboxForm form = new MailboxForm(s.mailbox(), "New password for " + s.mailbox().email(),
                "It's checked with TransIP before it's saved.", accounts.passwords().persistent(),
                "Cancel", () -> formArea.getChildren().clear(), r -> {
            try {
                Accounts.Session now = accounts.add(r.mailbox(), r.password());
                formArea.getChildren().clear();
                callbacks.replaced(s, now);
                reload();
            } catch (Exception e) {
                error.setText("Couldn't save the password: " + e.getMessage());
            }
        });
        formArea.getChildren().setAll(form.node());
        form.focus();
    }

    private static VBox section(String title, String explain, Node... content) {
        Label t = new Label(title);
        t.getStyleClass().add("settings-section");
        VBox box = new VBox(10, t);
        if (explain != null) {
            Label e = new Label(explain);
            e.getStyleClass().add("reader-meta");
            e.setWrapText(true);
            box.getChildren().add(e);
        }
        box.getChildren().addAll(content);
        return box;
    }
}
