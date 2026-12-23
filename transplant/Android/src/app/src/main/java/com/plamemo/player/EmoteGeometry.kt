package com.plamemo.player

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * eluna 导出的「几何帧」（A 方案：GL 实时绘制）。
 *
 * 二进制格式见 Android/eluna-jni/src/render.rs::export_geometry：
 *   magic "EMG2" | u32 version | u32 partCount | f32 union[4]
 *   u32 maskCount | (u32 part, u32 owner, u32 triCount, 顶点...) *
 *   u32 drawCount | (u32 part, i32 owner, u32 triCount, 顶点...) *
 *   顶点 = x,y,u,v,r,g,b,a（模型坐标）
 *
 * 顶点是模型坐标，绘制时按 (cx + x*zoom, cy + y*zoom) 映射到舞台像素。
 */
object EmoteGeometry {

    /** 一个绘制批次：同一张图集、同一遮罩（-1 表示不裁）。 */
    class Batch(
        val part: Int,
        val maskOwner: Int,
        val triCount: Int,
        val verts: FloatBuffer,
    )

    class Frame(
        val union: FloatArray,
        val maskBatches: List<Batch>,
        val drawBatches: List<Batch>,
    ) {
        val triangles: Int get() = drawBatches.sumOf { it.triCount }
    }

    fun load(path: String): Frame? = try {
        parse(File(path).readBytes())
    } catch (t: Throwable) {
        AppLog.e("PMEmote", "geometry load failed: " + path + " " + t)
        null
    }

    fun parse(bytes: ByteArray): Frame? {
        if (bytes.size < 20) return null
        if (bytes[0] != 0x45.toByte() || bytes[1] != 0x4D.toByte() ||
            bytes[2] != 0x47.toByte() || bytes[3] != 0x32.toByte()
        ) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(4)
        val version = buf.int
        if (version != 2) return null
        val parts = buf.int
        val union = FloatArray(4) { buf.float }
        if (parts < 0 || parts > 1_000_000) return null
        val nMask = buf.int
        // 范围校验（审查项 5）：count/长度不信任文件头，避免负 count 或越界读把解析器打崩
        if (nMask < 0 || nMask > buf.remaining() / 12) return null
        val masks = ArrayList<Batch>(nMask)
        for (i in 0 until nMask) {
            val part = buf.int
            val owner = buf.int
            val n = buf.int
            if (n < 0 || n.toLong() * 24 > buf.remaining() / 4) return null
            masks.add(Batch(part, owner, n, sliceVerts(buf, n)))
        }
        if (buf.remaining() < 4) return null
        val nDraw = buf.int
        if (nDraw < 0 || nDraw > buf.remaining() / 12) return null
        val draws = ArrayList<Batch>(nDraw)
        for (i in 0 until nDraw) {
            val part = buf.int
            val owner = buf.int
            val n = buf.int
            if (n < 0 || n.toLong() * 24 > buf.remaining() / 4) return null
            draws.add(Batch(part, owner, n, sliceVerts(buf, n)))
        }
        AppLog.i(
            "PMEmote",
            "geometry: parts=" + parts + " masks=" + nMask + " draws=" + nDraw +
                " tris=" + draws.sumOf { it.triCount },
        )
        return Frame(union, masks, draws)
    }

    private fun sliceVerts(buf: ByteBuffer, triCount: Int): FloatBuffer {
        val count = triCount * 24
        val arr = FloatArray(count)
        for (i in 0 until count) arr[i] = buf.float
        val fb = FloatBuffer.allocate(count)
        fb.put(arr)
        fb.position(0)
        return fb
    }

    /** 把一批三角形的 x/y 从模型坐标换成舞台像素，返回写入的 float 个数。 */
    fun toStage(batch: Batch, cx: Float, cy: Float, zoom: Float, out: FloatArray): Int {
        val src = batch.verts
        src.position(0)
        var o = 0
        val n = batch.triCount * 3
        for (i in 0 until n) {
            out[o++] = cx + src.get() * zoom
            out[o++] = cy + src.get() * zoom
            out[o++] = src.get()
            out[o++] = src.get()
            out[o++] = src.get()
            out[o++] = src.get()
            out[o++] = src.get()
            out[o++] = src.get()
        }
        return o
    }
}