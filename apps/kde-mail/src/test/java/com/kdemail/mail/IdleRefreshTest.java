package com.kdemail.mail;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IdleRefreshTest {

    @Test
    void aServerThatDropsQuietConnectionsAfter30sGetsRenewalsEvery18s() {
        assertEquals(Duration.ofSeconds(18), IdleWatcher.adapted(IdleWatcher.IDLE_REFRESH, Duration.ofSeconds(30)));
    }

    @Test
    void aConnectionThatOutlivedARenewalChangesNothing() {
        Duration every18s = Duration.ofSeconds(18);
        assertEquals(every18s, IdleWatcher.adapted(every18s, Duration.ofMinutes(10)));
    }

    @Test
    void neverMoreOftenThanEveryTenSeconds() {
        assertEquals(IdleWatcher.MIN_REFRESH, IdleWatcher.adapted(IdleWatcher.IDLE_REFRESH, Duration.ofSeconds(4)));
    }

    @Test
    void anotherEarlyDropShortensItFurther() {
        assertEquals(Duration.ofMillis(10_200), IdleWatcher.adapted(Duration.ofSeconds(18), Duration.ofSeconds(17)));
    }
}
