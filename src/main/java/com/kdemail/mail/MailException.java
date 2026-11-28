package com.kdemail.mail;

/** Any failure talking to the mail server, so callers don't depend on Jakarta Mail types. */
public class MailException extends Exception {

    public MailException(String message, Throwable cause) {
        super(message, cause);
    }
}
