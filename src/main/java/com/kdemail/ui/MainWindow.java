package com.kdemail.ui;

import com.kdemail.app.DateGroups;
import com.kdemail.app.FolderOrder;
import com.kdemail.app.Accounts;
import com.kdemail.app.MailService;
import com.kdemail.app.Replies;
import com.kdemail.app.Settings;
import com.kdemail.mail.Draft;
import com.kdemail.mail.IdleWatcher;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.sync.SyncReport;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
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
import java.util.List;
import java.util.concurrent.CompletionException;
import javafx.util.Duration;

/**
 * The main window, laid out like Linear: a quiet grey sidebar with folders, and a white
 * card holding a header bar, the message list grouped by day, and the reader.
 *
 * <p>Everything slow goes through {@link MailService}; results come back to the JavaFX
 * thread with {@link Platform#runLater}.
 */
final class MainWindow {

    private final Accounts accounts;
    private Accounts.Session current;
    private MailService service;
    private final MenuButton accountMenu = new MenuButton();
    /** Live-mail bookkeeping per mailbox. */
    private final java.util.Map<Accounts.Session, Live> live = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class Live {
        boolean initialSyncDone; // no "500 new messages" toast on the very first sync
        boolean inboxSyncRunning;
        boolean inboxSyncAgain;
        IdleWatcher.State state = IdleWatcher.State.CONNECTING;
        String detail;
    }
    private final BorderPane root = new BorderPane();

    private final ListView<FolderState> folderList = new ListView<>();
    private final ListView<DateGroups.Row> messageList = new ListView<>();
    private final Label crumb = new Label();
    private final Label status = new Label();

    private final ReaderPane reader;
    private final Settings settings;
    private final Button themeToggle = new Button();
    private Theme theme = Theme.LIGHT;
    private final Label outboxLabel = new Label();
    private final Button draftsButton = new Button("Drafts");
    private Scene scene;

    private FolderState currentFolder;
    private CachedMessage currentMessage;
    private long currentMessageFolderId = -1;
    private boolean syncing;

    // live mail (milestone 4)
    private final StackPane overlay = new StackPane();
    private final Label liveLabel = new Label();
    private final Label toast = new Label();
    private final PauseTransition toastTimer = new PauseTransition(Duration.seconds(4));
    private final DesktopNotifier notifier = new DesktopNotifier();

    MainWindow(Accounts accounts, Accounts.Session first, HostServices host, Settings settings) {
        this.accounts = accounts;
        this.current = first;
        this.service = first.service();
        this.settings = settings;
        for (Accounts.Session s : accounts.sessions()) {
            live.put(s, new Live());
        }
        this.reader = new ReaderPane(service, host);
        reader.setActions(() -> reply(false), () -> reply(true), this::forward, this::editServerDraft);
        build();
    }

    Parent root() {
        return overlay;
    }

    /** Shows the cache first, then syncs with the server; other mailboxes sync in the background. */
    void start() {
        refreshDrafts();
        refreshOutbox();
        reloadFolders().thenRun(() -> Platform.runLater(this::sync));
        for (Accounts.Session s : accounts.sessions()) {
            if (s != current) {
                syncInBackground(s);
            }
        }
    }

    // ---- mailboxes ---------------------------------------------------------------------

    /** Shows another mailbox: its folders, drafts, outbox and live state. */
    void switchTo(Accounts.Session s) {
        if (s == current) {
            return;
        }
        current = s;
        service = s.service();
        settings.set("mailbox", s.mailbox().email()); // open this one next time
        live.computeIfAbsent(s, k -> new Live());
        currentFolder = null;
        currentMessage = null;
        currentMessageFolderId = -1;
        messageList.getItems().clear();
        folderList.getItems().clear();
        reader.setService(service);
        crumb.setText("");
        status.setText("");
        rebuildAccountMenu();
        showLive(s);
        refreshDrafts();
        refreshOutbox();
        reloadFolders().thenRun(() -> Platform.runLater(this::sync));
    }

    private void rebuildAccountMenu() {
        accountMenu.setText(current.mailbox().label());
        accountMenu.getItems().clear();
        int n = 1;
        for (Accounts.Session s : accounts.sessions()) {
            String prefix = s == current ? "\u2713  " : "     ";
            MenuItem item = new MenuItem(prefix + s.mailbox().label() + "   " + s.mailbox().email()
                    + (n <= 9 ? "   Ctrl+" + n : ""));
            item.setOnAction(e -> switchTo(s));
            accountMenu.getItems().add(item);
            n++;
        }
        MenuItem add = new MenuItem("Add mailbox\u2026");
        add.setOnAction(e -> addMailbox());
        MenuItem manage = new MenuItem("Manage mailboxes\u2026");
        manage.setOnAction(e -> manageMailboxes());
        accountMenu.getItems().addAll(new SeparatorMenuItem(), add, manage);
    }

