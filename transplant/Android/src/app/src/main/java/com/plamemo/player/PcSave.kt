package com.plamemo.player

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar

/**
 * PC 版存档（引擎 backup.psb / BackupManager）读写。
 *
 * ## 格式来源（照抄，不新增字段）
 *  - 结构定义 = assets/config/backup.psb.m.json（原样拷自 GUI/资源/config/backup.psb.m.json，
 *    即脚本 ::Struct(backupData, "gamedata0") 的数据）。
 *  - 类型码到字节宽度见 TYPES；推导过程见 work/pc_save_format.md 第 2 节（已在 72 条 PC 存档上验收）。
 *  - 目录/文件名 = PC 实测：save/0000/savedata_00.bin（systemdata）、
 *    save/0001/savedata_00.bin ...（每文件 6 条 gamedata0）。见 work/save_impl_notes.md。
 *  - 每条 gamedata0 = 64,171 B；systemdata = 67,725 B；缩略图 178x100 RGB24（53,400 B）。
 *
 * ## 本类只做“字节 <-> Map”与文件落盘，不决定业务字段
 *  业务字段映射在 MainActivity：storage/target/point/text/title/flags 等
 *  逐条对应 envplayer.nut:5434-5480 getSaveData()。
 */
object PcSave {
    const val GAME_RECORD = 64171
    const val SYSTEM_RECORD = 67725
    const val PAGE_SIZE = 6                // SAVEDATA_PAGESIZE = 6（work/_m2.txt saveSystem）
    const val MANUAL_PAGES = 10
    const val AUTO_PAGES = 10
    const val AUTO_START = MANUAL_PAGES * PAGE_SIZE   // 60 = dataCount
    const val THUMB_W = 178
    const val THUMB_H = 100
    const val THUMB_BYTES = THUMB_W * THUMB_H * 3

    /**
     * 类型码到宽度/读写。宽度是 PC 实测定死的（work/pc_save_format.md 第 2 节）：
     *  1 bool 1B / 2 int8 1B / 3 int16 2B / 4 int32 4B / 5 float32 4B /
     *  6 utf8 N+1 / 7 utf16le (N+1)*2 / 8 内嵌结构 / 9 位数组 ceil(N/8) /
     *  10 字节数组 N / 16 结构数组 count*size
     */
    object TYPES {
        const val BOOL = 1; const val I8 = 2; const val I16 = 3; const val I32 = 4
        const val F32 = 5; const val UTF8 = 6; const val UTF16 = 7; const val STRUCT = 8
        const val BITS = 9; const val BYTES = 10; const val ARRAY = 16
    }

    data class Field(val name: String, val type: Int, val n: Int, val sub: String)

    class Schema(raw: JSONObject) {
        private val structs = LinkedHashMap<String, List<Field>>()
        private val sizeCache = HashMap<String, Int>()

        init {
            val names = raw.keys().asSequence().toList()
            for (sn in names) {
                val o = raw.optJSONObject(sn) ?: continue
                // PSB 序列化按字段名字母序（work/pc_save_format.md 3.1 已用 4 个锚点验证）
                val fields = o.keys().asSequence().sorted().map { fn ->
                    val a = o.getJSONArray(fn)
                    val t = a.getInt(0)
                    var n = 0
                    var sub = ""
                    if (a.length() > 1) {
                        if (t == TYPES.STRUCT || t == TYPES.ARRAY) sub = a.getString(1)
                        else n = a.getInt(1)
                        if (t == TYPES.ARRAY && a.length() > 2) n = a.getInt(2)
                    }
                    Field(fn, t, n, sub)
                }.toList()
                structs[sn] = fields
            }
        }

        fun has(name: String) = structs.containsKey(name)
        fun fields(name: String): List<Field> = structs[name] ?: emptyList()

        fun size(name: String): Int {
            sizeCache[name]?.let { return it }
            var total = 0
            for (f in fields(name)) total += when (f.type) {
                TYPES.BOOL, TYPES.I8 -> 1
                TYPES.I16 -> 2
                TYPES.I32, TYPES.F32 -> 4
                TYPES.UTF8 -> f.n + 1
                TYPES.UTF16 -> (f.n + 1) * 2
                TYPES.STRUCT -> size(f.sub)
                TYPES.ARRAY -> f.n * size(f.sub)
                TYPES.BITS -> (f.n + 7) / 8
                TYPES.BYTES -> f.n
                else -> 0
            }
            sizeCache[name] = total
            return total
        }

