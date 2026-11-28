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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns an email's HTML into a page that is safe to show, while keeping its layout.
 *
 * <ol>
 *   <li>jsoup's cleaner keeps only an allow-list of tags and attributes: no script, iframe,
 *       object, form, link, meta or base; no event handlers ({@code onclick} and friends);
 *       links only http, https and mailto.</li>
 *   <li>The mail's own CSS (its {@code <style>} blocks, {@code class} attributes and inline
 *       styles) is kept, because newsletters depend on it, but cleaned: no {@code @import},
 *       {@code expression()}, {@code behavior} or {@code -moz-binding}, and every
 *       {@code url(...)} goes through the same rules as images.</li>
 *   <li>Images embedded in the message ({@code cid:}) become data URIs, so they show
 *       without any network access.</li>
 *   <li>Remote images, including CSS backgrounds, are removed unless the user allowed them,
 *       so senders can't tell when you opened their mail.</li>
 *   <li>The page carries a Content-Security-Policy that blocks everything else, as a
 *       second line of defence behind the cleaner. The WebView also runs with JavaScript off.</li>
 * </ol>
 */
public final class HtmlSanitizer {

    /** The safe page, and how many remote images (including CSS backgrounds) were held back. */
    public record Result(String page, int blockedImages) {
    }

    private static final Safelist SAFELIST = Safelist.relaxed()
            .addTags("font", "center", "hr", "s", "strike", "big")
            .addAttributes(":all", "style", "class", "id", "align", "dir", "title", "role", "width", "height")
            .addAttributes("table", "border", "cellpadding", "cellspacing", "bgcolor", "background")
            .addAttributes("tr", "bgcolor", "valign")
            .addAttributes("td", "bgcolor", "valign", "colspan", "rowspan", "background", "nowrap")
            .addAttributes("th", "bgcolor", "valign", "colspan", "rowspan", "background", "nowrap")
            .addAttributes("font", "color", "face", "size")
            .addAttributes("img", "border")
            .addProtocols("img", "src", "http", "https", "cid", "data")
            .addProtocols("table", "background", "http", "https", "cid", "data")
            .addProtocols("td", "background", "http", "https", "cid", "data")
            .addProtocols("th", "background", "http", "https", "cid", "data")
            .removeProtocols("a", "href", "ftp")
            .preserveRelativeLinks(false);

    /** Our defaults only: the mail's own CSS comes after this and wins. */
    private static final String BASE_STYLE = """
            html { -webkit-text-size-adjust: 100%; }
            body { margin: 0; padding: 0 4px 32px 0;
                   font-family: "Inter", -apple-system, "Segoe UI", Roboto, Arial, sans-serif;
                   font-size: 14px; word-wrap: break-word; }
            img { max-width: 100%; }
            pre.plain { white-space: pre-wrap; font: inherit; line-height: 1.5; margin: 0; }
            """;

    /** Dark mode, plain text: our own colours. */
    private static final String DARK_TEXT_STYLE = "html, body { background: #17181b; color: #e6e7ea; } a { color: #9aa2f0; }\n";

    /**
     * Dark mode, HTML mail: invert the whole page, then invert images (and anything with an
     * inline background image) back. #e8e7e4 inverts to the reader's #17181b.
     */
    private static final String DARK_SHEET_STYLE = """
            html { background: #e8e7e4; color: #000000;
                   -webkit-filter: invert(1) hue-rotate(180deg); filter: invert(1) hue-rotate(180deg); }
            img, video, picture, [background], [style*="url("] {
                   -webkit-filter: invert(1) hue-rotate(180deg); filter: invert(1) hue-rotate(180deg); }
            """;

    private static final Pattern CSS_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern CSS_IMPORT = Pattern.compile("(?i)@import[^;]*;?");
    private static final Pattern CSS_DANGER = Pattern.compile(
            "(?i)expression\\s*\\(|behavior\\s*:|-moz-binding|javascript:|vbscript:");
    private static final Pattern CSS_URL = Pattern.compile("(?i)url\\(\\s*(['\"]?)(.*?)\\1\\s*\\)");
    private static final Pattern SAFE_COLOR = Pattern.compile("#?[0-9a-zA-Z]{1,20}");

    private HtmlSanitizer() {
    }

    public static Result render(ParsedMessage message, boolean allowRemoteImages) {
        return render(message, allowRemoteImages, false);
    }

