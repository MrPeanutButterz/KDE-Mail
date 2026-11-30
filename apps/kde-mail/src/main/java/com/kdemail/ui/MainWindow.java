package com.kdemail.ui;

import com.kdemail.app.DateGroups;
import com.kdemail.app.FolderOrder;
import com.kdemail.app.Accounts;
import com.kdemail.app.MailAi;
import com.kdemail.app.MailService;
import com.kdemail.ai.ClaudeClient;
import com.kdemail.app.Replies;
import com.kdemail.app.Settings;
import com.kdemail.mail.Draft;
import com.kdemail.mail.IdleWatcher;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.ThreadMessage;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import com.kdemail.sync.SyncReport;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.concurrent.CompletionException;
import javafx.util.Duration;

/**
 * The main window, laid out like Linear: a quiet grey sidebar with folders, and a white
 * card. The message list fills that card; opening a message replaces the list.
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
    /** Folder of the message on screen. A conversation can open mail from another folder. */
    private FolderState readingFolder;
    private CachedMessage currentMessage;
    private long currentMessageFolderId = -1;
    private boolean syncing;

    // organising and search (milestone 8)
    private final TextField search = new TextField();
    private final PauseTransition searchDelay = new PauseTransition(Duration.millis(200));
    private String searchText = "";
    /** The messages behind the list right now (folder contents or search results). */
    private List<CachedMessage> shown = List.of();
    /** "folderId:uid" of messages archived/deleted/moved but still inside their undo window. */
    private final java.util.Set<String> hidden = new java.util.HashSet<>();
    private final List<Pending> pending = new java.util.ArrayList<>();
    private String trashName;
    private final Button toastUndo = new Button("Undo");
    private final HBox toastBox = new HBox(12);

    /** An archive/delete/move waiting five seconds for a possible Undo before it reaches the server. */
    private record Pending(PauseTransition timer, Runnable commit) {
    }

    // live mail (milestone 4)
    private final StackPane layers = new StackPane();
    /** Confirmations and pickers are cards on top of the window, never separate windows. */
    private final Overlay sheet = new Overlay();
    /** The card body: the list, an open message, or a message being written. */
    private final StackPane mainPane = new StackPane();
    /** The list area: messages, or drafts. */
    private final StackPane listPane = new StackPane();
    /** True while an open message is what the card shows (or what compose will return to). */
    private boolean reading;
    private final DraftsList draftsList;
    private final SettingsPage settingsPage;
    private VBox mailCard;
    private ComposeView composeView;
    private Long composeDraftId;
    private boolean draftsMode;
    private final Label liveLabel = new Label();
    private final Label toast = new Label();
    private final PauseTransition toastTimer = new PauseTransition(Duration.seconds(4));
    private final DesktopNotifier notifier = new DesktopNotifier();

    /** Keychain entry for the Claude API key (next to the mailbox passwords). */
    private static final String AI_KEY = "claude-api-key";
    private final MailAi ai;

    MainWindow(Accounts accounts, Accounts.Session first, HostServices host, Settings settings) {
        this.accounts = accounts;
        this.current = first;
        this.service = first.service();
        this.settings = settings;
        for (Accounts.Session s : accounts.sessions()) {
            live.put(s, new Live());
        }
        this.reader = new ReaderPane(service, host, sheet);
        this.ai = new MailAi(new ClaudeClient(() -> {
            char[] key = accounts.passwords().get(AI_KEY);
            return key == null ? null : new String(key);
        }));
        this.draftsList = new DraftsList(sheet, this::openDraft, this::refreshDrafts);
        this.settingsPage = new SettingsPage(accounts, sheet, new SettingsPage.Callbacks() {
            @Override
            public void added(Accounts.Session s) {
                mailboxAdded(s);
            }

            @Override
            public void replaced(Accounts.Session old, Accounts.Session now) {
                mailboxReplaced(old, now);
            }

            @Override
            public void removed(Accounts.Session s) {
                mailboxRemoved(s);
            }

            @Override
            public void toggleTheme() {
                MainWindow.this.toggleTheme();
            }

            @Override
            public boolean dark() {
                return theme == Theme.DARK;
            }

            @Override
            public void back() {
                showMail();
            }

            @Override
            public boolean aiEnabled() {
                return MainWindow.this.aiEnabled();
            }

            @Override
            public void setAiEnabled(boolean enabled) {
                settings.set("ai.enabled", String.valueOf(enabled));
                reader.setAiEnabled(enabled);
            }

            @Override
            public boolean hasAiKey() {
                return accounts.passwords().get(AI_KEY) != null;
            }

            @Override
            public void saveAiKey(String key) {
                accounts.passwords().put(AI_KEY, key.toCharArray());
            }

            @Override
            public void removeAiKey() {
                accounts.passwords().delete(AI_KEY);
            }

            @Override
            public java.util.concurrent.CompletableFuture<Void> checkAi() {
                return ai.check();
            }
        });
        reader.setAi(new AiPanel(ai, () -> current == null ? "" : current.mailbox().displayName(),
                this::replyWith, () -> showSettings(false)));
        reader.setAiEnabled(aiEnabled());
        reader.setBack(this::showMessageList);
        reader.setThreadOpener(this::openThreadMessage);
        reader.setActions(() -> reply(false), () -> reply(true), this::forward, this::editServerDraft);
        reader.setOrganizeActions(this::archive, this::trash, this::toggleRead, this::toggleStar, this::moveTo);
        build();
    }

    Parent root() {
        return layers;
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
        if (!closeCompose()) {
            showToast("Still sending the message you wrote\u2026");
            return;
        }
        if (draftsMode) {
            draftsMode = false;
            listPane.getChildren().setAll(messageList);
        }
        showMessageList();
        current = s;
        service = s.service();
        settings.set("mailbox", s.mailbox().email()); // open this one next time
        live.computeIfAbsent(s, k -> new Live());
        currentFolder = null;
        currentMessage = null;
        currentMessageFolderId = -1;
        lastOpenedFolderId = -1;
        searchText = "";
        search.clear();
        trashName = null;
        shown = List.of();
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
        accountMenu.setText(current == null ? "KDE Mail" : current.mailbox().label());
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
        add.setOnAction(e -> showSettings(true));
        MenuItem settingsItem = new MenuItem("Settings\u2026");
        settingsItem.setOnAction(e -> showSettings(false));
        accountMenu.getItems().addAll(new SeparatorMenuItem(), add, settingsItem);
    }

    // ---- pages: mail and settings ------------------------------------------------------

    /** Settings fill the main card; the sidebar stays. */
    void showSettings(boolean addMailbox) {
        closeCompose();
        settingsPage.show(addMailbox, false);
        root.setCenter(settingsPage.node());
        BorderPane.setMargin(settingsPage.node(), new Insets(8, 8, 8, 0));
    }

    private void showMail() {
        root.setCenter(mailCard);
        if (!reading && composeView == null && !draftsMode) {
            messageList.requestFocus();
        }
    }

    /** The list fills the card. */
    private void showMessageList() {
        showListPane();
        if (draftsMode) {
            draftsList.focus();
        } else {
            messageList.requestFocus();
        }
    }

    /** Shows the list without taking focus, so a search field can keep the cursor. */
    private void showListPane() {
        reading = false;
        if (mainPane.getChildren().size() != 1 || mainPane.getChildren().get(0) != listPane) {
            mainPane.getChildren().setAll(listPane);
        }
    }

    /** The open message replaces the list. */
    private void showReader() {
        reading = true;
        mainPane.getChildren().setAll(reader.node());
    }

    private void mailboxReplaced(Accounts.Session old, Accounts.Session now) {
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

    private void mailboxRemoved(Accounts.Session s) {
        live.remove(s);
        if (current != s) {
            rebuildAccountMenu();
            return;
        }
        List<Accounts.Session> left = accounts.sessions();
        if (!left.isEmpty()) {
            current = null;
            switchTo(left.get(0));
            showSettings(false); // stay on the settings page
            return;
        }
        // The last one is gone: Settings asks for a new mailbox, with no way back until there is one.
        current = null;
        rebuildAccountMenu();
        settingsPage.show(true, true);
        root.setCenter(settingsPage.node());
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
     * J/K move through the list, Enter opens the selected message, Esc returns to the list,
     * C compose, R reply, A reply all, F forward, F5 syncs, Ctrl/Cmd+1..9 switches mailbox,
     * Ctrl/Cmd+Shift+L switches theme, Ctrl/Cmd+K opens the command menu. Single letters are
     * ignored while typing.
     */
    void installShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE && !sheet.isOpen() && composeView == null && reading) {
                boolean typing = e.getTarget() instanceof TextInputControl t && t.isEditable()
                        && t.getText() != null && !t.getText().isEmpty();
                if (!typing) {
                    showMessageList();
                    e.consume();
                    return;
                }
            }
            if (e.isShortcutDown() && e.isShiftDown() && e.getCode() == KeyCode.L) {
                toggleTheme();
                e.consume();
                return;
            }
            if (e.isShortcutDown() && !e.isShiftDown() && !e.isAltDown() && e.getCode() == KeyCode.K) {
                if (sheet.isShowing("command-menu")) {
                    sheet.close(); // Ctrl+K again closes it
                } else if (!sheet.isOpen()) {
                    openCommandMenu();
                }
                e.consume();
                return;
            }
            if (sheet.isOpen()) {
                return; // a card is open: it handles its own keys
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
            if (e.isShortcutDown() || e.isAltDown() || root.getCenter() != mailCard) {
                return; // single-letter keys only act on the mail view
            }
            boolean browsing = !reading && composeView == null && !draftsMode;
            if (e.getCode() == KeyCode.J) {
                if (browsing) {
                    moveSelection(1);
                }
                e.consume();
            } else if (e.getCode() == KeyCode.K) {
                if (browsing) {
                    moveSelection(-1);
                }
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER && browsing) {
                openSelected();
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
            } else if (e.getCode() == KeyCode.E) {
                archive();
                e.consume();
            } else if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) {
                trash();
                e.consume();
            } else if (e.getCode() == KeyCode.U) {
                toggleRead();
                e.consume();
            } else if (e.getCode() == KeyCode.S) {
                toggleStar();
                e.consume();
            } else if (e.getCode() == KeyCode.V) {
                moveTo();
                e.consume();
            }
        });
        // Characters that need Shift on many keyboards ("#") are matched on the typed character.
        scene.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            if (sheet.isOpen() || root.getCenter() != mailCard
                    || e.getTarget() instanceof TextInputControl t && t.isEditable()) {
                return;
            }
            if ("#".equals(e.getCharacter())) {
                trash();
                e.consume();
            } else if ("/".equals(e.getCharacter())) {
                search.requestFocus();
                search.selectAll();
                e.consume();
            }
        });
    }

    // ---- command menu ------------------------------------------------------------------

    private static final String MOD =
            System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac") ? "⌘" : "Ctrl+";

    /** Everything that can be done from where the user is now, in the command menu. */
    private void openCommandMenu() {
        List<CommandMenu.Command> commands = new java.util.ArrayList<>();
        boolean onMail = root.getCenter() == mailCard;
        boolean messageOpen = onMail && reading && composeView == null && currentMessage != null;

        if (messageOpen) {
            CachedMessage m = currentMessage;
            commands.add(new CommandMenu.Command("Message", "Reply", "R", "answer respond", () -> reply(false)));
            commands.add(new CommandMenu.Command("Message", "Reply all", "A", "answer everyone", () -> reply(true)));
            commands.add(new CommandMenu.Command("Message", "Forward", "F", "send on", this::forward));
            commands.add(new CommandMenu.Command("Message", "Archive", "E", this::archive));
            commands.add(new CommandMenu.Command("Message", "Delete", "#", "trash remove bin", this::trash));
            commands.add(new CommandMenu.Command("Message", m.seen() ? "Mark as unread" : "Mark as read", "U",
                    "seen", this::toggleRead));
            commands.add(new CommandMenu.Command("Message", m.flagged() ? "Unstar" : "Star", "S",
                    "flag favourite", this::toggleStar));
            commands.add(new CommandMenu.Command("Message", "Move to folder…", "V", "file", this::moveTo));
            commands.add(new CommandMenu.Command("Message", "Back to the list", "Esc", "close", this::showMessageList));
            if (aiEnabled()) {
                commands.add(new CommandMenu.Command("AI", "Summarize this message", null,
                        "claude ai tldr summary samenvatten", reader::summarize));
                commands.add(new CommandMenu.Command("AI", "Suggest replies", null,
                        "claude ai answer antwoord voorstellen", reader::suggestReplies));
            }
        }

        commands.add(new CommandMenu.Command("Mail", "New message", "C", "compose write email",
                () -> compose(Draft.empty())));
        commands.add(new CommandMenu.Command("Mail", "Search mail", "/", "find", () -> {
            if (root.getCenter() != mailCard) {
                showMail();
            }
            search.requestFocus();
            search.selectAll();
        }));
        commands.add(new CommandMenu.Command("Mail", "Sync now", "F5", "refresh check fetch", this::sync));

        for (FolderState f : folderList.getItems()) {
            String name = FolderOrder.displayName(f.fullName());
            commands.add(new CommandMenu.Command("Go to", name, null, "folder open " + f.fullName(),
                    () -> goToFolder(f)));
        }
        commands.add(new CommandMenu.Command("Go to", "Drafts", null, "folder concepts", this::showDrafts));

        List<Accounts.Session> sessions = accounts.sessions();
        for (int i = 0; i < sessions.size(); i++) {
            Accounts.Session s = sessions.get(i);
            if (s == current) {
                continue;
            }
            commands.add(new CommandMenu.Command("Mailbox", "Switch to " + s.mailbox().email(),
                    i < 9 ? MOD + (i + 1) : null, "account inbox", () -> switchTo(s)));
        }
        commands.add(new CommandMenu.Command("Mailbox", "Add mailbox…", null, "account new transip",
                () -> showSettings(true)));

        commands.add(new CommandMenu.Command("App", "Settings", null, "preferences options", () -> showSettings(false)));
        commands.add(new CommandMenu.Command("App", theme == Theme.DARK ? "Switch to light theme" : "Switch to dark theme",
                MOD + "Shift+L", "theme mode appearance", this::toggleTheme));

        CommandMenu.show(sheet, commands);
    }

    /** Same as clicking the folder in the sidebar. */
    private void goToFolder(FolderState f) {
        if (currentFolder != null && currentFolder.id() == f.id()) {
            openFolder(f); // already selected: the listener won't fire, so open it ourselves
            showMessageList();
        } else {
            folderList.getSelectionModel().select(f);
        }
    }

    // ---- layout ------------------------------------------------------------------------

    private void build() {
        root.getStyleClass().add("app-root");
        root.setLeft(buildSidebar());

        VBox card = new VBox(buildHeader(), buildContent());
        mailCard = card;
        card.getStyleClass().add("main-card");
        VBox.setVgrow(card.getChildren().get(1), Priority.ALWAYS);
        BorderPane.setMargin(card, new Insets(8, 8, 8, 0));
        root.setCenter(card);

        toast.getStyleClass().add("toast-text");
        toastUndo.getStyleClass().add("toast-undo");
        toastUndo.setFocusTraversable(false);
        toastBox.getChildren().addAll(toast, toastUndo);
        toastBox.setAlignment(Pos.CENTER_LEFT);
        toastBox.getStyleClass().add("toast");
        toastBox.setVisible(false);
        toastBox.setPickOnBounds(false);
        toastBox.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(toastBox, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(toastBox, new Insets(0, 24, 24, 0));
        toastTimer.setOnFinished(e -> {
            FadeTransition out = new FadeTransition(Duration.millis(250), toastBox);
            out.setToValue(0);
            out.setOnFinished(x -> toastBox.setVisible(false));
            out.play();
        });
        layers.getChildren().addAll(root, toastBox, sheet.node());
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
        search.setPromptText("Search   /");
        search.getStyleClass().add("search-field");
        search.setPrefWidth(240);
        searchDelay.setOnFinished(e -> runLocalSearch());
        search.textProperty().addListener((obs, old, text) -> searchDelay.playFromStart());
        search.setOnAction(e -> runServerSearch());
        search.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                search.clear();
                messageList.requestFocus();
                e.consume();
            }
        });
        HBox header = new HBox(12, crumb, search, spacer, outboxLabel, liveLabel, status, themeToggle);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("header-bar");
        return header;
    }

    private Region buildContent() {
        messageList.getStyleClass().add("message-list");
        messageList.setCellFactory(lv -> new MessageCell());
        messageList.setPlaceholder(new Label("No messages"));
        messageList.getSelectionModel().selectedItemProperty().addListener((obs, old, row) -> {
            if (!(row instanceof DateGroups.Item item) || currentFolder == null) {
                return;
            }
            CachedMessage m = item.message();
            boolean same = reading && currentMessage != null && currentMessage.uid() == m.uid()
                    && currentMessageFolderId == currentFolder.id();
            currentMessage = m;
            currentMessageFolderId = currentFolder.id();
            if (same) {
                reader.updateState(m.seen(), m.flagged()); // flags refreshed, the reader stays put
            }
        });
        messageList.setOnMouseClicked(this::openClicked);
        messageList.setContextMenu(new ContextMenu(
                menuItem("Archive        E", this::archive),
                menuItem("Delete         #", this::trash),
                menuItem("Read / unread  U", this::toggleRead),
                menuItem("Star           S", this::toggleStar),
                menuItem("Move to\u2026       V", this::moveTo),
                new SeparatorMenuItem(),
                menuItem("Reply          R", () -> reply(false)),
                menuItem("Reply all      A", () -> reply(true)),
                menuItem("Forward        F", this::forward)));

        listPane.getChildren().setAll(messageList);
        mainPane.getChildren().setAll(listPane);
        return mainPane;
    }

    /** A click on a row opens that message. The highlight itself does not. */
    private void openClicked(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || e.getClickCount() != 1) {
            return;
        }
        DateGroups.Item item = clickedMessage(e);
        if (item != null) {
            openMessage(item.message());
        }
    }

    private static DateGroups.Item clickedMessage(MouseEvent e) {
        Node n = e.getPickResult().getIntersectedNode();
        while (n != null) {
            if (n instanceof ListCell<?> cell && cell.getItem() instanceof DateGroups.Item item) {
                return item;
            }
            n = n.getParent();
        }
        return null;
    }

    /** Enter on the list. */
    private void openSelected() {
        if (messageList.getSelectionModel().getSelectedItem() instanceof DateGroups.Item item) {
            openMessage(item.message());
        }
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
        if (draftsMode) {
            folderList.getItems().setAll(folders); // keep showing the drafts
            return;
        }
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
        boolean sameFolder = currentFolder != null && currentFolder.id() == folder.id()
                || lastOpenedFolderId == folder.id();
        lastOpenedFolderId = folder.id();
        if (!sameFolder && !searchText.isEmpty()) {
            searchText = "";
            search.clear(); // a new folder starts unfiltered
        }
        currentFolder = folder;
        boolean leaveReader = !sameFolder || draftsMode;
        if (draftsMode) {
            draftsMode = false;
            listPane.getChildren().setAll(messageList);
        }
        showMail();
        if (leaveReader && composeView == null) {
            showMessageList();
        }
        service.trashFolder().thenAccept(t -> Platform.runLater(() -> trashName = t));
        crumb.setText(service.accountEmail() + "  ›  " + FolderOrder.displayName(folder.fullName()));
        reader.setDraftMode(false);
        service.draftsFolder().thenAccept(drafts -> Platform.runLater(() -> {
            if (currentFolder != null && currentFolder.id() == folder.id()) {
                reader.setDraftMode(folder.fullName().equals(drafts));
            }
        }));
        long keepUid = currentMessage != null && currentMessageFolderId == folder.id() ? currentMessage.uid() : -1;
        if (!searchText.isEmpty()) {
            runLocalSearch(); // still searching: refresh the results instead of the whole folder
            return;
        }
        service.messages(folder.id()).whenComplete((msgs, err) -> Platform.runLater(() -> {
            if (currentFolder == null || currentFolder.id() != folder.id()) {
                return; // another folder was picked meanwhile
            }
            if (err != null) {
                status.setText("Couldn't read the cache: " + reason(err));
                return;
            }
            render(msgs, keepUid);
        }));
    }

    private long lastOpenedFolderId = -1;

    /** Shows messages (minus the ones waiting for Undo), keeping the selection when possible. */
    private void render(List<CachedMessage> msgs, long keepUid) {
        shown = msgs;
        long folderId = currentFolder == null ? -1 : currentFolder.id();
        List<CachedMessage> visible = msgs.stream()
                .filter(m -> !hidden.contains(folderId + ":" + m.uid()))
                .toList();
        List<DateGroups.Row> rows = DateGroups.group(visible);
        messageList.getItems().setAll(rows);
        selectUid(rows, keepUid);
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
        if (reading) {
            showMessageList();
        }
    }

    private void openMessage(CachedMessage m) {
        FolderState folder = currentFolder;
        if (folder == null) {
            return;
        }
        if (!closeCompose()) {
            return; // still sending; the reader comes back when it's done
        }
        currentMessage = m;
        currentMessageFolderId = folder.id();
        readingFolder = folder;
        showReader();
        reader.show(folder, m);
        if (!m.seen()) {
            setSeen(folder, m, true); // opened = read, like every mail app
        }
    }

    // ---- organising --------------------------------------------------------------------

    private static MenuItem menuItem(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setOnAction(e -> action.run());
        return item;
    }

    private void toggleRead() {
        FolderState folder = actionFolder();
        if (currentMessage != null && folder != null) {
            setSeen(folder, currentMessage, !currentMessage.seen());
        }
    }

    private void setSeen(FolderState folder, CachedMessage m, boolean seen) {
        remember(folder, new CachedMessage(m.uid(), m.subject(), m.from(), m.to(), m.sentAt(), seen,
                m.flagged(), m.hasAttachments()));
        service.setSeen(folder, m.uid(), seen).thenRun(() -> Platform.runLater(this::refreshFolderCounts));
    }

    private void toggleStar() {
        CachedMessage m = currentMessage;
        FolderState folder = actionFolder();
        if (m == null || folder == null) {
            return;
        }
        boolean flagged = !m.flagged();
        remember(folder, new CachedMessage(m.uid(), m.subject(), m.from(), m.to(), m.sentAt(), m.seen(),
                flagged, m.hasAttachments()));
        service.setFlagged(folder, m.uid(), flagged);
    }

    /** The folder of the message on screen, which may be Sent while the list shows Inbox. */
    private FolderState actionFolder() {
        return reading && readingFolder != null ? readingFolder : currentFolder;
    }

    /** Keeps the open message in step. The list only changes when that message is in it. */
    private void remember(FolderState folder, CachedMessage updated) {
        if (currentFolder != null && folder.id() == currentFolder.id()) {
            updateRow(updated.uid(), updated);
            return;
        }
        currentMessage = updated;
        currentMessageFolderId = folder.id();
        reader.updateState(updated.seen(), updated.flagged());
    }

    /** Another message of the open conversation, possibly from a different folder. */
    private void openThreadMessage(ThreadMessage t) {
        if (currentMessage != null && currentMessageFolderId == t.folderId() && currentMessage.uid() == t.uid()) {
            return;
        }
        if (!closeCompose()) {
            return;
        }
        service.message(t.folderId(), t.uid()).thenAccept(m -> Platform.runLater(() -> {
            if (m == null || !reading) {
                return;
            }
            if (currentFolder != null && currentFolder.id() == t.folderId()) {
                openMessage(m);
                return;
            }
            FolderState folder = new FolderState(t.folderId(), t.folderName(), t.uidValidity(), 0, 0);
            readingFolder = folder;
            currentMessage = m;
            currentMessageFolderId = folder.id();
            showReader();
            reader.show(folder, m);
            if (!m.seen()) {
                service.setSeen(folder, m.uid(), true).thenRun(() -> Platform.runLater(this::refreshFolderCounts));
            }
        }));
    }

    /** Updates one message and rebuilds the groups, so a read change moves it to the other section. */
    private void updateRow(long uid, CachedMessage updated) {
        shown = shown.stream().map(x -> x.uid() == uid ? updated : x).toList();
        render(shown, uid);
        if (currentMessage != null && currentMessage.uid() == uid) {
            currentMessage = updated;
            reader.updateState(updated.seen(), updated.flagged());
        }
    }

    /** Unread counts in the sidebar, without disturbing the selection. */
    private void refreshFolderCounts() {
        service.folders().thenAccept(folders -> Platform.runLater(() -> {
            List<FolderState> items = folderList.getItems();
            for (FolderState f : folders) {
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).id() == f.id() && !items.get(i).equals(f)) {
                        items.set(i, f);
                    }
                }
            }
        }));
    }

    private void archive() {
        MailService svc = service;
        organize("Archived", (f, uid) -> svc.archive(f, uid));
    }

    /** To Trash with Undo; in Trash itself it asks, then deletes for good. */
    private void trash() {
        MailService svc = service;
        FolderState f = actionFolder();
        CachedMessage m = currentMessage;
        if (f == null || m == null) {
            return;
        }
        if (f.fullName().equals(trashName)) {
            sheet.confirm("Delete forever?", "This message is already in Trash. Delete it for good? This can't be undone.",
                    "Delete forever", true, () -> {
                        hideAndSelectNext(f, m);
                        svc.trash(f, m.uid()).whenComplete((r, err) ->
                                Platform.runLater(() -> finished(f, m, err, "delete")));
                    });
            return;
        }
        organize("Moved to Trash", (folder, uid) -> svc.trash(folder, uid));
    }

    private void moveTo() {
        FolderState from = actionFolder();
        if (from == null || currentMessage == null || scene == null) {
            return;
        }
        MailService svc = service;
        List<FolderState> targets = folderList.getItems().stream().filter(f -> f.id() != from.id()).toList();
        MovePalette.show(sheet, targets, target ->
                organize("Moved to " + FolderOrder.displayName(target.fullName()),
                        (f, uid) -> svc.move(f, uid, target.fullName())));
    }

    /**
     * Hides the message at once and selects the next one; the server only hears about it
     * after five seconds, so Undo in the toast simply cancels it.
     */
    private void organize(String done, java.util.function.BiFunction<FolderState, Long,
            java.util.concurrent.CompletableFuture<?>> action) {
        FolderState f = actionFolder();
        CachedMessage m = currentMessage;
        if (f == null || m == null) {
            return;
        }
        hideAndSelectNext(f, m);

        PauseTransition timer = new PauseTransition(Duration.seconds(5));
        Pending[] self = new Pending[1];
        Runnable commit = () -> {
            pending.remove(self[0]);
            action.apply(f, m.uid()).whenComplete((r, err) -> Platform.runLater(() -> finished(f, m, err, "move")));
        };
        self[0] = new Pending(timer, commit);
        timer.setOnFinished(e -> commit.run());
        pending.add(self[0]);
        timer.play();

        showUndoToast(done, () -> {
            timer.stop();
            pending.remove(self[0]);
            hidden.remove(f.id() + ":" + m.uid());
            if (currentFolder != null && currentFolder.id() == f.id()) {
                render(shown, m.uid());
            }
        });
    }

    private void hideAndSelectNext(FolderState f, CachedMessage m) {
        int index = messageList.getSelectionModel().getSelectedIndex();
        hidden.add(f.id() + ":" + m.uid());
        currentMessage = null;
        reader.clear();
        if (reading) {
            showMessageList();
        }
        render(shown, -1);
        List<DateGroups.Row> rows = messageList.getItems();
        if (rows.isEmpty()) {
            return;
        }
        int i = Math.min(Math.max(index, 0), rows.size() - 1);
        while (i < rows.size() && rows.get(i) instanceof DateGroups.Header) {
            i++;
        }
        if (i >= rows.size()) {
            i = rows.size() - 1;
            while (i >= 0 && rows.get(i) instanceof DateGroups.Header) {
                i--;
            }
        }
        if (i >= 0) {
            messageList.getSelectionModel().select(i);
        }
    }

    /** After the server answered: drop the message for good, or bring it back with the reason. */
    private void finished(FolderState f, CachedMessage m, Throwable err, String what) {
        hidden.remove(f.id() + ":" + m.uid());
        if (err != null) {
            showToast("Couldn't " + what + " the message: " + reason(err));
            if (currentFolder != null && currentFolder.id() == f.id()) {
                render(shown, -1);
            }
            return;
        }
        if (currentFolder != null && currentFolder.id() == f.id()) {
            shown = shown.stream().filter(x -> x.uid() != m.uid()).toList();
        }
        refreshFolderCounts();
    }

    // ---- search ------------------------------------------------------------------------

    /** As you type: subject, sender and recipients of the cached messages in this folder. */
    private void runLocalSearch() {
        FolderState f = currentFolder;
        if (f == null) {
            return;
        }
        String text = search.getText().strip();
        if (text.isEmpty()) {
            if (!searchText.isEmpty()) {
                searchText = "";
                status.setText("");
                openFolder(f);
            }
            return;
        }
        searchText = text;
        service.searchLocal(f, text).whenComplete((msgs, err) -> Platform.runLater(() -> {
            if (!text.equals(searchText) || currentFolder == null || currentFolder.id() != f.id()) {
                return; // typed on, or switched folder
            }
            if (err != null) {
                status.setText("Search failed: " + reason(err));
                return;
            }
            showListPane();
            render(msgs, currentMessage == null ? -1 : currentMessage.uid());
            status.setText(msgs.size() + (msgs.size() == 1 ? " match" : " matches") + " \u00b7 Enter searches the server");
        }));
    }

    /** Enter: search on the server too, including message text and older mail that isn't cached. */
    private void runServerSearch() {
        FolderState f = currentFolder;
        String text = search.getText().strip();
        if (f == null || text.isEmpty()) {
            return;
        }
        searchText = text;
        status.setText("Searching on the server\u2026");
        service.searchServer(f, text).whenComplete((msgs, err) -> Platform.runLater(() -> {
            if (!text.equals(searchText) || currentFolder == null || currentFolder.id() != f.id()) {
                return;
            }
            if (err != null) {
                status.setText("Server search failed: " + reason(err));
                return;
            }
            showListPane();
            render(msgs, -1);
            status.setText(msgs.size() + " found on the server");
        }));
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

    /** Writing replaces the list or the open message; whatever was being written is kept as a draft. */
    private void compose(Draft draft, Long draftId) {
        if (current == null) {
            return;
        }
        if (draftId != null && composeView != null && draftId.equals(composeDraftId)) {
            composeView.focus(); // already open
            return;
        }
        if (!closeCompose()) {
            showToast("Still sending the message you wrote\u2026");
            return;
        }
        showMail();
        ComposeView[] self = new ComposeView[1];
        ComposeView view = new ComposeView(service, draft, draftId, sheet, () -> {
            if (composeView == self[0]) {
                composeView = null;
                composeDraftId = null;
                draftsList.clearSelection();
                if (reading && currentMessage != null) {
                    mainPane.getChildren().setAll(reader.node());
                } else {
                    showListPane();
                }
            }
        }, text -> {
            if (text != null) {
                showToast(text);
            }
            refreshOutbox();
            refreshDrafts();
            refreshFolderCounts();
        });
        self[0] = view;
        composeView = view;
        composeDraftId = draftId;
        mainPane.getChildren().setAll(view.node());
        view.focus();
    }

    /** Closes the message being written, keeping it as a draft. False while it's being sent. */
    private boolean closeCompose() {
        return composeView == null || composeView.closeKeepingDraft();
    }

    /** Continues a saved draft. */
    private void openDraft(long id) {
        service.loadDraft(id).thenAccept(d -> Platform.runLater(() -> {
            if (d != null) {
                compose(d, id);
            }
        }));
    }

    /** Drafts fill the card; picking one continues it in place of the list. */
    private void showDrafts() {
        showMail();
        draftsMode = true;
        reading = false;
        currentFolder = null;
        currentMessage = null;
        folderList.getSelectionModel().clearSelection();
        crumb.setText((current == null ? "" : current.mailbox().email()) + "  \u203a  Drafts");
        listPane.getChildren().setAll(draftsList.node());
        draftsList.show(service);
        if (composeView == null) {
            reader.clear();
            showMessageList();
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
        if (draftsMode) {
            draftsList.reload();
        }
        service.draftCount().whenComplete((n, err) -> Platform.runLater(() ->
                draftsButton.setText(err != null || n == 0 ? "Drafts" : "Drafts  ·  " + n)));
    }

    private void reply(boolean all) {
        ParsedMessage m = reader.loaded();
        if (m != null) {
            compose(Replies.reply(m, service.accountEmail(), all));
        }
    }

    /** Reply to the open message with text from an AI suggestion above the quote. */
    private void replyWith(String text) {
        ParsedMessage m = reader.loaded();
        if (m == null) {
            return;
        }
        Draft d = Replies.reply(m, service.accountEmail(), false);
        compose(new Draft(d.to(), d.cc(), d.subject(), text + d.body(), d.attachments(), d.inReplyTo(),
                d.references()));
    }

    private boolean aiEnabled() {
        return Boolean.parseBoolean(settings.get("ai.enabled", "false"));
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
        boolean focused = layers.getScene() != null && layers.getScene().getWindow() != null
                && layers.getScene().getWindow().isFocused();
        if (!focused) {
            notifier.notify("KDE Mail", text);
        }
    }

    private void showToast(String text) {
        toast.setText(text);
        toastUndo.setVisible(false);
        toastUndo.setManaged(false);
        toastBox.setOpacity(1);
        toastBox.setVisible(true);
        toastTimer.playFromStart();
    }

    private void showUndoToast(String text, Runnable undo) {
        showToast(text);
        toastUndo.setVisible(true);
        toastUndo.setManaged(true);
        toastUndo.setOnAction(e -> {
            undo.run();
            toastTimer.stop();
            toastBox.setVisible(false);
        });
    }

    void close() {
        // Anything still inside its undo window goes to the server now, before the app quits.
        for (Pending p : List.copyOf(pending)) {
            p.timer().stop();
            p.commit().run();
        }
        notifier.close();
        ai.close();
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
