package ir.opencodeapp.linux

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.awaitClose
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import ir.opencodeapp.progress.Fa
import ir.opencodeapp.progress.ProgressParsers
import ir.opencodeapp.progress.RateMeter
import ir.opencodeapp.progress.TaskProgress
import ir.opencodeapp.engine.OpenCodeInstaller
import ir.opencodeapp.engine.OpenCodeRelease

/**
 * Rootless Linux via proot.
 *  - proot is shipped as jniLibs/arm64-v8a/libproot.so (the only exec-able place on Android 10+).
 *  - rootfs = Debian 13 aarch64 tarball (glibc: the official opencode-linux-arm64 build is a glibc Bun binary).
 *  - Projects live in filesDir/projects, bound to /root/projects, so they survive a reinstall of the rootfs.
 *
 * The install is a resumable state machine (see [InstallSteps]): downloaded → extracted → configured →
 * bootstrapped (apt: git, ripgrep, …) → opencode (pinned release, SRI-checked) → verified with `opencode --version`.
 * Each archive is kept in filesDir/engine/ until its step succeeds, so a retry resumes at the step that failed.
 */
class LinuxEnvironment(private val ctx: Context) {
    companion object {
        const val MIN_FREE_BYTES = 1_500_000_000L
        private const val UA = "OpenCodeAndroid (Android; arm64)"
        const val GUEST_PROJECTS = "/root/projects"
    }
    val rootfs = File(ctx.filesDir, "rootfs")
    /** Host side of /root/projects. */
    val projects = File(ctx.filesDir, "projects").apply { mkdirs() }
    private val engineDir = File(ctx.filesDir, "engine").apply { mkdirs() }
    /** The kept archive, stable name; its format is sniffed from magic bytes, not the name. */
    private val archive = File(engineDir, "rootfs-archive")
    private val metaFile = File(engineDir, "archive.properties")
    private val steps = InstallSteps(engineDir)
    private val tmp = File(ctx.cacheDir, "proot-tmp").apply { mkdirs() }
    private val proot = File(ctx.applicationInfo.nativeLibraryDir, "libproot.so")
    private val loader = File(ctx.applicationInfo.nativeLibraryDir, "libproot-loader.so")
    private val readyMarker get() = File(rootfs, ".opencode-ready")
    private val ocArchive = File(engineDir, "opencode-${OpenCodeRelease.VERSION}.tgz")

    sealed interface SetupState {
        data object NotInstalled : SetupState
        /** [phase] is the current step; [progress] carries bytes/speed/ETA or files/percent for it. */
        data class Installing(val phase: Phase, val progress: TaskProgress) : SetupState
        data object Ready : SetupState
        /** [archiveKept]: a downloaded/imported archive is still on disk, so retry won't download again. */
        data class Failed(val message: String, val detail: String = "", val cancelled: Boolean = false, val archiveKept: Boolean = false) : SetupState
    }
    enum class Phase(val label: String, val index: Int) {
        Resolve("پیدا کردن نسخه", 1), Download("دانلود لینوکس", 2), Extract("باز کردن فایل‌ها", 3), Provision("نصب ابزارها", 4),
        OpenCode("نصب OpenCode", 5), Verify("بررسی موتور", 6);
        companion object { const val COUNT = 6 }
    }

    private val androidFs = object : RootfsArchive.Fs {
        override fun symlink(target: String, path: File) = Os.symlink(target, path.path)
        override fun chmod(path: File, mode: Int) { runCatching { Os.chmod(path.path, mode) } }
        override fun link(target: File, path: File) = runCatching { Os.link(target.path, path.path) }.isSuccess
    }

    private val _state = MutableStateFlow<SetupState>(
        if (readyMarker.exists()) SetupState.Ready else SetupState.NotInstalled
    )
    val state: StateFlow<SetupState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var installJob: Job? = null
    @Volatile private var bootstrapProc: Process? = null

    init { migrateLegacyArchive() }

    /** Host directory of a guest path under /root/projects (null for anything else). */
    fun hostPath(guest: String): File? = when {
        guest == GUEST_PROJECTS -> projects
        guest.startsWith("$GUEST_PROJECTS/") -> File(projects, guest.removePrefix("$GUEST_PROJECTS/"))
        guest.startsWith("/") -> GuestFs.resolve(rootfs, guest.removePrefix("/"), followLast = true)
        else -> null
    }
    fun guestProject(name: String) = "$GUEST_PROJECTS/$name"

    /** v0.2.0 kept a partial archive in cacheDir; move it so its bytes are not downloaded twice. */
    private fun migrateLegacyArchive() = runCatching {
        val old = File(ctx.cacheDir, "rootfs.tar.xz"); val oldUrl = File(ctx.cacheDir, "rootfs.url")
        if (old.exists() && !archive.exists() && old.renameTo(archive)) {
            ArchiveMeta(url = oldUrl.takeIf { it.exists() }?.readText()?.trim()).save(metaFile)
        }
        old.delete(); oldUrl.delete()
    }

