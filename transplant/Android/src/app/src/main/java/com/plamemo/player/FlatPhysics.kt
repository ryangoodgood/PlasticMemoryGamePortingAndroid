package com.plamemo.player

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 扁平 E-mote 运行时 · S2.2 物理（ab：hairControl×4 / bustControl×2 / partsControl×2 摆锤）。
 *
 * 口径：eluna runtime.rs 4941-5350（step_bust_physics / step_hair_physics / physics_output_response /
 * apply_pend_bend）+ 3738-3800（初始态）+ sdk.rs 370-433（每 tick：timeline → scene#1 锚点 → physics → 再建场景）。
 *  - 锚点 = scene#1 里 type1 shape 层（center_fronthair/center_sidehair_L/R/center_rearhair/center_bust(_spare)/
 *    center_obj(_spare)）的 post-mesh position（raw_position 经 mesh_chain 逆序 warp）。
 *    **锚点用模型单位（scale=1, coord=0）**：reviewer 裁决（oracle 两种尺度 vs 官方：×1.0 贴合到噪声底、×1.3708 偏大
 *    且与 native×1.3708 一致）→ 官方原生物理吃 pre-player-transform 的模型位姿；eluna 2159-2183 的 p*scale+coord 与官方页
 *    实际行为不符（SetScale 只作用绘制/外层）。
 *  - 无 wind（windSpeed=0）、无 outerForce（convolveCanvasMovementToPhysics=false）、scale 输出=1、mirror=0。
 *  - 初始态在 reset()；tick1 为 first tick（hair/parts：bob+=anchor, dt=0；bust：root_delta=root-anchor, dt=0）。
 *  - 输出直接写回变量（set_evaluated_variable 语义：覆盖值、清 target；物理输出不被 clamp/mirror）。
 *  - 仅 ab 所需：angle=0、无 wind；bend 触发阈值 28.0、步长 0.03125；PHYSICS_MAX_SUBSTEP=1 → delta=1 单步。
 */
class FlatPhysics(model: JSONObject) {
    private val meta = model.getJSONObject("metadata")

    private class Ctl(
        val kind: Int,                 // 0=bust 1=hair 2=parts
        val label: String,
        val base: String,
        val enabled: Boolean,
        val varLr: String, val varLrm: String, val varUd: String,
        // bust
        val spring: Float, val bustGravity: Float, val bustFriction: Float, val bustSx: Float, val bustSy: Float,
        // pend
        val gravity: Float, val fx: Float, val fy: Float, val bRate: Float, val vBound: Float,
        val bendSpd: Float, val bendVol: Float,
        val len0: Float, val len1: Float, val sx0: Float, val sx1: Float, val sy0: Float, val sy1: Float, val udEft: Int,
        // common
        val ofs: Float,
        val op: FloatArray,
        val p: Array<FloatArray>,
        val pv: Array<FloatArray>,
        val bendR: Float, val bendS: Float,
    )

    private class PendSt {
        val bob = Array(2) { FloatArray(3) }
        val vel = Array(2) { FloatArray(3) }
        var bendPhase = 0f
        var bendPower = 0f
        var firstTick = true
        var lastAnchor: FloatArray? = null
    }

    private class BustSt {
        val root = FloatArray(3)
        val bob = FloatArray(3)
        val vel = FloatArray(3)
        val rootDelta = FloatArray(2)
        var controllerFirst = true
        var groupFirst = true
        var lastAnchor: FloatArray? = null
    }

    private val controls = ArrayList<Ctl>()
    private val pendStates = ArrayList<PendSt>()
    private val bustStates = ArrayList<BustSt>()
    private var resetDone = false

    init {
        parse()
        reset()
    }

    private fun ff(o: JSONObject, k: String, d: Float): Float =
        if (o.has(k) && !o.isNull(k)) o.getDouble(k).toFloat() else d

    private fun ii(o: JSONObject, k: String, d: Int): Int =
        if (o.has(k) && !o.isNull(k)) o.getInt(k) else d

    private fun ss(o: JSONObject, k: String, d: String): String =
        if (o.has(k) && !o.isNull(k)) o.optString(k, d) else d

    private fun fieldF(def: JSONObject, key: String, d: Float): Float {
        val p = def.optJSONObject("param")
        if (p != null && p.has(key) && !p.isNull(key)) return p.getDouble(key).toFloat()
        if (def.has(key) && !def.isNull(key)) return def.getDouble(key).toFloat()
        return d
    }

