package com.kdemail.app;

import com.kdemail.mail.Draft;
import com.kdemail.mail.MailException;
import com.kdemail.mail.MessageBuilder;

/** Builds the bytes to send from a draft (normally {@code MessageBuilder.build(account, draft)}). */
@FunctionalInterface
public interface Composer {

    byte[] build(Draft draft) throws MailException;

    /** A copy for the server's Drafts folder; null means drafts stay local only. */
    default MessageBuilder.Built buildDraft(Draft draft) throws MailException {
        return null;
    }
}
