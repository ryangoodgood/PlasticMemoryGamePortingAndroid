package com.plamemo.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 三路音频：语音 / BGM / 音效。互不打断（引擎里语音与 BGM 各走各的总线）。
 *
 * 2026-10-19 消爆音改造（依据 PC 配置与听感定位）：
 *  ① 音量：PC 配置 bgmVolume=0.6 / seVolume=0.6 / voiceMainChar≈0.67；原来全按 1.0 播，
 *     语音+BGM+SE 叠加会削波（这就是「快速切换时的爆音」）。
 *  ② 停止前淡出：直接 stop/release 会截断波形（「啪」一声）。现在先 40 ms 线性降音量再停，且在后台线程做，
 *     不阻塞调用方（原来 stopBgm 里的 join(200) 会卡 UI 200 ms，那也是一处卡顿）。
 *  ③ BGM 循环无缝：原来整轨首尾各衰减 5 ms 再回 0 硬循环，每圈一个咔嗒。
 *     现在去掉整轨淡入淡出，改成首尾 20 ms 交叉淡化，并把循环起点挪到交叉段之后。
 *  ④ 先预写再 play：MODE_STREAM 先 play 后写会 underrun（起播瞬间的杂音）。
 *  ⑤ 写线程提到 AUDIO 优先级，避免被 GL/解码线程抢 CPU 导致欠载。
 */
object AudioPlayer {
    /** PC 场景语音 EnvVoiceBase(this, 5, "voice")（envplayer.nut:1153）：同一句最多 5 条，按 5 槽池轮转。
     *  注意：application.nut:456 的 AppVoiceBase(3) 是菜单/App 语音，不是场景语音。 */
    private val voices = ArrayList<VoiceTrack>()

    /** 场景语音 5 槽 / 场景 SE 5 槽（classlist.scn.m.json 的 track:5） */
    private const val VOICE_CONCURRENCY = 5
    private const val SE_CONCURRENCY = 5

    /**
     * 一条 BGM 轨 + 它的世代号（EX48-②）。
     *
     * [released] 是给**写线程**看的闸门：`stopBgm` 把它置 true 之后才把轨道交给淡出线程去 release。
     * 写线程每圈都看它 ⇒ 不会出现「AudioTrack 已经被 release，线程还在 write」
     * （那条路径在真机上是 IllegalStateException / 返回 -3 之后继续空转）。
     */
    private class BgmTrack(val t: AudioTrack, val gen: Int) {
        @Volatile var released = false
    }

    @Volatile private var bgm: BgmTrack? = null
    @Volatile private var bgmRun = false
    /** 每次起播/停止都 +1：写线程只认自己那一代，避免旧线程跟着新曲继续写（原来共用一个 bgmRun） */
    @Volatile private var bgmGen = 0
    private var bgmThread: Thread? = null
    @Volatile private var bgmUnderruns = 0
    private val ses = ArrayList<AudioTrack>()

    /** 淡出/释放统一丢到这里，调用方立刻返回 */
    private val audioFx = Executors.newSingleThreadExecutor { r -> Thread(r, "audio-fx").apply { isDaemon = true } }

    // ---- 音量（由 MainActivity 按 PC 配置注入）----
    @Volatile private var volBgm = 0.6f
    @Volatile private var volSe = 0.6f
    @Volatile private var volVoice = 1f
    /** EX582（R7）：每首 BGM 自己的 volume/100（PC replay.volume，0–100） */
    @Volatile private var bgmGain = 1f

    /** 总线余量：PC 是「混音器里各轨 0.6」，Android 这边是直接送 AudioTrack，两轨相加就可能碰到 1.0 削波，
     *  所以 BGM/SE 整体留 15% 余量（0.6 → 0.51），听感差别很小，但 BGM+SE 同时响时不削顶。 */
    private val headroom = 0.85f

    /** PC 语音有效音量 = 组音量 voiceVolume × 角色音量（voiceMainCharN / voiceSubMChar / voiceSubFChar）。
     *  组音量在 setVolumes 里存；角色音量由 MainActivity.voiceGain() 算进每个 VoiceClip.gain。 */
    fun setVolumes(bgmVolume: Float, seVolume: Float, voiceVolume: Float) {
        volBgm = (bgmVolume * headroom).coerceIn(0f, 1f)
        volSe = (seVolume * headroom).coerceIn(0f, 1f)
        // 场景语音的音量口径：组音量 voiceVolume × 每个角色自己的 voiceMainCharN/voiceSub*（由 MainActivity 算进 VoiceClip.gain）
        volVoice = voiceVolume.coerceIn(0f, 1f)
        runCatching { bgm?.t?.setVolume(volBgm * bgmGain) }
        AppLog.i("Plamemo", "audio buses bgm=" + volBgm + " se=" + volSe + " voice=" + volVoice + " (headroom=" + headroom + ")")
    }

