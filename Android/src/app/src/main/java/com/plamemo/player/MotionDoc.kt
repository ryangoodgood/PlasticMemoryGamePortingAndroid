package com.plamemo.player

import org.json.JSONArray
import org.json.JSONObject

/**
 * 直接解释 E-mote `pm_*.psb.m.json`（FreeMote 反编译产物）的 motion 面板。
 *
 * 为什么不用烘焙好的部件表：原版的开始界面几乎全是「时间线」——
 *   状态有 lastTime（帧，60fps）与 loopTime（循环点）；
 *   每层 layer 的 frameList 是关键帧（time = 该段结束帧），中间要插值；
 *   priority 本身是条动画，决定绘制顺序（光标会插到标签前后）；
 *   type=3 的层是「嵌套另一个对象的状态」，要按自己的时钟播（摩天轮 615 帧循环）；
 *   parameter（param/select）是离散量，直接「拖动」整条时间线（光标 6 个落点就是这么来的）。
 * 这些一旦在烘焙阶段拍平，就永远对不上原版 —— 所以这里在运行时求值。
 */
class MotionDoc(src: String) {

    class Icon(val left: Float, val top: Float, val w: Float, val h: Float, val ox: Float, val oy: Float)

    /**
     * 顶层 `easing` 的一条曲线：**自然三次样条**。
     * 数据结构：`[{p:[…], x:[…], y:[…]}]` —— `x`/`y` 是采样点（归一化），
     * `p` 是**各节点的二阶导数 M**（端点恒为 0，正是「自然样条」的边界条件）。
     * 校验：把 4 条曲线的 (x,y,p) 代入自然样条的三对角方程
     *   h[i-1]·M[i-1] + 2(h[i-1]+h[i])·M[i] + h[i]·M[i+1] = 6(s[i]-s[i-1])
     * 4 条 × 全部内部节点**相对误差 0.0000** —— 所以 `p` 不是拟合参数，是精确的二阶导。
     * 帧内容上的 `ccc` 就是「这一段用第几条曲线」（`TITLEMENU/show` 的 `bg` t=0 帧写着 `ccc:2`）。
     */
    class Easing(val x: FloatArray, val y: FloatArray, val m: FloatArray)

    class Content(
        val src: String, val icon: String,
        val cx: Float, val cy: Float,
        val zx: Float, val zy: Float,
        val opa: Float, val angle: Float, val bm: Int,
        val timeOffset: Float, val hasContent: Boolean,
        /** 段内缓动曲线索引（帧上的 `ccc`）：<0 = 没写，保持线性 */
        val ccc: Int = -1,
        /** 缩放通道的曲线索引（帧上的 `zcc`）——已解析，暂未接入（见 `ccc` 注释） */
        val zcc: Int = -1,
        /**
         * 帧上的 `mask` 是**属性存在位掩码**（PC 侧逆向证实：parser 只在位存在时才写该属性，
         * 见 `work/_pc_re.md`）。这里把两个位单独解出来，供渲染器做**可开关的**判据实验：
         *  · 0x20000 = `bm` 位：本帧是否显式写了混合模式；
         *  · 0x200   = `color` 位：本帧是否写了颜色。
         * ⚠️ `pm_title` 里全库只有 7 个帧带 `color` 位，其中**两帧没有 `bm` 位**，
         *    而那两帧恰好就是「胶囊闪光副本」（`bt_START/on` t=70、`bt_START/press` t=10）。
         *    「color 位 ⇒ 加法」目前只是**数据相关**（7/7），尚未拿到引擎侧的读点证据。
         */
        val bmExplicit: Boolean = true,
        val hasColor: Boolean = false
    )
    class Layer(
        val type: Int, val label: String,
        val frames: JSONArray, val children: List<Layer>,
        /** type=4 粒子层：可选粒子动作（对象/状态）与上限 */
        val particleMotions: List<Pair<String, String>> = emptyList(),
        val particleMax: Int = 0,
        val particleInterval: Int = 2,
        /**
         * `particleDeleteOutsideScreen`（数据原值 0/1）：1 = 飞出屏幕就删。
         * `pm_title` 里 `bt_START/on` 的 `アイラ1` 是 1，`TITLE_MENU_BASE/cursor` 是 0。
         * ⚠️ 实测（`work/_pc_particle.md`）：标题卡录屏里胶囊周围**看不到粒子**；
         *    菜单粉点的寿命中位 6 帧、**从未出屏**（原地淡出）—— 所以这个标志
         *    不是"寿命"的唯一来源，寿命机制仍未取证（见该文件"不知道"清单）。
         */
        val particleDeleteOutside: Boolean = false
    )
    class State(
        val lastTime: Float, val loopTime: Float,
        val layers: List<Layer>, val priority: JSONArray, val paramRange: Map<String, Float>
    )

