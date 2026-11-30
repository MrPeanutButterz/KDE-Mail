package com.kdemail.ui;

import com.kdemail.app.Addresses;
import com.kdemail.app.HtmlSanitizer;
import com.kdemail.app.MailService;
import com.kdemail.mail.AuthResults;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.mail.ThreadMessage;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import javafx.animation.PauseTransition;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ScrollEvent;
import javafx.scene.shape.SVGPath;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * The reading pane: headers, sender verification, attachments, the remote-images banner
 * and the message itself in a locked-down WebView.
 *
 * <p>The WebView never runs JavaScript, only ever shows sanitised HTML loaded with
 * {@code loadContent}, and never navigates: a clicked link is cancelled, and after a
 * confirmation showing the real address it opens in the system browser.
 */
final class ReaderPane {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm");

    /** Files that run code when opened. Saving one asks first. */
    private static final Set<String> RISKY = Set.of(
            "exe", "msi", "bat", "cmd", "com", "scr", "pif", "cpl", "lnk", "reg", "hta",
            "vbs", "vbe", "js", "jse", "wsf", "wsh", "ps1", "jar", "sh", "command",
            "app", "dmg", "pkg", "iso", "docm", "xlsm", "pptm");

    private MailService service;
    private final Overlay overlay;
    private final HostServices host;

    private final Label empty = new Label("Select a message");
    private final Label subject = new Label();
    private final Label from = new Label();
    private final Label to = new Label();
    private final Label auth = new Label();
    private final FlowPane attachments = new FlowPane(8, 8);
    private final Label imagesNote = new Label();
    private final Button showImages = new Button("Show images");
    private final Button alwaysShow = new Button();
    private final HBox imagesBanner;
    private final WebView web = new WebView();
    private final WebEngine engine = web.getEngine();
    private final VBox content;
    private final StackPane root;

    private CachedMessage current;
    private final Button replyButton = new Button("Reply");
    private final Button replyAllButton = new Button("Reply all");
    private final Button forwardButton = new Button("Forward");
    private final Button editDraftButton = new Button("Edit draft");
    private final SVGPath archiveIcon = Icons.path(Icons.ARCHIVE);
    private final SVGPath trashIcon = Icons.path(Icons.TRASH);
    private final SVGPath readIcon = Icons.path(Icons.MAIL);
    private final SVGPath starIcon = Icons.path(Icons.STAR);
    private final SVGPath moveIcon = Icons.path(Icons.MOVE);
    private final Button archiveButton = iconButton(archiveIcon, "Archive", "Archive  (E)");
    private final Button trashButton = iconButton(trashIcon, "Delete", "Delete  (# or Delete)");
    private final Button readButton = iconButton(readIcon, "Mark unread", "Mark unread  (U)");
    private final Button starButton = iconButton(starIcon, "Star", "Star  (S)");
    private final Button moveButton = iconButton(moveIcon, "Move", "Move to folder  (V)");
    private final Button backButton = new Button("Back");
    private final Region actionsSpacer = new Region();
    private final Button summarizeButton = new Button("Summarize");
    private final Button suggestButton = new Button("Suggest replies");
    /** Where the AI's summary or suggestions appear, between the subject and the message. */
    private final VBox aiSlot = new VBox();
    private AiPanel ai;
    private boolean aiEnabled;
    private boolean draftMode;
    private final HBox actions = new HBox(6, backButton, replyButton, replyAllButton, forwardButton, editDraftButton,
            summarizeButton, suggestButton, actionsSpacer, archiveButton, trashButton, readButton, starButton, moveButton);
    private ParsedMessage parsed;
    private String currentPage = "";
    private boolean dark;
    private boolean remoteImagesShown;
    private final VBox detail;
    private final VBox threadBox = new VBox(8);
    private final ScrollPane threadScroll = new ScrollPane(threadBox);
    private final Label openLetters = new Label();
    private final StackPane openAvatar = new StackPane(openLetters);
    private final Label openName = new Label();
    private final Label openEmail = new Label();
    private final Label openTo = new Label();
    private final Label openDate = new Label();
    private final HBox openHead;
    private final Map<String, Label> snippets = new HashMap<>();
    /** Collapsed block per message of the conversation, by {@code folderId:uid}. */
    private final Map<String, VBox> cards = new HashMap<>();
    /** The conversation on screen, newest first. Empty when a single message is shown. */
    private List<ThreadMessage> thread = List.of();
    private Consumer<ThreadMessage> threadOpener = message -> { };
    private long openFolderId = -1;
    private int threadGeneration;
    /** Keeps the expanded block's top in view until the reader scrolls by hand. */
    private boolean stickToOpen;
    private final PauseTransition fitSoon = new PauseTransition(Duration.millis(30));
    private final PauseTransition fitLater = new PauseTransition(Duration.millis(300));
    private final PauseTransition fitImages = new PauseTransition(Duration.millis(1000));

