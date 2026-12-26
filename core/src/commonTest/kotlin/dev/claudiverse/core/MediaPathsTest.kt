package dev.claudiverse.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class MediaPathsTest {
    private fun paths(text: String, vararg expected: String) = assertEquals(expected.toList(), mediaPaths(text), text)

    @Test
    fun asSeatsWriteThem() {
        paths("Clip recorded:\n\n**`~/Documents/lorem/clips/ipsum-v2-480p.webm`**: 854×480, 3.1 MB", "~/Documents/lorem/clips/ipsum-v2-480p.webm")
        paths("| Lorem | `lorem-1080p60.mp4` (26 s) | `lorem-480p.webm` |", "lorem-1080p60.mp4", "lorem-480p.webm")
        paths("It is at `~/Documents/Screen Recording 2026-12-23 at 14.46.36.webm`.", "~/Documents/Screen Recording 2026-12-23 at 14.46.36.webm")
        paths("Saved /tmp/out/video.webm, then done.", "/tmp/out/video.webm")
        paths("See [the clip](docs/clip.webm) and (a/b.WEBM).", "docs/clip.webm", "a/b.WEBM")
        paths("Lagret i `~/Skjermbilder/blåbær.webm`", "~/Skjermbilder/blåbær.webm")
    }

    @Test
    fun eachOnceInOrder() = paths("`b/2.webm`, `a/1.webm` and again b/2.webm", "b/2.webm", "a/1.webm")

    @Test
    fun whatIsNoFileToOpen() {
        paths("https://example.com/a/clip.webm and `https://example.com/clip.mp4`")
        paths("Converted the mp4 to .webm; `.webm` is smaller, and a/.mp4 is nothing")
        paths("Run `ffmpeg -i a/in.mp4 out/clip.webm` or `/usr/bin/ffmpeg -i x.mp4 y.webm`")
        paths("`clips/*.webm`, `#EXT-X-MAP:URI=\"init.mp4\"`, `{a,b}.webm`")
        paths("```\ncp /tmp/a.webm /tmp/b.webm\n```")
        paths("A bare clip.webm in a sentence, manifest.webmanifest and x/y.mp4/z")
    }

    @Test
    fun anUnpairedBacktickHidesNothing() = paths("it`s at /tmp/a.webm", "/tmp/a.webm")

    /**
     * Found in review: this runs while the screen is drawn, and a long run
     * without a space (base64, minified JSON) cost its length squared. Forty
     * seconds for this text then, milliseconds now.
     */
    @Test
    fun aLongRunWithoutSpacesTakesNoTime() {
        val run = "aZ09+/".repeat(35_000)
        val took = measureTime {
            paths("`a/1.webm` $run b/2.webm", "a/1.webm", "b/2.webm")
            paths("x/.webm$run")
            paths("`$run` and `a b/$run.webm x`")
        }
        assertTrue(took < 3.seconds, "$took")
    }
}