    fun underrunCount(): Int = bgmUnderruns

    /** BGM 是否正在播（标题界面用它避免重复起播）。bgm 现在是 @Volatile，跨线程读可靠 */
    fun isPlayingBgm(): Boolean = bgm != null

    /**
     * EX44：BGM 是否真的在出声（给 **GL 线程**读，所以单独一个 @Volatile 标记 ——
     * `bgm` 那个字段不是 volatile，跨线程读可能读到缓存值）。语义与脚本的 `isMusicPlaying()`
     * 对齐（override.nut:4661-4665：没在放音就把 bt_NN::playing 全清掉）。
     */
    @Volatile private var bgmAudible = false
    fun isBgmAudible(): Boolean = bgmAudible

    private fun mask(ch: Int) = if (ch >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO

    private fun attrs(usage: Int) = AudioAttributes.Builder()
        .setUsage(usage)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    /** 首尾 5 ms 淡入淡出，消起播/收尾的直流跳变 */
    private fun faded(src: ShortArray, ch: Int): ShortArray {
        val pcm = src.copyOf()
        val fade = min(240 * ch, pcm.size / 4)
        for (i in 0 until fade) {
            val k = i.toFloat() / fade
            pcm[i] = (pcm[i] * k).toInt().toShort()
            pcm[pcm.size - 1 - i] = (pcm[pcm.size - 1 - i] * k).toInt().toShort()
        }
        return pcm
    }

    /**
     * 后台淡出再停：避免把波形从中间切断（切断 = 咔嗒声）。
     *
     * EX46-③：**这必须是"音量斜坡"，不是"等一会儿再停"**。用户要的"淡出暂停"就是听得到
     * 音量一路降下去；原来固定 12 步（每步 ms/12）、调用方给 150 ms，听起来像"啪一下没了"。
     * 现在步长 20 ms、步数随时长走（500 ms → 25 步 × 20 ms），上限 40 步。
     * 脚本对应：Application.stopBGM( time = 500 )（application.nut:428-432）→ this.bgm.stop(500)；
     * 进 MUSIC / MOVIE 页调的正是无参版本（title_extra_music override.nut:6715 /
     * title_extra_movie L6728）。
     */
    private fun fadeOutAndRelease(t: AudioTrack, ms: Int = 40, base: Float = 1f) {
        audioFx.execute {
            try {
                val steps = (ms / 20).coerceIn(6, 40)
                val stepMs = (ms / steps).coerceAtLeast(1)
                for (i in steps downTo 0) {
                    runCatching { t.setVolume(base * i / steps) }
                    Thread.sleep(stepMs.toLong())
                }
                runCatching { t.pause() }
                runCatching { t.flush() }
                runCatching { t.stop() }
                runCatching { t.release() }
            } catch (e: Throwable) {
                runCatching { t.release() }
            }
        }
    }

    private fun staticTrack(pcm: ShortArray, sampleRate: Int, ch: Int, usage: Int, vol: Float): AudioTrack? = try {
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs(usage))
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(mask(ch))
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.setVolume(vol)
        t.write(pcm, 0, pcm.size)
        t.play()
        t
    } catch (e: Throwable) { null }

    /** EX550（P0-4）：语音预计结束时刻（取所有并发轨的最大值）—— PC 的 AUTO 会先等 `voice.getAllPlaying()` 再计时 */
    @Volatile private var voiceEndAt = 0L
    /** 语音还在播吗（AUTO 等待用）。到点后自动视为结束，不依赖回调。 */
    fun isVoicePlaying(): Boolean = voices.isNotEmpty() && android.os.SystemClock.uptimeMillis() < voiceEndAt

    /** 一条正在播的语音轨：track + 角色名 + 60fps 口型包络；口型按 AudioTrack 实际播放头取帧。 */
    private class VoiceTrack(val t: AudioTrack, val name: String, val who: String,
                             val vols: IntArray?, val sr: Int, val frames: Int, val gain: Float)