    private static final String[] AVATAR_COLORS = {
            "#5e6ad2", "#2f6f9f", "#0f7b6c", "#a15c9a", "#b85c38", "#3d6b4f"
    };
    private static final DateTimeFormatter CARD_DATE = DateTimeFormatter.ofPattern("EEE d MMM HH:mm");
    private static final DateTimeFormatter CARD_DATE_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm");

    ReaderPane(MailService service, HostServices host, Overlay overlay) {
        this.overlay = overlay;
        this.service = service;
        this.host = host;

        engine.setJavaScriptEnabled(false);
        web.setContextMenuEnabled(false);
        engine.locationProperty().addListener((obs, old, location) -> onNavigate(location));

        subject.getStyleClass().add("reader-subject");
        subject.setWrapText(true);
        from.getStyleClass().add("reader-meta");
        to.getStyleClass().add("reader-meta");
        auth.getStyleClass().add("reader-auth");
        auth.setWrapText(true);
        attachments.getStyleClass().add("attachments");

        imagesNote.getStyleClass().add("banner-text");
        showImages.getStyleClass().add("banner-button");
        alwaysShow.getStyleClass().add("banner-button");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        imagesBanner = new HBox(8, imagesNote, spacer, showImages, alwaysShow);
        imagesBanner.setAlignment(Pos.CENTER_LEFT);
        imagesBanner.getStyleClass().add("images-banner");
        showImages.setOnAction(e -> render(true));
        alwaysShow.setOnAction(e -> {
            String sender = current == null ? null : Addresses.email(current.from());
            if (sender != null) {
                service.trustSender(sender);
            }
            render(true);
        });

        web.getStyleClass().add("reader-web");
        VBox.setVgrow(web, Priority.ALWAYS);
        // Over an open conversation message the wheel scrolls the list, never the page inside it.
        web.addEventFilter(ScrollEvent.SCROLL, this::scrollListInstead);
        threadScroll.addEventFilter(ScrollEvent.SCROLL, e -> stickToOpen = false);
        for (PauseTransition pause : new PauseTransition[]{fitSoon, fitLater, fitImages}) {
            pause.setOnFinished(e -> fitOpenMessage());
        }
        engine.getLoadWorker().stateProperty().addListener((obs, old, state) -> {
            if (state == Worker.State.SUCCEEDED) {
                scheduleFit();
            }
        });
        web.widthProperty().addListener((obs, old, width) -> scheduleFit());
        openLetters.getStyleClass().add("avatar-text");
        openAvatar.getStyleClass().add("avatar");
        openName.getStyleClass().add("thread-name");
        openEmail.getStyleClass().add("thread-mail");
        openTo.getStyleClass().add("reader-meta");
        openDate.getStyleClass().add("thread-date");
        openDate.setMinWidth(Region.USE_PREF_SIZE);
        HBox whoLine = new HBox(8, openName, openEmail);
        whoLine.setAlignment(Pos.CENTER_LEFT);
        VBox who = new VBox(2, whoLine, openTo);
        HBox.setHgrow(who, Priority.ALWAYS);
        openHead = new HBox(12, openAvatar, who, openDate);
        openHead.setAlignment(Pos.CENTER_LEFT);
        show(openHead, false);
        detail = new VBox(4, openHead, from, to, auth, attachments, imagesBanner, web);
        VBox.setVgrow(detail, Priority.ALWAYS);
        threadBox.getStyleClass().add("thread");
        threadScroll.setContent(threadBox);
        threadScroll.setFitToWidth(true);
        threadScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        threadScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        threadScroll.setFocusTraversable(false);
        threadScroll.getStyleClass().add("thread-scroll");
        threadScroll.setVisible(false);
        threadScroll.setManaged(false);
        VBox.setVgrow(threadScroll, Priority.ALWAYS);
        editDraftButton.getStyleClass().add("accent");
        setDraftMode(false);
        HBox.setHgrow(actionsSpacer, Priority.ALWAYS);
        for (Button b : new Button[]{backButton, replyButton, replyAllButton, forwardButton, editDraftButton,
                summarizeButton, suggestButton, archiveButton, trashButton, readButton, starButton, moveButton}) {
            b.getStyleClass().add("reader-action");
            b.setFocusTraversable(false);
        }
        backButton.setAccessibleText("Back to the list");
        tip(backButton, "Back to the list  (Esc)");
        actions.setAlignment(Pos.CENTER_LEFT);
        actions.getStyleClass().add("reader-actions");
        // Icon buttons take the text buttons' border box; the glyph matches the label height.
        replyButton.heightProperty().addListener((obs, old, height) -> Platform.runLater(this::matchIconButtons));
        replyButton.fontProperty().addListener((obs, old, font) -> Platform.runLater(this::matchIconButtons));
        summarizeButton.getStyleClass().add("ai-action");
        suggestButton.getStyleClass().add("ai-action");
        tip(summarizeButton, "Summarize this message with Claude");
        tip(suggestButton, "Suggest three short replies with Claude");
        summarizeButton.setOnAction(e -> summarize());
        suggestButton.setOnAction(e -> suggestReplies());
        showAiButtons();
        content = new VBox(actions, subject, aiSlot, detail);
        content.getStyleClass().add("reader");
        empty.getStyleClass().add("reader-empty");
        root = new StackPane(empty, content);
        root.getStyleClass().add("reader-pane");
        clear();
    }

