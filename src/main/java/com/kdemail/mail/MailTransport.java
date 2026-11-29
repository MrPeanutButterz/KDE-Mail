package com.kdemail.mail;

/** Sends a finished message. {@link SmtpTransport} is the real one; tests use a fake. */
public interface MailTransport {

    /**
     * @param raw the complete message, as built by {@link MessageBuilder}
     * @throws SendException when it wasn't sent; {@link SendException#retryable()} says
     *                       whether trying again later can help
     */
    void send(byte[] raw) throws SendException;
}
