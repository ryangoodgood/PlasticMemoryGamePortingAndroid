package com.plamemo.player

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 房间扁平 E-mote 运行时 · 求值器（S2.1：tick 时间线 + 差分 loop + mesh 动帧；S1 静态 = tick 0）。
 *
 * 口径（eluna runtime.rs/emote.rs + flat-reviewer S0/S1 复核 + work/flat_impl/sim_timeline.py）：
 *  - 时间线：PlayTimeline(main, PARALLEL) + PlayTimeline(diff, PARALLEL|DIFFERENCE) 都在 load 时 seek(0)；
 *    每 tick（1/60s）先推进时间线（跨帧才发变量命令：target=帧值、duration=下一帧 time-本 tick -1、
 *    跨帧当 tick 的 command_time = 当前时间线时间），再推进变量过渡（pow(t, exp)，exp=easing==0?1:
 *    easing<0?1/(1-easing):easing+1）；差分是加性叠加（diff*blend=1）；loop 用 loopBegin/loopEnd
 *    （待機ループ02: 0..181，wrap 时 seek(loopBegin) 后仍按 delta 推进本次差分过渡）。
 *  - 普通变量过渡在每 tick 末尾推进（eluna progress_ticks_internal 末尾）；差分过渡在 timeline 进度里推进。
 *  - 帧：取 time<=t 最后一帧；type0=HOLD（冷启动回退上一 content 近似，S2.1 ab 不触发层 HOLD）；
 *    type3 且下一帧非 type0 → 向下一帧插值：coord/angle/zx/zy/sx/sy/opa 线性（ab 无 ccc/acc 等缓动引用），
 *    mesh 控制点线性插值（domain 取当前/下一帧 icon），opa 四舍五入（eluna native_round_nonnegative）。
 *  - 网格：mesh.bp=null 为 identity patch；非空为 4×4 控制点；meshSyncChildMask&8 + meshTransform=1 加入链；
 *    meshCombine=1 同 transform/domain 时按控制点位移相加合并；渲染时按链 rev 顺序 warp。
 *  - 遮罩：ALPHA mask（同 S1）；z 升序稳定排序（同 S1）。
 *  - 只做 S2.1 范围：时间线（主/差分）、frame/mesh 插值、type0 HOLD（层=回退近似）；
 *    不做眨眼/口型/物理/transition/clamp/priority-key 重排（ab 本范围不需要；selector 仍按 arm_type 静态求值）。
 */
class FlatEvaluator(private val bundle: FlatBundle) {

    class Patch(val cp: FloatArray, var domain: FloatArray?) {
        fun combinedWith(other: Patch): Patch {
            // 引擎 combineMesh：dst[i] += src[i] - identity[i]（控制点位移相加）
            val out = FloatArray(32)
            for (i in 0 until 16) {
                val c = (i % 4) / 3f
                val r = (i / 4) / 3f
                out[i * 2] = other.cp[i * 2] + cp[i * 2] - c
                out[i * 2 + 1] = other.cp[i * 2 + 1] + cp[i * 2 + 1] - r
            }
            return Patch(out, domain ?: other.domain)
        }

        /** eluna EmoteMeshPatch::interpolate：控制点线性插值（raw t） */
        fun interpolated(other: Patch, t: Float): Patch {
            val out = FloatArray(32)
            for (i in 0 until 32) out[i] = cp[i] + (other.cp[i] - cp[i]) * t
            return Patch(out, domain ?: other.domain)
        }

        /** 与 identity patch 的最大控制点偏差（判断是否真的动了） */
        fun deviation(): Float {
            var m = 0f
            for (i in 0 until 16) {
                m = max(m, abs(cp[i * 2] - (i % 4) / 3f))
                m = max(m, abs(cp[i * 2 + 1] - (i / 4) / 3f))
            }
            return m
        }
    }

    class Chain(val patch: Patch, val transform: FloatArray, val label: String, val division: Int)

    class Sprite(
        val kind: Int,
        val label: String,
        val full: String,
        val part: String,
        val motion: String,
        val slot: String,
        val icon: String,
        val cx: Float, val cy: Float, val w: Float, val h: Float,
        val world: FloatArray,
        val z: Float,
        val chain: List<Chain>,
        val uv: FloatArray,
        val opacity: Float,
        val color: FloatArray,
        val maskOwner: String?,
    ) {
        var maskIndex: Int = -1
    }

    class Mask(val owner: String, val sources: IntArray)

    class Result(
        val all: List<Sprite>,
        val draw: IntArray,
        val masks: List<Mask>,
        val log: String,
        val orderLog: List<String>,
    )

    private class SrcLayer(val rel: String, val type: Int)
    private class Owner(val path: String, val sources: ArrayList<Pair<String, Int>>)

