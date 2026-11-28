package com.kdemail.ui;

import com.kdemail.app.DateGroups;
import com.kdemail.store.CachedMessage;
import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * One row of the message list: either a group header ("Today  3") or a compact
 * two-line message row (sender + time, then subject), with a dot for unread mail.
 */
final class MessageCell extends ListCell<DateGroups.Row> {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM");
    private static final DateTimeFormatter DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy");

    // header
    private final Label groupLabel = new Label();
    private final Label groupCount = new Label();
    private final HBox header = new HBox(8, groupLabel, groupCount);

    // message
    private final Region unreadDot = new Region();
    private final Label sender = new Label();
    private final Label marks = new Label();
    private final Label time = new Label();
    private final Label subject = new Label();
    private final VBox item;

    MessageCell() {
        groupLabel.getStyleClass().add("group-label");
        groupCount.getStyleClass().add("group-count");
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("group-header");

        unreadDot.getStyleClass().add("unread-dot");
        sender.getStyleClass().add("sender");
        marks.getStyleClass().add("marks");
        time.getStyleClass().add("time");
        subject.getStyleClass().add("subject");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        sender.setMinWidth(0);
        HBox top = new HBox(6, unreadDot, sender, spacer, marks, time);
        top.setAlignment(Pos.CENTER_LEFT);
        item = new VBox(2, top, subject);
        item.getStyleClass().add("message-row");

        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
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
        item.getStyleClass().remove("unread");
        if (!m.seen()) {
            item.getStyleClass().add("unread");
        }
        unreadDot.setVisible(!m.seen());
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
