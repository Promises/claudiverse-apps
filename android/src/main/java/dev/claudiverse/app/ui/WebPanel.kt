package dev.claudiverse.app.ui

import java.net.URI

/**
 * The web panel's port beside the server's API: the server does not say where
 * its panel is, and this deployment serves it on the API's host at this port.
 */
private const val WEB_PANEL_PORT = 4080

/** A page of the web panel ("/stats") on the same host as the API at [serverUrl]; null for an address that is not a URL. */
fun webPanelUrl(serverUrl: String, path: String): String? = runCatching {
    val api = URI(serverUrl.trim())
    val host = api.host ?: return null
    URI(api.scheme ?: "http", null, host, WEB_PANEL_PORT, path, null, null).toString()
}.getOrNull()
