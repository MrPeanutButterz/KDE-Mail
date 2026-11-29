package com.kdemail.ui;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The command menu (Ctrl/Cmd+K), like Linear's: one card over the window with everything
 * the app can do right now. Type to filter, arrows to choose, Enter to run, Esc to close.
 */
final class CommandMenu {

    /**
     * One thing the menu can do.
     *
     * @param group    section shown on the right ("Message", "Go to", …)
     * @param title    what the user reads and types
     * @param shortcut the key that does the same outside the menu, or null
     * @param keywords extra words that also match (not shown)
     */
    record Command(String group, String title, String shortcut, String keywords, Runnable action) {

        Command(String group, String title, String shortcut, Runnable action) {
            this(group, title, shortcut, "", action);
        }

        private String haystack() {
            return (title + " " + group + " " + (keywords == null ? "" : keywords)).toLowerCase(Locale.ROOT);
        }
    }

    private CommandMenu() {
    }

    /**
     * The commands that match {@code query}: every word must appear in the title, group or
     * keywords. Titles that start with the query come first; otherwise the given order stays.
     */
    static List<Command> filter(List<Command> commands, String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return commands;
        }
        String[] words = q.split("\\s+");
        List<Command> hits = new ArrayList<>();
        for (Command c : commands) {
            String hay = c.haystack();
            boolean all = true;
            for (String w : words) {
                if (!hay.contains(w)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                hits.add(c);
            }
        }
        hits.sort(Comparator.comparingInt(c -> rank(c, q)));
        return hits;
    }

    private static int rank(Command c, String q) {
        String title = c.title().toLowerCase(Locale.ROOT);
        if (title.startsWith(q)) {
            return 0;
        }
        for (String word : title.split("[\\s/.›-]+")) {
            if (word.startsWith(q)) {
                return 1;
            }
        }
        return 2;
    }

    static void show(Overlay overlay, List<Command> commands) {
        TextField filter = new TextField();
        ListView<Command> list = new ListView<>();

        filter.setPromptText("Type a command or search…");
        filter.getStyleClass().addAll("compose-field", "compose-subject", "command-filter");
        list.getStyleClass().addAll("folder-list", "command-list");
        list.setCellFactory(lv -> new CommandCell());
        list.setPlaceholder(new Label("No matching command"));
        list.setPrefHeight(360);

        Runnable run = () -> {
            Command c = list.getSelectionModel().getSelectedItem();
            if (c != null) {
                overlay.close();
                // After the card is gone, so a command can open a card of its own (Move to…).
                Platform.runLater(c.action());
            }
        };
        Consumer<String> apply = text -> {
            list.getItems().setAll(filter(commands, text));
            if (!list.getItems().isEmpty()) {
                list.getSelectionModel().select(0);
                list.scrollTo(0);
            }
        };
        filter.textProperty().addListener((obs, old, text) -> apply.accept(text));
        list.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 1 && list.getSelectionModel().getSelectedItem() != null) {
                run.run();
            }
        });

        Label hint = new Label("↑↓ to choose  ·  Enter to run  ·  Esc to close");
        hint.getStyleClass().add("command-hint");

        VBox card = new VBox(8, filter, list, hint);
        card.setPrefWidth(560);
        card.getStyleClass().add("command-menu");
        card.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                run.run();
                e.consume();
            } else if (e.getCode() == KeyCode.DOWN || e.getCode() == KeyCode.UP) {
                int size = list.getItems().size();
                if (size > 0) {
                    int i = list.getSelectionModel().getSelectedIndex() + (e.getCode() == KeyCode.DOWN ? 1 : -1);
                    i = Math.floorMod(i, size); // wraps around, like Linear
                    list.getSelectionModel().select(i);
                    list.scrollTo(Math.max(0, i - 4));
                }
                e.consume();
            } else if (e.getCode() == KeyCode.K && e.isShortcutDown()) {
                overlay.close(); // Ctrl+K again closes it
                e.consume();
            }
        });
        apply.accept("");
        overlay.show(card, null);
        Platform.runLater(filter::requestFocus);
    }

    private static final class CommandCell extends ListCell<Command> {
        private final Label title = new Label();
        private final Label group = new Label();
        private final Label shortcut = new Label();
        private final HBox box;

        CommandCell() {
            title.getStyleClass().add("command-title");
            title.setTextOverrun(OverrunStyle.ELLIPSIS);
            title.setMinWidth(0);
            group.getStyleClass().add("command-group");
            group.setMinWidth(Region.USE_PREF_SIZE);
            shortcut.getStyleClass().add("command-key");
            shortcut.setMinWidth(Region.USE_PREF_SIZE);
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            box = new HBox(10, title, spacer, group, shortcut);
            box.setAlignment(Pos.CENTER_LEFT);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        }

        @Override
        protected void updateItem(Command c, boolean empty) {
            super.updateItem(c, empty);
            if (empty || c == null) {
                setGraphic(null);
                return;
            }
            title.setText(c.title());
            group.setText(c.group());
            boolean key = c.shortcut() != null && !c.shortcut().isBlank();
            shortcut.setText(key ? c.shortcut() : "");
            shortcut.setVisible(key);
            shortcut.setManaged(key);
            setGraphic(box);
        }
    }
}
