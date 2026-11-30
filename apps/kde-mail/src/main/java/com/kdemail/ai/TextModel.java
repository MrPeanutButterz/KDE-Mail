package com.kdemail.ai;

/** A language model that answers one prompt with text. {@link ClaudeClient} in the app, a fake in tests. */
public interface TextModel {

    String complete(String model, String system, String user, int maxTokens) throws AiException;
}
