package com.plamemo.player

import java.util.Calendar

/**
 * PC 存档字段 <-> Android 运行时状态。
 *
 * 每一条都标注来源：
 *  - [G] = 脚本原文（envplayer.nut:5434-5480 getSaveData / savesystem.nut storeSave）
 *  - [A] = 我们补的（PC 数据里没有对应项，或本移植还没有等价状态）
 *
 * PC 里 **没有** 的：BGM 名、行号、medal、独立缩略图文件、JSON 元数据。
 * 所以这里也一律不写：BGM 由读档后按行号回扫（MainActivity.bgmBefore），medal 留给 SharedPreferences。
 */
object GameSave {

    /** [G] envplayer.nut:5410-5419 createSaveText：有说话人时套 【…】 */
    fun saveText(who: String, text: String): String =
        if (who.isEmpty()) text else "\u3010" + who + "\u3011" + text

    /**
     * 组装一条 gamedata0（64,171 B）。
     * 字段表全部来自 assets/config/backup.psb.m.json，不新增字段。
     *
     * @param sceneKey Android 的 "storage|target"（target 带 *）
     * @param tx       当前行在剧本 texts 里的 0 基下标（烘焙 JSON 的 tx）
     * @param thumb    178x100 RGB24；null = 全 0（PC 空缩略图）
     */
    fun gamedata(
        store: PcSave.Store,
        sceneKey: String,
        tx: Int,
        text: String,
        title: String,
        thumb: ByteArray?,
        playTimeSec: Int,
        sceneReaded: Map<String, IntArray>,
        base: Map<String, Any?>? = null,
        hist: List<HistEntry> = emptyList(),
        /** EX667 ⑤c：本周目起始场景（PC sceneStart；新游戏首场景/读档 save.start；不随当前场景变） */
        startKey: String = "",
        /** EX676（R39）：选项自动档（0 行选项节点）point=1 / text="" 覆写（PC 自动档样本口径） */
        pointOverride: Int? = null,
        textOverride: String? = null
    ): LinkedHashMap<String, Any?> {
        // EX362（用户："每一个数据都要能被理解、读取和写回"）：**以旧记录为底**再覆盖"我们管得着的字段"。
        // 以前每次都从空表拼 ⇒ 我们不认识的字段（PC 的 `sceneCur`/`sceneArg`/`history`/`historyCount`）
        // 每次存档都被清成空/0，等于"读进来但写不回去"。空槽/首次存档时 base=null，与旧行为一致。
        val gd = if (base != null) LinkedHashMap(base) else LinkedHashMap()
        val bar = sceneKey.indexOf('|')
        val storage = if (bar >= 0) sceneKey.substring(0, bar) else sceneKey
        val target = if (bar >= 0) sceneKey.substring(bar + 1) else "*start"

        // [G] getSaveData(): storage / target / point / title / 日期 / playTime
        gd["storage"] = storage
        gd["target"] = target
        gd["point"] = pointOverride ?: store.pointAt(sceneKey, tx)
        // EX667 ⑤c（PC getSaveData 5469 / setSaveData 5533；新游戏首场景 5623-5625）：start=sceneStart 本周目起点，不是当前场景
        gd["start"] = if (startKey.isNotEmpty()) startKey else storage + target
        // [G] sceneCur / sceneArg：本移植的 jump 不走这两个字段 ⇒ **不覆盖**（旧记录里有就原样保留，
        // 否则由 PC 存档带来的跳转语义会在一次存档后丢失）。
        if (!gd.containsKey("cur")) gd["cur"] = ""
        if (!gd.containsKey("arg")) gd["arg"] = ""
        gd["text"] = (textOverride ?: text).take(80)              // [G] UTF-16[80]（EX676：选项自动档 text=""）
        gd["title"] = title.take(64)            // [G] curSceneInfo.title
        val c = Calendar.getInstance()
        gd["year"] = c.get(Calendar.YEAR)
        gd["mon"] = c.get(Calendar.MONTH) + 1   // [G] savedate.mon 是 1 基（实测 1..9）
        gd["mday"] = c.get(Calendar.DAY_OF_MONTH)
        gd["hour"] = c.get(Calendar.HOUR_OF_DAY)
        gd["min"] = c.get(Calendar.MINUTE)
        gd["sec"] = c.get(Calendar.SECOND)
        gd["playTime"] = playTimeSec
        if (!gd.containsKey("timeOrigin")) gd["timeOrigin"] = -1   // [G] 实测恒 -1
        if (!gd.containsKey("fileNo")) gd["fileNo"] = 0            // [G] 实测恒 0
        // EX541/EX677 D②③：场景历史（PC `history0 = {flags: flags0, scene: i32, selidx: i16}`，容量 50）。
        // D③：总是按当前 sceneHist 写（空=historyCount 0 / 空数组），不再保留 base 旧值；
        // D②：未知 scene id（不在 sceneKeys/越界）与未识别 flags 字段保留原样回写（不丢条目）；已知场景 flags=当前快照覆盖已知字段+保留未知字段。
        run {
            val hs = ArrayList<Map<String, Any?>>(hist.size)
            for (e in hist) {
                val id = store.sceneKeys.indexOf(e.sceneKey)
                if (id < 0) continue
                val fm = LinkedHashMap<String, Any?>()
                e.rawFlags?.forEach { (fk, fv) -> if (fk != null) fm[fk.toString()] = fv }
                if (e.sceneKey.isNotEmpty() && store.sceneKeys.getOrNull(id) != null) {
                    for ((k, v) in flagsOf(store, e.game, e.str, e.costumeBits)) fm[k] = v
                }
                hs.add(linkedMapOf("scene" to id, "selidx" to e.selIdx, "flags" to fm))
            }
            gd["historyCount"] = hs.size
            gd["history"] = hs
        }
        gd["thumbnail"] = thumb ?: ByteArray(PcSave.THUMB_BYTES)
        val slotFlags = LinkedHashMap<String, Any?>()
        (base?.get("flags") as? Map<*, *>)?.forEach { (k, v) -> if (k != null) slotFlags[k.toString()] = v }
        for ((k, v) in flagsOf(store)) slotFlags[k] = v
        gd["flags"] = slotFlags
        return gd
    }

