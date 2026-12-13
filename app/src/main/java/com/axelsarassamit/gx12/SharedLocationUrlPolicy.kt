package com.axelsarassamit.gx12

import java.net.URI
import java.net.URL

/** Single parser/policy for untrusted Google Maps share URLs. */
internal object SharedLocationUrlPolicy {
    fun parseAllowedUrl(raw: String): URL? = runCatching {
        if (raw.contains('\\')) return null
        val uri = URI(raw)
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val authority = uri.rawAuthority ?: return null
        if ('@' in authority || '\\' in authority || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.port != -1 && uri.port != 443) return null
        val path = uri.rawPath.orEmpty()
        val mapsPath = path == "/maps" || path.startsWith("/maps/")
        val allowed = host == "maps.app.goo.gl" ||
            ((host == "maps.google.com" || host == "goo.gl" || host == "google.com" || host == "www.google.com") && mapsPath)
        if (!allowed) return null
        uri.toURL()
    }.getOrNull()
}
