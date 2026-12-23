package com.plamemo.player

/**
 * ATRAC9 -> PCM(交错 S16) 解码器。wav 必须是一段完整的 RIFF/WAVE。
 *
 * ⚠ 原生库只有 arm64-v8a / armeabi-v7a 两套（FFmpeg 最小集是照这两个 ABI 交叉编译的）。
 *    x86_64 模拟器上 System.loadLibrary 会抛 UnsatisfiedLinkError —— 这里吞掉并置 available=false，
 *    让播放器还能跑（画面/文字/流程/存档全可用），只是没有声音；而不是一进游戏就崩。
 *
 * 线程安全（审查项 5）：C++ 侧的 g_sampleRate/g_channels 是跨调用全局，原来 decode / sampleRate /
 * channels 分三次 JNI，并发解码会读到别的片段的声道/采样率。现在：
 *  - nativeDecode + 两个元数据读取在同一把锁里完成；
 *  - 元数据写到调用线程的 ThreadLocal，sampleRate()/channels() 只读本线程上一次 decode 的结果。
 * 不改 .so 也能保证 BGM/语音/Gallery 并发解码时 sr/ch 与自己的 PCM 一致。
 */
object Atrac9 {
    private val lock = Any()
    private val lastMeta = ThreadLocal<IntArray>()
    val available: Boolean = runCatching { System.loadLibrary("atrac9dec") }.isSuccess

    external fun nativeDecode(wav: ByteArray): ShortArray?
    external fun nativeLastSampleRate(): Int
    external fun nativeLastChannels(): Int

    fun decode(wav: ByteArray): ShortArray? = synchronized(lock) {
        if (!available) return null
        val pcm = runCatching { nativeDecode(wav) }.getOrNull() ?: return null
        val sr = runCatching { nativeLastSampleRate() }.getOrDefault(48000)
        val ch = runCatching { nativeLastChannels() }.getOrDefault(1)
        lastMeta.set(intArrayOf(sr, ch))
        pcm
    }

    /** 本线程最近一次 decode 的采样率（没解过则回退 48000）。 */
    fun sampleRate(): Int = lastMeta.get()?.getOrNull(0) ?: 48000
    /** 本线程最近一次 decode 的声道数（没解过则回退 1）。 */
    fun channels(): Int = lastMeta.get()?.getOrNull(1) ?: 1
}
