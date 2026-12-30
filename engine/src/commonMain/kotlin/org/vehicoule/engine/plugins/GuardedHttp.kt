package org.vehicoule.engine.plugins

import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

/**
 * Only https, only [hosts] (`*.example.org` covers its subdomains), and the same again after each
 * redirect. Anything else is [HttpFailed.Reason.BLOCKED].
 */
internal class GuardedHttp(private val http: Http, hosts: List<String>) : Http {
    private val patterns: List<String> = hosts.mapNotNull(::normalizeAllowedPattern)

    override suspend fun send(request: Request): Reply = send(request) {}

    suspend fun send(request: Request, beforeSend: suspend (Int) -> Unit): Reply {
        var current = checkUrl(request.url)
        var method = request.method
        var body = request.body
        var headers = sanitizeHeaders(request.headers)
        var redirects = 0

        while (true) {
            beforeSend(body?.size ?: 0)
            val reply = http.send(Request(current.raw, method, headers, body, request.timeoutMs))
            val status = reply.status
            if (status !in REDIRECT_STATUSES) return reply
            val location =
                reply.headers["location"]
                    ?: reply.headers.entries
                        .firstOrNull { it.key.equals("location", ignoreCase = true) }
                        ?.value
                    ?: return reply
            reply.close()
            if (redirects >= MAX_REDIRECTS) throw HttpFailed(HttpFailed.Reason.FAILED)
            val resolved =
                resolveRelativeUrl(current, location) ?: throw HttpFailed(HttpFailed.Reason.BLOCKED)
            val next = checkUrl(resolved)
            if (
                status == 303 || ((status == 301 || status == 302) && method.equals("POST", true))
            ) {
                method = "GET"
                body = null
            }
            if (next.host != current.host) {
                headers = headers.filterKeys {
                    !it.equals("authorization", ignoreCase = true) &&
                        !it.equals("cookie", ignoreCase = true)
                }
            }
            current = next
            redirects++
        }
    }

    private fun checkUrl(url: String): ParsedHttpsUrl {
        val parsed = parseHttpsUrl(url) ?: throw HttpFailed(HttpFailed.Reason.BLOCKED)
        if (!matchesAnyHost(parsed.host, patterns)) throw HttpFailed(HttpFailed.Reason.BLOCKED)
        return parsed
    }

    private fun sanitizeHeaders(input: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>(input.size + 1)
        var hasUserAgent = false
        for ((name, value) in input) {
            if (!HEADER_NAME.matches(name) || hasLineBreak(value)) {
                throw HttpFailed(HttpFailed.Reason.BLOCKED)
            }
            val lower = name.lowercase()
            if (lower in DROPPED_HEADERS || lower.startsWith("proxy-")) continue
            if (lower == "user-agent") hasUserAgent = true
            out[name] = value
        }
        if (!hasUserAgent) out["User-Agent"] = DEFAULT_USER_AGENT
        return out
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val HEADER_NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")
        private const val DEFAULT_USER_AGENT = "media-library/1"
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val DROPPED_HEADERS =
            setOf("host", "connection", "content-length", "transfer-encoding")
    }
}

internal data class ParsedHttpsUrl(
    val raw: String,
    val host: String,
    val origin: String,
    val path: String,
    val query: String,
)

private const val MAX_URL_LENGTH = 32_768
private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:.*")

private fun hasLineBreak(text: String): Boolean = text.any {
    it == '\r' || it == '\n' || it == '\u0000'
}

private fun hasUnusualUrlChars(text: String): Boolean = text.any {
    it.code <= 0x20 || it.isISOControl() || it.isWhitespace() || it == '\\'
}

internal fun normalizeHostPattern(pattern: String): String =
    pattern.lowercase().let { if (it.endsWith('.')) it.dropLast(1) else it }

internal fun isValidHostPattern(pattern: String): Boolean = normalizeAllowedPattern(pattern) != null

private fun normalizeAllowedPattern(pattern: String): String? {
    if (pattern.isEmpty() || pattern.any { it.code <= 0x20 || it.code >= 0x7f }) return null
    val normalized = normalizeHostPattern(pattern)
    val base = if (normalized.startsWith("*.")) normalized.substring(2) else normalized
    return if (isValidDnsHost(base)) normalized else null
}

internal fun isValidDnsHost(host: String): Boolean {
    if (host.isEmpty() || host.length > 253) return false
    val labels = host.split('.')
    // Single-label hosts (including localhost and integer IPs) and bare TLDs are refused.
    if (labels.size < 2) return false
    for (label in labels) {
        if (label.isEmpty() || label.length > 63) return false
        if (label.startsWith('-') || label.endsWith('-')) return false
        if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return false
    }
    val tld = labels.last()
    if (tld == "local" || tld == "localhost") return false
    // Reject IPv4 literals in decimal, octal, hex, or shorthand forms (e.g. 127.0.0.1, 0x7f.1).
    if (tld.all { it.isDigit() } || tld.startsWith("0x")) return false
    return true
}

internal fun matchesAnyHost(host: String, patterns: List<String>): Boolean =
    patterns.any { pattern ->
        if (pattern.startsWith("*.")) {
            val suffix = pattern.substring(1)
            host.length > suffix.length && host.endsWith(suffix)
        } else {
            host == pattern
        }
    }

