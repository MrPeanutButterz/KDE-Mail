package com.kdemail.ai;

/** The AI couldn't answer. The message is meant for the user. */
public final class AiException extends Exception {

    public AiException(String message) {
        super(message);
    }

    public AiException(String message, Throwable cause) {
        super(message, cause);
    }
}
