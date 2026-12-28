package com.plamemo.player

import org.json.JSONArray
import org.json.JSONObject

/**
 * 缩放通道（zx/zy）是否走帧上的 `zcc` → 顶层 `easing` 曲线（PC 口径）。
 * 2026-11-11 实测：touch_effect 的 3 层环按线性插值会在开头 5–10 帧**凭空多出一个内小环**
 * （t=5 线性 13.8/21.4/23.9，PC 是 19.1/18.1/22.5 一条带）；录屏拟合 RMSE 线性 0.757 / easing 0.456。
 * `--ei zcc 0` 可关掉回到旧行为做 A/B。
 */
@Volatile var zccEasingOn = true

/**
 * 不透明度通道（`opa`）是否走帧上的 `occ` → 顶层 `easing` 曲线（PC 口径）。
 *
 * 2026-11-13（EX300）。依据 `work/_easingreport_引擎easing.md` 的反汇编结论 —— 引擎每帧直算
 * 自然三次样条、索引是**五个键** `ccc/occ/acc/zcc/scc`，段内只取**起始帧**的索引，`cc < 0` 即线性；
 * content 上的 `occ` 就是 opa 通道。
 *
 * 全库（13 个 json）只有 **48 个 content** 带 `occ`，且全在这几处：
 *  · `pm_skinship.swipe_effect` 的六个色环 + 闪（拖动拖尾，36 处，索引 8/9）
 *  · `pm_extra_album` / `pm_extra_movie` 的 `thumbnail` over/press（10 处，索引 1）
 *  · `pm_help.help_title` 的 show/hide（2 处，索引 1/2）
 *  · `pm_skinship.mask/hide`（1 处，索引 3 —— 这条我们本来就不画）
 * 其余帧没有这个键 ⇒ `of = f`，与旧版逐字节一致。
 *
 * `--ei occ 0` 可关掉回到线性插值做 A/B。
 */
@Volatile var occEasingOn = true

/** `--ei occdbg 1`：逐条打印带 `occ` 的 content 在段内的 f/of/opa（最多 [occDbgLeft] 条，之后静音）。
 *  用于对 PC 录屏做 A/B：默认为关。 */
