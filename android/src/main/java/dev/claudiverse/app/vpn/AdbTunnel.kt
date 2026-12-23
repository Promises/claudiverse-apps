package dev.claudiverse.app.vpn

import de.blinkt.openvpn.VpnProfile
import org.json.JSONObject
import java.net.URI

/**
 * Letting adb in through the app's VPN (off by default).
 *
 * adbd runs as Android's `shell` user. Android routes a reply through a VPN
 * only for the users that VPN covers, so with our package alone a connection
 * to adbd arrives through the tunnel and its answer is never sent. This mode
 * covers `shell` too, and routes only the subnets the user names: with no
 * default route the two keep their normal network for everything else, and
 * every other app stays outside the VPN.
 */
const val SHELL_PACKAGE = "com.android.shell"

/** The subnets typed in, each as "network/prefix"; [bad] holds what is not one. */
data class Subnets(val good: List<String>, val bad: List<String>) {
    val usable: Boolean get() = good.isNotEmpty() && bad.isEmpty()
}

/**
 * IPv4 subnets separated by spaces, commas or new lines. An address inside a
 * subnet reads as that subnet. A prefix shorter than /8 is refused: a default
 * route, or something near it, is what this mode must never have.
 */
fun parseSubnets(text: String): Subnets {
    val good = LinkedHashSet<String>()
    val bad = mutableListOf<String>()
    text.split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }.forEach { word ->
        val parts = word.split("/")
        val address = ipv4(parts[0])
        val prefix = parts.getOrNull(1)?.toIntOrNull()
        if (parts.size != 2 || address == null || prefix == null || prefix !in 8..32) bad += word
        else good += "${dotted(address and mask(prefix))}/$prefix"
    }
    return Subnets(good.toList(), bad)
}

/**
 * The routes for [subnets], plus the server's own address when it is an IPv4
 * address none of them covers: the app must keep reaching its server.
 */
fun tunnelRoutes(subnets: List<String>, serverUrl: String): List<String> {
    val server = runCatching { URI(serverUrl).host }.getOrNull()?.let(::ipv4) ?: return subnets
    val covered = subnets.any { s ->
        val (net, prefix) = s.split("/")
        (server and mask(prefix.toInt())) == ipv4(net)
    }
    return if (covered) subnets else subnets + "${dotted(server)}/32"
}

private fun ipv4(text: String): Long? {
    val parts = text.split(".")
    if (parts.size != 4) return null
    return parts.fold(0L) { acc, p ->
        val n = p.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt() ?: return null
        if (n > 255) return null
        (acc shl 8) or n.toLong()
    }
}

private fun mask(prefix: Int): Long = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL

private fun dotted(a: Long) = listOf(24, 16, 8, 0).joinToString(".") { "${(a shr it) and 0xFF}" }

/** The profile's own routing, kept while adb mode replaces it, so turning the mode off gives it back. */
internal data class ProfileRouting(
    val defaultV4: Boolean, val defaultV6: Boolean, val routesV4: String?, val routesV6: String?,
    val excludedV4: String?, val excludedV6: String?, val noPull: Boolean, val blockUnusedFamilies: Boolean,
) {
    fun applyTo(p: VpnProfile) {
        p.mUseDefaultRoute = defaultV4
        p.mUseDefaultRoutev6 = defaultV6
        p.mCustomRoutes = routesV4
        p.mCustomRoutesv6 = routesV6
        p.mExcludedRoutes = excludedV4
        p.mExcludedRoutesv6 = excludedV6
        p.mRoutenopull = noPull
        p.mBlockUnusedAddressFamilies = blockUnusedFamilies
    }

    fun toJson(): String = JSONObject()
        .put("default_v4", defaultV4).put("default_v6", defaultV6)
        .putOpt("routes_v4", routesV4).putOpt("routes_v6", routesV6)
        .putOpt("excluded_v4", excludedV4).putOpt("excluded_v6", excludedV6)
        .put("no_pull", noPull).put("block_unused", blockUnusedFamilies)
        .toString()

    companion object {
        fun of(p: VpnProfile) = ProfileRouting(
            p.mUseDefaultRoute, p.mUseDefaultRoutev6, p.mCustomRoutes, p.mCustomRoutesv6,
            p.mExcludedRoutes, p.mExcludedRoutesv6, p.mRoutenopull, p.mBlockUnusedAddressFamilies,
        )

        /**
         * Only [routes]: no default route, and none (nor DNS) taken from the
         * server. IPv6 is left alone rather than blocked, so `adb shell` still
         * sees the Wi-Fi as it is.
         */
        fun only(routes: List<String>) = ProfileRouting(
            defaultV4 = false, defaultV6 = false, routesV4 = routes.joinToString(" "), routesV6 = "",
            excludedV4 = "", excludedV6 = "", noPull = true, blockUnusedFamilies = false,
        )

        fun fromJson(json: String): ProfileRouting = JSONObject(json).run {
            fun text(key: String): String? = if (has(key)) getString(key) else null
            ProfileRouting(
                getBoolean("default_v4"), getBoolean("default_v6"), text("routes_v4"), text("routes_v6"),
                text("excluded_v4"), text("excluded_v6"), getBoolean("no_pull"), getBoolean("block_unused"),
            )
        }
    }
}