    // ---- 时间线 ----
    private class TLFrame(val time: Float, val hold: Boolean, val value: Float, val easing: Float)
    private class TLVar(val name: String, val frames: List<TLFrame>)
    private class Target(val start: Float, val target: Float, var elapsed: Float, val dur: Float, val easing: Float)
    private class Timeline(
        val name: String, val diff: Boolean, val loopBegin: Float, val loopEnd: Float, val lastTime: Float,
        val vars: List<TLVar>, val out: HashMap<String, Float>,
    ) {
        var elapsed = 0f
        var finished = false
        val cursors = IntArray(vars.size) { -1 }
        val targets = arrayOfNulls<Target>(vars.size)
    }

    private class FrameState {
        var content: JSONObject? = null
        var coord: FloatArray? = null
        var angle: Float? = null
        var zx: Float? = null
        var zy: Float? = null
        var sx: Float? = null
        var sy: Float? = null
        var fx: Boolean? = null
        var fy: Boolean? = null
        var opa: Float? = null
        var mesh: Patch? = null
        var meshInterp = false
        var meshTt = 0f
        var curIdx = -1
        var nextIdx = -1
        var curTime = 0f
    }

    private val model = bundle.model
    private val meta = model.getJSONObject("metadata")
    private val obj = model.getJSONObject("object")
    private val iconsBySlot: Map<String, JSONObject> = bundle.textures.mapValues { it.value.icons }

    private val vars = HashMap<String, Float>()          // 普通变量当前值（默认 0）
    private val texSlots = HashMap<String, String>()
    private val relInfo = HashMap<String, HashMap<String, SrcLayer>>()
    private val all = ArrayList<Sprite>()
    private val owners = ArrayList<Owner>()
    private val stats = LinkedHashMap<String, Int>()
    private val meshHits = ArrayList<String>()
    private var mainLabel = ""
    private var diffLabel = ""
    private var tickNow = 0
    private var ordinaryTargets = HashMap<String, Target>()
    private var diffState: Timeline? = null
    private var mainState: Timeline? = null

    private fun bump(k: String) { stats[k] = (stats[k] ?: 0) + 1 }

    private fun ff(o: JSONObject, k: String, d: Float): Float =
        if (o.has(k) && !o.isNull(k)) o.getDouble(k).toFloat() else d

    private fun ii(o: JSONObject, k: String, d: Int): Int =
        if (o.has(k) && !o.isNull(k)) o.getInt(k) else d

    private fun key(part: String, motion: String) = part + "\u0000" + motion

    private fun parseBlankIcon(s: String): FloatArray? {
        val p = s.split(':')
        if (p.size != 4) return null
        val w = p[0].toFloatOrNull() ?: return null
        val h = p[1].toFloatOrNull() ?: return null
        val ox = p[2].toFloatOrNull() ?: return null
        val oy = p[3].toFloatOrNull() ?: return null
        if (w <= 0f || h <= 0f || w.isNaN() || h.isNaN()) return null
        return floatArrayOf(-ox, -oy, w, h)
    }

    private fun matMul(a: FloatArray, b: FloatArray): FloatArray = floatArrayOf(
        a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
        a[0] * b[4] + a[1] * b[5] + a[4], a[2] * b[4] + a[3] * b[5] + a[5],
    )

    private fun localMat(fs: FrameState): FloatArray {
        val ang = Math.toRadians((fs.angle ?: 0f).toDouble())
        val co = cos(ang).toFloat()
        val si = sin(ang).toFloat()
        val zx = fs.zx ?: 1f
        val zy = fs.zy ?: 1f
        val sx = fs.sx ?: 0f
        val sy = fs.sy ?: 0f
        val fx = fs.fx ?: false
        val fy = fs.fy ?: false
        // transformOrder [0,3,2,1]：linear = R * S * Shear * Flip
        fun m2(p: FloatArray, q: FloatArray) = floatArrayOf(
            p[0] * q[0] + p[1] * q[2], p[0] * q[1] + p[1] * q[3],
            p[2] * q[0] + p[3] * q[2], p[2] * q[1] + p[3] * q[3],
        )
        val r = floatArrayOf(co, -si, si, co)
        val s = floatArrayOf(zx, 0f, 0f, zy)
        val sh = floatArrayOf(1f, sx, sy, 1f)
        val fl = floatArrayOf(if (fx) -1f else 1f, 0f, 0f, if (fy) -1f else 1f)
        val l = m2(m2(m2(r, s), sh), fl)
        val coord = fs.coord
        val dx = coord?.get(0) ?: 0f
        val dy = coord?.get(1) ?: 0f
        return floatArrayOf(l[0], l[1], l[2], l[3], dx, dy)
    }

    private fun parseMesh(c: JSONObject): Patch? {
        if (!c.has("mesh") || c.isNull("mesh")) return null
        val mesh = c.optJSONObject("mesh") ?: return null
        val dom = parseBlankIcon(c.optString("icon", ""))
        val bp = mesh.opt("bp")
        return when {
            bp == null || bp == JSONObject.NULL -> Patch(identityCp(), dom)
            bp is JSONArray && bp.length() >= 32 -> {
                val cp = FloatArray(32)
                for (i in 0 until 32) cp[i] = bp.getDouble(i).toFloat()
                Patch(cp, dom)
            }
            else -> null
        }
    }

