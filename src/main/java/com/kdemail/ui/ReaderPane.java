package com.kdemail.ui;

import com.kdemail.app.Addresses;
import com.kdemail.app.HtmlSanitizer;
import com.kdemail.app.MailService;
import com.kdemail.mail.AuthResults;
import com.kdemail.mail.ParsedMessage;
import com.kdemail.store.CachedMessage;
import com.kdemail.store.FolderState;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;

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
    private final Button archiveButton = new Button("Archive");
    private final Button trashButton = new Button("Delete");
    private final Button readButton = new Button("Mark unread");
    private final Button starButton = new Button("Star");
    private final Button moveButton = new Button("Move\u2026");
    private final Region actionsSpacer = new Region();
    private final HBox actions = new HBox(6, replyButton, replyAllButton, forwardButton, editDraftButton,
            actionsSpacer, archiveButton, trashButton, readButton, starButton, moveButton);
    private ParsedMessage parsed;
    private String currentPage = "";
    private boolean dark;
    private boolean remoteImagesShown;

    ReaderPane(MailService service, HostServices host) {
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
        editDraftButton.getStyleClass().add("accent");
        setDraftMode(false);
        HBox.setHgrow(actionsSpacer, Priority.ALWAYS);
        archiveButton.setTooltip(new javafx.scene.control.Tooltip("Archive  (E)"));
        trashButton.setTooltip(new javafx.scene.control.Tooltip("Delete  (# or Delete)"));
        readButton.setTooltip(new javafx.scene.control.Tooltip("Read / unread  (U)"));
        starButton.setTooltip(new javafx.scene.control.Tooltip("Star  (S)"));
        moveButton.setTooltip(new javafx.scene.control.Tooltip("Move to folder  (V)"));
        for (Button b : new Button[]{replyButton, replyAllButton, forwardButton, editDraftButton,
                archiveButton, trashButton, readButton, starButton, moveButton}) {
            b.getStyleClass().add("reader-action");
            b.setFocusTraversable(false);
        }
        actions.getStyleClass().add("reader-actions");
        content = new VBox(actions, subject, from, to, auth, attachments, imagesBanner, web);
        content.getStyleClass().add("reader");
        empty.getStyleClass().add("reader-empty");
        root = new StackPane(empty, content);
        root.getStyleClass().add("reader-pane");
        clear();
    }

    Node node() {
        return root;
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

    /** Keeps the button labels in step with the open message (also after U or S). */
    void updateState(boolean seen, boolean flagged) {
        readButton.setText(seen ? "Mark unread" : "Mark read");
        starButton.setText(flagged ? "Unstar" : "Star");
    }

    void setDraftMode(boolean drafts) {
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
        current = null;
        parsed = null;
        content.setVisible(false);
        empty.setVisible(true);
        load("");
    }

    void show(FolderState folder, CachedMessage m) {
        current = m;
        parsed = null;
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
                }));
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
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "This link goes to:\n\n" + location + "\n\nOnly continue if you trust this address.",
                    ButtonType.CANCEL, ButtonType.OK);
            confirm.setHeaderText("Open link in your browser?");
            confirm.initOwner(window());
            Optional<ButtonType> answer = confirm.showAndWait();
            if (answer.isPresent() && answer.get() == ButtonType.OK) {
                host.showDocument(location);
            }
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
            Alert warn = new Alert(Alert.AlertType.WARNING,
                    "\"" + name + "\" is a program or a document with macros. Opening it can harm your computer."
                            + "\n\nOnly save it if you were expecting it from this sender.",
                    ButtonType.CANCEL, ButtonType.OK);
            warn.setHeaderText("This file can run code");
            warn.initOwner(window());
            Optional<ButtonType> answer = warn.showAndWait();
            if (answer.isEmpty() || answer.get() != ButtonType.OK) {
                return;
            }
        }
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
            Alert error = new Alert(Alert.AlertType.ERROR, e.getMessage());
            error.setHeaderText("Couldn't save the attachment");
            error.initOwner(window());
            error.showAndWait();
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

    private static void show(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }

    private static String reason(Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
