package com.plamemo.player

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** 一条立绘的绘制参数（由 tools/bake_script.js 在烘焙时就按引擎公式算好）。 */
data class CharSpec(
    val file: String, val face: String,
    val dx: Float, val dy: Float, val sw: Float, val sh: Float,
    val cutW: Float, val fullH: Float,
    val name: String = "", val alpha: Float = 1f, val animMs: Int = 0, val dxFrom: Float = 0f,
    val flip: Int = 0,
    /** true = 这一条是「刚退场」的立绘，按 (1−进度) 淡出（不是淡入） */
    val fadeOut: Boolean = false,
    /** anims.xpos 的 MoveAction 链：[t0,d0,t1,d1,…]（ms / 舞台像素）；null = 不移动 */
    val ax: FloatArray? = null
)

/** 情绪符号：motion 名 + 该对象在舞台上的 xpos/ypos */
data class EmoSpec(val name: String, val x: Float, val y: Float)

/**
 * 舞台合成器（GLES2）。绘制顺序照引擎与编辑器（docs/现状总览.md §三「图层顺序」）：
 *
 *   背景（stage/layer，zpos 降序） → 立绘（order↑ 再 zpos↑，烘焙时已排序）
 *     → CG（event，zpos 降序；引擎 classlist 里 event 的 level=4）
 *     → 消息窗（absoluteBase=1000001，恒最上）
 *
 * ⚠ 2026-10-18 修：原来是「背景 → CG → 立绘」，CG 被画在立绘【下面】。
 *   全库 119 行台词同时有 CG 与立绘，那 119 行在真机上 CG 会被角色盖住。
 */
class StageRenderer(
    private val assets: AssetManager,
    private val meta: JSONObject,
    /** 位图字库：key = 单个字形（可能是 1 个 BMP 字符，也可能是代理对），value = [x,y,w,h,width,a,b,page] */
    private val fontCodes: Map<String, IntArray>,
    private val fontCodes16: Map<String, IntArray>,
    /** 12px 图集（存档面板的日期行用它，原版 `fontSize 12` 就是这张表） */
    private val fontCodes12: Map<String, IntArray>,
    private val ui: JSONObject
) : GLSurfaceView.Renderer {

    private var winTex = 0
    private var winTexW = 1
    private var winTexH = 1

    @Volatile private var bgFiles: List<String> = emptyList()
    @Volatile private var bgFade: IntArray = IntArray(0)
    @Volatile private var cgFiles: List<String> = emptyList()
    @Volatile private var cgFade: IntArray = IntArray(0)
    /* 转场要「旧图淡出 + 新图淡入」：换行时把上一行的图留下来当底。
       引擎的 trans 是遮罩渐变（method/rule），这里只做交叉淡入淡出——
       形似、开销小，且不需要遮罩贴图。 */
    @Volatile private var prevBgs: List<String> = emptyList()
    @Volatile private var prevCgs: List<String> = emptyList()
    /* 整帧转场（引擎语义：抓屏 → 旧帧 opacity=255*(1-t) 盖在新画面上，envsystem.nut:485）。
       这里把「上一行的整台舞台」存下来，在新画面之后按 (1−t) 再画一遍。 */
    @Volatile private var prevStageBgs: List<String> = emptyList()
    @Volatile private var prevStageChars: List<CharSpec> = emptyList()
    @Volatile private var prevStageCgs: List<String> = emptyList()
    @Volatile private var transMs = 0
    @Volatile private var transStart = 0L
    /** blacktrans：整屏先淡到黑、再淡回来 */
    @Volatile private var btMs = 0
    /** EX576：blacktrans 的 begin/end 分界与颜色（PC 总时长 = begin+end；颜色 0xFF000000|bgcolor） */
    @Volatile private var btBeginMs = 0
    @Volatile private var btArgB = -16777216
    @Volatile private var btStart = 0L
    @Volatile private var globalAlpha = 1f
    /** 截帧请求：下一次绘制完成后把画面读成 Bitmap（存档缩略图用） */
    @Volatile private var captureCb: ((android.graphics.Bitmap) -> Unit)? = null

    @Volatile private var surfW = 0
    @Volatile private var surfH = 0
    /** 舞台 → Surface 的映射（scissor 用）：surf = (stage * viewS) + viewX/viewY，y 轴要翻转 */
    @Volatile private var viewS = 1f
    @Volatile private var viewX = 0
    @Volatile private var viewY = 0

    // ===== EX44：影片层（ExoPlayer 的 PlayerView）必须**与舞台矩形逐像素重合** =====
    //
    // 出处（原版）：SaveSystem.playMovieUtil()（savesystem.nut:3710-3747）把影片当成一块
    // **SCWIDTH×SCHEIGHT = 960×544** 的四边形放在舞台中心：
    //   scale = min(bounds.width/960, bounds.height/544)（L3742）→ setZoom(scale)；
    //   setOffset(480, 272) + setCenter(480, 272)（L3745-3746）；
    //   而 win 分支干脆把 bounds 写成 960×544（L3736-3740）⇒ 影片四边形 = 舞台本身。
    // 我们的影片不是 GL 四边形，而是盖在 GLSurfaceView 上的 PlayerView，它由 media3 的
    // AspectRatioFrameLayout 按**窗口**再做一次 FIT —— 与 onSurfaceChanged 的整数信箱是两套
    // 独立取整（vx = ((w-960s)/2).toInt()  vs  (parentW-childW)/2），差 1-2 px 时舞台上就会从
    // 左边漏出一条面板像素（用户第 1 条：左侧没对齐，有像素漏出来）。
    // 修法：把这里算出的**同一个整数矩形**交给宿主，让 PlayerView 就摆在它上面
    // （见 onStageRectPx / MainActivity.applyMovieRect），影片再 FIT 就只会落在舞台内。
    /** 舞台在 Surface 里的像素矩形（左上原点、y 向下）：x, y, w, h —— 未量到时为空数组 */
    @Volatile private var stageRect = IntArray(0)
    /** 量到（或尺寸变了）就回调宿主；GL 线程调用，宿主自己 post 到 UI 线程改 layoutParams */
    @Volatile var onStageRectPx: ((Int, Int, Int, Int) -> Unit)? = null

    /** 舞台像素矩形（左上原点）：x, y, w, h；未测量时返回 null */
    fun stageRectPx(): IntArray? = stageRect.takeIf { it.size == 4 }?.copyOf()

    /** EX445：抓存档缩略图的这一帧**不画系统菜单**（否则快速保存的缩略图是菜单截图） */
    @Volatile var hideUIForCapture = false

    /**
     * EX676（R39 捕获合同）：FBO 离屏捕获（960×544 → 178×100 RGB24 由调用方 rgbOf）。
     * keepChoices=false → 纯场景（隐藏 msgwin/sysmenu/titlePanel/saveload/backlog/panels/dialog/help/skip badge/blacktrans/选项）；
     * keepChoices=true → 场景 + 选项面板（pm_envselect；其余 UI 全隐藏）= PC 捕获层 priority 11（选项自动档缩略图）。
     * 本帧照常 blit 到屏（选项模式下屏上本来就是场景+选项 → 无闪）；纯场景模式仅用于手动/QUICKSAVE 兜底（菜单抓帧缓存不可用时）。
     */
    @Volatile private var capModeReq = 0          // 0=无 1=纯场景 2=场景+选项
    @Volatile private var capCbReq: ((android.graphics.Bitmap) -> Unit)? = null
    // EX676：强制 FBO 捕获的第一帧只做 FBO 预热（首帧 FBO 里背景纹理/状态未齐 → 黑底），第二帧再读回
    @Volatile private var capWarm = false
    /** EX676：GL 线程请求下一帧的钩子（MainActivity 设 = { view.requestRender() }） */
    @Volatile var nextFrameHook: (() -> Unit)? = null
    // EX676（Lead/reviewer M2 终案）：不强制捕获 draw、不隐藏屏上内容 —— 下一帧开头读**上一帧已呈现/已画完的缓冲**
    // （FBO-on：sceneFbId 960×544 上一帧；非 FBO：默认帧缓冲上一帧 + stageRectPx 裁舞台）。选项屏在 560ms 请求前已稳定多帧
    // → 读到的就是 场景+选项条（无消息窗/菜单）实屏；不闪、不黑底、不黑带。手动/QUICKSAVE 主路径仍 lastCrispThumb（纯舞台）。
    @Volatile private var capReadPending = false
    @Volatile private var capReadCb: ((android.graphics.Bitmap) -> Unit)? = null
    fun captureSceneFbo(keepChoices: Boolean, cb: (android.graphics.Bitmap) -> Unit) {
        capReadCb = cb
        capReadPending = true
        AppLog.i("Plamemo", "captureSceneFbo req (deferred read) keepChoices=" + keepChoices + " fboOn=" + fboOn + " fb=" + sceneFbId)
    }
    /** 读当前绑定的帧缓冲（GL_RGBA，自下而上）→ ARGB Bitmap（翻转行） */
    private fun readFbBitmap(w: Int, h: Int): android.graphics.Bitmap? {
        if (w <= 0 || h <= 0) return null
        val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = ((y * w) + x) * 4
            val r = buf.get(i).toInt() and 0xFF
            val gg = buf.get(i + 1).toInt() and 0xFF
            val b = buf.get(i + 2).toInt() and 0xFF
            px[((h - 1 - y) * w) + x] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
        }
        return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }

    fun captureFrame(cb: (android.graphics.Bitmap) -> Unit) {
        captureCb = cb
        AppLog.i("Plamemo", "capture requested " + surfW + "x" + surfH)
    }
    @Volatile private var chars: List<CharSpec> = emptyList()
    @Volatile private var goneChars: List<CharSpec> = emptyList()
    @Volatile private var emos: List<EmoSpec> = emptyList()
    @Volatile private var emoStart = 0L
    private var emoKey = ""
    private var emoJson: JSONObject? = null
    private var emoAtlas = 0
    private var emoAtlasW = 1
    private var emoAtlasH = 1
    @Volatile private var body = ""
    @Volatile private var speaker = ""
    @Volatile private var revealStart = 0L
    @Volatile private var revealAll = false
    /** 每字毫秒。EX441：PC 的 6 档里**最快档是 0**（textSpeed=1 ⇒ chStep=0 ⇒ 整句瞬显），
     *  以前这里拒收 0、调用方又把下限压到 4ms ⇒ 永远比 PC 慢一点点。默认也改回 PC 的 0.6 档 = 20ms。 */
    @Volatile private var msPerChar = 20L

    /** 每字毫秒（引擎 chStep = (1 - textSpeed) * 50，见 envplayer.nut:3227）；0 = 整句瞬显 */
    fun setMsPerChar(ms: Long) { if (ms in 0..200) msPerChar = ms }

    /** 调试/验收：把当前生效值打出来用 */
    fun msPerCharNow(): Long = msPerChar
    @Volatile private var animStart = 0L
    /** 立绘自己的动画起点（淡入 / xpos MoveAction）。与 bg/CG 的 animStart 分开：
     *  同角色同 ax 的连续行保留起点（PC moving 不重启），bg/CG 换图仍按本行重新淡入。 */
    @Volatile private var charAnimStart = 0L
    /** 退场残影自己的淡出起点（delayrun 的 dv gone 不能用角色进场时钟，否则会瞬间消失）。 */
    @Volatile private var goneAnimStart = 0L
    /** 每个立绘自己的动画起点：同角色同 ax 跨行保留，列表变化（有人进/出）也不重启其他在飞动画。 */
    @Volatile private var charT0: Map<String, Long> = emptyMap()
    /* 消息窗「弹出来」的动画起点。PC 版是 pm_main 里 MSGWIN/show 的 E-mote 时间线
       （mes_ring1/mes_ring2 两个环形子动效），完全照搬要跑 E-mote 插值；
       这里先做一个同调性的近似：整窗淡入 + 上移 10px，名字板再晚 60ms 淡入。 */
    @Volatile private var winStart = 0L

    /* 口型（lip-sync）：vols 是 60fps 逐帧的 0/1/2，who 是这条语音的角色名。
       多人同句时每条语音各有一条 (who, vols)；取帧用 AudioPlayer 的 AudioTrack 实际播放头，
       不用墙钟，也不再用单一 lipVols/lipWho（否则只有第一个人动嘴、语音结束还卡最后帧）。 */
    @Volatile private var lipCues: List<Pair<String, IntArray>> = emptyList()

    /** 正文与人名固定 24 / 16（pm_main 的 motioninfo 写死；字库按同尺寸烘焙，倍率恒 1） */
    private val bodySize = 24
    private val nameSize = 16
    /** EX459：每张 bg / CG 的画面内平移量（与 bgFiles / cgFiles 同序，空数组 = 全 0） */
    @Volatile private var bgOff: List<FloatArray> = emptyList()
    @Volatile private var cgOff: List<FloatArray> = emptyList()
    /** EX587：bg/CG 的位置 MoveAction（[t0,v0,t1,v1,…]，舞台像素；null=该张不动） */
    @Volatile private var bgAnimY: List<FloatArray?> = emptyList()
    @Volatile private var bgAnimX: List<FloatArray?> = emptyList()
    @Volatile private var cgAnimY: List<FloatArray?> = emptyList()
    @Volatile private var cgAnimX: List<FloatArray?> = emptyList()
    /** EX587：本轮 blacktrans 期间是否隐藏消息窗（PC 的 msgoff 在转场前执行） */
    @Volatile private var hideMsgWinInBt = false
    /** EX587：bg/CG 动画自己的时钟（同一张图的动画跨台词继续，不因 setLine 重置） */
    @Volatile private var bgAnimT0 = 0L
    @Volatile private var cgAnimT0 = 0L
    @Volatile private var bgAnimKey = ""
    @Volatile private var cgAnimKey = ""

    fun setLine(
        bg: List<String>, bgF: IntArray, cs: List<CharSpec>, text: String, who: String,
        cg: List<String>, cgF: IntArray, gone: List<CharSpec> = emptyList(),
        emo: List<EmoSpec> = emptyList(), trMs: Int = 0,
        trRule: String = "", trVague: Int = 64, bt: Int = 0,
        // EX576：blacktrans 的 begin 时长与 ARGB 颜色（bgcolor=-1 ⇒ 白闪）
        btBegin: Int = 0, btColor: Int = -16777216,
        // EX459：画面内平移（舞台像素，来自脚本的 action.xpos/ypos）。高身材 CG/bg 靠它"先看一部分再平移看另一部分"。
        bgXY: List<FloatArray> = emptyList(), cgXY: List<FloatArray> = emptyList(),
        // EX587：位置动画（MoveAction 链，null=不动）
        bgAnimY: List<FloatArray?> = emptyList(), bgAnimX: List<FloatArray?> = emptyList(),
        cgAnimY: List<FloatArray?> = emptyList(), cgAnimX: List<FloatArray?> = emptyList(),
        // EX587 续：previewStage 在 wait 前已应用本行舞台；show 时传入 preview 时刻，
        // 让淡入/位移动画从 preview 起算（否则等待结束后又会从头播一遍）
        animT0: Long = 0L
    ) {
        val sameBgFiles = bg == bgFiles
        val sameCgFiles = cg == cgFiles
        val sameChars = cs == chars
        // 必须在 chars = cs 覆盖之前按旧角色算每个立绘的动画起点
        val charBase = if (animT0 > 0L) animT0 else android.os.SystemClock.uptimeMillis()
        val newCharT0 = nextCharT0(cs, charBase)
        bgOff = bgXY; cgOff = cgXY
        // 同一张 bg 的平移动画跨台词继续（pm01_01 扫大楼那段要 3 秒，期间会翻好几句话）
        val bgKey = bgAnimY.joinToString("|") { it?.joinToString(",") ?: "-" } + "#" +
            bgAnimX.joinToString("|") { it?.joinToString(",") ?: "-" }
        if (bgKey != "##") {
            if (bgKey != bgAnimKey) { bgAnimKey = bgKey; bgAnimT0 = android.os.SystemClock.uptimeMillis() }
            this.bgAnimY = bgAnimY; this.bgAnimX = bgAnimX
        } else if (!sameBgFiles) {
            this.bgAnimY = emptyList(); this.bgAnimX = emptyList(); bgAnimKey = ""; bgAnimT0 = 0L
        }
        val cgKey = cgAnimY.joinToString("|") { it?.joinToString(",") ?: "-" } + "#" +
            cgAnimX.joinToString("|") { it?.joinToString(",") ?: "-" }
        if (cgKey != "##") {
            if (cgKey != cgAnimKey) { cgAnimKey = cgKey; cgAnimT0 = android.os.SystemClock.uptimeMillis() }
            this.cgAnimY = cgAnimY; this.cgAnimX = cgAnimX
        } else if (!sameCgFiles) {
            this.cgAnimY = emptyList(); this.cgAnimX = emptyList(); cgAnimKey = ""; cgAnimT0 = 0L
        }
        if (bt > 0) {
            prevStageBgs = bgFiles; prevStageChars = chars; prevStageCgs = cgFiles
            btMs = bt
            btBeginMs = if (btBegin in 1 until bt) btBegin else bt / 2
            btArgB = btColor
            btStart = android.os.SystemClock.uptimeMillis()
        } else { btMs = 0; btBeginMs = 0 }
        // 整帧转场：把「切换前」的舞台留一份（必须在覆盖 bgFiles/chars 之前抓）
        if (trMs > 0) {
            prevStageBgs = bgFiles; prevStageChars = chars; prevStageCgs = cgFiles
            transMs = trMs; transStart = android.os.SystemClock.uptimeMillis()
            maskName = trRule; maskVague = if (trVague > 0) trVague else 64
        } else {
            transMs = 0
            if (bt == 0) prevStageChars = emptyList()
        }
        // 同一批情绪符号连着几行都在时不要重播：按「名字串」判是否换了
        val nk = emo.joinToString(",") { it.name }
        if (nk != emoKey) { emoKey = nk; emoStart = android.os.SystemClock.uptimeMillis() }
        emos = emo
        // 只有这一行真的要转场时才保留上一行的图（否则每行都留着当底，白白多画两遍）
        val anyFade = (bgF.maxOrNull() ?: 0) > 0 || (cgF.maxOrNull() ?: 0) > 0
        prevBgs = if (anyFade) bgFiles else emptyList()
        prevCgs = if (anyFade) cgFiles else emptyList()
        bgFiles = bg; bgFade = bgF; chars = cs; speaker = who; cgFiles = cg; cgFade = cgF
        goneChars = gone
        // 正文里的【字面反斜杠 + n】是汉化留下的换行标记（210 行），引擎按换行处理；
        // 编辑器 dispText() 同样只用于显示、不回写。不转就会画出 "\n" 两个字形。
        val hadWindow = body.isNotEmpty() || speaker.isNotEmpty()
        body = text.replace("\\n", "\n")
        // EX578：新台词进来 = PC tag_msgon（if !msgWinState → msgon）；取消上一句之间的 hide
        if (body.isNotEmpty() || who.isNotEmpty()) msgWinHideT0 = 0L
        revealStart = android.os.SystemClock.uptimeMillis(); revealAll = false
        goneAnimStart = if (gone.isNotEmpty()) revealStart else 0L
        animStart = if (animT0 > 0L) animT0 else revealStart
        // 同角色同 ax：保留正在跑的立绘动画；列表变化时也只重启新出现/换了 ax 的那个（审查项 3-B）
        charAnimStart = if (sameChars && charAnimStart > 0L) charAnimStart else charBase
        charT0 = newCharT0
        lipCues = emptyList()
        // 窗口动画只在「从没有到有」时播一次；连续对话每句都重播会看到框在抖
        winStart = if (hadWindow) 0L else android.os.SystemClock.uptimeMillis()
        // EX441（用户："沙漏转速不对"）：等待标记的相位**跟窗走，不跟句子走**。
        // PC 的 key_wait 是 MSGWIN 里的一条嵌套 motion，msgon 建好实例就一直在播（70 帧一圈），
        // wait 变量只切 waiton 的 0/1 两帧显隐、**不重启动画**（envplayer.nut:538-558、pm_main 2254-2322）。
        // 以前我们每句把 waitT0 清零 ⇒ 每句都从"最快那一段"（easing[2] 起步 ≈28°/帧）重播，
        // 看起来就是"转得飞快"。现在只在**窗从无到有**时记一次起点。
        if (!hadWindow) waitEpoch = android.os.SystemClock.uptimeMillis()
    }

    /** 窗口动画进度 0..1；1 = 已完成。
     *  时长按 pm_main 的 MSGWIN/show **22 帧 / 60fps = 367 ms**（PC 侧实测，work/pc_side_report.md §4）；
     *  名字板在 show 的第 5 帧出现 ⇒ 延后 83 ms。 */
    private fun winT(delayMs: Long = 0): Float {
        val t = (android.os.SystemClock.uptimeMillis() - winStart - delayMs).toFloat() / 367f
        return t.coerceIn(0f, 1f)
    }

    /** 单条语音：vols 与角色名；取帧按 AudioPlayer 的实际播放头。 */
    fun setLip(vols: IntArray?, who: String) {
        lipCues = if (vols == null || vols.isEmpty()) emptyList() else listOf((who ?: "") to vols)
    }

    /** 多语音同句：每个角色各自一条口型（PC playVoice 是 foreach voices）。 */
    fun setLips(cues: List<Pair<String, IntArray>>) {
        lipCues = cues.filter { it.second.isNotEmpty() }
    }

    /**
     * EX577：切后台冻结时钟。PC 的时间只在 `suspend()` 帧推进（envplayer.nut:2402-2409），
     * 最小化回来应停在离开那一拍；我们所有动画都挂在 `uptimeMillis()` 上，
     * 所以恢复时把「墙钟起点」整体后移暂停时长即可（等价于暂停期间时间不走）。
     */
    /**
     * EX579（R4）：delayrun 的行内事件 —— 到点**整屏替换舞台**（bg/立绘/CG/情绪符号），
     * 文字、窗口、打字机、口型都保持不动（PC 的 delayrun 只是 `envupdate`）。
     */
    fun applyEventStage(
        bg: List<String>, bgF: IntArray, cs: List<CharSpec>, cg: List<String>, cgF: IntArray,
        emo: List<EmoSpec>, bgXY: List<FloatArray>, cgXY: List<FloatArray>,
        trMs: Int = 0, trRule: String = "", trVague: Int = 64,
        bgAnimY: List<FloatArray?> = emptyList(), bgAnimX: List<FloatArray?> = emptyList(),
        cgAnimY: List<FloatArray?> = emptyList(), cgAnimX: List<FloatArray?> = emptyList(),
        gone: List<CharSpec>? = null
    ) {
        if (trMs > 0) {
            prevStageBgs = bgFiles; prevStageChars = chars; prevStageCgs = cgFiles
            transMs = trMs; transStart = android.os.SystemClock.uptimeMillis()
            maskName = trRule; maskVague = if (trVague > 0) trVague else 64
        }
        val sameChars = cs == chars
        val evNow = android.os.SystemClock.uptimeMillis()
        val newCharT0 = nextCharT0(cs, evNow)
        bgOff = bgXY; cgOff = cgXY
        // delayrun 快照里的位置动画：直接从这一拍开始
        if (bgAnimY.any { it != null } || bgAnimX.any { it != null }) {
            this.bgAnimY = bgAnimY; this.bgAnimX = bgAnimX
            bgAnimT0 = android.os.SystemClock.uptimeMillis()
            bgAnimKey = bgAnimY.joinToString("|") { it?.joinToString(",") ?: "-" }
        }
        if (cgAnimY.any { it != null } || cgAnimX.any { it != null }) {
            this.cgAnimY = cgAnimY; this.cgAnimX = cgAnimX
            cgAnimT0 = android.os.SystemClock.uptimeMillis()
            cgAnimKey = cgAnimY.joinToString("|") { it?.joinToString(",") ?: "-" }
        }
        prevBgs = if (bgF.any { it > 0 }) bgFiles else emptyList()
        prevCgs = if (cgF.any { it > 0 }) cgFiles else emptyList()
        bgFiles = bg; bgFade = bgF; chars = cs; cgFiles = cg; cgFade = cgF
        emos = emo
        // 事件里的新立绘从「事件这一拍」开始播淡入/位移（PC 是 envupdate 当场生效）；同角色则保留 moving
        animStart = evNow
        if (!sameChars || charAnimStart <= 0L) charAnimStart = animStart
        charT0 = newCharT0
        // delayrun 的退场残影：这一拍才消失的立绘从 evNow 开始淡出
        if (gone != null) {
            goneChars = gone
            goneAnimStart = if (gone.isNotEmpty()) evNow else 0L
        }
        val nk = emo.joinToString(",") { it.name }
        if (nk != emoKey) { emoKey = nk; emoStart = android.os.SystemClock.uptimeMillis() }
    }

    /** EX578（R3）：两句台词之间的 `msgoff` —— 让消息窗先播 MSGWIN/hide（500ms 淡出） */
    fun beginGapHide() {
        if (body.isNotEmpty() || speaker.isNotEmpty()) msgWinHideT0 = android.os.SystemClock.uptimeMillis()
    }

    /** EX586 自检：消息窗当前是否可见（用来判断 msgoff-only 的 500ms 收窗要不要等） */
    fun msgWinVisible(): Boolean = body.isNotEmpty() || speaker.isNotEmpty()
    /** EX676（R1/PC tag_msgoff）：选项显示期间强制隐藏消息窗（屏上与捕获帧同态；不依赖 suppressMsgUntil 计时） */
    fun setMsgWinHidden(hide: Boolean) {
        suppressMsgWin = hide
        suppressMsgUntil = 0L
    }

    /** EX587：blacktrans 期间隐藏消息窗（msgoff 在转场前执行；转场结束再随正文出现） */
    fun setHideMsgWinInBt(v: Boolean) { hideMsgWinInBt = v }

    fun shiftClocks(pausedMs: Long) {
        if (pausedMs <= 0L) return
        fun s(v: Long) = if (v > 0L) v + pausedMs else v
        revealStart = s(revealStart); winStart = s(winStart); waitEpoch = s(waitEpoch)
        animStart = s(animStart); emoStart = s(emoStart); charAnimStart = s(charAnimStart); goneAnimStart = s(goneAnimStart)
        charT0 = charT0.mapValues { if (it.value > 0L) it.value + pausedMs else it.value }
        if (transMs > 0) transStart = s(transStart)
        if (btMs > 0) btStart = s(btStart)
        if (bgAnimT0 > 0L) bgAnimT0 = s(bgAnimT0)
        if (cgAnimT0 > 0L) cgAnimT0 = s(cgAnimT0)
        if (msgWinHideT0 != 0L) msgWinHideT0 += pausedMs
    }

    // ===== EX468：按需渲染的判据 =====
    /**
     * 这一帧"有没有东西在动"。判据**偏保守**：只要不确定就返回 true（宁可多画一帧，也不让动画停住）。
     * 只有明确静止（面板/对话框/标题都没开、没有转场、没有打字、message 窗不在等待）时返回 false。
     */
    fun isAnimating(): Boolean {
        if (flatView != null) return true                   // flatview 调试：持续出帧（静态帧仍按 vsync 重画）
        if (flatRoom != null) return true                   // flatroom：房间角色由 GL 绘制，持续出帧
        val now = android.os.SystemClock.uptimeMillis()
        if (!revealed()) return true                        // 打字机在走
        if (btMs > 0 || transMs > 0) return true            // blacktrans / 整帧转场
        if (bgFade.any { it > 0 } || cgFade.any { it > 0 }) return true   // 背景/CG 淡入淡出
        if (goneChars.isNotEmpty()) return true             // 立绘退场淡出
        if (titleState != null || titlePanel != null) return true         // 标题 / CONFIG / HELP
        if (screenStateName != null) return true            // EXTRA/SAVE/LOAD/系统面板
        if (sysMenuOn || sysMenuOpening || sysMenuClosing) return true
        if (dlgState != null) return true                   // 确认框（带 show/hide 动画）
        if (backlogT0 > 0L) return true                     // 回想面板
        if (skinshipOpen()) return true
        if (fadePhase != FADE_IDLE) return true                 // 淡入淡出（黑幕/转场）
        if (exFadeT0 != 0L && exFadeFrames > 0f) return true    // 渲染器自持的"从全黑淡出"
        // ADV 待机：等待三角/沙漏和两个刻度环一直在转 —— 只要消息窗在显示，就当成"在动"
        if (body.isNotEmpty() || speaker.isNotEmpty()) return true
        return false
    }
    fun revealNow() { revealAll = true }

    /**
     * EX458（P0-3）：SKIP 时"转场直接收掉"—— PC 在 skipMode==2 时 @@stopTransition@@
     * （@@envplayer.nut:7158-7181@@）、进 playMode 时 @@msg.doClear@@（@@:3145-3156@@）。
     * 这里把进行中的 blacktrans / 整帧 trans 一并结束，并清掉"上一帧画面"缓存。
     */
    fun cutTransitions() {
        btMs = 0; transMs = 0
        prevStageBgs = emptyList(); prevStageChars = emptyList(); prevStageCgs = emptyList()
        prevBgs = emptyList(); prevCgs = emptyList()
        winStart = android.os.SystemClock.uptimeMillis()
    }

    fun revealed(): Boolean {
        if (revealAll) return true
        if (msPerChar <= 0L) return true          // EX441：0ms/字 = PC 的 textSpeed=1（整句瞬显）
        val now = android.os.SystemClock.uptimeMillis()
        return now - revealStart >= body.count { it != '\n' } * msPerChar
    }

    private var program = 0
    private var aPos = 0; private var aUV = 0
    private var uPos = 0; private var uSize = 0; private var uStage = 0
    private var uTex = 0; private var uUV = 0; private var uAlpha = 0; private var uColor = 0
    private var uRot = 0; private var uPivot = 0
    private var uMask = 0; private var uUseMask = 0; private var uProgress = 0; private var uVague = 0
    private var uCut = 0
    private var uCutRef = 0
    /** EX485：写模板时的 alpha 阈值（引擎 ALPHAREF=64/255）；普通绘制用 0.02 */
    @Volatile var cutRefWrite = 0.251f
    /** EX485：写模板那一趟强制开 alpha discard（引擎 ALPHAREF=64/255），其余绘制不受影响 */
    @Volatile private var forceCut = 0f
    private var uMaskMul = 0
    /** EX428：正在按遮罩 alpha 画（只对消息窗装饰环生效） */
    private var maskMulOn = false
    private var uWedgeC = 0
    private var uWedgeP = 0
    private var uWedgeOn = 0
    private val maskTex = HashMap<String, Int>()
    @Volatile private var maskName = ""
    @Volatile private var maskVague = 64
    /** 当前绘制用的旋转（情绪符号会临时改，画完立刻复位） */
    private var rotSin = 0f
    private var rotCos = 1f
    private var rotPx = 0f
    private var rotPy = 0f
    /* 立绘/背景纹理缓存：必须限容。
       一张 1024x1024 的 RGBA 贴图 = 4 MB，716 个场景几千张图，按需加载却【永不释放】
       在 4GB 机型上玩十几分钟就会 OOM。这里按字节预算做 LRU（访问序 LinkedHashMap），
       超预算就从最久未用的开始 glDeleteTextures。 */
    private val texCache = LinkedHashMap<String, Int>(64, 0.75f, true)
    private val texBytes = HashMap<String, Int>()
    private var texBytesTotal = 0L
    private val texBudget = 160L * 1024 * 1024
    private val texSize = HashMap<String, Pair<Int, Int>>()
    private var whiteTex = 0

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 1f, 0f, 1f, 1f, 1f, 1f, 1f))
            position(0)
        }

    private val vs = """
        attribute vec2 aPos;
        attribute vec2 aUV;
        uniform vec2 uPos;
        uniform vec2 uSize;
        uniform vec2 uStage;
        uniform vec4 uUV;
        uniform vec2 uRot;     // (sin, cos)：cos=1/sin=0 表示不旋转
        uniform vec2 uPivot;   // 旋转中心（舞台坐标）
        varying vec2 vUV;
        varying vec2 vScr;
        void main(){
            vec2 p = uPos + aPos * uSize;
            vScr = p / uStage;
            vec2 d = p - uPivot;
            p = uPivot + vec2(d.x * uRot.y - d.y * uRot.x,
                              d.x * uRot.x + d.y * uRot.y);
            vec2 c = (p / uStage) * 2.0 - 1.0;
            gl_Position = vec4(c.x, -c.y, 0.0, 1.0);
            vUV = uUV.xy + aUV * uUV.zw;
        }
    """.trimIndent()

    private val fs = """
        precision mediump float;
        varying vec2 vUV;
        varying vec2 vScr;
        uniform sampler2D uTex;
        uniform sampler2D uMask;
        uniform float uAlpha;
        uniform vec4 uColor;
        uniform float uUseMask;    // 1 = 这张贴图按 uMask 做逐像素淡出
        uniform float uProgress;   // 0..1
        uniform float uVague;      // 引擎 trans.vague，默认 64
        uniform float uCut;        // 1 = 丢弃 alpha < uCutRef 的碎片（写 stencil 用）
        uniform float uCutRef;     // EX485：引擎的 ALPHAREF = 0x40/255 = 0.251（写模板时用）
        uniform float uMaskMul;    // 1 = 逐像素乘遮罩图的 alpha（消息窗里装饰环"只在窗内显示"）
        uniform vec2 uWedgeC;      // 进度环的圆心（舞台 px）
        uniform float uWedgeP;     // 0..1 顺时针进度（0 = 正上方）
        uniform float uWedgeOn;
        uniform highp vec2 uStage; // 与顶点着色器同名：精度必须一致（否则 link FAIL: precision mismatch）
        void main(){
            vec4 c = texture2D(uTex, vUV);
            if (uCut > 0.5 && c.a < uCutRef) discard;
            if (uWedgeOn > 0.5) {
                // 素材细线环 + 角度裁切：PC 的两个掩膜层按数据角度转，观感是两段速度不一的；
                // 这里改成匀速（103 帧一圈），环仍是资源里的那两条细线弧（0096/0093）。
                vec2 sp = vScr * uStage;
                vec2 d = sp - uWedgeC;
                float ang = atan(d.y, d.x) + 1.5707963;
                float u = ang / 6.2831853;
                u = u - floor(u);
                if (u > uWedgeP) discard;
            }
            float a = uAlpha;
            if (uUseMask > 0.5) {
                // 遮罩图是灰度图：值越小越先透出（map18/map01 就是竖条/横条）
                float m = texture2D(uMask, vec2(vScr.x, 1.0 - vScr.y)).r;
                a *= clamp((uProgress - m) * 255.0 / max(uVague, 1.0), 0.0, 1.0);
            }
            if (uMaskMul > 0.5) {
                // EX428（用户：「是只在窗内显示，需要遮罩裁剪」）：用**消息窗面板自己的 alpha** 当遮罩 ——
                // 环只在面板不透明的像素上出现，边缘跟着面板的柔和边，而不是被裁成一个矩形。
                // 注意 V 不翻转：这张遮罩是 Android Bitmap 顶行在下传的，和转场用的 mask 图方向相反
                a *= texture2D(uMask, vec2(vScr.x, vScr.y)).a;
            }
            gl_FragColor = vec4(c.rgb * uColor.rgb, c.a * uColor.a * a);
        }
    """.trimIndent()

    // EX465：FBO→屏幕的专用片元着色器。原来复用舞台 program（4 次采样 + 分支 + discard），
    // 而这一趟要填 2000×1200 左右（2.4M 像素）—— 实测每帧 15ms 的 GPU 时间大头在这。
    // 这里只做 texture * color，**像素结果与原路径完全一致**（uColor=(1,1,1,1)、a=1）。
    private val blitFs = """
        precision mediump float;
        varying vec2 vUV;
        uniform sampler2D uTex;
        void main(){
            gl_FragColor = texture2D(uTex, vUV);
        }
    """.trimIndent()

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        val stBits = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_STENCIL_BITS, stBits, 0)
        AppLog.i("Plamemo", "onSurfaceCreated stencilBits=" + stBits[0])
        // EX466：GPU 身份（判是不是掉到软件渲染/弱 GPU 上）
        AppLog.i("Plamemo", "GPU renderer=" + GLES20.glGetString(GLES20.GL_RENDERER) +
            " vendor=" + GLES20.glGetString(GLES20.GL_VENDOR) +
            " version=" + GLES20.glGetString(GLES20.GL_VERSION))
        program = build(vs, fs)
        // EX465：blit 专用 program（顶点用同一份 vs，片元只做一次采样）
        blitProgram = build(vs, blitFs)
        blitAPos = GLES20.glGetAttribLocation(blitProgram, "aPos")
        blitAUV = GLES20.glGetAttribLocation(blitProgram, "aUV")
        blitUPos = GLES20.glGetUniformLocation(blitProgram, "uPos")
        blitUSize = GLES20.glGetUniformLocation(blitProgram, "uSize")
        blitUStage = GLES20.glGetUniformLocation(blitProgram, "uStage")
        blitUTex = GLES20.glGetUniformLocation(blitProgram, "uTex")
        blitUUV = GLES20.glGetUniformLocation(blitProgram, "uUV")
        blitURot = GLES20.glGetUniformLocation(blitProgram, "uRot")
        blitUPivot = GLES20.glGetUniformLocation(blitProgram, "uPivot")
        AppLog.i("Plamemo", "blit program=" + blitProgram)
        msgMaskTex = 0        // EX428：surface 重建后 GL 贴图全丢，遮罩要重烘
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aUV = GLES20.glGetAttribLocation(program, "aUV")
        uPos = GLES20.glGetUniformLocation(program, "uPos")
        uSize = GLES20.glGetUniformLocation(program, "uSize")
        uStage = GLES20.glGetUniformLocation(program, "uStage")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        uUV = GLES20.glGetUniformLocation(program, "uUV")
        uAlpha = GLES20.glGetUniformLocation(program, "uAlpha")
        uColor = GLES20.glGetUniformLocation(program, "uColor")
        uRot = GLES20.glGetUniformLocation(program, "uRot")
        uPivot = GLES20.glGetUniformLocation(program, "uPivot")
        uMask = GLES20.glGetUniformLocation(program, "uMask")
        uUseMask = GLES20.glGetUniformLocation(program, "uUseMask")
        uProgress = GLES20.glGetUniformLocation(program, "uProgress")
        uVague = GLES20.glGetUniformLocation(program, "uVague")
        uCut = GLES20.glGetUniformLocation(program, "uCut")
        uCutRef = GLES20.glGetUniformLocation(program, "uCutRef")
        uMaskMul = GLES20.glGetUniformLocation(program, "uMaskMul")
        uWedgeC = GLES20.glGetUniformLocation(program, "uWedgeC")
        uWedgeP = GLES20.glGetUniformLocation(program, "uWedgeP")
        uWedgeOn = GLES20.glGetUniformLocation(program, "uWedgeOn")
        GLES20.glUniform1f(uCut, 0f)
        GLES20.glUniform1f(uWedgeOn, 0f)
        whiteTex = makeWhite()
        runCatching {
            val bmp = assets.open("webp/motion/pm_main.psb.m/tex-texture.webp").use { BitmapFactory.decodeStream(it) }
            if (bmp != null) {
                winTexW = bmp.width; winTexH = bmp.height
                val id = IntArray(1)
                GLES20.glGenTextures(1, id, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                bmp.recycle()
                winTex = id[0]
            }
        }
        // 情绪符号：关键帧表 + 256x128 图集（tools/bake_emo.js 产物）
        runCatching {
            emoJson = JSONObject(assets.open("emo.json").bufferedReader().use { it.readText() })
            val bmp = assets.open("webp/motion/emotion.psb.m/tex-texture.webp").use { BitmapFactory.decodeStream(it) }
            if (bmp != null) {
                emoAtlasW = bmp.width; emoAtlasH = bmp.height
                val id = IntArray(1)
                GLES20.glGenTextures(1, id, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                bmp.recycle()
                emoAtlas = id[0]
            }
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    // ================= EX326：离屏 FBO（按 960×544 原生尺寸渲染，最后一次放大） =================
    //
    // 起因（用户："如果像电脑直接裁剪会不会好点"）：PC 是 1:1 画在 960×544 上，1px 抗锯齿边就还是 1px；
    // 我们是**每个四边形各放大 2.08 倍**画到 2000×1200，贴图边缘的 1px 过渡被采样网格切成断续的"点"
    // （CONFIG 胶囊外沿那串灰点就是这么来的；图集相邻图标的渗色是次要因素）。
    // 做法与 PC 同构：先把整个舞台画进 960×544 的 FBO（1:1，无缩放），再**一次**线性放大贴到屏幕信箱矩形里。
    // 开关：`--ei fbo 0` 退回"直接画屏幕"（A/B 用）。
    /**
     * EX326 试过、EX327 **默认关**：用户实测"FBO 效果更差"——整屏在 960×544 渲染再放大，24px 文字和 1px 描边
     * 都变糊（这游戏的 UI 本来就是按 960×544 的精细线条画的），比"每个四边形各自放大"更软。
     * 代码保留，`--ei fbo 1` 可开回来做对照（性能上两者都是 16~17 ms/帧，不是性能问题）。
     */
    @Volatile private var fboOn = false
    fun setFboEnabled(b: Boolean) { fboOn = b }

    // ===== 扁平 E-mote 运行时（S1/S2.1 调试入口）=====
    // --ei flatview 1 --es flatcode ab --ei flatpose 0 [--ei flattick N] [--ei flatbg N]：GL 只画纯色底 + flat 角色
    // （不做房间背景/UI/WebView），坐标与官方 WebView 角色同坐标系（全屏物理像素），用于和官方 freeze/seek 参考帧对拍。
    // flattick N = 从 load 起按 60fps 单 tick 推进 N 次（同官方页 seek 钩子）；0 = S1 冻结首帧。详见 work/flat_impl/S2_NOTES.md。
    private var flatView: FlatEmoteRenderer? = null
    fun setFlatView(ctx: android.content.Context, code: String, pose: Int, bgGray: Int = 0, tick: Int = 0, physOn: Boolean = true, physScalePct: Int = 0, blinkOn: Boolean = true, physLogFull: Boolean = false, exp: Int = 0, tier: Int = 0) {
        flatView = FlatEmoteRenderer(ctx.applicationContext, code, pose, bgGray, tick, physOn, physScalePct, blinkOn, physLogFull, exp, tier = tier)
    }
    fun flatViewActive(): Boolean = flatView != null
    // S3-2（18a）：flatroom——在 GL 房间背景/UI 之后、overlay 之前画 flat 角色（替代 WebView 角色层）；失败由宿主回退 WebView。
    private var flatRoom: FlatEmoteRenderer? = null
    private var flatRoomPrepared = false
    /** 18d：>=0 = --ei flattier 调试覆盖（不跟随好感度）；-1 = 跟随好感度（setSkinshipAffection 上限 / 点脸当前档） */
    private var flatTierOverride = -1
    private var flatRoomReadyLogged = false
    /** 18d-1b：flatroom 当前生效档（setSkinshipAffection=上限 / 点脸=当前档；供隐藏 WebView __dyn.setTier 同步与日志） */
    @Volatile private var flatTierCur = 0
    private var flatCanvasLogged = false
    // 18d-2b：flat 相机/取景/拖拽桥接（与官方页面同口径：CSS px 为单位的 charDx/charDy/CAM_Y 与取景 base）
    private var flatFrameScale = 0.72f
    private var flatFrameY = 158f   // EX690：与 skinFrameDy 同步（再上 10 舞台）
    private var flatDragLimitMode = 1
    private var flatDensity = 2f
    fun setFlatFrameBase(scale: Float, dx: Float, dy: Float) {
        flatFrameScale = scale; flatFrameY = dy
        flatRoom?.setFrameBase(scale, dx, dy)
    }
    fun setFlatDragLimit(m: Int) {
        flatDragLimitMode = m.coerceIn(0, 2)
        flatRoom?.setDragLimit(flatDragLimitMode)
    }
    fun setFlatFrameEase(scale: Float, dx: Float, dy: Float, ms: Long) {
        flatRoom?.setFrameEase(scale, dx, dy, ms)
    }
    fun flatDragBegin() { flatRoom?.dragBegin() }
    fun flatDragBy(dx: Float, dy: Float): FloatArray = flatRoom?.dragBy(dx, dy) ?: floatArrayOf(0f, 0f)
    fun flatDragPos(): FloatArray = flatRoom?.dragPos() ?: floatArrayOf(0f, 0f)
    fun flatFukiOffsetStage(): FloatArray? = flatRoom?.fukiOffsetStage()
    /** EX655：口型 face_talk → flat（webdefer 无 WebView 时由 flat 自己注入；legacy/回退仍走页面 setVar） */
    fun setFlatTalk(v: Float) { flatRoom?.setTalk(v) }
    /** EX665 口型调试覆盖：flattalk（X/100）/ flatmouth（0..60）；-1/NaN = 不覆盖 */
    fun setFlatTalkOverride(talk: Float, mouth: Int) { flatRoom?.setTalkOverride(talk, mouth) }
    /** EX656：fuki 内联标签 @m/@d/@o → flat（main 并行 / diff 叠加；legacy/回退仍走页面 __dyn.tag） */
    fun playFlatTag(type: String, idx: Int) { flatRoom?.playFlatTag(type, idx) }
    fun beginFlatFuki() { flatRoom?.beginFlatFuki() }
    fun endFlatReaction() { flatRoom?.endFlatReaction() }
    fun clearFlatTags(why: String) { flatRoom?.clearFlatTags(why) }
    // EX665：人物起手 flick 拉伸（PC pollingTracking；背景起手仍相机拖动）
    fun flatFlickDown(zone: String, x: Float, y: Float, moveStage: Float, swStage: Float) {
        flatRoom?.setFlickThresholds(moveStage, swStage)
        flatRoom?.flickTouchDown(zone, x, y)
    }
    fun flatFlickMove(x: Float, y: Float) { flatRoom?.flickTouchMove(x, y) }
    fun flatFlickUp() { flatRoom?.flickTouchUp() }
    fun flatFlickModeFixNow(): Boolean = flatRoom?.flickModeFixNow() ?: false
    fun flatFlickResetBase(x: Float, y: Float) { flatRoom?.flickResetBase(x, y) }
    fun skinUiOverlayEnabled(): Boolean = skinUiOverlayOn
    fun flatRoomTierWanted(): Int = if (flatTierOverride >= 0) flatTierOverride else flatTierCur
    fun setFlatRoom(ctx: android.content.Context, code: String, pose: Int, blinkOn: Boolean = true, physOn: Boolean = true, exp: Int = 0, live: Boolean = false, liveStop: Int = 0, clockOn: Boolean = false, tier: Int = 0, tierOverride: Int = -1, poseFixed: Boolean = false) {
        flatTierOverride = tierOverride
        flatTierCur = if (tierOverride >= 0) tierOverride else tier.coerceIn(0, 2)
        flatRoom = FlatEmoteRenderer(ctx.applicationContext, code, pose, 0, 0, physOn, 0, blinkOn, false, exp, room = true, live = live, liveStop = liveStop, clockOn = clockOn, tier = flatTierCur, poseFixed = poseFixed)
        flatRoomPrepared = false
        flatRoomReadyLogged = false
        flatCanvasLogged = false
        flatDensity = ctx.resources.displayMetrics.density
        flatRoom?.setDragLimit(flatDragLimitMode)
        flatRoom?.setFrameBase(flatFrameScale, 0f, flatFrameY)
    }
    fun flatRoomSet(): Boolean = flatRoom != null
    fun flatRoomLoaded(): Boolean = flatRoom?.loaded() ?: false
    fun flatRoomFailed(): Boolean = flatRoom?.failed() ?: false
    fun flatRoomFailReason(): String = flatRoom?.failReason() ?: ""
    /** 18d：换装——请求 flatroom 切到新套（GL 线程下一帧应用；保留 tier/pose/live）；无 flatroom 时返回 false。 */
    fun setFlatRoomCode(code: String): Boolean {
        val fr = flatRoom ?: return false
        fr.requestCode(code)
        return true
    }
    fun flatRoomCode(): String = flatRoom?.currentCode() ?: ""
    fun flatRoomSwitching(): Boolean = flatRoom?.pendingSwitch() ?: false
    fun flatRoomSwitchFail(): String = flatRoom?.lastSwitchFail() ?: ""
    private var fboId = 0
    private var fboTex = 0
    private val fboW = 960
    private val fboH = 544
    /** 当前这一帧画到哪个 framebuffer（0 = 屏幕；!=0 = 离屏） */
    private var sceneFbId = 0
    /** scissor / readPixels 用的"舞台 → 当前目标"换算：FBO 模式就是 1:1、无信箱偏移 */
    private var tgtS = 1f
    private var tgtX = 0
    private var tgtY = 0
    private var blitVx = 0
    private var blitVy = 0
    private var blitVw = 0
    private var blitVh = 0

    private fun ensureFbo() {
        if (fboId != 0) return
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fboW, fboH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val fb = IntArray(1)
        GLES20.glGenFramebuffers(1, fb, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, t[0], 0)
        val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        fboId = fb[0]; fboTex = t[0]
        AppLog.i("Plamemo", "FBO " + fboW + "x" + fboH + " id=" + fboId +
            " status=0x" + Integer.toHexString(st) + "（0x8CD5=COMPLETE）")
    }

    /** 把 FBO 一次性线性放大到屏幕信箱矩形（V 翻转：FBO 的原点在左下） */
    private fun blitFbo() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        // 舞台之外仍是纯黑：整屏清一次
        GLES20.glViewport(0, 0, surfW.coerceAtLeast(1), surfH.coerceAtLeast(1))
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glViewport(blitVx, blitVy, blitVw, blitVh)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        clipOn = false
        GLES20.glDisable(GLES20.GL_BLEND)
        setBlend(0)
        // EX465：走专用 blit program（结果与原来一致，少 3 次采样和 4 个分支）
        GLES20.glUseProgram(if (blitProgram != 0) blitProgram else program)
        // EX420（审查 I5）：`resetRot()` 只改全局变量，必须再把它喂给 shader（FBO 合成是全屏平面）
        resetRot()
        // EX645（FBO 黑屏修复）：blit 用的是共享顶点着色器（含 uRot/uPivot 变换），
        // 但以前这里设的是**主 program** 的 location ⇒ blitProgram 的 uRot 保持默认 (0,0)，
        // 于是 p = uPivot + (0,0) 塌成一点、整屏全黑。改成设 blit program 自己的。
        if (blitProgram != 0) {
            GLES20.glUniform2f(blitURot, 0f, 1f)
            GLES20.glUniform2f(blitUPivot, 0f, 0f)
        } else {
            GLES20.glUniform2f(uRot, 0f, 1f)
            GLES20.glUniform2f(uPivot, 0f, 0f)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        GLES20.glUniform1i(if (blitProgram != 0) blitUTex else uTex, 0)
        GLES20.glUniform1f(uUseMask, 0f)
        GLES20.glUniform1f(uCut, 0f)
        GLES20.glUniform1f(uWedgeOn, 0f)
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, 1f, 1f, 1f, 1f)
        GLES20.glUniform4f(blitUUV, 0f, 1f, 1f, -1f)      // 整张，V 翻转
        GLES20.glUniform2f(blitUPos, 0f, 0f)
        GLES20.glUniform2f(blitUSize, 960f, 544f)
        GLES20.glUniform2f(blitUStage, 960f, 544f)
        quad.position(0)
        GLES20.glVertexAttribPointer(blitAPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(blitAPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(blitAUV, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(blitAUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        surfW = w; surfH = h
        val s = minOf(w / 960f, h / 544f)
        val vx = ((w - 960 * s) / 2).toInt(); val vy = ((h - 544 * s) / 2).toInt()
        val vw = (960 * s).toInt(); val vh = (544 * s).toInt()
        GLES20.glViewport(vx, vy, vw, vh)
        // scissor（type=7 裁剪窗）需要把舞台坐标换算到 Surface 像素：先除 s、加 vx/vy，再翻 y。
        viewS = s; viewX = vx; viewY = vy
        blitVx = vx; blitVy = vy; blitVw = vw; blitVh = vh
        // EX44：把「舞台在 Surface 里的像素矩形」存下来 + 通知宿主 —— 影片层（PlayerView）要用
        // **同一个整数矩形**，否则 media3 按窗口那次 FIT 会和这里的整数信箱差 1-2 px，
        // 左边露出一条面板像素（用户第 1 条）。GL 的 y 原点是左下，换回左上：surfH - vy - vh。
        val rx = vx; val ry = h - vy - vh; val rw = vw; val rh = vh
        val changed = stageRect.size != 4 || stageRect[0] != rx || stageRect[1] != ry ||
                stageRect[2] != rw || stageRect[3] != rh
        stageRect = intArrayOf(rx, ry, rw, rh)
        if (changed) onStageRectPx?.invoke(rx, ry, rw, rh)
        // 对位用：把「舞台在 Surface 里的像素矩形」打出来，截图比对脚本据此换算
        AppLog.i("Plamemo", "onSurfaceChanged " + w + "x" + h + " vp=" + vx + "," + vy + "," + vw + "," + vh +
            " stageRect=" + rx + "," + ry + " " + rw + "x" + rh)
    }

    // ---- 帧耗时统计（每 60 帧打一行，用来判断卡顿是代码 spike 还是模拟器基线）----
    private val frameTimes = LongArray(256)
    private var frameIdx = 0

    // ===== EX34-④：`frameCount` 改成**逻辑帧**（60/s 的墙钟），不再是"GL 画了几帧" =====
    //
    // 旧语义（EX33 及以前）：`onDrawFrame` 每画一帧 `frameCount++` ⇒ 它就是**屏幕刷新率**。
    // `RENDERMODE_CONTINUOUSLY` 下 120 Hz 手机 = 120/s，而数据里所有 `lastTime`（DIARY 翻篇 16、
    // 面板 `show`/`hide` 31、CG 两拍 32+31、press 13、滚动 30）都是**引擎帧 @60fps**。
    // 于是所有"按帧推进"的动画在高刷机上**快一倍**（用户报的"DIARY 翻页有动态但太快"：
    // 16 帧 @60 = 267 ms，@120 = 133 ms）。
    //
    // 修法（方案 A，选它而不是"把 onDrawFrame 节流到 60 Hz"）：
    //   · 节流 B 会让整机只出 60 帧、输入延迟最多 +16 ms，而且 90 Hz 屏上反而更抖；
    //   · A 只改**时间基准**：帧数按墙钟累计（`+= dt/16.6667` 取整），**帧数常量一个不动**
    //     （16/31/32/63/13/30 全部保持数据里的值），所有消费者（press、滚动节拍、实例时钟、
    //     diaryNav、cgClose/cgSwap）读到的仍然是"引擎帧"，掉帧时也照 60/s 推进，与脚本 ::sync() 同口径。
    //   · 代价：120 Hz 上"动画帧"每两帧才前进一次（60fps 观感，与原版一致），**绘制仍按刷新率**。
    /** 一个逻辑帧的毫秒数（60 fps = 脚本 `setVariableFrame(1)` 的节拍） */
    private val FRAME_MS = 16.6667
    /** 上一次 `onDrawFrame` 的时刻（墙钟，ms）；0 = 还没画过 */
    private var lastDrawAt = 0L
    /** 不足一逻辑帧的余量（0..1），累加到下一帧 */
    private var frameAcc = 0.0
    /**
     * 本次绘制**推进了几个逻辑帧**（0 = 这一帧距上一帧不足 16.67 ms，动画时间不前进）。
     * 由 [advanceFrameClock] 在 `onDrawFrame` 开头写好；逐帧自增的那种计数器
     * （`cgCloseF` / `cgSwapF`）必须按它推进，否则它们仍然是"渲染帧"口径。
     */
    private var frameStep = 1

    /**
     * 按墙钟推进 [frameCount]（逻辑帧）。见上面那段"为什么用 A 不用 B"。
     *
     * 卡顿保护：单帧最多补 8 帧（>133 ms 的一帧只算 8 帧，多余的余量丢掉）——
     * 否则切后台回来 / 一次性解码大图之后，动画会"一瞬间跳完"，比慢更难看。
     */
    // ===== EX470：帧时钟（把"墙钟毫秒换算成帧"改成"逻辑帧"）=====
    //
    // 以前所有动画都写成 framesSince(t0) —— 本质是"用毫秒推出帧数"。
    // 这样做的两个问题：
    //   ① 卡顿/切后台后动画会**一次性跳完**（因为墙钟走了那么多毫秒）；
    //   ② 全工程 31 处各写一遍，改 fps 常量就得全改（EX456 把标题面板改成 30fps 就踩过）。
    // 现在统一走 [framesSince]：按**逻辑帧时钟**（advanceFrameClock 推进的 frameCount）算，
    // 卡顿保护与 PC 的 suspend() 一致（掉帧不补足，动画从原处继续）。
    // EX549（用户：「动态效果怎么全没了」）：**20 bit 帧号回绕**。
    // 原来把 wallMs 和 frameCount 压进一个 Long（frame 只留 20 bit = 1,048,575），
    // 60 逻辑帧/秒 ⇒ 连续前台 **4 小时 51 分**后 frameCount 越界、环里的帧号回绕到 0，
    // 于是 `framesSince` 得到「约 100 万帧」⇒ 所有动画判定早已播完、一帧跳到终态：
    // 面板/菜单/弹窗/淡入淡出全部"没有动态"。改成两个数组、帧号用 Long，永不复位。
    private val clockRing = LongArray(512)      // 每帧记一条：wallMs
    private val clockFrame = LongArray(512)     // 同一格的逻辑帧号（Long，不回绕）
    private var clockRingIdx = 0
    private var clockRingN = 0

    private fun clockPush(wall: Long, frame: Int) {
        clockRing[clockRingIdx] = wall
        clockFrame[clockRingIdx] = frame.toLong()
        clockRingIdx = (clockRingIdx + 1) and 511
        if (clockRingN < 512) clockRingN++
    }

    /** 某个墙钟时刻对应的逻辑帧号（找不到就按 16.67ms/帧线性外推） */
    private fun frameAtWall(wall: Long): Float {
        var i = (clockRingIdx - 1) and 511
        var n = clockRingN
        while (n > 0) {
            val w = clockRing[i]
            val f = clockFrame[i].toFloat()
            if (w <= wall) return f + ((wall - w) / FRAME_MS).toFloat()
            i = (i - 1) and 511
            n--
        }
        return frameCount - ((android.os.SystemClock.uptimeMillis() - wall) / FRAME_MS).toFloat()
    }

    /** 从墙钟时刻 t0 到现在的**逻辑帧差**（t0<=0 视作"很久以前"） */
    private fun framesSince(t0: Long): Float {
        if (t0 <= 0L) return 1e9f
        return frameCount.toFloat() - frameAtWall(t0)
    }

    /** 30fps 基的动线（标题面板）：帧差 × 0.5 */
    private fun framesSince30(t0: Long): Float = framesSince(t0) * panelFpsScale

    /** EX477：标题面板的时间基（0.5 = 按 30fps 解释 lastTime，1.0 = 按 60fps）。--ei panel60 1 对照用 */
    // EX478（用户："60对"）：标题面板的口径按 **60fps** 定死（CONFIG/show 46 帧 = 767ms）。
    // 之前按 30fps 是错觉：当时把它当 30fps 的动线，实际引擎 tick 是 60（envplayer.nut:2404）。
    @Volatile var panelFpsScale = 1.0f
    private fun advanceFrameClock(now: Long) {
        if (lastDrawAt == 0L) {                 // 首帧：没有上一帧可比，按 1 帧起算
            lastDrawAt = now
            frameStep = 1
            frameCount++
            return
        }
        val dt = (now - lastDrawAt).coerceIn(0L, 250L)
        lastDrawAt = now
        frameAcc += dt / FRAME_MS
        var n = frameAcc.toInt()
        if (n >= 9) { n = 8; frameAcc = 0.0 } else if (n > 0) frameAcc -= n
        frameStep = n
        frameCount += n
        clockPush(now, frameCount)      // EX470：记进帧时钟环形缓冲
    }

    /** 逻辑帧号（= 60/s 的墙钟帧数；渲染帧率无关）。见 [advanceFrameClock]。 */
    private var frameCount = 0

    private fun recordFrame(start: Long) {
        val d = (android.os.SystemClock.uptimeMillis() - start)
        frameTimes[frameIdx % frameTimes.size] = d
        frameIdx++
        if (frameCount < 32) return          // 前 30 帧是启动/首场景加载，不计入稳态统计
        if ((frameCount - 30) % 20 == 0) {
            val n = minOf(frameCount - 30, frameTimes.size)
            if (n < 2) return
            val size = frameTimes.size
            val sorted = LongArray(n) { frameTimes[(((frameIdx - 1 - it) % size) + size) % size] }.sortedArray()
            val avg = sorted.sum() / n
            val p95 = sorted[(n * 95 / 100).coerceAtMost(n - 1)]
            val over32 = sorted.count { it > 32 }
            // EX476：把"单帧工作量"暴露给刷新率控制器（用它决定要 60/90/120/144）
            workMsAvg = avg
            workMsP95 = p95
            AppLog.i("Plamemo", "frame: n=" + n + " avg=" + avg + "ms p95=" + p95 + "ms max=" + sorted.last() + "ms over32=" + over32)
            // EX472/473：**真实呈现帧率**（不是 1000/单帧耗时 —— 那是"工作量"，不是 fps）。
            // 每 300 个逻辑帧报一次，用墙钟差算：fps = 帧数 / 实际经过秒数。
            val wallNow = android.os.SystemClock.uptimeMillis()
            if (fpsWall0 == 0L) { fpsWall0 = wallNow; fpsFrames0 = frameCount }
            if (frameCount - fpsFrames0 >= 300) {
                val dtMs = (wallNow - fpsWall0).coerceAtLeast(1L)
                val logicFps = (frameCount - fpsFrames0) * 1000f / dtMs
                // EX474：**呈现帧率**要数"真画了多少帧"，不能用逻辑帧（逻辑帧恒 60）
                val rdt = (wallNow - renderWall0).coerceAtLeast(1L)
                val renderFps = if (renderWall0 == 0L) 0f else (renderCount - renderCount0) * 1000f / rdt
                presentedFps = renderFps
                AppLog.i("Plamemo", "fps: 呈现 " + String.format(java.util.Locale.US, "%.1f", renderFps) +
                    " / 逻辑 " + String.format(java.util.Locale.US, "%.1f", logicFps) +
                    "（单帧工作量 avg " + avg + "ms p95 " + p95 + "ms over32 " + over32 + "）")
                fpsWall0 = wallNow; fpsFrames0 = frameCount
                renderWall0 = wallNow; renderCount0 = renderCount
            }
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        // EX676（M2）：捕获请求 → 在画新帧之前读上一帧（已画完/已呈现的缓冲；选项屏稳定多帧）
        if (capReadPending) {
            capReadPending = false
            val cb = capReadCb
            capReadCb = null
            if (cb != null) runCatching {
                val oldFb = sceneFbId
                var bmp: android.graphics.Bitmap? = null
                if (fboOn && oldFb != 0) {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFb)
                    bmp = readFbBitmap(fboW, fboH)
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                } else {
                    val pb = readFbBitmap(surfW, surfH)
                    if (pb != null) {
                        val sr = stageRectPx()
                        bmp = if (sr != null && sr[0] >= 0 && sr[1] >= 0 && sr[2] > 8 && sr[3] > 8 &&
                            sr[0] + sr[2] <= surfW && sr[1] + sr[3] <= surfH)
                            android.graphics.Bitmap.createBitmap(pb, sr[0], sr[1], sr[2], sr[3]) else pb
                    }
                }
                if (bmp != null) {
                    AppLog.i("Plamemo", "captureSceneFbo done (deferred) " + bmp.width + "x" + bmp.height + " fbo=" + (fboOn && oldFb != 0))
                    cb(bmp)
                }
            }.onFailure { AppLog.i("Plamemo", "capture deferred fail: " + it) }
        }
        // EX326：默认先画到 960×544 的 FBO（与 PC 同构的 1:1），最后一次性放大；`--ei fbo 0` 退回直画。
        // **小屋（skinship）不动**（用户 2026-11-14："小屋先不动，动其他的就行了"）：
        // 那一屏是 GL 背景 + 透明 WebView 角色 + overlay Canvas 三层合成，先保持原来的直画路径。
        val useFbo = fboOn && !skinshipOpen() && flatView == null
        if (!useFbo) {
            tgtS = viewS; tgtX = viewX; tgtY = viewY
            sceneFbId = 0
            drawFrameInner(gl)
            maybeCaptureMenuSnap()
            if (capModeReq != 0) nextFrameHook?.invoke()   // EX676：预热帧后再来一帧读回
            return
        }
        ensureFbo()
        tgtS = 1f; tgtX = 0; tgtY = 0
        sceneFbId = fboId
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glViewport(0, 0, fboW, fboH)
        drawFrameInner(gl)
        maybeCaptureMenuSnap()      // EX553：在 FBO 还绑着、菜单/窗都没画的这一帧抓底板
        // EX465：把"FBO → 屏幕"这一趟也计时（quality 不变，只是量它）
        if (capModeReq != 0) nextFrameHook?.invoke()   // EX676：预热帧后再来一帧读回（FBO 路径）
        val blitT0 = System.nanoTime()
        blitFbo()
        if (profOn) profAcc[2 + 0].let { } // 占位，保持结构清晰
        if (profOn) blitNanos += System.nanoTime() - blitT0
    }

    // ===== EX465：帧耗时分解（prof）=====
    /** 每帧各段累计纳秒：0=场景(bg/立绘/CG) 1=消息窗 2=面板/菜单 3=弹窗/后处理 4=总计 */
    private val profAcc = LongArray(8)
    private var profFrames = 0
    private var profMark = 0L
    /** --ei prof 1 时每 40 帧打一行分解 */
    @Volatile var profOn = false
    /** EX502：绘制输出模式（`--ei drawlog 1`）—— 每帧把画了哪些部件、落点、混合写进 cache/draw.log */
    @Volatile var drawLogOn = false
    private var drawLogFrames = 0

    private fun profMarkStart() { profMark = System.nanoTime() }
    private fun profMarkTo(idx: Int) {
        if (!profOn) return
        val now = System.nanoTime()
        profAcc[idx] += now - profMark
        profMark = now
    }
    private fun profFlush(totalNanos: Long) {
        if (!profOn) return
        profAcc[4] += totalNanos
        profFrames++
        if (profFrames < 40) return
        val n = profFrames.toFloat()
        AppLog.i("Plamemo", "prof: scene=" + f1(profAcc[0] / 1e6f / n) +
            " (bg=" + f1(profAcc[5] / 1e6f / n) + " char=" + f1(profAcc[6] / 1e6f / n) +
            " cg=" + f1(profAcc[7] / 1e6f / n) + ")" +
            "ms win=" + f1(profAcc[1] / 1e6f / n) +
            "ms panel=" + f1(profAcc[2] / 1e6f / n) +
            "ms post=" + f1(profAcc[3] / 1e6f / n) +
            "ms total=" + f1(profAcc[4] / 1e6f / n) + "ms blit=" + f1(blitNanos / 1e6f / n) +
            "ms texMiss=" + texMiss)
        texMiss = 0
        blitNanos = 0
        for (i in profAcc.indices) profAcc[i] = 0
        profFrames = 0
    }

    /** EX466 诊断：--ei nodraw 1 时只清屏，用来判"帧时间到底耗在绘制上还是耗在等垂直同步" */
    @Volatile var noDraw = false

    /** EX553：本帧画完（且 menuSnapHold 让菜单/窗都没画）后抓菜单底板 */
    private fun maybeCaptureMenuSnap() {
        if (!menuSnapArmed) return
        menuSnapArmed = false
        captureMenuSnapshot()
        menuSnapNoMsgWin = false
        if (menuSnapHold > 0) menuSnapHold--
    }

    private fun drawFrameInner(gl: GL10?) {
        // EX528：菜单要开 → 先抓上一帧（此时 back buffer 还保留着上一帧画面）做模糊底板
        // EX547：抓底板要「上一帧已经不画窗」—— 先让一帧无窗绘制，下一帧再读像素（glReadPixels 读的是上一帧）。
        // EX553（用户：「系统背景还有对话框」）：glReadPixels 在**帧首**读到的是上一帧，而双缓冲下上一帧
        // 正是"还有窗"的那帧（窗口只跳过 1 帧不够）。改成：帧首只**置位**，在**本帧画完后**再读当前缓冲，
        // 并且这一帧同时"不画窗 + 不画菜单"（menuSnapHold=1），抓到的就是纯舞台。
        if (menuSnapPending) {
            if (menuSnapWait > 0) menuSnapWait-- else { menuSnapPending = false; menuSnapArmed = true }
        }
        if (blSnapPending) { blSnapPending = false; captureBlurStage() }
        if (suppressMsgWin && suppressMsgUntil > 0L && android.os.SystemClock.uptimeMillis() >= suppressMsgUntil) {
            suppressMsgWin = false; suppressMsgUntil = 0L
        }
        renderCount++                       // EX474：真画了一帧
        if (noDraw) {
            val t = android.os.SystemClock.uptimeMillis()
            advanceFrameClock(t)                  // 时钟照走，否则 recordFrame 永远不出统计
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            recordFrame(t)
            return
        }
        if (frameDbg++ < 2) AppLog.i("Plamemo", "onDrawFrame #" + frameDbg + " title=" + titleState)
        if (drawLogOn) {
            drawLogFrames++
            if (drawLogFrames >= 3600) { drawLogFrames = 0; AppLog.rotateDrawLog() }
        }
        if (drawLogOn) AppLog.draw("===== f=" + frameCount + " fade=" + f2(fadeLv) + " motion=" + screenMotion + " st=" + (screenStateName ?: "-") +
            " title=" + (titleState ?: "-") + " sysMenu=" + sysMenuOn + " bg=" + bgFiles.size + " chars=" + chars.size + " =====")
        val t0 = android.os.SystemClock.uptimeMillis()
        val t0Nanos = System.nanoTime()
        profMarkStart()
        // EX34-④：**先把逻辑帧时钟推进到"现在"**，再画这一帧 —— 这样本帧所有
        // 「读 frameCount / 锁存 pressFrame0 / 算实例时钟」的地方拿到的都是同一个逻辑帧号。
        // 放在最前面（而不是 recordFrame 那个出口）还有一个原因：onDrawFrame 有 5 个 return 分支，
        // 只有这一个入口能保证每条分支都推进。
        advanceFrameClock(t0)
        val capM = capModeReq               // EX676：本帧捕获合同（0 无 / 1 纯场景 / 2 场景+选项）
        val capHide = capM != 0
        basePanelDraws = 0                 // 每帧归零（`--ei animdbg 1` 用它统计"本帧第几次画左侧标签板"）
        // S3-2（18a）：flatroom 预热——趁启动/标题/进房黑幕期间在 GL 线程把 flat 模型就绪（不画）
        if (flatRoom != null && !flatRoomPrepared) {
            val p0 = android.os.SystemClock.uptimeMillis()
            try { flatRoom?.prepare(surfW, surfH) } catch (t: Throwable) { AppLog.e("PMEmote", "flatroom: prepare err " + t.message, t) }
            flatRoomPrepared = true
            AppLog.i("PMEmote", "flatroom: prepare surf=" + surfW + "x" + surfH + " take=" + (android.os.SystemClock.uptimeMillis() - p0) +
                "ms loaded=" + (flatRoom?.loaded() ?: false) + " failed=" + (flatRoom?.failed() ?: false) +
                (if (flatRoom?.failed() == true) " reason=" + flatRoom?.failReason() else ""))
        }
        // flatview 调试：只画纯黑底 + flat 角色（不画房间背景/UI/标题；与官方角色同坐标系）
        flatView?.let { fv ->
            try { fv.draw(surfW, surfH) } catch (t: Throwable) { AppLog.e("PMEmote", "flat: draw err " + t.message, t) }
            recordFrame(t0)
            return
        }
        uploadReady()
        // 2026-10-28：**舞台之外必须是纯黑**（用户要求左右黑边保持黑色）。
        // 以前标题卡 clear 白、菜单 clear 深蓝，是为了铺满整屏避免"阴影"；
        // 现在沉浸式全屏 + 黑边，统一 clear 黑，标题/菜单自己的画面只画在 960x544 的 viewport 里。
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uStage, 960f, 544f)
        resetRot()
        fadeLv = fadeLevel()                 // EX23/EX24：这一帧的黑罩（含"到黑→切换→等就绪→撤罩"）
        tickPress()                          // EX24：按下闪一下的帧计数（闪完才叫起转场）
        // 整屏合成模式（EXTRA 面板等）—— **必须排在标题分支之前**（EX22-①）：
        // 进 EXTRA 时标题先留着当"上一帧画面"（避免点一下就变黑），只有这一支会去画面板；
        // 若先走标题分支就永远不会画面板（实测：亮度一直停在标题的 132，面板打不开）。
        if (screenStateName != null && !panelOverAdv) {
            // EX542（用户：「点击 title 的弹窗选项时，系统面板都会闪一下」）：draw.log 抓到 f=825 这一帧
            // **同一帧里画了 pm_title 的 25 件 + pm_systemmenu 的 25 件**（前后帧只有其中一套）⇒ 单帧重影。
            // 系统菜单开着时不画标题垫底：菜单本身就是全屏底板，垫底只会在切换那一帧露出来。
            if (titleState != null && !sysMenuOn) drawTitle()
            screenParts = 0
            screenPartsTried = 0
            frameCover = 0f
            drawScreen()
            // EX22-① 诊断：这一帧面板什么都没画、标题也已经撤掉 ⇒ 就是一帧黑屏
            // EX33-④：判据从"部件数 == 0"改成"**真的画上去的面积** < 2% 屏"，因为实测抓到的黑帧是
            // `tried=26 drawn=4 cover=0.00` —— 部件表非空、还真的发出了 4 个极小的四边形，屏幕上却
            // 是纯黑（`screenLum mean=0.0 dark%=100`）。数部件个数抓不到它，面积才抓得到。
            // 另外：黑罩正在盖（fadeLv>0）时不算黑帧（那是正常转场），CG/正文页盖在上面时也不补底座。
            if (titleState == null && frameCover < 0.02f && fadeLv <= 0.01f &&
                extraCgTex <= 0 && extraCgPending == null && diaryIdx < 0) {
                blankFrames++
                if (blankFrames <= 8) AppLog.i("Plamemo",
                    "blankFrame #" + blankFrames + " f=" + frameCount + " motion=" + screenMotion +
                    " st=" + screenStateName + " tried=" + screenPartsTried + " drawn=" + screenParts +
                    (if (blackDbgOn) " last=" + lastDrawInfo else ""))
                // EX30 兜底：这一帧真的没画出东西（数据没加载好 / 刚好跨在换页那一拍 /
                // 页面板 `show` 的 t=0 整窗在屏外且底座也没画）⇒ **整屏黑**。60 fps 录屏实测到过：
                // 该帧均值 1.9/255、前后两帧逐像素一致（`_r26ev/r29f/f0480.png`）。
                // 这里强制补画菜单底座，宁可多露一帧菜单，也不再留黑帧。
                if (extraIsOpen()) {
                    drawExtraBasePanel()
                    if (blankFrames <= 8) AppLog.i("Plamemo",
                        "blankFrame → 兜底画菜单底座 f=" + frameCount + " motion=" + screenMotion +
                        "（本帧 cover=" + f2(frameCover) + " 打算画 " + screenPartsTried +
                        " 个、真画 " + screenParts + " 个）")
                }
            }
            // EX363：**面板之上的确认框**（SAVE 的 YESNO_SAVE_OVER）。这一支以前直接 return ⇒
            // 弹窗状态在、画面却不画（点得到、看不到）。放在 drawScreen 之后、黑罩之前。
            // EX550：整屏面板这一支同样**所有弹窗都画**（以前非 saveload 面板会把 NOTIFY 丢掉）
            if (dlgState != null) drawDialog()
            // S3-2（18a）：flatroom——GL 房间背景/UI 已由 drawScreen() 画完；在 GL 同表面画 flat 角色（替代 WebView 角色层），
            // 黑罩（drawFadeOverlay）仍盖在最上；overlay Canvas/SkinshipDragFxView 是更上层的 View，自然在角色之上。
            if (flatRoom != null && skinshipOpen() && !flatRoomFailed()) {
                try { flatRoom?.draw(surfW, surfH) } catch (t: Throwable) { AppLog.e("PMEmote", "flatroom: draw err " + t.message, t) }
                // 18d-2a：把 flat 布局投影导给 8 区命中（stageToModel）：flat 投影 screen = canvas/2 + coord + model*scale（coord=(ox-W/2,oy-H/2)）
                // stageToModel: px=x*MW/960, py=y*MH/544；取 MW/MH=960k/544k、cx=ox-offX-MW/2、cy=oy-offY-MH/2（k/off=舞台→屏 letterbox）
                // ⇒ model=((stage*k+off)-ox)/scale ⇒ 与 flat 屏幕投影一致（任意 letterbox 宽高比都成立）
                try {
                    val li = flatRoom?.layoutInfo()
                    if (li != null && !flatCanvasLogged) {
                        flatCanvasLogged = true
                        AppLog.i("PMEmote", "flatroom: canvas=" + surfW + "x" + surfH + " layout: scalePx=" + String.format("%.4f", li[0]) +
                            " ox=" + String.format("%.1f", li[1]) + " oy=" + String.format("%.1f", li[2]) +
                            " (flat model→dev: dev=(ox+mx*scale,oy+my*scale); 8 区 hit 走 flat 模型变换)")
                    }
                    if (li != null) {
                        val sc = li[0]; val fox = li[1]; val foy = li[2]
                        val fw = surfW.toFloat(); val fh = surfH.toFloat()
                        val kk = minOf(fw / 960f, fh / 544f)
                        val offX = (fw - 960f * kk) / 2f
                        val offY = (fh - 544f * kk) / 2f
                        val mw = 960f * kk; val mh = 544f * kk
                        setSkinshipModelTransform(sc, fox - offX - mw / 2f, foy - offY - mh / 2f, mw, mh, 1f)
                    }
                } catch (t: Throwable) { AppLog.e("PMEmote", "flatroom: model transform err " + t.message, t) }
            }
            drawFadeOverlay()                        // EX23：淡出到黑的罩子
            if (lineDbgOn) linePixelProbe()          // EX28-③：本帧画完后沿选中行读一次像素
            if (flickDbgOn) screenLuminance()        // EX29：开/关容器闪烁的逐帧均值
            recordFrame(t0)
            return
        }
        // PC 的 title_help/title_config 会先退出 title menu（titleState=null），
        // 面板是开在**黑屏**上的。此时也必须画 titlePanel，否则就是整屏纯黑。
        // EX442：游戏内 HELP（对象 help）是"掩膜揭开"效果 —— 底下得先有游戏画面/系统菜单，
        // 所以它**不**走这条"只画面板"的分支，而是在 ADV 分支末尾盖上去（见 drawAdvHelp）。
        if (titleState == null && titlePanel != null && !helpFromAdv && !titlePanelOverAdv) {
            drawTitlePanel()
            if (dlgState != null) {
                if (dlgState!!.startsWith("YESNO") || dlgOnTitle) drawDialog() else cancelDialog()
            }
            drawFadeOverlay()
            recordFrame(t0)
            return
        }
        // 标题模式：只画标题，不画剧本舞台
        if (titleState != null) {
            drawTitle()
            // CONFIG / HELP：原版是叠在标题之上的 `MotionPanelLayer`（override.nut:6847 / 6892-6907），
            // 所以先画标题、再把面板盖上去（EX15）
            if (titlePanel != null) drawTitlePanel()
            // CONFIG 的 `YESNO_INIT` 确认框盖在面板之上（EX19；此前对话框只在 ADV 分支画）
            // NOTIFY/OK 不属于标题层：如果启动弹窗的 hide 还没走完、或别的屏幕留下状态，
            // 这里直接丢掉，避免"EXTRA 退回主菜单闪一下弹窗"。
            if (dlgState != null) {
                if (dlgState!!.startsWith("YESNO") || dlgOnTitle) drawDialog() else cancelDialog()
            }
            drawFadeOverlay()                        // EX23：淡出到黑的罩子
            recordFrame(t0)
            return
        }
        // 对话框模式：黑底 + 对话框（启动时的「读文档」弹窗）
        // EX441（用户："点击 title 后会弹出弹窗"）：这条**只给"场上什么都没有"的启动弹窗**用。
        // 以前只要 dlgState 非空就直接到这里 return —— 游戏内弹的 YESNO_TITLE / YESNO_QLOAD 于是
        // 只剩黑底 + 弹窗（舞台、消息窗、系统菜单全不画）；更糟的是系统菜单的 `out` 动画只由
        // drawSysMenu 推进，菜单状态永远停在 true ⇒ BACK 一直被"关菜单"吞掉、弹窗也取消不了。
        // 现在：舞台有内容就落到下面的 ADV 分支（画舞台 → 系统菜单 → 弹窗）。
        if (dlgState != null) {
            val stageEmpty = bgFiles.isEmpty() && cgFiles.isEmpty() && chars.isEmpty() && body.isEmpty()
            if (stageEmpty) {
                drawDialog()
                recordFrame(t0)
                return
            }
        }
        // ① 背景 / 图层（zpos 降序 → 先画远的）。有转场时先把上一行的图按 (1−t) 垫在下面
        val bgT = maxFade(bgFade)
        val nowAnim = android.os.SystemClock.uptimeMillis()
        val bgEl = if (bgAnimT0 > 0L) (nowAnim - bgAnimT0).toFloat() else (nowAnim - animStart).toFloat()
        val cgEl = if (cgAnimT0 > 0L) (nowAnim - cgAnimT0).toFloat() else (nowAnim - animStart).toFloat()
        if (bgT < 1f) for (f in prevBgs) if (f.isNotEmpty())
            drawStage1to1(f, 1f - bgT)
        for (i in bgFiles.indices) {
            val f = bgFiles[i]
            if (f.isEmpty()) continue
            val a = layerAlpha(bgFade, i)
            drawStage1to1(f, a, animOff(i, bgOff, bgAnimX, bgAnimY, bgEl))
        }
        if (profOn) profMarkTo(5)          // EX465：bg 到此（profAcc[5]）
        // ② 立绘：先画正在淡出的（上一行的人），再画当前的
        for (c in goneChars) drawChar(c)
        for (c in chars) drawChar(c)
        // ②' 情绪符号（class=layer，画面上的「汗滴/问号/闪电」）
        drawEmos()
        if (profOn) profMarkTo(6)          // EX465：立绘到此（profAcc[6]）
        // ③ CG（event，恒在立绘之上）
        val cgT = maxFade(cgFade)
        if (cgT < 1f) for (f in prevCgs) if (f.isNotEmpty())
            drawStage1to1(f, 1f - cgT)
        for (i in cgFiles.indices) {
            val f = cgFiles[i]
            if (f.isEmpty()) continue
            drawStage1to1(f, layerAlpha(cgFade, i), animOff(i, cgOff, cgAnimX, cgAnimY, cgEl))
        }
        // ③'' blacktrans（EX576 按 PC envenv.nut:659-698 / envsystem.nut:251-282）：
        //      0..begin：旧画面完全盖住新画面，黑幕 alpha 0→1（淡到黑）
        //      begin..total：新画面已就位，黑幕 alpha 1→0（淡回）
        //   旧实现只烘 begin（= 总时长一半）且 50/50 切分 ⇒ 每段只有 PC 的 1/4 时长；颜色也没带上。
        val btEl = if (btMs > 0) (android.os.SystemClock.uptimeMillis() - btStart).toInt() else 0
        if (btMs > 0 && btEl < btBeginMs) {
            // EX585（用户：「pm00_01 变白应该是从黑变白；现在背景直接变 CG 后变白，CG 应在变白后面」）：
            // PC 的 begin 阶段画的是**旧画面**的抓屏；pm00_01 前几句舞台是空的（旧画面 = 纯黑），
            // 而新画面（CG）已经先画在下面 ⇒ 旧画面没东西可盖，CG 就提前露出来了。
            // 旧画面没有 bg/CG 时，用纯黑把新画面盖住，保证 begin 是「旧画面/黑 → 白」。
            val prevEmpty = prevStageBgs.none { it.isNotEmpty() } && prevStageCgs.none { it.isNotEmpty() }
            if (prevEmpty) drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, 1f)
            for (f in prevStageBgs) if (f.isNotEmpty()) drawStage1to1(f, 1f)
            for (c in prevStageChars) drawChar(c)
            for (f in prevStageCgs) if (f.isNotEmpty()) drawStage1to1(f, 1f)
        }
        // ③' 整帧转场：旧舞台按 (1−t) 盖在新画面上（含它自己的背景/立绘/CG）
        if (btMs == 0 && transMs > 0) {
            val t = ((android.os.SystemClock.uptimeMillis() - transStart).toFloat() / transMs).coerceIn(0f, 1f)
            if (t < 1f) {
                globalAlpha = 1f - t
                val mt = if (maskName.isEmpty()) 0 else maskTexOf(maskName)
                if (mt != 0) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mt)
                    GLES20.glUniform1i(uMask, 1)
                    GLES20.glUniform1f(uUseMask, 1f)
                    GLES20.glUniform1f(uProgress, t)
                    GLES20.glUniform1f(uVague, maskVague.toFloat())
                }
                for (f in prevStageBgs) if (f.isNotEmpty())
                    drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, globalAlpha)
                for (c in prevStageChars) drawChar(c)
                for (f in prevStageCgs) if (f.isNotEmpty())
                    drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, globalAlpha)
                if (mt != 0) {
                    GLES20.glUniform1f(uUseMask, 0f)
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                }
                globalAlpha = 1f
            }
        }
        if (profOn) profMarkTo(7)          // EX465：CG/转场到此（profAcc[7]）
        if (profOn) profMarkTo(0)          // EX465：场景(bg/立绘/CG/转场) 到此
        // ④ 消息窗
        if ((body.isNotEmpty() || speaker.isNotEmpty()) && !suppressMsgWin && !capHide &&
            !(hideMsgWinInBt && btMs > 0 && btEl < btMs)) {
            if (winTex != 0) drawMsgWin() else drawSolid(32f, 412f, 896f, 132f, 0.04f, 0.06f, 0.12f, 0.80f)
            // EX540: AUTO / SKIP 角标（PC 的 pm_autoskip / AUTOSKIP 三态：auto 2f / class 3f / skip 2f）
            if (!sysMenuOn && !panelOverAdv && !capHide) drawAutoSkipBadge()
        }
        if (profOn) profMarkTo(1)          // EX465：消息窗到此
        // ④' EX423 系统菜单（PC 按 Del 那一屏）：盖在消息窗之上
        if (sysMenuOn && !hideUIForCapture && !capHide) drawSysMenu()
        // EX448（用户："系统菜单的 config 的黑底还没去掉"）：CONFIG 也从系统菜单"叠"上来，
        // 底下照样是游戏 + 系统菜单（以前它走 titleState==null 的"只画面板"分支 ⇒ 面板下面是黑底）。
        if (titlePanelOverAdv && titlePanel != null && !capHide) drawTitlePanel()
        // EX446：从系统菜单打开的 SAVE/LOAD/QUICK 面板 —— 叠在游戏画面 + 菜单之上（不黑屏）
        if (panelOverAdv && screenStateName != null && !(capHide && capM == 1)) {
            if (screenPanelDbg) AppLog.i("Plamemo", "panelOverAdv draw: bg=" + bgFiles.size +
                " chars=" + chars.size + " body=" + body.length + " menu=" + sysMenuOn)
            drawScreen()
        }
        // ④'' 游戏内的确认框（YESNO_TITLE / YESNO_QLOAD / YESNO_LOAD …）
        // EX441：以前 ADV 这一支**根本不画弹窗** —— drawDialog() 只在 EXTRA / 标题面板 / 标题 /
        // 启动弹窗四处调，所以游戏内按 BACK 弹的 YESNO_TITLE"状态在、画面没有"
        // （verify_title_p1 第 4 项只 grep 日志，于是一直 PASS）。判据与 EXTRA 那支同口径。
        // EX550（P0-1）：以前这里只放行 `YESNO*`/`dlgOnTitle`，NOTIFY（DIALOG_SAVING 等）被
        // `cancelDialog()` 直接丢掉 ⇒ 快速存档时"保存中"框一帧都不显示，只剩黑屏。现在**所有弹窗都画**。
        if (dlgState != null && !capHide) drawDialog()
        if (profOn) profMarkTo(2)          // EX465：面板/菜单到此
        // ④''' EX442：游戏内 HELP（对象 help）—— 盖在游戏/系统菜单之上，用 type=7 掩膜揭开
        if (helpFromAdv && titlePanel == "pm_help" && !capHide) drawAdvHelp()
        // ③''' blacktrans 的黑幕（盖在消息窗之上，因为数据里同时带 msgoff=1）
        if (btMs > 0 && btEl < btMs && !capHide) {
            val a = if (btEl < btBeginMs)
                btEl.toFloat() / maxOf(1, btBeginMs)
            else
                1f - (btEl - btBeginMs).toFloat() / maxOf(1, btMs - btBeginMs)
            val cr = ((btArgB shr 16) and 0xFF) / 255f
            val cg2 = ((btArgB shr 8) and 0xFF) / 255f
            val cb = (btArgB and 0xFF) / 255f
            drawSolid(0f, 0f, 960f, 544f, cr, cg2, cb, a.coerceIn(0f, 1f))
        }
        if (profOn) { profMarkTo(3); profFlush(System.nanoTime() - t0Nanos) }
        recordFrame(t0)
        // ⑤' EX676：捕获合同帧（FBO 960×544 离屏读回，按 capM 隐藏 UI；纯场景/场景+选项）
        // 第一帧（强制 FBO 首帧）只预热：不读、保留请求，请求下一帧再读（首帧 FBO 背景未齐 → 黑底）
        if (capM != 0 && !capWarm) {
            capWarm = true
            AppLog.i("Plamemo", "captureSceneFbo warm frame (mode=" + capM + " fb=" + sceneFbId + ")")
        } else if (capM != 0) {
            capWarm = false
            capModeReq = 0
            val cb = capCbReq
            capCbReq = null
            if (cb != null) runCatching {
                val fromFbo = sceneFbId != 0
                val w = if (fromFbo) fboW else surfW
                val h = if (fromFbo) fboH else surfH
                if (w > 0 && h > 0) {
                    val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
                    GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    buf.rewind()
                    val px = IntArray(w * h)
                    for (y in 0 until h) for (x in 0 until w) {
                        val i = ((y * w) + x) * 4
                        val r = buf.get(i).toInt() and 0xFF
                        val gg = buf.get(i + 1).toInt() and 0xFF
                        val b = buf.get(i + 2).toInt() and 0xFF
                        px[((h - 1 - y) * w) + x] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
                    }
                    val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    // EX676（R3）：非 FBO 路径（fbo=false / skinship 直画）读到的是整屏（含黑边）→ 按 stageRectPx 裁出舞台（960×544 等比）再 rgbOf
                    var outBmp = bmp
                    if (!fromFbo) {
                        val sr = stageRectPx()
                        if (sr != null && sr[0] >= 0 && sr[1] >= 0 && sr[2] > 8 && sr[3] > 8 &&
                            sr[0] + sr[2] <= w && sr[1] + sr[3] <= h) {
                            outBmp = android.graphics.Bitmap.createBitmap(bmp, sr[0], sr[1], sr[2], sr[3])
                        }
                    }
                    AppLog.i("Plamemo", "captureSceneFbo done mode=" + capM + " " + w + "x" + h + " fromFbo=" + fromFbo + " out=" + outBmp.width + "x" + outBmp.height)
                    cb(outBmp)
                }
            }.onFailure { AppLog.i("Plamemo", "captureSceneFbo fail: " + it) }
        }
        // ⑤ 截帧（存档缩略图）：放在 onDrawFrame 最末尾，保证读到的是这一帧的完整画面
        captureCb?.let { cb ->
            captureCb = null
            try {
                val w = surfW
                val h = surfH
                if (w > 0 && h > 0) {
                    val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
                    GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    buf.rewind()
                    val raw = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    raw.copyPixelsFromBuffer(buf)
                    val m = android.graphics.Matrix().apply { postScale(1f, -1f) }   // GL 原点在左下
                    val flipped = android.graphics.Bitmap.createBitmap(raw, 0, 0, w, h, m, true)
                    raw.recycle()
                    cb(flipped)
                }
            } catch (e: Throwable) { AppLog.i("Plamemo", "capture fail: " + e) }
        }
    }

    /**
     * 情绪符号（PC 侧实测：不是 E-mote 网格，是「图集格 + 关键帧」的纯时间线，见 work/pc_side_report.md §6）。
     *   · 60fps：帧号 = 经过毫秒 × 60 / 1000
     *   · 每层取「≤ 当前帧的最后一个关键帧」，字段缺失落默认（zx/zy=1、opa=255）
     *   · 落点 = (480+xpos, 272+ypos) + coord − 锚点×缩放；1:1，不乘 camScale
     *   · loopTime = -1 ⇒ 播一次停住；超过 lastTime 就锁在最后一帧
     */
    private val EMO_SCALE = 0.75f

    /** 调试：把某个情绪符号按固定帧钉在台上，方便对着 PC 截图 A/B 落位 */
    fun setEmoTest(name: String, freezeMs: Long = 500) {
        emos = listOf(EmoSpec(name, 0f, 180f))
        emoKey = "test:" + name
        emoStart = android.os.SystemClock.uptimeMillis() - freezeMs
    }

    private var emoLogged = false

    private fun drawEmos() {
        val data = emoJson
        val list = emos
        if (!emoLogged) {
            emoLogged = true
            AppLog.i("Plamemo", "emo: data=" + (data != null) + " atlas=" + emoAtlas + " list=" + list.size)
        }
        if (data == null) return
        if (list.isEmpty() || emoAtlas == 0) return
        val labels = data.optJSONObject("labels") ?: return
        val icons = data.optJSONObject("icons") ?: return
        val frame = ((android.os.SystemClock.uptimeMillis() - emoStart) * 60L / 1000L).toInt()
        for (e in list) {
            val lb = labels.optJSONObject(e.name) ?: continue
            val last = lb.optInt("last", 0)
            val t = if (last > 0 && frame > last) last else frame
            val lays = lb.optJSONArray("layers") ?: continue
            for (i in 0 until lays.length()) {
                val L = lays.optJSONObject(i) ?: continue
                val ic = icons.optJSONArray(L.optString("icon")) ?: continue
                val fs = L.optJSONArray("frames") ?: continue
                var fr: JSONArray? = null
                for (j in 0 until fs.length()) {
                    val cand = fs.optJSONArray(j) ?: continue
                    if (cand.optInt(0, 0) <= t) fr = cand
                }
                val cur = fr ?: continue
                val cx = cur.optDouble(1, 0.0).toFloat()
                val cy = cur.optDouble(2, 0.0).toFloat()
                val zx = cur.optDouble(3, 1.0).toFloat()
                val zy = cur.optDouble(4, 1.0).toFloat()
                val opa = cur.optInt(5, 255)
                if (opa <= 0) continue
                val ox = if (L.has("ox") && !L.isNull("ox")) L.optDouble("ox", 0.0).toFloat() else ic.optDouble(4, 0.0).toFloat()
                val oy = if (L.has("oy") && !L.isNull("oy")) L.optDouble("oy", 0.0).toFloat() else ic.optDouble(5, 0.0).toFloat()
                // 坐标口径（待实机 A/B，见 work/pc_side_report.md §8①）：
                // PSB 画布 1280×720 → 舞台 960×544 是 0.75；且 class=layer 的 cameraMode 带 bit6(flipy)，
                // 所以 y 取反。按 1:1 直放时「?」会掉到消息窗里（实测），0.75+翻转后落在头部附近。
                val px = 480f + (e.x + cx - ox * zx) * EMO_SCALE
                val py = 272f - (e.y + cy - oy * zy) * EMO_SCALE
                val w = ic.optDouble(2, 0.0).toFloat() * zx * EMO_SCALE
                val h = ic.optDouble(3, 0.0).toFloat() * zy * EMO_SCALE
                // 关键帧里的 angle：PM_EM007 有 6 处（120°/84.7°/60°…）。绕图标中心转。
                val ang = cur.optDouble(6, 0.0).toDouble()
                if (ang != 0.0) {
                    val rad = Math.toRadians(ang)
                    rotSin = Math.sin(rad).toFloat()
                    rotCos = Math.cos(rad).toFloat()
                    rotPx = px + w / 2f
                    rotPy = py + h / 2f
                } else resetRot()
                drawQuad(
                    emoAtlas, emoAtlasW.toFloat(), emoAtlasH.toFloat(),
                    ic.optDouble(0, 0.0).toFloat(), ic.optDouble(1, 0.0).toFloat(),
                    ic.optDouble(2, 0.0).toFloat(), ic.optDouble(3, 0.0).toFloat(),
                    px, py, w, h,
                    1f, 1f, 1f, opa / 255f * globalAlpha
                )
            }
        }
    }

    /** 这一行里最长的那段转场，换算成 0..1 的进度（1 = 已完成） */
    private fun maxFade(f: IntArray): Float {
        if (f.isEmpty()) return 1f
        var m = 0
        for (v in f) if (v > m) m = v
        if (m <= 0) return 1f
        val ms = android.os.SystemClock.uptimeMillis() - animStart
        return (ms.toFloat() / m).coerceIn(0f, 1f)
    }

    /** 遮罩贴图（trans.rule → webp/image/<name>.psb.m/<name>.webp），按名字缓存 */
    private fun maskTexOf(name: String): Int {
        maskTex[name]?.let { return it }
        return try {
            val bmp = assets.open("webp/image/" + name + ".psb.m/" + name + ".webp")
                .use { BitmapFactory.decodeStream(it) } ?: return 0
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            maskTex[name] = id[0]
            id[0]
        } catch (e: Throwable) { 0 }
    }

    /** 第 i 层的透明度：该层有转场就按自己的时长走，没有就直出 */
    private fun layerAlpha(f: IntArray, i: Int): Float {
        val ms = if (i < f.size) f[i] else 0
        if (ms <= 0) return 1f
        val e = android.os.SystemClock.uptimeMillis() - animStart
        return (e.toFloat() / ms).coerceIn(0f, 1f)
    }

    // ---------------- 消息窗 + 文字 ----------------

    /**
     * EX423：把 `pm_main` 的一个图标按「中心 + 角度」直接画出去（消息窗上那两个转动的圈用）。
     * 不走 `drawMotionParts`：那两个 `mes_ring` 状态没有 `coord`，走部件表会被算成 0 尺寸/被 clip 吃掉。
     */
    private fun drawMainIconRot(icon: String, cx: Float, cy: Float, ang: Float, alpha: Float, bm: Int) {
        val doc = motion("pm_main") ?: return
        val ic = doc.icon("tex", icon)
        val pg = motionPage("pm_main", "tex")
        if (msgWinDbgLeft > 0) AppLog.i("Plamemo", "ring draw " + icon + " ic=" + (ic?.let { it.w.toInt().toString() + "x" + it.h.toInt() } ?: "null") +
            " pg=" + pg + " a=" + ang.toInt() + " alpha=" + alpha)
        if (ic == null || pg == 0) return
        val (pw, ph) = motionPageSize["pm_main/tex"] ?: (1024 to 1024)
        val rad = Math.toRadians(ang.toDouble())
        rotSin = Math.sin(rad).toFloat(); rotCos = Math.cos(rad).toFloat()
        rotPx = cx; rotPy = cy
        // 关键：`drawQuad` 不碰 `uUseMask`。上一笔若是带遮罩的转场（uUseMask=1），
        // 这两颗环就会去采样 unit1 的遮罩 ⇒ 被整片裁掉（表现就是「画了但看不见」）。
        GLES20.glUseProgram(program)
        GLES20.glUniform1f(uUseMask, 0f)
        GLES20.glUniform1f(uCut, 0f)
        GLES20.glUniform1f(uWedgeOn, 0f)
        setBlend(bm)
        drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
            cx - ic.ox, cy - ic.oy, ic.w, ic.h, 1f, 1f, 1f, alpha)
        resetRot()
    }

    // ===== EX540：AUTO / SKIP 角标（pm_autoskip / AUTOSKIP）=====
    //
    // 数据（pm_autoskip.json，1280×720）：AUTOSKIP/auto 只有一个 type=3 层 → bt_auto/on（auto土台 icon 0001，71f）；
    // AUTOSKIP/skip 同理 → bt_skip/on（多一层 skip回転/rotate icon 0008，31f 循环 ⇒ 快进时图标在转）。
    // 数据没给角标在屏幕上的落点（layout 只在 class 态），这里按「消息窗右上角外侧」落位：不压正文、不挡等待沙漏。
    @Volatile private var autoBadgeOn = false
    @Volatile private var skipBadgeOn = false
    private var badgeT0 = 0L
    /** 调试：--ei badges 1 = 强制 AUTO，2 = 强制 SKIP（截图/QA 用） */
    @Volatile var badgeForce = 0
    fun setAutoSkipBadges(auto: Boolean, skip: Boolean) {
        if (auto != autoBadgeOn || skip != skipBadgeOn) {
            autoBadgeOn = auto; skipBadgeOn = skip
            badgeT0 = android.os.SystemClock.uptimeMillis()
        }
    }
    private fun drawAutoSkipBadge() {
        val force = badgeForce
        val auto = force == 1 || (force == 0 && autoBadgeOn && !skipBadgeOn)
        val skip = force == 2 || (force == 0 && skipBadgeOn)
        if (!auto && !skip) return
        val doc = motion("pm_autoskip") ?: return
        if (!doc.hasObject("AUTOSKIP")) return
        // EX546（子代理 work/_skip_report.md）：PC **就用的是 AUTOSKIP/class**（override.nut:272 play("class",1)，
        // 只改参数 autoskip 0..2 / disp），落点由 class 自己的 type=2 容器 layout 决定：
        // layout [480,239] 以 1280×720 画布中心为基准 ⇒ 舞台锚点 (840,451.25)。
        // 我们以前只画 auto/skip 子态、再把包围盒硬拽到 (922,388) ⇒ 偏右 82、偏上 63。
        val now = android.os.SystemClock.uptimeMillis()
        if (badgeT0 == 0L) badgeT0 = now
        val t = ((now - badgeT0).toDouble() / 1000.0 * 60.0).toFloat()
        val params = mapOf<String, Float>("autoskip" to if (skip) 2f else 1f, "disp" to 0f)
        val parts = runCatching { doc.parts("AUTOSKIP", "class", t, params, emptyMap()) }.getOrNull() ?: return
        if (parts.isEmpty()) return
        val k = 0.75f
        drawMotionParts("pm_autoskip", parts, k, 0f, 1f)
    }
    private fun drawMsgWin() {
        // EX547：抓菜单底板的那一帧不画消息窗（PC 是 msgoff 播完再抓）
        if (menuSnapNoMsgWin) return
        val wt = winT()
        val winDy = (1f - wt) * 10f            // 从下往上浮 10px
        // EX423（用户：「对话框是动态的，有动态的圈在动」「右侧装饰反了」「颜色更暗」）：
        // 窗本体改回**数据驱动**——播 `pm_main` 的 `MSGWIN`（show 22f → normal），
        // 数据自带 `fx:1`（右端镜像）与正确的两层底板；静态 atlas（ui_meta.win）只在没数据时兜底。
        // 目前：数据驱动这条**默认不开**（窗的尺寸/锚点还没按引擎的 icon 尺寸规则对齐，会偏高偏大），
        // `--ei msgwin 1` 可以打开做 A/B 对比；对齐后改成默认。
        val md = if (msgWinMotion) motion("pm_main") else null   // 默认 true，`--ei msgwin 0` 退回 atlas
        val useMotion = md != null && md.hasObject("MSGWIN")
        if (useMotion) {
            val nowMs = android.os.SystemClock.uptimeMillis()
            // EX425（用户：「打开系统菜单时对话框应该关闭」）：菜单开着/正在关时，对话窗先播
            // `MSGWIN/hide`（11 帧 ≈183 ms）收起，收完这一帧起**不画**(含正文与等待标记)；
            // 菜单关完后由 `drawSysMenu` 清掉 `msgWinHideT0` 并重播 `show`。
            if (msgWinHideT0 != 0L) {
                val hl = md!!.stateLastTime("MSGWIN", "hide").let { if (it > 0f) it else 11f }
                // EX558（用户：「打开面板时对话框是收起后再打开系统菜单，那个关闭效果与 PC 不一样」）：
                // PC 是 `EnvMessage.msgoff(MSGFADETIME=500)`（envplayer.nut:2537 / override.nut:206）——
                // 收窗**被拉长到 500 ms**（hide 数据只有 11 帧 ≈183 ms，按 500 ms 播 = 0.37 倍速）。
                // 我们以前按原生 11 帧播，收得太快、看起来是"唰一下没了"。现在按 500 ms 归一。
                val he = ((nowMs - msgWinHideT0).toFloat() / 500f) * hl
                if (he >= hl) return
                // EX584（用户：「对话框消失时一瞬间整个环显示出来」）：hide 状态里也带着 ring1/ring2，
                // 以前整排直接画（没有 normal 分支的遮罩/压暗处理）⇒ 收窗那几帧会闪出**完整的环**。
                // 收窗过程不画环（环属于窗的装饰，随窗一起消失）。
                val hideParts = md.parts("MSGWIN", "hide", he, emptyMap(), emptyMap())
                    .filter { it.label != "ring1" && it.label != "ring2" }
                drawMotionParts("pm_main", hideParts, 1f, 0f, 1f)
                return
            }
            val showLen = md!!.stateLastTime("MSGWIN", "show")
            // 连续对话时 `winStart = 0`（窗一直在）⇒ 以前 `el` 会变成 1e11 量级的 Float，尾数只有 24 位，
            // 逐帧几乎不动、偶尔跳一大截（环就是那样「一卡一卡」）。这里只在真的在播 show 时才用 el。
            // EX438（用户：「对话框时不时消失」）：`winStart == 0` 表示**窗一直在**（连续对话），
            // 此时以前给 `el = 0` ⇒ `st` 被判成 `show` 且 `t = 0`（show 的第 0 帧是透明/缩小的），
            // 于是每帧都画"刚出现的样子"，窗口就一闪一闪/干脆看不见，日志里正是 `msgwin show t=0` 刷屏。
            // 正确做法：`winStart == 0` 时直接当 `normal`（用一个大于 showLen 的值让它走 else 分支）。
            val el = if (winStart == 0L) Float.MAX_VALUE else framesSince(winStart)
            val st = if (showLen > 0f && el < showLen) "show" else "normal"
            val t = if (st == "show") el else 0f
            val parts = ArrayList<MotionDoc.Part>(32)
            val baseParts = md.parts("MSGWIN", st, t, emptyMap(), emptyMap())
            // EX423：`normal` 自带的两个装饰环（ring1@251,433 / ring2@439,588，opa=0.5）**就是**原版窗上的环。
            // 不再另外叠一份（那会“多出一个环”），而是**就地把它们的角度按 `mes_ring1/2` 的周期转起来**：
            //   mes_ring1 = 696 帧转一圈、mes_ring2 = 601 帧转一圈（数据里帧上就是 angle 0→180→360）。
            val ring1Len = md.stateLastTime("MSGWIN", "mes_ring1").let { if (it > 0f) it else 696f }
            val ring2Len = md.stateLastTime("MSGWIN", "mes_ring2").let { if (it > 0f) it else 601f }
            // EX425：环的时钟**单独算**。原来用 `el`（winStart 起算的帧数），而连续对话时 `winStart=0`
            // ⇒ `el` 是「开机毫秒/1000*60」≈1e11 的 Float，24 位尾数 ⇒ 一帧根本不变、偶尔跳一大截，
            // 视觉上就是「圈转的一卡一卡的」。改：`msgRingT0` 毫秒差在 **Double** 里换算帧号，再取模。
            val ringT0 = if (msgRingT0 == 0L) { msgRingT0 = nowMs; nowMs } else msgRingT0
            val ringEl = (nowMs - ringT0).toDouble() / 1000.0 * 60.0
            // EX428（用户：「是只在窗内显示，需要遮罩裁剪」）：**不再用矩形 scissor**。
            // 做法：把两条环从窗部件里**摘出来**，等窗面板画完之后，用「窗面板自己的 alpha」当遮罩再画一遍 ——
            // 环只会出现在面板不透明的像素上，边缘跟着面板的柔和边走，不会再有"被矩形切断"的直线。
            // （`--ei ringclip 0` 关掉遮罩，退回"环直接画在窗上、不遮"的对照；`--ei msgwinrings 0` 干脆不画环。）
            val ringParts = java.util.ArrayList<MotionDoc.Part>(2)
            if (msgWinRings) {
                // EX439（用户：「有一个圈转反了」）：角度必须用**数据自己的关键帧**，不能自己按 0→360 匀速生成。
                // 数据（pm_main MSGWIN）：
                //   mes_ring1：t=0 角 0 / t=348 角 180 / t=695 角 360   ← 正向、均匀
                //   mes_ring2：t=0 角 0 / t=150 角 270 / t=300 180 / t=450 90 / t=600 0   ← 反向（越转越小）
                // 之前两条都用 (el%len)/len*360 ⇒ ring2 的方向就反了。
                val a1t = ((ringEl % ring1Len).toFloat()).coerceAtLeast(0f)
                val a2t = ((ringEl % ring2Len).toFloat()).coerceAtLeast(0f)
                val ang1 = md!!.parts("MSGWIN", "mes_ring1", a1t, emptyMap(), emptyMap())
                    .firstOrNull { it.label == "ring1" }?.angle
                val ang2 = md.parts("MSGWIN", "mes_ring2", a2t, emptyMap(), emptyMap())
                    .firstOrNull { it.label == "ring2" }?.angle
                for (p in baseParts) {
                    when (p.label) {
                        "ring1" -> { if (ang1 != null) p.angle = ang1; ringParts.add(p) }
                        "ring2" -> { if (ang2 != null) p.angle = ang2; ringParts.add(p) }
                    }
                }
                if (msgWinDbgLeft > 0) AppLog.i("Plamemo", "ring ang t1=" + a1t.toInt() + " a1=" + (ang1 ?: -1f) +
                    " t2=" + a2t.toInt() + " a2=" + (ang2 ?: -1f))
            }
            if (msgWinDbgLeft > 0) {
                AppLog.i("Plamemo", "msgwin " + st + " t=" + t.toInt() + " n=" + baseParts.size + " :: " +
                    baseParts.joinToString(" | ") { it.label + "/" + it.icon + "@" + it.cx.toInt() + "," + it.cy.toInt() +
                    " " + it.sx.toInt() + "x" + it.sy.toInt() + " a=" + it.opa +
                    (if (it.angle != 0f) " ang=" + String.format("%.1f", it.angle) else "") })
            }
            // EX438（用户：「圈颜色不对」）：环必须**按数据顺序就地画**（meswin → ring1 → ring2 → テキストwin → …）。
            // 以前把两条环从序列里摘出来、等整窗画完再补在最上层 ⇒ 环"浮"在文字面板之上，
            // 既没有被 テキストwin 压暗的关系，也和背景（金柱）叠成一条发黄的高光 —— 观感自然不对。
            // 现在：遇到环就先 flush 前面的部件、单独带遮罩画环、再继续后面的部件。
            // EX423：用户说的"动态的圈"是 `MSGWIN` 自己的两个长循环状态（mes_ring1 696 帧 / mes_ring2 601 帧）。
            // 引擎在消息窗加载时把它们叠在窗上跑；这里按各自的 lastTime 取模当循环时钟。
            // EX423（用户实机反馈：「屏幕中间还多出来一个环」）：这两个 `mes_ring` 状态**不该无条件叠在屏幕中心**。
            // 之前的做法把它俩以 (480,272) 为中心画上去 ⇒ 屏幕正中多出一个环，而且角度没有真正驱动（两帧 diff=0）。
            // 先默认**不画**（保持窗口本体干净）；真正的挂载点要从引擎 `meswinload` 那条路径找（大概率贴在窗框上、
            // 或只在加载/切换消息窗的那几帧出现）。`--ei msgwinrings 1` 可以重新打开做取证。
            // EX423：环形动画改为「就地旋转 normal 自带的 ring1/ring2」（见上方），这里不再额外叠加/另画。
            // EX438b（用户：「这个环感觉是偏黑的」）：环要**在面板之上**、且按**加法**画才是原版的浅色发光环。
            // 之前试过"就地画（夹在面板与正文之间）"，结果环被正文面板压成近黑 —— 撤回。
            // EX485（子代理报告 work/_ring_report.md）：环是 `meswin` 的**子层**，绘制顺序必须
            // meswin → ring1/ring2 → テキストwin（= priority 0..13），以前"摘出来最后补画"是错的：
            // 环没被正文面板压回去 ⇒ 要么发白、要么过黑，怎么调混合都不对。
            val meswinParts = ArrayList<MotionDoc.Part>(2)
            val restParts = ArrayList<MotionDoc.Part>(baseParts.size)
            for (p in baseParts) when (p.label) {
                "meswin" -> meswinParts.add(p)
                "ring1", "ring2" -> {}                 // 环单独一趟（要开模板）
                else -> restParts.add(p)
            }
            if (meswinParts.isNotEmpty()) drawMotionParts("pm_main", meswinParts, 1f, winDy, wt)
            // EX486（子代理二轮定量：这张 PC 图上两条环的可见贡献 <=2/255，alpha_eff<=0.034 =>
            // 原版根本没把它们画出来；0.5/1.0 两种继承假设都与像素差 15-30 倍）。
            // 所以默认不画环，管线保留在开关后面：--ei ringring 1 打开。
            if (msgWinRings && ringParts.isNotEmpty())
                drawMsgRings(ringParts, winDy, wt * ringLight, meswinParts)
            drawMotionParts("pm_main", restParts, 1f, winDy, wt)
            // EX424：等待三角（`MSGWIN/key_wait`）挪到**正文画完之后**再画 —— 它的位置要跟着
            // 当前已显示文字的末尾走（PC `updateWaitState()`：`setCoord(msgAreaLeft + render.getRenderCurX(), …)`），
            // 而文字度量在下面才算得出，所以改在函数末尾调 `drawMsgWait()`。
        } else {
            drawParts(ui.optJSONArray("win"), winDy, wt)
        }
        val mc = ui.optInt("msgColor", -131844)
        val nc = ui.optInt("nmColor", -9542556)
        val mb = ui.optJSONObject("msg")
        val nb = ui.optJSONObject("nm")
        val lineH = ui.optInt("msgLineH", 36).toFloat()
        val bx = mb?.optDouble("x", 120.0)?.toFloat() ?: 120f
        val by = mb?.optDouble("y", 430.0)?.toFloat() ?: 430f
        val bw = mb?.optDouble("w", 720.0)?.toFloat() ?: 720f
        val bh = mb?.optDouble("h", 96.0)?.toFloat() ?: 96f
        val mr = ((mc shr 16) and 0xFF) / 255f
        val mg = ((mc shr 8) and 0xFF) / 255f
        val mbl = (mc and 0xFF) / 255f

        // 名字：底板按【名字字数】选档（normal3…normal11，都是 9 档），
        // 垂直居中：nby + max(0, (框高 − 字号)/2)，再叠 LEAD=1（编辑器同口径）。
        if (speaker.isNotEmpty()) {
            val nt = winT(83)                   // show 第 5 帧（83ms）才出现名字板
            val nDy = (1f - nt) * 10f
            val tier = speaker.codePointCount(0, speaker.length).coerceIn(3, 11)
            drawParts(ui.optJSONObject("tiers")?.optJSONArray(tier.toString()), nDy, nt)
            if (nb != null) {
                val nx = nb.optDouble("x", 66.0).toFloat()
                val ny = nb.optDouble("y", 394.0).toFloat()
                val nh = nb.optDouble("h", 16.0).toFloat()
                drawTextRun(
                    fontCodes16, "textfont16", speaker, nx,
                    ny + maxOf(0f, (nh - nameSize) / 2f) + 1f + nDy,
                    ((nc shr 16) and 0xFF) / 255f, ((nc shr 8) and 0xFF) / 255f, (nc and 0xFF) / 255f
                )
            }
        }

        val shown = if (revealAll || msPerChar <= 0L) body else {
            // F1-6：换行符不计入打字时长（PC 的 \n 走 currentWait、不占字）。
            // 取前 n 个「非换行」字符，换行免费、立即显示（与 revealed() 的 body.count{it!='\n'} 同口径）。
            val n = ((android.os.SystemClock.uptimeMillis() - revealStart) / msPerChar).toInt().coerceAtLeast(0)
            buildString {
                var seen = 0
                for (ch in body) {
                    if (ch == '\n') { append(ch); continue }
                    if (seen >= n) break
                    append(ch); seen++
                }
            }
        }
        // 断行与实画必须用同一套字距（width 字段，见编辑器 fontAdvOf）。
        // EX580（PC TEXT_IGNORE={over=true}）：行数上限按「最后一行顶+字高 ≤ 框高」算：
        //   96 高 / 36 行高 / 24 字 ⇒ (96-24)/36+1 = 3 行（旧 floor 只画 2 行，丢了第 3 行）。
        val autoLines = maxOf(1, ((bh - bodySize) / lineH).toInt() + 1)
        val maxLines = if (textMaxLines > 0) textMaxLines else autoLines
        val firstIndent = if (indentFirstLine) advOf(fontCodes, "あ") else 0f
        val lines = wrapText(fontCodes, shown, bw, firstIndent)
        for ((idx, ln) in lines.withIndex()) {
            if (idx >= maxLines) break
            val dx0 = if (idx == 0) firstIndent else 0f
            drawTextRun(fontCodes, "textfont24", ln, bx + dx0, by + 1f + idx * lineH + winDy, mr, mg, mbl)
        }
        // EX424：等待三角贴在最后一行文字的右端（见 drawMsgWait 注释）
        drawMsgWait(if (msgWinMotion) motion("pm_main") else null, lines, bx, by, lineH, maxLines, winDy, wt)
        if (msgWinDbgLeft > 0) msgWinDbgLeft--      // EX424：逐帧日志只在 `--ei msgdbg N` 时打 N 帧
    }

    /** EX428：消息窗面板的 alpha 遮罩（960×544，烘一次）：把 `tex/0015` 按窗的位置画进一张空图。 */
    private var msgMaskTex = 0
    /** EX481：对话框的包围矩形（舞台坐标），环按它做矩形裁剪 */
    private var msgWinRect: FloatArray? = null
    /** EX483：窗口部件缓存（写 stencil 用），首次取 MSGWIN/normal 的非环部件 */
    private var msgWinMaskParts: List<MotionDoc.Part> = emptyList()
    /**
     * EX478（用户："环只在对话框内展示，对话框外不展示，且对话框的素材不是完整的矩形"）：
     * 遮罩不能再只烘 @@tex/0015@@（那只是窗的**外框**，中间是透明的 ⇒ 环被切成两半，就是之前"环本身被切了"）。
     * 现在把 @@MSGWIN/normal@@ 的**全部非环部件**（meswin + テキストwin + fuchi …）按同一套几何烘进一张 960×544，
     * 取并集的 alpha 当遮罩 —— 这样遮罩形状 = 玩家看到的对话框形状。
     * 烘完把 alpha 归一化（a→min(255, a×2.5)），因为面板本身 opa=0.5，不归一化会把环压暗一半。
     */
    private fun msgWinMaskTex(): Int {
        if (msgMaskTex != 0) return msgMaskTex
        val out = try {
            val b = android.graphics.Bitmap.createBitmap(960, 544, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b)
            val doc = motion("pm_main") ?: return 0
            val parts = doc.parts("MSGWIN", "normal", 0f, emptyMap(), emptyMap())
                .filter { it.label != "ring1" && it.label != "ring2" }
            if (parts.isEmpty()) return 0
            // EX484：数据里**只有 meswin 带 stencilType=1**（环自己的 stencilType=0），
            // 所以写模板只该用 meswin 这一层（= 窗框的矩形），
            // 而不是 fuchi/triangle/key_wait 的并集 —— 那会把裁剪区撑大、边缘对不上。
            msgWinMaskParts = parts.filter { it.label == "meswin" }.ifEmpty { parts }
            drawMotionPartsCanvas(c, "pm_main", parts, 1f, 0f, 1f)
            // alpha 归一化：面板半透明（0.5）不该让环也跟着半暗
            val px = IntArray(960 * 544)
            b.getPixels(px, 0, 960, 0, 0, 960, 544)
            for (i in px.indices) {
                val a = (px[i] ushr 24) and 0xFF
                if (a == 0) continue
                val na = if (a >= 102) 255 else (a * 5).coerceAtMost(255)
                px[i] = (na shl 24) or 0x00FFFFFF
            }
            b.setPixels(px, 0, 960, 0, 0, 960, 544)
            // EX481（用户："在窗内被裁，整片盖住会挡住画面"）：除了 alpha 遮罩，还算出窗的**包围矩形**，
            // 环再叠一层矩形裁剪 —— 这样环只出现在对话框范围内，边界就是对话框自己的边。
            var x0 = 960; var y0 = 544; var x1 = 0; var y1 = 0
            for (y in 0 until 544) for (x in 0 until 960) {
                if (((px[y * 960 + x] ushr 24) and 0xFF) > 8) {
                    if (x < x0) x0 = x; if (x > x1) x1 = x
                    if (y < y0) y0 = y; if (y > y1) y1 = y
                }
            }
            if (x1 > x0 && y1 > y0) {
                msgWinRect = floatArrayOf(x0.toFloat(), y0.toFloat(), (x1 - x0 + 1).toFloat(), (y1 - y0 + 1).toFloat())
                AppLog.i("Plamemo", "msgmask rect=" + x0 + "," + y0 + " " + (x1 - x0 + 1) + "x" + (y1 - y0 + 1))
            }
            b
        } catch (e: Throwable) { AppLog.w("Plamemo", "msgmask bake fail: " + e); return 0 }
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, out, 0)
        val pa = android.graphics.Color.alpha(out.getPixel(480, 478))
        val pa2 = android.graphics.Color.alpha(out.getPixel(480, 300))
        out.recycle()
        msgMaskTex = id[0]
        AppLog.i("Plamemo", "msgmask bake 960x544 (union of dialog parts) a(480,478)=" + pa +
            " a(480,300)=" + pa2 + " uMaskMulLoc=" + uMaskMul + " uMaskLoc=" + uMask)
        return msgMaskTex
    }

    /**
     * EX428（用户：「是只在窗内显示，需要遮罩裁剪」）：**带遮罩**画两条装饰环。
     * 遮罩图就是窗面板自己的 alpha 烘出来的 A 通道 —— 环只出现在面板不透明的像素上，
     * 边缘跟着面板的柔和渐变，不会像 scissor 那样出现一条直线。
     * `--ei ringclip 0` 关掉遮罩（退回"直接画在窗上"的对照）。
     */
    private fun drawMsgRings(rings: List<MotionDoc.Part>, dyOff: Float, alpha: Float,
                             meswinParts: List<MotionDoc.Part> = emptyList()) {
        // 兜底：**再叠一层窗框 scissor**（硬边界），这样即使遮罩采样出意外，环也不可能画到窗外；
        // 窗框边缘处面板 alpha≈0，遮罩已经让环先淡掉，所以 scissor 那条线看不见。
        // EX451（用户："装饰环现在断口，应该是完整的一个环"）：以前这里**同时**上了两道裁剪 ——
        // 硬 scissor 到窗框矩形 + 用窗面板 alpha 当遮罩 ⇒ 两个环只剩落在窗内的那几段弧，看着就是"断口"。
        // 关掉裁剪（默认 msgWinClip=false）后就是完整的一圈，靠 bm=21 的混合和 ringLight 调暗度。
        // EX452（用户："我说的转一圈是完整的，之前转一圈会发现缺口，只加遮罩，只用窗面板作遮罩"）：
        // 硬 scissor 是那个"缺口"的来源 —— 环转到矩形边界就被切一刀。
        // 现在**只保留窗面板 alpha 遮罩**（软边），不再给任何矩形裁剪。
        // EX453（用户："环本身被切了，形状不对了"）：**窗面板 alpha 遮罩也会切环** ——
        // PC 参照图（_shots/ex423/ring9_cmp.png 上半）里两个刻度环**整片盖在场景上、伸到窗外**，
        // 说明原版根本不做窗内裁剪；被切掉的形状就是遮罩造的。
        // 所以这里遮罩与矩形 clip 一律不用，只按数据顺序（meswin → ring1 → ring2 → テキストwin）之后整片画。
        // EX478：遮罩图 = 对话框全部部件并集（msgWinMaskTex 烘一次），默认开；
        // --ei ringclip 0 时 msgWinClip=false → 退回"整片画"的对照。
        if (!msgWinClip) { drawMotionParts("pm_main", rings, 1f, dyOff, alpha); return }
        // 用调用方给的 meswin 部件写模板（EX485：它们刚按顺序画过，这里只再画一遍到模板）
        // EX483（用户："用 stencil 做"）：**模板缓冲**裁剪，替掉 alpha 遮罩。
        // 步骤：①清模板 ②关颜色写、用窗口部件写模板=1 ③开颜色写、GL_EQUAL 下画环 ④关 stencil。
        // stencil 是二值的 ⇒ 环在内完整、在外完全不画，不会被"啃掉一块"。
        // 首次从数据里取窗口部件（msgWinMaskTex 顺带把它们缓存进 msgWinMaskParts）
        val parts = if (meswinParts.isNotEmpty()) meswinParts else {
            if (msgWinMaskParts.isEmpty()) msgWinMaskTex()
            msgWinMaskParts
        }
        if (parts.isEmpty()) { drawMotionParts("pm_main", rings, 1f, dyOff, alpha); return }
        GLES20.glEnable(GLES20.GL_STENCIL_TEST)
        GLES20.glStencilMask(0xFF)
        GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
        GLES20.glColorMask(false, false, false, false)
        GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
        GLES20.glDisable(GLES20.GL_BLEND)
        // EX485：只把 alpha>64/255 的像素写进模板（= 0015 的**逐像素剪影**，不是整个矩形）
        forceCut = 1f
        drawMotionParts("pm_main", parts, 1f, dyOff, 1f)
        forceCut = 0f
        GLES20.glColorMask(true, true, true, true)
        GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 0xFF)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_KEEP)
        drawMotionParts("pm_main", rings, 1f, dyOff, alpha)
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        GLES20.glStencilMask(0xFF)
    }

    /**
     * EX424：消息窗的「等待输入」标记（`MSGWIN/key_wait`，70 帧一圈）。
     * 数据实况：t=0..30 是沙漏（icon 0008，t=30 翻面 angle 179），t=31/35/39/43/47/51/55 依次换成
     * 0002..0007 再回 0008 —— 是**同一个标记在逐格变形**（每帧只有 1 个部件），不是 7 颗刻度一起亮。
     *
     * 以前两个问题叠在一起，实机永远看不见它：
     * ① **位置**：数据里 `normal` 的 `key_wait` 实例落在 (852,557)，而舞台只有 960×544 ⇒ 整块在屏外；
     *    原版是**运行时**把它挪到"当前文字的绘制位置"（`override.nut:14591 updateWaitState()` /
     *    `onMotionStop()` 里的 `setCoord(msgAreaLeft + render.getRenderCurX(), msgAreaTop + render.getRenderCurY())`）。
     * ② **时机**：以前判 `revealAll` —— 那个只有"点一下"才置真，自然打完字永远不会出。
     *    现在判 `revealed()`（打字机走完或用户点过），与 PC 的 `currentWait` 同口径。
     */
    /**
     * EX441：等待标记锚点的**局部偏移**（舞台 px）。
     * `MSGWIN/normal` 的 `key_wait` 实例层 coord = [360,272]，被 PC 的 `setCoord` 换成笔位之后，
     * 它嵌套的 `MSGWIN/waiton` 的 `wait` 层仍带 **[12,13]** 的局部位移
     * （pm_main.json → `object.MSGWIN.motion.waiton.layer[0].frameList[1].content.coord`）。
     * 我们直接采样 `key_wait` 状态时这层被跳过 ⇒ 必须在这里补上；13 px 的作用是把沙漏
     * 从"行的上沿"压回"行内"。
     */
    private val WAIT_OFF_X = 12f
    private val WAIT_OFF_Y = 13f

    private fun drawMsgWait(md: MotionDoc?, lines: List<String>, bx: Float, by: Float, lineH: Float,
                            maxLines: Int, winDy: Float, alpha: Float) {
        val d = md ?: return
        if (body.isEmpty() || !revealed() || !d.hasObject("MSGWIN")) return
        val wl = d.stateLastTime("MSGWIN", "key_wait").let { if (it > 0f) it else 70f }
        val now = android.os.SystemClock.uptimeMillis()
        // EX441：相位基准 = **窗出现那一刻**（waitEpoch），20 行里的 setLine 只在新窗时写它。
        // 这里不再"每句清零"，也不再在不可见时清零 —— 灯灭灯亮不该把动画拨回第 0 帧。
        if (waitEpoch == 0L) waitEpoch = now
        val wf = (framesSince(waitEpoch)) % wl
        val parts = d.parts("MSGWIN", "key_wait", wf, emptyMap(), emptyMap())
        if (msgWinDbgLeft > 0) AppLog.i("Plamemo", "msgwait wf=" + wf.toInt() + " n=" + parts.size +
            " :: " + parts.joinToString(" | ") { it.label + "/" + it.icon + "@" + it.cx.toInt() + "," + it.cy.toInt() +
                " " + it.sx + "x" + it.sy + " a=" + it.opa +
                " ang=" + String.format("%.1f", it.angle) })
        if (parts.isEmpty()) return
        val li = (lines.size - 1).coerceIn(0, maxLines - 1)
        // 笔位 = 消息区左上 + 最后一行已画宽度（与 `drawTextRun` 的 `pen` 同口径）
        val caretX = bx + textWidth(fontCodes, lines.getOrElse(li) { "" })
        val caretY = by + li * lineH
        // ⚠ part 的 cx/cy 已经是**绝对舞台坐标**（`parts()` 采样时加了 w/2、h/2）——
        // 这个状态自己的锚点就在 (480,272)，所以位移量 = 目标笔位 − (480,272)。
        // （EX423 那版直接 += 852,557 正是这个错误的第二层：绝对的 852 又加了一次中心 480 = 1332，早出屏了。）
        // EX440（按引擎源码 override.nut:14608 / 14670）：
        //   _mot.setCoord(msgAreaLeft + _render.getRenderCurX(), msgAreaTop + _render.getRenderCurY());
        // 即**严格等于笔位**，没有任何 +10 / 0.42 行高的经验偏移（那两处是之前为了"看起来对"加的）。
        // ⚠ EX441（用户："沙漏位置不对"）：**锚点不是笔位本身**。PC 的 `_mot.setCoord(...)` 作用在
        // `normal` 里那个名叫 `key_wait` 的**实例层**上（它的 coord 是 [360,272]），而这一层嵌套的是
        // `MSGWIN/waiton`，`waiton` 自己的 `wait` 层 coord = **[12,13]**（pm_main.json：
        // `MSGWIN.motion.waiton.layer[0].frameList[1].content.coord`）。
        // ⇒ 标记的真正锚点 = 笔位 + **(12,13)**。我们以前直接采样 `key_wait` 状态（跳过了 waiton 这层），
        // 少的正是这 12/13 px：画面上表现为"沙漏浮在文字左上、压到上一行"。
        val dx = caretX - 480f + WAIT_OFF_X
        val dy = caretY - 272f + WAIT_OFF_Y
        for (p in parts) { p.cx += dx; p.cy += dy }
        drawMotionParts("pm_main", parts, 1f, winDy, alpha)
    }

    /** 一串字的总前进宽度（口径同 `wrapText` / `drawTextRun`：`width` 优先，缺则 `w`） */
    private fun textWidth(codes: Map<String, IntArray>, s: String): Float {
        var w = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            if (codes[key] == null && isBlank(key)) { w += bodySize / 2f; continue }
            w += advOf(codes, key)
        }
        return w
    }

    /** 不可见字符：不画、不走位（编辑器 fontInvis；BOM / 零宽 / 双向控制符 / C1 / 控制字符） */
    private fun invisible(ch: Char): Boolean {
        val c = ch.code
        return c == 0xFEFF || (c in 0x200B..0x200D) || c == 0x2060 || c == 0x00AD ||
            (c < 0x20 && c != 0x0A) || (c in 0xFFF0..0xFFFF) || (c in 0x7F..0x9F) ||
            c == 0x200E || c == 0x200F || (c in 0x202A..0x202E) || c == 0x180E
    }

    private fun isBlank(ch: String): Boolean =
        ch == " " || ch == "\t" || ch == "\u00A0" || ch == "\u3000"

    /** 字距：取 width 字段（不是 w —— 见 docs/现状总览 §三 字距定案），缺字段时 width→w→字号 */
    private fun advOf(codes: Map<String, IntArray>, key: String): Float {
        val g = codes[key] ?: return bodySize.toFloat()
        val adv = g[4]
        if (adv > 0) return adv.toFloat()
        val w = g[2]
        if (w > 0) return w.toFloat()
        return bodySize.toFloat()
    }

    private fun wrapText(codes: Map<String, IntArray>, s: String, maxW: Float, firstIndent: Float = 0f): List<String> {
        val out = ArrayList<String>()
        var cur = StringBuilder()
        var w = 0f
        var first = true
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key == "\n") { out.add(cur.toString()); cur = StringBuilder(); w = 0f; first = false; continue }
            if (key.length == 1 && invisible(key[0])) continue
            val a = advOf(codes, key)
            val limit = if (first) maxW - firstIndent else maxW
            if (w > 0f && w + a > limit) {
                if (kinsokuOn && key.length == 1 && isHeadForbidden(key[0]) && cur.length > 1) {
                    // 行頭禁則（追い出し）：把本行末字移到下一行，标点就不会落在行首
                    val last = cur.last()
                    cur.deleteCharAt(cur.length - 1)
                    out.add(cur.toString())
                    cur = StringBuilder(); cur.append(last); w = advOf(codes, last.toString())
                } else if (kinsokuOn && cur.isNotEmpty() && isTailForbidden(cur.last())) {
                    // 行末禁则：开括号不留在行末，一起挪到下一行
                    val last = cur.last()
                    cur.deleteCharAt(cur.length - 1)
                    out.add(cur.toString())
                    cur = StringBuilder(); cur.append(last); w = advOf(codes, last.toString())
                } else {
                    out.add(cur.toString()); cur = StringBuilder(); w = 0f
                }
                first = false
            }
            cur.append(key); w += a
        }
        out.add(cur.toString())
        return out
    }

    /**
     * 画一串字：每字把【整格】(x,y,w,h) 画到 pen，pen += width。
     * ⚠ 不叠加 a：编辑器里那条「pen + a」路径已被实机 A/B 否掉（ADV_USE_A = false），
     *   而原来的 Android 版恰恰用的是 pen + bearing(=a) ⇒ 每个字整体左偏 2px。
     */
    /** 字形顶部的额外高度（舞台 px，EX376）。默认 1（≈2 设备 px）；`--ei gtpad N` 可现场调。 */
    @Volatile private var glyphTopPad = 0f
    fun setGlyphTopPad(v: Float) { glyphTopPad = v.coerceIn(0f, 6f) }

    // ===== EX580（R5）：文本 flag / 排版开关 =====
    /** 行数上限（0 = 自动：按「最后一行顶+字高 ≤ 框高」算，不再 floor(bh/lineH)） */
    @Volatile private var textMaxLines = 0
    /** 行首/行末禁则（PC basicrender.nut:3-15 恒定开启；实现用「追い出し」，待 PC 帧验证） */
    @Volatile private var kinsokuOn = true
    /** 首行缩进（PC 的 text.flag bit128=1 传 indent=1；几何待 PC 截图确认，默认关） */
    @Volatile private var indentFirstLine = false
    fun setTextLayout(maxLines: Int, kinsoku: Boolean, indent: Boolean) {
        textMaxLines = maxLines.coerceIn(0, 8)
        kinsokuOn = kinsoku
        indentFirstLine = indent
    }
    /** 行首禁则（不能出现在行首）——取自 basicrender.nut 的 68 字集合（常用子集，足够覆盖本作文本） */
    private val kinsokuHead = "、。，．,.：:；;！!？?）)]｝}」』】〕〉》〗〙〛ー～・…‥ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ゛゜ゝゞ々’”）"
    /** 行末禁则（不能出现在行末）——开括号/引号 */
    private val kinsokuTail = "（([｛{「『【〔〈《〖〘〚‘“"
    private fun isHeadForbidden(c: Char): Boolean = kinsokuHead.indexOf(c) >= 0
    private fun isTailForbidden(c: Char): Boolean = kinsokuTail.indexOf(c) >= 0

    private fun drawTextRun(
        codes: Map<String, IntArray>, fontName: String, s: String, x0: Float, yTop: Float,
        r: Float, g: Float, b: Float, a: Float = 1f, scale: Float = 1f
    ) {
        var pen = x0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            var gl = codes[key]
            if (gl == null) {
                if (isBlank(key)) { pen += bodySize / 2f; continue }
                gl = codes["？"] ?: codes["?"]        // 缺字回退（与编辑器一致）
            }
            if (gl == null) { pen += bodySize; continue }
            val gx = gl[0].toFloat(); val gy = gl[1].toFloat()
            val gw = gl[2].toFloat(); val gh = gl[3].toFloat()
            val adv = if (gl[4] > 0) gl[4].toFloat() else gw
            val page = if (gl.size > 7) gl[7] else 0
            // EX342（用户："empty 这五个字母甚至不一样高"）：字体表第 6 个字段是**该字形的 ink 偏移**
            //（'e'/'m'/'t' = -1、'p'/'y' = -4；12px 表里是 0 与 -2）——就是基线对齐用的。以前我们
            // 每个字都从 yTop 开始画（顶端对齐）⇒ 带降部的 p/y 和 e/m/t 不在一条基线上。
            val dyG: Float = if (gl.size > 5) (-gl[5]).toFloat() else 0f
            val tex = fontTex(fontName, page)
            // EX344（用户："所有字下面都有灰线，像没裁干净"）：字形矩形是**紧贴**的 —— 实测 textfont16 里
            // `e` = (743,0,10,16)，而 y=16 这一行就是**下一排字形**的墨（alpha 114）。GL_LINEAR 在矩形
            // 下边缘会采到半像素 ⇒ 每个字脚下一道灰线。和 motion 图标一样，源矩形**内缩半个纹素**。
            // EX345：只削下边缘半个纹素（灰线来自下一排字形）。
            // EX348（用户："文字上面还是有点被裁的痕迹，加一个像素看看"）：源矩形**向上多取 1 px**、
            // 目标四边形也**加高 1 px**（所以字不是被拉伸，而是把顶部那一行也算进来）。gy=0 时夹到 0。
            // EX350（用户："还是有，看第一页第 4 个"）：整格 `(gx,gy,gw,gh)` 时，四边形**最后一行**的
            // 片段落在 `v=(gy+gh)/H` 这个边上，NEAREST 取整就落到 **下一格的第一行**（那一格是别的字形的顶部笔画）
            // ⇒ 字下面出现一排短横/点。改成 UV **四周各内缩半个纹素**（`+0.5 / -1`）：每行片段都落在本格格心，
            // 顶行仍然是本格第一行（不被裁），底行也不会跨到下一格。
            // EX351（用户："文字上面被裁了一点"）：UV 内缩半纹素后顶行只覆盖了半个像素 ⇒ 顶笔画看着被削。
            // 目标四边形**向上撑 1 个设备像素**（y-0.5、h+1），采样范围不变（不会拉进上一行），顶行完整。
            // EX354（用户："把之前加的去掉，源采样加一个像素"）：
            // 目标四边形恢复原样（不再往上摊），改成**源矩形向上多取 1 个像素**：
            //   · 采样 y 从 `gy-1` 开始（上边再加半纹素避免混色）到 `gy+gh-1` 结束（下边仍不跨格）；
            //   · 目标从 `yTop-1` 开始、高 `gh+1`，与新采样一一对应（不是拉伸）。
            // gy=0 时没有上一行可取，退回到 `gy+0.5 / gh-1`（不跨格）。
            // EX355（用户："采样完再裁掉方格最下面一行像素"）：
            //   · 采样行 = `[gy-1 .. gy+gh-2]` —— 上边多 1 行（补顶部淡笔画），**下边正好丢掉方格最后一行**，
            //     所以不会跨到下一格，字下面不会再有横线；
            //   · 上下各留半个纹素余量（`+0.5 / -1`）避免 LINEAR 采到隔壁；
            //   · 目标高度仍是 `gh*scale`（与新采样行数一致地铺满，不用额外拉伸）。
            // EX361：数字（'0'..'9'、'e'/'m' 等拉丁）在字体图集里**全在最上一排（gy=0）**，
            // 上面没有行可采，于是走下面 gy<1 那一支（目标四边形向上补半个纹素，见该分支注释）。
            if (tex != null) {
                if (gy >= 1f) {
                    // EX355 口径（本轮不动）：采样行 [gy-1 .. gy+gh-2] —— 上边多 1 行、下边丢格子最后一行。
                    drawGlyph(tex, gx + 0.5f, gy - 0.5f, gw - 1f, gh - 1f, pen, yTop + dyG * scale - 1f,
                        gw * scale, gh * scale, r, g, b, a)
                } else {
                    // EX375（用户复验："2.还是有明显的裁的痕迹"）：gy=0（图集最上一排，数字/拉丁都在这排）
                    // 上面没有行可采，而采样窗从**行了中心** v=0.5 起 ⇒ 顶行只画了一半，看起来就是硬切一刀。
                    // EX361 那次只是把目标四边形向上撑了半个纹素（内容没多，等于轻微拉伸），所以仍被削。
                    // 正解：v 从 **0**（第 0 行的上边缘）起，下边仍停在 gh-1.5（不跨到下一格）；
                    // 目标高度保持 gh*scale（与 EX355 同口径，约 4% 纵向摊薄，肉眼不可见）。
                    // 左/右仍半纹素内缩 ⇒ 三面不变。
                    // EX376（用户："日期行，恐怕还要再往上一点"）：在 EX375（v 从 0 起）的基础上，
                    // 再把目标四边形**向上多给 `glyphTopPad` 个舞台 px**（底边不动）—— 顶行能多占到一点高度，
                    // 观感上不再像被横切一刀。默认 1 舞台 px（≈2 设备 px），可用 `--ei gtpad N` 现场调。
                    // EX377（用户定案："多采上面一行"）：gy=0 上方没有像素，用 CLAMP_TO_EDGE 把**第 0 行复制半行**上来：
                    // 源窗 v 从 -0.5 起、下边仍 gh-1.5 ⇒ 11 纹素；目标高度仍 gh*scale（1 纹素 = 12/11*scale，与 EX355 同口径）。
                    // 四边形整体上移半纹素，让"第 0 行上边缘"仍落在原来的 yTop 上 ⇒ 基线不变，只是上方多出半行。
                    // 下面几行一行没动；左/右仍半纹素内缩。`glyphTopPad` 保留为 0（不再拉伸）。
                    val sy2 = -0.5f
                    val sh2 = gy + gh - 1.0f
                    drawGlyph(tex, gx + 0.5f, sy2, gw - 1f, sh2, pen,
                        yTop + dyG * scale - 0.5f * scale - glyphTopPad,
                        gw * scale, gh * scale + glyphTopPad, r, g, b, a)
                }
            }
            pen += adv * scale
        }
    }

    /** 任意字码表的行进宽度（口径同 [textWidth]） */
    private fun textWidthOf(codes: Map<String, IntArray>, s: String): Float {
        var pen = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            val gl = codes[key]
            if (gl == null) {
                pen += if (isBlank(key)) 6f else 12f
                continue
            }
            pen += if (gl[4] > 0) gl[4].toFloat() else gl[2].toFloat()
        }
        return pen
    }

    /** textfont16 的行进宽度（14/16 号文本居中用；口径同 [textWidth]） */
    private fun textWidth16(s: String): Float {
        var pen = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            val gl = fontCodes16[key]
            if (gl == null) {
                pen += if (isBlank(key)) 8f else 16f
                continue
            }
            pen += if (gl[4] > 0) gl[4].toFloat() else gl[2].toFloat()
        }
        return pen
    }

    /** textfont24 的实际行进宽度（dialog 文本居中用；缺字回退与 drawTextRun 同口径） */
    private fun textWidth(s: String): Float {
        var pen = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            val gl = fontCodes[key]
            if (gl == null) {
                pen += if (isBlank(key)) bodySize / 2f else bodySize.toFloat()
                continue
            }
            pen += if (gl[4] > 0) gl[4].toFloat() else gl[2].toFloat()
        }
        return pen
    }

    /** 为每个立绘算本行动画起点：同 name 且同 ax 的沿用旧起点；新角色/换 ax 用 fallback。 */
    private fun nextCharT0(cs: List<CharSpec>, fallback: Long): Map<String, Long> {
        val prev = HashMap<String, Pair<FloatArray?, Long>>()
        for (c in chars) prev[c.name] = c.ax to (charT0[c.name] ?: charAnimStart)
        val m = HashMap<String, Long>()
        for (c in cs) {
            val o = prev[c.name]
            val sameAx = o != null && (
                (o.first == null && c.ax == null) ||
                (o.first != null && c.ax != null && o.first.contentEquals(c.ax))
            )
            m[c.name] = if (o != null && sameAx && o.second > 0L) o.second else fallback
        }
        return m
    }

    private fun drawChar(c: CharSpec) {
        val m = meta.optJSONObject(c.file) ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val animT0 = if (c.fadeOut) goneAnimStart else (charT0[c.name] ?: charAnimStart)
        val tt = if (c.animMs > 0) ((now - animT0).toFloat() / c.animMs).coerceIn(0f, 1f) else 1f
        val ease = tt * tt * (3f - 2f * tt)
        val alpha = (if (c.fadeOut) (1f - ease) * c.alpha else ease * c.alpha) * globalAlpha
        if (alpha <= 0.01f) return
        // 小幅移动（xpos MoveAction）：按播放头在相邻关键点之间插值
        var animDx = 0f
        c.ax?.let { a ->
            val el = (android.os.SystemClock.uptimeMillis() - animT0).toFloat()
            var i = 0
            while (i + 3 < a.size && el >= a[i + 2]) i += 2
            if (i + 3 < a.size) {
                val t0 = a[i]; val d0 = a[i + 1]; val t1 = a[i + 2]; val d1 = a[i + 3]
                val k = if (t1 > t0) ((el - t0) / (t1 - t0)).coerceIn(0f, 1f) else 1f
                animDx = d0 + (d1 - d0) * k
            } else animDx = a[a.size - 1]
        }
        val dx = c.dxFrom + (c.dx - c.dxFrom) * ease + animDx
        val crop = m.optJSONObject("crop")
        val cw = crop?.optDouble("w", 0.0)?.toFloat() ?: c.cutW
        val cx = crop?.optDouble("x", 0.0)?.toFloat() ?: 0f
        val cy = crop?.optDouble("y", 0.0)?.toFloat() ?: 0f
        val imgH = m.optDouble("ih", c.fullH.toDouble()).toFloat()
        val iw = m.optDouble("iw", cw.toDouble()).toFloat()
        // 底图源区域 = (0,0,crop.w, 贴图高)：引擎取的是【整张贴图高】（编辑器 fullH = mi.h）。
        // ⚠ 原来用 crop.h 当源高：只有 2 条 マーシャ 的 crop.h(546) ≠ ih(556)，那两条会被纵向压扁 10px。
        // flipx：原生布尔字段（getFlipx 读 0x134 字节）。镜像用负的 u 宽度实现，
        // 只翻这张图自身的 UV，不改 dx/dy —— 与引擎「绕自己的中心镜像」等价。
        if (c.flip != 0) drawTex(c.file, cw / iw, 0f, -cw / iw, 1f, dx, c.dy, c.sw, c.sh, 1f, 1f, 1f, alpha)
        else drawTex(c.file, 0f, 0f, cw / iw, 1f, dx, c.dy, c.sw, c.sh, 1f, 1f, 1f, alpha)
        val face = if (c.fadeOut) c.face else lipFace(c, m)
        val parts = face.split(":")
        var eyeIdx: Int? = null; var lipIdx: Int? = null
        val eyemap = m.optJSONObject("eyemap"); val lipmap = m.optJSONObject("lipmap")
        for (p in parts) {
            if (p.isEmpty()) continue
            if (eyemap != null && eyemap.has(p) && !eyemap.isNull(p)) eyeIdx = eyemap.getInt(p)
            else if (lipmap != null && lipmap.has(p) && !lipmap.isNull(p)) lipIdx = lipmap.getInt(p)
        }
        if (eyeIdx == null && eyemap != null && eyemap.has(face) && !eyemap.isNull(face)) eyeIdx = eyemap.getInt(face)
        if (lipIdx == null && lipmap != null && lipmap.has(face) && !lipmap.isNull(face)) lipIdx = lipmap.getInt(face)
        eyeIdx?.let { drawDiff(c, m, it, "eyediff", "eb", cx, cy, imgH, dx, alpha) }
        lipIdx?.let { drawDiff(c, m, it, "lipdiff", "lb", cx, cy, imgH, dx, alpha) }
    }

    /**
     * 这一帧该用哪张脸。口型 0/1/2 是**嘴型名的后缀**（lipmap 的键是三连：口_通常 / 口_通常1 / 口_通常2）。
     * 只给「说话的那个角色」换——语音条目自己的 name 就是角色名（实测对上 97.9%）；
     * 台上只有一个人时，名字对不上也认他（与编辑器 lipFaceOf 的三条判据一致）。
     */
    private fun lipFace(c: CharSpec, m: JSONObject): String {
        if (lipCues.isEmpty()) return c.face
        val solo = chars.size == 1
        var vols: IntArray? = null
        var fr = -1
        for ((who, v) in lipCues) {
            if (v.isEmpty()) continue
            val mine = (who.isNotEmpty() && c.name == who) || (solo && who.isNotEmpty())
            if (!mine) continue
            val pos = AudioPlayer.voiceLipFrame(who)
            if (pos < 0) continue
            vols = v; fr = pos; break
        }
        val vv = vols ?: return c.face
        if (fr < 0) return c.face
        val vol = vv[fr.coerceIn(0, vv.size - 1)]
        val parts = c.face.split(":")
        val mouth = parts.getOrNull(1) ?: return c.face
        if (mouth.isEmpty()) return c.face
        val cand = mouth + if (vol != 0) vol.toString() else ""
        val lipmap = m.optJSONObject("lipmap") ?: return c.face
        if (!lipmap.has(cand)) return c.face
        val out = ArrayList(parts)
        out[1] = cand
        return out.joinToString(":")
    }

    /** 差分合成（basicpicture.nut:1805-1811）：格宽 = diff.w+2，格高 = diff.h+2，列优先，源 +1 */
    private fun drawDiff(c: CharSpec, m: JSONObject, idx: Int, key: String, baseKey: String,
                         cx: Float, cy: Float, imgH: Float, dx: Float, alpha: Float) {
        val d = m.optJSONObject(key) ?: return
        val dw = d.optDouble("w", 0.0).toFloat(); val dh = d.optDouble("h", 0.0).toFloat()
        val dx0 = d.optDouble("x", 0.0).toFloat(); val dy0 = d.optDouble("y", 0.0).toFloat()
        val base = m.optDouble(baseKey, -1.0).toFloat()
        if (dw <= 0f || dh <= 0f || base < 0f) return
        val cellH = dh + 2f; val cellW = dw + 2f
        val hc = maxOf(1, (imgH / cellH).toInt())
        val fx = idx / hc; val fy = idx % hc
        val sx = base + cellW * fx + 1f
        val sy = cellH * fy + 1f
        val sc = c.sw / c.cutW
        drawTexRegion(c.file, sx, sy, dw, dh, dx + (dx0 - cx) * sc, c.dy + (dy0 - cy) * sc, dw * sc, dh * sc, alpha, c.flip != 0)
    }

    private fun drawParts(parts: JSONArray?, dy: Float = 0f, alpha: Float = 1f) {
        if (parts == null || winTex == 0) return
        if (alpha <= 0.01f) return
        for (i in 0 until parts.length()) {
            val a = parts.getJSONArray(i)
            drawQuad(
                winTex, winTexW.toFloat(), winTexH.toFloat(),
                a.getDouble(0).toFloat(), a.getDouble(1).toFloat(),
                a.getDouble(2).toFloat(), a.getDouble(3).toFloat(),
                a.getDouble(4).toFloat(), a.getDouble(5).toFloat() + dy,
                a.getDouble(6).toFloat(), a.getDouble(7).toFloat(),
                1f, 1f, 1f, a.optDouble(8, 1.0).toFloat() * alpha
            )
        }
    }

    private fun resetRot() {
        rotSin = 0f; rotCos = 1f; rotPx = 0f; rotPy = 0f
    }

    private fun drawQuad(tex: Int, texW: Float, texH: Float, sx: Float, sy: Float, sw: Float, sh: Float,
                         x: Float, y: Float, w: Float, h: Float, r: Float, g: Float, b: Float, a: Float,
                         cut: Float = 0f, wcX: Float = 0f, wcY: Float = 0f, wedgeP: Float = -1f,
                         nearest: Boolean = false) {
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRot, rotSin, rotCos)
        GLES20.glUniform2f(uPivot, rotPx, rotPy)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (nearest) {
            // EX401：细线位图用 NEAREST，避免 1px 线被插值成 2/3px 交替（用完在下面恢复）
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        }
        GLES20.glUniform1i(uTex, 0)
        // EX428：遮罩乘算只在"画消息窗装饰环"这一小段里开
        GLES20.glUniform1f(uMaskMul, if (maskMulOn) 1f else 0f)
        GLES20.glUniform4f(uUV, sx / texW, sy / texH, sw / texW, sh / texH)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
        val cutEff = if (forceCut > 0.5f) 1f else cut
        GLES20.glUniform1f(uCut, cutEff)
        GLES20.glUniform1f(uCutRef, if (cutEff > 0.5f) cutRefWrite else 0.02f)
        if (wedgeP >= 0f) {
            GLES20.glUniform1f(uWedgeOn, 1f)
            GLES20.glUniform2f(uWedgeC, wcX, wcY)
            GLES20.glUniform1f(uWedgeP, wedgeP)
        } else {
            GLES20.glUniform1f(uWedgeOn, 0f)
        }
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, r, g, b, a)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (nearest) {
            // 整页共享同一个贴图对象 ⇒ 立刻恢复 LINEAR，别影响同页其它部件
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        }
    }

    // ===== mesh 变形（content.mesh.bp：4×4 = 16 个顶点，值域是图层自身的归一化矩形）=====
    //
    // 数据出处：pm_extra_diary 的 diary/next|prev 里 left_lay/left_mesh、right_lay/right_mesh
    // 两层的 content.mesh.bp（各 32 个 float，见 MotionDoc.Content.mesh 的注释）；
    // 全库 13 条 mesh 全在这一个包里，11 条带 32 个 float、2 条是空数组。
    //
    // 渲染方案（与 PC 侧的「网格细分」一致，依据 E-mote SDK 手册 IEmotePlayer::SetMeshDivisionRatio）：
    //   · 4×4 顶点当 3×3 个格子，格内**双线性**；u/v 越界时按边界格线性延拓（子层文字可能压到纸外）
    //   · 每个部件按自己的四边形铺 n×n 格（主人 n=18、继承来的 n=4），每格 2 个三角形
    //   · 顶点位置走 shader 的 uPos=0/uSize=1 通道（直接给像素坐标），uv 走 uUV=0,0,1,1 通道
    //     ⇒ 与 drawQuad 用同一个 program / 同一套 glBlendFunc / 同一个 opa
    //   · 非法数据（bp 不是 32 个、矩形退化、非有限值）一律返回 false，调用方退回 drawQuad
    /** 复用缓冲：pos2 + uv2 交错。够用就不重建（最坏 18×18 格 × 6 顶点 = 1944 顶点） */
    private var meshVb: FloatBuffer? = null

    private fun meshVertexBuf(floats: Int): FloatBuffer {
        val cur = meshVb
        if (cur != null && cur.capacity() >= floats) { cur.clear(); return cur }
        var cap = 1024
        while (cap < floats) cap = cap shl 1
        val b = ByteBuffer.allocateDirect(cap * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        meshVb = b
        return b
    }

    /**
     * 4×4 网格在 (u,v) 处的目标位置，写进 out[0..1]。
     *
     * 格内双线性：先按 u*3 / v*3 找格子（下标夹在 0..2），局部坐标 s,t **不夹** ——
     * 子层（page/text 的字）可能略微超出纸面，夹住会被压扁，线性延拓才是连续的。
     */
    private fun meshAt(bp: FloatArray, u: Float, v: Float, out: FloatArray) {
        val fu = u * 3f
        val fv = v * 3f
        var i = Math.floor(fu.toDouble()).toInt()
        var j = Math.floor(fv.toDouble()).toInt()
        val su = fu - i
        val sv = fv - j
        if (i < 0) i = 0 else if (i > 2) i = 2
        if (j < 0) j = 0 else if (j > 2) j = 2
        val o00 = (j * 4 + i) * 2
        val o10 = o00 + 2
        val o01 = ((j + 1) * 4 + i) * 2
        val o11 = o01 + 2
        val w00 = (1f - su) * (1f - sv)
        val w10 = su * (1f - sv)
        val w01 = (1f - su) * sv
        val w11 = su * sv
        out[0] = bp[o00] * w00 + bp[o10] * w10 + bp[o01] * w01 + bp[o11] * w11
        out[1] = bp[o00 + 1] * w00 + bp[o10 + 1] * w10 + bp[o01 + 1] * w01 + bp[o11 + 1] * w11
    }

    /**
     * 画一块带网格变形的部件。返回 **false** = 没画（数据非法），调用方必须退回 [drawQuad]。
     *
     * 参数与 [drawQuad] 同口径（x/y/w/h 已经是乘过 k 的屏幕像素），另外：
     *  · rect = mesh 所属层的矩形 rx,ry,rw,rh（同样乘过 k、加了信箱偏移）
     *  · own  = 这块部件就是 mesh 的主人（细分 18）还是继承的（子层文字，细分 4）
     */
    private fun drawMeshQuad(tex: Int, texW: Float, texH: Float, sx: Float, sy: Float, sw: Float, sh: Float,
                             x: Float, y: Float, w: Float, h: Float,
                             rx: Float, ry: Float, rw: Float, rh: Float,
                             mesh: FloatArray, own: Boolean, a: Float): Boolean {
        if (mesh.size != 32) return false
        if (!(rw > 0.5f) || !(rh > 0.5f) || !(w > 0f) || !(h > 0f)) return false
        if (!rx.isFinite() || !ry.isFinite() || !rw.isFinite() || !rh.isFinite()) return false
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) return false
        // 细分密度：主人 18（= 每个网格格子再分 6 段）；继承来的子层按尺寸给 4 或 8
        // （page/text 里的大字块 300×200 用 4 段会有可见折角）
        val n = if (own) 18 else if (w > 80f || h > 80f) 8 else 4
        val buf = meshVertexBuf(n * n * 6 * 4)
        // EX39：uv 在图标边界上内缩半个纹素。以前直接取 sx/texW、sw/texW，采样点正好落在
        // 图标的第一/最后一排纹素的**边界**上，GL_LINEAR 会混进图集里相邻图标的内容 ——
        // 卷页那张纸（tex#000/0002，下边紧贴 base 图的下沿）被网格放大后，那条混色边就变成
        // 一条灰线 + 一圈深色描边，看起来就是「翻页的纸上多了一圈错误的边框」。
        // 内缩半纹素后采样点落在首/末纹素的中心，既不改位置（差 0.5 纹素），也不再串色。
        val u0 = if (texW > 0f) (sx + 0.5f) / texW else 0f
        val v0 = if (texH > 0f) (sy + 0.5f) / texH else 0f
        val du = if (texW > 0f && sw > 1f) (sw - 1f) / texW else 0f
        val dv = if (texH > 0f && sh > 1f) (sh - 1f) / texH else 0f
        val p = FloatArray(2)
        val ss = FloatArray(6)
        val tt = FloatArray(6)
        for (j in 0 until n) {
            val t0 = j.toFloat() / n
            val t1 = (j + 1).toFloat() / n
            for (i in 0 until n) {
                val s0 = i.toFloat() / n
                val s1 = (i + 1).toFloat() / n
                // 两个三角形：(s0,t0)-(s1,t0)-(s1,t1) 与 (s0,t0)-(s1,t1)-(s0,t1)
                ss[0] = s0; ss[1] = s1; ss[2] = s1; ss[3] = s0; ss[4] = s1; ss[5] = s0
                tt[0] = t0; tt[1] = t0; tt[2] = t1; tt[3] = t0; tt[4] = t1; tt[5] = t1
                for (k in 0 until 6) {
                    val s = ss[k]
                    val t = tt[k]
                    // 顶点在**未变形**空间里的位置 → 换成本层矩形的归一化 (u,v)
                    meshAt(mesh, (x + s * w - rx) / rw, (y + t * h - ry) / rh, p)
                    buf.put(rx + p[0] * rw)
                    buf.put(ry + p[1] * rh)
                    buf.put(u0 + s * du)
                    buf.put(v0 + t * dv)
                }
            }
        }
        val verts = n * n * 6
        buf.position(0)
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRot, 0f, 1f)
        GLES20.glUniform2f(uPivot, 0f, 0f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUV, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(uPos, 0f, 0f)
        GLES20.glUniform2f(uSize, 1f, 1f)
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, 1f, 1f, 1f, a)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(aPos)
        buf.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, verts)
        return true
    }

    private fun drawGlyph(tex: Int, sx: Float, sy: Float, sw: Float, sh: Float,
                          x: Float, y: Float, w: Float, h: Float, r: Float, g: Float, b: Float,
                          a: Float = 1f) {
        val imgW = fontTexW[tex] ?: 1
        val imgH = fontTexH[tex] ?: 1
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUV, sx / imgW, sy / imgH, sw / imgW, sh / imgH)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
        // EX420（审查 I5）：文字是平面，必须显式把旋转喂成 0 —— `resetRot()` 只改全局变量、不写 shader
        resetRot()
        GLES20.glUniform2f(uRot, 0f, 1f)
        GLES20.glUniform2f(uPivot, 0f, 0f)
        GLES20.glUniform1f(uAlpha, a)
        GLES20.glUniform4f(uColor, r, g, b, 1f)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private val fontTexMap = HashMap<Int, Int>()
    private val fontTexW = HashMap<Int, Int>()
    private val fontTexH = HashMap<Int, Int>()

    private fun fontTex(fontName: String, page: Int): Int? {
        val key = fontName.hashCode() * 8 + page
        fontTexMap[key]?.let { return it }
        val path = "webp/font/$fontName.psb.m/[$page]-[$page].webp"
        return try {
            val bmp = assets.open(path).use { BitmapFactory.decodeStream(it) } ?: return null
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            // EX354（用户："把之前加的去掉，源采样加一个像素"）：NEAREST 虽然不混色，但 16px 字形里
            // 顶部那一行只是 alpha 20~120 的**淡笔画**，最近邻放大成 2 个硬像素，看起来就像"被裁掉一截"。
            // 回到 `GL_LINEAR`（PC 也是整屏线性放大），混色由 UV 半纹素内缩控制（见 drawTextRun）。
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            fontTexW[id[0]] = bmp.width; fontTexH[id[0]] = bmp.height
            bmp.recycle()
            id[0].also { fontTexMap[key] = it }
        } catch (e: Throwable) { null }
    }

    private fun drawSolid(x: Float, y: Float, w: Float, h: Float,
                          r: Float, g: Float, b: Float, a: Float) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, whiteTex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uMaskMul, 0f)   // EX428：黑罩/底衬不能继承"环的遮罩乘算"
        GLES20.glUniform4f(uUV, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
        // EX417（用户：「进入小屋时屏幕边缘的黑幕在动，貌似是旋转」）：`drawSolid` **手写 uniform、
        // 不经过 drawQuad**，从来没喂过 uRot/uPivot ⇒ 黑罩/底衬会沿用同一帧上一笔设置的角度
        // （角色/粒子带 `angle` 时就会转）。这里显式归零。
        resetRot()
        GLES20.glUniform2f(uRot, 0f, 1f)
        GLES20.glUniform2f(uPivot, 0f, 0f)
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, r, g, b, a)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    // EX628：几何六边形模板顶点（相对 base 图标原点 (44,44)，单位=贴图 px；base 贴图 alpha>100 凸包实测）
    private val hexVerts = floatArrayOf(-39f, -2f, -21f, -33f, 18f, -34f, 37f, -2f, 20f, 33f, -19f, 33f)
    private var hexVbo: java.nio.FloatBuffer? = null

    /** 画六边形到当前模板（调用方已设 glColorMask=false + ALWAYS/REPLACE）。纯色，不按贴图 alpha discard。 */
    private fun drawHexStencil(cx: Float, cy: Float, sx: Float, sy: Float, k: Float, dy: Float) {
        var buf = hexVbo
        if (buf == null) {
            buf = java.nio.ByteBuffer.allocateDirect(hexVerts.size * 4)
                .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
            hexVbo = buf
        }
        buf.clear()
        for (i in 0 until 6) {
            buf.put((cx + hexVerts[i * 2] * sx) * k)
            buf.put((cy + hexVerts[i * 2 + 1] * sy) * k + dy)
        }
        buf.flip()
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, whiteTex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uMaskMul, 0f)
        GLES20.glUniform1f(uUseMask, 0f)
        GLES20.glUniform1f(uWedgeOn, 0f)
        GLES20.glUniform1f(uCut, 0f)      // 纯色六边形，不按贴图 alpha discard
        GLES20.glUniform1f(uCutRef, 0.02f)
        GLES20.glUniform4f(uUV, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(uPos, 0f, 0f)
        GLES20.glUniform2f(uSize, 1f, 1f)
        resetRot()
        GLES20.glUniform2f(uRot, 0f, 1f)
        GLES20.glUniform2f(uPivot, 0f, 0f)
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, 1f, 1f, 1f, 1f)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, buf)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, 6)
        GLES20.glDisableVertexAttribArray(aPos)
    }

    private fun makeWhite(): Int {
        val bmp = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        return id[0]
    }

    /**
     * EX458（P0-2）：**按 1:1 原尺寸居中**画舞台图（bg / CG），超出 960×544 的部分由舞台裁掉。
     * 依据：PC 的 event / stage 容器是 1:1 + clip（@@envsystem.nut:43-51@@），不做整体缩放；
     * 数据里有 10 张 CG + 5 张 bg 高度 ≠544（pm_ev030a 960×1188、pmbg0327aa 1145 …），
     * 以前按 uv 整张铺 960×544 ⇒ 纵向被压扁（最惨 2.18×）。
     * 960×544 的普通图在这条路上完全等价（x=y=0、w/h 不变）。
     */
    private fun drawStage1to1(file: String, alpha: Float, off: FloatArray? = null) {
        if (alpha <= 0.004f) return
        if (texOf(file) == null) return
        val sz = texSize[file] ?: (960 to 544)
        val w = sz.first.toFloat()
        val h = sz.second.toFloat()
        val ox = off?.getOrNull(0) ?: 0f
        val oy = off?.getOrNull(1) ?: 0f
        // 锚点：**左上**（x 居中、y=0）。证据：960×1188 的 pm_ev030a 取顶部 544 行正好是"完整构图"
        // （两人相拥 + 星空，见 work/_cg_top.png）；中间/底部那两段是画到画面外的腿和栏杆。
        // 即：超出部分本来就该在画面外，不是被我们裁掉。
        drawTex(file, 0f, 0f, 1f, 1f, (960f - w) / 2f + ox, oy, w, h, 1f, 1f, 1f, alpha)
    }

    private fun drawTex(file: String, u0: Float, v0: Float, uw: Float, vh: Float,
                        x: Float, y: Float, w: Float, h: Float,
                        r: Float, g: Float, b: Float, a: Float) {
        val tex = texOf(file) ?: return
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUV, u0, v0, uw, vh)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
        // EX420（审查 I5）：全屏贴图（CG/HELP/正文背景）是平面 —— 与 drawSolid 同款显式归零，
        // 否则同一帧前面画过带 `angle` 的部件（cursor -90 / 観覧車 -22.5 / close_button 环）会把它转歪。
        resetRot()
        GLES20.glUniform2f(uRot, 0f, 1f)
        GLES20.glUniform2f(uPivot, 0f, 0f)
        GLES20.glUniform1f(uAlpha, 1f)
        GLES20.glUniform4f(uColor, r, g, b, a)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawTexRegion(file: String, sx: Float, sy: Float, sw: Float, sh: Float,
                              x: Float, y: Float, w: Float, h: Float, alpha: Float = 1f, flip: Boolean = false) {
        val tex = texOf(file) ?: return
        val imgW = (texSize[file]?.first ?: 1).toFloat()
        val imgH = (texSize[file]?.second ?: 1).toFloat()
        if (flip) drawTex(file, (sx + sw) / imgW, sy / imgH, -sw / imgW, sh / imgH, x, y, w, h, 1f, 1f, 1f, alpha)
        else drawTex(file, sx / imgW, sy / imgH, sw / imgW, sh / imgH, x, y, w, h, 1f, 1f, 1f, alpha)
    }

    // ---- 纹理解码改成两段式：后台只解码成 Bitmap，GL 线程只做 texImage2D ----
    // 原来 texOf 在绘制循环里同步 decode（切场景那一帧要等 30–80 ms），是「卡顿」的主因之一。
    private val texDecode = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "tex-decode").apply { isDaemon = true }
    }
    private val texPending = java.util.Collections.synchronizedSet(HashSet<String>())
    private val texDecoded = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    private val texReady = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** 预取：把接下来要画的图提前解码（不会阻塞 GL 线程） */
    fun prefetch(files: Collection<String>) {
        for (f in files) if (f.isNotEmpty()) requestTex(f)
    }

    private fun requestTex(file: String) {
        if (texCache.containsKey(file) || texPending.contains(file)) return
        texPending.add(file)
        texDecode.execute {
            try {
                val bmp = assets.open("webp/image/$file.psb.m/$file.webp")
                    .use { BitmapFactory.decodeStream(it) }
                if (bmp != null) { texDecoded[file] = bmp; texReady.add(file) }
            } catch (e: Throwable) {
            } finally { texPending.remove(file) }
        }
    }

    /**
     * EX528：按 PC `openSysMenu` 的口径抓一帧、做 1/8 缩略 + gamma 2.0 + level(32..224)，上传成一张"模糊底板"。
     * PC 是 8× 缩小再 8× 放大（块状糊），我们同样是 120×68 → 全屏 LINEAR 放大。
     */
    /** EX544：抓一帧做回想面板的"模糊舞台"（120×68 + 盒式模糊，不做 gamma/level） */
    private fun captureBlurStage() {
        runCatching {
            val w = surfW; val h = surfH
            if (w <= 0 || h <= 0) return
            val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.position(0)
            val full = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val px = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = ((y * w) + x) * 4
                val r = buf.get(i).toInt() and 0xFF
                val gg = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                px[((h - 1 - y) * w) + x] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
            }
            full.setPixels(px, 0, w, 0, 0, w, h)
            val tw = 120; val th = 68
            val small = android.graphics.Bitmap.createScaledBitmap(full, tw, th, true)
            full.recycle()
            // 3×3 盒式模糊（横竖各一遍），比菜单底板更糊一点：回想面板要压住舞台细节
            val sp = IntArray(tw * th)
            small.getPixels(sp, 0, tw, 0, 0, tw, th)
            val tmp = IntArray(tw * th)
            for (y in 0 until th) for (x in 0 until tw) {
                var r = 0; var g2 = 0; var b = 0
                for (d in -1..1) { val c = sp[y * tw + (x + d).coerceIn(0, tw - 1)]; r += (c shr 16) and 0xFF; g2 += (c shr 8) and 0xFF; b += c and 0xFF }
                tmp[y * tw + x] = (0xFF shl 24) or ((r / 3) shl 16) or ((g2 / 3) shl 8) or (b / 3)
            }
            for (y in 0 until th) for (x in 0 until tw) {
                var r = 0; var g2 = 0; var b = 0
                for (d in -1..1) { val c = tmp[d.coerceIn(0, th - 1) * tw + x]; r += (c shr 16) and 0xFF; g2 += (c shr 8) and 0xFF; b += c and 0xFF }
                sp[y * tw + x] = (0xFF shl 24) or ((r / 3) shl 16) or ((g2 / 3) shl 8) or (b / 3)
            }
            small.setPixels(sp, 0, tw, 0, 0, tw, th)
            if (blSnapTex != 0) GLES20.glDeleteTextures(1, intArrayOf(blSnapTex), 0)
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, small, 0)
            small.recycle()
            blSnapTex = id[0]
            AppLog.i("Plamemo", "backlog snapshot " + tw + "x" + th + " from " + w + "x" + h)
        }.onFailure { AppLog.i("Plamemo", "backlog snapshot fail: " + it) }
    }
    private fun captureMenuSnapshot() {
        runCatching {
            // EX553：优先读**当前绑定的 FBO**（960×544，与 PC 同分辨率）；没有 FBO 才读屏幕。
            // PC 端 `storeThumbnail(8.0)` 就是对 960×544 做 8× 缩 ⇒ 正好 120×68。
            val fromFbo = sceneFbId != 0
            val w = if (fromFbo) fboW else surfW
            val h = if (fromFbo) fboH else surfH
            if (w <= 0 || h <= 0) return
            val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.position(0)
            val full = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            buf.rewind()
            // glReadPixels 是 BGRA + 上下翻转，先拷进 IntArray 再按行倒序
            val px = IntArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = ((y * w) + x) * 4
                    val r = buf.get(i).toInt() and 0xFF
                    val gg = buf.get(i + 1).toInt() and 0xFF
                    val b = buf.get(i + 2).toInt() and 0xFF
                    px[((h - 1 - y) * w) + x] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
                }
            }
            full.setPixels(px, 0, w, 0, 0, w, h)
            val tw = 120; val th = 68
            // EX553：**盒式平均**降采样（PC 的 `storeThumbnail(8.0)` 就是 8×8 求均值，
            // 以前用 `createScaledBitmap(..., true)` 是双线性 ⇒ 高频细节与对比都和 PC 不同）。
            val sp2 = IntArray(tw * th)
            // EX561：同一帧顺手做一张 178×100 的**清晰**缩略图（存档用）⇒ 存档时不用再"藏 UI 抓一帧"，消除闪帧
            run {
                val cw = 178; val chh = 100
                val sr0 = if (fromFbo) intArrayOf(0, 0, w, h) else (stageRectPx() ?: intArrayOf(0, 0, w, h))
                val cx0 = sr0[0].coerceIn(0, w - 1); val cy0 = sr0[1].coerceIn(0, h - 1)
                val csw = sr0[2].coerceAtMost(w - cx0).coerceAtLeast(8)
                val csh = sr0[3].coerceAtMost(h - cy0).coerceAtLeast(8)
                val cbx = (csw / cw).coerceAtLeast(1); val cby = (csh / chh).coerceAtLeast(1)
                val out = ByteArray(cw * chh * 3); var o = 0
                for (ty in 0 until chh) for (tx in 0 until cw) {
                    var r = 0L; var g2 = 0L; var b2 = 0L; var n = 0
                    for (yy in 0 until cby) for (xx in 0 until cbx) {
                        val sx = (cx0 + tx * cbx + xx).coerceAtMost(cx0 + csw - 1)
                        val sy = (cy0 + ty * cby + yy).coerceAtMost(cy0 + csh - 1)
                        val c = px[sy * w + sx]
                        r += (c shr 16) and 0xFF; g2 += (c shr 8) and 0xFF; b2 += c and 0xFF; n++
                    }
                    out[o++] = (r / n).toByte(); out[o++] = (g2 / n).toByte(); out[o++] = (b2 / n).toByte()
                }
                lastCrispThumb = out
            }
            // EX553：只对**舞台区域**做 8× 盒式平均（PC 的 `storeThumbnail(8.0)` 是对 960×544 取的 8× 缩）。
            // 以前对整屏 2000×1200 求 16.7× 平均 ⇒ 采样窗大小与 PC 不同，模糊/对比自然不一样。
            val sr = if (fromFbo) intArrayOf(0, 0, w, h) else (stageRectPx() ?: intArrayOf(0, 0, w, h))
            val sx0 = sr[0].coerceIn(0, w - 1)
            val sy0 = sr[1].coerceIn(0, h - 1)
            val sw = sr[2].coerceAtMost(w - sx0).coerceAtLeast(8)
            val sh = sr[3].coerceAtMost(h - sy0).coerceAtLeast(8)
            val bx = (sw / tw).coerceAtLeast(1)
            val by = (sh / th).coerceAtLeast(1)
            for (ty in 0 until th) for (tx in 0 until tw) {
                var r = 0L; var g2 = 0L; var b2 = 0L; var n = 0
                for (yy in 0 until by) for (xx in 0 until bx) {
                    val sx = (sx0 + tx * bx + xx).coerceAtMost(sx0 + sw - 1)
                    val sy = (sy0 + ty * by + yy).coerceAtMost(sy0 + sh - 1)
                    val c = px[sy * w + sx]
                    r += (c shr 16) and 0xFF; g2 += (c shr 8) and 0xFF; b2 += c and 0xFF; n++
                }
                sp2[ty * tw + tx] = (0xFF shl 24) or (((r / n).toInt()) shl 16) or (((g2 / n).toInt()) shl 8) or ((b2 / n).toInt())
            }
            full.recycle()
            if (!menuSnapOld) {
                // EX538（用户：「系统菜单透明背景下的模糊效果过了，查一下 pc 的数值」）—— 按 **exe 反汇编实测**：
                //   · `RawImage::boxBlur(0.5, 1.5)`：绑定层 getint ⇒ 半径 (0, 1)，即**横窗 1（不糊）+ 纵向 3 行均值**
                //     （0x4560a0：缓冲 (2·ry+1)×width，窗口 = 2r+1）；
                //   · `adjustGamma(2.0)`：LUT[i] = pow(i/255, 1/gamma)·255（0x4556d0：常量 1.0/255.0）⇒ **提亮**，
                //     不是我们以前写的 pow(v, 2)（压暗）；
                //   · `adjustLevel(32,224, 32,224, 32,224)`：输入/输出同值 ⇒ **恒等**，以前按 (v-32)/192·255 拉了对比度。
                // 旧口径留在 `--ei snapold 1` 做 A/B。
                // EX554（子代理反汇编 work/_blur_disasm.md）：`boxBlur(0.5, 1.5)` 的实参**错位一格** ——
                // 0.5 被忽略、1.5 变成**横向**半径（int 截断 = 1），纵向半径越界读到栈残留（多为 0）。
                // 所以 PC 实际是「横向 3 抽头、纵向不糊」；以前我们做成纵向 3 抽头，**方向反了**。
                // 边界：PC 用「截断窗口 + 真实样本数作除数」（边缘只剩 2 个样本），不是复制边后恒除 3。
                val src = sp2.copyOf()
                val rx = snapRx.coerceIn(0, 8)
                val ry = snapRy.coerceIn(0, 8)
                for (y in 0 until th) for (x in 0 until tw) {
                    val i = y * tw + x
                    var sr = 0; var sg = 0; var sb = 0; var n = 0
                    // PC：先纵向再横向，窗口是 (2ry+1)×(2rx+1)，边界截断、按真实样本数归一
                    for (dy in -ry..ry) {
                        val yy = y + dy
                        if (yy < 0 || yy >= th) continue
                        for (dx in -rx..rx) {
                            val xx = x + dx
                            if (xx < 0 || xx >= tw) continue
                            val c = src[yy * tw + xx]
                            sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF; n++
                        }
                    }
                    if (n <= 0) continue
                    val a = (src[i] ushr 24) and 0xFF
                    // 先按真实样本数求均值（整数截断），再做 gamma / level
                    fun gam(v: Int): Int = (Math.pow((v / n) / 255.0, 0.5) * 255.0).toInt().coerceIn(0, 255)
                    fun lev(v: Int): Int = (32 + v * 192 / 255).coerceIn(0, 255)
                    fun ch(v: Int): Int = lev(gam(v))
                    sp2[i] = (a shl 24) or (ch(sr) shl 16) or (ch(sg) shl 8) or ch(sb)
                }
            } else {
                // EX528 旧口径（gamma 压暗 + level 32..224 拉对比）：只给 A/B 用
                for (i in sp2.indices) {
                    val c = sp2[i]
                    val a = c ushr 24 and 0xFF
                    fun adj(v: Int): Int {
                        val fv = Math.pow(v / 255.0, 2.0) * 255.0
                        val l = (fv - 32.0) / (224.0 - 32.0) * 255.0
                        return l.toInt().coerceIn(0, 255)
                    }
                    sp2[i] = (a shl 24) or (adj((c shr 16) and 0xFF) shl 16) or
                        (adj((c shr 8) and 0xFF) shl 8) or adj(c and 0xFF)
                }
            }
            // EX553：createBitmap 出来的 Bitmap **不可变**，不能再 setPixels；直接用它上传
            val small = android.graphics.Bitmap.createBitmap(sp2, tw, th, android.graphics.Bitmap.Config.ARGB_8888)
            if (menuSnapTex != 0) GLES20.glDeleteTextures(1, intArrayOf(menuSnapTex), 0)
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, small, 0)
            menuSnapTex = id[0]
            // EX558：抓到的图必须"像画面"（不是全白/全黑）。全白说明读错了缓冲/帧，重试下一帧。
            var sum = 0L; var n2 = 0
            for (yy in 0 until th) for (xx in 0 until tw) {
                val c = sp2[yy * tw + xx]
                sum += ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF); n2 += 3
            }
            val mean = sum.toFloat() / n2
            snapMean = mean
            AppLog.i("Plamemo", "menu snapshot " + tw + "x" + th + " from " + w + "x" + h + " mean=" + f1(mean))
            if (mean > 245f || mean < 8f) {
                if (++snapRetry <= 30) {
                    AppLog.i("Plamemo", "snapshot rejected (mean=" + f1(mean) + ") → retry #" + snapRetry)
                    menuSnapPending = true; menuSnapWait = 0; menuSnapNoMsgWin = true; menuSnapHold = 1
                } else AppLog.i("Plamemo", "snapshot rejected too many times → keep it")
            } else { snapRetry = 0; newSnapOk = true }
            // EX557：抓下来的 120×68 原图存一份（对拍用；`--ei snapdump 1`）
            if (snapDump) {
                runCatching {
                    // 用应用自己的外部目录（Android 10+ 不需要权限）
                    val c = appCtx
                    val dir = c?.getExternalFilesDir(null) ?: c?.filesDir
                    val f2 = java.io.File(dir, "pm_snap_" + System.currentTimeMillis() + ".png")
                    java.io.FileOutputStream(f2).use { small.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    AppLog.i("Plamemo", "snap dump -> " + f2.absolutePath)
                }
            }
            runCatching { small.recycle() }   // EX558：dump 用完再回收（以前在这里 recycle ⇒ compress 抛异常、dump 出来是白图）
        }.onFailure { AppLog.i("Plamemo", "menu snapshot fail: " + it + "\n" + it.stackTraceToString().take(1200)) }
    }

    /** 每帧最多上传 2 张，避免一次 texImage2D 太多又变成新的卡顿 */
    private fun uploadReady(max: Int = 2) {
        var n = 0
        while (n < max) {
            val file = texReady.poll() ?: break
            val bmp = texDecoded.remove(file) ?: continue
            try {
                val id = IntArray(1)
                GLES20.glGenTextures(1, id, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                texSize[file] = bmp.width to bmp.height
                val bytes = bmp.width * bmp.height * 4
                texBytes[file] = bytes
                texBytesTotal += bytes
                bmp.recycle()
                texCache[file] = id[0]
                evictTextures()
            } catch (e: Throwable) { }
            n++
        }
    }

    // ---------------- 标题界面（PC pm_title 的部件表，见 docs/标题界面复刻.md） ----------------
    @Volatile private var titleState: String? = null
    @Volatile private var titleT0 = 0L
    /**
     * EX44：从 EXTRA 返回标题菜单那一拍的时间戳（0 = 不在返回动画里）。
     * 非 0 时 drawTitleMotion 的 menu 分支先播 TITLEMENU/show3（31 帧），播完才落回稳态 ——
     * 出处 override.nut:6575（m_focus_initial 已是 0 ⇒ motion = show3/show4）与 6530-6533
     * （cur == extra 时直接复用 m_next_func，不重建菜单对象）。
     */
    @Volatile private var menuReturnT0 = 0L
    /**
     * EX46-②：从 EXTRA 返回时，把菜单实例的时钟**往前挪**这么多毫秒 = 声明"出场早播完了"。
     * `TITLEMENU/show` 是 62 帧（pm_title.json 的 lastTime），61 帧之后 `steady()` 才切稳态，
     * 1100 ms ≈ 66 帧 > 62，留 4 帧余量（`framesSince()` 用毫秒换算，不能卡在 60.96 帧）。
     */
    private val MENU_INSTANCE_AGE_MS = 1100L
    @Volatile private var titleDy = 0f            // 上移量（0 → -544 就是「页面上移」）
    /**
     * EX46-②：菜单底下那两层白色卡片（`TITLE_BG/stop` + `TITLE_BG/normal`）在不在。
     * true = 卡片屏 → 菜单的 62 帧 `show` 期间（`thread_title_menu` 等 30 帧才析构 m_objBg）；
     * false = 从 EXTRA 回来（m_objBg 早在离开菜单时就被 title_main_menu 析构了，见 setTitle 的注释）。
     */
    @Volatile private var menuCardVisible = true
    private var titleDoc: org.json.JSONObject? = null
    private var dlgDbg = 0
    private var frameDbg = 0
    /** 光标 6 个落点（来自 cursor 层关键帧，相对 960×544 左上角） */
    private val CURSOR_POS = arrayOf(
        floatArrayOf(222f, 78f), floatArrayOf(233f, 189f), floatArrayOf(263f, 298f),
        floatArrayOf(317f, 399f), floatArrayOf(386f, 486f), floatArrayOf(116f, 484f)
    )
    private val CURSOR_ITEMS = listOf("new game", "continue ", "extra", "config", "help ", "base")
    private var curX = -999f
    private var curY = -999f
    private var titleDbg = 0
    private var menuDbg = 0
    private var screenDbg = 0
    /** EX447 诊断：逐帧打印整屏面板的部件表（`--ei paneldbg 1`） */
    @Volatile var screenPanelDbg = false
    private var mpDbg = 0
    private val titlePageTex = HashMap<String, Int>()
    private val titlePageSize = HashMap<String, Pair<Int, Int>>()

    // ---------------- CONTINUE 子菜单（LOAD / QUICK LOAD） ----------------
    // 全部走数据，不自己写缓动：
    //   展开 = `TITLEMENU/show2`（17 帧 @60fps；`load`/`quick load` 在 t=10→15 从 opa 0 淡入，
    //          t=16 的 `base` 层直接嵌套 `TITLE_MENU_BASE/normal2`，所以稳态就是 normal2）；
    //   收起 = `TITLEMENU/hide3`（17 帧，t=5 起 load/quick load 的 opa 归 0）；
    //   稳态 = `TITLE_MENU_BASE/normal2`，`param` 拖时间轴 —— 0 = 光标压 LOAD 行、1 = QUICK LOAD 行。
    // 命中框是 960×544 舞台坐标的实测值（work/_rec_submenu.md §4）。
    private val SUB_LAYER = floatArrayOf(44f, 192f, 191f, 59f)
    private val SUB_LOAD = floatArrayOf(44f, 197f, 152f, 33f)
    private val SUB_QLOAD = floatArrayOf(44f, 230f, 165f, 33f)
    /** 0 = 收起，1 = 展开（含展开动画），2 = 收数组中 */
    @Volatile private var subMode = 0
    /** 展开/收起的起点，单位是**菜单帧**（和 elapsed 同一根时钟，截屏对位时可复现） */
    @Volatile private var subF0 = -1f
    /** 子层光标落在哪一行：0 = LOAD、1 = QUICK LOAD（就是 normal2 里 cursor 的两帧） */
    @Volatile private var subSel = 0
    fun setSubSel(i: Int) { subSel = if (i == 1) 1 else 0 }

    /**
     * 调试用：把子层钉在展开动画第 f 帧（`--ei subf 12`，配 `tfreeze` 用）。
     * 展开动画只有 17 帧（283 ms），screencap 抓不稳，靠这个能把任意一帧固定下来对比。
     * 用独立的 subPin 而不是改 subF0：`setTitle` 会重置子层状态，钉帧不能跟着丢。
     */
    @Volatile private var subPin = -1f
    fun setSubFrame(f: Int) { subPin = f.toFloat(); subMode = 1 }

    private fun menuFrames(): Float = framesSince(titleT0)

    /** 展开子层：默认选中 LOAD（原版 10.167 s 粉条落到 LOAD 那一行） */
    fun expandSubMenu() {
        if (subMode == 1) return
        // 菜单 62 帧的出场还没走完就先等它走完，避免两段动画互相盖
        subF0 = maxOf(menuFrames(), 61f)
        subSel = 0
        subMode = 1
        AppLog.i("Plamemo", "sub expand f0=" + subF0.toInt())
    }

    /** 收起子层（指针离开 CONTINUE ∪ 子层时调用） */
    fun collapseSubMenu() {
        if (subMode != 1) return
        subF0 = menuFrames()
        subMode = 2
        AppLog.i("Plamemo", "sub collapse f0=" + subF0.toInt())
    }

    /** 子层是否在场（含动画期；收数组中返回 true，让调用方吞掉这一下点击） */
    fun isSubOpen(): Boolean = subMode != 0

    private fun inRect(r: FloatArray, x: Float, y: Float) =
        x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]

    /**
     * 指针是否还在「CONTINUE ∪ 子层」里。CONTINUE 数据框是 (154,165,159,23)，
     * 实测文字下沿到 y≈193、而子层上沿 y=192，这里把 CONTINUE 框补到 193 让两块连起来。
     */
    fun inContinueOrSub(x: Float, y: Float): Boolean {
        if (x >= 154f && x <= 313f && y >= 165f && y <= 193f) return true
        return inRect(SUB_LAYER, x, y)
    }

    /** 子层里的按钮：load / quick load / null */
    fun subMenuHit(x: Float, y: Float): String? {
        if (inRect(SUB_LOAD, x, y)) return "load"
        if (inRect(SUB_QLOAD, x, y)) return "quick load"
        return null
    }

    /**
     * 切到某个标题状态（card / menu / …）；传 null 关闭标题，回到剧本。
     *
     * EX44（用户第 3 条："extra 退出到主界面时，是不重新加载主界面的"）：
     * fromExtra = true = **从 EXTRA 返回**。脚本里这条路和"首次进菜单"是两段不同的动画：
     *   · 首次：title_main_menu() 在 m_focus_initial == 1 时用 motion = "show"
     *     （override.nut:6577-6585）⇒ TITLEMENU/show **62 帧**（面板从 y=497 滑上来、五个标签
     *     34/38/42/46/50 依次淡入、图章缩放进场）—— 那才叫"重新加载主界面"；
     *   · 返回：m_focus_initial 已经是 0 ⇒ motion = m_next_mode == 0 ? "show3" : "show4"
     *     （override.nut:6575）⇒ TITLEMENU/show3 **31 帧**、7 层（与 normal 同一套层 = 原样淡回来）；
     *     而且 titleMenu() 对 cur == "extra" 直接复用 m_next_func（override.nut:6530-6533），
     *     不重建菜单对象 ⇒ 这就是"保持原实例"。
     * 所以返回时只播 show3，并且**保留 hoverLabel / titleParam / titleDy**（同一个实例的状态）。
     */
    // ===== EX370：TITLEMENU/hide（31 帧黑 wipe）=====
    // PC 的菜单→游戏不是硬切：`MotionPanelLayer.onProcess(result)` 先 `playMotion("hide")`
    // （`motionpanel.nut:5553-5564`），`TITLEMENU/hide` 自带 wipe 层（tex#000/0011，纯黑、zx30 zy17=全屏、
    // opa 0→255，31 帧）盖满屏之后才真正进游戏（`override.nut:6575` 那一带）。
    // EX406（用户："boot 播完进卡片会黑屏"）：影片层撤掉的那一刻，GL 必须**已经画出卡片**。
    // 这里记一帧"标题画面真的画出部件了"，MainActivity 用它当撤影片的条件。
    // EX408（用户："boot 时只把静态卡片画到视频后面，摩天轮和 start 的闪烁都不动，
    // 而且要在视频已经在播放时才画"）：`titleStatic=true` 时卡片按第 0 帧出图（不跑时间轴）。
    @Volatile private var titleStatic = false
    fun setTitleStatic(b: Boolean) { titleStatic = b }
    @Volatile private var titlePartsN = 0
    fun titleHasContent(): Boolean = titlePartsN > 0

    @Volatile private var titleHideT0 = 0L
    @Volatile private var titleHideCb: (() -> Unit)? = null
    fun titleHiding(): Boolean = titleHideT0 > 0L

    // ===== EX372：ISLA 徽章的 press 态（复核 P2-15）=====
    // PC `decideFunc()` 的 case 5（`override.nut:1965-1976`）：`panel.setVariable("select", 4)`（= press，26 帧爆闪）
    // 然后**空转 25 帧**才 `m_decide = true` 离场进房间。
    @Volatile private var islaPressT0 = 0L

    /** 按下 ISLA：只有「菜单 + 焦点在徽章上」才接受；返回 false = 没接手（按老路直接进房）。 */
    fun startIslaPress(): Boolean {
        if (titleState != "menu" || titleParam != 5) return false
        islaPressT0 = android.os.SystemClock.uptimeMillis()
        return true
    }

    /** 正在播 ISLA 的 press 态（26 帧 ≈ 433 ms）—— 这段时间菜单要继续出图。 */
    fun islaPressing(): Boolean = islaPressT0 > 0L

    /** 播 `TITLEMENU/hide`（31 帧）；播完回调 [onDone]。只有菜单态能播，返回 false = 没接手。 */
    fun startTitleHide(onDone: () -> Unit): Boolean {
        if (titleState != "menu") return false
        if (titleHideT0 > 0L) return true
        titleHideT0 = android.os.SystemClock.uptimeMillis()
        titleHideCb = onDone
        AppLog.i("Plamemo", "title: start TITLEMENU/hide (31f, PC onProcess)")
        return true
    }

    fun setTitle(state: String?, fromExtra: Boolean = false, focusIndex: Int = 2,
                 subOpen: Boolean = false, subSelIndex: Int = 0) {
        // EX420（审查遗留、用户拍板顺手修）：撤标题时把"这一帧标题画了多少"清零，
        // 否则 `titleHasContent()` 会残留上一次的 true（OP 场景最多少等一轮，不黑屏但不干净）。
        if (state == null) titlePartsN = 0
        islaPressT0 = 0L        // EX372：换屏/重开菜单时清掉 ISLA 的 press 态
        // 切标题/进游戏时清掉上一屏的弹窗（不播 hide），避免"EXTRA 退回菜单闪一下弹窗"
        if (dlgState != null) cancelDialog()
        // EX232：换屏时清粒子与发射器状态 —— trigger=1 的发射器才会在新屏重新触发一次
        if (state != titleState) resetParticles()
        // PC：title_extra( cancel ) → this.sysSave() → 写 save/0000（savesystem.nut:1424）。
        // 注意：sysSave 由调用方（MainActivity）在 **切标题之前** 主动触发；这里不能再回调，
        // 否则先出菜单、再弹保存框，顺序反了。
        if (titleDoc == null) titleDoc = runCatching {
            org.json.JSONObject(assets.open("title.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        val now = android.os.SystemClock.uptimeMillis()
        if (fromExtra && state == "menu") {
            titleState = state
            // EX46-②（用户："EXTRA 退回主界面还是有问题"）——上一版只播 `show3`，但**时钟仍从 0 起**，
            // 于是 show3 的 31 帧播完后 `elapsed` 只有 31 < 61，`steady()` 又接着从 t=31 播 `show`。
            // `show`（pm_title.json 的 TITLEMENU/show）里五个标签是 t=34/38/42/46/50 才淡入的 ⇒
            // 画面上就是"菜单淡进来 → 标签全没了 → 再一个一个冒出来"，也就是用户说的"还是有问
            // 题"。
            //
            // 脚本这条路径到底是"回到已有实例、不播动画"还是"播 show3"？逐句对过：
            //   · title_extra() 收到 cancel 时 `ret = "main_menu"`（override.nut:6663-6674）；
            //   · titleLoop 的 default 分支把返回值当下一站（application.nut:669-681）⇒ main() 里
            //     `cur = scene = "main_menu"`（L795-807），下一轮再进 titleLoop → titleCommand
            //     ("main_menu") → **title_main_menu()**（application.nut:578-590）；
            //   · 进 title_main_menu 时 `m_focus_initial` 已是 0 ⇒ motion = "show3"（6575-6585）——
            //     所以**确实要播 show3**（31 帧淡回来），不是"完全不播"；
            //   · 6530-6533 那条（cur == "extra" 时直接 `return this.m_next_func`）是 titleLoop 里
            //     `arg/cur` 交换后的另一条短路，走不到 EXTRA→菜单这一趟（那一趟是从 main_menu 再
            //     进 title_main_menu）。
            // 所以"播 show3 + 保持原实例状态"是对的；错的是**时钟从 0 起**：show3 的 31 帧播完
            // 后 elapsed 只有 31 < 61，steady() 又接着从 t=31 播 `show`。把起点前移过 `show`
            // 的总长（62 帧 ≈ 1033 ms，这里取 1100 ms 留余量）—— 之后 steady() 只走 normal。
            titleT0 = now - MENU_INSTANCE_AGE_MS
            // EX415（用户：「ISLA 按钮在从小屋回来后还是会闪一下」）：主菜单时钟前移了，但 ISLA 徽章的
            // `over` 子实例是这一拍才新建的 ⇒ 只有它从 t=0 淡入（日志 `isla dbg ... base/0017 opa=0.0→1.0`）。
            // 给它一个"已经播了 300 帧"的一次性偏置：回来时直接是稳态；等焦点离开 ISLA 就把偏置清掉，
            // 之后用户自己移过去时 over 动画照常从 0 播。
            // EX416：偏置值要落在 `bt_ISLA/over` **呼吸环最暗的相位** —— 该状态 60 帧一循环，
            // 两个 `bm:17` 的 `isla_hi` 环在 t=0 都是 opa 255（最亮），t=30 一个降到 ~125、一个 100。
            // 原来给 300（300 % 60 = 0）正好落在最亮帧 ⇒ 回来第一帧仍然"顶"一下（用户：「还是会闪」）。
            // EX416（用户：「ISLA 按钮还是会闪」）：实测回来第一帧 `isla dbg n=6` —— **两份**徽章同时在画：
            // 一份是这个状态新合成的（opa 1.0），另一份是进房间之前那个实例**还没死透**（opa 0.4~0.5，正在淡出）。
            // 所以除了给新实例一个年龄偏置，还要把旧的 ISLA 子树实例**清掉**（等效引擎里那棵子树被重建）。
            // EX419（用户：「over 呼吸开始一瞬间好像观察到两次变化」）：**不再给年龄偏置**。
            // 偏置 30 等于把徽章直接塞到呼吸中段（环 A 已在变暗），随后 A 又淡到 0、59→60 再弹回最亮 ——
            // 一进菜单就看到"变暗 + 变亮"两次变化。现在让它和 PC 一样**从 t=0 起播**（t=0 就是最亮，
            // 之后线性淡出），只保留"清掉旧子树实例"（那条是修双份残影的，和呼吸相位无关）。
            // EX419（用户：「ISLA 回菜单消失再出现」）：**层名写错了** —— 数据里徽章的实例层叫 `isla`
            // （`TITLE_MENU_BASE/normal` 的 layer[1]：label=isla、src=bt_ISLA），而实例 key 是由
            // **层 label 链**拼的（`sample()` 的 `p2 = path + "/" + L.label`），所以传 "bt_ISLA" 一次都
            // 匹配不上：旧实例从来没被清掉（实测回来那 ~11 帧 `isla dbg n=6`，多出的一份 base 卡在 opa 0），
            // 之前 `setInstanceBias("bt_ISLA", …)` 同样从未生效。这里改成真实层名 `isla`。
            motion()?.resetInstancesUnder("isla")
            // EX366（复核 P1-6 剩余半条）：PC 从 LOAD/QUICKLOAD 回菜单是 **mode=1（子层仍展开）+ show4**
            // （\`title_main_menu\`：\`_motion = m_next_mode == 0 ? "show3" : "show4"\`，override.nut:6575）。
            // 这里先做到"回来时子层是展开态、光标停在对应子项"；show4 的 31 帧入场动画还没接（见文档）。
            subMode = if (subOpen) 1 else 0
            subF0 = if (subOpen) -1000f else -1f
            subSel = if (subOpen) subSelIndex else 0
            menuReturnT0 = now
            // 高亮落在哪一项：**不是"保留原值"，而是脚本算出来的值** ——
            //   override.nut:2097      exitFunc() → m_owner.m_next_focus = this.m_focus（退出那一刻的项）
            //   override.nut:1835-1839 TitleMenuFunction 构造 → m_focus = m_next_focus; m_mode = m_next_mode
            //   override.nut:1852-1855 InitBG() → _panel.setVariable("param", m_focus)
            // 从 EXTRA 退出 ⇒ m_next_focus = 2（"extra" 那一行，TitleMenuFunction.exitFunc 的 case 2）
            // ⇒ 回来时粉色光标/`param` 必须落在第 3 项。以前"啥都不动"，只有在"进 EXTRA 前刚好停在
            // EXTRA 行"时才对；从别的入口（读档/调试）进来就会错位。
            // EX364（巡检 P2-2：关 CONFIG/HELP 后粉线仍停在 EXTRA）：焦点由**调用方**告知刚关闭的面板，
            // 默认 2=EXTRA（历史行为）。PC 的 exitFunc 把 m_next_focus 设成"退出那一刻的项"
            // （override.nut:2097 / 1835-1839），所以 config=3、help=4、isla 徽章=5。
            titleParam = focusIndex
            hoverLabel = when (focusIndex) {
                0 -> "new game"; 1 -> "continue"; 2 -> "extra"
                3 -> "config"; 4 -> "help"; 5 -> "isla"
                else -> "extra"
            }
            // EX46-②：**白色卡片层（TITLE_BG）从 EXTRA 回来时不存在**。
            // 脚本：卡片是 TitleScreenUI.InitBG() 建的 `m_objBg`（TITLE_BG/normal，见 2206-2220），
            //   · 点 START 离开卡片时 `titleMenu` 只在 ret != "main_menu" 时销毁它（6557-6561），
            //     ret 就是 "main_menu" ⇒ 卡片**先留着**，`title_main_menu` fork 的
            //     `thread_title_menu()` 等 30 帧再析构（6460-6472）——那 30 帧正好是 `show` 把菜单
            //     推上来的前 31 帧，t=31 `tmenu_bg`（夜景底）出现时卡片刚好消失；
            //   · 而离开菜单去 EXTRA 时 `title_main_menu` 的收尾已经把它析构了（6596-6600）。
            // 所以"从 EXTRA 回来"这一趟底下是**空的**，show3 是在空背景上把自己淡进来；
            // 我们原来照常画 stop+normal 两层 ⇒ 用户看到的是"白底/PRESS START 闪一下再被菜单盖住"。
            menuCardVisible = false
            AppLog.i("Plamemo", "setTitle menu（从 EXTRA 返回：复用实例，TITLEMENU/show3 31f，" +
                "跳过 show；param=2/hover=extra（脚本 1835-1839/1852-1855/2097）titleT0=-" +
                MENU_INSTANCE_AGE_MS + "ms）")
            return
        }
        titleState = state
        titleT0 = now
        titleDy = 0f
        subMode = 0; subF0 = -1f; subSel = 0
        menuReturnT0 = 0L
        menuCardVisible = true      // EX46-②：走卡片屏这条路时，白色卡片层是存在的
        // 原版进菜单时总有一项是高亮的：默认停在第一项
        hoverLabel = if (state == "menu") "new game" else null
        // 2026-11-09（交叉检查·可疑 7）：`titleParam` 是 TITLE_MENU_BASE 的粉条光标参数，
        // 以前只在 fromExtra 分支和 hover 里写、这里不清 ⇒ 重开菜单时粉条停在上一轮 hover 的行，
        // 和 hoverLabel="new game" 不一致。重开菜单时归一到第 0 项。
        if (state == "menu") titleParam = 0
        AppLog.i("Plamemo", "setTitle " + state + " doc=" + (titleDoc != null) +
            " states=" + (titleDoc?.optJSONObject("states")?.length() ?: -1))
    }

    // ---------------- 系统对话框（pc pm_dialog 图集；启动时的「读文档」弹窗就是它） ----------------
    @Volatile private var dlgState: String? = null
    @Volatile private var dlgText: String = ""
    @Volatile private var dlgT0 = 0L
    /** EX551：文字透明度缓存（窗没采到的帧沿用上一次；开弹窗时清零） */
    @Volatile private var dlgTextAlpha = 0f
    /** 退场动画的起点（>0 表示正在播 `hide`，播完自动清 dlgState） */
    @Volatile private var dlgHideAt = 0L
    /** 允许在标题层画（EXTRA 退出时的 DIALOG_SAVING/SAVE_FAILED 要盖在主菜单上） */
    @Volatile private var dlgOnTitle = false
    /** EXTRA 退出到标题时的回调（PC 的 title_extra cancel → sysSave） */
    @Volatile var onExtraExit: (() -> Unit)? = null
    private var dlgDoc: org.json.JSONObject? = null
    private val dlgPageTex = HashMap<String, Int>()
    private val dlgPageSize = HashMap<String, Pair<Int, Int>>()

    /**
     * 显示一个对话框状态（NOTIFY_normal / OK_normal / YESNO_normal…）；text 为空就只画框。
     *
     * [replay] = false 时**不重播 show**：引擎同一次 dialog.show 里换文字（启动第二个弹窗
     * DIALOG_SAVE_NOTICE → DIALOG_LOADING）是原地换文本，不是再弹一次。
     */
    /** EX333：`--ei dlgtest 1` 时把所有弹窗文案换成一条超长文本（验证自动折行） */
    @Volatile private var dlgTestText: String? = null
    fun setDialogTestText(t: String?) { dlgTestText = t }

    fun setDialog(state: String?, text: String = "", replay: Boolean = true, onTitle: Boolean = false) {
        if (dlgDoc == null) dlgDoc = runCatching {
            org.json.JSONObject(assets.open("pm_dialog.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        dlgState = state
        dlgText = dlgTestText ?: text
        dlgOnTitle = onTitle
        if (replay || dlgHideAt > 0L) {
            dlgT0 = android.os.SystemClock.uptimeMillis()
            dlgTextAlpha = 0f      // EX551：新弹窗从"无字"开始，等 window 出现才淡入
        }
        dlgHideAt = 0L
        AppLog.i("Plamemo", "setDialog " + state + " text=" + text + " doc=" + (dlgDoc != null) +
                " replay=" + replay)
    }

    // ===== EX335：YESNO 弹窗（带按钮 + 返回值）=====
    // 原版出处：`override.nut:2737 setDefaultValue()`（CONFIG 的 Y 键）→ `::Application.askInitConfig()`
    // → `savesystem.nut:735 askInitConfig()` → `this.confirm("YESNO_INIT", "no")` ⇒ YESNO 弹窗、**初始光标在「いいえ」**。
    // 数据：YESNO/normal 里 `bt_maru` 在 coord(-105,86)、`bt_batu` 在 coord(106,86)，按钮图标 194×50（0001 off / 0002 on），
    // 都靠嵌套 `select` 参数切换（0=off、1=on）。命中框按 194×50 的 1.05/1.15 倍放大一点，手指好点。
    @Volatile private var dlgYesNo = false
    // EX402（用户："弹窗最开始打开的时候按钮应该都没有状态，点哪个出现状态后再消失"）：
    // -1 = 都不选中（初始）；0 = はい(maru)；1 = いいえ(batu)。
    @Volatile private var dlgFocus = -1
    // EX405（用户："是/否从白变蓝有动态效果，目前没看到；从蓝变白也没看到"）：
    // 补间**在数据里**：`bt_yes/select` 是 0..4 的离散查表（off/on/over/out/press），
    // 而 `bt_yes/over` = `confirm_btn_on` 的 opa 0→255（10 帧 ≈167 ms）、`bt_yes/out` = opa 255→0（21 帧 ≈350 ms）。
    // 所以"选中"要喂 2（over）、"离开"要喂 3（out），让状态自己的时间轴做补间。
    @Volatile private var dlgSelYes = 0f
    @Volatile private var dlgSelNo = 0f
    @Volatile var onDialogResult: ((Int) -> Unit)? = null   // 1 = はい、0 = いいえ
    /** EX614（F1-2）：弹窗按钮被点（dialogPick，1=はい/0=いいえ），供 MainActivity 播 sysse ok */
    @Volatile var onDialogSe: ((Int) -> Unit)? = null

    fun dialogYesNoOpen(): Boolean = dlgYesNo && dlgState != null && dlgHideAt == 0L
    /** EX544：**任何**弹窗（YESNO / NOTIFY / OK）开着都算模态 —— 底层面板不能再收点击 */
    fun dialogOpen(): Boolean = dlgState != null

    /** 打开一个 YESNO：`focusNo=true` 时光标默认在「いいえ」（原版 `confirm(text, "no")` 的行为） */
    fun setDialogYesNo(textKey: String, focusNo: Boolean, onResult: (Int) -> Unit) {
        if (dlgState != null) { AppLog.i("Plamemo", "setDialogYesNo: 已有弹窗，忽略 " + textKey); return }
        onDialogResult = onResult
        dlgFocus = -1                              // EX402：初始不选中任何一颗（PC 的 focus 是鼠标位置，触屏没有）
        dlgSelYes = 0f; dlgSelNo = 0f              // EX405：两颗都 off（无蓝底）
        dlgYesNo = true
        setDialogKey("YESNO_normal", textKey, onTitle = true)
        AppLog.i("Plamemo", "setDialogYesNo " + textKey + " focus=" + (if (focusNo) "no" else "yes"))
    }

    /** `--ei dlgprobe 1`：打印按钮命中框（EX360 取证用） */
    @Volatile private var dlgProbe = false
    fun setDialogProbe(v: Boolean) { dlgProbe = v }

    /**
     * 手指容差（舞台 px）：PC 是**鼠标**，`layer.contains` 判的就是按钮贴图本身（舞台 146×38）；
     * 手指按不进去，所以四周各留 4 舞台 px（≈8 设备 px）。这是移动端唯一的有意偏离。
     */
    private val DLG_TAP_SLOP = 4f

    /**
     * 弹窗按钮的命中框（960×544 舞台坐标）→ (result, rect)。
     *
     * PC 的链路（`work/script_src/motionpanel.nut`）：
     * `checkMouseMove` → `button.checkMouseMove(x,y)` → `checkContains` → `owner.getLayer(layname).contains(x,y)`
     * （3689–3727 行）；按钮的**层名与返回值**写在 `pm_dialog` 的 motioninfo 里：
     * `{type:"button", name:"yes", layer:"bt_maru", result:1}`、`{name:"no", layer:"bt_batu", result:0}`
     * （`ConfirmDialog.confirm` → `MotionPanelLayer.open`，见 `confirmdialog.nut:51-73`）。
     *
     * 这两层在 `YESNO/normal` 的落点是 coord **(-105,86)** / **(106,86)**（1280×720 画布、原点在中心），
     * 子对象 `bt_yes|bt_no/off` 画的是 194×50 的按钮底（0001）；按 `960/1280` 缩进舞台后
     * **正好等于**扁平数据 `pm_dialog.json` 的 `states[YESNO_normal]` 里 `confirm_btn_off` 那两条
     * dst 矩形（329..475 / 487..633，y 316..354）—— 2026-11-14 用真机截图逐像素核对过。
     * 所以这里**直接读扁平数据的 dst 矩形**（不手写坐标）；off/on 两条同位置，按 x 去重。
     * 单按钮（OK）⇒ 一律 yes(1)。
     */
    private fun dialogButtonRects(): List<Pair<Int, FloatArray>> {
        val doc = dlgDoc ?: return emptyList()
        val states = doc.optJSONObject("states") ?: return emptyList()
        val arr = states.optJSONArray(dlgState ?: "")
            ?: states.optJSONArray("YESNO_normal") ?: return emptyList()
        val uniq = ArrayList<FloatArray>(2)
        for (i in 0 until arr.length()) {
            val q = arr.optJSONArray(i) ?: continue
            if (!q.optString(10, "").startsWith("confirm_btn")) continue
            val bx = q.optDouble(5, 0.0).toFloat(); val by = q.optDouble(6, 0.0).toFloat()
            val bw = q.optDouble(7, 0.0).toFloat(); val bh = q.optDouble(8, 0.0).toFloat()
            if (bw <= 0f || bh <= 0f) continue
            if (uniq.none { kotlin.math.abs(it[0] - bx) < 1f }) uniq.add(floatArrayOf(bx, by, bx + bw, by + bh))
        }
        uniq.sortBy { it[0] }
        if (uniq.size >= 2) return listOf(Pair(1, uniq[0]), Pair(0, uniq[1]))
        return uniq.map { Pair(1, it) }
    }

    /** 点在哪颗按钮上：1 = はい、0 = いいえ、-1 = 不是按钮（PC 只认按钮层，见 [dialogButtonRects]） */
    fun dialogHitResult(x: Float, y: Float): Int {
        if (!dialogYesNoOpen()) return -1
        val rects = dialogButtonRects()
        if (rects.isEmpty()) {
            AppLog.i("Plamemo", "dialog hit: 弹窗数据里没有按钮矩形（state=" + dlgState + "）")
            return -1
        }
        if (dlgProbe) AppLog.i("Plamemo", "dialog rects: " + rects.joinToString("  ") {
            (if (it.first == 1) "yes" else "no") + "=" +
                it.second[0].toInt() + "," + it.second[1].toInt() + " " +
                (it.second[2] - it.second[0]).toInt() + "x" + (it.second[3] - it.second[1]).toInt()
        })
        for ((res, r) in rects) {
            if (x >= r[0] - DLG_TAP_SLOP && x <= r[2] + DLG_TAP_SLOP &&
                y >= r[1] - DLG_TAP_SLOP && y <= r[3] + DLG_TAP_SLOP) return res
        }
        return -1
    }

    /** 按钮被点：回调结果 + 播 hide */
    private val dlgHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun dialogPick(r: Int) {
        if (dlgHideAt > 0L) return          // EX398：退场中重复点/按键不再派发
        onDialogSe?.invoke(r)               // EX614（F1-2）：弹窗按钮决定 → sysse ok（PC change 无 seid ⇒ "ok"）
        val cb = onDialogResult
        onDialogResult = null
        // EX402（用户："点哪个出现状态后再弹窗消失"）：先把选中态摆到被点的那一颗，
        // 停 180 ms（≈11 帧）让人看见蓝色 `on` 态，再开始播 hide。
        dlgFocus = if (r == 1) 0 else 1
        // 被点那颗走 over（白→蓝，10 帧）；另一颗若原来亮着就走 out（蓝→白，21 帧）
        val yesWas = dlgSelYes >= 1f
        val noWas = dlgSelNo >= 1f
        if (r == 1) {
            dlgSelYes = 2f
            dlgSelNo = if (noWas) 3f else 0f
        } else {
            dlgSelNo = 2f
            dlgSelYes = if (yesWas) 3f else 0f
        }
        // 260 ms 让"白→蓝"的 `over` 补间（10 帧）走完，再整窗淡出。
        // ⚠️ 试过在 260 ms 处切 `out`(3) 做"蓝→白"：实测整颗按钮会消失 —— 见 docs/弹窗系统.md，
        // 原因同样是"嵌套实例时钟超过该状态的 lastTime"。暂不启用，先让白→蓝的补间可见。
        // EX407（用户："能不能一变蓝的时候弹窗就收起"）：原来 300 ms 是为了看清补间；
        // 现在只留 90 ms（≈5 帧，蓝色刚起来）就开始 hide，蓝底会跟着窗口一起淡出。
        // EX411（用户实测："白变蓝的时间很短，不可能 167 ms，而且肉眼还有一段停留"）：
        // 数据上的 `over` 是 10 帧，但实机看起来蓝是**立刻**就满的（实例时钟只跑了一两帧就到位），
        // 所以延时收到 **60 ms**，让"变蓝 → 收起"连着发生、不要有停留。
        dlgHandler.postDelayed({ if (dlgState != null && dlgHideAt == 0L) clearDialog() }, 60L)
        // EX398：**不**在这里清 dlgYesNo —— 退场这 0.5 s 里还要靠它喂按钮的 `select`，
        // 否则一点下去蓝框立刻没了、窗口还在（用户："选中状态要和选项一起消失"）。
        // 由 drawDialog 在 hide 播完那一帧清（其余路径 cancelDialog() 会清）。
        AppLog.i("Plamemo", "dialog pick " + r + "（先亮 " + (if (r == 1) "是" else "否") + " 180ms 再 hide）")
        cb?.invoke(r)
    }

    /** 立刻取消弹窗（**不播 hide**）——切标题/EXTRA/读档时用，避免上一屏的弹窗残留一帧 */
    fun cancelDialog() {
        cfgConfirmRestore = false
        cancelYesNo()               // 弹窗消失时一并作废 YESNO 确认态
        if (dlgState != null) AppLog.i("Plamemo", "cancelDialog " + dlgState)
        dlgState = null
        dlgHideAt = 0L
        dlgText = ""
        dlgOnTitle = false
    }

    /** 点掉弹窗：先播数据里的 `hide`（29 帧 / 483 ms），播完由 drawDialog 自己清掉 */
    fun clearDialog() {
        if (dlgState != null && dlgHideAt == 0L) dlgHideAt = android.os.SystemClock.uptimeMillis()
        if (dlgState == null) { dlgText = "" }
    }

    /**
     * 按 PC 的系统文本键显示对话框（config/text.psb 的 DIALOG_SAVING / DIALOG_READING …）。
     * 文本里的 %C 是颜色前缀、$S 是存储名占位，这里都处理掉。
     */
    // EX388（用户："那个词在代码哪里，是セーブデータ"）：`$S` 的替换词来自 PC 的
    // `init.psb` → `saveSystem.BACKUP_DIALOG = "システムデータ"` / `BACKUP_GAMEDIALOG = "セーブデータ"`，
    // 由 `savesystem.nut:2643` 的 `dialog = segment.dialogName` 传进 `text.nut:35` 的 `$S` 替换。
    // 以前这里写死中文「游戏数据」⇒ 弹窗变成「游戏数据を要读取吗？」。
    // （`val` 在类里不能用 const，直接当只读属性）

    /**
     * EX437：PC 的文本管线是 **两段**（EX435/EX436 取证）：
     *   PSB 原文 --format(text, arg)--> "--TextRender 标记层--> 屏幕
     * · `%%` 是 **printf 的转义**（`savesystem.nut:3480` 用 `this.format(getSystemText("DIALOG_NO_HDD_SPACE"), kb)`），
     *   折成字面 `%` 后**再**被标记层当 `%C` 解析；渲染器层本身没有 `%%` 转义
     *   （`0x40306A` 里 `%`+`%` 越界 → `0x403A06` 默认分支 = 跳到 `;`/串尾）。
     * · `%d` 由同一处 `format()` 用参数吃掉，标记层永远读不到它。
     * 数据侧只有 `DIALOG_NO_HDD_SPACE` 一条是 `%%C…%d…`（其余 71 条是单 `%C`）。
     */
    private fun pcFormat(s: String, num: Int? = null): String {
        var t = s.replace("%%", "\u0001")
        if (num != null) t = t.replace("%d", num.toString())
        return t.replace("\u0001", "%")
    }

    fun setDialogKey(state: String, key: String, sub: String = dataName(true), onTitle: Boolean = false) {
        var t = pcFormat(sysText(key))
        if (t.startsWith("%C")) t = t.substring(2)
        t = t.replace("\$S", sub)
        // EX580：text.nut:28-55 —— $R/$E 只在 save/load 失败弹窗里出现；我们的写盘走内部存储，
        // 没有 PC 的 HRESULT/result 上下文 ⇒ 用 0/00000000 占位，至少不把裸标记显示给玩家。
        if (t.contains("\$R")) t = t.replace("\$R", "0")
        if (t.contains("\$E")) t = t.replace("\$E", "00000000")
        val oldObj = dlgState?.substringBeforeLast('_')
        val newObj = state.substringBeforeLast('_')
        // 同一个窗口对象、且没在退场 ⇒ 原地换文本，不重播 show
        val same = dlgState != null && dlgHideAt == 0L && oldObj == newObj
        setDialog(state, t, replay = !same, onTitle = onTitle)
    }

    /** EX395：直接给**成品文案**（不走文本表/占位符）。用于同一键在不同数据上要不同措辞的场合，
     *  例如 `DIALOG_SAVE_FAILED` 系统数据说「系统数据保存失败」、游戏内存档说「存档数据保存失败」。 */
    fun setDialogText(state: String, text: String, onTitle: Boolean = false) {
        val oldObj = dlgState?.substringBeforeLast('_')
        val newObj = state.substringBeforeLast('_')
        val same = dlgState != null && dlgHideAt == 0L && oldObj == newObj
        setDialog(state, text, replay = !same, onTitle = onTitle)
    }

    private var sysTextTable: org.json.JSONObject? = null
    private var sysTextOverride: org.json.JSONObject? = null

    // EX393（用户定案：完全汉化 + "$S 分两句"）：`systemtext.override.json` 只放需要替换的条目，
    // 运行时优先取它、取不到再回落到 PC 原表（`systemtext.json`，由 bake_text.js 烘出）。
    // `--ei jptext 1` 关掉 override ⇒ 回到 PC 原文 + 日文数据名，方便对照。
    @Volatile private var sysTextUseOverride = true
    fun setSysTextOverride(b: Boolean) { sysTextUseOverride = b }

    /** `$S` 的替换词：汉化模式用中文，`--ei jptext 1` 用 PC 的 セーブデータ / システムデータ。 */
    fun dataName(game: Boolean): String = if (sysTextUseOverride) {
        if (game) "存档数据" else "系统数据"
    } else {
        if (game) "セーブデータ" else "システムデータ"
    }

    private fun sysText(key: String): String {
        if (sysTextTable == null) sysTextTable = runCatching {
            org.json.JSONObject(assets.open("systemtext.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        if (sysTextUseOverride) {
            if (sysTextOverride == null) sysTextOverride = runCatching {
                org.json.JSONObject(assets.open("systemtext.override.json").bufferedReader().use { it.readText() })
            }.getOrNull()
            val ov = sysTextOverride?.optString(key, "")
            if (!ov.isNullOrEmpty()) return ov
        }
        return sysTextTable?.optString(key, key) ?: key
    }

    private fun dlgPage(name: String): Int {
        dlgPageTex[name]?.let { return it }
        return try {
            val bmp = assets.open("webp/motion/pm_dialog.psb.m/" + name + "-texture.webp")
                .use { BitmapFactory.decodeStream(it) } ?: return 0
            dlgPageSize[name] = bmp.width to bmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            dlgPageTex[name] = id[0]
            id[0]
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "dialog page fail " + name + ": " + e)
            0
        }
    }

    /** `--ei dlgfrz N`：把弹窗退场钉在第 N 帧（EX397：验"按钮跟窗口一起消失"用；-1 = 正常） */
    @Volatile private var dlgFrz = -1f
    fun setDialogFreeze(f: Float) { dlgFrz = f }
    /** `--ei btnfont 1`：是/否标签改用字体重画（EX399 验"贴图标签被裁"） */
    // EX400：用户确认"大小调到一样就行" ⇒ 字体重画**默认开**（`--ei btnfont 0` 可回退到图集贴图）
    @Volatile private var dlgBtnFont = true
    fun setDialogBtnFont(b: Boolean) { dlgBtnFont = b }

    /** EX399: 用字体重画 YESNO 的两个标签（--ei btnfont 1 的 A/B 路径）。 */
    private fun drawDialogButtonLabels(k: Float, dyOff: Float, alpha: Float) {
        if (alpha <= 0.004f) return
        val rects = dialogButtonRects()
        if (rects.isEmpty()) return
        for ((res, r) in rects) {
            val txt = if (res == 1) "是" else "否"
            // 白字只跟"这颗当前是不是蓝底"走：over(2)/on(1)/press(4) 是蓝底；off(0)/out(3) 用深色
            val code = if (res == 1) dlgSelYes else dlgSelNo
            val sel = code >= 0.5f && code <= 2.5f || code >= 3.5f
            val c = if (sel) 1f else 0.17f
            val w = textWidth16(txt)
            val cx = (r[0] + r[2]) / 2f
            val cy = (r[1] + r[3]) / 2f
            // EX400（用户："这个字大小明显变小，调到一样就行"）：贴图标签是 21 画布 px 高
            // （≈15.75 舞台 px）；字体重画原来乘 k=0.75 ⇒ 16×0.75=12 px，明显小一号。
            // 这里改成 **scale=1.0**（16 px，青 0.25 px），并按字形高度重新居中。
            val fs = 1.05f   // EX404：16×1.05 ≈ 16.8 px（贴图 15.75 px；比正文 20.3 px 小一号）
            drawTextRun(fontCodes16, "textfont16", txt, cx - (w * fs) / 2f, cy - 8f * fs, c, c, c, alpha, fs)
        }
    }

    private fun drawDialog() {
        val st = dlgState ?: return
        // 走统一的 motion 渲染：pm_dialog 的 canvas 是 1280×720，按 960/1280 缩进舞台并垂直居中，
        // 不再用各面板自己写死的 0.75。dlgState 形如 "NOTIFY_normal" → 对象 NOTIFY / 状态 normal。
        val us = st.lastIndexOf('_')
        val dobj = if (us > 0) st.substring(0, us) else st
        val dstate = if (us > 0) st.substring(us + 1) else "normal"
        val now = android.os.SystemClock.uptimeMillis()
        // 出场/退场按数据播：`NOTIFY/show` = 35 帧（583 ms，back 淡入 + 窗口弹出），
        // `NOTIFY/hide` = 29 帧（483 ms）。之前是自造的 160 ms 整体淡入。
        var dstate2 = dstate
        var dt = 0f
        if (dlgHideAt > 0L) {
            // EX544（子代理源码审计 work/_dlg_src_report.md）：引擎 tick = **60/秒**
            // （sound.nut:105 `suspend(time*60/1000)`、motionpanel.nut:297/3853 毫秒→帧 ×60/1000），
            // 弹窗 show 35f = **583ms**、hide 29f = **483ms**。EX543 的 ×0.5 让弹窗慢了一倍，已回退。
            // EX548（自审）：这行残留了 EX543 的 ×0.5 ⇒ 弹窗**出现 583ms、消失 967ms**，两边不一致。
            // 审计结论是 60fps 基（hide 29f = 483ms），已去掉 ×0.5。
            dt = framesSince(dlgHideAt).coerceAtLeast(0f)
            if (dlgFrz >= 0f) dt = dlgFrz          // EX397：钉帧取证（不影响正常流程，默认 -1）
            dstate2 = "hide"
            if (dt > 30f) {
                dlgState = null; dlgHideAt = 0L
                // EX398：退场播完才作废"是/否"身份（退场期间要保持选中蓝框）
                dlgYesNo = false; onDialogResult = null
                return
            }
        } else {
            dt = framesSince(dlgT0).coerceAtLeast(0f)   // EX550：环缓冲偶发算出 -1/-2，采样负时间会取到奇怪帧
            val names = motion("pm_dialog")?.stateNames(dobj) ?: emptyList()
            dstate2 = if (dt < 35f && names.contains("show")) "show" else "normal"
        }
        val fadeIn = 1f
        // EX551（用户：「title 弹窗先弹出字再弹出弹窗」）：以前这里是局部 `var textAlpha = 1f`，
        // 而下面只在采到 window 时才更新它 ⇒ show 的前几帧没有 window，字就以满 alpha 先画出来了。
        // 改成字段：开弹窗（setDialog replay）时清零，之后**只有**采到 window 才更新（点按钮那帧不丢值）。
        var textAlpha = dlgTextAlpha
        val mdoc = motion("pm_dialog")
        val k = 960f / (mdoc?.w ?: 1280f)
        val dyOff = (544f - (mdoc?.h ?: 720f) * k) / 2f
        if (mdoc != null && mdoc.hasObject(dobj)) {
            if (dlgDbg++ < 3) AppLog.i("Plamemo", "drawDialog(motion) " + dobj + "/" + dstate2 + " t=" + dt.toInt() + " text=" + dlgText)
            // EX335：YESNO 的两颗按钮靠嵌套 `select` 切 on/off（数据 bt_no/bt_yes 的 select 状态机）
            // 键名两种写法都喂：外层层名 `bt_maru/bt_batu` 与嵌套对象名 `bt_yes/bt_no`
            // （数据里 content 是 `src=bt_yes/bt_no, icon=select`，嵌套实例的参数前缀到底是哪个没在 CONFIG 那边验证过）
            val fy = dlgSelYes
            val fn = dlgSelNo
            // 关键：嵌套实例的参数要走 `layerParam`（CONFIG 滑条的 `value` 就是这么喂的、已验证有效），
            // 只喂 `layerVars` 对它不起作用。
            val btnParam = if (dlgYesNo)
                mapOf("bt_maru" to mapOf("select" to fy), "bt_batu" to mapOf("select" to fn))
            else emptyMap()
            // EX398：**不要**再传 `instRoot = "pm_dialog"` —— 那样 YESNO 的按钮实例时钟会跨状态累积，
            // 一旦超过 `bt_yes/select` 自己的 lastTime(=5) 就取不到 content，整颗按钮从画面消失
            // （实测 hide t=6：`parts=2`，只有 back+window）。用默认的 `对象/状态` 当根即可，
            // `select` 参数本来就按值映射到帧（0=off / 1=on），不依赖实例时钟。
            val prevParts = lastDialogParts
            var parts = if (btnParam.isEmpty())
                mdoc.parts(dobj, dstate2, dt, mapOf<String, Float>("select" to 0f, "disable" to 0f))
            else mdoc.partsWithVars(dobj, dstate2, dt, mapOf<String, Float>("select" to 0f, "disable" to 0f),
                emptyMap(), emptyMap(), clock = dt, layerParam = btnParam)
            // EX544（用户：「弹窗点击选项时会闪烁」）：`YESNO/hide` 末段数据整层结束（parts 为空），
            // 我们就会**空画一帧**（弹窗瞬间消失再没有）—— 看起来是闪。这里用上一帧冻住。
            if (parts.isEmpty() && prevParts.isNotEmpty() && dlgHideAt > 0L) {
                drawMotionParts("pm_dialog", prevParts, k, dyOff, 1f)
                return
            }
            lastDialogParts = parts
            if (dlgYesNo && dlgDbg < 12) {
                AppLog.i("Plamemo", "dlgYesNo focus=" + dlgFocus + " parts=" +
                    parts.joinToString(",") { it.label + ":" + it.icon })
            }
            // 文字必须跟 **window 的 show/hide 时间轴**绑定（不是 back 的 64/255）：
            //   show 0..5f 窗口 opa=0（文字不能先浮出来），6f 起窗口弹出；
            //   hide 0..18f 窗口还在，18..28f 缩小/淡出，28f 后文字必须消失。
            // 只看 parts 的 opa 不够：窗口在 t=0 可能还没有任何 part。
            // EX334（用户："字和弹窗没同步"）：文字的透明度**跟着 window 层的实际 opa 走**，不要按帧号猜。
            // 数据里 NOTIFY/show 的 window 是：t=6 出现但 **opa=0**、t=18 仍 opa=0（只是把 zy 从 1.2 缩回 1）、
            // t=21 才 **opa=255**（mask 0 = 没写 opa）⇒ 窗口其实在 **18~21 帧这 3 帧里弹出来**。
            // 以前我们写"dt≥6 就把文字放出来"，于是文字比窗口早 12 帧出现。
            // hide 同理：窗口 18~28 帧缩到 zy=0.5、opa→0，文字必须一起淡，而不是到 28 帧才一下消失。
            val winPart = parts.lastOrNull { it.label == "window" }
            // EX545（用户：「弹窗不闪了，但变成字在点击选项时闪烁」）：点按钮那一帧 select 参数变，
            // 重新采样时这一帧可能没有 window ⇒ 以前 `?: 0f` 把 textAlpha 归零 ⇒ **字闪一帧**。
            // 现在：取不到 window 就**沿用上一帧**的 textAlpha（不归零）。
            if (winPart != null) dlgTextAlpha = winPart.opa.coerceIn(0f, 1f)
            textAlpha = dlgTextAlpha
            // winOpa：本帧窗口的实际不透明度；窗口这一帧没采到时用 textAlpha（= 上一帧值）兜底
            val winOpa = winPart?.opa?.coerceIn(0f, 1f) ?: textAlpha
            // EX398（用户两轮反馈："选项提前几帧消失；希望绑在弹窗的**形变**上，选中蓝框也一起消失"）：
            // **数据里按钮层在 hide 的 t≈15 就整层结束了**（`bt_maru` 只有 t=0 / t=14 / 终止帧 t=15），
            // 所以我们前一轮"只把 opa 改成 window 的 opa"根本救不了 —— t>15 采出来连部件都没有。
            // 现在改成**自己重建**按钮：退场期间从同一对象的 `normal` 态按同一处矩形取按钮子树
            // （`select` 仍按 dlgFocus 喂，所以蓝色选中态还在），再把它们按窗口当帧的纵向缩放 rel
            // 绕窗口中心一起缩、透明度一起淡 ⇒ 视觉上"按钮贴在窗口上、被同一段形变带走"。
            // show 不动（数据里按钮本来就晚出，t=20 起）；NOTIFY/OK 没有 confirm_btn，自然跳过。
            var btnN = 0
            if (dlgHideAt > 0L && winPart != null) {
                val rects = dialogButtonRects()
                if (rects.isNotEmpty()) {
                    val mut = ArrayList(parts)
                    fun inBtn(p: MotionDoc.Part): Boolean {
                        val px = p.cx * k
                        val py = p.cy * k + dyOff
                        return rects.any { (_, r) ->
                            px >= r[0] - 2f && px <= r[2] + 2f && py >= r[1] - 2f && py <= r[3] + 2f
                        }
                    }
                    mut.removeAll { inBtn(it) }          // 摘掉数据里那两颗（会提前消失）
                    // `instRoot` 必须换一个**没用过的**键：嵌套实例的时钟是"内容没变就接着走"
                    // （instanceClock），拿 show/normal 那套 key 再来采样会得到负的 instT ⇒ 整颗按钮被跳过
                    // （实测：clock=0 采样 normal 只有 4 个部件、少了「是」）。用独立 root ⇒ 新实例、t=0。
                    val rawBtn = if (btnParam.isEmpty()) emptyList()
                        else mdoc.partsWithVars(dobj, "normal", 0f,
                            mapOf<String, Float>("select" to 0f, "disable" to 0f),
                            emptyMap(), emptyMap(), clock = dt, instRoot = "pm_dialog/hidebtn",
                            layerParam = btnParam)
                    if (dlgProbe) {
                        val pp2 = mapOf<String, Float>("select" to 0f, "disable" to 0f)
                        val nPlain = mdoc.parts(dobj, "normal", 0f, pp2)
                        val nVars = mdoc.partsWithVars(dobj, "normal", 0f, pp2, emptyMap(), emptyMap(), clock = 0f)
                        AppLog.i("Plamemo", "dlgBtnProbe yesNo=" + dlgYesNo + " btnParam=" + btnParam.size +
                            " raw=" + rawBtn.size + " plainNor=" + nPlain.size + " varsNor=" + nVars.size +
                            " :: " + nVars.joinToString(",") { it.label + "/" + it.icon + "@" + it.cx.toInt() + "," + it.cy.toInt() })
                    }
                    val btnParts = rawBtn.filter { inBtn(it) }
                    btnN = btnParts.size
                    val rel = winPart.sy.coerceIn(0.2f, 1.5f)
                    val wyC = winPart.cy
                    for (p in btnParts) {
                        p.cy = wyC + (p.cy - wyC) * rel
                        p.sy *= rel
                        p.opa = winOpa
                        mut.add(p)
                    }
                    parts = mut
                }
            }
            if (dlgHideAt > 0L && dlgProbe) {
                AppLog.i("Plamemo", "dlgHide t=" + dt.toInt() + " parts=" + parts.size + " rebuiltBtn=" + btnN +
                    " winOpa=" + winOpa + " winSy=" + (winPart?.sy) + " :: " +
                    parts.joinToString(",") { it.label + "/" + it.icon })
            }
            // EX399（用户："弹窗的是否有被裁的痕迹，找找为什么"）：是/否两个字是**图集里的位图**
            // （`tex#000` 的 icon 0006=はい/0004=いいえ，格子只有 21 px 高）。整条链路是
            // 1280 画布 → ×0.75 进 960 舞台 → 再 ×2.083 上屏（净 1.5625×），上下两条边缘行被
            // LINEAR 采样和邻居格子混掉 ⇒ 顶部横画看起来被削掉。`--ei btnfont 1` 用字体重画做 A/B。
            if (dlgBtnFont && dlgYesNo && !dlgHideAt.let { false }) {
                // 只处理 YESNO：摘掉位图标签，按按钮矩形居中画「是 / 否」
                // EX401（用户："否字有重合"）：选中态(`on`)的字是**另一张图** —— `bt_no/on` 的标签是
                // icon **0005**、`bt_yes/on` 是 0007，未选中的 off 才是 0004/0006。上次只滤了 0004/0006，
                // 于是蓝色那颗的白色贴图字留了下来，和我们画的字体叠在一起 = "重合"。四个都滤。
                val labelIcons = setOf("0004", "0005", "0006", "0007")
                val kept = parts.filter { it.icon !in labelIcons }
                parts = kept
            }
            // EX21：点按命中要用"实际画出来的部件"，不手写坐标
            drawMotionParts("pm_dialog", parts, k, dyOff, fadeIn)
            if (dlgBtnFont && dlgYesNo) drawDialogButtonLabels(k, dyOff, winOpa)
        } else {
            // 兜底：老的烘焙表路径
            val doc = dlgDoc ?: return
            val arr = doc.optJSONObject("states")?.optJSONArray(st) ?: return
            if (dlgDbg++ < 3) AppLog.i("Plamemo", "drawDialog(baked) " + st + " parts=" + arr.length() + " text=" + dlgText)
            for (i in 0 until arr.length()) {
                val p = arr.getJSONArray(i)
                val page = dlgPage(p.getString(0))
                if (page == 0) continue
                val (pw, ph) = dlgPageSize[p.getString(0)] ?: (1024 to 1024)
                drawQuad(page, pw.toFloat(), ph.toFloat(),
                    p.getDouble(1).toFloat(), p.getDouble(2).toFloat(),
                    p.getDouble(3).toFloat(), p.getDouble(4).toFloat(),
                    p.getDouble(5).toFloat(), p.getDouble(6).toFloat(),
                    p.getDouble(7).toFloat(), p.getDouble(8).toFloat(),
                    1f, 1f, 1f, p.optDouble(9, 1.0).toFloat() * fadeIn)
            }
        }
        // 文字：引擎用系统字体画在 textarea（type=1 面积层）里，pm_dialog 只给框。
        // 数据：NOTIFY/OK/YESNO 的 textarea = coord(0,-36)、zx/zy = 47×9（1 单位=16 px），
        // 换算到舞台 = 564×108 @ (198,191)；文字 24px / 行高 28（pm_dialog.json textBoxes）。
        if (dlgText.isNotEmpty()) {
            // EX426（用户：「%80 貌似是后面的字大小变为 80%」）：弹窗正文里的 `%NN` 是**字号指令**，
            // 不是要画的字符。剥掉它、把后面的字按 NN% 画（折行宽度换算回基准字号再折，居中按缩放后的宽度）。
            val (alignedText, dlgAlign) = splitAlignTag(dlgText)
            val runs = stripSizeTag(alignedText)
            // PC pm_dialog 的 textDefault.color = -13619152 = 0x2B2B2B（不是纯黑）。
            val c = 0xFF2B2B2B.toInt()
            val r = ((c shr 16) and 0xFF) / 255f
            val gg = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val boxes = runCatching {
                mdoc?.areaBoxes(dobj, dstate2, dt, mapOf<String, Float>("select" to 0f, "disable" to 0f))
            }.getOrNull()
            val tb = boxes?.firstOrNull { it.area == "textarea" }
            val bx = (tb?.x ?: 264f) * k
            val by = (tb?.y ?: 252f) * k + dyOff
            val bw = (tb?.w ?: 752f) * k
            val bh = (tb?.h ?: 144f) * k
            val tbCfg = dlgDoc?.optJSONObject("textBoxes")?.optJSONObject("text")
            // EX385（用户："所有弹窗的字大小都一样吗？调小一点"）：数据里 pm_dialog 的画布是 **1280×720**，
            // 文本 24px / 行高 28 是**画布单位**；舞台是 960×544 ⇒ 要乘 k（=0.75）才是 PC 的实际观感
            // （24→18、28→21）。以前直接按 24/28 画在舞台上 ⇒ 比其他面板的字明显大一号。
            // EX404（用户澄清："弹窗**正文**字号小了，**是/否**字号大了"）：
            // 正文 24 画布 px × k(0.75) = 18 px 偏小 ⇒ 再乘 1.13（≈20.3 px）；
            // 是/否 从 1.25（20 px）回到 1.05（≈16.8 px）—— 比正文小一号，和贴图（15.75 px）也接近。
            val tsc = k * 1.13f
            val lineH = (tbCfg?.optInt("lineHeight", 28) ?: 28).toFloat() * tsc
            // EX333（用户："检查一下目前弹窗问题"）：数据 `motioninfo[2].textOption.word_break = true`、
            // `shape = "textarea"` ⇒ 原版在**框宽内自动折行**（CJK 逐字可断、ASCII 整词优先）。
            // 我们原来只按 `\n` 切分 ⇒ 长句会溢出到框外。这里补一个按宽折行。
            // 逐段折行：每段按**自己的**字号折算可容纳宽度（`(bw-8)/scale`），画的时候再乘回去
            val lines = ArrayList<Pair<String, Float>>(6)
            for ((seg, sc) in runs) {
                for (ln in wrapDialogText(seg, (bw - 8f) / sc)) if (ln.isNotEmpty()) lines.add(ln to sc)
            }
            if (dlgDbg++ < 8) AppLog.i("Plamemo", "dlgWrap max=" + f1(bw - 8f) + " runs=" + runs.size + " n=" + lines.size + " :: " +
                lines.joinToString(" | ") { it.first + "(" + f1(textWidth(it.first)) + "@" + it.second + ")" })
            // EX333：文字**裁在 textarea 里**（引擎的 textarea 会裁剪）——
            // 折行后行数可能超过框高（4 行=112 > 108），不裁就会像现在这样画出窗口。
            applyClip(floatArrayOf(bx, by, bw, bh), 1f, 0f)
            var y = by + (bh - lines.size * lineH) / 2f + 2f
            for ((ln, sc) in lines) {
                val w = textWidth(ln) * tsc * sc
                // EX429：`%C` 居中 / `%L` 左 / `%R` 右（数据里 72 条弹窗全以 %C 开头）
                val x = when (dlgAlign) {
                    "L" -> bx + 4f
                    "R" -> bx + bw - w - 4f
                    else -> bx + (bw - w) / 2f
                }
                drawTextRun(fontCodes, "textfont24", ln, x, y, r, gg, b, textAlpha, tsc * sc)
                y += lineH
            }
            applyClip(null, k, dyOff)
        }
    }

    /**
     * EX426：弹窗正文里的 `%NN` 是**字号指令**（用户：「%80 貌似是后面的字大小变为 80%」）。
     * 返回**分段**列表 `(文字, 倍数)`：`%NN` 之后的字按 NN% 画，`%100` 可以回到原大小。
     * 只有「`%` 前面不是数字」才算指令 —— 别把 `50%` 这种真百分号吃掉。
     */
    /**
     * EX429（用户：「%NN 肯定能找到，但可能不叫 %NN —— 从含义去找」）：引擎 `TextRender` 的选项表里
     * 有 `ignore_size`（= 忽略文本里的字号标记）、`bigfontsize`/`smallfontsize`、`ignore_color`、
     * `ignore_delay`、`ignore_over*`、`align` —— 说明正文里是一套**内联标记**（字号/颜色/等待/对齐）。
     * 这里按同一族补上对齐标记：`%C` 居中（数据里 72 条弹窗全都以它开头）、`%L` 左、`%R` 右；
     * `%%` 当字面百分号。字号仍走 [stripSizeTag]（`%NN`）。
     */
    private fun splitAlignTag(s: String): Pair<String, String> {
        // EX437：兼容 `%C` 与 `%%C`（`%%` 是 printf 层产物；pcFormat 之后一般已是单 `%`）
        val re = Regex("%%?([CLR])")
        val m = re.find(s) ?: return s to "C"
        return s.replace(re, "") to m.groupValues[1]
    }

    private fun stripSizeTag(s: String): List<Pair<String, Float>> {
        // EX437：`%;` = 恢复基础字号（PC 0x403084：`[ecx+0x8] = [ecx+0xA8]`），等价于 `%100`；
        // 顺序必须在 `%%` 之前处理不到它（`%;` 与 `%%` 互斥），再藏 `%%`。
        val src = s.replace("%;", "%100").replace("%%", "\u0001")   // %% = 字面百分号（PC 由 format() 折成 %，这里兜底）
        val re = Regex("(?<![0-9])%(\\d{1,3})")
        val out = ArrayList<Pair<String, Float>>(4)
        var last = 0
        var scale = 1f
        var any = false
        for (m in re.findAll(src)) {
            any = true
            if (m.range.first > last) out.add(src.substring(last, m.range.first).replace("\u0001", "%") to scale)
            scale = ((m.groupValues[1].toIntOrNull() ?: 100).coerceIn(20, 200)) / 100f
            last = m.range.last + 1
        }
        if (last < src.length) out.add(src.substring(last).replace("\u0001", "%") to scale)
        if (!any) return listOf(src.replace("\u0001", "%") to 1f)
        return out
    }

    /**
     * EX333：对话框文本折行（数据 `textOption.word_break=true` 的语义）。
     * · 先按硬换行 `\n` 分段；
     * · 段内：ASCII 连续串按**整词**尝试，CJK 逐字尝试；超宽就换行；
     * · 简单禁则：行首不放 。，、」』！？：；·） 等（往前挪一个字）。
     */
    private fun wrapDialogText(text: String, maxW: Float): List<String> {
        val out = ArrayList<String>()
        if (maxW <= 8f) return listOf(text)
        // 逐字累加、每加一个字量一次宽度（n 很小，O(n²) 无所谓）——**不用 while/子串/禁则**，
        // 保证一定能终止、也不会越界（EX333 第一版那种整词+禁则的写法在长文本上把 GL 线程卡住过）。
        for (para in text.split(10.toChar())) {   // 10 = \n（码点，避免源码里出现转义）
            var cur = StringBuilder()
            for (ch in para) {
                if (cur.isNotEmpty() && textWidth(cur.toString() + ch) > maxW) {
                    out.add(cur.toString())
                    cur = StringBuilder()
                }
                cur.append(ch)
            }
            out.add(cur.toString())
        }
        return out
    }

    /** 屏幕像素 → 舞台坐标（和 onSurfaceChanged 的 letterbox 一致） */
    fun screenToStage(x: Float, y: Float): FloatArray {
        val w = surfW.toFloat(); val h = surfH.toFloat()
        if (w <= 0f || h <= 0f) return floatArrayOf(x, y)
        val s = minOf(w / 960f, h / 544f)
        val ox = (w - 960 * s) / 2f
        val oy = (h - 544 * s) / 2f
        return floatArrayOf((x - ox) / s, (y - oy) / s)
    }

    // ---------------- 通用「整屏合成」（EXTRA 面板等；和标题走同一套绘制） ----------------
    @Volatile private var screenDoc: org.json.JSONObject? = null
    @Volatile private var screenStateName: String? = null
    @Volatile private var screenMotion: String = ""
    /** EX593：日程面板阶段（0=23 天日历，1=六边形日程地图；M5 静态验证用） */
    @Volatile var schedulePhase = 0
    /** 当前选中的日程节点下标（debug/点击后由 MainActivity 设置） */
    @Volatile var scheduleSelected = 0
    @Volatile var scheduleCamX = 0f
    @Volatile var scheduleCamY = 0f
    /** 拖动惯性速度（舞台 px/逻辑帧）。松手后按 PC 衰减（override.nut:8663-8672：vec *= 0.85^帧）。 */
    @Volatile var scheduleVelX = 0f
    @Volatile var scheduleVelY = 0f
    /** EX619：日程地图可拖动范围（选中节点到地图包围盒四边的舞台距离 ×scale）。 */
    @Volatile var scheduleClampL = 0f
    @Volatile var scheduleClampR = 0f
    @Volatile var scheduleClampT = 0f
    @Volatile var scheduleClampB = 0f
    /** 入场淡入：0=全黑 → 1=完全可见；drawSchedule 按逻辑帧（frameStep）推进。 */
    @Volatile private var scheduleFade = 1f
    @Volatile private var scheduleNodeXs = FloatArray(0)
    @Volatile private var scheduleNodeYs = FloatArray(0)
    /** A1：节点状态映射（--ei schedstt 0 回旧三态折叠映射，供 3 号上机对拍）。 */
    @Volatile var schedSttNew = true
    /** A5：相机 clamp（--ei schedclamp 0 回旧的 L/R、T/B 对反公式）。 */
    @Volatile var schedClampNew = true
    /** A11：已选节点变暗（PC 无此效果，默认关；--ei scheddim 1 打开仅作对照）。 */
    @Volatile var schedDim = false
    /** EX626：节点 icon1 白点(0010) 循环动画（--ei schedanim 0 固定 t=0 关掉）。 */
    @Volatile var schedAnimOn = true
    /** EX630：节点动画速度（0.1~2.0，默认 0.5=半速；--ei schedspd 100 回原速）。 */
    @Volatile var schedAnimSpeed = 0.5f

    // A6：日历 7×5 格布局（§1 固定网格）：列/行 offset（相对窗口 WindowLayout coord [224,0]）
    private val calColX = floatArrayOf(-200f, -131f, -62f, 7f, 76f, 146f, 215f)
    private val calRowY = floatArrayOf(-115f, -40f, 35f, 110f, 185f)
    /** EX634：日历焦点天（1..23），默认今天；点过去天只移动焦点，点今天进地图。 */
    @Volatile var calFocusDay = 1
    // EX636：日程屏缓存（main/normal 底图 + 日历面板；line 模板缓存见 drawSchedule 局部）
    private var schedMainParts: List<MotionDoc.Part>? = null
    private var schedCalCacheKey = ""
    private var schedCalParts: List<MotionDoc.Part>? = null

    /** A6：日历格命中（舞台坐标 → day 1..23，-1 = 无效/未命中）。 */
    fun scheduleCalHitAt(x: Float, y: Float): Int {
        for (row in 0..4) for (col in 0..6) {
            val cx = 704f + calColX[col]
            val cy = 272f + calRowY[row]
            if (x >= cx - 28f && x < cx + 28f && y >= cy - 28f && y < cy + 28f) {
                val nn = row * 7 + col
                return if (nn in 1..23) nn else -1
            }
        }
        return -1
    }
    /** EX627：镜面高光(0010) 用 0009 模板裁剪到六边形内（--ei schedgloss 0 关掉高光）。 */
    @Volatile var schedGlossOn = true
    /** 首次入场时打印一次 clamp + 各节点 stt 映射（供 3 号对拍）。 */
    @Volatile private var schedDbgLogged = true

    /** EX650：PC decide() 不可选时播「シナリオ選択不可/ng」（28 帧居中动画）——记录触发时的逻辑帧；<0 = 未在播。 */
    @Volatile private var schedNgAt = -1
    /** PC decide() 的 ng 弹窗入口（MainActivity 在 sc==3 / 2-22 非生日 / 未开放时调）。 */
    fun scheduleNg() { schedNgAt = frameCount }

    /** 日程入场时重置淡入 + 一次性日志（openScheduleFallback 调用）。 */
    fun scheduleFadeIn() { scheduleFade = 0f; schedDbgLogged = false; schedNgAt = -1 }

    /** EX607：选中节点的舞台中心（overlay 画选中框用）。 */
    fun scheduleNodeCenter(idx: Int): FloatArray? {
        if (idx !in scheduleNodeXs.indices) return null
        return floatArrayOf(scheduleNodeXs[idx], scheduleNodeYs[idx])
    }

    /** EX603：按舞台坐标命中最近的日程节点（-1 = 没点到）。隐藏节点坐标记 NaN，直接跳过（A9）。 */
    fun scheduleHitAt(x: Float, y: Float): Int {
        val xs = scheduleNodeXs; val ys = scheduleNodeYs
        var best = -1; var bestD = 34f * 34f
        for (i in xs.indices) {
            if (xs[i].isNaN() || ys[i].isNaN()) continue
            val dx = x - xs[i]; val dy = y - ys[i]
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }
    private val screenPageTex = HashMap<String, Int>()
    private val screenPageSize = HashMap<String, Pair<Int, Int>>()

    /** 显示一张整屏合成图（motion = pm_extra_panel 之类，state = panel） */
    fun setScreen(motion: String, state: String) {
        screenMotion = motion
        if (screenDoc == null || screenStateName == null) {
            screenDoc = runCatching {
                org.json.JSONObject(assets.open(motion + ".json").bufferedReader().use { it.readText() })
            }.getOrNull()
        }
        screenStateName = state
        geomDone = false
        AppLog.i("Plamemo", "setScreen " + motion + "/" + state + " doc=" + (screenDoc != null))
    }

    fun clearScreen() { screenStateName = null; setMsgWinHidden(false) }

    // ===== EX423：系统菜单（PC 在游戏里按 Del 打开的那一屏，#pm_systemmenu）=====
    // 数据：`SystemMenu` 有 normal/on/out 三态 + 8 个按钮子实例（BACKLOG/SAVE/LOAD/QUICKSAVE/
    // QUICKLOAD/CONFIG/HELP/TITLE），行距 47、x=‑424（舞台 960×544 的中心坐标系）。
    /**
     * EX423：消息窗走 `pm_main/MSGWIN` 的 motion（**默认开**）。
     * 实拍对比（`_shots/ex423/cmp_window.png`）：motion 版与烘焙版位置一致，且多出窗框装饰弧、
     * 右端 `fx:1` 镜像生效、底板是 `meswin(opa128)+テキストwin` 两层（不再同图叠两遍 = 不再压暗）。
     * `--ei msgwin 0` 可退回烘焙 atlas（对比/兜底用）。
     */
    @Volatile var msgWinMotion = true
    /**
     * 逐帧部件表的剩余打印帧数。**默认 0**：EX423 时固定是 6 又没人递减 ⇒ 每帧都往
     * `app.log` 打 11 行部件表（≈60 行/秒），8 MB 的滚动日志约 11 分钟就被自己冲掉，
     * 现场取证全废（真机 `cache/recent.log` 已被它刷满）。现在只由 `--ei msgdbg N` 打开。
     */
    @Volatile private var msgWinDbgLeft = 0
    fun setMsgWinDbg(n: Int) { msgWinDbgLeft = n.coerceIn(0, 600) }
    /**
     * EX441：等待标记（沙漏）的**相位起点** = 消息窗出现的那一刻（不是每句、也不是打字完成）。
     * PC 的 `key_wait` 是嵌在 MSGWIN 里的 motion，窗一建实例就连续播（70 帧一圈）；
     * `wait` 变量只负责显隐。每句清零会让每句都重播"最快的那一段"。
     */
    @Volatile private var waitEpoch = 0L
    /** EX425：对话窗收起（系统菜单打开）的起点；0 = 正常显示，非 0 = 正在播 `MSGWIN/hide` */
    @Volatile private var msgWinHideT0 = 0L
    /** EX425：装饰环自己的时钟起点（与 `winStart` 分开，见 drawMsgWin 的精度说明） */
    @Volatile private var msgRingT0 = 0L
    /** EX425/EX451：环是否按窗框裁剪（**默认关**：用户要求"完整的一个环"；`--ei ringclip 1` 可恢复裁剪） */
    // EX478（用户："环只在对话框内展示"）：遮罩**默认开**；遮罩图已改为"对话框部件并集"（见 msgWinMaskTex）,
    // 不是只有外框，所以不会再像之前那样把环切成两半。--ei ringclip 0 可关掉对照。
    // EX480：并集遮罩方案撤回（遮罩形状仍与环不匹配，用户："环本身被切而不是在对话框内显示"）。
    // 先回到"整片画"的已知状态，等找到环真正的显示方式再开。
    @Volatile var msgWinClip = true
    /**
     * EX423：`mes_ring1/2` 是否叠画。
     * EX486：**默认关** —— 子代理用环贴图的 alpha 做匹配滤波，在 PC 抓帧上量到的可见贡献 ≤2/255
     * （α_eff ≤0.034），说明原版根本没把这两条环画出来；打开用 `--ei ringring 1`（`msgwinrings` 同义）。
     */
    // EX487（用户纠正）：**恢复默认开启**。环是数据里 @meswin@ 的子层，原版就是画的；
    // 上一轮因为子代理"在单张抓帧上看不见"就默认关掉是错的判断（单帧 + 半透明叠加 + 压缩都可能吃掉它）。
    // 关闭仍可用 --ei ringring 0。
    @Volatile var msgWinRings = true
    @Volatile private var sysMenuOn = false
    @Volatile private var sysMenuSel = -1
    /** EX531：聚焦行高亮（`bt_<行>/on` 的 backlog_on 在 t=0 是 opa=0）需要“从聚焦那刻起算”的时钟 */
    // EX550（审计 A-②）：这四个字段是 UI 线程写、GL 线程读，**必须 @Volatile**，
    // 否则 GL 可能看到 `flag=true` 而 `t0` 还是 0 ⇒ `framesSince(0)=1e9` ⇒ 菜单一帧就"播完"。
    @Volatile private var sysMenuSelT0 = 0L
    @Volatile private var sysMenuT0 = 0L
    @Volatile private var sysMenuClosing = false
    /** EX425：正在播 `SystemMenu/on`（38 帧入场动画）—— 用户：「进入系统菜单的动态效果没做」 */
    @Volatile private var sysMenuOpening = false
    /** EX614（F1-4）：焦点离开的旧行号（`bt_<行>/out` 16 帧淡出用）；-1 = 无（初始打开）。 */
    @Volatile private var sysMenuOldSel = -1
    /** EX614（F1-4）：旧行 `out` 淡出的时钟起点。 */
    @Volatile private var sysMenuOldT0 = 0L
    /** EX614（F1-3）：系统菜单行禁用位图（bit i = SYS_ROWS[i] 禁用）。MainActivity 按 PC motioninfo
     *  的 `disable:"!isNormalPlay()"` 填入（SAVE/LOAD/QUICKSAVE/QUICKLOAD）。 */
    @Volatile var sysMenuDisableMask = 0
    /** EX426：把入场动画钉在第 N 帧（`--ei sysfrz N`，-1 = 正常播；逐帧取证/对位用） */
    @Volatile var sysMenuFrz = -1
    /** EX427：入场擦除窗改"左上角原点"的那版（默认关；`--ei syswipe 1` 打开做 A/B） */
    @Volatile var sysMenuWipeFix = false
    private val SYS_ROWS = listOf("BACKLOG","SAVE","LOAD","QUICKSAVE","QUICKLOAD","CONFIG","HELP","TITLE")
    fun sysMenuOpen() = sysMenuOn
    fun openSysMenu(refreshBackdrop: Boolean = true) {
        // EX530（用户：「目前看不到系统菜单的选中态」）：PC 打开菜单时 `sysMenuFcsCur = 0`、
        // `focus = arg == null ? 0 : arg`（override.nut:206-238）⇒ **默认聚焦第 0 行**。
        // 我们原来是 -1（无聚焦）⇒ `param` 全喂 2，第一行也就没有粉色高亮，看起来“选中态不存在”。
        // EX538：上一版这里最后又写了 `sysMenuSel = -1`，把 EX530 的「默认聚焦第 0 行」覆盖掉了
        // ⇒ 打开菜单永远没有选中行（也是 ⑥ 一直"看不到"的一半原因）。现在保持 0。
        // EX528：请求抓一帧做模糊底板（下一帧开头执行，见 captureMenuSnapshot）
        // EX556（用户：「打开/关闭 backlog 时有一帧模糊层消失」）：根因是每次 `openSysMenu` 都重抓底板，
        // 而抓图那一帧要 `menuSnapHold=1`（不画菜单）⇒ 从 backlog 返回重开菜单时，就有 1 帧既没菜单也没糊底。
        // PC 只在 `sysmenuBg == null` 时抓（override.nut:210）⇒ 底板是**长期存在**的一层。这里照抄：
        // 只有还没有底板时才抓；已有就直接复用（菜单后面的糊底不会闪）。
        // EX562（用户：「backlog 背景沿用第一次的系统背景，而不是当前舞台」）：
        // 以前"抓一次长期复用" ⇒ 背景永远是第一次开菜单那帧。现在**每次从游戏进菜单都重抓**，
        // 抓帧那一帧菜单本来就在入场第 0 帧（透明），藏掉不可见；backlog 从菜单进时直接复用这张**当前**底板。
        // 从 backlog 收回重开菜单时（refreshBackdrop=false）不动底板，避免再闪。
        if (refreshBackdrop || menuSnapTex == 0) {
            snapRetry = 0
            menuSnapPending = true; menuSnapFade = 0f
            menuSnapWait = 0; menuSnapNoMsgWin = true; menuSnapHold = 1
        } else {
            menuSnapPending = false; menuSnapHold = 0; menuSnapNoMsgWin = false
        }
        // EX550：**先写 t0，再置 flag**（GL 线程看到 opening=true 时时间一定已就绪）
        val nowT0 = android.os.SystemClock.uptimeMillis()
        sysMenuSel = 0
        sysMenuOldSel = -1                // EX614（F1-4）：初始打开没有旧行，不播 out
        sysMenuSelT0 = nowT0
        sysMenuT0 = nowT0
        sysMenuOn = true; sysMenuOpening = true; sysMenuClosing = false
        // EX450：先把 8 行的对齐位移算好（用 normal 静态帧），入场/退场都按它平移
        motion("pm_systemmenu")?.let { d ->
            computeSysRowDx(d)
            SYS_ROWS.forEach { d.resetInstancesUnder(it) }   // EX538：所有行从 t=0 起
        }
        msgWinHideT0 = sysMenuT0        // EX425：菜单一开，对话窗先播 hide 收起（用户要求）
    }
    /** EX499：系统菜单**立刻消失**（不播 `SystemMenu/out`），用于进回想面板时。 */
    fun hideSysMenuNow() {
        sysMenuOn = false; sysMenuClosing = false
        // EX507（子代理审计 P1）：菜单被"立即隐藏"时不清 msgWinHideT0 ⇒ drawMsgWin 会认为"窗还在隐藏"
        // 提前 return，菜单→TITLE→回标题→NEW GAME 之后对话窗整局不出现。这里补清。
        msgWinHideT0 = 0L; winStart = android.os.SystemClock.uptimeMillis()
    }
    /** EX504：整段清掉（含揭幕/收尾标志），回标题时用 */
    /**
     * EX517：把系统菜单**立刻**显示成 normal（不播 `SystemMenu/on` 揭幕）。
     * 回想面板收回时用它 —— 菜单本来就在面板下面，再播一次揭幕会被看成"又弹了一下"。
     */
    fun revealSysMenuNow() {
        sysMenuT0 = android.os.SystemClock.uptimeMillis()   // EX550：先时间后 flag
        sysMenuOn = true; sysMenuOpening = false; sysMenuClosing = false
        sysMenuSel = -1
        sysMenuOldSel = -1                // EX614（F1-4）：reveal 重置旧行，避免残留 out
    }

    fun closeSysMenuNow() {
        sysMenuOn = false; sysMenuClosing = false; sysMenuOpening = false; sysMenuSel = -1
        msgWinHideT0 = 0L; winStart = android.os.SystemClock.uptimeMillis()   // EX507：同 hideSysMenuNow
    }

    fun closeSysMenu() {
        if (!sysMenuOn) return
        sysMenuT0 = android.os.SystemClock.uptimeMillis()   // EX550：先时间后 flag
        sysMenuClosing = true
    }
    /**
     * EX507（子代理审计 P0-2）：行命中框以前是 x∈[46,246]、y=±20，比**数据**窄 114 舞台 px ——
     * `bt_*` 的 `area` 层实测 **448×48**、中心 = 行原点 +(80,0)，而 8 行文字的左缘在 x=56、
     * 中心 y = 98 / 145 / 192 / 239 / 285 / 332 / 379 / 426（第 5 行间距 46，不是 47）。
     * ⇒ 真实可点区 x∈[-88, 360]、y = 行中心 ±24。右边那 114px 以前整段点不动。
     */
    fun sysMenuSelIndex(sx: Float, sy: Float): Int {
        if (!sysMenuOn || sysMenuClosing) return -1
        // EX551（用户：「系统菜单的红色选中字好像失灵了，且没有与未选中黑字对齐」）：
        // 以前命中带用的是**写死的行间距**（cy=272 + i*47），而实际行高/间距由数据决定，
        // 两者差约 26 舞台 px ⇒ 点 SAVE 会命中上一行（BACKLOG），看起来就是"选中失灵/对不齐"。
        // 现在直接用**本帧画出来的文字部件**的 y（`sysRowHitY`，每帧由 drawSysMenu 填）。
        // EX559（用户：「点击 quick save 会打开 help」）：EX551 加的 `sysRowHitY` 是从本帧文字部件推的，
        // 聚焦行换成 `on` 状态后部件表不是稳定的 8 行 ⇒ 索引会错位（QSAVE 命中 HELP）。
        // 数据里行 cy 本来就是 98,145,192,…（与下面的公式一致）⇒ 回到公式，删掉那条动态路径。
        if (sx < -88f || sx > 360f) return -1
        val cy = 272f
        for (i in SYS_ROWS.indices) {
            val ry = cy + (-174f + i * 47f) - (if (i >= 4) 1f * (i - 3) else 0f)
            if (sy >= ry - 24f && sy <= ry + 24f && sysMenuRowEnabled(i)) return i
        }
        return -1
    }
    /** EX551：本帧 8 行文字的舞台 y（drawSysMenu 每帧刷新，命中带用它） */
    @Volatile private var sysRowHitY = FloatArray(8)
    /** EX563：上一帧可用的系统菜单底图部件（行缺失时兜底） */
    @Volatile private var sysBasePartsCache: List<MotionDoc.Part> = emptyList()
    /** EX614（F1-2/F1-4）：焦点真正变化时返回 true（MainActivity 用它播 cursor SE）；
     *  同时记下旧行 + 旧行时钟，供 drawSysMenu 播 `bt_<行>/out` 16 帧淡出。 */
    fun setSysMenuSel(i: Int): Boolean {
        if (i != sysMenuSel) {
            val t = android.os.SystemClock.uptimeMillis()
            sysMenuOldSel = sysMenuSel
            sysMenuOldT0 = t
            sysMenuSelT0 = t
            if (sysMenuOldSel >= 0) resetSysRowInstance(sysMenuOldSel)
            resetSysRowInstance(i)
            sysMenuSel = i
            return true
        }
        sysMenuSel = i
        return false
    }
    /** EX522：`--ei syssel N` 强制菜单聚焦第 N 行（-1 = 关），用于 A/B 引导条换图 */
    fun forceSysMenuSel(i: Int) {
        if (i != sysMenuSel) {
            val t = android.os.SystemClock.uptimeMillis()
            sysMenuOldSel = sysMenuSel; sysMenuOldT0 = t; sysMenuSelT0 = t
            if (sysMenuOldSel >= 0) resetSysRowInstance(sysMenuOldSel)
        }
        sysMenuSel = i
        resetSysRowInstance(i)
    }
    /** EX614（F1-3）：第 i 行是否可点（= 不在 sysMenuDisableMask 里）。 */
    fun sysMenuRowEnabled(i: Int): Boolean = i in 0 until 8 && (sysMenuDisableMask and (1 shl i)) == 0
    /**
     * EX538：聚焦行换成 `bt_<行>/on` 后，它的嵌套实例时钟必须从 0 起。
     * `instanceClock` 的内容签名是 `src`+`icon`（数据里恒为 `bt_<行>`+`btn`），**不含被强制的状态名**
     * ⇒ 不重置的话，`on` 的年龄 = 菜单开了多久，>61 帧就落进 `on` 的末帧（各层 type=0）⇒ 又不显示。
     */
    private fun resetSysRowInstance(i: Int) {
        val row = SYS_ROWS.getOrNull(i) ?: return
        runCatching {
            val d = motion("pm_systemmenu") ?: return@runCatching
            d.resetInstancesUnder(row)
            d.resetInstancesUnder("bt_" + row.lowercase())
        }
    }

    /**
     * EX506（用户："系统菜单透明度也做一下"）：
     * 菜单底板是 `config_bg` = tex#0004（**960×544 整屏、近白、alpha 均值 212/255 ≈ 0.83**，实测）。
     * 数据里没有再叠一层黑罩，所以"看得见多少背景"完全由这张贴图的 alpha 决定。
     * `sysBgAlpha < 0` = 用数据原值；`--ei sysbg 0..100` 可强制覆盖（A/B 用）。
     */
    /**
     * EX509（用户：「透明度高了，pc 版是 adv 背景更糊一点」）：底板贴图自身 alpha 只有 0.83（实测），
     * 想更"糊"就得在它**下面**再铺一层白纱。`sysBgAlpha` = 白纱不透明度（默认 0.45，0 = 不铺）。
     * `--ei sysbg 0..100` 可现场调；贴图那一层的 opa 不再改（保持数据值）。
     */
    /**
     * EX528（用户：「系统菜单底板下的背景是模糊的，查一下源码」）—— PC 的做法（override.nut:206-232 `openSysMenu`）：
     * ```
     * local _capture = this.getScreenCapture();                 // 抓当前游戏画面
     * local _rawimage = RawImage(960/8, 544/8);                 // 120×68 缩略图
     * _capture.storeThumbnail(_rawimage, 8.0);                  // 8× 缩小（丢失高频 = 第一层糊）
     * _rawimage.boxBlur(0.5, 1.5);                              // 再盒式模糊
     * _rawimage.adjustGamma(2.0,2.0,2.0);                       // gamma 2.0（压暗中间调）
     * _rawimage.adjustLevel(32,224, 32,224, 32,224);            // level 压缩到 32..224
     * layer.loadImage(_rawimage); layer.setScale(8,8);           // 再放大 8× 铺满（= 块状模糊）
     * this.sysmenuAnmOpa(255, 15);                              // 15 帧淡入到不透明
     * ```
     * ⇒ 菜单底板不是「半透明 + 白纱」，而是**一张不透明的模糊快照**。
     */
    // ===== EX544：回想面板的"模糊舞台"背景（用户：「backlog 打开时是以模糊化的舞台为背景」）=====
    // 和系统菜单底板同一套抓屏口径（glReadPixels → 120×68 → 盒式模糊），但不做 gamma/level ——
    // 菜单底板是"提亮后的白纱"，回想要的是"原亮度、糊掉"的舞台。15 帧淡入。
    private var blSnapTex = 0
    @Volatile private var blSnapPending = false
    private var blSnapFade = 0f
    private var menuSnapTex = 0
    @Volatile private var menuSnapPending = false
    /** EX547（用户：「把模糊背景的对话框去掉」）：抓底板的那一帧**不画消息窗**。
     *  PC 是先把窗 `msgoff(500)` 播完再 `getScreenCapture`（子代理附录 B），我们没等 ⇒ 糊底里留着对话框。 */
    @Volatile private var menuSnapNoMsgWin = false
    private var menuSnapWait = 0
    /** EX553：本帧画完后抓底板（帧首只置位） */
    @Volatile private var menuSnapArmed = false
    /** EX553：>0 时这一帧不画菜单（抓底板用） */
    @Volatile private var menuSnapHold = 0
    private var menuSnapFade = 0f
    @Volatile var sysBgAlpha = 0.55f
    /** EX538：`--ei snapold 1` 回到 EX528 的旧口径（gamma 压暗 + level 拉对比），只给 A/B */
    @Volatile var menuSnapOld = false
    /** EX555：反汇编里 `boxBlur` 的横向半径实际是 1（1.5 截断）；纵向半径是越界读栈（静态不可定）⇒ 留两个调试旋钮做 A/B。 */
    @Volatile var snapRx = 1
    @Volatile var snapRy = 0
    /** EX557：把抓到的 120×68 底板存 PNG（对拍用） */
    @Volatile var snapDump = false
    /** EX557：存 dump 用的 Context（MainActivity.onCreate 里赋） */
    @Volatile var appCtx: android.content.Context? = null
    /** EX561：菜单抓帧那一帧的**清晰舞台**缩略图（178×100 RGB24），存档缩略图直接用它，避免为抓图藏 UI 造成闪一帧 */
    @Volatile var lastCrispThumb: ByteArray? = null
    /** EX558：最近一次抓图的平均亮度 + 重试计数 + 是否抓到合格图 */
    @Volatile var snapMean = -1f
    private var snapRetry = 0
    @Volatile var newSnapOk = false

    private fun drawSysMenu() {
        // EX562/563：抓底板那一帧不画菜单行。
        // EX677 C（R40 审点 6/手动档缩略图=纯舞台）：以前这里还铺一张**旧 menuSnapTex**（EX562 防亮度突变），
        // 结果同一帧 captureMenuSnapshot 读到的就是旧糊底 → lastCrispThumb 变成模糊图/上一场景图 →
        // 选项点手动 SAVE 的缩略图不是纯舞台（r93 实拍：糊的厨房）。现在这一帧**什么都不画**：
        // 屏上=当前舞台（与开菜单前一帧一致，不闪），快照读到的 178×100 即纯舞台（无旧糊底/无选项/无消息窗）。
        // 注意：refreshBackdrop=false（从回想回菜单）时 menuSnapHold=0，走正常分支（旧糊底照常保留，EX556 不回归）。
        if (menuSnapHold > 0) return
        val doc = motion("pm_systemmenu") ?: return
        if (!doc.hasObject("SystemMenu")) return
        val now = android.os.SystemClock.uptimeMillis()
        // EX543（用户：「系统面板打开速度过快，不符合 PC」）：PC 的 motion 一律按 **30fps** 解释帧数
        // （PSV 原版帧率；CONFIG/HELP 也是这么改的）。`SystemMenu/on` 数据 38 帧：60fps ⇒ 633ms（太快），
        // 30fps ⇒ **1.27s**，与 PC 一致；`out` 31 帧 ⇒ 1.03s。行高亮时钟也同步到 30fps。
        // EX547（用户：「系统面板打开速度还是不对」）：引擎 tick 是 **60/秒**（子代理 `work/_dlg_src_report.md`
        // 用 sound.nut:105 / motionpanel.nut:297/3853 证过），`SystemMenu/on` 38 帧 ⇒ **633ms**。
        // EX543 按 30fps 拉到 1.27s 是错的，已回退。（`on` 里两个 type=7 遮罩在 60fps 下也才是逐帧生长。）
        val el = framesSince(sysMenuT0)
        var st = "normal"; var t = 0f
        if (sysMenuClosing) {
            val len = doc.stateLastTime("SystemMenu", "out")
            if (el >= len) {
                sysMenuOn = false; sysMenuClosing = false; sysMenuOpening = false
                // EX425：菜单关完 ⇒ 对话窗回到屏上（重播 MSGWIN/show），用户要求"开菜单时对话框关闭"那一半的收尾
                msgWinHideT0 = 0L; winStart = android.os.SystemClock.uptimeMillis()
                waitEpoch = winStart      // EX441：窗重新出现 ⇒ 沙漏相位也跟着重新起算
                onSysMenuClosed?.invoke(); return
            }
            st = "out"; t = el
        } else if (sysMenuOpening) {
            // EX425（用户：「进入系统菜单的动态效果没做」）：先播数据里的 `SystemMenu/on`（38 帧 ≈633 ms，
            // 里面是 `レイヤ1/2` 两个 type=7 遮罩把面板从 32×32 揭开到整屏），播完才进 `normal`。
            val len = doc.stateLastTime("SystemMenu", "on").let { if (it > 0f) it else 38f }
            if (sysMenuFrz >= 0) { st = "on"; t = sysMenuFrz.toFloat() }
            // EX545（用户：「打开系统面板时，面板会先完整出现一下，紧接着播放出现流程」）：
            // EX503 当年为了消掉"黑闪一帧"，让第 0 帧直接画 **normal（整块面板）** —— 菜单从游戏里
            // 打开时就成了"先满面板一帧，再从头揭幕"。现在改成**这一帧不画菜单**（直接 return），
            // 底下的游戏/标题照常显示，下一帧从 `on` 的 t≈1 开始揭幕，既没有黑闪也没有"先满一下"。
            else if (el < 0.5f) { return }
            else if (el >= len) {
                sysMenuOpening = false
                AppLog.i("Plamemo", "sysmenu: open done（" + len.toInt() + "f @60fps = " +
                    (len / 60f * 1000f).toInt() + "ms）")
            } else { st = "on"; t = el }
        }
        // EX524（查 PC 源码 override.nut:317-347 `cbSysmenuFocusChange`）—— 系统菜单的选中反馈**不是** select/over：
        //   · 面板级：`setVariable("guide", 1, 1)` + `setVariable("type", _new - 1)`（决定底部引导条显示哪一张）；
        //   · 行级：**旧行 `setVariable("param", 2)`、新行 `setVariable("param", 1)`**（`bt_<行>/on` 里有 `backlog_on`
         //     位图 + `線選択クリップ` 裁剪，param 选中哪个就播哪段高亮）。
        // 我们以前喂的是 `select`（`sel[bt_*]`），数据里根本没有这个变量 ⇒ 悬停/选中永远没反应。
        val rowParams = HashMap<String, Float>()
        // EX532：层名是 `BACKLOG` / `SAVE` …（src 才是 `bt_BACKLOG`）⇒ 变量键必须用**层名**。
        // 之前写 `bt_$n::param` 一个都没匹配到，所以 param 从来没进过采样。
        // EX542（用户：「打开系统菜单时所有选项一瞬间都在选中态」）：非聚焦行以前喂 param=2 = `out`，
        // 而 `out` 的 `backlog_on` 在 t=0 是 **opa:1**（15 帧才淡出）⇒ 菜单一打开**所有行**都闪一下粉色。
        // 现在：非聚焦行 param=0（= `off`，只有文字），只有聚焦行被 `layerState` 强制成 `on`。
        // 代价：旧行失去 `out` 的淡出动画（PC 有，但两害相权先保"不闪"）。
        for ((i, n) in SYS_ROWS.withIndex()) rowParams["$n::param"] = if (i == sysMenuSel) 1f else 0f
        val panelParams = HashMap<String, Float>()
        // EX524：`guide`/`type` 两个面板级变量先不喂（喂了引导条变空白），行高亮只靠 param。
        // EX531：`clock` 是**位置参数**（第 7 个），不是具名参数 —— 上一次写成 `clock =` 直接编译失败。
        val rowClock = if (sysMenuSelT0 > 0L) framesSince(sysMenuSelT0) else t
        // EX538（⑥ 收口；用户 2026-11-22 明确「实机肯定有粉色选中条」）：**强制聚焦行播 `bt_<行>/on`**。
        // 数据取证（`work/_sysmenu_probe*.js`）：
        //   · `SystemMenu/normal` 的 8 行是 type=3 层、`icon=btn`；`bt_<行>/btn` 是「按 param 选帧」的
        //     状态机（parameter: param 0..2）⇒ param 只决定播 `off`/`on`/`out` 哪一个子状态；
        //   · `bt_<行>/on` 里 `backlog_on`（tex 0001，186×23，粉）**t=0 是 opa:0、t=15 才 =1**（15 帧淡入）；
        //   · `線選択クリップ`（type=7）在 `on` 里**没有 children** ⇒ 本引擎只裁自己的 children，裁不到兄弟层。
        // ⇒ 缺的是「进 on 状态 + 实例时钟从 0 起」，不是 opa、也不是 clip。时钟由 resetSysRowInstance() 重置。
        val rowState = HashMap<String, String>()
        val focusedRow = SYS_ROWS.getOrNull(sysMenuSel)
        // EX562（用户：「菜单选中态不能切换，只能在 save 与 backlog 之间切」）：数据里的行实例叫 `bt_<行小写>`，
        // 而这里原来只塞了大写行名 ⇒ 只有 BACKLOG（靠 `backlog` 特判）和 SAVE 生效。大小写两种键都塞。
        focusedRow?.let { rowState[it] = "on"; rowState["bt_" + it.lowercase()] = "on" }
        // EX547（用户：「点完 title 后系统菜单选项消失，除了 BACKLOG 与 TITLE 都消失」）：
        // 数据里 `bt_<行>/off` 只有 **1 帧**（t=0 静态帧、t=1 结束），而 `on` 要 61 帧、粉条 15 帧淡入。
        // 以前把**同一个 rowClock（随时间增长）**喂给所有行 ⇒ 选过行之后时钟越过 1，所有非聚焦行
        // 的 `off` 就采不到部件（整排字消失）。现在分两趟：① 底图所有行按时钟 0（off 静态帧永远在）；
        // ② 聚焦行按 rowClock 再采一次，只叠上属于它的部件（含 15 帧淡入的粉条）。
        fun rowParts(clock: Float, stateMap: Map<String, String>): List<MotionDoc.Part> = runCatching {
            doc.partsWithVars("SystemMenu", st, t, panelParams, rowParams, emptyMap(), clock, "", stateMap, emptyMap())
        }.getOrElse { emptyList() }
        var baseParts = rowParts(0f, emptyMap())
        // EX563（用户：「有一次点击 load 时 save 选项消失了」）：
        // `off` 状态在数据里只有 1 帧；某些帧（聚焦切换/面板弹出的同一帧）采出来会缺行。
        // 这里做兜底：本帧行数不足 8 就沿用上一帧的底图部件（不会出现"某一行整帧消失"）。
        run {
            val cnt = baseParts.count { it.label == "backlog" }
            if (cnt < 8) {
                val cached = sysBasePartsCache.filter { it.label == "backlog" }
                if (cached.size >= 8) {
                    AppLog.i("Plamemo", "sysmenu base rows=" + cnt + " <8 → 用上一帧底图兜底")
                    val others = baseParts.filter { it.label != "backlog" }
                    baseParts = ArrayList<MotionDoc.Part>(others.size + sysBasePartsCache.size).also {
                        it.addAll(others)
                        it.addAll(sysBasePartsCache.filter { p -> p.label == "backlog" })
                    }
                } else sysBasePartsCache = baseParts
            } else {
                sysBasePartsCache = baseParts
            }
        }
        val onParts = if (focusedRow != null) rowParts(rowClock, rowState) else emptyList()
        val keptOn = if (focusedRow == null) emptyList<MotionDoc.Part>() else onParts.filter { p: MotionDoc.Part ->
            val nm = focusedRow.lowercase()
            val l = p.label.lowercase()
            val src = (p.srcLayer ?: "").lowercase()
            l == nm || l.contains(nm) || l.contains("bt_") || l.startsWith("backlog") ||
                l.contains("線選択") || l.contains("丸選択") || l.startsWith("外まる") || src.contains(nm)
        }
        // EX614（F1-4）：焦点离开的旧行播 `bt_<行>/out`（lastTime 16 帧，粉条 opa 1→0 淡出）。
        // PC `cbSysmenuFocusChange` 对旧行 `setVariable("param", 2)`（override.nut:328）。这里用第三趟采样：
        // 旧行强制 `out` 状态、时钟从焦点变化那刻起；16 帧后落回 baseParts 的 `off`（不再叠粉条）。
        val oldRow = SYS_ROWS.getOrNull(sysMenuOldSel)
        val outClock = if (sysMenuOldT0 > 0L) framesSince(sysMenuOldT0) else 0f
        val outParts: List<MotionDoc.Part> = if (oldRow != null && outClock < 16f) {
            val outState = HashMap<String, String>()
            outState[oldRow] = "out"
            outState["bt_" + oldRow.lowercase()] = "out"
            // 焦点行在这趟里按 "off" 采样，避免它的 `backlog_on` 被 keptOut 误当旧行高亮叠进来
            focusedRow?.let { outState[it] = "off"; outState["bt_" + it.lowercase()] = "off" }
            rowParts(outClock, outState)
        } else emptyList()
        val keptOut = if (oldRow == null) emptyList<MotionDoc.Part>() else outParts.filter { p: MotionDoc.Part ->
            p.label.lowercase().startsWith("backlog_on")
        }
        val parts = ArrayList<MotionDoc.Part>(baseParts.size + keptOn.size + keptOut.size).also { it.addAll(baseParts); it.addAll(keptOn); it.addAll(keptOut) }
        // EX427（用户：「矩形回退，我说的是矩形的对圆环的裁剪窗」）：EX426 按"矩形=菜单入场"改的那条**默认关掉**，
        // 恢复 EX425 的口径（裁剪窗按 coord 居中算）。要看当时的效果加 `--ei syswipe 1`。
        // 真正的"矩形"在消息窗的装饰环上（见 drawMsgWin 的 winClip），那边等 PC 参考图再动。
        if (st == "on" && sysMenuWipeFix) {
            for (p in parts) {
                val cp = p.clip ?: continue
                if (p.label == "config_bg") p.clip = floatArrayOf(0f, 0f, cp[2], cp[3])
            }
        }
        if (screenPanelDbg) AppLog.i("Plamemo", "sysParts n=" + parts.size + " :: " +
            parts.joinToString(" | ") { it.srcLayer + "/" + it.label + "/" + it.tex + "/" + it.icon +
                "@" + f1(it.cx) + "," + f1(it.cy) })
        // EX448/EX450（用户："把所有选项的最左侧像素对齐"）：按 open 时缓存好的 icon→dx 平移
        alignSysMenuRows(doc, parts)
        // EX551：把本帧 8 行文字的 y 记下来给命中带用（排序保证 i 与行号一致）
        run {
            val texts = parts.filter { it.label == "backlog" }.sortedBy { it.cy }
            if (texts.size >= 8) {
                // 部件坐标是 **doc 空间**（1280 宽），命中带用的是 **舞台**（960 宽）⇒ 要过 k + dyOff
                val kk = 960f / doc.w
                val dy = (544f - doc.h * kk) / 2f
                val a = FloatArray(8)
                for (i in 0 until 8) a[i] = texts[i].cy * kk + dy
                sysRowHitY = a
            }
        }
        // EX523：上一版的「按 GUIDE_LBL 过滤部件」是**无效代码**（绘制日志里 label 是 `backlog_text` /
        // `ガイド帯` 这种子层名，一个都匹配不到），已删。引导条换图/选中态要按“实例层可见性”或
        // 自己画 `gui_<行名>` 的 `*_text` 部件来做 —— 但 PC 到底怎么反馈，需要一张 PC 参考图再动。
        // EX527（⑥ 剩下那半）：EX525 失败的原因是**画序** —— 自绘的引导条文字画在面板之前，
        // 随后面板自己的 `ガイド帯`（蓝条）把它盖住了。这次改成：面板先画（剔掉它自带的引导条文字），
        // 再画聚焦行那一张 `gui_<行名>/normal`，并按 `guide` 实例的真实平移 **(−437, +250)** 落位
        // （探针：`guide` 实例 coord = [-437,250]，`gui_*/normal` 的文字在 (485,260) ⇒ 48,510 ≈ 蓝条内）。
        val partsG = parts.filter { p: MotionDoc.Part -> !(p.label.endsWith("_text") || p.label == "index_triangle") }

        // EX528：PC 的菜单底板 = 一张不透明的模糊快照（15 帧淡入）。有快照就铺它，否则退回旧的白纱。
        if (menuSnapTex != 0) {
            // EX553：淡入按**逻辑帧**（15 帧 = 250ms），不再按"画了几帧"（120Hz 上会只有 125ms）
            // EX614（F1-4）：关菜单时底板按 PC `outSysmenu()`（override.nut:14482-14485，`sysmenuAnmOpa(0,10)`）
            // 10 帧淡出；打开时仍是 15 帧淡入。
            menuSnapFade = if (sysMenuClosing) (1f - framesSince(sysMenuT0) / 10f).coerceIn(0f, 1f)
                else if (sysMenuT0 > 0L) (framesSince(sysMenuT0) / 15f).coerceIn(0f, 1f) else 1f
            resetRot(); setBlend(0)
            drawQuad(menuSnapTex, 960f, 544f, 0f, 0f, 960f, 544f, 0f, 0f, 960f, 544f,
                1f, 1f, 1f, menuSnapFade, nearest = false)
        } else
        // EX509：先铺白纱（把 ADV 背景冲淡），再画菜单本体
        if (sysBgAlpha > 0.001f) {
            resetRot(); setBlend(0)
            drawSolid(0f, 0f, 960f, 544f, 1f, 1f, 1f, sysBgAlpha)
        }
        // EX533（用户：「选中态和 extra/config 一样，点击变为粉色选中态」）：
        // 数据里高亮条就是 `pm_systemmenu/tex#000/icon 0001`（186×23，主色 **(248,104,128)**，
        // 这正好是 PC 的“粉色选中条”）。`bt_X/on` 那套状态机喂 param 也没能让它出现，
        // 所以先按数据尺寸/颜色**自己铺一条**在聚焦行的文字后面，保证“看得见”。
        // EX538：EX535 的「直接改 opa」已删 —— 那命中不了 `on` 的末帧（t=61 之后各层 type=0，压根不产生 Part）。
        drawMotionParts("pm_systemmenu", partsG, 1f, 0f, 1f)
        // EX527：引导条文字（画在蓝条之后，才不会被盖住）
        runCatching {
            val guiName = "gui_" + SYS_ROWS.getOrElse(if (sysMenuSel >= 0) sysMenuSel else 0) { "BACKLOG" }
            val gp = doc.parts(guiName, "normal", 0f, emptyMap(), emptyMap())
            if (gp.isNotEmpty()) {
                // EX527b：实测 +250 时文字压在蓝条上沿被切、+261 就整个被蓝条盖住 ⇒ 先固定 253（居中，EX618 F1-7），
                // 精确居中仍可量 `gui_*` 的 oy；+253 已消除肉眼可见的偏高。
                for (p in gp) { p.cx += -437f; p.cy += 253f }
                // EX547（用户：「蓝框的说明文字应随着蓝框一起展开，现在文字提前出现」）：
                // 文字以前是**满 alpha 立刻画**的，而蓝条（ガイド帯）在 `on` 里是从左往右展开的。
                // 这里把文字透明度绑到开场进度（前 12 帧淡入），关场时随 out 一起淡出。
                val guideIn = if (sysMenuOpening) (el / 12f).coerceIn(0f, 1f)
                              else if (sysMenuClosing) (1f - el / 10f).coerceIn(0f, 1f) else 1f
                drawMotionParts("pm_systemmenu", gp, 1f, 0f, guideIn)
                if (screenPanelDbg) AppLog.i("Plamemo", "guide text " + guiName + " n=" + gp.size)
            }
        }
    }

    /**
     * EX448：把系统菜单 8 行文字的左缘对齐到同一像素。
     * 只平移每行的文字部件（label = 行名 / 行名_on），圆点与分隔线不动 —— 它们的左缘本来就是共线的。
     */
    private fun alignSysMenuRows(doc: MotionDoc, parts: List<MotionDoc.Part>) {
        // EX450（用户："系统菜单载入时字的位置没修改"）：入场 `on` 是**从左往右擦出来**的，
        // 每帧只有部分行有部件，以前 `if (texts.size < 8) return` ⇒ 入场整段都不对齐。
        // 现在：**打开菜单时**就用 `normal` 态把 8 行的左缘算好、把每行的位移缓存下来（按 icon 索引），
        // 之后任何状态（on / normal / out）只要该行出现，就按缓存的位移平移。
        if (sysRowDx.isEmpty()) return
        val focusDx = sysRowDxIdx.getOrElse(sysMenuSel) { 0f }
        for (p in parts) {
            // EX551：粉条 `backlog_on`、`線選択*` 不是"行文字"，它们属于聚焦行 ⇒ 借聚焦行的位移，
            // 否则选中条会比黑字偏一截（用户：「没有与未选中黑字对齐」）。
            val dx = when {
                p.label == "backlog" -> sysRowDx[p.icon] ?: continue
                p.label.startsWith("backlog") || p.label.contains("線選択") -> focusDx
                else -> continue
            }
            if (dx != 0f) p.cx += dx
        }
    }

    /** EX450：8 行文字（label=backlog，靠 icon 区分）的**对齐位移**缓存：icon → dx（舞台 px） */
    private val sysRowDx = HashMap<String, Float>()
    /** EX551：按行号的位移（粉条 `backlog_on`、`線選択` 这些不是行文字，要借聚焦行的位移） */
    private val sysRowDxIdx = FloatArray(8)

    /** 用 `SystemMenu/normal` 的静态帧算出 8 行左缘，取最小者为基准，缓存每行需要的位移 */
    private fun computeSysRowDx(doc: MotionDoc) {
        sysRowDx.clear()
        val parts = runCatching { doc.parts("SystemMenu", "normal", 0f, emptyMap(), emptyMap()) }.getOrNull() ?: return
        val texts = parts.filter { it.label == "backlog" }.sortedBy { it.cy }
        if (texts.size < 8) return
        val lefts = FloatArray(8)
        for (i in 0 until 8) {
            val p = texts[i]
            val ic = doc.icon(p.tex, p.icon) ?: return
            lefts[i] = p.cx - ic.ox * p.sx
        }
        val target = lefts.min()
        val kk = 960f / doc.w
        val dy = (544f - doc.h * kk) / 2f
        for (i in 0 until 8) {
            sysRowDx[texts[i].icon] = target - lefts[i]
            sysRowDxIdx[i] = target - lefts[i]
            sysRowHitY[i] = texts[i].cy * kk + dy     // EX551：命中带的舞台 y（每行文字的实际落点）
        }
        if (screenPanelDbg) AppLog.i("Plamemo", "sysAlign target=" + f1(target) + " lefts=" +
            lefts.joinToString(",") { f1(it) } + " dx=" + texts.indices.joinToString(",") { f1(sysRowDx[texts[it].icon] ?: 0f) })
    }
    /** 系统菜单关完后回调（MainActivity 用来决定要不要继续 `closeSysMenu` 后的动作） */
    @Volatile var onSysMenuClosed: (() -> Unit)? = null

    /**
     * EX423（用户：pm00_01 开头"先黑 → 突然显示背景 → 又变黑 → 恢复"）：**进新场景前把舞台清空**。
     * 以前 `loadScene` 之后第一帧之前，渲染器还挂着上一屏的 `bgFiles/chars/cgFiles`（标题/菜单的残留），
     * 于是先闪一下旧背景；等第一行 `setLine(bg=[])` 生效才变黑 —— 就是那一下。
     * 场景首行本来就该是"黑 + 文字"（pm00_01 前 5 行 `bg=[]`），清干净后首帧就是黑。
     */
    fun resetStage() {
        charAnimStart = 0L; goneAnimStart = 0L; charT0 = emptyMap()
        bgFiles = emptyList(); bgFade = IntArray(0)
        prevBgs = emptyList(); prevCgs = emptyList()
        chars = emptyList(); goneChars = emptyList(); emos = emptyList(); emoKey = ""
        cgFiles = emptyList(); cgFade = IntArray(0)
        transMs = 0; btMs = 0
        body = ""; speaker = ""
    }

    // ===== 通用转场：淡出到黑 →（切换）→ 等新内容就绪 → 撤黑（EX23/EX24）=====
    //
    // 出处：`MyCGViewFunction.fade_in/fade_out`（override.nut:3835-3871）每帧 **8/255**
    // （`(256.0/30.0).tointeger()`）⇒ 255/8 ≈ **32 帧**；调用点 `Init2()` L3808-3818（首次进入：
    // setOpacity(0) → fade_in）、`next()` L3873-3886（换变体：fade_out → fade_in）、
    // `done()` L3888-3897（关闭：fade_out → hide）。所以"变黑 → 内容渐显"是**原版转场**，不是 bug。
    //
    // EX24：到纯黑**不再立刻撤罩**。新内容是异步就绪的（CG 要解码 webp、影片要等首帧、面板要等贴图），
    // 撤早了就会在"黑"与"新内容"之间露出上一屏 —— 用户实机看到的就是"CG 出现前闪一下 EXTRA 面板"。
    // 所以黑罩在 1.0 **停住**，直到 [startFade] 的 `hold` 判据成立（各入口的判据见 [_ex24_notes.md]），
    // 或安全超时 [FADE_HOLD_MAX]（4 秒，打 WARN 强行放行，绝不永久黑），再撤。
    private val FADE_IDLE = 0
    private val FADE_DOWN = 1               // 0 → 1：淡出到黑（32 帧，8/255 每帧）
    private val FADE_HOLD = 2               // 停在 1.0，等新内容就绪
    private val FADE_UP = 3                 // 1 → 0：CG 按 8/255 "逐渐显示"，其余一帧撤掉
    private val FADE_HOLD_MAX = 240f        // 安全超时 = 4 秒 @60fps

    @Volatile private var fadePhase = FADE_IDLE
    private var fadeT0 = 0L
    @Volatile private var fadeFrames = 32f          // 255/8 ≈ 32
    private var fadePending: (() -> Unit)? = null
    private var fadeHold: (() -> Boolean)? = null
    private var fadeWhy = ""
    private var fadeUpFrames = 0f
    private var fadeHeld = 0f
    private var fadeHoldLogged = false
    @Volatile private var fadeReleaseFlag = false   // 外部线程显式放行（影片首帧 / 加载失败）
    private var fadeLv = 0f

    // EX470：旧的墙钟版 framesSince 已删（统一走上面的逻辑帧版）

    /**
     * 开始一段"淡出到黑 → 执行 [then] → 等新内容就绪 → 撤黑"的转场（转场进行中重复调用会被忽略）。
     *
     * @param hold     撤黑判据（**GL 线程**每帧求值；null = 到黑立刻执行 then 并撤罩，不退化的行为）
     * @param upFrames 放行后黑罩淡回 0 的帧数：0 = 一帧撤掉（面板/影片）；`FADE_UP_CG` = CG 的 8/255 渐显
     * @param why      日志用的入口名（`extra`/`config`/`help`/`cg`/`movie`/`diary`）
     * @param then     到纯黑那一帧执行一次的切换（只这一次）
     */
    fun startFade(hold: (() -> Boolean)? = null, upFrames: Float = 0f,
                  why: String = "", downFrames: Float = 32f,
                  then: (() -> Unit)? = null) {
        if (fadePhase != FADE_IDLE) {
            // EX297 诊断：以前这里静默 return —— 只要上一段黑罩没回到 IDLE，后来的入口
            // （HELP/CONFIG）就**永远没有淡黑过程**，表现就是"黑屏速度不对/啪一下变黑"。
            AppLog.i("Plamemo", "fade ignored（why=" + why + "）：上一段还在 phase=" + fadePhase +
                    "，强制接管")
            fadePhase = FADE_IDLE
            fadeHold = null
            fadePending = null
            fadeReleaseFlag = false
        }
        fadeFrames = downFrames
        fadeT0 = android.os.SystemClock.uptimeMillis()
        fadePending = then
        fadeHold = hold
        fadeWhy = why
        fadeUpFrames = upFrames
        fadeReleaseFlag = false
        // EX24：CG 的"逐渐显示"改由黑罩放行曲线执行 ⇒ 贴图自己的 8/255 淡入要关掉（见 drawExtraCg）
        cgRevealByFade = upFrames > 0f
        fadePhase = FADE_DOWN
        AppLog.i("Plamemo", "fade → black 开始（" + fadeFrames.toInt() + " 帧，why=" + why +
                (if (hold != null) "，停黑等新内容" else "，到黑即撤") + "）")
    }

    /**
     * 显式放行黑罩（EX24）：给"就绪信号来自别的线程"的入口用 ——
     * media3 `onRenderedFirstFrame`（影片首帧）、CG 解码失败等。GL 线程在下一帧消费。
     */
    fun releaseFade(why: String) {
        fadeReleaseFlag = true
        AppLog.i("Plamemo", "fade release 请求（" + why + "）")
    }

    /**
     * EX46-④：**直接从全黑起一段遮罩（没有淡到黑的过程）**，随后由 [releaseFade] 放行、按
     * `upFrames` 帧淡回去。给"MOVIE 鉴赏播完/中断后回面板"用。
     *
     * 为什么要这个而不是 [startFade]：影片是盖在 GL 之上的 `PlayerView`，GL 的黑罩在它下面，
     * 所以"淡到黑"这段在影片还开着的时候根本看不见；而原版这一段也不是淡到黑 —— 脚本
     * `MyMovieModeFunction.thread_movie()`（override.nut:5253-5270）尾声是
     * `this.setMotion("show2")`，数据 `pm_extra_movie.json` 的 `movie/show2` 里
     * `base = tex#002/0004` 从 t=0 的 **opa 255** 线性降到 t=30 的 0（lastTime=31）
     * ⇒ 原版就是"影片一停，先是一整屏黑，再用 31 帧把面板淡出来"。
     *（同一套曲线的反向是 `hide2`（t=0 opa 0 → t=30 满），那就是起播前的"变黑"。）
     *
     * 兜底：这里进的是 FADE_HOLD，撤罩判据传 null ⇒ 只有 [releaseFade] 或
     * [FADE_HOLD_MAX]（4 s）能放行；放行后走 FADE_UP，**一定**会回到 0，不会停在黑屏。
     */
    fun coverBlackNow(upFrames: Float, why: String) {
        // 已经在"停黑等就绪"那一拍（例如影片起播的黑罩还没被首帧放行、或 onPlayerError 刚
        // releaseFade 但 GL 线程还没消费）⇒ **直接接管**：本来屏上就是全黑，改成"撤罩时淡回"。
        // 这种接管很关键，否则"瘦包没影片 → 立刻 onPlayerError → 回面板"这条路上黑罩会被忽略。
        if (fadePhase == FADE_HOLD) {
            fadeWhy = why
            fadeUpFrames = upFrames
            fadeHold = null
            fadeReleaseFlag = false
            fadeHeld = 0f
            fadeHoldLogged = false
            AppLog.i("Plamemo", "cover black 接管进行中的停黑（why=" + why +
                    "，之后 " + upFrames.toInt() + " 帧淡回）")
            return
        }
        if (fadePhase != FADE_IDLE) {
            AppLog.i("Plamemo", "coverBlack 忽略（why=" + why + "，已有转场进行中 phase=" +
                    fadePhase + "/" + fadeWhy + "）")
            return
        }
        fadeT0 = android.os.SystemClock.uptimeMillis()
        fadeHeld = 0f
        fadePending = null
        fadeHold = null
        fadeWhy = why
        fadeUpFrames = upFrames
        fadeReleaseFlag = false
        fadeHoldLogged = false
        cgRevealByFade = false
        contentCover = 0f; titlePanelSettled = false
        fadePhase = FADE_HOLD
        AppLog.i("Plamemo", "cover black（立刻全黑，why=" + why + "，等 release 后 " +
                upFrames.toInt() + " 帧淡回；超时 " + FADE_HOLD_MAX.toInt() + " 帧兜底）")
    }

    fun fadeActive(): Boolean = fadePhase != FADE_IDLE
    fun fadeWhyName(): String = fadeWhy

    /** 当前这一帧的黑罩不透明度 0..1（并负责推进转场的四个阶段） */
    private fun fadeLevel(): Float {
        when (fadePhase) {
            FADE_DOWN -> {
                val t = framesSince(fadeT0)
                if (t < fadeFrames) return (t / fadeFrames).coerceIn(0f, 1f)
                // 到纯黑那一帧：执行挂起的切换（只这一次），然后停住等新内容（EX24）
                fadePhase = FADE_HOLD
                fadeT0 = android.os.SystemClock.uptimeMillis()
                fadeHeld = 0f
                fadeHoldLogged = false
                val p = fadePending
                fadePending = null
                // 撤黑判据只认**新画面**：先把上一屏的覆盖度清掉（见 [contentCover]）
                contentCover = 0f; titlePanelSettled = false
                AppLog.i("Plamemo", "fade → black 到全黑（" + fadeFrames.toInt() +
                        " 帧，why=" + fadeWhy + "）→ 执行切换，停黑等新内容")
                p?.invoke()
                return 1f
            }
            FADE_HOLD -> {
                fadeHeld = framesSince(fadeT0)
                val ready = fadeReleaseFlag || (fadeHold?.invoke() ?: false)
                // 取证：停黑第一帧必打一行（即使已就绪），之后没就绪时每 6 帧一行
                val hf = fadeHeld.toInt()
                if (!fadeHoldLogged || (!ready && hf % 6 == 0)) {
                    fadeHoldLogged = true
                    AppLog.i("Plamemo", "fade hold (why=" + fadeWhy + ", held=" + hf +
                            "f, ready=" + ready + ") drawn=" + f1(contentCover) +
                            " cg=" + (extraCgTex > 0) + " panelSettled=" + titlePanelSettled)
                }
                if (!ready && fadeHeld < FADE_HOLD_MAX) return 1f
                AppLog.i("Plamemo", "fade release (why=" + fadeWhy + ", held=" +
                        fadeHeld.toInt() + "f) " + (if (ready) "新内容就绪"
                        else "WARN 超时 " + FADE_HOLD_MAX.toInt() + " 帧 → 强行放行"))
                fadeReleaseFlag = false
                fadeHold = null
                cgRevealByFade = false
                if (fadeUpFrames <= 0f) {          // 面板 / 影片：原版就是"黑之后直接出现/播放"
                    fadePhase = FADE_IDLE
                    return 0f
                }
                fadePhase = FADE_UP               // CG：按 8/255 逐渐显示
                fadeT0 = android.os.SystemClock.uptimeMillis()
                return 1f
            }
            FADE_UP -> {
                val t = framesSince(fadeT0)
                if (t >= fadeUpFrames) {
                    fadePhase = FADE_IDLE
                    return 0f
                }
                return (1f - t / fadeUpFrames).coerceIn(0f, 1f)
            }
        }
        return 0f
    }

    // EX357（用户："还是会闪"）：**渲染器自己持有的一段"从全黑淡出"**，不依赖 UI 线程的 fadePhase。
    // 起因：coverBlackNow/releaseFade 是 UI 线程改状态，GL 线程可能已经按旧状态画完一帧 ⇒ 漏一帧标题。
    // 这里只存一个时间戳，GL 线程每帧自己算 alpha（t=0 时就是 1.0），所以**第一帧必然是全黑**。
    private var exFadeT0 = 0L
    private var exFadeFrames = 0f

    /**
     * EX358（用户："参考 EXTRA/CONFIG，完全可以做单独的黑幕层来控制和作为 load 背景"）：
     * **同一次调用里**完成"撤面板 + 黑幕压住 + 开始淡出"，顺序是 ①先起淡出（alpha=1）②再撤面板。
     * 这样即使 GL 线程在两次赋值之间渲染了一帧，那也是"面板 + 全黑"，不可能漏出标题；
     * 而黑幕层本身就是 LOAD 面板打开期间的背景，进出用的是同一张"黑"。
     */
    private var exitDbg = 0

    fun closeLoadToTitle(frames: Float = 32f) {
        exitDbg = 40               // EX358 取证：接下来 40 帧逐帧打日志
        startExitFade(frames)      // ① 先把黑幕 alpha 置 1（GL 侧下一帧必然全黑）
        screenStateName = null     // ② 再撤面板：标题在这层黑幕底下换上来
        AppLog.i("Plamemo", "load panel: closeLoadToTitle（黑幕保持 → " + frames.toInt() + " 帧淡回）")
    }

    /** 从全黑开始淡出（等价 PC 的 fade_in：一张全黑图，每帧把不透明度降 8/255） */
    fun startExitFade(frames: Float = 32f) {
        exFadeT0 = android.os.SystemClock.uptimeMillis()
        exFadeFrames = frames
        AppLog.i("Plamemo", "exit fade 开始：" + frames.toInt() + " 帧从全黑淡回")
    }

    private fun exitFadeAlpha(): Float {
        if (exFadeFrames <= 0f) return 0f
        val t = framesSince(exFadeT0)
        if (t >= exFadeFrames) {
            exFadeFrames = 0f
            AppLog.i("Plamemo", "exit fade 结束")
            return 0f
        }
        return (1f - t / exFadeFrames).coerceIn(0f, 1f)
    }

    /** 画一层全屏黑罩（在所有内容之上） */
    private fun drawFadeOverlay() {
        // EX237：进房黑幕也走这一层 —— GL 帧里"画房间的同一帧"就把黑罩盖上去，
        // 不会出现"房间先亮、黑幕下一帧才来"的错位。
        val lv = maxOf(fadeLv, glVeilAlpha(), exitFadeAlpha())
        if (exitDbg > 0) {
            AppLog.i("Plamemo", "exitFrame f=" + frameCount + " scr=" + (screenStateName ?: "-") +
                    " title=" + (titleState != null) + " lv=" + f2(lv) + " cover=" + f2(frameCover))
            exitDbg--
        }
        if (lv <= 0f) return
        drawSolid(-400f, -400f, 1760f, 1344f, 0f, 0f, 0f, lv)
    }

    // ---- EX24：撤黑判据（每个入口一条，见 work/_ex24_notes.md 的表）----
    //
    // 为什么不数"这一帧有没有部件"：部件的贴图是**第一次绘制时才上传**的（`motionPage`），
    // 上传之前 drawMotionParts 会 `continue` 掉它 —— 也就是"有部件 ≠ 屏上有像素"。
    // 所以判据取 [drawMotionParts] 的返回值：本帧**真的发出 drawQuad** 的那些部件
    // 的 (面积 × 不透明度) 之和 / 整屏面积（960×544）。0.25 表示"已有一块 1/4 屏大小的
    // 底板真的画上去了"（数据里 `pm_extra_panel.json` 的 `BG/show` 就是把整屏 `extra_bg`
    // 的 opa 从 0 升到满：layer[0] t=0 opa:0 → t=15 无 opa（=255））。
    private val COVER_READY = 0.25f
    @Volatile private var contentCover = 0f   // EXTRA 菜单 / 四个页面板（drawScreen ①②）
    /**
     * EX33-④：**本帧**所有 [drawMotionParts] 真正画上去的覆盖度之和（每帧在 onDrawFrame 归零）。
     * 和 [contentCover] 的区别：那个是"最近一次 drawScreen 的页面板"，会跨帧保留；这个只认这一帧。
     * 用途 = 黑帧兜底判据：这一帧真的没画上任何像样的东西才补菜单底座。
     */
    private var frameCover = 0f
    @Volatile private var cgRevealByFade = false
    /** CONFIG / HELP 的 `show` 是否播完（[panelReady] 的判据，由 [drawTitlePanel] 每帧置位） */
    @Volatile private var titlePanelSettled = false
    /** EX298：面板是否**已经画出过至少一帧**（撤黑判据用它，让 show 的淡入曲线可见） */
    @Volatile private var titlePanelDrawn = false

    /**
     * 面板类入口的撤黑判据（EXTRA 菜单）：新画面已经真的画出 ≥1/4 屏的实心部件。
     * EXTRA 进来时标题已经撤掉（`pendingTitleClear`），所以只要面板自己画出来了，撤黑就不会露上一屏。
     * （DIARY 正文页不用这个 —— 它没有黑罩：数据里 `diary/show` 自己就是跨在 MEMORY 面板上的
     *  15 帧淡入（opa 0→255），见 MainActivity 的 DIARY 分支说明。）
     */
    fun contentReady(): Boolean = contentCover >= COVER_READY

    /**
     * EX297：**标题面板（CONFIG / HELP）** 的撤黑判据。
     * 不能用 [contentReady]：那个覆盖率只在 EXTRA 的绘制分支里更新（`contentCover` 由
     * `drawMotionParts` 在 ①② 分支赋值），标题面板走另一条路 ⇒ 永远 false，黑罩会一直等到
     * [FADE_HOLD_MAX]（4 s）。标题面板的就绪信号是 `titlePanelSettled`（`show` 播完才置 true）。
     */
    fun titlePanelReady(): Boolean = titlePanelDrawn

    /**
     * CONFIG / HELP 的撤黑判据（EX24）：数据里的 `show` **播完**。
     *
     * 为什么不能用"画出部件"：这两个面板是**叠在标题之上**的（原版 `MotionPanelLayer`，
     * override.nut:6847 / 6892-6907），`CONFIG/show`（46 帧）/`help_title/show`（31 帧）
     * 是"从右侧滑进来并盖住标题"的过程 —— 播到一半就撤黑，屏上会**重新看见标题**
     * （实测首帧可见帧与标题的 NCC 0.84/0.89 > 与面板的 0.78），正是用户说的"黑屏撤太早"。
     * 播完之后面板完全就位，此刻撤黑屏上只有面板。
     */
    fun panelReady(): Boolean = titlePanelSettled

    /** CG 的撤黑判据：贴图**已上传**（`extraCg upload` 那条日志之后），出处 `Init2()` override.nut:3808-3818 */
    fun extraCgReady(): Boolean = extraCgTex > 0

    // ===== EX24：按下闪一下（`press`）=====
    //
    // 出处：`MotionButton.onPress`（motionpanel.nut:1206-1217）
    //   `this.setSelect(4, 1);  this.owner.onMotionButton(this);`
    // ⇒ 按下瞬间该按钮 `select` 变 4（press），**然后**才执行按钮动作。`setSelect` 只是
    // `setVariable("select", n, flag)` 透传（motionpanel.nut:849-851），4 由数据里的
    // `bt`/`select` 分派到 `press` 状态（`pm_extra_album.json` 的
    // `object.thumbnail.motion.bt`：t=0..4 → off/on/over/out/press，select 是 0..4 的离散参数）。
    //
    // 帧数：数据里 `press` 的"闪一下"只有**前 13 帧**（四页完全一致，t=0..12 是那圈白框闪，
    // t=13 那一帧把闪的层收掉，之后是 `over` 的收尾）——
    //   · ALBUM  `thumbnail/press` layer3 `album#000/album_movie_active` opa=200 @t=0、t=13 层结束；
    //            layer4 同图 mask=512 闪 t=0/4/8/12（t=12 之后 mask 1024 opa=0）
    //   · MOVIE  `thumbnail/press` layer3 `tex#000/0000` opa=200 @t=0、t=13 层结束；
    //            layer4 mask=512 闪 t=0/4/8/12
    //   · MUSIC  `bt_panel/press` layer1 `tex#000/0011` mask=512 闪 t=0/4/8/12、t=13 层结束
    //   · MEMORY `bt_memory/press` layer1 `tex#000/0002` opa=200 @t=0、t=13 层结束；
    //            layer2 mask=1536 闪 t=0/4/8/12
    // （13 帧 @60fps = 0.217 s，正好等于脚本里那串 `::sync()`×13 的长度。）
    private val PRESS_FLASH_FRAMES = 13f
    private var pressSlot = -1                 // 页局部槽号（与 `bt_NN` 同一套）
    /**
     * 按下那一帧的**已渲染帧号**（[frameCount]）。-1 = 还没被采样过。
     *
     * ⚠️ EX25 修正：这里以前用 `android.os.SystemClock.uptimeMillis()` 配 `framesSince()`（= 毫秒/16.7），
     * 也就是"13 帧"其实是 **217 ms 的墙钟**。而 `press` 的动画由**实例时钟（帧数）**推进：
     * 渲染只要掉到 45 fps，217 ms 里只画得出 ~9 帧 ⇒ 数据里第 3 段（t=8..11 的第二次闪）
     * 被截掉（实测日志 `add` 序列 = 1111 0000 1，只有 9 帧）。引擎口径是帧（脚本
     * `for(local i=0;i<13;i++) ::sync()`，ALBUM 3562 / MUSIC 4602 / MOVIE 5219 / MEMORY 5619），
     * 所以改成数**渲染帧**：任何帧率下都正好 13 帧。
     */
    private var pressFrame0 = -1
    private var pressThen: (() -> Unit)? = null

    /**
     * 点格子的第一拍：该格 `select=4`（press）保持数据里的 13 帧，然后执行 [then]（开始淡出转场）。
     * `cell` 是**页局部槽号**（与 `extraHit` 的 `cell:N` 同一个 N）。
     * 只有 GL 线程的 [tickPress] 会推进它 —— 数的是**渲染帧**，不是毫秒（见 [pressFrame0]）。
     */
    fun extraPressCell(cell: Int, then: () -> Unit) {
        pressSlot = cell
        // -1 = **还没被采样过**：由 GL 线程在第一帧真的把 `select=4` 喂进面板时锁存帧号。
        // 直接在 UI 线程取 `frameCount` 会差一帧：那一帧的 `extraPanelVars` 已经算完了，
        // 于是屏上先画一帧 `over` 再进 `press`（13 帧里第一帧 add=0，见 notes §1.5）。
        pressFrame0 = -1
        pressThen = then
        AppLog.i("Plamemo", "extra: press cell=" + cell + " → select=4，闪 " +
                PRESS_FLASH_FRAMES.toInt() + " 帧（motionpanel.nut:1208；数据 press t=0..12，帧计数）")
    }

    /** 正在按下的格子（-1 = 没有）；**只读**，给日志/探针用（锁存只发生在 [pressCellActiveOrLatch]） */
    private fun pressCellActive(): Int = pressSlot

    /**
     * 只由 [extraPanelVars] 调用：第一次真的把 `select=4` 喂进面板时**锁存帧号**。
     *
     * 为什么不能在这里之外锁存：[extraPressCell] 跑在 UI 线程，可能落在 GL 帧的
     * "算完 vars、还没采样"之间 —— 那一帧屏上画的还是 `over`（日志里 press=1 但 add=0）。
     * 锁存放在"写 select=4 的同一个函数里"，数的就一定是**画了 press 的帧**。
     */
    private fun pressCellActiveOrLatch(): Int {
        if (pressSlot < 0) return -1
        if (pressFrame0 < 0) pressFrame0 = frameCount
        return pressSlot
    }

    /** 已经闪了几帧（press 期间给日志用） */
    private fun pressFrame(): Int =
            if (pressSlot < 0 || pressFrame0 < 0) 0 else frameCount - pressFrame0

    /** 每帧一次（GL 线程）：闪够 13 帧就叫起挂着的转场 */
    private fun tickPress() {
        if (pressSlot < 0 || pressFrame0 < 0) return
        if (pressFrame() < PRESS_FLASH_FRAMES.toInt()) return
        val slot = pressSlot
        pressSlot = -1
        // EX47-②（用户："那圈蓝色描边本来应该闪、现在不闪"）—— 13 帧 press 闪完**回到 2(over)**。
        //
        // 蓝框是哪一层（数据 assets/motion/pm_extra_music.json → object.bt_panel）：
        //   每行底板 = tex#000/0010（1,474,674x58 素板）与 tex#000/0011（1,534,674x58
        //   **带浅蓝描边的那块板**，即用户说的"外面那圈蓝框"）。
        //   · off   = 0010 静态（无蓝框）
        //   · on    = 0011 静态
        //   · **over = 60 帧、loopTime=0**：panel2(0011) opa 255 @t=0 → 100 @t=30 → 255 @t=59，
        //     1 秒一轮的呼吸/闪；panel1(0010) 同时 255→0。这是**唯一**让蓝框动的状态，
        //     也是引擎 onEnter 的落点（motionpanel.nut:892-900 onEnter → setSelect(2)）。
        //   · out   = 16 帧：0011 opa 255→0（离焦淡出）
        //   · press = 13 帧：0011 在 t=0 / t=8 带 color:-1（加法白闪）、t=4 / t=12 复原；
        //     lastTime=13 ⇒ 停在末帧就是**静态 0011**（蓝框不动）。
        //
        // EX46-① 曾让 MUSIC 点完停在 4(press) 末帧，于是蓝框既没有 press 后的 over 呼吸、
        // 也没有任何动画。原版 onPress 只有 13 帧，之后指针仍在该行 ⇒ 焦点保持 ⇒ 落回 over，
        // 蓝框继续 1 秒一轮地闪。停止（同曲再点）与开始走同一条 press→over，本函数不改 select。
        if (extraTab == 1 && slot in slotSel.indices) {
            // 旧焦点一律收掉（保持"只有一个焦点"），被按的这一格回到 over
            for (i in slotSel.indices) {
                if (i != slot && (slotSel[i] == 1 || slotSel[i] == 2 || slotSel[i] == 4)) slotSel[i] = 0
            }
            slotSel[slot] = 2
            if (slot != pageFocus) pageFocus = slot
            AppLog.i("Plamemo", "extra: press 闪完 → select=2(over)（MUSIC：0011 蓝框 60 帧循环 255→100→255，motionpanel.nut:894）slot=" + slot)
        }
        val p = pressThen
        pressThen = null
        AppLog.i("Plamemo", "extra: press 闪完（" + PRESS_FLASH_FRAMES.toInt() +
                " 帧，帧计数）→ 开始转场")
        p?.invoke()
    }

    // ===== EX25：按格取证的探针（`--ei celldbg 1`）=====
    //
    // 为什么需要它：press 这一路"变量进去了 / 状态也切了"都只能证明**采样器**对，证明不了
    // **屏上真有像素变化**。所以这里每帧把"本次按下的那一格"矩形内的**部件**列出来
    // （label / 贴图·图标 / 不透明度 / `blendFor()` 之后的实际混合模式）。一次点击十几行
    // 连起来就是"按下→闪→转场"的部件级证据（`work/_r26_accept.py` 会解析这些行）。
    // 只在带 `--ei celldbg 1` 时跑，正常流程零开销。
    // 注：**不**读像素 —— 模拟器上 `glReadPixels` 读默认帧缓冲拿到的是不随帧更新的旧内容
    // （整屏淡到全黑时读数仍恒为 134.7），像素证据一律走宿主侧录屏（notes §5.1）。
    @Volatile private var cellDbg = false
    fun setCellDbg(b: Boolean) { cellDbg = b }

    private fun probeCell(parts: List<MotionDoc.Part>) {
        val pr = pressCellActive()
        val idx = if (pr >= 0) pr else pageFocus
        val r = extraCellRects().getOrNull(idx) ?: return
        val x0 = r[0]; val y0 = r[1]; val w = r[2]; val h = r[3]
        val inside = parts.filter {
            it.cx >= x0 - 1f && it.cx <= x0 + w + 1f && it.cy >= y0 - 1f && it.cy <= y0 + h + 1f
        }
        val desc = inside.joinToString(",") {
            it.label + ":" + it.tex + "/" + it.icon + "@" + f1(it.opa * 255f) + "/bm" + blendFor(it)
        }
        val add = inside.count { blendFor(it) == 17 }
        // `press=1` 只报**屏上真的画了 press** 的帧（`pressFrame0` 已锁存）：UI 线程可能在
        // 本帧算完 vars 之后才 set，那一帧屏上还是 `over`，报 1 会多算一帧。
        val drawn = pressSlot >= 0 && pressFrame0 >= 0
        AppLog.i("Plamemo", "cellparts f=" + frameCount + " tab=" + extraTab +
                " i=" + idx + " press=" + (if (drawn) 1 else 0) +
                " cell=[" + f1(x0) + "," + f1(y0) + " " + f1(w) + "x" + f1(h) + "]" +
                " parts=" + inside.size + " add=" + add + " [" + desc + "]")
    }

    // ===== 标题菜单的 CONFIG / HELP 两个 motion 面板（EX15）=====
    //
    // 脚本入口（`work/script_src/override.nut`）：
    //   · CONFIG：`title_config` L6635-6639 → `openConfig()` L6845-6848 →
    //     `openMenuPanel("motion/config.psb", "CONFIG", ::MyConfigModeFunction(), true)`
    //     ⇒ 包 `motion/config`、对象 **`CONFIG`**、state `show`(46)/`normal`(4)/`hide`(26) +
    //     12 条 `trans_XtoY`(30)（四个页签 basic/text/sound/voice 之间切换）。
    //     `CONFIG/normal` 自带参数 `state2`（0..3，就是当前页签），页签按钮与右侧面板都由它驱动。
    //   · HELP：`title_help` L6776-6781 → `openHelp(true)` L6892-6907 → 包 `motion/pm_help`、
    //     **从标题进来用对象 `help_title`**（`chara = fromTitle ? "help_title" : "help"`，L6895-6900），
    //     states `show`(31)/`normal`(1)/`hide`(21)。内容全在 `tex-texture.png` 里（没有文字对象）。
    //
    // 进出场沿用 EXTRA 那套：记起始时刻，按数据里的 `lastTime` 播 `show`/`hide`，播完落到 `normal`/关闭。
    @Volatile private var titlePanel: String? = null      // "config" | "pm_help"；null = 没开
    /**
     * EX442：这次 HELP 是**游戏内**（系统菜单）打开的还是标题菜单打开的。
     * PC `openHelp(fromTitle)` 用的是两个对象（`override.nut:6892-6907`）：
     *  · 标题 → `help_title`：整张图 16 帧淡入（现状）；
     *  · 游戏内 → `help`：**type=7 掩膜从舞台左上角 32×32 长到整屏**（31 帧），
     *    所以观感是"从左上角开始显示、向四周扩散"（用户 2026-11-19 的描述）。
     */
    @Volatile private var helpFromAdv = false
    // EX544（用户：「config 关闭时闪烁依旧存在，但不是百分百」）：**竞态** ——
    // `tpClosing = true` 写在 `tpCloseT0 = now` 之前，而且 tpCloseT0 不是 @Volatile：
    // GL 线程可能先看到 closing=true、却读到 tpCloseT0=0 ⇒ `framesSince(0)` 返回 1e9 ⇒
    // 判定"已经播完"，面板**一帧就消失**（不走 hide）。所以是"时有时无"的闪。
    // 处理：两个字段都 @Volatile，并且**先写时间再置 flag**。
    private var tpOpenT0 = 0L
    @Volatile private var tpCloseT0 = 0L
    @Volatile private var tpClosing = false
    /** 面板 hide 播完、titlePanel=null 后回调（MainActivity 在这里重新 show 标题菜单） */
    /** 面板 hide 播完的回调，参数 = 刚关闭的面板名（`config` / `pm_help`；EX364 起带名字，用来恢复菜单光标） */
    @Volatile var onTitlePanelClosed: ((String) -> Unit)? = null

    /** PC MotionPanelLayer.onProcess 的 playMotion("hide", 8)：关闭是**8 帧**，不是数据里的 13/26 帧 */
    @Volatile private var tpCloseFrames = 0f
    /** CONFIG 当前页签（`CONFIG/normal` 的参数 `state2` 0..3 = basic/text/sound/voice） */
    @Volatile private var cfgTab = 0
    private var cfgTransName: String? = null
    // ===== EX306：CONFIG 两级模型（用户拍板："点页签要像 EXTRA 那样先把容器收起来，
    //        这肯定能做到，我们可以自创无面板作为状态"）=====
    //
    // level 1（自创"无面板"）：**只画左列四页签**（背景 / 竖线 / 未选圈 / 已选的红字+短长线），
    //        右面板（白卡 `basic_win`、页头 `basic_caption`、各行 `cursorbase`/`on`/`off`/
    //        `toggle_wbtaku`/`togglebt`/`slider*`...）以及底部 `nav_ガイド帯` **一律不画**。
    //        依据：`--ei cfgdbg 1` 实测一帧（`CONFIG/normal state2=0`，31 个部件）——
    //        左列全部在 `cx ≤ 58`（`backlog@58,98(103x21)`、`外まる*@37`、`縦ライン@40`），
    //        唯一的例外是选中行长红线 `線選択2@562,98(795x22)`（它属于左列的"选中下划线"，要留）；
    //        右面板的部件 cx 从 `on@352` 到 `basic_caption@888`，加上 `basic_win@588(745x471)`。
    //        所以判据用**层名白名单**（不是 cx 阈值：`線選択2` 的 562 会误伤）。
    // level 2：右面板开着（= EX305 的状态）。
    //
    // 交互（与 EXTRA 的"菜单 ↔ 容器"同构）：
    //   · 从标题进来 → level 1；
    //   · level 1 点页签 → 选中（数据 trans 的 over/out 动画照播）+ **拉起右面板**，`ok`；
    //   · level 2 点左列任意一行（含当前行）→ **收起右面板回 level 1**、选中不变，`cancel`；
    //   · BACK：level 2 → 收起回 level 1；level 1 → 才关整个 CONFIG（沿用 hide 8f）。
    //
    // 动画：收起 = 右面板那批 part 在 [CFG_PANEL_ANIM_FRAMES] 帧内向**右滑 + 淡出**（滑完不再画）；
    //       展开：切页签时先用数据 `trans_XtoY`（左列动画 30 帧、右面板此时不画），trans 播完再
    //       用同一套"滑入 + 淡入"把人拉起来 —— 与 EXTRA"点行先变红、页面再滑进来"是同一个两拍。
    /** EX303/EX305：页签列右缘（**由每帧实际画出的字模右缘算**；没量到就退回 [CONFIG_TAB_STRIP_RIGHT]） */
    @Volatile private var configTabStripRight = CONFIG_TAB_STRIP_RIGHT
    private var cfgTransT0 = 0L

    /** EX306：true = level 2（右面板开着）；false = level 1（自创的无面板状态） */
    @Volatile private var cfgPanelOpen = false
    /** EX306：右面板**视觉**进度 0..1（0 = 完全收起、不画；1 = 完整显示） */
    @Volatile private var cfgPanelP = 0f
    private var cfgPanelFrom = 0f
    /** 动画起点（uptimeMillis；0 = 没在动）。UI 线程读它判 busy ⇒ volatile */
    @Volatile private var cfgPanelT0 = 0L
    /** 本次滑入/滑出的时长（帧）。EX309：不同入口不同（收起/同页签 31、换页签 7） */
    private var cfgPanelDur = CFG_PANEL_ANIM_FRAMES
    /** EX545：下一次 tick 时把动画起点重置为"现在"（见 tickCfgPanel） */
    private var cfgPanelClockArmed = false

    /** EX311：右面板刚起来时的"蓝框首帧门闩"（剩几帧不画 cursor，防整屏蓝底闪一下） */
    private var cfgCursorGate = 0

    /**
     * EX318：每一行上一次是不是"焦点行"、以及"刚失去焦点"那一行要把 `out` 播到哪一刻。
     * 起因（用户："打开面板时选中蓝框出现又收回"）：以前对**没被选中的行**一律喂 3(`out`)，
     * 而 `out` 的第 0 帧是"全亮"（cursor 对象的 out 状态：レイヤ1 从 153 滑到 -389、cursorbase 15 帧淡出）
     * ⇒ 面板一打开，所有行都从"全亮"开始往回缩。现在只在**真的失去焦点**时播一次 `out`。
     */
    private var cfgSelWas = BooleanArray(0)
    private var cfgSelOutUntil = LongArray(0)
    /** 光标 `out` 的帧数（数据里 cursor 对象 out 状态的 lastTime = 16） */
    private val CFG_CURSOR_OUT_FRAMES = 16f
    /** EX325（取证）：跳过某个 icon 的部件（`--es skipicon 0070`），用来定位"外层胶囊灰点"是谁画的 */
    @Volatile private var skipIcon = ""
    fun setSkipIcon(s: String?) { skipIcon = s ?: "" }

    /**
     * EX325（用户："点击或拖动后一直亮着，直到点击/拖动其他选项、蓝框消失、面板收起"）：
     * **点亮的滑条行**。按下某根滑条 → 点亮它并保持；点/拖别的行、蓝框收起（cfgOnTab）、收起/关闭面板、换页签
     * 都会把它清掉。点亮用 `select=1(on)`（数据里 on 与 press 同色：`0x999999` ⇒ 1.2 倍提亮），
     * 正在按/拖那根仍用 4(press)。
     */
    private var cfgLitRow = -1

    /**
     * EX328（用户："选中态消失时的动态效果没搞"）：把点亮的那一根**降下来**时不要瞬间断，
     * 让它播数据里的 `out`（12 帧：压暗/提亮复原 + 内圈淡出），与"松手"用的是同一条动画。
     */
    private fun unlatchCfgSlider(alsoClearDrag: Boolean = false) {
        if (cfgLitRow >= 0) {
            cfgSliderOutRow = cfgLitRow
            cfgSliderOutUntil = android.os.SystemClock.uptimeMillis() + (12 * 1000f / 60f).toLong()
            AppLog.i("Plamemo", "config slider unlit row=" + cfgLitRow + "（播 out 12 帧）")
            cfgLitRow = -1
        }
        if (alsoClearDrag) cfgDragRow = -1
    }

    /** EX322：滑条 press 松开后播 `out`（数据 12 帧，点线环淡出）用的"哪一行 + 到什么时候" */
    private var cfgSliderOutRow = -1
    private var cfgSliderOutUntil = 0L
    /**
     * EX318：把面板动画/关闭钉在第 N 帧（-1 = 正常）。截图对照「收起 15 帧 / 关闭 26 帧」用，
     * 与 `--ei dragfx`/`fxfrz` 同类的一次性取证开关。
     */
    @Volatile private var cfgPauseFrame = -1
    fun setCfgPauseFrame(n: Int) { cfgPauseFrame = n }
    /** EX318：面板动画逐帧取证（`--ei cfganim 1`，最多 80 行） */
    @Volatile private var cfgAnimDbg = false
    private var cfgAnimLeft = 0
    fun setCfgAnimDbg(b: Boolean) { cfgAnimDbg = b }
    /** EX306：level 1 点了**另一个**页签 = 先播 trans（左列动画），播完再把右面板拉起来 */
    @Volatile private var cfgRevealAfterTrans = false
    //
    // ===== EX307：底部引导条（蓝条上的文字）=====
    // 数据链（`--ei cfgdbg 1` 里能看到 `guide@…` 与 `guidetext@…`）：
    //   CONFIG/* → 层 `guide`(type3, src=guide) → 对象 `guide/guide` → 层 `guidetext`(src=gui_text, icon=guide)
    //   → 对象 `gui_text/guide`（参数 `guide` 0/1：0=normal 静态、1=on 滑入动画）
    //   → `gui_text/normal`（参数 `type` 0..27，`g0` 层 28 帧 = 27 张引导文字 + 1 张空）。
    // 我们以前**从没喂过** `guide`/`type` ⇒ type 恒 0 ⇒ 蓝条一直空。参数 id 全包唯一（只在 gui_text 里），
    // 但仍用 `layerVars` 的 `guide::type` / `guide::guide` 精确喂到 `guide` 那棵子树，避免以后串味。
    // PC 口径：changeNaviMsg（override.nut:2332-2362）算序号、updateGuide（2852-2876）喂值并做
    // 「先清零、下一帧再喂新值」的滑入动画。
    /**
     * EX308：CONFIG 的蓝条状态机（与 EXTRA 共用 [GuideBar]）。
     * `clearFirst=true` ⇒ 序号变化时先 guide=0/type=0、下一帧再喂（数据 `on` 的滑入才会播）。
     */
    private val guideCfg = GuideBar("config", clearFirst = true)

    /** EX310 取证（`--ei guidedbg 1`）：换字后逐帧打引导文字/三角的位置与不透明度 */
    @Volatile private var guideDbg = false
    private var guideTrace = 0
    fun setGuideDbg(b: Boolean) { guideDbg = b }

    fun titlePanelOpen(): Boolean = titlePanel != null
    fun titlePanelName(): String? = titlePanel

    fun openTitlePanel(pkg: String, adv: Boolean = false) {
        // EX442（用户："系统菜单在打开子层时不关闭，从所有子层返回时都显示系统菜单"）：
        // 菜单**保留**，只把入场动画收尾（面板盖在上面时 drawSysMenu 不会被调用，
        // 停在 \`on\` 中间反而会在关面板那一拍"接着播动画"）。
        if (sysMenuOn) { sysMenuClosing = false; sysMenuOpening = false }
        // 菜单开着时对话窗是收起的（MSGWIN/hide），关面板回游戏也不该把它放出来 ——
        // 由 drawSysMenu 的 \`out\` 播完那一拍统一恢复（EX425/441）。
        helpFromAdv = adv
        titlePanel = pkg
        tpOpenT0 = android.os.SystemClock.uptimeMillis()
        tpClosing = false
        tpCloseT0 = 0L
        titlePanelSettled = false        // EX24：`show` 还没播完
        titlePanelDrawn = false          // EX298：撤黑判据（画出第一帧即放行）从 false 起算
        // 2026-11-09（交叉检查·确定 3）：YESNO_INIT 的 flag 只在「是/否」里清 —— 打开/关闭面板时
        // 必须一并清掉，否则“按 Y 弹确认 → BACK 关面板”之后 flag 残留，下一次任意弹窗里按 Y
        // 会被当成「确认复原」把设置清掉。
        cfgConfirmRestore = false
        cancelYesNo()
        if (pkg == "config") {
            // EX305：PC 的 `openConfig()` 每次 `::MyConfigModeFunction()` 都是新实例（m_tab = 0），
            // 所以每次打开都落在第 1 页 BASIC。
            // EX306：从标题进来落在 **level 1**（只有左列），右面板等用户点页签才拉起。
            cfgTab = 0
            cfgTransName = null
            cfgFocus = 0
            cfgOnTab = true
            cfgPanelOpen = false
            cfgPanelP = 0f
            cfgPanelFrom = 0f
            cfgPanelT0 = 0L
            cfgRevealAfterTrans = false
            // EX318：打开时清光标状态 —— 所有行从 off 起步，绝不能出现"先亮一下再缩回"
            cfgSelWas = BooleanArray(0)
            cfgSelOutUntil = LongArray(0)
            cfgSliderOutRow = -1
            cfgSliderOutUntil = 0L
            cfgLitRow = -1
            // EX307/EX308：引导条重新算（reset ⇒ 下一帧喂 type=tab+1）
            guideCfg.reset()
            startOpenProbe("config-title")   // EX309：从标题进 CONFIG 的耗时（show 压缩后）
        }
        AppLog.i("Plamemo", "title panel open: " + pkg)
    }

    /** 返回键：开始播 `hide`；已经在下落中则返回 false（让调用方自己处理） */
    /** 关闭面板时的"到全黑才撤"：不播 hide，直接清 panel（黑罩已经全黑） */
    fun dismissTitlePanelNow() {
        titlePanel = null
        tpClosing = false
        tpCloseT0 = 0L
        titlePanelSettled = false
        cfgConfirmRestore = false   // 同上：关面板即作废确认态
        cancelYesNo()
    }

    fun titlePanelBack(frames: Float = 0f): Boolean {
        if (titlePanel == null) return false
        if (tpClosing) return true
        // EX544：先写时间/帧数，最后才置 closing（GL 线程看到 closing=true 时时间一定已就绪）
        tpCloseFrames = frames
        tpCloseT0 = android.os.SystemClock.uptimeMillis()
        tpClosing = true
        AppLog.i("Plamemo", "title panel close: " + titlePanel)
        return true
    }

    /** CONFIG 页签 +1/-1：播数据里的 `trans_<a>to<b>`（30 帧），播完落 `normal` + `state2` = 新页签 */
    /** 点某个页签：绝对跳转（播 `trans_<当前>to<目标>`，30 帧）；点已选中的页签不重播 */
    fun configTabTo(n: Int): Boolean {
        if (titlePanel != "config") return false
        if (n !in 0..3 || n == cfgTab) {
            AppLog.i("Plamemo", "config tab 已是 " + n + "（不重播动画）")
            return false
        }
        cfgTransName = "trans_" + (cfgTab + 1) + "to" + (n + 1)
        cfgTransT0 = android.os.SystemClock.uptimeMillis()
        AppLog.i("Plamemo", "config tab " + cfgTab + " → " + n + " (" + cfgTransName + ")")
        cfgTab = n
        cfgFocus = 0
        cfgOnTab = true
        unlatchCfgSlider()
        return true
    }

    fun configTabStep(d: Int): Boolean {
        if (titlePanel != "config") return false
        val to = (cfgTab + d + 4) % 4
        if (to == cfgTab) return false
        cfgTransName = "trans_" + (cfgTab + 1) + "to" + (to + 1)
        cfgTransT0 = android.os.SystemClock.uptimeMillis()
        AppLog.i("Plamemo", "config tab " + cfgTab + " → " + to + " (" + cfgTransName + ")")
        cfgTab = to
        cfgFocus = 0
        cfgOnTab = true                      // 切页签 ⇒ 光标回到页签栏（下一次 B 才是"关闭"）
        return true
    }

    fun configTab(): Int = cfgTab

    // ================= EX306：CONFIG 两级模型（level 1 = 自创"无面板"） =================

    /** 当前是否 level 2（右面板开着）。level 1 = 只有左列四页签。 */
    fun configPanelOpen(): Boolean = cfgPanelOpen

    /**
     * EX307（调试）：直接以 **level 2** 打开某一页（`--ei cfgpanel 1 --ei cfgtab 0..3`）。
     * 只为逐页截图/位置核对用，不影响正式交互。
     */
    fun configDebugOpenTab(n: Int) {
        if (titlePanel != "config") return
        cfgTab = n.coerceIn(0, 3)
        cfgOnTab = true
        cfgFocus = 0
        cfgPanelOpen = true
        cfgPanelP = 1f
        cfgPanelT0 = 0L
        cfgRevealAfterTrans = false
        guideCfg.reset()
        AppLog.i("Plamemo", "config(cfgtab=" + n + ") → level 2 直开第 " + (n + 1) + " 页")
    }

    /** EX306：收起/展开动画进行中（或 trans 播完待拉起）→ 点击一律吞掉，与 EXTRA 的 extraBusy 同口径 */
    fun configPanelBusy(): Boolean = cfgPanelT0 != 0L || cfgRevealAfterTrans

    /**
     * EX306：点左列第 i 行（与 EXTRA 的 [extraTapRow] 同构）。返回：
     *   "open"       level 1 → 拉起右面板（点的是当前页签，没有切页，直接滑入）；
     *   "open-anim"  level 1 → 选中了**另一个**页签（先播数据 `trans_XtoY`，播完再拉起）；
     *   "close"      level 2 → 收起右面板回 level 1（**选中不变**）；
     *   "busy"       动画/转场中，吞掉。
     * 音效由 MainActivity 按返回值播（open* → ok，close → cancel）。
     */
    fun configTabClick(i: Int): String {
        if (titlePanel != "config" || i !in 0..3) return "miss"
        if (cfgPanelT0 != 0L) {
            AppLog.i("Plamemo", "config: 左列点击 i=" + i + " 动画中 → 忽略（busy）")
            return "busy"
        }
        if (cfgPanelOpen) {
            // EX320（用户："有选中蓝框时，点左侧先取消蓝框，再点一下收起面板"）：
            // 行上有蓝框（cfgOnTab=false）⇒ 第一次点左列只把光标收回页签栏（蓝框播 out 消失），
            // 面板**不动**；第二次点才收起。返回 "blur" 让调用方播 `cursor`（焦点变更）而不是 cancel。
            if (!cfgOnTab) {
                cfgOnTab = true
                cfgFocus = 0
                unlatchCfgSlider()          // EX328：熄灯也走 12 帧 out（不是瞬间断）
                AppLog.i("Plamemo", "config: 左列点击 i=" + i + "（level 2，行上有蓝框）→ 先收回焦点、面板不动")
                return "blur"
            }
            startCfgPanel(false)
            AppLog.i("Plamemo", "config: 左列点击 i=" + i + "（level 2）→ 收起右面板回 level 1，选中保持 " + cfgTab)
            return "close"
        }
        if (cfgRevealAfterTrans) {
            AppLog.i("Plamemo", "config: 左列点击 i=" + i + " trans 还在播 → 忽略（busy）")
            return "busy"
        }
        if (i == cfgTab) {
            cfgFocus = 0
            cfgOnTab = true          // 刚点了页签 ⇒ 焦点回到页签栏（PC changePage → onStart 的 moveFocusToTab）
            startCfgPanel(true)
            startOpenProbe("config") // EX309：同页签展开 = 31 帧滑入
            AppLog.i("Plamemo", "config: 左列点击 i=" + i + "（level 1，当前页签）→ 拉起右面板")
            return "open"
        }
        // 点了另一个页签：先让左列变红（数据 trans 的 over/out），播完再拉起右面板 ——
        // 与 EXTRA「点行先变红、页面再滑进来」的两拍同构。
        val moved = configTabTo(i)
        cfgRevealAfterTrans = moved
        if (moved) startOpenProbe("config")   // EX309：换页签展开 = 24 帧 trans + 7 帧滑入
        AppLog.i("Plamemo", "config: 左列点击 i=" + i + "（level 1）→ 选中第 " + (i + 1) +
            " 页，trans 播完拉起右面板")
        return if (moved) "open-anim" else "open"
    }

    /** EX306：BACK / B —— level 2 收起回 level 1（不关面板）；level 1 返回 false 交给调用方关面板。 */
    fun configCollapsePanel(why: String): Boolean {
        if (titlePanel != "config" || !cfgPanelOpen || cfgPanelT0 != 0L) return false
        // EX320：行上有蓝框时，B 也只是收回焦点（与点左列同一口径），面板等第二次才收。
        if (!cfgOnTab) {
            cfgOnTab = true
            cfgFocus = 0
            unlatchCfgSlider()          // EX328：熄灯也走 12 帧 out
            AppLog.i("Plamemo", "config: 收起请求（" + why + "）→ 行上有蓝框，先收回焦点、面板不动")
            return true
        }
        startCfgPanel(false)
        AppLog.i("Plamemo", "config: 收起右面板（" + why + "）→ level 1，选中保持 " + cfgTab)
        return true
    }

    /**
     * EX306/EX309：右面板的滑入/滑出。`dur` 是个案时长（帧）：
     *   · 收起 / 同页签展开 = [CFG_PANEL_ANIM_FRAMES]（31，与 EXTRA 的页面 show/hide 同值）；
     *   · 点另一个页签 = [CFG_EXPAND_REVEAL]（7）—— 前面已经让数据 trans 播了 24 帧。
     */
    private fun startCfgPanel(open: Boolean, dur: Float = CFG_PANEL_ANIM_FRAMES) {
        // EX325/EX328：面板收起也熄灯（走 12 帧 out）
        if (!open) unlatchCfgSlider(true)
        // EX316 的 2 帧 opa 门闩、以及 EX316 的"首帧喂静态终态"都已删 —— 两者都只是把 flash 推后，
        // 真正的病根是"没选中的行也在喂 out"，见 cfgLayerVars 的 EX318 说明。
        if (cfgAnimDbg) cfgAnimLeft = 80
        cfgPanelOpen = open
        cfgPanelFrom = cfgPanelP
        cfgPanelDur = dur
        cfgPanelT0 = android.os.SystemClock.uptimeMillis()
        cfgPanelClockArmed = true     // EX545：第一帧绘制时再把起点对齐到"现在"
        if (Math.abs(cfgPanelFrom - (if (open) 1f else 0f)) < 0.001f) {
            cfgPanelP = if (open) 1f else 0f
            cfgPanelT0 = 0L
        }
    }

    /** EX306：把右面板的视觉进度往目标推一帧（`now` = uptimeMillis） */
    private fun tickCfgPanel(now: Long) {
        if (cfgPanelT0 == 0L) return
        // EX545：时钟在**第一次绘制**时才起算 —— 以前 startCfgPanel 用输入时刻当 t0，
        // 输入到出画之间那 1~2 帧也算进动画 ⇒ 第一帧就已经是 p=0.87，看着像"起步被抽了一下"。
        if (cfgPanelClockArmed) { cfgPanelClockArmed = false; cfgPanelT0 = now }
        val target = if (cfgPanelOpen) 1f else 0f
        val elapsedF = if (cfgPauseFrame >= 0) cfgPauseFrame.toFloat()
                       else framesSince(cfgPanelT0)
        // EX318（用户："面板收回的速度与 extra 不符"）：收起时**可见运动只有 15 帧**。
        // 依据：EXTRA 的页面 hide 里 list_lay 是 t=0..15 从 108 滑到 880（15 帧就把容器推出屏，
        // 之后 16 帧是空尾）；我们以前把 260 舞台 px 的位移铺满 31 帧、还带 smoothstep ⇒
        // 位移速度只有 EXTRA 的 1/4，看着就是"慢慢缩"。现在收起按 CFG_PANEL_LEAVE_FRAMES 帧线性走完；
        // 收起结束后立刻放行输入（EXTRA 的 t=15..31 是空尾，等它只是白等）。
        val motionDur = if (cfgPanelOpen) cfgPanelDur.coerceAtLeast(1f)
                        else minOf(cfgPanelDur, CFG_PANEL_LEAVE_FRAMES)
        val f = elapsedF / motionDur
        if (f >= 1f) {
            cfgPanelP = target
            cfgPanelT0 = 0L
            AppLog.i("Plamemo", "config: 右面板 " + (if (target > 0.5f) "展开" else "收起") + "完成 p=" + f1(target))
        } else {
            // EX314（用户："前面几乎不动，后面突然冲进来"）：smoothstep 起步太慢 ⇒ 换成幂曲线 p^0.7，
            // 前 25% 就有 ~40% 位移（EXTRA 的页面滑入是全程匀速，两者前段观感这才对得上）。
            // EX315（用户："直接套 EXTRA 的曲线"）：实测 EXTRA 的 `pm_extra_album/show` → `list_lay` 是
            // t=0..15 静止（页面在屏外，看不见）+ t=15..30 **等速**滑 880→108 ⇒ 可见段是**线性**的。
            // 我们的白卡从第 0 帧就可见，照抄"前一半静止"会变成用户说的「前面几乎不动」⇒
            // 取 EXTRA 的**形状（线性等速）**，但铺满 31 帧。
            // EX545（用户：「正常移走时是平滑的移走，但目前可能会不平滑，且只在最开始的几帧出现」）：
            // `panelEase`（p^0.7）是给**展开**用的（EX314 的"前面几乎不动"）；收起时它第一帧就走 15%，
            // 面板像被"抽"了一下。EXTRA 的 list_lay 收起是**等速**（EX315 取证）⇒ 收起改成线性。
            val e = if (cfgPanelOpen) panelEase(f) else f.coerceIn(0f, 1f)
            cfgPanelP = cfgPanelFrom + (target - cfgPanelFrom) * e
        }
    }

    /**
     * EX306：这个部件属不属于**左列四页签**（level 1 要保留的那一批）。
     * 判据是**层名白名单**，不是 cx 阈值 —— 实测一帧 31 个部件里，左列全在 cx≤58，
     * 但选中行的长红线 `線選択2` 在 cx=562（宽 795、横穿整屏），用 cx 筛会把它误删。
     */
    private fun cfgLeftColumnPart(p: MotionDoc.Part): Boolean {
        val l = p.label
        return l == "pm_config_bg" || l == "縦ライン" ||
            l.startsWith("外まる") || l == "中丸選択" ||
            l == "backlog" || l == "backlog_on" || l.startsWith("線選択")
    }

    /**
     * EX306/EX307：底部导航带 + 引导条 —— 两级模型里**两个级别都画、也不参与右面板收起动画**
     * （用户："config 下面蓝框…先改为一直显示，不随面板收起"）。
     */

    private fun cfgChromePart(p: MotionDoc.Part): Boolean =
        p.label == "nav_ガイド帯" || p.label.startsWith("guide") ||
            // EX307：引导文字自己（`gui_text/normal` 的 `g0`）+ 滑入时的三角标；
            // 两个层名全包唯一（`g0` 只在 gui_text/normal，`index_triangle` 只在 gui_text/on）。
            p.label == "g0" || p.label == "index_triangle"

    /**
     * EX307：当前该显示第几条引导（= 数据里的 `type`）。逐字照抄 `changeNaviMsg`（override.nut:2332-2362）：
     *   · 页签栏（我们：level 1，或 level 2 但焦点不在行上）→ `m_tab + 1`，1..4；
     *   · 行焦点 → `m_menu_cursor + {basic:5, text:7, sound:10, voice:16}`；
     * `m_menu_cursor` 是**原始按钮表**下标（含 VOICE 第 10 项的 null），所以用 [CfgRow.rawIdx]。
     */
    private fun cfgGuideWanted(): Int {
        if (!cfgPanelOpen || cfgOnTab) return cfgTab + 1
        val row = configRowCfg().getOrNull(cfgFocus)?.rawIdx ?: 0
        val off = when (cfgTab) { 0 -> 5; 1 -> 7; 2 -> 10; else -> 16 }
        return row + off
    }

    /**
     * EX307/EX308：`updateGuide`（override.nut:2852-2876）的移植 —— 状态机在共用类 [GuideBar] 里，
     * 这里只做「算序号 + 决定可见性 + 打日志」。
     *   · 不可见（转场中）→ guide=0 + type=0；
     *   · 序号变了 → 先 guide=0 + type=0，下一帧再喂新 `type` 且 `guide=1`（= 数据 `on` 状态的滑入）；
     *   · 稳定后一直保持 guide=1 + type=N（静止态必须一直有字）。
     */
    private fun tickCfgGuide(visible: Boolean) {
        val want = if (visible) cfgGuideWanted() else 0
        when (guideCfg.tick(visible, want)) {
            "clear" -> AppLog.i("Plamemo", "config guide: 转场中 → guide=0 type=0")
            // EX310：换字只打"清零"与"喂新值"两拍 —— 之后 20 帧滑入由数据 `gui_text/on` 自己播
            "change" -> {
                // EX310：`gui_text/on` 的滑入靠**实例时钟从 0 开始**。这个实例的 (src|icon) 一直是
                // `gui_text|normal`，不重置的话时钟从面板打开那一刻就在走 ⇒ 换字时它已经在末帧，
                // 滑入被跳过（实测 trace 里 cx 一直是 49、三角一直 o255）。所以换字时把它踢掉重建。
                motion("config")?.resetInstancesUnder("guidetext")
                AppLog.i("Plamemo", "config guide: 换字 → guide=0 type=0（旧 type=" +
                    guideCfg.value.toInt() + " → 新 " + want + "，下一帧喂 + 重置实例时钟）")
            }
            "feed" -> {
                guideTrace = 26        // 数据 `gui_text/on` 是 20 帧，多留几帧
                motion("config")?.resetInstancesUnder("guidetext")
                AppLog.i("Plamemo", "config guide: guide=1 type=" + guideCfg.value.toInt() +
                    "（tab=" + cfgTab + " onTab=" + cfgOnTab + " focus=" + cfgFocus + "）")
            }
        }
    }

    // ---- CONFIG 四个页签 = 数据里 `motioninfo` 的四张表（EX16）----
    //
    // `config.json` 的 `motioninfo` 是**扁平键值对**数组；关键三段：下标 1 = `MenuButtonList`、
    // 3 = `MenuPartsList`、5 = `VariableNameList`，各含 4 个子数组（4 个页签）。列数来自 4 条
    // `genBtnDef(..., cols, tab)`：tab0/1/2 `cols=1`、tab3 `cols=2`。实测表（52 行）：
    //   tab0 basic: cursor_QSEnable/TouchEnable → toggle_QSEnable/TouchEnable → autoSaveMode/useTouchScreen
    //   tab1 text : cursor_MessageSpeed/AutoWaitTime/SkipMode → sliderText_*/toggle_SkipMode → textSpeed/autoSpeed/skipMode
    //   tab2 sound: 6 行 voiceVolume/bgmVolume/seVolume/movieVolume/voiceSync/voiceCut
    //   tab3 voice: 12 行（voiceMainChar1..9、null、voiceSubMChar、voiceSubFChar）
    // 行**坐标不用编**：`MenuPartsList` 里的名字就是 `right_pane_*` 层树里的层名，位置全由 psb 决定
    // （`right_pane_basic/normal` 的 `layer_QSEnable`(0,-160) 下挂着 `toggle_QSEnable`(247,18) 与
    // `cursor_QSEnable`(-233,17)）。数据里这些实例初始都是 `disable`（画出来看不见），
    // 本渲染器按当前值把状态换掉：cursor_* → `over`/`off`；toggle_* → `state`+param `state`；
    // slider* → `slider`+param `value`。
    private var cfgRows: List<List<CfgRow>>? = null

    /**
     * 一行配置。
     * @param rawIdx 在 `MenuButtonList` **原始表**里的下标（含 null 占位；EX307：PC `m_menu_cursor` 用的就是这个，
     *               VOICE 页第 10 项是 null ⇒ 过滤后下标会比原始小 1，底部引导条的 `type` 映射必须用原始下标）
     */
    class CfgRow(val label: String, val part: String, val varName: String?, val kind: Int,
                 val rawIdx: Int = 0)

    private fun cfgTable(): List<List<CfgRow>> {
        cfgRows?.let { return it }
        val out = ArrayList<List<CfgRow>>()
        val mi = motion("config")?.motionInfo() ?: return out
        fun seg(key: String): org.json.JSONArray? {
            for (i in 0 until mi.length() - 1) if (mi.optString(i) == key) return mi.optJSONArray(i + 1)
            return null
        }
        val btn = seg("MenuButtonList") ?: return out
        val parts = seg("MenuPartsList") ?: return out
        val vars = seg("VariableNameList") ?: return out
        for (tab in 0 until minOf(4, btn.length())) {
            val b = btn.optJSONArray(tab) ?: continue
            val p = parts.optJSONArray(tab) ?: continue
            val v = vars.optJSONArray(tab) ?: continue
            val rows = ArrayList<CfgRow>()
            for (i in 0 until b.length()) {
                val label = b.optString(i, "")
                if (label.isEmpty() || label == "null") continue
                val part = p.optString(i, "")
                val vn = if (v.isNull(i)) null else v.optString(i, "")
                rows.add(CfgRow(label, part, vn, if (part.contains("toggle")) 1 else 0, i))
            }
            out.add(rows)
        }
        AppLog.i("Plamemo", "config table: " + out.mapIndexed { i, r ->
            i.toString() + ":" + r.size + "行"
        }.joinToString(" "))
        cfgRows = out
        return out
    }

    fun configRowCount(): Int = cfgTable().getOrNull(cfgTab)?.size ?: 0
    fun configRowCfg(): List<CfgRow> = cfgTable().getOrNull(cfgTab) ?: emptyList()
    // 值落盘出口（由 MainActivity 注入 SharedPreferences；null = 只存内存）
    companion object {
        /** 值落盘出口（MainActivity 注入 SharedPreferences）；null = 只存内存 */
        @JvmStatic var cfgSink: ((String, Float) -> Unit)? = null

        /**
         * 已保存值的读入口（MainActivity 注入 `plamemo_config` 的 `cfg.*`）；null = 只读默认。
         * 以前**只有写**（[cfgSink]）没有读 ⇒ 进程重启后全部回落到 `backup.psb` 默认值，
         * 用户看到"是否选项全变否、可调的都回到最低"（EX303）。
         */
        @JvmStatic var cfgSource: ((String) -> Float?)? = null

        /**
         * CG 撤黑后的"逐渐显示"帧数 = 32（8/255 每帧，`Init2()` 的 `fade_in`，override.nut:3808-3818）。
         * 给 [startFade] 的 `upFrames` 用（只有 CG 走这条路，其它入口一帧撤掉）。
         */
        const val FADE_UP_CG = 32f

        /**
         * EX52-①：左列（容器级按钮区）判「点击 vs 拖动」用的**指尖 slop**（舞台 px）。
         *
         * 引擎的 `dragdiff = 5`（motionpanel.nut:1111）是 **PC 鼠标**判据：1 舞台 px 在真机上
         * ≈ 2 设备 px，轻点一下手指常飘 5~12 舞台 px（模拟器实测 6.8）。照 5 px 判，这一下会被
         * 当成拖动**整下吞掉**（`extra gesture … → ignored:edge/axis`），于是「点左列收不起容器」
         * = 用户报的「左列收回不对」。
         * 12 舞台 px ≈ 24 设备 px ≈ 8 dp（420 dpi 下 Android 自带的 scaledTouchSlop 也是 8 dp）。
         * 只在**起点落在左列**时用；列表区的 dragdiff=5 不动（那里要靠它区分点击与滚动）。
         */
        const val EXTRA_LEFT_SLOP = 12f

        /**
         * EX303：CONFIG 左侧页签列（BASIC/TEXT/SOUND/VOICE）的**右边缘**（舞台 px）。
         * 数据里四个页签文字（`backlog`）落在 cx≈28、宽≈103，实测可见文字到 stage≈155，
         * 再留一指宽 ⇒ 取 **200**。作用：页签命中**必须**落在这一列里 ——
         * 以前只判 y，右侧设置行与页签同高时会被判成"切页签"（实测点第二行直接跳 SOUND）。
         * 右侧那些行文字从 stage≈250 起，不会与这列重叠。
         */
        const val CONFIG_TAB_STRIP_RIGHT = 200f

        /**
         * EX306 的右面板收起/展开帧数；EX309 从 16 改成 **31** —— 与 EXTRA 的页面 `show`/`hide`
         * （31 帧）对齐，这样"收起来 / 拉起来"两条动画的节奏也和 EXTRA 一致。
         */
        const val CFG_PANEL_ANIM_FRAMES = 15f

        /**
         * EX318：**收起**时可见运动的帧数 = **15**。数据依据：EXTRA 的页面 `hide` 里 `list_lay`
         * 在 t=0..15 从 108 滑到 880（15 帧推出屏），t=15..31 是空尾；而我们的右面板以前把
         * 260 舞台 px 铺满 31 帧 ⇒ 位移速度只有 EXTRA 的 1/4（用户："收回的速度与 extra 不符"）。
         */
        const val CFG_PANEL_LEAVE_FRAMES = 15f

        /**
         * EX309：CONFIG 「打开」的总时长目标 = **31 帧**（EXTRA 四个页面板的 `show` 也是 31 帧）。
         * 三个入口都要落在这附近：
         *   · 标题 → CONFIG：数据的 `CONFIG/show` 是 **46 帧**，按 46/31 等比压缩（形态不变）；
         *   · level 1 点**当前**页签：右面板直接滑入 31 帧（= [CFG_PANEL_ANIM_FRAMES]）；
         *   · level 1 点**另一个**页签：数据 `trans_XtoY` 30 帧压到 24 帧 + 右面板滑入 7 帧 = 31。
         */
        const val CFG_OPEN_FRAMES = 31f

        /** EX309：level 1 点另一个页签时，数据 `trans_XtoY` 实际播的帧数（原 30 帧等比压到 24） */
        const val CFG_EXPAND_TRANS = 24f

        /**
         * EX320（用户："有时候运动曲线还是不对，有时候对"）：**所有入口都同一套时长 + 同一条曲线**。
         * 以前：同页签展开 31 帧、换页签后滑入只有 7 帧、收起 15 帧 ⇒ 同一块面板三次走三样速度。
         * 现在统一 = 15 帧（= EXTRA 页面 `hide` 的可见段），配合 [panelEase] 那条数据曲线。
         */
        const val CFG_EXPAND_REVEAL = 15f

        /**
         * 收起/展开时右面板的横向位移（舞台 px）= **白卡整块滑出屏幕**：白卡 `basic_win` cx=588、宽 745
         * ⇒ 左缘 215.5，要离开 960 的右边界需要 744.5。EX306–EX318 用的是 260（滑一点 + 淡出），
         * EX319 起与 EXTRA 的页面滑动对齐：**位移走到出屏、不淡出**。
         */
        const val CFG_PANEL_SLIDE = 744f

        /**
         * EX305：页签列右缘在"实际画出的字模右缘"上再加的一指宽（舞台 px）。
         * 实测最长的是 SOUND（`tex#000/0005` 127 宽、字左缘 ≈37）⇒ 右缘 ≈185，+14 ≈ 199 ≈ 常量 200。
         * 之所以不写死：字模宽度来自数据，换语言/换包时列宽会跟着变。
         */
        const val CONFIG_TAB_STRIP_PAD = 14f

        /** EX305：页签 `trans_XtoY` 的帧数 = 数据 `CONFIG/trans_*to*.lastTime`（12 个 trans 状态全是 30） */
        const val CONFIG_TAB_TRANS_FRAMES = 30f

        /** EX308：CONFIG 行命中时"同列相邻部件"的最大 x 间距（舞台 px）。VOICE 同列内 ≤46、两列间 ≈220 */
        const val CFG_COL_GAP = 150f

        /**
         * 滑条取值的映射范围内缩（舞台 px）。只改**识别**，不改可视位置/刻度。
         *   · 左端：10（≈5% 宽，EX311 起）
         *   · 右端：24（≈12% 宽）—— 用户 2026-11-13 要求「滑块最右侧**识别**位置再往左一点」，
         *     让"距右边缘 ~50 设备 px"就能出满档。
         */
        const val CFG_SLIDER_INSET_L = 10f
        const val CFG_SLIDER_INSET_R = 24f

        /** EX308：行命中允许超出本列部件 x 跨度的余量（舞台 px）；点在更远处（空格）不算命中 */
        const val CFG_COL_PAD = 120f
    }

    /** 当前值（0..1 归一化）与 backup 初值，键名就是 `backup.psb.m.json` 的 51 个键 */
    private val cfgVal = HashMap<String, Float>()
    private val cfgBackup = HashMap<String, Float>()

    private fun cfgSteps(name: String): Int = when {
        name.contains("Volume", true) -> 11
        name.startsWith("voice", true) -> 7
        else -> 6
    }
    /**
     * 把已保存的值读回 `cfgVal`（覆盖 `backup.psb` 的默认值）。返回读回的键数。
     * 只认 `0..1` 的有限值；没存过的键保持默认。
     */
    fun configApplySaved(): Int {
        val src = cfgSource ?: return 0
        var n = 0
        for (k in cfgVal.keys.toList()) {
            val v = runCatching { src(k) }.getOrNull() ?: continue
            if (!v.isFinite()) continue
            cfgVal[k] = v.coerceIn(0f, 1f)
            n++
        }
        AppLog.i("Plamemo", "config 读回存档 " + n + "/" + cfgVal.size + " 键")
        return n
    }

    /** 当前全部配置值（键 = backup.psb 的 51 个键；0..1 归一化）—— 启动时用来把音量/速度打回去 */
    fun configValues(): Map<String, Float> = HashMap(cfgVal)

    /** EX441：外部直接写一个配置值（迁移/调试用），走和面板改值同一条落盘通道 */
    fun setConfigValue(k: String, v: Float) {
        val nv = v.coerceIn(0f, 1f)
        cfgVal[k] = nv
        Companion.cfgSink?.invoke(k, nv)
    }

    /** 量化（规格 §4）：`tointeger(v*(n-1)+0.5)/(n-1)` */
    fun configInit() {
        if (cfgVal.isNotEmpty()) return
        runCatching {
            // EX441（用户："CONFIG 的文本速度/自动速度是不是和 PC 一样"）：默认值**不能**取
            // `config/backup.psb.m.json` 的 `config` 段 —— 那是一张**结构(schema)表**，每键数组里的
            // 数字是**类型码**（`[5]` = float32，见 `docs/存档字段表.md` §类型码；旁证
            // `gamedata0.thumbnail:[10,53400]` 的第二项是字节数）。以前把它当"档位下标 / 5"，
            // 于是 textSpeed/autoSpeed 默认都算成 **1.0**（旋钮顶到头），启动日志实测
            // `config→ textSpeed 1.0 ⇒ msPerChar=4`、`autoSpeed 1.0 ⇒ autoWait=200`。
            // PC 的真默认是 **0.6 / 0.4**（`GUI/资源/config/config.psb.m.json` 的 init 段，
            // 由 `Android/tools/make_saveindex.js` 写进 `assets/config/save_index.json` 的
            // `configDefaults`；PC 存档反解同样是 0.6/0.4）。
            cfgVal.clear(); cfgBackup.clear()
            val idx = runCatching {
                val t = assets.open("config/save_index.json").bufferedReader().use { it.readText() }
                org.json.JSONObject(t).optJSONObject("configDefaults")
            }.getOrNull()
            if (idx != null) for (k in idx.keys()) {
                val v = idx.optDouble(k, Double.NaN)
                if (v.isNaN()) continue
                val nv = v.coerceIn(0.0, 1.0).toFloat()
                cfgVal[k] = nv; cfgBackup[k] = nv
            }
            // 51 键里 configDefaults 没覆盖到的（很少）才回落到 schema 表，且**只认已经归一化的值**
            // （<=1 的浮点）；类型码那种整数一律当"没定义"，保底 0，绝不拿它去换算档位。
            val t = assets.open("config/backup.psb.m.json").bufferedReader().use { it.readText() }
            val j = org.json.JSONObject(t)
            val c = j.optJSONObject("config") ?: j
            for (k in c.keys()) {
                if (cfgVal.containsKey(k)) continue
                val raw = c.optJSONArray(k)?.optDouble(0, Double.NaN) ?: c.optDouble(k, Double.NaN)
                val nv = if (!raw.isNaN() && raw in 0.0..1.0) raw.toFloat() else 0f
                cfgVal[k] = nv; cfgBackup[k] = nv
            }
            AppLog.i("Plamemo", "config defaults: " + cfgVal.size + " 键（save_index.configDefaults 优先，" +
                "textSpeed=" + (cfgVal["textSpeed"] ?: -1f) + " autoSpeed=" + (cfgVal["autoSpeed"] ?: -1f) + "）")
        }.onFailure { AppLog.i("Plamemo", "config 默认值读取失败: " + it) }
    }

    /**
     * 显示值：**两处取反**（都在 PC 脚本里做反，不是 UI 口味）：
     *  · `skipMode` —— 规格 §5 的 `!cf.skipMode`（显示取反、**存原值**）；
     *  · `autoSpeed` —— `override.nut:2579-2587`：`getAutoWaitTime() = 1.0 - getConfig("autoSpeed")`、
     *    `setAutoWaitTime(v) = setConfig("autoSpeed", 1.0 - v)` ⇒ 滑条**左端=最快、右端=等最久**。
     *    EX441 之前我们把滑条直接当 `autoSpeed` 用 ⇒ 往右拖反而更快，与 PC 相反。
     */
    private fun configDisplayValue(row: CfgRow): Float {
        val n = row.varName ?: return 0f
        return displayFromStored(n, cfgVal[n] ?: 0f)
    }

    /** 存储值 → 滑条显示值（skipMode / autoSpeed 取反） */
    private fun displayFromStored(n: String, v: Float): Float =
        if (n == "skipMode" || n == "autoSpeed") 1f - v else v

    /** 滑条显示值 → 存储值（同一条取反规则的逆运算） */
    private fun storedFromDisplay(n: String, v: Float): Float =
        if (n == "skipMode" || n == "autoSpeed") 1f - v else v

    /** 改一行 ±1 档；写回内存 + 落盘。四处反直觉读写照规格 §5。 */
    fun configChange(row: Int, d: Int): Boolean {
        val r = configRowCfg().getOrNull(row) ?: return false
        val n = r.varName ?: return false
        // 开关类只有 2 档（`toggle_*` 的参数 `state` 就是 0/1）；滑条/音量按规格的 6/7/11 档
        val nSteps = if (r.kind == 1) 2 else cfgSteps(n)
        val k = (Math.round(configDisplayValue(r) * (nSteps - 1)) + d).coerceIn(0, nSteps - 1)
        val v = k.toFloat() / (nSteps - 1)
        val stored = storedFromDisplay(n, v)                        // 规格 §5：skipMode / autoSpeed 取反存
        cfgVal[n] = stored; Companion.cfgSink?.invoke(n, stored)
        if (n == "seVolume") { cfgVal["sysseVolume"] = stored; Companion.cfgSink?.invoke("sysseVolume", stored) }
        AppLog.i("Plamemo", "config " + n + " → " + f1(stored) + " (" + (k + 1) + "/" + nSteps + ")")
        return true
    }

    /** 开关行点击：直接取反（toggle 只有 2 档；不能用 configChange 的 d=+1，满档时会卡住） */
    fun configToggle(row: Int): Boolean {
        val r = configRowCfg().getOrNull(row) ?: return false
        if (r.kind != 1) return false
        val n = r.varName ?: return false
        val next = if (configDisplayValue(r) >= 0.5f) 0f else 1f
        val stored = if (n == "skipMode") 1f - next else next
        cfgVal[n] = stored
        Companion.cfgSink?.invoke(n, stored)
        AppLog.i("Plamemo", "config toggle " + n + " → " + f1(stored) + "（" + (if (next >= 0.5f) "开" else "关") + "）")
        return true
    }

    // ================= EX310：滑条「点哪调哪 + 按住拖动」 =================
    //
    // 用户要求：点滑条任意位置就跳到那个值，按住拖动实时跟手。
    // 取值照 PC 的连续参数量化：`frac = (x - barLeft) / barWidth` → 量化到 6/7/11 档
    // （档位数与 [configChange] 完全同一套 [cfgSteps]，别处不许再写一份）。
    // 命中几何复用 [cfgRowAtPoint]（滑条 bbox 来自实际画出来的部件，不写死坐标）。
    @Volatile private var cfgDragRow = -1
    private var cfgDragL = 0f
    private var cfgDragR = 1f

    fun configDragging(): Boolean = cfgDragRow >= 0

    /** 把舞台 x 换算成档位并写值（写内存 + 落盘）；返回档位下标（-1 = 该行不可调） */
    fun configSetByX(row: Int, sx: Float): Int {
        val r = configRowCfg().getOrNull(row) ?: return -1
        val n = r.varName ?: return -1
        if (r.kind != 0) return -1
        val span = cfgDragR - cfgDragL
        if (span < 1f) return -1
        val nSteps = cfgSteps(n).coerceAtLeast(2)
        // EX311：左右各内缩 [CFG_SLIDER_INSET]，让"点到端头内侧一点"也能到 1/n 与 n/n
        val ok = span > (CFG_SLIDER_INSET_L + CFG_SLIDER_INSET_R) * 2f
        val lEnd = cfgDragL + (if (ok) CFG_SLIDER_INSET_L else 0f)
        val rEnd = cfgDragR - (if (ok) CFG_SLIDER_INSET_R else 0f)
        val frac = ((sx - lEnd) / (rEnd - lEnd)).coerceIn(0f, 1f)
        val k = Math.round(frac * (nSteps - 1)).coerceIn(0, nSteps - 1)
        val v = k.toFloat() / (nSteps - 1)
        val stored = storedFromDisplay(n, v)
        cfgVal[n] = stored
        Companion.cfgSink?.invoke(n, stored)
        if (n == "seVolume") { cfgVal["sysseVolume"] = stored; Companion.cfgSink?.invoke("sysseVolume", stored) }
        AppLog.i("Plamemo", "config drag " + n + " x=" + f1(sx) + " → " + f1(stored) +
            " (" + (k + 1) + "/" + nSteps + ")")
        return k
    }

    /** 按下：落在滑条控件区内 ⇒ 立即跳到该值并进入拖动（返回 true = 本手势归滑条） */
    fun configSliderDown(sx: Float, sy: Float): Boolean {
        if (titlePanel != "config" || !cfgPanelOpen) return false
        val h = cfgRowAtPoint(sx, sy) ?: return false
        if (h.kind != 0 || h.px0 > h.px1 || sx !in h.px0..h.px1) return false
        // EX332（用户："目前点一下内环就消失"）：**先挪焦点再点亮**。
        // 以前是先 `cfgLitRow = h.row` 再 `configFocusStep()`，而 focusStep 里"焦点换行 ⇒ 熄上一行"的判据是
        // `cfgLitRow != cfgFocus` —— 此刻焦点还是旧行 ⇒ 刚点亮就被自己熄掉（还顺手 arm 了 out）⇒ 点一下环就没了。
        configFocusStep(h.row - cfgFocus)
        cfgDragRow = h.row; cfgDragL = h.px0; cfgDragR = h.px1
        // EX325：按下就点亮这一行（松手后继续亮，直到别的行被点/蓝框消失/面板收起）
        cfgLitRow = h.row
        AppLog.i("Plamemo", "config slider lit row=" + h.row)
        val k = configSetByX(h.row, sx)
        AppLog.i("Plamemo", "config drag start row=" + h.row + " bar=" + f1(h.px0) + ".." + f1(h.px1) +
            " step=" + k)
        return true
    }

    /** 拖动中：持续按 x 更新（只在档位变化时才写盘/重绘） */
    fun configSliderMove(sx: Float): Boolean {
        if (cfgDragRow < 0) return false
        return configSetByX(cfgDragRow, sx) >= 0
    }

    fun configSliderUp() {
        if (cfgDragRow >= 0) {
            AppLog.i("Plamemo", "config drag end row=" + cfgDragRow)
            // EX322：松手后 12 帧 `out`（press 的点线环淡出），与数据 `btn_slider_frame/out` 的 lastTime 一致
            cfgSliderOutRow = cfgDragRow
            cfgSliderOutUntil = android.os.SystemClock.uptimeMillis() + (12 * 1000f / 60f).toLong()
        }
        cfgDragRow = -1
    }

    /**
     * Y 键恢复默认（`setDefaultValue()` override.nut:2737-2760）。
     * EX335：原版这里**不是直接恢复**，而是 `::Application.askInitConfig()` → `confirm("YESNO_INIT", "no")`
     * （savesystem.nut:735）—— YESNO 弹窗、光标默认「いいえ」，点是才恢复。现在照原版走。
     */
    fun configRestoreDefaults() {
        cfgVal.putAll(cfgBackup)
        for ((k, v) in cfgBackup) Companion.cfgSink?.invoke(k, v)
        AppLog.i("Plamemo", "config 恢复默认 " + cfgBackup.size + " 键")
    }

    /**
     * 每行实例的**变量**（按层名绑定，走 `partsWithVars` 的 `layerVars`）。
     *
     * 根因（EX17，父任务定位）：条目实例在数据里的作者态是 `icon=disable`，而 `disable` 是
     * 一个**参数**（`motionpanel.nut:391-395` 的 `setDisable(v)` = `setVariable("disable", v?1:0)`）：
     * `cursor_*` 的 `disable` 态在 t=1 帧把子层 `opa` 设成 0 ⇒ **`disable=1` 才是"隐藏"，0=显示**。
     * 脚本 L472/L510：`setDisable("disable" in elm ? eval(elm.disable) : false)` ——
     * elm 没写 `disable` 时默认 false（启用）。所以这里给每行喂 `disable=0`。
     * `select` 给当前行（2=over、3=out），与 EXTRA 的 `changeCursor` 同一套编码。
     */
    private fun cfgLayerVars(): Map<String, Float> {
        val v = HashMap<String, Float>()
        val rows = configRowCfg()
        ensureCfgSelState(rows.size)
        val nowMs = android.os.SystemClock.uptimeMillis()
        for ((i, r) in rows.withIndex()) {
            v[r.label + "::disable"] = 0f
            v[r.part + "::disable"] = 0f
            // EX318（用户："打开面板时选中蓝框出现又收回"）：只在**真的失去焦点**时播一次 out；
            // 从没被选中的行喂 0(off) —— 数据里 off 是静态无高亮，不会先亮一下再缩。
            val want = !cfgOnTab && i == cfgFocus
            var sel = 0f
            if (want) {
                cfgSelWas[i] = true
                cfgSelOutUntil[i] = 0L
                sel = 2f
            } else if (cfgSelWas[i]) {
                cfgSelWas[i] = false
                cfgSelOutUntil[i] = nowMs +
                    (CFG_CURSOR_OUT_FRAMES * 1000f / 60f).toLong()
                sel = 3f
            } else if (nowMs < cfgSelOutUntil[i]) {
                sel = 3f
            }
            v[r.label + "::select"] = sel
            // EX322（用户："只有点击或拖动滑块时才出现滑块的选中态，而且不该是紫的"）：
            // 滑条/开关的实例层名是 `MenuPartsList` 的 `sliderText_*` / `toggle_*`，与按钮名 `cursor_*` **不同**
            // ⇒ 以前 `select` 完全没喂到它（永远 `off`）；EX321 改成跟焦点走（2/3）又变成"选中就压暗"（数据
            // 里 `on/over/press` 带 `color 0x999999` 乘算压暗 ⇒ 看着发紫），用户不要。
            // 现在按 PC 的**触摸语义**：`onEnter`（鼠标悬停）在触屏上不存在，只有 `onMouseDown` → `press`：
            // 按下/拖动这一根滑条时喂 `select = 4`（press → 出 `gauge_sound_ring` 点线环），松手后喂 3(out) 12 帧淡出，其余一律 0(off)。
            if (r.part.isNotEmpty() && r.part != r.label) {
                v[r.part + "::select"] = when {
                    i == cfgDragRow -> 4f                                  // 正在按/拖：press
                    i == cfgLitRow -> 1f                                   // 点亮（保持）
                    i == cfgSliderOutRow && nowMs < cfgSliderOutUntil -> 3f // 刚松手：out 12 帧
                    else -> 0f
                }
            }
        }
        return v
    }

    /** EX318：行数变了就重建"上一次是否焦点 / out 播到何时"两组状态 */
    private fun ensureCfgSelState(n: Int) {
        if (cfgSelWas.size == n) return
        cfgSelWas = BooleanArray(n)
        cfgSelOutUntil = LongArray(n)
    }

    private fun cfgOverrides(): Pair<Map<String, String>, Map<String, Map<String, Float>>> {
        val st = HashMap<String, String>()
        val pm = HashMap<String, Map<String, Float>>()
        for (r in configRowCfg()) {
            if (r.kind == 1) {
                pm[r.part] = mapOf("state" to (if (configDisplayValue(r) >= 0.5f) 1f else 0f))
            } else {
                pm[r.part] = mapOf("value" to configDisplayValue(r))
            }
        }
        return st to pm
    }

    /**
     * B 键语义（EX18，脚本 `pushB()` override.nut:2244-2281）：光标在**条目**上时只回页签，
     * 在**页签栏**上才真的关闭（关闭的返回值是空串 `""`，走 `onMotionButton` 的
     * `if (ret==null||ret)` 门，motionpanel.nut:4403）。返回 true = 这次 B 被吞掉（只回页签）。
     */
    @Volatile private var cfgOnTab = true
    fun configOnTab(): Boolean = cfgOnTab

    /**
     * Y 键"恢复默认"的第一步：**只弹确认框**，不执行（EX19）。
     * 脚本 `setDefaultValue()`（override.nut:2737-2760）→ `askInitConfig()` → `YESNO_INIT`；
     * 我们复用渲染器既有的 dialog（`setDialogKey` 从 `systemtext.json` 取文案，
     * `YESNO_INIT` = `%C設定を初期化しますか？`）。确认后才调 [configRestoreDefaults]。
     */
    /** 兼容旧字段（EX19 遗留）：只在"关弹窗/关面板"处被写成 false，等价于取消 YESNO 确认 */
    @Volatile private var cfgConfirmRestore = false
    private fun cancelYesNo() { if (dlgYesNo) { dlgYesNo = false; onDialogResult = null } }

    fun configAskRestore() {
        // EX335：走真正的 YESNO 弹窗（数据里的 bt_maru / bt_batu + 光标默认「いいえ」），
        // 这样**点按钮**和键盘 Y/N 都走同一条结果回调。
        setDialogYesNo("YESNO_INIT", focusNo = true) { r ->
            if (r == 1) { configRestoreDefaults(); AppLog.i("Plamemo", "config YESNO_INIT → 确认，已复原") }
            else AppLog.i("Plamemo", "config YESNO_INIT → 取消，未改动")
        }
    }

    fun configConfirming(): Boolean = dialogYesNoOpen() && dlgFocus >= 0

    /** 键盘 Y/A = はい */
    fun configConfirmYes() { if (dialogYesNoOpen()) dialogPick(1) }

    /** 键盘 N/B = いいえ */
    fun configConfirmNo() { if (dialogYesNoOpen()) dialogPick(0) }

    // 【EX306 取代】原 `configBackToTab()`（EX18：光标在条目上时 B 只回页签栏、不关闭）已删除 ——
    // 用户新口径是两级模型：**面板开着按 B = 收起右面板回 level 1**（见 [configCollapsePanel]），
    // 已经在 level 1 时才关整个 CONFIG。原语义（B 先回页签栏）在新模型里没有对应状态。

    @Volatile private var cfgFocus = 0
    fun configFocus(): Int = cfgFocus

    /** EX308 取证：`--ei cfghit 1` —— 只打印命中的 row/varName，不改值（逐格核对用） */
    @Volatile private var cfgHitDbg = false
    fun setCfgHitDbg(b: Boolean) { cfgHitDbg = b }

    /** 缓存：页签 → 列数（`genBtnDef` 的第 4 个参数） */
    private var cfgColsMap: Map<Int, Int>? = null

    /**
     * EX308：每页的**列数**。数据来源：`motioninfo` 里四条按钮表定义
     * `genBtnDef(MenuButtonList, MenuPartsList, VariableNameList, <cols>, <tab>)` ——
     * BASIC/TEXT/SOUND 是 1、VOICE 是 2（与 `right_pane_voice/normal` 里每行两个 `layer_*` 一致）。
     * 以前命中的 `rowOf()` 只认"层名里带 row 名"的部件，而实际部件叫 `on`/`off`/`cursorbase` ⇒
     * 永远认不出 ⇒ 用组序号 = 把两列并成一行的左列（实测 12 个点全落左列）。
     */
    private fun cfgCols(tab: Int): Int {
        cfgColsMap?.let { return it.getOrElse(tab) { 1 } }
        val m = HashMap<Int, Int>()
        val mi = motion("config")?.motionInfo()
        if (mi != null) {
            val re = Regex("genBtnDef\\([^)]*?,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\)")
            for (i in 0 until mi.length()) {
                val s = mi.optString(i, "")
                if (!s.contains("genBtnDef")) continue
                for (g in re.findAll(s)) {
                    val c = g.groupValues[1].toIntOrNull() ?: continue
                    val t = g.groupValues[2].toIntOrNull() ?: continue
                    if (t in 0..3) m[t] = c
                }
            }
        }
        cfgColsMap = m
        AppLog.i("Plamemo", "config cols: " + (0..3).joinToString(" ") {
            it.toString() + ":" + m.getOrElse(it) { 1 } })
        return m.getOrElse(tab) { 1 }
    }

    fun configFocusStep(d: Int): Boolean {
        val n = configRowCount()
        if (n <= 0) return false
        val old = cfgFocus
        cfgFocus = (cfgFocus + d).coerceIn(0, n - 1)
        cfgOnTab = false                           // 焦点落到条目上 ⇒ 之后 B 先回页签
        // EX328：焦点换行 ⇒ 旧的点亮项播 out
        if (cfgLitRow >= 0 && cfgLitRow != cfgFocus) unlatchCfgSlider()
        if (cfgFocus == old && d == 0) {
            // 点第 0 行时 old 也是 0：以前这里直接 return false，导致第一次点行 0
            // 不把焦点从页签移到行上（cfgOnTab 仍为 true，光标/选中框不出现）。
            AppLog.i("Plamemo", "config focus 0（从页签落到行 0）")
            return true
        }
        if (cfgFocus == old) return false
        // EX325：焦点换到别的行 ⇒ 之前点亮的滑条熄灭（"直到点击/拖动其他选项"）
        AppLog.i("Plamemo", "config focus " + old + " → " + cfgFocus)
        return true
    }

    /**
     * 画 CONFIG / HELP 面板（盖在标题之上）。state 与帧全部来自数据：
     *   · 刚打开 → `show`，播 `lastTime` 帧后落 `normal`
     *   · 页签切换 → `trans_XtoY`（30 帧），播完落 `normal`
     *   · 返回 → `hide`，播完 `titlePanel = null`（回标题菜单）
     */
    /**
     * EX442：**游戏内 HELP**（pm_help 的对象 `help`）。PC 从系统菜单进来用的是这个对象
     * （`openHelp(fromTitle=false)`，override.nut:6892-6907），而不是标题那张 `help_title`：
     *   · `show` 31 帧：`レイヤ1` 是 type=7 掩膜，coord(-480,-272) 即舞台左上角 (0,0)，
     *     zx/zy 从 1 长到 30/17（×32px）= 32×32 → 960×544，20 帧到位、后 11 帧保持；
     *   · `normal` 1 帧：整张 help 图（tex/0000）；
     *   · `hide` 21 帧：掩膜从整屏缩回 32×32。
     * 观感就是用户说的"从左上角开始显示、向四周扩散"。标题菜单那张仍是 16 帧淡入。
     */
    /** EX448：CONFIG 面板叠在 ADV（游戏画面 + 系统菜单）之上，而不是独占一屏黑底 */
    @Volatile var titlePanelOverAdv = false

    /** EX446：SAVE/LOAD/QUICK 面板叠在 ADV（游戏画面 + 系统菜单）之上，而不是独占一屏黑底 */
    @Volatile var panelOverAdv = false

    /** EX446：HELP 揭幕/收起的透明度渐变（默认开；`--ei helpfade 0` 关掉做 A/B） */
    @Volatile var helpFade = true
    fun setHelpFadeOn(b: Boolean) { helpFade = b }

    /** EX444 诊断开关：逐帧打印 HELP 掩膜矩形（`--ei helpdbg 1`） */
    @Volatile private var helpDbg = false
    fun setHelpDbg(b: Boolean) { helpDbg = b }

    private fun drawAdvHelp() {
        val doc = motion("pm_help") ?: run { titlePanel = null; tpClosing = false; helpFromAdv = false; return }
        if (!doc.hasObject("help")) { titlePanel = null; tpClosing = false; helpFromAdv = false; return }
        val now = android.os.SystemClock.uptimeMillis()
        fun frames(t0: Long): Float = framesSince(t0)
        var st = "normal"
        var t = 0f
        if (tpClosing) {
            val len = doc.stateLastTime("help", "hide").let { if (it > 0f) it else 21f }
            val el = frames(tpCloseT0)
            if (len > 0f && el >= len) {
                val pkg = titlePanel
                titlePanel = null; tpClosing = false; tpCloseFrames = 0f; helpFromAdv = false
                titlePanelSettled = false
                onTitlePanelClosed?.invoke(pkg ?: "pm_help")
                return
            }
            st = "hide"; t = el
        } else {
            val len = doc.stateLastTime("help", "show").let { if (it > 0f) it else 31f }
            val el = frames(tpOpenT0)
            if (el < len) { st = "show"; t = el } else titlePanelSettled = true
        }
        val parts = ArrayList(doc.parts("help", "normal", 0f))
        if (parts.isEmpty()) return
        if (st != "normal") {
            val r = runCatching { doc.maskRect("help", st, t) }.getOrNull()
            // EX444：掩膜收到 <0.5px ⇒ 这一帧**什么都不画**（别拿退化 clip 去画，否则 scissor 会留下）。
            if (r != null && (r[2] < 0.5f || r[3] < 0.5f)) {
                applyClip(null, 1f, 0f)
                return
            }
            if (r != null) for (p in parts) p.clip = floatArrayOf(r[0], r[1], r[2], r[3])
            // EX446（用户："系统菜单的 help 显示还有透明度变化，翻源码加上"）：
            // `pm_help` 的数据里**没有** opa 通道（整包扫过：只有 `help_title` 的 show t=0 / hide t=12 写了 opa:0，
            // 那是标题那张的整图淡入）—— 游戏内这张的透明度是**面板层 open/hide 的引擎级淡入淡出**
            // （`MotionPanelLayer.open/hide`，脚本里没有 opa 关键字，属引擎默认）。
            // 这里按同一条时间轴补 ~10 帧的 alpha 渐变：揭开时 0→1、收起时 1→0。`--ei helpfade 0` 可关。
            if (helpFade) {
                // EX448（用户："help 的展开没有透明度变化，要加上"）：以前只给前 10 帧渐变，
                // 10 帧 ≈166ms，和"20 帧把掩膜推到整屏"叠在一起几乎看不出来。
                // 现在**整段 show/hide 都走**（show 20 帧、hide 20 帧），用 smoothstep 收尾，
                // 前 1/3 尤其明显 —— 观感就是"图从透明里浮出来"。
                val len2 = if (st == "hide") 20f else 20f
                val k2 = (t / len2).coerceIn(0f, 1f)
                val a2 = if (st == "hide") 1f - k2 * k2 * (3f - 2f * k2) else k2 * k2 * (3f - 2f * k2)
                for (p in parts) p.opa *= a2
            }
            // EX444 诊断（`--ei helpdbg 1`）：把逐帧掩膜矩形打出来，确认收起是从整屏往左上缩。
            if (helpDbg && r != null) AppLog.i("Plamemo", "advhelp st=" + st + " t=" + f1(t) +
                " mask=" + f1(r[0]) + "," + f1(r[1]) + " " + f1(r[2]) + "x" + f1(r[3]))
        }
        drawMotionParts("pm_help", parts, 1f, 0f, 1f)
    }
    private fun drawTitlePanel() {
        val pkg = titlePanel ?: return
        val doc = motion(pkg) ?: return
        val obj = if (pkg == "config") "CONFIG" else "help_title"
        if (!doc.hasObject(obj)) return
        val now = android.os.SystemClock.uptimeMillis()
        // EX456（用户："系统面板的 config 打开关闭速度太快了"）：**动线的 lastTime 是"帧"，按游戏的
        // 30fps 计**（PSV 就是这个帧率）。我们一直按 60fps 换算 ⇒ config 的 show(46f)/hide(26f)
        // 只用了 767/433ms，PC 是 1533/867ms —— 看起来就是"唰一下就没了"。
        // 这里把标题面板（config / help_title）的时间基改成 30fps。
        // EX470：标题面板按 30fps 基（config show 46 帧 = 1.53s）—— 逻辑帧差 × 0.5
        fun frames(t0: Long): Float = framesSince30(t0)
        var st = "normal"
        var t = 0f
        if (tpClosing) {
            val dataLen = doc.stateLastTime(obj, "hide")
            val len = if (tpCloseFrames > 0f) tpCloseFrames else dataLen
            // EX318：cfgfrz=N 把关闭也钉在第 N 帧（对照 EXTRA 的 hide 帧序截图用）
            // EX544：t0=0 时 framesSince 会返回 1e9（"很久以前"）⇒ 面板一帧就关掉。兜底成"刚开始"。
            val elapsed = if (cfgPauseFrame >= 0) cfgPauseFrame.toFloat()
                          else if (tpCloseT0 <= 0L) 0f else frames(tpCloseT0)
            if (len > 0f && elapsed >= len) {
                AppLog.i("Plamemo", "title panel closed: " + pkg)
                titlePanel = null
                tpClosing = false
                tpCloseFrames = 0f
                onTitlePanelClosed?.invoke(pkg)
                return
            }
            // 把数据里的 13/26 帧 hide 压缩到 PC 的 8 帧
            t = if (tpCloseFrames > 0f && dataLen > 0f) (elapsed / tpCloseFrames) * dataLen else elapsed
            st = "hide"
        } else {
            val sl = doc.stateLastTime(obj, "show")
            val openT = frames(tpOpenT0)
            val tr = cfgTransName
            if (tr != null && doc.stateNames(obj).contains(tr)) {
                // 30 帧（面板层）；数据缺 lastTime 时退回常量（同值）
                val tl = doc.stateLastTime(obj, tr).let { if (it > 0f) it else CONFIG_TAB_TRANS_FRAMES }
                val ttReal = frames(cfgTransT0)
                // EX309：level 1 点**另一个**页签时，数据 trans（30 帧）等比压到 24 帧，
                // 余下 7 帧留给右面板滑入 ⇒ 打开总长 31 帧（与 EXTRA 的页面 `show` 同值）。
                val tt = if (cfgRevealAfterTrans) ttReal * (tl / CFG_EXPAND_TRANS) else ttReal
                // EX305：**必须停在数据自己的 30 帧**。试过"保持到按钮 over 的 61 帧"（为让长红线的
                // 擦出 t=24..38 走完）：面板层 t 超过 lastTime 后每帧都会重建右面板里那批行实例，
                // `cursor_*.out`（16 帧淡出）永远停在第 0 帧 ⇒ 三条行高亮白字蓝条**一直亮着**
                // （`_shots/ex305/ex305_full_text.png` 抓到的就是这个）。而长红线在 CONFIG 里被右面板
                // 整个盖住（x>447 画不出来），收不收尾都看不见 ⇒ 保持 30 帧才是对的。
                if (tl > 0f && tt < tl) { st = tr; t = tt } else {
                    // 取证：一行/次，证明切页动画走完了（不是"瞬间切"）。
                    if (ttReal >= 1f) AppLog.i("Plamemo", "config tab trans 播完 实际 " + f1(ttReal) +
                        "f（数据 " + f1(minOf(tt, tl)) + "f）→ normal state2=" + cfgTab)
                    cfgTransName = null
                    // EX306：level 1 的"选中另一个页签"走的就是这条路 —— 左列变完红，再把右面板拉起来。
                    // EX309：滑入只留 7 帧（前面 trans 已经占了 24 帧），总长 = 31 帧。
                    if (cfgRevealAfterTrans) {
                        cfgRevealAfterTrans = false
                        cfgPanelP = 0f
                        startCfgPanel(true, CFG_EXPAND_REVEAL)
                        AppLog.i("Plamemo", "config: trans 播完 → 拉起右面板（level 1 → 2，tab=" + cfgTab +
                            "，滑入 " + f1(CFG_EXPAND_REVEAL) + "f）")
                    }
                }
            }
            // EX309：CONFIG 的 `show` 是 46 帧，而 EXTRA 的页面 `show` 只有 31 帧 —— 按数据时间轴
            // 等比压缩到 [CFG_OPEN_FRAMES] 帧（t 乘 46/31），形态完全不变、时长与 EXTRA 对齐。
            val showFrames = if (pkg == "config") minOf(sl, CFG_OPEN_FRAMES) else sl
            if (st == "normal" && sl > 0f && openT < showFrames) {
                st = "show"
                // EX314：原来线性压时间轴 ⇒ 右面板（数据 t=31..43 才滑）落在最后 1/3，看起来"突然冲进来"。
                // 改成幂曲线 p^0.7 压时间轴：进度前移，面板在中段就开始滑，和 EXTRA 的全程在动一致。
                val pp = (openT / showFrames).coerceIn(0f, 1f)
                t = if (showFrames < sl) pp * sl else openT
            }
        }
        val k = 960f / doc.w
        val dyOff = (544f - doc.h * k) / 2f
        val prm = if (pkg == "config") mapOf("state2" to cfgTab.toFloat()) else emptyMap()
        // CONFIG：条目实例的作者态是 `disable`，`disable` 是**参数**（1=隐藏、0=显示，见 cfgLayerVars），
        // 所以每行喂 `disable=0` + 焦点行的 `select`；toggle/slider 再补 `state`/`value` 参数。
        val parts = if (pkg == "config") {
            // EX330：CONFIG 的 `color` 走**插值**（引擎语义）——滑条 `out` 才是"慢慢变暗"，
            // 否则 color 是离散的，会亮着 11 帧再突然复位。
            doc.colorLerpEnabled = true
            val (stFor, prmFor) = cfgOverrides()
            // EX307：底部引导条 —— 转场（trans）期间按 PC 的 m_guide_visible=false 隐藏，静止态常显。
            tickCfgGuide(cfgTransName == null)
            val lv = HashMap<String, Float>(cfgLayerVars())
            lv["guide::guide"] = guideCfg.gate
            lv["guide::type"] = guideCfg.value
            doc.partsWithVars(obj, st, t, prm, lv, emptyMap(),
                clock = frameCount.toFloat(), instRoot = pkg, layerState = stFor, layerParam = prmFor)
        } else doc.parts(obj, st, t, prm)
        lastTitleParts = parts
        // EX305：页签列右缘 = 本帧实际画出的**页签字模**右缘 + 一指宽（数据，不是常量）。
        // 只认 `backlog`/`backlog_on`：右侧设置行的层名是 cursor_*/toggle_*/slider*，不会混进来；
        // 这两个层名在 CONFIG 里**只**出现在 `left_pane` 的四个 btn_* 实例里（数据核对过）。
        if (pkg == "config") {
            var inkR = 0f
            for (p in parts) {
                if (p.label != "backlog" && p.label != "backlog_on") continue
                val sz = motionPartSize(pkg, p) ?: continue
                val ox = if (p.hasOxy) p.ox else 0f
                inkR = maxOf(inkR, p.cx - ox * p.sx + sz.first * p.sx)
            }
            if (inkR > 0f) configTabStripRight = inkR + CONFIG_TAB_STRIP_PAD
        }
        // EX306：两级模型的实际绘制裁剪 —— level 1 只留左列；收起/展开时右面板横滑 + 淡出。
        // `parts` 是每帧新采样的对象，这里直接改 cx/opa 不会污染下一帧；`lastTitleParts` 与它同引用，
        // 但命中逻辑已经在 level 1 时把"行"整段挡掉了（见 titlePanelTap），列右缘只用未变动的 backlog。
        var cfgDraw: List<MotionDoc.Part> = parts
        var cfgPanelDx = 0f
        if (pkg == "config") {
            tickCfgPanel(now)
            // EX318 取证（`--ei cfganim 1`）：逐帧打"面板进度 / 状态 / 数据时间轴 / 是否在关"，
            // 用来核对"收起 15 帧、关闭 26 帧"与 EXTRA 的对照（EXTRA 页面 hide = 31 帧、可见段 15 帧）。
            if (cfgAnimDbg && cfgAnimLeft > 0) {
                cfgAnimLeft--
                if (cfgAnimLeft % 2 == 0)
                    AppLog.i("Plamemo", "cfgAnim f=" + frameCount + " st=" + st + " t=" + f1(t) +
                        " p=" + f2(cfgPanelP) + " open=" + cfgPanelOpen + " closing=" + tpClosing +
                        " pause=" + cfgPauseFrame)
            }
            // EX543（用户：「config 关闭时还是感觉有闪烁」）：**hide 就是关闭动画本身** ——
            // 不能再往上叠"收起右面板"那套位移/过滤（以前这里会把 hide 的部件再右移 744，
            // 于是先甩出屏外、再跟着数据滑回来，观感就是闪）。hide 分支只按数据画：
            // 从 level 1 关 ⇒ 去掉 right_pane，只让左列/底栏走 hide 自己的淡出。
            if (st == "hide") {
                cfgDraw = if (!cfgPanelOpen)
                    parts.filter { cfgLeftColumnPart(it) || cfgChromePart(it) }
                else parts
            } else if (!cfgPanelOpen || cfgPanelP < 0.999f) {
                val pr = cfgPanelP.coerceIn(0f, 1f)
                if (pr <= 0.001f) {
                    val only = ArrayList<MotionDoc.Part>(parts.size)
                    // EX307：底栏/引导条是 chrome —— level 1 也留着（用户："蓝框…一直显示"）。
                    for (q in parts) if (cfgLeftColumnPart(q) || cfgChromePart(q)) only.add(q)
                    cfgDraw = only
                } else {
                    for (q in parts) {
                        // 左列 + 底栏都不参与右面板的滑出：底栏是整宽部件，跟着滑会露空白，
                        // 引导文字在"收起/展开"期间也应当一直挂在原地。
                        if (cfgLeftColumnPart(q) || cfgChromePart(q)) continue
                        // EX319/EX320：用 **EXTRA 页面滑动那条数据曲线**（不是 smoothstep、也不是
                        // config 包自己的 easing[0] —— 那是另一条，u=0.2 只走 0.51）。见 [panelEase]。
                        val e = panelEase(pr)
                        val dx = (1f - e) * CFG_PANEL_SLIDE
                        cfgPanelDx = dx
                        q.cx += dx
                        // EX321（用户："滑块在面板收回时被面板带走"）：**裁剪窗也要跟着平移**。
                        // 滑条的"已用长度"是 type=7 mask 的窗（`p.clip`），窗在舞台坐标里；
                        // 只挪 `cx` 不挪窗 ⇒ 条滑走了、窗留在原处，于是条被旧窗裁成"原地不动的一块"。
                        // 每个部件各自 copy 一份再改（`p.clip` 在同一 mask 下是**共享引用**，就地改会叠乘）。
                        val cl = q.clip
                        if (cl != null) q.clip = cl.copyOf().also { it[0] += dx }
                    }
                }
            }

        }
        // EX303 取证（`--ei cfgdbg 1`）：把 CONFIG 面板的部件名/落点/尺寸打出来，
        // 用来量"左侧页签列有多宽"（页签命中要按数据矩形判，不能只看 y 的 ±16 带）。
        if (cfgDbgWanted && cfgDbgN++ < 90) {
            AppLog.i("Plamemo", "cfgPart st=" + st + " t=" + f1(t) + " n=" + parts.size + " :: " +
                parts.joinToString(",") {
                    it.label + "@" + f1(it.cx) + "," + f1(it.cy) +
                        "(" + f1(motionPartSize(pkg, it)?.first ?: 0f) + "x" +
                        f1(motionPartSize(pkg, it)?.second ?: 0f) + ")"
                })
        }
        if (instDbgWanted) {
            // §4.1 诊断：条目到底有没有进 parts、opa 是多少（cursor_/toggle_/slider_ 单独列）
            val hit = parts.filter {
                it.label.startsWith("cursor_") || it.label.startsWith("toggle_") || it.label.startsWith("slider")
            }.map { it.label + "@" + f1(it.cx) + "," + f1(it.cy) + " o" + f1(it.opa * 255f) + " s" + f1(it.sx) }
            AppLog.i("Plamemo", "cfgParts pkg=" + pkg + " st=" + st + " parts=" + parts.size +
                    " 命中条目=" + hit.size + " → " + hit.take(12).joinToString(" | "))
            AppLog.i("Plamemo", "cfgPartsAll " + parts.take(20).joinToString(",") { it.label + ":" + it.tex + "/" + it.icon + "@o" + f1(it.opa * 255f) })
        }
        if (instDbgWanted) AppLog.i("Plamemo", "titlePanel " + pkg + "/" + obj + " st=" + st +
                " t=" + f1(t) + " tab=" + cfgTab + " parts=" + parts.size)
        // EX309：打开耗时探针的收口（真机帧数）。
        //   · config-title：`show`（已压缩到 31 帧）落回 normal 的那一帧；
        //   · config：右面板 P 到 1 且没有 trans / 动画在跑。
        if (pkg == "config") {
            if (openProbeKind == "config-title" && st != "show" && !tpClosing)
                finishOpenProbe("CONFIG 从标题打开，show 播完")
            if (openProbeKind == "config" && cfgPanelOpen && cfgPanelP >= 0.999f &&
                cfgTransName == null && cfgPanelT0 == 0L)
                finishOpenProbe("CONFIG 右面板稳定")
        }
        // EX24：CONFIG/HELP 的撤黑判据 —— `show` 播完（st 落回 normal/别的状态）才算面板就位，
        // 播到一半撤黑会重新露出下面的标题（见 [panelReady]）。
        titlePanelSettled = st != "show"
        // EX298（用户："help 图片显示也是曲线变化吧"）：面板**画出第一帧**就算"可以撤黑"，
        // 不能等 `show` 播完 —— 那 16 帧（`help_title/show` 的 opa 0→255）会被黑罩整个盖住，
        // 撤罩时图已经满不透明，看起来就是"啪"一下出现。改成第一帧就撤，让淡入曲线露出来。
        if (cfgDraw.isNotEmpty()) titlePanelDrawn = true
        // EX310（用户："选中行的蓝框要压在滑条下面"）：数据里 cursor 与 slider 的先后**不是逐行一致的**
        // （实测 TEXT 选中行：cursorbase → 文字 → 滑条；未选中行：滑条 → cursorbase），
        // 所以按行稳定重排：同一行内 `cursor*`（整行高亮底）一律排在本行其它部件之前 = 永远在下层。
        // EX310 取证（`--ei guidedbg 1`）：换字后逐帧打引导文字/三角的 cx 与 opa ——
        // 数据 `gui_text/on` 的滑入看这个（文字 x 从 16 走到 6、三角只在前 4 帧有 opa）。
        if (guideDbg && pkg == "config" && guideTrace > 0) {
            guideTrace--
            val g = cfgDraw.filter {
                it.label == "g0" || it.label.startsWith("guide") || it.label == "index_triangle"
            }
            AppLog.i("Plamemo", "guide trace t=" + f1(t) + " n=" + g.size + " :: " +
                g.joinToString(",") { it.label + "@" + f1(it.cx) + " o" + f1(it.opa * 255f) })
        }
        // EX442：先按行重排，再把选中行的实心蓝拉满盖掉边线（`--ei cfgbarfix 0` 可回退）
        var cfgDraw2 = if (pkg == "config") cfgBlueBarCover(cfgOrderByRow(cfgDraw)) else cfgDraw
        // EX516（用户：「config 关闭时最开始一瞬间有那种轻微的瞬移现象」）—— 数据取证：
        // `CONFIG/hide` 的 type=7 裁剪窗**在 t=0 就是 `zx=1`（32 px 宽）**、整段不变，t=25 才跳到 y=544。
        // 也就是说 hide 的几何意图是「裁成左侧 32px 细条 + 行点缩没」，我们却从第 0 帧就把整块面板
        // 换成这个 32px 裁剪 ⇒ 开头那一下「瞬移/塌掉」。
        // 处理：hide 的前 2 帧**不应用裁剪窗**（保持整块面板），让过渡从「完整面板」开始；
        // 之后按数据走。`--ei cfghideclip 0` 可完全关掉 hide 期间的裁剪（A/B）。
        if (pkg == "config" && st == "hide" && cfghideClipOn) {
            if (t < 2f) cfgDraw2 = cfgDraw2.map { p -> p.also { it.clip = null } }
        }
        // EX325（取证）：`--es skipicon 0070` 逐个排除"外层胶囊灰点"是谁画的
        if (pkg == "config" && skipIcon.isNotEmpty()) {
            val before = cfgDraw2.size
            cfgDraw2 = cfgDraw2.filterNot { it.icon == skipIcon }
            if (cfgDbgWanted) AppLog.i("Plamemo", "skipicon " + skipIcon + " → 去掉 " + (before - cfgDraw2.size) + " 个部件")
        }
        // EX318：EX311 的 2 帧门闩与 EX316 的"首帧喂终态"都已删 —— 病根在 cfgLayerVars
        // （没选中的行也在喂 out），那里已改成"只在真失去焦点时播一次 out"。
        // EX311 诊断：逐帧画一批就记一次耗时（st + 部件数 + ms），用来区分"掉帧"与"帧数被拉长"
        if (slowDbg && slowLeft > 0 && pkg == "config") {
            slowLeft--
            val t0 = android.os.SystemClock.uptimeMillis()
            drawMotionParts(pkg, cfgDraw2, k, dyOff, 1f)
            val dt = android.os.SystemClock.uptimeMillis() - t0
            AppLog.i("Plamemo", "cfgSlow f=" + frameCount + " st=" + st + " t=" + f1(t) +
                " parts=" + cfgDraw2.size + " draw=" + dt + "ms panelOpen=" + cfgPanelOpen +
                " p=" + f2(cfgPanelP))
            return
        }
        // EX311（用户："虚线肯定有问题，pc 版没虚线"）：这圈虚线是数据 `gauge_sound_ring`
        // （tex#000/0075，本身就是虚线圆角框），由 `btn_slider_frame` 的 on/over/press 叠加；
        // PC 版滑条静止/选中都没有它 ⇒ 统一不画（按下态我们也没做，见 _cfg_extra_parity §12.1）。
        // EX322：`gauge_sound_ring`（0075 点线环）**不再无条件过滤**。数据里它只在 `on/over/press/out`
        // 这些状态里出现（`off` 没有），而我们现在只对"正在按/拖的那一根"喂 `press` ⇒ 平时不会有环、
        // 按下才出现（这就是用户要的"选中态"，并且不再靠压暗表达）。

        // EX318（用户："未使用应为灰色、下方应该有虚线"）：滑条的**底框就用数据给的 0071/0072**。
        // 离线逐像素核实过：0071（203×35）= 蓝胶囊边框 + **一整排灰色刻度**（未使用的刻度，灰度 ≈ (200,200,200)）
        // + **底部一排蓝色虚线**（y≈25/26）；0072（142×35）是 VOICE 两列的窄版。它们的刻度栅格与
        // 0073/0074（蓝色刻度条）**逐列对齐**（0071 从 x=22 起、与 0073 的 x=0 起完全同相）。
        // 所以正确画法 = 0071 垫底（灰刻度 + 虚线 + 边框都在里面）+ 0073 按 value 裁剪盖在上面（已用刻度变蓝）
        // ⇒ 未使用 = 灰、已使用 = 蓝、底部有虚线、外框也在，全部来自数据、不需要自造。
        // EX312/EX315 曾把它换成 0077（干净胶囊）/只在拖动时画，是因为当时把这两排"虚线/灰刻度"当成了脏东西；
        // 用户 2026-11-14 明确要它们 ⇒ 恢复数据原样。
        // EX323：这里原来是 EX311 留下的**第二道**过滤（按 icon 剔掉 0075/0076）—— 上一轮只删了按层名的那道，
        // 所以环一直没画出来（用户"没看到"）。现在整体不再过滤：数据里 0075/0076 只在
        // `on/over/press/out` 出现，而我们只对**正在按/拖的那一根**喂 `press` ⇒ 平时不会有环。
        // EX313（用户：选中行刻度条被蓝底盖住）：**刻度条必须最后画**（蓝底/胶囊都在它下面）。
        // 0073 = `btn_slider_bar`（BASIC/TEXT/SOUND）、0074 = `btn_slider_chr_bar`（VOICE）。
        // 数据里这两层与 cursor 的先后会随 select 态变化（`over` 的 `レイヤ1` 还会把高亮拉宽），
        // 所以不靠数据顺序：直接把刻度条稳到列表末尾。
        if (pkg == "config") {
            val bars = cfgDraw2.filter { it.tex == "tex#000" && (it.icon == "0073" || it.icon == "0074") }
            if (cfgDbgWanted && cfgDbgN < 200) {
                AppLog.i("Plamemo", "cfgBar n=" + bars.size + " :: " + bars.joinToString(",") {
                    "icon=" + it.icon + "@" + f1(it.cx) + "," + f1(it.cy) + " opa=" + f1(it.opa * 255f) +
                        " clip=" + (it.clip?.joinToString(",") { c -> f1(c) } ?: "-")
                })
            }
            if (bars.isNotEmpty()) {
                // EX316：灰色暗刻度 = 同一张 0073 的**无 tint** 副本（`btn_slider_bar/off` 就是没 color 的那份），
                // 铺满整条画在蓝条下面 ⇒ 左蓝右灰。蓝段仍按 value 用 clip 裁（数据 mask 窗口是跟随 knob 的，
                // 直接套会只剩 5px，见 parity §14）。
                if (cfgDbgWanted && cfgDbgN < 200) {
                    val desc = bars.joinToString(",") { b ->
                        "icon=" + b.icon + " color=0x" + Integer.toHexString(b.color) +
                            " hasColor=" + b.hasColor
                    }
                    AppLog.i("Plamemo", "bar tint: " + desc + " n=" + bars.size)
                }
                // EX319（用户："滑块不要用 value 值自己算，直接用游戏原版的方法"）：
                // **原版根本没有"按 value 算 clip"这一步** —— 蓝条是静态的，靠它外面那层
                // `slider/slider/mask`（type=7 裁剪窗）随参数 `value` 平移来"露出"多长：
                //   · 窗宽 = zx×32 = 5×32 = 160 ≈ 条宽 159（VOICE 是 3.1×32 = 99.2 ≈ 97）
                //   · 窗心 `coord.x` 从 **−155**（value=0，露出左端 ~4px）线性滑到 **0**（value=1，整条露出）
                //   · 脚本只做一件事：`slider.setVariable("value", pos)`（override.nut:974）
                // 我们已经把 `value` 喂进 `slider` 实例（`cfgOverrides` 的 `layerParam`），
                // 而采样器对带连续参数的状态会自动把时间轴定在 `t = value`（`ParamSpec.frameOf`），
                // 于是 mask 的 coord 帧间插值就是"原版填充"，`p.clip` 由数据给出。
                // 所以这里**只做 z 序**（刻度条最后画，压在高亮底上），clip / opa 一律用数据给的。
                // EX324：EX322 那段"忽略滑条 tint"的补丁**已删** —— 根因修好后，`0x999999` 在 MODULATE2X 下
                // 是 **1.2 倍提亮**（不再是 0.6 倍压暗），所以按下时滑条自然变亮，不用再动 color。
                // EX323（用户："没看到，会不会被挡住了"）：`gauge_sound_ring`（0075）是"按下"那一态的点线环，
                // 但它和胶囊在**同一个状态**里，我们的层序把它画在胶囊**下面** ⇒ 被 0071 的不透明胶囊整块盖住，
                // 只剩露在轮廓外的几个点（用户看到的"外层胶囊有灰点、像没裁好"就是它）。
                // 环本来就比胶囊大一圈（0075 是 195×27 的描边，跟着胶囊走），原意是**压在胶囊上的高亮描边**，
                // 所以把它像刻度条一样稳到列表末尾（最后画）。
                // EX325（用户："选中态内部应该还有一圈"）：把 `gauge_sound_ring` 找回来**画在胶囊里面**。
                // 它就是 0075（195×27 的点线圆角描边），比胶囊 203×35 小一圈 ⇒ 天然是"内圈"。
                // 之前看到的"外层灰点"是**图集渗色**（见 drawMotionParts 的 inset 修正），不是这圈，所以环可以留。
                // EX329（用户："还是先用素材吧"）：回到数据里的 `gauge_sound_ring`(0075) 那张点线贴图。
                // EX328 曾按"四角更厚"改成自己按弧长画点（`drawDottedRoundRect`），用户选择仍用素材 ⇒ 撤掉自绘。
                // 0075 的圆角处点会略密（素材本身如此，6× 放大 `_cfgfix/ring0075_6x.png`），先接受。
                // 环仍**从原位摘掉、稳到列表末尾**（画在胶囊与刻度条之上，只画一遍）。
                val rings = cfgDraw2.filter { it.label == "gauge_sound_ring" }
                // 注意：必须把环从原位**摘掉**再加到末尾，否则会画两遍（原位那份被胶囊盖住、只剩外圈几个点，
                // 就是用户看到的"外层胶囊有灰点"）。
                cfgDraw2 = (cfgDraw2.filterNot {
                    it.label == "gauge_sound_ring" ||
                        (it.tex == "tex#000" && (it.icon == "0073" || it.icon == "0074"))
                } + bars + rings)
            }
        }
        // EX332（用户："环肯定有数据，翻源码"）：**数据里确实有环的淡出**，EX331 那条自补淡出是多余的，已删。
        // `btn_slider_frame/out` 的 `gauge_sound_ring` 层：
        //   t=0  {icon:0075, mask:0}            ← 满不透明
        //   t=11 {icon:0075, mask:1024, opa:0}  ← mask 的 0x400 位 = "这一帧写了 opa"，值 0 ⇒ 完全透明
        // 我们的解析一直是按 `content.opa` 读的（lerp 里 `mo()` 用 `occ` 曲线插），所以只要真的进 `out`，
        // 环就会**自己淡出**；之前"没看到"是 EX332 上面那个"点亮被自己熄掉"的手势 bug 造成的观感。
        drawMotionParts(pkg, cfgDraw2, k, dyOff, 1f)
        // EX447：把选中条左侧那条"细边→实心层"的缝用实心蓝补掉（几何拉伸压不住抗锯齿）
        if (pkg == "config") drawCfgSeams()
        // EX321（用户："TEXT 面板下选中设置后原版会出现明显的字"）：TEXT 页的示例文字是**逐字打出来的**。
        if (pkg == "config") drawCfgTextSample(cfgDraw2, cfgPanelDx, k, dyOff)
    }

    // ================= EX321：TEXT 页的"动态示例文字" =================
    //
    // PC 出处（override.nut:2878 updateTextCount + system.nut:928 calcTextCount）：
    //   · **onMain 每帧**调 updateTextCount()，只有 `m_on_tab == false && m_tab == 1` 才让 showCount 非 0；
    //   · calcTextCount(maxnum, startTick)：`chStep = (1 - textSpeed) * 50` ms/字、`autoWait = (1 - autoSpeed) * 2000`
    //     ms，`textTime = chStep * maxnum`，`allTime = textTime + 100 + autoWait`，`totalTime = allTime + 100`；
    //     状态机 0=逐字打出（showCount = maxnum * time / textTime）→ 1=整句停留到 allTime →
    //     2=空白到 totalTime → 回到 0 并重开计时（无限循环）。
    //   · 文字本体是 `motioninfo` 里 type="text" 的那个元素：`今日から俺たちパートナーだね。よろしく、アイラ`
    //     （23 字，fontSize 24），画在 `txt_speed_win`（tex#003/0066，650×79 的蓝窗）里、标签"テキスト表示サンプル"下面。
    private var cfgTxT0 = 0L
    private var cfgTxState = 0
    private var cfgTxKey = ""
    private var cfgTxShow = 0
    /** motioninfo 里那条示例文字（getText("text") 取的就是它） */
    private val CFG_SAMPLE_TEXT = "今日から俺たちパートナーだね。よろしく、アイラ"

    /** 按 PC 的 calcTextCount 算这一帧该显示几个字 */
    private fun cfgTextShowCount(now: Long, maxNum: Int): Int {
        val speed = cfgVal["textSpeed"] ?: 1f
        val auto = cfgVal["autoSpeed"] ?: 1f
        val key = cfgTab.toString() + "|" + cfgOnTab + "|" + cfgFocus + "|" + speed + "|" + auto
        if (key != cfgTxKey) { cfgTxKey = key; cfgTxT0 = now; cfgTxState = 0; cfgTxShow = 0 }
        val time = (now - cfgTxT0).toFloat()
        val chStep = (1f - speed) * 50f
        val autoWait = (1f - auto) * 2000f
        val textTime = chStep * maxNum
        val allTime = textTime + 100f + autoWait
        val totalTime = allTime + 100f
        when {
            cfgTxState > 1 -> {
                if (time > totalTime) { cfgTxState = 0; cfgTxT0 = now; cfgTxShow = 0 } else cfgTxShow = 0
            }
            cfgTxState > 0 -> {
                if (time > allTime) { cfgTxState = 2; cfgTxShow = 0 } else cfgTxShow = maxNum
            }
            textTime <= 0.001f || time >= textTime -> { cfgTxState = 1; cfgTxShow = maxNum }
            else -> cfgTxShow = (maxNum * time / textTime).toInt().coerceIn(0, maxNum)
        }
        return cfgTxShow
    }

    /** 画示例文字：位置取数据里 `txt_speed_win` 的窗（跟着面板位移 dx 走，被窗裁掉） */
    private fun drawCfgTextSample(parts: List<MotionDoc.Part>, dx: Float, k: Float, dyOff: Float) {
        if (cfgTab != 1 || cfgOnTab || cfgPanelP < 0.05f) return
        val doc = motion("config") ?: return
        val box = parts.firstOrNull { it.label == "txt_speed_win" } ?: return
        val ic = doc.icon(box.tex, box.icon) ?: return
        val ox = if (box.hasOxy) box.ox else 0f
        val oy = if (box.hasOxy) box.oy else 0f
        val w = ic.w * box.sx
        val h = ic.h * box.sy
        val left = box.cx + dx - (ic.ox + ox) * box.sx
        val top = box.cy - (ic.oy + oy) * box.sy
        val n = cfgTextShowCount(android.os.SystemClock.uptimeMillis(), CFG_SAMPLE_TEXT.length)
        if (n <= 0) return
        val shown = CFG_SAMPLE_TEXT.substring(0, n.coerceAtMost(CFG_SAMPLE_TEXT.length))
        val padX = 14f
        val lines = wrapText(fontCodes, shown, w - padX * 2f)
        // 蓝窗里"テキスト表示サンプル"那行是印在贴图上的，正文从它下面开始（24px 字 + 2px 行距）
        val lineH = 26f
        applyClip(floatArrayOf(left, top, w, h), k, dyOff)
        for ((i, ln) in lines.withIndex()) {
            if (i >= 2) break
            drawTextRun(fontCodes, "textfont24", ln, left + padX, top + 27f + i * lineH, 1f, 1f, 1f, 1f)
        }
        applyClip(null, k, dyOff)
    }

    /**
     * EX320：CONFIG 右面板的进退曲线 = **EXTRA 页面滑动那条数据曲线**，逐点照抄，不是自造：
     * `pm_extra_album/album/show` 的 `list_lay` 关键帧是 t=15(f, ccc=0) → t=30，即**段首帧**带
     * `ccc=0` ⇒ 顶层 `easing[0]` 的自然三次样条（`p` = 节点二阶导）。下面三行是那份表原样。
     * 为什么不用 `@[doc.easeAt]`：`config` 包自己的 `easing[0]` 是**另一条**曲线（u=0.2 只走 0.51，
     * 而 EXTRA 这条走 0.63），所以在 CONFIG 里取 `easeAt(0, …)` 得到的手感仍然"和 EXTRA 不一样"。
     * 曲线采样：u=0.1→0.444、0.2→0.625、0.3→0.738、0.5→0.875、0.8→0.974（强 ease-out）。
     */
    private val PANEL_EASE_X = floatArrayOf(
        0f, 0.0180489831f, 0.0473533124f, 0.204641968f, 0.369157761f,
        0.469865739f, 0.5831196f, 0.709103644f, 0.8480024f, 1f)
    private val PANEL_EASE_Y = floatArrayOf(
        0f, 0.151997641f, 0.290896326f, 0.630842268f, 0.795358062f,
        0.859534562f, 0.911902666f, 0.9526467f, 0.981951f, 1f)
    private val PANEL_EASE_M = floatArrayOf(
        0f, -226.564072f, -21.5682468f, -4.979511f, -2.25159979f,
        -1.6176914f, -1.1491437f, -0.8008155f, -0.7599864f, 0f)

    /** 自然三次样条求值（与 `MotionDoc.easeAt` 同一算式，节点换成 EXTRA 那条） */
    private fun panelEase(u: Float): Float {
        val uu = u.coerceIn(0f, 1f)
        var i = 0
        while (i < PANEL_EASE_X.size - 2 && PANEL_EASE_X[i + 1] < uu) i++
        val h = PANEL_EASE_X[i + 1] - PANEL_EASE_X[i]
        if (h <= 1e-6f) return PANEL_EASE_Y[i]
        val a = (PANEL_EASE_X[i + 1] - uu) / h
        val b = (uu - PANEL_EASE_X[i]) / h
        return a * PANEL_EASE_Y[i] + b * PANEL_EASE_Y[i + 1] +
            ((a * a * a - a) * PANEL_EASE_M[i] + (b * b * b - b) * PANEL_EASE_M[i + 1]) * h * h / 6f
    }

    /**
     * EX310：把「同一行（cy 相近）里 `cursor*` 的部件排到本行最前」—— 蓝底永远在滑条/开关下面。
     * 只动**行内**相对顺序，跨行顺序不变（因此不影响面板/窗框的层级）。
     */
    /**
     * EX314：行内**固定** z 序 —— `cursorbase`(0070，带虚线边的 L/边框) → `cursor_highlight`(0069，实心蓝)
     * → 刻度条(0073/0074) → 其它(文字等)。
     * 用户要求「把 0069 压在 0070 的虚线上，把虚线遮掉」：数据里 `cursor_*.on` 的顺序是 0069 在前、0070 在后，
     * 所以虚线边框会露在实心蓝外面；这里显式把 0070 排到 0069 之前。
     */
    private fun cfgPartRank(p: MotionDoc.Part): Int {
        val te = p.tex; val ic = p.icon
        return when {
            te == "tex#000" && ic == "0070" -> 0     // cursorbase（先画，被盖）
            te == "tex#000" && ic == "0069" -> 1     // cursor_highlight（实心蓝盖上去）
            te == "tex#000" && (ic == "0073" || ic == "0074") -> 2   // 刻度条
            p.label.trim().startsWith("cursor") -> 1
            else -> 3
        }
    }

    /**
     * EX444（用户："能不能只把下面拉长，盖住下面的灰线"）：**只把 0069 的底边拉到 0070 的底边**。
     * 数据差 2px（288.5 → 290.5），那 2px 就是蓝条下面露出的灰线；左侧的"细边 + 白缝"是 PC 本来的样子（EX443 拍过 PC 截图），一律不动。
     * `--ei cfgbarfix 0` 可关掉做 A/B。
     */
    @Volatile var cfgBarFix = true

    /**
     * EX442（用户："CONFIG 的蓝色选中条有灰线，不是有两个素材吗，用其中一个叠在另一个上面盖住"）：
     * 数据里一行的选中态是两层 —— `cursorbase`(tex#000/0070，533×35，比实心层大一圈的 L 形边)
     * + `cursor_highlight`(tex#000/0069，511×33 实心蓝)。按原坐标叠，边会比实心层宽出
     * 约 (9,0,13,2)px，看起来就是"蓝条外还有一条浅色/灰线"。
     * 这里把实心层**拉满到边层的矩形**（原点对齐），把那条线整个盖住。
     */
    /** EX447：选中条"细边与实心层之间"的缝矩形（画完部件后用实心蓝补一笔，见 [drawCfgSeams]） */
    private val cfgSeamRects = ArrayList<FloatArray>()

    private fun drawCfgSeams() {
        if (!cfgBarFix || cfgSeamRects.isEmpty()) return
        setBlend(0)
        for (r in cfgSeamRects) drawSolid(r[0], r[1], r[2], r[3], 0.318f, 0.686f, 0.945f, 1f)
        resetRot()
    }

    private fun cfgBlueBarCover(list: List<MotionDoc.Part>): List<MotionDoc.Part> {
        cfgSeamRects.clear()
        if (!cfgBarFix || list.size < 2) return list
        val doc = motion("config") ?: return list
        val out = ArrayList<MotionDoc.Part>(list.size)
        out.addAll(list)
        var i = 0
        while (i < out.size) {
            val cy0 = out[i].cy
            var j = i + 1
            while (j < out.size && Math.abs(out[j].cy - cy0) < 12f) j++
            val seg = out.subList(i, j)
            // EX447：一行里可能同时有**两份** 0069/0070（选中态与上层副本叠在一起），
            // 以前只取 firstOrNull ⇒ 只盖了其中一份，屏幕上看到的那条边没动。
            // 现在按 cy 最近配对，每一对都处理。
            val bases = seg.filter { it.tex == "tex#000" && it.icon == "0070" }
            val fills = seg.filter { it.tex == "tex#000" && it.icon == "0069" }
            for (fill in fills) {
            val base = bases.minByOrNull { Math.abs(it.cy - fill.cy) }
            if (base != null) {
                val bi = doc.icon(base.tex, base.icon)
                val fi = doc.icon(fill.tex, fill.icon)
                if (bi != null && fi != null && fi.w > 0f && fi.h > 0f) {
                    val by = base.cy - bi.oy * base.sy
                    val bh = bi.h * base.sy
                    // EX444（用户："能不能只把下面拉长，盖住下面的灰线"）：**只对齐底边**。
                    // 数据：0069 的底 = cy 272 + 16.5 = 288.5，0070 的底 = 273 + 17.5 = 290.5，
                    // 差 2px —— 那 2px 就是蓝条下面露出来的那条灰线。左右/上边一律不动，
                    // 左边的"细边 + 白缝"（PC 本来就有）保持不变。
                    val fillTop = fill.cy - fi.oy * fill.sy
                    val newH = (by + bh) - fillTop
                    if (newH > 1f) {
                        fill.sy = newH / fi.h
                        fill.cy = fillTop + fi.oy * fill.sy
                    }
                    // EX447（用户："虚线没压到，再拉一点"）：0.5 舞台 px 只是把灰线挪进缝里，肉眼还在。
                    // 缝总宽 ≈2.4 舞台 px（细边右缘 234.7 → 实心层左缘 237.1），拉到 **2.0 舞台 px**
                    // 就把两条抗锯齿灰（490 / 494）都盖住，蓝条与细边连成一片。
                    // （想要回 PC 的"细边 + 白缝"：`--ei cfgbarfix 0` 关掉整个对齐即可。）
                    val fillLeft = fill.cx - fi.ox * fill.sx
                    val fillRight = fill.cx + (fi.w - fi.ox) * fill.sx
                    // EX448（用户："白缝不需要遮，只要遮住灰线就行"）：实心层几何**不动**（不动就不会
                    // 把抗锯齿灰挪位置），只在自己的左缘补一条 **0.6 舞台 px**（≈1.2 设备 px）的实心蓝，
                    // 盖住那颗灰像素；白缝 3 设备 px 保留。
                    val ty = fill.cy - fi.oy * fill.sy
                    val th = fi.h * fill.sy
                    // 实机实测（2.083×）：实心层的**绘制**左缘比 fill.cx-ox*sx 再靠左 ≈5.4 舞台 px
                    // （0069 图集里左侧留了一圈透明边），灰线就在它左侧 0.5 舞台 px 处。
                    // 这里按"绘制左缘 - 0.5"定位那 1 设备 px 的灰，宽度 0.7 只盖它，白缝（3 设备 px）保留。
                    cfgSeamRects.add(floatArrayOf(fillLeft - 5.9f, ty, 0.7f, th))
                    if (screenPanelDbg) AppLog.i("Plamemo", "cfgBar seam fill " + fill.icon +
                        " left=" + f1(fillLeft) + " seamW=0.6 (fi.ox=" + f1(fi.ox) + " len=" + f1(fi.w) +
                        ") base " + base.icon + " bottom=" + f1(by + bh))
                }
            }
            }
            i = j
        }
        return out
    }
    private fun cfgOrderByRow(list: List<MotionDoc.Part>): List<MotionDoc.Part> {
        if (list.size < 2) return list
        val out = ArrayList<MotionDoc.Part>(list.size)
        var i = 0
        while (i < list.size) {
            val cy0 = list[i].cy
            var j = i + 1
            while (j < list.size && Math.abs(list[j].cy - cy0) < 12f) j++
            val seg = list.subList(i, j)
            // EX314：行内按固定 rank 稳定排序（0 = 最底）：0070 → 0069 → 刻度条 → 其它
            out.addAll(seg.sortedBy { cfgPartRank(it) })
            i = j
        }
        return out
    }

    /** 上一次画出来的面板部件（点按命中用；绘制与命中同序，见 EX17 的 rank 排序） */
    @Volatile private var lastTitleParts: List<MotionDoc.Part> = emptyList()
    private val partSizeCache = HashMap<String, Pair<Float, Float>>()

    /**
     * CONFIG 面板内的点按命中（EX19）。坐标 = 舞台（960×544），与 `screenToStage` 一致。
     * 命中顺序：条目行（`cursor_*`/`toggle_*`/`slider*`）→ 滑条左右半区 = ±1 档。
     * 矩形来自**实际绘制的部件**（含图标的像素尺寸），与绘制同一个 rank 顺序。
     * 返回 "row:N" / "slider:N:+1|-1" / "miss"。
     */
    fun titlePanelTap(sx: Float, sy: Float): String {
        // 对话框开着时**只判对话框**（EX21，先于面板）：命中「是」/「否」→ 确认/取消；
        // 其它位置一律吞掉（返回 "dialog"），不穿透到面板。
        if (dlgState != null) return dialogTap(sx, sy)
        if (titlePanel != "config") return "miss"
        val pkg = "config"
        var hit = "miss"
        // 条目实例本身不产生 Part（只有内部的 toggle_waku / cursor_highlight 等子层才产生），
        // 所以按"这些子层按 cy 聚成组、第 i 组 = 第 i 行"来定位行带（同页的行是竖排的）。
        // ① 左侧页签列（先于行命中）：页签的圈/点/文字在数据里是
        // `外まる非選択B/T/S/V`（未选中四个圈）+ `外まる選択`/`中丸選択`（选中那行），
        // 按 cy 聚成 ≤4 组、组序 = BASIC/TEXT/SOUND/VOICE。x 限制在左侧列，避免和行内同名字层打架。
        //
        // EX303（用户："左侧四个选项的选择方式直接搬 EXTRA 的选择方式"）：
        // 旧实现**只判 y**（`|sy-cy| <= 16`，不看 x）⇒ 右侧任何一条设置行只要和页签同高，点上去就跳页签
        // （实测：点第二行的「是/否」→ 日志 `config tap 776,186 → tab:2`，直接跳到 SOUND）。
        // 现在照 EXTRA 的口径：**左列是控件区**（x 到列右缘为止，见 [configTabStripRight]），
        // y 用数据里的四个行带（EX305 起取相邻行中心的中点 ⇒ 连续无缝，见下面的 lo/hi）。
        run {
            val bands = ArrayList<Float>()
            for (p in lastTitleParts) {
                if (p.label == "backlog" || p.label.startsWith("外まる非選択") ||
                        p.label.startsWith("外まる選択") || p.label.equals("中丸選択")) {
                    if (bands.none { Math.abs(it - p.cy) < 20f }) bands.add(p.cy)
                }
            }
            if (bands.isNotEmpty()) {
                val sorted = bands.sorted()
                // EX305：行带改成**相邻行中心的中点**（首/末行按行距外扩半格）= 连续、无缝。
                // 依据：EXTRA 四行的数据矩形是 48 高、行距 47（extraTabRowRects），本来就没有缝；
                // 改前这里用 ±22（行距 47 ⇒ 留 3px 死缝），点在缝里什么都不发生 —— 与 EXTRA 不一致。
                val lo = FloatArray(sorted.size)
                val hi = FloatArray(sorted.size)
                for (k in sorted.indices) {
                    val gapUp = if (k > 0) (sorted[k] - sorted[k - 1]) / 2f else
                        (if (sorted.size > 1) (sorted[1] - sorted[0]) / 2f else 23.5f)
                    val gapDn = if (k < sorted.size - 1) (sorted[k + 1] - sorted[k]) / 2f else gapUp
                    lo[k] = sorted[k] - gapUp
                    hi[k] = sorted[k] + gapDn
                }
                var i = -1
                for (k in sorted.indices) if (sy >= lo[k] && sy <= hi[k]) { i = k; break }
                if (i in 0..3 && sx >= -10f && sx <= configTabStripRight) {
                    // EX305：**就地切页**（不是 EX304 的收起）。真正起播动画的是
                    // MainActivity → configTabTo(i) → 数据 trans_<当前>to<目标>（30 帧），
                    // 其中四个 btn_* 实例由数据自己切成 out(16f)/over(61f) —— 与 EXTRA 同一张帧表。
                    AppLog.i("Plamemo", "config tap " + sx.toInt() + "," + sy.toInt() + " → tab:" + i +
                        "（左列控件区 x≤" + f1(configTabStripRight) + "，行带 " +
                        f1(lo[i]) + ".." + f1(hi[i]) + "）")
                    hit = "tab:" + i
                }
            }
        }
        // EX305：页签命中就直接返回 —— 不再落到右侧设置行的命中逻辑（改前靠 return，现在只在这里收口）。
        if (hit.startsWith("tab:")) return hit
        // EX538（用户 2026-11-22：「左侧点击关闭范围扩到整条页签竖列」）：level 2 时，四个行带之外的
        // 左列空白也算"点左列" = 收起右面板（与 EXTRA 的 `leftclose` 同口径，见本文件 13265-13268：
        // `x <= stripRight` 即收起；阈值取页签列右缘，不手写坐标）。level 1 不加（那会把整列变成"选中"）。
        if (cfgPanelOpen && sx >= -10f && sx <= configTabStripRight) {
            AppLog.i("Plamemo", "config tap " + sx.toInt() + "," + sy.toInt() +
                " → leftclose（左列整列，tab=" + cfgTab + "）")
            return "tab:" + cfgTab
        }
        // EX306：level 1 没有右面板（那批 part 根本没画），行不参与命中 —— 否则点在空白处会改隐藏的行。
        if (!cfgPanelOpen) return hit
        // EX310：行/列的解析抽到 [cfgRowAtPoint]（点按与拖动共用同一份几何，不许两套）
        val rh = cfgRowAtPoint(sx, sy)
        if (rh == null) {
            AppLog.i("Plamemo", "config tap " + sx.toInt() + "," + sy.toInt() + " → miss（parts=" +
                lastTitleParts.size + " rows=" + configRowCfg().size + "）")
            return "miss"
        }
        if (cfgHitDbg) {
            AppLog.i("Plamemo", "config hit (" + sx.toInt() + "," + sy.toInt() + ") → row=" + rh.row +
                " var=" + (configRowCfg().getOrNull(rh.row)?.varName ?: "-") +
                " kind=" + rh.kind + " ctrl=" + f1(rh.px0) + ".." + f1(rh.px1))
            return "row:" + rh.row
        }
        return when {
            rh.kind == 1 ->
                if (rh.px0 <= rh.px1 && sx in rh.px0..rh.px1) "toggle:" + rh.row else "row:" + rh.row
            rh.px0 <= rh.px1 && sx in rh.px0..rh.px1 ->
                "slider:" + rh.row + ":" + (if (sx > (rh.px0 + rh.px1) / 2f) "+1" else "-1")
            else -> "row:" + rh.row
        }
    }

    /** EX310：一次行命中的结果（行号 + 控件 bbox；`px0 > px1` = 该行没有控件） */
    private class CfgHit(val row: Int, val kind: Int, val px0: Float, val px1: Float)

    /**
     * EX310：把「点 (sx,sy) 落在哪一行、哪一列、哪个控件上」解析出来 —— **点按与拖动共用**。
     * 几何全部来自实际画出来的部件（[lastTitleParts]），不写死坐标：
     *   · 行 = 按 cy 聚类；VOICE 两列同 y ⇒ 再按 x 聚类分列（列数来自 `genBtnDef`）；
     *   · 格号 = 视觉行号 × 列数 + 列号，用 [CfgRow.rawIdx] 反查（VOICE 第 10 项是 null ⇒ 空格不命中）；
     *   · 控件 bbox = 本格里除 `cursor*`（整行高亮底）以外、位于文字右侧的那批部件。
     */
    private fun cfgRowAtPoint(sx: Float, sy: Float): CfgHit? {
        if (!cfgPanelOpen || titlePanel != "config") return null
        val pkg = "config"
        val rowPs = lastTitleParts.filter {
            it.label.startsWith("toggle_") || it.label.startsWith("cursor_") ||
                it.label.startsWith("slider") || it.label.startsWith("off") || it.label.startsWith("on")
        }
        val rows = configRowCfg()
        if (rowPs.isEmpty() || rows.isEmpty()) return null
        val groups = ArrayList<MutableList<MotionDoc.Part>>()
        for (p in rowPs.sortedBy { it.cy }) {
            val g = groups.lastOrNull()
            if (g != null && Math.abs(g[0].cy - p.cy) < 12f) g.add(p) else groups.add(mutableListOf(p))
        }
        val cols = cfgCols(cfgTab)
        for ((gi, g) in groups.withIndex()) {
            val buckets = ArrayList<MutableList<MotionDoc.Part>>()
            if (cols <= 1) {
                buckets.add(g)
            } else {
                for (p in g.sortedBy { it.cx }) {
                    val b = buckets.lastOrNull()
                    if (b != null && p.cx - b.last().cx <= CFG_COL_GAP) b.add(p)
                    else buckets.add(mutableListOf(p))
                }
            }
            var col = -1; var best = Float.MAX_VALUE
            for ((ci, b) in buckets.withIndex()) {
                val c = b.sumOf { it.cx.toDouble() }.toFloat() / b.size
                if (Math.abs(c - sx) < best) { best = Math.abs(c - sx); col = ci }
            }
            if (col < 0 || col >= cols) continue
            val bsel = buckets[col]
            if (sx !in (bsel.minOf { it.cx } - CFG_COL_PAD)..(bsel.maxOf { it.cx } + CFG_COL_PAD)) continue
            val slot = gi * cols + col
            val chosen = rows.indexOfFirst { it.rawIdx == slot }
            if (chosen < 0) continue
            val sel = bsel
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in sel) {
                val sz = motionPartSize(pkg, p) ?: continue
                minY = minOf(minY, p.cy - sz.second / 2f); maxY = maxOf(maxY, p.cy + sz.second / 2f)
            }
            if (minY > maxY || sy !in (minY - 14f)..(maxY + 14f)) continue
            val nonBase = sel.filter { !it.label.trim().startsWith("cursor") }
            val labelCx = nonBase.minOfOrNull { it.cx } ?: sx
            var px0 = Float.MAX_VALUE; var px1 = -Float.MAX_VALUE
            for (p in nonBase) {
                if (p.cx <= labelCx + 1f) continue
                val sz = motionPartSize(pkg, p) ?: continue
                px0 = minOf(px0, p.cx - sz.first / 2f); px1 = maxOf(px1, p.cx + sz.first / 2f)
            }
            return CfgHit(chosen, rows[chosen].kind, px0, px1)
        }
        return null
    }

    /**
     * 对话框内的点按（EX21）：用**实际画出来的 dialog 部件**做矩形命中。
     * 按钮层名在 `pm_dialog` 里是 `bt_no_*` / `bt_yes_*` 这一类（`states` 里能看到
     * `bt_no_bt`/`bt_no_off`），按 label 里含 yes/no 判"是/否"；点其它地方返回 "dialog"（吞掉）。
     */
    @Volatile private var lastDialogParts: List<MotionDoc.Part> = emptyList()
    private val dlgSizeCache = HashMap<String, Pair<Float, Float>>()

    private fun dialogTap(sx: Float, sy: Float): String {
        // EX335：YESNO 弹窗优先用**真数据按钮**（bt_maru/bt_batu 的 194×50 命中框），点了就出结果
        if (dlgYesNo) {
            val r = dialogHitResult(sx, sy)
            AppLog.i("Plamemo", "dialog tap(YESNO) " + sx.toInt() + "," + sy.toInt() + " → " + r)
            if (r >= 0) { dialogPick(r); return if (r == 1) "dialog:yes" else "dialog:no" }
            return "dialog"
        }
        // 按钮矩形取自**数据**：`pm_dialog.json` 的 `states[<dlgState>]` 里那组
        // `["tex", u,v,w,h, x, y, w2, h2, 1, "confirm_btn_off", "0001"]` + `"on"` ——
        // 两组的 (x,y,w2,h2) 就是「是」「否」两个按钮的舞台矩形（第 1 组=是、第 2 组=否，与绘制顺序一致）。
        val stName = dlgState
        val doc = dlgDoc
        if (stName != null && doc != null) {
            val arr = doc.optJSONObject("states")?.optJSONArray(stName)
            if (arr != null) {
                var idx = 0
                for (i in 0 until arr.length()) {
                    val q = arr.optJSONArray(i) ?: continue
                    val label = q.optString(10, "")
                    if (!label.startsWith("confirm_btn")) continue
                    val x = q.optDouble(5, 0.0).toFloat(); val y = q.optDouble(6, 0.0).toFloat()
                    val w = q.optDouble(7, 0.0).toFloat(); val h = q.optDouble(8, 0.0).toFloat()
                    if (sx in x..(x + w) && sy in y..(y + h)) {
                        val r = if (idx == 0) "dialog:yes" else "dialog:no"
                        AppLog.i("Plamemo", "dialog tap " + sx.toInt() + "," + sy.toInt() + " → " + r +
                                "（按钮 #" + idx + " @ " + x.toInt() + "," + y.toInt() + " " + w.toInt() + "x" + h.toInt() + "）")
                        return r
                    }
                    idx++
                }
            }
        }
        AppLog.i("Plamemo", "dialog tap " + sx.toInt() + "," + sy.toInt() + " → 对话框外，吞掉")
        return "dialog"
    }

    private fun dialogTapOld(sx: Float, sy: Float): String {
        var bestYes = Float.MAX_VALUE
        var bestNo = Float.MAX_VALUE
        var labels = ""
        for (p in lastDialogParts) {
            val sz = motion("pm_dialog")?.iconSize(p.tex, p.icon) ?: continue
            val x0 = p.cx - sz.first / 2f; val x1 = p.cx + sz.first / 2f
            val y0 = p.cy - sz.second / 2f; val y1 = p.cy + sz.second / 2f
            if (sx !in x0..x1 || sy !in y0..y1) continue
            val l = p.label.lowercase()
            val area = sz.first * sz.second
            if (l.contains("yes") || l.contains("はい")) { if (area < bestYes) bestYes = area }
            else if (l.contains("no") || l.contains("いいえ")) { if (area < bestNo) bestNo = area }
            labels += p.label + "(" + sz.first.toInt() + "x" + sz.second.toInt() + ") "
        }
        if (labels.isEmpty()) {
            AppLog.i("Plamemo", "dialog tap " + sx.toInt() + "," + sy.toInt() + " → miss（无部件命中）")
            return "dialog"
        }
        // 「是/否」两个按钮都在左侧那一带；用 label 判不够稳时退化为"左半=是、右半=否"是不允许的（手写坐标），
        // 所以这里只认 label 命中，其余一律吞掉。
        return when {
            bestYes < Float.MAX_VALUE -> "dialog:yes"
            bestNo < Float.MAX_VALUE -> "dialog:no"
            else -> {
                AppLog.i("Plamemo", "dialog tap " + sx.toInt() + "," + sy.toInt() + " → 命中非按钮: " + labels)
                "dialog"
            }
        }
    }

    private fun titlePanelTapOld(sx: Float, sy: Float): String {
        val pkg = "config"
        var hit = "miss"
        for ((i, r) in configRowCfg().withIndex()) {
            val labels = setOf(r.label, r.part)
            val ps = lastTitleParts.filter { it.label in labels }
            if (ps.isEmpty()) continue
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in ps) {
                val sz = motionPartSize(pkg, p) ?: continue
                minX = minOf(minX, p.cx - sz.first / 2f); maxX = maxOf(maxX, p.cx + sz.first / 2f)
                minY = minOf(minY, p.cy - sz.second / 2f); maxY = maxOf(maxY, p.cy + sz.second / 2f)
            }
            if (minX > maxX) continue
            val y0 = minY - 12f; val y1 = maxY + 12f          // 行带（图标约 24px 高，上下各放宽 12）
            if (sy in y0..y1) {
                // 只有落在**滑条/开关自身那块矩形**里才改值；行内其它位置（任意 x）= 聚焦这一行
                var px0 = Float.MAX_VALUE; var px1 = -Float.MAX_VALUE
                for (p in lastTitleParts.filter { it.label == r.part }) {
                    val sz = motionPartSize(pkg, p) ?: continue
                    px0 = minOf(px0, p.cx - sz.first / 2f); px1 = maxOf(px1, p.cx + sz.first / 2f)
                }
                val mid = (px0 + px1) / 2f
                hit = when {
                    px0 <= px1 && sx in px0..px1 && sx > mid -> "slider:" + i + ":+1"
                    px0 <= px1 && sx in px0..px1 -> "slider:" + i + ":-1"
                    else -> "row:" + i
                }
                break
            }
        }
        if (hit == "miss") AppLog.i("Plamemo",
            "config tap " + sx.toInt() + "," + sy.toInt() + " → miss")
        return hit
    }

    /** 部件的像素尺寸（tex/icon → 贴图页里的图标宽高） */
    private fun motionPartSize(pkg: String, p: MotionDoc.Part): Pair<Float, Float>? {
        val key = pkg + "/" + p.tex + "/" + p.icon
        partSizeCache[key]?.let { return it }
        val sz = motion(pkg)?.iconSize(p.tex, p.icon) ?: return null
        partSizeCache[key] = sz
        return sz
    }

    // ===== EXTRA 内部的四个独立面板（pm_extra_album / music / movie / memory）=====
    /**
     * 四个面板包各只有一个「底板对象」，但名字不统一（album / music / movie / memory）。
     * 这张表里**只有对象名，没有任何坐标**：底板矩形、格子矩形、装饰件全部由
     * [MotionDoc] 从 JSON 的 layer 树 + `source.<page>.icon` 求值（见 [drawScreen]）。
     *
     * 出处（`object` 键）：四个包都只有 2~8 个对象，其中
     *   · `pm_extra_album`  → `album`（states: hide/left/normal/right/show/show2）
     *   · `pm_extra_music`  → `music`（hide/normal/show/up/up_scroll/down/down_scroll）
     *   · `pm_extra_movie`  → `movie`（hide/hide2/normal/show/show2）
     *   · `pm_extra_memory` → `memory`（hide/normal/show/title/up/up_scroll/down/down_scroll）
     * 稳态都是 `normal`（`lastTime = 1`，静态），所以画的时候 t 传 0。
     */
    private val EXTRA_PANEL_OBJ = mapOf(
        "pm_extra_album" to "album",
        "pm_extra_music" to "music",
        "pm_extra_movie" to "movie",
        "pm_extra_memory" to "memory"
    )

    /**
     * 面板自己的离散参数（`--ei mparam N`），含义按面板：
     *   · album  → 页码（0 基）
     *   · music  → 列表第一行的曲目下标（0 基，滚动偏移）
     *   · movie  → 聚焦格（0..8）
     *   · memory → 列表第一格的回想下标（0 基，滚动偏移）
     */
    @Volatile private var screenParam = 0
    fun setScreenParam(i: Int) { screenParam = i }

    /** 调试：把面板里每个部件的**舞台矩形**打一行日志（`--ei mparts 1`），用于几何表对位 */
    @Volatile private var geomDump = false
    private var geomDone = false
    fun setGeomDump(b: Boolean) { geomDump = b; geomDone = false }

    // ===== 存档槽位（pm_saveload）=====
    // 6 个槽在数据里：`SAVE/LOAD/QUICKLOAD` 的 `thumbnail` 容器（自身没有 content）
    // 下面挂着 type=3 实例层 thumbnail_01..06（src=Save_thumbnail, icon=bt），coord 依次
    // (-196,-107) (244,-107) (-196,23) (244,23) (-196,152) (244,152)，与 motioninfo 的
    // columns=2 / rows=3 一致（2 列 × 3 行，x 间距 440、y 间距 130/129 照数据）。
    // 每格的缩略图落点也不在渲染器里推：`Save_thumbnail/bt` 的 type-1 层 `thumbnail`
    // 写着 coord(-117,-1)、zx/zy 11.125/6.25，MotionDoc.areaBoxes() 用和取样同一套
    // 坐标累加换算成舞台矩形（16 px/单位 ⇒ 178×100）；底板 `area`(27×8 ⇒ 432×128) 的
    // 宽度与图集 `tex#000/0013` 的 432 一致。这里只负责把 slotN.png 贴进那个矩形。
    private val slotTex = HashMap<Int, Int>()
    private val slotDim = HashMap<Int, Pair<Int, Int>>()
    private val slotPending = HashMap<Int, android.graphics.Bitmap?>()
    private var slotDbg = 0
    /** extraDraw 摘要的上一行 key（状态/页码变化时必打一行） */
    private var lastExtraLog = ""

    // EX399（真机 crash）：2026-11-16 21:07:51 GLThread 抛 `ConcurrentModificationException`
    // at `flushSlotPending(4444) ← drawSaveSlots ← drawScreen` —— UI 线程的 `setSlotThumb()` 正在往
    // 同一个 HashMap 里塞缩略图，GL 线程在迭代它。加锁 + 取快照后清空（GL 只认快照）。
    private val slotLock = Any()
    fun setSlotThumb(i: Int, bmp: android.graphics.Bitmap?) {
        synchronized(slotLock) { slotPending[i] = bmp }
    }

    private fun flushSlotPending() {
        val batch: List<Pair<Int, android.graphics.Bitmap?>>
        synchronized(slotLock) {
            if (slotPending.isEmpty()) return
            batch = slotPending.entries.map { it.key to it.value }
            slotPending.clear()
        }
        for ((i, bmp) in batch) {
            slotTex[i]?.let { GLES20.glDeleteTextures(1, intArrayOf(it), 0) }
            slotTex.remove(i)
            if (bmp == null) continue
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            slotTex[i] = id[0]
            slotDim[i] = bmp.width to bmp.height
        }
    }

    /**
     * 把每格的缩略图贴进**数据给的矩形**：矩形由 [MotionDoc.areaBoxes] 算出
     * （`Save_thumbnail/bt` 的 `thumbnail` 面积层，178×100），这里不写任何格子坐标。
     * 槽号直接取实例层名 `thumbnail_01..06` 的尾号（槽位是数据里的 6 个 type=3 层）。
     */
    /**
     * EX337：把 6 个槽的**标题 / 日期时间**画在数据给的 `txt01..06` 与 `txt01_sub..` 面积层里。
     * 数据（`pm_saveload` 的 LOAD/normal）：txt0N = zx13.5 zy1.2（432×38）、txt0N_sub = zx13.5 zy2.5（432×80），
     * `motioninfo` 里 text 的 `fontSize 16 `、sub `12`、颜色 `4286743170 = 0xFF8B8B82`。
     * 空槽文字由调用方给（原版是 `MESSAGE_NODATA`）。
     */
    private var hideTxtDbg = 0
    private val txtBoxLogged = HashSet<String>()

    /** 标题行距（舞台 px）：16 = 16px 字号的 1.0em，PC 文本节点默认行高（EX378）。 */
    private val TITLE_LINE_PITCH = 16f

    /**
     * 把 [s] 按 [maxW] 折成**最多两行**：
     *  1. 优先找"两行都能放下"的最小切点 ⇒ 两行都完整、且尽量均衡；
     *  2. 两行放不下（超过两行）时：第一行塞满，第二行截断并加 `…`（宁可少字也不越界到缩略图上）。
     */
    private fun wrapTwoLines(s: String, maxW: Float, width: (String) -> Float): List<String> {
        if (width(s) <= maxW) return listOf(s)
        // EX383（用户给了实例：QUICKLOAD 第 7 页第 2 格，第二行从「12日目」开始）：
        // 标题是「スケジュール選択 12日目」——PC 在**空格**处断行（不是按字宽硬切）。
        // 规则：优先取"最后一个能放下的空格"断行（前缀放得下、余下也放得下）；没有空格再按字贪心。
        var spCut = -1
        for (i in s.indices) {
            if (s[i] != ' ' && s[i] != '　') continue
            if (width(s.substring(0, i)) <= maxW) spCut = i
        }
        if (spCut > 0) {
            val head = s.substring(0, spCut)
            val tail = s.substring(spCut + 1)
            if (tail.isNotEmpty() && width(tail) <= maxW) return listOf(head, tail)
            if (tail.isNotEmpty()) {
                var k2 = 0
                for (i in 1..tail.length) { if (width(tail.substring(0, i) + "\u2026") <= maxW) k2 = i else break }
                return listOf(head, if (k2 >= tail.length) tail else tail.substring(0, k2) + "\u2026")
            }
        }
        var first = 0
        for (i in 1 until s.length) {
            if (width(s.substring(0, i)) <= maxW) first = i else break
        }
        if (first <= 0) return listOf(s)
        val rest = s.substring(first)
        var second = 0
        for (i in 1..rest.length) {
            if (width(rest.substring(0, i) + "\u2026") <= maxW) second = i else break
        }
        val tail = if (second >= rest.length) rest else rest.substring(0, second) + "\u2026"
        return listOf(s.substring(0, first), tail)
    }

    private fun drawSaveSlotTexts(doc: MotionDoc, obj: String, state: String, t: Float, k: Float, dyOff: Float) {
        val texts = slTexts
        if (texts.isEmpty()) return
        val boxes = runCatching {
            doc.areaBoxes(obj, state, t, mapOf<String, Float>("select" to 0f, "disable" to 0f))
        }.getOrNull() ?: return
        // 一次性把（对象,状态）的 txt 框全打出来：核对 txt0N 的编号与画面位置是否一致
        // （SAVE 与 LOAD 的 motioninfo 不一定同序，EX363 排查用）
        val tag = obj + "/" + state
        if (txtBoxLogged.add(tag)) {
            AppLog.i("Plamemo", "txtBoxes " + tag + " :: " + boxes.filter { it.area.contains("txt") }
                .joinToString(",") { it.area + "@" + f1(it.x) + "," + f1(it.y) + " " + f1(it.w) + "x" + f1(it.h) })
        }
        if (state == "hide" && hideTxtDbg++ < 4) {
            AppLog.i("Plamemo", "txtBox hide t=" + f1(t) + " n=" + boxes.size + " :: " +
                boxes.take(6).joinToString(",") { it.area + "@" + f1(it.x) + "," + f1(it.y) })
        }
        val c = 0xFF8B8B82.toInt()
        val cr = ((c shr 16) and 0xFF) / 255f
        val cg = ((c shr 8) and 0xFF) / 255f
        val cb = (c and 0xFF) / 255f
        val seen = HashSet<String>()
        for (b in boxes) {
            // **关键**：AreaBox 的 `label` 是"最近的 type=3 实例名"（thumbnail_01..06），
            // 层自己的名字在 `area` 里（txt01 / txt01_sub）——之前用 label 匹配当然一条都对不上（EX337 白画）。
            val isSub = b.area.endsWith("_sub")
            val base = b.area.removeSuffix("_sub")
            // 标签在数据里是 `txt01..06` / `txt01_sub`（也可能不补零）；同一块矩形只画一次。
            if (!Regex("txt0?[1-6]").containsMatchIn(base)) continue
            val rectKey = "" + b.x + "," + b.y + "," + b.w + "," + b.h + (if (isSub) "s" else "")
            if (!seen.add(rectKey)) continue
            val n = base.filter { it.isDigit() }.takeLast(1).toIntOrNull() ?: continue
            if (n < 1 || n > texts.size) continue
            val pair = texts[n - 1]
            val str = if (isSub) pair.second else pair.first
            if (str.isEmpty()) continue
            // 字体：数据里 title=16px、sub=12px，都走 **textfont16 图集**（用 24 的字码表会画成乱码）。
            // 子行 12px 没有对应的图集，先用 16 画（略大），后面要精确就做 12px 图集。
            // EX340（用户："日期大小不该比 pc 的大"）：12px 有**自己的图集** `textfont12`，
            // 不要拿 16px 图集缩 0.75（字形设计不同，看着偏大偏糊）。title 走 textfont16 原尺寸。
            val scale = 1f
            val size = if (isSub) 12f else 16f
            val tw = if (isSub) textWidthOf(fontCodes12, str) else textWidth16(str)
            // EX343（用户："看看源码"）：源码里文本默认就是 `align = 0, valign = 0`（左对齐 + 顶端对齐，
            // 见 `envplayer.nut:2544-2547 SELECT_TEXT_DEFAULT`；pm_saveload 的 text1..6 也没写别的）。
            // 我们之前是**水平居中** —— 所以"位置不对"。现在按数据框左上角左对齐 + 顶端对齐。
            // 注：txt 容器的 +100 偏移已经算进 `b.x` 里（266 舞台 px，正好在缩略图右侧）。
            val x = b.x * k + 2f
            val y = (b.y * k + dyOff) + if (isSub) 2f else 1f
            if (isSub) {
                drawTextRun(fontCodes12, "textfont12", str, x, y, cr, cg, cb, b.opa.coerceIn(0f, 1f), scale)
            } else {
                // EX378（用户："肯定能容纳第二行的，先做…能不能搞两个文字框，行距对齐 pc"）：
                // 标题按数据框宽（`txt0N` = 432×38 模型单位）**折成最多两行**：
                // 行距取 **16**（= 字号 1.0em，PC 文本节点默认行高），38 高正好放两行（16+16=32）。
                // 两行都还是画在同一个 `txt0N` 框里（等于把框当两个文字行用），日期行位置不动。
                val maxW = b.w * k
                val lines = wrapTwoLines(str, maxW) { s2 -> textWidth16(s2) }
                for ((li, ln) in lines.withIndex()) {
                    drawTextRun(fontCodes16, "textfont16", ln, x, y + li * TITLE_LINE_PITCH,
                        cr, cg, cb, b.opa.coerceIn(0f, 1f), scale)
                }
            }
        }
    }

    private var hideSlotDbg = 0

    private fun drawSaveSlots(doc: MotionDoc, obj: String, state: String, t: Float,
                              selFor: Map<String, Float>, k: Float, dyOff: Float) {
        flushSlotPending()
        // EX341（用户："面板收起时存档图片/文字没跟着收起"）：这里原来写死 `t=0`，
        // 于是 hide 播放时缩略图仍画在"静止位置"。必须用当前状态的时间。
        val boxes = doc.areaBoxes(obj, state, t, mapOf<String, Float>("select" to 0f, "disable" to 0f), selFor)
        var drawn = 0
        val sb = StringBuilder()
        // EX385：先收每格的**整格矩形**（area 432×128），给"选中格粉框呼吸"用
        val cellRects = HashMap<Int, MotionDoc.AreaBox>()
        for (b in boxes) {
            if (b.area != "area") continue
            val n2 = b.label.takeLastWhile { it.isDigit() }.toIntOrNull() ?: continue
            if (n2 >= 1) cellRects[n2 - 1] = b
        }
        for (b in boxes) {
            if (b.area != "thumbnail") continue          // 同一节还有 area(432×128) 等面积层
            val n = b.label.takeLastWhile { it.isDigit() }.toIntOrNull() ?: continue
            if (n < 1) continue
            sb.append(b.label).append('=').append(b.x).append(',').append(b.y)
                .append(' ').append(b.w).append('x').append(b.h).append(' ')
            val t = slotTex[n - 1] ?: continue
            val (tw, th) = slotDim[n - 1] ?: continue
            resetRot(); setBlend(0)
            drawQuad(t, tw.toFloat(), th.toFloat(), 0f, 0f, tw.toFloat(), th.toFloat(),
                b.x * k, b.y * k + dyOff, b.w * k, b.h * k, 1f, 1f, 1f, b.opa)
            drawn++
        }
        // EX386（用户："游戏内有粉框呼吸的动态效果，不用自己造"）：**删掉**上一版自造的粉框补间，
        // 选中态只靠数据里的 select=1（粉框贴图）本身。
        run {
            if (true) return@run
            val sel = slSel.entries.firstOrNull { it.value >= 0.5f && it.value < 1.5f }?.key ?: return@run
            val r2 = cellRects[sel] ?: return@run
            val t = (android.os.SystemClock.uptimeMillis() % 1400L) / 1400f
            val a = 0.18f + 0.30f * (0.5f + 0.5f * kotlin.math.cos(t * 6.2831855f))
            val x = r2.x * k; val y = r2.y * k + dyOff
            val w = r2.w * k; val h = r2.h * k
            val bw2 = 2.0f
            setBlend(0)
            drawSolid(x, y, w, bw2, 1f, 0.45f, 0.72f, a)
            drawSolid(x, y + h - bw2, w, bw2, 1f, 0.45f, 0.72f, a)
            drawSolid(x, y, bw2, h, 1f, 0.45f, 0.72f, a)
            drawSolid(x + w - bw2, y, bw2, h, 1f, 0.45f, 0.72f, a)
        }
        setBlend(0)
        // 低频摘要（每 60 个 GL 帧一行）：用 `frameCount` 而不是 `slotDbg` ——
        // `slotDbg` 只在 EXTRA 分支里自增，别处用它取模会变成"每帧都打"。
        if (frameCount % 60 == 0 || (state == "hide" && hideSlotDbg++ < 3)) {
            AppLog.i("Plamemo", "saveSlots " + obj + "/" + state + " areas=" + boxes.size +
                    " drawn=" + drawn + " rects=" + sb)
        }
    }

    private fun screenPage(name: String): Int {
        screenPageTex[name]?.let { return it }
        return try {
            val bmp = assets.open("webp/motion/" + screenMotion + ".psb.m/" + name + "-texture.webp")
                .use { BitmapFactory.decodeStream(it) } ?: return 0
            screenPageSize[name] = bmp.width to bmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            screenPageTex[name] = id[0]
            id[0]
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "screen page fail " + name + ": " + e)
            0
        }
    }

    // ===== EX493：BACKLOG（回想）—— 按 PC 源码重做（MyHistoryModeFunction，override.nut:475-1638）=====
    //
    // 用户 2026-11-20："你来做 backlog 面板，虽然之前做了，但数据大部分不对，你要翻找源码来做"。
    // 旧的实现是自造的（固定 90 行高 + 862×90 灰底 + 12 字截断 + 手算折行），整块按源码重排：
    //  · 面板：`pm_backlog/BACKLOG` 的 `show`(42f) → `normal`；`レイヤ1/backlogwin`(tex#0000) 是底板，
    //    `レイヤ1/レイヤ2`(type=7) 是列表**裁剪窗**（`--areas` 实测 29.1,73.8,913.8,420.5），
    //    `レイヤ1/slide` 是滚动条（`slide/slide` 的连续参数 `value` 0..1 ⇒ 帧 0..99）。
    //  · 12 行：数据里 `scroll00..11` 各挂一个 `textNN` 实例（src=bt_win, icon=bt）。容器的数据坐标
    //    全是 (0,0) —— **行距是运行时摆的**：`m_layout[num].setCoord(0, m_top[num])`
    //    （override.nut:1081 / 1098 / 1321-1322），所以这里必须自己算落点。
    //  · 行高（override.nut:1195）：`MSG_LINE_HEIGHT*lines + CURSOR_ADDHEIGHT` = **30*lines + 35**
    //    （1 行 = 65 = `MSG_HEIGHT_DEFAULT`）。旧版固定 90 是错的。
    //  · 行内容（`dispBuf`，override.nut:1067-1080）：`param = lines + (有名字?4:0) + (有语音?8:0)`、
    //    `select = (是不是当前行)`。两个都是**帧号**：`bt_win/select` 的 `select`(0..4) 选 off/on/over/out/press，
    //    其中 on 的 `Cursor` 再按 `param`(0..15) 选帧（帧里带着行高对应的游标形状、语音图标、名字底板）。
    //  · 文字（`genTextBtn`，override.nut:1565-1594）：字号 **20**、行高 **30**、
    //    `TEXT_DEFAULT_COLOR=0xFF646464` / 选中 `0xFFFFFFFF`；名字（`genNameBtn`）字号 **16**。
    //    文字框由数据给：`bt_win/select` 的 `レイヤ1/text`(684×80) 与 `レイヤ1/name`(185.6×24)。
    //  · 点一行（override.nut:647-662）：选中它 + `historyVoice()` 重播那一句；**PC 没有"跳回那一句"**。
    //  · 行**没有背景条**：`bt_win/off` 的 `win`(tex#0005) 帧上 `opa=0`（旧版那条灰带是自造的）。

    /** 一行回想：PC 的 `m_msgbuf`（名字 / 正文 / 这一句的语音名，空串 = 没语音） */
    private class BlRow(val name: String, val text: String, val voiceName: String,
                        val lines: Int, val h: Float) {
        val voice: Boolean get() = voiceName.isNotEmpty()
    }
    /** 行高常量（override.nut:483-486） */
    private val BL_LINE_H = 30f
    private val BL_ROW_PAD = 35f
    private val BL_FONT = 20f                  // MSG_FONT_SIZE
    private val BL_NAME_FONT = 16f             // genNameBtn 的 fontSize
    // EX677 E：去掉 3 行截断（PC 行高按实际行数动态增长：height=30*lines+35，不截断不加省略号）
    /** EX677 E：行顶前缀和（下标 0=最新，与 backlogRows2 同序；不含滚动量）。全部行 O(n) 预计算一次，
     *  blRowTop(i) = blTops[i] + backlogScroll → O(1)；旧实现每帧每行现累加 O(n²)。 */
    @Volatile private var blTops: FloatArray = FloatArray(0)
    /** 全部行高之和（= 旧实现 sumOf{h}，滚动上限/滑条用；O(1)） */
    @Volatile private var blTotalH = 0f
    /** 最大行块高（可见窗口二分后保守裁剪用） */
    @Volatile private var blMaxBlockH = BL_LINE_H
    /** 行实例在"容器 top=0"时的原点（舞台 px）：レイヤ1(-2,0) + textNN(9,-112) + 舞台中心(480,272) */
    private val BL_ROW0_X = 487f
    private val BL_ROW0_Y = 160f
    /** 文字框/名字框相对行实例原点（由 `areaBoxes("bt_win","select")` 现算，见 [blRelBoxes]） */
    private var blTextRel: FloatArray? = null
    private var blNameRel: FloatArray? = null

    /** 面板打开时刻（uptime ms）；0 = 没开 */
    @Volatile private var backlogT0 = 0L
    /** 向上滚了多长（舞台 px；PC 的 `m_top` 累加） */
    @Volatile private var backlogScroll = 0f
    /** 选中的行（0 = 最新一句；对应 PC 的 `m_msgcursor`） */
    @Volatile private var backlogSel = 0
    @Volatile private var backlogRows2: List<BlRow> = emptyList()
    /** EX495：拖动中（拖动时**不画**选中条；用户："拖动时选中条不消失"） */
    @Volatile private var backlogDragging = false
    /** EX495：松手后的惯性速度（舞台 px / 帧），>0 表示正在惯性滚动 */
    @Volatile private var backlogVel = 0f
    @Volatile private var backlogFlicking = false
    /** EX497：正在拖滑条（此时不画选中条） */
    @Volatile private var backlogSliderDragging = false
    /** EX503：选中行先盖一层同色实心块（`--ei blcover 0` 关，A/B 用） */
    @Volatile var blCoverOn = false
    /** EX516：CONFIG 的 hide 是否应用数据的裁剪窗（`--ei cfghideclip 0` 关） */
    @Volatile var cfghideClipOn = true
    /** EX499：这次回想是从系统菜单进来的（关闭后要把菜单重新拉起来） */
    private var blogFromMenu = false
    /** EX500（用户：「backlog 关闭后，对话框在 config 重绘前画了出来」）：
     *  收回面板→系统菜单重新揭幕这段里**不画对话框**，避免菜单出现前闪一下对话窗口。 */
    @Volatile private var suppressMsgWin = false
    private var suppressMsgUntil = 0L
    /** EX499：面板在 normal 状态下的 backlogwin.cx（行随面板滑入用） */
    private var blPanelBaseX = Float.NaN
    /** EX499：这一帧面板的横向滑入位移（show/hide 状态） */
    private var blPanelDx = 0f
    /** EX497：正在拖滑条（此时不画选中条） */
    /** EX495：选中行的「播放」按钮矩形（舞台 px，左上角+宽高）；空 = 这一行没有语音按钮 */
    @Volatile private var backlogVoiceBtn = FloatArray(0)
    fun backlogOpen(): Boolean = screenMotion == "pm_backlog" && backlogT0 > 0L && !backlogClosing
    fun backlogClosingNow(): Boolean = backlogClosing

    /**
     * 打开回想。`rows` = (名字, 正文, 语音名)；语音名空串 = 这一句没有语音（PC `historyGetVoice`）。
     *
     * PC 的初始状态（override.nut:1101-1110 `historyStart`）：选中**最新一句**、列表贴底、滚动 0。
     */
    fun openBacklog(rows: List<Triple<String, String, String>>, fromMenu: Boolean = false) {
        blogFromMenu = fromMenu
        // EX544（用户：「backlog 打开时，是以模糊化的舞台为背景」）：源码取证（work/_bl_bg_report.md）——
        // 回想面板**自己不抓屏**：它下面那张糊底是**系统菜单**的底板（priority 21，opacity 255）——
        // 菜单换片成回想时不走 onClose，糊底就留在屏上。直接按回想键进来则**没有**糊底（原生舞台）。
        // 所以：从菜单进 ⇒ 铺菜单那张 `menuSnapTex`（不淡入，它早就是满的）；非菜单 ⇒ 照旧画实时舞台。
        // EX551（用户：「backlog 的背景应该就是系统菜单模糊后的背景，直接用就行了」）：
        // 不再区分入口 —— 一律铺菜单那张糊底（`menuSnapTex`）；没有就现抓一张同口径的。
        panelOverAdv = false
        if (fromMenu) hideSysMenuNow()
        if (menuSnapTex == 0) { blSnapPending = true; blSnapFade = 1f }
        val doc = motion("pm_backlog")
        if (doc != null) blRelBoxes(doc)
        // 调用方给的是"旧 → 新"（MainActivity 的 history 是 append 出来的）；
        // PC 的 `m_historynum` 0 = 最旧、`historyDispMax` = 最新，且最新那句**贴底**
        // （`addMsgBuf(historyDispMax, "bottom", …, BUF_HEIGHT)`，override.nut:1340）。
        // 这里把顺序倒过来存：下标 0 = 最新。
        val tl0 = android.os.SystemClock.uptimeMillis()
        val list = ArrayList<BlRow>(rows.size)
        for ((nm, tx, vo) in rows.asReversed()) {
            val wrapped = blWrap(tx.replace("\n", " "))
            val lines = wrapped.size.coerceAtLeast(1)
            list.add(BlRow(nm, wrapped.joinToString("\n"), vo, lines, BL_LINE_H * lines + BL_ROW_PAD))
        }
        backlogRows2 = list
        blLayout()
        AppLog.i("Plamemo", "backlog layout: rows=" + list.size + " ms=" + (android.os.SystemClock.uptimeMillis() - tl0) +
            " totalH=" + f1(blTotalH) + " maxLines=" + (list.maxOfOrNull { it.lines } ?: 0))
        backlogSel = -1
        backlogScroll = 0f
        // EX563（用户：「打开 backlog 时一瞬间是容器已经到位，然后消失再播入场」）：
        // 入场动画靠实例时钟；上一次开/关留下的实例 edad 会被沿用 ⇒ 第一帧直接落在末帧（容器在终点）。
        // 开之前把这些实例时钟重置，第一帧一定是 t=0。
        runCatching {
            motion("pm_backlog")?.let { d ->
                d.resetInstancesUnder("BACKLOG")
                d.resetInstancesUnder("backlog")
                d.resetInstancesUnder("bt_win")
                d.resetInstancesUnder("win")
            }
        }
        backlogT0 = android.os.SystemClock.uptimeMillis()
        setScreen("pm_backlog", "show")
    }

    /** 文字框 / 名字框相对行实例原点的偏移（数据：`bt_win/select` 的 `レイヤ1/text`、`レイヤ1/name`） */
    private fun blRelBoxes(doc: MotionDoc) {
        if (blTextRel != null && blNameRel != null) return
        val bs = runCatching { doc.areaBoxes("bt_win", "select", 0f) }.getOrNull() ?: return
        for (b in bs) when (b.area) {
            "text" -> blTextRel = floatArrayOf(b.x - doc.w / 2f, b.y - doc.h / 2f, b.w, b.h)
            "name" -> blNameRel = floatArrayOf(b.x - doc.w / 2f, b.y - doc.h / 2f, b.w, b.h)
        }
        AppLog.i("Plamemo", "backlog boxes :: text=" + (blTextRel?.joinToString(",") ?: "?") +
            " name=" + (blNameRel?.joinToString(",") ?: "?"))
    }

    /**
     * 按**字符贪心**折行（PC 用引擎的文字渲染器折行，我们只有字距表 ⇒ 用同一张 20px 行进宽度）。
     * EX677 E：**不截断**（PC 行高按实际行数增长）；宽度用**逐字符前缀和**（旧实现每试一个切点重算整段
     * 宽度 = O(n²)，50 场景≈900 行打开会卡）。返回全部行；行高 = 30*lines+35 由调用方算。
     */
    private fun blWrap(s: String): List<String> {
        val maxW = (blTextRel?.get(2) ?: 684f) - 8f
        val sc = BL_FONT / 24f
        val n = s.length
        // 逐 codepoint 宽度前缀和（代理对占两个下标）；O(n)
        val pref = FloatArray(n + 1)
        var i = 0
        while (i < n) {
            val cp = s.codePointAt(i)
            val cnt = Character.charCount(cp)
            val cw = textWidth(fontCodes, String(Character.toChars(cp))) * sc
            pref[i + 1] = pref[i] + cw
            if (cnt == 2 && i + 2 <= n) pref[i + 2] = pref[i + 1]
            i += cnt
        }
        if (screenPanelDbg) AppLog.i("Plamemo", "blwrap len=" + n + " w=" + f1(pref[n]) + " max=" + f1(maxW))
        if (pref[n] <= maxW) return listOf(s)
        val out = ArrayList<String>(4)
        var start = 0
        while (start < n) {
            var end = start
            var j = start
            while (j < n) {
                val cp = s.codePointAt(j)
                val nxt = j + Character.charCount(cp)
                if (nxt <= n && pref[nxt] - pref[start] <= maxW) { end = nxt; j = nxt } else break
            }
            if (end <= start) end = (start + Character.charCount(s.codePointAt(start))).coerceAtMost(n)
            out.add(s.substring(start, end))
            start = end
        }
        if (out.isEmpty()) out.add(s)
        return out
    }

    /** EX677 E：预计算行顶前缀和（下标 0=最新；top[i]=top[i-1]-h[i]；贴底锚点同旧 blRowTop） */
    private fun blLayout() {
        val rows = backlogRows2
        val n = rows.size
        val tops = FloatArray(n)
        if (n > 0) {
            val win = blWinRect()
            val winBot = win[1] + win[3]
            tops[0] = winBot - 24f - BL_LINE_H * rows[0].lines
            var total = rows[0].h
            var maxBlock = BL_LINE_H * rows[0].lines
            for (k in 1 until n) {
                tops[k] = tops[k - 1] - rows[k].h
                total += rows[k].h
                val bh = BL_LINE_H * rows[k].lines
                if (bh > maxBlock) maxBlock = bh
            }
            blTotalH = total
            blMaxBlockH = maxBlock
        } else {
            blTotalH = 0f
            blMaxBlockH = BL_LINE_H
        }
        blTops = tops
    }

    /**
     * 第 i 行（0 = 最新）**第一行文字的顶部**（舞台 px）。
     *
     * 口径同 PC：行高 `30*lines+35` 从列表窗**底部**往上累加（`addMsgBuf(…, "bottom", …, BUF_HEIGHT)`
     * + `m_top`，override.nut:1190-1236），再整体减去滚动量。EX677 E：改成查前缀和 O(1)。
     */
    private fun blRowTop(i: Int): Float {
        val tops = blTops
        if (i < 0 || i >= tops.size) return 0f
        return tops[i] + backlogScroll
    }

    /**
     * EX495（用户："选中条在移出 backlog 面板时覆盖在面板和黑屏上面，要改为被面板遮住"）：
     * 列表的**可见区域** = 数据掩膜窗（レイヤ2）× 面板底板（`backlogwin`）的内框。
     *
     * 为什么不能只用掩膜窗：掩膜窗是 913.8×420.5，而底板是 915×476 且四周有圆角/白边，
     * 两者求交后才是"面板里面"；以前只裁掩膜窗，行画到 y≈494 时还压在面板下缘的黑底上。
     */
    private fun blClipRect(): FloatArray {
        val win = blWinRect()
        val doc = motion("pm_backlog") ?: return win
        val bw = runCatching { doc.parts("BACKLOG", "normal", 0f, emptyMap(), emptyMap()) }
            .getOrNull()?.firstOrNull { it.label == "backlogwin" } ?: return win
        val ic = doc.icon(bw.tex, bw.icon) ?: return win
        val left = bw.cx - ic.ox * bw.sx + 6f
        val topRect = bw.cy - ic.oy * bw.sy + 6f
        val right = left + ic.w * bw.sx - 12f
        val bottom = topRect + ic.h * bw.sy - 8f
        // EX496（用户："选中条需要被面板裁，现在盖住面板上面"）：在掩膜窗基础上再**往里收** ——
        // 上面躲开面板头部（BACKLOG 那一条）、下面躲开圆角底边，左右各留 10px。
        // EX528（用户：「backlog 选中条左侧被裁剪」）：这里原来 +10，胶囊数据起点是 x=56，
        // 左缘被裁掉约 10 舞台 px。改成 -2（仍在面板内框里，只是把胶囊让出来）。
        val l = maxOf(win[0], left) - 2f
        val t = maxOf(win[1], topRect) + 22f
        val r = minOf(win[0] + win[2], right) - 8f
        val b = minOf(win[1] + win[3], bottom) - 10f
        return floatArrayOf(l, t, (r - l).coerceAtLeast(1f), (b - t).coerceAtLeast(1f))
    }

    /** 列表裁剪窗（数据 `レイヤ1/レイヤ2`，type=7，1 单位 = 32px） */
    /**
     * 列表窗矩形（舞台 px）。`maskRect` 对 BACKLOG/normal **可能返回 null**（它的 type=7 挂在实例里），
     * 所以这里**永远返回兜底值** —— 以前返回 null，凡是 `?: return` 的地方（滑条命中、选中跟随）全失效：
     * 表现就是"滑条拖不动、选中条永远停在第 0 行"。兜底值来自 `--areas` 实测：29.1,73.8,913.8,420.5。
     */
    private fun blWinRect(): FloatArray =
        runCatching { motion("pm_backlog")?.let { it.maskRect("BACKLOG", "normal", 0f) } }.getOrNull()
            ?: floatArrayOf(29f, 74f, 914f, 420f)

    /** EX455（用户："backlog 的关闭效果没做，类似 save 面板"）：先播 BACKLOG/hide，播完才清屏 */
    @Volatile private var backlogClosing = false
    @Volatile private var backlogCloseT0 = 0L

    fun closeBacklog() {
        if (screenMotion != "pm_backlog" || backlogClosing) return
        // EX550：先写时间、再置 flag（GL 线程看到 closing=true 时 t0 必须已就绪）
        backlogCloseT0 = android.os.SystemClock.uptimeMillis()
        backlogClosing = true
        // EX538（③ 取证）：关面板这一刻的舞台内容 —— 与 f=644–658 的 chars 抖动对照
        AppLog.i("Plamemo", "backlog close start chars=" + chars.size + " bg=" + bgFiles.size)
    }

    private fun finishBacklogClose() {
        // EX499（用户："backlog 收回后，系统面板重新从左上角绘制"）：
        // 面板收完再把系统菜单拉起来（`SystemMenu/on` 就是左上角揭幕那 38 帧）。
        if (blogFromMenu) {
            blogFromMenu = false
            // EX517：菜单本来就在下面 ⇒ 直接以 normal 显示，不重播 SystemMenu/on（否则看着像“又弹一下”）
            revealSysMenuNow()
            // EX500：收回期间把对话框关掉，等系统菜单揭幕（SystemMenu/on 38 帧）播完再放出来
            suppressMsgWin = true
            suppressMsgUntil = android.os.SystemClock.uptimeMillis() + 700L
            openSysMenu(refreshBackdrop = false)
        }
        panelOverAdv = false
        backlogClosing = false
        backlogCloseT0 = 0L
        backlogT0 = 0L
        clearScreen()
        AppLog.i("Plamemo", "backlog close done chars=" + chars.size + " bg=" + bgFiles.size)
    }

    /**
     * EX453（用户："打开 backlog 后，需要点击弹出面板之外的区域返回，像 save 面板的处理方式"）：
     * 判断舞台点是否落在面板**外面**（面板 = `backlogwin/0000` 的矩形）。
     */
    fun backlogHitOutside(sx: Float, sy: Float): Boolean {
        val doc = motion("pm_backlog") ?: return false
        val parts = runCatching { doc.parts("BACKLOG", "normal", 0f, emptyMap(), emptyMap()) }.getOrNull() ?: return false
        val bw = parts.firstOrNull { it.label == "backlogwin" } ?: return false
        val ic = doc.icon(bw.tex, bw.icon) ?: return false
        val left = bw.cx - ic.ox * bw.sx
        val top = bw.cy - ic.oy * bw.sy
        val right = left + ic.w * bw.sx
        val bottom = top + ic.h * bw.sy
        return sx < left || sx > right || sy < top || sy > bottom
    }

    /** 滚动（舞台 px；PC 直接把手指位移喂给 `m_top`，见 `getScroll`/override.nut:730-788） */
    fun backlogScrollBy(px: Float) {
        if (backlogRows2.isEmpty()) return
        // 入参 px = **手指向下为正**（MainActivity 传 pd[1]-backlogTouchY）；列表跟着手指走。
        val win = blWinRect()
        // 可滚范围 = 全部行高 − 窗口高（贴底时不能再往上、贴顶时不能再往下）；EX677 E：blTotalH 预计算 O(1)
        val maxScroll = (blTotalH - win[3]).coerceAtLeast(0f)
        // 手指向下（px>0）= 列表跟着往下、露出更早的行；向上拖回最新（钳到 0）。
        backlogScroll = (backlogScroll + px).coerceIn(0f, maxScroll)
    }

    /** 滑条命中区（数据 `slide/slide/bar`：x 934 附近、y 80..488；给 12px 宽的手感余量） */
    fun backlogSliderHit(sx: Float, sy: Float): Boolean {
        val win = blWinRect()
        if (sy < win[1] || sy > win[1] + win[3]) return false
        return sx >= win[0] + win[2] - 40f && sx <= win[0] + win[2] + 20f
    }

    /**
     * 拖滑条（PC `setHistoryPosition(value)` → `setSliderJump`，override.nut:1298-1309 / 1365-1510）：
     * 位置比例 → 行下标（0 = 最老、1 = 最新），选中它并把它**居中**；其余行按行高往上/下重新叠。
     */
    fun backlogSliderTo(sy: Float) {
        val win = blWinRect()
        if (backlogRows2.isEmpty()) return
        // 滑条位置 → 滚动量（0 = 最老、1 = 最新，与 PC 的 pos 同口径）
        val frac = ((sy - win[1]) / win[3]).coerceIn(0f, 1f)
        backlogScroll = (1f - frac) * blMaxScroll()
        // 视角动完，选中跟着窗中心那一行（PC `updateBuf` 的 pagejump 分支）
    }

    /** 可滚上限 = 全部行高 − 窗高（EX677 E：blTotalH 预计算 O(1)） */
    private fun blMaxScroll(): Float {
        if (backlogRows2.isEmpty()) return 0f
        val win = blWinRect()
        return (blTotalH - win[3]).coerceAtLeast(0f)
    }

    /** EX677 E：可见行区间 [lo..hi]（0=最新；top 随 i 递减）。只画可见窗口用；全不可见→lo>hi */
    private fun blVisibleRange(win: FloatArray): IntArray {
        val n = backlogRows2.size
        if (n == 0) return intArrayOf(0, -1)
        val tops = blTops
        val winTop = win[1]; val winBot = win[1] + win[3]
        // lo = 最小 i 使 tops[i]+scroll <= winBot+40（更小的 i 在窗下方，不画）
        var lo = 0; var hi = n - 1; var ansLo = n
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (tops[mid] + backlogScroll <= winBot + 40f) { ansLo = mid; hi = mid - 1 } else lo = mid + 1
        }
        // hiIdx = 最大 i 使 tops[i]+scroll+blockH 还 >= winTop-40（用最大行块高保守；精确判断在绘制循环里）
        lo = ansLo; hi = n - 1; var ansHi = ansLo - 1
        val limit = winTop - 40f - blMaxBlockH
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (tops[mid] + backlogScroll >= limit) { ansHi = mid; lo = mid + 1 } else hi = mid - 1
        }
        return intArrayOf(ansLo.coerceAtMost(n), ansHi.coerceAtMost(n - 1))
    }

    /** 滑条值：1 = 贴底（最新）、0 = 顶（最老） */
    private fun blSliderValue(): Float {
        val max = blMaxScroll()
        if (max <= 0.01f) return 1f
        return (1f - (backlogScroll / max)).coerceIn(0f, 1f)
    }

    /** 窗中心那一行（滚到哪就选哪，PC 的 m_linecursor = BUF_HEIGHT/2） */
    private fun blRowAtWindowCenter(): Int {
        val win = blWinRect()
        val mid = win[1] + win[3] / 2f
        // EX677 E：只看可见区间（blRowTop 已 O(1)；最多 ~12 行），不再全表扫
        val rg = blVisibleRange(win)
        var best = rg[0].coerceIn(0, (backlogRows2.size - 1).coerceAtLeast(0)); var bestD = Float.MAX_VALUE
        for (i in rg[0]..rg[1]) {
            if (i !in backlogRows2.indices) continue
            val c = blRowTop(i) + backlogRows2[i].lines * BL_LINE_H / 2f
            val d = kotlin.math.abs(c - mid)
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** 只看布局、不含滚动的行顶（滑条跳转要用；EX677 E：前缀和 O(1)） */
    private fun blRowTopNoScroll(i: Int): Float = if (i in blTops.indices) blTops[i] else 0f

    /**
     * 点列表里的一行（PC `chkInput` 的释放分支，override.nut:647-662）：
     * 落在窗内 ⇒ 选中该行 + 播那一句的语音；**PC 不跳回那一句**。
     * 返回被点的行（0 = 最新）；-1 = 没点到行。
     */
    /** EX505：面板打开后 <N 帧内的触摸一律无视（点 BACKLOG 的那一次手势会拖出 MOVE） */
    fun backlogInputLocked(): Boolean = backlogT0 > 0L && framesSince(backlogT0) < 8f

    fun backlogTapAt(sx: Float, sy: Float): Int {
        // 打开面板的那一次松手（同一个手势）不要当成"点行"：面板刚开 <6 帧时忽略。
        if (framesSince(backlogT0) < 6f) return -1
        // 注意：`maskRect` 对 BACKLOG/normal 可能返回 null（它的 type=7 在**实例里**，不在顶层）；
        // 那就用数据实测的窗矩形兜底，别直接 return -1（否则"点哪都没反应"）。
        val win = blWinRect()
        if (sx < win[0] || sx > win[0] + win[2] || sy < win[1] || sy > win[1] + win[3]) return -1
        // 行带 = 行中心 ± 行高/2（PC 的命中就是 [m_top, m_bottom]，高度 30*lines+35）；EX677 E：只查可见区间
        val rg = blVisibleRange(win)
        for (i in rg[0]..rg[1]) {
            if (i !in backlogRows2.indices) continue
            val c = blRowTop(i)
            val half = backlogRows2[i].h / 2f
            if (sy >= c - half && sy <= c + half) { backlogSel = i; return i }
        }
        return -1
    }

    /** 第 i 行的语音名（空 = 没语音；PC `historyGetVoice`） */
    fun backlogVoiceAt(i: Int): String = if (i in backlogRows2.indices) backlogRows2[i].voiceName else ""
    fun backlogSelIndex(): Int = backlogSel

    /** 面板本体：BACKLOG 的 show→normal + 我们自己的文本行（PC 的行是运行时生成的，见 override.nut:1144-1300） */
    /**
     * EX544：回想面板的底 = **系统菜单那张模糊底板**（不是我们自己的糊）。
     * PC：`backlogwin` 915×476 不透明白窗把中间全盖住，只有四周 45/22/46px 的边带露糊底；
     * 所以这里只要把 `menuSnapTex` 满不透明铺满整屏即可，视觉上只剩边带。
     * 非菜单路径（直接按回想键）PC 是原生舞台 ⇒ 这里什么都不画（由 `panelOverAdv` 画实时舞台）。
     */
    private fun drawBacklogBg() {
        // EX551：不分入口，永远用菜单糊底（用户要求）；没有就**当场抓一张**（下一帧起可用）
        if (menuSnapTex == 0 && blSnapTex == 0 && !blSnapPending) { blSnapPending = true; blSnapFade = 1f }
        val tex = if (menuSnapTex != 0) menuSnapTex else blSnapTex
        resetRot(); setBlend(0)
        if (tex != 0) {
            drawQuad(tex, 960f, 544f, 0f, 0f, 960f, 544f, 0f, 0f, 960f, 544f,
                1f, 1f, 1f, 1f, nearest = false)
        } else {
            drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, 1f)
        }
    }

    private fun drawBacklog(mdoc: MotionDoc?) {
        val doc = mdoc ?: motion("pm_backlog") ?: return
        if (!doc.hasObject("BACKLOG")) return
        val now = android.os.SystemClock.uptimeMillis()
        drawBacklogBg()
        // EX455：关闭时先播 hide（与 SAVE 面板同一条收尾思路）
        if (backlogClosing) {
            val hideLen = doc.stateLastTime("BACKLOG", "hide").let { if (it > 0f) it else 16f }
            val cel = framesSince(backlogCloseT0)
            if (cel >= hideLen) { finishBacklogClose(); return }
            val hp = doc.parts("BACKLOG", "hide", cel, emptyMap(), emptyMap())
            blPanelDx = blPanelDxOf(doc, hp)
            resetRot(); setBlend(0)
            drawMotionParts("pm_backlog", hp, 1f, 0f, 1f)
            // EX504（用户："backlog 关闭时字直接消失了，没有随着面板一起收回"）：
            // 关闭这一段以前直接 return，行不画 ⇒ 面板滑走、字瞬间消失。现在同样画行（吃 blPanelDx）。
            drawBacklogRows(doc, hp)
            return
        }
        blTickFlick()
        // EX563：t 必须落在 [0, showLen]（时钟异常时也不能"先画到终点再回来"）
        val el = (if (backlogT0 > 0L) framesSince(backlogT0) else 0f).coerceIn(0f, 600f)
        val showLen = doc.stateLastTime("BACKLOG", "show").let { if (it > 0f) it else 16f }
        val st = if (el < showLen) "show" else "normal"
        val t = if (st == "show") el else 0f
        resetRot(); setBlend(0)
        // EX499：**不铺黑底** —— 背景由 onDrawFrame 的 ADV 分支画（panelOverAdv）
        // EX493：滚动条滑块位置由脚本给 —— PC `setSliderPos()`（override.nut:955-975）：
        //   `pos = m_historynum[m_msgcursor] / historyDispMax`（0 = 最老、1 = 最新），喂给 `slide` 的 `value`；
        //   `slide/slide` 的 `value` 是**连续参数**（0..1、division 99）⇒ 帧 = value*99，滑块 y 从 -177 到 +177。
        val totalRows = backlogRows2.size
        // 滑条位置 = **视角位置**（用户 2026-11-23："滑条不该跟着 backlog 视角在哪走吗"）：
        // PC 的 `pos = m_historynum[m_msgcursor]/historyDispMax` 之所以等价，是因为它滚动后
        // `updateBuf` 会把 `m_msgcursor` 更新成**窗中心那一行**（override.nut:831-849）——
        // 也就是 PC 的"选中"始终跟着视角。这里直接用滚动量算，语义更直：
        //   scroll=0（贴底、最新）⇒ 1.0；滚到最上面 ⇒ 0.0。
        val sliderPos = if (totalRows <= 1) 1f else blSliderValue()
        val parts = doc.partsWithVars("BACKLOG", st, t, emptyMap(), emptyMap(), emptyMap(), t,
            "", emptyMap(), mapOf("slide" to mapOf("value" to sliderPos)))
        if (screenPanelDbg) AppLog.i("Plamemo", "backlog parts=" + parts.size + " :: " +
            parts.joinToString(",") { it.label + "/" + it.icon + "@" + f1(it.cx) + "," + f1(it.cy) })
        drawMotionParts("pm_backlog", parts, 1f, 0f, 1f)
        blPanelDx = blPanelDxOf(doc, parts)
        drawBacklogRows(doc, parts)
    }

    /**
     * 画行（EX493 重做）。每行三件事，全部按源码：
     *  ① 行实例：`bt_win` 的 `select` 状态，`select` = 0/1（off/on 帧），`param` = lines+4*名字+8*语音
     *     （`dispBuf`，override.nut:1067-1080）——帧里自带该行高对应的游标形状、语音图标、名字底板；
     *  ② 正文：**20px、行高 30**、颜色 `0xFF646464`，选中 `0xFFFFFFFF`（override.nut:483-494、1582）；
     *  ③ 名字：**16px**（`genNameBtn`），画在数据给的 `レイヤ1/name` 框里。
     * 整个列表按 PC 的对象裁剪（`setObjectClip(LOG_OFFSET_X, LOG_OFFSET_Y, LOG_W, LOG_H)`，
     * override.nut:571）裁在列表窗内。
     */
    /** EX499（用户：「backlog 弹出时，语句没有跟随 backlog 一起弹出」）：面板 show/hide 是**横向滑入/滑出**
     *  （`BACKLOG/show` 的 coord 从 920 → 0），行是我们自己画的，必须跟着同一个位移走。
     *  基准 = normal 状态下 `backlogwin` 的 cx（第一次采样时缓存）。 */
    private fun blPanelDxOf(doc: MotionDoc, parts: List<MotionDoc.Part>): Float {
        val cur = parts.firstOrNull { it.label == "backlogwin" }?.cx ?: return 0f
        if (blPanelBaseX.isNaN()) {
            val n = runCatching { doc.parts("BACKLOG", "normal", 0f, emptyMap(), emptyMap()) }.getOrNull()
            blPanelBaseX = n?.firstOrNull { it.label == "backlogwin" }?.cx ?: cur
        }
        return cur - blPanelBaseX
    }

    private fun drawBacklogRows(doc: MotionDoc, parts: List<MotionDoc.Part>) {
        if (backlogRows2.isEmpty()) return
        blRelBoxes(doc)
        val rel = blTextRel ?: floatArrayOf(-273f, -40f, 684f, 80f)
        val nrel = blNameRel ?: floatArrayOf(-408.8f, -64f, 185.6f, 24f)
        val win = blWinRect()
        // EX495：行的裁剪用**面板内框**（掩膜窗 ∩ 底板），否则行/选中条会压到面板下缘的黑底上。
        val clipBase = blClipRect()
        val clip = floatArrayOf(clipBase[0] + blPanelDx, clipBase[1], clipBase[2], clipBase[3])
        // 部件是**单独采样** \`bt_win\` 得到的 ⇒ 原点在舞台中心 (480,272)。
        // 行的锚点取**蓝胶囊中心**：\`cursor3\` 的 coord 是 (0,-45)（数据），高度 28/58/86 = 1/2/3 行
        // （tex 0002/0003/0004）⇒ 行的视觉中心 = 控件局部 y=-45；单独采样时它在 272-45=227。
        val baseCenterY = 272f - 45f
        val dxFix = BL_ROW0_X - 480f + blPanelDx     // EX499：跟着面板横向滑入/滑出
        val textX = BL_ROW0_X + rel[0] + blPanelDx     // = 214（数据框左缘）+ 面板滑入位移
        val nameX = BL_ROW0_X + nrel[0] + blPanelDx
        val sc = BL_FONT / 24f
        val winBot = win[1] + win[3]
        // EX496（用户 2026-11-21：「滑动时选中条也要保持不消失」）：拖动/惯性期间**照常画**选中条。
        // EX495 那版把高亮藏了 —— 方向相反，撤回。
        // EX497：拖**滑条**时藏选中条；拖动列表时照常显示（上一轮的要求）
        val hideSel = backlogSliderDragging
        val cr = 100f / 255f; val cg = 100f / 255f; val cb = 100f / 255f
        backlogVoiceBtn = FloatArray(0)
        // 先画最老的一行（下标大），最新的压在上面（PC 也是从 m_buftop 往 m_bufend 画）
        // EX677 E：只画可见窗口（行顶前缀和 + 二分 → O(log n + 可见行数)）；旧实现每帧对全部行算 blRowTop = O(n²)
        val rg = blVisibleRange(win)
        for (i in rg[1] downTo rg[0]) {
            if (i !in backlogRows2.indices) continue
            val row = backlogRows2[i]
            val top = blRowTop(i)
            val blockH = row.lines * BL_LINE_H
            if (top > winBot + 40f || top + blockH < win[1] - 40f) continue
            val isSel = i == backlogSel && !hideSel
            val k = row.lines +
                (if (row.name.isNotEmpty()) 4 else 0) +
                (if (row.voice) 8 else 0)
            val params = mapOf("select" to (if (isSel) 1f else 0f), "param" to k.toFloat())
            val rp = runCatching {
                doc.partsWithVars("bt_win", "select", 0f, params)
            }.getOrNull()
            // EX503（用户：「杂色依旧不对，回退，看看直接盖在上面可以消除杂色吗」）：
            // 不再改贴图；选中行先在胶囊矩形上**盖一层不透明实心块**（颜色取胶囊贴图中心色），
            // 把半透明底 + 背景透出来的那种杂色压平，再把行部件画上去。
            if (isSel && blCoverOn) {
                val capTop = top + 1f
                val capH = 28f * row.lines
                applyClip(clip, 1f, 0f)
                resetRot(); setBlend(0)
                drawSolid(56f + blPanelDx, capTop, 862f, capH, 81f / 255f, 175f / 255f, 242f / 255f, 1f)
                applyClip(null, 1f, 0f)
            }
            if (!rp.isNullOrEmpty()) {
                // 行部件自己也吃内框裁剪（drawMotionParts 会按 p.clip 上 scissor）
                for (p in rp) {
                    if (p.clip == null) p.clip = clip
                    p.cx += dxFix
                    // EX500（用户：「包含人名的选中框中人名下面蓝色部分有杂色」）：
                    // 名字底板（tex#0007，225×34）和蓝胶囊（0002/0003/0004）**都是半透明**，两层叠在
                    // 一起时 alpha 复合出来的蓝和胶囊本体不一样 —— 就是那块「杂色」。PC 的底板是压在
                    // 胶囊上面的实心块，所以这里把底板的 opa 钉成 1.0。
                    if (p.label.contains("下敷き")) p.opa = 1f
                }
                // EX511（用户：「包含人名的选中框中人名下面蓝色部分有杂色」）—— **实测到根因**：
                // 名字底板 0007（225×34）的最后 3 行不是纯蓝，而是更暗的边：
                //   row31 (101,169,223) / row32 (105,168,217) / row33 (110,167,211)，
                // 而胶囊本体是 (81,175,242)。底板压在胶囊**之上**时，名字下面那条暗带就是「杂色」。
                // 数据里底板属于 `Name` 层、胶囊属于 `cursor3`，PC 是**底板先画、胶囊后画**（胶囊把暗边盖掉）。
                // 所以这里按「底板优先」重排，而不是再动贴图/再盖实心块。
                val rpOrdered = rp.sortedBy { if (it.label.contains("下敷き") || it.label.contains("Name")) 0 else 1 }
                drawMotionParts("pm_backlog", rpOrdered, 1f, 0f, 1f, top - baseCenterY)
            }
            // 文字（scissor 被上一条 drawMotionParts 关掉了，重开）
            applyClip(clip, 1f, 0f)
            resetRot(); setBlend(0)
            val c = if (isSel) 1f else cr
            val cg2 = if (isSel) 1f else cg
            val cb2 = if (isSel) 1f else cb
            // 名字框（数据 -64..-40）⇒ 相对胶囊顶 -19..+5；16px 字画在框内偏上
            if (row.name.isNotEmpty()) {
                drawTextRun(fontCodes16, "textfont16", row.name, nameX, top - 15f, c, cg2, cb2, 1f, 1f)
            }
            // 正文：文字框顶 = 胶囊顶 +5（数据里 text 框 -40、cursor3 顶 -45），行距 30、字号 20
            val rowsText = row.text.split("\n")
            val textTop0 = top + 5f
            for (li in rowsText.indices) {
                if (li >= row.lines) break
                drawTextRun(fontCodes, "textfont24", rowsText[li], textX, textTop0 + li * BL_LINE_H,
                    c, cg2, cb2, 1f, sc)
            }
            // EX495：「播放」按钮（用户："做一下再生按钮，并把再生这个日文改成播放"）
            // 只画在**选中且有语音**的行上（PC 的 再生ガイド 也只在焦点行出现）。
            if (isSel && row.voice) {
                val vic = rp?.firstOrNull { it.label == "voiceicon" || it.label == "voice" }
                val vx = (vic?.cx ?: (BL_ROW0_X - 99f)) + dxFix
                val vy = (vic?.cy ?: 227f) + (top - baseCenterY)
                drawBlVoiceButton(doc, i, vx, vy)
            }
            applyClip(null, 1f, 0f)
        }
        if (screenPanelDbg) {
            AppLog.i("Plamemo", "backlog rows n=" + backlogRows2.size + " sel=" + backlogSel +
                " scroll=" + f1(backlogScroll) + " win=" + win.joinToString(",") { f1(it) } +
                " text=" + f1(textX) + "," + f1(blRowTop(0)))
            for (i in backlogRows2.indices.reversed()) {
                val r2 = backlogRows2[i]
                AppLog.i("Plamemo", "  row" + i + " top=" + f1(blRowTop(i)) + " h=" + f1(r2.h) +
                    " lines=" + r2.lines + " name=" + r2.name + " voice=" + r2.voice)
            }
            val selRow = backlogRows2.getOrNull(backlogSel)
            if (selRow != null) {
                val kk = selRow.lines + (if (selRow.name.isNotEmpty()) 4 else 0) + (if (selRow.voice) 8 else 0)
                val pp = runCatching { doc.partsWithVars("bt_win", "select", 0f,
                    mapOf("select" to 1f, "param" to kk.toFloat())) }.getOrNull() ?: emptyList()
                AppLog.i("Plamemo", "  sel parts par=" + kk + " n=" + pp.size + " :: " +
                    pp.joinToString(",") { it.label + "/" + it.tex + "#" + it.icon + "@" + f1(it.cx) + "," + f1(it.cy) + " o=" + f1(it.opa) })
            }
        }
    }

    /**
     * EX495：选中行的「播放」按钮。
     *
     * 数据里 `bt_voice/on` 是 **再生ガイド下敷き**(tex#0011 底衬) + **再生ガイド**(tex#0010，字烘在图上)。
     * 用户要求「把再生这个日文改成播放」⇒ 只画底衬 `0011`，文字用我们的字体写 **播放**
     * （与 EX400 弹窗按钮同思路：贴图上的死字不用）。
     *
     * 落点：贴着该行的名字板左侧（名字板中心 = BL_ROW0_X + nrel[0]）。
     */
    private fun drawBlVoiceButton(doc: MotionDoc, rowIndex: Int, originX: Float, originY: Float) {
        // EX498（用户 2026-11-21：「原版就显示再生按钮…长得像手柄上的圆形确认键」）：
        // **图集里就是这么画的** —— 我把 pm_backlog 的 tex#000 裁出来看过（`_shots/ex493/icons_sheet.png`）：
        //   · tex#0011 = 94×42 的蓝色底板
        //   · tex#0010 = 61×27，图上是「**再生 ⬤**」——那个 ⬤ 就是手柄的圆形确认键
        // 所以按钮本体就是 0010，压在 0011 上面。
        // 之前只看到蓝块的真因：`bt_voice/on` 里 `再生ガイド` 在第 0 帧是 **opa=0**，t=12 才淡入到 255 ——
        // 我们按 t=0 采样，字还没出来，只剩底板。现在按 **t=12** 采样，并保证「板在前、字在后」。
        val gp0 = runCatching { doc.parts("bt_voice", "on", 12f) }.getOrNull() ?: return
        if (gp0.isEmpty()) return
        val gp = gp0.sortedBy { if (it.label == "再生ガイド下敷き") 0 else 1 }
        val plate = gp.firstOrNull { it.label == "再生ガイド下敷き" } ?: gp.first()
        val ic = doc.icon(plate.tex, plate.icon)
        val pw = (ic?.let { it.w } ?: 94f) * plate.sx
        val ph = (ic?.let { it.h } ?: 42f) * plate.sy
        // 落点：数据里板在对象局部 (385,32)，对象挂在行的 `voice` 子层（局部 (0,-64) 那半拍）
        // ⇒ 行内位置 = 原点的右侧、竖直方向压在行中心；这里取**行右端、行中心**。
        val cx = BL_ROW0_X + 385f
        val cy = blRowTop(rowIndex) + 12f
        val dx = cx - plate.cx
        val dy = cy - plate.cy
        val clip = blClipRect()
        for (p in gp) { p.cx += dx; p.cy += dy; p.clip = clip }
        drawMotionParts("pm_backlog", gp, 1f, 0f, 1f)
        backlogVoiceBtn = floatArrayOf(cx - pw / 2f, cy - ph / 2f, pw, ph)
    }

    /** 「播放」按钮是否被点到（没有按钮时返回 false） */
    fun backlogVoiceHit(sx: Float, sy: Float): Boolean {
        val r = backlogVoiceBtn
        if (r.size < 4) return false
        return sx >= r[0] && sx <= r[0] + r[2] && sy >= r[1] && sy <= r[1] + r[3]
    }

    /** EX495：拖动开始 / 结束（拖动时隐藏选中条，松手后按速度做惯性） */
    fun backlogDragBegin() { backlogDragging = true; backlogFlicking = false; backlogVel = 0f }
    /** EX497（用户：「滑块拖动时选中条不变化，且不消失」）：拖滑条期间**不画**选中条，松手后按新位置画。 */
    fun backlogSliderDragBegin() { backlogSliderDragging = true }
    fun backlogSliderDragEnd() { backlogSliderDragging = false }
    /** EX497（用户：「滑块拖动时选中条不变化，且不消失」）：拖滑条期间**不画**选中条，松手后按新位置画。 */
    fun backlogDragEnd(velPxPerFrame: Float) {
        backlogDragging = false
        if (kotlin.math.abs(velPxPerFrame) >= 2.5f) {
            backlogVel = velPxPerFrame.coerceIn(-60f, 60f)
            backlogFlicking = true
        } else {
            backlogVel = 0f; backlogFlicking = false
        }
    }

    /**
     * EX495：惯性（PC `getScroll` 的 flick 分支，override.nut:781-785）：
     * `m_flickscr *= FLICK_RELEASE_DECAY(0.95)`、每帧位移 = `m_flickscr * passedFrame`。
     * 这里按**每帧**推进（渲染器 60fps 节拍），衰减到 |v|<0.4 或撞到两端就停。
     */
    private fun blTickFlick() {
        if (!backlogFlicking) return
        val maxScroll = blMaxScroll()
        var s = backlogScroll + backlogVel
        if (s <= 0f || s >= maxScroll) {
            s = s.coerceIn(0f, maxScroll)
            backlogFlicking = false
            backlogVel = 0f
        } else {
            backlogVel *= 0.95f
            if (kotlin.math.abs(backlogVel) < 0.4f) { backlogFlicking = false; backlogVel = 0f }
        }
        backlogScroll = s
    }

    // ===== EX502：ADV 选项面板（pm_envselect）=====
    //
    // 数据（`GUI/资源/motion/pm_envselect.psb.m.json` → `assets/motion/pm_envselect.json`）：
    //   · 选项个数 = 对象名 `SELECT1..SELECT10`；每个对象里 `select1..selectN` 是 `choice_off/on` 行实例；
    //   · 行底 = `choice_off/on` 的 `select_base`（**960×40**）+ 上下各 1 条 2px 线 + 4 个 4×4 圆点；
    //   · 进场 `show`（SELECT2 是 30 帧、SELECT4+ 是 10 帧），退场 `hide` 15–16 帧；
    //   · 行的竖向间距由各 `selectN` 的 coord 给（首行 -75 起步）。文字数据里没有，脚本运行时画 ⇒ 这里用 textfont16 居中。
    /** EX502：选项行（MainActivity 要读 s/g 做跳转，所以**不能** private） */
    /** EX581（R6）：选项行 —— PC 选中后会执行 `exp`，且没有 storage/target 的项是「留在本场景走 nexts」 */
    class ChoiceRow(val text: String, val s: String, val g: String,
                    val exp: String = "", val jump: Boolean = true) {
        /** 已读登记 key：有跳转用 scene|label；没有跳转的（换装等）用文案区分 */
        fun readKey(): String =
            if (s.isNotEmpty() || g.isNotEmpty()) "c:" + s + "|" + g else "c:#" + text
    }
    @Volatile private var choiceRows: List<ChoiceRow> = emptyList()
    @Volatile private var choiceRects: List<FloatArray> = emptyList()
    @Volatile private var choiceT0 = 0L
    @Volatile private var choiceClosing = false
    @Volatile private var choiceCloseT0 = 0L
    @Volatile private var choiceHover = -1
    @Volatile private var choicePressed = -1
    @Volatile private var choiceSel = -1
    /**
     * EX518（用户：「选项面板…已读橙」）：PC 的选项文字有两色 —— 未读白 `0xFFFFFFFF`、
     * **已读橙 `0xFFFFC788`**（`envplayer.nut:2548/2550`，读状态来自 `getSelectReaded(curSceneId, selidx)`）。
     * 这里由 MainActivity 传入"已选过的选项键集合"，绘制时按 `s|g` 查表染色。
     */
    @Volatile var choiceReadKeys: Set<String> = emptySet()
    /** EX520：`--ei chover N` 强制某一行处于 hover（-1 = 关），用来 A/B 悬停态到底画成什么样 */
    @Volatile var choiceHoverForce = -1
    /** EX522：可选的自造 hover 高亮（数据里没有 over 视觉）—— `--ei chhl 1` 打开，默认关 */
    @Volatile var choiceHlOn = false

    /** EX677 B：菜单打开期间选项面板隐藏（choicesHiddenByMenu）→ choicesOpen()=false（否则 BACK 会重开菜单/菜单点击被选项吃掉） */
    fun choicesOpen(): Boolean = choiceT0 > 0L && !choiceClosing && !choicesHiddenByMenu
    /** EX677 B（PC enterMsgMode(hideSelect)）：菜单打开期间隐藏选项面板（不取消选择；关菜单恢复） */
    @Volatile var choicesHiddenByMenu = false

    /** 打开选项面板（items = 文本 / 跳转场景 / 跳转标签） */
    fun openChoices(items: List<ChoiceRow>) {
        val doc = motion("pm_envselect")
        if (doc == null) { AppLog.w("Plamemo", "choices: pm_envselect 未加载"); return }
        choiceRows = items
        choiceRects = emptyList()
        choiceHover = -1
        choiceClosing = false
        choiceT0 = android.os.SystemClock.uptimeMillis()
        // 选项面板叠在 ADV 画面上（PC 的 EnvSelectDialog 就是浮在游戏画面上的）
        panelOverAdv = true
        setScreen("pm_envselect", "show")
        AppLog.i("Plamemo", "choices open: n=" + items.size)
    }

    fun hideChoicesForMenu(hide: Boolean) { choicesHiddenByMenu = hide }
    /** EX677 B：关菜单后恢复选项面板（重设 envselect 屏；choiceT0 保持 → 直接 normal 态） */
    fun restoreChoicesAfterMenu() {
        choicesHiddenByMenu = false
        choiceHover = -1; choicePressed = -1; choiceHoverForce = -1
        if (choiceT0 > 0L && !choiceClosing) {
            // PC cancelMsgMode 重播 show（30f）；choiceT0 重置 → show 动画重播，选项自动档 560ms 后正好 show 完可重抓
            panelOverAdv = true
            setMsgWinHidden(true)
            choiceT0 = android.os.SystemClock.uptimeMillis()
            setScreen("pm_envselect", "show")
        }
    }
    fun closeChoices() {
        choicesHiddenByMenu = false
        setMsgWinHidden(false)   // EX676 M1：任何离开选项（pick/BACK/清屏）都恢复消息窗，避免 suppressMsgWin 泄漏
        if (choiceT0 == 0L || choiceClosing) return
        // EX550：顺序同上
        choiceCloseT0 = android.os.SystemClock.uptimeMillis()
        choiceClosing = true
    }

    /** 命中：选项下标（0 基），-1 = 没点到 */
    fun choiceHitAt(x: Float, y: Float): Int {
        for ((i, r) in choiceRects.withIndex()) {
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return i
        }
        return -1
    }
    fun choiceHoverAt(x: Float, y: Float) { choiceHover = choiceHitAt(x, y) }
    /** EX512：按下/抬起（PC 的行有 over/press 两态） */
    fun choicePressBegin(x: Float, y: Float): Int { choicePressed = choiceHitAt(x, y); return choicePressed }
    fun choicePressEnd(): Int { val i = choicePressed; choicePressed = -1; return i }
    fun choiceOf(i: Int): ChoiceRow? = choiceRows.getOrNull(i)

    /** 画选项面板（drawScreen 调用） */
    private fun drawChoices(mdoc: MotionDoc?) {
        if (choicesHiddenByMenu) return   // EX677 B：菜单打开期间隐藏选项（PC hideSelect；选择状态保留）
        val doc = mdoc ?: motion("pm_envselect") ?: return
        val n = choiceRows.size.coerceIn(1, 10)
        val obj = "SELECT" + n
        if (!doc.hasObject(obj)) return
        val showLen = doc.stateLastTime(obj, "show").let { if (it > 0f) it else 30f }
        val hideLen = doc.stateLastTime(obj, "hide").let { if (it > 0f) it else 16f }
        var st = "normal"
        var t = 0f
        if (choiceClosing) {
            val cel = framesSince(choiceCloseT0)
            if (cel >= hideLen) { choiceClosing = false; choiceT0 = 0L; panelOverAdv = false; clearScreen(); return }
            st = "hide"; t = cel
        } else {
            val el = framesSince(choiceT0)
            st = if (el < showLen) "show" else "normal"
            t = if (st == "show") el else 0f
        }
        resetRot(); setBlend(0)
        // ① 面板本体（框/线/入场）
        // EX513：面板本体只画「框/线/入场遮罩」，**行部件剔掉** —— 行由下面每行的 `select` 单独画。
        // （以前面板自带一套行、我另画一套，两套叠在不同 y 上，看着像行底错位 40px。）
        runCatching {
            val frame = doc.parts(obj, st, t, emptyMap(), emptyMap()).filter {
                val l = it.label
                !(l == "select_base" || l.startsWith("select_line") || l.startsWith("select_white") ||
                    l.startsWith("select_base") || l.contains("choice"))
            }
            drawMotionParts("pm_envselect", frame, 1f, 0f, 1f)
        }
        // ② 行中心：用**数据实测**的行底 `select_base`（960×40）中心 —— 它已经含容器偏移，
        // 比自己按 coord 推算准（实测两行的真实中心是 187/254，不是 -45/+45 推出的 227/317）。
        val showParts = runCatching { doc.parts(obj, "show", showLen, emptyMap(), emptyMap()) }.getOrDefault(emptyList())
        val bars = showParts.filter { it.label == "select_base" }.map { it.cy }.distinct().sorted()
        val rowY = if (bars.size >= n) bars.take(n) else (0 until n).map { 272f - 45f + it * 90f }
        if (screenPanelDbg) AppLog.i("Plamemo", "choices rows y=" + rowY.joinToString(",") { f1(it) })
        // ③ 每行 = `select` 对象的 off/over/press 三态之一（数据链：SELECTn > selectN > select/bt > select/off|on）
        val rows = ArrayList<FloatArray>()
        for (i in 0 until n) {
            val y = rowY.getOrElse(i) { 272f - 45f + i * 90f }
            val hoverNow = if (choiceHoverForce >= 0) choiceHoverForce else choiceHover
            // EX522：可选的自造 hover 高亮（数据里没有 over 视觉），默认关
            if (choiceHlOn && i == hoverNow) {
                resetRot(); setBlend(0)
                drawSolid(0f, y - 20f, 960f, 40f, 1f, 1f, 1f, 0.10f)
            }
            rows.add(floatArrayOf(0f, y - 20f, 960f, 40f))
            val rowState = when {
                i == hoverNow -> "over"
                i == choicePressed -> "press"
                i == choiceSel -> "on"
                else -> "off"
            }
            runCatching {
                val rp = doc.parts("select", rowState, 0f, emptyMap(), emptyMap())
                // EX513：`select` 对象里条底自己的中心不是舞台中心（实测 232，不是 272）——
                // 用**它自己的** select_base 中心算 dy，才能让行底落在数据给的 y 上。
                val baseCy = rp.firstOrNull { it.label == "select_base" }?.cy ?: 272f
                val dyRow = y - baseCy
                drawMotionParts("pm_envselect", rp, 1f, 0f, 1f, dyRow)
                if (screenPanelDbg) AppLog.i("Plamemo", "choice row " + i + " state=" + rowState +
                    " y=" + f1(y) + " baseCy=" + f1(baseCy) + " dy=" + f1(dyRow))
            }
        }
        choiceRects = rows
        // ④ 文字（PC：SELECT_TEXT_FONTSIZE = 16、白、无阴影、align=0）
        applyClip(null, 1f, 0f)
        resetRot(); setBlend(0)
        for ((i, r) in rows.withIndex()) {
            val row = choiceRows.getOrNull(i) ?: break
            val tw = textWidth16(row.text)
            // EX518：未读白 (1,1,1)；已读橙 0xFFFFC788 = (1.0, 199/255, 136/255)
            val read = choiceReadKeys.contains(row.readKey())
            val cr = 1f
            val cgc = if (read) 199f / 255f else 1f
            val cbc = if (read) 136f / 255f else 1f
            drawTextRun(fontCodes16, "textfont16", row.text, r[0] + (r[2] - tw) / 2f, r[1] + 10f, cr, cgc, cbc, 1f, 1f)
        }
        if (screenPanelDbg) AppLog.i("Plamemo", "choices obj=" + obj + " st=" + st + " rows=" + rows.size)
    }

    /** 在 [t0,v0,t1,v1,…] 里按毫秒插值（EX587 背景/CG 平移） */
    private fun animVal(a: FloatArray?, el: Float): Float? {
        if (a == null || a.size < 2) return null
        var i = 0
        while (i + 3 < a.size && el >= a[i + 2]) i += 2
        if (i + 3 < a.size) {
            val t0 = a[i]; val v0 = a[i + 1]; val t1 = a[i + 2]; val v1 = a[i + 3]
            if (t1 <= t0) return v1
            val k = ((el - t0) / (t1 - t0)).coerceIn(0f, 1f)
            return v0 + (v1 - v0) * k
        }
        return a[a.size - 1]
    }

    /** 有位置动画时用动画值替换对应轴；没有就沿用静态偏移 */
    private fun animOff(i: Int, base: List<FloatArray>, ax: List<FloatArray?>, ay: List<FloatArray?>, el: Float): FloatArray? {
        val axv = if (i < ax.size) animVal(ax[i], el) else null
        val ayv = if (i < ay.size) animVal(ay[i], el) else null
        if (axv == null && ayv == null) return base.getOrNull(i)
        val b = base.getOrNull(i)
        return floatArrayOf(axv ?: (b?.getOrNull(0) ?: 0f), ayv ?: (b?.getOrNull(1) ?: 0f))
    }

    /**
     * EX592：pm_schedule 的静态画面（M4 第一步）。
     * 目前只画背景 + 日历窗口（スケジュールカレンダー/normal）；日历图标/地图/光标在 M5。
     */
    private fun drawSchedule(mdoc: MotionDoc) {
        val k = 960f / mdoc.w
        val dy = (544f - mdoc.h * k) / 2f
        resetRot(); setBlend(0)
        drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, 1f)
        val prm = mapOf<String, Float>(
            "select" to 0f, "disable" to 0f, "param" to 0f,
            "count" to 0f, "title" to 0f, "page" to 0f, "value" to 0f
        )
        val parts = ArrayList<MotionDoc.Part>()
        val nodeGlossGroups = ArrayList<Triple<ArrayList<MotionDoc.Part>, ArrayList<MotionDoc.Part>, ArrayList<MotionDoc.Part>>>()   // EX627：(stencilBase, plate, gloss) 每组一个节点
        var infoText = ""
        var calInfo = ""
        // BG 先画
        if (mdoc.hasObject("BG") && mdoc.stateNames("BG").contains("show")) {
            parts.addAll(mdoc.parts("BG", "show", 0f, prm))
        }
        if (schedulePhase == 0) {
            // A6：日历 —— 35 格 cal_icon 回填 + today 标记
            val day = ScheduleStore.currentDay()   // tempDay（1..23）
            val layerVars = HashMap<String, Float>()
            for (n in 1..23) {
                val calIcon = if (n < day) {
                    val idx = Flow.getGameArrayFlag("schedule_his", n - 1, 8)
                    ScheduleStore.items.getOrNull(idx)?.type?.toFloat() ?: 0f
                } else 0f
                layerVars["icon%02d::cal_icon".format(n)] = calIcon
            }
            if (mdoc.hasObject("スケジュールカレンダー") && mdoc.stateNames("スケジュールカレンダー").contains("normal")) {
                // EX636：日历面板 39 层 t=0 静态，只随 (day, 过去天 schedule_his) 变；按 key 缓存
                val hisKey = StringBuilder()
                for (n in 1 until day) {
                    if (n > 1) hisKey.append(',')
                    hisKey.append(Flow.getGameArrayFlag("schedule_his", n - 1, 8))
                }
                val calKey = "d" + day + ":" + hisKey
                var cp = if (calKey == schedCalCacheKey) schedCalParts else null
                if (cp == null) {
                    cp = mdoc.partsWithVars("スケジュールカレンダー", "normal", 0f, prm, layerVars, emptyMap(), 0f, "")
                    schedCalCacheKey = calKey
                    schedCalParts = cp
                }
                parts.addAll(cp)
            }
            // today 标记（叠在 today 格，98 帧循环脉冲）
            if (mdoc.hasObject("icon_today") && mdoc.stateNames("icon_today").contains("normal")) {
                val calClock = (frameCount * schedAnimSpeed) % 98f
                val tp = mdoc.partsWithVars("icon_today", "normal", calClock, emptyMap(), emptyMap(), emptyMap(), calClock, "")
                val row = day / 7
                val col = day % 7
                for (p in tp) {
                    p.cx += (224f + calColX[col])
                    p.cy += calRowY[row]
                    parts.add(p)
                }
            }
            // EX634：焦点虚线框(cursor) + 过去天 info 气泡(cursor_popup)
            val fDay = calFocusDay.coerceIn(1, 23)
            val fRow = fDay / 7
            val fCol = fDay % 7
            val cursorClock = (frameCount * schedAnimSpeed) % 21f   // cursor lastTime=21 loop=0
            val cst = if (fDay < day) "normal" else "normal_blank"
            if (mdoc.hasObject("cursor") && mdoc.stateNames("cursor").contains(cst)) {
                val cp = mdoc.partsWithVars("cursor", cst, cursorClock, emptyMap(), emptyMap(), emptyMap(), cursorClock, "")
                for (p in cp) {
                    p.cx += (224f + calColX[fCol])
                    p.cy += calRowY[fRow]
                    parts.add(p)
                }
            }
            if (mdoc.hasObject("cursor_popup")) {
                val pst = if (fDay < day) "normal" else "normal_blank"
                if (mdoc.stateNames("cursor_popup").contains(pst)) {
                    val pp = mdoc.partsWithVars("cursor_popup", pst, cursorClock, emptyMap(), emptyMap(), emptyMap(), cursorClock, "")
                    for (p in pp) {
                        p.cx += (224f + calColX[fCol])
                        p.cy += calRowY[fRow]
                        parts.add(p)
                    }
                }
            }
            calInfo = if (fDay < day) {
                val idx = Flow.getGameArrayFlag("schedule_his", fDay - 1, 8)
                ScheduleStore.items.getOrNull(idx)?.info ?: ""
            } else ""
        } else {
            if (mdoc.hasObject("main") && mdoc.stateNames("main").contains("normal")) {
                // EX636：main/normal 75 层 t=0 静态、不被修改，缓存一次（prm 恒为 6 个 0）
                var mp = schedMainParts
                if (mp == null) { mp = mdoc.parts("main", "normal", 0f, prm); schedMainParts = mp }
                parts.addAll(mp)
            }
        }
        // EX598：地图节点 + 六方向连线。
        // 节点/连线都从 motion 模板取部件；parts 原点为画布中心，按 bbox 缩放后整体平移。
        if (schedulePhase == 1) {
            // 拖动惯性（松手后衰减 + 边界 clamp，对齐 PC override.nut:8662-8675）。
            // 帧时钟：scheduleVel 是「舞台 px/逻辑帧」，每帧 ×frameStep 推进、衰减 0.85^frameStep。
            // clamp 边界与 MainActivity 拖动一致（EX619 起改为选中节点到四边的动态范围）。
            if (scheduleVelX != 0f || scheduleVelY != 0f) {
                scheduleCamX = (scheduleCamX + scheduleVelX * frameStep).coerceIn(-scheduleClampL, scheduleClampR)
                scheduleCamY = (scheduleCamY + scheduleVelY * frameStep).coerceIn(-scheduleClampT, scheduleClampB)
                val decay = Math.pow(0.85, frameStep.toDouble()).toFloat()
                scheduleVelX *= decay; scheduleVelY *= decay
                if (scheduleVelX * scheduleVelX + scheduleVelY * scheduleVelY < 0.01f) {
                    scheduleVelX = 0f; scheduleVelY = 0f
                }
            }
            runCatching { ScheduleStore.load(assets) }
            val items = ScheduleStore.items
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (it in items) {
                if (ScheduleStore.iconParam(it.label, allSeen) == 0) continue   // PC 只统计可见节点
                val hp = ScheduleStore.hex2pos(it.posX, it.posY)
                minX = minOf(minX, hp[0]); maxX = maxOf(maxX, hp[0])
                minY = minOf(minY, hp[1]); maxY = maxOf(maxY, hp[1])
            }
            // EX621（源码修正）：PC 无缩放（1:1），初始居中于 clear_scn（无则 1-01），clamp=可见包围盒±64。
            val scale = 1f
            val selIt = items.getOrNull(scheduleSelected.coerceIn(0, items.size - 1)) ?: items.firstOrNull()
            val selPos = if (selIt != null) ScheduleStore.hex2pos(selIt.posX, selIt.posY) else floatArrayOf(0f, 0f)
            val midX = selPos[0]; val midY = selPos[1]
            if (schedClampNew) {
                // A5：PC scrollClamp = l:-xmax+500-64 / r:-xmin+500+64（override.nut:9023-9026）。
                //  Android 节点渲染锚在选中节点 midX（PC 的 500 ↔ midX），等价 clampL=maxX-midX+64、clampR=midX-minX+64。
                //  旧代码 L/R、T/B 写反 → 拖动方向与边界对反，地图会飞屏。
                scheduleClampL = (maxX - selPos[0]) + 64f
                scheduleClampR = (selPos[0] - minX) + 64f
                scheduleClampT = (maxY - selPos[1]) + 64f
                scheduleClampB = (selPos[1] - minY) + 64f
            } else {
                scheduleClampL = (selPos[0] - minX) + 64f
                scheduleClampR = (maxX - selPos[0]) + 64f
                scheduleClampT = (selPos[1] - minY) + 64f
                scheduleClampB = (maxY - selPos[1]) + 64f
            }
            if (!schedDbgLogged) AppLog.i("Plamemo", "schedule: clamp L=" + scheduleClampL.toInt() + " R=" + scheduleClampR.toInt() +
                " T=" + scheduleClampT.toInt() + " B=" + scheduleClampB.toInt() +
                " bbox=[" + minX.toInt() + "," + minY.toInt() + "]-[" + maxX.toInt() + "," + maxY.toInt() + "] mid=" + selPos[0].toInt() + "," + selPos[1].toInt() + " new=" + schedClampNew)
            fun nodeXY(it: ScheduleStore.Item): FloatArray {
                val hp = ScheduleStore.hex2pos(it.posX, it.posY)
                return floatArrayOf(480f + scheduleCamX + (hp[0] - midX) * scale, 272f + scheduleCamY + (hp[1] - midY) * scale)
            }
            // 连线模板：12 层 = 6 方向 × 2 段；ude 的 bit j 控制方向 j。
            val dirOf = mapOf(
                "右上1" to 0, "右上2" to 0, "右1" to 1, "右2" to 1,
                "右下1" to 2, "右下2" to 2, "左下1" to 3, "左下2" to 3,
                "左1" to 4, "左2" to 4, "左上1" to 5, "左上2" to 5
            )
            val hexLink = ScheduleStore.prunedHexLink(allSeen)
            var lines = 0
            // EX636：line 模板 12 层只采样一次；每个有连线的节点 copyOf 后改坐标（828→12 层/帧）
            val lineTpl = mdoc.parts("line", "normal", 0f, mapOf("ude" to 63f))
            for ((li, it) in items.withIndex()) {
                val lk = hexLink[li]
                if (lk == 0) continue
                val xy = nodeXY(it)
                for (tp in lineTpl) {
                    val dir = dirOf[tp.label] ?: continue
                    if ((lk shr dir) and 1 == 0) continue
                    val p = tp.copyOf()
                    p.cx = xy[0] + (p.cx - 480f) * scale
                    p.cy = xy[1] + (p.cy - 272f) * scale
                    p.sx *= scale; p.sy *= scale
                    parts.add(p)
                    lines++
                }
            }
            var added = 0
            val alreadySel = ScheduleStore.alreadySelectedSet()
            val nodeXs = FloatArray(items.size) { Float.NaN }; val nodeYs = FloatArray(items.size) { Float.NaN }
            for ((ii, it) in items.withIndex()) {
                val cat = when (it.type) { 1 -> "ストーリー"; 2 -> "仕事"; 3 -> "デート"; 4 -> "休憩"; else -> "仕事" }
                val sc = ScheduleStore.iconParam(it.label, allSeen)   // A2：原始 sc 值（0=隐藏）
                if (sc == 0) {
                    if (!schedDbgLogged) AppLog.i("Plamemo", "schedule: stt[" + ii + "] " + it.label + " sc=0 hidden")
                    continue
                }
                // A2：司生日(2-22) 未到当天 → 显示锁定态 v=4（PC 只在 getScheduleButton 对按钮做，见 iconParam 注释）
                val v = if (it.label == "2-22" && !(allSeen || ScheduleStore.isTukasaBirthday())) 4 else sc
                // A1：sc → 视觉状态映射（v==4 锁定态用「未判別」对象，其余用 cat 节点）
                val stt = if (schedSttNew) when {
                    // PC icon_ストーリー 的 param 语义：1=未読 / 2=NEW / 3=既読 / 4=未判別 / 5=２週目既読
                    // （override.nut:9508-9525；此前把 v==1 误并进“既読”，未选节点会显示成已读）
                    allSeen || v == 3 -> "既読"
                    v == 1 -> "未読"
                    v == 2 -> if (mdoc.stateNames(cat).contains("NEW")) "NEW" else "未読"
                    v == 5 -> "２週目既読"
                    else -> "未読"
                } else when {
                    allSeen || v == 3 || v == 5 -> "既読"
                    v == 2 -> "２週目既読"
                    v == 4 -> "未読"
                    else -> "未読"
                }
                if (!schedDbgLogged) AppLog.i("Plamemo", "schedule: stt[" + ii + "] " + it.label + " sc=" + sc + " v=" + v + " stt=" + stt)
                // EX626：白点(0010) 关键帧 t=45/197/225，固定 t=0 永不出；传循环时间 0..266（既読 lastTime=266）。
                val t = if (schedAnimOn) ((frameCount * schedAnimSpeed) % 267f) else 0f   // EX630：加速因子，默认半速
                val np = if (schedSttNew && v == 4) mdoc.parts("未判別", "icon_未判別", t) else mdoc.parts(cat, stt, t)
                if (np.isEmpty()) continue
                val xy = nodeXY(it)
                nodeXs[ii] = xy[0]; nodeYs[ii] = xy[1]
                val stencilBase = ArrayList<MotionDoc.Part>()
                val plate = ArrayList<MotionDoc.Part>()
                val gloss = ArrayList<MotionDoc.Part>()
                for (p in np) {
                    p.cx = xy[0] + (p.cx - 480f) * scale
                    p.cy = xy[1] + (p.cy - 272f) * scale
                    p.sx *= scale; p.sy *= scale
                    if (schedDim && alreadySel.contains(ii)) p.opa *= 0.35f   // A11：默认关（--ei scheddim 1）
                    when (p.icon) {
                        "0009" -> plate.add(p)
                        "0010" -> gloss.add(p)
                        else -> {
                            parts.add(p)
                            if (p.label == "base") stencilBase.add(p)   // EX627：base 面既画颜色又当模板
                        }
                    }
                }
                if (schedGlossOn && gloss.isNotEmpty()) nodeGlossGroups.add(Triple(stencilBase, plate, gloss))
                added++
            }

            // EX630：选中节点只算 infoText；高亮角括号移到 drawMotionParts 之后画在最上层（否则被六边形盖住）。
            val sel = items.getOrNull(scheduleSelected.coerceIn(0, items.size - 1)) ?: items.firstOrNull()
            if (sel != null) {
                infoText = sel.label + "\u3000\u3000" + sel.info  // PC _infoInd：label + 两个全角空格 + info
            }
            // 信息窗面板：window_シナリオ詳細 原样画（去掉 EX601 的 0.72/0.55 手调，位置/大小走 motion 数据）。
            // 面板根层 coord [0,220,0]（pm_schedule.json window_シナリオ詳細/normal）→ 舞台 (480,492)，与 PC 一致。
            val wp = mdoc.parts("window_シナリオ詳細", "normal", 0f)
            for (p in wp) parts.add(p)
            scheduleNodeXs = nodeXs; scheduleNodeYs = nodeYs
            if (!schedDbgLogged) AppLog.i("Plamemo", "schedule: info window=" + wp.size + " nodes=" + added + " lines=" + lines + " scale=" + scale)
            schedDbgLogged = true
        }
        // EX646：批处理无收益（draw call 非瓶颈），恢复逐部件绘制；本行保留便于回归
        drawMotionParts("pm_schedule", parts, k, dy, 1f)
        // EX628：镜面高光(0010) 用几何六边形（base 贴图 alpha>100 凸包实测）当模板裁剪，否则高光条甩到图外。每节点一次 stencil。
        if (schedGlossOn && nodeGlossGroups.isNotEmpty()) {
            for ((stencilBase, plate, gloss) in nodeGlossGroups) {
                val bx = stencilBase[0].cx; val by = stencilBase[0].cy   // EX628：节点中心/缩放取 base
                val bsx = stencilBase[0].sx; val bsy = stencilBase[0].sy
                GLES20.glEnable(GLES20.GL_STENCIL_TEST)
                GLES20.glStencilMask(0xFF)
                GLES20.glClear(GLES20.GL_STENCIL_BUFFER_BIT)
                GLES20.glColorMask(false, false, false, false)
                GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 0xFF)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
                GLES20.glDisable(GLES20.GL_BLEND)
                drawHexStencil(bx, by, bsx, bsy, k, dy)   // EX628：几何六边形写模板，不用贴图 alpha
                GLES20.glColorMask(true, true, true, true)
                GLES20.glBlendEquationSeparate(GLES20.GL_FUNC_ADD, GLES20.GL_FUNC_ADD)
                GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 0xFF)
                GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_KEEP)
                drawMotionParts("pm_schedule", gloss, k, dy, 1f)
                GLES20.glDisable(GLES20.GL_STENCIL_TEST)
                GLES20.glStencilMask(0xFF)
            }
            resetRot(); setBlend(0)
        }
        // EX630：选中框画在最上层（每帧用 scheduleNodeXs/Ys 跟随相机，替代原 native overlay）。
        if (schedulePhase == 1) {
            val sp = scheduleNodeCenter(scheduleSelected)
            if (sp != null && !sp[0].isNaN() && !sp[1].isNaN()) {
                val r = 24f; val len = 9f; val th = 2f; val ca = 0.95f
                resetRot(); setBlend(0)
                drawSolid(sp[0] - r, sp[1] - r, len, th, 1f, 1f, 1f, ca)
                drawSolid(sp[0] - r, sp[1] - r, th, len, 1f, 1f, 1f, ca)
                drawSolid(sp[0] + r - len, sp[1] - r, len, th, 1f, 1f, 1f, ca)
                drawSolid(sp[0] + r - th, sp[1] - r, th, len, 1f, 1f, 1f, ca)
                drawSolid(sp[0] - r, sp[1] + r - th, len, th, 1f, 1f, 1f, ca)
                drawSolid(sp[0] - r, sp[1] + r - len, th, len, 1f, 1f, 1f, ca)
                drawSolid(sp[0] + r - len, sp[1] + r - th, len, th, 1f, 1f, 1f, ca)
                drawSolid(sp[0] + r - th, sp[1] + r - len, th, len, 1f, 1f, 1f, ca)
            }
        }
        // 信息窗文字（对齐 PC override.nut:8481-8926，画在面板之上）：
        //   _infoInd = textfont24 白字、label + 两个全角空格 + info、居中（setCoord(-width/2, 190)）；
        //   _numInd  = textfont16、解放数、左对齐（drawText(148, 224)）。PC fontSize 18 用 16px 图集近似。
        resetRot(); setBlend(0)
        if (schedulePhase == 1 && infoText.isNotEmpty()) {
            val tw = textWidth(infoText)
            drawTextRun(fontCodes, "textfont24", infoText, 480f - tw / 2f, 462f, 1f, 1f, 1f, 1f)
            var opened = 0
            for (key in ScheduleStore.scFlagKeys) for (i in 0 until 32)
                if (ScheduleStore.isOpened(Flow.getGameArrayFlag(key, i, 4))) opened++
            drawTextRun(fontCodes16, "textfont16", opened.toString(), 628f, 496f, 1f, 1f, 1f, 1f)
        }
        // EX634：日历 info 气泡文字（焦点在过去天时显示该天日程 info）
        if (schedulePhase == 0 && calInfo.isNotEmpty()) {
            val fd = calFocusDay.coerceIn(1, 23)
            // EX647：行列索引原来写反了 —— fd%7 是列(0..6)、fd/7 是行(0..3)。
            // 反着写时 fd%7==6（焦点 day 6/13/20 且在过去）会取 calRowY[6] ⇒ 越界崩溃；且文字整体落错格。
            // EX648：位置/颜色对齐 PC —— PC calUpdateCurMot 是 drawText(shape.left + 8, shape.top + 8, info, 16, 4286677377)：
            //   text_area 矩形（探针实测，舞台坐标）= (205, 323, 304, 32) ⇒ 文字左上 = (213, 331)，再叠格子偏移 224+calColX / calRowY；
            //   颜色 4286677377 = 0xFF818181 ⇒ 灰 (129/255)，不是白。
            drawTextRun(fontCodes16, "textfont16", calInfo,
                437f + calColX[fd % 7], 331f + calRowY[fd / 7], 0.506f, 0.506f, 0.506f, 1f)
        }
        // EX650：PC decide() 的「シナリオ選択不可」ng 弹窗（28 帧居中动画，播完自动收）
        if (schedulePhase == 1 && schedNgAt >= 0) {
            val ngT = (frameCount - schedNgAt).toFloat()
            if (ngT > 28f) schedNgAt = -1
            else if (mdoc.hasObject("シナリオ選択不可") && mdoc.stateNames("シナリオ選択不可").contains("ng")) {
                val ngp = mdoc.parts("シナリオ選択不可", "ng", ngT)
                if (ngp.isNotEmpty()) drawMotionParts("pm_schedule", ngp, k, dy, 1f)
            }
        }
        // 入场淡入（0=全黑 → 1=可见，20 逻辑帧 ≈ 333ms）
        if (scheduleFade < 1f) {
            scheduleFade = (scheduleFade + frameStep / 20f).coerceAtMost(1f)
            if (scheduleFade < 1f) drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, 1f - scheduleFade)
        }
    }

    private fun drawScreen() {
        val st = screenStateName ?: return
        val mdoc = motion(screenMotion)
        // EX592：日程静态面板（M4 第一步）
        if (mdoc != null && screenMotion == "pm_schedule") { drawSchedule(mdoc); return }
        // SKINSHIP（pm_skinship）：背景 + 模式 overlay；角色本体是 PC 引擎的 3D，资源包没有。
        if (mdoc != null && screenMotion == "pm_skinship") {
            drawSkinship()
            return
        }
        if (mdoc != null && false) {
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            val prm = mapOf<String, Float>(
                "select" to 0f, "disable" to 0f,
                "param" to screenParam.toFloat(), "count" to screenParam.toFloat(),
                "title" to screenParam.toFloat(), "page" to screenParam.toFloat(),
                "value" to screenParam.toFloat()
            )
            val parts = ArrayList<MotionDoc.Part>()
            for (o in listOf("Day", "week", "curtain", "mask", "skinship_mode", "fukidashi", "close_button", "bt_skinshipmode")) {
                if (!mdoc.hasObject(o)) continue
                val stt = when {
                    mdoc.stateNames(o).contains("normal") -> "normal"
                    mdoc.stateNames(o).contains("on") -> "on"
                    else -> mdoc.stateNames(o).firstOrNull() ?: "normal"
                }
                parts.addAll(mdoc.parts(o, stt, 0f, prm))
            }
            if (parts.isNotEmpty()) {
                drawMotionParts(screenMotion, parts, k, dyOff, 1f)
                return
            }
        }
        // EX346（用户："主菜单渐变到黑后应该一直黑，面板下面是黑屏，不是菜单当背景"）：
        // LOAD/SAVE 面板铺**纯黑底**。标题（菜单）本身**不清**，这样退出时它还是进入时那一帧、
        // 不用重放 TITLEMENU/show；只是被这层黑盖住而已。
        // EX447（用户："系统菜单打开的 SAVE/LOAD/QUICK LOAD 依旧是黑屏的…系统菜单的 config 也是不黑屏"）：
        // 这块纯黑底是 EX346 为**标题那条路**加的（"渐变到黑后应该一直黑"）。从系统菜单打开时
        // （panelOverAdv）必须**不画**，这样面板四周露出游戏画面 + 系统菜单，和 CONFIG 的观感一致。
        // EX452：BACKLOG（回想）面板 —— PC 的 command panel（pm_backlog 的 BACKLOG/normal 底板）
        if (screenMotion == "pm_backlog") { drawBacklog(mdoc); return }
        if (screenMotion == "pm_envselect") { drawChoices(mdoc); return }
        if (screenMotion == "pm_saveload" && !panelOverAdv) {
            val kk = 960f / (mdoc?.w ?: 960f)
            val dy0 = (544f - (mdoc?.h ?: 544f) * kk) / 2f
            resetRot(); setBlend(0)
            drawSolid(0f, dy0 - 40f, 960f, 544f + 80f, 0f, 0f, 0f, 1f)
        }
        val extraObj = EXTRA_PANEL_OBJ[screenMotion]
        if (mdoc != null && extraObj != null) {
            // screenSize 全部是 960×544（四个包都写了），所以 k=1、dyOff=0；
            // 仍按 doc 自己的 screenSize 算，换包时不会写死。
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            val names = mdoc.stateNames(extraObj)
            mdoc.instDbg = instDbgWanted
            // 过渡：四个包的 `show` 都是 31 帧。`album/show` 的 `list_lay` 关键帧是
            // t=0 (880,-16) → t=15 (880,-16) → t=30 (108,-16)，即「先静止、再用 15 帧滑进来」；
            // `hide` 反过来（108→880）。进入某一页 / 翻页时按时间轴播 `show`，播完切 `normal`
            // （lastTime=1 的静态帧）。**方向**：数据里只有 `show`（从右进）这一条进场曲线；
            // `album/left` / `album/right` 才是真·翻页动画（18 格胶片 + type=7 `clip` 裁剪窗），
            // 本渲染器还没有 clip 层，所以左右翻页都借用 `show`，不自己造反向曲线（见 notes）。
            // 滚动的**行节拍**：拖动一次可能排 N 行，脚本是"每 14 帧放一行"——
            // `SwipeControl:6192` `m_swipe_val += 1.0/14.0`，满 1.0 才允许下一行（L6195-6205）。
            // 关键：**不等上一段动画播完**就允许下一行（`setMotion("down_scroll", true)` 每次重播），
            // 所以连续 N 行看起来是一段连贯的滑动，而不是"一段一段停住"。
            // 上一版等 `extraTransFrame` 结束才补发下一行，中间还会漏一帧 `normal` —— 用户看到的就是
            // "一格一格跳"。这里改成按帧节拍发，并且**在算 stt/tNow 之前**发，消除那一帧空洞。
            if (pendingScroll != 0 && frameCount >= scrollNextAt) {
                scrollNextAt = frameCount + SWIPE_STEP_FRAMES
                pumpPendingScroll()
            }
            val trT = extraTransFrame(mdoc.stateLastTime(extraObj, transState))
            // 出场：按数据里的 `hide`（31 帧）滑出，播完才切回菜单（见 startExtraHide）
            val hfT = extraHideFrame(mdoc.stateLastTime(extraObj, "hide"))
            if (hideDone && names.contains("hide")) {
                hideDone = false
                // EX25-③：**只有 MUSIC 页**在关闭时动音乐 —— 脚本里四个页面的 `shutDown()` 不一样：
                //   · MUSIC  `override.nut:4865-4878`：`stopMusic()`（= `musicObj.stop(500)`，system.nut:1620-1625）
                //            + `while (isMusicPlaying()) ::sync();` 等淡出结束，然后才 `setMotion("hide")`；
                //   · ALBUM  `:3092` / MOVIE `:5242` / DIARY `:5937`：**都不碰音乐**（ALBUM 只销毁
                //            `m_owner.m_extraBg`）。所以必须按页判 —— 无条件停会把标题/EXTRA 自己的 BGM
                //            一起掐掉，那是脚本里没有的行为（主代理复核时发现并改掉）。
                // 挂这一拍的差异：脚本是"先 stopMusic（500 ms 淡出）再播 hide"，我们按用户口径
                // 把静音放到 hide 播完（差 ~0.5 s 的淡出起点，notes §3.1）。
                val closedPage = screenMotion
                // EX47-①：MUSIC 与 MOVIE **进门时都调了 stopBGM**（脚本 6715 / 6728），
                // 所以这两页关掉时都要把菜单 BGM 接回来（用户在 EX43 就要"退出恢复"）。
                // ALBUM（3092）/ DIARY（5937）的 shutDown 不碰音乐 ⇒ 不通知。
                if (closedPage == "pm_extra_music") {
                    musicSel = -1
                    AppLog.i("Plamemo", "extra: hide done page=" + closedPage +
                            " → musicSel=-1（重开=未播放）")
                    onExtraPageClosed?.invoke(closedPage)
                } else if (closedPage == "pm_extra_movie") {
                    AppLog.i("Plamemo", "extra: hide done page=" + closedPage +
                            " → 退出 MOVIE（进门时 stopBGM 过，接回菜单 BGM）")
                    onExtraPageClosed?.invoke(closedPage)
                } else {
                    AppLog.i("Plamemo", "extra: hide done page=" + closedPage +
                            "（该页 shutDown 不动音乐，override.nut:3092/5937）")
                }
                extraEnterMenu(keepSel = true)   // 收起后红色选中保持不变（PC 行为）
                // 以前这里是 `return` —— 那一帧**什么都不画**（GL 清屏后没有部件）⇒ 黑一帧。
                // 现在直接在同一帧把新画面（EXTRA 菜单）画出来：`drawScreen` 会走 ② 分支，
                // 因为 `extraEnterMenu` 已经把 screenMotion 换成 `pm_extra_panel`。
                AppLog.i("Plamemo", "extra: hide done → 同一帧画菜单（f=" + frameCount +
                        "，不再 return 空帧）")
                drawScreen()
                return
            }
            val want = when {
                hfT >= 0f && names.contains("hide") -> "hide"
                trT >= 0f && names.contains(transState) -> transState
                trT >= 0f && names.contains("show") -> "show"
                else -> st
            }
            val stt = if (names.contains(want)) want
                      else if (names.contains("normal")) "normal" else names.firstOrNull() ?: "normal"
            val tNow = when (stt) {
                // 过渡/翻页/滚动都跑同一个时钟（`transStart` 记的起点），帧数上限取该状态的 lastTime
                "show", "left", "right",
                "up", "down", "up_scroll", "down_scroll" -> trT.coerceAtLeast(0f)
                "hide" -> hfT.coerceAtLeast(0f)
                else -> 0f
            }
            lastStt = stt; lastT = tNow          // EX29：给 screenLum 那行日志用（本帧真正的状态/帧号）
            // 四个离散参数：`select` = 按钮四态（0=off 1=on 2=over 3=out 4=press）、
            // `disable` = 禁用态；`param`/`count`/`title` 是**面板自己的**参数 id
            // （album 的 `counter/digit.count`、memory 的 `memory/title.title`）。
            // MotionDoc 只按**各对象自己的** `parameter` 表取键，多传的键不会被误用。
            // `repeat` = MUSIC 顶部三态（`repeat/repeat` 的 parameter：1=REPEAT ALL 2=REPEAT
            // 3=RANDOM；0 时 cursor 层在 t=0 是终止帧 ⇒ 三态都不选，见 GEOM 的 cursor 帧）。
            val prm = mapOf(
                "select" to 0f, "disable" to 0f, "repeat" to musicRepeat.toFloat(),
                "param" to screenParam.toFloat(), "count" to screenParam.toFloat(),
                "title" to screenParam.toFloat(), "page" to screenParam.toFloat(),
                "value" to screenParam.toFloat()
            )
            // ── EXTRA 页面板：**唯一**采样入口，也是 transition（show/hide/left/right）走的那条 ──
            // 每个格子都是面板里的 type=3 实例层；脚本用 `setVariable("<层名>::<变量>", v)` 逐格绑参
            // （override.nut L3245-3363 ALBUM / L4338-4422 MUSIC / L5150-5194 MOVIE / L5382-5489 MEMORY），
            // `setDisable(name,v)` 在引擎里就是 `setVariable("name::disable", v)`（motionpanel.nut:391-395）。
            // 这里只做同一件事：把变量表交给 MotionDoc，**格子 / 曲名 / 页码 / NEW / 聚焦框全部由面板画**。
            // 渲染器不再手绘任何格子，也不再对容器位移做补偿 —— 格子是面板的部件，天然跟着动画走。
            val extraVars = extraPanelVars(extraObj, screenParam, stt)
            // 「动过的格子」：这一帧该槽位的变量一旦变了（焦点进出 ⇒ `select`；
            // 滚动/翻页 ⇒ `no/comment/type/unread`）就只把**这个槽位**的实例时钟清零，
            // 其它格子的相位不动。没被动过的格子因此在同一帧一起跳（同一次面板打开时创建）。
            syncSlotResets(mdoc, extraObj, extraVars)
            val extraPrm = prm + extraPanelPrms(extraObj, screenParam, stt)
            // `t = tNow` 是**面板**的时间轴（show/hide/left/right 的过渡帧）；
            // `clock` 是**格子实例**自己的时钟（每格是独立 MotionPlayer，切到 over/press 后从自己的
            // t=0 往前播）。两者混用会让 `thumbnail/over` 的 `waku_b` 永远停在 `opa:0`。
            val parts = mdoc.partsWithVars(extraObj, stt, tNow, extraPrm, extraVars,
                clock = frameCount.toFloat(),
                // `instRoot` 只取对象名 = **跨面板状态稳定**：滚动时 normal→down_scroll 换的是
                // 面板自己的状态，同一个 bt_NN 不该重播 `over`/`out`（见 MotionDoc.curRoot）。
                instRoot = extraObj)
            // 保留**一条低频摘要**：状态/页码变化时必打一行（翻页只持续 31 帧，抽样会漏掉），
            // 其余时间每 60 帧一行心跳。这一行是 EXTRA 面板唯一的常驻日志，
            // 够用来核对"每格变量有没有进去、面板画出多少部件"（见 work/_ex7_notes.md §4）。
            val logKey = screenMotion + "/" + stt + "/" + screenParam
            // 逐帧动画取证（`--ei animdbg 1`）：把"这一帧画出来的东西"记成一行，
            // 用来量"有没有动"——模拟器上 screenrecord 与渲染抢 CPU，录出来只有 ~8 帧/秒，
            // 而渲染器自己的帧率是 ~25 帧/秒，所以逐帧数字以这条日志为准（见 work/_ex9_notes.md §2）。
            if (instDbgWanted) {
                val plates = parts.filter { it.label == "playing" }.map { f1(it.cy) }
                // 所有 `icon1`（= `bt_memory/NEW` 的图层）的 (cx, 缩放)；NEW 的跳动直接看 sx
                val news = parts.filter { it.label == "icon1" }
                    .map { f1(it.cx) + ":" + f1(it.sx) }
                val tabs = parts.filter { it.label == "backlog_on" || it.label == "backlog" }
                    .map { it.label + "@" + f1(it.cy) + "/z" + f1(it.sx) + "/o" + f1(it.opa * 255f) }
                AppLog.i("Plamemo", "animFrame f=" + frameCount + " stt=" + stt +
                        " t=" + f1(tNow) + " param=" + screenParam + " parts=" + parts.size +
                        " plates=[" + plates.joinToString(",") + "]" +
                        " new=[" + news.take(24).joinToString(",") + "]" +
                        " tab=[" + tabs.take(6).joinToString(",") + "]")
            }
            // EX302：**MEMORY 底部标题条在滚动状态里偏 1px**（用户："滑动后停止字的位置有像素偏差"）。
            // 实测（`--ei titledbg 1`，同一个 icon 0020、同一个 param 7）：
            //   `stt=normal`     → Comment@**591**,450
            //   `stt=down_scroll`→ Comment@**592**,450
            // 根因在数据：`title` 层在 `normal` 里是顶层兄弟（coord 111,178），
            // 在 `*_scroll` 里被挪到 `list_lay` 底下、坐标按父级补偿过 ⇒ 累加后多 1px。
            // 标题条不属于滚动内容，观感上应该钉住 ⇒ 统一用 `normal` 那一帧的落点。
            if (screenMotion == "pm_extra_memory") {
                val bar = parts.firstOrNull { it.label == "Comment" }
                if (bar != null) {
                    // ⚠️ EX304 修正：只在**滚动状态**钉住。EX302 原来写成"非 normal 一律钉"，
                    // 于是 `hide`（面板收起）也被钉回 591 ⇒ 说明文字不跟着面板滑走
                    // （用户 2026-11-13："memory 页面里的说明文字在关闭面板时不随着面板一起运动"；
                    //  日志 `memBar 钉住: stt=hide cx 1193.8 → 591.0` 就是它）。`show` 同理。
                    val scrolling = stt == "down_scroll" || stt == "up_scroll" ||
                        stt == "down" || stt == "up"
                    if (stt == "normal") memBarCxNormal = bar.cx
                    else if (scrolling && !memBarCxNormal.isNaN() &&
                        Math.abs(bar.cx - memBarCxNormal) > 0.01f) {
                        if (titleBarDbgN++ < 8) AppLog.i("Plamemo",
                            "memBar 钉住: stt=" + stt + " cx " + f1(bar.cx) + " → " + f1(memBarCxNormal))
                        bar.cx = memBarCxNormal
                    }
                }
            }
            // EX302 取证（`--ei titledbg 1`）：MEMORY 底部那条"格子名 + 说明"的落点。
            // 用户报"滑动停下后字有 1px 偏差" —— 先把每个状态的 (cx,cy) 打出来再动代码。
            if (titledbgWanted && screenMotion == "pm_extra_memory") {
                val bars = parts.filter {
                    it.srcLayer.contains("title") || it.label == "title" || it.label == "Comment"
                }
                AppLog.i("Plamemo", "memBar stt=" + stt + " t=" + f1(tNow) + " param=" + screenParam +
                    " n=" + parts.size + " :: " + bars.joinToString(" | ") {
                        it.srcLayer + ":" + it.label + "/" + it.tex + "/" + it.icon + "@" + f1(it.cx) + "," + f1(it.cy) +
                            " s=" + f1(it.sx) + "," + f1(it.sy) + " o=" + f1(it.opa * 255f)
                    })
            }
            if (logKey != lastExtraLog || slotDbg++ % 60 == 0) {
                lastExtraLog = logKey
                AppLog.i("Plamemo", "extraDraw pkg=" + screenMotion +
                    " obj=" + extraObj + " stt=" + stt + " param=" + screenParam +
                    " vars=" + extraVars.size + " prm=" + extraPrm.size + " parts=" + parts.size +
                    " lab=" + parts.take(16).joinToString(",") { it.label + ":" + it.tex + "/" + it.icon })
            }
            if (parts.isNotEmpty()) {
                // EX22-①：面板第一次真的画出内容 ⇒ 这时才撤掉"垫在下面的标题"（此前它当上一帧画面，
                // 避免"点一下就变黑"）。撤得太早会留空帧，撤得晚会一直看到标题透出来。
                if (pendingTitleClear) {
                    pendingTitleClear = false
                    titleState = null
                    AppLog.i("Plamemo", "extra: 面板首帧有内容 → 撤掉标题底（f=" + frameCount + "）")
                }
                if (screenDbg++ < 3) {
                    AppLog.i("Plamemo", "drawScreen(extra) " + screenMotion + " obj=" + extraObj +
                            "/" + stt + " t=" + f1(tNow) + " k=" + k + " parts=" + parts.size + " param=" + screenParam)
                }
                if (geomDump && !geomDone) dumpExtraGeom(mdoc, extraObj, stt, extraPrm, k, dyOff)
                // 合成：EXTRA 左侧标签板先画（`pm_extra_panel` 的 BG + PANEL，位置全来自它自己的数据）。
                // ⚠️ 试过反过来（标签板压在页面板之上）想让"页面板的 line_r 别盖住标签文字"，
                // 结果 BG 的 `extra_bg` 是**整屏白底**，反过来就把整个页面糊成半透明
                // （见 work/_ex12_shots/after_bgontop/music.png）⇒ 顺序维持原样。
                // B 那一半的原因与选项见 work/_ex12_notes.md §2。
                if (screenBase || extraTab >= 0) drawExtraBasePanel()
                // EX24：EXTRA 四个页面板的撤黑判据 —— 板子真的画出 ≥1/4 屏才放行（见 [COVER_READY]）
                probeLine(screenMotion, parts)   // EX28-③：页面板里若也画了长红线，同样数出来
                contentCover = drawMotionParts(screenMotion, parts, k, dyOff, 1f)
                // EX25：逐帧取证（`--ei celldbg 1`）—— 部件表在 [drawMotionParts] 里已按实际 bm 画完，
                // 这里只把"本次按下的那一格"里的部件连 `blendFor()` 结果打进日志（不读像素）
                if (cellDbg) probeCell(parts)
                // DIARY 正文页（`pm_extra_diary/diary/normal`）盖在 MEMORY 的 21 格之上：
                // 原版是「点格子 → 开正文面板」，正文面板自己带整屏 `base`（tex#000/0000 960×544），
                // 所以两张都画也不会透出格子（见 drawDiaryPage 的注释）。
                if (diaryIdx >= 0 && screenMotion == "pm_extra_memory") drawDiaryPage()
                if (extraCgTex > 0 || extraCgPending != null) drawExtraCg()
                return
            }
            // EX30 兜底：这一帧页面板**一个部件都没有**（数据/嵌套实例还没就绪，或刚好跨在换页那一拍）
            // ⇒ 以前会落下去走别的分支、最后什么都不画 = **整屏黑一帧**。60 fps 录屏实测：
            // 该帧整屏均值 1.9/255，前后两帧逐像素完全一样（`_r26ev/r29f/f0480.png`）；
            // `--ei flickdbg 1` 同时会打同帧 parts=0 + blankFrame。用户报的「开/关容器时不时闪一下」就是它。
            // 这里改成画菜单底座：宁可多露一帧菜单，也绝不留在黑屏。
            AppLog.i("Plamemo", "extra: 页面板部件为空 f=" + frameCount +
                    " motion=" + screenMotion + " st=" + stt + " → 兜底画菜单底座（不留黑帧）")
            drawExtraBasePanel()
            return
        }
        // ② EXTRA 菜单 / 存档页：整屏合成（BG + PANEL 之类）
        if (mdoc != null) {
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            // `comment` 同 [drawExtraBasePanel]：底部说明条跟着选中行（override.nut:3043）。
            // EX308：与 CONFIG 的蓝条共用 [GuideBar]（索引 → 参数值 + 过渡屏蔽）。
            tickExtraGuide()
            val prm = mapOf<String, Float>("select" to 0f, "disable" to 0f,
                "comment" to guideExtra.value)
            // EXTRA 面板的四个标签是**独立对象**（bt_album / bt_music / bt_movie / bt_diary），
            // 而 `BG/normal` 本身没有 parameterize，所以选中态只能按对象传 select。
            // 规格 §2 + 脚本 override.nut:3013-3046：选中态写 **`item_0N::select`**
            // （m_extraBg = pm_extra_panel 的 BG 层），值按 `changeCursor` 的 2/3 渐进，
            // 见 [menuSelVals]；不是"按对象传 select"。
            val itemVars = HashMap<String, Float>()
            if (screenMotion == "pm_saveload") {
                // 6 格的 hover/press 态：键是嵌套实例名 + ::select（同 EXTRA 的 item_0N::select 写法）
                for (i in 1..6) {
                    val v = slSel[i - 1]
                    if (v != null) itemVars["thumbnail_%02d::select".format(i)] = v
                }
            }
            if (screenMotion == "pm_extra_panel") {
                for (i in 1..4)
                    itemVars["item_%02d::select".format(i)] =
                        menuSelVals.getOrElse(i - 1) { 0 }.toFloat()
                syncMenuRowResets(itemVars)   // EX24：只有 select 变了的那一行重播 over/out
            }
            val selFor: Map<String, Float> = if (screenMotion == "pm_extra_panel") {
                listOf("bt_album", "bt_music", "bt_movie", "bt_diary")
                    .mapIndexed { i, n -> n to menuSelVals.getOrElse(i) { 0 }.toFloat() }.toMap()
            } else emptyMap()
            val parts = ArrayList<MotionDoc.Part>()
            val picks = ArrayList<String>()
            val pickState = HashMap<String, String>()
            if (mdoc.hasObject("BG")) picks.add("BG")
            // 面板对象只挑**一个**：pm_saveload 的 SAVE / LOAD / QUICKLOAD 是同一块屏幕的
            // 三个变体，位置完全重合；都画的话后一趟的整页底板会把前一趟的 caption 盖掉
            // （实测 caption 一直不可见）。按 mstate 挑对应的那个，取不到再退回 SAVE。
            val forcedObj = if (screenMotion == "pm_skinship") "skinship_mode" else null
            for (cand in listOfNotNull(forcedObj, st.uppercase(), "SAVE", "PANEL")) {
                if (mdoc.hasObject(cand)) { picks.add(cand); break }
            }
            // 左侧标签板（BG）的进出场：进 EXTRA 播 `BG/show`、退出播 `BG/hide`（见 [bgTick]）
            val (bst, bt) = if (screenMotion == "pm_extra_panel") bgTick() else ("normal" to 0f)
            lastStt = if (screenMotion == "pm_extra_panel") bst else "normal"; lastT = bt   // EX29
            // EX337：pm_saveload 的 LOAD/SAVE/QUICKLOAD 各有 `show`(16 帧滑入) / `normal` / `hide`(16 帧滑出)，
            // 以前固定画 `normal` ⇒ 面板"啪"一下出现、也没有退场。这里按 open/close 的时刻喂状态与 t。
            val slPhase = if (screenMotion == "pm_saveload") saveLoadPhase() else null
            for (o in picks) {
                val stt = if (slPhase != null && mdoc.stateNames(o).contains(slPhase.first)) slPhase.first
                          else if (screenMotion == "pm_extra_panel" && o == "BG") bst
                          else if (mdoc.stateNames(o).contains("normal")) "normal"
                          else mdoc.stateNames(o).firstOrNull() ?: "normal"
                pickState[o] = stt
                // 同上：`clock` 给真实帧号，否则 EXTRA 菜单里的 `over`/`out` 实例动画会冻在第 0 帧
                // EX400（用户："load/save 选中态都有呼吸态"）：选中格 `Load_thumbnail/on` 里 `save_on`
                // 的 opa 是 255→100→255（lastTime=61、loopTime=0）；以前 pm_saveload 的 clock 恒 0，
                // 实例时钟永远停在第 0 帧 ⇒ 看不到呼吸。这里给真实帧号（与 EXTRA 同一条口径）。
                val clk = if (screenMotion == "pm_extra_panel" || screenMotion == "pm_saveload")
                    frameCount.toFloat() else 0f
                val t0 = when {
                    slPhase != null && stt == slPhase.first -> slPhase.second
                    screenMotion == "pm_extra_panel" && o == "BG" -> bt
                    else -> 0f
                }
                // EX339（用户："翻页后 L/R 中间页数没变"）：分页数字是 pager 对象里的**嵌套实例**
                // （`page=3 `层 src=pager），它的 `page` 参数必须走 `layerParam` 才能进去（全局 prm 到不了嵌套）。
                // 分页数字在 **pager/bt → pager/child** 两层嵌套里，参数 `page` 挂在 **child** 那一层，
                // 所以 layerParam 的键要是 "child"（保险起见 "page"/"pager" 也一起喂）。
                val pv = screenParam.toFloat()
                val pmap = mapOf("page" to pv, "value" to pv)
                val lparam = if (screenMotion == "pm_saveload")
                    mapOf("child" to pmap, "page" to pmap, "pager" to pmap) else emptyMap()
                parts.addAll(if (itemVars.isEmpty() && lparam.isEmpty()) mdoc.parts(o, stt, t0, prm, selFor)
                             else mdoc.partsWithVars(o, stt, t0, prm, itemVars, selFor,
                                 clock = clk, instRoot = if (screenMotion == "pm_saveload") "pm_saveload/" + o else "pm_extra_panel/BG", layerParam = lparam))
            }
            // EX290：菜单态（选中了某行、还没进页面）也走同一个 ox 修正，否则那一帧的红字要比页面里偏 2px
            if (screenMotion == "pm_extra_panel") fixTabLabelOx(parts)
            if (parts.isNotEmpty()) {
                if (screenDbg++ < 3) AppLog.i("Plamemo", "drawScreen(motion) " + screenMotion + "/" + st + " objs=" + picks + " parts=" + parts.size)
                // EX447 诊断：把面板部件（label/icon/矩形）打出来，找"铺满全屏的那块底"
                if (screenPanelDbg) AppLog.i("Plamemo", "screenParts " + screenMotion + "/" + st + " :: " +
                    parts.joinToString(",") { it.label + "@" + f1(it.cx) + "," + f1(it.cy) +
                        "(" + f1(it.sx) + "," + f1(it.sy) + ")" + "/" + it.icon })
                // 逐帧取证：菜单态（② 分支）的 BG/show|hide 进度 —— 四行标签 opa 与四根横线 y
                if (instDbgWanted && screenMotion == "pm_extra_panel") {
                    val ink = parts.filter { it.label == "base" && it.tex == "tex#001" }
                        .map { f1(it.opa * 255f) }
                    val lines = parts.filter { it.tex == "tex#011" }.map { f1(it.cy) }
                    val vert = parts.filter { it.icon == "0020" }.map { f1(it.cy) }
                    AppLog.i("Plamemo", "animMenu f=" + frameCount + " bg=" + bst +
                            "@" + f1(bt) + " sel=" + extraSel + " parts=" + parts.size +
                            " ink=[" + ink.joinToString(",") + "]" +
                            " bars=" + lines.size + "[" + lines.joinToString(",") + "]" +
                            " vert=[" + vert.joinToString(",") + "]")
                }
                // EX24：EXTRA 菜单（左侧标签板是单独画的，这里只算 menu 自己的面板对象）
                contentCover = drawMotionParts(screenMotion, parts, k, dyOff, 1f)
                // 6 个槽的缩略图叠在底板之后；矩形由数据算出（见 drawSaveSlots）
                if (screenMotion == "pm_saveload") {
                    val so = picks.lastOrNull { it == "SAVE" || it == "LOAD" || it == "QUICKLOAD" }
                    if (so != null) {
                        val stt2 = pickState[so] ?: "normal"
                        val t2 = if (stt2 == "show" || stt2 == "hide") (slPhase?.second ?: 0f) else 0f
                        drawSaveSlots(mdoc, so, stt2, t2, selFor, k, dyOff)
                        // EX337：6 格的标题(16px) / 日期时间(12px)，位置取数据里的 txt01..06 / txt01_sub..06_sub
                        drawSaveSlotTexts(mdoc, so, stt2, t2, k, dyOff)
                    }
                }
                // 进 EXTRA 的 `BG/show`：等**真正画出部件**（纹理到位）的那一帧才开始计时，
                // 否则首次进入时前面几帧 parts 为空（纹理还在传），动画就白白播完了。
                if (bgPendingShow && screenMotion == "pm_extra_panel") {
                    bgPendingShow = false
                    startBgAnim("show")
                    AppLog.i("Plamemo", "extra: BG/show 从这一帧开始（f=" + frameCount + "）")
                }
                return
            }
        }
        val doc = screenDoc ?: return
        val arr = doc.optJSONObject("states")?.optJSONArray(st) ?: return
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            val tex = screenPage(p.getString(0))
            if (tex == 0) continue
            val (pw, ph) = screenPageSize[p.getString(0)] ?: (1024 to 1024)
            drawQuad(tex, pw.toFloat(), ph.toFloat(),
                p.getDouble(1).toFloat(), p.getDouble(2).toFloat(),
                p.getDouble(3).toFloat(), p.getDouble(4).toFloat(),
                p.getDouble(5).toFloat(), p.getDouble(6).toFloat(),
                p.getDouble(7).toFloat(), p.getDouble(8).toFloat(),
                1f, 1f, 1f, p.optDouble(9, 1.0).toFloat())
        }
    }

    /**
     * 几何表数据源：把面板里每个部件的**舞台矩形**打一行，算式与 [drawMotionParts] 完全一致
     *   x = (cx − ox·sx)·k、y = (cy − oy·sy)·k + dyOff、w = icon.w·sx·k、h = icon.h·sy·k
     * 其中 cx/cy 是 MotionDoc 从 JSON layer 树累加出来的中心（canvas 中心 = w/2,h/2），
     * ox/oy/w/h 来自 `source.<page>.icon.<icon>`。日志格式固定，脚本可直接抠成表：
     *   `GEOM <序号> <label> <page>/<icon> x=.. y=.. w=.. h=.. c=.. zx=.. zy=.. opa=.. bm=..`
     * 另外把 type=1 面积层（碰撞框 / 文字框）也打一遍：`GEOMAREA <实例名> <area> x/y/w/h`。
     */
    private fun dumpExtraGeom(mdoc: MotionDoc, obj: String, state: String, prm: Map<String, Float>,
                              k: Float, dyOff: Float) {
        geomDone = true
        val parts = mdoc.parts(obj, state, 0f, prm)
        AppLog.i("Plamemo", "GEOMHEAD " + screenMotion + "/" + obj + "/" + state +
                " n=" + parts.size + " k=" + k + " dyOff=" + dyOff +
                " canvas=" + mdoc.w + "x" + mdoc.h)
        for ((i, p) in parts.withIndex()) {
            val ic = mdoc.icon(p.tex, p.icon)
            if (ic == null) {
                AppLog.i("Plamemo", "GEOM $i ${p.label} ${p.tex}/${p.icon} <no icon>")
                continue
            }
            val x = (p.cx - ic.ox * p.sx) * k
            val y = (p.cy - ic.oy * p.sy) * k + dyOff
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            AppLog.i("Plamemo", "GEOM $i ${p.label} ${p.tex}/${p.icon} " +
                    "x=${f1(x)} y=${f1(y)} w=${f1(w)} h=${f1(h)} " +
                    "c=${f1(p.cx)} ${f1(p.cy)} zx=${p.sx} zy=${p.sy} opa=${f1(p.opa)} bm=${p.bm}")
        }
        for (b in mdoc.areaBoxes(obj, state, 0f, prm)) {
            AppLog.i("Plamemo", "GEOMAREA ${b.label} ${b.area} x=${f1(b.x * k)} " +
                    "y=${f1(b.y * k + dyOff)} w=${f1(b.w * k)} h=${f1(b.h * k)} opa=${f1(b.opa)}")
        }
    }

    // ---------------- EX29：开/关容器的逐帧指标（`--ei flickdbg 1`，默认关）----------------
    //
    // 用户报「开启/关闭右侧容器时会闪一下」。定位它需要**每帧**的两个数字，而不是猜：
    //   ① 这一帧画出来的是什么动画状态（`show`/`hide`/normal + 已播到第几帧 + 部件数 + 黑罩不透明度）；
    //   ② 这一帧**整屏平均亮度**（直接 glReadPixels 读刚画完的默认帧缓冲，舞台矩形 960×544@viewS）。
    // 两者打在同一行里，所以"亮度骤降的那一帧"能当场对到状态/帧号上 —— 不需要 screenrecord + 拆帧。
    // 只在开关打开时读像素，并且有帧数预算（默认 900 帧 ≈ 15 s），跑完就不读了（不影响帧率无关的部分）。
    @Volatile private var flickDbgOn = false
    @Volatile private var lumOn = false
    private var lumBudget = 0
    private var lumPrev = -1f
    private var lumAnom = 0
    @Volatile private var lastStt = ""        // 本帧真正用的状态名（drawScreen 写）
    @Volatile private var lastT = 0f          // 本帧的状态内帧号（drawScreen 写）

    /** `--ei flickdbg 1`：逐帧状态 + 整屏亮度；`lum` = 是否读像素（默认跟着 flickdbg 开） */
    fun setFlickDbg(on: Boolean, lum: Boolean = true) {
        flickDbgOn = on
        lumOn = on && lum
        lumBudget = if (lumOn) 900 else 0
        lumPrev = -1f
        lumAnom = 0
        AppLog.i("Plamemo", "flickdbg=" + on + " lum=" + lumOn + " 预算=" + lumBudget +
                " 帧（逐帧打 screenLum：均值 + 与上一帧的差 + 状态/帧号）")
    }

    /** 本帧画完后读一次舞台像素，算整屏均值（0..255），并和上一帧比差 */
    private fun screenLuminance() {
        if (!lumOn || lumBudget <= 0) return
        lumBudget--
        // EX326：读"当前目标"（FBO 模式 1:1 / 直画模式走信箱），两种模式都读本帧画完的内容
        val s = tgtS
        val w = (960 * s).toInt().coerceIn(1, 4096)
        val h = (544 * s).toInt().coerceIn(1, 4096)
        val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
        try {
            GLES20.glReadPixels(tgtX, tgtY, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "screenLum fail: " + e); lumOn = false; return
        }
        buf.rewind()
        var sum = 0L; var n = 0; var dark = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = (y * w + x) * 4
                val r = buf.get(i).toInt() and 0xFF
                val g = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                val l = (r * 30 + g * 59 + b * 11) / 100
                sum += l; n++
                if (l < 16) dark++
                x += 4
            }
            y += 4
        }
        val mean = if (n > 0) sum.toFloat() / n else 0f
        val d = if (lumPrev >= 0f) mean - lumPrev else 0f
        val anom = lumPrev >= 0f && kotlin.math.abs(d) > 40f
        if (anom) lumAnom++
        lumPrev = mean
        // EX33-④：黑帧取证 —— 屏幕真的黑了（且不是黑罩）就把"这一帧到底画了什么"补一行
        if (blackDbgOn && mean < 5f && fadeLv <= 0.01f) {
            AppLog.i("Plamemo", "blackDetail f=" + frameCount + " mean=" + f1(mean) +
                    " motion=" + screenMotion + " tab=" + extraTab + " base=" + screenBase +
                    " tried=" + screenPartsTried + " drawn=" + screenParts +
                    " cover=" + f2(contentCover) + " last=" + lastDrawInfo)
        }
        AppLog.i("Plamemo", "screenLum f=" + frameCount +
                " mean=" + f1(mean) + " d=" + f1(d) + (if (anom) " ANOM" else "") +
                " anoms=" + lumAnom + " dark%=" + f1(100f * dark / n.coerceAtLeast(1)) +
                " motion=" + screenMotion + " st=" + screenStateName + " anim=" + lastStt +
                "@" + f1(lastT) + " parts=" + screenParts + " blank=" + blankFrames +
                " fade=" + f2(fadeLv) + " hideT=" + hideTransOn + " showT=" + transOn)
    }

    /** 日志里统一 1 位小数（Locale.US，避免某些机型打出逗号小数点） */
    private fun f1(v: Float): String = String.format(java.util.Locale.US, "%.1f", v)
    private fun f2(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)

    // ================= EXTRA 面板的「内容层」（里程碑 2 / EX7 重写）=================
    /**
     * 四个包的数据模型是同一套，全部从 JSON 读出来 —— 这一节只保留**命中测试**用到的几何：
     *
     *   · 一屏 = `*_lay` 容器里挂 N 个 type=3 实例层 `bt_NN`（`src`=内容对象、`icon`=状态名）；
     *   · 每个实例层内部 = 一个带参数的状态机，格子内容全在里面：
     *       album  → `thumbnail/disable`(disable) → `thumbnail/bt`(select) → `off/on/…`
     *                → `on_parts`(no) + `new`
     *       music  → `bt_panel/bt`(disable) → `bt_panel/select`(select) → `off/on/…`
     *                → `on_parts`(no) + `playing`
     *       movie  → 同 album（`thumbnail/disable` → `bt` → `off/on/…`）
     *       memory → `bt_memory/bt`(disable) → `bt_panel/select`(select) → `off/on/…`
     *                → `base`(ontype) + `comment_lay/comment`(oncomment) + `onunread`
     *   · 槽位矩形 = `MotionDoc.areaBoxes()` 里 label=`bt_NN` 的 type=1 面积层
     *     （`thumbnail/disable`、`bt_panel/bt`、`bt_memory/bt` 都写了 `area` 面积层）。
     *
     * 【EX7】绘制不再走这里：格子由面板自己的 `bt_NN` 层画（见 `extraPanelVars`）。
     * 这里只剩**命中矩形** —— 点哪一格仍然要用数据里的面积层，不能手写坐标。
     */
    private class SlotBox(val label: String, val cx: Float, val cy: Float, val w: Float, val h: Float)

    /** 槽位表：`areaBoxes` 里 `bt_NN` 那些面积层，按 NN 数字排序（编号是数据自己的） */
    private fun slotBoxes(doc: MotionDoc, obj: String, state: String,
                          prm: Map<String, Float>, t: Float = 0f): List<SlotBox> =
        doc.areaBoxes(obj, state, t, prm)
            .filter { it.label.startsWith("bt_") }
            .sortedBy { it.label.removePrefix("bt_").toIntOrNull() ?: 999 }
            .map { SlotBox(it.label, it.x + it.w / 2f, it.y + it.h / 2f, it.w, it.h) }

    /** 调试：把 EXTRA 左侧四行标签板（`pm_extra_panel`）一起画在页面板**下面**（`--ei mbase 1`） */
    @Volatile private var screenBase = false
    fun setScreenBase(b: Boolean) { screenBase = b }

    /** 页面板 ↔ EXTRA 左侧第几行标签（album/music/movie/memory = 0..3，与 `pm_extra_panel` 的 bt_* 一致） */
    private fun extraTabOf(motion: String): Int = when (motion) {
        "pm_extra_album" -> 0
        "pm_extra_music" -> 1
        "pm_extra_movie" -> 2
        "pm_extra_memory" -> 3
        else -> -1
    }

    /**
     * 把 EXTRA 的**左侧标签板**（`pm_extra_panel` 的 `BG/normal` + `PANEL/normal`）先画一遍。
     * 为什么要它：`album/music/movie/memory` 四个页面板里都有一组 `circle_l/circle_s/line_l/line_r`
     * （`menu_外まる選択` / `menu_中丸選択` / `menu_線選択` / `menu_線選択2`），它们落在底板左边的
     * x=0..193 —— 正好是 `pm_extra_panel` 左侧标签列的横向范围。这组件是「当前选中那一行」的
     * 圈 + 下划线，原版是**标签板 + 页面板合成**的，所以只看单张页面板会像"碎片"。
     * 位置仍全部来自数据（`pm_extra_panel` 的 `BG/normal` 自己写的 coord），这里不挪一格。
     */
    /** `--ei animdbg 1` 时统计"本帧第几次画左侧标签板"（用来抓一帧画两次） */
    private var basePanelDraws = 0

    /** `--ei lbldbg 1`：逐帧打印左侧标签四行文字层的落点（cx / ox / lx / opa），排查对齐用 */
    // EX280–EX287 的 `lblShift/lblFlush/lblRedShift` 三个实验开关已在 EX289 删除：
    // 根因是帧级 `ox`（见 [drawExtraBasePanel] 里 EX289 那段），不需要任何补偿位移。
    /** EX289：`false` = 回到 EX288 的行为（帧上的 `ox/oy` 照旧当位移用）。默认 true，`--ei lblox 0` 可关。 */
    @Volatile private var lblOxFix = true
    fun setLblOxFix(b: Boolean) { lblOxFix = b }
    @Volatile private var lblDbg = false
    fun setLblDbg(b: Boolean) { lblDbg = b }
    private var lblDbgKey = ""

    // ---------------- 左侧标签板（m_extraBg）自己的进出场（EX11-B） ----------------
    //
    // 脚本侧（override.nut）：
    //   · 进 EXTRA：`ExtraMenuFunction.Init()` 里 `loadImage({chara="BG", motion=_motion})`，
    //     `_motion = "show"`（spec=="xxx" 时是 `show_win`）—— L2976-2997；
    //   · 退出 EXTRA（取消）：`shutDown()` 先 `setMotion("hide")`（页面板），再把 m_extraBg
    //     **析构后重新 loadImage({chara="BG", motion="hide"})** —— L3093-3118；
    //     调用方 `title_extra` 收到 "cancel" 后销毁 m_extraBg 回标题 —— L6663-6674。
    // 数据（pm_extra_panel.json 的 `BG` 对象）：
    //   · `show` lastTime=**24**：`レイヤ2`（竖线+四行圈）coord y 从 **−560 → 1**（t=1..16 滑下来），
    //     四行 `item_0N` 的 opa 0→255、coord x −44→−64（t=9/11/13/15 逐行淡入），`comment` t=23 才出现；
    //   · `hide` lastTime=**31**：`レイヤ2` coord y 1 → **562**（t=10..30 滑下去），`extra_bg` opa→0（t=30）；
    //   · `normal` lastTime=1（静止帧）。
    @Volatile private var bgState = "normal"
    @Volatile private var bgT0 = 0L      // EX550：UI 写 / GL 读，必须 volatile
    /** 退出 EXTRA 时先播 `BG/hide`，播完才真正回标题 */
    @Volatile private var bgExitAfterHide = false
    /** 待播 `BG/show`：**在下一帧第一次画标签板时**才开始计时（不是 setScreen 那一刻） */
    @Volatile private var bgPendingShow = false

    private fun startBgAnim(state: String) {
        // EX550：先写 t0 再改 state（否则 GL 可能看到新 state 配旧 t0=0 ⇒ 动画一帧播完）
        bgT0 = android.os.SystemClock.uptimeMillis()
        bgState = state
    }

    /**
     * 当前标签板该用哪个状态、播到第几帧。返回 (状态名, 帧)。
     * `show`/`hide` 播完自动落到 `normal`（并把 [bgExitAfterHide] 的退出落地）。
     */
    private fun bgTick(): Pair<String, Float> {
        val st = bgState
        if (st == "normal") return "normal" to 0f
        val doc = motion("pm_extra_panel")
        val len = doc?.stateLastTime("BG", st) ?: 0f
        val t = framesSince(bgT0)
        if (len > 0f && t >= len) {
            bgState = "normal"
            if (st == "hide" && bgExitAfterHide) {
                // 标签板滑出去了：这一帧之后回标题菜单（脚本 shutDown 的 hide 播完才返回 cancel）
                bgExitAfterHide = false
                // 日志里保留 "exit → title menu" 这个词（验收脚本 tools/accept_start.py:142 用它判定）
                AppLog.i("Plamemo", "extra: BG/hide 播完 → exit → title menu")
                clearScreen()
                // PC：title_extra(cancel) 先 sysSave()，**存完再**回 main_menu。
                // 所以这里只把"EXTRA 已收完"告诉宿主，由它弹 SAVING → 写 0000 → 再 setTitle。
                if (onExtraExit != null) onExtraExit!!.invoke()
                else setTitle("menu", fromExtra = true)
            }
            // **本帧仍按 `hide` 的末帧画**：若这里立刻返回 `normal`，标签列会"瞬移回来"闪一下
            // （实测 f=171 bg=normal@0.0 vert=272，正是刚才滑出去的位置）。下一帧走标题/稳态。
            return st to len
        }
        return st to t
    }

    /**
     * EX289/EX290：`bt_music` 的六帧带**帧级 `ox`**（红字 ox=2、over 灰字 ox=1），`MotionDoc` 把它当
     * "图标原点偏移"从锚点里减掉（`落笔x = cx − (originX+ox)`）⇒ 红字落 57、灰字落 59，差 2 舞台 px。
     * 数据里 `coord` 与 `ox` 是**成对增减**（编辑器拖锚点，画面不动），所以 ox 在这里只是锚点元数据。
     *
     * ⚠️ 两个绘制分支都要过这一道：
     *   · 进页面/进 EXTRA 的合成路径 → [drawExtraBasePanel]；
     *   · **EXTRA 菜单态（选中了某行但没打开界面）** → `drawScreen` 的通用合成分支（`screenMotion == "pm_extra_panel"`）。
     * 当初只加在第一个分支，于是"选中 MUSIC 但没打开界面"时红字比别处左偏 2px（用户 2026-11-13 抓到）。
     *
     * 作用域收窄到 MUSIC 那两版字模（icon 0007 灰 / 0008 红）；`--ei lblox 0` 可整体关掉对照。
     */
    private fun fixTabLabelOx(parts: List<MotionDoc.Part>) {
        if (!lblOxFix) return
        for (p in parts) if (p.hasOxy && (p.icon == "0007" || p.icon == "0008")) p.hasOxy = false
    }

    /**
     * EX308：底部蓝条（EXTRA 的四句说明 / CONFIG 的 27 条引导）**共用状态机**。
     *
     * 两边数据是两套，但**索引 → 参数**与**时序**完全同构，所以只共用这层（绘制仍各自数据驱动）：
     *   · EXTRA → `pm_extra_panel/BG` 的面板级参数 `comment`（0..3 = album/music/movie/diary），
     *     脚本 `changeCursor` 里 `m_extraBg.setVariable("comment", m_focus)`（override.nut:3043）；
     *     数据自己用 `comment_album/music/movie/diary`（各 20 帧）做淡入 ⇒ **不需要清零点**。
     *   · CONFIG → `gui_text/guide` 的参数 `guide`(0/1) + `gui_text/normal` 的参数 `type`(0..27)，
     *     脚本 `updateGuide`（override.nut:2852-2876）**先把 type/guide 清零、下一帧再喂**，
     *     这样数据 `on` 状态的滑入动画（20 帧）才会播。
     *
     * 统一的三件事：① 序号 → 参数值（`value` / `gate`）；② 序号变化时的清零点（`clearFirst`）；
     * ③ 过渡期隐藏（`visible=false` ⇒ 清 0，回到可见那一帧再喂回去）。
     */
    private class GuideBar(val tag: String, val clearFirst: Boolean) {
        /** 喂给数据的值：EXTRA = `comment`(0..3)；CONFIG = `type`(0..27) */
        var value = 0f
        /** CONFIG 专用：`guide`(0/1)。0 = 隐藏，1 = 显示并播 `gui_text/on` 的 20 帧滑入 */
        var gate = 0f
        private var shown = Int.MIN_VALUE
        private var trig = false

        fun reset() { shown = Int.MIN_VALUE; value = 0f; gate = 0f; trig = false }

        /**
         * @param visible 过渡期传 false（PC `m_guide_visible=false`）
         * @param want    这一帧该显示的序号（EXTRA 0..3 / CONFIG 1..27）
         * @return "" 没变化 / "feed" 刚喂进新值 / "clear" 转场清空 / "change" 序号变了、下一帧才喂
         *
         * EX310：**不再自己补 alpha 淡入淡出**（那是 EX309 的错误方向 —— 把数据的滑入盖掉了）。
         * 换字 = PC `updateGuide()` 的两帧顺序：先 `guide=0 type=0`，下一帧 `type=N guide=1`，
         * 之后**保持** `guide=1`，让 `gui_text/on` 自己的 20 帧跑完（文字从 x=16 滑到 6、三角闪 4 帧）。
         */
        fun tick(visible: Boolean, want: Int): String {
            if (!visible) {
                val had = value != 0f || gate != 0f
                value = 0f; gate = 0f; trig = true
                return if (had) "clear" else ""
            }
            if (want != shown) {
                shown = want
                if (!clearFirst) {
                    // EXTRA：直接喂，数据自己的 `comment_*` 状态做 20 帧交叉淡入
                    value = want.toFloat(); gate = 1f; trig = false
                    return "feed"
                }
                // CONFIG：先清零，下一帧再喂（updateGuide 2869-2875）⇒ 数据 `on` 从第 0 帧播
                value = 0f; gate = 0f; trig = true
                return "change"
            }
            if (trig && value == 0f && want != 0) {
                value = want.toFloat(); gate = 1f; trig = false
                return "feed"
            }
            return ""
        }
    }

    private fun drawExtraBasePanel() {
        val base = motion("pm_extra_panel") ?: return
        val bk = 960f / base.w
        val bd = (544f - base.h * bk) / 2f
        // 选中态 = [menuSelVals]（脚本 `changeCursor` 的 2/3 渐进值），不是"当前页"这个静态量：
        // 页面开着时左侧标签板仍然画同一批 item，值也仍然是那份（原版 m_extraBg 是独立一层，
        // 不会因为进了页面就改成 on）。见 [menuSelVals] 的注释。
        val itemVars = HashMap<String, Float>()
        for (i in 1..4) itemVars["item_%02d::select".format(i)] = menuSelVals.getOrElse(i - 1) { 0 }.toFloat()
        syncMenuRowResets(itemVars)          // EX24：只有 select 变了的那一行重播 over/out
        val selFor = emptyMap<String, Float>()
        // `comment` = 底部的说明条（`BG/normal` 的 `comment` 层 → `BG/comment`，参数 `comment` 0..3 =
        // album/music/movie/diary 四句提示）。脚本在 `changeCursor` 里写 `m_extraBg.setVariable("comment", m_focus)`
        // （override.nut:3043）—— 是**面板级**变量（不带层名前缀），所以走 prm 而不是 itemVars。
        // EX308：说明条走共用状态机（与 CONFIG 的 `guide`/`type` 同一套时序判据）。
        tickExtraGuide()
        val prm = mapOf<String, Float>(
            "select" to 0f, "disable" to 0f,
            "comment" to guideExtra.value)
        val parts = ArrayList<MotionDoc.Part>()
        val (bst, bt) = bgTick()
        for (o in listOf("BG", "PANEL")) {
            if (!base.hasObject(o)) continue
            // BG 走自己的 show/hide/normal（见 bgState），PANEL 只有一个 normal
            val stt = if (o == "BG") bst
                      else if (base.stateNames(o).contains("normal")) "normal"
                      else base.stateNames(o).firstOrNull() ?: "normal"
            // `clock` 必须给**真实帧号**：`over`(61 帧)/`out`(16 帧) 是实例自己的动画，
            // 传 0 会让它在第 0 帧冻住（灰色 `backlog` 永远盖着粉色 `backlog_on`）。
            // `instRoot` 固定成对象名：BG 的 show→normal 切换不该让四行的 `over`/`out` 重播。
            parts.addAll(base.partsWithVars(o, stt, bt, prm, itemVars, selFor,
                clock = frameCount.toFloat(), instRoot = "pm_extra_panel/BG"))
        }
        // EX288：用户要求回退 EX280–EX287 的全部**位移补偿**实验 —— 这里不做任何 cx 偏移。
        //
        // EX289（根因，见 work/_tab_report.md）：选中红字那 2px 左偏**不是字模、也不是字距**，
        // 而是帧数据里的 `ox/oy`（锚点偏移）。事实链：
        //   · 四对字模 tex#001/002、003/004、005/006、007/008 的 **alpha 位图逐像素相同**
        //     （PIL 比对 alphaDiff=0，ink 列范围也一致），同一行灰/红的 icon originX 也相同
        //     ⇒ 不存在"斜体字模左探"，任何红/灰位置差都是我们算出来的；
        //   · 整个 pm_extra_panel 只有 `bt_music` 的 6 帧带 ox：on/press 的红字 ox=2、
        //     over 的红字 ox=2、over 的灰字 ox=1 —— 其余三行一帧都没有；
        //   · [MotionDoc] 把帧上的 ox 当"图标原点偏移"（x = (cx − (icon.originX+ox)·sx)），
        //     于是 MUSIC 红字被画到 x=1、灰字 x=3：差 2 舞台 px（设备 4px），
        //     就是用户从 EX35 起反复报的"选中后左移 / 过渡错位 / 点一下跳一下"；
        //   · 数据里 `over` 灰字是 `coord=(3,0) ox=1`、`off` 灰字是 `coord=(2,0) ox=0`：
        //     coord 与 ox **成对**同增同减 = 编辑器里"拖锚点"（画面不动、锚点动）。
        //     也就是说 ox 在这四行上只是锚点元数据，**不是位移**。
        //   · PC 参考帧（960×544）逐像素验证：同一帧里 MUSIC 红字与 MOVIE 灰字的笔迹左缘
        //     **完全同列**（st_32.50 都是 x=58，前 6 列 ink 曲线同形；st_20.00 都是 x=59），
        //     即 PC 不做这个位移。
        // 所以这里把帧级 ox/oy **清掉**（不是加补偿量）：off/on/over/press/out 六个状态的文字
        // 全都落在 x=3，静态齐、过渡期只有同一点在变色（无重影）、点击/切行不跳变 —— 三条同时成立。
        // `--ei lblox 0` 关掉本修正 = 回到 EX288 行为（对照用）。
        fixTabLabelOx(parts)
        if (lblDbg) {
            // lx = **真正落笔的锚点 x** = cx − ox（ox 只在 hasOxy 时参与，见 drawMotionParts）：
            // 这一列才是"字画在哪"，比 cx 硬（红字历史上 cx 一直和灰字一样，差的是 ox）。
            val key = parts.joinToString("|") { it.label + "/" + it.tex + "/" + it.icon +
                    "@" + f1(it.cx) + "," + f1(it.cy) + " s=" + f1(it.sx) + " o=" + f1(it.opa) +
                    " ox=" + f1(it.ox) + " lx=" + f1(it.cx - (if (it.hasOxy) it.ox else 0f) * it.sx) }
            if (key != lblDbgKey) {
                lblDbgKey = key
                AppLog.i("Plamemo", "extra: label dbg bg=" + bst + "@" + f1(bt) + " base=" + base.w + "x" + base.h +
                        " bk=" + f1(bk) + " bd=" + f1(bd) + " :: " + key)
            }
        }
        if (parts.isNotEmpty()) {
            // 逐帧取证：左侧四行选中态动画（`bt_album/over|out` 的 `backlog`/`backlog_on`/
            // `外まる選択`/`中丸選択`）。见 work/_ex9_notes.md §1。
            if (instDbgWanted) {
                val tb = parts.filter {
                    it.label == "backlog" || it.label == "backlog_on" ||
                            it.label == "外まる選択" || it.label == "中丸選択"
                }.map { it.label + "@z" + f1(it.opa * 255f) + "/s" + f1(it.sx) + ",y" + f1(it.cy) }
                // `n` = 本帧第几次画左侧标签板（EX10 修的"关闭那一帧画两次"就是它暴露的）
                basePanelDraws++
                // `BG/show|hide` 的逐帧证据：四行标签的 opa（`tex#001/base`，t=9/11/13/15 逐行淡入）
                // 与四根横线 `tex#011/0011` 的 y（容器 `レイヤ2` 从 -560 滑到 1）
                val ink = parts.filter { it.label == "base" && it.tex == "tex#001" }
                    .map { f1(it.opa * 255f) }
                val lines = parts.filter { it.tex == "tex#011" }.map { f1(it.cy) }
                AppLog.i("Plamemo", "animTab f=" + frameCount + " n=" + basePanelDraws +
                        " bg=" + bst + "@" + f1(bt) + " motion=" + screenMotion + " sel=" + extraSel +
                        " vals=" + menuSelVals.joinToString(",") +
                        " ink=[" + ink.joinToString(",") + "] linesY=[" + lines.joinToString(",") + "] " +
                        tb.joinToString(" | "))
            }
            // EX35-①：左侧四行"选中变红字"的位置，在**数据侧**解决，这里不改坐标：
            //   `pm_extra_panel` 的 `bt_<行>/on|over|press` 里红色副本 `backlog_on`(tex#008) 原本 coord=(4,0)，
            //   而灰字 `base`(tex#007) 是 (2,0)；两张图 ink 逐像素相同（110×22 / 1544px / 质心 53.89 / origin(-1,11)）
            //   ⇒ 红字被画右 2 px（手机 2x 下 4 屏幕 px，用户实测可见）。
            //   已把 on|over|press 三个状态里那层的 coord 从 [4,0] 改成 [2,0]（assets 与 assets_lite 同步）。
            //   为什么不在这里 p.cx -= 2f：`out`(16 帧) 里的红字本来就是 (2,0)，一刀切会让淡出那一拍再左移 2 px。
            // 不单独打日志：EXTRA 唯一的常驻摘要就是 `extraDraw`（含 tab/parts），这里再打一条是重复。
            probeLine("base", parts)          // EX28-③：`--ei linedbg 1` 时数一遍长红线（默认不跑）
            drawMotionParts("pm_extra_panel", parts, bk, bd, 1f)
        }
    }

    // ===== 游戏自己的内容配置包（`assets/config/`，FreeMote 解包 config 包得到）=====
    /**
     * 四个 EXTRA 面板的**内容顺序**不在 motion 包里，而在配置包：
     *   · `cgmode.json`     `{"0":{"list":[[组号,"PM_EV001A","PM_EV001B"],…]}}` → ALBUM 的 89 组
     *     （组 = 一个格子；组内 A/B/C 是同一格可翻的变体，`filelist.json` 的 184 条是二手清单，少了 1 条）；
     *   · `musicmode.json`  52 首 BGM 的顺序（`PM_BGM048` 夹在 044 之后，还有 044a/044b 两个变体）；
     *   · `moviemode.json`  8 项 `["op","PM_MV001",…]` → MOVIE 的 9 格前 8 格；
     *   · `replaymode.json` `{"0":{"list":[[id,"PM1-01.txt","*diary_PM1-01"],…]}}` → MEMORY 的 81 条。
     * 面板自己的 `*_on_parts` 帧只负责**缩略图长什么样**；顺序、页数、解没解锁都以这里为准。
     */
    private val configCache = HashMap<String, Any>()

    /** `assets/config/<name>.json` 的原文（顶层可能是数组也可能是对象，两种都要认） */
    private fun configText(name: String): String? {
        (configCache["T/" + name] as? String)?.let { return it }
        val s = runCatching {
            assets.open("config/" + name + ".json").bufferedReader().use { it.readText() }
        }.getOrNull()
        if (s != null) {
            configCache["T/" + name] = s
            AppLog.i("Plamemo", "config " + name + ".json " + s.length + " chars")
        } else {
            AppLog.i("Plamemo", "config " + name + ".json <missing>")
        }
        return s
    }

    /** `musicmode` / `moviemode`：顶层是扁平名字数组 */
    @Suppress("UNCHECKED_CAST")
    private fun configList(name: String): List<String> {
        (configCache["L/" + name] as? List<String>)?.let { return it }
        val s = configText(name)?.trim() ?: return emptyList()
        val out = ArrayList<String>()
        if (s.startsWith("[")) {
            val a = org.json.JSONArray(s)
            for (i in 0 until a.length()) out.add(a.optString(i))
        } else {
            val j = org.json.JSONObject(s)
            for (k in j.keys()) {
                val a = j.optJSONArray(k) ?: continue
                for (i in 0 until a.length()) out.add(a.optString(i))
            }
        }
        configCache["L/" + name] = out
        return out
    }

    /** `cgmode` / `replaymode`：`{"0":{"list":[[组号, 名字…],…]}}` → 每组去掉组号的字符串表 */
    @Suppress("UNCHECKED_CAST")
    private fun configGroups(name: String): List<List<String>> {
        (configCache["G/" + name] as? List<List<String>>)?.let { return it }
        val s = configText(name)?.trim() ?: return emptyList()
        val out = ArrayList<List<String>>()
        val j = runCatching { org.json.JSONObject(s) }.getOrNull() ?: return emptyList()
        val sec = j.optJSONObject("0") ?: j
        val list = sec.optJSONArray("list")
        if (list != null) for (i in 0 until list.length()) {
            val e = list.optJSONArray(i) ?: continue
            val g = ArrayList<String>()
            for (k in 1 until e.length()) g.add(e.optString(k))    // [0] 是组号 / 场景 id
            out.add(g)
        }
        configCache["G/" + name] = out
        return out
    }

    /**
     * `cgmode` / `replaymode` 每条列表项的 **[0] 位（组号）**。
     *
     * 为什么单独要它：`configGroups()` 故意丢掉 [0]（那是组号/场景 id，不是文件名），
     * 但 MEMORY 的格子标题/类型图标正是从它算出来的 ——
     * `selectType(n) = cgmodelist[n][0] / 1000`、`selectComment(n) = cgmodelist[n][0] % 1000`
     * （override.nut L5510-5522，数据里 4001→type 4 + comment 1、1002→type 1 + comment 2）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun configIds(name: String): List<Int> {
        (configCache["I/" + name] as? List<Int>)?.let { return it }
        val s = configText(name)?.trim() ?: return emptyList()
        val out = ArrayList<Int>()
        val j = runCatching { org.json.JSONObject(s) }.getOrNull() ?: return emptyList()
        val sec = j.optJSONObject("0") ?: j
        val list = sec.optJSONArray("list")
        if (list != null) for (i in 0 until list.length()) {
            val e = list.optJSONArray(i) ?: continue
            out.add(e.optInt(0, 0))
        }
        configCache["I/" + name] = out
        return out
    }

    /**
     * 面板的点击：按 y 落在哪一行判断。
     * 以前这里是手写的 `91 + 47*i`（圆心 y）—— 里程碑 3 起改成**数据矩形**：
     * 行矩形取 [extraTabRowRects]，与 [extraHit] 用的是同一张表。
     */
    fun screenRow(x: Float, y: Float): String? {
        // 只有 EXTRA 菜单（pm_extra_panel）才有这 4 行；四个内部面板不是按行点的，
        // 不管住的话存档页/相册页的点击会被误派发到 GalleryActivity。
        if (screenStateName == null || screenMotion != "pm_extra_panel") return null
        val rows = extraTabRowRects()
        for (i in EXTRA_TAB_NAMES.indices) {
            val r = rows.getOrNull(i) ?: continue
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return EXTRA_TAB_NAMES[i]
        }
        return null
    }

    // ============================================================================
    // EXTRA 交互（里程碑 3）：进菜单 / 点左侧标签 / 翻页 / 点格子 / 看 CG / 返回
    //
    // 这一节里**没有任何手写坐标**：所有矩形都从 `pm_extra_panel` / `pm_extra_*` 的
    // `MotionDoc.areaBoxes()`（type=1 面积层）与 `parts()`（叶子部件 + `source.*.icon`）算出来。
    //
    // 【里程碑 4 更正】上一版这里有一个 `extraPagerRects()`，用「页码条 4 个 digit + slash 的
    // 绘制矩形求并集、按 slash 中心切左右半」当 ALBUM 的上一页/下一页命中区 —— 那是**猜的**：
    //   · `pm_extra_album.psb.json` 的 `motioninfo` 里**只有 9 个格子按钮**（`bt_00..bt_08` →
    //     `playCg(n)`）+ 一个 `cancel` 按钮，**没有任何 prev / next 按钮**；
    //   · `album/normal` 渲染出来的 28 个部件里也没有 L / R 箭头（GEOM 表里只有 digit/slash/cell）；
    //   · 画面上那个「L ◀ 01/10 ▶ R」胶囊是**图集底板 `album#001/album_win` 里烘死的装饰**（745×471
    //     整窗，见 `assets/motion/pm_extra_album/album#001-texture.png`）。
    // ⇒ 已删除。脚本侧的翻页输入只有两种：**键盘 key 512/256** 与 **`FlickControl(120)` 横甩**
    //   （override.nut:3171 / 3375-3402 / 3407-3441）；MUSIC/MEMORY 是 key 64/128 +
    //   `SwipeControl(60/80)` 竖滑（4306 / 5345 / 6017-6247）；DIARY 正文是 key 512/256 +
    //   `FlickControl(120)`（5722 / 5790-5848 / 5851-5904）。见 [extraSwipe] / [extraNav]。
    // ============================================================================

    /** 左侧四行的名字（只用于派发，不参与几何） */
    private val EXTRA_TAB_NAMES = arrayOf("album", "music", "movie", "diary")

    /** 左侧四行 ↔ 页面板包名（第 4 行 DIARY 的面板是 `pm_extra_memory`，与 milestone 2 一致） */
    private val EXTRA_TAB_PKG = arrayOf(
        "pm_extra_album", "pm_extra_music", "pm_extra_movie", "pm_extra_memory"
    )

    /**
     * -1 = 只在 EXTRA 菜单（左侧标签板）；0..3 = 已进入某一页（标签板 + 页面板合成）。
     * 【EX7】`albumSelfDraw` 这个"手绘格子"开关已删除：格子一律由面板自己画。
     */
    /** 上次拖动滚动的时刻（节流用：14 帧 ≈ 233 ms 一行） */
    private var lastDragScrollMs = 0L

    @Volatile private var extraTab = -1

    /** MUSIC 的「变量摘要」日志只在 (pos, sel, focus) 变化时打一行，避免每帧刷屏 */
    private var lastMusicVarsLog = ""
    /** EX46-①：5 个槽的 `select` 值，变了才打一行（用来证明"停播不动 select"） */
    private var lastMusicSelLog = ""

    /**
     * EX33：`--ei musicdbg 1` 的逐帧取证 —— MUSIC 页每帧把
     * （滚动位置 param / 格内焦点 pageFocus / 播放行 musicSel / 5 个槽的 select）打一行。
     * 只有"逐帧"才能看出"选中先跳到第一行、然后才落到目标行"这种两拍：变量摘要日志是
     * **变化即打**，两次变化之间隔了几帧它不记。
     */
    @Volatile private var musicDbgOn = false
    fun setMusicDbg(b: Boolean) { musicDbgOn = b }

    /**
     * 页面内的**格内焦点**（页局部下标，0 基；MUSIC 0..4、MEMORY 0..20）。
     *
     * 原版这个量叫 `m_focus`，**由引擎维护**：`MotionPanel.moveCursor`（motionpanel.nut:4581-4639）
     * 按 `motioninfo` 的 `columns/rows`（pm_extra_music/pm_extra_memory 各写 1×5 / 7×3）
     * 换格，`setMotionFocus` 再回调脚本的 `FocusChange(old,focus)`（override.nut:4566-4569 MUSIC、
     * 5580-5595 MEMORY）写回 `m_focus`。脚本**只读**它，两处：
     *   · MUSIC  `case 64` 要求 `m_focus < m_colmuns*1`、`case 128` 要求 `m_focus >= m_colmuns*(m_rows-1)`
     *            （override.nut:4434 / 4451）；
     *   · MEMORY `case 64` 同理（L5534）、`case 128` 同理（L5551）。
     * 也就是说**方向键先挪格内焦点，焦点到了顶行/底行才滚一页**。
     *
     * 本渲染器没有独立的格内光标层，所以只建模「焦点落在哪一格」这一个量：
     *   · 点格 → 焦点落在该格（引擎 onPress → moveCursor/鼠标焦点）；
     *   · 方向键在**非边缘行** → 只挪焦点（引擎 moveCursor 那一步）；
     *   · 到了边缘行 → 才滚（脚本条件原样）。
     * 它同时也是 `select` 变量的来源（引擎 `setSelect`：onInit→`enterFlag?1:0`、onEnter→2，
     * motionpanel.nut:860-862 / 892-900）—— 原版打开面板就 `setMotionFocus(m_focus=0)`
     * （MUSIC override.nut:4365、MEMORY L5423），所以第 1 格从一开始就是「选中」态。
     * 参考帧 `work/_rec_extra_tmp/st_20.00.png`（原版 MUSIC，第 1 行高亮）与
     * `st_45.30.png`（原版 DIARY，第 1 格带 cursor）就是这个状态。
     */
    @Volatile private var pageFocus = 0
    fun extraPageFocus(): Int = pageFocus

    /**
     * 页面内每个**槽位**（`bt_NN` 层）的 `select` 值 —— 下标 = 槽位号：
     *   · MUSIC  `bt_01..bt_05` → 下标 0..4（层名 = `bt_%02d`(下标+1)）
     *   · MEMORY `bt_00..bt_20` → 下标 0..20（层名 = `bt_%02d`(下标)）
     * 值沿用同一套编码（0=off 1=on 2=over 3=out 4=press，见 [menuSelVals] 的出处）。
     *
     * 为什么按**槽位**存、而不是按条目下标存：`bt_NN` 是按钮本身，它的 `select` 跟着按钮走；
     * 滚动只改 `no`/`disable`（脚本 `setupPanel` 从头到尾没写过 `select`，
     * override.nut:4338-4422 / 5382-5476），所以滚一页之后"同一格还是选中态"。
     *
     * 引擎写值的地方（motionpanel.nut）：`onEnter → setSelect(2)`（L892-900）、
     * `onLeave → setSelect(3)`（L902-910）、`onPress → setSelect(4,1)`（L1206-1217）、
     * `onInit → setSelect(enterFlag?1:0)`（L860-862）。
     * 我们用 2/3 这两个**有动画**的值（各包 lastTime 见 work/_ex9_notes.md §1 的表）。
     */
    private val slotSel = IntArray(28)

    /**
     * 格内焦点换到 [focus]（页局部槽位号），并把 `select` 按引擎的顺序挪过去：
     * 旧焦点（值为 1/2）→ 3（`out`，褪色），新焦点 → 2（`over`，淡入 + 圆圈弹出）。
     * `focus = -1` 只清旧值（离焦）。
     *
     * @param instantOld **点格子**时用 true：旧焦点直接从 2/1 落到 **0(off)**，不播 `out`(16 帧)。
     *
     * EX34-②（用户："点某一行开始播放的瞬间，选中先是第 1 行，然后才回到所点的行"）：
     *   · 引擎的顺序是 `onLeave → setSelect(3)`（motionpanel.nut:902-910）再 `onEnter → setSelect(2)`，
     *     我们照抄 ⇒ 旧槽位要播 **16 帧** `out`，而 `out` 的 t=0 是**满亮的 0011 高亮**
     *     （`bt_panel/out`：`panel2`=0011 `opa` 255 → t=15 才 0）⇒ 点下去那 0.27 s 里，
     *     **上一个焦点行仍然是"选中"的样子**，新行同时只有 press 的白闪。
     *   · PC 上不会看到这个：焦点跟着鼠标 hover 走（`updateFocus`），点之前 `out` 早就播完了；
     *     手机没有 hover，焦点只在按下那一刻才移 ⇒ 旧行那 16 帧的 `out` 是**移动端才有的假象**。
     *   · 而面板一打开 `resetCellFocus(0)` 就把焦点放在**第 1 槽**（引擎 `setMotionFocus(m_focus=0)`），
     *     所以"旧行"几乎总是**第 1 行** —— 这正是用户描述的那一帧画面。
     * ⇒ 点格子这条路径直接置 0，键盘/滚动那条路径（[extraNav]）保持脚本的 `out`。
     */
    private fun applyCellFocus(focus: Int, instantOld: Boolean = false) {
        for (i in slotSel.indices) {
            val v = slotSel[i]
            // EX46-①：**4（press）也要一起收**。MUSIC 点过一行之后（见 [tickPress]）那一格会
            // 停在 4（= 原版 onPress 之后不再改 select 的状态），换焦点时必须把它收成 0/out，
            // 否则上一行会一直亮着"高亮底板"。
            if (v == 1 || v == 2 || v == 4) slotSel[i] = if (instantOld) 0 else 3
        }
        if (focus in slotSel.indices) slotSel[focus] = 2
    }

    /** 点格时把格内焦点挪过去（返回的 i 是页局部下标，与 `bt_NN` 编号同一套） */
    fun extraSetPageFocus(i: Int) {
        if (i < 0 || i == pageFocus) return
        pageFocus = i
        // EX34-②：点格子 = 焦点**直接搬过去**（旧槽位不播 `out`），见 [applyCellFocus] 的 instantOld
        applyCellFocus(i, instantOld = true)
        AppLog.i("Plamemo", "extra: cell focus=" + i + " (tap, 旧槽位直接 off) slotSel=" +
                slotSel.take(if (extraTab == 1) 6 else 21).joinToString(","))
    }

    /** 换页/进面板时清空格内选中态（等价于引擎重建那批按钮） */
    private fun resetCellFocus(focus: Int = 0) {
        // EX34-② 取证：**正在播放时**若还有谁把焦点归零，日志里会直接看到这一行（f= 是逻辑帧号）。
        // 正常路径（点行播放）不该出现它；出现就说明那条路径需要修，别再靠猜。
        if (musicSel >= 0) AppLog.i("Plamemo",
                "extra: resetCellFocus(" + focus + ") 时正在播放 idx=" + musicSel + "（f=" + frameCount + "）")
        // EX24：换页/重开面板时把没闪完的 press 丢掉（否则 select=4 会落到新页同号格子上）
        pressSlot = -1; pressFrame0 = -1; pressThen = null
        java.util.Arrays.fill(slotSel, 0)
        pageFocus = focus.coerceAtLeast(0)
        if (pageFocus in slotSel.indices) slotSel[pageFocus] = 2
        val doc = motion(screenMotion)
        doc?.resetInstances()
        // ⚠️ EX24：**不要**再 `motion("pm_extra_panel")?.resetInstances()`。
        // 左侧标签板（脚本里的 `m_extraBg`）是**常驻一层**，`goExtra` 只改它的 `item_0N::select`，
        // 不动其它行；整棵树一起重置会把早就 `out` 完的旧行拉回 t=0（`backlog_on` opa 又是 255）
        // = 满红一帧再淡出 ⇒ 用户报的"打开页面时其他选项也变红一闪"。
        // 逐行的时钟改由 [syncMenuRowResets] 按 select 变化重置。
        slotSig.clear()                     // 新面板 ⇒ 槽位签名重新建立（首帧不当作"变化"）
    }

    /**
     * 左侧四行的**逐行**实例时钟（EX24）。
     *
     * 引擎里"换选中行"= 对那两个按钮 `setVariable("item_0N::select", v)`（`changeCursor`，
     * override.nut:3042）⇒ 该按钮自己的 MotionPlayer 从新状态的 t=0 开始播：
     * `pm_extra_panel.json` 的 `bt_album/over` 61 帧（`backlog_on`=tex#002/0002 红字 opa 0→255，
     * t=0..15 淡入）、`bt_album/out` 16 帧（同一张红字 opa 255→0，t=0..15 淡出）。
     * ⇒ **只有 select 变了的那一行**需要把实例时钟归零，其它行相位不动。
     */
    private val menuRowSel = IntArray(4) { -1 }

    private fun syncMenuRowResets(itemVars: Map<String, Float>) {
        val doc = motion("pm_extra_panel") ?: return
        for (i in 0 until 4) {
            val nm = "item_%02d".format(i + 1)
            val v = itemVars[nm + "::select"]?.toInt() ?: 0
            val old = menuRowSel[i]
            menuRowSel[i] = v
            if (old >= 0 && old != v) doc.resetInstancesUnder(nm)
        }
    }

    /**
     * 逐帧比对**每个槽位**的变量签名，变了就只重置该槽位的实例时钟（[MotionDoc.resetInstancesUnder]）。
     *
     * 为什么用"变量签名"当判据：脚本对格子只做 `setVariable(...)`（`no/type/comment/unread/disable`
     * 见 override.nut L5382-5476，`select` 见 motionpanel.nut:849-910）—— **变量变了 = 这一格被动过**。
     * 于是三种情况自动都覆盖：点/移焦点（`select` 变）、滚动换行（`no/type/comment` 变）、
     * 进过日记导致未读位变（`unread` 变）。没变的格子签名不变 ⇒ 实例时钟继续走 ⇒ 相位保持。
     */
    private fun syncSlotResets(doc: MotionDoc, extraObj: String, vars: Map<String, Float>) {
        if (vars.isEmpty()) return
        val bySlot = HashMap<String, StringBuilder>()
        for ((k, v) in vars) {
            val i = k.indexOf("::")
            if (i <= 0) continue
            val label = k.substring(0, i)
            if (!label.startsWith("bt_")) continue
            // EX46-①：**`playing` 不参与"这一格被动过"的判据**。
            //
            // 出处（数据的变量归属）：`bt_NN::playing` 喂的是 `bt_panel/select` 里那条独立的
            // `playing` 子层（`bt_panel/playing`：0002=‖ / 0003=♪ / nowplaying 81 帧循环），
            // 它与同一格里的 `select`（off/on/over/out/press）、曲名 `on_parts` 是**并列**的
            // 两个 MotionPlayer。脚本对它们的写入也分开：`setPlayingIcon()/cleanUpIcon()`
            // 只写 `playing`（override.nut:4638-4672），`setMotionFocus → setSelect` 只写
            // `select`（motionpanel.nut:849-910）。
            //
            // 旧行为：`playing` 1↔0 也进签名 ⇒ 每次起播/停播都把**整格**的实例时钟清掉
            // （resetInstancesUnder(label)），于是：① `over`/`press` 从 t=0 重播
            // （over 的 t=0 是满亮 255，会"跳一下"）；② `on_parts` 回到 t=0 —— 而
            // on_parts 的**第 0 帧是空的**（无 content），曲名会消失一帧再回来 ⇒ 用户看到的
            // "暂停/停止时选中框会闪"（同曲再点停止、关页暂停 BGM 回来、BGM 解码间隙 都会命中）。
            // 现在只有 `select`/`no`/`type`/`comment`/`unread`/`disable` 这些**同一格的内容变化**
            // 才重置；♪ 那棵子树自己按"内容变了就归零"走（MotionDoc.instanceClock 的 InstKey），
            // 不需要这一步。
            if (k.length > i + 2 && k.substring(i + 2) == "playing") continue
            val sb = bySlot.getOrPut(label) { StringBuilder() }
            sb.append(k, i + 2, k.length).append('=').append(v).append(';')
        }
        for ((label, sb) in bySlot) {
            val key = extraObj + "/" + label
            val sig = sb.toString()
            if (slotSig[key] != sig) {
                val first = slotSig.put(key, sig) == null
                // 首帧只是建立基线（面板刚开，实例本来就要从 0 起），不算"动过"
                if (!first) {
                    doc.resetInstancesUnder(label)
                    if (instDbgWanted) AppLog.i("Plamemo",
                        "slotChange " + key + " " + sig)
                }
            }
        }
    }

    /**
     * 槽位变量签名缓存（key = 对象名/层名）。
     *
     * EX48-②：与 MotionDoc.instStart 同一类问题 —— GL 线程每帧 get/put（[syncSlotResets]），
     * 主线程在 [resetCellFocus] / [extraEnterMenu] 里 clear()，普通 HashMap 会 CME。改并发容器。
     */
    private val slotSig = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 已经进过正文页的回想下标（`setArraySystemFlag("diary", n, 1, 1)`，override.nut L5950） */
    private val diarySeen = HashSet<Int>()

    /**
     * 全局 `::allSeen`（脚本里真有的那个全局量）：
     * `isCgOpen` / `isMusicOpen` / `isMovieOpen` 都写成 `::allSeen || <正常判据>`
     * （override.nut L3612、L4921、L4990）。打开它等于"图鉴 / 回想 / 音乐全解锁"，
     * 用于截图对位与验收（默认关 —— 未读状态才是新开档的真实表现）。
     */
    @Volatile private var allSeen = false
    fun setAllSeen(b: Boolean) { allSeen = b }
    fun isAllSeen(): Boolean = allSeen

    // 入场 / 翻页过渡（数据里的 `show` 状态，31 帧）
    @Volatile private var transOn = false
    private var transT0 = 0L

    // 全屏看 CG（里程碑 3 只做「打开一张图 + 返回」）
    @Volatile private var extraCgTex = 0
    private var extraCgW = 1
    private var extraCgH = 1
    private var extraCgPending: android.graphics.Bitmap? = null
    @Volatile private var extraCgClear = false
    /**
     * EX278：CG 鉴赏的缩放/平移（PC `MyCGViewFunction`，override.nut:3899-4019）：
     * `m_scale` 初始 1.0，范围 **0.1..5.0**（`zoomin` 每次 −0.1、`zoomout` +0.1），
     * 平移量由 `checkPosition()` 夹在"图比屏幕大的那一部分"里（图小时不许拖）。
     * 触屏映射：双指捏合=缩放、单指拖动=平移（仅放大后）、双击/点按=复位。
     */
    @Volatile private var extraCgScale = 1f
    /** 调试（`--ei cgzoom 200`）：CG 打开时的初始缩放百分比，用来截图/回归（捏合没法用 adb 模拟） */
    @Volatile private var extraCgDebugScale = 1f
    fun setExtraCgDebugScale(s: Float) { if (s.isFinite() && s > 0f) extraCgDebugScale = s }
    @Volatile private var extraCgPanX = 0f
    @Volatile private var extraCgPanY = 0f

    /** 当前缩放读数（日志用） */
    fun extraCgScaleText(): String = String.format(java.util.Locale.US, "%.2f pan=%.0f,%.0f", extraCgScale, extraCgPanX, extraCgPanY)

    /**
     * EX279：当前缩放下，图是否**真的比舞台宽/高**（= 那一个方向可平移）。
     * 只有可平移的方向才拦"横甩换变体"；**缩小时图比屏幕小，横甩照旧换变体**（用户 2026-11-12 要求）。
     */
    fun extraCgCanPanX(): Boolean = extraCgW * extraCgScale > 960f + 0.5f
    fun extraCgCanPanY(): Boolean = extraCgH * extraCgScale > 544f + 0.5f

    /** 当前是否处于"放大/平移过"的状态（点按要复位而不是关闭） */
    fun extraCgZoomed(): Boolean =
        kotlin.math.abs(extraCgScale - 1f) > 0.01f ||
        kotlin.math.abs(extraCgPanX) > 0.5f || kotlin.math.abs(extraCgPanY) > 0.5f

    /** 缩放（factor>1 放大）。夹在 PC 的 0.1..5.0，并把平移量重新夹回边界内。 */
    fun extraCgZoom(factor: Float) {
        if (extraCgTex <= 0 && extraCgPending == null) return
        var s = extraCgScale * factor
        if (!s.isFinite()) return
        s = s.coerceIn(0.1f, 5.0f)
        extraCgScale = s
        clampExtraCgPan()
    }

    /** 平移（舞台 px，跟随手指方向）。 */
    fun extraCgPan(dx: Float, dy: Float) {
        if (extraCgTex <= 0 && extraCgPending == null) return
        extraCgPanX += dx
        extraCgPanY += dy
        clampExtraCgPan()
    }

    /** 复位（PC `initialize()`：scale=1、move=0、重摆位置）。日志带复位前的读数，放大/缩小都走这里。 */
    fun extraCgResetView() {
        val was = extraCgScaleText()
        val kind = when {
            extraCgScale > 1.01f -> "放大"
            extraCgScale < 0.99f -> "缩小"
            else -> "仅平移"
        }
        extraCgScale = 1f
        extraCgPanX = 0f
        extraCgPanY = 0f
        AppLog.i("Plamemo", "extra: cg reset view（之前 " + kind + " " + was + " → scale=1, pan=0）")
    }

    /** 平移夹取：只允许拖出"图超出屏幕的那一半"，图比屏幕小就归零（PC checkPosition 的等价实现） */
    private fun clampExtraCgPan() {
        val iw = (extraCgW.toFloat() * extraCgScale).coerceAtLeast(1f)
        val ih = (extraCgH.toFloat() * extraCgScale).coerceAtLeast(1f)
        val maxX = ((iw - 960f) / 2f).coerceAtLeast(0f)
        val maxY = ((ih - 544f) / 2f).coerceAtLeast(0f)
        extraCgPanX = extraCgPanX.coerceIn(-maxX, maxX)
        extraCgPanY = extraCgPanY.coerceIn(-maxY, maxY)
    }
    @Volatile private var extraCgName: String? = null

    fun extraCgName(): String? = extraCgName

    /** 当前页下标（-1 = EXTRA 菜单；0..3 = album/music/movie/diary） */
    fun extraTabIndex(): Int = extraTab

    // ---- MILESTONE 4：MUSIC 选中态 / DIARY 正文页 / 13 帧防误触 ----

    /**
     * MUSIC 当前选中曲目（**绝对下标**，0..51；-1 = 还没点过）。
     * 脚本侧同一个状态是 `this.m_no = n`（override.nut:4608，`n = focus + m_pos*m_colmuns`），
     * 播放走 `selectMusic(n)` + `playMusic()`。这里只记下标 + 高亮，播放由 MainActivity 调。
     */
    @Volatile private var musicSel = -1
    /** EX292：♪NOW PLAYING 的循环周期（帧）。<=0 = 用数据；`--ei nploop N` 可覆盖（推给 MotionDoc） */
    @Volatile var nowPlayingLoop = -1f
    /** 调试（`--ei musicforce 1`）：把"正在播放"强行点亮，用来截图/回归 ♪NOW PLAYING（免去真放音） */
    @Volatile var musicForce = false
    /**
     * MUSIC 播放模式（PC `MyMusicModeFunction.musicRepeat`）：0=不循环、1=全部循环、
     * 2=单曲循环、3=随机。PC 每次打开 MUSIC 都是新对象、初值 0；这里由 MainActivity 在进页时重置。
     */
    @Volatile private var musicRepeat = 0
    fun extraMusicSel(): Int = musicSel
    fun extraMusicRepeat(): Int = musicRepeat
    fun extraMusicRepeatSet(mode: Int) {
        musicRepeat = mode.coerceIn(0, 3)
        AppLog.i("Plamemo", "extra: music repeat = " + musicRepeat + "（0=off 1=all 2=single 3=random）")
    }
    /**
     * 停止播放并清掉 ♪ 标记（EX43）。出处：脚本 `playMusic()`（override.nut:4622-4636）——
     * 点的是**正在播的那一首**时走 `this.stopMusic()`，然后 `cleanUpIcon()`（4616-4619）。
     * `musicSel = -1` 让 `bt_%02d::playing` 全部回 0（数据里就是那句话）。
     */
    fun extraMusicStop() {
        musicSel = -1
        // EX44：把 ♪ 那棵子树的实例时钟也清掉 —— playing 由 1 变 0 时 bt_panel/playing 的
        // nowplaying 层会因为"t=0 帧没有 content"而消失（见 playing 变量的注释），
        // 但实例时钟是按"路径+内容"记的（MotionDoc.instanceClock）：不清的话下次再播会从
        // 上次停下的相位接着跳，而引擎是把那棵子播放器**重新创建**（t 从 0 起）。
        motion("pm_extra_music")?.resetInstancesUnder("playing")
        AppLog.i("Plamemo", "extra: music stop（同一首再点 → stopMusic + cleanUpIcon，脚本 4626-4629）")
    }

    /** 第 abs 首的 BGM 名（给 MainActivity 的自动接播用） */
    fun extraMusicName(abs: Int): String? = configList("musicmode").getOrNull(abs)

    /**
     * PC 的 `nextMusic()` / `randomMusic()`（override.nut:4795/4823）：
     * 1=全部循环 → 下一首未锁曲；3=随机 → 随一首未锁曲（避开当前）；只有 1 首可播时重播当前。
     * 同时把页码/焦点滚到目标行（PC 的 `selectMusic(n)` + `m_update`）。
     */
    fun extraMusicAutoNext(random: Boolean): Int {
        val list = configList("musicmode")
        val n = list.size
        if (n <= 0) return -1
        val cur = if (musicSel in 0 until n) musicSel else 0
        val open = (0 until n).filter { musicOpen(list[it]) }
        if (open.isEmpty()) return -1
        val candidates = open.filter { it != cur }
        val next = when {
            candidates.isEmpty() -> cur
            random -> candidates[kotlin.random.Random.nextInt(candidates.size)]
            else -> {
                var hit = -1
                for (d in 1..n) {
                    val c = (cur + d) % n
                    if (c != cur && musicOpen(list[c])) { hit = c; break }
                }
                if (hit >= 0) hit else cur
            }
        }
        val cells = maxOf(1, extraCellRects().size)
        screenParam = (next / cells) * cells
        extraMusicSelect(next)
        AppLog.i("Plamemo", "extra: music auto next " + (if (random) "random" else "all") +
                " " + cur + " -> " + next + "（" + (list.getOrNull(next) ?: "?") + "）")
        return next
    }

    fun extraMusicSelect(abs: Int) {
        val n = configList("musicmode").size
        if (n > 0) musicSel = abs.coerceIn(0, n - 1) else musicSel = abs
        // EX34-②：**先设焦点，再算"正在播"** —— 保证「高亮行 == 播放行」是一条不变量。
        // 用户报的现象是"选中先跳到第 1 行，然后才回到所点的行"；第 1 槽的 `select=2` 只有两个来源
        // （[resetCellFocus] 与 [applyCellFocus]），所以这里把焦点按播放行**再钉一次**：
        // 即使中间有任何一拍把焦点放回 0（例如面板 hide→show 重建、或别的路径调了 resetCellFocus），
        // 到"开始播放"这一步一定回到用户点的那一行，不会停在第一行。
        val slots = maxOf(1, extraCells())
        val slot = musicSel - screenParam
        if (slot in 0 until slots && slot != pageFocus) {
            pageFocus = slot
            applyCellFocus(slot, instantOld = true)
        }
        AppLog.i("Plamemo", "extra: music select idx=" + musicSel +
                " focus=" + pageFocus + " slot=" + slot + " param=" + screenParam +
                " name=" + (configList("musicmode").getOrNull(musicSel) ?: "<none>"))
    }

    /**
     * DIARY 正文页当前是第几篇（**0 基**）；-1 = 没打开（看到的是 MEMORY 的 21 格）。
     * 见 [drawDiaryPage] / [diaryTotal] 的注释（数据来源 = `pm_extra_diary` 的 `page/text_base`）。
     */
    @Volatile private var diaryIdx = -1
    @Volatile private var diaryDbg = 0
    fun extraDiaryIdx(): Int = diaryIdx
    fun extraDiaryIsOpen(): Boolean = diaryIdx >= 0

    /**
     * 13 帧防误触（只有脚本里有，数据里没有）：
     * `override.nut` 的四个"点一格"入口后面都跟着 `for(local i=0;i<13;i++) ::sync();`
     *   · 3562  ALBUM  `playCg(n)`（点格子看 CG）
     *   · 4602  MUSIC  `playPlayMusic(n)`（点行放 BGM）
     *   · 5219  MOVIE  `Math.floor` → `startMovie(n)`
     *   · 5619  MEMORY `showDiary(n)`（点格子开日记）
     * 13 帧 @60fps = 0.2167 s —— 用**帧计数**照抄，不写 220 ms。
     * 语义：某次格子点击**生效**后记下当帧，此后 13 帧内的下一次格子点击一律忽略。
     */
    private val EXTRA_CELL_SYNC_FRAMES = 13
    @Volatile private var extraCellGuardAt = -100000

    /** 到本帧为止，距上次"格子点击生效"是否已经过了 13 帧（可点） */
    fun extraCellGuardOk(): Boolean = frameNo() - extraCellGuardAt >= EXTRA_CELL_SYNC_FRAMES

    /** 距上次生效的帧数（日志用；负数 = 从没生效过） */
    fun extraCellGuardAge(): Int = frameNo() - extraCellGuardAt

    /** 格子点击生效 → 记水位（脚本里那 13 次 `::sync()`） */
    fun extraCellGuardMark() { extraCellGuardAt = frameNo() }

    /** GL 已画过的帧数（240 ms 内 13 帧的判据；onDrawFrame 每次 +1，RENDERMODE_CONTINUOUSLY 时 ≈60/s） */
    fun frameNo(): Int = frameCount

    /** 是否处在 EXTRA（菜单或某一页）；MainActivity 用它决定点击派发/返回键 */
    fun extraIsOpen(): Boolean = screenStateName != null &&
            (extraTab >= 0 || screenMotion == "pm_extra_panel")

    /** 进场/翻页用的状态名：`show`（切页）/ `left`、`right`（ALBUM 真·翻页，带 clip 裁剪窗） */
    private var transState = "show"
    private fun transStart(state: String = "show") {
        transState = state
        // 规格（work/_spec_album_music.md §1）：脚本走 `openMenuPanel(..., motion="show")` →
        // `MotionPanel._show` → `mplayer.play(elm.motion)`，**没有任何等待/跳帧**，
        // 所以时间轴从 0 开始，数据里 `show` 前 15 帧保持不动就照它保持。
        transT0 = android.os.SystemClock.uptimeMillis()
        transOn = true
    }

    // ---- 出场过渡：页面板 → EXTRA 菜单时播数据里的 `hide`（31 帧）----
    // 依据：四个包都有 `hide` 状态、`lastTime=31`；`album/hide` 的 `list_lay` 关键帧是
    // t=0 (108,-16) → t=15 (880,-16) → t=30，正好是 `show` 的倒放（滑出右侧）。
    // 所以出场不该瞬移：先按时间轴播完 `hide`，再切回菜单。
    @Volatile private var hideTransOn = false
    private var hideT0 = 0L
    @Volatile private var hideDone = false

    /**
     * EX25-③：右侧容器**关闭转场播完**的回调（参数 = 刚关掉的那个页面板包名，`pm_extra_music` 等）。
     * 由 [drawScreen] 在 `hideDone` 那一拍、**切回菜单之前**调用；宿主（MainActivity）在里面
     * 暂停 BGM（`AudioPlayer.stopBgm(500)`，= 脚本 `musicObj.stop(500)`）。见 notes §3.2。
     */
    @Volatile var onExtraPageClosed: ((String) -> Unit)? = null

    /**
     * 星屑下发回调（EX227）：参数 = 舞台x, 舞台y, 颗数, 速度, zmin, zmax, 寿命帧, 发射器opa。
     * 由宿主推给 WebView 页面 `__dyn.starFx(...)` —— 页面把星屑画在**角色同一层**，
     * 前 10 帧用 mix-blend-mode:plus-lighter（= 引擎 bm17 加法，能点亮角色），
     * 之后切普通 alpha（bm16）。overlay 那条路是独立 View，加法叠不亮下面的角色。
     */
    @Volatile var onSkinshipStarFx: ((Float, Float, Int, Float, Float, Float, Float, Float, Int, Float) -> Unit)? = null
    /** false = 退回 overlay 画星屑（--ei uifx 0），默认 true = 页面画 */
    @Volatile private var skinFxInPage = true
    fun setSkinshipFxInPage(b: Boolean) { skinFxInPage = b }

    /**
     * 拖动拖尾回调（EX252）：舞台x、舞台y、kind（0=ring_2 环 / 1=ring_flash_base 闪光）。
     * 数据 `pm_skinship/swipe_effect`：两个 `type=4` 持续发射器，fmin=fmax=40 ⇒ 每 1.5 帧一颗；
     * 母层 opa=200 / 继承 opa 两种都按 1 画（页面加法层）。
     */
    @Volatile var onSkinshipDragFx: ((Float, Float, Int) -> Unit)? = null
    /** `--ei dragfx 0` 关，默认开 */
    // ===== EX665 官方 E-mote 触摸特效运行时（touch_effect / swipe_effect / swipe_release_effect）=====
    // 默认走 FxRuntime（R21 §3/§9 + eluna emote.rs 粒子语义）；--ei fx2 0 回退旧近似做 A/B。
    private val fxRt = FxRuntime { motion("pm_skinship") }
    @Volatile private var fxOfficial = true
    fun setFx2(on: Boolean) { fxOfficial = on; if (!on) fxRt.resetAll() }
    /** EX680 临时包：三块 FX 隔离（1=0060 中心环，2=彩虹，4=闪光，8=星；默认 15 全开） */
    fun setFxOnly(mask: Int) { fxRt.onlyMask = mask and 15 }
    /** EX680：中心环叠加 A/B。默认 true=离屏 N/B 合成；false=旧逐层 drawFxOne（对照用）。 */
    @Volatile private var fxCenterV2 = true
    /** EX681：纯加法中心环（A=0, premul=N+B / B）——不保留 L0 normal alpha，叠在场景上不遮底/不挡四散环；默认开 */
    @Volatile private var fxCenterPureAdd = true
    fun setFxCenter(v2: Boolean, pureAdd: Boolean = false) { fxCenterV2 = v2; fxCenterPureAdd = pureAdd }
    fun setSkinshipFxFrzAll(touch: Int, rel: Int, drag: Int) {
        skinFxFrz = touch; fxRt.frzTouch = touch; fxRt.frzRelease = rel; fxRt.frzDrag = drag
    }
    fun setFxSpread(mode: Int) { fxRt.spreadForce = if (mode == 0) 0 else -1 }
    fun setFxDbg(b: Boolean) { fxRt.dbg = b }
    // EX674 诊断（只读取证；--ei fxlayers 1）：每 ≥250ms 打 FX 每层 tag/order/icon/bm/opa/layer/child（overlay + GL 两路）
    @Volatile private var fxLayersDbg = false
    private val fxLayersLast = HashMap<String, Long>()
    fun setFxLayersDbg(b: Boolean) { fxLayersDbg = b }
    /** EX674 诊断：按 tag 分组、紧凑分块打每层 i:order,icon,bm,opa,child,cx,cy（每 tag 每 ≥400ms 一条；不改绘制） */
    private fun logFxLayers(list: List<FxRuntime.Draw>, path: String) {
        if (!fxLayersDbg || list.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        var i = 0
        while (i < list.size) {
            val tag = list[i].tag
            var j = i
            while (j < list.size && list[j].tag == tag) j++
            val key = path + "/" + tag
            val last = fxLayersLast[key] ?: 0L
            if (now - last >= 400L) {
                fxLayersLast[key] = now
                val sb = StringBuilder()
                sb.append("fxL(").append(path).append(") tag=").append(tag).append(" n=").append(j - i).append(" [")
                var cnt = 0
                for (k in i until j) {
                    val d = list[k]
                    val item = (k - i).toString() + ":" + d.order + "," + d.icon + "," + d.bm + "," + String.format(java.util.Locale.US, "%.3f", d.opa) + "," + d.child + "," + d.cx.toInt() + "," + d.cy.toInt() + (if (d.hasColor && d.color == -1) ",2x" else "")
                    if (cnt + item.length > 900) { AppLog.i("PMEmote", sb.toString() + "]"); sb.setLength(0); sb.append("fxL(").append(path).append(") tag=").append(tag).append(" cont ["); cnt = 0 }
                    if (cnt > 0) sb.append(" | ")
                    sb.append(item); cnt += item.length + 3
                }
                AppLog.i("PMEmote", sb.toString() + "]")
            }
            i = j
        }
    }
    /** R24 A/B：--ei fxlife 1（按 child 寿命跑完，忽略 content 门控）、fxvel/fxchild（% 附加因子）、fxdel（出屏扩边 %） */
    fun setFxExtra(life: Boolean, velPct: Int, childPct: Int, delPct: Int) {
        fxRt.lifeMode = life
        fxRt.velScale = (velPct.coerceIn(10, 400) / 100f)
        fxRt.childScale = (childPct.coerceIn(10, 400) / 100f)
        fxRt.delMargin = (delPct.coerceIn(0, 50) / 100f)
    }
    @Volatile private var dragFxOn = true
    @Volatile private var dragFxEmit = false
    private var dragFxX = 0f
    private var dragFxY = 0f
    private var dragFxAcc = 0f
    private var dragFxLastTick = 0L
    private val dragFxRnd = java.util.Random()
    private var dragFxCt = 0
    /** 拖动拖尾粒子（overlay Canvas 画，舞台坐标） */
    private class DragP(val x: Float, val y: Float, val vx: Float, val vy: Float,
                        val t0: Long, val kind: Int, val sc: Float, val lifeF: Float, val tint: Int)
    private val dragFxList = ArrayList<DragP>()
    fun setSkinshipDragFx(on: Boolean) { dragFxOn = on }

    /** 只停发射，**不清已出生粒子**（PC：粒子按自己 23/26 帧放完） */
    fun stopSkinshipDragFx(clearParticles: Boolean = true) {
        // EX665（R25 P2①）：PC motSwEff 切 release / visible=false 后旧 emitter content 失效 → 旧拖尾立即不画（clearParticles=true 清粒子）。
        // EX675 ④（用户口径）：出区 30f / UP 出区 / CANCEL 用 clearParticles=false → **只停发射（emit=false）、保留已有粒子**，
        // 由 drag surfaces 继续 tick 按寿命自然淡出（ring_2 occ L0 t22 / L1 t18，≤23f≈0.38s）；空后 dragActive=false → CLEAR 一次。
        // PC visible=false 是整对象立即隐藏（记录差异：按用户要求做自然淡出）。
        fxRt.dragStop()
        if (clearParticles) fxRt.resetDrag()
        dragFxEmit = false
        dragFxAcc = 0f
        dragFxLastTick = 0L
    }
    fun resetSkinshipDragFx() {
        stopSkinshipDragFx()
        fxRt.resetDrag()
        synchronized(dragFxList) { dragFxList.clear() }
    }

    /** 拖动中调用：只记手指位置 + 打开发射；真正的按帧节拍在 dragFxTick() 里 */
    fun skinshipDragFx(x: Float, y: Float) {
        if (!dragFxOn) return
        if (fxOfficial) { fxRt.dragEmit(x, y); return }
        dragFxX = x
        dragFxY = y
        dragFxEmit = true
        if (dragFxLastTick == 0L) dragFxLastTick = android.os.SystemClock.uptimeMillis()
    }

    /** 由 SurfaceView 每帧调用：PC trigger=0 ⇒ 每 60/40=1.5 帧一颗（≈25ms），手指不动也继续 */
    fun dragFxTick() {
        if (fxOfficial) { fxRt.dragTick(); return }
        if (!dragFxEmit) return
        val now = android.os.SystemClock.uptimeMillis()
        if (dragFxLastTick == 0L) { dragFxLastTick = now; return }
        dragFxAcc += (now - dragFxLastTick).toFloat()
        dragFxLastTick = now
        // PC：trigger=0，间隔 60/f 帧（f 取 fmin..fmax）
        val intervalMs = (loadSwipeFxData()?.emitFrames ?: 1.5f) * 16.7f
        var n = 0
        while (dragFxAcc >= intervalMs && n < 2) {
            dragFxAcc -= intervalMs
            spawnDragFx()
            n++
        }
    }

    private fun spawnDragFx() {
        val rnd = dragFxRnd
        val t0 = android.os.SystemClock.uptimeMillis()
        val d = loadSwipeFxData()
        val vmin = d?.ringVmin ?: 1.5f
        val vmax = d?.ringVmax ?: 1.5f
        val rz0 = d?.ringZmin ?: 0.3f
        val rz1 = d?.ringZmax ?: 0.8f
        val fz0 = d?.flashZmin ?: 0.9f
        val fz1 = d?.flashZmax ?: 1.0f
        val ringLife = d?.ringLife ?: 23f
        val flashLife = d?.flashLife ?: 26f
        // 环：出生在半径 16 的盘内（sqrt 均匀），速度沿半径向外（particleFlyDirection=1）
        val ang = (rnd.nextDouble() * Math.PI * 2).toFloat()
        val rr = Math.sqrt(rnd.nextDouble()).toFloat() * 16f
        val ox = Math.cos(ang.toDouble()).toFloat() * rr
        val oy = Math.sin(ang.toDouble()).toFloat() * rr
        val sp = vmin + rnd.nextFloat() * (vmax - vmin)
        synchronized(dragFxList) {
            dragFxList.add(DragP(dragFxX + ox, dragFxY + oy,
                Math.cos(ang.toDouble()).toFloat() * sp, Math.sin(ang.toDouble()).toFloat() * sp,
                t0, 0, rz0 + rnd.nextFloat() * (rz1 - rz0), ringLife, rnd.nextInt(6)))
            // 闪烁：原地不动（数据只写 z，v 默认 0）
            dragFxList.add(DragP(dragFxX, dragFxY, 0f, 0f,
                t0, 1, fz0 + rnd.nextFloat() * (fz1 - fz0), flashLife, 0))
        }
        dragFxCt++
        if (dragFxCt % 20 == 1) AppLog.i("Plamemo",
            "skinship: drag fx at " + dragFxX.toInt() + "," + dragFxY.toInt() + " n=" + dragFxCt)
    }

    /** Surface 渲染线程用：还在发射或还有存活粒子 */
    fun dragFxActive(): Boolean = if (fxOfficial) fxRt.dragActive()
        else dragFxEmit || synchronized(dragFxList) { dragFxList.isNotEmpty() }

    // PC 主环就是 6 色（ring_2/2c/2e/2g/2i/2k = 0081..0086），0086 也参与；闪烁同样是 0086
    private val FX_RING_ICONS = arrayOf("0081", "0082", "0083", "0084", "0085", "0086")

    /** 一条关键帧曲线（zx/opa，时间为帧）；来自 pm_skinship.json，不手写 */
    private class FxKeys(val t: FloatArray, val zx: FloatArray, val opa: FloatArray) {
        fun zxAt(f: Float): Float = at(zx, f)
        fun opaAt(f: Float): Float = at(opa, f) / 255f
        private fun at(a: FloatArray, f: Float): Float {
            if (t.isEmpty()) return 0f
            if (f <= t[0]) return a[0]
            for (i in 1 until t.size) {
                if (f <= t[i]) {
                    val u = (f - t[i - 1]) / (t[i] - t[i - 1]).coerceAtLeast(0.0001f)
                    return a[i - 1] + (a[i] - a[i - 1]) * u
                }
            }
            return a.last()
        }
        companion object {
            fun from(mo: org.json.JSONObject, layerIdx: Int): FxKeys {
                val arr = mo.getJSONArray("layer").getJSONObject(layerIdx).getJSONArray("frameList")
                val ts = ArrayList<Float>(); val zs = ArrayList<Float>(); val os = ArrayList<Float>()
                for (i in 0 until arr.length()) {
                    val fr = arr.getJSONObject(i)
                    val c = fr.optJSONObject("content") ?: continue
                    if (!c.has("zx") && !c.has("opa")) continue
                    ts.add(fr.optDouble("time", 0.0).toFloat())
                    zs.add(c.optDouble("zx", 1.0).toFloat())
                    os.add(c.optDouble("opa", 255.0).toFloat())
                }
                return FxKeys(ts.toFloatArray(), zs.toFloatArray(), os.toFloatArray())
            }
        }
    }

    private class SwipeFxData(
        val ringMain: FxKeys, val ringOuter: FxKeys,
        val flash0: FxKeys, val flash1: FxKeys,
        val ringLife: Float, val flashLife: Float,
        val emitFrames: Float,
        val ringZmin: Float, val ringZmax: Float, val ringVmin: Float, val ringVmax: Float,
        val flashZmin: Float, val flashZmax: Float
    )

    @Volatile private var swipeFx: SwipeFxData? = null
    private fun loadSwipeFxData(): SwipeFxData? {
        swipeFx?.let { return it }
        val d = runCatching {
            val root = org.json.JSONObject(
                assets.open("motion/pm_skinship.json").bufferedReader().use { it.readText() })
            val mo = root.getJSONObject("object").getJSONObject("swipe_effect").getJSONObject("motion")
            val ring = mo.getJSONObject("ring_2")
            val flash = mo.getJSONObject("ring_flash_base")
            val sw = mo.getJSONObject("swipe_effect")
            fun prt(layer: Int): org.json.JSONObject = sw.getJSONArray("layer").getJSONObject(layer)
                .getJSONArray("frameList").getJSONObject(0).getJSONObject("content").getJSONObject("prt")
            val p0 = prt(0); val p1 = prt(1)
            SwipeFxData(
                FxKeys.from(ring, 0), FxKeys.from(ring, 1),
                FxKeys.from(flash, 0), FxKeys.from(flash, 1),
                ring.optDouble("lastTime", 23.0).toFloat(),
                flash.optDouble("lastTime", 26.0).toFloat(),
                (60.0 / ((p0.optDouble("fmin", 40.0) + p0.optDouble("fmax", 40.0)) / 2.0)).toFloat(),
                p0.optDouble("zmin", 0.3).toFloat(), p0.optDouble("zmax", 0.8).toFloat(),
                p0.optDouble("vmin", 1.5).toFloat(), p0.optDouble("vmax", 1.5).toFloat(),
                p1.optDouble("zmin", 0.9).toFloat(), p1.optDouble("zmax", 1.0).toFloat()
            )
        }.getOrNull()
        swipeFx = d
        if (d != null) AppLog.i("Plamemo",
            "dragfx data: emitFrames=" + d.emitFrames + " ringLife=" + d.ringLife + " flashLife=" + d.flashLife)
        return d
    }
    private val fxBmps = HashMap<String, android.graphics.Bitmap>()
    private fun fxPng(name: String): android.graphics.Bitmap? {
        fxBmps[name]?.let { return it }
        return assets.open("webgl/data/fx/" + name + ".png").use {
            android.graphics.BitmapFactory.decodeStream(it)
        }?.also { fxBmps[name] = it }
    }

    private val dragDst = RectF()

    fun drawSkinshipDragFxSurface(c: Canvas, viewW: Int, viewH: Int): Boolean {
        if (fxOfficial) {
            // EX665：官方 swipe_effect 拖尾（六色 ring_2..2k + ring_flash_base，bm19 乘算，zoom1.4）
            val draws = fxRt.dragDraws()
            if (draws.isEmpty()) return false
            val s = minOf(viewW / 960f, viewH / 544f)
            if (s <= 0f) return false
            val ox = (viewW - 960f * s) / 2f
            val oy = (viewH - 544f * s) / 2f
            drawFxDrawsCanvas(c, draws, s, ox, oy)
            return true
        }
        val now = android.os.SystemClock.uptimeMillis()
        val list: List<DragP>
        synchronized(dragFxList) {
            dragFxList.removeAll { (now - it.t0) / 16.7f >= it.lifeF }
            if (dragFxList.isEmpty()) return false
            list = ArrayList(dragFxList)
        }
        val s = minOf(viewW / 960f, viewH / 544f)
        if (s <= 0f) return false
        val ox = (viewW - 960f * s) / 2f
        val oy = (viewH - 544f * s) / 2f
        // PC 层序（priority=[1,0]）：环（レイヤ2）在下、闪（レイヤ4）在上
        for (p in list) if (p.kind == 0) drawDragRing(c, p, now, s, ox, oy)
        for (p in list) if (p.kind == 1) drawDragFlash(c, p, now, s, ox, oy)
        return true
    }

    /** 环：两层 —— 主体（alpha）+ icon1 外圈（color=-1 ⇒ 加法，t18 收） */
    private fun drawDragRing(c: Canvas, p: DragP, now: Long, s: Float, ox: Float, oy: Float) {
        val d = loadSwipeFxData() ?: return
        val f = (now - p.t0) / 16.7f
        val sx0 = (p.x + p.vx * f) * s + ox
        val sy0 = (p.y + p.vy * f) * s + oy
        val bm = fxPng(FX_RING_ICONS[p.tint % FX_RING_ICONS.size]) ?: return
        // 主体：zx/opa 全部来自 ring_2 的 layer[0] 关键帧
        val k = d.ringMain.zxAt(f)
        val a = d.ringMain.opaAt(f)
        if (a > 0.004f) {
            val w = 87f * k * p.sc * 1.4f * s
            val h = 86f * k * p.sc * 1.4f * s
            if (w >= 0.6f) {
                dragDst.set(sx0 - w / 2f, sy0 - h / 2f, sx0 + w / 2f, sy0 + h / 2f)
                canvasPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                canvasPaint.xfermode = null
                canvasPaint.colorFilter = null
                c.drawBitmap(bm, null, dragDst, canvasPaint)
            }
        }
        // 外圈（icon1）：zx/opa 来自 ring_2 的 layer[1]；color=-1 ⇒ 加法
        val k2 = d.ringOuter.zxAt(f)
        val a2 = d.ringOuter.opaAt(f)
        if (a2 <= 0.004f || k2 <= 0.01f) return
        val w2 = 87f * k2 * p.sc * 1.4f * s
        val h2 = 86f * k2 * p.sc * 1.4f * s
        if (w2 < 0.6f) return
        dragDst.set(sx0 - w2 / 2f, sy0 - h2 / 2f, sx0 + w2 / 2f, sy0 + h2 / 2f)
        canvasPaint.alpha = (a2 * 255f).toInt().coerceIn(0, 255)
        canvasPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
        canvasPaint.colorFilter = null
        c.drawBitmap(bm, null, dragDst, canvasPaint)
        canvasPaint.xfermode = null
    }

    /** 闪：zx/opa 来自 ring_flash_base 的两层；L0 alpha 在下、L1 加法在上 */
    private fun drawDragFlash(c: Canvas, p: DragP, now: Long, s: Float, ox: Float, oy: Float) {
        val d = loadSwipeFxData() ?: return
        val f = (now - p.t0) / 16.7f
        val bm = fxPng("0086") ?: return
        val sx0 = (p.x + p.vx * f) * s + ox
        val sy0 = (p.y + p.vy * f) * s + oy
        // L0
        val k0 = d.flash0.zxAt(f)
        val a0 = d.flash0.opaAt(f)
        if (a0 > 0.004f && k0 > 0.01f) {
            val w = 87f * k0 * p.sc * 1.4f * s
            val h = 86f * k0 * p.sc * 1.4f * s
            if (w >= 0.6f) {
                dragDst.set(sx0 - w / 2f, sy0 - h / 2f, sx0 + w / 2f, sy0 + h / 2f)
                canvasPaint.alpha = (a0 * 255f).toInt().coerceIn(0, 255)
                canvasPaint.xfermode = null
                canvasPaint.colorFilter = null
                c.drawBitmap(bm, null, dragDst, canvasPaint)
            }
        }
        // L1（bm17 加法）
        val k1 = d.flash1.zxAt(f)
        val a1 = d.flash1.opaAt(f)
        if (a1 <= 0.004f || k1 <= 0.01f) return
        val w1 = 87f * k1 * p.sc * 1.4f * s
        val h1 = 86f * k1 * p.sc * 1.4f * s
        if (w1 < 0.6f) return
        dragDst.set(sx0 - w1 / 2f, sy0 - h1 / 2f, sx0 + w1 / 2f, sy0 + h1 / 2f)
        canvasPaint.alpha = (a1 * 255f).toInt().coerceIn(0, 255)
        canvasPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
        canvasPaint.colorFilter = null
        c.drawBitmap(bm, null, dragDst, canvasPaint)
        canvasPaint.xfermode = null
    }

    /** 首次进房间预解 PNG，避免拖动首帧同步解码 */
    fun preloadDragFxBitmaps() {
        for (n in FX_RING_ICONS) fxPng(n)
        fxPng("0086")
    }

    fun startExtraHide() {
        hideT0 = android.os.SystemClock.uptimeMillis()
        hideTransOn = true
        hideDone = false
    }

    /** 出场过渡进行到第几帧（帧）；返回 -1 = 不在出场过渡中（再由调用方决定是否切换） */
    private fun extraHideFrame(span: Float): Float {
        if (!hideTransOn) return -1f
        val len = if (span > 0f) span else 1f
        val f = framesSince(hideT0)
        if (f >= len) { hideTransOn = false; hideDone = true; return -1f }
        return f
    }

    private fun extraTransFrame(span: Float): Float {
        if (!transOn) return -1f
        val len = if (span > 0f) span else 1f
        val f = framesSince(transT0)
        if (f >= len) {
            transOn = false
            finishOpenProbe("EXTRA 页面 show 播完")   // EX309 耗时探针
            return -1f
        }
        return f
    }

    // ================= EX309：打开耗时探针（真机逐帧量） =================
    //
    // 用户要求「CONFIG 打开要和 EXTRA 一样快（±2 帧）」，所以必须用**真机帧数**对：
    //   · 点击那一帧记下 [frameCount]（逻辑 60fps 墙钟帧，不是 GL 帧）；
    //   · 目标动画播完那一帧算差，打一行 `openProbe <kind> → Nf`。
    // EXTRA 的「打开」= 页面板 `show`（`extraTransFrame` 播完）；CONFIG 的两个入口：
    //   标题 → CONFIG = `show` 压缩后落回 normal；level 1 点页签 = 右面板 P=1。
    @Volatile private var openProbeKind = ""
    private var openProbeT0 = 0
    private var openProbeMs0 = 0L

    /** EX311 诊断（`--ei slowdbg 1`）：逐帧打 drawMotionParts 的耗时与部件数（找出掉帧/上传） */
    @Volatile private var slowDbg = false
    private var slowLeft = 0
    fun setSlowDbg(b: Boolean) { slowDbg = b; if (b) slowLeft = 120 }

    /** 记下「点击那一刻」的帧号；kind = "extra" / "config" / "config-title" */
    fun startOpenProbe(kind: String) {
        openProbeKind = kind; openProbeT0 = frameCount
        openProbeMs0 = android.os.SystemClock.uptimeMillis()
        slowLeft = 120
    }

    /** 打开动画落定的那一帧打一行耗时（同一 kind 只打一次） */
    private fun finishOpenProbe(where: String) {
        if (openProbeKind.isEmpty()) return
        val frames = frameCount - openProbeT0
        val ms = android.os.SystemClock.uptimeMillis() - openProbeMs0
        AppLog.i("Plamemo", "openProbe " + openProbeKind + " → " + frames + "f / " + ms + "ms（" +
            "帧均 " + String.format(java.util.Locale.US, "%.1f", ms.toFloat() / frames.coerceAtLeast(1)) +
            "ms，理想 16.7ms）（" + where + "）")
        openProbeKind = ""
    }

    /** 调试：`--ei animdbg 1` 打开逐帧实例时钟日志（见 MotionDoc.instanceClock） */
    fun setInstDbg(b: Boolean) {
        motion("pm_extra_panel")?.instDbg = b
        motion("pm_extra_album")?.instDbg = b
        motion("pm_extra_music")?.instDbg = b
        motion("pm_extra_movie")?.instDbg = b
        motion("pm_extra_memory")?.instDbg = b
        instDbgWanted = b
    }
    @Volatile private var instDbgWanted = false
    /** EX303：`--ei cfgdbg 1` 打印 CONFIG 面板部件（量页签列宽用） */
    @Volatile private var cfgDbgWanted = false
    @Volatile private var cfgDbgN = 0
    fun setCfgDbg(b: Boolean) { cfgDbgWanted = b; cfgDbgN = 0 }
    /** EX302：`--ei titledbg 1` 打印 MEMORY 底部标题条的落点 */
    @Volatile private var titledbgWanted = false
    /** EX302：MEMORY 标题条在 `normal` 状态下的 cx（滚动时用它钉住，避免 1px 抖动） */
    @Volatile private var memBarCxNormal = Float.NaN
    @Volatile private var titleBarDbgN = 0
    fun setTitleBarDbg(b: Boolean) { titledbgWanted = b }

    /** 进 EXTRA 菜单：只画左侧标签板（`pm_extra_panel` 的 BG + PANEL），不画页面板 */
    /** 面板这一帧画出了几个部件（0 = 空帧，见 onDrawFrame 的 blankFrame 诊断） */
    @Volatile private var screenParts = 0
    /** 本帧**打算画**的部件数（= `parts.size` 之和）。只在黑帧诊断里和 [screenParts] 一起打。 */
    private var screenPartsTried = 0
    /** `--ei blackdbg 1`：把最近一次 [drawMotionParts] 的入参摘要留下来，空帧时一起打（排查黑帧） */
    @Volatile private var blackDbgOn = false
    fun setBlackDbg(b: Boolean) { blackDbgOn = b }
    private var lastDrawInfo = ""
    /** 进入面板后累计的"空帧"数（EX22-① 的验收指标：应为 0） */
    @Volatile var blankFrames = 0
    private var pendingTitleClear = false

    fun extraEnterMenu(keepSel: Boolean = false) {
        // 2026-11-09（交叉检查·可疑 4/5）：`extraBusy()` 裸读这两个字段，但它们分别只在
        // drawExtraCg（且入口要求 extraCgTex>0）和 drawExtraBasePanel 里清 ⇒ 一旦贴图先被删、
        // 这两帧没画到，`extraBusy()` 会永久 true，EXTRA 里 tap/back/nav 全被吞。
        // 进菜单时无条件清一遍兜底。
        cgCloseT0 = 0L
        cgCloseF = -1
        if (bgState != "normal" && !bgPendingShow) bgState = "normal"
        extraTab = -1
        screenParam = 0
        pageFocus = 0
        // EX308（用户新口径）：进 EXTRA **默认选中第 1 行（ALBUM）**，但**不打开右侧容器**。
        // 之前是 -1（一行都不选，那是更早一轮"用户报的第 1 条"），现在反过来 ——
        // 与 PC 一致（`updateFocus` 进菜单时焦点落在第一个按钮上，`m_focus=0`）。
        // `keepSel = true` 用于「收起页面」：PC 里按取消键收起右侧容器后，**红色选中不变**。
        // 注意收起时脚本会**重建** m_extraBg 再 `changeCursor()`（override.nut:3099-3118），
        // 所以这里的选中值要重走一遍 changeCursor（2/3），实例时钟也要清零 —— 动画会重播。
        if (!keepSel) {
            extraSel = 0
            java.util.Arrays.fill(menuSelVals, 0)
            applyMenuCursor(0)          // 第 0 行拿 2(over)、其余 0(off)；**不调 extraOpenTab**
        } else {
            applyMenuCursor(extraSel)
        }
        // ⚠️ 收起右侧容器（keepSel）时**不能**清零面板实例时钟：`over`(61 帧) 已经播到末帧，
        // 清零会让它从第 0 帧重播一遍 —— 用户看到的"红字选中又重画一次"就是这个
        // （实测 `inst NEW BG/normal/bt_02_lay/item_02/bt/bt content=bt_music|over start=182`）。
        if (!keepSel) motion("pm_extra_panel")?.resetInstances()
        // EX24：面板重建/收起时把四行的 select 基线也清掉（下次画第一帧只建立基线，不当作"变了"）
        java.util.Arrays.fill(menuRowSel, -1)
        slotSig.clear()
        screenBase = false
        transOn = false
        extraCgClear = true
        diaryIdx = -1
        diaryHideT0 = 0L            // EX28-①：收起整页时不可能还在播正文 hide，兜底清掉
        setScreen("pm_extra_panel", "normal")
        // 进 EXTRA 播 `BG/show`（24 帧，标签列从上方滑下 + 四行逐行淡入，见 [bgState]）；
        // 从页面收起回来（keepSel）就直接是稳态。
        if (!keepSel) bgPendingShow = true else bgState = "normal"
        // 把算出来的行矩形打进日志：报告里的命中表直接抄这里，不是手写坐标
        AppLog.i("Plamemo", "extra: menu (pm_extra_panel/normal) rows=" +
                extraTabRowRects().joinToString(" | ") { r -> rectStr(r) })
    }

    /**
     * EX308：EXTRA 底部说明条 —— 与 CONFIG 共用 [GuideBar]。
     * 可见性：EXTRA 的说明条在 `BG/show|hide` 期间跟着面板一起动（不像 CONFIG 那样有 30 帧 trans
     * 需要屏蔽），所以这里 `visible` 恒 true；序号 = `extraSel`（-1 = 没选中 → 显示第 0 句 ALBUM，
     * 与旧行为一致）。
     */
    private fun tickExtraGuide() {
        val want = if (extraSel >= 0) extraSel else 0
        if (guideExtra.tick(true, want) == "feed") {
            AppLog.i("Plamemo", "extra guide: comment=" + guideExtra.value.toInt() +
                "（sel=" + extraSel + " " + EXTRA_TAB_NAMES.getOrElse(want) { "?" } + "）")
        }
    }

    private fun rectStr(r: FloatArray): String =
            "[" + f1(r[0]) + "," + f1(r[1]) + " " + f1(r[2]) + "x" + f1(r[3]) + "]"

    /**
     * **过渡期间不接受输入**（EX12-A）。返回 true 时所有 EXTRA 输入入口直接忽略。
     *
     * 依据（脚本）：
     *   · 脚本对"过渡期间不响应"确实有明确写法，DIARY 正文翻页就是这一套：
     *     `m_playing` 在翻页开始时置真（**override.nut:5918 / 5933**），翻页途中所有输入走
     *     `if (this.m_playing) break;` / `else` 分支（**L5791-5794、L5817-5820**），
     *     甩动判定也带 `&& !this.m_playing`（**L5857 / L5877**），`setupPanel()` 直接早退（**L5763-5766**）；
     *     过渡播完由 `Init2()` 把 `m_playing` 清掉（**L5752-5758**）—— 即"动画播完才恢复输入"。
     *   · EXTRA 菜单这边脚本**没有**写同等的门闩（`goExtra` L3048-3090 里只有 `changeCursor` +
     *     `_panel.onProcess(_result)`，`shutDown` L3092+ 也没有 gate）：原版是**同步**的 ——
     *     `onProcess` 当场把面板内容换掉，不存在"动画还在播、输入已经进来"的窗口。
     *   我们这边是**异步**的（`hide`/`show` 播完才切屏幕、播完才切标题），这个窗口是拆分出来的，
     *   所以按 DIARY 那套门闩的语义补一个：**过渡（页面 hide / 页面 show / 标签板 show|hide）期间
     *   忽略输入**。这不是"假装有出处"——脚本原版没有这段窗口，也就不需要门闩。
     */
    private fun extraBusy(): Boolean = hideTransOn || transOn || bgState != "normal" || bgExitAfterHide ||
        cgCloseT0 > 0L || diaryHideT0 > 0L      // EX28-①：DIARY 关正文的 31 帧里吞掉输入（脚本 shutDown 语义）

    fun extraIsBusy(): Boolean = extraBusy()

    /**
     * 点左侧第 i 行（PC 的两步式，用户实机反馈第 3 条）：
     *   · 页面**开着**时：任何左列点击（**包括点另一行**）都只是**收起**（红色选中不变），不切页。
     *     EX50-①：这是用户本轮明确要回的行为 —— "extra 四个选项要先收起容器，才能切换到另一个容器"。
     *     EX46..EX48 曾把"点另一行"改成窗口不动的直接换页，那条分支已从
     *     MainActivity.dispatchExtra 的 tab 分支里删掉；现在**所有**左列点击都从这里走。
     *   · 菜单里（extraTab < 0）：点任意一行 = 选中该行并**展开**（用户要求"点一下就打开"）。
     * 返回 "busy" / "close" / "open"，供 MainActivity 打日志 + 播 sysse。
     */
    fun extraTapRow(i: Int): String {
        if (extraBusy()) {
            // 用户实机反馈：`hide` 还在播时连点左列会不停触发"收起"。过渡期间一律吞掉。
            AppLog.i("Plamemo", "extra: tap row=" + i + " 过渡中 → 忽略（busy）")
            return "busy"
        }
        if (extraTab >= 0) {
            startExtraHide()
            AppLog.i("Plamemo", "extra: tap row=" + i + " (页面开着) → 收起，选中保持 " + extraSel)
            return "close"
        }
        // 用户要求：**点一下就打开**（两步式太累）；选中态同时更新为这一行。
        // 顺序照 `changeCursor`：先把旧的 1/2 变成 3(out)，再把新的设成 2(over)。
        extraSel = i
        applyMenuCursor(i)
        extraOpenTab(i)
        return "open"
    }

    /** 收起当前页面（等同取消键）：播 `hide` 31 帧后回菜单，选中不变 */
    fun extraClosePage(): Boolean {
        if (extraTab < 0) return false
        startExtraHide()
        AppLog.i("Plamemo", "extra: 左列空白/取消 → 收起页面，选中保持 " + extraSel)
        return true
    }

    /**
     * `getArraySystemFlag(name, index, bits)` —— 逐字照抄 override.nut L7245-7255：
     * ```
     * count = 32 / bits;  mask = (1 << bits) - 1
     * base  = index / count;  shift = index % count * bits
     * field = format("%s_%02d", name, base)
     * return getSystemFlag(field) >> shift & mask
     * ```
     * ALBUM/MOVIE/MEMORY 都是用 `bits = 1` 的 1 位/条位图（ALBUM L3277/3578、MOVIE L5178、
     * MEMORY L5410）：`album_00` / `movie_00` / `diary_00` 这类字段，每 32 条压进一个 32 位量。
     * 位图数据来自 `assets/unlocks.json` 的 `flags`（PC 存档导出），MainActivity 装进
     * `Flow.sys["sys_<字段>"]`；字段不存在 = 0（全部未读），与引擎 `getSystemFlag` 的缺省一致。
     */
    private fun arrayFlag(name: String, index: Int, bits: Int = 1): Int {
        if (index < 0) return 0
        val count = 32 / bits
        val mask = (1 shl bits) - 1
        val field = "%s_%02d".format(name, index / count)
        val shift = index % count * bits
        val v = (Flow.sys["sys_" + field] ?: 0.0).toInt()
        return (v shr shift) and mask
    }

    // ---------------- MEMORY 的解锁判据：rdscene（场景已读），不是 rdfile ----------------

    /**
     * `rdscene` 表：键 = `scenelist.scn` 的 `storage + target`，值 = `rdscene[N] = {select, text}`
     * 两个 int16。数据来自 `assets/unlocks.json` 的 `scenes`（PC 存档导出），
     * MainActivity 用 [setSceneReaded] 装进来。
     */
    @Volatile private var sceneReaded: Map<String, IntArray> = emptyMap()
    fun setSceneReaded(m: Map<String, IntArray>) { sceneReaded = m }

    /**
     * `ReplayModeFunction.isCgView(info)` + `isSceneReaded(sceneId)` —— **MEMORY（DIARY）格子的解锁判据**。
     *
     * 脚本原文（system.nut:1286-1318）：
     * ```
     * local scene = info[1].tolower();                     // L1309
     * local label = info.len() > 2 ? info[2] : null;        // L1310
     * if (label != null && label.len() > 0 && label.charAt(0) != "*") label = "*" + label;  // L1312-1315
     * return this.isSceneReaded(scene + label);            // L1317
     * ```
     * `isSceneReaded(id)` = `getReaded(id) > 0`（savesystem.nut:949-952）；
     * `getReaded` = `rdscene[sceneIdMap.getId(id)].text`（savesystem.nut:915-925）；
     * `sceneIdMap` 来自 `scenario/scenelist.scn`，它的 `map` 键就是 `storage + target` **原样拼接**：
     * `GUI/资源/scenario/scenelist.scn.m.json` 的 `map` 里确实有 `"pm1-01.txt*diary_PM1-01" → 63`
     * —— 正是上式拼出来的串（`pm1-01.txt` 小写 + `*diary_PM1-01` 保留原样）。
     *
     * 我们的导出用的是 `storage + "|" + target`
     * （`Android/tools/make_unlocks.js:44` `const key = s.storage + "|" + s.target`），
     * 所以这里按同一拼法查，判据 `t > 0`（= `getReaded(...) > 0`）。
     *
     * ⚠️ **不能用 `Flow.readed` 判 MEMORY**：那是 `rdfile`（资源已读位，名字形如 `pm_ev001a`），
     * 里面没有 `.txt` 场景条目 —— 用它判会永远为假，DIARY 页 21 格全空就是这么来的。
     * 实测（`work/_ex8_probe2.py`）：81 条 `replaymode` 里 60 条的键命中 `unlocks.json.scenes`
     * 且 `t` 全 > 0，另外 21 条在导出里根本没有（= 未读）。
     */
    /**
     * MEMORY（DIARY）第 idx 条是否解锁 —— 脚本 `isCgOpen(n)`（override.nut L5653-5661）：
     * `cgmodelist[n] != null && (::allSeen || isCgView(cgmodelist[n]))`。
     *
     * **显示与点击必须用同一个判据**：画格子时用它决定 type/comment/unread（`extraPanelVars`），
     * 点格子时（`showDiary`，L5626-5628）也用它决定要不要打开 ——
     * 否则"看着空着的格子点进去却有正文"（用户实机就是这么发现的）。
     */
    private fun isMemoryEntryOpen(idx: Int): Boolean {
        val e = configGroups("replaymode").getOrNull(idx) ?: return false
        if (e.isEmpty()) return false
        return allSeen || sceneReadedAt(idx)
    }

    // ---------------- DIARY 的 `checkBlackList`（EX32-④ 顺带核对）----------------
    // 出处：override.nut:5968-6013。DIARY 翻篇有**两条**判据：
    //   `if (this.isCgOpen(this.m_page) && !this.checkBlackList(this.m_page))`（5806 / 5838 / 5869 / 5895），
    // 即"解锁了但被拉黑"的一篇**不许翻**。
    //   `makeBlackList()`（5968-6000）逐条看 `cgmodelist[n][1]`（场景名，tolower 后）是否等于
    //   `::dlcStorageList` 里的某个名字；命中就 `if (!m_owner.check_dlc(idx)) append(n)`。
    // 数据出处（都在脚本里，不是猜的）：
    //   · `::dlcStorageList`（override.nut:18-23）= ["pm3-25.txt","pm2-25.txt","pm2-24.txt","pm2-23.txt"]，
    //     `::dlcCgIdList`（:14-17）= [87, 88]；
    //   · `check_dlc(n)`（:7231-7243）：`g_Spec == "vita"` 时才查 `getDLCNameList()`，其它平台**恒 true**。
    // 实测（Python 扫 `Android/assets/config/replaymode.json` 的 81 条）：**确实有 4 条命中**那 4 个 DLC
    // 场景名 —— idx 39/40/41/66 = `PM2-23.txt` / `PM2-24.txt` / `PM2-25.txt` / `PM3-25.txt`（中间位置，
    // 不是列表末尾）。所以"有数据"，要接。
    //
    // 那么 `check_dlc(idx)` 在我们这份包里是真还是假？—— `check_dlc` 查的是**DLC 装没装**
    // （VITA 分支 `getDLCNameList()` 里有没有 `dlc%03d`）。本包 **4 个 DLC 场景全都在**：
    // `assets/scenario/pm2-23.txt.scn.m.json` … `pm3-25.txt.scn.m.json`（lite 包同样有），
    // 也就是"DLC 已安装" ⇒ 与脚本 PC 分支（`check_dlc` 恒 true）一致 ⇒ `m_black_list` 为空。
    // 结论：判据接上了、结果为空；第一次用到时打一行日志把三段证据钉死（不是不实现）。
    private val diaryBlackList: Set<Int> by lazy {
        val dlc = setOf("pm3-25.txt", "pm2-25.txt", "pm2-24.txt", "pm2-23.txt")
        val ents = configGroups("replaymode")
        // `getDLCNameList()` 的等价物：包里有哪些 DLC 的场景文件
        val have = runCatching { assets.list("scenario")?.toHashSet() ?: HashSet<String>() }
            .getOrElse { HashSet<String>() }
        val out = HashSet<Int>()
        var hits = 0
        for (i in ents.indices) {
            val scene = ents[i].firstOrNull()?.lowercase() ?: continue
            if (scene !in dlc) continue
            hits++
            // `check_dlc(idx)` = 这个 DLC 装没装（场景文件在不在）
            val installed = scene.endsWith(".txt") && have.contains(scene + ".scn.m.json")
            if (!installed) out.add(i)
        }
        AppLog.i("Plamemo", "diary: blacklist=" + out.size + " 条（dlcStorageList 命中 " + hits +
                "/" + ents.size + " 条，4 个 DLC 场景文件均在包内 ⇒ check_dlc=1 ⇒ 不拉黑；脚本 5968-6013）")
        out
    }

    /** 脚本 `checkBlackList(n)`（override.nut:6002-6013）：n 在 `m_black_list` 里 ⇒ 不许翻 */
    private fun checkDiaryBlackList(idx: Int): Boolean = diaryBlackList.contains(idx)

    private fun sceneReadedAt(idx: Int): Boolean {
        val e = configGroups("replaymode").getOrNull(idx) ?: return false
        val scene = e.firstOrNull()?.lowercase() ?: return false
        if (scene.isEmpty()) return false
        var label = e.getOrNull(1) ?: ""
        if (label.isNotEmpty() && !label.startsWith("*")) label = "*" + label
        val rec = sceneReaded[scene + "|" + label] ?: return false
        return (rec.getOrNull(1) ?: 0) > 0        // rdscene[..].text > 0
    }

    /**
     * `isMusicOpen(n)`（system.nut:1490-1529）：
     * ```
     * if (::musicAllSeen || ::allSeen) return true;                    // L1494
     * local info = this.bgmlist[n];
     * case "string": return this.getFileReaded(info);                   // L1503-1504
     * ```
     * `config/musicmode.json` 是**扁平字符串数组**（52 条，`"PM_BGM001"`…），所以走 string 分支
     * ⇒ `getFileReaded("PM_BGM001")`；而 `getFileReaded` 先 `filename.tolower()` 再去 rdfile 查
     * （savesystem.nut:1030-1044）⇒ 查的是 `pm_bgm001`。
     *
     * `::musicAllSeen` 的初值是 false（init.nut:471），**全脚本没有任何赋值**（只有
     * `if (::musicAllSeen || ::allSeen)` 这种读，见 override.nut:4921/4990、system.nut:1373/1494）
     * ⇒ 它恒等于 `::allSeen`。rdfile 的替身是 `Flow.readed`（`unlocks.json` 的 `readedFiles`，
     * 导出时已是小写，见 Android/tools/make_unlocks.js:51）。
     */
    private fun musicOpen(name: String?): Boolean {
        if (allSeen) return true
        if (name.isNullOrEmpty()) return false
        return Flow.readed.contains(name.lowercase())
    }

    /** 第 idx 首是否解锁（脚本 `isMusicOpen(n)`，见 [musicOpen]）。给 MainActivity 的"点行播放前判"用。 */
    fun extraMusicOpen(idx: Int): Boolean =
        idx >= 0 && musicOpen(configList("musicmode").getOrNull(idx))

    /**
     * MUSIC 上下/滚动切换时**跳过未解锁曲**（EX32-②）。
     *
     * 脚本出处：`nextMusic()`（override.nut:4795-4821）与 `randomMusic()`（4823-4848）都是
     *   `while (n != c && !this.isMusicOpen(n)) n = (n + 1) % len;` —— 自动切歌**只落在已解锁曲**上。
     * ⚠️ 手工上下键在脚本里只是面板焦点（`m_focus`，L4433-4465 只判边界），**不跳过**；
     * 这里按用户要求把同一条 `isMusicOpen` 判据用到焦点移动/滚动落点上（见 notes §4 的"不知道"）。
     *
     * @param dir -1 = 往上/往前，+1 = 往下/往后
     * @param boxes 当前页的格子矩形（顺序 = `bt_NN`，MUSIC 1 列）
     * @return 新的 focus 下标；没得跳就返回原值
     */
    private fun musicFocusSkipLocked(dir: Int, boxes: List<FloatArray>): Int {
        if (extraTab != 1 || boxes.isEmpty()) return pageFocus
        val cols = maxOf(1, columnsOf(boxes))
        val rows = maxOf(1, boxes.size / cols)
        val n = configList("musicmode").size
        var f = pageFocus
        var hit = -1
        var room = false
        while (true) {
            val nf = f + dir * cols
            if (nf < 0 || nf >= rows * cols) break
            room = true
            f = nf
            // 可见窗口里的绝对曲目下标：`_val = _row*m_colmuns + m_pos*m_colmuns`（m_colmuns=1）
            val abs = screenParam + f
            if (abs >= n || musicOpen(configList("musicmode").getOrNull(abs))) { hit = f; break }
        }
        if (hit < 0) {
            // 窗口这个方向上没有下一行（焦点已在顶/底）⇒ 静默返回，不当成"跳过失败"刷日志
            if (room) AppLog.i("Plamemo", "extra: MUSIC focus=" + pageFocus + " 方向 " + dir +
                    " 全未解锁 → 焦点不动（isMusicOpen=0 全假）")
            return pageFocus
        }
        // 只在**真的跳过**（走了不止一步）时打这一行；普通换一根就是整一步，不刷屏
        val skipped = Math.abs(hit - pageFocus) / cols - 1
        if (skipped > 0) {
            AppLog.i("Plamemo", "extra: MUSIC focus " + pageFocus + "→" + hit + " 跳过 " + skipped +
                    " 首未解锁（曲目 idx=" + (screenParam + pageFocus + dir * cols) + ".." +
                    (screenParam + hit - dir * cols) + "，isMusicOpen=0；脚本 4808/4836 的 while 同判据）")
        }
        return hit
    }

    /**
     * EXTRA 页面板的**每格变量** —— 逐条照抄脚本 `override.nut`，一个数都不自己算：
     *   ALBUM  L3245-3363 / L3597-3606 → `bt_0N::no/new/disable` + `cur_x0/cur_0x/max_x0/max_0x::count`
     *   MUSIC  L4338-4422 / L4638-4672 → `bt_0N::no/playing`（+ `bt_06` 滚动预填）
     *   MOVIE  L5150-5194            → `bt_0N::no/new/disable`
     *   MEMORY L5382-5489 / L5491-5508 → `bt_0N::type/comment/unread/disable`（+ `bt_21..27` 预填）
     *
     * 「打开/隐藏」全部写成 `::disable`（引擎里 `setDisable(name,v)` 就是 `setVariable("name::disable", v)`，
     * motionpanel.nut:391-395）—— 由数据里的 `disable` 参数决定画什么：
     * ALBUM/MOVIE 帧 1 = 整格透明；MEMORY 帧 1 = 占位图 `tex#000/0000`。
     *
     * @param param 面板的滚动/翻页位置：album=页码、music/memory=列表首行下标、movie=聚焦格
     * @param state 当前播的状态名（只有 album 的 `left`/`right` 会让 `bt_09..17` 参与动画）
     */
    private fun extraPanelVars(obj: String, param: Int, state: String): Map<String, Float> {
        // EX292：把 nploop 覆盖值推给 MUSIC 的 MotionDoc（每帧赋值，doc 是懒加载的）
        if (obj.startsWith("pm_extra_music")) motion(obj)?.nowPlayingLoop = nowPlayingLoop
        val v = HashMap<String, Float>()
        when (obj) {
            "album" -> {
                val gs = configGroups("cgmode")
                val per = 9
                val pg = param
                // ── 当前页：bt_00..bt_08（`_col + _row*3`，0 基）· L3260-3288 ──
                for (i in 0 until per) {
                    val idx = pg * per + i
                    val nm = "bt_%02d".format(i)
                    // `select` = 格内焦点（引擎 `setSelect`，motionpanel.nut:892-910 的 onEnter/onLeave）：
                    // 原版 `setupPanel` 末尾就 `setMotionFocus(this.m_focus)`（ALBUM override.nut:3292），
                    // 引擎给焦点格 `setSelect(2)`（over，71 帧带框）⇒ **第 1 格默认带蓝色焦点框**。
                    // EX24 之前这里没喂 `select`，等于 ALBUM 格子永远 off（用户报"没有焦点框"）。
                    v[nm + "::select"] = slotSel.getOrElse(i) { 0 }.toFloat()
                    v[nm + "::disable"] = 1f
                    if (idx >= gs.size) continue          // 超出条目数 ⇒ 保持 disable=1
                    v[nm + "::disable"] = 0f
                    v[nm + "::no"] = 0f
                    v[nm + "::new"] = 0f
                    val g = gs[idx]
                    // `isCgOpen(_val)` = 列表项非空 && (::allSeen || isCgView)（override.nut L3612）
                    if (allSeen || g.any { Flow.readed.contains(it.lowercase()) }) {
                        v[nm + "::no"] = (idx + 1).toFloat()
                        // `!getArraySystemFlag("album", _val, 1)`（L3277）
                        v[nm + "::new"] = if (arrayFlag("album", idx) == 0) 1f else 0f
                    }
                }
                // ── 翻页预填：bt_09..bt_17（槽位 + m_page_size）· L3295-3362 ──
                // move<0（左）→ _page = page+1（越界回 0）；move>0（右）→ _page = page-1（越界回 max-1）。
                // 只写 `no`/`disable`，**不写 `new`**（脚本也是这样，NEW 角标在翻页里不更新）。
                val turn = when (state) { "left" -> -1; "right" -> +1; else -> 0 }
                if (turn != 0) {
                    val pages = maxOf(1, (gs.size + per - 1) / per)
                    val op = if (turn < 0) {
                        val p = pg + 1
                        if (p > pages - 1) 0 else p
                    } else {
                        val p = pg - 1
                        if (p < 0) pages - 1 else p
                    }
                    for (i in 0 until per) {
                        val idx = op * per + i
                        val nm = "bt_%02d".format(i + per)
                        v[nm + "::disable"] = 1f
                        if (idx >= gs.size) continue
                        v[nm + "::disable"] = 0f
                        v[nm + "::no"] = 0f
                        val g = gs[idx]
                        if (allSeen || g.any { Flow.readed.contains(it.lowercase()) })
                            v[nm + "::no"] = (idx + 1).toFloat()
                    }
                }
                // ── 页码：update_counter() · L3597-3606 ──
                val pgn = pg + 1
                val pmax = maxOf(1, (gs.size + per - 1) / per)
                v["cur_x0::count"] = (pgn / 10).toFloat()
                v["cur_0x::count"] = (pgn % 10).toFloat()
                v["max_x0::count"] = (pmax / 10).toFloat()
                v["max_0x::count"] = (pmax % 10).toFloat()
            }
            "music" -> {
                // ── 5 行：bt_01..bt_05（1 基）· L4349-4362 ──
                // `_val = _col + _row*m_colmuns + m_pos*m_colmuns`（m_colmuns=1）⇒ _val = row + pos；
                // `no = _val+1`（`on_parts` 54 帧 = 帧 0 空 + 帧 1..52 = 52 张曲名图）。
                // MUSIC **没有 disable/new**（规格 §3.2），所以不写。
                val n = configList("musicmode").size
                val names = configList("musicmode")
                for (i in 0 until 5) {
                    val idx = param + i
                    val nm = "bt_%02d".format(i + 1)
                    // `setupPanel` L4354-4360 逐字：先 `setVariable(_name, 0)`，
                    // **只有** `isMusicOpen(_val)` 为真才写 `_val+1`。
                    // EX32-②（用户问的"未解锁判据"，核对原版对锁定行**写什么变量**）：
                    //   原版 MUSIC **只有 `no` 一个变量**，锁定行 = `no` 停在第 0 帧（`bt_panel/on_parts`
                    //   的 54 帧里帧 0 = 空），**没有 `disable`** —— 与 ALBUM/MOVIE（`setDisable`）、
                    //   MEMORY（`disable`）都不同。所以这里**不要**给锁定行补 `disable`（那就是自己造变灰）。
                    // `isMusicOpen`（system.nut:1490-1529）：`musicAllSeen || allSeen` 直接真；
                    // 否则 bgmlist[n] 是字符串 ⇒ `getFileReaded("pm_bgm0NN")`（tolower 后在 rdfile 里）。
                    // 漏掉这个判据的话，**全新存档也会把 52 首曲名全画出来**（实测 fresh=1 时如此，
                    // 见 work/_ex8_shots/fresh4/music.png 的旧版）。
                    v[nm + "::no"] = if (idx < n && musicOpen(names.getOrNull(idx))) (idx + 1).toFloat() else 0f
                    // `setPlayingIcon()` L4638-4672：先全清 0，再把正在播的那行置 1
                    // （`m_no - m_pos` 那一行 → `bt_panel/playing` 的 `playing=1`：帧 1 = ‖ 图标
                    //   `tex#000/0003` + 挂上 `bt_panel/nowplaying` 那条 ♪NOW PLAYING 动画，
                    //   见 `bt_panel/playing.nowplaying` 的 t=1 帧）
                    //
                    // EX44（用户第 2 条："MUSIC 暂停时也是有动态效果，和播放时一样"）：
                    // 判据必须是**真的在放音**，不能只看"选中了哪一首"。脚本就是这么写的 ——
                    // `setPlayingIcon()`（override.nut:4651-4671）先 `cleanUpIcon()`，再
                    // `if (!this.isMusicPlaying()) { this.cleanUpIcon(); return; }`（L4661-4665），
                    // 只有 isMusicPlaying() 为真才把那一行 `playing` 置 1。
                    // 判据用 AudioPlayer.isBgmAudible()（EX44 新增的 @Volatile 标记；GL 线程要读，
                    // 不能直接读非 volatile 的 bgm 字段）。
                    // 只按 musicSel 判的后果：EX25-③/EX43 关页会把 BGM 停掉（musicObj.stop(500)），
                    // 但 musicSel 还留着 ⇒ 那一行 `playing` 一直是 1 ⇒ bt_panel/playing 的 t=1 帧
                    // 一直挂着 bt_panel/nowplaying（♪ 那条 81 帧循环动画，t=0/3/6/9/12… 七个音符依次
                    // 上跳 5px）⇒ 声音停了、图标却"和播放时一样"在动。
                    // 数据侧核对：playing=0 ⇒ 该状态参数 tt=0 ⇒ `nowplaying` 层的 t=0 帧没有 content
                    // （bt_panel/playing 的 frameList = [t0 空, t1 有 content, t2 终止]），MotionDoc.segAt
                    // 落到"无 content 的帧"直接返回 null（MotionDoc.kt 的 segAt L392-410）⇒ 那一层
                    // 根本不会被画出来，动画自然停。
                    v[nm + "::playing"] =
                        if (musicSel == idx && (AudioPlayer.isBgmAudible() || musicForce)) 1f else 0f
                    // `select` = **格内焦点**（引擎 `setSelect`，motionpanel.nut:849-910）：
                    //   2(over) = 60 帧淡入动画（帧末就是高亮底板 `tex#000/0011`，674×58），
                    //   3(out)  = 16 帧淡出，0(off) = `tex#000/0010`，1(on) = 静态高亮。
                    // 值由 [applyCellFocus] 按引擎顺序推进；动画由实例时钟播（见 MotionDoc.instanceClock）。
                    v[nm + "::select"] = slotSel.getOrElse(i) { 0 }.toFloat()
                }
                // ── 滚动预填：bt_06（唯一的窗口外槽）· L4370-4421 ──
                val move = when (state) { "up" -> -1; "down" -> +1; "up_scroll" -> -1; "down_scroll" -> +1; else -> 0 }
                if (move != 0) {
                    val val0 = if (move < 0) (param + 1 + 5) else (param - 1 + 1)
                    val nm = "bt_06"
                    // 预填槽同样要过 `isMusicOpen(_val-1)`（L4381 / L4407）
                    v[nm + "::no"] =
                        if (val0 - 1 in 0 until n && musicOpen(names.getOrNull(val0 - 1))) val0.toFloat() else 0f
                    // EX44：判据同主 5 行（必须真的在放音，见上面 playing 的注释）
                    v[nm + "::playing"] =
                        if (musicSel == val0 - 1 && (AudioPlayer.isBgmAudible() || musicForce)) 1f else 0f
                }
                // 一条**变即打**的摘要：MUSIC 的三件事（曲名帧号 `no` / 选中 `select` / 播放 `playing`）
                // 逐行落日志，验收时不用猜画面。低频：只在 (pos, sel, focus) 变化时打一行。
                val key = "m/$param/$musicSel/$pageFocus"
                if (key != lastMusicVarsLog) {
                    lastMusicVarsLog = key
                    val sb = StringBuilder()
                    for (i in 0 until 5) {
                        val idx = param + i
                        val nm = "bt_%02d".format(i + 1)
                        if (i > 0) sb.append(" | ")
                        sb.append(nm).append(" idx=").append(idx)
                        sb.append(" no=").append(v[nm + "::no"] ?: 0f)
                        sb.append(" select=").append(v[nm + "::select"] ?: 0f)
                        sb.append(" playing=").append(v[nm + "::playing"] ?: 0f)
                    }
                    AppLog.i("Plamemo", "extra: music vars pos=$param sel=$musicSel " +
                            "focus=$pageFocus :: $sb")
                }
                // ── EX46-①：逐帧取证（用户要求"停播后 select 值 + 实例时钟"）。 ──
                // `select` 一变就无条件打一行（低频：只在点行/换焦点时变）：值本身就能证明
                // "停止播放时没有动过 select"（停止只写 `playing`，见 syncSlotResets 的注释）。
                val selKey = (0 until 5).joinToString(",") { slotSel.getOrElse(it) { 0 }.toString() }
                if (selKey != lastMusicSelLog) {
                    lastMusicSelLog = selKey
                    AppLog.i("Plamemo", "extra: MUSIC select5=[" + selKey + "] f=" + frameCount +
                            " focus=" + pageFocus + " musicSel=" + musicSel +
                            " audible=" + AudioPlayer.isBgmAudible())
                }
                // EX33 / EX46：`--ei musicdbg 1` 逐帧表（见 [musicDbgOn]）
                // `instSel5` = 每格（bt_01..bt_05 这棵子树）**最年轻实例**已经播了多少帧
                // （MotionDoc.instanceAge）。判据：停止播放后它必须**单调递增**；
                // 若某帧掉回 0.x，就是"实例时钟被清零 ⇒ over/press/曲名从 t=0 重播"又回来了。
                if (musicDbgOn) {
                    val sels = (0 until 5).map { slotSel.getOrElse(it) { 0 } }.joinToString(",")
                    val nos = (0 until 5).map { (v["bt_%02d::no".format(it + 1)] ?: 0f).toInt() }
                        .joinToString(",")
                    val mdoc = motion("pm_extra_music")
                    val inst = (0 until 5).map { i ->
                        // 排除 "/playing" 那棵子树：♪ 的实例本来就会随内容切换重建，
                        // 这里要证的是 select/曲名那一支的时钟没被清零。
                        mdoc?.instanceAge("bt_%02d".format(i + 1), exclude = "playing")
                            ?.let { f1(it) } ?: "-"
                    }.joinToString(",")
                    AppLog.i("Plamemo", "musicFrame f=" + frameCount + " state=" + state +
                            " param=" + param + " focus=" + pageFocus + " sel=" + musicSel +
                            " sel5=[" + sels + "] no5=[" + nos + "] instSel5=[" + inst + "]" +
                            " audible=" + AudioPlayer.isBgmAudible())
                }
            }
            "movie" -> {
                // ── 9 格：bt_01..bt_09（1 基）· L5160-5187 ──
                // 先全 `setDisable(_name, 1)`，只有 `_val < getMovieCount()` 才置 0、写 no/new。
                // 8 条数据 ⇒ `bt_09` 永远 disable=1 ⇒ 数据里 `thumbnail/disable` 帧 1 是整格 opa=0。
                val names = configList("moviemode")
                val n = names.size
                for (i in 0 until 9) {
                    val nm = "bt_%02d".format(i + 1)
                    v[nm + "::disable"] = 1f
                    if (i >= n) continue
                    v[nm + "::disable"] = 0f
                    v[nm + "::no"] = 0f
                    v[nm + "::new"] = 0f
                    val name = names[i]
                    // `isMovieOpen(_val)`：`getFileReaded("pm_mv001")` 这一位（L4986-5025）
                    if (allSeen || Flow.readed.contains(name.lowercase())) {
                        v[nm + "::no"] = (i + 1).toFloat()
                        // `!getArraySystemFlag("movie", _val, 1)`（L5178）—— 数据在 unlocks.json
                        // 的 `movie_00`（位图：1 位/部片；本存档 = 1 ⇒ 只有第 0 部「op」看过）
                        v[nm + "::new"] = if (arrayFlag("movie", i) == 0) 1f else 0f
                    }
                    // 聚焦格：`select=2`(over) ⇒ `thumbnail/over` 里那句 `waku_b`（聚焦框）
                    v[nm + "::select"] = if (i == screenParam) 2f else 0f
                }
            }
            "memory" -> {
                // ── 21 格：bt_00..bt_20（0 基，`_col + _row*7`）· L5391-5421 ──
                // 每格四变量：type=`no/1000`、comment=`no%1000`、unread、disable（L5401-5418 / L5487-5488）。
                val entries = configGroups("replaymode")
                val ids = configIds("replaymode")       // replaymode 每条的 [0] = 组号（cgmodelist[_val][0]）
                fun open(i: Int): Boolean {
                    // `isCgOpen` = 列表项非空 && (::allSeen || isCgView)（override.nut L5657）
                    // `isCgView` 在本类是**重写版**：查 rdscene（场景已读），见 [sceneReadedAt]
                    return isMemoryEntryOpen(i)
                }
                for (r in 0 until 3) for (c in 0 until 7) {
                    val k = c + r * 7
                    val nm = "bt_%02d".format(k)
                    v[nm + "::disable"] = 1f
                    // `select` = 格内焦点（引擎 `setSelect`，motionpanel.nut:849-910）：
                    //   2(over) 比 off 多一层 `cursor`（`bt_memory/on` 里的 tex#000/0002），
                    //   而且是 **60 帧**动画（帧末带 cursor）；3(out) = **20 帧**褪色。
                    // 原版打开面板就 `setMotionFocus(m_focus=0)`（L5423），所以第 1 格带 cursor ——
                    // 参考帧 `work/_rec_extra_tmp/st_45.30.png` 左上角那圈青色描边。
                    v[nm + "::select"] = slotSel.getOrElse(k) { 0 }.toFloat()
                    val idx = param + k
                    if (idx >= entries.size) continue
                    // 清零三个参数再解锁（脚本 L5401-L5404 的顺序）
                    v[nm + "::type"] = 0f
                    v[nm + "::comment"] = 0f
                    v[nm + "::unread"] = 0f
                    v[nm + "::disable"] = 0f
                    if (!open(idx)) continue
                    val id = ids.getOrNull(idx) ?: 0
                    if (id <= 0) continue
                    v[nm + "::type"] = (id / 1000).toFloat()          // selectType
                    v[nm + "::comment"] = (id % 1000).toFloat()       // selectComment
                    // 未读位 `diary`：`!getArraySystemFlag("diary", _val, 1)`（L5410）。
                    // 数据在 unlocks.json 的 `diary_00`（1 位/条）；运行时进过正文页的再置位（L5950）。
                    v[nm + "::unread"] =
                        if (diarySeen.contains(idx) || arrayFlag("diary", idx) != 0) 0f else 1f
                }
                // ── 滚动预填：bt_21..bt_27（`_col + m_rows*m_columns`）· L5430-5475 ──
                val move = when (state) { "up" -> -1; "down" -> +1; "up_scroll" -> -1; "down_scroll" -> +1; else -> 0 }
                if (move != 0) {
                    // EX301：**预填行的下标口径修正**。PC 的 `m_pos` 是**行**
                    // （override.nut:5437 / 5460 的 `_val = _col + _row*m_columns + _pos*m_columns`），
                    // 我们的 `param` 是**格**（= 行×7），旧移植把 `_row*7`、`_pos*7` 一起照抄 ⇒ 又乘了一次 7。
                    // 结果只有 `m_pos=0` 恰好对上，其余全落到视口外 ⇒ 滚动那一行画的是**空白格**
                    // （用户 2026-11-13："memory 往下滑时，三列最下面那行直接消失，观感是空白格子滑下去"）。
                    // 把 PC 的两支换成格：
                    //   move < 0（up_scroll，m_pos 减）：`_row=2`、`_pos=m_pos+1` ⇒ (m_pos+3) 行 = param + 21
                    //   move > 0（down_scroll，m_pos 加）：`_row=-1`、`_pos=m_pos-1` ⇒ (m_pos-1) 行 = param - 7
                    val base = if (move < 0) param + 21 else param - 7
                    var filled = 0
                    for (c in 0 until 7) {
                        val nm = "bt_%02d".format(c + 21)
                        v[nm + "::disable"] = 1f
                        val idx = base + c
                        if (idx < 0 || idx >= entries.size) continue
                        v[nm + "::type"] = 0f
                        v[nm + "::disable"] = 0f
                        if (!open(idx)) continue
                        val id = ids.getOrNull(idx) ?: 0
                        if (id <= 0) continue
                        v[nm + "::type"] = (id / 1000).toFloat()
                        v[nm + "::comment"] = (id % 1000).toFloat()
                        filled++
                    }
                    // EX301 取证（`--ei memdbg 1`）：预填行的**下标与命中数** —— 全 0 就是"空白格滑进来"
                    if (memDbg && memDbgLeft > 0) {
                        memDbgLeft--
                        AppLog.i("Plamemo", "memory prefill: move=" + move + " param=" + param +
                                " base=" + base + " filled=" + filled + "/7 total=" + entries.size)
                    }
                }
            }
        }
        // EX24：**按下闪一下** —— 被按的那一格在闪的这 13 帧里 `select=4`（press），
        // 覆盖该页原本算出的值（0/off 或 2/over）。出处 motionpanel.nut:1206-1217
        // `onPress` → `setSelect(4, 1)`；层级名与各页的槽号规则同 [extraPanelVars] 的三个分支：
        //   album bt_00..bt_08（0 基）、music/movie bt_01..（1 基）、memory bt_00..bt_20（0 基）。
        // EX25：这里同时**锁存 press 的起始帧号**（[pressCellActiveOrLatch]）—— 这是唯一
        // 「真的把 select=4 喂进面板」的地方，所以在这里数的帧就一定是画了 press 的帧。
        val pc = pressCellActiveOrLatch()
        if (pc >= 0) {
            val nm = when (obj) {
                "music", "movie" -> "bt_%02d".format(pc + 1)
                else -> "bt_%02d".format(pc)
            }
            v[nm + "::select"] = 4f
        }
        return v
    }

    /**
     * 面板级参数（不是格子的）：脚本里写成 `_panel.setVariable("slider", v)` / `"title"`。
     *   · MUSIC  `slider = m_pos / m_pos_max`（L4366-4367）→ `base_slider/slider` 的连续参数
     *   · MEMORY `slider = m_pos / m_pos_max`（L5427-5428）、`title = isCgOpen(n) ? n+1 : 0`（L5491-5508）
     * 数据里 `slider` 是 `discretization:0` 的连续参数（division 1），所以直接把 0..1 传进去，
     * 由 `MotionDoc.ParamSpec` 换算成帧位置（见 notes §3）。
     */
    private fun extraPanelPrms(obj: String, param: Int, state: String = ""): Map<String, Float> {
        val m = HashMap<String, Float>()
        when (obj) {
            "music" -> {
                // `m_pos_max = getMusicCount() - m_rows`（override.nut L4304）；`m_colmuns = 1`（L4288）
                // ⇒ 我们的 `param`（格）= `m_pos`（行），所以滑块直接用 param。
                val n = configList("musicmode").size
                val cols = maxOf(1, extraCols())
                val rowsVisible = maxOf(1, extraCells() / cols)
                val maxPos = maxOf(1, n - rowsVisible)
                m["slider"] = ((param / cols).toFloat() / maxPos).coerceIn(0f, 1f)
            }
            "memory" -> {
                // `m_pos_max = ceil(getCgCount()/m_columns) - m_rows`（override.nut L5331-L5338）
                // `slider = m_pos / m_pos_max`（L5427-5428）—— 注意 `m_pos` 是**行**，我们的
                // `param` 是**格**（= m_pos*7），所以先除列数（L5395 的 `m_pos*this.m_columns`）。
                val entries = configGroups("replaymode")
                val n = entries.size
                val cols = maxOf(1, extraCols())
                val rowsVisible = maxOf(1, extraCells() / cols)
                val posRows = param / cols
                val maxPos = maxOf(1, (n + cols - 1) / cols - rowsVisible)
                m["slider"] = (posRows.toFloat() / maxPos).coerceIn(0f, 1f)
                // setupTitle(n)：`n = m_focus + m_pos*columns`（L5425），`isCgOpen(n) ? n+1 : 0`（L5500-5507）
                val idx = pageFocus + param
                m["title"] = if (allSeen || sceneReadedAt(idx)) (idx + 1).toFloat() else 0f
            }
        }
        // `scroll` —— **拖动滚动真正的驱动量**（之前漏了这个变量，所以拖动的行从来不移动）。
        // 数据侧：`music|memory` 的 `up_scroll`/`down_scroll` 都带参数
        // `{"id":"scroll","discretization":0,"division":30,"rangeBegin":0,"rangeEnd":1}`
        // （pm_extra_music.json / pm_extra_memory.json 的 `motion.up_scroll.parameter`），
        // 也就是**面板时间轴由这个变量拖**（`scroll=1` → 第 30 帧 = 位移 ∓80px 到位）。
        // 脚本侧：`SwipeControl.poll` 每帧 `m_swipe_val += 1.0/14.0` 并
        // `_panel.setVariable("scroll", m_swipe_val)`（override.nut:6192-6197 / 6212-6213 / 6224-6225），
        // 攒满 1.0 才允许下一行 ⇒ 一行 14 帧走完 30 帧的时间轴。
        // 键盘的 `up`/`down` 没有这个参数（`parameter=[]`），走的是面板自己的 t（tNow）。
        if (state.endsWith("_scroll")) {
            m["scroll"] = scrollPhase()
        }
        return m
    }

    /** 点左侧第 i 行 → 切到该页；`mbase` = 左侧标签板自动合成（正式流程默认开） */
    fun extraOpenTab(i: Int) {
        if (i < 0 || i >= EXTRA_TAB_PKG.size) return
        // 从「另一页」切过来时**窗口不动、只换内容**（用户报的第 3 条：PC 里切右侧界面容器不重弹）。
        // 只有从 EXTRA 菜单（`extraTab == -1`）第一次进页面时，才播一遍 `show` 让窗口滑进来。
        // EX50-①：交互路径上已经没有"页面开着直接切另一页"了（extraTapRow 一律先收起）；
        // `fromPage == true` 只剩调试入口（MainActivity 的 --ei extratab）会走到。
        val fromPage = extraTab >= 0
        extraTab = i
        screenParam = 0
        pageFocus = 0
        screenBase = true
        extraCgClear = true
        diaryIdx = -1                      // 换页就退出 DIARY 正文（正文页只挂在 MEMORY 页上）
        diaryHideT0 = 0L                   // EX28-①：换页/重开一律把正文 hide 状态丢掉（同上一行）
        // EX33-④ **预加载**：先把这一页的 motion doc 解析好，再 `setScreen`。
        // 出处：`motion(pkg)` 是懒加载的（`motionDocs` 缓存，首次调用才 `loadMotionJson` + `MotionDoc(s)`），
        // 而它是**在 GL 线程的 drawScreen 里**第一次被调的 —— 那一刻同一帧还要把这一页的十几张
        // `tex#00N-texture.png` 解码 + `texImage2D` 上去。实测抓到过这样一帧：
        //   `mean=0.0 dark%=100 parts=17 fade=0 motion=pm_extra_music st=normal anim=normal@0.0`
        // 即"doc 就绪了、部件算出来了、贴图全没交上去" ⇒ 整屏黑。先在这里解析（UI 线程一次，之后命中缓存），
        // 就不会再出现"doc 未就绪"的那一帧。
        motion(EXTRA_TAB_PKG[i])
        setScreen(EXTRA_TAB_PKG[i], "normal")
        // 打开一页 = 把左侧光标的 mode 也设成这一行：脚本 `goExtra("extra_music")` 先写
        // `m_extra_status.mode = 1`，再 `changeCursor(mode)`（override.nut:3061-3083）。
        // 少了这一步，用 `--ei extratab N` 直接开页时 `menuSelVals` 全是 0、底部说明条也会停在 ALBUM 那句。
        extraSel = i
        applyMenuCursor(i)
        // 进页面 = 引擎重建这批按钮（`MyMusicModeFunction.Init → setupPanel`、
        // `MyMemoryModeFunction.Init → setupPanel`，override.nut:4321-4324 / 5373-5376）：
        // 选中值归零后焦点格给 2(over)，实例时钟清零 ⇒ `over` 从第 0 帧播起。
        resetCellFocus(0)
        if (!fromPage) {
            transStart()
            startOpenProbe("extra")      // EX309：从点击到页面板 show 播完的帧数
        }
        AppLog.i("Plamemo", "extra: open tab=" + i + " (" + EXTRA_TAB_NAMES[i] + ") → " +
                EXTRA_TAB_PKG[i] + (if (fromPage) " normal@0f（窗口不动）" else " show@31f") + " cells=" +
                extraCellRects().joinToString(" | ") { r -> rectStr(r) })
    }

    /**
     * 翻页 / 滚动的**唯一入口**（键盘与甩动都走这里，两条输入不许各写一套）。
     *
     * `action` 用脚本的语义命名：
     *   "prev" / "next" —— ALBUM 翻一页（key 512/256 → `m_pageLeft/Right`，override.nut:3375-3402）；
     *                       DIARY 正文翻一篇（key 512/256 → `toPrev()/toNext()`，5790-5848）
     *   "up"   / "down" —— MUSIC / MEMORY 滚一行（key 64/128 → `pageUp/pageDown`，4433-4465 / 5524-5578）
     *
     * `via` 只用于日志（"key" / "flick" / "swipe" / "drag"），不影响行为。
     * `drag` = 这次调用来自**拖动**（`SwipeControl`）：只有拖动才允许用 `up_scroll`/`down_scroll`；
     * 键盘只走 `pageUp/pageDown` 的 `up`/`down`（override.nut:4571-4583、5597-5607、6211/6223）。
     * 返回 null = 这一步没有可用动作（例如 MOVIE 页没有翻页：`MyMovieModeFunction` 5073-5285 里
     * 没有 512/256/64/128，也没有 Flick/SwipeControl —— 脚本层确定没有翻页）。
     */
    fun extraNav(action: String, via: String, drag: Boolean = false,
                 ignoreScrollBusy: Boolean = false): String? {
        if (!extraIsOpen()) return null
        // EX32-④：同 [extraSwipe] —— 正文页只受 m_playing（diaryNavState）与关闭两拍约束，
        // 不被页面进场动画的 `extraBusy()` 挡（脚本 override.nut:5857/5877 只看 m_playing）。
        // EX33-③：`ignoreScrollBusy` 只给 [pumpPendingScroll]（排程的后续行）用 —— 它只放过
        // "面板自己在播 up/down/*_scroll"这一种 busy，其它门闩（hide / 黑罩 / CG / 正文关闭）照挡。
        if (diaryIdx < 0 && extraBusy() && !(ignoreScrollBusy && scrollTransActive())) {
            AppLog.i("Plamemo", "extra: $via $action 过渡中 → 忽略（busy）")
            return null
        }
        if (extraCgTex > 0 || extraCgPending != null) return null     // 看 CG 时不吃方向输入
        // ① DIARY 正文页：只认 prev / next（一篇一页）
        //
        // 脚本 MyReplayModeFunction.MainLoop（override.nut:5779-5905）的三条判据，逐条照抄：
        //   · 扫过未解锁：do { m_page 加减 1; if 越界 -> 夹住/停; if (isCgOpen(m_page) && !checkBlackList)
        //     { toPrev()/toNext(); break; } } while (1)（L5796-5812 / L5822-5844）
        //     ⇒ 翻一篇不是"下标 +1"，而是沿方向找下一篇【已解锁】的；一篇都没有就停在原地。
        //   · 到边界不翻、不回绕：if (m_page < 0) { m_page = 0; break; }（L5800-5804）/
        //     if (m_page >= m_page_max) { m_page = m_page_max - 1; ...; break; }（L5826-5836）。
        //   · 翻页期间算"在播动画"：toPrev/toNext 都置 m_playing = true（L5918 / L5933），由 Init2()
        //     在 onStop 里清掉（L5752-5758）⇒ 播完之前再翻一律不响应（EX31：这一拍就是数据里的动画）。
        if (diaryIdx >= 0) {
            val d = when (action) { "prev" -> -1; "next" -> +1; else -> return null }
            val total = diaryTotal()
            if (total <= 0) return null
            if (diaryNavState != null) {                              // 脚本 m_playing 门闩
                AppLog.i("Plamemo", "extra: diary $via $action 翻篇动画中（" + diaryNavState +
                        " 第 " + diaryNavFrame() + " 帧）→ 忽略（m_playing）")
                return "diary-busy"
            }
            // EX32-④：关闭两拍（`diary/hide` 31 帧）期间不翻篇 —— 脚本 `shutDown()` 是同步收尾，
            // 没有这个窗口；把它显式写出来（原来靠 extraBusy 顺带挡住，现在正文页不吃 extraBusy）。
            if (diaryHideT0 > 0L) {
                AppLog.i("Plamemo", "extra: diary $via $action 关闭动画中 → 忽略")
                return "diary-busy"
            }
            val old = diaryIdx
            var t = old + d
            var found = -1
            // 扫过未解锁：脚本 `if (this.isCgOpen(this.m_page) && !this.checkBlackList(this.m_page))`
            // （override.nut:5806 / 5838 / 5869 / 5895）—— 两条判据都在，[checkDiaryBlackList] 见下。
            while (t in 0 until total) {
                if (isMemoryEntryOpen(t) && !checkDiaryBlackList(t)) { found = t; break }
                t += d
            }
            if (found < 0) {
                AppLog.i("Plamemo", "extra: diary $via $action at edge idx=" + old + "/" + total +
                        "（脚本 5800-5804 / 5826-5836：到边界夹住不动，不回绕）")
                return "diary-edge"
            }
            if (found != old + d)
                AppLog.i("Plamemo", "extra: diary 跳过未解锁 " + (old + d) + ".." + (found - d) +
                        "（脚本 5806 / 5838 的 isCgOpen 判据）")
            startDiaryNav(if (d > 0) "next" else "prev", old, found)
            AppLog.i("Plamemo", "extra: diary $via " + action + " → idx=" + found +
                    " frame=t=" + (found + 1) + "/" + total + "（播 diary/" + diaryNavState + "）")
            return "diary:" + found
        }
        if (extraTab < 0) return null
        val boxes = extraCellRects()
        val per = maxOf(1, boxes.size)
        when (extraTab) {
            // ② ALBUM：翻页，且**回绕**（脚本 3378-3382 / 3393-3397 与 3417-3420 / 3431-3435 都是 wrap）
            0 -> {
                val d = when (action) { "prev" -> -1; "next" -> +1; else -> return null }
                val n = configGroups("cgmode").size
                val pages = maxOf(1, (n + per - 1) / per)
                val old = screenParam
                screenParam = ((screenParam + d) % pages + pages) % pages
                // ALBUM 的翻页动画在数据里是 `left`/`right`（不是 `show`）：它们把 9 格胶片放在
                // type=7 的 `clip` 裁剪窗里横向滑动 —— 这里按方向选状态，裁剪由渲染器的 scissor 负责。
                transStart(if (d < 0) "left" else "right")
                AppLog.i("Plamemo", "extra: album $via " + action + " page " +
                        (old + 1) + "→" + (screenParam + 1) + "/" + pages)
                return "page:" + screenParam
            }
            // ③ MUSIC / MEMORY：滚一行。一"行"= 面板的列数（数据：格子中心 x 的去重个数），
            //    MUSIC 5 行 ×1 列 ⇒ 1 格；MEMORY 7 列 ×3 行 ⇒ 一行 7 格。
            1, 3 -> {
                val d = when (action) { "up" -> -1; "down" -> +1; else -> return null }
                val cols = columnsOf(boxes)
                val n = if (extraTab == 1) configList("musicmode").size
                        else configGroups("replaymode").size
                val rowsVisible = maxOf(1, boxes.size / cols)
                // `m_pos_max`（**行**单位）：MUSIC = getMusicCount() - m_rows（override.nut L4304）；
                // MEMORY = ceil(getCgCount()/m_columns) - m_rows（L5331-L5338）。
                // MUSIC 走前者、MEMORY 走后者，两者数据恰好都等于"总行数 - 可见行数"，
                // 但这里按脚本各自的式子写，免得换数据时口径不同。
                val posMaxRows = if (extraTab == 1) maxOf(0, n - rowsVisible)
                                 else maxOf(0, (n + cols - 1) / cols - rowsVisible)
                val head = EXTRA_TAB_PKG[extraTab].removePrefix("pm_extra_").uppercase()
                // ── 键盘：**先过脚本的焦点门槛**（不是无条件滚）──
                //   MUSIC  override.nut L4433-4448（上）/ L4450-4465（下）
                //   MEMORY override.nut L5533-5548（上）/ L5550-5565（下）
                //   上：`if (m_focus < m_colmuns*1)`；下：`if (m_focus >= m_colmuns*(m_rows-1))`
                // 门槛不成立时，方向键交给引擎的格内光标（moveCursor，motionpanel.nut:4611-4632）：
                // 焦点在页内换一行，**不滚**。滚动本身是 `m_pos--/m_pos++`（先夹边界）再
                // `pageUp()/pageDown()`（L4444/L4461、L5544/L5561）。
                if (!drag) {
                    val fr = (pageFocus / cols).coerceIn(0, rowsVisible - 1)
                    if (d < 0 && fr > 0) {
                        // EX32-②：MUSIC 换焦点时跳过未解锁曲（脚本 4808/4836 的 while 判据）
                        val nf = if (extraTab == 1) musicFocusSkipLocked(-1, boxes)
                                 else (pageFocus - cols).coerceAtLeast(0)
                        pageFocus = nf; applyCellFocus(nf)
                        AppLog.i("Plamemo", "extra: $head key up → 焦点 ${fr}→${pageFocus / cols}" +
                                "（未到顶行，不滚；脚本 L" + (if (extraTab == 1) "4434" else "5534") + "）")
                        return "focus:" + pageFocus
                    }
                    if (d > 0 && fr < rowsVisible - 1) {
                        val nf = if (extraTab == 1) musicFocusSkipLocked(+1, boxes)
                                 else (pageFocus + cols).coerceAtMost(boxes.size - 1)
                        pageFocus = nf; applyCellFocus(nf)
                        AppLog.i("Plamemo", "extra: $head key down → 焦点 ${fr}→${pageFocus / cols}" +
                                "（未到底行，不滚；脚本 L" + (if (extraTab == 1) "4451" else "5551") + "）")
                        return "focus:" + pageFocus
                    }
                }
                // ── 滚一行：`m_pos--/++` 越界就夹住、**且不播动画**（脚本 `if (m_pos < 0) m_pos = 0
                //    else pageUp();` —— 夹住时那条 else 不执行）──
                val old = screenParam
                val oldRow = old / cols
                val newRow = oldRow + d
                if (newRow < 0 || newRow > posMaxRows) {
                    AppLog.i("Plamemo", "extra: $head $via $action 撞墙 pos=$oldRow" +
                            " max=$posMaxRows（脚本夹住不动）")
                    return "scroll-edge"
                }
                screenParam = newRow * cols
                // ── EX33-③：滚动**不改焦点**，焦点必须留在**新窗口内** ──
                // 脚本出处：
                //   · `pageUp/pageDown`（override.nut L4571-4583 / L5597-5607）只动 `m_pos` + `setupPanel`，
                //     **从不写 m_focus**；
                //   · `SwipeControl` 每滚一行，除了 `setupPanel(±1)` 还会把**触摸开始时捕获的**
                //     `m_swipe_focus` 重新 `setMotionFocus` 回去（**6216 / 6228**，释放那一拍 6178 同款），
                //     也就是"焦点槽位不变、内容在它下面换"—— 这才是原版的样子。
                // ⇒ 我们的 `pageFocus` 是**窗口内槽位号**（0..rows-1），滚动后先夹回新窗口；
                //   只有"焦点这一槽滚到未解锁曲上"时，才顺着滚动方向挪（判据同 nextMusic 的 while，4808）。
                //   以前这里少了"夹回新窗口"这一步，理论上能出现越界/回绕（`musicFocusSkipLocked` 的入参
                //   语义就是槽位号，超出 rows 就会算出窗口外的行）。
                if (extraTab == 1) {
                    val slots = maxOf(1, rowsVisible) * maxOf(1, cols)
                    val f0 = pageFocus.coerceIn(0, slots - 1)
                    if (f0 != pageFocus) {
                        AppLog.i("Plamemo", "extra: MUSIC 焦点夹回窗口 pageFocus=$pageFocus → $f0" +
                                "（槽位 0.." + (slots - 1) + "）")
                        pageFocus = f0; applyCellFocus(f0)
                    }
                    val shown = screenParam + f0
                    if (shown >= n || !musicOpen(configList("musicmode").getOrNull(shown))) {
                        val nf = musicFocusSkipLocked(d, boxes).coerceIn(0, slots - 1)
                        if (nf != f0) {
                            pageFocus = nf; applyCellFocus(nf)
                            AppLog.i("Plamemo", "extra: MUSIC 滚到未解锁曲 idx=" + shown +
                                    " → 焦点 $f0→$nf（新窗口槽位，夹在 0.." + (slots - 1) + "）")
                        } else {
                            AppLog.i("Plamemo", "extra: MUSIC 滚到未解锁曲 idx=" + shown +
                                    " 但该方向没有已解锁行 → 焦点不动（isMusicOpen=0 全假）")
                        }
                    }
                }
                // 脚本 `pageUp/pageDown`：`setMotion("up"/"down", true)` + `setupPanel(∓1)`
                // （override.nut L4571-4583 / L5597-5607）。数据里 `music|memory/up|down` 就是
                // 80px/20 帧的滚动，`up_scroll|down_scroll` 才是拖动版（80px/30 帧）
                // —— 拖动**只**走 `*_scroll`（唯一触发点 SwipeControl L6211/L6223）。
                // 走这条状态，面板自己的 `scroll` 容器 + `bt_06`/`bt_21..27` 预填槽才会一起动。
                val stt = when {
                    drag && d > 0 -> "down_scroll"
                    drag && d < 0 -> "up_scroll"
                    d > 0 -> "down"
                    else -> "up"
                }
                transStart(stt)
                AppLog.i("Plamemo", "extra: $head $via $action → $stt pos " +
                        oldRow + "→" + newRow + " cell=" + screenParam + " cols=" + cols +
                        " rows=" + rowsVisible + " max=" + posMaxRows + " focus=" + pageFocus)
                return "scroll:" + screenParam
            }
        }
        AppLog.i("Plamemo", "extra: " + EXTRA_TAB_PKG[extraTab].removePrefix("pm_extra_").uppercase() +
                " $via " + action + " → 无翻页（MOVIE）")
        return null
    }

    /** 还差几行要滚（正 = 往下/往后，负 = 往上/往前）；每次只发一行 */
    private var pendingScroll = 0
    /** 下一次允许发排程滚动行的帧号（`frameCount` 口径） */
    private var scrollNextAt = 0
    /** 当前这一行滚动的起始帧（`scroll` 参数从这一刻开始 0→1，见 [scrollPhase]） */
    @Volatile private var scrollStepAt = 0

    /**
     * `scroll` 参数当前的相位（0..1）：从本行开始那一刻算起，走满 [SWIPE_STEP_FRAMES] 帧到 1。
     * 契约见脚本 `SwipeControl:6192` 的 `m_swipe_val += 1.0/14.0`。
     */
    private fun scrollPhase(): Float =
        ((frameCount - scrollStepAt).toFloat() / SWIPE_STEP_FRAMES).coerceIn(0f, 1f)

    /**
     * 拖动每行之间的帧数 —— 脚本 `SwipeControl:6192` 的 `m_swipe_val += 1.0 / 14.0`，
     * 到 `1.0` 才放下一行（L6195-6205）⇒ **14 帧/行**。这不是新造的节流：它就是
     * "一次拖动可以滚好几行"的唯一节拍来源（速度/加速度那三个变量脚本里没人读，见
     * `work/_ex7_notes.md` 的记录）。
     */
    private val SWIPE_STEP_FRAMES = 14

    /** 当前这段转场是不是**面板自己的**滚动动画（`up`/`down`/`up_scroll`/`down_scroll`）。
     *  只有这种 busy 允许排程的后续行穿过（脚本 `SwipeControl:6211/6223` 就是这么叠着发的）。 */
    private fun scrollTransActive(): Boolean =
        transOn && (transState == "up" || transState == "down" ||
                    transState == "up_scroll" || transState == "down_scroll")

    /**
     * 发下一行滚动（如果有）。返回 `extraNav` 的结果，没有待滚返回 null。
     * 由 [extraSwipe] 首次触发；后续行由 `drawScreen` **按 14 帧节拍**放（见 SWIPE_STEP_FRAMES），
     * 不等上一段动画播完 —— 脚本每次 `setMotion("down_scroll", true)` 都是重播，
     * 连续几行因此是一段连贯滑动，而不是"一格一格停住"。
     */
    fun pumpPendingScroll(): String? {
        if (pendingScroll == 0) return null
        val act = if (pendingScroll < 0) "up" else "down"
        scrollStepAt = frameCount
        // EX33-③：**这次调用必须绕过"面板自己在滚"的那道 busy**。
        // 脚本 `SwipeControl.poll` 的 m_swipe_running 分支（override.nut:6207-6230）每凑够 14 帧就
        // `setMotion("up_scroll"/"down_scroll", true)` + `setupPanel(∓1)` + `setMotionFocus` ——
        // **不等上一段动画播完**（这正是"一次拖动滚好几行"的唯一节拍来源）。
        // 我们这里 `down_scroll` 的数据动画是 30 帧，而节拍是 14 帧 ⇒ 第 2 行起每一拍都落在
        // `extraBusy()`（transOn 还在）里，被 `extraNav` 直接 return null，于是排程被整队丢掉：
        // 实测一次 dy=-240 的手势打了 `排程 4 行`，却只滚了 1 行（`pos 0→1`），剩下的 3 行消失。
        val r = extraNav(act, "swipe", drag = true, ignoreScrollBusy = true)
        if (r == null) {
            // 只有"被别的门闩挡住"（hide/黑罩/CG/正文关闭）才会 null —— 这时保留排程，下一拍再试，
            // 不能像以前那样 pendingScroll = 0 把队列丢掉（那会让"滑 4 行只动 1 行"永远复现）。
            AppLog.i("Plamemo", "extra: 排程滚动暂停（被其它门闩挡住，剩 " + pendingScroll + " 行）")
            return null
        }
        if (r == "edge" || r.startsWith("scroll-edge")) {
            pendingScroll = 0
            return r
        }
        pendingScroll -= if (pendingScroll < 0) -1 else 1
        if (pendingScroll == 0) AppLog.i("Plamemo", "extra: 排程滚动结束")
        return r
    }

    /** 一屏的列数 = 格子中心 x 的去重个数（MUSIC=1、MEMORY=7、ALBUM/MOVIE=3）。纯几何，无魔数 */
    private fun columnsOf(boxes: List<FloatArray>): Int {
        if (boxes.isEmpty()) return 1
        val xs = boxes.map { Math.round(it[0] + it[2] / 2f) }.distinct()
        return maxOf(1, xs.size)
    }

    /**
     * [columnsOf] 的缓存版（面板几何在一页里是常量，没必要每帧都算一遍 `areaBoxes`）。
     * 缓存键是包名，换页自动失效 —— 所以不会串到别的面板上。
     */
    private var colsCachePkg = ""
    private var colsCacheVal = 0
    private var cellsCacheVal = 0
    private fun extraCols(): Int {
        if (screenMotion != colsCachePkg || colsCacheVal <= 0) {
            val boxes = extraCellRects()
            colsCacheVal = columnsOf(boxes)
            cellsCacheVal = boxes.size
            colsCachePkg = screenMotion
        }
        return colsCacheVal
    }

    /** 可见格数（同上，一并缓存）；可见行数 = 它 / 列数 */
    private fun extraCells(): Int {
        if (screenMotion != colsCachePkg || cellsCacheVal <= 0) extraCols()
        return maxOf(1, cellsCacheVal)
    }

    // ---- 甩动/滑动阈值（脚本数值搬运；**单位未定 → 初值，待实机校准**）----
    /**
     * `FlickControl(this, 120)`（override.nut:3171 ALBUM / 5722 DIARY）里的 120。
     * 脚本里单位没写（`getMovePos()` 的坐标系没有文档），这里按 **960×544 舞台像素**取初值。
     * 判据同脚本：`if (abs(_move) >= m_scale) flick = ±1`（6329-6342）。
     */
    private val FLICK_PX = 120f

    /**
     * EX296：**CG 鉴赏**专用的甩动门槛（舞台 px）。用户 2026-11-13："滑动距离检测再小点"。
     * 网格翻页/滚动仍用脚本原值 [FLICK_PX]=120（那是 `FlickControl(120)` 的原文，
     * 动了会连带 ALBUM/DIARY 翻页手感）；CG 里只有"换变体"一件事，门槛可以放宽到 60。
     */
    @Volatile var cgFlickPx = 60f
    /**
     * EX300：**ALBUM 网格页**横扫翻页的位移门槛（舞台 px）。用户 2026-11-13："把 album 的网格页
     * 滑动翻页判断弄小点"。脚本 `FlickControl(120)` 的 120 舞台 px ≈ 250 设备 px，手机上要甩很远
     * 才翻页，手感发钝 ⇒ 默认 **60**（≈125 设备 px，与 CG 换变体的 [cgFlickPx] 同一量级）。
     * **只放宽网格页**：DIARY 正文页仍用脚本原值 [FLICK_PX]=120（那是"翻一篇正文"，误触代价更高）。
     * `--ei gridflick N` 可覆盖（填 120 = 回到脚本原值）。
     */
    @Volatile private var extraGridFlickPx = 60f
    fun setExtraGridFlickPx(v: Int) { if (v > 0) extraGridFlickPx = v.toFloat() }
    /** `SwipeControl(this, 60)`（4306 MUSIC）= 60 px 一行；`SwipeControl(this, 80)`（5345 MEMORY）= 80 px 一行 */
    private val SWIPE_PX_MUSIC = 60f
    private val SWIPE_PX_MEMORY = 80f
    /**
     * EX300：MUSIC/MEMORY 竖滑"滚一行"的**最小位移**（舞台 px）。0 = 现算 `scale/6`。
     * 用户 2026-11-13："music 和 memory 竖滑判断弄小点"。
     * 原来是脚本 `m_scale/4` 的因子（MUSIC 15 / MEMORY 20 舞台 px ≈ 31/42 设备 px），实测偏钝 ⇒
     * 改 `scale/6`（10 / 13.3 舞台 px ≈ 21/28 设备 px）。
     * **只动"算不算一次滚动"**：每行对应的位移 `scale` 不动（那是"一滑滚几行"的手感，脚本原值）。
     * `--ei swipetrig N` 可填绝对舞台 px 覆盖。
     */
    @Volatile private var extraSwipeTriggerPx = 0f
    fun setExtraSwipeTriggerPx(v: Int) { if (v > 0) extraSwipeTriggerPx = v.toFloat() }
    /** Flick 的时长上限：`s_flick_limit = 60`（6253），按住超过 60 帧松手就不算甩动（6318） */
    private val FLICK_MAX_HOLD_FRAMES = 60
    /**
     * 横向**翻页**（ALBUM / DIARY）的按住上限：**移动端有意放宽到 120 帧 = 2.0 s**。
     *
     * 为什么放宽（EX34-③，用户真机"ALBUM 不能向左划"）：
     *   · 脚本 `s_flick_limit = 60` 是**鼠标甩动**的心智（一划就放），手机上「按住 → 再往左抹」是
     *     最常见的姿势，`holdFramesSince()` 按墙钟折算逻辑帧（`MainActivity:120`），按 1.05 s 就超 60 ⇒
     *     `ignored:hold`，用户看到的是"完全没反应"（不是"翻页太慢"）。
     *   · 120 px 的位移门槛**保持脚本值不动**（`FLICK_PX`，1:1 舞台坐标）；只放宽"按多久还算甩动"。
     *   · 只放宽**横向翻页**这一支；看 CG 时的那一支（[extraSwipe] 的 cg 分支）仍是 60 帧 ——
     *     那是 `MyCGViewFunction` 的按键语义，不是翻页。
     */
    private val FLICK_MAX_HOLD_FRAMES_PAGE = 120
    /** Swipe 的时长下限：`s_swipe_limit = 10`（6019），按住 ≤10 帧不算滑动（6094） */
    private val SWIPE_MIN_HOLD_FRAMES = 10
    /**
     * `dragdiff = 5`（motionpanel.nut:1111）：`onMouseMove` 里 `abs(dragx-x) > dragdiff` 或
     * `abs(dragy-y) > dragdiff` 即 `dragstart = true`，于是 `onMouseUp` 走 `onMotionDrag`，
     * **不**再执行按钮的 `exp`（1181-1204）。所以"位移 ≤5px"才是点击。
     */
    private val DRAG_DIFF = 5f
    /**
     * 脚本 `SwipeControl:6104` 的守卫：`m_touch_base_x > 432 || m_touch_x > 432` 直接 return。
     * 432 的单位也没写（按 480 宽 = 右 10%，按 960 宽 = 右 55%），硬套会让右半屏不能滑，
     * 所以**默认关**，要复现原版守卫时 `--ei xguard 1`。
     */
    @Volatile private var swipeXGuard = false
    fun setSwipeXGuard(b: Boolean) { swipeXGuard = b }
    private val SWIPE_GUARD_X = 432f

    /**
     * 甩动 / 滑动（脚本的 `FlickControl` / `SwipeControl`）。
     *
     * 单位：**未定**。脚本里 `getMovePos()` 的坐标系没有写明，而 `FlickControl(120)` /
     * `SwipeControl(60)` / `SwipeControl(80)` 的第二个参数与它同单位。这里取
     * **舞台像素（960×544）**——依据是 `init.nut:22-23` 的 `TARGET_SYSTEM="VITA"` ⇒ `::SCWIDTH=960 /
     * ::SCHEIGHT=544`，而脚本所有 `setVariable` 的坐标、`::SCHEIGHT` 的除法都在这个尺度上。
     * 若将来实机校准证明输入是窗口像素，则阈值要除以 letterbox 的 scale。**初值，待校准。**
     *
     * 方向（照抄脚本，不改手感）：
     *   · 横甩（ALBUM / DIARY）：`_move = x_now - x_down`（FlickControl:6329）
     *     `_move >= +120` → flick=+1 → **上一页**；`_move <= -120` → flick=-1 → **下一页**（3409-3441）。
     *     也就是说"手指往右甩 = 看前一页"。
     *   · 竖滑（MUSIC / MEMORY）：`_move_length = y_now - y_down`（SwipeControl:6110），
     *     `_pos = _move_length / scale`，`m_target = m_pos - _pos` ⇒ **手指往下拉 = 往回滚**（6219-6229
     *     那段打印 `swipe down` 但代码是 `m_pos++`，容易读反，以代码为准）。
     *
     * 脚本还带两个门槛，这里一并照抄：
     *   · Flick 必须**在 60 帧内**松手（`s_flick_limit=60`，6318：`m_touch_count > 60` 直接不算甩动）；
     *   · Swipe 必须**按住 >10 帧**（`s_swipe_limit=10`，6094）；且起点/终点 x 都 ≤ 432 才算
     *     （6104）。第二条的单位同样没写，硬套会废掉右半屏，所以做成开关 `--ei xguard 1`
     *     复现（默认关），见 notes 的"不知道"清单。
     *
     * @param holdFrames 手指按住的帧数（MainActivity 用 `frameNo()` 差算）
     * @return 日志串（`page:3` / `scroll:14` / `diary:5` / `ignored:*`），null = 这次手势不归 EXTRA 管
     */
    fun extraSwipe(x0: Float, y0: Float, x1: Float, y1: Float, holdFrames: Int): String? {
        if (!extraIsOpen()) return null
        // 看 CG 时：只有**横向甩动**有意义 —— 组内下一个变体（脚本 `MyCGViewFunction.next()`：
        // 只前进、不 wrap、没有 prev，见 override.nut:3873-3886）。返回 "cgnext" 让调用方去换图。
        //
        // ⚠️ 这一段**必须排在 [extraBusy] 之前**：关闭两拍进行中 `extraBusy()` 为真，
        // 那样这一下会被下面的 busy 分支吞掉（日志只剩 "swipe 过渡中"），`extraCgTapClose`
        // 的幂等分支永远收不到 —— 关闭中再点一下就没有"已在进行"那条日志了。
        // 关闭中的手势/点击一律**不换图、不启动动画**，只把事件放回"点击"分支（见 MainActivity 的
        // ACTION_UP：位移 ≤ dragdiff ⇒ `extraCgTapClose()`）。
        if (extraCgTex > 0 || extraCgPending != null) {
            if (cgCloseT0 > 0L) {
                AppLog.i("Plamemo", "extra: cg swipe/点击 关闭中 → 不换图、不重启（交给点击分支）")
                return null
            }
            val dx = x1 - x0; val dy = y1 - y0
            // EX35-③（用户澄清："album 不能向左划" 指的是 **CG 里换变体**）：判据与翻页那一支统一 ——
            //   · 位移门槛仍是脚本 FlickControl(120) 的 **120 舞台 px**，且**只判 x**（6329/6332）；
            //   · **不再要求 `adx >= ady`** —— 真机顺手一划是斜的，加了这条就会被判成"无方向"；
            //   · 按住上限与翻页一致放宽到 120 帧（2.0 s，见 [FLICK_MAX_HOLD_FRAMES_PAGE]）。
            if (Math.abs(dx) >= cgFlickPx) {
                if (holdFrames > FLICK_MAX_HOLD_FRAMES_PAGE) {
                    AppLog.i("Plamemo", "extra: cg flick ignored (hold=" + holdFrames +
                            "f > " + FLICK_MAX_HOLD_FRAMES_PAGE + "f = 2.0s, 脚本 s_flick_limit=60)")
                    return "ignored:hold"
                }
                // EX36（用户："CG 向右划切换变体失效"）：脚本 `MyCGViewFunction.MainLoop` 3820-3833 是
                // `if (_touched) this.next();` —— **任何触摸/甩动都只做"下一张"**，不分方向。
                // 所以左右甩都返回 cgnext（到组内最后一个变体时 `extraCgNext()` 自己打 `cg next at edge`）。
                // EX37（用户："cg 切换上一个变体无效"）：左划 = 下一个变体（脚本 next()），
                // 右划 = **上一个变体**（移动端新增，脚本没有 prev —— 与"点=关闭"同属移动端补充）。
                if (dx < 0f) {
                    AppLog.i("Plamemo", "extra: cg 左甩 dx=" + f1(dx) + " → 下一个变体")
                    return "cgnext"
                }
                AppLog.i("Plamemo", "extra: cg 右甩 dx=" + f1(dx) + " → 上一个变体（移动端新增）")
                return "cgprev"
            }
            return null
        }
        // EX32-④：**DIARY 正文页不受 `extraBusy()` 管**。脚本里正文翻篇只看 `m_playing`
        // （override.nut:5857 / 5877 的 `_flick > 0 && !this.m_playing`；L5791-5794 的 `if (m_playing) break;`），
        // 进场动画（我们这边是 `diary/show` 31 帧）在脚本里是**同步**的、不构成门闩 ——
        // 拿 `extraBusy()` 一把挡属于过度限制（真机上刚打开正文就滑的那一下会被吞）。
        // 正文页的门闩 = [diaryNavState]（= m_playing）+ [diaryHideT0]（关闭两拍），都在下面。
        if (diaryIdx < 0 && extraBusy()) {                            // EX12-A：过渡中不吃手势
            AppLog.i("Plamemo", "extra: swipe 过渡中 → 忽略（busy）")
            return "ignored:busy"
        }
        // EX52-①：**左列（四行 + 行下方空白）不是任何列表的滚动区**，它是容器级控件区。
        // 从这里起手的拖动不参与翻页/滚动，一律返回 null 交回「点击」分支
        // （MainActivity 的 ACTION_UP 对左列改用指尖 slop 判点击，见 EXTRA_LEFT_SLOP）。
        // 依据：脚本的 SwipeControl:6104 也是按**起点 x** 决定接不接这一甩；左列在数据里是
        // 独立于 list_lay 的按钮层（pm_extra_panel 的 bt_NN_lay/item_NN），本来就不该滚。
        // 实测（EX51 装机器，MUSIC 页开着）：点左列 MUSIC 行、手指只飘 6.8 舞台 px（≈12 设备 px）就被
        // 判成纵向拖动 → "extra: MUSIC swipe dy=6.8 … steps=0 … → ignored:edge"，**容器收不起来**。
        if (extraLeftStripStart(x0)) {
            AppLog.i("Plamemo", "extra: 左列起手 x=" + f1(x0) +
                    " → 不参与滑动，交回点击（容器级控件区）")
            return null
        }
        val dx = x1 - x0; val dy = y1 - y0
        val adx = Math.abs(dx); val ady = Math.abs(dy)
        // ① 横向甩动：ALBUM 页 / DIARY 正文页
        //
        // EX33-①（真机"ALBUM/DIARY 左滑失效"）：**判据只取 x 位移**，与脚本逐字一致 ——
        //   override.nut:6329 `local _move = (this.m_touch_current - this.m_touch_base).tointeger();`
        //   6332 `if (_move_length >= this.m_scale)`  →  m_flick = ±1
        // 脚本的 `m_touch_base/m_touch_current` **只存 x**（6305 / 6311），dy 从头到尾没参与判据。
        // 以前这里多写了一条 `adx >= ady`（"横甩必须比竖甩长"），是移植侧自己加的门槛：
        // 真机上斜着划（|dy| 略大于 |dx|）时 |dx| 早就 ≥120，却因为这条被判成"无方向"
        // → 落到下面的点击分支 → 什么都不发生（日志 `ignored:axis`）。实测：
        //   dx=-269.7 dy=280.0 → 改前 `无匹配方向（tab=0 diary=-1）` / 改后 `page:1`。
        // ⇒ 删掉 `adx >= ady`。hold ≤ 60 帧（= 1.0 s，6318）照旧保留。
        val horizTarget = diaryIdx >= 0 || extraTab == 0
        // EX300：**网格页（ALBUM）用 60**（用户要求"判断弄小点"）；DIARY 正文页仍用脚本原值 120。
        val horizThPx = if (diaryIdx < 0 && extraTab == 0) extraGridFlickPx else FLICK_PX
        if (horizTarget && adx >= horizThPx) {
            // EX35：网格翻页这一支**回退到脚本的 60 帧上限**（`FlickControl:6318` s_flick_limit=60）。
            // EX34 曾把它放宽到 120 帧，那是为了修"ALBUM 左划"——但用户澄清那条指的是 CG 换变体，
            // 网格翻页本身没人报过问题 ⇒ 撤销这处偏离（120 帧现在只用于 CG，见 [FLICK_MAX_HOLD_FRAMES_PAGE]）。
            if (holdFrames > FLICK_MAX_HOLD_FRAMES) {
                AppLog.i("Plamemo", "extra: flick ignored (hold=" + holdFrames + "f > " +
                        FLICK_MAX_HOLD_FRAMES + "f, 脚本 s_flick_limit)")
                return "ignored:hold"
            }
            val act = if (dx > 0f) "prev" else "next"        // 往右甩 = 上一页（脚本 6313-6342 + 3409-3441）
            val r = extraNav(act, "flick")
            return r ?: "ignored:none"
        }
        // ② 纵向滑动：MUSIC（`SwipeControl(this, 60)` L4306） / MEMORY（`SwipeControl(this, 80)` L5345）
        //    **门槛照抄 SwipeControl**：
        //      · `_touching` 期间 `m_touch_count++`，超过 `s_swipe_limit = 10` 才 `m_swipe = true`（6092-6097）；
        //      · 松手时 `!m_swipe || m_touch_base_x > 432 || m_touch_x > 432` 直接 return（6104）；
        //      · `_move_length = (m_touch_current - m_touch_base).tointeger()`（6110），
        //        `_pos = _move_length / m_scale`（6111，Squirrel 整数除法 = 向零取整）；
        //      · `_pos == 0` 时用 `m_scale/4` 这个因子补 ±1（6114-6124）；
        //      · `m_target = m_pos - _pos`，夹到 `[0, m_pos_max]`（6126-6136），两端撞墙直接 return（6138-6156）。
        //    "算不算一次拖动"用 `dragdiff = 5`（motionpanel.nut:1111：按键/触摸移动 >5px 即进入 drag，
        //    `onMouseUp` 走 `onMotionDrag` 而**不**执行按钮 `exp` ⇒ 不再当点击）。旧写法用的
        //    `ady >= 60` 是"一行的高度"，比 dragdiff 大得多，会让 20~59px 的拖动既滚不动也被当点击。
        if ((extraTab == 1 || extraTab == 3) && diaryIdx < 0 && ady > DRAG_DIFF && ady > adx) {
            // EX36：去掉"最少按住 10 帧(167ms)"这道门槛 —— 真机上快速一滑常常 <167 ms，会被整条吞掉，
            // 用户反馈"MUSIC/DIARY 向下滑难滑"。脚本 `SwipeControl` 的 `s_swipe_limit=10` 是用来区分
            // "点击 vs 拖动"的（m_touch_count > limit 才算 swipe），而我们这里已经有 `ady > dragdiff`
            // 与 `ady > adx` 两道位移判据，功能上不依赖这条最小按住时间。
            // （保留 `SWIPE_MIN_HOLD_FRAMES` 常量与日志格式，便于以后 A/B 回退。）
            if (swipeXGuard && (x0 > SWIPE_GUARD_X || x1 > SWIPE_GUARD_X)) {
                AppLog.i("Plamemo", "extra: swipe ignored (x=" + f1(x0) + ".." + f1(x1) +
                        " > " + SWIPE_GUARD_X + ", 脚本 SwipeControl:6104)")
                return "ignored:xguard"
            }
            val scale = if (extraTab == 3) SWIPE_PX_MEMORY else SWIPE_PX_MUSIC
            // `_pos`：向零取整的整数除法（Kotlin `Float.toInt()` 就是向零取整）
            var steps = (dy / scale).toInt()
            // `_pos == 0` 但位移够大 ⇒ 补 ±1。反编译里 `_pos_adjust = _pos`（L6112）把这段写成了死代码，
            // 按规格 §6.3/§8 与 `m_scale/4` 这个因子的原意，用**原始位移**判。
            // EX300：因子 /4 → /6（用户"竖滑判断弄小点"），`--ei swipetrig N` 可填绝对值覆盖。
            val oneRow = if (extraSwipeTriggerPx > 0f) extraSwipeTriggerPx else scale / 6f
            if (steps == 0 && ady >= oneRow) steps = if (dy > 0f) 1 else -1
            val cols = extraCols()
            val posNow = screenParam / cols
            // `m_target = m_pos - _pos`，夹到 [0, m_pos_max]（L6126-6136）
            val n = if (extraTab == 1) configList("musicmode").size else configGroups("replaymode").size
            val rowsVisible = maxOf(1, extraCells() / cols)
            val posMaxRows = if (extraTab == 1) maxOf(0, n - rowsVisible)
                             else maxOf(0, (n + cols - 1) / cols - rowsVisible)
            val target = (posNow - steps).coerceIn(0, posMaxRows)
            val head = EXTRA_TAB_PKG[extraTab].removePrefix("pm_extra_").uppercase()
            AppLog.i("Plamemo", "extra: $head swipe dy=" + f1(dy) + " scale=" + scale +
                    " oneRow=" + f1(oneRow) + " steps=$steps hold=${holdFrames}f pos=$posNow" +
                    " target=$target max=$posMaxRows")
            // 两端撞墙 / 一步都不动：脚本直接 return（L6138-6161），既不滚也不当点击
            if (target == posNow) return "ignored:edge"
            // 逐行"排程"：脚本是每帧 `m_swipe_val += 1/14`、攒满一行就发一次
            // `setMotion("up_scroll"/"down_scroll", true)`（L6190-6230）。我们是事件式输入，
            // 一次手势拿到的行数**不能一次全发**（内容会瞬间跳到终态），也不能等上一段动画播完
            // 才发（中间会停住）—— 按 14 帧节拍发，见 [SWIPE_STEP_FRAMES]。
            pendingScroll = target - posNow
            AppLog.i("Plamemo", "extra: $head swipe dy=" + f1(dy) + " → 排程 " +
                    pendingScroll + " 行（每 " + SWIPE_STEP_FRAMES + " 帧一行，pos=$posNow max=$posMaxRows）")
            scrollNextAt = frameCount                  // 第一行立刻发
            val first = pumpPendingScroll()
            scrollNextAt = frameCount + SWIPE_STEP_FRAMES
            return first ?: "ignored:edge"
        }
        // 位移都在 `dragdiff` 之内 ⇒ 真点击（motionpanel.nut:1111 / 1181-1204：
        // 按键/触摸移动 >5px 就进 drag，`onMouseUp` 走 `onMotionDrag`，**不**执行按钮 `exp`）
        if (adx <= DRAG_DIFF && ady <= DRAG_DIFF) return null
        AppLog.i("Plamemo", "extra: gesture dx=" + f1(dx) + " dy=" + f1(dy) +
                " hold=" + holdFrames + "f → 无匹配方向（tab=" + extraTab + " diary=" + diaryIdx + "）")
        return "ignored:axis"
    }

    /**
     * 返回键的处理，返回：
     *   "cg"    看完 CG → 回到页面板（真消费掉了）
     *   "diary" DIARY 正文页 → 回 MEMORY 的 21 格（脚本 `shutDown()` → `onProcess(m_page)`
     *           → `extra_memory`，override.nut:6769-6773）
     *   "menu"  页面板 → EXTRA 菜单（`pm_extra_panel` 单独）
     *   "exit"  EXTRA 菜单 → 交给 MainActivity 回标题菜单
     *   null    不在 EXTRA 里
     */
    fun extraBack(): String? {
        if (!extraIsOpen()) return null
        // 全屏 CG：第一次返回 = 开始 `done()` 的**两拍**关闭动画（拍A 图 32 帧淡到黑 + 拍B 黑 31 帧淡出，合计 63）；
        // 动画期间再按 = **立刻收尾并继续往下走**（这一下当作"收起页面"），
        // 这样连按两次返回键仍然是"关 CG → 回页面板"，与验收脚本的节奏一致
        // （tools/accept_start.py:139-141 那两步不允许改动）。
        if (extraCgTex > 0 || extraCgPending != null) {
            if (cgCloseT0 > 0L) {
                // 关闭已在进行：这一下**不重启**两拍（重启会把"全黑那一拍"抹掉），只当"催一下" ——
                // 立刻收尾并继续往下走，所以连按两次返回键仍然是"关 CG → 回页面板"
                forceEndCgClose("back 再按一次")
                AppLog.i("Plamemo", "extra: cg close（立即收尾）→ 继续收起页面")
            } else {
                startCgClose("back")
                return "cg"
            }
        }
        // EX28-①：DIARY 关闭 = 播数据里的 `diary/hide`（31 帧）把整页淡掉，**不再瞬切**。
        // 动画期间再按一次返回 = **当场收尾**并继续往下走（这一下当作"收起页面"），所以连按两次
        // 返回键仍然是"关正文 → 收页面"，不会卡在动画里（同 CG 两拍关闭的处理，见上面 cgCloseT0）。
        if (diaryHideT0 > 0L) {
            finishDiaryHide("back 再按一次 → 立即收尾", force = true)
        }
        if (extraBusy()) {                                            // EX12-A：过渡中不吃返回键
            AppLog.i("Plamemo", "extra: back 过渡中 → 忽略（busy）")
            return "busy"
        }
        if (diaryIdx >= 0) {
            // 脚本 `shutDown()`（override.nut:5937 那一段 → ReplayModeFunction.shutDown → setMotion("hide")）
            // = 先播 hide 再回落；数据 pm_extra_diary 的 `diary/hide` lastTime=31：
            //   base(tex#000/0000 960×544 整屏底) / info(tex#001/0001) 在 t=15 仍满、t=30 写 `opa:0`
            //   ⇒ 16..30 帧线性淡出；left_page（正文图集帧）在 t=0..15 淡出；left_lay 不动。
            startDiaryHide()
            return "diary-hide"
        }
        if (extraTab >= 0) {
            // 出场不瞬移：先播数据里的 `hide`（31 帧），播完由 drawScreen 调 extraEnterMenu()
            startExtraHide()
            AppLog.i("Plamemo", "extra: page → menu (hide transition, " +
                    EXTRA_TAB_PKG.getOrNull(extraTab).orEmpty() + ")")
            return "menu-hide"
        }
        // 从 EXTRA 菜单退到标题：脚本 `shutDown()` 会把 m_extraBg 重建成 `chara="BG", motion="hide"`
        // （override.nut:3099-3118），`title_extra` 收到 cancel 后才销毁它回标题（L6663-6674）
        // ⇒ 先播 `BG/hide`（31 帧：竖线+四行圈下滑、底板淡出），播完才真正切标题（见 [bgTick]）。
        if (bgState != "hide") {
            startBgAnim("hide")
            bgExitAfterHide = true
            AppLog.i("Plamemo", "extra: menu → title（BG/hide 31 帧）")
            return "exit-hide"
        }
        clearScreen()
        return "exit"
    }

    // ---------------- 数据矩形（命中用）----------------

    /**
     * EXTRA 左侧四行的命中矩形（舞台坐标，逐个 = 该行的并集框）。
     *
     * 数据里同一颗标签按钮有**两套 authored 面积框**（都来自 `bt_album/bt` 里那个 type=1 的
     * `area` 层，9×2 单位 = 144×32 px），区别只是实例层落在了哪个状态里：
     *   · `BG/normal`    实例层名 `item_01..item_04`，框心 (56,97) (56,145) (56,191) (56,237)
     *   · `PANEL/normal` 实例层名 `bt_01..bt_04`，  框心 (122,91) (116,139) (116,187) (118,235)
     *
     * 画面上真正生效的是 **BG/normal 那套**（左侧未选圈 x=29..44、标签墨迹 x=60..187 与原版录屏
     * `work/_rec_extra_tmp/st_18.00.png` 的逐像素测量一致：ALBUM 墨迹 y=86..107、MUSIC 135..154、
     * MOVIE 181..200、DIARY 227..246）。但 BG 那套框只到 x=128，而标签墨迹画到 x=187 ——
     * 单用它右边约三分之一（"BUM"）点不动。两套框指向的是同一颗按钮，所以这里**逐行取并集**
     * （不新增任何坐标）；notes 里另外给出「只用 BG / 只用 PANEL / 用并集」三种命中率。
     */
    private fun extraTabRowRects(): List<FloatArray> {
        val doc = motion("pm_extra_panel") ?: return emptyList()
        val k = 960f / doc.w
        val dy = (544f - doc.h * k) / 2f
        val prm = mapOf<String, Float>("select" to 0f, "disable" to 0f)
        val bg = doc.areaBoxes("BG", "normal", 0f, prm)
            .filter { it.label.startsWith("item_") }.sortedBy { it.label }
        val pn = doc.areaBoxes("PANEL", "normal", 0f, prm)
            .filter { it.label.startsWith("bt_") }.sortedBy { it.label }
        val out = ArrayList<FloatArray>(EXTRA_TAB_NAMES.size)
        for (i in 0 until maxOf(bg.size, pn.size)) {
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            bg.getOrNull(i)?.let {
                x0 = minOf(x0, it.x); y0 = minOf(y0, it.y)
                x1 = maxOf(x1, it.x + it.w); y1 = maxOf(y1, it.y + it.h)
            }
            pn.getOrNull(i)?.let {
                x0 = minOf(x0, it.x); y0 = minOf(y0, it.y)
                x1 = maxOf(x1, it.x + it.w); y1 = maxOf(y1, it.y + it.h)
            }
            if (x1 <= x0 || y1 <= y0) continue
            out.add(floatArrayOf(x0 * k, y0 * k + dy, (x1 - x0) * k, (y1 - y0) * k))
        }
        return out
    }

    /**
     * EX52-①：这个**起点**是否落在左列（左侧四行 + 行下方空白）= 容器级控件区。
     *
     * 阈值与 [extraHit] 的 `leftclose` / `diary-leftclose` **同一句**：四行数据矩形的右边缘，
     * 不写坐标。用途只有两个：
     *   · [extraSwipe]：从这里起手的拖动不参与翻页/滚动（返回 null 交回点击）；
     *   · MainActivity 的 ACTION_UP：从这里起手的触摸用指尖 slop（[EXTRA_LEFT_SLOP]）判点击，
     *     而不是引擎的鼠标判据 `dragdiff = 5`。
     * 真机轻点的抖动常在 5~12 舞台 px，用 5 px 判会把整下吞掉 ⇒ 用户「点左列收不起容器」。
     */
    fun extraLeftStripStart(x: Float): Boolean {
        if (!extraIsOpen()) return false
        val rows = extraTabRowRects()
        if (rows.isEmpty()) return false
        return x <= rows.maxOf { it[0] + it[2] }
    }

    /** 当前页面板的格子命中矩形（`areaBoxes` 的 `bt_NN` 面积层，舞台坐标） */
    private fun extraCellRects(): List<FloatArray> {
        val pkg = screenMotion
        val doc = motion(pkg) ?: return emptyList()
        val obj = EXTRA_PANEL_OBJ[pkg] ?: return emptyList()
        val k = 960f / doc.w
        val dy = (544f - doc.h * k) / 2f
        val prm = mapOf<String, Float>("select" to 0f, "disable" to 0f)
        return slotBoxes(doc, obj, "normal", prm).map {
            floatArrayOf((it.cx - it.w / 2f) * k, (it.cy - it.h / 2f) * k + dy, it.w * k, it.h * k)
        }
    }

    /**
     * 【已删除】ALBUM 的「上一页 / 下一页」命中区 `extraPagerRects()`。
     *
     * 上一版它是从页码条 `counter/digit` + `slash` 的绘制矩形反推出来的左右两块（按 slash 的
     * x 切半）。**那是猜的命中区**，实测 `extra tap 414,45 → miss`：
     *   · `pm_extra_album.psb.json` 的 `motioninfo` 只声明了 9 个格子按钮（`bt_00..bt_08` →
     *     `playCg(n)`）和 1 个 `cancel`，**没有任何 prev/next 按钮可供命中**；
     *   · `album/normal` 的 28 个部件里也没有 L / R 箭头 —— 画面上那个「L ◀ … ▶ R」是图集底板
     *     `album#001` 的 `album_win` 位图里**烘死的装饰/键盘提示**（键位说明，不是可点控件）。
     *   · 脚本侧真正的翻页输入只有 **key 512/256** 与 **FlickControl(120) 横甩**。
     * ⇒ 删掉，改由 [extraSwipe]（甩动）/ [extraNav]（键盘）驱动，见 §EXTRA 交互 的头注释。
     */

    /**
     * EXTRA 的点击派发（全部走数据矩形）。返回值：
     *   "cg"       正在看 CG → 点一下返回
     *   "tab:N"    左侧第 N 行（0=album 1=music 2=movie 3=diary）
     *   "cell:N"   页面内第 N 格（顺序 = `bt_NN` 编号，与内容清单同一套）
     *   null       没命中
     * 注：**不再有 "prev"/"next"** —— 翻页只认甩动/键盘，见 [extraSwipe] / [extraNav]。
     */
    /**
     * MUSIC 顶部三个 repeat 图标（REPEAT ALL / REPEAT / RANDOM）的舞台矩形。
     * 图标在数据里是嵌套对象 `music/repeat`：base1/base2/base3 的 icon 0004/0006/0008，
     * label 不写死；这里按 **部件实际画出来的位置** 取，再各边扩 10px（用户要求"范围大一点"）。
     */
    private fun musicRepeatRects(): List<FloatArray> {
        val doc = motion("pm_extra_music") ?: return emptyList()
        val parts = runCatching {
            doc.parts("music", "normal", 0f, mapOf<String, Float>("repeat" to musicRepeat.toFloat()))
        }.getOrNull() ?: return emptyList()
        val out = ArrayList<FloatArray>(3)
        for (p in parts) {
            if (p.icon != "0004" && p.icon != "0006" && p.icon != "0008") continue
            val sz = doc.iconSize(p.tex, p.icon) ?: continue
            if (sz.first <= 0f || sz.second <= 0f) continue
            val pad = 10f
            out.add(floatArrayOf(
                p.cx - sz.first / 2f - pad, p.cy - sz.second / 2f - pad,
                sz.first + pad * 2f, sz.second + pad * 2f
            ))
        }
        val res = out.sortedBy { it[0] }
        if (res.isNotEmpty()) AppLog.i("Plamemo", "music repeat rects: " +
                res.joinToString(" | ") { "(" + it[0].toInt() + "," + it[1].toInt() + " " +
                        it[2].toInt() + "x" + it[3].toInt() + ")" })
        return res
    }

    /** 存档/读档面板（pm_saveload）是否正开着 */
    fun saveLoadOpen(): Boolean = screenMotion == "pm_saveload" && screenStateName != null

    /** EX552：**子层入场动画**期间忽略触摸（只看从游戏里进的面板，不碰标题流程） */
    fun uiBusy(): Boolean {
        if (screenMotion == "pm_saveload" && slOpenT0 > 0L && framesSince(slOpenT0) < 16f) return true
        if (screenMotion == "pm_backlog" && backlogT0 > 0L && !backlogClosing && framesSince(backlogT0) < 16f) return true
        if (titlePanelOverAdv && titlePanel != null && tpOpenT0 > 0L && framesSince(tpOpenT0) < 20f) return true
        return false
    }

    /** 面板当前是哪个对象：`SAVE` / `LOAD` / `QUICKLOAD`（EX363：同一套命中/文字/缩略图，按 mode 分派行为） */
    fun saveLoadMode(): String? = if (saveLoadOpen()) screenStateName?.uppercase() else null

    // ===== EX337：CONTINUE → LOAD 面板的进出场 + 槽位文字 + 点黑区退出 =====
    /** 面板 open 时刻（>0 = 还在播 `show`，数据 16 帧滑入；播完清 0） */
    @Volatile private var slOpenT0 = 0L
    /** 面板 close 时刻（>0 = 正在播 `hide` 16 帧，播完清屏） */
    @Volatile private var slCloseT0 = 0L
    /** 6 个槽的 [标题, 日期时间]（MainActivity 每次换页/刷新时灌进来） */
    @Volatile private var slTexts: List<Pair<String, String>> = emptyList()

    /** 开面板（带 show 动画）。MainActivity 打开面板时改调这个，而不是直接 setScreen。 */
    fun openSaveLoad(obj: String = "LOAD") {
        setScreen("pm_saveload", obj)
        slOpenT0 = android.os.SystemClock.uptimeMillis()
        slCloseT0 = 0L
    }

    /** 灌 6 个槽的文字（标题 / 日期时间）；空槽传 MESSAGE_NODATA 由调用方决定 */
    fun setSaveLoadTexts(t: List<Pair<String, String>>) { slTexts = t }

    // ===== EX381（存档面板 B1）：每格的 select 态（0 off / 1 on / 2 over / 4 press）=====
    // 数据里 6 格是 `thumbnail_01..06` → `Load_thumbnail/bt`（五态按钮，`select` 选帧），
    // 下层 `off/on/over/out/press` 各自的 `lastTime` 不同（on/over 61、press 69、out 6 带白闪）。
    private val slSel = HashMap<Int, Float>()
    fun setSaveSlotSelect(cell: Int, sel: Float) {
        if (cell !in 0 until 6) return
        if (slSel[cell] == sel) return
        slSel[cell] = sel
    }
    fun clearSaveSlotSelect() { slSel.clear() }

    /** 点黑区退出：开始播 `hide`（16 帧），播完自动清屏。返回 true = 本帧有动作 */
    fun saveLoadClose(): Boolean {
        if (!saveLoadOpen() || slCloseT0 > 0L) return false
        slCloseT0 = android.os.SystemClock.uptimeMillis()
        AppLog.i("Plamemo", "load panel: close (hide 16f)")
        return true
    }

    /**
     * 点是否落在**面板窗口外面**（= 黑区）。窗口 = `save_win`(0017, 915×476) 在 `normal` 态的矩形；
     * 舞台坐标：中心 (480+23, 272-20)，origin (458,238) ⇒ x∈[45,960]、y∈[14,490]。
     */
    fun saveLoadOutside(x: Float, y: Float): Boolean {
        val cx = 480f + 23f
        val cy = 272f - 20f
        val l = cx - 458f; val r = cx + 457f
        val t = cy - 238f; val b = cy + 238f
        return !(x >= l - 8f && x <= r + 8f && y >= t - 8f && y <= b + 8f)
    }

    /** 当前该播哪个状态 + t（show / normal / hide） */
    private fun saveLoadPhase(): Pair<String, Float> {
        val now = android.os.SystemClock.uptimeMillis()
        if (slCloseT0 > 0L) {
            val t = framesSince(slCloseT0)
            // EX359（用户答"类型1：满亮菜单一闪"）：**这里原来直接 `clearScreen()`** —— 收起播完那一帧
            // 面板就撤了，而 MainActivity 那边的延时兜底（340 ms）还没到 ⇒ 中间约 4 帧是**满亮菜单**
            // （黑幕为 0）。改成在同一帧里"起淡出(alpha=1) + 撤面板"，黑幕层一直压着，32 帧淡回。
            if (t >= 16f) {
                slCloseT0 = 0L
                startExitFade(32f)
                screenStateName = null
                return "hide" to 16f
            }
            return "hide" to t
        }
        if (slOpenT0 > 0L) {
            val t = framesSince(slOpenT0)
            if (t >= 16f) { slOpenT0 = 0L; return "normal" to 0f }
            return "show" to t
        }
        return "normal" to 0f
    }

    /** 读档页 6 格命中：矩形来自数据里的 `thumbnail_01..06` 面积层，返回 0..5 */
    fun saveLoadHit(x: Float, y: Float): Int? {
        if (!saveLoadOpen()) return null
        val doc = motion("pm_saveload") ?: return null
        val st = screenStateName ?: return null
        val obj = when (st.uppercase()) {
            "LOAD" -> "LOAD"
            "QUICKLOAD" -> "QUICKLOAD"
            "SAVE" -> "SAVE"
            else -> "LOAD"
        }
        if (!doc.hasObject(obj)) return null
        val boxes = runCatching {
            doc.areaBoxes(obj, "normal", 0f, mapOf<String, Float>("select" to 0f, "disable" to 0f))
        }.getOrNull() ?: return null
        // EX384（用户："点击判断位置小了，只有存档图片能点到，要整格都能点"）：
        // 数据里每格除了 `thumbnail`(178×100 的缩略图) 还有个 **`area` 面积层(432×128)**，
        // 那才是 PC 的"一个档位"范围。命中优先用 area，没有就退回 thumbnail。
        val rects = HashMap<Int, FloatArray>()
        for (b in boxes) {
            val n = b.label.takeLastWhile { it.isDigit() }.toIntOrNull() ?: continue
            if (n < 1) continue
            if (b.area == "thumbnail") rects.putIfAbsent(n, floatArrayOf(b.x, b.y, b.w, b.h))
            else if (b.area == "area") rects[n] = floatArrayOf(b.x, b.y, b.w, b.h)
        }
        for ((n, r) in rects) {
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return n - 1
        }
        return null
    }

    /** SKINSHIP 面板是否开着（pm_skinship 的 skinship_mode 对象） */
    fun skinshipOpen(): Boolean = screenMotion == "pm_skinship" && screenStateName != null

    /** false = skinship_mode（摸头/好感度 overlay），true = costume_select_mode（换装） */
    @Volatile private var skinCostume = false

    // ===== 换装模式的开合动画（全部来自数据/PC 代码，不是截图对的）=====
    // · 面板：pm_skinship 的 costume_select_mode 自己带 show/hide ——
    //   show：selectwindow 从 x=668 滑到 292（26 帧）；hide：292 → 668（21 帧）。
    // · 人物/背景的平移：override.nut:10664 changeCostumeMode()
    //   先 setVariable(state,4) 开面板、wait 16 帧，再 kickEmtMove(1)；
    //   kickEmtMove 把坐标缓动回 listOfsBase，即 x=0 → StartOffsetX[0](-130)（40 帧，easeOutSin）。
    //   PC 是 1280×720，我们舞台 960×544 ⇒ ×0.75；角色缩放 0.70 只影响贴图，不影响这个平移量。
    //   所以：开 → 角色 cx 从 480 缓动到 480-130*0.75=382.5，背景 0 → -52*0.75=-39；关 → 反向。
    private val SKIN_PAN_PX = -130f * 0.75f
    private val SKIN_PAN_BG_PX = -52f * 0.75f
    private val SKIN_PAN_FRAMES = 40f
    @Volatile private var skinPanP = 0f          // 0 = 正常模式（人物居中）；1 = 换装模式（人物左移）
    private var skinPanT0 = 0L
    private var skinPanFrom = 0f
    private var skinPanTo = 0f
    /** 换装模式的开合：-1 = 没在动，0 = 正在开，1 = 正在关 */
    @Volatile private var skinCostumeAnim = -1
    private var skinCostumeT0 = 0L
    /** PC pollingExitButton：按下关闭时先播 close_button/decide（13 帧），再退出。 */
    private var pressDbg = 0
    private var closeDbg = 0
    @Volatile private var overDbg = false
    /** --ei overdbg 1：让 R 的 over 常驻在 ag=1（截"光晕镜像"用） */
    fun setOverDbg(b: Boolean) { overDbg = b }
    @Volatile private var closeDecideFreeze = false
    fun setCloseDecideFreeze(b: Boolean) { closeDecideFreeze = b }
    @Volatile private var skinCloseHold = false
    private var skinCloseT0 = 0L
    /** 松手判定通过后播 close_button/decide（13 帧的闪光） */
    @Volatile private var skinCloseDecideT0 = 0L

    fun startSkinshipCloseDecide() { skinCloseDecideT0 = android.os.SystemClock.uptimeMillis() }
    private var skinRingDbg = 0
    // 可见 X 的固定中心（文字「抜ける」不参与定位）
    private val SKIN_CLOSE_X = 86f
    private val SKIN_CLOSE_Y = 452f
    /**
     * X 图标/文字的视觉修正（舞台 px）：图标留白左右不对称。
     * 2026-11-09：先按实测给了 -1.5（≈-3 屏幕 px）；用户复验仍偏左，再右移 2 屏幕 px ⇒ -0.5。
     */
    private val SKIN_CLOSE_FIX_X = -0.5f
    /** 2026-11-10：X 先上移 2 屏幕 px（-1），用户再要求下移 1 px ⇒ -0.5 舞台 px */
    private val SKIN_CLOSE_FIX_Y = -0.5f

    /** 按住才显示 close_button/on（103 帧圆环），走完接 decide；松手 cancel。 */
    fun startSkinshipClose() {
        skinCloseHold = true
        skinCloseT0 = android.os.SystemClock.uptimeMillis()
        // 2026-11-09：**必须清掉上一轮的 decide 时间戳**。原来只在 cancelSkinshipClose 里清 hold，
        // skinCloseDecideT0 会带着上一次退出时的值活到下一次进房 ⇒ `deciding` 一开始就是 true，
        // 于是环不画（closeRing 留空）、只画 decide 的收尾帧（opa 已 0）——
        // 用户看到的就是「二次进房后退出键按不出来」（其实长按 1.8s 仍会退出）。
        skinCloseDecideT0 = 0L
        AppLog.i("PMEmote", "close button hold start")
    }

    fun cancelSkinshipClose() {
        skinCloseHold = false
    }

    /**
     * 退出按钮的进度环：**资源里的两条细线弧**（0096 + 0093 = 一个完整细线圆）+ 匀速角度裁切。
     *
     * PC 的 `close_button/on` 用两个 stencil 掩膜层（ringmr/レイヤ1）按数据角度旋转，
     * 但两个掩膜的角速度不同（180°/43f → 270°/24f），观感是"两段跳"（用户 2026-11-05 反馈）。
     * 这里保留同两份素材、改成 103 帧匀速扫一圈（与 PC 的总时长一致），用户要的就是"均匀转"。
     */
    private fun drawCloseRing(doc: MotionDoc, ring: List<MotionDoc.Part>, progress: Float) {
        // 圆心固定（X 按钮中心）；图标固定 0096/0093。**不依赖数据子层什么时候出现** ——
        // ring 子层 t=15 才冒出来，用它当时钟会让弧"一出来就已经 15%"，用户看到的就是"不是从 0 度开始"。
        val tex = ring.firstOrNull()?.tex ?: "tex#001"
        resetRot(); setBlend(0)
        var n = 0
        for (iconId in listOf("0096", "0093")) {
            val ic = doc.icon(tex, iconId) ?: continue
            val pg = motionPage("pm_skinship", tex); if (pg == 0) continue
            val (pw, ph) = motionPageSize["pm_skinship/" + tex] ?: (1024 to 1024)
            val w = ic.w; val h = ic.h
            val x = SKIN_CLOSE_X - ic.ox
            val y = SKIN_CLOSE_Y - ic.oy
            drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
                x, y, w, h, 1f, 1f, 1f, 1f, 0f, SKIN_CLOSE_X, SKIN_CLOSE_Y, progress)
            n++
        }
        if (skinRingDbg in 1..3) {
            skinRingDbg++
            AppLog.i("PMEmote", "skinship: close ring drawn n=" + n +
                " center=" + SKIN_CLOSE_X.toInt() + "," + SKIN_CLOSE_Y.toInt() + " p=" + progress)
        }
    }

    /** 可见 X 的屏幕中心（实测 stage 86,381）；part 原点会偏到文字上，不能直接用。 */
    fun skinshipCloseButtonCenter(): FloatArray = floatArrayOf(86f, 452f)

    fun setSkinshipCostume(b: Boolean) {
        if (b == skinCostume && skinCostumeAnim < 0) return
        if (b == skinCostume) return
        skinCostume = b
        syncFlatPoseFreeze()
        skinCostumeT0 = android.os.SystemClock.uptimeMillis()
        skinCostumeAnim = if (b) 0 else 1
        skinPanFrom = skinPanP
        skinPanTo = if (b) 1f else 0f
        // task-50 ⑤（R18 小残留）：背景/几何 pan 与角色/相机同拍——都从 kick 时刻（=skinCostumeT0，watchdog 267ms 后）起缓动；
        // 旧实现 skinPanT0=skinCostumeT0+267 → pan 比角色晚 267ms（"背景/几何与角色同拍"修正）。
        skinPanT0 = skinCostumeT0
        if (!b) skinNameIdx = -1          // 收起面板时名字气泡一起退场
        skinPanelDx = 0f                  // EX272：换面板时清掉"随面板滑入"的位移
        skinNameAnchored = false
        // EX182：**不再**在收起面板后重播 skinship_mode/show ——
        // PC 末尾确实会 MotionPanelLayer.show(skinship_mode)，但那是整套面板的重新入场；
        // 我们这里 R 键/好感度已经在画，再滑一次就变成"先消失再滑进来"，用户看到的是重绘两次。
        if (!b) skinEnterT0 = 0L
        AppLog.i("PMEmote", "costume " + (if (b) "open" else "close") + " anim start")
    }

    /** 每帧推进平移缓动（PC 的 easeOutSin，帧率 60）。 */
    private fun updateSkinPan() {
        if (skinPanT0 == 0L) return
        val dt = android.os.SystemClock.uptimeMillis() - skinPanT0
        if (dt < 0) { skinPanP = skinPanFrom; return }
        val t = (dt / 16.7f).coerceIn(0f, SKIN_PAN_FRAMES)
        val q = t / SKIN_PAN_FRAMES
        val e = Math.sin(q * Math.PI / 2.0).toFloat()        // easeOutSin：q=0→0，q=1→1
        skinPanP = skinPanFrom + (skinPanTo - skinPanFrom) * e
        if (t >= SKIN_PAN_FRAMES) { skinPanT0 = 0L; skinPanP = skinPanTo }
    }

    // ===== 角色取景常数（从 PC 代码 + skinship_param.psb 推，不再用截图对）=====
    //  zoom = ZoomDef[0] × 0.75 = 0.70 × 0.75 = 0.525            （1280×720 → 960×544）
    //  cx   = 480 + StartOffsetX[0] × 0.75（x=0 时正好是画面中心；换装模式 −130×0.75）
    //  cy   = 272 + StartOffsetY[0] × zoom × 0.75 − bboxCenterY × zoom
    //       = 272 + 224×0.70×0.75 − 151.5×0.525 = 272 + 117.6 − 79.5 = 310.1
    //  依据：PC 侧 emt.setCoord(x, StartOffsetY*zoom) 且 setCoord 对图片是**中心**语义
    //        （反汇编：exe 0x40DC00 把 (x,y) 直接转给 IEmotePlayer vtable+0x1c，无轴翻转）。
    //  ⚠ 实测结论：按中心假设算出的 0.525 / 310.1 会把头顶裁掉更多（平板截图 `_z1`），
    //     与 PC 参考（发梢几乎贴边但没被裁）不符 ⇒ 暂用 0.494 / 299（实测取景），
    //     差异约 6%（zoom）与 11px（cy）记为**未解**，见 docs/skinship渲染现状.md §五。
    private val SKIN_CHAR_ZOOM = 0.494f
    private val SKIN_CHAR_CY = 299f
    /** 角色当前的中心 x（480 = PC 的 x=0；换装模式再左移） */
    private fun skinCharCx(): Float = 480f + SKIN_PAN_PX * skinPanP
    private fun skinBgDx(): Float = SKIN_PAN_BG_PX * skinPanP

    /** 相机：背景和角色共用 zoom + 纵向平移（角色在页面侧同步，见 MainActivity.applySkinCamera） */
    @Volatile private var skinCamScale = 1f
    /** 背景单独一轨（PC ZoomMin/Max [1] = 0.955..1.07） */
    @Volatile private var skinBgScale = 1f
    @Volatile private var skinCamDy = 0f

    fun setSkinshipCamera(charScale: Float, bgScale: Float, dy: Float, charDyStage: Float = dy) {
        // PC 双轨（12466-12520）：人物 zoom、背景 zoom 各自 clamp；背景位置由 bgOfsY*bgZoom 重算。
        skinCamScale = charScale.coerceIn(0.72f, 1.43f)
        bgZoom = bgScale.coerceIn(0.955f, 1.07f)
        // 18d-2b：flat 角色相机（同页面 __dyn.camera 口径：zoom=skinCamScale、CAM_Y=charStageDy 舞台px→CSS px）
        val fr = flatRoom
        if (fr != null) {
            val kc = minOf((surfW / flatDensity) / 960f, (surfH / flatDensity) / 544f)
            fr.setCamera(skinCamScale, charDyStage * kc)
        }
    }

    /** 角色缩放比例（页面 __dyn.camera 用；也是触摸 swipe 阈值 5px×zoom 的 zoom） */
    fun skinshipCameraScale(): Float = skinCamScale

    fun resetSkinshipCamera() {
        skinCamScale = 1f
        skinBgScale = 1f
        skinCamDy = 0f
        resetSkinshipPan()   // 背景轨（bgOfsY/bgZoom）一并复位，否则重进房构图偏
        // 18d-2b：flat 相机/拖拽/取景复位（重进房回默认位）
        flatRoom?.resetCamera()
        flatRoom?.setFrameBase(flatFrameScale, 0f, flatFrameY)
    }

    fun closeSkinship() { clearScreen() }

    private fun skinIcon(i: Int): String = "icon_uniform" + i.toString().padStart(2, '0')

    /**
     * SKINSHIP：PC openCosSkinUI 只开 pm_skinship，角色本体由引擎 3D 画；
     * 资源包里没有角色模型，所以这里画 背景 + 模式 overlay + 关闭/换装按钮。
     */
    // ---- skinship 背景：直接用白天版房间贴图（PC 同款 pmbg0107aa），不走 motion ----
    @Volatile private var skinBgBmp: android.graphics.Bitmap? = null
    @Volatile private var skinBgTex = 0

    fun setSkinshipBackground(bmp: android.graphics.Bitmap) { skinBgBmp = bmp }

    private fun uploadSkinshipBackgroundIfNeeded() {
        val bmp = skinBgBmp ?: return
        if (skinBgTex > 0) return
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        skinBgTex = id[0]
    }

    // ===== skinship 附加 UI：好感度条 / 触摸特效 / 换装名 =====
    //
    // 好感度条的数据链（全部在 pm_skinship.json 里，PC 同一份）：
    //   skinship_mode/normal 里有一条实例层：src=好感度調節、icon=koukando_onoff、coord=[-392,-204]
    //   → 好感度調節/koukando_onoff 在 t=1 换成 icon=normal
    //   → 好感度調節/normal 有两个实例：koukando_base（底条）+ icon_warui（脸）
    //   → normal 自己的 parameter 是 koukando（0..2）：t=0/1/2 时 icon_warui 那层换成
    //     icon_warui / icon_hutsuu / icon_yoi，coord 依次 -54 / 0 / +54（脸的三种表情）
    //   → koukando_base 的 parameter 是 koukando_limit（0..2）：决定底条长度（type=7 clip 的 coord）
    //
    // 所以「填充」= koukando 这个 0..2 的参数，不是连续值。PC 侧它**只由键盘 Z/X 改**
    // （override.nut:11077-11109：keyPressed(32) 减、keyPressed(16) 加，夹在 [0, likabilityMax]），
    // 触屏没有这两个键 ⇒ 移动端把它映射成「摸角色 +1」，观感等价（脸按当前值换）。
    // 上限 limit 仍按 PC 判据来自存档 isla（>=21→2、>=8→1、否则 0）。
    @Volatile private var skinLikeLimit = 0     // = likabilityMax（存档 isla 决定，0..2）
    @Volatile private var skinLikeCur = 0       // = koukando（本次进房间的当前值，0..limit）
    /** task-46 A2/A3：fromAdv 进房（ADV/日程）→ 禁点脸/摸头改档；PC setCalendarVar 走 calendar_visible/mumber/week（隐藏好感条） */
    @Volatile private var skinFromAdv = false
    @Volatile private var skinCalendarDay = 1
    fun setSkinshipFromAdv(b: Boolean) { skinFromAdv = b }
    fun setSkinshipCalendarDay(d: Int) { skinCalendarDay = d.coerceIn(1, 30) }
    @Volatile private var skinAffectionUnlocked = 0  // 已解锁的最高档（isla：>=21→2、>=8→1、否则 0）
    private val SKIN_GAUGE_DX = -392f           // skinship_mode/normal 里那条实例层的 coord
    private val SKIN_GAUGE_DY = -204f
    /** 实例落点 = 物件中心 (480,272) + coord(-392,-204) */
    private var skinAffDbg = 0
    private var skinIntroDbg = 0
    /** 进房间 / 从换装返回时播 skinship_mode/show（21 帧）的起点 */
    @Volatile private var skinEnterT0 = 0L
    /** PC loadEmtBgData：7<=hour<19 用正午背景（pm_skinship_bg_noon），否则夜（pm_skinship_bg） */
    @Volatile private var skinBgNoon = false
    /** 换装帘拉下期间（页面 suitBusy）：面板与 L/R 按钮不画，整屏交给帘子 */
    @Volatile private var skinChanging = false
    /** EX270：收起换装面板后是否接着播 skinship_mode/show（PC override.nut:10709）。`--ei panelfx 0` 关 */
    @Volatile private var panelEnterOnClose = true
    fun setPanelEnterOnClose(b: Boolean) { panelEnterOnClose = b }

    /** EX270 调试（`--ei affmove 1`）：收起换装面板后逐帧打印好感度块的真实落点 */
    @Volatile private var affMoveDbg = false
    fun setAffMoveDbg(b: Boolean) { affMoveDbg = b }

    /** 换装帘在 GL 里的下沿进度 0..1（1=完全盖住）。GL 画在**面板下面**，所以帘子不会挡 UI */
    @Volatile private var curtainProg = 0f
    // EX668 ②b：PC mode 3 = show→hide→mode0；skinChanging 管 mode/禁用/poseFreeze（到 hide done 才解除），
    // 帘子上升目标单独用 skinCurtainOn（hide start 即 false → 帘子开始上升；之前误等 hide done 350ms 后才升 = 全屏停多 350ms + 确认钮早 350ms 消失）。
    @Volatile private var skinCurtainOn = false
    /** task-43：预热换装帘碎片带（20 张 960×55 位图；避免 show 首帧才构建造成卡顿） */
    @Volatile private var curtainWarmReq = false
    fun warmCurtainBands() { curtainWarmReq = true }
    /** task-43：show 是否已播满（curtainProg=1，帘子全屏盖住）——延后 switch 的判据 */
    fun skinshipCurtainFull(): Boolean = curtainProg >= 0.999f
    private var curtainT0 = 0L

    fun setSkinshipChanging(b: Boolean) { skinChanging = b; skinCurtainOn = b; syncFlatPoseFreeze() }
    /** EX668 ②b：只切帘子升降目标（hide start=false），不动 skinChanging/poseFreeze（PC mode 3 到 hide done 才结束） */
    fun setSkinshipCurtain(b: Boolean) {
        skinCurtainOn = b
        AppLog.i("PMEmote", "curtain: target -> " + (if (b) 1 else 0) + " (EX668: hide start sets target 0 immediately; skinChanging/poseFreeze 保持到 hide done)")
    }
    /** task-48 ①（R18 更正）：PC 换装选择面板 = mode 0 → 轮换/计时照常；仅 mode 3（换套帘 show/hold/hide，skinChanging）不轮换不扣 wait → 冻结只看 skinChanging */
    private fun syncFlatPoseFreeze() { flatRoom?.setPoseFreeze(skinChanging) }

    fun setSkinshipBgNoon(b: Boolean) { skinBgNoon = b }

    /** 开始播面板的 show（进房 / 从换装模式回来时调用） */
    fun kickSkinshipEnter() {
        skinEnterT0 = android.os.SystemClock.uptimeMillis()
    }
    private val SKIN_GAUGE_X = 88f
    private val SKIN_GAUGE_Y = 68f

    fun setSkinshipAffection(tier: Int, flatPoseTier: Int = 0, startKoukando: Int = 0) {
        skinLikeLimit = tier.coerceIn(0, 2)
        skinAffectionUnlocked = tier.coerceIn(0, 2)
        // EX660（用户反馈：默认进房应是最低档）：解锁上限 tier 只决定能点哪几张脸；flat 姿态档跟**当前好感度 koukando**
        // （skinLikeCur 进房从 0 起步；与 legacy 页 poseTier=0 一致），不能把上限当姿态档（无存档/全解锁 tier=2 时会先 C 再切 A）。
        // --ei like 0..2 强制初档（flatPoseTier 由 MainActivity 传 forced，测试 A/B 用）；--ei flattier 覆盖仍优先（flatRoomTierWanted）。
        val pt = flatPoseTier.coerceIn(0, 2)
        flatTierCur = pt
        if (flatRoom != null && flatTierOverride < 0) flatRoom?.requestTier(pt)
        // EX-PC-align（temp/pc-align；PC override 11515-11532）：fromAdv 进房 → koukando(skinLikeCur)=存档档位 tier（startKoukando）；
        // !fromAdv（标题进）→ 0。解锁上限（能点哪几张脸）仍按存档 tier。WebGL/main 口径（标题进=0）不变。
        skinLikeCur = startKoukando.coerceIn(0, 2)
        skinUiT0 = android.os.SystemClock.uptimeMillis()
    }

    /** 选三张脸中的第 i 档；未解锁忽略。 */
    fun selectSkinshipAffection(i: Int): Int {
        // task-46 A2：fromAdv 禁点脸改档（PC override 11077 仅 !fromAdv 响应 32/16；tempLikability 固定=存档档位）
        if (skinFromAdv) {
            AppLog.i("PMEmote", "affection face ignored (fromAdv; PC: 仅 !fromAdv 响应改档)")
            return skinLikeCur
        }
        if (i !in 0..skinAffectionUnlocked) {
            AppLog.i("PMEmote", "affection tier " + i + " locked (unlocked 0.." + skinAffectionUnlocked + ")")
            return skinLikeLimit
        }
        // 切脸只改"当前值"（koukando），**不动上限**（koukando_limit = 解锁档）：
        // 三个点是"解锁 A/B/C 哪几个"，切脸不能把它们改少（EX120 用户要求）。
        skinLikeCur = i
        skinLikeT0 = android.os.SystemClock.uptimeMillis()
        skinUiT0 = android.os.SystemClock.uptimeMillis()
        // 18d：flatroom 跟随点脸档位（C/B/A 待機ポーズ）
        flatTierCur = i.coerceIn(0, 2)
        if (flatRoom != null && flatTierOverride < 0) flatRoom?.requestTier(i.coerceIn(0, 2))
        AppLog.i("PMEmote", "affection face -> " + i + " (limit=" + skinLikeLimit + ")" + (if (flatRoom != null && flatTierOverride < 0) " (flatroom tier→" + i + ")" else ""))
        return i
    }

    /** 面板 UI 的"现在"（帧）：嵌套实例（koukando_onoff → normal → base）要靠它推进到可见那一帧 */
    private var skinUiT0 = 0L
    /** 上次切换好感度档位的时刻（蓝框一次性淡出用） */
    private var skinLikeT0 = 0L

    fun skinshipIsCostume(): Boolean = skinCostume

    /**
     * 换装面板**开或正在开/合**（动画期间也算）：这期间禁止拖动角色。
     * 2026-11-09（交叉检查 N-9）：`skinPanT0 != 0` 是 650ms 的 kickEmtMove 缓动也在跑 ——
     * 它比面板动画晚结束 200~290ms，这段窗口里拖动只记账不生效，缓动结束会整段跳。所以一并算 busy。
     */
    fun skinshipCostumeBusy(): Boolean =
        skinCostume || skinCostumeAnim >= 0 || skinPanT0 != 0L || skinChanging ||
        skinEnterT0 != 0L          // EX270：收起面板后那 21 帧滑入（show）期间也别让人拖角色

    /**
     * 2026-11-09：**进房时统一复位所有一次性状态**。
     * 起因：`skinCloseDecideT0` 没清零，导致「二次进房退出环不显示」（EX204）。
     * 这类字段的共同点是「只在某个动作里被写、没有对应的清除」，跨进房就会带脏值。
     * 以后新加类似的时间戳/索引，请一并加进来。
     */
    fun resetSkinshipTransientState() {
        // 退出键 / decide / 面板 / 入场 / 好感度 / 气泡
        skinCloseHold = false
        skinCloseT0 = 0L
        skinCloseDecideT0 = 0L
        skinRingDbg = 0
        skinCostume = false
        skinCostumeT0 = 0L
        skinCostumeAnim = -1
        skinPanP = 0f
        skinPanFrom = 0f
        skinPanTo = 0f
        skinPanT0 = 0L
        skinEnterT0 = 0L
        skinLikeT0 = 0L
        skinNameIdx = -1
        skinAffDbg = 0
        pressDbg = 0
        closeDbg = 0
        fukiText = ""
        fukiT0 = 0L
        fukiHideT0 = 0L
        stopFukiTalk("room reset/enter")   // EX665：退出/重进 → face_talk=0 必发 + 清 mlist
        resetSkinshipDragFx()
        fxRt.resetAll()
        // 命中 / overlay 快照
        skinWebCharRect = null
        skinMScale = 0f
        uiDrawnOnce = false
        uiLastPubSig = 0
        uiStaticSig = 0
        uiLastDyn = false
        // 交叉检查补漏（第三轮）：帘子/禁用态、选中格、名字气泡起点、三类特效时间戳、按钮按下
        skinChanging = false
        skinCurtainOn = false   // EX668 ②b
        skinSelUniform = 1
        skinSelFrom = -1; skinSelAnimT0 = 0L   // EX668 ③：重进房/复位不滑
        skinNameStart = 0L
        skinSwipeT0 = 0L
        // 收尾体检 D：这三个不清的话，重进房 ≤900ms 会在**旧坐标**补播一次闪光/星屑
        skinFxStart = 0L
        synchronized(skinFxLock) { skinFxBurst = false; skStars.clear() }
        skinBtnPressT0 = 0L
        skinBtnPressWhich = 0
        // 2026-11-09（交叉检查·确定 2）：背景轨也要复位 —— addSkinshipPan 会累加 bgOfsY，
        // 以前只有 resetSkinshipPan() 负责清，但它是死代码（0 调用点）⇒ 退出再进房背景带着上次位移。
        resetSkinshipPan()
    }
    /**
     * 背景视差：PC 的 listOfs[0]=人物 / [1]=背景 两条轨，位移步长 5.0 : 1.9 ⇒ 背景 = 0.38 × 人物。
     * 拖动时把人物的舞台位移增量喂进来，背景按 0.38 跟随（PC 的 updateEmtPos 同时改两条轨）。
     */
    // ===== PC 双轨（override.nut:10831-10849 / updateEmtPos:12503-12521）=====
    // listOfs[0] 人物 = 页面 coord/scale（charOfsY 由页面 charDy 承担）
    // listOfs[1] 背景 = 这里的 bgOfsY / bgZoom；屏幕位置 y = ofs.y * ofs.zoom
    // 初值：bg (-52, 79.08, 1.0)；房间模式 x 恒 0（10845-10849）
    private var bgOfsY = 79.08f
    private var bgZoom = 1.0f
    private var skinBgPanX = 0f
    private var skinBgPanY = 0f
    /**
     * 拖动：**同一输入推进两条轨**（PC islaMoveKey 12436-12464）。
     * 人物：KeyMoveStep[0]=5，屏幕位移 = 5*charZoom；页面那边已经在动 charDy，这里只补背景轨。
     * 背景：KeyMoveStep[1]=1.9，屏幕位移 = 1.9*bgZoom。
     * 两条轨各自 clamp（人物 [-392,336] 由页面管，背景 [-155,122]）。
     * dyStage 是舞台 px；charZoom 用页面的 0.736。
     */
    fun addSkinshipPan(dxStage: Float, dyStage: Float) {
        val charZoom = 0.736f
        val modelDelta = dyStage / charZoom          // 舞台 px → PC 模型单位（ofs 口径）
        bgOfsY = (bgOfsY + 1.9f * modelDelta / 5f).coerceIn(-155f, 122f)
        // 房间模式背景 x 恒 0（10845-10849），横向拖动不动背景
    }
    fun resetSkinshipPan() { bgOfsY = 79.08f; bgZoom = 1.0f }
    /** 换装面板当前选中格（1..15），用于画 PC 的红色虚线选中框 */
    @Volatile private var skinSelUniform = 1
    // EX668 ③（PC cbFocusChange 11877-11914 + easeOutQuint 11647-11672）：红框从**旧格**（上次目标=fcsCur）滑到新格；
    // curParams.d = CursorMoveFrame（skinship_param=30f→500ms@60）；k = 1 + (f/30 - 1)^5（前快后慢）；f 0..30；t=0→旧格、t=30→新格。
    // 首次面板打开/初始化用 resetSkinshipSelectedUniform（不滑）；连点/中途切换从旧目标起滑（非动画中间点）。
    @Volatile private var skinSelFrom = -1
    @Volatile private var skinSelAnimT0 = 0L
    private val SKIN_CURSOR_MOVE_F = 30f
    private var skinSelDbgT0 = 0L
    private var skinSelDbgNext = 0f
    private fun skinCellPos(idx0: Int): FloatArray = floatArrayOf(642f + (idx0 % 5) * 69f, 276f + (idx0 / 5) * 75f)
    fun setSkinshipSelectedUniform(n: Int) {
        val v = n.coerceIn(1, 15)
        val old = skinSelUniform
        if (v != old) {
            // EX670 fix（R33）：skinSelFrom 统一为 **0-based 旧格索引**（old-1）；selectFramePos 直接 skinCellPos(fromI)。
            // 之前误存 1-based old → 起点=旧格+1（相邻新=旧+1 时 fromI==toI 瞬跳、3→1 起点 cell4…）。日志/需求仍按 1-based from=old。
            skinSelFrom = old - 1
            skinSelAnimT0 = android.os.SystemClock.uptimeMillis()
            skinSelUniform = v
            val fp0 = skinCellPos(old - 1)
            AppLog.i("PMEmote", "skinship: cursor focus " + old + "→" + v + " (PC cbFocusChange: from old target=" + old + " fcsCur; skinSelUniform=" + v + " from=" + old + "; easeOutQuint d=" + SKIN_CURSOR_MOVE_F.toInt() + "f≈500ms)")
            AppLog.i("PMEmote", "skinship: cursor anim start f=0 k=0.000 pos=(" + String.format(java.util.Locale.US, "%.1f", fp0[0]) + "," + String.format(java.util.Locale.US, "%.1f", fp0[1]) + ") from=" + old + " to=" + v + " (f=0 必=from 格; EX670)")
        }
    }
    /** 面板打开/重进房：选中格直接落到 n，不播滑动（PC 首次不滑） */
    fun resetSkinshipSelectedUniform(n: Int) {
        skinSelUniform = n.coerceIn(1, 15)
        skinSelFrom = -1
        skinSelAnimT0 = 0L
    }
    /** 红框当前坐标：无动画=当前格；有动画=旧格→新格 easeOutQuint（k=1+(f/30-1)^5）；fromI/toI 均 0-based */
    private fun selectFramePos(): FloatArray {
        val toI = (skinSelUniform - 1).coerceIn(0, 14)
        val tp = skinCellPos(toI)
        val fromI = skinSelFrom
        if (fromI < 0 || fromI == toI || skinSelAnimT0 == 0L) return tp
        val f = ((android.os.SystemClock.uptimeMillis() - skinSelAnimT0) / 16.7f).coerceIn(0f, SKIN_CURSOR_MOVE_F)
        val ratio = f / SKIN_CURSOR_MOVE_F - 1f
        val quint = ratio * ratio * ratio * ratio * ratio
        val k = quint + 1f
        val fp = skinCellPos(fromI.coerceIn(0, 14))
        val cx = fp[0] + (tp[0] - fp[0]) * k
        val cy = fp[1] + (tp[1] - fp[1]) * k
        // 验收采样：f≈0/5/10/15/20/25/30 各打一条（每格移动最多 7 行）
        if (skinSelDbgT0 != skinSelAnimT0 || f >= skinSelDbgNext) {
            if (skinSelDbgT0 != skinSelAnimT0) { skinSelDbgT0 = skinSelAnimT0; skinSelDbgNext = 0f }
            skinSelDbgNext = (f.toInt() / 5 + 1) * 5f
            AppLog.i("PMEmote", "skinship: cursor anim f=" + String.format(java.util.Locale.US, "%.1f", f) + " k=" + String.format(java.util.Locale.US, "%.3f", k) +
                " pos=(" + String.format(java.util.Locale.US, "%.1f", cx) + "," + String.format(java.util.Locale.US, "%.1f", cy) + ")" +
                " from=" + (fromI + 1) + " to=" + (toI + 1) + " (easeOutQuint; PC 11647-11672/11877-11914)")
        }
        return floatArrayOf(cx, cy)
    }

    /**
     * **点击特效的唯一入口**（EX224）：圈（数据 `touch_effect/touch_effect`，41 帧）+ 星屑
     * （数据 `touch_effect/star`，按 `prt` 生成 20 粒）一起，落在按下点，画在 overlay 最上层。
     *
     * 收口前这里是两套状态机 + 三个入口 ——
     *   ① 页面 DOM 星屑（`__dyn.stars`，index.html 里画 div）：每次 DOWN 撒 12 粒；
     *   ② `startSkinshipTouchFx`（WebView 层 DOWN，非 UI）→ 12 粒 + 圈由 GL 画（`skinTouchFxT0`）；
     *   ③ `playSkinshipTouchFx`（GL 层 DOWN 命中角色）→ 再撒 20 粒 + 圈由 overlay 画。
     * 于是点角色时 ①②③ 同时触发（星屑被清掉重撒、圈一个在角色下面一个在上面）；
     * 点背景只有 12 粒，且圈画在 GL（角色下面，靠人物就看不见）。
     * 现在只保留「WebView 层一次 DOWN → 这一个函数」，圈和星屑都走 overlay（`fxFlash`/`fxStars`），
     * `--ei uioverlay 0` 时同一份状态退回 GL 画。
     */
    fun startSkinshipTouchFx(x: Float, y: Float) {
        // EX665：官方运行时（3 环 0060 + 20 星；occ/zcc 曲线、ApplyZoom、inheritOpa=48/255、bm17→16@10f）
        if (fxOfficial) { fxRt.startTouch(x, y); return }
        // EX657：UI 线程调用；与 GL 的 stepSkinParticlesOnly/drawSkinshipTouchFx 并发 → 统一在 skinFxLock 内改 skStars/burst 标志
        synchronized(skinFxLock) {
            skinFxX = x; skinFxY = y
            skinFxStart = android.os.SystemClock.uptimeMillis()
            skinFxBurst = true
            skStars.clear()
        }
        if (!skinFxInPage) return      // overlay 兜底路径：由 drawSkinshipTouchFx 生成
        // 页面路径（默认）：把 PC 的 prt 参数原样下发，页面按 21 帧时间轴自己画
        val d = motion("pm_skinship") ?: return
        val em = d.parts("touch_effect", "touch_effect", 0f).firstOrNull { it.emitter }
        // 引擎口径（0x1012e82d）：trigger=1 ⇒ N = (int)(fmin + rand*(fmax-fmin))；trigger=0 是周期发射，本特效不适用
        val n = if (skinFxMaxN > 0) skinFxMaxN else fxBurstCount(em)
        val life = d.stateLastTime("touch_effect", "star").let { if (it > 0f) it else 21f }
        onSkinshipStarFx?.invoke(x, y, n, em?.pVmin ?: 1.6667f,
            em?.pZmin ?: 2f, em?.pZmax ?: 1f, life, skinFxEmitterOpa(d),
            em?.pApplyZoomToVelocity ?: 0, fxSpread(em))
        if (skinFxDbg < 8) {
            skinFxDbg++
            AppLog.i("PMEmote", "touch fx: page starFx n=" + n + " at=" + x.toInt() + "," + y.toInt() +
                " life=" + life + " opa=" + String.format(java.util.Locale.US, "%.3f", skinFxEmitterOpa(d)) +
                " dataOpa=" + String.format(java.util.Locale.US, "%.3f",
                    (d.parts("touch_effect", "touch_effect", 0f).firstOrNull { it.emitter }?.opa ?: 1f)) +
                " zoomVel=" + (em?.pApplyZoomToVelocity ?: 0))
        }
    }

    /** overlay 模式：只推进星屑年龄并给 overlay 拍快照（GL 那份不画，避免双层） */
    private fun stepSkinParticlesOnly() {
        // EX657：与 UI 线程的 clear/spawn 并发 → 整段迭代+remove 在锁内，快照在锁内建好再发布
        val snap: List<FloatArray> = synchronized(skinFxLock) {
            if (skStars.isEmpty()) {
                emptyList()
            } else {
                val out = ArrayList<FloatArray>(skStars.size)
                val it = skStars.iterator()
                val nowMs = android.os.SystemClock.uptimeMillis()
                while (it.hasNext()) {
                    val st = it.next()
                    val age = st.age(nowMs)
                    // 第 5 位是**基准透明度**（粒子 opa × 发射器 opa）；Canvas 路径以前拿不到它，只能 q.opa*sc
                    out.add(floatArrayOf(st.x0 + st.vx * age, st.y0 + st.vy * age, age, st.sc, st.a))
                    if (age >= st.life) it.remove()
                }
                out
            }
        }
        skinUiWork.fxStars = snap
    }

    // （EX224：skinPx 版 drawSkinParticles 已删除 —— 星屑只有 skStars 一份状态）
    /** 按 R/L 时按钮先播 press（select=4），PC 的 bt_* over/press 状态 */
    @Volatile private var skinBtnPressT0 = 0L
    @Volatile private var skinBtnPressWhich = 0   // 1=R 2=L
    private var skinBtnPressDbg = 0
    fun pressSkinshipButton(which: Int) { skinBtnPressWhich = which; skinBtnPressT0 = android.os.SystemClock.uptimeMillis() }
    /** 人物开始移动/切面板时立刻收掉按下的 over（否则 280ms 的按下层和移动首帧叠在一起，R/L 会闪一下） */
    fun clearSkinshipButtonPress() { skinBtnPressT0 = 0L; skinBtnPressWhich = 0 }
    fun skinshipAffectionTier(): Int = skinLikeLimit
    fun skinshipAffectionValue(): Int = skinLikeCur

    /** 摸一下：当前好感度 +1（上限 = limit）。返回是否真的变了。 */
    fun bumpSkinshipAffection(): Boolean {
        // task-46 A2：fromAdv 禁摸头改档（同 PC：fromAdv 档位固定）
        if (skinFromAdv) return false
        if (skinLikeCur >= skinLikeLimit) return false
        skinLikeCur += 1
        // EX660：加好感时同步 flat 姿态档（koukando → C/B/A 待機ポーズ；--ei flattier 覆盖时不跟随）
        val pt = skinLikeCur.coerceIn(0, 2)
        flatTierCur = pt
        if (flatRoom != null && flatTierOverride < 0) flatRoom?.requestTier(pt)
        AppLog.i("PMEmote", "koukando " + (skinLikeCur - 1) + " → " + skinLikeCur + " (limit=" + skinLikeLimit + ")" + (if (flatRoom != null && flatTierOverride < 0) " (flatroom tier→" + pt + ")" else ""))
        return true
    }

    /** 通用星屑爆发（EX173）：count 个粒子、固定速率、缩放区间 —— 参数来自数据的 prt */
    private fun spawnStarBurst(x: Float, y: Float, count: Int, speed: Float, scMin: Float, scMax: Float,
                               life: Float, alpha: Float = 1f, area: Float = 0f) {
        // EX657：调用方可能是 UI 线程（swipe）或 GL 线程（burst）；重入锁（synchronized 可重入）
        synchronized(skinFxLock) {
        val rnd = java.util.Random()
        repeat(count) {
            val a = rnd.nextFloat() * 6.28318f
            skStars.add(SkStar().apply {
                // 引擎口径：粒子在发射器的 32*zx × 32*zy 区域内随机出生（`emitterPart` 的 eW/eH），
                // 不是全挤在触点这一个像素上 —— 挤在一点会叠成一圈"实心黄环"。
                this.x0 = x + (rnd.nextFloat() - 0.5f) * area
                this.y0 = y + (rnd.nextFloat() - 0.5f) * area
                this.t0 = android.os.SystemClock.uptimeMillis()
                vx = Math.cos(a.toDouble()).toFloat() * speed
                vy = Math.sin(a.toDouble()).toFloat() * speed
                sc = scMin + rnd.nextFloat() * (scMax - scMin)
                this.life = life
                this.a = alpha
            })
        }
        }
    }

    /** 甩动松手特效（swipe_release_effect）：3 层图标 + 3 个发射器（20+20+20 粒） */
    @Volatile private var skinSwipeT0 = 0L
    @Volatile private var skinSwipeX = 0f
    @Volatile private var skinSwipeY = 0f

    fun startSkinshipSwipeFx(x: Float, y: Float) {
        // EX665：官方 swipe_release_effect（L0 0060 / L1 0082 / L2 0081 三环层 + L3 20 星 + L4 t10 20 彩环 + L5 t0 20 彩环）
        if (fxOfficial) { fxRt.startRelease(x, y); return }
        val d = motion("pm_skinship") ?: return
        skinSwipeX = x; skinSwipeY = y; skinSwipeT0 = android.os.SystemClock.uptimeMillis()
        val life = d.stateLastTime("touch_effect", "star").let { if (it > 0f) it else 21f }
        // 数据 swipe_release_effect 的 3 个 type=4：
        // L3 20 粒 v1.6667 z1..2 ／ L4 20 粒 v3 z0.1..0.4 ／ L5 20 粒 v0.75 z0.2..0.6
        // 2026-11-12（EX244）：以前这里**无条件**塞进 overlay 的 skStars，绕过了 `skinFxInPage`；
        // 页面模式（默认）下触摸星屑在页面加法层、swipe 星屑却在 overlay ⇒ 同一种星两种层级。
        // 现在页面模式统一走 `onSkinshipStarFx`（页面画，和触摸星屑同一层），否则才用 overlay。
        val pageStars = if (skinFxInPage) onSkinshipStarFx else null
        var starN = 0
        if (pageStars != null) {
            // 页面回调不在锁内
            pageStars.invoke(x, y, 20, 1.6667f, 1f, 2f, life, 1f, 0, 0f)
            pageStars.invoke(x, y, 20, 3.0f, 0.1f, 0.4f, life, 1f, 0, 0f)
            pageStars.invoke(x, y, 20, 0.75f, 0.2f, 0.6f, life, 1f, 0, 0f)
        } else {
            // EX657：UI 线程 swipe → 3×20 粒 add 与 GL 迭代并发 → 锁内改；日志留到锁外
            synchronized(skinFxLock) {
                spawnStarBurst(x, y, 20, 1.6667f, 1f, 2f, life)
                spawnStarBurst(x, y, 20, 3.0f, 0.1f, 0.4f, life)
                spawnStarBurst(x, y, 20, 0.75f, 0.2f, 0.6f, life)
                starN = skStars.size
            }
        }
        AppLog.i("PMEmote", "skinship: swipe fx at " + x.toInt() + "," + y.toInt() + " stars=" + starN)
    }

    /** 触摸特效：点在角色身上的位置炸一下 */
    @Volatile private var skinFxStart = 0L
    // EX657（P0 CME）：skStars 是 UI 线程（startSkinshipTouchFx/startSkinshipSwipeFx → spawnStarBurst/clear）
    // 与 GL 线程（drawSkinshipTouchFx / stepSkinParticlesOnly 迭代+remove / resetSkinshipTransientState clear）共享的可变表。
    // 所有 skStars 访问一律 synchronized(skinFxLock)；锁内不做 onSkinshipStarFx 回调/日志（避免长临界区/重入语义混乱）。
    private val skinFxLock = Any()
    @Volatile private var skinFxX = 0f
    @Volatile private var skinFxY = 0f
    private val SKIN_FX_FRAMES = 42f                    // touch_effect/touch_effect lastTime=41
    private val SKIN_FX_MS = SKIN_FX_FRAMES * 16.7f     // ≈700 ms
    /** 星屑透明度覆盖（百分比）；-1 = 用数据（发射器 opa 48/255）。`--ei fxopa 100` 可 A/B */
    @Volatile private var skinFxOpaPct = -1
    /** `--ei fxfrz N`：把触摸特效钉在第 N 帧（对 PC 录屏逐帧 A/B 用；-1 = 正常播放） */
    @Volatile private var skinFxFrz = -1
    fun setSkinshipFxFrz(n: Int) { skinFxFrz = n }
    /** `--ei fxring N`：光环亮度百分比（默认 100；PC 录屏量到我们的环比它淡一点） */
    @Volatile private var skinFxRingPct = 100
    fun setSkinshipFxRing(pct: Int) { skinFxRingPct = pct.coerceIn(0, 300) }
    /** `--ei fxadd 0`：星屑一律按普通 alpha 画（旧行为），默认按数据的 bm（前 10 帧加法） */
    @Volatile private var skinFxForceAlpha = false
    /** `--ei fxmax N`：星屑同屏上限覆盖（0 = 用数据的 particleMaxNum=60） */
    @Volatile private var skinFxMaxN = 0
    fun setSkinshipFxDebug(opaPct: Int, forceAlpha: Boolean, maxN: Int = 0) {
        skinFxOpaPct = opaPct
        skinFxForceAlpha = forceAlpha
        skinFxMaxN = maxN
    }

    /** 星屑（数据 touch_effect/star：icon 0061，21 帧内缩到 0 并淡出 —— 数据里真正的粒子动作） */
    private class SkStar {
        /** 出生点（位置与年龄都按墙钟从它推导，不再每帧 +1 —— 否则 90/120Hz 屏上寿命与射程减半） */
        var x0 = 0f; var y0 = 0f; var t0 = 0L
        var vx = 0f; var vy = 0f
        var sc = 1f; var life = 21f
        /** 基准透明度 = 发射器那层的 `opa`（`particleInheritOpacity=1`）；几何缩放 `sc` 不参与 alpha */
        var a = 1f
        fun age(nowMs: Long): Float = ((nowMs - t0).toFloat() / 16.7f).coerceAtLeast(0f)
    }
    private val skStars = ArrayList<SkStar>()
    @Volatile private var skinFxBurst = false

    // （EX224：playSkinshipTouchFx 已并入 startSkinshipTouchFx，GL 层不再单独触发）

    /** 换装格被点了：在面板下沿显示这套制服的名字，2.6 s 后淡出 */
    // ===== 说话气泡（PC: motFuki = MotionPicture(chara="fukidashi")，fukiPos=(-76,128)、opacity 207）=====
    @Volatile private var fukiText = ""
    /**
     * 气泡的额外纵向偏移（stage px）：PC 的 `fukiPos=(-76,128)` 是**固定**的（motFuki 挂在面板层、
     * 不跟人物缩放/位移）。用户 2026-11-12 要求"和人物的纵坐标对齐"，所以这里跟着角色的
     * `CAM_Y + charDy`（由 MainActivity 轮询页面 `__native.charOffset()` 换算成舞台 px 后写入）。
     */
    @Volatile private var fukiDyStage = 0f
    @Volatile private var fukiDxStage = 0f
    // 纵向：基准 y=128、舞台高 544 ⇒ 允许 -70..300（上下各留出气泡高度）
    fun setSkinshipFukiOffsetStage(dy: Float) { fukiDyStage = dy.coerceIn(-70f, 300f) }
    // 横向：气泡壳 407 宽、基准中心 x = 480-76 = 404 ⇒ 左右各留 203，再留 8px 余量
    fun setSkinshipFukiOffsetXStage(dx: Float) { fukiDxStage = dx.coerceIn(-193f, 345f) }
    private var fukiT0 = 0L
    private var fukiHideT0 = 0L
    private var fukiDbg = 0

    /**
     * 台词内联动作（PC `ExConsole.parseTag`，`override.nut:14431-14439`）：
     * `@mNN`→mien（表情）、`@dNN`→diff（差分）、`@oNN`→old（动作）、
     * `@sNN`→打字速度（NN/100 px/帧）、`@r`→回基准速度。标签**不显示**；
     * 逐字显示到该位置时回调页面 `__dyn.tag()` 播 `isla_timeline`（EX250）。
     */
    private class FukiTag(val pos: Int, val kind: Int, val idx: Int) {
        companion object {
            const val MIEN = 0; const val DIFF = 1; const val OLD = 2; const val SPD = 3; const val SPDR = 4
        }
    }
    private var fukiTags: List<FukiTag> = emptyList()
    /** `at[i]` = 第 i 个字开始显示的毫秒偏移（`@s` 分段速度已累加进去） */
    private var fukiCharAt: LongArray = LongArray(0)
    private var fukiTagNext = 0
    /** hide 开始那一刻已显示的字数：hide 期间不再推进、也不再触发标签（EX251） */
    private var fukiHideN = -1
    @Volatile var onSkinshipFukiTag: ((String, Int) -> Unit)? = null
    /** `--ei fukifrz N`：把气泡 hide 钉在第 N 帧（0..12），用于逐帧核对"字随气泡一起消失" */
    @Volatile private var fukiFrzFrame = -1
    fun setSkinshipFukiFrz(f: Int) { fukiFrzFrame = f }
    /**
     * EX672（用户 PC 截图更正）：对话框背景 = **原 0017 壳（207/255）不动 + PC 交错点阵叠加**（默认）。
     * PC 的点是整张气泡上密集、一行行交错排列的点阵（不是 0017 自身那两行）：x 间距 8 stage px、y 间距 4、相邻行错开 4（半格）、
     * 半径 1.0 stage px、黑/深灰 alpha≈0.045（11/255）叠在 207 壳之上；只在壳内（0017 alpha 遮罩）；文字仍最后画。
     * --ei fukidots：0=纯原图（无点）；**1=原 0017 + PC 交错点阵（默认）**；2=旧 2 行整图烘焙 1x（调试）；3=旧 2 行整图烘焙 2x（调试）；
     * --ei fukibake2x 仅对旧烘焙（mode 2 时强制 2x）；仅 Canvas overlay 路径（GL 回退 uioverlay 0 = 原 0017 无点，记录）。
     */
    @Volatile private var fukiDotsMode = 1        // 0 纯原图 / 1 原图+交错点阵(默认) / 2 旧 2 行烘焙 1x / 3 旧 2 行烘焙 2x
    @Volatile private var fukiDotsOn = false      // 旧 2 行烘焙开关（仅 mode 2/3；保留原字段/API 兼容）
    @Volatile private var fukiStaggerOn = true    // PC 交错点阵叠加（默认开；mode 1）
    @Volatile private var fukiBake2x = false
    fun setFukiDotsMode(m: Int) {
        fukiDotsMode = m.coerceIn(0, 3)
        fukiDotsOn = fukiDotsMode >= 2
        fukiStaggerOn = fukiDotsMode == 1
    }
    fun setFukiDots(on: Boolean) { fukiDotsOn = on }
    /** EX668 ④：2x 烘焙（仅旧 2 行烘焙；--ei fukibake2x 1 或 fukidots 3） */
    fun setFukiBake2x(b: Boolean) { fukiBake2x = b }
    /** EX668 ②a：show 期间 worker 预读新套（转发给 FlatEmoteRenderer；worker 线程调用，不碰 GL） */
    fun preloadFlatCode(code: String) { flatRoom?.preloadFlatCode(code) }
    fun cancelPreload() { flatRoom?.cancelPreload() }
    private val fukiBakeCache = HashMap<String, Bitmap?>()
    /** 台词口型：PC SkinVoice —— 用 skinship_mouth[voice] 的逐帧 mlist 驱动 face_talk */
    @Volatile var onFukiTalk: ((Float) -> Unit)? = null
    private var fukiMouthVals: FloatArray? = null
    // EX665 口型 ②（PC SkinVoice 14065-14103；R21 §4.1/§9.5）：按帧计数推进。
    // 首帧立即 mlist[0]；此后每帧 _itvl++ / _idx++；_idx≥max-1 → end；条件 end || _itvl>5 || |val-_prev|>1.0 才下发
    // （end 下发 0；_prev 只在下发时更新；_itvl 只在下发时清零）。
    private var fukiMouthLast = -1       // 已处理到的帧（-1 = 未开始）
    private var fukiMouthItvl = 0        // _itvl：距上次下发的帧数
    private var fukiMouthPrev = 0f       // _prev：上次下发的值
    private var fukiMouthEnded = false
    private var fukiMouthStarted = false
    private var fukiMouthDbgN = 0
    fun setFukiMouthCsv(csv: String) {
        fukiMouthVals = runCatching {
            val t = csv.trim().removePrefix("[").removeSuffix("]")
            if (t.isEmpty()) FloatArray(0) else t.split(',').map { it.trim().toFloat() }.toFloatArray()
        }.getOrDefault(FloatArray(0))
        resetFukiTalkState()
    }
    private fun resetFukiTalkState() {
        fukiMouthLast = -1; fukiMouthItvl = 0; fukiMouthPrev = 0f
        fukiMouthEnded = false; fukiMouthStarted = false
    }
    /**
     * PC：语音停/句尾/切句/退出/换装/取消 → face_talk=0 **必发**（R21 §4.3 ②）。
     * 同时清掉 mlist（否则 hide 的 13 帧里 emitFukiTalk 会把同一句重新从 idx0 播起来）。
     */
    fun stopFukiTalk(why: String) {
        val sink = onFukiTalk
        val wasActive = fukiMouthStarted && !fukiMouthEnded
        if (sink != null) sink(0f)
        if (wasActive) AppLog.i("PMEmote", "talk zero (" + why + "; idx=" + fukiMouthLast +
            "; PC end/voice-stop → face_talk=0)")
        resetFukiTalkState()
        fukiMouthVals = null
    }
    private fun emitFukiTalk(ageMs: Long) {
        val sink = onFukiTalk ?: return
        val arr = fukiMouthVals
        if (arr == null || arr.isEmpty()) return
        // 帧计数：age 毫秒 → 帧（与 fuki 逐字显示同一个 age 基准；live 渲染 60fps 时 = passedFrame）
        val frameNow = (ageMs / 16.7f).toInt().coerceAtLeast(0)
        if (!fukiMouthStarted) {
            fukiMouthStarted = true
            fukiMouthLast = 0; fukiMouthItvl = 0; fukiMouthEnded = false
            fukiMouthPrev = arr[0]
            sink(arr[0])
            fukiMouthDbgN = 1
            AppLog.i("PMEmote", "talk first idx=0 v=" + talkF(arr[0]) + " mlist=" + arr.size +
                " frame=" + frameNow + " (PC SkinVoice immediate)")
            if (arr.size <= 1) {
                fukiMouthEnded = true
                sink(0f)
                AppLog.i("PMEmote", "talk end idx=0 sent=0.00 (mlist len=1)")
            }
        }
        val maxIdx = arr.size - 1
        while (!fukiMouthEnded && fukiMouthLast < frameNow) {
            fukiMouthLast++
            fukiMouthItvl++
            val idx = minOf(fukiMouthLast, maxIdx)
            val v = arr[idx]
            val end = fukiMouthLast >= maxIdx
            val d = kotlin.math.abs(v - fukiMouthPrev)
            if (end || fukiMouthItvl > 5 || d > 1.0f) {
                val sent = if (end) 0f else v
                sink(sent)
                fukiMouthDbgN++
                if (fukiMouthDbgN <= 60) AppLog.i("PMEmote", "talk " + (if (end) "end" else "send") +
                    " idx=" + idx + " frame=" + frameNow + " v=" + talkF(v) + " sent=" + talkF(sent) +
                    " itvl=" + fukiMouthItvl + " d=" + talkF(d) + " (PC: end || itvl>5 || |d|>1.0)")
                fukiMouthPrev = v; fukiMouthItvl = 0
                if (end) fukiMouthEnded = true
            }
        }
    }
    private fun talkF(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)

    /** 显示一句台词；charMs = 每字毫秒（PC 侧是 (tlen+1)*24/vfrm）；返回去掉内联标签后的文本 */
    fun showSkinshipFuki(raw: String, charMs: Long = 60L): String {
        val baseMs = charMs.coerceIn(20L, 200L)
        val (plain, tags) = parseFuki(raw)
        fukiText = plain.replace("\n", "")
        fukiTags = tags
        fukiTagNext = 0
        // 按 @s/@r 把「每字耗时」分段累加成时间表：pos 处的标签从该字起生效。
        val at = LongArray(fukiText.length + 1)
        var cur = baseMs.toFloat()
        var ti = 0
        for (i in fukiText.indices) {
            while (ti < tags.size && tags[ti].pos <= i) {
                val tg = tags[ti++]
                if (tg.kind == FukiTag.SPD) cur = 400.08f / tg.idx.coerceAtLeast(1)   // 24*16.67/(n/100)
                else if (tg.kind == FukiTag.SPDR) cur = baseMs.toFloat()
            }
            at[i + 1] = at[i] + cur.toLong()
        }
        fukiCharAt = at
        fukiT0 = android.os.SystemClock.uptimeMillis()
        fukiHideT0 = 0L
        fukiHideN = -1
        // EX665 口型：新台词 → 采样器从 idx0 重新起（首帧立即下发 mlist[0]；CSV 随后 setFukiMouthCsv 设置）
        resetFukiTalkState()
        fukiMouthVals = null
        return fukiText
    }

    private fun parseFuki(raw: String): Pair<String, List<FukiTag>> {
        val chars = StringBuilder()
        val tags = ArrayList<FukiTag>()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '@' && i + 1 < raw.length) {
                val c = raw[i + 1]
                if (c == 'm' || c == 'd' || c == 'o') {
                    var j = i + 2
                    var n = 0
                    var any = false
                    while (j < raw.length && raw[j] in '0'..'9') { n = n * 10 + (raw[j] - '0'); j++; any = true }
                    if (any) {
                        tags.add(FukiTag(chars.length,
                            when (c) { 'm' -> FukiTag.MIEN; 'd' -> FukiTag.DIFF; else -> FukiTag.OLD }, n))
                        i = j; continue
                    }
                } else if (c == 's' || c == 'r') {
                    var j = i + 2
                    var n = 0
                    var any = false
                    while (j < raw.length && raw[j] in '0'..'9') { n = n * 10 + (raw[j] - '0'); j++; any = true }
                    if (c == 's' && any && n > 0) tags.add(FukiTag(chars.length, FukiTag.SPD, n))
                    else if (c == 'r') tags.add(FukiTag(chars.length, FukiTag.SPDR, 0))
                    i = j; continue
                } else if (c == '@') {
                    i += 2; chars.append('@'); continue
                }
            }
            chars.append(ch); i++
        }
        return chars.toString() to tags
    }

    /** 已显示的字数（`@s` 分段速度已烘进 `fukiCharAt`） */
    private fun fukiRevealCount(ageMs: Long): Int {
        val at = fukiCharAt
        var n = 0
        while (n + 1 < at.size && at[n + 1] <= ageMs) n++
        return n
    }

    /** 逐字进度跨过标签位置时触发（mien/diff/old → 页面 playTimeline；spd 已烘进时间表） */
    private fun fukiFireTags(n: Int) {
        while (fukiTagNext < fukiTags.size && fukiTags[fukiTagNext].pos <= n) {
            val t = fukiTags[fukiTagNext++]
            if (t.kind <= FukiTag.OLD) {
                val name = when (t.kind) { FukiTag.MIEN -> "mien"; FukiTag.DIFF -> "diff"; else -> "old" }
                AppLog.i("Plamemo", "fuki tag " + name + "=" + t.idx + " at char " + t.pos)
                onSkinshipFukiTag?.invoke(name, t.idx)
            }
        }
    }

    fun hideSkinshipFuki() {
        if (fukiHideT0 == 0L) {
            // EX665：endReaction（语音停/取消/超时/换装/退出）→ 立即 face_talk=0（PC SkinVoice 见 !voice.playing 即 end→0）
            stopFukiTalk("hide start (voice stop/endReaction)")
            fukiHideT0 = android.os.SystemClock.uptimeMillis()
            // EX251：取消对话后，文字不再继续吐字，后面的 @o/@m 标签也不许再触发
            fukiHideN = fukiRevealCount(fukiHideT0 - fukiT0)
        }
    }
    fun skinshipFukiShowing(): Boolean = fukiText.isNotEmpty() && fukiHideT0 == 0L

    @Volatile private var skinNameIdx = -1
    /** EX272：换装名气泡要"随面板出来" —— 面板 show 期间窗口相对展开位的水平位移（舞台 px） */
    private var skinPanelDx = 0f
    /** 面板完全展开时窗口部件的 cx（缓存；用来算 skinPanelDx） */
    private var skinPanelSettledWx = Float.NaN
    /** 本次开面板是否已经把气泡的计时锚到"面板开始滑入"那一帧 */
    @Volatile private var skinNameAnchored = false
    /** 气泡里选中的那套 == 当前套：PC decideCostume 的 crntCos == _focus，此时不显示确认圆钮 */
    @Volatile private var skinNameSameSuit = false
    @Volatile private var skinNameStart = 0L
    private val SKIN_NAME_MS = 2600L

    /** 触点（舞台坐标）：名字窗口按数据偏移出现在它的左上方 */
    private var skinNameX = 480f
    private var skinNameY = 272f

    /** task-42（用户：确认圆圈一直留着）：换套完成/帘子收起后，选中==当前套 → PC updateCurMot param=0（圆圈消失；气泡可留到 2.6s 结束） */
    fun setSkinshipUniformSameSuit() {
        // EX668 ②b（用户：PC 确认按钮在帘子开始上升的一瞬间消失）：hide start 调用 → bt_circle 过滤 + 与 curtain hide t=0 同拍。
        // 日志由 MainActivity hideNow 统一打一条 "confirm btn hide at hide start ..."（R31：去重，避免两行）
        skinNameSameSuit = true
    }

    fun showSkinshipUniformName(idx1: Int, x: Float, y: Float, same: Boolean = false) {
        skinNameSameSuit = same
        skinNameIdx = (idx1 - 1).coerceIn(0, 14)
        skinNameX = x
        skinNameY = y
        skinNameStart = android.os.SystemClock.uptimeMillis()
        skinNameAnchored = false  // 若面板正在滑入，等"面板开始滑入"那一帧再锚一次计时
    }
    /** EX668 ③（PC 滑动期间 cursor+name 播 hide）：选格瞬间先收起旧 name/圆钮，滑完(30f≈500ms)再于新格出 name（bt_circle 随 same 决定） */
    fun hideSkinshipUniformName() {
        skinNameStart = 0L
        skinNameAnchored = false
    }

    /** 一批部件的包围盒 [x,y,w,h]（舞台坐标）；空/取不到 icon 时返回 null */
    private fun skinPartsRect(d: MotionDoc, parts: List<MotionDoc.Part>): FloatArray? {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (p in parts) {
            val ic = d.icon(p.tex, p.icon) ?: continue
            l = minOf(l, p.cx - ic.ox * p.sx)
            r = maxOf(r, p.cx - ic.ox * p.sx + ic.w * p.sx)
            t = minOf(t, p.cy - ic.oy * p.sy)
            b = maxOf(b, p.cy - ic.oy * p.sy + ic.h * p.sy)
        }
        if (l > r) return null
        return floatArrayOf(l, t, r - l, b - t)
    }

    /**
     * 把一批部件的坐标整体平移（数据里这些 UI 对象没有 position，由宿主面板摆位）。
     * ⚠️ 裁剪窗（type=7 的 `clip`）也是**舞台坐标**，必须一起平移 ——
     * 否则部件挪了、窗口留在原地，整块内容会被裁没（好感度的刻度条就是这样消失的）。
     */
    private fun shiftSkinParts(parts: List<MotionDoc.Part>, dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        for (q in parts) {
            q.cx += dx; q.cy += dy
            q.clip?.let { c -> c[0] += dx; c[1] += dy }
        }
    }

    /** 画一批部件（统一走 pm_skinship 的图集） */
    private fun drawSkinParts(parts: List<MotionDoc.Part>, alpha: Float) {
        if (parts.isEmpty() || alpha <= 0.004f) return
        drawMotionParts("pm_skinship", parts, 1f, 0f, alpha)
    }

    // （EX224：旧的 GL 版圆 drawSkinTouchEffect 已删除 —— 圈现在和星屑一起走 overlay 的 fxFlash）

    /** 松手特效（EX173）：`swipe_release_effect` 的 3 层图标按年龄播放，整组平移到松手点 */
    private fun updateSwipeFx(d: MotionDoc) {
        val t0 = skinSwipeT0
        if (t0 <= 0L) return
        val age = (android.os.SystemClock.uptimeMillis() - t0).toFloat()
        val total = d.stateLastTime("swipe_effect", "swipe_release_effect").let { if (it > 0f) it else 31f }
        val ms = total * 16.7f
        if (age < 0f || age > ms + 120f) { skinSwipeT0 = 0L; return }
        if (!d.hasObject("swipe_effect")) return
        val parts = d.parts("swipe_effect", "swipe_release_effect", age / 16.7f).filter { !it.emitter }
        if (parts.isEmpty()) return
        val b = skinPartsRect(d, parts) ?: return
        shiftSkinParts(parts, skinSwipeX - (b[0] + b[2] / 2f), skinSwipeY - (b[1] + b[3] / 2f))
        val a = if (age > ms - 150f) ((ms + 120f - age) / 150f).coerceIn(0f, 1f) else 1f
        if (skinUiOverlayOn) { skinUiWork.swipe = parts; skinUiWork.swipeA = a }
        else drawSkinParts(parts, a)
    }
    /**
     * 触摸特效的粒子透明度：发射器层（`touch_effect/touch_effect` 的 レイヤ1）在 t=0 写了 `opa:48`，
     * 该层 `particleInheritOpacity=1` ⇒ 粒子 alpha = 粒子自身 opa × 48/255 ≈ 0.188。
     * 这是 PC 的实测口径（数据里就有），以前漏乘 ⇒ 星屑亮约 5 倍。
     */
    /**
     * 引擎口径的出生散布半径（stage px）：`particle`(layer +0x04) 是散布模式（0x1012ed62），
     * 半径取 `prt.range`（mask bit5）。本数据的 touch_effect：particle=1、mask=31 没有 range
     * ⇒ 半径 0 ⇒ **仍然是同点出生**（这条只做语义对齐，不改观感）。
     */
    private fun fxSpread(em: MotionDoc.Part?): Float {
        if (em == null) return 0f
        val mode = em.pSpreadMode
        if (mode != 1 && mode != 2) return 0f      // 0 = 点发射；≥3 退化为 0
        return em.pRange.coerceAtLeast(0f)
    }

    /** 引擎口径（0x1012e82d）：trigger=1 时本次爆发颗数 = (int)(fmin + rand*(fmax-fmin)) */
    private fun fxBurstCount(em: MotionDoc.Part?): Int {
        val fmin = em?.pFmin ?: 10f
        val fmax = em?.pFmax ?: 10f
        val v = fmin + java.util.Random().nextFloat() * (fmax - fmin)
        return v.toInt().coerceIn(1, 200)
    }

    private fun skinFxEmitterOpa(d: MotionDoc): Float {
        if (skinFxOpaPct >= 0) return (skinFxOpaPct / 100f).coerceIn(0f, 1f)
        // 数据里发射器帧是 opa:48（=0.188），引擎在出生时把它拷给粒子。
        // 2026-11-11 用 PC 录屏（`Android/屏幕录制 2026-11-11 075742.mp4`）核对：
        // 点角色那一下的 16 帧里星屑只是**环边上几颗很淡的白点**，几乎看不出黄色；
        // 所以按数据口径默认 0.188（以前默认 1.0 会是一团亮黄点，明显过重）。
        // --ei fxopa N 可覆盖（19 = 数据值，100 = 旧的重口）。
        return 0.188f
    }

    private fun drawSkinshipTouchFx(d: MotionDoc) {
        val t0 = skinFxStart
        if (t0 <= 0L) return
        val age = if (skinFxFrz >= 0) skinFxFrz * 16.7f else (android.os.SystemClock.uptimeMillis() - t0).toFloat()
        // 2026-11-12（EX244）：特效结束/对象缺失时**要把快照里的 fxFlash 清掉**，
        // 否则 overlay 会一直留着最后一帧的环（只在别的内容触发重绘时才被覆盖）。
        if (age < 0f || age > SKIN_FX_MS + 200f || !d.hasObject("touch_effect")) {
            if (skinUiWork.fxFlash.isNotEmpty()) { skinUiWork.fxFlash = emptyList(); skinUiWork.fxFlashA = 0f }
            return
        }

        if (skinFxBurst && skinFxInPage) skinFxBurst = false   // 页面画时这个标志只用来清一次
        if (skinFxBurst && !skinFxInPage) {   // EX227：页面在画时 overlay 不重复撒（光环仍走下面）
            // EX657：GL 线程；clear+spawn 与 UI 的 clear/spawn 并发 → 锁内完成；日志/回调留到锁外
            var didBurst = false
            var bN = 0; var bX = 0f; var bY = 0f
            var base = 21f; var emitOpa = 0.188f
            var eF0 = 0f; var eF1 = 0f; var eV = 0f; var eZ0 = 0f; var eZ1 = 0f
            synchronized(skinFxLock) {
                if (skinFxBurst) {
                    skinFxBurst = false
                    skStars.clear()
                    val em = d.parts("touch_effect", "touch_effect", 0f).firstOrNull { it.emitter }
                    // 寿命 = 星屑子 motion 自己的 lastTime（star = 21 帧）；引擎里没有寿命字段
                    base = d.stateLastTime("touch_effect", "star").let { if (it > 0f) it else 21f }
                    // 透明度乘**发射器那层的 opa**（48/255，particleInheritOpacity=1 时出生拷一次）
                    emitOpa = skinFxEmitterOpa(d)
                    // 引擎口径（emotedriver_d 反汇编 0x1012e82d / 0x1012e9a5）：
                    //   trigger=1 ⇒ **当帧一次 new 出 N 颗**，N = 随机(fmin..fmax) = 20；
                    //   只有 trigger=0 才是"每 60/f 帧一颗"。particle 字段在这条路径上根本没人读。
                    val n = if (skinFxMaxN > 0) skinFxMaxN else fxBurstCount(em)
                    // 出生点 = 发射器世界坐标 + 偏移（本数据偏移=0）⇒ 20 颗**同点出生**，靠 amin..amax 方向散开
                    bX = skinFxX; bY = skinFxY
                    spawnStarBurst(bX, bY, n, em?.pVmin ?: 1.6667f,
                        em?.pZmin ?: 2f, em?.pZmax ?: 1f, base, emitOpa, area = fxSpread(em) * 2f)
                    bN = skStars.size
                    eF0 = em?.pFmin ?: 0f; eF1 = em?.pFmax ?: 0f; eV = em?.pVmin ?: 0f
                    eZ0 = em?.pZmin ?: 0f; eZ1 = em?.pZmax ?: 0f
                    didBurst = true
                }
            }
            if (didBurst && skinFxDbg < 8) {
                skinFxDbg++
                AppLog.i("PMEmote", "touch fx: burst n=" + bN +
                    " at=" + bX.toInt() + "," + bY.toInt() + " life=" + base +
                    " emitOpa=" + String.format(java.util.Locale.US, "%.3f", emitOpa) +
                    " f=" + eF0 + ".." + eF1 +
                    " v=" + eV + " z=" + eZ0 + ".." + eZ1)
            }
        }

        // 闪光：数据里的 3 个加法图标，整体平移到触点（数据里没有 position）
        val flash = d.parts("touch_effect", "touch_effect", age / 16.7f, emptyMap())
        if (flash.isNotEmpty()) {
            var sx = 0f
            var sy = 0f
            for (q in flash) { sx += q.cx; sy += q.cy }
            shiftSkinParts(flash, skinFxX - sx / flash.size, skinFxY - sy / flash.size)
            val a = (((SKIN_FX_MS + 200f - age) / 200f).coerceIn(0f, 1f) * (skinFxRingPct / 100f))
                .coerceIn(0f, 3f)
            // EX171（A4）：闪光/星屑都搬到 overlay（GL 在角色下面，白制服上几乎看不见）
            if (skinUiOverlayOn) { skinUiWork.fxFlash = flash; skinUiWork.fxFlashA = a }
            else drawSkinParts(flash, a)
        }

        // 星屑：每个粒子画 `touch_effect/star` 在该年龄的样子
        // EX657：整段迭代+remove 在 skinFxLock 内（UI 线程 swipe/burst 会 add/clear）；不回调/不打日志
        synchronized(skinFxLock) {
        if (skStars.isEmpty()) return
        // EX224：overlay 模式下星屑由 `stepSkinParticlesOnly()` 推进年龄并发布快照，
        // 这里再画一遍就是 GL/overlay 双层（背景处能看到两份影子）。
        if (skinUiOverlayOn) return
        val it = skStars.iterator()
        val pg = motionPage("pm_skinship", "tex#001")
        val psize = motionPageSize["pm_skinship/tex#001"] ?: (1024 to 1024)
        val nowMs = android.os.SystemClock.uptimeMillis()
        while (it.hasNext()) {
            val st = it.next()
            val age = st.age(nowMs)
            val sx = st.x0 + st.vx * age
            val sy = st.y0 + st.vy * age
            val sub = d.parts("touch_effect", "star", age)
            if (pg != 0) {
                for (q in sub) {
                    val ic = d.icon(q.tex, q.icon) ?: continue
                    val w = ic.w * q.sx * st.sc
                    val h = ic.h * q.sy * st.sc
                    if (w <= 0.5f || h <= 0.5f) continue
                    // 数据口径：star 的 t=0 帧 bm=17（加法），t=10 帧 mask=0 ⇒ 缺省 bm=16（alpha）。
                    // 以前一律 setBlend(0)，是为了在白制服上看得见，代价是整段变成"实心黄点"，与 PC 不同。
                    setBlend(if (skinFxForceAlpha) 0 else blendFor(q))
                    // alpha 只由「粒子自身 opa × 发射器 opa」决定；随机缩放是几何量，不该乘进 alpha
                    drawQuad(pg, psize.first.toFloat(), psize.second.toFloat(), ic.left, ic.top, ic.w, ic.h,
                        sx - w / 2f, sy - h / 2f, w, h, 1f, 1f, 1f, (q.opa * st.a).coerceIn(0f, 1f))
                }
            }
            if (age >= st.life) it.remove()
        }
        }
        setBlend(0)
    }

    /**
     * 换装名的气泡：**整块都从数据来** —— `cursor/normal` 这一状态本身由三层组成：
     *   `1`（tex#001/0051，光标）、`popup`（tex#001/0016，气泡外壳）、以及 popup 下面
     *   把 `uniform_name` 实例化到 (−109,+12) 的那条实例层（名字文字）。
     * 所以只画一个状态就能同时得到「外壳 + 名字」，位置也由数据里的相对偏移决定；
     * 参数 `costume`（0..14）会顺着实例的 vars 传下去，选第几套制服的名字。
     * 锚点：数据只给了组内相对偏移（popup 在光标 −101/+53），整组摆哪儿是脚本算的
     * （override.nut:9878 `setTop/setLeft` ← 按钮矩形）。这里按「工具提示」的语义锚：
     * 把**气泡外壳**的右下角放在触点左上方（气泡本来就在光标左侧），光标画在触点。
     */
    // (气泡实现见 drawSkinshipFuki 的 Canvas 版)

    /**
     * EX272：换装面板 show 第 t 帧时，窗口部件相对"完全展开"位置的水平位移（舞台 px）。
     * 数据：`selectwindow` 的 coord 从 668 滑到 292（`costume_select_mode/show`，t=0..20）。
     * 气泡挂在格子上，必须跟着这个位移一起动，才能"随面板出来"。
     */
    private fun skinPanelWindowDx(t: Float): Float {
        val d = motion("pm_skinship") ?: return 0f
        if (skinPanelSettledWx.isNaN()) {
            val settled = d.parts("costume_select_mode", "show", 25f)
                .firstOrNull { it.label == "selectwindow" } ?: return 0f
            skinPanelSettledWx = settled.cx
        }
        val cur = d.parts("costume_select_mode", "show", t)
            .firstOrNull { it.label == "selectwindow" } ?: return 0f
        return cur.cx - skinPanelSettledWx
    }

    private fun drawSkinshipUniformName(d: MotionDoc) {
        if (!skinCostume || skinNameIdx !in 0..14) return
        // EX272：开面板头 16 帧在播 skinship_mode/hide（面板还没出来）——
        // 这几天看见的"气泡先孤零零出现"就是它。等面板开始滑入了再画。
        val ct = (android.os.SystemClock.uptimeMillis() - skinCostumeT0) / 16.7f
        if (skinCostumeAnim == 0 && ct < 16f) return
        val age = android.os.SystemClock.uptimeMillis() - skinNameStart
        if (age < 0 || age > SKIN_NAME_MS) return
        if (!d.hasObject("cursor") || !d.stateNames("cursor").contains("normal")) return
        // 只画气泡（popup + 里面的名字）；`1`..`7` 是光标那套图层，它的坐标是给鼠标位置用的，
        // 跟着气泡一起平移会在屏幕顶上留下一个虚线框（实测）。
        // circle/bt_circle 的 parameter param（0..1）决定圆钮画不画：PC 只在"选中 != 当前套"时置 1
        val all = d.parts("cursor", "normal", 0f, mapOf(
            "costume" to skinNameIdx.toFloat(),
            "param" to if (skinNameSameSuit) 0f else 1f))
        var parts = all.filter { it.label != "1" && it.label != "2" && it.label != "3" &&
            it.label != "4" && it.label != "5" && it.label != "6" && it.label != "7" }
        // PC 的确认圆钮是 popup 的子层 bt_circle；**同一套**不需要确认，直接不画
        if (skinNameSameSuit) parts = parts.filter { it.label != "bt_circle" }
        if (parts.isEmpty()) return
        // PC calUpdateCurMot：motCur/motFuki.setCoord(选中格的 getLeft/getTop) —— 即**整组原点落在格子上**，
        // popup 自己带 (-101,53) 的相对偏移，所以气泡自然出现在格子左侧偏下。
        // 采样时原点在 (480,272)，这里把整组平移到格子中心即可。
        shiftSkinParts(parts, skinNameX - 480f + skinPanelDx, skinNameY - 272f)
        val a = if (age > SKIN_NAME_MS - 400) (SKIN_NAME_MS - age) / 400f else 1f
        val a2 = a.coerceIn(0f, 1f)
        // EX165：换装名气泡也搬到 overlay（GL 在角色下面，会被头发挡住）
        if (skinUiOverlayOn) { skinUiWork.name = parts; skinUiWork.nameA = a2 }
        else drawSkinParts(parts, a2)
    }

    /** 换装名按包围盒摆放（w>0：左上角→(x,y)、宽→w；w<=0：按中心→(x,y)） */
    private fun placeSkinParts(d: MotionDoc, parts: List<MotionDoc.Part>, x: Float, y: Float, w: Float) {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (p in parts) {
            val ic = d.icon(p.tex, p.icon) ?: continue
            l = minOf(l, p.cx - ic.ox * p.sx)
            r = maxOf(r, p.cx - ic.ox * p.sx + ic.w * p.sx)
            t = minOf(t, p.cy - ic.oy * p.sy)
            b = maxOf(b, p.cy - ic.oy * p.sy + ic.h * p.sy)
        }
        if (l > r) return
        val k = if (w > 0f && r - l > 1f) w / (r - l) else 1f
        val ox = if (w > 0f) x else x - (r - l) * 0.5f
        val oy = if (w > 0f) y else y - (b - t) * 0.5f
        for (p in parts) {
            val ic = d.icon(p.tex, p.icon) ?: continue
            val nl = ox + (p.cx - ic.ox * p.sx - l) * k
            val nt = oy + (p.cy - ic.oy * p.sy - t) * k
            p.sx *= k
            p.sy *= k
            p.cx = nl + ic.ox * p.sx
            p.cy = nt + ic.oy * p.sy
        }
    }

    private var skinFxDbg = 0
    // ---- skinship 角色：两套预渲染帧（idle / react），GL 纹理轮播 ----
    private class SkinPending(val set: String, val bmp: android.graphics.Bitmap)
    private val skinPending = java.util.ArrayList<SkinPending>()
    private var skinPendingCount = 0
    private val skinIdle = java.util.ArrayList<Int>()
    private val skinReact = java.util.ArrayList<Int>()
    private val skinReactHead = java.util.ArrayList<Int>()
    // 每套帧的画布元数据（idle / react 画布尺寸不同，不能共用）
    private val skinMeta = HashMap<String, FloatArray>()
    @Volatile private var skinOriginX = 0f
    @Volatile private var skinOriginY = 0f
    @Volatile private var skinModelW = 0f
    @Volatile private var skinModelH = 0f
    @Volatile private var skinAnimStartMs = 0L
    @Volatile private var skinReactStartMs = 0L
    @Volatile private var skinReactActiveName = "react"
    private var skinReactActive: java.util.ArrayList<Int> = skinReact
    private var skinFrameMs = 120L

    fun addSkinshipFrame(
        set: String,
        bmp: android.graphics.Bitmap,
        originX: Float,
        originY: Float,
        modelW: Float,
        modelH: Float,
    ) {
        if (!skinMeta.containsKey(set)) skinMeta[set] = floatArrayOf(originX, originY, modelW, modelH)
        synchronized(skinPending) {
            skinPending.add(SkinPending(set, bmp))
            skinPendingCount++
        }
    }

    fun hasSkinshipCharacter(): Boolean = skinIdle.isNotEmpty()

    /**
     * 触摸角色：按部位播一次反应帧（播完自动回待机）。
     * 头 → head 那套（照れ），手臂/身体 → body 那套（びっくり）。
     */
    fun playSkinshipReaction(zone: String) {
        val set = if (zone == "head") skinReactHead else skinReact
        AppLog.i("PMEmote", "react play: zone=" + zone + " set=" + set.size + " (idle=" + skinIdle.size + " body=" + skinReact.size + " head=" + skinReactHead.size + ")")
        // 注意：反应状态必须无条件设置 —— PNG 反应帧已经下线（几何接管），
        // 以前放在 if (set.isNotEmpty()) 里，导致 skinReact 为空时点了没反应。
        skinReactActiveName = if (zone == "head") "react_head" else "react"
        skinReactActive = set
        skinReactStartMs = android.os.SystemClock.uptimeMillis()
        skinGeoReactStart = skinReactStartMs
        skinGeoReactName = skinReactActiveName ?: ""
        // 18d-2a：flatroom 反应微动（head→react_head / body→react；6 帧×100ms k=1-gi/5；head 加 face_cheek）
        val fr = flatRoom
        if (fr != null && !flatRoomFailed()) {
            fr.playReaction(zone)
            AppLog.i("PMEmote", "skinship: react " + zone + " (flatroom micro-motion: " +
                (if (zone == "head") "react_head head_UD+6k head_LR-7k hair_LR-6k face_cheek=1" else "react head_UD-13k head_LR+2k hair_LR+9k hair_UD-5k") +
                "; 6x100ms k=1-gi/5)")
        }
    }

    /** GL 线程：每帧最多上传一张 */
    private fun uploadSkinshipCharacterIfNeeded() {
        val next: SkinPending?
        synchronized(skinPending) {
            next = skinPending.firstOrNull { p ->
                (p.set == "idle" && skinIdle.size < countSet("idle")) ||
                    (p.set == "react" && skinReact.size < countSet("react")) ||
                    (p.set == "react_head" && skinReactHead.size < countSet("react_head"))
            }
        }
        val item = next ?: return
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, item.bmp, 0)
        when (item.set) {
            "idle" -> {
                skinIdle.add(id[0])
                if (skinIdle.size == 1) skinAnimStartMs = android.os.SystemClock.uptimeMillis()
            }
            "react_head" -> skinReactHead.add(id[0])
            else -> skinReact.add(id[0])
        }
        synchronized(skinPending) { skinPending.remove(item) }
    }

    private fun countSet(set: String): Int {
        var n = 0
        synchronized(skinPending) { for (p in skinPending) if (p.set == set) n++ }
        return when (set) {
            "idle" -> skinIdle.size + n
            "react_head" -> skinReactHead.size + n
            else -> skinReact.size + n
        }
    }

    private fun metaOf(set: String): FloatArray? = skinMeta[set]

    /**
     * WebGL 路线（官方引擎）的角色矩形：页面把 `player.charaBounds` 换算成 CSS px 报上来，
     * 原生这边换成舞台坐标存这里。web 模式下没有 PNG 也没有几何帧，命中只能靠它。
     */
    @Volatile private var skinWebCharRect: FloatArray? = null
    fun setSkinshipWebCharRect(l: Float, t: Float, r: Float, b: Float) {
        if (r - l < 8f || b - t < 8f) return
        skinWebCharRect = floatArrayOf(l, t, r - l, b - t)
    }
    /**
     * WebView 销毁时清掉缓存矩形，避免下一次进房拿旧位置做命中。
     * 2026-11-09（交叉检查 N-8）：模型变换（skinMScale/Cx/Cy）也要归零 ——
     * `stageToModel` 只要 s>0 就优先用它，会在新模型加载完之前 2~3 秒内把点按全反解到上次的位置。
     */
    fun clearSkinshipWebCharRect() {
        skinWebCharRect = null
        skinMScale = 0f
    }

    /** 拖动时即时平移模型变换（dx/dy 是 canvas px），让 8 区命中不必等 150ms 的重新 poll。 */
    fun nudgeSkinshipModelTransform(dx: Float, dy: Float) {
        if (skinMScale <= 0f) return
        skinMCx += dx
        skinMCy += dy
    }

    /** 角色当前在舞台上的矩形（用于点击命中，取待机那套） */
    private fun skinshipCharRect(): FloatArray? {
        // 几何路径下没有 PNG 纹理（skinIdle 为空），但角色照样在屏幕上 —— 这里两个都要认。
        // web 模式（官方引擎）连几何帧都没有，退回页面报上来的包围盒。
        if (skinIdle.isEmpty() && skinGeoFrames == null) return skinWebCharRect
        // PC 截图校准：zoom 直接用 skinship_param 的 0.70（模型单位→像素 1:1，不乘投影），
        // 原点让「头发顶端」落在舞台 y≈30、身体中心落在舞台 x≈468。
        // 对 PC 截图（アイラの部屋）校准：角色内容 bbox 宽 958 单位对到屏上 ~450 px ⇒ zoom 0.47；
        // 再按"内容盒左上角"对齐：内容顶 y=25、水平中心 x=400（960 舞台坐标）。
        // PC 真值（override.nut:12328 setScale(0.70) + 画面 1280x720→960x544）：
        // zoom = 0.70 * 0.75 = 0.525；C = (480, 272 + 0.75*224*0.70) = (480, 389.6)
        // cx 由 skinCharCx() 给：PC 的 x=0 = 舞台中心 480，换装模式再左移 StartOffsetX[0]（数据）
        val zoom = SKIN_CHAR_ZOOM
        val cx = skinCharCx()
        val cy = SKIN_CHAR_CY
        val meta = metaOf("idle") ?: return null
        val dx = cx + meta[0] * zoom
        val dy = cy + meta[1] * zoom
        return floatArrayOf(dx, dy, meta[2] * zoom, meta[3] * zoom)
    }

    // ===== 8 区精确命中（PC touchList 的 hit_* 形状）=====
    /** 页面报上来的模型空间变换（canvas_px = coord + model*scale + canvas/2），与 bounds() 同一套公式 */
    @Volatile private var skinMScale = 0f
    @Volatile private var skinMCx = 0f
    @Volatile private var skinMCy = 0f
    @Volatile private var skinMW = 0f
    @Volatile private var skinMH = 0f
    @Volatile private var skinMDpr = 2f
    /** hit_zones.json：PC 的 8 个命中形状（模型坐标）；null = 还没读到 */
    @Volatile private var hitZones: Map<String, FloatArray>? = null
    @Volatile private var hitZoneOrder: List<String> = emptyList()
    @Volatile private var hitZoneLoadTried = false

    fun skinshipModelScale(): Float = skinMScale

    fun setSkinshipModelTransform(s: Float, cx: Float, cy: Float, w: Float, h: Float, dpr: Float) {
        if (s <= 0.00001f || w <= 0f || h <= 0f) return
        skinMScale = s; skinMCx = cx; skinMCy = cy; skinMW = w; skinMH = h
        skinMDpr = if (dpr > 0.1f) dpr else 1f
    }

    private fun loadHitZones(): Map<String, FloatArray>? {
        hitZones?.let { return it }
        if (hitZoneLoadTried) return null
        hitZoneLoadTried = true
        return runCatching {
            val txt = assets.open("webgl/data/hit_zones.json").bufferedReader().use { it.readText() }
            val j = org.json.JSONObject(txt)
            val zs = j.optJSONObject("zones") ?: return@runCatching null
            val m = HashMap<String, FloatArray>()
            for (k in zs.keys()) {
                val a = zs.optJSONArray(k) ?: continue
                if (a.length() < 4) continue
                m[k] = floatArrayOf(
                    a.optDouble(0, 0.0).toFloat(), a.optDouble(1, 0.0).toFloat(),
                    a.optDouble(2, 0.0).toFloat(), a.optDouble(3, 0.0).toFloat())
            }
            val ord = ArrayList<String>()
            j.optJSONArray("order")?.let { for (i in 0 until it.length()) ord.add(it.optString(i)) }
            hitZoneOrder = if (ord.isNotEmpty()) ord else listOf("head","body","legs_l","legs_r","arm_la","arm_ra","arm_lb","arm_rb")
            AppLog.i("PMEmote", "skinship: hit zones loaded " + m.keys.joinToString(","))
            m
        }.getOrNull().also { hitZones = it }
    }

    /** 舞台坐标 → 模型坐标（模型空间就是 PSB 的坐标：y 向下为正） */
    private fun stageToModel(x: Float, y: Float): FloatArray? {
        if (skinMScale <= 0f || skinMW <= 0f) return null
        val cssW = skinMW / skinMDpr
        val cssH = skinMH / skinMDpr
        if (cssW <= 1f || cssH <= 1f) return null
        val cssX = x * cssW / 960f
        val cssY = y * cssH / 544f
        val px = cssX * skinMDpr
        val py = cssY * skinMDpr
        return floatArrayOf(
            (px - skinMW / 2f - skinMCx) / skinMScale,
            (py - skinMH / 2f - skinMCy) / skinMScale)
    }

    /** PC checkTouch：按 touchList 顺序命中 8 个形状，arm_la/lb → arm_l、arm_ra/rb → arm_r、legs_l/r → legs */
    fun skinshipCharacterZone(x: Float, y: Float): String? {
        // EX301：页面已经明确测出"这个点上没有角色像素" ⇒ 直接不算命中（不再靠包围盒兜底）
        if (skinHitAlpha in 0..SKIN_ALPHA_MIN) {
            if (skinZoneDbg++ < 12) AppLog.i("PMEmote",
                "skinship: zone 拒(alpha=" + skinHitAlpha + ") stage=" + x.toInt() + "," + y.toInt())
            return null
        }
        val zones = loadHitZones()
        val m = if (zones != null) stageToModel(x, y) else null
        if (zones != null && m != null) {
            for (name in hitZoneOrder) {
                val z = zones[name] ?: continue
                if (m[0] >= z[0] && m[0] <= z[2] && m[1] >= z[1] && m[1] <= z[3]) {
                    return when (name) {
                        "arm_la", "arm_lb" -> "arm_l"
                        "arm_ra", "arm_rb" -> "arm_r"
                        "legs_l", "legs_r" -> "legs"
                        else -> name
                    }
                }
            }
            // EX301：alpha 说"这里有角色像素"、8 个矩形却都没命中（姿势偏离静息姿态）⇒ 取**最近的区**，
            // 比旧行为（交给调用方 `?: "body"` 兜底）更接近 PC 的逐帧形状包含测试。
            // 18d-2a：alpha 不可用（-1，flatroom 跳过隐藏 WebView 探针）也走最近区（8 区矩形 + 最近区）；
            // alpha 未知时收紧到 40 模型 px（≈58 设备px）：只吸附姿势偏移的边缘，背景里点不触发（"点角色外不触发"）
            if (skinHitAlpha > SKIN_ALPHA_MIN || skinHitAlpha < 0) {
                val nz = nearestHitZone(m, if (skinHitAlpha < 0) 40f else 150f)
                if (nz != null) {
                    if (skinZoneDbg++ < 12) AppLog.i("PMEmote",
                        "skinship: zone 最近区 " + nz + " m=" + m[0].toInt() + "," + m[1].toInt())
                    return nz
                }
            }
            if (skinZoneDbg++ < 12) AppLog.i("PMEmote",
                "skinship: zone miss m=" + m[0].toInt() + "," + m[1].toInt() +
                " stage=" + x.toInt() + "," + y.toInt() + " alpha=" + skinHitAlpha)
            return null
        }
        // 兜底（页面还没报变换时）：旧的 5 段分带
        val r = skinshipCharRect() ?: return null
        val relX = (x - r[0]) / r[2]
        val relY = (y - r[1]) / r[3]
        if (relX < 0.10f || relX > 0.90f || relY < 0.03f || relY > 0.97f) return null
        return when {
            relY < 0.32f -> "head"
            relY < 0.55f -> when {
                relX < 0.36f -> "arm_l"
                relX > 0.64f -> "arm_r"
                else -> "body"
            }
            relY < 0.75f -> "body"
            else -> "legs"
        }
    }

    private var skinZoneDbg = 0
    /** EX301：`--ei memdbg 1` 时打印 MEMORY 滚动预填行的下标与命中数（最多 12 条） */
    @Volatile private var memDbg = false
    @Volatile private var memDbgLeft = 0
    fun setMemScrollDbg(b: Boolean) { memDbg = b; memDbgLeft = 12 }

    /**
     * EX301（A6-A）：本次按下点上的**角色像素 alpha**（0..255）。
     * · -1 = 还没测出来（刚按下、JS 回调没回来）· -2 = 越界 · 其它 = 页面 `gl.readPixels` 的实测值。
     * 画布就是整屏 ⇒ 原生直接把**设备像素**交给页面 `__native.hitAlpha(px,py)`，页面只取 1×1，
     * **不经舞台换算** —— 这样它和命中矩形的口径不会互相打架。
     * 作用：把"点在角色旁边的空隙上也触发反应"这种包围盒兜底掉。
     */
    @Volatile private var skinHitAlpha = -1
    fun setSkinshipHitAlpha(a: Int) { skinHitAlpha = a }
    /** alpha ≤ 该值视为"空隙"（预乘/抗锯齿把边缘压到个位数） */
    private val SKIN_ALPHA_MIN = 8

    /** 8 个命中矩形里离 (mx,my) 最近的那个；超过 maxDist 模型 px 认为"离人太远"⇒ null（默认 150） */
    private fun nearestHitZone(m: FloatArray, maxDist: Float = 150f): String? {
        val zones = loadHitZones() ?: return null
        var best: String? = null
        var bestD = Float.MAX_VALUE
        for (name in hitZoneOrder) {
            val z = zones[name] ?: continue
            val dx = when { m[0] < z[0] -> z[0] - m[0]; m[0] > z[2] -> m[0] - z[2]; else -> 0f }
            val dy = when { m[1] < z[1] -> z[1] - m[1]; m[1] > z[3] -> m[1] - z[3]; else -> 0f }
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = name }
        }
        val b = best ?: return null
        if (bestD > maxDist * maxDist) return null
        return when (b) {
            "arm_la", "arm_lb" -> "arm_l"
            "arm_ra", "arm_rb" -> "arm_r"
            "legs_l", "legs_r" -> "legs"
            else -> b
        }
    }

    fun skinshipCharacterHit(x: Float, y: Float): Boolean {
        // EX301：有了 alpha 探针就不再靠"包围盒 10%..90%"近似 —— 空隙里不触发反应
        if (skinHitAlpha in 0..SKIN_ALPHA_MIN) return false
        val r = skinshipCharRect() ?: return false
        // 只认人所在的中段（避免点到头顶长发/背景边缘）
        // 画布含长发，实际身体只占中间一段；给宽一点，别让人点空
        val l = r[0] + r[2] * 0.10f
        val rr = r[0] + r[2] * 0.90f
        val tp = r[1] + r[3] * 0.03f
        val bt = r[1] + r[3] * 0.97f
        return x in l..rr && y in tp..bt
    }

    /** PC skinship_param：ZoomDef[0]=0.70、StartOffsetY[0]=224，再乘投影 544/1280 */
    // ===== A 方案：几何帧的 GL 绘制（分辨率无关，后续做帧间插值） =====
    @Volatile private var skinGeoPending: List<EmoteGeometry.Frame>? = null
    @Volatile private var skinGeoPendingTex: Array<String>? = null
    private var skinGeoFrames: List<EmoteGeometry.Frame>? = null
    private var skinGeoProgram = 0
    private var skinGeoAPos = 0
    private var skinGeoAUv = 0
    private var skinGeoAColor = 0
    private var skinGeoStage = 0
    private var skinGeoTex = 0
    private var skinGeoUseMask = 0
    private var skinGeoMask = 0
    private var skinGeoBuf = FloatArray(0)
    private var skinGeoDirect: java.nio.FloatBuffer? = null
    private var skinGeoBufB = FloatArray(0)
    private val skinGeoTextures = IntArray(4)
    private var skinGeoTexturesReady = false
    private var skinGeoStartMs = 0L
    /** 每帧几何对应多少毫秒。导出步长 = 1 tick = 1/60 s，播放必须用同一个值，否则就是慢动作。 */
    private var skinGeoMsPerFrame = 1000f / 60f
    /** 反应几何是按 8.13 tick/帧导出的 */
    private var skinGeoReactMsPerFrame = 8.13f * (1000f / 60f)
    @Volatile private var skinGeoReactPending: List<EmoteGeometry.Frame>? = null
    @Volatile private var skinGeoReactHeadPending: List<EmoteGeometry.Frame>? = null
    private var skinGeoReact: List<EmoteGeometry.Frame>? = null
    private var skinGeoReactHead: List<EmoteGeometry.Frame>? = null
    private var skinGeoReactStart = 0L
    private var skinGeoReactName = ""
    private var lastGeoLog = 0L
    private var maskDumped = false
    private var skinGeoDir: java.io.File? = null
    private val skinGeoFbo = IntArray(8)
    private val skinGeoFboTex = IntArray(8)
    private var skinGeoWhite = 0

    /** 由 MainActivity 传入已解析的几何帧 + 三张图集路径（body/head/diff），GL 线程里上传。 */
    /** 触摸反应那几套几何（和 PNG 反应帧并存，几何优先）。 */
    fun setSkinshipGeometryReact(which: String, frames: List<EmoteGeometry.Frame>) {
        if (which == "react_head") skinGeoReactHeadPending = frames else skinGeoReactPending = frames
    }

    /** 导出步长 = step tick/帧，播放必须用同一间隔，否则就是快放/慢放。 */
    fun setSkinshipMsPerFrame(ms: Float) {
        if (ms > 1f) skinGeoMsPerFrame = ms
    }

    // ===== 待机姿势轮换（PC: pollingStandby，每 300/420/540 帧换一个待機ポーズ，且不重复上一个）=====
    private var skinGeoPoseSets: List<List<EmoteGeometry.Frame>>? = null
    private var skinGeoPoseIdx = -1
    private var skinGeoPoseNextAt = 0L

    fun setSkinshipPoseSets(sets: List<List<EmoteGeometry.Frame>>, texPaths: Array<String>, msPerFrame: Float) {
        val good = sets.filter { it.isNotEmpty() }
        skinGeoPoseSets = good
        skinGeoPendingTex = texPaths
        skinGeoDir = texPaths.firstOrNull()?.let { java.io.File(it).parentFile }
        if (msPerFrame > 1f) skinGeoMsPerFrame = msPerFrame
        if (good.isEmpty()) return
        skinGeoPoseIdx = 0
        skinGeoPending = good[0]
        skinGeoPoseNextAt = android.os.SystemClock.uptimeMillis() + 6000L
    }

    /** 到点就换下一个待机姿势（随机 5~9 s，尽量不连续重复）。 */
    private fun skinGeoPoseTick(now: Long) {
        val sets = skinGeoPoseSets ?: return
        if (sets.size < 2 || now < skinGeoPoseNextAt) return
        var next = skinGeoPoseIdx
        repeat(4) {
            val cand = (Math.random() * sets.size).toInt().coerceIn(0, sets.size - 1)
            if (cand != skinGeoPoseIdx) next = cand
        }
        if (next == skinGeoPoseIdx) next = (skinGeoPoseIdx + 1) % sets.size
        skinGeoPoseIdx = next
        skinGeoPending = sets[next]
        skinGeoPoseNextAt = now + 5000L + (Math.random() * 4000L).toLong()
        AppLog.i("PMEmote", "pose switch -> " + next + " of " + sets.size)
    }

    fun setSkinshipGeometry(frames: List<EmoteGeometry.Frame>, texPaths: Array<String>) {
        skinGeoDir = texPaths.firstOrNull()?.let { java.io.File(it).parentFile }
        // 触摸命中区依赖 skinMeta（以前只有 PNG 路径会写它）；几何路径也要补上，
        // 否则 skinshipCharRect() 返回 null，点角色没反应。
        val u = frames.firstOrNull()?.union
        if (u != null && u.size >= 4) {
            skinMeta["idle"] = floatArrayOf(u[0], u[1], u[2] - u[0], u[3] - u[1])
        }
        skinGeoPending = frames
        skinGeoPendingTex = texPaths
    }

    private fun ensureGeoProgram() {
        if (skinGeoProgram != 0) return
        val vs = """
            attribute vec2 aPos;
            attribute vec2 aUV;
            attribute vec4 aColor;
            uniform vec2 uStage;
            varying vec2 vUV;
            varying vec4 vColor;
            varying vec2 vStage;
            void main(){
                vec2 c = (aPos / uStage) * 2.0 - 1.0;
                gl_Position = vec4(c.x, -c.y, 0.0, 1.0);
                vUV = aUV;
                vColor = aColor;
                vStage = aPos / uStage;
            }
        """.trimIndent()
        val fs = """
            precision mediump float;
            varying vec2 vUV;
            varying vec4 vColor;
            varying vec2 vStage;
            uniform sampler2D uTex;
            uniform sampler2D uMask;
            uniform float uUseMask;
            void main(){
                vec4 t = texture2D(uTex, vUV);
                float a = t.a * vColor.a;
                if (uUseMask > 0.5) {
                    // 遮罩是按舞台像素画的覆盖率：只在被遮罩覆盖的地方显示
                    a *= texture2D(uMask, vStage).a;
                }
                gl_FragColor = vec4(t.rgb * vColor.rgb, a);
            }
        """.trimIndent()
        val p = GLES20.glCreateProgram()
        val v = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER)
        GLES20.glShaderSource(v, vs); GLES20.glCompileShader(v)
        GLES20.glAttachShader(p, v)
        val f = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER)
        GLES20.glShaderSource(f, fs); GLES20.glCompileShader(f)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] != GLES20.GL_TRUE) {
            AppLog.e("PMEmote", "geometry program link failed: " + GLES20.glGetProgramInfoLog(p))
            GLES20.glDeleteProgram(p)
            return
        }
        skinGeoProgram = p
        skinGeoAPos = GLES20.glGetAttribLocation(p, "aPos")
        skinGeoAUv = GLES20.glGetAttribLocation(p, "aUV")
        skinGeoAColor = GLES20.glGetAttribLocation(p, "aColor")
        skinGeoStage = GLES20.glGetUniformLocation(p, "uStage")
        skinGeoTex = GLES20.glGetUniformLocation(p, "uTex")
        skinGeoUseMask = GLES20.glGetUniformLocation(p, "uUseMask")
        skinGeoMask = GLES20.glGetUniformLocation(p, "uMask")
    }

    private fun ensureGeoTextures(paths: Array<String>) {
        if (skinGeoTexturesReady) return
        for (i in 0 until minOf(3, paths.size)) {
            val bmp = android.graphics.BitmapFactory.decodeFile(paths[i]) ?: continue
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            skinGeoTextures[i] = id[0]
        }
        skinGeoTexturesReady = true
        AppLog.i("PMEmote", "geometry textures: " + skinGeoTextures.joinToString(","))
    }

    /** 遮罩用的离屏缓冲（舞台尺寸，按 owner 分槽）：把 mask 批次画成白色覆盖率，再在着色器里乘 alpha。 */
    private fun ensureGeoMaskSlot(slot: Int) {
        if (skinGeoFbo[slot] != 0) return
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 960, 544, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val fb = IntArray(1)
        GLES20.glGenFramebuffers(1, fb, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, tex[0], 0,
        )
        val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            AppLog.e("PMEmote", "geometry mask FBO incomplete: " + st)
            return
        }
        skinGeoFboTex[slot] = tex[0]
        skinGeoFbo[slot] = fb[0]
        if (skinGeoWhite == 0) {
            val w = IntArray(1)
            GLES20.glGenTextures(1, w, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, w[0])
            val px = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
            px.put(255.toByte()); px.put(255.toByte()); px.put(255.toByte()); px.put(255.toByte()); px.position(0)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px,
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            skinGeoWhite = w[0]
        }
    }

    /** 诊断：把遮罩 FBO 的内容读回 PNG（RGBA→ARGB），写到 filesDir/mask_dump_<slot>.png。 */
    private fun dumpMaskFbo(slot: Int) {
        try {
            val w = 960
            val h = 544
            val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4).order(java.nio.ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            val px = IntArray(w * h)
            buf.position(0)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val r = buf.get().toInt() and 0xFF
                    val g = buf.get().toInt() and 0xFF
                    val b = buf.get().toInt() and 0xFF
                    val a = buf.get().toInt() and 0xFF
                    // GL 的行是从下往上，写入时翻转
                    px[(h - 1 - y) * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val dir = skinGeoDir ?: return
            val out = java.io.File(dir, "mask_dump_" + slot + ".png")
            java.io.FileOutputStream(out).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            AppLog.i("PMEmote", "mask dump saved: " + out.absolutePath)
        } catch (e: Throwable) {
            AppLog.e("PMEmote", "mask dump failed", e)
        }
    }

    /** 把一个批次（模型坐标）画出去；maskTex=0 表示不裁。 */
    private fun drawGeoBatch(
        b: EmoteGeometry.Batch,
        buf: FloatArray,
        cx: Float, cy: Float, zoom: Float,
        tex: Int,
        maskTex: Int,
    ) {
        val n = EmoteGeometry.toStage(b, cx, cy, zoom, buf)
        uploadAndDraw(n, buf, tex, maskTex)
    }

    /** 把 buf 前 n 个 float（x,y,u,v,r,g,b,a）上传并画出去。 */
    private fun uploadAndDraw(n: Int, buf: FloatArray, tex: Int, maskTex: Int) {
        var dir = skinGeoDirect
        if (dir == null || dir.capacity() < n) {
            dir = java.nio.ByteBuffer.allocateDirect(n * 4)
                .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
            skinGeoDirect = dir
        }
        dir.clear()
        dir.put(buf, 0, n)
        dir.position(0)
        dir.limit(n)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (maskTex != 0) maskTex else skinGeoWhite)
        GLES20.glUniform1f(skinGeoUseMask, if (maskTex != 0) 1f else 0f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glVertexAttribPointer(skinGeoAPos, 2, GLES20.GL_FLOAT, false, 32, dir)
        GLES20.glEnableVertexAttribArray(skinGeoAPos)
        dir.position(2)
        GLES20.glVertexAttribPointer(skinGeoAUv, 2, GLES20.GL_FLOAT, false, 32, dir)
        GLES20.glEnableVertexAttribArray(skinGeoAUv)
        dir.position(4)
        GLES20.glVertexAttribPointer(skinGeoAColor, 4, GLES20.GL_FLOAT, false, 32, dir)
        GLES20.glEnableVertexAttribArray(skinGeoAColor)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, n / 8)
    }

    private fun drawSkinshipGeometry() {
        skinGeoPoseTick(android.os.SystemClock.uptimeMillis())
        val pending = skinGeoPending
        if (pending != null) {
            skinGeoFrames = pending
            skinGeoPending = null
            skinGeoStartMs = android.os.SystemClock.uptimeMillis()
        }
        skinGeoReactPending?.let { skinGeoReact = it; skinGeoReactPending = null }
        skinGeoReactHeadPending?.let { skinGeoReactHead = it; skinGeoReactHeadPending = null }
        val idleFrames = skinGeoFrames ?: return
        // 反应播放中：优先用几何反应帧（同一个 GL 管线，也能吃到摆动）
        val reactDurMs = (6 * skinGeoReactMsPerFrame).toLong()
        val reactActive = skinGeoReactStart > 0L &&
            android.os.SystemClock.uptimeMillis() - skinGeoReactStart < reactDurMs
        val reactFrames = if (skinGeoReactName == "react_head") skinGeoReactHead else skinGeoReact
        val frames = if (reactActive && reactFrames != null && reactFrames.isNotEmpty()) reactFrames else idleFrames
        val paths = skinGeoPendingTex
        if (paths != null) { ensureGeoTextures(paths); skinGeoPendingTex = null }
        if (!skinGeoTexturesReady) return
        ensureGeoProgram()
        if (skinGeoProgram == 0) return
        val zoom = SKIN_CHAR_ZOOM
        val cx = skinCharCx()
        val cy = SKIN_CHAR_CY

        // 播放：按时间取相邻两帧做**顶点插值**，于是 10 份几何可以播成连续动作。
        val n = frames.size
        val now = android.os.SystemClock.uptimeMillis()
        // 反应从自己的起点算相位（以前用 idle 的起点，反应会从任意相位切入）
        val tms = if (reactActive) (now - skinGeoReactStart).toFloat() else (now - skinGeoStartMs).toFloat()
        val msPer = if (reactActive) skinGeoReactMsPerFrame else skinGeoMsPerFrame
        val fpos = (tms / msPer) % n
        val i0 = fpos.toInt().coerceIn(0, n - 1)
        val i1 = (i0 + 1) % n
        val frac = fpos - i0
        val frame = frames[i0]
        val nextFrame = frames[i1]
        if (now - lastGeoLog > 1000) {
            lastGeoLog = now
            AppLog.i("PMEmote", "geo play t=" + tms + " fpos=" + fpos + " i0=" + i0 + " frac=" + frac)
        }
        // 注意：遮罩批次也要走同一个 scratch，所以取「绘制 + 遮罩」两者的最大值
        val maxFloats = (frame.drawBatches + frame.maskBatches).maxOfOrNull { it.triCount * 24 } ?: 0
        if (skinGeoBuf.size < maxFloats) skinGeoBuf = FloatArray(maxFloats)
        if (skinGeoBufB.size < maxFloats) skinGeoBufB = FloatArray(maxFloats)

        GLES20.glUseProgram(skinGeoProgram)
        GLES20.glEnable(GLES20.GL_BLEND)
        // 试 premultiplied 混合：图集可能是预乘的，用 SRC_ALPHA 会压暗
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUniform2f(skinGeoStage, 960f, 544f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform1i(skinGeoTex, 0)

        ensureGeoMaskSlot(0)
        // 每个遮罩 owner 先渲一张覆盖率贴图（舞台尺寸 FBO），后面按 owner 取用。
        val owners = frame.drawBatches.filter { it.maskOwner >= 0 }.map { it.maskOwner }.distinct().take(skinGeoFbo.size)
        if (owners.isNotEmpty()) {
            for ((slot, owner) in owners.withIndex()) {
                ensureGeoMaskSlot(slot)
                val fb = skinGeoFbo[slot]
                if (fb == 0) continue
                // 关键：FBO 是 960×544，但 GL 的 viewport 还是屏幕尺寸（2000×1200 之类），
                // 不切 viewport 就画到 FBO 外面去了 —— 之前 dump 出来全空就是这个原因。
                val vp = IntArray(4)
                GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
                GLES20.glViewport(0, 0, 960, 544)
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                for (mb in frame.maskBatches) {
                    if (mb.maskOwner != owner) continue
                    // 关键：遮罩填充必须是**不透明白**（CPU 侧就是 1×1 白图 + opacity=1）。
                    // 直接把批次顶点色覆盖成 1,1,1,1，否则数据里的 alpha 会让覆盖率不满。
                    val nMask = EmoteGeometry.toStage(mb, cx, cy, zoom, skinGeoBuf)
                    for (k in 0 until nMask step 8) {
                        skinGeoBuf[k + 4] = 1f
                        skinGeoBuf[k + 5] = 1f
                        skinGeoBuf[k + 6] = 1f
                        skinGeoBuf[k + 7] = 1f
                    }
                    uploadAndDraw(nMask, skinGeoBuf, skinGeoWhite, 0)
                }
                if (!maskDumped && slot == 0) {
                    maskDumped = true
                    dumpMaskFbo(slot)
                }
                // EX326：回到**本帧的场景 framebuffer**（FBO 模式是离屏那个，不能硬绑 0）
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sceneFbId)
                GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
            }
        }
        val ownerSlot = HashMap<Int, Int>()
        for ((slot, owner) in owners.withIndex()) ownerSlot[owner] = slot

        GLES20.glUniform1i(skinGeoMask, 1)
        for ((bi, b) in frame.drawBatches.withIndex()) {
            val texIdx = b.part
            if (texIdx < 0 || texIdx > 2) continue
            val tex = skinGeoTextures[texIdx]
            if (tex == 0) continue
            val n = EmoteGeometry.toStage(b, cx, cy, zoom, skinGeoBuf)
            val nb = nextFrame.drawBatches.getOrNull(bi)
            if (nb != null && nb.triCount == b.triCount && frac > 0.001f) {
                val n2 = EmoteGeometry.toStage(nb, cx, cy, zoom, skinGeoBufB)
                if (n2 == n) {
                    for (k in 0 until n step 8) {
                        for (d in 0 until 8) {
                            skinGeoBuf[k + d] += (skinGeoBufB[k + d] - skinGeoBuf[k + d]) * frac
                        }
                    }
                }
            }
            // ⚠ 遮罩 FBO 这版实测会画出深色斑块（m5 截图），先关掉；
            // 机制（每 owner 渲覆盖率 → 着色器乘 alpha）保留，等定位到「为什么斑块更明显」再开。
            // 「活人感」：模型自带的待机几乎不动（实测 62 批次只 1 个位移 >0.5px），
            // 这里按部件加一层很轻的呼吸/摆动（舞台像素），让 60fps 下有生命感。
            // 触摸瞬间给一个「抖一下」：反应期间摆动幅度放大，随 540 ms 线性衰减
            var reactBoost = 1f
            if (reactActive && skinGeoReactStart > 0L) {
                val dt = (android.os.SystemClock.uptimeMillis() - skinGeoReactStart).toFloat()
                val k = (1f - dt / 540f).coerceIn(0f, 1f)
                reactBoost = 1f + 2.2f * k
            }
            val phase = tms / 1000f
            // 呼吸：主频 + 一个弱二次谐波，避免纯正弦的机械感
            val bob = Math.sin((phase * 1.45f).toDouble()).toFloat() +
                0.22f * Math.sin((phase * 2.9f + 0.7f).toDouble()).toFloat()
            // 摆动：低频慢摆
            val sway = Math.sin((phase * 0.9f).toDouble()).toFloat() +
                0.3f * Math.sin((phase * 0.37f + 1.2f).toDouble()).toFloat()
            // 惯性：头部比身体**滞后 130 ms**（PC 的 physics 就是这个感觉）
            val lag = 0.13f
            val bobHead = Math.sin(((phase - lag) * 1.45f).toDouble()).toFloat() +
                0.22f * Math.sin(((phase - lag) * 2.9f + 0.7f).toDouble()).toFloat()
            val swayHead = Math.sin(((phase - lag) * 0.9f).toDouble()).toFloat() +
                0.3f * Math.sin(((phase - lag) * 0.37f + 1.2f).toDouble()).toFloat()
            val bodyDy = bob * 0.30f * reactBoost
            val headDy = bobHead * 0.60f * reactBoost
            val headDx = swayHead * 0.40f * reactBoost
            val dyAdd = when (texIdx) { 0 -> bodyDy; 1 -> headDy; else -> headDy }
            val dxAdd = if (texIdx == 0) sway * 0.25f else headDx
            // 头部再叠一点**微旋转**（绕脖子），比纯平移更像活人
            val tilt = if (texIdx == 0) 0f else swayHead * 0.004f * reactBoost   // ≈0.23°（真形变已承担大部分）
            if (dxAdd != 0f || dyAdd != 0f || tilt != 0f) {
                val px = 484f
                val py = 232f   // 脖子位置（舞台坐标）
                val ca = Math.cos(tilt.toDouble()).toFloat()
                val sa = Math.sin(tilt.toDouble()).toFloat()
                for (k in 0 until n step 8) {
                    skinGeoBuf[k] += dxAdd
                    skinGeoBuf[k + 1] += dyAdd
                    if (tilt != 0f) {
                        val dx0 = skinGeoBuf[k] - px
                        val dy0 = skinGeoBuf[k + 1] - py
                        skinGeoBuf[k] = px + dx0 * ca - dy0 * sa
                        skinGeoBuf[k + 1] = py + dx0 * sa + dy0 * ca
                    }
                }
            }
            // 被遮罩的批次（脸上那 3 层阴影/腮红）现在还画不对：mask 覆盖率是一个错位的方块，
            // 画上去就变成"嘴上盖了块布"。在 mask 几何对齐之前**直接跳过**，
            // 代价是少一层软阴影，但不会再出现遮挡嘴部的色块。
            if (b.maskOwner >= 0) continue
            val slot = ownerSlot[b.maskOwner]
            val maskTex = if (slot != null) skinGeoFboTex[slot] else 0
            uploadAndDraw(n, skinGeoBuf, tex, maskTex)
        }
    }
    private fun drawSkinshipCharacter() {
        if (skinIdle.isEmpty()) return
        // 与 skinshipCharRect() 用同一组常数（cx 来自 PC 的 x=0 语义 + 换装平移）
        val zoom = SKIN_CHAR_ZOOM
        val cx = skinCharCx()
        val cy = SKIN_CHAR_CY
        val now = android.os.SystemClock.uptimeMillis()
        val reactElapsed = if (skinReactStartMs > 0L) now - skinReactStartMs else Long.MAX_VALUE
        val activeSet = if (skinReactStartMs > 0L) skinReactActive else skinIdle
        val activeName = if (skinReactStartMs > 0L) skinReactActiveName else "idle"
        val reactMs = skinFrameMs * activeSet.size
        val useReact = activeSet !== skinIdle && activeSet.isNotEmpty() && reactElapsed < reactMs
        if (!useReact && skinReactStartMs > 0L && reactElapsed >= reactMs) skinReactStartMs = 0L
        val tex = if (useReact) activeSet[((reactElapsed / skinFrameMs) % activeSet.size).toInt()]
                  else if (skinIdle.size <= 1) skinIdle[0]
                  else skinIdle[(((now - skinAnimStartMs) / skinFrameMs) % skinIdle.size).toInt()]
        val meta = metaOf(if (useReact) activeName else "idle") ?: metaOf("idle") ?: return
        val mw = meta[2]
        val mh = meta[3]
        drawQuad(
            tex, mw, mh,
            0f, 0f, mw, mh,
            cx + meta[0] * zoom, cy + meta[1] * zoom,
            mw * zoom, mh * zoom,
            1f, 1f, 1f, 1f
        )
    }

    /**
     * 换装面板选中格：PC 用的是 cursor/normal 里那 7 个 62×65 的红色虚线框精灵（0051..0057），
     * 按帧轮播 = “蚂蚁线”动画。之前我们把这些层过滤掉了，才以为是自绘。
     */
    /**
     * 说话气泡（PC SkinshipFunction）：motFuki = MotionPicture(chara="fukidashi")，
     * setCoord(fukiPos = (-76,128))、setOpacity(207)；状态 show(17 帧) → normal → hide(13 帧)，
     * 文字由 ExConsole(24pt, color 0xFF9B9BF0) 按气泡内矩形逐字输出。
     */
    /** EX186（③）：气泡的 Canvas 版 —— 壳用 pm_skinship/fukidashi（0017，407×115），文字照 PC 参数排版 */
    /**
     * EX252：拖动拖尾。数据 `pm_skinship/swipe_effect`：
     * レイヤ2 = ring_2（icon 0081，23 帧，zx 0.35→0.8，随机 z 0.3..0.8，速度 1.5，60/f=40 ⇒ 每 1.5 帧一颗）；
     * レイヤ4 = ring_flash_base（icon 0086，26 帧，zx 0.75→0.45，z 0.9..1）。
     * 页面 rAF 在触摸期间被暂停 ⇒ 这里画在 overlay，按年龄求值。
     */
    private var dragFxDrawDbg = 0
    private fun drawDragFxCanvas(c: Canvas) {
        if (dragFxList.isEmpty()) return
        val d = motion("pm_skinship") ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return

        val now = android.os.SystemClock.uptimeMillis()
        val it = dragFxList.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val f = (now - p.t0) / 16.7f
            if (f >= p.lifeF) { it.remove(); continue }
            val icon = d.icon("tex#001", if (p.kind == 0) "0081" else "0086")
            if (icon == null) continue
            val u = f / p.lifeF
            val k = if (p.kind == 0) 0.35f + 0.45f * u else 0.75f - 0.30f * u
            val w = 87f * k * p.sc * 1.25f
            val h = 86f * k * p.sc * 1.25f
            if (w < 0.6f) continue
            val a = if (p.kind == 0)
                (if (f < 4f) (f / 4f) * 0.8f else 0.8f * (1f - (f - 4f) / (p.lifeF - 4f)).coerceAtLeast(0f))
            else 0.6f * (1f - u)
            if (a <= 0.004f) continue
            val x = p.x + p.vx * f
            val y = p.y + p.vy * f
            val sl = icon.left.toInt().coerceIn(0, bmp.width - 1)
            val st = icon.top.toInt().coerceIn(0, bmp.height - 1)
            val sr = (icon.left + icon.w).toInt().coerceIn(sl + 1, bmp.width)
            val sb = (icon.top + icon.h).toInt().coerceIn(st + 1, bmp.height)
            canvasPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
            canvasPaint.xfermode = null
            canvasPaint.colorFilter = null
            canvasPaint.isFilterBitmap = true
            c.drawBitmap(bmp, Rect(sl, st, sr, sb), RectF(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f), canvasPaint)
        }
        // 还有存活的粒子就让 overlay 继续重绘
        if (dragFxList.isNotEmpty()) uiInvalidate?.invoke()
    }

    // EX672：PC 交错点阵参数（Lead 从 PC 截图量化；截图气泡宽 ~1070px / 407 stage ≈2.63×：x 屏幕 ~21→stage 8；y 屏幕 ~11→stage 4；
    // 相邻行错开半格=4；点屏幕直径 ~4–5→stage 1.5–2→半径 1.0；干净区点中心比底色暗 ~8–10 灰阶 → 黑 alpha≈0.045=11/255 叠在 207 壳上）。
    private val FUKI_STAGGER_DX = 8
    private val FUKI_STAGGER_DY = 4
    private val FUKI_STAGGER_HALF = 4
    private val FUKI_STAGGER_Y0 = 4
    private val FUKI_STAGGER_R = 1.0f
    private val FUKI_STAGGER_ALPHA = 11f / 255f   // ≈0.0431（比 207 壳暗 ~9 灰阶）

    /**
     * EX672：生成/缓存 **407×115 RGBA 交错点阵叠加图**（只含点；黑、alpha = dotAlpha * 圆覆盖 * 0017 alpha 遮罩 → 只在壳内）。
     * 坐标相对气泡壳左上：行 y=4+4r；偶行 x=8c、奇行 x=4+8c（交错半格）；半径 1.0 stage px（抗锯齿圆点）。
     * 画法见 drawFukiShellCanvas：原 0017 壳（207/255）之后、文字之前，用壳同变换叠加（overlay alpha 乘 p.opa，不乘 207）。
     * 仅 Canvas overlay 路径；GL 回退 uioverlay 0 = 原 0017 无点（记录）。
     */
    private fun fukiStaggerShell(pkg: String, tex: String, icon: String): Bitmap? {
        val key = pkg + "/" + tex + "/" + icon + "@stagger"
        if (fukiBakeCache.containsKey(key)) return fukiBakeCache[key]
        var out: Bitmap? = null
        try {
            val doc = motion(pkg)
            val ic = doc?.icon(tex, icon)
            val bmp = motionPageBitmap(pkg, tex)
            if (ic != null && bmp != null) {
                val w = ic.w.toInt(); val h = ic.h.toInt()
                val L = ic.left.toInt().coerceIn(0, bmp.width - 1)
                val T = ic.top.toInt().coerceIn(0, bmp.height - 1)
                if (w >= 64 && h >= 32 && L + w <= bmp.width && T + h <= bmp.height) {
                    val t0 = android.os.SystemClock.uptimeMillis()
                    val src = IntArray(w * h)
                    bmp.getPixels(src, 0, w, L, T, w, h)
                    val dst = IntArray(w * h)   // ARGB_8888 透明底；点 = 纯黑 + alpha（SRC_OVER 叠在壳上=暗化）
                    var dots = 0; var colsMax = 0; var rows = 0
                    val r = FUKI_STAGGER_R
                    var row = 0
                    var y = FUKI_STAGGER_Y0
                    while (y < h) {
                        var colCount = 0
                        var x = (row % 2) * FUKI_STAGGER_HALF
                        while (x < w) {
                            var hit = false
                            val y0 = (y - 2).coerceAtLeast(0); val y1 = (y + 2).coerceAtMost(h - 1)
                            val x0 = (x - 2).coerceAtLeast(0); val x1 = (x + 2).coerceAtMost(w - 1)
                            for (py in y0..y1) for (px in x0..x1) {
                                val ddx = px + 0.5f - x; val ddy = py + 0.5f - y
                                val dist = kotlin.math.sqrt(ddx * ddx + ddy * ddy)
                                val cov = (r + 0.5f - dist).coerceIn(0f, 1f)   // 半径 1.0 + 0.5 抗锯齿过渡
                                if (cov <= 0.01f) continue
                                val a0 = (src[py * w + px] ushr 24) and 255
                                if (a0 == 0) continue
                                val a = (FUKI_STAGGER_ALPHA * cov * (a0 / 255f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                                if (a <= 0) continue
                                val idx = py * w + px
                                if (a > ((dst[idx] ushr 24) and 255)) dst[idx] = (a shl 24)   // 黑 (0,0,0)
                                hit = true
                            }
                            if (hit) dots++
                            colCount++
                            x += FUKI_STAGGER_DX
                        }
                        if (colCount > colsMax) colsMax = colCount
                        rows++
                        row++
                        y += FUKI_STAGGER_DY
                    }
                    out = Bitmap.createBitmap(dst, w, h, Bitmap.Config.ARGB_8888)
                    var pxN = 0; var aSum = 0; var aMax = 0
                    for (c in dst) { val a = (c ushr 24) and 255; if (a > 0) { pxN++; aSum += a; if (a > aMax) aMax = a } }
                    AppLog.i("PMEmote", "fukistagger: " + key + " " + w + "x" + h + " dx=" + FUKI_STAGGER_DX + " dy=" + FUKI_STAGGER_DY + " stagger=" + FUKI_STAGGER_HALF + " r=" + FUKI_STAGGER_R + " y0=" + FUKI_STAGGER_Y0 + " alpha=" + String.format(java.util.Locale.US, "%.4f", FUKI_STAGGER_ALPHA) + "(" + (FUKI_STAGGER_ALPHA * 255f).toInt() + "/255) dots=" + dots + " cols=" + colsMax + " rows=" + rows + " px=" + pxN + " avgA=" + (if (pxN > 0) aSum / pxN else 0) + " maxA=" + aMax + " bakeMs=" + (android.os.SystemClock.uptimeMillis() - t0) + " (原0017+PC交错点阵叠加; EX672)")
                }
            }
        } catch (t: Throwable) { AppLog.w("PMEmote", "fukistagger err " + t.message) }
        fukiBakeCache[key] = out
        return out
    }

    /**
     * EX668 ④（用户：不要局部色块，直接把对话框图片整图放上来）：
     * 把 fukidashi 0017（407×115 RGBA）**整图**烘焙成一张带均匀点阵的 Bitmap：保留灰白渐变/阴影/边缘/透明，
     * 只把 0017 自身点阵（局部高通 min(dH,dV)±2 + 局部范围过滤避开描边/指针/圆角）按统一强度烘进像素
     * （原 1–2 级 → 约 12–20 级暗化，gain=9 / cap=22）。drawFukiShellCanvas 用它**替代原 0017 作为壳**（不经原图）。
     * --ei fukidots 0/1/2（0=原 0017 默认；1=整图烘焙 1x 调试；2=整图烘焙 2x 调试）；仅 Canvas overlay 路径（GL 回退 uioverlay 0 用原 0017，与默认一致）。
     * 文字仍原 0.61/0.61/0.94 浅紫、不参与烘焙。
     */
    private fun fukiBakedShell(pkg: String, tex: String, icon: String): Bitmap? {
        val key = pkg + "/" + tex + "/" + icon + (if (fukiBake2x) "@2x" else "@1x")
        if (fukiBakeCache.containsKey(key)) return fukiBakeCache[key]
        var out: Bitmap? = null
        try {
            val doc = motion(pkg)
            val ic = doc?.icon(tex, icon)
            val bmp = motionPageBitmap(pkg, tex)
            if (ic != null && bmp != null) {
                val w = ic.w.toInt(); val h = ic.h.toInt()
                val L = ic.left.toInt().coerceIn(0, bmp.width - 1)
                val T = ic.top.toInt().coerceIn(0, bmp.height - 1)
                if (w >= 64 && h >= 32 && L + w <= bmp.width && T + h <= bmp.height) {
                    val t0 = android.os.SystemClock.uptimeMillis()
                    val src = IntArray(w * h)
                    bmp.getPixels(src, 0, w, L, T, w, h)
                    fun alphaAt(x: Int, y: Int): Int = (src[y * w + x] ushr 24) and 255
                    fun lumAt(x: Int, y: Int): Float {
                        val c = src[y * w + x]
                        val a = (c ushr 24) and 255
                        if (a == 0) return 0f
                        return (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) * (a / 255f)
                    }
                    val dst = src.copyOf()
                    var dots = 0; var darkSum = 0; var maxDark = 0
                    // 整图遍历（不只下半/壳内区）；以 alpha 内区 + 局部范围过滤代替硬编码区域，避免把描边/指针/圆角当点
                    for (y in 4 until h - 4) for (x in 4 until w - 4) {
                        if (alphaAt(x, y) < 200) continue
                        if (alphaAt(x - 4, y) < 150 || alphaAt(x + 4, y) < 150 || alphaAt(x, y - 4) < 150 || alphaAt(x, y + 4) < 150) continue
                        val l = lumAt(x, y)
                        if (l < 40f) continue
                        var mn = l; var mx = l
                        for (dy in -2..2) for (dx in -2..2) {
                            val q = lumAt(x + dx, y + dy)
                            if (q < mn) mn = q
                            if (q > mx) mx = q
                        }
                        if (mx - mn > 36f) continue   // 边缘/文字/强渐变 → 不是点
                        val dH = (lumAt(x - 2, y) + lumAt(x + 2, y)) * 0.5f - l
                        val dV = (lumAt(x, y - 2) + lumAt(x, y + 2)) * 0.5f - l
                        val d = minOf(dH, dV)
                        if (d > 0.6f) {
                            val delta = (d * 9f).coerceAtMost(22f)   // 统一强度：原 1–2 级 → ~9–18 级（上限 22）
                            val c = dst[y * w + x]
                            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                            val nr = (r - delta).toInt().coerceAtLeast(0)
                            val ng = (g - delta).toInt().coerceAtLeast(0)
                            val nb = (b - delta).toInt().coerceAtLeast(0)
                            dst[y * w + x] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                            dots++; darkSum += delta.toInt(); if (delta.toInt() > maxDark) maxDark = delta.toInt()
                        }
                    }
                    var baked = Bitmap.createBitmap(dst, w, h, Bitmap.Config.ARGB_8888)
                    if (fukiBake2x) {
                        // 2x 双线性升采样后再画（平板 2.08× 放大时点更清晰；点强度不变）
                        baked = Bitmap.createScaledBitmap(baked, w * 2, h * 2, true)
                    }
                    out = baked
                    AppLog.i("PMEmote", "fukibake: " + key + " src=" + w + "x" + h + " out=" + baked.width + "x" + baked.height + " dotsPx=" + dots + " avgDarken=" + (if (dots > 0) darkSum / dots else 0) + " maxDarken=" + maxDark + " bakeMs=" + (android.os.SystemClock.uptimeMillis() - t0) + " (整图点阵烘焙 0017; " + (if (fukiBake2x) "2x" else "1x") + ")")
                }
            }
        } catch (t: Throwable) { AppLog.w("PMEmote", "fukibake err " + t.message) }
        fukiBakeCache[key] = out
        return out
    }

    /** 按 part 变换（clip/rotate/flip/rect/scale）画一张壳位图（407×115 烘焙图或交错点阵叠加图）；alpha01=最终 alpha（0..1） */
    private fun drawFukiShellBitmap(c: Canvas, icW: Float, icH: Float, icOx: Float, icOy: Float, p: MotionDoc.Part, bmp: Bitmap, alpha01: Float) {
        if (alpha01 <= 0.004f) return
        val save = c.save()
        val clip = p.clip
        if (clip != null) {
            val cw = clip[2]; val ch = clip[3]
            if (cw > 0.5f && ch > 0.5f) c.clipRect(clip[0], clip[1], clip[0] + cw, clip[1] + ch)
        }
        if (p.angle != 0f) c.rotate(p.angle, p.cx, p.cy)
        val w = icW * p.sx; val h = icH * p.sy
        val iox = icOx + (if (p.hasOxy) p.ox else 0f)
        val ioy = icOy + (if (p.hasOxy) p.oy else 0f)
        val x = p.cx - iox * p.sx
        val y = p.cy - ioy * p.sy
        if (p.flipX || p.flipY) c.scale(if (p.flipX) -1f else 1f, if (p.flipY) -1f else 1f, p.cx, p.cy)
        canvasPaint.alpha = (alpha01 * 255f).toInt().coerceIn(0, 255)
        canvasPaint.xfermode = null
        c.drawBitmap(bmp, null, RectF(x, y, x + w, y + h), canvasPaint)
        canvasPaint.alpha = 255
        c.restoreToCount(save)
    }

    /**
     * 画 fukidashi 壳（EX672）：
     *  mode 0 → 纯原图 0017（无点）；
     *  mode 1（默认）→ 原 0017 壳（207/255）+ PC 交错点阵叠加（fukiStaggerShell；overlay alpha 乘 p.opa，不乘 207）；
     *  mode 2/3（调试）→ 旧 2 行整图烘焙 Bitmap 替代原 0017（无交错点阵）。
     * 其它 part 照旧 drawMotionPartsCanvas；文字由 drawFukiCanvas 在壳之后画（文字在最上层）。
     */
    private fun drawFukiShellCanvas(c: Canvas, parts: List<MotionDoc.Part>) {
        val doc = motion("pm_skinship")
        if (doc == null || fukiDotsMode == 0) { drawMotionPartsCanvas(c, "pm_skinship", parts, 1f, 0f, 207f / 255f); return }
        for (p in parts) {
            if (p.icon != "0017") { drawMotionPartsCanvas(c, "pm_skinship", listOf(p), 1f, 0f, 207f / 255f); continue }
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val baseOpa = p.opa * (207f / 255f)
            if (baseOpa <= 0.004f) continue
            // 1) 壳：mode 1 = 原 0017；mode 2/3 = 旧 2 行烘焙图（失败回退原图）
            val baked = if (fukiDotsMode >= 2) runCatching { fukiBakedShell("pm_skinship", p.tex, p.icon) }.getOrNull() else null
            if (baked != null) drawFukiShellBitmap(c, ic.w, ic.h, ic.ox, ic.oy, p, baked, baseOpa)
            else drawMotionPartsCanvas(c, "pm_skinship", listOf(p), 1f, 0f, 207f / 255f)
            // 2) 交错点阵叠加（mode 1）：壳之后、文字之前；alpha = p.opa（淡入淡出；点本身 alpha 已含 11/255 与壳 alpha 遮罩）
            if (fukiStaggerOn) {
                val st = runCatching { fukiStaggerShell("pm_skinship", p.tex, p.icon) }.getOrNull()
                if (st != null) drawFukiShellBitmap(c, ic.w, ic.h, ic.ox, ic.oy, p, st, p.opa)
            }
        }
    }

    private fun drawFukiCanvas(c: Canvas) {
        if (fukiText.isEmpty()) return
        val d = motion("pm_skinship") ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val age = now - fukiT0
        var st = "normal"
        var t = 0f
        if (fukiHideT0 > 0L) {
            val hAge = ((now - fukiHideT0) / 16.7f)
            if (fukiFrzFrame < 0 && hAge >= 13f) { fukiText = ""; fukiHideT0 = 0L; stopFukiTalk("fuki hide done"); return }
            st = "hide"; t = if (fukiFrzFrame >= 0) fukiFrzFrame.toFloat() else hAge
        } else if (age < 17 * 16.7f) {
            st = "show"; t = age / 16.7f
        }
        val parts = d.parts("fukidashi", st, t)
        if (parts.isNotEmpty()) {
            // PC fukiPos + 跟人物坐标（EX246/EX247）：横纵都跟随，各自夹在舞台内
            shiftSkinParts(parts, -76f + fukiDxStage, 128f + fukiDyStage)
            // EX672：壳 = 原 0017 + PC 交错点阵（默认）；--ei fukidots 0 纯原图 / 2/3 旧 2 行烘焙（调试）；show/hide 缩放/alpha/位移照旧
            runCatching { drawFukiShellCanvas(c, parts) }.onFailure { AppLog.w("PMEmote", "fukibake draw err " + it.message) }
        }
        if (st == "show") return
        var n = fukiRevealCount(age)
        emitFukiTalk(age)
        if (st == "hide") {
            // EX251：hide 期间冻住已显示字数（PC 是直接 clearText），且不再触发剩余标签
            if (fukiHideN < 0) fukiHideN = n
            n = minOf(n, fukiHideN)
        } else {
            fukiFireTags(n)
        }
        if (n <= 0) return
        // 先排版再画：气泡壳 407×115、中心 (479.6,454) ⇒ 文字区大致 y 396..512，块内垂直居中
        val shown = fukiText.substring(0, n)
        val maxW = 407f - 52f
        val lines = ArrayList<String>()
        var line = StringBuilder()
        for (ch in shown) {
            if (ch == '\n') { lines.add(line.toString()); line = StringBuilder(); continue }
            line.append(ch)
            if (textWidth(line.toString()) > maxW) {
                line.deleteCharAt(line.length - 1)
                lines.add(line.toString())
                line = StringBuilder(); line.append(ch)
            }
        }
        if (line.isNotEmpty()) lines.add(line.toString())
        if (lines.isEmpty()) return
        val lineH = 30f
        // 2026-11-12（EX249）：回退 EX248 的"预留两行"做法，改成**首行钉死**：
        // 首行永远在"单行垂直居中"那个位置（用户在旧版里看惯的位置），多出来的行**往下长**。
        // 这样折行时第一行不会动，第二行出现在它下面。
        // 2026-11-09（③）：以前 left = 480-76-203+26 = 227 —— 把 fukiPos 的 -76 和壳半宽 203
        // 一起减了一次，文字被推到壳**左外侧**（实机截图里第一行直接压在气泡边框外）。
        // 现在直接用壳在当前帧的实际包围盒（parts 已经 shift 过 fukiPos）算文字区：
        // 左右内缩 26；纵向**首行固定在单行居中位置**，行数变多往下长（EX249）。
        // 2026-11-12（EX250）：hide 时壳会缩到 0.5 并淡出；文字若跟着**缩小后的壳**重新定位，
        // 就会"气泡原地消失、字却往中间平移再突然不见"。现在布局固定用 normal 帧的壳，
        // 文字按同一条 13 帧曲线同步缩小 + 淡出，和壳一起消失。
        val hp = if (st == "hide") (t / 12f).coerceIn(0f, 1f) else 0f
        val textA = 1f - hp
        if (textA <= 0.004f) return
        val layoutParts = if (hp > 0f) {
            d.parts("fukidashi", "normal", 0f).also {
                shiftSkinParts(it, -76f + fukiDxStage, 128f + fukiDyStage)
            }
        } else parts
        val fr = skinPartsRect(d, layoutParts)
        val sx0 = fr?.get(0) ?: (480f - 203f)
        val sy0 = fr?.get(1) ?: (454f - 115f / 2f)
        val sw = fr?.get(2) ?: 407f
        val sh = fr?.get(3) ?: 115f
        val left = sx0 + 26f
        // 首行钉在"单行居中"的位置；只有 3 行以上、块会超出壳底时才整体上移（够放为止）
        val baseTop = sy0 + (sh - lineH) / 2f
        val maxTop = sy0 + sh - lines.size * lineH - 4f
        val firstTop = minOf(baseTop, maxTop)
        val saveA = c.save()
        if (hp > 0f) {
            val z = 1f - 0.5f * hp
            c.scale(z, z, sx0 + sw / 2f, sy0 + sh / 2f)
        }
        for ((i, s2) in lines.withIndex()) {
            drawTextRunCanvas(c, "textfont24", s2, left, firstTop + i * lineH, 0.61f, 0.61f, 0.94f, textA)  // 文字色不改（用户 2026-12-29 澄清：保持原 0.61/0.61/0.94）
        }
        c.restoreToCount(saveA)
    }

    private fun drawSkinshipFuki(d: MotionDoc) {
        if (fukiText.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        val age = now - fukiT0
        var st = "normal"
        var t = 0f
        if (fukiHideT0 > 0L) {
            val hAge = (now - fukiHideT0) / 16.7f
            if (fukiFrzFrame < 0 && hAge >= 13f) { fukiText = ""; fukiHideT0 = 0L; stopFukiTalk("fuki hide done"); return }
            st = "hide"; t = if (fukiFrzFrame >= 0) fukiFrzFrame.toFloat() else hAge
        } else if (age < 17 * 16.7f) {
            st = "show"; t = age / 16.7f
        }
        val parts = d.parts("fukidashi", st, t)
        if (fukiDbg++ < 8) AppLog.i("Plamemo", "fuki draw st=" + st + " t=" + t.toInt() + " parts=" + parts.size +
            " text=" + fukiText.length + " age=" + age)
        if (parts.isNotEmpty()) {
            if (fukiDbg < 4) {
                val q = parts[0]
                val ic = d.icon(q.tex, q.icon)
                AppLog.i("Plamemo", "fuki geo tex=" + q.tex + " icon=" + q.icon + " cx=" + q.cx + " cy=" + q.cy +
                    " sx=" + q.sx + " icon=" + (ic?.let { "w=" + it.w + " h=" + it.h + " ox=" + it.ox + " oy=" + it.oy } ?: "null"))
            }
            shiftSkinParts(parts, -76f, 128f)          // fukiPos
            drawMotionParts("pm_skinship", parts, 1f, 0f, 207f / 255f)
        }
        if (st != "show") {
            // 文字区：气泡底 0017（407×115）内缩一点；逐字显示
            var n = fukiRevealCount(age)
            emitFukiTalk(age)
            if (st == "hide") {
                if (fukiHideN < 0) fukiHideN = n
                n = minOf(n, fukiHideN)
            } else {
                fukiFireTags(n)
            }
            if (n <= 0) return
            val shown = fukiText.substring(0, n)
            // EX250：hide 时文字和壳一起淡出（GL 回退路径不缩放，只跟透明度）
            val textA = if (st == "hide") (1f - (t / 12f).coerceIn(0f, 1f)) else 1f
            if (textA <= 0.004f) return
            val left = 480f - 76f - 203f + 24f
            val top = 272f + 128f - 57f + 18f
            val maxW = 407f - 48f
            var line = StringBuilder(); var y = top
            for (ch in shown) {
                if (ch == '\n') { drawTextRun(fontCodes, "textfont24", line.toString(), left, y, 0.61f, 0.61f, 0.94f, textA); line = StringBuilder(); y += 30f; continue }  // 文字色不改
                line.append(ch)
                if (textWidth(line.toString()) > maxW) {
                    line.deleteCharAt(line.length - 1)
                    drawTextRun(fontCodes, "textfont24", line.toString(), left, y, 0.61f, 0.61f, 0.94f, textA)  // 文字色不改
                    line = StringBuilder(); line.append(ch); y += 30f
                }
            }
            if (line.isNotEmpty()) drawTextRun(fontCodes, "textfont24", line.toString(), left, y, 0.61f, 0.61f, 0.94f, textA)  // 文字色不改
        }
    }

    private fun drawSelectFrame(d: MotionDoc) {
        // EX668 ③：位置走 easeOutQuint 动画（selectFramePos）；蚂蚁线帧仍 45ms/帧
        val sp = selectFramePos()
        val cx = sp[0]
        val cy = sp[1]
        val frame = ((android.os.SystemClock.uptimeMillis() / 45L) % 7L).toInt()
        val iconId = "005" + (1 + frame)
        val ic = d.icon("tex#001", iconId) ?: return
        val pg = motionPage("pm_skinship", "tex#001"); if (pg == 0) return
        val (pw, ph) = motionPageSize["pm_skinship/tex#001"] ?: (1024 to 1024)
        resetRot(); setBlend(0)
        drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
            cx - ic.ox, cy - ic.oy, ic.w, ic.h, 1f, 1f, 1f, 1f)
    }

    // ===== EX149：方案 A —— 面板 / 选中框 / 衣装计数改画在原生 Canvas overlay 上 =====
    // GLSurfaceView 是 SurfaceView，Surface 在窗口之下 ⇒ GL 画的 UI 永远被 WebView 里的角色盖住；
    // 普通 View 与 WebView 在同一棵 RenderNode 树里，加在它之后即画在角色之上（spike-overlay-a 实测通过）。
    // 这里只把「面板帧」的绘制结果缓存下来交给 SkinshipUiOverlay，GL 侧不再画这些部件。
    @Volatile private var skinUiOverlayOn = false
    /**
     * overlay 的整帧状态：**双缓冲**。GL 线程每帧 new 一个 work、帧末一次性发布；
     * UI 线程只读已发布的 snapshot。原来各字段在帧首清空、帧中陆续写入，
     * UI 线程一旦在中间读就会看到"UI 全没了" ⇒ 这就是闪烁的来源。
     */
    private class SkinUiFrame {
        var parts: List<MotionDoc.Part> = emptyList()
        var over: List<MotionDoc.Part> = emptyList()
        var countRect: FloatArray? = null
        var frameOn = false
        var name: List<MotionDoc.Part> = emptyList()
        var nameA = 0f
        var curtain = 0f
        var curtainHide = false
        var ring = 0f
        var closeBtn: List<MotionDoc.Part> = emptyList()
        var closeText: List<MotionDoc.Part> = emptyList()
        var fxFlash: List<MotionDoc.Part> = emptyList()
        var fxFlashA = 0f
        var fxStars: List<FloatArray> = emptyList()
        var swipe: List<MotionDoc.Part> = emptyList()
        var swipeA = 0f
        /** EX665：官方 FX 运行时（touch/release）的绘制表（sprite+粒子；bm 16/17/19/20 由 drawFxDrawsCanvas 映射） */
        var fxDraws: List<FxRuntime.Draw> = emptyList()
    }
    @Volatile private var skinUi = SkinUiFrame()
    private var skinUiWork = SkinUiFrame()
    @Volatile private var uiPaintFrames = 0
    @Volatile private var uiEmptyFrames = 0
    /** EX660：退出房间清 overlay 快照（标题页不残留；配合 SkinshipUiOverlay GONE；重进后首帧由 uiDrawnOnce=false 重建） */
    fun clearSkinshipUiSnapshot() {
        fxRt.resetAll()
        skinUi = SkinUiFrame()
        skinUiWork = SkinUiFrame()
        uiDrawnOnce = false
        uiLastPubSig = 0
        uiLastDyn = false
        uiLastVeil = false
    }
    fun setFlatArmTrace(on: Boolean) { flatRoom?.armTraceOn = on }
    /** EX-PC-align：换装 diff/loop 权重淡出(334ms)/淡入(500ms) */
    fun setFlatDiffWeight(target: Float, ms: Long) { flatRoom?.setDiffWeight(target, ms) }
    fun setSkinUiOverlay(on: Boolean) {
        skinUiOverlayOn = on
        if (!on) { skinUi = SkinUiFrame(); skinUiWork = SkinUiFrame() }
        // 重进房间 / A/B 切换后必须允许第一帧重绘一次
        uiDrawnOnce = false
        uiLastPubSig = 0
        uiStaticSig = 0
    }

    private val canvasPaint = Paint().apply { isFilterBitmap = true }
    private val canvasTextPaint = Paint().apply { isFilterBitmap = true }
    private val xferAdd = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val xferMul = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    // EX665 perf：FX 绘制避免每帧 per-draw 分配 Rect/RectF（release 峰 103 draws）
    private val fxSrcRect = Rect()
    private val fxDstRect = RectF()
    // R16：overlay（UI 线程）与 GL 线程都可能取页位图（curtain warm/draw）→ 并发安全
    private val pageBmpCache = java.util.concurrent.ConcurrentHashMap<String, Bitmap?>()
    /** attr=2（无 alpha）贴图的亮度→alpha 版本，按 tex/icon 缓存 */
    private val lumaBmpCache = HashMap<String, Bitmap?>()

    private fun lumaIconBitmap(pkg: String, tex: String, iconId: String, ic: MotionDoc.Icon): Bitmap? {
        val key = pkg + "/" + tex + "/" + iconId
        if (lumaBmpCache.containsKey(key)) return lumaBmpCache[key]
        var out: Bitmap? = null
        val page = motionPageBitmap(pkg, tex)
        val w = ic.w.toInt(); val h = ic.h.toInt()
        if (page != null && w > 0 && h > 0 && ic.left >= 0 && ic.top >= 0 &&
            ic.left + w <= page.width && ic.top + h <= page.height) {
            val src = Bitmap.createBitmap(page, ic.left.toInt(), ic.top.toInt(), w, h)
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) {
                val v = px[i]
                val r = (v shr 16) and 0xFF
                val g = (v shr 8) and 0xFF
                val b = v and 0xFF
                val a = maxOf(r, g, b)
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            out = bmp
        }
        lumaBmpCache[key] = out
        return out
    }
    private val fontBmpCache = HashMap<String, Bitmap?>()

    /** Canvas 用的纹理。GL 那条路必须 inPremultiplied=false（直通 alpha 进着色器），Canvas 相反要预乘。 */
    /**
     * EX274：纹理页"从无到有"的次数。
     * 起因（2026-11-12 22:49 现场）：某一页（`pm_skinship/tex#001`）在一次解码里失败，
     * 而 overlay 的**静态层缓存**只按"部件表签名"判断要不要重建 —— 部件没变 ⇒ 不重建 ⇒
     * 缺了那一页的旧图一直挂在屏幕上（R 按钮 + 好感度脸消失，开一次换装面板才恢复）。
     * 所以把"页加载成功"也算进签名：页补回来就重建一次。
     */
    @Volatile private var texEpoch = 0
    /** 调试（`--ei texfail 1`）：让 `pm_skinship/tex#001` **第一次**读取失败一次，校验"页补回来后静态层会自己重建" */
    @Volatile private var texFailOnce = false
    private val texFailDone = java.util.concurrent.atomic.AtomicBoolean(false)
    fun setTexFailOnce(b: Boolean) { texFailOnce = b }

    private fun motionPageBitmap(pkg: String, name: String): Bitmap? {
        val key = pkg + "/" + name
        if (pageBmpCache.containsKey(key)) return pageBmpCache[key]
        if (texFailOnce && key == "pm_skinship/tex#001" && texFailDone.compareAndSet(false, true)) {
            AppLog.w("PMEmote", "overlay: 纹理缺失 " + key + "（--ei texfail 注入的一次性失败）")
            return null
        }
        var err: Throwable? = null
        val b = runCatching {
            assets.open("motion/" + pkg + "/" + name + "-texture.png").use { BitmapFactory.decodeStream(it) }
        }.onFailure { err = it }.getOrNull() ?: runCatching {
            // 回退 webp（全量包 assets 里部分包只有 webp）
            assets.open("webp/motion/" + pkg + ".psb.m/" + name + "-texture.webp").use { BitmapFactory.decodeStream(it) }
        }.onFailure { err = it }.getOrNull()
        if (b == null) {
            // EX273：读失败**不要**把 null 缓存下来 —— 一次抖动就会让这一页（连同用它画的 R 按钮/好感度脸）
            // 永久消失，只能重启才好。下次再读。
            AppLog.w("PMEmote", "overlay: 纹理缺失 " + key + "（不缓存，下次重读）" +
                (err?.let { " 原因=" + it.javaClass.simpleName + ":" + it.message } ?: ""))
            return null
        }
        pageBmpCache[key] = b
        texEpoch++      // 页从无到有 ⇒ 静态层缓存要跟着重建
        return b
    }

    private fun fontBitmap(fontName: String, page: Int): Bitmap? {
        val key = fontName + "#" + page
        if (fontBmpCache.containsKey(key)) return fontBmpCache[key]
        val b = try {
            assets.open("webp/font/" + fontName + ".psb.m/[" + page + "]-[" + page + "].webp")
                .use { BitmapFactory.decodeStream(it) }
        } catch (t: Throwable) { null }
        fontBmpCache[key] = b
        return b
    }

    /**
     * Canvas 版 [drawMotionParts]：坐标口径 / 图标锚点 / ox·oy / 翻转 / 裁剪窗与 GL 完全一致，
     * 只画普通四边形（面板里没有 mesh，万一有就退化成 quad）。混合 16/17/19 → SRC_OVER / ADD / MULTIPLY。
     */
    private fun drawMotionPartsCanvas(c: Canvas, pkg: String, parts: List<MotionDoc.Part>,
                                      k: Float, dyOff: Float, alpha: Float) {
        if (alpha <= 0.004f || parts.isEmpty()) return
        canvasPaint.colorFilter = null   // EX675 ⑤：FX 2× 泄漏防护（共享 paint 进 UI 绘制前显式清）
        if (pkg == "pm_extra_panel") fixTabLabelOx(parts)   // EX290：同 [drawMotionParts]
        val doc = motion(pkg) ?: return
        for (p in parts) {
            val opa = p.opa * alpha
            if (opa <= 0.004f) continue
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val bmp = motionPageBitmap(pkg, p.tex) ?: continue
            val save = c.save()
            val clip = p.clip
            if (clip != null) {
                val cw = clip[2] * k
                val ch = clip[3] * k
                if (cw > 0.5f && ch > 0.5f) {
                    c.clipRect(clip[0] * k, clip[1] * k + dyOff,
                        clip[0] * k + cw, clip[1] * k + ch + dyOff)
                }
            }
            if (p.angle != 0f) c.rotate(p.angle, p.cx * k, p.cy * k + dyOff)
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            val iox = ic.ox + (if (p.hasOxy) p.ox else 0f)
            val ioy = ic.oy + (if (p.hasOxy) p.oy else 0f)
            val x = (p.cx - iox * p.sx) * k
            val y = (p.cy - ioy * p.sy) * k + dyOff
            val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
            val st = ic.top.toInt().coerceIn(0, bmp.height - 1)
            val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
            val sb = (ic.top + ic.h).toInt().coerceIn(st + 1, bmp.height)
            // EX182：翻转必须用 canvas 镜像，不能把 dst 矩形的左右/上下对调 ——
            // 对调后 Skia 得到空矩形，**整块什么都不画**（R 键按下特效消失就是这个原因）。
            if (p.flipX || p.flipY) {
                c.scale(if (p.flipX) -1f else 1f, if (p.flipY) -1f else 1f, p.cx * k, p.cy * k + dyOff)
            }
            canvasPaint.alpha = (opa * 255f).toInt().coerceIn(0, 255)
            // 2026-11-09（⑥）：attr=2 的贴图（close_button/decide 的 0092）没有 alpha 通道，
            // 是黑底 + 亮圆盘、靠加法混合出光晕的写法。overlay 是透明层：加法会把黑底也变成
            // 一整块不透明黑（实机就是退出键周围那个黑方框）。这里先把亮度转成 alpha、按普通混合画。
            val bm2 = if (blendFor(p) == 17 && ic.attr == 2) lumaIconBitmap(pkg, p.tex, p.icon, ic) else null
            canvasPaint.xfermode = when {
                // 2026-11-11（EX236）：luma 版已把黑底转成 alpha，加法是安全的。
                // 原先走普通混合 ⇒ 退出闪光只是一块淡蓝圆盘、不亮也不闪（"没 PC 端的闪"）。
                bm2 != null -> xferAdd
                blendFor(p) == 17 -> xferAdd
                blendFor(p) == 19 -> xferMul
                else -> null
            }
            if (bm2 != null) {
                c.drawBitmap(bm2, null, RectF(x, y, x + w, y + h), canvasPaint)
            } else {
                c.drawBitmap(bmp, Rect(sl, st, sr, sb), RectF(x, y, x + w, y + h), canvasPaint)
            }
            canvasPaint.xfermode = null
            c.restoreToCount(save)
        }
    }

    /**
     * Canvas 版退出环：素材 0096+0093 = 一个细线整圆，用**扇形裁剪**仿 GL 的 uWedge 匀速扫角。
     * 角度从正上方（-90°）顺时针扫 progress×360°，和 GL / 数据的总时长（103 帧）一致。
     */
    private fun drawCloseRingCanvas(c: Canvas, progress: Float) {
        if (progress <= 0.001f) return
        val doc = motion("pm_skinship") ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return
        val save = c.save()
        val rr = 96f
        val oval = RectF(SKIN_CLOSE_X - rr, SKIN_CLOSE_Y - rr, SKIN_CLOSE_X + rr, SKIN_CLOSE_Y + rr)
        val path = android.graphics.Path()
        path.moveTo(SKIN_CLOSE_X, SKIN_CLOSE_Y)
        // 2026-11-09：`arcTo` 的 sweep 给满 360° 时 Skia 会得到退化路径（clip 变空）⇒ 环在
        // progress→1 的那一帧**整个消失**。默认 1.8s 长按里，最后 0.1s 正好是 1.0，看起来就是
        // “环只有一开始有、快满的时候反而没有”。夹到 359.9° 就一直是可见的整圈。
        path.arcTo(oval, -90f, (progress * 360f).coerceIn(0.1f, 359.9f), false)
        path.close()
        c.clipPath(path)
        for (iconId in listOf("0096", "0093")) {
            val ic = doc.icon("tex#001", iconId) ?: continue
            val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
            val st = ic.top.toInt().coerceIn(0, bmp.height - 1)
            val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
            val sb = (ic.top + ic.h).toInt().coerceIn(st + 1, bmp.height)
            canvasPaint.alpha = 255
            canvasPaint.xfermode = null
            c.drawBitmap(bmp, Rect(sl, st, sr, sb),
                RectF(SKIN_CLOSE_X - ic.ox, SKIN_CLOSE_Y - ic.oy,
                      SKIN_CLOSE_X - ic.ox + ic.w, SKIN_CLOSE_Y - ic.oy + ic.h), canvasPaint)
        }
        c.restoreToCount(save)
    }

    /** 红色虚线选中框（PC 素材 0051..0057 逐帧轮播，45ms/帧）的 Canvas 版。 */
    private fun drawSelectFrameCanvas(c: Canvas) {
        val d = motion("pm_skinship") ?: return
        // EX668 ③：位置=easeOutQuint（旧格→新格，30f≈500ms）；蚂蚁线帧仍 45ms/帧
        val sp = selectFramePos()
        val cx = sp[0]
        val cy = sp[1]
        val frame = ((android.os.SystemClock.uptimeMillis() / 45L) % 7L).toInt()
        val ic = d.icon("tex#001", "005" + (1 + frame)) ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return
        val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
        val st = ic.top.toInt().coerceIn(0, bmp.height - 1)
        val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
        val sb = (ic.top + ic.h).toInt().coerceIn(st + 1, bmp.height)
        canvasPaint.alpha = 255
        canvasPaint.xfermode = null
        c.drawBitmap(bmp, Rect(sl, st, sr, sb),
            RectF(cx - ic.ox, cy - ic.oy, cx - ic.ox + ic.w, cy - ic.oy + ic.h), canvasPaint)
    }

    /** Canvas 版 [drawTextRun]：同一张字形图集，按 gl 的 (x,y,w,h) 取字形、按 adv 前进。 */
    private fun drawTextRunCanvas(c: Canvas, fontName: String, s: String, x0: Float, yTop: Float,
                                  r: Float, g: Float, b: Float, a: Float = 1f) {
        var pen = x0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key.length == 1 && invisible(key[0])) continue
            var gl = fontCodes[key]
            if (gl == null) {
                if (isBlank(key)) { pen += bodySize / 2f; continue }
                gl = fontCodes["？"] ?: fontCodes["?"]
            }
            if (gl == null) { pen += bodySize; continue }
            val gx = gl[0]; val gy = gl[1]; val gw = gl[2]; val gh = gl[3]
            val adv = if (gl[4] > 0) gl[4].toFloat() else gw.toFloat()
            val page = if (gl.size > 7) gl[7] else 0
            val bmp = fontBitmap(fontName, page)
            if (bmp != null && gw > 0 && gh > 0) {
                canvasTextPaint.reset()
                canvasTextPaint.isFilterBitmap = true
                canvasTextPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                canvasTextPaint.colorFilter = PorterDuffColorFilter(
                    Color.rgb((r * 255f).toInt().coerceIn(0, 255), (g * 255f).toInt().coerceIn(0, 255),
                        (b * 255f).toInt().coerceIn(0, 255)), PorterDuff.Mode.SRC_IN)
                c.drawBitmap(bmp,
                    Rect(gx, gy, (gx + gw).coerceAtMost(bmp.width), (gy + gh).coerceAtMost(bmp.height)),
                    RectF(pen, yTop, pen + gw, yTop + gh), canvasTextPaint)
            }
            pen += adv
        }
    }

    /**
     * overlay 每帧调：把「面板帧」的缓存重画到 Canvas（**舞台坐标**，调用方已把 960×544 缩放/居中到屏幕）。
     * 没有面板帧时什么都不画（房间态的 R 按钮/好感度仍在 GL 里）。
     */
    fun paintSkinshipPanel(c: Canvas) {
        if (!skinUiOverlayOn) return
        // EX660：非房间（退出后标题/日程/ADV 等）绝不画快照——防退出后标题上残留脸/R/面板（双保险：close 里也 GONE+清快照）
        if (!skinshipOpen()) return
        // EX252：拖动拖尾画在**最前面**（早于任何可能设置裁剪/图层的绘制）
        if (dragFxList.isNotEmpty()) drawDragFxCanvas(c)
        // EX177 闪烁自检：统计 overlay 帧里"没东西可画"的比例（正常应≈0）
        uiPaintFrames++
        // EX177：只读**已发布的整帧快照**（双缓冲）—— 不会看到"清空到一半"的中间态
        val f0 = skinUi
        val parts = f0.parts
        val over = f0.over
        val countRect = f0.countRect
        val frameOn = f0.frameOn
        val name = f0.name
        val nameA = f0.nameA
        val curtain = f0.curtain
        val fxFlash = f0.fxFlash
        val fxFlashA = f0.fxFlashA
        val fxStars = f0.fxStars
        val fxDraws = f0.fxDraws
        val ringProg = f0.ring
        val closeBtn = f0.closeBtn
        val closeText = f0.closeText
        if (parts.isEmpty() && over.isEmpty() && countRect == null && !frameOn && name.isEmpty() &&
            curtain <= 0.002f && ringProg <= 0.001f && closeBtn.isEmpty() && closeText.isEmpty() &&
            fxFlash.isEmpty() && fxStars.isEmpty() && fxDraws.isEmpty() && f0.swipe.isEmpty() && fukiText.isEmpty() &&
            skinVeilT0 == 0L) {
            uiEmptyFrames++
            if (uiPaintFrames % 120 == 0) AppLog.i("PMEmote", "overlay frames=" + uiPaintFrames + " empty=" + uiEmptyFrames)
            return
        }
        if (uiPaintFrames % 120 == 0) AppLog.i("PMEmote", "overlay frames=" + uiPaintFrames + " empty=" + uiEmptyFrames)
        // PC 层序：帘子在面板之下、角色之上 ⇒ overlay 里先画帘子
        // task-40（PC 窗帘）：不是滑下，而是 0059 按 mask 露出（顶部矩形 + 前沿碎片带）；hide 反向（碎片带底→顶 + 顶部矩形收）
        if (curtain > 0.002f) drawCurtainOverlay(c, curtain, f0.curtainHide)
        // 2026-11-09（①②）：静态层（房间 UI / 面板 / 衣装计数）走**离屏缓存**，
        // 只在部件表变化时重建一次；稳态每帧只贴一张 Bitmap，不再逐部件重画。
        paintSkinUiStatic(c, parts, countRect)
        if (over.isNotEmpty()) drawMotionPartsCanvas(c, "pm_skinship", over, 1f, 0f, 1f)
        if (frameOn) drawSelectFrameCanvas(c)
        // EX680：close(PC priority 12) 要在 fuki/FX 之上；这里先不画，挪到 FX 之后。
        if (name.isNotEmpty() && nameA > 0.004f) drawMotionPartsCanvas(c, "pm_skinship", name, 1f, 0f, nameA)
        // EX173（A4 后半）：松手特效 swipe_release_effect 的 3 层图标
        val sw = f0.swipe
        if (sw.isNotEmpty() && f0.swipeA > 0.004f) drawMotionPartsCanvas(c, "pm_skinship", sw, 1f, 0f, f0.swipeA)
        // EX171（A4）：touch_effect 的闪光（数据里的 3 个加法图标）
        if (fxFlash.isNotEmpty() && fxFlashA > 0.004f) {
            drawMotionPartsCanvas(c, "pm_skinship", fxFlash, 1f, 0f, fxFlashA)
        }
        // EX171（A4）：星屑 —— 每个粒子按自己的年龄采样 `touch_effect/star`，居中画在粒子上
        if (fxStars.isNotEmpty()) drawStarsCanvas(c, fxStars)
        // EX186（③）：数据气泡（Canvas 版）
        drawFukiCanvas(c)
        // EX665（R25 P2②）/ EX680：官方 FX（touch/release）sprite + 粒子；PC 优先级 fuki(4) < eff(6) < swEff(8) < close(12)
        // → FX 画在气泡之后；close 画在 FX 之后（见下）。
        if (fxDraws.isNotEmpty()) drawFxDrawsCanvas(c, fxDraws, 1f, 0f, 0f)
        // EX680（PC close_button priority 12 > swEff 8 > touch 6 > fuki 4）：close 画在 FX/fuki 之后。
        // 拖尾在独立 SkinshipDragFxView 上，仍会压 close（报告已记，另行处理）。
        if (ringProg > 0.001f) drawCloseRingCanvas(c, ringProg)
        if (closeBtn.isNotEmpty()) drawMotionPartsCanvas(c, "pm_skinship", closeBtn, 1f, 0f, 1f)
        if (closeText.isNotEmpty()) drawMotionPartsCanvas(c, "pm_skinship", closeText, 1f, 0f, 1f)
        // EX237：进房黑幕（画在**所有东西之上**，所以能盖住 WebView 里的角色）
        val va = skinVeilAlpha()
        if (va > 0.002f) {
            canvasPaint.alpha = (va * 255f).toInt().coerceIn(0, 255)
            canvasPaint.xfermode = null
            c.drawRect(0f, 0f, c.width.toFloat(), c.height.toFloat(), canvasPaint)
        }
    }

    // ===== 2026-11-09（①②）：overlay 静态层缓存 + 变化驱动重绘 =====
    // 背景：overlay 之前每帧无条件 postInvalidateOnAnimation，房间稳态也要把几十个部件全画一遍
    // （2000×1200 硬件 Canvas、UI 线程），这是 EX149 之后"平移/缩放发涩"的回归源。
    // 现在：① 静态层（parts + 衣装计数）缓存在离屏 Bitmap，签名不变就只贴图；
    //       ② 只有"真的在动"的时候才要求重绘（环/打字/粒子/按钮按下/帘子/面板动画）。
    private var uiStaticBmp: Bitmap? = null
    private var uiStaticSig: Int = 0
    private var uiStaticDraws = 0          // 重建次数（日志自检）
    private var uiLastPubSig: Int = 0
    private var uiDrawnOnce = false
    /** 上一帧是否有动态层（环/粒子/气泡/帘子…）。从有到无也必须重绘，否则残影 */
    private var uiLastDyn = false
    private var uiLastVeil = false
    @Volatile private var uiInvalidate: (() -> Unit)? = null

    /** overlay 用：内容变化时才让 View 重绘（由 GL 线程在帧末调用） */
    fun setSkinUiInvalidator(f: (() -> Unit)?) { uiInvalidate = f }

    // ===== 2026-11-11（EX239）：进房黑幕，节奏按 PC 录屏校准 =====
    // PC 录屏（`Android/屏幕录制 2026-11-11 144155.mp4`，30fps）逐帧亮度实测：
    //   f28→f41 淡出到黑（≈14 帧 / 0.47s）；f42..f44 全黑（≈3 帧）；f45→f51 淡入（≈7 帧 / 0.23s）。
    // 之前按 `override.nut:3835-3871` 的 256/30 用了 30 帧淡入，比 PC 慢 4 倍（用户：慢了）。
    // ⚠️ PC 录屏是 **30fps**，我们按 60fps 渲染 ⇒ 视频里的 1 帧 = 我们 2 帧。
    // 录屏量到：淡出 ≈14 视频帧(467ms)、黑 ≈3 视频帧(100ms)、淡入 ≈7 视频帧(233ms)，
    // 换算成 60fps：28 / 5 / 14 帧。
    private val VEIL_OUT_FRAMES = 28f    // 标题淡出到黑（≈467ms）
    private val VEIL_IN_FRAMES = 14f     // 黑 → 房间淡入（≈233ms）
    private val VEIL_HOLD_FRAMES = 5f    // 全黑保持（≈100ms，同时吃掉切屏/overlay/WebView 的时序差）
    @Volatile private var veilMode = 0   // 0=关、1=淡出(0→1)、2=淡入(1→0)
    @Volatile private var skinVeilT0 = 0L

    /** 进房第一段：标题淡出到黑（14 帧，PC f28→f41） */
    fun startSkinExitVeil() { veilMode = 1; skinVeilT0 = android.os.SystemClock.uptimeMillis() }

    /** 淡出段是否已经黑透（据此决定能不能切房间，避免淡出中途突然切黑） */
    fun skinVeilOpaque(): Boolean {
        if (veilMode != 1) return true
        val frames = (android.os.SystemClock.uptimeMillis() - skinVeilT0) / 16.7f
        return frames >= VEIL_OUT_FRAMES
    }

    /** 进房第二段：黑 → 房间淡入（5 帧全黑 + 14 帧淡入，PC f42→f51） */
    fun startSkinEnterVeil() { veilMode = 2; skinVeilT0 = android.os.SystemClock.uptimeMillis() }

    /** 淡入阶段的"全黑保持"是否还没结束（GL 只在 hold 期兜底画黑，之后交给 overlay 单层） */
    private fun skinVeilHolding(): Boolean {
        if (veilMode != 2) return false
        val frames = (android.os.SystemClock.uptimeMillis() - skinVeilT0) / 16.7f
        return frames <= VEIL_HOLD_FRAMES + 2f
    }

    /**
     * GL 侧黑幕系数。**不能和 overlay 同时按同一条曲线画**：overlay 在 GL 之上，两层叠加时
     * 背景会被压暗成 (1-a)²、而 WebView 里的角色只吃到 overlay 的一层 (1-a) ——
     * 表现就是"人物和背景渐变不一样，不是一起变"（用户 2026-11-12 反馈）。
     *   · 模式 1（标题淡出）：此时 overlay 没有内容、不会重绘，只有 GL 能盖标题 ⇒ 由 GL 画。
     *   · 模式 2（进房淡入）：hold 期 GL 兜底成纯黑；之后 GL 归零，只留 overlay 的一层。
     */
    private fun glVeilAlpha(): Float = when (veilMode) {
        1 -> skinVeilAlpha()
        2 -> if (skinVeilHolding()) 1f else 0f
        else -> 0f
    }

    /** 当前黑幕不透明度（0=透明）；淡完自动清零 */
    private fun skinVeilAlpha(): Float {
        val t0 = skinVeilT0
        if (t0 == 0L || veilMode == 0) return 0f
        val frames = (android.os.SystemClock.uptimeMillis() - t0) / 16.7f
        if (veilMode == 1) return (frames / VEIL_OUT_FRAMES).coerceIn(0f, 1f)
        val f = frames - VEIL_HOLD_FRAMES
        if (f <= 0f) return 1f
        val a = 1f - f / VEIL_IN_FRAMES
        if (a <= 0f) { veilMode = 0; skinVeilT0 = 0L; return 0f }
        return a.coerceIn(0f, 1f)
    }

    /** 静态层的签名：部件表的位置/透明度/图标 + 衣装计数矩形 */
    private fun skinUiStaticSig(parts: List<MotionDoc.Part>, countRect: FloatArray?): Int {
        // EX274：文本/纹理页补回来时也要重建（见 texEpoch）
        var sig = parts.size * 31 + texEpoch * 17 + (countRect?.let { (it[0] * 8).toInt() * 31 + (it[1] * 8).toInt() } ?: 0)
        for (p in parts) {
            sig = sig * 31 + p.icon.hashCode()
            sig = sig * 31 + p.tex.hashCode()
            sig = sig * 31 + (p.label?.hashCode() ?: 0)
            sig = sig * 31 + (p.cx * 8f).toInt()
            sig = sig * 31 + (p.cy * 8f).toInt()
            sig = sig * 31 + (p.opa * 255f).toInt()
            sig = sig * 31 + (p.sx * 100f).toInt()
            sig = sig * 31 + (p.sy * 100f).toInt()
            sig = sig * 31 + (p.angle * 10f).toInt()
            sig = sig * 31 + p.bm
            sig = sig * 31 + (if (p.flipX) 1 else 2) + (if (p.flipY) 4 else 0)
            sig = sig * 31 + (if (p.hasOxy) (p.ox * 4f).toInt() * 31 + (p.oy * 4f).toInt() else 0)
            p.clip?.let { c -> for (v in c) sig = sig * 31 + (v * 4f).toInt() }
        }
        return sig
    }

    private fun paintSkinUiStatic(c: Canvas, parts: List<MotionDoc.Part>, countRect: FloatArray?) {
        if (parts.isEmpty() && countRect == null) return
        canvasPaint.colorFilter = null   // EX675 ⑤：静态 UI 缓存绘制前清 colorFilter（防被 FX 2× 泄漏画白）
        val sig = skinUiStaticSig(parts, countRect)
        var bmp = uiStaticBmp
        if (bmp == null) {
            // 2× 舞台分辨率（1920×1088）：贴回舞台时几乎 1:1，不会糊；≈8 MB
            bmp = Bitmap.createBitmap(1920, 1088, Bitmap.Config.ARGB_8888)
            uiStaticBmp = bmp
            uiStaticSig = 0
        }
        if (sig != uiStaticSig) {
            val cc = Canvas(bmp)
            cc.drawColor(0, PorterDuff.Mode.CLEAR)
            cc.scale(2f, 2f)
            drawMotionPartsCanvas(cc, "pm_skinship", parts, 1f, 0f, 1f)
            if (countRect != null) {
                val s = "15"
                val tw = textWidth(s)
                val cx = countRect[0] + countRect[2] / 2f
                val cy = countRect[1] + countRect[3] / 2f
                drawTextRunCanvas(cc, "textfont24", s, cx - tw / 2f, cy - 12f, 0.16f, 0.16f, 0.20f, 1f)
            }
            uiStaticSig = sig
            uiStaticDraws++
            if (uiStaticDraws % 60 == 1) AppLog.i("PMEmote", "overlay static rebuilds=" + uiStaticDraws)
        }
        canvasPaint.alpha = 255
        canvasPaint.xfermode = null
        c.drawBitmap(bmp, null, RectF(0f, 0f, 960f, 544f), canvasPaint)
    }

    /** 帧末：判断这一帧是否需要让 overlay 重绘（变化驱动，取代无条件 invalidate） */
    private fun kickSkinUiIfChanged(w: SkinUiFrame) {
        val dyn = w.over.isNotEmpty() || w.ring > 0.001f || w.closeBtn.isNotEmpty() ||
                w.closeText.isNotEmpty() || w.frameOn || w.name.isNotEmpty() ||
                w.curtain > 0.002f || w.fxFlash.isNotEmpty() || w.fxStars.isNotEmpty() ||
                w.fxDraws.isNotEmpty() ||
                w.swipe.isNotEmpty() || fukiText.isNotEmpty() || dragFxList.isNotEmpty()
        val sig = skinUiStaticSig(w.parts, w.countRect)
        val any = w.parts.isNotEmpty() || dyn || w.countRect != null
        // 2026-11-09（交叉检查 A-1）：`dyn` 从 true 变 false 的那一帧必须重绘一次，
        // 否则动态层（退出环/X/粒子/气泡）会停在屏幕上，直到下一次别的原因触发重绘。
        // 黑幕期间每帧重绘；**淡完那一帧还必须再重绘一次**，否则 overlay 会停在上一次
        // 带黑幕的画面（实测：屏幕整体暗 22%，房间均值 120 而不是 155）。
        val veil = veilMode != 0
        if (veil || uiLastVeil) {
            uiLastVeil = veil
            uiDrawnOnce = true; uiInvalidate?.invoke(); uiLastDyn = true; uiLastPubSig = sig; return
        }
        if (any && (dyn || uiLastDyn || sig != uiLastPubSig || !uiDrawnOnce)) {
            uiDrawnOnce = true
            uiInvalidate?.invoke()
        } else if (!any && uiDrawnOnce) {
            uiDrawnOnce = false
            uiInvalidate?.invoke()
        }
        uiLastDyn = dyn
        uiLastPubSig = sig
    }

    /** 星屑：逐粒子按年龄取 star 的部件，居中绘制（与 GL 版同口径：opa×scale） */
    private fun drawStarsCanvas(c: Canvas, stars: List<FloatArray>) {
        canvasPaint.colorFilter = null   // EX675 ⑤：FX 2× 泄漏防护
        val d = motion("pm_skinship") ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return
        for (st in stars) {
            val x = st[0]; val y = st[1]; val age = st[2]; val sc = st[3]
            // 第 5 位 = 基准透明度（粒子 opa × 发射器 opa 48/255）。EX225 只在 GL 路径修了，
            // overlay 是默认路径（uioverlay 默认 1）⇒ 之前这里仍是 `q.opa * sc`，
            // 亮 5.3 倍、也没有加法，屏幕上就是"实心黄点"。
            val baseA = if (st.size > 4) st[4] else 1f
            val sub = try { d.parts("touch_effect", "star", age) } catch (t: Throwable) { emptyList() }
            for (q in sub) {
                val ic = d.icon(q.tex, q.icon) ?: continue
                val w = ic.w * q.sx * sc
                val h = ic.h * q.sy * sc
                if (w <= 0.5f || h <= 0.5f) continue
                val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
                val stt = ic.top.toInt().coerceIn(0, bmp.height - 1)
                val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
                val sb = (ic.top + ic.h).toInt().coerceIn(stt + 1, bmp.height)
                // 与 GL 路径同口径：alpha = 粒子 opa × 发射器 opa（几何缩放不进 alpha）
                canvasPaint.alpha = ((q.opa * baseA).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                // 数据 star 的 t=0..10 是 bm=17（加法），t=10 之后回 alpha
                canvasPaint.xfermode = when {
                    skinFxForceAlpha -> null
                    blendFor(q) == 17 -> xferAdd
                    blendFor(q) == 19 -> xferMul
                    else -> null
                }
                c.drawBitmap(bmp, Rect(sl, stt, sr, sb), RectF(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f), canvasPaint)
                canvasPaint.xfermode = null
            }
        }
    }

    // ==== task-40（PC 窗帘效果）：不是整张 0059 滑下，而是 0059 整张图按 mask 露出（碎片带 + 顶部矩形）====
    // 数据（pm_skinship.json object.curtain.motion）：
    //  · show(20f)：mask = maskメイン 0065(16x16, origin(8,0), coord(0,-288), zx60, zy 1→35) 顶部矩形（可见高 h=544*t/19, t0=0..t19=544）
    //                + 20×icon1 0064(960x55, origin(480,32)) 碎片带 alpha；**每片只在 t∈[i,i+1) 显示 1 帧**（y=[-254,-222,...,290]）；奇数带 fx=1 水平翻转
    //                0059 画在 mask 里（按 mask alpha 露出）→ 顶部矩形内整片 + 前沿**单行**碎片带内按 0064 alpha 露出对应 0059 像素（不是累积！task-42 按 Lead 重查数据改回单行）。
    //  · hide(21f)：mask_hide = 0065 zy 35→1（h=544*(1−t/19)）+ 0064 反向（底→顶：行 19−i 在 t=i..i+1；每帧单行）；t≥20 全无。
    //  · normal：0059 full（show 结束 t=20 → h=544 无碎片带 → 整张 0059，即原 normal）。
    // Canvas overlay（默认）用预计算 20 张 960×55 碎片带位图（0059 对应屏幕行 RGB × 0064 alpha）；GL 兜底（--ei uioverlay 0）同逻辑（0059 裁剪 + 带纹理）。
    private val CURTAIN_BAND_Y = intArrayOf(-254, -222, -198, -166, -134, -108, -78, -54, -22, 10, 34, 57, 82, 116, 146, 178, 202, 228, 258, 290)
    @Volatile private var curtainBandsCache: Array<Bitmap?>? = null
    private val curtainBandTex = arrayOfNulls<Int>(20)
    private var curtainLogKey = ""
    @Volatile private var curtainSlow = false
    fun setCurtainSlow(on: Boolean) { curtainSlow = on }
    fun curtainSlowOn(): Boolean = curtainSlow
    /** 预计算 20 张碎片带：960×55，RGB=0059 对应屏幕行（y=240+y_i+r），alpha=0064（奇数带水平翻转=fx:1） */
    @Synchronized
    private fun curtainBands(): Array<Bitmap?> {
        curtainBandsCache?.let { return it }
        val arr = arrayOfNulls<Bitmap>(20)
        try {
            val doc = motion("pm_skinship") ?: return arr
            val i59 = doc.icon("tex#001", "0059") ?: return arr
            val i64 = doc.icon("tex#001", "0064") ?: return arr
            val page = motionPageBitmap("pm_skinship", "tex#001") ?: return arr
            val pw = page.width; val ph = page.height
            val pg = IntArray(pw * ph)
            page.getPixels(pg, 0, pw, 0, 0, pw, ph)
            val l59 = i59.left.toInt(); val t59 = i59.top.toInt()
            val l64 = i64.left.toInt(); val t64 = i64.top.toInt()
            for (i in 0 until 20) {
                val top = 240 + CURTAIN_BAND_Y[i]
                val flip = (i % 2 == 1)
                val px = IntArray(960 * 55)
                for (r in 0 until 55) {
                    val sy = top + r
                    if (sy < 0 || sy >= 544) continue
                    val y64 = t64 + r
                    if (y64 < 0 || y64 >= ph) continue
                    val row59 = (t59 + sy) * pw
                    val row64 = y64 * pw
                    for (x in 0 until 960) {
                        val sx = if (flip) 959 - x else x
                        val xx64 = l64 + sx; val xx59 = l59 + x
                        if (xx64 < 0 || xx64 >= pw || xx59 < 0 || xx59 >= pw) continue
                        val a = (pg[row64 + xx64] ushr 24) and 0xFF
                        if (a > 0) px[r * 960 + x] = (a shl 24) or (pg[row59 + xx59] and 0x00FFFFFF)
                    }
                }
                val bmp = Bitmap.createBitmap(960, 55, Bitmap.Config.ARGB_8888)
                bmp.setPixels(px, 0, 960, 0, 0, 960, 55)
                arr[i] = bmp
            }
            curtainBandsCache = arr
            AppLog.i("PMEmote", "curtain bands built: 20 x 960x55 (0059 rows x 0064 alpha; odd=fx flip)")
        } catch (t: Throwable) { AppLog.w("PMEmote", "curtain bands build fail: " + t) }
        return arr
    }
    private fun curtainBandTexture(i: Int): Int {
        curtainBandTex[i]?.let { return it }
        val b = curtainBands().getOrNull(i) ?: return 0
        return try {
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            curtainBandTex[i] = id[0]
            id[0]
        } catch (t: Throwable) { AppLog.w("PMEmote", "curtain band tex fail: " + t); 0 }
    }
    /** overlay 版 PC 窗帘：顶部矩形 [0,h] 的 0059 + 前沿碎片带 */
    private fun drawCurtainOverlay(c: Canvas, prog: Float, hideMode: Boolean) {
        // R16：首 show 不应在 draw 里构建（应已 warm）；未 warm 打 warn（构建耗时会算进该帧）
        if (curtainBandsCache == null) AppLog.w("PMEmote", "curtain bands NOT warmed before draw → late build in show/hide frame!")
        val doc = motion("pm_skinship") ?: return
        val ic = doc.icon("tex#001", "0059") ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return
        val p = prog.coerceIn(0f, 1f)
        val t: Float; val h: Float
        var row = -1
        // task-42（Lead 重查数据）：mask/mask_hide 的 20 个 icon1 0064 每个**只显示 1 帧**（show: 行 i 在 t=i 出现、t=i+1 消失；hide: 行 19−i 在 t=i..i+1）；
        // 不是累积！每帧只有**前沿 1 行**：frame=floor(t+0.5)；show: frame∈0..19 → 行=frame；hide: frame∈0..19 → 行=19−frame；frame≥20 不画。
        // 视觉：show t≥19.5 无 band（full 0059）；hide 首帧 row18 覆盖 edge；hide t≥19.5 无 band（不再整屏碎片/长条）；末尾 row0 仅 t≈19 顶部 ~41px 1 帧（PC 一致）。
        if (!hideMode) {
            t = p * 20f
            h = 544f * (kotlin.math.min(t, 19f) / 19f)
            val fr = kotlin.math.floor(t + 0.5f).toInt()
            if (fr in 0..19) row = fr
        } else {
            t = (1f - p) * 20f
            h = 544f * (1f - kotlin.math.min(t, 19f) / 19f)
            val fr = kotlin.math.floor(t + 0.5f).toInt()
            if (fr in 0..19) row = 19 - fr
        }
        canvasPaint.alpha = 255
        canvasPaint.xfermode = null
        val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
        val st = ic.top.toInt().coerceIn(0, bmp.height - 1)
        val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
        val sb = (ic.top + ic.h).toInt().coerceIn(st + 1, bmp.height)
        if (h > 0.5f) {
            val rows = h.toInt().coerceIn(1, sb - st)
            c.drawBitmap(bmp, Rect(sl, st, sr, st + rows), RectF(0f, 0f, 960f, rows.toFloat()), canvasPaint)
        }
        if (row >= 0) {
            val b = curtainBands().getOrNull(row)
            if (b != null) c.drawBitmap(b, 0f, (240 + CURTAIN_BAND_Y[row]).toFloat(), canvasPaint)
        }
        val key = (if (hideMode) "h" else "s") + row + ":" + (t * 20f).toInt()
        if (key != curtainLogKey || curtainSlow) {
            curtainLogKey = key
            AppLog.i("PMEmote", "curtain overlay " + (if (hideMode) "hide" else "show") + " prog=" +
                String.format(java.util.Locale.US, "%.2f", p) + " t=" + String.format(java.util.Locale.US, "%.2f", t) +
                " h=" + String.format(java.util.Locale.US, "%.1f", h) + " band=" + (if (row < 0) "none" else row.toString()) +
                " slow=" + (if (curtainSlow) 1 else 0))
        }
    }
    /** 换装帘（GL 兜底；overlay 关闭时才走）：同 PC 逻辑——0059 顶部矩形裁剪 + 0064 碎片带纹理 */
    private fun drawSkinshipCurtain(d: MotionDoc, prog: Float, hideMode: Boolean) {
        val ic = d.icon("tex#001", "0059") ?: return
        val pg = motionPage("pm_skinship", "tex#001"); if (pg == 0) return
        val (pw, ph) = motionPageSize["pm_skinship/tex#001"] ?: (1024 to 1024)
        val p = prog.coerceIn(0f, 1f)
        val t: Float; val h: Float
        var row = -1
        if (!hideMode) {
            t = p * 20f
            h = 544f * (kotlin.math.min(t, 19f) / 19f)
            val fr = kotlin.math.floor(t + 0.5f).toInt()
            if (fr in 0..19) row = fr
        } else {
            t = (1f - p) * 20f
            h = 544f * (1f - kotlin.math.min(t, 19f) / 19f)
            val fr = kotlin.math.floor(t + 0.5f).toInt()
            if (fr in 0..19) row = 19 - fr
        }
        resetRot()
        if (h > 0.5f) {
            drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h * (h / 544f),
                0f, 0f, 960f, h, 1f, 1f, 1f, 1f)
        }
        if (row >= 0) {
            val bt = curtainBandTexture(row)
            if (bt != 0) drawQuad(bt, 960f, 55f, 0f, 0f, 960f, 55f, 0f, (240 + CURTAIN_BAND_Y[row]).toFloat(), 960f, 55f, 1f, 1f, 1f, 1f)
        }
    }

    private fun drawSkinship() {
        // task-43：预热碎片带（进房/开面板时触发；GL 线程构建一次并缓存；日志 curtain bands warm Xms）
        if (curtainWarmReq) {
            curtainWarmReq = false
            val wt0 = android.os.SystemClock.uptimeMillis()
            val hadBands = curtainBandsCache != null
            val wb = curtainBands()
            val cnt = wb.count { it != null }
            // R16：首 warm 必须真建（builtNow=1，20/20）；后 warm（已缓存）builtNow=0 近似 0ms 正常
            AppLog.i("PMEmote", "curtain bands warm " + (android.os.SystemClock.uptimeMillis() - wt0) + "ms (" + cnt + "/20; builtNow=" + (if (hadBands) 0 else 1) + ")")
            if (cnt < 20) AppLog.w("PMEmote", "curtain bands warm INCOMPLETE " + cnt + "/20")
            if (!skinUiOverlayOn) for (i in 0..19) curtainBandTexture(i)
        }
        // EX477（用户："小屋打开和关闭的平移感觉一卡一卡的"）：
        // 以前 updateSkinPan() 在**画完背景和角色之后**才算（在 drawSkinship 末尾），
        // 于是同一帧里背景用的是"上一帧的平移量"、角色用的是"这一帧的" ⇒ 两层差一帧，
        // 相对位置每帧来回错一点，看起来就是一卡一卡。
        // 挪到最前面：背景、角色、UI 全部用同一个 skinPanP。
        updateSkinPan()
        uploadSkinshipCharacterIfNeeded()
        uploadSkinshipBackgroundIfNeeded()
        // EX690：拖动人物左右 → 背景同向 0.38×（PC KeyMoveStep 1.9/5）；横向 overscan 1.12 + 夹 ±54 防露边
        val bgPanX = ((flatRoom?.dragStageX() ?: 0f) * 0.38f).coerceIn(-54f, 54f)
        if (skinBgTex > 0) {
            // PC 双轨：背景尺寸由自己的 zoom 决定，位置 = 舞台中心 + ofs.y*zoom（初值 79.08 已经在基线里）
            val bs = bgZoom
            val baseW = 960f * bs * 1.12f
            val baseH = 544f * bs
            val baseX = (960f - baseW) / 2f - 3f + skinBgDx() + bgPanX
            val baseY = (544f - baseH) / 2f + (bgOfsY - 79.08f) * bgZoom
            val cx = 480f
            val cy = 272f
            val bx = cx + (baseX - cx)
            val by = cy + (baseY - cy)
            val bw = baseW
            val bh = baseH
            drawQuad(skinBgTex, 960f, 544f, 0f, 0f, 960f, 544f,
                bx, by, bw, bh, 1f, 1f, 1f, 1f)
        } else {
        val bgName = if (skinBgNoon) "pm_skinship_bg_noon" else "pm_skinship_bg"
        val bg = motion(bgName)
        if (bg != null) {
            val k = 960f / bg.w
            val dy = (544f - bg.h * k) / 2f
            val bp = bg.parts("testBG", "stand", 0f, emptyMap())
            if (bp.isNotEmpty()) {
                // PC 双轨：背景轨自己的 zoom（0.955..1.07）绕舞台中心缩放；
                // 位置 = (ofs.y - 79.08) * zoom（舞台 px，初值 79.08 已在基线里）；房间 x 恒 0。
                val cam = bgZoom
                val k2 = k * cam
                if (cam != 1f) {
                    val shiftX = 480f * (1f - cam) / k2
                    shiftSkinParts(bp, shiftX, 0f)
                }
                // EX692：fallback（motion 背景）同样吃“换装基础横移 skinBgDx + 拖动跟随 bgPanX”，否则换装时背景不动/不同步
                val bgShiftX = (skinBgDx() + bgPanX) / k2
                if (bgShiftX != 0f) shiftSkinParts(bp, bgShiftX, 0f)
                val dy2 = (dy - 272f) * cam + 272f + (bgOfsY - 79.08f) * bgZoom
                drawMotionParts(bgName, bp, k2, dy2, 1f)
            }
        }
        }
        val d = motion("pm_skinship") ?: return
        // EX177：双缓冲 —— 本帧写到 work，帧末一次性发布（UI 线程永远读到完整的一帧）
        val work = SkinUiFrame()
        skinUiWork = work
        var panelFrame = false
        val parts = ArrayList<MotionDoc.Part>()
        fun add(obj: String, state: String, t: Float = 0f, params: Map<String, Float> = emptyMap(),
                sel: Map<String, Float> = emptyMap()) {
            if (!d.hasObject(obj)) return
            val st = if (d.stateNames(obj).contains(state)) state
                     else d.stateNames(obj).firstOrNull() ?: "normal"
            parts.addAll(d.parts(obj, st, t, params, sel))
        }
        // 按钮的 select：0/1=on、2=press(只有 icon)、3=out(只有 icon)、4=over(亮闪)、5=off(禁用)。
        // over 是 16 帧动画（t=0 高亮 huchi 0062×2 + white 0063、t=9/15 淡出、t=14 icon 淡出）。
        // ⚠ 但面板这些嵌套实例的 instanceClock 每帧被重建（拿不到真实 age，见上面 koukando_cursor 的注释），
        //   直接把 select 切到 4 只会把 over 钉在 t=0 —— 屏幕上是一块永远不消失的白斑（用户说"特效不对"）。
        // 所以按钮本体保持 on(1)，over 的"闪"由下面按 pressAge 自己采样后叠画。
        val pressAge = android.os.SystemClock.uptimeMillis() - skinBtnPressT0
        val pressing = pressAge < 280L && skinBtnPressWhich != 0
        val btSel = mapOf(
            // 用户 2026-11-12：进换装面板时 R 不要再切 state=5（那一帧白闪）；只有真正换装才进 5
            "bt_costumeselectmode" to if (skinChanging) 5f else 1f,
            "bt_skinshipmode" to if (skinChanging) 5f else 1f)
        // R/L 的 press 要跨过"切面板"那一刻：按下的 160ms 内不让 disabled 覆盖
        val pressHold = pressing
        // 换装帘：PC 的 curtain 在 UI 层**下面**（面板/L 压在帘子上），所以画在背景之后、面板之前。
        // 页面那边的 #curtain 已停用（它在 WebView 里，永远盖住 GL 面板）。
        val curtainTarget = if (skinCurtainOn) 1f else 0f   // EX668 ②b：独立于 skinChanging（hide 起点即开始上升）
        val cnow = android.os.SystemClock.uptimeMillis()
        if (curtainT0 == 0L) curtainT0 = cnow
        val cdt = ((cnow - curtainT0) / 1000f).coerceIn(0f, 0.1f)
        curtainT0 = cnow
        if (curtainProg != curtainTarget) {
            // PC override.nut:11590-11643：curtain.show 20 帧 (0.33s)、hide 21 帧 (0.35s)
            // EX-PC-align（PC changeCostume：show 20f=333.3ms / hide 21f=350ms）
            val speed = (if (curtainTarget > curtainProg) 1f / (20f / 60f) else 1f / (21f / 60f)) * (if (curtainSlow) 0.25f else 1f)
            val step = speed * cdt
            curtainProg = if (curtainTarget > curtainProg)
                (curtainProg + step).coerceAtMost(curtainTarget)
            else (curtainProg - step).coerceAtLeast(curtainTarget)
        }
        // EX165：帘子上 overlay（画在面板之下、角色之上）—— 这样角色不用再靠 setCharHidden 藏起来
        if (curtainProg > 0.002f) {
            val hideMode = curtainTarget <= 0.5f
            if (skinUiOverlayOn) { skinUiWork.curtain = curtainProg; skinUiWork.curtainHide = hideMode }
            else drawSkinshipCurtain(d, curtainProg, hideMode)
        }

        // PC setCalendarVar：koukando_visible=1 + koukando + koukando_limit 三个变量，
        // 面板自己的实例链（skinship_mode/normal → koukando_onoff → normal）就会画出「一张脸 + 刻度点」。
        // task-46 A3（PC setCalendarVar 11539-11556）：fromAdv → calendar_visible=1 / mumber=tempDay / week=tempDay%7（隐藏好感条）；
        // !fromAdv → koukando_visible=1 + koukando + koukando_limit。日历部件能否由 skinship_mode normal 的 parts 展开决定（emulator --ei fromadv 1 验证）
        val gaugeParams = if (skinFromAdv) mapOf(
            "calendar_visible" to 1f,
            "mumber" to skinCalendarDay.toFloat(),
            "week" to (skinCalendarDay % 7).toFloat()
        ) else mapOf(
            "koukando_visible" to 1f,
            "koukando" to skinLikeCur.coerceIn(0, 2).toFloat(),
            "koukando_limit" to skinLikeLimit.coerceIn(0, 2).toFloat())
        // EX270：skinship_mode/show 的统一入口（进房 + 收起换装面板都走这里）。
        // show 里有一层 `mask`（整屏黑遮罩，会闪一下），一律滤掉。
        fun addSkinPanelShow(et: Float) {
            val before = parts.size
            add("skinship_mode", "show", et, gaugeParams, btSel)
            val it2 = parts.listIterator(before)
            while (it2.hasNext()) {
                val q = it2.next()
                if (q.label == "mask" || q.srcLayer == "mask") it2.remove()
            }
        }
        // 顺序（PC 同款）：背景 → curtain（剪影/前景）→ 角色 → 模式 UI → 关闭按钮
        // PC 的 skinship 没有 curtain 那一层剪影（之前的黑影就是它），不要画
        if (skinGeoFrames != null || skinGeoPending != null) drawSkinshipGeometry()
        else drawSkinshipCharacter()
        // 注意：帘子是在**面板之前**画的（见 drawSkinshipCurtain），所以帘子拉下时面板/L 仍然压在上面 ——
        // 这正是用户要的「帘子别挡换装界面和 L 按钮」。
        // 换装面板的开合：数据自带 show（26 帧，selectwindow 668→292 滑入）与 hide（21 帧，滑回 668）。
        // PC 的时序：按 R → setVariable(state,4) 开面板 → wait 16 帧 → kickEmtMove 平移人物（override.nut:10664）。
        val animT = ((android.os.SystemClock.uptimeMillis() - skinCostumeT0) / 16.7f)
        when (skinCostumeAnim) {
            0 -> {      // 正在打开
                // EX271：PC 开面板的顺序是 state=4 → 等 16 帧 → kickEmtMove(1)
                // → `MotionPanelLayer.hide()` → `show(costume_select_mode)`（override.nut:10664-10709）。
                // 那个 hide() 播的就是 `skinship_mode/hide`（16 帧）：日历 + 好感度槽位 coord
                // **-392 → -568**，也就是**滑出屏幕左边界**。以前我们直接切换装面板，它是瞬间消失。
                val hideLen = 16f
                if (animT < hideLen) {
                    add("skinship_mode", "hide", animT, gaugeParams, btSel)
                } else {
                    panelFrame = true
                    val t2 = animT - hideLen
                    if (t2 < 26f) {
                        add("costume_select_mode", "show", t2, emptyMap(), btSel)
                        // EX272：气泡要"随面板一起出来" —— 面板窗口这一刻还在从 668 滑向 292，
                        // 气泡按同一位移平移，看起来就是贴着面板一起滑进来（展开后位移=0）。
                        skinPanelDx = if (t2 < 20f) skinPanelWindowDx(t2) else 0f
                        // 计时也锚到这里：不然气泡的 2.6 s 会有一半耗在"面板还没出来"的时候
                        if (!skinNameAnchored && t2 < 1f && skinNameIdx in 0..14) {
                            skinNameAnchored = true
                            skinNameStart = android.os.SystemClock.uptimeMillis()
                        }
                    }
                    else {
                        skinPanelDx = 0f
                        skinCostumeAnim = -1
                        // task-48 ②：open = wait16(267) + hide 16f + show 26f = 58f≈967ms（从 R 按下一刻起）
                        AppLog.i("PMEmote", "costume: open anim done (hide 16f + show 26f from costume start; total from press = wait267 + 42f≈700ms = 58f≈967ms)")
                        add("costume_select_mode", "normal", 0f, emptyMap(), btSel)
                    }
                }
            }
            1 -> {      // 正在收起
                // task-48 ②（PC 58f 排程）：wait16(267，watchdog 延迟) → kick(-1) → hide(costume_select_mode 21f) → **hide 完才** show(skinship_mode 21f)。
                // 旧实现（EX270）见 hide 内容提前空(~17f)就切 show → close 仅 ~46f；现按 PC 等满 21f（hide 末尾几帧空白与 PC 一致）。
                if (animT < 21f) {
                    panelFrame = true
                    add("costume_select_mode", "hide", animT, emptyMap(), btSel)
                } else {
                    skinCostumeAnim = -1
                    AppLog.i("PMEmote", "costume: close hide done (animT=" + String.format(java.util.Locale.US, "%.1f", animT) + "f ≈21f) → show skinship_mode start (PC: hide 21f then show 21f)")
                    if (panelEnterOnClose) {
                        skinEnterT0 = android.os.SystemClock.uptimeMillis()
                        addSkinPanelShow(0f)
                    } else {
                        add("skinship_mode", "normal", 0f, gaugeParams, btSel)
                    }
                }
            }
            else -> if (!skinCostume && skinEnterT0 > 0L &&
                // EX181：原来只判 0..350，而收起面板时 skinEnterT0 设在 **+400ms**（未来），
                // 于是收起后到 show 开始前这 400ms 什么 UI 都不画 —— R 键和好感度先"消失"再
                // 随 show 滑进来，看起来就是重绘两次/闪一下。这里改成：未来时间也走这一支，
                // et 用 coerceAtLeast(0) 停在 t=0（=刚进房间的静止画面），UI 不会空。
                (android.os.SystemClock.uptimeMillis() - skinEnterT0) in Long.MIN_VALUE..350L) {
                // PC 进房间播 skinship_mode/show（21 帧 ≈ 350ms）：
                //   calendar / koukando_onoff 从 x=-568 滑到 -392，bt（R 按钮）在 t=13..18 淡入，
                //   mask 是黑色整屏遮罩 —— 它会闪一下，这里滤掉不画。
                val rawEt = (android.os.SystemClock.uptimeMillis() - skinEnterT0) / 16.7f
                val et = rawEt.coerceIn(0f, 21f)   // 未来时间 → 停在 t=0，UI 一直在
                if (skinIntroDbg < 2) { skinIntroDbg++; AppLog.i("PMEmote", "skinship: intro show t=" + et) }
                addSkinPanelShow(et)
            } else if (skinEnterT0 > 0L && (android.os.SystemClock.uptimeMillis() - skinEnterT0) > 350L) {
                skinEnterT0 = 0L
                // task-48 ②：L 排程 = wait16(267) + hide(costume 21f) + show(skinship_mode 21f) = 58f≈967ms
                AppLog.i("PMEmote", "costume: close show done (skinship_mode show 21f done; total from press = wait267 + hide21f + show21f = 58f≈967ms)")
                add("skinship_mode", "normal", 0f, gaugeParams, btSel)
            } else if (skinCostume) {
                panelFrame = true
                // costume_select_mode 自己带窗口、15 格图标和 L 返回按钮；
                // 再画 icon_uniformNN 会多出一个居中的大图标。
                // 面板 normal 要用**推进的时钟**：getUniformNo 的 17 层是 0→15 的滚数动画，
                // t 恒 0 时永远停在 0（截图里的「獲得衣装数 0」）。
                val pt = ((android.os.SystemClock.uptimeMillis() - skinCostumeT0) / 16.7f)
                add("costume_select_mode", "normal", pt, emptyMap(), btSel)
            } else {
                // skinship_mode 自己带 bt_costumeselectmode（R），不要再叠加一个
                add("skinship_mode", "normal", 0f, gaugeParams, btSel)
            }
        }
        // 退出按钮默认隐藏；按住左下角才播 close_button/on（103 帧圆环），
        // on 走完接 decide，回到原位触发退出；松手 cancelSkinshipClose() 隐藏。
        var closeRing: List<MotionDoc.Part> = emptyList()
        var closeBtn: List<MotionDoc.Part> = emptyList()
        var closeText: List<MotionDoc.Part> = emptyList()
        var closeProg = 0f
        if (skinCloseHold) {
            // on 只有 103 帧：按住超过 1.72s 就停在最后一帧（否则环会突然消失）
            val age = ((android.os.SystemClock.uptimeMillis() - skinCloseT0) / 16.7f).coerceAtMost(103.0f)
            // 用户要求：按下那一刻就从 0° 开始转，一圈走满 103 帧（1.72s）；task-46 C：分母 102→103（PC on 103 帧）
            closeProg = (age / 103f).coerceIn(0f, 1f)
            // 环走满后 PC 播 close_button/decide（13 帧）：按钮闪一下 + 高亮放大淡出
            var decAge = if (skinCloseDecideT0 > 0L)
                ((android.os.SystemClock.uptimeMillis() - skinCloseDecideT0) / 16.7f) else -1f
            // --ei decidedbg 1：把 decide 的采样时间钉在第 3 帧（闪光最亮），方便截图看"方框"
            if (closeDecideFreeze && decAge >= 0f) decAge = 3f
            val deciding = decAge >= 0f   // 一旦进入 decide 就一直画它（直到退出），不能回退到 on 再冒细线
            val allClose = if (deciding) d.parts("close_button", "decide", decAge)
                           else d.parts("close_button", "on", age.coerceAtLeast(0.1f))
            // 环：只取子层位置（细线素材 0096/0093 由 drawCloseRing 自己摆）
            if (!deciding) closeRing = allClose.filter { it.label == "ring" || it.label == "ringl" }
            // 文字与按钮分开，按「环 → 按钮 → 文字」的层序画（以前文字被按钮盖住）
            closeBtn = if (deciding) allClose.filter { it.label != "ring" && it.label != "ringl" && it.label != "setsumei" }
                       else allClose.filter { it.label == "batsu_button" }
            closeText = allClose.filter { it.label == "setsumei" }
            // 2026-11-09（⑥）：decide 的 "方框" 排查 —— 打一次各层的 bm / 实际混合 / 透明度
            if (deciding && closeDbg++ < 2) {
                AppLog.i("PMEmote", "close decide parts " + closeBtn.joinToString(",") {
                    it.label + "/" + it.icon + "/bm" + it.bm + "→" + blendFor(it) + "/opa" + (it.opa * 255f).toInt()
                })
            }
            if (closeBtn.isNotEmpty() || closeText.isNotEmpty()) {
                // 只按 X 的 bbox 中心对齐；不要用整体中心，否则「抜ける」出现时 X 会被推上去。
                var ccx = SKIN_CLOSE_X; var ccy = SKIN_CLOSE_Y
                // 参考中心只按 X 按钮算（decide 时 closeBtn 里还有更大的 hilight，不能拿它当基准）
                val btnRef = allClose.filter { it.label == "batsu_button" }.ifEmpty { closeBtn }
                if (btnRef.isNotEmpty()) {
                    val br = skinPartsRect(d, btnRef)
                    if (br != null) { ccx = br[0] + br[2] / 2f; ccy = br[1] + br[3] / 2f }
                    else {
                        var sx = 0f; var sy = 0f
                        for (q in btnRef) { sx += q.cx; sy += q.cy }
                        ccx = sx / btnRef.size; ccy = sy / btnRef.size
                    }
                }
                // 2026-11-09（用户反馈“退出按钮不在环正中心，差几个像素”）：实测环心 = 屏幕 (177.5, 974.5)，
                // 而 X 按 bbox 对齐到 SKIN_CLOSE(179.2, 975.0) —— 图标自身留白左右不对称，视觉中心偏右约 3px。
                // 这里给 X 和文字一个小的经验修正（环本身在正中，不动）。
                val dx = SKIN_CLOSE_X - ccx + SKIN_CLOSE_FIX_X
                val dy = SKIN_CLOSE_Y - ccy + SKIN_CLOSE_FIX_Y
                shiftSkinParts(closeBtn, dx, dy)
                shiftSkinParts(closeText, dx, dy)
                shiftSkinParts(closeRing, dx, dy)
            }
        }
        // 衣装计数：getUniformNo 的 0→15 滚数实例接不上 number 变量，这里隐藏数据数字层，
        // 按同一包围盒自绘「15」（PC allSeen 时 cosCt=15；DLC 未判）。
        var countRect: FloatArray? = null
        // 2026-11-09（交叉检查 A-2）：收起动画（skinCostumeAnim==1）时 skinCostume 已是 false，
        // 原来不摘数据的滚数层 ⇒ hide 的 21 帧里「獲得衣装数」掉回 0。这里覆盖收起期。
        if (skinCostume || skinCostumeAnim == 1) {
            // 数字层图标是 0040..0055（0..5 的滚数），按图标认，不依赖 srcLayer。
            val countParts = parts.filter { it.icon.length == 4 && it.icon >= "0040" && it.icon <= "0055" }
            if (countParts.isNotEmpty()) {
                countRect = skinPartsRect(d, countParts)
                parts.removeAll(countParts)
            }
        }
        if (skinAffDbg < 3) {
            val g2 = parts.filter { it.icon == "0101" || it.icon == "0100" || it.icon == "0098" || it.label == "koukando_base" }
            skinAffDbg++
            AppLog.i("PMEmote", "aff parts n=" + g2.size + " / all=" + parts.size + " " + g2.joinToString(",") {
                it.label + "/" + it.icon + "/" + it.tex + "@" + it.cx.toInt() + "," + it.cy.toInt() +
                    " clip=" + (it.clip?.joinToString(",") ?: "-") + " opa=" + it.opa
            })
        }
        // 选中表情的蓝框（koukando_cursor）：切换时闪一次、30 帧淡出。
        // 实例时钟会被面板每帧重建，拿不到真实 age ⇒ 用"上次切脸时刻"自己算淡出。
        val cursorAge = ((android.os.SystemClock.uptimeMillis() - skinLikeT0) / 16.7f)
        if (cursorAge > 30f) parts.removeAll { it.label == "koukando_cursor" }
        else {
            val k = (1f - cursorAge / 30f).coerceIn(0f, 1f)
            for (q in parts) if (q.label == "koukando_cursor") q.opa = q.opa * k
        }
        // R/L 按下：**整条 over 状态**（icon1 + huchi×2 + white）替换按钮本体播放。
        // 数据里 over 是 16 帧动画：icon1 在 t=14 淡出（R 的 icon=0019、L 的 icon=0018），
        // huchi 在 t=9/15 淡出、white 在 t=9 淡出。只叠 huchi/white 的话 R/L 看起来一模一样，
        // 所以这里把原按钮从 parts 里摘掉，再按 pressAge 画整条 over（含自己的 icon）。
        val btnCx = when (skinBtnPressWhich) { 1 -> 900f; 2 -> 60f; else -> 0f }
        // 按下期间 + 结束后 900ms 内，按 **icon** 摘掉 R/L 本体（0019=R、0018=L）。
        // 之前按坐标摘会把换装面板右列衣服一起删掉；而只摘 pressing 那 280ms 又会让 R 在
        // press 结束到面板打开之间重新以 255 弹出来一帧（就是那下"白闪"）。
        val btnAge = android.os.SystemClock.uptimeMillis() - skinBtnPressT0
        if (skinBtnPressWhich != 0 && btnAge in 0L..900L) {
            parts.removeAll { it.icon == "0019" || it.icon == "0018" }
        }
        // EX270 调试（--ei affmove 1）：收起换装面板后 2.5s 内逐帧打印好感度块的真实落点。
        // 目的：回答"它到底是直接画在终点，还是从左滑进来" —— 截图 250ms 一张抓不到 350ms 内的滑动。
        if (affMoveDbg && skinCostumeT0 > 0L) {   // EX271：开面板（滑出）与收起（滑入）都打
            val age = android.os.SystemClock.uptimeMillis() - skinCostumeT0
            if (age in 0L..2500L) {
                val g = parts.filter { it.cx < 320f }
                AppLog.i("PMEmote", "affmove age=" + age + " anim=" + skinCostumeAnim +
                    " costume=" + skinCostume + " enterT0=" + skinEnterT0 + " tier=" + skinLikeCur +
                    " all=" + parts.size + " left=" + g.size + " " +
                    g.take(8).joinToString(" | ") {
                        "[" + it.label + "|" + it.icon + "|" + it.srcLayer + "@" + it.cx.toInt() + "," + it.cy.toInt() + " opa=" + (it.opa * 255f).toInt() + "]"
                    })
            }
        }
        if (parts.isNotEmpty()) {
            // EX165：**所有**房间 UI（面板帧 + 房间态 R 按钮/好感度）都交给 overlay 画在角色之上；
            // overlay 关掉时退回 GL（保留可回退路径）
            if (skinUiOverlayOn) skinUiWork.parts = ArrayList(parts)
            else drawMotionParts("pm_skinship", parts, 1f, 0f, 1f)
        }
        if (overDbg && !pressing) {
            val o2 = d.parts("bt_costumeselectmode", "over", 1f)
            shiftSkinParts(o2, 900f - 480f, 276f - 272f)
            if (skinUiOverlayOn) skinUiWork.over = o2 else drawMotionParts("pm_skinship", o2, 1f, 0f, 1f)
        }
        if (pressing) {
            val obj = if (skinBtnPressWhich == 1) "bt_costumeselectmode" else "bt_skinshipmode"
            val ag = (pressAge / 16.7f).coerceIn(0f, 15.9f)
            val over = d.parts(obj, "over", ag)
            // 2026-11-09（④）：一次按下打一行，用来确认 over 各层的 fx（R 的 huchi/white 应为 1）
            if (over.isNotEmpty() && pressDbg++ < 2) {
                AppLog.i("PMEmote", "btn over " + obj + " ag=" + ag.toInt() + " " + over.joinToString(",") {
                    it.label + "/" + it.icon + "/fx" + (if (it.flipX) 1 else 0) + "/opa" + (it.opa * 255f).toInt()
                })
            }
            if (over.isNotEmpty()) {
                shiftSkinParts(over, btnCx - 480f, 276f - 272f)
                // EX182：**不再镜像 R 的 over** —— icon 0019 本身就是 R 按钮（右侧箭头），
                // 镜像会把箭头翻成向左（截图里就是「«」），成了 L 的样子。
                // EX149/EX165：over 一律交给 overlay（GL 在角色下面，画了看不见）
                if (skinUiOverlayOn) skinUiWork.over = over
                else drawMotionParts("pm_skinship", over, 1f, 0f, 1f)
            }
        }
        // EX167：退出环 + X + 「抜ける」也搬到 overlay（GL 在角色下面，腿/裙可能压住）
        if (skinCloseHold && closeRing.isNotEmpty()) {
            if (skinUiOverlayOn) skinUiWork.ring = closeProg else drawCloseRing(d, closeRing, closeProg)
        }
        if (closeBtn.isNotEmpty()) {
            if (skinUiOverlayOn) skinUiWork.closeBtn = closeBtn else drawMotionParts("pm_skinship", closeBtn, 1f, 0f, 1f)
        }
        if (closeText.isNotEmpty()) {
            if (skinUiOverlayOn) skinUiWork.closeText = closeText else drawMotionParts("pm_skinship", closeText, 1f, 0f, 1f)
        }
        if (countRect != null) {
            if (panelFrame && skinUiOverlayOn) skinUiWork.countRect = countRect
            else {
                val s = "15"
                val tw = textWidth(s)
                val cx = countRect[0] + countRect[2] / 2f
                val cy = countRect[1] + countRect[3] / 2f
                drawTextRun(fontCodes, "textfont24", s, cx - tw / 2f, cy - 12f, 0.16f, 0.16f, 0.20f)
            }
        }
        // ---- 面板之上的附件（PC 同款显示顺序：好感度条 → 换装名 → 触摸特效）----
        // 好感度组件已由 skinship_mode 面板自己的实例链画出（gaugeParams），不再单独叠加
        // L 按钮（bt_skinshipmode）要等面板完全弹出才出现：数据 show 里它 t=18 才淡入，
        // 但如果 show 状态被跳过（例如 anim 已经结束）就会一按 R 就冒出 L —— 这里兜一道时间闸。
        if (skinCostume) {
            val openMs0 = android.os.SystemClock.uptimeMillis() - skinCostumeT0
            // EX271：开面板的头 16 帧在播 `skinship_mode/hide`（好感度正滑出屏幕），
            // 这段**不能**按"L 还没出来"把左侧件摘掉，否则滑出又退化成瞬间消失。
            val hidePhase = skinCostumeAnim == 0 && animT < 16f
            // 嵌套实例里 L 的部件 label 是 icon1（不是 bt），按**位置**过滤更稳：L 在舞台左侧 ~60
            if (!hidePhase && openMs0 < 460L) parts.removeAll { it.cx < 220f }
        }
        // 选中框要等面板 show 动画播完（PC 是面板展开后才画）才出现
        val panelOpenMs = android.os.SystemClock.uptimeMillis() - skinCostumeT0
        if (skinCostume && skinCostumeAnim < 0 && panelOpenMs > 460L) {
            if (panelFrame && skinUiOverlayOn) skinUiWork.frameOn = true else drawSelectFrame(d)
        }
        // 气泡仍在**页面**画：GL 层在 WebView 角色下面，画在这里会被人物挡住（实测只露出白边）
        drawSkinshipUniformName(d)
        if (fxOfficial) {
            // EX665：官方运行时 —— touch_effect + swipe_release_effect 一次求值（sprite 走 parts/occ/zcc；粒子走 prt/child 寿命）
            val fxDraws = fxRt.frame()
            if (skinUiOverlayOn) work.fxDraws = fxDraws
            else if (fxDraws.isNotEmpty()) drawFxDrawsGl(fxDraws)
        } else {
            // 旧近似 A/B（--ei fx2 0）：3×20 全星 + overlay 手写曲线
            drawSkinshipTouchFx(d)
            updateSwipeFx(d)
            // EX224：星屑状态只有一份 —— overlay 开就拍快照给 overlay 画，否则由 drawSkinshipTouchFx 在 GL 里画
            if (skinUiOverlayOn) stepSkinParticlesOnly()
        }
        // 整帧写完才发布快照（原子引用赋值）
        if (skinUiOverlayOn) {
            skinUi = work
            // ①②：只有内容真的变了才让 overlay 重绘（取代以前的无条件 invalidate）
            kickSkinUiIfChanged(work)
        }
    }

    private fun hitObj(d: MotionDoc, obj: String, state: String, x: Float, y: Float): Boolean {
        if (!d.hasObject(obj)) return false
        val st = if (d.stateNames(obj).contains(state)) state else d.stateNames(obj).firstOrNull() ?: "normal"
        return d.areaBoxes(obj, st, 0f, emptyMap()).any { x in it.x..(it.x + it.w) && y in it.y..(it.y + it.h) }
    }

    /** 左下角长按退出的命中区（MainActivity 长按 700ms 才真退） */
    fun skinshipCloseHit(x: Float, y: Float): Boolean =
        x in (SKIN_CLOSE_X - 60f)..(SKIN_CLOSE_X + 60f) &&
        y in (SKIN_CLOSE_Y - 45f)..(SKIN_CLOSE_Y + 45f)

    /** 左上角三张数据脸：返回 0/1/2，命中不到返回 null。 */
    /**
     * 好感度三个槽位（数据坐标）：`好感度調節/normal` 的脸在 koukando=0/1/2 时
     * 落在 coord x = -54 / 0 / +54，整条实例在 skinship_mode 里是 (-392,-204)，
     * 相对物件中心 (480,272) ⇒ 舞台 (34,68) / (88,68) / (142,68)。
     */
    fun skinshipTierHit(x: Float, y: Float): Int? {
        for (i in 0..2) {
            val cx = SKIN_GAUGE_X + (i - 1) * 54f
            if (kotlin.math.abs(x - cx) <= 26f && kotlin.math.abs(y - SKIN_GAUGE_Y) <= 30f) return i
        }
        return null
    }

    /** 返回 "close" / "tier" / "costume" / "skinship" / "uniform:N" / null */
    fun skinshipHit(x: Float, y: Float): String? {
        val d = motion("pm_skinship") ?: return null
        if (skinshipCloseHit(x, y)) return "close"
        // 2026-11-09（交叉检查 A-3）：收起动画那 350ms 里动画层还压在原位置，
        // 这时点右侧会被判成 costume（"开面板"）⇒ 面板刚关又被打开，看起来就是"点了取消却还在"。
        if (skinCostumeAnim == 1) return null
        // EX271：刚按 R 的头 ~287ms 在播 skinship_mode/hide（换装面板还没出来）——
        // 这段时间按静态坐标会误判成点中格子，直接吞掉。
        if (skinCostumeAnim == 0 && (android.os.SystemClock.uptimeMillis() - skinCostumeT0) < 287L) return null
        skinshipTierHit(x, y)?.let { return "tier:" + it }
        if (skinCostume) {
            if (hitObj(d, "bt_skinshipmode", "on", x, y)) return "skinship"
            // 平板实测 costume 页左侧 L 在 stage x≈34
            // 2026-11-03 量：L 按钮白色部分占 stage x≈14..101、y≈238..310（含 L 标到 y≈320）
            if (x < 150f && y in 180f..350f) return "skinship"
            for (i in 1..15) {
                if (hitObj(d, skinIcon(i), "icon", x, y)) return "uniform:" + i
            }
            // 2026-11-04 重新标定（4 件路线、2000×1200、面板完全展开后截图）：
            // 5×3 格中心 screen x≈1330/1470/1610/1750/1890、y≈567/688/810；
            // screen→stage 约 ÷2.083 ⇒ 中心 stage x≈638/706/773/840/907、y≈272/330/389，
            // 格距 67×58、左上角 (604,243)。旧值 (500..770 / 120..365) 偏左上，点视觉第 2 格会返回 uniform:9。
            // 格子按数据算：selectwindow(292,60)+(-130,-56) 起步，间距 69×75，中心 (642,276)
            if (x in 600f..980f && y in 232f..470f) {
                val col = Math.round((x - 642f) / 69f).coerceIn(0, 4)
                val row = Math.round((y - 276f) / 75f).coerceIn(0, 2)
                return "uniform:" + (row * 5 + col + 1)
            }
        } else {
            if (hitObj(d, "bt_costumeselectmode", "on", x, y)) return "costume"
            // 2026-11-03 重新量：平板 2000×1200、1:1 渲染下，R 按钮的白色图标+箭头占
            // 屏幕 x 1787..1968 / y 550..699 ⇒ stage x≈858..945、y≈248..320（圆底更宽、R 标到 y≈340）。
            // 旧值 650..820 偏左约 100 个舞台单位，用户反馈「点不到」。
            if (x in 800f..960f && y in 210f..350f) return "costume"
        }
        return null
    }

    /** pm_saveload 顶部 L/R 翻页：返回 -1 / +1 / 0。坐标按面板数据顶部条 */
    fun saveLoadPageHit(x: Float, y: Float): Int {
        if (!saveLoadOpen()) return 0
        // EX338（用户："翻页功能完成，点 L/R 翻页"）：区间按**画面上实际的 L / R 按钮**放宽：
        // 顶部条 y≈10..90；L 在 x≈40..130、R 在 x≈215..320（实测截图换算）。
        if (y < 8f || y > 92f) return 0
        // EX563（用户：「L/R 点击翻页的判断范围太长，延展到了左侧空白区」）：
        // 以前 `x <= 132` / `x >= 215` 是**半开射线**，屏幕左半边、右半边全算翻页。
        // 现在只认按钮本身的矩形（实测 L≈40..132、R≈215..320，y 也是按钮条 8..92）。
        return when {
            x >= 40f && x <= 132f -> -1
            x >= 215f && x <= 320f -> 1
            else -> 0
        }
    }

    /**
     * EX338：LOAD/SAVE 面板的**横滑翻页**（与 EXTRA 的 ALBUM 同一套手感）：
     * 阈值 120 舞台 px、按住 ≤120 帧（2 s），**手指往右甩 = 上一页**（FlickControl，见 [extraSwipe] 的注释）。
     */
    fun saveLoadSwipe(x0: Float, y0: Float, x1: Float, y1: Float, holdFrames: Int): Int {
        if (!saveLoadOpen()) return 0
        val dx = x1 - x0
        // EX342（用户："滑动判断阈值调小一点"）：120 → **80** 舞台 px（约 1/12 屏宽），更好触发。
        if (kotlin.math.abs(dx) < 80f) return 0
        if (holdFrames > 120) {
            AppLog.i("Plamemo", "load panel: swipe ignored (hold=" + holdFrames + "f > 120f)")
            return 0
        }
        val dir = if (dx > 0f) -1 else 1
        AppLog.i("Plamemo", "load panel: swipe dx=" + f1(dx) + " → page " + (if (dir > 0) "next" else "prev"))
        return dir
    }

    fun extraHit(x: Float, y: Float): String? {
        if (!extraIsOpen()) return null
        if (extraCgTex > 0 || extraCgPending != null) return "cg"
        // ① DIARY 正文页整屏盖住 MEMORY：正文页上没有格子可点，只有翻篇（甩动/方向键）与关闭。
        //    **关闭的正式入口原版只有取消键**：pm_extra_diary 的 motioninfo 唯一按钮是
        //    {"bind":"B","exp":"shutDown()","name":"cancel"}（`pm_extra_diary.json` → motioninfo[5]）
        //    ⇒ 「点左侧关闭」是**移动端按用户要求新增的交互**（原版没有这个入口，EX31 用户第 5 条）。
        //    复用已有的 `diary/hide`（31 帧淡出，见 startDiaryHide），不新造动画。
        //    命中区用**数据矩形**：与页面板"整条左列都是收起区"同一条判据（四行矩形的右边缘），
        //    不是手写坐标 —— 见下面 extraTab >= 0 的那段（同一行代码）。
        if (diaryIdx >= 0) {
            if (diaryHideT0 > 0L) return null            // 关闭动画里再点没意义（幂等，由 startDiaryHide 保证）
            val rows = extraTabRowRects()
            if (rows.isNotEmpty()) {
                val stripRight = rows.maxOf { it[0] + it[2] }
                if (x <= stripRight) return "diary-leftclose"
            }
            return null
        }
        // ALBUM 顶部「L ◀ 01/10 ▶ R」两侧按钮：面板是预渲染胶囊，没有可点的数据部件，
        // 这里按胶囊的实际位置补两个命中区（和滑动/键盘走同一个 extraNav）。
        if (extraTab == 0) {
            // 平板实测（2000×1200）：胶囊 L 在 stage x≈216、R≈350，y≈36；
            // 旧值 55..125 / 185..265 偏左，根本点不到。
            // 用户要求命中区再放大一点；视觉胶囊仍是原图
            if (y in 8f..82f) {
                if (x in 145f..290f) return "album-prev"
                if (x in 360f..505f) return "album-next"
            }
        }
        // MUSIC 顶部三个 repeat 图标：分别选 1/2/3；点当前图标 = 回 0（不循环）。
        // **必须排在左侧四行之前**：repeat 图标在 `list_lay` 顶部，和左侧标签条的命中区有重叠，
        // 以前排在 rows 后面，点图标会先被 `tab:N` 吃掉（用户反馈"完全点不到"）。
        if (extraTab == 1) {
            val rr = musicRepeatRects()
            for (i in rr.indices) {
                val r = rr[i]
                if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3])
                    return "music-repeat:" + (i + 1)
            }
        }
        // ② 左侧四行**两种状态下都要能点**：页面板是和标签板合成一帧画出来的
        //    （`mbase` 默认开），所以进了页面之后左列仍然在画面上、仍然是切页入口。
        val rows = extraTabRowRects()
        for (i in rows.indices) {
            val r = rows[i]
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return "tab:$i"
        }
        // 页面开着时，**整条左列**（四行之外、行下方的空白也算）都是"收起"区：
        // 阈值取四行矩形的右边缘（数据），不是手写坐标。
        if (extraTab >= 0 && rows.isNotEmpty()) {
            val stripRight = rows.maxOf { it[0] + it[2] }
            if (x <= stripRight) return "leftclose"
        }
        if (extraTab < 0) return null
        // ③ 格子
        val cells = extraCellRects()
        for (i in cells.indices) {
            val r = cells[i]
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return "cell:$i"
        }
        return null
    }

    /**
     * 当前页第 i 格对应的**绝对条目下标**（清单里的下标，0 基）：
     *   album  → 第 (页码 × 格数 + i) 组；music / memory → 滚动偏移 + i；movie → i
     */
    fun extraItemIndex(i: Int): Int {
        val tab = extraTab
        if (tab < 0) return -1
        val per = maxOf(1, extraCellRects().size)
        return when (tab) {
            0 -> screenParam * per + i
            1, 3 -> screenParam + i
            2 -> i
            else -> -1
        }
    }

    // ---------------- 「标记已看」：写 setArraySystemFlag 的位图（EX27）----------------
    //
    // 角标（`bt_NN::new` / `bt_NN::unread`）是**每帧现算**的（[extraPanelVars] L3425/3537/3578），
    // 判据 = `getArraySystemFlag(name, 绝对下标, 1)`。脚本在三个时刻写这些位：
    //   · ALBUM 打开 CG     —— `setArraySystemFlag("album", n, 1, 1)`（override.nut:3576，n = 绝对下标）
    //   · MOVIE 开始播影片  —— `setArraySystemFlag("movie", _no, 1, 1)`（override.nut:5263）
    //   · DIARY 打开正文    —— `setArraySystemFlag("diary", m_page, 1, 1)`（override.nut:5950）
    // 关 CG 之后**不用**再补：位是这个函数写进 `Flow.sys` 的，下一帧 `arrayFlag()` 就返回 1，
    // 角标自己就 0 了（脚本 3588 那段批量补标，是因为它一次能翻看多张 —— 我们是单张打开）。

    /**
     * 宿主调用入口：把 `name` 的第 [index] 条（**绝对下标**）标记为已看 —— 内部调
     * [Flow.setSysArrayFlag]（公式 = override.nut:7255-7263，读侧 [arrayFlag]）。
     * 返回写入的下标（-1 = 没写）。打一行 `mark seen …` 日志，带字段名、前后值、位值，
     * 方便验收时直接从 logcat 取数。
     */
    fun markSeenAt(name: String, index: Int): Int {
        if (index < 0) return -1
        val field = "%s_%02d".format(name, index / 32)
        val key = "sys_" + field
        val old = (Flow.sys[key] ?: 0.0).toInt()
        val nv = Flow.setSysArrayFlag(name, index, 1, 1)
        if (nv < 0) return -1
        val bit = index % 32
        AppLog.i("Plamemo", "mark seen " + name + " idx=" + index +
                " " + key + " " + old + "→" + nv +
                " bit" + bit + "=" + ((nv shr bit) and 1) +
                "（setArraySystemFlag(name,index,1,1)）")
        return index
    }

    /**
     * 当前页第 [cell] 格 → 对应位图条目：内部用 [extraItemIndex] 换算绝对下标（不另算），
     * 再按当前页选位图名（0=album / 2=movie / 3=diary；1=MUSIC 没有 NEW 语义，返回 -1）。
     */
    fun markExtraSeen(cell: Int): Int {
        val name = when (extraTab) {
            0 -> "album"
            2 -> "movie"
            3 -> "diary"
            else -> return -1
        }
        return markSeenAt(name, extraItemIndex(cell))
    }

    /**
     * 当前页第 i 格对应的内容名（**全部来自 config 包**，渲染器不存清单）：
     *   album  → `cgmode` 第 (页码×格数 + i) 组里第一个**已解锁**变体（小写文件名，未解锁返回 null）
     *   music  → `musicmode` 第 (列表偏移 + i) 首
     *   movie  → `moviemode` 第 i 部
     *   memory → `replaymode` 第 (列表偏移 + i) 条的 txt 名
     */
    fun extraItemName(i: Int): String? {
        val tab = extraTab
        if (tab < 0) return null
        val k = extraItemIndex(i)
        return when (tab) {
            0 -> {
                val grp = configGroups("cgmode").getOrNull(k) ?: return null
                grp.firstOrNull { Flow.readed.contains(it.lowercase()) }
            }
            1 -> configList("musicmode").getOrNull(k)
            2 -> configList("moviemode").getOrNull(k)
            3 -> configGroups("replaymode").getOrNull(k)?.firstOrNull()
            else -> null
        }
    }

    // ---------------- DIARY 正文页（`pm_extra_diary`，MILESTONE 4）----------------
    //
    // 数据（`assets/motion/pm_extra_diary/pm_extra_diary.json`）：
    //   · 对象 `diary` 的稳态是 `normal`（lastTime=1）：`base` = tex#000/0000 **960×544 整屏底**
    //     （source.tex#000.icon.0000 的 width/height = 960/544，origin 480/272）、
    //     `info` = tex#001/0001 360×31 @coord(0,244)、`left_lay` 里的 type=3 子层 `left_page`
    //     写着 `src:"page"` / `icon:"text_base"` ⇒ **正文由 `page` 对象画**。
    //   · 对象 `page`：`text` 与 `text_base` 都 `lastTime=82`，参数表
    //     `{"id":"text_base","division":81,"rangeBegin":0,"rangeEnd":81}`（`text` 的 id 叫 `test`）。
    //     `text_base` 的 layer `text`：帧 **t=0 是空 content**，t=1..81 = 81 篇正文的**图集帧**
    //     （t=1 `tex#002/0003`、t=2 `tex#004/0014`、t=3 `tex#002/0015` …；`tex#002` 66 张 + `tex#004` 15 张 = 81）；
    //     另有一层 `capa01_02`：每篇的小标题（`tex#003` 81 张，coord −16,180）。
    //   · 脚本侧同一个数：`_panel.setVariable("text_base", this.m_page + 1)`（override.nut:5775 / 5916）
    //     ⇒ **第 N 篇（0 基）= 参数 `text_base` = N+1**。这就是"把 N+1 当帧号"的出处；
    //     本渲染器只是把该参数喂给 `parts()`，**不自己排版任何文字**（文本引擎不在本轮范围）。

    /** 正文总篇数：取 `page/text_base` 的 lastTime−1（=81），并与 `replaymode` 的条数取小（两边都是 81） */
    private fun diaryTotal(): Int {
        val d = motion("pm_extra_diary") ?: return 0
        val byFrames = d.stateLastTime("page", "text_base").toInt() - 1
        val byCfg = configGroups("replaymode").size
        val n = if (byCfg > 0) minOf(byFrames, byCfg) else byFrames
        if (diaryDbg == 0) {
            AppLog.i("Plamemo", "diary: total frames=" + byFrames + " cfg=" + byCfg +
                    " → " + n + " (page/text_base lastTime=" + d.stateLastTime("page", "text_base") + ")")
        }
        return maxOf(0, n)
    }

    /**
     * 打开第 i 篇（0 基）。返回 false = 不在 MEMORY 页 / 下标越界 / 资产缺失。
     * 调用方（MainActivity）负责 13 帧防误触与替换的日志。
     */
    fun extraDiaryOpen(i: Int): Boolean {
        if (extraTab != 3) return false          // 正文只挂在 MEMORY（左侧第 4 行 DIARY）上
        // EX28-①：正在播 `diary/hide` 的 31 帧里不接受"再开一篇"（那会让 hide 淡掉的是新页，且 diaryIdx 被改写）
        if (diaryHideT0 > 0L) {
            AppLog.i("Plamemo", "diary: 关闭动画进行中 → 忽略 open idx=" + i)
            return false
        }
        // 脚本 `showDiary(n)`：13 帧 sync 之后 **先判 `isCgOpen(n)`，没解锁直接 return**（override.nut L5626-5628）。
        // 不判的话，画面上"空着的格子"（未解锁 ⇒ type/comment/unread 都是 0）点进去照样能看到正文 —— 用户实机就是这么发现的。
        if (!isMemoryEntryOpen(i)) {
            AppLog.i("Plamemo", "diary: idx=" + i + " 未解锁 → 不打开（脚本 showDiary 的 isCgOpen 分支）")
            return false
        }
        val total = diaryTotal()
        if (total <= 0) {
            AppLog.i("Plamemo", "diary: pm_extra_diary/page 取不到帧数 → 不打开")
            return false
        }
        diaryIdx = i.coerceIn(0, total - 1)
        diaryShowT0 = android.os.SystemClock.uptimeMillis()   // EX22-②：进场播 `diary/show`(31 帧) 再落 normal
        // 进正文页 = 重建正文面板（脚本 `openMenuPanel("pm_extra_diary", motion="show")`，
        // override.nut:6761-6765）⇒ 实例时钟清零，正文页里的过渡动作从头播。
        motion("pm_extra_diary")?.resetInstances()
        // 进正文页即把 `diary` 未读位清掉（`setArraySystemFlag("diary", m_page, 1, 1)`，override.nut L5950）
        diarySeen.add(diaryIdx)
        // EX27：真的写位图（`sys_diary_NN` 的第 diaryIdx 位）—— 脚本 L5950 是 `checkAllRead()`
        // 的第一句，打开正文就置位；MEMORY 的 `bt_NN::unread` 下一帧现算 ⇒ 返回时未读标记就没了。
        markSeenAt("diary", diaryIdx)
        diaryDbg = 1                             // 让 drawDiaryPage 打一行
        AppLog.i("Plamemo", "diary: open idx=" + diaryIdx + "/" + total +
                " frame=t=" + (diaryIdx + 1) +
                " txt=" + (configGroups("replaymode").getOrNull(diaryIdx)?.firstOrNull() ?: "<none>"))
        return true
    }

    /**
     * 正文页「点左侧 → 关闭」（EX31，用户第 5 条）。**原版没有这个入口**：pm_extra_diary 的
     * motioninfo 里只有一个按钮 {"bind":"B","exp":"shutDown()","name":"cancel"}（数据 motioninfo[5]），
     * 即原版只能用取消键关。这里复用脚本 shutDown() 的那条动画（override.nut:5937-5944
     * → setMotion("hide")，数据 diary/hide lastTime=31），不新造。
     * 返回 "diary-hide" / "busy" / null，与 [extraBack] 的返回词同一套（MainActivity 直接复用分支）。
     */
    fun extraDiaryClose(via: String): String? {
        if (diaryIdx < 0) return null
        if (diaryHideT0 > 0L) {
            AppLog.i("Plamemo", "diary: 关闭动画中再点左侧（" + via + "）→ 幂等忽略")
            return "busy"
        }
        startDiaryHide()
        AppLog.i("Plamemo", "extra: diary " + via + " 点左侧 → 关闭（原版只有取消键，移动端新增入口）")
        return "diary-hide"
    }

    /** 只在 GL 线程调用（[drawScreen] 的 pm_extra_memory 分支之后） */
    private var diaryShowT0 = 0L

    // ---------------- DIARY 正文页的出场（EX28-①）----------------
    //
    // 数据（`assets/motion/pm_extra_diary/pm_extra_diary.json` → `object.diary.motion.hide`，lastTime=31）：
    //   · `base`  = tex#000/0000，960×544 整屏底；frameList `t=0 icon 0000` / `t=15 同` /
    //                `t=30 opa:0` ⇒ **16..30 帧把整屏淡掉**，露出下面 MEMORY 的 21 格；
    //   · `info`  = tex#001/0001，360×31 @coord(0,244)，同样 t=15 满、t=30 `opa:0`；
    //   · `left_lay`（coord 2,4）**不动**；它的子实例 `left_page`（src `page` / icon `text_base`）
    //     在 t=0 有内容、t=15 写 `opa:0` ⇒ 正文图集帧在 0..15 帧先淡出（比底板早半拍）。
    //   · 脚本侧同一件事：`shutDown()` → `setMotion("hide")`（ReplayModeFunction.shutDown，
    //     由 override.nut:5937 的 DIARY `shutDown` 调用；m_playing 语义见 L5752-5758）。
    // ⇒ 关闭必须**逐帧播完 31 帧**，期间 `diaryIdx` 保留（正文还在画，只是 opa 在掉），播完才清。
    @Volatile private var diaryHideT0 = 0L      // 0 = 不在关闭动画里
    private var diaryHideF0 = 0                 // 起播时的 [frameCount]
    @Volatile private var diaryHideDoneFrames = 0

    // ---------------- DIARY 正文页的"翻篇"（EX31：用户报的第 2/3 条）----------------
    //
    // 数据（Android/assets_lite/motion/pm_extra_diary/pm_extra_diary.json → object.diary.motion）：
    //   · next（lastTime=16）：left_lay(2,4) 下挂 page/text_base 实例 = 底下的**新页**；
    //     第二个 left_lay(2,4) 下挂 left_mesh（tex#000/0002 的 mesh.bp 逐帧变形）+ page/text 实例 =
    //     **被翻走的那张纸**；right_lay(437,2) 下挂 right_mesh（同样逐帧变形）。
    //   · prev（lastTime=16）：同结构，left_lay 的 coord(2,0)、right_lay(434,7)，keyframe 在 t=0；
    //   · normal（lastTime=1）：只有 base / info / 一个 left_lay（= page/text_base，底下的当前页）。
    // 脚本（work/script_src/override.nut）：
    //   · toPrev()（L5907-5920）：setMotion("prev") → setVariable("text_base", m_page+1)（新页）
    //     + setVariable("text", m_page_old+1)（被翻走的旧页）→ m_playing = true；
    //   · toNext()（L5922-5935）：setMotion("next") → setVariable("textbase", ...) + ("rext", ...)
    //     —— 这两个名字少了/多了下划线，数据里没有同名实例 ⇒ **原版 next 这条是空写**（原版 bug）；
    //     我们按 toPrev 的字段名对称处理（text_base = 新页、text = 旧页），并在 §4 记进不知道清单。
    //   · 播完由 onStop → Init2()（L5750-5758）清 m_playing 并 setMotion("normal")。
    // ⇒ 时长为**数据的 lastTime**（16），用 frameCount 数帧；墙钟只做兜底。
    @Volatile private var diaryNavState: String? = null   // "next" / "prev"；null = 不在翻篇
    private var diaryNavF0 = 0                            // 起播时的 [frameCount]
    private var diaryNavFrom = -1                         // 翻篇前那一页（喂给 page/text 的 test 参数）
    @Volatile private var diaryNavT0 = 0L                 // 墙钟：只用于兜底

    /** 翻篇播到第几帧（给日志/门闩用） */
    fun diaryNavFrame(): Int = if (diaryNavState == null) -1 else frameCount - diaryNavF0

    fun diaryNavActive(): Boolean = diaryNavState != null

    /** 起一次翻篇：记下旧页 + 新页，状态名 = 数据里那条（next/prev） */
    private fun startDiaryNav(state: String, from: Int, to: Int) {
        diaryNavState = state
        diaryNavF0 = frameCount
        diaryNavFrom = from
        diaryNavT0 = android.os.SystemClock.uptimeMillis()
        diaryIdx = to
        diaryShowT0 = 0L
        // EX47-③（用户："diary 翻到未看过的日记时，外层 NEW 标志未更新"）：
        // 脚本 toPrev / toNext 末尾都调 checkAllRead()（override.nut:5919 / 5934），
        // 它第一句就是 setArraySystemFlag("diary", this.m_page, 1, 1)（L5950，m_page = 新页）。
        // 打开正文那条路（extraDiaryOpen）已经写位；**翻页这条路以前没写** ⇒ 翻到未读那页，
        // 退回 MEMORY 时 bt_NN::unread 仍是 1（= NEW 角标不消）。这里补上同两句。
        diarySeen.add(to)
        markSeenAt("diary", to)
        AppLog.i("Plamemo", "diary: 翻篇 " + state + " 起（" + from + "→" + to +
                "）播 diary/" + state + " " + motion("pm_extra_diary")?.stateLastTime("diary", state) +
                " 帧；" + (if (state == "next") "text_base=" + (from + 1) + "（旧，垫在下面）/ test=" + (to + 1) + "（新，纸面上）"
                            else "text_base=" + (to + 1) + "（新，垫在下面）/ test=" + (from + 1) + "（旧，被卷走）") +
                "，脚本 5914-5917 / 5929-5933 按字面还原")
    }

    /** 开始播 `diary/hide`：保留 diaryIdx 到播完（数据 31 帧 ≈0.52 s @60fps） */
    private fun startDiaryHide() {
        if (diaryHideT0 > 0L) return
        diaryHideT0 = android.os.SystemClock.uptimeMillis()
        diaryHideF0 = frameCount
        diaryHideDoneFrames = 0
        AppLog.i("Plamemo", "extra: diary close idx=" + diaryIdx +
                " → 播 diary/hide（" + motion("pm_extra_diary")?.stateLastTime("diary", "hide") + " 帧）")
    }

    /**
     * 收尾：清 `diaryIdx`（正文页从下一帧起不再画 ⇒ 只剩 MEMORY 的 21 格）。
     * `force` = 来自"再按一次返回"的当场收尾（日志里写明，便于验收脚本区分）。
     */
    private fun finishDiaryHide(why: String, force: Boolean = false) {
        if (diaryHideT0 == 0L) return
        diaryHideT0 = 0L
        diaryIdx = -1
        AppLog.i("Plamemo", "extra: diary hide 播完（" + diaryHideDoneFrames + " 帧" +
                (if (force) "，立即收尾" else "") + "：" + why + "）→ 回 MEMORY 21 格")
        diaryHideDoneFrames = 0
    }

    private fun drawDiaryPage() {
        val d = motion("pm_extra_diary") ?: return
        val k = 960f / d.w                        // screenSize 960×544 ⇒ k=1、dyOff=0（仍按 doc 算）
        val dyOff = (544f - d.h * k) / 2f
        val total = diaryTotal()
        if (total <= 0) return
        val v = (diaryIdx + 1).coerceIn(1, total)
        // `test` 是 `page/text` 的参数 id，`text_base` 是 `page/text_base` 的 —— 两个都喂，谁用到谁取。
        //
        // EX39（本轮修的观感问题 2/3）：翻篇那 16 帧里两层**不是同一页**，而且 next 与 prev 的
        // 分配**互为镜像** —— 依据是数据的时序 + 脚本字面：
        //   · `diary/next`（数据）：t=0..7 只有 `text_base`（垫在下面的那页）+ `right_mesh`（右边那张
        //     空白纸在卷）；t=8..15 才出现 `left_mesh`（纸）+ 它下面的 `page/text`（**落在纸上的那页**），
        //     t=16 收尾。⇒ 纸上那页必须是**新页**（它落下来就是新页），垫在下面的必须是**旧页**
        //     （否则 t=0 一开帧整页文字就瞬间跳成新页，正是用户说的「原来显示字的地方变成了下一页」）。
        //   · `diary/prev`（数据）：反过来 —— t=0..7 是 `left_mesh`+`page/text`（旧页被卷走），
        //     t=8..15 是 `right_mesh`（空白纸回来），`text_base` 全程垫在下面 ⇒ 垫的是**新页**、
        //     纸上画的是**旧页**。
        //   · 脚本字面（override.nut）：toPrev L5916-5917 写 `text_base=m_page+1`（新）/ `text=m_page_old+1`（旧）；
        //     toNext L5931-5932 写 `textbase=m_page_old+1` / `rext=m_page+1` —— 两个名字是笔误
        //     （数据里的参数 id 是 `text_base` / `test`），按语义还原后恰好就是"下面垫旧页、纸上画新页"。
        //     ⇒ next 与 prev 同一条规则：**纸上是本次要显示的那页，text_base 是原来那页**。
        // 翻完落回 normal 时 diaryNavState=null，两者都取 v（新页），不会留下错位。
        val vOld = if (diaryNavState != null) (diaryNavFrom + 1).coerceIn(1, total) else v
        val vSheet = if (diaryNavState == "next") v else vOld
        val vBase = if (diaryNavState == "next") vOld else v
        val prm = mapOf("text_base" to vBase.toFloat(), "test" to vSheet.toFloat())
        val names = d.stateNames("diary")
        var stt = if (names.contains("normal")) "normal" else names.firstOrNull() ?: "normal"
        // EX22-②：进场按数据播 `diary/show`（lastTime=31）再落 `normal` —— 之前直接 normal ⇒ 瞬现。
        var stT = 0f
        if (diaryHideT0 > 0L) {
            // EX28-①：关闭 —— 帧计数驱动（不用墙钟，掉帧时也正好播满数据的 31 帧）
            val hideLen = d.stateLastTime("diary", "hide")
            val f = (frameCount - diaryHideF0).toFloat()
            diaryHideDoneFrames = f.toInt()
            // 兜底：只在"帧不推进/数据取不到"时放行（31 帧 @60fps 用不到它），绝不留在黑屏/卡住
            val wallF = framesSince(diaryHideT0)
            if (!names.contains("hide") || hideLen <= 0f || f >= hideLen || wallF > 300f) {
                finishDiaryHide(if (wallF > 300f) "墙钟兜底 300 帧" else "数据 31 帧播完")
                return                       // 这一帧起不再画正文页 ⇒ MEMORY 的 21 格露出来
            }
            stt = "hide"
            stT = f
            diaryShowT0 = 0L
        } else if (diaryNavState != null) {
            // EX31：正文页翻上一篇/下一篇 —— 播数据里的 `diary/next` / `diary/prev`（各 16 帧）。
            // 帧计数驱动（掉帧时也正好播满数据那 16 帧）；墙钟只做兜底（16 帧 @60fps 约 0.27 s）。
            val nav = diaryNavState!!
            val navLen = d.stateLastTime("diary", nav)
            val f = (frameCount - diaryNavF0).toFloat()
            val wallF = framesSince(diaryNavT0)
            if (!names.contains(nav) || navLen <= 0f || f >= navLen || wallF > 200f) {
                AppLog.i("Plamemo", "diary: 翻篇 " + nav + " 播完（" + diaryNavFrame() + "/" +
                        f1(navLen) + " 帧" + (if (wallF > 200f) "，墙钟兜底" else "") + "）→ normal idx=" +
                        diaryIdx + "（脚本 onStop → Init2 清 m_playing，5750-5758）")
                diaryNavState = null
                diaryNavT0 = 0L
                diaryNavFrom = -1
                stT = 0f
            } else {
                stt = nav
                stT = f
                diaryShowT0 = 0L
            }
        } else if (diaryShowT0 > 0L) {
            val showLen = d.stateLastTime("diary", "show")
            stT = framesSince(diaryShowT0)
            if (showLen > 0f && stT < showLen && names.contains("show")) {
                stt = "show"
            } else {
                diaryShowT0 = 0L
                stT = 0f
            }
        }
        val parts = d.parts("diary", stt, stT, prm)
        if (parts.isEmpty()) {
            if (diaryDbg <= 3) AppLog.i("Plamemo", "diary: draw " + stt + " parts=0（贴图没加载？）")
            return
        }
        if (diaryDbg <= 3) {
            diaryDbg++
            AppLog.i("Plamemo", "diary: draw " + stt + " idx=" + diaryIdx + " t=" + v +
                    " parts=" + parts.size + " " + parts.joinToString(",") { p -> p.label + ":" + p.tex + "/" + p.icon })
        }
        // EX24：正文页**不走黑罩**（数据里没有 fade_out，`diary/show` 自己就是跨在 MEMORY 面板上的
        // 15 帧淡入：pm_extra_diary.json `diary/show` layer[0] t=0 opa:0 → t=15 无 opa ⇒ 255）。
        // 这里不发布撤黑判据，见 MainActivity 的 DIARY 分支说明。
        drawMotionParts("pm_extra_diary", parts, k, dyOff, 1f)
    }

    // ---------------- 全屏看一张 CG（只做「打开 + 返回」）----------------

    /** MainActivity 解好位图后交给 GL 线程上传（null = 关闭） */
    fun setExtraCg(name: String?, bmp: android.graphics.Bitmap?) {
        extraCgName = name
        extraCgPending = bmp
        if (bmp == null) extraCgClear = true
    }

    // ---- CG 查看器：组内变体（脚本 `MyCGViewFunction.next()`，override.nut:3873-3886）----
    // 脚本规则：`if (m_picture.len() > m_current + 1)` 才前进 ⇒ **只往前走、不 wrap、没有 prev**。
    // 组内变体清单来自 `cgmode` 的行 `[缩略图号, 变体1, 变体2…]`（行长 2..13）。
    private var extraCgList: List<String> = emptyList()
    private var extraCgIdx = 0
    /** 打开某个 CG 组（`names` = 该组全部变体，`idx` = 当前显示到第几个）
     *  EX32：`groupNo` 参数随「翻组」一起删除 —— 组号只在脚本那两条换组函数里用到。 */
    fun setExtraCgGroup(names: List<String>, idx: Int) {
        extraCgList = names
        extraCgIdx = idx.coerceIn(0, maxOf(0, names.size - 1))
    }

    fun extraCgVariants(): List<String> = extraCgList
    fun extraCgIndex(): Int = extraCgIdx

    /**
     * 组内下一个变体。返回下一个变体的名字（**不再由调用方立刻换图**：换图时机在拍A 播完之后，
     * 由 [onCgSwap] 交给宿主解码 —— 见字段区的说明）。到边界返回 null 且不换（脚本 3875 那条 if）。
     */
    fun extraCgNext(): String? {
        if (extraCgList.isEmpty()) return null
        // 边界判据**先于**"正在换变体"的门闩：脚本 3875 那句 if 在最外层，翻不动就是翻不动；
        // 这样在最后一变体上连甩两次，第二下仍然是"到边界"（而不是"忙"）。
        if (extraCgIdx + 1 >= extraCgList.size) {
            AppLog.i("Plamemo", "extra: cg next at edge idx=" + extraCgIdx +
                    "/" + (extraCgList.size - 1))
            return null
        }
        if (cgSwapPhase != 0) {
            AppLog.i("Plamemo", "extra: cg next 忽略 —— 换变体两拍还在第 " + cgSwapPhase +
                    " 段第 " + cgSwapF + " 帧（脚本 next()：64 帧同步淡出淡入，中间收不到输入）")
            return null
        }
        extraCgIdx++
        val n = extraCgList[extraCgIdx]
        // 起两拍：拍A 旧图 1→0（32 帧）→ 交给宿主换图（停黑等上传）→ 拍B 新图 0→1（32 帧）。
        // 出处：override.nut:3873-3886（next）+ 3854-3871（fade_out，-8/帧）+ 3835-3852（fade_in，+8/帧）。
        startCgSwap(n)
        AppLog.i("Plamemo", "extra: cg next → idx=" + extraCgIdx + "/" +
                (extraCgList.size - 1) + " name=" + n + "（拍A fade_out " + CG_FADE_OUT.toInt() +
                " 帧 → 换图 → 拍B fade_in " + CG_FADE_OUT.toInt() + " 帧，override.nut:3873-3886）")
        return n
    }

    /**
     * 组内**上一个**变体（EX37；**移动端新增**，脚本 `MyCGViewFunction` 只有 next()，没有 prev）。
     * 要求来自用户："cg 切换上一个变体无效" ⇒ 右划 = 上一个变体。
     * 两拍与 next 完全对称：拍A 旧图 32 帧淡到黑 → 交图 → 拍B 新图 32 帧淡入（override.nut:3854-3886）。
     * 到组内第一个变体返回 null 且不换（打 `cg prev at edge`），与 next 的边界语义一致。
     */
    fun extraCgPrev(): String? {
        if (extraCgList.isEmpty()) return null
        if (extraCgIdx - 1 < 0) {
            AppLog.i("Plamemo", "extra: cg prev at edge idx=" + extraCgIdx + "/0")
            return null
        }
        if (cgSwapPhase != 0) {
            AppLog.i("Plamemo", "extra: cg prev 忽略 —— 换变体两拍还在第 " + cgSwapPhase +
                    " 段第 " + cgSwapF + " 帧")
            return null
        }
        extraCgIdx--
        val n = extraCgList[extraCgIdx]
        startCgSwap(n)
        AppLog.i("Plamemo", "extra: cg prev → idx=" + extraCgIdx + "/" +
                (extraCgList.size - 1) + " name=" + n + "（移动端新增：脚本只有 next()；两拍同 next）")
        return n
    }

    /** 起一次"换图两拍"（拍A 旧图 32 帧淡到黑 → 交图 → 拍B 新图 32 帧淡入） */
    private fun startCgSwap(name: String) {
        cgSwapName = name
        cgSwapPhase = 1
        cgSwapF = -1
        cgSwapT0 = android.os.SystemClock.uptimeMillis()
        cgFadeT0 = 0L
    }

    // EX32（用户明确决定不做「CG 翻组」）：EX31 加的「翻到下一个 CG 组」整条路径**已删除**
    // （脚本 override.nut:4048-4112 那两条换组函数、`changePicture()`、换组日志、组号状态一并删掉）。
    // 依据（为什么它本来就不该由手势触发）：`MyCGViewFunction.MainLoop`（override.nut:3820-3833）里
    // 触摸/点按只有一个动作 = `next()`，没有"上一个变体」；那两条换组函数在原版绑的是 **R / L 键盘键**
    // （数据出处 `pm_extra_cgview.json` 的 motioninfo：两个按钮 bind R / bind L）。
    // ⇒ CG 只剩「组内换变体」= [extraCgNext]（只前进、不 wrap、到边界打一行 `cg next at edge`）。

    /** DIARY 正文页等的条目名（含 ALBUM 整组变体）：给 MainActivity 取用 */
    fun extraItemNames(i: Int): List<String> {
        if (extraTab != 0) return emptyList()
        val k = extraItemIndex(i)
        return configGroups("cgmode").getOrNull(k).orEmpty()
    }

    // EX295：用户明确要求**不要屏幕控件**（回退 EX294 的三个按钮）。交互按状态分派：
    // 1:1 点按 = 退出；缩小点按 = 复位；放大点按 = 复位。横甩：图没超出屏幕时切变体、超出时平移图片
    // （判定见 [extraCgCanPanX]，处理在 MainActivity 的 ACTION_MOVE / ACTION_UP）。
    private fun drawExtraCg() {
        if (extraCgClear) {
            if (extraCgTex > 0) GLES20.glDeleteTextures(1, intArrayOf(extraCgTex), 0)
            extraCgTex = 0
            extraCgClear = false
        }
        extraCgPending?.let { b ->
            if (extraCgTex > 0) GLES20.glDeleteTextures(1, intArrayOf(extraCgTex), 0)
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            extraCgW = b.width; extraCgH = b.height
            extraCgTex = id[0]
            b.recycle()
            extraCgPending = null
            // EX23：新图从这一帧开始 8/255 淡入（脚本 Init2() 的 fade_in）。
            // EX24：如果这张图是在"黑罩保持"里打开的（[cgRevealByFade]），贴图自己的淡入要关掉 ——
            // 黑罩此刻仍是全黑，图必须**一开始就画满**，由黑罩按同一条 8/255 曲线淡出（[FADE_UP_CG]）。
            // 否则两个 32 帧淡入叠成 64 帧，而且贴图 alpha=0 的那几帧黑罩一撤就露面板（用户报的闪烁）。
            // EX31：换变体（cgSwapPhase != 0）时也不要让贴图自己淡入 —— 两拍统一由 [cgSwapF] 驱动
            cgFadeT0 = if (cgRevealByFade || cgSwapPhase != 0) 0L else android.os.SystemClock.uptimeMillis()
            // EX278：换图/新开 CG 一律回到 1:1（PC 每次 Init 也是 m_scale=1、move=0）
            if (cgSwapPhase == 0) {
                extraCgScale = extraCgDebugScale; extraCgPanX = 0f; extraCgPanY = 0f
                if (extraCgDebugScale != 1f) AppLog.i("Plamemo", "extra: cg debug scale=" + extraCgDebugScale)
            }
            cgDarkLogged = false                              // 新图：黑底取证日志再打一次
            AppLog.i("Plamemo", "extraCg upload " + extraCgName + " " + extraCgW + "x" + extraCgH +
                    (if (cgRevealByFade) "（淡入交给黑罩放行，EX24）" else ""))
        }
        // ---- EX31：组内换变体的两拍（脚本 next()：fade_out 32 帧 → 换图 → fade_in 32 帧）----
        // 帧计数推进（与 press / 关闭两拍同一口径）；墙钟只做兜底，任何一步都不能停在黑屏。
        if (cgSwapPhase != 0) {
            // EX34-④：这两拍同样按**逻辑帧**推进（见 [advanceFrameClock]）。以前是每渲染帧 +1，
            // 120 Hz 机上 32 帧的淡出只有 133 ms（原版 @60fps 是 267 ms）—— 与 DIARY 翻篇同一个病根。
            if (cgSwapF < 0) cgSwapF = 0 else cgSwapF += frameStep
            val outLen = CG_FADE_OUT.toInt()          // fade_out：每帧 -8 ⇒ 32 帧（override.nut:3854-3871）
            val inLen = CG_FADE_OUT.toInt()           // fade_in ：每帧 +8 ⇒ 32 帧（override.nut:3835-3852）
            val wall = android.os.SystemClock.uptimeMillis() - cgSwapT0
            when (cgSwapPhase) {
                1 -> {
                    if (cgSwapF >= outLen) {
                        cgSwapPhase = 2; cgSwapF = 0
                        cgSwapT0 = android.os.SystemClock.uptimeMillis()   // 等图有**自己**的一份预算
                        val nm = cgSwapName
                        AppLog.i("Plamemo", "extra: cg swap 拍A 完（" + outLen +
                                " 帧，旧图 1→0 = fade_out）→ visible=false、m_current++、initialize()" +
                                " → 换图 name=" + nm + "（override.nut:3877-3884）")
                        nm?.let { onCgSwap?.invoke(it) }
                    }
                }
                2 -> {
                    // 脚本这里是"换图 + 新图 setOpacity(0)"，中间没有帧预算（解码在宿主线程）；
                    // 我们停在全黑，直到新贴图**上传完**（pending 消费掉且名字对上）再进拍B。
                    // ⚠️ 名字比较必须**忽略大小写**：config 里是 `PM_EV001B`，loadExtraCg 一律转小写后
                    // 才 setExtraCg（资产目录也是小写）—— 第一版按原文比较，永远不相等，于是每次换
                    // 变体都白等满 2500 ms 兜底（实测日志 44.558 就 upload、46.503 才进拍B）。
                    val cur = extraCgName
                    val want = cgSwapName
                    val ready = extraCgTex > 0 && extraCgPending == null &&
                            cur != null && want != null && cur.equals(want, ignoreCase = true)
                    if (ready) {
                        cgSwapPhase = 3; cgSwapF = 0
                        cgSwapT0 = android.os.SystemClock.uptimeMillis()
                        AppLog.i("Plamemo", "extra: cg swap 拍B 起（贴图已就绪 " + extraCgName +
                                "）→ 新图 0→1，fade_in " + inLen + " 帧（override.nut:3881-3883）")
                    } else if (wall > CG_SWAP_MAX_MS) {
                        AppLog.i("Plamemo", "WARN extra: cg swap 等图超时 " + wall +
                                "ms > " + CG_SWAP_MAX_MS + "ms（pending=" + (extraCgPending != null) +
                                " name=" + extraCgName + "）→ 强行进拍B，绝不停在黑屏")
                        cgSwapPhase = 3; cgSwapF = 0
                        cgSwapT0 = android.os.SystemClock.uptimeMillis()
                    }
                }
                3 -> {
                    if (cgSwapF >= inLen) {
                        AppLog.i("Plamemo", "extra: cg swap 拍B 完（" + inLen +
                                " 帧，新图 0→1）→ idx=" + extraCgIdx + "/" + (extraCgList.size - 1) +
                                " name=" + extraCgName + "（setPosition()，override.nut:3884）")
                        cgSwapPhase = 0; cgSwapName = null; cgSwapF = -1; cgSwapT0 = 0L
                    }
                }
            }
        }
        if (extraCgTex <= 0) {
            // 贴图已经删掉还留着 cgCloseT0 ⇒ extraBusy() 永久 true（EXTRA 输入全死），这里兜底清
            if (cgCloseT0 > 0L) { cgCloseT0 = 0L; cgCloseF = -1 }
            return
        }
        val cd = motion("pm_extra_cgview")
        val hideLast = cd?.stateLastTime("cgview", "hide")?.takeIf { it > 0f } ?: 31f
        val showLast = cd?.stateLastTime("cgview", "show")?.takeIf { it > 0f } ?: 31f
        // ---- 关闭 = `done()` 的**两拍顺序**（override.nut:3888-3897），不是"渐入的逆" ----
        //
        //   拍 A `fade_out(_picture)`（override.nut:3854-3871，每帧 −8 ⇒ **32 帧**）：只有**贴图**
        //        淡到 0；黑底此刻是 `cgview/show` 的终态 255（打开时就已经拉满，观看期间没人动它）
        //        ⇒ 观感是"图淡到黑"，**任何一帧都不许露出下面的 ALBUM 面板**。
        //   拍 B `_picture.visible = false`（:3893）+ `setMotion("hide")`（:3896）：`cgview/hide`
        //        （lastTime=31）把黑 255→0 —— 露出来的正是底下那张**一直画着、被冻结在"点格子那一帧"**
        //        的 ALBUM 面板（`execCgView` :6692-6710 从不关/不隐藏它，也不重播它的 show）。
        //   合计 63 帧 ≈ 1.05 s @60fps。两拍**绝不可并行**：并成一拍就永远没有"全黑"那一拍，
        //   面板会在贴图还没淡完时就透出来（用户报的"退出 CG 只是贴图淡出、没有黑→面板"）。
        //
        //   帧号数的是**这一帧画出来的第几帧**（= 脚本 `::sync()` 的次数，与 EX25 的 press 同一口径），
        //   不是墙钟毫秒：脚本的 32/31 是帧数，掉帧时墙钟会把两拍的帧数一起缩短。
        var closeT = -1f
        if (cgCloseT0 > 0L) {
            // EX34-④：按**逻辑帧**推进（原来每渲染帧 +1 ⇒ 120 Hz 上 63 帧的关闭只有 0.5 s）
            cgCloseF = if (cgCloseF < 0) 0 else cgCloseF + frameStep   // 关闭的第几帧（0 基）
            closeT = cgCloseF.toFloat()
            val total = CG_FADE_OUT + hideLast
            val wall = android.os.SystemClock.uptimeMillis() - cgCloseT0
            if (closeT >= total) {
                AppLog.i("Plamemo", "extra: cg close done（拍A " + CG_FADE_OUT.toInt() +
                        "f + 拍B " + f1(hideLast) + "f = " + total.toInt() + "f，墙钟 " + wall +
                        "ms）→ 回 ALBUM 面板（不重播 show）")
            } else if (wall > CG_CLOSE_MAX_MS) {
                // 兜底：墙钟 2.0 s（= 63 帧 ×2）到点就强制收尾并告警 —— **绝不允许永久黑屏**
                // （实测：关闭途中按 HOME 让 GL 停摆，回到前台第一帧就走到这里，见 notes §4）
                AppLog.i("Plamemo", "WARN extra: cg close 墙钟兜底 " + wall + "ms > " +
                        CG_CLOSE_MAX_MS + "ms（只画到第 " + cgCloseF + "/" + total.toInt() +
                        " 帧）→ 强制收尾，绝不留在黑屏")
            }
            if (closeT >= total || wall > CG_CLOSE_MAX_MS) {
                cgCloseT0 = 0L; cgCloseF = -1
                extraCgClear = true
                extraCgName = null
                extraCgUiShow = true
                return
            }
            // 逻辑帧一帧可能推进 2 帧（掉到 30 fps 时），所以用 >= + 一次性锁存，不能写 ==
            if (cgCloseF >= CG_FADE_OUT.toInt() && !cgCloseBLogged) {
                cgCloseBLogged = true
                AppLog.i("Plamemo", "extra: cg close 拍B 起（第 " + cgCloseF +
                        " 帧）→ cgview/hide 黑 255→0，贴图已 visible=false")
            }
        }
        // 贴图：拍 A 由 1 线性降到 0（`fade_out` 每帧 −8）；拍 B **一帧都不画**
        var cgAlpha = 1f
        if (closeT >= 0f) {
            cgAlpha = (1f - closeT / CG_FADE_OUT).coerceIn(0f, 1f)
        } else if (cgSwapPhase == 1) {
            cgAlpha = (1f - cgSwapF / CG_FADE_OUT).coerceIn(0f, 1f)   // 拍A：fade_out 32 帧
        } else if (cgSwapPhase == 2) {
            cgAlpha = 0f                                            // 停黑（等新图上传）
        } else if (cgSwapPhase == 3) {
            cgAlpha = (cgSwapF / CG_FADE_OUT).coerceIn(0f, 1f)       // 拍B：fade_in 32 帧
        } else if (cgFadeT0 > 0L) {
            // EX23：新图就绪后按 8/255 每帧升 alpha（≈32 帧）= 脚本 Init2() 的 fade_in
            val ft = framesSince(cgFadeT0)
            cgAlpha = (ft * 8f / 255f).coerceIn(0f, 1f)
            if (cgAlpha >= 1f) cgFadeT0 = 0L
        }
        // 黑底 = `pm_extra_cgview` 的 `base` 层（数据里唯一的实心层）：
        //   · 打开/观看：画 `show` 的**终态**（t = lastTime−ε；数据 t=30 帧没写 opa ⇒ 255）—— 黑一直在，
        //     贴图盖在上面所以观感不变，但关闭的拍 A 才有真黑可露（旧实现画的是 t=0 的 opa=0 = 根本没有黑）；
        //   · 关闭：拍 A 保持终态，拍 B 播 `hide` 的 t' = t−32。
        val dark = when {
            closeT >= 0f ->
                if (closeT < CG_FADE_OUT) cgViewDark(cd, "show", showLast - 1e-3f)
                else cgViewDark(cd, "hide", closeT - CG_FADE_OUT)
            extraCgUiShow -> cgViewDark(cd, "show", showLast - 1e-3f)   // `disp` 的 show 态
            else -> 0f                                                   // `disp` 的 hide 态（黑撤掉）
        }
        // 一次性取证（每个 CG 实例一行）：打开期间采样到的黑底值必须是 255（= `show` 的终态）
        if (!cgDarkLogged && closeT < 0f) {
            cgDarkLogged = true
            AppLog.i("Plamemo", "extra: cgview base 采样 show t=" + f1(showLast - 1e-3f) +
                    " → dark=" + f1(dark * 255f) + "/255（打开期间贴图盖在上面，所以观感不变）")
        }
        // 顺序：**先黑底、后贴图**。原版贴图是 `createPicture(..., 1)`（priority 1，override.nut:3804），
        // 在 `cgview` 的 `base` 之上；顺序反了，满黑底（现在打开期间就是 255）会把贴图整个盖掉 = 全黑屏。
        //
        // 黑底铺**整屏 960×544**：数据里 base 与 CG 图在 1280×720 画布上都是 960×544、完全重合，
        // 而本移植把 CG 图按 960×544 全屏铺（见下），所以黑底必须跟着铺满 —— 若按 k=960/1280 换算，
        // "全黑那一拍"只是中间一块 720×408 的黑，四周（±120px / ±68px）仍露 ALBUM 面板。
        setBlend(0)
        if (dark > 0.004f) drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, dark)
        if (closeT < CG_FADE_OUT) {          // 包含 closeT = -1（不在关闭中）
            // CG 图本来就是 960×544（实测 pm_ev001a / pm_ev068af 都是），所以按 960×544 全屏铺；
            // 万一遇到别的尺寸就等比缩到框内 —— 只有这一步是几何换算，没有可用数据。
            val s = minOf(960f / extraCgW, 544f / extraCgH)
            // EX278：CG 鉴赏的缩放/平移（PC MyCGViewFunction：scale 0.1..5.0 + 平移夹在溢出范围内）
            val w = extraCgW * s * extraCgScale
            val h = extraCgH * s * extraCgScale
            clampExtraCgPan()
            val cx = 480f + extraCgPanX
            val cy = 272f + extraCgPanY
            resetRot(); setBlend(0)
            drawQuad(extraCgTex, extraCgW.toFloat(), extraCgH.toFloat(), 0f, 0f,
                extraCgW.toFloat(), extraCgH.toFloat(),
                cx - w / 2f, cy - h / 2f, w, h, 1f, 1f, 1f, cgAlpha)
            setBlend(0)
        }
    }

    /** 看 CG 时点一下：切换 `pm_extra_cgview` 的 `disp`（脚本 `changeDisp` 就是 `disp = 1-disp` + 播 show/hide） */
    @Volatile private var extraCgUiShow = true
    fun toggleExtraCgUi(): Boolean {
        extraCgUiShow = !extraCgUiShow
        AppLog.i("Plamemo", "extra: cgview disp=" + (if (extraCgUiShow) "show" else "hide"))
        return extraCgUiShow
    }
    fun extraCgUiVisible(): Boolean = extraCgUiShow

    /** 当前是否正在看 CG（MainActivity 用它决定"点击 = 关闭 CG"） */
    fun extraCgOpen(): Boolean = extraCgTex > 0 || extraCgPending != null

    // ---- 关闭全屏 CG：走脚本 `done()` 那条（EX14）----
    //
    // 脚本取证（`work/script_src/override.nut`）：
    //   · `MyCGViewFunction.done()` **L3888-3897**：`play("cancel")` → `fade_out(_picture)`（**32 帧**，
    //     每帧 −8，L3854-3871；`−256/30` 取整成 −8 ⇒ 32 次循环）→ `_picture.visible = false` →
    //     回写 focus → **`setMotion("hide")`**；`cgview/hide` 的 `lastTime = 31`；
    //   · `pm_extra_cgview` 的 `motioninfo` 按钮只有 `next`(bind A → `next()`) 和 `exit`(bind B → `done()`)
    //     —— **没有"整屏点击"绑定**；`MainLoop()`（L3820-3833）里 `if (_touched) { this.next(); }`
    //     即原版**触摸 = 下一个变体**，关闭只能走取消键。
    // ⇒ 移动端"点一下关闭"是**按用户要求新增的交互**（原版没有），但必须复用 `done()` 的两拍：
    //   **拍 A 贴图 32 帧淡到黑 → 拍 B 黑 255→0 露出面板（31 帧）**，合计 63 帧。
    //   规格/取证全文：`work/_r26_spec_cgclose.md` §3；施工笔记：`work/_r26_cgclose.md`。
    // ---- 组内**换变体**（EX31，用户第 1 条"CG 翻页"）----
    //
    // 脚本 `MyCGViewFunction.next()`（override.nut:3873-3886）逐句：
    //   if (m_picture.len() > m_current + 1) {          ← 只前进、到最后一个就整句不执行（没有 prev、不 wrap）
    //       this.fade_out(this.m_picture[this.m_current]);   ← 3854-3871：每帧 -（256/30 取整）= -8
    //                                                        ⇒ 255/8 = **32 次 ::sync()** = 32 帧
    //       m_picture[m_current].visible = false; m_current++; this.initialize();
    //       visible = true; setOpacity(0); this.fade_in(...) ← 3835-3852：每帧 +8 ⇒ **32 帧**
    //       this.setPosition(); }
    // ⇒ 换变体 = 「旧图 32 帧暗到黑（黑底 `cgview/show` 此刻就是 255）」+「新图 32 帧从黑亮起」。
    //   修复前我们是"直接换贴图 + 新图自己 32 帧淡入"，逐帧亮度见 _r26ev/cg_before.mp4：
    //   124.0 → **0.0 一帧硬切** → 32 帧升回（缺了前一段淡出）。
    private var cgSwapName: String? = null       // 待换入的变体名（拍A 播完那一帧交给宿主解码）
    private var cgSwapPhase = 0                  // 0=不在换；1=拍A(旧图 1→0)；2=等新图上传(全黑)；3=拍B(新图 0→1)
    private var cgSwapF = -1                     // 当前这一拍画到第几帧（0 基，GL 线程推进）
    @Volatile private var cgSwapT0 = 0L          // 墙钟：只用于兜底（绝不允许卡在黑屏）
    /** 换变体两拍的墙钟兜底：拍A 32 帧 + 拍B 32 帧 + 解码/上传余量 */
    private val CG_SWAP_MAX_MS = 2500L
    /**
     * 交图回调：拍A（旧图淡到黑）播完那一帧调用，参数 = 下一个变体名。
     * 宿主（MainActivity）在里面解码并 [setExtraCg]；解码完成前一直停在"全黑"（= 脚本那句
     * `visible = false` 之后、新 `fade_in` 之前），所以不会出现"图还没到就先亮"的黑屏/闪帧。
     */
    @Volatile var onCgSwap: ((String) -> Unit)? = null
    @Volatile private var cgCloseT0 = 0L        // 关闭起点（墙钟：只用于兜底超时和"正在关闭"标志）
    @Volatile private var cgCloseF = -1         // 关闭已经**画到第几帧**（0 基；由 GL 线程的 drawExtraCg 推进）
    /** 拍A→拍B 那一行日志只打一次（逻辑帧一帧可能推进 2 帧，判据从 == 改成 >= 后要锁存） */
    private var cgCloseBLogged = false
    private var cgDarkLogged = false            // 取证：每个 CG 实例只打一行"黑底采样值"
    @Volatile private var cgFadeT0 = 0L          // EX23：CG 贴图就绪后按 8/255 每帧淡入（Init2 的 fade_in）

    /** 拍 A：`fade_out(_picture)` 32 帧（`override.nut:3854-3871`，每帧 −8 ⇒ 255/8 → 32 次 `::sync()`） */
    private val CG_FADE_OUT = 32f
    /** 兜底：63 帧的墙钟预算取 2 倍（帧率掉到 30 也不至于提前砍掉收尾），到点强制收尾并 WARN */
    private val CG_CLOSE_MAX_MS = 2000L

    /** 起一次关闭（拍 A + 拍 B 的帧号起点）。已经在关闭中**不重启**（重启会把"全黑那一拍"抹掉） */
    private fun startCgClose(why: String) {
        // 关闭优先：正在换变体的两拍一律作废（否则关闭会把"半黑的换图"带进两拍黑）
        if (cgSwapPhase != 0) {
            AppLog.i("Plamemo", "extra: cg swap 作废（第 " + cgSwapPhase + " 段）—— 改为关闭")
            cgSwapPhase = 0; cgSwapName = null; cgSwapF = -1; cgSwapT0 = 0L
        }
        cgCloseT0 = android.os.SystemClock.uptimeMillis()
        cgCloseF = -1
        cgCloseBLogged = false
        AppLog.i("Plamemo", "extra: cg close 开始（" + why +
                "）→ 拍A fade_out " + CG_FADE_OUT.toInt() + "f（图 1→0，黑保持 show 终态 255）+ 拍B " +
                "cgview/hide 黑 255→0（31f），合计 63f；期间吞输入（= lockMotion）")
    }

    /** 兜底收尾：清 CG 回到下面的面板。只清 CG 自己的状态，**不碰**面板的页码/焦点/选中 */
    private fun forceEndCgClose(why: String) {
        val wall = android.os.SystemClock.uptimeMillis() - cgCloseT0
        AppLog.i("Plamemo", "WARN extra: cg close 强制收尾（" + why + "，墙钟 " + wall +
                "ms，画到第 " + cgCloseF + " 帧）→ 直接回面板")
        cgCloseT0 = 0L; cgCloseF = -1
        cgSwapPhase = 0; cgSwapName = null; cgSwapF = -1; cgSwapT0 = 0L
        extraCgClear = true
        extraCgName = null
        extraCgUiShow = true
    }

    /**
     * 单击全屏 CG → 关闭（`done()` 的两拍动画）。返回 false = 当前没在看 CG。
     *
     * **幂等**：关闭已经在这条时间轴上跑时，再点只记一行日志、**不重启动画** ——
     * 重启会让拍 A 从头再来一次，黑底刚降到一半就被拉回满黑，观感是"闪一下又黑"。
     * （连点两次仍然 63 帧内收尾：帧号不从 0 重来。）
     */
    fun extraCgTapClose(): Boolean {
        if (extraCgTex <= 0 && extraCgPending == null) return false
        if (cgCloseT0 > 0L) {
            val wall = android.os.SystemClock.uptimeMillis() - cgCloseT0
            if (wall > CG_CLOSE_MAX_MS) { forceEndCgClose("再点一下且已超时"); return true }
            AppLog.i("Plamemo", "extra: cg tap → 关闭已在进行（第 " + cgCloseF +
                    " 帧，" + wall + "ms）→ 忽略，不重启动画（幂等）")
            return true
        }
        startCgClose("tap")
        return true
    }

    /** 正在播关闭动画（这段时间里不再接受其它输入，见 [extraBusy]） */
    fun extraCgClosing(): Boolean = cgCloseT0 > 0L

    /**
     * `pm_extra_cgview` 某状态下 `base` 层的不透明度（0..1）—— 就是那条全屏黑底。
     *
     * `base` = `icon "0000"`（32×32 纯黑）× `zx/zy` 30×17 ⇒ 960×544；数据里
     * `show`: t=0 `opa:0` → t=30 没写 `opa`（=255）；`hide`: t=0 没写 `opa`（=255）→ t=30 `opa:0`。
     * 曲线不在这里算：直接读 `parts()` 采样出来的部件（缓动/关键帧都走数据）。
     * 拿不到 doc 时退回线性近似（仍然保证"拍 A 是满黑、拍 B 单调到 0"，绝不卡在黑屏）。
     */
    private fun cgViewDark(doc: MotionDoc?, state: String, t: Float): Float {
        if (doc == null) return if (state == "show") 1f else (1f - t / 31f).coerceIn(0f, 1f)
        val parts = doc.parts("cgview", state, t.coerceAtLeast(0f))
        return parts.firstOrNull { it.label == "base" }?.opa?.coerceIn(0f, 1f) ?: 0f
    }

    /** 菜单上鼠标/手指停在哪一项（label），null = 没有 */
    @Volatile private var hoverLabel: String? = null
    fun setHover(label: String?) { hoverLabel = label }

    fun isTitle(): Boolean = titleState != null
    fun titleStateName(): String? = titleState

    /** 上移量（舞台像素，负=往上） */
    fun setTitleOffset(dy: Float) { titleDy = dy }

    /**
     * 触摸命中：stage 坐标 → 部件 label。
     * 背景层（tmenu_bg / backdrop / white…）盖满全屏，必须**取面积最小的那个**，
     * 否则永远命中背景。
     */
    fun titleHit(x: Float, y: Float): String? {
        // EX407（用户："isla 按钮下面一部分点了摸不到"）：烘焙表的 `base` 条目只覆盖圆盘，
        // 底下那条 "アイラの部屋" 飘带不在任何更小的矩形里（会被别的条目抢走或直接 miss）。
        // 只要徽章是解锁状态，就把数据里 `bt_ISLA/off/base` 的整块矩形（204×216 @14,316）
        // 当作命中区，先判它。
        if (isIslaEnabledCached()) {
            val ix = 14f; val iy = 316f + titleDy; val iw = 204f; val ih = 216f
            if (x >= ix && x <= ix + iw && y >= iy && y <= iy + ih) return "base"
        }
        val doc = titleDoc ?: return null
        val arr = doc.optJSONObject("states")?.optJSONArray(titleState ?: return null) ?: return null
        var best: String? = null
        var bestArea = Float.MAX_VALUE
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            val px = p.optDouble(5).toFloat(); val py = p.optDouble(6).toFloat() + titleDy
            val pw = p.optDouble(7).toFloat(); val ph = p.optDouble(8).toFloat()
            if (p.optDouble(9, 1.0).toFloat() <= 0.01f) continue
            if (x >= px && x <= px + pw && y >= py && y <= py + ph) {
                val area = pw * ph
                if (area < bestArea) { bestArea = area; best = p.optString(10) }
            }
        }
        return best
    }

    /**
     * PC `isIslaRouteEnd()`（override.nut:7294-7302）：`scn_end` 的 **83 / 85 / 86** 任一位被置位 ⇒ 通关，
     * 标题第 6 项（ISLA / アイラの部屋）要**整项禁用**（`m_focus_max` 5→4、`bt_ISLA/bt` 在 disable=1 时 opa 0）。
     * 我们这边 scn_end 是 4×32 位（`sys_scn_end_00..03`），另外 `setScnEnd` 的实时位存成 `scnEnd_N`，两个都认。
     */
    private fun isIslaRouteEnd(): Boolean {
        fun bit(n: Int): Boolean {
            val field = "sys_scn_end_%02d".format(n / 32)
            val v = (Flow.sys[field] ?: 0.0).toInt()
            if (((v shr (n % 32)) and 1) != 0) return true
            return (Flow.sys["scnEnd_" + n] ?: 0.0) != 0.0
        }
        return bit(83) || bit(85) || bit(86)
    }

    /**
     * 标题第 6 项（アイラの部屋）**是否禁用**。
     * ⚠️ EX373 更正：EX365 把它写反了 —— PC `TitleMenuFunction(this, !isIslaRouteEnd())`（`override.nut:6592`）
     * 的第二个参数进的是 `m_disable_isla`（1824-1833）：**通关（route end）时才 focus_max=5、徽章可用**；
     * 没通关时 `m_disable_isla=true`，键盘导航直接跳过这一项（2016 / 2146）。
     * 也就是说「アイラの部屋」是**通关后解锁**的，不是通关后消失。
     */
    fun isIslaDisabled(): Boolean = !isIslaEnabledCached()

    /**
     * EX399（用户：「有时候 isla 按钮会消失，一般是点选项的时候，然后再显示」+ 建议"用一个全局变量记着"）：
     * `isIslaRouteEnd()` 每帧都去读 `Flow.sys` 这个**可变**全局表（场景线程会在读档/切场景时重建它）。
     * 只要某一帧读到的表正好是空的/半更新的，`isla::disable` 就会被喂 1 ⇒ 徽章整层 opa 0 ⇒
     * "闪一下没了再回来"。所以这里**缓存**一次判定，只在这些时机刷新：
     * 启动读完 `save/0000`、写档（`writeSystemData`）、进标题/菜单、通关标志变化（`setScnEnd`）。
     * 刷新时若值变了会打日志（`isla enabled 1→0`），以后再闪就能直接取证。
     */
    @Volatile private var islaEnabledCache = -1    // -1 = 未知；0 = 禁用（未通关）；1 = 可用
    fun isIslaEnabledCached(): Boolean {
        val c = islaEnabledCache
        if (c >= 0) return c == 1
        val v = isIslaRouteEnd()
        islaEnabledCache = if (v) 1 else 0
        AppLog.i("Plamemo", "isla enabled=" + islaEnabledCache + "（首次求值 cache）")
        return v
    }
    /**
     * 刷新 ISLA 解锁缓存 —— **唯一**的"读表→写单例变量"入口。值变化才打日志。
     *
     * 调用时机（EX418 定案，EX420 复核）：只在**真的读过系统数据**的那几处 ——
     * `applySystemMerged()`（启动读完档 / 读档换档，所有从磁盘读 systemdata 都经过它）、
     * `startGameNew()`（NEW GAME，允许降级）、`backToTitleFromGame()`（剧情可能刚 `setScnEnd`）。
     * **EXTRA / CONFIG / 房间 / 存档面板退出、卡片→菜单、菜单子项返回都不刷新** ——
     * 那些路径不改变解锁状态，刷新只会被"写档后 `Flow.sys` 还没重新装配"的半更新带偏。
     *
     * 历史：EX417 曾用"只升不降"兜这个半更新，EX418 改为"只在可靠时刻刷新"后已撤掉。
     */
    fun refreshIslaEnabled() {
        // EX418：EX417 那条"只升不降"已撤 —— 现在刷新只发生在"真读了系统数据"的时刻（`applySystemMerged`），
        // 表是可靠的，所以允许正常降级（NEW GAME / 换到未通关的档要能重新锁上）。
        val v = if (isIslaRouteEnd()) 1 else 0
        val old = islaEnabledCache
        islaEnabledCache = v
        if (old != v) AppLog.i("Plamemo", "isla enabled " + old + "→" + v + "（refreshIslaEnabled）")
    }

    /** 部件 label → 原版按钮名（title.json 的 menuItems：new game→newgame、base→isla_room …） */
    fun menuButton(label: String?): String? {
        if (label == null) return null
        val doc = titleDoc ?: return null
        val arr = doc.optJSONArray("menuItems") ?: return null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("label") == label) return o.optString("name")
        }
        return null
    }

    /** 某个 label 的矩形（用来放光标） */
    fun titleRect(label: String): FloatArray? {
        val doc = titleDoc ?: return null
        val arr = doc.optJSONObject("states")?.optJSONArray(titleState ?: return null) ?: return null
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            if (p.optString(10) == label) return floatArrayOf(
                p.optDouble(5).toFloat(), p.optDouble(6).toFloat(),
                p.optDouble(7).toFloat(), p.optDouble(8).toFloat()
            )
        }
        return null
    }

    private fun titlePage(name: String): Int {
        titlePageTex[name]?.let { return it }
        return try {
            val bmp = assets.open("webp/motion/pm_title.psb.m/" + name + "-texture.webp")
                .use { BitmapFactory.decodeStream(it) } ?: return 0
            titlePageSize[name] = bmp.width to bmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            titlePageTex[name] = id[0]
            id[0]
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "title page fail " + name + ": " + e)
            0
        }
    }

    /**
     * 主菜单的粉色光标。位置用 `TITLE_MENU_BASE/normal` 里 cursor 层的 6 个关键帧，
     * 贴图锚点 origin(93,30) 要减掉；切换时按 0.28/帧趋近目标，形成原版那种滑动效果。
     */
    private fun drawMenuCursor(doc: org.json.JSONObject, st: String) {
        if (st != "menu") return
        val idx = CURSOR_ITEMS.indexOf(hoverLabel)
        if (idx < 0) return
        val tx = CURSOR_POS[idx][0]
        val ty = CURSOR_POS[idx][1]
        if (curX < -900f) { curX = tx; curY = ty } else {
            curX += (tx - curX) * 0.28f
            curY += (ty - curY) * 0.28f
            if (kotlin.math.abs(tx - curX) < 0.4f) curX = tx
            if (kotlin.math.abs(ty - curY) < 0.4f) curY = ty
        }
        val cur = doc.optJSONObject("states")?.optJSONArray("menu_cursor") ?: return
        if (cur.length() == 0) return
        val p = cur.getJSONArray(0)
        val page = titlePage(p.getString(0))
        if (page == 0) return
        val (pw2, ph2) = titlePageSize[p.getString(0)] ?: (1024 to 1024)
        drawQuad(page, pw2.toFloat(), ph2.toFloat(),
            p.getDouble(1).toFloat(), p.getDouble(2).toFloat(),
            p.getDouble(3).toFloat(), p.getDouble(4).toFloat(),
            curX - 93f, curY - 30f,
            p.getDouble(7).toFloat(), p.getDouble(8).toFloat(),
            1f, 1f, 1f, 1f)
    }

    // ===== 数据驱动的 motion 面板（pm_title 原始 JSON，运行时求值） =====
    // 卡片→菜单那 552 px 上移**不在渲染器里写曲线**：`TITLEMENU/show` 的 `bg` 段首帧写着
    // `ccc:2`，MotionDoc 按引擎语义去 `pm_title.json` 顶层 `easing[2]` 求值（自然三次样条，
    // `p` 是节点二阶导、端点 0）。已校验：①把 4 条曲线的 (x,y,p) 代进自然样条三对角方程，
    // 全部内部节点相对误差 0.0000；②用 easing[2] 反算录屏 17 个逐帧位移 → rms 0.1 px / max 0.2 px
    // （线性插值差 259 px；之前那版 17 点查表差 45 px）。所以这里既不留查表也不留拟合参数。
    // `zcc`（出现在 `isla`、`bt_START/on`）是同一套索引的缩放通道曲线，暂未接入
    // （会改动卡片胶囊与图章，没有参考可验证）。
    @Volatile private var titleParam = 0          // menu 的 param（0..5 = 菜单项/ISLA）
    fun setTitleParam(i: Int) { titleParam = i }

    /** 当前菜单焦点下标（0..5）；EX371 的"两段式"要靠它判断"第一下只移焦点"。 */
    fun titleParamIndex(): Int = titleParam
    /** 调试用：跳过 label 以该前缀开头的部件（隔离某一层做 A/B） */
    @Volatile private var motionSkip: String? = null
    fun setMotionSkip(s: String?) { motionSkip = s }
    /** 调试用：把标题屏的 motion 时钟钉在某一帧（逐帧对位用，`--ei tfreeze N`） */
    @Volatile private var titleFreeze = -1f
    fun setTitleFreeze(f: Float) { titleFreeze = f }
    @Volatile private var opa0On = false
    /** EXTRA 面板当前选中项（0..3 = album/music/movie/diary；-1 = 没有选中） */
    @Volatile private var extraSel = -1

    /**
     * 左侧四行各自的 `select` 值（**下标 = 行号 0..3**，值 = 引擎的 select 编码）。
     *
     * 编码来自脚本自己：`override.nut:2957-2961`
     * ```
     * m_select_off = 0; m_select_on = 1; m_select_over = 2; m_select_out = 3;
     * ```
     * 而 `changeCursor`（override.nut:3013-3046）**只写 2 和 3**：
     * ```
     * L3034-3037  值等于 m_select_on(1) 或 m_select_over(2) 的行 → m_select_out(3)
     * L3042       焦点那一行 → m_select_over(2)
     * ```
     * 1（on）与 0（off）是**静态帧**，2/3 才是**动画**：
     * `pm_extra_panel.json` 的 `bt_album/over` = **61 帧**、`bt_album/out` = **16 帧**
     * （`bt_music/bt_movie/bt_diary` 完全同构），其余 off/on/press 都是 1 帧。
     * `over` 里在动的是：`backlog_on` 的 opa 0→255（t=0..15）、`線選択クリップ` 的
     * coord x −87→−30（t=0..14，下划线擦出）、`外まる選択` 的 zx/zy 0→1（t=10..19）、
     * `中丸選択` 的 zx/zy 0→1（t=16..24）；`out` 是 `backlog_on` 的 opa 255→0（t=0..15）。
     * 过渡本身靠 [MotionDoc.resetInstances] 那套**实例时钟**播出来。
     */
    private val menuSelVals = IntArray(4)

    /**
     * EX308：EXTRA 底部说明条（`pm_extra_panel/BG` 的面板级参数 `comment` 0..3）。
     * 与 CONFIG 的蓝条共用 [GuideBar]：索引 = `extraSel`（-1 时按 0 显示 ALBUM 那句，与旧行为一致），
     * `clearFirst=false` —— 数据自己用 `comment_album/music/movie/diary`（各 20 帧）做交叉淡入，
     * 不需要像 CONFIG 那样先清零。
     */
    private val guideExtra = GuideBar("extra", clearFirst = false)

    /**
     * 逐字照抄 `changeCursor`：先把 1/2 改成 3，再把焦点行改成 2。
     * `focus = -1` 时只做前半段（= 面板收起 / 全部离焦）。
     */
    private fun applyMenuCursor(focus: Int) {
        for (i in menuSelVals.indices) {
            val v = menuSelVals[i]
            if (v == 1 || v == 2) menuSelVals[i] = 3
        }
        if (focus in menuSelVals.indices) menuSelVals[focus] = 2
        AppLog.i("Plamemo", "extra: changeCursor focus=" + focus +
                " → item_01..04 select=" + menuSelVals.joinToString(","))
    }

    // ---------------- EX28-③：选中行"长红线"的绘制取证（`--ei linedbg 1`，默认关）----------------
    //
    // 用户实机反馈：选中那一行"贯穿屏幕的红线"颜色偏深，怀疑画了两遍。
    // 数据侧先做过的扫描（可以复算）：整库 `pm_extra_*` 里引用 `tex#000/0019`（795×22 长线，
    // 图集 tex#000-texture.png 里该 icon 只有两种像素：全透明 16638 个 + **(252,106,127,255)** 852 个，
    // 即线条本体 **完全不透明**）的地方**只有** `pm_extra_panel` 的
    // `bt_{album,music,movie,diary}/{on,over,press}` → `レイヤ1/線選択２クリップ/線選択2` 一处。
    // ⇒ "是不是画了两遍"只能在**部件表**里数、并在**屏幕上**量：这个开关就是干这两件事，
    // 不改变绘制结果。用法：
    //   adb shell am start -n com.plamemo.player/.MainActivity --ei fastboot 1 --ei noop 1 \
    //       --ei extra 1 --ei linedbg 1
    // 日志形如：
    //   lineDbg f=123 base n=1 線選択2@111,-174 z1x1x1 o255 bm16 row=87
    //   linePx f=123 y=87 n=812 mean=(252,106,127) top=((252,106,127),812)
    @Volatile private var lineDbgOn = false
    private var lineDbgSig = ""
    private var lineDbgTick = 0
    private var lineRowY = -1f                 // 这一帧长红线所在的舞台 y（读像素用）
    private var lineProbeAt = -1000

    fun setLineDbg(b: Boolean) { lineDbgOn = b }

    /** 每帧数一遍部件表里的长红线（`tex#000/0019`）：位置 / 缩放 / opa / 混合模式 */
    private fun probeLine(tag: String, parts: List<MotionDoc.Part>) {
        if (!lineDbgOn) return
        val hits = parts.filter { it.icon == "0019" }
        if (hits.isNotEmpty()) lineRowY = hits[0].cy
        val sig = tag + "#" + hits.size + hits.joinToString("|") {
            it.label + "@" + f1(it.cx) + "," + f1(it.cy) + "/z" + f1(it.sx) + "x" + f1(it.sy) +
                    "/o" + f1(it.opa * 255f) + "/bm" + blendFor(it)
        }
        if (sig == lineDbgSig && (lineDbgTick++ % 60 != 0)) return
        lineDbgSig = sig
        AppLog.i("Plamemo", "lineDbg f=" + frameCount + " " + tag + " n=" + hits.size +
                " row=" + f1(lineRowY) + " " + sig)
    }

    /**
     * 沿"选中行"扫一行像素（每 60 帧最多一次）。判据与 _ex25_notes §1.4 的比值写法一致：
     * 图集色 = (252,106,127)；实测众数/均值 ÷ 图集色 ⇒ ≈1 = 单绘、≈2（或明显偏深）= 叠加。
     * 只在 `--ei linedbg 1` 下执行，且读的是**本帧已经画完**的默认帧缓冲。
     */
    private fun linePixelProbe() {
        if (!lineDbgOn || lineRowY < 0f) return
        if (frameCount - lineProbeAt < 60) return
        lineProbeAt = frameCount
        val s = viewS
        val stW = 960f * s
        val xPix = viewX.toInt()
        val w = stW.toInt().coerceIn(1, 4096)
        val bandH = (3f * s).toInt().coerceAtLeast(2)
        val yStage = lineRowY - 1f
        val yPix = ((544f - (yStage + 3f)) * s + viewY).toInt()
        if (yPix < 0) return
        val buf = java.nio.ByteBuffer.allocateDirect(w * bandH * 4)
        try {
            GLES20.glReadPixels(xPix, yPix, w, bandH, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, buf)
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "linePx fail: " + e); return
        }
        buf.rewind()
        var n = 0
        var sr = 0L; var sg = 0L; var sb = 0L
        val cnt = HashMap<Int, Int>()
        for (i in 0 until w * bandH) {
            val r = buf.get().toInt() and 0xFF
            val g = buf.get().toInt() and 0xFF
            val b = buf.get().toInt() and 0xFF
            buf.get(); buf.get()                                   // a
            // "红像素"判据与离线脚本一致：r>190 且 r-g>60 且 r-b>40
            if (r > 190 && r - g > 60 && r - b > 40) {
                n++; sr += r; sg += g; sb += b
                val key = (r shl 16) or (g shl 8) or b
                cnt[key] = (cnt[key] ?: 0) + 1
            }
        }
        if (n == 0) {
            AppLog.i("Plamemo", "linePx f=" + frameCount + " y=" + f1(lineRowY) + " n=0（这一行没红像素）")
            return
        }
        val top = cnt.entries.maxByOrNull { it.value }!!
        val tr = (top.key shr 16) and 0xFF; val tg = (top.key shr 8) and 0xFF; val tb = top.key and 0xFF
        // 比值 = 实测 ÷ 图集（图集 0019 的线条本体 = 252,106,127，完全不透明）
        AppLog.i("Plamemo", "linePx f=" + frameCount + " y=" + f1(lineRowY) + " n=" + n +
                " mean=(" + (sr / n) + "," + (sg / n) + "," + (sb / n) + ")" +
                " top=((" + tr + "," + tg + "," + tb + ")," + top.value + ")" +
                " ratio=" + f2((sr.toFloat() / n) / 252f) + "/" + f2((sg.toFloat() / n) / 106f) +
                "/" + f2((sb.toFloat() / n) / 127f))
    }

    /** 兼容旧字段：`extraSelState` 已由 [menuSelVals] 取代（保留给日志/外部读取） */
    fun extraSelValue(i: Int): Int = menuSelVals.getOrElse(i) { 0 }
    fun setOpa0(b: Boolean) { opa0On = b }
    @Volatile private var motionOnly: String? = null
    fun setMotionOnly(s: String?) { motionOnly = s }

    // 每个包（pm_title / pm_dialog / pm_extra_panel …）一份 MotionDoc；贴图按「包/页」缓存
    private val motionDocs = HashMap<String, MotionDoc?>()
    private val motionPageTex = HashMap<String, Int>()
    private val motionPageSize = HashMap<String, Pair<Int, Int>>()

    /**
     * motion JSON 有两种落盘布局，都要认（`androidResources.noCompress` 只影响压缩，不影响路径）：
     *   · `assets/motion/<pkg>.json`           —— pm_title / pm_dialog / pm_saveload / pm_extra_panel
     *                                             / pm_extra_album / pm_extra_music / pm_extra_movie / pm_extra_memory
     *   · `assets/motion/<pkg>/<pkg>.json`     —— **只有 pm_extra_diary 是这种**：抓包脚本把 JSON 和
     *                                             `tex#00N-texture.png` 一起放进了它自己的目录。
     * 先试第一种，再试第二种；两个都没有才把异常抛给上面的 catch（→ 日志 `motion load fail`）。
     */
    private fun loadMotionJson(pkg: String): String = try {
        assets.open("motion/" + pkg + ".json").bufferedReader().use { it.readText() }
    } catch (e: Throwable) {
        assets.open("motion/" + pkg + "/" + pkg + ".json").bufferedReader().use { it.readText() }
    }

    // EX48-②：UI 线程会预加载（[extraOpenTab] 的 motion(pkg)），GL 线程也会懒加载 ⇒ 加锁，
    // 防止两边同时 put 同一个 HashMap（加载完就只走 containsKey 的快速返回，开销可忽略）。
    @Synchronized
    private fun motion(pkg: String = "pm_title"): MotionDoc? {
        if (motionDocs.containsKey(pkg)) return motionDocs[pkg]
        val d = try {
            val s = loadMotionJson(pkg)
            MotionDoc(s).also {
                AppLog.i("Plamemo", "motion " + pkg + ": " + it.w + "x" + it.h + " / " + it.pages().size + " 页 / easing " + it.easingCount() + " 条")
            }
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "motion load fail " + pkg + ": " + e); null
        }
        motionDocs[pkg] = d
        return d
    }

    /**
     * EX328：滑条"选中态"的内圈 —— **按弧长等距自己画点**的圆角矩形虚线框。
     *
     * 为什么不用数据里的 `gauge_sound_ring`(0075)：那张贴图是 195×27 的**点线**，点的间距沿直边排，
     * 到两端圆角时点会挤在一起（`_cfgfix/ring0075_6x.png`），看上去"四角更厚"。
     * 这里沿圆角矩形的弧长每 `step` 舞台 px 放一颗 `dot`×`dot` 的点（白色 1×1 贴图染色），
     * 直边与圆角密度完全一致；`alpha` 用来做"熄灯"时的 12 帧淡出。
     */
    private fun drawDottedRoundRect(l: Float, t: Float, w: Float, h: Float,
                                    rad: Float, step: Float, dot: Float,
                                    r: Float, g: Float, b: Float, alpha: Float) {
        if (w <= 0f || h <= 0f || alpha <= 0.004f) return
        val rr = rad.coerceAtMost(minOf(w, h) / 2f)
        val straightW = (w - 2 * rr).coerceAtLeast(0f)
        val straightH = (h - 2 * rr).coerceAtLeast(0f)
        val arc = (Math.PI.toFloat() / 2f) * rr
        val total = 2f * straightW + 2f * straightH + 4f * arc
        if (total <= 0.5f) return
        val white = whiteTex
        if (white == 0) return
        var s = 0f
        // 周长分段（顺时针，从顶边左端开始）：
        //   b0 顶边 → b1 右上圆角 → b2 右边 → b3 右下圆角 → b4 底边 → b5 左下圆角 → b6 左边 → b7 左上圆角
        val b0 = straightW
        val b1 = b0 + arc
        val b2 = b1 + straightH
        val b3 = b2 + arc
        val b4 = b3 + straightW
        val b5 = b4 + arc
        val b6 = b5 + straightH
        while (s < total) {
            var px = 0f
            var py = 0f
            when {
                s < b1 -> {                       // 顶边 + 右上圆角
                    if (s < b0) { px = l + rr + s; py = t }
                    else {
                        val a = (s - b0) / rr
                        px = l + w - rr + rr * Math.sin(a.toDouble()).toFloat()
                        py = t + rr - rr * Math.cos(a.toDouble()).toFloat()
                    }
                }
                s < b3 -> {                       // 右边 + 右下圆角
                    if (s < b2) { px = l + w; py = t + rr + (s - b1) }
                    else {
                        val a = (s - b2) / rr
                        px = l + w - rr + rr * Math.cos(a.toDouble()).toFloat()
                        py = t + h - rr + rr * Math.sin(a.toDouble()).toFloat()
                    }
                }
                s < b5 -> {                       // 底边 + 左下圆角
                    if (s < b4) { px = l + w - rr - (s - b3); py = t + h }
                    else {
                        val a = (s - b4) / rr
                        px = l + rr - rr * Math.sin(a.toDouble()).toFloat()
                        py = t + h - rr + rr * Math.cos(a.toDouble()).toFloat()
                    }
                }
                else -> {                         // 左边 + 左上圆角
                    if (s < b6) { px = l; py = t + h - rr - (s - b5) }
                    else {
                        val a = ((s - b6) / rr).coerceIn(0f, 1f)
                        px = l + rr - rr * Math.cos(a.toDouble()).toFloat()
                        py = t + rr - rr * Math.sin(a.toDouble()).toFloat()
                    }
                }
            }
            drawQuad(white, 1f, 1f, 0f, 0f, 1f, 1f,
                px - dot / 2f, py - dot / 2f, dot, dot, r, g, b, alpha)
            s += step
        }
    }

    /**
     * EX328：给"点亮/按住"的那根滑条画内圈。位置取**该行胶囊**的矩形（0071/0072），内缩 4 舞台 px，
     * 颜色取数据里 0075 的 (64,160,224)；亮度：点亮 = 1、`out` 的 12 帧里线性淡出。
     */
    private fun drawCfgSliderRing(parts: List<MotionDoc.Part>, dx: Float, k: Float, dyOff: Float) {
        val row = if (cfgDragRow >= 0) cfgDragRow else cfgLitRow
        if (row < 0) return
        // 该行的 cy：用同一行的 cursor 底（label=cursorbase）定位
        val base = parts.firstOrNull { it.label == "cursorbase" }
        val cyRow = base?.cy ?: return
        val caps = parts.firstOrNull {
            (it.icon == "0071" || it.icon == "0072") && Math.abs(it.cy - cyRow) < 10f
        } ?: return
        val sz = motionPartSize("config", caps) ?: return
        val l = caps.cx + dx - sz.first / 2f
        val t = caps.cy - sz.second / 2f
        // 熄灯淡出（12 帧）
        var a = 1f
        if (cfgDragRow < 0 && row == cfgSliderOutRow) {
            val left = (cfgSliderOutUntil - android.os.SystemClock.uptimeMillis()) / (12 * 1000f / 60f)
            a = left.coerceIn(0f, 1f)
        }
        if (a <= 0.004f) return
        val inset = 4f
        drawDottedRoundRect(l + inset, t + inset, sz.first - inset * 2, sz.second - inset * 2,
            (sz.second - inset * 2) / 2f, 5f, 2f,
            64f / 255f, 160f / 255f, 224f / 255f, a)
    }

/**
     * EX502（用户："杂色像素级清理"）：`pm_backlog` 的 `tex#000` 里三张选中胶囊
     * 0002(862×28) / 0003(862×58) / 0004(862×86) 的**外沿**有一圈抗锯齿/更亮的描边，
     * 2.08× 线性放大后被采成一条浅色带（就是"人名下面那点杂色"）。
     *
     * 处理：①矩形内 alpha<64 的像素清成全透明；②再把矩形**最外 1 px** 也清掉
     * （RL 边界的抗锯齿就是它）；③顺带把上/下边各 1 px 清掉 —— 胶囊是圆角矩形，
     * 直边像素整列清掉不会伤到实体（实体在中间 6 px 以上）。
     */
    private fun cleanBacklogCapsules(src: android.graphics.Bitmap): android.graphics.Bitmap {
        val bmp = src.copy(android.graphics.Bitmap.Config.ARGB_8888, true) ?: return src
        runCatching {
            val rects = intArrayOf(
                1, 719, 862, 28,     // 0002
                1, 659, 862, 58,     // 0003
                1, 571, 862, 86      // 0004
            )
            var cleared = 0
            var k = 0
            while (k < rects.size) {
                val x0 = rects[k].coerceIn(0, bmp.width - 1)
                val y0 = rects[k + 1].coerceIn(0, bmp.height - 1)
                val w = rects[k + 2].coerceAtMost(bmp.width - x0)
                val h = rects[k + 3].coerceAtMost(bmp.height - y0)
                if (w > 2 && h > 2) {
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, x0, y0, w, h)
                    for (yy in 0 until h) {
                        for (xx in 0 until w) {
                            val i = yy * w + xx
                            val a = px[i] ushr 24
                            val edge = xx == 0 || yy == 0 || xx == w - 1 || yy == h - 1
                            if (a < 64 || (edge && a < 250)) { px[i] = 0; cleared++ }
                        }
                    }
                    bmp.setPixels(px, 0, w, x0, y0, w, h)
                }
                k += 4
            }
            AppLog.i("Plamemo", "backlog capsule fringe cleaned: " + cleared + " px")
        }.onFailure { AppLog.i("Plamemo", "backlog capsule clean fail: " + it) }
        return bmp
    }

    /** EX325：把 `config`/`tex#000` 里胶囊（0071/0072）矩形内 alpha < 64 的"毛边"像素清成完全透明 */
    private fun cleanCapsuleFringe(src: android.graphics.Bitmap): android.graphics.Bitmap {
        // BitmapFactory 解出来的是**不可变**的（setPixels 会抛 IllegalStateException）⇒ 先拷一份可变位图
        val bmp = src.copy(android.graphics.Bitmap.Config.ARGB_8888, true) ?: return src
        runCatching {
            val rects = intArrayOf(603, 37, 203, 35,   // 0071
                                   344, 183, 142, 35)  // 0072
            val x0 = rects[0].coerceAtLeast(0)
            val y0 = rects[1].coerceAtLeast(0)
            val w = rects[2].coerceAtMost(bmp.width - x0)
            val h = rects[3].coerceAtMost(bmp.height - y0)
            var cleared = 0
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, x0, y0, w, h)
            for (i in px.indices) {
                if ((px[i] ushr 24) in 1..63) { px[i] = 0; cleared++ }
            }
            bmp.setPixels(px, 0, w, x0, y0, w, h)
            val x1 = rects[4].coerceAtLeast(0)
            val y1 = rects[5].coerceAtLeast(0)
            val w1 = rects[6].coerceAtMost(bmp.width - x1)
            val h1 = rects[7].coerceAtMost(bmp.height - y1)
            val px1 = IntArray(w1 * h1)
            bmp.getPixels(px1, 0, w1, x1, y1, w1, h1)
            for (i in px1.indices) {
                if ((px1[i] ushr 24) in 1..63) { px1[i] = 0; cleared++ }
            }
            bmp.setPixels(px1, 0, w1, x1, y1, w1, h1)
            AppLog.i("Plamemo", "config capsule fringe cleaned: " + cleared + " px")
        }.onFailure { AppLog.i("Plamemo", "capsule fringe clean fail: " + it) }
        return bmp
    }

    /** 无损 PNG（assets/motion/<包>/tex#00N-texture.png）——UI 不能走有损 WebP */    private fun motionPage(pkg: String, name: String): Int {
        val key = pkg + "/" + name
        motionPageTex[key]?.let { return it }
        return try {
            // 关键：必须 **inPremultiplied = false**。
            // BitmapFactory 默认把 ARGB_8888 解成「内存中预乘 alpha」的位图，
            // 而我们的着色器是按「直通 alpha」写的（color.rgb * uColor，再 SRC_ALPHA 混合），
            // 于是 alpha 被乘了两次 —— 表现就是整屏偏暗、白色罩层变成一圈灰环。
            val opt = BitmapFactory.Options().apply { inPremultiplied = false }
            // 2026-11-11（EX241）：PNG 缺失时回退 `webp/motion/<pkg>.psb.m/<name>-texture.webp`。
            // 全量包的 `assets/` 树里有些包只留了 webp（如 `pm_skinship_bg`），只认 PNG 会让背景全黑。
            val bmp = runCatching {
                assets.open("motion/" + pkg + "/" + name + "-texture.png")
                    .use { BitmapFactory.decodeStream(it, null, opt) }
            }.getOrNull() ?: assets.open("webp/motion/" + pkg + ".psb.m/" + name + "-texture.webp")
                .use { BitmapFactory.decodeStream(it, null, opt) } ?: return 0
            // EX325（用户："外层胶囊有灰色的点…要不然直接像素级去掉"）：**像素级**清掉胶囊外缘的
            // 半透明"毛边"。实测（`_cfgfix/dots_probe.txt`）：胶囊左边外沿有一列 alpha≈0.3 的抗锯齿像素，
            // 2.08 倍线性放大后按采样网格**时有时无** ⇒ 在蓝色选中条上显成一串深色小点（白底时看不出来）。
            // 这里只对 `config` 的 `tex#000` 页、且只在 0071/0072（胶囊帧）的矩形内，把 alpha < 64 的像素清零，
            // 边缘因此变成"硬边"（放大会是整齐的台阶，不再是断续的点），其它图标/页面一律不动。
            val texBmp = when {
                pkg == "config" && name == "tex#000" -> cleanCapsuleFringe(bmp)
                else -> bmp
            }
            motionPageSize[key] = texBmp.width to texBmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, texBmp, 0)
            if (texBmp !== bmp) texBmp.recycle()
            bmp.recycle()
            motionPageTex[key] = id[0]
            id[0]
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "motion page fail " + key + ": " + e); 0
        }
    }

    /**
     * 把一个 doc 的部件按 k 缩放、垂直居中放进 960×544 舞台后绘制。
     * 原版各面板的 canvas 不一样（pm_title 960×544、pm_dialog/pm_extra_* 1280×720），
     * 以前是每个面板各写一套 0.75 硬编码；现在统一由 doc 的 screenSize 换算。
     *
     * @return 本帧"真的画上去的面积"占整屏的比例（Σ 部件面积×不透明度 / 960×544，上限 1）。
     *         EX24 的撤黑判据就用它（见 [COVER_READY]）：贴图没上传（`motionPage` 返回 0）或
     *         被跳过的部件不计入 —— 这是"屏上已经有像素"的唯一可靠证据。
     */
    // EX638：drawMotionParts 内的 GL 状态去重缓存（入口重置为无效，只在本函数内有效）
    private var qBlend = Int.MIN_VALUE
    private var qTex = -1
    private var qMaskMul = -1f
    private var qCut = -1f
    private var qCutRef = -1f
    private var qWedgeOn = -1f
    private var qAlpha = -1f
    private var qRotSin = Float.NaN
    private var qRotCos = Float.NaN
    private var qPivotX = Float.NaN
    private var qPivotY = Float.NaN
    private var qTex0 = false
    private var qVerts = false
    private fun drawMotionParts(pkg: String, parts: List<MotionDoc.Part>, k: Float, dyOff: Float,
                                alpha: Float, dy: Float = 0f): Float {
        if (alpha <= 0.004f) return 0f
        // EX290：EXTRA 左侧标签的 ox 修正放在**这个总出口**——菜单态（选中但没开页面）不走进页面那条分支，
        // 只在 drawExtraBasePanel 里加会漏（用户 2026-11-13 抓到的就是这个状态）。
        if (pkg == "pm_extra_panel") fixTabLabelOx(parts)
        // EX30：本帧"真的交给 GL 的部件数"——`screenParts` 以前只声明、只归零、**从不赋值**，
        // 于是 `blankFrame` 每帧都误报、`flickdbg` 的 `parts=` 永远是 0（排查黑帧时被它误导过）。
        //
        // EX33-④：改成**只在真的把四边形交给 GL 之后**才 +1（以前是 `+= parts.size`，数的是"打算画
        // 多少"）。差别是实测出来的：用户报的"切选项时不时黑屏"抓到的一帧是
        //   `screenLum mean=0.0 dark%=100 parts=17 fade=0 motion=pm_extra_music st=normal anim=normal@0.0`
        // —— 17 个部件全被 `motionPage()==0` / `opa<=0.004` 跳过，屏幕上纯黑，可 `parts` 却是 17，
        // 于是 [onDrawFrame] 的"空帧兜底"没被触发。现在 `parts=T` 是要画、`screenParts=D` 是真画。
        screenPartsTried += parts.size
        val doc = motion(pkg) ?: return 0f
        GLES20.glUseProgram(program)
        // EX638：入口重置去重缓存（保证第一部件全设，别的绘制路径改过的状态不会被误用）
        qBlend = Int.MIN_VALUE; qTex = -1; qMaskMul = -1f; qCut = -1f; qCutRef = -1f
        qWedgeOn = -1f; qAlpha = -1f; qRotSin = Float.NaN; qRotCos = Float.NaN
        qPivotX = Float.NaN; qPivotY = Float.NaN; qTex0 = false; qVerts = false
        var cover = 0f
        if (mpDbg++ < 24) {
            AppLog.i("Plamemo", "drawMotionParts " + pkg + " n=" + parts.size + " k=" + k + " dy=" + dyOff + " a=" + alpha)
            for (i in 0 until minOf(3, parts.size)) {
                val q = parts[i]
                AppLog.i("Plamemo", "   part " + q.label + " " + q.tex + "/" + q.icon +
                        " @" + q.cx.toInt() + "," + q.cy.toInt() + " " + q.sx + "x" + q.sy + " opa=" + q.opa)
            }
        }
        if (blackDbgOn) {
            lastDrawInfo = pkg + " n=" + parts.size + " a=" + f2(alpha) + " k=" + f2(k) +
                " :: " + parts.take(4).joinToString(" | ") {
                    it.label + "/" + it.tex + "/" + it.icon + " opa=" + f1(it.opa) +
                    " tex=" + (motionPageTex[pkg + "/" + it.tex] ?: 0)
                }
        }
        for (p in parts) {
            val opa = p.opa * alpha
            if (opa <= 0.004f) continue
            motionOnly?.let { if (!p.label.startsWith(it)) continue }
            motionSkip?.let { if (p.label.startsWith(it)) continue }
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val pg = motionPage(pkg, p.tex); if (pg == 0) continue
            screenParts++                      // EX33-④：真的要把四边形交出去了才算"画了"
            val (pw, ph) = motionPageSize[pkg + "/" + p.tex] ?: (1024 to 1024)
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            // 帧上的 ox/oy 是「图标锚点偏移」（原点 = 图标 originX/Y + ox/oy）；只有 pm_skinship 用到
            val iox = ic.ox + (if (p.hasOxy) p.ox else 0f)
            val ioy = ic.oy + (if (p.hasOxy) p.oy else 0f)
            val x = (p.cx - iox * p.sx) * k
            val y = (p.cy - ioy * p.sy) * k + dyOff + dy
            // EX638：视口裁剪 —— x/y 恒为 960×544 舞台空间（uStage 固定），屏幕外部件直接跳过省 draw call
            // 只裁「无旋转、无 mesh」的普通部件（旋转/mesh 的包围盒不准，保守照画）。
            if (p.angle == 0f && p.mesh == null &&
                (x + w < -8f || x > fboW + 8f || y + h < -8f || y > fboH + 8f)) continue
            cover += w * h * opa / (960f * 544f)          // EX24：撤黑判据的分子（真的画了才算）
            if (p.angle != 0f) {
                val rad = Math.toRadians(p.angle.toDouble())
                rotSin = Math.sin(rad).toFloat(); rotCos = Math.cos(rad).toFloat()
                // 旋转轴是**层锚点**（= 图标原点所在处），不是四边形中心。
                // 证据：进度环的两个掩膜 0095/0094 的 origin 在圆心（1,21 / 21,21），按四边形中心转会
                // 变成「绕圆外一点公转」，环是一跳一跳的（用户 2026-11-05 反馈「不是均匀转的」）。
                // EX479：同组图层（摩天轮轮子+轿厢）要绕**组锚点**转，各转各的会让轿厢原地打转
                val pxr = if (p.hasPivot) p.pivotX else p.cx
                val pyr = if (p.hasPivot) p.pivotY else p.cy
                rotPx = pxr * k
                rotPy = pyr * k + dyOff + dy
            } else resetRot()
            val bm = blendFor(p)
            if (bm != qBlend) { setBlend(bm); qBlend = bm }   // EX638：混合模式去重
            // EX401（用户："continue 子层的细线粗细不一致"）：那根线是 `line` 层（icon 0019）的**位图**，
            // 里面是 1px 括号线；整张 2.08× 放大时 GL_LINEAR 把 1px 插成 2/3px 交替 ⇒ 一段粗一段细。
            // 这一类用 NEAREST 画（见 drawQuad 的 nearest 参数）。
            // EX402（用户："子层用 nearest 感觉颜色还变白了，如果是这个原因就恢复"）：确实是 NEAREST 的锅 ——
            // 那张括号位图的 1px 线两侧是**抗锯齿灰**，NEAREST 只取一个像素就能把灰边丢成纯白（看着发亮）。
            // 所以回退到 LINEAR；细线的粗细不均匀问题见下方"细长条像素对齐"（只对齐几何、不改采样）。
            val nearestTex = false
            if (drawLogOn && AppLog.drawOn) {
                // EX502 绘制输出：帧号 / 包 / 部件 / 图标 / 矩形 / 不透明度 / 混合 / 旋转
                AppLog.draw("f=" + frameCount + " " + pkg + " " + p.label + " " + p.tex + "#" + p.icon +
                    " x=" + f1(x) + " y=" + f1(y) + " w=" + f1(w) + " h=" + f1(h) +
                    " opa=" + f2(p.opa * alpha) + " bm=" + p.bm +
                    (if (p.angle != 0f) " ang=" + f1(p.angle) else "") +
                    (if (p.clip != null) " clip=" + p.clip!!.joinToString(",") { f1(it) } else ""))
            }
            applyClip(p.clip, k, dyOff + dy)
            // EX38：带 mesh 的部件不走整块四边形 —— 按 4×4 网格细分三角形（纸张卷页）
            var meshDrawn = false
            val mp = p.mesh
            val mr = p.meshRect
            if (mp != null && mr != null && p.angle == 0f) {
                // 退化保护：任何一步不成立就退回普通 quad（绝不留空/黑屏）
                meshDrawn = drawMeshQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
                    x, y, w, h,
                    mr[0] * k, mr[1] * k + dyOff + dy, mr[2] * k, mr[3] * k,
                    mp, p.meshOwn, opa)
            }
            var qx = x; var qy = y; var qw = w; var qh = h
            // EX401（用户："continue 子层的细线粗细不一致"）：1 舞台 px ≈ 2.08 设备 px 的细线，
            // 如果四边形的边不在设备像素栅格上，GPU 光栅化会一行 2px 一行 3px 交替（还有半透明边），
            // 看起来就是"一段粗一段细"。只对**细长条**（设备宽或高 < 2.5 px）且无旋转/无网格/无翻转的
            // 部件做像素对齐：位置与厚度都取整到设备像素。粗部件/旋转部件一概不动。
            if (p.angle == 0f && mp == null && !p.flipX && !p.flipY) {
                val sd = if (stageRect.size == 4 && stageRect[2] > 0) stageRect[2] / 960f else 2.0834f
                if (qh * sd < 2.5f) {
                    qh = Math.round(qh * sd).toFloat().coerceAtLeast(1f) / sd
                    qy = Math.round(qy * sd) / sd
                }
                if (qw * sd < 2.5f) {
                    qw = Math.round(qw * sd).toFloat().coerceAtLeast(1f) / sd
                    qx = Math.round(qx * sd) / sd
                }
            }
            if (p.flipX) { qx = x + w; qw = -w }
            if (p.flipY) { qy = y + h; qh = -h }
            // EX324（用户："选中态好像真有变亮吧，查查源码"）：**确实是变亮**。
            // 依据 `third_party/eluna/crates/eluna/src/emote.rs:3495-3504`（反汇编对过原生）：
            //   帧上的 `bm` 低 4 位选 D3D 混合方程，**高 4 位 0x10 = MODULATE2X**（默认 bm=0x10），
            //   而 `color` 是**四角顶点色**、中性值是 **0x808080FF**（0.5）—— 0.5×2 = 1.0 才是原色。
            //   ⇒ 有效倍数 = **2 × c/255**（饱和到 1）。所以 `0x999999` = 0.6×2 = **1.2 倍（更亮）**、
            //   `0x666666` = 0.8 倍（略暗，缩略图的"压暗"就是这个）、`0xFFFFFF` = 2 倍（打亮到纯白）。
            // 以前我们按 0..1 直接乘 ⇒ 0x99 变成 0.6 倍（更暗）—— 这就是"选中态发紫"的根因。
            var cr = 1f; var cg = 1f; var cb = 1f
            if (p.hasColor && p.color != 0 && p.color != -1) {
                val ci = p.color
                // 不能钳到 1：MODULATE2X 的"亮"就是靠 >1 的倍数再让 GPU 每通道饱和（0x99 ⇒ 1.2×）
                cr = ((ci shr 16) and 0xFF) / 127.5f
                cg = ((ci shr 8) and 0xFF) / 127.5f
                cb = (ci and 0xFF) / 127.5f
            } else if (isCfgRowOn(p)) {
                // EX444：CONFIG 选中行的文字是 **MODULATE2X 2×**（见 isCfgRowOn）——
                // 原本灰色的字乘 2 后每通道饱和 ⇒ PC 上那种"很白"；加法做不到（会把蓝底加进来）。
                cr = 2f; cg = 2f; cb = 2f
            }
            // EX325（用户："外层胶囊有灰点，像没裁好"）：**图集渗色**。GL_LINEAR 采样会在图标边缘
            // 把图集里**相邻图标**的像素混进来（`tex#000` 里 0071 左边紧挨着另一张 203×35 的图、只隔 1~2px；
            // 字体那条管线早就为此 inset 过）。胶囊圆角边缘是半透明的，渗进来的邻居像素就沿左端弧线显成一串"灰点"，
            // 而圆角外正好是蓝色高亮 ⇒ 特别显眼。修法：源矩形**向内 inset 半个纹素**（0.5px）。
            // EX326：FBO 里是 **1:1** —— 目的像素中心正好落在纹素**边界**上，0.5 纹素的内缩不够
            // （采样变成"本图标 50% + 邻居 50%"，沿胶囊外沿连成一条深灰线）。大图（≥32px，面板/胶囊/卡片这类）
            // 内缩 **1 整纹素**，小图标（页签圈 15×15 之类）保持 0.5，免得把图形明显缩掉。
            val ins = if (ic.w >= 32f) 1f else 0.5f
            if (!meshDrawn) {
                // EX638：内联 drawQuad + GL 状态去重（常量项相同就跳过，每部件不同的照常设）
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                if (pg != qTex) { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pg); qTex = pg }
                if (nearestTex) {
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                }
                if (!qTex0) { GLES20.glUniform1i(uTex, 0); qTex0 = true }
                val mm = if (maskMulOn) 1f else 0f
                if (mm != qMaskMul) { GLES20.glUniform1f(uMaskMul, mm); qMaskMul = mm }
                if (rotSin != qRotSin || rotCos != qRotCos) { GLES20.glUniform2f(uRot, rotSin, rotCos); qRotSin = rotSin; qRotCos = rotCos }
                if (rotPx != qPivotX || rotPy != qPivotY) { GLES20.glUniform2f(uPivot, rotPx, rotPy); qPivotX = rotPx; qPivotY = rotPy }
                GLES20.glUniform4f(uUV, (ic.left + ins * 0.5f) / pw, (ic.top + ins * 0.5f) / ph, (ic.w - ins) / pw, (ic.h - ins) / ph)
                GLES20.glUniform2f(uPos, qx, qy)
                GLES20.glUniform2f(uSize, qw, qh)
                val cutEff = if (forceCut > 0.5f) 1f else 0f
                if (cutEff != qCut) { GLES20.glUniform1f(uCut, cutEff); qCut = cutEff }
                val cutRefVal = if (cutEff > 0.5f) cutRefWrite else 0.02f
                if (cutRefVal != qCutRef) { GLES20.glUniform1f(uCutRef, cutRefVal); qCutRef = cutRefVal }
                if (qWedgeOn != 0f) { GLES20.glUniform1f(uWedgeOn, 0f); qWedgeOn = 0f }
                if (qAlpha != 1f) { GLES20.glUniform1f(uAlpha, 1f); qAlpha = 1f }
                GLES20.glUniform4f(uColor, cr, cg, cb, opa)
                if (!qVerts) {
                    quad.position(0)
                    GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
                    GLES20.glEnableVertexAttribArray(aPos)
                    quad.position(2)
                    GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, quad)
                    GLES20.glEnableVertexAttribArray(aUV)
                    qVerts = true
                }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                if (nearestTex) {
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                }
            }
        }
        applyClip(null, k, dyOff + dy)
        resetRot(); setBlend(0)
        frameCover += minOf(cover, 1f)
        return minOf(cover, 1f)
    }
    /** EX638：批处理顶点缓冲（复用，按需扩容）。顶点布局 (worldX,worldY,uvU,uvV) 16 字节/顶点。 */
    private var batchVertsBuf: FloatBuffer = ByteBuffer.allocateDirect(65536 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    // EX645 临时诊断：批次外 fallback 计数（只打前 40 条，定位 fallback=54 的原因）
    @Volatile private var fbDbg = 0

    /**
     * EX638：批处理版 drawMotionParts（只用于日程地图）。把「同贴图 + 同混合」的部件合并成一次 draw call，
     * 用 uPos=0/uSize=1/uUV=(0,0,1,1) 直通逐顶点世界坐标/UV；同一 shader，不改着色器。
     * 不可批处理（旋转/裁剪/mesh/翻转/颜色/非全不透明）→ fallback 走原 drawMotionParts。
     */
    private fun drawMotionPartsBatch(pkg: String, parts: List<MotionDoc.Part>, k: Float, dyOff: Float, alpha: Float): Float {
        if (alpha <= 0.004f) return 0f
        screenPartsTried += parts.size
        val doc = motion(pkg) ?: return 0f
        var cover = 0f
        val groups = LinkedHashMap<Long, ArrayList<Float>>()
        fun flushBatch() {
            if (groups.isEmpty()) return
            // 每次 flush 都要重设 uniforms（中间的 drawMotionParts 会改状态）
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            resetRot()
            GLES20.glUniform2f(uRot, 0f, 1f)
            GLES20.glUniform2f(uPivot, 0f, 0f)
            GLES20.glUniform2f(uPos, 0f, 0f)
            GLES20.glUniform2f(uSize, 1f, 1f)
            GLES20.glUniform4f(uUV, 0f, 0f, 1f, 1f)
            GLES20.glUniform1f(uAlpha, 1f)
            GLES20.glUniform4f(uColor, 1f, 1f, 1f, 1f)
            GLES20.glUniform1f(uMaskMul, 0f)
            GLES20.glUniform1f(uUseMask, 0f)
            GLES20.glUniform1f(uProgress, 0f)
            GLES20.glUniform1f(uVague, 0f)
            GLES20.glUniform1f(uCut, 0f)
            GLES20.glUniform1f(uCutRef, 0.02f)
            GLES20.glUniform1f(uWedgeOn, 0f)
            for ((key, g) in groups) {
                val pg2 = (key shr 32).toInt()
                val bm2 = (key and 0xFFFFFFFFL).toInt()
                setBlend(bm2)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pg2)
                GLES20.glUniform1i(uTex, 0)
                if (g.size > batchVertsBuf.capacity()) {
                    var cap = batchVertsBuf.capacity()
                    while (cap < g.size) cap *= 2
                    batchVertsBuf = ByteBuffer.allocateDirect(cap * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                }
                batchVertsBuf.clear()
                for (f in g) batchVertsBuf.put(f)
                batchVertsBuf.flip()
                GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, batchVertsBuf)
                GLES20.glEnableVertexAttribArray(aPos)
                batchVertsBuf.position(2)
                GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, batchVertsBuf)
                GLES20.glEnableVertexAttribArray(aUV)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, g.size / 4)
            }
            groups.clear()
        }
        for (p in parts) {
            val opa = p.opa * alpha
            if (opa <= 0.004f) continue
            motionOnly?.let { if (!p.label.startsWith(it)) continue }
            motionSkip?.let { if (p.label.startsWith(it)) continue }
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val pg = motionPage(pkg, p.tex); if (pg == 0) continue
            screenParts++
            val (pw, ph) = motionPageSize[pkg + "/" + p.tex] ?: (1024 to 1024)
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            val iox = ic.ox + (if (p.hasOxy) p.ox else 0f)
            val ioy = ic.oy + (if (p.hasOxy) p.oy else 0f)
            val x = (p.cx - iox * p.sx) * k
            val y = (p.cy - ioy * p.sy) * k + dyOff
            if (p.angle == 0f && p.mesh == null &&
                (x + w < -8f || x > fboW + 8f || y + h < -8f || y > fboH + 8f)) continue
            val batchable = p.angle == 0f && p.clip == null && p.mesh == null && !p.flipX && !p.flipY && !p.hasColor && opa >= 0.999f
            if (!batchable) {
                flushBatch()                                      // 先冲掉已积累的批次（保序）
                drawMotionParts(pkg, listOf(p), k, dyOff, alpha)   // 再按原路径画这一个
                continue
            }
            cover += w * h * opa / (960f * 544f)
            val ins = if (ic.w >= 32f) 1f else 0.5f
            val u0 = (ic.left + ins * 0.5f) / pw
            val v0 = (ic.top + ins * 0.5f) / ph
            val u1 = (ic.left + ic.w - ins * 0.5f) / pw
            val v1 = (ic.top + ic.h - ins * 0.5f) / ph
            val bm = blendFor(p)
            val key = (pg.toLong() shl 32) or (bm.toLong() and 0xFFFFFFFFL)
            var g = groups[key]
            if (g == null) { g = ArrayList(); groups[key] = g }
            val xr = x + w; val yb = y + h
            // 2 个三角形 6 顶点：(x,y)(x+w,y)(x+w,y+h)(x,y)(x+w,y+h)(x,y+h)
            g.add(x); g.add(y); g.add(u0); g.add(v0)
            g.add(xr); g.add(y); g.add(u1); g.add(v0)
            g.add(xr); g.add(yb); g.add(u1); g.add(v1)
            g.add(x); g.add(y); g.add(u0); g.add(v0)
            g.add(xr); g.add(yb); g.add(u1); g.add(v1)
            g.add(x); g.add(yb); g.add(u0); g.add(v1)
        }
        flushBatch()   // 收尾
        applyClip(null, k, dyOff)
        resetRot(); setBlend(0)
        frameCover += minOf(cover, 1f)
        return minOf(cover, 1f)
    }

    /**
     * 裁剪窗（type=7 `clip`）→ `glScissor`。`clip` 是**舞台坐标**的 `[x,y,w,h]`（左上角+宽高），
     * 这里按 `onSurfaceChanged` 记下的 `viewS/viewX/viewY` 换算成 Surface 像素，并翻转 y（GL 原点在左下）。
     * 传 null = 关闭裁剪。只在矩形变化时发 GL 调用。
     */
    private fun applyClip(clip: FloatArray?, k: Float, dyOff: Float) {
        if (clip == null) {
            if (clipOn) { GLES20.glDisable(GLES20.GL_SCISSOR_TEST); clipOn = false }
            return
        }
        // EX326：换算到**当前目标**（FBO 模式 1:1；直画模式走信箱映射）
        val s = tgtS
        val x = (clip[0] * k * s + tgtX).toInt()
        // 舞台 y 向下；像素 y 向上 ⇒ 用 (544 - (y + h)) 翻
        val yTop = (clip[1] * k + dyOff)
        val y = ((544f - (yTop + clip[3] * k)) * s + tgtY).toInt()
        val w = (clip[2] * k * s).toInt()
        val h = (clip[3] * k * s).toInt()
        // EX444：退化矩形（掩膜收到 0）必须**关掉** scissor。以前直接 return，上一帧的裁剪窗
        // 会继续裁后面的所有绘制（HELP 收起最后几帧"闪一下"就是这个）。
        if (w <= 0 || h <= 0) {
            if (clipOn) { GLES20.glDisable(GLES20.GL_SCISSOR_TEST); clipOn = false }
            return
        }
        if (!clipOn) { GLES20.glEnable(GLES20.GL_SCISSOR_TEST); clipOn = true }
        GLES20.glScissor(x, y, w, h)
    }
    private var clipOn = false

    // ===== 粒子（`type=4` 发射器；默认关闭，`--ei particles 1` 打开）=====
    // 数据给的字段：`particle`(发射间隔帧) / `particleMaxNum` / `particleDeleteOutsideScreen`
    // / `particleMotionList` / `prt{fmin,fmax,vmin,vmax,zmin,zmax}` / `angle` / `zx,zy`(区域)。
    // 寿命不再硬编码 48：改成**粒子动作自己的 `lastTime`**（bt_START/star=121、TITLE_MENU_BASE/star=48）；
    // `particleDeleteOutsideScreen=1` 的发射器另外加一条「出屏即删」。
    // ⚠️ 仍未取证（见 work/_pc_particle.md）：录屏里标题卡胶囊周围**看不到粒子**（163 帧背景差分
    //    落在噪声底），菜单粉点的寿命中位 **6 帧** 且**从未出屏**——所以真实的回收机制
    //    （引擎常数寿命？动作播完？）仍然不知道；这里只把数据里有的字段接上，不做猜测性微调。
    private class Px {
        var x = 0f; var y = 0f; var vx = 0f; var vy = 0f
        var sc = 1f; var age = 0f; var life = 48f
        var deleteOutside = false
        /** 是否曾经进入过画面（引擎 `[particle+0x18E]`）：没进过画面的粒子不会被"出屏"删掉 */
        var entered = false
        /** 发射器那层的透明度（particleInheritOpacity=1 ⇒ 出生时继承一次） */
        var opa = 1f
        var obj = ""; var st = ""
    }
    /** EX410（用户："卡片点 START 后的粒子不会立刻清除，进菜单还能看到在原 start 位置消失"）：
     *  给 MainActivity 一个显式的清粒子入口，在 `enterMenu()` 里调一次。
     *
     *  EX412：改成**只置标志、由 GL 线程真正清**。以前这里直接 `pxList.clear()` 是从 UI 线程
     *  改渲染持有者的 ArrayList（与 EX399 的 ConcurrentModificationException 同一类竞态），
     *  清理与"同帧新生成"还会互相插队 ⇒ 转场里仍能看到没清干净的粒子。 */
    fun clearParticlesNow() { pxClearReq = true }

    private val pxList = ArrayList<Px>()
    private var pxTick = 0
    private var pxDbg = 0
    private var pxDbgTick = 0
    // EX377（用户 E2："要"）：光标星芒**默认开**。`--ei particles 0` 可关掉做 A/B。
    @Volatile private var particlesOn = true
    fun setParticles(b: Boolean) { particlesOn = b }
    /** `--ei prad N`：粒子出生半径（舞台 px）；-1 = 按数据（默认点发射）。EX399 A/B 用 */
    @Volatile private var pxRadiusPx = -1f
    fun setParticleRadius(r: Float) { pxRadiusPx = r }
    /** 出生矩形的一半（舞台 px）；-1 = 不用（退回源码 ±16）。标题菜单每帧按光标矩形灌进来。 */
    @Volatile private var pxHalfW = -1f
    @Volatile private var pxHalfH = -1f
    /** EX411：卡片 START 的发射器没有 coord，必须用"按钮胶囊画出来的那个矩形"覆盖它的出生点 */
    @Volatile private var pxOvX = Float.NaN
    @Volatile private var pxOvY = Float.NaN
    /** 切界面时清空粒子与发射器状态（标题卡/菜单/EXTRA 之间的切换） */
    fun resetParticles() {
        // EX420（真机崩溃实锤）：这里原来直接 clear 两张表，而 `pxList/pxEm` 是 **GL 线程**独占的 ——
        // 20:15:33 抓到的 `FATAL EXCEPTION: GLThread / ConcurrentModificationException at
        // StageRenderer.updateParticles(StageRenderer.kt:12940)` 就是卡片→菜单那一拍 `setTitle→resetParticles`
        // 在 UI 线程清表、GL 线程正在 `pxList.iterator()` 造成的（与 EX399 同类）。现在只置标志，
        // 由 GL 线程在 `updateParticles` 开头 / 粒子块入口消费。
        pxClearReq = true
        pxLastMs = 0L
    }

    /** 每个发射器的运行状态（按 label 区分）。引擎里 trigger=1 的那颗是"边沿脉冲"，只在激活时爆一次。 */
    private class PxEm {
        var timer = 0f
        var fired = false
        var lastSeen = 0L
        /** EX412：上一次爆在第几个循环周期（-1 = 还没爆过）；周期变了才重新上膛 */
        var firedCyc = -1
    }
    /** EX412：UI 线程请求清粒子（见 clearParticlesNow）；只在 GL 线程消费 */
    @Volatile private var pxClearReq = false
    /** EX412：`--ei pxdbg 1` 逐帧打印标题粒子状态（发射器坐标/出生框/是否生成） */
    @Volatile private var pxDbgOn = false
    fun setPxDbg(b: Boolean) { pxDbgOn = b; runCatching { motion()?.emitterDbg = b } }
    /** EX412：`--ei pxbm N` 强制粒子混合（-1 = 按数据；0 = alpha；17 = 加法），做可见性 A/B */
    @Volatile private var pxBmForce = -1
    fun setPxBmForce(v: Int) { pxBmForce = v }

    private val pxEm = HashMap<String, PxEm>()
    private var pxLastMs = 0L

    /**
     * 引擎口径的发射（`work/_fxreport2_引擎补查.md`）：
     *   · trigger=1 ⇒ **激活那一次爆 N 颗**（N = (int)(fmin + R*(fmax-fmin))，`0x1012e82d`）；
     *   · trigger=0 ⇒ **周期发射、每次 1 颗**，间隔 `60/f` 帧（f = 随机(fmin..fmax)，`0x1012e900`）；
     *   · `particle`(layer+0x04) 是**出生散布模式**（不是间隔），半径取 `prt.range`；
     *   · 方向 = 层 angle + 随机(amin..amax)；速度 = 随机(vmin..vmax)，`applyZoomToVelocity=1` 时再 × 随机缩放 s；
     *   · 同屏上限 `particleMaxNum` 到顶 = **淘汰最老**（`0x1012f792`）。
     */
    /** 造一颗粒子：位置/方向/速度/缩放全按引擎口径（见 updateParticles 的注释） */
    private fun spawnPx(doc: MotionDoc, e: MotionDoc.Part, rnd: java.util.Random) {
        val p = Px()
        // EX399（用户："粒子范围还是不太对，上下范围大了，看一下源码"）——**按反汇编口径来**：
        // `work/_fxre/f_particle.asm:2806-2880`（content+0x04 = particle，三路分派）：
        //   · particle = 0（或 ≥3）⇒ 散布向量恒 0 = **点发射**；
        //   · particle = 1 ⇒ (cos θ, sin θ) × 1.0（单位圆，θ = rand×360°），即随机**方向**；
        //   · particle = 2 ⇒ (rand×2−1, rand×2−1) × 1.0（单位方）；
        //   再乘 `prt.range`（`+0x4C`，缺省 0）才是真正的位移。
        // 我们的数据 `TITLE_MENU_BASE/cursor/レイヤ1` 没有 `particle` 键（⇒ 0），`prt.mask=22` 也没有 range 位
        // ⇒ **PC 就是点发射**。EX398 那版按发射器 32×zy 矩形随机（上下 128 px）读错了，已撤回；
        // 现在默认点发射，`--ei prad N` 只是给现场 A/B 用的圆形半径（舞台 px）。
        // EX400（用户："粒子不是点发射，是随机位置出现的"）：数据里发射器是 **`particle:2`**
        // （上次只看了 content 没看层属性，误判成 0）。源码 0x1012f308-0x1012f373 这段在**归一化**
        // 散布向量（`len=sqrt(c0²+c1²+c2²)`，c0/c1 除 len），随后 0x1012f405/0x1012f41b 把它
        // 乘上随机速度 ⇒ **每颗粒子的飞行方向随机**（layer angle + amin/amax 那条只对 mode 0 生效）。
        // 位置本身只加 ±1（mode 2 的 rand*2−1，再乘 prt.range=0）⇒ 出生点仍是发射器；
        // 视觉上的"随机位置"是这几十帧里各自朝不同方向飘开的结果。
        // `--ei prad N` 仍可给一个出生半径做 A/B（默认 -1 = 按源码，点出生 + 随机方向）。
        val spreadDir = e.pSpreadMode == 1 || e.pSpreadMode == 2
        var dirX = 0f
        var dirY = 0f
        // EX401（用户第三次："粒子的**出生位置**也是随机的"）：直接把引擎 exe 里的常量读出来对账 ——
        // `emotedriver_d.dll` 的 `.rdata`：0x10297610 = **16**、0x10297614 = **32**、0x102860d4 = **2π**、
        // 0x102860d0 = π。于是源码那三段是：
        //   · mode 1：a = rand·2π，r = sqrt(rand)·**16**，偏移 = (sin a·r, cos a·r) ⇒ **半径 16 的圆盘**；
        //   · mode 2：偏移 = (rand·**32**−16, rand·32−16) ⇒ **±16 px 的方框**；
        //   · mode 0 / ≥3：零向量（点发射）。
        // 我们这颗发射器是 `particle:2` ⇒ 出生点在发射器周围 **±16 px** 随机（上下就是这个范围，
        // 之前按 32×zy 算成 ±64 px 才会"上下太大"）。速度方向再用这个向量归一化。
        val SPREAD = 16f
        if (spreadDir) {
            if (e.pSpreadMode == 2) {
                dirX = rnd.nextFloat() * 2f - 1f
                dirY = rnd.nextFloat() * 2f - 1f
            } else {
                val th = rnd.nextFloat() * 6.2831855f
                dirX = Math.cos(th.toDouble()).toFloat()
                dirY = Math.sin(th.toDouble()).toFloat()
            }
            val len = kotlin.math.sqrt(dirX * dirX + dirY * dirY)
            if (len > 1e-4f) { dirX /= len; dirY /= len } else { dirX = 1f; dirY = 0f }
        }
        val radius = if (pxRadiusPx >= 0f) pxRadiusPx else SPREAD
        // EX402（用户："pc 版的范围能覆盖整个按钮"）：标题菜单的发射器在 `TITLE_MENU_BASE/cursor` 里，
        // 它的"活动范围"就是**光标/按钮那一块矩形**（光标 sprite 185×59，刚好盖住 161×24 的菜单项）。
        // 这里优先用调用方给的 pxHalfW/pxHalfH（= 光标矩形的一半），没有才退回源码的 ±16。
        val ox = if (!pxOvX.isNaN()) pxOvX else e.cx
        val oy = if (!pxOvY.isNaN()) pxOvY else e.cy
        if (pxHalfW > 0f || pxHalfH > 0f) {
            p.x = ox + (rnd.nextFloat() * 2f - 1f) * pxHalfW
            p.y = oy + (rnd.nextFloat() * 2f - 1f) * pxHalfH
        } else if (e.pSpreadMode == 2) {
            // mode 2：每个轴各自 rand·2−1（±16 px 的方框）
            p.x = e.cx + (rnd.nextFloat() * 2f - 1f) * radius
            p.y = e.cy + (rnd.nextFloat() * 2f - 1f) * radius
        } else if (spreadDir) {
            // mode 1：圆盘，r = sqrt(rand)·16
            val rr = kotlin.math.sqrt(rnd.nextFloat().toDouble()).toFloat()
            p.x = e.cx + dirX * radius * rr
            p.y = e.cy + dirY * radius * rr
        } else {
            p.x = e.cx
            p.y = e.cy
        }
        p.sc = if (e.pZmax >= e.pZmin) e.pZmin + rnd.nextFloat() * (e.pZmax - e.pZmin)
               else e.pZmin + rnd.nextFloat() * (e.pZmax - e.pZmin)   // 倒挂区间（如 2..1）也合法
        val sp = e.pVmin + rnd.nextFloat() * (e.pVmax - e.pVmin)
        // mode 1/2：方向用上面归一化的随机向量（源码 0x1012f405）；mode 0：层 angle + amin..amax
        // EX402（用户："方向统一朝上"）：方向就用层的 angle（本数据 -90°）+ amin..amax，不再用随机方向。
        val ang = Math.toRadians((e.angle + e.pAmin + rnd.nextFloat() * (e.pAmax - e.pAmin)).toDouble())
        var vx = (Math.cos(ang) * sp).toFloat()
        var vy = (Math.sin(ang) * sp).toFloat()
        if (e.pApplyZoomToVelocity == 1) { vx *= p.sc; vy *= p.sc }
        else if (e.pApplyZoomToVelocity == 2 && p.sc > 0.001f) { vx /= p.sc; vy /= p.sc }
        p.vx = vx; p.vy = vy
        p.opa = e.opa
        val m = e.pMotions[rnd.nextInt(e.pMotions.size)]
        p.obj = m.first; p.st = m.second
        val lt = doc.stateLastTime(p.obj, p.st)
        p.life = if (lt > 0f) lt else 48f
        p.deleteOutside = e.pDeleteOutside
        // 上限到顶 = 淘汰最老（引擎 0x1012f792）
        while (pxList.size >= e.pMax.coerceAtLeast(1)) pxList.removeAt(0)
        pxList.add(p)
    }

    /**
     * @param clock 发射器所属实例的当前帧（EX412）。bt_START/on 的发射器只在 t=40 有内容，
     *              而该状态 loopTime=40 / lastTime=101 ⇒ 每 61 帧回到 t=40 再爆一次；
     *              <0 表示不按循环上膛（老行为：整个会话只爆一次）。
     */
    private fun updateParticles(doc: MotionDoc, emitters: List<MotionDoc.Part>, clock: Float = -1f) {
        val rnd = java.util.Random()
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (pxLastMs == 0L) 1f else ((now - pxLastMs) / 16.7f).coerceIn(0f, 4f)
        pxLastMs = now
        pxTick++
        // EX412：UI 线程的清请求在本帧生成之前落地（线程安全 + 不被同帧新粒子插队）
        if (pxClearReq) { pxClearReq = false; pxList.clear(); pxEm.clear() }
        for (e in emitters) {
            if (e.pMotions.isEmpty()) continue
            val st = pxEm.getOrPut(e.label) { PxEm() }
            st.lastSeen = now
            if (e.pTrigger == 1) {
                // EX412：按循环周期上膛。bt_START/on = 触发帧 40 + 周期 61 ⇒ 每 ~1 s 爆一次，
                // 与数据里「胶囊每秒闪一下」是同一拍（EX411 之前只爆一次，之后永远不再出粒子）。
                val cyc = if (e.pPeriod > 0.5f && clock >= 0f) {
                    if (clock < e.pTriggerAt) -1 else ((clock - e.pTriggerAt) / e.pPeriod).toInt()
                } else -1
                if (cyc >= 0) {
                    if (st.firedCyc == cyc) continue
                    st.firedCyc = cyc
                } else {
                    if (st.fired) continue
                    st.fired = true
                }
                val n = (e.pFmin + rnd.nextFloat() * (e.pFmax - e.pFmin)).toInt().coerceAtLeast(1)
                repeat(n) { spawnPx(doc, e, rnd) }
                if (pxDbgOn) AppLog.i("Plamemo", "px burst em=" + e.label + " n=" + n +
                    " at=" + f1(if (pxOvX.isNaN()) e.cx else pxOvX) + "," +
                    f1(if (pxOvY.isNaN()) e.cy else pxOvY) + " cyc=" + cyc + " clock=" + f1(clock))
            } else {
                st.timer -= dt
                var guard = 0
                while (st.timer <= 0f && guard++ < 8) {
                    spawnPx(doc, e, rnd)
                    val f = (e.pFmin + rnd.nextFloat() * (e.pFmax - e.pFmin)).coerceAtLeast(0.02f)
                    st.timer += 60f / f
                }
                if (st.timer < 0f) st.timer = 0f
            }
        }
        // 发射器离开画面 1 s 后清掉它的状态（切界面后能重新触发一次）
        val cut = now - 1000L
        pxEm.entries.removeAll { it.value.lastSeen < cut }
        val it = pxList.iterator()
        var dropped = 0
        while (it.hasNext()) {
            val p = it.next()
            p.x += p.vx; p.y += p.vy; p.age += 1f
            // 出屏删除：引擎是**两段式滞回**（静态逆向 `emotedriver.dll`，见 docs/源码结论.md §五）：
            //   · 先判"进过画面"（与 screenBounds 相交）→ 打标记（引擎里是 [particle+0x18E]）
            //   · 打过标记的粒子，完全离开 **screenBounds ± 5%** 才销毁
            //   ⇒ 从来没进过画面的粒子**永远不会**因出屏被删（屏外生成、飘进画面是合法的）
            val inBounds = p.x >= 0f && p.x <= 960f && p.y >= 0f && p.y <= 544f
            if (inBounds) p.entered = true
            val margin = 0.05f
            val far = p.x < -960f * margin || p.x > 960f * (1f + margin) ||
                      p.y < -544f * margin || p.y > 544f * (1f + margin)
            if (p.deleteOutside && p.entered && far) { it.remove(); dropped++; continue }
            // 寿命：引擎里等价于"粒子自身 motion 播完"（[particle+0x188]==0）→ 这里用动作 lastTime
            if (p.age >= p.life) { it.remove(); dropped++ }
        }
        if (particlesOn && pxDbg++ % 60 == 0) {
            val lives = emitters.map { e -> e.pMotions.joinToString(",") { (o, s) -> "$o/$s=" + doc.stateLastTime(o, s) } }
            AppLog.i("Plamemo", "particles n=" + pxList.size + " dropped=" + dropped +
                    " deleteOutside=" + emitters.joinToString(",") { it.pDeleteOutside.toString() } +
                    " life=" + lives.joinToString(";"))
        }
        // EX413（用户：「卡片上 START 附近看不到星屑」的真因）：**上一次画部件留下的 scissor 裁剪窗没关**。
        // `applyClip` 只在"下一个部件没有 clip"时才 `glDisable(SCISSOR_TEST)`（12641 行），
        // 而标题卡最后画的部件（胶囊/logo 那张表里带 `clip` 的）之后就直接进粒子循环 ⇒ 粒子被裁在窗外，
        // 表现就是"`pxdrawn quads=6` 但屏上一个都没有"。画粒子前无条件关掉。
        if (clipOn) { GLES20.glDisable(GLES20.GL_SCISSOR_TEST); clipOn = false }
        // 画：把粒子动作在该年龄的部件搬到粒子位置（alpha = 粒子 opa × 发射器 opa；混合按数据 bm）
        var pxDrawn = 0   // EX412：真正画出去的四边形数（排查"列表里有粒子但屏上没有"）
        var pxSkipIcon = 0
        for (p in pxList) {
            val sub = doc.parts(p.obj, p.st, p.age)
            if (pxDbgOn && pxDbgTick % 6 == 0) AppLog.i("Plamemo", "pxdraw p age=" + f1(p.age) +
                " life=" + f1(p.life) + " at=" + f1(p.x) + "," + f1(p.y) + " sc=" + f1(p.sc) +
                " parts=" + sub.size + " opa=" + f1(p.opa) +
                " qopa=" + f1(sub.firstOrNull()?.opa ?: -1f) +
                " qang=" + f1(sub.firstOrNull()?.angle ?: -1f) +
                " qsx=" + f1(sub.firstOrNull()?.sx ?: -1f) +
                " qicon=" + (sub.firstOrNull()?.icon ?: "-") + " qtex=" + (sub.firstOrNull()?.tex ?: "-"))
            for (q in sub) {
                val ic = doc.icon(q.tex, q.icon) ?: run { pxSkipIcon++; continue }
                val pg = motionPage("pm_title", q.tex); if (pg == 0) { pxSkipIcon++; continue }
                val (pw, ph) = motionPageSize["pm_title/" + q.tex] ?: (1024 to 1024)
                val w = ic.w * q.sx * p.sc
                val h = ic.h * q.sy * p.sc
                if (w <= 0.3f || h <= 0.3f) { pxSkipIcon++; continue }
                // EX397（用户："主菜单的粒子位置偏了"）：`doc.parts()` 返回的是**绝对**舞台坐标
                // （中心固定 480,272）；而这里要的是"相对粒子出生点的偏移"。
                // 以前直接 `p.x + q.cx` ⇒ 每颗粒子被多加了半个屏（+480,+272），整体偏到右下。
                val x = p.x + (q.cx - 480f - ic.ox * q.sx) * p.sc
                val y = p.y + (q.cy - 272f - ic.oy * q.sy) * p.sc
                resetRot()
                // EX415（用户：「卡片的粒子有旋转吧」）：**数据里有 angle** —— `bt_START/star` 的帧是
                // t=0 无 / t=15 `angle:90` / t=30 `180` / t=60 `360` / t=90 `179` / t=120 `359`，
                // 也就是星屑在**自转**（120 帧转一圈多一点）。以前这里无条件 `resetRot()` ⇒ 只会平移不会转。
                // 旋转轴与 `drawMotionParts` 同口径：图层的**锚点**（= 图标 origin 所在处），不是四边形中心。
                if (q.angle != 0f) {
                    val rad = Math.toRadians(q.angle.toDouble())
                    rotSin = Math.sin(rad).toFloat()
                    rotCos = Math.cos(rad).toFloat()
                    rotPx = p.x + (q.cx - 480f) * p.sc
                    rotPy = p.y + (q.cy - 272f) * p.sc
                }
                // EX414（用户：「对粒子发生器的修改回退，之前的粒子外观就是对的」）：**回到数据口径** ——
                // 混合按帧上的 `bm`（`bt_START/star` = 17 加法），顶点色恒 1，不再做 MODULATE2X、不再抠黑底。
                // `--ei pxbm N` 只保留作诊断 A/B（默认 -1 = 按数据）。
                setBlend(if (pxBmForce >= 0) pxBmForce else blendFor(q))
                drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
                    x, y, w, h, 1f, 1f, 1f, (q.opa * p.opa).coerceIn(0f, 1f))
                pxDrawn++
            }
        }
        if (pxDbgOn && pxDbgTick % 6 == 0) AppLog.i("Plamemo", "pxdrawn quads=" + pxDrawn +
            " skip=" + pxSkipIcon + " list=" + pxList.size)
        setBlend(0)
        // EX416（用户：「进入小屋时能看到屏幕边缘的黑幕在动，貌似是旋转」）：`rotSin/rotCos/rotPx/rotPy`
        // 是**全局**绘制状态，`drawQuad` 每帧都把它们喂给 shader。EX415 给星屑加了自转后，
        // 循环结束没有复位 ⇒ 紧接着画的下一屏（进小屋的帘子/黑边/遮罩）继承了最后一颗星屑的角度，
        // 表现为「边缘的黑幕在转」。这里补一次复位。
        resetRot()
    }
    /** `titleRows` 调试日志只打前两次（EX15 用它对准主菜单点按坐标） */
    private var titleRowDbg = 0
    /** `--ei isladbg 1`：逐帧打标题菜单里 ISLA 徽章的部件（EX399 查"点选项时闪一下没了"） */
    @Volatile private var islaDbgOn = false
    fun setIslaDbg(b: Boolean) { islaDbgOn = b }

    private fun drawTitleMotion(): Boolean {
        val st = titleState ?: return false
        val doc = motion() ?: return false
        // EX370：入场（菜单 → 游戏/卡片）先播数据里的 `TITLEMENU/hide`（31 帧黑 wipe），播完再切。
        if (titleHideT0 > 0L) {
            val hf = framesSince(titleHideT0)
            val hl = doc.stateLastTime("TITLEMENU", "hide").let { if (it > 0f) it else 31f }
            if (hf >= hl) {
                titleHideT0 = 0L
                val cb = titleHideCb; titleHideCb = null
                titleState = null
                AppLog.i("Plamemo", "title: TITLEMENU/hide 播完（" + hl.toInt() + "f）→ 切换")
                cb?.invoke()
                return false
            }
            if (doc.hasObject("TITLEMENU")) {
                drawSolid(-400f, -400f, 1760f, 1344f, 0.04f, 0.06f, 0.15f, 1f)
                val hp = mapOf("param" to titleParam.toFloat(), "select" to 0f, "disable" to 0f)
                val hparts = doc.parts("TITLEMENU", "hide", hf, hp,
                    mapOf("bt_ISLA" to (if (titleParam == 5) 2f else 0f)))
                drawMotionParts("pm_title", hparts, 1f, 0f, 1f, titleDy)
                return true
            }
        }
        val obj: String
        val state: String
        when (st) {
            "card" -> { obj = "TITLE_BG"; state = "normal" }
            "menu" -> { obj = "TITLE_MENU_BASE"; state = "normal" }
            else -> return false
        }
        if (!doc.hasObject(obj)) return false
        // 20:9 屏的信箱底色：卡片白、菜单深蓝（原版菜单背景由 tmenu_bg 自己铺满）
        if (st == "card") drawSolid(-400f, -400f, 1760f, 1344f, 1f, 1f, 1f, 1f)
        else drawSolid(-400f, -400f, 1760f, 1344f, 0.04f, 0.06f, 0.15f, 1f)

        // EX408：静态卡片（boot 期间当视频背景）⇒ 固定在第 0 帧，摩天轮/START 闪烁都不动
        val elapsed = if (titleStatic) 0f
                      else if (titleFreeze >= 0f) titleFreeze
                      else framesSince(titleT0)
        // 三个离散参数必须给默认值：
        //  · param   = 菜单项（TITLE_MENU_BASE/normal 的 parameter，0..5，拖动光标）
        //  · select  = 按钮四态（bt_<行>/select 的 parameter，0..4 → off/on/over/out/press）
        //  · disable = 控件禁用（bt_<行>/bt 的 parameter，0..1；=1 时切到 opa:0 那一帧）
        // 缺了它们，`bt` 包装层会被时间轴推到 t≥1 的 opa:0 帧 —— アイラ 图章就是这样丢的。
        val params = mapOf("param" to titleParam.toFloat(), "select" to 0f, "disable" to 0f)
        // 卡片是两层：`TITLE_BG/stop`（onStartup 建的底） + `TITLE_BG/normal`（TITLE 面板 InitBG 建的前景，
        // 带 Press START 与旋转的摩天轮）。只画一层会明显偏灰 —— 原版是两层白罩叠加出来的近白底。
        //
        // 菜单出场按原版数据：`TITLEMENU/show` 62 帧（面板 tex#009 从 y=497 滑到 -55、t=31 夜景底出现、
        // 标签按 34/38/42/46/50 依次淡入、图章 49..57 缩放淡入），到 **t=61 才切到静态 `base`**
        // （= TITLE_MENU_BASE/normal）。卡片层在原版里一直留着（`titleMenu` 只在 ret != main_menu 时才销毁），
        // 所以菜单期间卡片仍画在底下。
        // 每趟是 (对象, 状态, 该趟自己的时钟帧)：子层动画和菜单出场动画各有各的 t。
        val passes = ArrayList<Triple<String, String, Float>>()
        when (st) {
            "card" -> {
                passes.add(Triple("TITLE_BG", "stop", elapsed))
                passes.add(Triple("TITLE_BG", "normal", elapsed))
            }
            "menu" -> {
                // EX46-②：卡片层只在"从卡片进菜单"那一趟存在（见 menuCardVisible 的注释）；
                // 从 EXTRA 回来时它已经被 title_main_menu 析构了（override.nut:6596-6600），
                // 这一趟底下是空的 —— 原来照画会让白卡/PRESS START 在 show3 的淡入里闪一下。
                if (menuCardVisible) {
                    passes.add(Triple("TITLE_BG", "stop", elapsed))
                    passes.add(Triple("TITLE_BG", "normal", elapsed))
                }
                fun steady() {
                    // EX44：从 EXTRA 返回的那一拍 —— 按脚本 6575 播 TITLEMENU/show3（31 帧，
                    // 与 normal 同一套 7 层），**不重播 62 帧的 show**（那才是"重新加载主界面"）。
                    // 帧数直接取数据（pm_title.json 的 TITLEMENU/show3.lastTime = 31）。
                    val rt = menuReturnT0
                    if (rt > 0L) {
                        val rf = framesSince(rt)
                        val rl = doc.stateLastTime("TITLEMENU", "show3").let { if (it > 0f) it else 31f }
                        if (rf < rl) { passes.add(Triple("TITLEMENU", "show3", rf)); return }
                        menuReturnT0 = 0L
                        AppLog.i("Plamemo", "menu return: show3 播完（" + rl.toInt() + "f）→ 稳态")
                    }
                    if (elapsed < 61f) passes.add(Triple("TITLEMENU", "show", elapsed))
                    else passes.add(Triple("TITLE_MENU_BASE", "normal", elapsed))
                }
                // CONTINUE 子层：sf = 子层自己的帧（用菜单帧计，可复现）
                val sf = if (subPin >= 0f) subPin else elapsed - subF0
                val sm = if (subPin >= 0f) 1 else subMode
                when {
                    // 展开动画：`TITLEMENU/show2` 自带 load/quick load 的淡入，t=16 的 base 层就是 normal2
                    sm == 1 && sf >= 0f && sf < 16f -> passes.add(Triple("TITLEMENU", "show2", sf))
                    // 展开稳态：`TITLE_MENU_BASE/normal2`（param 0/1 决定光标压在 LOAD / QUICK LOAD 行）
                    sm == 1 && sf >= 16f -> passes.add(Triple("TITLE_MENU_BASE", "normal2", elapsed))
                    // 收起动画：`TITLEMENU/hide3`（t=5 起 load/quick load 归 0）
                    sm == 2 && sf >= 0f && sf < 17f -> passes.add(Triple("TITLEMENU", "hide3", sf))
                    else -> { if (subPin < 0f && subMode == 2) subMode = 0; steady() }
                }
            }
            else -> passes.add(Triple(obj, state, elapsed))
        }
        val parts = ArrayList<MotionDoc.Part>()
        doc.opaZeroAsUnset = opa0On
        // `select` 按对象给：光标停在 ISLA 项（param=5）时，徽章走 over 态（数据里 bt_ISLA/over
        // 会多画一层 isla_hi 描边）。其它按钮暂时保持 off。
        // EX365（复核 P1-5）：通关后 ISLA 整项禁用 —— 走 `setDisable("isla", 1)` 的等价物
        // （motionpanel.nut:391-395 把 setDisable 实现成 setVariable("name::disable", v)），
        // 只作用在 `isla` 这一层子树（bt_ISLA/bt 的 disable=1 ⇒ 整层 opa 0），不影响五项。
        val islaOff = !isIslaEnabledCached()   // EX373/EX399：disable = 没通关（缓存值，见 isIslaEnabledCached）
        val islaVars: Map<String, Float> = if (islaOff) mapOf("isla::disable" to 1f) else emptyMap()
        // EX372：ISLA 的三态 —— 悬停 2(over) / 按下 4(press) / 其余 0(off)。
        // 数据里 `bt_ISLA/press` 是 26 帧爆闪（`override.nut:1967` 的 select=4）。
        val islaSel = when {
            islaPressT0 > 0L -> 4f
            titleParam == 5 && !islaOff -> 2f
            else -> 0f
        }
        val selectFor = mapOf("bt_ISLA" to islaSel)
        // EX420（审查清理）：这里原有 `if (titleParam != 5) doc.clearInstanceBias("bt_ISLA")`，
        // 属于早已失效的"年龄偏置"残留（层名还写错成 bt_ISLA），已随整套 bias 机制删除。
        // 子层的 param 只喂给子层那几趟：normal2 的 `param` 是「光标行」，和主菜单的 0..5 不是一回事
        val subParams = params + ("param" to subSel.toFloat())
        for ((o, s2, t2) in passes) {
            if (!doc.hasObject(o)) continue
            val pr = if (o == "TITLEMENU" && (s2 == "show2" || s2 == "normal2" || s2 == "hide3")) subParams
                     else if (o == "TITLE_MENU_BASE" && s2 == "normal2") subParams
                     else params
            parts.addAll(
                if (islaVars.isEmpty()) doc.parts(o, s2, t2, pr, selectFor)
                else doc.partsWithVars(o, s2, t2, pr, islaVars, selectFor, clock = t2)
            )
        }
        if (titleDbg++ < 2) {
            AppLog.i("Plamemo", "motion " + st + " parts=" + parts.size + " t=" + elapsed.toInt())
        }
        // `--ei animdbg 1`：把标题菜单五项的实际矩形打出来（EX15 用它对准点按坐标）
        if (instDbgWanted && st == "menu" && titleRowDbg++ < 2) {
            val rows = parts.map { it.label + "@" + f1(it.cx) + "," + f1(it.cy) }
            AppLog.i("Plamemo", "titleRows " + rows.joinToString(" | "))
        }
        // 出场/动画期每 20 帧打一行，确认 elapsed 在走、切换点（t=61）有没有崩
        if (st == "menu" && menuDbg++ % 20 == 0) {
            AppLog.i("Plamemo", "menu t=" + elapsed.toInt() + "/62 passes=" + passes.size + " parts=" + parts.size)
        }
        // EX414（子代理复核 P1）：以前在 `drawMotionParts` **之前**就把 `titlePartsN` 设成 parts.size ——
        // 那一帧贴图可能还没上传、一个四边形都没画出去，但 MainActivity 的 boot 轮询已经判定"卡片出图"
        // 并撤影片层 ⇒ 露出空画面。改成**按真正画出去的面积**判定（下面 draw 之后再赋值）。
        if (islaDbgOn && st == "menu") {
            val isla = parts.filter { p ->
                p.icon == "0017" || p.icon == "0018" || p.label.equals("isla", true) ||
                    p.label.equals("isla_hi", true) ||
                    p.label.equals("bt_ISLA", true) || p.srcLayer.contains("ISLA", true)
            }
            AppLog.i("Plamemo", "isla dbg n=" + isla.size + " param=" + titleParam +
                " sel=" + islaSel + " off=" + islaOff + " passes=" + passes.size + " :: " +
                isla.joinToString(",") { it.label + "/" + it.icon + " opa=" + f1(it.opa) +
                    "@" + f1(it.cx) + "," + f1(it.cy) })
        }
        val titleCover = drawMotionParts("pm_title", parts, 1f, 0f, 1f, titleDy)
        // EX414：cover > 0 才算"这一帧真的有内容"（0 = 贴图没上传/全部被跳过）
        titlePartsN = if (titleCover > 0.0005f) parts.size else 0
        if (particlesOn) {
            // EX412：UI 线程的清请求先落地（转场那一下必须立刻清掉 START 位置残留的星屑；
            // 以前只在 updateParticles 里消费，而菜单稳态前 gate=false、那条路根本不会走）
            if (pxClearReq) { pxClearReq = false; pxList.clear(); pxEm.clear() }
            // EX403（用户两轮："能覆盖整个按钮" → "还是大了"）：范围取**当前焦点那一行菜单项的矩形**
            // （数据里 new game 161×24 / continue 159×23 / … ⇒ 半宽 ≈80、半高 ≈12），
            // 而不是光标 sprite（185×59，纵向太长）。取不到这一行才退回光标、再退回源码 ±16。
            val rowLabel = when (titleParam) {
                0 -> "new game"; 1 -> "continue"; 2 -> "extra"; 3 -> "config"; 4 -> "help"
                else -> null
            }
            val rowPart = rowLabel?.let { rl -> parts.firstOrNull { it.label == rl } }
            val curPart = parts.firstOrNull { it.icon == "0014" }
            val boxPart = rowPart ?: curPart
            val boxIc = boxPart?.let { doc.icon(it.tex, it.icon) }
            if (boxPart != null && boxIc != null) {
                pxHalfW = boxIc.w * boxPart.sx / 2f
                pxHalfH = boxIc.h * boxPart.sy / 2f
            } else {
                pxHalfW = -1f; pxHalfH = -1f
            }
            // EX407（用户："卡片→菜单时 config 右侧会同时冒出好几个粒子"）：菜单那一帧有 3 个 passes，
            // 同一个发射器层被采到多次 ⇒ `parts.filter { it.emitter }` 拿到 2~3 个"同一个发射器"，
            // 每次 tick 就各生一颗、叠在同一点。按 (label, 位置) 去重。
            val seen = HashSet<String>()
            // EX413（用户："转场残留依旧存在"）：菜单态里 `menuCardVisible` 会**继续画卡片那两趟**
            // （`TITLE_BG/stop|normal`），于是 `bt_START/on` 的发射器也留在 `parts` 里 —— 菜单一进稳态，
            // 它就在 START 那个位置（480,366）又爆一次，看起来就是"转场里没来得及消失的 START 粒子"。
            // 按**来源对象**过滤：卡片只要 `bt_START`，菜单一律排除 `bt_START`。
            val emitters = parts.filter { it.emitter }
                .filter { if (st == "card") it.srcObj == "bt_START" else it.srcObj != "bt_START" }
                .filter { seen.add(it.label + "@" + Math.round(it.cx) + "," + Math.round(it.cy)) }
            // EX408（用户："粒子还是会在菜单加载时画在菜单中间"）：发射器如果没拿到实例偏移，
            // `cx/cy` 就是画布中心 (480,272) —— 那正是"中间那几颗"的来源。这种发射器一律不生成。
            val noOffset = emitters.any { Math.abs(it.cx - 480f) < 1f && Math.abs(it.cy - 272f) < 1f }
            // EX409（用户："是 start 的粒子，问题是这个粒子没看到，估计在卡片下面"）：卡片里
            // `bt_START/on` 的发射器挂在 `icon1` 上、坐标 (244,**-410**) —— 在屏幕外，生成出来永远看不见。
            // 屏幕外（含 32 px 余量）的发射器一律不生成。
            val offScreen = emitters.isNotEmpty() && emitters.all {
                it.cy < -32f || it.cy > 544f + 32f || it.cx < -32f || it.cx > 960f + 32f
            }
            // EX405（用户："能不能菜单完全加载后再生成粒子，不然加载途中会在中间冒几颗"）：
            // 出场动画（`TITLEMENU/show` 62 帧）期间光标部件还没就位、发射器坐标也还在动，
            // 那时生成的粒子就停在"中间"。所以只要 ①还没到稳态（elapsed < 62）或 ②没拿到
            // 出生矩形（boxPart == null），就**不生粒子**并清空已存在的，等稳态后重新开始。
            // ⚠️ 从 EXTRA/CONFIG 回来时 `setTitle(menu, fromExtra)` 会把 `titleT0` 前移 1100 ms（EX46），
            // 于是 elapsed 一进菜单就是 ~66 > 62 —— 只看 elapsed 会在 `show3`（31 帧）还在播时就开粒子，
            // 那些粒子仍然停在"中间"。所以再加一条：`menuReturnT0 == 0L`（show3 播完）才算稳态。
            // EX411（用户："卡片上需要在 START 附近有粒子，现在的粒子画在卡片下面看不见；
            // 而且卡片→菜单的转场里还会看到 start 的粒子"）：
            // 卡片那颗发射器（`bt_START/on` 的 `レイヤ1`）没有 coord，采样出来就是**舞台中心 (480,272)**；
            // START 胶囊本身是靠 icon 的 origin 偏移画到按钮位置的 —— 两者不是同一个点，
            // 所以它生成出来只会出现在"中间"、并残留到菜单转场里。这一轮**卡片上一律不生成粒子**，
            // 等把发射器映射到按钮矩形（下一步）再开。
            // EX411（用户："需要在 START 按钮附近有粒子，现在画在卡片下面看不见"）：
            // `bt_START/on` 的发射器没有 coord ⇒ 采样出来是舞台中心；而 START 胶囊是靠 icon 的 origin
            // 偏到按钮位置的。这里直接把**胶囊画出来的那个矩形**（icon 0000 的 ox/oy + 尺寸）
            // 当作出生区，粒子就落在按钮上，而且粒子是在部件之后画的 ⇒ 一定在卡片上面。
            pxOvX = Float.NaN; pxOvY = Float.NaN
            var cardReady = false
            if (st == "card") {
                val cap = parts.firstOrNull { it.label == "icon1" && it.icon == "0000" && it.tex == "tex#000" }
                val capIc = cap?.let { doc.icon(it.tex, it.icon) }
                if (cap != null && capIc != null) {
                    val ws = capIc.w * cap.sx
                    val hs = capIc.h * cap.sy
                    pxOvX = cap.cx - capIc.ox * cap.sx + ws / 2f
                    pxOvY = cap.cy - capIc.oy * cap.sy + hs / 2f
                    // EX414：恢复 EX411 的取法（胶囊半宽 ×0.8、半高 ×1.2）——
                    // 用户说"之前的粒子外观是对的"，出生框也一起回到那一版，先把变量压到最少。
                    pxHalfW = ws / 2f * 0.8f
                    pxHalfH = hs / 2f * 1.2f
                }
                cardReady = !pxOvX.isNaN() && elapsed >= 40f
            }
            val menuReady = st == "menu" && elapsed >= 62f && menuReturnT0 == 0L
            // 卡片这条**不再要求 boxPart**：卡上没有「new game / 光标」这类部件，出生框由上面的 pxOv
            // 与发射器尺寸给出；`noOffset`/`offScreen` 也只对菜单那套（按发射器原坐标）成立。
            val canSpawn = if (cardReady) emitters.isNotEmpty()
                           else emitters.isNotEmpty() && menuReady && boxPart != null && !noOffset && !offScreen
            if (canSpawn) {
                if (st == "card") {
                    // 周期 = bt_START/on 的 (lastTime − loopTime) = 101 − 40 = 61 帧
                    val per = doc.stateLastTime("bt_START", "on") -
                              Math.max(0f, doc.stateLoopTime("bt_START", "on"))
                    for (e in emitters) e.pPeriod = if (per > 1f) per else 0f
                }
                updateParticles(doc, emitters, if (st == "card") elapsed else -1f)
            } else {
                pxList.clear(); pxEm.clear()
            }
            if (pxDbgOn && pxDbgTick++ % 6 == 0) {
                val ems = emitters.joinToString("|") { it.label + "@" + f1(it.cx) + "," + f1(it.cy) +
                    " e=" + f1(it.eW) + "x" + f1(it.eH) + " trig=" + it.pTrigger + " opa=" + f1(it.opa) }
                AppLog.i("Plamemo", "pxdbg st=" + st + " t=" + f1(elapsed) + " em=" + emitters.size +
                    " [" + ems + "] box=" + (boxPart?.label ?: "-") + " ov=" + f1(pxOvX) + "," + f1(pxOvY) +
                    " hw=" + f1(pxHalfW) + " hh=" + f1(pxHalfH) + " cardReady=" + cardReady +
                    " menuReady=" + menuReady + " spawn=" + canSpawn + " n=" + pxList.size)
            }
        }
        return true
    }

    private var blendCur = -1
    /**
     * **实测校准开关**（默认关，`--ei pilladd 1` 打开）：把「有 `color` 位、但没有 `bm` 位」的帧
     * 当加法画。
     *
     * ⚠️ 源码已经否定这个读法：FreeMote `MmoBuilder.cs` 的默认内容是 `{"bm", 16}`，而
     * `bm & 0x0F = 0` 对应混合表 idx0（普通 alpha）——也就是说「没写 bm」= **通常 alpha**，
     * `color` 位只表示本帧写了颜色（`MmoEnums.MmoFrameMask`，bit 9），不参与混合。
     * 见 `docs/源码结论.md`。
     * 这个开关只用于**复现 PC 录屏里的 1 Hz ×2 闪光**（幅度 2.02 vs 参考 1.99、衰减 30 帧 vs 26–30），
     * 属于"实测校准"而非"按数据实现"，**不进默认路径**。
     */
    @Volatile private var pillAddColor = false
    fun setPillAdd(b: Boolean) { pillAddColor = b }
    /**
     * 混合模式：`bm` 显式写了就用它；**没写 bm 且带 `color:-1`（纯白副本）的帧按加法画**（EX25）。
     *
     * 为什么需要这条：四个 EXTRA 面板的 `press`（按下闪一下）里，这 13 帧**内部唯一变化**的东西
     * 就是那个"白色副本"层：帧内容 `{"color":-1,"mask":512}`（0x200 = color 位），而且**从不写 bm** ——
     *   · ALBUM  `thumbnail/press` L4：t=0/8 带 color 位，t=4/12 不带；
     *   · MOVIE  `thumbnail/press` L4：t=0/8 带 color 位（t=4/12 还写了 `opa:0`）；
     *   · MUSIC  `bt_panel/press` L1 `panel2`：t=0/8 带 color 位，t=4/12 不带；
     *   · MEMORY `bt_memory/press` L2：t=0/8 带 color 位（opa 都是 200），t=4/12 不带。
     * 忽略 `color` 的话这 13 帧**逐帧像素完全一样**（修前实测：MUSIC 行区域均值恒为 225.73，
     * 见 notes §1.3）—— 用户"看不出闪"就是这么来的。
     *
     * 数据依据（全库扫描 `assets_lite` 下 motion 目录的全部 json，132 个 color 帧）：
     *  · 110 个是 `color:-1`（纯白），且**只**出现在"闪光/按下副本"写法里：四个页面板的 `press`
     *    闪层 + CONFIG 的 `press`/`cursor_*`/`btn_slider_knob` + 标题胶囊 `bt_START/{on,press}`；
     *  · 另 22 个只有两种灰（`0x666666FF`/`0x999999FF`），只挂在 `thumbnail/{over,out}` 的缩略图
     *    实例上 —— 它们是 tint 语义（压暗），**不**走加法；本判据要求 `color == -1`，所以它们保持原样。
     * 旧的 `--ei pilladd 1`（任何 color 位都按加法）保留为 A/B 开关，默认关。
     */
    /**
     * EX444（用户："CONFIG 蓝色选中条里字的颜色怎么变的？PC 很白"）：**源码是改字色，不是透明**。
     * 数据里每一行选中态多一层 `on`：`tex#001/0017/0044..0064 ` + **`color:-1`**；
     * eluna 的语义（`third_party/eluna/.../emote.rs:3495-3504`，EX324 已核过反汇编）：
     * `bm` 高 4 位 0x10 = **MODULATE2X**，顶点色中性值 0x80，有效倍数 = **2 × c/255**
     * ⇒ `color:0xFFFFFFFF` = **2 倍**：灰色字 ×2 后每通道饱和到白。
     * 我们以前把它当"纯白副本 ⇒ 加法"（EX25），灰字 + 蓝底相加就成了淡蓝 ⇒ 看起来"不够白"。
     * 判据限定 `tex#001` + 层名 `on` + 图标 0017/0044..0064（全库只有 CONFIG 的行文字用这套）。
     */
    private fun isCfgRowOn(p: MotionDoc.Part): Boolean {
        if (!p.hasColor || p.color != -1) return false
        if (p.tex != "tex#001" || p.label != "on") return false
        val n = p.icon.toIntOrNull() ?: return false
        return n in 0x11..0x40
    }

    // ===== EX665：官方 FX 运行时绘制（touch_effect / swipe_effect / swipe_release_effect）=====
    // 绘制表由 FxRuntime 求值（sprite 走 MotionDoc.parts 的 occ/zcc 曲线；粒子走子 motion 时间轴）。
    // 混合按 R21 §9.1 的 bm 表，不套用旧 blendFor 的 color=-1→17 近似：
    //   16 → SRC_OVER；17 → ADD（Canvas）/ SRC_ALPHA,ONE（GL）；19 → MULTIPLY（Canvas）/ DST_COLOR,ONE_MINUS_SRC_ALPHA（GL）；
    //   20 → 滤色（Canvas 无 screen，暂用 ADD 近似；本数据无 20）。
    // 说明：Canvas overlay 是透明层，MULTIPLY 只能与本层已画内容相乘（GL 路径才是真正的 dst 乘算）；见 r67 文档。
    // EX667 ⑥：**仅 UI 线程**调用（SkinshipDragFxView.onDraw / overlay onDraw；与 canvasPaint、fxSrcRect/fxDstRect 复用同一前提）。
    // GL 回退走 drawFxDrawsGl（不用这两块 Rect）；不要从 GL 线程调本函数。
    private var fxGroupLogMs = 0L
    /** EX675 ⑤：FX 专用局部 Paint（2× colorFilter 只放这里；共享 canvasPaint 永不设 colorFilter） */
    private val fxPaintOne = Paint()
    // EX674（R37 更正 2）：color=-1 → MODULATE2X 2×（RGB×2 clamp，normal；不是 white-add）——ring_2..ring_2k 的 L1 带 color=-1
    private val fxMod2xFilter: android.graphics.ColorFilter by lazy {
        android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            2f, 0f, 0f, 0f, 0f,
            0f, 2f, 0f, 0f, 0f,
            0f, 0f, 2f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f)))
    }
    // EX683：flash `ring_flash_base` 的 0086 原色是 mint 绿（102,253,181）；PC 用 bm19 multiply + bm17 add 罩在场景上，
    // 在亮底/白衬衫上得到青白（pc_drag_26 采样 mean≈153,246,241）。透明 overlay 无法做 scene multiply，
    // 按 PC 采样把 flash 色调成 (×1.5, ×1.0, ×1.33) → (153,253,241)，ADD 后即青白（暗底仍偏青，不再是绿）。
    private val fxFlashTintFilter: android.graphics.ColorFilter by lazy {
        android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            1.45f, 0f, 0f, 0f, 0f,
            0f, 1.04f, 0f, 0f, 0f,
            0f, 0f, 1.42f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f)))
    }
    // EX674（reviewer R37 修正）：中心层离屏合成（N=L0 普通层；B=L1/L2 加法层累加；逐像素 A=a0、premul=min(A, N+B)）
    private var fxRingN: Bitmap? = null
    private var fxRingB: Bitmap? = null
    private var fxRingW = 0
    private var fxRingH = 0
    private var fxRingArrN = IntArray(0)
    private var fxRingArrB = IntArray(0)

    /** 画一笔 FX 到指定 Canvas（offX/offY=离屏位图左上在设备像素的位置；xfer 按 d.bm） */
    private fun drawFxOne(canvas: Canvas, doc: MotionDoc, bmp: Bitmap, d: FxRuntime.Draw, k: Float, ox: Float, oy: Float, offX: Float, offY: Float) {
        if (d.opa <= 0.003f) return
        val ic = doc.icon(d.tex, d.icon) ?: return
        val w = ic.w * d.sx * k
        val h = ic.h * d.sy * k
        if (w < 0.4f || h < 0.4f) return
        val cx = d.cx * k + ox - offX
        val cy = d.cy * k + oy - offY
        val sl = ic.left.toInt().coerceIn(0, bmp.width - 1)
        val st = ic.top.toInt().coerceIn(0, bmp.height - 1)
        val sr = (ic.left + ic.w).toInt().coerceIn(sl + 1, bmp.width)
        val sb = (ic.top + ic.h).toInt().coerceIn(st + 1, bmp.height)
        val save = canvas.save()
        if (d.angle != 0f) canvas.rotate(d.angle, cx, cy)
        // EX675 ⑤：2× 用**局部** fxPaintOne（绝不改共享 canvasPaint 的 colorFilter；overlay 与 SkinshipDragFxView 跨线程共享 canvasPaint，
        // 旧实现 2× 设 colorFilter 后未重置 → 下一帧静态 UI/按钮被 ×2 画白（_ex675d/f2 白闪根因））。
        val twoX = d.hasColor && d.color == -1
        fxPaintOne.alpha = (d.opa * 255f).toInt().coerceIn(0, 255)
        fxPaintOne.colorFilter = when {
            d.child == "ring_flash_base" -> fxFlashTintFilter   // EX683：flash 0086 绿 → PC 青白
            twoX -> fxMod2xFilter
            else -> null
        }
        fxPaintOne.isFilterBitmap = true
        fxPaintOne.xfermode = when {
            // EX685：flash 的 bm19 在透明 drag Surface / overlay 上做 MULTIPLY 会自乘把环压暗（scene 乘不到），
            // 改 SRC_OVER 只保留 L1 的 ADD + tint；PC 的 bm19 scene 乘用 tint 压 R 近似（见 EX684 报告）。
            d.child == "ring_flash_base" -> if (d.bm == 17) xferAdd else null
            d.bm == 17 -> xferAdd
            d.bm == 19 -> xferMul
            d.bm == 20 -> xferAdd
            else -> null
        }
        val left = cx - ic.ox * d.sx * k
        val top = cy - ic.oy * d.sy * k
        fxSrcRect.set(sl, st, sr, sb)
        fxDstRect.set(left, top, left + w, top + h)
        canvas.drawBitmap(bmp, fxSrcRect, fxDstRect, fxPaintOne)
        fxPaintOne.xfermode = null
        fxPaintOne.colorFilter = null
        canvas.restoreToCount(save)
    }

    /**
     * EX674（R37 (a)）：中心环层（touch L0-L2 0060 / release L0 0060 + L1 0082 + L2 0081）离屏合成：
     *   N = L0 普通层（SRC_OVER）；B = L1/L2 加法层（ADD 累加到透明底）；逐像素：
     *   a0 = N.alpha；aadd = B.alpha；A = if (a0>0) a0 else 0（release t10 后 L0 消失时只走 Pass2）；
     *   Pass1 premul = min(255, N.rgb + B.rgb)；Pass2 premul = B.rgb、A=0（真 ADD）；分别贴回 overlay。
     *   EX680 起可由 --ei fxcenter 0 切回逐层 drawFxOne 做 A/B。
     * 等价 PC：over S = S*(1-a0) + C0*a0 + ΣC_i*a_i（Σ 超过 A 时在本实现被 clamp 到 A；over 白仍 (≈183,255,255)，
     * 深底略欠饱和→记录）；星/彩虹不进中心组、之后按自身 opa 单独画（不乘组 alpha）。GL 回退走 drawFxDrawsGl 真加法。
     */
    private fun drawFxRingGroup(c: Canvas, doc: MotionDoc, bmp: Bitmap, rings: List<FxRuntime.Draw>, k: Float, ox: Float, oy: Float) {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (d in rings) {
            val ic = doc.icon(d.tex, d.icon) ?: continue
            val w = ic.w * d.sx * k; val h = ic.h * d.sy * k
            if (w < 0.4f || h < 0.4f) continue
            val cx = d.cx * k + ox; val cy = d.cy * k + oy
            val left = cx - ic.ox * d.sx * k; val top = cy - ic.oy * d.sy * k
            if (left < minX) minX = left; if (top < minY) minY = top
            if (left + w > maxX) maxX = left + w; if (top + h > maxY) maxY = top + h
        }
        if (minX > maxX) { for (d in rings) drawFxOne(c, doc, bmp, d, k, ox, oy, 0f, 0f); return }
        val bx0 = kotlin.math.floor(minX - 2f).toInt(); val by0 = kotlin.math.floor(minY - 2f).toInt()
        val bw = kotlin.math.ceil(maxX + 2f).toInt() - bx0
        val bh = kotlin.math.ceil(maxY + 2f).toInt() - by0
        if (bw <= 0 || bh <= 0 || bw > 1400 || bh > 1400) { for (d in rings) drawFxOne(c, doc, bmp, d, k, ox, oy, 0f, 0f); return }
        if (fxRingN == null || fxRingW != bw || fxRingH != bh) {
            fxRingN?.recycle(); fxRingB?.recycle()
            fxRingN = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            fxRingB = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            fxRingW = bw; fxRingH = bh
            fxRingArrN = IntArray(bw * bh)
            fxRingArrB = IntArray(bw * bh)
        }
        val bn = fxRingN!!; val bb = fxRingB!!
        val cn = Canvas(bn); val cb = Canvas(bb)
        cn.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
        cb.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
        // EX674 更正（pc-fx-analyst）：ADD 层(bm17)只加色不改 alpha；按 bm==17 分 N/B（不假设 rings[0]=N；L0 缺失时 A=0）。
        for (d in rings) {
            if (d.bm == 17) drawFxOne(cb, doc, bmp, d, k, ox, oy, bx0.toFloat(), by0.toFloat())
            else drawFxOne(cn, doc, bmp, d, k, ox, oy, bx0.toFloat(), by0.toFloat())
        }
        // EX675（R38 ①/③）：**拆 pass** ——
        //  Pass2（先画）：B=ADD 层自身（合法 premul：A_add=min(1,Σa_i)、premul=B≤A_add）→ 0082 紫/0081 蓝散环在 L0 之外
        //    以及 L0 结束（release t≥10 / touch t≥20）后都可见、按自身 alpha 自然淡出；亮底略暗于 PC（记录）。
        //  Pass1（后画）：仅 N.alpha>0 像素：A=a0=N.alpha；premul=min(255, N+B)（中心=PC 式 S(1-a0)+ΣCa；保留加法溢出，不钳到 A
        //    → over 白≈(208,255,255)/深底≈(102,255,255) 青白；HWUI 实测保留 premul>A；touch 三层同 0060 纹理→全环区 PC 式）。
        //  Pass1 N.alpha==0 → 透明（由 Pass2 决定）；星/彩虹之后单独画（2×/不衰减）。写回字节序 R,G,B,A（LE int: (A<<24)|(b<<16)|(g<<8)|r）。
        val nPix = fxRingArrN; val bPix = fxRingArrB
        bn.getPixels(nPix, 0, bw, 0, 0, bw, bh)
        bb.getPixels(bPix, 0, bw, 0, 0, bw, bh)
        val outPixN = IntArray(bw * bh)
        val outPixB = IntArray(bw * bh)
        val count = bw * bh
        for (i in 0 until count) {
            val np = nPix[i]; val nAl = (np ushr 24) and 255
            val bp = bPix[i]; val bAl = (bp ushr 24) and 255
            val nR = (np shr 16) and 255; val nG = (np shr 8) and 255; val nB = np and 255
            val bR = (bp shr 16) and 255; val bG = (bp shr 8) and 255; val bB = bp and 255
            if (nAl > 0) {
                // Pass1（N 存在）：A=a0=N.alpha；premul=min(255, N+B)（PC 式 S(1-a0)+ΣCa；不钳到 A；非预乘读→premul=straight*alpha/255）
                var r = (nR * nAl + bR * bAl) / 255; if (r > 255) r = 255
                var g = (nG * nAl + bG * bAl) / 255; if (g > 255) g = 255
                var b = (nB * nAl + bB * bAl) / 255; if (b > 255) b = 255
                // EX681：pureAdd 时 A=0（premul=N+B 保留），overlay 上纯 ADD，不再有 L0 normal alpha 的覆盖层
                val aOut = if (fxCenterPureAdd) 0 else nAl
                outPixN[i] = (aOut shl 24) or (b shl 16) or (g shl 8) or r
                outPixB[i] = 0
            } else {
                // Pass2（仅 N.alpha==0 像素，**按 N 遮罩**防与 Pass1 重叠区 B 双计）：EX678 改为**真 ADD 近似**：
                // A=0、premul=B=straight*alpha（不钳 A；HWUI 保留 premul>A，SRC_OVER 时 out=B+dst*(1-0)=dst+B => 与 PC ADD 同式，
                // 不再像旧版 A=bAl 那样做 SRC_OVER 遮住/压暗底图与四散环）；亮底 clamp 到白与 PC 同。
                outPixN[i] = 0
                if (bAl > 0) {
                    var r = (bR * bAl + 127) / 255; if (r > 255) r = 255
                    var g = (bG * bAl + 127) / 255; if (g > 255) g = 255
                    var b = (bB * bAl + 127) / 255; if (b > 255) b = 255
                    outPixB[i] = (b shl 16) or (g shl 8) or r
                } else outPixB[i] = 0
            }
        }
        val outBufN = java.nio.ByteBuffer.allocateDirect(bw * bh * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        outBufN.asIntBuffer().put(outPixN); outBufN.rewind(); bn.copyPixelsFromBuffer(outBufN)
        val outBufB = java.nio.ByteBuffer.allocateDirect(bw * bh * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        outBufB.asIntBuffer().put(outPixB); outBufB.rewind(); bb.copyPixelsFromBuffer(outBufB)
        val save = c.save()
        canvasPaint.alpha = 255
        canvasPaint.xfermode = null
        canvasPaint.colorFilter = null
        canvasPaint.isFilterBitmap = true
        c.drawBitmap(bb, bx0.toFloat(), by0.toFloat(), canvasPaint)   // Pass2: ADD-only（合法；散环/tail 可见）
        c.drawBitmap(bn, bx0.toFloat(), by0.toFloat(), canvasPaint)   // Pass1: N-present composite（中心 PC 式）
        canvasPaint.colorFilter = null
        canvasPaint.xfermode = null
        c.restoreToCount(save)
    }

    private fun drawFxDrawsCanvas(c: Canvas, list: List<FxRuntime.Draw>, k: Float, ox: Float, oy: Float) {
        if (list.isEmpty()) return
        val doc = motion("pm_skinship") ?: return
        val bmp = motionPageBitmap("pm_skinship", "tex#001") ?: return
        // EX674（R37）：不再用整组 saveLayer×maxOpa（双重衰减：中心盘 .42-.55 而星/彩虹再×组 alpha 变 .08-.30 → 看似被中心盖住+变淡）。
        // 现在：touch/release 各自组 → 中心层（child=touch_effect / swipe_release_effect）离屏合成（A=a0, premul=min(255,N+B)）；
        // 星/彩虹（child=star / ring_2*）之后按自身 opa/顺序单独画（不乘组 alpha）；层序 touch 全先 → release 全后不变。
        logFxLayers(list, "overlay")
        var fi = 0
        while (fi < list.size) {
            val tag = list[fi].tag
            var fj = fi
            while (fj < list.size && list[fj].tag == tag) fj++
            if (tag == "touch" || tag == "release") {
                val rings = ArrayList<FxRuntime.Draw>(3)
                val others = ArrayList<FxRuntime.Draw>(8)
                for (idx in fi until fj) {
                    val d = list[idx]
                    if (d.child == "touch_effect" || d.child == "swipe_release_effect") rings.add(d) else others.add(d)
                }
                if (rings.isNotEmpty()) {
                    val nowMs = android.os.SystemClock.uptimeMillis()
                    if (nowMs - fxGroupLogMs > 300L) {
                        fxGroupLogMs = nowMs
                        AppLog.i("PMEmote", "fx center: tag=" + tag + " rings=" + rings.size + " others=" + others.size + " a0=" + String.format(java.util.Locale.US, "%.3f", rings[0].opa) + " (EX681: pureAdd=" + fxCenterPureAdd + " A=" + (if (fxCenterPureAdd) "0" else "a0") + "/premul=N+B; 星/彩虹后画不衰减)")
                    }
                    if (fxCenterV2) drawFxRingGroup(c, doc, bmp, rings, k, ox, oy)
                    else for (d in rings) drawFxOne(c, doc, bmp, d, k, ox, oy, 0f, 0f)
                    for (d in others) drawFxOne(c, doc, bmp, d, k, ox, oy, 0f, 0f)
                } else {
                    for (idx in fi until fj) drawFxOne(c, doc, bmp, list[idx], k, ox, oy, 0f, 0f)
                }
            } else {
                // EX685（EX684 独立复核）：PC drag 是 彩环(L0)→flash(L1)，**flash 在四散环之上**（priority [1,0]）；
                // EX682 把 flash 放下面是与 PC 相反。恢复 list 原序；flash 的 bm19 不再 overlay 自乘（见 drawFxOne），
                // 用 tint R×1.45/G×1.04/B×1.42 + L1 ADD 近似 PC 的 scene 乘+加青白。
                for (idx in fi until fj) drawFxOne(c, doc, bmp, list[idx], k, ox, oy, 0f, 0f)
            }
            fi = fj
        }
        canvasPaint.alpha = 255
        canvasPaint.xfermode = null
        canvasPaint.colorFilter = null
    }

    /** GL 版（--ei uioverlay 0 / overlay 关闭时的回退路径）：真实混合方程，bm19 走 DST_COLOR 乘算。 */
    private fun drawFxDrawsGl(list: List<FxRuntime.Draw>) {
        if (list.isEmpty()) return
        logFxLayers(list, "gl")
        val doc = motion("pm_skinship") ?: return
        // EX665（同标题粒子 EX413）：上一次画 UI 部件可能留下 SCISSOR 裁剪窗 → FX 被裁掉大半；
        // GL 兜底路径画 FX 前无条件关掉。
        if (clipOn) { GLES20.glDisable(GLES20.GL_SCISSOR_TEST); clipOn = false }
        GLES20.glUseProgram(program)
        resetRot()
        setBlend(16)
        for (d in list) {
            if (d.opa <= 0.003f) continue
            val ic = doc.icon(d.tex, d.icon) ?: continue
            val pg = motionPage("pm_skinship", d.tex)
            if (pg == 0) continue
            val (pw, ph) = motionPageSize["pm_skinship/" + d.tex] ?: (1024 to 1024)
            val w = ic.w * d.sx
            val h = ic.h * d.sy
            val x = d.cx - ic.ox * d.sx
            val y = d.cy - ic.oy * d.sy
            if (d.angle != 0f) {
                val rad = Math.toRadians(d.angle.toDouble())
                rotSin = Math.sin(rad).toFloat(); rotCos = Math.cos(rad).toFloat()
                rotPx = d.cx; rotPy = d.cy
            } else resetRot()
            setBlend(d.bm, true)
            // EX674（R37 更正 2）：color=-1 → MODULATE2X 2×（uColor rgb×2；normal 混合不变）
            val m2 = if (d.hasColor && d.color == -1) 2f else 1f
            drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
                x, y, w, h, m2, m2, m2, d.opa.coerceIn(0f, 1f))
        }
        resetRot()
        setBlend(16)
    }

    private fun blendFor(p: MotionDoc.Part): Int {
        if (p.bmExplicit) return p.bm
        // EX444：CONFIG 选中行的文字**不是**"纯白闪光副本"，而是 MODULATE2X 的 2 倍字色
        // （PC 的 bm 高 4 位 0x10 = MODULATE2X，color 0xFFFFFFFF ⇒ 2×c/255）。走 alpha + 2× 才是白的。
        if (isCfgRowOn(p)) return p.bm
        if (p.hasColor && p.color == -1) return 17      // 纯白副本 ⇒ 加法（发光/闪一下）
        if (pillAddColor && p.hasColor) return 17       // A/B：任何 color 位都按加法
        return p.bm
    }
    /**
     * `bm=19` 的方程：**默认仍走普通 alpha**（`--ei bm19 1` 可切到逆向读法做 A/B）。
     *
     * 逆向给出的表（`work/_pc_re.md`）是 8 条固定混合表、索引 = `(flags & 0x0F)`：
     *  idx0 = SRCALPHA/INVSRCALPHA（alpha）、idx1 = SRCALPHA/ONE（加法）、
     *  **idx3 = DESTCOLOR/INVSRCALPHA（乘算族）**。数据里 `bm` 只有 0/17/19，17→idx1 与实测吻合。
     *
     * ⚠️ 但 **19→idx3 的实机 A/B 与该读法矛盾**（2026-10-20 实测，`wm size 960x670` 1:1）：
     *   · alpha：标题卡 **MAE 2.384**，网格区（40..300 × 40..140）我们 234.0 = 原版 234.0；
     *   · 乘算：标题卡 **MAE 3.095**（更差），全幅均值 +2.1/+2.5/+2.3（**变亮**，与"乘算应更暗"相反），
     *     网格区 235.2。
     * 结论：**要么 idx3 的表项 {BLENDOP,DESTBLEND,SRCBLEND} 被读反（src/dest 互换），要么索引不是 bm&0x0F**。
     * 在重新逆向之前不改默认 —— 只保留开关与这条矛盾记录，避免"按未证实的结论改渲染"。
     */
    @Volatile private var bm19Multiply = false
    /**
     * EX438e：`bm=21` 的混合模式（A/B 用 `--ei bm21 0/1/2`）。
     * 关键事实：环贴图（`tex-texture.webp` 的 icon 0012）本身就是**灰色细线环**（不透明像素以灰为主），
     * 所以只要**普通 alpha** 盖在面板上就已经是"偏黑"的淡环 —— 不需要再去减色。
     * 0 = alpha（默认，最接近 PC）；1 = REVSUBTRACT（减色，会过黑）；2 = dst*(1-a)（按 alpha 压暗）。
     */
    // EX485：子代理反汇编 + 本机核对混合表后确认：bm=21 = **row5 = REVSUBTRACT(dst − src·src.a)**
    // （exe @0x2A3AC8 / emotedriver.dll @0x1007DCF0：BLENDOP=3, DESTBLEND=1(ONE), SRCBLEND=5(SRCALPHA)）。
    // 默认改成 1（REVSUBTRACT + SRC_ALPHA/ONE）；0=alpha、2=dst*(1-a) 保留做 A/B。
    @Volatile var bm21Mode = 1
    /** EX626：bm=4/20 的混合表 idx4 = ADD/ONE/INVDESTCOLOR（dst' = src·(1−dst) + dst）。--ei bmidx4 0 退回普通 alpha。 */
    @Volatile var bmIdx4On = true
    /**
     * 环的明暗系数（直接乘进最终的 alpha）。`--ei ringlight 0..100`。
     *
     * EX494（用户 2026-11-23："环的颜色确实深了"）：实测（`_shots/ex493/r0|r1|r2.png` 三张同一句的
     * 逐像素差）—— `ringlight 70` 时环能把一个 **252 的亮像素压到 127**（Δ=123/255；两环重叠处更深），
     * `35` 时最大 Δ≈20。而 PC 参照（EX486 匹配滤波）的等效贡献 **≤2/255**。
     *
     * 链条：减法量 = tex.rgb × src.a，而 src.a = `Part.opa`(0.502 = 父层 meswin 的 opa 计入)
     * × `wt`(窗 alpha) × 本系数；着色器只把 uColor.a 乘进 alpha、**RGB 不乘**（`StageRenderer` 的
     * 片元 `vec4(c.rgb*uColor.rgb, c.a*uColor.a*a)`）⇒ 视觉重量 ≈ 0.5 × 本系数。
     * 所以"全强度 1.0"约等于把窗内亮点压掉一半，偏狠；默认收到 **0.30**。
     */
    @Volatile var ringLight = 0.30f
    fun setBm19(b: Boolean) { bm19Multiply = b }
    /**
     * 按部件的 `bm` 设混合。17 = 加法（与录屏/参考截图两次吻合），其余按 alpha；
     * 必须无条件设置：舞台/文字/转场那边也会改混合，缓存跳过会让标题屏继承到错误的方程。
     */
    private fun setBlend(bm: Int, forceMul19: Boolean = false) {
        blendCur = bm
        GLES20.glEnable(GLES20.GL_BLEND)
        // 方程是全局状态：每个部件都要先复位，否则 REVSUBTRACT 会漏给后面的部件
        // EX488（子代理第三轮）：bm 的 alpha 通道单独设——REVSUBTRACT 只改颜色，目标 alpha 必须保持不动
        GLES20.glBlendEquationSeparate(GLES20.GL_FUNC_ADD, GLES20.GL_FUNC_ADD)
        when (bm) {
            // EX423：`bm=21` 出现在 `pm_main` 的 `MSGWIN/mes_ring1|2`（消息窗上那两个长循环圆环，
            // 全库共 18 个部件）。按 `(bm & 0x0F)` 索引混合表：17→idx1=加法（已两次吻合），
            // 21→idx5。idx5 的方程尚未逆向确证，先按**加法**试（环是发光装饰）；
            // `--ei bm21 0` 退回 alpha，可 A/B。
            // EX438d（用户：「圈太黑了，不像 pc 的」）：REVSUBTRACT 是"减色"，减法量 = 环贴图的颜色，
            // 白环一减就过头 ⇒ 比 PC 黑得多。引擎里同一族的另一种写法是**按 alpha 压暗**：
            //     Final = dst * (1 - srcAlpha)          （= GL_ZERO / GL_ONE_MINUS_SRC_ALPHA）
            // 环贴图的 alpha 本身是柔和渐变（opa=0.5），压暗量就有层次，才是 PC 那种"淡黑影"。
            // --ei bm21 0/1/2 可切：0=alpha、1=REVSUBTRACT、2=dst*(1-a)（默认）。
            21 -> when (bm21Mode) {
                1 -> {
                    // 行 5 = (REVSUBTRACT, DESTBLEND=ONE, SRCBLEND=SRCALPHA | alpha: ADD, ONE, ZERO)
                    // ⇒ 颜色 C' = C_dst − C_src·src.a，**alpha A' = A_dst（环不改目标 alpha）**。
                    // 以前用 glBlendEquation/glBlendFunc 会把 alpha 也算进去，和引擎不一致。
                    GLES20.glBlendEquationSeparate(GLES20.GL_FUNC_REVERSE_SUBTRACT, GLES20.GL_FUNC_ADD)
                    GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE, GLES20.GL_ZERO, GLES20.GL_ONE)
                }
                2 -> GLES20.glBlendFunc(GLES20.GL_ZERO, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                else -> GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            }
            17 -> GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)   // 加法
            // EX665：FX 运行时（forceMul19=true）按 R21 §9.1/eluna 混合表强制 bm19=(DST_COLOR, ONE_MINUS_SRC_ALPHA) 乘算；
            // 全局标题/面板路径仍由 --ei bm19 控制（历史 A/B 结论未推翻）。
            19 -> if (bm19Multiply || forceMul19) GLES20.glBlendFunc(GLES20.GL_DST_COLOR, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                  else GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            // EX626：bm=4/20 的混合表 idx4 = ADD/ONE/INVDESTCOLOR（dst' = src·(1−dst) + dst）。
            // 黑板(0009) 黑色 src ⇒ dst'=dst 完全不可见；彩色 base ⇒ 加法提亮。--ei bmidx4 0 退回普通 alpha。
            else -> if ((bm and 0x0F) == 4 && bmIdx4On) {
                GLES20.glBlendFuncSeparate(GLES20.GL_ONE_MINUS_DST_COLOR, GLES20.GL_ONE, GLES20.GL_ZERO, GLES20.GL_ONE)
            } else {
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            }
        }
    }

    /** 画标题：按 title.json 的部件表逐层贴图；Press START 那一条按 1.2 s 周期脉动 */
    private fun drawTitle() {
        if (drawTitleMotion()) return
        val st = titleState ?: return
        val doc = titleDoc ?: return
        val arr = doc.optJSONObject("states")?.optJSONArray(st) ?: return
        if (titleDbg++ < 3) AppLog.i("Plamemo", "drawTitle " + st + " parts=" + arr.length())
        // 20:9 屏上 16:9 的舞台会被信箱化（左右黑边）—— 先铺一块比舞台大的底色盖住黑边：
        // 卡片屏用白、菜单用深蓝，避免出现「多出来的黑边/阴影」
        if (st.startsWith("card")) drawSolid(-400f, -400f, 1760f, 1344f, 1f, 1f, 1f, 1f)
        else if (st == "menu") drawSolid(-400f, -400f, 1760f, 1344f, 0.04f, 0.06f, 0.15f, 1f)
        val sec = (android.os.SystemClock.uptimeMillis() - titleT0) / 1000f
        val blink = 0.55f + 0.45f * ((Math.sin((sec / 1.2f) * 2.0 * Math.PI) + 1.0) / 2.0).toFloat()
        // 顺序：背景层 → 粉色光标 → 其余（文字/徽章）。
        // 既满足「粉色在文字下面被绘制」，又不会被不透明的背景盖住（之前挪到最前面就被盖没了）。
        if (st == "menu") {
            for (i in 0 until arr.length()) {
                val p = arr.getJSONArray(i)
                if (p.optString(10) != "tmenu_bg") continue
                val pg = titlePage(p.getString(0)); if (pg == 0) continue
                val (pw3, ph3) = titlePageSize[p.getString(0)] ?: (1024 to 1024)
                drawQuad(pg, pw3.toFloat(), ph3.toFloat(), p.getDouble(1).toFloat(), p.getDouble(2).toFloat(),
                    p.getDouble(3).toFloat(), p.getDouble(4).toFloat(), p.getDouble(5).toFloat(), p.getDouble(6).toFloat(),
                    p.getDouble(7).toFloat(), p.getDouble(8).toFloat(), 1f, 1f, 1f, p.optDouble(9, 1.0).toFloat())
            }
            drawMenuCursor(doc, st)
        }
        for (i in 0 until arr.length()) {
            val skipBg = st == "menu" && arr.getJSONArray(i).optString(10) == "tmenu_bg"
            if (skipBg) continue
            val p = arr.getJSONArray(i)
            val page = titlePage(p.getString(0))
            if (page == 0) continue
            val (pw, ph) = titlePageSize[p.getString(0)] ?: (1024 to 1024)
            // drawQuad 的 uv 是**像素**（内部自己归一化），别传 0..1
            val u0 = p.getDouble(1).toFloat()
            val v0 = p.getDouble(2).toFloat()
            val uw = p.getDouble(3).toFloat()
            val vh = p.getDouble(4).toFloat()
            val x = p.getDouble(5).toFloat()
            val y = p.getDouble(6).toFloat() + titleDy
            val w = p.getDouble(7).toFloat()
            val h = p.getDouble(8).toFloat()
            var a = p.optDouble(9, 1.0).toFloat()
            if (a <= 0.01f) continue
            val label = p.optString(10)
            val icon = p.optString(11)
            if (label == "icon1" && icon == "0000") a *= blink   // 只让「Press START」那一条闪
            // 卡片背景的「网纹/摩天轮」在原版里非常淡：实测灰线均值 我们 200 / 原版 227，故半透明处理
            // 原版起始卡几乎是纯白（实测顶部中央 原版 243 / 我们 183）：
            // 摩天轮那两张根本不该在卡片上出现，网格只留很淡的一层
            if (st.startsWith("card")) {
                if (label == "icon1" && (icon == "0008" || icon == "0009")) a = 0f
                else if (label == "v_grid" || label == "h_grid") a *= 0.35f
            }
            drawQuad(page, pw.toFloat(), ph.toFloat(), u0, v0, uw, vh, x, y, w, h, 1f, 1f, 1f, a)
        }
    }

    /** 调试开关：true = 走老的「GL 线程同步解码」，用来 A/B 对比卡顿（--ei synctex 1） */
    @Volatile private var syncTex = false
    fun setSyncTex(b: Boolean) { syncTex = b }

    private var texMiss = 0
    private var blitNanos = 0L
    /** EX476：最近一次统计的"单帧工作量"（ms）—— 刷新率自适应用它挑目标档位 */
    @Volatile var workMsAvg = 0L
    @Volatile var workMsP95 = 0L
    /** EX476：最近一次"呈现帧率"（真画的帧数/秒） */
    @Volatile var presentedFps = 0f
    private var fpsWall0 = 0L
    private var fpsFrames0 = 0
    /** EX474：真正画了多少帧（onDrawFrame 次数）——和"逻辑帧"不是一回事 */
    @Volatile private var renderCount = 0L
    private var renderWall0 = 0L
    private var renderCount0 = 0L
    private var blitProgram = 0
    private var blitAPos = -1
    private var blitAUV = -1
    private var blitUPos = -1
    private var blitUSize = -1
    private var blitUStage = -1
    private var blitUTex = -1
    private var blitURot = -1
    private var blitUPivot = -1
    private var blitUUV = -1            // EX465：每帧纹理未命中次数（判"每帧重新解码/上传"）
    private fun texOf(file: String): Int? {
        texCache[file]?.let { return it }
        texMiss++
        if (syncTex) return texOfSync(file)
        requestTex(file)          // 不在 GL 线程解码；这一帧先不画，等它准备好
        return null
    }

    private fun texOfSync(file: String): Int? {
        val path = "webp/image/$file.psb.m/$file.webp"
        return try {
            val bmp = assets.open(path).use { BitmapFactory.decodeStream(it) } ?: return null
            texSize[file] = bmp.width to bmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            val bytes = bmp.width * bmp.height * 4
            bmp.recycle()
            texCache[file] = id[0]
            texBytes[file] = bytes
            texBytesTotal += bytes
            evictTextures()
            id[0]
        } catch (e: Throwable) { null }
    }

    /** 超预算就从「最久没被取用」的开始删（访问序由 LinkedHashMap 维护） */
    private fun evictTextures() {
        if (texBytesTotal <= texBudget) return
        val it = texCache.entries.iterator()
        while (texBytesTotal > texBudget && it.hasNext()) {
            val e = it.next()
            GLES20.glDeleteTextures(1, intArrayOf(e.value), 0)
            texBytesTotal -= (texBytes.remove(e.key) ?: 0)
            it.remove()
        }
    }

    private fun build(v: String, f: String): Int {
        val p = GLES20.glCreateProgram()
        val vsId = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER).also { GLES20.glShaderSource(it, v); GLES20.glCompileShader(it) }
        val fsId = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER).also { GLES20.glShaderSource(it, f); GLES20.glCompileShader(it) }
        // 编译/链接失败必须打出来：以前静默失败 ⇒ 整个舞台黑屏（用户只看到黑屏，日志里什么也没有）
        val ok = IntArray(1)
        GLES20.glGetShaderiv(vsId, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) AppLog.e("Plamemo", "vertex shader FAIL: " + GLES20.glGetShaderInfoLog(vsId))
        GLES20.glGetShaderiv(fsId, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) AppLog.e("Plamemo", "fragment shader FAIL: " + GLES20.glGetShaderInfoLog(fsId))
        GLES20.glAttachShader(p, vsId); GLES20.glAttachShader(p, fsId); GLES20.glLinkProgram(p)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) AppLog.e("Plamemo", "program link FAIL: " + GLES20.glGetProgramInfoLog(p))
        return p
    }
}