    private fun fieldI(def: JSONObject, key: String, d: Int): Int {
        val p = def.optJSONObject("param")
        if (p != null && p.has(key) && !p.isNull(key)) return p.getInt(key)
        if (def.has(key) && !def.isNull(key)) return def.getInt(key)
        return d
    }

    private fun fieldList2(def: JSONObject, key: String): FloatArray {
        val p = def.optJSONObject("param")
        if (p != null && p.has(key) && !p.isNull(key)) {
            val v = list2(p.opt(key))
            if (v[0] != 0f || v[1] != 0f) return v
        }
        return list2(def.opt(key))
    }

    private fun list2(v: Any?): FloatArray {
        if (v is JSONArray && v.length() > 0) {
            val a = v.optDouble(0, 0.0).toFloat()
            val b = if (v.length() > 1) v.optDouble(1, a.toDouble()).toFloat() else a
            return floatArrayOf(a, b)
        }
        if (v is Number) return floatArrayOf(v.toFloat(), v.toFloat())
        return floatArrayOf(0f, 0f)
    }

    private fun vec3(o: JSONObject?, key: String, dx: Float, dy: Float, dz: Float): FloatArray {
        val v = o?.optJSONObject(key) ?: return floatArrayOf(dx, dy, dz)
        return floatArrayOf(ff(v, "x", dx), ff(v, "y", dy), ff(v, "z", dz))
    }

    private fun vec3List(p: JSONObject?, key: String, fallback: Array<FloatArray>): Array<FloatArray> {
        if (p == null) return fallback
        val arr = p.optJSONArray(key) ?: return fallback
        if (arr.length() != 2) return fallback
        return Array(2) { i ->
            val o = arr.optJSONObject(i) ?: return fallback
            floatArrayOf(ff(o, "x", fallback[i][0]), ff(o, "y", fallback[i][1]), ff(o, "z", fallback[i][2]))
        }
    }

    private fun parse() {
        val bust = meta.optJSONArray("bustControl")
        if (bust != null) for (i in 0 until bust.length()) {
            val d = bust.optJSONObject(i) ?: continue
            val par = d.optJSONObject("param")
            val op = vec3(par, "op", 0f, 0f, 0f)
            // bust 的 param.p / param.pv 是单个 {x,y,z} 对象（hair/parts 才是 2 元素数组）
            val p = arrayOf(vec3(par, "p", 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f))
            val pv = arrayOf(vec3(par, "pv", 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f))
            controls.add(Ctl(0, ss(d, "label", ""), ss(d, "baseLayer", ""), ii(d, "enabled", 1) != 0,
                ss(d, "var_lr", ""), "", ss(d, "var_ud", ""),
                fieldF(d, "spring", 0f), fieldF(d, "gravity", 0f), fieldF(d, "friction", 0f),
                fieldF(d, "scale_x", 1f), fieldF(d, "scale_y", 1f),
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0,
                fieldF(d, "ofs", 0f), op, p, pv, 0f, 0f))
            bustStates.add(BustSt())
        }
        val hair = meta.optJSONArray("hairControl")
        if (hair != null) for (i in 0 until hair.length()) parsePend(hair.optJSONObject(i), 1)
        val parts = meta.optJSONArray("partsControl")
        if (parts != null) for (i in 0 until parts.length()) parsePend(parts.optJSONObject(i), 2)
    }

