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
        val physLog: List<String>,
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
    // 18e-opt：层帧状态/帧表缓存（stateFrom 是 content 的纯函数；帧表按 JSONArray 身份缓存）+ live 轻量日志模式
    private var lightMode = false
    private val stateCache = java.util.IdentityHashMap<JSONObject, FrameState>()
    private val frameCache = java.util.IdentityHashMap<JSONArray, ParsedFrames>()
    private class ParsedFrames(val times: FloatArray, val types: IntArray, val contents: Array<JSONObject?>)
    // 18e-opt P1：分段计时（ms，最近一次调用）
    var tWalkMs = 0L
    var tMaskMs = 0L
    var tAnchMs = 0L
    var tPhysMs = 0L
    var tStepRestMs = 0L
    var tCopyMs = 0L
    // walk 内部细分（ns 累计；每 evaluateScene 清零）：evalFrames/local、mesh 链、sprite/形状块；其余=misc（children 递归/JSON/字符串）
    var tFsNs = 0L
    var tMeshNs = 0L
    var tSprNs = 0L
    var cntLayers = 0
    var cntShapes = 0
    var cntSprites = 0
    var cntType1 = 0
    var cntCombine = 0
    fun timings(): String = "walk=" + tWalkMs + " mask=" + tMaskMs + " anch=" + tAnchMs + " phys=" + tPhysMs + " rest=" + tStepRestMs +
        " | fs=" + String.format("%.1f", tFsNs / 1e6) + " mesh=" + String.format("%.1f", tMeshNs / 1e6) +
        " spr=" + String.format("%.1f", tSprNs / 1e6) + " L=" + cntLayers + " shp=" + cntShapes + " tex=" + cntSprites + " t1=" + cntType1 + " comb=" + cntCombine
    // ---- S2.2：物理（ev=ordinary+diff+物理覆盖；锚点取自 scene#1 的 post-mesh type1 position）----
    private val ev = HashMap<String, Float>()
    private val physVals = HashMap<String, Float>()
    private val anchorPos = HashMap<String, FloatArray>()
    private val anchorKeys = HashSet<String>()
    private var anchorKeysBuilt = false
    private val keyStack = ArrayList<String>()
    private var collectKeys = false
    private var anchorPass = false
    private val lastPhysAnchors = HashMap<String, FloatArray>()
    private val finalAnchors = HashMap<String, FloatArray>()
    private var physLines: ArrayList<String> = ArrayList()
    private var physScaleNow = 1f
    private var physCoordXNow = 0f
    private var physCoordYNow = 0f
    // ---- 18e：增量状态机（begin/stepOne/evaluateScene；evaluate 仍 = begin+stepTo+scene）----
    private var physNow: FlatPhysics? = null
    private var notesNow = StringBuilder()
    private var lastStepAnchors = HashMap<String, FloatArray>()
    private var lastStepOuts = LinkedHashMap<String, Float>()
    private var relInfoBuilt = false
    // ---- S2.3：eyeControl 眨眼（eluna 4391-4487；ab graph=0 → face_eye_open = blink_frame）----
    private var blinkOn = true
    private var physLogFull = false
    private var eyeState = 0           // 0 Idle 1 Closing 2 ClosedHold 3 Opening
    private var eyeFrame = 0f
    private var eyeTimer = 0f
    private var eyeTimerIdx = 1
    private var eyeBegin = 0f
    private var eyeEnd = 10f
    private var eyeCount = 16f
    private var eyeLabel = "face_eye_open"
    private var eyeEnabled = true
    private var eyeBlinkEnabled = true
    // 官方固定种子 RNG 的实测眨眼间隔（每次 fresh load 确定；CDP 单次加载 sweep 0..360 两次 fresh load 逐项一致）：
    //   首眨 T1=114（114:1.5625 … 120/121/122=10.0 全闭 … 128:0.625），第二眨 T2=220 → R2∈(91,92] → 取 92.0。
    private var eyeTimers = floatArrayOf(114f, 92f)
    private var tierNow = 0
    private var poseNow = 0
    private var ctrlEyebrows: List<String> = emptyList()
    private var ctrlMouths: List<Pair<String, String>> = emptyList()
    // ---- 18b：A/B 档控制（graph=easing 斜坡；mouth 立即整数；arm_type selector + fade 过渡；transition）----
    private var browLabel = "face_eyebrow"
    private var browEnabled = false
    private var browEdges: List<FloatArray> = emptyList()
    private var browNodes: List<FloatArray> = emptyList()
    private var eyeGraph = 0f
    private var eyeGStart = 0f; private var eyeGTarget = 0f; private var eyeGElapsed = 0f; private var eyeGDur = 0f; private var eyeGEasing = 0f
    private var browGraph = 0f
    private var browGStart = 0f; private var browGTarget = 0f; private var browGElapsed = 0f; private var browGDur = 0f; private var browGEasing = 0f
    // eyebrow EPGraph 跨线路线（eluna build_ep_graph_route）：seg1 start→A（dist D1），零权 cross A↔B，seg2 B→target（dist D2）
    private var browRoute = false
    private var browRA = 0f; private var browRB = 0f; private var browRD1 = 0f; private var browRTotal = 0f
    private var browRS1 = 1f; private var browRS2 = 1f
    private var armLabel = "arm_type"
    private class SelOpt(val label: String, val on: Float, val off: Float)
    private val selOpts = ArrayList<SelOpt>()
    private class ScalarTr(val start: Float, val target: Float, val dur: Float, val easing: Float) {
        var elapsed = 0f
        var current = start
    }
    private val scalarTrans = HashMap<String, ScalarTr>()
    // 18b：clampControl（eluna evaluate_clamp_control）：控制/loop 之后、物理/场景之前对 ev 做 [-1,1]^2 域重映射（type0 方→圆，type1 半径裁剪）
    private class ClampCtl(val lr: String, val ud: String, val min: Float, val max: Float, val kind: Int)
    private val clamps = ArrayList<ClampCtl>()
    private val clampParsed = booleanArrayOf(false)
    // S3-1 实验开关（--ei flatexp N 位掩码）：bit0 eye_pos 不作用于子层(eye_L/hi)；bit1 shirome/add_mask 不随 mabuta；bit2 目影 不随 mabuta
    private var expFlags = 0
    private var mainLabel = ""
    private var diffLabel = ""
    private var tickNow = 0
    private var ordinaryTargets = HashMap<String, Target>()
    private var diffState: Timeline? = null
    private var mainState: Timeline? = null
    // EX656：fuki 内联标签（@m 表情 / @d 差分 / @o 动作）—— main 标签并行写全局 vars/controls/targets；diff 标签加性叠加（同官方 _tagMains/_tagDiffs）
    private val tagMains = ArrayList<Timeline>()
    private val tagDiffs = ArrayList<Timeline>()
    // EX665（PC pollingTracking 11916-11978 / _playTimeline 1923-1942）：7 条 flick diff 的**动态权重**（不占 diffVal/lastTagDiff；直调 _playTimeline(name, ratio)）
    private val flickLabels = arrayOf("頭部フリック左右", "頭部フリック上下", "頭部フリック傾き", "身体フリック左右", "身体フリック上下", "身体フリック傾き", "フリック特殊変形")
    private val flickTls = arrayOfNulls<Timeline>(7)
    private val flickW = FloatArray(7)
    private var flickStarted = false
    /**
     * EX665 perf：权重全 0 时跳过 7 条 flick diff 推进/评估（dtl 归零后 idle 不再占用）。
     * EX667 ⑥ 前提（R27 §2）：7 条 flick diff 的 out **恒为常量**（model.bin：loop 0..1、t0=30、t1=None → out=30）；PC 每帧重放
     * （override 11972-11978）→ 跳相位不改结果。若未来数据改成非恒定帧，跳相位会错 → 届时必须取消本门控（或在关闭前 seek 对齐）。
     */
    private var flickOn = false
    private var tagsApplied = false
    /** EX658：软复位临时 main（RESET_LABEL = motion_表情_頭部_身体初期化；t0=0,t12 hold ⇒ 11 tick 回 0）；播完/下次复位清掉 */
    private var resetTl: Timeline? = null
    /** EX659：tag diff（のけぞりR00 等）在复位时不再一帧移除 → 冻结在其当前 out，11 tick（≈183ms）线性淡出到 0（head/body 不再瞬跳） */
    private val fadingDiffs = ArrayList<Timeline>()
    private var diffFadeT = 0f
    /** EX658：RESET_LABEL（官方 endReact 的 RESET_LABEL；data 实测存在） */
    private val RESET_LABEL = "motion_表情_頭部_身体初期化"
    // ---- EX-PC-align（temp/pc-align）：PC endReaction（override 12063-12091）/ changeCostume（11586-11645）语义 ----
    /** PC lastDiff：默认 loop（null）；playTag diff 时 = 该 tag timeline（PC playTimeline diff 只记最新 diffVal 12144-12152） */
    private var lastTagDiff: Timeline? = null
    /** 上一次 endReaction 是否走 loop 重启（本句无 @d） */
    private var lastEndLoopRestart = false
    /** EX-PC-align（R13 审计）：复位后旧 tagMains 视为 stale：对 RESET/pose 接管的共享变量**不再 issue 新命令**（PC：RESET/pose 接管后旧 main 对共享变量的后续命令不生效），
     *  非共享变量（不在 resetOwnedVars 里的）旧残留照常继续；新句新 tag 不在 stale 集合 → 正常生效。 */
    private val staleTagMains = HashSet<Timeline>()
    private val resetOwnedVars = HashSet<String>()
    /** 换装 diff/loop 权重（PC case0 对 diffVal fadeOut 334ms / updateCurMot 500ms blend-in）；1=正常 */
    @Volatile private var diffWNow = 1f
    @Volatile private var diffWFrom = 1f
    @Volatile private var diffWTo = 1f
    @Volatile private var diffWT0 = 0L
    @Volatile private var diffWMs = 0L
    private fun currentDiffW(): Float {
        val ms = diffWMs
        if (ms <= 0L) { diffWNow = diffWTo; return diffWTo }
        val k = ((android.os.SystemClock.uptimeMillis() - diffWT0).toFloat() / ms.toFloat()).coerceIn(0f, 1f)
        val w = diffWFrom + (diffWTo - diffWFrom) * k
        diffWNow = w
        if (k >= 1f) { diffWFrom = diffWTo; diffWMs = 0L; diffWNow = diffWTo }
        return w
    }
    /** 换装：diff（loop+tag diff）权重淡出/淡入（PC 334ms / 500ms）；UI 线程调用，@Volatile 字段，GL 在 refreshEv 里算实际权重 */
    fun setDiffWeight(target: Float, ms: Long) {
        diffWFrom = diffWNow; diffWTo = target
        diffWT0 = android.os.SystemClock.uptimeMillis(); diffWMs = if (ms <= 0L) 0L else ms
        if (ms <= 0L) diffWNow = target
    }
    fun snapDiffWeight(v: Float) { diffWNow = v; diffWFrom = v; diffWTo = v; diffWMs = 0L }
    fun diffWeightNow(): Float = diffWNow
    /**
     * EX665：7 条 flick diff（PC pollingTracking 直调 _playTimeline(name, ratio)：diff 已播→setTimelineBlendRatio(ratio)；
     * 未播→playTimeline(name,3)+blend 0+blendRatio(ratio)；播完下一帧 restart）。幂等；仅 GL 线程调用。
     */
    fun beginFlickDiffs() {
        if (flickStarted) return
        for (i in 0 until 7) {
            val tl = buildTimeline(flickLabels[i], true, HashMap()) ?: continue
            seekTimeline(tl, 0f)
            flickTls[i] = tl
            flickW[i] = 0f
        }
        flickStarted = true
        AppLog.i("PMEmote", "flatroom: flick diffs begin (7 条; " + flickLabels.joinToString(",") + "; per-diff dynamic weights)")
    }
    /** EX665：每帧由 FlatEmoteRenderer.pollFlick 设置 7 条 flick diff 的权重（PC dtlBrend * tchMulCrnt；可负） */
    fun setFlickWeights(w: FloatArray) {
        var on = false
        for (i in 0 until 7) { flickW[i] = w[i]; if (kotlin.math.abs(w[i]) > 1e-4f) on = true }
        flickOn = on
    }
    fun flickDebug(): String = "flick=[" + (0 until 7).joinToString(",") { String.format(java.util.Locale.US, "%.3f", flickW[it]) } + "]"
    fun lastEndWasLoopRestart(): Boolean = lastEndLoopRestart
    /** PC-align 调试：tag 现状（endReact 后看残留 main/diff） */
    fun tagDebug(): String = "mains=" + tagMains.size + "(" + tagMains.joinToString(",") { it.name + (if (it in staleTagMains) ":stale" else "") } + ") diffs=" + tagDiffs.size + "(" + tagDiffs.joinToString(",") { it.name } + ") lastDiff=" + (lastTagDiff?.name ?: "loop") + " owned=" + resetOwnedVars.size + " resetTl=" + (if (resetTl != null) 1 else 0)

    private fun bump(k: String) { if (lightMode) return; stats[k] = (stats[k] ?: 0) + 1 }

    private fun ff(o: JSONObject, k: String, d: Float): Float =
        if (o.has(k) && !o.isNull(k)) o.getDouble(k).toFloat() else d

    private fun ii(o: JSONObject, k: String, d: Int): Int =
        if (o.has(k) && !o.isNull(k)) o.getInt(k) else d

    private fun key(part: String, motion: String) = part + "\u0000" + motion

    private val blankIconCache = HashMap<String, FloatArray>()
    // 18e-opt P1：层/内容元数据缓存（避免每 tick 每层 15+ 次 org.json 查找与字符串拼接）
    private class LayerMeta(
        val lt: Int, val label: String, val fl: JSONArray?, val pz: Any?,
        val inheritMask: Int, val stencilType: Int, val mlist: JSONArray?,
        val meshSync: Int, val meshTransform: Int, val meshDiv: Int, val meshComb: Int,
        val children: JSONArray?,
    ) {
        val fullCache = HashMap<String, String>()
        fun full(scope: String): String = fullCache.getOrPut(scope) { scope + "/" + label }
    }
    private class ContentMeta(val srcSet: Boolean, val src: String, val icon: String)
    private class IconMeta(val left: Float, val top: Float, val w: Float, val h: Float, val ox: Float, val oy: Float)
    private val layerMetaCache = java.util.IdentityHashMap<JSONObject, LayerMeta>()
    private val contentMetaCache = java.util.IdentityHashMap<JSONObject, ContentMeta>()
    private val iconMetaCache = HashMap<String, IconMeta>()
    private val EMPTY_CM = ContentMeta(false, "", "")
    private fun layerMeta(layer: JSONObject): LayerMeta {
        layerMetaCache[layer]?.let { return it }
        val pzRaw = layer.opt("parameterize")
        val pz = if (pzRaw == null || pzRaw == JSONObject.NULL) null else pzRaw
        val m = LayerMeta(
            ii(layer, "type", 0), layer.optString("label", ""), layer.optJSONArray("frameList"), pz,
            ii(layer, "inheritMask", 0), ii(layer, "stencilType", 0), layer.optJSONArray("stencilCompositeMaskLayerList"),
            ii(layer, "meshSyncChildMask", 0), ii(layer, "meshTransform", 0), ii(layer, "meshDivision", 0), ii(layer, "meshCombine", 0),
            layer.optJSONArray("children"))
        layerMetaCache[layer] = m
        return m
    }
    private fun contentMeta(c: JSONObject): ContentMeta {
        if (c === EMPTY) return EMPTY_CM
        contentMetaCache[c]?.let { return it }
        val raw = c.opt("src")
        val set = raw != null && raw != JSONObject.NULL
        val m = ContentMeta(set, if (set) c.optString("src", "") else "", c.optString("icon", ""))
        contentMetaCache[c] = m
        return m
    }
    private fun iconMeta(slot: String, icon: String): IconMeta? {
        val k = slot + "|" + icon
        iconMetaCache[k]?.let { return it }
        val ic = iconsBySlot[slot]?.optJSONObject(icon) ?: return null
        val m = IconMeta(ff(ic, "left", 0f), ff(ic, "top", 0f), ff(ic, "width", 0f), ff(ic, "height", 0f), ff(ic, "originX", 0f), ff(ic, "originY", 0f))
        iconMetaCache[k] = m
        return m
    }
    // 18e-opt P1：live 最终 walk 跳过非 mask 源的 blank 形状（约 600/860 层不建 Sprite）；源集从上一 tick 的 mask 解析缓存，失配自动全量重扫
    private var liveShapeSkipSet: HashSet<String> = HashSet()
    private var liveShapeSkipReady = false
    private var liveShapeSkipOn = false
    private var liveShapeMiss = false

    /** 18e-opt：blank 形状 icon "w:h:ox:oy" 解析结果缓存（605 形状/帧、icon 字符串重复度高）。 */
    private fun parseBlankIcon(s: String): FloatArray? {
        blankIconCache[s]?.let { return it }
        val p = s.split(':')
        if (p.size != 4) return null
        val w = p[0].toFloatOrNull() ?: return null
        val h = p[1].toFloatOrNull() ?: return null
        val ox = p[2].toFloatOrNull() ?: return null
        val oy = p[3].toFloatOrNull() ?: return null
        if (w <= 0f || h <= 0f || w.isNaN() || h.isNaN()) return null
        val a = floatArrayOf(-ox, -oy, w, h)
        blankIconCache[s] = a
        return a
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

    private fun copyState(p: FrameState): FrameState {
        val s = FrameState()
        s.content = p.content
        s.coord = p.coord?.copyOf()
        s.angle = p.angle; s.zx = p.zx; s.zy = p.zy; s.sx = p.sx; s.sy = p.sy
        s.fx = p.fx; s.fy = p.fy; s.opa = p.opa
        s.mesh = p.mesh
        return s
    }

    private fun stateFrom(c: JSONObject?): FrameState {
        if (c == null) return FrameState()
        val hit = stateCache[c]
        if (hit != null) return copyState(hit)
        val s = FrameState()
        s.content = c
        if (true) {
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
            stateCache[c] = copyState(s)
        }
        return s
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /**
     * 取 t 时刻的层帧状态。type3 且下一帧非 type0 → 插值到下一帧；
     * type0 = HOLD：冷启动无历史状态时回退到更早一帧的 content（S1 近似；S2.1 ab 不触发层 HOLD）。
     */
    /** 18e-opt：帧表按 JSONArray 身份缓存（times/types/content），避免每 tick 重复扫描 JSON。 */
    private fun parsedFrames(fl: JSONArray): ParsedFrames {
        frameCache[fl]?.let { return it }
        val n = fl.length()
        val times = FloatArray(n)
        val types = IntArray(n)
        val contents = arrayOfNulls<JSONObject>(n)
        for (i in 0 until n) {
            val fr = fl.optJSONObject(i)
            if (fr == null) { times[i] = Float.POSITIVE_INFINITY; types[i] = 3 } else {
                times[i] = ff(fr, "time", 0f)
                types[i] = ii(fr, "type", 3)
                contents[i] = fr.optJSONObject("content")
            }
        }
        val p = ParsedFrames(times, types, contents)
        frameCache[fl] = p
        return p
    }

    private fun evalFrames(fl: JSONArray, t: Float): FrameState? {
        val pf = parsedFrames(fl)
        var idx = -1
        for (i in pf.times.indices) {
            if (pf.times[i] <= t + 1e-6f) idx = i
        }
        if (idx < 0) return null
        val curType = pf.types[idx]
        val curTime = pf.times[idx]
        if (curType == 0) {
            // S2.3（reviewer 实测修正）：type0 帧 = 清空/默认（无 content、无几何通道）——不是"回退到更早 content"，也不是 hold 上一 tick。
            bump("frame_clear")
            val st = stateFrom(null)
            st.curIdx = idx
            st.curTime = curTime
            return st
        }
        val st = stateFrom(pf.contents[idx])
        st.curIdx = idx
        st.curTime = curTime
        if (curType == 3 && idx + 1 < pf.times.size) {
            val nc = pf.contents[idx + 1]
            if (nc != null && pf.types[idx + 1] != 0) {
                val span = pf.times[idx + 1] - curTime
                if (span > 1e-6f) {
                    val tt = ((t - curTime) / span).coerceIn(0f, 1f)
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
        } else if (am != null && bm == null) {
            // EX658（口型第三档）：type3 → 下一帧无 mesh（口_笑/口_基礎 t36 meshB → t60 同 icon 无 mesh=identity）。
            // 旧实现 bm==null 直接不插值 ⇒ 36..60 整段停在 meshB（talk≥3 全同形 → 只剩闭/开两档）。
            // 官方：36..60 从 meshB 渐回**同 icon 的 identity**（零位移 = 控制点回到网格 identityCp()；注意本 Patch.cp 是绝对网格坐标，
            // deviation()=|cp-grid|，不是 FloatArray 全 0——全 0 会把网格塌到左上角）。icon 不同时保持旧逻辑；tt=1 释放 mesh。
            val curIcon = st.content?.optString("icon", "") ?: ""
            val nextIcon = ns.content?.optString("icon", "") ?: ""
            if (curIcon.isNotEmpty() && curIcon == nextIcon) {
                if (tt >= 1f - 1e-5f) {
                    st.mesh = null
                    st.meshInterp = false
                } else {
                    val zeroDisp = Patch(identityCp(), am.domain)
                    st.mesh = am.interpolated(zeroDisp, tt)
                    st.meshInterp = true
                }
            }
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
                // 18b 修复：时间线长度取所有变量帧时间的最大值（原实现被最后一个变量 fade_w 的 t=1 覆盖 → lastTime=1，
                // 导致 C01/A01 等 pose 的后续命令（t=34/35/48/65）永不发出、main 值卡在第一条命令）
                if (tm > parsedLast) parsedLast = tm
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
        // EX656：entry 的 diff 字段决定 Timeline.diff（tag 用 entry 最稳；缺省回退调用方传的 diff）
        val isDiff = if (e.has("diff") && !e.isNull("diff")) ii(e, "diff", 0) != 0 else diff
        return Timeline(label, isDiff, ff(e, "loopBegin", -1f), ff(e, "loopEnd", -1f), last, varsList, out)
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

    /** 求值后变量：ordinary(+selector 输出) + diff 加性，再按 set_evaluated_variable 语义用物理输出覆盖。 */
    private fun refreshEv() {
        ev.clear()
        for ((k, v) in vars) ev[k] = v
        // EX-PC-align：换装时 loop+tag diff 整体按权重淡出(334ms)/淡入(500ms)（PC case0 fadeOutTimeline / updateCurMot blend 500）
        val w = currentDiffW()
        val d = diffState
        if (d != null && w > 0f) for ((k, v) in d.out) ev[k] = (ev[k] ?: 0f) + v * w
        // EX656：fuki 内联 diff 标签（@d）叠加在 loop diff 之上、clamp/物理之前（官方 playDiff blend=1）
        if (tagDiffs.isNotEmpty() && w > 0f) for (tl in tagDiffs) for ((k, v) in tl.out) ev[k] = (ev[k] ?: 0f) + v * w
        // EX665：flick diff（7 条）按**每帧动态权重**叠加（PC setTimelineBlendRatio(ratio)；不乘 diffW、不占 tagDiffs/lastTagDiff）
        if (flickStarted && flickOn) for (i in 0 until 7) {
            val ftl = flickTls[i] ?: continue
            val fw = flickW[i]
            if (fw != 0f) for ((k, v) in ftl.out) ev[k] = (ev[k] ?: 0f) + v * fw
        }
        // EX659 淡出分量（EX662 起默认不用；保留机制）
        if (fadingDiffs.isNotEmpty() && w > 0f) {
            val ff = (1f - diffFadeT / 11f).coerceIn(0f, 1f)
            if (ff > 0f) for (tl in fadingDiffs) for ((k, v) in tl.out) ev[k] = (ev[k] ?: 0f) + v * ff * w
        }
        // 18b：clampControl（在 loop 叠加之后、物理覆盖之前；物理输出之后不再 clamp）
        if (clamps.isNotEmpty()) {
            val halfPi = (Math.PI / 2.0).toFloat()
            for (c in clamps) {
                val span = c.max - c.min
                if (abs(span) <= 1e-6f) continue
                var x = ((ev[c.lr] ?: 0f) - c.min) / span * 2f - 1f
                var y = ((ev[c.ud] ?: 0f) - c.min) / span * 2f - 1f
                if (x != 0f && y != 0f) {
                    if (c.kind == 1) {
                        val rad = kotlin.math.sqrt(x * x + y * y)
                        if (rad > 1f) { x /= rad; y /= rad }
                    } else if (c.kind == 0) {
                        var q = abs(x / y)
                        if (q > 1f) q = 1f / q
                        val inv = 1f / kotlin.math.sqrt(q * q + 1f)
                        x *= inv; y *= inv
                        val radius = kotlin.math.sqrt(x * x + y * y)
                        if (radius > 1e-7f) {
                            val radial = kotlin.math.sin(radius * halfPi) / radius
                            val axisMix = 1f - kotlin.math.cos(q * halfPi)
                            val scale = (radial - 1f) * axisMix + 1f
                            x *= scale; y *= scale
                        }
                    }
                }
                ev[c.lr] = ((x + 1f) * 0.5f) * span + c.min
                ev[c.ud] = ((y + 1f) * 0.5f) * span + c.min
            }
        }
        for ((k, v) in physVals) ev[k] = v
        // 18d：flatroom 反应微动（body=react / head=react_head；参数同 exportGeoSet：k=1-gi/5 六帧衰减）
        val rk = reactK
        if (rk > 0f) {
            if (reactZone == "head") {
                ev["head_UD"] = (ev["head_UD"] ?: 0f) + 6f * rk
                ev["head_LR"] = (ev["head_LR"] ?: 0f) - 7f * rk
                ev["hair_LR"] = (ev["hair_LR"] ?: 0f) - 6f * rk
                ev["face_cheek"] = 1f
            } else {
                ev["head_UD"] = (ev["head_UD"] ?: 0f) - 13f * rk
                ev["head_LR"] = (ev["head_LR"] ?: 0f) + 2f * rk
                ev["hair_LR"] = (ev["hair_LR"] ?: 0f) + 9f * rk
                ev["hair_UD"] = (ev["hair_UD"] ?: 0f) - 5f * rk
            }
        }
        // EX655：口型注入（applyControls 每 tick 把 talk 变量清 0；这里用 fuki 口型值覆盖）
        // 覆盖 ctrlMouths 的 talkLabel（官方数据 = face_talk）；未声明 mouthControl 时退回 face_talk。
        val tv = if (!talkOverride.isNaN()) talkOverride else talkVal
        if (ctrlMouths.isEmpty()) ev["face_talk"] = tv
        else for ((_, t) in ctrlMouths) ev[t] = tv
        // EX665 调试：--ei flatmouth N 强制 face_mouth（验证 口パク/口_種類 变量绑定与 8 口型层；不传 = -1 不覆盖）
        val mo = mouthOverride
        if (mo >= 0) ev["face_mouth"] = mo.toFloat()
    }

    // EX655：口型 face_talk（webdefer 下无 WebView，由 flat 自己注入；emitFukiTalk → FlatEmoteRenderer.setTalk → 这里）
    // @Volatile 值 + refreshEv 末尾注入：emitFukiTalk 可能在 overlay(UI) 线程或 GL 线程调用，避免跨线程改 HashMap；下一 tick（≤1 帧）生效且不丢。
    @Volatile private var talkVal: Float = 0f
    fun setTalk(v: Float) { talkVal = v }
    fun currentTalk(): Float = talkVal
    /** EX665 调试覆盖：face_talk（--ei flattalk = 值×100；NaN = 不用）；face_mouth（--ei flatmouth N；-1 = 不用） */
    @Volatile var talkOverride: Float = Float.NaN
    @Volatile var mouthOverride: Int = -1
    // 口型诊断日志节流（③ face_mouth→口_* 状态选择；④ mesh 逐帧）
    private var mouthDbgKey = ""
    private var mouthDbgTick = -1
    private var mouthMeshDbgKey = ""
    private var mouthMeshDbgTick = -1
    private fun f2s(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)
    /** 18d：flatroom 反应微动（Zone: "head"/"body"；k: 1..0）。立即重算 ev 使当帧可见（GL 线程调用）。 */
    @Volatile private var reactZone: String = ""
    @Volatile private var reactK: Float = 0f
    fun setReaction(zone: String, k: Float) {
        reactZone = zone
        reactK = k
        refreshEv()
    }

    /** 18b：selector 输出由 applySelectorTarget + advanceGraph 维护（fade_* 过渡）；此处保持调用点（ev 已含 vars）。 */
    private fun applySelector() {
    }

    // ---- S2.3：控制器（eyeControl 眨眼 / eyebrow / mouth；ab graph 恒 0、无 talk/SetVariable 命令）----
    private fun setupControls() {
        eyeState = 0
        eyeFrame = 0f
        eyeTimer = 0f
        eyeTimerIdx = 1
        eyeEnabled = true
        eyeBlinkEnabled = true
        eyeBegin = 0f
        eyeEnd = 10f
        eyeCount = 16f
        eyeLabel = "face_eye_open"
        eyeTimers = floatArrayOf(114f, 92f)
        val ec = meta.optJSONArray("eyeControl")
        if (ec != null && ec.length() > 0) {
            val c = ec.optJSONObject(0) ?: EMPTY
            eyeLabel = c.optString("label", eyeLabel)
            eyeEnabled = ii(c, "enabled", 1) != 0
            eyeBlinkEnabled = ii(c, "blinkEnabled", 1) != 0
            eyeBegin = ff(c, "beginFrame", 0f)
            eyeEnd = ff(c, "endFrame", 10f)
            eyeCount = ff(c, "blinkFrameCount", 16f)
        }
        eyeFrame = eyeBegin
        // 实测（p0_values）：A00/B00 首次眨眼在 tick114 时 blink=3.125（T1=113），C00 在 114 时 1.5625（T1=114）
        eyeTimers[0] = if (tierNow <= 0) 114f else 113f
        eyeTimer = eyeTimers[0]
        val ebs = ArrayList<String>()
        browEnabled = false
        val eb = meta.optJSONArray("eyebrowControl")
        if (eb != null) for (i in 0 until eb.length()) {
            val c = eb.optJSONObject(i) ?: continue
            if (ii(c, "enabled", 1) != 0) {
                ebs.add(c.optString("label", "face_eyebrow"))
                if (!browEnabled) {
                    browLabel = c.optString("label", "face_eyebrow"); browEnabled = true
                    val es = ArrayList<FloatArray>()
                    val ea = c.optJSONArray("edge")
                    if (ea != null) for (q in 0 until ea.length()) {
                        val p = ea.optJSONArray(q) ?: continue
                        if (p.length() >= 2) es.add(floatArrayOf(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()))
                    }
                    browEdges = es
                    val ns = ArrayList<FloatArray>()
                    val na = c.optJSONArray("node")
                    if (na != null) for (q in 0 until na.length()) {
                        val p = na.optJSONArray(q) ?: continue
                        val arr = FloatArray(p.length())
                        for (z in 0 until p.length()) arr[z] = p.getDouble(z).toFloat()
                        ns.add(arr)
                    }
                    browNodes = ns
                }
            }
        }
        ctrlEyebrows = ebs
        val ms = ArrayList<Pair<String, String>>()
        val mc = meta.optJSONArray("mouthControl")
        if (mc != null) for (i in 0 until mc.length()) {
            val c = mc.optJSONObject(i) ?: continue
            if (ii(c, "enabled", 1) != 0) ms.add(c.optString("label", "face_mouth") to c.optString("talkLabel", "face_talk"))
        }
        ctrlMouths = ms
        if (!clampParsed[0]) {
            clampParsed[0] = true
            clamps.clear()
            val cc = meta.optJSONArray("clampControl")
            if (cc != null) for (i in 0 until cc.length()) {
                val c = cc.optJSONObject(i) ?: continue
                if (ii(c, "enabled", 1) == 0) continue
                val lr = c.optString("var_lr", ""); val ud = c.optString("var_ud", "")
                if (lr.isEmpty() || ud.isEmpty()) continue
                clamps.add(ClampCtl(lr, ud, ff(c, "min", -30f), ff(c, "max", 30f), ii(c, "type", 0)))
            }
        }
        selOpts.clear(); armLabel = "arm_type"
        val sels = meta.optJSONArray("selectorControl")
        if (sels != null && sels.length() > 0) {
            val sc = sels.optJSONObject(0) ?: EMPTY
            armLabel = sc.optString("label", "arm_type")
            val opts = sc.optJSONArray("optionList")
            if (opts != null) for (j in 0 until opts.length()) {
                val o = opts.optJSONObject(j) ?: continue
                selOpts.add(SelOpt(o.optString("label", ""), ff(o, "onValue", 0f), ff(o, "offValue", 1f)))
            }
        }
    }

    /** 18b：eye/brow graph（easing 斜坡）+ selector fade 过渡推进（每 tick 一次；delta=1）。 */
    private fun advanceGraph(delta: Float) {
        if (eyeGDur > 0f && eyeGElapsed < eyeGDur) {
            eyeGElapsed = min(eyeGElapsed + delta, eyeGDur)
            eyeGraph = eyeGStart + (eyeGTarget - eyeGStart) * ease(eyeGElapsed / eyeGDur, eyeGEasing)
        } else if (eyeGDur <= 0f) eyeGraph = eyeGTarget
        if (browGDur > 0f && browGElapsed < browGDur) {
            browGElapsed = min(browGElapsed + delta, browGDur)
            val eased = ease(browGElapsed / browGDur, browGEasing)
            if (!browRoute) {
                browGraph = browGStart + (browGTarget - browGStart) * eased
            } else {
                // eluna advance_graph_control：eased 分数作用在总路程上（含零权 cross）
                val d = eased * browRTotal
                browGraph = if (d <= browRD1) browGStart + browRS1 * d else browRB + browRS2 * (d - browRD1)
            }
        } else if (browGDur <= 0f) {
            browGraph = browGTarget
            browRoute = false
        }
        if (scalarTrans.isNotEmpty()) {
            val it = scalarTrans.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val tr = e.value
                if (tr.dur <= 0f) {
                    vars[e.key] = tr.target
                    it.remove()
                } else {
                    tr.elapsed = min(tr.elapsed + delta, tr.dur)
                    tr.current = tr.start + (tr.target - tr.start) * ease(tr.elapsed / tr.dur, tr.easing)
                    vars[e.key] = tr.current
                    if (tr.elapsed >= tr.dur) it.remove()
                }
            }
        }
    }

    /** 18b：selector 目标（arm_type）：索引立即切换；fade_* 过渡 dur = time_ticks × normalized_distance。 */
    private fun applySelectorTarget(value: Float, timeTicks: Float, easing: Float) {
        val idx = Math.round(value).toInt()
        vars[armLabel] = idx.toFloat()
        for (j in selOpts.indices) {
            val o = selOpts[j]
            val target = if (j == idx) o.on else o.off
            val cur = scalarTrans[o.label]?.current ?: (vars[o.label] ?: 0f)
            val span = o.on - o.off
            val dist = if (abs(span) <= 1e-7f) 0f else abs((cur - target) / span).coerceIn(0f, 1f)
            val d = if (timeTicks <= 0f || dist <= 1e-6f) 0f else timeTicks * dist
            if (d <= 0f) {
                vars[o.label] = target
                scalarTrans.remove(o.label)
            } else {
                scalarTrans[o.label] = ScalarTr(cur, target, d, easing)
            }
        }
    }

    /** eluna evaluate_eye_control（4391-4487）：graph = eyeGraph（18b：easing 斜坡；C00 恒 0）；输出 = graph + (blink_frame-begin)*(end-graph)/(end-begin)。 */
    private fun eyeStep(delta: Float): Float {
        if (!blinkOn || !eyeEnabled) return ev[eyeLabel] ?: 0f
        if (eyeBlinkEnabled) {
            for (rep in 0 until 8) {
                when (eyeState) {
                    0 -> {
                        if (eyeFrame.toInt() == eyeBegin.toInt()) {
                            eyeTimer -= delta
                            if (eyeTimer <= 0f) { eyeState = 1; continue }
                        }
                    }
                    1 -> {
                        if (abs(eyeCount) > 1e-7f) eyeFrame += (eyeEnd - eyeBegin) * (2.5f * delta / eyeCount)
                        else eyeFrame = eyeEnd
                        if (eyeFrame >= eyeEnd) {
                            eyeFrame = eyeEnd
                            eyeTimer = eyeCount / 5f
                            eyeState = 2
                            continue
                        }
                    }
                    2 -> {
                        eyeTimer -= delta
                        if (eyeTimer <= 0f) {
                            eyeState = 3
                            eyeTimer = if (eyeTimerIdx < eyeTimers.size) eyeTimers[eyeTimerIdx++] else 92f
                            continue
                        }
                    }
                    3 -> {
                        if (abs(eyeCount) > 1e-7f) eyeFrame -= (eyeEnd - eyeBegin) * (2.5f * delta / eyeCount)
                        else eyeFrame = eyeBegin
                        if (eyeFrame <= eyeBegin) {
                            eyeFrame = eyeBegin
                            eyeState = 0
                            continue
                        }
                    }
                }
                break
            }
        }
        val graph = eyeGraph
        return if (graph < eyeBegin || eyeEnd < graph || abs(eyeEnd - eyeBegin) <= 1e-7f) graph
        else graph + (eyeFrame - eyeBegin) * (eyeEnd - graph) / (eyeEnd - eyeBegin)
    }

    /** 每 tick 控制器输出写入 vars（set_evaluated_variable；eye/eyebrow/mouth 在 timeline 后、physics 前）。 */
    private fun applyControls(delta: Float) {
        // 18b：eye 输出 = graph+blink 叠加；eyebrow 输出 = graph；mouth = begin_frame 立即整数（命令时已写入 vars），talk 队列=0
        if (blinkOn) vars[eyeLabel] = eyeStep(delta)
        for (n in ctrlEyebrows) vars[n] = if (n == browLabel) browGraph else (vars[n] ?: 0f)
        for ((m, t) in ctrlMouths) { vars[t] = 0f }
    }

    /**
     * 18e 增量状态机：begin(pose, phys...) 初始化到 tick0（默认变量/时间线 seek(0)/controls/物理初始态）；
     * stepOne() 推进 1 tick（与旧 while 循环体同序：timeline→普通 targets→controls→refreshEv→selector→[物理] scene#1 锚点→phys→physVals→refreshEv）；
     * stepTo(tick) 连推；evaluateScene(tick) 用当前 ev 求最终场景（不改状态）。evaluate(...) = begin + stepTo + evaluateScene（与旧版逐字节等价）。
     */
    fun begin(
        pose: Int, phys: FlatPhysics?, physScale: Float, cx: Float, cy: Float,
        blink: Boolean, physLogFull: Boolean, exp: Int, tier: Int = 0,
    ) {
        blinkOn = blink
        this.physLogFull = physLogFull
        expFlags = exp
        physScaleNow = physScale
        physCoordXNow = cx
        physCoordYNow = cy
        physNow = phys
        if (!relInfoBuilt) { buildRelInfo(); relInfoBuilt = true }
        // 重置全部运行态（同一 evaluator 可反复 begin）
        vars.clear(); ev.clear(); physVals.clear()
        ordinaryTargets = HashMap()
        tagMains.clear(); tagDiffs.clear(); tagsApplied = false; resetTl = null
        fadingDiffs.clear(); diffFadeT = 0f
        lastTagDiff = null; lastEndLoopRestart = false
        staleTagMains.clear(); resetOwnedVars.clear()
        diffWNow = 1f; diffWFrom = 1f; diffWTo = 1f; diffWMs = 0L
        physLines = ArrayList()
        lastPhysAnchors.clear(); lastStepAnchors.clear(); lastStepOuts.clear()
        anchorKeysBuilt = false; anchorKeys.clear(); keyStack.clear()
        all.clear(); owners.clear(); stats.clear(); meshHits.clear(); finalAnchors.clear()
        notesNow = StringBuilder()
        val vl = meta.optJSONArray("variableList")
        if (vl != null) for (i in 0 until vl.length()) {
            val v = vl.optJSONObject(i) ?: continue
            vars.putIfAbsent(v.optString("label", ""), 0f)
        }
        // 18b：tier 0/1/2 → 好感度C/B/A；pi=pose 00..04
        tierNow = tier
        poseNow = pose
        mainLabel = "好感度" + (if (tier <= 0) "C" else if (tier == 1) "B" else "A") + "待機ポーズ" + (if (pose < 10) "0" + pose else "" + pose)
        diffLabel = "待機ループ02"
        tickNow = 0
        eyeGraph = 0f; eyeGStart = 0f; eyeGTarget = 0f; eyeGElapsed = 0f; eyeGDur = 0f; eyeGEasing = 0f
        browGraph = 0f; browGStart = 0f; browGTarget = 0f; browGElapsed = 0f; browGDur = 0f; browGEasing = 0f
        scalarTrans.clear()
        setupControls()
        // selector 初始态（arm_type=0 默认）：fade_a=0、fade_b..e=1（C00 与 A00/B00 起点一致）
        vars[armLabel] = 0f
        for (j in selOpts.indices) vars[selOpts[j].label] = if (j == 0) selOpts[j].on else selOpts[j].off
        // main 的普通变量写入 vars；diff 写入自己的 diffVals（加性叠加）
        val main = buildTimeline(mainLabel, false, vars)
        val diff = buildTimeline(diffLabel, true, HashMap())
        mainState = main
        diffState = diff
        if (main == null) notesNow.append("main_missing;")
        if (diff == null) notesNow.append("diff_missing;")
        if (main != null) seekOrdinary(main, 0f)
        if (diff != null) seekTimeline(diff, 0f)
        refreshEv()
        applyControls(0f)
        refreshEv()
        applySelector()
        refreshEv()
        if (phys != null) {
            phys.reset()
            physLines.add(phys.initLog())
        }
    }

    /** 推进 1 tick（tickNow++）。 */
    fun stepOne() {
        val t0 = System.nanoTime()
        val main = mainState
        val diff = diffState
        if (main != null) progressTimeline(main, 1f)
        if (diff != null) progressTimeline(diff, 1f)
        // EX665：flick diff 推进（播完 → 从 0 重启，等同 PC 下一帧 _playTimeline 的 playTimeline(name,3)+blend 0→ratio）
        if (flickStarted && flickOn) for (i in 0 until 7) {
            val ftl = flickTls[i] ?: continue
            progressTimeline(ftl, 1f)
            if (ftl.finished) seekTimeline(ftl, 0f)
        }
        // EX656：fuki 标签 main（并行）/ diff（叠加）推进
        if (tagMains.isNotEmpty()) for (i in 0 until tagMains.size) progressTimeline(tagMains[i], 1f)
        if (tagDiffs.isNotEmpty()) for (i in 0 until tagDiffs.size) progressTimeline(tagDiffs[i], 1f)
        // task-48 ⑦：清理已结束 tag —— main 播完（finished）→ 移除（同 label 再触发按"不在播"从 0 重启；stale 同步清）；
        // diff 播完且 out≈0（非 loop）→ 移除（loop diff 不会 finished；终值非 0 的保留残留，避免丢分量）。
        if (tagMains.isNotEmpty()) {
            val it = tagMains.iterator()
            var removed = 0
            while (it.hasNext()) {
                val t = it.next()
                if (t.finished) { it.remove(); staleTagMains.remove(t); removed++ }
            }
            if (removed > 0) AppLog.i("PMEmote", "flatroom: tag prune finished mains=" + removed)
        }
        if (tagDiffs.isNotEmpty()) {
            val it = tagDiffs.iterator()
            var removed = 0
            while (it.hasNext()) {
                val t = it.next()
                if (t.finished) {
                    var zero = true
                    for (v in t.out.values) if (kotlin.math.abs(v) > 0.01f) { zero = false; break }
                    if (zero) { it.remove(); removed++ }
                }
            }
            if (removed > 0) AppLog.i("PMEmote", "flatroom: tag prune finished-zero diffs=" + removed)
        }
        // EX658：软复位 RESET 临时 main 推进（t12 后 finished，其 11t 目标由 progressOrdinaryTargets 继续走完）
        val rt = resetTl
        if (rt != null) { progressTimeline(rt, 1f); if (rt.finished) resetTl = null }
        progressOrdinaryTargets(1f)
        advanceGraph(1f)
        applyControls(1f)
        refreshEv()
        applySelector()
        refreshEv()
        tickNow++
        val cur = tickNow
        val ph = physNow
        val ta = System.nanoTime()
        tStepRestMs = (ta - t0) / 1_000_000L
        if (ph != null) {
            // scene#1 锚点：只含 timeline/mesh（不含物理输出）；post-mesh type1 position
            val anchors = computeAnchors()
            val tb = System.nanoTime()
            tAnchMs = (tb - ta) / 1_000_000L
            lastPhysAnchors.clear()
            lastPhysAnchors.putAll(anchors)
            lastStepAnchors.clear()
            lastStepAnchors.putAll(anchors)
            val outs = ph.step(cur, anchors, physScaleNow, physCoordXNow, physCoordYNow, 1f)
            val tc = System.nanoTime()
            tPhysMs = (tc - tb) / 1_000_000L
            lastStepOuts.clear()
            lastStepOuts.putAll(outs)
            for ((k, v) in outs) physVals[k] = v
            refreshEv()
            // 日志降噪：默认 init + t=1 + 每 30 tick 全打不逐 tick；flatview 的末 tick 由 evaluate() 补一行
            if (physLogFull || cur == 1 || cur % 30 == 0) {
                physLines.add(ph.tickLog(cur, anchors, outs, physScaleNow, physCoordXNow, physCoordYNow))
            }
        }
    }

    fun stepTo(tick: Int) {
        while (tickNow < tick) stepOne()
    }

    fun currentTick(): Int = tickNow

    /** 锚点（post-mesh type1 shape world position，模型坐标）。首次走整树收集路径键，之后按锚点路径剪枝。 */
    private fun computeAnchors(): HashMap<String, FloatArray> {
        val base = meta.optJSONObject("base")
        val chara = base?.optString("chara", "all_parts") ?: "all_parts"
        val motion = base?.optString("motion", "タイムライン構造") ?: "タイムライン構造"
        anchorPos.clear()
        anchorPass = true
        if (!anchorKeysBuilt) { collectKeys = true; keyStack.clear() }
        walkMotion(chara, motion, IDENTITY.copyOf(), 0f, emptyList(), 1f, null, "", 0f, 0)
        if (!anchorKeysBuilt) { anchorKeysBuilt = true; collectKeys = false }
        if (ANCHOR_NAMES.any { !anchorPos.containsKey(it) }) {
            bump("anchor_fallback")
            anchorPos.clear(); keyStack.clear(); collectKeys = true
            walkMotion(chara, motion, IDENTITY.copyOf(), 0f, emptyList(), 1f, null, "", 0f, 0)
            collectKeys = false
            anchorKeysBuilt = true
        }
        anchorPass = false
        return HashMap(anchorPos)
    }

    /** 链 warp（与渲染同一数学）：逆序 entry；inv(transform) → domain 归一化 → 4×4 Bezier → 回世界。不 clamp。 */
    private fun warpChainPoint(chain: List<Chain>, wx0: Float, wy0: Float): FloatArray {
        var wx = wx0
        var wy = wy0
        for (k in chain.indices.reversed()) {
            val e = chain[k]
            val dom = e.patch.domain ?: continue
            val t = e.transform
            val det = t[0] * t[3] - t[1] * t[2]
            if (abs(det) < 1e-12f) continue
            val i0 = t[3] / det
            val i1 = -t[1] / det
            val i2 = -t[2] / det
            val i3 = t[0] / det
            val clx = i0 * wx + i1 * wy - (i0 * t[4] + i1 * t[5])
            val cly = i2 * wx + i3 * wy - (i2 * t[4] + i3 * t[5])
            val su = (clx - dom[0]) / dom[2]
            val sv = (cly - dom[1]) / dom[3]
            val a = 1f - su
            val bu = floatArrayOf(a * a * a, 3f * a * a * su, 3f * a * su * su, su * su * su)
            val b = 1f - sv
            val bv = floatArrayOf(b * b * b, 3f * b * b * sv, 3f * b * sv * sv, sv * sv * sv)
            val cp = e.patch.cp
            var qx = 0f
            var qy = 0f
            for (row in 0 until 4) for (col in 0 until 4) {
                val wgt = bv[row] * bu[col]
                val o = (row * 4 + col) * 2
                qx += cp[o] * wgt
                qy += cp[o + 1] * wgt
            }
            val l2x = dom[0] + qx * dom[2]
            val l2y = dom[1] + qy * dom[3]
            wx = t[0] * l2x + t[1] * l2y + t[4]
            wy = t[2] * l2x + t[3] * l2y + t[5]
        }
        return floatArrayOf(wx, wy)
    }

    // ---- EX656：fuki 内联标签 @m/@d/@o（官方 index.html playFukiTag / stopTagTimelines）----
    /**
     * 播一个 fuki 标签（label 已由调用方按 isla_timeline 映射好）。
     * entry.diff=0（表情_xx、motion_xx）→ main：与 pose main 并行写共享 vars/controls/targets（同 label 已在播 → 移除旧的重新 seek 0）；
     * entry.diff=1（待機ループxx、のけぞりRxx 等）→ diff：加性叠加（seek 0，按 authored loop 循环或走到 lastTime）。
     * 返回 "main"/"diff"；label 不在 timelineControl → null。仅 GL 线程调用。
     */
    /**
     * EX-task44（PC basicpicture._playTimeline 1923-1942）：tag 重播语义：
     *  · 同 label main **正在播**（!finished）→ no-op 不重启（保持进度；PC getTimelinePlaying→main 分支空操作）；
     *  · 同 label diff **正在播** → 只 setTimelineBlendRatio 不重启（flat 加性模型 blend 恒=1 → 无视觉变化；仍更新 lastTagDiff）；
     *  · 不在播（无此 label 或已 finished）→ 从 0 开始（移除旧的已结束项再新建 seek0）。
     */
    fun playTag(label: String): String? {
        val tc = meta.optJSONArray("timelineControl") ?: return null
        var entDiff = -1
        for (i in 0 until tc.length()) {
            val e = tc.optJSONObject(i) ?: continue
            if (e.optString("label", "") == label) { entDiff = ii(e, "diff", 0); break }
        }
        if (entDiff < 0) return null
        if (entDiff != 0) {
            val ex = tagDiffs.firstOrNull { it.name == label }
            if (ex != null && !ex.finished) {
                // diff 正在播 → 不重启（PC 只 setTimelineBlendRatio；flat 加性 blend=1 不变）；lastDiff 仍更新
                lastTagDiff = ex
                tagsApplied = true
                AppLog.i("PMEmote", "flatroom: playTag diff " + label + " already playing → no-op (blend ratio only; PC _playTimeline)")
                return "diff"
            }
            if (ex != null) tagDiffs.remove(ex)
            val tl = buildTimeline(label, true, HashMap()) ?: return null
            seekTimeline(tl, 0f)
            tagDiffs.add(tl)
            tagsApplied = true
            lastTagDiff = tl   // PC diffVal = 最新 diff 标签
            AppLog.i("PMEmote", "flatroom: playTag diff " + label + " not playing → start from 0")
            return "diff"
        } else {
            val ex = tagMains.firstOrNull { it.name == label }
            if (ex != null && !ex.finished) {
                // main 正在播 → no-op 不重启（PC getTimelinePlaying→main 分支空操作；保持进度/不重新 seek0）
                AppLog.i("PMEmote", "flatroom: playTag main " + label + " already playing → no-op (PC _playTimeline)")
                return "main"
            }
            if (ex != null) { tagMains.remove(ex); staleTagMains.remove(ex) }
            val tl = buildTimeline(label, false, HashMap()) ?: return null
            staleTagMains.remove(tl)   // 新 tag 不是 stale → 正常生效
            seekOrdinary(tl, 0f)
            tagMains.add(tl)
            tagsApplied = true
            AppLog.i("PMEmote", "flatroom: playTag main " + label + " not playing → start from 0")
            return "main"
        }
    }
    /**
     * EX-task44（PC playStandbyTimeline 12028-12044 + _playTimeline 1923-1942）：待机姿势切换在**同一 evaluator** 里平滑接管：
     * 新 pose 作为 main（好感度C/B/A待機ポーズNN）从**当前 vars 值**下达 targets（=PC _playTimeline(新 label)：标量过渡从当前值起，不瞬切）；
     * RESET 11t（若在软复位中）/ loop diff / tag 残留均保留连续（loop 已播=no-op 连续）；旧 pose 独有变量目标继续走完（不清 ordinaryTargets）。
     * 仅 GL 线程调用。
     */
    /** EX667 ④：当前 pose main 的 label / 是否仍在播（PC getTimelinePlaying(pose)：未播完=在播；播完 hold=不在播，再 play 从 0） */
    fun currentMainLabel(): String = mainLabel
    fun mainPlaying(): Boolean {
        val m = mainState ?: return false
        return !m.finished
    }
    /** EX667 ④ 日志：pose main 当前 elapsed（PC _playTimeline 同 label no-op 时前后应相同） */
    fun mainElapsed(): Float = mainState?.elapsed ?: -1f
    /**
     * EX667 ④（PC playStandbyTimeline 12028-12044 + _playTimeline 1923-1942）：
     *  - 新 random pose 与当前 main **同 label 且 main 仍在播** → PC getTimelinePlaying(name)=true → main 分支 no-op
     *    （不重启、不 seek0、不重发 targets）；只更新 tierNow/poseNow 元数据 → 返回 2。
     *  - 否则（label 不同 / main 已播完）→ 从 0 重播（返回 1）；失败返回 0。
     */
    fun switchStandbyPose(pose: Int, tier: Int): Int {
        val newLabel = "好感度" + (if (tier <= 0) "C" else if (tier == 1) "B" else "A") + "待機ポーズ" + (if (pose < 10) "0" + pose else "" + pose)
        val curMain = mainState
        if (newLabel == mainLabel && curMain != null && !curMain.finished) {
            tierNow = tier
            poseNow = pose
            return 2
        }
        val main = buildTimeline(newLabel, false, vars) ?: return 0
        main.elapsed = 0f; main.finished = false
        mainState = main
        mainLabel = newLabel
        tierNow = tier
        poseNow = pose
        seekOrdinary(main, 0f)
        refreshEv(); applyControls(0f); refreshEv(); applySelector(); refreshEv()
        return 1
    }

    /**
     * EX656/EX658：fuki 结束/取消 —— 清 tag（@m/@d/@o）并**软复位**回当前档待机（官方 endReact：
     * stopTagTimelines → RESET_LABEL=motion_表情_頭部_身体初期化（t0=0,t12 hold ⇒ 11 tick≈183ms 从当前值缓回 0）→ playDiff(loop) → playPose（t0..t33 ⇒ 32 tick≈533ms））。
     * 关键：**不清 vars/ev、不复位 eyeGraph/browGraph/selector**（保留当前值，从当前值缓动回去，不瞬切）；只清 ordinaryTargets 与时间线游标/目标；
     * RESET 作为临时 main 先下命令（负责 pose 不含的 move_UD/LR、face_eye_hi、face_tears 等 11 tick 回 0），随后 pose main 从 0 重新下命令覆盖共享变量为 32 tick 目标；
     * loop diff 清 out 后从 0 重新下命令（tag diff 已去掉）。保留 tickNow/物理/pose/tier/talkVal/反应微动；没播过 tag 返回 false 不动。
     * @return 是否真的做了复位
     */
    /**
     * @param keepPoseMain EX667 ④：true = endReaction 的新 random pose 与当前 main 同 label 且 main 仍在播
     *   （PC _playTimeline(pose) no-op）→ 不重置/不重播 main（也不重发 main targets）；RESET 11t 仍照常下命令（共享变量被 RESET 接管），
     *   loop/tag diff 处理照旧。false = 旧行为（main 从 0 重播 = PC 播完/换 label 时 playTimeline）。
     */
    fun stopTagsReset(keepPoseMain: Boolean = false): Boolean {
        // EX-PC-align（temp/pc-align；PC override endReaction 12063-12091 + playTimeline 12144-12152）：
        //  · diff：PC 只 _stopTimeline(diffVal)（time 缺省=立即）；diffVal = 最新 diff 标签（playTag diff 时记 lastTagDiff；否则 loop）。
        //    - lastDiff 是 tag diff → **只移除该一个 tag diff**（更早 tagDiffs 继续跑）；loop 连续不重置。
        //    - lastDiff 是 loop（本句无 @d）→ 停 loop 并从 0 重启（diffState 清 out+seek 0；PC 停 diffVal=loop 后 playStandbyTimeline 重播 loop）。
        //  · tag main：PC endReaction **不 stop main tags**（RESET/pose 覆盖共享变量；残留帧继续播）→ tagMains 不清；exit/fallback 才 clearAllTags()。
        //  · RESET 11t + pose 32t 软复位保留；无 11t fade；end 后 lastDiff=loop。
        val had = tagsApplied || tagMains.isNotEmpty() || tagDiffs.isNotEmpty() || resetTl != null || lastTagDiff != null
        fadingDiffs.clear(); diffFadeT = 0f
        val ld = lastTagDiff
        if (ld != null) {
            tagDiffs.removeAll { it === ld }
            lastEndLoopRestart = false
        } else {
            val diff = diffState
            if (diff != null) {
                diff.elapsed = 0f; diff.finished = false
                diff.cursors.fill(-1); diff.targets.fill(null); diff.out.clear()
                seekTimeline(diff, 0f)
            }
            lastEndLoopRestart = true
        }
        lastTagDiff = null   // end 后 lastDiff=loop
        tagsApplied = false
        resetTl = null
        ordinaryTargets = HashMap()
        val main = mainState
        if (main != null && !keepPoseMain) {
            // 只重置游标/目标/时间；⚠️ main.out 就是 vars 的引用（begin 传的 vars），绝不能 clear（会清掉当前值）
            main.elapsed = 0f; main.finished = false
            main.cursors.fill(-1); main.targets.fill(null)
        }
        // EX-PC-align（R13 审计修复）：复位前把现有 tagMains 标 stale（旧 main 残留：非共享变量继续，共享变量不再 issue 新命令）；
        // 记录 RESET+pose 接管的变量集（resetOwnedVars）。
        staleTagMains.retainAll(tagMains.toSet())
        staleTagMains.addAll(tagMains)
        resetOwnedVars.clear()
        // 1) RESET 临时 main：t0 帧 value=0 + 下一帧 t12 hold ⇒ issueOrdinary 的 dur = 12-0-1 = 11 tick，从当前值缓回 0
        val reset = buildTimeline(RESET_LABEL, false, HashMap())
        if (reset != null) {
            for (v in reset.vars) if (v.frames.isNotEmpty()) resetOwnedVars.add(v.name)
            resetTl = reset; seekOrdinary(reset, 0f)
        }
        // 2) pose main 从 0 重新下命令：共享变量后写覆盖为 pose 的 32 tick 目标（从当前值缓动）；RESET 独有的变量保留 11 tick 目标
        //    EX667 ④：keepPoseMain（同 label 且仍在播）→ PC _playTimeline no-op：不 seek/不重发 main targets（RESET 目标保留）
        if (main != null && !keepPoseMain) {
            for (v in main.vars) if (v.frames.isNotEmpty()) resetOwnedVars.add(v.name)
            seekOrdinary(main, 0f)
        }
        refreshEv(); applyControls(0f); refreshEv(); applySelector(); refreshEv()
        return had
    }
    /** exit / fallback：全清所有 tag（PC 退出房间/回退时页面销毁→全清；flat 对齐） */
    fun clearAllTags(): Boolean {
        val had = tagsApplied || tagMains.isNotEmpty() || tagDiffs.isNotEmpty() || resetTl != null || lastTagDiff != null
        tagMains.clear(); tagDiffs.clear(); fadingDiffs.clear(); diffFadeT = 0f; resetTl = null; lastTagDiff = null; tagsApplied = false
        staleTagMains.clear(); resetOwnedVars.clear()
        return had
    }
    /** EX660：单变量读取（armtrace 用） */
    fun debugVar(name: String): Float = ev[name] ?: 0f
    /** 调试采样（软复位平滑回落证据）：当前 ev 变量值；g: 前缀读内部图/目标（eye/brow/target/tick） */
    fun debugVars(vararg names: String): String = names.joinToString(" ") { n ->
        fun f2(x: Float) = String.format(java.util.Locale.US, "%.2f", x)
        when {
            n == "g:eyeGraph" -> "eyeGraph=" + f2(eyeGraph)
            n == "g:eyeTgt" -> "eyeTgt=" + f2(eyeGTarget)
            n == "g:eyeEl" -> "eyeEl=" + f2(eyeGElapsed)
            n == "g:eyeDur" -> "eyeDur=" + f2(eyeGDur)
            n == "g:browGraph" -> "browGraph=" + f2(browGraph)
            n == "g:browTgt" -> "browTgt=" + f2(browGTarget)
            n == "g:browEl" -> "browEl=" + f2(browGElapsed)
            n == "g:browDur" -> "browDur=" + f2(browGDur)
            n == "g:browRoute" -> "browRoute=" + (if (browRoute) 1 else 0)
            n == "g:tick" -> "tick=" + tickNow
            n == "g:diffW" -> "diffW=" + f2(diffWNow)
            n.startsWith("g:tgt:") -> {
                val k = n.removePrefix("g:tgt:")
                val t = ordinaryTargets[k]
                "tgt." + k + "=" + (if (t == null) "none" else f2(t.start) + "->" + f2(t.target) + " " + f2(t.elapsed) + "/" + f2(t.dur))
            }
            else -> n + "=" + f2(ev[n] ?: 0f)
        }
    }
    fun isTagActive(): Boolean = tagsApplied || tagMains.isNotEmpty() || tagDiffs.isNotEmpty()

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

    /**
     * 18b：main 时间线变量按 eluna set_control_variable 路由：
     *  mouthLabel → begin_frame 立即整数（忽略 duration）；talkLabel → 普通 timed；
     *  eyeLabel → graph 目标（easing 斜坡）；browLabel → graph 目标；armLabel → selector（立即 + fade 过渡）；
     *  其余 → 普通变量 target（transition 项在无中途 retarget 时与 eluna ScalarTransition 等价）。
     */
    private fun issueOrdinary(tl: Timeline, vi: Int, frameIdx: Int, cmdTime: Float) {
        val v = tl.vars[vi]
        val fr = v.frames[frameIdx]
        if (fr.hold) return
        // EX-PC-align（R13 审计修复）：复位后旧 tagMains（stale）对 RESET/pose 接管的共享变量不再 issue 新命令（否则 last-issue-wins 把 RESET/pose 目标拉回 → 回弹 0.2–0.9s）；
        // 非共享变量不在 resetOwnedVars → 旧残留照常；新句新 tag 不在 staleTagMains → 正常生效。
        if (tl in staleTagMains && v.name in resetOwnedVars) return
        val nextT = if (frameIdx + 1 < v.frames.size) v.frames[frameIdx + 1].time else cmdTime
        val dur = max(0f, nextT - cmdTime - 1f)
        val name = v.name
        for ((m, t) in ctrlMouths) {
            if (name == m) {
                // face_mouth：立即整数帧（begin_frame = value as i32），忽略 duration
                vars[name] = Math.floor(fr.value.toDouble()).toFloat()
                ordinaryTargets.remove(name)
                return
            }
            if (name == t) {
                val cur = vars[name] ?: 0f
                if (dur <= 0f) { vars[name] = fr.value; ordinaryTargets.remove(name) }
                else ordinaryTargets[name] = Target(cur, fr.value, 0f, dur, fr.easing)
                return
            }
        }
        if (name == eyeLabel && eyeEnabled) {
            eyeGStart = eyeGraph; eyeGTarget = fr.value; eyeGElapsed = 0f; eyeGDur = dur; eyeGEasing = fr.easing
            if (dur <= 0f) { eyeGraph = fr.value }
            return
        }
        if (name == browLabel && browEnabled) {
            // eluna EPGraph route（eyebrow edge/nodes）：同线 → 直接斜坡；跨线 → 经零权 cross 跳到目标线入口值再降到 target
            val edges = browEdges
            val startLine = edges.indexOfFirst { it[0] <= browGraph && browGraph <= it[1] }
            val goalLine = edges.indexOfFirst { it[0] <= fr.value && fr.value <= it[1] }
            browGStart = browGraph; browGTarget = fr.value; browGElapsed = 0f; browGDur = dur; browGEasing = fr.easing
            browRoute = false
            if (startLine >= 0 && goalLine >= 0 && startLine != goalLine) {
                // 找含两线的 node 行（row[i] = 第 i 条线上的顶点值，如 eyebrow row0=[10,11,21,31]）；路线 start→A、cross A↔B、B→target
                for (row in browNodes) {
                    if (row.size <= max(startLine, goalLine)) continue
                    val a = row[startLine]
                    val b = row[goalLine]
                    val d1 = abs(a - browGraph)
                    val d2 = abs(fr.value - b)
                    browRoute = true
                    browRA = a; browRB = b; browRD1 = d1; browRTotal = d1 + d2
                    browRS1 = if (a >= browGraph) 1f else -1f
                    browRS2 = if (fr.value >= b) 1f else -1f
                    break
                }
            }
            if (dur <= 0f) { browGraph = fr.value; browRoute = false }
            return
        }
        if (name == armLabel) {
            applySelectorTarget(fr.value, dur, fr.easing)
            return
        }
        // 18b（p0_extra 实测）：face_cheek / face_tears 为立即值（A01 t0 cheek=1、C01 t0 cheek=0），不随 duration 斜坡
        if (name == "face_cheek" || name == "face_tears") {
            vars[name] = fr.value
            ordinaryTargets.remove(name)
            return
        }
        val cur = vars[name] ?: 0f
        if (dur <= 0f) {
            vars[name] = fr.value
            ordinaryTargets.remove(name)
        } else {
            ordinaryTargets[name] = Target(cur, fr.value, 0f, dur, fr.easing)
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
        maskOwner: String?, scopePrefix: String, fallback: Float, combineStartIn: Int,
    ) {
        val mv = obj.optJSONObject(part)?.optJSONObject("motion")?.optJSONObject(motion)
        if (mv == null) { if (!anchorPass) bump("missing_motion"); return }
        val mkey = part + "|" + motion + "|" + scopePrefix
        if (anchorPass && anchorKeysBuilt && !anchorKeys.contains(mkey)) return
        if (collectKeys) keyStack.add(mkey)
        val params = mv.optJSONArray("parameter")
        val mtime = if (params != null && params.length() > 0) {
            val p0 = params.optJSONObject(0)
            if (p0 != null) paramTime(p0, fallback) else fallback
        } else fallback
        val layers = mv.optJSONArray("layer")
        if (layers != null) {
            val motionRoot = scopePrefix
            for (k in 0 until layers.length()) {
                val l = layers.optJSONObject(k) ?: continue
                walkLayer(l, part, motion, params, mtime, motionRoot, world, wz, chain, opacity, maskOwner, scopePrefix, combineStartIn)
            }
        }
        if (collectKeys) keyStack.removeAt(keyStack.size - 1)
    }

    private fun walkLayer(
        layer: JSONObject, part: String, motion: String, params: JSONArray?, mtime: Float, motionRoot: String,
        world: FloatArray, wz: Float, chain: List<Chain>, opacity: Float, maskOwnerIn: String?, scopePrefix: String,
        combineStartIn: Int,
    ) {
        val tw0 = System.nanoTime()
        cntLayers++
        val lm = layerMeta(layer)
        val lt = lm.lt
        val label = lm.label
        val full = lm.full(scopePrefix)
        // 18e-opt：lkey 只在锚点剪枝/收集时拼接（最终 walk 不再为 684 层各造 1 个字符串）
        if (anchorPass && anchorKeysBuilt) {
            if (!anchorKeys.contains(part + "|" + motion + "|" + full)) return
        }
        if (collectKeys) keyStack.add(part + "|" + motion + "|" + full)
        val fl = lm.fl
        var t = mtime
        val pz = lm.pz
        if (pz != null) {
            val param = when {
                pz is JSONObject -> pz
                pz is Number && params != null && pz.toInt() >= 0 && pz.toInt() < params.length() -> params.optJSONObject(pz.toInt())
                else -> null
            }
            if (param != null) t = paramTime(param, mtime)
        }
        val fs = if (fl != null) evalFrames(fl, t) else null
        val c = fs?.content ?: EMPTY
        val cm = contentMeta(c)
        // 18e-opt：恒等局部变换快速路径（大多数层 coord=(0,0,0)/angle=0/scale=1/无 shear/flip）：
        // 跳过 localMat（cos/sin+4 次矩阵乘）与 matMul 分配 → ownWorld 直接复用父 world。
        val needL = fs != null && (
            (fs.angle ?: 0f) != 0f || (fs.zx ?: 1f) != 1f || (fs.zy ?: 1f) != 1f ||
            (fs.sx ?: 0f) != 0f || (fs.sy ?: 0f) != 0f || fs.fx == true || fs.fy == true ||
            (fs.coord != null && (fs.coord!![0] != 0f || fs.coord!![1] != 0f)))
        val local = if (needL) localMat(fs) else IDENTITY
        val ownWorld = if (needL) matMul(world, local) else world
        val tw1 = System.nanoTime()
        tFsNs += tw1 - tw0
        val ownZ = wz + (fs?.coord?.get(2) ?: 0f)
        val opaRaw = fs?.opa ?: 255f
        val inherit = lm.inheritMask
        val baseOp = (if ((inherit and 0x400) != 0) opacity else 1f) * (opaRaw / 255f)

        val st = lm.stencilType
        val mlist = lm.mlist
        val isOwner = lt == 12 && (st and 4) != 0 && mlist != null && mlist.length() > 0
        var ownerPath = maskOwnerIn
        if (isOwner && !anchorPass) {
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

        // S3-1 实验位：shirome/add_mask/目影 不随 mabuta warp（从继承链里去掉 label=="mabuta" 的段）
        val skipMabuta = ((expFlags and 2) != 0 && (label == "shirome" || label == "add_mask")) ||
            ((expFlags and 4) != 0 && (label == "目影L" || label == "目影R"))
        val layerChain = if (skipMabuta && chain.any { it.label == "mabuta" }) chain.filter { it.label != "mabuta" } else chain

        // 网格链（含插值后的 patch；meshCombine 位移相加）——先算链，本层 sprite 可带自身 mesh（mabuta）
        // 18b：eluna meshCombine 语义 = "折叠整段 suffix"：combine=1 时把最近 combine=0 祖先(combineStart)..当前 整段折成一条
        // （cp 逐点 Σ(cp−id)，domain/transform 取该段最外层祖先）；不再用 sameDomain/同 transform gate。
        var childChain = layerChain
        var childCombineStart = combineStartIn
        val patch0 = fs?.mesh
        var ownMeshSprite = false
        // EX659：sync&8=0 但 meshTransform=1 的层（口型 口_笑/口_基礎/口_哀/口_怒/口_特殊1..4 共 8 个：meshSyncChildMask=0）
        // 旧实现把 mesh 整段忽略 → 嘴只有 2 个 icon 形状（闭/开）没有 mesh 档="两档"根因；
        // 现在这类层的 mesh 只作用于**自身 sprite**（ownChain，不传给 children）。
        var ownChain: List<Chain>? = null
        if (patch0 != null) {
            val sync = lm.meshSync
            val toChildren = (sync and 8) != 0
            if (lm.meshTransform == 1) {
                val mdiv = max(1, lm.meshDiv)
                var patch: Patch = patch0
                var fallbackDom = false
                // S3-1：domain=null 的 meshT=1 可绘制层（mabuta 0046/47/48、眉 0030.. 等）→ 回退 domain = 自身 icon 尺寸 [-iw/2,-ih/2,iw,ih]
                if (!anchorPass && patch.domain == null) {
                    val src0 = cm.src
                    val icon0 = cm.icon
                    val slot0 = resolveSlot(src0, part, motion)
                    val im0 = if (slot0 != null && icon0.isNotEmpty()) iconMeta(slot0, icon0) else null
                    if (im0 != null && src0 != "blank") {
                        val iw0 = im0.w
                        val ih0 = im0.h
                        if (iw0 > 0f && ih0 > 0f) {
                            patch = Patch(patch.cp.copyOf(), floatArrayOf(-iw0 * 0.5f, -ih0 * 0.5f, iw0, ih0))
                            fallbackDom = true
                        }
                    }
                }
                val dev = patch.deviation()
                // 回退 domain 层：identity patch（眨眼睁开/全闭帧、眉 local=0）不 append → 非眨眼几何与 S2.2 逐字节一致
                val skipIdentity = fallbackDom && dev <= 1e-5f
                val skipEyePos = (expFlags and 1) != 0 && label == "eye_pos"
                if (!skipIdentity && !skipEyePos) {
                    // eluna advance_native_mesh_combine_chain（emote.rs 5655-5720）：只有同 transform 且同 domain 才相加，
                    // 否则保留为独立映射（"Displacement addition is valid only in the same coordinate frame and domain."）
                    // → 恢复原 sameDomain+同 transform gate；无条件 fold 会破坏 C00（t41 BFB40E14 vs 官方 6ED7667D）且不改 A01 LR。
                    val last = childChain.lastOrNull()
                    if (toChildren && lm.meshComb != 0 && last != null &&
                        sameDomain(last.patch.domain, patch.domain) && last.transform.contentEquals(ownWorld) &&
                        combineStartIn <= childChain.size - 1
                    ) {
                        val lp = patch.combinedWith(last.patch)
                        childChain = childChain.dropLast(1) + Chain(lp, ownWorld, label, max(mdiv, last.division))
                        childCombineStart = childChain.size - 1
                        if (!anchorPass) { cntCombine++; bump("chain_combine") }
                    } else {
                        val nc = childChain + Chain(Patch(patch.cp.copyOf(), patch.domain), ownWorld, label, mdiv)
                        if (toChildren) {
                            childChain = nc
                            childCombineStart = childChain.size - 1
                        } else {
                            // sync&8=0：只给自己 sprite（口型等）；children 不变
                            ownChain = nc
                        }
                        if (!anchorPass) bump("chain_append")
                    }
                    if (fallbackDom) ownMeshSprite = true
                    if (!anchorPass && dev > 1e-4f) {
                        bump("mesh_nonidentity")
                        if (!lightMode && meshHits.size < 16) {
                            val fr = "f" + fs.curIdx + (if (fs.nextIdx >= 0) "->" + fs.nextIdx + "@" + String.format("%.3f", fs.meshTt) else "")
                            meshHits.add(label + ":" + fr + ":dev=" + String.format("%.4f", dev))
                        }
                    }
                }
            }
        }

        val tw2 = System.nanoTime()
        tMeshNs += tw2 - tw1
        // 可绘制精灵 / blank 形状（遮罩源）
        if (!anchorPass && lt == 0 && fs != null && cm.srcSet) {
            val src = cm.src
            val icon = cm.icon
            if (src == "blank") {
                // 18e-opt P1：live 下跳过非 mask 源 blank 形状（不画/不参与遮罩；源路径集来自上一 tick）
                if (!liveShapeSkipOn || liveShapeSkipSet.contains(full)) {
                    val dom = parseBlankIcon(icon)
                    if (dom != null) {
                        all.add(Sprite(1, label, full, part, motion, "", icon, dom[0] + dom[2] * 0.5f, dom[1] + dom[3] * 0.5f,
                            dom[2], dom[3], ownWorld, ownZ, layerChain, ZERO_UV, baseOp, ONES, ownerPath))
                        cntShapes++
                        bump("shape")
                    } else bump("skip_blank")
                }
            } else {
                val slot = resolveSlot(src, part, motion)
                val im = if (slot != null && icon.isNotEmpty()) iconMeta(slot, icon) else null
                if (slot != null && im != null) {
                    val iw = im.w; val ih = im.h
                    val cx: Float; val cy: Float
                    if (lm.meshTransform == 0) { cx = -im.ox + iw * 0.5f; cy = -im.oy + ih * 0.5f } else { cx = 0f; cy = 0f }
                    // S3-1：本层自身 mesh（mabuta）→ 自身 sprite 的链 = 含 own 段的 childChain；
                    // EX659：sync&8=0 的口型层 mesh 走 ownChain（只给自身）
                    val spriteChain = if (ownMeshSprite) (ownChain ?: childChain) else layerChain
                    all.add(Sprite(0, label, full, part, motion, slot, icon, cx, cy, iw, ih, ownWorld, ownZ, spriteChain,
                        floatArrayOf(im.left, im.top, iw, ih), baseOp, colorOf(c), ownerPath))
                    cntSprites++
                    bump("sprite")
                } else bump(if (slot == null) "skip_noslot_" + src else "skip_unresolved")
            }
        }

        val tw3 = System.nanoTime()
        tSprNs += tw3 - tw2
        // type1 = Shape：post-mesh 坐标重建（eluna emote.rs:5735-5762：xy=raw_xy 经 mesh_chain 逆序 warp；z=raw_z）
        // 18e-opt：live(lightMode) 下 type1 位置只用于 anchorMismatch 日志（不画/不遮/不参与锚点）→ 跳过 warpChainPoint
        if (lt == 1) {
            cntType1++
            if (!lightMode || anchorPass) {
                val xy = warpChainPoint(childChain, ownWorld[4], ownWorld[5])
                // 调试（--ei flatexp 8）：锚点链逐步 warp 轨迹（定位 LR X 放大）
                if (anchorPass && (expFlags and 8) != 0 && ANCHOR_NAMES.contains(label)) {
                    val sb = StringBuilder("anch " + label + " raw=(" + String.format("%.3f", ownWorld[4]) + "," + String.format("%.3f", ownWorld[5]) + ")")
                    var wx = ownWorld[4]; var wy = ownWorld[5]
                    for (k in childChain.indices.reversed()) {
                        val e = childChain[k]
                        val dom = e.patch.domain ?: continue
                        val t = e.transform
                        val det = t[0] * t[3] - t[1] * t[2]
                        if (abs(det) < 1e-12f) continue
                        val i0 = t[3] / det; val i1 = -t[1] / det; val i2 = -t[2] / det; val i3 = t[0] / det
                        val clx = i0 * wx + i1 * wy - (i0 * t[4] + i1 * t[5])
                        val cly = i2 * wx + i3 * wy - (i2 * t[4] + i3 * t[5])
                        val su = (clx - dom[0]) / dom[2]; val sv = (cly - dom[1]) / dom[3]
                        val a = 1f - su; val bu0 = a * a * a; val bu1 = 3f * a * a * su; val bu2 = 3f * a * su * su; val bu3 = su * su * su
                        val b = 1f - sv; val bv0 = b * b * b; val bv1 = 3f * b * b * sv; val bv2 = 3f * b * sv * sv; val bv3 = sv * sv * sv
                        val cp = e.patch.cp
                        var qx = 0f; var qy = 0f
                        for (row in 0 until 4) for (col in 0 until 4) {
                            val wgt = (if (row == 0) bv0 else if (row == 1) bv1 else if (row == 2) bv2 else bv3) * (if (col == 0) bu0 else if (col == 1) bu1 else if (col == 2) bu2 else bu3)
                            val o = (row * 4 + col) * 2
                            qx += cp[o] * wgt; qy += cp[o + 1] * wgt
                        }
                        val l2x = dom[0] + qx * dom[2]; val l2y = dom[1] + qy * dom[3]
                        wx = t[0] * l2x + t[1] * l2y + t[4]; wy = t[2] * l2x + t[3] * l2y + t[5]
                        sb.append(" | " + e.label + ":dom=[" + String.format("%.0f", dom[0]) + "," + String.format("%.0f", dom[1]) + "," + String.format("%.0f", dom[2]) + "," + String.format("%.0f", dom[3]) + "] t=(" + String.format("%.0f", t[4]) + "," + String.format("%.0f", t[5]) + ") su=" + String.format("%.2f", su) + " sv=" + String.format("%.2f", sv) + " ->(" + String.format("%.2f", wx) + "," + String.format("%.3f", wy) + ")")
                    }
                    sb.append(" => warped=(" + String.format("%.3f", xy[0]) + "," + String.format("%.3f", xy[1]) + ") chainN=" + childChain.size)
                    AppLog.i("PMEmote", sb.toString())
                }
                val pos = floatArrayOf(xy[0], xy[1], ownZ)
                if (anchorPass) anchorPos[label] = pos else finalAnchors[label] = pos
                if (collectKeys) anchorKeys.addAll(keyStack)
            }
        }

        // EX665 ③：口パク 的口_種類（type3）按变量 face_mouth 选 8 口型 state（parameterize=1 → params[1]=face_mouth）。
        // 日志：state 切换时打一行（+ 每 120 tick 心跳）；验收 笑顔→口_笑(30)/真剣→口_怒(10)/悲しみ→口_基礎(0)/上目不安→口_哀(20)。
        if (lt == 3 && !anchorPass && cm.src == "face_parts" && cm.icon.startsWith("口_")) {
            val fm = ev["face_mouth"] ?: 0f
            val ft = ev["face_talk"] ?: 0f
            val key = cm.icon + "@" + fm.toInt()
            if (key != mouthDbgKey || (tickNow / 120) != mouthDbgTick) {
                mouthDbgKey = key; mouthDbgTick = tickNow / 120
                AppLog.i("PMEmote", "flatroom: mouth layer state=" + cm.icon + " face_mouth=" + f2s(fm) +
                    " face_talk=" + f2s(ft) + " layerT=" + f2s(t) + " tick=" + tickNow +
                    " (口パク: [1(param0=face_talk), face_mouth(param1), 口_種類(type3,param1)]; 0=口_基礎 10=口_怒 20=口_哀 30=口_笑 40..=特殊)")
            }
        }
        // EX665 ④：口型 state 的 mesh 逐帧（口_笑/口_基礎… 的 layer 笑/基礎 自身 meshTransform=1 + sync=0 ownChain；t=face_talk*12：0..60）
        if (!anchorPass && part == "face_parts" && motion.startsWith("口_") && fs != null) {
            val p0 = fs.mesh
            val dev = p0?.deviation() ?: -1f
            val key = motion + "|" + fs.curIdx + "|" + fs.nextIdx + "|" + cm.icon + "|" + (if (p0 == null) "nom" else String.format(java.util.Locale.US, "%.3f", dev))
            if (key != mouthMeshDbgKey || (tickNow / 60) != mouthMeshDbgTick) {
                mouthMeshDbgKey = key; mouthMeshDbgTick = tickNow / 60
                AppLog.i("PMEmote", "flatroom: mouth mesh state=" + motion + " layer=" + label + " t=" + f2s(t) +
                    " frame=" + fs.curIdx + (if (fs.nextIdx >= 0) "->" + fs.nextIdx + "@mt=" + f2s(fs.meshTt) else "") +
                    " icon=" + cm.icon + " meshT=" + lm.meshTransform + " sync=" + lm.meshSync +
                    " mesh=" + (if (p0 == null) "null(identity)" else "dev=" + f2s(dev)) +
                    " face_talk=" + f2s(ev["face_talk"] ?: 0f) + " face_mouth=" + f2s(ev["face_mouth"] ?: 0f) + " tick=" + tickNow)
            }
        }
        // type 3：嵌套 motion（src=对象名，icon=motion 名）；层自身 children 继续走
        if (lt == 3) {
            val src = cm.src
            val icon = cm.icon
            val pv = obj.optJSONObject(src)
            val hasMotion = pv != null && pv.optJSONObject("motion")?.optJSONObject(icon) != null
            if (src.isNotEmpty() && icon.isNotEmpty() && hasMotion) {
                val to = c.optJSONObject("motion")
                val tof = if (to != null) ff(to, "timeOffset", 0f) else 0f
                walkMotion(src, icon, ownWorld, ownZ, childChain, baseOp, ownerPath, full, mtime + tof, childCombineStart)
            } else if (!anchorPass) {
                bump("type3_missing_" + src)
            }
        }
        val children = lm.children
        if (children != null) for (k in 0 until children.length()) {
            val ch = children.optJSONObject(k) ?: continue
            walkLayer(ch, part, motion, params, mtime, motionRoot, ownWorld, ownZ, childChain, baseOp, ownerPath, full, childCombineStart)
        }
        if (collectKeys) keyStack.removeAt(keyStack.size - 1)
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
        var v = ev[pid] ?: 0f
        val begin = ff(param, "rangeBegin", ff(param, "min", 0f))
        val end = ff(param, "rangeEnd", ff(param, "max", 1f))
        val div = ff(param, "division", 1f)
        if (ii(param, "discretization", 0) != 0) v = v.toInt().toFloat()
        val lo = min(begin, end); val hi = max(begin, end)
        val s = min(max(v, lo), hi)
        return if (abs(end - begin) > 1e-9f) (s - begin) * div / (end - begin) else 0f
    }

    /** 18e：用当前 ev 求最终场景（不改时间线/控制/物理状态；roomLive 每帧调用；withOrderLog=false 省 order 字符串）。 */
    fun evaluateScene(tick: Int = tickNow, withOrderLog: Boolean = true): Result {
        val t0 = System.nanoTime()
        lightMode = !withOrderLog   // live：跳过 stats/bump/meshHits/日志字符串/order（仍做相同 walk 与 mask 解析）
        val base = meta.optJSONObject("base")
        val chara = base?.optString("chara", "all_parts") ?: "all_parts"
        val motion = base?.optString("motion", "タイムライン構造") ?: "タイムライン構造"
        // 最终场景：清空锚点阶段的统计/收集
        all.clear(); owners.clear(); stats.clear(); meshHits.clear(); finalAnchors.clear()
        tFsNs = 0L; tMeshNs = 0L; tSprNs = 0L; cntLayers = 0; cntShapes = 0; cntSprites = 0; cntType1 = 0; cntCombine = 0
        // 18e-opt：live 最终 walk 跳过非 mask 源 blank 形状；仅当上帧源集就绪且未失配时启用，失配则本帧全量重扫
        val shapeSkip = lightMode && liveShapeSkipReady && !liveShapeMiss
        liveShapeSkipOn = shapeSkip
        liveShapeMiss = false
        walkMotion(chara, motion, IDENTITY.copyOf(), 0f, emptyList(), 1f, null, "", 0f, 0)
        bump("sprites_total")
        tWalkMs = (System.nanoTime() - t0) / 1_000_000L
        val tm0 = System.nanoTime()

        val texIdx = all.indices.filter { all[it].kind == 0 }
        val draw = texIdx.sortedBy { all[it].z }
        val masks = ArrayList<Mask>()
        val ownerPaths = owners.map { it.path }
        val dbg = StringBuilder()
        for (o in owners) {
            if (o.sources.isEmpty()) { if (!lightMode) dbg.append("|O:" + o.path.takeLast(18) + ":nosrcpath"); continue }
            val masked = texIdx.filter { all[it].full.startsWith(o.path + "/") }
            if (masked.isEmpty()) { if (!lightMode) dbg.append("|O:" + o.path.takeLast(18) + ":m0"); continue }
            val srcs = ArrayList<Int>()
            for ((srcPath, srcType) in o.sources) {
                if (srcType == 0) {
                    var hit = 0
                    for (idx in all.indices) if (all[idx].full == srcPath) { srcs.add(idx); hit++ }
                    if (hit == 0) liveShapeMiss = true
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
                if (!lightMode) dbg.append("|O:" + o.path.takeLast(18) + ":s0")
                continue
            }
            val mi = masks.size
            masks.add(Mask(o.path, srcs.toIntArray()))
            for (idx in masked) all[idx].maskIndex = mi
            bump("mask")
            if (!lightMode) dbg.append("|M:" + o.path.takeLast(14) + ":src=" + srcs.size + ":masked=" + masked.size)
        }
        tMaskMs = (System.nanoTime() - tm0) / 1_000_000L
        if (lightMode) {
            // 更新 mask 源形状路径集（kind==1 的源）；首帧/失配帧全量重建，正常帧增量并入
            val used = HashSet<String>()
            for (m in masks) for (si in m.sources) if (all[si].kind == 1) used.add(all[si].full)
            if (!shapeSkip) { liveShapeSkipSet = used; liveShapeSkipReady = true } else liveShapeSkipSet.addAll(used)
        }
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        if (lightMode) {
            return Result(all, draw.toIntArray(), masks, "", emptyList(), physLines)
        }
        val st = stats.entries.joinToString(",") { it.key + "=" + it.value }
        val bud = ev["body_UD"] ?: 0f
        val meshDbg = if (meshHits.isEmpty()) "" else " meshHits=" + (stats["mesh_nonidentity"] ?: 0) + " [" + meshHits.joinToString(" ; ") + "]"
        var anchorNote = ""
        if (physNow != null && tick > 0) {
            var mm = 0
            var worst = 0f
            for (n in ANCHOR_NAMES) {
                val a = lastPhysAnchors[n]
                val b = finalAnchors[n]
                if (a == null || b == null) { mm++; continue }
                val dd = max(abs(a[0] - b[0]), abs(a[1] - b[1]))
                if (dd > 0.02f) mm++
                if (dd > worst) worst = dd
            }
            anchorNote = " anchorMismatch=" + mm + "(" + String.format("%.3f", worst) + ")"
        }
        val nz = ev.entries.filter { it.value != 0f }.sortedBy { it.key }.joinToString(",") { it.key + "=" + String.format("%.4f", it.value) }
        val varLog = "tick=" + tick + " main=" + mainLabel + "@t=0 diff=" + diffLabel +
            "(loop " + (diffState?.loopBegin ?: -1f).toInt() + ".." + (diffState?.loopEnd ?: -1f).toInt() + ")" +
            " phys=" + (if (physNow != null) "on" else "off") + " blink=" + (if (blinkOn) "on" else "off") +
            " physlog=" + (if (physLogFull) "full" else "condensed") + " vars={" + nz + "}" + notesNow
        val log = "eval " + String.format("%.1f", ms) + "ms " + varLog + " body_UD=" + String.format("%.4f", bud) +
            " sampleT=" + String.format("%.3f", bud + 30f) + anchorNote +
            " sprites=" + all.size + " tex=" + texIdx.size + " masks=" + masks.size + " [" + st + "] owners=" + owners.size +
            dbg + meshDbg
        val orderLog = if (withOrderLog) draw.mapIndexed { i, idx ->
            val s = all[idx]
            val zs = if (s.z == s.z.toInt().toFloat()) s.z.toInt().toString() else String.format("%.1f", s.z)
            i.toString() + " z=" + zs + " " + s.motion + "|" + s.label + "|" + s.icon + "|" + s.slot +
                " @" + String.format("%.1f", s.world[4]) + "," + String.format("%.1f", s.world[5]) +
                (if (s.opacity <= 0f) "|op0" else "") + (if (s.maskIndex >= 0) "|mask" + s.maskIndex else "")
        } else emptyList()
        return Result(all, draw.toIntArray(), masks, log, orderLog, physLines)
    }

    /** 静态/调试入口（flatview）：begin + stepTo(tick) + evaluateScene；与旧实现逐字节等价。 */
    fun evaluate(pose: Int, tick: Int = 0, phys: FlatPhysics? = null, physScale: Float = 1f, physCoordX: Float = 0f, physCoordY: Float = 0f, blink: Boolean = true, physLogFull: Boolean = false, exp: Int = 0, tier: Int = 0): Result {
        begin(pose, phys, physScale, physCoordX, physCoordY, blink, physLogFull, exp, tier)
        stepTo(tick)
        val ph = physNow
        if (ph != null && !physLogFull && tick > 0 && tick != 1 && tick % 30 != 0) {
            physLines.add(ph.tickLog(tick, lastStepAnchors, lastStepOuts, physScaleNow, physCoordXNow, physCoordYNow))
        }
        return evaluateScene(tick, true)
    }

    companion object {
        private val IDENTITY = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        private val ONES = floatArrayOf(1f, 1f, 1f, 1f)
        private val ZERO_UV = floatArrayOf(0f, 0f, 0f, 0f)
        private val ZERO3 = floatArrayOf(0f, 0f, 0f)
        private val EMPTY = JSONObject()
        // S2.2 物理锚点（type1 shape baseLayer 标签；ab 8 个）
        private val ANCHOR_NAMES = listOf(
            "center_fronthair", "center_sidehair_L", "center_sidehair_R", "center_rearhair",
            "center_bust", "center_bust_spare", "center_obj", "center_obj_spare")
    }
}
