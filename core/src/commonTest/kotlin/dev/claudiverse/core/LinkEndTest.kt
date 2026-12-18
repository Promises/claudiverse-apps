package dev.claudiverse.core

import kotlin.test.assertEquals
import kotlin.test.Test

class LinkEndTest {

    private fun link(line: String): String {
        val start = line.indexOf("http")
        return line.substring(start, linkEnd(line, start))
    }

    @Test
    fun aBareLinkRunsToTheEnd() {
        assertEquals("https://github.com/example/claudiverse-apps/releases/tag/build-386b120d",
            link("https://github.com/example/claudiverse-apps/releases/tag/build-386b120d"))
    }

    @Test
    fun sentencePunctuationIsNotPartOfTheLink() {
        assertEquals("https://x.y/a", link("See https://x.y/a."))
        assertEquals("https://x.y/a", link("At https://x.y/a, then"))
        assertEquals("https://x.y/a", link("Open https://x.y/a!"))
    }

    @Test
    fun aClosingBracketTheLinkDidNotOpenIsLeftOut() {
        assertEquals("https://x.y/a", link("(see https://x.y/a)"))
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", link("https://en.wikipedia.org/wiki/Foo_(bar)"))
    }

    @Test
    fun theLinkStopsAtWhitespaceAndQuotes() {
        assertEquals("https://x.y/a", link("https://x.y/a and more"))
        assertEquals("https://x.y/a", link("\"https://x.y/a\""))
    }

    /** A link in bold or italics: the closing markers are not part of it (they were, and the link opened a wrong page). */
    @Test
    fun emphasisAroundALinkIsNotPartOfIt() {
        assertEquals("https://www.npmjs.com/login?next=/login/cli/8605-ipsum",
            link("**https://www.npmjs.com/login?next=/login/cli/8605-ipsum**"))
        assertEquals("https://x.y/a", link("*https://x.y/a*"))
        assertEquals("https://x.y/a", link("**see https://x.y/a**"), "bold that opened before the link")
        assertEquals("https://x.y/a", link("**https://x.y/a**."))
        assertEquals("https://x.y/a", link("**https://x.y/a.**"))
        assertEquals("https://x.y/a", link("_https://x.y/a_"))
        assertEquals("https://x.y/a", link("~~https://x.y/a~~"))
    }

    /** `_` and `~` belong to some URLs: kept unless the same run opened just before the link. */
    @Test
    fun underscoresAndTildesInAUrlStay() {
        assertEquals("https://x.y/~lorem/a_", link("https://x.y/~lorem/a_"))
        assertEquals("https://x.y/a~", link("see https://x.y/a~ now"))
        assertEquals("https://x.y/a_b_", link("_https://x.y/a_b__"), "only the opening run is taken off")
    }
}
