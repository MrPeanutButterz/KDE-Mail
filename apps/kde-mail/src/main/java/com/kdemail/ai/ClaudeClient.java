package com.kdemail.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Calls the Claude Messages API ({@code POST /v1/messages}) with one user turn and returns
 * the text of the answer. The API key is read for every call, so a new key in Settings
 * works at once.
 */
public final class ClaudeClient implements TextModel {

    private static final URI ENDPOINT = URI.create("https://api.anthropic.com/v1/messages");
    private static final String VERSION = "2023-06-01";

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Supplier<String> apiKey;

    public ClaudeClient(Supplier<String> apiKey) {
        this.apiKey = apiKey;
    }

    @Override
    public String complete(String model, String system, String user, int maxTokens) throws AiException {
        String key = apiKey.get();
        if (key == null || key.isBlank()) {
            throw new AiException("No Claude API key yet. Add one in Settings → AI.");
        }
        String body = "{\"model\":" + Json.quote(model)
                + ",\"max_tokens\":" + maxTokens
                + ",\"system\":" + Json.quote(system)
                + ",\"messages\":[{\"role\":\"user\",\"content\":" + Json.quote(user) + "}]}";
        HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(Duration.ofSeconds(90))
                .header("x-api-key", key.strip())
                .header("anthropic-version", VERSION)
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new AiException("Couldn't reach Claude: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiException("Cancelled", e);
        }
        return text(response.statusCode(), response.body());
    }

    /** The answer's text, or an understandable error for a failed call. */
    static String text(int status, String body) throws AiException {
        Object parsed;
        try {
            parsed = Json.parse(body);
        } catch (IllegalArgumentException e) {
            throw new AiException("Claude sent an answer KDE Mail couldn't read (HTTP " + status + ")");
        }
        if (status != 200) {
            throw new AiException(explain(status, errorMessage(parsed)));
        }
        if (parsed instanceof Map<?, ?> map && map.get("content") instanceof List<?> blocks) {
            StringBuilder out = new StringBuilder();
            for (Object block : blocks) {
                if (block instanceof Map<?, ?> b && "text".equals(b.get("type")) && b.get("text") instanceof String t) {
                    out.append(t);
                }
            }
            if (!out.isEmpty()) {
                return out.toString().strip();
            }
        }
        throw new AiException("Claude's answer was empty");
    }

    private static String errorMessage(Object parsed) {
        if (parsed instanceof Map<?, ?> map && map.get("error") instanceof Map<?, ?> error
                && error.get("message") instanceof String message) {
            return message;
        }
        return null;
    }

    private static String explain(int status, String message) {
        String detail = message == null ? "" : " (" + message + ")";
        return switch (status) {
            case 401 -> "Claude didn't accept the API key. Check it in Settings → AI." + detail;
            case 403 -> "This API key isn't allowed to do that." + detail;
            case 429 -> "Too many requests or no credit left on the Claude account. Try again later." + detail;
            case 500, 502, 503, 529 -> "Claude is busy or down right now. Try again in a moment." + detail;
            default -> "Claude said no (HTTP " + status + ")" + detail;
        };
    }
}
