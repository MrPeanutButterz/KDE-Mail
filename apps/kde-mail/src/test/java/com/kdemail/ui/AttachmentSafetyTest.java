package com.kdemail.ui;

import com.kdemail.app.Addresses;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttachmentSafetyTest {

    @Test
    void fileNamesCantEscapeTheFolderOrHideTheirExtension() {
        assertEquals("_.._etc_passwd", ReaderPane.safeFileName("/../etc/passwd"));
        assertEquals("invoice_fdp.exe", ReaderPane.safeFileName("invoice\u202Efdp.exe"));
        assertEquals("bashrc", ReaderPane.safeFileName(".bashrc"));
        assertEquals("attachment", ReaderPane.safeFileName(""));
    }

    @Test
    void programsAndMacroDocumentsAreRisky() {
        assertTrue(ReaderPane.isRisky("setup.EXE"));
        assertTrue(ReaderPane.isRisky("report.docm"));
        assertFalse(ReaderPane.isRisky("report.pdf"));
        assertFalse(ReaderPane.isRisky("README"));
    }

    @Test
    void sizesReadNicely() {
        assertEquals("512 B", ReaderPane.humanSize(512));
        assertEquals("2 KB", ReaderPane.humanSize(2048));
        assertEquals("1.5 MB", ReaderPane.humanSize(1572864));
    }

    @Test
    void senderAddressIsExtracted() {
        assertEquals("jane@example.com", Addresses.email("\"Doe, Jane\" <Jane@Example.com>"));
        assertEquals("a@example.com", Addresses.email("a@example.com, b@example.com"));
        assertNull(Addresses.email("Nobody"));
    }
}
