package ir.opencodeapp.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/** A saved remote server. The password is not part of it: it lives in encrypted storage under [id]. */
@Serializable
data class ServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val url: String,
    val user: String = "opencode",
    /** SHA-256 of a self-signed certificate the user chose to trust (AA:BB:..), null = normal CA validation. */
    val fingerprint: String? = null,
    /** Default server-side folder for the directory picker. */
    val dir: String? = null,
) {
    val label: String get() = name.ifBlank { url.substringAfter("://") }
}

/** `opencode-remote://connect?url=https%3A%2F%2Fhost%3A8443&user=opencode&pass=...&fp=AA:BB..&name=..&dir=/srv/x` */
object ConnLink {
    const val SCHEME = "opencode-remote"

    data class Parsed(val config: ServerConfig, val password: String)

    fun parse(link: String): Parsed {
        val uri = runCatching { URI(link.trim()) }.getOrElse { throw IllegalArgumentException("لینک اتصال نامعتبر است") }
        require(uri.scheme == SCHEME) { "لینک باید با $SCHEME:// شروع شود" }
        val q = (uri.rawQuery ?: "").split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        val url = normalizeUrl(q["url"] ?: throw IllegalArgumentException("آدرس سرور (url) در لینک نیست"))
        val fp = q["fp"]?.takeIf { it.isNotBlank() }?.let { normalizeFingerprint(it) }
        return Parsed(ServerConfig(name = q["name"].orEmpty(), url = url, user = q["user"]?.ifBlank { null } ?: "opencode",
            fingerprint = fp, dir = q["dir"]?.ifBlank { null }), q["pass"].orEmpty())
    }

    fun build(c: ServerConfig, password: String): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return buildString {
            append("$SCHEME://connect?url=").append(e(c.url)).append("&user=").append(e(c.user)).append("&pass=").append(e(password))
            c.fingerprint?.let { append("&fp=").append(e(it)) }
            if (c.name.isNotBlank()) append("&name=").append(e(c.name))
            c.dir?.let { append("&dir=").append(e(it)) }
        }
    }

    /** Adds http:// when no scheme is given, accepts only http/https with a host, drops a trailing slash. */
    fun normalizeUrl(input: String): String {
        val s = input.trim().let { if (it.contains("://")) it else "http://$it" }.trimEnd('/')
        val u = runCatching { URI(s) }.getOrElse { throw IllegalArgumentException("آدرس سرور نامعتبر است") }
        require(u.scheme == "http" || u.scheme == "https") { "آدرس باید http یا https باشد" }
        require(!u.host.isNullOrBlank()) { "نام میزبان در آدرس نیست" }
        return s
    }

    fun normalizeFingerprint(input: String): String {
        val hex = input.replace(Regex("[^0-9A-Fa-f]"), "").uppercase()
        require(hex.length == 64) { "اثر انگشت SHA-256 باید ۶۴ رقم هگز باشد" }
        return hex.chunked(2).joinToString(":")
    }

    fun sha256(der: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encodeList(list: List<ServerConfig>): String = json.encodeToString(ListSerializer(ServerConfig.serializer()), list)
    fun decodeList(s: String?): List<ServerConfig> =
        if (s.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString(ListSerializer(ServerConfig.serializer()), s) }.getOrDefault(emptyList())
}
