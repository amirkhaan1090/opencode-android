package ir.opencodeapp.linux

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.Properties

/*
 * Pure-JVM pieces of the engine install (no android.* imports) so they run in plain JUnit tests:
 * archive format sniffing, tar extraction, real-root detection/hoisting, guest-path writes that never
 * follow the rootfs's absolute symlinks onto the host, persisted install steps and HTTP Range decisions.
 */

/** An install failure with a Persian, user-facing [userMessage]; [detail] is the raw technical part. */
class InstallError(val userMessage: String, val detail: String = "", cause: Throwable? = null) :
    IOException(if (detail.isBlank()) userMessage else "$userMessage | $detail", cause)

private val NOFOLLOW = arrayOf(LinkOption.NOFOLLOW_LINKS)
internal fun isLink(f: File) = Files.isSymbolicLink(f.toPath())
internal fun existsNoFollow(f: File) = Files.exists(f.toPath(), *NOFOLLOW)
internal fun isRealDir(f: File) = Files.isDirectory(f.toPath(), *NOFOLLOW)

object RootfsArchive {
    enum class Format(val label: String) {
        XZ("xz"), GZIP("gzip"), ZSTD("zstd"), BZIP2("bzip2"), TAR("tar"), HTML("html"), EMPTY("empty"), UNKNOWN("unknown");
        val isArchive get() = this in setOf(XZ, GZIP, ZSTD, BZIP2, TAR)
    }