    Node node() {
        return root;
    }

    /** Opens another message of the same conversation. */
    void setThreadOpener(Consumer<ThreadMessage> opener) {
        threadOpener = opener;
    }

    /** Returns to the message list. */
    void setBack(Runnable back) {
        backButton.setOnAction(e -> back.run());
    }

    /** What the Reply, Reply all, Forward and Edit draft buttons do. */
    void setActions(Runnable reply, Runnable replyAll, Runnable forward, Runnable editDraft) {
        replyButton.setOnAction(e -> reply.run());
        replyAllButton.setOnAction(e -> replyAll.run());
        forwardButton.setOnAction(e -> forward.run());
        editDraftButton.setOnAction(e -> editDraft.run());
    }

    /** In the Drafts folder the only action is to continue the draft. */
    /** What Archive, Delete, Mark read/unread, Star and Move do. */
    void setOrganizeActions(Runnable archive, Runnable trash, Runnable toggleRead, Runnable toggleStar,
                            Runnable move) {
        archiveButton.setOnAction(e -> archive.run());
        trashButton.setOnAction(e -> trash.run());
        readButton.setOnAction(e -> toggleRead.run());
        starButton.setOnAction(e -> toggleStar.run());
        moveButton.setOnAction(e -> move.run());
    }

    /** Keeps the icons in step with the open message (also after U or S). */
    void updateState(boolean seen, boolean flagged) {
        Icons.show(readIcon, seen ? Icons.MAIL : Icons.MAIL_OPEN);
        readButton.setAccessibleText(seen ? "Mark unread" : "Mark read");
        tip(readButton, seen ? "Mark unread  (U)" : "Mark read  (U)");
        starButton.setAccessibleText(flagged ? "Unstar" : "Star");
        tip(starButton, flagged ? "Unstar  (S)" : "Star  (S)");
        if (flagged) {
            if (!starIcon.getStyleClass().contains("on")) {
                starIcon.getStyleClass().add("on");
            }
        } else {
            starIcon.getStyleClass().remove("on");
        }
    }

    // ---- AI -----------------------------------------------------------------------------

    /** The panel that shows summaries and suggestions; the reader only says when and for what. */
    void setAi(AiPanel panel) {
        ai = panel;
        aiSlot.getChildren().setAll(panel.node());
    }

