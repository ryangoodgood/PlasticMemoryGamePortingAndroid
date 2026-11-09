package com.plamemo.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * EX149 · 方案 A：房间面板（换装界面 + 选中框 + 衣装计数）改画在原生 Canvas 上。
 *
 * 为什么需要它：角色在 WebView 里，而 GLSurfaceView 是 SurfaceView —— 它的 Surface 由
 * SurfaceFlinger 单独合成、默认在窗口**之下**，所以 GL 画的 UI 永远可能被角色盖住
 * （EX147 在 GL 画气泡只露出白边就是这么来的）。普通 View 则与 WebView 在同一棵 RenderNode
 * 树里，加在它之后即画在角色之上（spike-overlay-a 实测通过）。
 *
 * 这里不消费触摸：事件继续落到 WebView 的 OnTouchListener → view.dispatchTouchEvent，
 * R/L、15 格、左下长按退出全部走原来的命中逻辑。
 */
class SkinshipUiOverlay(ctx: Context, private val renderer: StageRenderer) : View(ctx) {

    /**
     * 黑幕：把 16:9 舞台以外的信箱黑边**在角色之上**再盖一层纯黑。
     * 因为角色允许画到黑边里（stageclip 已改成可选的 clip-path），不盖的话腿上/头发会露在
     * 黑边区域里，很脏。GL 的 SurfaceView 永远在窗口之下，盖不住角色 —— 只能在这一层画。
     * `--ei barmask 0` 可关。
     */
    var barMask = true
    private val barPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    init {
        setBackgroundColor(Color.TRANSPARENT)   // 必须透明：下面还有 GL 背景 + WebView 角色
        isClickable = false                     // 不消费触摸
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val s = minOf(width / 960f, height / 544f)
        if (s <= 0f) return
        c.save()
        // 与 GL 的 viewS/viewX/viewY 同口径：舞台 960×544 等比居中，上下留黑边
        c.translate((width - 960f * s) / 2f, (height - 544f * s) / 2f)
        c.scale(s, s)
        renderer.paintSkinshipPanel(c)
        c.restore()
        // 2026-11-09：舞台外的信箱黑边盖黑幕（在角色之上），避免人物露在黑边里
        if (barMask) {
            val barY = (height - 544f * s) / 2f
            if (barY > 0.5f) {
                c.drawRect(0f, 0f, width.toFloat(), barY, barPaint)
                c.drawRect(0f, height - barY, width.toFloat(), height.toFloat(), barPaint)
            }
            val barX = (width - 960f * s) / 2f
            if (barX > 0.5f) {
                c.drawRect(0f, 0f, barX, height.toFloat(), barPaint)
                c.drawRect(width - barX, 0f, width.toFloat(), height.toFloat(), barPaint)
            }
        }
        // 2026-11-09（①②）：**不再无条件** postInvalidateOnAnimation。
        // 以前这里每帧都排一次重绘 ⇒ 房间稳态也在把整套 UI 重画一遍（EX149 之后的卡顿回归源）。
        // 现在由渲染器在"内容真的变了"时回调（setSkinUiInvalidator）触发重绘；
        // 静态部件走离屏缓存，稳态下这一层几乎零开销。
    }
}
