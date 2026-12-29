package ir.opencodeapp.progress

import kotlin.math.roundToInt

/**
 * One progress model for every long task (engine download/extract/provision, export, voiceover).
 * fraction == null means indeterminate; [stage]/[stageCount] gives the step counter of a multi-step job.
 */
data class TaskProgress(
    val title: String,
    val stage: String = "",
    val fraction: Float? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val bytesPerSec: Double = 0.0,
    val etaSec: Long? = null,
    val itemsDone: Int = 0,
    val itemsTotal: Int = 0,
    val itemsUnit: String = "",
    val stepIndex: Int = 0,
    val stepCount: Int = 0,
    val detail: String = "",
    val status: Status = Status.Running,
    val error: String? = null,
) {
    enum class Status { Running, Done, Failed, Cancelled }
    val running get() = status == Status.Running
    val percent: Int? get() = fraction?.let { (it.coerceIn(0f, 1f) * 100).roundToInt() }
}

/** Tracks throughput with a smoothed rate so the MB/s and ETA don't jitter. */
class RateMeter(private val now: () -> Long = { System.nanoTime() }) {
    private var lastT = now(); private var lastBytes = 0L; private var ema = 0.0
    fun update(bytes: Long): Double {
        val t = now(); val dt = (t - lastT) / 1e9
        if (dt >= 0.4) {
            val inst = (bytes - lastBytes) / dt
            ema = if (ema == 0.0) inst else ema * 0.7 + inst * 0.3
            lastT = t; lastBytes = bytes
        }
        return ema
    }
    fun eta(done: Long, total: Long): Long? = if (ema > 1 && total > done) ((total - done) / ema).toLong() else null
}

object Fa {
    private const val DIGITS = "۰۱۲۳۴۵۶۷۸۹"
    /** Latin digits → Persian digits (also the decimal point → '٫'). */
    fun digits(s: String): String = buildString(s.length) {
        for (c in s) append(when (c) { in '0'..'9' -> DIGITS[c - '0']; '.' -> '٫'; else -> c })
    }
    fun num(n: Number): String = digits(n.toString())

    fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> digits("%.1f".format(java.util.Locale.US, b / 1073741824.0)) + " گیگابایت"
        b >= 1L shl 20 -> digits("%.1f".format(java.util.Locale.US, b / 1048576.0)) + " مگابایت"
        b >= 1024 -> digits((b / 1024).toString()) + " کیلوبایت"
        else -> digits(b.toString()) + " بایت"
    }
    fun rate(bps: Double): String = when {
        bps >= 1048576 -> digits("%.1f".format(java.util.Locale.US, bps / 1048576.0)) + " مگ/ثانیه"
        else -> digits((bps / 1024).roundToInt().toString()) + " کیلو/ثانیه"
    }

    /** "۴۵٫۲ از ۱۰۰٫۴ مگابایت": both numbers in the total's unit, the unit written once. */
    fun bytesOf(done: Long, total: Long): String {
        val (div, unit) = when {
            total >= 1L shl 30 -> 1073741824.0 to "گیگابایت"
            total >= 1L shl 20 -> 1048576.0 to "مگابایت"
            else -> 1024.0 to "کیلوبایت"
        }
        fun f(v: Long) = digits("%.1f".format(java.util.Locale.US, v / div))
        return "${f(done)} از ${f(total)} $unit"
    }
    fun duration(sec: Long): String = when {
        sec < 60 -> digits(sec.toString()) + " ثانیه"
        sec < 3600 -> digits((sec / 60).toString()) + " دقیقه" + (if (sec % 60 >= 10 && sec < 600) " و " + digits((sec % 60).toString()) + " ثانیه" else "")
        else -> digits((sec / 3600).toString()) + " ساعت و " + digits((sec % 3600 / 60).toString()) + " دقیقه"
    }

    /** "۵ دقیقه پیش", "دیروز", ... */
    fun relative(ts: Long, now: Long = System.currentTimeMillis()): String {
        val s = (now - ts) / 1000
        return when {
            s < 45 -> "همین حالا"
            s < 3600 -> digits(((s + 30) / 60).coerceAtLeast(1).toString()) + " دقیقه پیش"
            s < 86400 -> digits((s / 3600).toString()) + " ساعت پیش"
            s < 2 * 86400 -> "دیروز"
            s < 7 * 86400 -> digits((s / 86400).toString()) + " روز پیش"
            s < 30 * 86400 -> digits((s / (7 * 86400)).toString()) + " هفته پیش"
            else -> digits((s / (30 * 86400)).toString()) + " ماه پیش"
        }
    }
}

/** Parsers for the progress lines our scripts print. */
object ProgressParsers {
    private val frameRe = Regex("""(?:frame|فریم)\s*(\d+)\s*/\s*(\d+)""")
    private val voRe = Regex("""ووس‌اوور\s*(\d+)\s*/\s*(\d+)""")

    /** "frame 120/300" (render.mjs) or "فریم 120 / 300" (WebView fallback). */
    fun frames(line: String): Pair<Int, Int>? = frameRe.find(line)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    fun voiceover(line: String): Pair<Int, Int>? = voRe.find(line)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    /** APT::Status-Fd lines: "dlstatus:3:42.5:Retrieving file 3 of 70" / "pmstatus:pkg:61.2:Unpacking pkg". */
    fun apt(line: String): Pair<String, Float>? {
        val p = line.split(':', limit = 4)
        if (p.size < 4 || (p[0] != "dlstatus" && p[0] != "pmstatus")) return null
        val pct = p[2].toFloatOrNull() ?: return null
        return p[0] to (pct / 100f).coerceIn(0f, 1f)
    }

    /** bootstrap.sh stage markers: "::stage 3/8 Persian fonts". */
    private val stageRe = Regex("""^::stage\s+(\d+)/(\d+)\s+(.*)$""")
    fun stage(line: String): Triple<Int, Int, String>? = stageRe.find(line.trim())?.let {
        Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
    }
}
