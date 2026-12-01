package com.plamemo.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * EX564：厂商「游戏助手 / 游戏空间」入口的统一尝试器。
 *
 * 背景：vivo / 小米 / 华为 / OPPO / 荣耀 / 三星 的游戏模式入口都是**厂商私有、未公开**的
 * （action 名、类名随 ROM 版本变，部分组件 exported=false），所以这里不承诺能拉起，只做：
 *   ① 按品牌顺序列出候选（组件优先、action 兜底）；
 *   ② 先看包是否安装，再尝试 start，全部 try/catch；
 *   ③ 把结果写日志（哪一条成功/为什么失败），方便真机排查。
 *
 * 注意：拉起的是**别的 App 的界面**，会把本游戏切到后台；建议只在用户主动点击时调用。
 */
object GameAssistantLauncher {

    data class Candidate(
        val label: String,
        val pkg: String,
        val cls: String? = null,
        val action: String? = null
    )

    /** 候选表（顺序 = 尝试顺序；先组件、后 action，最后才是旧 action 兜底） */
    fun candidates(): List<Candidate> = listOf(
        // ---- vivo / iQOO ----
        // 2026-12-02 真机（vivo V2548A / Android 16 / OriginOS）：`com.vivo.game` **不存在**，
        // 实际是 `com.vivo.gamespace`（游戏空间）与 `com.vivo.gamecube`（游戏魔盒）。
        Candidate("vivo 游戏空间", "com.vivo.gamespace", "com.vivo.gamespace.ui.splash.GameSpaceSplashActivity"),
        Candidate("vivo 游戏空间(Jump)", "com.vivo.gamespace", "com.vivo.game.ui.OpenJumpActivity"),
        Candidate("vivo 游戏魔盒", "com.vivo.gamecube", "com.vivo.gamecube.GameCubeMainActivity"),
        // 老机型/老 ROM 的包名，保留兜底
        Candidate("vivo 游戏空间(旧包名)", "com.vivo.game", "com.vivo.game.gameview.GameMainActivity"),
        // ---- 小米 / 红米 ----
        Candidate("小米游戏加速", "com.miui.gamebooster", action = "com.miui.gamebooster.action.SHOW_GAME_BOOSTER"),
        // ---- 华为 / 荣耀(旧 EMUI) ----
        Candidate("华为游戏空间", "com.huawei.gameassistant",
            "com.huawei.gameassistant.gamespace.activity.GameSpaceMainActivity"),
        Candidate("华为游戏助手", "com.huawei.gameassistant",
            "com.huawei.gameassistant.views.GameassistantMainActivity"),
        Candidate("华为(旧 action)", "com.huawei.gameassistant",
            action = "com.huawei.gameassistant.intent.action.GAME_ASSISTANT_ENTRY"),
        // ---- 荣耀 MagicOS ----
        Candidate("荣耀游戏助手", "com.hihonor.gameassistant"),
        // ---- OPPO / 一加 / realme ----
        Candidate("OPPO 游戏助手", "com.oplus.gameassistant"),
        Candidate("OPPO 游戏助手(旧)", "com.coloros.gameassistant"),
        // ---- 三星 ----
        Candidate("三星 Game Launcher", "com.samsung.android.game.gamehome")
    )

    fun isInstalled(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    /** 尝试一条候选；成功返回 true 并写日志 */
    fun tryLaunch(ctx: Context, c: Candidate): Boolean {
        val intent = Intent()
        if (c.cls != null) {
            intent.component = ComponentName(c.pkg, c.cls)
        } else {
            intent.action = c.action
            intent.setPackage(c.pkg)
        }
        // 厂商要求的"当前游戏包名"：三个常见 key 都塞上，谁认识谁取
        intent.putExtra("pkgName", ctx.packageName)
        intent.putExtra("package_name", ctx.packageName)
        intent.putExtra("packageName", ctx.packageName)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            // 显式组件/带 package 的 action 都要先看能不能解析（Android 11+ 需要 manifest 的 <queries>）
            val resolved = ctx.packageManager.resolveActivity(intent,
                PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DEFAULT_ONLY)
            if (resolved == null) {
                AppLog.i("Plamemo", "gameassist: " + c.label + " 无法解析（组件不存在/未导出/无 <queries>）")
                false
            } else {
                ctx.startActivity(intent)
                AppLog.i("Plamemo", "gameassist: " + c.label + " → 已拉起（" + c.pkg +
                    (c.cls?.let { "/" + it } ?: "") + "）")
                true
            }
        } catch (e: Exception) {
            AppLog.i("Plamemo", "gameassist: " + c.label + " 失败：" + e.javaClass.simpleName + " " + e.message)
            false
        }
    }

    /** 依次尝试所有候选，返回第一个成功的 label（都失败返回 null） */
    fun openBest(ctx: Context): String? {
        for (c in candidates()) {
            if (!isInstalled(ctx, c.pkg)) continue
            if (tryLaunch(ctx, c)) return c.label
        }
        AppLog.i("Plamemo", "gameassist: 本机没有可用的厂商游戏助手入口")
        return null
    }
}