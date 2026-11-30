package com.kdemail.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonTest {

    @Test
    void quoteEscapesWhatJsonNeeds() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001\"", Json.quote("a\"b\\c\nd\u0001"));
        assertEquals("héllo ✓", Json.parse(Json.quote("héllo ✓")));
    }

    @Test
    void parsesAClaudeAnswer() {
        Object parsed = Json.parse("""
                {"id":"msg_1","content":[{"type":"text","text":"Hoi\\nJan \\u00e9"}],
                 "usage":{"input_tokens":12,"output_tokens":3},"stop":null,"ok":true}""");
        Map<?, ?> map = (Map<?, ?>) parsed;
        List<?> content = (List<?>) map.get("content");
        assertEquals("Hoi\nJan é", ((Map<?, ?>) content.get(0)).get("text"));
        assertEquals(12.0, ((Map<?, ?>) map.get("usage")).get("input_tokens"));
        assertTrue(map.containsKey("stop"));
        assertEquals(true, map.get("ok"));
    }

    @Test
    void rejectsBrokenJson() {
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[1,2] x"));
    }

    @Test
    void claudeErrorsBecomeReadableMessages() {
        AiException e = assertThrows(AiException.class, () -> ClaudeClient.text(401,
                "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}"));
        assertTrue(e.getMessage().contains("API key"));
        assertTrue(e.getMessage().contains("invalid x-api-key"));
    }

    @Test
    void textBlocksAreJoined() throws Exception {
        assertEquals("Hello there", ClaudeClient.text(200,
                "{\"content\":[{\"type\":\"text\",\"text\":\"Hello \"},{\"type\":\"text\",\"text\":\"there\"}]}"));
    }
}