    /** EX541：一条场景历史 = PC `gamedata0.history[i]`（`history0 = {flags: flags0, scene: i32, selidx: i16}`）
     *  这里存的是**进入该场景那一刻**的 flags 快照（game 的数值 + str 的字符串），不引用活动表。 */
    class HistEntry(val sceneKey: String, var selIdx: Int,
                    val game: Map<String, Double>, val str: Map<String, String>,
                    /** task-50 B2：进入该场景那一刻的跨周目 costume 位快照（PC history.flags.costume_00 = 当时值，非写档时实时 sys） */
                    val costumeBits: Long = 0L,
                    /** EX677 D②：未知 scene id（不在 sceneKeys/越界）保留原 id；sceneKey 为空表示原始条目（读回原样写回） */
                    val rawSceneId: Int = -1,
                    /** EX677 D②：读档时 history[i].flags 原始 map（保留未知/未建模 flag 字段；已知字段写档时用当前快照覆盖） */
                    val rawFlags: Map<String, Any?>? = null)

    /**
     * EX667 ⑤c（PC 分轨）：**本局 game 的 costume 位图**（unlockCostume → setArrayFlag("costume",i,1,1) → flags0.costume_00）。
     * 以前这里取 Flow.sys（跨周目系统位）→ history 快照/槽位 flags 被写成 game|sys（0x9 → 0x7fff）。
     * PC：gamedata.flags.costume_00 = 本局 game 位；history.flags.costume_00 = 进入场景时的本局位；sysflag.costume_00 仅结局 merge 写。
     */
    fun liveCostumeBits(): Long = (Flow.game["costume_00"]?.toLong() ?: 0L)

