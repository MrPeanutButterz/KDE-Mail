package com.kdemail.app;

import com.kdemail.mail.ParsedMessage;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

import java.util.Base64;
import java.util.Locale;

/**
 * Turns an email's HTML into a page that is safe to show.
 *
 * <ol>
 *   <li>jsoup's cleaner keeps only an allow-list of tags and attributes: no script, iframe,
 *       object, form, link, meta or base; no event handlers ({@code onclick} and friends);
 *       links only http, https and mailto.</li>
 *   <li>Inline styles that could load something ({@code url(...)}, {@code @import},
 *       {@code expression}) are dropped.</li>
 *   <li>Images embedded in the message ({@code cid:}) become data URIs, so they show
 *       without any network access.</li>
 *   <li>Remote images are removed unless the user allowed them, so senders can't tell
 *       when you opened their mail.</li>
 *   <li>The page carries a Content-Security-Policy that blocks everything else, as a
 *       second line of defence behind the cleaner. The WebView also runs with JavaScript off.</li>
 * </ol>
 */
public final class HtmlSanitizer {

    /** The safe page, and how many remote images were held back. */
    public record Result(String page, int blockedImages) {
    }

    private static final Safelist SAFELIST = Safelist.relaxed()
            .addTags("font", "center", "hr", "s", "strike", "big")
            .addAttributes(":all", "style", "align", "dir", "title")
            .addAttributes("table", "width", "height", "border", "cellpadding", "cellspacing", "bgcolor")
            .addAttributes("tr", "bgcolor", "valign")
            .addAttributes("td", "width", "height", "bgcolor", "valign", "colspan", "rowspan")
            .addAttributes("th", "width", "height", "bgcolor", "valign", "colspan", "rowspan")
            .addAttributes("font", "color", "face", "size")
            .addAttributes("img", "width", "height", "border")
            .addProtocols("img", "src", "http", "https", "cid", "data")
            .removeProtocols("a", "href", "ftp")
            .preserveRelativeLinks(false);

    private static final String STYLE = """
            html { -webkit-text-size-adjust: 100%; }
            body { margin: 0; padding: 0 4px 32px 0; color: #1f2328; background: #ffffff;
                   font: 14px/1.55 "Inter", -apple-system, "Segoe UI", Roboto, sans-serif;
                   word-wrap: break-word; overflow-wrap: anywhere; }
            img { max-width: 100%; height: auto; }
            table { max-width: 100%; }
            a { color: #5e6ad2; }
            pre.plain { white-space: pre-wrap; font: inherit; margin: 0; }
            blockquote { margin: 0 0 0 2px; padding-left: 12px; border-left: 3px solid #e6e7eb; color: #6b707a; }
            """;

    private HtmlSanitizer() {
    }

    public static Result render(ParsedMessage message, boolean allowRemoteImages) {
        String body;
        int blocked = 0;
        if (message.html() != null && !message.html().isBlank()) {
            Document clean = new Cleaner(SAFELIST).clean(Jsoup.parse(message.html()));
            stripDangerousStyles(clean);
            blocked = rewriteImages(clean, message, allowRemoteImages);
            body = clean.body().html();
        } else {
            String text = message.text() == null ? "" : message.text();
            body = "<pre class=\"plain\">" + Entities.escape(text) + "</pre>";
        }
        return new Result(page(body, allowRemoteImages), blocked);
    }

    private static void stripDangerousStyles(Document doc) {
        for (Element el : doc.select("[style]")) {
            String style = el.attr("style").toLowerCase(Locale.ROOT);
            if (style.contains("url(") || style.contains("@import") || style.contains("expression")
                    || style.contains("javascript:") || style.contains("behavior")) {
                el.removeAttr("style");
            }
        }
    }

    private static int rewriteImages(Document doc, ParsedMessage message, boolean allowRemote) {
        int blocked = 0;
        for (Element img : doc.select("img")) {
            String src = img.attr("src").trim();
            String lower = src.toLowerCase(Locale.ROOT);
            if (lower.startsWith("cid:")) {
                ParsedMessage.InlineImage image = message.inlineImages().get(src.substring(4));
                if (image == null || !isRasterImage(image.mimeType())) {
                    img.remove();
                } else {
                    img.attr("src", "data:" + image.mimeType() + ";base64,"
                            + Base64.getEncoder().encodeToString(image.data()));
                }
            } else if (lower.startsWith("data:")) {
                if (!isRasterImage(lower.substring(5))) {
                    img.remove(); // e.g. SVG, which can carry scripts
                }
            } else if (lower.startsWith("http:") || lower.startsWith("https:")) {
                if (!allowRemote) {
                    img.removeAttr("src");
                    blocked++;
                }
            } else {
                img.remove();
            }
        }
        return blocked;
    }

    private static boolean isRasterImage(String mimeOrDataUri) {
        String m = mimeOrDataUri.toLowerCase(Locale.ROOT);
        return m.startsWith("image/png") || m.startsWith("image/jpeg") || m.startsWith("image/jpg")
                || m.startsWith("image/gif") || m.startsWith("image/webp") || m.startsWith("image/bmp");
    }

    private static String page(String body, boolean allowRemoteImages) {
        String imgSrc = allowRemoteImages ? "data: https: http:" : "data:";
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src "
                + imgSrc + "; style-src 'unsafe-inline'; font-src data:\">"
                + "<style>" + STYLE + "</style></head><body>" + body + "</body></html>";
    }
}
