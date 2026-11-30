package com.kdemail.ui;

import com.kdemail.app.FolderOrder;
import com.kdemail.store.FolderState;
import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/** Sidebar row: folder name, with the unread count in quiet text on the right. */
final class FolderCell extends ListCell<FolderState> {

    private final Label name = new Label();
    private final Label count = new Label();
    private final HBox box;

    FolderCell() {
        name.getStyleClass().add("folder-name");
        count.getStyleClass().add("folder-count");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        box = new HBox(name, spacer, count);
        box.setAlignment(Pos.CENTER_LEFT);
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
    }

    @Override
    protected void updateItem(FolderState folder, boolean empty) {
        super.updateItem(folder, empty);
        if (empty || folder == null) {
            setGraphic(null);
            return;
        }
        name.setText(FolderOrder.displayName(folder.fullName()));
        count.setText(folder.unreadCount() > 0 ? String.valueOf(folder.unreadCount()) : "");
        setGraphic(box);
    }
}