    /** Shows or hides Summarize and Suggest replies (Settings → AI). */
    void setAiEnabled(boolean enabled) {
        aiEnabled = enabled;
        showAiButtons();
        if (!enabled) {
            resetAi();
        }
    }

    /** Summarizes the open message, once it has loaded. */
    void summarize() {
        if (ai != null && parsed != null) {
            ai.summarize(parsed);
        }
    }

    /** Suggests replies to the open message, once it has loaded. */
    void suggestReplies() {
        if (ai != null && parsed != null) {
            ai.suggestReplies(parsed);
        }
    }

    private void resetAi() {
        if (ai != null) {
            ai.reset();
        }
    }

    private void showAiButtons() {
        show(summarizeButton, aiEnabled);
        show(suggestButton, aiEnabled && !draftMode);
    }

    void setDraftMode(boolean drafts) {
        draftMode = drafts;
        showAiButtons();
        show(editDraftButton, drafts);
        show(replyButton, !drafts);
        show(replyAllButton, !drafts);
        show(forwardButton, !drafts);
    }

    /** Another mailbox was picked: read from its service from now on. */
    void setService(MailService service) {
        this.service = service;
        clear();
    }

    /** The open message once it has loaded, else null. */
    ParsedMessage loaded() {
        return parsed;
    }

    void clear() {
        resetAi();
        current = null;
        parsed = null;
        threadGeneration++;
        useSingleLayout();
        content.setVisible(false);
        empty.setVisible(true);
        load("");
    }

    void show(FolderState folder, CachedMessage m) {
        // Another message of the conversation on screen opens in its own place; nothing moves.
        boolean inThread = inThread(folder.id(), m.uid());
        resetAi();
        current = m;
        parsed = null;
        openFolderId = folder.id();
        if (inThread) {
            placeOpen();
        } else {
            threadGeneration++;
            useSingleLayout();
        }
        empty.setVisible(false);
        content.setVisible(true);

        subject.setText(m.subject() == null || m.subject().isBlank() ? "(no subject)" : m.subject());
        updateState(m.seen(), m.flagged());
        from.setText((m.from() == null ? "" : m.from())
                + (m.sentAt() == null ? "" : "  ·  " + DATE.format(m.sentAt().atZoneSameInstant(ZoneId.systemDefault()))));
        to.setText(m.to() == null ? "" : "To: " + m.to());
        setAuth(null);
        attachments.getChildren().clear();
        show(attachments, false);
        show(imagesBanner, false);
        actions.setDisable(true);
        load(note("Loading…"));

        String sender = Addresses.email(m.from());
        service.content(folder, m.uid())
                .thenCombine(service.isTrustedSender(sender), Loaded::new)
                .whenComplete((loaded, err) -> Platform.runLater(() -> {
                    if (current != m) {
                        return; // the user moved on
                    }
                    if (err != null) {
                        load(note("Couldn't load this message: " + reason(err)));
                        return;
                    }
                    parsed = loaded.message();
                    actions.setDisable(false);
                    setAuth(parsed.auth());
                    showAttachments(parsed);
                    render(loaded.trusted());
                    if (!inThread) {
                        loadConversation(folder, m);
                    }
                }));
    }

    private void loadConversation(FolderState folder, CachedMessage m) {
        if (parsed == null) {
            return;
        }
        int generation = threadGeneration;
        service.conversation(folder.id(), m.uid(), parsed.envelope().messageId(), parsed.envelope().references())
                .whenComplete((messages, err) -> Platform.runLater(() -> {
                    if (generation != threadGeneration || current != m || err != null
                            || messages == null || messages.size() < 2) {
                        return;
                    }
                    showThread(messages);
                }));
    }

    /**
     * The whole conversation, newest first, one block per message. The open message is
     * expanded in its own place; the others are collapsed blocks. The order never changes:
     * opening another block expands that one where it is.
     */
    private void showThread(List<ThreadMessage> messages) {
        boolean openIsIn = messages.stream().anyMatch(this::isOpen);
        if (!openIsIn) {
            useSingleLayout();
            return;
        }
        thread = List.copyOf(messages);
        cards.clear();
        snippets.clear();
        for (ThreadMessage message : thread) {
            cards.put(key(message), card(message));
        }
        content.getChildren().remove(detail);
        content.getChildren().setAll(actions, subject, aiSlot, threadScroll);
        show(threadScroll, true);
        if (!content.getStyleClass().contains("threaded")) {
            content.getStyleClass().add("threaded");
        }
        if (!detail.getStyleClass().contains("thread-open")) {
            detail.getStyleClass().add("thread-open");
        }
        // The message is as tall as its contents, so the list is the only thing that scrolls.
        VBox.setVgrow(web, Priority.NEVER);
        placeOpen();
        scheduleFit();
        loadSnippets(thread);
    }

