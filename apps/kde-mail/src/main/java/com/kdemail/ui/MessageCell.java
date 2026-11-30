package com.kdemail.ui;

import com.kdemail.app.DateGroups;
import com.kdemail.store.CachedMessage;
import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.OverrunStyle;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * One row of the message list: either a group header ("Unread  3") or a single line
 * (read/unread icon, sender, subject, marks, time). Unread mail uses a closed envelope,
 * read mail an open one.
 */
final class MessageCell extends ListCell<DateGroups.Row> {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM");
    private static final DateTimeFormatter DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy");
    private static final double ICON = 15;

    // header
    private final Label groupLabel = new Label();
    private final Label groupCount = new Label();
    private final HBox header = new HBox(8, groupLabel, groupCount);

    // message
    private final SVGPath stateIcon = new SVGPath();
    private final StackPane stateBox = new StackPane();
    private final Label sender = new Label();
    private final Label subject = new Label();
    private final Label marks = new Label();
    private final Label time = new Label();
    private final HBox item;

    MessageCell() {
        groupLabel.getStyleClass().add("group-label");
        groupCount.getStyleClass().add("group-count");
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("group-header");

        stateIcon.getStyleClass().add("mail-state");
        stateIcon.setMouseTransparent(true);
        stateIcon.setManaged(false);
        stateBox.getChildren().add(stateIcon);
        stateBox.setMinSize(16, 16);
        stateBox.setPrefSize(16, 16);
        stateBox.setMaxSize(16, 16);
        stateBox.setMouseTransparent(true);

        sender.getStyleClass().add("sender");
        sender.setMinWidth(80);
        sender.setPrefWidth(180);
        sender.setMaxWidth(240);
        sender.setTextOverrun(OverrunStyle.ELLIPSIS);
        subject.getStyleClass().add("subject");
        subject.setMinWidth(0);
        subject.setTextOverrun(OverrunStyle.ELLIPSIS);
        HBox.setHgrow(subject, Priority.ALWAYS);
        marks.getStyleClass().add("marks");
        time.getStyleClass().add("time");
        time.setMinWidth(Region.USE_PREF_SIZE);
        item = new HBox(12, stateBox, sender, subject, marks, time);
        item.setAlignment(Pos.CENTER_LEFT);
        item.getStyleClass().add("message-row");

        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        if (getGraphic() instanceof Region graphic) {
            double w = getWidth() - snappedLeftInset() - snappedRightInset();
            if (w > 0 && Math.abs(graphic.getPrefWidth() - w) > 1) {
                graphic.setPrefWidth(w);
            }
        }
    }

    @Override
    protected void updateItem(DateGroups.Row row, boolean empty) {
        super.updateItem(row, empty);
        getStyleClass().removeAll("header-cell", "item-cell");
        if (empty || row == null) {
            setGraphic(null);
            setMouseTransparent(false);
            return;
        }
        switch (row) {
            case DateGroups.Header h -> {
                groupLabel.setText(h.label());
                groupCount.setText(String.valueOf(h.count()));
                getStyleClass().add("header-cell");
                setMouseTransparent(true);
                setGraphic(header);
            }
            case DateGroups.Item i -> {
                show(i.message());
                getStyleClass().add("item-cell");
                setMouseTransparent(false);
                setGraphic(item);
            }
        }
    }

    private void show(CachedMessage m) {
        sender.setText(displayName(m.from()));
        subject.setText(m.subject() == null || m.subject().isBlank() ? "(no subject)" : m.subject());
        time.setText(when(m));
        StringBuilder sb = new StringBuilder();
        if (m.flagged()) {
            sb.append('★');
        }
        if (m.hasAttachments()) {
            sb.append(sb.isEmpty() ? "" : " ").append("att");
        }
        marks.setText(sb.toString());
        boolean marked = !sb.isEmpty();
        marks.setVisible(marked);
        marks.setManaged(marked);

        boolean unread = !m.seen();
        Icons.showAt(stateIcon, unread ? Icons.MAIL : Icons.MAIL_OPEN, ICON);
        item.getStyleClass().remove("unread");
        stateIcon.getStyleClass().remove("unread");
        if (unread) {
            item.getStyleClass().add("unread");
            stateIcon.getStyleClass().add("unread");
        }
    }

    private static String when(CachedMessage m) {
        if (m.sentAt() == null) {
            return "";
        }
        ZonedDateTime t = m.sentAt().atZoneSameInstant(ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        if (t.toLocalDate().equals(today)) {
            return TIME.format(t);
        }
        return t.getYear() == today.getYear() ? DAY.format(t) : DAY_YEAR.format(t);
    }

    /** {@code "Jane Doe" <jane@example.com>} becomes {@code Jane Doe}; a bare address stays as is. */
    static String displayName(String from) {
        if (from == null || from.isBlank()) {
            return "(unknown sender)";
        }
        String s = from.trim();
        int lt = s.indexOf('<');
        if (lt > 0) {
            // Names may contain commas ("Doe, Jane" <jane@example.com>), so cut at the first '<'.
            String name = s.substring(0, lt).trim().replaceAll("^\"|\"$", "").trim();
            if (!name.isEmpty() && !name.contains("@")) {
                return name;
            }
        }
        if (lt == 0) {
            int gt = s.indexOf('>');
            return gt > 1 ? s.substring(1, gt) : s;
        }
        int comma = s.indexOf(',');
        return comma > 0 ? s.substring(0, comma).trim() : s;
    }
}
