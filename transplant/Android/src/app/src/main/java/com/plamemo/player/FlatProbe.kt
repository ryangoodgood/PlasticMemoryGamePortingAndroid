package com.plamemo.player

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.util.zip.Inflater

/**
 * 房间扁平包（model.bin + 无损 WebP）的 native 加载探针。
 * 只验证 Android 原生侧的解压 / JSON / WebP 解码路径与耗时，不参与渲染；
 * FlatEmoteRenderer 会复用同样的加载结果。
 */
object FlatProbe {
    private const val TAG = "PMEmote"

    private fun inflateZlib(src: ByteArray): ByteArray {
        val inf = Inflater()
        inf.setInput(src)
        val out = java.io.ByteArrayOutputStream(src.size * 4)
        val buf = ByteArray(64 * 1024)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0) {
                if (inf.needsInput() || inf.needsDictionary()) break
            } else out.write(buf, 0, n)
        }
        inf.end()
        return out.toByteArray()
    }

    private val CODES = arrayOf("aa","ab","ac","ad","ae","af","ag","ah","ai","aj","ak","al","am","ao","an")

    fun run(ctx: Context, code: String) {
        if (code == "all") {
            val t0 = SystemClock.uptimeMillis()
            for (c in CODES) run(ctx, c)
            Log.i(TAG, "flat: native all 15 suits total=${SystemClock.uptimeMillis() - t0}ms")
            return
        }
        if (code == "models") {
            // 架构用：15 套模型全量常驻（只解压/解析，不解码贴图）
            val t0 = SystemClock.uptimeMillis()
            val bundles = ArrayList<FlatBundle>()
            for (c in CODES) {
                val b0 = SystemClock.uptimeMillis()
                val b = FlatBundle.load(ctx, c)
                bundles.add(b)
                Log.i(TAG, "flat: model $c ${b.model.toString().length}B bundle=${b.textures.size} tex ${SystemClock.uptimeMillis() - b0}ms")
            }
            val t1 = SystemClock.uptimeMillis()
            val rt = Runtime.getRuntime()
            Log.i(TAG, "flat: models 15 resident total=${t1 - t0}ms heaps=${(rt.totalMemory() - rt.freeMemory()) / 1024 / 1024}MB kept=${bundles.size}")
            bundles.clear()
            return
        }
        val t0 = SystemClock.uptimeMillis()
        try {
            val base = "flat/$code/"
            val mb = ctx.assets.open(base + "model.bin").use { it.readBytes() }
            val t1 = SystemClock.uptimeMillis()
            val raw = inflateZlib(mb)
            val t2 = SystemClock.uptimeMillis()
            val json = JSONObject(String(raw, Charsets.UTF_8))
            val t3 = SystemClock.uptimeMillis()
            val textures = json.getJSONObject("textures")
            val names = textures.keys()
            var count = 0
            var texBytes = 0
            var decoded = 0L
            val detail = StringBuilder()
            while (names.hasNext()) {
                val slot = names.next()
                val tx = textures.getJSONObject(slot)
                val file = tx.getString("file")
                val b = ctx.assets.open(base + file).use { it.readBytes() }
                val d0 = SystemClock.uptimeMillis()
                val opt = BitmapFactory.Options().apply {
                    inPremultiplied = false
                    inScaled = false
                }
                val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, opt)
                    ?: throw IllegalStateException("decode failed $slot $file")
                val d1 = SystemClock.uptimeMillis()
                val w = tx.getInt("width")
                val h = tx.getInt("height")
                if (bmp.width != w || bmp.height != h) {
                    throw IllegalStateException("dims $slot: got ${bmp.width}x${bmp.height} want ${w}x$h")
                }
                if (detail.isNotEmpty()) detail.append(' ')
                detail.append("$slot:${w}x${h}:${d1 - d0}ms")
                count++
                texBytes += b.size
                decoded += d1 - d0
                bmp.recycle()
            }
            val t4 = SystemClock.uptimeMillis()
            Log.i(TAG, "flat: native probe $code model=${mb.size}B raw=${raw.size}B inflate=${t2 - t1}ms parse=${t3 - t2}ms " +
                "textures=$count texBytes=$texBytes decode=${t4 - t3}ms total=${t4 - t0}ms $detail")
        } catch (t: Throwable) {
            Log.e(TAG, "flat: native probe $code err ${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
