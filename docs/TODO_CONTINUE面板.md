# CONTINUE → LOAD 面板：状态（2026-11-14，EX338 后）

| # | 需求 | 状态 | 证据 |
|---|---|---|---|
| 1 | 存档**日期**、**章节名**展示 | ✅ | `drawSaveSlotTexts()` 用 **`AreaBox.area`**（层自己的 label：txt01 / _sub），不是 `label`（那是 type=3 实例名）。实测 6 格：「不苟言笑」/2026-01-31 01:01、「陌生的烟花」/2026-02-05 00:33、「第一个搭档」/2026-02-01 01:49、空槽「空」，见 `work/_cfgfix/load8.png` |
| 2 | **翻页**（点 L/R + 滑动，仿 EXTRA album） | ✅ | `saveLoadPageHit()`：y 8..92，x≤132 上一页 / x≥215 下一页；`saveLoadSwipe()`：120 舞台 px、按住 ≤120 帧、**右甩=上一页**。实测 01→02、左滑 `page next` |
| 3 | **退出后黑屏** | ✅ | 点黑区 → `saveLoadClose()` 播 `hide`(16f) → 340 ms 后 `showTitleScreen()`；日志 `close (hide 16f)` → `closed → 回标题`，画面回 Press START |
| 4 | 进入/退出的滑入滑出 | ✅ | `openSaveLoad()` + `saveLoadPhase()`：`show`/`hide` 16 帧（`レイヤ1` x 917→0） |

## 还能再打磨

- 槽位文字现在**居中**在 432×38 / 432×80 的框里；title 与日期之间间距偏大（数据里两个框本来就有间隔，可按原版截图再压）。
- 子行是 12px，我们暂用 16px 图集（没有 12px 字形表）。
- 空槽文案用「空」，原版是 `MESSAGE_NODATA`（中文表 = "无数据"）。
- 翻页没有音效（原版 `seid:cursor`）。

## 下一块：存档（SAVE）面板

见 [存档与CONTINUE差距.md](存档与CONTINUE差距.md) P0-1：游戏内"存档/读档"入口仍是系统 `AlertDialog`，要换成 `pm_saveload` 的 `SAVE` 对象 + 覆盖确认（`YESNO_SAVE_OVER`）+ `DIALOG_SAVE_DONE`。
