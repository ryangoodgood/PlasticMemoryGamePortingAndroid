package com.plamemo.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * EX254：拖动拖尾专用 Surface。
 *
 * 为什么不用普通 View / 页面 canvas：实测触摸手势期间，WebView 页面（DOM/canvas/GL 帧内）与
 * 普通 View overlay 的额外绘制都进不了最终合成画面；只有独立 Surface（setZOrderOnTop）
 * 由 SurfaceFlinger 单独合成，才能稳定压在 WebView 之上。
 *
 * 透明：holder.setFormat(TRANSLUCENT)，每帧先 CLEAR 再画粒子；不消费触摸。
 * 用 Choreographer 在 UI 线程逐帧画（不另起线程，避免 lockCanvas 与生命周期竞争）。
 */
class SkinshipDragFxView(ctx: Context, private val renderer: StageRenderer) :
    SurfaceView(ctx), SurfaceHolder.Callback {

    @Volatile private var running = false
    private var lastActive = false
    private var cleared = false

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            try { drawOnce() } catch (t: Throwable) { android.util.Log.e("Plamemo", "dragfx canvas err", t) }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        isClickable = false
        isFocusable = false
        setWillNotDraw(true)
    }

    override fun surfaceCreated(h: SurfaceHolder) {
        android.util.Log.i("Plamemo", "dragfx surface created " + width + "x" + height)
        running = true
        cleared = false
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(h: SurfaceHolder) {
        running = false
    }

    private fun drawOnce() {
        renderer.dragFxTick()
        val active = renderer.dragFxActive()
        if (active && !lastActive) android.util.Log.i("Plamemo", "dragfx surface active")
        if (!active && cleared && !lastActive) return
        var c: Canvas? = null
        try {
            c = holder.lockCanvas()
            if (c == null && active) android.util.Log.e("Plamemo", "dragfx lockCanvas null active=" + active)
            if (c != null) {
                c.drawColor(0, PorterDuff.Mode.CLEAR)
                if (active) renderer.drawSkinshipDragFxSurface(c, width, height)
            }
        } finally {
            if (c != null) runCatching { holder.unlockCanvasAndPost(c) }
        }
        cleared = !active
        lastActive = active
    }
}