    private fun identityCp(): FloatArray {
        val cp = FloatArray(32)
        for (i in 0 until 16) {
            cp[i * 2] = (i % 4) / 3f
            cp[i * 2 + 1] = (i / 4) / 3f
        }
        return cp
    }

    private fun stateFrom(c: JSONObject?): FrameState {
        val s = FrameState()
        s.content = c
        if (c == null) return s
        val coord = c.optJSONArray("coord")
        if (coord != null && coord.length() >= 2) {
            s.coord = floatArrayOf(coord.getDouble(0).toFloat(), coord.getDouble(1).toFloat(),
                if (coord.length() >= 3) coord.getDouble(2).toFloat() else 0f)
        }
        if (c.has("angle") && !c.isNull("angle")) s.angle = ff(c, "angle", 0f)
        if (c.has("zx") && !c.isNull("zx")) s.zx = ff(c, "zx", 1f)
        if (c.has("zy") && !c.isNull("zy")) s.zy = ff(c, "zy", 1f)
        if (c.has("sx") && !c.isNull("sx")) s.sx = ff(c, "sx", 0f)
        if (c.has("sy") && !c.isNull("sy")) s.sy = ff(c, "sy", 0f)
        if (c.has("fx") && !c.isNull("fx")) s.fx = ff(c, "fx", 0f) != 0f
        if (c.has("fy") && !c.isNull("fy")) s.fy = ff(c, "fy", 0f) != 0f
        if (c.has("opa") && !c.isNull("opa")) s.opa = ff(c, "opa", 255f)
        s.mesh = parseMesh(c)
        return s
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /**
     * 取 t 时刻的层帧状态。type3 且下一帧非 type0 → 插值到下一帧；
     * type0 = HOLD：冷启动无历史状态时回退到更早一帧的 content（S1 近似；S2.1 ab 不触发层 HOLD）。
     */
    private fun evalFrames(fl: JSONArray, t: Float): FrameState? {
        var idx = -1
        for (i in 0 until fl.length()) {
            val fr = fl.optJSONObject(i) ?: continue
            if (ff(fr, "time", 0f) <= t + 1e-6f) idx = i
        }
        if (idx < 0) return null
        var cur = fl.optJSONObject(idx) ?: return null
        val curType = ii(cur, "type", 3)
        if (curType == 0) {
            bump("frame_hold")
            var j = idx
            while (j >= 0 && fl.optJSONObject(j)?.optJSONObject("content") == null) j--
            if (j < 0) return null
            cur = fl.optJSONObject(j) ?: return null
            val st = stateFrom(cur.optJSONObject("content"))
            st.curIdx = idx
            st.curTime = ff(cur, "time", 0f)
            return st
        }
        val st = stateFrom(cur.optJSONObject("content"))
        st.curIdx = idx
        st.curTime = ff(cur, "time", 0f)
        val next = if (idx + 1 < fl.length()) fl.optJSONObject(idx + 1) else null
        if (curType == 3 && next != null && ii(next, "type", 3) != 0) {
            val nc = next.optJSONObject("content")
            if (nc != null) {
                val span = ff(next, "time", 0f) - st.curTime
                if (span > 1e-6f) {
                    val tt = ((t - st.curTime) / span).coerceIn(0f, 1f)
                    val ns = stateFrom(nc)
                    interpolate(st, ns, tt)
                    st.nextIdx = idx + 1
                    st.meshTt = tt
                    if (tt > 1e-5f && tt < 1f - 1e-5f) bump("frame_interp")
                }
            }
        }
        return st
    }

    private fun interpolate(st: FrameState, ns: FrameState, tt: Float) {
        val a = st.coord ?: ZERO3
        val b = ns.coord ?: ZERO3
        st.coord = floatArrayOf(lerp(a[0], b[0], tt), lerp(a[1], b[1], tt), lerp(a[2], b[2], tt))
        st.angle = lerp(st.angle ?: 0f, ns.angle ?: 0f, tt)
        st.zx = lerp(st.zx ?: 1f, ns.zx ?: 1f, tt)
        st.zy = lerp(st.zy ?: 1f, ns.zy ?: 1f, tt)
        st.sx = lerp(st.sx ?: 0f, ns.sx ?: 0f, tt)
        st.sy = lerp(st.sy ?: 0f, ns.sy ?: 0f, tt)
        st.opa = Math.floor((lerp(st.opa ?: 255f, ns.opa ?: 255f, tt) + 0.5f).toDouble()).toFloat()
        val am = st.mesh
        val bm = ns.mesh
        if (am != null && bm != null) {
            st.mesh = am.interpolated(bm, tt)
            st.meshInterp = true
        }
    }

    // ---- 时间线（eluna runtime.rs 命令流口径）----
    private fun easingExp(e: Float): Float =
        if (!e.isFinite() || e == 0f) 1f else if (e < 0f) 1f / (1f - e) else e + 1f

    private fun ease(t: Float, e: Float): Float =
        t.coerceIn(0f, 1f).toDouble().pow(easingExp(e).toDouble()).toFloat()

    private fun buildTimeline(label: String, diff: Boolean, out: HashMap<String, Float>): Timeline? {
        val tc = meta.optJSONArray("timelineControl") ?: return null
        var ent: JSONObject? = null
        for (i in 0 until tc.length()) {
            val e = tc.optJSONObject(i) ?: continue
            if (e.optString("label", "") == label) { ent = e; break }
        }
        val e = ent ?: return null
        val varsList = ArrayList<TLVar>()
        var parsedLast = 0f
        val vl = e.optJSONArray("variableList")
        if (vl != null) for (i in 0 until vl.length()) {
            val tv = vl.optJSONObject(i) ?: continue
            val name = tv.optString("label", "")
            if (name.isEmpty()) continue
            val frames = ArrayList<TLFrame>()
            val fl = tv.optJSONArray("frameList")
            if (fl != null) for (j in 0 until fl.length()) {
                val fr = fl.optJSONObject(j) ?: continue
                val tm = ff(fr, "time", 0f)
                parsedLast = tm
                val hold = ii(fr, "type", 0) == 0
                if (hold) {
                    frames.add(TLFrame(tm, true, 0f, 0f))
                } else {
                    val ct = fr.optJSONObject("content")
                    if (ct != null) {
                        val v = ff(ct, "value", 0f)
                        if (v.isFinite()) frames.add(TLFrame(tm, false, v, ff(ct, "easing", 0f)))
                    } else frames.add(TLFrame(tm, true, 0f, 0f))
                }
            }
            varsList.add(TLVar(name, frames))
        }
        val authoredLast = ff(e, "lastTime", -1f)
        val last = if (authoredLast >= 0f) authoredLast else parsedLast
        return Timeline(label, diff, ff(e, "loopBegin", -1f), ff(e, "loopEnd", -1f), last, varsList, out)
    }

    private fun issue(tl: Timeline, vi: Int, frameIdx: Int, cmdTime: Float) {
        val v = tl.vars[vi]
        val fr = v.frames[frameIdx]
        if (fr.hold) return
        val nextT = if (frameIdx + 1 < v.frames.size) v.frames[frameIdx + 1].time else cmdTime
        val dur = max(0f, nextT - cmdTime - 1f)
        val cur = tl.out[v.name] ?: 0f
        if (dur <= 0f) {
            tl.out[v.name] = fr.value
            tl.targets[vi] = null
        } else {
            tl.targets[vi] = Target(cur, fr.value, 0f, dur, fr.easing)
        }
    }

    private fun seekTimeline(tl: Timeline, t: Float) {
        tl.elapsed = t
        for (vi in tl.vars.indices) {
            val v = tl.vars[vi]
            if (v.frames.isEmpty()) continue
            var cur = -1
            var latest = -1
            for (i in v.frames.indices) {
                if (v.frames[i].time > t + 1e-6f) break
                cur = i
                if (!v.frames[i].hold) latest = i
            }
            tl.cursors[vi] = cur
            if (latest >= 0) issue(tl, vi, latest, t)
        }
    }

    private fun advanceTimelineTo(tl: Timeline, target: Float, inclusive: Boolean) {
        for (vi in tl.vars.indices) {
            val v = tl.vars[vi]
            if (v.frames.isEmpty()) continue
            var cur = tl.cursors[vi]
            while (true) {
                val ni = if (cur == -1) 0 else cur + 1
                if (ni >= v.frames.size) break
                val nt = v.frames[ni].time
                val crossed = if (inclusive) target >= nt else target > nt
                if (!crossed) break
                cur = ni
                if (tl.diff) issue(tl, vi, cur, target) else issueOrdinary(tl, vi, cur, target)
            }
            tl.cursors[vi] = cur
        }
        tl.elapsed = target
    }

    /** 推进该时间线 delta tick（含 authored loop 与差分过渡推进）。 */
    private fun progressTimeline(tl: Timeline, delta: Float) {
        if (tl.finished) return
        var remaining = delta
        var current = tl.elapsed
        val authoredLoop = tl.loopBegin >= 0f && tl.loopEnd > tl.loopBegin
        if (authoredLoop) {
            while (remaining > 0f && tl.loopEnd > tl.loopBegin) {
                val toEnd = max(0f, tl.loopEnd - current)
                if (remaining < toEnd) {
                    current += remaining
                    advanceTimelineTo(tl, current, true)
                    remaining = 0f
                } else {
                    advanceTimelineTo(tl, tl.loopEnd, false)
                    remaining -= toEnd
                    current = tl.loopBegin
                    seekTimeline(tl, tl.loopBegin)
                    if (toEnd <= 1e-6f && remaining > 0f) remaining = 0f
                }
            }
        } else {
            val end = max(0f, tl.lastTime)
            val target = min(current + remaining, end)
            advanceTimelineTo(tl, target, true)
            tl.elapsed = target
            if (target >= end - 1e-6f) tl.finished = true
        }
        if (tl.diff) progressDiffTargets(tl, delta)
    }

    private fun progressDiffTargets(tl: Timeline, delta: Float) {
        for (vi in tl.vars.indices) {
            val tgt = tl.targets[vi] ?: continue
            tgt.elapsed = min(tgt.elapsed + delta, max(0f, tgt.dur))
            val tt = if (tgt.dur <= 0f) 1f else (tgt.elapsed / tgt.dur).coerceIn(0f, 1f)
            tl.out[tl.vars[vi].name] = tgt.start + (tgt.target - tgt.start) * ease(tt, tgt.easing)
            if (tt >= 1f) tl.targets[vi] = null
        }
    }

    /** 普通变量过渡（每 tick 末尾推进一次；所有带 target 的变量）。 */
    private fun progressOrdinaryTargets(delta: Float) {
        val it = ordinaryTargets.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val tgt = e.value
            tgt.elapsed = min(tgt.elapsed + delta, max(0f, tgt.dur))
            val tt = if (tgt.dur <= 0f) 1f else (tgt.elapsed / tgt.dur).coerceIn(0f, 1f)
            vars[e.key] = tgt.start + (tgt.target - tgt.start) * ease(tt, tgt.easing)
            if (tt >= 1f) it.remove()
        }
    }

