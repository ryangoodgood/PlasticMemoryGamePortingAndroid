package com.plamemo.player

import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * EX276：把日志**同时写进包内 cache**（默认 `/data/data/com.plamemo.player/cache/app.log`）。
 *
 * 为什么：这一轮"UI 缺块"是偶发的，事后复现不了，只靠 logcat（环形缓冲、几分钟就滚掉）
 * 追不到。落盘后不需要 adb 一直连着，出问题后随时取：
 *
 * ```
 * adb shell run-as com.plamemo.player ls -l cache
 * adb shell run-as com.plamemo.player cat cache/app.log
 * adb pull /sdcard/...            # 或先 cat 到 stdout 再重定向
 * ```
 *
 * 约定：单文件上限 8 MB，超了滚成 `app.log.1`（只留一份备份，总占用 ≤16 MB）。
 * **每行 flush**：崩在下一行之前也不丢已经写下的内容。
 * 只替换了 `android.util.Log.i/w/e` 三处调用点，语义（tag/message/throwable）保持不变。
 */
object AppLog {
    private const val MAX_BYTES = 8L * 1024 * 1024
    private var out: BufferedWriter? = null
    private var file: File? = null
    private var size = 0L
    private val lock = Any()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /**
     * EX400（用户："把日志改为最近 200 条，一旦有问题就能捕获"）：内存里留一圈**最近 200 行**。
     * ① 崩溃时把这一圈整段写进 app.log（栈之后）；
     * ② 每 25 行把它覆写到 `cache/recent.log` —— 一小份、永远是最新的，adb 一拉就能看，
     *    不用在 8 MB 的 app.log 里翻。
     */
    private const val RING_MAX = 200
    private val ring = ArrayDeque<String>(RING_MAX + 8)
    private var ringWrote = 0
    private val ringFile: File? get() = file?.let { File(it.parentFile, "recent.log") }

    /** 最近 n 行（新的在后） */
    fun recent(n: Int = RING_MAX): List<String> = synchronized(lock) { ring.takeLast(n) }

    private fun ringAdd(line: String) {
        synchronized(lock) {
            ring.addLast(line)
            while (ring.size > RING_MAX) ring.removeFirst()
            ringWrote++
            if (ringWrote >= 25) { ringWrote = 0; flushRingFile() }
        }
    }

    private fun flushRingFile() {
        val f = ringFile ?: return
        try {
            f.writeText(ring.joinToString(""))
        } catch (t: Throwable) {
            // 写不出来不影响游戏
        }
    }


    // ===== EX502：**绘制输出模式**（独立日志；默认关）=====
    /**
     * 用户 2026-11-22："加一个绘制输出模式，默认关闭，开启后输出每帧画了什么、哪些部件、在什么位置"。
     *
     * 落**独立文件** `cache/draw.log`（不写 app.log、不进 logcat、不进 recent.log），
     * 上限 16 MB 滚一份 `draw.log.1`。开关：`--ei drawlog 1`（StageRenderer.drawLogOn）。
     */
    private var drawOut: BufferedWriter? = null
    private var drawFile: File? = null
    private var drawSize = 0L
    private const val DRAW_MAX = 16L * 1024 * 1024
    @Volatile
    var drawPath: String? = null
        private set

    /** 打开/关闭绘制日志（`--ei drawlog 1`）。开着才建文件，关掉立刻 flush。 */
    fun setDrawLog(on: Boolean) {
        synchronized(lock) {
            try {
                if (on) {
                    if (drawOut != null) return
                    val f0 = file?.parentFile ?: return
                    val f = File(f0, "draw.log")
                    drawFile = f
                    drawSize = if (f.exists()) f.length() else 0L
                    val w = BufferedWriter(FileWriter(f, true), 32 * 1024)
                    drawOut = w
                    drawPath = f.absolutePath
                    w.write("\n===== draw log start " + fmt.format(Date()) + " =====\n")
                    w.flush()
                } else {
                    drawOut?.flush()
                    drawOut?.close()
                    drawOut = null
                    drawPath = null
                }
            } catch (t: Throwable) {
                drawOut = null
                Log.w("AppLog", "draw log 开关失败: " + t)
            }
        }
    }

    /** 绘制模式专用：只写 `cache/draw.log`（不做时间戳/线程名，省体积） */
    fun draw(line: String) {
        synchronized(lock) {
            val w = drawOut ?: return
            try {
                w.write(line + "\n")
                w.flush()
                drawSize += line.length + 1
                if (drawSize > DRAW_MAX) {
                    w.close()
                    drawOut = null
                    val f = drawFile
                    if (f != null) {
                        val bak = File(f.parentFile, "draw.log.1")
                        if (bak.exists()) bak.delete()
                        f.renameTo(bak)
                    }
                }
            } catch (t: Throwable) {
                drawOut = null
            }
        }
    }

    /**
     * EX509（用户：「以 1 分钟的绘制为范围，差不多就是 60×帧数条」）：
     * 满 1 分钟（3600 帧）就把 draw.log 滚成 draw.log.1、开一份新的 —— 文件里永远是**最近一分钟**。
     */
    fun rotateDrawLog() {
        synchronized(lock) {
            try {
                drawOut?.flush(); drawOut?.close(); drawOut = null
                val f = drawFile
                if (f != null && f.exists()) {
                    val bak = File(f.parentFile, "draw.log.1")
                    if (bak.exists()) bak.delete()
                    f.renameTo(bak)
                }
                val f0 = file?.parentFile ?: return
                val nf = File(f0, "draw.log")
                drawFile = nf
                drawSize = 0L
                val w = BufferedWriter(FileWriter(nf, true), 32 * 1024)
                drawOut = w
                w.write("===== draw window start (1 min) " + fmt.format(Date()) + " =====\n"); w.flush()
            } catch (t: Throwable) { drawOut = null }
        }
    }

