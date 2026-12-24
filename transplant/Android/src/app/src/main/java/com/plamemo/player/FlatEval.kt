package com.plamemo.player

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 房间扁平 E-mote 运行时 · S1 静态求值器（纯 CPU，无 GL）。
 *
 * 口径（S0 结论 + work/flat_impl/proto_eval.py 验证 + flat-reviewer S0 复核）：
 *  - 主时间线「好感度C待機ポーズ00」t=0；差分「待機ループ02」t=0 加性增量 0（过渡未推进）。
 *    时序语义按 eluna：t=0 帧只设 target，duration=下一帧 time-1；duration<=0 才立即生效
 *    （所以 fade_v/fade_w 的下一帧在 t=1 → 立即=1；其余 target 在 t=0 尚未推进，值=默认 0）。
 *    selectorControl arm_type=0 → fade_a=0、fade_b..e=1；其余变量默认 0。
 *  - parameterize=i → motion.parameter[i]；采样时间 = (clamp(v,min,max)-begin)*division/(end-begin)；
 *    未 parameterize 的层用所属 motion 的时间；嵌套 motion：有 parameter 时用其 parameter[0] 映射
 *    （目L←face_eye_open→t=10、鼻←head_LR→t=30），否则用父时间 + motion.timeOffset。
 *  - 帧：取 time<=t 的最后一帧；type 0 是 HOLD（沿用上一帧内容；冷启动无上一帧时沿用更早的 content 近似）。
 *  - 变换：world = parentWorld ∘ local(coord, angle, zx/zy, sx/sy, fx/fy)，transformOrder=[0,3,2,1]；
 *    z = 父 z + coord[2]（沿链累加；15 套所有层 coordinate=0）；inheritMask 0x400 继承透明度。
 *  - 绘制顺序：按 z 升序（稳定排序；同 z 保持遍历顺序，与官方 native_draw_key 一致）。
 *  - 网格：meshTransform=1 && meshSyncChildMask&8 的层把 (mesh.bp, layer world) 加入 mesh 链；
 *    meshCombine=1 且同 transform/domain 时按「控制点位移相加」合并（eluna combine 口径）。
 *  - 遮罩：type=12 且 stencilType&4 且 stencilCompositeMaskLayerList 非空 → owner；owner 子树精灵受
 *    其 list 指向的源层 alpha 并集遮罩（官方是 ALPHA mask 模式，不是 stencil）。
 *    源层按「owner 所属 motion 的根前缀 + label 相对路径」解析：type0 层取该层自身（tex 精灵或 blank 形状，
 *    blank 形状按层透明度计入，所以 add_mask opa=0 不贡献）；type3/组层取子树内 tex 精灵（排除 owner 子树）。
 *  - 只做静态 t=0：不插值、不做物理/眨眼/口型/过渡。15 套只有 layer type 0/1/2/3/12。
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

    private val model = bundle.model
    private val meta = model.getJSONObject("metadata")
    private val obj = model.getJSONObject("object")
    private val iconsBySlot: Map<String, JSONObject> = bundle.textures.mapValues { it.value.icons }

    private val vars = HashMap<String, Float>()
    private val texSlots = HashMap<String, String>()
    private val relInfo = HashMap<String, HashMap<String, SrcLayer>>()
    private val all = ArrayList<Sprite>()
    private val owners = ArrayList<Owner>()
    private val stats = LinkedHashMap<String, Int>()
    private var mainLabel = ""
    private var diffLabel = ""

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

    private fun localMat(c: JSONObject): FloatArray {
        val ang = Math.toRadians(ff(c, "angle", 0f).toDouble())
        val co = cos(ang).toFloat()
        val si = sin(ang).toFloat()
        val zx = ff(c, "zx", 1f); val zy = ff(c, "zy", 1f)
        val sx = ff(c, "sx", 0f); val sy = ff(c, "sy", 0f)
        val fx = ff(c, "fx", 0f) != 0f; val fy = ff(c, "fy", 0f) != 0f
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
        val coord = c.optJSONArray("coord")
        val dx = if (coord != null && coord.length() >= 2) coord.getDouble(0).toFloat() else 0f
        val dy = if (coord != null && coord.length() >= 2) coord.getDouble(1).toFloat() else 0f
        return floatArrayOf(l[0], l[1], l[2], l[3], dx, dy)
    }

    private fun parseMesh(content: JSONObject): Patch? {
        if (!content.has("mesh") || content.isNull("mesh")) return null
        val mesh = content.optJSONObject("mesh") ?: return null
        val dom = parseBlankIcon(content.optString("icon", ""))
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

    private fun evalFrames(fl: JSONArray, t: Float): JSONObject? {
        var idx = -1
        for (i in 0 until fl.length()) {
            val fr = fl.optJSONObject(i) ?: continue
            if (ff(fr, "time", 0f) <= t + 1e-6f) idx = i
        }
        if (idx < 0) return null
        // type 0 = HOLD：沿用上一状态。S1 冷启动无上一帧状态，回退到更早一帧的 content（pose0 下无影响）。
        var j = idx
        while (j >= 0) {
            val content = fl.optJSONObject(j)?.optJSONObject("content")
            if (content != null) return content
            j--
        }
        return null
    }

    private fun paramTime(param: JSONObject, fallback: Float): Float {
        val pid = param.optString("id", "").ifEmpty { param.optString("key", "").ifEmpty { param.optString("name", "") } }
        if (pid.isEmpty()) return fallback
        var v = vars[pid] ?: 0f
        val begin = ff(param, "rangeBegin", ff(param, "min", 0f))
        val end = ff(param, "rangeEnd", ff(param, "max", 1f))
        val div = ff(param, "division", 1f)
        if (ii(param, "discretization", 0) != 0) v = v.toInt().toFloat() // 向零截断（discretization）
        val lo = min(begin, end); val hi = max(begin, end)
        val s = min(max(v, lo), hi)
        return if (abs(end - begin) > 1e-9f) (s - begin) * div / (end - begin) else 0f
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

    /** 贴图槽解析：content.src 直接是槽名（多贴图 body 的 tex#000 等）→ 用；否则 motion._texSlot；
     *  否则 src=="tex" 按部件归属（face/head→head，ex_parts_a→ex_a，all_parts/body→body）。 */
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
        // motionRoot = 进入该 motion 的前缀：参数/遮罩源路径都相对它（不是当前层 full）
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
        val content = if (fl != null) evalFrames(fl, t) else null
        val c = content ?: EMPTY
        val needL = c.has("coord") || c.has("angle") || c.has("zx") || c.has("zy") ||
            c.has("sx") || c.has("sy") || c.has("fx") || c.has("fy")
        val local = if (needL) localMat(c) else IDENTITY
        val ownWorld = matMul(world, local)
        val coordA = c.optJSONArray("coord")
        val dz = if (coordA != null && coordA.length() >= 3) coordA.getDouble(2).toFloat() else 0f
        val ownZ = wz + dz
        val opaRaw = ff(c, "opa", 255f)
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
        if (lt == 0 && content != null && c.has("src") && !c.isNull("src")) {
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

        // 网格链
        var childChain = chain
        val patch = if (content != null) parseMesh(content) else null
        if (patch != null) {
            val sync = ii(layer, "meshSyncChildMask", 0)
            if ((sync and 8) != 0 && ii(layer, "meshTransform", 0) == 1) {
                val mdiv = max(1, ii(layer, "meshDivision", 0))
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
            }
        }

        // type 3：嵌套 motion（src=对象名，icon=motion 名）；层自身 children 继续走
        if (lt == 3) {
            val src = c.optString("src", "")
            val icon = c.optString("icon", "")
            val pv = obj.optJSONObject(src)
            val hasMotion = pv != null && pv.optJSONObject("motion")?.optJSONObject(icon) != null
            if (src.isNotEmpty() && icon.isNotEmpty() && hasMotion) {
                val to = content?.optJSONObject("motion")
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

    private fun initVars(pose: Int): String {
        val notes = StringBuilder()
        val vl = meta.optJSONArray("variableList")
        if (vl != null) for (i in 0 until vl.length()) {
            val v = vl.optJSONObject(i) ?: continue
            vars.putIfAbsent(v.optString("label", ""), 0f)
        }
        mainLabel = "好感度C待機ポーズ" + (if (pose < 10) "0" + pose else "" + pose)
        diffLabel = "待機ループ02"
        val tc = meta.optJSONArray("timelineControl")
        var mainEnt: JSONObject? = null
        var diffEnt: JSONObject? = null
        if (tc != null) for (i in 0 until tc.length()) {
            val e = tc.optJSONObject(i) ?: continue
            val lab = e.optString("label", "")
            if (lab == mainLabel) mainEnt = e
            if (lab == diffLabel) diffEnt = e
        }
        // 时间线 t=0 语义（eluna）：t=0 帧只设 target，duration = 下一帧 time - 0 - 1；
        // duration<=0 才立即生效（fade_v/w 的下一帧在 t=1 → 立即=1）；否则值保持默认 0。
        // 差分是加性：t=0 时增量 = target * eased(0) = 0；只有 duration<=0 才立即加 target。
        fun applyVars(ent: JSONObject?, additive: Boolean) {
            val list = ent?.optJSONArray("variableList") ?: return
            for (i in 0 until list.length()) {
                val tv = list.optJSONObject(i) ?: continue
                val lab = tv.optString("label", "")
                val fl = tv.optJSONArray("frameList") ?: continue
                var k = -1
                for (j in 0 until fl.length()) {
                    val fr = fl.optJSONObject(j) ?: continue
                    if (ff(fr, "time", 0f) <= 1e-6f) k = j
                }
                if (k < 0) continue
                val fr = fl.optJSONObject(k) ?: continue
                if (ii(fr, "type", 2) == 0) continue // HOLD/cursor-only
                val ct = fr.optJSONObject("content") ?: continue
                val target = if (ct.has("value") && !ct.isNull("value")) ff(ct, "value", 0f) else continue
                val nextT = if (k + 1 < fl.length()) ff(fl.optJSONObject(k + 1) ?: continue, "time", 0f) else 0f
                val duration = max(0f, nextT - 0f - 1f)
                if (duration <= 0f) {
                    if (additive) vars[lab] = (vars[lab] ?: 0f) + target else vars[lab] = target
                }
            }
        }
        if (mainEnt != null) applyVars(mainEnt, false) else notes.append("main_missing;")
        if (diffEnt != null) applyVars(diffEnt, true) else notes.append("diff_missing;")
        // selectorControl（arm_type → fade_a..e）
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
        val nz = vars.entries.filter { it.value != 0f }.joinToString(",") { it.key + "=" + it.value }
        return "main=" + mainLabel + "@t=0 diff=" + diffLabel + "@t=0(dInc=0) vars0={" + nz + "}" + notes
    }

    fun evaluate(pose: Int): Result {
        val t0 = System.nanoTime()
        buildRelInfo()
        val varLog = initVars(pose)
        val base = meta.optJSONObject("base")
        val chara = base?.optString("chara", "all_parts") ?: "all_parts"
        val motion = base?.optString("motion", "タイムライン構造") ?: "タイムライン構造"
        walkMotion(chara, motion, IDENTITY.copyOf(), 0f, emptyList(), 1f, null, "", 0f)
        bump("sprites_total")

        val texIdx = all.indices.filter { all[it].kind == 0 }
        // 绘制顺序：z 升序，稳定（同 z 保持遍历顺序 = native_draw_key 顺序）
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
                    // 单个 type0 层：只取该层自身精灵（tex 或 blank 形状；形状按层透明度，add_mask opa=0 不贡献）
                    for (idx in all.indices) if (all[idx].full == srcPath) srcs.add(idx)
                } else {
                    // type3/组层：取子树内 tex 精灵（排除任何 owner 子树）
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
        val log = "eval " + String.format("%.1f", ms) + "ms " + varLog + " sprites=" + all.size +
            " tex=" + texIdx.size + " masks=" + masks.size + " [" + st + "] owners=" + owners.size + dbg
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
        private val EMPTY = JSONObject()
    }
}
