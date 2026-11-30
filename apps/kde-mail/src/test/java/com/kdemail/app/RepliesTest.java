package com.kdemail.app;

import com.kdemail.mail.AuthResults;
import com.kdemail.mail.Draft;
import com.kdemail.mail.Envelope;
import com.kdemail.mail.ParsedMessage;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepliesTest {

    private static final Envelope ENVELOPE = new Envelope(
            "Jane <jane@example.com>",
            List.of("Jane <jane@example.com>"),
            List.of("Me <me@example.com>", "Bob <bob@example.com>"),
            List.of("carol@example.com", "jane@example.com"),
            "Lunch on Friday?",
            "<m2@example.com>",
            "<m1@example.com>",
            OffsetDateTime.of(2026, 11, 27, 12, 30, 0, 0, ZoneOffset.UTC));

    private static ParsedMessage message(String text, String html) {
        return new ParsedMessage(html, text, List.of(
                new ParsedMessage.Attachment("menu.pdf", "application/pdf", new byte[]{1})),
                Map.of(), AuthResults.NONE, ENVELOPE);
    }

    @Test
    void replyGoesToTheSenderAndThreads() {
        Draft d = Replies.reply(message("See you there\nJane", null), "me@example.com", false);

        assertEquals("Jane <jane@example.com>", d.to());
        assertEquals("", d.cc());
        assertEquals("Re: Lunch on Friday?", d.subject());
        assertEquals("<m2@example.com>", d.inReplyTo());
        assertEquals("<m1@example.com> <m2@example.com>", d.references());
        assertTrue(d.body().contains("> See you there\n> Jane\n"));
        assertTrue(d.attachments().isEmpty());
    }

    @Test
    void replyAllCopiesEveryoneButYouAndTheSender() {
        Draft d = Replies.reply(message("x", null), "Me@Example.com", true);

        assertEquals("Bob <bob@example.com>, carol@example.com", d.cc());
    }

    @Test
    void forwardKeepsAttachmentsAndHeaders() {
        Draft d = Replies.forward(message("Menu attached", null));

        assertEquals("", d.to());
        assertEquals("Fwd: Lunch on Friday?", d.subject());
        assertEquals(1, d.attachments().size());
        assertTrue(d.body().contains("From: Jane <jane@example.com>"));
        assertTrue(d.body().endsWith("Menu attached"));
    }

    @Test
    void subjectsDontStackPrefixes() {
        assertEquals("Re: hi", Replies.reSubject("Re: hi"));
        assertEquals("AW: hi", Replies.reSubject("AW: hi"));
        assertEquals("Fwd: hi", Replies.fwdSubject("Fwd: hi"));
        assertEquals("Re: ", Replies.reSubject(null));
    }

    @Test
    void htmlOnlyMailIsQuotedAsText() {
        Draft d = Replies.reply(message(null, "<p>Hello <b>there</b></p><p>Line two<br>Line three</p>"),
                "me@example.com", false);

        assertTrue(d.body().contains("> Hello there\n> Line two\n> Line three\n"));
    }
}
