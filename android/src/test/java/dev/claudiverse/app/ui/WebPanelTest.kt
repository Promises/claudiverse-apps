package dev.claudiverse.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebPanelTest {
    @Test
    fun theStatsPageIsOnTheApisHost() {
        assertEquals("http://ipsum.example:4080/stats", webPanelUrl("http://ipsum.example:4010", "/stats"))
        assertEquals("http://server.lan:4080/stats", webPanelUrl(" http://server.lan:4010/ ", "/stats"))
        assertNull(webPanelUrl("not a url", "/stats"))
        assertNull(webPanelUrl("", "/stats"))
    }
}
