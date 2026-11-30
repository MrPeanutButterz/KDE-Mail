package com.kdemail.app;

import com.kdemail.mail.AuthResults;
import com.kdemail.mail.ParsedMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlSanitizerTest {

    private static ParsedMessage html(String html, Map<String, ParsedMessage.InlineImage> inline) {
        return new ParsedMessage(html, null, List.of(), inline, AuthResults.NONE);
    }

    private static String body(HtmlSanitizer.Result r) {
        return r.page().substring(r.page().indexOf("<body>"));
    }

    @Test
    void removesScriptsHandlersAndDangerousLinks() {
        HtmlSanitizer.Result r = HtmlSanitizer.render(html(
                "<script>alert(1)</script><p onclick=\"steal()\">Hi</p>"
                        + "<a href=\"javascript:steal()\">x</a><iframe src=\"https://evil\"></iframe>"
                        + "<form action=\"https://evil\"><input name=p></form><a href=\"https://ok.example\">ok</a>",
                Map.of()), false);
        String b = body(r);

        assertFalse(b.contains("script"));
        assertFalse(b.contains("onclick"));
        assertFalse(b.contains("javascript:"));
        assertFalse(b.contains("iframe"));
        assertFalse(b.contains("form"));
        assertTrue(b.contains("href=\"https://ok.example\""));
    }

    @Test
    void blocksRemoteImagesUntilAllowed() {
        ParsedMessage m = html("<p>Hi<img src=\"https://tracker.example/p.gif\" width=1 height=1></p>", Map.of());

        HtmlSanitizer.Result blocked = HtmlSanitizer.render(m, false);
        HtmlSanitizer.Result allowed = HtmlSanitizer.render(m, true);

        assertEquals(1, blocked.blockedImages());
        assertFalse(body(blocked).contains("tracker.example"));
        assertEquals(0, allowed.blockedImages());
        assertTrue(body(allowed).contains("https://tracker.example/p.gif"));
    }

    @Test
    void embedsCidImagesAsDataUris() {
        ParsedMessage m = html("<img src=\"cid:logo@shop\">",
                Map.of("logo@shop", new ParsedMessage.InlineImage("image/png", new byte[]{1, 2, 3})));

        HtmlSanitizer.Result r = HtmlSanitizer.render(m, false);

        assertTrue(body(r).contains("src=\"data:image/png;base64,AQID\""));
        assertEquals(0, r.blockedImages());
    }

    @Test
    void dropsStylesThatLoadThingsAndSvgImages() {
        HtmlSanitizer.Result r = HtmlSanitizer.render(html(
                "<div style=\"background:url(https://tracker.example/bg)\">a</div>"
                        + "<div style=\"color:red\">b</div>"
                        + "<img src=\"data:image/svg+xml;base64,PHN2Zz4=\">", Map.of()), false);
        String b = body(r);

        assertFalse(b.contains("tracker.example"));
        assertTrue(b.contains("color:red"));
        assertFalse(b.contains("svg"));
    }

    @Test
    void keepsTheMailsOwnStylesheetAndClassesButCleansThem() {
        HtmlSanitizer.Result r = HtmlSanitizer.render(html(
                "<html><head><style>@import url(https://evil.example/x.css);"
                        + ".box { border: 1px solid #ccc; padding: 16px; }"
                        + ".hero { background-image: url('https://cdn.example/hero.jpg'); }"
                        + ".x { width: expression(alert(1)); }</style></head>"
                        + "<body><div class=\"box\">Hi</div><td class=\"hero\"></td></body></html>",
                Map.of()), false);

        assertTrue(r.page().contains(".box { border: 1px solid #ccc; padding: 16px; }"));
        assertTrue(r.page().contains("class=\"box\""));
        assertFalse(r.page().contains("evil.example"));
        assertFalse(r.page().contains("cdn.example"));
        assertFalse(r.page().contains("expression"));
        assertEquals(1, r.blockedImages());
    }

    @Test
    void backgroundImagesShowOnceImagesAreAllowed() {
        ParsedMessage m = html("<table background=\"https://cdn.example/bg.jpg\"><tr>"
                + "<td style=\"background:url(https://cdn.example/hero.jpg) no-repeat\">x</td></tr></table>", Map.of());

        HtmlSanitizer.Result blocked = HtmlSanitizer.render(m, false);
        HtmlSanitizer.Result allowed = HtmlSanitizer.render(m, true);

        assertEquals(2, blocked.blockedImages());
        assertFalse(body(blocked).contains("cdn.example"));
        assertTrue(body(allowed).contains("https://cdn.example/bg.jpg"));
        assertTrue(body(allowed).contains("url('https://cdn.example/hero.jpg') no-repeat"));
    }

    @Test
    void keepsTheBodyBackground() {
        HtmlSanitizer.Result r = HtmlSanitizer.render(html(
                "<body bgcolor=\"#f4f4f4\" style=\"margin:0\"><p>x</p></body>", Map.of()), false);

        assertTrue(r.page().contains("<body bgcolor=\"#f4f4f4\" style=\"margin:0\">"));
    }

    @Test
    void darkModeInvertsHtmlButNotImagesAndDarkensPlainText() {
        String html = HtmlSanitizer.render(html("<p>x</p>", Map.of()), false, true).page();
        String text = HtmlSanitizer.render(
                new ParsedMessage(null, "hi", List.of(), Map.of(), AuthResults.NONE), false, true).page();

        assertTrue(html.contains("html { background: #e8e7e4;"));
        assertTrue(html.contains("img, video, picture, [background], [style*=\"url(\"]"));
        assertTrue(text.contains("background: #17181b"));
    }

    @Test
    void plainTextIsEscaped() {
        ParsedMessage m = new ParsedMessage(null, "<b>not bold</b> & more", List.of(), Map.of(), AuthResults.NONE);

        String b = body(HtmlSanitizer.render(m, false));

        assertTrue(b.contains("&lt;b&gt;not bold&lt;/b&gt; &amp; more"));
    }

    @Test
    void pageCarriesAStrictContentSecurityPolicy() {
        String page = HtmlSanitizer.render(html("<p>x</p>", Map.of()), false).page();

        assertTrue(page.contains("default-src 'none'; img-src data:;"));
    }
}
