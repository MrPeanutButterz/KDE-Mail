package com.kdemail.ui;

import com.kdemail.app.MailService;
import com.kdemail.store.DraftSummary;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.LongConsumer;

/**
 * The saved drafts, shown in place of the message list (Drafts in the sidebar).
 * Selecting one continues it in place of the list; Delete removes it after a confirmation.
 */
final class DraftsList {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM");

    private final ListView<DraftSummary> list = new ListView<>();
    private final Overlay overlay;
    private final LongConsumer onOpen;
    private final Runnable onChange;
    private MailService service;

    /**
     * @param onOpen   called with a draft's id when the user picks it
     * @param onChange called after a draft was deleted
     */
    DraftsList(Overlay overlay, LongConsumer onOpen, Runnable onChange) {
        this.overlay = overlay;
        this.onOpen = onOpen;
        this.onChange = onChange;
        list.getStyleClass().add("message-list");
        list.setPlaceholder(new Label("No drafts"));
        list.setCellFactory(lv -> new DraftCell());
        list.getSelectionModel().selectedItemProperty().addListener((obs, old, d) -> {
            if (d != null) {
                onOpen.accept(d.id());
            }
        });
        list.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) {
                delete();
                e.consume();
            }
        });
    }

    Node node() {
        return list;
    }

    void focus() {
        list.requestFocus();
    }

    /** Loads the drafts of this mailbox. */
    void show(MailService service) {
        this.service = service;
        list.getSelectionModel().clearSelection();
        reload();
    }

    void reload() {
        if (service == null) {
            return;
        }
        // No re-selecting afterwards: selecting opens the draft, and a reload must not do that.
        service.drafts().thenAccept(drafts -> Platform.runLater(() -> list.getItems().setAll(drafts)));
    }

    void clearSelection() {
        list.getSelectionModel().clearSelection();
    }

    private void delete() {
        DraftSummary d = list.getSelectionModel().getSelectedItem();
        if (d == null || service == null) {
            return;
        }
        MailService svc = service;
        overlay.confirm("Delete this draft?", "\"" + label(d) + "\" will be deleted here and on the server.",
                "Delete", true, () -> svc.deleteDraft(d.id()).thenRun(() -> Platform.runLater(() -> {
                    list.getSelectionModel().clearSelection();
                    reload();
                    onChange.run();
                })));
    }

    static String label(DraftSummary d) {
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
