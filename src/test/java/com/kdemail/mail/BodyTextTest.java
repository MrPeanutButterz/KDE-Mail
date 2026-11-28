package com.kdemail.mail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class BodyTextTest {

    @Test
    void stripsScriptsStylesAndTags() {
        String html = "<html><head><style>p{color:red}</style></head><body>"
                + "<script>alert('x')</script><p>Hello <b>Charlie</b></p><p>Bye</p></body></html>";

        String text = BodyText.htmlToText(html);

        assertEquals("Hello Charlie\nBye", text);
        assertFalse(text.contains("alert"));
        assertFalse(text.contains("color"));
    }

    @Test
    void keepsLineBreaksAndDecodesEntities() {
        assertEquals("Fish & chips\n€5 <cheap>",
                BodyText.htmlToText("Fish &amp; chips<br>&#8364;5&nbsp;&lt;cheap&gt;"));
    }

    @Test
    void collapsesBlankLines() {
        assertEquals("a\n\nb", BodyText.htmlToText("<div>a</div><div></div><div></div><div>b</div>"));
    }
}
