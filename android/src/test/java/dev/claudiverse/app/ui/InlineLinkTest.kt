package dev.claudiverse.app.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

/** The operator's screenshot: a bold bare link must open the link alone and show bold, not "**". */
class InlineLinkTest {

    private val styles = InlineStyles(SpanStyle(), TextLinkStyles())

    @Test
    fun aBoldLinkIsBoldAndEndsBeforeTheAsterisks() {
        val url = "https://www.npmjs.com/login?next=/settings/tokens"
        val s = inline("Sign in: **$url** then copy the token", styles)
        assertEquals("Sign in: $url then copy the token", s.text)
        val link = s.getLinkAnnotations(0, s.length).single()
        assertEquals(url, (link.item as LinkAnnotation.Url).url)
        val boldRange = s.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals(url, s.text.substring(boldRange.start, boldRange.end))
    }

    @Test
    fun aBareLinkStillStopsBeforeTrailingPunctuationAndEmphasis() {
        val s = inline("see https://example.com/a*, ok", styles)
        val link = s.getLinkAnnotations(0, s.length).single()
        assertEquals("https://example.com/a", (link.item as LinkAnnotation.Url).url)
    }
}
