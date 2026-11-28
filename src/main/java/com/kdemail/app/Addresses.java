package com.kdemail.app;

import java.util.Locale;

/** Small helpers for the address strings stored in the cache, like {@code "Jane" <jane@example.com>}. */
public final class Addresses {

    private Addresses() {
    }

    /** The bare, lower-cased email address of the first sender, or null when there is none. */
    public static String email(String from) {
        if (from == null || from.isBlank()) {
            return null;
        }
        int lt = from.indexOf('<');
        int gt = from.indexOf('>', lt + 1);
        String addr;
        if (lt >= 0 && gt > lt) {
            addr = from.substring(lt + 1, gt);
        } else {
            int comma = from.indexOf(',');
            addr = comma > 0 ? from.substring(0, comma) : from;
        }
        addr = addr.trim().toLowerCase(Locale.ROOT);
        return addr.contains("@") ? addr : null;
    }
}