    /** 一个待绘制的部件（已换算成绝对屏幕坐标，中心为原点） */
    class Part {
        var tex = ""          // tex#00N
        var icon = ""
        var cx = 0f; var cy = 0f     // 中心（960x544 坐标系）
        var sx = 1f; var sy = 1f
        var opa = 1f
        var angle = 0f
        var bm = 0
        /** 本帧是否显式写了 `bm`（`mask` 位 0x20000）；false 时引擎不清零（逆向结论） */
        var bmExplicit = true
        /** 本帧是否写了 `color`（`mask` 位 0x200）—— 判据实验用，见 [Content.hasColor] */
        var hasColor = false
        var label = ""
        /** 最外层**嵌套层**的 label（例如面板格子是 `bt_03`）——渲染器按它做"第 N 格"的取舍 */
        var srcLayer = ""
        /**
         * 裁剪窗（type=7 的 `clip` 层）：**960×544 舞台坐标**里的矩形 `[x, y, w, h]`（左上角 + 宽高），
         * null = 不裁剪。数据出处：`pm_extra_album` 的 `album/left|right` 里
         * `clip` 层的一帧 `{"coord":[120,10],"zx":23,"zy":13,"mask":98}` ⇒ 368×208 px @(1920,160)。
         */
        var clip: FloatArray? = null
        // type=4 粒子发射器（目标为空的部件）
        var emitter = false
        var pFmin = 3f; var pFmax = 5f        // 每次发射个数
        var pVmin = 0.2f; var pVmax = 0.4f    // 速度（px/帧）
        var pZmin = 0.5f; var pZmax = 1f      // 缩放
        var eW = 32f; var eH = 128f           // 发射区域（px）
        var pMotions: List<Pair<String, String>> = emptyList()
        var pMax = 20
        var pInterval = 2
        /** `particleDeleteOutsideScreen`（数据原值）：1 = 飞出屏幕就删 */
        var pDeleteOutside = false
    }

    val w: Float
    val h: Float
    private val pages = HashMap<String, JSONObject>()      // 页名 → source 节点
    private val objects = HashMap<String, JSONObject>()    // 对象名 → motion 节点
    private val stateCache = HashMap<String, State>()
    private val iconCache = HashMap<String, Icon?>()
    private val easings = ArrayList<Easing>()              // 顶层 easing（引擎的缓动曲线表）
    private var dbg = 0
    /** 当前生效的裁剪窗（type=7 clip 层）；null = 不裁剪。采样过程中按栈式进出。 */
    private var curClip: FloatArray? = null

    /**
     * 取某状态里**指定 label 的层**在时刻 t 的累计位移（含祖先 coord；单位 px，中心坐标系）。
     *
     * 用途：EXTRA 的 9 格缩略图是**本渲染器手绘**的（按 `areaBoxes` 槽心），而翻页动画在
     * `scroll_lay` 这类**容器**上（如 `album/right` 的 `scroll_lay` t=0 `(11520,0)` → t=30 `(0,0)`）。
     * 容器层不产生部件，所以只能直接问它的坐标，才能让手绘的格子跟着一起滑。
     *
     * 返回 null = 这个状态里没有该 label 的层。
     */
    fun layerOffset(obj: String, state: String, label: String, t: Float): FloatArray? {
        val s = st(obj, state) ?: return null
        var found: FloatArray? = null
        fun walk(L: Layer, ox: Float, oy: Float) {
            if (found != null) return
            val sg = segAt(L.frames, t)
            var cx = ox; var cy = oy
            if (sg != null) {
                val i = sg[0].toInt(); val t0 = sg[1]; val t1 = sg[2]
                val cur = contentOf(L.frames, i)
                if (cur != null) {
                    var c = cur
                    if (t1 > t0) {
                        val nx = contentOf(L.frames, i + 1)
                        if (nx != null) c = lerp(cur, nx, ((t - t0) / (t1 - t0)).coerceIn(0f, 1f))
                    }
                    cx += c.cx; cy += c.cy
                }
            }
            if (L.label == label) { found = floatArrayOf(cx, cy); return }
            for (ch in L.children) walk(ch, cx, cy)
        }
        for (L in s.layers) walk(L, 0f, 0f)
        return found
    }

    /**
     * 取某状态里 label 为 `label` 的 **type=7 裁剪层**在时刻 t 的绝对矩形 `[x,y,w,h]`（左上角+宽高）。
     * 与 [layerOffset] 同一套遍历；`zx/zy` 按"尺寸（单位×16=px）"解释（见 [clipRectOf] 的注释）。
     */
    fun layerClip(obj: String, state: String, label: String, t: Float): FloatArray? {
        val s = st(obj, state) ?: return null
        var found: FloatArray? = null
        fun walk(L: Layer, ox: Float, oy: Float) {
            if (found != null) return
            val sg = segAt(L.frames, t)
            var cx = ox; var cy = oy
            var zx = 1f; var zy = 1f
            if (sg != null) {
                val i = sg[0].toInt(); val t0 = sg[1]; val t1 = sg[2]
                val cur = contentOf(L.frames, i)
                if (cur != null) {
                    var c = cur
                    if (t1 > t0) {
                        val nx = contentOf(L.frames, i + 1)
                        if (nx != null) c = lerp(cur, nx, ((t - t0) / (t1 - t0)).coerceIn(0f, 1f))
                    }
                    cx += c.cx; cy += c.cy; zx = c.zx; zy = c.zy
                }
            }
            if (L.label == label && L.type == 7) {
                val cw = zx * 16f; val chh = zy * 16f
                // 数据坐标是**以画布中心为原点**的（contentOf 里 coord 按 px 原样取），
                // 这里换上舞台中心，返回 [x,y,w,h]（左上角 + 宽高，960x544 舞台坐标）。
                found = floatArrayOf(w / 2f + cx - cw / 2f, h / 2f + cy - chh / 2f, cw, chh)
                return
            }
            for (ch in L.children) walk(ch, cx, cy)
        }
        for (L in s.layers) walk(L, 0f, 0f)
        return found
    }

    /**
     * type=7 裁剪窗的舞台矩形。数据：`pm_extra_album` 的 `album/left|right` 里 `clip` 层的一帧是
     * `{"coord":[120,10],"zx":23,"zy":13,"mask":98}`（mask 98 = coord+zx+zy 都有）——
     * 这里的 `zx/zy` 是**尺寸（单位，×16 = px）**，不是普通图层的缩放系数；`coord` 是**中心**。
     * 返回 `[x, y, w, h]`（左上角 + 宽高，960×544 舞台坐标）。
     */
    private fun clipRectOf(c: Content, ox: Float, oy: Float): FloatArray {
        val cw = c.zx * 16f
        val ch = c.zy * 16f
        return floatArrayOf(ox + c.cx - cw / 2f, oy + c.cy - ch / 2f, cw, ch)
    }

