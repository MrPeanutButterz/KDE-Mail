package com.kdemail.config;

import com.github.javakeyring.Keyring;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mailbox passwords in the operating system's keychain: Windows Credential Manager, the
 * macOS Keychain, or GNOME Secret Service / KWallet on Linux (via java-keyring).
 *
 * <p>Where no keychain is available, passwords are kept in memory for this session only,
 * and {@link #persistent()} says so: the app then asks for them at each start. Passwords
 * are never written to a file.
 */
public final class PasswordStore {

    /** How the entries are labelled in the keychain. */
    static final String SERVICE = "KDE Mail";

    private static final System.Logger LOG = System.getLogger(PasswordStore.class.getName());

    private final Map<String, char[]> session = new ConcurrentHashMap<>();
    private Keyring keyring;
    private boolean keyringFailed;

    /** For tests: a store that never touches the real keychain. */
    public static PasswordStore inMemory() {
        PasswordStore s = new PasswordStore();
        s.keyringFailed = true;
        return s;
    }

    /** True when passwords survive a restart (a keychain is available). */
    public synchronized boolean persistent() {
        return keyring() != null;
    }

    /** The password, or null when there is none yet. */
    public synchronized char[] get(String email) {
        char[] cached = session.get(email);
        if (cached != null) {
            return cached;
        }
        Keyring k = keyring();
        if (k == null) {
            return null;
        }
        try {
            String pw = k.getPassword(SERVICE, email);
            if (pw == null || pw.isEmpty()) {
                return null;
            }
            session.put(email, pw.toCharArray());
            return pw.toCharArray();
        } catch (Exception e) {
            return null; // not stored yet
        }
    }

    public synchronized void put(String email, char[] password) {
        session.put(email, password.clone());
        Keyring k = keyring();
        if (k == null) {
            return;
        }
        try {
            k.setPassword(SERVICE, email, new String(password));
        } catch (Exception e) {
            LOG.log(System.Logger.Level.WARNING, "Couldn't save the password in the keychain: {0}", e.getMessage());
        }
    }

    public synchronized void delete(String email) {
        session.remove(email);
        Keyring k = keyring();
        if (k == null) {
            return;
        }
        try {
            k.deletePassword(SERVICE, email);
        } catch (Exception e) {
            // wasn't there
        }
    }

    private Keyring keyring() {
        if (keyring == null && !keyringFailed) {
            try {
                keyring = Keyring.create();
            } catch (Exception | LinkageError e) {
                keyringFailed = true;
                LOG.log(System.Logger.Level.WARNING, "No keychain available, passwords are kept for this session only: {0}",
                        e.getMessage());
            }
        }
        return keyring;
    }
}
