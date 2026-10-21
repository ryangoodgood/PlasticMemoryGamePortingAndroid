package com.plamemo.player

import android.content.res.AssetManager
import android.graphics.BitmapFactory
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
    @Volatile private var btStart = 0L
    @Volatile private var globalAlpha = 1f
    /** 截帧请求：下一次绘制完成后把画面读成 Bitmap（存档缩略图用） */
    @Volatile private var captureCb: ((android.graphics.Bitmap) -> Unit)? = null

    @Volatile private var surfW = 0
    @Volatile private var surfH = 0

    fun captureFrame(cb: (android.graphics.Bitmap) -> Unit) {
        captureCb = cb
        android.util.Log.i("Plamemo", "capture requested " + surfW + "x" + surfH)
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
    @Volatile private var msPerChar = 28L

    /** 每字毫秒（引擎 chStep = (1 - textSpeed) * 50，见 envplayer.nut:3227） */
    fun setMsPerChar(ms: Long) { if (ms in 1..200) msPerChar = ms }
    @Volatile private var animStart = 0L
    /* 消息窗「弹出来」的动画起点。PC 版是 pm_main 里 MSGWIN/show 的 E-mote 时间线
       （mes_ring1/mes_ring2 两个环形子动效），完全照搬要跑 E-mote 插值；
       这里先做一个同调性的近似：整窗淡入 + 上移 10px，名字板再晚 60ms 淡入。 */
    @Volatile private var winStart = 0L

    /* 口型（lip-sync）：vols 是 60fps 逐帧的 0/1/2，vn 是这条语音的角色名。
       引擎给「带 voice 的那个角色」换嘴型（见编辑器 lipFaceOf，实测覆盖 99.7%）。 */
    @Volatile private var lipWho = ""
    @Volatile private var lipVols: IntArray? = null
    @Volatile private var lipStart = 0L

    /** 正文与人名固定 24 / 16（pm_main 的 motioninfo 写死；字库按同尺寸烘焙，倍率恒 1） */
    private val bodySize = 24
    private val nameSize = 16

    fun setLine(
        bg: List<String>, bgF: IntArray, cs: List<CharSpec>, text: String, who: String,
        cg: List<String>, cgF: IntArray, gone: List<CharSpec> = emptyList(),
        emo: List<EmoSpec> = emptyList(), trMs: Int = 0,
        trRule: String = "", trVague: Int = 64, bt: Int = 0
    ) {
        if (bt > 0) {
            prevStageBgs = bgFiles; prevStageChars = chars; prevStageCgs = cgFiles
            btMs = bt; btStart = android.os.SystemClock.uptimeMillis()
        } else btMs = 0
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
        revealStart = android.os.SystemClock.uptimeMillis(); revealAll = false
        animStart = revealStart
        lipVols = null; lipWho = ""
        // 窗口动画只在「从没有到有」时播一次；连续对话每句都重播会看到框在抖
        winStart = if (hadWindow) 0L else android.os.SystemClock.uptimeMillis()
    }

    /** 窗口动画进度 0..1；1 = 已完成。
     *  时长按 pm_main 的 MSGWIN/show **22 帧 / 60fps = 367 ms**（PC 侧实测，work/pc_side_report.md §4）；
     *  名字板在 show 的第 5 帧出现 ⇒ 延后 83 ms。 */
    private fun winT(delayMs: Long = 0): Float {
        val t = (android.os.SystemClock.uptimeMillis() - winStart - delayMs).toFloat() / 367f
        return t.coerceIn(0f, 1f)
    }

    /** 语音真正开始播时调用：vols 与角色名，之后按 60fps 自己算帧 */
    fun setLip(vols: IntArray?, who: String) {
        lipVols = vols
        lipWho = who ?: ""
        lipStart = android.os.SystemClock.uptimeMillis()
    }

    private fun lipFrame(): Int {
        val v = lipVols ?: return -1
        if (v.isEmpty()) return -1
        val ms = android.os.SystemClock.uptimeMillis() - lipStart
        return ((ms * 60L) / 1000L).toInt().coerceIn(0, v.size - 1)
    }

    fun revealNow() { revealAll = true }

    fun revealed(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        return revealAll || now - revealStart >= body.length * msPerChar
    }

    private var program = 0
    private var aPos = 0; private var aUV = 0
    private var uPos = 0; private var uSize = 0; private var uStage = 0
    private var uTex = 0; private var uUV = 0; private var uAlpha = 0; private var uColor = 0
    private var uRot = 0; private var uPivot = 0
    private var uMask = 0; private var uUseMask = 0; private var uProgress = 0; private var uVague = 0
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
        void main(){
            vec4 c = texture2D(uTex, vUV);
            float a = uAlpha;
            if (uUseMask > 0.5) {
                // 遮罩图是灰度图：值越小越先透出（map18/map01 就是竖条/横条）
                float m = texture2D(uMask, vec2(vScr.x, 1.0 - vScr.y)).r;
                a *= clamp((uProgress - m) * 255.0 / max(uVague, 1.0), 0.0, 1.0);
            }
            gl_FragColor = vec4(c.rgb * uColor.rgb, c.a * uColor.a * a);
        }
    """.trimIndent()

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        android.util.Log.i("Plamemo", "onSurfaceCreated")
        program = build(vs, fs)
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

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        surfW = w; surfH = h
        val s = minOf(w / 960f, h / 544f)
        val vx = ((w - 960 * s) / 2).toInt(); val vy = ((h - 544 * s) / 2).toInt()
        val vw = (960 * s).toInt(); val vh = (544 * s).toInt()
        GLES20.glViewport(vx, vy, vw, vh)
        // 对位用：把「舞台在 Surface 里的像素矩形」打出来，截图比对脚本据此换算
        android.util.Log.i("Plamemo", "onSurfaceChanged " + w + "x" + h + " vp=" + vx + "," + vy + "," + vw + "," + vh)
    }

    // ---- 帧耗时统计（每 60 帧打一行，用来判断卡顿是代码 spike 还是模拟器基线）----
    private val frameTimes = LongArray(256)
    private var frameIdx = 0
    private var frameCount = 0

    private fun recordFrame(start: Long) {
        val d = (android.os.SystemClock.uptimeMillis() - start)
        frameTimes[frameIdx % frameTimes.size] = d
        frameIdx++
        frameCount++
        if (frameCount < 32) return          // 前 30 帧是启动/首场景加载，不计入稳态统计
        if ((frameCount - 30) % 20 == 0) {
            val n = minOf(frameCount - 30, frameTimes.size)
            if (n < 2) return
            val size = frameTimes.size
            val sorted = LongArray(n) { frameTimes[(((frameIdx - 1 - it) % size) + size) % size] }.sortedArray()
            val avg = sorted.sum() / n
            val p95 = sorted[(n * 95 / 100).coerceAtMost(n - 1)]
            val over32 = sorted.count { it > 32 }
            android.util.Log.i("Plamemo", "frame: n=" + n + " avg=" + avg + "ms p95=" + p95 + "ms max=" + sorted.last() + "ms over32=" + over32)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        if (frameDbg++ < 2) android.util.Log.i("Plamemo", "onDrawFrame #" + frameDbg + " title=" + titleState)
        val t0 = android.os.SystemClock.uptimeMillis()
        uploadReady()
        // 标题屏用 clear 铺满整屏，避免 16:9 舞台信箱化后左右出现黑边（用户反馈的「阴影」之一）
        if (titleState != null) {
            if (titleState!!.startsWith("card")) GLES20.glClearColor(1f, 1f, 1f, 1f)
            else GLES20.glClearColor(0.04f, 0.06f, 0.15f, 1f)
        } else {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uStage, 960f, 544f)
        resetRot()
        // 标题模式：只画标题，不画剧本舞台
        if (titleState != null) {
            drawTitle()
            recordFrame(t0)
            return
        }
        // 整屏合成模式（EXTRA 面板等）
        if (screenStateName != null) {
            drawScreen()
            recordFrame(t0)
            return
        }
        // 对话框模式：黑底 + 对话框（启动时的「读文档」弹窗）
        if (dlgState != null) {
            drawDialog()
            recordFrame(t0)
            return
        }
        // ① 背景 / 图层（zpos 降序 → 先画远的）。有转场时先把上一行的图按 (1−t) 垫在下面
        val bgT = maxFade(bgFade)
        if (bgT < 1f) for (f in prevBgs) if (f.isNotEmpty())
            drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, 1f - bgT)
        for (i in bgFiles.indices) {
            val f = bgFiles[i]
            if (f.isEmpty()) continue
            val a = layerAlpha(bgFade, i)
            drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, a)
        }
        // ② 立绘：先画正在淡出的（上一行的人），再画当前的
        for (c in goneChars) drawChar(c)
        for (c in chars) drawChar(c)
        // ②' 情绪符号（class=layer，画面上的「汗滴/问号/闪电」）
        drawEmos()
        // ③ CG（event，恒在立绘之上）
        val cgT = maxFade(cgFade)
        if (cgT < 1f) for (f in prevCgs) if (f.isNotEmpty())
            drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, 1f - cgT)
        for (i in cgFiles.indices) {
            val f = cgFiles[i]
            if (f.isEmpty()) continue
            drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, layerAlpha(cgFade, i))
        }
        // ③'' blacktrans：前半段让旧画面**完全盖住**新画面并压黑，后半段露新画面、黑幕退场
        val btT = if (btMs > 0) ((android.os.SystemClock.uptimeMillis() - btStart).toFloat() / btMs).coerceIn(0f, 1f) else 1f
        if (btMs > 0 && btT < 0.5f) {
            for (f in prevStageBgs) if (f.isNotEmpty())
                drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, 1f)
            for (c in prevStageChars) drawChar(c)
            for (f in prevStageCgs) if (f.isNotEmpty())
                drawTex(f, 0f, 0f, 1f, 1f, 0f, 0f, 960f, 544f, 1f, 1f, 1f, 1f)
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
        // ④ 消息窗
        if (body.isNotEmpty() || speaker.isNotEmpty()) {
            if (winTex != 0) drawMsgWin() else drawSolid(32f, 412f, 896f, 132f, 0.04f, 0.06f, 0.12f, 0.80f)
        }
        // ③''' blacktrans 的黑幕（盖在消息窗之上，因为数据里同时带 msgoff=1）
        if (btMs > 0 && btT < 1f) {
            val a = if (btT < 0.5f) btT * 2f else (1f - btT) * 2f
            drawSolid(0f, 0f, 960f, 544f, 0f, 0f, 0f, a)
        }
        recordFrame(t0)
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
            } catch (e: Throwable) { android.util.Log.i("Plamemo", "capture fail: " + e) }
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
            android.util.Log.i("Plamemo", "emo: data=" + (data != null) + " atlas=" + emoAtlas + " list=" + list.size)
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

    private fun drawMsgWin() {
        val wt = winT()
        val winDy = (1f - wt) * 10f            // 从下往上浮 10px
        drawParts(ui.optJSONArray("win"), winDy, wt)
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

        val shown = if (revealAll) body else {
            val n = ((android.os.SystemClock.uptimeMillis() - revealStart) / msPerChar).toInt()
            body.take(n.coerceIn(0, body.length))
        }
        // 断行与实画必须用同一套字距（width 字段，见编辑器 fontAdvOf）；
        // 行数上限 = floor(框高 / 行高)（96/36 = 2），超出部分不画 —— 与编辑器一致。
        val maxLines = maxOf(1, (bh / lineH).toInt())
        val lines = wrapText(fontCodes, shown, bw)
        for ((idx, ln) in lines.withIndex()) {
            if (idx >= maxLines) break
            drawTextRun(fontCodes, "textfont24", ln, bx, by + 1f + idx * lineH + winDy, mr, mg, mbl)
        }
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

    private fun wrapText(codes: Map<String, IntArray>, s: String, maxW: Float): List<String> {
        val out = ArrayList<String>()
        var cur = StringBuilder()
        var w = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val key = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (key == "\n") { out.add(cur.toString()); cur = StringBuilder(); w = 0f; continue }
            if (key.length == 1 && invisible(key[0])) continue
            val a = advOf(codes, key)
            if (w > 0f && w + a > maxW) { out.add(cur.toString()); cur = StringBuilder(); w = 0f }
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
    private fun drawTextRun(
        codes: Map<String, IntArray>, fontName: String, s: String, x0: Float, yTop: Float,
        r: Float, g: Float, b: Float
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
            val tex = fontTex(fontName, page)
            if (tex != null) drawGlyph(tex, gx, gy, gw, gh, pen, yTop, gw, gh, r, g, b)
            pen += adv
        }
    }

    private fun drawChar(c: CharSpec) {
        val m = meta.optJSONObject(c.file) ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val tt = if (c.animMs > 0) ((now - animStart).toFloat() / c.animMs).coerceIn(0f, 1f) else 1f
        val ease = tt * tt * (3f - 2f * tt)
        val alpha = (if (c.fadeOut) (1f - ease) * c.alpha else ease * c.alpha) * globalAlpha
        if (alpha <= 0.01f) return
        // 小幅移动（xpos MoveAction）：按播放头在相邻关键点之间插值
        var animDx = 0f
        c.ax?.let { a ->
            val el = (android.os.SystemClock.uptimeMillis() - animStart).toFloat()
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
        val vols = lipVols ?: return c.face
        val fr = lipFrame()
        if (fr < 0) return c.face
        val who = lipWho
        val mine = (who.isNotEmpty() && c.name == who) || (chars.size == 1 && who.isNotEmpty())
        if (!mine) return c.face
        val vol = vols[fr]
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
                         x: Float, y: Float, w: Float, h: Float, r: Float, g: Float, b: Float, a: Float) {
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRot, rotSin, rotCos)
        GLES20.glUniform2f(uPivot, rotPx, rotPy)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUV, sx / texW, sy / texH, sw / texW, sh / texH)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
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

    private fun drawGlyph(tex: Int, sx: Float, sy: Float, sw: Float, sh: Float,
                          x: Float, y: Float, w: Float, h: Float, r: Float, g: Float, b: Float) {
        val imgW = fontTexW[tex] ?: 1
        val imgH = fontTexH[tex] ?: 1
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUV, sx / imgW, sy / imgH, sw / imgW, sh / imgH)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
        GLES20.glUniform1f(uAlpha, 1f)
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
        GLES20.glUniform4f(uUV, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(uPos, x, y)
        GLES20.glUniform2f(uSize, w, h)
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
    @Volatile private var titleDy = 0f            // 上移量（0 → -544 就是「页面上移」）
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

    private fun menuFrames(): Float = (android.os.SystemClock.uptimeMillis() - titleT0) / 1000f * 60f

    /** 展开子层：默认选中 LOAD（原版 10.167 s 粉条落到 LOAD 那一行） */
    fun expandSubMenu() {
        if (subMode == 1) return
        // 菜单 62 帧的出场还没走完就先等它走完，避免两段动画互相盖
        subF0 = maxOf(menuFrames(), 61f)
        subSel = 0
        subMode = 1
        android.util.Log.i("Plamemo", "sub expand f0=" + subF0.toInt())
    }

    /** 收起子层（指针离开 CONTINUE ∪ 子层时调用） */
    fun collapseSubMenu() {
        if (subMode != 1) return
        subF0 = menuFrames()
        subMode = 2
        android.util.Log.i("Plamemo", "sub collapse f0=" + subF0.toInt())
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

    /** 切到某个标题状态（card / menu / …）；传 null 关闭标题，回到剧本 */
    fun setTitle(state: String?) {
        if (titleDoc == null) titleDoc = runCatching {
            org.json.JSONObject(assets.open("title.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        titleState = state
        titleT0 = android.os.SystemClock.uptimeMillis()
        titleDy = 0f
        subMode = 0; subF0 = -1f; subSel = 0
        // 原版进菜单时总有一项是高亮的：默认停在第一项
        hoverLabel = if (state == "menu") "new game" else null
        android.util.Log.i("Plamemo", "setTitle " + state + " doc=" + (titleDoc != null) +
            " states=" + (titleDoc?.optJSONObject("states")?.length() ?: -1))
    }

    // ---------------- 系统对话框（pc pm_dialog 图集；启动时的「读文档」弹窗就是它） ----------------
    @Volatile private var dlgState: String? = null
    @Volatile private var dlgText: String = ""
    @Volatile private var dlgT0 = 0L
    /** 退场动画的起点（>0 表示正在播 `hide`，播完自动清 dlgState） */
    @Volatile private var dlgHideAt = 0L
    private var dlgDoc: org.json.JSONObject? = null
    private val dlgPageTex = HashMap<String, Int>()
    private val dlgPageSize = HashMap<String, Pair<Int, Int>>()

    /** 显示一个对话框状态（NOTIFY_normal / OK_normal / YESNO_normal…）；text 为空就只画框 */
    fun setDialog(state: String?, text: String = "") {
        if (dlgDoc == null) dlgDoc = runCatching {
            org.json.JSONObject(assets.open("pm_dialog.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        dlgState = state
        dlgText = text
        dlgT0 = android.os.SystemClock.uptimeMillis()
        dlgHideAt = 0L
        android.util.Log.i("Plamemo", "setDialog " + state + " text=" + text + " doc=" + (dlgDoc != null))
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
    fun setDialogKey(state: String, key: String, sub: String = "游戏数据") {
        var t = sysText(key)
        if (t.startsWith("%C")) t = t.substring(2)
        t = t.replace("\$S", sub)
        setDialog(state, t)
    }

    private var sysTextTable: org.json.JSONObject? = null
    private fun sysText(key: String): String {
        if (sysTextTable == null) sysTextTable = runCatching {
            org.json.JSONObject(assets.open("systemtext.json").bufferedReader().use { it.readText() })
        }.getOrNull()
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
            android.util.Log.i("Plamemo", "dialog page fail " + name + ": " + e)
            0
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
            dt = (now - dlgHideAt) / 1000f * 60f
            dstate2 = "hide"
            if (dt > 30f) { dlgState = null; dlgHideAt = 0L; return }
        } else {
            dt = (now - dlgT0) / 1000f * 60f
            val names = motion("pm_dialog")?.stateNames(dobj) ?: emptyList()
            dstate2 = if (dt < 35f && names.contains("show")) "show" else "normal"
        }
        val fadeIn = 1f
        val mdoc = motion("pm_dialog")
        if (mdoc != null && mdoc.hasObject(dobj)) {
            if (dlgDbg++ < 3) android.util.Log.i("Plamemo", "drawDialog(motion) " + dobj + "/" + dstate2 + " t=" + dt.toInt() + " text=" + dlgText)
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            val parts = mdoc.parts(dobj, dstate2, dt, mapOf("select" to 0, "disable" to 0))
            drawMotionParts("pm_dialog", parts, k, dyOff, fadeIn)
        } else {
            // 兜底：老的烘焙表路径
            val doc = dlgDoc ?: return
            val arr = doc.optJSONObject("states")?.optJSONArray(st) ?: return
            if (dlgDbg++ < 3) android.util.Log.i("Plamemo", "drawDialog(baked) " + st + " parts=" + arr.length() + " text=" + dlgText)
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
        // 文字：引擎用系统字体画在窗口里（pm_dialog 只给框，没有字符串）
        if (dlgText.isNotEmpty()) {
            val c = 0xFF2B2B2B.toInt()
            val r = ((c shr 16) and 0xFF) / 255f
            val gg = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            // NOTIFY 窗口（缩放后 189,174 582×192）：文字按行居中，24px / 行高 30
            val lines = dlgText.split("\n").filter { it.isNotEmpty() }
            val lineH = 30f
            var y = 174f + (192f - lines.size * lineH) / 2f + 4f
            for (ln in lines) {
                val w = ln.length * 24f
                val x = 189f + (582f - w) / 2f
                drawTextRun(fontCodes, "textfont24", ln, x, y, r, gg, b)
                y += lineH
            }
        }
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
        android.util.Log.i("Plamemo", "setScreen " + motion + "/" + state + " doc=" + (screenDoc != null))
    }

    fun clearScreen() { screenStateName = null }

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

    fun setSlotThumb(i: Int, bmp: android.graphics.Bitmap?) { slotPending[i] = bmp }

    private fun flushSlotPending() {
        if (slotPending.isEmpty()) return
        for ((i, bmp) in slotPending) {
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
        slotPending.clear()
    }

    /**
     * 把每格的缩略图贴进**数据给的矩形**：矩形由 [MotionDoc.areaBoxes] 算出
     * （`Save_thumbnail/bt` 的 `thumbnail` 面积层，178×100），这里不写任何格子坐标。
     * 槽号直接取实例层名 `thumbnail_01..06` 的尾号（槽位是数据里的 6 个 type=3 层）。
     */
    private fun drawSaveSlots(doc: MotionDoc, obj: String, state: String, selFor: Map<String, Int>,
                              k: Float, dyOff: Float) {
        flushSlotPending()
        val boxes = doc.areaBoxes(obj, state, 0f, mapOf("select" to 0, "disable" to 0), selFor)
        var drawn = 0
        val sb = StringBuilder()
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
        setBlend(0)
        if (slotDbg % 60 == 0) {
            android.util.Log.i("Plamemo", "saveSlots " + obj + "/" + state + " areas=" + boxes.size +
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
            android.util.Log.i("Plamemo", "screen page fail " + name + ": " + e)
            0
        }
    }

    private fun drawScreen() {
        val st = screenStateName ?: return
        // ① EXTRA 内部的四个面板：一个包 = 一个面板 = 一个底板对象（见 EXTRA_PANEL_OBJ）。
        //    这里不写任何坐标：底板/格子/装饰都来自 JSON，`source.<page>.icon` 给 w/h/origin。
        val mdoc = motion(screenMotion)
        val extraObj = EXTRA_PANEL_OBJ[screenMotion]
        if (mdoc != null && extraObj != null) {
            // screenSize 全部是 960×544（四个包都写了），所以 k=1、dyOff=0；
            // 仍按 doc 自己的 screenSize 算，换包时不会写死。
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            val names = mdoc.stateNames(extraObj)
            // 过渡：四个包的 `show` 都是 31 帧。`album/show` 的 `list_lay` 关键帧是
            // t=0 (880,-16) → t=15 (880,-16) → t=30 (108,-16)，即「先静止、再用 15 帧滑进来」；
            // `hide` 反过来（108→880）。进入某一页 / 翻页时按时间轴播 `show`，播完切 `normal`
            // （lastTime=1 的静态帧）。**方向**：数据里只有 `show`（从右进）这一条进场曲线；
            // `album/left` / `album/right` 才是真·翻页动画（18 格胶片 + type=7 `clip` 裁剪窗），
            // 本渲染器还没有 clip 层，所以左右翻页都借用 `show`，不自己造反向曲线（见 notes）。
            val trT = extraTransFrame(mdoc.stateLastTime(extraObj, "show"))
            val want = if (trT >= 0f && names.contains("show")) "show" else st
            val stt = if (names.contains(want)) want
                      else if (names.contains("normal")) "normal" else names.firstOrNull() ?: "normal"
            val tNow = if (stt == "show") trT.coerceAtLeast(0f) else 0f
            // 四个离散参数：`select` = 按钮四态（0=off 1=on 2=over 3=out 4=press）、
            // `disable` = 禁用态；`param`/`count`/`title` 是**面板自己的**参数 id
            // （album 的 `counter/digit.count`、memory 的 `memory/title.title`）。
            // MotionDoc 只按**各对象自己的** `parameter` 表取键，多传的键不会被误用。
            // `repeat` = MUSIC 顶部三态（`repeat/repeat` 的 parameter：1=REPEAT ALL 2=REPEAT
            // 3=RANDOM；0 时 cursor 层在 t=0 是终止帧 ⇒ 三态都不选，见 GEOM 的 cursor 帧）。
            val prm = mapOf(
                "select" to 0, "disable" to 0, "repeat" to 1,
                "param" to screenParam, "count" to screenParam, "title" to screenParam
            )
            val parts = mdoc.parts(extraObj, stt, tNow, prm)
            if (parts.isNotEmpty()) {
                if (screenDbg++ < 3) {
                    android.util.Log.i("Plamemo", "drawScreen(extra) " + screenMotion + " obj=" + extraObj +
                            "/" + stt + " t=" + f1(tNow) + " k=" + k + " parts=" + parts.size + " param=" + screenParam)
                }
                if (geomDump && !geomDone) dumpExtraGeom(mdoc, extraObj, stt, prm, k, dyOff)
                // 合成：EXTRA 左侧标签板先画。正式流程（`extraTab` ≥ 0）里**默认开**；
                // 调试路径仍由 `--ei mbase 1` 控制（见 notes「mbase 默认值」）。
                if (screenBase || extraTab >= 0) drawExtraBasePanel()
                // 两个「壳」要由内容层接管，先别画：
                //  · album 的 4 个 `digit`（`counter/digit` 的 count=0 帧，全是 0）→ 改画真实页码；
                //  · music 的 `knob`（`base_slider/slider` 的 slider=0 帧）→ 改画按曲目索引插值的位置。
                val shell = parts.filter { p ->
                    !(screenMotion == "pm_extra_album" && p.label == "digit") &&
                            !(screenMotion == "pm_extra_music" && p.label == "knob")
                }
                drawMotionParts(screenMotion, shell, k, dyOff, 1f)
                drawExtraContent(screenMotion, mdoc, parts, k, dyOff, stt, tNow)
                if (extraCgTex > 0 || extraCgPending != null) drawExtraCg()
                return
            }
        }
        // ② EXTRA 菜单 / 存档页：整屏合成（BG + PANEL 之类）
        if (mdoc != null) {
            val k = 960f / mdoc.w
            val dyOff = (544f - mdoc.h * k) / 2f
            val prm = mapOf("select" to 0, "disable" to 0)
            // EXTRA 面板的四个标签是**独立对象**（bt_album / bt_music / bt_movie / bt_diary），
            // 而 `BG/normal` 本身没有 parameterize，所以选中态只能按对象传 select：
            //   0=off（灰）、1=on（粉）、2=over。录屏里选中项是粉字 + 实心圆点 + 粉色横线。
            val selFor: Map<String, Int> = if (screenMotion == "pm_extra_panel") {
                listOf("bt_album", "bt_music", "bt_movie", "bt_diary")
                    .mapIndexed { i, n -> n to (if (i == extraSel) extraSelState else 0) }.toMap()
            } else emptyMap()
            val parts = ArrayList<MotionDoc.Part>()
            val picks = ArrayList<String>()
            val pickState = HashMap<String, String>()
            if (mdoc.hasObject("BG")) picks.add("BG")
            // 面板对象只挑**一个**：pm_saveload 的 SAVE / LOAD / QUICKLOAD 是同一块屏幕的
            // 三个变体，位置完全重合；都画的话后一趟的整页底板会把前一趟的 caption 盖掉
            // （实测 caption 一直不可见）。按 mstate 挑对应的那个，取不到再退回 SAVE。
            for (cand in listOf(st.uppercase(), "SAVE", "PANEL")) {
                if (mdoc.hasObject(cand)) { picks.add(cand); break }
            }
            for (o in picks) {
                val stt = if (mdoc.stateNames(o).contains("normal")) "normal" else mdoc.stateNames(o).firstOrNull() ?: "normal"
                pickState[o] = stt
                parts.addAll(mdoc.parts(o, stt, 0f, prm, selFor))
            }
            if (parts.isNotEmpty()) {
                if (screenDbg++ < 3) android.util.Log.i("Plamemo", "drawScreen(motion) " + screenMotion + "/" + st + " objs=" + picks + " parts=" + parts.size)
                drawMotionParts(screenMotion, parts, k, dyOff, 1f)
                // 6 个槽的缩略图叠在底板之后；矩形由数据算出（见 drawSaveSlots）
                if (screenMotion == "pm_saveload") {
                    val so = picks.lastOrNull { it == "SAVE" || it == "LOAD" || it == "QUICKLOAD" }
                    if (so != null) drawSaveSlots(mdoc, so, pickState[so] ?: "normal", selFor, k, dyOff)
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
    private fun dumpExtraGeom(mdoc: MotionDoc, obj: String, state: String, prm: Map<String, Int>,
                              k: Float, dyOff: Float) {
        geomDone = true
        val parts = mdoc.parts(obj, state, 0f, prm)
        android.util.Log.i("Plamemo", "GEOMHEAD " + screenMotion + "/" + obj + "/" + state +
                " n=" + parts.size + " k=" + k + " dyOff=" + dyOff +
                " canvas=" + mdoc.w + "x" + mdoc.h)
        for ((i, p) in parts.withIndex()) {
            val ic = mdoc.icon(p.tex, p.icon)
            if (ic == null) {
                android.util.Log.i("Plamemo", "GEOM $i ${p.label} ${p.tex}/${p.icon} <no icon>")
                continue
            }
            val x = (p.cx - ic.ox * p.sx) * k
            val y = (p.cy - ic.oy * p.sy) * k + dyOff
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            android.util.Log.i("Plamemo", "GEOM $i ${p.label} ${p.tex}/${p.icon} " +
                    "x=${f1(x)} y=${f1(y)} w=${f1(w)} h=${f1(h)} " +
                    "c=${f1(p.cx)} ${f1(p.cy)} zx=${p.sx} zy=${p.sy} opa=${f1(p.opa)} bm=${p.bm}")
        }
        for (b in mdoc.areaBoxes(obj, state, 0f, prm)) {
            android.util.Log.i("Plamemo", "GEOMAREA ${b.label} ${b.area} x=${f1(b.x * k)} " +
                    "y=${f1(b.y * k + dyOff)} w=${f1(b.w * k)} h=${f1(b.h * k)} opa=${f1(b.opa)}")
        }
    }

    /** 日志里统一 1 位小数（Locale.US，避免某些机型打出逗号小数点） */
    private fun f1(v: Float): String = String.format(java.util.Locale.US, "%.1f", v)

    // ================= EXTRA 面板的「内容层」：把空壳填成能用（里程碑 2）=================
    /**
     * 四个包的数据模型是同一套，全部从 JSON 读出来 —— 这一节**没有一个格子坐标、没有一个条目名**：
     *
     *   · 一屏 = `*_lay` 容器里挂 N 个 type=3 实例层 `bt_NN`（`src`=内容对象、`icon`=状态名）；
     *   · 每个实例层内部 = 底板 + 一个**带离散参数的子状态**，子状态里每个条目是一帧：
     *       album  → `thumbnail/on_parts`   param `no`      0..89（0=占位 `album_movie_bank`）
     *       movie  → `thumbnail/on_parts`   param `no`      0..8 （0=占位 `tex#001/0001`）
     *       music  → `bt_panel/on_parts`    param `no`      0..52（0=无内容，1..52=52 首曲名图）
     *       memory → `bt_memory/oncomment`  param `comment` 0..81（0=无内容，1..81=81 条回想标题图）
     *   · 槽位矩形 = `MotionDoc.areaBoxes()` 里 label=`bt_NN`、area=`area` 的 type=1 层
     *     （`thumbnail/disable` 与 `bt_panel/bt` 都写了 `area` 面积层）；
     *   · 页码 = `album/normal` 里 `counter_lay` 的 4 个 `digit` 部件（`counter/digit` 的 param
     *     `count` 0..9 就是 `pagenum_0..9` 十个字形）加中间的 `slash`（`pagenum_par`）。
     *
     * 一次 `parts()` 只能给一组参数，所以「9 格各显示不同 CG」必须**按格分别问数据**：
     * 每个槽单独调 [slotPart] 取该条目的部件，再按 [drawSlotPart] 画到槽心。
     */
    private class SlotBox(val label: String, val cx: Float, val cy: Float, val w: Float, val h: Float)

    /** 槽位表：`areaBoxes` 里 `bt_NN` 那些面积层，按 NN 数字排序（编号是数据自己的） */
    private fun slotBoxes(doc: MotionDoc, obj: String, state: String,
                          prm: Map<String, Int>, t: Float = 0f): List<SlotBox> =
        doc.areaBoxes(obj, state, t, prm)
            .filter { it.label.startsWith("bt_") }
            .sortedBy { it.label.removePrefix("bt_").toIntOrNull() ?: 999 }
            .map { SlotBox(it.label, it.x + it.w / 2f, it.y + it.h / 2f, it.w, it.h) }

    /** 子状态在参数取 v 时的第一个部件；该取值没有内容时返回 null（music 的 no=0 就是这样） */
    private fun slotPart(doc: MotionDoc, obj: String, state: String, key: String, v: Int):
            MotionDoc.Part? = doc.parts(obj, state, 0f, mapOf(key to v)).firstOrNull()

    /**
     * 条目数：把参数从 1 往上逐个问数据，直到取到的部件**连续两次**与上一个不同值相同。
     * 依据：MotionDoc 把越界的离散参数钳到 `rangeEnd`（`coerceIn(0f, div)`），所以一旦越过条目
     * 上限，取到的部件恒定 —— 不需要把 89/52/8/81 这些数字写进代码。
     */
    private val slotCountCache = HashMap<String, Int>()
    private fun slotCount(doc: MotionDoc, obj: String, state: String, key: String,
                          cap: Int = 400): Int {
        val ck = "$obj/$state/$key"
        slotCountCache[ck]?.let { return it }
        var prev: String? = null
        var last = 0
        var same = 0
        for (v in 1..cap) {
            val p = slotPart(doc, obj, state, key, v) ?: break
            val cur = p.tex + "/" + p.icon
            if (cur == prev) { if (++same >= 2) break } else { same = 0; last = v }
            prev = cur
        }
        slotCountCache[ck] = last
        android.util.Log.i("Plamemo", "slotCount " + ck + " = " + last)
        return last
    }

    /** 把一个图集 icon 按「它自己的 w/h + origin」画到舞台 (cx,cy) 为中心 */
    private fun drawSlotPart(pkg: String, doc: MotionDoc, p: MotionDoc.Part,
                             cx: Float, cy: Float, k: Float, dyOff: Float, alpha: Float) {
        val ic = doc.icon(p.tex, p.icon) ?: return
        val pg = motionPage(pkg, p.tex); if (pg == 0) return
        val (pw, ph) = motionPageSize[pkg + "/" + p.tex] ?: (1024 to 1024)
        resetRot(); setBlend(blendFor(p))
        drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
            (cx - ic.ox * p.sx) * k, (cy - ic.oy * p.sy) * k + dyOff,
            ic.w * p.sx * k, ic.h * p.sy * k, 1f, 1f, 1f, p.opa * alpha)
        setBlend(0)
    }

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
    private fun drawExtraBasePanel() {
        val base = motion("pm_extra_panel") ?: return
        val bk = 960f / base.w
        val bd = (544f - base.h * bk) / 2f
        val tab = extraTabOf(screenMotion)
        // 选中的那行点亮（select=1=on），其余=off；每个 bt_* 是独立对象，按对象名传 select。
        val selFor = listOf("bt_album", "bt_music", "bt_movie", "bt_diary")
            .mapIndexed { i, n -> n to (if (i == tab) 1 else 0) }.toMap()
        val prm = mapOf("select" to 0, "disable" to 0)
        val parts = ArrayList<MotionDoc.Part>()
        for (o in listOf("BG", "PANEL")) {
            if (!base.hasObject(o)) continue
            val stt = if (base.stateNames(o).contains("normal")) "normal"
                      else base.stateNames(o).firstOrNull() ?: "normal"
            parts.addAll(base.parts(o, stt, 0f, prm, selFor))
        }
        if (parts.isNotEmpty()) {
            if (slotDbg % 60 == 0) {
                android.util.Log.i("Plamemo", "extraBase pm_extra_panel tab=" + tab + " parts=" + parts.size)
            }
            drawMotionParts("pm_extra_panel", parts, bk, bd, 1f)
        }
    }

    /**
     * 面板内容层（在底板之后画）。
     * 返回 true = 这一屏的内容槽由这里接管（页码/缩略图/曲名/回想），否则什么都不做。
     */
    private fun drawExtraContent(pkg: String, doc: MotionDoc, parts: List<MotionDoc.Part>,
                                 k: Float, dyOff: Float, state: String, t: Float) {
        slotDbg++
        val prm = mapOf("select" to 0, "disable" to 0)
        when (pkg) {
            // ── ALBUM：2 位当前页 / 2 位总页数 + 9 格 CG 缩略图 ──
            "pm_extra_album" -> {
                val boxes = slotBoxes(doc, "album", state, prm, t)
                // 内容顺序/页数以配置包 `cgmode` 为准（89 组）；面板自己的 `no` 只给缩略图。
                val groups = configGroups("cgmode")
                val n = if (groups.isNotEmpty()) groups.size else slotCount(doc, "thumbnail", "on_parts", "no")
                val per = if (boxes.isEmpty()) 0 else boxes.size
                val pages = if (per > 0) (n + per - 1) / per else 1
                val page = screenParam.coerceIn(0, maxOf(0, pages - 1))
                var drawn = 0
                val picked = ArrayList<String>(boxes.size)
                for ((i, b) in boxes.withIndex()) {
                    val gi = page * per + i                 // 组下标（0 基）；面板里 no = gi+1
                    if (gi >= n) continue
                    val p = slotPart(doc, "thumbnail", "on_parts", "no", gi + 1) ?: continue
                    // 解锁判定：组内**任一**变体已读就算解锁（`readedFiles` 是小写名）
                    val g = if (groups.isNotEmpty()) groups[gi] else listOf(p.icon)
                    picked.add("no=" + (gi + 1) + ":" + p.tex + "/" + p.icon)
                    if (g.none { Flow.readed.contains(it.lowercase()) }) continue   // 未解锁 ⇒ 保留占位
                    drawSlotPart(pkg, doc, p, b.cx, b.cy, k, dyOff, 1f)
                    drawn++
                }
                drawAlbumDigits(pkg, doc, parts, page + 1, pages, k, dyOff)
                if (slotDbg % 60 == 0) {
                    android.util.Log.i("Plamemo", "album page=" + (page + 1) + "/" + pages +
                            " cgmodeGroups=" + groups.size + " panelSlots=" + slotCount(doc, "thumbnail", "on_parts", "no") +
                            " cells=" + per + " drawn=" + drawn +
                            " boxes=" + boxes.joinToString(",") { it.label + "@" + f1(it.cx) + "," + f1(it.cy) } +
                            " picked=" + picked.joinToString(","))
                }
            }
            // ── MUSIC：5 行曲名（顺序 = 配置包 musicmode 的 52 首）+ 右侧滑块位置 ──
            "pm_extra_music" -> {
                val rows = slotBoxes(doc, "music", state, prm, t)
                val names = configList("musicmode")
                val n = if (names.isNotEmpty()) names.size
                        else slotCount(doc, "bt_panel", "on_parts", "no")
                val off = screenParam.coerceIn(0, maxOf(0, n - rows.size))
                var drawn = 0
                val shown = ArrayList<String>()
                for ((i, b) in rows.withIndex()) {
                    val slot = off + i + 1
                    if (slot > n) continue
                    val p = slotPart(doc, "bt_panel", "on_parts", "no", slot) ?: continue
                    drawSlotPart(pkg, doc, p, b.cx, b.cy, k, dyOff, 1f)
                    drawn++
                    if (names.size >= slot) shown.add(names[slot - 1])
                }
                drawMusicSlider(pkg, doc, parts, off, n, k, dyOff)
                if (slotDbg % 60 == 0) {
                    android.util.Log.i("Plamemo", "music rows=" + rows.size + " items=" + n +
                            " panelSlots=" + slotCount(doc, "bt_panel", "on_parts", "no") +
                            " first=" + (off + 1) + " drawn=" + drawn +
                            " names=" + shown.joinToString(","))
                }
            }
            // ── MOVIE：8 部影片填 9 格（3×3，顺序 = 配置包 moviemode）+ `waku_b` 聚焦框 ──
            "pm_extra_movie" -> {
                val boxes = slotBoxes(doc, "movie", state, prm, t)
                val names = configList("moviemode")
                val n = if (names.isNotEmpty()) names.size
                        else slotCount(doc, "thumbnail", "on_parts", "no")
                var drawn = 0
                for ((i, b) in boxes.withIndex()) {
                    val slot = i + 1
                    if (slot > n) continue
                    val p = slotPart(doc, "thumbnail", "on_parts", "no", slot) ?: continue
                    drawSlotPart(pkg, doc, p, b.cx, b.cy, k, dyOff, 1f)
                    drawn++
                }
                // 聚焦框：`thumbnail/on` 里 label=`waku_b` 的部件（album#000 的 234×128 `album_movie_active`）
                val focus = screenParam.coerceIn(0, maxOf(0, boxes.size - 1))
                val waku = doc.parts("thumbnail", "on", 0f).firstOrNull { it.label == "waku_b" }
                if (waku != null && boxes.isNotEmpty()) {
                    val b = boxes[focus]
                    drawSlotPart(pkg, doc, waku, b.cx, b.cy, k, dyOff, 1f)
                }
                if (slotDbg % 60 == 0) {
                    android.util.Log.i("Plamemo", "movie cells=" + boxes.size + " items=" + n +
                            " panelSlots=" + slotCount(doc, "thumbnail", "on_parts", "no") +
                            " focus=" + focus + " drawn=" + drawn +
                            " names=" + names.joinToString(","))
                }
            }
            // ── MEMORY：21 格（7×3）回想（81 条 = 配置包 replaymode，滚动偏移由 mparam 给）──
            "pm_extra_memory" -> {
                val boxes = slotBoxes(doc, "memory", state, prm, t)
                val entries = configGroups("replaymode")
                val n = if (entries.isNotEmpty()) entries.size
                        else slotCount(doc, "bt_memory", "oncomment", "comment")
                val off = screenParam.coerceIn(0, maxOf(0, n - boxes.size))
                var drawn = 0
                val shown = ArrayList<String>()
                for ((i, b) in boxes.withIndex()) {
                    val slot = off + i + 1
                    if (slot > n) continue
                    val p = slotPart(doc, "bt_memory", "oncomment", "comment", slot) ?: continue
                    drawSlotPart(pkg, doc, p, b.cx, b.cy, k, dyOff, 1f)
                    drawn++
                    if (entries.size >= slot) shown.add(entries[slot - 1].firstOrNull() ?: "")
                }
                if (slotDbg % 60 == 0) {
                    android.util.Log.i("Plamemo", "memory cells=" + boxes.size + " entries=" + n +
                            " panelSlots=" + slotCount(doc, "bt_memory", "oncomment", "comment") +
                            " first=" + (off + 1) + " drawn=" + drawn + " scenes=" + shown.joinToString(","))
                }
            }
        }
    }

    /**
     * ALBUM 页码。四个 `digit` 部件是数据给的落点（`cur_x0/cur_0x`、`max_x0/max_0x`），
     * 中间那个 `slash` 是 `pagenum_par` —— 用它把两位「当前页」和两位「总页数」分开：
     * slash 左边的位数 = 当前页位数，右边 = 总页数位数（数据里都是 2 位）。
     * 每位字形同样问数据：`counter/digit` 传 `count`=0..9 取到的那一帧就是该数字的图。
     */
    private fun drawAlbumDigits(pkg: String, doc: MotionDoc, parts: List<MotionDoc.Part>,
                                cur: Int, max: Int, k: Float, dyOff: Float) {
        val digits = parts.filter { it.label == "digit" }.sortedBy { it.cx }
        val slash = parts.firstOrNull { it.label == "slash" } ?: return
        if (digits.isEmpty()) return
        val curSlots = digits.filter { it.cx < slash.cx }
        val maxSlots = digits.filter { it.cx >= slash.cx }
        val cs = cur.coerceIn(0, 99).toString().padStart(curSlots.size, '0')
        val ms = max.coerceIn(0, 99).toString().padStart(maxSlots.size, '0')
        for ((i, d) in curSlots.withIndex()) putDigit(pkg, doc, d, cs.getOrNull(i), k, dyOff)
        for ((i, d) in maxSlots.withIndex()) putDigit(pkg, doc, d, ms.getOrNull(i), k, dyOff)
        if (slotDbg % 60 == 0) {
            android.util.Log.i("Plamemo", "albumDigits \"$cs/$ms\" cur@" +
                    curSlots.joinToString(",") { f1(it.cx) } + " max@" +
                    maxSlots.joinToString(",") { f1(it.cx) } + " digit@" + f1(slash.cx))
        }
    }

    private fun putDigit(pkg: String, doc: MotionDoc, slot: MotionDoc.Part, ch: Char?,
                         k: Float, dyOff: Float) {
        if (ch == null || !ch.isDigit()) return
        val p = slotPart(doc, "counter", "digit", "count", ch - '0') ?: return
        drawSlotPart(pkg, doc, p, slot.cx, slot.cy, k, dyOff, slot.opa)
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
            android.util.Log.i("Plamemo", "config " + name + ".json " + s.length + " chars")
        } else {
            android.util.Log.i("Plamemo", "config " + name + ".json <missing>")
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
     * MUSIC 右侧滑块。数据只给了两端：`base_slider/slider` 的 param `slider` 有 0/1 两帧，
     * knob（`tex#000/0024`）的 coord y 分别是 −170 / +170。所以：
     *   · 两端位置**来自数据**（把 slider 传 0/1 取到的部件 cy 之差）；
     *   · 中间位置按「当前曲目下标 / 曲目总数」线性插值 —— 这条插值规则数据里没有，代码里注明。
     */
    private fun drawMusicSlider(pkg: String, doc: MotionDoc, parts: List<MotionDoc.Part>,
                                off: Int, n: Int, k: Float, dyOff: Float) {
        val knob = parts.firstOrNull { it.label == "knob" } ?: return
        val p0 = slotPart(doc, "base_slider", "slider", "slider", 0) ?: return
        val p1 = slotPart(doc, "base_slider", "slider", "slider", 1) ?: return
        val f = if (n > 1) (off.toFloat() / (n - 1)).coerceIn(0f, 1f) else 0f
        val cy = knob.cy + (p1.cy - p0.cy) * f
        drawSlotPart(pkg, doc, knob, knob.cx, cy, k, dyOff, 1f)
        if (slotDbg % 60 == 0) {
            android.util.Log.i("Plamemo", "musicSlider f=" + f + " knob@" + f1(knob.cx) + "," + f1(cy) +
                    " ends=" + f1(p0.cy) + ".." + f1(p1.cy))
        }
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
    // 数据里确实没有的东西（ALBUM 的 L / R 按钮）在 [extraPagerRects] 的注释里写明。
    // ============================================================================

    /** 左侧四行的名字（只用于派发，不参与几何） */
    private val EXTRA_TAB_NAMES = arrayOf("album", "music", "movie", "diary")

    /** 左侧四行 ↔ 页面板包名（第 4 行 DIARY 的面板是 `pm_extra_memory`，与 milestone 2 一致） */
    private val EXTRA_TAB_PKG = arrayOf(
        "pm_extra_album", "pm_extra_music", "pm_extra_movie", "pm_extra_memory"
    )

    /** -1 = 只在 EXTRA 菜单（左侧标签板）；0..3 = 已进入某一页（标签板 + 页面板合成） */
    @Volatile private var extraTab = -1

    // 入场 / 翻页过渡（数据里的 `show` 状态，31 帧）
    @Volatile private var transOn = false
    private var transT0 = 0L

    // 全屏看 CG（里程碑 3 只做「打开一张图 + 返回」）
    @Volatile private var extraCgTex = 0
    private var extraCgW = 1
    private var extraCgH = 1
    private var extraCgPending: android.graphics.Bitmap? = null
    @Volatile private var extraCgClear = false
    @Volatile private var extraCgName: String? = null

    fun extraCgName(): String? = extraCgName

    /** 当前页下标（-1 = EXTRA 菜单；0..3 = album/music/movie/diary） */
    fun extraTabIndex(): Int = extraTab

    /** 是否处在 EXTRA（菜单或某一页）；MainActivity 用它决定点击派发/返回键 */
    fun extraIsOpen(): Boolean = screenStateName != null &&
            (extraTab >= 0 || screenMotion == "pm_extra_panel")

    private fun transStart() {
        transT0 = android.os.SystemClock.uptimeMillis()
        transOn = true
    }

    /**
     * 过渡时钟（帧）。返回 -1 = 不在过渡中。
     * `span` 是**数据里的** `lastTime`（四个包的 `show` 都是 31 帧 @60fps = 0.52 s），
     * 这里不写死帧数；渲染器只负责把「已过多少帧」喂给 `parts()`，位移曲线仍由 JSON 的关键帧决定。
     */
    private fun extraTransFrame(span: Float): Float {
        if (!transOn) return -1f
        val len = if (span > 0f) span else 1f
        val f = (android.os.SystemClock.uptimeMillis() - transT0) / 1000f * 60f
        if (f >= len) { transOn = false; return -1f }
        return f
    }

    /** 进 EXTRA 菜单：只画左侧标签板（`pm_extra_panel` 的 BG + PANEL），不画页面板 */
    fun extraEnterMenu() {
        extraTab = -1
        screenParam = 0
        extraSel = 0
        extraSelState = 1
        screenBase = false
        transOn = false
        extraCgClear = true
        setScreen("pm_extra_panel", "normal")
        // 把算出来的行矩形打进日志：报告里的命中表直接抄这里，不是手写坐标
        android.util.Log.i("Plamemo", "extra: menu (pm_extra_panel/normal) rows=" +
                extraTabRowRects().joinToString(" | ") { r -> rectStr(r) })
    }

    private fun rectStr(r: FloatArray): String =
            "[" + f1(r[0]) + "," + f1(r[1]) + " " + f1(r[2]) + "x" + f1(r[3]) + "]"

    /** 点左侧第 i 行 → 切到该页；`mbase` = 左侧标签板自动合成（正式流程默认开） */
    fun extraOpenTab(i: Int) {
        if (i < 0 || i >= EXTRA_TAB_PKG.size) return
        extraTab = i
        screenParam = 0
        screenBase = true
        extraCgClear = true
        setScreen(EXTRA_TAB_PKG[i], "normal")
        transStart()
        android.util.Log.i("Plamemo", "extra: open tab=" + i + " (" + EXTRA_TAB_NAMES[i] + ") → " +
                EXTRA_TAB_PKG[i] + " show@31f cells=" +
                extraCellRects().joinToString(" | ") { r -> rectStr(r) } +
                (if (i == 0) " pager=" + extraPagerRects()?.let { (a, b) ->
                    "prev" + rectStr(a) + " next" + rectStr(b)
                } else ""))
    }

    /** 翻页 / 列表滚动（d = -1 上一页、+1 下一页）；条目数以 config 包为准 */
    fun extraPageBy(d: Int) {
        if (extraTab < 0) return
        val per = maxOf(1, extraCellRects().size)
        when (extraTab) {
            0 -> {
                val n = configGroups("cgmode").size
                val pages = maxOf(1, (n + per - 1) / per)
                screenParam = (screenParam + d).coerceIn(0, pages - 1)
            }
            1 -> {
                val n = configList("musicmode").size
                screenParam = (screenParam + d).coerceIn(0, maxOf(0, n - per))
            }
            3 -> {
                val n = configGroups("replaymode").size
                screenParam = (screenParam + d).coerceIn(0, maxOf(0, n - per))
            }
            else -> return
        }
        transStart()
        android.util.Log.i("Plamemo", "extra: page " + screenParam + " (tab=" + extraTab + " d=" + d + ")")
    }

    /**
     * 返回键的处理，返回：
     *   "cg"   看完 CG → 回到页面板（真消费掉了）
     *   "menu" 页面板 → EXTRA 菜单（`pm_extra_panel` 单独）
     *   "exit" EXTRA 菜单 → 交给 MainActivity 回标题菜单
     *   null   不在 EXTRA 里
     */
    fun extraBack(): String? {
        if (!extraIsOpen()) return null
        if (extraCgTex > 0 || extraCgPending != null) { extraCgClear = true; extraCgName = null; return "cg" }
        if (extraTab >= 0) { extraEnterMenu(); return "menu" }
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
        val prm = mapOf("select" to 0, "disable" to 0)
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

    /** 当前页面板的格子命中矩形（`areaBoxes` 的 `bt_NN` 面积层，舞台坐标） */
    private fun extraCellRects(): List<FloatArray> {
        val pkg = screenMotion
        val doc = motion(pkg) ?: return emptyList()
        val obj = EXTRA_PANEL_OBJ[pkg] ?: return emptyList()
        val k = 960f / doc.w
        val dy = (544f - doc.h * k) / 2f
        val prm = mapOf("select" to 0, "disable" to 0)
        return slotBoxes(doc, obj, "normal", prm).map {
            floatArrayOf((it.cx - it.w / 2f) * k, (it.cy - it.h / 2f) * k + dy, it.w * k, it.h * k)
        }
    }

    /**
     * ALBUM 的「上一页 / 下一页」两个命中区。**数据里没有 L / R 按钮**：
     *   · `pm_extra_album` 的全部对象只有 album / counter / thumbnail，全部层 label 里没有 L、R，
     *     也没有对应的 `area` 面积层（`areaBoxes("album","normal")` 只回 9 个 `bt_00..08` 格子）；
     *   · 画面上那个「L ◀ 01/10 ▶ R」胶囊是烘焙进 `album#001` 的 `album_win` 位图里的**像素**
     *     （745×471 的整窗，见 `assets/motion/pm_extra_album/album#001-texture.png`）。
     * 所以这里退一步，用**页码条自己的数据矩形**当命中区：`counter_lay` 下 4 个 `digit` +
     * 中间 `slash` 的绘制矩形求并集（实测 x=310..386、y=38..54），再按 `slash` 的中心切成
     * 左半 = 上一页、右半 = 下一页。这不是"猜一个框"，是把数据里唯一的页码几何拿来用；
     * 代价是胶囊里的 ◀ / ▶ 字形本身（约 x=300..310 / 390..400）落在框外，notes 里如实记了。
     */
    private fun extraPagerRects(): Pair<FloatArray, FloatArray>? {
        val doc = motion("pm_extra_album") ?: return null
        val k = 960f / doc.w
        val dy = (544f - doc.h * k) / 2f
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        var slashX = Float.NaN
        var n = 0
        for (p in doc.parts("album", "normal", 0f, mapOf("select" to 0, "disable" to 0))) {
            if (p.label != "digit" && p.label != "slash") continue
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val px = p.cx - ic.ox * p.sx
            val py = p.cy - ic.oy * p.sy
            if (p.label == "slash") slashX = p.cx
            x0 = minOf(x0, px); y0 = minOf(y0, py)
            x1 = maxOf(x1, px + ic.w * p.sx); y1 = maxOf(y1, py + ic.h * p.sy)
            n++
        }
        if (n == 0 || slashX.isNaN()) return null
        return Pair(
            floatArrayOf(x0 * k, y0 * k + dy, (slashX - x0) * k, (y1 - y0) * k),
            floatArrayOf(slashX * k, y0 * k + dy, (x1 - slashX) * k, (y1 - y0) * k)
        )
    }

    /**
     * EXTRA 的点击派发（全部走上面的数据矩形）。返回值：
     *   "cg"       正在看 CG → 点一下返回
     *   "tab:N"    左侧第 N 行（0=album 1=music 2=movie 3=diary）
     *   "prev" / "next"  ALBUM 翻页
     *   "cell:N"   页面内第 N 格（顺序 = `bt_NN` 编号，与内容清单同一套）
     *   null       没命中
     */
    fun extraHit(x: Float, y: Float): String? {
        if (!extraIsOpen()) return null
        if (extraCgTex > 0 || extraCgPending != null) return "cg"
        // ① 左侧四行**两种状态下都要能点**：页面板是和标签板合成一帧画出来的
        //    （`mbase` 默认开），所以进了页面之后左列仍然在画面上、仍然是切页入口。
        val rows = extraTabRowRects()
        for (i in rows.indices) {
            val r = rows[i]
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return "tab:$i"
        }
        if (extraTab < 0) return null
        // ② 页面内的翻页（只有 ALBUM 有页码条）
        if (extraTab == 0) {
            extraPagerRects()?.let { (a, b) ->
                if (x >= a[0] && x <= a[0] + a[2] && y >= a[1] && y <= a[1] + a[3]) return "prev"
                if (x >= b[0] && x <= b[0] + b[2] && y >= b[1] && y <= b[1] + b[3]) return "next"
            }
        }
        // ③ 格子
        val cells = extraCellRects()
        for (i in cells.indices) {
            val r = cells[i]
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) return "cell:$i"
        }
        return null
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
        val per = maxOf(1, extraCellRects().size)
        return when (tab) {
            0 -> {
                val grp = configGroups("cgmode").getOrNull(screenParam * per + i) ?: return null
                grp.firstOrNull { Flow.readed.contains(it.lowercase()) }
            }
            1 -> configList("musicmode").getOrNull(screenParam + i)
            2 -> configList("moviemode").getOrNull(i)
            3 -> configGroups("replaymode").getOrNull(screenParam + i)?.firstOrNull()
            else -> null
        }
    }

    // ---------------- 全屏看一张 CG（只做「打开 + 返回」）----------------

    /** MainActivity 解好位图后交给 GL 线程上传（null = 关闭） */
    fun setExtraCg(name: String?, bmp: android.graphics.Bitmap?) {
        extraCgName = name
        extraCgPending = bmp
        if (bmp == null) extraCgClear = true
    }

    /** 只在 GL 线程调用（由 [drawScreen] 在页面板之后调） */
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
            android.util.Log.i("Plamemo", "extraCg upload " + extraCgName + " " + extraCgW + "x" + extraCgH)
        }
        if (extraCgTex <= 0) return
        // CG 图本来就是 960×544（实测 pm_ev001a / pm_ev068af 都是），所以按 960×544 全屏铺；
        // 万一遇到别的尺寸就等比缩到框内 —— 只有这一步是几何换算，没有可用数据。
        val s = minOf(960f / extraCgW, 544f / extraCgH)
        val w = extraCgW * s
        val h = extraCgH * s
        resetRot(); setBlend(0)
        drawQuad(extraCgTex, extraCgW.toFloat(), extraCgH.toFloat(), 0f, 0f,
            extraCgW.toFloat(), extraCgH.toFloat(),
            (960f - w) / 2f, (544f - h) / 2f, w, h, 1f, 1f, 1f, 1f)
        setBlend(0)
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
            android.util.Log.i("Plamemo", "title page fail " + name + ": " + e)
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
    /** 调试用：跳过 label 以该前缀开头的部件（隔离某一层做 A/B） */
    @Volatile private var motionSkip: String? = null
    fun setMotionSkip(s: String?) { motionSkip = s }
    /** 调试用：把标题屏的 motion 时钟钉在某一帧（逐帧对位用，`--ei tfreeze N`） */
    @Volatile private var titleFreeze = -1f
    fun setTitleFreeze(f: Float) { titleFreeze = f }
    @Volatile private var opa0On = false
    /** EXTRA 面板当前选中项（0..3 = album/music/movie/diary）与它的 select 值（1=on / 2=over） */
    @Volatile private var extraSel = 1
    @Volatile private var extraSelState = 1
    fun setOpa0(b: Boolean) { opa0On = b }
    @Volatile private var motionOnly: String? = null
    fun setMotionOnly(s: String?) { motionOnly = s }

    // 每个包（pm_title / pm_dialog / pm_extra_panel …）一份 MotionDoc；贴图按「包/页」缓存
    private val motionDocs = HashMap<String, MotionDoc?>()
    private val motionPageTex = HashMap<String, Int>()
    private val motionPageSize = HashMap<String, Pair<Int, Int>>()

    private fun motion(pkg: String = "pm_title"): MotionDoc? {
        if (motionDocs.containsKey(pkg)) return motionDocs[pkg]
        val d = try {
            val s = assets.open("motion/" + pkg + ".json").bufferedReader().use { it.readText() }
            MotionDoc(s).also {
                android.util.Log.i("Plamemo", "motion " + pkg + ": " + it.w + "x" + it.h + " / " + it.pages().size + " 页 / easing " + it.easingCount() + " 条")
            }
        } catch (e: Throwable) {
            android.util.Log.i("Plamemo", "motion load fail " + pkg + ": " + e); null
        }
        motionDocs[pkg] = d
        return d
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
            val bmp = assets.open("motion/" + pkg + "/" + name + "-texture.png")
                .use { BitmapFactory.decodeStream(it, null, opt) } ?: return 0
            motionPageSize[key] = bmp.width to bmp.height
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            motionPageTex[key] = id[0]
            id[0]
        } catch (e: Throwable) {
            android.util.Log.i("Plamemo", "motion page fail " + key + ": " + e); 0
        }
    }

    /**
     * 把一个 doc 的部件按 k 缩放、垂直居中放进 960×544 舞台后绘制。
     * 原版各面板的 canvas 不一样（pm_title 960×544、pm_dialog/pm_extra_* 1280×720），
     * 以前是每个面板各写一套 0.75 硬编码；现在统一由 doc 的 screenSize 换算。
     */
    private fun drawMotionParts(pkg: String, parts: List<MotionDoc.Part>, k: Float, dyOff: Float,
                                alpha: Float, dy: Float = 0f) {
        if (alpha <= 0.004f) return
        val doc = motion(pkg) ?: return
        if (mpDbg++ < 24) {
            android.util.Log.i("Plamemo", "drawMotionParts " + pkg + " n=" + parts.size + " k=" + k + " dy=" + dyOff + " a=" + alpha)
            for (i in 0 until minOf(3, parts.size)) {
                val q = parts[i]
                android.util.Log.i("Plamemo", "   part " + q.label + " " + q.tex + "/" + q.icon +
                        " @" + q.cx.toInt() + "," + q.cy.toInt() + " " + q.sx + "x" + q.sy + " opa=" + q.opa)
            }
        }
        for (p in parts) {
            val opa = p.opa * alpha
            if (opa <= 0.004f) continue
            motionOnly?.let { if (!p.label.startsWith(it)) continue }
            motionSkip?.let { if (p.label.startsWith(it)) continue }
            val ic = doc.icon(p.tex, p.icon) ?: continue
            val pg = motionPage(pkg, p.tex); if (pg == 0) continue
            val (pw, ph) = motionPageSize[pkg + "/" + p.tex] ?: (1024 to 1024)
            val w = ic.w * p.sx * k
            val h = ic.h * p.sy * k
            val x = (p.cx - ic.ox * p.sx) * k
            val y = (p.cy - ic.oy * p.sy) * k + dyOff + dy
            if (p.angle != 0f) {
                val rad = Math.toRadians(p.angle.toDouble())
                rotSin = Math.sin(rad).toFloat(); rotCos = Math.cos(rad).toFloat()
                rotPx = x + w / 2f; rotPy = y + h / 2f
            } else resetRot()
            setBlend(blendFor(p))
            drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h, x, y, w, h, 1f, 1f, 1f, opa)
        }
        resetRot(); setBlend(0)
    }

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
        var obj = ""; var st = ""
    }
    private val pxList = ArrayList<Px>()
    private var pxTick = 0
    private var pxDbg = 0
    @Volatile private var particlesOn = false
    fun setParticles(b: Boolean) { particlesOn = b }

    private fun updateParticles(doc: MotionDoc, emitters: List<MotionDoc.Part>) {
        val rnd = java.util.Random()
        pxTick++
        for (e in emitters) {
            if (e.pMotions.isEmpty()) continue
            if (pxList.size >= e.pMax) break
            if (pxTick % e.pInterval != 0) continue
            val n = (e.pFmin + rnd.nextFloat() * (e.pFmax - e.pFmin)).toInt().coerceAtLeast(1)
            repeat(n) {
                if (pxList.size >= e.pMax) return@repeat
                val p = Px()
                p.x = e.cx + (rnd.nextFloat() - 0.5f) * e.eW
                p.y = e.cy + (rnd.nextFloat() - 0.5f) * e.eH
                val sp = e.pVmin + rnd.nextFloat() * (e.pVmax - e.pVmin)
                val ang = Math.toRadians((e.angle + (rnd.nextFloat() - 0.5f) * 20f).toDouble())
                p.vx = (Math.cos(ang) * sp).toFloat()
                p.vy = (Math.sin(ang) * sp).toFloat()
                p.sc = e.pZmin + rnd.nextFloat() * (e.pZmax - e.pZmin)
                val m = e.pMotions[rnd.nextInt(e.pMotions.size)]
                p.obj = m.first; p.st = m.second
                // 寿命 = 粒子动作自己的 lastTime（数据）；取不到才退回 48（旧值，作兜底并打日志）
                val lt = doc.stateLastTime(p.obj, p.st)
                p.life = if (lt > 0f) lt else 48f
                p.deleteOutside = e.pDeleteOutside
                pxList.add(p)
            }
        }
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
            android.util.Log.i("Plamemo", "particles n=" + pxList.size + " dropped=" + dropped +
                    " deleteOutside=" + emitters.joinToString(",") { it.pDeleteOutside.toString() } +
                    " life=" + lives.joinToString(";"))
        }
        // 画：把粒子动作在该年龄的部件搬到粒子位置
        for (p in pxList) {
            val sub = doc.parts(p.obj, p.st, p.age)
            for (q in sub) {
                val ic = doc.icon(q.tex, q.icon) ?: continue
                val pg = motionPage("pm_title", q.tex); if (pg == 0) continue
                val (pw, ph) = motionPageSize["pm_title/" + q.tex] ?: (1024 to 1024)
                val w = ic.w * q.sx * p.sc
                val h = ic.h * q.sy * p.sc
                val x = p.x + (q.cx - ic.ox * q.sx) * p.sc
                val y = p.y + (q.cy - ic.oy * q.sy) * p.sc
                resetRot()
                setBlend(17)
                drawQuad(pg, pw.toFloat(), ph.toFloat(), ic.left, ic.top, ic.w, ic.h,
                    x, y, w, h, 1f, 1f, 1f, q.opa * p.sc)
            }
        }
        setBlend(0)
    }
    private fun drawTitleMotion(): Boolean {
        val st = titleState ?: return false
        val doc = motion() ?: return false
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

        val elapsed = if (titleFreeze >= 0f) titleFreeze
                      else (android.os.SystemClock.uptimeMillis() - titleT0) / 1000f * 60f
        // 三个离散参数必须给默认值：
        //  · param   = 菜单项（TITLE_MENU_BASE/normal 的 parameter，0..5，拖动光标）
        //  · select  = 按钮四态（bt_*/select 的 parameter，0..4 → off/on/over/out/press）
        //  · disable = 控件禁用（bt_*/bt 的 parameter，0..1；=1 时切到 opa:0 那一帧）
        // 缺了它们，`bt` 包装层会被时间轴推到 t≥1 的 opa:0 帧 —— アイラ 图章就是这样丢的。
        val params = mapOf("param" to titleParam, "select" to 0, "disable" to 0)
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
                passes.add(Triple("TITLE_BG", "stop", elapsed))
                passes.add(Triple("TITLE_BG", "normal", elapsed))
                fun steady() {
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
        val selectFor = mapOf("bt_ISLA" to (if (titleParam == 5) 2 else 0))
        // 子层的 param 只喂给子层那几趟：normal2 的 `param` 是「光标行」，和主菜单的 0..5 不是一回事
        val subParams = params + ("param" to subSel)
        for ((o, s2, t2) in passes) {
            if (!doc.hasObject(o)) continue
            val pr = if (o == "TITLEMENU" && (s2 == "show2" || s2 == "normal2" || s2 == "hide3")) subParams
                     else if (o == "TITLE_MENU_BASE" && s2 == "normal2") subParams
                     else params
            parts.addAll(doc.parts(o, s2, t2, pr, selectFor))
        }
        if (titleDbg++ < 2) {
            android.util.Log.i("Plamemo", "motion " + st + " parts=" + parts.size + " t=" + elapsed.toInt())
        }
        // 出场/动画期每 20 帧打一行，确认 elapsed 在走、切换点（t=61）有没有崩
        if (st == "menu" && menuDbg++ % 20 == 0) {
            android.util.Log.i("Plamemo", "menu t=" + elapsed.toInt() + "/62 passes=" + passes.size + " parts=" + parts.size)
        }
        drawMotionParts("pm_title", parts, 1f, 0f, 1f, titleDy)
        if (particlesOn) {
            val emitters = parts.filter { it.emitter }
            if (emitters.isNotEmpty()) updateParticles(doc, emitters)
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
    private fun blendFor(p: MotionDoc.Part): Int {
        if (pillAddColor && p.hasColor && !p.bmExplicit) return 17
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
    fun setBm19(b: Boolean) { bm19Multiply = b }
    /**
     * 按部件的 `bm` 设混合。17 = 加法（与录屏/参考截图两次吻合），其余按 alpha；
     * 必须无条件设置：舞台/文字/转场那边也会改混合，缓存跳过会让标题屏继承到错误的方程。
     */
    private fun setBlend(bm: Int) {
        blendCur = bm
        GLES20.glEnable(GLES20.GL_BLEND)
        when (bm) {
            17 -> GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)   // 加法
            19 -> if (bm19Multiply) GLES20.glBlendFunc(GLES20.GL_DST_COLOR, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                  else GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            else -> GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }
    }

    /** 画标题：按 title.json 的部件表逐层贴图；Press START 那一条按 1.2 s 周期脉动 */
    private fun drawTitle() {
        if (drawTitleMotion()) return
        val st = titleState ?: return
        val doc = titleDoc ?: return
        val arr = doc.optJSONObject("states")?.optJSONArray(st) ?: return
        if (titleDbg++ < 3) android.util.Log.i("Plamemo", "drawTitle " + st + " parts=" + arr.length())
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

    private fun texOf(file: String): Int? {
        texCache[file]?.let { return it }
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
        GLES20.glAttachShader(p, vsId); GLES20.glAttachShader(p, fsId); GLES20.glLinkProgram(p)
        return p
    }
}