    /** EX577：一条待播语音 —— 同一句里的 2–5 条一起起播（PC playVoice 是 foreach voices）。
     *  gain 是角色音量（PC voiceMainCharN / voiceSubMChar / voiceSubFChar），组音量由 AudioPlayer.volVoice 乘。 */
    class VoiceClip(val pcm: ShortArray, val sampleRate: Int, val channels: Int,
                    val gain: Float = 2f / 3f, val name: String = "",
                    val who: String = "", val vols: IntArray? = null)

    /** 播一组语音，返回最长时长（毫秒；口型/重绘窗口用） */
    @Synchronized
    fun playVoices(clips: List<VoiceClip>): Int {
        stopVoice()
        val now = android.os.SystemClock.uptimeMillis()
        var end = now
        // PC EnvVoiceBase 是 5 槽池：超过 5 条时复用最旧的槽（先停旧轨），不是 take(3) 丢弃；
        // 当前数据最多 5 条（pm01_04），正好全部进槽。
        for (c in clips) {
            while (voices.size >= VOICE_CONCURRENCY) {
                val old = voices.removeAt(0)
                fadeOutAndRelease(old.t, 0, (volVoice * old.gain).coerceIn(0f, 1f))
            }
            val pcm = faded(c.pcm, c.channels)
            val t = staticTrack(pcm, c.sampleRate, c.channels, AudioAttributes.USAGE_MEDIA,
                (volVoice * c.gain).coerceIn(0f, 1f)) ?: continue
            val frames = pcm.size / maxOf(1, c.channels)
            voices.add(VoiceTrack(t, c.name, c.who, c.vols, c.sampleRate, frames, c.gain))
            val dur = frames * 1000L / maxOf(1, c.sampleRate)
            if (now + dur > end) end = now + dur
        }
        voiceEndAt = end
        return (end - now).toInt()
    }

    /** 返回时长（毫秒）—— 口型要按这段时间跑播放头。EX48-②：加锁（voices/ses 是共享字段） */
    @Synchronized
    fun playVoice(src: ShortArray, sampleRate: Int = 48000, channels: Int = 1,
                  name: String = "", who: String = "", vols: IntArray? = null,
                  gain: Float = 2f / 3f): Int =
        playVoices(listOf(VoiceClip(src, sampleRate, channels, gain, name, who, vols)))

    /** EX577（PC VOICESTOPFADE=100，envplayer.nut:1127/2039）：语音停止淡出 100 ms */
    @Synchronized
    fun stopVoice() {
        voiceEndAt = 0L
        if (voices.isEmpty()) return
        val old = ArrayList(voices)
        voices.clear()
        for (vt in old) fadeOutAndRelease(vt.t, 100, (volVoice * vt.gain).coerceIn(0f, 1f))
    }

    /**
     * 口型取帧：返回 60fps 包络的索引（调用方负责 coerce 到 vols.size-1）；-1 = 当前没有该角色语音轨。
     * 用 AudioTrack.playbackHeadPosition（实际播放帧）而不是 setLip 后的墙钟：
     * 暂停/解码延迟/后台冻结都不会漂移；语音播完返回 0（闭嘴），避免卡在最后一个口型。
     */
    @Synchronized
    fun voiceLipFrame(who: String): Int {
        var pick: VoiceTrack? = null
        for (vt in voices) if (vt.vols != null && vt.vols.isNotEmpty()) {
            if (who.isNotEmpty() && vt.who == who) { pick = vt; break }
            if (pick == null) pick = vt
        }
        if (pick == null) return -1
        if (who.isNotEmpty() && pick.who != who && voices.size > 1) {
            // 多人同句：名字对不上就不抢别人的嘴型
            return -1
        }
        val pos = runCatching { pick.t.playbackHeadPosition }.getOrDefault(0)
        if (pos >= pick.frames) return 0
        return ((pos.toLong() * 60L) / maxOf(1, pick.sr).toLong()).toInt()
    }

    // ===== EX458（P0-1）：循环音效（PC 的 lse / lse2，world.nut:1849-1863 的 loop:1 + state）=====
    /** 正在播的循环 SE：名字 → 轨道 */
    private val loopSes = HashMap<String, AudioTrack>()

