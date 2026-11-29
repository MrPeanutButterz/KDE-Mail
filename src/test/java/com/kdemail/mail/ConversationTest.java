package com.kdemail.mail;

import com.kdemail.store.FolderState;
import com.kdemail.store.MailRepository;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConversationTest {

    @Test
    void idsAndParentComeFromTheHeaders() {
        assertEquals(List.of("<a@x>", "<b@x>"), Conversation.ids("<a@x> <b@x>"));
        assertEquals("<b@x>", Conversation.parent("  <a@x>\n<b@x>  "));
        assertEquals("<a@x>", Conversation.normalize("In-Reply-To: <A@x>"));
    }

    @Test
    void aReplyPullsInTheParentAndTheChildren() {
        OffsetDateTime t = OffsetDateTime.of(2026, 11, 7, 12, 0, 0, 0, ZoneOffset.UTC);
        ThreadMessage first = msg(1, "INBOX", 1, "<a@x>", null, t);
        ThreadMessage sent = msg(2, "Sent", 1, "<b@x>", "<a@x>", t.plusHours(1));
        ThreadMessage reply = msg(1, "INBOX", 2, "<c@x>", "<b@x>", t.plusHours(2));
        List<ThreadMessage> all = List.of(first, sent, reply);

        List<ThreadMessage> thread = Conversation.collect(List.of("<a@x>"), ids -> related(all, ids));

        assertEquals(List.of(reply, sent, first), thread);
    }

    @Test
    void storedRepliesAreFoundAcrossFolders() throws Exception {
        try (MailRepository repo = MailRepository.open("jdbc:h2:mem:conv" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1")) {
            FolderState inbox = repo.ensureFolder("me@example.com", "INBOX");
            FolderState sent = repo.ensureFolder("me@example.com", "Sent");
            OffsetDateTime t = OffsetDateTime.of(2026, 11, 7, 12, 0, 0, 0, ZoneOffset.UTC);
            repo.applySync(inbox.id(), 1, false, List.of(
                    header(1, "<a@x>", null, "Elise <elise@example.com>", t),
                    header(2, "<c@x>", "<b@x>", "Elise <elise@example.com>", t.plusHours(2))), 1);
            repo.applySync(sent.id(), 1, false, List.of(
                    header(1, "<b@x>", "<a@x>", "Me <me@example.com>", t.plusHours(1))), 0);

            List<ThreadMessage> thread = repo.conversation("me@example.com", inbox.id(), 2, "<c@x>", "<a@x> <b@x>");

            assertEquals(List.of("<c@x>", "<b@x>", "<a@x>"),
                    thread.stream().map(m -> m.messageId().toLowerCase()).toList());
            assertEquals(List.of("INBOX", "Sent", "INBOX"),
                    thread.stream().map(ThreadMessage::folderName).toList());
        }
    }

    private static List<ThreadMessage> related(List<ThreadMessage> all, java.util.Set<String> ids) {
        return all.stream()
                .filter(m -> ids.contains(Conversation.normalize(m.messageId()))
                        || ids.contains(Conversation.normalize(m.inReplyTo())))
                .toList();
    }

    private static ThreadMessage msg(long folderId, String folder, long uid, String id, String parent,
                                     OffsetDateTime sent) {
        return new ThreadMessage(folderId, folder, 1, uid, id, parent, "Sender", "Hi", sent);
    }

    private static MessageHeader header(long uid, String id, String parent, String from, OffsetDateTime sent) {
        return new MessageHeader(uid, id, "Hi", from, "me@example.com", sent, 100,
                false, false, false, false, parent);
    }
}