@Volatile var occDbg = false
@Volatile var occDbgLeft = 0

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

    class Icon(val left: Float, val top: Float, val w: Float, val h: Float, val ox: Float, val oy: Float,
           /** attr: 2 = 贴图没有 alpha 通道（整块不透明，黑底加法光晕，如 0092） */
           val attr: Int = 0)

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
        val hasColor: Boolean = false,
        /**
         * 帧上 `color` 的原始值（**只有 `mask` 的 0x200 位存在时才有意义**，否则 0）。
         * EX25：渲染器现在真的用它了 —— `color == -1`（纯白 `0xFFFFFFFF`）且**没写 bm** 的副本
         * 按**加法**画（见 `StageRenderer.blendFor`）。
         *
         * 数据依据（全库扫描 `assets_lite` 下 motion 目录的全部 json）：带 color 位的帧 **132** 个，
         * 其中 **110** 个是 `color:-1`，且只出现在"闪光/按下副本"这种写法里 —— 四个 EXTRA 面板的
         * `press` 闪层、CONFIG 的 `press`/`cursor_*`/`btn_slider_knob`、标题胶囊 `bt_START/{on,press}`；
         * 另 22 个是灰色 tint（`0x666666FF`/`0x999999FF`，只在 `thumbnail/{over,out}`），
         * **不**走加法、保持原样（见 `work/_ex25_notes.md` §1.4）。
         */
        val color: Int = 0,
        /**
         * 网格变形（content.mesh.bp，32 个 float = 4×4 的 16 个顶点 (x,y)）。
         *
         * **语义（本轮离线验证，见 work/_r38_mesh.md）**：bp 是**目标位置**、不是位移 ——
         * 归一化到该层自己的矩形（0,0 = 左上、1,1 = 右下）。证据：pm_extra_diary 的 11 条 bp
         * 每一行 y 都按 0 / 0.33 / 0.67 / 1 递增、每列 x 单调递增，四角基本落在 0/1；
         * 只有「被翻起来的那个角」会明显内缩（0.86、0.62…），正是纸张在透视里被压窄。
         * 16 个点就是**网格顶点本身**（不是贝塞尔控制点）：mesh.cc 全库恒为 null，
         * 引擎侧只有 IEmotePlayer::SetMeshDivisionRatio（细分率，见 E-mote SDK 手册
         * work/_emote_manual/api_tuning.html），所以按「格内双线性、逐格细分」渲染。
         *
         * null = 这一层不形变（数据里 bp:[] 的两帧也归到 null，见 pm_extra_diary 的 base）。
         * 全库只有 pm_extra_diary 的 diary/next|prev 用到（13 条，其中 11 条带 32 个 float）。
         */
        val mesh: FloatArray? = null,
        /**
         * 帧上的 `ox`/`oy`：**图标锚点偏移**（原点 = 图标自带 originX/Y + ox/oy）。
         * 全库只有 `pm_skinship` 的 11 帧用到（`close_button` 的 `setsumei` 文字是 ox=-1/oy=-23，
         * 换装名 popup 是 -100/36）。不生效的话「抜ける」会比原版高 23 单位、压住按钮。
         */
        val ox: Float = 0f, val oy: Float = 0f, val hasOxy: Boolean = false,
        val fx: Float = 0f, val fy: Float = 0f,
        /**
         * **不透明度通道**（`opa`）的曲线索引（帧上的 `occ`）：<0 = 没写，保持线性。
         * 与 [ccc]（位置）/ [zcc]（缩放）是**同一张 easing 表的不同通道**；
         * 放在参数表最后是为了不动现有构造点（有默认值）。
         * 数据面与语义见文件头的 [occEasingOn]。
         */
        val occ: Int = -1,
        /**
         * **角度通道**（angle）的曲线索引（帧上的 acc，mask 位 **0x1000**）：<0 = 没写，保持线性。
         * 出处：docs/源码结论.md §「五个键 ccc/occ/acc/zcc/scc，共用同一张 easing 表，
         * 由 mask 位 0x800/0x8000/0x1000/0x2000/0x4000 保护」。
         * 数据面：全库只有 3 帧带 acc —— 其中就有消息窗等待沙漏
         * （pm_main.json → MSGWIN/key_wait/keywait07 t=0：acc:2、mask 4096=0x1000），
         * 也就是「沙漏翻面」的角速度曲线。EX441 之前它被丢掉 ⇒ 翻面按线性走。
         */
        val acc: Int = -1

    )
    class Layer(
        val type: Int, val label: String,
        val frames: JSONArray, val children: List<Layer>,
        /** type=4 粒子层：可选粒子动作（对象/状态）与上限 */
        val particleMotions: List<Pair<String, String>> = emptyList(),
        val particleMax: Int = 0,
        /**
         * `particleDeleteOutsideScreen`（数据原值 0/1）：1 = 飞出屏幕就删。
         * `pm_title` 里 `bt_START/on` 的 `アイラ1` 是 1，`TITLE_MENU_BASE/cursor` 是 0。
         * ⚠️ 实测（`work/_pc_particle.md`）：标题卡录屏里胶囊周围**看不到粒子**；
         *    菜单粉点的寿命中位 6 帧、**从未出屏**（原地淡出）—— 所以这个标志
         *    不是"寿命"的唯一来源，寿命机制仍未取证（见该文件"不知道"清单）。
         */
        val particleDeleteOutside: Boolean = false,
        /**
         * `particleApplyZoomToVelocity`：0=不作用、1=速度×随机缩放 s、2=速度÷s、≥3=不作用；
         * 且 `particleFlyDirection==2` 时整体跳过（引擎 0x1012f660）。
         * 我们这颗 touch_effect 是 1 ⇒ 20 颗粒子速度各不相同（s∈[1,2]），不是一个薄环。
         */
        val particleApplyZoomToVelocity: Int = 0,
        /**
         * `particle`（layer 键，引擎 +0x04）：**出生散布模式**，不是数量/间隔/寿命
         * （0x1012ed62 三路分派）。0=点发射全 0；1=随机散布；2=rand*2-1 的 [-1,1] 方向；≥3 退化为 0。
         * 散布半径取 `prt.range`（mask bit5），我们这颗 touch_effect 的 mask=31 没有 range ⇒ 半径 0。
         * ⚠️ 2026-11-11（EX233）：旧的 `particleInterval` 字段已删除 —— 它把 `particle` 当"发射间隔帧"，
         *    与引擎不符（间隔由 `trigger=0` 时的 `60/f` 决定，见 work/_fxreport2_引擎补查.md）。
         */
        val particleSpread: Int = 0,
        /** `particleTriVolume`（引擎 +0x0E）：散布时第 3 分量要不要随机 */
        val particleTriVolume: Boolean = false,
        /** EX665（eluna emote.rs:2264-2269）：particleInheritOpacity 缺省 1；particleFlyDirection 缺省 0；particleAccelRatio 缺省 1 */
        val particleInheritOpacity: Int = 1,
        val particleFlyDirection: Int = 0,
        val particleAccelRatio: Float = 1f,
        /** EX479：`joinTarget` —— 同一组的层共享一次变换（摩天轮 = 轮子 + 轿厢两层） */
        val joinTarget: Int = 0
    )
    /**
     * 一个离散/连续参数（数据 `layer.parameter[i]`）。
     *
     * 只有两种，判据是数据自己的 `discretization` 字段（全仓扫过，见 `work/_ex7_notes.md` §3）：
     *  · `discretization:1`（离散）：`division == rangeEnd`（`no` 89、`comment` 81、`select` 4、`count` 9…），
     *    **取值就是帧号**；
     *  · `discretization:0`（连续）：值是 `[rangeBegin, rangeEnd]` 里的比例，
     *    帧号 = `(v − rangeBegin)/(rangeEnd − rangeBegin) × division`
     *    （`scroll` 的帧正好到 t=30 = division；`slider` 的两帧在 t=0/t=1 = division）。
     * 全仓连续参数只有 6 个：`pm_extra_{music,memory}` 的 `base_slider/slider` 与
     * `music|memory/{up,down}_scroll` 的 `scroll`。
     */
    class ParamSpec(val division: Float, val discrete: Boolean, val lo: Float, val hi: Float) {
        /** 把外部给的值换算成该状态时间轴上的帧位置 */
        fun frameOf(v: Float): Float {
            if (discrete) return v.coerceIn(0f, division)
            val span = hi - lo
            val u = if (span > 0.000001f) (v - lo) / span else 0f
            return (u.coerceIn(0f, 1f)) * division
        }
    }

    class State(
        val lastTime: Float, val loopTime: Float,
        val layers: List<Layer>, val priority: JSONArray, val paramRange: Map<String, ParamSpec>
    ) {
        /**
         * 扁平下标 → 该层在 `priority` 数组里的**位置**（rank，0 = 最前）。
         * `-1` = 这条数组里没提到它（按原序补后）。
         *
         * 为什么要它（EX17）：`priority` 的扁平下标是**整棵树**的下标（先父后子），
         * 以前只用它排**顶层**，容器内部的子层仍按层树原序画 —— 于是
         * `config` 的 `right_pane_basic/normal`（10 个扁平层全挂在唯一顶层 `layer` 下）里，
         * `basic_win`(7) 永远最后画、盖住所有行。按 rank 排子层就对了。
         */
        var flatRank: IntArray = IntArray(0)
        /** 每一层对象 → 它的扁平下标（构造平表时填一次） */
        val flatOf = HashMap<Layer, Int>()

        /** 该层在绘制顺序里的 rank（越大越靠里/越先画）；拿不到返回 -1 */
        fun rankOf(l: Layer): Int {
            val i = flatOf[l] ?: return -1
            return if (i in flatRank.indices) flatRank[i] else -1
        }
    }

    /** 一个待绘制的部件（已换算成绝对屏幕坐标，中心为原点） */
    class Part {
        var tex = ""          // tex#00N
        var icon = ""
        var cx = 0f; var cy = 0f     // 中心（960x544 坐标系）
        var sx = 1f; var sy = 1f
        var opa = 1f
        var angle = 0f
        // EX479：层上的 joinTarget（同组图层共享一次变换；0 = 不参与）。见 applyJoin()
        var join = 0
        // 旋转轴覆盖（同组图层要用组锚点转，不能各转各的）
        var hasPivot = false
        var pivotX = 0f
        var pivotY = 0f
        var bm = 0
        /** 本帧是否显式写了 `bm`（`mask` 位 0x20000）；false 时引擎不清零（逆向结论） */
        var bmExplicit = true
        /** 本帧是否写了 `color`（`mask` 位 0x200）—— 判据实验用，见 [Content.hasColor] */
        var hasColor = false
        /** 本帧 `color` 的原值（EX25：`-1` = 纯白副本 ⇒ 按加法画，见 [Content.color]） */
        var color = 0
        var label = ""
        /** 最外层**嵌套层**的 label（例如面板格子是 `bt_03`）——渲染器按它做"第 N 格"的取舍 */
        var srcLayer = ""
        /**
         * 裁剪窗（type=7 的 `clip` 层）：**960×544 舞台坐标**里的矩形 `[x, y, w, h]`（左上角 + 宽高），
         * null = 不裁剪。数据出处：`pm_extra_album` 的 `album/left|right` 里
         * `clip` 层的一帧 `{"coord":[120,10],"zx":23,"zy":13,"mask":98}` ⇒ 368×208 px @(1920,160)。
         */
        var clip: FloatArray? = null
        /** 帧上的 fx/fy（1 = 水平/垂直翻转）；R 按钮 over 靠 fx=1 区分于 L */
        var flipX = false
        var flipY = false
        // type=4 粒子发射器（目标为空的部件）
        var emitter = false
        /** EX413：发射器来自哪个对象/状态（`bt_START/on` 的发射器在**菜单**里也还在部件表里 ——
         *  `menuCardVisible` 那两趟会一直画卡片层 —— 必须按来源过滤，否则菜单里会在 START 位置冒粒子） */
        var srcObj = ""
        var srcState = ""
        // prt 缺省值按引擎口径（emotedriver_d 反汇编：零化后写死 f=10/10、v=0/0、a=0/0、z=1/1、trigger=0、range=0）
        var pTrigger = 0                      // 0=周期发射（每 60/f 帧一颗）、1=触发帧一次爆 f 颗
        var pFmin = 10f; var pFmax = 10f      // trigger=0 时是频率(Hz)；=1 时是本次爆发颗数区间
        var pVmin = 0f; var pVmax = 0f        // 速度（px/帧）
        var pAmin = 0f; var pAmax = 0f        // 方向角（度）
        var pZmin = 1f; var pZmax = 1f        // 缩放（引擎消费点未定位，暂按随机缩放区间）
        var eW = 32f; var eH = 128f           // 发射区域（px）
        var pMotions: List<Pair<String, String>> = emptyList()
        var pMax = 20
        /** particleApplyZoomToVelocity（0/1/2）：1 ⇒ 粒子速度再乘自己的随机缩放 s */
        var pApplyZoomToVelocity = 0
        /** particle：出生散布模式（0 点发射 / 1 随机散布 / 2 [-1,1] 方向 / ≥3 退化为 0） */
        var pSpreadMode = 0
        /** particleTriVolume：散布时第 3 分量是否随机 */
        var pTriVolume = false
        /** prt.range（mask bit5）：散布半径；我们的数据没有 range ⇒ 0 */
        var pRange = 0f
        /** EX412：`trigger=1` 那一帧的**帧号**（`bt_START/on` 的发射器 = t=40），用于按循环周期重新上膛 */
        var pTriggerAt = 0f
        /** EX412：该状态的循环周期（lastTime − loopTime，帧；0 = 不循环，只爆一次） */
        var pPeriod = 0f
        /** particleDeleteOutsideScreen（数据原值）：1 = 飞出屏幕就删 */
        var pDeleteOutside = false
        /** EX665：particleInheritOpacity（eluna 缺省 1：1 才把母层 opa 乘给粒子）；particleFlyDirection；particleAccelRatio */
        var pInheritOpacity = 1
        var pFlyDir = 0
        var pAccelRatio = 1f
        /**
         * 网格变形（32 float，见 [Content.mesh]）。null = 这一层画普通四边形。
         * 有值 ⇒ 渲染器按 4×4 格点细分三角形（见 StageRenderer.drawMeshQuad）。
         */
        var mesh: FloatArray? = null
        /**
         * **网格所属层**的舞台矩形 [x, y, w, h]（960×544 坐标系、未乘 k、原点在屏幕左上）：
         * x = ox + cx − icon.originX·sx，其余同理。bp 的 (u,v) 就是相对这个矩形归一化的。
         *
         * 为什么每个部件都带它：被 mesh 覆盖的不只是「那一层自己的四边形」—— left_mesh 下面
         * 挂着 page/text 子实例（旧页的文字），子实例必须**跟着同一张纸一起弯**，否则字会浮在
         * 纸外面（离线原型 _r26ev/_r38/proto/cmp_textfollow_t7.png 右半就是「不跟随」的样子）。
         */
        var meshRect: FloatArray? = null
        /** true = 这块部件就是 mesh 的**主人**（细分密一些）；false = 从祖先继承来的 */
        var meshOwn = false
        /** 帧上的 `ox`/`oy`：图标锚点偏移（见 [Content.ox]）。hasOxy=false 时用图标自带 origin */
        var ox = 0f
        var oy = 0f
        var hasOxy = false

        /** EX636：逐字段复制（缓存模板用；可变数组/列表做浅拷贝，避免共享被改）。 */
        fun copyOf(): Part {
            val p = Part()
            p.tex = tex; p.icon = icon
            p.cx = cx; p.cy = cy
            p.sx = sx; p.sy = sy
            p.opa = opa; p.angle = angle; p.join = join
            p.hasPivot = hasPivot; p.pivotX = pivotX; p.pivotY = pivotY
            p.bm = bm; p.bmExplicit = bmExplicit; p.hasColor = hasColor; p.color = color
            p.label = label; p.srcLayer = srcLayer
            p.clip = clip?.copyOf()
            p.flipX = flipX; p.flipY = flipY
            p.emitter = emitter; p.srcObj = srcObj; p.srcState = srcState
            p.pTrigger = pTrigger; p.pFmin = pFmin; p.pFmax = pFmax
            p.pVmin = pVmin; p.pVmax = pVmax; p.pAmin = pAmin; p.pAmax = pAmax
            p.pZmin = pZmin; p.pZmax = pZmax; p.eW = eW; p.eH = eH
            p.pMotions = pMotions.toList()
            p.pMax = pMax; p.pApplyZoomToVelocity = pApplyZoomToVelocity; p.pSpreadMode = pSpreadMode
            p.pTriVolume = pTriVolume; p.pRange = pRange; p.pTriggerAt = pTriggerAt; p.pPeriod = pPeriod
            p.pDeleteOutside = pDeleteOutside
            p.pInheritOpacity = pInheritOpacity; p.pFlyDir = pFlyDir; p.pAccelRatio = pAccelRatio
            p.mesh = mesh?.copyOf(); p.meshRect = meshRect?.copyOf(); p.meshOwn = meshOwn
            p.ox = ox; p.oy = oy; p.hasOxy = hasOxy
            return p
        }
    }

    val w: Float
    val h: Float
    /**
     * 递归上限。**不是**"够用就行"的经验值，而是按数据里最深的实例链算出来的：
     * EXTRA 的 MEMORY 格子是
     * `memory/normal → bt_lay → bt_NN → bt_memory/bt → select → off → base → ontype`（7 跳），
     * 而同一格的小标题还要再深两跳：
     * `off → base(:ontype) → comment_lay → comment → bt_memory/oncomment`（9 跳）。
     * 旧上限 6 正好把「小标题」和「NEW 角标」整条链切掉 —— 画面上只剩类型图标，
     * 取证见 `work/_ex7_notes.md` §6。取 12 留一倍余量（数据里没有环，纯防御）。
     */
    private val MAX_DEPTH = 12
    private val pages = HashMap<String, JSONObject>()      // 页名 → source 节点
    private val objects = HashMap<String, JSONObject>()    // 对象名 → motion 节点
    private val stateCache = HashMap<String, State>()
    private val iconCache = HashMap<String, Icon?>()
    private val easings = ArrayList<Easing>()              // 顶层 easing（引擎的缓动曲线表）
    private var dbg = 0
    /** 当前生效的裁剪窗（type=7 clip 层）；null = 不裁剪。采样过程中按栈式进出。 */
    private var curClip: FloatArray? = null

    /**
     * type=7 裁剪窗的舞台矩形。数据：`pm_extra_album` 的 `album/left|right` 里 `clip` 层的一帧是
     * `{"coord":[120,10],"zx":23,"zy":13,"mask":98}`（mask 98 = coord+zx+zy 都有）；
     * `coord` 是**中心**，`zx/zy` 不是普通图层的缩放系数。
     *
     * 单位是 **32 px / 单位**（= 半宽半高 16px 单位）。这不是拍脑袋，是拿**三个面板的滚动区实测反推**的
     * （`zx*16` 只有一半，会把胶片裁掉一半，实测出图见 `work/_ex7_shots/turn_right/t01_right.png`）：
     *
     * | clip | 数据 zx×zy | ×32 ⇒ 像素 | 该面板真正的格子区（由 `bt_NN` 的 coord 与 icon 尺寸算） |
     * |---|---|---|---|
     * | `memory/up|down|*_scroll` | 21×9  | 672×288 | 7 列 × 96 = 672、3 行：(80−(−120)) + 88 = 288 |
     * | `music/up|down|*_scroll`  | 22×12 | 704×384 | 行宽 674、5 行：4×80 + 58 = 378 |
     * | `album/left|right`        | 23×13 | 736×416 | 3 列：(350−(−110)) + 234 = 694、3 行：(140−(−120)) + 128 = 388 |
     *
     * 三个都刚好把滚动区包住（比格子区大 0~40 px 的留边），`zx*16` 则只有一半。
     * 返回 `[x, y, w, h]`（左上角 + 宽高，960×544 舞台坐标）。
     */
    private fun clipRectOf(c: Content, ox: Float, oy: Float): FloatArray {
        val cw = c.zx * CLIP_UNIT
        val ch = c.zy * CLIP_UNIT
        return floatArrayOf(ox + c.cx - cw / 2f, oy + c.cy - ch / 2f, cw, ch)
    }

    /**
     * EX273：裁剪窗合法性守卫。
     * 现场（2026-11-12 22:37:05）出现过一条 **垃圾裁剪窗**：
     * `human/0098 ... clip=-67489.0,30928.64,160.0,32.0` —— 尺寸对（160×32 就是好感度条的窗），
     * 位置却飘到几万像素外，于是这张脸（以及同窗里的 R 按钮）被整块裁掉，
     * 表现就是"canvas 层崩了：UI 少了一块，重启才好"。
     * 与其让一个坏窗口把部件裁没，不如当作"不裁剪"——宁可多画，也别凭空少东西。
     */
    private fun saneClip(r: FloatArray?): FloatArray? {
        if (r == null) return null
        for (i in 0..3) if (!r[i].isFinite()) return null
        if (r[2] <= 0.5f || r[3] <= 0.5f) return null
        if (kotlin.math.abs(r[0]) > 20000f || kotlin.math.abs(r[1]) > 20000f) {
            if (clipDbg++ < 5) AppLog.w("PMEmote",
                "clip: 丢弃离谱裁剪窗 " + r.joinToString(","))
            return null
        }
        return r
    }
    private var clipDbg = 0
    private var clipDetailDbg = 0

    /** type=7 裁剪窗 `zx/zy` 的像素单位（见 [clipRectOf] 的三面板算式） */
    private val CLIP_UNIT = 32f

    /** 原始 `motioninfo`（`config` 的三张 genBtnDef 表在这里面，见 StageRenderer.cfgTable） */
    private val motionInfoJson: org.json.JSONArray? = JSONObject(src).optJSONArray("motioninfo")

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

    /** EX292：♪NOW PLAYING 的循环周期（帧）。<=0 = 用数据里的 loopTime/lastTime；
     *  `--ei nploop 40` 可以试"连续弹"的观感（数据 81 帧里有 0~40 弹跳 + 40~81 静止）。 */
    @Volatile var nowPlayingLoop = -1f

    /** 某个 `tex#00N/icon` 的像素宽高（取自 `source.<page>.icon.<name>.width/height`） */
    fun iconSize(tex: String, icon: String): Pair<Float, Float>? {
        val pg = pages[tex] ?: return null
        val ic = pg.optJSONObject("icon")?.optJSONObject(icon) ?: return null
        return ic.optDouble("width", 0.0).toFloat() to ic.optDouble("height", 0.0).toFloat()
    }

    /** 原始 `motioninfo` 数组（`config` 的 `genBtnDef` 三张表就在里面，见 StageRenderer.cfgTable） */
    fun motionInfo(): org.json.JSONArray? = motionInfoJson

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
                it.optDouble("originX", 0.0).toFloat(), it.optDouble("originY", 0.0).toFloat(),
                it.optInt("attr", 0))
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
        val params = HashMap<String, ParamSpec>()
        val pa = mv.optJSONArray("parameter")
        if (pa != null) for (i in 0 until pa.length()) {
            val p = pa.getJSONObject(i)
            val id = p.optString("id")
            val div = p.optDouble("division", 0.0).toFloat()
            if (id.isNotEmpty() && div > 0f) {
                params[id] = ParamSpec(
                    div,
                    p.optInt("discretization", 1) != 0,
                    p.optDouble("rangeBegin", 0.0).toFloat(),
                    p.optDouble("rangeEnd", div.toDouble()).toFloat()
                )
            }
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
            pms, o.optInt("particleMaxNum", 0),
            o.optInt("particleDeleteOutsideScreen", 0) != 0,
            o.optInt("particleApplyZoomToVelocity", 0),
            o.optInt("particle", 0),
            o.optInt("particleTriVolume", 0) != 0,
            o.optInt("particleInheritOpacity", 1),
            o.optInt("particleFlyDirection", 0),
            o.optDouble("particleAccelRatio", 1.0).toFloat(),
            o.optInt("joinTarget", 0))
    }

    /** 某个状态的总时长（帧）。粒子寿命按粒子动作自己的 `lastTime` 取，不再硬编码。 */
    fun stateLastTime(obj: String, state: String): Float = st(obj, state)?.lastTime ?: 0f
    /**
     * 某个状态的循环下界（帧）。EX412：`bt_START/on` = 101 / loop 40 ⇒ 周期 **61 帧**，
     * 发射器内容在 t=40（`prt.trigger=1`）⇒ 每 61 帧爆一次，不是整个会话只爆一次。
     */
    fun stateLoopTime(obj: String, state: String): Float = st(obj, state)?.loopTime ?: -1f

    /**
     * EX442：**type=7 掩膜窗**在 [t] 帧的矩形（舞台坐标：左上角 + 宽高）。
     *
     * 语义（由数据反推、两条独立用例都对上）：
     *  · 坐标是**左上角**，相对舞台中心 (480,272) 记 —— 不是"以 coord 为中心"；
     *  · 尺寸 = `zx * 32` × `zy * 32`（type=7 的 1 单位 = 32px）。
     * 用例①：`pm_help/help/show` 的 `レイヤ1`：coord(-480,-272)、zx/zy 从 1 长到 30/17
     *        ⇒ 从舞台左上角 (0,0) 的 32×32 长到整屏 960×544（用户说的"从左上角开始向四周扩散"）。
     * 用例②：`pm_systemmenu/SystemMenu/on` 的同款背景窗（EX426 当时靠临时分支凑出来）。
     */
    fun maskRect(obj: String, state: String, t: Float): FloatArray? {
        val s = st(obj, state) ?: return null
        for (L in s.layers) {
            if (L.type != 7) continue
            // EX443：**帧是增量的** —— 一个帧只写它改动的字段（`coord`/`zx`/`zy`），没写的沿用上一帧。
            // 以前这里各帧独立取值 ⇒ `pm_help/help/show` 到 t=20 那帧（只写 zx/zy、没写 coord）
            // 的 coord 会变成 0 ⇒ 窗口从"左上角"跳到"以中心为原点"⇒ 揭幕到终点闪一下、只剩右下 1/4；
            // 收起时（t=0 只写 zx/zy）同理，从右下 1/4 开始缩。
            // 帧序列，每项 [time, cx, cy, zx, zy, type]
            val fr = ArrayList<FloatArray>(L.frames.length())
            // EX443：同一层的 coord 在**切状态时不会复位**（引擎里是同一个 layer 对象）。
            // 典型：`help/hide` 的 t=0 帧只写 zx/zy，coord 要沿用 `show` 里那句 (-480,-272)，
            // 否则收起会从"以中心为原点"的右下 1/4 开始缩。所以先用本对象**其它状态**里
            // 第一个写过的 coord 打底（优先 show/normal），再由本状态的帧覆盖。
            var cx = 0f; var cy = 0f
            runCatching {
                // objects[名字] **就是** motion 节点（不是外层对象），直接用它取各状态；
                // 早期写成 objects[obj].optJSONObject("motion") ⇒ 恒为 null ⇒ 打底失效（收起时 coord 从 0 起）。
                val mo = objects[obj] ?: return@runCatching
                val names = mo.keys().asSequence()
                    .sortedBy { when (it) { "show" -> 0; "normal" -> 1; else -> 2 } }
                for (sn in names) {
                    if (sn == state) continue
                    val ms = st(obj, sn) ?: continue
                    for (L2 in ms.layers) {
                        if (L2.type != 7) continue
                        for (k in 0 until L2.frames.length()) {
                            val c2 = L2.frames.getJSONObject(k).optJSONObject("content") ?: continue
                            val co2 = c2.optJSONArray("coord") ?: continue
                            if (co2.length() >= 2) {
                                cx = co2.optDouble(0).toFloat(); cy = co2.optDouble(1).toFloat()
                                return@runCatching
                            }
                        }
                    }
                }
            }
            for (k in 0 until L.frames.length()) {
                val f = L.frames.getJSONObject(k)
                val c = f.optJSONObject("content") ?: continue
                val co = c.optJSONArray("coord")
                if (co != null && co.length() > 0) cx = co.optDouble(0, cx.toDouble()).toFloat()
                if (co != null && co.length() > 1) cy = co.optDouble(1, cy.toDouble()).toFloat()
                // 尺寸**按帧**取：没写就 = 0（掩膜"这一帧没有面积"），不是沿用上一帧。
                // 依据：help/show 的 t=0 与 hide 的 t=20 都不写 zx/zy —— 前者是"从 0 长到整屏"，
                // 后者是"从整屏缩到 0"；若沿用就会两头都不动（收起时整屏停住再消失）。
                val zx = c.optDouble("zx", 0.0).toFloat()
                val zy = c.optDouble("zy", 0.0).toFloat()
                fr.add(floatArrayOf(f.optDouble("time", 0.0).toFloat(), cx, cy, zx, zy,
                    f.optInt("type", 0).toFloat()))
            }
            if (fr.isEmpty()) continue
            var i = -1
            for (k in fr.indices) if (fr[k][0] <= t + 0.0001f) i = k else break
            if (i < 0) i = 0
            val a = fr[i]
            val b = if (i + 1 < fr.size) fr[i + 1] else null
            val f = if (b != null && b[0] > a[0]) ((t - a[0]) / (b[0] - a[0])).coerceIn(0f, 1f) else 0f
            fun mix(x: Float, y: Float) = if (b != null && a[5] == 3f) x + (y - x) * f else x
            return floatArrayOf(480f + mix(a[1], b?.get(1) ?: a[1]), 272f + mix(a[2], b?.get(2) ?: a[2]),
                mix(a[3], b?.get(3) ?: a[3]) * 32f, mix(a[4], b?.get(4) ?: a[4]) * 32f)
        }
        return null
    }

    // ---- 时间线求值 -------------------------------------------------------

    /**
     * 取 t（帧）时刻生效的内容段，返回 [i, t0, t1]；返回 null = **这一刻这一层什么都不画**。
     *
     * 关键规则（EX9 修正）：`frameList` 里**没有 `content` 的帧是"终止帧"** ——
     * 从那一帧起这一层就没了，直到后面再出现带 content 的帧。
     * 旧实现只在"带 content 的帧"里找最后一个 ≤t 的，于是终止帧被完全忽略，
     * `bt_album/over` 的 `backlog`（灰色 ALBUM 字，t=0 有内容、t=15 终止）会**一直画着**，
     * 把后画上来的粉色 `backlog_on` 盖住 —— 实机表现就是"选中行只有圆圈变粉、字还是灰的"。
     * 取证：`work/_ex9_notes.md` §1；参考帧 `work/_rec_extra_tmp/st_20.00.png`（原版是粉字）。
     *
     * 同时保留原来的插值规则：t0 = 当前段起点，t1 = **下一个带 content 的帧**；
     * 若下一个是终止帧就不插值（t1 = t0，保持当前值）。
     */
    private fun segAt(frames: JSONArray, t: Float): FloatArray? {
        var i = -1
        for (k in 0 until frames.length()) {
            val f = frames.getJSONObject(k)
            if (f.optDouble("time", 0.0).toFloat() <= t + 0.0001f) i = k else break
        }
        if (i < 0) return null
        // 落在终止帧上（或其后）⇒ 这一层此刻不存在
        if (frames.getJSONObject(i).optJSONObject("content") == null) return null
        val t0 = frames.getJSONObject(i).optDouble("time", 0.0).toFloat()
        // EX293（引擎语义，源码出处 `third_party/eluna/crates/eluna/src/emote.rs:3756-3808`）：
        // **只有"当前帧 type==3 且下一帧不是 type 0"才允许补间**（原文注释：`Only a current type-3 frame
        // is allowed to interpolate to its immediate successor`）。type==2 是**关键帧/保持**：
        // 值在这一帧瞬间生效、一直保持到下一帧。以前我们对所有帧都线性补间 ⇒
        // ♪NOW PLAYING 的字母变成"慢慢升 + 慢慢落"（三角波），而原版是"瞬间弹起 + 缓落"，
        // 看起来上下幅度更大、更脆（用户："弹的没 pc 版上下动的大，频率是对的"）。
        if (frames.getJSONObject(i).optInt("type", 3) != 3) return floatArrayOf(i.toFloat(), t0, t0)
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
            (mask and 0x20000) != 0, (mask and 0x200) != 0,
            // `color` **只在 color 位存在时**才有值；其它帧给 0（渲染器不会把 0 当成白副本）
            if ((mask and 0x200) != 0) c.optInt("color", 0) else 0,
            meshOf(c),
            c.optDouble("ox", 0.0).toFloat(), c.optDouble("oy", 0.0).toFloat(),
            c.has("ox") || c.has("oy"),
            c.optDouble("fx", 0.0).toFloat(), c.optDouble("fy", 0.0).toFloat(),
            // EX300：不透明度通道的曲线索引（只有 opa 走它，见 [occEasingOn]）
            c.optInt("occ", -1),
            // EX441：角度通道的曲线索引（mask 0x1000 保护；沙漏翻面唯一的 acc:2 就走这里）
            c.optInt("acc", -1)
        )
    }

    /**
     * 读一帧的网格变形（content.mesh.bp）。
     *
     * 只接受**正好 32 个 float**（4×4×2）：`pm_extra_diary` 里两条 32 长的除外，
     * 另有两帧是 bp:[]（`base` 的整屏底、`prev/left_mesh` 的 t=0 淡入帧）⇒ 返回 null（不形变）。
     * 长度不对、或出现非有限值/离谱值（>8 个图层宽）一律当「不可用」—— 渲染器会退回普通四边形。
     */
    private fun meshOf(c: JSONObject): FloatArray? {
        val m = c.optJSONObject("mesh") ?: return null
        val bp = m.optJSONArray("bp") ?: return null
        if (bp.length() != 32) return null
        val r = FloatArray(32)
        for (i in 0 until 32) {
            val v = bp.optDouble(i, Double.NaN)
            if (v.isNaN() || v.isInfinite() || v > 8.0 || v < -8.0) return null
            r[i] = v.toFloat()
        }
        return r
    }

    @Volatile var opaZeroAsUnset = false

    /**
     * 逐层插值缓动的**实验开关**（key = "对象/状态/label"）。
     * 正常路径已经由数据驱动：帧上的 `ccc` → 顶层 `easing` 曲线（见 [Easing]）。
     * 这个钩子只在「要用录屏实测曲线覆盖数据」时用（做过 A/B，数据版更准，故默认为空）。
     */
    var easeFor: Map<String, (Float, Float, Float) -> Float> = emptyMap()

    /**
     * 在 [t0,t1] 段内插值两个 content。
     *
     * **三条进度各自独立**（PC 引擎每个通道各带一个曲线索引）：
     *  · `f`  —— 位置/角度/时间偏移（帧上的 `ccc`）
     *  · `zf` —— 缩放 zx/zy（帧上的 `zcc`，EX243）
     *  · `of` —— 不透明度 opa（帧上的 `occ`，EX300）
     * 三者默认相等 ⇒ 没写曲线索引的帧仍是线性，行为与旧版一致。
     *
     * ⚠️ 段首/段尾的早退必须**三个通道一起判**：否则"位置已经到位、opa 还没走完"的段
     * 会被当成终点直接返回 b（抖动一帧）。
     */
    private fun lerp(a: Content, b: Content, f: Float, zf: Float = f, of: Float = f,
                     af: Float = f): Content {
        if (f <= 0f && zf <= 0f && of <= 0f) return a
        if (f >= 1f && zf >= 1f && of >= 1f) return b
        fun m(x: Float, y: Float) = x + (y - x) * f
        /** 缩放通道（zx/zy）单独一条进度：PC 用帧上的 `zcc`→easing，**不是** `ccc` */
        fun mz(x: Float, y: Float) = x + (y - x) * zf
        /** 不透明度通道（opa）单独一条进度：PC 用帧上的 `occ`→easing */
        fun mo(x: Float, y: Float) = x + (y - x) * of
        /**
         * EX419（用户：「菜单的粒子出生后只沿一个方向旋转，现在过程中会突然反向」）：
         * 角度按**最短路径**插值（差 > 180° 就补/减 360°）。
         * `bt_START/star` 的帧是 0 → 90 → 180 → 360 → **179** → 359：
         * 直接线性插值会在 360→179 这一段**倒转 181°**（就是看到的"突然反向"），
         * 按最短路径则等价于 360→539（继续正转 179°），整圈都是同一个方向。
         */
        fun ma(x: Float, y: Float): Float {
            var d = y - x
            while (d > 180f) d -= 360f
            while (d < -180f) d += 360f
            // EX441：角度走**自己的**进度 af（帧上的 acc），不是位置的 f
            return x + d * af
        }
        // mesh：两边都有就逐顶点插值；只有一边有 ⇒ 沿用有值的那一边（中间帧没写 mesh 视为不变）。
        // 依据：`diary/next` 的 `left_mesh` f0 是**终止帧**（t<8 根本不画），f1..f3 每帧都写了 bp；
        // `prev/right_mesh` 的 f0 也是终止帧。真正需要「沿用」的只是段首有、段尾没写的写法。
        val mesh = when {
            a.mesh != null && b.mesh != null -> FloatArray(32) { a.mesh[it] + (b.mesh[it] - a.mesh[it]) * f }
            a.mesh != null -> a.mesh
            else -> b.mesh
        }
        val lerpedColor = if (colorLerpEnabled) lerpColor(a, b, f) else (if (a.hasColor) a.color else 0)
        val hasColorOut = if (colorLerpEnabled) colorLerpHad else a.hasColor
        return Content(a.src, a.icon, m(a.cx, b.cx), m(a.cy, b.cy), mz(a.zx, b.zx), mz(a.zy, b.zy),
            mo(a.opa, b.opa), ma(a.angle, b.angle), a.bm, m(a.timeOffset, b.timeOffset), true,
            a.ccc, a.zcc, a.bmExplicit, hasColorOut,
            // `color`：默认仍是**离散**（沿用段首帧的判定，press 闪层「4 帧亮 / 4 帧灭」靠它）；
            // EX330：`colorLerpEnabled` 时按**引擎语义**插值（eluna：`interpolate_native_packed_color`）——
            // 中性值 0x80 = 1.0×，「有 color → 没 color」也要渐变（CONFIG 滑条 `out` 的"慢慢变暗"就是它）。
            lerpedColor, mesh,
            if (a.hasOxy) a.ox else b.ox, if (a.hasOxy) a.oy else b.oy, a.hasOxy || b.hasOxy,
            a.fx, a.fy, a.occ, a.acc)
    }

    /**
     * EX330：按引擎（MODULATE2X）语义插值两帧的 `color`：每通道 `factor = c/127.5`，
     * **没有 color 的帧按中性 1.0** 参与插值；结果折回 int（`factor*127.5`），
     * 三通道都 ≈1 时 `hasColor=false`（等于不着色）。返回值还要配 hasColor，见 [lerpColorHasColor]。
     */
    private var colorLerpHad = false
    private fun lerpColor(a: Content, b: Content, f: Float): Int {
        fun fac(c: Content, sh: Int): Float =
            if (c.hasColor && c.color != 0) ((c.color shr sh) and 0xFF) / 127.5f else 1f
        var out = 0xFF shl 24
        var neutral = true
        for ((i, sh) in intArrayOf(16, 8, 0).withIndex()) {
            val v = fac(a, sh) + (fac(b, sh) - fac(a, sh)) * f
            if (kotlin.math.abs(v - 1f) > 0.01f) neutral = false
            val c = (v * 127.5f).toInt().coerceIn(0, 255)
            out = out or (c shl sh)
        }
        colorLerpHad = !neutral
        return if (neutral) 0 else out
    }

    /** `colorLerpEnabled` 时：把"是否着色"也交给 [lerpColor] 的结果（否则沿用段首帧） */
    @Volatile var colorLerpEnabled = false

    /** 某个状态在 t 时刻的绘制顺序（返回层下标，**首个是最前面**） */
    /**
     * 这一帧的**绘制顺序**：数组首元素 = **最前面（最后画）**，末元素 = 最里面。
     *
     * 方向已核对（EX12-B）：这份数据里 `priority` 数组就是"扁平层的倒序"，
     * 例如 `pm_extra_album/album/normal` 扁平序是 `0 panel_lay … 22 bt_08`、数组是
     * `[22,21,…,0]`，而 `panel_lay`（面板底板）必须在**最下**、`bt_0N`（格子）在上面 ⇒
     * 数组**末元素**才是最里面。`bt_album/over` 同理（`[8..0]`，`backlog`(0) 在最下）。
     * 把方向反过来会立刻崩：实测 `album/normal` 变成"整块面板底板盖住所有缩略图"
     * （见 work/_ex12_shots/after_flip/album.png）。
     */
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
        if (arr != null) {
            // ⚠️ `priority` 里的下标是**扁平树**（先父后子）的下标，不是 `layer[]` 的下标。
            // 例：`pm_extra_panel/bt_album/over` 只有 6 个顶层层，数组却是 `[8,7,6,5,4,3,2,1,0]`，
            // 6/7/8 是 `レイヤ1`(6) 和它的 `線選択クリップ`(7) → `線選択2`(8) ——
            // 以前用 `layers.getOrNull(li)` 直接取，6..8 全部取不到被**静默丢掉**，
            // 于是"从圆点往右伸出的长下划线"（`tex#000/0019` 795×22，只在 `レイヤ1` 里）
            // 从来没被画出来过（EX13 用户实机：只剩 55×1 那一小截）。
            // 现在把扁平下标映射回它的**顶层祖先**，按数组里第一次出现的次序排顶层顺序。
            val top = flatTopOf(s)
            val seen = BooleanArray(s.layers.size)
            val seq = ArrayList<Int>(s.layers.size)
            for (v in arr) {
                val ti = if (v in top.indices) top[v] else -1
                if (ti in s.layers.indices && !seen[ti]) { seen[ti] = true; seq.add(ti) }
            }
            for (i in s.layers.indices) if (!seen[i]) seq.add(i)   // 数组没提到的补齐
            // 方向：既有约定（首元素=最前，`sample()` 里反着画）。
            // 容器内子层另有 rank 表（见 [State.flatRank] / [sortedChildren]），两者配套。
            return seq.toIntArray()
        }
        val n = s.layers.size
        return IntArray(n) { n - 1 - it }
    }

    /**
     * 某一帧的 `priority` → 每条层的 rank 表（扁平下标 → 数组位置，0 = 最前）。
     * 顺便把 `Layer → 扁平下标` 填进 `s.flatOf`（只填一次）。
     */
    private fun ensureFlatRank(s: State, t: Float) {
        if (s.flatRank.isNotEmpty()) return
        // 先建平表（深度优先、先父后子）——与 `priority` 的下标口径一致
        val flat = ArrayList<Layer>(s.layers.size * 2)
        fun walk(ls: List<Layer>) {
            for (L in ls) { flat.add(L); walk(L.children) }
        }
        walk(s.layers)
        for ((i, L) in flat.withIndex()) s.flatOf[L] = i
        val n = flat.size
        val rank = IntArray(n) { -1 }
        var arr: IntArray? = null
        val pr = s.priority
        for (k in 0 until pr.length()) {
            val p = pr.getJSONObject(k)
            if (p.optDouble("time", 0.0).toFloat() <= t + 0.0001f) {
                val c = p.optJSONArray("content")
                if (c != null && c.length() > 0) {
                    arr = IntArray(c.length()) { c.optInt(it) }
                }
            } else break
        }
        val a = arr
        if (a != null) for ((pos, v) in a.withIndex()) if (v in 0 until n) rank[v] = pos
        s.flatRank = rank
    }

    /**
     * 递归 children 前给子层排序：按 rank **从大到小**（最里先画）。
     * 没有 rank 的层（或整条 priority 缺失）保持原序号，排在最后。
     *
     * 这就是 EX17 的缺口：`config` 的 `right_pane_basic/normal` 10 个扁平层都挂在
     * 唯一顶层 `layer` 下，只排顶层等于没排，于是 `basic_win`(rank 9 = 最里却在树里最后)
     * 被最后画、盖住所有行。按 rank 排后 `basic_win` 先画、行压在上面。
     */
    /** 当前正在采样的状态（递归里给 [sortedChildren] 用，和 `curVars` 同一套"全局上下文"写法） */
    private var curState: State? = null

    /**
     * EX275：采样锁。
     * `curClip` / `curNow` / `curState` / `curRoot` 都是**实例字段**，而同一个 doc 会被两个线程采样：
     * GL 线程画面板、UI 线程（overlay / 命中测试 / 名字气泡）也会调 `parts()`。
     * 两边一交错，裁剪窗就可能读到别人的中间值 —— 现场见到的
     * `clip=(-824, 20008, 160, 32)`（y 飘到 2 万）就是这么来的：R 按钮/好感度脸被整块裁掉。
     * 采样本身是毫秒级，直接串行化最省事（synchronized 可重入，递归采样不受影响）。
     */
    private val sampleLock = Any()

    private fun sortedChildren(s: State?, children: List<Layer>): List<Layer> {
        if (s == null || s.flatRank.isEmpty() || children.size < 2) return children
        return children.withIndex().sortedWith(compareByDescending<IndexedValue<Layer>> {
            val r = s.rankOf(it.value)
            if (r < 0) -2L else r.toLong()
        }.thenByDescending { it.index }).map { it.value }
    }

    /** 扁平树里每个下标 → 它的顶层祖先下标（深度优先、先父后子）。与 `priority` 的下标口径一致。 */
    private fun flatTopOf(s: State): IntArray {
        val out = ArrayList<Int>(s.layers.size * 2)
        fun walk(ls: List<Layer>, top: Int) {
            for ((k, L) in ls.withIndex()) {
                val t = if (top < 0) k else top
                out.add(t)
                walk(L.children, t)
            }
        }
        walk(s.layers, -1)
        return out.toIntArray()
    }

    /**
     * 求值：把一个状态在 t（帧）时的部件按「从后到前」追加进 out。
     * @param elapsed 全局已播帧数（给嵌套状态当自己的时钟；摩天轮/胶囊就是靠它循环）
     * @param params  参数（离散：帧号；连续：0..1 比例，见 [ParamSpec]）
     */
    fun sample(obj: String, state: String, t: Float, elapsed: Float,
               params: Map<String, Float>, ox: Float, oy: Float, opaMul: Float,
               out: MutableList<Part>, depth: Int = 0,
               selectFor: Map<String, Float> = emptyMap(), path: String = "",
               // 从祖先继承下来的网格变形（见 [Part.mesh]）：嵌套实例里的文字要跟着同一张纸弯
               mesh: FloatArray? = null, meshRect: FloatArray? = null) {
        if (depth > MAX_DEPTH) return
        val s = st(obj, state) ?: return
        curState = s
        // `select` 按「对象」给值：按钮的悬停/按下是每个 bt_* 各自的状态，
        // 用一个全局 select 会把所有按钮一起点亮。所以外层可以按对象名覆盖。
        val prm: Map<String, Float> = selectFor[obj]?.let { params + ("select" to it) } ?: params
        // 参数：直接拖动整条时间线（离散取原值、连续乘 division，见 [ParamSpec]）。
        // **没传的变量取数据里的 `rangeBegin`（= 初始值），不是"放任自流"**：
        // 脚本 `setVariable(name, v)` 只是改一个本来就有初值的量。以前这里只在"传了"时才拖，
        // 于是没传的变量会跟着状态自己的时钟往前跑 —— 实测后果：
        // ALBUM 翻页时 `bt_09..17`（脚本只写 no/disable，不写 new）的 `thumbnail/new`
        // 从时钟 0 一路播到帧 1，**凭空多出 9 个 NEW 角标**（`work/_ex7_shots/turn3/t01_right.png`
        // 左侧那列 NEW 就是它）。取初值 0 后角标消失，与原版一致。
        var tt = t
        for ((k, ps) in s.paramRange) {
            tt = ps.frameOf(prm[k] ?: ps.lo)
        }
        // 循环：`loopTime` = **循环下界**，回绕到 loopTime，周期 = lastTime − loopTime。
        // 出处（E-mote 运行时 `emotedriver.dll` 的静态逆向，见 `docs/源码结论.md` §五）：
        //   · 判据 `0x4413C`：`comiss [rbx+0x200](loopTime), 0.0` / `jbe` → loopTime<0 不循环
        //   · 算式 `0x441ED`：`t -= lastTime; t += loopTime;` 循环直到 `t < lastTime`
        //     ⇒ t ← t − (lastTime − loopTime)，`bt_START/on` 的 101−40 = 61 帧 = 实测周期
        //   · `loopEnd` 只存在于 `.mmo` 的命令行解析（timeline 命令），motion 运行时里**没有**
        // 摩天轮（615 帧）与光标脉动（61 帧）都靠它一直转/一直闪；不做取模就会在 lastTime 处「停住」。
        tt = loopTimeOf(s, tt)
        if (s.loopTime < 0f && s.lastTime > 0f && tt >= s.lastTime) tt = s.lastTime - 0.001f
        ensureFlatRank(s, tt)
        val order = orderAt(s, tt)
        // 数组首元素 = 最前面（见 [orderAt] 的方向核对）⇒ 反过来从最后画起
        for (oi in order.size - 1 downTo 0) {
            val li = order[oi]
            val L = s.layers.getOrNull(li) ?: continue
            if (L.type == 1) continue                     // area / 文字框：只用于命中与落点
            emitLayer(obj, state, L, tt, elapsed, params, ox, oy, opaMul, out, depth, selectFor,
                if (path.isEmpty()) curRoot else path, mesh, meshRect)
        }
    }

    /** `loopTime` 回绕（见 [sample] 里的逆向结论）。抽出来是因为 areaBoxes 也要用同一套。 */
    private fun loopTimeOf(s: State, t: Float): Float {
        var tt = t
        if (s.loopTime >= 0f && s.lastTime > 0f) {
            val len = s.lastTime
            val from = if (s.loopTime <= 0f) 0f else s.loopTime
            val span = len - from
            if (span > 0.0001f && tt >= len) {
                val d = (tt - from) % span
                tt = from + (if (d < 0f) d + span else d)
            }
        }
        return tt
    }

    /**
     * 画**一层**（含它的 children）。`sample()` 与「children 递归」共用这一条路径 ——
     * 这是本轮的**核心修正**：旧代码把「按层绑变量（`层名::变量`）」只写在 `sample()` 里，
     * 而 `bt_NN` 这类格子层是**容器的子层**，递归走的是另一条 `sampleLayers()`，
     * 于是 `setVariable("bt_01::no", v)` 永远进不去 ⇒ EXTRA 四页的格子全落到帧 0
     * （MUSIC 曲名空、ALBUM 全占位图）。取证见 `work/_ex7_notes.md` §1。
     */
    private fun emitLayer(obj: String, state: String, L: Layer, tt: Float, elapsed: Float,
                          params: Map<String, Float>, ox: Float, oy: Float, opaMul: Float,
                          out: MutableList<Part>, depth: Int, selectFor: Map<String, Float>,
                          path: String, mesh: FloatArray? = null, meshRect: FloatArray? = null) {
        if (depth > MAX_DEPTH) return
        // `setVariable("层名::变量", v)`：该层自己的变量并进它**整棵子树**的参数
        val vars = varsFor(L.label, params)
        // 本层在整棵树里的稳定路径：`对象名 / 父label/…/本层label`。
        // 只由 label 链构成（不含状态名），所以面板从 `normal` 切到 `down` 时同一个格子
        // 仍然算"同一个实例"，它的 `select` 过渡不会因为滚动而重播。
        val p2 = if (path.isEmpty()) L.label else path + "/" + L.label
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
            for (ch in sortedChildren(curState, L.children))
                emitLayer(obj, state, ch, tt, elapsed, vars, ox, oy, opaMul, out, depth + 1, selectFor, p2,
                    mesh, meshRect)
            return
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
                // 2026-11-11（EX243）：缩放通道走帧上的 `zcc`（PC 实测：线性 RMSE 0.757 / easing 0.456，
                // 且 touch_effect 的 3 层环在开头 5–10 帧会因线性插值**凭空多出一个内小环**）。
                // `--ei zcc 0` 可关掉做 A/B。
                val zf = if (zccEasingOn && cur.zcc >= 0) easeAt(cur.zcc, f) else ef
                // 2026-11-13（EX300）：**不透明度通道**走帧上的 `occ`（同一张 easing 表）。
                // 全库 48 处：拖动拖尾的环/闪、ALBUM/MOVIE 缩略图 over/press、HELP 的 title 淡入淡出。
                // 索引取自**段首帧**（与 ccc/zcc 同口径）；没写就是 `ef`（线性）。`--ei occ 0` 回退。
                val of = if (occEasingOn && cur.occ >= 0) easeAt(cur.occ, f) else ef
                // EX441：**角度通道**走帧上的 acc（mask 0x1000）。消息窗等待沙漏的翻面
                // （pm_main / MSGWIN.key_wait / keywait07 t=0：acc:2）就是它 —— 以前按线性走，
                // 180° 翻面的角速度曲线与 PC 不同，看起来"转速不对"。
                val af = if (cur.acc >= 0) easeAt(cur.acc, f) else ef
                c = lerp(cur, nxt, ef, zf, of, af)
                if (occDbg && cur.occ >= 0 && occDbgLeft > 0) {
                    occDbgLeft--
                    AppLog.i("PMEmote", "occ: " + obj + "/" + state + "/" + L.label +
                            " idx=" + cur.occ + " f=" + String.format("%.3f", f) +
                            " of=" + String.format("%.3f", of) +
                            " opa=" + String.format("%.1f", c.opa) +
                            " (" + cur.opa + "→" + nxt.opa + ")")
                }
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
            out.add(emitterPart(L, c, ox, oy, opaMul, i, obj, state))
            return
        }
        // 子树要继承的网格：本层若有 mesh，就是「本层矩形 + 本层 mesh」；否则沿用祖先的
        var childMesh = mesh
        var childRect = meshRect
        val nested = c.src.isNotEmpty() && !c.src.startsWith("tex#") && objects.containsKey(c.src)
        // EX291：type=3 实例层「src/icon 都空、但**层名 = 本对象的一个状态名**」⇒ 实例化本对象的那个状态。
        // 数据里共 14 处这样写（bt_panel/playing 的 nowplaying = ♪NOW PLAYING 的 11 个字母弹跳、
        // bt_memory/onunread 的 NEW、config 按钮的 on/out）。PC 引擎按**层名**解析，我们以前因为 src 空
        // 直接落到 icon("", "") = null 而**整棵子树跳过** ⇒ MUSIC 的 ♪NOW PLAYING 一直没画出来。
        val labelState = if (!nested && c.src.isEmpty() && c.icon.isEmpty() &&
            objects[obj]?.has(L.label) == true) L.label else null
        if (labelState != null) {
            // 循环交给 [sample] 里的 loopTime 回绕（bt_panel/nowplaying：loopTime=0、lastTime=81）。
            // EX292：`nowPlayingLoop > 0` 时用**它**当循环周期覆盖数据（A/B 用：PC 的 ♪ 波纹看着更连续，
            // 数据里 81 帧中 0..40 是 11 个字母错开弹、40..81 是静止 ⇒ 观感是"弹完停半拍"。
            var instT = instanceClock(p2, c)
            if (labelState == "nowplaying" && nowPlayingLoop > 0.5f && instT > nowPlayingLoop)
                instT %= nowPlayingLoop
            sample(obj, labelState, instT, instT, vars, ox + c.cx, oy + c.cy,
                opaMul * (c.opa / 255f), out, depth + 1, selectFor, p2, mesh, meshRect)
            return
        }
        if (nested) {
            // 嵌套状态用**自己的时钟**：该实例被创建 / 换内容的那一刻归零，之后按
            // `(现在 − 起始帧) + timeOffset` 推进（见 [instanceClock]）。
            // 实例状态**永远**是数据里写的 `icon`（`bt_00` 的 `thumbnail/disable`、`bt_01` 的
            // `bt_panel/bt`）—— 解锁/选中都在那个状态机自己的 `disable`/`select` 参数里，
            // 不需要、也不允许在这里"换状态"（旧 `curEnabled` 就是那样猜错的，见 notes §1.6）。
            val instT = instanceClock(p2, c)
            // 按层名覆盖实例的状态名 / 追加参数（EX16：CONFIG 每行的 cursor/toggle/slider 初始是
            // `disable`，要靠脚本按值切到 on/off/state/slider 才看得见；见 [curLayerState]）
            val stName = curLayerState[L.label] ?: c.icon
            val extra = curLayerParam[L.label]
            val subVars = if (extra == null) vars else vars + extra
            sample(c.src, stName, instT, instT, subVars, ox + c.cx, oy + c.cy,
                opaMul * (c.opa / 255f), out, depth + 1, selectFor, p2, mesh, meshRect)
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
                p.join = L.joinTarget ?: 0      // EX479：同组图层共享一次变换
                p.bm = c.bm
                p.bmExplicit = c.bmExplicit; p.hasColor = c.hasColor; p.color = c.color
                p.ox = c.ox; p.oy = c.oy; p.hasOxy = c.hasOxy
                p.flipX = c.fx != 0f; p.flipY = c.fy != 0f
                p.clip = saneClip(curClip)
                // 网格变形：bp 的 (u,v) 相对**本层矩形**归一化，矩形用 icon 的真实像素尺寸
                // （originX/Y 是锚点，zx/zy 是本层缩放）。子层（page/text）继承同一份 mesh + 矩形，
                // 这样文字会跟着纸一起弯（见 [Part.meshRect]）。
                val ownMesh = c.mesh
                if (ownMesh != null) {
                    var rx = ox + c.cx - ic.ox * c.zx
                    var ry = oy + c.cy - ic.oy * c.zy
                    var rw = ic.w * c.zx
                    var rh = ic.h * c.zy
                    // EX40（用户："PC 肯定没有重叠的边框，先按铺满整页来做"）：
                    // 卷页纸 `tex#000/0002` 是 440×440，但它自己印的那圈边框只占图标内 22..420（宽 398），
                    // 而书页框（`base` 的 `0000` 左页）宽 441 —— 按 1:1 画就会在页框里再套一圈小框。
                    // 源码里没有任何缩放（`left_mesh`/`right_mesh` 的所有帧 zx/zy 都是 1，只看得到 1~7px 的 coord 抖动），
                    // 所以按用户指示"铺满整页"：以**纸的中心**为基准放大 441/398 = 1.108，让纸印的框与页框重合。
                    // 只对 `pm_extra_diary` 的 `next`/`prev` 生效（全库只有这个包用 mesh），子层继承同一份矩形，
                    // 文字仍随纸弯（u,v 相对放大后的纸归一化，位移 <5%，肉眼不可辨）。
                    if (obj == "diary" && (state == "next" || state == "prev")) {
                        val F = 1.108f
                        val ccx = rx + rw / 2f; val ccy = ry + rh / 2f
                        rw *= F; rh *= F
                        rx = ccx - rw / 2f; ry = ccy - rh / 2f
                    }
                    val ownRect = floatArrayOf(rx, ry, rw, rh)
                    p.mesh = ownMesh; p.meshRect = ownRect; p.meshOwn = true
                    childMesh = ownMesh; childRect = ownRect
                } else if (mesh != null && meshRect != null) {
                    // 祖先有 mesh：这块部件（例如 left_mesh 下面的 page/text 文字）跟着同一张纸弯
                    p.mesh = mesh; p.meshRect = meshRect; p.meshOwn = false
                }
                out.add(p)
            }
        }
        // children 叠在自身之上
        if (L.children.isNotEmpty()) {
            // type=7 = 裁剪窗（`clip`）：它只是**遮罩** —— `coord`/`zx`/`zy` 是遮罩自己的位置与尺寸，
            // **不参与子层平移**。依据：`album/right` 的 `clip` 是 `coord(120,10) zx23 zy13`；
            // 若把 (120,10) 也加到子层，整条胶片在翻页时会被**下移 10px、右移 120px** ——
            // 实机用户看到的"格子下降了一点点"就是这个（逐帧对比 work/_ux/at/a004 vs a006）。
            //
            // EX13 补充：这条对**会动的**裁剪窗同样成立，而且正是"下划线长出来"的实现方式：
            //   · `pm_extra_panel/BG/show` 的 `レイヤ2`（zx=1 zy=18 → 32×576 的竖条窗）从上往下扫，
            //     窗里的竖轴/四个标记是**静止**的，看起来就是"标签列被扫出来"；
            //   · `bt_*/over` 里 `レイヤ1/線選択クリップ`（zx=25 zy=1 → 800×32 的横条窗）从 x=−265 扫到 535，
            //     窗里的 `線選択2`（`tex#000/0019` 795×22 长线）静止不动 ⇒ 长下划线**从左往右长出来**。
            //     若让子层跟着窗平移，长线会被推到窗外、整条被裁掉（EX13 实测：只剩 55×1 那一小截）。
            val isClip = L.type == 7
            val oldClip = curClip
            if (isClip) {
                val rc = clipRectOf(c, ox, oy)
                curClip = saneClip(rc)
                if (curClip == null && clipDetailDbg++ < 8) {   // 和 saneClip 的计数器分开，否则前 5 条就把预算用光
                    AppLog.w("PMEmote", "clip: 丢弃离谱裁剪窗 obj=" + obj + " state=" + state +
                        " path=" + path + " rect=" + rc.joinToString(",") + " ox=" + ox + " oy=" + oy)
                }
            }
            val cox = if (isClip) ox else ox + c.cx
            val coy = if (isClip) oy else oy + c.cy
            for (ch in sortedChildren(curState, L.children))
                emitLayer(obj, state, ch, tt, elapsed, vars,
                    cox, coy, opaMul * (c.opa / 255f), out, depth + 1, selectFor, p2,
                    childMesh, childRect)
            // 注：children 共用父层参数；按层绑的变量在进入各自嵌套层时由 varsFor 生效
            curClip = oldClip
        }
    }

    // ---------------- 嵌套实例自己的时钟（EX9）----------------
    //
    // 为什么不能拿全局时钟当实例时钟：
    //   · `pm_extra_panel/bt_album/over` 是 **61 帧**、`out` 是 **16 帧**（psb 的 `lastTime`），
    //     `pm_extra_memory/bt_memory/over` 60 / `out` 20、`NEW` **121 帧**（loopTime=0，会一直跳）。
    //     这些动作只在"实例刚被创建"的那一小段里有内容变化，之后是长静止段；
    //     用 `frameCount` 当 t ⇒ 一进面板就已经落在静止段 ⇒ 看起来是"瞬间切换/静态"。
    //   · 引擎侧每个 type=3 层是一个独立 MotionPlayer（`MotionPanel` 的子播放器），
    //     内容帧上的 `motion.timeOffset` 就是它的起始偏移 —— 说明它的 t 是**从实例创建算起**的。
    // 归属规则（最小且可验证）：同一个路径 + 同一个 `src/icon` ⇒ 同一个实例，时钟连续；
    // 内容变了（`off`→`over`、无→`NEW`）⇒ 视为新实例，t 归零。
    private class InstKey(val content: String, val start: Float)

    /**
     * 路径 → (内容签名, 起始帧)。
     *
     * EX48-②：**必须是线程安全的**。这张表是**两个线程**写的：
     *   · GL 线程：每帧 [instanceClock] 里 get/put（渲染时顺手建立实例）；
     *   · 主线程：[resetInstances] / [resetInstancesUnder]（extraMusicStop、换焦点、换页）。
     * 原来是 HashMap ⇒ 主线程 keys.removeAll{} 一边迭代、GL 线程一边 put，实测崩在
     * ConcurrentModificationException（EX47 真机反馈「点某首曲子会崩」；模拟器 2026-10-26 复现，
     * 栈：MotionDoc.resetInstancesUnder → StageRenderer.extraMusicStop → MainActivity.dispatchExtra）。
     * 换成 ConcurrentHashMap 后两边互不干扰。
     */
    private val instStart = java.util.concurrent.ConcurrentHashMap<String, InstKey>()
    // EX420（审查清理）：这里曾有 EX415 的"一次性实例年龄偏置"（`instBias/setInstanceBias/clearInstanceBias/biasFor`）。
    // 它在 EX416/EX418 用的是**错的层名** `bt_ISLA`（真实是 `isla`）⇒ 从来没生效；EX419 删掉最后一处调用后，
    // 整套已成死代码（`biasFor` 恒 0），而且 KDoc 声称"用完即删"、实现却从不删。整块删除，别再复活它。

    /** 当前这次采样的"现在"（帧）。递归中不变，只由 [parts]/[partsWithVars] 设定。 */
    private var curNow = 0f

    /**
     * 清空实例时钟 —— 面板/页面**重新打开**时调用，等价于引擎把那批子播放器重新创建
     * （证据：`ExtraMenuFunction.shutDown` 把 `m_extraBg` 析构后重新 `loadImage`，见
     * override.nut:3099-3118；`title_extra` 每次进菜单也重开面板，L6656-6661）。
     *
     * 清空之后**同一帧**创建的所有实例都以那一帧为起点 ⇒ 相位一致。这就是"没被动过的格子一起跳"
     * 的来路（EX10 用户澄清：原版是**全局面板共用一个时钟基准**，只有"动过"的格子才单独从 0 开始）。
     */
    fun resetInstances() { instStart.clear() }

    /**
     * 只重置**某一个槽位**（`bt_NN`）下面的实例 —— "被动过的格子"用它，其它格相位不动。
     *
     * 触发时机（EX10 模型）：焦点进入/离开该格（`select` 变）或滚动/翻页后该格内容变
     * （`no`/`comment`/`type`/`unread`）—— 这些都会体现在"该槽位的变量"上，
     * 由 StageRenderer.syncSlotResets 逐帧比对后调用本函数。
     */
    fun resetInstancesUnder(label: String) {
        if (label.isEmpty()) return
        val needle = "/" + label + "/"
        // EX48-②：先取快照再逐个删 —— 不在迭代器里做 remove（GL 线程同时在 put，见 [instStart]）。
        // 弱一致：这一拍新增的实例可能漏删，下一拍 [instanceClock] 会按「内容变了就归零」自己纠正。
        val doomed = instStart.keys.filter { k -> k.contains(needle) || k.endsWith("/" + label) }
        for (k in doomed) instStart.remove(k)
    }

    /** 该实例此刻的 t（帧）：内容没变就接着走，变了就归零。 */
    private fun instanceClock(key: String, c: Content): Float {
        val ck = c.src + "|" + c.icon
        val prev = instStart[key]
        val start = if (prev != null && prev.content == ck) prev.start else curNow
        if (prev == null || prev.content != ck) {
            instStart[key] = InstKey(ck, start)
            if (instDbg) AppLog.i("Plamemo",
                "inst NEW $key content=$ck start=$start now=$curNow")
        } else if (instDbg) {
            AppLog.i("Plamemo", "inst t=$key content=$ck t=${curNow - start}")
        }
        return (curNow - start) + c.timeOffset
    }

    /** 调试（`--ei animdbg 1`）：逐帧打印实例时钟，用来对"动画有没有在跑" */
    @Volatile var instDbg = false

    /**
     * EX46-①：某个层（label）下面**最年轻**的那个嵌套实例已经播了多少帧（null = 这一层现在没有实例）。
     *
     * 为什么需要它：用户报"MUSIC 停播时选中框会闪"，怀疑点在"实例时钟被每帧清零 ⇒ over 从
     * t=0 重播"。光看 `select` 变量的值证明不了这件事（值一直是 2/4 也可能每帧重启实例），
     * 所以渲染器在 `--ei musicdbg 1` 下把每格这个数逐帧打出来：**停止播放后它必须单调递增**。
     * 取"最年轻"（最小年龄）= 只要这一层里有任何一个子实例被重建，这个数就会掉回 0，
     * 正是要抓的现象（compare [resetInstancesUnder] / [instanceClock]）。
     */
    /** @param exclude 路径里含这一段的实例不算（MUSIC 用 "playing" 把 ♪ 那棵子树排除掉，
     *                 否则"起播/停播时 ♪ 子实例被重建（年龄掉到 0）"会被误读成"整格重播"） */
    fun instanceAge(label: String, exclude: String = ""): Float? {
        if (label.isEmpty()) return null
        val needle = "/" + label + "/"
        val skip = if (exclude.isEmpty()) null else "/" + exclude
        var best = Float.MAX_VALUE
        var hit = false
        for ((k, v) in instStart) {
            if (!(k.contains(needle) || k.endsWith("/" + label))) continue
            if (skip != null && k.contains(skip)) continue
            hit = true
            val d = curNow - v.start
            if (d < best) best = d
        }
        return if (hit) best else null
    }

    /**
     * 把 type=4 层做成一个「发射器部件」。抽成公共函数是因为它可能出现在**两层位置**：
     *  · 状态顶层（`TITLE_MENU_BASE/cursor` 的 `レイヤ1`）→ 走 [sample]；
     *  · 某个层的 children 里（`bt_START/on` 的 `アイラ1` 挂在 `layer[1]` 下面）→ 走 [emitLayer]。
     */
    /** EX412 取证：打印发射器的 opa 来源（pxdbg 打开时挂上，每秒几条） */
    @Volatile var emitterDbg = false
    private var emitterDbgN = 0

    private fun emitterPart(L: Layer, c: Content, ox: Float, oy: Float, opaMul: Float, i: Int,
                            objForPart: String = "", stateForPart: String = ""): Part {
        if (emitterDbg && emitterDbgN++ % 60 == 0) {
            AppLog.i("Plamemo", "emitPart " + L.label + " opaMul=" + opaMul + " c.opa=" + c.opa +
                " c.zx=" + c.zx + " c.zy=" + c.zy + " at=" + (ox + c.cx) + "," + (oy + c.cy))
        }
        val p = Part()
        p.emitter = true
        p.srcObj = objForPart
        p.srcState = stateForPart
        p.label = L.label
        p.cx = ox + c.cx
        p.cy = oy + c.cy
        p.angle = c.angle
        p.eW = 32f * c.zx
        p.eH = 32f * c.zy
        p.pMotions = L.particleMotions
        p.pMax = if (L.particleMax > 0) L.particleMax else 20
        p.pDeleteOutside = L.particleDeleteOutside
        p.pApplyZoomToVelocity = L.particleApplyZoomToVelocity
        p.pSpreadMode = L.particleSpread
        p.pTriVolume = L.particleTriVolume
        p.pInheritOpacity = L.particleInheritOpacity
        p.pFlyDir = L.particleFlyDirection
        p.pAccelRatio = L.particleAccelRatio
        p.opa = opaMul * (c.opa / 255f)
        val prt = L.frames.optJSONObject(i)?.optJSONObject("content")?.optJSONObject("prt")
        if (prt != null) {
            // prt.mask 是**子键存在位**，不是渲染掩码（引擎反汇编六处 test bl,1/2/4/8/0x10/0x20：
            // 0x10112ddc/0x10112e00/0x10112e45/0x10112e8a/0x10112ecf/0x10112f14），
            // bit0 trigger / bit1 f / bit2 v / bit3 a / bit4 z / bit5 range。
            // 位没置位时，即使 JSON 里有那个键，引擎也不读，保留缺省。
            // 2026-11-11（EX229）按这个口径改：此前是"JSON 里有就读"，对 pm_skinship（mask=31，除 range 全在）
            // 结果一样；对 mask 缺位的发射器（如 pm_title/cursor 的 mask=22 没有 trigger 位）会分叉。
            val pm = prt.optInt("mask", 0)
            fun has(bit: Int) = (pm and bit) != 0
            if (has(1)) p.pTrigger = prt.optInt("trigger", 0)
            if (has(2)) {
                p.pFmin = prt.optDouble("fmin", 10.0).toFloat()
                p.pFmax = prt.optDouble("fmax", 10.0).toFloat()
            }
            if (has(4)) {
                p.pVmin = prt.optDouble("vmin", 0.0).toFloat()
                p.pVmax = prt.optDouble("vmax", 0.0).toFloat()
            }
            if (has(8)) {
                p.pAmin = prt.optDouble("amin", 0.0).toFloat()
                p.pAmax = prt.optDouble("amax", 0.0).toFloat()
            }
            if (has(16)) {
                p.pZmin = prt.optDouble("zmin", 1.0).toFloat()
                p.pZmax = prt.optDouble("zmax", 1.0).toFloat()
            }
            if (has(32)) p.pRange = prt.optDouble("range", 0.0).toFloat()   // 散布半径（我们的数据没有）
        }
        // EX412：记下这一帧的帧号 —— `bt_START/on` 的发射器只在 t=40 有内容（trigger=1），
        // 而该状态 loopTime=40 / lastTime=101 ⇒ 每 61 帧回到 t=40 再爆一次。
        p.pTriggerAt = L.frames.optJSONObject(i)?.optDouble("time", 0.0)?.toFloat() ?: 0f
        return p
    }

    /** 便捷入口：状态在 elapsed 帧时的部件（从后到前） */
    fun parts(obj: String, state: String, elapsed: Float, params: Map<String, Float> = emptyMap(),
              selectFor: Map<String, Float> = emptyMap(), instRoot: String = ""): List<Part> =
        synchronized(sampleLock) {
            val out = ArrayList<Part>(24)
            curNow = elapsed
            curRoot = if (instRoot.isEmpty()) obj + "/" + state else instRoot
            sample(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, out, 0, selectFor)
            applyJoin(out)
            out
        }

    /**
     * EX479（用户："卡片的摩天轮那个载人的车厢没有和摩天轮整体一起运动"）：
     * PSB 的层可以带 joinTarget —— 同一组的层共享一次变换（E-mote 的 join）。
     * 摩天轮就是两层：tex#006（轮子，angle 帧写在它身上）+ tex#007（轿厢，自己**没有** angle 帧），
     * 两层的 joinTarget 都是 1。我们以前各画各的，所以轮子转、轿厢不动。
     * 这里把同组里"有角度"的那一层的角度与锚点套到同组其它层（各层绕**组锚点**转，而不是绕自己）。
     */
    private fun applyJoin(list: MutableList<Part>) {
        // EX482（用户："摩天轮厢体继续做"）：joinTarget 是默认值（全仓都是 1），不是分组键；
        // 真正的分组是**层名 label** —— 摩天轮的两层都叫 icon1（tex#006 轮子 / tex#007 轿厢），
        // PC 里同名的层是"一个逻辑图层的两张贴图"，共享同一次变换。
        // 所以按 label 分组：同组里谁有 angle，其余同组层就用它的角度、绕**它的锚点**转。
        if (list.size < 2) return
        var i = 0
        val n = list.size
        while (i < n) {
            val j = list[i].label
            if (j.isEmpty()) { i++; continue }
            var end = i
            while (end < n && list[end].label == j) end++
            if (end - i >= 2) {
                var src: Part? = null
                for (k in i until end) if (list[k].angle != 0f) { src = list[k]; break }
                if (src != null) {
                    // EX483（用户："厢体应该不旋转的，目前有轻微旋转，要去掉"）：
                    // 真实摩天轮的轿厢**保持竖直**，只沿圆周平移。所以同组里非"角度所有者"的层：
                    // **只把中心点绕组锚点转过去，自己的 angle 保持 0**（不跟着自转）。
                    val rad = Math.toRadians(src.angle.toDouble())
                    val cs = Math.cos(rad); val sn = Math.sin(rad)
                    for (k in i until end) {
                        val q = list[k]
                        if (q === src) continue
                        val dx = (q.cx - src.cx).toDouble()
                        val dy = (q.cy - src.cy).toDouble()
                        q.cx = (src.cx + (dx * cs - dy * sn)).toFloat()
                        q.cy = (src.cy + (dx * sn + dy * cs)).toFloat()
                        // angle 保持数据里的值（轿厢 = 0 ⇒ 不旋转）
                    }
                    src.hasPivot = true
                    src.pivotX = src.cx
                    src.pivotY = src.cy
                }
            }
            i = end
        }
    }

    /**
     * 和 [parts] 一样，但支持**按层名绑变量** —— 对应引擎的 `setVariable("bt_03::comment", n)`
     * （`override.nut` 里逐个格子调用的就是这套：`setVariable(_name + "::no", v)`、
     * `_name + "::new"`、`setDisable(_name, 1)`）。
     *
     * `layerVars` 的 key 形如 `"bt_03::comment"`：采样递归到 label 为 `bt_03` 的层时，
     * 把它后面的变量并进该层**整棵子树**的 `params`。这样**每格可以有不同参数**，
     * 面板自带的格子层就能直接画出正确内容 —— 不需要另画格子、也不需要手工补偿容器位移。
     *
     * 没有 `disabled`/`enabled` 参数：`setDisable(name, v)` 在引擎里就是
     * `setVariable("name::disable", v)`（motionpanel.nut:391-395），所以"隐藏/解锁"也要写成
     * `layerVars["bt_09::disable"] = 1f`，由数据自己的 `disable` 参数决定画出什么。
     *
     * @param t     面板自己那条时间轴的位置（`show`/`hide`/`left`/`right` 的过渡帧）
     * @param clock 嵌套实例自己的时钟（帧）。**必须和 `t` 分开**：原版每个格子按钮是一个独立
     *   MotionPlayer，切到 `over`/`press` 后从自己的 t=0 往前播（`thumbnail/over` 的
     *   `waku_b` t=0 是 `opa:0`、t=10 才淡入 —— 时钟恒为 0 时聚焦框永远不可见）。
     *   调用方传一个**单调递增的帧计数**即可。
     */
    fun partsWithVars(obj: String, state: String, t: Float,
                      params: Map<String, Float> = emptyMap(),
                      layerVars: Map<String, Float> = emptyMap(),
                      selectFor: Map<String, Float> = emptyMap(),
                      clock: Float = t, instRoot: String = "",
                      layerState: Map<String, String> = emptyMap(),
                      layerParam: Map<String, Map<String, Float>> = emptyMap()): List<Part> {
        return synchronized(sampleLock) {
            val out = ArrayList<Part>(24)
            curVars = layerVars
            curLayerState = layerState       // 按层名强制嵌套实例的**状态名**（CONFIG 的 cursor/toggle/slider，EX16）
            curLayerParam = layerParam       // 按层名给嵌套实例的额外参数（如 slider 的 `value`）
            curNow = clock                     // 嵌套实例的"现在"（与面板自己的 t 分开，见 instanceClock）
            curRoot = if (instRoot.isEmpty()) obj + "/" + state else instRoot
            try {
                sample(obj, state, t, clock, params, w / 2f, h / 2f, 1f, out, 0, selectFor)
            } finally {
                curVars = emptyMap()
                curLayerState = emptyMap()
                curLayerParam = emptyMap()
            }
            out
        }
    }

    /**
     * 按**层名**覆盖嵌套实例的状态名（EX16）。
     *
     * 为什么需要：CONFIG 的每一行是数据里就摆好的实例，初始 `icon` 是 `disable`
     * （`right_pane_basic/normal` 里 `toggle_QSEnable`/`cursor_QSEnable` 都是 `icon=disable`），
     * 画成 disable 就是"看不见" —— 原版是脚本按当前值逐项 `setSelect()`/`setVariable()` 把它们
     * 切到 `on`/`off`/`state`/`slider`。这里就用这张表把状态名换掉，值仍由数据自己的动画播。
     */
    private var curLayerState: Map<String, String> = emptyMap()
    /** 按层名追加参数（滑条的 `value`、开关的 `state`） */
    private var curLayerParam: Map<String, Map<String, Float>> = emptyMap()

    /**
     * 实例路径的根。默认 `对象/状态` —— **必须带状态名**：同一帧里可能同时画同一对象的两个状态
     * （标题卡就是 `TITLE_BG/stop` + `TITLE_BG/normal` 两层叠加），只按 label 链当键会让两层的
     * 同名实例互相覆盖内容签名，于是"内容每帧都在变"⇒ 时钟每帧归零 ⇒ 摩天轮不转。
     * EXTRA 面板反过来要**跨状态稳定**（滚动 normal→down 时同一个格子不该重播选中动画），
     * 所以那条路径显式传 `instRoot = 对象名`。
     */
    private var curRoot: String = ""

    /** 当前生效的"按层绑定的变量"（`partsWithVars` 期间有效） */
    private var curVars: Map<String, Float> = emptyMap()

    /**
     * 子树参数：命中的 `层名::变量` 覆盖到这一层之下的 `params`。
     * 变量名完全按脚本走：`override.nut` L3266-3284 用 `bt_XX::no` / `bt_XX::new`，
     * L3309-3316 用 `bt_XX::disable`（翻页时给"另一组格子"赋值），
     * L5401-5417 用 `bt_XX::type` / `::comment` / `::unread`。
     *
     * ⚠️ 这条规则**必须在每一层都生效**（`emitLayer` 里调用），因为格子层是容器的子层，
     * 见 `work/_ex7_notes.md` §1 的取证。
     */
    private fun varsFor(layerLabel: String, params: Map<String, Float>): Map<String, Float> {
        if (curVars.isEmpty() || layerLabel.isEmpty()) return params
        val pre = layerLabel + "::"
        var extra: MutableMap<String, Float>? = null
        for ((k, v) in curVars) {
            if (k.startsWith(pre)) {
                if (extra == null) extra = HashMap()
                extra[k.substring(pre.length)] = v
            }
        }
        if (extra == null) return params
        val m = HashMap(params)
        m.putAll(extra)
        return m
    }

    /** 命中测试用：返回 (label, 屏幕矩形)；rect = [x,y,w,h]，中心坐标系换算成左上角 */
    fun hitRects(obj: String, state: String, elapsed: Float, params: Map<String, Float> = emptyMap()):
            List<Triple<String, FloatArray, Float>> {
        val res = ArrayList<Triple<String, FloatArray, Float>>()
        val s = st(obj, state) ?: return res
        var tt = elapsed
        for ((k, ps) in s.paramRange) tt = ps.frameOf(params[k] ?: ps.lo)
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
                  params: Map<String, Float> = emptyMap(),
                  selectFor: Map<String, Float> = emptyMap()): List<AreaBox> {
        val out = ArrayList<AreaBox>()
        areaObject(obj, state, elapsed, elapsed, params, w / 2f, h / 2f, 1f, "", out, 0, selectFor)
        return out
    }

    private fun areaObject(obj: String, state: String, t: Float, elapsed: Float,
                           params: Map<String, Float>, ox: Float, oy: Float, opaMul: Float,
                           inst: String, out: MutableList<AreaBox>, depth: Int,
                           selectFor: Map<String, Float>) {
        if (depth > MAX_DEPTH) return
        val s = st(obj, state) ?: return
        curState = s
        val prm: Map<String, Float> = selectFor[obj]?.let { params + ("select" to it) } ?: params
        var tt = t
        for ((k, ps) in s.paramRange) tt = ps.frameOf(prm[k] ?: ps.lo)
        tt = loopTimeOf(s, tt)
        ensureFlatRank(s, tt)
        val order = orderAt(s, tt)
        val layers = ArrayList<Layer>(order.size)
        for (oi in order.size - 1 downTo 0) s.layers.getOrNull(order[oi])?.let { layers.add(it) }
        areaLayers(layers, tt, elapsed, params, ox, oy, opaMul, inst, out, depth, selectFor)
    }

    private fun areaLayers(layers: List<Layer>, t: Float, elapsed: Float, params: Map<String, Float>,
                           ox: Float, oy: Float, opaMul: Float, inst: String,
                           out: MutableList<AreaBox>, depth: Int, selectFor: Map<String, Float>) {
        if (depth > MAX_DEPTH) return
        for (L in layers) {
            // 合同一套「按层绑变量」：面积框也要吃 `bn_NN::disable` 之类的参数
            val vars = varsFor(L.label, params)
            val sg = segAt(L.frames, t)
            val i = if (sg != null) sg[0].toInt() else -1
            val cur = if (i >= 0) contentOf(L.frames, i) else null
            if (cur == null) {
                for (ch in sortedChildren(curState, L.children))
                    areaLayers(listOf(ch), t, elapsed, vars, ox, oy, opaMul, inst, out, depth + 1, selectFor)
                continue
            }
            // EX345（用户："面板收回时图片和文字没随动"）：**面积框也要补间**。
            // 以前这里只取 `contentOf(frames, i)`（当前帧的静态内容）⇒ 面板播 `show`/`hide` 时，
            // `thumbnail_0N` / `txt0N` 的框一直停在静止位置（部件会动、框不动，于是缩略图和文字"钉"在原地）。
            // `segAt` 返回 `[i, t0, t1]`，当前帧 type==3 时按 `(t-t0)/(t1-t0)` 插值到下一帧。
            val t0 = if (sg != null) sg[1] else 0f
            val t1 = if (sg != null) sg[2] else 0f
            // EX347（用户："图片和文字不是完全随着面板运动，插值有问题"）：**位置通道要走帧上的 `ccc` easing**，
            // 和 `sample()`（886-900 行）完全同一口径。之前 areaLayers 用线性 ⇒ 面板本体按曲线滑、
            // 缩略图/文字按直线走，两边一前一后（看起来"没完全跟着"）。
            val fr = if (t1 > t0 + 0.0001f) ((t - t0) / (t1 - t0)).coerceIn(0f, 1f) else 0f
            val ef = if (fr > 0f && cur.ccc >= 0) easeAt(cur.ccc, fr) else fr
            val nxt = if (fr > 0f) contentOf(L.frames, i + 1) else null
            fun mix(a: Float, b: Float) = if (nxt != null) a + (b - a) * ef else a
            val cx2 = mix(cur.cx, nxt?.cx ?: cur.cx)
            val cy2 = mix(cur.cy, nxt?.cy ?: cur.cy)
            val zx2 = mix(cur.zx, nxt?.zx ?: cur.zx)
            val zy2 = mix(cur.zy, nxt?.zy ?: cur.zy)
            val opa2 = mix(cur.opa, nxt?.opa ?: cur.opa)
            val nx = ox + cx2
            val ny = oy + cy2
            val nopa = opaMul * (opa2 / 255f)
            // type=1：coord 是框中心，zx/zy 是框尺寸（单位见 unit）
            if (L.type == 1) {
                out.add(AreaBox(inst, L.label, nx - zx2 * unit / 2f, ny - zy2 * unit / 2f,
                    zx2 * unit, zy2 * unit, nopa))
            }
            if (L.children.isNotEmpty())
                for (ch in sortedChildren(curState, L.children))
                    areaLayers(listOf(ch), t, elapsed, vars, nx, ny, nopa, inst, out, depth + 1, selectFor)
            val nested = cur.src.isNotEmpty() && !cur.src.startsWith("tex#") && objects.containsKey(cur.src)
            if (nested) {
                // 实例层（type=3）自己的 label 就是「第几个槽」（thumbnail_01..06）；
                // 其它嵌套（状态机里的 bt→off 之类）沿用外层实例名。
                val nt = elapsed + cur.timeOffset
                areaObject(cur.src, cur.icon, nt, nt, vars, nx, ny, nopa,
                    if (L.type == 3) L.label else inst, out, depth + 1, selectFor)
            }
        }
    }
}