/** Whether [accepted] already covers every one of [requested], `*.example.org` included. */
internal fun coversHosts(accepted: List<String>, requested: List<String>): Boolean {
    val known = accepted.map(::normalizeHostPattern)
    val wide = known.filter { it.startsWith("*.") }
    return requested.map(::normalizeHostPattern).all {
        it in known || matchesAnyHost(it.removePrefix("*."), wide)
    }
}

internal fun parseHttpsUrl(url: String): ParsedHttpsUrl? {
    if (url.isEmpty() || url.length > MAX_URL_LENGTH || hasUnusualUrlChars(url)) return null
    if (!url.regionMatches(0, "https://", 0, 8, ignoreCase = true)) return null
    var authorityEnd = 8
    while (authorityEnd < url.length && url[authorityEnd] !in "/?#") authorityEnd++
    val authority = url.substring(8, authorityEnd)
    if (authority.isEmpty() || '@' in authority || '[' in authority || ']' in authority) return null
    val colon = authority.indexOf(':')
    val rawHost: String
    if (colon >= 0) {
        if (authority.indexOf(':', colon + 1) >= 0) return null
        if (authority.substring(colon + 1) != "443") return null
        rawHost = authority.substring(0, colon)
    } else {
        rawHost = authority
    }
    if (
        rawHost.isEmpty() ||
            !rawHost.all {
                it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-'
            }
    ) {
        return null
    }
    val host = normalizeHostPattern(rawHost)
    if (!isValidDnsHost(host)) return null
    val rest = url.substring(authorityEnd)
    val hash = rest.indexOf('#')
    val beforeHash = if (hash >= 0) rest.substring(0, hash) else rest
    val question = beforeHash.indexOf('?')
    val path = if (question >= 0) beforeHash.substring(0, question) else beforeHash
    val query = if (question >= 0) beforeHash.substring(question) else ""
    val origin = "https://$authority"
    return ParsedHttpsUrl(raw = url, host = host, origin = origin, path = path, query = query)
}

internal fun hostOfHttpsUrl(url: String): String? = parseHttpsUrl(url)?.host

internal fun isAllowedHttpsUrl(url: String, hosts: List<String>): Boolean {
    val parsed = parseHttpsUrl(url) ?: return false
    val patterns = hosts.mapNotNull(::normalizeAllowedPattern)
    return matchesAnyHost(parsed.host, patterns)
}

internal fun resolveHttpsUrl(baseUrl: String, relative: String): String? {
    val base = parseHttpsUrl(baseUrl) ?: return null
    return resolveRelativeUrl(base, relative)
}

private fun resolveRelativeUrl(base: ParsedHttpsUrl, location: String): String? {
    if (location.isEmpty() || location.length > MAX_URL_LENGTH || hasUnusualUrlChars(location)) {
        return null
    }
    return when {
        location.startsWith("//") -> "https:$location"
        SCHEME_PREFIX.matches(location) -> location
        location.startsWith("#") -> "${base.origin}${base.path}${base.query}"
        location.startsWith("?") -> {
            val hash = location.indexOf('#')
            val q = if (hash >= 0) location.substring(0, hash) else location
            "${base.origin}${base.path}$q"
        }
        else -> {
            val hash = location.indexOf('#')
            val beforeHash = if (hash >= 0) location.substring(0, hash) else location
            val question = beforeHash.indexOf('?')
            val relPath = if (question >= 0) beforeHash.substring(0, question) else beforeHash
            val relQuery = if (question >= 0) beforeHash.substring(question) else ""
            val combined =
                if (relPath.startsWith("/")) {
                    relPath
                } else {
                    val baseDir =
                        if (base.path.isEmpty()) "/"
                        else base.path.substring(0, base.path.lastIndexOf('/') + 1)
                    "$baseDir$relPath"
                }
            "${base.origin}${normalizePath(combined)}$relQuery"
        }
    }
}

/** Without `.` and `..`. Double slashes stay: some servers need them. */
private fun normalizePath(path: String): String {
    val segments = path.removePrefix("/").split('/')
    val out = ArrayDeque<String>()
    for (segment in segments) {
        when (segment) {
            "." -> {}
            ".." -> out.removeLastOrNull()
            else -> out.addLast(segment)
        }
    }
    if (segments.last() == "." || segments.last() == "..") out.addLast("")
    return out.joinToString("/", prefix = "/")
}

/** Reads at most [maxBytes] from [reply]; returns null as soon as the body exceeds the cap. */
internal suspend fun readBounded(
    reply: Reply,
    maxBytes: Int,
    take: suspend (Int) -> Boolean = { true },
): ByteArray? {
    val chunks = ArrayList<ByteArray>()
    var total = 0
    while (true) {
        val chunk = reply.read() ?: break
        if (chunk.isEmpty()) continue
        if (chunk.size > maxBytes - total || !take(chunk.size)) return null
        chunks += chunk
        total += chunk.size
    }
    val out = ByteArray(total)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(out, offset)
        offset += chunk.size
    }
    return out
}
