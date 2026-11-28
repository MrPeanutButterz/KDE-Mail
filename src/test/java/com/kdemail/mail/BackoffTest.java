package com.kdemail.mail;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BackoffTest {

    @Test
    void doublesUpToTheCeilingAndResets() {
        Backoff b = new Backoff(Duration.ofSeconds(2), Duration.ofSeconds(10));

        assertEquals(Duration.ofSeconds(2), b.next());
        assertEquals(Duration.ofSeconds(4), b.next());
        assertEquals(Duration.ofSeconds(8), b.next());
        assertEquals(Duration.ofSeconds(10), b.next());
        assertEquals(Duration.ofSeconds(10), b.next());

        b.reset();
        assertEquals(Duration.ofSeconds(2), b.next());
    }
}
