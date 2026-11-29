package com.kdemail.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommandMenuTest {

    private static final Runnable NOTHING = () -> { };
    private static final List<CommandMenu.Command> ALL = List.of(
            new CommandMenu.Command("Message", "Reply", "R", "answer", NOTHING),
            new CommandMenu.Command("Message", "Reply all", "A", NOTHING),
            new CommandMenu.Command("Message", "Archive", "E", NOTHING),
            new CommandMenu.Command("Message", "Move to folder…", "V", NOTHING),
            new CommandMenu.Command("Go to", "Inbox", null, "folder INBOX", NOTHING),
            new CommandMenu.Command("Go to", "Sent", null, "folder INBOX.Sent", NOTHING),
            new CommandMenu.Command("App", "Switch to dark theme", null, NOTHING));

    private static List<String> titles(String query) {
        return CommandMenu.filter(ALL, query).stream().map(CommandMenu.Command::title).toList();
    }

    @Test
    void emptyQueryShowsEverythingInOrder() {
        assertEquals(ALL.size(), titles("  ").size());
        assertEquals("Reply", titles("").get(0));
    }

    @Test
    void everyWordMustMatchAndCaseDoesNotMatter() {
        assertEquals(List.of("Reply all"), titles("REP all"));
        assertEquals(List.of("Reply"), titles("answer"));
        assertEquals(List.of("Inbox", "Sent"), titles("go to"));
    }

    @Test
    void titlesStartingWithTheQueryComeFirst() {
        // "s" is in many titles; Sent and Switch start with it.
        List<String> hits = titles("s");
        assertEquals(List.of("Sent", "Switch to dark theme"), hits.subList(0, 2));
        assertEquals(List.of("Move to folder…"), titles("folder…"));
    }
}
