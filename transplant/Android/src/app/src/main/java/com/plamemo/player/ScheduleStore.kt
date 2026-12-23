package com.plamemo.player

import android.content.res.AssetManager
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * 日程选择（PC override.nut:7991-10123 ScheduleFunction）。
 *
 * 数据来源：GUI/资源/config/schedule.psb.m.json → assets/config/schedule.json
 *  - data[69]：label(PMx-xx) / info / type / link / pos:[x,y] / disp(6 邻接位)
 *  - hex2index：32×32 网格 → data 下标
 *  - move[69]：四个方向的邻接候选
 *
 * 这里只做**纯数据模型**（无 UI、无渲染）；面板交互在后续阶段接。
 */
object ScheduleStore {
    data class Item(
        val label: String,
        val info: String,
        val type: Int,
        val link: Int,
        val posX: Int,
        val posY: Int,
        val disp: Int
    )

    /** 解锁树条目：第 1 项是先决日程列表，其余为待解锁日程（PC openTreeData） */
    data class UnlockRule(
        val prereqs: List<String>,
        val unlocks: List<String>
    )

    @Volatile var loaded = false
        private set
    var items: List<Item> = emptyList()
        private set
    private var hex2index: IntArray = IntArray(0)
    private var moves: List<List<List<Int>>> = emptyList()
    private var openTree: List<UnlockRule> = emptyList()

    /** PC 的 SC_FLAG_KEYS（注意没有 sc4） */
    val scFlagKeys = listOf("sc1", "sc2", "sc3", "sc5")

