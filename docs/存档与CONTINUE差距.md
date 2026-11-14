# 存档与 CONTINUE：现状与差距（2026-11-14）

> **进度更新（2026-11-14 / EX359）**：本文的 P0（LOAD 面板：槽位文字、翻页、进出场、退出淡回）**已完成**，
> 最新状态与后续计划见 [存档面板_现状与计划.md](存档面板_现状与计划.md)。本文继续作为"差距清单"使用。

> 目的：回答"**接下来聚焦存档和 continue 界面，还差哪些**"。
> 结论先行：**CONTINUE → LOAD 主线已经能用原版 `pm_saveload` 面板**；缺的是
> ①**游戏内的存档（SAVE）入口**还是系统对话框、②**槽位文字（标题/日期/空槽）没画**、
> ③**全部存档相关确认框（YESNO_SAVE 等）没接**、④**QUICK LOAD 走的是系统列表**、
> ⑤`quickdata`/`history` 两个字段没落。

## 1. 现状（有代码证据）

| 面 | 状态 | 证据 |
|---|---|---|
| PC 字节格式（systemdata 67,725 B / gamedata 385,026 B） | ✅ | `docs/存档PC格式与Android落地.md` §6.1；`PcSave` / `saveStore` |
| 标题 **CONTINUE → 子层展开**（LOAD / QUICK LOAD） | ✅ | `MainActivity.kt:2667-2675`（`TITLEMENU/show2` 17 帧）；`startGameContinue()` |
| CONTINUE → **LOAD = 原版 `pm_saveload` 面板** | ✅ | `MainActivity.kt:2080-2096`（`saveLoadOpen/saveLoadHit/saveLoadPageHit`）；`StageRenderer.kt:4464-4508` 按 `mstate` 选 SAVE/LOAD/QUICKLOAD 对象 |
| LOAD 面板翻页（手动 0..9 页） | ✅ | `loadPage` + `saveLoadPageHit()`（`StageRenderer.kt:10370`） |
| 6 格**缩略图**（178×100 RGB24） | ✅ | `drawSaveSlots()`（`StageRenderer.kt:4133`），矩形取自数据 `thumbnail_01..06` |
| 槽位**文字**（标题 16px / 日期时间 12px / 空槽 `MESSAGE_NODATA`） | ❌ | `drawSaveSlots()` **只画缩略图**，没有 drawTextRun；数据里 `motioninfo` 的 `text1..6`/`text1_sub..` 也没用 |
| 游戏内"存档"入口 | ⚠️ 系统对话框 | `MainActivity.kt:873/1446` → `showSlots()` → `AlertDialog` |
| 游戏内"读档"入口 | ⚠️ 系统对话框 | 同上（`loadQuick()` 也是 `AlertDialog` + ListView，`MainActivity.kt:3442-3480`） |
| QUICK LOAD = 原版 QUICKLOAD 面板 | ❌ | 现在列 `save/0001/savedata_10..19` 的**系统列表**；原版是 `pm_saveload` 的 `QUICKLOAD` 对象 |
| 存档/读档的**确认框** | ❌ | `YESNO_SAVE` / `YESNO_SAVE_OVER` / `YESNO_LOAD` / `YESNO_QSAVE` / `YESNO_QLOAD` 一条都没弹（文案已在 `systemtext.json`，见 [弹窗文案表](弹窗文案表.md)） |
| 存档成功/失败提示（`DIALOG_SAVE_DONE` / `DIALOG_SAVE_FAILED`） | ⚠️ 部分 | `sysSaveOnExtraExit()` 用 `DIALOG_SAVING`；`DIALOG_SAVE_DONE/FAILED` 只在读档/系统保存路径里零星用到 |
| `title0.quickdata`（systemdata 里 64,171 B 的完整 gamedata） | ❌ | 读：不读；写：恒 0（`docs/存档系统.md` §2.1） |
| `history`（50 条属性快照，回想跳转用） | ❌ | 恒 0 条 |
| 自动存档轮转 `title0.autopoint` | ⚠️ | 读但没有按 PC 的轮转规则写回 |
| CONTINUE 在**没有存档**时该不该可点 | ❓ | 原版 `checkOpen()` 会拦；我们没核对过 |

## 2. 差距清单（按"用户能看到"排序）

### P0 — 存档界面本身还是系统对话框（最刺眼）

1. **游戏内 SAVE 走原版 `pm_saveload` 面板**
   - 面板对象 `SAVE` 已经在 `StageRenderer` 里能画（`picks` 支持 SAVE/LOAD/QUICKLOAD），只差"从游戏内打开"和"点了格子的写入逻辑"。
   - 需要：`openSavePanel()` → `setScreen("pm_saveload", "SAVE")`；点格子 → 覆盖确认 → `saveStore.writeSlot()` → `DIALOG_SAVE_DONE`。
2. **槽位文字**（6 格 × 标题 / 日期时间 / 空槽）
   - 数据：`motioninfo` 里 `text1..6`（fontSize 16，`color 4286743170`）与 `text1_sub..6_sub`（12px），`word_break=false`；空槽文案 `MESSAGE_NODATA`。
   - 现在 `drawSaveSlots()` 只贴缩略图 ⇒ 面板上 6 个格子是**空白框**。

### P1 — 确认框与提示

3. **存档覆盖确认**（`YESNO_SAVE_OVER` / `YESNO_SAVE`）、**读档确认**（`YESNO_LOAD`）、**快速保存/读取**（`YESNO_QSAVE` / `YESNO_QLOAD`）全部要接（EX335 的 `setDialogYesNo` 已经有壳，只差点按钮的命中 —— 见进度总览 194）。
4. `DIALOG_SAVE_DONE` / `DIALOG_SAVE_FAILED` / `DIALOG_LOAD_FAILED` 的"结果提示"要按 PC 的时机弹。

### P2 — QUICK LOAD / QUICK SAVE

5. **QUICK LOAD 用原版 QUICKLOAD 面板**（现在是系统列表）；`saveLoadPageHit` 的页区间要区分手动页与自动页。
6. **QUICK SAVE**：`envplayer.nut:7227 cmdQuickSave()` → 直接写 `save/0001` 自动页 + `YESNO_QSAVE` 确认；以及 `title0.quickdata` 是否要同步写。

### P3 — 数据完整性

7. `title0.quickdata`（QUICK SAVE 的完整快照）读写。
8. `history`（50 条快照）——回想跳转/选项回溯用。
9. `autopoint` 轮转规则。
10. CONTINUE 的空状态（无存档时按钮灰/不可点）。

## 3. 建议的施工顺序（两轮）

- **第 1 轮（存档界面）**：P0-1 + P0-2（SAVE 面板 + 槽位文字）→ 出包、逐像素截图对照。
- **第 2 轮（确认与快速）**：P1（确认框，依赖弹窗按钮命中修好）+ P2（QUICKLOAD 面板 + QUICK SAVE）→ 再补 P3。

> 依赖：P1 的确认框要先修好"点按钮"（进度总览 194 里 `dialog tap → -1` 那条），否则确认框只能键盘。