    /** 起一条循环 SE（同名的已经在放就先停掉再来） */
    @Synchronized
    fun playLoopSe(name: String, src: ShortArray, sampleRate: Int = 48000, channels: Int = 1, gain: Float = 1f) {
        // EX459：已经在放的同一条**不要重启**（数据每行都会重新描述一次"当前在播的循环 SE"，
        // 重启就是每句一次爆音/断音）。要换内容时先由 stop 事件把轨停掉。
        if (loopSes.containsKey(name)) return
        val pcm = faded(src, channels)
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(mask(channels))
                        .build()
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        } catch (e: Throwable) { null } ?: return
        try {
            t.setVolume((volSe * gain).coerceIn(0f, 1f))
            t.write(pcm, 0, pcm.size)
            t.setLoopPoints(0, pcm.size / maxOf(1, channels), -1)   // -1 = 无限循环
            t.play()
            loopSes[name] = t
        } catch (e: Throwable) { runCatching { t.release() } }
    }

    /** 停一条循环 SE（PC 的 state=0） */
    @Synchronized
    fun stopLoopSe(name: String) {
        val t = loopSes.remove(name) ?: return
        fadeOutAndRelease(t, 60, volSe)
    }

    /** 全部停（换场景/回标题时兜底） */
    @Synchronized
    fun stopAllLoopSe() {
        for (k in loopSes.keys.toList()) stopLoopSe(k)
    }

    /** 音效：PC 场景 se 池 5 槽（classlist.scn.m.json track:5）；超过时复用最旧轨。EX48-②：加锁 */
    @Synchronized
    fun playSe(src: ShortArray, sampleRate: Int = 48000, channels: Int = 1, gain: Float = 1f) {
        if (ses.size >= SE_CONCURRENCY) {
            ses.removeAt(0)?.let { fadeOutAndRelease(it, 40, volSe) }
        }
        staticTrack(faded(src, channels), sampleRate, channels, AudioAttributes.USAGE_GAME,
            (volSe * gain).coerceIn(0f, 1f))?.let { ses.add(it) }
    }

    /**
     * 首尾 20 ms 交叉淡化做在**原缓冲上**（不复制），返回循环起点（跳过的头部长度）。
     * 原来 copyOfRange 会再造一份 30 MB 的数组，BGM 一切换就是一次大分配 + GC 尖峰，
     * 正好落在「卡顿时爆音」的链条上。
     */
    private fun crossfadeLoopInPlace(src: ShortArray, ch: Int, sampleRate: Int): Int {
        val xf = min(sampleRate * ch / 125, src.size / 4)     // 8 ms：够盖住不连续，又不会把两段无关素材混太深
        if (xf <= 0 || src.size <= xf * 2) return 0
        for (i in 0 until xf) {
            val k = i.toFloat() / xf
            val ti = src.size - xf + i
            src[ti] = (src[ti] * (1f - k) + src[i] * k).toInt().toShort()
        }
        return xf
    }

    /**
     * 放 BGM。EX48-② 加固（真机反馈「播放 music 音乐有崩溃」的代码级排查）：
     *   · 整个函数体包 try/catch ⇒ 任何 AudioTrack 异常都只打 `bgm: play fail`，不再冒到主线程；
     *   · 每条轨道带世代号 [bgmGen] + [BgmTrack.released] 闸门，写线程不会再往已释放的轨道里写；
     *   · 起播前查 `state == STATE_INITIALIZED`，没初始化成功就直接放弃（不再对野轨道 setVolume/play）；
     *   · 起播/停止都在 `@Synchronized` 里换指针，避免两个线程同时 stop/play 造成重复释放。
     */
    @Synchronized
    fun playBgm(src: ShortArray, sampleRate: Int = 48000, channels: Int = 1,
                fadeInMs: Int = 0, gain: Float = 1f) {
        try {
            if (src.isEmpty()) { AppLog.i("Plamemo", "bgm: play fail empty pcm"); return }
            stopBgm()
            bgmGain = gain
            val targetVol = (volBgm * gain).coerceIn(0f, 1f)
            val loopStart = crossfadeLoopInPlace(src, channels, sampleRate)
            val pcm = src
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, mask(channels), AudioFormat.ENCODING_PCM_16BIT)
            // 缓冲区给到 ~0.5 秒：卡顿/GC/解码尖峰时也不至于把 BGM 抽干（欠载 = 那声「啪」的直接来源）
            val halfSecond = sampleRate * channels * 2 / 2
            val bufSize = maxOf(minBuf * 4, halfSecond)
            val t = try {
                AudioTrack.Builder()
                    .setAudioAttributes(attrs(AudioAttributes.USAGE_MEDIA))
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(mask(channels))
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Throwable) {
                AppLog.i("Plamemo", "bgm: play fail build " + e)
                return
            }
            // 建好之后先验状态：初始化失败的轨道后续每一步都可能抛 IllegalStateException
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                AppLog.i("Plamemo", "bgm: play fail state=" + t.state)
                runCatching { t.release() }
                return
            }
            runCatching { t.setVolume(if (fadeInMs > 0) 0f else targetVol) }
            val track = BgmTrack(t, ++bgmGen)
            bgm = track
            bgmRun = true
            bgmAudible = true
            AppLog.i("Plamemo", "bgm start pcm=" + pcm.size + " sr=" + sampleRate + " ch=" + channels + " buf=" + bufSize + "B gen=" + track.gen)
            // 先预写半个 buffer 再 play：避免起播 underrun（那也是「啪」的来源之一）
            var preoff = loopStart
            runCatching {
                val pre = min(bufSize / 2, pcm.size)
                while (preoff < pre) {
                    val n = min(pre - preoff, pcm.size)
                    val w = t.write(pcm, 0, n)
                    if (w <= 0) break
                    preoff += w
                }
            }
            runCatching { t.play() }.onFailure {
                AppLog.i("Plamemo", "bgm: play fail play() " + it)
            }
            val th = Thread {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                var off = preoff
                val chunk = 4096
                try {
                    // 三个闸门：全局在放 / 还是我这一代 / 这条轨道还没交给释放
                    while (bgmRun && track.gen == bgmGen && !track.released) {
                        if (off >= pcm.size) off = loopStart
                        val n = min(chunk, pcm.size - off)
                        if (n <= 0) { off = loopStart; continue }
                        val w = t.write(pcm, off, n)
                        if (w < 0) {
                            AppLog.i("Plamemo", "bgm: play fail write=" + w + " gen=" + track.gen)
                            break
                        }
                        if (w == 0) { Thread.sleep(2); continue }
                        off += w
                        runCatching {
                            val u = t.underrunCount
                            if (u > bgmUnderruns) {
                                bgmUnderruns = u
                                AppLog.i("Plamemo", "bgm underrun #" + u + " (卡顿把 BGM 抽干了)")
                            }
                        }
                    }
                } catch (e: Throwable) {
                    // 走到这里通常就是「轨道已经被释放」—— 正常竞态，不当崩溃
                    AppLog.i("Plamemo", "bgm: play fail writer " + e)
                }
            }
            th.isDaemon = true
            bgmThread = th
            th.start()
            // EX582（R7）：PC music.play(..., time) 的淡入（数据多见 trans.time）
            if (fadeInMs > 0) {
                val ramp = Thread {
                    val t0 = android.os.SystemClock.uptimeMillis()
                    try {
                        while (bgmGen == track.gen && !track.released) {
                            val k = ((android.os.SystemClock.uptimeMillis() - t0).toFloat() / fadeInMs).coerceIn(0f, 1f)
                            t.setVolume(targetVol * k)
                            if (k >= 1f) break
                            Thread.sleep(20)
                        }
                    } catch (e: Throwable) { }
                }
                ramp.isDaemon = true
                ramp.start()
            }
        } catch (e: Throwable) {
            AppLog.i("Plamemo", "bgm: play fail " + e)
        }
    }

    /**
     * 停 BGM。
     * @param fadeMs 淡出时长（默认 500 ms = PC Application.stopBGM(time=500)，application.nut:428-432）。
     *   （MUSIC 页 stopMusic() 仍显式传 500，与此默认一致，system.nut:1622。）
     *
     * EX48-②：换指针与「交出释放」都在锁里做，且**先把 released 闸门拉起来**再交给淡出线程 ——
     * 这样写线程要么已经退出、要么下一圈就看到 released 退出，绝不会再写一条正在被 release 的轨道。
     * 每条轨道只可能被这里交出一次（bgm 换 null 在锁内是原子的），所以不存在重复 release。
     */
    @Synchronized
    fun stopBgm(fadeMs: Int = 500) {
        val cur = bgm
        bgm = null
        bgmRun = false
        bgmAudible = false
        bgmThread = null
        bgmGen++
        if (cur == null) return
        cur.released = true
        // 淡出从当前实际音量（volBgm × bgmGain）起降；以前用 volBgm 会让 gain<1 的曲子瞬间跳高再降
        fadeOutAndRelease(cur.t, fadeMs, (volBgm * bgmGain).coerceIn(0f, 1f))
    }

    @Synchronized
    fun stopAll() {
        stopVoice(); stopBgm()
        for (tt in ses) fadeOutAndRelease(tt, 30, volSe)
        ses.clear()
    }
}