    /** 最近一次 `apply()` 从存档里读到的场景历史（MainActivity 在 loadScene 里认领） */
    @Volatile var lastHistory: List<HistEntry> = emptyList()
    @Volatile var historyDirty = false
    /** 刚读的那个档落在哪个场景/第几句（EX541：重建回想行时，当前场景只放到这一句） */
    @Volatile var lastLoadedKey: String = ""
    @Volatile var lastLoadedTx: Int = -1
    /** EX667 ⑤c：刚读档的 gamedata.start（本周目起点；空=PC 场景开始时会置当前场景，由 MainActivity 处理） */
    @Volatile var lastStart: String = ""

    private fun flagsOf(store: PcSave.Store): LinkedHashMap<String, Any?> =
        flagsOf(store, Flow.game, Flow.str)

    /**
     * flags0（196 B）。
     * [G] 字段名/宽度来自 backup.psb.m.json flags0；数值由 Flow.game 同名 f.xxx 直接对应。
     * [G] costume_00 是 setArrayFlag("costume", i, 1, 1) 的位图（override.nut:7103-7117），
     *     我们 Flow 里没有 setArrayFlag，只有 unlockCostume 记的 sys["costume_N"]，这里打包成位图。
     * EX541：[game]/[str] 换成历史快照即可复用（history 每条要带一份进入场景时的 flags）。
     */
    private fun flagsOf(store: PcSave.Store, game: Map<String, Double>, str: Map<String, String>, costumeSnapshot: Long? = null): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        // EX667 ⑤c（PC 分轨）：costume_00 = **本局 game 位**（slot/history 同口径；不再 OR Flow.sys 跨周目位）。
        // history 的 game 快照已是进入场景时的本局位；costumeSnapshot 仅作旧调用兜底。
        for (f in store.fields("flags0")) {
            out[f.name] = when {
                f.type == PcSave.TYPES.UTF8 -> str[f.name] ?: ""
                f.name == "costume_00" -> (game["costume_00"]?.toLong() ?: 0L) or (costumeSnapshot ?: 0L)
                // true_end / schedule_day 是 int8
                f.type == PcSave.TYPES.I8 || f.type == PcSave.TYPES.I32 -> (game[f.name] ?: 0.0).toLong()
                else -> 0L
            }
        }
        return out
    }

    /** sysflag0（129 B）里的 scn_end 位图。 [G] override.nut:7093-7096 setArraySystemFlag("scn_end", id, 1, 1) */
    private fun scnEndBits(base: IntArray?): IntArray {
        val out = base?.copyOf() ?: IntArray(4)
        // [G] 脚本原文走 setArraySystemFlag -> Flow 存成 sys_scn_end_00..03
        for ((k, v) in Flow.sys) {
            if (k.startsWith("sys_scn_end_")) {
                val i = k.removePrefix("sys_scn_end_").toIntOrNull() ?: continue
                if (i in 0..3) out[i] = v.toInt()
            } else if (k.startsWith("scnEnd_")) {
                val n = k.removePrefix("scnEnd_").toIntOrNull() ?: continue
                if (n in 0..127) out[n / 32] = out[n / 32] or (1 shl (n % 32))
            }
        }
        return out
    }

    /**
     * 组装 systemdata（67,725 B）。
     * [G] systemdata = config + sysflag + title0（titledata0: autopoint/lastSave/quickdata/rdfile/rdscene/sysflag）
     * [G] rdfile = 400 位 = filelist 下标（savesystem.nut:1012-1044）
     * [G] rdscene = 800 x readed{select,text}（savesystem.nut:900-947）
     * [A] config 首次写入用 GUI/资源/config/config.psb.m.json 的 init（与 PC 默认一致）
     */
    fun system(
        store: PcSave.Store,
        base: LinkedHashMap<String, Any?>?,
        playTimeSec: Int,
        sceneReaded: Map<String, IntArray>,
        cfg: Cfg,
        autopoint: Int? = null,
        lastSave: Int? = null,
        quick: Map<String, Any?>? = null,
        /** EX677 G：save/0000 config 51 键原始值（读回值 + CONFIG 改动；I8/I32→Int、F32→Float）。null=不动 base */
        rawCfg: Map<String, Any?>? = null
    ): LinkedHashMap<String, Any?> {
        val sys = base ?: LinkedHashMap()
        val config = nested(sys, "config")
        for ((k, v) in store.configDefaults) if (!config.containsKey(k)) config[k] = v
        // EX677 G（PC sysSave：config 整表按当前值写）：cfgRaw 覆盖 51 键；CONFIG 打开/关闭未改值 → 与读回值同字节
        if (rawCfg != null) for ((k, v) in rawCfg) if (k.isNotEmpty()) config[k] = v
        config["bgmVolume"] = cfg.bgmVolume
        config["seVolume"] = cfg.seVolume
        config["sysseVolume"] = cfg.seVolume
        config["voiceVolume"] = cfg.voiceVolume
        config["movieVolume"] = cfg.movieVolume
        config["voiceSubMChar"] = cfg.voiceLevels["voiceSubMChar"] ?: (2.0 / 3.0)
        config["voiceSubFChar"] = cfg.voiceLevels["voiceSubFChar"] ?: (2.0 / 3.0)
        for (i in 1..9) config["voiceMainChar$i"] = cfg.voiceLevels["voiceMainChar$i"] ?: (2.0 / 3.0)
        config["textSpeed"] = cfg.textSpeed
        config["autoSpeed"] = cfg.autoSpeed
        sys["config"] = config

        val sysflag = nested(sys, "sysflag")
        sysflag["playTime"] = playTimeSec
        sys["sysflag"] = sysflag

        val title0 = nested(sys, "title0")
        if (autopoint != null) title0["autopoint"] = autopoint % (PcSave.AUTO_PAGES * PcSave.PAGE_SIZE)
        if (lastSave != null) title0["lastSave"] = lastSave
        if (!title0.containsKey("autopoint")) title0["autopoint"] = 0
        if (!title0.containsKey("lastSave")) title0["lastSave"] = 0
        // EX362：QUICK SAVE 的完整快照（PC `envplayer.nut:7227 cmdQuickSave` 写这里）。
        // 只有快速存档才给 quick；普通手动存档传 null ⇒ 保留旧快照，不覆盖。
        if (quick != null) title0["quickdata"] = quick

        // task-50 B3：rdfile 400 位完整保留 —— 0..rdfileNames(251) 由 Flow.readed 重建；251..399 保留 base 位（PC 导入/未知位不写 0）
        val oldRf = title0["rdfile"]
        fun oldBit(i: Int): Boolean = when (oldRf) {
            is BooleanArray -> oldRf.getOrNull(i) ?: false
            is List<*> -> (oldRf.getOrNull(i) as? Boolean) ?: (((oldRf.getOrNull(i) as? Number)?.toInt() ?: 0) != 0)
            is Array<*> -> (oldRf.getOrNull(i) as? Boolean) ?: (((oldRf.getOrNull(i) as? Number)?.toInt() ?: 0) != 0)
            else -> false
        }
        val bits = BooleanArray(400)
        for (n in Flow.readed) {
            val i = store.rdfileIndex(n)
            if (i in 0 until 400) bits[i] = true
        }
        for (i in store.rdfileNames.size until 400) if (oldBit(i)) bits[i] = true
        title0["rdfile"] = bits

        // task-50 B3：rdscene 800 项 —— 0..sceneKeys(716) 按运行时 sceneReaded 重建；716..799 保留 base（越界槽不写 0）
        val oldRd = title0["rdscene"] as? List<*>
        val rd = ArrayList<Map<String, Any?>>(800)
        for (i in 0 until 800) {
            val key = store.sceneKeys.getOrNull(i)
            if (key != null) {
                val rec = sceneReaded[key]
                rd.add(linkedMapOf<String, Any?>("select" to (rec?.getOrNull(0) ?: 0), "text" to (rec?.getOrNull(1) ?: 0)))
            } else {
                val o = oldRd?.getOrNull(i) as? Map<*, *>
                rd.add(linkedMapOf<String, Any?>(
                    "select" to ((o?.get("select") as? Number)?.toInt() ?: 0),
                    "text" to ((o?.get("text") as? Number)?.toInt() ?: 0)))
            }
        }
        title0["rdscene"] = rd

        val sf0 = nested(title0, "sysflag")
        for (f in store.fields("sysflag0")) {
            if (f.type == PcSave.TYPES.I32) {
                val cur = (sf0[f.name] as? Number)?.toInt() ?: 0
                // 脚本用 setArraySystemFlag(...) 写的位图字段，在 Flow.sys 里的键统一是
                // "sys_<字段名>"（写侧 Flow.setSysArrayFlag、读侧 StageRenderer.arrayFlag）。
                // 以前只映射 scn_end/costume/isla/route_end，其余走 cur ⇒ album/movie/diary
                // 这 96 个"已见位"永远写不回 systemdata（NEW 角标读档后复活）。
                // 现在默认先取 Flow.sys 的实时值，没有再保留文件旧值（未知字段原样回写）。
                val live = (Flow.sys["sys_" + f.name] as? Double)?.toInt()
                sf0[f.name] = when {
                    f.name.startsWith("scn_end_") -> {
                        val bits = scnEndBits(intArrayOf(
                            (sf0["scn_end_00"] as? Number)?.toInt() ?: 0,
                            (sf0["scn_end_01"] as? Number)?.toInt() ?: 0,
                            (sf0["scn_end_02"] as? Number)?.toInt() ?: 0,
                            (sf0["scn_end_03"] as? Number)?.toInt() ?: 0
                        ))
                        // 除了 scnEnd_N（脚本 setScnEnd 的实时位），还要并上 sys_scn_end_XX
                        // —— 后者是 [applySystem]/loadUnlocks 进来的原值，首次写 0000（base==null）
                        // 时不并会把它清掉（PC 导入的支线通关位丢失）。
                        bits[(f.name.removePrefix("scn_end_").toIntOrNull() ?: 0).coerceIn(0, 3)] or (live ?: 0)
                    }
                    f.name == "costume_00" -> {
                        // 系统 costume 位图只来自跨周目 sys（applySystem/mergeSysFlag）；不能把本局 game["costume_00"] 并进来，
                        // 否则每次写 systemdata 都会提前跨周目解锁（PC 在结局 mergeSysFlag 才合并）。
                        var v = cur.toLong() or (live?.toLong() ?: 0L)
                        for ((k, x) in Flow.sys) if (k.startsWith("costume_") && x != 0.0) {
                            val n = k.removePrefix("costume_").toIntOrNull() ?: continue
                            if (n in 0..31) v = v or (1L shl n)
                        }
                        v
                    }
                    f.name == "isla" -> maxOf(cur, live ?: 0)
                    // Flow 里 -1 = 还没设过；PC 的 route_end 是 int8，未设时存 0（不是 0xFF）
                    f.name == "route_end" -> if (Flow.routeEnd < 0) 0 else Flow.routeEnd
                    live != null -> live
                    else -> cur
                }
            } else if (f.name == "route_end") {
                sf0[f.name] = if (Flow.routeEnd < 0) 0 else Flow.routeEnd
            }
        }
        title0["sysflag"] = sf0
        sys["title0"] = title0
        return sys
    }

    /** 把一条 gamedata0 写回运行时（读档）。返回 (sceneKey, tx)。 */
    fun apply(store: PcSave.Store, gd: Map<String, Any?>, sceneReaded: HashMap<String, IntArray>): Pair<String, Int> {
        Flow.game.clear(); Flow.str.clear()
        (gd["flags"] as? Map<*, *>)?.let { fl ->
            for (f in store.fields("flags0")) {
                val v = fl[f.name] ?: continue
                when {
                    f.type == PcSave.TYPES.UTF8 -> Flow.str[f.name] = v.toString()
                    f.name == "costume_00" -> {
                        // EX667 ⑤c（PC 分轨）：读档的槽位 flags.costume_00 是**本局 game 位**（不是跨周目 sys）→ 只写回 Flow.game；
                        // 系统 costume 位只由 applySystem/loadUnlocks 从 systemdata.sysflag 装配（结束 mergeSysFlag 才合并）。
                        val bits = (v as? Number)?.toLong() ?: 0L
                        Flow.game["costume_00"] = bits.toDouble()
                    }
                    else -> Flow.game[f.name] = (v as? Number)?.toDouble() ?: 0.0
                }
            }
        }
        val storage = gd["storage"]?.toString() ?: ""
        // EX667 ⑤c：读档 → 本周目起点 = 存档的 start（PC setSaveData 5533；空则由 loadScene 首场景补）
        lastStart = gd["start"]?.toString() ?: ""
        val rawTarget = gd["target"]?.toString() ?: ""
        val target = if (rawTarget.isEmpty()) "*start" else rawTarget
        val key = storage + "|" + target
        val point = (gd["point"] as? Number)?.toInt() ?: 0
        // EX541：把存档里的场景历史读出来（`history[i] = {scene: id, selidx, flags}`），
        // 交给 MainActivity 在 loadScene 里认领（`lastHistory`/`historyDirty`）。
        runCatching {
            val arr = gd["history"] as? List<*> ?: emptyList<Any?>()
            val cnt = (gd["historyCount"] as? Number)?.toInt() ?: arr.size
            val out = ArrayList<HistEntry>(minOf(cnt, arr.size))
            for (i in 0 until minOf(cnt, arr.size)) {
                val m = arr[i] as? Map<*, *> ?: continue
                val id = (m["scene"] as? Number)?.toInt() ?: continue
                val rawFlags = HashMap<String, Any?>()
                (m["flags"] as? Map<*, *>)?.forEach { (fk, fv) -> if (fk != null) rawFlags[fk.toString()] = fv }
                val k = store.sceneKeys.getOrNull(id)
                if (k == null) continue
                val game = HashMap<String, Double>()
                val str = HashMap<String, String>()
                rawFlags.forEach { (name, fv) -> if (fv is String) str[name] = fv else game[name] = (fv as? Number)?.toDouble() ?: 0.0 }
                // task-50 B2：PC 档 history.flags.costume_00 读进 game["costume_00"]；同时作为快照保存（写回原样保留，不再 OR 实时 sys）
                val cbits = rawFlags["costume_00"]?.let { (it as? Number)?.toLong() ?: 0L } ?: 0L
                out.add(HistEntry(k, (m["selidx"] as? Number)?.toInt() ?: 0, game, str, cbits, rawFlags = rawFlags))
            }
            lastHistory = out
            historyDirty = true
            lastLoadedKey = key
            lastLoadedTx = store.txForPoint(key, point)
        }
        return key to store.txForPoint(key, point)
    }

    /** 读 systemdata 的全局位（rdfile/rdscene/sysflag0）。[G] 与存档槽无关，每次读档都恢复。 */
    fun applySystem(store: PcSave.Store, sys: LinkedHashMap<String, Any?>?, sceneReaded: HashMap<String, IntArray>) {
        if (sys == null) return
        val title0 = sys["title0"] as? Map<*, *>
        val sf0 = title0?.get("sysflag") as? Map<*, *>
        Flow.sys.clear()
        if (sf0 != null) {
            for (f in store.fields("sysflag0")) {
                val v = sf0[f.name]
                when {
                    f.type == PcSave.TYPES.I32 || f.type == PcSave.TYPES.I8 -> {
                        val n = (v as? Number)?.toInt() ?: 0
                        Flow.sys["sys_" + f.name] = n.toDouble()
                        if (f.name.startsWith("scn_end_")) {
                            val base = f.name.removePrefix("scn_end_").toIntOrNull() ?: continue
                            for (bit in 0..31) if ((n shr bit) and 1 != 0) Flow.sys["scnEnd_" + (base * 32 + bit)] = 1.0
                        } else if (f.name == "costume_00") {
                            for (bit in 0..31) if ((n shr bit) and 1 != 0) Flow.sys["costume_" + bit] = 1.0
                        } else if (f.name == "route_end") {
                            Flow.routeEnd = n
                        }
                    }
                }
            }
        }
        val bits = title0?.get("rdfile") as? BooleanArray
        if (bits != null) {
            Flow.readed.clear()
            for (i in bits.indices) if (bits[i]) store.rdfileNames.getOrNull(i)?.let { Flow.readed.add(it) }
        }
        @Suppress("UNCHECKED_CAST")
        val rd = title0?.get("rdscene") as? List<Map<String, Any?>>
        if (rd != null) {
            sceneReaded.clear()
            for (i in rd.indices) {
                val m = rd[i]
                val sel = (m["select"] as? Number)?.toInt() ?: 0
                val txt = (m["text"] as? Number)?.toInt() ?: 0
                if (sel != 0 || txt != 0) store.sceneKeys.getOrNull(i)?.let { sceneReaded[it] = intArrayOf(sel, txt) }
            }
        }
    }

    /**
     * systemdata 里是否有"值得在启动时应用"的全局状态。
     *
     * 启动时如果无脑 applySystem，一个全 0 的 0000 会把 unlocks.json / SP 里的已读解锁清掉；
     * 所以只有出现下面任一证据才认它是真存档：rdfile 有置位 / rdscene 有非 0 / sysflag0 有非 0 /
     * playTime > 0。全 0 视为"还没有系统存档"，保留 SP + unlocks.json 的现状。
     */
    fun hasGlobalState(sys: Map<String, Any?>?): Boolean {
        if (sys == null) return false
        val t0 = sys["title0"] as? Map<*, *> ?: return false
        val bits = t0["rdfile"] as? BooleanArray
        if (bits != null && bits.any { it }) return true
        val rd = t0["rdscene"] as? List<*>
        if (rd != null) {
            for (e in rd) {
                val m = e as? Map<*, *> ?: continue
                val sel = (m["select"] as? Number)?.toInt() ?: 0
                val txt = (m["text"] as? Number)?.toInt() ?: 0
                if (sel != 0 || txt != 0) return true
            }
        }
        val sf = t0["sysflag"] as? Map<*, *>
        if (sf != null) for (v in sf.values) if ((v as? Number)?.toInt() != 0) return true
        val play = (sys["sysflag"] as? Map<*, *>)?.get("playTime") as? Number
        return (play?.toInt() ?: 0) > 0
    }

    /** 当前设置 -> config 字段（textSpeed 与 MainActivity 的 msPerChar 是同一公式，见 applyConfigValue） */
    class Cfg(
        val bgmVolume: Double, val seVolume: Double, val voiceVolume: Double,
        val textSpeed: Double, val autoSpeed: Double,
        val movieVolume: Double = 0.6,
        val voiceLevels: Map<String, Double> = emptyMap()
    )

    @Suppress("UNCHECKED_CAST")
    private fun nested(m: MutableMap<String, Any?>, key: String): MutableMap<String, Any?> {
        val cur = m[key] as? MutableMap<String, Any?>
        if (cur != null) return cur
        val n = LinkedHashMap<String, Any?>()
        m[key] = n
        return n
    }
}
