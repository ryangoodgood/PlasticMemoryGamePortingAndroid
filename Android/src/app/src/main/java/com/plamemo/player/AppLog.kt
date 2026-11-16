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
                w.write(sb.toString())
                w.flush()
                size += sb.length
                rollIfNeeded()
            } catch (t: Throwable) {
                out = null
            }
        }
    }

    fun i(tag: String, msg: String) { Log.i(tag, msg); write('I', tag, msg, null) }
    fun i(tag: String, msg: String, tr: Throwable) { Log.i(tag, msg, tr); write('I', tag, msg, tr) }
    fun w(tag: String, msg: String) { Log.w(tag, msg); write('W', tag, msg, null) }
    fun w(tag: String, msg: String, tr: Throwable) { Log.w(tag, msg, tr); write('W', tag, msg, tr) }
    fun e(tag: String, msg: String) { Log.e(tag, msg); write('E', tag, msg, null) }
    fun e(tag: String, msg: String, tr: Throwable) { Log.e(tag, msg, tr); write('E', tag, msg, tr) }
}
