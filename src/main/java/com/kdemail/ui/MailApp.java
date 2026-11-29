package com.kdemail.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import com.kdemail.app.Composer;
import com.kdemail.app.MailService;
import com.kdemail.app.Settings;
import com.kdemail.config.AccountConfig;
import com.kdemail.mail.Draft;
import com.kdemail.mail.IdleWatcher;
import com.kdemail.mail.ImapMailSource;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MessageBuilder;
import com.kdemail.mail.SmtpTransport;
import com.kdemail.store.MailRepository;
import com.kdemail.store.MessageCache;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** The desktop app: opens the cached mail straight away, then syncs in the background. */
public final class MailApp extends Application {

    private MailRepository repository;
    private MailService service;
    private MainWindow window;
    private IdleWatcher watcher;

    @Override
    public void start(Stage stage) {
        Settings settings = Settings.loadDefault();
        Application.setUserAgentStylesheet("dark".equals(settings.get("theme", "light"))
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());

        AccountConfig account;
        try {
            List<String> args = getParameters().getUnnamed();
            account = AccountConfig.load(args.isEmpty() ? AccountConfig.defaultPath() : Path.of(args.get(0)));
            repository = MailRepository.openDefault();
        } catch (Exception e) {
            Alert alert = new Alert(Alert.AlertType.ERROR,
                    e.getMessage() + "\n\nSee the README for how to set up ~/.kdemail/account.properties.");
            alert.setHeaderText("KDE Mail can't start");
            alert.showAndWait();
            Platform.exit();
            return;
        }

        service = new MailService(account.email(), new ImapMailSource(account), repository,
                MessageCache.openDefault(), new SmtpTransport(account),
                new Composer() {
                    @Override
                    public byte[] build(Draft draft) throws MailException {
                        return MessageBuilder.build(account, draft);
                    }

                    @Override
                    public MessageBuilder.Built buildDraft(Draft draft) throws MailException {
                        return MessageBuilder.buildDraft(account, draft);
                    }
                });
        window = new MainWindow(service, getHostServices(), settings);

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

        // Live mail: a second connection that IDLEs on the inbox.
        MainWindow w = window;
        watcher = new IdleWatcher(account, "INBOX", new IdleWatcher.Listener() {
            @Override
            public void onChange() {
                w.onLiveChange();
            }

            @Override
            public void onState(IdleWatcher.State state, String detail) {
                w.onLiveState(state, detail);
            }
        });
        watcher.start();
    }

    @Override
    public void stop() throws Exception {
        if (watcher != null) {
            watcher.close();
        }
        if (window != null) {
            window.close();
        }
        if (service != null) {
            service.close();
        }
        if (repository != null) {
            repository.close();
        }
    }
}