    /** 绘制日志是否开着（省掉调用侧的字符串拼接） */
    val drawOn: Boolean get() = drawOut != null

    /** 当前日志文件绝对路径（给日志/界面显示用） */
    @Volatile
    var path: String? = null
        private set

    /** 在 Application/Activity 起来时调一次；传 `cacheDir` 即可 */
    fun init(dir: File) {
        synchronized(lock) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, "app.log")
                file = f
                size = if (f.exists()) f.length() else 0L
                // 上次的运行留个分隔，方便区分"这一次"和"上一次"
                val w = BufferedWriter(FileWriter(f, true), 8 * 1024)
                out = w
                path = f.absolutePath
                w.write("\n===== app start " + fmt.format(Date()) + " =====\n")
                w.flush()
                size = f.length()
            } catch (t: Throwable) {
                out = null
                Log.w("AppLog", "init 失败: " + t)
            }
        }
    }

    private fun rollIfNeeded() {
        val f = file ?: return
        if (size <= MAX_BYTES) return
        try {
            out?.flush()
            out?.close()
            val bak = File(f.parentFile, "app.log.1")
            if (bak.exists()) bak.delete()
            f.renameTo(bak)
            val w = BufferedWriter(FileWriter(f, true), 8 * 1024)
            out = w
            size = 0L
            w.write("===== rolled at " + fmt.format(Date()) + "（上一份 app.log.1）=====\n")
            w.flush()
        } catch (t: Throwable) {
            Log.w("AppLog", "roll 失败: " + t)
        }
    }

    private fun write(level: Char, tag: String, msg: String, tr: Throwable?) {
        // 每 256 帧一行的"帧耗时"只留在 logcat：写盘只会把有用的诊断淹掉
        if (msg.startsWith("frame: n=")) return
        synchronized(lock) {
            val w = out ?: return
            try {
                val t = Thread.currentThread()
                val line = StringBuilder(160)
                    .append(fmt.format(Date())).append(' ').append(level).append('/').append(tag)
                    .append(" [").append(t.name).append("] ").append(msg).append('\n')
                if (tr != null) {
                    line.append("    ").append(tr.javaClass.name).append(": ").append(tr.message).append('\n')
                    for (e in tr.stackTrace.take(12)) line.append("      at ").append(e).append('\n')
                }
                w.write(line.toString())
                w.flush()
                size += line.length
                ringAdd(line.toString())
                rollIfNeeded()
            } catch (t: Throwable) {
                // 写盘失败不要影响游戏
                out = null
            }
        }
    }

    /**
     * EX399：**崩溃日志**。与 [e] 的区别是栈帧不限 12 层（最多 40）、并把 cause 链一起写下来 ——
     * 未捕获异常由 `MainActivity` 装的那个 handler 调这里，落到同一个 `cache/app.log`。
     */
    fun crash(tag: String, msg: String, tr: Throwable?) {
        Log.e(tag, msg, tr)
        synchronized(lock) {
            val w = out ?: return
            try {
                val t = Thread.currentThread()
                val sb = StringBuilder(1024)
                sb.append(fmt.format(Date())).append(" E/").append(tag)
                    .append(" [").append(t.name).append("] ").append(msg).append('\n')
                if (tr != null) {
                    sb.append("    ").append(tr.javaClass.name).append(": ").append(tr.message).append('\n')
                    for (e in tr.stackTrace.take(40)) sb.append("      at ").append(e).append('\n')
                    var c = tr.cause
                    var n = 0
                    while (c != null && n++ < 5) {
                        sb.append("    caused by ").append(c.javaClass.name).append(": ")
                            .append(c.message).append('\n')
                        c = c.cause
                    }
                }
                sb.append("---- 最近 ").append(ring.size).append(" 条日志 ----\n")
                for (l in ring) sb.append(l)
                sb.append("---- 最近日志结束 ----\n")
                w.write(sb.toString())
                w.flush()
                size += sb.length
                // EX420（用户：「加一个看门狗，在程序错误退出后显示错误日志」）：
                // 另存一份**独立的单文件**，下次启动由 MainActivity 读它弹窗（app.log 是滚动的，不适合直接当提示源）。
                runCatching {
                    val f = crashFile()
                    if (f != null) {
                        f.writeText(sb.toString().take(12000), Charsets.UTF_8)
                    }
                }
                flushRingFile()
                rollIfNeeded()
            } catch (t: Throwable) {
                out = null
            }
        }
    }

    /** EX420/421：上一次崩溃的独立记录（`cache/crash_last.txt`，由 `:crash` 进程的 CrashActivity 读并删除） */
    private fun crashFile(): java.io.File? {
        val p = path ?: return null
        val dir = java.io.File(p).parentFile ?: return null
        return java.io.File(dir, "crash_last.txt")
    }

    fun i(tag: String, msg: String) { Log.i(tag, msg); write('I', tag, msg, null) }
    fun i(tag: String, msg: String, tr: Throwable) { Log.i(tag, msg, tr); write('I', tag, msg, tr) }
    fun w(tag: String, msg: String) { Log.w(tag, msg); write('W', tag, msg, null) }
    fun w(tag: String, msg: String, tr: Throwable) { Log.w(tag, msg, tr); write('W', tag, msg, tr) }
    fun e(tag: String, msg: String) { Log.e(tag, msg); write('E', tag, msg, null) }
    fun e(tag: String, msg: String, tr: Throwable) { Log.e(tag, msg, tr); write('E', tag, msg, tr) }
}