        fun write(name: String, values: Map<String, Any?>, buf: ByteBuffer, off: Int) {
            var p = off
            for (f in fields(name)) {
                if (f.type == TYPES.STRUCT) {
                    @Suppress("UNCHECKED_CAST")
                    val m = values[f.name] as? Map<String, Any?> ?: emptyMap()
                    write(f.sub, m, buf, p)
                    p += size(f.sub)
                    continue
                }
                if (f.type == TYPES.ARRAY) {
                    @Suppress("UNCHECKED_CAST")
                    val list = values[f.name] as? List<Map<String, Any?>> ?: emptyList()
                    val es = size(f.sub)
                    for (i in 0 until f.n) {
                        val m = list.getOrNull(i) ?: emptyMap()
                        write(f.sub, m, buf, p + i * es)
                    }
                    p += f.n * es
                    continue
                }
                when (f.type) {
                    TYPES.BOOL, TYPES.I8 -> buf.put(p, asLong(values[f.name]).toByte())
                    TYPES.I16 -> buf.putShort(p, asLong(values[f.name]).toShort())
                    TYPES.I32 -> buf.putInt(p, asLong(values[f.name]).toInt())
                    TYPES.F32 -> buf.putFloat(p, asDouble(values[f.name]).toFloat())
                    TYPES.UTF8 -> {
                        val b = asString(values[f.name]).toByteArray(Charsets.UTF_8)
                        val n = minOf(b.size, f.n)              // 末尾恒留 1 个 NUL（缓冲已清零）
                        for (i in 0 until n) buf.put(p + i, b[i])
                    }
                    TYPES.UTF16 -> {
                        val s = asString(values[f.name])
                        val n = minOf(s.length, f.n)
                        for (i in 0 until n) buf.putChar(p + i * 2, s[i])
                    }
                    TYPES.BITS -> {
                        @Suppress("UNCHECKED_CAST")
                        val bits = values[f.name] as? BooleanArray
                        if (bits != null) for (i in 0 until minOf(f.n, bits.size)) {
                            if (bits[i]) buf.put(p + (i shr 3), (buf.get(p + (i shr 3)).toInt() or (1 shl (i and 7))).toByte())
                        }
                    }
                    TYPES.BYTES -> {
                        val b = values[f.name] as? ByteArray
                        if (b != null) for (i in 0 until minOf(f.n, b.size)) buf.put(p + i, b[i])
                    }
                }
                p += when (f.type) {
                    TYPES.BOOL, TYPES.I8 -> 1
                    TYPES.I16 -> 2
                    TYPES.I32, TYPES.F32 -> 4
                    TYPES.UTF8 -> f.n + 1
                    TYPES.UTF16 -> (f.n + 1) * 2
                    TYPES.BITS -> (f.n + 7) / 8
                    TYPES.BYTES -> f.n
                    else -> 0
                }
            }
        }

        fun read(name: String, buf: ByteBuffer, off: Int): LinkedHashMap<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            var p = off
            for (f in fields(name)) {
                when (f.type) {
                    TYPES.STRUCT -> { out[f.name] = read(f.sub, buf, p); p += size(f.sub) }
                    TYPES.ARRAY -> {
                        val es = size(f.sub)
                        val l = ArrayList<Map<String, Any?>>(f.n)
                        for (i in 0 until f.n) l.add(read(f.sub, buf, p + i * es))
                        out[f.name] = l
                        p += f.n * es
                    }
                    else -> {
                        out[f.name] = when (f.type) {
                            TYPES.BOOL -> buf.get(p).toInt() != 0
                            TYPES.I8 -> buf.get(p).toInt()
                            TYPES.I16 -> buf.getShort(p).toInt() and 0xFFFF
                            TYPES.I32 -> buf.getInt(p)
                            TYPES.F32 -> buf.getFloat(p)
                            TYPES.UTF8 -> readUtf8(buf, p, f.n + 1)
                            TYPES.UTF16 -> readUtf16(buf, p, f.n + 1)
                            TYPES.BITS -> BooleanArray(f.n) { i ->
                                (buf.get(p + (i shr 3)).toInt() and (1 shl (i and 7))) != 0
                            }
                            TYPES.BYTES -> ByteArray(f.n) { buf.get(p + it) }
                            else -> 0
                        }
                        p += when (f.type) {
                            TYPES.BOOL, TYPES.I8 -> 1
                            TYPES.I16 -> 2
                            TYPES.I32, TYPES.F32 -> 4
                            TYPES.UTF8 -> f.n + 1
                            TYPES.UTF16 -> (f.n + 1) * 2
                            TYPES.BITS -> (f.n + 7) / 8
                            TYPES.BYTES -> f.n
                            else -> 0
                        }
                    }
                }
            }
            return out
        }

