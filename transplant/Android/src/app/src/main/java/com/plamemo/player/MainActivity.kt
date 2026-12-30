package com.plamemo.player

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

/** 主线播放器：场景图 / 分支 / 标志 / 语音 / 影片 / 存档。 */
class MainActivity : AppCompatActivity() {
    private lateinit var view: GLSurfaceView
    private lateinit var renderer: StageRenderer
    private lateinit var status: TextView
    private lateinit var choices: LinearLayout
    private lateinit var playerView: PlayerView

    private var exo: ExoPlayer? = null
    private var movieDone = false

    private val cache = HashMap<String, JSONObject>()
    private var sceneKey = ""
    private var scene: JSONObject? = null
    private var lines: JSONArray = JSONArray()
    private var li = 0
    private var waitingChoice = false
    private var pendingLi = -1
    private var pendingScene: String? = null
    /** 冷启动时发现上次在游戏中未正常回标题（cleanTitle=false）：提示"继续上次"，不静默恢复。 */
    private var resumePromptPending = false
    /** 房间内挂起用的伪场景键（sel_skin_XX.ks）；loadScene 看到它直接重进房间。null=不在房间。 */
    private var skinRoomResumeKey: String? = null
    /** WebView 失败后是否已经重建重试过一次；再次失败则体面退出房间（审查项 5）。 */
    private var webRetryDone = false
    /** EX590 M3：日程选择占位列表（正式 UI 接上前的临时入口） */
    private var scheduleFallbackScene: JSONObject? = null
    private var schedTouchX = 0f
    private var schedTouchY = 0f
    private var schedMoved = false
    // 拖动惯性：最近一次 MOVE 的舞台位移 + 墙钟时刻（松手时换算成 px/逻辑帧喂 renderer.scheduleVel）
    private var schedLastDx = 0f
    private var schedLastDy = 0f
    private var schedLastMoveAt = 0L

    // ---- 音频：voice 与 sound 两套「索引 + body」，都是 PSV 的 ATRAC9 包 ----
    private val voiceIdx = HashMap<String, LongArray>()
    private val soundIdx = HashMap<String, LongArray>()
    private var voiceCh: FileChannel? = null
    private var voiceBase = 0L
    private var voiceAfd: android.content.res.AssetFileDescriptor? = null
    private var soundCh: FileChannel? = null
    private var soundBase = 0L
    private var soundAfd: android.content.res.AssetFileDescriptor? = null
    private var curBgm = ""
    // ---- PC 存档（save/0000 + save/0001，见 PcSave.kt / work/save_impl_notes.md）----
    private val saveStore by lazy { PcSave.Store(applicationContext) }
    /** systemdata 里已有的累计游玩秒数（启动时读 0000 的 sysflag.playTime；仅日志/参考，不再当游戏槽位基） */
    private var playBaseSec = 0
    /** EX668 ②a：--ei suitprefetch 0/1 A/B（默认 1：show 期 worker 预读新套；0=旧同步 load） */
    private var suitPrefetchOn = true
    // EX667 ⑤c（PC 5374-5382 / 5515-5518）：槽位 playTime = 槽基准 + 本次会话（读档取存档 playTime；新游戏 0）；game/sysflag 同值
    private var gamePlayBaseSec = 0
    private var playSessionT0 = SystemClock.elapsedRealtime()
    /** EX667 ⑤c（PC 5623-5626 / 5533）：本周目起始场景 key（新游戏首场景；读档取 save.start；不随当前场景变） */
    private var playStartKey = ""
    /** 最近一帧的 178x100 RGB24（自动存档用它当缩略图，避免 onPause 里再抓帧） */
    private var lastThumbRgb: ByteArray? = null
    // EX676：选项首显自动档（PC onFirstSelectShow：show 完 → 存一次；缩略图=场景+选项面板）
    private var optionSavePending = false
    private var optionSaveSeq = 0
    /** EX676：进入场景时的 PC point（startPoint；-1=null=fresh/nexts（正常推进），读档=落点 point）——选项自动存条件 startPoint==null || curPoint>startPoint */
    private var sceneStartPc = -1
    /** EX677 A：事件自动存去重（PC doText flag&8 && !curEvent；场景切换清） */
    private var curEvent = false
    /** EX677 B：当前选项是否允许开 ≡（PC：普通 jump 选项可；okigae/日程/kinship 不可） */
    private var choiceMenuAllowed = false
    /** EX677 B：当前菜单是从选项点打开的（关菜单时按它恢复选项） */
    private var menuFromChoice = false
    /** EX676：读档落点 PC point（loadSlot/loadSlotPage/loadAuto 设；loadScene 进入时消费并清 -1） */
    private var pendingLoadedPoint = -1
    /**
     * EX46-③：标题界面 BGM。脚本 `TITLEBGM = "pm_bgm048"`（override.nut:6444），
     * 由 `playTitleBgm()`（application.nut:592-599）在标题/菜单期间一直放着。
     * ⚠️ 它不写进 [curBgm]（`curBgm` 只记剧本 BGM）—— 进 MUSIC/MOVIE 页要暂停它时
     * 就是靠这个常量补上名字，见 [extraPauseMenuBgm]。
     */
    private val TITLE_BGM = "pm_bgm048"
    /**
     * EX46-④：`pm_extra_movie.json` 的 `movie/show2` 时长 —— 影片结束回面板时黑罩淡出的帧数。
     * 数据：`show2.lastTime = 31`，`base = tex#002/0004` 在 t=0 是 opa 255、t=30 是 0。
     */
    private val MOVIE_RETURN_FADE = 31f
    private var pendingBgm = ""
    /** 场景已读表（来自 PC systemdata 的 rdscene）：key -> [select 位图, 已读文本数] */
    private val sceneReaded = HashMap<String, IntArray>()
    /** `--ei fresh 1`：本次运行按「全新存档」处理（不导入 unlocks.json，见 loadUnlocks） */
    private var freshSave = false
    /** 当前这句是否读过（决定「跳过」要不要停在这里） */
    private var curIsRead = false
    private var curWho = ""
    private var curText = ""
    private var trOverride = 0
    /** 调试：跳过时不看已读状态（长跑回归用 --ei skipall 1） */
    private var skipAll = false
    /** 是否停在开始界面（GL 标题模式） */
    private var titleMode = false
    /** 自动模式：一句显示完后等多久（引擎 autoWait） */
    private var autoWaitMs = 1200L      // EX441：PC 默认 autoSpeed=0.4 ⇒ (1-0.4)*2000 = 1200ms

    // ---- 设置（标题界面「设置」面板改的就是这几个；存在 SharedPreferences("settings")）----
    private var setMsPerChar = 20L
    private var setVolBgm = 0.6f
    private var setVolSe = 0.6f
    private var setVolVoice = 0.6f       // PC config 默认 voiceVolume=0.6；角色音量另乘 voiceMainCharN/voiceSub*
    private var setVolMovie = 0.6f       // PC movieVolume 独立总线，默认 0.6
    /** 角色音量表：voiceMainChar1..9 / voiceSubMChar / voiceSubFChar，默认 2/3（PC config 默认） */
    private val voiceLevels = HashMap<String, Float>().apply {
        for (i in 1..9) put("voiceMainChar$i", 2f / 3f)
        put("voiceSubMChar", 2f / 3f); put("voiceSubFChar", 2f / 3f)
    }
    private val voiceKeyByCode = mapOf(
        "tsu" to "voiceMainChar1", "isl" to "voiceMainChar2", "mic" to "voiceMainChar3",
        "zac" to "voiceMainChar4", "kad" to "voiceMainChar5", "con" to "voiceMainChar6",
        "yas" to "voiceMainChar7", "she" to "voiceMainChar8", "eru" to "voiceMainChar9",
        "tak" to "voiceSubMChar", "etl" to "voiceSubFChar"
    )
    private fun voiceKey(voiceId: String, who: String): String {
        val code = voiceId.lowercase().substringAfterLast('_').take(3)
        voiceKeyByCode[code]?.let { return it }
        val w = who.trim()
        return when {
            w.contains("司") || w.contains("ツカサ") -> "voiceMainChar1"
            w.contains("艾拉") || w.contains("アイラ") -> "voiceMainChar2"
            w.contains("满") || w.contains("ミチル") -> "voiceMainChar3"
            w.contains("扎克") || w.contains("札克") || w.contains("ザック") -> "voiceMainChar4"
            w.contains("香月") || w.contains("カヅキ") -> "voiceMainChar5"
            w.contains("康斯坦") || w.contains("コンスタンス") -> "voiceMainChar6"
            w.contains("康隆") || w.contains("ヤスタカ") -> "voiceMainChar7"
            w.contains("雪莉") || w.contains("谢莉") || w.contains("シェリー") -> "voiceMainChar8"
            w.contains("艾露") || w.contains("艾尔") || w.contains("エル") -> "voiceMainChar9"
            w.contains("接待") || w.contains("受付") || w.contains("其他女性") || w.contains("女孩") || w.contains("少女") || w.contains("妇人") -> "voiceSubFChar"
            else -> "voiceSubMChar"
        }
    }
    private fun voiceGain(voiceId: String, who: String): Float =
        (voiceLevels[voiceKey(voiceId, who)] ?: (2f / 3f)).coerceIn(0f, 1f)
    private fun applyMovieVolume() { runCatching { exo?.volume = setVolMovie.coerceIn(0f, 1f) } }
    /** 调试：把「退场淡出」拉长到 N 毫秒，方便肉眼/截图确认（--ei fadems 2500） */
    private var fadeOverride = 0
    /* 语音代数：连点/快进时，上一条的解码可能还没跑完就轮到了下一条。
       不加代数的话「旧语音在新台词上突然开口」——VN 里最刺耳的一类 bug。 */
    @Volatile private var voiceGen = 0
    private val pool = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var autoMode = false
    private var skipMode = false
    /** EX588：--ei sweep 1 —— 应用内逐句截帧巡检（自动推进 + 存 PNG + 日志），不用于正常游玩 */
    private var sweepMode = false
    private var sweepDelayMs = 1500L
    private var sweepMax = 0
    private var sweepSaved = 0
    /** EX539：本次快进已经推进了多少行（每 60 行打一条日志，用来量「每帧一行」是否到位） */
    private var skipCount = 0
    /** EX677 E：回想行缓存（每条 = (说话人, 正文, 语音)）；打开回想的瞬间由 [buildBacklogRows] 从 sceneHist（全 50 场景）
     *  + 当前场景已读行重建（含「選択肢:」伪行）；不再逐行追加、不再 400 cap、不再读档只重建 8 场景 */
    private val history = ArrayList<Triple<String, String, String>>()
    /** EX541：场景历史（与 PC `gamedata0.history` 同构：每场景一条 flags 快照，上限 50） */
    private val sceneHist = ArrayList<GameSave.HistEntry>()
    // EX667 ⑤c（PC addHistory 只在 loadNextScene 离开场景时调用 5754-5763；当前场景不在史）：
    // curHistEntry = 当前场景的待入史条目（进入场景时的 game/str/costume 快照；离开时 push 并记 selIdx）
    private var curHistEntry: GameSave.HistEntry? = null
    /** EX667 ⑤c（PC curSelectIdx：_loadScene 置 -1 3656；选后 next.selidx 5896）：当前场景所选选项行号（未选 -1） */
    private var curSelIdx = -1
    private lateinit var bar: LinearLayout
    private var sysBtn: Button? = null
    private lateinit var rootView: FrameLayout
    private lateinit var titleOverlay: FrameLayout
    private var hasSave = false
    /** 存档列表对话框（读档成功后要主动关掉，否则它留在游戏画面上） */
    private var slotsDlg: android.app.AlertDialog? = null
    private lateinit var autoBtn: Button
    private lateinit var skipBtn: Button
    /** 收到「离开子层」那一下按下时置位：抬起不再派发点击 */
    private var swallowUp = false
    /** EX661：本次手势是否在房间里按下（长按退出时 closeSkinship 置 swallowUp，保证这次手势的 UP 被吞——否则松手落到标题左下 ISLA 徽章会又进房） */
    private var roomTouchActive = false
    /** EX310：CONFIG 滑条拖动中（按下落在滑条框内 → 抬起前都归滑条，不再派发点击） */
    private var cfgDrag = false
    /** EX278：CG 鉴赏的捏合/拖动状态（双指起始间距、上一次单指位置、本次是否拖动过） */
    private var cgPinchSpan = 0f
    private var cgPanX = 0f
    private var cgPanY = 0f
    private var cgPanned = false
    /** EX296：放大态下"开始平移"的手指位移门槛（设备 px）。低于它 = 仍按点击处理 */
    private val CG_PAN_SLOP = 18f

    /** EXTRA 手势：按下点（Surface 像素）与按下时的 GL 帧号（甩动判定用，见 StageRenderer.extraSwipe） */
    /** EX560：DOWN 里已经派发过菜单行/面板动作 ⇒ 同手势的 UP 跳过 tapAt */
    private var skipNextUp = false
    private var downX = 0f
    private var downY = 0f
    /** 按下时刻（墙钟）。EX32-④：甩动的"按住帧数"要按**逻辑帧**（60/秒）算，见 [holdFramesSince] */
    private var downAt = 0L
    /** EX336：CONFIG 引导条长按（方案 1）的计时器与"已触发"标记 */
    private var cfgHold: Runnable? = null
    private var cfgHoldFired = false

    /**
     * 按住多少**逻辑帧** —— 脚本 `FlickControl.m_touch_count`（override.nut:6310）与
     * `SwipeControl.m_touch_count`（6092）都是**每逻辑帧 +1**，而逻辑帧率是固定的
     * （`this.System.setVariableFrame(1)` ⇒ 60 帧/秒），所以 60 帧 = 1.0 s 墙钟。
     *
     * 以前这里直接用 `renderer.frameNo()`（GL 实际渲染帧数）差算，两个后果都只在真机上暴露：
     *   · 设备 90/120 Hz ⇒ 同样 0.6 s 的滑动被数成 72 帧 > `s_flick_limit=60` ⇒ `ignored:hold`；
     *   · 渲染慢/WHEN_DIRTY 没出帧 ⇒ 帧数几乎不涨 ⇒ 竖滑的 `s_swipe_limit=10` 永远过不去。
     * 换算成逻辑帧后两边都对齐脚本（模拟器 25~42 fps 也不会再"多给"帧）。
     */
    private fun holdFramesSince(t0: Long): Int =
        (((SystemClock.uptimeMillis() - t0) * 60L) / 1000L).toInt()
    /**
     * 影片播放层的手指按下点 + "拖动/点击"判据的阈值。
     * `dragdiff = 5`：`motionpanel.nut:1111` 里 `abs(dragx-x) > dragdiff || abs(dragy-y) > dragdiff`
     * 就 `dragstart = true`，抬手时走 `onMotionDrag` 而**不再走按钮的 `exp`**（L1181-1204）。
     * 所以"位移 ≤5px 才算点击"这条是有出处的，不是随手取的经验值（单位按舞台像素，与 `DRAG_DIFF` 一致）。
     */
    private var pvDownX = 0f
    private var pvDownY = 0f
    private val PV_DRAG_DIFF = 5f

    // ===== EX476：刷新率自适应（不同设备自动挑一个"撑得住"的最高档）=====
    //
    // 系统只接受"提示"，最终给不给高刷由 OEM 策略决定（vivo 的智能刷新率会按应用给 90）。
    // 我们能做的是三件事：①把设备支持的档位列出来；②按**自己实测的单帧工作量**挑一个
    // 真能稳住的目标（不是盲目要最高档，否则会抖）；③不合适就自动降/升档。
    private data class HzMode(val id: Int, val hz: Float, val w: Int, val h: Int)
    private var hzModes: List<HzMode> = emptyList()
    private var hzTarget = 0f            // 当前目标刷新率（0 = 不干预）
    private var hzApplied = 0f
    private var hzLastChange = 0L
    private var hzLowStreak = 0
    /** EX476：本会话里"给了但撑不住"的档位，不再尝试（避免 144↔120 来回跳） */
    // 档位 → 拉黑时刻（60 秒后允许重试：设备可能在高负载/省电时给不了，缓过来就能给）
    private val hzFailed = HashMap<Float, Long>()
    /** EX476：是否让程序自动挑刷新率（--ei nohz 1 关） */
    private var autoHz = true
    /** 高刷新策略：充电中或电量 > 此阈值才取设备最高档，否则锁 60Hz（--ei hzmin N 调试阈值） */
    private var hzHighBattery = 60
    private var hzCharging = false
    private var hzBatteryPct = -1
    private var hzBatteryTempC = -1f
    /** 电池温度保护阈值：40°C 太容易达到，按用户要求改为 60°C；系统热状态 >= MODERATE 仍兜底 */
    private val hzHighTempC = 60f
    private var hzThermalBad = false
    private var hzPolicyHigh = false
    /** 调试：--ei hzlow 1 强制按低电策略跑 60Hz，验收用 */
    private var hzForceLow = false
    /** 电池/充电/温度广播接收（比 3 秒轮询立即；API 33+ 用 NOT_EXPORTED） */
    private var hzReceiver: android.content.BroadcastReceiver? = null
    private var hzReceiverOn = false

    /** 列出设备支持的模式（按当前分辨率过滤，刷新率降序） */
    private fun loadHzModes() {
        hzModes = try {
            @Suppress("DEPRECATION")
            val d = windowManager.defaultDisplay
            val cur = d.mode
            d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .map { HzMode(it.modeId, it.refreshRate, it.physicalWidth, it.physicalHeight) }
                .sortedByDescending { it.hz }
        } catch (t: Throwable) { emptyList() }
        log("hz: 可选模式 " + hzModes.joinToString(", ") { it.id.toString() + "@" + String.format(java.util.Locale.US, "%.0f", it.hz) })
    }

    /** 60Hz 档（低于/等于 60 里最高的一档；设备没有 60 就回退 60）。 */
    private fun capHz(): Float {
        val m = hzModes.filter { it.hz <= 60.5f }.maxByOrNull { it.hz }
        return m?.hz ?: 60f
    }

    /**
     * 充电中或电量 > 阈值才允许高刷；另外温控保护：热状态 >= MODERATE 或电池 >= 60°C 时也锁 60。
     * 未知电量/温度按低电处理（锁 60，最保守）。
     */
    private fun refreshBatteryPolicy() {
        try {
            val bm = getSystemService(android.os.BatteryManager::class.java)
            hzCharging = bm?.isCharging ?: false
            hzBatteryPct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (t: Throwable) {
            hzCharging = false; hzBatteryPct = -1
        }
        // 电池温度（粘性广播；失败保留上次/未知）
        runCatching {
            val i = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val t = i?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (t != null && t != Int.MIN_VALUE) hzBatteryTempC = t / 10f
        }
        // 热状态（API 29+）：MODERATE 及以上视作热，充电也锁 60
        hzThermalBad = try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val pm = getSystemService(android.os.PowerManager::class.java)
                (pm?.currentThermalStatus ?: 0) >= android.os.PowerManager.THERMAL_STATUS_MODERATE
            } else false
        } catch (t: Throwable) { false }
        val hot = hzThermalBad || (hzBatteryTempC >= hzHighTempC)
        // 调试 --ei hzlow 1 强制按低电策略（仍保留真实电量/充电日志，便于验收）
        hzPolicyHigh = !hzForceLow && !hot && (hzCharging || hzBatteryPct > hzHighBattery)
    }

    /** 充电器插拔/电量/温度变化：广播到达即刻重算；低电立即锁 60，回到可高刷时按工作量规则升档 */
    private fun onPowerStateChanged(action: String?) {
        val before = hzPolicyHigh
        refreshBatteryPolicy()
        log("hz: " + (action ?: "battery") + " → 充电=" + hzCharging + " 电量=" + hzBatteryPct +
            "% 温度=" + hzBatteryTempC + "°C 热=" + hzThermalBad + " 阈值=" + hzHighBattery +
            "% → " + (if (hzPolicyHigh) "可高刷" else "锁60"))
        if (!autoHz) return
        if (!hzPolicyHigh) {
            val cap = capHz()
            if (cap > 0f && hzApplied != cap) applyHz(cap)
        } else if (!before) {
            // 刚插电/回到高电量：若工作量已测出就按自适应档升回去；没测出等 hzTick
            val want = pickTargetHz()
            if (want > 0f && want != hzApplied && renderer.workMsAvg > 0.5f) applyHz(want)
        }
        view.requestRender()
    }

    private fun registerBatteryReceiver() {
        if (hzReceiverOn) return
        runCatching {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                    if (i == null) return
                    val t = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    if (t != Int.MIN_VALUE) hzBatteryTempC = t / 10f
                    onPowerStateChanged(i.action)
                }
            }
            val f = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_BATTERY_CHANGED)
                addAction(android.content.Intent.ACTION_POWER_CONNECTED)
                addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(r, f, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(r, f)
            }
            hzReceiver = r; hzReceiverOn = true
        }
    }

    private fun unregisterBatteryReceiver() {
        if (!hzReceiverOn) return
        runCatching { hzReceiver?.let { unregisterReceiver(it) } }
        hzReceiver = null; hzReceiverOn = false
    }

    /**
     * 选一个"撑得住"的最高档：帧预算 = 1000/hz，要求 工作量 ≤ 预算 × 0.9（留 10% 余量）。
     * 工作量还没测出来（<2ms 或 0）时先按 60 走。
     * 充电中或电量 > hzHighBattery 才允许超过 60Hz；否则锁 60Hz。
     */
    private fun pickTargetHz(optimistic: Boolean = false): Float {
        if (hzModes.isEmpty()) return 0f
        refreshBatteryPolicy()
        if (!hzPolicyHigh) return capHz()
        val now = android.os.SystemClock.uptimeMillis()
        // 拉黑过期（60 秒）后重新允许尝试
        hzFailed.entries.removeIf { now - it.value > 60_000L }
        if (optimistic) {
            // EX477：**每次启动先试最高档**（"看看这台机器到底能不能给更高"），
            // 给不了再按下面的工作量规则退回去（降档逻辑还在，不会一直抖）。
            hzModes.firstOrNull { !hzFailed.containsKey(it.hz) }?.let { return it.hz }
        }
        val work = renderer.workMsAvg.toFloat()
        if (work <= 0.5f) return 60f
        for (m in hzModes) {
            if (hzFailed.containsKey(m.hz)) continue
            val budget = 1000f / m.hz
            if (work <= budget * 0.9f) return m.hz
        }
        return hzModes.last().hz
    }

    /** 真正去申请：preferredDisplayModeId + Surface.setFrameRate(FIXED_SOURCE) */
    private fun applyHz(hz: Float) {
        if (hz <= 0f || hz == hzApplied) return
        val mode = hzModes.firstOrNull { kotlin.math.abs(it.hz - hz) < 0.5f } ?: return
        try {
            window.attributes = window.attributes.apply { preferredDisplayModeId = mode.id }
        } catch (t: Throwable) {}
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            runCatching {
                view.holder.surface.setFrameRate(mode.hz, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }
        hzApplied = hz; hzLastChange = android.os.SystemClock.uptimeMillis()
        log("hz: 目标 " + String.format(java.util.Locale.US, "%.0f", hz) + "Hz（工作量 " +
            renderer.workMsAvg + "ms，预算 " + String.format(java.util.Locale.US, "%.1f", 1000f / hz) +
            "ms；电池 " + hzBatteryPct + "%" + (if (hzCharging) " 充电中" else "") +
            "，阈值 " + hzHighBattery + "% → " + (if (hzPolicyHigh) "可高刷" else "锁60") + "）" )
    }

    /** 每 3 秒复核一次：呈现帧率明显低于目标 → 降一档；工作量大余量 → 升一档 */
    private fun hzTick() {
        val now = android.os.SystemClock.uptimeMillis()
        val work = renderer.workMsAvg.toFloat()
        val fps = renderer.presentedFps
        if (hzApplied > 0f && fps > 5f && fps < hzApplied * 0.85f) hzLowStreak++ else hzLowStreak = 0
        if (now - hzLastChange > 3000L) {
            if (hzLowStreak >= 2) {
                val cur = hzModes.indexOfFirst { kotlin.math.abs(it.hz - hzApplied) < 0.5f }
                if (cur >= 0 && cur + 1 < hzModes.size) {
                    hzFailed[hzApplied] = android.os.SystemClock.uptimeMillis()   // 60 秒内不再试
                    log("hz: 呈现 " + String.format(java.util.Locale.US, "%.1f", fps) +
                        " < 目标 " + hzApplied + " 的 85% → 降档（该档位已拉黑）")
                    applyHz(hzModes[cur + 1].hz)
                    hzLowStreak = 0
                    return
                }
            }
            val want = pickTargetHz()
            if (want != hzApplied && work > 0.5f) {
                // 策略从"可高刷"切到"低电锁60"时立即降；其余维持原来的延迟/升档规则
                if (want > hzApplied || now - hzLastChange > 8000L || !hzPolicyHigh) applyHz(want)
            }
        }
    }
    // ===== EX467：vsync 驱动的呈现节拍 =====
    // 原来 71 处 RENDERMODE_CONTINUOUSLY 让 GL 线程尽可能快出图：画面没错，但会在呈现队列里堆帧、
    // 与合成器抢带宽（高刷手机上实测 90–105fps 抖动，面板 120）。改成 Choreographer 每个垂直同步
    // 只 requestRender 一次 ⇒ 一帧一个 vsync，节拍稳定、功耗更低。
    // 画面内容完全不变：所有动画都按墙钟推进，与渲染帧率无关。
    private val pacer = android.view.Choreographer.getInstance()
    private var pacing = false
    /** EX468：--ei ondemand 1 时静止不再出图（默认关，验证后再开） */
    @Volatile private var onDemand = false
    private var pacerDirty = true
    private var pacerSkipped = 0
    private var pacerRendered = 0
    private val pacerCb = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!pacing) return
            val need = !onDemand || pacerDirty || renderer.isAnimating()
            if (need) {
                pacerDirty = false
                pacerRendered++
                view.requestRender()
            } else pacerSkipped++
            pacer.postFrameCallback(this)
        }
    }

    /** 需要继续出图时调用（原来是设 CONTINUOUS）；现在交给 vsync 节拍器 */
    private fun pacerKick() {
        pacerDirty = true
        if (!pacing) {
            pacing = true
            view.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
            pacer.removeFrameCallback(pacerCb)
            pacer.postFrameCallback(pacerCb)
        }
        view.requestRender()
    }

    // F3-2：release（非 DEBUGGABLE）屏蔽「改状态/写档」类调试 extra，保留正常游玩所需 extra。
    // 判定与 showSkinWeb() 里 WebView 远程调试同一口径（ApplicationInfo.FLAG_DEBUGGABLE）；
    // 只在 extra 解析入口 gating（见 dbgInt/dbgStr/dbgHas），不动各 extra 的具体实现逻辑。
    private val debugBuild: Boolean
        get() = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** 调试 extra 读入口：非 debug 构建返回默认值（短路 9 类改状态/写档 extra）。 */
    private fun dbgInt(key: String, def: Int): Int =
        if (debugBuild) intent?.getIntExtra(key, def) ?: def else def

    private fun dbgStr(key: String): String? =
        if (debugBuild) intent?.getStringExtra(key) else null

    private fun dbgHas(key: String): Boolean =
        debugBuild && intent?.hasExtra(key) == true
    override fun onCreate(savedInstanceState: Bundle?) {
        if (debugBuild && (intent?.getIntExtra("flatprobe", 0) ?: 0) == 1) {
            val code = intent?.getStringExtra("flatcode") ?: "ab"
            Thread { FlatProbe.run(applicationContext, code) }.start()
        }
        super.onCreate(savedInstanceState)
        // EX276：日志同时落盘到 cacheDir/app.log（偶发问题事后也能取，不用一直连着 adb）
        try {
            AppLog.init(cacheDir)
            AppLog.i("PMEmote", "AppLog 就绪: " + (AppLog.path ?: "?"))
        } catch (t: Throwable) {}
        // EX460（用户："不同设备，有支持 120 的能不能换 120 帧"）：把设备的显示能力打出来，
        // 并允许 `--ei maxhz 1` 请求最高刷新率模式。手机/平板各跑一次就知道支不支持 120。
        try {
            @Suppress("DEPRECATION")
            val d = windowManager.defaultDisplay
            val modes = d.supportedModes
            log("display: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL +
                " sdk=" + android.os.Build.VERSION.SDK_INT + " current=" + d.mode.modeId +
                "@" + String.format(java.util.Locale.US, "%.2f", d.refreshRate))
            log("display modes: " + modes.joinToString(", ") { m ->
                "id=" + m.modeId + " " + m.physicalWidth + "x" + m.physicalHeight +
                    "@" + String.format(java.util.Locale.US, "%.2f", m.refreshRate) })
            if (debugBuild && (intent?.getIntExtra("maxhz", 0) ?: 0) == 1 && modes.isNotEmpty()) {
                val best = modes.maxByOrNull { it.refreshRate }
                if (best != null) {
                    window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
                    log("display: 请求最高刷新率模式 id=" + best.modeId +
                        " @" + String.format(java.util.Locale.US, "%.2f", best.refreshRate))
                }
            }
        } catch (t: Throwable) { log("display probe fail: " + t) }
        // 实测垂直同步频率：数 3 秒的 Choreographer 回调（"屏幕真的给你多少帧"）
        runCatching {
            val cho = android.view.Choreographer.getInstance()
            var n = 0
            var t0 = 0L
            val cb = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (t0 == 0L) t0 = frameTimeNanos
                    n++
                    if (frameTimeNanos - t0 < 3_000_000_000L) cho.postFrameCallback(this)
                    else log("vsync fps: " + String.format(java.util.Locale.US, "%.1f",
                        n * 1e9 / (frameTimeNanos - t0)) + " (回调 " + n + " 次/3s)")
                }
            }
            // 等 6 秒再测（避开启动/首次解码，测稳态）
            android.os.Handler(mainLooper).postDelayed({ runCatching { cho.postFrameCallback(cb) } }, 6000L)
        }
        hzOverride = if (debugBuild) intent?.getIntExtra("hz", 0) ?: 0 else 0
        // EX476：刷新率自适应。--ei nohz 1 关掉（对照用）；--ei hz N 固定档位
        autoHz = !(debugBuild && (intent?.getIntExtra("nohz", 0) ?: 0) == 1)
        // 充电/高电量才取最高刷新率，否则 60Hz；--ei hzmin N 调试阈值、--ei hzlow 1 强制低电策略
        hzHighBattery = if (debugBuild) (intent?.getIntExtra("hzmin", 60) ?: 60).coerceIn(0, 100) else 60
        hzForceLow = debugBuild && (intent?.getIntExtra("hzlow", 0) ?: 0) == 1
        refreshBatteryPolicy()
        log("hz: 策略 充电=" + hzCharging + " 电量=" + hzBatteryPct + "% 温度=" + hzBatteryTempC +
            "°C 热=" + hzThermalBad + " 阈值=" + hzHighBattery + "% → " + (if (hzPolicyHigh) "可高刷" else "60Hz"))
        val meta = JSONObject(assets.open("image_meta.json").bufferedReader().use { it.readText() })
        val fontJson = JSONObject(assets.open("font_meta.json").bufferedReader().use { it.readText() })
        // 字库 key 直接用 JSON 的键（1 个 BMP 字符，或代理对合成的 2 个码元）
        val codesObj = fontJson.getJSONObject("textfont24").getJSONObject("codes")
        val fontCodes = HashMap<String, IntArray>(codesObj.length())
        for (k in codesObj.keys()) {
            val a = codesObj.getJSONArray(k)
            val arr = IntArray(a.length())
            for (i in 0 until a.length()) arr[i] = a.getInt(i)
            if (k.isNotEmpty()) fontCodes[k] = arr
        }

        val codes16Obj = fontJson.getJSONObject("textfont16").getJSONObject("codes")
        val fontCodes16 = HashMap<String, IntArray>(codes16Obj.length())
        for (k in codes16Obj.keys()) {
            val a = codes16Obj.getJSONArray(k)
            val arr = IntArray(a.length())
            for (i in 0 until a.length()) arr[i] = a.getInt(i)
            if (k.isNotEmpty()) fontCodes16[k] = arr
        }

        // EX340：12px 图集（存档面板日期行用；原版 fontSize 12）
        val codes12Obj = fontJson.getJSONObject("textfont12").getJSONObject("codes")
        val fontCodes12 = HashMap<String, IntArray>(codes12Obj.length())
        for (k in codes12Obj.keys()) {
            val a = codes12Obj.getJSONArray(k)
            val arr = IntArray(a.length())
            for (i in 0 until a.length()) arr[i] = a.getInt(i)
            if (k.isNotEmpty()) fontCodes12[k] = arr
        }
        val uiData = JSONObject(assets.open("ui_meta.json").bufferedReader().use { it.readText() })
        renderer = StageRenderer(assets, meta, fontCodes, fontCodes16, fontCodes12, uiData)
        // 扁平运行时入口：
        //  - flatview=1：GL 只画纯色底 + flat 角色（不画房间背景/UI、不进房间、不建 WebView 角色），用于和官方 freeze 参考帧对拍。
        //  - flatroom=1（S3-2 18a）：正常 GL 房间/UI 之后、overlay 之前画 flat 角色（替代 WebView 角色层），隐藏 WebView；
        //    flat 缺包/解析/GL 失败 → 自动恢复 WebView 角色并记录日志；flatview 仍优先。
        val fviewReq = debugBuild && (intent?.getIntExtra("flatview", 0) ?: 0) == 1
        // 18d-3 / Round5：flatroom 默认 on（debug 与 release 均默认；--ei flatroom 0 回退 WebView；flatview 调试仍优先）
        val flatroomExplicit = intent?.hasExtra("flatroom") == true
        val froomReq = !fviewReq && (if (flatroomExplicit) (intent?.getIntExtra("flatroom", 0) ?: 0) == 1 else true)
        // Round5：webdefer 默认 on（flatroom 生效时不再创建/加载 WebView；--ei webdefer 0 保留旧双轨隐藏 WebView；fallback 时按需建；legacy flatroom 0 不受影响）
        webDefer = if (intent?.hasExtra("webdefer") == true) (intent?.getIntExtra("webdefer", 0) ?: 0) != 0 else true
        if (fviewReq || froomReq) {
            // 18d：flatroom 进真实房间默认套 = aa（与 skinSuit 默认一致）；flatview 调试默认 ab；--es flatcode 可覆盖（显式传入时进房不再强制同步 aa）
            flatCodeExplicit = intent?.hasExtra("flatcode") == true
            val fcode = intent?.getStringExtra("flatcode") ?: if (froomReq && !fviewReq) "aa" else "ab"
            val fpose = intent?.getIntExtra("flatpose", 0) ?: 0
            val fbg = (intent?.getIntExtra("flatbg", 0) ?: 0).coerceIn(0, 255)
            // --ei flattick N：从 load 起按 60fps 单 tick 推进 N 次（同官方页 seek 钩子）；--ei flatmillis M = 毫秒（tick=round(M*60/1000)）
            val ftick: Int = if (intent?.hasExtra("flattick") == true) (intent?.getIntExtra("flattick", 0) ?: 0)
            else if (intent?.hasExtra("flatmillis") == true) Math.round((intent?.getIntExtra("flatmillis", 0) ?: 0) * 60.0 / 1000.0).toInt()
            else 0
            // S2.2：--ei flatphys 0/1（默认 tick>0 开启；0=S2.1 行为用于 A/B）；--ei flatpscale N（物理锚点 scale 覆盖 N/100，0=layout scale）
            val fphys = if (intent?.hasExtra("flatphys") == true) (intent?.getIntExtra("flatphys", 0) ?: 0) != 0 else ftick > 0
            val fpscale = intent?.getIntExtra("flatpscale", 0) ?: 0
            // S2.3：--ei flatblink 0/1（默认 tick>0 开启；0=S2.2 睁眼回归）；--ei flatphyslog 0/1（默认 0=降噪：init+每30tick+末tick；1=逐 tick 全打）
            val fblink = if (intent?.hasExtra("flatblink") == true) (intent?.getIntExtra("flatblink", 0) ?: 0) != 0 else ftick > 0
            val flog = (intent?.getIntExtra("flatphyslog", 0) ?: 0) != 0
            // S3-1 实验位：--ei flatexp N（bit0 eye_pos 不作用子层；bit1 shirome/add_mask 不随 mabuta；bit2 目影 不随 mabuta；默认 0 = mabuta own+child）
            val fexp = intent?.getIntExtra("flatexp", 0) ?: 0
            // 18b：--ei flattier 0/1/2（好感度 C/B/A；默认 0）+ --ei flatpose 00..04；flatview 与 flatroom 共用
            val ftier = (intent?.getIntExtra("flattier", 0) ?: 0).coerceIn(0, 2)
            // 18d：flatroom 的 tier 默认跟随房间好感度（like/点脸）；仅显式传 --ei flattier 时覆盖（flatview 仍用 ftier）
            val ftierOverride = if (intent?.hasExtra("flattier") == true) ftier else -1
            if (froomReq && !fviewReq) {
                flatRoomOn = true
                flatRoomFallback = false
                // 18d：flatroom 默认 live（blink/phys on）；--ei flatlive 0 保留静态调试帧
                val flive = if (intent?.hasExtra("flatlive") == true) (intent?.getIntExtra("flatlive", 0) ?: 0) != 0 else true
                // 18e-opt：--ei flatlivestop T（live 推进到 tick=T 后冻结，做精确 tick 对拍）；--ei flatclock 1（墙钟 60fps 兜底；默认 tick=frame）
                val fliveStop = intent?.getIntExtra("flatlivestop", 0) ?: 0
                val fclock = (intent?.getIntExtra("flatclock", 0) ?: 0) != 0
                // 18d-1b：初始 tier 直接传房间档（--ei like 强制档 / flattier 覆盖；否则 0，进房 setSkinshipAffection 再同步）→ like1/2 不再先建 C00 再切
                val likeForcedInit = intent?.getIntExtra("like", -1) ?: -1
                val initTier = if (ftierOverride >= 0) ftierOverride else if (likeForcedInit in 0..2) likeForcedInit else 0
                // 18d-1c：--ei flatpose 显式传入 → 固定姿势（禁 live 轮换）；否则 live 房间按官方 bag 随机 5/7/9s 轮换
                val fposeFixed = intent?.hasExtra("flatpose") == true
                renderer.setFlatRoom(applicationContext, fcode, fpose, fblink || flive, fphys || flive, fexp, flive, fliveStop, fclock, initTier, ftierOverride, fposeFixed)
        // EX660：--ei armtrace 1 → flat 动作逐 tick 手臂采样（arm_type/fade_*/ARM_R/L + 1 tick 跳变检测；诊断用）
        renderer.setFlatArmTrace((intent?.getIntExtra("armtrace", 0) ?: 0) == 1)
        // task-40 调试：--ei slowcurtain 1 → 帘子动画 0.25×（仅取证/录屏；默认不变）
        renderer.setCurtainSlow((intent?.getIntExtra("slowcurtain", 0) ?: 0) == 1)
                // 18d-2a：flatroom 星屑/圈/拖尾走原生 overlay（页面在隐藏 WebView 里，不画页面星屑）
                renderer.setSkinshipFxInPage(false)
                log("flatroom: on code=" + fcode + " pose=" + fpose + " flatblink=" + (if (fblink || flive) 1 else 0) + " flatphys=" + (if (fphys || flive) 1 else 0) + " flatexp=" + fexp + " flatlive=" + (if (flive) 1 else 0) + " flatlivestop=" + fliveStop + " flatclock=" + (if (fclock) 1 else 0) + " tier=" + (if (ftierOverride >= 0) "override:" + ftierOverride else if (likeForcedInit in 0..2) "like:" + likeForcedInit else "follow-affection(init0)") + " codeExplicit=" + (if (flatCodeExplicit) 1 else 0) + " poseRotate=" + (if (flive && !fposeFixed) 1 else 0) + " webdefer=" + (if (webDefer) 1 else 0) + " fx=overlay (GL room + flat character; WebView hidden; auto fallback to WebView on failure)")
            } else {
                renderer.setFlatView(applicationContext, fcode, fpose, fbg, ftick.coerceAtLeast(0), fphys, fpscale, fblink, flog, fexp, ftier)
                log("flatview: on code=" + fcode + " pose=" + fpose + " flattier=" + ftier + " flatbg=" + fbg + " flattick=" + ftick + " flatphys=" + (if (fphys) 1 else 0) + " flatpscale=" + fpscale + " flatblink=" + (if (fblink) 1 else 0) + " flatphyslog=" + (if (flog) 1 else 0) + " flatexp=" + fexp + " (solid bg + flat character)")
            }
        }
        // --ei cgzoom 200：CG 鉴赏打开时的初始缩放（百分比）。捏合没法用 adb 模拟，这个只做截图/回归。
        renderer.setExtraCgDebugScale(((intent?.getIntExtra("cgzoom", 100) ?: 100).coerceIn(10, 500)) / 100f)
        if ((intent?.getIntExtra("lbldbg", 0) ?: 0) == 1) renderer.setLblDbg(true)
        // --ei lblox 0：关掉 EX289 的"帧级 ox/oy 不参与位移"修正（默认 1 = 开，0 = 回到 EX288 行为对照）
        renderer.setLblOxFix((intent?.getIntExtra("lblox", 1) ?: 1) != 0)
        // --ei nploop 40：♪NOW PLAYING 循环周期（帧），默认 -1 = 用数据（81 帧）
        renderer.nowPlayingLoop = (intent?.getIntExtra("nploop", -1) ?: -1).toFloat()
        // --ei musicforce 1：强点"正在播放"（截图 ♪NOW PLAYING 用，不真放音）
        if ((intent?.getIntExtra("musicforce", 0) ?: 0) == 1) {
            renderer.musicForce = true
            renderer.extraMusicSelect(0)
        }
        // 面板是开在**黑屏**上的；hide 8f 播完再重新 title_main_menu。
        renderer.onTitlePanelClosed = { closedPanel ->
            ui.post {
                // EX299（用户："help 退出时会一直黑屏"）：原来这里要求 `titleMode == true`。
                // 从卡片/直接入口进来时它可能是 false，于是面板 hide 播完、图淡到 0，
                // 回调却不接管 ⇒ 停在纯黑。改成只在"对局/房间/存档面板"里才不接管，
                // 其余情况一律把标题菜单接回来（幂等：已经在菜单里也没副作用）。
                val inGame = renderer.titleStateName() == null && !renderer.titlePanelOpen()
                // 收尾动作：回游戏画面，或（标题上下文）把菜单接回来并将粉线落在刚关掉的那一项。
                val finish: () -> Unit = {
                    // EX441（用户："系统面板的 config 退出问题"）：**游戏内**开的 CONFIG/HELP 关完要回到
                    // 游戏画面，不能掉回标题菜单。以前这里只打一行"跳过接回菜单"的 log，**却没有 return**
                    // —— 同一段里仍然 setTitle("menu")，于是游戏里点一下 CONFIG 再关就跑到标题去了。
                    // EX446（用户："有时候主菜单 config 退出后会黑屏，按返回会显示是否回到标题"）：
                    // 判据只看 titleState/titlePanel 不够 —— 从标题卡直接进 CONFIG 时 titleMode=false、
                    // titleState=null ⇒ 被当成"游戏内"，于是不接回菜单 ⇒ 停在纯黑，BACK 才弹 YESNO_TITLE。
                    // 现在**必须真的有场景在跑**才走游戏内分支（sceneKey 非空且本行有文本）。
                    if (!titleMode && inGame && sceneKey.isNotBlank() && lines.length() > 0) {
                        pacerKick()
                        // EX507（审计 P1）：面板关闭必须复位这两个"叠在 ADV 上"的标志，
                        // 否则下一次 setScreen() 会跳过整屏分支 ⇒ EXTRA/标题 HELP 背后露出上一局舞台。
                        renderer.titlePanelOverAdv = false
                        renderer.panelOverAdv = false
                        updateSysBtn()
                        view.requestRender()
                        log("title: panel closed (" + closedPanel + ") → 游戏内，回到游戏画面")
                    } else if (renderer.titlePanelName() == null &&
                        !renderer.saveLoadOpen() && !renderer.skinshipOpen()) {
                        // EX364（巡检 P2-2）：回到菜单时粉线落在**刚关闭的那一项**（config=3 / help=4），
                        // 不再一律 hover=extra（PC exitFunc 的 m_next_focus 语义）。
                        val focus = when (closedPanel) {
                            "config" -> 3
                            "pm_help" -> 4
                            else -> 2
                        }
                        renderer.setTitle("menu", fromExtra = true, focusIndex = focus)
                        startTitleBgm()
                        pacerKick()
                        view.requestRender()
                        log("title: panel closed (" + closedPanel + ") → title menu show, focus=" + focus)
                    }
                }
                // EX442（用户："从主菜单 config 返回时应该也有弹窗"）：PC 的 CONFIG 走
                // `openMenuPanel(..., checkConfig=true)`（application.nut:340-376）—— 面板里真的改过值
                // （`changeConfig == true`）就在关闭后 `sysSave()`；`sysSave` 自己会弹
                // `DIALOG_SAVING`（savesystem.nut:1426-1444）。所以这里补"改了才弹"的那一次保存。
                if (closedPanel == "config" && cfgDirtySinceOpen) {
                    cfgDirtySinceOpen = false
                    log("config close: 有改动 → sysSave + DIALOG_SAVING（PC checkConfig）")
                    // EX444（用户："主菜单 config 退出时要弹弹窗，且弹窗背景是黑屏，用 PC 标准，不要自己修改"）：
                    // 回到 PC 顺序 —— 面板关掉之后立刻 sysSave：PC 的 ConfirmDialog 是独立一层、自带黑底
                    // （savesystem.nut:1426-1444 的 dialog.show(DIALOG_SAVING)），观感就是"黑底 + 保存框"；
                    // 存完（700ms）再 setTitle(menu) 把菜单接回来。
                    // EX502（用户："把 config 的退出闪一下消除"）：以前这里是 ui.post { finish() } ——
                    // 面板已经 hide 完、finish 却要等下一个 UI 循环，中间那 1 帧既没面板也没菜单 = 闪一下。
                    // 改成**同一帧**先弹保存框、立刻把菜单接回来（菜单在下面，弹窗压在上面，和 PC 顺序一致）。
                    sysSaveOnExtraExit { finish() }
                } else {
                    finish()
                }
            }
        }
        // EX25-③：右侧容器**关闭转场播完** → 暂停 BGM（用户要求"关闭动画结束之后"）。
        // 脚本依据：`MyMusicModeFunction.shutDown()`（override.nut:4865-4878）
        //   `this.stopMusic();` → `_panel.onProcess("cancel")` → `this.setMotion("hide")`；
        //   `stopMusic()` = `musicObj.stop(500)`（**500 ms 淡出**）+ `currentMusic = null`
        //   （system.nut:1620-1625），hide 是 31 帧 ≈ 517 ms ⇒ 原版"动画结束时刚好静音"。
        // 我们按用户口径把静音挂在收尾回调上，淡出时长照脚本的 500 ms（与脚本差 ~0.5 s 的淡出起点）。
        renderer.onExtraPageClosed = { pkg ->
            ui.post {
                // 只有 MUSIC 页关掉时要先掐掉"用户点的那首歌"（脚本 MyMusicModeFunction.shutDown
                // → stopMusic()，override.nut:4865-4878 / system.nut:1620-1625）；
                // MOVIE 没有歌，只需要把菜单 BGM 接回来（进门 title_extra_movie 6715-6728 停过）。
                if (pkg == "pm_extra_music") leaveMusicPageBgm("容器关闭完成 page=" + pkg)
                // 回到 EXTRA 菜单 ⇒ 菜单 BGM 应该有声音。
                // EX46-③ / EX48-①：点左侧空白收起、按返回键、这两条都走这个回调（hide 播完那一拍）。
                // EX50-①：页面开着再点左列另一行也回到这条路径（先收起、不换页）⇒ 下面这句"恢复菜单 BGM"
                // 仍然只服务"真的回到菜单"这一拍，不会在换页途中把 BGM 打回来。
                extraResumeMenuBgm("关 " + pkg + " 回 EXTRA 菜单")
            }
        }
        // EX31：CG 组内换变体的"交图"时机 —— 脚本 next() 是 fade_out(32f) 之后才 m_current++ 换图
        // （override.nut:3877-3884）。渲染器在拍A（旧图淡到黑）播完那一帧调这里，解码期间停在
        // cgview/show 的满黑上，解码完成后再由渲染器播拍B（新图淡入）。
        renderer.onCgSwap = { nm -> loadExtraCg(nm) }
        // PC：title_extra 收到 cancel 后先 sysSave()（savesystem.nut:1424），写 save/0000，弹 DIALOG_SAVING；
        // **存完才回 main_menu**。Render 在两条退出路径（"exit" / BG/hide 播完）调这个回调，
        // 回调可能在 GL 线程；菜单由 sysSave 完成后的 after() 再切。
        renderer.onExtraExit = { ui.post { sysSaveOnExtraExit { finishExtraExitToTitle() } } }
        // EX614（F1-2）：弹窗按钮被点（dialogPick）→ 播 sysse ok（PC `change` 无 seid ⇒ `sysse.play("ok")`）。
        renderer.onDialogSe = { r -> ui.post { extraSe("ok", "dialog pick " + r) } }
        // EX44（用户第 1 条"MOVIE 播放时左侧没对齐，有像素漏出来"）：
        // 影片层（PlayerView）必须摆在**舞台自己的像素矩形**上 —— 这个矩形由 StageRenderer
        // 的 onSurfaceChanged 用与 glViewport 完全相同的整数算出（见 StageRenderer.stageRectPx）。
        // 以前 PlayerView 是 MATCH_PARENT：media3 的 AspectRatioFrameLayout 会按**窗口**再做一次
        // FIT，与 GL 的整数信箱是两套独立取整，差 1-2 px 就够让舞台左侧漏出一条面板像素。
        renderer.onStageRectPx = { x, y, w, h -> ui.post { applyMovieRect(x, y, w, h) } }
        view = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            // 退出按钮的进度环用 stencil 掩膜（PC close_button/on 的 ringmr/レイヤ1），要 8 bit stencil
            setEGLConfigChooser(8, 8, 8, 8, 16, 8)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            // EX460：表面建好后告诉合成器"我们想按这个刷新率出图"（API 30+）。
            // 光设 preferredDisplayModeId 只改显示模式，不改这个应用的出图节奏。
            // EX460：preferredDisplayModeId 从 API 23 就可用；只有 Surface.setFrameRate 需要 API 30+。
            // 低电/未充电的 60Hz 策略在 Android 10（API 29）平板上也要生效。
            holder.addCallback(object : android.view.SurfaceHolder.Callback {
                    override fun surfaceCreated(h: android.view.SurfaceHolder) {
                        // EX476：先列出模式，再在"工作量测出来之后"挑档位
                        loadHzModes()
                        refreshBatteryPolicy()
                        if (autoHz && !hzPolicyHigh) {
                            // 低电/未充电：进 surface 就立刻锁 60，不等 3.5s 的测工作量
                            val cap = capHz()
                            hzTarget = cap
                            if (cap > 0f) applyHz(cap)
                        }
                        ui.postDelayed({
                            if (!autoHz) return@postDelayed
                            hzTarget = pickTargetHz(optimistic = true)
                            if (hzTarget > 0f) applyHz(hzTarget)
                        }, 3500L)
                        ui.postDelayed(object : Runnable {
                            override fun run() {
                                if (!autoHz) return
                                hzTick()
                                ui.postDelayed(this, 3000L)
                            }
                        }, 6500L)
                        val best = pickHz()
                        if (best > 0f) {
                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                // API 30+：Surface.setFrameRate 才是"按这个刷新率出图"的开关
                                // EX475：用 FIXED_SOURCE —— 明确告诉系统"我要固定这个帧率的显示模式"，
                                // DEFAULT 只是"期望"，很多机型会继续用"智能切换"给的 90Hz。
                                runCatching {
                                    h.surface.setFrameRate(
                                        best, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                                }
                                log("display: setFrameRate " + best)
                            } else {
                                log("display: preferred mode " + best + "Hz（API<30 无 setFrameRate）")
                            }
                        }
                    }
                    override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {}
                    override fun surfaceDestroyed(h: android.view.SurfaceHolder) {}
            })
            // 需要坐标（标题页的按钮是图集部件，要按位置命中）
            setOnTouchListener { _, e ->
                // EX661：新 DOWN 清 stale swallowUp（上次 CANCEL 未消费）；UP/CANCEL 清 roomTouchActive（下方各分支）
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) swallowUp = false
                // Round6（用户反馈回归）：webdefer（skinWeb==null）或隐藏 WebView 时，由 GL 触摸层喂共享 ScaleGestureDetector
                // （原先 detector 只在建 WebView 的分支创建并挂在 WebView 上 → 默认 webdefer 双指缩放失效）；
                // WebView 可见（legacy/回退）时仍由 WebView 监听器喂，避免双喂。
                run {
                    val wv = skinWeb
                    if (inSkinship && renderer.skinshipOpen() && (wv == null || wv.visibility != android.view.View.VISIBLE)) {
                        ensureScaleDetector().onTouchEvent(e)
                    }
                }
                // EX605：日程地图——拖动=平移相机，点按=选中/二次决定
                // A3：确认框开着时不进日程手势，让点击落到下面的 dialogOpen() 分支
                if (scheduleFallbackScene != null && !renderer.dialogOpen()) {
                    if (renderer.schedulePhase == 1) {
                    when (e.action) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            schedTouchX = e.x; schedTouchY = e.y; schedMoved = false
                            schedLastDx = 0f; schedLastDy = 0f; schedLastMoveAt = 0L
                            renderer.scheduleVelX = 0f; renderer.scheduleVelY = 0f
                            return@setOnTouchListener true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val dx = (e.x - schedTouchX) * 960f / view.width
                            val dy = (e.y - schedTouchY) * 544f / view.height
                            if (Math.abs(e.x - schedTouchX) + Math.abs(e.y - schedTouchY) > 8f) schedMoved = true
                            renderer.scheduleCamX = (renderer.scheduleCamX + dx).coerceIn(-renderer.scheduleClampL, renderer.scheduleClampR)
                            renderer.scheduleCamY = (renderer.scheduleCamY + dy).coerceIn(-renderer.scheduleClampT, renderer.scheduleClampB)
                            // 记录末帧位移与时刻：松手时按 dt 换算成 px/逻辑帧（帧时钟 ×16.67ms）
                            schedLastDx = dx; schedLastDy = dy
                            schedLastMoveAt = android.os.SystemClock.uptimeMillis()
                            schedTouchX = e.x; schedTouchY = e.y
                            view.requestRender()
                            return@setOnTouchListener true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            if (!schedMoved) {
                                val ps = renderer.screenToStage(e.x, e.y)
                                val idx = renderer.scheduleHitAt(ps[0], ps[1])
                                log("schedule: touch idx=" + idx + " sel=" + renderer.scheduleSelected)
                                if (idx >= 0) {
                                    if (idx == renderer.scheduleSelected) {
                                        log("schedule: tap decide idx=" + idx)
                                        pickSchedule(idx)
                                    } else {
                                        renderer.scheduleSelected = idx
                                        // EX630：选中后立刻回中（瞬时，无缓动），否则拖动后选中不在中央
                                        renderer.scheduleCamX = 0f; renderer.scheduleCamY = 0f
                                        renderer.scheduleVelX = 0f; renderer.scheduleVelY = 0f
                                        log("schedule: tap select idx=" + idx)
                                        view.requestRender()
                                    }
                                }
                            } else {
                                val dtFrames = if (schedLastMoveAt > 0L)
                                    ((android.os.SystemClock.uptimeMillis() - schedLastMoveAt) / 16.6667f).coerceAtLeast(0.5f)
                                else 1f
                                renderer.scheduleVelX = schedLastDx / dtFrames
                                renderer.scheduleVelY = schedLastDy / dtFrames
                            }
                            schedMoved = false
                            return@setOnTouchListener true
                        }
                    }
                    } else {
                        // A6：日历（phase 0）—— 点今天格进地图
                        when (e.action) {
                            android.view.MotionEvent.ACTION_DOWN -> return@setOnTouchListener true
                            android.view.MotionEvent.ACTION_MOVE -> return@setOnTouchListener true
                            android.view.MotionEvent.ACTION_UP -> {
                                val ps = renderer.screenToStage(e.x, e.y)
                                val day = renderer.scheduleCalHitAt(ps[0], ps[1])
                                val tempDay = ScheduleStore.currentDay()
                                // EX649（PC decideCalender 语义，override.nut:10024-10055）：
                                //   点中的格子 == 当前焦点 且 焦点是「今天」→ 才进入地图；
                                //   否则只把焦点移过去（虚线框/气泡跟随），再点一次才进。
                                //   以前少了「焦点已在那儿」这个条件 ⇒ 焦点在别天时点今天会直接进图、框没移过去。
                                val focused = renderer.calFocusDay
                                if (day >= 1 && day == tempDay && day == focused) {
                                    log("schedule: cal tap today=" + day + " (focused) → 进地图")
                                    renderer.schedulePhase = 1
                                    renderer.scheduleFadeIn()
                                } else if (day >= 1) {
                                    log("schedule: cal tap day=" + day + "（今天=" + tempDay + "，焦点=" + focused + " → 移动焦点）")
                                    renderer.calFocusDay = day
                                    view.requestRender()
                                } else {
                                    log("schedule: cal tap miss")
                                }
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                        }
                    }
                }
                when (e.action) {

                    android.view.MotionEvent.ACTION_DOWN -> {
                        // EX544（修「点一下没反应/被当成拖动」）：手势起点必须在**所有分支之前**记下来。
                        // 以前 downX/downY/downAt 写在 DOWN 的中段，弹窗/回想/EXTRA 这些**提前 return 的分支**
                        // 会把上一手势的起点留在那里 ⇒ 下一次点按的 UP 与之相差几十 px，被 `drag > 5px` 判成拖动
                        // 而整下吞掉（实测日志 `extra: drag 36/44px > 5 → 忽略（不算点击）`）。
                        downX = e.x; downY = e.y; downAt = SystemClock.uptimeMillis()
                        // EX563（用户：「L/R 翻页」+ 实测 R 点了没反应）：面板开着时**在 DOWN 里**先判 L/R，
                        // 不再依赖 UP 的 tapAt（那条路会被手势跳过/黑区退出分支抢先处理）。
                        if (renderer.saveLoadOpen()) {
                            val pdLR = renderer.screenToStage(e.x, e.y)
                            val ph = renderer.saveLoadPageHit(pdLR[0], pdLR[1])
                            if (ph != 0) {
                                log("saveLoad page hit " + ph + " @" + pdLR[0].toInt() + "," + pdLR[1].toInt())
                                skipNextUp = true     // 同手势的 UP 不要再翻一次
                                applyLoadPage(loadPage + ph)
                                return@setOnTouchListener true
                            }
                        }
                        // EX552：子层入场动画期间忽略触摸（用户要求）
                        if (renderer.uiBusy()) { log("ui: 子层入场动画中 → 吞掉点击"); return@setOnTouchListener true }
                        // EX452：回想面板开着时，上下滑动 = 翻历史（点任意处不关，交给 BACK）
                        ui.removeCallbacks(longPressSkip)
                        ui.postDelayed(longPressSkip, 420L)
                        if (renderer.backlogOpen()) {
                            val pd = renderer.screenToStage(e.x, e.y)
                            // EX453：点面板**外面** = 关闭（与 SAVE 面板同一条处理方式）
                            if (renderer.backlogHitOutside(pd[0], pd[1])) {
                                renderer.closeBacklog()
                                if (waitingChoice) choices.visibility = View.VISIBLE
                                updateSysBtn()
                                pacerKick()
                                view.requestRender()
                                log("backlog close: 点面板外")
                            } else if (renderer.backlogSliderHit(pd[0], pd[1])) {
                                // EX493：滑条（PC `setHistoryPosition` → `setSliderJump`）
                                backlogSliderDrag = true
                                renderer.backlogSliderDragBegin()
                                renderer.backlogSliderTo(pd[1])
                                pacerKick(); view.requestRender()
                            } else {
                                backlogTouchY = pd[1]
                                backlogY0 = pd[1]
                                backlogDragged = false
                                backlogVel = 0f
                                backlogMoveMs = SystemClock.uptimeMillis()
                            }
                            return@setOnTouchListener true
                        }
                        // EX423：系统菜单开着时，点击 = 选行（或点空白关掉）。
                        // EX442：**菜单现在会一直开着**（PC 的 SystemMenuFunction 不关菜单），
                        // 所以"面板/弹窗开着"时必须先把点击让给它们，否则点 HELP 会被当成点菜单空白关掉。
                        // EX510（实机取证：点 BACKLOG 面板里的一行却触发了菜单的 SAVE）：菜单在面板下面还开着，
                // 这里只排除了 titlePanel/dialog/saveLoad，**漏了 backlog 与选项面板** ⇒ 面板上的点击被菜单吃掉。
                if (renderer.sysMenuOpen() && !renderer.titlePanelOpen() && !renderer.backlogOpen() &&
                    !renderer.choicesOpen() && !renderer.dialogYesNoOpen() && !renderer.saveLoadOpen()) {
                            val pd0 = renderer.screenToStage(e.x, e.y)
                            // EX560（用户：「打开 help/config 触碰失灵」的相邻 bug）：菜单行是在 DOWN 里派发的，
                            // 同一次手势的 UP 还会再走一遍 tapAt ⇒ 刚打开的 HELP/CONFIG 面板立刻被同一下“关闭”。
                            // 这里记一笔：这次 UP 直接跳过。
                            if (openSysMenuAt(pd0[0], pd0[1])) {
                                skipNextUp = true
                                view.requestRender(); return@setOnTouchListener true
                            }
                        }
                        // EX335：YESNO 弹窗优先吃掉点击 —— 点在「はい/いいえ」上就回结果，点别处就关掉（= 取消）
                        // EX550（P0-3）：模态闸门以前只认 YESNO ⇒ NOTIFY 时点击能穿到系统菜单行。
                        // 现在**任何弹窗**都吃掉点击；只有 YESNO 有按钮可点，NOTIFY 一律吞掉（PC 由脚本计时关闭）。
                        if (renderer.dialogOpen()) {
                            val pd = renderer.screenToStage(e.x, e.y)
                            val r = if (renderer.dialogYesNoOpen()) renderer.dialogHitResult(pd[0], pd[1]) else -1
                            AppLog.i("Plamemo", "dialog tap@(" + pd[0].toInt() + "," + pd[1].toInt() + ") -> " + r)
                            // EX360：点在按钮之外**吞掉**（PC 的 MotionPanelLayer 只认按钮层，点别处什么都不做），
                            // 不再"点外面 = 关弹窗"——那会让确认框在没选过的情况下消失、回调还挂着。
                            if (r >= 0) renderer.dialogPick(r)
                            else AppLog.i("Plamemo", "dialog tap → 不是按钮，吞掉（不关闭弹窗）")
                            pacerKick()
                            view.requestRender()
                            return@setOnTouchListener true
                        }
                        // EX336（用户选方案 1）：CONFIG 里**长按底部引导条中间** = PC 的 Y 键「設定を初期化しますか？」
                        // —— 手机没有 Y 键，原版这个功能在触屏上没有任何入口（见 docs 进度总览 191/192）。
                        if (renderer.titlePanelOpen() && renderer.titlePanelName() == "config") {
                            val pd = renderer.screenToStage(e.x, e.y)
                            if (pd[1] > 500f && pd[0] in 240f..720f) {
                                val rr = Runnable {
                                    cfgHoldFired = true
                                    renderer.configAskRestore()
                                    pacerKick()
                                    view.requestRender()
                                    log("config 长按引导条 → YESNO_INIT 确认框")
                                }
                                cfgHold = rr
                                ui.postDelayed(rr, 700L)
                                log("config 引导条按下 → 已武装长按（700ms）")
                            }
                        }
                        // EXTRA 的手势起点：甩动判定要「按下点 → 松手点」的位移 + 按住帧数
                        // （脚本 `FlickControl` / `SwipeControl` 用的是同两样东西，见 StageRenderer.extraSwipe）
                        downX = e.x; downY = e.y
                        downAt = SystemClock.uptimeMillis()
                        // EX310：CONFIG 滑条 —— 按下落在滑条框内就「点哪调哪 + 进入拖动」
                        if (renderer.titlePanelOpen() && renderer.titlePanelName() == "config") {
                            val pd = renderer.screenToStage(e.x, e.y)
                            if (renderer.configSliderDown(pd[0], pd[1])) {
                                cfgDrag = true
                                pacerKick()
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                        }
                        // EX278：CG 鉴赏的手势基准（双指间距 / 单指位置）
                        cgPinchSpan = 0f; cgPanned = false
                        cgPanX = e.x; cgPanY = e.y
                        // アイラの部屋：PC checkInputTouch 的按下分支（override.nut:11288-11324）
                        if (renderer.skinshipOpen()) {
                            // EX661：记录"本次手势在房间按下"——长按退出时 closeSkinship 会置 swallowUp，把这次手势的 UP 吞掉
                            roomTouchActive = true
                            skinReactConsumed = false   // EX667：新按下重置；若本次命中 reaction 会在下方置 true（PC 11300）
                            val pd = renderer.screenToStage(e.x, e.y)
                            // EX301（A6-A）：按下时向页面要一张**粗 alpha 掩膜**（120×72，约 11 KB base64）。
                            // 单点实时查是异步的、实测赶不上松手，所以改成"按下推全图、松手同步查"。
                            skinHitGen++
                            val hitGen = skinHitGen
                            skinDownPx = e.x; skinDownPy = e.y
                            // 18d-2a：flatroom 角色由 flat 渲染（隐藏 WebView 的姿态/套装可能不同）→ 不取页面 hitMask，命中只走 flat 8 区+最近区
                            if (!(flatRoomOn && !flatRoomFallback && renderer.flatRoomSet())) {
                                skinWeb?.evaluateJavascript(
                                    "(window.__native && __native.hitMask) ? __native.hitMask(120,72) : \"\"") { v ->
                                    if (hitGen == skinHitGen) decodeSkinMask(v)
                                }
                            }
                            // 18d-2a 修复：换装面板打开/开合动画期间整块面板是 UI —— 不能把面板格子区域判成角色命中
                            // （flat 模型变换后 5×3 格第 1 列 stage x≈642 与 arm_r/body 区重叠；以前 web 变换下恰好不重叠）
                            val costumeUi = renderer.skinshipCostumeBusy()
                            val z = if (costumeUi) null else renderer.skinshipCharacterZone(pd[0], pd[1])
                            skinTouchZone = z
                            skinTouchDownX = pd[0]; skinTouchDownY = pd[1]
                            skinTouchCurX = pd[0]; skinTouchCurY = pd[1]
                            skinTouchOutMs = 0L; skinTouchOutAt = 0L
                            // EX253：这次触摸是否"从角色身上开始"（决定拖动拖尾）；离开计时也在这里重置
                            skinPetting = false
                            skinOnChar = false
                            skinModeFix = false; skinHoldPending = false; skinCharOut = false
                            ui.removeCallbacks(skinPetOutRun)
                            skinPetOutAt = 0L; skinPetOutMs = 0L
                            dragPendX = 0f; dragPendY = 0f
                            // EX179：按在左下角退出按钮上时**不许**开始拖动，否则长按会被拖动吞掉
                            skinDownOnClose = renderer.skinshipCloseHit(pd[0], pd[1])
                            // 18d-2a：flatroom 下隐藏 WebView 收不到触摸 → 星屑/圈入口在 GL 监听器里触发（skinFxInPage=false → overlay 路径）
                            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !skinDownOnClose) {
                                val onUiFx = renderer.skinshipCostumeBusy() || (renderer.skinshipOpen() && renderer.skinshipHit(pd[0], pd[1]) != null)
                                if (!onUiFx) {
                                    renderer.startSkinshipTouchFx(pd[0], pd[1])
                                    log("flatroom: touch fx at " + pd[0].toInt() + "," + pd[1].toInt() + " (overlay; WebView hidden)")
                                }
                            }
                            // EX181：按在退出键上时，这段手势**只**给退出键用 —— 不抽台词、不撒粒子、不拖动，
                            // 免得触点特效/反应让角色看起来"瞬移"
                            if (skinDownOnClose) {
                                skinTouchZone = null
                                // Round7（用户反馈：退出失效）：关闭键长按原先只在 WebView 监听器里启动；
                                // webdefer（无 WebView）/隐藏 WebView 时由 GL 监听器启动同一套（WebView 可见时仍由 WebView 处理，避免双触发）
                                if (skinWeb == null || skinWeb?.visibility != android.view.View.VISIBLE) {
                                    closeHolding = true
                                    renderer.startSkinshipClose()
                                    log("skinship: close hold start (GL; web=" + (if (skinWeb == null) "none" else "hidden") + "; holdMs=" + closeHoldMs + ")")
                                    val r = Runnable {
                                        if (closeHolding && inSkinship && !skinClosing) {
                                            closeHolding = false
                                            skinClosing = true
                                            extraSe("cancel", "skinship close hold complete")
                                            // 环走满 → 按钮闪一下（close_button/decide，13 帧 ≈ 217ms）
                                            renderer.startSkinshipCloseDecide()
                                            view.requestRender()
                                            // PC decide 13f ≈ 217ms（EX-PC-align：260→217）
                                            if (!closeDecideDbg) ui.postDelayed({ if (inSkinship) closeSkinship() }, 217)
                                            log("skinship: close hold complete (GL)" + (if (closeDecideDbg) " [decidedbg：停在 decide]" else ""))
                                        }
                                    }
                                    closeHoldRunnable = r
                                    ui.postDelayed(r, closeHoldMs)
                                }
                            } else if (z != null) {
                                // EX224：点击特效只由 WebView 层那一条入口播（`startSkinshipTouchFx`），
                                // 这里不再重复触发 —— 以前角色/背景各一条分支，点角色会播两套。
                                if (skinReacting) {
                                    // PC 11300：反应中按下 = 先结束反应，这一下不再抽新台词；
                                    // EX667：且本次手势被吞（不设 touchName/base）→ MOVE 不进 flick/petting/拖尾/相机拖动，UP 不抽 fuki/不 release。
                                    endSkinReaction("touch")
                                    skinTouchZone = null
                                    skinReactConsumed = true
                                    log("skinship: reaction consumed touch (DOWN while isReaction → endReaction only; no touchName/base; MOVE/UP swallowed; PC 11300)")
                                } else {
                                    // EX665：从角色身上按下 — 抚摸拖尾 + flick 拉伸（PC touchName != null / baseTouchPos=_pos）；不移动相机
                                    skinPetting = true
                                    skinOnChar = true
                                    skinModeFix = false; skinHoldPending = false; skinCharOut = false
                                    skinEndReactAt = 0L; skinHeldTrail = false
                                    val th = flickThresholds()
                                    renderer.resetSkinshipDragFx()   // EX675 ④：resetDrag 仅新 DOWN（清上次未淡完的拖尾/粒子）
                                    renderer.flatFlickDown(z, pd[0], pd[1], th[0], th[1])
                                    val gen = ++skinHoldGen
                                    ui.postDelayed({
                                        if (gen == skinHoldGen && skinTouchZone == z && !skinReacting) {
                                            if (skinModeFix) {
                                                log("skinship: hold 300f → swipe react " + z + " (modeFix)")
                                                fireSkinHoldKick(z, skinTouchCurX, skinTouchCurY)
                                            } else {
                                                // PC 11189-11250：_kickReaction 在 modeFix 分支才处理 → 未移动先挂起，modeFix 后触发（areaKeepCt≥300 已满）
                                                skinHoldPending = true
                                                log("skinship: hold 300f reached but !modeFix → kick pending (PC 11189-11250)")
                                            }
                                        }
                                    }, 5000)
                                }
                            }
                        }
                        // EX397：LOAD/SAVE 面板开着时**不要**走标题的"离开 CONTINUE 就收子层"逻辑 ——
                        // 面板叠在标题上（titleState 仍是 menu），按面板任何位置都会被这里判成"离开"，
                        // 于是"进 LOAD → 退出，CONTINUE 被收起来"（用户第 4 条）。
                        if (renderer.titleStateName() == "menu" && !renderer.saveLoadOpen()) {
                            val p = renderer.screenToStage(e.x, e.y)
                            if (renderer.isSubOpen()) {
                                // CONTINUE 子层：指针离开「CONTINUE ∪ 子层」就收起；
                                // 这一下不再派发（原版是「离开即收」，不是「离开顺带按下别的项」）
                                if (!renderer.inContinueOrSub(p[0], p[1])) {
                                    renderer.collapseSubMenu(); swallowUp = true
                                    view.requestRender()
                                    log("submenu: leave → collapse")
                                } else {
                                    // 按到哪个按钮就把粉条挪过去（normal2 的 cursor 两帧 = param 0/1）
                                    renderer.subMenuHit(p[0], p[1])?.let {
                                        renderer.setSubSel(if (it == "quick load") 1 else 0)
                                        view.requestRender()
                                    }
                                }
                            } else {
                                val h = renderer.titleHit(p[0], p[1])?.trim()
                                if (h != null && (h in setOf("new game", "continue", "extra", "config", "help") || h.startsWith("base"))) {
                                    renderer.setHover(h)
                                    // EX371：两段式模式下**按下不能先挪粉条** —— 否则 tapTitle 里判
                                    // "idx != 当前焦点"永远不成立（实测 cur 被这里提前改成了目标项）。
                                    if (!twoTapMode) renderer.setTitleParam(titleParamOf(h))
                                }
                            }
                        }
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        // EX503（用户：「系统菜单的选项选中态做一下」）：手指在菜单上滑动 = 改选中行（select=2）
                        if (renderer.sysMenuOpen() && !renderer.titlePanelOpen() && !renderer.saveLoadOpen()) {
                            val pdm = renderer.screenToStage(e.x, e.y)
                            val si = renderer.sysMenuSelIndex(pdm[0], pdm[1])
                            if (si >= 0) { if (renderer.setSysMenuSel(si)) extraSe("cursor", "sysmenu 聚焦 #" + si); pacerKick(); view.requestRender() }
                        }
                        // EX452：回想面板 —— 上下拖动翻历史（每 24 舞台 px 滚一行）
                        if (renderer.backlogOpen()) {
                            if (renderer.backlogInputLocked()) return@setOnTouchListener true
                            val pd = renderer.screenToStage(e.x, e.y)
                            if (backlogSliderDrag) {
                                renderer.backlogSliderTo(pd[1])
                                pacerKick(); view.requestRender()
                                return@setOnTouchListener true
                            }
                            // EX493：PC 把**手指位移**直接累加到 m_top（override.nut:625-671 `m_swipescr`），
                            // 所以这里按舞台 px 滚动，不再"每 24px 滚一行"（旧版的整数行滚动是自造的）。
                            // 手指**向下**（pd[1] 变大）为正 ⇒ 列表跟着手指走（PC m_swipescr 同口径）
                            val dy = pd[1] - backlogTouchY
                            if (Math.abs(dy) >= 1f) {
                                renderer.backlogScrollBy(dy)
                                backlogTouchY = pd[1]
                                // EX495：速度 = 位移 / 真实经过帧数（手指快速甩时用于惯性）
                                val now2 = SystemClock.uptimeMillis()
                                val dfr = ((now2 - backlogMoveMs) / 16.667f).coerceIn(1f, 6f)
                                backlogVel = dy / dfr
                                backlogMoveMs = now2
                                if (Math.abs(pd[1] - backlogY0) > 6f) {
                                    if (!backlogDragged) renderer.backlogDragBegin()
                                    backlogDragged = true
                                }
                                view.requestRender()
                            }
                            return@setOnTouchListener true
                        }
                        // EX310：CONFIG 滑条拖动 —— 实时跟手（同一手势内不再派发点击）
                        if (cfgDrag) {
                            val pd = renderer.screenToStage(e.x, e.y)
                            if (renderer.configSliderMove(pd[0])) {
                                view.requestRender()
                            }
                            return@setOnTouchListener true
                        }
                        // EX278：看 CG 时的缩放/平移（PC MyCGViewFunction：X/Y 缩放 0.1..5.0、方向键平移）
                        if (renderer.extraCgOpen()) {
                            if (e.pointerCount >= 2) {
                                val span = kotlin.math.hypot(
                                    (e.getX(0) - e.getX(1)).toDouble(),
                                    (e.getY(0) - e.getY(1)).toDouble()).toFloat()
                                if (cgPinchSpan <= 0f) cgPinchSpan = span
                                else if (span > 8f) {
                                    renderer.extraCgZoom(span / cgPinchSpan)
                                    cgPinchSpan = span
                                    cgPanned = true
                                    pacerKick()
                                    view.requestRender()
                                }
                                return@setOnTouchListener true
                            }
                            // 从双指回到单指：重建基准，不产生位移
                            if (cgPinchSpan > 0f) { cgPinchSpan = 0f; cgPanX = e.x; cgPanY = e.y; return@setOnTouchListener true }
                            // EX279：只有"图真的比舞台大"才吃手指做平移；
                            // **缩小时图比屏幕小 ⇒ 不拦**，让下面的横甩继续换变体（用户 2026-11-12 要求）。
                            if (renderer.extraCgCanPanX() || renderer.extraCgCanPanY()) {
                                // EX296（用户："放大点击还是不行，感觉点击被识别成滑动了"）：
                                // 以前只要 MOVE 一次就当平移（cgPanned=true）⇒ 放大后"点一下"因为手指
                                // 抖 1~2 px 就被吞成拖动，复位永远触发不了。现在先过 **slop**：
                                // 累计位移 < CG_PAN_SLOP 时既不平移、也不置 cgPanned（保持"点击"身份）。
                                val moved = kotlin.math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()).toFloat()
                                if (!cgPanned && moved < CG_PAN_SLOP) {
                                    cgPanX = e.x; cgPanY = e.y
                                    return@setOnTouchListener true
                                }
                                val st = minOf(view.width / 960f, view.height / 544f).coerceAtLeast(0.0001f)
                                renderer.extraCgPan((e.x - cgPanX) / st, (e.y - cgPanY) / st)
                                cgPanX = e.x; cgPanY = e.y
                                cgPanned = true
                                pacerKick()
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                        }
                        // EX667 ①：反应中按下的那次手势 → MOVE 全程吞掉（不进入下面的 flick/petting/拖尾/角色/相机拖动分支；PC 11300 不设 touchName/base）
                        if (skinReactConsumed) return@setOnTouchListener true
                        if (skinDownOnClose) return@setOnTouchListener true
                        // #5 单指上下拖：竖直位移占主导就当成平移（不要求先命中身体分区）
                        // 2026-11-09（用户要求）：换装面板**开着或正在开/合**都不许拖人物
                        // 2026-11-09（交叉检查 N-3/N-4）：`skinDownOnClose` 在 WebView 这条路是死代码（退出键
                        // 在 DOWN 就 return 了，GL 永远收不到），所以按在**任何 UI**上都不许拖：
                        // 退出键 / R / L / 15 格 / 好感度脸 —— 统一用 skinDownOnUi。
                        // EX665：人物起手（skinOnChar）→ flick 拉伸 + 抚摸拖尾，不移动相机（背景起手仍走下面的相机拖动）
                        if (renderer.skinshipOpen() && skinOnChar && !skinDownOnClose && !skinDownOnUi && !skinTouchInvalid) {
                            val pdF = renderer.screenToStage(e.x, e.y)
                            skinTouchCurX = pdF[0]; skinTouchCurY = pdF[1]
                            val nowF = SystemClock.uptimeMillis()
                            val zNow = renderer.skinshipCharacterZone(pdF[0], pdF[1])
                            // PC 11173-11187：离开同区累计 30 帧(≈500ms) → touchName=null / isTracking=false（出区后本次触摸不再恢复）
                            // EX674（R37 ③ 更正）：出区判定加定时器（手指停在区外无 MOVE 也到点触发）；0–0.5s 每帧仍 setCoord(当前手指) → 拖尾跟手发环（PC 同）
                            val inZone = (zNow != null && zNow == skinTouchZone)
                            if (!inZone) {
                                if (skinPetOutAt == 0L) {
                                    skinPetOutAt = nowF
                                    ui.removeCallbacks(skinPetOutRun)
                                    ui.postDelayed(skinPetOutRun, skinPetOutThreshMs)
                                }
                                skinPetOutMs = nowF - skinPetOutAt
                                if (skinPetOutMs >= skinPetOutThreshMs && !skinCharOut) {
                                    skinCharOut = true
                                    skinPetting = false
                                    skinHeldTrail = false
                                    renderer.stopSkinshipDragFx(false)   // EX675 ④：出区 30f 只停发射；旧拖尾环自然淡出
                                    renderer.flatFlickUp()
                                    skinModeFix = false
                                    skinHoldPending = false
                                    skinHoldGen++
                                    log("skinship: left char 30f (MOVE " + skinPetOutMs + "ms) → touchName=null; isTracking=0; stopSkinshipDragFx; flatFlickUp; modeFix=0; skinHoldGen++ (cancel hold/kick) z=" + (zNow ?: "null") + " lastIn=(" + skinLastInX.toInt() + "," + skinLastInY.toInt() + ")")
                                }
                            } else {
                                skinPetOutAt = 0L; skinPetOutMs = 0L
                                ui.removeCallbacks(skinPetOutRun)
                                skinLastInX = pdF[0]; skinLastInY = pdF[1]
                            }
                            if (!skinCharOut) {
                                // R22：PC 11202-11206：反应中（isReaction）在 posSampler.setSample 之前 return → 不更新追踪位置（flick 冻结，delay 继续收敛到上次采样）
                                // EX674 更正（Lead/pc-fx-analyst 逐行核 override 11200/11226/11227）：出区 0–29f（areaOutCt<30）每帧仍执行
                                // motSwEff.setCoord(_pos) / posSampler.setSample(_pos) → **出区后继续跟当前手指坐标（跟手）**，直到 30f 隐藏停发；
                                // 出区期间只是不累计 areaKeepCt / 不置 kick（kick 只在同区 else 分支）。
                                if (!skinReacting) renderer.flatFlickMove(pdF[0], pdF[1])
                                if (renderer.flatFlickModeFixNow()) skinModeFix = true
                                if (inZone && skinHoldPending && skinModeFix && !skinReacting && skinTouchZone != null) {
                                    log("skinship: hold 300f pending → kick at modeFix " + skinTouchZone)
                                    fireSkinHoldKick(skinTouchZone ?: "", skinTouchCurX, skinTouchCurY)
                                }
                                // EX665（PC 11237）：swipe_effect 拖尾只在 modeFix 后启动（长按不动不发射）；之后跟手
                                // EX674：出区 0–0.5s 仍跟手发（skinCharOut 后由定时器/30f 停发并隐藏）
                                if (skinModeFix && skinPetting && !skinReacting) {
                                    renderer.skinshipDragFx(pdF[0], pdF[1])
                                }
                            }
                            // EX665 P1（PC 11202-11218）：按住且反应已出；文本/语音结束后 endReactWait 40f(≈667ms) → endReaction + motSwEff.play("swipe_effect") 跟手
                            if (skinReacting && !skinCharOut && skinFukiDoneAt > 0L && nowF >= skinFukiDoneAt) {
                                if (skinEndReactAt == 0L) {
                                    skinEndReactAt = nowF
                                    log("skinship: held endReactWait 40f start (text/voice done; wait 683ms=41f; PC 11210-11214)")
                                } else if (nowF - skinEndReactAt >= 683L) {   // PC endReactWaitCt > 40 → 41f≈683ms
                                    skinEndReactAt = 0L
                                    endSkinReaction("held40f")
                                    skinHeldTrail = true
                                    skinPetting = false
                                    renderer.flatFlickResetBase(pdF[0], pdF[1])   // PC 11217 baseTouchPos=_pos（flick 从当前位置重新起算）
                                    log("skinship: held endReactWait 40f expired → endReaction + swipe_effect (motSwEff.play(swipe_effect), baseTouchPos=pos) at " + pdF[0].toInt() + "," + pdF[1].toInt())
                                }
                            } else if (!skinReacting && skinEndReactAt != 0L) {
                                skinEndReactAt = 0L
                            }
                            if (skinHeldTrail && !skinReacting && !skinCharOut) {
                                // PC：endReaction 后 motSwEff.play("swipe_effect") 循环、跟手（拖尾/环 发射器）；EX674 出区 0–0.5s 仍跟手
                                renderer.skinshipDragFx(pdF[0], pdF[1])
                            }
                            if (skinReacting) { skinPetting = false; renderer.stopSkinshipDragFx() }
                            return@setOnTouchListener true
                        }
                        if (renderer.skinshipOpen() && !skinDragging && !renderer.skinshipCostumeBusy() &&
                            !skinDownOnClose && !skinDownOnUi) {
                            val dy0 = e.y - downY
                            val dx0 = e.x - downX
                            // EX179：18px 太灵敏 —— 手指抖一下就被判成拖动（会把点按/长按都吞掉）
                            // 2026-11-09：拖动改成 1:1 跟手后，阈值也从 40px 降到 8px ——
                            // 否则手指先走 40px 人物不动，越过阈值那一下会跳。
                            val sincePinch = SystemClock.uptimeMillis() - pinchEndedAt
                            // pinchLatch：捏合期间 + 剩余手指未抬起，一律不拖（用户要求）
                            val wantDrag = kotlin.math.abs(dy0) > 8f || kotlin.math.abs(dx0) > 8f
                            if (wantDrag && (pinchLatch || sincePinch <= 250L) && !pinchLatchLogged) {
                                pinchLatchLogged = true
                                log("skinship: drag blocked (multitouch/pinch)")
                            }
                            if (wantDrag && !pinchLatch && sincePinch > 250L) {
                                skinDragging = true
                                // 进入拖动这一帧就用**当前指针位置**建基准（不再回推到 downX/downY，
                                // 否则前 8px 阈值之前的位移会一次性补上）
                                skinDragLastX = e.x
                                skinDragLastY = e.y
                                skinDragRebase = false
                                // 18d-2b：flatroom 拖拽走 flat 相机（隐藏 WebView 收不到触摸，不转 __dyn.dragChar/beginDrag）
                                if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
                                    renderer.flatDragBegin()
                                    flatDragLogN = 0; flatDragTotX = 0f; flatDragTotY = 0f
                                    log("flatroom: drag start " + dy0.toInt() + " (non-character; flat camera; hidden WebView pointer skipped)")
                                } else {
                                    try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.cancelFlick && __dyn.cancelFlick()", null) } catch (t3: Throwable) {}
                                    // 页面侧建立拖动基准（--ei draglimit 2 的包围盒保底要用）
                                    try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.beginDrag && __dyn.beginDrag()", null) } catch (t4: Throwable) {}
                                    log("skinship: drag start " + dy0.toInt())
                                }
                            }
                        }
                        if (renderer.skinshipOpen() && skinDragging) {
                            // 换手/刚进拖动后的第一帧：只重建基准，不产生位移
                            if (skinDragRebase) {
                                skinDragRebase = false
                                skinDragLastX = e.x
                                skinDragLastY = e.y
                                return@setOnTouchListener true
                            }
                            val ddx = (e.x - skinDragLastX) / skinWebDpr
                            val ddy = (e.y - skinDragLastY) / skinWebDpr
                            skinDragLastX = e.x
                            skinDragLastY = e.y
                            val pdFx = renderer.screenToStage(e.x, e.y)
                            // EX253：抚摸拖尾 —— 只有"从角色身上开始"的这次触摸才有；
                            // 离开任意部位连续 500ms 永久停（本次触摸不恢复）；5s 长按转对话时也让位。
                            if (skinPetting) {
                                if (skinReacting) {
                                    skinPetting = false
                                    renderer.stopSkinshipDragFx()
                                    log("skinship: petting off (hold → fuki)")
                                } else {
                                    val zNow = renderer.skinshipCharacterZone(pdFx[0], pdFx[1])
                                    if (zNow == null) {
                                        val now2 = SystemClock.uptimeMillis()
                                        if (skinPetOutAt == 0L) skinPetOutAt = now2
                                        skinPetOutMs = now2 - skinPetOutAt
                                        if (skinPetOutMs >= 500L) {
                                            skinPetting = false
                                            renderer.stopSkinshipDragFx()
                                            log("skinship: petting off (left character 30f)")
                                        }
                                    } else {
                                        skinPetOutAt = 0L
                                        skinPetOutMs = 0L
                                    }
                                    // 离开判定是 30 帧（0.5s）：这段时间里继续发射，粒子自然拖完
                                    if (skinPetting) renderer.skinshipDragFx(pdFx[0], pdFx[1])
                                }
                            }
                            // 方案 A：从角色起手的触摸只抚摸、不移动角色（PC 的人物由键盘移动，不跟手）
                            if (skinOnChar) return@setOnTouchListener true
                            // 18d-2b：flatroom 拖拽 → flat 相机（charDx/charDy CSS px 口径同页面 dragChar：夹取 + 实际生效位移推背景）
                            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
                                val off = renderer.flatDragBy(ddx, ddy)
                                val axF = off[0]; val ayF = off[1]
                                if (axF != 0f || ayF != 0f) renderer.addSkinshipPan(axF * 0.17f, ayF * 0.16f)
                                flatDragLogN++; flatDragTotX += ddx; flatDragTotY += ddy
                                if (flatDragLogN % 8 == 0) {
                                    val pos = renderer.flatDragPos()
                                    log("flatroom: drag dx=" + "%.1f".format(ddx) + "," + "%.1f".format(ddy) +
                                        " act=" + "%.1f".format(axF) + "," + "%.1f".format(ayF) +
                                        " off=" + "%.1f".format(pos[0]) + "," + "%.1f".format(pos[1]) + " (CSS px, draglimit=" + dragLimitMode + ")")
                                }
                                return@setOnTouchListener true
                            }
                            // EX179：先让页面夹取，再按**实际生效的位移**推背景（角色顶到边界后背景就不再跑）
                            // EX253：--ei dragms N 时把位移攒起来按时间合并下发（给页面留出 style/paint 时间；
                            // 默认 0 = 保持每帧下发）
                            dragPendX += ddx
                            dragPendY += ddy
                            val nowJs = SystemClock.uptimeMillis()
                            if (dragMs > 0 && nowJs - dragLastJsMs < dragMs) {
                                return@setOnTouchListener true
                            }
                            val sxJs = dragPendX
                            val syJs = dragPendY
                            dragPendX = 0f
                            dragPendY = 0f
                            dragLastJsMs = nowJs
                            try {
                                skinWeb?.evaluateJavascript(
                                    "(window.__dyn && __dyn.dragChar) ? __dyn.dragChar(" + sxJs + "," + syJs + ") : null"
                                ) { js ->
                                    try {
                                        val raw = js?.trim()?.trim('"')
                                        val a = raw?.takeIf { it.startsWith("[") }?.let { org.json.JSONArray(it) }
                                        if (a != null && a.length() >= 2) {
                                            val ax = a.getDouble(0).toFloat()
                                            val ay = a.getDouble(1).toFloat()
                                            if (ax != 0f || ay != 0f) {
                                                renderer.addSkinshipPan(ax * 0.17f, ay * 0.16f)
                                                // 2026-11-09（交叉检查 N-7）：8 区命中用的模型变换以前要等
                                                // 拖动结束后 150ms 才重取 ⇒ 拖完立刻点会用旧 cx/cy 反解、判错部位。
                                                // 这里按这次实际生效的位移（CSS px × dpr = canvas px）即时平移。
                                                renderer.nudgeSkinshipModelTransform(ax * skinWebDpr, ay * skinWebDpr)
                                            }
                                        }
                                    } catch (t3: Throwable) { }
                                }
                            } catch (t2: Throwable) {}
                            // EX177（A5 改）：单指拖动 = 直接四向移动角色（PC islaMoveKey 的触屏等价）
                            return@setOnTouchListener true
                        }
                        // PC 11173-11184：离开命中区连续 30 帧（≈500ms）就取消这次触摸，松手不再触发
                        if (renderer.skinshipOpen() && skinTouchZone != null) {
                            val pm = renderer.screenToStage(e.x, e.y)
                            val z2 = renderer.skinshipCharacterZone(pm[0], pm[1])
                            if (z2 != skinTouchZone) {
                                val now = SystemClock.uptimeMillis()
                                if (skinTouchOutAt == 0L) skinTouchOutAt = now
                                skinTouchOutMs = now - skinTouchOutAt
                                if (skinTouchOutMs >= 500L) {
                                    log("skinship: left zone 30f → cancel touch")
                                    skinTouchZone = null
                                    skinHoldGen++
                                }
                            } else {
                                skinTouchOutAt = 0L; skinTouchOutMs = 0L
                            }
                        }
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        ui.removeCallbacks(longPressSkip)
                        if (skipHeld) { skipHeld = false; skipMode = false }
                        // EX661：手势取消 → 本次房间手势结束（swallowUp 留给下次 DOWN 清）
                        roomTouchActive = false
                        // 手势被系统取消：清状态、停发射，不抽台词/不播反应
                        cgPinchSpan = 0f; cgPanned = false
                        // Round6：webdefer 下 onScaleBegin 会把 pinchLatch 置 true；GL 层也要在 UP/CANCEL 复位（原先只有 WebView 监听器复位 → 拖拽被永久锁）
                        pinchLatch = false
                        pinchLatchLogged = false
                        // Round7：GL 层长按退出被取消 → 取消计时 + 复位环
                        if (closeHolding) {
                            closeHolding = false
                            closeHoldRunnable?.let { ui.removeCallbacks(it) }
                            closeHoldRunnable = null
                            renderer.cancelSkinshipClose()
                            log("skinship: close hold cancel (GL; cancel)")
                        }
                        skinDragging = false
                        skinPetting = false
                        skinOnChar = false
                        skinTouchZone = null
                        skinReactConsumed = false
                        skinHoldGen++
                        ui.removeCallbacks(skinPetOutRun)
                        skinPetOutAt = 0L; skinPetOutMs = 0L
                        renderer.stopSkinshipDragFx(false)   // EX675 ④：CANCEL 只停发射，已有拖尾环自然淡出
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        // EX661：本次手势结束（若刚才 closeSkinship 触发了长按退出，下面 swallowUp 会先吃掉这次 UP，不会落到标题 tapAt）
                        roomTouchActive = false
                        // Round6：GL 层 UP 也复位捏合闩（webdefer 下无 WebView 监听器；否则 pinchLatch 永真 → 拖拽被锁）
                        pinchLatch = false
                        pinchLatchLogged = false
                        // EX336：长按引导条 —— 松手时如果已经触发过，就吃掉这次点击
                        cfgHold?.let { ui.removeCallbacks(it); cfgHold = null }
                        if (cfgHoldFired) { cfgHoldFired = false; return@setOnTouchListener true }
                        // EX310：滑条拖动结束 —— 这一下不再当点击派发
                        if (cfgDrag) {
                            cfgDrag = false
                            renderer.configSliderUp()
                            view.requestRender()
                            return@setOnTouchListener true
                        }
                        ui.removeCallbacks(longPressSkip)
                        if (skipHeld) { skipHeld = false; skipMode = false; syncBadges(); pacerKick(); view.requestRender(); log("longpress → skip off") }
                        if (swallowUp) { swallowUp = false; return@setOnTouchListener true }
                        // EX667 ①：反应中按下那次手势的 UP → 吞掉（不抽 fuki / 不 release / 不 tap；松手后下一次按正常）
                        if (skinReactConsumed) {
                            skinReactConsumed = false
                            skinTouchZone = null
                            skinHoldGen++
                            log("skinship: reaction-consumed touch UP swallowed (no fuki/release/tap; PC 11300)")
                            return@setOnTouchListener true
                        }
                        // EX493：回想面板里点一行 = 选中它 + 重播那一句的语音（PC `chkInput` 的释放分支）。
                        // 没拖过才算"点"（PC 用 holdflag/touchtime 判，这里用 6 舞台 px 的位移门槛）。
                        if (renderer.backlogOpen()) {
                            if (renderer.backlogInputLocked()) { backlogDragged = false; renderer.backlogDragEnd(0f); return@setOnTouchListener true }
                                if (backlogSliderDrag) {
                                    backlogSliderDrag = false
                                    renderer.backlogSliderDragEnd()
                                pacerKick(); view.requestRender()
                                return@setOnTouchListener true
                            }
                            // EX495：松手 —— 拖动过就交给惯性（PC FLICK_RELEASE_DECAY 0.95）
                            if (backlogDragged) {
                                backlogDragged = false
                                renderer.backlogDragEnd(backlogVel)
                                pacerKick(); view.requestRender()
                                return@setOnTouchListener true
                            }
                            val pb = renderer.screenToStage(e.x, e.y)
                            // EX495：「播放」按钮优先（PC 的 bt_voice 是独立按钮）
                            if (renderer.backlogVoiceHit(pb[0], pb[1])) {
                                val vi = renderer.backlogSelIndex()
                                val vo2 = renderer.backlogVoiceAt(vi)
                                if (vo2.isNotEmpty()) replayVoice(vo2)
                                log("backlog voice btn: row=" + vi + " voice=" + vo2)
                                pacerKick(); view.requestRender()
                                return@setOnTouchListener true
                            }
                            if (!backlogDragged) {
                                val idx = renderer.backlogTapAt(pb[0], pb[1])
                                if (idx >= 0) {
                                    val vo = renderer.backlogVoiceAt(idx)
                                    if (vo.isNotEmpty()) replayVoice(vo)
                                    log("backlog tap: row=" + idx + " stage=" + pb[0].toInt() + "," + pb[1].toInt() +
                                        " voice=" + (if (vo.isEmpty()) "-" else vo))
                                    // EX542（用户 2026-11-22 更正）：「PC 没有跳回功能，回想里点击就是播语音」
                                    // ⇒ EX541 的 bljump 分支已删除，别再加回来。
                                    pacerKick()
                                    view.requestRender()
                                } else {
                                    log("backlog tap miss: stage=" + pb[0].toInt() + "," + pb[1].toInt())
                                }
                            }
                            return@setOnTouchListener true
                        }
                        // EX278：这次手势松开前做过 CG 缩放/平移 ⇒ 不当点击（不关闭、不翻变体）
                        if (cgPanned) {
                            cgPanned = false; cgPinchSpan = 0f
                            view.requestRender()
                            log("extra: cg zoom/pan end（scale=" + renderer.extraCgScaleText() + "）")
                            return@setOnTouchListener true
                        }
                        cgPinchSpan = 0f
                        // ① アイラの部屋：PC checkInputTouch 的松手分支（override.nut:11256-11286）
                        //    同区松手 → 位移 > 5px×zoom 判 swipe(act=1)，否则 tap(act=0)；不同区/已取消 → 什么都不做。
                        if (renderer.skinshipOpen()) {
                            // Round7：GL 层长按退出（webdefer/隐藏 WebView）——松手早于 closeHoldMs 则取消计时 + 复位环
                            if (closeHolding) {
                                closeHolding = false
                                closeHoldRunnable?.let { ui.removeCallbacks(it) }
                                closeHoldRunnable = null
                                renderer.cancelSkinshipClose()
                                log("skinship: close hold cancel (GL; released before " + closeHoldMs + "ms)")
                            }
                            if (skinDownOnClose) { skinDownOnClose = false; skinTouchZone = null; return@setOnTouchListener true }
                            // 2026-11-09（交叉检查 N-2）：多指期间换过手 ⇒ 这次触摸作废。
                            // 以前松手时用“第一根手指的按下点”算位移，撤掉 A 后剩下的 B 离它很远，
                            // 会被判成 swipe(act=1) ⇒ 触发整段甩动反应 + 粒子 —— 用户看到的就是“人物动了一下”。
                            if (skinTouchInvalid) {
                                skinTouchInvalid = false
                                skinTouchZone = null
                                skinHoldGen++
                                log("skinship: touch cancelled (multi-touch handover)")
                                return@setOnTouchListener true
                            }
                            val pb = renderer.screenToStage(e.x, e.y)
                            val zDown = skinTouchZone
                            // EX665：人物起手松手（PC 11256-11286）：同区 → modeFix ? lotReaction(1)+swipe_release_effect : lotReaction(0)；
                            // 不同区 → 不 fuki、隐藏 effect；清 touchName/isTracking（flick release 后权重衰减到 0）
                            if (skinOnChar) {
                                val pb2 = renderer.screenToStage(e.x, e.y)
                                val zUp2 = if (skinCharOut) null else renderer.skinshipCharacterZone(pb2[0], pb2[1])
                                val modeFix = skinModeFix
                                // EX675 ④：出区/不同区松手 → 只停发射，旧拖尾环自然淡出；同区松手 → 清拖尾（release 接管，PC motSwEff 切 release）
                                val outUp = skinCharOut || zDown == null || zUp2 != zDown
                                renderer.flatFlickUp()
                                skinOnChar = false; skinPetting = false; skinModeFix = false; skinHoldPending = false; skinCharOut = false
                                skinHeldTrail = false; skinEndReactAt = 0L
                                skinTouchZone = null
                                skinHoldGen++
                                ui.removeCallbacks(skinPetOutRun)
                                skinPetOutAt = 0L; skinPetOutMs = 0L
                                renderer.stopSkinshipDragFx(!outUp)
                                if (zDown != null && zUp2 == zDown) {
                                    val act = if (modeFix) 1 else 0
                                    if (modeFix && skinReacting) {
                                        // PC 11263-11273：同区松手 && isModeFix && isReaction → 不抽新台词、不播 release（反应保持到它自己收尾）
                                        log("skinship: release while isReaction && modeFix → no fuki/no release (PC 11263-11273) " + zDown)
                                    } else {
                                        if (!renderer.skinshipIsCostume()) {
                                            showSkinshipFuki(intent?.getStringExtra("fukizone")?.takeIf { it.isNotEmpty() } ?: zDown, skinTouchDownX, skinTouchDownY, act)
                                        }
                                        if (modeFix) {
                                            // PC：release 同区 && isModeFix && !isReaction → lotReaction(1)+swipe_release_effect
                                            renderer.startSkinshipSwipeFx(pb2[0], pb2[1])
                                        }
                                    }
                                    if (reactMicroOn) renderer.playSkinshipReaction(if (zDown.startsWith("arm")) "arm" else if (zDown == "legs") "body" else zDown)
                                    if (USE_WEBGL_CHARACTER && act == 0) {
                                        try {
                                            skinWeb?.evaluateJavascript(
                                                "window.__native && __native.touch(" + (e.x / skinWebDpr) + "," + (e.y / skinWebDpr) + ")",
                                                null)
                                        } catch (t: Throwable) {}
                                    }
                                    log("skinship: " + (if (modeFix) "swipe" else "tap") + " " + zDown + " d=" + (pb2[0] - skinTouchDownX).toInt() + "," + (pb2[1] - skinTouchDownY).toInt() + " modeFix=" + (if (modeFix) 1 else 0) + " (PC: release act=isModeFix; flick stretch)")
                                } else {
                                    log("skinship: release outside zone (down=" + zDown + " up=" + zUp2 + "; no fuki/effect)")
                                }
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                            if (skinDragging) {
                                // PC：抚摸中松手且还在人物上 ⇒ lotReaction(1) + swipe_release_effect
                                if (skinPetting && renderer.skinshipCharacterZone(pb[0], pb[1]) != null) {
                                    renderer.startSkinshipSwipeFx(pb[0], pb[1])
                                }
                                skinDragging = false
                                skinTouchZone = null
                                skinHoldGen++
                                skinPetting = false
                                skinOnChar = false
                                ui.removeCallbacks(skinPetOutRun)
                                skinPetOutAt = 0L; skinPetOutMs = 0L
                                renderer.stopSkinshipDragFx()
                                // 2026-11-10（用户）：拖动结束不播任何额外特效（甩动爆炸已取消）。
                                log("skinship: drag end")
                                if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
                                    val pos = renderer.flatDragPos()
                                    log("flatroom: drag end off=" + "%.1f".format(pos[0]) + "," + "%.1f".format(pos[1]) +
                                        " (req " + "%.1f".format(flatDragTotX) + "," + "%.1f".format(flatDragTotY) + " css px in " + flatDragLogN +
                                        " moves; hit transform=flat eff; bgOfsY native pan)")
                                } else {
                                    // 2026-11-09：拖完 coord 变了 —— 8 区命中用的模型变换必须重取，
                                    // 否则下一次点按会用拖动前的旧 cx/cy 反解，越拖越点不准。
                                    skinWeb?.let { wv -> ui.postDelayed({ if (inSkinship) pollSkinWebBounds(wv, 0) }, 150) }
                                }
                                return@setOnTouchListener true
                            }
                            skinHoldGen++
                            // 收尾体检 B：从 UI 上起手、滑到身体再松手时不该判定为点击/甩动
                            // EX301（A6-A）：用**按下时**那张掩膜判"是不是点在角色旁边的空隙上"。
                            // 掩膜没取到（-1）就保持旧行为 —— 绝不因为一次取图失败把反应吞掉。
                            // 18d-2a：flatroom 无页面掩膜 → -1（不按空隙拒绝；由 flat 8 区+最近区判定）
                            val downAlpha = if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) -1 else skinMaskAlphaAt(skinDownPx, skinDownPy)
                            val onGap = downAlpha in 0..SKIN_MASK_MIN
                            if (onGap && skinMaskDbg++ < 8) {
                                log("skinship: 点空隙 (alpha=" + downAlpha + " mask " +
                                    skinMaskW + "x" + skinMaskH + ") → 不抽台词")
                            }
                            if (zDown != null && !skinDownOnUi && !onGap) {
                                val zUp = renderer.skinshipCharacterZone(pb[0], pb[1])
                                if (zUp == zDown) {
                                    val dx = pb[0] - skinTouchDownX
                                    val dy = pb[1] - skinTouchDownY
                                    // PC PosSampler：mSqrMvDist = 5px² × zoom（PC 用鼠标，4~10 屏幕 px 就够）
                                    // 2026-11-11（EX243）：触屏用同一口径会把"手抖的点按"判成甩动
                                    // （实测 10 设备px 的微滑就 act=1 → 再叠 3 个环 = 6 环）。
                                    // 这里加设备滑差：阈值至少 12 设备px（≈5.8 舞台px@2000×1200）。
                                    val stPerDev = minOf(view.width / 960f, view.height / 544f)
                                        .coerceAtLeast(0.0001f)
                                    val th = maxOf(5f * renderer.skinshipCameraScale(), 12f / stPerDev)
                                    val act = if (dx * dx + dy * dy > th * th) 1 else 0
                                    // 换装模式点人物不说话（用户 2026-11-12；PC 换装页本来就没有触摸台词）
                                    if (!renderer.skinshipIsCostume()) {
                                        // task-50 ⑥ 调试：--es fukizone arm_l/head/arm_r/... 强制 fuki 区（验 @d40/多 diff 用；默认按命中区）
                                        showSkinshipFuki(intent?.getStringExtra("fukizone")?.takeIf { it.isNotEmpty() } ?: zDown, skinTouchDownX, skinTouchDownY, act)
                                    }
                                    if (act == 1) {
                                        // PC 松手：swipe_release_effect —— 三张图从中心向四面八方炸开（用户要求复刻）
                                        renderer.startSkinshipSwipeFx(skinTouchDownX, skinTouchDownY)
                                        if (reactMicroOn) renderer.playSkinshipReaction(if (zDown.startsWith("arm")) "arm" else if (zDown == "legs") "body" else zDown)
                                        log("skinship: swipe " + zDown + " d=" + dx.toInt() + "," + dy.toInt())
                                    } else {
                                        if (reactMicroOn) renderer.playSkinshipReaction(if (zDown.startsWith("arm")) "arm" else if (zDown == "legs") "body" else zDown)
                                        if (USE_WEBGL_CHARACTER) {
                                            try {
                                                skinWeb?.evaluateJavascript(
                                                    "window.__native && __native.touch(" + (e.x / skinWebDpr) + "," + (e.y / skinWebDpr) + ")",
                                                    null)
                                            } catch (t: Throwable) {}
                                        }
                                        // 星屑/圈已在 DOWN 时播过（非 UI 按下），这里不再重复
                                        // EX177：PC 的触摸**不改好感度**（override.nut:11079-11102 只有 ←/→ 会改）——
                                        // 档位只由左上角三张脸决定，删掉移动端自造的「摸一下 +1」
                                        log("skinship: tap " + zDown + " d=" + dx.toInt() + "," + dy.toInt())
                                    }
                                } else {
                                    log("skinship: release outside zone (down=" + zDown + " up=" + zUp + ")")
                                }
                                skinTouchZone = null
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                        }
                        // ①.5 EX338：LOAD/SAVE 面板的横滑翻页（与 EXTRA 的 ALBUM 同一手感：右甩=上一页）
                        if (renderer.saveLoadOpen()) {
                            // EX542（用户：「打开 save/load/quickload 面板时页数有时会加一页」）：
                            // 打开面板的那一下点击，DOWN 发生在面板**出现之前**；面板一开，UP 的位置相对面板
                            // 就是一段"横滑"⇒ 会被当成翻页。判据：手势起点早于面板打开就整段忽略。
                            if (downAt < slOpenAt) return@setOnTouchListener true
                            val a = renderer.screenToStage(downX, downY)
                            val b = renderer.screenToStage(e.x, e.y)
                            // EX381（B1）：手指在面板上移动时同步 6 格的 hover 态（数据里是 2=over）；
                            // 离开格子就回 0。只在面板开着时做，别的界面不受影响。
                            val overSlot = renderer.saveLoadHit(b[0], b[1])
                            // EX384：选中格（selSlot）保持 1，其它按 hover 2 / 0
                            for (i in 0 until 6) {
                                val v = when {
                                    i == selSlot -> 1f
                                    i == overSlot -> 2f
                                    else -> 0f
                                }
                                renderer.setSaveSlotSelect(i, v)
                            }
                            pacerKick()
                            view.requestRender()
                            val hold = holdFramesSince(downAt)
                            val d = renderer.saveLoadSwipe(a[0], a[1], b[0], b[1], hold)
                            if (d != 0) {
                                applyLoadPage(loadPage + d)
                                return@setOnTouchListener true
                            }
                        }
                        // ② EXTRA：先判**甩动/滑动**（脚本只有键盘与手势两条翻页输入；没有 L/R 按钮）
                        // EX279：只有在"水平方向图比屏幕宽"（能平移）时才不判横甩；缩小/1:1 一律照旧换变体
                        if (renderer.extraIsOpen() && !(renderer.extraCgOpen() && renderer.extraCgCanPanX())) {
                            val a = renderer.screenToStage(downX, downY)
                            val b = renderer.screenToStage(e.x, e.y)
                            // 逻辑帧（60/s）—— 脚本 m_touch_count 的口径，见 [holdFramesSince]
                            val hold = holdFramesSince(downAt)
                            val r = renderer.extraSwipe(a[0], a[1], b[0], b[1], hold)
                            if (r != null) {
                                log("extra gesture from " + a[0].toInt() + "," + a[1].toInt() + " to " +
                                        b[0].toInt() + "," + b[1].toInt() + " hold=" + hold + "f → " + r)
                                // 看 CG 时的横甩 = 组内下一个变体（脚本 MyCGViewFunction.next()：只前进、不 wrap）。
                                // EX31：换图**不在这里做** —— extraCgNext() 起的是脚本 next() 的两拍
                                // （旧图 32 帧淡到黑 → 换图 → 新图 32 帧淡入，override.nut:3873-3886），
                                // 交图时机由渲染器在拍A 播完那一帧回调 onCgSwap（见 onCreate 里的挂载）。
                                if (r == "cgnext") {
                                    // 组内下一个变体（脚本 `MyCGViewFunction.next()`，override.nut:3873-3886）。
                                    // **到组内最后一个变体再甩 = 什么都不做**（`extraCgNext()` 返回 null 并打
                                    // `cg next at edge`）—— EX32 删掉了"再甩就翻组"那条路径（用户明确不做）。
                                    val nm = renderer.extraCgNext()
                                    // 64 帧两拍：请求帧的预算按"低帧率也够 64 帧"给（3000ms ⇒ ≥22fps），
                                    // 否则 WHEN_DIRTY 下动画会停在第 N 帧上（掉帧时也不会停在半黑）
                                    if (nm != null) animateFor(3000)
                                }
                                // EX37：右甩 = 组内**上一个**变体（移动端新增，脚本只有 next()）；两拍同上
                                if (r == "cgprev") {
                                    val nm = renderer.extraCgPrev()
                                    if (nm != null) animateFor(3000)
                                }
                                // 正文页翻篇（`diary/next|prev` 16 帧）：同样要逐帧出图
                                // 正文页翻篇 16 帧：1200ms 的请求帧预算 ⇒ 低到 14fps 也能播满 16 帧
                                if (r.startsWith("diary:")) animateFor(1200)
                                view.requestRender()
                                return@setOnTouchListener true
                            }
                        }
                        // ② 不是手势（位移小）→ 当点击
                        // 先按引擎的"拖动 vs 点击"判据过一遍：`dragdiff = 5`（motionpanel.nut:1111，
                        // 位移 > 5 ⇒ dragstart，抬手不再执行按钮的 `exp`，L1181-1204）。
                        // 这样 CG 上的"拖动"既不会当成单击关掉、也不会误触下一个变体（EX14）。
                        val pa = renderer.screenToStage(downX, downY)
                        val pb = renderer.screenToStage(e.x, e.y)
                        // EX52-①：**左列是按钮区，不是列表** ⇒ 判「点击 vs 拖动」用指尖 slop，
                        // 不用引擎的 dragdiff=5（motionpanel.nut:1111，那是 PC 鼠标判据；1 舞台 px
                        // 在真机上 ≈2 设备 px，轻点常飘 5~12 舞台 px）。实测 EX51：点左列第 2 行、
                        // 手指飘 6.8 舞台 px 就被当成纵向拖动 ⇒ 日志 `ignored:edge`，**容器收不起来**
                        // —— 用户「左列收回不对」。列表区仍用 5（那里要靠它区分点击与滚动）。
                        val dragDiff = if (renderer.extraLeftStripStart(pa[0])) StageRenderer.EXTRA_LEFT_SLOP
                                       else PV_DRAG_DIFF
                        if (Math.abs(pb[0] - pa[0]) > dragDiff || Math.abs(pb[1] - pa[1]) > dragDiff) {
                            log("extra: drag " + Math.abs(pb[0] - pa[0]).toInt() + "/" +
                                    Math.abs(pb[1] - pa[1]).toInt() + "px > " + dragDiff.toInt() +
                                    " → 忽略（不算点击）")
                            return@setOnTouchListener true
                        }
                        // 看 CG 时，点击 = **关闭全屏 CG**（EX14 用户要求）。
                        // 脚本侧只有取消键能关（`pm_extra_cgview` 的 motioninfo: `exit` bind B → `done()`；
                        // `MyCGViewFunction.MainLoop` L3820-3833 里触摸是 `next()`），
                        // 所以"点一下关闭"是移动端新增交互，但复用 `done()` 的关闭动画
                        // （fade_out + `cgview/hide`，见 StageRenderer.extraCgTapClose）。
                        if (renderer.extraCgOpen()) {
                            // EX295（用户口径）：点按按状态分派 ——
                            //   1:1（没缩放）⇒ 退出；缩小 ⇒ 复位；放大 ⇒ 复位。
                            // 横甩：图没超出屏幕时切变体（next/prev），超出屏幕时平移图片（见上面 ACTION_MOVE）。
                            if (renderer.extraCgZoomed()) {
                                renderer.extraCgResetView()
                                pacerKick()
                                view.requestRender()
                                log("extra: cg click → 复位缩放/平移（PC initialize()）")
                            } else {
                                renderer.extraCgTapClose()
                                pacerKick()
                                view.requestRender()
                                log("extra: cg click → 关闭（done(): fade_out + hide 31f）")
                            }
                            return@setOnTouchListener true
                        }
                        // EX560：菜单行在 DOWN 里派发过 ⇒ 同手势的 UP 不再进 tapAt（否则刚打开的面板被立刻关闭）
                        if (skipNextUp) skipNextUp = false else tapAt(e.x, e.y)
                    }
                }
                true
            }
            // 插了鼠标时「指针离开」是真 hover：同样收起子层
            setOnHoverListener { _, ev ->
                if (ev.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE &&
                    renderer.titleStateName() == "menu" && renderer.isSubOpen()) {
                    val p = renderer.screenToStage(ev.x, ev.y)
                    if (!renderer.inContinueOrSub(p[0], p[1])) {
                        renderer.collapseSubMenu(); view.requestRender()
                        log("submenu: hover leave → collapse")
                    }
                }
                true
            }
            // 长按清档：以前是「一碰就清」，测试时很容易误触把进度和标志一起抹掉 ⇒ 先确认
            setOnLongClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("清除当前进度？")
                    .setMessage("只清当前进度位置与本局分支标志，保留图鉴/EXTRA 解锁与 save/0000、save/0001 里的存档文件。")
                    .setPositiveButton("清除进度") { _, _ ->
                        getSharedPreferences("save", 0).edit().clear().apply()
                        // 全局属性（readed/sys/medals）保留：它们现在以 save/0000 为准
                        Flow.resetSlot()
                        curBgm = ""
                        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
                        pendingScene = null; pendingLi = -1
                        exitTitleForGame()
                        loadScene("pm00_01.txt|*start")
                    }
                    .setNegativeButton("取消", null)
                    .show()
                true
            }
        }
        playerView = PlayerView(this).apply {
            useController = false
            visibility = View.GONE
            // EX414（用户：「boot 的黑幕还在」）：PlayerView 的 **shutter 默认是黑色** ——
            // 影片一结束、surface 不再出帧，它就把黑底露出来，正好压在 GL 的卡片上，
            // 直到我们 `visibility=GONE` 为止（≈2–3 帧）⇒ 用户看到的那一帧黑就是它。
            // 两条一起做：shutter 透明 + 重置播放器时保留最后一帧（不再回黑）。
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            setKeepContentOnPlayerReset(true)
            isClickable = true
            // EX44：影片铺满"舞台矩形"而不是"窗口减信箱"。RESIZE_MODE_FILL 让画面直接撑满这块
            // 矩形 —— 原版就是这么做的：影片四边形恒为 SCWIDTH×SCHEIGHT = 960×544（savesystem.nut:
            // 3736-3746 的 win 分支 + setZoom(scale)/setCenter(480,272)），与视频自身尺寸无关
            // （PM_MV012 是 960×540，原版照样按 1.0 缩放铺进 960×544 的四边形）。
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            // 点一下 = 停止播放（EX14 用户要求）。两条来源：
            //   · 剧本影片（`playMovie`）：原来就是"点击跳过"，行为不变（[skipMovie]）。
            //   · EXTRA MOVIE 的鉴赏播放（`playBootMovie`）：脚本里 `MyMovieModeFunction.MainLoop`
            //     （override.nut:5196-5199）在播放期间**只同步焦点、不处理输入**；`shutDown()`
            //     （L5242-5251）在播放中直接 return（这就是"播放中取消无效"的出处）。
            //     播放结束那条正规路径是 `thread_movie()`（L5253-5270）。所以移动端"点一下停"= 新增交互，
            //     落地等价于"播放结束"：停片 + 回到 MOVIE 面板（视频层收起即见面板）。
            //
            // ⚠️ 不能用 `setOnClickListener`：普通 View 的 click 判定**不看位移**（只有可滚动容器才用
            // touch slop），所以"拖动"也会被当成单击 —— 实测 `input swipe` 200px 也触发了停播。
            // 这里按引擎的"拖动 vs 点击"判据自己判：`dragdiff = 5`（motionpanel.nut:1111，
            // `abs(dragx-x) > dragdiff` 即 dragstart，抬手不再走按钮的 exp，L1181-1204）。
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        pvDownX = e.x; pvDownY = e.y
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val dx = Math.abs(e.x - pvDownX)
                        val dy = Math.abs(e.y - pvDownY)
                        if (dx <= PV_DRAG_DIFF && dy <= PV_DRAG_DIFF) {
                            // EX44：启动/OP 不可跳过 —— 关口在 skipMovie() 里，这里只记一行日志
                            // EX364（巡检 P2-3）：**面板开着时这一层不能吃点击** ——
                            // 实测 `--ei savepanel 1` 冷启动时 OP 还在播，点覆盖确认的「否」被当成 movie tap，
                            // 结果 cancelDialog + 切标题卡。面板优先，movie 的点击忽略。
                            if (renderer.saveLoadOpen() || renderer.titlePanelOpen() || renderer.skinshipOpen()) {
                                log("extra: movie tap → 面板开着，忽略")
                            } else {
                                if (bootOnEnd != null) log(
                                    if (bootSkippable) "extra: movie tap → 停播（等价 thread_movie 回面板）"
                                    else "boot/op movie: tap → 忽略（不可跳过）")
                                skipMovie()
                            }
                        } else {
                            log("extra: movie drag → 忽略（dx=" + dx.toInt() + " dy=" + dy.toInt() + " > 5）")
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        status = TextView(this).apply { textSize = 10f; setPadding(24, 6, 24, 6) }
        choices = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val root = FrameLayout(this)
        // 16:9 舞台之外（左右/上下信封条）必须是纯黑，不能透出系统壁纸/状态栏底色
        root.setBackgroundColor(Color.BLACK)
        root.addView(view)
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        root.addView(choices, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        autoBtn = Button(this).apply { text = "AUTO"; textSize = 11f; alpha = 0.5f; setOnClickListener { autoMode = !autoMode; autoBtn.alpha = if (autoMode) 1f else 0.5f; scheduleAuto() } }
        skipBtn = Button(this).apply { text = "跳过"; textSize = 11f; alpha = 0.5f; setOnClickListener { skipMode = !skipMode; skipBtn.alpha = if (skipMode) 1f else 0.5f; scheduleAuto() } }
        val logBtn = Button(this).apply { text = "回想"; textSize = 11f; setOnClickListener { showBacklog() } }
        val galBtn = Button(this).apply {
            text = "图鉴"; textSize = 11f
            setOnClickListener { startActivity(android.content.Intent(this@MainActivity, GalleryActivity::class.java)) }
        }
        // EX363：游戏内「存档」按钮 → 原版 pm_saveload 的 SAVE 面板（10 页 × 6 格）。
        // 旧的系统 AlertDialog 降级为调试口：`--ei slotdlg 1`。
        val slotDlg = (intent?.getIntExtra("slotdlg", 0) ?: 0) == 1
        val menuBtn = Button(this).apply {
            text = "存档"; textSize = 11f
            setOnClickListener { if (slotDlg) showSlots() else openSavePanel() }
        }
        // EX364：QUICK SAVE / QUICK LOAD 的游戏内入口（PC 是按键 cmdQuickSave / 快速读档，
        // 写到自动页 save/0001/savedata_10..19，并在 QUICK SAVE 时同步 title0.quickdata）
        val qsBtn = Button(this).apply {
            text = "快存"; textSize = 11f
            setOnClickListener {
                autoSavePc()
                android.widget.Toast.makeText(this@MainActivity, "已快速保存", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val qlBtn = Button(this).apply {
            text = "快读"; textSize = 11f
            setOnClickListener { openQuickLoadPanel() }
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(autoBtn); addView(skipBtn); addView(logBtn); addView(galBtn)
            addView(menuBtn); addView(qsBtn); addView(qlBtn)
        }
        // EX423（用户：「上面一排按钮可以去掉，用右上角一个有颜色按钮打开 PC 按 Del 的界面」）：
        // `bar` 仍保留（AUTO/跳过等状态还在用），但**不再挂到视图上**；右上角只留一个半透明小按钮。
        sysBtn = Button(this).apply {
            text = "≡"
            textSize = 20f
            alpha = 0.35f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(200, 30, 90, 160))
            setOnClickListener { toggleSysMenu() }
            // EX564：长按 ≡ = 尝试打开**厂商游戏助手/游戏空间**（私有入口，逐条探测；失败只记日志）
            setOnLongClickListener {
                val ok = GameAssistantLauncher.openBest(this@MainActivity)
                android.widget.Toast.makeText(
                    this@MainActivity,
                    if (ok != null) "已打开：" + ok else "本机没有可用的游戏助手入口",
                    android.widget.Toast.LENGTH_SHORT).show()
                true
            }
        }
        val sysLp = FrameLayout.LayoutParams(96, 96, Gravity.TOP or Gravity.END)
        root.addView(sysBtn, sysLp)
        root.addView(status)
        setContentView(root)
        rootView = root
        if (renderer.flatViewActive()) {
            // flatview 调试：藏掉叠在 GL 上的系统 View（≡ 按钮 / 状态文字 / 影片层），截图只有 GL 画面
            playerView.visibility = View.GONE
            sysBtn?.visibility = View.GONE
            status.visibility = View.GONE
            choices.visibility = View.GONE
            log("flatview: overlays hidden")
        }
        positionSysBtn()
        // EX566：应用内自助性能模式（不依赖厂商游戏空间）
        PerfMode.enabled = (intent?.getIntExtra("perf", 1) ?: 1) != 0
        PerfMode.apply(this)
        hideSystemBars()
        hasSave = !pendingScene.isNullOrBlank()
        pokeUi()

        // EX399（用户："加上游戏日志，放在之前那个日志的位置"）：**未捕获异常也落 cache/app.log**。
        // 以前只有 Log.i/w/e 会进那个文件；GL 线程崩了（21:07 的 ConcurrentModificationException）
        // 只留在 logcat 的 crash buffer 里，一滚就没了。这里挂全局 handler，写完再交给系统默认处理。
        runCatching {
            val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { th, ex ->
                runCatching {
                    AppLog.crash("Plamemo", "FATAL UNCAUGHT thread=" + th.name +
                        " title=" + renderer.titleStateName() + " panel=" + renderer.titlePanelName() +
                        " sl=" + renderer.saveLoadMode(), ex)
                }
                // EX421（用户：「看门狗能不能在崩溃时用 Android 系统弹窗展示错误日志」）：
                // 系统那个「应用已停止运行」对话框**不允许第三方塞文本**，所以做法是自己起一个外观像系统弹窗的
                // 崩溃页 —— 关键在 `:crash` **独立进程**：主进程随后会被系统杀掉，同进程的 Activity 活不下来。
                // 顺序：先 startActivity（AMS 收下令牌）→ 睡 700 ms 让启动请求被受理 → 再杀自己。
                runCatching {
                    val it = android.content.Intent(this, CrashActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                  android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    startActivity(it)
                }.onFailure { AppLog.e("Plamemo", "crash page 启动失败: " + it) }
                runCatching { android.os.SystemClock.sleep(700) }
                runCatching {
                    // 不要再交给系统默认 handler（那会在 CrashActivity 起来之前把进程连同待启动的 Activity 一起收掉）
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
                runCatching { prevHandler?.uncaughtException(th, ex) }
            }
            log("crash logger installed → " + (AppLog.path ?: "?"))
        }
        // EX422（用户：「下次启动弹窗不要」）：EX420 那个"下次启动再弹"的看门狗**已移除** ——
        // 现在只在崩溃那一刻用 `:crash` 进程里的 CrashActivity 显示（见上面的 handler）。

        val sp = getSharedPreferences("save", 0)
        pendingScene = sp.getString("scene", null)?.takeIf { it.isNotBlank() }
        pendingLi = sp.getInt("li", -1)
        pendingBgm = sp.getString("bgm", "") ?: ""
        // "继续上次"弹窗只在调试构建显示（用户要求：正式包不弹）；上次在游戏中（cleanTitle=false）才保留。
        // 正常回标题/标题退出时 cleanTitle=true，不打扰。调试 extras 下面会关掉这个提示。
        resumePromptPending = debugBuild && pendingScene != null && pendingLi >= 0 && !sp.getBoolean("cleanTitle", true)
        // 调试入口（不影响正常流程）：
        //   adb shell am start -n com.plamemo.player/.MainActivity --es scene "pm01_01.txt|*start" --ei li 47
        // 调试入口（避开 shell 的 | 和 * —— 分两段传）：
        //   adb shell am start -n com.plamemo.player/.MainActivity --es scn pm01_07.txt --es lbl start --ei li 15
        log("extras=" + (intent?.extras?.keySet()?.joinToString(",") ?: "none"))
        intent?.getStringExtra("scn")?.let { s ->
            val lb = intent.getStringExtra("lbl") ?: ""
            pendingScene = s + "|" + (if (lb.isEmpty()) "*start" else "*" + lb)
            pendingLi = intent.getIntExtra("li", -1)
            resumePromptPending = false
        }
        intent?.getStringExtra("scene")?.let { sc ->
            pendingScene = sc
            pendingLi = intent.getIntExtra("li", -1)
            resumePromptPending = false
        }
        fadeOverride = intent?.getIntExtra("fadems", 0) ?: 0
        trOverride = intent?.getIntExtra("trms", 0) ?: 0
        // EX316：构建身份 banner —— 每轮只改这里。**教训（EX364）**：EX360–EX363 只改了文档里的 banner，
        // 代码这行一直是 EX359 ⇒ 日志自称 EX359，而机上跑的是 EX363（差点又把"改了没效果"赖到构建上）。
        // 现在除了版本串，再打一行 **APK 自身大小 + 安装时间**（瞬间可得，不用去 hash 1.5 GB），
        // 与本地包/设备 base.apk 的 MD5 一起构成三方核对。
        log("build EX652 audit-fixes")
        runCatching {
            val src = packageManager.getPackageInfo(packageName, 0).applicationInfo?.sourceDir
            if (src != null) {
                val f = java.io.File(src)
                log("build apk: " + f.length() + "B mtime=" + f.lastModified() + " " + src)
            }
        }
        // 调试：--ei synctex 1 回到「GL 线程同步解码」，用来 A/B 对比卡顿
        renderer.setSyncTex(intent?.getIntExtra("synctex", 0) == 1)
        // ── EX300：occ 通道开关 + 两个手感阈值（**必须放 onCreate**：startBoot 在
        //    `--ei helppanel/extra/skinship` 这些直通入口里根本不执行，放那儿会静默失效）──
        // --ei occ 0：关掉"不透明度走 occ 缓动"（A/B 用，默认开）
        // EX588：逐句巡检模式（自动截图，见 maybeSweep）
        sweepMode = (intent?.getIntExtra("sweep", 0) ?: 0) == 1
        if (sweepMode) {
            sweepDelayMs = (intent?.getIntExtra("swdelay", 1500) ?: 1500).toLong()
            sweepMax = intent?.getIntExtra("swmax", 0) ?: 0
            log("sweep: on delay=" + sweepDelayMs + " max=" + sweepMax)
        }
        com.plamemo.player.occEasingOn = (intent?.getIntExtra("occ", 1) ?: 1) != 0
        // --ei occdbg 1：逐条打印带 occ 的 content 的 f/of/opa（最多 60 条）
        com.plamemo.player.occDbg = (intent?.getIntExtra("occdbg", 0) ?: 0) == 1
        com.plamemo.player.occDbgLeft = 60
        // --ei gridflick N：ALBUM 网格页横扫翻页门槛（舞台 px；默认 60，120 = 脚本原值）
        renderer.setExtraGridFlickPx(intent?.getIntExtra("gridflick", 0) ?: 0)
        // --ei swipetrig N：MUSIC/MEMORY 竖滑滚一行的最小位移（舞台 px；默认 0 = scale/6）
        renderer.setExtraSwipeTriggerPx(intent?.getIntExtra("swipetrig", 0) ?: 0)
        // ── EX303：CONFIG 的值要能**跨进程读回**（以前只有 cfgSink 写，没有读 ⇒ 重启后全回默认）──
        runCatching {
            val spCfg = getSharedPreferences("plamemo_config", MODE_PRIVATE)
            StageRenderer.cfgSource = { k ->
                if (spCfg.contains("cfg." + k)) spCfg.getFloat("cfg." + k, 0f) else null
            }
            StageRenderer.cfgSink = { k, v ->
                spCfg.edit().putFloat("cfg." + k, v).apply()
                applyConfigValue(k, v)
            }
            renderer.configInit()
            val nSaved = renderer.configApplySaved()
            // EX441：**不管有没有读回存档，都要把生效值打回去**。以前只在 nSaved>0 时打，
            // 而全量包没有 `unlocks.json`、`"loadUnlocks"` 那段又 early return ⇒ 一次都不会调
            // `applyConfigValue`，msPerChar / autoWaitMs 永远停在字段默认值上（28ms / 800ms），
            // 与 PC 的 0.6/0.4（20ms / 1200ms）对不上。
            // 迁移：旧版本把 backup 的类型码当档位算，SP 里可能存着 textSpeed=1.0 / autoSpeed=1.0
            // （= 4ms / 200ms，肉眼"瞬显 + 秒切"）。那是 bug 的指纹，直接改回 PC 默认。
            val spMig = getSharedPreferences("plamemo_config", MODE_PRIVATE)
            if (!spMig.getBoolean("mig441", false)) {
                val ts0 = spMig.getFloat("cfg.textSpeed", -1f)
                val as0 = spMig.getFloat("cfg.autoSpeed", -1f)
                if (ts0 == 1.0f && as0 == 1.0f) {
                    spMig.edit().putFloat("cfg.textSpeed", 0.6f).putFloat("cfg.autoSpeed", 0.4f).apply()
                    renderer.setConfigValue("textSpeed", 0.6f)
                    renderer.setConfigValue("autoSpeed", 0.4f)
                    log("config 迁移（EX441）：textSpeed 1.0→0.6 / autoSpeed 1.0→0.4")
                }
                spMig.edit().putBoolean("mig441", true).apply()
            }
            for ((k, v) in renderer.configValues()) applyConfigValue(k, v)
            log("config 载入已保存设置 " + nSaved + " 键（生效 msPerChar=" + setMsPerChar +
                " autoWait=" + autoWaitMs + "）")
        }.onFailure { log("config 载入失败: " + it) }
        // --ei cfgbarfix 0：关掉"选中条实心层拉满盖掉边线"（EX442，A/B 用）
        renderer.cfgBarFix = (intent?.getIntExtra("cfgbarfix", 1) ?: 1) != 0
        renderer.setHelpDbg((intent?.getIntExtra("helpdbg", 0) ?: 0) != 0)
        renderer.setHelpFadeOn((intent?.getIntExtra("helpfade", 1) ?: 1) != 0)
        renderer.screenPanelDbg = (intent?.getIntExtra("paneldbg", 0) ?: 0) == 1
        // EX465：--ei prof 1 → 每 40 帧打一行帧耗时分解（scene/win/panel/post/total）
        renderer.profOn = (intent?.getIntExtra("prof", 0) ?: 0) == 1
        // EX502（用户："加一个绘制输出模式，默认关闭，开启后输出每帧画了什么"）：独立日志 cache/draw.log
        renderer.drawLogOn = (intent?.getIntExtra("drawlog", 0) ?: 0) == 1
        // EX516：`--ei cfghideclip 0` 关掉 CONFIG hide 期间的裁剪窗（A/B 用）
        renderer.cfghideClipOn = (intent?.getIntExtra("cfghideclip", 1) ?: 1) != 0
        // EX538：`--ei snapold 1` 回到系统菜单模糊底板的旧口径（gamma 压暗 + level 拉对比）
        renderer.menuSnapOld = (intent?.getIntExtra("snapold", 0) ?: 0) == 1
        // EX555：boxBlur 半径 A/B（默认横向 1 / 纵向 0；反汇编说纵向是越界读栈）
        intent?.getIntExtra("snapx", -1)?.let { if (it >= 0) renderer.snapRx = it }
        intent?.getIntExtra("snapy", -1)?.let { if (it >= 0) renderer.snapRy = it }
        renderer.snapDump = (intent?.getIntExtra("snapdump", 0) ?: 0) == 1
        renderer.appCtx = this
        // EX540：`--ei badges 1|2` 强制显示 AUTO / SKIP 角标（截图与回归用）
        renderer.badgeForce = intent?.getIntExtra("badges", 0) ?: 0
        // EX522：`--ei syssel N` 强制菜单聚焦行（A/B 引导条）、`--ei chhl 1` 打开自造的选项 hover 高亮
        renderer.choiceHlOn = (intent?.getIntExtra("chhl", 0) ?: 0) == 1
        // EX506：系统菜单底板透明度（0..100；不给 = 用数据 tex#0004 自身的 alpha≈83）
        (intent?.getIntExtra("sysbg", -1) ?: -1).let { if (it >= 0) renderer.sysBgAlpha = it / 100f }
        if (renderer.drawLogOn) AppLog.setDrawLog(true)
        // EX493（用户 2026-11-20 "标题面板其实还按 30fps 跑 → 改"）：默认按 **60fps** 解释帧数。
        // 背景：EX477 加了 --ei panel60 这个"对照开关"，默认 0.5（30fps）；EX478 用用户实测确认 60fps 才对，
        // 但只改了 StageRenderer.kt:682 的成员默认值，本行按 intent 覆盖回 0.5 —— 所以运行时一直是 30fps
        // （CONFIG/show 46 帧被当成 1533ms，应为 767ms）。现在默认 1.0，保留两个对照开关：
        //   --ei panel30 1 → 退回 30fps（复现旧观感）   --ei panel60 1 → 显式 60fps（同默认）
        val panel30 = (intent?.getIntExtra("panel30", 0) ?: 0) == 1
        val panel60 = (intent?.getIntExtra("panel60", 0) ?: 0) == 1
        renderer.panelFpsScale = if (panel30 && !panel60) 0.5f else 1.0f
        renderer.noDraw = (intent?.getIntExtra("nodraw", 0) ?: 0) == 1
        onDemand = (intent?.getIntExtra("ondemand", 0) ?: 0) == 1
        if (onDemand) {
            // 每 5 秒报一次"画了多少/跳过多少"，用来判按需渲染到底省不省
            ui.postDelayed(object : Runnable {
                override fun run() {
                    log("ondemand: rendered=" + pacerRendered + " skipped=" + pacerSkipped)
                    pacerRendered = 0; pacerSkipped = 0
                    ui.postDelayed(this, 5000L)
                }
            }, 5000L)
        }
        // EX452 诊断：--ei blpanel 1 直接开回想面板（不推进剧情）
        if ((intent?.getIntExtra("blpanel", 0) ?: 0) == 1) {
            ui.postDelayed({
                // EX493：诊断数据按 PC 的真实形态给 —— 名字/无名字、有语音/无语音、1~3 行混排，
                // 这样一眼能看出"param = lines+4*名字+8*语音"到底选中了哪一族帧。
                renderer.openBacklog(listOf(
                    Triple("香月", "就算急着找我，也没有人和你组队了。", ""),
                    Triple("", "嗯，的确没有通知……但是那个“组队”是什么意思？", "PMV_A005"),
                    Triple("水柿司", "那个，请问“终端服务”是个啥部门？我第一天上班，什么都不懂，请你多关照。", ""),
                    Triple("アイラ", "……はい。", ""),
                    Triple("香月", "先跟我来，我带你去见部长。", "PMV_A006"),
                    Triple("", "（会议室里已经坐了三个人，桌上摊着厚厚一叠文件，谁都没有抬头。）", ""),
                    Triple("部長", "君が新しい端末サービス課の担当か。座りたまえ。", ""),
                    Triple("水柿司", "あ、はい。よろしくお願いします。", "PMV_A007"),
                    Triple("アイラ", "私たちは、これからパートナーだね。", ""),
                    Triple("香月", "その紹介は後でいい。まず書類を全部読め。", ""),
                    Triple("", "（窓の外では、雨がまだ降り続いていた。）", ""),
                    Triple("水柿司", "……わかりました。", "")
                ))
                pacerKick()
                view.requestRender()
            }, 1500L)
        }
        // EX451：BACKLOG 面板的数据已就位（assets/motion/pm_backlog.json），面板本体下一轮接
        // --ei cfgdbg 1：打印 CONFIG 面板部件（量左侧页签列宽，EX303 取证）
        renderer.setCfgDbg((intent?.getIntExtra("cfgdbg", 0) ?: 0) == 1)
        // --ei cfghit 1：CONFIG 行命中**只报不改**（EX308 逐格核对 VOICE 2 列 × 6 行用）
        renderer.setCfgHitDbg((intent?.getIntExtra("cfghit", 0) ?: 0) == 1)
        // --ei guidedbg 1：换字后逐帧打引导文字/三角的位置与不透明度（EX310 取证）
        renderer.setGuideDbg((intent?.getIntExtra("guidedbg", 0) ?: 0) == 1)
        // --ei slowdbg 1：逐帧打 drawMotionParts 的耗时/部件数（EX311 打开慢诊断）
        renderer.setSlowDbg((intent?.getIntExtra("slowdbg", 0) ?: 0) == 1)
        // EX318：CONFIG 面板动画取证 —— cfganim=1 逐帧打进度；cfgfrz=N 把收起/关闭钉在第 N 帧（截图对照用）
        renderer.setCfgAnimDbg((intent?.getIntExtra("cfganim", 0) ?: 0) == 1)
        renderer.setCfgPauseFrame(dbgInt("cfgfrz", -1))
        renderer.setSkipIcon(intent?.getStringExtra("skipicon"))
        // EX326：FBO 离屏合成（默认开）。--ei fbo 0 退回直画（A/B 与性能对照用）
        renderer.setFboEnabled((intent?.getIntExtra("fbo", 0) ?: 0) == 1)
        // EX333：弹窗折行验证 —— --ei dlgtest 1 弹一条超长 NOTIFY（不给就是正常启动流程）
        // EX337：--ei loadpanel 1 → 3 秒后直接开 CONTINUE 的 LOAD 面板（验动画/文字/点黑区退出）
        if ((intent?.getIntExtra("loadpanel", 0) ?: 0) == 1) {
            // EX383：--ei loadpanel 2 → 开 QUICKLOAD 面板（验快速读档的折行/确认框）；1 = LOAD
            val kind = intent?.getIntExtra("loadpanel", 1) ?: 1
            val pg = intent?.getIntExtra("loadpage", 0) ?: 0
            ui.postDelayed({ if (kind == 2) openQuickLoadPanelAt(pg) else openLoadPanel(pg) }, 3000L)
        }
        // EX363：--ei savepanel 1 [--ei savepage N] 直接开 SAVE 面板；--ei quicksave 1 走一次快速存档
        if ((intent?.getIntExtra("savepanel", 0) ?: 0) == 1) {
            val pg = intent?.getIntExtra("savepage", 0) ?: 0
            ui.postDelayed({ openSavePanel(pg) }, 3000L)
        }
        if (dbgInt("quicksave", 0) == 1) {
            ui.postDelayed({ autoSavePc() }, 6000L)
        }
        // EX362：--es seedprobe 1 → 把"全新安装种子"写成 0000/seed_probe.bin（不碰真实存档）
        if ((dbgStr("seedprobe") ?: "") == "1") {
            Thread {
                runCatching { log("seed probe: " + saveStore.writeSeedProbe()) }
                    .onFailure { log("seed probe fail: " + it) }
            }.start()
        }
        slFakeTitle = intent?.getStringExtra("slfake")
        // EX381：--ei selslot N --ei selval M → 强制第 N 格（0..5）的 select（验 over/press 是否有可见差异）
        if (intent?.hasExtra("selslot") == true) {
            val c = intent.getIntExtra("selslot", 0)
            val v = (intent.getIntExtra("selval", 2)).toFloat()
            renderer.setSaveSlotSelect(c, v)
            log("save slot select: cell=" + c + " sel=" + v)
        }

        // EX393：--ei jptext 1 → 关掉汉化 override，回到 PC 原文 + 日文数据名（对照用）
        if ((intent?.getIntExtra("jptext", 0) ?: 0) == 1) {
            renderer.setSysTextOverride(false)
            log("telemetry: jptext=1 → 用 PC 原文（systemtext.json）")
        }
        // EX376：--ei gtpad N → 字形顶部的额外高度（舞台 px，默认 1），用来现场微调"顶部被裁"
        if (intent?.hasExtra("gtpad") == true) {     // 只在显式传参时覆盖
            val v = (intent.getIntExtra("gtpad", 1)).toFloat()
            renderer.setGlyphTopPad(v)
            log("glyph top pad = " + v)
        }
        // EX580（R5）：文本排版开关 —— textlines N（0=自动按几何算，默认 3 行）/ kinsoku 0 / indent 1
        renderer.setTextLayout(
            intent?.getIntExtra("textlines", 0) ?: 0,
            (intent?.getIntExtra("kinsoku", 1) ?: 1) != 0,
            (intent?.getIntExtra("indent", 0) ?: 0) != 0
        )
        // EX371：--ei twotap 1 → 标题菜单两段式（PC 口径：第一下只移焦点，第二下才决定）
        twoTapMode = (intent?.getIntExtra("twotap", 0) ?: 0) == 1
        if (twoTapMode) log("title: two-tap mode ON（PC decideButton 口径）")
        // EX362：--es saveselftest 1 → 存档读→写 round-trip 自检（逐字节比，结果写 app.log）
        if ((dbgStr("saveselftest") ?: "") == "1") {
            Thread {
                runCatching { log("save selftest: " + saveStore.selfTest()) }
                    .onFailure { log("save selftest fail: " + it) }
            }.start()
        }
        // EX360：--ei dlgprobe 1 打印按钮命中框；--ei yesnotest 1 直接弹一个 YESNO（验收触摸用）
        renderer.setDialogProbe((intent?.getIntExtra("dlgprobe", 0) ?: 0) == 1)
        if (dbgHas("dlgfrz")) {
            val v = dbgInt("dlgfrz", -1).toFloat()
            renderer.setDialogFreeze(v)
            log("dialog freeze = " + v + "（退场钉帧，仅取证用）")
        }
        // EX399：粒子出生半径（舞台 px，-1 = 按源码/数据）与 ISLA 徽章逐帧探针
        if (intent?.hasExtra("prad") == true) {
            val v = (intent.getIntExtra("prad", -1)).toFloat()
            renderer.setParticleRadius(v)
            log("particle radius = " + v + "（-1 = 点发射/按数据）")
        }
        // EX414：只保留**诊断**开关（不改外观）—— `--ei pxdbg 1` 打发射器/绘制数，`--ei pxbm N` 强制混合 A/B
        if (intent?.hasExtra("pxbm") == true) {
            val v = intent.getIntExtra("pxbm", -1)
            renderer.setPxBmForce(v)
            log("particle blend = " + v + "（-1 = 按数据、0 = alpha、17 = 加法）")
        }
        renderer.setPxDbg((intent?.getIntExtra("pxdbg", 0) ?: 0) == 1)
        bootWaitMs = intent?.getIntExtra("bootwait", 0) ?: 0
        // EX423：**只有显式传了才覆盖**（默认开，见 StageRenderer.msgWinMotion）；`--ei msgwin 0` 退回烘焙 atlas
        if (intent?.hasExtra("msgwin") == true) renderer.msgWinMotion = intent.getIntExtra("msgwin", 1) == 1
        if (intent?.hasExtra("msgwinrings") == true) renderer.msgWinRings = intent.getIntExtra("msgwinrings", 0) == 1
        // EX424：消息窗逐帧部件表只在显式要求时打（默认关 —— EX423 那版是常开 + 不递减，把 app.log 刷爆）
        if (intent?.hasExtra("msgdbg") == true) renderer.setMsgWinDbg(intent.getIntExtra("msgdbg", 60))
        // EX425：环是否按窗框裁剪（默认开；`--ei ringclip 0` 关掉做 A/B）
        if (intent?.hasExtra("ringclip") == true) renderer.msgWinClip = intent.getIntExtra("ringclip", 1) == 1
        // EX425：`--ei sysmenu 1` —— 3 s 后自动打开系统菜单（验收入场动画 + 对话窗收起，免手动点右上角）
        if (intent?.getIntExtra("sysmenu", 0) == 1) ui.postDelayed({
            if (!renderer.sysMenuOpen()) toggleSysMenu()
            // EX524：调试用 —— 打开后强制聚焦第 N 行（A/B 选中态）
            run { val sv = intent?.getIntExtra("syssel", -1) ?: -1; if (sv >= 0) { renderer.forceSysMenuSel(sv); view.requestRender() } }
        }, 3000)
        // EX426：入场动画钉帧（`--ei sysfrz N`，配合 `--ei sysmenu 1` 逐帧看擦除）
        if (dbgHas("sysfrz")) renderer.sysMenuFrz = dbgInt("sysfrz", -1)
        // EX427：`--ei syswipe 1` 打开 EX426 那版"左上角原点"的入场擦除（默认回退到 EX425 口径）
        if (intent?.hasExtra("syswipe") == true) renderer.sysMenuWipeFix = intent.getIntExtra("syswipe", 0) == 1
        // EX421：`--ei crashtest N` —— N 秒后在 GL 线程故意抛一次未捕获异常，用来验收"崩溃页"（默认 0 = 关）
        val crashTest = dbgInt("crashtest", 0)
        if (crashTest > 0) {
            log("crashtest: " + crashTest + "s 后在 GL 线程抛异常（验证崩溃页）")
            ui.postDelayed({ runCatching { view.queueEvent { throw RuntimeException("crashtest: 故意崩溃（EX421 验收用）") } } }, crashTest * 1000L)
        }
        renderer.setIslaDbg((intent?.getIntExtra("isladbg", 0) ?: 0) == 1)
        // EX400：默认 1（字体重画）；`--ei btnfont 0` 回退到图集贴图做对照
        renderer.setDialogBtnFont((intent?.getIntExtra("btnfont", 1) ?: 1) == 1)

        val ynTest = (intent?.getIntExtra("yesnotest", 0) ?: 0)
        if (ynTest >= 1) {
            ui.postDelayed({
                renderer.setDialogYesNo("YESNO_INIT", focusNo = true) { rr -> log("yesnotest → " + rr) }
                // EX397：yesnotest 2 = 弹窗出来 2 s 后自动点「是」，配合 --ei dlgfrz 钉退场帧取证
                if (ynTest >= 2) ui.postDelayed({ renderer.dialogPick(1) }, 2000L)
            }, 12000L)     // 12 s：等启动弹窗/OP 卡片走完、落到主菜单再弹
        }
        if ((intent?.getIntExtra("dlgtest", 0) ?: 0) == 1) {
            // 直接把**启动弹窗**的文案换成长文本（启动流程会自己 setDialog，这样才看得到）
            renderer.setDialogTestText("这是一条用于验证自动折行的超长提示文本，原版会在窗口的 textarea 宽度内逐字折行，遇到 ASCII 单词 E-mote Player 也要整词处理，不能把单词拆开。")
        }


        // --ei memdbg 1：打印 MEMORY 滚动预填行的下标/命中数（EX301 取证）
        renderer.setMemScrollDbg((intent?.getIntExtra("memdbg", 0) ?: 0) == 1)
        // --ei titledbg 1：打印 MEMORY 底部标题条的落点（EX302 取证）
        renderer.setTitleBarDbg((intent?.getIntExtra("titledbg", 0) ?: 0) == 1)
        log("EX300: occ=" + com.plamemo.player.occEasingOn + " occdbg=" + com.plamemo.player.occDbg +
            " gridflick=" + intent?.getIntExtra("gridflick", 0) +
            " swipetrig=" + intent?.getIntExtra("swipetrig", 0))
        // 调试：--ei bench 1 强制连续渲染，用来看帧耗时基线（否则 WHEN_DIRTY 帧数太少）
        if (intent?.getIntExtra("bench", 0) == 1) {
            pacerKick()
            log("bench mode=" + view.renderMode)
        }
        // 调试：`--ei animdbg 1` 打开逐帧日志（实例时钟 / EXTRA animFrame / 标题菜单行坐标）。
        // 以前只在 `--ei extra 1` 分支里生效，标题页就没法用它取证（EX15 需要看标题菜单的行矩形）。
        if (intent?.getIntExtra("animdbg", 0) == 1) {
            renderer.setInstDbg(true)
            log("animdbg=1 → 逐帧日志（实例时钟 / animFrame / titleRows）")
        }
        // 首次启动（没有本地存档）时，如果 assets 里有 resume.json，就从 PC 存档的位置开始
        if (pendingScene == null) applyResume()
        // 调试：--ei skip 1 直接开「跳过」，方便验证「碰到未读就停」
        // EX459：PC 的 allSkip = getConfig("skipMode", 0) != 0（envplayer.nut:3233）—— 既读/全部由配置决定，
        // 调试 extra 仍可强制打开。
        skipAll = (dbgInt("skipall", 0) == 1) ||
            runCatching { sp.getFloat("cfg.skipMode", 0f) >= 0.5f }.getOrDefault(false)
        if (dbgInt("skip", 0) == 1 || skipAll) {
            skipMode = true; skipCount = 0; skipBtn.alpha = 1f
            renderer.setAutoSkipBadges(false, true)
            log("skip debug on")
        }
        // 调试：--ei saveslot N / --ei loadslot N（存档槽位，截图与回归用）
        dbgInt("saveslot", 0).let { n -> if (n in 1..6) ui.postDelayed({ saveSlot(n) }, 6000) }
        if (dbgHas("loadslot")) {
            val n = dbgInt("loadslot", 0)
            if (n in 0..6) ui.postDelayed({ loadSlot(n) }, 6000)     // 0 = 自动存档（调试验收）
        }
        // 调试：`--es emoteparse <psb 绝对路径>` → 走 eluna JNI 解析并打日志（E1 验证入口）
        //   adb shell am start -n com.plamemo.player/.MainActivity --es emoteparse /sdcard/Android/data/com.plamemo.player/files/e0/model.psb
        intent?.getStringExtra("emoteparse")?.let { p ->
            Thread {
                val tag = "PMEmote"
                try {
                    if (!EmoteNative.isLoaded()) {
                        AppLog.e(tag, "so 未加载: " + EmoteNative.loadError())
                        return@Thread
                    }
                    AppLog.i(tag, "abi=" + EmoteNative.abi())
                    val t0 = SystemClock.elapsedRealtime()
                    val out = EmoteNative.parseModel(p)
                    out.lineSequence().forEach { AppLog.i(tag, it) }
                    AppLog.i(tag, "parse done in " + (SystemClock.elapsedRealtime() - t0) + " ms")
                } catch (t: Throwable) {
                    AppLog.e(tag, "emoteparse 抛异常: " + t, t)
                }
            }.start()
        }
        // 调试：--ei backlog 1 推进 N 句后直接打开回想（截图用）
        if (intent?.getIntExtra("backlog", 0) == 1) {
            ui.postDelayed({
                for (i in 0 until 8) next()
                ui.postDelayed({ showBacklog() }, 1200)
            }, 4000)
        }
        // 调试：钉住一个情绪符号看落位（--es emoname PM_EM002）
        intent?.getStringExtra("emoname")?.let { n -> ui.postDelayed({ renderer.setEmoTest(n); view.requestRender() }, 1500) }
        // --ei fresh 1：复现"**全新存档**"（PC 版 `config/backup.psb` 的 `systemdata` 全零态，见
        // work/_ex8_notes.md §3）。等价于标题菜单的「开始新游戏」：清掉本地存档 + `Flow.resetAll()`，
        // 并且**跳过 unlocks.json 的 PC 存档导入**（否则一进程起来就是"导入过存档"的状态，
        // 看不到真正的未解锁表现）。只用于验收/截图，正常流程不传这个参数。
        if (intent?.getIntExtra("fresh", 0) == 1) {
            freshSave = true
            getSharedPreferences("save", 0).edit().clear().apply()
            Flow.resetAll()
            log("fresh=1 → 全新存档（清本地存档 + 不导入 unlocks.json）")
        }
        loadFlags()
        loadUnlocks()
        // EX590：日程数据先加载/自检（UI 在后续阶段接）
        runCatching {
            ScheduleStore.load(assets)
            log("schedule: " + ScheduleStore.items.size + " 条")
        }.onFailure { log("schedule load fail: " + it) }
        // EX362：**一次性迁移种子**。没有 save/0000 时：
        //   ① SP/unlocks.json 里有旧数据 → 迁移成 PC 格式（之后 0000 就是唯一真相源）；
        //   ② 什么都没有（全新安装）→ 按 PC 源码默认值生成（config 用 root.init 36 项，其余全 0，
        //      quickdata = 一条空 gamedata0），见 docs/存档字段表.md §5。
        runCatching {
            if (!saveStore.systemFile().isFile) {
                val legacy = Flow.readed.isNotEmpty() || Flow.sys.isNotEmpty() || sceneReaded.isNotEmpty()
                if (legacy) {
                    saveStore.writeSystem(GameSave.system(saveStore, null, sysPlaySeconds(), sceneReaded, saveCfg()))
                    log("migrate: SP + unlocks.json → save/0000（一次性迁移种子）")
                } else {
                    saveStore.writeSystem(saveStore.seedSystem())
                    log("seed: save/0000 不存在 → 按 PC 默认值生成（config root.init 36 项，其余全 0）")
                }
            }
        }.onFailure { log("seed/migrate fail: " + it) }
        // PC 存档目录与已有累计时长（save/0000/savedata_00.bin 的 sysflag.playTime）
        runCatching {
            val sys = saveStore.readSystem()
            playBaseSec = ((sys?.get("sysflag") as? Map<*, *>)?.get("playTime") as? Number)?.toInt() ?: 0
            sysPlayT0 = SystemClock.elapsedRealtime()
            // 启动即读 save/0000 的全局状态（rdfile / rdscene / sysflag0）——
            // 这是 EXTRA 的 CG/BGM/影片/日记解锁与 NEW 角标的真正来源。
            // 以前只在"读槽"时 applySystem，所以导入 PC 的 0000 后标题/EXTRA 仍是 SP+unlocks.json 的旧状态。
            if (!freshSave && GameSave.hasGlobalState(sys)) {
                applySystemMerged(sys)
                // EX399：这里刚把 save/0000 读进 Flow.sys ⇒ 是刷新"ISLA 是否解锁"最合适的时机之一
        runCatching { renderer.refreshIslaEnabled() }
        log("system state: rdfile=" + Flow.readed.size + " scenes=" + sceneReaded.size +
                        " sys=" + Flow.sys.size + " routeEnd=" + Flow.routeEnd +
                        " diary=" + diaryUnlockedCount())
                // EX277：把 EXTRA 的"已见位"和好感度打出来，方便和 PC 的 sysflag0 逐项对拍
                log("seen bits: album=" + hexBits("album") + " movie=" + hexBits("movie") +
                        " diary=" + hexBits("diary") + " isla=" + skinLikabilityNow())
            } else {
                log("system state: 0000 为空/无全局状态 → 保留 SP + unlocks.json（freshSave=" + freshSave + "）")
            }
            log("PcSave dir=" + saveStore.root.absolutePath + " system=" + saveStore.systemFile().exists() +
                    " playBase=" + playBaseSec)
        }.onFailure { log("PcSave init fail: " + it) }

        pool.execute {
            try {
                loadAudioIndex()
                runOnUiThread {
                    // flatview 调试：不启动 boot/标题/直达入口（GL 只画 flat 角色），让 pacer 按 vsync 持续出帧
                    if (renderer.flatViewActive()) { pacerKick(); return@runOnUiThread }
                    // 调试跳转（scn/scene/emoname/skip）或 --ei notitle 1 时跳过标题
                    val dbg = intent?.getStringExtra("scn") != null || intent?.getStringExtra("scene") != null ||
                            intent?.hasExtra("emoname") == true || dbgInt("skip", 0) == 1 ||
                            intent?.getIntExtra("notitle", 0) == 1
                    // --ei dlg 1：只看启动弹窗的框（截图/对位用）
                    if (intent?.getIntExtra("dlg", 0) == 1) {
                        pacerKick()
                        renderer.setDialog("NOTIFY_normal")
                        return@runOnUiThread
                    }
                    // 调试开关先于任何"直接跳转"分支处理：带 `--ei extra 1` 的那条会 return@runOnUiThread，
                    // 以前 linedbg/flickdbg 写在 else 分支里 ⇒ 带 extra 时永远不生效（2026-10-25 修）。
                    if (intent?.getIntExtra("linedbg", 0) == 1) {
                        renderer.setLineDbg(true)
                        log("linedbg=1 → 逐帧统计长红线部件 + 沿行读像素")
                    }
                    if (intent?.getIntExtra("flickdbg", 0) == 1) {
                        renderer.setFlickDbg(true, intent.getIntExtra("lum", 1) == 1)
                        log("flickdbg=1 → 逐帧 screenLum（均值/d/状态）")
                    }
                    // EX33：MUSIC 逐帧取证（param / focus / 5 个槽的 select），排查"选中先跳第一行"
                    if (intent?.getIntExtra("musicdbg", 0) == 1) {
                        renderer.setMusicDbg(true)
                        log("musicdbg=1 → 逐帧 musicFrame param/focus/sel5")
                    }
                    // EX33：黑帧取证 —— 空帧时把"上一次 drawMotionParts 的入参 + 贴图 id"一起打
                    if (intent?.getIntExtra("blackdbg", 0) == 1) {
                        renderer.setBlackDbg(true)
                        log("blackdbg=1 → 空帧附带 lastDraw 摘要")
                    }
                    // --ei helppanel 1：直接走"标题 → HELP"那条转场（截图/回归用，免去点菜单的命中测试）
                    if (intent?.getIntExtra("helppanel", 0) == 1) {
                        pacerKick()
                        titleMode = true          // 与"从菜单点 HELP"同状态，关闭后才会回菜单
                        renderer.setTitle("menu")
                        ui.postDelayed({
                            renderer.startFade(hold = { renderer.titlePanelReady() }, downFrames = 31f, why = "help") {
                                renderer.setTitle(null)
                                renderer.openTitlePanel("pm_help")
                            }
                            view.requestRender()
                            log("helppanel=1 → 走 HELP 转场（同 EXTRA：32f 淡到黑）")
                        }, 1500)
                        return@runOnUiThread
                    }
                    // --ei cfgpanel 1：直接走"标题 → CONFIG"那条转场（EX305 取证用，
                    // 免去"点两下跳 boot 卡 + 点 CONFIG 行"两步；与从菜单点进去同一条 fade → openTitlePanel 路径）
                    if (intent?.getIntExtra("cfgpanel", 0) == 1) {
                        pacerKick()
                        renderer.setTitle("menu")
                        ui.postDelayed({
                            renderer.startFade(hold = { renderer.titlePanelReady() }, downFrames = 31f, why = "config") {
                                renderer.setTitle(null)
                                cfgDirtySinceOpen = false
                                renderer.titlePanelOverAdv = false   // EX448：标题这条路仍独占屏（压黑）
                                renderer.openTitlePanel("config")
                                // --ei cfgtab 0..3：直接以 level 2 打开某一页（EX307 逐页截图/位置核对用）
                                val ct = intent.getIntExtra("cfgtab", -1)
                                if (ct in 0..3) renderer.configDebugOpenTab(ct)
                            }
                            view.requestRender()
                            log("cfgpanel=1 → 走 CONFIG 转场（同 EXTRA：32f 淡到黑）")
                        }, 1500)
                        return@runOnUiThread
                    }
                    // --ei extra 1 [--ei extratab 1..4]：直接进**可交互**的 EXTRA（里程碑 3 的截图/命中测试入口）
                    if (intent?.getIntExtra("extra", 0) == 1) {
                        pacerKick()
                        renderer.setTitle(null)
                        // --ei allseen 1：等价于脚本里的全局 `::allSeen`（override.nut L3612 等），
                        // 让 isCgOpen / isMusicOpen / isMovieOpen 一律通过（图鉴/回想全解锁）。
                        renderer.setAllSeen(intent.getIntExtra("allseen", 0) == 1)
                        // EX23：先淡出到黑（≈32 帧，脚本 fade_out 8/255 每帧），再切面板；
                        // 面板自己的 `BG/show`(24 帧) 从黑上渐显 —— 这就是原版"变黑再出现"的转场。
                        // EX24：黑罩保持到面板**真的画出部件**（[contentReady]），否则撤早了会露上一屏。
                        val et = intent.getIntExtra("extratab", 0)
                        val dbgDiary = intent.hasExtra("diary")
                        renderer.startFade(hold = { renderer.contentReady() }, why = "extra") {
                            renderer.setTitle(null)
                            // extratab / diary 已经指定了页面时不要再用"回菜单"把它盖掉
                            if (et !in 1..4 && !dbgDiary) renderer.extraEnterMenu()
                        }
                        if (et in 1..4) renderer.extraOpenTab(et - 1)
                        // --ei diary N：直接打开第 N 篇正文（0 基，用于截图/命中测试；正式流程是点 MEMORY 格子）
                        if (intent.hasExtra("diary")) {
                            val n = intent.getIntExtra("diary", 0)
                            renderer.extraOpenTab(3)
                            val ok = renderer.extraDiaryOpen(n)
                            log("diary=" + n + " → open=" + ok + " idx=" + renderer.extraDiaryIdx())
                        }
                        // --ei xguard 1：复现脚本 SwipeControl:6104 的 x>432 守卫（默认关，见 notes）
                        renderer.setSwipeXGuard(intent.getIntExtra("xguard", 0) == 1)
                        // --ei animdbg 1：逐帧打印嵌套实例的时钟（`inst t=<路径> content=… t=N`），
                        // 用来验证 over/out/NEW/nowplaying 这些"过渡动作"真的在推进（work/_ex9_notes.md §2）
                        if (intent.getIntExtra("animdbg", 0) == 1) {
                            renderer.setInstDbg(true)
                            log("animdbg=1 → 逐帧打印实例时钟")
                        }
                        // EX25：`--ei celldbg 1` 按格取证 —— 每帧把"本次按下的那一格"矩形里的部件
                        // （label/贴图/图标/opa + `blendFor()` 之后的实际 bm）打进日志（见 StageRenderer.probeCell）
                        if (intent.getIntExtra("celldbg", 0) == 1) {
                            renderer.setCellDbg(true)
                            log("celldbg=1 → 逐帧打印格内部件（press 闪帧验收用）")
                        }
                        log("extra=1 extratab=" + et + " → extraIsOpen=" + renderer.extraIsOpen())
                        return@runOnUiThread
                    }
                    // --es mscreen pm_saveload --es mstate save：直接显示任意 motion 面板（对位/截图用）
                    val mscreen = intent?.getStringExtra("mscreen")
                    if (mscreen != null) {
                        // `am start` 丢 extras 是常态 —— 先把真正收到的打进日志，截图前先看这一行
                        val mstate0 = intent.getStringExtra("mstate")
                        val mparam0 = intent.getIntExtra("mparam", 0)
                        log("mscreen=" + mscreen + " mstate=" + mstate0 + " mparam=" + (if (intent.hasExtra("mparam")) mparam0.toString() else "<none>") +
                                " mparts=" + intent.getIntExtra("mparts", 0))
                        pacerKick()
                        renderer.setTitle(null)
                        // 四个 EXTRA 面板的稳态都是 `normal`（`lastTime=1`，静态）；
                        // 存档页的 state 名是 save/load 而不是对象名，保持原来的 "save" 兜底。
                        val dflt = if (mscreen.startsWith("pm_extra_") && mscreen != "pm_extra_panel") "normal" else "save"
                        renderer.setScreen(mscreen, mstate0 ?: dflt)
                        // `--ei mparam N`：面板自己的离散参数（album 页码数字 / memory 注释进度），
                        // 和标题菜单的 `param`（menu 项 0..5）不是一回事，走单独入口。
                        if (intent.hasExtra("mparam")) renderer.setScreenParam(mparam0)
                        if (intent.getIntExtra("mparts", 0) == 1) renderer.setGeomDump(true)
                        // `mbase`：把 EXTRA 左侧标签板（pm_extra_panel）跟页面板合成一帧。
                        // 里程碑 3 起**默认开**（正式流程走的就是这套合成）；要复现"单张页面板"
                        // 的对位图再显式传 `--ei mbase 0`。`pm_extra_panel` 自己就是标签板，不需要叠。
                        val mb = intent.getIntExtra("mbase", 1)
                        renderer.setScreenBase(mb != 0 && mscreen != "pm_extra_panel")
                        if (mscreen == "pm_saveload") {
                            // 面板的 6 格 = save/0001/savedata_00.bin 的 slot 0..5（PC 手动槽第 0 页）
                            refreshSlotThumbs()
                        }
                        return@runOnUiThread
                    }
                    // EX438e：这两档 A/B 必须在 `if (dbg)` 之前生效 —— 走 `--es scn` 直接进场景时
                    // dbg=true，原来写在 else 分支里会被整个跳过（实测三档截图逐像素相同才发现）。
                    intent?.takeIf { it.hasExtra("bm19") }?.let { renderer.setBm19(it.getIntExtra("bm19", 1) == 1) }
                    intent?.takeIf { it.hasExtra("bm21") }?.let { renderer.bm21Mode = it.getIntExtra("bm21", 2) }
                    // EX438f：环的明暗（0..100，默认 45）
                    // EX494：默认 70 → 30（实测 70 时环把亮像素压掉 123/255，PC 参照 ≤2/255；见 StageRenderer.ringLight 注释）
        intent?.takeIf { it.hasExtra("ringlight") }?.let { renderer.ringLight = it.getIntExtra("ringlight", 30) / 100f }
        // EX487：默认**开**（数据里 meswin 的 children 就是这两条环）；--ei ringring 0 关掉
        renderer.msgWinRings = (intent?.getIntExtra("ringring", 1) ?: 1) == 1
                    if (dbg) beginGame() else {
                        if (intent?.getIntExtra("noop", 0) == 1) opEnabled = false   // 截图用：禁掉自动 OP
                        (intent?.getStringExtra("mskip"))?.let { renderer.setMotionSkip(it) }
                        (intent?.getStringExtra("monly"))?.let { renderer.setMotionOnly(it) }
                        if (intent?.hasExtra("mparam") == true) renderer.setTitleParam(intent.getIntExtra("mparam", 0))
                        // 2026-11-11（EX232）：标题/菜单的粒子按引擎口径重写后**默认打开**（PC 就是有粒子）
        // `--ei particles 0` 可关掉做 A/B。
        renderer.setParticles((intent?.getIntExtra("particles", 1) ?: 1) != 0)
                        // 判据实验：--ei pilladd 1 把「有 color 位、无 bm 位」的帧按加法画（默认关）
                        if (intent?.getIntExtra("pilladd", 0) == 1) renderer.setPillAdd(true)
                        if (intent?.hasExtra("tfreeze") == true) renderer.setTitleFreeze(intent.getIntExtra("tfreeze", 0).toFloat())
                        // 子层展开动画钉帧（配 tfreeze）：--ei tfreeze 200 --ei subf 12
                        if (intent?.hasExtra("subf") == true) renderer.setSubFrame(intent.getIntExtra("subf", 0))
                        if (intent?.getIntExtra("opa0", 0) == 1) renderer.setOpa0(true)
                        startBoot()
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { status.text = "init fail: ${e.javaClass.simpleName}" }
            }
        }
    }

    /** 掩膜里 alpha ≤ 这个值就算"空隙"（和 StageRenderer 的 SKIN_ALPHA_MIN 同一口径） */
    private val SKIN_MASK_MIN = 8

    /** EX301：解页面回传的 base64 掩膜（120×72 的 alpha 单通道） */
    private fun decodeSkinMask(raw: String?) {
        try {
            val s = raw?.trim()?.trim('"') ?: ""
            if (s.isEmpty()) { skinMask = null; return }
            val b = android.util.Base64.decode(s, android.util.Base64.DEFAULT)
            if (b.size != 120 * 72) { skinMask = null; return }
            skinMask = b; skinMaskW = 120; skinMaskH = 72
        } catch (t: Throwable) {
            skinMask = null
        }
    }

    /** 掩膜查表：设备像素 → 掩膜格；没有掩膜返回 -1（调用方保持旧行为） */
    private fun skinMaskAlphaAt(px: Float, py: Float): Int {
        val m = skinMask ?: return -1
        if (skinMaskW <= 0 || skinMaskH <= 0 || skinMaskH * skinMaskW != m.size) return -1
        if (px < 0f || py < 0f) return -1
        val cx = (px / view.width * skinMaskW).toInt().coerceIn(0, skinMaskW - 1)
        val cy = (py / view.height * skinMaskH).toInt().coerceIn(0, skinMaskH - 1)
        return m[cy * skinMaskW + cx].toInt() and 0xFF
    }

    private fun beginGame() {
        getSharedPreferences("save", 0).edit().putBoolean("cleanTitle", false).apply()
        // 进游戏前把标题 BGM 停掉（场景里没有 bgm 事件时它会一直留着）
        runCatching { renderer.cancelDialog() }
        AudioPlayer.stopBgm()
        // 顶部工具条（AUTO/跳过/回想/图鉴/存档）是调试用的，原版开始界面没有 —— 只在对局里显示
        if (::bar.isInitialized) bar.visibility = View.VISIBLE
        // 存档里的场景可能是空串（早期版本写过空值）—— 空也算没有
        if (pendingScene.isNullOrBlank()) {
            if (!applyResume()) pendingScene = "pm00_01.txt|*start"
        }
        loadScene(pendingScene ?: "pm00_01.txt|*start")
    }

    /** 标题：继续 / 新游戏 / 图鉴 / 退出 */
    /**
     * 原版启动顺序：保存提示弹窗 → 读取文档弹窗 → PM_boot 影片 → Press START 卡片。
     * 文案：用户提供「游戏保存中，请勿中断电源」（后面还有一句，待补）；第二个是读文档。
     */
    private fun startBoot() {
        // 原版开始界面没有顶部工具条
        if (::bar.isInitialized) bar.visibility = View.GONE
        // --ei skinship 1：跳过弹窗/卡片直接进アイラの部屋（截图与命中测试入口，与 extra/mscreen 同类）
        if (intent?.getIntExtra("skinship", 0) == 1) {
            intent?.getIntExtra("closeholdms", 0)?.let { if (it > 0) closeHoldMs = it.toLong() }
            // --ei camms 16：页面相机下发最小间隔（16 = 60Hz 默认 / 66 = EX147 旧行为）
            intent?.getIntExtra("camms", 0)?.let { if (it > 0) camMinSendMs = it.toLong() }
            // --ei camdbg 1：每 2s 打印 evaluateJavascript 下发耗时
            camDbg = (intent?.getIntExtra("camdbg", 0) ?: 0) == 1
            // --ei uioverlay 0：**关掉 overlay**（房间 UI 退回 GL）。A/B 用：验证"卡"是不是这层引起的
            uiOverlayWanted = (intent?.getIntExtra("uioverlay", 1) ?: 1) != 0
            // --ei decidedbg 1：环走满后停在 decide 闪光那一帧不退出（截"方框"用）
            closeDecideDbg = (intent?.getIntExtra("decidedbg", 0) ?: 0) == 1
            if (closeDecideDbg) renderer.setCloseDecideFreeze(true)
            // --ei overdbg 1：R 的按下光晕常驻（截"光晕镜像"对照用）
            if ((intent?.getIntExtra("overdbg", 0) ?: 0) == 1) renderer.setOverDbg(true)
        // --ei affmove 1：收起换装面板后逐帧打印好感度块落点（EX270 排查用）
        if ((intent?.getIntExtra("affmove", 0) ?: 0) == 1) renderer.setAffMoveDbg(true)
        // --ei texfail 1：注入一次"纹理页读取失败"，验证静态层缓存会自己恢复（EX274）
        if ((intent?.getIntExtra("texfail", 0) ?: 0) == 1) renderer.setTexFailOnce(true)
        // --ei panelfx 0：关掉"收起换装面板后播 skinship_mode/show"（退回直接画，EX182 行为）
        renderer.setPanelEnterOnClose((intent?.getIntExtra("panelfx", 1) ?: 1) != 0)
            // --ei charclip 0：角色整屏绘制（不裁到 16:9 舞台），默认 1 保留裁剪
            charClipWanted = (intent?.getIntExtra("charclip", 0) ?: 0) != 0
            // 默认半身像（头顶在屏幕约 28%）；--ei frame 1 = 全身，--ei frame 2 = 旧特写
            applyFramePreset(intent?.getIntExtra("frame", 0) ?: 0)
            // 18d-2b：flatroom 取景 base 同步（--ei frame 1/2 作用于 flat 角色）；draglimit 同步
            if (flatRoomOn) renderer.setFlatFrameBase(skinFrameS, 0f, skinFrameDy.toFloat())
            // 信箱黑边盖黑幕（默认开）；--ei barmask 0 可关（A/B）
            barMaskWanted = (intent?.getIntExtra("barmask", 1) ?: 1) != 0
            // --ei draglimit 0/1/2：人物位移限制（0 不限 = 当前行为；1 固定范围；2 包围盒保底）
            dragLimitMode = intent?.getIntExtra("draglimit", 1) ?: 1
            if (flatRoomOn) renderer.setFlatDragLimit(dragLimitMode)
            // --ei fxopa 100：星屑透明度覆盖（百分比；默认 -1 = 用数据的发射器 opa 48/255）
            // --ei fxadd 0：星屑一律普通 alpha（旧行为）；默认按数据的 bm（前 10 帧加法）
            // --ei fxmax N：星屑同屏上限（0 = 数据的 particleMaxNum 60；20 = 只撒一次）
            renderer.setSkinshipFxDebug(intent?.getIntExtra("fxopa", -1) ?: -1,
                (intent?.getIntExtra("fxadd", 1) ?: 1) == 0,
                intent?.getIntExtra("fxmax", 0) ?: 0)
            // --ei uifx 0：星屑退回 overlay 画（默认 1 = 页面画，能做加法）
            // 18d-2a：flatroom 生效时星屑/圈走原生 overlay（页面星屑在隐藏 WebView 里不可见）；回退 WebView 时再按 uifx 恢复页面星屑
        renderer.setSkinshipFxInPage((intent?.getIntExtra("uifx", 1) ?: 1) != 0 && !(flatRoomOn && !flatRoomFallback))
            // --ei fxfrz N：把光环钉在第 N 帧（对 PC 录屏逐帧 A/B；旧近似路径）
            renderer.setSkinshipFxFrz(dbgInt("fxfrz", -1))
            // EX665：--ei fx2 1/0（官方 FxRuntime / 旧近似 A/B）
            //   --ei fxfrz N / fxrelfrz N / fxdragfrz N：touch / release / drag 特效钉在第 N 帧（截图取证）
            //   --ei fxspread 0：强制出生偏移 0（R21 §9.2 旧口径 A/B；默认按 eluna 源码 disk16×zoom）
            //   --ei fxdbg 1：拖尾逐 6 帧打粒子计数
            renderer.setFx2((intent?.getIntExtra("fx2", 1) ?: 1) != 0)
            renderer.setSkinshipFxFrzAll(dbgInt("fxfrz", -1), dbgInt("fxrelfrz", -1), dbgInt("fxdragfrz", -1))
            // EX674：--ei petoutms N（默认 500）：出区 30f 判定时长（PC 30f≈500ms）
            skinPetOutThreshMs = dbgInt("petoutms", 500).toLong().coerceIn(120L, 2000L)
            renderer.setFxSpread(intent?.getIntExtra("fxspread", 1) ?: 1)
            renderer.setFxDbg((intent?.getIntExtra("fxdbg", 0) ?: 0) == 1)
            // EX674 诊断（只读取证，不改行为）：--ei fxlayers 1 → 每 ≥250ms 打当前 FX 绘制表每层 tag/order/icon/bm/opa/layer/child
            renderer.setFxLayersDbg(dbgInt("fxlayers", 0) == 1)
            //   --ei fxlife 1：粒子按 child 寿命跑完（忽略 emitter content 门控，R24 A/B）；fxvel/fxchild：速度/child 尺寸因子 %；fxdel：出屏扩边 %
            renderer.setFxExtra((intent?.getIntExtra("fxlife", 0) ?: 0) == 1,
                intent?.getIntExtra("fxvel", 100) ?: 100,
                intent?.getIntExtra("fxchild", 100) ?: 100,
                intent?.getIntExtra("fxdel", 5) ?: 5)
            // EX665 口型调试：--ei flattalk X（X/100 → face_talk 覆盖 0..5；如 500=5.0 → 口型 mesh t=60）、--ei flatmouth N（face_mouth 覆盖 0..60；-1=不覆盖）
            renderer.setFlatTalkOverride(
                intent?.getIntExtra("flattalk", -1)?.let { if (it >= 0) it / 100f else Float.NaN } ?: Float.NaN,
                intent?.getIntExtra("flatmouth", -1) ?: -1)
        // --ei fukifrz N：把气泡 hide 钉在第 N 帧（0..12），逐帧核对文字与壳同步消失
        renderer.setSkinshipFukiFrz(dbgInt("fukifrz", -1))
        // EX672（用户 PC 截图更正）：对话框背景默认 = **原 0017 壳（207/255）+ PC 交错点阵叠加**（不是旧 2 行烘焙，也不是纯原图）。
        // --ei fukidots 0=纯原图（无点）；1=原 0017 + PC 交错点阵（**默认**）；2=旧 2 行整图烘焙 1x（调试）；3=旧 2 行整图烘焙 2x（调试）；
        // --ei fukibake2x 1 仅对旧烘焙生效（mode 2 时升 2x）；文字色不改 = 0.61/0.61/0.94
        val fukidotsMode = dbgInt("fukidots", 1)
        renderer.setFukiDotsMode(fukidotsMode)
        renderer.setFukiBake2x(fukidotsMode == 3 || (fukidotsMode == 2 && dbgInt("fukibake2x", 0) == 1))
        suitPrefetchOn = dbgInt("suitprefetch", 1) != 0
        // --ei dragfx 0：关掉拖动拖尾（默认开）
        renderer.setSkinshipDragFx((intent?.getIntExtra("dragfx", 1) ?: 1) != 0)
        dragMs = (intent?.getIntExtra("dragms", 0) ?: 0).coerceIn(0, 200)
            // --ei fxring N：光环亮度百分比（默认 100）
            renderer.setSkinshipFxRing(intent?.getIntExtra("fxring", 100) ?: 100)
            // --ei zcc 0：关掉"缩放通道走 zcc 缓动"（A/B 用，默认开）
            com.plamemo.player.zccEasingOn = (intent?.getIntExtra("zcc", 1) ?: 1) != 0
            // --ei camzoom 72：验收相机双轨用（百分比，72 = PC 最小 0.505/0.70）
            val camZ = intent?.getIntExtra("camzoom", 0) ?: 0
            val camDy = intent?.getIntExtra("camdy", 0) ?: 0
            log("skinship=1 → 直接进 アイラの部屋（closeHoldMs=" + closeHoldMs + " camzoom=" + camZ +
                " camms=" + camMinSendMs + "）")
            if (camZ > 0 || camDy != 0) ui.postDelayed({
                if (camZ > 0) skinCamScale = (camZ / 100f).coerceIn(0.72f, 1.43f)
                if (camDy != 0) skinCamDyModel = camDy.toFloat()
                applySkinCamera()
                log("skinship: debug camera zoom=" + skinCamScale + " dyModel=" + skinCamDyModel)
            }, 9000)
            ui.postDelayed({ openSkinship() }, 400)
            // --ei camstress 1：页面/角色加载完（~9s，与 camzoom 同一时点）后自动跑 4s 60Hz 合成捏合
            if ((intent?.getIntExtra("camstress", 0) ?: 0) == 1) {
                ui.postDelayed({ startCamStress() }, 9000)
            }
            return
        }
        // --ei fastboot 1：跳过两个弹窗与 PM_bootMV，直接到卡片（对位截图用）
        // EX364（巡检 P2-3）：`--ei loadpanel/savepanel` 这类"3 秒后开面板"的调试入口，冷启动时
        // boot movie（OP）会盖在面板上、还会把点击吃掉（实测：点「否」被当成 movie tap → cancelDialog）。
        // 所以这三个入口**隐式跳过启动流程**，与 fastboot 同义。
        val panelDebug = (intent?.getIntExtra("loadpanel", 0) ?: 0) == 1 ||
            (intent?.getIntExtra("savepanel", 0) ?: 0) == 1
        if (intent?.getIntExtra("fastboot", 0) == 1 || panelDebug) { showTitleScreen(); return }
        // --ei entrytest 1：验证"标题淡出 → 黑等 → 淡入房间"整条过渡（截录用）
        if (intent?.getIntExtra("entrytest", 0) == 1) {
            showTitleScreen()
            ui.postDelayed({ if (!inSkinship) openSkinship() }, 2500)
            return
        }
        pacerKick()
        // 原版启动顺序照 `savesystem.nut:2467 startup()`（PC 分支，spec != psp/x360）：
        //   dialog.show("DIALOG_SAVE_NOTICE")  → ::wait(60 * 2)   = **120 帧 / 2.0 秒**
        //   dialog.show("DIALOG_LOADING")      → 读档耗时（我们数据已加载好，只留可见时间）
        //   失败才补 "DIALOG_LOAD_FAILED_STARTUP" + wait(120)
        //   → dialog.hide()
        // 之前用的是 DIALOG_SAVING / DIALOG_READING：前者是**游戏内存档**的提示，后者是 PSP 专用分支，都不是启动路径。
        renderer.setDialogKey("NOTIFY_normal", "DIALOG_SAVE_NOTICE")
        ui.postDelayed({
            // 第一条先播 29 帧 hide（483ms）收掉，再弹第二条；不要在同一窗口里直接换字。
            renderer.clearDialog()
            ui.postDelayed({
                renderer.setDialogKey("NOTIFY_normal", "DIALOG_LOADING")
                ui.postDelayed({
                    renderer.clearDialog()
                    ui.postDelayed({
                        // EX408（用户："只把**静态**卡片画到视频后面，摩天轮/START 都不动；
                        // 而且要在视频**已经在播放**时才画，不然会先露几帧"）：
                        // 这里不再提前 setTitle(card)；卡片改在影片的 `onRenderedFirstFrame` 里画，
                        // 并且 `setTitleStatic(true)`（固定第 0 帧）。结束时解冻 → 正常动。
                        pacerKick()
                        view.requestRender()
                        playBootMovie("PM_bootMV", skippable = false) {
                            // EX409：影片结束才加载卡片。`finishBootMovie` 会先 cb()、等渲染器真的画出
                            // 卡片（`titleHasContent()`）再撤影片层 —— 所以既没有黑帧，摩天轮也不会提前跑。
                            renderer.setTitleStatic(false)
                            showTitleScreen()
                        }
                    }, 550)
                }, 800)
            }, 550)
        }, 2000)
    }

    /** 开始流程：先到 Press START 卡片（GL 画的原版界面）；点击后上移进菜单，待机自动播 OP */
    private fun showTitleScreen() {
        titleMode = true
        opEnabled = true          // EX397：回到卡片 = 重新武装"待机 30 s 播 OP"（PC titleLoop 同口径）
        pacerKick()
        renderer.setTitle("card")
        view.requestRender()
        // PC：titleLoop 在 titleMenu 之前就 playTitleBgm()，也就是 **Press START 卡片** 阶段就起
        // pm_bgm048（application.nut:601-617，TITLEBGM=pm_bgm048）。以前只在 enterMenu 起，晚了一拍。
        startTitleBgm()
        log("title: card")
        scheduleOp()
        if (resumePromptPending && debugBuild) {
            resumePromptPending = false
            ui.postDelayed({ maybePromptResume() }, 900L)
        }
    }

    /** 冷启动「继续上次」提示：默认焦点在否；是 → 用 SP 的当前行（onPause 已写 flags/bgm）恢复。 */
    private fun maybePromptResume() {
        if (!debugBuild) return   // 正式包不弹"继续上次"（用户要求；仅调试构建保留）
        // 验收脚本用 --ei fastboot 1 直开标题；此时不弹，避免挡住标题/读档自动验收
        if (intent?.getIntExtra("fastboot", 0) == 1) return
        if (titleMode != true || renderer.titleStateName() == null) return
        val sp = getSharedPreferences("save", 0)
        val rr = readResume()
        val sc = rr?.first ?: sp.getString("scene", "") ?: ""
        val liNow = rr?.second ?: sp.getInt("li", -1)
        if (sc.isBlank() || liNow < 0) return
        runCatching {
            renderer.setDialogTestText("检测到上次未完成的进度。\n是否继续上次的位置？")
            renderer.setDialogYesNo("YESNO_INIT", focusNo = false) { r ->
                runCatching { renderer.setDialogTestText(null) }
                if (r == 1) ui.post { resumeFromSp() }
                else log("resume prompt → 否（留在标题）")
            }
            view.requestRender()
        }
    }

    private fun resumeFromSp() {
        val sp = getSharedPreferences("save", 0)
        val rr = readResume()
        val sc = rr?.first ?: sp.getString("scene", "") ?: ""
        if (sc.isBlank()) return
        val fl = sp.getString("flags", null)
        if (fl != null) applyFlags(fl)
        exitTitleForGame()
        if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = rr?.third ?: (sp.getString("bgm", "") ?: "")
        pendingLi = rr?.second ?: sp.getInt("li", -1)
        pendingScene = sc
        log("resume prompt → 继续上次 " + sc + "#" + pendingLi)
        beginGame()
    }

    /** PC playTitleBgm()：起 pm_bgm048，并 setFileReaded(TITLEBGM)；卡片/菜单共用，幂等 */
    private fun startTitleBgm() {
        pool.execute {
            if (!AudioPlayer.isPlayingBgm()) decodeAndPlayBgm(TITLE_BGM)
            Flow.readed.add(TITLE_BGM)
        }
    }

    private fun legacyTitleOverlay() {
        if (::titleOverlay.isInitialized) { titleOverlay.visibility = View.VISIBLE; return }
        val ov = FrameLayout(this).apply { setBackgroundColor(0xFF0A0E15.toInt()) }
        // 背景：优先用「上次玩到哪」的缩略图，其次用一张事件 CG，都没有就纯色
        // 用固定的事件 CG（pm_ev001a，960×544）—— 自动存档缩略图常常是「刚切场景还黑着」的一帧，不适合当标题背景
        val bgBmp = runCatching {
            assets.open("webp/image/pm_ev001a.psb.m/pm_ev001a.webp").use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        log("title bg " + (bgBmp?.width ?: -1) + "x" + (bgBmp?.height ?: -1))
        if (bgBmp != null) {
            val iv = android.widget.ImageView(this).apply {
                setImageBitmap(bgBmp)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            }
            ov.addView(iv, FrameLayout.LayoutParams(-1, -1))
            ov.addView(View(this).apply { setBackgroundColor(0x99000000.toInt()) }, FrameLayout.LayoutParams(-1, -1))
        }
        // PC 风格：左侧竖排菜单 + 左上 wordmark（背景用事件 CG + 暗幕）
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(140, 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        col.addView(TextView(this).apply {
            text = "PLASTIC MEMORIES"; textSize = 26f; letterSpacing = 0.12f
            setTextColor(0xFFF5E7C9.toInt())
        })
        col.addView(TextView(this).apply {
            text = "剧本播放器 · Android 原生"; textSize = 12f
            setTextColor(0xFF8A93A5.toInt()); setPadding(0, 4, 0, 18)
        })
        // 菜单项：左侧一条金色竖条 + 文字，点击整行生效（PC 那种竖排列表）
        fun item(label: String, enabled: Boolean = true, act: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(560, -2).apply { bottomMargin = 2 }
            }
            row.addView(View(this).apply {
                setBackgroundColor(if (enabled) 0xFFC8B583.toInt() else 0x33C8B583)
            }, LinearLayout.LayoutParams(4, 36))
            row.addView(TextView(this).apply {
                text = label; textSize = 17f
                setTextColor(if (enabled) 0xFFEDEFF3.toInt() else 0xFF5A6272.toInt())
                setPadding(24, 7, 24, 7)
                isClickable = enabled
                if (enabled) setOnClickListener { pokeUi(); act() }
            }, LinearLayout.LayoutParams(-1, -2))
            col.addView(row)
        }
        fun gallery(tab: Int) {
            startActivity(android.content.Intent(this, GalleryActivity::class.java).putExtra("tab", tab))
        }
        item("继续游戏", hasSave || pendingScene != null) {
            ov.visibility = View.GONE
            beginGame()
        }
        item("开始新游戏") {
            getSharedPreferences("save", 0).edit().clear().apply()
            Flow.resetSlot()
            runCatching { ScheduleStore.initFlag0() }   // PC initFlag0：sys sc/costume 拷回本局 + 9 根置 15
            curBgm = ""; AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
            pendingScene = "pm00_01.txt|*start"; pendingLi = -1
            ov.visibility = View.GONE
            beginGame()
        }
        item("读取存档") { showSlots() }
        item("CG 鉴赏") { gallery(0) }
        item("音楽鉴赏") { gallery(1) }
        item("影片鉴赏") { gallery(2) }
        item("回想（日记）") { gallery(3) }
        item("设置") { showSettings() }
        item("退出") { finish() }
        // PC 标题界面会播 TITLEBGM（override.nut:6444 把它设成 "pm_bgm048"）
        // 原版 `playTitleBgm()`（application.nut:592-599）播完就 `setFileReaded(TITLEBGM)`，
        // `TITLEBGM = "pm_bgm048"`（override.nut:6444）⇒ 进标题界面即把这条曲子记成"已听"。
        // 不写这句，我们的全新存档会比原版**少**一条已读（MUSIC 第 44 号会一直空着）。
        pool.execute { if (!AudioPlayer.isPlayingBgm()) decodeAndPlayBgm(TITLE_BGM); Flow.readed.add(TITLE_BGM) }
        ov.addView(col, FrameLayout.LayoutParams(-1, -1))
        rootView.addView(ov, FrameLayout.LayoutParams(-1, -1))
        titleOverlay = ov
        log("title shown hasSave=" + hasSave)
    }

    /**
     * 导入 PC 的「已读 / 解锁」表（`Android/tools/make_unlocks.js` 产物）：
     *  · rdfile 400 位 → 193 个已读资源名（事件 CG / BGM / 影片）
     *  · rdscene 800 条 → 620 个场景的已读文本数（下标 ↔ scenelist.list[i]，已验证 0 条越界）
     *  · sysflag0 → 19 个全局解锁位（diary/movie/scn_end/costume…）
     * 只在本地还没有这些数据时导一次，之后以本地存档为准。
     */
    private fun loadUnlocks() {
        try {
            // 全新存档：不导入 PC 存档（否则 rdfile/rdscene/sysflag 一上来就是"通关过的"状态）
            if (freshSave) {
                renderer.setSceneReaded(sceneReaded)
                log("unlocks: fresh=1 → 跳过 unlocks.json 导入（rdfile/rdscene/sysflag 全空）")
                return
            }
            // 2026-10-27：**包内不再放默认存档**（unlocks.json / resume.json 已删除）。
            // 全局属性只从 save/0000 来；这里只保留"如果包里有旧文件就导入"的兼容路径。
            val text = runCatching {
                assets.open("unlocks.json").bufferedReader().use { it.readText() }
            }.getOrNull()
            if (text == null) {
                renderer.setSceneReaded(sceneReaded)
                log("unlocks: 包内无 unlocks.json（默认存档已移除）→ 只用 save/0000/SP")
                return
            }
            val j = JSONObject(text)
            val rd = j.optJSONArray("readedFiles")
            if (rd != null && Flow.readed.isEmpty()) for (i in 0 until rd.length()) {
                val e = rd.opt(i)
                val name = if (e is JSONObject) e.optString("name", "") else e?.toString() ?: ""
                if (name.isNotEmpty()) Flow.readed.add(name)
            }
            val sc = j.optJSONObject("scenes")
            if (sc != null) for (k in sc.keys()) {
                val o = sc.getJSONObject(k)
                sceneReaded[k] = intArrayOf(o.optInt("s", 0), o.optInt("t", 0))
            }
            // 回想（MEMORY/DIARY）的解锁判据查的是 **rdscene**（场景已读文本数），不是 rdfile
            // （`ReplayModeFunction.isCgView`，system.nut:1286-1318 + `isSceneReaded` savesystem.nut:949-952）。
            // 渲染器要这份表才能判 `isCgOpen`（StageRenderer.sceneReadedAt）。
            renderer.setSceneReaded(sceneReaded)
            val fl = j.optJSONObject("flags")
            if (fl != null) for (k in fl.keys()) {
                val key = "sys_" + k
                val v = fl.getDouble(k)
                val cur = Flow.sys[key]
                // 只补「值为 0、解锁表非 0」的全局位：旧版本的 flags JSON 里这些键存在但值是 0，
                // 老写法 containsKey 会直接跳过 ⇒ 升级后 costume/album/movie/diary/scn_end/sc*
                // 全变 0（写 systemdata 时丢解锁）。sc* 日程是 4 bit 状态，目前没有日程 UI 会改它，
                // 所以也按补种处理；接日程玩法后要改成"按状态合并"。
                val monotonic = k == "costume_00" || k == "isla" || k == "diary_00" || k == "movie_00" ||
                        k.startsWith("album_") || k.startsWith("movie_") || k.startsWith("diary_") ||
                        k.startsWith("scn_end_") || k.matches(Regex("sc[1-5]_[0-9]{2}"))
                if (cur == null || (cur == 0.0 && v != 0.0 && monotonic)) Flow.sys[key] = v
            }
            // 文字速度与自动间隔：引擎 envplayer.nut:3227/3228
            //   chStep   = (1 - textSpeed) * 50      → 每字毫秒
            //   autoWait = (1 - autoSpeed) * 2000    → 自动模式等待
            val cfg = j.optJSONObject("config")
            if (cfg != null) {
                val ts = cfg.optDouble("textSpeed", 0.6)
                val aspeed = cfg.optDouble("autoSpeed", 0.4)
                // EX441：下限放到 **0**（PC 的 6 档最快档就是 0ms = 整句瞬显），上限 50/2000 就是 PC 的两端
                val ms = Math.round((1.0 - ts) * 50.0).coerceIn(0L, 50L)
                setMsPerChar = ms
                renderer.setMsPerChar(ms)
                autoWaitMs = Math.round((1.0 - aspeed) * 2000.0).coerceIn(0L, 2000L)
                // 音量：不按 PC 配置设会削波（语音+BGM+SE 叠加），听起来就是爆音
                val vb = cfg.optDouble("bgmVolume", 0.6).toFloat()
                val vs = cfg.optDouble("seVolume", 0.6).toFloat()
                val vv = cfg.optDouble("voiceVolume", 0.6).toFloat()
                setVolMovie = cfg.optDouble("movieVolume", 0.6).toFloat()
                for (i in 1..9) voiceLevels["voiceMainChar$i"] = cfg.optDouble("voiceMainChar$i", 2.0 / 3.0).toFloat()
                voiceLevels["voiceSubMChar"] = cfg.optDouble("voiceSubMChar", 2.0 / 3.0).toFloat()
                voiceLevels["voiceSubFChar"] = cfg.optDouble("voiceSubFChar", 2.0 / 3.0).toFloat()
                // F2-4：CONFIG（save data）是音量的唯一权威。PC 音量只存 CONFIG（存档），
                // 不应被 Android「settings」prefs 覆盖 —— 旧调试对话框写过 volBgm/volSe/volVoice，
                // 会把 cfg 值盖掉（EX614：voice 被盖成 0.6 ⇒ 0.6×0.6=0.36）。
                // EX441：**每字毫秒也不再从这里覆盖** —— 该存的是 CONFIG 的 textSpeed（6 档，PC 口径），
                // 由 `applyConfigValue` 统一换算；旧调试对话框存过的 40/20/12 不是 PC 档位。
                setMsPerChar = ms
                setVolBgm = vb
                setVolSe = vs
                setVolVoice = vv
                renderer.setMsPerChar(setMsPerChar)
                AudioPlayer.setVolumes(setVolBgm, setVolSe, setVolVoice)
                log("speed: msPerChar=" + setMsPerChar + " autoWait=" + autoWaitMs +
                    " vol bgm=" + setVolBgm + " se=" + setVolSe + " voice=" + setVolVoice)
            }
            log("unlocks: files=" + Flow.readed.size + " scenes=" + sceneReaded.size + " flags=" + (fl?.length() ?: 0))
        } catch (e: Throwable) { log("unlocks load failed: " + e) }
    }

    /**
     * PC 存档 → 起点。resume.json 由 `Android/tools/make_resume.js` 生成：
     * point = curPoint 标签 → texts 下标 → 烘焙行的 tx → li（见 docs/PC存档格式.md §五）。
     */
    private fun applyResume(): Boolean = try {
        val j = JSONObject(assets.open("resume.json").bufferedReader().use { it.readText() })
        val sc = j.optString("scene", "")
        if (sc.isEmpty()) false else {
            pendingScene = sc
            pendingLi = j.optInt("li", -1)
            log("resume applied " + sc + " #" + pendingLi + " verified=" + j.optBoolean("verified", false))
            true
        }
    } catch (e: Throwable) { false }

    /** [[t0,d0],[t1,d1],…] → 扁平 FloatArray；没有就 null */
    private fun parseAx(a: JSONArray?): FloatArray? {
        if (a == null || a.length() < 4) return null
        val out = FloatArray(a.length())
        for (i in 0 until a.length()) out[i] = a.getDouble(i).toFloat()
        return out
    }

    /** 热启动也要认调试 extras（否则 `am start` 只会把 intent 投给已有实例、onCreate 不重跑） */
    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val it2 = intent ?: return
        val s = it2.getStringExtra("scn")
        val lb = it2.getStringExtra("lbl") ?: ""
        val sc = it2.getStringExtra("scene")
            ?: (if (s != null) s + "|" + (if (lb.isEmpty()) "*start" else "*" + lb) else null)
        log("onNewIntent scene=" + sc)
        if (sc == null) return
        pendingLi = it2.getIntExtra("li", -1)
        fadeOverride = it2.getIntExtra("fadems", 0)
        loadScene(sc)
    }

    private fun getScene(key: String): JSONObject? {
        cache[key]?.let { return it }
        return try {
            val s = assets.open("script/" + Flow.fileName(key)).bufferedReader().use { it.readText() }
            JSONObject(s).also { cache[key] = it }
        } catch (e: Throwable) { null }
    }

    /** EX581：PC `eval(evalstorage)` —— 本作只出现 `f.<字符串标志>`（如 to_skinship），返回其字符串值 */
    private fun evalStorageExpr(expr: String): String {
        val e = expr.trim()
        if (e.startsWith("f.")) {
            val v = Flow.str[e.substring(2)]
            if (v != null) return v.trim().lowercase()
        }
        return ""
    }

    private fun nextKeyOf(o: JSONObject): String? {
        val n = o.optJSONArray("next") ?: return null
        for (i in 0 until n.length()) {
            val e = n.getJSONObject(i)
            val cond = e.optString("e", "")
            if (cond.isEmpty() || Flow.evalCond(cond)) {
                // EX581（PC envplayer.nut:5943-5956）：evalstorage 动态求值目标 storage（如 f.to_skinship），target=""
                val es = e.optString("es", "")
                if (es.isNotEmpty()) {
                    val st = evalStorageExpr(es)
                    if (st.isNotEmpty()) return Flow.keyOf(st, "")
                }
                return Flow.keyOf(e.optString("s"), e.optString("g"))
            }
        }
        return null
    }

    private fun loadScene(key: String) {
        // EX677 B：换场/读档/新游戏前收尾选项（清 choices/waitingChoice/msgwin/screen，防残留）
        if (waitingChoice || renderer.choicesOpen()) finishChoicesForLeave()
        renderer.setMsgWinHidden(false)   // EX676 M1：换场/读档/新游戏恢复消息窗（防选项 BACK 后 suppressMsgWin 泄漏）
        // A7：剧本尾 evalstorage(f.to_skinship) → sel_skin_XX.ks 是占位场景；直接进艾拉房间（fromAdv）
        if (key.startsWith("sel_skin_")) {
            Flow.str["to_skinship"] = ""
            openSkinship(fromAdv = true)
            log("skinship: loadScene " + key + " → 进房间 fromAdv")
            return
        }
        // EX541：刚读过一个带 history 的档 ⇒ 认领场景历史并重建回想行（同一次 loadScene 内完成）
        if (GameSave.historyDirty) {
            GameSave.historyDirty = false
            adoptSceneHistory()
        }
        // EX667 ⑤c：离开当前场景才入史（PC addHistory 在 loadNextScene 开头；当前场景不入史；去重 guard 见 pushSceneHistory）
        val leavingKey = sceneKey
        val leavingEntry = curHistEntry
        if (leavingEntry != null && leavingKey.isNotEmpty() && key != leavingKey) {
            pushSceneHistory(leavingEntry)
            curHistEntry = null
        }
        var k = key
        stagePreviewT0 = 0L
        var guard = 0
        while (guard++ < 100) {
            val o = getScene(k)
            if (o == null) { status.text = "missing: $k"; return }
            // EX667 ⑤c：链式场景（while 继续到下一场景）→ 先把上一场景入史
            curHistEntry?.let { ce ->
                if (ce.sceneKey != k) { pushSceneHistory(ce); curHistEntry = null }
            }
            scene = o
            sceneKey = k
            // EX667 ⑤c（PC 5623-5626）：本周目起点 = 新游戏首场景（空时置当前场景；读档后由 save.start 预置，不随场景变）
            if (playStartKey.isEmpty()) { playStartKey = k; log("scene start: " + k + " (PC sceneStart=首场景)") }
            // EX423：进新场景先清舞台，避免闪上一屏的背景。
            // EX578（R3）：PC 每次进场景都 systemTransition(500)（envplayer.nut:5647-5650）——
            // 第一次进入才清舞台；之后的场景保留上一屏，交给首行的 tr 做抓屏淡出。
            if (anyLineShown) sceneEntryTransMs = 500 else renderer.resetStage()
            val pre = o.optJSONArray("pre")
            if (pre != null) for (i in 0 until pre.length()) Flow.runStmt(pre.getString(i))
            // EX667 ⑤c：当前场景快照（进入时 game/str + 本局 costume 位；PC setHistoryFlag 在场景 preeval 之后 5630/5801）——离开时入史
            if (curHistEntry == null) {
                curHistEntry = GameSave.HistEntry(k, -1, HashMap(Flow.game), HashMap(Flow.str), GameSave.liveCostumeBits())
                curSelIdx = -1
            }
            // EX676（PC startPoint=curPoint 场景进入时 5629/5682/5695/5710）：fresh 场景 startPoint=0；读档落点 startPoint=落点 point
            run {
                val ls0 = o.optJSONArray("lines") ?: JSONArray()
                // PC：load/回跳时 startPoint=curPoint（落点 point）→ 读档落在选项点不自动存；fresh/nexts → startPoint=null(-1)
                sceneStartPc = if (pendingLi >= 0) { if (pendingLoadedPoint >= 0) pendingLoadedPoint else 0 } else -1
                pendingLoadedPoint = -1
                curEvent = false
                if (pendingLi >= 0 && ls0.length() == 0) pendingLi = -1   // 0 行选项节点：读档落点已用于 startPoint，清掉防串到下一场景
            }
            lines = o.optJSONArray("lines") ?: JSONArray()
            li = 0
            if (lines.length() > 0) {
                val autoFirstLi = if (pendingLi >= 0) pendingLi.coerceIn(0, lines.length() - 1) else 0
                if (pendingLi >= 0) {
                    // 读档/跳转落到第 p 行：和普通翻行一样执行本行前置的 w/ew/mo（以前直接 show 跳过）
                    val p = pendingLi.coerceIn(0, lines.length() - 1); pendingLi = -1
                    val rp = lines.optJSONObject(p)
                    val rawW = (rp?.optInt("w", 0) ?: 0) + (rp?.optInt("ew", 0) ?: 0)
                    val w = if (skipMode && !autoMode) 0 else rawW
                    val mop = rp?.optInt("mo", 0) == 1
                    if (w > 0) {
                        val canPreview = rp != null && sceneEntryTransMs <= 0L &&
                            (rp.optInt("bt", 0) == 0 && rp.optInt("tr", 0) == 0 || rp.has("bgay") || rp.has("cgay")) &&
                            (rp.has("bg") || rp.has("c") || rp.has("cg") || rp.has("bgay") || rp.has("cgay"))
                        if (canPreview) previewStage(rp!!)
                        enterGap(p, w, mop)
                    } else if (mop && !(skipMode && !autoMode)) {
                        val trp = (rp?.optInt("bt", 0) ?: 0) + (rp?.optInt("tr", 0) ?: 0)
                        if (trp > 0 || !renderer.msgWinVisible()) { renderer.beginGapHide(); show(p) }
                        else enterGap(p, 500, true)
                    } else show(p)
                }
                else {
                    // EX583（R8 实机发现）：场景第一行自己的 pre 等待/关窗（@wait/envupdate wait/msgoff）
                    // 以前 loadScene 直接 show(0)，把 R3 烘的 w/ew/mo 丢了。首行也要先走 gap。
                    val r0 = lines.optJSONObject(0)
                    val rawW = (r0?.optInt("w", 0) ?: 0) + (r0?.optInt("ew", 0) ?: 0)
                    val w = if (skipMode && !autoMode) 0 else rawW
                    val mo0 = r0?.optInt("mo", 0) == 1
                    if (w > 0) {
                        // PC：draw 先应用舞台，wait 等对象动画跑完，say 才出字。首行无上一行可比 ⇒ 有等待且非整屏转场就先应用。
                        val canPreview = r0 != null && sceneEntryTransMs <= 0L &&
                            (r0.optInt("bt", 0) == 0 && r0.optInt("tr", 0) == 0 ||
                            r0.has("bgay") || r0.has("cgay")) &&
                            (r0.has("bg") || r0.has("c") || r0.has("cg") || r0.has("bgay") || r0.has("cgay"))
                        if (canPreview) previewStage(r0!!)
                        enterGap(0, w, mo0)
                    }
                    else if (mo0 && !(skipMode && !autoMode)) {
                        val tr0 = (r0?.optInt("bt", 0) ?: 0) + (r0?.optInt("tr", 0) ?: 0)
                        if (tr0 > 0 || !renderer.msgWinVisible()) { renderer.beginGapHide(); show(0) }
                        else enterGap(0, 500, true)
                    }
                    else show(0)
                }
                // EX677 A：场景自动存档（autoSaveMode&2；新场景首行；首行 stage 已应用/首句已排上后触发）
                runCatching { maybeSceneAutoSave(k, autoFirstLi) }
                // 读档/跳转补 BGM：换曲事件只写在【换曲那一行】，从中途恢复就再也碰不到了
                if (curBgm.isEmpty()) {
                    val b = bgmBefore(li)
                    if (b.isNotEmpty()) { curBgm = b; pool.execute { decodeAndPlayBgm(b) } }
                }
                return
            }
            val nk = afterScene(o)
            if (waitingChoice) return
            if (nk == null) { status.text = "END: " + o.optString("title", ""); return }
            if (nk.startsWith("|")) { status.text = "RETURN"; return }
            k = nk
        }
        status.text = "loop guard"
    }

    /**
     * EX541：读档后把 PC 的 `history[]` 变成我们的「场景快照 + 回想行」。
     * PC 的 history 是**场景级**的（scene + selidx + flags 快照），回想行要按场景重新从剧本里读；
     * 这里只重建最近 8 个场景（每个剧本 json 最大 ~1 MB，全量重建会卡 UI），更早的只保留快照。
     */
    /**
     * EX667 ⑤c：离开场景时入史（PC addHistory 4076-4160 / loadNextScene 5754-5763）。
     * EX676（R39）：按 PC **无条件 append**（无 last-same dedupe）；回环/重复进同一场景也追加；上限 50 丢最旧（erase(0)）。
     * historyRemoveMap 本作空（analyst 核）→ 不实现；读档 adopt 后 curHistEntry=null、loadScene 不 push → 读档→存/读→存 不追加当前场景。
     */
    private fun pushSceneHistory(entry: GameSave.HistEntry) {
        entry.selIdx = curSelIdx
        sceneHist.add(entry)
        while (sceneHist.size > 50) sceneHist.removeAt(0)
        log("sceneHist: leave " + entry.sceneKey + " → add selidx=" + entry.selIdx + " (n=" + sceneHist.size + ")")
    }

    /** EX667 ⑤c：读档后设置槽 playTime 基/本次会话起点/本周目起点（PC setSaveData 5515-5533） */
    private fun applyLoadedPlayState(gd: Map<String, Any?>) {
        gamePlayBaseSec = ((gd["playTime"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
        playSessionT0 = SystemClock.elapsedRealtime()
        playStartKey = GameSave.lastStart
        log("play state: base=" + gamePlayBaseSec + "s start=" + (playStartKey.ifEmpty { "(空→loadScene 首场景置)" }))
    }

    private fun adoptSceneHistory() {
        val hist = GameSave.lastHistory
        // EX667 ⑤c：读档后当前场景不入史（PC history 不含当前场景；离开时再入史）
        curHistEntry = null; curSelIdx = -1
        sceneHist.clear()
        history.clear()   // EX677 E：回想行不再在 adopt 时重建（旧：只取最近 8 场景）；openBacklog 时按 sceneHist 全量重建
        if (hist.isEmpty()) { log("history adopt: 空 history → sceneHist 清空（当前场景不入史）"); return }
        sceneHist.addAll(hist)
        log("history adopt: scenes=" + sceneHist.size + "（回想行 openBacklog 时按全 50 场景懒建）")
    }

    /** EX677 E（PC getHistoryInfo 4219-4323 / getHistoryData 4325-4372）：
     *  回想行 = sceneHist（最多 50 场景，全量）里每个场景的文本行 + select 场景的一行「選択肢:…」+ 当前场景已读行。
     *  · 普通场景：烘焙 lines 里每条文本行（t 非空）一行（name=s / text=t / voice=v），**不截断**；
     *  · select 场景：**一行**「選択肢:<所选选项>」（PC SELECT_HISTORY_PREFIX + text；selIdx<0 时按下一场景 key
     *    反查选项 target，反查不到「選択肢:選択中」）；不显示选项场景的台词（PC 同）；
     *  · 当前场景：lines[0..li] 的文本行（PC getHistoryLines = 已存 + curTextId）→ 读档落在句中时也只到读档句；
     *    当前场景未入史，select 场景当前也不显示「選択肢」行（PC 同）。
     *  打开瞬间现建一次 O(场景数+行数)：旧实现逐行 append + 400 cap + adopt 只取最近 8 场景 + 无 select 行。 */
    private fun buildBacklogRows(): List<Triple<String, String, String>> {
        val t0 = SystemClock.uptimeMillis()
        val out = ArrayList<Triple<String, String, String>>()
        val n = sceneHist.size
        for (i in 0 until n) {
            val e = sceneHist[i]
            val o = runCatching { getScene(e.sceneKey) }.getOrNull()
            if (o == null) { log("backlog rows: skip unknown scene '" + e.sceneKey + "'"); continue }
            val sel = o.optJSONArray("sel")
            if (sel != null && sel.length() > 0) {
                out.add(Triple("", selectHistoryText(e, sel, if (i + 1 < n) sceneHist[i + 1].sceneKey else sceneKey), ""))
                continue
            }
            val ls = o.optJSONArray("lines") ?: continue
            for (k in 0 until ls.length()) {
                val lo = ls.optJSONObject(k) ?: continue
                val t = lo.optString("t", "")
                if (t.isEmpty()) continue
                out.add(Triple(lo.optString("s", ""), t, lo.optString("v", "")))
            }
        }
        // 当前场景：已读到的文本行（含读档落点那一句；li<0 = 还没显示过 → 无）
        val cur = scene
        if (cur != null) {
            val ls = cur.optJSONArray("lines")
            if (ls != null && li >= 0) {
                val last = li.coerceIn(0, ls.length() - 1)
                for (k in 0..last) {
                    val lo = ls.optJSONObject(k) ?: continue
                    val t = lo.optString("t", "")
                    if (t.isEmpty()) continue
                    out.add(Triple(lo.optString("s", ""), t, lo.optString("v", "")))
                }
            }
        }
        log("backlog rows build: scenes=" + n + " rows=" + out.size + " ms=" + (SystemClock.uptimeMillis() - t0) + " curLi=" + li)
        return out
    }

    /** EX677 E（PC getHistoryInfo select 分支 4261-4300）：select 场景回想行 = "選択肢:" + 选项文本 / "選択肢:選択中" */
    private fun selectHistoryText(e: GameSave.HistEntry, sel: JSONArray, nextKey: String): String {
        val prefix = "選択肢:"
        val working = "選択中"
        val idx = e.selIdx
        if (idx >= 0 && idx < sel.length()) return prefix + sel.optJSONObject(idx)?.optString("t", "")
        if (nextKey.isNotEmpty()) {
            for (j in 0 until sel.length()) {
                val c = sel.optJSONObject(j) ?: continue
                val s = c.optString("s", "")
                val g = c.optString("g", "")
                if (s.isEmpty() && g.isEmpty()) continue
                if (Flow.keyOf(s, g) == nextKey) return prefix + c.optString("t", "")
            }
        }
        return prefix + working
    }

    /** 这一行之前最近一次出现的 BGM（含本行） */
    private fun bgmBefore(idx: Int): String {
        var b = pendingBgm
        val last = min(idx, lines.length() - 1)
        for (i in 0..last) {
            val s = lines.optJSONObject(i)?.optString("bgm", "") ?: ""
            if (s.isNotEmpty()) b = s
        }
        pendingBgm = ""
        return b
    }

    private fun afterScene(o: JSONObject): String? {
        val post = o.optJSONArray("post")
        if (post != null) for (i in 0 until post.length()) Flow.runStmt(post.getString(i))
        val sel = o.optJSONArray("sel")
        if (sel != null && sel.length() > 0) {
            if (o.optString("st", "") == "schedule") { openScheduleFallback(o); return null }
            showChoices(sel); return null
        }
        return nextKeyOf(o)
    }

    /**
     * 选择支：半透明遮罩 + 深色描边按钮（原来只有两个灰方块，压在画面上很难看）。
     * 按钮宽度跟舞台走（屏宽 72%，上限 1100px），长文案自动换行。
     */
    /**
     * EX590 M3：日程入口占位。正式 pm_schedule 面板没接前，先用 Android 列表把
     * 69 条日程列出来，选中即按 PC calDecideSchedule 写标志并跳 PM 剧本。
     */
    private fun openScheduleFallback(o: JSONObject) {
        runCatching { ScheduleStore.load(assets) }
        // --ei schedall 1：把全部日程 sc 置 3（已开），存一个「全通关档」便于验收日程地图。
        if (intent?.getIntExtra("schedall", 0) == 1) {
            for (it in ScheduleStore.items) {
                ScheduleStore.sceneLabel2Num(it.label)?.let { n -> Flow.setGameArrayFlag("sc" + n.first, n.second, 3, 4) }
            }
            Flow.str["clear_scn"] = ""
            Flow.str["schedule_next"] = ""
            autoSavePc()
            log("schedule: schedall → 全通关档已写（" + ScheduleStore.items.size + " 个 sc=3）")
        }
        // A1/A5/A11：日程调试开关（release 下 dbgInt 恒返回默认值，等价于「不解析 extra」）
        renderer.schedSttNew = dbgInt("schedstt", 1) != 0
        renderer.schedClampNew = dbgInt("schedclamp", 1) != 0
        renderer.schedDim = dbgInt("scheddim", 0) != 0
        renderer.schedAnimOn = dbgInt("schedanim", 1) != 0
        renderer.schedGlossOn = dbgInt("schedgloss", 1) != 0
        renderer.bmIdx4On = dbgInt("bmidx4", 1) != 0
        renderer.schedAnimSpeed = (dbgInt("schedspd", 50)).coerceIn(10, 200) / 100f   // EX630：百分比，默认 50=半速
        // A6：--ei schedday N 临时把今天设为第 N 天（1..23），便于验收多天日历
        val schedday = dbgInt("schedday", 0)
        if (schedday in 1..23) Flow.game["schedule_day"] = (schedday - 1).toDouble()
        // 不能在每次开日程时重种 9 个根（会覆盖旧档）：根初始化只在 initFlag0 做一次。
        runCatching { ScheduleStore.migrateScStates() }   // PC setupScreen()：sc 迁移 + clear_scn/openTree 解锁
        runCatching { ScheduleStore.onScheduleOpen() }    // PC setupScreen() 的 md12 / md14-17（按已开日程数）
        scheduleFallbackScene = o
        waitingChoice = true
        // EX608/A6：先到日历（phase 0），点「今天」格后才进地图（phase 1）
        choices.removeAllViews()
        choices.visibility = View.GONE
        renderer.schedulePhase = 0
        renderer.calFocusDay = ScheduleStore.currentDay()   // EX634：日历焦点初始=今天
        // PC createCursor（8481-8499）：初始选中 clear_scn，无则 1-01。
        val csLbl = Flow.str["clear_scn"]
        val initSel = if (!csLbl.isNullOrBlank()) ScheduleStore.label2index(csLbl) else -1
        renderer.scheduleSelected = (if (initSel >= 0) initSel else ScheduleStore.label2index("1-01")).coerceIn(0, ScheduleStore.items.size - 1)
        renderer.scheduleCamX = 0f
        renderer.scheduleCamY = 0f
        renderer.scheduleVelX = 0f
        renderer.scheduleVelY = 0f
        renderer.scheduleFadeIn()
        renderer.setScreen("pm_schedule", "normal")
        log("schedule: open map n=" + ScheduleStore.items.size + " sel=" + renderer.scheduleSelected)
        pacerKick(); view.requestRender()
        // EX677 A/C：日程选项首显自动档（bit1 + startPoint；缩略图=当前屏含日程 UI；pick 不再存）
        ui.removeCallbacks(scheduleAutoSaveRun)
        ui.postDelayed(scheduleAutoSaveRun, 620L)
    }

    /** 离开日程：选中框已改由 StageRenderer 在 GL 里画，这里不再需要 native overlay（EX630 移除）。 */
    private fun hideScheduleInfo() {
        // no-op：GL 选中框随 schedulePhase 离开自动消失
    }
    /** PC ScheduleFunction.calDecideSchedule：写 schedule_his/next/okigae/to_skinship/sc，然后走 nexts */
    private fun pickSchedule(idx: Int) {
        // A3：PC 无 alreadySelectedSet 硬拦截（hisList 只用于日历图标）；这里仅记日志，不再 return
        if (ScheduleStore.alreadySelectedSet().contains(idx)) log("schedule: idx=" + idx + " 本周目已选（PC 无此拦截，仅记日志）")
        val o = scheduleFallbackScene ?: return
        val item = ScheduleStore.items.getOrNull(idx) ?: return
        val n0 = ScheduleStore.sceneLabel2Num(item.label)
        val sc = n0?.let { Flow.getGameArrayFlag("sc" + it.first, it.second, 4) } ?: 0   // A4：读原始 sc，别用 iconParam（allSeen 恒 3 会全拒）
        // EX650：PC decide()（override.nut:8834-8858）——不可选时播「シナリオ選択不可/ng」弹窗（不再静默 return）
        if (sc == 0) { log("schedule: idx=" + idx + " 未开放(sc=0) → ng 弹窗"); renderer.scheduleNg(); view.requestRender(); return }
        if (sc == 3) { log("schedule: idx=" + idx + " 已通关(sc=3) → ng 弹窗"); renderer.scheduleNg(); view.requestRender(); return }   // PC decide 8834-8837
        if (item.label == "2-22" && !(renderer.isAllSeen() || ScheduleStore.isTukasaBirthday())) { log("schedule: idx=" + idx + " 2-22 非生日 → ng 弹窗"); renderer.scheduleNg(); view.requestRender(); return }   // PC decide 8839-8842 / isTukasaBirthday 的 ::allSeen
        // A3：PC decide()（override.nut:8860）confirm(YESNO_SCHEDULE_JUMP)，确认后才写档并跳转
        renderer.setDialogYesNo("YESNO_SCHEDULE_JUMP", focusNo = false) { r ->
            if (r != 1) { view.requestRender(); return@setDialogYesNo }
            // EX651（用户："弹窗没消失的时候舞台就出来了"）：PC 的 confirm() 是阻塞的——hide 播完才返回、才走
            //   calDecideSchedule/onExit。这里以前点「是」立刻 cb → decideSchedule（clearScreen+loadScene），
            //   而弹窗 hide 才刚起步（60ms 后才 clearDialog、再淡出 ~0.5s）⇒ 舞台露在淡出的弹窗后面。
            //   改成：等 renderer.dialogOpen() 变 false（hide 播完）再切剧本。
            waitDialogClosedThen { decideSchedule(idx, o, item) }
        }
        view.requestRender()
    }

    /** EX651：等弹窗 hide 播完（dlgState 清空）再执行 action；最多等 ~2s 兜底。 */
    private fun waitDialogClosedThen(action: () -> Unit) {
        var tries = 0
        val run = object : Runnable {
            override fun run() {
                if (!renderer.dialogOpen() || tries++ >= 60) { action(); return }
                ui.postDelayed(this, 30L)
            }
        }
        ui.postDelayed(run, 30L)
    }

    /** PC decide() 确认后的落点（原 pickSchedule 后半段：写档 + 跳转）。 */
    private fun decideSchedule(idx: Int, o: JSONObject, item: ScheduleStore.Item) {
        val day = ScheduleStore.currentDay()
        val dayIdx = day - 1
        val next = "PM" + item.label + ".txt"
        Flow.setGameArrayFlag("schedule_his", dayIdx, idx, 8)
        if (item.type == 3) {
            Flow.str["schedule_next"] = "sel_okig_%02d.ks".format(dayIdx)
            Flow.str["okigae_next"] = next
        } else {
            Flow.str["schedule_next"] = next
        }
        Flow.str["to_skinship"] = "sel_skin_%02d.ks".format(dayIdx)
        runCatching { ScheduleStore.sceneLabel2Num(item.label)?.let { n -> Flow.setGameArrayFlag("sc" + n.first, n.second, 3, 4) } }   // PC decide 8878：决定即写 sc=3
        scheduleFallbackScene = null
        waitingChoice = false
        hideScheduleInfo()
        log("schedule: pick idx=" + idx + " label=" + item.label + " type=" + item.type +
            " day=" + day + " next=" + next)
        // EX677 A：PC 仅在选项首显自动存（openScheduleFallback 的 scheduleAutoSaveRun）；pick 不存（移除旧 autoSavePc）
        // EX624（验收截图）：决定后必须清掉 pm_schedule 整屏面板 + 相位归零，否则 StageRenderer 整屏面板分支
        // 一直 drawScreen 后 return、ADV 场景永远不渲染（截图左上角已跳 pm1-01、画面仍停在日程地图）。
        // 转场安全：clearScreen 只清 screenStateName、不动 bgFiles/chars，loadScene 的 systemTransition(500)
        // 仍用上一 ADV 舞台做淡出，不会黑闪；确认框由 ADV 分支继续画到 60ms 后 hide。
        renderer.schedulePhase = 0
        renderer.clearScreen()
        val nk = nextKeyOf(o)
        if (nk == null) { status.text = "END(schedule): " + o.optString("title", ""); return }
        if (nk.startsWith("|")) { status.text = "RETURN"; return }
        loadScene(nk)
    }

    private fun showChoices(sel: JSONArray) {
        // F1-6（PC）：打开选项 = 自动 cancelAuto + 关 SkipFlag（sel 分支不进 autoRunnable 推进）。
        // 先关 AUTO/SKIP、再置 waitingChoice，避免 autoRunnable 在选项面板里继续抽台词。
        if (autoMode || skipMode) {
            autoMode = false
            skipMode = false
            if (::autoBtn.isInitialized) autoBtn.alpha = 0.5f
            if (::skipBtn.isInitialized) skipBtn.alpha = 0.5f
            ui.removeCallbacks(autoRunnable)
            syncBadges()
        }
        waitingChoice = true
        choices.removeAllViews()
        choices.visibility = View.GONE
        // EX502（用户："做游戏的选项选择框，游戏有素材"）：不再用 Android Button —— 换成数据驱动面板
        // （pm_envselect 的 SELECT1..10 行 + textfont16 文字；命中走 choiceHitAt，确认后 autoSavePc + loadScene）。
        // EX581（R6）：PC 的 sel 项带 exp（选中后执行）和「有没有 storage/target」——
        // 换装类的 15 项没有 storage/target，PC 是「执行 exp 后留在本场景走 nexts」，不是跳到空 label。
        val items = ArrayList<StageRenderer.ChoiceRow>(sel.length())
        for (i in 0 until sel.length()) {
            val c = sel.getJSONObject(i)
            items.add(StageRenderer.ChoiceRow(
                c.optString("t", "…"), c.optString("s", ""), c.optString("g", ""),
                c.optString("e", ""), c.optInt("j", 1) == 1
            ))
        }
        choiceMenuAllowed = items.any { it.jump }   // EX677 B：普通 jump 选项可开 ≡；无 jump（okigae 等）不可
        renderer.choiceReadKeys = choiceReadSet
        renderer.choiceHoverForce = (intent?.getIntExtra("chover", -1) ?: -1)
        renderer.setMsgWinHidden(true)   // EX676（R1/PC tag_msgoff）：选项显示期间隐藏消息窗（屏上正常态即无消息窗；捕获帧同态，不闪）
        renderer.openChoices(items)
        pacerKick()
        view.requestRender()
        log("choices: panel open n=" + items.size)
        // EX676（PC onFirstSelectShow 5162-5170 / execAutoSave 3385-3401）：选项**首显 show 完(30f≈500ms)** 时自动存档一次
        // （在选/exp 之前，不烘入选项副作用）；缩略图=捕获合同「场景+选项面板」（pm_envselect；隐藏消息窗/菜单/面板/弹窗）；
        // 每次选项只存一格（pickChoice 不再 autoSavePc）；条件 curPoint>startPoint（读档落在选项点不存）；autoSaveMode 位 Android 未存 → 选项总是存（item4）。
        ui.removeCallbacks(optionThumbRun)
        optionSaveSeq++
        optionSavePending = true
        ui.postDelayed(optionThumbRun, 560L)
        // EX667/EX676：选项已读位 —— rdscene[sceneId].select |= 1<<idx（PC setSelectReaded）；先按当前 sceneReaded 位补 SP 集合
        val selBits0 = sceneReaded[sceneKey]?.getOrNull(0) ?: 0
        if (selBits0 != 0) for (i in items.indices) if (((selBits0 shr i) and 1) != 0) choiceReadSet.add(items[i].readKey())
    }

    /** EX502：点中选项面板的某一行 → 存档 bit0 + 跳转（与旧 Button 版同一语义） */
    private fun pickChoice(idx: Int) {
        val row = renderer.choiceOf(idx) ?: return
        // EX676：选了就取消未完成的选项自动档（PC：show 未完/已选不再 onFirstSelectShow 存）
        ui.removeCallbacks(optionThumbRun)
        optionSavePending = false
        optionSaveSeq++
        pickChoiceProceed(idx, row)
    }

    private fun pickChoiceProceed(idx: Int, row: StageRenderer.ChoiceRow) {
        renderer.setMsgWinHidden(false)   // EX676（R1）：选后恢复消息窗（下一场景/同场景台词正常显示）
        renderer.closeChoices()
        waitingChoice = false
        // EX667 ⑤c（PC 5894-5897 next.selidx）：所选行号 0..（留在本场景）/离开时入史；未选场景 -1
        curSelIdx = idx
        // EX518：登记"这个选项选过" → 下次显示为已读橙；EX581 用 readKey（无跳转项按文案区分）
        runCatching {
            choiceReadSet.add(row.readKey())
            getSharedPreferences("save", 0).edit().putStringSet("readchoice", choiceReadSet.toHashSet()).apply()
        }
        // EX676（PC setSelectReaded）：rdscene[sceneId].select |= 1<<idx 入 systemdata（读档/跨设备也认；SP readchoice 保留兼容）
        runCatching {
            val rec0 = sceneReaded[sceneKey]
            val sel0 = rec0?.getOrNull(0) ?: 0
            sceneReaded[sceneKey] = intArrayOf(sel0 or (1 shl idx.coerceIn(0, 29)), rec0?.getOrNull(1) ?: 0)
            writeSystemData()
            log("choice readed: rdscene[" + sceneKey + "].select |= 1<<" + idx + " → 0x" + Integer.toHexString(sel0 or (1 shl idx.coerceIn(0, 29))))
        }.onFailure { log("choice readed write fail: " + it) }
        // EX581（PC envplayer.nut:5894-5913）：先执行选中项的 exp（如换装 f.costume=N）
        if (row.exp.isNotEmpty()) {
            runCatching { Flow.runStmt(row.exp) }
                .onFailure { log("choice exp fail: " + row.exp + " " + it.message) }
            log("choice exp: " + row.exp)
        }
        // EX676：不再 autoSavePc()（PC 只在选项首显存一次；选后不存、不烘 exp 副作用）
        if (row.jump) {
            loadScene(Flow.keyOf(row.s, row.g))
        } else {
            // EX581（PC envplayer.nut:5915-5924）：没有 storage/target ⇒ next=null ⇒ 走场景 nexts
            val o = scene
            val nk = if (o != null) nextKeyOf(o) else null
            if (nk == null) status.text = "END(choice): " + (o?.optString("title", "") ?: "")
            else if (nk.startsWith("|")) status.text = "RETURN"
            else loadScene(nk)
        }
        pacerKick(); view.requestRender()
        log("choices: pick " + idx + " jump=" + row.jump + " " + row.s + "/" + row.g + " exp=" + row.exp)
    }

    /** EX441：自动模式"整句停留"的起算时刻（= 文字打完那一拍）。0 = 还没打完 */
    private var autoRevT0 = 0L
    /**
     * EX576（PC envplayer.nut:4759-4800）：AUTO 的翻页时刻 = max(语音结束, 打字结束 + autoWait)。
     * PC 在 waitKey 进门时先算 endTick = now + autoWait，等完语音后只用「剩余时间」。
     * 我们以前是「等完语音再起 autoWait」⇒ 每句多停 1.2s（EX550 修“偏快”时过度补偿）。
     */
    private var autoEndTick = 0L
    /** EX577：进后台的时刻（0 = 在前台）；恢复时用它把渲染器的墙钟起点整体后移 = PC 的冻结语义 */
    private var pausedAt = 0L
    /** EX578（R3）：两句台词之间的等待/关窗（PC `@wait` / envupdate wait / msgoff） */
    private var gapTarget = -1
    private var gapEndAt = 0L
    private var gapPausedLeft = 0L
    private val gapRunnable = object : Runnable { override fun run() { finishGap() } }
    /** EX578：进入新场景的 systemTransition 500ms（PC envplayer.nut:5647-5650） */
    private var anyLineShown = false
    private var sceneEntryTransMs = 0
    /** EX579（R4）：delayrun 行内事件的世代号 —— 换句/换场即作废旧定时 */
    private var dvGen = 0
    /** EX581（R6）：场景尾 blacktrans / 整帧转场 —— 挂到下一场景首行 [总时长, begin, 颜色] */
    private var pendingExitBt: IntArray? = null
    private var pendingExitTr = 0
    private var pendingExitRule = ""
    private var pendingExitVague = 64
    /** EX587：场景尾 msgoff + blacktrans ⇒ 下一场景转场期间也隐藏消息窗 */
    private var pendingExitHideWin = false

    private val autoRunnable = object : Runnable {
        override fun run() {
            if (!autoMode && !skipMode) return
            if (exo != null || waitingChoice) { autoRevT0 = 0L; autoEndTick = 0L; ui.postDelayed(this, 150); return }
            // EX538（③ backlog 关闭闪烁的取证假设）：面板/菜单/弹窗开着时 ADV **不该推进** ——
            // PC 的 isSystemSkipDisable()（envplayer.nut:3196-3203）在 msgMode / 选项目时禁跳；
            // 我们原来照样推进 ⇒ 关面板那一窗可能正撞上换场（draw.log 里 chars 1→0→1，f=644–658）。
            if (renderer.backlogOpen() || renderer.choicesOpen() || renderer.saveLoadOpen() ||
                renderer.titlePanelOpen() || renderer.sysMenuOpen() || renderer.dialogYesNoOpen()) {
                autoRevT0 = 0L; autoEndTick = 0L
                ui.postDelayed(this, 100)
                return
            }
            // EX578：两句之间的等待/关窗期间不要推进
            if (gapTarget >= 0) { ui.postDelayed(this, 30); return }
            // 「跳过」只跳已读：碰到没读过的台词就停下（引擎的 skipMode 就是这个语义）
            if (skipMode && !autoMode && !curIsRead && !skipAll) {
                skipMode = false
                syncBadges()
                skipBtn.alpha = 0.5f
                autoRevT0 = 0L; autoEndTick = 0L
                log("skip stop: unread at " + sceneKey + " #" + li)
                return
            }
            // EX441（用户："config 的自动速度和 PC 一样吗"）：**整句停留从"打完字"起算**。
            // PC 的链路：打字循环退出（envplayer.nut:4986）→ 立刻 waitKey（:5010-5042）→
            // 在 waitKey 里才 `time = autoWait`（:4759）开始计时。以前我们从换行 show() 就起表，
            // 于是"停留"里白白吃掉整段打字时间（20ms × 字数），短句看起来像"没停就直接翻"。
            // EX458（P0-3，PC 口径）：SKIP 时 actSkipSpeed = skipSpeed = 0（envplayer.nut:3269/3372-3383）
            // ⇒ 每字 diffTime = chStep*0 = 0（:4908）⇒ 文字**瞬时**、转场停（:7158-7181）、
            // 每帧一行。以前我们固定 80ms/行、还先等打字机（20ms×字数）⇒ 慢 8~40 倍。
            if (skipMode && !autoMode) {
                renderer.revealNow()          // 整句瞬显（= PC textSkipMode）
                renderer.cutTransitions()     // 转场直接收掉（= PC stopTransition）
                autoRevT0 = 0L; autoEndTick = 0L
                skipCount++
                // EX539：每帧一行的取数口（PC 是 do-while 每帧跑一次；80ms 只有 12.5 行/秒）
                if (skipCount % 60 == 0) log("skip: " + skipCount + " lines (" + sceneKey + " #" + li + ")")
                next()                        // 一帧一行
                return
            }
            if (!renderer.revealed()) { autoRevT0 = 0L; autoEndTick = 0L; ui.postDelayed(this, 30); return }
            // EX550（P0-4）：PC 的 AUTO 先 `while(this.voice.getAllPlaying() && isAuto()) workSync()`
            // 等语音播完；但 EX576 按 PC 公式修正：**endTick 在打字结束时就算死**，
            // 等完语音后只用剩余时间 ⇒ 翻页时刻 = max(语音结束, 打字结束 + autoWait)。
            val now = android.os.SystemClock.uptimeMillis()
            if (autoMode && !skipMode && autoEndTick == 0L) autoEndTick = now + autoWaitMs
            if (autoMode && !skipMode && AudioPlayer.isVoicePlaying()) {
                autoRevT0 = 0L
                ui.postDelayed(this, 100)
                return
            }
            if (autoEndTick == 0L) autoEndTick = now + autoWaitMs
            if (now >= autoEndTick) { autoRevT0 = 0L; autoEndTick = 0L; next(); return }
            ui.postDelayed(this, 30)
        }
    }

    /** EX540：把 AUTO / SKIP 状态同步给渲染器的角标（pm_autoskip） */
    private fun syncBadges() { runCatching { renderer.setAutoSkipBadges(autoMode, skipMode) } }
    private fun scheduleAuto() {
        syncBadges()
        ui.removeCallbacks(autoRunnable)
        // EX441：换行只负责"重新上膛"，真正计时在 autoRunnable 里从 revealed() 那一刻起算。
        autoRevT0 = 0L; autoEndTick = 0L
        // 自动模式的间隔来自 PC 配置：envplayer.nut:3228 autoWait = (1 - autoSpeed) * 2000（默认 0.4 → 1200 ms）
        // EX539（PC 口径）：skip 是「每帧一行」（envplayer.nut:4945-4986 的 do-while 每帧一次），
        // 以前 80ms ⇒ 12.5 行/秒，比 PC 慢 4 倍；改 16ms ≈ 一帧。auto 仍是 30ms 的轮询。
        // EX545（用户：「快进速度太快了，与 pc 不符」）：16ms=60 行/秒 明显偏快。PC 的每条消息至少
        // 一次 setShowCount(max)+sync()（1 帧），还要过 onAfterMsg/delay 队列 ⇒ 实际约 2 帧/行。
        // 这里按 **2 帧**（32ms ≈ 31 行/秒）走，等子代理的 `work/_skip_report.md` 再定终值。
        if (autoMode || skipMode) ui.postDelayed(autoRunnable, if (skipMode) 33L else 30L)
    }

    /** 顶部三个按钮 3 秒后自动隐藏（不挡画面）；碰一下屏幕就回来 */
    private val hideBar = object : Runnable {
        override fun run() { bar.visibility = View.GONE }
    }

    /**
     * 返回键（里程碑 3/4）：EXTRA 的层级是
     *   看 CG → DIARY 正文页 → 页面板 → EXTRA 菜单（`pm_extra_panel` 单独）→ 标题菜单
     * 每一层都由渲染器按当前状态判断（见 StageRenderer.extraBack），不在这里重复状态机。
     */
    override fun onBackPressed() {
        // EX44（用户第 5 条）：启动影片 / OP 播放期间返回键也跳不过 —— 影片自己会播完，
        // 否则「按一下返回」等于退出整个 Activity（默认 super 行为），那是另一种跳过。
        if (bootOnEnd != null && !bootSkippable) {
            log("boot/op movie: back → 忽略（不可跳过，等播放结束）")
            return
        }
        // OP（START 待机 30s 后播）允许点一下取消；启动影片仍不可跳过（上面那条）。
        if (bootOnEnd != null) {
            skipMovie()
            return
        }
        // EX550（P0-2）：弹窗优先于一切面板 —— PC 的 YESNO 没有 ESC 兜底（confirmdialog.nut 只认按钮），
        // 以前 BACK 会先关掉下面的 CONFIG 面板、把确认框静默丢弃。现在弹窗开着就吞掉 BACK。
        if (renderer.dialogOpen()) {
            log("back: 弹窗开着 → 吞掉（PC 的 YESNO 无 ESC 兜底）")
            return
        }
        // EX677 B：系统菜单开着（含选项点 ≡/BACK 开菜单）→ BACK 只关菜单（播 out → onSysMenuClosed 恢复选项）；
        // 必须排在 choices 分支之前：选项隐藏时 choicesOpen() 已为 false，这里再兜一层保险。
        if (renderer.sysMenuOpen() && !renderer.titlePanelOpen()) {
            closeSysMenuNow()
            log("back: sysmenu open → close (restore choices on closed)")
            return
        }
        // EX677 B：选项点 BACK = PC selectCommands key12 → cmdSysMenu（普通选项：隐藏选项开菜单、关菜单恢复）；
        // 不允许开菜单的选项（okigae/日程等）→ 关选项+恢复消息窗（EX676 M1）
        if (renderer.choicesOpen()) {
            if (choiceMenuAllowed) {
                openSysMenuWithChoices()
                log("back: choices open → open sysmenu (hide choices; restore on close)")
            } else {
                waitingChoice = false
                renderer.setMsgWinHidden(false)
                renderer.closeChoices()
                pacerKick(); view.requestRender()
                log("back: choices open → closeChoices (menu not allowed)")
            }
            return
        }
        // EX452：回想面板 —— BACK 直接关（PC 的 bt_back 也是 exitProc，override.nut:103）
        if (renderer.backlogOpen()) {
            renderer.closeBacklog()
            if (waitingChoice) choices.visibility = View.VISIBLE
            pacerKick()
            view.requestRender()
            log("backlog close(panel)")
            return
        }
        // アイラの部屋（skinship）：返回标题菜单
        if (renderer.skinshipOpen()) {
            closeSkinship()
            return
        }
        // CONTINUE → LOAD 的 pm_saveload 面板：返回回标题菜单
        if (renderer.saveLoadOpen()) {
            closeLoadPanel()
            return
        }
        // EX425：系统菜单（PC 的 Del 屏）开着 ⇒ 返回键先关菜单，不能穿到"回标题"确认框。
        // EX441：**面板优先** —— 从菜单里点开 CONFIG/HELP 之后，BACK 该关的是面板，不是那个已经
        // 不在场上的菜单（以前菜单状态滞留 ⇒ BACK 被"关菜单"吞掉，面板永远关不掉）。
        if (renderer.titlePanelOpen()) { /* 落到下面那条去处理 */ }
        else if (renderer.sysMenuOpen()) {
            closeSysMenuNow()
            return
        }
        // CONFIG / HELP 开着：返回键播数据里的 `hide`（26 / 21 帧），播完自己回标题菜单（EX15）
        if (renderer.titlePanelOpen()) {
            // EX306（两级模型）：面板开着时 B 只**收起右面板**回 level 1，不关整个面板；
            // 已经在 level 1 才走下面那条 `hide` 回标题菜单。（取代 EX18 的"B 先回页签栏"）
            if (renderer.titlePanelName() == "config" && renderer.configPanelBusy()) {
                log("config B：右面板动画中 → 忽略")
                view.requestRender(); return
            }
            // EX320（用户："有选中蓝框时，点左侧先取消蓝框，再点一下收起面板"）：
            // 行上有蓝框时，B 也只把焦点收回页签栏（蓝框播 out），面板留着等下一次 B 才收。
            if (renderer.configPanelOpen() && !renderer.configOnTab()) {
                renderer.configCollapsePanel("back")     // 内部只收回焦点，不动面板
                log("config B：行上有蓝框 → 先收回焦点（面板不动）")
                extraSe("cursor", "CONFIG 收回焦点（B）")
                pacerKick()
                view.requestRender(); return
            }
            if (renderer.configCollapsePanel("back")) {
                log("config B：面板开着 → 收起右面板回 level 1（不关面板）")
                extraSe("cancel", "收起 CONFIG 右面板（B）")
                pacerKick()
                view.requestRender(); return
            }
            val closingPanel = renderer.titlePanelName()
            // EX305：EX304 的"两步式待定页签"已删（点击就地切页）—— 这里不再需要清标记。
            // PC 关闭只播面板自己的 hide（HELP 13f / CONFIG 26f），菜单一直在下面，
            // 没有整屏淡黑，也没有"图先消失、菜单再黑一下"。
            // EX311（用户："四个选项逐个向右渐变消失没出来"）：CONFIG 关面板**按数据的 26 帧**播，
            // 不再压成 8 帧 —— 压缩后四页签的错峰（数据 t=8/10/12/14 各淡出一行）只剩 1~2 帧，
            // 看起来就是"瞬间没了"。HELP 仍按 8 帧（它没有四行错峰）。
            // EX318（用户："面板收回的速度还是和 EXTRA 不符"）：EX316 把数据 26 帧按 26→31 等比放慢，
            // 结果**每帧位移只有数据的 84%**，看起来比 EXTRA 慢半拍。数据自己的 hide 在 t=0..15 就把左/右
            // 面板收掉（和 EXTRA 的 list_lay 一样是 15 帧可见段），所以这里**按数据 1:1 播**（26 帧 ≈433ms）；
            // 传 0 = 用数据 lastTime，不做时间轴缩放。
            val closeFrames = if (closingPanel == "config") 0f else 8f
            if (renderer.titlePanelBack(closeFrames)) {
                // EX310（用户："CONFIG 返回要和 EXTRA 一样"）：EXTRA 每条 back 分支都有一声 `cancel`
                // （`extraSe("cancel", …)`），CONFIG 关面板这条路以前**没有音效** —— 补齐。
                extraSe("cancel", "back → 关 " + closingPanel + " 面板（数据 hide 26f）")
                pacerKick()
                view.requestRender()
                log("title: back → " + closingPanel + " hide（PC 13/26f，菜单在下面）")
                return
            }
        }
        when (renderer.extraBack()) {
            // 过渡（页面 hide / 标签板 show|hide）期间：吞掉这次返回键（EX12-A，见 StageRenderer.extraBusy）
            "busy" -> { log("extra: back 过渡中 → 忽略"); view.requestRender(); return }
            // 关 CG = `done()` 的两拍（拍A 图淡到黑 32f + 拍B 黑淡出 31f），期间必须逐帧出图
            "cg" -> {
                extraSe("cancel", "back → 关 CG（done() → cancel）")
                pacerKick()
                view.requestRender(); return
            }
            // EX28-①：DIARY 正文页 → 播数据里的 `diary/hide`（31 帧：base/info 的 opa 在 t=16..30
            // 淡到 0、left_page 在 t=0..15 淡出），播完渲染器自己清 diaryIdx 回 MEMORY 的 21 格
            "diary-hide" -> {
                extraSe("cancel", "back → 关 DIARY 正文页")
                pacerKick()
                view.requestRender()
                log("extra: back → diary (hide 31f)")
                return
            }
            "diary" -> { view.requestRender(); return }
            "menu" -> { view.requestRender(); return }
            // 页面板 → 菜单：正在播数据里的 `hide`（31 帧），播完渲染器自己调 extraEnterMenu()
            "menu-hide" -> {
                extraSe("cancel", "back → 收起页面（hide 31f）")
                pacerKick()
                view.requestRender()
                log("extra: back → page (hide 31f)")
                return
            }
            "exit" -> {
                // PC：title_extra(cancel) 先 sysSave()，**存完再**回 main_menu。
                // 所以这里不立刻 setTitle；先弹 DIALOG_SAVING、写 0000，700ms 后再切菜单。
                pacerKick()
                sysSaveOnExtraExit { finishExtraExitToTitle() }
                log("extra: exit → sysSave → 之后回 title menu")
                return
            }
            // 菜单 → 标题：先播 `BG/hide`（31 帧，脚本 shutDown 重建 m_extraBg 用的就是这个状态），
            // 播完渲染器自己 setTitle("menu")，这里只保持渲染
            "exit-hide" -> {
                extraSe("cancel", "back → 退出 EXTRA（BG/hide 31f）")
                pacerKick()
                view.requestRender()
                log("extra: back → 播 BG/hide（31f）后回标题")
                return
            }
        }
        // 2026-11-09（实机交叉检查）：LOAD 面板里点过空槽位之后，`saveLoadOpen()` 已经是 false，
        // 于是返回键落到 `super.onBackPressed()` 把 Activity 结束掉 —— 用户看到的是「点一下槽位，
        // 再按返回就回桌面」。标题流程里 BACK 一律不退出（PC 也没有“返回退出”这个语义）。
        if (renderer.isTitle()) {
            // EX365（复核 P1-2/P1-3）：PC 里主菜单按 cancel 会回 Press START 卡片
            // （cancelFunc -> exitFunc -> result="title"，override.nut:1984-1994 / 2041-2044）；
            // CONTINUE 展开态则是先收起子层（changeMode -> hide3 17f，override.nut:1996-2033）。
            if (renderer.isSubOpen()) {
                renderer.collapseSubMenu()
                extraSe("cancel", "title back: collapse CONTINUE submenu (hide3 17f)")
                pacerKick()
                view.requestRender()
                log("title: back -> collapse CONTINUE submenu")
                return
            }
            if (renderer.titleStateName() == "menu") {
                // EX380（用户："菜单到卡片的时候会有黑幕，按导航栏返回会逐渐黑屏"）：
                // 菜单 BACK 回卡片要**先淡到黑**再切（之前是一帧直接切）。31 帧 = TITLE/hide 的 lastTime；
                // 切完再用 31 帧把黑罩淡回 0（卡片从黑里浮出，`TITLE/show` 也是 31 帧）。
                extraSe("cancel", "title back: menu -> card")
                renderer.startFade(hold = { true }, downFrames = 31f, upFrames = 31f, why = "menu2card") {
                    renderer.setTitle("card")
                    titleMode = true
                }
                pacerKick()
                view.requestRender()
                log("title: back -> press START card")
                return
            }
            log("title: back 忽略（卡片没有 cancel 按钮，PC TitleScreenUIFunc.MainLoop 也是空）")
            return
        }
        // EX364（巡检 P1-1）：游戏内 BACK 以前落到 super ⇒ **直接结束 Activity 回桌面**（无确认、不 sysSave）。
        // PC 的做法是 `cmdToTitle`（envplayer.nut:7188-7199）：`confirm(YESNO_TITLE, "no")` → 才 exitGame("totitle")。
        // 这里照抄：YESNO（默认「いいえ」）→「是」才写 systemdata 并回标题菜单；不再退出应用。
        if (renderer.dialogYesNoOpen()) {
            log("game: back → 弹窗开着，按「取消」处理")
            renderer.dialogPick(0)
            return
        }
        // EX508（用户 2026-11-22：「adv 主线按返回开的是 title 的弹窗，不是要打开系统菜单的吗」）：
        // ADV 里 BACK = **打开系统菜单**（PC 的 Del 屏）；回标题的确认框只在菜单里点 TITLE 那一行才弹。
        if (renderer.sysMenuOpen()) { closeSysMenuNow(); log("back: sysmenu open → close (restore choices on closed)"); return }
        if (!titleMode) {
            log("game: back → 系统菜单")
            openSysMenuWithChoices()
            renderer.sysMenuDisableMask = sysMenuDisableMask()   // EX614（F1-3）
            run { val sv = intent?.getIntExtra("syssel", -1) ?: -1; if (sv >= 0) renderer.forceSysMenuSel(sv) }
            extraSe("ok", "BACK 打开系统菜单")
            pacerKick()
            view.requestRender()
            return
        }
        super.onBackPressed()
    }

    /**
     * 键盘翻页/滚动（里程碑 4）。脚本用的是自己的 pad 位掩码
     * （`L/R = key 512/256`、`Up/Down = 64/128`，util.nut:448-475 的键表），Android 没有这套
     * 键值，但**方向键语义一致**，所以映射成 DPAD：
     *   KEYCODE_DPAD_LEFT(21)  → "prev"   （ALBUM 上一页 / DIARY 上一篇）
     *   KEYCODE_DPAD_RIGHT(22) → "next"
     *   KEYCODE_DPAD_UP(19)    → "up"     （MUSIC/MEMORY 往回滚一行）
     *   KEYCODE_DPAD_DOWN(20)  → "down"
     * 只在 EXTRA 打开时接管；其它状态原样交回系统（不改变剧本/标题的按键行为）。
     * 实测入口：`adb shell input keyevent 21|22|19|20`。
     */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // CONFIG 面板：上/下 = 行内光标（到边界再切页签，播数据里的 `trans_XtoY` 30 帧）、
        // 左/右 = 改值 ±1 档、Y = 恢复默认（`setDefaultValue()` 2737-2760）、PageUp/PageDown = 切页签
        // （脚本里页签是 L/R → `nextPage/prevPage`，2295-2304；这里左右被"改值"占了，所以用 Page 键
        //  走同一条 `nextPage/prevPage` 语义）。HELP 没有条目，只有 B 关闭。
        // `YESNO_INIT` 确认框开着时（EX19）：Y/A = 确认复原，N/B = 取消（什么都不改）
        if (renderer.configConfirming()) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_Y, android.view.KeyEvent.KEYCODE_A -> {
                    renderer.configConfirmYes(); log("config YESNO_INIT → 确认")
                    view.requestRender(); return true
                }
                android.view.KeyEvent.KEYCODE_N, android.view.KeyEvent.KEYCODE_B -> {
                    renderer.configConfirmNo(); log("config YESNO_INIT → 取消")
                    view.requestRender(); return true
                }
            }
        }
        if (renderer.titlePanelOpen() && renderer.titlePanelName() == "config") {
            // EX306：level 1 没有右面板，行/页签的键盘导航都没有对象（B 才关面板，走 onBackPressed）
            if (!renderer.configPanelOpen()) return super.onKeyDown(keyCode, event)
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                    // EX305：焦点落到页签栏（configFocusStep 到边界返回 false）时切页签 = 与点击同一条
                    // `changePage` 路径；音效按脚本 defaultMotionInfo.enter → sysse "cursor"（override.nut:32）。
                    val onTab = !renderer.configFocusStep(1)
                    if (onTab && renderer.configTabStep(1)) extraSe("cursor", "CONFIG 页签 ↓")
                    log("config ↓ row=" + renderer.configFocus() + " tab=" + renderer.configTab())
                    pacerKick()
                    view.requestRender(); return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                    val onTab = !renderer.configFocusStep(-1)
                    if (onTab && renderer.configTabStep(-1)) extraSe("cursor", "CONFIG 页签 ↑")
                    log("config ↑ row=" + renderer.configFocus() + " tab=" + renderer.configTab())
                    pacerKick()
                    view.requestRender(); return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val d = if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                    renderer.configChange(renderer.configFocus(), d)
                    log("config ±(" + d + ") row=" + renderer.configFocus())
                    pacerKick()
                    view.requestRender(); return true
                }
                // Y = 恢复默认（`setDefaultValue()` 2737-2760）：**先弹 `YESNO_INIT` 确认框**（EX19），
                // 确认（Y/A）才执行、取消（B/N）什么都不改
                android.view.KeyEvent.KEYCODE_Y -> {
                    renderer.configAskRestore()
                    log("config Y → YESNO_INIT 确认框")
                    pacerKick()
                    view.requestRender(); return true
                }
                android.view.KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (renderer.configTabStep(1)) extraSe("cursor", "CONFIG 页签 PageDown")
                    log("config page → tab=" + renderer.configTab())
                    view.requestRender(); return true
                }
                android.view.KeyEvent.KEYCODE_PAGE_UP -> {
                    if (renderer.configTabStep(-1)) extraSe("cursor", "CONFIG 页签 PageUp")
                    log("config page → tab=" + renderer.configTab())
                    view.requestRender(); return true
                }
            }
        }
        // EX374（复核 P2-12）：标题菜单的键盘/手柄上下移动 —— PC `MainLoop()` 里 pad key 64/128 调
        // `m_focus--/++` 并 `changeCursor()`（override.nut:1879-1920），`m_focus_max` 4（未通关）/ 5（通关）。
        // 手机没有实体键，这里只服务外接键盘/手柄；左右不参与（PC 菜单是单列）。
        if (renderer.isTitle() && renderer.titleStateName() == "menu" && !renderer.isSubOpen() && !renderer.titleHiding()) {
            val d = when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 1
                android.view.KeyEvent.KEYCODE_DPAD_UP -> -1
                else -> 0
            }
            if (d != 0) {
                val maxFocus = if (renderer.isIslaDisabled()) 4 else 5
                var f = renderer.titleParamIndex() + d
                if (f < 0) f = maxFocus
                if (f > maxFocus) f = 0
                renderer.setTitleParam(f)
                renderer.setHover(menuLabelOf(f))
                extraSe("cursor", "title DPAD " + (if (d > 0) "DOWN" else "UP") + " -> " + menuLabelOf(f))
                pacerKick()
                view.requestRender()
                log("title: dpad focus=" + f + " (" + menuLabelOf(f) + ")")
                return true
            }
        }
        if (renderer.extraIsOpen()) {
            val act = when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> "prev"
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> "next"
                android.view.KeyEvent.KEYCODE_DPAD_UP -> "up"
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> "down"
                else -> null
            }
            if (act != null) {
                val r = renderer.extraNav(act, "key")
                log("extra key " + act + " → " + (r ?: "无动作"))
                // 切换音：脚本 `defaultMotionInfo.touchEnable.enter` → `sysse.play("cursor")`（override.nut:32）。
                // 这里对应"焦点真的挪了一格"（MUSIC/MEMORY 格内上下移动，extraNav 返回 "focus:N"）；
                // "scroll:" 只滚窗口、脚本的 pageUp/pageDown 不写 m_focus（4571-4583 / 5597-5607）⇒ 不放。
                if (r != null && r.startsWith("focus:")) extraSe("cursor", "焦点 → " + r.removePrefix("focus:"))
                view.requestRender()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * 触摸时短暂显示顶部工具条（AUTO/跳过/回想/图鉴/存档）。
     *
     * **只在 ADV（正文）里显示**：这条工具条是本移植自己的调试/便利 UI，原版在标题卡、主菜单、
     * EXTRA 界面上**没有**它（PC 里 EXTRA 是 `motion/pm_extra_*.psb` 的整屏面板，界面上没有这些按钮）。
     * 不隐藏的话，点 EXTRA 的格子会被工具条吃掉（实测点 DIARY 第 1 格弹出工具条、正文页打不开）。
     */
    private fun pokeUi() {
        if (renderer.extraIsOpen() || renderer.isTitle()) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        ui.removeCallbacks(hideBar)
        ui.postDelayed(hideBar, 3000)
    }

    private fun tapAt(vx: Float, vy: Float) {
        // EX544（用户：「弹窗显示时还能点到下面的系统面板」）：弹窗是**模态**。
        // 弹窗自己的点击在 DOWN 分支就处理完了（`dialogHitResult` → `dialogPick`），
        // 这里必须整段吞掉 —— 否则 UP 会继续走下面的面板/菜单命中（实机就是这样点到系统菜单的）。
        if (renderer.dialogOpen()) return
        // 0) アイラの部屋（skinship）：退出 / 换装 / 选 uniform
        if (renderer.skinshipOpen()) {
            val p = renderer.screenToStage(vx, vy)
            val hit = renderer.skinshipHit(p[0], p[1])
            log("skinship tap " + p[0].toInt() + "," + p[1].toInt() + " → " + (hit ?: "miss"))
            when {
                hit == "close" -> log("skinship close 需要左下角长按 700ms")
                hit != null && hit.startsWith("tier:") -> {
                    // task-46 A2：fromAdv 禁点脸改档（PC override 11077：仅 !fromAdv 响应 32/16 键；fromAdv 时 tempLikability 固定=存档档位）
                    if (inSkinshipFromAdv) {
                        log("skinship affection face ignored (fromAdv; PC: 仅 !fromAdv 才响应改档)")
                    } else {
                        val t = hit.substringAfter("tier:").toIntOrNull() ?: 0
                        val now = renderer.selectSkinshipAffection(t)
                        log("skinship affection face -> " + now)
                        // 表情与人物状态绑定：脸 → tierName（好感度A/B/C 待機ポーズ）
                        try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.setTier && __dyn.setTier(" + now + ")", null) } catch (t2: Throwable) {}
                    }
                }
                hit == "costume" -> {
                    renderer.pressSkinshipButton(1)
                    // task-48 ②：PC R 排程 wait16(267ms) → kick@267 → hide(skinship_mode 16f) → show(costume_select_mode 26f) = 58f≈967ms；
                    // flat 原 280ms 才起 hide（=kick+13ms）→ 改 267 与 kick 同拍；hide 16f 完才 show 26f（StageRenderer）
                    requestCostumeMode(true, 267)
                    // 面板 show(26 帧≈430ms) 走完再拍快照贴到页面上层
                    // EX670（用户：红线平移起点有时不是点击前选中的位置；PC changeCostumeMode 传 focus=fcsCur）：
                    // 面板重开**不重置为 1** —— 保留上次焦点（skinSelUniform=上次选中/确认后=新格；选格未确认关闭再开也保留；
                    // 房间入口 resetSkinshipTransientState / openSkinship 才回 1=当前套 aa）。直接落到 sel（不滑），name/圆钮按 same。
                    val sel = skinSelUniform.coerceIn(1, 15)
                    skinNameShowRunnable?.let { ui.removeCallbacks(it) }
                    skinNameShowRunnable = null
                    renderer.resetSkinshipSelectedUniform(sel)   // 不播滑动：红框直接在上次焦点
                    val selSame = (SUIT_ORDER.getOrElse(sel - 1) { "aa" } == skinSuit)
                    renderer.showSkinshipUniformName(sel, skinCellX(sel), skinCellY(sel), selSame)
                    log("skinship: panel open keep focus sel=" + sel + " (PC fcsCur; no slide; same=" + selSame + "; skinSelUniform=" + skinSelUniform + ")")
                    // 面板打开：交给 setFrame 从当前位置缓动到默认位（不要先 resetChar 瞬跳）
                    pool.execute { decodeAndPlayBgm("pm_bgm021") { inSkinship } }
                    // PC 的 changeCostumeMode() 会 kickEmtMove(1) 把人物左移 StartOffsetX=-130（40 帧缓动）。
                    // 官方引擎路线的角色在页面里，位置只能从这边推：-130×0.75 舞台 px → ÷2.0833 → CSS px。
                    // 97.5 舞台 px 左移：screen = 97.5 × stageScale，再 /density 换成 CSS px。
                    // 旧值 -101.6 只对 2000×1200/density2 成立，这里按当前 view 推导。
                    val stageScale = minOf(view.width / 960f, view.height / 544f).coerceAtLeast(1f)
                    // PC kickEmtMove(-1) 的目标是 listOfsBase[0].x = StartOffsetX[0] = -130（舞台单位）
                    val dx = -130f * stageScale / resources.displayMetrics.density
                    // PC 的时序：按 R → 面板 show（26 帧）→ 等 16 帧 → kickEmtMove（40 帧 easeOutSin）。
                    // 这里 267ms 后开始缓动（PC kickEmtMove 40f≈667ms；EX-PC-align 650→667），和 StageRenderer 的 skinPanP 同步；不再瞬移。
                    val webOpen = skinWeb
                    // 2026-11-10（EX223）：PC 的 kickEmtMove 是**位置和 zoom 同一条缓动**回来的
                    // （override.nut:12340-12381 把 listOfs[0] 的 x/y/zoom 一起推向 listOfsBase）。
                    // EX221 是"先瞬时复位相机、再位置缓动"⇒ 用户看到人物先缩一下、然后才滑过去；
                    // EX222 索性不回 zoom。现在两边都交给同一条 650ms easeOutSin：
                    //   页面 = setFrame(...,zTo=1)（角色，缩放+位置一起走）
                    //   native = startSkinCamEase(650)（GL 背景轨，每帧推 skinCamScale）
                    ui.postDelayed({
                        // Round6（用户反馈回归）：不依赖 WebView！webdefer 下 skinWeb=null 也要走 650ms 缓动（原先 webOpen!=null 把整段跳过 → 人物瞬移/不缩放）
                        if (inSkinship) {
                            startSkinCamEase(667)
                            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
                                // 18d-2b：flat 角色同一 667ms(PC kickEmtMove 40f) easeOutSin 左移（frameX=-130 舞台单位→CSS px；drag 偏移清零）
                                renderer.setFlatFrameEase(skinFrameS, dx, skinFrameDy.toFloat(), 667)
                            } else webOpen?.evaluateJavascript("window.__native && __native.setFrame(" + skinFrameS + "," + dx + "," + skinFrameDy + ",667,1)", null)
                        }
                    }, 267)
                    extraSe("ok", "skinship costume")
                    webOpen?.let { wv -> ui.postDelayed({ if (inSkinship) pollSkinWebBounds(wv, 0) }, 1200) }
                    view.requestRender()
                }
                hit == "skinship" -> {
                    // EX670（R33 b）：L 关面板 → 取消 pending 的"滑完再出 name"runnable（焦点 skinSelUniform 保留=fcsCur；重开面板再显示）
                    skinNameShowRunnable?.let { ui.removeCallbacks(it) }
                    skinNameShowRunnable = null
                    renderer.hideSkinshipUniformName()
                    renderer.pressSkinshipButton(2)
                    // task-48 ②：PC L：wait16(267) → kick(-1) → hide(costume 21f) → show(skinship_mode 21f) = 58f≈967ms
                    requestCostumeMode(false, 267)
                    pool.execute { decodeAndPlayBgm("pm_bgm027") { inSkinship } }
                    val webClose = skinWeb
                    // 回房间同理：PC 的 kickEmtMove(-1) 也是 x→0 且 zoom→ZoomDef，同一条 650ms 曲线
                    ui.postDelayed({
                        // Round6：同样不依赖 WebView（webdefer 下也要 650ms 回中 + zoom→1）
                        if (inSkinship) {
                            startSkinCamEase(667)
                            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
                                renderer.setFlatFrameEase(skinFrameS, 0f, skinFrameDy.toFloat(), 667)
                            } else webClose?.evaluateJavascript("window.__native && __native.setFrame(" + skinFrameS + ",0," + skinFrameDy + ",667,1)", null)
                        }
                    }, 267)
                    extraSe("ok", "skinship mode")
                    webClose?.let { wv -> ui.postDelayed({ if (inSkinship) pollSkinWebBounds(wv, 0) }, 1200) }
                    view.requestRender()
                }
                hit != null && hit.startsWith("uniform:") -> {
                    val n = hit.substringAfter(':').toIntOrNull() ?: 0
                    val code = SUIT_ORDER.getOrElse(n - 1) { "aa" }
                    val same = (code == skinSuit)
                    // PC decideCostume：第一次点只改焦点 + 弹气泡；再点**同一格**才真正换。
                    if (n != skinSelUniform) {
                        // EX668 ③（PC cbFocusChange 11877-11914 + easeOutQuint + cursor/name 播 hide）：选格 = 红框从旧格滑 30f≈500ms + sysse cursor；
                        // name/确认圆钮在滑动期间收起，滑完才在新格出现（PC cursor hide→normal）→ 500ms 后 showSkinshipUniformName。
                        val oldSel = skinSelUniform
                        skinSelUniform = n
                        renderer.setSkinshipSelectedUniform(n)
                        renderer.hideSkinshipUniformName()
                        extraSe("cursor", "uniform " + oldSel + "→" + n + " focus (PC sysse cursor)")
                        skinNameShowRunnable?.let { ui.removeCallbacks(it) }
                        val nr = Runnable {
                            if (inSkinship && skinSelUniform == n) {
                                renderer.showSkinshipUniformName(n, skinCellX(n), skinCellY(n), same)
                                log("skinship: name bubble show at slide end (30f≈500ms; name+bt_circle 滑完才出新格; PC cursor hide→normal)")
                                view.requestRender()
                            }
                        }
                        skinNameShowRunnable = nr
                        ui.postDelayed(nr, 500L)
                        log("skinship: uniform " + n + " selected (再点一次才换; cursor move " + oldSel + "→" + n + "; name hide → +500ms show)")
                        view.requestRender()
                    } else {
                        // EX668 ③（R30）：same-suit 再点**不播 ok**；只有不同套确认才 ok + 换套
                        // EX668 ③（R30 C）：确认/same 分支先取消 pending 的“滑完再出 name”runnable → 否则它会在 hide start 后把 same 覆盖回 false，
                        // 造成 hide 后 bt_circle 回现/name 重显；确认后保持 same=true。
                        skinNameShowRunnable?.let { ui.removeCallbacks(it) }
                        skinNameShowRunnable = null
                        if (same) {
                            // EX670（R33）：same 分支取消滑动 → 红框瞬到当前焦点格（PC decideCostume curEaseStat=0）
                            renderer.resetSkinshipSelectedUniform(n)
                            renderer.showSkinshipUniformName(n, skinCellX(n), skinCellY(n), true)
                            log("skinship: suit " + code + " 已是当前套，跳过 (same-suit 再点不播 ok; PC decideCostume; focus snap=" + n + ")")
                        } else if (code in PACKAGED_SUITS) {
                            // EX670（R33）：确认 decideCostume：ok 一次 + 取消滑动瞬到 focus 格（PC curEaseStat=0）+ 圆钮/name 该套
                            renderer.resetSkinshipSelectedUniform(n)
                            renderer.showSkinshipUniformName(n, skinCellX(n), skinCellY(n), false)
                            extraSe("ok", "uniform " + n)
                            skinSuit = code
                            // 18d：flatroom 生效时由 flat 原生切套（GL 线程重建场景）；隐藏 WebView changeSuit 保持双轨
                            val flatOn = flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()
                            if (flatOn) {
                                // 调试：--ei flatsuitfail 1 让 flat 请求不存在的新套（"zz"）→ 验「新套加载失败保持旧套」路径（隐藏 WebView 仍收真实 code）
                                val flatCode = if (intent?.getIntExtra("flatsuitfail", 0) == 1) "zz" else code
                                // task-43/R16：先只播帘子 show；show 播满（全屏盖住）后 watchFlatSuitSwitch 同拍发 setFlatRoomCode + hidden WebView changeSuit
                                // （隐藏页若存在，show 期间不再后台加载新套抢 CPU/IO；fallback 时在 switch 起点/中止分支补发，仍能收到）
                                watchFlatSuitSwitch(code, flatCode)
                                log("skinship: suit → " + code + " (flatroom: curtain show first; switch + hidden WebView changeSuit after show full)")
                                val web = skinWeb
                                if (web != null) ui.postDelayed({ if (inSkinship && flatRoomFallback) pollSkinWebBounds(web, 0) }, 1500)
                            } else {
                                // legacy：WebView 可见 → changeSuit 立即发（同旧）
                                renderer.stopFukiTalk("costume switch (legacy)")
                                try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.changeSuit('" + code + "')", null) } catch (t: Throwable) {}
                                watchSuitBusy()
                                log("skinship: suit → " + code)
                                val web = skinWeb
                                if (web != null) ui.postDelayed({ if (inSkinship) pollSkinWebBounds(web, 0) }, 8000)
                            }
                        } else {
                            log("skinship: suit " + code + " 未打包（当前 " + PACKAGED_SUITS.joinToString("/") + "）")
                        }
                        view.requestRender()
                    }
                }
                hit == null && renderer.skinshipCharacterZone(p[0], p[1]) != null -> {
                    // 角色触摸已改到 OnTouchListener 的 down/up 状态机里处理（PC 11155-11348）：
                    // 这里只在「没走那条路」时兜底（例如页面转发的事件），不重复抽台词、不重复加好感度。
                    val zone = renderer.skinshipCharacterZone(p[0], p[1]) ?: "body"
                    if (USE_WEBGL_CHARACTER) {
                        skinWeb?.evaluateJavascript(
                            "window.__native && __native.touch(" + (vx / skinWebDpr) + "," + (vy / skinWebDpr) + ")",
                            null)
                    }
                    log("skinship: touch fallback → " + zone)
                    view.requestRender()
                }
            }
            return
        }
        // 0) pm_saveload 面板（LOAD / SAVE / QUICKLOAD）：点 6 格 —— LOAD 读档、SAVE 存档（EX363）
        if (renderer.saveLoadOpen()) {
            val p = renderer.screenToStage(vx, vy)
            val mode = renderer.saveLoadMode() ?: "LOAD"
            val pageHit = renderer.saveLoadPageHit(p[0], p[1])
            if (pageHit != 0) {
                applyLoadPage(loadPage + pageHit)
                return
            }
            val slot = renderer.saveLoadHit(p[0], p[1])
            log("saveLoad panel tap " + p[0].toInt() + "," + p[1].toInt() + " mode=" + mode + " → " +
                    (slot?.let { "slot" + (it + 1) } ?: "miss") + " page=" + loadPage)
            if (slot != null) {
                // EX381（B1）：按下那一格播 press（select=4），160 ms 后回到 over（还指着它）
                renderer.setSaveSlotSelect(slot, 4f)
                ui.postDelayed({
                    if (renderer.saveLoadOpen()) renderer.setSaveSlotSelect(slot, 2f)
                    view.requestRender()
                }, 160L)
                if (mode == "SAVE") {
                    onSaveSlotTap(loadPage, slot)
                } else {
                    onLoadSlotTap(loadPage, slot)
                }
            } else if (renderer.saveLoadOutside(p[0], p[1])) {
                // EX338：点黑区 = 退出。播 hide(16 帧) 后**必须把标题菜单接回来**，
                // 否则 clearScreen() 之后就是纯黑（用户："save 退出后黑屏"）。
            selSlot = -1
                renderer.clearSaveSlotSelect()   // EX381：关面板时清掉 6 格的 hover/press
                if (renderer.saveLoadClose()) {
                    loadPanelClosing = true
                    view.postDelayed({
                        if (loadPanelClosing) {
                            loadPanelClosing = false
                            // EX344：只把面板撤掉，标题留在原地（进入时就没清它）⇒ 退出即"进入时的画面"，
                            // 不重放 TITLEMENU/show。
                            // EX353（用户："退出还是先出现菜单再从黑变透明；不能直接改黑幕的透明度吗"）：
                            // PC 的做法（`override.nut:3835-3865 fade_in/fade_out`）就是**先有一张全黑图，
                            // 再把它的不透明度 255→0 每帧减 256/30≈8**（32 帧）。所以顺序必须是
                            // ① 先上黑幕（此时屏上还是面板的黑底）② 再撤面板 ③ 隔两帧才放行淡回 ——
                            // 反过来做（先 clearScreen）会漏出**一帧完整菜单**，看起来就是"先出现菜单再变黑再淡出"。
                            // EX359：**收起播完那一帧由渲染器自己接管**（见 saveLoadPhase 里的 startExitFade）——
                            // 这里不再做任何延时/清屏，避免"面板已撤、黑幕还没盖"的空档。
                            loadPanelClosing = false
                            view.requestRender()
                            log("load panel: closed → 渲染器接管：黑幕 → 32 帧淡回")
                        }
                    }, 340L)
                }
                view.requestRender()
            } else view.requestRender()
            return
        }
        // 1) EXTRA（GL 原版面板）：左侧四行 / 九宫格 / 翻页 / 看 CG 时点一下返回
        if (renderer.extraIsOpen()) {
            val p = renderer.screenToStage(vx, vy)
            val hit = renderer.extraHit(p[0], p[1])
            log("extra tap " + p[0].toInt() + "," + p[1].toInt() + " → " + (hit ?: "miss"))
            if (hit != null) { dispatchExtra(hit); return }
        }
        // 2) 标题（卡片/菜单）
        // 2026-11-09（实机交叉检查）：CONFIG/HELP 面板打开时会 `setTitle(null)` ⇒ `titleState==null`，
        // 原来只看 `isTitle()` 就漏了这条 ⇒ 面板内触摸全部落到剧本 `tap()`（日志里一条 config tap 都没有）。
        // 面板开着也必须走 tapTitle。
        if (renderer.isTitle() || renderer.titlePanelOpen()) { tapTitle(vx, vy); return }
        // EX559（用户：「打开 save/load/quick load/help/config 所有子层触碰失灵」）：
        // EX557 在 `tapAt` 开头整段吞掉了这些层，但 CONFIG/HELP 的行命中（`tapTitle`）与 SAVE/LOAD 的槽位命中
        // 都在 **tapAt 自己的后半段**里 ⇒ 全被判死。改成只在最后一步【推进正文】这里挡：
        // 菜单/面板/回想/选项/标题开着时，UP 不再驱动 ADV。
        if (renderer.sysMenuOpen() || renderer.titlePanelOpen() || renderer.saveLoadOpen() ||
            renderer.backlogOpen() || renderer.isTitle() || renderer.extraIsOpen()) return
        // EX583（R8 实机发现）：选项面板的命中分支就在 tap() 开头，这里不能再把 choicesOpen 一起挡掉，
        // 否则选项永远点不动（EX512/513 的回归在 EX557/560 改门禁时漏了）。
        // 3) 剧本 / 选项
        tap()
    }

    /**
     * EXTRA 的命中派发。`hit` 由渲染器用**数据矩形**算出来（见 StageRenderer.extraHit）：
     *   "tab:N" → 切到第 N 页；"cell:N" → 打开第 N 格内容；"cg" → 关掉 CG。
     * 格子内容名来自 config 包（cgmode / musicmode / moviemode / replaymode），这里不写清单。
     *
     * **没有 "prev"/"next"**：翻页只认甩动（[StageRenderer.extraSwipe]）与方向键（[onKeyDown]）。
     */
    // ---- EX43 / EX47 / EX48-①：EXTRA 菜单 BGM 的"暂停 / 恢复"状态机 ----
    //
    // 脚本依据（这是整套行为的出处）：
    //   · `title_extra_music`（override.nut:6712-6723）与 `title_extra_movie`（L6725-6736）
    //     第一句都是 `this.stopBGM();`，而 `stopBGM( time = 500 )`（application.nut:428-432）
    //     → `this.bgm.stop(500)` ⇒ **500 ms 音量淡出**（不是硬停）；
    //   · `title_extra_album`（L6679-6690）与 `title_extra_memory`/diary（L6738-6774）**没有**这句
    //     ⇒ 原版进 ALBUM / DIARY 时菜单 BGM 继续响。
    //   · 菜单期放的**一定是标题 BGM**（`playTitleBgm()` → `playBGM(TITLEBGM)`，application.nut:592-599；
    //     `TITLEBGM = "pm_bgm048"`，override.nut:6444；本移植见 enterMenu 的 decodeAndPlayBgm(TITLE_BGM)）。
    //     以前按 `curBgm` 猜，而 `curBgm` 只记**剧本** BGM ⇒ 读档后残留的 curBgm 会让"恢复"放出场景曲。
    //   · AudioPlayer 只有 stop/play，没有真 pause（AudioTrack 位置恢复）⇒ 恢复时从头起播。
    //     进不知道清单：原版这两页是**暂停**还是**停止**、恢复时是否从原位置继续。
    //
    // ---- EX48-①：菜单 BGM 的**唯一状态机** ----
    //
    // 期望态只有一个布尔 [extraMenuBgmPaused]：
    //   paused = true  ⇒ 当前页是 MUSIC(1) / MOVIE(2)：这两页的脚本第一句都是 stopBGM()
    //                    （title_extra_music override.nut:6715 / title_extra_movie L6728）⇒ 菜单 BGM 静音；
    //   paused = false ⇒ 菜单 / ALBUM(0) / MEMORY-DIARY(3)：这两页脚本**不碰音乐**
    //                    （L6679-6690 / L6738-6774）⇒ 菜单 BGM 应该在响。
    //
    // 规则：**只有目标页需要时才改状态**。MUSIC→MOVIE 的目标页也是 paused=true ⇒ 一个字都不改，
    // 不会"先恢复一下再停"。EX47 的 bug 就是把"恢复"挂在了"页面关闭"这条公共路径上 ——
    // 而"左列点另一行"当时也被当成关闭（two-step），于是换页跑了一趟恢复，BGM 被打回来。
    @Volatile private var extraMenuBgmPaused = false
    // 暂停期间"欠着的那首"（空 = 暂停的时候本来就没在响）；恢复时用它起播，起播完清空
    @Volatile private var extraMenuBgm = ""
    // 每次起播请求 +1：解码要几百毫秒，这中间用户可能已经换页/点了别的曲子 ⇒ 过期的直接丢
    private val bgmSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private var extraMusicTimerGen = 0
    private val musicLoopFrames: IntArray by lazy {
        runCatching {
            val a = JSONArray(assets.open("config/musicdata.json").bufferedReader().use { it.readText() })
            IntArray(a.length()) { a.optInt(it, 0) }
        }.getOrDefault(IntArray(0))
    }

    /** 日志用的页名（顺序 = 左侧四行：album/music/movie/diary） */
    private val EXTRA_PAGE_LOG = arrayOf("ALBUM", "MUSIC", "MOVIE", "MEMORY")

    /** CONFIG 四个页签的名字（只用于日志/SE 说明；顺序 = config.json 的 state2 0..3） */
    private val CONFIG_TAB_LOG = arrayOf("BASIC", "TEXT", "SOUND", "VOICE")

    /** 只有 MUSIC / MOVIE 是"进页就停 BGM"的两页（脚本 6715 / 6728） */
    private fun extraTabStopsBgm(tab: Int): Boolean = tab == 1 || tab == 2

    /** 按**目标页**设 BGM 期望态 —— 换页也只调这一个（MUSIC→MOVIE = 两次 true，第二次是空操作） */
    private fun extraApplyPageBgm(tab: Int, where: String) {
        if (extraTabStopsBgm(tab)) extraPauseMenuBgm(where) else extraResumeMenuBgm(where)
    }

    /** 目标页需要静音（MUSIC/MOVIE）：500 ms 淡出（= 脚本 stopBGM() → bgm.stop(500)） */
    private fun extraPauseMenuBgm(where: String) {
        cancelExtraMusicTimer()
        extraMenuBgmPaused = true
        bgmSeq.incrementAndGet()          // 在解码/在排队的菜单 BGM 一并作废
        if (extraMenuBgm.isNotEmpty()) {
            log("extra: " + where + " → 已经是暂停态（欠着 " + extraMenuBgm + "），不重复淡出")
            return
        }
        if (!(AudioPlayer.isPlayingBgm() || AudioPlayer.isBgmAudible())) {
            log("extra: " + where + " → 进暂停态（此刻没在响，没有可淡出的；离开时按 " + TITLE_BGM + " 接回）")
            return
        }
        // 菜单期在响的只有标题 BGM（playTitleBgm → TITLEBGM=pm_bgm048）；curBgm 是剧本 BGM，不能当菜单 BGM
        extraMenuBgm = TITLE_BGM
        log("extra: " + where + " → 淡出暂停菜单 BGM " + TITLE_BGM +
                "（stopBGM() = 500 ms 淡出，脚本 override.nut:6715/6728）")
        AudioPlayer.stopBgm(500)
    }
    /**
     * 目标页需要有声（菜单 / ALBUM / MEMORY-DIARY）：把菜单 BGM 接回来。
     *
     * EX47-①（用户："进入 diary 和 album 音乐没有自动播放"）：脚本在这两页**不碰音乐**
     * （title_extra_album L6679-6690、title_extra_memory/diary L6738-6774 都没有 stopBGM/playBGM），
     * 所以它们听到的就是**菜单 BGM（pm_bgm048）**。
     * 已经在响就什么都不做（不重启、不跳拍）；正在解码的那首由 [decodeAndPlayBgm] 的 guard 兜住。
     */
    private fun extraResumeMenuBgm(where: String) {
        extraMenuBgmPaused = false
        if (AudioPlayer.isPlayingBgm() || AudioPlayer.isBgmAudible()) {
            extraMenuBgm = ""
            log("extra: " + where + " → 菜单 BGM 已经在响，不动（不重启、不跳拍）")
            return
        }
        val b = if (extraMenuBgm.isNotEmpty()) extraMenuBgm else TITLE_BGM
        extraMenuBgm = ""
        log("extra: " + where + " → 恢复菜单 BGM " + b +
                (if (b == TITLE_BGM) "（菜单期的标题曲）" else "（暂停时欠下的那首）"))
        poolBg("bgm resume " + b) {
            // 解码期间可能又进了 MUSIC/MOVIE（guard 每次起播前重判）
            if (!AudioPlayer.isPlayingBgm()) decodeAndPlayBgm(b) { !extraMenuBgmPaused }
        }
    }

    /**
     * 离开 MUSIC 页（换页/收起）：脚本 MyMusicModeFunction.shutDown → stopMusic()
     * （override.nut:4865-4878，= musicObj.stop(500) + currentMusic=null），并且 cleanUpIcon ⇒ musicSel=-1。
     * **只掐曲子，不动菜单 BGM 的期望态** —— 期望态由目标页决定。
     */
    private fun leaveMusicPageBgm(where: String) {
        cancelExtraMusicTimer()
        bgmSeq.incrementAndGet()          // 还在解码的曲子也作废，别在目标页突然响
        AudioPlayer.stopBgm(500)
        renderer.extraMusicStop()
        log("music: " + where + " → 停当前曲（musicObj.stop(500)）+ musicSel=-1")
    }

    private fun cancelExtraMusicTimer() {
        extraMusicTimerGen++
    }

    /**
     * PC `MyMusicModeFunction.MainLoop` 的 `m_loop_count`：每首曲的循环长度来自
     * `config/musicdata.json`（52 个帧数，原 `musicdata.psb.m`），按 60fps 换算成毫秒。
     * 到点才按当前 repeat 模式处理；切换模式本身不重启当前曲（PC `_updateMusicRepeat` 是空实现）。
     */
    private fun scheduleExtraMusicEnd(index: Int) {
        cancelExtraMusicTimer()
        if (index < 0) return
        val frames = musicLoopFrames.getOrNull(index) ?: 0
        val ms = if (frames > 0) frames * 1000L / 60L else 180_000L
        val gen = extraMusicTimerGen
        ui.postDelayed({
            if (gen == extraMusicTimerGen && !isFinishing && !isDestroyed &&
                    renderer.extraTabIndex() == 1) onExtraMusicEnd(gen)
        }, ms)
        log("music repeat: timer idx=" + index + " " + ms + "ms mode=" + renderer.extraMusicRepeat())
    }

    private fun onExtraMusicEnd(gen: Int) {
        if (gen != extraMusicTimerGen || renderer.extraTabIndex() != 1) return
        val mode = renderer.extraMusicRepeat()
        val cur = renderer.extraMusicSel()
        if (!AudioPlayer.isPlayingBgm()) {
            log("music repeat: 到点但已无 BGM（mode=" + mode + "）→ 不再接")
            return
        }
        when (mode) {
            0 -> {
                renderer.extraMusicStop()
                AudioPlayer.stopBgm(200)
                log("music repeat: 到点 → 0 不循环，停")
            }
            2 -> {
                scheduleExtraMusicEnd(cur)
                log("music repeat: 到点 → 2 单曲循环（AudioTrack 本身在 loop）")
            }
            else -> {
                val next = renderer.extraMusicAutoNext(mode == 3)
                val name = if (next >= 0) renderer.extraMusicName(next) else null
                if (next < 0 || name == null) {
                    renderer.extraMusicStop()
                    AudioPlayer.stopBgm(200)
                    log("music repeat: 到点 → 没有可接的曲，停")
                    return
                }
                bgmSeq.incrementAndGet()
                AudioPlayer.stopBgm(200)
                poolBg("music auto next " + next) {
                    decodeAndPlayBgm(name.lowercase()) { extraTabStopsBgm(renderer.extraTabIndex()) }
                }
                scheduleExtraMusicEnd(next)
                log("music repeat: 到点 → " + (if (mode == 3) "3 随机" else "1 全部循环") +
                        " 接 idx=" + next + " " + name)
            }
        }
    }

    private fun dispatchExtra(hit: String) {
        when {
            // 关 CG = 脚本 `MyCGViewFunction.done()`：第一句就是 `sysse.play("cancel")`（override.nut:3890）
            hit == "cg" -> {
                extraSe("cancel", "关 CG（done() → sysse.play(\"cancel\")，override.nut:3890）")
                renderer.setExtraCg(null, null)
                view.requestRender()
            }
            hit.startsWith("tab:") -> {
                val i = hit.removePrefix("tab:").toIntOrNull() ?: return
                // EX50-①（用户本轮要求，撤回 EX48-① 的"直接换页"）：页面**开着**时点左列任意一行
                // = **先收起当前容器**（播 `hide` 31 帧回菜单），**不换页**。
                // 原版的容器切换本来就是两步（PC：先关右侧容器，再点左列那一行展开新容器）；
                // EX46..EX48 为了绕开 BGM 的"关闭→恢复"路径把它改成了窗口不动的直接换页，
                // 现在按用户口径撤回：这条路径 == 点左列空白 / 返回键的 `hide` 路径
                // （StageRenderer.extraTapRow 里 `extraTab >= 0` 的那个分支）。
                //
                // BGM 不再挂在"换页"上（EX48 修好的部分保持不动）：
                //   · 收起完成那一拍由 onExtraPageClosed 统一处理（MUSIC 的 stopMusic + 接回菜单 BGM）；
                //   · ALBUM/MEMORY 的 shutDown 不碰音乐 ⇒ 这里幂等补一次"保证在响"（同 leftclose 分支）。
                val cur = renderer.extraTabIndex()
                val r = renderer.extraTapRow(i)
                log("extra tap tab=" + i + (if (cur >= 0) "（页面开着 tab=" + cur + "）" else "") + " → " + r)
                when {
                    // 过渡（hide 正在播）里连点左列：busy 吞掉，不叠加第二次收起
                    r == "busy" -> return
                    r == "close" -> {
                        extraSe("cancel", "收起 " + EXTRA_PAGE_LOG.getOrElse(cur) { "tab=" + cur } + "（点左列第 " + i + " 行）")
                        if (cur == 0 || cur == 3)
                            extraResumeMenuBgm("收起 " + EXTRA_PAGE_LOG.getOrElse(cur) { "tab=" + cur } + " 回 EXTRA 菜单")
                    }
                    r == "open" -> {
                        extraSe("ok", "进 " + EXTRA_PAGE_LOG.getOrElse(i) { "tab=" + i } + " 页")
                        // PC 每次进 MUSIC 都是新建 MyMusicModeFunction，musicRepeat 初值 0（不循环）
                        if (i == 1) renderer.extraMusicRepeatSet(0)
                        // EX43/EX47/EX48：进门时按**目标页**设 BGM 期望态：
                        //   MUSIC/MOVIE 一进门 stopBGM（6715/6728）；ALBUM/DIARY 的入口没有这句（6679/6738）⇒ 保证在响。
                        extraApplyPageBgm(i, "进 " + EXTRA_PAGE_LOG.getOrElse(i) { "tab=" + i } + " 页")
                    }
                }
                pacerKick()
                view.requestRender()
            }
            // EX31（用户第 5 条）：DIARY 正文页上点左侧 = 关闭。**原版没有这个入口**（pm_extra_diary 的
            // motioninfo 唯一按钮是 {"bind":"B","exp":"shutDown()","name":"cancel"}），移动端按用户
            // 要求新增；动画复用脚本 shutDown() 的 `diary/hide`（31 帧），不新造。
            hit == "diary-leftclose" -> {
                val r = renderer.extraDiaryClose("hit")
                log("extra tap diary-leftclose → " + r)
                // 取消音：关正文页 = 脚本 `shutDown()` 的取消那一拍（pm_extra_diary 的唯一按钮 name="cancel"；
                // sysse 的 cancel 出处见 override.nut:3890 / pm_help.json 的 `sysse.play("cancel")`）
                if (r == "diary-hide") extraSe("cancel", "关 DIARY 正文页")
                if (r == "diary-hide") animateFor(1200)    // 31 帧淡出期间逐帧出图（低帧率也播得完）
                // 关正文页回到 MEMORY：脚本 DIARY 的 shutDown（5937-5944）不碰音乐 ⇒ 菜单 BGM 继续
                // EX48-①：目标容器是 MEMORY（paused=false 的页面）⇒ 保证在响（幂等，正在响就什么都不做）
                extraResumeMenuBgm("关 DIARY 正文页 → 回 MEMORY")
                view.requestRender()
            }
            hit == "leftclose" -> {
                // EX48-①：MUSIC/MOVIE 的恢复由 onExtraPageClosed（hide 播完那一拍）统一做；
                // ALBUM/MEMORY 的 shutDown 不碰音乐（3092/5937）⇒ 这里保证它在响（幂等）。
                val closing = renderer.extraTabIndex()
                if (renderer.extraClosePage()) {
                    log("extra tap left strip → 收起页面 tab=" + closing)
                    extraSe("cancel", "点左列空白收起 " + EXTRA_PAGE_LOG.getOrElse(closing) { "tab=" + closing })
                    if (closing == 0 || closing == 3) extraResumeMenuBgm("收起 " + EXTRA_PAGE_LOG.getOrElse(closing) { "tab=" + closing } + " 回 EXTRA 菜单")
                    pacerKick()
                    view.requestRender()
                }
            }
            // ALBUM 顶部 L/R 按钮（胶囊是预渲染图，没有数据部件；命中区在 StageRenderer.extraHit 里）
            hit == "album-prev" || hit == "album-next" -> {
                val r = renderer.extraNav(if (hit == "album-prev") "prev" else "next", "button")
                extraSe("ok", "ALBUM " + hit)
                pacerKick()
                view.requestRender()
                log("extra album button " + hit + " → " + r)
            }
            // MUSIC 顶部三个 repeat 图标：点某个图标 = 选该模式；点当前图标 = 回 0（不循环）。
            // PC 的按键是 0→1→2→3→0 循环；手机用三个图标直选，0 由“再点当前图标”进入。
            hit.startsWith("music-repeat:") -> {
                val icon = hit.removePrefix("music-repeat:").toIntOrNull() ?: return
                val cur = renderer.extraMusicRepeat()
                val next = if (cur == icon) 0 else icon
                renderer.extraMusicRepeatSet(next)
                log("music repeat: tap icon=" + icon + " " + cur + " → " + next)
                view.requestRender()
            }
            hit.startsWith("cell:") -> {
                val i = hit.removePrefix("cell:").toIntOrNull() ?: return
                // 13 帧防误触（`override.nut` 3562 / 4602 / 5219 / 5619 的 `::sync()`×13；
                // 13 帧 @60fps = 0.2167 s）。**帧计数**判定，不是 220 ms 定时器。
                if (!renderer.extraCellGuardOk()) {
                    log("extra cell i=" + i + " ignored: 13f guard (age=" +
                            renderer.extraCellGuardAge() + "f < 13f)")
                    return
                }
                val tab = renderer.extraTabIndex()
                val idx = renderer.extraItemIndex(i)
                val name = renderer.extraItemName(i)
                // 格内焦点跟着点击走（引擎 onPress → 焦点落在被点的按钮上，motionpanel.nut:1206-1217），
                // `select` 变量就是它（MUSIC 的高亮底板 / MEMORY 的 cursor）。
                renderer.extraSetPageFocus(i)
                log("extra cell tab=" + tab + " i=" + i + " idx=" + idx + " name=" + (name ?: "<none>"))
                when (tab) {
                    // ALBUM：全屏看那张 CG（图在 assets/webp/image/<名字>.psb.m/<名字>.webp）
                    0 -> {
                        if (name == null) {
                            // 未解锁的格子：脚本 `isCgOpen(n)` 为假就直接 return（3571-3574），不播不闪
                            log("extra: album cell " + i + " 未解锁/无内容 → 不打开（脚本 isCgOpen 分支）")
                            return
                        }
                        // 整组变体（`cgmode` 行 = `[缩略图号, 变体1, 变体2…]`），当前显示第 0 个
                        val group = renderer.extraItemNames(i).ifEmpty { listOf(name) }
                        // idx = 这一格在 `cgmode` 里的**绝对组号**（= 脚本 m_no）；EX32 起不再用于"翻组"（已删）
                        renderer.setExtraCgGroup(group, 0)
                        log("extra: cg group i=" + i + " variants=" + group.joinToString(","))
                        // NEW 角标（EX27）：脚本打开 CG 就置位 —— `setArraySystemFlag("album", n, 1, 1)`
                        // （override.nut:3576，n = i + m_page*m_page_size = extraItemIndex(i)）。
                        // 位一写进 Flow.sys，下一帧 `bt_NN::new` 现算就是 0（关 CG 不用补）。
                        renderer.markExtraSeen(i)
                        renderer.extraCellGuardMark()
                        // 确认音：脚本按下 ALBUM 的格子 = `onMotionButton` → 按钮 `change` → `sysse.play("ok")`
                        // （override.nut:63；带 seid 的按钮除外，EXTRA 的格子没有 seid）
                        extraSe("ok", "ALBUM 格 " + i + " → 看 CG " + name)
                        // EX24：三拍走完用户描述的那条链 ——
                        //   ① 按下闪一下：该格 select=4（press）13 帧，motionpanel.nut:1206-1217；
                        //   ② 淡出到黑：32 帧，8/255（override.nut:3854-3871 的 fade_out）；
                        //   ③ 黑罩保持到贴图上传（[StageRenderer.extraCgReady]）→ 按 8/255 淡回
                        //      = "CG 逐渐显示"（`Init2()` 的 fade_in，override.nut:3808-3818）。
                        renderer.extraPressCell(i) {
                            renderer.startFade(hold = { renderer.extraCgReady() },
                                upFrames = StageRenderer.FADE_UP_CG, why = "cg") { loadExtraCg(name) }
                        }
                    }
                    // MUSIC：选中态（`bt_panel/on` 的行底板）+ 记下当前曲目 + 放这首 BGM。
                    // 音频来自 `Android/psv`（`sound_body.bin` + `sound_info.psb.m.json`，构建时并进
                    // assets，见 app/build.gradle.kts:34）—— 实测能解码能出声，见 notes 的日志。
                    // EX24：也先闪一下 press（同一套 13 帧），闪完再放音；不改其它逻辑。
                    1 -> {
                        if (name == null) return
                        // EX32-②（用户问的"未解锁判据"）：脚本 `playPlayMusic(n)` 在 13 帧 sync **之前**
                        // 就先判 `if (!this.isMusicOpen(n)) return;`（override.nut:4597-4600）⇒ 未解锁：
                        // 不放音、不闪 press、不动 `m_no`。判据 = `::musicAllSeen || ::allSeen` 或
                        // `getFileReaded("pm_bgm0NN")`（system.nut:1490-1529），本移植对应 `Flow.readed`。
                        if (!renderer.extraMusicOpen(idx)) {
                            log("music: idx=" + idx + " 未解锁（isMusicOpen=0）→ 不播（脚本 4597-4600）")
                            return
                        }
                        renderer.extraCellGuardMark()
                        extraSe("ok", "MUSIC 格 " + i + " → 曲 " + name)
                        // EX34-②：**先设焦点 + 先记"正在播的是哪一行"，再闪 press**。
                        // 以前 `extraMusicSelect` 放在 press 的那 13 帧回调里 ⇒ 这 13 帧（@60fps 217 ms）
                        // 里 `musicSel` 还是**上一首**，`bt_NN::playing` 就还挂在旧行上（上一首若是第 1 行，
                        // 用户看到的就是"选中先回到第 1 行，然后才到点的那一行"）。
                        // 脚本顺序（override.nut:4602-4609）是 13×`::sync()` 之后才 `selectMusic`+`m_no`，
                        // 但那是"引擎被同步冻住"的写法；`musicSel` 是我们自己的状态，早设一帧不会改变
                        // 任何数据动画的帧数（press 仍然闪 13 帧），只把"高亮=播放行"这条不变量提前成立。
                        // EX43（用户："music 播放时再点击不能使其结束而是使其重新播放"）：
                        // 脚本 playMusic()（override.nut:4622-4636）：点**正在播的那一首** ⇒ stopMusic + cleanUpIcon；
                        // 其它情况才 startMusic。
                        // EX47-②（用户："那圈蓝色描边该闪没闪"）—— **停止这条也要走 press 的 13 帧闪**：
                        // 脚本 playPlayMusic（4585-4620）不分开始/停止，统一先 for 13 x ::sync()；
                        // 那 13 帧里引擎已经 onPress → setSelect(4)（motionpanel.nut:1206-1217），
                        // 数据 bt_panel/press 的 0011 在 t=0 / t=8 带 color:-1（加法白闪），t=4 / t=12 复原。
                        // 以前这里直接 return，所以"点一下停止"整行**一帧都不闪**，与"点一下开始"不同。
                        if (renderer.extraMusicSel() == idx && AudioPlayer.isPlayingBgm()) {
                            extraSe("ok", "MUSIC 格 " + i + " → 再点停止（仍是一次按下）")
                            // press 的 13 帧由渲染器逐帧数 ⇒ 必须先切连续出图（同"开始播放"那条）
                            pacerKick()
                            renderer.extraPressCell(i) {
                                ui.post {
                                    cancelExtraMusicTimer()
                                    bgmSeq.incrementAndGet()   // EX48-②：还在解码的那首也作废
                                    renderer.extraMusicStop()
                                    AudioPlayer.stopBgm(200)
                                    log("music: idx=" + idx + " 再点 → 停止（脚本 4626-4629 stopMusic + cleanUpIcon）")
                                    view.requestRender()
                                }
                            }
                            return
                        }
                        renderer.extraMusicSelect(idx)
                        renderer.extraPressCell(i) {
                            // 闪的这 13 帧在 GL 线程计时 ⇒ 放音/重绘挪回主线程（原来就在主线程）
                            ui.post {
                                pacerKick()
                                view.requestRender()
                                cancelExtraMusicTimer()
                                poolBg("music play " + name) {
                                    // EX48-②：目标页是 MUSIC（paused=true）才允许响，换页走了就别再起播
                                    decodeAndPlayBgm(name.lowercase()) { extraTabStopsBgm(renderer.extraTabIndex()) }
                                }
                                scheduleExtraMusicEnd(idx)
                            }
                        }
                    }
                    // MOVIE：用现有影片播放器，播完回到面板（不推进剧本）
                    // EX24：闪一下 → 淡出到黑 → 保持到影片**首帧渲染**（media3 `onRenderedFirstFrame`，
                    // 见 [playBootMovie]）→ 一帧撤黑（原版"MOVIE 变黑后直接播放"，不做淡入）。
                    2 -> {
                        if (name == null) return
                        renderer.extraCellGuardMark()
                        extraSe("ok", "MOVIE 格 " + i + " → 播 " + name)
                        renderer.extraPressCell(i) {
                            // 起播前变黑 = 数据的 `hide2`（`base` tex#002/0004 opa 0→255，31 帧）
                            renderer.startFade(hold = { false }, why = "movie") {
                                // NEW 角标（EX27）：脚本起播就置位 —— `setArraySystemFlag("movie", _no, 1, 1)`
                                // （override.nut:5263 `thread_movie`）。**先于**播放，所以瘦包没片子
                                // （assets/movie 为空 → onPlayerError）照样把角标消掉，也能用日志证明。
                                renderer.markExtraSeen(i)
                                // ExoPlayer 必须在主线程建（GL 线程没有 Looper 保证）
                                ui.post {
                                    playBootMovie(
                                        name,
                                        // EX46-④：撤影片层**之前**先把 GL 黑罩盖上（此时影片层还压在上面，
                                        // 黑罩在它下面画；等 3 帧后影片层再撤，看到的就是"黑"而不是面板）
                                        preHide = {
                                            renderer.coverBlackNow(MOVIE_RETURN_FADE, "movie-return")
                                            view.requestRender()
                                        }
                                    ) {
                                        // 影片结束/中断 → 回面板：脚本 `setMotion("show2")`（override.nut:5269），
                                        // 数据里 show2 的黑底 t=0..30 从 255 淡到 0 ⇒ 31 帧淡出黑罩。
                                        renderer.releaseFade("movie return → show2 面板淡入")
                                        pacerKick()
                                        view.requestRender()
                                        log("extra: movie 结束/中断 → 黑屏 31 帧 → 回 MOVIE 面板（show2）")
                                    }
                                }
                            }
                        }
                    }
                    // DIARY/MEMORY：在 GL 里打开 `pm_extra_diary` 正文页（不再跳 GalleryActivity）。
                    // 第 k 条回想 ↔ 正文第 k 篇（`replaymode` 81 条 ↔ `page` 帧 t=1..81）。
                    // EX24：**这里不加黑罩** —— 数据里正文页没有 `fade_out`，它的"出现"就是
                    // `pm_extra_diary/diary/show`（31 帧）把整屏 base 的 opa 从 0 升到 255（t=0..15），
                    // 盖在 MEMORY 面板上淡入（脚本 `openMenuPanel("pm_extra_diary", motion="show")`，
                    // override.nut:6761-6765）⇒ 用户说的"DIARY 出现是动态的"。套一层黑罩会把这段
                    // 数据动画吃掉、还得多判一次"何时撤黑"，反而错。只保留按下闪一下（EX24）。
                    3 -> {
                        if (idx < 0) return
                        renderer.extraCellGuardMark()
                        extraSe("ok", "MEMORY 格 " + i + " → 正文 " + idx)
                        pacerKick()
                        view.requestRender()
                        renderer.extraPressCell(i) {
                            ui.post {
                                if (!renderer.extraDiaryOpen(idx)) log("extra diary: open fail idx=$idx")
                                else log("extra diary open idx=$idx name=" + (name ?: "<none>"))
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 异步读一张 CG 交给渲染器。文件名一律小写（资产是 `webp/image/pm_ev001a.psb.m/pm_ev001a.webp`），
     * `cgmode` 里给的是 `PM_EV001A` 这种大写名，所以这里统一转小写。
     * 调用方：① 点 ALBUM 格子打开第 0 个变体；② 看 CG 时横甩 → `extraCgNext()` 拿到下一个变体名。
     */
    private fun loadExtraCg(name: String) {
        val n = name.lowercase()
        pool.execute {
            val bmp = runCatching {
                assets.open("webp/image/$n.psb.m/$n.webp")
                    .use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull()
            log("extra cg load " + n + " → " + (bmp?.let { it.width.toString() + "x" + it.height } ?: "fail"))
            if (bmp != null) {
                renderer.setExtraCg(n, bmp)
                ui.post { view.requestRender() }
            } else {
                // EX24：图打不开就别让黑罩一直等（否则要等 4 秒超时才放行）
                renderer.releaseFade("cg load fail " + n)
            }
        }
    }

    /** EX371：两段式（PC 口径：第一下只移焦点）—— `--ei twotap 1` 开；默认一段式。 */
    private var twoTapMode = false

    /** `--es slfake "文本"`：把 6 格标题替换成该文本（只用于验折行，不写盘）。 */
    private var slFakeTitle: String? = null

    /** EX384：当前"选中"的格（0..5，-1 = 无）。选中格保持 select=1（粉框），hover 才用 2。 */
    private var selSlot = -1

    /**
     * EX384：点击一格的**动态反馈** —— 先播 press(select=4) 一帧闪，120 ms 后落到终态：
     * [hasData] 有存档 → 1（粉框常亮）；空槽 → 0（闪一下就灭）。
     * 用户："选中态的被选中的动态效果没做，有两种：有存档 / 无存档"。
     */
    private fun flashSlot(slot: Int, hasData: Boolean) {
        selSlot = if (hasData) slot else -1
        for (i in 0 until 6) renderer.setSaveSlotSelect(i, 0f)
        renderer.setSaveSlotSelect(slot, 4f)
        pacerKick()
        view.requestRender()
        ui.postDelayed({
            if (!renderer.saveLoadOpen()) return@postDelayed
            renderer.setSaveSlotSelect(slot, if (hasData) 1f else 0f)
            view.requestRender()
        }, 120L)
    }

    /** 焦点下标 → title.json 的 label（DPAD 移动后同步 hover，粉条才会跟着走） */
    private fun menuLabelOf(i: Int): String = when (i) {
        0 -> "new game"; 1 -> "continue"; 2 -> "extra"; 3 -> "config"; 4 -> "help"; else -> "base"
    }

    /** 菜单项 → pm_title 的 `param`（TITLE_MENU_BASE/normal 的离散参数，0..5 = 五项 + ISLA） */
    private fun titleParamOf(label: String?): Int = when (label?.trim()) {
        "new game" -> 0; "continue" -> 1; "extra" -> 2; "config" -> 3; "help" -> 4
        "base", "isla", "isla_room" -> 5
        else -> 0
    }

    /** 标题页的点击：卡片 → 上移进菜单；菜单 → 按部件命中派发 */
    private fun tapTitle(vx: Float, vy: Float) {
        // EX370：入场动画（TITLEMENU/hide 31f）期间一律吞掉点击，避免重复进游戏
        if (renderer.titleHiding()) { log("title: 入场动画中，点击忽略"); return }
        val st = renderer.titleStateName()
        val p = renderer.screenToStage(vx, vy)
        if (st == "card") {
            // EX365（复核 P1-4）：PC 的 defaultMotionInfo 里 change -> sysse.play("ok")、enter -> "cursor"
            // （override.nut:24-68）；标题卡/主菜单以前完全没音效。
            extraSe("ok", "title: card to menu")
            // EX379（用户："pc 版中卡片到菜单是没有黑屏"）：**不加黑罩**，直接切菜单。
            // 数据也支持这点：`TITLE/hide` 的 `wipe` 层只在 t=0 给了 `opa:0`（mask 1120），
            // t=30 那帧 mask=96 **不带 opa 通道** ⇒ opa 恒为 0，这层在 PC 上根本不显形
            // （`TITLEMENU/hide` 的 wipe 层是同一份键，同理；面板的黑来自引擎层 fade，不是这层）。
            enterMenu()
            return
        }
        // EXTRA 面板的行命中已由 tapAt 的 renderer.extraIsOpen() 分支接管（数据矩形，
        // 见 StageRenderer.extraHit）；这里不再有「点行 → 跳 GalleryActivity」的第二条路径。
        // EX298（用户："顺便加上点击一下就退出的功能"）：HELP 面板**点任意位置就退出**。
        // PC 的 help 是"任意键/触摸 → hide(13f) → 回标题菜单"，我们复用返回键同一条路径。
        if (renderer.titlePanelOpen() && renderer.titlePanelName() == "pm_help") {
            if (renderer.titlePanelBack(8f)) {
                pacerKick()
                view.requestRender()
                log("help tap → 关闭（hide 13f，同返回键）")
            }
            return
        }
        // CONFIG 面板开着：先走面板内命中（EX19，顺序：行/滑条 → 未命中再落回标题）
        if (renderer.titlePanelOpen() && renderer.titlePanelName() == "config") {
            val r = renderer.titlePanelTap(p[0], p[1])
            log("config tap " + p[0].toInt() + "," + p[1].toInt() + " → " + r)
            if (r == "dialog:yes") {
                renderer.configConfirmYes(); log("dialog tap → 是（恢复默认）")
            } else if (r == "dialog:no") {
                renderer.configConfirmNo(); log("dialog tap → 否（取消）")
            } else if (r == "dialog") {
                log("dialog tap → 对话框外/非按钮，吞掉")
            } else if (r.startsWith("tab:")) {
                // EX306（用户拍板的两级模型）：
                //   level 1（只有左列）点页签 = 选中 + **拉起右面板**；
                //   level 2（面板开着）点左列任意一行（含当前行）= **收起右面板回 level 1**，选中不变。
                // 渲染器只判命中/层与层之间的切换（configTabClick），动画与选中态都在数据里
                // （config.json 的 btn_* + trans_XtoY，与 EXTRA 的 bt_album/over|out 同一张帧表）。
                val n = r.removePrefix("tab:").toIntOrNull() ?: 0
                val tabName = CONFIG_TAB_LOG.getOrElse(n) { "tab=" + n }
                val act = renderer.configTabClick(n)
                when (act) {
                    // 音效与 EXTRA 同口径：展开/确认 = ok，收起/取消 = cancel
                    // （脚本 defaultMotionInfo.touchEnable.change → sysse.play("ok")，override.nut:63；
                    //   收起 = EXTRA 的 leftclose 语义，用 cancel）
                    "close" -> extraSe("cancel", "收起 CONFIG 右面板（点左列 " + tabName + "，选中保持）")
                    // EX320：行上有蓝框 → 这一次只收回焦点（EXTRA/PC 的焦点变更用 cursor）
                    "blur" -> extraSe("cursor", "CONFIG 收回焦点（点左列 " + tabName + "）")
                    "open", "open-anim" -> extraSe("ok", "CONFIG 左列 " + tabName +
                        if (act == "open-anim") "（先播 trans 再拉起右面板）" else "（拉起右面板）")
                    "busy" -> log("config tap → 右面板过渡中，吞掉")
                }
                log("config tap → " + act + " tab=" + tabName + " open=" + renderer.configPanelOpen())
            } else if (r.startsWith("slider:")) {
                val a = r.split(":")
                val i = a[1].toIntOrNull() ?: 0
                val d = if (a[2] == "+1") 1 else -1
                renderer.configFocusStep(i - renderer.configFocus())
                renderer.configChange(i, d)
            } else if (r.startsWith("toggle:")) {
                val i = r.removePrefix("toggle:").toIntOrNull() ?: 0
                renderer.configFocusStep(i - renderer.configFocus())
                renderer.configToggle(i)
            } else if (r.startsWith("row:")) {
                val i = r.removePrefix("row:").toIntOrNull() ?: 0
                renderer.configFocusStep(i - renderer.configFocus())
            }
            pacerKick()
            view.requestRender()
            return
        }
        val hit = renderer.titleHit(p[0], p[1]) ?: ""
        // 按原版按钮名派发（title.json 的 buttons / menuItems，来自 pm_title 的 motioninfo）
        val name = renderer.menuButton(hit) ?: ""
        log("title hit=" + hit + " button=" + name)
        // CONTINUE 子层（LOAD / QUICK LOAD）：展开态下按子层自己的命中框派发
        if (renderer.isSubOpen()) {
            val sub = renderer.subMenuHit(p[0], p[1])
            log("submenu tap=" + (sub ?: "outside/inside") + " at " + p[0].toInt() + "," + p[1].toInt())
            if (sub != null) {
                // CONTINUE 子层的两条真入口：LOAD = 存档列表（读 save/0001），QUICK LOAD = save/0000 的 quickdata
                log("submenu: " + sub)
                extraSe("ok", "title submenu: " + sub)
                // EX397（用户："continue 内的 load 进去再退出，continue 被收起来了，正常不该收起"）：
                // 这里原来先 collapseSubMenu() 再开面板。面板是**叠在标题上**的（EX344 起不清标题），
                // 所以一收就再也回不来 —— 黑区退出走渲染器的 hide→32 帧淡回，不经过 closeLoadPanel()。
                // PC 口径是"子层保持展开、回来时光标还停在 LOAD/QUICK LOAD 那一行"（m_next_mode 仍为 1，
                // override.nut:6575），所以**开面板时不再收子层**。
                renderer.setSubSel(if (sub == "quick load") 1 else 0)
                view.requestRender()
                when (sub) {
                    "load" -> openLoadPanel()
                    "quick load" -> openQuickLoadPanel()
                }
            }
            return
        }
        if (name.isNotEmpty()) {
            val idx = titleParamOf(hit)
            // EX371（复核 P2-10）：PC 的 `decideButton(n)` 是**两段式** —— `m_focus != n` 时只移焦点
            // （`setVariable("param", n)`），相等才 `decideFunc()`（`override.nut:2108-2142 / 1949-1982`）。
            // 默认仍是一段式（触摸更好按）；`--ei twotap 1` 可切到 PC 口径做 A/B。
            if (twoTapMode) log("title: two-tap probe idx=" + idx + " cur=" + renderer.titleParamIndex())
            if (twoTapMode && idx != renderer.titleParamIndex()) {
                renderer.setHover(hit); renderer.setTitleParam(idx)
                extraSe("cursor", "title focus: " + name + " (two-tap 第一下)")
                pacerKick()
                view.requestRender()
                log("title: two-tap focus -> " + name + " (idx=" + idx + ")")
                return
            }
            renderer.setHover(hit); renderer.setTitleParam(idx)
            extraSe("ok", "title decide: " + name)     // PC: change -> sysse "ok"
        }
        if (name == "continue") {
            // 点 CONTINUE（不是悬停）→ 用数据自己的 TITLEMENU/show2 展开子层
            renderer.expandSubMenu(); view.requestRender()
            log("title: continue → submenu expand (TITLEMENU/show2 17f)")
            return
        }
        // EX398（用户："主菜单点选项转场时，再快速点一次还会再播一遍转场"）：
        // 转场是 31 帧淡黑 + 面板 show；期间再来一次点击会**重新 startFade**，黑幕从半黑跳回
        // 全亮再淡一遍，观感就是"又播了一遍"。转场进行中就吞掉这一次（面板真正打开后走面板分支）。
        if (name.isNotEmpty() && renderer.fadeActive()) {
            log("title: 转场中（" + renderer.fadeWhyName() + "）→ 忽略重复点击 " + name)
            return
        }
        when (name) {
            "newgame" -> startGameNew()
            "continue" -> startGameContinue()
            "extra" -> {
                // EX22-①：**不再先 setTitle(null)** —— 那会让第一帧没内容可画
                // （实测面板区平均亮度 132 → 0，然后面板的 `BG/show` 再从黑淡上来，
                //  用户看到的就是"点一下变黑、再逐渐显示"）。改成让标题继续垫在下面，
                // 由渲染器在"面板首帧有内容"那一帧撤掉（extraEnterMenu 的 pendingTitleClear）。
                // 里程碑 3：EXTRA 走原版 GL 面板（左侧标签板 `pm_extra_panel`），
                // 点四行再切到四个页面板（`pm_extra_album/music/movie/memory`，mbase 默认开）
                // EX23：先淡出到黑（≈32 帧，脚本 fade_out 8/255 每帧），再切面板；
                // 面板自己的 `BG/show`(24 帧) 从黑上渐显 —— 这就是原版"变黑再出现"的转场。
                // EX24：黑罩保持到面板**真的画出 ≥1/4 屏**（[StageRenderer.contentReady]）才撤，
                // 否则撤早了会露出标题（"黑屏撤的太早"）。
                renderer.startFade(hold = { renderer.contentReady() }, why = "extra") {
                    renderer.setTitle(null)
                    renderer.extraEnterMenu()
                }
                // EX47-①：EXTRA 面板自己就是菜单 BGM 的场景（脚本进 EXTRA 不碰音乐，见 6641-6677）；
                // 若从别处回来时它已经被停掉，这里把它接回来，省得 ALBUM/DIARY 一进去是静音。
                // EX48-①：进菜单 = 目标容器 paused=false ⇒ 走状态机的"恢复"分支（幂等）。
                extraResumeMenuBgm("进 EXTRA 面板（脚本 6641-6677 不碰音乐）")
                pacerKick()
                view.requestRender()
                log("title: extra → pm_extra_panel/normal (GL，不再跳 GalleryActivity)")
            }
            // CONFIG / HELP：原版是 `MotionPanelLayer` 叠在标题上的两个独立 motion 界面
            // （`motion/config.psb` + 对象 `CONFIG`、`motion/pm_help.psb` + 对象 `help_title`，
            //  见 override.nut:6845-6848 / 6892-6907）。这里改成走 GL 面板，
            // **不再用自制设置弹窗**（原来那条 `showSettings()` 只剩调试菜单里那个入口）。
            "config" -> {
                // 值落盘：SharedPreferences（键前缀 cfg.）。脚本自己不落盘（规格 §7），
                // 我们落自己的设置存储并实时生效（音量→分组音量、文字速度→setMsPerChar 等效实现）。
                renderer.configInit()
                val sp = getSharedPreferences("plamemo_config", MODE_PRIVATE)
                StageRenderer.cfgSink = { k, v ->
                    sp.edit().putFloat("cfg." + k, v).apply()
                    applyConfigValue(k, v)
                }
                // EX297（用户："进入 help 的黑屏速度不对，直接套用进入 extra 的黑屏曲线"）：
                // 原来这里是 setTitle(null) + openTitlePanel 两步**同帧**做 —— 菜单瞬间消失、黑屏
                // "啪"一下出现，和 EXTRA 那种 32 帧（8/255 每帧）淡到黑再接面板的观感不一致。
                // 改成与 EXTRA 同一条曲线：startFade(32f 淡到黑) → 黑里切面板 → 面板 show 播完 → 一帧撤黑。
                renderer.startFade(hold = { renderer.titlePanelReady() }, downFrames = 31f, why = "config") {
                    renderer.setTitle(null)
                    cfgDirtySinceOpen = false
                    renderer.titlePanelOverAdv = false   // EX448：标题这条路仍独占屏（压黑）
                    renderer.openTitlePanel("config")
                }
                pacerKick()
                view.requestRender()
                log("title: config → motion/config CONFIG/show（GL）")
            }
            "help" -> {
                // EX297：同 CONFIG —— 套 EXTRA 的"32 帧淡到黑 + 黑里切换 + 面板就绪即撤"曲线。
                renderer.startFade(hold = { renderer.titlePanelReady() }, downFrames = 31f, why = "help") {
                    renderer.setTitle(null)
                    renderer.openTitlePanel("pm_help")
                }
                pacerKick()
                view.requestRender()
                log("title: help → help_title/show 16f（PC：直接叠菜单）")
            }
            "isla_room" -> {
                // EX365（复核 P1-5）：通关（scn_end 83/85/86）后 PC 把这一项从菜单里去掉
                // （m_focus_max 5→4、bt_ISLA/bt 整层 opa 0）；这里再兜一层，点不到就不进房。
                // EX372（复核 P2-15）：PC 按下徽章是 `select=4`（press 26 帧）再**空转 25 帧**才离场
                // （override.nut:1965-1976）。这里照做：先播 press，420 ms 后再开房间。
                if (renderer.isIslaDisabled()) {
                    log("title: isla_room 已通关禁用（PC isIslaRouteEnd）→ 忽略")
                } else if (renderer.startIslaPress()) {
                    extraSe("ok", "title: ISLA press(select=4) → 等 25f 进房间")
                    pacerKick()
                    view.requestRender()
                    log("title: isla press -> 25f wait -> openSkinship")
                    ui.postDelayed({ if (!inSkinship) openSkinship() }, 420L)
                } else {
                    openSkinship()
                }
            }
        }
    }

    /**
     * 卡片 → 菜单。**不再自己做「上移 400 ms + 滑入 340 ms」**——那是自造动画。
     * 原版的出场是数据：`pm_title` 的 `TITLEMENU/show` 共 **62 帧（1.033 s）**：
     * 面板 tex#009 从 y=497 滑到 -55、t=31 夜景底出现、五个标签按 34/38/42/46/50 依次淡入、
     * 图章 49..57 缩放淡入，到 t=61 才切到静态 `base`。渲染器按 elapsed 自己播这段。
     */
    private fun enterMenu() {
        opEnabled = false          // 进菜单就别再自动放 OP 了
        // EX410：卡片上那颗粒子（bt_START）要在进菜单的**这一拍**就清掉，
        // 否则它会停在 START 的位置、在菜单出场动画里慢慢消失。
        runCatching { renderer.clearParticlesNow() }
        // EX418（用户拍板）：**进菜单不刷新 ISLA 解锁** —— 卡片→菜单、菜单子项返回这些路径都不该重算；
        // 刷新只发生在"真正读了系统数据"的时刻（见 applySystemMerged / NEW GAME / 游戏内回标题）。
        renderer.setTitle("menu")  // 内部会把 titleT0 重置，出场动画从第 0 帧算起
        pacerKick()
        view.requestRender()
        // 卡片阶段已 startTitleBgm()；这里再幂等补一次（从别的路径回菜单时也能保证）
        startTitleBgm()
        log("title: menu (TITLEMENU/show 62f)")
    }

    /** OP 只在卡片待机时播；进了菜单/开始游戏后必须停，否则回来的 OP 会把菜单顶掉 */
    private var opEnabled = true

    /**
     * 卡片待机超时播 OP。**秒数取自数据**：`pm_title.psb.m.json` 的 motioninfo 里
     * `{name:"timeout", result:"movie0", timeout:30000}`，而 `MotionPanel` 里
     * `timeout` 与 `getCurrentTick()`（= 帧×1000/60，毫秒）比较 ⇒ **30000 ms**。
     * 所以原版是「卡片上待满 30 秒自动放 OP」，不是之前猜的 8 秒。
     */
    private fun scheduleOp() {
        if (!opEnabled) return
        ui.postDelayed({
            // EX397（用户："在 load 界面停太久会播放 op"）：只在**卡片**上、且没有任何面板/房间开着时才播。
            // 以前只判 titleState=="card" —— 而 LOAD/SAVE 面板是叠在标题上的（EX344 起不清标题），
            // 从卡片直接开面板（--ei loadpanel / --ei savepanel / 巡检脚本）就等于"卡片还在后台待机"，
            // 30 s 到点把 OP 播在面板上；播完还会 setTitle("card") 把当前屏幕顶掉并重新排下一次。
            val onCard = renderer.titleStateName() == "card"
            val busy = renderer.saveLoadOpen() || renderer.titlePanelOpen() ||
                       renderer.extraIsOpen() || renderer.skinshipOpen() || inSkinship
            if (opEnabled && onCard && !busy) {
                // 原版 `titleMovie()`（override.nut:7285-7292）：`stopBGM(); cleanup(); playMovie(OPMOVIE)`
                // 之后 `setFileReaded("pm_bgm046")`。
                // EX365（复核 P1-1）：以前**没停标题曲** ⇒ OP 的音轨和我们 pm_bgm048 叠着放。
                // PC 回来靠 titleLoop 再 `playTitleBgm()`，我们得在 onEnd 里显式补。
                Flow.readed.add("pm_bgm046")
                // EX367：留一条日志，验收脚本/巡检才能确认"OP 前确实停了标题曲"
                log("title: op -> stopBgm (PC titleMovie override.nut:7285-7292)")
                AudioPlayer.stopBgm(300)
                // EX44：OP 不可跳过（用户第 5 条）—— 只能等它自己播完
                playBootMovie("op", skippable = true) {
                    if (!opEnabled) return@playBootMovie
                    // EX397：只有**还停在卡片上**才把画面切回卡片并重排下一次。
                    // 以前无条件 setTitle("card") —— 面板/菜单开着时会把当前屏顶掉，并且重新武装 30 s 计时
                    // （这就是"在 load 界面待着，OP 一遍遍自己播"的闭环）。
                    val stillCard = renderer.titleStateName() == "card" &&
                                    !renderer.saveLoadOpen() && !renderer.titlePanelOpen()
                    if (stillCard) {
                        renderer.setTitle("card")
                        view.requestRender()
                    }
                    log("title: op end -> resume title bgm")
                    startTitleBgm()          // PC：回 titleLoop → playTitleBgm（幂等）
                    if (stillCard) scheduleOp()
                }
            }
        }, 30000)
    }



    /**
     * EX423：系统菜单（PC 的 Del 屏）—— 打开/关闭 + 8 个按钮分发。
     * 打开时把菜单画在 GL 侧（`pm_systemmenu` 的 SystemMenu 三态 + bt_* 子实例），
     * 点击命中走 `renderer.sysMenuSelIndex()`（舞台坐标），动作复用现有入口。
     */
    /**
     * EX614（F1-3）：PC `envplayer.nut:7183` 的 `isNormalPlay()` = `sceneMode == 0`（普通剧本播放）。
     * 本移植没有 sceneMode 字段，等价口径 =「正在跑一个普通场景」：非标题、非房间(skinship)、
     * 非 EXTRA、非影片播放。非正常游玩态下系统菜单的 SAVE/LOAD/QUICKSAVE/QUICKLOAD 禁用
     * （PC `pm_systemmenu.json` motioninfo 的 `disable:"!isNormalPlay()"`）。
     */
    private fun isNormalPlay(): Boolean =
        !titleMode && sceneKey.isNotBlank() && !inSkinship && !renderer.skinshipOpen() &&
        !renderer.extraIsOpen() && bootOnEnd == null

    /** EX614（F1-3）：系统菜单行的禁用位图。PC motioninfo 只禁 SAVE/LOAD/QUICKSAVE/QUICKLOAD 四行。 */
    private fun sysMenuDisableMask(): Int {
        if (isNormalPlay()) return 0
        var m = 0
        for (r in intArrayOf(1, 2, 3, 4)) m = m or (1 shl r)
        return m
    }

    /** EX677 B：开系统菜单（选项点：PC enterMsgMode(hideSelect) → 先隐藏选项面板/消息窗但不取消选择；关菜单恢复） */
    private fun openSysMenuWithChoices() {
        if (renderer.sysMenuOpen()) return
        if (scheduleFallbackScene != null || renderer.skinshipOpen()) { log("sysmenu: guard (schedule/kinship) → ignore"); return }
        if (renderer.choicesOpen() && choiceMenuAllowed) { renderer.hideChoicesForMenu(true); menuFromChoice = true }
        // EX677 B：回调必须在每次打开时注册（BACK-at-choice 首次不经 toggleSysMenu → 原来回调为 null）
        renderer.onSysMenuClosed = { ui.post { sysBtn?.alpha = 0.35f; onMenuClosedAfterChoice() } }
        renderer.openSysMenu()
        updateSysBtn()
    }
    /** EX677 B：菜单关闭后（统一入口）：选项隐藏中且仍在等待选择 → 恢复选项；pending 被打断 → 重调度 560ms 一次；已写不二次 */
    private fun onMenuClosedAfterChoice() {
        if (menuFromChoice && waitingChoice && renderer.choicesHiddenByMenu &&
            !renderer.backlogOpen() && !renderer.saveLoadOpen() && !renderer.titlePanelOpen()) {
            renderer.restoreChoicesAfterMenu()
            view.requestRender()
            log("choices: restore after menu close")
            if (optionSavePending) {
                ui.removeCallbacks(optionThumbRun)
                optionSaveSeq++
                ui.postDelayed(optionThumbRun, 560L)
                log("option autosave: rescheduled after menu close (pending) seq=" + optionSaveSeq)
            }
        }
        updateSysBtn()
    }
    /** EX677 B：离开选项（TITLE/LOAD/新游戏/换场）时收尾：清 choices/waitingChoice/msgwin/screen，防残留 */
    private fun finishChoicesForLeave() {
        // EX677 B：离开选项（TITLE/LOAD/新游戏/换场）→ 取消未完成的选项自动档（PC：离开选项不再 onFirstSelectShow 存）
        ui.removeCallbacks(optionThumbRun)
        if (optionSavePending) { optionSavePending = false; optionSaveSeq++ }
        renderer.hideChoicesForMenu(false)
        menuFromChoice = false
        if (renderer.choicesOpen() || renderer.choicesHiddenByMenu) renderer.closeChoices()
        waitingChoice = false
        renderer.clearScreen()
        renderer.setMsgWinHidden(false)
        log("choices: finish for leave（清 choices/waitingChoice/msgwin/screen）")
    }
    private fun toggleSysMenu() {
        if (renderer.sysMenuOpen()) { closeSysMenuNow(); return }
        openSysMenuWithChoices()
        renderer.sysMenuDisableMask = sysMenuDisableMask()   // EX614（F1-3）

        sysBtn?.visibility = View.GONE   // EX505：菜单开着不显示右上角按钮（PC 没有这颗）
        // EX507：这个回调是 GL 线程调进来的（drawSysMenu 尾部）⇒ **碰 View 必须 post 回 UI 线程**，
            // 否则 updateSysBtn 在 GL 线程改 visibility 会直接崩（2026-11-22 实测：toggleSysMenu→drawSysMenu 栈）。
            renderer.onSysMenuClosed = { ui.post {
        sysBtn?.alpha = 0.35f
        // EX677 B：菜单关闭 → 若选项仍在（隐藏中）恢复选项面板（PC 关菜单 restore select）
        if (waitingChoice && renderer.choicesHiddenByMenu) {
            renderer.restoreChoicesAfterMenu(); view.requestRender(); log("choices: restore after menu close")
            // 选项自动档 pending 若因菜单隐藏被打断（560ms 时选项被隐藏 → runnable 提前返回）→ 恢复后重调度一次；已存过(pending=false)不重存
            if (optionSavePending) { ui.removeCallbacks(optionThumbRun); ui.postDelayed(optionThumbRun, 560L); log("option autosave: reschedule after menu close (pending) seq=" + optionSaveSeq) }
        }
        updateSysBtn()
    } }
    renderer.nextFrameHook = { view.requestRender() }   // EX676：捕获预热帧后再来一帧读回
        sysBtn?.alpha = 0.9f
        view.requestRender()
        log("sysmenu: open")
    }

    /**
     * EX507（子代理审计 P0-1）：≡ 是系统菜单的**唯一入口**（BACK 只关不开）。
     * EX505 在打开菜单时把它 GONE 了，关闭路径没人复原 ⇒ 关一次菜单后 ≡ 永久消失、菜单再也打不开。
     * 统一到这一个函数：只在「游戏内 + 没有任何面板/菜单/选项/弹窗」时显示。
     */
    /**
     * EX562（用户：「系统菜单入口按钮放到舞台右上角，按钮边缘与舞台边缘贴合」）：
     * 以前写死 96px + 24px 边距（相对整屏）；现在按**舞台矩形**动态算：
     * 按钮尺寸随舞台缩放（舞台高 9%），右/上边缘贴舞台的右/上边。
     */
    private fun positionSysBtn() {
        val btn = sysBtn ?: return
        val dm = resources.displayMetrics
        val vw = if (::rootView.isInitialized && rootView.width > 0) rootView.width else dm.widthPixels
        val vh = if (::rootView.isInitialized && rootView.height > 0) rootView.height else dm.heightPixels
        if (vw <= 0 || vh <= 0) return
        val k = minOf(vw / 960f, vh / 544f)
        val stageW = 960f * k
        val stageH = 544f * k
        val ox = (vw - stageW) / 2f
        val oy = (vh - stageH) / 2f
        val size = (stageH * 0.09f).toInt().coerceIn(48, 160)
        val lp = btn.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START)
        lp.width = size; lp.height = size
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = (ox + stageW - size).toInt()
        lp.topMargin = oy.toInt()
        btn.layoutParams = lp
        btn.textSize = (size * 0.42f) / resources.displayMetrics.scaledDensity
    }

    private fun updateSysBtn() {
        // EX586 自检：这个函数可能在 GL 线程的 fadeLevel 回调里被调到（backToTitle / 进游戏路径），
        // 直接碰 View 会 CalledFromWrongThread；统一先切回 UI 线程再动。
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            ui.post { updateSysBtn() }
            return
        }
        positionSysBtn()
        val btn = sysBtn ?: return
        val show = !titleMode && renderer.titleStateName() == null &&
            !renderer.sysMenuOpen() && !renderer.titlePanelOpen() &&
            !renderer.saveLoadOpen() && !renderer.backlogOpen() && (!renderer.choicesOpen() || choiceMenuAllowed) &&
            scheduleFallbackScene == null && !renderer.skinshipOpen()
        btn.visibility = if (show) View.VISIBLE else View.GONE
    }
    private fun closeSysMenuNow() {
        renderer.closeSysMenu()
        updateSysBtn()
        view.requestRender()
        log("sysmenu: close")
    }

    private fun sysMenuAction(i: Int) {
        val name = listOf("BACKLOG","SAVE","LOAD","QUICKSAVE","QUICKLOAD","CONFIG","HELP","TITLE").getOrNull(i) ?: return
        // EX614（F1-3）：PC `disable:"!isNormalPlay()"` 的行在非正常游玩态不可点（置灰由渲染器做）。
        if (!renderer.sysMenuRowEnabled(i)) { log("sysmenu: " + name + " 禁用，忽略"); return }
        // EX614（F1-2）：PC `change` 无 seid/se ⇒ `sysse.play("ok")`（override.nut:24-69）。
        extraSe("ok", "sysmenu decide: " + name)
        log("sysmenu: act " + name)
        // EX442（用户："系统菜单在打开子层时不关闭，从所有子层返回时都显示系统菜单"）：
        // PC 的 SystemMenuFunction.decideMode 只是把子面板**叠**上去（override.nut:14497-14555），
        // 菜单本身不关；子层关掉时菜单还在下面。这里不再 closeSysMenuNow()。
        sysMenuActPending = true
        when (name) {
            // EX452：BACKLOG 走真面板（pm_backlog）；`--ei oldbacklog 1` 回退到原生列表
            "BACKLOG" -> {
                if ((intent?.getIntExtra("oldbacklog", 0) ?: 0) == 1) showBacklog()
                else {
                    // EX677 E：打开瞬间按 sceneHist（全 50 场景）+ 当前场景已读行重建回想行（含「選択肢:」伪行），打耗时日志
                    val blRows = buildBacklogRows()
                    if (blRows.isEmpty()) {
                        log("backlog: 无行（PC cmdHistory: getHistoryLines()==0 不开面板）")
                        return
                    }
                    history.clear(); history.addAll(blRows)
                    // EX494（用户）：选项按钮是 Android View，会盖在回想面板上面 ⇒ 开面板时先收起
                    choices.visibility = View.GONE
                    closeSysMenuNow()
                    updateSysBtn()
                    // EX499：从系统菜单进 —— 菜单立刻消失、面板叠在 ADV 背景上滑入

                    // --ei blnames 1：给所有行强行补一个名字（只用于验证「名字底板暗边」这条，验完就删）
                    val rowsToShow = if ((intent?.getIntExtra("blnames", 0) ?: 0) == 1)
                        blRows.map { Triple(if (it.first.isEmpty()) "名前" else it.first, it.second, it.third) }
                    else blRows
                    renderer.openBacklog(rowsToShow, fromMenu = true)
                    updateSysBtn()
                    pacerKick()
                    view.requestRender()
                    log("backlog open(panel): " + blRows.size)
                }
            }
            "SAVE" -> openSavePanel()      // EX676：PC 打开页 = lastSave/6
            "LOAD" -> openLoadPanel()      // EX676：同上
            // EX445（用户："quicksave/quickload 打开后是显示 10-19 的存档，而不是直接存的"）——
            // **查回源码：系统菜单这两项本来就不是 quickdata 那条路**。
            // override.nut:14531-14537 的 decideMode：
            //   case "QUICKSAVE": this.cmdAutoSave();   case "QUICKLOAD": this.openQuickLoad();
            // cmdAutoSave（override.nut:391-411）= confirm("YESNO_QSAVE","no") → execAutoSave（doAutoSave，
            //   写 autopoint 轮转槽 savedata_10..19 那 60 格）；openQuickLoad（override.nut:6862-6872）=
            //   开 pm_saveload 的 "QUICKLOAD" 面板。⇒ 快速保存写进去的槽，正好出现在快速读档面板里。
            // （EX441 接的 cmdQuickSave/cmdQuickLoad 是 envplayer 里的 quickdata 版本，全脚本**没有调用者**，
            //   代价就是"保存了却在面板里看不到"。）
            "QUICKSAVE" -> cmdAutoSavePc()
            "QUICKLOAD" -> openQuickLoadPanel()
            // EX441：面板会盖满屏，右上角那颗"≡"留在上面正好压住 HELP 的标题字样 ⇒ 开面板时藏起来，
            // 关面板回游戏时再放出来（放在具体分支里，别在公共段里藏 —— 快速保存这类动作不关面板，
            // 藏了以后菜单按钮就再也点不到了）。
            "CONFIG" -> {
                sysBtn?.visibility = View.GONE
                cfgDirtySinceOpen = false
                // EX448：游戏里开的 CONFIG 叠在游戏 + 菜单上（以前走"只画面板"分支 ⇒ 黑底）
                renderer.titlePanelOverAdv = true
                renderer.openTitlePanel("config"); view.requestRender()
            }
            // EX441（用户："系统面板的 help 接入主菜单的 help"）：游戏内 HELP 直接开标题菜单那张
            // `pm_help`（对象 `help_title`），与菜单里 HELP 同一条路；以前传的是 "help"，
            // 而点按关闭（`titlePanelName() == "pm_help"`）与关面板后的焦点回写
            // （`closedPanel == "pm_help"`）都只认 "pm_help" ⇒ 点不掉、粉线落错行。
            // EX442（用户："系统菜单的 help 显示不是主菜单的显示方法，是从左上角开始显示、向四周扩散"）：
            // 游戏内走 pc 的 `openHelp(fromTitle=false)` —— 对象 `help`（type=7 掩膜从左上角长到整屏）。
            // 标题菜单那张（`help_title` 16 帧淡入）只留给标题用。
            "HELP" -> {
                sysBtn?.visibility = View.GONE
                renderer.openTitlePanel("pm_help", adv = true); view.requestRender()
            }
            // EX441（用户："点击 title 后会弹出弹窗"）：与游戏内 BACK 同一条确认路径
            // （PC `cmdToTitle` → `confirm(YESNO_TITLE, "no")`，envplayer.nut:7188-7199）
            "TITLE" -> {
                // EX501（用户 2026-11-22：「点击 title 关闭后，应该显示弹窗，然后渐变黑屏，然后菜单显示」）：
                // 弹窗 → 确认 → **32 帧淡到黑** → 黑里切标题菜单（TITLEMENU/show 62f）→ 撤黑。
                // 以前确认后直接 backToTitleFromGame()，画面啪一下换掉，没有渐变。
                renderer.setDialogYesNo("YESNO_TITLE", focusNo = true) { r ->
                    if (r == 1) ui.post {
                        pacerKick()
                        // EX677 B：从选项点经菜单→TITLE 离开：先收尾选项（清 choices/waitingChoice/msgwin/screen）
                        if (waitingChoice || renderer.choicesOpen()) finishChoicesForLeave()
                        // EX504（用户："title 的退出回到菜单的黑屏视角过长，与 pc 不同"）：
                        // 32f 淡黑 + 62f 菜单 show + 20f 淡回 ≈ 1.9s 黑屏；PC 是短淡黑后直接出菜单。
                        // 现在 16f 淡黑、菜单一就绪立刻撤黑（upFrames = 0），黑屏 ≈ 0.27s + 菜单自身 1.03s。
                        // EX509（用户："黑屏依旧过长"）：查源码 envplayer.nut:2324-2342 —— PC 的 `interrupt` 是
                        // **黑罩 0→255 共 30 帧（0.5s）**，然后直接 throw 退出到标题循环，**不等标题菜单播完**。
                        // 我们之前 hold = contentReady（要等 TITLEMENU/show 62f 播完才撤黑）⇒ 黑屏被拉长到 1.3s+。
                        // 现在照 PC：30 帧淡黑、到黑立刻切换并撤罩（hold = { true }、upFrames = 0）。
                        renderer.startFade(hold = { true }, downFrames = 30f, upFrames = 0f,
                            why = "totitle") { backToTitleFromGame() }
                        view.requestRender()
                        log("sysmenu: TITLE → 确认 → 32f 淡黑 → 标题菜单")
                    }
                }
                view.requestRender()
                log("sysmenu: TITLE → YESNO_TITLE 确认框")
            }
        }
    }

    private fun openSysMenuAt(x: Float, y: Float): Boolean {
        if (!renderer.sysMenuOpen()) return false
        val i = renderer.sysMenuSelIndex(x, y)
        if (i >= 0) {
            // EX562（用户：「菜单选中态不能切换，只能在 save 与 backlog 之间切」）：
            // 原来点击只派发动作、**不改选中行** ⇒ 粉条永远停在默认第 0 行。这里先移焦点再派发。
            if (renderer.setSysMenuSel(i)) extraSe("cursor", "sysmenu 聚焦 #" + i)   // EX614（F1-2）
            sysMenuAction(i)
            return true
        }
        // EX504（用户："系统菜单设为只能用返回键取消"）：点空白**不再关菜单**，只是吞掉这次点击。
        return true
    }

    private fun startGameNew() {
        getSharedPreferences("save", 0).edit().clear().apply()
        // 只清本局 flags；全局的 readed/sys/medals（PC 的 rdfile/sysflag0）必须保留
        Flow.resetSlot()
        runCatching { ScheduleStore.initFlag0() }   // PC initFlag0：sys sc/costume 拷回本局 + 9 根置 15
        // EX667 ⑤c：新游戏 → 槽 playTime 0 + 本次；本周目起点空（loadScene 首场景置）；场景史清空（当前场景不进史）
        gamePlayBaseSec = 0; playSessionT0 = SystemClock.elapsedRealtime(); playStartKey = ""
        sceneHist.clear(); curHistEntry = null; curSelIdx = -1
        // EX418：NEW GAME = 唯一需要"重新评估解锁"的时刻之一（换了一档），允许降级成禁用
        runCatching { renderer.refreshIslaEnabled() }
        curBgm = ""; AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        // EX370（复核 P2-7/P2-14）：菜单到游戏先播数据里的 TITLEMENU/hide（31 帧黑 wipe），播完才真的切场景
        // （PC MotionPanelLayer.onProcess -> playMotion(hide)）。
        enterGameFromMenu {
            exitTitleForGame()
            renderer.setTitle(null)
            // EX423：进游戏后**保持连续渲染** —— 消息窗上的装饰环、羽毛/光效都是逐帧动的，
            // WHEN_DIRTY 会让它们看起来是静止的（用户：「一个环也看不到/不动」的根因之一）。
            pacerKick()
            pendingScene = "pm00_01.txt|*start"; pendingLi = -1
            beginGame()
        }
    }

    private fun startGameContinue() {
        enterGameFromMenu {
            exitTitleForGame()
            renderer.setTitle(null)
            pacerKick()   // EX423：进游戏保持连续渲染（同上）
            pendingScene = null
            pendingLi = -1
            beginGame()
        }
    }

    /** 菜单到游戏的统一入口：能播 TITLEMENU/hide 就播完再切，播不了（非菜单态）直接切。 */
    private fun enterGameFromMenu(block: () -> Unit) {
        if (renderer.titleHiding()) { log("title: 入场动画中，忽略重复点击"); return }
        val ok = runCatching { renderer.startTitleHide { ui.post { block() } } }.getOrDefault(false)
        if (ok) {
            pacerKick()
            view.requestRender()
            log("title: menu -> game（先播 TITLEMENU/hide 31f）")
        } else {
            log("title: 非菜单态，直接进场（没有 hide 可播）")
            block()
        }
    }

    private fun tap() {
        // EX512：选项面板分支必须排在 waitingChoice 之前（面板开着时 waitingChoice 恒 true），
        // 并且用「按下==抬起的行」判定（PC 的 press→on）。
        if (renderer.choicesOpen()) {
            val pc2 = renderer.screenToStage(downX, downY)
            val up = renderer.choiceHitAt(pc2[0], pc2[1])
            val pressedRow = renderer.choicePressEnd()
            log("choices tap: stage=" + pc2[0].toInt() + "," + pc2[1].toInt() + " up=" + up + " pressed=" + pressedRow)
            // pressed=-1 表示这条输入通路没记过按下（合成事件/别的入口），此时只看抬起命中；
            // 记过按下就要求「按下行 == 抬起行」（PC 的 press→on）。
            if (up >= 0 && (pressedRow < 0 || up == pressedRow)) pickChoice(up)
            else renderer.choiceHoverAt(pc2[0], pc2[1])
            pacerKick(); view.requestRender()
            return
        }
        pokeUi()
        if (exo != null) { skipMovie(); return }
        if (waitingChoice) return
        // EX578：Gap（@wait / 关窗）期间点一下 = 跳过等待（PC waitTime 的 canSkip=true）
        if (gapTarget >= 0) { log("gap tap -> skip wait"); finishGap(); return }
        if (!renderer.revealed()) { renderer.revealNow(); animateFor(120); return }
        next()
    }

    /** 回想里点一条就重播那句语音（和正文播放走同一条解码管线，只是不带口型） */
    private fun replayVoice(name: String) {
        pool.execute {
            try {
                val pcm = decodeEntry(voiceIdx, voiceCh, voiceBase, name) ?: return@execute
                val sr = Atrac9.sampleRate()
                val cn = Atrac9.channels()
                AudioPlayer.playVoice(pcm, sr, cn)
                log("backlog replay " + name)
            } catch (e: Throwable) { log("backlog replay fail: " + e) }
        }
    }

    /** 回想：全屏列表（名字金色 + 正文白色），打开时自动滚到最新一条 */
    private fun showBacklog() {
        // EX677 E：旧列表（--ei oldbacklog 1 调试）同样按全 50 场景+当前场景重建
        val rows0 = buildBacklogRows()
        history.clear(); history.addAll(rows0)
        if (history.isEmpty()) return
        log("backlog open: " + history.size)
        val lv = android.widget.ListView(this)
        lv.setBackgroundColor(0xFF0B0F16.toInt())
        lv.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = history.size
            override fun getItem(i: Int) = history[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup?): View {
                val box = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(40, 20, 40, 20)
                }
                box.removeAllViews()
                val who = history[i].first
                val text = history[i].second
                val vo = history[i].third
                if (who.isNotEmpty() || vo.isNotEmpty()) box.addView(TextView(this@MainActivity).apply {
                    this.text = (if (vo.isNotEmpty()) "▶ " else "") + who +
                            (if (vo.isNotEmpty() && who.isEmpty()) "（点击重播语音）" else "")
                    textSize = 13f
                    setTextColor(0xFFC8B583.toInt())
                })
                box.addView(TextView(this@MainActivity).apply {
                    this.text = text
                    textSize = 16f
                    setTextColor(0xFFEDEFF3.toInt())
                    setPadding(0, 6, 0, 0)
                })
                return box
            }
        }
        lv.setOnItemClickListener { _, _, pos, _ ->
            val vo = history[pos].third
            if (vo.isNotEmpty()) replayVoice(vo)
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("回想　" + history.size + " 条")
            .setView(lv)
            .setPositiveButton("关闭", null)
            .create()
        dlg.setOnShowListener {
            dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF0B0F16.toInt()))
            dlg.window?.setLayout(-1, -1)
            lv.setSelection(history.size - 1)
        }
        dlg.show()
    }

    /** EX576：场景结束时整场置读（PC setReaded(texts.len()+3)；无 texts 时 2） */
    private fun markSceneReadAll() {
        val old = sceneReaded[sceneKey]
        var lastTx = -1
        for (k in 0 until lines.length()) {
            val v = lines.optJSONObject(k)?.optInt("tx", -1) ?: -1
            if (v > lastTx) lastTx = v
        }
        val nt = if (lastTx >= 0) lastTx + 4 else 2
        if (old == null || nt > old[1]) sceneReaded[sceneKey] = intArrayOf(old?.getOrNull(0) ?: 0, nt)
    }

    private fun next() {
        if (exo != null) { skipMovie(); return }
        if (waitingChoice) return
        if (lines.length() == 0) return
        val j = li + 1
        if (j < lines.length()) {
            val row = lines.optJSONObject(j)
            val rawW = (row?.optInt("w", 0) ?: 0) + (row?.optInt("ew", 0) ?: 0)
            val w = if (skipMode && !autoMode) 0 else rawW      // PC waitTime × actSkipSpeed（SKIP=0）
            val mo = row?.optInt("mo", 0) == 1
            if (w > 0) {
                // PC：draw 先应用舞台，wait 等对象动画跑完，say 才出字。
                // 以前只有 bgay/cgay 才 preview ⇒ 普通 bg 淡入/立绘动作会先空等再开始；
                // 同一舞台快照则不重放，避免把正在跑的 moving 动画重启。
                val prev = lines.optJSONObject(li)
                if (row != null && stageChanged(row, prev) &&
                    (row.optInt("bt", 0) == 0 && row.optInt("tr", 0) == 0 || row.has("bgay") || row.has("cgay"))) {
                    previewStage(row)
                }
                enterGap(j, w, mo); return
            }
            // EX584：只有 msgoff 没有 wait 时，PC 也要播 500ms 的关窗（MSGFADETIME，envplayer.nut:2537）。
            // 但若这一行同时有整屏转场，PC 是「关窗 + 转场同时跑」⇒ 不要先空等 500ms 再转场（那会多 0.5s）。
            if (mo && !(skipMode && !autoMode)) {
                val trHere = (row?.optInt("bt", 0) ?: 0) + (row?.optInt("tr", 0) ?: 0)
                if (trHere > 0 || !renderer.msgWinVisible()) { renderer.beginGapHide(); show(j); return }
                enterGap(j, 500, true); return
            }
            show(j)
        } else {
            // 场景尾：最后一句之后的 wait/msgoff 先播完再 endScene
            val tail = scene?.optJSONObject("tail")
            val rawW = (tail?.optInt("w", 0) ?: 0) + (tail?.optInt("ew", 0) ?: 0)
            val w = if (skipMode && !autoMode) 0 else rawW
            val moT = tail?.optInt("mo", 0) == 1
            if (w > 0) { enterGap(lines.length(), w, moT); return }
            if (moT && !(skipMode && !autoMode)) {
                val trTail = (tail?.optInt("bt", 0) ?: 0) + (tail?.optInt("tr", 0) ?: 0)
                if (trTail > 0 || !renderer.msgWinVisible()) { renderer.beginGapHide(); endScene(); return }
                enterGap(lines.length(), 500, true); return
            }
            endScene()
        }
    }

    /** EX578：进入「两句之间的空档」——PC 先执行 @wait/envupdate wait，期间 msgoff 关窗 */
    private fun enterGap(target: Int, waitMs: Int, hideWin: Boolean) {
        gapTarget = target
        gapEndAt = android.os.SystemClock.uptimeMillis() + waitMs
        if (hideWin) renderer.beginGapHide()
        ui.removeCallbacks(gapRunnable)
        ui.postDelayed(gapRunnable, waitMs.toLong().coerceAtLeast(1L))
        pacerKick(); view.requestRender()
        log("gap: target=$target wait=" + waitMs + "ms hide=" + hideWin)
    }

    private fun finishGap() {
        if (gapTarget < 0) return
        val t = gapTarget
        gapTarget = -1; gapEndAt = 0L
        ui.removeCallbacks(gapRunnable)
        if (t >= lines.length()) endScene() else show(t)
        pacerKick(); view.requestRender()
    }

    private fun endScene() {
        val o = scene ?: return
        // EX576（PC envplayer.nut:5814-5825 doNextScene）：走完一个场景 = 整场标已读
        markSceneReadAll()
        // [G] autoSaveMode bit1（场景切换自动存档），savesystem.nut:6036-6045
        // EX677 A：PC 无场景尾自动存（旧 Android 额外）→ 移除；场景自动改由新场景首行 maybeSceneAutoSave()（autoSaveMode&2）触发
        val nk = afterScene(o)
        if (nk == null) {
            pendingExitBt = null; pendingExitTr = 0
            if (!waitingChoice) status.text = "END: " + o.optString("title", "")
            return
        }
        if (nk.startsWith("|")) { pendingExitBt = null; pendingExitTr = 0; status.text = "RETURN"; return }
        // EX581（R6）：场景尾的 blacktrans / @trans 挂到下一场景首行（旧屏先淡黑，再淡回新场景）
        val tail = o.optJSONObject("tail")
        if (tail != null) {
            pendingExitHideWin = tail.optInt("mo", 0) == 1
            val bt = tail.optInt("bt", 0)
            if (bt > 0) {
                pendingExitBt = intArrayOf(bt, tail.optInt("btb", 0), tail.optInt("btc", -16777216))
            } else if (tail.optInt("tr", 0) > 0) {
                pendingExitTr = tail.optInt("tr")
                pendingExitRule = tail.optString("rule", "")
                pendingExitVague = tail.optInt("vague", 64)
            }
        }
        loadScene(nk)
    }

    /** EX588：巡检模式下，等这一句稳定（打字/转场完）后截一张，再自动去下一句 */
    private fun maybeSweep(i: Int) {
        if (!sweepMode) return
        if (sweepMax > 0 && sweepSaved >= sweepMax) { sweepMode = false; log("sweep: done max=" + sweepMax); return }
        val o = lines.optJSONObject(i) ?: return
        val extra = (o.optInt("bt", 0) + o.optInt("tr", 0)).toLong()
        val bodyLen = o.optString("t", "").replace("\\n", "").length
        val typeMs = bodyLen.toLong() * 20L
        val delay = maxOf(sweepDelayMs, 400L + typeMs) + extra
        ui.postDelayed({
            if (!sweepMode || li != i) return@postDelayed
            renderer.captureFrame { bmp -> onSweepFrame(i, bmp) }
            view.requestRender()
        }, delay)
    }

    private fun onSweepFrame(i: Int, bmp: android.graphics.Bitmap) {
        val o = lines.optJSONObject(i)
        val key = sceneKey
        val tx = o?.optInt("tx", -1) ?: -1
        val dir = java.io.File(getExternalFilesDir(null), "sweep/" + key.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
        dir.mkdirs()
        val f = java.io.File(dir, String.format("%04d_tx%d.png", i, tx))
        val lineText = o?.optString("t", "") ?: ""
        pool.execute {
            try {
                java.io.FileOutputStream(f).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            } catch (e: Throwable) { log("sweep save fail: " + e) }
            bmp.recycle()
            ui.post {
                sweepSaved++
                log("sweep: " + f.name + " n=" + sweepSaved + " scene=" + key + " tx=" + tx + " t=" + lineText.take(20))
                if (sweepMax > 0 && sweepSaved >= sweepMax) { sweepMode = false; log("sweep: done max=" + sweepMax); return@post }
                if (i + 1 < lines.length()) show(i + 1) else { sweepMode = false; log("sweep: end scene saved=" + sweepSaved) }
            }
        }
    }

    private fun show(i: Int) {
        // EX423：每一句都保证**连续渲染**（消息窗的装饰环/打字机效果要逐帧画；WHEN_DIRTY 会冻住）
        pacerKick()
        val o = lines.getJSONObject(i)
        li = i
        dvGen++      // EX579：换句 ⇒ 上一句的 delayrun 定时全部作废
        // 在影片 early-return 之前消费：否则 previewStage 的时刻会留到影片后的下一句
        val previewT0 = stagePreviewT0; stagePreviewT0 = 0L
        // 先只记位置（影片行会 early return，位置也得留住）；BGM 与标志在函数末尾一起写
        getSharedPreferences("save", 0).edit().putString("scene", sceneKey).putInt("li", i)
            .putBoolean("cleanTitle", false).apply()
        writeResume(sceneKey, i, curBgm, "line")
        val mv = o.optString("mv", "")
        if (mv.isNotEmpty()) { playMovie(mv); return }
        // 背景是【数组】：stage/layer 全部图层，已按 zpos 降序（老数据是字符串，兼容）
        val bgs = ArrayList<String>()
        val bgArr = o.optJSONArray("bg")
        if (bgArr != null) {
            for (k in 0 until bgArr.length()) bgs.add(bgArr.getString(k))
        } else {
            val one = o.optString("bg", "")
            if (one.isNotEmpty()) bgs.add(one)
        }
        val cs = parseChars(o.optJSONArray("c"))
        val cgArr = o.optJSONArray("cg") ?: JSONArray()
        val cgs = ArrayList<String>(cgArr.length())
        for (k in 0 until cgArr.length()) cgs.add(cgArr.getString(k))
        val text = o.optString("t", "")
        val who = o.optString("s", "")
        // 退场的立绘：上一行还在、这一行没了 —— 按 (1−t) 淡出，别让它「啪」地消失
        val gone = parseGone(o.optJSONArray("gone"))
        // 情绪符号（汗滴/问号/闪电）：[[motion 名, xpos, ypos], …]
        val emoArr = o.optJSONArray("emo")
        val emos = ArrayList<EmoSpec>(emoArr?.length() ?: 0)
        if (emoArr != null) for (k in 0 until emoArr.length()) {
            val e = emoArr.getJSONArray(k)
            emos.add(EmoSpec(e.optString(0, ""), e.optDouble(1, 0.0).toFloat(), e.optDouble(2, 0.0).toFloat()))
        }
        // 转场时长与 bg / cg 一一对应（缺席 = 全 0 = 硬切）
        val bgF = fadeArr(o, "bgt", bgs.size)
        val cgF = fadeArr(o, "cgt", cgs.size)
        if (gone.isNotEmpty()) log("gone " + gone.size + " at " + sceneKey + " #" + i)
        // 整帧转场时长（引擎是抓屏淡出，见 envsystem.nut:485）
        // --ei trms N 可以把整帧转场拉长，方便截图确认（调试用）
        var trMs = if (trOverride > 0) trOverride else o.optInt("tr", 0)
        var trRule = o.optString("rule", "")
        var trVague = o.optInt("vague", 64)
        var btTotal = o.optInt("bt", 0)
        var btBegin = o.optInt("btb", 0)
        var btColor = o.optInt("btc", -16777216)
        // EX578：进新场景的 systemTransition 500ms（与行内 @trans 取大者）
        if (sceneEntryTransMs > 0) { trMs = maxOf(trMs, sceneEntryTransMs); sceneEntryTransMs = 0 }
        // EX581（R6）：上一场景尾的 blacktrans / @trans 挂到本场景首行
        val hadPendingExit = pendingExitBt != null
        pendingExitBt?.let { p ->
            btTotal = maxOf(btTotal, p[0]); btBegin = p[1]; btColor = p[2]; pendingExitBt = null
        }
        if (pendingExitTr > 0) {
            trMs = maxOf(trMs, pendingExitTr)
            if (pendingExitRule.isNotEmpty()) trRule = pendingExitRule
            trVague = pendingExitVague
            pendingExitTr = 0; pendingExitRule = ""; pendingExitVague = 64
        }
        anyLineShown = true
        // EX459：画面内平移（bgxy / cgxy，只在真有偏移的行出现）
        val bgXY = readXY(o, "bgxy", bgs.size)
        val cgXY = readXY(o, "cgxy", cgs.size)
        // EX587：bg/CG 的位置动画（如 pm01_01 从下往上看大楼）
        val bgAnimY = parseAnims(o.optJSONArray("bgay"))
        val bgAnimX = parseAnims(o.optJSONArray("bgax"))
        val cgAnimY = parseAnims(o.optJSONArray("cgay"))
        val cgAnimX = parseAnims(o.optJSONArray("cgax"))
        // EX587：msgoff + blacktrans ⇒ 转场期间不画消息窗（PC 先 msgoff 再转场）
        val hideWinInBt = (o.optInt("mo", 0) == 1) || (hadPendingExit && pendingExitHideWin)
        renderer.setHideMsgWinInBt(hideWinInBt)
        if (hadPendingExit) pendingExitHideWin = false
        // EX576：blacktrans 拆成「begin/end + 颜色」；PC 总时长 = begin.time + end.time（envenv.nut:659-698）
        renderer.setLine(bgs, bgF, cs, text, who, cgs, cgF, gone, emos, trMs,
            trRule, trVague, btTotal, btBegin, btColor, bgXY, cgXY,
            bgAnimY, bgAnimX, cgAnimY, cgAnimX, previewT0)
        // EX579（R4）：delayrun —— 在本句显示期间按毫秒应用延迟 envupdate
        scheduleDelayedEvents(o)
        // 预取：当前行 + 下一行要用到的图，让解码在下一帧之前完成（否则新立绘出现时会顿一下）
        runCatching {
            val want = ArrayList<String>(16)
            want.addAll(bgs); want.addAll(cgs); cs.forEach { want.add(it.file) }
            if (i + 1 < lines.length()) {
                val nx = lines.getJSONObject(i + 1)
                nx.optJSONArray("bg")?.let { a -> for (k in 0 until a.length()) want.add(a.getString(k)) }
                nx.optJSONArray("c")?.let { a ->
                    for (k in 0 until a.length()) want.add(a.getJSONArray(k).getString(0))
                }
                nx.optJSONArray("cg")?.let { a -> for (k in 0 until a.length()) want.add(a.getString(k)) }
            }
            renderer.prefetch(want)
        }
        view.requestRender()
        // 重绘循环必须覆盖最长的淡入/淡出，否则 RENDERMODE_WHEN_DIRTY 会把画面停在半透明那一帧
        val fadeMax = maxOf(
            bgF.maxOrNull() ?: 0, cgF.maxOrNull() ?: 0, trMs, btTotal,
            cs.maxOfOrNull { it.animMs } ?: 0, gone.maxOfOrNull { it.animMs } ?: 0
        )
        // EX441：重绘窗口要跟**当前生效**的每字毫秒走（以前写死 28ms；慢档会停在半句）
        animateFor(maxOf(text.length * setMsPerChar + 400L, fadeMax + 120L))
        // EX677 E：回想行不再逐行 append（openBacklog 时按 sceneHist + 当前场景 lines[0..li] 全量重建；去 400 cap）
        // EX667 ⑤c：场景史改为**离开场景时**入史（loadScene 里 pushSceneHistory；当前场景不入史；见 loadScene/adoptSceneHistory）
        // 读数带：场景名 + 行号 + 说话人 + 当前 BGM —— 实机/模拟器出问题时这行就是最省事的定位信息
        val scName = sceneKey.substringBefore('|')
        // 这一句是否读过（PC 导入的 rdscene）：tx < 该场景已读文本数
        val rdInfo = sceneReaded[sceneKey]
        val tx = o.optInt("tx", -1)
        // EX576（PC envplayer.nut:3405-3408）：isReaded(tx) = getReaded >= tx+2
        curIsRead = rdInfo != null && tx >= 0 && rdInfo[1] >= tx + 2
        curWho = who; curText = text
        // EX677 A：event 自动存（PC doText flag&8 && !curEvent && autoSaveMode&4）
        runCatching { maybeEventAutoSave(o) }
        // [G] savesystem.nut:900-913 setReaded(sceneId, value)：把"读到第几句"写进 rdscene
        if (tx >= 0) {
            val old = sceneReaded[sceneKey]
            val nt = maxOf(old?.getOrNull(1) ?: 0, tx + 1)
            if (old == null || nt != old[1]) sceneReaded[sceneKey] = intArrayOf(old?.getOrNull(0) ?: 0, nt)
        }
        val readMark = if (curIsRead) "  【已读】" else ""
        status.text = "$scName  ${i + 1}/${lines.length()}  $who" + (if (curBgm.isNotEmpty()) "  ♪ $curBgm" else "") + readMark
        scheduleAuto()
        // 音频：BGM 只在【换曲】时切；state=0 是真的「停」（不是换曲，见 work/pc_side_report.md §5）
        if (o.has("bgmStop")) {
            // EX582（PC world.nut:1662-1682）：stop 的 time = trans.time（数据里有 4000ms 长淡出），SKIP 时 ×0
            val sf = if (skipMode && !autoMode) 0 else o.optInt("bgmSF", 0)
            log("bgmStop at " + sceneKey + " #" + i + " fade=" + sf)
            curBgm = ""
            pool.execute { AudioPlayer.stopBgm(if (sf > 0) sf else 60) }
        }
        val bgm = o.optString("bgm", "")
        if (bgm.isNotEmpty() && bgm != curBgm) {
            curBgm = bgm
            val bv = o.optDouble("bgmv", 1.0).toFloat().coerceIn(0f, 1f)
            val bf = if (skipMode && !autoMode) 0 else o.optInt("bgmf", 0)
            pool.execute { decodeAndPlayBgm(bgm, fadeInMs = bf, gain = bv) }
        }
        // EX458（P0-1）：三种前缀 se: / lse: / lse!:；EX579 抽成 playSeEvents 供 delayrun 复用
        playSeEvents(o.optJSONArray("se"))
        // 口型：vols（60fps 三态）+ vn（角色名），语音解码完再开播放头
        val v = o.optString("v", "")
        val g = ++voiceGen
        val vsArr = o.optJSONArray("vs")
        // PC envplayer.nut:2039：新行 playVoice 入口先 this.voice.stop(this.VOICESTOPFADE=100ms)。
        // 必须在这里同步停旧语音，不能等异步解码完才在 playVoices() 里停：解码失败/慢时旧语音会续播。
        if (v.isNotEmpty() || (vsArr != null && vsArr.length() > 0)) AudioPlayer.stopVoice()
        if (vsArr != null && vsArr.length() > 1) {
            // EX577：群戏/多人同时说话 —— PC playVoice 遍历全部 voice（并发 3），旧数据只取第一条
            val specs = ArrayList<VoiceSpec>(vsArr.length())
            for (k in 0 until vsArr.length()) {
                val e = vsArr.optJSONObject(k) ?: continue
                if (e.optInt("np", 0) == 1) continue      // PC: scene && noplay ⇒ 这条不播
                val nm = e.optString("v", "")
                if (nm.isEmpty()) continue
                val va = e.optJSONArray("vols")
                val vols = if (va != null && va.length() > 0) IntArray(va.length()) { va.getInt(it) } else null
                specs.add(VoiceSpec(nm, vols, e.optString("n", "")))
            }
            if (specs.isEmpty()) AudioPlayer.stopVoice()
            else pool.execute { playVoicesMulti(specs, g) }
        } else if (v.isEmpty()) {
            // 这一句没语音 ⇒ 立刻掐掉上一句的（引擎也是新行开始就停上一条）
            AudioPlayer.stopVoice()
        } else {
            val volsArr = o.optJSONArray("vols")
            var vols: IntArray? = null
            if (volsArr != null && volsArr.length() > 0) {
                vols = IntArray(volsArr.length()) { volsArr.getInt(it) }
            }
            val vn = o.optString("vn", "")
            pool.execute { playVoice(v, vols, vn, g) }
        }
        // 逐行存档：位置 + 当前 BGM + 全部标志（进程被系统冻结/杀死时 onPause 不一定跑得到）
        getSharedPreferences("save", 0).edit()
            .putString("scene", sceneKey).putInt("li", i).putString("bgm", curBgm).apply()
        saveFlags()
        maybeSweep(i)
    }

    /** 取与图层数组等长的转场时长数组（缺席填 0） */
    /** EX460：这台设备能给的最高刷新率（0 = 取不到） */
    private fun pickHz(): Float {
        // --ei hz 120 可以指定要多少帧（仅调试）；不给就按充电/电量策略取最高档或 60Hz
        val want = hzOverride
        log("display: pickHz want=" + want + " (extras=" + intent?.extras?.keySet()?.joinToString(",") + ")")
        if (want > 0) return want.toFloat()
        return try {
            @Suppress("DEPRECATION")
            val modes = windowManager.defaultDisplay.supportedModes
            refreshBatteryPolicy()
            if (!hzPolicyHigh) {
                modes.filter { it.refreshRate <= 60.5f }.maxByOrNull { it.refreshRate }?.refreshRate ?: 60f
            } else {
                modes.maxOfOrNull { it.refreshRate } ?: 0f
            }
        } catch (t: Throwable) { 0f }
    }

    /** EX459：读 [[x,y],…] 平移表；缺席 = 全 0（返回空表，渲染侧按 0 处理） */
    /** EX579：JSON 数组 → 字符串列表（bg/cg） */
    private fun jsonStrings(a: JSONArray?): ArrayList<String> {
        val out = ArrayList<String>(a?.length() ?: 0)
        if (a != null) for (k in 0 until a.length()) out.add(a.optString(k, ""))
        return out
    }

    /** EX579：c 元组解析（行与 delayrun 事件共用） */
    private fun parseChars(a: JSONArray?): ArrayList<CharSpec> {
        val out = ArrayList<CharSpec>(a?.length() ?: 0)
        if (a == null) return out
        for (k in 0 until a.length()) {
            val e = a.optJSONArray(k) ?: continue
            out.add(CharSpec(
                e.getString(0), e.getString(1),
                e.getDouble(2).toFloat(), e.getDouble(3).toFloat(),
                e.getDouble(4).toFloat(), e.getDouble(5).toFloat(),
                e.getDouble(6).toFloat(), e.getDouble(7).toFloat(),
                e.optString(8, ""),
                (e.optDouble(9, 100.0) / 100.0).toFloat(),
                e.optInt(10, 0),
                e.optDouble(11, e.getDouble(2)).toFloat(),
                e.optInt(12, 0),
                false,
                parseAx(e.optJSONArray(13))
            ))
        }
        return out
    }

    /** EX587：把 [[t,v,t,v,…],…] 解析成动画数组（null=该张不动） */
    private fun parseAnims(a: JSONArray?): List<FloatArray?> {
        if (a == null) return emptyList()
        val out = ArrayList<FloatArray?>(a.length())
        for (i in 0 until a.length()) {
            val e = a.optJSONArray(i)
            if (e == null || e.length() < 2) { out.add(null); continue }
            out.add(FloatArray(e.length()) { k -> e.optDouble(k, 0.0).toFloat() })
        }
        return out
    }

    /** EX587：下一句有 bg/CG 位置动画 + 等待时，先把舞台切过去让动画在「等待」期间就跑完 */
    /** wait 前已应用舞台的起始时刻；show() 消费后清 0（见 StageRenderer.setLine 的 animT0）。 */
    private var stagePreviewT0 = 0L

    /** 下一行舞台是否与当前行不同（baked 每行都是完整快照；相同则不必提前重置动画）。 */
    private fun stageChanged(o: JSONObject, prev: JSONObject?): Boolean {
        if (prev == null) return true
        for (k in arrayOf("bg", "c", "cg", "emo")) {
            if (o.optJSONArray(k)?.toString() != prev.optJSONArray(k)?.toString()) return true
        }
        return o.has("bgay") || o.has("cgay") || o.has("bgax") || o.has("cgax")
    }

    private fun previewStage(o: JSONObject) {
        stagePreviewT0 = android.os.SystemClock.uptimeMillis()
        val bgs = jsonStrings(o.optJSONArray("bg"))
        val cgs = jsonStrings(o.optJSONArray("cg"))
        val cs = parseChars(o.optJSONArray("c"))
        val emos = parseEmos(o.optJSONArray("emo"))
        renderer.applyEventStage(
            bgs, fadeArr(o, "bgt", bgs.size), cs, cgs, fadeArr(o, "cgt", cgs.size),
            emos, readXY(o, "bgxy", bgs.size), readXY(o, "cgxy", cgs.size),
            bgAnimY = parseAnims(o.optJSONArray("bgay")),
            bgAnimX = parseAnims(o.optJSONArray("bgax")),
            cgAnimY = parseAnims(o.optJSONArray("cgay")),
            cgAnimX = parseAnims(o.optJSONArray("cgax"))
        )
        view.requestRender()
    }

    /** 立绘退场快照（gone 元组与 c 同布局 + 第 14 位淡出时长）；行与 delayrun 的 dv 共用。 */
    private fun parseGone(a: JSONArray?): ArrayList<CharSpec> {
        val out = ArrayList<CharSpec>(a?.length() ?: 0)
        if (a == null) return out
        for (k in 0 until a.length()) {
            val e = a.getJSONArray(k)
            out.add(CharSpec(
                e.getString(0), e.getString(1),
                e.getDouble(2).toFloat(), e.getDouble(3).toFloat(),
                e.getDouble(4).toFloat(), e.getDouble(5).toFloat(),
                e.getDouble(6).toFloat(), e.getDouble(7).toFloat(),
                e.optString(8, ""),
                (e.optDouble(9, 100.0) / 100.0).toFloat(),
                if (fadeOverride > 0) fadeOverride else e.optInt(14, 300),
                e.optDouble(11, e.getDouble(2)).toFloat(),
                e.optInt(12, 0),
                true
            ))
        }
        return out
    }

    private fun parseEmos(a: JSONArray?): ArrayList<EmoSpec> {
        val out = ArrayList<EmoSpec>(a?.length() ?: 0)
        if (a == null) return out
        for (k in 0 until a.length()) {
            val e = a.optJSONArray(k) ?: continue
            out.add(EmoSpec(e.optString(0, ""), e.optDouble(1, 0.0).toFloat(), e.optDouble(2, 0.0).toFloat()))
        }
        return out
    }

    /** EX458/EX579/EX582：se 事件（行与 delayrun 共用）；格式 `类型:名字[:volume]` */
    private fun playSeEvents(seArr: JSONArray?) {
        if (seArr == null) return
        for (k in 0 until seArr.length()) {
            val e = seArr.optString(k, "")
            if (e.isEmpty()) continue
            val kind = e.substringBefore(':')
            val rest = e.substringAfter(':')
            val parts = rest.split(":")
            val name = parts.getOrNull(0) ?: ""
            val gain = ((parts.getOrNull(1)?.toFloatOrNull() ?: 100f) / 100f).coerceIn(0f, 1f)
            if (kind.endsWith("!")) {
                val key = kind.dropLast(1) + ":" + name
                logOnce("lse stop " + key)
                pool.execute { AudioPlayer.stopLoopSe(key) }
            } else if (kind.startsWith("lse")) {
                logOnce("lse play " + kind + ":" + name)
                pool.execute { decodeAndLoopSe(kind + ":" + name, name, gain) }
            } else {
                // EX582（PC world.nut:1833）：class se 的 skipFlag=1 ⇒ SKIP 时不播一次性音效
                if (skipMode && !autoMode) { logOnce("se skip (SKIP): " + name); continue }
                pool.execute { decodeAndPlaySe(name, gain) }
            }
        }
    }

    /** EX579（R4）：delayrun —— 到点整屏替换舞台快照 + 执行其中的音频；换句即作废 */
    private fun scheduleDelayedEvents(o: JSONObject) {
        val dv = o.optJSONArray("dv") ?: return
        val g = dvGen
        for (k in 0 until dv.length()) {
            val e = dv.optJSONObject(k) ?: continue
            val at = e.optLong("at", 0L).coerceAtLeast(0L)
            val bg = jsonStrings(e.optJSONArray("bg"))
            val cs = parseChars(e.optJSONArray("c"))
            val cg = jsonStrings(e.optJSONArray("cg"))
            val bgF = fadeArr(e, "bgt", bg.size)
            val cgF = fadeArr(e, "cgt", cg.size)
            val emos = parseEmos(e.optJSONArray("emo"))
            val gone = parseGone(e.optJSONArray("gone"))
            val bgXY = readXY(e, "bgxy", bg.size)
            val cgXY = readXY(e, "cgxy", cg.size)
            val bgAnimY = parseAnims(e.optJSONArray("bgay"))
            val cgAnimY = parseAnims(e.optJSONArray("cgay"))
            val se = e.optJSONArray("se")
            val bgm = e.optString("bgm", "")
            val bgmStop = e.has("bgmStop")
            ui.postDelayed({
                if (g != dvGen) return@postDelayed
                renderer.applyEventStage(bg, bgF, cs, cg, cgF, emos, bgXY, cgXY,
                    bgAnimY = bgAnimY, cgAnimY = cgAnimY, gone = gone)
                if (bgmStop) {
                    val sf = if (skipMode && !autoMode) 0 else e.optInt("bgmSF", 0)
                    curBgm = ""
                    pool.execute { AudioPlayer.stopBgm(if (sf > 0) sf else 60) }
                }
                if (bgm.isNotEmpty() && bgm != curBgm) {
                    curBgm = bgm
                    val bv = e.optDouble("bgmv", 1.0).toFloat().coerceIn(0f, 1f)
                    val bf = if (skipMode && !autoMode) 0 else e.optInt("bgmf", 0)
                    pool.execute { decodeAndPlayBgm(bgm, fadeInMs = bf, gain = bv) }
                }
                playSeEvents(se)
                pacerKick(); view.requestRender(); animateFor(900L)
                log("dv: at=" + at + "ms c=" + cs.size + " bg=" + bg.size +
                    (if (gone.isNotEmpty()) " gone=" + gone.size else "") +
                    (if (se != null) " se=" + se.length() else ""))
            }, at)
        }
    }

    private fun readXY(o: JSONObject, key: String, n: Int): List<FloatArray> {
        val a = o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<FloatArray>(a.length())
        for (k in 0 until a.length()) {
            val e = a.optJSONArray(k)
            out.add(floatArrayOf(
                e?.optDouble(0, 0.0)?.toFloat() ?: 0f,
                e?.optDouble(1, 0.0)?.toFloat() ?: 0f
            ))
        }
        return out
    }

    private fun fadeArr(o: JSONObject, key: String, n: Int): IntArray {
        val a = o.optJSONArray(key) ?: return IntArray(n)
        val out = IntArray(n)
        for (i in 0 until min(n, a.length())) out[i] = a.optInt(i, 0)
        return out
    }

    private fun animateFor(ms: Long) {
        val start = SystemClock.uptimeMillis()
        val run = object : Runnable {
            override fun run() {
                view.requestRender()
                if (SystemClock.uptimeMillis() - start < ms) ui.postDelayed(this, 16)
            }
        }
        ui.post(run)
    }

    /**
     * CONFIG 改值后的**实时生效**（EX16）。对应规格 §7：
     *   · 文字速度：脚本 `envplayer.nut:3227` 是 `chStep = (1 - textSpeed) * 50`（每字毫秒）；
     *     我们既有实现是 `renderer.setMsPerChar(ms)`，等价换算，**不是**脚本里的函数名。
     *   · 自动模式等待：`autoWait = (1 - autoSpeed) * 2000`（envplayer.nut:3228）。
     *   · 音量：分 bgm / se / voice 三组喂 `AudioPlayer.setVolumes`（脚本里 seVolume 同时写
     *     `sysseVolume`，见 `configChange`）。
     * 其余键只落盘，等用到它的地方读 SharedPreferences。
     */
    /**
     * EX442：本次打开 CONFIG 之后**有没有真的改过值**。PC 的 @@openMenuPanel(..., checkConfig=true)@@
     * 只在 changeConfig 为真时才 sysSave（application.nut:340-376）；sysSave 自己弹 DIALOG_SAVING。
     */
    private var cfgDirtySinceOpen = false
    /** EX442：系统菜单刚派发过一个动作（子层关掉时用来判断"菜单本来就开着"） */
    private var sysMenuActPending = false

    private fun applyConfigValue(k: String, v: Float) {
        if (renderer.titlePanelName() == "config") cfgDirtySinceOpen = true
        when (k) {
            "textSpeed" -> {
                // EX441：PC 的 6 档 = chStep {50,40,30,20,10,0} ms/字（override.nut:2528-2532），
                // 最快档是 **0** —— 以前 coerceIn(4,120) 把它截成 4ms，永远比 PC 慢一点。
                setMsPerChar = Math.round((1f - v) * 50f).toLong().coerceIn(0L, 50L)
                renderer.setMsPerChar(setMsPerChar)
                getSharedPreferences("settings", 0).edit().putLong("msPerChar", setMsPerChar).apply()
                log("config→ textSpeed " + v + " ⇒ msPerChar=" + setMsPerChar)
            }
            "autoSpeed" -> {
                // EX441：PC 的 autoWait = (1-autoSpeed)*2000，6 档 {2000,1600,1200,800,400,0}，
                // 最快档 0ms（PC 里 <=0 按 1ms 走）。以前下限 200ms 把最快档顶掉了。
                autoWaitMs = Math.round((1f - v) * 2000f).toLong().coerceIn(0L, 2000L)
                getSharedPreferences("settings", 0).edit().putLong("autoWaitMs", autoWaitMs).apply()
                log("config→ autoSpeed " + v + " ⇒ autoWait=" + autoWaitMs)
            }
            "bgmVolume" -> { setVolBgm = v; AudioPlayer.setVolumes(setVolBgm, setVolSe, setVolVoice) }
            "seVolume", "sysseVolume" -> { setVolSe = v; AudioPlayer.setVolumes(setVolBgm, setVolSe, setVolVoice) }
            "voiceVolume" -> { setVolVoice = v; AudioPlayer.setVolumes(setVolBgm, setVolSe, setVolVoice) }
            "movieVolume" -> { setVolMovie = v; applyMovieVolume() }
            else -> if (voiceLevels.containsKey(k)) voiceLevels[k] = v.coerceIn(0f, 1f)
        }
    }

    /** EX44：最近一次从渲染器量到的舞台像素矩形（x, y, w, h；左上原点） */
    private var movieRect = intArrayOf(0, 0, 0, 0)

    /**
     * 把影片层钉到舞台矩形上（EX44，用户第 1 条）。
     * 出处：原版 playMovieUtil()（savesystem.nut:3710-3747）—— 影片是按舞台尺寸（960×544）
     * 居中的一块四边形，而不是"整窗减信箱"；GL 那边 onSurfaceChanged 的整数信箱才是唯一基准。
     * 参数来自 StageRenderer.onStageRectPx（同一套整数），所以影片左边缘 == 舞台左边缘。
     */
    private fun applyMovieRect(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (movieRect[0] == x && movieRect[1] == y && movieRect[2] == w && movieRect[3] == h) return
        movieRect = intArrayOf(x, y, w, h)
        if (::playerView.isInitialized) {
            playerView.layoutParams = FrameLayout.LayoutParams(w, h).apply {
                leftMargin = x
                topMargin = y
            }
            playerView.requestLayout()
            log("movie layer rect = " + x + "," + y + " " + w + "x" + h + "（= 舞台 glViewport 矩形）")
        }
    }

    /** 影片开播前再对一次位：onSurfaceChanged 可能早于 playerView 建好（首帧前） */
    private fun syncMovieRect() {
        val r = renderer.stageRectPx() ?: return
        applyMovieRect(r[0], r[1], r[2], r[3])
    }

    private fun playMovie(name: String) {
        hideMovie()
        syncMovieRect()
        movieDone = false
        val p = ExoPlayer.Builder(this).build()
        p.volume = setVolMovie.coerceIn(0f, 1f)   // PC 独立 movie 总线：movieVolume（默认 0.6）
        exo = p
        playerView.player = p
        playerView.visibility = View.VISIBLE
        p.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///movie/$name.mp4")))
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { movieDone = true; ui.post { skipMovie() } }
            }
        })
        p.prepare()
        p.play()
        status.text = "▶ $name"
    }

    /** 与剧本无关的一次性影片（启动 LOCO / OP）：播完或点击时回调，不推进剧本 */
    private var bootOnEnd: (() -> Unit)? = null

    /**
     * EX44（用户第 5 条「最开始的 op 视频是不能跳过的」）：这次 boot 影片能不能被点掉。
     * 出处（脚本）：启动/OP 都走 SaveSystem.playMovie()（savesystem.nut:537-566）→
     *   playMovieUtil()（3710-3790）。跳过键只有在 elapsedTime >= cancelWait 之后才被检查
     *   （L3766-3772，cancelWait = DEFAULT_MOVIE_CANCELWAIT × 60 = 180 帧），而且「看过一次」
     *   还会把 ENTER 并进 cancelKey（L558-561）。原版**没有**「点一下立刻跳过 OP」这种入口。
     *   我们这边的「点一下停播」是 EX14 给 EXTRA MOVIE 鉴赏加的手势（原版 shutDown() 在播放中
     *   直接 return，override.nut:5242-5251）⇒ EXTRA 保持可点停，启动/OP 关掉。
     */
    private var bootSkippable = true
    /** EX414 取证：`--ei bootwait N`（ms）—— 卡片出图后**推迟 N ms 才撤影片层**，好让 `screencap` 拍到那一窗 */
    private var bootWaitMs = 0

    /**
     * EX46-④：影片层被撤掉**之前**要先做的事（GL 层先盖黑）。
     * 影片是盖在 GLSurfaceView 之上的 `PlayerView`，所以"撤影片层→露出面板"这一拍
     * 必须先让 GL 上真的有一帧全黑，否则合成时会闪一帧面板。见 [finishBootMovie]。
     */
    private var bootPreHide: (() -> Unit)? = null

    private fun playBootMovie(name: String, skippable: Boolean = true,
                              preHide: (() -> Unit)? = null, onEnd: () -> Unit) {
        hideMovie()
        syncMovieRect()
        bootSkippable = skippable
        bootPreHide = preHide
        bootOnEnd = onEnd
        val p = ExoPlayer.Builder(this).build()
        p.volume = setVolMovie.coerceIn(0f, 1f)   // PC 独立 movie 总线：movieVolume（默认 0.6）
        exo = p
        playerView.player = p
        playerView.visibility = View.VISIBLE
        p.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///movie/$name.mp4")))
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) ui.post { finishBootMovie() }
            }
            // EX24：影片**首帧真的渲染出来**才撤黑罩（黑罩在 GL 层、影片在 PlayerView 层，
            // 撤早了会先看到 EXTRA 面板）。出处：`thread_movie()`（override.nut:5253-5270）
            // 里播放线程接管画面，播完回面板 —— 即"变黑后直接播放"，中间没有别的画面。
            override fun onRenderedFirstFrame() {
                renderer.releaseFade("movie first frame " + name)
                // EX409（用户："摩天轮是卡片一出现就开始动的话，还是改成视频放完再加载卡片"）：
                // 这里不再提前画卡片 —— 卡片只在影片结束后加载（见 finishBootMovie 的 cb()）。
            }
            // 瘦包没有 assets/movie/ ⇒ 这里会立刻报错。不能让黑罩等 4 秒超时：
            // 直接当作"播放结束"，回面板（`thread_movie` 的收尾）。
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                log("boot movie fail: " + name + " → " + (error.errorCodeName ?: error.message))
                renderer.releaseFade("movie error " + name)
                ui.post { finishBootMovie() }
            }
        })
        p.prepare()
        p.play()
        log("boot movie: " + name)
    }

    private fun finishBootMovie() {
        val cb = bootOnEnd ?: return
        bootOnEnd = null
        val pre = bootPreHide
        bootPreHide = null
        if (pre != null) {
            // EX46-④（MOVIE 鉴赏结束/中断）：先让 GL 盖上全黑，**3 帧后再撤影片层**，
            // 这样"影片没了"的那一拍屏上已经是黑的（脚本 show2 的第一帧也是满黑）。
            // 兜底：黑罩在 [StageRenderer.coverBlackNow] 里进 FADE_HOLD，4 秒必定自己放行；
            // 这里即使 cb 抛异常，也只是回不到"淡出黑"（不会永久黑屏）。
            pre()
            ui.postDelayed({
                hideMovie()
                cb()
            }, 48L)
            return
        }
        // EX406（用户："boot 播完进卡片会有黑屏，不能出现黑屏"）：
        // 以前这里是 `hideMovie(); cb()` —— 影片层先撤，GL 才开始切卡片，第一帧的贴图还没上传完
        // ⇒ 中间黑几帧。现在反过来：**先 cb()（切卡片 + 请求渲染）**，等渲染器真的画出标题部件
        // （`titleHasContent()`）再撤影片层；影片层在 GL 之上，正好把加载期盖住。最多等 500 ms 兜底。
        cb()
        var waited = 0
        var extra = 0
        val poll = object : Runnable {
            override fun run() {
                waited += 16
                if (!(renderer.titleHasContent() || waited >= 500)) { ui.postDelayed(this, 16L); return }
                // EX410（用户："还是有一瞬间的黑屏"）：`titleHasContent()` 为真的那一帧可能还没上屏，
                // 立刻 `hideMovie()` 会让 SurfaceView 的移除比 GL 的 present 早一拍 ⇒ 黑一帧。
                // 所以**再过 2 帧**（32 ms）才撤影片层。
                extra += 16
                if (extra < 32) { ui.postDelayed(this, 16L); return }
                // EX414 取证开关：卡片已经出图，但**故意多留影片层一会儿**，
                // 让 `screencap` 能拍到"影片层还在、卡片已在下面"的那一窗（判断黑来自哪一层）。
                if (bootWaitMs > 0) {
                    val w = bootWaitMs; bootWaitMs = 0
                    log("boot movie: bootwait=" + w + "ms（卡片已出图，影片层先不撤，供截图）")
                    ui.postDelayed({ hideMovie() }, w.toLong())
                    return
                }
                hideMovie()
            }
        }
        ui.postDelayed(poll, 16L)
    }

    private fun skipMovie() {
        if (bootOnEnd != null) {
            // EX44：启动影片 / OP 不可跳过（用户第 5 条）。脚本里这条路径唯一的"跳过"是
            // playMovieUtil() 的取消键（savesystem.nut:3766-3772），而且要等 cancelWait；
            // 手机上"点一下"直接映射成跳片 = 我们自己的入口，这里关掉。
            if (!bootSkippable) {
                log("boot/op movie: 点击被忽略（不可跳过，脚本无此入口）")
                return
            }
            finishBootMovie(); return
        }
        if (exo == null) return
        hideMovie()
        // 影片后的下一行也要执行前置 w/ew/mo（以前直接 show(li+1) 跳过）；next() 自己处理尾行
        next()
    }

    private fun hideMovie() {
        playerView.visibility = View.GONE
        playerView.player = null
        runCatching { exo?.stop(); exo?.release() }
        exo = null
    }

    // ---------------- 存档：位置 + 游戏标志 ----------------

    /**
     * 存档状态 = 游戏标志（f.xxx）+ 系统标志（scn_end / costume）+ 已读表 + 勋章 + 路线结局。
     * 只存 scene+li 的话，读档后所有分支条件都会退回默认值。
     * 格式：{"game":{...},"sys":{...},"readed":[...],"medals":[...],"routeEnd":n}
     * 兼容旧存档：没有 "game" 键就按「扁平的游戏标志」读。
     */
    /** 当前所有存档状态序列化成 JSON（自动存档与手动槽位共用） */
    private fun flagsJson(): String {
        val o = JSONObject()
        val g = JSONObject(); for ((k, v) in Flow.game) g.put(k, v); o.put("game", g)
        val st = JSONObject(); for ((k, v) in Flow.str) st.put(k, v); o.put("str", st)
        val sy = JSONObject(); for ((k, v) in Flow.sys) sy.put(k, v); o.put("sys", sy)
        val rd = JSONArray(); for (x in Flow.readed) rd.put(x); o.put("readed", rd)
        val md = JSONArray(); for (x in Flow.medals) md.put(x); o.put("medals", md)
        o.put("routeEnd", Flow.routeEnd)
        return o.toString()
    }

    private fun saveFlags() {
        getSharedPreferences("save", 0).edit().putString("flags", flagsJson()).apply()
        // 自动存档也留一张缩略图（每 20 行一次，避免每句都 readPixels）
        if (li % 20 == 12) captureThumb("slot0")   // 避开刚切场景那一帧（常常还是黑的）
        if (li % 20 == 13) log("audio underrun=" + AudioPlayer.underrunCount())   // BGM 欠载计数（爆音的一个客观指标）
        log("save flags game=" + Flow.game.size + " sys=" + Flow.sys.size + " readed=" + Flow.readed.size + " medals=" + Flow.medals.size)
    }

    private fun loadFlags() {
        val s = getSharedPreferences("save", 0).getString("flags", null) ?: return
        applyFlags(s)
    }

    private fun applyFlags(s: String) {
        Flow.resetAll()
        runCatching {
            val o = JSONObject(s)
            if (o.has("game")) {
                val g = o.optJSONObject("game"); if (g != null) for (k in g.keys()) Flow.game[k] = g.getDouble(k)
                val st = o.optJSONObject("str"); if (st != null) for (k in st.keys()) Flow.str[k] = st.getString(k)
                val sy = o.optJSONObject("sys"); if (sy != null) for (k in sy.keys()) Flow.sys[k] = sy.getDouble(k)
                val rd = o.optJSONArray("readed"); if (rd != null) for (i in 0 until rd.length()) Flow.readed.add(rd.getString(i))
                val md = o.optJSONArray("medals"); if (md != null) for (i in 0 until md.length()) Flow.medals.add(md.getString(i))
                Flow.routeEnd = o.optInt("routeEnd", -1)
            } else {
                for (k in o.keys()) Flow.game[k] = o.getDouble(k)
            }
            log("load flags game=" + Flow.game.size + " sys=" + Flow.sys.size + " readed=" + Flow.readed.size + " medals=" + Flow.medals.size)
        }
    }

    // ---------------- 存档槽位（自动 + 3 个手动） ----------------

    // EX667 ⑤c：槽基准（读档=存档 playTime；新游戏 0）+ 本次会话时长（PC envplayer.getPlayTime 5374-5382）
    private fun playSeconds(): Int =
        gamePlayBaseSec + ((SystemClock.elapsedRealtime() - playSessionT0) / 1000L).toInt()
    // EX676（R39/analyst ④）：PC systemdata 的 sysflag.playTime = **全局累计**（独立于槽位 playTime=本周目基准+会话）；
    // 以前两处都传 playSeconds() → 读 PC 档后会把全局累计覆盖成槽基准。这里分开：sysPlaySeconds = 启动读到的全局基 + 本次会话。
    private var sysPlayT0 = SystemClock.elapsedRealtime()
    private fun sysPlaySeconds(): Int =
        playBaseSec + ((SystemClock.elapsedRealtime() - sysPlayT0) / 1000L).toInt()
    /** EX676：当前场景的 PC curPoint（末行命令 point；0 行选项节点 → pointAt(0)）——选项自动存条件 curPoint>startPoint 用 */
    private fun curPointPc(): Int {
        val ls = lines
        // 0 行选项节点（*dummyselect1/sel_sche_*）：PC 样本 point=1（curPoint=1；save_index points=[] → pointAt 恒 0 → 这里显式 1）
        if (ls.length() == 0) return if ((scene?.optJSONArray("sel")?.length() ?: 0) > 0 || waitingChoice) 1 else 0
        val tx = runCatching { ls.getJSONObject(ls.length() - 1).optInt("tx", 0) }.getOrDefault(0)
        return saveStore.pointAt(sceneKey, tx.coerceAtLeast(0))
    }
    /** EX677 A：PC autoSaveMode（save/0000 config.autoSaveMode：0=off、1=select、2=select+scene、3=select+scene+event；
     *  缺省/非法 → autoSaveSelect/Scene/Event 布尔；都缺 → PC 实档默认 1=仅 select）。 */
    private fun autoSaveModePc(): Int {
        val sys = runCatching { saveStore.readSystem() }.getOrNull() ?: return 1
        val cfg = (sys["config"] as? Map<*, *>) ?: return 1
        val m = (cfg["autoSaveMode"] as? Number)?.toInt() ?: -1
        if (m in 0..3) return m
        val sel = (cfg["autoSaveSelect"] as? Number)?.toInt() ?: 0
        val scn = (cfg["autoSaveScene"] as? Number)?.toInt() ?: 0
        val ev = (cfg["autoSaveEvent"] as? Number)?.toInt() ?: 0
        return (if (sel != 0) 1 else 0) or (if (scn != 0) 2 else 0) or (if (ev != 0) 4 else 0)
    }

    /** 当前行在剧本 texts 里的 0 基下标（烘焙 JSON 的 tx） */
    private fun txNow(): Int = runCatching { lines.getJSONObject(li).optInt("tx", -1) }.getOrDefault(-1)

    /** PC point 反解出的文本下标 -> 本移植的 lines 下标（tx 单调） */
    /** tx → 行下标；读档时必须传**目标场景**的 lines（以前用当前旧场景，跨场景读档会指错行）。 */
    private fun liForTx(tx: Int, ls: JSONArray? = lines): Int {
        val arr = ls ?: lines
        if (arr.length() == 0) return 0
        var best = 0
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i)?.optInt("tx", -1) ?: -1
            if (t < 0) continue
            if (t <= tx) best = i
            if (t >= tx) return i
        }
        return best
    }

    private fun targetLi(key: String, tx: Int): Int =
        liForTx(tx, runCatching { getScene(key)?.optJSONArray("lines") }.getOrNull() ?: lines)

    private fun saveCfg(): GameSave.Cfg = GameSave.Cfg(
        setVolBgm.toDouble(), setVolSe.toDouble(), setVolVoice.toDouble(),
        (1f - setMsPerChar / 50f).coerceIn(0f, 1f).toDouble(),
        // task-46 B1：autoSpeed 用 double 计算（默认 autoWait=1200 → 1.0-0.6=0.4 double → f32 0x3ECCCCCD = PC 0.4f；旧 float 1f-0.6f=0.399999976 差 1ulp）
        (1.0 - autoWaitMs / 2000.0).coerceIn(0.0, 1.0).toFloat().toDouble(),
        setVolMovie.toDouble(),
        voiceLevels.mapValues { it.value.toDouble() }
    )

    private var sysSaveGen = 0
    /** EX337：LOAD 面板正在播 hide（点黑区退出），播完要把标题菜单接回来 */
    private var loadPanelClosing = false
    /** pm_saveload 当前绝对页：0..9 = 手动 LOAD，10..19 = QUICKLOAD */
    private var loadPage = 0

    /**
     * PC 的 sysSave(false)：EXTRA 退出到主菜单时只写 **save/0000**（systemdata），
     * 把 rdfile / rdscene / sysflag0（含 album/movie/diary 的 NEW 位）与 playTime 落盘。
     * 不写 save/0001 的槽位；弹 DIALOG_SAVING（PC 用 getSystemDataText），写完后立刻收起。
     */
    private fun sysSaveOnExtraExit(after: () -> Unit = {}) {
        val gen = ++sysSaveGen
        pacerKick()
        renderer.setDialogKey("NOTIFY_normal", "DIALOG_SAVING", renderer.dataName(false), onTitle = true)
        view.requestRender()
        val ok = runCatching { writeSystemData() }.isSuccess
        log("sysSave(EXTRA exit): write save/0000 ok=" + ok +
                " readed=" + Flow.readed.size + " scenes=" + sceneReaded.size + " sys=" + Flow.sys.size)
        if (!ok) {
            // EX395：这条是**系统数据**写失败 —— 与游戏内存档失败区分措辞
            renderer.setDialogText("OK_normal", "系统数据保存失败", onTitle = true)
            android.widget.Toast.makeText(this, "系统数据保存失败", android.widget.Toast.LENGTH_SHORT).show()
        }
        // 留出可见时间：PC 的 ConfirmDialog 在同步存盘期间显示，这里存得太快，至少让“正在保存”能被看到
        val delay = if (ok) 700L else 1200L
        ui.postDelayed({
            if (gen == sysSaveGen) {
                renderer.cancelDialog()
                view.requestRender()
                // 存完/弹窗完全展开之后才切主菜单（PC：sysSave 在 return main_menu 之前）
                runCatching { after() }
            }
        }, delay)
    }

    /** sysSave 完成后的那一拍：才真正回标题菜单（EX44 的 TITLEMENU/show3 31f） */
    private fun finishExtraExitToTitle() {
        renderer.setTitle("menu", fromExtra = true)
        startTitleBgm()
        pacerKick()
        view.requestRender()
        log("extra: exit → title menu（sysSave 完成后）")
    }

    /** 重写 save/0000/savedata_00.bin（systemdata）。[G] 每次 doSave 都带 systemBackup（savesystem.nut:3047-3054） */
    private fun writeSystemData(autopoint: Int? = null, lastSave: Int? = null, quick: Map<String, Any?>? = null) {
        val base = runCatching { saveStore.readSystem() }.getOrNull()
        saveStore.writeSystem(GameSave.system(saveStore, base, sysPlaySeconds(), sceneReaded, saveCfg(), autopoint, lastSave, quick))
        // EX418（用户拍板）：**写档后不刷新 ISLA 解锁**。这条以前是 "EXTRA/CONFIG/房间/存档面板退出后徽章消失"
        // 的直接触发点：刚写完盘、`Flow.sys` 还没重新装配，读到不含 scn_end 的表就判成"未通关"。
        // 现在改由"读系统数据"那条路统一刷（applySystemMerged），退出这些界面不再重算。
    }

    /**
     * 组装一条 gamedata0。[base] = 该槽位原来的记录（EX362：以旧记录为底再覆盖我们管得着的字段，
     * 这样 PC 带来的 `sceneCur`/`sceneArg`/`history` 不会被一次存档抹掉）。
     */
    private fun makeGamedata(thumb: ByteArray?, base: Map<String, Any?>? = null,
                             pointOverride: Int? = null, textOverride: String? = null): LinkedHashMap<String, Any?> = GameSave.gamedata(
        saveStore, sceneKey, if (txNow() >= 0) txNow() else 0, GameSave.saveText(curWho, curText),
        scene?.optString("title", "") ?: "", thumb, playSeconds(), sceneReaded, base, sceneHist,
        startKey = playStartKey, pointOverride = pointOverride, textOverride = textOverride
    )

    // ===== EX676 捕获合同（R39）：选项自动档=场景+选项面板；手动/QUICKSAVE=纯场景 =====
    /** 选项自动档：PC onFirstSelectShow（envplayer 5162-5170）：首显动画播完（show 30f）时存一次；
     *  条件 startPoint==null || curPoint>startPoint（读档落在选项点→curPoint==startPoint→不存）；每次选项只存一格。 */
    private val optionThumbRun = Runnable {
        if (!optionSavePending || !waitingChoice || !renderer.choicesOpen()) return@Runnable
        val seq = optionSaveSeq
        val curPc = curPointPc()
        if (sceneStartPc >= 0 && curPc <= sceneStartPc) {
            optionSavePending = false
            log("option autosave: skip (curPoint=" + curPc + " <= startPoint=" + sceneStartPc + "；读档落在选项点) seq=" + seq)
            return@Runnable
        }
        if ((autoSaveModePc() and 1) == 0) {
            optionSavePending = false
            log("option autosave: skip (autoSaveMode=" + autoSaveModePc() + " 无 select 位) seq=" + seq)
            return@Runnable
        }
        log("option autosave: show 30f done → capture scene+options & write (curPoint=" + curPc + " > startPoint=" + sceneStartPc + ") seq=" + seq)
        captureSceneThumb(keepChoices = true) { rgb ->
            if (rgb != null && seq == optionSaveSeq && waitingChoice && renderer.choicesOpen() && optionSavePending) {
                optionSavePending = false
                runCatching { autoSavePc(rgb) }
                    .onSuccess { sl -> log("option autosave: write page=" + (sl?.first ?: -1) + " idx=" + (sl?.second ?: -1) + " scene=" + sceneKey + " point=" + curPointPc() + " thumb=scene+options") }
                    .onFailure { log("option autosave fail: " + it) }
            } else if (waitingChoice && renderer.choicesHiddenByMenu && seq == optionSaveSeq && optionSavePending) {
                // 被菜单隐藏打断：保留 pending（关菜单恢复后重调度一次）；不写档
                log("option autosave: defer (choices hidden by menu) seq=" + seq)
            } else {
                optionSavePending = false
                log("option autosave: cancel (picked/changed before write) seq=" + seq)
            }
        }
    }
    /** EX676 M2 终案（Lead/PixelCopy）：直接抓 SurfaceView 当前**呈现帧**（=实屏 GL：场景+选项条；≡/菜单是 overlay View 不入内），
     *  按 stageRectPx 裁舞台 → 178×100 RGB24。不强制捕获 draw、不隐藏屏上内容、不依赖 GL readPixels（emulator 默认帧缓冲/强制 FBO 均不可靠）。
     *  keepChoices=true=选项自动档（当前屏=场景+选项条）；false=手动/QUICKSAVE 兜底（正常屏；主路径仍 lastCrispThumb 纯舞台）。 */
    private fun captureSceneThumb(keepChoices: Boolean, cb: (ByteArray?) -> Unit) {
        val w = view.width; val h = view.height
        if (w <= 0 || h <= 0 || android.os.Build.VERSION.SDK_INT < 24) { cb(null); return }
        runCatching {
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(view, bmp, { result ->
                if (result != android.view.PixelCopy.SUCCESS) { log("PixelCopy fail result=" + result); cb(null); return@request }
                thumbPool.execute {
                    val rgb = runCatching {
                        val sr = renderer.stageRectPx()
                        val src = if (sr != null && sr[0] >= 0 && sr[1] >= 0 && sr[2] > 8 && sr[3] > 8 &&
                            sr[0] + sr[2] <= w && sr[1] + sr[3] <= h)
                            android.graphics.Bitmap.createBitmap(bmp, sr[0], sr[1], sr[2], sr[3]) else bmp
                        saveStore.rgbOf(src)
                    }.getOrNull()
                    // EX676 M2 安全兜底：PixelCopy 在部分环境可能只拿到黑/残帧（emulator 实测）；亮度不足则不用，退回上一张完整场景缩略图，绝不写黑图。
                    val mean = if (rgb != null) {
                        var s = 0L; var n = 0; var i = 0
                        while (i + 2 < rgb.size) { s += (rgb[i].toInt() and 255) + (rgb[i + 1].toInt() and 255) + (rgb[i + 2].toInt() and 255); n += 3; i += 3 * 37 }
                        if (n > 0) s.toDouble() / n else 0.0
                    } else 0.0
                    val good = rgb != null && mean >= 12.0
                    if (!good) {
                        val fb = if (keepChoices) lastThumbRgb else (renderer.lastCrispThumb ?: lastThumbRgb)
                        log("PixelCopy thumb unusable mean=" + String.format(java.util.Locale.US, "%.1f", mean) + " -> fallback=" + (fb?.size ?: -1))
                        ui.post { cb(fb) }
                        return@execute
                    }
                    if (!keepChoices) lastThumbRgb = rgb
                    log("PixelCopy thumb: " + w + "x" + h + " keepChoices=" + keepChoices + " rgb=" + (rgb?.size ?: -1) + " mean=" + String.format(java.util.Locale.US, "%.1f", mean))
                    ui.post { cb(rgb) }
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure { log("PixelCopy request fail: " + it); cb(null) }
    }
    /** 截图 -> 178x100 RGB24（存进 gamedata0 的 thumbnail，PC 就是这么存的） */
    private fun captureSaveThumb(cb: (ByteArray?) -> Unit) {
        // EX561（用户：「save 打开时会突然舞台背景闪烁一下，load/quick load 没有」）：
        // 根因就是下面这个 `hideUIForCapture` —— 为了抓"纯场景"会把菜单藏掉**一帧**，看起来闪。
        // 现在菜单抓帧那一帧（本来就为了糊底而不画菜单/窗口）顺手存了一张 178×100 的清晰缩略图，
        // 存档直接用这张：不藏 UI、不闪、口径还和 PC 一致（纯场景、无菜单无对话框）。
        renderer.lastCrispThumb?.let { crisp ->
            log("save thumb: 用菜单抓帧的清晰缩略图（不藏 UI，不闪）")
            lastThumbRgb = crisp
            cb(crisp)
            return
        }
        log("save thumb: 无菜单抓帧缓存 → 走 FBO 纯场景捕获（EX676 合同；不再 hideUIForCapture 抓整屏）")
        // EX676（R39）：手动/QUICKSAVE = 纯场景（隐藏全部 UI+选项；PC snap 口径）；FBO 离屏帧，不依赖菜单抓帧缓存
        captureSceneThumb(keepChoices = false) { rgb -> cb(rgb) }
    }

    /** EX677 F（PC getMotionFocus/motFcs）：SAVE/LOAD 打开/刷新页时预选槽 = (lastSave-1)%6（非 lastSave 页=0）；只高亮不触发点击 */
    private fun applyPanelFocus(pageNo: Int) {
        val focus = if (pageNo == lastSavePage()) lastSaveFocus() else 0
        renderer.clearSaveSlotSelect()
        renderer.setSaveSlotSelect(focus, 2f)
        log("panel focus: page=" + (pageNo.coerceIn(0, 9) + 1) + "/10 focus=" + (focus + 1) + " (lastSave page=" + (lastSavePage() + 1) + ")")
    }
    /** EX677 F：lastSave 槽焦点 = (lastSave-1)%6 */
    private fun lastSaveFocus(): Int {
        val sys = runCatching { saveStore.readSystem() }.getOrNull() ?: return 0
        val t0 = sys["title0"] as? Map<*, *> ?: return 0
        val last = (t0["lastSave"] as? Number)?.toInt() ?: 0
        return if (last <= 0) 0 else (((last - 1) % PcSave.PAGE_SIZE) + PcSave.PAGE_SIZE) % PcSave.PAGE_SIZE
    }
    private fun refreshSlotThumbs(pageNo: Int = 0) {
        applyPanelFocus(pageNo)
        val page = runCatching { saveStore.readPage(pageNo) }.getOrNull()
        for (i in 0 until 6) {
            val s = page?.getOrNull(i)
            renderer.setSlotThumb(i, if (s != null && !s.empty) saveStore.thumbnailBitmap(s) else null)
        }
        view.requestRender()
    }

    private fun pcSlotInfo(i: Int): Triple<String, String, Long> {
        val s = if (i == 0) autoSlotOrNull() else runCatching { saveStore.readSlot(0, i - 1) }.getOrNull()
        if (s == null || s.empty) return Triple("", "（空）", 0L)
        val label = (if (s.title.isEmpty()) s.sceneKey else s.title) + "\n" + s.text
        return Triple(s.sceneKey, label, s.millis())
    }

    /** 自动存档在 PC 布局里的位置：autopoint 是 0..59 的轮转指针（savesystem.nut:3227-3234） */
    private fun autoSlotOrNull(): PcSave.Slot? {
        val sys = runCatching { saveStore.readSystem() }.getOrNull() ?: return null
        val t0 = sys["title0"] as? Map<*, *> ?: return null
        var ap = (t0["autopoint"] as? Number)?.toInt() ?: 0
        if (ap !in 0 until 60) ap = 0
        val no = PcSave.AUTO_START + (ap - 1 + 60) % 60
        return runCatching { saveStore.readSlot(no / 6, no % 6) }.getOrNull()
    }

    /**
     * 手动槽位 1..6 → save/0001/savedata_00.bin 的 index 0..5
     * （PC PACKMODE=1：page = no/6，slot = no%6，见 savesystem.nut:3043-3054）。
     * PC 共 10 页 × 6 = 60 个手动槽；本移植面板只有 6 格，先用第 0 页。
     */
    private fun saveSlot(i: Int) {
        if (i !in 1..6) return
        if (sceneKey.isBlank() || lines.length() == 0) {
            android.widget.Toast.makeText(this, "当前没有可保存的进度", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        // EX362：先取该槽原来的记录，存档时以它为底（保留我们不写的字段）
        val oldBase = runCatching { saveStore.readSlot(0, i - 1)?.gd }.getOrNull()
        fun finish(rgb: ByteArray?) {
            if (!done.compareAndSet(false, true)) return
            runCatching {
                saveStore.putSlot(0, i - 1, makeGamedata(rgb, oldBase))
                writeSystemData(lastSave = i)
                log("PcSave slot " + i + " -> " + saveStore.gameFile(0).absolutePath +
                        " idx=" + (i - 1) + " scene=" + sceneKey + " tx=" + txNow() + " point=" + saveStore.pointAt(sceneKey, txNow()))
                refreshSlotThumbs()
                android.widget.Toast.makeText(this, "已保存到槽位 " + i, android.widget.Toast.LENGTH_SHORT).show()
            }.onFailure {
                log("PcSave slot fail: " + it)
                android.widget.Toast.makeText(this, "保存失败：" + it.message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        captureSaveThumb { rgb -> finish(rgb) }
        ui.postDelayed({ finish(lastThumbRgb) }, 900)   // 没抓到新帧就退回上一张
    }

    /**
     * QUICK LOAD：用户确认"快速存档"就是 `save/0001/savedata_10..19.bin`（自动存档页），
     * 不是 systemdata 的 `quickdata`。这里列出这 10 页里的所有非空槽（按时间倒序），点哪条读哪条；
     * 一页都没有时才退回 `quickdata`（PC 脚本的 doQuickSave 字段，兼容旧存档）。
     */
    private fun loadQuick() {
        val entries = ArrayList<PcSave.Slot>()
        val firstPage = PcSave.AUTO_START / PcSave.PAGE_SIZE          // 10
        for (page in firstPage until firstPage + PcSave.AUTO_PAGES) {  // 10..19
            val slots = runCatching { saveStore.readPage(page) }.getOrNull() ?: continue
            for (s in slots) if (!s.empty) entries.add(s)
        }
        if (entries.isEmpty()) {
            log("PcSave quick: save/0001/savedata_10..19 全空 → 退回 quickdata")
            loadQuickData()
            return
        }
        entries.sortByDescending { it.millis() }
        val lv = android.widget.ListView(this)
        lv.setBackgroundColor(0xFF0B0F16.toInt())
        lv.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(i: Int) = entries[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup?): View {
                val tv = (convert as? TextView) ?: TextView(this@MainActivity).apply {
                    setTextColor(0xFFEDEFF3.toInt())
                    textSize = 14f
                    setPadding(28, 18, 28, 18)
                }
                val s = entries[i]
                val time = if (s.millis() > 0) java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(s.millis())) else ""
                tv.text = "快速 " + s.page + "-" + (s.index + 1) + "　" + time + "\n" +
                        (if (s.title.isEmpty()) s.sceneKey else s.title) + "\n" + s.text
                return tv
            }
        }
        lv.setOnItemClickListener { _, _, which, _ -> loadAutoSlot(entries[which]) }
        slotsDlg = android.app.AlertDialog.Builder(this)
            .setTitle("快速存档（save/0001/savedata_10..19）")
            .setView(lv)
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 从任意 `PcSave.Slot` 进游戏（快速存档列表用） */
    private fun loadAutoSlot(s: PcSave.Slot) {
        applySystemMerged(runCatching { saveStore.readSystem() }.getOrNull())
        val (key, tx) = GameSave.apply(saveStore, s.gd, sceneReaded)
        applyLoadedPlayState(s.gd)
        renderer.setSceneReaded(sceneReaded)
        exitTitleForGame()
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = ""
        pendingLi = targetLi(key, tx)
        pendingLoadedPoint = s.point
        runCatching { markLoadedPointer(key, pendingLi) }
        log("PcSave quick load page=" + s.page + " idx=" + s.index +
                " " + key + " point=" + s.point + " tx=" + tx + " li=" + pendingLi)
        loadScene(key)
    }

    /** 兼容旧路径：`title0.quickdata` 里的一份 gamedata0 */
    private fun loadQuickData() {
        val sys = runCatching { saveStore.readSystem() }.getOrNull()
        val t0 = sys?.get("title0") as? Map<*, *>
        val qd = t0?.get("quickdata") as? Map<*, *>
        val storage = qd?.get("storage")?.toString() ?: ""
        if (qd == null || storage.isEmpty()) {
            android.widget.Toast.makeText(this, "没有快速存档", android.widget.Toast.LENGTH_SHORT).show()
            log("PcSave quick load: quickdata 也为空")
            return
        }
        @Suppress("UNCHECKED_CAST")
        val gd = qd as Map<String, Any?>
        applySystemMerged(sys)
        val (key, tx) = GameSave.apply(saveStore, gd, sceneReaded)
        applyLoadedPlayState(gd)
        renderer.setSceneReaded(sceneReaded)
        exitTitleForGame()
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = ""
        pendingLi = targetLi(key, tx)
        val point = (qd["point"] as? Number)?.toInt() ?: 0
        pendingLoadedPoint = point
        log("PcSave quick load quickdata " + key + " point=" + point + " tx=" + tx)
        loadScene(key)
    }

    /**
     * 读 0000 的全局属性，但**不丢当前会话已有**的"只增"位：
     *  - rdfile / 读过的资源：并集；
     *  - rdscene / 场景进度：text 取 max；
     *  - sysflag0 的 album/movie/diary/scn_end/costume 位：按位或；isla 取 max。
     *
     * 这样启动读 0000 不会把 SP 里刚看过、但 0000 还没落盘的 EXTRA 角标打回去。
     */
    private fun applySystemMerged(sys: java.util.LinkedHashMap<String, Any?>?) {
        val oldReaded = ArrayList(Flow.readed)
        val oldScenes = HashMap(sceneReaded)
        val oldSys = HashMap(Flow.sys)
        GameSave.applySystem(saveStore, sys, sceneReaded)
        Flow.readed.addAll(oldReaded)
        for ((k, v) in oldScenes) {
            val cur = sceneReaded[k]
            if (cur == null) sceneReaded[k] = v
            else sceneReaded[k] = intArrayOf(cur[0], maxOf(cur[1], v[1]))
        }
        for ((k, v) in oldSys) {
            val nv = v.toInt()
            if (nv == 0) continue
            val bitwise = k.startsWith("sys_album_") || k.startsWith("sys_movie_") ||
                    k.startsWith("sys_diary_") || k.startsWith("sys_scn_end_") || k == "sys_costume_00"
            when {
                bitwise -> Flow.sys[k] = (((Flow.sys[k] ?: 0.0).toInt()) or nv).toDouble()
                k == "sys_isla" -> Flow.sys[k] = maxOf((Flow.sys[k] ?: 0.0).toInt(), nv).toDouble()
            }
        }
        renderer.setSceneReaded(sceneReaded)
        // EX418（用户拍板 + 他们的方案）：ISLA 徽章的"唯一真相"是一个**单例变量**（`StageRenderer.islaEnabledCache`），
        // 按钮只读这个变量；变量只在**真正读了系统数据**的时刻（本函数）由表刷新 —— 也就是
        // "启动读完档 / 读档换档 / 换新档"这几处。EXTRA/CONFIG/房间/存档面板退出、菜单子项返回、
        // 卡片→菜单**一律不刷**（那些路径不会改变解锁状态，刷新只会被半更新的表带偏）。
        runCatching { renderer.refreshIslaEnabled() }
    }

    /** 启动日志用：当前 sceneReaded 能判成"已解锁"的 DIARY 条目数（与 StageRenderer.sceneReadedAt 同口径） */
    private fun diaryUnlockedCount(): String {
        return runCatching {
            val j = JSONObject(assets.open("config/replaymode.json").bufferedReader().use { it.readText() })
            val sec = j.optJSONObject("0") ?: j
            val list = sec.optJSONArray("list") ?: return "0/0"
            var n = 0
            for (i in 0 until list.length()) {
                val e = list.optJSONArray(i) ?: continue
                val scene = e.optString(1, "").lowercase()
                var label = e.optString(2, "")
                if (label.isNotEmpty() && !label.startsWith("*")) label = "*" + label
                if ((sceneReaded[scene + "|" + label]?.getOrNull(1) ?: 0) > 0) n++
            }
            n.toString() + "/" + list.length()
        }.getOrDefault("?/?")
    }

    /**
     * 从标题进入游戏：清标题画面、切回 WHEN_DIRTY、显示工具条、关掉存档列表。
     * 只在**读档成功**后调用（空槽不把人从标题踢走）。
     */
    private fun exitTitleForGame() {
        // 2026-11-09（交叉检查·可疑 6）：AUTO/SKIP 是跨界面不自动复位的开关。
        // 上一次开着 AUTO 回标题、再进新游戏/读档，会自己往下播（顶栏此时是 GONE，用户看不出原因）。
        autoMode = false
        skipMode = false
        if (::autoBtn.isInitialized) autoBtn.alpha = 0.5f
        if (::skipBtn.isInitialized) skipBtn.alpha = 0.5f
        slotsDlg?.dismiss(); slotsDlg = null
        runCatching { renderer.cancelDialog() }
        if (!titleMode) return
        titleMode = false
        runCatching { renderer.setTitle(null) }
        // EX585（用户：「第二次进入 ADV 主线时系统菜单按钮消失」）：第一次进游戏时按钮默认可见；
        // 中间开过系统菜单/面板会把它设成 GONE，而回标题后再进游戏没人复位 ⇒ 第二次就没了。
        // 这里统一交给 updateSysBtn 的显示条件（游戏内 + 无面板才显示）。
        updateSysBtn()
        view.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
        if (::bar.isInitialized) {
            bar.visibility = View.VISIBLE
            ui.removeCallbacks(hideBar)
            ui.postDelayed(hideBar, 3000)
        }
        hasSave = true
        log("title → game（读档入口）")
    }

    /**
     * 独立 resume 档（审查项 4）：filesDir/session/resume.json，与 PC 的 save/0000+0001 完全分离。
     * 只存"上次行位置 + BGM + 时间/原因"；完整 flags 仍在 SP/自动档里，冷启动提示优先读它。
     */
    private fun sessionFile() = java.io.File(filesDir, "session/resume.json")

    private fun writeResume(scene: String, line: Int, bgm: String, reason: String) {
        if (scene.isBlank() || line < 0) return
        runCatching {
            val f = sessionFile()
            f.parentFile?.mkdirs()
            val o = org.json.JSONObject()
                .put("version", 1).put("scene", scene).put("li", line).put("bgm", bgm)
                .put("savedAt", System.currentTimeMillis()).put("reason", reason)
            val tmp = java.io.File(f.parentFile, "resume.json.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }
    }

    private fun readResume(): Triple<String, Int, String>? = runCatching {
        val f = sessionFile()
        if (!f.exists() || f.length() == 0L) return@runCatching null
        val o = org.json.JSONObject(f.readText())
        val sc = o.optString("scene", "")
        val li2 = o.optInt("li", -1)
        if (o.optInt("version", 0) != 1 || sc.isBlank() || li2 < 0) return@runCatching null
        Triple(sc, li2, o.optString("bgm", ""))
    }.getOrNull()

    /** 读档后立刻把"当前行指针 + flags"写进 SP：读档后马上被杀也不会回到旧档（审查项 4）。 */
    private fun markLoadedPointer(key: String, p: Int) {
        getSharedPreferences("save", 0).edit()
            .putString("scene", key).putInt("li", p).putString("bgm", "")
            .putBoolean("cleanTitle", false).apply()
        saveFlags()
    }

    private fun loadSlot(i: Int) {
        if (i == 0) { if (loadAutoFromPc()) return; loadSlotSp(0); return }
        val s = runCatching { saveStore.readSlot(0, i - 1) }.getOrNull()
        if (s == null || s.empty) {
            android.widget.Toast.makeText(this, "这个槽位是空的", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        exitTitleForGame()
        applySystemMerged(runCatching { saveStore.readSystem() }.getOrNull())
        val (key, tx) = GameSave.apply(saveStore, s.gd, sceneReaded)
        applyLoadedPlayState(s.gd)
        renderer.setSceneReaded(sceneReaded)
        if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = ""                 // [G] PC 格式里没有 BGM 字段，loadScene 用 bgmBefore(li) 回扫
        pendingLi = targetLi(key, tx)
        pendingLoadedPoint = s.point
        runCatching { markLoadedPointer(key, pendingLi) }
        log("PcSave load slot " + i + " " + key + " point=" + s.point + " tx=" + tx + " li=" + pendingLi)
        loadScene(key)
        // task-51 B5 调试：--ei loadslot N --ei saveafter 1 → 读档 3.2s 后回存同一槽（PC 0001 push→load→save 逐字节用；仅调试）
        if (dbgInt("saveafter", 0) == 1) ui.postDelayed({ saveSlot(1) }, 3200)
    }

    /** pm_saveload 的面板读档：page 0..9 = 手动、10..19 = QUICKLOAD；slot 0..5 */
    private fun loadSlotPage(page: Int, slot: Int) {
        val s = runCatching { saveStore.readSlot(page, slot) }.getOrNull()
        if (s == null || s.empty) {
            android.widget.Toast.makeText(this, "这个槽位是空的", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        exitTitleForGame()
        applySystemMerged(runCatching { saveStore.readSystem() }.getOrNull())
        val (key, tx) = GameSave.apply(saveStore, s.gd, sceneReaded)
        applyLoadedPlayState(s.gd)
        renderer.setSceneReaded(sceneReaded)
        if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = ""
        pendingLi = targetLi(key, tx)
        pendingLoadedPoint = s.point
        runCatching { markLoadedPointer(key, pendingLi) }
        log("PcSave load page=" + page + " slot=" + slot + " " + key + " point=" + s.point + " tx=" + tx)
        loadScene(key)
    }

    private fun loadAutoFromPc(): Boolean {
        val s = autoSlotOrNull() ?: return false
        if (s.empty) return false
        return runCatching {
            exitTitleForGame()
            applySystemMerged(saveStore.readSystem())
            val (key, tx) = GameSave.apply(saveStore, s.gd, sceneReaded)
            renderer.setSceneReaded(sceneReaded)
            if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
            curBgm = ""; AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
            pendingBgm = ""
            pendingLi = targetLi(key, tx)
            pendingLoadedPoint = s.point
            runCatching { markLoadedPointer(key, pendingLi) }
            log("PcSave load auto " + key + " point=" + s.point + " tx=" + tx)
            loadScene(key)
            true
        }.getOrDefault(false)
    }

    /** 旧 SharedPreferences 存档的读法（自动存档的兼容回退；手动槽位已改走 PC 格式） */
    private fun loadSlotSp(i: Int) {
        val sp = getSharedPreferences("save", 0)
        val sc: String
        val li2: Int
        val bgm: String
        val fl: String?
        if (i == 0) {
            sc = sp.getString("scene", "") ?: ""
            li2 = sp.getInt("li", -1)
            bgm = sp.getString("bgm", "") ?: ""
            fl = sp.getString("flags", null)
        } else {
            sc = sp.getString("slot" + i + "_scene", "") ?: ""
            li2 = sp.getInt("slot" + i + "_li", -1)
            bgm = sp.getString("slot" + i + "_bgm", "") ?: ""
            fl = sp.getString("slot" + i + "_flags", null)
        }
        if (sc.isNullOrBlank()) { android.widget.Toast.makeText(this, "这个槽位是空的", android.widget.Toast.LENGTH_SHORT).show(); return }
        exitTitleForGame()
        if (fl != null) applyFlags(fl)
        // EX667 ⑤c：旧 SP 档无 playTime/start/history → 槽基 0、起点由 loadScene 首场景置、场景史清空
        gamePlayBaseSec = 0; playSessionT0 = SystemClock.elapsedRealtime(); playStartKey = ""
        sceneHist.clear(); curHistEntry = null; curSelIdx = -1
        if (::titleOverlay.isInitialized) titleOverlay.visibility = View.GONE
        curBgm = ""
        AudioPlayer.stopBgm(); AudioPlayer.stopVoice()
        pendingBgm = bgm
        pendingLi = li2
        pendingLoadedPoint = -1
        getSharedPreferences("save", 0).edit().putBoolean("cleanTitle", false).apply()
        log("load slot(SP) " + i + " " + sc + "#" + li2)
        loadScene(sc)
    }

    /**
     * 自动存档（10 页 × 6 = 60 个轮转槽；PC doAutoSave no = autopoint，见 savesystem.nut:3219-3269）。
     * advance=false：只覆盖当前 autopoint 槽、不推进轮转 —— onPause / 回标题 / onStop 的"挂起"写入用它，
     * 否则每切一次后台就吃掉一个自动存档位，60 次覆盖整圈（审查项 4）。
     */
    /** EX677 C：把刚写的自动档槽 thumbnail 换成 PixelCopy 捕获帧（其它字段不动；槽空则跳过） */
    private fun patchAutoThumb(page: Int, idx: Int, rgb: ByteArray, why: String) {
        runCatching {
            val s = saveStore.readSlot(page, idx) ?: run { log("thumb patch(" + why + "): no slot"); return }
            if (s.empty) { log("thumb patch(" + why + "): slot empty → skip"); return }
            val gd = LinkedHashMap(s.gd)
            gd["thumbnail"] = rgb
            saveStore.putSlot(page, idx, gd)
            log("thumb patch(" + why + "): page=" + page + " idx=" + idx + " scene=" + s.sceneKey + " bytes=" + rgb.size)
        }.onFailure { log("thumb patch(" + why + ") fail: " + it) }
    }
    /** EX677 A/C：PC 场景自动存档（autoSaveMode&2）：新场景首行（firstScene && curPoint>startPoint）存一次；状态=新场景首行；
     *  缩略图=当前屏（PixelCopy，首行帧；PC 为 stage capture）→ 先写占位再 patch。0 行选项节点不在此存（选项/日程首显存）。 */
    private fun maybeSceneAutoSave(k: String, firstLi: Int) {
        if ((autoSaveModePc() and 2) == 0) return
        if (titleMode || sceneKey.isBlank()) return
        if (!k.endsWith("|*start")) return
        if (firstLi != 0) return
        val ls = lines
        if (ls.length() == 0) return
        val fli = firstLi.coerceIn(0, ls.length() - 1)
        val tx = runCatching { ls.getJSONObject(fli).optInt("tx", 0) }.getOrDefault(0)
        var cur = saveStore.pointAt(k, tx.coerceAtLeast(0)); if (cur <= 0) cur = 1
        if (sceneStartPc >= 0 && cur <= sceneStartPc) { log("scene autosave: skip (curPoint=" + cur + " <= startPoint=" + sceneStartPc + ")"); return }
        val firstText = runCatching { ls.getJSONObject(fli).optString("t", "") }.getOrDefault("")
        val sl = runCatching { autoSavePc(ByteArray(PcSave.THUMB_BYTES), true, pointOverride = cur, textOverride = firstText) }.getOrNull() ?: return
        log("scene autosave: write page=" + sl.first + " idx=" + sl.second + " scene=" + k + " point=" + cur + " li=" + fli + " (autoSaveMode=" + autoSaveModePc() + ")")
        captureSceneThumb(true) { rgb -> if (rgb != null) patchAutoThumb(sl.first, sl.second, rgb, "scene-auto") }
    }
    /** EX677 A/C：event 自动存（PC doText flag&8 && !curEvent && autoSaveMode&4）；每场景只触发一次（curEvent；场景切换清）。
     *  状态=当前行（默认 point/tx/text）；缩略图=当前屏（PC 为 screen capture）。 */
    private fun maybeEventAutoSave(o: JSONObject) {
        val fl = o.optInt("fl", 0)
        if ((fl and 8) == 0 || curEvent) return
        if ((autoSaveModePc() and 4) == 0) return
        curEvent = true
        val sl = runCatching { autoSavePc(ByteArray(PcSave.THUMB_BYTES), true) }.getOrNull() ?: return
        log("event autosave: fl=" + fl + " li=" + li + " scene=" + sceneKey + " → page=" + sl.first + " idx=" + sl.second + " (autoSaveMode=" + autoSaveModePc() + ")")
        captureSceneThumb(true) { rgb -> if (rgb != null) patchAutoThumb(sl.first, sl.second, rgb, "event") }
    }
    /** EX677 A/C：日程选项自动档（PC onFirstSelectShow：sel_sche_* sel 首显；autoSaveMode&1 + startPoint skip；缩略图=当前屏含日程 UI）。 */
    private val scheduleAutoSaveRun = Runnable {
        if (!waitingChoice || scheduleFallbackScene == null) return@Runnable
        val curPc = curPointPc()
        if (sceneStartPc >= 0 && curPc <= sceneStartPc) { log("schedule autosave: skip (curPoint=" + curPc + " <= startPoint=" + sceneStartPc + ")"); return@Runnable }
        if ((autoSaveModePc() and 1) == 0) { log("schedule autosave: skip (autoSaveMode=" + autoSaveModePc() + " 无 select 位)"); return@Runnable }
        log("schedule autosave: capture screen (schedule UI) & write (curPoint=" + curPc + ")")
        captureSceneThumb(true) { rgb ->
            if (rgb != null && waitingChoice && scheduleFallbackScene != null) {
                val sl = runCatching { autoSavePc(rgb) }.getOrNull()
                log("schedule autosave: write page=" + (sl?.first ?: -1) + " idx=" + (sl?.second ?: -1) + " scene=" + sceneKey + " point=" + curPointPc() + " thumb=schedule-ui")
            } else log("schedule autosave: cancel")
        }
    }
    /** EX676：onPause/onStop/回标题挂起写 —— 选项点不写（避免 point=1/text 空/旧缩略图覆盖最新选项自动档；PC 无挂起写） */
    private fun autoSavePaused() {
        // EX677 A：PC 无 onPause/onStop/回标题挂起自动写 → 去掉（旧 Android 额外）；只留日志
        log("PcSave pause skip: PC has no onPause/onStop auto-save (EX677 A)")
    }
    private fun autoSavePc(thumb: ByteArray? = lastThumbRgb, advance: Boolean = true,
                           pointOverride: Int? = null, textOverride: String? = null): Pair<Int, Int>? {
        // EX676（R39 B1/B2）：0 行选项节点（*dummyselect1/sel_sche_*）也必须能写自动档：point=1、text=""（PC 自动档样本口径）
        val selN = scene?.optJSONArray("sel")?.length() ?: 0
        val choiceNode = lines.length() == 0 && (waitingChoice || selN > 0)
        if (titleMode || sceneKey.isBlank() || (lines.length() == 0 && !choiceNode)) return null
        return runCatching {
            val sys = saveStore.readSystem()
            val t0 = sys?.get("title0") as? Map<*, *>
            var ap = (t0?.get("autopoint") as? Number)?.toInt() ?: 0
            if (ap !in 0 until 60) ap = 0
            // advance=true：写 autopoint 指向的下一槽并推进；advance=false：覆盖上一槽（最近写入的档），
            // 让 autopoint 的语义仍是"下一个待写槽"，latestAutoPageOffset() 用 (autopoint-1) 才能定位到挂起档。
            val slotNo = if (advance) ap else (ap - 1 + 60) % 60
            val no = PcSave.AUTO_START + slotNo
            val page = no / 6; val idx = no % 6
            val gd = makeGamedata(thumb, runCatching { saveStore.readSlot(page, idx)?.gd }.getOrNull(),
                pointOverride = pointOverride ?: if (choiceNode) 1 else null,
                textOverride = textOverride ?: if (choiceNode) "" else null)
            saveStore.putSlot(page, idx, gd)
            // EX441：自动存档**只写轮转槽 + autopoint**（PC `doAutoSave`，savesystem.nut:3219-3269）。
            // 以前这里顺手把 quickdata 也写了 ⇒ 自动存档会把用户的"快速存档"覆盖掉；
            // 现在 quickdata 只由 `quickSavePc()`（PC `cmdQuickSave`）写。
            writeSystemData(autopoint = if (advance) (ap + 1) % 60 else ap)
            // EX445：记下这一笔落在**面板的第几页**（面板一页 = 一个文件 savedata_10..19），
            // 打开"快速读档"时直接翻到这一页 —— 否则刚存的槽可能在 10 页里的某一页，用户看不到。
            lastQuickPageOffset = (no / 6) - 10
            log("PcSave auto -> " + saveStore.gameFile(no / 6).absolutePath + " idx=" + (no % 6) +
                " pageOffset=" + lastQuickPageOffset + " advance=" + advance + " scene=" + sceneKey)
            Pair(page, idx)
        }.onFailure { log("PcSave auto fail: " + it) }.getOrNull()
    }

    /**
     * EX441：PC 的 `cmdQuickSave`（envplayer.nut:7227-7233）—— **只写 title0.quickdata 一份快照**
     * （`doQuickSave`，savesystem.nut:3163-3200），**不占用**自动存档的 autopoint 轮转槽。
     * 以前这里复用 `autoSavePc()`：既写轮转槽又写 quickdata ⇒ 一次"快速保存"吃掉一个自动存档位，
     * "快速读档"也变成"自动存档列表"。现在按 PC 拆成两条路。
     * 确认框：PC 由 `CONFIRM_QSAVE` 开关控制，默认不弹（`--ei qsconfirm 1` 可开成 YESNO_QSAVE）。
     */
    private fun quickSavePc(confirmed: Boolean = false) {
        // EX677 B：选项点同样可存（point=1/text=""）
        val selN0 = scene?.optJSONArray("sel")?.length() ?: 0
        val choiceNode = lines.length() == 0 && (waitingChoice || selN0 > 0)
        if (titleMode || sceneKey.isBlank() || (lines.length() == 0 && !choiceNode)) {
            android.widget.Toast.makeText(this, "当前没有可保存的进度", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (!confirmed && (intent?.getIntExtra("qsconfirm", 0) ?: 0) == 1) {
            renderer.setDialogYesNo("YESNO_QSAVE", focusNo = true) { r ->
                if (r == 1) ui.post { quickSavePc(true) }
            }
            view.requestRender()
            return
        }
        captureSaveThumb { rgb ->
            runCatching {
                val gd = makeGamedata(rgb ?: lastThumbRgb, null,
                    pointOverride = if (choiceNode) 1 else null, textOverride = if (choiceNode) "" else null)
                writeSystemData(quick = gd)
                log("PcSave quick -> title0.quickdata scene=" + sceneKey +
                    " point=" + saveStore.pointAt(sceneKey, txNow().coerceAtLeast(0)))
                ui.post { android.widget.Toast.makeText(this, "已快速保存", android.widget.Toast.LENGTH_SHORT).show() }
            }.onFailure {
                log("PcSave quick fail: " + it)
                ui.post { android.widget.Toast.makeText(this, "快速保存失败", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    }

    /**
     * EX441：PC 的 `cmdQuickLoad`（envplayer.nut:7235-7251）—— 读 `title0.quickdata`，
     * 非空才 `confirm("YESNO_QLOAD","no")`，确认后直接进那条记录（`exitGame("restart", scene)`）。
     * 以前系统菜单的 QUICKLOAD 开的是"自动存档 10 页面板"，那属于 `doAutoLoad` 的语义，不是快速读档。
     * 保留面板入口：`--ei qlpanel 1` 时回到旧的 10 页面板（A/B 与调试用）。
     */
    private fun quickLoadPc() {
        if ((intent?.getIntExtra("qlpanel", 0) ?: 0) == 1) { openQuickLoadPanel(); return }
        val sys = runCatching { saveStore.readSystem() }.getOrNull()
        val t0 = sys?.get("title0") as? Map<*, *>
        val qd = t0?.get("quickdata") as? Map<*, *>
        val storage = qd?.get("storage")?.toString() ?: ""
        if (qd == null || storage.isEmpty()) {
            android.widget.Toast.makeText(this, "没有快速存档", android.widget.Toast.LENGTH_SHORT).show()
            log("PcSave quick load: quickdata 为空（先 QUICKSAVE 一次）")
            return
        }
        log("PcSave quick load: quickdata " + storage + " → YESNO_QLOAD")
        renderer.setDialogYesNo("YESNO_QLOAD", focusNo = true) { r ->
            if (r == 1) ui.post { loadQuickData() } else view.requestRender()
        }
        view.requestRender()
    }

    /**
     * EX445：PC 系统菜单的 **QUICK SAVE** = `cmdAutoSave`（`override.nut:391-411`）——
     * 先 `confirm("YESNO_QSAVE","no")`（默认「否」），确认后 `infodlg.show(DIALOG_SAVING)` 再 `execAutoSave()`。
     * `execAutoSave` 走 `doAutoSave(null, …)`：写 `title0.autopoint` 指向的**轮转槽**（savedata_10..19 那 60 格），
     * 所以它必然出现在"快速读档"面板里（面板读的就是这批槽）。
     * 以前的 `quickSavePc()` 写的是 `title0.quickdata`（`cmdQuickSave` 那条路，脚本里无人调用）⇒ 面板里看不到。
     */
    private fun cmdAutoSavePc() {
        // EX677 B：选项点 QUICKSAVE（PC cmdAutoSave 可达）→ 写自动槽 point=1/text=""（autoSavePc 内部 choiceNode 覆写）
        val selN0 = scene?.optJSONArray("sel")?.length() ?: 0
        val choiceNode = lines.length() == 0 && (waitingChoice || selN0 > 0)
        if (titleMode || sceneKey.isBlank() || (lines.length() == 0 && !choiceNode)) {
            android.widget.Toast.makeText(this, "当前没有可保存的进度", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        renderer.setDialogYesNo("YESNO_QSAVE", focusNo = true) { r ->
            if (r != 1) { AppLog.i("Plamemo", "sys QSAVE 取消"); return@setDialogYesNo }
            AppLog.i("Plamemo", "sys QSAVE 确认 → 先截缩略图，再 30f 淡黑 → DIALOG_SAVING → 20f 淡回")
            // EX543（用户：「给 quick save 的弹窗加上和 title 一样的效果」）：TITLE 那条是
            // 弹窗 → 确认 → 30 帧淡到黑 → 黑里切换 → 淡回。这里照同一套：
            //   ① 先在"菜单已经藏掉、对话窗强制画出"的那一帧截缩略图（否则在黑里截=全黑）；
            //   ② 30 帧淡到黑，黑里亮 DIALOG_SAVING 并写盘；
            //   ③ 写完收起提示框，20 帧淡回。
            captureSaveThumb { rgb ->
                ui.post {
                    qsaveDone = false
                    renderer.startFade(hold = { qsaveDone }, downFrames = 30f, upFrames = 20f,
                        why = "quicksave") {
                        ui.post {
                            renderer.setDialogKey("NOTIFY_normal", "DIALOG_SAVING", renderer.dataName(false))
                            pacerKick()
                            view.requestRender()
                            runCatching { autoSavePc(rgb) }
                                .onFailure { AppLog.i("Plamemo", "sys QSAVE fail: " + it) }
                            ui.postDelayed({
                                renderer.cancelDialog()
                                qsaveDone = true
                                view.requestRender()
                                android.widget.Toast.makeText(this, "已快速保存", android.widget.Toast.LENGTH_SHORT).show()
                            }, 420L)
                        }
                    }
                    pacerKick()
                    view.requestRender()
                }
            }
        }
        pacerKick()
        view.requestRender()
    }

    /** 截当前 GL 画面 → 320×180 PNG 存到 filesDir/<名字>.png（存档缩略图 / 标题背景） */
    private val thumbPool = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "thumb-writer").apply { isDaemon = true }
    }

    private fun captureThumb(name: String) {
        renderer.captureFrame { bmp ->
            // GL 线程只负责 readPixels 拿到的这张 Bitmap；裁剪 + 缩放 + PNG 压缩都丢后台，
            // 否则每 20 行一次几十毫秒的硬卡（原来就是这么卡的）。
            thumbPool.execute {
                try {
                    val w = bmp.width; val h = bmp.height
                    val side = (h * 16f / 9f).toInt().coerceAtMost(w)
                    val x = (w - side) / 2
                    val crop = android.graphics.Bitmap.createBitmap(bmp, x, 0, side, h)
                    val scaled = android.graphics.Bitmap.createScaledBitmap(crop, 320, 180, true)
                    java.io.FileOutputStream(java.io.File(filesDir, name + ".png")).use {
                        scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it)
                    }
                    // 同一帧顺手留一份 PC 存档要的 178x100 RGB24（自动存档直接用它，不再抓帧）
                    lastThumbRgb = runCatching { saveStore.rgbOf(bmp) }.getOrNull()
                    log("thumb " + name + " " + scaled.width + "x" + scaled.height)
                } catch (e: Throwable) { log("thumb fail: " + e) }
            }
        }
        view.requestRender()          // RENDERMODE_WHEN_DIRTY：不请求就不会出帧，回调也就不会来
    }

    /** 设置：文字速度 + 三条总线音量。点一行就在候选值里循环，改完立刻生效并存盘。 */
    private fun showSettings() {
        val sp = getSharedPreferences("settings", 0)
        val speeds = longArrayOf(40L, 20L, 12L)
        val speedNames = arrayOf("慢", "标准", "快")
        val vols = floatArrayOf(0f, 0.25f, 0.5f, 0.6f, 0.75f, 1f)
        val rows = ArrayList<String>()
        fun speedIdx(): Int { val i = speeds.indexOf(setMsPerChar); return if (i >= 0) i else 1 }
        fun volIdx(v: Float): Int { var best = 0; var d = 9f; for (i in vols.indices) { val x = Math.abs(vols[i] - v); if (x < d) { d = x; best = i } }; return best }
        fun refresh() {
            rows.clear()
            rows.add("文字速度　" + speedNames[speedIdx()])
            rows.add("BGM 音量　" + Math.round(setVolBgm * 100) + "%")
            rows.add("音效 音量　" + Math.round(setVolSe * 100) + "%")
            rows.add("语音 音量　" + Math.round(setVolVoice * 100) + "%")
        }
        refresh()
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("设置")
            .setItems(rows.toTypedArray()) { _, which ->
                when (which) {
                    0 -> { val i = (speedIdx() + 1) % speeds.size; setMsPerChar = speeds[i] }
                    // F2-4：音量只在 debug 构建可改（debugBuild = FLAG_DEBUGGABLE）。release 里
                    // 这个调试对话框不再覆盖 CONFIG 音量 —— 权威值来自 save data 的 cfg。
                    1 -> if (debugBuild) setVolBgm = vols[(volIdx(setVolBgm) + 1) % vols.size]
                    2 -> if (debugBuild) setVolSe = vols[(volIdx(setVolSe) + 1) % vols.size]
                    3 -> if (debugBuild) setVolVoice = vols[(volIdx(setVolVoice) + 1) % vols.size]
                }
                sp.edit().putLong("msPerChar", setMsPerChar)
                    .putFloat("volBgm", setVolBgm).putFloat("volSe", setVolSe).putFloat("volVoice", setVolVoice).apply()
                renderer.setMsPerChar(setMsPerChar)
                AudioPlayer.setVolumes(setVolBgm, setVolSe, setVolVoice)
                log("settings: msPerChar=" + setMsPerChar + " bgm=" + setVolBgm + " se=" + setVolSe + " voice=" + setVolVoice)
                showSettings()      // 重开一次，列表里就能看到新值
            }
            .setNegativeButton("关闭", null).create()
        dlg.show()
    }

    /** EX337：把当前页 6 个槽的"标题 + 日期时间"灌给渲染器（面板上要画出来） */
    private fun pushSaveLoadTexts(page: Int) {
        val slots = runCatching { saveStore.readPage(page) }.getOrNull()
        // EX339（用户："空存档显示 empty"）：原版空槽文案就是英文 `empty`（systemtext 里没有这个键，
        // 是引擎/面板自带的占位串），照抄。
        val nodata = "empty"
        val out = ArrayList<Pair<String, String>>(6)
        for (i in 0 until 6) {
            val s = slots?.getOrNull(i)
            if (s == null || s.empty) {
                out.add(nodata to "")
            } else {
                // EX339（用户更正："月/日/年"）：源码 `savesystem.nut fileInfoFormat` 就是
                // `format("%02d/%02d/%04d", info.mon, info.mday, info.year)` ⇒ **月/日/年**，后面再跟时间。
                val date = if (s.millis() > 0) String.format(java.util.Locale.US, "%02d/%02d/%04d %02d:%02d",
                    s.mon, s.mday, s.year, s.hour, s.min) else ""
                val title = if (s.title.isNotEmpty()) s.title else s.sceneKey
                out.add(title to date)
            }
        }
        if (slFakeTitle != null) {
            for (i in out.indices) out[i] = slFakeTitle!! to out[i].second
            log("save panel: slfake title = " + slFakeTitle)
        }
        renderer.setSaveLoadTexts(out)
        log("load panel texts: page=" + page + " -> " + out.joinToString(" | ") { it.first + "/" + it.second })
    }

    /**
     * CONTINUE → LOAD：直接开 PC 的 `motion/pm_saveload.psb` 的 **LOAD** 面板。
     * 6 格 = `save/0001/savedata_00.bin` 的 slot 0..5；缩略图由 [refreshSlotThumbs] 贴进数据矩形。
     * 这一步是**读档专用**（不显示"保存到此处"），保存仍走原工具条/存档页。
     */
    /**
     * EX446（用户："save/load/quick save/quick load 在系统菜单打开时背景为系统菜单，无需黑屏"）：
     * 从系统菜单进来的面板**不做黑幕**（不 startFade），并把渲染器切到"面板叠在 ADV 之上"的模式
     * （@@panelOverAdv@@）—— 这样底下是游戏画面 + 系统菜单，面板只是盖上去。
     */
    private fun panelFromMenu(): Boolean = !titleMode

    private fun openLoadPanel(page: Int = -1) {
        // EX676：title LOAD / 系统菜单 LOAD 传 -1 → PC 口径 page = lastSave/6；显式 page（调试/内部）照旧
        val pg = if (page < 0) lastSavePage() else page
        loadPage = pg.coerceIn(0, 9)
        // EX343（用户："进入是直接黑屏，没有渐变"）：`setTitle(null)` / `clearScreen()` 必须在**到黑那一帧**
        // 才做（放进 then 里）；放在 startFade 前面就等于"先瞬间清屏变黑、再淡黑" ⇒ 看不到渐变。
        loadPanelClosing = false
        // EX344（用户："退出到主菜单不用重新画，保证退出时是进入时的画面"）：
        // **不清标题** —— LOAD 面板本来就画在标题之上（drawScreen 会先垫一层 title），
        // 这样淡入时标题在变暗、退出时同一帧标题原样回来，不用重放菜单动画。
        val overMenu = panelFromMenu()
        if (overMenu) {
            // EX446：面板直接叠在系统菜单上，不做黑幕
            renderer.panelOverAdv = true
            slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("LOAD")
            renderer.setScreenParam(loadPage)
            pushSaveLoadTexts(loadPage)
            refreshSlotThumbs(loadPage)
        } else {
            renderer.panelOverAdv = false
            renderer.startFade(hold = { renderer.contentReady() }, why = "load") {
                slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("LOAD")
                renderer.setScreenParam(loadPage)
                pushSaveLoadTexts(loadPage)
                refreshSlotThumbs(loadPage)
            }
        }
        pacerKick()
        view.requestRender()
        // EX398（用户要确认的东西）：面板是**叠在标题上**的 —— 这里把当时保留的标题态打出来。
        // 从 CONTINUE 进来 = "menu"（黑幕下面是菜单）；只有调试口 `--ei loadpanel` 从卡片直接开时才是 "card"。
        log("load panel: pm_saveload/LOAD page=" + (loadPage + 1) + "/10 bgTitle=" + renderer.titleStateName())
    }

    /** CONTINUE → QUICK LOAD：PC pm_saveload 的 QUICKLOAD 六个格（save/0001/savedata_10..19） */
    /** EX445：上次"快速保存"落在 QUICKLOAD 面板的第几页（0..9）；-1 = 还没存过 */
    private var lastQuickPageOffset = 0
    /** EX542：读/存面板"打开那一刻"的 uptime —— 打开它的那一下点击（DOWN 早于此）不算滑动翻页 */
    private var slOpenAt = 0L
    /** EX543：QUICK SAVE 的淡黑段等它写完再放行（GL 线程每帧读） */
    @Volatile private var qsaveDone = false
    /** EX452：回想面板里手指按下的舞台 y（拖动翻页用） */
    private var backlogTouchY = 0f
    /** EX493：这一下手势里手指离按下的位置走了多远（>6 舞台 px = 拖动，松手不当点击） */
    private var backlogY0 = 0f
    private var backlogDragged = false
    /** EX493：这一下手势按在回想面板的滑条上（拖动滑条 = 改视角位置） */
    private var backlogSliderDrag = false
    // EX504（用户："长按设为快进，快进具体模式由设置的已读或强制决定"）：
    // 长按 420ms 进入 skip；松手退出。**是否跳过未读**由既有的 `skipAll = cfg.skipMode!=0` 决定，
    // 这里只负责"长按 = 开快进"这一件事。
    private var skipHeld = false
    /** EX518：已选过的选项键（`s|g`）—— PC 用 `getSelectReaded` 判断，已读的选项文字画成橙色 `0xFFFFC788` */
    private val choiceReadSet: MutableSet<String> by lazy {
        getSharedPreferences("save", 0).getStringSet("readchoice", emptySet())!!.toMutableSet()
    }
    private val longPressSkip = Runnable {
        if (renderer.skinshipOpen() || renderer.backlogOpen() || renderer.choicesOpen() ||
            renderer.sysMenuOpen() || renderer.titlePanelOpen() || renderer.saveLoadOpen()) return@Runnable
        if (renderer.titleStateName() != null) return@Runnable
        skipMode = true
        skipCount = 0
        skipHeld = true
        // EX509（用户：「长按没反应，松手后只会进入下一句」）：只置 skipMode 不会推进 —— 推进靠
        // autoRunnable 这条链，必须 scheduleAuto() 才上膛。以前漏了这一句，所以长按期间什么都不发生。
        scheduleAuto()
        pacerKick()
        view.requestRender()
        log("longpress → skip on（skipAll=" + skipAll + "）")
    }
    /** EX495：最近一次拖动事件的时间（算速度做惯性） */
    private var backlogMoveMs = 0L
    private var backlogVel = 0f
    /** EX460：hz 参数指定的目标刷新率（0 = 自动取设备最高档） */
    private var hzOverride = 0

    /** EX383：调试入口用 —— 直接开 QUICKLOAD 的某一页（page 0..9） */
    private fun openQuickLoadPanelAt(page: Int) {
        openQuickLoadPanel()
        ui.postDelayed({ applyLoadPage(10 + page) }, 400L)
    }

    /** 从 save/0000 的 autopoint（指向下一个槽）反推最近写入的自动存档页；冷启动也能定位最新档。 */
    private fun latestAutoPageOffset(): Int? {
        val sys = runCatching { saveStore.readSystem() }.getOrNull() ?: return null
        val t0 = sys["title0"] as? Map<*, *>
        val apNext = (t0?.get("autopoint") as? Number)?.toInt() ?: 0
        if (apNext !in 0 until 60) return null
        if (apNext == 0) {
            // EX676（PC override.nut 7905-7924）：autopoint==0 → 先探最后自动槽(autoDataCount-1=59)可读则定位到槽 59，否则槽 0
            val s59 = runCatching { saveStore.readSlot(19, 5) }.getOrNull()
            return if (s59 != null && !s59.empty) 9 else 0
        }
        val lastNo = PcSave.AUTO_START + ((apNext - 1 + 60) % 60)
        return ((lastNo / 6) - 10).coerceIn(0, 9)
    }

    /** EX676（PC MyPageSaveLoadModeFunction/fileStart 7581-7620 + getLastSave 1123-1131）：手动 SAVE/LOAD 打开页 = lastSave 所在页。
     *  title0.lastSave 是 1 基文件值（setLastSave = no+1；0=无）；getLastSave()=lastSave-1（0 基槽号 0..59）→ page=(last-1)/6。 */
    private fun lastSavePage(): Int {
        val sys = runCatching { saveStore.readSystem() }.getOrNull() ?: return 0
        val t0 = sys["title0"] as? Map<*, *> ?: return 0
        val last = (t0["lastSave"] as? Number)?.toInt() ?: 0
        return if (last <= 0) 0 else ((last - 1) / PcSave.PAGE_SIZE).coerceIn(0, 9)
    }

    private fun openQuickLoadPanel() {
        // 优先按 save/0000 的 autopoint 定位最近写入页（冷启动时 lastQuickPageOffset 还是 0）；
        // 无系统档才退回上次快速保存记录的偏移。
        val off = (latestAutoPageOffset() ?: lastQuickPageOffset).coerceIn(0, 9)
        loadPage = 10 + off
        loadPanelClosing = false
        val overMenu = panelFromMenu()
        if (overMenu) {
            renderer.panelOverAdv = true
            slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("QUICKLOAD")
            renderer.setScreenParam(off)
            pushSaveLoadTexts(10 + off)
            refreshSlotThumbs(10 + off)
        } else {
            renderer.panelOverAdv = false
            renderer.startFade(hold = { renderer.contentReady() }, why = "quickload") {
                slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("QUICKLOAD")
                renderer.setScreenParam(off)
                pushSaveLoadTexts(10 + off)
                refreshSlotThumbs(10 + off)
            }
        }
        pacerKick()
        view.requestRender()
        log("load panel: pm_saveload/QUICKLOAD page=1/10（savedata_10..19）")
    }

    /**
     * **EX363：游戏内 SAVE 面板**（PC `pm_saveload` 的 SAVE 对象，10 页 × 6 格 = 60 手动槽）。
     * 与 LOAD 共用：淡黑进场、槽位标题/日期、缩略图、L/R + 横滑翻页、点黑区退出（渲染器里的 `saveLoadPhase`）。
     * 区别只在点格子的行为：非空槽先弹 `YESNO_SAVE_OVER`（默认「いいえ」，PC `confirm(..., "no")`）。
     */
    /**
     * 面板缩略图用的"游戏画面"快照。**必须在开面板之前抓**：面板一开，GL 读回的是面板/黑幕，
     * 存进去就会把存档面板自己当缩略图（EX363 实测：面板里截图得到全 0 的帧）。
     */
    @Volatile private var panelThumbRgb: ByteArray? = null

    private fun openSavePanel(page: Int = -1) {
        // EX676：系统菜单/游戏内存档传 -1 → PC 口径 page = lastSave/6；显式 page（--ei savepage 等）照旧
        val pg = if (page < 0) lastSavePage() else page
        loadPage = pg.coerceIn(0, 9)
        loadPanelClosing = false
        panelThumbRgb = null
        // 先抓一帧当前画面（≈1 帧），180 ms 后再进黑幕/面板；抓不到就退回上一次的 lastThumbRgb
        captureSaveThumb { rgb -> panelThumbRgb = rgb ?: lastThumbRgb }
        ui.postDelayed({ openSavePanelNow(loadPage) }, 180L)
    }

    private fun openSavePanelNow(page: Int) {
        loadPage = page.coerceIn(0, 9)
        loadPanelClosing = false
        if (panelFromMenu()) {
            // EX446：系统菜单打开的 SAVE 也不黑屏，面板叠在菜单上
            renderer.panelOverAdv = true
            // EX456（用户："save 面板覆盖时 6 个存档格会闪一下"）：**先**把 6 格的文字与缩略图灌好，
            // 下一帧再让面板可见 —— 以前是先开面板、后灌数据，面板第一两帧是空槽/旧图，看着就是"闪"。
            pushSaveLoadTexts(loadPage)
            refreshSlotThumbs(loadPage)
            ui.postDelayed({
                slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("SAVE")
                renderer.setScreenParam(loadPage)
                view.requestRender()
            }, 32L)
        } else {
            renderer.panelOverAdv = false
            renderer.startFade(hold = { renderer.contentReady() }, why = "save") {
                slOpenAt = android.os.SystemClock.uptimeMillis(); renderer.openSaveLoad("SAVE")
                renderer.setScreenParam(loadPage)
                pushSaveLoadTexts(loadPage)
                refreshSlotThumbs(loadPage)
            }
        }
        pacerKick()
        view.requestRender()
        log("save panel: pm_saveload/SAVE page=" + (loadPage + 1) + "/10 bgTitle=" + renderer.titleStateName() +
            " overAdv=" + renderer.panelOverAdv + " titleMode=" + titleMode)
    }

    /**
     * EX383：点 LOAD/QUICKLOAD 面板的某一格 —— PC 是**先选中该格、再弹确认框**
     * （`savesystem.nut:1446-1449` 的 `askLoad()` → `confirm(getGameDataText("YESNO_LOAD"), "no")`，
     * 默认光标在「いいえ」）。空槽不弹窗、也不进游戏。
     */
    private fun onLoadSlotTap(page: Int, slot: Int) {
        val abs = page * PcSave.PAGE_SIZE + slot + 1
        val rec = runCatching { saveStore.readSlot(page, slot) }.getOrNull()
        val hasData = rec != null && !rec.empty
        // EX384：点击反馈 —— press 闪一下，再落到"选中(1)"（有存档）/ 灭（空槽）
        flashSlot(slot, hasData)
        if (!hasData) {
            log("load panel: 槽 " + abs + " 空 → 只闪一下，不弹窗")
            return
        }
        log("load panel: 槽 " + abs + " → 选中 + YESNO_LOAD")
        renderer.setDialogYesNo("YESNO_LOAD", focusNo = true) { r ->
            if (r == 1) {
                log("load panel: 槽 " + abs + " 确认读取")
                renderer.clearSaveSlotSelect()
                // EX456（用户："当 load 存档时，应该先黑屏，然后逐渐显示 ADV 主线"）：
                // 走和 EXTRA/标题同一条"淡到黑 → 黑里切场景 → 内容就绪再淡出"的转场。
                renderer.startFade(hold = { renderer.contentReady() }, downFrames = 24f, why = "load") {
                    renderer.clearScreen()
                    loadSlotPage(page, slot)
                }
            } else {
                log("load panel: 槽 " + abs + " 取消读取（留在面板）")
                view.requestRender()
            }
        }
        view.requestRender()
    }

    /** 点 SAVE 面板的某一格：[page] 0..9、[slot] 0..5（槽号 = page*6+slot+1，1..60） */
    private fun onSaveSlotTap(page: Int, slot: Int) {
        val abs = page * PcSave.PAGE_SIZE + slot + 1
        val existing = runCatching { saveStore.readSlot(page, slot) }.getOrNull()
        flashSlot(slot, existing != null && !existing.empty)
        if (existing != null && !existing.empty) {
            // PC `confirm("YESNO_SAVE_OVER", "no")`：默认光标在「いいえ」
            log("save panel: 槽 " + abs + " 非空 → YESNO_SAVE_OVER")
            renderer.setDialogYesNo("YESNO_SAVE_OVER", focusNo = true) { r ->
                if (r == 1) doSaveAt(page, slot, abs) else log("save panel: 覆盖取消（槽 " + abs + "）")
            }
            view.requestRender()
        } else {
            doSaveAt(page, slot, abs)
        }
    }

    /**
     * 真正写一条存档：截图 → `putSlot` → 写 systemdata（`lastSave` = 槽号）→ 刷新面板 → `DIALOG_SAVE_DONE` → 收起面板。
     * [oldBase] 让 [makeGamedata] 以旧记录为底（EX362：不丢 `sceneCur`/`sceneArg`/`history`）。
     */
    private fun doSaveAt(page: Int, slot: Int, absSlot: Int) {
        // EX677 B：选项点（0 行选项节点）也可手动存（PC 可达：开菜单后 select 隐藏=纯舞台）：point=1、text=""
        val selN0 = scene?.optJSONArray("sel")?.length() ?: 0
        val choiceNode = lines.length() == 0 && (waitingChoice || selN0 > 0)
        if (sceneKey.isBlank() || (lines.length() == 0 && !choiceNode)) {
            android.widget.Toast.makeText(this, "当前没有可保存的进度", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val oldBase = runCatching { saveStore.readSlot(page, slot)?.gd }.getOrNull()
        // PC 写盘时就是这条提示（`savesystem.nut` 的 DIALOG_SAVING / override.nut:401）
        renderer.setDialogKey("NOTIFY_normal", "DIALOG_SAVING")
        view.requestRender()
        // 缩略图用**开面板前**抓的那一帧（面板内截图会拍到面板本身/全 0）
        val thumb = panelThumbRgb ?: lastThumbRgb
        fun finish(rgb: ByteArray?) {
            if (!done.compareAndSet(false, true)) return
            runCatching {
                saveStore.putSlot(page, slot, makeGamedata(rgb, oldBase,
                    pointOverride = if (choiceNode) 1 else null, textOverride = if (choiceNode) "" else null))
                writeSystemData(lastSave = absSlot)
                log("save panel: 写入槽 " + absSlot + " page=" + page + " idx=" + slot +
                        " scene=" + sceneKey + " point=" + (if (choiceNode) 1 else saveStore.pointAt(sceneKey, txNow().coerceAtLeast(0))) +
                        (if (choiceNode) " choiceNode(text='')" else ""))
                refreshSlotThumbs(page)
                pushSaveLoadTexts(page)
                renderer.setDialogKey("NOTIFY_normal", "DIALOG_SAVE_DONE")
                view.requestRender()
                // 提示 ~1.2 s → 收弹窗 → 收起面板（hide 16f + 32 帧淡回，退出与 LOAD 同一条路）
                ui.postDelayed({
                    renderer.clearDialog()
                    // 等弹窗自己的 hide（29 帧 ≈ 483 ms）播完再收面板，否则提示会压在回游戏的画面上
                    ui.postDelayed({
                        if (renderer.saveLoadClose()) view.requestRender()
                    }, 520L)
                }, 1200L)
            }.onFailure {
                log("save panel: 写入失败 " + it)
                // EX395：这里是**游戏内存档**写失败，措辞跟系统数据那条区分开
                renderer.setDialogText("NOTIFY_normal", "存档数据保存失败")
                view.requestRender()
            }
        }
        // 先让"保存中"提示出 1~2 帧，再真正写盘（写盘本身 <5 ms）
        ui.postDelayed({ finish(thumb) }, 220L)
    }

    private fun applyLoadPage(pageAbs: Int) {
        val quick = loadPage >= 10
        // EX341（用户："在第 1 页按 L / 左滑需要可以到第 10 页"）：**要环绕**，这就是原版
        // `filePageDown/Up(loop=true)` 的行为（pm_saveload 的 motioninfo[19]/[20]）。10 页一环。
        val n = 10
        val base = if (quick) 10 else 0
        val before = loadPage
        loadPage = base + (((pageAbs - base) % n) + n) % n
        // EX377（B2 / 用户："B2 做"）：翻页音效 —— 数据里 `pm_saveload` 的 motioninfo[19]/[20]
        // 带 `seid:"cursor"`（左/右翻页），走同一条 sysse。页号没变（10 页环绕回原页）就不响。
        if (loadPage != before) extraSe("cursor", "save/load 翻页 → page=" + (if (quick) loadPage - 9 else loadPage + 1))
        renderer.setScreenParam(if (quick) loadPage - 10 else loadPage)
        refreshSlotThumbs(loadPage)
        pushSaveLoadTexts(loadPage)
        view.requestRender()
        log("load panel: page=" + (if (quick) loadPage - 9 else loadPage + 1) + "/10")
        // EX364（巡检 P2-4）：SAVE 面板翻页以前只有画面、日志里查不到（回归只能靠截图）。
        if (!quick) {
            val mode = renderer.saveLoadMode()
            if (mode == "SAVE") log("save panel: page=" + (loadPage + 1) + "/10")
        }
    }

    /**
     * アイラの部屋（skinship）：PC `openCosSkinUI`（override.nut:6874-6890）——
     * stopBGM + `MotionPanelLayer` + `motion/pm_skinship.psb` 的 `skinship_mode`。
     * 本移植先接面板本体与退出；触摸/好感度交互后续补。
     */
    /**
     * pm_skinship 的 cursor/uniform_name 里那 15 个标签（按参数 costume 0..14 顺序；
     * 数据里的 label 是 "a冬制服" … "oテニスウェア"，前缀字母只是序号，名字去掉它）。
     * 仅用于日志/校验 —— 画面上的名字由数据自己画。
     */
    private val UNIFORM_NAMES = listOf(
        "冬制服", "夏制服", "リボンブラウスセット", "カーディガンセット", "tシャツセット",
        "ワンピース", "浴衣", "水着", "ナース服", "トレーニングウェア",
        "yシャツ", "着ぐるみ", "ウェイトレス", "チャイナドレス", "テニスウェア",
    )

    /** 面板 15 格的套装代码顺序（PC `cosSufList` 原序：… am, ao, an —— 最后两格是 ao 在前）。 */
    private val SUIT_ORDER = listOf(
        "aa", "ab", "ac", "ad", "ae", "af", "ag", "ah",
        "ai", "aj", "ak", "al", "am", "ao", "an"
    )

    /** 当前 APK 里真正打包了 body/head/diff 的套装（aa 的资产名没有前缀）。 */
    private val PACKAGED_SUITS = setOf(
        "aa", "ab", "ac", "ad", "ae", "af", "ag", "ah",
        "ai", "aj", "ak", "al", "am", "an", "ao"
    )

    /** sysflag0 里按位存的"已见位"（album/movie/diary 各 3 个 int32 = 96 位）；日志对拍用 */
    private fun hexBits(name: String): String {
        val sb = StringBuilder()
        for (i in 0..2) {
            val v = (Flow.sys["sys_" + name + "_%02d".format(i)] ?: 0.0).toInt()
            if (v != 0) {
                if (sb.isNotEmpty()) sb.append(',')
                sb.append(i).append(":0x").append(Integer.toHexString(v))
            }
        }
        return if (sb.isEmpty()) "0" else sb.toString()
    }

    /**
     * 好感度当前值（PC 的 `isla`）。EX277：PC `getSysFlags()`（override.nut:11453-11526）在
     * **从标题进房**（`fromAdv=false`）时读 `getSystemFlag("isla")`，只有从 ADV 进房才读槽位 flag。
     * 我们的落点：sysflag0.isla → `Flow.sys["sys_isla"]`；槽位 flags → `Flow.game["isla"]`。
     * 以前只读后者 ⇒ 标题进房永远拿不到存档里的好感度（档位/解锁对不上）。
     */
    // EX668 ①（R30 来源对齐；PC getSysFlags 11486-11500）：fromAdv → 槽位 getFlag("isla")（Flow.game）；
    // !fromAdv（标题/菜单进房）→ 只读系统位 getSystemFlag("isla")（Flow.sys["sys_isla"]，缺省 0，**不回退槽位**）。
    private fun skinLikabilityNow(fromAdv: Boolean = false): Int =
        if (fromAdv) Flow.num("isla").toInt() else (Flow.sys["sys_isla"]?.toInt() ?: 0)

    /** 存档里到底有没有 isla（EX668：fromAdv 看槽位 game；!fromAdv 看系统位 sys） */
    private fun hasSkinLikability(fromAdv: Boolean = false): Boolean =
        if (fromAdv) Flow.game.containsKey("isla") else Flow.sys.containsKey("sys_isla")

    private fun openSkinship(fromAdv: Boolean = false) {
        // EX273：已经在房间里就别再来一次。实测（2026-11-12 22:35:14）连点两下 ISLA 会在 232ms 内
        // 触发两次 openSkinship：skinSessionGen/skinEnterGen 双递增、两套在途回调互相作废，
        // 之后画面上出现过"UI 缺块"（裁剪窗被算坏）。重复入口直接忽略。
        if (inSkinship) { log("skinship: 已在房间，忽略重复 openSkinship"); return }
        talkWebLogN = 0
        tagWebLogN = 0
        // 每次进房先尝试官方 WebView；--ei webfallback 1 可强制 native 后备（但 native 素材 eluna/ 当前包内没有时仍走 WebView）
        webRetryDone = false
        USE_WEBGL_CHARACTER = if (intent?.getIntExtra("webfallback", 0) == 1) {
            if (hasNativeSkinAssets()) false else { log("skinship: --ei webfallback 但 assets/eluna 缺失，改用 WebView"); true }
        } else true
        // task-48 ③：--ei fromadv 1 调试时 inSkinshipFromAdv 也要 true（A2 点脸/摸头保护、A5 日志一致）
        // EX668 ① 调试：--ei setisla N 在进房前注入槽位 isla（验证 fromAdv 槽位来源 / 不一致用例；仅调试）
        intent?.getIntExtra("setisla", -1)?.let { n -> if (n >= 0) { Flow.game["isla"] = n.toDouble(); log("debug: setisla " + n + " → Flow.game[isla]=" + n + " (EX668 ① 验收用)") } }
        inSkinshipFromAdv = fromAdv || (intent?.getIntExtra("fromadv", 0) == 1)
        // 房间内被挂起/杀进程：SP 里写 sel_skin_XX.ks，冷启动"继续上次"由 loadScene 重进房间
        skinRoomResumeKey = "sel_skin_%02d.ks".format(ScheduleStore.currentDay() - 1)
        AudioPlayer.stopBgm(500)
        skinCamEaseGen++          // 作废上一轮换装缩放复位缓动
        skinCamScale = 1f
        skinBgScale = 1f
        skinCamDyModel = 0f
        skinCamLastFocusY = -1f
        // 清掉上一轮的触摸/反应状态（PC 进房是新建 SkinshipFunction）
        skinReacting = false
        skinReactEnd?.let { ui.removeCallbacks(it) }
        skinReactEnd = null
        skinTouchZone = null
        skinHoldGen++
        renderer.resetSkinshipCamera()

        pool.execute { decodeAndPlayBgm("pm_bgm027") { inSkinship } }
        // 2026-11-11（EX239）：按 PC 录屏的节奏做两段 —— 标题先淡出到黑（14 帧），
        // 黑着等页面 ready，再用 7 帧淡入房间（PC 实测 f28→f41 淡出、f42..f44 黑、f45→f51 淡入）。
        renderer.startSkinExitVeil()
        // ⚠️ 不要"淡到一半就撤标题"：那会让 240ms 后画面从半黑直接跳到全黑（用户："后半段突然黑"）。
        // 标题一直留着，由 enterRoomNow 在切房间时统一撤（那时黑幕已经全黑，撤了也看不见）。
        renderer.setSkinshipCostume(false)
        // PC 进房间会播面板的 skinship_mode/show（21 帧：日历/好感度从 -568 滑到 -392、R 按钮 t=13 淡入）
        skinSessionGen++   // 新会话：旧会话的在途回调全部作废
        // 2026-11-09：进房统一复位「一次性状态」（计时器/索引/命中缓存/手势基准）。
        // 起因：skinCloseDecideT0 没清零 ⇒ 二次进房退出环不显示（EX204）。
        renderer.resetSkinshipTransientState()
        // EX670：房间入口焦点回 1（当前套 aa）；面板内关闭/重开保留上次焦点
        skinSelUniform = 1
        skinNameShowRunnable?.let { ui.removeCallbacks(it) }
        skinNameShowRunnable = null
        pendingCostume = null
        skinDownOnUi = false
        skinDownOnClose = false
        skinDragging = false
        skinDragRebase = true
        pinchLatch = false
        pinchLatchLogged = false
        pinchEndedAt = 0L
        skinTouchInvalid = false
        skinTouchZone = null
        skinTouchDownX = 0f; skinTouchDownY = 0f
        skinTouchOutAt = 0L; skinTouchOutMs = 0L
        skinHoldGen++
        closeHolding = false
        closeHoldRunnable?.let { ui.removeCallbacks(it) }
        closeHoldRunnable = null
        skinReacting = false
        skinReactEnd?.let { ui.removeCallbacks(it) }
        skinReactEnd = null
        suitBusyPoll?.let { ui.removeCallbacks(it) }
        suitBusyPoll = null
        renderer.kickSkinshipEnter()
        // PC loadEmtBgData：!fromAdv && 7<=hour<19 → 正午背景；WebGL 路线下背景是 GL 画的 motion 对象
        val bgHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        renderer.setSkinshipBgNoon(bgHour in 7..18)
        log("skinship: bg noon=" + (bgHour in 7..18) + " (hour=" + bgHour + ")")
        // 好感度档位（PC override.nut:11488-11526）：isla >= 21 → 良い、>= 8 → 普通、否则 悪い。
        // 左上角那条 好感度調節 就是按这个档位画底条长度 + 换脸。
        // EX277：**从标题进房（fromAdv=false）时 PC 读的是系统位** `getSystemFlag("isla")`
        //（override.nut:11490，在 getSysFlags() 的 !fromAdv 分支里），只有从 ADV 进房才用槽位 flag
        //（:11499）。以前我们只读 `Flow.game["isla"]`（槽位），标题进房永远拿不到存档里的好感度 ⇒
        // 档位/解锁对不上（有存档也恒为"无存档 → 全解锁"）。现在优先系统位，再退回槽位。
        // task-46 A3/A5 调试：--ei fromadv 1 强制 fromAdv（模拟 ADV/日程进房；无 ADV 流程时用于 emulator 验 fromAdv UI/日志）
        val advMode = inSkinshipFromAdv
        // EX668 ①（PC 11486-11500 + 用户要求选 B）：fromAdv → 槽位 isla；!fromAdv → 系统位 isla（不回退）
        val like = skinLikabilityNow(advMode)
        // --ei like N：调试入口，直接指定上限档位（0/1/2），用来验三条底条 + 三张脸
        val forced = intent?.getIntExtra("like", -1) ?: -1
        // 没有 isla（按入口来源判断）→ 无存档兜底 tier 0
        val hasSave = hasSkinLikability(advMode)
        // EX668 ①-B（用户 2026-12-29 22:01：“从菜单进入档位不是默认为0，要修改”）：!fromAdv（标题/菜单进房）→ **上限也 0**
        // （tier=0；只有 C 一张脸；当前 0/C）；fromAdv（ADV→房）保持存档档位（槽位/game isla）。PC 标题进房其实上限=sys isla（=2 白脸）→ 这里按用户要求改移动端口径。
        val sysIslaForLog = Flow.sys["sys_isla"]?.toInt() ?: 0
        val slotIslaForLog = Flow.num("isla").toInt()
        val tier = when {
            forced in 0..2 -> forced
            !advMode -> 0
            !hasSave -> 0
            like >= 21 -> 2
            like >= 8 -> 1
            else -> 0
        }
        // EX-PC-align（temp/pc-align；PC override 11515-11532）：fromAdv 进房时 tempLikability=存档档位（koukando=上限 tier，姿态档=tier）；
        // !fromAdv（标题进）→ 0（flat 原本已 0）。--ei like 0..2 强制初档（测试 A/B）仍尊重；--ei flattier 覆盖在 StageRenderer 内优先。
        val flatPoseTier = when {
            forced in 0..2 -> forced
            advMode -> tier
            else -> 0
        }
        // EX669（用户澄清：“菜单进入后三档按钮显示 0 档，但表情是其他挡位的”；根因=调试 --ei like N 在 !advMode 下只强制姿态档、
        // gauge 当前档仍 0 → 蓝脸 0 + B/A 表情；用户从最近任务重开测试 Intent 会带上 like extras）：
        // --ei like N 必须**同时**强制当前档/姿态档/gauge（limit=forced）：like 1→B 高亮+B 微笑；like 2→A 高亮+A 脸笑；like 0→C。
        // 正常菜单无 like → 0/C/C；fromadv 不受影响（仍按槽位存档档）；flatpose 调试保持只固定姿势索引。
        val startKoukando = when {
            forced in 0..2 -> forced
            advMode -> tier
            else -> 0
        }
        renderer.setSkinshipAffection(tier, flatPoseTier, startKoukando)
        // task-46 A3：PC setCalendarVar 11539-11556 —— fromAdv → calendar_visible=1/mumber=tempDay/week=tempDay%7（隐藏好感条）；!fromAdv → koukando_visible=1
        renderer.setSkinshipFromAdv(advMode)
        renderer.setSkinshipCalendarDay(ScheduleStore.currentDay())
        log("flatroom: enter tier pc-align fromAdv=" + advMode + " sysIsla=" + sysIslaForLog + " slotIsla=" + slotIslaForLog + " saveTier=" + tier + " (limit=" + tier + ") → koukando=" + startKoukando + " poseTier=" + flatPoseTier + " forced=" + forced + (if (forced in 0..2) " (--ei like forced: gauge+pose+limit 同步)" else "") + (if (advMode) " (fromAdv: 档位=槽位/game; 上限=存档档)" else " (!fromAdv: 菜单进房 → EX668-B 上限/当前均 0/C，只 C 脸)") + (if (advMode) " calendarDay=" + ScheduleStore.currentDay() + " (calendar_visible=1, koukando hidden)" else ""))
        skinSuit = "aa"
        // 18d：进房时 flatroom 套件与房间状态同步（默认 aa；上局换过套也复位）；显式 --es flatcode 时尊重它（flatroom+ab 做 18b A/B）
        if (flatRoomOn && renderer.flatRoomSet()) {
            if (flatCodeExplicit) {
                log("flatroom: enter sync skipped (explicit flatcode=" + renderer.flatRoomCode() + ") tier=" + tier)
            } else {
                renderer.setFlatRoomCode("aa")
                log("flatroom: enter sync code=aa tier=" + tier + (if (intent?.hasExtra("flattier") == true) " (flattier override)" else " (follow affection)"))
            }
        }
        // 18d-1b：隐藏 WebView 页内档位同步（进房即 flat 档；页面就绪后 pollSkinWebBounds 会再同步一次）；仅 flatroom（legacy web 保持官方页内初始 poseTier=0 行为）
        if (flatRoomOn && renderer.flatRoomSet()) try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.setTier && __dyn.setTier(" + renderer.flatRoomTierWanted() + ")", null) } catch (t: Throwable) {}
        log("skinship: isla=" + like + " → 好感度上限 " + tier + (if (forced in 0..2) "（--ei like 强制）" else ""))
        pacerKick()
        view.requestRender()
        // task-43：进房即预热换装帘碎片带（GL 线程构建，避免 show 首帧卡顿）
        renderer.warmCurtainBands()
        inSkinship = true
        // WebView 先建好、开始加载，但保持不可见；房间/UI 快照都等页面 ready 再上
        showSkinWeb(true, visible = false)
        ui.removeCallbacks(skinTick)
        val gen = ++skinEnterGen
        waitPageReadyThenEnter(gen, 0)
        // 调试：--ei webfail 1 在进房后人为触发两次 WebView 失败，验收重建重试 / 体面退出路径
        // （当前包无 assets/eluna 时：第一次重建 WebView 重试，第二次带提示退出房间）
        if (intent?.getIntExtra("webfail", 0) == 1) {
            ui.postDelayed({ if (inSkinship) fallbackSkinshipToNative("debug webfail #1") }, 3500L)
            ui.postDelayed({ if (inSkinship) fallbackSkinshipToNative("debug webfail #2") }, 9000L)
        }
        // 角色改用官方引擎（WebView）后，就不再跑 eluna 的逐帧几何导出/播放，
        // 否则会叠出两个人物。
        if (!USE_WEBGL_CHARACTER) loadSkinshipCharacter()
    }

    /**
     * アイラの部屋 的角色本体：把 assets/eluna 里的模型拷到 filesDir，
     * 交给 eluna（CPU 光栅）渲成一张 PNG，再交给 GL 当纹理。
     * 位置/缩放按 PC 的 config/skinship_param.psb：ZoomDef[0]=0.70、StartOffsetY[0]=224。
     */
    private var skinCharLoading = false
    /** 官方 E-mote 3.9 引擎（WebGL/wasm）承载角色：透明 WebView 叠在房间 GL 之上 */
    private var skinWeb: android.webkit.WebView? = null
    /** EX149：叠在 WebView 之上的原生 Canvas 层（换装面板 / 选中框 / 衣装计数）。 */
    private var skinOverlay: SkinshipUiOverlay? = null
    /** 本次手势按在房间 UI（R/L/换装格/好感度/退出键）上：不把这次按转成页面 flick，也不撒星星 */
    @Volatile private var skinDownOnUi = false
    /**
     * 换装面板开/关都延后 280ms（等按钮 press 动画）。延迟期间如果又按了另一个方向，
     * 以前两个 runnable 都会执行 ⇒ 先开后关/先关后开，用户看到的就是「点了取消却还在」。
     * 现在只保留**最后一次**意图。
     */
    @Volatile private var pendingCostume: Boolean? = null
    private fun requestCostumeMode(on: Boolean, delayMs: Long) {
        if (on) renderer.warmCurtainBands()   // task-43：开面板再预热一次（兜底；已缓存则近似 0ms）
        pendingCostume = on
        view.postDelayed({
            if (!inSkinship) return@postDelayed
            if (pendingCostume != on) return@postDelayed
            pendingCostume = null
            renderer.setSkinshipCostume(on)
        }, delayMs)
    }

    /** --ei uioverlay 0 可关掉 overlay（A/B 验证卡顿来源用），默认开 */
    private var uiOverlayWanted = true
    /** --ei decidedbg 1：停在 decide 闪光帧（截"方框"排查用） */
    private var closeDecideDbg = false
    /** 角色是否裁到 16:9 舞台。**默认关（整屏绘制，拖动时头/发不再被切）**；`--ei charclip 1` 恢复旧裁剪 */
    private var charClipWanted = false
    /** 信箱黑边要不要在角色之上盖黑幕（默认开；`--ei barmask 0` 关） */
    private var barMaskWanted = true
    /** --ei draglimit：**默认 1 = 固定范围（A 方案：横 ±40% 屏宽 / 上 -80% / 下 +5% 屏高）**；0 不限 / 2 包围盒保底 */
    private var dragLimitMode = 1
    /** 进房会话号：每次进/退房 +1，用来丢弃上一会话残留的异步回调（交叉检查·可疑 9） */
    @Volatile private var skinSessionGen = 0
    /**
     * 取景：**默认 PC 特写**（0.72 / 205）——角色比屏幕大，一部分自然落在屏外（这是 PC 原样）；
     * `--ei frame 1` = 全身取景（0.38 / -52，头顶到靴子都在屏内）。
     */
    private var skinFrameS = 0.720f
    private var skinFrameDy = 205
    /**
     * 取景预设（2026-11-10 用户要求“缩小到头在中心偏上”）：
     *  · 默认（frame=0）= **PC 原取景特写**：0.72 / 205（头贴顶、到裙摆）—— 用户 2026-11-10 明确“取景不变”
     *  · frame=1 = 全身：0.38 / -52
     *  · frame=2 = 半身像（备用）：0.45 / 205，头顶在屏幕约 38%
     */
    private fun applyFramePreset(mode: Int) {
        when (mode) {
            1 -> { skinFrameS = 0.38f; skinFrameDy = -52 }
            2 -> { skinFrameS = 0.45f; skinFrameDy = 205 }
            else -> { skinFrameS = 0.720f; skinFrameDy = 205 }
        }
    }
    /** true = 角色交给官方引擎（WebView）；false = 回到 eluna 预导出几何/PNG 那条老路（WebView 失败时降级） */
    @Volatile private var USE_WEBGL_CHARACTER = true
    /** 页面 CSS px ↔ 物理 px 的换算（WebView 报的 dpr；平板是 2） */
    @Volatile private var skinWebDpr = 2f
    /** 好感度档位 0=bad/1=normal/2=good，触摸台词按它选组。 */
    @Volatile private var skinTier = 2
    private var skinTextJson: org.json.JSONObject? = null
    private var skinMouthJson: org.json.JSONObject? = null
    private var skinLotJson: org.json.JSONObject? = null
    private var lastFukiVoice = ""
    /** 当前套装 code（aa..ao），special 台词按它查 spCosList。 */
    @Volatile private var skinSuit = "aa"
    @Volatile private var skinClosing = false
    /** 角色缩放比例（1.0 = PC ZoomDef 0.70；范围 0.72..1.43 = 0.505/0.70 .. 1.0/0.70） */
    @Volatile private var skinCamScale = 1f
    /** 换装开/合的"缩放复位"缓动代号：每起一轮 +1，旧一轮的帧回调看到号变了就自己退出 */
    @Volatile private var skinCamEaseGen = 0
    /** 背景缩放（PC 背景是独立一轨：0.955..1.07） */
    @Volatile private var skinBgScale = 1f
    /** 纵向位移，**模型单位**（PC `ofs.y`，clamp MoveMin/Max [-392..336]），落到屏幕时才乘 zoom/scale */
    @Volatile private var skinCamDyModel = 0f
    private var skinCamLastFocusY = -1f
    /** 捏合结束时刻：之后 250ms 内不把单指移动当拖动 */
    @Volatile private var pinchEndedAt = 0L
    /** 捏合闩锁：捏合/多指开始置位，直到**所有手指都离开**才清除（期间一律禁止拖动） */
    @Volatile private var pinchLatch = false
    private var pinchLatchLogged = false
    /** 多指换手：这次触摸已失效（松手不再判 tap/swipe） */
    @Volatile private var skinTouchInvalid = false
    /** 本次拖动开始时刻 / 累计位移（物理 px），用来判断“甩动”并在松手时播爆炸特效 */

    /** 下一帧 MOVE 先重建拖动基准（多指换手 / 刚进入拖动时用），避免用旧基准算位移 */
    @Volatile private var skinDragRebase = true
    private var suitBusyPoll: Runnable? = null
    private var flatRoomReadyLogged = false
    /** EX179：这次手势的按下点是否落在左下角退出按钮上（是则不许拖动） */
    @Volatile private var skinDownOnClose = false

    private var closeHoldRunnable: Runnable? = null
    private var closeHolding = false
    /** 长按退出的总时长（ms）。默认 1800 = PC on 103 帧 + 一拍；验收时可用 --ei closeholdms 拉长。 */
    // EX-PC-align（PC pollingExitButton 10880-10917：on 103f≈1717ms + decide 13f≈217ms = 1934ms；--ei closeholdms 覆盖保留）
    private var closeHoldMs = 1717L
    // ===== 触摸状态机（PC override.nut:11155-11348）=====
    /** 按下时命中的部位（"head"/"arm_l"/…），null = 这一下不在角色身上 */
    private var skinTouchZone: String? = null
    /** EX301：按下点 alpha 探针的代次（同一手势内旧回调不覆盖新结果） */
    private var skinHitGen = 0
    /**
     * EX301（A6-A）：角色像素的**粗 alpha 掩膜**（按下时由页面推一次，松手时同步查）。
     * 为什么不用单点实时查：evaluateJavascript 是异步的，实测回调比松手还晚。
     */
    private var skinMask: ByteArray? = null
    private var skinMaskW = 0
    private var skinMaskH = 0
    /** 本次手势按下点的**设备像素**（掩膜就是在整屏设备像素上采的） */
    private var skinDownPx = -1f
    private var skinDownPy = -1f
    /** EX301：掩膜拒绝点按的调试计数（只打前 8 条） */
    private var skinMaskDbg = 0
    private var skinDragging = false
    private var lastCamSentScale = -1f
    private var lastCamSentDy = Float.MIN_VALUE
    private var lastCamSentAt = 0L
    /** 相机下发最小间隔（ms）。--ei camms N：16 = 60Hz（默认），66 = EX147 及以前的旧行为 */
    private var camMinSendMs = 16L
    /** --ei camdbg 1：每 ~2s 打一条 evaluateJavascript 下发耗时统计（只加日志，不改行为） */
    private var camDbg = false
    /** 下发计数（camstress 验收用：窗口内差值 = 实际下发次数） */
    private var camSendCount = 0L
    // 每 2s 清零的 evaluateJavascript 调用耗时窗口（us，主线程侧；JS 本身跑在 WebView 渲染线程）
    private var camJsCount = 0L
    private var camJsSumUs = 0L
    private var camJsMinUs = Long.MAX_VALUE
    private var camJsMaxUs = 0L
    private var camStatsAt = 0L
    // camstress 专用独立窗口（不与上面 2s 日志抢累加器）
    @Volatile private var camStressActive = false
    private var camStJsCount = 0L
    private var camStJsSumUs = 0L
    private var camStJsMinUs = Long.MAX_VALUE
    private var camStJsMaxUs = 0L
    private var camStJsList = ArrayList<Long>()
    /** 换装面板当前选中的格子（1..15）。PC decideCostume：第一次点只改焦点，再点同一格才换 */
    private var skinSelUniform = 1
    /** EX668 ③：选格后延迟到滑动结束(500ms)再出新格 name/圆钮的 runnable（连点时取消旧定时） */
    private var skinNameShowRunnable: Runnable? = null

    /** 第 n 格（1..15）在舞台上的中心：selectwindow(292,60) + 子层 (-130,-56)+col*69/row*75 */
    private fun skinCellX(n: Int): Float {
        val idx = (n - 1).coerceIn(0, 14)
        return 480f + 292f + (-130f + (idx % 5) * 69f)
    }
    private fun skinCellY(n: Int): Float {
        val idx = (n - 1).coerceIn(0, 14)
        return 272f + 60f + (-56f + (idx / 5) * 75f)
    }
    private var skinDragLastX = 0f
    private var skinDragLastY = 0f
    private var skinTouchDownX = 0f
    /** EX253：这次触摸是否从角色身上开始（决定拖动拖尾是否允许） */
    private var skinPetting = false
    /** EX253：从角色起手的这次触摸**不移动角色**（方案 A：抚摸 vs 背景拖动分开） */
    private var skinOnChar = false
    // EX665：人物起手 flick 拉伸状态（modeFix=PC isModeFix；holdPending=按住 300f 但未 modeFix → 待 modeFix 触发；charOut=出区 30f 已取消）
    private var skinModeFix = false
    private var skinHoldPending = false
    private var skinCharOut = false
    // EX665 P1（PC 11210-11218）：按住且反应已出 → 文本/语音结束后 endReactWait 40f(≈667ms) → endReaction + motSwEff.play("swipe_effect") 跟手
    private var skinFukiDoneAt = 0L
    private var skinEndReactAt = 0L
    private var skinHeldTrail = false
    /**
     * EX667 ①（PC 11300）：反应中（skinReacting）按在角色上 → DOWN 只做 endReaction，不设 touchName/base；
     * 本次手势随后被吞（MOVE 不进入 flick/petting/拖尾/相机拖动；UP 不抽 fuki、不 release）。
     */
    private var skinReactConsumed = false
    /** EX665 P2：当前手指舞台坐标（hold kick / release 用当前点，不是 DOWN 点；PC setCoord 跟手） */
    private var skinTouchCurX = 0f
    private var skinTouchCurY = 0f
    /** EX665：--ei reactmicro 1 才开 6×100ms 微动（默认关；PC 无独立 reaction，触摸=fuki+flick 形变） */
    private val reactMicroOn: Boolean by lazy { intent?.getIntExtra("reactmicro", 0) == 1 }
    private var skinPetOutAt = 0L
    private var skinPetOutMs = 0L
    // EX674（R37 ③）：出区 30f(500ms) 判定不能只在 MOVE（手指停在区外=无 MOVE → 永不触发 → 无限期钉边缘发环、不清拖尾、不 flickUp）；
    // 首次出区 postDelayed(500)（--ei petoutms 可调）到点仍出区且未回区 → left-char：skinCharOut=true / stopSkinshipDragFx / flatFlickUp /
    // modeFix=0 / skinHoldGen++（取消 hold→kick）；**出区 0–0.5s 每帧仍 setCoord(当前手指) → 拖尾继续跟手发环**（pc-fx-analyst 逐行核 override 11226 在 11200 块内）；
    // 第 30f 才 touchName=null + motSwEff.visible=false（立即隐藏停发）；回区/UP/CANCEL 取消定时。skinLastInX/Y 仅日志用。
    private var skinPetOutThreshMs = 500L
    private var skinLastInX = 0f
    private var skinLastInY = 0f
    private val skinPetOutRun = Runnable {
        if (!inSkinship) return@Runnable
        if (skinOnChar && !skinCharOut && skinPetOutAt != 0L) {
            skinCharOut = true
            skinPetting = false
            skinHeldTrail = false
            renderer.stopSkinshipDragFx(false)   // EX675 ④：出区 30f 只停发射；旧拖尾环自然淡出（用户口径）
            renderer.flatFlickUp()
            skinModeFix = false
            skinHoldPending = false
            skinHoldGen++
            log("skinship: left char 30f (timer " + skinPetOutThreshMs + "ms; no MOVE) → touchName=null; isTracking=0; stopSkinshipDragFx; flatFlickUp; modeFix=0; skinHoldGen++ (cancel hold/kick) lastIn=(" + skinLastInX.toInt() + "," + skinLastInY.toInt() + ")")
        }
    }
    /** --ei dragms N：把 dragChar 的 JS 下发节流到 N ms（0=不节流），给页面留出 style/paint 时间 */
    private var dragMs = 0
    private var dragPendX = 0f
    private var dragPendY = 0f
    // 18d-2b：flatroom 拖拽统计（日志用）
    private var flatDragLogN = 0
    private var flatDragTotX = 0f
    private var flatDragTotY = 0f
    private var dragLastJsMs = 0L
    private var skinTouchDownY = 0f
    private var skinTouchDownAt = 0L
    /** 离开命中区累计毫秒（PC：连续 30 帧 ≈ 500ms 就取消） */
    private var skinTouchOutMs = 0L
    private var skinTouchOutAt = 0L
    /** 按住 300 帧（5s）在同区也触发 swipe 反应（PC 11189-11250） */
    private var skinHoldGen = 0
    /** 反应进行中（PC isReaction）：期间轮换暂停、再点角色先结束反应 */
    @Volatile private var skinReacting = false
    private var skinReactEnd: Runnable? = null
    /** 上一次把 move 事件转给页面（CSS px）的时间，用来把 60~120Hz 的 move 限到 ~60Hz。 */
    private var lastSkinPointerAt = 0L
    @Volatile private var inSkinship = false
    /** S3-2（18a）：flatroom 开关与回退状态（flat 失败 → 恢复 WebView 角色层）。 */
    private var flatRoomOn = false
    private var flatRoomFallback = false
    /** 18d：--es flatcode 显式传入 → 尊重它（不被进房同步 aa 覆盖；flatroom A/B 用） */
    private var flatCodeExplicit = false
    /** 18d-3：--ei webdefer 1 → flat 生效时不创建/加载隐藏 WebView（fallback 时再按需创建） */
    private var webDefer = false
    /** EX655：口型 fallback 日志限流（每进程前 3 次） */
    private var talkWebLogN = 0
    /** EX656：fuki 标签 fallback 日志限流（每进程前 8 次） */
    private var tagWebLogN = 0
    /** flatroom 角色是否正在生效（webdefer/双轨/隐藏 WebView；legacy 与回退均 false） */
    private fun flatRoomActive(): Boolean = flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !renderer.flatRoomFailed()
    private fun webDeferActive(): Boolean =
        webDefer && flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !renderer.flatRoomFailed()
    /** Round6：共享双指缩放 detector（webdefer 时 GL 层喂、WebView 可见时 WebView 层喂；尺寸取当前可见宿主）。 */
    private var sharedScaleDetector: android.view.ScaleGestureDetector? = null
    private var pinchScaleLogN = 0
    private fun ensureScaleDetector(): android.view.ScaleGestureDetector {
        sharedScaleDetector?.let { return it }
        val d = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: android.view.ScaleGestureDetector): Boolean {
                skinCamLastFocusY = detector.focusY
                // 用户一上手就接管：作废"换装开合的缩放复位"那一轮帧回调（否则两处一起改 skinCamScale）
                skinCamEaseGen++
                // 2026-11-09：一旦进入捏合就闩住拖动，直到所有手指离开（用户要求）
                pinchLatch = true
                pinchScaleLogN = 0
                log("pinch start focusY=" + "%.0f".format(detector.focusY) + " zoom=" + "%.3f".format(skinCamScale) + " (web=" + (if (skinWeb == null) "none" else if (skinWeb?.visibility == android.view.View.VISIBLE) "visible" else "hidden") + ")")
                return true
            }
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                // B：相机缩放 + 纵向平移；角色/背景共用。
                skinCamScale = (skinCamScale * detector.scaleFactor).coerceIn(0.72f, 1.43f)
                // Round6：尺寸取当前可见宿主（webdefer 下 skinWeb==null → 用 GL view；不能引用旧 WebView 闭包）
                val host: android.view.View = skinWeb ?: view
                if (skinCamLastFocusY >= 0f) {
                    // 2026-11-09（交叉检查 N-6）：舞台高是 544*s（s=min(w/960,h/544)），不是 h。
                    val s = minOf(host.width / 960f, host.height / 544f).coerceAtLeast(0.0001f)
                    val dyStage = (detector.focusY - skinCamLastFocusY) / s
                    skinCamDyModel = (skinCamDyModel + dyStage / modelToStage()).coerceIn(-392f, 336f)
                }
                skinCamLastFocusY = detector.focusY
                applySkinCamera()
                pinchScaleLogN++
                if (pinchScaleLogN <= 3 || pinchScaleLogN % 4 == 0) {
                    log("pinch scale f=" + "%.4f".format(detector.scaleFactor) + " zoom=" + "%.3f".format(skinCamScale) + " dyModel=" + "%.1f".format(skinCamDyModel) + " (#" + pinchScaleLogN + ")")
                }
                return true
            }
            override fun onScaleEnd(detector: android.view.ScaleGestureDetector) {
                skinCamLastFocusY = -1f
                // 2026-11-09：捏合结束这一刻，抬起一根手指后剩下的那根如果继续动，会被当成“单指拖动”把人物挪走；250ms 内不进入拖动
                pinchEndedAt = SystemClock.uptimeMillis()
                log("pinch end zoom=" + "%.3f".format(skinCamScale) + " dyModel=" + "%.1f".format(skinCamDyModel) + " (scaleEvents=" + pinchScaleLogN + "; flatroom camera follows via applySkinCamera)")
                // 缩放后角色包围盒变了，重扫一次给命中用（仅 WebView 存在时）
                skinWeb?.let { wv -> ui.postDelayed({ if (inSkinship) pollSkinWebBounds(wv, 0) }, 350) }
            }
        })
        sharedScaleDetector = d
        return d
    }
    /** A7：本次进房是否来自 ADV 剧本（fromAdv=true 时退出回日程，而非回标题）。 */
    @Volatile private var inSkinshipFromAdv = false
    /** EX254：拖动拖尾用独立 Surface（setZOrderOnTop，透明） */
    private var skinDragFxView: SkinshipDragFxView? = null
    /** skinship 里角色是逐帧纹理轮播，必须持续重绘（否则停在最后一帧） */
    private val skinTick = object : Runnable {
        override fun run() {
            if (!inSkinship) return
            view.requestRender()
            // 气泡显示期间跟随人物纵坐标（每 90ms 问一次页面，成本可忽略）
            if (renderer.skinshipFukiShowing()) pollFukiOffset()
            ui.postDelayed(this, 90)
        }
    }

    /**
     * 2026-11-12（EX246）：台词气泡跟人物纵坐标。
     * 页面里角色的纵向偏移 = `CAM_Y + charDy`（CSS px，含缩放带来的相机平移和拖动）；
     * 换成舞台 px 要除以"舞台→CSS"的系数 k = min(cssW/960, cssH/544)。
     */
    private var fukiOffLogAt = 0L
    private fun pollFukiOffset() {
        if (!USE_WEBGL_CHARACTER) return
        // Round5 M1：flatroom 生效时由 flat 相机+拖拽位移给气泡偏移（webdefer 无 WebView；dual-track 隐藏 WebView 也收不到 flat 拖拽/相机）
        // 位移口径与页面 __native.charOffset 一致：dy=(camDyCss+charDyCss)/k、dx=charDxCss/k（不含 FRAME_X/FRAME_Y 基础位，基准 0 = 与 legacy 同位置）
        if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet()) {
            val off = renderer.flatFukiOffsetStage()
            if (off != null) {
                renderer.setSkinshipFukiOffsetStage(off[1])
                renderer.setSkinshipFukiOffsetXStage(off[0])
                val now = SystemClock.uptimeMillis()
                if (now - fukiOffLogAt >= 200L) {
                    fukiOffLogAt = now
                    log("flatroom: fuki offset dx=" + "%.1f".format(off[0]) + " dy=" + "%.1f".format(off[1]) + " (stage; flat camDy+charDx/Dy; WebView=" + (if (skinWeb != null) 1 else 0) + ")")
                }
                return
            }
        }
        val w = skinWeb ?: return
        try {
            w.evaluateJavascript("(function(){ if(!window.__native||!__native.charOffset) return ''; " +
                "var o=__native.charOffset(); return (o.camY+o.charDy)+'|'+(o.charDx||0); })()") { r ->
                val s = r?.trim('"') ?: return@evaluateJavascript
                val parts = s.split('|')
                if (parts.size < 2) return@evaluateJavascript
                val dm = resources.displayMetrics
                val cssW = w.width / dm.density
                val cssH = w.height / dm.density
                val k = minOf(cssW / 960f, cssH / 544f).coerceAtLeast(0.0001f)
                renderer.setSkinshipFukiOffsetStage((parts[0].toFloatOrNull() ?: 0f) / k)
                renderer.setSkinshipFukiOffsetXStage((parts[1].toFloatOrNull() ?: 0f) / k)
            }
        } catch (t: Throwable) {}
    }
    /**
     * WebView 失败降级（审查项 5）：渲染进程丢失 / ready 超时 / 主文档二次失败 ⇒ 切 eluna 原生几何/PNG 后备。
     * 不退出房间；保留 pm_skinship 的 UI overlay，角色由 loadSkinshipCharacter() 接管绘制。
     */
    /**
     * 换装后台预加载上限（原 PSB player，内存占用约 1.1GB / 15 套）：
     * 8GB+ 设备全预载 14 套；4–6GB 预载 8 套；低内存/4GB 以下 4 套；剩余按需加载。
     * 调试：--ei nopreload 1 关闭；--ei plimit N 指定上限。
     */
    private fun skinPreloadLimit(): Int {
        if (debugBuild) {
            if ((intent?.getIntExtra("nopreload", 0) ?: 0) == 1) return 0
            val force = intent?.getIntExtra("plimit", -1) ?: -1
            if (force >= 0) return force.coerceIn(0, PACKAGED_SUITS.size - 1)
        }
        return try {
            val am = getSystemService(android.app.ActivityManager::class.java)
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val gb = mi.totalMem / (1024L * 1024L * 1024L)
            when {
                am.isLowRamDevice -> 4
                gb >= 6 -> 14
                gb >= 4 -> 8
                else -> 4
            }
        } catch (t: Throwable) { 6 }
    }

    private fun hasNativeSkinAssets(): Boolean =
        runCatching { assets.open("eluna/body.psb").use { true } }.getOrDefault(false)

    private fun fallbackSkinshipToNative(reason: String) {
        if (!inSkinship) return
        // 18d：flatroom 生效时角色由 GL flat 渲染，WebView 失败不影响房间：只隐藏 WebView 并记日志（不降级 native/不退出）
        if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !renderer.flatRoomFailed()) {
            AppLog.w("PMEmote", "skinship: WebView failure (" + reason + ") — flatroom active: keep flat character (WebView hidden)")
            try { skinWeb?.visibility = android.view.View.INVISIBLE } catch (t: Throwable) {}
            if (!renderer.skinshipOpen()) enterRoomNow(skinEnterGen)
            view.requestRender()
            return
        }
        if (!hasNativeSkinAssets()) {
            // 当前全量包没有 assets/eluna（native 几何/PNG 后备素材）⇒ 先重建 WebView 重试一次；
            // 再失败就带提示退出房间，不把玩家留在黑房里（审查项 5）。
            if (!webRetryDone) {
                webRetryDone = true
                AppLog.w("PMEmote", "skinship: WebView 不可用（" + reason + "）；native 素材缺失 → 重建 WebView 重试")
                runCatching { destroySkinWeb() }
                showSkinWeb(true, visible = false)
                val gen = ++skinEnterGen
                waitPageReadyThenEnter(gen, 0)
            } else {
                AppLog.e("PMEmote", "skinship: WebView 二次失败（" + reason + "）→ 退出房间")
                ui.post {
                    if (!inSkinship) return@post
                    android.widget.Toast.makeText(this, "房间角色加载失败，已退出", android.widget.Toast.LENGTH_LONG).show()
                    closeSkinship()
                }
            }
            return
        }
        if (USE_WEBGL_CHARACTER) {
            USE_WEBGL_CHARACTER = false
            AppLog.w("PMEmote", "skinship: WebView 不可用（" + reason + "）→ 降级 native 几何/PNG 后备")
        }
        runCatching { showSkinWeb(false) }
        if (!renderer.skinshipOpen()) enterRoomNow(skinEnterGen)
        loadSkinshipCharacter()
        pacerKick(); view.requestRender()
    }

    private fun loadSkinshipCharacter() {
        if (skinCharLoading || renderer.hasSkinshipCharacter()) return
        skinCharLoading = true
        Thread {
            val tag = "PMEmote"
            try {
                val dir = java.io.File(filesDir, "eluna")
                dir.mkdirs()
                val items = listOf(
                    "eluna/body.psb" to "body.psb",
                    "eluna/head.psb" to "head.psb",
                    "eluna/body_tex.png" to "body_tex.png",
                    "eluna/head_tex.png" to "head_tex.png",
                    "eluna/driver.psb" to "driver.psb",
                    "eluna/skinship_bg.png" to "skinship_bg.png",
                // PC 原版 1680x1193 ふれあい 背景（图集裁出）与正午差分，之前完全没用上
                "eluna/skinship_bg_full.png" to "skinship_bg_full.png",
                "eluna/skinship_bg_noon.png" to "skinship_bg_noon.png",
                    "eluna/diff.psb" to "diff.psb",
                    "eluna/diff_tex.png" to "diff_tex.png",
                )
                for ((assetName, fileName) in items) {
                    val f = java.io.File(dir, fileName)
                    if (!f.exists() || f.length() == 0L) {
                        assets.open(assetName).use { input -> f.outputStream().use { input.copyTo(it) } }
                    }
                }
                if (!EmoteNative.isLoaded()) {
                    AppLog.e(tag, "so 未加载: " + EmoteNative.loadError())
                    return@Thread
                }
                // PC loadEmtBgData：!fromAdv && 7<=hour<19 → noon，否则夜（skinship_bg.png）。
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                val bgDay = java.io.File(dir, if (hour in 7..18) "skinship_bg_noon.png" else "skinship_bg.png")
                val bgFull = java.io.File(dir, "skinship_bg_full.png")
                val bgFile = when {
                    bgDay.exists() -> bgDay
                    bgFull.exists() -> bgFull
                    else -> java.io.File(dir, "skinship_bg.png")
                }
                log("skinship: bg hour=" + hour + " -> " + bgFile.name)
                if (bgFile.exists()) {
                    android.graphics.BitmapFactory.decodeFile(bgFile.absolutePath)?.let {
                        renderer.setSkinshipBackground(it)
                        ui.post { view.requestRender() }
                    }
                }
                // 0.5 时角色在 2000px 宽的屏幕上被放大 ~2.06 倍（位图 494px → 屏幕 ~1017px），
                // 明显比 PC 的实时渲染糊。改 0.75：位图 741px → 屏幕 ~1017px，放大降到 ~1.37 倍；
                // 配合 Rust 侧网格细分上限 8（三角形数 1/6，单帧 377→134 ms），预渲染反而更快。
                val renderScale = 0.75f
                // 两套：待机（待機ループ02）+ 触摸反应（身体 びっくり（小） / 头 表情_びっくり）
                // 每帧 ~170 ms，只在进页面时付一次；反应播完回待机。
                val idleBody = "待機ループ02"; val idleHead = "待機ループ02"
                val reactBody = "びっくり（小）"; val reactHead = "表情_びっくり"
                val t0 = SystemClock.elapsedRealtime()
                // 帧级并行：26 帧彼此独立（每帧一次 JNI 调用、各写各的 PNG），
                // 单线程跑 0.75 倍要 9.4 s，4 路并行可以压到 ~3 s。
                // 上限取 min(4, 核数-1)，避免把 UI/GL 线程挤掉。
                val cores = Runtime.getRuntime().availableProcessors()
                val skinParallel = (cores - 1).coerceAtLeast(1).coerceAtMost(3)
                val firstDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val driverPath = java.io.File(dir, "driver.psb").absolutePath
                // 导一帧几何（A 方案主路径；PNG 只作历史兜底）
                fun exportGeoFrame(gi: Int, tlBody: String, tlHead: String, drvTl: String, tagName: String = "", varsSpec: String = "", ticks: Float = gi * 1f): EmoteGeometry.Frame? {
                    return try {
                        val p = java.io.File(dir, "geo_" + tagName + gi + ".bin").absolutePath
                        // 先删旧目标：JNI 返回 ERROR 时不能把上次残留的 geo_*.bin 当本次成功
                        runCatching { java.io.File(p).delete() }
                        val log = EmoteNative.exportGeometry(
                            java.io.File(dir, "body.psb").absolutePath,
                            java.io.File(dir, "head.psb").absolutePath,
                            java.io.File(dir, "body_tex.png").absolutePath,
                            java.io.File(dir, "head_tex.png").absolutePath,
                            p, ticks, tlBody, tlHead,
                            if (drvTl.isEmpty()) "" else driverPath, drvTl,
                            java.io.File(dir, "diff.psb").absolutePath,
                            java.io.File(dir, "diff_tex.png").absolutePath,
                            varsSpec,
                        )
                        if (!log.contains("GEOM=OK")) {
                            AppLog.e(tag, "geo frame " + gi + " failed: " + log.take(300))
                            return null
                        }
                        EmoteGeometry.load(p)
                    } catch (e: Throwable) {
                        AppLog.e(tag, "geo frame " + gi + " failed", e)
                        null
                    }
                }
                val geoTextures = arrayOf(
                    java.io.File(dir, "body_tex.png").absolutePath,
                    java.io.File(dir, "head_tex.png").absolutePath,
                    java.io.File(dir, "diff_tex.png").absolutePath,
                )
                // 一次 JNI 调用渲一段连续帧（同线程 ⇒ Rust 侧的解析缓存能命中），
                // 再把这段的 PNG 逐张解码丢进 renderer 队列。
                fun renderRange(prefix: String, from: Int, to: Int, step: Float, tlBody: String, tlHead: String, drvTl: String) {
                    if (from >= to) return
                    val logText = EmoteNative.renderCharacterRange(
                        java.io.File(dir, "body.psb").absolutePath,
                        java.io.File(dir, "head.psb").absolutePath,
                        java.io.File(dir, "body_tex.png").absolutePath,
                        java.io.File(dir, "head_tex.png").absolutePath,
                        java.io.File(dir, prefix).absolutePath,
                        from, to, step, renderScale,
                        tlBody, tlHead,
                        if (drvTl.isEmpty()) "" else driverPath,
                        drvTl,
                        java.io.File(dir, "diff.psb").absolutePath,
                        java.io.File(dir, "diff_tex.png").absolutePath,
                        "face_eye_open=36",
                    )
                    if (from == 0) AppLog.i(tag, prefix + ": " + logText.replace("\n", " | ").take(240))
                    // 每帧的画布/原点：F<f> canvas=WxH origin=(x,y)
                    val meta = HashMap<Int, FloatArray>()
                    Regex("F(\\d+) canvas=(\\d+)x(\\d+) origin=\\(([-0-9.]+),([-0-9.]+)\\)").findAll(logText).forEach { m ->
                        meta[m.groupValues[1].toInt()] = floatArrayOf(m.groupValues[4].toFloat(), m.groupValues[5].toFloat())
                    }
                    for (f in from until to) {
                        val out = java.io.File(dir, prefix + "_" + f + ".png")
                        val bmp = android.graphics.BitmapFactory.decodeFile(out.absolutePath) ?: continue
                        val m = meta[f] ?: continue
                        renderer.addSkinshipFrame(prefix, bmp, m[0], m[1], bmp.width / renderScale, bmp.height / renderScale)
                        if (firstDone.compareAndSet(false, true)) ui.post { view.requestRender() }
                    }
                }
                fun renderSet(prefix: String, n: Int, step: Float, tlBody: String, tlHead: String, drvTl: String) {
                    val workers = minOf(skinParallel, n)
                    val per = (n + workers - 1) / workers
                    val threads = ArrayList<Thread>(workers)
                    for (w in 0 until workers) {
                        val from = w * per
                        val to = minOf(n, from + per)
                        if (from >= to) continue
                        val th = Thread {
                            try {
                                renderRange(prefix, from, to, step, tlBody, tlHead, drvTl)
                            } catch (e: Throwable) {
                                AppLog.e(tag, "skinship char: " + prefix + " " + from + ".." + to + " 失败", e)
                            }
                        }
                        threads.add(th)
                        th.start()
                    }
                    for (th in threads) th.join()
                }
                AppLog.i(tag, "skinship char 并行度=" + skinParallel + "（核数 " + cores + "）")
                // 只把**待机**那套同步渲完（角色先出来），两套反应帧后台补；
                // 触摸时若反应帧还没好，playSkinshipReaction 会自动退回待机（不会崩）。
                // 先只渲第 0 帧（带时间线的建场很贵，9 帧要 9 s）；其余帧后台补。
                // 只导第 0 帧几何：GL 立刻有东西可画，PNG 抽帧整个跳过
                // 待机姿势按好感度档位选（skinship_param.psb 的 StandbyTimeline：
                //   bad → 好感度C待機ポーズ0N、normal → 好感度B…、good → 好感度A…）
                val posePrefix = when (renderer.skinshipAffectionTier()) {
                    0 -> "好感度C"; 1 -> "好感度B"; else -> "好感度A"
                }
                val pose0 = posePrefix + "待機ポーズ00"
                exportGeoFrame(0, "待機ループ02", "待機ループ02", pose0)?.let {
                    renderer.setSkinshipGeometry(listOf(it), geoTextures)
                    ui.post { view.requestRender() }
                }
                val idleMs = SystemClock.elapsedRealtime() - t0
                AppLog.i(tag, "skinship char idle10 用时 " + idleMs + " ms（可交互）")
                Thread {
                    val t1 = SystemClock.elapsedRealtime()
                    try {

                                // A 方案：先导出一帧几何 + 交给 GL 画（静态验证用；播放/插值下一轮接）
                                try {
                                    // 逐帧导出 + 变量扫相位（设备上这条路径实测有 9~11 px 的真形变；
                    // 序列+runtime 在 Android 上不动，见第 324/332 轮）
                    val geoCount = 24   // 每个姿势 24 帧（共 5 个姿势 = 120 帧导出）
                    // 变量扫相位（PC 的待机动力来自 physics/眨眼/参数，自带时间线几乎不动，见第 325 轮）
                    // 相位按“一整个循环”取（61 帧 = 模型 motion 的 lastTime），不要再用 16
                    fun varSpec(gi: Int): String {
                        val ph = gi / 61.0 * Math.PI * 2.0
                        val hud = (10.0 * Math.sin(ph)).toFloat()
                        val hlr = (5.0 * Math.sin(2.0 * ph)).toFloat()
                        val hsl = (2.5 * Math.sin(ph - 0.7)).toFloat()   // 歪头（纯旋转）
                        // 身体：呼吸（UD）+ 重心左右（LR）+ 歪身（slant）+ 整体微位移（move_*）
                        // 待机的时间线模型我们还没加载，先用合成曲线让身体有可见的生活感。
                        val bud = (4.0 * Math.sin(ph + 0.6)).toFloat()
                        val blr = (3.0 * Math.sin(ph - 0.4)).toFloat()
                        val bsl = (2.0 * Math.sin(ph + 1.1)).toFloat()
                        val mvd = (3.0 * Math.sin(ph + 0.2)).toFloat()
                        val mvl = (2.5 * Math.sin(ph - 1.4)).toFloat()
                        val hairLr = (6.0 * Math.sin(ph - 0.9)).toFloat()
                        val hairUd = (3.0 * Math.sin(ph - 1.2)).toFloat()
                        // 眨眼：face_eye_open -10=惊 / 0=正常 / 5=半闭 / 10=闭。61 帧里挑 3 帧闭眼，
                        // 约 150 ms，接近真人一次眨眼的时长（引擎自带 eyeControl 在逐帧新 runtime 下攒不起来）。
                        val blink = when (gi) { 26 -> 5f; 27 -> 10f; 28 -> 10f; 29 -> 4f; else -> 0f }
                        // 打招呼式的细微笑意：嘴角轻微变化（0 通常 / 30 笑）
                        val smile = if (gi in 40..46) 6f else 0f
                        return "head_UD=" + hud + ";head_LR=" + hlr + ";head_slant=" + hsl +
                            ";body_UD=" + (7.5f + bud) + ";body_LR=" + blr + ";body_slant=" + bsl +
                            ";move_UD=" + mvd + ";move_LR=" + mvl +
                            ";hair_LR=" + hairLr + ";hair_UD=" + hairUd +
                            ";face_eye_open=" + blink + ";face_mouth=" + smile
                    }
                    // 待机姿势轮换：PC 的 pollingStandby 每 300/420/540 帧从 5 个「待機ポーズ0N」里
                    // 随机挑一个（不重复上一个）+ 循环「待機ループ02」。我们只播一条循环 ⇒ 姿势永远不变，
                    // 看起来就是"待机没有动态"。这里把 5 个姿势各导一套（每套只覆盖循环的一小段）。
                    val poseNames5 = (0 until 5).map { posePrefix + "待機ポーズ0" + it }
                    val cacheDir = java.io.File(dir, "geo_cache")
                    cacheDir.mkdirs()
                    // 缓存键含 大小+mtime+EMG2 版本：只查 length>0 会把旧产物/升级格式后的空帧当命中（审查项 5）
                    val bodyF = java.io.File(dir, "body.psb")
                    val headF = java.io.File(dir, "head.psb")
                    val cacheKey = "emg2_" + geoCount + "_" + posePrefix + "_" +
                        bodyF.length() + "_" + bodyF.lastModified() + "_" +
                        headF.length() + "_" + headF.lastModified()
                    val loopTicks = 181f
                    val step = loopTicks / geoCount
                    val msPerFrame = step * 1000f / 60f
                    fun cacheFile(pi: Int, gi: Int) =
                        java.io.File(cacheDir, cacheKey + "_" + pi + "_" + gi + ".bin")
                    var geoFrames: List<EmoteGeometry.Frame> = emptyList()
                    val poseSets = ArrayList<List<EmoteGeometry.Frame>>(5)
                    var stepMs = msPerFrame
                    for (pi in 0 until 5) {
                        val hit = (0 until geoCount).all { cacheFile(pi, it).length() > 0 }
                        if (hit) {
                            val fr = (0 until geoCount).mapNotNull { EmoteGeometry.load(cacheFile(pi, it).absolutePath) }
                            if (fr.isNotEmpty()) poseSets.add(fr)
                            continue
                        }
                        val seqPrefix = java.io.File(dir, "geo_seq_" + pi + "_").absolutePath
                        val seqLog = EmoteNative.exportGeometrySequence(
                            java.io.File(dir, "body.psb").absolutePath,
                            java.io.File(dir, "head.psb").absolutePath,
                            java.io.File(dir, "body_tex.png").absolutePath,
                            java.io.File(dir, "head_tex.png").absolutePath,
                            seqPrefix, geoCount, step,
                            "待機ループ02", "待機ループ02",
                            driverPath, "待機ループ02|" + poseNames5[pi] + "|blink",   // 循环|姿势|眨眼
                            java.io.File(dir, "diff.psb").absolutePath,
                            java.io.File(dir, "diff_tex.png").absolutePath,
                            "",
                        )
                        AppLog.i(tag, "pose " + pi + " seq step=" + step + " -> " + seqLog)
                        val grow = ArrayList<EmoteGeometry.Frame>(geoCount)
                        for (gi in 0 until geoCount) {
                            val path = seqPrefix + "_" + gi + ".bin"
                            val f = runCatching { EmoteGeometry.load(path) }.getOrNull()
                            if (f != null) {
                                grow.add(f)
                                runCatching { java.io.File(path).copyTo(cacheFile(pi, gi), overwrite = true) }
                            }
                        }
                        if (grow.isNotEmpty()) poseSets.add(grow)
                        if (poseSets.isNotEmpty() && geoFrames.isEmpty()) {
                            geoFrames = poseSets[0]
                            renderer.setSkinshipPoseSets(poseSets.toList(), geoTextures, stepMs)
                            ui.post { view.requestRender() }
                        }
                    }
                    geoFrames = poseSets.firstOrNull() ?: emptyList()
                    if (geoFrames.isNotEmpty()) {
                        if (poseSets.size > 1) {
                            renderer.setSkinshipPoseSets(
                                poseSets.toList(), geoTextures, stepMs,
                            )
                        } else {
                            renderer.setSkinshipGeometry(
                                geoFrames,
                                arrayOf(
                                    java.io.File(dir, "body_tex.png").absolutePath,
                                    java.io.File(dir, "head_tex.png").absolutePath,
                                    java.io.File(dir, "diff_tex.png").absolutePath,
                                ),
                            )
                        }
                        AppLog.i(tag, "geometry ready: frames=" + geoFrames.size + " batches=" + geoFrames[0].drawBatches.size + " tris=" + geoFrames[0].triangles)
                        // 反应两套也导成几何：6 帧、步长 8.13（与 PNG 反应帧同一时间跨度）
                        fun exportGeoSet(name: String, tlBody: String, tlHead: String, n: Int, varsOf: (Int) -> String) {
                            val arr = arrayOfNulls<EmoteGeometry.Frame>(n)
                            val workers2 = 3
                            val per2 = (n + workers2 - 1) / workers2
                            val ths = ArrayList<Thread>(workers2)
                            for (w in 0 until workers2) {
                                val from = w * per2
                                val to = minOf(n, from + per2)
                                if (from >= to) continue
                                val th = Thread {
                                    for (gi in from until to) {
                                        try {
                                            val p = java.io.File(dir, "geo_" + name + "_" + gi + ".bin").absolutePath
                                            EmoteNative.exportGeometry(
                                                java.io.File(dir, "body.psb").absolutePath,
                                                java.io.File(dir, "head.psb").absolutePath,
                                                java.io.File(dir, "body_tex.png").absolutePath,
                                                java.io.File(dir, "head_tex.png").absolutePath,
                                                p, gi * 8.13f, tlBody, tlHead, "", "",
                                                java.io.File(dir, "diff.psb").absolutePath,
                                                java.io.File(dir, "diff_tex.png").absolutePath,
                                                varsOf(gi),
                                            )
                                            arr[gi] = EmoteGeometry.load(p)
                                        } catch (e: Throwable) {
                                            AppLog.e(tag, "geo " + name + " " + gi + " failed", e)
                                        }
                                    }
                                }
                                ths.add(th)
                                th.start()
                            }
                            for (th in ths) th.join()
                            val list = arr.filterNotNull()
                            if (list.isNotEmpty()) {
                                renderer.setSkinshipGeometryReact(name, list)
                                AppLog.i(tag, "geo react set=" + name + " frames=" + list.size)
                            }
                        }
                        exportGeoSet("react", "びっくり（小）", "表情_びっくり", 6) { gi ->
                            val k = 1f - gi / 5f
                            "head_UD=" + (-13f * k) + ";head_LR=" + (2f * k) +
                                ";hair_LR=" + (9f * k) + ";hair_UD=" + (-5f * k)
                        }
                        exportGeoSet("react_head", "はじらい", "表情_照れ", 6) { gi ->
                            val k = 1f - gi / 5f
                            "head_UD=" + (6f * k) + ";head_LR=" + (-7f * k) +
                                ";hair_LR=" + (-6f * k)
                        }
                        ui.post { view.requestRender() }
                    }
                                } catch (e: Throwable) {
                                    AppLog.e(tag, "geometry export failed", e)
                                }

                        ui.post { view.requestRender() }
                    } catch (e: Throwable) {
                        AppLog.e(tag, "skinship char react 补帧失败", e)
                    }
                }.start()
                ui.post { view.requestRender() }
            } catch (t2: Throwable) {
                AppLog.e(tag, "skinship char 失败: " + t2, t2)
            } finally {
                skinCharLoading = false
            }
        }.start()
    }


    /**
     * 官方 E-mote 3.9 引擎（FreeMote WebGL/wasm，assets_eluna/webgl）承载角色。
     * 透明 WebView 叠在房间 GL 上：房间背景还是我们的 GL，人物由原版引擎画 ——
     * 眨眼/物理/表情都是原厂的，不再受"预导出几何"限制。
     */
    /** 读 config/skinship_text：bad/normal/good/common → hit_head/hit_arm_l/... → [{text,voice,vfrm,tlen}] */
    private fun loadSkinTextJson(): org.json.JSONObject? {
        skinTextJson?.let { return it }
        val j = runCatching {
            var s: String? = null
            for (n in listOf("config/skinship_text.psb.m.json", "skinship_text.psb.m.json")) {
                try { s = assets.open(n).bufferedReader().use { it.readText() }; break } catch (t: Throwable) {}
            }
            if (s == null) null else org.json.JSONObject(s)
        }.getOrNull()
        skinTextJson = j
        if (j == null) log("skinship: fuki text 读取失败")
        return j
    }

    /**
     * PC 的 fukidashi：touchList 命中部位 → 按好感度 bad/normal/good 选一条 {text,voice} →
     * motFuki.play("show") + printText + voice.play（override.nut:12265 / 12551-12627）。
     * native 选词/放语音，白色气泡由页面 __dyn.fuki 画在角色旁边。
     */
    /** 模型单位 → 舞台 px（角色）：model→canvas 是 `skinMScale`，canvas→stage 是 960/2000 */
    private fun modelToStage(): Float {
        // EX550（P0-5）：以前写死 0.48（=960/2000），只在 2000px 背宽的平板上成立；
        // 换成"画布 px → 舞台 px"的实时系数：舞台宽 960 / 画布背宽（= view 宽）。
        val canvasW = if (view.width > 0) view.width.toFloat() else 2000f
        val canvasToStage = 960f / canvasW
        val s = renderer.skinshipModelScale()
        return if (s > 0.00001f) s * canvasToStage else 0.72f * canvasToStage
    }

    /**
     * 把相机 zoom/dy 下发给 GL 背景和页面角色。
     * **dy 是模型单位**（PC `ofs.y`，角色 clamp [-392..336]、背景 [-155..122]），
     * 落屏时才乘 zoom —— 与 PC `updateEmtPos: coord.y = ofs.y*zoom` 同口径。
     *
     * @param pushWeb false = 只更新 GL（背景轨）。页面（角色）此时正按**同一条** easeOutSin 曲线
     *   自己缓动（`__native.setFrame(...,zTo)`），这时再发 `__dyn.camera` 会走进页面的
     *   `setCamera()`，那里会 `cancelAnimationFrame` 把位置缓动打断 —— 于是缩放到位、位置却瞬移。
     */
    private fun applySkinCamera(pushWeb: Boolean = true) {
        // PC 是**双轨**：角色 ZoomDef 0.70（0.505..1.0）、背景 1.0（0.955..1.07），
        // 所以拉到最小只是角色变小，背景几乎不动 ⇒ 不需要 0.92 的防黑边下限。
        val t = ((skinCamScale - 0.72f) / (1.43f - 0.72f)).coerceIn(0f, 1f)
        skinBgScale = 0.955f + t * (1.07f - 0.955f)
        skinCamDyModel = skinCamDyModel.coerceIn(-392f, 336f)
        // 角色：模型 → 舞台（随 zoom 变）；背景按 PC 的常数 0.38（KeyMoveStep 1.9/5.0），
        // 不是端点比 122/336=0.363、155/392=0.395（子代理指出端点比只在上/下端点成立，中途会偏）
        val charStageDy = skinCamDyModel * modelToStage()
        val bgRatio = 0.38f
        val bgStageDy = skinCamDyModel * bgRatio * skinBgScale
        // 18d-2b：flat 角色相机与背景同源（charStageDy 走 char 轨；flat 内部按页面 __dyn.camera 口径换算 CSS px）
        renderer.setSkinshipCamera(skinCamScale, skinBgScale, bgStageDy, charStageDy)
        val web = skinWeb ?: return
        if (!pushWeb) return
        // EX148 实测（camstress 4s @60Hz，BAH3-W59）：evaluateJavascript 主线程开销 avg≈0.14~0.18ms/次，
        // 60Hz 下发时主线程帧间隔 p95 仍 16ms、gfxinfo janky 0%、页面 fps 不掉 ⇒ 旧的 66ms 节流没有必要。
        val nowMs = SystemClock.uptimeMillis()
        maybeLogCamStats(nowMs)
        // changed 只挡"几乎没动"的重复帧，不参与限频：
        //   0.004 = 0.4% zoom（角色宽 ~300px ⇒ 约 1.2px，肉眼不可见）；
        //   1.2   = 1.2 舞台 px 的纵向位移（544 高舞台上约 0.2%）。
        // 限频单独由 camMinSendMs 管（EX148：可调，默认 16ms ≈ 60Hz；66 = 旧行为）。
        val changed = kotlin.math.abs(skinCamScale - lastCamSentScale) > 0.004f ||
                      kotlin.math.abs(bgStageDy - lastCamSentDy) > 1.2f
        if (!changed || nowMs - lastCamSentAt < camMinSendMs) return
        lastCamSentScale = skinCamScale
        lastCamSentDy = bgStageDy
        lastCamSentAt = nowMs
        // 2026-11-11（EX234）：原来是硬编码 600/544（按台板 1000×600 CSS 调的）。手机上 CSS 高只有 ~412，
        // 同一个舞台位移乘 1.10 会多推 46% ⇒ 角色被压到屏幕外，最大视角只剩腿。改成按真实 舞台→CSS 系数换算。
        val dm = resources.displayMetrics
        val wCss = ((skinWeb?.width ?: view.width).toFloat()) / dm.density
        val hCss = ((skinWeb?.height ?: view.height).toFloat()) / dm.density
        val cssK = minOf(wCss / 960f, hCss / 544f)
        val cssY = charStageDy * cssK
        // 计时的是"主线程把 JS 递交给 WebView"的调用开销（evaluateJavascript 异步返回，
        // 真正的 __dyn.camera 跑在 WebView 渲染线程）——掉帧首先看的就是这段主线程开销。
        val t0 = System.nanoTime()
        try {
            web.evaluateJavascript(
                "window.__dyn&&__dyn.camera(" + skinCamScale + "," + cssY + ")", null)
        } catch (t: Throwable) {
            log("skinship: camera js err " + t.message)
        }
        val us = (System.nanoTime() - t0) / 1000L
        camSendCount++
        camJsCount++
        camJsSumUs += us
        if (us < camJsMinUs) camJsMinUs = us
        if (us > camJsMaxUs) camJsMaxUs = us
        if (camStressActive) {
            camStJsCount++
            camStJsSumUs += us
            if (us < camStJsMinUs) camStJsMinUs = us
            if (us > camStJsMaxUs) camStJsMaxUs = us
            if (camStJsList.size < 4096) camStJsList.add(us)
        }
    }

    /**
     * 换装开/合时**缩放与位置同时缓动**（PC `kickEmtMove`，override.nut:12340-12381）：
     * 40 帧 easeOutSin 把 `listOfs[0]` 的 x / y / **zoom** 三条一起推向 `listOfsBase` ——
     * 进换装页 = 左移 130 + zoom 回 ZoomDef；回房间 = 回中 + zoom 回 ZoomDef。
     *
     * 我们这条链分成两半，但**曲线 / 时长 / 起点完全一致**，看上去就是同一个缓动：
     *   · 角色（WebView）：页面 `setFrame(..., zTo=1)` 自己在 rAF 里推进；
     *   · 背景（GL）：这里每帧改 `skinCamScale` → `applySkinCamera(pushWeb=false)`。
     * 缓动期间**不**推 `__dyn.camera`：页面的 `setCamera()` 会 cancelAnimationFrame，
     * 把位置缓动打断（缩放到位、位置瞬移）。
     */
    private fun startSkinCamEase(ms: Long) {
        val from = skinCamScale
        val gen = ++skinCamEaseGen
        // 本来就在默认缩放：不用缓动，页面侧 zTo=1 也没有可见变化
        if (kotlin.math.abs(from - 1f) < 0.004f) { skinCamScale = 1f; return }
        val t0 = SystemClock.uptimeMillis()
        log("skinship: cam ease " + String.format(Locale.US, "%.3f", from) + " → 1.000 / " + ms + "ms")
        val step = object : Runnable {
            override fun run() {
                if (gen != skinCamEaseGen || !inSkinship) return
                val k = ((SystemClock.uptimeMillis() - t0).toFloat() / ms.toFloat()).coerceIn(0f, 1f)
                val e = Math.sin(k * Math.PI / 2.0).toFloat()      // 与 PC easeOutSin、与页面同一条
                skinCamScale = (from + (1f - from) * e).coerceIn(0.72f, 1.43f)
                applySkinCamera(pushWeb = false)
                if (k < 1f) view.postOnAnimation(this)
                else { skinCamScale = 1f; applySkinCamera(pushWeb = false) }
            }
        }
        view.postOnAnimation(step)
    }

    /** 每 ~2s 一条：evaluateJavascript 下发耗时（us，主线程侧）。--ei camdbg 1 打开。 */
    private fun maybeLogCamStats(nowMs: Long) {
        if (!camDbg) return
        if (camStatsAt == 0L) { camStatsAt = nowMs; return }
        if (nowMs - camStatsAt < 2000L) return
        val win = (nowMs - camStatsAt) / 1000.0
        camStatsAt = nowMs
        if (camJsCount == 0L) {
            log("cam: evalJs 0 次/" + String.format(Locale.US, "%.1f", win) + "s（节流 " + camMinSendMs + "ms）")
            return
        }
        val avg = camJsSumUs.toDouble() / camJsCount
        log("cam: evalJs n=" + camJsCount + "/" + String.format(Locale.US, "%.1f", win) + "s (" +
            String.format(Locale.US, "%.1f", camJsCount / win) + "/s) us min=" + camJsMinUs +
            " avg=" + String.format(Locale.US, "%.1f", avg) + " max=" + camJsMaxUs +
            " | camms=" + camMinSendMs)
        camJsCount = 0L; camJsSumUs = 0L; camJsMinUs = Long.MAX_VALUE; camJsMaxUs = 0L
    }

    /**
     * Round6：--ei pinchtest 1——真实双指 MotionEvent 序列 dispatch 到 GL view（走 GL 监听器→共享 ScaleGestureDetector→applySkinCamera），
     * 验证 webdefer 下真实捏合链路（camstress 只直改 applySkinCamera，抓不到 detector 没被喂的回归）。
     */
    private fun runPinchTest() {
        if (!inSkinship) { log("pinchtest: 不在房间，跳过"); return }
        val v = view
        val w = v.width.coerceAtLeast(1).toFloat()
        val h = v.height.coerceAtLeast(1).toFloat()
        val cy = h * 0.55f
        val x0 = w * 0.12f
        val x1 = w * 0.88f
        val down = SystemClock.uptimeMillis()
        val p1 = Array(1) { android.view.MotionEvent.PointerProperties() }
        p1[0].id = 0; p1[0].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
        val c1 = Array(1) { android.view.MotionEvent.PointerCoords() }
        val p2 = Array(2) { android.view.MotionEvent.PointerProperties() }
        p2[0].id = 0; p2[0].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
        p2[1].id = 1; p2[1].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
        val c2 = Array(2) { android.view.MotionEvent.PointerCoords() }
        fun mk(ptr: Int, action: Int, a: Float, b: Float, t: Long): android.view.MotionEvent {
            if (ptr == 1) {
                c1[0].x = a; c1[0].y = cy; c1[0].pressure = 1f; c1[0].size = 1f
                return android.view.MotionEvent.obtain(down, t, action, 1, p1, c1, 0, 0, 1f, 1f, 0, 0, 0, 0)
            }
            c2[0].x = a; c2[0].y = cy; c2[0].pressure = 1f; c2[0].size = 1f
            c2[1].x = b; c2[1].y = cy; c2[1].pressure = 1f; c2[1].size = 1f
            return android.view.MotionEvent.obtain(down, t, action, 2, p2, c2, 0, 0, 1f, 1f, 0, 0, 0, 0)
        }
        fun send(ev: android.view.MotionEvent) { try { v.dispatchTouchEvent(ev) } finally { ev.recycle() } }
        val glFeed = skinWeb == null || skinWeb?.visibility != android.view.View.VISIBLE
        log("pinchtest: start (feed=" + (if (glFeed) "GL" else "WebView") + "; web=" + (if (skinWeb == null) "none" else "present") + "; zoomBefore=" + "%.3f".format(skinCamScale) + "; spread " + x0.toInt() + ".." + x1.toInt() + ")")
        send(mk(1, android.view.MotionEvent.ACTION_DOWN, x0, x0, down))
        ui.postDelayed({ send(mk(2, android.view.MotionEvent.ACTION_POINTER_DOWN or (1 shl android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT), x0, x1, SystemClock.uptimeMillis())) }, 40)
        for (i in 1..16) {
            ui.postDelayed({
                val k = w * 0.012f * i
                send(mk(2, android.view.MotionEvent.ACTION_MOVE, (x0 - k).coerceAtLeast(0f), (x1 + k).coerceAtMost(w), SystemClock.uptimeMillis()))
            }, 40 + i * 16L)
        }
        val kEnd = w * 0.012f * 16f
        ui.postDelayed({ send(mk(2, android.view.MotionEvent.ACTION_POINTER_UP or (1 shl android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT), x0 - kEnd, x1 + kEnd, SystemClock.uptimeMillis())) }, 40 + 17 * 16L)
        ui.postDelayed({
            send(mk(2, android.view.MotionEvent.ACTION_UP, x0 - kEnd, x1 + kEnd, SystemClock.uptimeMillis()))
            log("pinchtest: end zoomAfter=" + "%.3f".format(skinCamScale) + " camDyModel=" + "%.1f".format(skinCamDyModel))
        }, 40 + 18 * 16L)
    }

    /**
     * --ei camstress 1：进房后自动跑 4s 的 60Hz 合成捏合，走**真实链路**（直接改 skinCamScale
     * 再调 applySkinCamera()，与 ScaleGestureDetector.onScale 完全同一条路），不依赖手指。
     * zoom 在 0.72..1.43 之间往返（2s 一个来回，4s 两个来回）。
     * 跑完打印：请求帧数/请求频率、实际下发次数（每秒）、单次下发耗时、掉帧（>20ms 的帧间隔）。
     */
    private fun startCamStress() {
        if (!inSkinship) { log("camstress: 不在房间，跳过"); return }
        val ch = android.view.Choreographer.getInstance()
        val startNs = System.nanoTime()
        val sendAtStart = camSendCount
        val intervals = ArrayList<Long>(512)
        val stage4 = IntArray(4)
        var frames = 0
        var lastFrameNs = 0L
        camStJsCount = 0L; camStJsSumUs = 0L; camStJsMinUs = Long.MAX_VALUE
        camStJsMaxUs = 0L; camStJsList = ArrayList<Long>(512)
        camStressActive = true
        log("camstress: start 4s @60Hz zoom 0.72..1.43 camms=" + camMinSendMs +
            " tier=" + skinTier + " bg=" + skinBgScale)
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!camStressActive) return
                val el = (frameTimeNanos - startNs) / 1_000_000.0
                if (el >= 4000.0) { finish(el); return }
                if (lastFrameNs != 0L) {
                    val iv = (frameTimeNanos - lastFrameNs) / 1_000_000L
                    if (intervals.size < 512) intervals.add(iv)
                }
                lastFrameNs = frameTimeNanos
                // 三角波：0→1→0（2s 一个来回）
                val p = ((el % 2000.0) / 1000.0)
                val tri = (if (p <= 1.0) p else 2.0 - p).toFloat()
                skinCamScale = 0.72f + tri * (1.43f - 0.72f)
                skinCamDyModel = (-392f + tri * (336f + 392f))   // 顺带把纵向也走一趟（真实捏合会带 focusY 变化）
                frames++
                stage4[(tri * 3.999f).toInt().coerceIn(0, 3)]++
                applySkinCamera()
                ch.postFrameCallback(this)
            }

            fun finish(el: Double) {
                camStressActive = false
                val sends = camSendCount - sendAtStart
                val sec = el / 1000.0
                val reqHz = frames / sec
                val ints = intervals.sorted()
                fun pct(p: Double): Long =
                    if (ints.isEmpty()) 0L else ints[((ints.size - 1) * p).toInt().coerceIn(0, ints.size - 1)]
                val jank = intervals.count { it > 20L }
                val avgJs = if (camStJsCount == 0L) 0.0 else camStJsSumUs.toDouble() / camStJsCount
                val jsP95 = if (camStJsList.isEmpty()) 0L else camStJsList.sorted()[((camStJsList.size - 1) * 0.95).toInt()]
                log("camstress: done " + String.format(Locale.US, "%.2f", sec) + "s" +
                    " frames=" + frames + " (" + String.format(Locale.US, "%.1f", reqHz) + "Hz)" +
                    " sends=" + sends + " (" + String.format(Locale.US, "%.1f", sends / sec) + "/s)" +
                    " camms=" + camMinSendMs)
                log("camstress: frameInt ms p50=" + pct(0.50) + " p95=" + pct(0.95) +
                    " max=" + (ints.lastOrNull() ?: 0L) + " janky(>20ms)=" + jank + "/" + intervals.size +
                    " (" + String.format(Locale.US, "%.1f", if (intervals.isEmpty()) 0.0 else jank * 100.0 / intervals.size) + "%)" +
                    " | zoomZone 0.72|1.0|1.2|1.43=" + stage4.joinToString(","))
                log("camstress: evalJs us n=" + camStJsCount + " min=" + camStJsMinUs +
                    " avg=" + String.format(Locale.US, "%.1f", avgJs) + " p95=" + jsP95 + " max=" + camStJsMaxUs +
                    " | finalScale=" + String.format(Locale.US, "%.3f", skinCamScale) +
                    " finalBg=" + String.format(Locale.US, "%.3f", skinBgScale))
            }
        }
        ch.postFrameCallback(cb)
    }

    private fun loadSkinLotJson(): org.json.JSONObject? {
        skinLotJson?.let { return it }
        val j = runCatching {
            org.json.JSONObject(assets.open("config/skinship_lot.psb.m.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        skinLotJson = j
        if (j == null) log("skinship: lot 读取失败")
        return j
    }

    private fun lotExec(weights: org.json.JSONArray?): Int {
        if (weights == null || weights.length() == 0) return -1
        var total = 0.0
        for (i in 0 until weights.length()) total += weights.optDouble(i, 0.0)
        if (total <= 0.0) return -1
        var r = Math.random() * total
        for (i in 0 until weights.length()) {
            r -= weights.optDouble(i, 0.0)
            if (r < 0.0) return i
        }
        return weights.length() - 1
    }

    /** PC spCosList：ag/ah/ai/al/am/an/ao 七套有 special 台词。 */
    private val SPECIAL_SUITS = setOf(6, 7, 8, 11, 12, 13, 14)

    private fun loadSkinMouthJson(): org.json.JSONObject? {
        skinMouthJson?.let { return it }
        val j = runCatching {
            org.json.JSONObject(assets.open("config/skinship_mouth.psb.m.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        skinMouthJson = j
        if (j == null) log("skinship: mouth 读取失败")
        return j
    }

    /** skinship_mouth[voice] 是逐帧 face_talk 值；压成 [0.29,0.77,...] 给页面。 */
    private fun mouthCsv(voice: String): String {
        if (voice.isEmpty()) return "[]"
        val a = loadSkinMouthJson()?.optJSONArray(voice) ?: return "[]"
        val sb = StringBuilder("[")
        for (i in 0 until a.length()) {
            if (i > 0) sb.append(',')
            sb.append(a.optDouble(i).toFloat())
        }
        sb.append(']')
        return sb.toString()
    }

    private fun suitIndex(): Int =
        skinSuit.getOrNull(1)?.let { (it - 'a').coerceIn(0, 14) } ?: 0

    /** PC lotReaction（override.nut:12184-12276）：common / special / normal 三路抽选 + tap/swipe 偏移。 */
    /** task-65 调试：在 skinship_text JSON 里按 voice 递归查找条目（--es fukivoice 用；绕过 lot 抽签） */
    private fun findFukiByVoice(j: org.json.JSONObject, voice: String): org.json.JSONObject? {
        for (k in j.keys()) {
            val v = j.opt(k)
            if (v is org.json.JSONArray) {
                for (i in 0 until v.length()) {
                    val o = v.optJSONObject(i) ?: continue
                    if (o.optString("voice", "") == voice) return o
                }
            } else if (v is org.json.JSONObject) {
                findFukiByVoice(v, voice)?.let { return it }
            }
        }
        return null
    }

    private fun showSkinshipFuki(zone: String, sx: Float, sy: Float, act: Int = 0) {
        val j = loadSkinTextJson() ?: return
        val lot = loadSkinLotJson()
        // 2026-11-12（EX248）：台词档位跟**当前好感度**（PC `lotReaction` 用的是 tempLikability，
        // 点三张脸 / 加好感都会即刻改变选词表），原来用进房时冻结的 skinTier ⇒ 点和不点一个样。
        val tier = renderer.skinshipAffectionValue().coerceIn(0, 2)
        val group = when (tier) { 0 -> "bad"; 1 -> "normal"; else -> "good" }
        val key = when (zone) {
            "head" -> "hit_head"
            "arm_l" -> "hit_arm_l"
            "arm_r" -> "hit_arm_r"
            "legs" -> "hit_legs"
            else -> "hit_body"
        }
        var e: org.json.JSONObject? = null
        var src = "normal"
        // task-65 调试（Lead）：--es fukivoice pmcl_003 / pmch_003 → 绕过 lot 抽签直接按 voice 选条目（@d40/多 diff 实测；zone/act 仍由 fukizone/触摸决定）
        val forceVoice = intent?.getStringExtra("fukivoice")?.takeIf { it.isNotEmpty() }
        if (forceVoice != null) {
            e = findFukiByVoice(j, forceVoice)
            if (e != null) {
                src = "debug-voice"
                log("skinship: fukivoice=" + forceVoice + " 强制选中（绕过 lot 抽签；text=" + e.optString("text", "").take(24) + "）")
            } else {
                log("skinship: fukivoice=" + forceVoice + " 未找到 → 回退正常抽签")
            }
        }
        if (e == null && lot != null) {
            val cmnW = lot.optJSONObject("tbl_cmn")?.optJSONArray(group)
            if (lotExec(cmnW) == 0) {
                src = "common"
                val common = j.optJSONObject("common")
                // PC 12206-12225：手臂走 common.arms（按 10 项权重抽）；其他部位先把权重表的
                // 3/6/7（手臂专用）剔掉，再按剩下 7 项权重抽 common.other。旧实现是均匀随机。
                val wTbl = lot.optJSONObject("common")?.optJSONArray(group)
                if (zone.startsWith("arm")) {
                    val arr = common?.optJSONArray("arms")
                    val li = lotExec(wTbl)
                    if (arr != null && li >= 0) e = arr.optJSONObject(li.coerceIn(0, arr.length() - 1))
                } else {
                    val arr = common?.optJSONArray("other")
                    val w2 = org.json.JSONArray()
                    if (wTbl != null) for (i in 0 until wTbl.length()) {
                        if (i == 3 || i == 6 || i == 7) continue
                        w2.put(wTbl.optDouble(i, 0.0))
                    }
                    val li = lotExec(w2)
                    if (arr != null && li >= 0) e = arr.optJSONObject(li.coerceIn(0, arr.length() - 1))
                }
            } else {
                val si = suitIndex()
                if (tier > 0 && si in SPECIAL_SUITS) {
                    val spW = lot.optJSONObject("tbl_sp")?.optJSONArray(group)
                    if (lotExec(spW) == 0) {
                        src = "special"
                        val arr = j.optJSONObject("special")?.optJSONArray(skinSuit)
                        if (arr != null && arr.length() > 0) e = arr.optJSONObject((Math.random() * arr.length()).toInt())
                    }
                }
                if (e == null) {
                    src = "normal"
                    val arr = j.optJSONObject(group)?.optJSONArray(key)
                    if (arr != null && arr.length() > 0) {
                        // PC：tap off=0、tier0 swipe off=2、tier1/2 swipe off=3；lot 上限 2 或 1。
                        val off = when { act == 0 -> 0; tier == 0 -> 2; else -> 3 }
                        // PC 12250-12258：_lotDiv 3000（3 选）/ 2000（2 选）—— 只有 bad 档、
                        // 或 normal 档 + swipe 才只给 2 个；good 档 tap 有 3 个候选。
                        val lotMax = if (tier == 0 || (tier == 1 && act == 1)) 1 else 2
                        val start = if (act == 0) 0 else minOf(off, arr.length() - 1)
                        val end = minOf(arr.length() - 1, start + lotMax)
                        val idx = if (end <= start) start else start + (Math.random() * (end - start + 1)).toInt()
                        e = arr.optJSONObject(idx.coerceIn(0, arr.length() - 1))
                    }
                }
            }
        }
        if (e == null) {
            // 没有 lot 表时的退路：老逻辑直接找 group/common
            for (g in listOf(group, "common")) {
                val o = j.optJSONObject(g) ?: continue
                val arr = o.optJSONArray(key) ?: o.optJSONArray(if (zone.startsWith("arm")) "arms" else "other")
                if (arr != null && arr.length() > 0) {
                    e = arr.optJSONObject((Math.random() * arr.length()).toInt()); break
                }
            }
        }
        val data = e ?: return
        val raw = data.optString("text", "")
        if (raw.isEmpty()) return
        val voice = data.optString("voice", "")
        val vfrm = data.optInt("vfrm", 0)
        val tlen = data.optInt("tlen", 0)
        // PC printText（12115）：fontSpd=(tlen+1)*24/vfrm px/帧 ⇒ 每字 = 16.67*vfrm/(tlen+1) ms，
        // 整句正好跟语音同长（旧实现固定 48ms/字，比语音快 4–5 倍）。
        val charMs = if (vfrm > 0 && tlen > 0) 16.67 * vfrm / (tlen + 1) else 120.0
        val ms = (charMs * (tlen + 1)).coerceIn(900.0, 20000.0).toInt()
        lastFukiVoice = voice
        val mouth = mouthCsv(voice)
        // 气泡：PC 是 motFuki(chara="fukidashi", fukiPos=(-76,128), opacity 207) + ExConsole(24pt, #9B9BF0)。
        // 角色在 WebView 里、永远压在 GL 之上 ⇒ 气泡只能画在页面层（外观/文字/速度照 PC 参数）。
        // EX186（③）：气泡改由原生 overlay 用游戏素材（pm_skinship/fukidashi）+ 自己的文字排版画；
        // 页面那套 CSS 气泡停用（旧版本保存在分支 ui/fuki-css）。仍需要 reactStart 让角色做反应。
        // EX250：标签不再删 —— 交给原生气泡解析 @m/@d/@o（表情/差分/动作）与 @s/@r（打字速度），
        // 逐字显示到标签位置时回调页面 __dyn.tag()，与 PC printText→playTimeline 同口径。
        // EX656（R2）：beginFlatFuki 必须在 showSkinshipFuki 之前入队（uioverlay=0 时首帧可能先触发 @m7@d13，
        // 晚入队的 stopTagsReset 会把刚播的 tag 清掉）；顺序 = begin(清旧 tag+reacting=1) → show → 首个 tag
        if (flatRoomActive()) renderer.beginFlatFuki()
        val text = renderer.showSkinshipFuki(raw, charMs.toLong())
        if (text.isEmpty()) {
            if (flatRoomActive()) renderer.endFlatReaction()
            return
        }
        renderer.setFukiMouthCsv(mouth)
        skinWeb?.evaluateJavascript(
            "window.__dyn && (__dyn.reactStart(), __dyn.fukiHide && __dyn.fukiHide())", null)
        log("skinship: fuki zone=" + zone + " act=" + act + " src=" + src + " " + group + "/" + key +
            " suit=" + skinSuit + " v=" + voice + " ms=" + ms + " charMs=" + "%.0f".format(charMs) +
            " mouth=" + (mouth.length - 2) + " text=" + text)
        if (voice.isNotEmpty()) {
            val g = voiceGen
            pool.execute { runCatching { playVoice(voice, null, "", g) } }
        }
        // PC kickFuki：isReaction = true；文字/语音结束后再等 ToStandbyWait(150 帧=2.5s) 才 endReaction。
        tagWebLogN = 0
        skinReacting = true
        skinReactEnd?.let { ui.removeCallbacks(it) }
        val voiceMs = if (vfrm > 0) vfrm * 16.67 else 3000.0
        // EX665 P1：按住 40f 收尾的"文本/语音结束"时点（fukiStat>=3 + 文本空 + 语音停 的近似：取 max(打字全长, 语音长)）
        skinFukiDoneAt = SystemClock.uptimeMillis() + maxOf(ms.toLong(), voiceMs.toLong())
        skinEndReactAt = 0L
        val end = Runnable {
            if (skinReacting) endSkinReaction("timeout")
        }
        skinReactEnd = end
        ui.postDelayed(end, (voiceMs + 2500.0).toLong())
    }

    /**
     * PC endReaction（override.nut:12063-12091）：清文本、停语音、复位表情时间线、回到待机。
     * 触摸事件进来时也会先调它（PC 11300：反应中按下 = 结束反应，不抽新台词）。
     */
    /**
     * EX665：人物起手 flick 阈值（PC PosSampler 14143-14184；R21 §5 口径）：
     * 设备宽度 cm 档 [10,16,20] → move 舞台 px = 10/5/4/4，swipe 舞台 px = 120/60/48/48。
     * R22 更正：PC PosSampler.mZoom = listOfsBase[0].zoom = ZoomDef[0] = **0.7**（10648 setZoom；Room 不是 1.0）；
     * checkDistance 用 mSqrMvDist*mZoom → 有效 modeFix 阈值 = moveDist×√0.7 = ×0.83666（idx0..3: 8.37/4.18/3.35/3.35 舞台 px）；
     * swipe(swDist) 不乘 zoom。modeFix 与松手 act 共用同一阈值（PC：release act = isModeFix）。
     * 例：emulator 2400×1080@~420dpi 宽 ~14.5cm → idx1：move 4.18 舞台 px（≈10.4 设备 px）、swipe 60 舞台 px。
     */
    private fun flickThresholds(): FloatArray {
        val dm = resources.displayMetrics
        val widthCm = 2.54f * view.width / dm.xdpi.coerceAtLeast(1f)
        val idx = when { widthCm < 10f -> 0; widthCm < 16f -> 1; widthCm < 20f -> 2; else -> 3 }
        val moveStage = floatArrayOf(10f, 5f, 4f, 4f)[idx] * 0.83666f
        val swStage = floatArrayOf(120f, 60f, 48f, 48f)[idx]
        return floatArrayOf(moveStage, swStage)
    }

    /** EX665：按住 300f（5s）且 modeFix → PC lotReaction(1) + swipe_release_effect + 让位拖尾 */
    private fun fireSkinHoldKick(zone: String, sx: Float, sy: Float) {
        skinHoldGen++
        skinHoldPending = false
        skinPetting = false
        renderer.stopSkinshipDragFx()
        renderer.startSkinshipSwipeFx(sx, sy)
        showSkinshipFuki(zone, sx, sy, 1)
    }

    private fun endSkinReaction(why: String) {
        if (!skinReacting) return
        skinReacting = false
        skinReactEnd?.let { ui.removeCallbacks(it) }
        skinReactEnd = null
        voiceGen++                       // 掐掉还在播的台词
        runCatching { AudioPlayer.stopVoice() }
        skinFukiDoneAt = 0L; skinEndReactAt = 0L
        try {
            renderer.hideSkinshipFuki()
            // EX656：flat 生效 → 清 tag 并把基础态复位（官方 endReact：stopTagTimelines + RESET_LABEL + loop + playPose）；legacy/回退仍发页面 reactEnd
            if (flatRoomActive()) renderer.endFlatReaction()
            skinWeb?.evaluateJavascript("window.__dyn && (__dyn.fuki(''), __dyn.reactEnd())", null)
        } catch (t: Throwable) { log("skinship: reactEnd js err " + t.message) }
        log("skinship: react end (" + why + ")")
    }

    /** 进房"显示代次"：退出/换屏会自增，作废在途的 ready 轮询 */
    private var skinEnterGen = 0

    /**
     * 等页面把角色构建完（`__native.ready()`）再显示 skinship 界面。
     * 等待期间**什么都不切**：从标题进来的就继续显示标题，否则就是黑屏；
     * ready 后房间 + 角色 + UI 同一帧出现（用户要求：宁可黑久点，也不要没有人物的界面）。
     * 最多等 ~6s（75×80ms），超时也进，避免卡死在标题。
     */
    private fun waitPageReadyThenEnter(gen: Int, tries: Int) {
        if (gen != skinEnterGen || !inSkinship) return
        if (!USE_WEBGL_CHARACTER) { enterRoomNow(gen); return }   // 已决定走 native 后备（--ei webfallback 1 或降级后）
        val w = skinWeb
        if (w == null) {
            // 18d-3：webdefer——隐藏 WebView 未创建（flat 原生）；flat 就绪即进房；flat 失败则按需创建 WebView 并加载（回退）
            if (webDefer && flatRoomOn && !flatRoomFallback) {
                if (renderer.flatRoomFailed()) {
                    log("flatroom: webdefer fallback → create WebView on demand (flat failed: " + renderer.flatRoomFailReason() + ")")
                    showSkinWeb(true, visible = false)
                    ui.postDelayed({ waitPageReadyThenEnter(gen, tries) }, 120)
                } else if (renderer.flatRoomLoaded() || tries >= 40) {
                    enterRoomNow(gen)
                } else {
                    ui.postDelayed({ waitPageReadyThenEnter(gen, tries + 1) }, 80)
                }
                return
            }
            fallbackSkinshipToNative("webview null"); return
        }
        try {
            w.evaluateJavascript("(window.__native && window.__native.ready && window.__native.ready()) ? 1 : 0") { r ->
                ui.post {
                    if (gen != skinEnterGen || !inSkinship) return@post
                    val flatOk = flatRoomOn && !flatRoomFallback && renderer.flatRoomLoaded()
                    if (r == "1" || flatOk) enterRoomNow(gen)
                    else if (tries >= 75) {
                        // 18d：flatroom 下角色由 flat 渲染，WebView 未 ready 不阻塞进房（也不降级/退出）
                        if (flatRoomOn && !flatRoomFallback) {
                            log("skinship: WebView not ready (flatroom → enter room with flat; WebView keeps loading in background)")
                            enterRoomNow(gen)
                        } else fallbackSkinshipToNative("ready timeout")
                    }
                    else ui.postDelayed({ waitPageReadyThenEnter(gen, tries + 1) }, 80)
                }
            }
        } catch (t: Throwable) { fallbackSkinshipToNative("ready probe exception") }
    }

    /** 真正的"进房"：关标题 → 画房间 → 显示角色 → 开始跑 UI 快照 */
    private fun enterRoomNow(gen: Int) {
        if (gen != skinEnterGen) return
        flatRoomReadyLogged = false
        // 淡出还没黑透就先等：否则切房间时黑幕从中间值（比如 0.5）重置成 1，看起来是"突然黑一下"
        if (!renderer.skinVeilOpaque()) { ui.postDelayed({ enterRoomNow(gen) }, 32); return }
        renderer.setTitle(null)
        renderer.clearScreen()
        renderer.setScreen("pm_skinship", "normal")
        renderer.setScreenParam(0)
        view.requestRender()
        log("skinship: pm_skinship/skinship_mode（アイラの部屋） page ready → 黑幕 + 30 帧淡出")
        // 顺序很重要（用户实测过"房间先亮一帧、黑幕才上来"）：
        // ① 先把黑幕立起来（GL 与 overlay 都画，GL 侧在同一帧盖住房间）
        renderer.startSkinEnterVeil()   // 内含 3 帧 hold，之后 30 帧淡出（PC 8.53/255 每帧）
        skinOverlay?.postInvalidateOnAnimation()
        // ② 两帧之后再切房间/显示角色 —— 这时黑幕已经在屏幕上，不会露出未遮盖的一帧
        ui.postDelayed({
            if (gen != skinEnterGen || !inSkinship) return@postDelayed
            renderer.setTitle(null)
            renderer.clearScreen()
            renderer.setScreen("pm_skinship", "normal")
            renderer.setScreenParam(0)
            view.requestRender()
            showSkinWeb(true)
            // 18d-1b：隐藏 WebView 页内档位同步 flatroom 当前档（fallback 时 WebView 显示正确 C/B/A 待機ポーズ）；仅 flatroom
            if (flatRoomOn && renderer.flatRoomSet()) try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.setTier && __dyn.setTier(" + renderer.flatRoomTierWanted() + ")", null) } catch (t: Throwable) {}
            if (flatRoomOn) ui.postDelayed({ checkFlatRoomFallback(0) }, 450)
            // Round6：--ei pinchtest 1——用真实双指 MotionEvent 序列 dispatch 到 GL view（GL 监听→共享 ScaleGestureDetector→applySkinCamera）
            if (intent?.getIntExtra("pinchtest", 0) == 1) ui.postDelayed({ runPinchTest() }, 3000)
            // Round5：skinTick 必须在 poll 之前起（webdefer 下 skinWeb==null；原先 ?: return@postDelayed 会跳过 skinTick → 气泡偏移 poll/重绘节拍不跑）
            ui.removeCallbacks(skinTick)
            ui.postDelayed(skinTick, 90)
            skinWeb?.let { w -> pollSkinWebBounds(w, 0) }
        }, 34)
    }

    /** S3-2（18a）：flatroom 状态检查/失败回退——flat 就绪则保持 WebView 隐藏；flat 失败则恢复 WebView 角色层并记录。 */
    private fun checkFlatRoomFallback(tries: Int) {
        if (!flatRoomOn || flatRoomFallback || !inSkinship) return
        if (renderer.flatRoomFailed()) {
            flatRoomFallback = true
            renderer.setSkinshipFxInPage((intent?.getIntExtra("uifx", 1) ?: 1) != 0)
            log("flatroom: flat init failed → fallback to WebView (reason=" + renderer.flatRoomFailReason() + ")")
            // EX656：回退 WebView → flat 侧 fuki tag/反应态清掉（后续标签/口型走页面 __dyn.tag/setVar）
            renderer.clearFlatTags("fallback")
            try {
                // 18d-3：webdefer 下 WebView 还没建 → 此时按需创建并加载（flatRoomFallback=true → webDeferActive()=false）
                if (skinWeb == null) showSkinWeb(true)
                skinWeb?.visibility = android.view.View.VISIBLE
                skinWeb?.bringToFront()
                skinOverlay?.bringToFront()
                skinWeb?.let { w -> ui.postDelayed({ if (inSkinship && flatRoomFallback) pollSkinWebBounds(w, 0) }, 500) }
            } catch (t: Throwable) { log("flatroom: fallback show web err " + t.message) }
            return
        }
        if (renderer.flatRoomSwitching()) {
            // 18d：换装/切档进行中（GL 线程重建场景）
            if (tries < 80) { ui.postDelayed({ checkFlatRoomFallback(tries + 1) }, 150); return }
        }
        if (!renderer.flatRoomLoaded() && tries < 40) {
            ui.postDelayed({ checkFlatRoomFallback(tries + 1) }, 150)
            return
        }
        if (!renderer.flatRoomLoaded()) {
            // 18e-opt（reviewer）：not-loaded 超时也回退 WebView（不再走 "WebView hidden"）
            flatRoomFallback = true
            renderer.setSkinshipFxInPage((intent?.getIntExtra("uifx", 1) ?: 1) != 0)
            log("flatroom: flat not loaded (timeout) → fallback to WebView")
            renderer.clearFlatTags("fallback")
            try {
                if (skinWeb == null) showSkinWeb(true)
                skinWeb?.visibility = android.view.View.VISIBLE
                skinWeb?.bringToFront()
                skinOverlay?.bringToFront()
                skinWeb?.let { w -> ui.postDelayed({ if (inSkinship && flatRoomFallback) pollSkinWebBounds(w, 0) }, 500) }
            } catch (t: Throwable) { log("flatroom: fallback show web err " + t.message) }
            return
        }
        if (!flatRoomReadyLogged) {
            flatRoomReadyLogged = true
            renderer.setSkinshipFxInPage(false)   // 18d-2a：星屑/圈走原生 overlay
            log("flatroom: flat ready → WebView hidden; GL room + flat character (code=" + renderer.flatRoomCode() + "); fx=overlay; modelTransform=flat")
        }
    }

    /**
     * Round5：overlay（面板/气泡/星屑/圈/帘子）+ 拖尾 Surface 的创建与前台化，与 WebView 创建解耦——
     * webdefer 不建 WebView 时也必须调用；幂等（退出再进/回退重建都复用同一对 View）。
     */
    private fun ensureSkinshipOverlayViews() {
        // EX655：口型 face_talk 的公共 sink（webdefer/dual-track/legacy/fallback 都要有）——
        // 原先只在建 WebView 的块里赋值 → webdefer 下 onFukiTalk=null → emitFukiTalk 早退 → flat 口型不动。
        // flatroom 生效 → 直接喂 flat（FlatEval @Volatile + 下一 tick 注入）；否则（legacy / 回退 WebView）发页面 setVar。
        renderer.onFukiTalk = { v ->
            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !renderer.flatRoomFailed()) {
                renderer.setFlatTalk(v)
            } else {
                if (talkWebLogN < 3) {
                    talkWebLogN++
                    log("skinship: talk → WebView setVar v=" + String.format(java.util.Locale.US, "%.2f", v) + " (#" + talkWebLogN + ")")
                }
                ui.post {
                    try {
                        skinWeb?.evaluateJavascript("window.__dyn&&__dyn.setVar&&__dyn.setVar('face_talk'," + v + ")", null)
                    } catch (_: Throwable) { }
                }
            }
        }
        // EX656：台词内联动作（@m 表情 / @d 差分 / @o 动作）的公共 sink —— 原先只在建 WebView 的块里赋值 →
        // webdefer 下 null → 标签只打 "fuki tag ..." 日志不生效。flatroom 生效 → flat 自己播（main 并行 / diff 叠加）；
        // 否则（legacy / 回退 WebView）发页面 __dyn.tag（与官方 index.html playFukiTag 同口径）。
        renderer.onSkinshipFukiTag = { type, idx ->
            if (flatRoomOn && !flatRoomFallback && renderer.flatRoomSet() && !renderer.flatRoomFailed()) {
                renderer.playFlatTag(type, idx)
            } else {
                if (tagWebLogN < 8) {
                    tagWebLogN++
                    log("skinship: tag → WebView __dyn.tag(" + type + "," + idx + ") (#" + tagWebLogN + ")")
                }
                ui.post {
                    try {
                        skinWeb?.evaluateJavascript("window.__dyn&&__dyn.tag('" + type + "'," + idx + ")", null)
                    } catch (_: Throwable) { }
                }
            }
        }
        if (!uiOverlayWanted) {
            // --ei uioverlay 0：退回 GL 画 UI（A/B 用；GL 层的 UI 会被角色挡住，属已知限制）
            if (renderer.skinUiOverlayEnabled()) {
                renderer.setSkinUiOverlay(false)
                log("skinship: overlay OFF（A/B 模式，UI 退回 GL）")
            }
            return
        }
        if (skinOverlay == null) {
            skinOverlay = SkinshipUiOverlay(this, renderer).also { it.barMask = barMaskWanted }
            renderer.setSkinUiOverlay(true)
            // 重绘由渲染器按"内容是否变化"驱动，不再每帧无条件 invalidate
            val ov0 = skinOverlay!!
            // EX252：overlay 改用 postInvalidate()（手势期间 animation frame 会被 Chrome 暂停 → 拖尾不重绘）
            renderer.setSkinUiInvalidator { ov0.postInvalidate() }
        }
        val ov = skinOverlay!!
        if (ov.parent == null) rootView.addView(ov, FrameLayout.LayoutParams(-1, -1))
        // EX660：退出房间时 GONE；重进/首次创建时恢复 VISIBLE（否则重进后脸/R/面板/fuki 全看不见）
        ov.visibility = android.view.View.VISIBLE
        ov.bringToFront()
        // EX254：拖尾独立 Surface（透明、不消费触摸），压在角色层之上
        if (skinDragFxView == null) {
            skinDragFxView = SkinshipDragFxView(this, renderer).also {
                rootView.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
        }
        skinDragFxView?.visibility = android.view.View.VISIBLE
        skinDragFxView?.bringToFront()
        renderer.preloadDragFxBitmaps()
    }

    private fun showSkinWeb(show: Boolean, visible: Boolean = true) {
        val web = skinWeb
        if (!USE_WEBGL_CHARACTER) { web?.visibility = android.view.View.GONE; return }
        if (!show) {
            web?.visibility = android.view.View.GONE
            return
        }
        // Round5：overlay/拖尾视图与 WebView 解耦——webdefer（flat 原生、不建 WebView）也要创建
        // （气泡/星屑/圈/换装面板/帘子/名字气泡都画在 SkinshipUiOverlay 上；原先只在建 WebView 的分支里创建 → webdefer 下全丢）
        ensureSkinshipOverlayViews()
        // 18d-3：webdefer——flat 生效且尚未失败时不创建/不加载 WebView（fallback 时 flatRoomFallback/flatRoomFailed 变化后再进来创建）
        if (web == null && webDeferActive()) {
            log("flatroom: webdefer → WebView 不创建/不加载（flat 原生；fallback 时按需创建加载）")
            return
        }
        // 首次触摸可能发生在 poll 之前；先按设备 density 置一个正确值（页面 bounds 是 CSS px）。
        skinWebDpr = resources.displayMetrics.density
        // 调试包开放 WebView 远程调试（chrome://inspect / adb 取 __dyn.state()），便于验收。
        try {
            if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                android.webkit.WebView.setWebContentsDebuggingEnabled(true)
        } catch (t: Throwable) {}
        if (web == null) {
            val w = android.webkit.WebView(this)
            w.setBackgroundColor(0x00000000)
            w.settings.javaScriptEnabled = true
            w.settings.mediaPlaybackRequiresUserGesture = false
            w.settings.allowFileAccess = true
            // 静态资产在 APK 内；不要每次重建 WebView 都清缓存/禁缓存（换装会重复读 18MB）
            w.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            w.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            // 透明度：WebView 默认白底，必须显式置空才能看到 GL 背景
            w.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            // 关键：不能用 file:// 载入 —— 页面里的 fetch 会被 CORS 拦掉
            // （Cross origin requests are only supported for protocol schemes: http, https...）。
            // 这里用 shouldInterceptRequest 把 https://appassets.local/ 映射到 assets，
            // 页面与数据同源，psb 也能正常 fetch。
            w.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(
                    v: android.webkit.WebView,
                    req: android.webkit.WebResourceRequest,
                ): android.webkit.WebResourceResponse? {
                    val u = req.url
                    if (u.host != "appassets.local") return null
                    val path = u.path?.trimStart('/') ?: return null
                    return try {
                        val mime = when {
                            path.endsWith(".html") -> "text/html"
                            path.endsWith(".js") -> "application/javascript"
                            path.endsWith(".json") -> "application/json"
                            // 图片必须给 image/*：<img> 拿到 octet-stream 会不显示（滑动特效的 fx/*.png 就踩过）
                            path.endsWith(".png") -> "image/png"
                            path.endsWith(".webp") -> "image/webp"
                            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
                            path.endsWith(".gif") -> "image/gif"
                            else -> "application/octet-stream"
                        }
                        android.webkit.WebResourceResponse(mime, "UTF-8", assets.open(path))
                    } catch (e: Throwable) {
                        AppLog.w("PMEmote", "asset miss: " + path)
                        null
                    }
                }

                // 2026-11-10：用户报过一次「从主菜单进房间显示不支持」但随后无法复现。
                // 页面加载失败/渲染进程被杀以前是**静默**的（只有一片空白），这里补上诊断 + 一次自愈重载：
                //  · onReceivedError → 记日志；主文档出错时自动 reload 一次（15s 内不重复）
                //  · onRenderProcessGone → 记日志并请求重建 WebView（否则永远白屏）
                private var lastReloadAt = 0L

                override fun onReceivedError(
                    v: android.webkit.WebView,
                    req: android.webkit.WebResourceRequest,
                    err: android.webkit.WebResourceError,
                ) {
                    val d = err.description?.toString() ?: ""
                    log("skinship: web 资源加载失败 " + req.url + " code=" + err.errorCode + " " + d)
                    if (req.isForMainFrame) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastReloadAt > 15000L) {
                            lastReloadAt = now
                            log("skinship: 主文档加载失败 → 自动重载一次")
                            v.postDelayed({ if (inSkinship && skinWeb === v) v.reload() }, 400)
                        } else {
                            // 15s 内第二次主文档失败：不再无限重载，切 native 后备（审查项 5）
                            v.post { if (inSkinship && skinWeb === v) fallbackSkinshipToNative("main frame error") }
                        }
                    }
                }

                override fun onRenderProcessGone(
                    v: android.webkit.WebView,
                    detail: android.webkit.RenderProcessGoneDetail?,
                ): Boolean {
                    log("skinship: 渲染进程丢失 didCrash=" + (detail?.didCrash() ?: false) + " → 降级 native 后备")
                    v.post { if (inSkinship && skinWeb === v) fallbackSkinshipToNative("render process gone") }
                    return true
                }
            }
            w.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage?): Boolean {
                    msg?.let { AppLog.i("PMEmote", "web: " + it.message()) }
                    if (msg?.message() == "curtain:se") ui.post { extraSe("curtain", "page curtain hide") }
                    return true
                }
            }
            // 好感度档位：与 PC 一致（isla>=21 良い(A) / >=8 普通(B) / 否则 悪い(C)），
            // --ei like N 可强制。档位决定待机姿势组（好感度A/B/C待機ポーズ0N）。
            val advW = inSkinshipFromAdv   // EX668 ①：legacy 也按入口来源（fromAdv=槽位 / !fromAdv=系统位）
            val likeNow = skinLikabilityNow(advW)
            val forcedTier = intent?.getIntExtra("like", -1) ?: -1
            // 好感度档位（isla 决定：解锁到哪一档 / 刻度点 / 能点到哪张脸）
            val hasSave2 = hasSkinLikability(advW)
            val tierNow = when {
                forcedTier in 0..2 -> forcedTier
                !advW -> 0   // EX668 ①-B：菜单/标题进房上限也 0（只有 C 脸）
                !hasSave2 -> 0
                likeNow >= 21 -> 2
                likeNow >= 8 -> 1
                else -> 0
            }
            skinTier = tierNow
            // 人物姿势**从最低档起步**（好感度C），点脸再由 __dyn.setTier 抬上去
            val poseTier = 0
            // --es webparams "&hidpi=0&mesh=1"：调试用，覆盖页面的渲染分辨率/网格细分（真机 A/B 测用）
            val webParams = intent?.getStringExtra("webparams") ?: ""
            // 2026-11-04：默认走原版 4 件（ems4/，引擎自己装配，脸随头俯仰）。
            // 合并包 merge_full.psb 已移出 APK；桌面 A/B 用 work/merge_full + ?model=（不再随包）。
            w.loadUrl("https://appassets.local/webgl/index.html?s=" + skinFrameS + "&dx=0&dy=" + skinFrameDy +
                "&loop=1&pf=0&blink=0&rot=1" + webParams + "&tier=" + poseTier +
                "&pl=" + skinPreloadLimit() + "&cb=" + System.currentTimeMillis())
            log("skinship: webgl poseTier=" + poseTier + " affectionTier=" + tierNow + " (isla=" + likeNow + ")")
            // 全屏透明 WebView 会把触摸全吃掉（2026-11-03 实测：点 R 后 logcat 无 tap 日志、换装也打不开）。
            // 原样转给下面的 GLSurfaceView —— 房间的 R/L、换装 15 格、close 都挂在它的 OnTouchListener 上。
            // 角色区不在这里拦：交给 tapAt 判（tapAt 里再按包围盒转回页面，见 skinshipCharacterZone）。
            // 双指缩放：PC 的 ZoomDef 0.70 / ZoomMin 0.505 / ZoomMax 1.07（比例 0.72..1.53）。
            // 页面 __dyn.zoom 负责 clamp；这里只把 scaleFactor 递过去。
            // Round6：共享 ScaleGestureDetector（ensureScaleDetector）——WebView 可见时由这里喂；webdefer 时由 GL 触摸层喂
            val scaleDetector = ensureScaleDetector()
            w.setOnTouchListener { _, e ->
                // 2026-11-12（EX247，用户要求）：**说话期间禁止移动** —— 顶部 WebView 渲染层在
                // "人物被拖动 + 文字逐字刷新"同时进行时很容易崩（整层白/黑）。MOVE 与多指事件在这里吃掉，
                // 下面的 GLSurfaceView 也不会收到（本层负责转发）。
                if (renderer.skinshipFukiShowing() &&
                    (e.actionMasked == android.view.MotionEvent.ACTION_MOVE ||
                     e.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN ||
                     e.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP)) {
                    return@setOnTouchListener true
                }
                scaleDetector.onTouchEvent(e)
                // 2026-11-09（实机交叉检查 A/B/C）：这里一旦在 DOWN 命中退出键就 `return true`，
                // 事件**不会**再 dispatch 给 GLSurfaceView —— GL 那层的 skinDownOnClose / downX / downY
                // 全是旧值，MOVE 一到就 `drag start`；UP 又被 closeHolding 分支吞掉，skinDragging 卡在 true、
                // skinDragLastX/Y 停在退出键位置 ⇒ 下一次拖动用旧基准，一次算出 510px 的位移（人物瞬移）。
                // 处理：所有手势状态的复位都放到**最前面**（早退也躲不掉），并且新 DOWN 一定清 skinDragging。
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        // EX661：长按退出已触发（closeSkinship 置 swallowUp）→ 吃掉这次 UP：不转 GL/页面，避免松手在标题落到 ISLA 徽章又进房
                        if (swallowUp) {
                            swallowUp = false
                            roomTouchActive = false
                            skinDownOnUi = false
                            pinchLatch = false
                            pinchLatchLogged = false
                            skinDragRebase = true
                            return@setOnTouchListener true
                        }
                        roomTouchActive = false
                        skinDownOnUi = false
                        pinchLatch = false
                        pinchLatchLogged = false
                        skinDragRebase = true
                        // ⚠️ 2026-11-11（EX241）：这里**不能**清 skinTouchZone / skinDragging —— 本层在上面，
                        // UP 先到这里、再 dispatchTouchEvent 给 GL；提前清掉会让 GL 侧读到 null/false，
                        // 「同区松手 → 抽台词」与「拖动收尾」整段被跳过（EX253 实测：拖动松手后又抽了一句）。
                        // 清空统一挪到 dispatch 之后。
                    }
                    android.view.MotionEvent.ACTION_DOWN -> {
                        // EX661：新 DOWN 清 stale swallowUp；房间手势开始（WebView 可见=legacy/回退）
                        swallowUp = false
                        if (inSkinship && renderer.skinshipOpen()) roomTouchActive = true
                        skinDragging = false
                        skinDragRebase = true
                    }
                }
                // 2026-11-09（用户给的可复现现象：按住 A → 再按 B → 松开 A → 人物动一下）：
                // 第二根手指按下 / 抬起时，`e.x/e.y` 指向的“主指针”会换人，而 downX/downY、
                // skinDragLastX/Y 还停在上一个指针的位置 ⇒ 剩下的那根手指一有 MOVE，位移差就是
                // 两根手指之间的距离，一次性套到角色身上。这里：多指期间闩住拖动 + 重置基准。
                if (e.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN) {
                    pinchLatch = true
                    skinDragging = false
                    skinPetting = false
                    skinOnChar = false
                    renderer.stopSkinshipDragFx()
                    skinDragRebase = true     // 下一帧 MOVE 先重建基准、不算位移
                    skinTouchInvalid = true   // 这次触摸不再参与 tap/swipe（N-2）
                    skinTouchZone = null
                    skinHoldGen++
                    downX = e.x; downY = e.y
                } else if (e.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP) {
                    skinDragging = false
                    // 2026-11-09（交叉检查 P-1）：页面 flick 的 base 是第一根手指按下的点。
                    // 换手后（只剩一根手指）必须重立基准，否则剩下的手指每个 MOVE 都以旧 base 算，
                    // 满量程的 flick 变形会一直挂着 —— 也就是“撤掉一根手指，人物扭一下”。
                    if (e.pointerCount == 2 && !skinDownOnUi) {
                        try {
                            skinWeb?.evaluateJavascript("window.__dyn && __dyn.pointer && __dyn.pointer('cancel',0,0)", null)
                            val d = if (skinWebDpr > 0f) skinWebDpr else resources.displayMetrics.density
                            skinWeb?.evaluateJavascript("window.__dyn && __dyn.pointer && __dyn.pointer('down'," +
                                (e.x / d) + "," + (e.y / d) + ")", null)
                        } catch (t: Throwable) {}
                    }
                    // ⚠ POINTER_UP 的 e.x/e.y 是 index 0 的指针，可能正是**抬起**的那根，
                    // 拿它当基准就会把两指间距套给角色。所以不当场取坐标，只打标记，
                    // 让下一帧 MOVE（此时主指针已是剩下的那根）重新建立基准。
                    skinDragRebase = true
                    downX = e.x; downY = e.y
                }
                // 左下角退出：700ms 长按；短按/滑动不退出。
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN && e.pointerCount == 1) {
                    // 2026-11-09（交叉检查 C-1）：这里原来用**拉伸**映射，而 tapAt 用 screenToStage（letterbox）。
                    // 2000×1200 上两者 y 差 15.6 舞台 px ⇒ 命中 R/L/退出键/15 格会判错行。统一成 screenToStage。
                    val sp = renderer.screenToStage(e.x, e.y)
                    val sx = sp[0]
                    val sy = sp[1]
                    // 2026-11-09（交叉检查）：按在房间 UI 上时别把这次按下转成页面 フリック
                    // （以前每按一次 L/R 都会顺手让角色抖一下：日志 flick down ... body）
                    // 换装面板开/合动画期间也整段吞掉（用户要求：面板里不许拖/不许跟手）
                    skinDownOnUi = renderer.skinshipCostumeBusy() ||
                        (renderer.skinshipOpen() && renderer.skinshipHit(sx, sy) != null)
                    skinTouchInvalid = false
                    skinDragRebase = true
                    // 2026-11-10（用户）：星屑是**每次点击都有**的，非 UI 按下也要出；和 touch_effect 的圈一起播。
                    if (!skinDownOnUi && renderer.skinshipOpen()) {
                        renderer.startSkinshipTouchFx(sx, sy)
                    }
                    if (renderer.skinshipCloseHit(sx, sy)) {
                        closeHolding = true
                        renderer.startSkinshipClose()
                        // 进度环由 GL 用数据素材（ringmr/レイヤ1 + 子层细线弧）画，页面 SVG 已废弃
                        val r = Runnable {
                            if (closeHolding && inSkinship && !skinClosing) {
                                closeHolding = false
                                skinClosing = true
                                extraSe("cancel", "skinship close hold complete")
                                // 环走满 → 按钮闪一下（close_button/decide，13 帧 ≈ 217ms）
                                renderer.startSkinshipCloseDecide()
                                view.requestRender()
                                // --ei decidedbg 1：停在闪光帧（不退出），供截图排查"方框"
                                // PC decide 13f ≈ 217ms（EX-PC-align：260→217）
                                if (!closeDecideDbg) ui.postDelayed({ if (inSkinship) closeSkinship() }, 217)
                                log("skinship: close hold complete" + (if (closeDecideDbg) " [decidedbg：停在 decide]" else ""))
                            }
                        }
                        closeHoldRunnable = r
                        // on 103 帧 ≈ 1.72s；1800ms 正好回到起点后退出。
                        // --ei closeholdms 可拉长（验收截图用，默认仍是 1800）。
                        ui.postDelayed(r, closeHoldMs)
                        return@setOnTouchListener true
                    }
                }
                if ((e.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) && closeHolding) {
                    closeHolding = false
                    closeHoldRunnable?.let { ui.removeCallbacks(it) }
                    closeHoldRunnable = null
                    // 环由 GL 用数据素材画（stencil 掩膜），页面 SVG 已废弃
                    renderer.cancelSkinshipClose()
                    return@setOnTouchListener true
                }

                // EX224：页面 DOM 版星屑（`__dyn.stars`）已停用 —— 星屑和圈都由上面的
                // `startSkinshipTouchFx` 在原生 overlay 上画（overlay 比 WebView 高一层，
                // 页面的 div 星屑反而会被角色挡住/和 overlay 那份重影）。`__dyn.stars` 接口保留给调试。
                // 2026-11-04：除了把事件转给 GL（R/L、换装格、close），还要把 down/move/up 转给页面 —
                // PC 的 フリック 跟手（override.nut:11916-11978）靠 move 事件算方向和强度。
                // 页面自己用 __native.bounds() 判定"按在角色上"，按在 UI 上不会开始跟踪。
                val ph = when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> "down"
                    android.view.MotionEvent.ACTION_MOVE -> "move"
                    android.view.MotionEvent.ACTION_UP -> "up"
                    android.view.MotionEvent.ACTION_CANCEL -> "cancel"
                    else -> null
                }
                // 双指缩放期间不要把第二根手指当成 フリック 的 move；单指才转给页面。
                // 2026-11-09（⑥）：退出键按住期间**也不转** —— 之前这条没隔离，页面会在退出键上
                // 起一次 flick 跟踪，松手/AI 复位那一下就是用户看到的"人物瞬移"来源之一。
                if (ph != null && e.pointerCount <= 1 && !closeHolding && !skinDownOnUi) {
                    val d = if (skinWebDpr > 0f) skinWebDpr else resources.displayMetrics.density
                    val nowMs = System.currentTimeMillis()
                    if (ph != "move" || nowMs - lastSkinPointerAt >= 16L) {
                        if (ph == "move") lastSkinPointerAt = nowMs
                        try {
                            w.evaluateJavascript(
                                "window.__dyn&&__dyn.pointer('" + ph + "'," + (e.x / d) + "," + (e.y / d) + ")",
                                null
                            )
                        } catch (t: Throwable) {
                            log("skinship: pointer js err " + t.message)
                        }
                    }
                }

                if (e.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    skinDownOnUi = false
                    // 「所有手指都离开」才解锁拖动（ACTION_UP 时 pointerCount 已含将要抬起的那根）
                    pinchLatch = false
                    pinchLatchLogged = false
                }
                view.dispatchTouchEvent(e)
                // EX241：UP/CANCEL 的清理**放在转发之后**（GL 层要先读到 skinTouchZone）
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    skinTouchZone = null
                    skinDragging = false
                    skinHoldGen++
                }
                true
            }
            rootView.addView(w, FrameLayout.LayoutParams(-1, -1))
            // EX149：面板类 UI 交给叠在 WebView 之上的 Canvas 层（GL 在 SurfaceView 里，永远在窗口之下）
            ensureSkinshipOverlayViews()
            skinWeb = w
            // EX227：星屑由页面画（角色同一层才能加法）。参数直接用数据的 prt，页面按 21 帧时间轴跑。
            renderer.onSkinshipStarFx = { sx, sy, n, vmin, zmin, zmax, life, opa, zoomVel, spread ->
                try {
                    w.evaluateJavascript("window.__dyn&&__dyn.starFx(" + sx + "," + sy + "," + n + "," +
                        vmin + "," + zmin + "," + zmax + "," + life + "," + opa + "," + zoomVel + "," + spread + ")", null)
                } catch (t: Throwable) { log("skinship: starFx js err " + t.message) }
            }
            // EX252：拖动拖尾 → 页面 #fx 加法层（ring_2 / ring_flash_base）
            renderer.onSkinshipDragFx = { sx, sy, kind ->
                try {
                    w.evaluateJavascript("window.__dyn&&__dyn.dragFx(" + sx + "," + sy + "," + kind + ")", null)
                } catch (t: Throwable) { log("skinship: dragFx js err " + t.message) }
            }
            // EX250/EX656：台词内联动作 onSkinshipFukiTag 已移到公共路径 ensureSkinshipOverlayViews()（flat/legacy 共用）
            log("skinship: webgl 引擎启动（官方 E-mote 3.9）")
        }
        // 复用分支（退出再进）也必须重扫：原来只在创建时 poll 一次，重进/换姿势后命中矩形是旧的。
        val shown = skinWeb
        // S3-2（18a）：flatroom 下隐藏 WebView 角色层（flat 失败回退后才恢复显示）
        val showWeb = visible && !(flatRoomOn && !flatRoomFallback)
        shown?.visibility = if (showWeb) android.view.View.VISIBLE else android.view.View.INVISIBLE
        shown?.bringToFront()
        // 每次进房 skinWeb 都会 bringToFront（顶到最上层），overlay 必须跟着再顶上去
        if (shown != null) skinOverlay?.bringToFront()
        if (shown != null) pollSkinWebBounds(shown, 0)
    }

    /**
     * 页面就绪后取一次角色包围盒（CSS px），换成舞台坐标交给渲染器 ——
     * web 模式下 `skinshipCharRect()` 没有 PNG 也没有几何帧，只能靠它做命中。
     */
    /**
     * 18d：flatroom 换装帘——按 flat 自身切换完成判定（GL 线程重建 bundle/场景），不等隐藏 WebView 的套件加载（15 套会太慢）；
     * 失败（新套加载失败且旧套恢复失败 → flatRoomFailed）→ checkFlatRoomFallback 回退 WebView。
     */
    private fun watchFlatSuitSwitch(code: String, requestedCode: String) {
        // EX665 口型：换装 → face_talk=0 必发（PC 换装结束反应/停语音；帘子盖住前先收口型）
        renderer.stopFukiTalk("costume switch")
        // EX-PC-align（PC changeCostume case0 11590-11593）：换装开始对当前 diffVal（loop + 最新 tag diff）334ms fadeOut；
        // 换套后新 eval 从 0 开始 + 500ms 淡入（PC updateCurMot _playTimeline(diffVal,1,500)；在 FlatEmoteRenderer.applySwitch 里做）。
        renderer.setFlatDiffWeight(0f, 334L)
        // task-43（用户：帘子出现卡顿、卡完像突变；平板日志实证 show 期间 GL 切套重建 194ms 把 show 帧堵住：t≈1 停 200ms 跳 t≈7）：
        // PC 是 show 20f 播完（帘子全盖住）→ destructor/create → hide。新流程：
        //   阶段0 只播 show（不切模型 → GL 空闲，show 帧平滑）；等 curtainProg=1（或超时）→
        //   阶段1 setFlatRoomCode 发起 switch（帘子保持全屏 = PC create；期间 GL 忙但画面=全屏 0059 静态，无可见卡顿）→
        //   阶段2 switch 完成 hold 33ms（PC create+1f）→ setSkinshipChanging(false)（hide 350）+ SE + 500 淡入 + 圆圈消失。
        val t0 = SystemClock.uptimeMillis()
        // EX668 ③（R30 C）：换套开始 → 取消 pending 的 name 延迟显示（防止 hide 后 bt_circle 回现）；确认时已 same=true
        skinNameShowRunnable?.let { ui.removeCallbacks(it) }
        skinNameShowRunnable = null
        renderer.setSkinshipChanging(true)
        log("flatroom: curtain show start (switch deferred until show full; PC show→create→hide) code=" + code)
        // EX668 ②a（用户：帘子下拉的时候就开始读取）：show 期间 worker 预读新套 FlatBundle（inflate/JSON/model，~112ms），不碰 GL/不阻塞 show；
        // show 满后 switch 只做 GL 侧（纹理 decode/upload+eval+首帧）→ 全屏停目标 80–110ms；失败/取消走原同步 load 或 discard。
        val preCode = if (suitPrefetchOn && !flatRoomFallback && renderer.flatRoomSet() && requestedCode != renderer.flatRoomCode()) requestedCode else ""
        if (preCode.isNotEmpty()) {
            pool.execute { runCatching { renderer.preloadFlatCode(preCode) }.onFailure { log("flatroom: preload err " + it.message) } }
            log("flatroom: preload requested " + preCode + " at show start (worker; show 期不碰 GL)")
        }
        var switchRequested = false
        var tries = 0
        val run = object : Runnable {
            override fun run() {
                if (!inSkinship) { renderer.setSkinshipChanging(false); return }
                if (flatRoomFallback || !renderer.flatRoomSet()) {
                    // R16：show 期间 flat 失效/回退 → 隐藏 WebView 还没收到 changeSuit → 补发（fallback 仍能收到新套）
                    try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.changeSuit('" + code + "')", null) } catch (t: Throwable) {}
                    renderer.setSkinshipChanging(false); return
                }
                if (!switchRequested) {
                    // 阶段 0：只播 show（不切模型，GL 空闲 → show 帧平滑）；等帘子播满（curtainProg=1，全屏盖住）再发起 switch
                    val full = renderer.skinshipCurtainFull()
                    val elapsed = SystemClock.uptimeMillis() - t0
                    val maxWait = if (renderer.curtainSlowOn()) 6000L else 900L
                    // EX667 ②：轮询 20→10→5ms（show 播满检测更紧；不提前切 show → 不回到 v3 卡顿）
                    if (!full && elapsed < maxWait) { ui.postDelayed(this, 5); return }
                    switchRequested = true
                    tries = 0
                    log("flatroom: curtain show done (elapsed=" + elapsed + "ms; full=" + (if (full) 1 else 0) + ") → request switch code=" + requestedCode)
                    // R16：隐藏 WebView changeSuit 延后到 show 播满/switch 同拍（show 期间不后台加载新套抢 CPU/IO）。
                    // EX667 ②：再延到 switch 完成（见下 suit switch done）→ 避免 hidden WebView 换套与 flat switch 抢 CPU（R28 §2）；
                    // 失败/回退路径在对应分支补发。skinWeb==null 无副作用。
                    renderer.setFlatRoomCode(requestedCode)
                    ui.postDelayed(this, 5)   // EX667 ②：switch 完成轮询 30→10→5ms（suit switch done 更早）
                    return
                }
                val switching = renderer.flatRoomSwitching()
                val loaded = renderer.flatRoomLoaded()
                val failed = renderer.flatRoomFailed()
                tries++
                if (switching || (!loaded && !failed && tries < 120)) {
                    ui.postDelayed(this, 5)   // EX667 ②：30→10→5ms
                    return
                }
                if (failed) {
                    // EX667 ②：switch 失败/回退 → 先把新套码补发给 hidden WebView（fallback 后页面接手新套），再复位帘子
                    try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.changeSuit('" + code + "')", null) } catch (t: Throwable) {}
                    // 回退路径：帘子立即复位（fallback 后 WebView 接管），不做 hold
                    renderer.setSkinshipChanging(false)
                    view.requestRender()
                    log("flatroom: suit switch FAIL code=" + code + " after " + tries + " polls: " + renderer.flatRoomFailReason())
                    log("flatroom: curtain reset (fallback; elapsed=" + (SystemClock.uptimeMillis() - t0) + "ms)")
                    checkFlatRoomFallback(0)
                } else {
                    val note = switchFailNote(code)
                    val curCode = renderer.flatRoomCode()
                    if (note.isNotEmpty() && curCode.isNotEmpty()) {
                        // 18d-1b：新套失败已回滚旧套 → 隐藏 WebView 也切回旧套（双轨一致，fallback 不错套）
                        try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.changeSuit('" + curCode + "')", null) } catch (t: Throwable) {}
                        log("flatroom: suit FAIL restored code=" + curCode + " → hidden WebView changeSuit(" + curCode + ") 重发")
                    }
                    // 即时日志（accept 脚本等它；此时帘子仍在落下/保持中）
                    log("flatroom: suit switch done code=" + code + " current=" + curCode + " after " + tries + " polls (" + (tries * 5) + "ms)" +
                        (if (note.isNotEmpty()) " note=" + note else ""))
                    // EX667 ②：flat switch 已完成（不再抢 CPU）→ 此时才让 hidden WebView 换新套（失败回滚 note 分支已在上面发过 curCode）
                    if (note.isEmpty()) {
                        try { skinWeb?.evaluateJavascript("window.__dyn && __dyn.changeSuit('" + code + "')", null); log("flatroom: hidden WebView changeSuit(" + code + ") sent after switch done (deferred; avoids switch CPU contention)") } catch (t: Throwable) { log("flatroom: hidden WebView changeSuit err " + t.message) }
                    }
                    // EX667 ②：hold 33→16 后实测平板全屏停仍 234ms（>220）→ 改为 switch done 即 hide：
                    // flat switch 已含 create（load+eval+tex≈190ms）；hide 起点 = switch 完成后下一 GL 帧（=PC case3: create 后下一帧；新场景首帧与 hide t=0 同拍，帘子仍全屏）。
                    // 全屏停 ≈ 请求帧(~16)+switch(190)+检测(≤5) ≈ 210ms（switch>170 允许 ≤220；记录）。
                    log("flatroom: curtain hold 0ms (hide 起点=switch 后下一 GL 帧=PC case3; switch 已含 create; switch done at " + (SystemClock.uptimeMillis() - t0) + "ms)")
                    val hideNow = Runnable {
                        if (!inSkinship) { renderer.setSkinshipChanging(false); return@Runnable }
                        // EX665 ⑦（PC mode 3 = show+hold+hide）：hide 期间仍冻结轮换（skinChanging=true），hide done(~350ms) 后才解除+resume；
                        // 旧：hide start 就 setSkinshipChanging(false) → 比 PC 早 ~350ms resume（r48a: hide start 32.217 → resumed 32.220）
                        ui.postDelayed({
                            if (inSkinship) {
                                renderer.setSkinshipChanging(false)
                                log("flatroom: curtain hide done (~350ms) → setSkinshipChanging(false) / pose freeze released → standby resume (PC mode 3 ends after hide)")
                            }
                        }, 350L)
                        // EX668 ②b（用户：PC 确认按钮在帘子开始上升的一瞬间消失）：hide start 即切帘子目标 0（开始上升）；
                        // skinChanging/poseFreeze 仍保持到 hide done(+350ms)。确认钮=名字气泡 bt_circle：hide start 置 same → 过滤（与 curtain hide t=0 同拍）。
                        renderer.setSkinshipCurtain(false)
                        // task-42：换套完成（帘子收起）→ 选中==当前套 → 确认圆圈消失（PC updateCurMot param=0；气泡继续留到 2.6s）
                        // R16：失败回滚（note 非空：新套失败已回滚旧套）不置 same → 保持圆圈（若已有）
                        if (note.isEmpty()) {
                            renderer.setSkinshipUniformSameSuit()
                            log("confirm btn hide at hide start (setSkinshipUniformSameSuit; same tick as curtain hide t=0; PC updateCurMot param=0)")
                        } else log("flatroom: suit rollback note=" + note + " → 不置 same（圆圈保留）")
                        view.requestRender()
                        log("flatroom: curtain hide start (elapsed=" + (SystemClock.uptimeMillis() - t0) + "ms; curtain rises now 350ms; skinChanging/poseFreeze until hide done)")
                        // EX-PC-align（R13）：新 loop 的 500ms 淡入起点放在 hide 起点（PC 是 updateCurMot 在换套时 blend 500；flat applySwitch 偏早 → 移到 hide/cut）
                        renderer.setFlatDiffWeight(1f, 500L)
                        // EX655 P2-1：帘子收起 SE —— 与 legacy 页面 console curtain:se → extraSe("curtain","page curtain hide") 同一 sound id；
                        // 只在正常 hide 起点触发（flat 失败/回退不触发，与 legacy 回退行为一致）
                        extraSe("curtain", "flat curtain hide")
                    }
                    hideNow.run()
                }
            }
        }
        ui.postDelayed(run, 5)   // EX667 ②：首次轮询 40→10→5ms（show 播满检测更紧）
    }
    private fun switchFailNote(code: String): String {
        val s = renderer.flatRoomSwitchFail()
        return if (s.isNotEmpty()) s else ""
    }

    /** 换装帘期间：轮询页面的 suitBusy，结束才恢复面板 */
    private fun watchSuitBusy() {
        val w = skinWeb ?: return
        suitBusyPoll?.let { ui.removeCallbacks(it) }
        renderer.setSkinshipChanging(true)
        // EX165：帘子改由 overlay 画（在角色之上、面板之下）⇒ 页面角色**不用再藏**，删掉 setCharHidden
        var tries = 0
        val run = object : Runnable {
            override fun run() {
                // 2026-11-09（交叉检查·确定 1）：换装途中长按退出 ⇒ destroySkinWeb 之后这个轮询还会打一次
                // evaluateJavascript 到已销毁的 WebView（UI 线程、未捕获）⇒ 直接崩；就算不崩，回调不来
                // 也会让 skinChanging 永远停在 true（重进房后帘子盖满、R/L 变灰）。这里加会话校验 + try。
                if (!inSkinship || skinWeb !== w) { renderer.setSkinshipChanging(false); renderer.setSkinshipUniformSameSuit(); suitBusyPoll = null; return }
                try {
                w.evaluateJavascript(
                    "(window.__native && window.__native.suitBusy) ? window.__native.suitBusy() : false"
                ) { js ->
                    val busy = js != null && js.contains("true")
                    tries++
                    if (busy && tries < 180) {
                        ui.postDelayed(this, 100)
                    } else {
                        renderer.setSkinshipChanging(false)
                        // task-42：suitBusy=false（换套完成）→ 选中==当前套 → 确认圆圈消失（PC updateCurMot param=0；气泡可留）
                        renderer.setSkinshipUniformSameSuit()
                        view.requestRender()
                        log("skinship: curtain " + (if (busy) "timeout" else "done") + " after " + tries + " polls")
                        // 2026-11-09：换模型改了 coord/scale ⇒ 命中的模型变换要重取，否则拖完/换完点不到
                        ui.postDelayed({ if (inSkinship) pollSkinWebBounds(w, 0) }, 200)
                    }
                }
                } catch (t: Throwable) {
                    renderer.setSkinshipChanging(false)
                    suitBusyPoll = null
                    log("skinship: suitBusy poll stopped (" + (t.javaClass.simpleName) + ")")
                }
            }
        }
        suitBusyPoll = run
        ui.postDelayed(run, 120)
    }

    private fun pollSkinWebBounds(w: android.webkit.WebView, tries: Int, gen: Int = skinSessionGen) {
        if (!USE_WEBGL_CHARACTER) return   // 已降级 native 后备，不再轮询死掉的 WebView
        // 2026-11-09（交叉检查·可疑 9）：WebView 销毁/重进之间，上一会话的在途回调可能把旧 transform
        // 写回（和 resetSkinshipTransientState 的 skinMScale=0 互相覆盖）。用会话号丢弃过期回调。
        if (gen != skinSessionGen) return
        // 冷启动 28MB 模型 + wasm 初始化可能 >10s；原来 20×500ms 后就永久放弃，
        // 会让 skinshipCharRect 一直为空（点角色不进 __native.touch）。放宽到 60s。
        if (tries > 120) {
            log("skinship: web 角色包围盒取不到（charaBounds 为空？）")
            return
        }
        if (!inSkinship) return
        w.evaluateJavascript(
            "(window.__native && window.__native.ready()) ? window.__native.bounds() : null"
        ) { js ->
            if (gen != skinSessionGen) return@evaluateJavascript   // 会话已换，丢弃旧回调
            val s = js?.trim()
            if (s == null || s == "null" || s.isEmpty()) {
                ui.postDelayed({ pollSkinWebBounds(w, tries + 1, gen) }, 500)
                return@evaluateJavascript
            }
            try {
                val o = org.json.JSONObject(s)
                // 页面的 bounds 是 **CSS px**（页面内部已按 PAGE_DPR 除过）；
                // CSS px → 屏幕 px 必须乘 displayMetrics.density，不能用页面 dpr（?hidpi=0/1.5 时会整倍错位）。
                val density = resources.displayMetrics.density
                skinWebDpr = density
                val l = (o.getDouble("left") * density).toFloat()
                val t = (o.getDouble("top") * density).toFloat()
                val r = (o.getDouble("right") * density).toFloat()
                val b = (o.getDouble("bottom") * density).toFloat()
                val a = renderer.screenToStage(l, t)
                val c = renderer.screenToStage(r, b)
                renderer.setSkinshipWebCharRect(a[0], a[1], c[0], c[1])
                // 18d-1b：页面就绪后把 flatroom 当前档同步到页内（fallback 时 WebView 档位正确；flatroom 正常路径无副作用）；legacy web（flatroom 0）不同步，保持页内初始 poseTier=0
                if (flatRoomOn && renderer.flatRoomSet()) try { w.evaluateJavascript("window.__dyn && __dyn.setTier && __dyn.setTier(" + renderer.flatRoomTierWanted() + ")", null) } catch (t: Throwable) {}
                // 18d-3：回退 WebView 时同步房间当前套（flat 失败/超时回退后 WebView 显示正确套件）
                if (flatRoomFallback) {
                    try { w.evaluateJavascript("window.__dyn && __dyn.changeSuit && __dyn.changeSuit('" + skinSuit + "')", null) } catch (t: Throwable) {}
                }
                // 位移限制模式随进房/重进而定（页面重新加载会复位）
                if (dragLimitMode != 0) {
                    w.evaluateJavascript("window.__dyn && __dyn.setDragLimit && __dyn.setDragLimit(" + dragLimitMode + ")", null)
                }
                // 裁剪策略随进房/重进而定（页面重新加载会把 setClip 复位）
                w.evaluateJavascript("(window.__native && __native.setClip) ? __native.setClip(" +
                    (if (charClipWanted) "true" else "false") + ") : null", null)
                // 同时抓模型变换：8 区精确命中要把屏幕点反解到模型坐标（模型 → canvas 的公式在页面里）
                w.evaluateJavascript(
                    "(window.__native && window.__native.transform) ? window.__native.transform() : null"
                ) { tj ->
                    try {
                        val to = tj?.trim()
                        // 18d-2a：flatroom 生效时模型变换由 flat 布局每帧导出（StageRenderer flatRoom.draw 后），不被 WebView 的 transform 覆盖
                        if (to != null && to != "null" && to.isNotEmpty() && !(flatRoomOn && !flatRoomFallback && renderer.flatRoomSet())) {
                            val t = org.json.JSONObject(to)
                            renderer.setSkinshipModelTransform(
                                t.optDouble("s", 0.0).toFloat(),
                                t.optDouble("cx", 0.0).toFloat(),
                                t.optDouble("cy", 0.0).toFloat(),
                                t.optDouble("w", 0.0).toFloat(),
                                t.optDouble("h", 0.0).toFloat(),
                                t.optDouble("dpr", 2.0).toFloat())
                            log("skinship: model transform s=" + "%.3f".format(t.optDouble("s")) +
                                " coord=" + t.optDouble("cx").toInt() + "," + t.optDouble("cy").toInt() +
                                " canvas=" + t.optDouble("w").toInt() + "x" + t.optDouble("h").toInt())
                        }
                    } catch (e: Throwable) { log("skinship: transform 解析失败 " + e.message) }
                }
                log("skinship: web 角色包围盒 stage=" + a[0].toInt() + "," + a[1].toInt() +
                        " - " + c[0].toInt() + "," + c[1].toInt() + " density=" + density)
            } catch (e: Throwable) {
                log("skinship: 包围盒解析失败 " + e.message)
            }
        }
    }

    /**
     * 退出房间时**销毁** WebView（不是只 GONE）。
     * 实测：房间 PSS 402 MB、退回标题仍 400 MB（Graphics 275 MB 常驻）。
     * 页面侧没有可用的 teardown（EmotePlayer.destroy 本身是坏的），销毁 WebView 才会释放渲染进程。
     * 代价：下次进房重建并重载 28 MB（2–3 s）。
     */
    private fun destroySkinWeb() {
        val w = skinWeb ?: return
        try { w.evaluateJavascript("window.__dyn && __dyn.unload && __dyn.unload()", null) } catch (t: Throwable) {}
        try { (w.parent as? android.view.ViewGroup)?.removeView(w) } catch (t: Throwable) {}
        try { w.destroy() } catch (t: Throwable) {}
        skinWeb = null
        skinOverlay?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        skinOverlay = null
        try { renderer.setSkinUiOverlay(false) } catch (t: Throwable) {}
        try { renderer.clearSkinshipWebCharRect() } catch (t: Throwable) {}
        log("skinship: webview destroyed")
    }

    private fun closeSkinship() {
        // EX661（P0 用户"退出依旧有残留"）：长按退出的 UP 在 closeSkinship 之后才到；此时 renderer.skinshipOpen()==false，
        // GL UP 会跳过房间逻辑落到 tapAt → 标题左下 ISLA 房间徽章（和 close 同在左下）→ 25f 后 openSkinship → 又进房！
        // 本次手势在房间里按下的 → 置 swallowUp，让 UP 在 GL/WebView 监听器最前被吞掉（back 键退出没有手势，不受影响）。
        if (roomTouchActive) swallowUp = true
        skinEnterGen++   // 作废"等 ready 再进房"的在途轮询
        inSkinship = false
        skinClosing = false
        closeHolding = false
        closeHoldRunnable?.let { ui.removeCallbacks(it) }
        closeHoldRunnable = null
        skinNameShowRunnable?.let { ui.removeCallbacks(it) }
        skinNameShowRunnable = null
        ui.removeCallbacks(skinPetOutRun)   // EX674：退出取消出区定时
        skinPetOutAt = 0L; skinPetOutMs = 0L
        renderer.cancelPreload()   // EX668 ②a：退出清预读（最多 1 份驻留；连点/取消丢弃）
        renderer.cancelSkinshipClose()
        skinSessionGen++   // 退房：让所有在途 poll 回调作废
        // 2026-11-09（交叉检查·确定 1）：换装轮询必须在退出时取消，并把帘子/禁用态复位
        suitBusyPoll?.let { ui.removeCallbacks(it) }
        suitBusyPoll = null
        renderer.setSkinshipChanging(false)
        // EX665 口型：退出房间 → face_talk=0 必发（必须在 onFukiTalk=null 之前）
        renderer.stopFukiTalk("exit room")
        skinReacting = false
        skinReactEnd?.let { ui.removeCallbacks(it) }
        skinReactEnd = null
        skinTouchZone = null
        skinPetting = false
        skinOnChar = false
        renderer.onFukiTalk = null
        renderer.onSkinshipFukiTag = null
        // EX656：离开房间清 fuki tag/反应态
        renderer.clearFlatTags("exit")
        renderer.resetSkinshipDragFx()
        skinDragFxView?.visibility = android.view.View.GONE
        // EX660：退出房间必须隐藏 overlay 并清快照——否则标题画面上残留左上脸图标/右侧 R/面板（快照 parts/over 还在且 overlay 仍 VISIBLE）
        skinOverlay?.visibility = android.view.View.GONE
        renderer.clearSkinshipUiSnapshot()
        skinHoldGen++
        // 2026-11-09（用户反馈“退出时人物/画面位移”）：**先销毁 WebView 再复位相机**。
        // 原来先 `skinCamScale=1 / resetSkinshipCamera()` 再 destroy —— 那几帧里 GL 背景已经跳回
        // 默认缩放，而角色还在 WebView 里按旧 zoom 显示，画面上看就是“退出瞬间跳一下”。
        // 进房时 openSkinship() 会把相机重置，所以这里不复位也不会带脏状态。
        destroySkinWeb()
        skinCamEaseGen++          // 退出时作废在途的缩放复位缓动
        skinCamScale = 1f
        skinBgScale = 1f
        skinCamDyModel = 0f
        renderer.resetSkinshipCamera()
        ui.removeCallbacks(skinTick)
        skinRoomResumeKey = null
        if (inSkinshipFromAdv) {
            // A7：PC exitSkinship(fromAdv) —— 写 schedule_day=tempDay、skinship_next=sel_sche_%02d.ks，回日程日历
            val day = ScheduleStore.currentDay()          // tempDay = schedule_day+1 (1..23)
            Flow.game["schedule_day"] = day.toDouble()    // PC exitSkinship: setFlag("schedule_day", tempDay)
            Flow.str["skinship_next"] = "sel_sche_%02d.ks".format(day)
            Flow.game["costume"] = 0.0   // PC exitSkinship: setFlag("costume", 0) 是数值标志，不是字符串
            runCatching { autoSavePc() }   // EX633：schedule_day 落盘（否则 force-stop 重启回 day1）
            inSkinshipFromAdv = false
            renderer.clearScreen()
            AudioPlayer.stopBgm(300)
            runCatching { loadScene(Flow.keyOf(Flow.str["skinship_next"]!!, "")) }
                .onFailure { renderer.setTitle("menu", fromExtra = true, focusIndex = 5); startTitleBgm() }
            log("skinship: exit fromAdv -> back to schedule day=" + day)
        } else {
            renderer.clearScreen()
            // EX365（复核 P1-6）：PC exitFunc 的 m_next_focus = 5（ISLA 那一项）⇒ 粉线落在徽章上。
            renderer.setTitle("menu", fromExtra = true, focusIndex = 5)
            AudioPlayer.stopBgm(300)
            startTitleBgm()
            log("skinship: back -> title menu (focus=5)")
        }
        pacerKick()
        view.requestRender()
    }

    /**
     * 游戏内「回标题」确认后的落地：先写 save/0000（与 EXTRA 退出的 sysSave 同一条），再回标题菜单。
     * PC 对应 `exitGame("totitle")` → titleLoop → title_main_menu。
     */
    private fun backToTitleFromGame() {
        // EX418：游戏内 → 回标题 = 另一个"需要重算解锁"的时刻（剧情可能刚 setScnEnd 通关）。
        // 放在写档**之前**读表：此时 `Flow.sys` 是本局结算后的值，不受写档后的半更新影响。
        runCatching { renderer.refreshIslaEnabled() }
        // 回标题前把当前行写进当前 autopoint 槽（不推进轮转），否则当前行只剩 SP、标题不读 SP，
        // 再 QUICK LOAD 只能回到旧检查点（审查项 4）。
        autoSavePaused()
        runCatching { writeSystemData() }
        writeResume(sceneKey, li, curBgm, "backToTitle")
        getSharedPreferences("save", 0).edit().putBoolean("cleanTitle", true).apply()
        AudioPlayer.stopVoice()
        AudioPlayer.stopBgm(300)
        renderer.clearScreen()
        curBgm = ""
        // EX504（用户："返回后常出现游戏触碰失灵"）：回标题把输入相关状态全部复位 ——
        // 面板/对话框/选项/菜单/快进/拖动都清掉，否则残留的 waitingChoice、skipMode、
        // swallowUp 会让标题界面吃掉第一下点击。
        runCatching { renderer.closeSysMenuNow() }
        runCatching { renderer.closeBacklog() }
        choices.visibility = View.GONE
        waitingChoice = false
        skipMode = false; skipHeld = false; autoMode = false
        swallowUp = false; backlogDragged = false; backlogSliderDrag = false
        ui.removeCallbacks(longPressSkip)
        titleMode = true
        // EX585：回标题时把右上角 ≡ 收掉（否则游戏里那颗会留在标题菜单上）。
        // 注意 backToTitleFromGame 是 GL 线程的 fadeLevel 回调进来的，碰 View 必须 post 回 UI 线程。
        ui.post { updateSysBtn() }
        // EX529（用户：「点击 title 确认后应是返回卡片」）：PC 的 `exitGame("totitle")` 之后标题循环是从
        // **卡片（START 待机）** 重新开始的，不是直接停在系统菜单那一屏。
        renderer.setTitle("card")
        startTitleBgm()
        pacerKick()
        view.requestRender()
        log("game: back → 已确认 → sysSave + 回标题菜单")
    }

    /** 从 LOAD 面板返回标题菜单（不重建标题实例，播 show3） */
    private fun closeLoadPanel() {
        // EX441（用户："系统面板的 config 退出问题"的同类）：**游戏内**开的 LOAD/SAVE 面板关掉要
        // 回到游戏，不能切到标题菜单。这条函数原本只服务"标题 CONTINUE → LOAD"那条路
        // （所以直接 setTitle("menu")）；系统菜单也能开同一个面板 ⇒ 必须按上下文分流。
        if (!titleMode && renderer.titleStateName() == null) {
            if (renderer.saveLoadOpen()) {
                renderer.saveLoadClose()      // 播面板自己的 hide 16 帧 + 32 帧淡回游戏画面
                pacerKick()
                view.requestRender()
            }
            log("load panel: back → 游戏内，回到游戏画面")
            return
        }
        // EX366（复核 P1-6 剩余半条）：PC 从 LOAD/QUICKLOAD 回来时 `m_next_focus` = CONTINUE（1）、
        // `m_next_mode` 仍是 1 ⇒ 子层**保持展开**（LOAD/QUICKLOAD 各自的光标位），不是收起后再展开。
        val wasQuick = renderer.saveLoadMode() == "QUICKLOAD"
        renderer.clearScreen()
        renderer.setTitle("menu", fromExtra = true, focusIndex = 1,
            subOpen = true, subSelIndex = if (wasQuick) 1 else 0)
        startTitleBgm()
        pacerKick()
        view.requestRender()
        log("load panel: back → title menu")
    }

    /** 菜单：自动 + 6 个手动槽（与 pm_saveload 的 6 格对应，缩略图读 PC 格式里的 178x100 RGB24） */
    private fun showSlots() {
        // 一页只解析一次（每行 64,171 B × 6；逐行 readSlot 会把 UI 线程拖住）
        val page0 = runCatching { saveStore.readPage(0) }.getOrNull()
        val auto = autoSlotOrNull()
        val lv = android.widget.ListView(this)
        lv.setBackgroundColor(0xFF0B0F16.toInt())
        lv.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = 7
            override fun getItem(i: Int) = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup?): View {
                val row = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(24, 14, 24, 14)
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.removeAllViews()
                val iv = android.widget.ImageView(this@MainActivity)
                iv.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                val s = if (i == 0) auto else page0?.getOrNull(i - 1)
                val bmp = if (s != null && !s.empty) saveStore.thumbnailBitmap(s) else null
                if (bmp != null) iv.setImageBitmap(bmp) else iv.setBackgroundColor(0xFF121722.toInt())
                row.addView(iv, LinearLayout.LayoutParams(160, 90))
                val label = if (s == null || s.empty) "（空）"
                            else (if (s.title.isEmpty()) s.sceneKey else s.title) + "\n" + s.text
                val ms = if (s == null || s.empty) 0L else s.millis()
                val t = if (i == 0) "自动存档" else "槽位 " + i
                val time = if (ms > 0) java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(ms)) else ""
                row.addView(TextView(this@MainActivity).apply {
                    text = t + (if (time.isEmpty()) "" else "　" + time) + "\n" + label
                    textSize = 14f
                    setTextColor(0xFFEDEFF3.toInt())
                    setPadding(20, 0, 0, 0)
                }, LinearLayout.LayoutParams(-1, -2))
                return row
            }
        }
        lv.setOnItemClickListener { _, _, which, _ ->
                if (which == 0) {
                    android.app.AlertDialog.Builder(this).setMessage("读取自动存档？")
                        .setPositiveButton("读取") { _, _ -> loadSlot(0) }
                        .setNegativeButton("取消", null).show()
                } else {
                    android.app.AlertDialog.Builder(this)
                        .setTitle("槽位 " + which)
                        .setItems(arrayOf("保存到此处", "读取此处")) { _, k ->
                            if (k == 0) saveSlot(which) else loadSlot(which)
                        }
                        .setNegativeButton("取消", null).show()
                }
        }
        slotsDlg = android.app.AlertDialog.Builder(this)
            .setTitle("存档 / 读档")
            .setView(lv)
            .setNegativeButton("关闭", null)
            .show()
    }

    // ---------------- 音频 ----------------

    private fun loadIdx(name: String): HashMap<String, LongArray> {
        val m = HashMap<String, LongArray>()
        val j = JSONObject(assets.open(name).bufferedReader().use { it.readText() })
        val fi = j.getJSONObject("file_info")
        for (k in fi.keys()) {
            val a = fi.getJSONArray(k)
            m[k.lowercase(Locale.US)] = longArrayOf(a.getLong(0), a.getLong(1))
        }
        return m
    }

    private fun log(s: String) = AppLog.i("Plamemo", s)

    private fun loadAudioIndex() {
        log("atrac9 available=" + Atrac9.available)
        runCatching {
            voiceIdx.clear(); voiceIdx.putAll(loadIdx("voice_info.psb.m.json"))
            val afd = assets.openFd("voice_body.bin")
            voiceBase = afd.startOffset
            voiceCh = FileInputStream(afd.fileDescriptor).channel
            voiceAfd = afd
            log("voice idx=" + voiceIdx.size + " base=" + voiceBase)
        }.onFailure { log("voice load FAILED: " + it) }

        runCatching {
            soundIdx.clear(); soundIdx.putAll(loadIdx("sound_info.psb.m.json"))
            val afd2 = assets.openFd("sound_body.bin")
            soundBase = afd2.startOffset
            soundCh = FileInputStream(afd2.fileDescriptor).channel
            soundAfd = afd2
            log("sound idx=" + soundIdx.size + " base=" + soundBase)
        }.onFailure { log("sound load FAILED: " + it) }
    }

    /** 按索引切一条完整 wav → PCM。索引里没有就返回 null（静默失败，不崩） */
    private fun decodeEntry(idx: Map<String, LongArray>, ch: FileChannel?, base: Long, name: String): ShortArray? {
        val e = idx[name.lowercase(Locale.US)] ?: return null
        if (ch == null || !ch.isOpen) return null
        val len = e[1].toInt()
        if (len <= 0 || len > 32 * 1024 * 1024) return null
        val buf = ByteBuffer.allocate(len)
        ch.position(base + e[0])
        var read = 0
        while (read < len) {
            val n = ch.read(buf)
            if (n <= 0) break
            read += n
        }
        val b = buf.array()
        val ri = findRiff(b)
        if (ri < 0) { log("no RIFF in " + name + " len=" + len); return null }
        val total = min(le32(b, ri + 4) + 8, b.size - ri)
        val pcm = Atrac9.decode(b.copyOfRange(ri, ri + total))
        log("decoded " + name + " riff@" + ri + " bytes=" + total + " pcm=" + (pcm?.size ?: -1))
        return pcm
    }

    /** EX577：同一句里的多条语音（角色名、口型、是否 noplay） */
    private data class VoiceSpec(val voice: String, val vols: IntArray?, val who: String)

    /** EX577：多语音并发（PC 场景语音 EnvVoiceBase 5 槽；口型按角色各自一条，取 AudioTrack 播放头） */
    private fun playVoicesMulti(specs: List<VoiceSpec>, gen: Int) {
        try {
            val clips = ArrayList<AudioPlayer.VoiceClip>(specs.size)
            val cues = ArrayList<Pair<String, IntArray>>(specs.size)
            for (s in specs) {
                val pcm = decodeEntry(voiceIdx, voiceCh, voiceBase, s.voice) ?: continue
                if (gen != voiceGen) return          // 解码期间又翻页了 ⇒ 别开口
                clips.add(AudioPlayer.VoiceClip(pcm, Atrac9.sampleRate(), Atrac9.channels(),
                    voiceGain(s.voice, s.who), s.voice, s.who, s.vols))
                if (s.vols != null && s.vols.isNotEmpty()) cues.add((s.who) to s.vols)
            }
            if (clips.isEmpty()) return
            val dur = AudioPlayer.playVoices(clips)
            log("playVoices n=" + clips.size + " dur=" + dur + " " + specs.joinToString(",") { it.voice })
            if (cues.isNotEmpty()) ui.post {
                renderer.setLips(cues)
                animateFor(maxOf(dur.toLong(), 300L))    // 多角色口型各按自己 AudioTrack 播放头
            }
        } catch (e: Throwable) { }
    }

    private fun playVoice(name: String, vols: IntArray?, vn: String, gen: Int) {
        try {
            val pcm = decodeEntry(voiceIdx, voiceCh, voiceBase, name) ?: return
            if (gen != voiceGen) return          // 解码期间又翻页了 ⇒ 别开口
            val sr = Atrac9.sampleRate()
            val cn = Atrac9.channels()
            val gain = voiceGain(name, vn)
            val dur = AudioPlayer.playVoice(pcm, sr, cn, name, vn, vols, gain)
            log("playVoice " + name + " sr=" + sr + " ch=" + cn + " dur=" + dur + " gain=" + gain)
            ui.post {
                if (vols != null && vols.isNotEmpty()) {
                    renderer.setLip(vols, vn)
                    animateFor(maxOf(dur.toLong(), 300L))    // 播放头跟着语音走，顺带驱动画面重绘
                }
            }
        } catch (e: Throwable) { }
    }

    /**
     * 放一首 BGM。索引/包来自 PSV：`sound_info.psb.m.json` + `sound_body.bin`，
     * 它们在 `Android/psv/` 下、构建时并进 APK 的 assets（`app/build.gradle.kts:34`），
     * 所以 `pm_bgm0xx` 是**真能解出来**的（实测见 notes）。这里只加一条防御：
     * 索引里没有这个名字时打一次日志并退出，**不静默、也不假成功**。
     */
    private fun decodeAndPlayBgm(name: String, fadeInMs: Int = 0, gain: Float = 1f,
                                guard: (() -> Boolean)? = null) {
        try {
            if (!soundIdx.containsKey(name.lowercase(Locale.US))) {
                logOnce("bgm idx miss: " + name + "（sound_info 里没有这条；assets/sound_body.bin 缺?）")
                return
            }
            // EX48-②：这次请求的票号。解码要几百毫秒，期间用户可能点了别的曲子/换了页/进了 MUSIC，
            // 解码完发现票号已经不是最新的就直接丢 —— 既不会盖掉新曲，也不会在"该静音的页面"突然响。
            bgmSeq.incrementAndGet()
            val req = bgmSeq.get()
            val pcm = decodeEntry(soundIdx, soundCh, soundBase, name) ?: run {
                logOnce("bgm decode fail: " + name)
                return
            }
            if (req != bgmSeq.get()) {
                log("bgm: stale drop " + name + "（解码期间有新请求，票号 " + req + " < " + bgmSeq.get() + "）")
                return
            }
            if (guard != null && !guard()) { log("bgm: 起播条件已失效，丢弃 " + name); return }
            val sr = Atrac9.sampleRate()
            val cn = Atrac9.channels()
            ui.post {
                // EX48-②：这一拍在**主线程**跑，任何 Throwable 都会直接把进程带走 ⇒ 必须自己兜住，
                // 并打出可检索的 `bgm: play fail`（真机取证用）。
                try {
                    if (isDestroyed) { log("bgm: 已销毁，丢弃 " + name); return@post }
                    if (req != bgmSeq.get() || (guard != null && !guard())) {
                        log("bgm: 过期请求，丢弃 " + name + "（票号 " + req + " != " + bgmSeq.get() + "）")
                        return@post
                    }
                    AudioPlayer.playBgm(pcm, sr, cn, fadeInMs, gain)
                } catch (e: Throwable) {
                    log("bgm: play fail " + name + ": " + e)
                }
            }
        } catch (e: Throwable) { logOnce("bgm error " + name + ": " + e) }
    }

    /**
     * 往 pool 里丢 BGM 任务（EX48-②）：Activity 销毁后 pool 已 shutdown，再 submit 会抛
     * RejectedExecutionException 打到主线程（这也是"点曲子偶发崩溃"的一条候选路径）。
     */
    private fun poolBg(what: String, fn: () -> Unit) {
        if (isFinishing || isDestroyed || pool.isShutdown) { log("bgm: pool 已关闭，跳过 " + what); return }
        try { pool.execute(fn) } catch (e: Throwable) { log("bgm: pool submit fail " + what + ": " + e) }
    }

    /** 只打一次的日志（避免连续点击刷屏） */
    private val loggedOnce = HashSet<String>()
    private fun logOnce(s: String) { if (loggedOnce.add(s)) log(s) }

    private fun decodeAndPlaySe(name: String, gain: Float = 1f) {
        try {
            val pcm = decodeEntry(soundIdx, soundCh, soundBase, name) ?: return
            val sr = Atrac9.sampleRate()
            val cn = Atrac9.channels()
            ui.post { AudioPlayer.playSe(pcm, sr, cn, gain) }
        } catch (e: Throwable) { }
    }

    /** EX458（P0-1）：循环音效（PC 的 lse/lse2，loop=1）。key 用"类型:名字"区分 lse 与 lse2 两条轨。 */
    private fun decodeAndLoopSe(key: String, name: String, gain: Float = 1f) {
        try {
            val pcm = decodeEntry(soundIdx, soundCh, soundBase, name) ?: return
            val sr = Atrac9.sampleRate()
            val cn = Atrac9.channels()
            ui.post { AudioPlayer.playLoopSe(key, pcm, sr, cn, gain) }
        } catch (e: Throwable) { }
    }

    /**
     * 沉浸式全屏：隐藏顶部通知/状态栏与底部/侧边导航栏。
     * 舞台之外的区域由 root 的纯黑背景 + GL 的黑色 clear 填满（左右黑边）。
     * 对话框/切换应用后系统栏会自己回来，所以在 onResume / onWindowFocusChanged 再收一次。
     */
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onResume() {
        super.onResume()
        registerBatteryReceiver()
        refreshBatteryPolicy()
        // EX577：冻结语义 —— 把渲染器时钟后移暂停时长（打字机/转场/黑幕/口型/等待三角都停住）
        if (pausedAt > 0L) {
            val d = android.os.SystemClock.uptimeMillis() - pausedAt
            pausedAt = 0L
            if (d > 0L) renderer.shiftClocks(d)
            // EX578：空档期被暂停 ⇒ 按剩余时间续上
            if (gapPausedLeft > 0L && gapTarget >= 0) {
                gapEndAt = android.os.SystemClock.uptimeMillis() + gapPausedLeft
                ui.postDelayed(gapRunnable, gapPausedLeft)
                gapPausedLeft = 0L
            }
            if (autoMode || skipMode) scheduleAuto()
            view.requestRender()
            log("resume: 冻结时钟后移 " + d + "ms")
        }
        hideSystemBars()
        // EX566：回前台 = 报告"正在游戏玩法"（平台据此给性能/温控优待）
        PerfMode.setPlaying(this, true)
        // EX467：回前台恢复 vsync 节拍（后台时停掉，避免空转耗电）
        pacerKick()
        // EX476：回前台复核一次刷新率（系统可能在学习/省电策略里改过）
        ui.postDelayed({ hzTick() }, 3000L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onStop() {
        super.onStop()
        // onPause 之后再用 onStop 兜一次（部分机型/进程回收只保证走到 onStop）；同一槽覆盖，不推进 autopoint。
        if (!titleMode && !inSkinship && sceneKey.isNotBlank() && lines.length() > 0) {
            runCatching { saveFlags(); writeResume(sceneKey, li, curBgm, "stop") }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            !titleMode && !inSkinship && sceneKey.isNotBlank() && lines.length() > 0) {
            runCatching { saveFlags(); writeResume(sceneKey, li, curBgm, "trim") }
        }
    }

    override fun onPause() {
        unregisterBatteryReceiver()
        // EX577：PC 是帧驱动 —— 后台时时间不走、AUTO/SKIP 不推进。这里摘掉轮询回调并记录暂停时刻。
        pausedAt = android.os.SystemClock.uptimeMillis()
        ui.removeCallbacks(autoRunnable)
        autoRevT0 = 0L; autoEndTick = 0L
        // EX578：空档期切后台也冻结，恢复后按剩余时间继续
        if (gapTarget >= 0) {
            gapPausedLeft = (gapEndAt - android.os.SystemClock.uptimeMillis()).coerceAtLeast(1L)
            ui.removeCallbacks(gapRunnable)
        }
        if (titleMode) {
            getSharedPreferences("save", 0).edit().putBoolean("cleanTitle", true).apply()
        } else if (inSkinship && skinRoomResumeKey != null) {
            // 房间内挂起：不写旧 ADV 场景的自动档（否则恢复会回到进房前的旧行）；
            // SP 指针写房间伪键，冷启动"继续上次"重进房间（审查项 4）。
            getSharedPreferences("save", 0).edit()
                .putString("scene", skinRoomResumeKey).putInt("li", 0).putString("bgm", "")
                .putBoolean("cleanTitle", false).apply()
            writeResume(skinRoomResumeKey!!, 0, "", "room")
        } else {
            getSharedPreferences("save", 0).edit()
                .putString("scene", sceneKey).putInt("li", li).putString("bgm", curBgm)
                .putBoolean("cleanTitle", false).apply()
            writeResume(sceneKey, li, curBgm, "pause")
        }
        saveFlags()
        // EX677 A：挂起写已去掉（PC 无 onPause/onStop 自动存; 旧 Android 额外）
        // EX566：进后台 = 报告 MODE_NONE（不要一直声称在游戏里）
        PerfMode.setPlaying(this, false)
        // EX467：进后台就停节拍器（不再每帧 requestRender），PC 也是 suspend 冻结
        pacing = false
        pacer.removeFrameCallback(pacerCb)
        super.onPause()
    }

    override fun onDestroy() {
        // EX48-②：先把在解码/在排队的 BGM 请求全部作废，再停音频、关文件通道 ——
        // 否则"解码完 → ui.post → playBgm"这一拍会落在已经销毁的 Activity 上（原来的候选崩溃路径）。
        bgmSeq.incrementAndGet()
        AudioPlayer.stopAll()
        hideMovie()
        pool.shutdownNow()
        runCatching { voiceCh?.close() }
        runCatching { voiceAfd?.close() }
        runCatching { soundCh?.close() }
        runCatching { soundAfd?.close() }
        super.onDestroy()
    }

    // ---------------- EX50-②：EXTRA 的系统音效（sysse：cursor / ok / cancel） ----------------
    //
    // 脚本点位（都在 work/script_src/override.nut，逐句对得上）：
    //   · :13   this.sysse <- this.SysSound("sound/sysse.psb", "syssearc", "sysse")
    //   · :32   defaultMotionInfo.touchEnable.enter  → this.sysse.play("cursor")   ← 切换（焦点进入）
    //   · :63   defaultMotionInfo.touchEnable.change → this.sysse.play("ok")       ← 确认（按下/决定）
    //           （带 seid 的按钮改放 seid，:44；带 se 的走 playSound，:57 —— EXTRA 的格子两者都没有）
    //   · :3890 MyCGViewFunction.done()              → this.sysse.play("cancel")   ← 取消（关 CG）
    //           同一句也是 pm_help.json 唯一按钮的 exp。
    //
    // 音源（EX51 换成 PSV 真源，脚本 _ex51/psv_sysse2wav.py）：
    //   `GUI/资源/sound/syssearc.json` 三个条目 → PMSE_Z003_Cursor / PMSE_Z001_OK / PMSE_Z002_Cancel；
    //   PC/win 是 syssearc-resources/{cursor,ok,cancel}.xwma.xwma（WMA v2 / XWMA，44.1 kHz，Android 无解码器）。
    //   PSV 侧 `sound_info.psb.m.json:syssearc = sound_body.bin[102436287,+37936]` 是个 PSB 容器，
    //   里面 4 条是 **VAGp / HE-VAG ADPCM（48 kHz 单声道、16 B 帧 / 28 样本）**，不是 ATRAC9
    //   ⇒ 已解成 PCM 覆盖 assets/sound/sysse/{cursor,ok,cancel}.wav（48 kHz / 16 bit / 单声道），
    //   原始 .vag 留在 Android/assets/sound/sysse/ 备以后运行时解码。
    //   本类只认 RIFF/PCM16（fmt=1）—— **换音源按同名覆盖 wav 即可，Kotlin 不用改。**
    private val seLastAt = HashMap<String, Long>()
    private val sysSePcmCache = HashMap<String, ShortArray>()
    private val sysSeFmt = HashMap<String, IntArray>()

    /** 同一种音 60 ms 内只响一次：同一次操作可能同时走两个入口（例如 back 的 "cg" 与收尾） */
    private val SE_DEDUP_MS = 60L

    /**
     * 播一次 EXTRA 的系统音效。[kind] = "cursor" / "ok" / "cancel"，[where] 只用于日志。
     * 只在 EXTRA 相关操作上调用（不碰全游戏其它按钮）。
     */
    private fun extraSe(kind: String, where: String) {
        val now = SystemClock.uptimeMillis()
        val last = seLastAt[kind] ?: 0L
        if (now - last < SE_DEDUP_MS) {
            log("se: " + kind + " 去重（" + (now - last) + "ms） @" + where)
            return
        }
        seLastAt[kind] = now
        if (isFinishing || isDestroyed) return
        try {
            val pcm = sysSePcm(kind) ?: return
            val fm = sysSeFmt[kind] ?: intArrayOf(44100, 1)
            AudioPlayer.playSe(pcm, fm[0], fm[1])
            log("se: " + kind + " " + fm[0] + "Hz/" + fm[1] + "ch @" + where)
        } catch (e: Throwable) {
            log("se: " + kind + " fail " + e)
        }
    }

    private fun sysSePcm(kind: String): ShortArray? {
        sysSePcmCache[kind]?.let { return it }
        val pcm = loadSysSeWav(kind) ?: run {
            logOnce("se: assets/sound/sysse/" + kind + ".wav 缺/读不出 → 本次不放音（瘦包不带 Android/assets）")
            return null
        }
        sysSePcmCache[kind] = pcm
        return pcm
    }

    /**
     * 读 assets/sound/sysse/<kind>.wav（PCM16 RIFF）。只认 fmt=1 / 16 bit；
     * 其它格式当缺失处理（宁可静音，也别把噪声放出来）。采样率/声道记进 [sysSeFmt]。
     */
    private fun loadSysSeWav(kind: String): ShortArray? {
        return try {
            val b = assets.open("sound/sysse/" + kind + ".wav").use { it.readBytes() }
            if (b.size < 44 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF") null
            else {
                var p = 12
                var fmt = 1
                var ch = 1
                var rate = 44100
                var bits = 16
                var off = -1
                var len = 0
                while (p + 8 <= b.size) {
                    val id = String(b, p, 4, Charsets.US_ASCII)
                    val sz = le32(b, p + 4)
                    val body = p + 8
                    if (id == "fmt " && body + 16 <= b.size) {
                        fmt = (b[body].toInt() and 0xFF) or ((b[body + 1].toInt() and 0xFF) shl 8)
                        ch = (b[body + 2].toInt() and 0xFF) or ((b[body + 3].toInt() and 0xFF) shl 8)
                        rate = le32(b, body + 4)
                        bits = (b[body + 14].toInt() and 0xFF) or ((b[body + 15].toInt() and 0xFF) shl 8)
                    } else if (id == "data") {
                        off = body
                        len = sz
                        break
                    }
                    if (sz <= 0 || body + sz > b.size) break
                    p = body + sz + (sz and 1)
                }
                if (fmt != 1 || bits != 16 || off < 0 || off > b.size - 2) null
                else {
                    val n = min(len, b.size - off) / 2
                    if (n <= 0) null
                    else {
                        val out = ShortArray(n)
                        for (i in 0 until n) {
                            out[i] = (((b[off + 2 * i].toInt() and 0xFF) or
                                    ((b[off + 2 * i + 1].toInt() and 0xFF) shl 8))).toShort()
                        }
                        sysSeFmt[kind] = intArrayOf(rate, maxOf(1, ch))
                        out
                    }
                }
            }
        } catch (e: Throwable) {
            null
        }
    }

    private fun findRiff(b: ByteArray): Int {
        for (i in 0..b.size - 12) {
            if (b[i] == 'R'.code.toByte() && b[i + 1] == 'I'.code.toByte() &&
                b[i + 2] == 'F'.code.toByte() && b[i + 3] == 'F'.code.toByte() &&
                b[i + 8] == 'W'.code.toByte() && b[i + 9] == 'A'.code.toByte() &&
                b[i + 10] == 'V'.code.toByte() && b[i + 11] == 'E'.code.toByte()) return i
        }
        return -1
    }

    private fun le32(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
        ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
}
