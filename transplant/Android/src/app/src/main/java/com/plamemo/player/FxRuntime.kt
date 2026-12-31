package com.plamemo.player

import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * EX665 · 官方 E-mote 触摸特效运行时：touch_effect / swipe_effect / swipe_release_effect。
 *
 * 数据：assets/motion/pm_skinship.json（object.touch_effect / swipe_effect），全表见
 * work/flat_review/_fx_dump.txt；规格 work/flat_review/R21_fx_lip_spec.md §1–§3/§9 + R24（eluna 更正）。
 *
 * 粒子语义逐行对 third_party/eluna/crates/eluna/src/emote.rs（spawn_particle_instance 6266-6433 /
 * particle_spawn_count 6445-6487 / apply_particle_specialized_pass 6582-6767 / particle_child_context 6508-6555）：
 *  - trigger=1：内容项切换那一帧爆一次 N = floor(fmin + rand*(fmax-fmin))；
 *  - trigger=0：初始化 countdown = rand(60/fmax, 60/fmin)，此后每颗间隔独立随机（40/40 → 1.5f）；
 *  - 出生：随机选 particleMotionList 一条；particle=1 圆盘 (cosθ,sinθ)*sqrt(rand)*16（tri_volume 时 cbrt*16 球）；
 *    particle=2 ±16 方框；再乘 emitter.transform（本运行时 = zoom：touch 16px / swipe·release 22.4px）；
 *    position = 发射器层坐标（触点/手指）+ offset；prt.range 是方向角抖动 ±range 度（数据 0，不是半径）；
 *  - particleFlyDirection：1 = 沿出生偏移方向径向向外；2 = 反向（本数据无）；0 = 发射器角度（flash v=0 原地）；
 *  - 速度 = rand(vmin,vmax) 原始 px/帧（不乘 zoom，R24 §4；--ei fxvel 可加因子）；
 *    ApplyZoomToVelocity 1→×s、2→÷s（L3 ×s、L4 固定 3.0、L5 ÷s）；
 *  - 粒子自身旋转 = rand(amin,amax)（inheritAngle=0，不叠方向；star a0..360 随机，环/闪 0；出生定一次）；
 *  - 寿命 = 子 motion lastTime（star 21 / ring_2 23 / ring_flash_base 26），逐颗粒子独立跑子 motion 时间轴；
 *    结束 = child lastTime（loop=-1）；child 的 icon/bm/opa/zx/zy/occ/zcc 全部用 [MotionDoc.parts]；
 *  - child opacity = part.opa × particle.opacity；child 尺寸 = icon.w × part.sx × s（不乘 zoom，可调 --ei fxchild）；
 *  - inheritOpacity 仅 !=0 才 = emitter.opacity，否则 1.0 ⇒ star = 48/255 = 0.188；
 *    swipe L0/L4/L5 inherit=0 ⇒ 母层 opa200 不继承（=1.0）；L1 inherit=1 但 opa 缺省 255 ⇒ 1.0；
 *  - maxNum 到顶淘汰最老（touch/release L3 60、L4/L5 50、L0 50、L1 20）；maxNum=0 ⇒ 清空；
 *  - deleteOutside=1：屏矩形（960×544，四边各扩 5%，可配）+ has_entered 闩锁：进过屏后再离屏才删；
 *    L0/L1/L4/L5=1、L3=0；
 *  - content 空/type0 ⇒ 该 emitter 的粒子不更新也不绘制（eluna apply_particle_specialized_pass：
 *    只有 specialized_frame.particle 存在才处理该 emitter）；release L3 止 t=30、L4 t=31、L5 t=21；
 *    --ei fxlife 1 可切回"按 child 寿命跑完"做 A/B；
 *  - 绘制顺序：emitter/层按数据 priority/layer 序（release [5,4,3,2,1,0] ⇒ 0 最里、5 最前，即层序升序）；
 *    同 emitter 内按创建序（老的在先）。
 *
 * 混合（R21 §9.1）：16=alpha、17=(SRC_ALPHA,ONE) 加法、19=(DST_COLOR,ONE_MINUS_SRC_ALPHA) 乘算、20=滤色；
 * color=-1 只当白，不改混合（旧 blendFor 的 color→17 近似不用于 FX）。本数据 bm：
 * touch/release L0=16、L1/L2=17；star 17→16@10f；ring_2 两层=16（L1 color=-1 白）；flash L0=19、L1=17。
 * 无 color 的 bm17 层按白（1.0）；"默认白 vs 0.5 灰"待核（R21 §9.1）。
 *
 * 坐标：舞台 960×544（左上原点）。实例 setCoord = 触点/手指；
 * zoom 只作用于 sprite 层偏移/尺寸 + 粒子出生偏移（touch=1.0，swipe_effect/swipe_release_effect=1.4）。
 *
 * 调试：fx2=0 回退旧近似；fxfrz/fxrelfrz/fxdragfrz 钉帧；fxspread 0 强制出生偏移 0；
 * fxlife 1 粒子按 child 寿命跑完（忽略 content 门控）；fxvel/fxchild 速度/child 尺寸附加因子（%）；fxdbg 1 拖尾计数。
 */
class FxRuntime(private val docProvider: () -> MotionDoc?) {