    private fun parsePend(d: JSONObject?, kind: Int) {
        if (d == null) return
        val par = d.optJSONObject("param")
        val op = vec3(par, "op", 0f, 0f, 0f)
        val p = vec3List(par, "p", arrayOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f)))
        val pv = vec3List(par, "pv", arrayOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f)))
        val len = fieldList2(d, "length")
        val sx = fieldList2(d, "scale_x")
        val sy = fieldList2(d, "scale_y")
        controls.add(Ctl(kind, ss(d, "label", ""), ss(d, "baseLayer", ""), ii(d, "enabled", 1) != 0,
            ss(d, "var_lr", ""), ss(d, "var_lrm", ""), ss(d, "var_ud", ""),
            0f, 0f, 0f, 0f, 0f,
            fieldF(d, "gravity", 0f), fieldF(d, "friction_x", 0f), fieldF(d, "friction_y", 0f),
            fieldF(d, "b_rate", 0f), fieldF(d, "v_bound", 0f),
            fieldF(d, "bend_spd", 0f), fieldF(d, "bend_vol", 0f),
            // 18b（Lead 假设，p0_extra 实测 spare 比值恒 2.98≈0.75/0.25）：hair/parts 的 scale_x 列表顺序对调
            // （var_lr 用 sx[1]=0.25、var_lrm 用 sx[0]=0.75）；scale_y 不动；bust 单值不走这里。
            len[0], len[1], sx[1], sx[0], sy[0], sy[1], fieldI(d, "ud_eft", 0).coerceIn(0, 1),
            fieldF(d, "ofs", 0f), op, p, pv,
            if (par != null) ff(par, "bendR", 0f) else 0f,
            if (par != null) ff(par, "bendS", 0f) else 0f))
        pendStates.add(PendSt())
    }

    /** 重置初始态（每次 evaluate 从 tick0 全新开始；= eluna init_*_states）。 */
    fun reset() {
        var bi = 0
        var pi = 0
        for ((i, c) in controls.withIndex()) {
            if (c.kind == 0) {
                val s = bustStates[bi++]
                s.root[0] = c.op[0]; s.root[1] = c.op[1]; s.root[2] = c.op[2]
                for (k in 0..2) { s.bob[k] = c.p[0][k]; s.vel[k] = c.pv[0][k] }
                s.rootDelta[0] = 0f; s.rootDelta[1] = 0f
                s.controllerFirst = true; s.groupFirst = true; s.lastAnchor = null
            } else {
                val s = pendStates[pi++]
                for (j in 0..1) for (k in 0..2) { s.bob[j][k] = c.p[j][k]; s.vel[j][k] = c.pv[j][k] }
                s.bendPhase = c.bendR; s.bendPower = c.bendS
                s.firstTick = true; s.lastAnchor = null
            }
        }
        resetDone = true
    }

    /** 初始态日志（每 control 一行）。 */
    fun initLog(): String {
        val sb = StringBuilder("phys init controls=" + controls.size + " gravity_down=(0,1) noWind noOuterForce rot=0")
        for (c in controls) {
            val tag = when (c.kind) { 0 -> "bust"; 1 -> "hair"; else -> "parts" }
            if (c.kind == 0) {
                sb.append(" | " + tag + "[" + c.label + "] base=" + c.base + " bob=(" + f2(c.p[0][0]) + "," + f2(c.p[0][1]) + ") vel=(" + f5(c.pv[0][0]) + "," + f5(c.pv[0][1]) + ") ofs=" + f4(c.ofs) + " spring=" + c.spring + " g=" + c.bustGravity + " f=" + c.bustFriction + " sx=" + c.bustSx + " sy=" + c.bustSy)
            } else {
                sb.append(" | " + tag + "[" + c.label + "] base=" + c.base + " bob0=(" + f2(c.p[0][0]) + "," + f2(c.p[0][1]) + ") bob1=(" + f2(c.p[1][0]) + "," + f2(c.p[1][1]) + ") pv1y=" + f5(c.pv[1][1]) + " ofs=" + f4(c.ofs) + " len=(" + c.len0 + "," + c.len1 + ") g=" + c.gravity + " fx=" + c.fx + " fy=" + c.fy + " sx=(" + c.sx0 + "," + c.sx1 + ") sy=(" + c.sy0 + "," + c.sy1 + ") bendR=" + f4(c.bendR) + " bendS=" + c.bendS)
            }
        }
        return sb.toString()
    }

    private fun f2(v: Float) = String.format("%.2f", v)
    private fun f4(v: Float) = String.format("%.4f", v)
    private fun f5(v: Float) = String.format("%.5f", v)

    private val responseK = (Math.PI / 80.0).toFloat()

    /** physics_output_response：atan((1.15*v)*K)/K，K=π/80（不是 deadzone）。 */
    private fun response(v: Float): Float = atan((1.15f * v) * responseK) / responseK

    private fun lerp3(a: FloatArray, b: FloatArray, t: Float) = floatArrayOf(
        a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)

    /**
     * 推进 1 tick：anchors = baseLayer → scene#1 的 post-mesh type1 position（模型坐标）。
     * playerScale/coordX/coordY = 官方页 player.scale / player.coord（DEFAULT 0x201 → p*scale+coord）。
     * 返回输出变量表（按 control 顺序）。
     */
    fun step(tick: Int, anchors: Map<String, FloatArray>, playerScale: Float, coordX: Float, coordY: Float, delta: Float = 1f): LinkedHashMap<String, Float> {
        if (!resetDone) reset()
        val out = LinkedHashMap<String, Float>()
        var bi = 0
        var pi = 0
        for (c in controls) {
            val raw = anchors[c.base] ?: FloatArray(3)
            val anchor = floatArrayOf(raw[0] * playerScale + coordX, raw[1] * playerScale + coordY, raw[2] * playerScale)
            if (c.kind == 0) stepBust(c, bustStates[bi++], anchor, delta, out)
            else stepPend(c, pendStates[pi++], anchor, delta, out)
        }
        return out
    }

    // ---- bust（eluna 4941-5078）----
    private fun stepBust(c: Ctl, s: BustSt, anchor: FloatArray, delta: Float, out: LinkedHashMap<String, Float>) {
        if (!c.enabled) return
        val forced = floatArrayOf(anchor[0], anchor[1], anchor[2]) // 无 outerForce
        if (s.groupFirst) {
            s.groupFirst = false
            stepBustOnce(c, s, 0f, forced, out)
            s.lastAnchor = anchor.copyOf()
            return
        }
        val prev = s.lastAnchor ?: forced
        if (delta > EPS) {
            var elapsed = 0f
            while (delta - EPS > elapsed) {
                val step = min(delta - elapsed, 1f)
                elapsed += step
                val ratio = (elapsed / delta).coerceIn(0f, 1f)
                stepBustOnce(c, s, step, lerp3(prev, forced, ratio), out)
                if (step <= 0f) break
            }
        }
        s.lastAnchor = anchor.copyOf()
    }

    private fun stepBustOnce(c: Ctl, s: BustSt, dt: Float, input: FloatArray, out: LinkedHashMap<String, Float>) {
        if (s.controllerFirst) {
            s.rootDelta[0] = s.root[0] - input[0]
            s.rootDelta[1] = s.root[1] - input[1]
            s.controllerFirst = false
        } else {
            s.root[0] = input[0] + s.rootDelta[0]
            s.root[1] = input[1] + s.rootDelta[1]
        }
        // angle=0 → rotated_down=(0,1,0)
        val dx = s.root[0] - s.bob[0]
        val dy = s.root[1] - s.bob[1]
        val dz = s.root[2] - s.bob[2]
        s.vel[0] += c.spring * dt * dx
        s.vel[1] += c.spring * dt * dy
        s.vel[2] += c.spring * dt * dz
        s.vel[1] += c.bustGravity * dt // down=(0,1)
        val damp = 1f - c.bustFriction * dt
        s.vel[0] *= damp; s.vel[1] *= damp; s.vel[2] *= damp
        s.bob[0] += s.vel[0] * dt; s.bob[1] += s.vel[1] * dt; s.bob[2] += s.vel[2] * dt
        val ox = s.root[0] - s.bob[0]
        val oy = s.root[1] - s.bob[1]
        val lr = response(-ox * c.bustSx)
        val ud = response((-oy - c.ofs) * c.bustSy)
        if (c.varLr.isNotEmpty()) out[c.varLr] = lr
        if (c.varUd.isNotEmpty()) out[c.varUd] = ud
    }

    // ---- hair / parts（eluna 5080-5285）----
    private fun stepPend(c: Ctl, s: PendSt, anchor: FloatArray, delta: Float, out: LinkedHashMap<String, Float>) {
        if (!c.enabled) return
        if (s.firstTick) {
            for (j in 0..1) { s.bob[j][0] += anchor[0]; s.bob[j][1] += anchor[1]; s.bob[j][2] += anchor[2] }
            s.lastAnchor = anchor.copyOf()
            s.firstTick = false
            stepPendOnce(c, s, 0f, anchor, out)
            return
        }
        if (delta <= EPS) return
        val prev = s.lastAnchor ?: anchor
        var elapsed = 0f
        while (delta - EPS > elapsed) {
            val step = min(delta - elapsed, 1f)
            elapsed += step
            val ratio = (elapsed / delta).coerceIn(0f, 1f)
            stepPendOnce(c, s, step, lerp3(prev, anchor, ratio), out)
            if (step <= 0f) break
        }
        s.lastAnchor = anchor.copyOf()
    }

    private fun stepPendOnce(c: Ctl, s: PendSt, dt: Float, anchor: FloatArray, out: LinkedHashMap<String, Float>) {
        val root = floatArrayOf(anchor[0] + c.op[0], anchor[1] + c.op[1], anchor[2] + c.op[2]) // 无 outerForce
        val rest0 = floatArrayOf(root[0], root[1] + c.len0, root[2])
        val rest1 = floatArrayOf(rest0[0], rest0[1] + c.len1, rest0[2])
        val gx = 0f
        val gy = c.gravity // down=(0,1)
        for (j in 0..1) {
            val hx = if (j == 0) root[0] else s.bob[0][0]
            val hy = if (j == 0) root[1] else s.bob[0][1]
            val hz = if (j == 0) root[2] else s.bob[0][2]
            val hbx = s.bob[j][0] - hx
            val hby = s.bob[j][1] - hy
            val hbz = s.bob[j][2] - hz
            val dist = Math.sqrt((hbx * hbx + hby * hby + hbz * hbz).toDouble()).toFloat()
            val segLen = max(if (j == 0) c.len0 else c.len1, 1e-7f)
            if (dist > segLen && dist > 1e-7f) {
                val inv = 1f / dist
                val inx = -hbx * inv
                val iny = -hby * inv
                val inz = -hbz * inv
                val excess = dist - segLen
                if (excess > 0.015625f) {
                    if (j == 1) {
                        s.bob[1][0] += inx * excess; s.bob[1][1] += iny * excess; s.bob[1][2] += inz * excess
                        val radialVel = s.vel[1][0] * inx + s.vel[1][1] * iny + s.vel[1][2] * inz
                        val k = -radialVel * c.vBound * dt
                        s.vel[1][0] += inx * k; s.vel[1][1] += iny * k; s.vel[1][2] += inz * k
                    } else {
                        val k = excess * c.bRate * dt
                        s.vel[0][0] += inx * k; s.vel[0][1] += iny * k; s.vel[0][2] += inz * k
                    }
                }
            }
            s.vel[j][0] += gx * dt
            s.vel[j][1] += gy * dt
            s.vel[j][2] += 0f * dt
            s.vel[j][0] -= s.vel[j][0] * c.fx * dt
            s.vel[j][1] -= s.vel[j][1] * c.fy * dt
            s.bob[j][0] += s.vel[j][0] * dt
            s.bob[j][1] += s.vel[j][1] * dt
            s.bob[j][2] += s.vel[j][2] * dt
        }
        val d0x = rest0[0] - s.bob[0][0]
        val d0y = rest0[1] - s.bob[0][1]
        val d1x = rest1[0] - s.bob[1][0]
        val d1y = rest1[1] - s.bob[1][1]
        var lr = response(-d0x * c.sx0)
        var lrm = response(-d1x * c.sx1)
        val udDisp = if (c.udEft == 0) d0y else d1y
        val ud = response((c.ofs - udDisp) * (if (c.udEft == 0) c.sy0 else c.sy1))
        // apply_pend_bend（bend_spd/bend_vol 非 0 才生效）
        if (c.bendSpd != 0f && c.bendVol != 0f) {
            val trigger = abs(lr)
            if (trigger <= 28.0f) s.bendPower = max(s.bendPower - 0.03125f * dt, 0f)
            else s.bendPower = min(s.bendPower + 0.03125f * dt, 1f)
            val tau = (Math.PI * 2.0).toFloat()
            s.bendPhase = ((s.bendPhase + c.bendSpd * s.bendPower * dt) % tau + tau) % tau
            val bend = sin(s.bendPhase) * s.bendPower * c.bendVol
            lrm += bend
            lr -= bend
        }
        if (c.varLr.isNotEmpty()) out[c.varLr] = lr
        if (c.varLrm.isNotEmpty()) out[c.varLrm] = lrm
        if (c.varUd.isNotEmpty()) out[c.varUd] = ud
    }

    /** 每 tick 日志：锚点（device px，物理输入）+ 各 control 输出。 */
    fun tickLog(tick: Int, anchors: Map<String, FloatArray>, out: Map<String, Float>, playerScale: Float, coordX: Float, coordY: Float): String {
        val sb = StringBuilder("phys t=" + tick + " anchors{")
        var first = true
        for (c in controls) {
            if (!first) sb.append("; ")
            first = false
            val a = anchors[c.base] ?: FloatArray(3)
            sb.append(c.base + "=(" + f1(a[0] * playerScale + coordX) + "," + f1(a[1] * playerScale + coordY) + ")")
        }
        sb.append("} out{")
        first = true
        for ((k, v) in out) {
            if (!first) sb.append(", ")
            first = false
            sb.append(k + "=" + String.format("%.3f", v))
        }
        sb.append("}")
        return sb.toString()
    }

    private fun f1(v: Float) = String.format("%.1f", v)

    companion object {
        private const val EPS = 0.00000011920929f
        private val TAU = (Math.PI * 2.0).toFloat()
    }
}
