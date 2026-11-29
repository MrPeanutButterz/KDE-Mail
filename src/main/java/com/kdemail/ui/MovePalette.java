package com.kdemail.ui;

import com.kdemail.app.FolderOrder;
import com.kdemail.store.FolderState;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * "Move to…" as a card over the window, like Linear's command menu: type to filter,
 * arrows to choose, Enter to move, Esc to cancel.
 */
final class MovePalette {

    private MovePalette() {
    }

    static void show(Overlay overlay, List<FolderState> folders, Consumer<FolderState> chosen) {
        TextField filter = new TextField();
        ListView<FolderState> list = new ListView<>();

        filter.setPromptText("Move to folder…");
        filter.getStyleClass().addAll("compose-field", "compose-subject");
        list.getStyleClass().add("folder-list");
        list.setCellFactory(lv -> new FolderCell());
        list.setPlaceholder(new Label("No folder with that name"));
        list.setPrefHeight(300);

        Runnable choose = () -> {
            FolderState f = list.getSelectionModel().getSelectedItem();
            if (f != null) {
                overlay.close();
                chosen.accept(f);
            }
        };
        Consumer<String> apply = text -> {
            String t = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
            list.getItems().setAll(folders.stream()
                    .filter(f -> t.isEmpty()
                            || FolderOrder.displayName(f.fullName()).toLowerCase(Locale.ROOT).contains(t)
                            || f.fullName().toLowerCase(Locale.ROOT).contains(t))
                    .toList());
            if (!list.getItems().isEmpty()) {
                list.getSelectionModel().select(0);
            }
        };
        filter.textProperty().addListener((obs, old, text) -> apply.accept(text));
        list.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 2) {
                choose.run();
            }
        });

        VBox card = new VBox(8, filter, list);
        card.setPrefWidth(420);
        card.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            switch (e.getCode()) {
                case ENTER -> {
                    choose.run();
                    e.consume();
                }
                case DOWN, UP -> {
                    int i = list.getSelectionModel().getSelectedIndex() + (e.getCode() == javafx.scene.input.KeyCode.DOWN ? 1 : -1);
                    if (i >= 0 && i < list.getItems().size()) {
                        list.getSelectionModel().select(i);
                        list.scrollTo(Math.max(0, i - 3));
                    }
                    e.consume();
                }
                default -> { }
            }
        });
        apply.accept("");
        overlay.show(card, null);
        Platform.runLater(filter::requestFocus);
    }
}