    /** Puts the open message's expanded block where that message sits in the conversation. */
    private void placeOpen() {
        List<Node> blocks = new ArrayList<>(thread.size());
        for (ThreadMessage message : thread) {
            blocks.add(isOpen(message) ? detail : cards.get(key(message)));
        }
        threadBox.getChildren().setAll(blocks);
        showOpenHead();
        stickToOpen = true;
        scrollToOpen();
    }

    /** Measures the page and gives the WebView that height, so it has nothing to scroll. */
    private void scheduleFit() {
        if (thread.isEmpty()) {
            return;
        }
        fitSoon.playFromStart();
        fitLater.playFromStart();
        fitImages.playFromStart();
    }

    private void fitOpenMessage() {
        if (thread.isEmpty() || web.getWidth() < 40) {
            return;
        }
        double contentHeight = pageHeight();
        if (contentHeight <= 0) {
            return;
        }
        // A couple of pixels spare so a rounding error cannot bring the page's own scrollbar back.
        double height = Math.ceil(contentHeight) + 2;
        if (Math.abs(web.getPrefHeight() - height) < 1) {
            return;
        }
        web.setMinHeight(height);
        web.setPrefHeight(height);
        web.setMaxHeight(height);
        if (stickToOpen) {
            scrollToOpen();
        }
    }

    /**
     * Full document height, with the page's own scrolling turned off. JavaScript stays
     * disabled for the mail; this only reads the layout the WebView already computed.
     */
    private double pageHeight() {
        try {
            Object value = engine.executeScript("""
                    (function () {
                      var doc = document.documentElement;
                      var body = document.body;
                      if (!body) return 0;
                      doc.style.overflow = 'hidden';
                      body.style.overflow = 'hidden';
                      return Math.ceil(Math.max(body.scrollHeight, doc.scrollHeight, body.offsetHeight, doc.offsetHeight));
                    })()
                    """);
            if (value instanceof Number number) {
                return number.doubleValue();
            }
        } catch (RuntimeException ignored) {
            // The page is not laid out yet.
        }
        return -1;
    }

    /** A single message fills the pane again and scrolls inside itself. */
    private void releaseWebHeight() {
        fitSoon.stop();
        fitLater.stop();
        fitImages.stop();
        stickToOpen = false;
        web.setMinHeight(Region.USE_COMPUTED_SIZE);
        web.setPrefHeight(Region.USE_COMPUTED_SIZE);
        web.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(web, Priority.ALWAYS);
        try {
            engine.executeScript("""
                    if (document.body) {
                      document.documentElement.style.overflow = '';
                      document.body.style.overflow = '';
                    }
                    """);
        } catch (RuntimeException ignored) {
            // No page loaded.
        }
    }

    /** Wheel over the open message moves the conversation, not the page. */
    private void scrollListInstead(ScrollEvent event) {
        if (thread.isEmpty() || event.getDeltaY() == 0) {
            return;
        }
        event.consume();
        stickToOpen = false;
        double range = threadBox.getBoundsInLocal().getHeight() - threadScroll.getViewportBounds().getHeight();
        if (range <= 1) {
            return;
        }
        double next = threadScroll.getVvalue() - event.getDeltaY() / range;
        threadScroll.setVvalue(Math.max(0, Math.min(1, next)));
    }

    /** Brings the top of the expanded block into view. */
    private void scrollToOpen() {
        Platform.runLater(() -> {
            if (thread.isEmpty()) {
                return;
            }
            threadScroll.applyCss();
            threadScroll.layout();
            double total = threadBox.getHeight();
            double view = threadScroll.getViewportBounds().getHeight();
            double y = detail.getBoundsInParent().getMinY();
            threadScroll.setVvalue(total <= view ? 0 : Math.min(1, Math.max(0, y / (total - view))));
        });
    }

