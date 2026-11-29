package com.kdemail.ui;

import com.kdemail.app.FolderOrder;
import com.kdemail.store.FolderState;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * "Move to…": a quick, keyboard-first folder picker in the style of Linear's command menu.
 * Type to filter, arrows to choose, Enter to move, Esc to cancel.
 */
final class MoveDialog {

    private final Stage stage = new Stage();
    private final TextField filter = new TextField();
    private final ListView<FolderState> list = new ListView<>();
    private final List<FolderState> all;
    private final Consumer<FolderState> chosen;

    private MoveDialog(Window owner, boolean dark, List<FolderState> folders, Consumer<FolderState> chosen) {
        this.all = folders;
        this.chosen = chosen;

        filter.setPromptText("Move to folder…");
        filter.getStyleClass().addAll("compose-field", "compose-subject");
        filter.textProperty().addListener((obs, old, text) -> applyFilter(text));

        list.getStyleClass().add("folder-list");
        list.setCellFactory(lv -> new FolderCell());
        list.setPlaceholder(new Label("No folder with that name"));
        list.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 2) {
                choose();
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        VBox content = new VBox(8, filter, list);
        content.getStyleClass().add("compose");
        if (dark) {
            content.getStyleClass().add("dark");
        }
        Scene scene = new Scene(content, 420, 380);
        scene.getStylesheets().add(owner.getScene().getStylesheets().get(0));
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            switch (e.getCode()) {
                case ENTER -> {
                    choose();
                    e.consume();
                }
                case ESCAPE -> {
                    stage.close();
                    e.consume();
                }
                case DOWN -> {
                    move(1);
                    e.consume();
                }
                case UP -> {
                    move(-1);
                    e.consume();
                }
                default -> { }
            }
        });
        stage.setTitle("Move to");
        stage.initOwner(owner);
        stage.setScene(scene);
        applyFilter("");
    }

    /** Shows the picker; {@code chosen} gets the folder when the user picks one. */
    static void pick(Window owner, boolean dark, List<FolderState> folders, Consumer<FolderState> chosen) {
        MoveDialog d = new MoveDialog(owner, dark, folders, chosen);
        d.stage.show();
        d.filter.requestFocus();
    }

    private void applyFilter(String text) {
        String t = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        list.getItems().setAll(all.stream()
                .filter(f -> t.isEmpty() || FolderOrder.displayName(f.fullName()).toLowerCase(Locale.ROOT).contains(t)
                        || f.fullName().toLowerCase(Locale.ROOT).contains(t))
                .toList());
        if (!list.getItems().isEmpty()) {
            list.getSelectionModel().select(0);
        }
    }

    private void move(int delta) {
        int i = list.getSelectionModel().getSelectedIndex() + delta;
        if (i >= 0 && i < list.getItems().size()) {
            list.getSelectionModel().select(i);
            list.scrollTo(Math.max(0, i - 3));
        }
    }

    private void choose() {
        FolderState f = list.getSelectionModel().getSelectedItem();
        if (f != null) {
            stage.close();
            chosen.accept(f);
        }
    }
}
