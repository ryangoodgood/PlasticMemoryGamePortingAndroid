package com.plamemo.player

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 扁平 E-mote 运行时 · S1 静态首帧 GLES 渲染器（全屏物理像素，与官方 WebView 角色同坐标系）。
 *
 * 由 StageRenderer 在 GL 线程每帧调用 draw(surfW, surfH)。flatview=1 时画面=纯黑底 + 角色。
 * 布局（官方 index.html 同式）：css = floor(surf/density)，canvas = round(css*density)，
 *   k = min(cssW/960, cssH/544)，_screenScale = k/(1000/960)，
 *   scale = 0.72*_screenScale*1.0*dpr，coord = (0, 205*_screenScale*dpr)，
 *   screen = canvas/2 + coord + model*scale（y 向下）。
 * 遮罩（ALPHA mask）：每个有效 owner 先把源层画进全屏 FBO 取 alpha 并集；主 pass 再乘到被遮罩精灵上。
 */
class FlatEmoteRenderer(
    private val ctx: Context, private val code: String, private val pose: Int, bgLevel: Int = 0, tick: Int = 0,
    private val physOn: Boolean = true, private val physScalePct: Int = 0,
    private val blinkOn: Boolean = true, private val physLogFull: Boolean = false, private val exp: Int = 0,
    private val room: Boolean = false, private val live: Boolean = false,
    private val liveStop: Int = 0, private val clockOn: Boolean = false,
    private val tier: Int = 0,
    private val poseFixed: Boolean = false,
) {
    private val tag = "PMEmote"
    // 18d：运行时切换（UI 线程 request* → GL 线程 applySwitch 重建 evaluator/scene；换 code 时释放旧 bundle 与贴图）
    @Volatile private var curCode: String = code
    @Volatile private var curPose: Int = pose
    @Volatile private var curTier: Int = tier
    @Volatile private var wantCode: String? = null
    @Volatile private var wantTier: Int = -1
    @Volatile private var wantPose: Int = -1
    private var curBundle: FlatBundle? = null
    private var switchFail: String? = null
    fun requestTier(t: Int) { if (t != curTier) wantTier = t }
    fun requestCode(c: String) { if (c != curCode) wantCode = c }
    fun requestPose(p: Int) { if (p != curPose) wantPose = p }
    fun currentCode(): String = curCode
    fun currentTier(): Int = curTier
    fun pendingSwitch(): Boolean = wantCode != null || wantTier >= 0 || wantPose >= 0
    fun lastSwitchFail(): String = switchFail ?: ""
    // 18d-2a：布局导出（StageRenderer 用它算 8 区命中模型变换）：[scalePx, ox, oy, surfW, surfH]；未布局 → null
    // [effScale, effOx, effOy, surfW, surfH]：含相机/拖拽/取景的有效投影（hit 变换每帧按它反解 → 拖动/缩放后命中仍准）
    fun layoutInfo(): FloatArray? =
        if (surfW > 0 && surfH > 0 && scalePx > 0f) floatArrayOf(effScale(), effOx(), effOy(), surfW.toFloat(), surfH.toFloat()) else null
    // 18d-2a：flat 反应微动（"head"→react_head / 其他→react；6 帧×100ms，k=1-gi/5，结束回 idle）
    @Volatile private var reactZone: String = ""
    private var reactStartMs = 0L
    fun playReaction(zone: String) {
        if (!live) { AppLog.i(tag, "flat: react ignored (static live=0) zone=" + zone); return }
        reactZone = if (zone == "head") "head" else "body"
        reactStartMs = SystemClock.uptimeMillis()
        AppLog.i(tag, "flat: react start zone=" + reactZone + " (6 phases x100ms k=1-gi/5; " +
            (if (reactZone == "head") "head_UD+6k head_LR-7k hair_LR-6k face_cheek=1" else "head_UD-13k head_LR+2k hair_LR+9k hair_UD-5k") + ")")
    }
    // ---- EX665：人物起手 flick 拉伸（PC pollingTracking 11916-11978 + PosSampler 14117-14325 + tchMulList 10325-10370）----
    // 背景起手仍走相机拖动；只有人物起手（flickOn）才 tracking。释放后 dtlBrend 每帧 -=/6 衰减到 0。
    @Volatile private var flickOn = false           // touchName != null（人物起手/仍按住）
    @Volatile private var flickTracking = false     // isTracking（modeFix 后；delayTouchPos 低通 + 权重生效）
    @Volatile private var flickZone = ""            // touchName 区（head→ofs 1，否则 3）
    @Volatile private var flickModeFix = false
    private var flickBaseX = 0f; private var flickBaseY = 0f
    private var flickDelayX = 0f; private var flickDelayY = 0f
    private var flickLastX = 0f; private var flickLastY = 0f
    private var flickDtlX = 0f; private var flickDtlY = 0f
    private var flickMulOfs = 0
    private val flickMulCur = FloatArray(7)
    private var flickLastMs = 0L
    private var flickMoveTh = 6f      // stage px（modeFix 阈值；PC mSqrMvDist*zoom）
    private var flickSwDist = 60f     // stage px（PC mSqrSwDist → mag=sqrMag/sw² 满幅）
    private var flickLogN = 0
    private val flickWOut = FloatArray(7)   // EX665 perf：避免每帧 FloatArray(7) 分配
    private val TCH_MUL = arrayOf(
        floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f),
        floatArrayOf(0.3f, 0f, 1.0f, -0.2f, 0f, 0f, 0f),
        floatArrayOf(0f, 1.0f, 0f, 0f, -0.2f, 0f, 0.1f),
        floatArrayOf(0f, -0.2f, 0f, 1.0f, 0f, 0.3f, 0f),
        floatArrayOf(0f, -0.2f, 0f, 0f, 1.0f, 0f, 0.1f)
    )
    fun setFlickThresholds(moveStage: Float, swStage: Float) {
        if (moveStage > 0f) flickMoveTh = moveStage
        if (swStage > 0f) flickSwDist = swStage
    }
    /** 人物起手 DOWN（PC 11304-11317）：baseTouchPos=_pos；isTracking=false；delay=base */
    fun flickTouchDown(zone: String, x: Float, y: Float) {
        flickOn = true; flickZone = zone; flickTracking = false; flickModeFix = false
        flickBaseX = x; flickBaseY = y; flickDelayX = x; flickDelayY = y
        flickLastX = x; flickLastY = y
        AppLog.i(tag, "flatroom: flick down zone=" + zone + " at " + x.toInt() + "," + y.toInt() +
            " baseTouchPos=(" + x.toInt() + "," + y.toInt() + ") isTracking=0 (moveTh=" + String.format(java.util.Locale.US, "%.1f", flickMoveTh) + " swDist=" + String.format(java.util.Locale.US, "%.1f", flickSwDist) + " stage)")
    }
    /** 人物按住 MOVE（PC 11226-11231）：移动超 mSqrMvDist*zoom → modeFix；首次 modeFix：isTracking=true，delayTouchPos=base */
    fun flickTouchMove(x: Float, y: Float) {
        if (!flickOn) return
        flickLastX = x; flickLastY = y
        if (!flickModeFix) {
            val dx = x - flickBaseX; val dy = y - flickBaseY
            if (dx * dx + dy * dy > flickMoveTh * flickMoveTh) {
                flickModeFix = true; flickTracking = true
                flickDelayX = flickBaseX; flickDelayY = flickBaseY
                AppLog.i(tag, "flatroom: flick modeFix=true → isTracking=1 delayTouchPos=baseTouchPos at " + x.toInt() + "," + y.toInt())
            }
        }
    }
    /** 释放/出区/取消（PC 11277-11285 / 11179-11182）：touchName=null；isTracking=false；resetMode；dtlBrend 每帧衰减 /6 */
    fun flickTouchUp() {
        if (!flickOn && !flickTracking && !flickModeFix) return
        flickOn = false; flickTracking = false; flickModeFix = false; flickZone = ""
        AppLog.i(tag, "flatroom: flick release (touchName=null; isTracking=0; dtlBrend -=/6 decay; mulOfs=" + flickMulOfs + ")")
    }
    fun flickModeFixNow(): Boolean = flickModeFix
    fun flickTrackingNow(): Boolean = flickTracking
    /** PC 11217：baseTouchPos = _pos（held 40f 收尾后 flick 从当前位置重新起算；delayTouchPos/isTracking 不动） */
    fun flickResetBase(x: Float, y: Float) { flickBaseX = x; flickBaseY = y }
    /** 每帧（GL）：PC pollingTracking —— delayTouchPos 低通(delay=10/passedFrame) → dtlBrend=(cos*rad·mag, sin·mag) → tchMulOfs → tchMulCrnt 低通 → 7 权重 */
    private fun pollFlick(ev: FlatEvaluator) {
        val now = SystemClock.uptimeMillis()
        if (flickLastMs == 0L) { flickLastMs = now; return }
        val passed = ((now - flickLastMs) * 60f / 1000f).coerceIn(1f, 4f)
        flickLastMs = now
        val delayRatio = 10f / passed
        if (flickTracking) {
            flickDelayX += (flickLastX - flickDelayX) / delayRatio
            flickDelayY += (flickLastY - flickDelayY) / delayRatio
            val dx = flickDelayX - flickBaseX; val dy = flickDelayY - flickBaseY
            val rad = Math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
            val sqr = dx * dx + dy * dy
            val sw2 = flickSwDist * flickSwDist
            var mag = 1f
            if (sw2 > 0f && sqr < sw2) mag = sqr / sw2
            flickDtlX = Math.cos(rad.toDouble()).toFloat() * mag
            flickDtlY = Math.sin(rad.toDouble()).toFloat() * mag
            var ofs = if (flickZone == "head") 1 else 3
            val deg = Math.abs(rad * 180.0 / Math.PI)
            if (deg >= 45.0 && deg < 135.0) ofs += 1
            flickMulOfs = ofs
        } else {
            flickDtlX -= flickDtlX / 6f
            flickDtlY -= flickDtlY / 6f
            // EX665 perf：浮点 /6 永不归零 → 12 帧一次 flick 日志永远不停 + 7 条 diff 永久评估；<0.002 直接归零
            if (kotlin.math.abs(flickDtlX) < 0.002f) flickDtlX = 0f
            if (kotlin.math.abs(flickDtlY) < 0.002f) flickDtlY = 0f
        }
        if (flickMulOfs !in 0..4) flickMulOfs = 0
        val row = TCH_MUL[flickMulOfs]
        for (i in 0 until 7) {
            flickMulCur[i] += (row[i] - flickMulCur[i]) / delayRatio
            if (kotlin.math.abs(flickMulCur[i]) < 0.002f) flickMulCur[i] = 0f
        }
        val w = flickWOut
        w[0] = flickDtlX * flickMulCur[0]; w[1] = flickDtlY * flickMulCur[1]; w[2] = flickDtlX * flickMulCur[2]
        w[3] = flickDtlX * flickMulCur[3]; w[4] = flickDtlY * flickMulCur[4]; w[5] = flickDtlX * flickMulCur[5]
        w[6] = flickDtlY * flickMulCur[6]
        ev.setFlickWeights(w)
        // EX665 perf：mul 在释放后会继续向 row[ofs] 收敛（非 0），不能作为 active 条件；dtl 归零即 idle
        val active = flickTracking || flickDtlX != 0f || flickDtlY != 0f
        if (active) {
            flickLogN++
            if (flickLogN % 12 == 0) AppLog.i(tag, "flatroom: flick track=" + (if (flickTracking) 1 else 0) + " ofs=" + flickMulOfs +
                " dtl=(" + String.format(java.util.Locale.US, "%.3f", flickDtlX) + "," + String.format(java.util.Locale.US, "%.3f", flickDtlY) + ")" +
                " w=" + ev.flickDebug() + " (PC dtlBrend*tchMulCrnt; 7 flick diffs)")
        } else if (flickLogN > 0) {
            flickLogN = 0
            AppLog.i(tag, "flatroom: flick decay done (weights→0; dtlBrend=0)")
        }
    }
    // ---- EX656：fuki 内联标签 @m/@d/@o（官方 index.html playFukiTag：mien→main 并行、diff→diff 叠加、old→main；结束 stopTagTimelines + 复位）----
    // onSkinshipFukiTag 回调可能在 overlay(UI) 线程或 GL 线程 → 统一入队，由 GL 线程 drainFlatOps() 执行，不跨线程改 HashMap。
    private val pendingFlatOps = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var fukiReacting = false
    private var tagMapMien: Array<String>? = null
    private var tagMapDiff: Array<String>? = null
    private var tagMapOld: Array<String>? = null
    /** 新 fuki 开始：只标记 reacting（PC-align：PC 新台词 playTimeline 不清旧 tag；旧 main 残留到最后/新 tag 覆盖；endReaction 才处理 diff/RESET） */
    fun beginFlatFuki() {
        pendingFlatOps.add {
            fukiReacting = true
            AppLog.i(tag, "flatroom: fuki begin (reacting=1; PC-align: no tag reset at new fuki; standby rotate postponed until endReaction)")
        }
    }
    fun playFlatTag(type: String, idx: Int) {
        pendingFlatOps.add {
            val label = resolveTagLabel(type, idx)
            if (label.isNullOrEmpty()) {
                AppLog.i(tag, "flatroom: tag " + type + "=" + idx + " -> missing")
            } else {
                val ev = eval
                if (ev == null) {
                    AppLog.i(tag, "flatroom: tag " + type + "=" + idx + " -> " + label + " (ignored: no eval)")
                } else {
                    val kind = ev.playTag(label)
                    AppLog.i(tag, "flatroom: tag " + type + "=" + idx + " -> " + label + " (" + (kind ?: "missing in timelineControl") + ")")
                }
            }
        }
    }
    /** fuki 结束/触摸取消：清 tag + 软复位（EX658：官方 endReact 的 stopTagTimelines + RESET_LABEL(11t) + loop + playPose(32t)，从当前值缓动不瞬切） */
    fun endFlatReaction() {
        pendingFlatOps.add {
            fukiReacting = false
            val ev = eval
            val preA = ev?.debugVars(*RESET_VARS_A) ?: ""
            val preB = ev?.debugVars(*RESET_VARS_B) ?: ""
            // EX667 ④（R29 方案 B 回退）：恢复 EX666 顺序 —— stopTagsReset()（RESET 11t + main 从 0 重播）→ getStandbyTimeline(true) → applyStandbyPose。
            // PC _playTimeline 同 label no-op（同姿势且 main 仍在播）不实现：旧 main 过末关键帧后 RESET 会把共享变量压 0 → 停中性；
            // 代价=同姿势从 0 重播（±1–2° 回摆），列已知差距。诊断日志保留：same-as-old-pose / mainElapsed / reset t+N 采样。
            val elPrev = ev?.mainElapsed() ?: -1f   // R29 B 诊断：RESET 前旧 main elapsed（回退后应 ~0；同一姿势重播）
            val had = ev?.stopTagsReset() ?: false
            val loopRestart = ev?.lastEndWasLoopRestart() ?: false
            val now = SystemClock.uptimeMillis()
            // EX-PC-align（PC endReaction 12063-12091）：lastDiff=tag→只移除该一个 tag diff（更早 tagDiffs 继续；loop 连续）；
            // lastDiff=loop（本句无 @d）→ 停 loop 并 seek 0 重启；tag main 不清（PC 不 stop main tags）；RESET 11t + pose 32t；无 fade；end 后 lastDiff=loop
            AppLog.i(tag, "flatroom: tags reset (PC endReact; had=" + (if (had) 1 else 0) + "; reacting=0; mode=" +
                (if (loopRestart) "lastDiff=loop → remove none + loop restart0 (playStandbyTimeline)" else "lastDiff=tag → remove ONLY latest tag diff; older tagDiffs keep; loop keep") +
                "; tagMains keep; RESET 11t→0 + pose main 32t (R29 B: 同姿势也重播=EX666); mainElapsedBeforeReset=" + f2(elPrev) + "; no fade; kept vars/eye/brow/selector; tick=" + (ev?.currentTick() ?: -1) + "; after: " + (ev?.tagDebug() ?: ""))
            // EX-PC-align：endReaction 每次都会 RESET+pose（PC 无"无 tag 不动"特例）→ 总是采样
            AppLog.i(tag, "flatroom: reset pre A  " + preA + " | B " + preB)
            resetSampleAt = now; resetSampleTick0 = ev?.currentTick() ?: -1; resetSampleIdx = 0
            // EX-task44（PC endReaction 12063-12091）：getStandbyTimeline(init) → 新随机 pose（prev=-1 可=上一姿势）+ 新 wait；
            // 同一 evaluator 平滑接管（RESET 11t/loop/tag 残留连续，不瞬切/跳）；--ei flatpose 固定时保持 pose 只记 wait
            if (room) {
                if (poseRotate && !poseFixed) {
                    val np = getStandbyTimeline(true)
                    if (!applyStandbyPose(np, "endReaction random (PC init: prev=-1; 可重复; R29 B: 同姿势也重播)", true, "endReaction")) {
                        poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs
                        logStandbyWait("endReaction(fallback wait only)")
                    }
                } else {
                    poseScheduled = true
                }
            }
        }
    }
    /**
     * EX658/EX659 软复位平滑回落采样：按逻辑 tick 采样（t+1/4/8/14/20/26/32/40/50/64），不受 emulator 低帧率影响；
     * 分两行（A=角色变量，B=eye/brow 图与目标/臂 select），head_slant/body_UD 等都在 A 行。
     */
    private val RESET_VARS_A = arrayOf("face_eye_open", "face_eyebrow", "face_mouth", "face_cheek", "face_tears", "face_eye_hi", "head_UD", "head_LR", "head_slant", "body_UD", "body_LR", "move_UD", "move_LR", "arm_type", "fade_a", "fade_b", "fade_c", "ARM_R", "ARM_L")
    private val RESET_VARS_B = arrayOf("g:eyeGraph", "g:eyeTgt", "g:eyeEl", "g:eyeDur", "g:browGraph", "g:browTgt", "g:browEl", "g:browDur", "g:browRoute", "g:tgt:head_UD", "g:tgt:head_slant", "g:tgt:body_UD", "g:tick", "g:diffW")
    private val RESET_SAMPLE_TICKS = intArrayOf(1, 4, 8, 14, 20, 26, 32, 40, 50, 64)
    private var resetSampleTick0 = -1
    private var resetSampleIdx = 0
    private var resetSampleAt = 0L
    private fun sampleResetVars() {
        if (resetSampleTick0 < 0) return
        val ev = eval
        if (ev == null) { resetSampleTick0 = -1; return }
        val dt = ev.currentTick() - resetSampleTick0
        if (resetSampleIdx >= RESET_SAMPLE_TICKS.size) { resetSampleTick0 = -1; return }
        if (dt < RESET_SAMPLE_TICKS[resetSampleIdx]) return
        val wall = SystemClock.uptimeMillis() - resetSampleAt
        val lineA = ev.debugVars(*RESET_VARS_A)
        val lineB = ev.debugVars(*RESET_VARS_B)
        AppLog.i(tag, "flatroom: reset t+" + dt + " (wall +" + wall + "ms) A " + lineA + " | B " + lineB)
        resetSampleIdx++
        if (resetSampleIdx >= RESET_SAMPLE_TICKS.size) resetSampleTick0 = -1
    }
    /** exit / fallback：全清所有 tag（PC-align：只有退出/回退才全清；endReaction 只按 lastDiff 处理） */
    fun clearFlatTags(why: String) {
        pendingFlatOps.add {
            fukiReacting = false
            val ev = eval
            val had = ev?.clearAllTags() ?: false
            AppLog.i(tag, "flatroom: tags cleared ALL (" + why + "; had=" + (if (had) 1 else 0) + "; reacting=0)")
        }
    }
    /** EX-PC-align：换装 diff/loop 权重淡出(334ms，PC case0)/淡入(500ms，PC updateCurMot) */
    fun setDiffWeight(target: Float, ms: Long) {
        pendingFlatOps.add {
            val ev = eval
            if (ev != null) {
                ev.setDiffWeight(target, ms)
                AppLog.i(tag, "flatroom: diff weight -> " + f2(target) + " / " + ms + "ms (PC " + (if (target == 0f) "changeCostume case0 fadeOut 334" else "updateCurMot blend-in 500") + ")")
            }
        }
    }
    private fun loadTagMap() {
        if (tagMapMien != null) return
        try {
            val s = ctx.assets.open("webgl/data/isla_timeline.json").bufferedReader().use { it.readText() }
            val j = org.json.JSONObject(s)
            fun arr(k: String): Array<String> {
                val a = j.optJSONArray(k) ?: return emptyArray()
                return Array(a.length()) { a.optString(it, "") }
            }
            tagMapMien = arr("mien"); tagMapDiff = arr("diff"); tagMapOld = arr("old")
            AppLog.i(tag, "flatroom: tag map loaded mien=" + tagMapMien!!.size + " diff=" + tagMapDiff!!.size + " old=" + tagMapOld!!.size)
        } catch (t: Throwable) {
            AppLog.w(tag, "flatroom: tag map load fail " + t.javaClass.simpleName + ": " + t.message)
            tagMapMien = emptyArray(); tagMapDiff = emptyArray(); tagMapOld = emptyArray()
        }
    }
    private fun resolveTagLabel(type: String, idx: Int): String? {
        loadTagMap()
        val a: Array<String>? = when (type) { "mien" -> tagMapMien; "diff" -> tagMapDiff; "old" -> tagMapOld; else -> null }
        return if (a != null && idx in a.indices) a[idx] else null
    }
    private fun drainFlatOps() {
        while (true) {
            val op = pendingFlatOps.poll() ?: break
            try { op() } catch (t: Throwable) { AppLog.w(tag, "flatroom: tag op err " + t.javaClass.simpleName + ": " + t.message) }
        }
    }
    // EX-task44（PC override getStandbyTimeline 11982-12026 / playStandbyTimeline 12028-12044 / pollingStandby 12046-12061 /
    // endReaction 12063-12091 / createEmtObj 12304-12338 / tier 变化 11077-11109；skinship_param StandbyWait=[300,420,540]f=5/7/9s）：
    //  · 池 [0..4]；每次抽：wait 随机 5/7/9s（StandbyWait）；从剩余槽位均匀抽 1；**抽满 3 次**（standbyLotCt>=3）下一次抽前 refill；
    //    refill 时排除 prev 槽位（prevStandbyTL；=pose 号，因池基 [0..4]）；init=true（初始/换装/endReaction/tier 变）→ refill 且**不排除** prev（prev=-1，可连续同姿势）；
    //  · 初始：createEmtObj getStandbyTimeline(init) → 随机 pose 0..4 + 新 wait（--ei flatpose 显式固定/非 live 保持 pose）；
    //  · 换装：createEmtObj → 新随机 pose + 新 wait；
    //  · tier 变：!isReaction → getStandbyTimeline(init) 新随机 pose（同 evaluator 平滑接管）+ 新 wait；isReaction → 只换 tier，pose 留到 endReaction；
    //  · endReaction：getStandbyTimeline(init) 新随机 pose（可=上一姿势）+ 新 wait；同 evaluator 平滑接管（RESET 11t/loop/tag 残留连续）；
    //  · 轮换到点：getStandbyTimeline(false) → 同一 evaluator 平滑接管（PC playStandbyTimeline：新 pose main 从当前值；loop 已播=no-op 连续）。
    private val poseRotate = room && live && !poseFixed && liveStop <= 0
    private val stList = IntArray(5) { it }   // standbyTlList（已抽槽位置 -1）
    private var stBase = 5
    private var stCt = 0
    private var stPrev = -1                     // prevStandbyTL（槽位=pose 号）
    private var stWaitMs = 0L                   // changeWaitCt（毫秒；PC 帧 300/420/540）
    private var poseWaitNextMs = 0L
    private var poseScheduled = false
    private var posePostponedLogged = false
    private var poseSeeded = false
    // R17：换装面板打开/换装帘期间冻结轮换（PC pollingStandby 仅 mode 0/2；换装=PC mode 3 不轮换、不扣 wait）；关闭后按剩余 wait 继续（不重置随机 wait）
    @Volatile private var poseFreeze = false
    // EX668 ②a（用户：帘子下拉的时候就开始读取）：show 期间 worker 预读新套 FlatBundle（inflateParse ~112ms 那段）；
    // show 满后 switch 只做 GL 侧（纹理 decode/upload + eval + 首帧）→ 全屏停目标 80–110ms。
    // 失败 → switch 回退同步 load（flatsuitfail 仍失败保持旧套）；取消/换码 → 旧 preload discard；只保留最新 1 份。
    private val preloadLock = Any()
    @Volatile private var preloadWanted = ""
    @Volatile private var preloadBundle: FlatBundle? = null
    @Volatile private var preloadBusy = false
    private var preloadTok = 0
    /** worker 线程调用（MainActivity pool）：预读 code 的 FlatBundle（纯数据；不碰 GL/贴图上传） */
    fun preloadFlatCode(code: String) {
        if (code.isEmpty() || code == curCode) return
        if (preloadBusy && preloadWanted == code) return
        val b0 = preloadBundle
        if (b0 != null && b0.code == code) return
        val tok: Int
        synchronized(preloadLock) { preloadWanted = code; preloadBusy = true; preloadTok++; tok = preloadTok }
        val cur = curCode
        Thread({
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            val t0 = SystemClock.uptimeMillis()
            try {
                val b = FlatBundle.load(ctx, code)
                val keep = synchronized(preloadLock) { tok == preloadTok && preloadWanted == code && curCode != code && code != cur }
                if (keep) {
                    preloadBundle = b
                    AppLog.i(tag, "flatroom: preload " + code + " ok in " + (SystemClock.uptimeMillis() - t0) + "ms (worker: inflate/JSON/model; GL switch 复用 → 省 inflateParse)")
                } else {
                    AppLog.i(tag, "flatroom: preload " + code + " discarded in " + (SystemClock.uptimeMillis() - t0) + "ms (want=" + preloadWanted + " cur=" + curCode + ")")
                }
            } catch (t: Throwable) {
                AppLog.w(tag, "flatroom: preload " + code + " FAIL in " + (SystemClock.uptimeMillis() - t0) + "ms: " + t.javaClass.simpleName + ": " + t.message + " (switch 回退同步 load；flatsuitfail 仍失败保持旧套)")
            } finally {
                synchronized(preloadLock) { if (tok == preloadTok) preloadBusy = false }
            }
        }, "flat-preload").start()
    }
    /** EX668 ②a：退出/取消 → 丢弃预读（不碰 GL；最多 1 份） */
    fun cancelPreload() {
        synchronized(preloadLock) { preloadBundle = null; preloadWanted = ""; preloadTok++; preloadBusy = false }
    }
    private fun takePreloaded(code: String): FlatBundle? {
        synchronized(preloadLock) {
            val b = preloadBundle
            if (b != null && b.code == code) { preloadBundle = null; preloadWanted = ""; return b }
            return null
        }
    }
    private var poseWasFrozen = false
    private var poseWaitRemainMs = -1L
    fun setPoseFreeze(b: Boolean) { poseFreeze = b }
    private val poseRnd = java.util.Random()
    private fun poseLabel(p: Int, t: Int): String = "好感度" + (if (t <= 0) "C" else if (t == 1) "B" else "A") + "待機ポーズ" + (if (p < 10) "0" + p else "" + p)
    private fun stListStr(): String = stList.joinToString(",")
    /** PC getStandbyTimeline（11982-12026）：返回 pose 0..4，并更新 stWaitMs / stList / stPrev / stCt（每次调用消耗一次抽取） */
    private fun getStandbyTimeline(init: Boolean): Int {
        if (init || stCt >= 3) {
            for (i in 0..4) stList[i] = i
            stBase = 5; stCt = 0
            if (init) stPrev = -1
            else if (stPrev != -1) { stList[stPrev] = -1; stBase -= 1 }
        }
        val wi = poseRnd.nextInt(3000) / 1000
        stWaitMs = when (wi) { 0 -> 5000L; 1 -> 7000L; else -> 9000L }
        var ct = poseRnd.nextInt(stBase * 1000) / 1000
        var slot = -1
        for (i in 0..4) {
            if (stList[i] >= 0) ct -= 1
            if (ct < 0) { slot = i; break }
        }
        if (slot < 0) slot = 0
        val idx = stList[slot]
        stList[slot] = -1; stBase -= 1; stPrev = slot; stCt += 1
        return if (idx < 0) 0 else idx
    }
    private fun logStandbyWait(reason: String) {
        AppLog.i(tag, "flatroom: standby wait " + stWaitMs + "ms (" + reason + "; PC StandbyWait 300/420/540f=5/7/9s; lotCt=" + stCt + "; base=" + stBase + "; prev=" + stPrev + "; list=[" + stListStr() + "]; rotate=" + (if (poseFixed) 0 else 1) + ")")
    }
    /** PC playStandbyTimeline：同一 evaluator 新 pose 平滑接管 + 新 wait（resets wait） */
    private fun applyStandbyPose(np: Int, why: String, resetWait: Boolean, waitReason: String): Boolean {
        val ev = eval ?: return false
        val oldPose = curPose
        val el0 = ev.mainElapsed()
        val r = ev.switchStandbyPose(np, curTier)
        if (r == 0) { AppLog.w(tag, "flatroom: standby pose switch FAIL " + np + " (" + why + ")"); return false }
        // EX667 ④（R29 方案 B）：恢复总是重播（switchStandbyPose 恒 build/seek0）；保留 same-as-old-pose/mainElapsed 诊断日志
        val el1 = ev.mainElapsed()
        curPose = np
        if (resetWait) poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs
        if (poseWasFrozen && resetWait) poseWaitRemainMs = stWaitMs   // 冻结中发生 endReaction/tier 等新 wait → 剩余按新 wait
        poseScheduled = true
        posePostponedLogged = false
        AppLog.i(tag, "flatroom: pose -> " + np + " (" + poseLabel(np, curTier) + "; " + why + "; wait=" + stWaitMs + "ms; lotCt=" + stCt + "; base=" + stBase + "; prev=" + stPrev + "; list=[" + stListStr() + "]" +
            "; same-as-old-pose=" + (if (np == oldPose) 1 else 0) + "; replay=1" +
            "; mainElapsed=" + f2(el0) + "->" + f2(el1) + ")")
        if (resetWait) logStandbyWait(waitReason)
        return true
    }
    private fun maybeRotatePose() {
        if (!poseRotate || !inited) return
        val now = SystemClock.uptimeMillis()
        // R17：面板打开/换装期间冻结（不轮换、不扣 wait；保存剩余）→ 关闭后按剩余继续；不重置随机 wait
        if (poseFreeze) {
            if (!poseWasFrozen) {
                poseWasFrozen = true
                poseWaitRemainMs = if (poseScheduled) kotlin.math.max(0L, poseWaitNextMs - now) else -1L
                AppLog.i(tag, "flatroom: standby rotate frozen (costume/changing; PC mode 3: no rotate/no wait decrement; remaining=" + poseWaitRemainMs + "ms)")
            }
            return
        }
        if (poseWasFrozen) {
            poseWasFrozen = false
            val rem = if (poseWaitRemainMs >= 0) poseWaitRemainMs else 0L
            poseWaitNextMs = now + rem
            poseWaitRemainMs = -1L
            AppLog.i(tag, "flatroom: standby rotate resumed (costume closed/changing done; remaining wait " + rem + "ms continues; not reset)")
            if (rem > 0L) return
        }
        if (!poseScheduled) { poseScheduled = true; poseWaitNextMs = now + stWaitMs; return }
        if (now < poseWaitNextMs) return
        if (reactStartMs > 0L || fukiReacting) {
            if (!posePostponedLogged) { posePostponedLogged = true; AppLog.i(tag, "flatroom: standby rotate postponed (reacting)" + (if (fukiReacting) " fuki" else "")) }
            poseWaitNextMs = now + 600L
            return
        }
        // PC pollingStandby：wait 到 0 → getStandbyTimeline(false)（抽满 3 次 refill 排除 prev）→ playStandbyTimeline（平滑接管；loop 连续）
        val n = getStandbyTimeline(false)
        posePostponedLogged = false
        if (!applyStandbyPose(n, "standby rotate (PC getStandbyTimeline(false): 3抽/refill 排除 prev)", true, "standby rotate")) {
            poseWaitNextMs = now + 600L
        }
    }
    // S2.1：--ei flattick N（默认 0 = S1 冻结首帧）；N = 从 load 起按 60fps 单 tick 推进 N 次（与官方 seek 钩子同口径）
    private val tick = tick.coerceAtLeast(0)
    // S2.2：物理（tick>0 且 flatphys!=0 时启用）；flatpscale>0 覆盖物理锚点 player scale 为 N/100（调试；0=用 layout scale）
    private var phys: FlatPhysics? = null
    private var physUsed = false
    private var physScaleUsed = 1f
    private var coordY = 0f
    // 清屏灰度 0..255（--ei flatbg N；默认 0=纯黑。A/B 用 128 可让纯黑描边可见；mask FBO 仍按 alpha 合成）
    private val bg = bgLevel.coerceIn(0, 255) / 255f
    private var inited = false
    private var initErr: String? = null
    private var errLogged = false
    // 18e：roomLive 增量状态机（每帧 1 tick：stepOne → evaluateScene → rebuildGeometry + mask 重画）
    private var eval: FlatEvaluator? = null
    private var evTick = 0
    // 18e-opt：几何增量（签名复用）+ mask 按需 + 分段计时
    private val geomSig = HashMap<Int, Long>()
    private var lastMaskKey = 0L
    private var maskKeyValid = false
    private var liveFrames = 0
    private var liveStepMs = 0L
    private var liveSceneMs = 0L
    private var liveGeomMs = 0L
    private var liveMaskMs = 0L
    private var liveMainMs = 0L
    private var liveRebuilt = 0
    private var liveMaskRedraw = 0
    private var liveFails = 0
    private var liveMaskPathKey = ""
    private var liveStartMs = 0L
    private var liveSteps = 0
    /** 18e-opt：live 模式降细分（ab 20×20 → 8×8）；static/flatview 保持原细分以逐字节回归。 */
    private val liveMaxDiv = 8
    fun failed(): Boolean = initErr != null
    fun loaded(): Boolean = inited
    fun failReason(): String = initErr ?: ""
    /**
     * EX-task44/R18（v5 平板 bug）：初始待机姿势（PC createEmtObj getStandbyTimeline(init)：随机 0..4 + 新 wait）。
     * ⚠️ 必须在 init() 之前执行——prepare() 会直接 init()（v5 只在 draw 里 seed → prepare 先按 pose=0 建好，随机失效）；
     * 现在 prepare() 开头 + draw 的 !inited 之前都调（poseSeeded 幂等）；--ei flatpose 显式固定/非 live 保持 pose。
     */
    private fun seedInitialPose() {
        if (poseSeeded) return
        poseSeeded = true
        if (!poseRotate) return
        val p0 = getStandbyTimeline(true)
        curPose = p0
        poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs
        poseScheduled = true
        AppLog.i(tag, "flatroom: pose -> " + p0 + " (" + poseLabel(p0, curTier) + "; init random PC createEmtObj getStandbyTimeline; wait=" + stWaitMs + "ms; lotCt=" + stCt + "; base=" + stBase + "; prev=" + stPrev + "; list=[" + stListStr() + "])")
        logStandbyWait("init")
    }
    /** S3-2（18a）：flatroom 预热——进房前在 GL 线程把模型/贴图/几何就绪（不画）。 */
    fun prepare(w: Int, h: Int) {
        if (inited || initErr != null || w <= 0 || h <= 0) return
        seedInitialPose()
        updateLayout(w, h)
        init()
    }
    private var scene: FlatEvaluator.Result? = null
    private var all: List<FlatEvaluator.Sprite> = emptyList()
    private var drawOrder: IntArray = IntArray(0)
    private var masks: List<FlatEvaluator.Mask> = emptyList()

    private val texId = HashMap<String, Int>()
    private val texW = HashMap<String, Int>()
    private val texH = HashMap<String, Int>()

    private var prog = 0
    private var aPos = -1
    private var aUV = -1
    private var aColor = -1
    private var uTex = -1
    private var uMask = -1
    private var uSurface = -1
    private var uCam = -1
    private var uMode = -1
    private var uUseMask = -1
    private var whiteTex = 0
    private var maskFbo = IntArray(0)
    private var maskTex = IntArray(0)
    private var maskReady = false
    private var masksDrawn = false // 静态帧：mask FBO 只画一次（动画阶段每帧重画）

    private var surfW = 0
    private var surfH = 0
    private var canvasW = 0f
    private var canvasH = 0f
    private var scalePx = 1f
    private var ox = 0f
    private var oy = 0f
    private var dpr = 2f
    private var screenScale = 1f
    // 18d-2b：相机/拖拽/取景（同官方页面 index.html 公式：screen = canvas/2 + coord + model*scale；
    // coord=(FRAME_X+charDx)*dpr, (FRAME_Y*screenScale + CAM_Y + charDy)*dpr；scale=baseScale*screenScale*ZOOM*dpr）
    @Volatile private var frameBaseScale = 0.72f
    @Volatile private var frameY = 158f   // EX690：与 skinFrameDy 同步（再上 10 舞台）
    @Volatile private var frameX = 0f
    @Volatile private var camZoom = 1f
    @Volatile private var camDyCss = 0f
    @Volatile private var charDxCss = 0f
    @Volatile private var charDyCss = 0f
    /** EX691：换装/换景缓动期间，把“拖动残留的横向偏移”接到背景跟随轨上一起缓动到 0（否则 bgPanX 会瞬间跳 0） */
    @Volatile private var bgDragCss = 0f
    private var bgDragFromCss = 0f
    private var bgDragMs = 0L
    @Volatile private var dragMode = 1
    private var dragBaseX = 0f
    private var dragBaseY = 0f
    private var dragBaseCx = 0f
    private var dragBaseCy = 0f
    @Volatile private var baseDirty = false
    private var easeActive = false
    private var easeT0 = 0L
    private var easeMs = 1L
    private var easeFromX = 0f
    private var easeFromY = 0f
    private var easeToX = 0f
    private var easeToY = 0f
    private var easeFromBase = 0f
    private var easeToBase = 0f
    private var easeLogStage = 0
    private var camLogAt = 0L
    private var lastCamZ = 1f
    private var lastCamTx = 0f
    private var lastCamTy = 0f
    private var bboxLogAt = 0L
    private var bboxLogKey = ""
    private var mdlMinX = 0f
    private var mdlMaxX = 0f
    private var mdlMinY = 0f
    private var mdlMaxY = 0f
    private var geomKey = ""
    private val geom = HashMap<Int, FloatArray>()
    private val geomN = HashMap<Int, Int>()
    private var vbuf: FloatBuffer? = null
    private var frames = 0
    private var buildMs = 0L

    // 18d-2b：uCam=(zoom, tx, ty) —— 相机/拖拽/取景只改顶点 uniform（p = aPos*z + t），不重建几何/不改 FBO 内容
    private val vs = "precision mediump float; attribute vec2 aPos; attribute vec2 aUV; attribute vec4 aColor;" +
        "varying vec2 vUV; varying vec4 vColor; uniform vec2 uSurface; uniform vec3 uCam;" +
        "void main(){ vUV = aUV; vColor = aColor; vec2 p = aPos * uCam.x + uCam.yz;" +
        " float x = p.x / uSurface.x * 2.0 - 1.0;" +
        " float y = 1.0 - p.y / uSurface.y * 2.0;" +
        " gl_Position = vec4(x, y, 0.0, 1.0); }"

    private val fs = "precision mediump float;" +
        "varying vec2 vUV; varying vec4 vColor;" +
        "uniform sampler2D uTex; uniform sampler2D uMask; uniform vec2 uSurface;" +
        "uniform float uMode; uniform float uUseMask;" +
        "void main(){ vec4 t = texture2D(uTex, vUV); float a = t.a * vColor.a;" +
        " if (uMode > 0.5) { gl_FragColor = vec4(a, a, a, a); }" +
        " else { if (uUseMask > 0.5) { a *= texture2D(uMask, gl_FragCoord.xy / uSurface).a; }" +
        " gl_FragColor = vec4(t.rgb * vColor.rgb * a, a); } }"

    private fun compile(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(sh)
            GLES20.glDeleteShader(sh)
            throw IllegalStateException("shader compile fail: " + log)
        }
        return sh
    }

    private fun buildProgram() {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("program link fail: " + GLES20.glGetProgramInfoLog(p))
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        prog = p
        aPos = GLES20.glGetAttribLocation(p, "aPos")
        aUV = GLES20.glGetAttribLocation(p, "aUV")
        aColor = GLES20.glGetAttribLocation(p, "aColor")
        uTex = GLES20.glGetUniformLocation(p, "uTex")
        uMask = GLES20.glGetUniformLocation(p, "uMask")
        uSurface = GLES20.glGetUniformLocation(p, "uSurface")
        uCam = GLES20.glGetUniformLocation(p, "uCam")
        uMode = GLES20.glGetUniformLocation(p, "uMode")
        uUseMask = GLES20.glGetUniformLocation(p, "uUseMask")
        if (prog == 0 || aPos < 0 || aUV < 0 || aColor < 0) throw IllegalStateException("program locations bad")
    }

    private fun makeWhite(): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        px.put(255.toByte()); px.put(255.toByte()); px.put(255.toByte()); px.put(255.toByte())
        px.position(0)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
        return id[0]
    }

    private fun init() {
        val t0 = SystemClock.uptimeMillis()
        try {
            fukiReacting = false
            // 18d：仅 tier/pose 变化时复用同一 bundle+贴图（不重读模型/不解码贴图）；code 变化才重新 load
            val reuse = curBundle != null && curBundle!!.code == curCode && texId.isNotEmpty()
            var preloaded = false
            val bundle = if (reuse) curBundle!! else {
                val b = takePreloaded(curCode)
                if (b != null) { preloaded = true; b } else FlatBundle.load(ctx, curCode)
            }
            curBundle = bundle
            val t1 = SystemClock.uptimeMillis()
            if (preloaded) AppLog.i(tag, "flatroom: preload-hit code=" + curCode + " (worker 预读复用; inflateParse 已省; GL 只做 tex/eval/首帧)")
            // S2.2：物理锚点用**模型单位**（scale=1, coord=0）——reviewer 裁决：官方原生物理吃的是 pre-player-transform 的模型位姿；
            // eluna 2159-2183 把 player.scale 乘进锚点与官方页实际行为不符（×1.3708 会整体偏大）。
            // --ei flatpscale N 可覆盖为 N/100（0/缺省=100→模型单位 1.0；1370 可复现 eluna 式 ×1.3708 对照）。
            val pScale = if (physScalePct > 0) physScalePct / 100f else 1f
            val usePhys = live || (tick > 0 && physOn)
            val useBlink = live || (tick > 0 && blinkOn)
            val ph = if (usePhys) FlatPhysics(bundle.model) else null
            phys = ph
            physUsed = usePhys
            physScaleUsed = pScale
            val res: FlatEvaluator.Result
            if (live) {
                // 18e：增量初始化到 tick0（C00 live 从 t0 开始逐帧推进；物理/眨眼开启）
                val ev0 = FlatEvaluator(bundle)
                if (!talkOv.isNaN()) ev0.talkOverride = talkOv
                ev0.mouthOverride = mouthOv
                ev0.begin(curPose, ph, pScale, 0f, 0f, useBlink, physLogFull, exp, curTier)
                eval = ev0
                evTick = 0
                res = ev0.evaluateScene(0, true)
            } else {
                val evs = FlatEvaluator(bundle)
                if (!talkOv.isNaN()) evs.talkOverride = talkOv
                evs.mouthOverride = mouthOv
                res = evs.evaluate(curPose, tick, ph, pScale, 0f, 0f, useBlink, physLogFull, exp, curTier)
            }
            val t2 = SystemClock.uptimeMillis()
            scene = res
            all = res.all
            drawOrder = res.draw
            masks = res.masks
            var decMs = 0L
            if (!reuse) {
                for ((slot, info) in bundle.textures) {
                    val d0 = SystemClock.uptimeMillis()
                    val bmp = bundle.decodeTexture(ctx, slot) ?: throw IllegalStateException("decode fail " + slot)
                    val id = IntArray(1)
                    GLES20.glGenTextures(1, id, 0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    bmp.recycle()
                    texId[slot] = id[0]
                    texW[slot] = info.width
                    texH[slot] = info.height
                    decMs += SystemClock.uptimeMillis() - d0
                }
            }
            val t3 = SystemClock.uptimeMillis()
            if (prog == 0) buildProgram()
            if (whiteTex == 0) whiteTex = makeWhite()
            AppLog.i(tag, "flat: load code=" + curCode + (if (reuse) " reuseBundle=1" else "") + (if (preloaded) " preloadHit=1" else "") + " inflateParse=" + (t1 - t0) + "ms eval=" + (t2 - t1) +
                "ms texDecodeUpload=" + decMs + "ms glInit=" + (SystemClock.uptimeMillis() - t3) +
                "ms total=" + (SystemClock.uptimeMillis() - t0) + "ms slots=" + texId.keys + " icons=" +
                bundle.textures.values.joinToString("/") { it.slot + ":" + it.icons.length() } +
                " phys=" + (if (usePhys) "on(anchor=model,scale=" + String.format("%.4f", pScale) + (if (physScalePct > 0) ",flatpscale=" + physScalePct else "") + ")" else "off") +
                " blink=" + (if (useBlink) "on(T1=114,T2=220)" else "off") + " physlog=" + (if (physLogFull) "full" else "condensed") +
                " exp=" + exp + (if (live) " live=1" else ""))
            AppLog.i(tag, "flat: " + res.log)
            for (line in res.physLog) AppLog.i(tag, "flat: " + line)
            val poseLabel = "好感度" + (if (curTier <= 0) "C" else if (curTier == 1) "B" else "A") + "待機ポーズ" + (if (curPose < 10) "0" + curPose else "" + curPose)
            AppLog.i(tag, "flat: timeline main=" + poseLabel +
                "@t=0 diff=待機ループ02(loop 0..181) tick=" + tick + " (每 tick=1/60s 推进一次；tick=0 同 S1 freeze) pose=" + curPose + " tier=" + curTier)
            if (room) {
                AppLog.i(tag, "flatroom: loaded code=" + curCode + " slots=" + texId.keys + " icons=" + bundle.textures.values.joinToString("/") { it.slot + ":" + it.icons.length() } +
                    " tier=" + curTier + " pose=" + curPose + " live=" + (if (live) 1 else 0) + " reuseBundle=" + (if (reuse) 1 else 0) + " total=" + (SystemClock.uptimeMillis() - t0) + "ms")
                AppLog.i(tag, "flatroom: timelines main=" + poseLabel + " loop=待機ループ02")
                AppLog.i(tag, "flatroom: tier -> " + curTier + " pose -> " + poseLabel)
            }
            // 绘制顺序（z 升序）：分块打日志，便于与 reviewer 的 expected_ab_pose0_order.txt 对账
            val ol = res.orderLog
            var oi = 0
            while (oi < ol.size) {
                val e = minOf(oi + 16, ol.size)
                AppLog.i(tag, "flat: order [" + oi + ".." + (e - 1) + "] " + ol.subList(oi, e).joinToString(" ; "))
                oi = e
            }
            inited = true
        } catch (t: Throwable) {
            initErr = t.javaClass.simpleName + ": " + t.message
            AppLog.e(tag, "flat: init fail " + initErr, t)
        }
    }

    /** 18d：释放当前场景的 GL 资源（贴图 + mask FBO）；program/whiteTex 跨套复用。 */
    private fun releaseSceneGl() {
        try { releaseMasks() } catch (t: Throwable) { AppLog.e(tag, "flat: release masks err " + t.message, t) }
        if (texId.isNotEmpty()) {
            val a = IntArray(texId.size)
            var i = 0
            for (v in texId.values) a[i++] = v
            try { GLES20.glDeleteTextures(a.size, a, 0) } catch (t: Throwable) { AppLog.e(tag, "flat: delete tex err " + t.message, t) }
        }
        texId.clear(); texW.clear(); texH.clear()
    }

    /**
     * 18d：应用运行时切换（换装/档位/姿势）。GL 线程调用。
     *  - 换 code：释放旧贴图/mask → 重新 load bundle（旧 bundle 引用置空后由 GC 释放）→ init()；失败则尝试恢复旧套（保持旧套显示并记日志），恢复也失败才置 initErr 交宿主回退 WebView。
     *  - 仅 tier/pose：复用 bundle+贴图，只重建 evaluator/scene/几何。
     */
    private fun applySwitch() {
        val nCode = wantCode ?: curCode
        val nTier = if (wantTier >= 0) wantTier else curTier
        var nPose = if (wantPose >= 0) wantPose else curPose
        val oldCode = curCode; val oldTier = curTier; val oldPose = curPose
        val t0 = SystemClock.uptimeMillis()
        val hadGl = inited
        val codeChanged = nCode != oldCode
        // EX-task44（PC 11077-11109 tier 变化）：!isReaction → getStandbyTimeline(init) 新随机 pose + playStandbyTimeline（同一 evaluator 平滑接管）；
        // isReaction → 只换 tier（koukando 已同步），pose 留到 endReaction；——不重建 evaluator/场景（平滑，无瞬切）
        val wPos = wantPose
        if (!codeChanged && nTier != oldTier && wPos < 0 && inited && eval != null && room) {
            val reaction = fukiReacting || reactStartMs > 0L
            if (reaction) {
                curTier = nTier; wantTier = -1
                AppLog.i(tag, "flatroom: tier -> " + nTier + " (reaction; PC: pose switch deferred to endReaction)")
                return
            }
            val np = if (poseRotate && !poseFixed) getStandbyTimeline(true) else nPose
            val r = eval?.switchStandbyPose(np, nTier) ?: 0
            curTier = nTier; curPose = np; wantTier = -1; wantPose = -1; wantCode = null
            if (r != 0) {
                AppLog.i(tag, "flatroom: tier -> " + nTier + " (from " + oldTier + "; PC 11077-11109 getStandbyTimeline(init) in-place switch)")
                if (np != oldPose) AppLog.i(tag, "flatroom: pose -> " + np + " (" + poseLabel(np, nTier) + "; tier change random (PC init: prev=-1); wait=" + stWaitMs + "ms; lotCt=" + stCt + "; base=" + stBase + "; prev=" + stPrev + "; list=[" + stListStr() + "])")
                if (poseRotate) { poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs; if (poseWasFrozen) poseWaitRemainMs = stWaitMs; poseScheduled = true; logStandbyWait("tier " + oldTier + "->" + nTier) }
                return
            }
            AppLog.w(tag, "flatroom: tier in-place pose switch FAIL → rebuild fallback (tier=" + nTier + " pose=" + np + ")")
            nPose = np
        }
        // EX-task44（PC createEmtObj 12304-12338）：换装 → getStandbyTimeline(init) 新随机 pose + 新 wait（新 evaluator）
        if (codeChanged && poseRotate && !poseFixed && wPos < 0) {
            nPose = getStandbyTimeline(true)
        }
        // 清理旧场景状态
        if (codeChanged) {
            releaseSceneGl()
            curBundle = null
            curTier = oldTier
            // 先切回旧 code 记录，便于失败恢复
        }
        eval = null; scene = null; all = emptyList(); drawOrder = IntArray(0); masks = emptyList()
        geomKey = ""; geomSig.clear(); geom.clear(); geomN.clear(); vbuf = null
        liveMaskPathKey = ""; lastMaskKey = 0; maskKeyValid = false; masksDrawn = false
        liveSteps = 0; evTick = 0; liveStartMs = 0; liveFails = 0; liveRebuilt = 0; liveMaskRedraw = 0
        inited = false; initErr = null; errLogged = false
        curCode = nCode; curTier = nTier; curPose = nPose
        wantCode = null; wantTier = -1; wantPose = -1
        // EX656：换套/换档/换姿势 → fuki tag/反应态作废（新 evaluator 的 begin 已清空 tag）
        fukiReacting = false; pendingFlatOps.clear()
        init()
        if (inited) {
            switchFail = null
            AppLog.i(tag, "flat: switch ok code=" + oldCode + "->" + curCode + " tier=" + oldTier + "->" + curTier + " pose=" + oldPose + "->" + curPose +
                " total=" + (SystemClock.uptimeMillis() - t0) + "ms live=" + (if (live) 1 else 0))
            // EX-PC-align（PC updateCurMot 11713/11732 _playTimeline(diffVal,1.0,500.0)）：换套后新 eval 的 loop 从 0 起；
            // R13 审计：500ms 淡入起点移到 **hide 起点**（watchFlatSuitSwitch hide 分支调 setFlatDiffWeight(1,500)）；
            // 这里只把新 eval 权重压到 0 保持到 hide（否则 applySwitch 在 elapsed 180–300ms 就淡入 → 起点偏早）。
            // tier/pose 切换不淡入（权重=1）。换装开始时的 334ms 淡出由 watchFlatSuitSwitch 调 setFlatDiffWeight(0,334)。
            if (codeChanged) {
                eval?.snapDiffWeight(0f)
                AppLog.i(tag, "flatroom: diff weight hold 0.00 until hide (PC: new loop starts 0; 500ms blend-in at hide start)")
            } else eval?.snapDiffWeight(1f)
            if (room) {
                if (curTier != oldTier) AppLog.i(tag, "flatroom: tier -> " + curTier + " (from " + oldTier + ")")
                if (curPose != oldPose || curCode != oldCode) AppLog.i(tag, "flatroom: pose -> " + "好感度" + (if (curTier <= 0) "C" else if (curTier == 1) "B" else "A") + "待機ポーズ" + (if (curPose < 10) "0" else "") + curPose)
                // EX-task44：换装（PC createEmtObj）→ 新 wait（新随机 pose 已选）；tier 变化仅重建回退路径到这里 → 重设 wait
                if (curCode != oldCode && poseRotate) {
                    poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs; if (poseWasFrozen) poseWaitRemainMs = stWaitMs; poseScheduled = true
                    logStandbyWait("code " + oldCode + "->" + curCode + " (PC createEmtObj new pose+wait)")
                } else if (curTier != oldTier && poseRotate) {
                    poseWaitNextMs = SystemClock.uptimeMillis() + stWaitMs; if (poseWasFrozen) poseWaitRemainMs = stWaitMs; poseScheduled = true
                    logStandbyWait("tier " + oldTier + "->" + curTier)
                }
            }
            return
        }
        // 失败：记录原因；尝试恢复旧套（保持旧套显示）
        val reason = initErr ?: "fail"
        val why = if (hadGl) "restore old " + oldCode else "no old to restore"
        switchFail = nCode + ": " + reason
        AppLog.e(tag, "flat: switch FAIL code=" + nCode + " tier=" + nTier + " pose=" + nPose + " reason=" + reason + " -> " + why)
        if (hadGl) {
            // 清掉失败残留（可能已创建部分贴图/mask）
            try { releaseSceneGl() } catch (t: Throwable) {}
            curBundle = null
            curCode = oldCode; curTier = oldTier; curPose = oldPose
            inited = false; initErr = null; errLogged = false
            init()
            if (inited) {
                AppLog.i(tag, "flat: switch restore ok code=" + curCode + " tier=" + curTier + " total=" + (SystemClock.uptimeMillis() - t0) + "ms (新套 " + nCode + " 加载失败，保持旧套)")
                return
            }
            // 恢复也失败 → 交宿主回退 WebView
            initErr = "switch(" + nCode + "): " + reason + " | restore(" + oldCode + "): " + (initErr ?: "fail")
            AppLog.e(tag, "flat: switch restore FAIL code=" + oldCode + " initErr=" + initErr)
        }
    }

    private fun updateLayout(w: Int, h: Int) {
        surfW = w
        surfH = h
        dpr = ctx.resources.displayMetrics.density
        val cssW = Math.floor(w / dpr.toDouble()).toFloat()
        val cssH = Math.floor(h / dpr.toDouble()).toFloat()
        canvasW = Math.round(cssW * dpr).toFloat()
        canvasH = Math.round(cssH * dpr).toFloat()
        val k = Math.min(cssW / 960f, cssH / 544f)
        screenScale = k / (1000f / 960f)
        // 18d-2b：baseScale / frameY 来自 --ei frame 预设（0.72/205、0.38/-52、0.45/205）；frameX/camZoom/拖拽走 uniform
        scalePx = frameBaseScale * screenScale * 1f * dpr
        ox = canvasW * 0.5f
        coordY = frameY * screenScale * dpr
        oy = canvasH * 0.5f + coordY
    }

    // 18d-2b：有效投影（相机/拖拽/取景叠在基础布局上；与官方页面同式）
    private fun effScale(): Float = scalePx * camZoom
    private fun effOx(): Float = ox + (frameX + charDxCss) * dpr
    private fun effOy(): Float = oy + (camDyCss + charDyCss) * dpr

    fun setFrameBase(scale: Float, dx: Float, dy: Float) {
        frameBaseScale = scale; frameX = dx; frameY = dy
        baseDirty = true
        charDxCss = 0f; charDyCss = 0f
        if (room) AppLog.i(tag, "flatroom: frame base -> s=" + scale + " dx=" + dx + " dy=" + dy + " (取景预设/复位)")
    }
    fun setDragLimit(m: Int) { dragMode = m.coerceIn(0, 2) }
    fun setCamera(zoom: Float, dyCss: Float) {
        val z = zoom.coerceIn(0.72f, 1.43f)
        if (Math.abs(z - camZoom) < 1e-4f && Math.abs(dyCss - camDyCss) < 0.05f) return
        camZoom = z; camDyCss = dyCss
        if (room) {
            val now = SystemClock.uptimeMillis()
            if (now - camLogAt >= 150L) {
                camLogAt = now
                AppLog.i(tag, "flatroom: camera zoom=" + String.format(java.util.Locale.US, "%.3f", z) + " camDy=" + String.format(java.util.Locale.US, "%.1f", dyCss) + " (CSS px; 背景轨同源)")
            }
        }
    }
    fun resetCamera() {
        charDxCss = 0f; charDyCss = 0f; bgDragCss = 0f; bgDragFromCss = 0f; bgDragMs = 0L; dragBaseX = 0f; dragBaseY = 0f
        camZoom = 1f; camDyCss = 0f; frameX = 0f; easeActive = false
        baseDirty = true
    }
    /** 换装面板开合：页面 setFrame(scale,dx,dy,ms,zTo) 的 flat 版（frameX/frameY/base 缓动；清拖动偏移；zoom 由宿主 skinCamScale 轨负责） */
    fun setFrameEase(scale: Float, dx: Float, dy: Float, ms: Long) {
        // EX660（用户反馈：进换装界面人物先跳一下再移动）：从**当前视觉位置**（帧位 + 拖拽位移）连续起步。
        // 旧实现先 charDx/Dy=0 再从 frameX/frameY 起步 → 拖过角色后开/关面板首帧把拖拽偏移吃掉（跳回）再缓动。
        // 有效投影：effOx = ox + (frameX+charDx)*dpr；effOy = oy(frameY) + (camDy+charDy)*dpr
        //   ⇒ 起始 frameX' = frameX + charDx；frameY' = frameY + charDy/screenScale（frameY 单位 = CSS/screenScale）
        val fromX = frameX + charDxCss
        val fromY = frameY + charDyCss / screenScale.coerceAtLeast(0.0001f)
        val dragX0 = charDxCss; val dragY0 = charDyCss
        // EX691：背景的横向拖拽跟随量要跟着同一条 easeOutSin 从 dragX0 慢慢回到 0，不能在这里瞬跳
        bgDragFromCss = dragX0; bgDragCss = dragX0; bgDragMs = ms.coerceAtLeast(1L)
        charDxCss = 0f; charDyCss = 0f; dragBaseX = 0f; dragBaseY = 0f
        easeFromX = fromX; easeFromY = fromY; easeFromBase = frameBaseScale
        easeToX = dx; easeToY = dy; easeToBase = scale
        easeT0 = SystemClock.uptimeMillis(); easeMs = ms.coerceAtLeast(1L); easeActive = true
        easeLogStage = 0
        baseDirty = true   // oy = canvasH/2 + frameY*screenScale*dpr 由 updateLayout 重算 → 起始帧即含折算后的 fromY
        if (room) AppLog.i(tag, "flatroom: frame ease start -> x=" + String.format(java.util.Locale.US, "%.1f", dx) + " y=" + dy + " s=" + scale + " / " + ms + "ms (easeOutSin; from x=" +
            String.format(java.util.Locale.US, "%.1f", fromX) + " y=" + String.format(java.util.Locale.US, "%.1f", fromY) +
            " [frameX=" + String.format(java.util.Locale.US, "%.1f", frameX) + "+dragX=" + String.format(java.util.Locale.US, "%.1f", dragX0) +
            ", frameY=" + String.format(java.util.Locale.US, "%.1f", frameY) + "+dragY/s=" + String.format(java.util.Locale.US, "%.1f", dragY0 / screenScale.coerceAtLeast(0.0001f)) +
            "]; drag cleared)")
    }
    private fun updateFrameEase() {
        if (!easeActive) return
        val k = ((SystemClock.uptimeMillis() - easeT0).toFloat() / easeMs.toFloat()).coerceIn(0f, 1f)
        val e = Math.sin(k * Math.PI / 2.0).toFloat()
        val fx = easeFromX + (easeToX - easeFromX) * e
        val fy = easeFromY + (easeToY - easeFromY) * e
        bgDragCss = bgDragFromCss * (1f - e)   // EX691：背景拖动跟随随缓动淡出（与角色同拍，不瞬跳）
        frameX = fx
        // frameY 进 oy（updateLayout）；变化时必须标 baseDirty，否则拖拽折算来的起始 y 要到 baseScale 变化那一帧才生效（首帧跳）
        if (Math.abs(fy - frameY) > 1e-4f) { frameY = fy; baseDirty = true }
        val bs = easeFromBase + (easeToBase - easeFromBase) * e
        if (Math.abs(bs - frameBaseScale) > 1e-4f) { frameBaseScale = bs; baseDirty = true }
        // Round6：缓动中间点日志（0.25/0.5/0.75）——screencap 有延迟抓不到中间帧时用数值证明是缓动不是瞬移
        if (room && easeLogStage < 3) {
            val th = 0.25f + 0.25f * easeLogStage
            if (k >= th) {
                easeLogStage++
                AppLog.i(tag, "flatroom: frame ease mid k=" + String.format(java.util.Locale.US, "%.2f", k) + " e=" + String.format(java.util.Locale.US, "%.2f", e) +
                    " x=" + String.format(java.util.Locale.US, "%.1f", frameX) + " (dev " + String.format(java.util.Locale.US, "%.0f", frameX * dpr) + ") y=" + String.format(java.util.Locale.US, "%.1f", frameY) +
                    " s=" + String.format(java.util.Locale.US, "%.3f", bs))
            }
        }
        if (k >= 1f) {
            easeActive = false
            frameX = easeToX; frameY = easeToY; frameBaseScale = easeToBase; baseDirty = true
            if (room) AppLog.i(tag, "flatroom: frame ease end x=" + String.format(java.util.Locale.US, "%.1f", frameX) + " y=" + frameY + " s=" + frameBaseScale + " (costume cam ease 完成)")
        }
    }
    fun dragBegin() {
        dragBaseX = charDxCss; dragBaseY = charDyCss
        dragBaseCx = canvasW * 0.5f / dpr + frameX + charDxCss
        dragBaseCy = canvasH * 0.5f / dpr + frameY * screenScale + camDyCss + charDyCss
    }
    /** 拖动增量（CSS px）→ 夹取后返回实际生效位移（CSS px），同官方 __dyn.dragChar */
    @Synchronized fun dragBy(dx: Float, dy: Float): FloatArray {
        if (easeActive) return floatArrayOf(0f, 0f)
        val x0 = charDxCss; val y0 = charDyCss
        charDxCss += dx; charDyCss += dy
        val wCss = canvasW / dpr; val hCss = canvasH / dpr
        if (dragMode == 1) {
            val mx = wCss * 0.40f; val upY = -hCss * 0.80f; val downY = hCss * 0.05f
            charDxCss = charDxCss.coerceIn(-mx, mx)
            val lowY = upY - camDyCss; val highY = downY - camDyCss
            charDyCss = charDyCss.coerceIn(lowY, highY)
        } else if (dragMode == 2) {
            val cx = dragBaseCx + (charDxCss - dragBaseX); val cy = dragBaseCy + (charDyCss - dragBaseY)
            val loX = 0.15f * wCss; val hiX = 0.85f * wCss; val loY = 0.10f * hCss; val hiY = 0.90f * hCss
            if (cx < loX) charDxCss += loX - cx
            if (cx > hiX) charDxCss -= cx - hiX
            if (cy < loY) charDyCss += loY - cy
            if (cy > hiY) charDyCss -= cy - hiY
        }
        return floatArrayOf(charDxCss - x0, charDyCss - y0)
    }
    fun dragPos(): FloatArray = floatArrayOf(charDxCss, charDyCss)
    /** EX690：角色当前横向拖动的**舞台 px**（供背景跟随；charDxCss 是 CSS px，按 960/画面 CSS 宽换算） */
    @Synchronized fun dragStageX(): Float {
        val cssW = (canvasW / dpr).coerceAtLeast(1f)
        return (charDxCss + bgDragCss) * 960f / cssW
    }
    // ---- EX660：--ei armtrace 1 手臂/selector 逐 tick 采样 + 1 tick 跳变检测（诊断“动作有时跳变/手臂放下过程”）----
    @Volatile var armTraceOn: Boolean = false
    private var armTraceTick = -1
    private var armTraceLast: FloatArray? = null
    private var armTraceN = 0
    private fun traceArm() {
        val ev = eval ?: return
        val t = ev.currentTick()
        if (t == armTraceTick) return
        armTraceTick = t
        val at = ev.debugVar("arm_type"); val fa = ev.debugVar("fade_a"); val fb = ev.debugVar("fade_b")
        val fc = ev.debugVar("fade_c"); val fd = ev.debugVar("fade_d"); val fe = ev.debugVar("fade_e")
        val ar = ev.debugVar("ARM_R"); val al = ev.debugVar("ARM_L"); val act = ev.debugVar("act_sp")
        var jump = ""
        val last = armTraceLast
        if (last != null) {
            val dar = ar - last[3]; val dal = al - last[4]; val dfa = fa - last[1]; val dfb = fb - last[2]; val dat = at - last[0]
            if (Math.abs(dar) > 6f || Math.abs(dal) > 6f || Math.abs(dfa) > 0.55f || Math.abs(dfb) > 0.55f || Math.abs(dat) > 0.5f) {
                jump = " JUMP? dARM_R=" + f2(dar) + " dARM_L=" + f2(dal) + " dfade_a=" + f2(dfa) + " dfade_b=" + f2(dfb) + " darm_type=" + f2(dat)
            }
        }
        armTraceLast = floatArrayOf(at, fa, fb, ar, al)
        if (jump.isNotEmpty() || (t % 2) == 0) {
            armTraceN++
            AppLog.i(tag, "flatroom: arm t=" + t + " arm_type=" + f2(at) + " fade_a=" + f2(fa) + " fade_b=" + f2(fb) + " fade_c=" + f2(fc) + " fade_d=" + f2(fd) + " fade_e=" + f2(fe) +
                " ARM_R=" + f2(ar) + " ARM_L=" + f2(al) + " act_sp=" + f2(act) + jump)
        }
    }
    private fun f2(x: Float) = String.format(java.util.Locale.US, "%.2f", x)

    // EX655/EX665：口型 face_talk（StageRenderer.emitFukiTalk → onFukiTalk → 这里 → FlatEval.setTalk；下一 tick 生效不丢）
    // ① ev==null（loading 期 / eval 尚未建）不再丢弃：写入 pendingTalk，live 首 tick flushPendingTalk 应用。
    // flatlive=0 静态调试：eval 在非 live 路径不保留（evaluate 一次性），setTalk 只写 talkVal 不重算场景 → 口型仅 live（文档记）。
    private var talkLogN = 0
    private var talkLogLast = -1f
    private var talkLogAt = 0L
    @Volatile private var pendingTalk = Float.NaN
    private var pendingTalkLogN = 0
    private var staticTalkLogN = 0
    /** EX665 调试：--ei flattalk X（X/100 → face_talk 覆盖；NaN=不用）、--ei flatmouth N（face_mouth 覆盖；-1=不用） */
    @Volatile private var talkOv = Float.NaN
    @Volatile private var mouthOv = -1
    fun setTalkOverride(talk: Float, mouth: Int) {
        talkOv = talk; mouthOv = mouth
        val ev = eval
        if (ev != null) { if (!talk.isNaN()) ev.talkOverride = talk; ev.mouthOverride = mouth }
        if (room) AppLog.i(tag, "flatroom: talk override talk=" + (if (talk.isNaN()) "off" else String.format(java.util.Locale.US, "%.2f", talk)) +
            " mouth=" + (if (mouth < 0) "off" else mouth.toString()) + " (调试覆盖；口型 ④ mesh 逐帧用)")
    }
    fun setTalk(v: Float) {
        val ev = eval
        if (ev == null) {
            if (!live) {
                // 静态调试（--ei flatlive 0）：非 live 路径 eval 不保留（evaluate 一次性）、也不逐帧重算 →
                // 口型仅 live（默认）；这里只记一行以防误判"丢 talk"。
                if (room && staticTalkLogN < 4) {
                    staticTalkLogN++
                    AppLog.i(tag, "flatroom: talk stored v=" + String.format(java.util.Locale.US, "%.2f", v) +
                        " (flatlive=0 静态：不重算场景 → 口型仅 live；文档已记)")
                }
                return
            }
            pendingTalk = v
            if (room && pendingTalkLogN < 4) {
                pendingTalkLogN++
                AppLog.i(tag, "flatroom: talk pending (eval not ready → queued for first live tick) v=" +
                    String.format(java.util.Locale.US, "%.2f", v))
            }
            return
        }
        applyTalk(ev, v)
    }
    /** live 首 tick（eval 就绪后）把排队的第一句口型值应用掉，不丢首句。 */
    private fun flushPendingTalk() {
        val ev = eval ?: return
        val p = pendingTalk
        if (p.isNaN()) return
        pendingTalk = Float.NaN
        if (room) AppLog.i(tag, "flatroom: talk pending applied on first tick v=" + String.format(java.util.Locale.US, "%.2f", p))
        applyTalk(ev, p)
    }
    private fun applyTalk(ev: FlatEvaluator, v: Float) {
        ev.setTalk(v)
        if (!room) return
        if (!live) {
            if (staticTalkLogN < 3) {
                staticTalkLogN++
                AppLog.i(tag, "flatroom: talk stored v=" + String.format(java.util.Locale.US, "%.2f", v) +
                    " (flatlive=0 静态调试不重算场景 → 口型仅 live；文档已记)")
            }
            return
        }
        if (v == 0f) {
            if (talkLogLast != 0f) AppLog.i(tag, "flatroom: talk v=0.00 (mouth close)")
            talkLogLast = 0f
            talkLogN = 0
            talkLogAt = SystemClock.uptimeMillis()
            return
        }
        // 限流：每句前 3 次 + 值变化>0.1（且间隔 ≥60ms），别刷屏
        val now = SystemClock.uptimeMillis()
        if (talkLogN < 3 || (Math.abs(v - talkLogLast) > 0.1f && now - talkLogAt >= 60L)) {
            if (talkLogN >= 3 && now - talkLogAt < 60L) return
            talkLogN++
            talkLogLast = v
            talkLogAt = now
            AppLog.i(tag, "flatroom: talk v=" + String.format(java.util.Locale.US, "%.2f", v) + " (#" + talkLogN + "; face_talk → flat)")
        }
    }

    /** Round5 M1：气泡偏移（舞台 px）——与官方页面 __native.charOffset 同口径：dy=(CAM_Y+charDy)/k、dx=charDx/k（不含取景基准） */
    fun fukiOffsetStage(): FloatArray? {
        if (surfW <= 0 || surfH <= 0) return null
        val k = Math.min(surfW / 960f, surfH / 544f)
        if (k <= 0f) return null
        return floatArrayOf(charDxCss / k, (camDyCss + charDyCss) / k)
    }

    private fun invMat(a: FloatArray): FloatArray? {
        val det = a[0] * a[3] - a[1] * a[2]
        if (Math.abs(det) < 1e-12f) return null
        val i0 = a[3] / det
        val i1 = -a[1] / det
        val i2 = -a[2] / det
        val i3 = a[0] / det
        return floatArrayOf(i0, i1, i2, i3, -(i0 * a[4] + i1 * a[5]), -(i2 * a[4] + i3 * a[5]))
    }

    private fun buildGeom(i: Int): FloatArray? {
        val s = all[i]
        val chain = s.chain
        val rawDiv = if (chain.isEmpty()) 1 else chain.maxOf { it.division }
        val div = (if (live) minOf(rawDiv, liveMaxDiv) else rawDiv).coerceIn(1, 20)
        val stride = div + 1
        val tw = (texW[s.slot] ?: 1).toFloat()
        val th = (texH[s.slot] ?: 1).toFloat()
        val u0 = s.uv[0] / tw
        val v0 = s.uv[1] / th
        val u1 = (s.uv[0] + s.uv[2]) / tw
        val v1 = (s.uv[1] + s.uv[3]) / th
        val cr = s.color[0]
        val cg = s.color[1]
        val cb = s.color[2]
        // 透明度：层 opacity（含父级继承与 opa）× 颜色 alpha；blank 形状同式（add_mask opa=0 → 遮罩不贡献）
        val ca = (s.opacity * s.color[3]).coerceIn(0f, 1f)
        val invs = arrayOfNulls<FloatArray>(chain.size)
        for (k in chain.indices) {
            val e = chain[k]
            if (e.patch.domain != null) invs[k] = invMat(e.transform)
        }
        val grid = FloatArray(stride * stride * 4)
        val w0 = s.world[0]
        val w1 = s.world[1]
        val w2 = s.world[2]
        val w3 = s.world[3]
        val w4 = s.world[4]
        val w5 = s.world[5]
        for (iy in 0 until stride) {
            val v = iy.toFloat() / div
            for (ix in 0 until stride) {
                val u = ix.toFloat() / div
                val lx = s.cx + (u - 0.5f) * s.w
                val ly = s.cy + (v - 0.5f) * s.h
                var wx = w0 * lx + w1 * ly + w4
                var wy = w2 * lx + w3 * ly + w5
                for (k in chain.indices.reversed()) {
                    val e = chain[k]
                    val dom = e.patch.domain ?: continue
                    val inv = invs[k] ?: continue
                    val clx = inv[0] * wx + inv[1] * wy + inv[4]
                    val cly = inv[2] * wx + inv[3] * wy + inv[5]
                    val su = (clx - dom[0]) / dom[2]
                    val sv = (cly - dom[1]) / dom[3]
                    val a = 1f - su
                    val bu0 = a * a * a
                    val bu1 = 3f * a * a * su
                    val bu2 = 3f * a * su * su
                    val bu3 = su * su * su
                    val b = 1f - sv
                    val bv0 = b * b * b
                    val bv1 = 3f * b * b * sv
                    val bv2 = 3f * b * sv * sv
                    val bv3 = sv * sv * sv
                    val cp = e.patch.cp
                    var qx = 0f
                    var qy = 0f
                    // 行 0
                    var wgt = bv0 * bu0; qx += cp[0] * wgt; qy += cp[1] * wgt
                    wgt = bv0 * bu1; qx += cp[2] * wgt; qy += cp[3] * wgt
                    wgt = bv0 * bu2; qx += cp[4] * wgt; qy += cp[5] * wgt
                    wgt = bv0 * bu3; qx += cp[6] * wgt; qy += cp[7] * wgt
                    // 行 1
                    wgt = bv1 * bu0; qx += cp[8] * wgt; qy += cp[9] * wgt
                    wgt = bv1 * bu1; qx += cp[10] * wgt; qy += cp[11] * wgt
                    wgt = bv1 * bu2; qx += cp[12] * wgt; qy += cp[13] * wgt
                    wgt = bv1 * bu3; qx += cp[14] * wgt; qy += cp[15] * wgt
                    // 行 2
                    wgt = bv2 * bu0; qx += cp[16] * wgt; qy += cp[17] * wgt
                    wgt = bv2 * bu1; qx += cp[18] * wgt; qy += cp[19] * wgt
                    wgt = bv2 * bu2; qx += cp[20] * wgt; qy += cp[21] * wgt
                    wgt = bv2 * bu3; qx += cp[22] * wgt; qy += cp[23] * wgt
                    // 行 3
                    wgt = bv3 * bu0; qx += cp[24] * wgt; qy += cp[25] * wgt
                    wgt = bv3 * bu1; qx += cp[26] * wgt; qy += cp[27] * wgt
                    wgt = bv3 * bu2; qx += cp[28] * wgt; qy += cp[29] * wgt
                    wgt = bv3 * bu3; qx += cp[30] * wgt; qy += cp[31] * wgt
                    val l2x = dom[0] + qx * dom[2]
                    val l2y = dom[1] + qy * dom[3]
                    val t = e.transform
                    wx = t[0] * l2x + t[1] * l2y + t[4]
                    wy = t[2] * l2x + t[3] * l2y + t[5]
                }
                // 18d-2b：记录模型空间内容包围盒（供 flat 角色包围盒日志；不含相机/拖拽，日志时用有效投影换算）
                if (wx < mdlMinX) mdlMinX = wx
                if (wx > mdlMaxX) mdlMaxX = wx
                if (wy < mdlMinY) mdlMinY = wy
                if (wy > mdlMaxY) mdlMaxY = wy
                val o = (iy * stride + ix) * 4
                grid[o] = ox + wx * scalePx
                grid[o + 1] = oy + wy * scalePx
                grid[o + 2] = u0 + (u1 - u0) * u
                grid[o + 3] = v0 + (v1 - v0) * v
            }
        }
        val arr = FloatArray(div * div * 6 * 8)
        var p = 0
        fun emit(g: Int) {
            arr[p] = grid[g]; arr[p + 1] = grid[g + 1]; arr[p + 2] = grid[g + 2]; arr[p + 3] = grid[g + 3]
            arr[p + 4] = cr; arr[p + 5] = cg; arr[p + 6] = cb; arr[p + 7] = ca
            p += 8
        }
        for (iy in 0 until div) {
            for (ix in 0 until div) {
                val tl = (iy * stride + ix) * 4
                val tr = tl + 4
                val bl = ((iy + 1) * stride + ix) * 4
                val br = bl + 4
                emit(tl); emit(bl); emit(tr)
                emit(tr); emit(bl); emit(br)
            }
        }
        return arr
    }

    /** 18e-opt：几何签名（变换/quad/UV/颜色/链 patch+domain+division）；相同则复用上帧顶点，不重建。 */
    private fun geomSigOf(s: FlatEvaluator.Sprite): Long {
        var h = 1469598103934665603L
        fun mix(f: Float) {
            h = (h xor (java.lang.Float.floatToRawIntBits(f).toLong() and 0xffffffffL)) * 1099511628211L
        }
        for (k in 0..5) mix(s.world[k])
        mix(s.cx); mix(s.cy); mix(s.w); mix(s.h)
        for (k in 0..3) mix(s.uv[k])
        for (k in 0..3) mix(s.color[k])
        mix(s.opacity)
        val ch = s.chain
        h = (h xor ch.size.toLong()) * 1099511628211L
        for (e in ch) {
            for (k in 0..5) mix(e.transform[k])
            val d = e.patch.domain
            if (d != null) for (k in 0..3) mix(d[k]) else { mix(0f); mix(0f); mix(0f); mix(0f) }
            for (k in 0..31) mix(e.patch.cp[k])
            h = (h xor e.division.toLong()) * 1099511628211L
        }
        return h
    }

    /**
     * 18e-opt：只构建真正用到的 sprite（drawOrder ∪ mask sources；605 个 blank 形状大多不画也不入 mask → 原先白建）。
     * live：签名不变则复用上帧顶点（增量）；static/flatview：全量重建（路径不变，逐字节回归）。
     */
    private fun rebuildGeometry() {
        val t0 = SystemClock.uptimeMillis()
        mdlMinX = Float.MAX_VALUE; mdlMaxX = -Float.MAX_VALUE
        mdlMinY = Float.MAX_VALUE; mdlMaxY = -Float.MAX_VALUE
        val need = BooleanArray(all.size)
        for (i in drawOrder) if (i >= 0 && i < need.size) need[i] = true
        for (m in masks) for (si in m.sources) if (si >= 0 && si < need.size) need[si] = true
        var rebuilt = 0
        if (!live) {
            geom.clear(); geomN.clear(); geomSig.clear()
            var maxFloats = 0
            for (i in all.indices) {
                if (!need[i]) continue
                val a = buildGeom(i) ?: continue
                geom[i] = a
                geomN[i] = a.size / 8
                if (a.size > maxFloats) maxFloats = a.size
            }
            if (maxFloats > 0) {
                vbuf = ByteBuffer.allocateDirect(maxFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            }
            liveRebuilt = rebuilt
            buildMs = SystemClock.uptimeMillis() - t0
            return
        }
        var cap = vbuf?.capacity() ?: 0
        var maxFloats = cap
        for (i in all.indices) {
            if (!need[i]) continue
            val s = all[i]
            val sig = geomSigOf(s)
            val old = geom[i]
            if (old != null && geomSig[i] == sig) continue
            val a = buildGeom(i) ?: continue
            geom[i] = a
            geomN[i] = a.size / 8
            geomSig[i] = sig
            rebuilt++
            if (a.size > maxFloats) maxFloats = a.size
        }
        if (maxFloats > cap) {
            vbuf = ByteBuffer.allocateDirect(maxFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
        liveRebuilt = rebuilt
        buildMs = SystemClock.uptimeMillis() - t0
    }

    /** 18e-opt：mask 依赖签名（源 sprite + 被遮 sprite 的几何签名）→ 不变则复用 masksDrawn。 */
    private fun computeMaskKey(): Long {
        var h = 1469598103934665603L
        fun mix(v: Long) { h = (h xor v) * 1099511628211L }
        mix(masks.size.toLong())
        for (mi in masks.indices) {
            val m = masks[mi]
            mix(m.sources.size.toLong())
            for (si in m.sources) {
                mix(si.toLong())
                mix(geomSig[si] ?: 0L)
            }
            for (i in all.indices) {
                if (all[i].maskIndex == mi) {
                    mix(i.toLong())
                    mix(geomSig[i] ?: 0L)
                }
            }
        }
        return h
    }

    private fun releaseMasks() {
        for (i in maskFbo.indices) if (maskFbo[i] != 0) GLES20.glDeleteFramebuffers(1, maskFbo, i)
        for (i in maskTex.indices) if (maskTex[i] != 0) GLES20.glDeleteTextures(1, maskTex, i)
        maskFbo = IntArray(0)
        maskTex = IntArray(0)
        maskReady = false
        masksDrawn = false
    }

    private fun setupMasks() {
        releaseMasks()
        if (masks.isEmpty()) { maskReady = true; return }
        val fb = IntArray(masks.size)
        val tx = IntArray(masks.size)
        var ok = true
        for (i in masks.indices) {
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, surfW, surfH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val f = IntArray(1)
            GLES20.glGenFramebuffers(1, f, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, id[0], 0)
            val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                AppLog.w(tag, "flat: mask FBO incomplete st=0x" + Integer.toHexString(st) + " size=" + surfW + "x" + surfH)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                ok = false
                break
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            fb[i] = f[0]
            tx[i] = id[0]
        }
        if (!ok) {
            for (i in fb.indices) if (fb[i] != 0) GLES20.glDeleteFramebuffers(1, fb, i)
            for (i in tx.indices) if (tx[i] != 0) GLES20.glDeleteTextures(1, tx, i)
            maskReady = false
            AppLog.w(tag, "flat: masks disabled (FBO unavailable)")
            return
        }
        maskFbo = fb
        maskTex = tx
        maskReady = true
    }

    private fun bindAndDraw(idx: Int, useMask: Boolean, maskUnitTex: Int): Boolean {
        val arr = geom[idx] ?: return false
        val n = geomN[idx] ?: return false
        val b = vbuf ?: return false
        if (arr.size > b.capacity()) return false
        val s = all[idx]
        val tex = if (s.kind == 1) whiteTex else (texId[s.slot] ?: whiteTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        if (useMask) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskUnitTex)
            GLES20.glUniform1i(uMask, 1)
            GLES20.glUniform1f(uUseMask, 1f)
        } else {
            GLES20.glUniform1f(uUseMask, 0f)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        b.clear()
        b.put(arr)
        b.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 32, b)
        GLES20.glEnableVertexAttribArray(aPos)
        b.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 32, b)
        GLES20.glEnableVertexAttribArray(aUV)
        b.position(4)
        GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_FLOAT, false, 32, b)
        GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, n)
        return true
    }

    /** 在 StageRenderer 的 GL 线程调用；surfW/surfH 为 GLSurfaceView 的物理像素尺寸。 */
    /** 18d-3：flat 角色包围盒（模型内容 bbox → 有效投影 → 舞台坐标），变化时打日志（供 accept 脚本用） */
    private fun logFlatBBoxIfNeeded() {
        if (!room || surfW <= 0 || surfH <= 0 || all.isEmpty()) return
        val k = Math.min(surfW / 960f, surfH / 544f)
        if (k <= 0f) return
        val offX = (surfW - 960f * k) / 2f
        val offY = (surfH - 544f * k) / 2f
        // 角色可见内容 bbox：当前绘制 sprites（kind=0 且不透明）的 quad 角点经 world 变换 → 模型坐标（与页面 charaBounds 同口径）
        var mnx = Float.MAX_VALUE; var mxx = -Float.MAX_VALUE
        var mny = Float.MAX_VALUE; var mxy = -Float.MAX_VALUE
        for (idx in drawOrder) {
            if (idx < 0 || idx >= all.size) continue
            val sp = all[idx]
            if (sp.kind != 0 || sp.opacity * sp.color[3] <= 0f) continue
            val hw = sp.w * 0.5f; val hh = sp.h * 0.5f
            val lx0 = sp.cx - hw; val lx1 = sp.cx + hw; val ly0 = sp.cy - hh; val ly1 = sp.cy + hh
            for (cx in 0..1) for (cy in 0..1) {
                val lx = if (cx == 0) lx0 else lx1
                val ly = if (cy == 0) ly0 else ly1
                val px = sp.world[0] * lx + sp.world[1] * ly + sp.world[4]
                val py = sp.world[2] * lx + sp.world[3] * ly + sp.world[5]
                if (px < mnx) mnx = px
                if (px > mxx) mxx = px
                if (py < mny) mny = py
                if (py > mxy) mxy = py
            }
        }
        if (mxx <= mnx || mxy <= mny) return
        val s = effScale(); val ex = effOx(); val ey = effOy()
        val yMax = (surfH - offY) / k
        val sx0 = ((ex + mnx * s - offX) / k).coerceIn(0f, 960f)
        val sx1 = ((ex + mxx * s - offX) / k).coerceIn(0f, 960f)
        val sy0 = ((ey + mny * s - offY) / k).coerceIn(0f, yMax)
        val sy1 = ((ey + mxy * s - offY) / k).coerceIn(0f, yMax)
        if (sx1 <= sx0 || sy1 <= sy0) return
        val key = curCode + "|" + curTier + "|" + curPose + "|" + Math.round(sx0 / 4f) + "," + Math.round(sy0 / 4f) + "," + Math.round(sx1 / 4f) + "," + Math.round(sy1 / 4f) + "|" + Math.round(camZoom * 50f) + "|" + Math.round((frameX + charDxCss) / 3f) + "|" + Math.round((camDyCss + charDyCss) / 3f)
        val now = SystemClock.uptimeMillis()
        if (key != bboxLogKey && now - bboxLogAt >= 250L) {
            bboxLogKey = key; bboxLogAt = now
            AppLog.i(tag, "skinship: flat 角色包围盒 stage=" + sx0.toInt() + "," + sy0.toInt() + " - " + sx1.toInt() + "," + sy1.toInt() +
                " (w=" + (sx1 - sx0).toInt() + " h=" + (sy1 - sy0).toInt() + " density=" + dpr + "; code=" + curCode + " pose=" + curPose +
                " effScale=" + String.format(java.util.Locale.US, "%.4f", s) + " effOrigin=(" + String.format(java.util.Locale.US, "%.1f", ex) + "," + String.format(java.util.Locale.US, "%.1f", ey) + "))")
        }
    }

    fun draw(w: Int, h: Int) {
        if (initErr != null) {
            if (!errLogged) { errLogged = true; AppLog.e(tag, "flat: draw skipped initErr=" + initErr) }
            // flatroom：失败时不碰房间画面（保留 GL 房间；由宿主回退显示 WebView 角色）
            if (!room) {
                GLES20.glClearColor(bg, bg, bg, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
            return
        }
        if (w <= 0 || h <= 0) return
        // EX-task44/R18：初始待机姿势须在 init 之前（prepare() 也会先调 seedInitialPose；这里兜底非 prepare 路径）
        seedInitialPose()
        // 18d-2b：换装面板/相机缓动 + 取景 base 变更（先于切场景/布局；base 变更 → 几何全部重建 + mask 重画）
        updateFrameEase()
        if (baseDirty) {
            updateLayout(w, h)
            geom.clear(); geomN.clear(); geomSig.clear()
            geomKey = ""
            masksDrawn = false
            maskKeyValid = false
            baseDirty = false
        }
        // 18d：运行时切换（换装/档位/姿势）——request* 在 UI 线程置位，GL 线程在此应用
        if (wantCode != null || wantTier >= 0 || wantPose >= 0) {
            updateLayout(w, h)
            applySwitch()
        }
        if (!inited) {
            // 物理锚点/布局需要 surf 尺寸 → 先算 layout 再 init（init 内用 scalePx/coordY）
            updateLayout(w, h)
            init()
        }
        if (!inited || scene == null) return
        // EX656（R2）：fuki 标签/反应指令（UI 线程入队）→ GL 线程在此执行（先于 poseRotate/layout/stepOne；
        // 保证 beginFlatFuki 的 fukiReacting=1 先于本帧轮换判断，且 uioverlay=0 首帧标签先入队也不会被晚到的 reset 清掉）
        drainFlatOps()
        // EX665：eval 就绪后把 loading 期排队的口型值应用掉（live 首 tick；不丢首句）
        flushPendingTalk()
        val t0 = System.nanoTime()
        if (w != surfW || h != surfH || geomKey.isEmpty()) {
            updateLayout(w, h)
            geomKey = w.toString() + "x" + h
            rebuildGeometry()
            setupMasks()
            AppLog.i(tag, "flat: layout surf=" + w + "x" + h + " canvas=" + canvasW + "x" + canvasH +
                " dpr=" + dpr + " scale=" + String.format("%.4f", scalePx) +
                " origin=(" + String.format("%.1f", ox) + "," + String.format("%.1f", oy) + ")" +
                " geom=" + geom.size + " build=" + buildMs + "ms masks=" + masks.size + " maskReady=" + maskReady +
                " bg=" + Math.round(bg * 255f) + (if (room) " room=1(noClear)" else ""))
        }
        // 18d-2b：有效投影（相机/拖拽/取景）→ uCam；变化则 mask FBO 按新 uCam 重画；并按需打 flat 包围盒日志
        logFlatBBoxIfNeeded()
        val camZ = camZoom
        val camTx = effOx() - camZ * ox
        val camTy = effOy() - camZ * oy
        if (Math.abs(camZ - lastCamZ) > 1e-5f || Math.abs(camTx - lastCamTx) > 0.05f || Math.abs(camTy - lastCamTy) > 0.05f) {
            lastCamZ = camZ; lastCamTx = camTx; lastCamTy = camTy
            masksDrawn = false
        }
        // 18d-1c：待机姿势轮换（live 房间；反应期间顺延；--ei flatpose 固定/--ei flatlivestop 关闭）
        if (poseRotate) {
            maybeRotatePose()
            if (wantPose >= 0) applySwitch()
        }
        // 18e roomLive：每帧推进 1 tick（stepOne）→ 重求场景 → 重建几何（tick 变）→ mask 每 tick 重画（FBO 复用）
        var liveEvalMs = 0L
        var liveGeomMs = 0L
        if (live) {
            val ev = eval
            if (ev != null) {
                try {
                    // EX665：flick diff（7 条）幂等开始 + 每帧 pollingTracking（权重先于 stepOne 的 refreshEv 生效）
                    ev.beginFlickDiffs()
                    pollFlick(ev)
                    val te0 = System.nanoTime()
                    liveSteps = 0
                    if (liveStop <= 0 || evTick < liveStop) {
                        if (clockOn) {
                            // 18e-opt：--ei flatclock 1 墙钟兜底（60fps 目标，单帧最多追 4 tick）；默认 tick=frame 保持确定性
                            val nowMs = SystemClock.uptimeMillis()
                            if (liveStartMs == 0L) liveStartMs = nowMs
                            val target = ((nowMs - liveStartMs) * 60L / 1000L).toInt()
                            var steps = (target - evTick).coerceIn(0, 4)
                            if (liveStop > 0) steps = minOf(steps, liveStop - evTick)
                            while (steps-- > 0) { ev.stepOne(); evTick++; liveSteps++ }
                        } else {
                            var steps = 1
                            if (liveStop > 0) steps = minOf(steps, liveStop - evTick)
                            while (steps-- > 0) { ev.stepOne(); evTick++; liveSteps++ }
                        }
                    }
                    // 18d-2a：反应微动（6 帧×100ms；k=1-gi/5；结束回 idle）——每帧注入 evaluator ev（GL 线程）
                    if (reactStartMs > 0L) {
                        val el = (SystemClock.uptimeMillis() - reactStartMs).toFloat()
                        val gi = (el / 100f).toInt()
                        if (gi >= 6) {
                            ev.setReaction("", 0f)
                            reactZone = ""; reactStartMs = 0L
                            AppLog.i(tag, "flat: react end (idle)")
                        } else {
                            ev.setReaction(reactZone, 1f - gi / 5f)
                        }
                    }
                    val te1 = System.nanoTime()
                    // 18e-opt：liveStop 冻结/墙钟无步进帧（steps=0 且已到 stop）→ 复用上帧场景，不重算 walk/几何/mask
                    val frozen = liveSteps == 0 && liveStop > 0 && evTick >= liveStop && scene != null
                    if (!frozen) {
                        val res = ev.evaluateScene(evTick, false)
                        scene = res; all = res.all; drawOrder = res.draw
                        masks = res.masks
                    }
                    val te2 = System.nanoTime()
                    liveStepMs = (te1 - te0) / 1_000_000L
                    liveSceneMs = (te2 - te1) / 1_000_000L
                    val tg0 = System.nanoTime()
                    if (!frozen) rebuildGeometry()
                    // 18e-opt：mask FBO 按 key（owner 路径）重建，不只按数量；mask 按需（源/被遮 sprite 几何签名不变复用）
                    if (liveSteps > 0 && !frozen) {
                        val pathKey = masks.joinToString("|") { it.owner }
                        if (pathKey != liveMaskPathKey || masks.size != maskFbo.size || masks.size != maskTex.size) {
                            if (masks.size != maskFbo.size || masks.size != maskTex.size) setupMasks()
                            liveMaskPathKey = pathKey
                            masksDrawn = false
                            maskKeyValid = false
                        }
                        val mk = computeMaskKey()
                        if (!maskKeyValid || mk != lastMaskKey || !maskReady) {
                            masksDrawn = false
                            lastMaskKey = mk
                            maskKeyValid = true
                        }
                    }
                    liveGeomMs = (System.nanoTime() - tg0) / 1_000_000L
                    liveFails = 0
                } catch (t: Throwable) {
                    // 18e-opt P1（reviewer）：live 连续异常 ≥3 帧 → failed → 宿主回退 WebView
                    liveFails++
                    if (liveFails <= 3) AppLog.e(tag, "flat: live err #" + liveFails + " " + t.javaClass.simpleName + ": " + t.message, t)
                    if (liveFails >= 3 && initErr == null) {
                        initErr = "live: " + t.javaClass.simpleName + ": " + t.message
                        AppLog.e(tag, "flat: live fail x" + liveFails + " → failed → fallback WebView")
                    }
                }
            }
        }
        frames++
        if (armTraceOn) traceArm()
        sampleResetVars()
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glViewport(0, 0, w, h)
        if (!room) {
            GLES20.glClearColor(bg, bg, bg, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        GLES20.glUseProgram(prog)
        GLES20.glUniform2f(uSurface, w.toFloat(), h.toFloat())
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1i(uMask, 1)
        GLES20.glUniform3f(uCam, camZ, camTx, camTy)   // 18d-2b：相机/拖拽/取景（顶点 uniform，mask 与主 pass 同变换）
        var drawCalls = 0
        var verts = 0
        val tm0 = System.nanoTime()
        val doMask = maskReady && masks.isNotEmpty() && !masksDrawn
        if (doMask) {
            for (mi in masks.indices) {
                val fbo = maskFbo[mi]
                if (fbo == 0) continue
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
                GLES20.glViewport(0, 0, w, h)
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUniform1f(uMode, 1f)
                GLES20.glUniform1f(uUseMask, 0f)
                for (si in masks[mi].sources) {
                    if (bindAndDraw(si, false, 0)) { drawCalls++; verts += geomN[si] ?: 0 }
                }
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUniform2f(uSurface, w.toFloat(), h.toFloat())
            masksDrawn = true // 静态 S1：mask 只渲染一次；live 由 mask 签名按需失效
        }
        liveMaskMs = if (doMask) (System.nanoTime() - tm0) / 1_000_000L else 0L
        val tm1 = System.nanoTime()
        GLES20.glUniform1f(uMode, 0f)
        var masked = 0
        for (idx in drawOrder) {
            val s = all[idx]
            if (s.kind != 0) continue
            if (s.opacity * s.color[3] <= 0f) continue // opacity 0 的层不画（如 fade_b..e 隐藏的手臂）
            val mi = s.maskIndex
            val ok = if (mi >= 0 && maskReady && mi < maskTex.size) {
                masked++
                bindAndDraw(idx, true, maskTex[mi])
            } else bindAndDraw(idx, false, 0)
            if (ok) { drawCalls++; verts += geomN[idx] ?: 0 }
        }
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        liveMainMs = (System.nanoTime() - tm1) / 1_000_000L
        var liveGeomWait = 0L
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        liveFrames++
        if (live && (frames <= 3 || frames % 30 == 0)) {
            AppLog.i(tag, "flat: live frame=" + frames + " tick=" + evTick + " steps=" + liveSteps +
                " step=" + liveStepMs + "ms scene=" + liveSceneMs + "ms geom=" + liveGeomMs + "ms(rebuilt=" + liveRebuilt + ")" +
                " mask=" + liveMaskMs + "ms(" + (if (doMask) "redraw" else "reuse") + ")" +
                " main=" + liveMainMs + "ms draw=" + String.format("%.1f", ms) + "ms" +
                " sprites=" + drawOrder.size + " masked=" + masked + " masks=" + masks.size + " tris=" + (verts / 3) +
                " | " + (eval?.timings() ?: ""))
        }
        if (frames <= 2 || frames % 120 == 0) {
            AppLog.i(tag, "flat: draw #" + frames + " sprites=" + drawOrder.size + " masked=" + masked +
                " batches=" + drawCalls + " verts=" + verts + " tris=" + (verts / 3) +
                " masks=" + masks.size + " maskReady=" + maskReady +
                " drawMs=" + String.format("%.2f", ms))
        }
    }
}