    /** 一笔待绘制（舞台坐标；cx/cy = 图标原点 anchor）。 */
    class Draw {
        var icon: String = ""
        var tex: String = "tex#001"
        var cx: Float = 0f
        var cy: Float = 0f
        var sx: Float = 1f
        var sy: Float = 1f
        var opa: Float = 1f
        var bm: Int = 16
        var angle: Float = 0f
        var layer: String = ""
        var child: String = ""
        var frame: Float = -1f
        var tag: String = ""
        var order: Int = 0
        /** EX674（R37 更正 2）：Part 的 color 字段。color=-1（0xFFFFFFFF）= MODULATE2X 2× 提亮（RGB×2 clamp，normal），
         *  不是加法；FX 里 ring_2..ring_2k 的 L1（t4/t10，opa128/160）带 color=-1 → 之前 FxRuntime 未读 → 1× 偏淡（四散偏淡第二根因）。 */
        var hasColor: Boolean = false
        var color: Int = 0
    }

    // ---- 调试开关（StageRenderer 写入）
    @Volatile var frzTouch = -1
    @Volatile var frzRelease = -1
    @Volatile var frzDrag = -1
    /** -1 = 数据口径（圆盘 16×zoom）；0 = 强制偏移 0（R21 §9.2 旧口径 A/B） */
    @Volatile var spreadForce = -1
    /** 1 = 按 child 寿命跑完（忽略 emitter content 门控；旧 flat 行为 / R21 §3.2 A/B） */
    @Volatile var lifeMode = false
    /** 附加因子（默认 1.0；R24 §4：eluna 的 speed/child 不乘 1.4，保留可调做录屏对拍） */
    @Volatile var velScale = 1f
    @Volatile var childScale = 1f
    /** 出屏删的屏幕扩边（默认 5%；R24 §7 待核，保持可配） */
    @Volatile var delMargin = 0.05f
    @Volatile var dbg = false
    /** EX680 临时包：三块 FX 隔离位。1=0060 中心环(sprite)，2=彩虹环 ring_2*，4=闪光 ring_flash_base，8=星 star；默认 15 全开。 */
    @Volatile var onlyMask = 15
    /** EX673：touch+release 同时存活时每 ≥250ms 打一条绘制序（T= touch 层 / R= release 层） */
    private var lastOrderLogMs = 0L

    private val lock = Any()
    private val rnd = java.util.Random()
    private val log = FxLog()

    private var touch: OneShot? = null
    private var release: OneShot? = null
    private var drag: DragState? = null

    // ---------------------------------------------------------------- 对外入口（UI 线程）

    fun startTouch(x: Float, y: Float) {
        synchronized(lock) {
            touch = OneShot("touch", "touch_effect", "touch_effect", 1.0f, x, y, SystemClock.uptimeMillis())
            touch?.endT = 41f
            log.line("fxreport touch start at " + x.toInt() + "," + y.toInt() +
                " state=touch_effect/touch_effect zoom=1.0 lastTime=41 fxfrz=" + frzTouch +
                " spread=" + spreadDesc() + " fxlife=" + (if (lifeMode) 1 else 0))
        }
    }

    fun startRelease(x: Float, y: Float) {
        synchronized(lock) {
            // R25 P2①：PC motSwEff 切到 swipe_release_effect → 原 swipe_effect 的拖尾 emitter content 失效 → 旧拖尾立即不画
            drag = null
            release = OneShot("release", "swipe_effect", "swipe_release_effect", 1.4f, x, y, SystemClock.uptimeMillis())
            release?.endT = 31f
            log.line("fxreport release start at " + x.toInt() + "," + y.toInt() +
                " state=swipe_effect/swipe_release_effect zoom=1.4 lastTime=31 fxrelfrz=" + frzRelease +
                " spread=" + spreadDesc() + " fxlife=" + (if (lifeMode) 1 else 0))
        }
    }

    /** 拖动中调用：记手指位置 + 打开发射（真正节拍在 dragTick） */
    fun dragEmit(x: Float, y: Float) {
        synchronized(lock) {
            val d = drag
            if (d == null || !d.started) {
                val nd = DragState(x, y, SystemClock.uptimeMillis())
                drag = nd
                log.line("fxreport drag start at " + x.toInt() + "," + y.toInt() +
                    " state=swipe_effect/swipe_effect(loop60) zoom=1.4 fxdragfrz=" + frzDrag + " spread=" + spreadDesc())
            } else {
                d.x = x; d.y = y; d.emit = true
            }
        }
    }

    fun dragStop() {
        synchronized(lock) { drag?.emit = false }
    }

    fun resetAll() {
        synchronized(lock) { touch = null; release = null; drag = null }
    }

    fun resetDrag() {
        synchronized(lock) { drag = null }
    }

    // ---------------------------------------------------------------- 每帧推进（GL 线程）

