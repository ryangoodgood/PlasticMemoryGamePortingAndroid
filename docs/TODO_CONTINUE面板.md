# CONTINUE → LOAD 面板：还差什么（2026-11-14，EX337 后）

> 用户本轮点名的 5 条 + 实际状态。

| # | 用户要的 | 状态 | 证据 / 位置 |
|---|---|---|---|
| 1 | 存档**日期**、**章节名**要展示 | ❌ 画不出来 | 文字已灌进渲染器（`load panel texts: page=0 -> 「不苟言笑」/2026/01/31 01:01 …`），`drawSaveSlotTexts()` 空转；`areaBoxes()` 的 label 形态待查（有一版宽松过滤能画但画两份并压在缩略图上） |
| 2 | 存档**图片**显示对不对 | ✅ 位置对，内容待与 PC 对照 | 矩形来自 `thumbnail_01..06`（178×100），日志 `thumbnail_01=78,104 178.0x100.0`；空槽显示面板自带的 PM 水印（不是我们的占位图） |
| 3 | **翻页** | ⚠️ 有实现、待实测 | 数据 `motioninfo[19]/[20]` = `filePageDown/Up(loop=true)`；代码 `saveLoadPageHit()` + `applyLoadPage()`（0..9 手动 / 10..19 自动），顶部 `L ◀ 01/10 ▶ R` 已画 |
| 4 | 进入/退出的**动态效果** | ✅ 已接（待肉眼确认） | `openSaveLoad()` + `saveLoadPhase()`：`show` 16 帧（`レイヤ1` x 917→0 滑入）/ `hide` 16 帧；以前固定画 `normal` |
| 5 | 退出由**点黑色区域**实现 | ✅ 已接（待肉眼确认） | `saveLoadOutside()`（0017 窗口 915×476，舞台 x∈[45,960] y∈[14,490]）→ `saveLoadClose()` 播 `hide`；原版是 B 键 `motion:"hide"`（`motioninfo[21]`） |

## 下一轮的施工顺序

1. **先修 #1**：在 `drawSaveSlotTexts()` 里把 `areaBoxes()` 返回的 `label/x/y/w/h/opa` 前 24 条打进日志（一次），确认：
   - label 到底是 `txt01` 还是带前缀；
   - 一个 label 是不是返回两块（当初"画两份"的来源）；
   - `opa` 是不是 0（如果是，文字会被画成全透明）。
2. 修好后按数据里的 `txt0N`（16px）/ `txt0N_sub`（12px）画：**居中对齐**（数据里 txt 中心在缩略图右侧），空槽画 `MESSAGE_NODATA`。
3. 12px 目前没有对应图集，先用 16px 顶替；要精确就补一套 12px 字形表。
4. 实测 **#3 翻页**：点 `◀ / ▶` 是否翻页、页号是否变、缩略图是否刷新。
5. 之后才回到 **存档（SAVE）** 面板（游戏内入口仍是系统对话框，见 [存档与CONTINUE差距.md](存档与CONTINUE差距.md)）。
