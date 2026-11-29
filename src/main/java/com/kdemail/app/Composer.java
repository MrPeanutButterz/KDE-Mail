package com.kdemail.app;

import com.kdemail.mail.Draft;
import com.kdemail.mail.MailException;

/** Builds the bytes to send from a draft (normally {@code MessageBuilder.build(account, draft)}). */
@FunctionalInterface
public interface Composer {

    byte[] build(Draft draft) throws MailException;
}