    private void addMailbox() {
        if (scene == null) {
            return;
        }
        MailboxDialog.add(scene.getWindow(), theme == Theme.DARK, accounts.passwords().persistent()).ifPresent(r -> {
            try {
                Accounts.Session s = accounts.add(r.mailbox(), r.password());
                mailboxAdded(s);
            } catch (Exception e) {
                showToast("Couldn't save the mailbox: " + e.getMessage());
            }
        });
    }

    private void manageMailboxes() {
        if (scene == null) {
            return;
        }
        new MailboxesWindow(accounts, scene.getWindow(), theme == Theme.DARK, new MailboxesWindow.Callbacks() {
            @Override
            public void added(Accounts.Session s) {
                mailboxAdded(s);
            }

            @Override
            public void replaced(Accounts.Session old, Accounts.Session now) {
                live.remove(old);
                live.put(now, new Live());
                if (current == old) {
                    current = null;
                    switchTo(now);
                } else {
                    rebuildAccountMenu();
                    syncInBackground(now);
                }
            }

            @Override
            public void removed(Accounts.Session s) {
                live.remove(s);
                if (current != s) {
                    rebuildAccountMenu();
                    return;
                }
                List<Accounts.Session> left = accounts.sessions();
                if (!left.isEmpty()) {
                    current = null;
                    switchTo(left.get(0));
                    return;
                }
                // The last one is gone: ask for a new mailbox, or quit.
                java.util.Optional<MailboxDialog.Result> r = MailboxDialog.add(scene.getWindow(),
                        theme == Theme.DARK, accounts.passwords().persistent());
                if (r.isEmpty()) {
                    Platform.exit();
                    return;
                }
                try {
                    current = null;
                    mailboxAdded(accounts.add(r.get().mailbox(), r.get().password()));
                } catch (Exception e) {
                    Platform.exit();
                }
            }
        }).show();
    }

    private void mailboxAdded(Accounts.Session s) {
        live.put(s, new Live());
        if (current == null) {
            current = s; // switchTo needs a different current; set and refresh directly
            service = s.service();
            reader.setService(service);
            rebuildAccountMenu();
            refreshDrafts();
            refreshOutbox();
            reloadFolders().thenRun(() -> Platform.runLater(this::sync));
        } else {
            switchTo(s);
        }
    }

    /** First sync of a mailbox that isn't on screen; new mail there is announced afterwards. */
    private void syncInBackground(Accounts.Session s) {
        s.service().sync().whenComplete((report, err) -> Platform.runLater(() -> {
            Live l = live.get(s);
            if (l != null) {
                l.initialSyncDone = true;
            }
            if (err == null) {
                s.service().retryOutbox();
            }
        }));
    }

    /** Applies the saved theme (light by default) to the window. */
    void initTheme(Scene scene) {
        this.scene = scene;
        applyTheme(Theme.parse(settings.get("theme", "light")));
    }

    private void toggleTheme() {
        applyTheme(theme.other());
        settings.set("theme", theme.key());
    }

    private void applyTheme(Theme t) {
        theme = t;
        if (scene != null) {
            t.apply(scene);
        }
        reader.setDark(t == Theme.DARK);
        themeToggle.setText(t == Theme.DARK ? "☀" : "☾");
    }