    /**
     * @param dark the app is in dark mode: plain-text mail gets our dark colours; HTML mail is
     *             "smart inverted" (colours flipped, photos and logos flipped back), the way
     *             Outlook and Gmail darken newsletters that weren't designed for it
     */
    public static Result render(ParsedMessage message, boolean allowRemoteImages, boolean dark) {
        if (message.html() == null || message.html().isBlank()) {
            String text = message.text() == null ? "" : message.text();
            return new Result(page(dark ? DARK_TEXT_STYLE : "", "",
                    "<pre class=\"plain\">" + Entities.escape(text) + "</pre>", allowRemoteImages), 0);
        }

        Rewriter rw = new Rewriter(message, allowRemoteImages);
        Document dirty = Jsoup.parse(message.html());

        // The mail's own stylesheets (usually in <head>, which the cleaner drops).
        StringBuilder css = new StringBuilder();
        for (Element style : dirty.select("style")) {
            css.append(rw.css(style.data())).append('\n');
        }
        // Background and colours set on <body> itself.
        String bodyAttrs = bodyAttributes(dirty.body(), rw);

        Document clean = new Cleaner(SAFELIST).clean(dirty);
        for (Element el : clean.select("[style]")) {
            String cleaned = rw.css(el.attr("style")).strip();
            if (cleaned.isEmpty()) {
                el.removeAttr("style");
            } else {
                el.attr("style", cleaned);
            }
        }
        for (Element el : clean.select("[background]")) {
            String url = rw.url(el.attr("background"));
            if (url == null) {
                el.removeAttr("background");
            } else {
                el.attr("background", url);
            }
        }
        for (Element img : clean.select("img")) {
            String url = rw.url(img.attr("src"));
            if (url == null) {
                img.removeAttr("src");
            } else {
                img.attr("src", url);
            }
        }
        String sheet = dark ? DARK_SHEET_STYLE : "";
        return new Result(page(sheet + css, bodyAttrs, clean.body().html(), allowRemoteImages), rw.blocked);
    }

    private static String bodyAttributes(Element body, Rewriter rw) {
        StringBuilder sb = new StringBuilder();
        String bg = body.attr("bgcolor").trim();
        if (SAFE_COLOR.matcher(bg).matches()) {
            sb.append(" bgcolor=\"").append(bg).append('"');
        }
        String style = rw.css(body.attr("style")).strip();
        if (!style.isEmpty()) {
            sb.append(" style=\"").append(attrEscape(style)).append('"');
        }
        return sb.toString();
    }

    /** Applies the image rules to one URL and counts what it blocks. */
    private static final class Rewriter {
        private final ParsedMessage message;
        private final boolean allowRemote;
        int blocked;

        Rewriter(ParsedMessage message, boolean allowRemote) {
            this.message = message;
            this.allowRemote = allowRemote;
        }

        /** The URL to use, or null when it must go (remote and not allowed, unknown scheme, SVG, missing cid). */
        String url(String raw) {
            String src = raw == null ? "" : raw.trim();
            String lower = src.toLowerCase(Locale.ROOT);
            if (lower.startsWith("cid:")) {
                ParsedMessage.InlineImage image = message.inlineImages().get(src.substring(4));
                return image == null || !isRasterImage(image.mimeType()) ? null
                        : "data:" + image.mimeType() + ";base64," + Base64.getEncoder().encodeToString(image.data());
            }
            if (lower.startsWith("data:")) {
                return isRasterImage(lower.substring(5)) ? src : null; // no SVG: it can carry scripts
            }
            if (lower.startsWith("http:") || lower.startsWith("https:")) {
                if (allowRemote) {
                    return src;
                }
                blocked++;
                return null;
            }
            return null;
        }

        /** Cleans a stylesheet or a style attribute. */
        String css(String raw) {
            if (raw == null || raw.isBlank()) {
                return "";
            }
            String s = CSS_COMMENT.matcher(raw).replaceAll("");
            s = s.replace("<", ""); // nothing may close our <style> element
            s = s.replace("\\", ""); // no CSS escapes hiding "expression" or "url"
            s = CSS_IMPORT.matcher(s).replaceAll("");
            s = CSS_DANGER.matcher(s).replaceAll("blocked:");
            Matcher m = CSS_URL.matcher(s);
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                String url = url(m.group(2));
                m.appendReplacement(out, Matcher.quoteReplacement(
                        url == null ? "none" : "url('" + url.replace("'", "%27").replace("\"", "%22") + "')"));
            }
            m.appendTail(out);
            return out.toString();
        }
    }

    private static boolean isRasterImage(String mimeOrDataUri) {
        String m = mimeOrDataUri.toLowerCase(Locale.ROOT);
        return m.startsWith("image/png") || m.startsWith("image/jpeg") || m.startsWith("image/jpg")
                || m.startsWith("image/gif") || m.startsWith("image/webp") || m.startsWith("image/bmp");
    }

    private static String attrEscape(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String page(String mailCss, String bodyAttrs, String body, boolean allowRemoteImages) {
        String imgSrc = allowRemoteImages ? "data: https: http:" : "data:";
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src "
                + imgSrc + "; style-src 'unsafe-inline'; font-src data:\">"
                + "<style>" + BASE_STYLE + "</style>"
                + (mailCss.isBlank() ? "" : "<style>" + mailCss + "</style>")
                + "</head><body" + bodyAttrs + ">" + body + "</body></html>";
    }
}