    fun load(assets: AssetManager) {
        if (loaded) return
        val text = assets.open("config/schedule.json").bufferedReader().use { it.readText() }
        val j = JSONObject(text)
        val arr = j.getJSONArray("data")
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val pos = o.optJSONArray("pos")
            out.add(Item(
                label = o.optString("label", ""),
                info = o.optString("info", ""),
                type = o.optInt("type", 0),
                link = o.optInt("link", 0),
                posX = pos?.optInt(0, 0) ?: 0,
                posY = pos?.optInt(1, 0) ?: 0,
                disp = o.optInt("disp", 0)
            ))
        }
        items = out
        val h = j.optJSONArray("hex2index")
        val hi = IntArray(h?.length() ?: 0)
        if (h != null) for (i in 0 until h.length()) hi[i] = h.optInt(i, -1)
        hex2index = hi
        val mv = j.optJSONArray("move")
        val mm = ArrayList<List<List<Int>>>(mv?.length() ?: 0)
        if (mv != null) for (i in 0 until mv.length()) {
            val dirs = ArrayList<List<Int>>(4)
            val da = mv.optJSONArray(i)
            if (da != null) for (d in 0 until da.length()) {
                val xs = da.optJSONArray(d)
                val one = ArrayList<Int>(xs?.length() ?: 0)
                if (xs != null) for (k in 0 until xs.length()) one.add(xs.optInt(k, -1))
                dirs.add(one)
            }
            mm.add(dirs)
        }
        moves = mm
        val ot = j.optJSONArray("openTree")
        val rules = ArrayList<UnlockRule>(ot?.length() ?: 0)
        if (ot != null) for (i in 0 until ot.length()) {
            val e = ot.optJSONArray(i) ?: continue
            if (e.length() < 1) continue
            val pre = e.optJSONArray(0)
            val prereqs = ArrayList<String>(pre?.length() ?: 0)
            if (pre != null) for (k in 0 until pre.length()) prereqs.add(pre.optString(k, ""))
            val unlocks = ArrayList<String>(e.length() - 1)
            for (k in 1 until e.length()) unlocks.add(e.optString(k, ""))
            rules.add(UnlockRule(prereqs, unlocks))
        }
        openTree = rules
        loaded = true
    }

    /** PC hex2pos：w=98,h=58，x/y 是配置里的六边形坐标 */
    fun hex2pos(x: Int, y: Int): FloatArray {
        val w = 98f
        val h = 58f
        return floatArrayOf(x * w + (y and 1) * w / 2f, y * h / 2f)
    }

    /** PC pos2index：出界返回 -1 */
    fun pos2index(x: Int, y: Int): Int {
        if (x < 0 || x >= 32 || y < 0 || y >= 32) return -1
        val k = y * 32 + x
        return if (k in hex2index.indices) hex2index[k] else -1
    }

    /** 四个方向的 move 候选（PC createMoveTable 用） */
    fun moveCandidates(index: Int, dir: Int): List<Int> {
        if (index !in moves.indices) return emptyList()
        val d = moves[index]
        if (dir !in d.indices) return emptyList()
        return d[dir]
    }

    /** EX646：正则编译是热点（iconParam 每帧调 ~276 次）—— 提成字段只编译一次 */
    private val labelNumRe = Regex("^(\\d)-(\\d+)$")

    /** PC sceneLabel2Num："2-18" → [2,18]；失败返回 null */
    fun sceneLabel2Num(label: String): Pair<Int, Int>? {
        val m = labelNumRe.find(label) ?: return null
        val a = m.groupValues[1].toIntOrNull() ?: return null
        val b = m.groupValues[2].toIntOrNull() ?: return null
        return a to b
    }

    /** PC label2index：label → data 下标；找不到返回 -1 */
    fun label2index(label: String): Int {
        for (i in items.indices) if (items[i].label == label) return i
        return -1
    }

    /** PC initFlag0()（override.nut:6927-6969）：新档把 9 个起始日程 sc 置 15（→2→1 已见）。sc5 为空。 */
    fun initScFlags() {
        val list = mapOf(
            "sc1" to intArrayOf(1, 4, 14),
            "sc2" to intArrayOf(6, 12, 23, 24, 25),
            "sc3" to intArrayOf(25)
        )
        for ((key, idxs) in list) {
            for (idx in idxs) {
                if (Flow.getGameArrayFlag(key, idx, 4) == 0) {
                    Flow.setGameArrayFlag(key, idx, 15, 4)
                }
            }
        }
    }

    /**
     * PC setupScreen 的 _hexLink 剪枝（override.nut:9122-9199）：
     * disp 里去掉「出界或 sc=0 隐藏邻居」的方向位。dd 是 y 奇偶两套六方向偏移。
     */
    fun prunedHexLink(allSeen: Boolean): IntArray {
        val len = items.size
        val link = IntArray(len)
        val pruned = hex2index.copyOf()
        for (i in items.indices) {
            if (iconParam(items[i].label, allSeen) == 0) {
                val x = items[i].posX; val y = items[i].posY
                if (x in 0..31 && y in 0..31) pruned[y * 32 + x] = -1
            }
        }
        val dd = arrayOf(
            arrayOf(intArrayOf(0,-3), intArrayOf(1,0), intArrayOf(0,3), intArrayOf(-1,3), intArrayOf(-1,0), intArrayOf(-1,-3)),
            arrayOf(intArrayOf(1,-3), intArrayOf(1,0), intArrayOf(1,3), intArrayOf(0,3), intArrayOf(-1,0), intArrayOf(0,-3))
        )
        fun p2i(x: Int, y: Int): Int {
            if (x < 0 || x >= 32 || y < 0 || y >= 32) return -1
            return pruned[y * 32 + x]
        }
        for (i in items.indices) {
            if (iconParam(items[i].label, allSeen) == 0) { link[i] = 0; continue }   // EX634：隐藏节点自己不画连线
            var l = items[i].disp
            val x = items[i].posX; val y = items[i].posY
            val d = dd[y and 1]
            if (p2i(x, y) != -1) {
                for (j in 0 until 6) {
                    if (p2i(x + d[j][0], y + d[j][1]) == -1) {
                        l = l and (1 shl j).inv()
                    }
                }
            }
            link[i] = l
        }
        return link
    }

    /** PC iconParam：::allSeen 时恒 3；否则读 sc<章>_<NN> 的 4-bit 原始值（0=不可见，3/5=已开）。
     *  A2：司生日(2-22) 的 param=4 锁定态不在这里返回（PC 只在 getScheduleButton 对按钮做），
     *  改由 StageRenderer 节点显示处套用，否则 2-22 在 sc=0 时会被误显示为锁定而非隐藏。 */
    fun iconParam(label: String, allSeen: Boolean): Int {
        if (allSeen) return 3
        val n = sceneLabel2Num(label) ?: return 0
        // PC dlcCheckTable（8401-8434）：3-25/2-25/2-24/2-23 是 DLC 日程；本移植内置全部 DLC（check_dlc 恒 true），不返回 0。
        return Flow.getGameArrayFlag("sc" + n.first, n.second, 4)
    }

    /** PC NUM_TUKASA_BD=18：schedule_day+1==18 那天是司的生日；::allSeen 调试态恒真（override.nut:8519-8527）。 */
    fun isTukasaBirthday(allSeen: Boolean = false): Boolean = allSeen || currentDay() == 18

    /** PC calInitParams.hisList：本周目已选过的日程下标集合（schedule_his[0..day-2]） */
    fun alreadySelectedSet(): Set<Int> {
        val s = HashSet<Int>()
        val day = currentDay()
        for (i in 0 until (day - 1)) s.add(Flow.getGameArrayFlag("schedule_his", i, 8))
        return s
    }

    fun isOpened(v: Int): Boolean = v == 3 || v == 5

    /** 当前天（PC tempDay = schedule_day + 1，上限 23） */
    fun currentDay(): Int {
        val d = (Flow.game["schedule_day"] ?: 0.0).toInt() + 1
        return max(1, min(23, d))
    }

    /**
     * PC initFlag0（override.nut:6909-7009）的日程/服装部分：
     *  1) 本局 costume 位图 = 系统 costume 位图，第 0/3 件固定开；costume 数值归 0
     *  2) 系统 sc1_00 非 0 时，把 sys 的 sc1..sc5 原始字段拷回本局
     *  3) 9 个起始根节点：sys 里为 0 的，本局置 15
     *  4) 清本局字符串标志、日程历史、好感、结局标志
     */
    fun initFlag0() {
        Flow.game.clear(); Flow.str.clear()
        for (i in 0 until 15) {
            val sysBit = Flow.getSysArrayFlag("costume", i, 1)
            Flow.setGameArrayFlag("costume", i, if (i == 0 || i == 3) 1 else sysBit, 1)
        }
        Flow.game["costume"] = 0.0
        // PC 判据是原始字段 getSystemFlag("sc1_00") != 0（任意一位），不是 getArraySystemFlag("sc1",0)
        if ((Flow.sys["sys_sc1_00"] ?: 0.0).toInt() != 0) {
            for (key in scFlagKeys) for (i in 0..3) {
                val field = key + "_%02d".format(i)
                Flow.game[field] = (Flow.sys["sys_" + field] ?: 0.0).toDouble()
            }
        }
        val roots = mapOf(
            "sc1" to intArrayOf(1, 4, 14),
            "sc2" to intArrayOf(6, 12, 23, 24, 25),
            "sc3" to intArrayOf(25)
        )
        for ((key, idxs) in roots) for (idx in idxs) {
            if (Flow.getSysArrayFlag(key, idx, 4) == 0) Flow.setGameArrayFlag(key, idx, 15, 4)
        }
        Flow.game["schedule_day"] = 0.0
        Flow.game["isla"] = 0.0
        Flow.game["michiru"] = 0.0; Flow.game["sherry"] = 0.0; Flow.game["eru"] = 0.0
        Flow.game["kaduki"] = 0.0; Flow.game["true_end"] = 0.0
    }

    /**
     * PC mergeSysFlag（override.nut:7013-7082）：只在三个 Isla 结局调用。
     *  - costume：sys 位 = 本局位 OR 既有 sys 位
     *  - sc：本局 3/5 → sys 5；其余非 0 且 sys 为 0 → sys 1
     *  - isla：sys = max(sys, 本局)
     */
    fun mergeSysFlag() {
        for (i in 0 until 15) {
            val b = if (Flow.getGameArrayFlag("costume", i, 1) > 0 || Flow.getSysArrayFlag("costume", i, 1) > 0) 1 else 0
            Flow.setSysArrayFlag("costume", i, b, 1)
            if (b == 1) Flow.sys["costume_" + i] = 1.0 else Flow.sys.remove("costume_" + i)
        }
        val maxMap = mapOf("sc1" to 16, "sc2" to 25, "sc3" to 25, "sc5" to 3)
        for ((key, maxIdx) in maxMap) {
            for (j in 1..maxIdx) {
                val v = Flow.getGameArrayFlag(key, j, 4)
                if (v != 0) {
                    if (v == 3 || v == 5) Flow.setSysArrayFlag(key, j, 5, 4)
                    else if (Flow.getSysArrayFlag(key, j, 4) == 0) Flow.setSysArrayFlag(key, j, 1, 4)
                }
            }
        }
        val curIsla = (Flow.sys["sys_isla"] ?: 0.0).toInt()
        val gameIsla = (Flow.game["isla"] ?: 0.0).toInt()
        if (gameIsla >= curIsla) Flow.sys["sys_isla"] = gameIsla.toDouble()
    }

    /** PC getOpenedScenarioCount（override.nut:9472-9505）：四组 sc 的 32 个槽中 3/5 的个数；DLC 全开。 */
    fun openedCount(): Int {
        var c = 0
        for (key in scFlagKeys) for (i in 0 until 32) if (isOpened(Flow.getGameArrayFlag(key, i, 4))) c++
        return c
    }

    /** PC ScheduleFunction.setupScreen 里的 md12 / md14-17（override.nut:8502-8514），每次打开日程都会检查。 */
    fun onScheduleOpen() {
        Flow.medals.add("md12")
        val n = openedCount()
        if (n >= 1) Flow.medals.add("md14")
        if (n >= 10) Flow.medals.add("md15")
        if (n >= 30) Flow.medals.add("md16")
        if (n >= 50) Flow.medals.add("md17")
    }

    /** PC setupScreen() 的状态迁移：sc 值 2→1、15→2，随后 clear_scn→3、openTree→2 */
    fun migrateScStates() {
        for (key in scFlagKeys) {
            for (i in 0 until 32) {
                when (Flow.getGameArrayFlag(key, i, 4)) {
                    2 -> Flow.setGameArrayFlag(key, i, 1, 4)
                    15 -> Flow.setGameArrayFlag(key, i, 2, 4)
                }
            }
        }
        applyUnlock()
    }

    /**
     * PC setupScreen() 的解锁段（override.nut:9052-9099）：
     *  1) 最近完成的日程 clear_scn → 对应 sc 置 3（无 clear_scn 则跳过）；
     *  2) 遍历 openTree，某条目先决全 isOpened 时，把每个解锁项 sc 置 2（仅当当前为 0）。
     */
    fun applyUnlock() {
        val cs = Flow.str["clear_scn"]
        val csNum = cs?.let { sceneLabel2Num(it) }
        if (csNum == null) return   // PC if(num)（9056）：clear_scn 为空时不跑 clear_scn→3 也不跑 openTree
        Flow.setGameArrayFlag("sc" + csNum.first, csNum.second, 3, 4)
        for (rule in openTree) {
            val allOpened = rule.prereqs.all { label ->
                val n = sceneLabel2Num(label)
                n != null && isOpened(Flow.getGameArrayFlag("sc" + n.first, n.second, 4))
            }
            if (!allOpened) continue
            for (label in rule.unlocks) {
                val n = sceneLabel2Num(label) ?: continue
                if (Flow.getGameArrayFlag("sc" + n.first, n.second, 4) == 0) {
                    Flow.setGameArrayFlag("sc" + n.first, n.second, 2, 4)
                }
            }
        }
    }
}