    init {
        val j = JSONObject(src)
        val ss = j.optJSONObject("screenSize")
        w = ss?.optDouble("width", 960.0)?.toFloat() ?: 960f
        h = ss?.optDouble("height", 544.0)?.toFloat() ?: 544f
        val so = j.optJSONObject("source")
        if (so != null) for (k in so.keys()) pages[k] = so.getJSONObject(k)
        val ob = j.optJSONObject("object")
        if (ob != null) for (k in ob.keys()) {
            val m = ob.getJSONObject(k).optJSONObject("motion") ?: continue
            objects[k] = m
        }
        // easing：每条是 [{p,x,y}]，四组数组等长（节点数）
        val ea = j.optJSONArray("easing")
        if (ea != null) for (i in 0 until ea.length()) {
            val c = ea.optJSONArray(i)?.optJSONObject(0) ?: continue
            val ex = farr(c.optJSONArray("x"))
            val ey = farr(c.optJSONArray("y"))
            val ep = farr(c.optJSONArray("p"))
            if (ex.size >= 2 && ey.size == ex.size && ep.size == ex.size) easings.add(Easing(ex, ey, ep))
        }
    }

    private fun farr(a: JSONArray?): FloatArray {
        if (a == null) return FloatArray(0)
        val r = FloatArray(a.length())
        for (i in 0 until a.length()) r[i] = a.optDouble(i, 0.0).toFloat()
        return r
    }

    fun easingCount(): Int = easings.size

    /** 第 idx 条 easing 在归一化时间 u 处的进度 s（自然三次样条，p = 节点二阶导） */
    fun easeAt(idx: Int, u: Float): Float {
        val e = easings.getOrNull(idx) ?: return u
        val uu = u.coerceIn(0f, 1f)
        var i = 0
        while (i < e.x.size - 2 && e.x[i + 1] < uu) i++
        val h = e.x[i + 1] - e.x[i]
        if (h <= 0.000001f) return e.y[i]
        val a = (e.x[i + 1] - uu) / h
        val b = (uu - e.x[i]) / h
        return a * e.y[i] + b * e.y[i + 1] +
                ((a * a * a - a) * e.m[i] + (b * b * b - b) * e.m[i + 1]) * h * h / 6f
    }

    fun hasObject(name: String) = objects.containsKey(name)

    fun stateNames(obj: String): List<String> {
        val m = objects[obj] ?: return emptyList()
        return m.keys().asSequence().toList()
    }

    fun icon(page: String, icon: String): Icon? {
        val key = "$page/$icon"
        if (iconCache.containsKey(key)) return iconCache[key]
        val ic = pages[page]?.optJSONObject("icon")?.optJSONObject(icon)?.let {
            Icon(it.optDouble("left", 0.0).toFloat(), it.optDouble("top", 0.0).toFloat(),
                it.optDouble("width", 0.0).toFloat(), it.optDouble("height", 0.0).toFloat(),
                it.optDouble("originX", 0.0).toFloat(), it.optDouble("originY", 0.0).toFloat())
        }
        iconCache[key] = ic
        return ic
    }

    /** 页面名列表（渲染器据此找贴图文件） */
    fun pages(): List<String> = pages.keys.sorted()

    private fun st(obj: String, state: String): State? {
        val key = "$obj/$state"
        stateCache[key]?.let { return it }
        val mv = objects[obj]?.optJSONObject(state) ?: return null
        val layers = ArrayList<Layer>()
        val la = mv.optJSONArray("layer")
        if (la != null) for (i in 0 until la.length()) layers.add(layerOf(la.getJSONObject(i)))
        val params = HashMap<String, Float>()
        val pa = mv.optJSONArray("parameter")
        if (pa != null) for (i in 0 until pa.length()) {
            val p = pa.getJSONObject(i)
            val id = p.optString("id")
            val div = p.optDouble("division", 0.0).toFloat()
            if (id.isNotEmpty() && div > 0f) params[id] = div
        }
        val s = State(
            mv.optDouble("lastTime", 1.0).toFloat(),
            mv.optDouble("loopTime", -1.0).toFloat(),
            layers, mv.optJSONArray("priority") ?: JSONArray(), params
        )
        stateCache[key] = s
        return s
    }

    private fun layerOf(o: JSONObject): Layer {
        val ch = ArrayList<Layer>()
        val ca = o.optJSONArray("children")
        if (ca != null) for (i in 0 until ca.length()) {
            val c = ca.optJSONObject(i)
            if (c != null) ch.add(layerOf(c))
        }
        // type=4 粒子层：particleMotionList = [[对象, 状态], …]
        val pms = ArrayList<Pair<String, String>>()
        val pml = o.optJSONArray("particleMotionList")
        if (pml != null) for (i in 0 until pml.length()) {
            val e = pml.optJSONArray(i) ?: continue
            if (e.length() >= 2) pms.add(e.optString(0) to e.optString(1))
        }
        return Layer(o.optInt("type", 0), o.optString("label"), o.optJSONArray("frameList") ?: JSONArray(), ch,
            pms, o.optInt("particleMaxNum", 0), o.optInt("particle", 2),
            o.optInt("particleDeleteOutsideScreen", 0) != 0)
    }

