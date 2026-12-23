package com.plamemo.player

/**
 * 流程引擎：标志语句 + 条件求值（对应 logic/flow.js）。
 *
 * 三类状态分开存（引擎也是这样分的，见 docs/解锁系统.md）：
 *  · game  —— 剧情标志 f.xxx，进存档
 *  · sys   —— scn_end / costume 这类系统标志，全局
 *  · readed / medals —— 已读表与勋章，全局
 * 以前 setScnEnd / setFileReaded / giveMedal / unlockCostume 只是「认出来就 return」，
 * 等于全丢了 —— 路线结局判定、图鉴、日记都靠它们。
 */
object Flow {
    val game = HashMap<String, Double>()
    /** 字符串型 f.xxx（PC flags0 里 clear_scn / okigae_next / schedule_next / skinship_next / to_skinship） */
    val str = HashMap<String, String>()
    val sys = HashMap<String, Double>()
    val readed = HashSet<String>()
    val medals = HashSet<String>()
    var routeEnd: Int = -1

    fun num(k: String): Double = game[k] ?: 0.0

    fun evalCond(expr: String): Boolean {
        if (expr.isBlank()) return true
        for (part in expr.split("&&")) {
            val s = part.trim()
            val m = Regex("""f\.(\w+)\s*(>=|<=|==|!=|>|<)\s*(?:f\.(\w+)|(-?\d+(?:\.\d+)?))""").find(s) ?: return false
            val g = m.groupValues
            val l = num(g[1])
            val r = if (g[3].isNotEmpty()) num(g[3]) else (g[4].toDoubleOrNull() ?: 0.0)
            val ok = when (g[2]) {
                ">=" -> l >= r; "<=" -> l <= r; "==" -> l == r
                "!=" -> l != r; ">" -> l > r; else -> l < r
            }
            if (!ok) return false
        }
        return true
    }

    fun runStmt(s0: String) {
        val s = s0.trim()
        if (Regex("""^initFlag0\s*\(\s*\)$""").matches(s)) { ScheduleStore.initFlag0(); return }
        if (Regex("""^mergeSysFlag\s*\(\s*\)$""").matches(s)) { ScheduleStore.mergeSysFlag(); return }
        Regex("""^addIsla\s*\(\s*(-?\d+)\s*\)$""").find(s)?.let {
            val v = num("isla") + it.groupValues[1].toDouble()
            game["isla"] = v
            // PC override.nut:7139-7152：>=21 给 md23，>=8 给 md22
            if (v >= 21) medals.add("md23") else if (v >= 8) medals.add("md22")
            return
        }
        Regex("""^setScnEnd\s*\(\s*(\d+)\s*\)$""").find(s)?.let {
            sys["scnEnd_" + it.groupValues[1]] = 1.0
            checkRouteMedals()
            return
        }
        Regex("""^setRouteEnd\s*\(\s*(\d+)\s*\)$""").find(s)?.let {
            routeEnd = it.groupValues[1].toInt()
            checkRouteMedals()
            return
        }
        Regex("""^setFileReaded\s*\(\s*"([^"]*)"\s*\)$""").find(s)?.let { readed.add(it.groupValues[1]); return }
        Regex("""^giveMedal\s*\(\s*"([^"]*)"\s*\)$""").find(s)?.let { medals.add(it.groupValues[1]); return }
        Regex("""^unlockCostume\s*\(\s*(\d+)\s*\)$""").find(s)?.let {
            val id = it.groupValues[1].toInt()
            // PC override.nut:7103-7137：先写本局 costume 位图；跨周目只在结局 mergeSysFlag 时合并
            Flow.setGameArrayFlag("costume", id, 1, 1)
            var ct = 0
            for (i in 0 until 15) if (i != 14 && Flow.getGameArrayFlag("costume", i, 1) != 0) ct++
            if (ct == 3) medals.add("md28") else if (ct == 14) medals.add("md30")
            return
        }
        Regex("""^f\.(\w+)\s*=\s*"([^"]*)"$""").find(s)?.let {
            str[it.groupValues[1]] = it.groupValues[2]; return
        }
        Regex("""^f\.(\w+)\s*=\s*f\.(\w+)\s*\+\s*(-?\d+)$""").find(s)?.let {
            game[it.groupValues[1]] = num(it.groupValues[2]) + it.groupValues[3].toInt(); return
        }
        Regex("""^f\.(\w+)\s*=\s*(-?\d+(?:\.\d+)?)$""").find(s)?.let {
            game[it.groupValues[1]] = it.groupValues[2].toDouble(); return
        }
    }

    /**
     * PC checkUnlockableMedal（override.nut:7202-7210）：路线结局 + Isla 三结局 (83/85/86) 的勋章。
     * 路线的 scn_end 位由 setScnEnd 单独写入，所以 setScnEnd / setRouteEnd 后都检查一次。
     * md18 的位掩码逐字对应 PC：slot00 & 0xFFFFFC00、slot01 == 0xFFF8FFFF、slot02 & 0x77FF。
     */
    private fun checkRouteMedals() {
        val r = routeEnd
        if (r <= 0) return
        val chara = mapOf(
            102 to "md07", 97 to "md08", 107 to "md09", 92 to "md10",
            83 to "md19", 85 to "md20", 86 to "md21"
        )
        if (chara.containsKey(r) && scnEndBit(r)) medals.add(chara.getValue(r))
        if (r == 83 || r == 85 || r == 86) {
            val s0 = scnEndField(0); val s1 = scnEndField(1); val s2 = scnEndField(2)
            if ((s0 and 0xFFFFFC00.toInt()) == 0xFFFFFC00.toInt() &&
                s1 == 0xFFF8FFFF.toInt() && (s2 and 0x77FF) == 0x77FF) medals.add("md18")
        }
    }

