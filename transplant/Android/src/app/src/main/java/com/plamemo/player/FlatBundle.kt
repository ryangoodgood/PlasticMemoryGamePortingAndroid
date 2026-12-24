package com.plamemo.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.util.zip.Inflater

/** 房间扁平包数据层：model.bin(zlib JSON) + 原分辨率无损 WebP。 */
class FlatBundle(
    val code: String,
    val model: JSONObject,
    val textures: Map<String, TextureInfo>,
) {
    data class TextureInfo(val slot: String, val file: String, val width: Int, val height: Int, val icons: JSONObject)

    fun decodeTexture(ctx: Context, slot: String): Bitmap? {
        val t = textures[slot] ?: return null
        val bytes = ctx.assets.open("flat/$code/${t.file}").use { it.readBytes() }
        val opt = BitmapFactory.Options().apply { inPremultiplied = false; inScaled = false }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt) ?: return null
        if (bmp.width != t.width || bmp.height != t.height) { bmp.recycle(); return null }
        return bmp
    }

    companion object {
        private fun inflateZlib(src: ByteArray): ByteArray {
            val inf = Inflater(); inf.setInput(src)
            val out = java.io.ByteArrayOutputStream(src.size * 4)
            val buf = ByteArray(64 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) { if (inf.needsInput() || inf.needsDictionary()) break } else out.write(buf, 0, n)
            }
            inf.end()
            return out.toByteArray()
        }

        fun load(ctx: Context, code: String): FlatBundle {
            val mb = ctx.assets.open("flat/$code/model.bin").use { it.readBytes() }
            val raw = inflateZlib(mb)
            val model = JSONObject(String(raw, Charsets.UTF_8))
            val textures = HashMap<String, TextureInfo>()
            val tx = model.getJSONObject("textures")
            val keys = tx.keys()
            while (keys.hasNext()) {
                val slot = keys.next()
                val t = tx.getJSONObject(slot)
                textures[slot] = TextureInfo(
                    slot = slot,
                    file = t.getString("file"),
                    width = t.getInt("width"),
                    height = t.getInt("height"),
                    icons = t.optJSONObject("icons") ?: JSONObject(),
                )
            }
            return FlatBundle(code, model, textures)
        }
    }
}