    private fun initVars(pose: Int, tick: Int): String {
        val notes = StringBuilder()
        val vl = meta.optJSONArray("variableList")
        if (vl != null) for (i in 0 until vl.length()) {
            val v = vl.optJSONObject(i) ?: continue
            vars.putIfAbsent(v.optString("label", ""), 0f)
        }
        mainLabel = "好感度C待機ポーズ" + (if (pose < 10) "0" + pose else "" + pose)
        diffLabel = "待機ループ02"
        tickNow = tick
        ordinaryTargets = HashMap()
        // main 的普通变量写入共享 vars；diff 写入自己的 diffVals（加性叠加）
        val main = buildTimeline(mainLabel, false, vars)
        val diff = buildTimeline(diffLabel, true, HashMap())
        mainState = main
        diffState = diff
        if (main == null) notes.append("main_missing;")
        if (diff == null) notes.append("diff_missing;")
        if (main != null) seekOrdinary(main, 0f)
        if (diff != null) seekTimeline(diff, 0f)
        var cur = 0
        while (cur < tick) {
            if (main != null) progressTimeline(main, 1f)
            if (diff != null) progressTimeline(diff, 1f)
            progressOrdinaryTargets(1f)
            cur++
        }
        // 差分叠加（blend=1.0）：final = ordinary + diff
        if (diff != null) {
            for ((k, v) in diff.out) {
                // 普通变量才叠加；special（selector/eye/mouth）在 eluna 走普通 setter（ab 本范围无）
                vars[k] = (vars[k] ?: 0f) + v
            }
        }
        // selectorControl（arm_type → fade_a..e；S2.1 仍按当前 arm_type 静态求值，selector 动态留 S2.2）
        val sels = meta.optJSONArray("selectorControl")
        if (sels != null) for (i in 0 until sels.length()) {
            val sc = sels.optJSONObject(i) ?: continue
            if (ii(sc, "enabled", 1) == 0) continue
            val idx = Math.round(vars[sc.optString("label", "")] ?: 0f)
            val opts = sc.optJSONArray("optionList") ?: continue
            for (j in 0 until opts.length()) {
                val o = opts.optJSONObject(j) ?: continue
                vars[o.optString("label", "")] = if (j == idx) ff(o, "onValue", 0f) else ff(o, "offValue", 1f)
            }
        }
        val nz = vars.entries.filter { it.value != 0f }.sortedBy { it.key }.joinToString(",") { it.key + "=" + String.format("%.4f", it.value) }
        return "tick=" + tick + " main=" + mainLabel + "@t=0 diff=" + diffLabel +
            "(loop " + (diff?.loopBegin ?: -1f).toInt() + ".." + (diff?.loopEnd ?: -1f).toInt() + ")" +
            " vars={" + nz + "}" + notes
    }

