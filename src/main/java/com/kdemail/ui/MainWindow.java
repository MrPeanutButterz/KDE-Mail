package com.kdemail.ui;

import com.kdemail.app.DateGroups;
import com.kdemail.app.FolderOrder;
import com.kdemail.app.MailService;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.sync.SyncReport;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletionException;

/**
 * The main window, laid out like Linear: a quiet grey sidebar with folders, and a white
 * card holding a header bar, the message list grouped by day, and the reader.
 *
 * <p>Everything slow goes through {@link MailService}; results come back to the JavaFX
 * thread with {@link Platform#runLater}.
 */
final class MainWindow {

    private static final DateTimeFormatter READER_DATE = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm");

    private final MailService service;
    private final BorderPane root = new BorderPane();

    private final ListView<FolderState> folderList = new ListView<>();
    private final ListView<DateGroups.Row> messageList = new ListView<>();
    private final Label crumb = new Label();
    private final Label status = new Label();

    private final Label readerSubject = new Label();
    private final Label readerFrom = new Label();
    private final Label readerTo = new Label();
    private final TextArea readerBody = new TextArea();
    private final VBox reader = new VBox();
    private final Label readerEmpty = new Label("Select a message");

    private FolderState currentFolder;
    private CachedMessage currentMessage;
    private long currentMessageFolderId = -1;
    private boolean syncing;

    MainWindow(MailService service) {
        this.service = service;
        build();
    }

    Parent root() {
        return root;
    }

    /** Shows the cache first, then syncs with the server. */
    void start() {
        reloadFolders().thenRun(() -> Platform.runLater(this::sync));
    }

