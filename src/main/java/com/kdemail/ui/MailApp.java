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
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.stage.Stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * The desktop app. On start it opens every saved TransIP mailbox (asking for a password
 * only when the keychain doesn't have it), shows the cached mail straight away, then
 * syncs in the background. The very first time, it asks for a mailbox.
 */
public final class MailApp extends Application {

    private MailRepository repository;
    private Accounts accounts;
    private MainWindow window;

    @Override
    public void start(Stage stage) {
        Settings settings = Settings.loadDefault();
        boolean dark = "dark".equals(settings.get("theme", "light"));
        Application.setUserAgentStylesheet(dark
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());

        PasswordStore passwords = new PasswordStore();
        try {
            repository = MailRepository.openDefault();
            accounts = new Accounts(repository, MessageCache.openDefault(), passwords);
            moveOldAccountFile(passwords);
            openSavedMailboxes(dark);
        } catch (Exception e) {
            Alert alert = new Alert(Alert.AlertType.ERROR, String.valueOf(e.getMessage()));
            alert.setHeaderText("KDE Mail can't start");
            alert.showAndWait();
            Platform.exit();
            return;
        }

        if (accounts.sessions().isEmpty()) {
            Optional<MailboxDialog.Result> first = MailboxDialog.add(null, dark, passwords.persistent());
            if (first.isEmpty()) {
                Platform.exit();
                return;
            }
            try {
                accounts.add(first.get().mailbox(), first.get().password());
            } catch (Exception e) {
                Alert alert = new Alert(Alert.AlertType.ERROR, String.valueOf(e.getMessage()));
                alert.setHeaderText("Couldn't save the mailbox");
                alert.showAndWait();
                Platform.exit();
                return;
            }
        }

        String last = settings.get("mailbox", "");
        Accounts.Session first = accounts.sessions().stream()
                .filter(s -> s.mailbox().email().equals(last))
                .findFirst()
                .orElse(accounts.sessions().get(0));
        window = new MainWindow(accounts, first, getHostServices(), settings);

        Scene scene = new Scene(window.root(), 1200, 760);
        scene.getStylesheets().add(
                Objects.requireNonNull(MailApp.class.getResource("linear.css")).toExternalForm());
        window.installShortcuts(scene);
        window.initTheme(scene);

        stage.setTitle("KDE Mail");
        stage.setMinWidth(820);
        stage.setMinHeight(480);
        stage.setScene(scene);
        stage.show();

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

    /** Opens each saved mailbox; one whose password isn't known is asked for (or skipped). */
    private void openSavedMailboxes(boolean dark) throws Exception {
        PasswordStore passwords = accounts.passwords();
        for (Mailbox m : accounts.saved()) {
            char[] pw = passwords.get(m.email());
            if (pw == null) {
                Optional<MailboxDialog.Result> r = MailboxDialog.password(null, dark, m,
                        "KDE Mail needs the password of " + m.email() + " to open it.", passwords.persistent());
                if (r.isEmpty()) {
                    continue; // skipped for now; it opens next time
                }
                pw = r.get().password();
                passwords.put(m.email(), pw);
            }
            accounts.open(m, pw);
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
