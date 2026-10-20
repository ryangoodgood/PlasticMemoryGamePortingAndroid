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
        val zcc: Int = -1
    )
    class Layer(
        val type: Int, val label: String,
        val frames: JSONArray, val children: List<Layer>,
        /** type=4 粒子层：可选粒子动作（对象/状态）与上限 */
        val particleMotions: List<Pair<String, String>> = emptyList(),
        val particleMax: Int = 0,
        val particleInterval: Int = 2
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
        var label = ""
        // type=4 粒子发射器（目标为空的部件）
        var emitter = false
        var pFmin = 3f; var pFmax = 5f        // 每次发射个数
        var pVmin = 0.2f; var pVmax = 0.4f    // 速度（px/帧）
        var pZmin = 0.5f; var pZmax = 1f      // 缩放
        var eW = 32f; var eH = 128f           // 发射区域（px）
        var pMotions: List<Pair<String, String>> = emptyList()
        var pMax = 20
        var pInterval = 2
    }

    val w: Float
    val h: Float
    private val pages = HashMap<String, JSONObject>()      // 页名 → source 节点
    private val objects = HashMap<String, JSONObject>()    // 对象名 → motion 节点
    private val stateCache = HashMap<String, State>()
    private val iconCache = HashMap<String, Icon?>()
    private val easings = ArrayList<Easing>()              // 顶层 easing（引擎的缓动曲线表）
    private var dbg = 0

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
            pms, o.optInt("particleMaxNum", 0), o.optInt("particle", 2))
    }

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
        return Content(
            c.optString("src"), c.optString("icon"),
            if (co != null && co.length() > 0) co.optDouble(0, 0.0).toFloat() else 0f,
            if (co != null && co.length() > 1) co.optDouble(1, 0.0).toFloat() else 0f,
            c.optDouble("zx", 1.0).toFloat(), c.optDouble("zy", 1.0).toFloat(),
            opa, c.optDouble("angle", 0.0).toFloat(),
            c.optInt("bm", 0),
            mo?.optDouble("timeOffset", 0.0)?.toFloat() ?: 0f,
            true,
            c.optInt("ccc", -1), c.optInt("zcc", -1)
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
            m(a.opa, b.opa), m(a.angle, b.angle), a.bm, m(a.timeOffset, b.timeOffset), true)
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
        // 循环：`loopTime` = 循环起点（-1 不循环，0 = 整段循环）。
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
            if (L.type == 1) continue                     // area：只用于命中
            val sg = segAt(L.frames, tt) ?: continue
            val i = sg[0].toInt(); val t0 = sg[1]; val t1 = sg[2]
            val cur = contentOf(L.frames, i) ?: continue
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
            // 子层（同一坐标系里再画几块）
            if (L.children.isNotEmpty()) {
                for (ch in L.children) sampleLayers(listOf(ch), tt, elapsed, params,
                    ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
            }
            // type=4：粒子发射器。它本身不画东西，交给渲染器去做粒子模拟。
            if (L.type == 4) {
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
                out.add(p)
                continue
            }
            val nested = c.src.isNotEmpty() && !c.src.startsWith("tex#") && objects.containsKey(c.src)
            if (nested) {
                // 嵌套状态用自己的时钟：全局 elapsed + 该帧的 timeOffset
                val nt = elapsed + c.timeOffset
                sample(c.src, c.icon, nt, nt, params, ox + c.cx, oy + c.cy,
                    opaMul * (c.opa / 255f), out, depth + 1, selectFor)
                continue
            }
            val ic = icon(c.src, c.icon) ?: continue
            val p = Part()
            p.tex = c.src; p.icon = c.icon; p.label = L.label
            p.cx = ox + c.cx
            p.cy = oy + c.cy
            p.sx = c.zx; p.sy = c.zy
            p.opa = opaMul * (c.opa / 255f)
            p.angle = c.angle
            p.bm = c.bm
            // 记录锚点尺寸，渲染器直接用 icon 的 rect/origin
            out.add(p)
        }
    }

    private fun sampleLayers(layers: List<Layer>, t: Float, elapsed: Float, params: Map<String, Int>,
                             ox: Float, oy: Float, opaMul: Float, out: MutableList<Part>, depth: Int,
                             selectFor: Map<String, Int> = emptyMap()) {
        if (depth > 6) return
        for (L in layers) {
            val sg = segAt(L.frames, t) ?: continue
            val i = sg[0].toInt(); val t0 = sg[1]; val t1 = sg[2]
            val cur = contentOf(L.frames, i) ?: continue
            var c = cur
            if (t1 > t0) {
                val nxt = contentOf(L.frames, i + 1)
                if (nxt != null) c = lerp(cur, nxt, ((t - t0) / (t1 - t0)).coerceIn(0f, 1f))
            }
            if (L.children.isNotEmpty()) sampleLayers(L.children, t, elapsed, params,
                ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
            val nested = c.src.isNotEmpty() && !c.src.startsWith("tex#") && objects.containsKey(c.src)
            if (nested) {
                val nt = elapsed + c.timeOffset
                sample(c.src, c.icon, nt, nt, params, ox + c.cx, oy + c.cy, opaMul * (c.opa / 255f), out, depth + 1, selectFor)
                continue
            }
            if (icon(c.src, c.icon) == null) continue
            val p = Part()
            p.tex = c.src; p.icon = c.icon; p.label = L.label
            p.cx = ox + c.cx; p.cy = oy + c.cy
            p.sx = c.zx; p.sy = c.zy
            p.opa = opaMul * (c.opa / 255f)
            p.angle = c.angle; p.bm = c.bm
            out.add(p)
        }
    }

    /** 便捷入口：状态在 elapsed 帧时的部件（从后到前） */
    fun parts(obj: String, state: String, elapsed: Float, params: Map<String, Int> = emptyMap(),
              selectFor: Map<String, Int> = emptyMap()): List<Part> {
        val out = ArrayList<Part>(24)
        sample(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, out, 0, selectFor)
        return out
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
}