    /** touch + release 的当前帧绘制表（按层序/创建序排好；release 的层 0..5 与 touch 的 0..3 各自成组）。 */
    fun frame(): List<Draw> {
        val doc = docProvider() ?: return emptyList()
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            val out = ArrayList<Draw>()
            // EX673（PC 层序）：motSwEff=swipe_effect/swipe_release_effect priority 8（drag/release）；motEff=touch_effect priority 6；
            // 高=后画=上 ⇒ **touch 全部层先、release 全部层后**（不同 OneShot 不交错；旧实现 release 先求值+touch 后求值 →
            // 同一 out 里 release[0..5] 后跟 touch[0..3]，touch 中心环压在 release 四散环之上=用户①“四散光环被中心光环遮住”）。
            val tc = touch
            if (tc != null) {
                val t = if (frzTouch >= 0) frzTouch.toFloat() else ((now - tc.startMs) / 16.7f).coerceAtLeast(0f)
                if (evalOneShot(doc, tc, t, out)) touch = null
            }
            val rel = release
            if (rel != null) {
                val t = if (frzRelease >= 0) frzRelease.toFloat() else ((now - rel.startMs) / 16.7f).coerceAtLeast(0f)
                if (evalOneShot(doc, rel, t, out)) release = null
            }
            // EX673：分组排序（touch 全部先、release 全部后；不同 OneShot 不交错）。加组偏移 1000 + 按 order 排序：
            // 下游若再按 order 稳定排序（StageRenderer/GL 路径）也保持分组；release 组整体压在 touch 组之上（PC swipe8 > touch6）。
            for (d in out) if (d.tag == "release") d.order += 1000
            out.sortBy { it.order }
            if ((tc != null || touch != null) && rel != null && now - lastOrderLogMs > 250L) {
                lastOrderLogMs = now
                val tags = out.joinToString("") { if (it.tag == "touch") "T" else if (it.tag == "release") "R" else "?" }
                val nt = out.count { it.tag == "touch" }; val nr = out.count { it.tag == "release" }
                AppLog.i("PMEmote", "fx order: touch=" + nt + " release=" + nr + " tags=" + tags + " (EX673: touch 全部先 → release 全部后; PC priority touch6 < swipe/release8; release 四散环在中心环之上)")
            }
            return out
        }
    }

    fun activeCount(): Int = synchronized(lock) {
        (if (touch != null) 1 else 0) + (if (release != null) 1 else 0) + (if (drag != null) 1 else 0)
    }

    // ---------------------------------------------------------------- 拖动（UI 线程 Choreographer）

    fun dragTick() {
        val doc = docProvider() ?: return
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            val d = drag ?: return
            if (d.started) evalDrag(doc, d, now)
        }
    }

    fun dragActive(): Boolean = synchronized(lock) {
        val d = drag ?: return false
        d.emit || d.particles.isNotEmpty() || (frzDrag >= 0 && d.frozenShown)
    }

    fun dragDraws(): List<Draw> {
        val doc = docProvider() ?: return emptyList()
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            val d = drag ?: return emptyList()
            if (d.particles.isEmpty() && !d.emit) return emptyList()
            val t = dragTime(d, now)
            if (t < 0f) return emptyList()
            val out = ArrayList<Draw>(d.particles.size * 2)
            // EX665 perf：同一帧同 (childState,age) 的粒子共享一次 MotionDoc.parts（20 星/彩环批）；
            // EX667 ⑥：dragDraws 每次调用新建局部 partCache（列表只读；见 appendParticleDraws 注释）。
            val partCache = HashMap<String, List<MotionDoc.Part>>()
            d.removed += appendParticleDraws(doc, d.particles, t, d.zoom, out, "drag", null, partCache)
            out.sortBy { it.order }
            return out
        }
    }

    // ---------------------------------------------------------------- 数据模型

    private class EmitterState(val key: String, val label: String) {
        var order = 0
        var countdown = 0f
        var initialized = false
        var nextBirth = 0f
        /** EX680：PC trigger=0 节拍器；首帧 init timer=period，按帧减 dt，<=0 发一颗并 += period（PC 60fps: 2/3/5/6… 即 1/2 帧交替） */
        var timer = 0f
        var timerLastT = 0f
        var firedCycle = -1
        var emitted = 0
        var removed = 0
        var cfgLogged = false
        var goneLogged = false
    }

    private class Particle {
        var bx = 0f; var by = 0f
        var vx = 0f; var vy = 0f
        var s = 1f
        var birthT = 0f
        var life = 21f
        var childObj = ""
        var childState = ""
        var angle = 0f
        var opa = 1f
        var deleteOutside = false
        var entered = false
        var alive = true
        var emitterKey = ""
        var order = 0
    }

    private class OneShot(
        val tag: String, val obj: String, val state: String, val zoom: Float,
        val x: Float, val y: Float, val startMs: Long,
    ) {
        val emitters = LinkedHashMap<String, EmitterState>()
        val particles = ArrayList<Particle>()
        var endT = 0f
        var emitted = 0
        var removed = 0
        var doneLogged = false
        var hiddenLogged = 0
        var strictLogged = false
        /** 上一帧（非 strict）仍 active 的 emitter key 集合：进入 strict 状态结束的那一帧，这些 emitter 记为“刚结束” */
        var prevActive: Set<String> = emptySet()
        /** strict 状态结束时“刚结束”的 emitter key：粒子不画但**仍按 child 寿命回收**（L4 环 t33 removed → removed=40/alive=20 与旧一致） */
        var pruneKeys: Set<String> = emptySet()
        /** 钉帧模式：首帧先按 0.5f 步长从 0 预演到目标帧（让 t=0/t=10 的 trigger 边沿都按真实时序爆出） */
        var warmed = false
        var lastLogT = -1f
    }

    private class DragState(val x0: Float, val y0: Float, val t0Ms: Long, val zoom: Float = 1.4f) {
        var x = x0; var y = y0
        var emit = true
        var started = true
        var lastMs = t0Ms
        var emitted = 0
        var removed = 0
        var frozenShown = false
        var lastEmitLogT = -99f
        val emitters = LinkedHashMap<String, EmitterState>()
        val particles = ArrayList<Particle>()
    }

    // ---------------------------------------------------------------- one-shot 求值

    /** @return true = 这一帧之后实例结束（调用方清空引用） */
    private fun evalOneShot(doc: MotionDoc, os: OneShot, tRaw: Float, out: MutableList<Draw>): Boolean {
        val t = tRaw.coerceAtLeast(0f)
        val frozen = (if (os.tag == "release") frzRelease else frzTouch) >= 0
        if (frozen && !os.warmed) {
            os.warmed = true
            // 钉帧：先从 0 预演到目标帧（保证 t=0 / t=10 的 trigger 按真实时序触发；content-end 也在真实帧记录）
            val warmOut = ArrayList<Draw>()
            var tt = 0f
            while (tt < t - 0.001f) {
                evalOneShotAt(doc, os, tt, warmOut, true)
                warmOut.clear()
                tt += 0.5f
            }
        }
        return evalOneShotAt(doc, os, t, out, false)
    }

    private fun evalOneShotAt(doc: MotionDoc, os: OneShot, t: Float, out: MutableList<Draw>, warm: Boolean): Boolean {
        val outStart = out.size
        // EX667 ⑤a（R27/R28）：严格 t>=lastTime 视为状态结束（emitter 内容缺席）。
        // 背景：MotionDoc.sample 对非循环状态把 t>=lastTime 钳到 lastTime-0.001 → swipe_release_effect 的 L4 终止空帧恰在 t=31=lastTime
        // 永远不会 content-end（R27 hidden=2）；严格口径下 release 三个 emitter 全部缺席 → L5 t21 / L3 t30 / L4 t31 → hidden=3。
        // 粒子按现有 content gate 冻结（L3 星 t21 到寿 removed 20；L4/L5 冻结 alive=40）→ emitted=60 removed=20 alive=40 hidden=3。
        // A/B：--ei fxlife 1（lifeMode）保留旧行为（忽略 content 门控、按 child 寿命跑完：L4 于 t33 removed → removed=40 alive=20 hidden=0）。
        val stateEnd = doc.stateLastTime(os.obj, os.state)
        val strictEnd = !lifeMode && stateEnd > 0f && t >= stateEnd - 0.0001f
        if (strictEnd && !os.strictLogged && !warm) {
            os.strictLogged = true
            log.line("fxreport " + os.tag + " state end t=" + f(t) + " >= lastTime=" + f(stateEnd) +
                " → strict: emitters/sprites absent (PC state end; R27 hidden=2→3; --ei fxlife 1 = old A/B)")
        }
        val parts = if (strictEnd) emptyList() else try { doc.parts(os.obj, os.state, t) } catch (th: Throwable) { emptyList() }
        val activeKeys = HashSet<String>()
        var idx = 0
        for (p in parts) {
            if (p.emitter) {
                val key = emitKey(p)
                activeKeys.add(key)
                handleEmitter(doc, os, p, key, t, os.x, os.y, os.zoom, idx)
            } else {
                if ((onlyMask and 1) == 0) { idx++; continue }
                out.add(Draw().apply {
                    icon = p.icon; tex = p.tex
                    // EX679（真实 PC 对照）：swipe/release 的 sprite 层（0060/0082/0081）只按自身 zx/zy 缩放，
                    // **不乘 motSwEff.zoom(1.4)**；zoom 只作用在坐标偏移（cx/cy）与粒子出生偏移/速度（见 spawnParticle）。
                    // 旧实现 sx=p.sx*1.4 → release 中心环/紫蓝环大 1.4 倍、光晕盖住四散彩虹（用户"中心环背景盖住四散"）。
                    cx = os.x + (p.cx - 480f) * os.zoom
                    cy = os.y + (p.cy - 272f) * os.zoom
                    sx = p.sx; sy = p.sy
                    opa = p.opa
                    bm = normBm(p.bm)
                    angle = p.angle
                    layer = p.label; child = os.state; frame = t; tag = os.tag; order = idx
                    hasColor = p.hasColor; color = p.color
                })
            }
            idx++
        }
        // 结束判定：对象 lastTime 或 粒子出生+子寿命 的最大值之后（fxlife=1 才需要跑完）
        var maxNeed = os.endT
        for (p in parts) if (p.emitter) {
            for ((co, cs) in p.pMotions) {
                val lt = doc.stateLastTime(co, cs).let { if (it > 0f) it else 48f }
                maxNeed = maxOf(maxNeed, p.pTriggerAt + lt)
            }
        }
        // EX667 ⑤a：strict 状态结束（t>=lastTime）→ activeKeys 为空；把“上一帧还在 active 的 emitter”记为刚结束（pruneKeys），
        // 其粒子不绘制但继续按 child 寿命回收（R28 §5.1：L4 age21 仍 t=33 removed → removed=40/alive=20 不变）；
        // 更早 content-end 的 emitter（L5 t21）不在 pruneKeys → 保持冻结 alive=20。
        if (strictEnd) {
            os.pruneKeys = os.prevActive
            os.prevActive = emptySet()
        } else {
            os.prevActive = HashSet(activeKeys)
        }
        // content 门控（eluna：emitter 内容不在 ⇒ 该 emitter 粒子不更新也不绘制；运行时保留）
        val gate = !lifeMode
        if (gate) {
            for ((key, st) in os.emitters) {
                if (key !in activeKeys) {
                    if (!st.goneLogged) {
                        st.goneLogged = true
                        os.hiddenLogged++
                        log.line("fxreport " + os.tag + " emitter L=" + st.label + " content ended t=" + f(t) +
                            " → particles hidden (eluna content-gated; fxlife=0)")
                    }
                } else st.goneLogged = false
            }
        }
        // EX665 perf：同帧同 (childState,age) 粒子共享 parts（release L3/L4/L5 各 20 颗同龄）。
        // EX667 ⑥：partCache 为**本帧局部** HashMap（不跨帧/不跨 OneShot/无共享字段）→ 线程安全；
        // 缓存到的 MotionDoc.parts 列表**只读**（appendParticleDraws 只读 q.icon/tex/sx/sy/opa/bm/angle/label 并复制到 Draw；
        // Draw 不持有 Part/mesh 引用）→ 下游不会修改缓存列表；异常时 getOrPut 不落库（退化 emptyList，与旧一致）。
        val partCache = HashMap<String, List<MotionDoc.Part>>()
        os.removed += appendParticleDraws(doc, os.particles, t, os.zoom, out, os.tag, if (gate) activeKeys else null, partCache,
            if (gate && strictEnd) os.pruneKeys else null)
        if (!warm) out.sortBy { it.order }
        val frozen = (if (os.tag == "release") frzRelease else frzTouch) >= 0
        if (!warm && frozen && os.lastLogT != t) {
            os.lastLogT = t
            // 钉帧取证：这一帧到底画了哪些 child / 几个 draw（sprite+粒子）
            val cnt = LinkedHashMap<String, Int>()
            for (i in outStart until out.size) {
                val d = out[i]
                val k = if (d.child.isNotEmpty()) d.child else "sprite"
                cnt[k] = (cnt[k] ?: 0) + 1
            }
            log.line("fxreport " + os.tag + " frame t=" + f(t) + " draws=" + (out.size - outStart) +
                " byChild={" + cnt.entries.joinToString(",") { it.key + ":" + it.value } + "}" +
                " aliveParticles=" + os.particles.size +
                " activeEmitters=" + os.emitters.entries.filter { it.key in activeKeys }.joinToString(",") { it.value.label + "@" + f(it.value.order.toFloat()) })
        }
        if (!frozen && !warm && t > maxNeed + 1.5f && (os.particles.isEmpty() || gate)) {
            if (!os.doneLogged) {
                os.doneLogged = true
                log.line("fxreport " + os.tag + " done t=" + f(t) + " emitted=" + os.emitted + " removed=" + os.removed +
                    " alive=" + os.particles.size + " hidden=" + os.hiddenLogged + " endT=" + f(maxNeed))
            }
            return true
        }
        return false
    }

    private fun emitKey(p: MotionDoc.Part): String =
        p.label + "|" + p.pTrigger + "|" + f(p.pTriggerAt) + "|" + f(p.pFmin) + "|" + f(p.pFmax) +
            "|" + f(p.pVmin) + "|" + p.pMax + "|" + p.pMotions.joinToString(",") { it.first + "/" + it.second }

    /** 发射器：发现/配置日志/触发或周期发射（idx = 该层在本帧 parts 里的序 = 层序）。 */
    private fun handleEmitter(doc: MotionDoc, os: OneShot, p: MotionDoc.Part, key: String,
                              t: Float, ex: Float, ey: Float, zoom: Float, idx: Int) {
        var st = os.emitters[key]
        if (st == null) {
            st = EmitterState(key, p.label)
            st.order = idx
            os.emitters[key] = st
            val cm = maxChildLife(doc, p)
            if (p.pTrigger == 1) os.endT = maxOf(os.endT, p.pTriggerAt + cm)
            logEmitterCfg(os.tag, st, p, zoom, "state=" + os.state, "layerOrder=" + idx)
        }
        // 层序（R24 §9）：emitter 层下标随“前面的层是否已结束”会变小 → 取历史最大 idx（0 最里、越大越靠前）；
        // 已有粒子同步改 order（release L4 在 t=10 出现时 L5 由 idx4→5，L4 才是 4）。
        if (idx > st.order) {
            st.order = idx
            for (q in os.particles) if (q.emitterKey == key) q.order = idx
        }
        if (p.pMotions.isEmpty()) return
        if (p.pTrigger == 1) {
            val cyc = if (p.pPeriod > 0.5f) (if (t < p.pTriggerAt) -1 else ((t - p.pTriggerAt) / p.pPeriod).toInt()) else 0
            if (cyc >= 0 && t >= p.pTriggerAt - 0.001f && st.firedCycle != cyc) {
                st.firedCycle = cyc
                val n = (p.pFmin + rnd.nextFloat() * (p.pFmax - p.pFmin)).toInt().coerceAtLeast(0)
                val birth = if (p.pPeriod > 0.5f) p.pTriggerAt + cyc * p.pPeriod else p.pTriggerAt
                var evicted = 0
                repeat(n) {
                    evicted += spawnParticle(doc, p, os.particles, ex, ey, zoom, birth, st)
                    os.emitted++
                }
                os.removed += evicted
                log.line("fxreport " + os.tag + " burst L=" + p.label + " order=" + st.order +
                    " child=" + p.pMotions.joinToString("/") { it.second } +
                    " n=" + n + " evicted=" + evicted + " atT=" + f(t) + " birth=" + f(birth) +
                    " pos=" + ex.toInt() + "," + ey.toInt() +
                    " v=" + f(p.pVmin) + ".." + f(p.pVmax) + " z=" + f(p.pZmin) + ".." + f(p.pZmax) +
                    " applyZoom=" + p.pApplyZoomToVelocity +
                    " particleOpa=" + f(if (p.pInheritOpacity != 0) p.opa else 1f) +
                    " fxspread=" + spreadDesc())
            }
        } else {
            val period = 60f / ((p.pFmin + p.pFmax) / 2f).coerceAtLeast(0.02f)
            if (!st.initialized) {
                st.initialized = true
                st.timer = period
                st.timerLastT = p.pTriggerAt
            }
            val dt = (t - st.timerLastT).coerceAtLeast(0f)
            st.timerLastT = t
            st.timer -= dt
            var guard = 0
            while (st.timer <= 0f && guard++ < 256) {
                val ev = spawnParticle(doc, p, os.particles, ex, ey, zoom, t, st)
                os.emitted++; os.removed += ev
                st.timer += period
            }
        }
    }

    // ---------------------------------------------------------------- 拖动求值

    private fun dragTime(d: DragState, now: Long): Float {
        if (frzDrag >= 0) {
            if (!d.emit) { d.frozenShown = false; return -1f }
            d.frozenShown = true
            return frzDrag.toFloat()
        }
        return ((now - d.t0Ms) / 16.7f).coerceAtLeast(0f)
    }

    private fun evalDrag(doc: MotionDoc, d: DragState, now: Long) {
        val t = dragTime(d, now)
        if (t < 0f) return
        d.lastMs = now
        if (!d.emit) {
            pruneParticles(d.particles, t, d)
            return
        }
        val parts = try { doc.parts("swipe_effect", "swipe_effect", t) } catch (th: Throwable) { emptyList() }
        val activeKeys = HashSet<String>()
        var idx = 0
        for (p in parts) {
            if (!p.emitter || p.pMotions.isEmpty()) { idx++; continue }
            val key = emitKey(p)
            activeKeys.add(key)
            var st = d.emitters[key]
            if (st == null) {
                st = EmitterState(key, p.label)
                st.order = idx
                d.emitters[key] = st
                logEmitterCfg("drag", st, p, d.zoom, "state=swipe_effect/swipe_effect(loop60)", "layerOrder=" + idx)
            }
            if (idx > st.order) {
                st.order = idx
                for (q in d.particles) if (q.emitterKey == key) q.order = idx
            }
            val period = 60f / ((p.pFmin + p.pFmax) / 2f).coerceAtLeast(0.02f)
            if (!st.initialized) {
                st.initialized = true
                st.timer = period
                st.timerLastT = p.pTriggerAt
            }
            val dt = (t - st.timerLastT).coerceAtLeast(0f)
            st.timerLastT = t
            st.timer -= dt
            var guard = 0
            while (st.timer <= 0f && guard++ < 256) {
                val ev = spawnParticle(doc, p, d.particles, d.x, d.y, d.zoom, t, st)
                d.emitted++
                if (ev > 0) { d.removed += ev; st.removed += ev }
                st.timer += period
            }
            idx++
        }
        pruneParticles(d.particles, t, d, activeKeys)
        if (dbg && t - d.lastEmitLogT >= 6f) {
            d.lastEmitLogT = t
            val ring = d.particles.count { it.childState != "ring_flash_base" }
            val flash = d.particles.count { it.childState == "ring_flash_base" }
            log.line("fxreport drag t=" + f(t) + " particles ring=" + ring + " flash=" + flash +
                " emitted=" + d.emitted + " removed=" + d.removed + " emit=" + (if (d.emit) 1 else 0))
        }
    }

    // ---------------------------------------------------------------- 粒子

    private fun maxChildLife(doc: MotionDoc, p: MotionDoc.Part): Float {
        var m = 0f
        for ((co, cs) in p.pMotions) {
            val lt = doc.stateLastTime(co, cs).let { if (it > 0f) it else 48f }
            m = maxOf(m, lt)
        }
        return m
    }

    /** 出生一颗粒子（eluna spawn_particle_instance 口径）。@return 因 maxNum 淘汰的最老粒子数 */
    private fun spawnParticle(doc: MotionDoc, p: MotionDoc.Part, list: ArrayList<Particle>,
                              ex: Float, ey: Float, zoom: Float, birthT: Float, st: EmitterState): Int {
        if (p.pMotions.isEmpty()) return 0
        val m = p.pMotions[rnd.nextInt(p.pMotions.size)]
        val childObj = m.first; val childState = m.second
        val childLife = doc.stateLastTime(childObj, childState).let { if (it > 0f) it else 48f }
        // 出生偏移（局部空间）：particle=1 圆盘 16 / particle=2 ±16 方框 / 其它 0；fxspread 0 强制 0
        var lx = 0f; var ly = 0f
        val mode = if (spreadForce == 0) 0 else p.pSpreadMode
        if (mode == 1) {
            val az = rnd.nextFloat() * 6.2831855f
            val r = sqrt(rnd.nextDouble()).toFloat() * 16f
            lx = cos(az) * r; ly = sin(az) * r
        } else if (mode == 2) {
            lx = rnd.nextFloat() * 32f - 16f; ly = rnd.nextFloat() * 32f - 16f
        }
        // 发射器变换 = zoom（仅出生偏移/方向；速度与 child 尺寸不乘 zoom，R24 §4）
        val offX = lx * zoom; val offY = ly * zoom
        val bx = ex + offX; val by = ey + offY
        val speed0 = p.pVmin + rnd.nextFloat() * (p.pVmax - p.pVmin)
        val offLen = hypot(offX.toDouble(), offY.toDouble()).toFloat()
        val dirDeg = when (p.pFlyDir) {
            1 -> if (offLen > 0.01f) Math.toDegrees(Math.atan2(offY.toDouble(), offX.toDouble())).toFloat()
                 else rnd.nextFloat() * 360f
            2 -> if (offLen > 0.01f) Math.toDegrees(Math.atan2(offY.toDouble(), offX.toDouble())).toFloat() + 180f
                 else rnd.nextFloat() * 360f
            else -> 0f
        }
        val dir = Math.toRadians((dirDeg + (rnd.nextFloat() * 2f - 1f) * p.pRange).toDouble()).toFloat()
        var speed = speed0 * velScale
        // flyDir==2：反向 + 反解 speed（distance / child 时长）；本数据无
        if (p.pFlyDir == 2 && childLife > 0.001f) {
            speed = offLen / (childLife / 60f) / 60f
        }
        var vx = cos(dir) * speed
        var vy = sin(dir) * speed
        // 随机缩放 s（倒挂合法）；child linear = rotation(angle)·scale(s)
        val s = p.pZmin + rnd.nextFloat() * (p.pZmax - p.pZmin)
        // ApplyZoomToVelocity（flyDir==2 跳过）
        if (p.pFlyDir != 2) {
            if (p.pApplyZoomToVelocity == 1) { vx *= s; vy *= s }
            else if (p.pApplyZoomToVelocity == 2 && abs(s) > 1e-4f) { vx /= s; vy /= s }
        }
        // 自身旋转：inheritAngle=0 ⇒ rand(amin,amax)，出生定一次
        val rot = p.pAmin + rnd.nextFloat() * (p.pAmax - p.pAmin)
        // inheritOpacity 仅 !=0 才 = emitter.opacity，否则 1.0
        val opaMul = if (p.pInheritOpacity >= 1) p.opa else 1f
        val pt = Particle()
        pt.bx = bx; pt.by = by; pt.vx = vx; pt.vy = vy; pt.s = s; pt.birthT = birthT
        pt.life = childLife; pt.childObj = childObj; pt.childState = childState
        pt.angle = rot; pt.opa = opaMul; pt.deleteOutside = p.pDeleteOutside
        pt.emitterKey = st.key; pt.order = st.order
        // maxNum 到顶淘汰最老（按 emitter 分别计数；max=0 ⇒ 清空）
        val maxN = p.pMax
        var evicted = 0
        if (maxN <= 0) {
            // EX680（PC 0x1012f792-0x1012f7f9）：push 后 size>maxNum 立刻淘汰 → maxNum=0 一颗不留。
            val n0 = list.size
            list.removeAll { it.emitterKey == st.key }
            evicted += n0 - list.size
            if (evicted > 0) st.removed += evicted
            st.emitted++
            return evicted
        }
        while (list.count { it.emitterKey == st.key } >= maxN) {
            val i = list.indexOfFirst { it.emitterKey == st.key }
            if (i < 0) break
            list.removeAt(i)
            evicted++
        }
        if (evicted > 0) st.removed += evicted
        list.add(pt)
        st.emitted++
        return evicted
    }

    /** 粒子解析位置绘制 + 回收。activeKeys != null ⇒ content 门控（不在 active 的 emitter 粒子不画/不回收）。 */
    private fun appendParticleDraws(doc: MotionDoc, list: ArrayList<Particle>, t: Float, zoom: Float,
                                    out: MutableList<Draw>, tag: String, activeKeys: Set<String>?,
                                    partCache: HashMap<String, List<MotionDoc.Part>>? = null,
                                    pruneKeys: Set<String>? = null): Int {
        if (list.isEmpty()) return 0
        var removed = 0
        val it = list.iterator()
        while (it.hasNext()) {
            val pt = it.next()
            if (!pt.alive) { it.remove(); continue }
            if (activeKeys != null && pt.emitterKey !in activeKeys) {
                // content-gated：默认冻结（不画不回收）；EX667 ⑤a strict 刚结束的 emitter（pruneKeys）→ 不画但按 child 寿命回收
                if (pruneKeys != null && pt.emitterKey in pruneKeys) {
                    val age = t - pt.birthT
                    if (age >= pt.life) { pt.alive = false; it.remove(); removed++ }
                }
                continue
            }
            val age = t - pt.birthT
            if (age < 0f) continue
            if (age >= pt.life) { pt.alive = false; it.remove(); removed++; continue }
            val onlyBit = when {
                pt.childState == "ring_flash_base" -> 4
                pt.childState.startsWith("ring_2") -> 2
                pt.childState == "star" -> 8
                else -> 15
            }
            if ((onlyMask and onlyBit) == 0) continue
            val px = pt.bx + pt.vx * age
            val py = pt.by + pt.vy * age
            if (pt.deleteOutside) {
                if (inScreen(px, py)) pt.entered = true
                else if (pt.entered) { pt.alive = false; it.remove(); removed++; continue }
            }
            val sub = try {
                if (partCache != null) {
                    val ck = pt.childObj + "|" + pt.childState + "|" + java.lang.Float.floatToIntBits(age)
                    partCache.getOrPut(ck) { doc.parts(pt.childObj, pt.childState, age) }
                } else doc.parts(pt.childObj, pt.childState, age)
            } catch (th: Throwable) { emptyList() }
            for (q in sub) {
                if (q.emitter) continue
                val d = Draw()
                d.icon = q.icon; d.tex = q.tex
                // child linear = rotation(angle)·scale(s)；位置 = 粒子位置
                d.cx = px + (q.cx - 480f) * childScale * pt.s
                d.cy = py + (q.cy - 272f) * childScale * pt.s
                d.sx = q.sx * pt.s * childScale; d.sy = q.sy * pt.s * childScale
                d.opa = (q.opa * pt.opa).coerceIn(0f, 1f)
                d.bm = normBm(q.bm)
                d.angle = pt.angle + q.angle
                d.layer = q.label; d.child = pt.childState; d.frame = age; d.tag = tag
                d.order = pt.order
                d.hasColor = q.hasColor; d.color = q.color
                out.add(d)
            }
        }
        return removed
    }

    private fun pruneParticles(list: ArrayList<Particle>, t: Float, d: DragState?, activeKeys: Set<String>? = null) {
        if (list.isEmpty()) return
        val it = list.iterator()
        while (it.hasNext()) {
            val pt = it.next()
            if (activeKeys != null && pt.emitterKey !in activeKeys) continue
            val age = t - pt.birthT
            if (age >= pt.life) { it.remove(); d?.removed?.inc(); continue }
            if (pt.deleteOutside) {
                val px = pt.bx + pt.vx * age
                val py = pt.by + pt.vy * age
                if (inScreen(px, py)) pt.entered = true
                else if (pt.entered) { it.remove(); d?.removed?.inc() }
            }
        }
    }

    private fun inScreen(x: Float, y: Float): Boolean =
        x >= -960f * delMargin && x <= 960f * (1f + delMargin) &&
            y >= -544f * delMargin && y <= 544f * (1f + delMargin)

    // ---------------------------------------------------------------- 日志/工具

    private fun logEmitterCfg(tag: String, st: EmitterState, p: MotionDoc.Part, zoom: Float, extra: String, orderStr: String) {
        if (st.cfgLogged) return
        st.cfgLogged = true
        val cm = maxChildLifeIfAny(p)
        val bmDesc = try {
            val doc = docProvider()
            if (doc == null) "?" else p.pMotions.joinToString(",") { (co, cs) ->
                val ps = doc.parts(co, cs, 0f).filter { !it.emitter }
                cs + "[" + ps.joinToString("/") { q -> q.icon + ":bm" + normBm(q.bm) } + "]"
            }
        } catch (th: Throwable) { "?" }
        val partOpa = if (p.pInheritOpacity >= 1) p.opa else 1f
        log.line("fxreport " + tag + " emitter L=" + p.label + " " + orderStr + " trigger=" + p.pTrigger +
            " f=" + f(p.pFmin) + ".." + f(p.pFmax) +
            " v=" + f(p.pVmin) + ".." + f(p.pVmax) + " a=" + f(p.pAmin) + ".." + f(p.pAmax) +
            " z=" + f(p.pZmin) + ".." + f(p.pZmax) +
            " flyDir=" + p.pFlyDir + " spreadMode=" + p.pSpreadMode + " range=" + f(p.pRange) +
            " applyZoom=" + p.pApplyZoomToVelocity + " inheritOpa=" + p.pInheritOpacity +
            " particleOpa=" + f(partOpa) +
            " deleteOut=" + (if (p.pDeleteOutside) 1 else 0) + " max=" + p.pMax +
            " child=" + p.pMotions.joinToString(",") { it.first + "/" + it.second } +
            " childLife=" + f(cm) + " childBm=" + bmDesc +
            " emitterOpa=" + f(p.opa) + " zoom=" + f(zoom) + " " + extra + " (" + f(p.pTriggerAt) + "f)")
    }

    private fun maxChildLifeIfAny(p: MotionDoc.Part): Float {
        val doc = docProvider() ?: return 0f
        var m = 0f
        for ((co, cs) in p.pMotions) {
            val lt = doc.stateLastTime(co, cs).let { if (it > 0f) it else 48f }
            m = maxOf(m, lt)
        }
        return m
    }

    /** bm 归一化：低 4 位；1→17(加法)、3→19(DST_COLOR 乘算)、4→20(滤色)；其它按 16 alpha。color=-1 不改混合。 */
    private fun normBm(bm: Int): Int = when (bm and 0x0F) {
        1 -> 17
        3 -> 19
        4 -> 20
        else -> 16
    }

    private fun spreadDesc(): String = if (spreadForce == 0) "zero(A/B)" else "disk16(x zoom)"

    private fun f(v: Float): String = String.format(java.util.Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')
}

/** 小日志桶：fxreport 限流（每个实例的关键行都打；逐帧只由 fxdbg 驱动）。 */
private class FxLog {
    private var n = 0
    fun line(s: String) {
        if (n++ > 400) return
        AppLog.i("PMEmote", s)
    }
}