    fun detect(head: ByteArray, n: Int = head.size): Format {
        fun at(i: Int, vararg b: Int) = n >= i + b.size && b.indices.all { head[i + it].toInt() and 0xFF == b[it] }
        return when {
            n <= 0 -> Format.EMPTY
            at(0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> Format.XZ
            at(0, 0x1F, 0x8B) -> Format.GZIP
            at(0, 0x28, 0xB5, 0x2F, 0xFD) -> Format.ZSTD
            at(0, 0x42, 0x5A, 0x68) -> Format.BZIP2
            at(257, 0x75, 0x73, 0x74, 0x61, 0x72) -> Format.TAR // "ustar" (POSIX/GNU)
            else -> {
                val text = String(head, 0, minOf(n, 1024), Charsets.ISO_8859_1).trimStart('\uFEFF', ' ', '\n', '\r', '\t').lowercase()
                if (text.startsWith("<") && ("<html" in text || "<!doctype" in text || "<head" in text || "<body" in text || "<?xml" in text)) Format.HTML
                else Format.UNKNOWN
            }
        }
    }

    fun detect(file: File): Format {
        if (!file.exists() || file.length() == 0L) return Format.EMPTY
        val buf = ByteArray(1024)
        val n = file.inputStream().use { input -> var t = 0; while (t < buf.size) { val r = input.read(buf, t, buf.size - t); if (r < 0) break; t += r }; t }
        return detect(buf, n)
    }

    /** Opens the decompressed tar stream for [format]. */
    fun decompress(raw: InputStream, format: Format): InputStream {
        val buffered = BufferedInputStream(raw, 1 shl 16)
        return when (format) {
            Format.XZ -> XZInputStream(buffered)
            Format.GZIP -> GzipCompressorInputStream(buffered, true)
            Format.BZIP2 -> BZip2CompressorInputStream(buffered, true)
            Format.TAR -> buffered
            Format.ZSTD -> try {
                org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream(buffered)
            } catch (e: Throwable) {
                throw InstallError("فایل با فشرده‌سازی zstd است و باز کردنش روی این گوشی ممکن نشد. نسخه tar.xz یا tar.gz همین فایل را امتحان کن.", e.toString(), e)
            }
            Format.HTML -> throw InstallError("به‌جای فایل لینوکس یک صفحه وب دانلود شد (احتمالاً صفحه خطا یا فیلتر). منبع دانلود را بررسی کن.", "magic=html")
            Format.EMPTY -> throw InstallError("فایل دانلودشده خالی است.", "size=0")
            Format.UNKNOWN -> throw InstallError("نوع فایل شناخته نشد؛ فقط آرشیو tar با فشرده‌سازی xz، gz، zst یا bz2 پذیرفته می‌شود.", "magic=unknown")
        }
    }

    /** "./a//b/" -> "a/b"; "" for the archive root; null for names that try to escape (".."). */
    fun normalizeEntryName(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    /** Filesystem calls that differ between Android (android.system.Os) and the JVM. */
    interface Fs {
        fun symlink(target: String, path: File)
        fun chmod(path: File, mode: Int)
        /** Hard link; false when the filesystem refuses (the caller copies instead). */
        fun link(target: File, path: File): Boolean
    }

    object JvmFs : Fs {
        override fun symlink(target: String, path: File) { Files.createSymbolicLink(path.toPath(), File(target).toPath()) }
        override fun chmod(path: File, mode: Int) {
            val p = mutableSetOf<PosixFilePermission>()
            val all = PosixFilePermission.values() // OWNER_READ..OTHERS_EXECUTE, high bit first
            for (i in 0 until 9) if (mode and (1 shl (8 - i)) != 0) p += all[i]
            runCatching { Files.setPosixFilePermissions(path.toPath(), p) }
        }
        override fun link(target: File, path: File) = runCatching { Files.createLink(path.toPath(), target.toPath()) }.isSuccess
    }

    class Stats { var files = 0; var dirs = 0; var symlinks = 0; var hardlinks = 0; var skipped = 0; var bytes = 0L
        val entries get() = files + dirs + symlinks + hardlinks
        override fun toString() = "files=$files dirs=$dirs symlinks=$symlinks hardlinks=$hardlinks skipped=$skipped bytes=$bytes"
    }

    /**
     * Extracts a tar stream into [dest] as-is (only "./" and leading "/" are dropped; a wrapper
     * directory is hoisted afterwards by [hoistRealRoot]). Handles PAX/GNU long names, symlinks
     * (kept verbatim, absolute ones too: proot resolves them inside the guest), hard links and
     * permissions. Every write is resolved inside [dest], so a symlink in the archive can never
     * redirect a later entry onto the host filesystem.
     */
    fun extractTar(tarStream: InputStream, dest: File, fs: Fs, onEntry: (Stats, String) -> Unit = { _, _ -> }): Stats {
        dest.mkdirs()
        val stats = Stats()
        val parentCache = HashMap<String, File>()
        fun parentOf(rel: String): File {
            val parent = rel.substringBeforeLast('/', "")
            if (parent.isEmpty()) return dest
            return parentCache.getOrPut(parent) { GuestFs.resolve(dest, parent, followLast = true) }.also { dir ->
                if (!isRealDir(dir)) { if (existsNoFollow(dir)) Files.delete(dir.toPath()); dir.mkdirs(); parentCache.clear() }
            }
        }
        TarArchiveInputStream(tarStream, "UTF-8").use { tar ->
            while (true) {
                val e: TarArchiveEntry = tar.nextEntry ?: break
                val rel = normalizeEntryName(e.name)
                if (rel == null) { stats.skipped++; continue }
                if (rel.isEmpty()) continue
                val f = File(parentOf(rel), rel.substringAfterLast('/'))
                when {
                    e.isDirectory -> {
                        if (existsNoFollow(f) && !isRealDir(f)) Files.delete(f.toPath())
                        f.mkdirs(); fs.chmod(f, (e.mode and 0x1FF) or 0x1C0) // keep it owner-writable
                        stats.dirs++
                        if (isLink(f)) parentCache.clear()
                    }
                    e.isSymbolicLink -> {
                        if (isRealDir(f)) GuestFs.deleteTree(f) else Files.deleteIfExists(f.toPath())
                        fs.symlink(e.linkName, f); stats.symlinks++
                        parentCache.clear() // a directory path may now go through this link
                    }
                    e.isLink -> {
                        val targetRel = normalizeEntryName(e.linkName)
                        if (targetRel.isNullOrEmpty()) { stats.skipped++; continue }
                        val target = GuestFs.resolve(dest, targetRel, followLast = false)
                        Files.deleteIfExists(f.toPath())
                        if (!fs.link(target, f)) {
                            if (Files.isRegularFile(target.toPath(), *NOFOLLOW)) {
                                Files.copy(target.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                fs.chmod(f, (e.mode and 0x1FF) or 0x180)
                            } else { stats.skipped++; continue }
                        }
                        stats.hardlinks++
                    }
                    e.isFile -> {
                        if (isRealDir(f)) GuestFs.deleteTree(f) else Files.deleteIfExists(f.toPath())
                        f.outputStream().use { out -> stats.bytes += tar.copyTo(out, 1 shl 16) }
                        fs.chmod(f, (e.mode and 0x1FF) or 0x180) // owner rw so a later reinstall can delete it
                        stats.files++
                    }
                    else -> stats.skipped++ // device nodes / fifos: /dev is bind-mounted from the host
                }
                onEntry(stats, rel)
            }
        }
        return stats
    }

    /** A dir looks like a Linux root when it has etc/ and either bin (often a symlink to usr/bin) or usr/bin/. */
    fun looksLikeRoot(dir: File): Boolean =
        isRealDir(File(dir, "etc")) && (existsNoFollow(File(dir, "bin")) || isRealDir(File(dir, "usr/bin")))

    /** [dir] itself, or the single nested dir (up to [depth] levels down) that looks like a root. */
    fun findRealRoot(dir: File, depth: Int = 2): File? {
        if (looksLikeRoot(dir)) return dir
        if (depth <= 0) return null
        val found = (dir.listFiles() ?: emptyArray()).filter { isRealDir(it) }.mapNotNull { findRealRoot(it, depth - 1) }
        return found.singleOrNull()
    }

    /**
     * If the archive wrapped its root in a top-level folder (e.g. "debian-trixie-arm64/", "binary/",
     * "rootfs/"), moves that folder's contents up into [rootfs]. Returns the nested path it hoisted, or
     * null when the root already was [rootfs]. Throws [InstallError] when no root can be found.
     */
    fun hoistRealRoot(rootfs: File): String? {
        val real = findRealRoot(rootfs) ?: throw InstallError(
            "بعد از باز کردن فایل، پوشه‌های اصلی لینوکس (etc و bin) پیدا نشدند. این فایل rootfs لینوکس نیست یا ساختار ناآشنایی دارد.",
            "top-level: " + (rootfs.list()?.sorted()?.take(20)?.joinToString(", ") ?: "(empty)"))
        if (real.canonicalPath == rootfs.canonicalPath) return null
        val nested = real.relativeTo(rootfs).path
        val tmp = File(rootfs, ".studio-hoist-${System.nanoTime()}")
        if (!real.renameTo(tmp)) throw InstallError("جابه‌جا کردن پوشه لینوکس بعد از باز کردن ممکن نشد.", "rename $real -> $tmp")
        rootfs.listFiles()?.filter { it.name != tmp.name }?.forEach { GuestFs.deleteTree(it) } // the now-empty wrapper(s)
        tmp.listFiles()?.forEach { child ->
            val to = File(rootfs, child.name)
            if (existsNoFollow(to)) GuestFs.deleteTree(to)
            Files.move(child.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        GuestFs.deleteTree(tmp)
        return nested
    }

    /** null when the rootfs is usable; otherwise a Persian sentence naming what is missing. */
    fun verifyRoot(rootfs: File): String? {
        val missing = mutableListOf<String>()
        if (!isRealDir(File(rootfs, "etc"))) missing += "پوشه /etc"
        if (!GuestFs.exists(rootfs, "usr/bin/env") && !GuestFs.exists(rootfs, "bin/sh")) missing += "/usr/bin/env و /bin/sh"
        if (missing.isEmpty()) return null
        return "باز کردن فایل لینوکس ناقص ماند: ${missing.joinToString(" و ")} پیدا نشد. احتمالاً فایل دانلودشده خراب یا ناقص است."
    }
}

/** Paths inside the guest rootfs, resolved the way the guest (proot) would see them. */
object GuestFs {
    /**
     * Resolves [rel] under [root], following symlinks component by component; absolute link targets
     * are re-rooted at [root] (never the host's "/"), and ".." never climbs above [root].
     * With followLast=false the last component is returned unresolved (so a link there can be replaced).
     */
    fun resolve(root: File, rel: String, followLast: Boolean): File {
        val queue = ArrayDeque(rel.split('/').filter { it.isNotEmpty() && it != "." })
        val stack = ArrayList<String>()
        var hops = 0
        while (queue.isNotEmpty()) {
            val part = queue.removeFirst()
            if (part == "..") { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1); continue }
            val cur = File(root, (stack + part).joinToString("/"))
            val last = queue.isEmpty()
            if ((followLast || !last) && isLink(cur) && hops++ < 40) {
                val target = runCatching { Files.readSymbolicLink(cur.toPath()).toString() }.getOrDefault("")
                val tparts = target.split('/').filter { it.isNotEmpty() && it != "." }
                if (target.startsWith("/")) stack.clear()
                tparts.asReversed().forEach { queue.addFirst(it) }
                continue
            }
            stack += part
        }
        return if (stack.isEmpty()) root else File(root, stack.joinToString("/"))
    }

    fun exists(root: File, rel: String): Boolean = existsNoFollow(resolve(root, rel, followLast = true))

    /**
     * Writes a guest file as a real file: parent dirs are created (inside the rootfs), and a symlink
     * at the path itself (e.g. Debian's /etc/resolv.conf -> /run/systemd/resolve/stub-resolv.conf) is
     * replaced instead of followed. Returns the host file written.
     */
    fun writeText(root: File, rel: String, text: String): File {
        val f = resolve(root, rel, followLast = false)
        val parent = f.parentFile!!
        if (existsNoFollow(parent) && !isRealDir(parent)) Files.delete(parent.toPath())
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("mkdirs failed: $parent")
        if (isRealDir(f)) deleteTree(f) else Files.deleteIfExists(f.toPath())
        f.writeText(text)
        if (!Files.isRegularFile(f.toPath(), *NOFOLLOW) || f.length() != text.toByteArray().size.toLong())
            throw IOException("write verify failed: $f")
        return f
    }

    /** Deletes a tree without ever following symlinks (a rootfs has absolute links to host-looking paths). */
    fun deleteTree(f: File) {
        val p = f.toPath()
        if (!Files.exists(p, *NOFOLLOW)) return
        if (!Files.isDirectory(p, *NOFOLLOW)) { Files.deleteIfExists(p); return }
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                dir.toFile().apply { setReadable(true, true); setWritable(true, true); setExecutable(true, true) }
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult { Files.deleteIfExists(file); return FileVisitResult.CONTINUE }
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult { runCatching { Files.deleteIfExists(file) }; return FileVisitResult.CONTINUE }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult { Files.deleteIfExists(dir); return FileVisitResult.CONTINUE }
        })
    }
}

/**
 * Persisted install steps. Each finished step leaves a marker file, so a retry resumes at the first
 * unfinished one. Starting a step again clears it and every later step.
 */
class InstallSteps(private val dir: File) {
    enum class Step(val key: String) { Downloaded("downloaded"), Extracted("extracted"), Configured("configured"), Bootstrapped("bootstrapped"), OpenCode("opencode") }

    private fun marker(s: Step) = File(dir, "step-${s.key}")
    fun done(s: Step) = marker(s).exists()
    /** First unfinished step (steps are only valid as a prefix), or null when all are done. */
    fun next(): Step? = Step.entries.firstOrNull { !done(it) }
    fun mark(s: Step) {
        dir.mkdirs()
        Step.entries.filter { it.ordinal < s.ordinal }.forEach { require(done(it)) { "step ${it.key} not done before ${s.key}" } }
        marker(s).writeText(System.currentTimeMillis().toString())
    }
    /** Invalidates [s] and everything after it. */
    fun redoFrom(s: Step) = Step.entries.filter { it.ordinal >= s.ordinal }.forEach { marker(it).delete() }
    fun reset() = redoFrom(Step.Downloaded)
}

/** What we know about the kept archive in filesDir/engine (survives retries and app restarts). */
data class ArchiveMeta(
    val url: String? = null,
    val source: String = "download", // download | import
    val expectedLength: Long = -1,
    val sha256: String? = null,
    val verified: Boolean = false,
    val etag: String? = null,
) {
    fun save(f: File) {
        val p = Properties()
        url?.let { p["url"] = it }; p["source"] = source; p["expectedLength"] = expectedLength.toString()
        sha256?.let { p["sha256"] = it }; p["verified"] = verified.toString(); etag?.let { p["etag"] = it }
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { p.store(it, "engine archive") }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
    companion object {
        fun load(f: File): ArchiveMeta? {
            if (!f.exists()) return null
            val p = Properties(); runCatching { f.inputStream().use { p.load(it) } }.getOrElse { return null }
            return ArchiveMeta(p.getProperty("url"), p.getProperty("source", "download"), p.getProperty("expectedLength", "-1").toLongOrNull() ?: -1,
                p.getProperty("sha256"), p.getProperty("verified") == "true", p.getProperty("etag"))
        }
    }
}

/** How to treat an HTTP response to a (possibly ranged) download request. */
sealed interface RangeDecision {
    /** Append to the [have] bytes on disk; [total] is the full size or -1. */
    data class Append(val total: Long) : RangeDecision
    /** Server sent the whole file (ignored Range, or no Range asked): truncate and write from 0. */
    data class Restart(val total: Long) : RangeDecision
    /** The file on disk is already complete. */
    data object Complete : RangeDecision
    /** The range answer is unusable: delete the partial file and ask again without Range. */
    data object RetryFresh : RangeDecision
    data class Fail(val code: Int) : RangeDecision

    companion object {
        private val crRe = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""")
        private val crStar = Regex("""bytes\s+\*/(\d+)""")

        fun decide(have: Long, code: Int, contentRange: String?, contentLength: Long, expectedTotal: Long): RangeDecision = when (code) {
            206 -> {
                val m = contentRange?.let { crRe.find(it) }
                val start = m?.groupValues?.get(1)?.toLongOrNull()
                val total = m?.groupValues?.get(3)?.toLongOrNull() ?: if (contentLength >= 0) have + contentLength else -1
                when {
                    start == null -> RetryFresh
                    start == have -> Append(total)
                    start == 0L -> Restart(total)
                    else -> RetryFresh
                }
            }
            200 -> Restart(if (contentLength >= 0) contentLength else -1)
            416 -> {
                val total = contentRange?.let { crStar.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: expectedTotal
                if (total > 0 && have == total) Complete else RetryFresh
            }
            else -> Fail(code)
        }
    }
}