    private boolean inThread(long folderId, long uid) {
        return thread.stream().anyMatch(t -> t.folderId() == folderId && t.uid() == uid);
    }

    private boolean isOpen(ThreadMessage message) {
        return current != null && message.folderId() == openFolderId && message.uid() == current.uid();
    }

    private static String key(ThreadMessage message) {
        return message.folderId() + ":" + message.uid();
    }

    private void useSingleLayout() {
        thread = List.of();
        cards.clear();
        snippets.clear();
        threadBox.getChildren().clear();
        show(threadScroll, false);
        content.getChildren().setAll(actions, subject, aiSlot, detail);
        content.getStyleClass().remove("threaded");
        detail.getStyleClass().remove("thread-open");
        show(openHead, false);
        show(from, true);
        show(to, true);
        releaseWebHeight();
    }

    /** Avatar, name, recipients and date at the top of the expanded block. */
    private void showOpenHead() {
        if (current == null) {
            return;
        }
        boolean mine = service.accountEmail() != null
                && service.accountEmail().equalsIgnoreCase(Addresses.email(current.from()));
        String name = mine ? "Me" : MessageCell.displayName(current.from());
        openLetters.setText(mine ? "Me" : initials(name));
        openAvatar.setStyle("-fx-background-color: " + (mine ? "#5e6ad2" : avatarColor(current.from())) + ";");
        openName.setText(name);
        String email = Addresses.email(current.from());
        boolean showEmail = email != null && !mine && !email.equalsIgnoreCase(name);
        openEmail.setText(showEmail ? email : "");
        show(openEmail, showEmail);
        openTo.setText(current.to() == null || current.to().isBlank() ? "" : "To: " + current.to());
        show(openTo, !openTo.getText().isEmpty());
        openDate.setText(current.sentAt() == null
                ? ""
                : DATE.format(current.sentAt().atZoneSameInstant(ZoneId.systemDefault())));
        show(openHead, true);
        show(from, false);
        show(to, false);
    }

    private VBox card(ThreadMessage message) {
        boolean mine = service.accountEmail() != null
                && service.accountEmail().equalsIgnoreCase(Addresses.email(message.from()));
        String name = mine ? "Me" : MessageCell.displayName(message.from());
        Label letters = new Label(mine ? "Me" : initials(name));
        letters.getStyleClass().add("avatar-text");
        StackPane avatar = new StackPane(letters);
        avatar.getStyleClass().add("avatar");
        avatar.setStyle("-fx-background-color: " + (mine ? "#5e6ad2" : avatarColor(message.from())) + ";");

        Label who = new Label(name);
        who.getStyleClass().add("thread-name");
        Label preview = new Label();
        preview.getStyleClass().add("thread-snippet");
        preview.setTextOverrun(OverrunStyle.ELLIPSIS);
        preview.setMinWidth(0);
        preview.maxWidthProperty().bind(threadScroll.widthProperty().subtract(180));
        snippets.put(key(message), preview);
        VBox text = new VBox(2, who, preview);
        HBox.setHgrow(text, Priority.ALWAYS);

        Label when = new Label(cardDate(message.sentAt()));
        when.getStyleClass().add("thread-date");
        when.setMinWidth(Region.USE_PREF_SIZE);

        HBox header = new HBox(12, avatar, text, when);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox card = new VBox(header);
        card.getStyleClass().addAll("thread-card", "thread-hit");
        card.setOnMouseClicked(e -> threadOpener.accept(message));
        return card;
    }

    private void loadSnippets(List<ThreadMessage> messages) {
        int generation = threadGeneration;
        int loaded = 0;
        for (ThreadMessage message : messages) {
            if (loaded++ >= 20) {
                return;
            }
            FolderState folder = new FolderState(message.folderId(), message.folderName(), message.uidValidity(), 0, 0);
            String key = key(message);
            service.content(folder, message.uid()).whenComplete((parsedMessage, err) -> Platform.runLater(() -> {
                if (generation != threadGeneration || err != null) {
                    return;
                }
                Label preview = snippets.get(key);
                if (preview != null) {
                    preview.setText(preview(parsedMessage));
                }
            }));
        }
    }

