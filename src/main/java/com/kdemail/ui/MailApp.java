package com.kdemail.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import com.kdemail.app.Accounts;
import com.kdemail.app.Settings;
import com.kdemail.config.AccountConfig;
import com.kdemail.config.Mailbox;
import com.kdemail.config.PasswordStore;
import com.kdemail.mail.IdleWatcher;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Iterator;

/**
 * The desktop app. On start it opens every saved TransIP mailbox (asking for a password
 * only when the keychain doesn't have it), shows the cached mail straight away, then
 * syncs in the background. The very first time, it asks for a mailbox.
 */
public final class MailApp extends Application {

    private MailRepository repository;
    private Accounts accounts;
    private MainWindow window;
    private Settings settings;
    private Scene scene;
    private boolean dark;

    @Override
    public void start(Stage stage) {
        settings = Settings.loadDefault();
        dark = "dark".equals(settings.get("theme", "light"));
        Application.setUserAgentStylesheet(dark
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());

        // One window for everything: first the start screens (if needed), then the mail.
        scene = new Scene(new StackPane(), 1200, 760);
        scene.getStylesheets().add(
                Objects.requireNonNull(MailApp.class.getResource("linear.css")).toExternalForm());
        stage.setTitle("KDE Mail");
        stage.setMinWidth(820);
        stage.setMinHeight(480);
        stage.setScene(scene);
        stage.show();

        PasswordStore passwords = new PasswordStore();
        Iterator<Mailbox> saved;
        try {
            repository = MailRepository.openDefault();
            accounts = new Accounts(repository, MessageCache.openDefault(), passwords);
            moveOldAccountFile(passwords);
            saved = accounts.saved().iterator();
        } catch (Exception e) {
            showStartPage(errorCard("KDE Mail can't start", String.valueOf(e.getMessage())));
            return;
        }
        openNext(saved);
    }

    /**
     * Opens the saved mailboxes one by one. A mailbox whose password isn't in the keychain gets
     * a password screen (it can be skipped); with none at all, the welcome screen asks for one.
     */
    private void openNext(Iterator<Mailbox> saved) {
        PasswordStore passwords = accounts.passwords();
        while (saved.hasNext()) {
            Mailbox m = saved.next();
            char[] pw = passwords.get(m.email());
            if (pw != null) {
                accounts.open(m, pw);
                continue;
            }
            MailboxForm form = new MailboxForm(m, "Password for " + m.email(),
                    "KDE Mail needs the password of " + m.email() + " to open it.", passwords.persistent(),
                    "Skip for now", () -> openNext(saved), r -> {
                        passwords.put(m.email(), r.password());
                        accounts.open(m, r.password());
                        openNext(saved);
                    });
            showStartPage(form.node());
            form.focus();
            return;
        }
        if (accounts.sessions().isEmpty()) {
            MailboxForm welcome = new MailboxForm(null, "Welcome to KDE Mail",
                    "Add your TransIP mailbox to get started. " + (passwords.persistent()
                            ? "Your password is kept in your computer's keychain, never in a file."
                            : "No keychain was found on this computer: the password is kept until you close KDE Mail."),
                    passwords.persistent(), null, null, r -> {
                        try {
                            accounts.add(r.mailbox(), r.password());
                            openMail();
                        } catch (Exception e) {
                            showStartPage(errorCard("Couldn't save the mailbox", String.valueOf(e.getMessage())));
                        }
                    });
            showStartPage(welcome.node());
            welcome.focus();
            return;
        }
        openMail();
    }

    /** The mail itself, in the same window. */
    private void openMail() {
        String last = settings.get("mailbox", "");
        Accounts.Session first = accounts.sessions().stream()
                .filter(s -> s.mailbox().email().equals(last))
                .findFirst()
                .orElse(accounts.sessions().get(0));
        window = new MainWindow(accounts, first, getHostServices(), settings);
        scene.setRoot(window.root());
        window.installShortcuts(scene);
        window.initTheme(scene);
        window.start();

        // Live mail: every mailbox gets its own IDLE connection on its inbox.
        MainWindow w = window;
        accounts.start(new Accounts.Listener() {
            @Override
            public void onChange(Accounts.Session session) {
                w.onLiveChange(session);
            }

            @Override
            public void onState(Accounts.Session session, IdleWatcher.State state, String detail) {
                w.onLiveState(session, state, detail);
            }
        });
    }

    /** A start screen: one centred card on the app background. */
    private void showStartPage(Node content) {
        VBox card = new VBox(content);
        card.getStyleClass().add("start-card");
        card.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane page = new StackPane(card);
        page.getStyleClass().add("app-root");
        if (dark) {
            page.getStyleClass().add("dark");
        }
        scene.setRoot(page);
    }

    private static Node errorCard(String title, String text) {
        Label t = new Label(title);
        t.getStyleClass().add("reader-subject");
        Label body = new Label(text);
        body.getStyleClass().add("reader-meta");
        body.setWrapText(true);
        body.setMaxWidth(440);
        return new VBox(10, t, body);
    }

    /**
     * Before milestone 7 the one mailbox lived in ~/.kdemail/account.properties with the
     * password in KDEMAIL_PASSWORD. Move it into the app once; the file is no longer read after.
     */
    private void moveOldAccountFile(PasswordStore passwords) throws Exception {
        Path old = getParameters().getUnnamed().isEmpty()
                ? AccountConfig.defaultPath()
                : Path.of(getParameters().getUnnamed().get(0));
        if (!repository.mailboxes().isEmpty() || !Files.exists(old)) {
            return;
        }
        Mailbox m = Mailbox.fromProperties(old);
        repository.saveMailbox(m);
        String env = System.getenv(AccountConfig.PASSWORD_ENV);
        if (env != null && !env.isBlank()) {
            passwords.put(m.email(), env.toCharArray());
        }
    }

    @Override
    public void stop() throws Exception {
        if (window != null) {
            window.close(); // first: sends archive/delete/move actions still waiting for Undo
        }
        if (accounts != null) {
            accounts.close();
        }
        if (repository != null) {
            repository.close();
        }
    }
}