    /** 普通时间线的 seek(0)：命令写入共享 vars + ordinaryTargets（每 tick 末尾推进）。 */
    private fun seekOrdinary(tl: Timeline, t: Float) {
        tl.elapsed = t
        for (vi in tl.vars.indices) {
            val v = tl.vars[vi]
            if (v.frames.isEmpty()) continue
            var cur = -1
            var latest = -1
            for (i in v.frames.indices) {
                if (v.frames[i].time > t + 1e-6f) break
                cur = i
                if (!v.frames[i].hold) latest = i
            }
            tl.cursors[vi] = cur
            if (latest >= 0) issueOrdinary(tl, vi, latest, t)
        }
    }

    private fun issueOrdinary(tl: Timeline, vi: Int, frameIdx: Int, cmdTime: Float) {
        val v = tl.vars[vi]
        val fr = v.frames[frameIdx]
        if (fr.hold) return
        val nextT = if (frameIdx + 1 < v.frames.size) v.frames[frameIdx + 1].time else cmdTime
        val dur = max(0f, nextT - cmdTime - 1f)
        val cur = vars[v.name] ?: 0f
        if (dur <= 0f) {
            vars[v.name] = fr.value
            ordinaryTargets.remove(v.name)
        } else {
            ordinaryTargets[v.name] = Target(cur, fr.value, 0f, dur, fr.easing)
        }
    }