    /** J/K move through the list, F5 syncs. Ignored while typing in an editable field. */
    void installShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getTarget() instanceof TextInputControl t && t.isEditable()) {
                return;
            }
            if (e.isShortcutDown() || e.isAltDown()) {
                return;
            }
            if (e.getCode() == KeyCode.J) {
                moveSelection(1);
                e.consume();
            } else if (e.getCode() == KeyCode.K) {
                moveSelection(-1);
                e.consume();
            } else if (e.getCode() == KeyCode.F5) {
                sync();
                e.consume();
            }
        });
    }

    // ---- layout ------------------------------------------------------------------------

    private void build() {
        root.getStyleClass().add("app-root");
        root.setLeft(buildSidebar());

        VBox card = new VBox(buildHeader(), buildContent());
        card.getStyleClass().add("main-card");
        VBox.setVgrow(card.getChildren().get(1), Priority.ALWAYS);
        BorderPane.setMargin(card, new Insets(8, 8, 8, 0));
        root.setCenter(card);
    }

    private Region buildSidebar() {
        Label account = new Label(service.accountEmail());
        account.getStyleClass().add("account-label");
        account.setMaxWidth(Double.MAX_VALUE);

        Label section = new Label("Folders");
        section.getStyleClass().add("sidebar-section");

        folderList.getStyleClass().add("folder-list");
        folderList.setCellFactory(lv -> new FolderCell());
        folderList.getSelectionModel().selectedItemProperty().addListener((obs, old, folder) -> {
            if (folder != null && (currentFolder == null || folder.id() != currentFolder.id())) {
                openFolder(folder);
            }
        });
        VBox.setVgrow(folderList, Priority.ALWAYS);

        VBox sidebar = new VBox(account, section, folderList);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(232);
        sidebar.setMinWidth(180);
        return sidebar;
    }

    private Region buildHeader() {
        crumb.getStyleClass().add("crumb");
        status.getStyleClass().add("status");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(crumb, spacer, status);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("header-bar");
        return header;
    }

    private Region buildContent() {
        messageList.getStyleClass().add("message-list");
        messageList.setCellFactory(lv -> new MessageCell());
        messageList.setPlaceholder(new Label("No messages"));
        messageList.getSelectionModel().selectedItemProperty().addListener((obs, old, row) -> {
            if (row instanceof DateGroups.Item item) {
                openMessage(item.message());
            }
        });

        readerSubject.getStyleClass().add("reader-subject");
        readerSubject.setWrapText(true);
        readerFrom.getStyleClass().add("reader-meta");
        readerTo.getStyleClass().add("reader-meta");
        readerBody.getStyleClass().add("reader-body");
        readerBody.setEditable(false);
        readerBody.setWrapText(true);
        VBox.setVgrow(readerBody, Priority.ALWAYS);
        reader.getChildren().addAll(readerSubject, readerFrom, readerTo, readerBody);
        reader.getStyleClass().add("reader");
        reader.setVisible(false);
        readerEmpty.getStyleClass().add("reader-empty");

        StackPane readerPane = new StackPane(readerEmpty, reader);
        readerPane.getStyleClass().add("reader-pane");

        SplitPane split = new SplitPane(messageList, readerPane);
        split.setOrientation(Orientation.HORIZONTAL);
        split.setDividerPositions(0.42);
        SplitPane.setResizableWithParent(messageList, false);
        return split;
    }

    // ---- behaviour ---------------------------------------------------------------------

    private java.util.concurrent.CompletableFuture<Void> reloadFolders() {
        return service.folders().thenAccept(folders -> Platform.runLater(() -> showFolders(folders)))
                .exceptionally(e -> {
                    Platform.runLater(() -> status.setText("Couldn't read the cache: " + reason(e)));
                    return null;
                });
    }

    private void showFolders(List<FolderState> folders) {
        long keep = currentFolder == null ? -1 : currentFolder.id();
        folderList.getItems().setAll(folders);
        FolderState select = folders.stream().filter(f -> f.id() == keep).findFirst()
                .orElse(folders.isEmpty() ? null : folders.get(0));
        if (select != null) {
            currentFolder = null; // force a reload of the list with fresh data
            folderList.getSelectionModel().select(select);
            if (currentFolder == null) {
                // Same record as before (nothing changed), so the selection listener didn't fire.
                openFolder(select);
            }
        }
    }

    private void openFolder(FolderState folder) {
        currentFolder = folder;
        crumb.setText(service.accountEmail() + "  ›  " + FolderOrder.displayName(folder.fullName()));
        long keepUid = currentMessage != null && currentMessageFolderId == folder.id() ? currentMessage.uid() : -1;
        service.messages(folder.id()).whenComplete((msgs, err) -> Platform.runLater(() -> {
            if (currentFolder == null || currentFolder.id() != folder.id()) {
                return; // another folder was picked meanwhile
            }
            if (err != null) {
                status.setText("Couldn't read the cache: " + reason(err));
                return;
            }
            List<DateGroups.Row> rows = DateGroups.group(msgs, LocalDate.now(), ZoneId.systemDefault());
            messageList.getItems().setAll(rows);
            selectUid(rows, keepUid);
        }));
    }

    private void selectUid(List<DateGroups.Row> rows, long uid) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i) instanceof DateGroups.Item item && item.message().uid() == uid) {
                messageList.getSelectionModel().select(i);
                return;
            }
        }
        currentMessage = null;
        reader.setVisible(false);
        readerEmpty.setVisible(true);
    }

    private void openMessage(CachedMessage m) {
        FolderState folder = currentFolder;
        if (folder == null) {
            return;
        }
        currentMessage = m;
        currentMessageFolderId = folder.id();
        readerEmpty.setVisible(false);
        reader.setVisible(true);
        readerSubject.setText(m.subject() == null || m.subject().isBlank() ? "(no subject)" : m.subject());
        readerFrom.setText(nullToEmpty(m.from())
                + (m.sentAt() == null ? "" : "  ·  " + READER_DATE.format(
                        m.sentAt().atZoneSameInstant(ZoneId.systemDefault()))));
        readerTo.setText(m.to() == null ? "" : "To: " + m.to());
        readerBody.setText("Loading…");

        service.bodyText(folder, m.uid()).whenComplete((text, err) -> Platform.runLater(() -> {
            if (currentMessage != m) {
                return; // the user moved on
            }
            if (err != null) {
                readerBody.setText("Couldn't load this message.\n\n" + reason(err));
            } else {
                readerBody.setText(text.isBlank() ? "(This message has no text.)" : text);
                readerBody.positionCaret(0);
                readerBody.setScrollTop(0);
            }
        }));
    }

    private void sync() {
        if (syncing) {
            return;
        }
        syncing = true;
        status.setText("Syncing…");
        service.sync().whenComplete((report, err) -> Platform.runLater(() -> {
            syncing = false;
            if (err != null) {
                status.setText("Offline · " + reason(err));
                return;
            }
            status.setText(summary(report));
            reloadFolders();
        }));
    }

    private void moveSelection(int delta) {
        List<DateGroups.Row> rows = messageList.getItems();
        int i = messageList.getSelectionModel().getSelectedIndex();
        do {
            i += delta;
        } while (i >= 0 && i < rows.size() && rows.get(i) instanceof DateGroups.Header);
        if (i >= 0 && i < rows.size()) {
            messageList.getSelectionModel().select(i);
            messageList.scrollTo(Math.max(0, i - 3));
        }
    }

    private static String summary(SyncReport report) {
        String s = report.totalNew() == 0 ? "Up to date" : report.totalNew() + " new";
        int failed = report.failures().size();
        return failed == 0 ? s : s + " · " + failed + " folder(s) failed";
    }

    private static String reason(Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