    /** 某个状态的总时长（帧）。粒子寿命按粒子动作自己的 `lastTime` 取，不再硬编码。 */
    fun stateLastTime(obj: String, state: String): Float = st(obj, state)?.lastTime ?: 0f

    // ---- 时间线求值 -------------------------------------------------------

    /** 取 t（帧）时刻生效的内容段：只在**带 content 的帧**里找，返回 [i, t0, t1] */
    private fun segAt(frames: JSONArray, t: Float): FloatArray? {
        var i = -1
        for (k in 0 until frames.length()) {
            val f = frames.getJSONObject(k)
            if (f.optDouble("time", 0.0).toFloat() <= t + 0.0001f) {
                if (f.optJSONObject("content") != null) i = k
            } else break
        }
        if (i < 0) return null
        val t0 = frames.getJSONObject(i).optDouble("time", 0.0).toFloat()
        var t1 = t0
        for (j in i + 1 until frames.length()) {
            val n = frames.getJSONObject(j)
            if (n.optJSONObject("content") != null) { t1 = n.optDouble("time", 0.0).toFloat(); break }
            // 遇到 type=0 终止帧：保持当前值，不再插值
            break
        }
        return floatArrayOf(i.toFloat(), t0, t1)
    }

    private fun contentOf(frames: JSONArray, i: Int): Content? {
        if (i < 0 || i >= frames.length()) return null
        val c = frames.getJSONObject(i).optJSONObject("content") ?: return null
        val co = c.optJSONArray("coord")
        val mo = c.optJSONObject("motion")
        // 实验开关：把 `opa:0` 当「未设置」。
        // 起因：Press START 胶囊 = 底色 + 一层 bm17 加法（原版实测正好是 2 倍），
        // 而那层加法的帧在 t=30 写了 opa:0，把稳态压成透明了。
        var opa = c.optDouble("opa", 255.0).toFloat()
        if (opaZeroAsUnset && opa == 0f) opa = 255f
        // 帧上的 `mask` = 属性存在位（PC 逆向：parser 只在位存在时写该属性）
        val mask = c.optInt("mask", 0)
        return Content(
            c.optString("src"), c.optString("icon"),
            if (co != null && co.length() > 0) co.optDouble(0, 0.0).toFloat() else 0f,
            if (co != null && co.length() > 1) co.optDouble(1, 0.0).toFloat() else 0f,
            c.optDouble("zx", 1.0).toFloat(), c.optDouble("zy", 1.0).toFloat(),
            opa, c.optDouble("angle", 0.0).toFloat(),
            // 缺省 bm 按 **16**（源码口径：FreeMote `MmoBuilder.cs` 的 DefaultFrameListContent 里
            // `{"bm", 16.ToPsbNumber()}`；16&0x0F=0 → 混合表 idx0 = 普通 alpha）。
            // 帧上的 `mask` 位 0x20000 才表示"本帧显式写了 bm"，没写就沿用默认 16。
            c.optInt("bm", 16),
            mo?.optDouble("timeOffset", 0.0)?.toFloat() ?: 0f,
            true,
            c.optInt("ccc", -1), c.optInt("zcc", -1),
            (mask and 0x20000) != 0, (mask and 0x200) != 0
        )
    }

    @Volatile var opaZeroAsUnset = false

    /**
     * 逐层插值缓动的**实验开关**（key = "对象/状态/label"）。
     * 正常路径已经由数据驱动：帧上的 `ccc` → 顶层 `easing` 曲线（见 [Easing]）。
     * 这个钩子只在「要用录屏实测曲线覆盖数据」时用（做过 A/B，数据版更准，故默认为空）。
     */
    var easeFor: Map<String, (Float, Float, Float) -> Float> = emptyMap()

    /** 在 [t0,t1] 段内插值两个 content（f 是已经过缓动的进度） */
    private fun lerp(a: Content, b: Content, f: Float): Content {
        if (f <= 0f) return a
        if (f >= 1f) return b
        fun m(x: Float, y: Float) = x + (y - x) * f
        return Content(a.src, a.icon, m(a.cx, b.cx), m(a.cy, b.cy), m(a.zx, b.zx), m(a.zy, b.zy),
            m(a.opa, b.opa), m(a.angle, b.angle), a.bm, m(a.timeOffset, b.timeOffset), true,
            a.ccc, a.zcc, a.bmExplicit, a.hasColor)
    }

    /** 某个状态在 t 时刻的绘制顺序（返回层下标，**首个是最前面**） */
    private fun orderAt(s: State, t: Float): IntArray {
        var arr: IntArray? = null
        val pr = s.priority
        for (k in 0 until pr.length()) {
            val p = pr.getJSONObject(k)
            if (p.optDouble("time", 0.0).toFloat() <= t + 0.0001f) {
                val c = p.optJSONArray("content")
                if (c != null && c.length() > 0) {
                    val a = IntArray(c.length())
                    for (j in 0 until c.length()) a[j] = c.optInt(j)
                    arr = a
                }
            } else break
        }
        if (arr != null) return arr
        val n = s.layers.size
        return IntArray(n) { n - 1 - it }
    }