    private fun colorOf(c: JSONObject): FloatArray {
        if (!c.has("color") || c.isNull("color")) return floatArrayOf(1f, 1f, 1f, 1f)
        val bm = ii(c, "bm", 0x10)
        val neutral = if ((bm and 0xF0) == 0x10) 128f else 255f
        val raw = c.opt("color")
        if (raw !is Number) return floatArrayOf(1f, 1f, 1f, 1f)
        val packed = raw.toInt()
        return floatArrayOf(
            ((packed ushr 16) and 0xFF) / neutral,
            ((packed ushr 8) and 0xFF) / neutral,
            (packed and 0xFF) / neutral,
            ((packed ushr 24) and 0xFF) / 255f,
        )
    }

    private fun resolveSlot(src: String, part: String, motion: String): String? {
        if (bundle.textures.containsKey(src)) return src
        val ts = texSlots[key(part, motion)]
        if (ts != null && bundle.textures.containsKey(ts)) return ts
        if (src != "tex") return null
        return when (part) {
            "face_parts", "head_parts" -> if (bundle.textures.containsKey("head")) "head" else null
            "ex_parts_a" -> if (bundle.textures.containsKey("ex_a")) "ex_a" else null
            else -> {
                if (bundle.textures.containsKey("body")) "body"
                else bundle.textures.keys.firstOrNull { it != "head" && it != "ex_a" }
            }
        }
    }

    private fun walkMotion(
        part: String, motion: String, world: FloatArray, wz: Float, chain: List<Chain>, opacity: Float,
        maskOwner: String?, scopePrefix: String, fallback: Float,
    ) {
        val mv = obj.optJSONObject(part)?.optJSONObject("motion")?.optJSONObject(motion)
        if (mv == null) { bump("missing_motion"); return }
        val params = mv.optJSONArray("parameter")
        val mtime = if (params != null && params.length() > 0) {
            val p0 = params.optJSONObject(0)
            if (p0 != null) paramTime(p0, fallback) else fallback
        } else fallback
        val layers = mv.optJSONArray("layer") ?: return
        val motionRoot = scopePrefix
        for (k in 0 until layers.length()) {
            val l = layers.optJSONObject(k) ?: continue
            walkLayer(l, part, motion, params, mtime, motionRoot, world, wz, chain, opacity, maskOwner, scopePrefix)
        }
    }