    /** setScnEnd 的实时位（scnEnd_N）或 systemdata 载入的 scn_end 位图。 */
    private fun scnEndBit(id: Int): Boolean =
        (sys["scnEnd_" + id] ?: 0.0) != 0.0 || getSysArrayFlag("scn_end", id, 1) != 0

    /** setScnEnd 的实时位（scnEnd_N）与 systemdata 载入的原始 32 位字段合并。 */
    private fun scnEndField(slot: Int): Int {
        var v = (sys["sys_scn_end_%02d".format(slot)] ?: 0.0).toInt()
        for (bit in 0..31) if ((sys["scnEnd_" + (slot * 32 + bit)] ?: 0.0) != 0.0) v = v or (1 shl bit)
        return v
    }

    fun keyOf(storage: String, target: String): String = storage + "|" + (if (target.isEmpty()) "*start" else target)

    fun fileName(key: String): String = key.replace(Regex("""[\\/:*?"<>|]"""), "_") + ".json"

    /**
     * `setArraySystemFlag(name, index, value, bits = 1)` —— **逐字照抄** override.nut:7255-7263：
     * ```
     * count = 32 / bits;            mask  = (1 << bits) - 1
     * base  = index / count;        shift = index % count * bits
     * field = format("%s_%02d", name, base)
     * setSystemFlag(field, (旧值 & ~(mask << shift)) | ((value & mask) << shift))
     * ```
     * 读侧是 `StageRenderer.arrayFlag()`（StageRenderer.kt:3294-3302），两边**必须**同字段名、同一位序：
     * `bits = 1` ⇒ 每 32 条压进一个字段 `sys_<name>_00` /`_01`…，位序从低到高。
     * 存进 [sys] 的是 **32 位有符号 Int** 的值（引擎里就是 32 位 int）再转 Double：读侧
     * `(sys[...] ?: 0.0).toInt()` 能原样还原，含第 31 位（`shr` 是算术右移，`and mask` 之后
     * 仍然只剩那一位）。
     *
     * 返回写入后的**整字段值**（宿主打日志/验收用；-1 = 参数非法、没写）。
     */
    fun setSysArrayFlag(name: String, index: Int, value: Int, bits: Int = 1): Int {
        if (index < 0 || bits < 1 || bits > 16) return -1
        val count = 32 / bits
        val mask = (1 shl bits) - 1
        val field = "%s_%02d".format(name, index / count)
        val shift = index % count * bits
        val old = (sys["sys_" + field] ?: 0.0).toInt()
        val nv = (old and (mask shl shift).inv()) or ((value and mask) shl shift)
        sys["sys_" + field] = nv.toDouble()
        return nv
    }

    /** PC getArraySystemFlag(name,index,bits=1)（override.nut:7245-7255）：读 sys_<name>_NN 的位段。 */
    fun getSysArrayFlag(name: String, index: Int, bits: Int = 1): Int {
        if (index < 0 || bits < 1 || bits > 16) return 0
        val count = 32 / bits
        val mask = (1 shl bits) - 1
        val base = index / count
        val field = if (base < 10) "$name" + "_0" + base else "$name" + "_" + base
        val old = (sys["sys_" + field] ?: 0.0).toInt()
        return (old shr (index % count * bits)) and mask
    }

    /**
     * PC getArrayFlag(name,index,bits=4)（override.nut:7265-7273）—— game flags；
     * 存进 game[<name>_<base>]，与 flags0 同字段；日程的 sc1_00..sc5_xx 走这里。
     */
    fun getGameArrayFlag(name: String, index: Int, bits: Int = 4): Int {
        if (index < 0 || bits < 1 || bits > 16) return 0
        val count = 32 / bits
        val mask = (1 shl bits) - 1
        // EX646：这是每帧数百次的热点，避免 String.format（等价 "%s_%02d"，base 恒 0..99）
        val base = index / count
        val field = if (base < 10) "$name" + "_0" + base else "$name" + "_" + base
        val old = (game[field] ?: 0.0).toInt()
        return (old shr (index % count * bits)) and mask
    }

    /** PC setArrayFlag(name,index,value,bits=4)（override.nut:7275-7283） */
    fun setGameArrayFlag(name: String, index: Int, value: Int, bits: Int = 4): Int {
        if (index < 0 || bits < 1 || bits > 16) return -1
        val count = 32 / bits
        val mask = (1 shl bits) - 1
        val field = "%s_%02d".format(name, index / count)
        val shift = index % count * bits
        val old = (game[field] ?: 0.0).toInt()
        val nv = (old and (mask shl shift).inv()) or ((value and mask) shl shift)
        game[field] = nv.toDouble()
        return nv
    }

    /**
     * 只清"本局"（剧情标志）—— 开始新游戏用。
     * `sys` / `readed` / `medals` / `routeEnd` 是跨周目的全局属性（PC 的 sysflag0/rdfile），
     * 不能跟着新游戏一起清，否则图鉴/EXTRA 会全空，下一次自动存档还会把 save/0000 写成 0。
     */
    fun resetSlot() {
        game.clear(); str.clear()
    }

    /** 清空（清档用） */
    fun resetAll() {
        game.clear(); str.clear(); sys.clear(); readed.clear(); medals.clear(); routeEnd = -1
    }
}
