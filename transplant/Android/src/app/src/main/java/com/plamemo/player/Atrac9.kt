package com.plamemo.player

/**
 * ATRAC9 -> PCM(交错 S16) 解码器。wav 必须是一段完整的 RIFF/WAVE。
 *
 * ⚠ 原生库只有 arm64-v8a / armeabi-v7a 两套（FFmpeg 最小集是照这两个 ABI 交叉编译的）。
 *    x86_64 模拟器上 System.loadLibrary 会抛 UnsatisfiedLinkError —— 这里吞掉并置 available=false，
 *    让播放器还能跑（画面/文字/流程/存档全可用），只是没有声音；而不是一进游戏就崩。
 */
object Atrac9 {
    val available: Boolean = runCatching { System.loadLibrary("atrac9dec") }.isSuccess

    external fun nativeDecode(wav: ByteArray): ShortArray?
    external fun nativeLastSampleRate(): Int
    external fun nativeLastChannels(): Int

    fun decode(wav: ByteArray): ShortArray? = if (available) runCatching { nativeDecode(wav) }.getOrNull() else null
    fun sampleRate(): Int = if (available) runCatching { nativeLastSampleRate() }.getOrDefault(48000) else 48000
    fun channels(): Int = if (available) runCatching { nativeLastChannels() }.getOrDefault(1) else 1
}