    private fun http(readTimeoutSec: Long = 60) = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).build()

    /** Newest official Debian 13 (trixie) arm64 rootfs from images.linuxcontainers.org. */
    fun latestDebianRootfs(): String {
        val base = "https://images.linuxcontainers.org/images/debian/trixie/arm64/default/"
        val html = http(30).newCall(Request.Builder().url(base).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw InstallError("فهرست نسخه‌های Debian از سرور گرفته نشد (پاسخ ${Fa.num(r.code)}).", "GET $base -> HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
        // build dirs look like 20261208_05%3A24/ (the colon is URL-encoded)
        val dir = Regex("""href="(\d{8}_[^"/]+)/"""").findAll(html).map { it.groupValues[1] }.maxOrNull()
            ?: throw InstallError("فهرست نسخه‌های Debian خوانده نشد؛ ساختار صفحه سرور عوض شده است.", "no build dir in ${html.take(300)}")
        return base + dir + "/rootfs.tar.xz"
    }

    /**
     * Starts (or resumes after a failure) the install in the background. Safe to call twice.
     * [fresh] = the user asked for a clean reinstall: drop the kept archive and every step.
     */
    fun startInstall(rootfsUrl: String?, fresh: Boolean = false) {
        if (installJob?.isActive == true) return
        installJob = scope.launch { install(rootfsUrl?.trim()?.takeIf { it.isNotBlank() }, fresh = fresh) }
    }

    /** "Delete and download again": the only path (besides a finished install) that deletes the archive. */
    fun redownload(rootfsUrl: String?) {
        val old = installJob; bootstrapProc?.destroyForcibly()
        installJob = scope.launch { old?.cancelAndJoin(); install(rootfsUrl?.trim()?.takeIf { it.isNotBlank() }, fresh = true) }
    }

    /** Uses a rootfs tar the user already has on the phone (SAF content Uri) instead of downloading. */
    fun startImport(uri: Uri) {
        if (installJob?.isActive == true) return
        installJob = scope.launch { install(null, importUri = uri) }
    }

    /** Cancels download/extract/provision. Everything finished so far (and a partial download) is kept. */
    fun cancelInstall() {
        installJob?.cancel()
        bootstrapProc?.destroyForcibly()
        _state.value = SetupState.Failed("نصب لغو شد", cancelled = true, archiveKept = archive.exists())
    }

    /** Approximate on-disk size of the Linux engine (walks the rootfs; call off the main thread). */
    suspend fun installedSizeBytes(): Long = withContext(Dispatchers.IO) {
        if (!rootfs.exists()) 0L else rootfs.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile }.sumOf { it.length() }
    }

    private fun freeBytes() = android.os.StatFs(ctx.filesDir.path).availableBytes

    /** One-time, resumable install. Blank [rootfsUrl] = latest official Debian trixie arm64 image. */
    suspend fun install(rootfsUrl: String?, fresh: Boolean = false, importUri: Uri? = null) = withContext(Dispatchers.IO) {
        try {
            if (!proot.exists()) throw InstallError("فایل libproot.so در برنامه نیست؛ این نسخه از برنامه ناقص ساخته شده است.", "missing ${proot.path}")
            var meta = ArchiveMeta.load(metaFile)
            // a different source than the kept archive came from = start over with that source
            val sourceChanged = rootfsUrl != null && meta?.source == "download" && meta?.url != null && meta?.url != rootfsUrl
            if (fresh || sourceChanged || importUri != null) {
                set(Phase.Resolve, TaskProgress("نصب موتور", Phase.Resolve.label, detail = "پاک کردن نصب قبلی"))
                steps.reset(); archive.delete(); metaFile.delete(); meta = null
                GuestFs.deleteTree(rootfs)
            }
            if (readyMarker.exists()) { _state.value = SetupState.Ready; return@withContext }

            // sanity: a marker whose output vanished is redone
            if (steps.done(InstallSteps.Step.Extracted) && RootfsArchive.verifyRoot(rootfs) != null) steps.redoFrom(InstallSteps.Step.Extracted)
            if (steps.done(InstallSteps.Step.OpenCode) && !File(rootfs, OpenCodeRelease.GUEST_BINARY).exists()) steps.redoFrom(InstallSteps.Step.OpenCode)
            val linuxDone = steps.done(InstallSteps.Step.Bootstrapped)
            if (!steps.done(InstallSteps.Step.Extracted) && steps.done(InstallSteps.Step.Downloaded) && !archiveComplete(meta)) steps.redoFrom(InstallSteps.Step.Downloaded)

            // 1. download (or import)
            if (linuxDone) {
                // Linux is installed; only OpenCode (or its check) is left
            } else if (importUri != null) {
                importArchive(importUri)
                steps.mark(InstallSteps.Step.Downloaded)
            } else if (!steps.done(InstallSteps.Step.Downloaded)) {
                val need = MIN_FREE_BYTES - (if (archive.exists()) archive.length() else 0L)
                freeBytes().let { if (it < need) throw NoSpace(it, need) }
                set(Phase.Resolve, TaskProgress("نصب موتور", Phase.Resolve.label, detail = "در حال پیدا کردن جدیدترین Debian 13"))
                // resume the same build we started (the "latest" dir moves daily) unless the user chose a source
                val url = rootfsUrl ?: meta?.url?.takeIf { archive.exists() && meta?.source == "download" } ?: latestDebianRootfs()
                download(url, allowRelatest = rootfsUrl == null)
                steps.mark(InstallSteps.Step.Downloaded)
            } else if (!steps.done(InstallSteps.Step.Extracted)) {
                set(Phase.Download, TaskProgress("نصب موتور", "دانلود انجام شده", fraction = 1f, bytesDone = archive.length(),
                    bytesTotal = archive.length(), detail = "از فایل دانلودشده استفاده می‌شود"))
                delay(600) // let the user see that nothing is downloaded again
            }

            // 2. extract (a failure wipes only rootfs/; the archive stays for the next try)
            if (!steps.done(InstallSteps.Step.Extracted)) {
                steps.redoFrom(InstallSteps.Step.Extracted)
                extract()
                steps.mark(InstallSteps.Step.Extracted)
            }

            // 3. configure: network files, bootstrap script, studio scripts
            if (!steps.done(InstallSteps.Step.Configured)) {
                steps.redoFrom(InstallSteps.Step.Configured)
                configure()
                steps.mark(InstallSteps.Step.Configured)
            }

            // 4. bootstrap: apt packages (git, ripgrep, python3, nodejs, …)
            if (!steps.done(InstallSteps.Step.Bootstrapped)) {
                smokeTest()
                provision()
                steps.mark(InstallSteps.Step.Bootstrapped)
            }
            // the rootfs archive is no longer needed once Linux itself works
            archive.delete(); metaFile.delete()

            // 5. the pinned OpenCode release, SRI-checked
            if (!steps.done(InstallSteps.Step.OpenCode)) {
                installOpenCode()
                steps.mark(InstallSteps.Step.OpenCode)
            }

            // 6. it must actually run under proot on this phone
            verifyOpenCode()
            readyMarker.writeText(OpenCodeRelease.VERSION)
            _state.value = SetupState.Ready
        } catch (e: CancellationException) {
            _state.value = SetupState.Failed("نصب لغو شد", cancelled = true, archiveKept = archive.exists())
        } catch (e: Throwable) {
            _state.value = SetupState.Failed(friendly(e), technical(e), archiveKept = archive.exists())
        }
    }

    private fun archiveComplete(meta: ArchiveMeta?): Boolean =
        archive.exists() && archive.length() > 0 && (meta == null || meta.expectedLength <= 0 || archive.length() == meta.expectedLength)

    private fun set(phase: Phase, p: TaskProgress) {
        _state.value = SetupState.Installing(phase, p.copy(stepIndex = phase.index, stepCount = Phase.COUNT))
    }

    private class NoSpace(val free: Long, val need: Long = MIN_FREE_BYTES) : IOException("no space: free=$free need=$need")
    private class OpenCodeFailed(val userMessage: String, detail: String) : IOException(detail)
    private class BootstrapFailed(val stage: String, val code: Int, val tail: String) :
        IOException("bootstrap exited $code at stage \"$stage\"\n$tail")

    private fun friendly(e: Throwable): String {
        val msg = (e.message ?: "") + ((e as? BootstrapFailed)?.tail ?: "")
        val kept = if (archive.exists()) " فایل دانلودشده نگه داشته شده و دوباره دانلود نمی‌شود." else ""
        return when {
            e is InstallError -> e.userMessage
            e is NoSpace -> "فضای خالی کافی نیست. حداقل ${Fa.bytes(e.need)} لازم است و ${Fa.bytes(e.free)} آزاد داری."
            "ENOSPC" in msg || "No space left" in msg -> "حافظه دستگاه پر شد. کمی فضا آزاد کن و دوباره بزن.$kept"
            e is OpenCodeFailed -> e.userMessage
            e is BootstrapFailed -> when {
                e.code == 124 -> "نصب ابزارها در مرحله «${e.stage}» بیش از یک ساعت طول کشید و متوقف شد. دوباره بزن؛ مراحل انجام‌شده تکرار نمی‌شوند."
                "Temporary failure resolving" in msg || "Could not resolve" in msg || "Failed to fetch" in msg ->
                    "در مرحله «${e.stage}» به مخزن بسته‌های Debian وصل نشد. اینترنت یا فیلترشکن را بررسی کن و دوباره بزن؛ کار از همین مرحله ادامه پیدا می‌کند."
                "proot error" in msg || e.code == 255 -> "موتور لینوکس (proot) در مرحله «${e.stage}» از کار افتاد. دوباره بزن؛ اگر تکرار شد جزئیات را برای ما بفرست."
                else -> "نصب ابزارها در مرحله «${e.stage}» متوقف شد (کد ${Fa.num(e.code)}). دوباره امتحان کن؛ مراحل انجام‌شده تکرار نمی‌شوند."
            }
            e is java.net.UnknownHostException -> "به اینترنت وصل نیستی یا سرور در دسترس نیست. اتصال را بررسی کن و دوباره بزن.$kept"
            e is java.net.SocketTimeoutException -> "اتصال خیلی کند شد و قطع شد. دوباره امتحان کن؛ دانلود از همان‌جا ادامه پیدا می‌کند."
            e is javax.net.ssl.SSLException -> "اتصال امن برقرار نشد. اگر از فیلترشکن یا پروکسی استفاده می‌کنی، آن را بررسی کن."
            e is java.net.ConnectException || e is java.net.SocketException -> "اتصال به سرور قطع شد. دوباره بزن؛ دانلود از همان‌جا ادامه پیدا می‌کند."
            e is IOException -> "خواندن یا نوشتن فایل‌های موتور ممکن نشد.$kept جزئیات فنی را در بخش «جزئیات» ببین."
            else -> "خطای پیش‌بینی‌نشده در نصب موتور.$kept جزئیات فنی را در بخش «جزئیات» ببین."
        }
    }

    /** Raw detail for the expandable section: the exception chain plus any captured output. */
    private fun technical(e: Throwable): String = buildString {
        when (e) {
            is InstallError -> { append(e.detail.ifBlank { "" }); e.cause?.let { append("\n").append(it.toString()) } }
            is BootstrapFailed -> append("bootstrap exit=${e.code} stage=${e.stage}\n").append(e.tail.lines().takeLast(10).joinToString("\n"))
            is OpenCodeFailed -> append(e.message.orEmpty())
            else -> { append(e.toString()); var c = e.cause; var n = 0; while (c != null && n++ < 3) { append("\ncaused by: ").append(c.toString()); c = c.cause } }
        }
        val next = steps.next()?.key ?: "-"
        append("\n[step=").append(next).append(" archive=").append(if (archive.exists()) archive.length().toString() + "B" else "none").append("]")
    }.trim()

    // ---------------------------------------------------------------- download / import

    /** Resumable download (HTTP Range) into filesDir/engine with size + SHA-256 verification. */
    private suspend fun download(startUrl: String, allowRelatest: Boolean) {
        var url = startUrl
        var meta: ArchiveMeta = ArchiveMeta.load(metaFile)?.takeIf { it.url == url && it.source == "download" }
            ?: ArchiveMeta(url = url).also { archive.delete(); it.save(metaFile) }
        if (meta.sha256 == null) {
            val sum = fetchChecksum(url)
            if (sum != null) { meta = meta.copy(sha256 = sum); meta.save(metaFile) }
        }

        var attempt = 0
        var relatested = false
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                if (downloadOnce(url, meta)) break
            } catch (e: HttpStatus) {
                // the build we were resuming was rotated off the server: start the newest one instead
                if (e.code == 404 && allowRelatest && !relatested) {
                    relatested = true; url = latestDebianRootfs(); archive.delete()
                    meta = ArchiveMeta(url = url, sha256 = fetchChecksum(url)); meta.save(metaFile); continue
                }
                throw InstallError("سرور دانلود پاسخ ${Fa.num(e.code)} داد و فایل را نفرستاد. منبع دانلود را بررسی کن.", "GET $url -> HTTP ${e.code}")
            } catch (e: InstallError) { throw e
            } catch (e: CancellationException) { throw e
            } catch (e: IOException) {
                // flaky mobile networks: resume a few times by ourselves before bothering the user
                if (++attempt > 4) throw e
                set(Phase.Download, TaskProgress("نصب موتور", Phase.Download.label, fraction = null, bytesDone = archive.length(),
                    detail = "اتصال قطع شد؛ ادامه دانلود (تلاش ${Fa.num(attempt + 1)})"))
                delay(2000L * attempt)
            }
        }
        meta = ArchiveMeta.load(metaFile) ?: meta
        verifyDownloaded(meta)
    }

    private class HttpStatus(val code: Int) : IOException("HTTP $code")

    /** One request. Returns true when the archive is complete on disk. */
    private suspend fun downloadOnce(url: String, metaIn: ArchiveMeta): Boolean {
        var meta = metaIn
        val have = if (archive.exists()) archive.length() else 0L
        if (meta.expectedLength > 0 && have == meta.expectedLength) return true
        if (meta.expectedLength > 0 && have > meta.expectedLength) { archive.delete(); return false }
        val req = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Encoding", "identity")
            .apply { if (have > 0) { header("Range", "bytes=$have-"); meta.etag?.let { header("If-Range", it) } } }.build()
        val meter = RateMeter()
        return http().newCall(req).execute().use { r ->
            val body = r.body
            val decision = RangeDecision.decide(have, r.code, r.header("Content-Range"), body?.contentLength() ?: -1, meta.expectedLength)
            val append: Boolean; val total: Long
            when (decision) {
                is RangeDecision.Complete -> return true
                is RangeDecision.RetryFresh -> { archive.delete(); return false }
                is RangeDecision.Fail -> throw HttpStatus(decision.code)
                is RangeDecision.Append -> { append = true; total = decision.total }
                is RangeDecision.Restart -> { append = false; total = decision.total }
            }
            if (body == null) throw IOException("empty body")
            val ctype = r.header("Content-Type").orEmpty()
            if (ctype.startsWith("text/html")) throw InstallError(
                "به‌جای فایل لینوکس یک صفحه وب برگشت (احتمالاً صفحه خطا، ورود یا فیلتر). منبع دانلود را بررسی کن.", "GET $url -> ${r.code} $ctype")
            if (total > 0 && total != meta.expectedLength || r.header("ETag") != meta.etag) {
                meta = meta.copy(expectedLength = total, etag = r.header("ETag") ?: meta.etag); meta.save(metaFile)
            }
            var done = if (append) have else 0L
            var lastEmit = 0L
            body.byteStream().use { input -> java.io.FileOutputStream(archive, append).use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf); if (n < 0) break
                    o.write(buf, 0, n); done += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit > 200) {
                        lastEmit = now
                        val bps = meter.update(done)
                        set(Phase.Download, TaskProgress("نصب موتور", Phase.Download.label,
                            fraction = if (total > 0) done.toFloat() / total else null, bytesDone = done, bytesTotal = total.coerceAtLeast(0),
                            bytesPerSec = bps, etaSec = if (total > 0) meter.eta(done, total) else null,
                            detail = if (append && done - have < (1 shl 20)) "ادامه دانلود از ${Fa.bytes(have)}" else "Debian 13 · arm64"))
                    }
                }
            } }
            if (total > 0 && done < total) throw IOException("connection closed at $done of $total bytes")
            if (total <= 0) { meta = meta.copy(expectedLength = done); meta.save(metaFile) }
            true
        }
    }

    /** linuxcontainers (and many mirrors) publish SHA256SUMS next to the file; null when there is none. */
    private fun fetchChecksum(url: String): String? = runCatching {
        val name = Uri.decode(url.substringAfterLast('/').substringBefore('?'))
        val sums = url.substringBeforeLast('/') + "/SHA256SUMS"
        http(15).newCall(Request.Builder().url(sums).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val text = r.body?.string()?.take(64_000).orEmpty()
            text.lineSequence().map { it.trim().split(Regex("\\s+"), limit = 2) }
                .firstOrNull { it.size == 2 && it[1].removePrefix("*") == name && it[0].length == 64 }?.get(0)?.lowercase()
        }
    }.getOrNull()

    private suspend fun verifyDownloaded(meta: ArchiveMeta) {
        if (meta.expectedLength > 0 && archive.length() != meta.expectedLength)
            throw IOException("size mismatch: ${archive.length()} != ${meta.expectedLength}")
        val fmt = RootfsArchive.detect(archive)
        if (!fmt.isArchive) {
            archive.delete(); metaFile.delete() // an HTML page or junk is never worth keeping
            RootfsArchive.decompress(java.io.ByteArrayInputStream(ByteArray(0)), fmt) // throws the Persian error for this format
        }
        val expected = meta.sha256 ?: return
        if (meta.verified) return
        val total = archive.length()
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L; var lastEmit = 0L
        archive.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                md.update(buf, 0, n); done += n
                val now = System.currentTimeMillis()
                if (now - lastEmit > 250) { lastEmit = now; currentCoroutineContext().ensureActive()
                    set(Phase.Download, TaskProgress("نصب موتور", "بررسی درستی فایل", fraction = done.toFloat() / total,
                        bytesDone = done, bytesTotal = total, detail = "SHA-256")) }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (got != expected) {
            archive.delete(); metaFile.delete() // provably corrupt: this is the one case we must download again
            throw InstallError("فایل دانلودشده خراب بود (کد بررسی SHA-256 نخواند) و پاک شد. «دوباره امتحان کن» را بزن تا از نو دانلود شود.",
                "sha256 expected=$expected got=$got size=$total")
        }
        meta.copy(verified = true).save(metaFile)
    }

    private suspend fun importArchive(uri: Uri) {
        val cr = ctx.contentResolver
        var name = "فایل"; var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                }
            }
        }
        val need = MIN_FREE_BYTES + size.coerceAtLeast(0)
        freeBytes().let { if (it < need) throw NoSpace(it, need) }
        val part = File(engineDir, "import.part")
        val input = runCatching { cr.openInputStream(uri) }.getOrNull()
            ?: throw InstallError("فایل انتخاب‌شده باز نشد. دوباره انتخابش کن.", "openInputStream($uri) = null")
        val meter = RateMeter()
        var done = 0L; var lastEmit = 0L
        input.use { i -> part.outputStream().use { o ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = i.read(buf); if (n < 0) break
                o.write(buf, 0, n); done += n
                val now = System.currentTimeMillis()
                if (now - lastEmit > 200) { lastEmit = now
                    set(Phase.Download, TaskProgress("نصب موتور", "کپی فایل از گوشی", fraction = if (size > 0) done.toFloat() / size else null,
                        bytesDone = done, bytesTotal = size.coerceAtLeast(0), bytesPerSec = meter.update(done), detail = name.take(48)))
                }
            }
        } }
        if (size > 0 && done != size) { part.delete(); throw InstallError("کپی فایل از گوشی ناقص ماند.", "copied $done of $size from $uri") }
        val fmt = RootfsArchive.detect(part)
        if (!fmt.isArchive) {
            part.delete()
            throw InstallError("«$name» آرشیو لینوکس نیست. یک فایل rootfs با پسوند tar.xz، tar.gz، tar.zst یا tar انتخاب کن.", "magic=${fmt.label} size=$done")
        }
        archive.delete()
        if (!part.renameTo(archive)) throw InstallError("ذخیره فایل واردشده ممکن نشد.", "rename $part -> $archive")
        ArchiveMeta(url = uri.toString(), source = "import", expectedLength = done, verified = true).save(metaFile)
    }

    // ---------------------------------------------------------------- extract / configure / bootstrap

    /** Counts compressed bytes read so extraction can show a real percentage. */
    private class CountingStream(inner: java.io.InputStream) : java.io.FilterInputStream(inner) {
        @Volatile var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    private suspend fun extract() {
        set(Phase.Extract, TaskProgress("نصب موتور", Phase.Extract.label, fraction = null, detail = "آماده‌سازی پوشه"))
        GuestFs.deleteTree(rootfs); rootfs.mkdirs()
        freeBytes().let { if (it < MIN_FREE_BYTES - archive.length()) throw NoSpace(it, MIN_FREE_BYTES - archive.length()) }
        val fmt = RootfsArchive.detect(archive)
        val size = archive.length().coerceAtLeast(1)
        val counting = CountingStream(archive.inputStream())
        val job = currentCoroutineContext()[Job]
        val stats = try {
            counting.use { raw ->
                RootfsArchive.extractTar(RootfsArchive.decompress(raw, fmt), rootfs, androidFs) { st, rel ->
                    if (st.entries % 300 == 0) {
                        job?.ensureActive()
                        set(Phase.Extract, TaskProgress("نصب موتور", Phase.Extract.label, fraction = counting.count.toFloat() / size,
                            itemsDone = st.entries, itemsUnit = "فایل", detail = rel.take(48)))
                    }
                }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: InstallError) { GuestFs.deleteTree(rootfs); throw e
        } catch (e: Throwable) {
            GuestFs.deleteTree(rootfs)
            val io = (e.message ?: "")
            if ("ENOSPC" in io || "No space" in io) throw e
            throw InstallError("باز کردن فایل لینوکس (${fmt.label}) نیمه‌کاره ماند؛ فایل احتمالاً ناقص یا خراب است. «حذف و دانلود دوباره» را بزن.",
                "after ${Fa.bytes(counting.count)} of ${Fa.bytes(size)}: $e", e)
        }
        if (stats.entries == 0) { GuestFs.deleteTree(rootfs)
            throw InstallError("فایل لینوکس خالی بود؛ چیزی برای باز کردن نداشت.", "format=${fmt.label} $stats") }
        try {
            RootfsArchive.hoistRealRoot(rootfs)
        } catch (e: InstallError) { GuestFs.deleteTree(rootfs); throw e }
        RootfsArchive.verifyRoot(rootfs)?.let { msg -> GuestFs.deleteTree(rootfs); throw InstallError(msg, "format=${fmt.label} $stats") }
    }

    private fun configure() {
        set(Phase.Provision, TaskProgress("نصب موتور", Phase.Provision.label, fraction = 0f, detail = "تنظیم شبکه و فایل‌های پیکربندی"))
        try {
            // Debian ships /etc/resolv.conf as a symlink to /run/systemd/resolve/stub-resolv.conf: replace it, never follow it
            GuestFs.writeText(rootfs, "etc/resolv.conf", "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
            GuestFs.writeText(rootfs, "etc/hosts", "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n")
            GuestFs.writeText(rootfs, "etc/apt/apt.conf.d/01-proot", "APT::Sandbox::User \"root\";\n")
            File(rootfs, "tmp").apply { mkdirs(); runCatching { Os.chmod(path, 0b1_111_111_111) } }
            File(rootfs, "root/projects").mkdirs()
            File(ctx.filesDir, "shm").mkdirs(); tmp.mkdirs()
            installAppScripts()
        } catch (e: Throwable) {
            throw InstallError("نوشتن فایل‌های تنظیم (شبکه و اسکریپت‌ها) داخل لینوکس ممکن نشد.", e.toString(), e)
        }
    }

    /** Writes the app's guest scripts (also re-run after an app update). */
    fun installAppScripts() {
        GuestFs.writeText(rootfs, "root/bootstrap.sh", ctx.assets.open("linux/bootstrap.sh").bufferedReader().readText())
    }

    /** Proves proot can start the guest shell before the long bootstrap, so its failure is named precisely. */
    private suspend fun smokeTest() {
        set(Phase.Provision, TaskProgress("نصب موتور", Phase.Provision.label, fraction = 0f, detail = "آزمایش اجرای لینوکس"))
        if (!GuestFs.exists(rootfs, "bin/bash") && !GuestFs.exists(rootfs, "usr/bin/bash")) {
            throw InstallError("برنامه bash در لینوکس پیدا نشد؛ این rootfs برای موتور مناسب نیست (Debian یا Ubuntu arm64 لازم است).", "missing /bin/bash")
        }
        val out = ArrayDeque<String>()
        val code = exec("echo engine-ok", timeoutSec = 90) { if (out.size >= 30) out.removeFirst(); out.addLast(it) }
        if (code != 0 || out.none { it.trim() == "engine-ok" }) {
            throw InstallError("موتور لینوکس (proot) روی این گوشی اجرا نشد، پس نصب ابزارها شروع نشد. دوباره بزن؛ اگر تکرار شد جزئیات را برای ما بفرست.",
                "smoke test exit=$code\n" + out.joinToString("\n"))
        }
    }

    private suspend fun provision() {
        // a retry after an app update must run the new scripts, not the ones written by the old version's configure()
        runCatching { installAppScripts() }
        var stage = "شروع"; var idx = 0; var count = 8; var sub = 0f; var last = ""
        val tail = ArrayDeque<String>()
        fun publish() {
            val frac = ((idx - 1).coerceAtLeast(0) + sub) / count
            set(Phase.Provision, TaskProgress("نصب موتور", Phase.Provision.label, fraction = frac.coerceIn(0f, 1f),
                itemsDone = (idx - 1).coerceAtLeast(0), itemsTotal = count, itemsUnit = "مرحله", detail = stage + (if (last.isNotBlank()) " — $last" else "")))
        }
        publish()
        val code = exec("bash /root/bootstrap.sh", timeoutSec = 3600, onStart = { bootstrapProc = it }) { line ->
            if (tail.size >= 40) tail.removeFirst(); tail.addLast(line.take(300))
            val st = ProgressParsers.stage(line); val apt = ProgressParsers.apt(line)
            when {
                st != null -> { idx = st.first; count = st.second; stage = st.third; sub = 0f; last = ""; publish() }
                apt != null -> {
                    // apt reports download then install; weight them 40/60 inside the stage
                    sub = if (apt.first == "dlstatus") apt.second * 0.4f else 0.4f + apt.second * 0.6f
                    last = line.split(':', limit = 4).getOrNull(3).orEmpty().take(60); publish()
                }
                line.startsWith("::") -> {}
                line.isNotBlank() -> { last = line.take(60); publish() }
            }
        }
        bootstrapProc = null
        if (code != 0) throw BootstrapFailed(stage, code, tail.joinToString("\n"))
    }

    /**
     * [guestEnv] = variables the command inside Linux sees (they must be put after `env -i`, which clears everything
     * inherited from the Android process). [cwd] is a guest path.
     */
    private fun prootCommand(cmd: String, cwd: String?, guestEnv: Map<String, String> = emptyMap()): List<String> {
        projects.mkdirs()
        val args = mutableListOf(
            proot.path, "--kill-on-exit", "--link2symlink", "-0",
            "-r", rootfs.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "${ctx.filesDir}/shm:/dev/shm",
            "-b", "${projects.path}:$GUEST_PROJECTS",
            "-w", cwd ?: "/root",
        )
        args += listOf("/usr/bin/env", "-i",
            "HOME=/root", "USER=root", "LANG=C.UTF-8", "TERM=xterm-256color", "SHELL=/bin/bash", "TMPDIR=/tmp",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.local/bin")
        guestEnv.forEach { (k, v) -> if (k.matches(Regex("[A-Z_][A-Z0-9_]*"))) args += "$k=$v" }
        args += listOf("/bin/bash", "-lc", cmd)
        return args
    }

    private fun hostEnv(pb: ProcessBuilder, env: Map<String, String>) = pb.environment().apply {
        put("PROOT_TMP_DIR", tmp.path)
        put("PROOT_LOADER", loader.path)
        put("LD_LIBRARY_PATH", ctx.applicationInfo.nativeLibraryDir)  // libtalloc.so / libandroid-shmem.so
        putAll(env)
    }

    /**
     * Runs a command, streaming every output line. Returns the exit code: [ProcessRunner.TIMEOUT] (124) after [timeoutSec],
     * [ProcessRunner.STALLED] (125) when [stallSec] > 0 and no line arrived for that long. A cancelled caller kills proot
     * (and, through --kill-on-exit, everything it started).
     */
    suspend fun exec(
        cmd: String, cwd: String? = null, timeoutSec: Long = 300, env: Map<String, String> = emptyMap(),
        onStart: (Process) -> Unit = {}, guestEnv: Map<String, String> = emptyMap(), stallSec: Long = 0,
        onLine: (String) -> Unit = {},
    ): Int {
        File(ctx.filesDir, "shm").mkdirs(); tmp.mkdirs() // proot's tmp is in cacheDir, which Android may clear
        val pb = ProcessBuilder(prootCommand(cmd, cwd, guestEnv))
        hostEnv(pb, env)
        return ProcessRunner.run(pb, timeoutSec, stallSec, onStart, onLine)
    }

    /** Long-lived process (opencode serve, a fallback terminal). The caller owns its lifetime. */
    fun spawn(cmd: String, cwd: String? = null, env: Map<String, String> = emptyMap(), guestEnv: Map<String, String> = emptyMap()): Process {
        File(ctx.filesDir, "shm").mkdirs(); tmp.mkdirs()
        val pb = ProcessBuilder(prootCommand(cmd, cwd, guestEnv)).redirectErrorStream(true)
        hostEnv(pb, env)
        return pb.start()
    }

    // ---------------------------------------------------------------- OpenCode

    /** Downloads (resumably), SRI-checks and unpacks the pinned OpenCode release into the guest. */
    private suspend fun installOpenCode() {
        val title = "نصب موتور"
        freeBytes().let { if (it < OpenCodeRelease.SIZE * 4) throw NoSpace(it, OpenCodeRelease.SIZE * 4) }
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try { if (downloadOpenCodeOnce()) break } catch (e: CancellationException) { throw e
            } catch (e: InstallError) { throw e
            } catch (e: IOException) {
                if (++attempt > 4) throw e
                set(Phase.OpenCode, TaskProgress(title, Phase.OpenCode.label, bytesDone = ocArchive.length(), bytesTotal = OpenCodeRelease.SIZE,
                    detail = "اتصال قطع شد؛ ادامه دانلود (تلاش ${Fa.num(attempt + 1)})"))
                delay(2000L * attempt)
            }
        }
        val total = ocArchive.length()
        var last = 0L
        val ok = OpenCodeInstaller.verifyIntegrity(ocArchive, OpenCodeRelease.INTEGRITY) { done ->
            val now = System.currentTimeMillis()
            if (now - last > 250) { last = now
                set(Phase.OpenCode, TaskProgress(title, "بررسی درستی فایل OpenCode", fraction = done.toFloat() / total, bytesDone = done, bytesTotal = total, detail = "SHA-512")) }
        }
        if (!ok) {
            ocArchive.delete()
            throw InstallError("فایل OpenCode دانلودشده خراب بود (کد بررسی SHA-512 نخواند) و پاک شد. «دوباره امتحان کن» را بزن.", "integrity mismatch ${OpenCodeRelease.TARBALL}")
        }
        val dest = GuestFs.resolve(rootfs, OpenCodeRelease.GUEST_BINARY, followLast = false)
        ocArchive.inputStream().use { input ->
            OpenCodeInstaller.extractBinary(input, dest) { n ->
                val now = System.currentTimeMillis()
                if (now - last > 250) { last = now
                    set(Phase.OpenCode, TaskProgress(title, "باز کردن OpenCode", fraction = (n.toFloat() / 212_651_000f).coerceAtMost(1f), detail = Fa.bytes(n))) }
            }
        }
        runCatching { Os.chmod(dest.path, 0b111_101_101) }
        val link = GuestFs.resolve(rootfs, OpenCodeRelease.GUEST_LINK, followLast = false)
        link.parentFile?.mkdirs()
        runCatching { java.nio.file.Files.deleteIfExists(link.toPath()) }
        Os.symlink("/" + OpenCodeRelease.GUEST_BINARY, link.path)
        ocArchive.delete()
    }

    /** One ranged request for the OpenCode tarball. True when the file is complete. */
    private suspend fun downloadOpenCodeOnce(): Boolean {
        val have = if (ocArchive.exists()) ocArchive.length() else 0L
        if (have == OpenCodeRelease.SIZE) return true
        if (have > OpenCodeRelease.SIZE) { ocArchive.delete(); return false }
        val req = Request.Builder().url(OpenCodeRelease.TARBALL).header("User-Agent", UA).header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val meter = RateMeter()
        return http().newCall(req).execute().use { r ->
            val body = r.body ?: throw IOException("empty body")
            val append = when (val d = OpenCodeInstaller.rangeDecision(have, r.code, r.header("Content-Range"), body.contentLength(), OpenCodeRelease.SIZE)) {
                is RangeDecision.Complete -> return true
                is RangeDecision.RetryFresh -> { ocArchive.delete(); return false }
                is RangeDecision.Fail -> throw InstallError("سرور npm پاسخ ${Fa.num(d.code)} داد و OpenCode دانلود نشد. اینترنت یا فیلترشکن را بررسی کن.",
                    "GET ${OpenCodeRelease.TARBALL} -> HTTP ${d.code}")
                is RangeDecision.Append -> true
                is RangeDecision.Restart -> false
            }
            var done = if (append) have else 0L
            var lastEmit = 0L
            body.byteStream().use { input -> java.io.FileOutputStream(ocArchive, append).use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf); if (n < 0) break
                    o.write(buf, 0, n); done += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit > 200) { lastEmit = now
                        val total = OpenCodeRelease.SIZE
                        set(Phase.OpenCode, TaskProgress("نصب موتور", "دانلود OpenCode ${OpenCodeRelease.VERSION}", fraction = done.toFloat() / total,
                            bytesDone = done, bytesTotal = total, bytesPerSec = meter.update(done), etaSec = meter.eta(done, total),
                            detail = "registry.npmjs.org"))
                    }
                }
            } }
            done == OpenCodeRelease.SIZE
        }
    }

    /** Runs `opencode --version` under proot; throws a Persian error when it does not print the pinned version. */
    private suspend fun verifyOpenCode() {
        set(Phase.Verify, TaskProgress("نصب موتور", Phase.Verify.label, fraction = null, detail = "opencode --version"))
        val v = openCodeVersion()
        if (v.first != OpenCodeRelease.VERSION) {
            if (v.first == null) steps.redoFrom(InstallSteps.Step.OpenCode)
            throw OpenCodeFailed(
                if (v.first == null) "OpenCode نصب شد ولی روی این گوشی اجرا نشد. «دوباره امتحان کن» را بزن؛ اگر تکرار شد جزئیات را بفرست."
                else "نسخه OpenCode نصب‌شده (${v.first}) با نسخه مورد انتظار (${OpenCodeRelease.VERSION}) یکی نیست.",
                "opencode --version ->\n" + v.second)
        }
    }

    /** (parsed version or null, raw output). */
    suspend fun openCodeVersion(): Pair<String?, String> {
        val out = StringBuilder()
        val code = runCatching { exec("opencode --version", timeoutSec = 120, guestEnv = mapOf("OPENCODE_DISABLE_AUTOUPDATE" to "1")) { out.appendLine(it) } }
            .getOrElse { if (it is CancellationException) throw it; out.append(it.toString()); -1 }
        return (if (code == 0) OpenCodeInstaller.parseVersion(out.toString()) else null) to "exit=$code\n" + out.toString().takeLast(2000)
    }

    /** Settings › "reinstall OpenCode": runs only the OpenCode + verify steps again. */
    fun reinstallOpenCode() {
        if (installJob?.isActive == true || !steps.done(InstallSteps.Step.Bootstrapped)) return
        steps.redoFrom(InstallSteps.Step.OpenCode); readyMarker.delete()
        startInstall(null)
    }
}