    private fun walkLayer(
        layer: JSONObject, part: String, motion: String, params: JSONArray?, mtime: Float, motionRoot: String,
        world: FloatArray, wz: Float, chain: List<Chain>, opacity: Float, maskOwnerIn: String?, scopePrefix: String,
    ) {
        val lt = ii(layer, "type", 0)
        val label = layer.optString("label", "")
        val full = scopePrefix + "/" + label
        val fl = layer.optJSONArray("frameList")
        var t = mtime
        if (layer.has("parameterize") && !layer.isNull("parameterize")) {
            val pz = layer.opt("parameterize")
            val param = when {
                pz is JSONObject -> pz
                pz is Number && params != null && pz.toInt() >= 0 && pz.toInt() < params.length() -> params.optJSONObject(pz.toInt())
                else -> null
            }
            if (param != null) t = paramTime(param, mtime)
        }
        val fs = if (fl != null) evalFrames(fl, t) else null
        val c = fs?.content ?: EMPTY
        val needL = fs != null && (fs.coord != null || fs.angle != null || fs.zx != null || fs.zy != null ||
            fs.sx != null || fs.sy != null || fs.fx != null || fs.fy != null)
        val local = if (fs != null && needL) localMat(fs) else IDENTITY
        val ownWorld = matMul(world, local)
        val ownZ = wz + (fs?.coord?.get(2) ?: 0f)
        val opaRaw = fs?.opa ?: 255f
        val inherit = ii(layer, "inheritMask", 0)
        val baseOp = (if ((inherit and 0x400) != 0) opacity else 1f) * (opaRaw / 255f)

        val st = ii(layer, "stencilType", 0)
        val mlist = layer.optJSONArray("stencilCompositeMaskLayerList")
        val isOwner = lt == 12 && (st and 4) != 0 && mlist != null && mlist.length() > 0
        var ownerPath = maskOwnerIn
        if (isOwner) {
            ownerPath = full
            val rels = relInfo[key(part, motion)]
            val srcs = ArrayList<Pair<String, Int>>()
            for (i in 0 until mlist!!.length()) {
                val nm = mlist.optString(i, "")
                val sl = rels?.get(nm)
                if (sl != null) srcs.add(motionRoot + sl.rel to sl.type) else bump("mask_src_missing")
            }
            owners.add(Owner(full, srcs))
        }

        // 可绘制精灵 / blank 形状（遮罩源）
        if (lt == 0 && fs != null && c.has("src") && !c.isNull("src")) {
            val src = c.optString("src", "")
            val icon = c.optString("icon", "")
            if (src == "blank") {
                val dom = parseBlankIcon(icon)
                if (dom != null) {
                    all.add(Sprite(1, label, full, part, motion, "", icon, dom[0] + dom[2] * 0.5f, dom[1] + dom[3] * 0.5f,
                        dom[2], dom[3], ownWorld, ownZ, chain, ZERO_UV, baseOp, ONES, ownerPath))
                    bump("shape")
                } else bump("skip_blank")
            } else {
                val slot = resolveSlot(src, part, motion)
                val ic = if (slot != null && icon.isNotEmpty()) iconsBySlot[slot]?.optJSONObject(icon) else null
                if (slot != null && ic != null) {
                    val iw = ff(ic, "width", 0f); val ih = ff(ic, "height", 0f)
                    val ox = ff(ic, "originX", 0f); val oy = ff(ic, "originY", 0f)
                    val cx: Float; val cy: Float
                    if (ii(layer, "meshTransform", 0) == 0) { cx = -ox + iw * 0.5f; cy = -oy + ih * 0.5f } else { cx = 0f; cy = 0f }
                    all.add(Sprite(0, label, full, part, motion, slot, icon, cx, cy, iw, ih, ownWorld, ownZ, chain,
                        floatArrayOf(ff(ic, "left", 0f), ff(ic, "top", 0f), iw, ih), baseOp, colorOf(c), ownerPath))
                    bump("sprite")
                } else bump(if (slot == null) "skip_noslot_" + src else "skip_unresolved")
            }
        }

        // 网格链（含插值后的 patch；meshCombine 位移相加）
        var childChain = chain
        val patch = fs?.mesh
        if (patch != null) {
            val sync = ii(layer, "meshSyncChildMask", 0)
            if ((sync and 8) != 0 && ii(layer, "meshTransform", 0) == 1) {
                val mdiv = max(1, ii(layer, "meshDivision", 0))
                val dev = patch.deviation()
                val last = childChain.lastOrNull()
                if (ii(layer, "meshCombine", 0) != 0 && last != null &&
                    sameDomain(last.patch.domain, patch.domain) && last.transform.contentEquals(ownWorld)
                ) {
                    val lp = Patch(patch.cp.copyOf(), patch.domain).combinedWith(last.patch)
                    childChain = childChain.dropLast(1) + Chain(lp, ownWorld, label, max(mdiv, last.division))
                    bump("chain_combine")
                } else {
                    childChain = childChain + Chain(Patch(patch.cp.copyOf(), patch.domain), ownWorld, label, mdiv)
                    bump("chain_append")
                }
                if (dev > 1e-4f) {
                    bump("mesh_nonidentity")
                    if (meshHits.size < 16) {
                        val fr = "f" + fs.curIdx + (if (fs.nextIdx >= 0) "->" + fs.nextIdx + "@" + String.format("%.3f", fs.meshTt) else "")
                        meshHits.add(label + ":" + fr + ":dev=" + String.format("%.4f", dev))
                    }
                }
            }
        }

        // type 3：嵌套 motion（src=对象名，icon=motion 名）；层自身 children 继续走
        if (lt == 3) {
            val src = c.optString("src", "")
            val icon = c.optString("icon", "")
            val pv = obj.optJSONObject(src)
            val hasMotion = pv != null && pv.optJSONObject("motion")?.optJSONObject(icon) != null
            if (src.isNotEmpty() && icon.isNotEmpty() && hasMotion) {
                val to = c.optJSONObject("motion")
                val tof = if (to != null) ff(to, "timeOffset", 0f) else 0f
                walkMotion(src, icon, ownWorld, ownZ, childChain, baseOp, ownerPath, full, mtime + tof)
            } else {
                bump("type3_missing_" + src)
            }
        }
        val children = layer.optJSONArray("children") ?: return
        for (k in 0 until children.length()) {
            val ch = children.optJSONObject(k) ?: continue
            walkLayer(ch, part, motion, params, mtime, motionRoot, ownWorld, ownZ, childChain, baseOp, ownerPath, full)
        }
    }

