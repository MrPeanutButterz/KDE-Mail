package com.kdemail.ui;

import com.kdemail.app.MailService;
import com.kdemail.store.DraftSummary;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.function.LongConsumer;

/** The list of saved drafts: Enter or double-click continues one, Delete removes it. */
final class DraftsWindow {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM");

    private final MailService service;
    private final LongConsumer onOpen;
    private final Runnable onChange;
    private final Stage stage = new Stage();
    private final ListView<DraftSummary> list = new ListView<>();

    /**
     * @param onOpen   called with a draft's id when the user wants to continue it
     * @param onChange called after a draft was deleted
     */
    DraftsWindow(MailService service, Window owner, boolean dark, LongConsumer onOpen, Runnable onChange) {
        this.service = service;
        this.onOpen = onOpen;
        this.onChange = onChange;

        Label title = new Label("Drafts");
        title.getStyleClass().add("crumb");

        list.getStyleClass().add("message-list");
        list.setPlaceholder(new Label("No drafts"));
        list.setCellFactory(lv -> new DraftCell());
        list.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 2) {
                open();
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        Button delete = new Button("Delete");
        delete.getStyleClass().add("compose-secondary");
        delete.setOnAction(e -> delete());
        Button open = new Button("Open");
        open.getStyleClass().addAll("accent", "compose-send");
        open.setOnAction(e -> open());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(8, spacer, delete, open);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.getStyleClass().add("compose-footer");

        VBox content = new VBox(10, title, list, footer);
        content.getStyleClass().add("compose");
        if (dark) {
            content.getStyleClass().add("dark");
        }

        Scene scene = new Scene(content, 520, 420);
        scene.getStylesheets().add(owner.getScene().getStylesheets().get(0));
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                open();
                e.consume();
            } else if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) {
                delete();
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                stage.close();
                e.consume();
            }
        });
        stage.setTitle("Drafts");
        stage.initOwner(owner);
        stage.setScene(scene);
    }

    void show() {
        reload();
        stage.show();
        list.requestFocus();
    }

    private void reload() {
        service.drafts().thenAccept(drafts -> Platform.runLater(() -> {
            list.getItems().setAll(drafts);
            if (!drafts.isEmpty()) {
                list.getSelectionModel().select(0);
            }
        }));
    }

    private void open() {
        DraftSummary d = list.getSelectionModel().getSelectedItem();
        if (d != null) {
            stage.close();
            onOpen.accept(d.id());
        }
    }

    private void delete() {
        DraftSummary d = list.getSelectionModel().getSelectedItem();
        if (d == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "\"" + label(d) + "\" will be deleted here and on the server.", ButtonType.CANCEL, ButtonType.OK);
        confirm.setHeaderText("Delete this draft?");
        confirm.initOwner(stage);
        Optional<ButtonType> answer = confirm.showAndWait();
        if (answer.isPresent() && answer.get() == ButtonType.OK) {
            service.deleteDraft(d.id()).thenRun(() -> Platform.runLater(() -> {
                reload();
                onChange.run();
            }));
        }
    }

    private static String label(DraftSummary d) {
        return d.subject().isBlank() ? "(no subject)" : d.subject();
    }

    private static final class DraftCell extends ListCell<DraftSummary> {
        private final Label subject = new Label();
        private final Label to = new Label();
        private final Label time = new Label();
        private final VBox box;

        DraftCell() {
            subject.getStyleClass().add("sender");
            to.getStyleClass().add("subject");
            time.getStyleClass().add("time");
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox top = new HBox(6, subject, spacer, time);
            top.setAlignment(Pos.CENTER_LEFT);
            box = new VBox(2, top, to);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            getStyleClass().add("item-cell");
        }

        @Override
        protected void updateItem(DraftSummary d, boolean empty) {
            super.updateItem(d, empty);
            if (empty || d == null) {
                setGraphic(null);
                return;
            }
            subject.setText(label(d));
            to.setText(d.to().isBlank() ? "No recipients yet" : "To: " + d.to());
            time.setText(when(d));
            setGraphic(box);
        }

        private static String when(DraftSummary d) {
            if (d.updatedAt() == null) {
                return "";
            }
            ZonedDateTime t = d.updatedAt().atZoneSameInstant(ZoneId.systemDefault());
            return t.toLocalDate().equals(LocalDate.now()) ? TIME.format(t) : DAY.format(t);
        }
    }
}
