package com.kdemail.mail;

/**
 * Sending failed.
 *
 * <p>Retryable: no connection, a timeout, the server busy or the login refused (it may
 * work once the password is fixed). Not retryable: the server rejected the recipients,
 * so the user has to change the message.
 */
public class SendException extends MailException {

    private final boolean retryable;

    public SendException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