    /**
     * 求值：把一个状态在 t（帧）时的部件按「从后到前」追加进 out。
     * @param elapsed 全局已播帧数（给嵌套状态当自己的时钟；摩天轮/胶囊就是靠它循环）
     * @param params  离散参数（param / select）；命中时用取值当时间轴位置
     */
    fun sample(obj: String, state: String, t: Float, elapsed: Float,
               params: Map<String, Int>, ox: Float, oy: Float, opaMul: Float,
               out: MutableList<Part>, depth: Int = 0,
               selectFor: Map<String, Int> = emptyMap()) {
        if (depth > 6) return
        val s = st(obj, state) ?: return
        // `select` 按「对象」给值：按钮的悬停/按下是每个 bt_* 各自的状态，
        // 用一个全局 select 会把所有按钮一起点亮。所以外层可以按对象名覆盖。
        val prm: Map<String, Int> = selectFor[obj]?.let { params + ("select" to it) } ?: params
        // 离散参数：直接拖动整条时间线
        var tt = t
        for ((k, v) in s.paramRange) {
            prm[k]?.let { pv ->
                tt = pv.toFloat().coerceIn(0f, s.paramRange[k] ?: pv.toFloat())
            }
        }
        // 循环：`loopTime` = **循环下界**，回绕到 loopTime，周期 = lastTime − loopTime。
        // 出处（E-mote 运行时 `emotedriver.dll` 的静态逆向，见 `docs/源码结论.md` §五）：
        //   · 判据 `0x4413C`：`comiss [rbx+0x200](loopTime), 0.0` / `jbe` → loopTime<0 不循环
        //   · 算式 `0x441ED`：`t -= lastTime; t += loopTime;` 循环直到 `t < lastTime`
        //     ⇒ t ← t − (lastTime − loopTime)，`bt_START/on` 的 101−40 = 61 帧 = 实测周期
        //   · `loopEnd` 只存在于 `.mmo` 的命令行解析（timeline 命令），motion 运行时里**没有**
        // 摩天轮（615 帧）与光标脉动（61 帧）都靠它一直转/一直闪；不做取模就会在 lastTime 处「停住」。
        if (s.loopTime >= 0f && s.lastTime > 0f) {
            val len = s.lastTime
            val from = if (s.loopTime <= 0f) 0f else s.loopTime
            val span = len - from
            if (span > 0.0001f && tt >= len) {
                val d = (tt - from) % span
                tt = from + (if (d < 0f) d + span else d)
            }
        }
        val order = orderAt(s, tt)
        // 数组首元素 = 最前面 → 反过来从最后画起
        for (oi in order.size - 1 downTo 0) {
            val li = order[oi]
            val L = s.layers.getOrNull(li) ?: continue
            if (L.type == 1) continue                     // area / 文字框：只用于命中与落点
            val sg = segAt(L.frames, tt)
            val i = if (sg != null) sg[0].toInt() else -1
            val t0 = if (sg != null) sg[1] else 0f
            val t1 = if (sg != null) sg[2] else 0f
            val cur = if (i >= 0) contentOf(L.frames, i) else null
            if (cur == null) {
                // 容器层自身没有 content（帧只是 {t:0,type:0} 终止标记 —— pm_saveload 的
                // `thumbnail` 容器就是这样包着 6 个槽的）。以前这里 `?: continue` 会把
                // children 一起跳过，整棵子树从画面上消失。改成：自身不产生部件（不改 ox/oy），
                // 只把同一套 ox/oy/opaMul 继续往下传给 children。
                if (L.children.isNotEmpty())
                    sampleLayers(L.children, tt, elapsed, params, ox, oy, opaMul, out, depth + 1, selectFor)
                continue
            }
            var c = cur
            if (t1 > t0) {
                val nxt = contentOf(L.frames, i + 1)
                if (nxt != null) {
                    val f = ((tt - t0) / (t1 - t0)).coerceIn(0f, 1f)
                    // 段内缓动：段首帧写的 `ccc` → 顶层 `easing` 的第 N 条曲线；
                    // 没写就保持线性（不全局改，别的面板/段还是原来的行为）。
                    // 例：`TITLEMENU/show` 的 `bg` t=0 帧 `ccc:2` —— 卡片→菜单那 552 px 的上移，
                    // 用 easing[2] 的自然样条算出来的位置与 PC 录屏逐帧差 0.1 px（线性差 259 px）。
                    val ef = if (cur.ccc >= 0) easeAt(cur.ccc, f)
                             else easeFor["$obj/$state/" + L.label]?.invoke(f, t0, t1) ?: f
                    c = lerp(cur, nxt, ef)
                }
            }
            // 先画**自身**、再画 children —— 顺序依据是数据里的扁平层序：
            // `bt_START/on` 的 `layerIndexMap={"icon1":3,"レイヤ1":4}`、`priority=[4,3,2,1,0]`，
            // 扁平下标 0..4 = base(0) / 加法子层(1,2) / t=70 副本(3) / 粒子(4)，**0 在最里面**。
            // 也就是说「父层在下、children 在上」。旧实现先递归 children、后画自身，
            // 加法子层（t=20/22 的 bm:17）一直被不透明的胶囊底色盖住 ——
            // 实测：t=25 时部件表里确有两发 `bm:17@0.50/0.70`，但画面像素等于"单绘"（ratio 1.05）。
            // 改正后 children 叠在底色之上，加法发光才可见。
            if (L.type == 4) {
                // 粒子发射器：本身不画东西，交给渲染器做模拟
                out.add(emitterPart(L, c, ox, oy, opaMul, i))
                continue
            }
            val nested = c.src.isNotEmpty() && !c.src.startsWith("tex#") && objects.containsKey(c.src)
            if (L.label.startsWith("bt_") && dbgLayer < 12) {
                dbgLayer++
                android.util.Log.i("Plamemo", "smpBT layer=" + L.label + " type=" + L.type +
                    " src=" + c.src + " icon=" + c.icon + " en=" + curEnabled.contains(L.label) +
                    " dis=" + curDisabled.contains(L.label) +
                    " vars=" + curVars.filterKeys { it.startsWith(L.label + "::") })
            }
            if (nested) {
                // 嵌套状态用自己的时钟：全局 elapsed + 该帧的 timeOffset
                val nt = elapsed + c.timeOffset
                // `setDisable(层名, 0)`：把该实例从作者态（`disable`）切到 `on`（有内容的格子）
                var instState = c.icon
                if (L.label.isNotEmpty() && curEnabled.contains(L.label) &&
                    stateNames(c.src).contains("on")) instState = "on"
                // `setVariable("层名::变量", v)`：进这个嵌套层时把它自己的变量并进子树参数
                sample(c.src, instState, nt, nt, varsFor(L.label, params), ox + c.cx, oy + c.cy,
                    opaMul * (c.opa / 255f), out, depth + 1, selectFor)
            } else {
                val ic = icon(c.src, c.icon)
                if (ic != null) {
                    val p = Part()
                    p.tex = c.src; p.icon = c.icon; p.label = L.label
                    p.cx = ox + c.cx
                    p.cy = oy + c.cy
                    p.sx = c.zx; p.sy = c.zy
                    p.opa = opaMul * (c.opa / 255f)
                    p.angle = c.angle
                    p.bm = c.bm
                    p.bmExplicit = c.bmExplicit; p.hasColor = c.hasColor
                    p.clip = curClip
                    out.add(p)
                }
            }
            // children 叠在自身之上
            if (L.children.isNotEmpty()) {
                // type=7 = 裁剪窗（`clip`）：子树整体进 scissor（矩形来自该层自己的 coord/zx/zy）
                val oldClip = curClip
                if (L.type == 7) curClip = clipRectOf(c, ox, oy)
                for (ch in L.children) sampleLayers(listOf(ch), tt, elapsed, params,
                    ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
                // 注：children 共用父层参数；按层绑的变量在进入各自嵌套层时由 varsFor 生效
                curClip = oldClip
            }
            continue
        }
    }

    /**
     * 把 type=4 层做成一个「发射器部件」。抽成公共函数是因为它可能出现在**两层位置**：
     *  · 状态顶层（`TITLE_MENU_BASE/cursor` 的 `レイヤ1`）→ 走 [sample]；
     *  · 某个层的 children 里（`bt_START/on` 的 `アイラ1` 挂在 `layer[1]` 下面）→ 走 [sampleLayers]。
     * 早先只有 [sample] 处理 type=4，卡片那个发射器因此**从未发射过**（不会报错，只是没有粒子）。
     */
    private fun emitterPart(L: Layer, c: Content, ox: Float, oy: Float, opaMul: Float, i: Int): Part {
        val p = Part()
        p.emitter = true
        p.label = L.label
        p.cx = ox + c.cx
        p.cy = oy + c.cy
        p.angle = c.angle
        p.eW = 32f * c.zx
        p.eH = 32f * c.zy
        p.pMotions = L.particleMotions
        p.pMax = if (L.particleMax > 0) L.particleMax else 20
        p.pInterval = if (L.particleInterval > 0) L.particleInterval else 2
        p.pDeleteOutside = L.particleDeleteOutside
        p.opa = opaMul * (c.opa / 255f)
        val prt = L.frames.optJSONObject(i)?.optJSONObject("content")?.optJSONObject("prt")
        if (prt != null) {
            p.pFmin = prt.optDouble("fmin", 3.0).toFloat()
            p.pFmax = prt.optDouble("fmax", 5.0).toFloat()
            p.pVmin = prt.optDouble("vmin", 0.2).toFloat()
            p.pVmax = prt.optDouble("vmax", 0.4).toFloat()
            p.pZmin = prt.optDouble("zmin", 0.5).toFloat()
            p.pZmax = prt.optDouble("zmax", 1.0).toFloat()
        }
        return p
    }

    private fun sampleLayers(layers: List<Layer>, t: Float, elapsed: Float, params: Map<String, Int>,
                             ox: Float, oy: Float, opaMul: Float, out: MutableList<Part>, depth: Int,
                             selectFor: Map<String, Int> = emptyMap(),
                             layerVars: Map<String, Int> = emptyMap()) {
        if (depth > 6) return
        for (L in layers) {
            // `setDisable(层名, 1)`：整层（含子树）不出部件
            if (L.label.isNotEmpty() && curDisabled.contains(L.label)) continue
            val sg = segAt(L.frames, t)
            val i = if (sg != null) sg[0].toInt() else -1
            val t0 = if (sg != null) sg[1] else 0f
            val t1 = if (sg != null) sg[2] else 0f
            val cur = if (i >= 0) contentOf(L.frames, i) else null
            if (cur == null) {
                // 同 sample()：没有 content 的容器层不产生部件，但 children 要照常递归。
                if (L.children.isNotEmpty())
                    sampleLayers(L.children, t, elapsed, params, ox, oy, opaMul, out, depth + 1, selectFor)
                continue
            }
            var c = cur
            if (t1 > t0) {
                val nxt = contentOf(L.frames, i + 1)
                if (nxt != null) c = lerp(cur, nxt, ((t - t0) / (t1 - t0)).coerceIn(0f, 1f))
            }
            // type=4：挂在 children 里的发射器（`bt_START/on` 的 `アイラ1`）也要发射
            // 同 sample()：先自身、再 children（扁平层序里父层在 children 之下）
            if (L.type == 4) {
                out.add(emitterPart(L, c, ox, oy, opaMul, i))
                continue
            }
            val nested = c.src.isNotEmpty() && !c.src.startsWith("tex#") && objects.containsKey(c.src)
            if (nested) {
                val nt = elapsed + c.timeOffset
                sample(c.src, c.icon, nt, nt, params, ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
            } else if (icon(c.src, c.icon) != null) {
                val p = Part()
                p.tex = c.src; p.icon = c.icon; p.label = L.label
                p.cx = ox + c.cx; p.cy = oy + c.cy
                p.sx = c.zx; p.sy = c.zy
                p.opa = opaMul * (c.opa / 255f)
                p.angle = c.angle; p.bm = c.bm
                p.bmExplicit = c.bmExplicit; p.hasColor = c.hasColor
                p.clip = curClip
                out.add(p)
            }
            if (L.children.isNotEmpty()) {
                val oldClip = curClip
                if (L.type == 7) curClip = clipRectOf(c, ox, oy)
                sampleLayers(L.children, t, elapsed, params,
                    ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
                curClip = oldClip
            }
        }
    }

    /** 便捷入口：状态在 elapsed 帧时的部件（从后到前） */
    fun parts(obj: String, state: String, elapsed: Float, params: Map<String, Int> = emptyMap(),
              selectFor: Map<String, Int> = emptyMap()): List<Part> {
        val out = ArrayList<Part>(24)
        sample(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, out, 0, selectFor)
        return out
    }

    /**
     * 和 [parts] 一样，但支持**按层名绑变量** —— 对应引擎的 `setVariable("bt_03::comment", n)`
     * （`override.nut` 里逐个格子调用的就是这套：`setVariable(_name + "::no", v)`、
     * `_name + "::new"`、`setDisable(_name, 1)`）。
     *
     * `layerVars` 的 key 形如 `"bt_03::comment"`：采样递归到 label 为 `bt_03` 的嵌套层时，
     * 把它后面的变量并进该子树的 `params`。这样**每格可以有不同参数**，
     * 面板自带的格子层就能直接画出正确内容 —— 不需要另画格子、也不需要手工补偿容器位移。
     *
     * `disabled` = 被 `setDisable(name, 1)` 关掉的层名集合：该层**整体不出部件**
     * （对应原版把没内容的格子隐藏，例如 MOVIE 只有 8 部片时的第 9 格）。
     */
    fun partsWithVars(obj: String, state: String, elapsed: Float,
                      params: Map<String, Int> = emptyMap(),
                      layerVars: Map<String, Int> = emptyMap(),
                      disabled: Set<String> = emptySet(),
                      selectFor: Map<String, Int> = emptyMap(),
                      enabled: Set<String> = emptySet()): List<Part> {
        val out = ArrayList<Part>(24)
        curVars = layerVars
        curDisabled = disabled
        curEnabled = enabled
        try {
            sample(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, out, 0, selectFor)
        } finally {
            curVars = emptyMap()
            curDisabled = emptySet()
            curEnabled = emptySet()
        }
        return out
    }

    /** 当前生效的"按层绑定的变量"（`partsWithVars` 期间有效） */
    private var curVars: Map<String, Int> = emptyMap()

    /** 当前生效的"被 setDisable 关掉的层名" */
    private var curDisabled: Set<String> = emptySet()

    /**
     * 当前生效的"被 `setDisable(name, 0)` **打开**的层名"。
     *
     * 数据事实（`pm_extra_album`）：每个格子 `bt_00` 是 type=3 的嵌套实例，
     * 作者态写的是 `src=thumbnail, icon=disable` —— 也就是**默认停在 `disable` 状态**（空框）。
     * 而 `thumbnail` 对象里另有 `on` 状态（`base` + `thumbnail`(→`on_parts`) + `new` + `waku_b`），
     * `on_parts` 正是"按 `no` 选一张 CG 缩略图"的那层。脚本用 `setDisable(_name, 0)` 打开格子、
     * `setVariable(_name + "::no", _val+1)` 选图（override.nut L3262-3284）。
     * ⇒ 打开 = 把该实例的状态从 `disable` 换成 `on`。
     */
    private var curEnabled: Set<String> = emptySet()
    private var dbgVars = 0
    private var dbgLayer = 0

    /**
     * 子树参数：命中的 `层名::变量` 覆盖到这一层之下的 `params`。
     * 变量名完全按脚本走：`override.nut` L3266-3284 用 `bt_XX::no` / `bt_XX::new`，
     * L3309-3316 用 `bt_XX::disable`（翻页时给"另一组格子"赋值）。
     */
    private fun varsFor(layerLabel: String, params: Map<String, Int>): Map<String, Int> {
        if (curVars.isEmpty() || layerLabel.isEmpty()) return params
        val pre = layerLabel + "::"
        var extra: MutableMap<String, Int>? = null
        for ((k, v) in curVars) {
            if (k.startsWith(pre)) {
                if (extra == null) extra = HashMap()
                extra[k.substring(pre.length)] = v
            }
        }
        if (extra == null) return params
        if (dbgVars++ < 12) android.util.Log.i("Plamemo",
            "varsFor layer=" + layerLabel + " -> " + extra.entries.joinToString(",") { it.key + "=" + it.value })
        val m = HashMap(params)
        m.putAll(extra)
        return m
    }

    /** 命中测试用：返回 (label, 屏幕矩形)；rect = [x,y,w,h]，中心坐标系换算成左上角 */
    fun hitRects(obj: String, state: String, elapsed: Float, params: Map<String, Int> = emptyMap()):
            List<Triple<String, FloatArray, Float>> {
        val res = ArrayList<Triple<String, FloatArray, Float>>()
        val s = st(obj, state) ?: return res
        var tt = elapsed
        for ((k, v) in s.paramRange) params[k]?.let { tt = it.toFloat() }
        for (L in s.layers) {
            if (L.type != 1 && L.label.isEmpty()) continue
            val sg = segAt(L.frames, tt) ?: continue
            val c = contentOf(L.frames, sg[0].toInt()) ?: continue
            val ic = icon(c.src, c.icon)
            val ww = (ic?.w ?: 32f) * c.zx
            val hh = (ic?.h ?: 32f) * c.zy
            res.add(Triple(L.label, floatArrayOf(w / 2f + c.cx - ww / 2f, h / 2f + c.cy - hh / 2f, ww, hh), c.opa))
        }
        return res
    }

    /**
     * type=1（面积 / 文字框）层的舞台矩形（左上角 + 尺寸）。
     * `label` = 最近的 type=3 实例层名（pm_saveload 的 `thumbnail_01..06`），
     * `area`  = 该层自己的 label（`thumbnail` / `area` / `txt01`…）。
     */
    class AreaBox(val label: String, val area: String,
                  val x: Float, val y: Float, val w: Float, val h: Float, val opa: Float)

    /**
     * type=1 层 zx/zy 的单位：**1 单位 = 16 px**。
     * 复算（`pm_saveload`）：`Save_thumbnail/bt` 的 `area` = 27×8，27×16 = 432 **正好等于**
     * 图集里底板 `tex#000/0013` 的宽（432×122，宽轴 0 px 误差）；同一节 `thumbnail` =
     * 11.125×6.25 ⇒ 178×100，而 0013 里那块「PLASTIC MEMORIES」占位图（实测 x 37..162、
     * y 33..88，中心 99.5,60.5）正好落在该矩形（格子内 10..188 / 11..111，中心 99,61）。
     * 项目既有口径同 `docs/编辑器实现注释.md` §12/§13（U=16，用户实机核对过）。
     * 注意：`area` 的高 8×16 = 128 比底板高 6 px（命中区上下各留 3 px），这不是单位错。
     */
    private val unit = 16f

    /**
     * 收集 [obj]/[state] 在 elapsed 帧时所有 type=1 层的舞台矩形。
     * 坐标累加和 [sample] 是同一套：父层 content 的 coord 平移到 children，
     * type=3 实例层进入子对象时再累加实例的 coord。
     * 渲染器据此把槽内缩略图贴到**数据给定的矩形**里，不自己推格子。
     */
    fun areaBoxes(obj: String, state: String, elapsed: Float,
                  params: Map<String, Int> = emptyMap(),
                  selectFor: Map<String, Int> = emptyMap()): List<AreaBox> {
        val out = ArrayList<AreaBox>()
        areaObject(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, "", out, 0, selectFor)
        return out
    }

    private fun areaObject(obj: String, state: String, t: Float, elapsed: Float,
                           params: Map<String, Int>, ox: Float, oy: Float, opaMul: Float,
                           inst: String, out: MutableList<AreaBox>, depth: Int,
                           selectFor: Map<String, Int>) {
        if (depth > 6) return
        val s = st(obj, state) ?: return
        val prm: Map<String, Int> = selectFor[obj]?.let { params + ("select" to it) } ?: params
        var tt = t
        for ((k, v) in s.paramRange) prm[k]?.let { pv -> tt = pv.toFloat().coerceIn(0f, v) }
        if (s.loopTime >= 0f && s.lastTime > 0f) {
            val len = s.lastTime
            val from = if (s.loopTime <= 0f) 0f else s.loopTime
            val span = len - from
            if (span > 0.0001f && tt >= len) {
                val d = (tt - from) % span
                tt = from + (if (d < 0f) d + span else d)
            }
        }
        val order = orderAt(s, tt)
        val layers = ArrayList<Layer>(order.size)
        for (oi in order.size - 1 downTo 0) s.layers.getOrNull(order[oi])?.let { layers.add(it) }
        areaLayers(layers, tt, elapsed, params, ox, oy, opaMul, inst, out, depth, selectFor)
    }

    private fun areaLayers(layers: List<Layer>, t: Float, elapsed: Float, params: Map<String, Int>,
                           ox: Float, oy: Float, opaMul: Float, inst: String,
                           out: MutableList<AreaBox>, depth: Int, selectFor: Map<String, Int>) {
        if (depth > 6) return
        for (L in layers) {
            // `setDisable(层名, 1)`：整层（含子树）不出部件
            if (L.label.isNotEmpty() && curDisabled.contains(L.label)) continue
            val sg = segAt(L.frames, t)
            val i = if (sg != null) sg[0].toInt() else -1
            val cur = if (i >= 0) contentOf(L.frames, i) else null
            if (cur == null) {
                if (L.children.isNotEmpty())
                    areaLayers(L.children, t, elapsed, params, ox, oy, opaMul, inst, out, depth + 1, selectFor)
                continue
            }
            val nx = ox + cur.cx
            val ny = oy + cur.cy
            val nopa = opaMul * (cur.opa / 255f)
            // type=1：coord 是框中心，zx/zy 是框尺寸（单位见 unit）
            if (L.type == 1) {
                out.add(AreaBox(inst, L.label, nx - cur.zx * unit / 2f, ny - cur.zy * unit / 2f,
                    cur.zx * unit, cur.zy * unit, nopa))
            }
            if (L.children.isNotEmpty())
                areaLayers(L.children, t, elapsed, params, nx, ny, nopa, inst, out, depth + 1, selectFor)
            val nested = cur.src.isNotEmpty() && !cur.src.startsWith("tex#") && objects.containsKey(cur.src)
            if (nested) {
                // 实例层（type=3）自己的 label 就是「第几个槽」（thumbnail_01..06）；
                // 其它嵌套（状态机里的 bt→off 之类）沿用外层实例名。
                val nt = elapsed + cur.timeOffset
                areaObject(cur.src, cur.icon, nt, nt, params, nx, ny, nopa,
                    if (L.type == 3) L.label else inst, out, depth + 1, selectFor)
            }
        }
    }
}