        private fun readUtf8(b: ByteBuffer, off: Int, max: Int): String {
            var end = off
            while (end < off + max && b.get(end).toInt() != 0) end++
            val a = ByteArray(end - off); for (i in a.indices) a[i] = b.get(off + i)
            return String(a, Charsets.UTF_8)
        }

        private fun readUtf16(b: ByteBuffer, off: Int, maxUnits: Int): String {
            var end = off
            while (end + 1 < off + maxUnits * 2 && !(b.get(end).toInt() == 0 && b.get(end + 1).toInt() == 0)) end += 2
            val n = (end - off) / 2
            val c = CharArray(n) { i -> b.getChar(off + i * 2) }
            return String(c)
        }
    }

    private fun asLong(v: Any?): Long = when (v) {
        null -> 0L
        is Number -> v.toLong()
        is Boolean -> if (v) 1L else 0L
        is String -> v.toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun asDouble(v: Any?): Double = when (v) {
        null -> 0.0
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        is String -> v.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    private fun asString(v: Any?): String = v?.toString() ?: ""

    // ---------------------------------------------------------------- Store

    data class Slot(
        val page: Int,
        val index: Int,
        val storage: String,
        val target: String,
        val text: String,
        val title: String,
        val point: Int,
        val playTime: Int,
        val year: Int, val mon: Int, val mday: Int,
        val hour: Int, val min: Int, val sec: Int,
        val thumbnail: ByteArray,
        val gd: LinkedHashMap<String, Any?>
    ) {
        val sceneKey: String get() = storage + "|" + target
        val empty: Boolean get() = storage.isEmpty() && year == 0
        fun millis(): Long {
            if (year == 0) return 0L
            val c = Calendar.getInstance()
            c.set(year, (mon - 1).coerceIn(0, 11), mday.coerceIn(1, 31),
                hour.coerceIn(0, 23), min.coerceIn(0, 59), sec.coerceIn(0, 59))
            return c.timeInMillis
        }
    }

    /**
     * 存档目录 = context.getExternalFilesDir(null)/save（Android 上是
     * /sdcard/Android/data/<包名>/files/save/，用户/文件管理器/adb 都拿得到；
     * 不是 getFilesDir() 的 /data/data）。
     */
    class Store(private val app: Context) {
        private val schema: Schema
        private val idx: JSONObject
        val rdfileNames: List<String>
        val sceneKeys: List<String>
        private val sceneTitle: List<String>
        private val points: HashMap<String, IntArray>
        val configDefaults: Map<String, Any?>

        /** 真实落盘目录（调试日志/验收用；adb shell ls 要看到这一条） */
        val root: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "save")

        init {
            schema = Schema(JSONObject(app.assets.open("config/backup.psb.m.json").bufferedReader().use { it.readText() }))
            idx = JSONObject(app.assets.open("config/save_index.json").bufferedReader().use { it.readText() })

            val rd = idx.getJSONArray("rdfile")
            rdfileNames = (0 until rd.length()).map { rd.getString(it).lowercase() }

            val sc = idx.getJSONArray("scenes")
            sceneKeys = (0 until sc.length()).map { sc.getJSONObject(it).getString("k") }
            sceneTitle = (0 until sc.length()).map { sc.getJSONObject(it).optString("ti", "") }

            points = HashMap()
            val pj = idx.getJSONObject("points")
            for (k in pj.keys()) {
                val a = pj.getJSONArray(k)
                points[k] = IntArray(a.length()) { a.optInt(it, 0) }
            }

            val cd = idx.optJSONObject("configDefaults")
            val cm = HashMap<String, Any?>()
            if (cd != null) for (k in cd.keys()) cm[k] = cd.get(k)
            configDefaults = cm

            AppLog.i("Plamemo", "PcSave: root=" + root.absolutePath +
                    " gamedata=" + schema.size("gamedata0") + " system=" + schema.size("systemdata") +
                    " rdfile=" + rdfileNames.size + " scenes=" + sceneKeys.size)
        }

        fun schemaSize(name: String) = schema.size(name)
        fun fields(name: String): List<Field> = schema.fields(name)

        fun gameFile(page: Int) = File(root, "0001/savedata_%02d.bin".format(page))
        fun systemFile() = File(root, "0000/savedata_00.bin")

        /** 读一页（6 条 gamedata0）；文件不存在/长度不整除 -> null */
        fun readPage(page: Int): List<Slot>? {
            val f = gameFile(page)
            if (!f.isFile) return null
            val len = f.length()
            if (len % GAME_RECORD != 0L) {
                AppLog.i("Plamemo", "PcSave: " + f + " 长度 " + len + " 不是 " + GAME_RECORD + " 的整数倍")
                return null
            }
            val bytes = f.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = (len / GAME_RECORD).toInt()
            val out = ArrayList<Slot>(count)
            for (i in 0 until count) {
                val gd = schema.read("gamedata0", buf, i * GAME_RECORD)
                out.add(slotOf(page, i, gd))
            }
            return out
        }

        fun readSlot(page: Int, index: Int): Slot? = readPage(page)?.getOrNull(index)

        fun writePage(page: Int, slots: List<Map<String, Any?>>) {
            val dir = File(root, "0001"); dir.mkdirs()
            val bytes = ByteArray(GAME_RECORD * minOf(slots.size, PAGE_SIZE))
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until minOf(slots.size, PAGE_SIZE)) schema.write("gamedata0", slots[i], buf, i * GAME_RECORD)
            writeAtomic(gameFile(page), bytes)
        }

        /** 改一页里的某一条（其余 5 条原样保留） */
        fun putSlot(page: Int, index: Int, gd: Map<String, Any?>) {
            val cur = ArrayList<Map<String, Any?>>()
            val old = readPage(page)
            for (i in 0 until PAGE_SIZE) cur.add(old?.getOrNull(i)?.gd ?: emptyMap())
            while (cur.size <= index) cur.add(emptyMap())
            cur[index] = gd
            writePage(page, cur.take(PAGE_SIZE))
        }

        fun readSystem(): LinkedHashMap<String, Any?>? {
            val f = systemFile()
            if (!f.isFile) return null
            val bytes = f.readBytes()
            if (bytes.size != SYSTEM_RECORD) {
                AppLog.i("Plamemo", "PcSave: systemdata 长度 " + bytes.size + " 不等于 " + SYSTEM_RECORD)
                return null
            }
            return schema.read("systemdata", ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), 0)
        }

        fun writeSystem(sys: Map<String, Any?>) {
            val dir = File(root, "0000"); dir.mkdirs()
            writeAtomic(systemFile(), bytesOfSystem(sys))
        }

        private fun bytesOfSystem(sys: Map<String, Any?>): ByteArray {
            val bytes = ByteArray(SYSTEM_RECORD)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            schema.write("systemdata", sys, buf, 0)
            return bytes
        }

        private fun writeAtomic(dst: File, bytes: ByteArray) {
            dst.parentFile?.mkdirs()
            val tmp = File(dst.parentFile, dst.name + ".tmp")
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(dst)) {
                // 某些 FUSE 路径 rename 会失败；退化为直接覆盖
                FileOutputStream(dst).use { it.write(bytes) }
                tmp.delete()
            }
        }

        fun slotOf(page: Int, index: Int, gd: LinkedHashMap<String, Any?>): Slot {
            val th = gd["thumbnail"] as? ByteArray ?: ByteArray(THUMB_BYTES)
            return Slot(
                page, index,
                storage = gd["storage"]?.toString() ?: "",
                target = gd["target"]?.toString() ?: "",
                text = gd["text"]?.toString() ?: "",
                title = gd["title"]?.toString() ?: "",
                point = (gd["point"] as? Number)?.toInt() ?: 0,
                playTime = (gd["playTime"] as? Number)?.toInt() ?: 0,
                year = (gd["year"] as? Number)?.toInt() ?: 0,
                mon = (gd["mon"] as? Number)?.toInt() ?: 0,
                mday = (gd["mday"] as? Number)?.toInt() ?: 0,
                hour = (gd["hour"] as? Number)?.toInt() ?: 0,
                min = (gd["min"] as? Number)?.toInt() ?: 0,
                sec = (gd["sec"] as? Number)?.toInt() ?: 0,
                thumbnail = th,
                gd = gd
            )
        }

        fun emptyGamedata(): LinkedHashMap<String, Any?> = LinkedHashMap()

        // ---------------- EX362：默认值 / 种子 / 自检 ----------------

        /** 按结构定义的零值造一条记录（bool=false、int=0、float=0.0、字符串空、位/字节数组全 0）。 */
        private fun defaultStruct(name: String): LinkedHashMap<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            for (f in fields(name)) out[f.name] = when (f.type) {
                TYPES.BOOL -> false
                TYPES.I8, TYPES.I16, TYPES.I32 -> 0
                TYPES.F32 -> 0.0
                TYPES.UTF8, TYPES.UTF16 -> ""
                TYPES.BITS -> BooleanArray(f.n)
                TYPES.BYTES -> ByteArray(f.n)
                TYPES.STRUCT -> defaultStruct(f.sub)
                TYPES.ARRAY -> List(f.n) { defaultStruct(f.sub) }
                else -> null
            }
            return out
        }

        /**
         * **全新安装的种子**：一条完整 systemdata。
         * config 的默认值 = PC `config/config.psb.m.json` 的 `root.init`（36 项，和
         * assets/config/save_index.json 的 configDefaults 逐项相同，2026-11-15 核对 0 差异）；
         * 其余字段全 0，`title0.quickdata` = 一条空 gamedata0（见 docs/存档字段表.md §5）。
         */
        fun seedSystem(): LinkedHashMap<String, Any?> {
            val sys = defaultStruct("systemdata")
            @Suppress("UNCHECKED_CAST")
            val cfg = sys["config"] as LinkedHashMap<String, Any?>
            val types = fields("config").associateBy { it.name }
            for ((k, v) in configDefaults) {
                val f = types[k] ?: continue
                cfg[k] = when (f.type) {
                    TYPES.F32 -> (v as? Number)?.toDouble() ?: 0.0
                    TYPES.BOOL -> (v as? Boolean) == true || (v as? Number)?.toInt() == 1
                    else -> (v as? Number)?.toInt() ?: 0
                }
            }
            return sys
        }

        /** 把一条记录按 schema 序列化成字节（自检/种子用，与 writePage 同一口径）。 */
        fun bytesOf(struct: String, record: Map<String, Any?>, size: Int): ByteArray {
            val out = ByteArray(size)
            schema.write(struct, record, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN), 0)
            return out
        }

        /**
         * 种子自检：把 [seedSystem] 序列化成真正的 67,725 B 写到 `0000/seed_probe.bin`，返回大小+MD5。
         * 不碰真实存档（`--es seedprobe 1`，验收后删掉该文件即可）。
         */
        fun writeSeedProbe(): String {
            val bytes = bytesOf("systemdata", seedSystem(), SYSTEM_RECORD)
            val f = File(root, "0000/seed_probe.bin")
            writeAtomic(f, bytes)
            val md = java.security.MessageDigest.getInstance("MD5").digest(bytes)
            return "seed_probe size=" + bytes.size + " md5=" + md.joinToString("") { "%02x".format(it) } +
                    " -> " + f.absolutePath
        }

        private fun firstDiff(a: ByteArray, b: ByteArray): Int {
            val n = minOf(a.size, b.size)
            for (i in 0 until n) if (a[i] != b[i]) return i
            return if (a.size == b.size) -1 else n
        }

        /**
         * **读→写 round-trip 自检**（`--es saveselftest 1`）：读每条记录、按 schema 写回、逐字节比。
         * 期望全部 `OK`；有 `DIFF@偏移` 就说明该字段的读/写口径不一致（类型宽度、UTF-16 终止、位数组…）。
         */
        fun selfTest(): String {
            val sb = StringBuilder()
            val sf = systemFile()
            if (sf.isFile) {
                val raw = runCatching { sf.readBytes() }.getOrNull()
                val sys = readSystem()
                if (raw != null && sys != null) {
                    val again = bytesOf("systemdata", sys, SYSTEM_RECORD)
                    val d = firstDiff(raw, again)
                    sb.append("system=").append(if (d < 0) "OK" else "DIFF@" + d)
                } else sb.append("system=READ_FAIL")
            } else sb.append("system=MISSING")
            for (page in 0 until (MANUAL_PAGES + AUTO_PAGES)) {
                val f = gameFile(page)
                if (!f.isFile) continue
                val raw = runCatching { f.readBytes() }.getOrNull() ?: continue
                val slots = readPage(page) ?: continue
                val out = ByteArray(GAME_RECORD * slots.size)
                val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                for (i in slots.indices) schema.write("gamedata0", slots[i].gd, buf, i * GAME_RECORD)
                val d = firstDiff(raw, out)
                sb.append(" p").append(page).append("=").append(if (d < 0) "OK" else "DIFF@" + d)
            }
            return sb.toString()
        }

        fun pointAt(sceneKey: String, tx: Int): Int {
            val a = points[sceneKey] ?: return 0
            return a.getOrElse(tx) { if (a.isEmpty()) 0 else a.last() }
        }

        /** PC point -> 文本下标（对应 envplayer.nut:3803 goToPoint：第一个 obj[0] >= point 的标记） */
        fun txForPoint(sceneKey: String, point: Int): Int {
            val a = points[sceneKey] ?: return 0
            if (a.isEmpty()) return 0
            val i = a.indexOf(point)
            if (i >= 0) return i
            for (j in a.indices) if (a[j] >= point) return j
            return a.lastIndex
        }

        fun sceneTitleOf(key: String): String {
            val i = sceneKeys.indexOf(key)
            return if (i >= 0) sceneTitle[i] else ""
        }

        fun rdfileIndex(name: String): Int = rdfileNames.indexOf(name.lowercase())

        fun thumbnailBitmap(s: Slot): Bitmap? {
            if (s.thumbnail.size < THUMB_BYTES) return null
            var any = false
            for (b in s.thumbnail) if (b.toInt() != 0) { any = true; break }
            if (!any) return null
            val px = IntArray(THUMB_W * THUMB_H)
            for (i in px.indices) {
                val r = s.thumbnail[i * 3].toInt() and 0xFF
                val g = s.thumbnail[i * 3 + 1].toInt() and 0xFF
                val b = s.thumbnail[i * 3 + 2].toInt() and 0xFF
                px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return Bitmap.createBitmap(px, THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        }

        fun rgbOf(bmp: Bitmap): ByteArray {
            // 先按 16:9 居中裁剪（与 captureThumb 的规则一致），再缩到引擎的 178x100
            val w = bmp.width; val h = bmp.height
            val side = (h * 16f / 9f).toInt().coerceAtMost(w)
            val x = ((w - side) / 2).coerceAtLeast(0)
            val crop = Bitmap.createBitmap(bmp, x, 0, side.coerceAtLeast(1), h)
            val scaled = Bitmap.createScaledBitmap(crop, THUMB_W, THUMB_H, true)
            val px = IntArray(THUMB_W * THUMB_H)
            scaled.getPixels(px, 0, THUMB_W, 0, 0, THUMB_W, THUMB_H)
            val out = ByteArray(THUMB_BYTES)
            for (i in px.indices) {
                val c = px[i]
                out[i * 3] = ((c shr 16) and 0xFF).toByte()
                out[i * 3 + 1] = ((c shr 8) and 0xFF).toByte()
                out[i * 3 + 2] = (c and 0xFF).toByte()
            }
            if (scaled !== bmp) scaled.recycle()
            if (crop !== bmp) crop.recycle()
            return out
        }
    }
}