    private fun sameDomain(a: FloatArray?, b: FloatArray?): Boolean {
        if (a == null || b == null) return a == null && b == null
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i] != b[i]) return false
        return true
    }

    private fun buildRelInfo() {
        val parts = obj.keys()
        while (parts.hasNext()) {
            val part = parts.next()
            val pv = obj.optJSONObject(part) ?: continue
            val motions = pv.optJSONObject("motion") ?: continue
            val mk = motions.keys()
            while (mk.hasNext()) {
                val mn = mk.next()
                val mv = motions.optJSONObject(mn) ?: continue
                val mp = HashMap<String, SrcLayer>()
                val layers = mv.optJSONArray("layer")
                if (layers != null) {
                    fun rec(arr: JSONArray, base: String) {
                        for (i in 0 until arr.length()) {
                            val L = arr.optJSONObject(i) ?: continue
                            val lab = L.optString("label", "")
                            val p = base + "/" + lab
                            if (!mp.containsKey(lab)) mp[lab] = SrcLayer(p, ii(L, "type", 0))
                            L.optJSONArray("children")?.let { rec(it, p) }
                        }
                    }
                    rec(layers, "")
                }
                relInfo[key(part, mn)] = mp
                val ts = mv.opt("_texSlot")
                if (ts is String && ts.isNotEmpty()) texSlots[key(part, mn)] = ts
            }
        }
    }

    private fun paramTime(param: JSONObject, fallback: Float): Float {
        val pid = param.optString("id", "").ifEmpty { param.optString("key", "").ifEmpty { param.optString("name", "") } }
        if (pid.isEmpty()) return fallback
        var v = vars[pid] ?: 0f
        val begin = ff(param, "rangeBegin", ff(param, "min", 0f))
        val end = ff(param, "rangeEnd", ff(param, "max", 1f))
        val div = ff(param, "division", 1f)
        if (ii(param, "discretization", 0) != 0) v = v.toInt().toFloat()
        val lo = min(begin, end); val hi = max(begin, end)
        val s = min(max(v, lo), hi)
        return if (abs(end - begin) > 1e-9f) (s - begin) * div / (end - begin) else 0f
    }

    fun evaluate(pose: Int, tick: Int = 0): Result {
        val t0 = System.nanoTime()
        buildRelInfo()
        val varLog = initVars(pose, tick)
        val base = meta.optJSONObject("base")
        val chara = base?.optString("chara", "all_parts") ?: "all_parts"
        val motion = base?.optString("motion", "タイムライン構造") ?: "タイムライン構造"
        walkMotion(chara, motion, IDENTITY.copyOf(), 0f, emptyList(), 1f, null, "", 0f)
        bump("sprites_total")

        val texIdx = all.indices.filter { all[it].kind == 0 }
        val draw = texIdx.sortedBy { all[it].z }
        val masks = ArrayList<Mask>()
        val ownerPaths = owners.map { it.path }
        val dbg = StringBuilder()
        for (o in owners) {
            if (o.sources.isEmpty()) { dbg.append("|O:" + o.path.takeLast(18) + ":nosrcpath"); continue }
            val masked = texIdx.filter { all[it].full.startsWith(o.path + "/") }
            if (masked.isEmpty()) { dbg.append("|O:" + o.path.takeLast(18) + ":m0"); continue }
            val srcs = ArrayList<Int>()
            for ((srcPath, srcType) in o.sources) {
                if (srcType == 0) {
                    for (idx in all.indices) if (all[idx].full == srcPath) srcs.add(idx)
                } else {
                    for (idx in all.indices) {
                        val f = all[idx].full
                        if (all[idx].kind == 0 && (f == srcPath || f.startsWith(srcPath + "/")) &&
                            ownerPaths.none { f.startsWith(it + "/") }) srcs.add(idx)
                    }
                }
            }
            if (srcs.isEmpty()) {
                bump("mask_no_src")
                dbg.append("|O:" + o.path.takeLast(18) + ":s0")
                continue
            }
            val mi = masks.size
            masks.add(Mask(o.path, srcs.toIntArray()))
            for (idx in masked) all[idx].maskIndex = mi
            bump("mask")
            dbg.append("|M:" + o.path.takeLast(14) + ":src=" + srcs.size + ":masked=" + masked.size)
        }
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        val st = stats.entries.joinToString(",") { it.key + "=" + it.value }
        val bud = vars["body_UD"] ?: 0f
        val meshDbg = if (meshHits.isEmpty()) "" else " meshHits=" + (stats["mesh_nonidentity"] ?: 0) + " [" + meshHits.joinToString(" ; ") + "]"
        val log = "eval " + String.format("%.1f", ms) + "ms " + varLog + " body_UD=" + String.format("%.4f", bud) +
            " sampleT=" + String.format("%.3f", bud + 30f) +
            " sprites=" + all.size + " tex=" + texIdx.size + " masks=" + masks.size + " [" + st + "] owners=" + owners.size +
            dbg + meshDbg
        val orderLog = draw.mapIndexed { i, idx ->
            val s = all[idx]
            val zs = if (s.z == s.z.toInt().toFloat()) s.z.toInt().toString() else String.format("%.1f", s.z)
            i.toString() + " z=" + zs + " " + s.motion + "|" + s.label + "|" + s.icon + "|" + s.slot +
                " @" + String.format("%.1f", s.world[4]) + "," + String.format("%.1f", s.world[5]) +
                (if (s.opacity <= 0f) "|op0" else "") + (if (s.maskIndex >= 0) "|mask" + s.maskIndex else "")
        }
        return Result(all, draw.toIntArray(), masks, log, orderLog)
    }

    companion object {
        private val IDENTITY = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        private val ONES = floatArrayOf(1f, 1f, 1f, 1f)
        private val ZERO_UV = floatArrayOf(0f, 0f, 0f, 0f)
        private val ZERO3 = floatArrayOf(0f, 0f, 0f)
        private val EMPTY = JSONObject()
    }
}
