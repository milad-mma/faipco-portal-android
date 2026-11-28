package ir.faipco.portal

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Builds the URL understood by the existing portal's detectAndroidApp().
 * The native nonce is attached only to the configured HTTPS origin. Caller-supplied
 * source/link values are replaced; other encoded query/fragment values are kept.
 * This helper has no Android dependencies so origin and encoding rules can be tested on the JVM.
 */
object PortalLaunchUrl {
    private val noncePattern = Regex("^[A-Za-z0-9_-]{16,100}$")

    fun build(incomingUrl: String?, portalUrl: String, nonce: String?, installation: String? = null): String {
        require(nonce == null || noncePattern.matches(nonce)) { "Invalid native linking nonce" }
        val portal = parse(portalUrl)
        require(portal != null && isHttpsAuthority(portal)) { "Invalid configured HTTPS portal origin" }
        require(portal.rawPath.isNullOrEmpty() || portal.rawPath == "/") { "Portal configuration must name an origin" }
        require(portal.rawQuery == null && portal.rawFragment == null) { "Portal configuration must name an origin" }

        val origin = "https://" + portal.host.lowercase(Locale.ROOT) +
            if (effectivePort(portal) == 443) "" else ":${portal.port}"
        val incoming = incomingUrl?.let(::parse)
        val trusted = incoming?.takeIf {
            isHttpsAuthority(it) && it.host.equals(portal.host, ignoreCase = true) &&
                effectivePort(it) == effectivePort(portal)
        }

        val path = trusted?.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = replaceFormKey(trusted?.rawQuery, "source", "android-app")
        // URLSearchParams strips exactly one literal leading '?' from its input. Put
        // our nonce first so an unrelated '?link' field cannot become the first field
        // after filtering and then be reinterpreted as 'link' by the portal.
        var fragment = replaceFormKey(
            trusted?.rawFragment?.removePrefix("?"), "link", nonce, prepend = true,
        )
        // With native integration off there is no generated nonce to act as the first
        // field. Keep a remaining literal '?link' from becoming a real 'link' field
        // when URLSearchParams strips its one leading '?'. Caller values never link.
        fragment = replaceFormKey(fragment, "installation", installation?.takeIf { nonce != null && noncePattern.matches(it) })
        if (nonce == null && fragment.startsWith("?")) fragment = "&$fragment"
        return "$origin$path?$query" + if (fragment.isEmpty()) "" else "#$fragment"
    }

    private fun parse(value: String): URI? = runCatching { URI(value) }.getOrNull()

    private fun effectivePort(uri: URI): Int = if (uri.port == -1) 443 else uri.port

    private fun isHttpsAuthority(uri: URI): Boolean =
        !uri.isOpaque && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..65535)

    /** Match keys as URLSearchParams does, while preserving other raw encoded values. */
    private fun replaceFormKey(raw: String?, key: String, value: String?, prepend: Boolean = false): String {
        val kept = raw.orEmpty().split('&').filter { part ->
            part.isNotEmpty() && decodeKey(part.substringBefore('=')) != key
        }
        // key/value here are fixed ASCII tokens or a validated URL-safe nonce.
        if (value == null) return kept.joinToString("&")
        val replacement = "$key=$value"
        return (if (prepend) listOf(replacement) + kept else kept + replacement).joinToString("&")
    }

    private fun decodeKey(raw: String): String? =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()
}
