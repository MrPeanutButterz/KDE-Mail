package com.kdemail.store;

/** A message waiting in the Outbox because it couldn't be sent yet. */
public record OutboxItem(long id, String subject, byte[] raw, int attempts, String lastError) {
}
