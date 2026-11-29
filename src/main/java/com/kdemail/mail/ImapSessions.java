package com.kdemail.mail;

import com.kdemail.config.AccountConfig;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;

import java.util.Properties;

/** Opens IMAP connections with the same safe settings everywhere. */
final class ImapSessions {

    private ImapSessions() {
    }

    static Store connect(AccountConfig account) throws MessagingException {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imaps");
        props.put("mail.imaps.host", account.imapHost());
        props.put("mail.imaps.port", String.valueOf(account.imapPort()));
        props.put("mail.imaps.ssl.checkserveridentity", "true");
        props.put("mail.imaps.connectiontimeout", "15000");
        props.put("mail.imaps.timeout", "60000");
        // TransIP closes connections that are quiet for about 30 seconds. Don't reuse pooled
        // folder connections older than 20 seconds; they may already be dead.
        props.put("mail.imaps.connectionpooltimeout", "20000");
        // Fetch with BODY.PEEK so opening a message doesn't silently mark it read on the server.
        props.put("mail.imaps.peek", "true");

        Store store = Session.getInstance(props).getStore("imaps");
        store.connect(account.imapHost(), account.imapPort(), account.username(),
                new String(account.password()));
        return store;
    }
}
