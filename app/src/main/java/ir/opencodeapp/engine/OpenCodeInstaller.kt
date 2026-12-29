package ir.opencodeapp.engine

import ir.opencodeapp.linux.InstallError
import ir.opencodeapp.linux.RangeDecision
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * The OpenCode release the app installs: the official prebuilt Linux arm64 (glibc) binary that `npm i -g opencode-ai`
 * itself installs, taken straight from the npm registry tarball and checked against the registry's SRI integrity.
 * Pinned, so every phone runs exactly the server whose API the client was tested against.
 */
object OpenCodeRelease {
    const val VERSION = "1.19.6"
    const val PACKAGE = "opencode-linux-arm64"
    const val TARBALL = "https://registry.npmjs.org/opencode-linux-arm64/-/opencode-linux-arm64-1.19.6.tgz"
    /** `dist.integrity` from https://registry.npmjs.org/opencode-linux-arm64/1.19.6 (verified against the file). */
    const val INTEGRITY = "sha512-WnlZe6BgxKMeauniWrfiKNSq2tkz4FGwAdsBMeN5WPwsxURVu6Qm2eQuv1SvmJYGEmNKxyVfX3m1worvcP+c9Q=="
    const val SIZE = 78_132_480L
    /** Where the binary lives inside the guest; /usr/local/bin/opencode links to it. */
    const val GUEST_BINARY = "usr/local/lib/opencode/opencode"
    const val GUEST_LINK = "usr/local/bin/opencode"
}

/** Pure-JVM helpers for the OpenCode install (unit-tested): SRI integrity checks and pulling the binary out of the tgz. */
object OpenCodeInstaller {
    /** Checks a file against an npm/SRI integrity string ("sha512-<base64>", also sha256/sha1). */
    fun verifyIntegrity(file: File, integrity: String, onProgress: (Long) -> Unit = {}): Boolean {
        val (algo, b64) = integrity.trim().split('-', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val md = MessageDigest.getInstance(when (algo.lowercase()) { "sha512" -> "SHA-512"; "sha384" -> "SHA-384"; "sha256" -> "SHA-256"; "sha1" -> "SHA-1"
            else -> throw IllegalArgumentException("unknown integrity algorithm $algo") })
        var done = 0L
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); done += n; onProgress(done) }
        }
        return Base64.getEncoder().encodeToString(md.digest()) == b64
    }

    /**
     * Extracts `package/bin/opencode` from the npm tarball into [dest] (written to a temp file first and renamed, so a
     * half-written binary never replaces a working one). Returns the number of bytes written.
     */
    fun extractBinary(tgz: InputStream, dest: File, entryName: String = "package/bin/opencode", onProgress: (Long) -> Unit = {}): Long {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".part")
        TarArchiveInputStream(GzipCompressorInputStream(tgz.buffered())).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                if (e.name.removePrefix("./") != entryName || !e.isFile) continue
                var n = 0L
                tmp.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) { val r = tar.read(buf); if (r < 0) break; o.write(buf, 0, r); n += r; onProgress(n) }
                }
                if (e.size > 0 && n != e.size) { tmp.delete(); throw IOException("short read: $n of ${e.size}") }
                tmp.setExecutable(true, false); tmp.setReadable(true, false)
                if (!tmp.renameTo(dest)) { dest.delete(); if (!tmp.renameTo(dest)) throw IOException("rename $tmp -> $dest failed") }
                dest.setExecutable(true, false)
                return n
            }
        }
        tmp.delete()
        throw InstallError("فایل دانلودشده OpenCode برنامه اجرایی را نداشت.", "no $entryName in tarball")
    }

    /** Parses the last version-looking line of `opencode --version` output. */
    fun parseVersion(output: String): String? =
        output.lines().map { it.trim() }.lastOrNull { Regex("""^v?\d+\.\d+\.\d+""").containsMatchIn(it) }?.removePrefix("v")
            ?.let { Regex("""^\d+\.\d+\.\d+[\w.\-]*""").find(it)?.value }

    /** How to continue a ranged download of [have] bytes given the server's answer (shared with the rootfs download). */
    fun rangeDecision(have: Long, code: Int, contentRange: String?, contentLength: Long, expected: Long) =
        RangeDecision.decide(have, code, contentRange, contentLength, expected)
}