    /**
     * J/K move through the list, C compose, R reply, A reply all, F forward, F5 syncs,
     * Ctrl/Cmd+1..9 switches mailbox, Ctrl/Cmd+Shift+L switches theme. Single letters are
     * ignored while typing.
     */
    void installShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.isShortcutDown() && e.isShiftDown() && e.getCode() == KeyCode.L) {
                toggleTheme();
                e.consume();
                return;
            }
            if (e.isShortcutDown() && !e.isShiftDown() && e.getCode().isDigitKey()) {
                int index = e.getCode().getCode() - KeyCode.DIGIT1.getCode(); // Ctrl+1 = first mailbox
                List<Accounts.Session> all = accounts.sessions();
                if (index >= 0 && index < all.size() && e.getCode() != KeyCode.DIGIT0) {
                    switchTo(all.get(index));
                    e.consume();
                    return;
                }
            }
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
            } else if (e.getCode() == KeyCode.C) {
                compose(Draft.empty());
                e.consume();
            } else if (e.getCode() == KeyCode.R) {
                reply(false);
                e.consume();
            } else if (e.getCode() == KeyCode.A) {
                reply(true);
                e.consume();
            } else if (e.getCode() == KeyCode.F) {
                forward();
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

        toast.getStyleClass().add("toast");
        toast.setVisible(false);
        toast.setMouseTransparent(true);
        StackPane.setAlignment(toast, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(toast, new Insets(0, 24, 24, 0));
        toastTimer.setOnFinished(e -> {
            FadeTransition out = new FadeTransition(Duration.millis(250), toast);
            out.setToValue(0);
            out.setOnFinished(x -> toast.setVisible(false));
            out.play();
        });
        overlay.getChildren().addAll(root, toast);
    }

    private Region buildSidebar() {
        accountMenu.getStyleClass().add("account-switcher");
        accountMenu.setMaxWidth(Double.MAX_VALUE);
        accountMenu.setFocusTraversable(false);
        rebuildAccountMenu();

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

        Button newMessage = new Button("New message");
        newMessage.getStyleClass().add("compose-button");
        newMessage.setMaxWidth(Double.MAX_VALUE);
        newMessage.setFocusTraversable(false);
        newMessage.setOnAction(e -> compose(Draft.empty()));

        draftsButton.getStyleClass().add("drafts-button");
        draftsButton.setMaxWidth(Double.MAX_VALUE);
        draftsButton.setFocusTraversable(false);
        draftsButton.setOnAction(e -> showDrafts());

        VBox sidebar = new VBox(accountMenu, newMessage, draftsButton, section, folderList);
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
        liveLabel.getStyleClass().add("live");
        themeToggle.getStyleClass().add("theme-toggle");
        themeToggle.setFocusTraversable(false);
        themeToggle.setTooltip(new Tooltip("Light / dark  (Ctrl+Shift+L)"));
        themeToggle.setOnAction(e -> toggleTheme());
        outboxLabel.getStyleClass().add("outbox");
        outboxLabel.setVisible(false);
        outboxLabel.setManaged(false);
        outboxLabel.setOnMouseClicked(e -> retryOutbox());
        outboxLabel.setTooltip(new Tooltip("Click to try sending again"));
        HBox header = new HBox(12, crumb, spacer, outboxLabel, liveLabel, status, themeToggle);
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

        SplitPane split = new SplitPane(messageList, reader.node());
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
        reader.setDraftMode(false);
        service.draftsFolder().thenAccept(drafts -> Platform.runLater(() -> {
            if (currentFolder != null && currentFolder.id() == folder.id()) {
                reader.setDraftMode(folder.fullName().equals(drafts));
            }
        }));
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
        reader.clear();
    }

    private void openMessage(CachedMessage m) {
        FolderState folder = currentFolder;
        if (folder == null) {
            return;
        }
        currentMessage = m;
        currentMessageFolderId = folder.id();
        reader.show(folder, m);
    }

    private void sync() {
        if (syncing) {
            return;
        }
        syncing = true;
        status.setText("Syncing…");
        Accounts.Session syncingFor = current;
        service.sync().whenComplete((report, err) -> Platform.runLater(() -> {
            syncing = false;
            Live l = live.get(syncingFor);
            if (l != null) {
                l.initialSyncDone = true;
            }
            if (syncingFor != current) {
                return; // switched mailbox meanwhile
            }
            if (err != null) {
                status.setText("Offline · " + reason(err));
                return;
            }
            status.setText(summary(report));
            reloadFolders();
            retryOutbox(); // we're online, so try what's waiting
        }));
    }

    // ---- writing -----------------------------------------------------------------------

    private void compose(Draft draft) {
        compose(draft, null);
    }

    private void compose(Draft draft, Long draftId) {
        if (scene == null) {
            return;
        }
        new ComposeWindow(service, draft, draftId, scene.getWindow(), theme == Theme.DARK, text -> {
            if (text != null) {
                showToast(text);
            }
            refreshOutbox();
            refreshDrafts();
            reloadFolders();
        }).show();
    }

    /** Continues a saved draft. */
    private void openDraft(long id) {
        service.loadDraft(id).thenAccept(d -> Platform.runLater(() -> {
            if (d != null) {
                compose(d, id);
            }
        }));
    }

    private void showDrafts() {
        if (scene != null) {
            new DraftsWindow(service, scene.getWindow(), theme == Theme.DARK, this::openDraft, this::refreshDrafts).show();
        }
    }

    /** A draft in the server's Drafts folder (maybe started on another device): edit it here. */
    private void editServerDraft() {
        ParsedMessage m = reader.loaded();
        if (m != null) {
            service.openServerDraft(m).thenAccept(id -> Platform.runLater(() -> openDraft(id)));
        }
    }

    private void refreshDrafts() {
        service.draftCount().whenComplete((n, err) -> Platform.runLater(() ->
                draftsButton.setText(err != null || n == 0 ? "Drafts" : "Drafts  ·  " + n)));
    }

    private void reply(boolean all) {
        ParsedMessage m = reader.loaded();
        if (m != null) {
            compose(Replies.reply(m, service.accountEmail(), all));
        }
    }

    private void forward() {
        ParsedMessage m = reader.loaded();
        if (m != null) {
            compose(Replies.forward(m));
        }
    }

    private void retryOutbox() {
        service.retryOutbox().whenComplete((left, err) -> Platform.runLater(() -> showOutbox(err == null ? left : -1)));
    }

    private void refreshOutbox() {
        service.outboxCount().whenComplete((n, err) -> Platform.runLater(() -> showOutbox(err == null ? n : -1)));
    }

    private void showOutbox(int waiting) {
        boolean visible = waiting > 0;
        outboxLabel.setText(waiting == 1 ? "1 in Outbox" : waiting + " in Outbox");
        outboxLabel.setVisible(visible);
        outboxLabel.setManaged(visible);
    }

    // ---- live mail -------------------------------------------------------------------

    /** IDLE says a mailbox's inbox changed (any mailbox, from a background thread). */
    void onLiveChange(Accounts.Session s) {
        Platform.runLater(() -> syncInbox(s));
    }

    /** A mailbox's IDLE connection changed state (from a background thread). */
    void onLiveState(Accounts.Session s, IdleWatcher.State state, String detail) {
        Platform.runLater(() -> {
            Live l = live.get(s);
            if (l == null) {
                return; // removed meanwhile
            }
            l.state = state;
            l.detail = detail;
            if (state == IdleWatcher.State.LIVE) {
                s.service().retryOutbox(); // (re)connected: send what's waiting
                if (s == current) {
                    refreshOutbox();
                }
            }
            if (s == current) {
                showLive(s);
            }
        });
    }

    private void showLive(Accounts.Session s) {
        Live l = live.get(s);
        liveLabel.getStyleClass().removeAll("live-on", "live-off");
        if (l == null) {
            liveLabel.setText("");
            return;
        }
        switch (l.state) {
            case LIVE -> {
                liveLabel.setText("\u25CF Live");
                liveLabel.getStyleClass().add("live-on");
            }
            case POLLING -> liveLabel.setText("Checking every 2 min");
            case CONNECTING -> liveLabel.setText("Connecting\u2026");
            case RECONNECTING -> {
                liveLabel.setText("Reconnecting \u00b7 " + l.detail);
                liveLabel.getStyleClass().add("live-off");
            }
            case STOPPED -> liveLabel.setText("");
        }
    }

    /** Syncs one mailbox's inbox. Changes during a sync trigger one more sync afterwards. */
    private void syncInbox(Accounts.Session s) {
        Live l = live.get(s);
        if (l == null) {
            return;
        }
        if (l.inboxSyncRunning) {
            l.inboxSyncAgain = true;
            return;
        }
        l.inboxSyncRunning = true;
        s.service().syncFolder("INBOX").whenComplete((result, err) -> Platform.runLater(() -> {
            l.inboxSyncRunning = false;
            if (err == null && result.error() == null && result.newMessages() > 0) {
                if (s == current) {
                    reloadFolders();
                }
                if (l.initialSyncDone) {
                    announce(s, result.newMessages());
                }
            }
            if (l.inboxSyncAgain) {
                l.inboxSyncAgain = false;
                syncInbox(s);
            }
        }));
    }

    private void announce(Accounts.Session s, int count) {
        String text = (count == 1 ? "1 new message" : count + " new messages")
                + (accounts.sessions().size() > 1 ? " for " + s.mailbox().email() : "");
        showToast(text);
        boolean focused = overlay.getScene() != null && overlay.getScene().getWindow() != null
                && overlay.getScene().getWindow().isFocused();
        if (!focused) {
            notifier.notify("KDE Mail", text);
        }
    }

    private void showToast(String text) {
        toast.setText(text);
        toast.setOpacity(1);
        toast.setVisible(true);
        toastTimer.playFromStart();
    }

    void close() {
        notifier.close();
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
}
