package com.plamemo.player

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.os.Build
import android.view.WindowManager

/**
 * EX566：**应用内自助性能模式**（不依赖厂商游戏空间名单）。
 *
 * 背景：vivo/华为等的"自动识别游戏"是**云端名单**（见进度总览 395），本地改包骗不过去；
 * 但平台自己的 GameManager 是认我们的（manifest 有 `android:appCategory="game"`，
 * `cmd game list-modes com.plamemo.player` 能列出 performance）。所以这里直接走平台 API：
 *
 *   1. `FLAG_KEEP_SCREEN_ON`：看剧情/挂机时别自动锁屏；
 *   2. `Window.setSustainedPerformanceMode(true)`（API 24+）：告诉系统我们要长时间跑，别一热就降频；
 *   3. `GameManager.getGameMode()`（API 31+）：读系统当前给我们的模式（2 = performance），写日志；
 *   4. `GameManager.setGameState(...)`（API 31+）：进游戏时报告"正在不可中断的游戏玩法"，退到后台报 NONE ——
 *      系统据此决定要不要给性能/温控优待。
 *
 * 高刷（preferredDisplayModeId / Surface.setFrameRate）在 MainActivity 的 hz 逻辑里，不在这里。
 */
object PerfMode {
    /** `--ei perf 0` 可整体关掉（排查对比用） */
    @Volatile var enabled = true

    @Volatile private var gameManager: GameManager? = null

    fun apply(activity: Activity) {
        if (!enabled) return
        runCatching { activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val ok = runCatching { activity.window.setSustainedPerformanceMode(true) }.isSuccess
            AppLog.i("Plamemo", "perf: sustainedPerformanceMode=" + ok)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val gm = activity.getSystemService(GameManager::class.java)
                gameManager = gm
                AppLog.i("Plamemo", "perf: GameManager 当前模式=" + (gm?.gameMode ?: -1) +
                    "（1=standard 2=performance 3=battery 0=unsupported）")
            }
        }
        setPlaying(activity, true)
    }

    /** 进游戏 = MODE_GAMEPLAY_UNINTERRUPTIBLE；切后台 = MODE_NONE（API 31+） */
    fun setPlaying(activity: Activity, playing: Boolean) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            val gm = gameManager ?: activity.getSystemService(GameManager::class.java) ?: return
            val mode = if (playing) GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE else GameState.MODE_NONE
            gm.setGameState(GameState(!playing, mode))
            AppLog.i("Plamemo", "perf: setGameState playing=" + playing + " mode=" + mode)
        }
    }
}