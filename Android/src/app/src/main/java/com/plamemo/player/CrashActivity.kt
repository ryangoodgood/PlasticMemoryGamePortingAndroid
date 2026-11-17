package com.plamemo.player

import android.app.Activity
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * EX421 崩溃页 —— **崩溃那一刻**弹出的错误日志（不是在下次启动）。
 *
 * 为什么单独一个 Activity、还要单独一个进程（AndroidManifest 里 `android:process=":crash"`）：
 * Android **不允许**第三方往系统那个「应用已停止运行」对话框里塞文本；那唯一的做法是我们自己起一个
 * 外观像系统弹窗的页面。而崩溃的进程随后会被系统（或我们自己）杀掉，同进程的 Activity 活不下来，
 * 所以必须丢到 `:crash` 进程里。日志从 `cache/crash_last.txt`（AppLog.crash 写的）读。
 *
 * 按钮：「复制日志」（写剪贴板）/「关闭」（关掉并删掉 crash_last.txt）。
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = runCatching {
            java.io.File(cacheDir, "crash_last.txt").readText(Charsets.UTF_8)
        }.getOrDefault("")

        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }

        val title = TextView(this).apply {
            setText("上次运行崩溃了（点「复制日志」可发给开发者）")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        val body = TextView(this).apply {
            setText(if (text.isBlank()) "（没有读到日志文件 cache/crash_last.txt）" else text.take(8000))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(18), dp(6), dp(18), dp(14))
        }
        val scroll = ScrollView(this).apply {
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(12), dp(6), dp(12), dp(12))
        }
        val copy = Button(this).apply {
            setText("复制日志")
            setOnClickListener {
                runCatching {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("plamemo-crash", text))
                }
                android.widget.Toast.makeText(this@CrashActivity, "日志已复制", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val close = Button(this).apply {
            setText("关闭")
            setOnClickListener {
                runCatching { java.io.File(cacheDir, "crash_last.txt").delete() }
                finish()
            }
        }
        buttons.addView(copy)
        buttons.addView(close)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        AppLog.i("Plamemo", "CrashActivity: 已显示崩溃日志（" + text.length + " 字符）")
    }
}