    private static String preview(ParsedMessage message) {
        if (message == null) {
            return "";
        }
        String text = message.text();
        if (text == null || text.isBlank()) {
            text = message.html() == null ? "" : message.html().replaceAll("<[^>]+>", " ").replace("&nbsp;", " ");
        }
        for (String line : text.split("\\R")) {
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith(">") || stripped.startsWith("--")) {
                continue;
            }
            return stripped.length() > 160 ? stripped.substring(0, 160) + "…" : stripped;
        }
        return "";
    }

    private static String initials(String name) {
        if (name == null || name.isBlank()) {
            return "?";
        }
        String[] parts = name.split("\\s+");
        if (parts.length == 1) {
            String word = parts[0].replaceAll("[^\\p{L}\\p{N}]", "");
            if (word.length() >= 2) {
                return word.substring(0, 2).toUpperCase(Locale.ROOT);
            }
            return word.isEmpty() ? "?" : word.toUpperCase(Locale.ROOT);
        }
        return ("" + parts[0].charAt(0) + parts[1].charAt(0)).toUpperCase(Locale.ROOT);
    }

    private static String avatarColor(String from) {
        String key = Addresses.email(from);
        if (key == null) {
            key = from == null ? "" : from;
        }
        return AVATAR_COLORS[Math.floorMod(key.hashCode(), AVATAR_COLORS.length)];
    }

    private static String cardDate(java.time.OffsetDateTime sent) {
        if (sent == null) {
            return "";
        }
        ZonedDateTime time = sent.atZoneSameInstant(ZoneId.systemDefault());
        DateTimeFormatter format = time.getYear() == LocalDate.now().getYear() ? CARD_DATE : CARD_DATE_YEAR;
        return format.format(time);
    }

    private record Loaded(ParsedMessage message, Boolean trusted) {
    }

    private void render(boolean allowRemoteImages) {
        if (parsed == null) {
            return;
        }
        remoteImagesShown = allowRemoteImages;
        HtmlSanitizer.Result r = HtmlSanitizer.render(parsed, allowRemoteImages, dark);
        int blocked = r.blockedImages();
        if (blocked > 0) {
            imagesNote.setText(blocked == 1 ? "1 remote image blocked" : blocked + " remote images blocked");
            String sender = current == null ? null : Addresses.email(current.from());
            alwaysShow.setText(sender == null ? "" : "Always show from " + sender);
            show(alwaysShow, sender != null);
        }
        show(imagesBanner, blocked > 0);
        load(r.page());
    }

    /** Switches the message view between light and dark, re-rendering what's open. */
    void setDark(boolean dark) {
        this.dark = dark;
        web.setPageFill(dark ? Color.web("#17181b") : Color.WHITE);
        if (parsed != null) {
            render(remoteImagesShown);
        } else if (current == null) {
            load("");
        }
    }

    /** A short grey line, like "Loading…", in the current theme. */
    private String note(String text) {
        String bg = dark ? "#17181b" : "#ffffff";
        String fg = dark ? "#6f737b" : "#9a9fa8";
        return "<html><body style=\"margin:0;background:" + bg + "\"><p style=\"color:" + fg
                + ";font:13px sans-serif\">" + org.jsoup.nodes.Entities.escape(text) + "</p></body></html>";
    }

    private void load(String page) {
        currentPage = page;
        engine.loadContent(page);
    }

    // ---- links -------------------------------------------------------------------------

    /** Any navigation away from our own content is cancelled; web links open in the browser after a confirmation. */
    private void onNavigate(String location) {
        if (location == null || location.isEmpty() || location.equals("about:blank")) {
            return;
        }
        Platform.runLater(() -> {
            engine.getLoadWorker().cancel();
            engine.loadContent(currentPage);
            String lower = location.toLowerCase(Locale.ROOT);
            if (!(lower.startsWith("https:") || lower.startsWith("http:") || lower.startsWith("mailto:"))) {
                return;
            }
            overlay.confirm("Open link in your browser?",
                    "This link goes to:\n\n" + location + "\n\nOnly continue if you trust this address.",
                    "Open", false, () -> host.showDocument(location));
        });
    }

    // ---- sender verification -----------------------------------------------------------

    private void setAuth(AuthResults r) {
        auth.getStyleClass().removeAll("auth-ok", "auth-warn", "auth-neutral");
        if (r == null) {
            auth.setText("");
            show(auth, false);
            return;
        }
        show(auth, true);
        if (r.suspicious()) {
            auth.setText("⚠ This sender could not be verified. Be careful with links and attachments.  ("
                    + r.summary() + ")");
            auth.getStyleClass().add("auth-warn");
        } else if ("pass".equals(r.dmarc()) || ("pass".equals(r.spf()) && "pass".equals(r.dkim()))) {
            auth.setText("✓ Verified sender  ·  " + r.summary());
            auth.getStyleClass().add("auth-ok");
        } else {
            auth.setText(r.summary());
            auth.getStyleClass().add("auth-neutral");
        }
    }

    // ---- attachments -------------------------------------------------------------------

    private void showAttachments(ParsedMessage m) {
        attachments.getChildren().clear();
        for (ParsedMessage.Attachment a : m.attachments()) {
            Button chip = new Button(a.fileName() + "  ·  " + humanSize(a.size()));
            chip.getStyleClass().add("attachment-chip");
            chip.setOnAction(e -> save(a));
            attachments.getChildren().add(chip);
        }
        show(attachments, !m.attachments().isEmpty());
    }

    /** Saves to a place the user picks. Never opens anything. */
    private void save(ParsedMessage.Attachment a) {
        String name = safeFileName(a.fileName());
        if (isRisky(name)) {
            overlay.confirm("This file can run code",
                    "\"" + name + "\" is a program or a document with macros. Opening it can harm your computer."
                            + "\n\nOnly save it if you were expecting it from this sender.",
                    "Save anyway", true, () -> chooseAndSave(a, name));
            return;
        }
        chooseAndSave(a, name);
    }

    /** The operating system's own save dialog (the only window KDE Mail doesn't draw itself). */
    private void chooseAndSave(ParsedMessage.Attachment a, String name) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save attachment");
        chooser.setInitialFileName(name);
        File target = chooser.showSaveDialog(window());
        if (target == null) {
            return;
        }
        try {
            Files.write(target.toPath(), a.data());
        } catch (IOException e) {
            overlay.message("Couldn't save the attachment", String.valueOf(e.getMessage()));
        }
    }

    /** No folders and no hidden direction tricks (U+202E right-to-left override can disguise "exe.pdf"). */
    static String safeFileName(String name) {
        String n = name == null ? "" : name;
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]", "_").strip();
        while (n.startsWith(".")) {
            n = n.substring(1);
        }
        return n.isBlank() ? "attachment" : n;
    }

    static boolean isRisky(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 && RISKY.contains(fileName.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    static String humanSize(int bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return Math.round(bytes / 1024.0) + " KB";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ---- helpers -----------------------------------------------------------------------

    private Window window() {
        return root.getScene() == null ? null : root.getScene().getWindow();
    }

    /**
     * Makes each icon button's border the same height (and, being square, width) as Reply.
     * The drawing matches the font size: the text node's layout box is taller than the
     * letters, because it includes the leading above the capitals and below the baseline.
     */
    private void matchIconButtons() {
        double border = replyButton.getHeight();
        if (border <= 1) {
            return;
        }
        double textHeight = replyButton.getFont().getSize();
        for (Button button : new Button[]{archiveButton, trashButton, readButton, starButton, moveButton}) {
            button.setMinSize(border, border);
            button.setPrefSize(border, border);
            button.setMaxSize(border, border);
        }
        for (SVGPath icon : new SVGPath[]{archiveIcon, trashIcon, readIcon, starIcon, moveIcon}) {
            Icons.fitTo(icon, textHeight);
        }
    }

    /** A square toolbar button: icon only, name for assistive tech, shortcut in the tooltip. */
    private static Button iconButton(SVGPath icon, String name, String tooltip) {
        Button button = new Button();
        button.setGraphic(Icons.box(icon));
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setAccessibleText(name);
        button.getStyleClass().add("icon-button");
        tip(button, tooltip);
        return button;
    }

    private static void tip(Button button, String text) {
        button.setTooltip(new Tooltip(text));
    }

    private static void show(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }

    private static String reason(Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
