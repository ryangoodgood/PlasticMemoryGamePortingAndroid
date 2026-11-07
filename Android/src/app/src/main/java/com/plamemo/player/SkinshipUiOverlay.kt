package com.plamemo.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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

    init {
        setBackgroundColor(Color.TRANSPARENT)   // 必须透明：下面还有 GL 背景 + WebView 角色
        isClickable = false                     // 不消费触摸
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val s = minOf(width / 960f, height / 544f)
        if (s <= 0f) {
            postInvalidateOnAnimation()
            return
        }
        c.save()
        // 与 GL 的 viewS/viewX/viewY 同口径：舞台 960×544 等比居中，上下留黑边
        c.translate((width - 960f * s) / 2f, (height - 544f * s) / 2f)
        c.scale(s, s)
        renderer.paintSkinshipPanel(c)
        c.restore()
        // 面板 show 26 帧 / hide 21 帧 / 虚线 45ms 一帧，都靠这个每帧重画
        postInvalidateOnAnimation()
    }
}
