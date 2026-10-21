# EXTRA 移植完成度清单（按脚本规格逐项对照）

> 目的：把"EXTRA UI 移植完成"拆成**可判定**的条目，每条都指向脚本依据与可复跑证据。
> 判定口径：**行为/位置/取值必须能回到 `override.nut` 行号或 psb/json 字段**；拿不到就标"不知道"，不算完成。
> 最近更新：2026-10-22（第 5 轮）

## 一、面板：ALBUM（`pm_extra_album` / `album`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| A1 | 9 格缩略图由 `bt_00..08` 的 `no`(=CG下标+1) 决定 | L3260-3286 | ✅ | `work/_shots_extra/album.png` |
| A2 | 未读才显示 NEW（`::new`） | L3277-3284 | ✅ | 同上（红 NEW 在格左上） |
| A3 | 页码四位由 `cur_x0/cur_0x/max_x0/max_0x::count` | L3597-3606 | ✅ | 同上（01/10） |
| A4 | 超出条目数的格子隐藏（`setDisable`=1） | L3262/L3268 | ✅ | 89 条 / 10 页，末页余格不显示 |
| A5 | 翻页：另一组 `bt_09..17` 预填 + `left`/`right` | L3295-3362 | ✅ | `work/_ux/t9/t017.png`（两组 9 格同帧） |
| A6 | 左右键 512/256 与横向 flick(120px) | L3375-3404 / L3413-3440 | ✅ | `tools/accept_start.py` 翻页项 |
| A7 | 点格子 → CG 查看器（13 帧防误触） | L3562 / L3545-3570 | ✅ | 验收「ALBUM 格 1 → 打开 CG」 |

## 二、面板：MUSIC（`pm_extra_music` / `music`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| M1 | 5 行曲名来自 `bt_01..05::no`（帧号） | L4349-4362 | ✅ | `work/_shots_extra/music.png` |
| M2 | 正在播放行 `::playing`=1（‖ 图标） | L4638-4672 | ⏳ | 待 ex8 复核 |
| M3 | 选中行 `select`=1（高亮底板） | motionpanel L849-910 | ⏳ | 待 ex8 复核 |
| M4 | `♪NOW PLAYING`（`bt_panel/nowplaying` 121 帧） | 数据 | ⏳ | 待 ex8 复核 |
| M5 | 竖滑滚动（`up/down` 80px/20帧，`*_scroll` 80px/30帧） | L4370-4421 | ⏳ | 待 ex8 复核 |
| M6 | 滑块位置由连续参数 `slider`(=pos/max) | L4366-4367 | ✅ | 截图中滑块随滚动移动 |
| M7 | 点行 → 播 BGM | L4602 / L4638 | ⚠️ | 瘦包无音频，全量包待验 |

## 三、面板：MOVIE（`pm_extra_movie` / `movie`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| V1 | 8 格缩略图（`no`=下标+1） | L5160-5187 | ✅ | `work/_shots_extra/movie.png` |
| V2 | 第 9 格整格不可见（`disable`=1 ⇒ 数据里 opa=0） | L5166/L5172 | ✅ | 同上（右下为空） |
| V3 | 未读 NEW | L5178-5185 | ✅ | 同上 |
| V4 | 聚焦框 `waku_b`（`select`=2 ⇒ `thumbnail/over`） | 数据 + motionpanel | ✅ | 同上（第 1 格蓝框） |
| V5 | 点格 → 播影片（13 帧防误触 + 等 `hide2` 播完） | L5219-5222 / L5061-5067 | ⚠️ | 瘦包无影片，全量包待验 |
| V6 | cancel 收起（播片中不可用） | L5242-5251 | ✅ | 验收返回栈项 |

## 四、面板：MEMORY / DIARY（`pm_extra_memory` / `memory`、`pm_extra_diary` / `diary`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| D1 | 21 格（7×3，`bt_00..20` 0 基） | L5391-5396 | ✅ | `work/_shots_extra/diary_allseen.png` |
| D2 | 类型图标 `type`（`ontype` 帧 0..4） | L5510-5515 | ✅ | 同上（书/咖啡杯） |
| D3 | 小标题 `comment`（`oncomment` 帧 1..81） | L5517-5522 | ✅ | 同上 |
| D4 | 未读 NEW（`unread` ⇒ `onunread`） | L5410 | ✅ | 同上 |
| D5 | 三元素相对偏移来自嵌套 coord（-27 / +25），未归一化 | 数据 `bt_memory/off` | ✅ | 同上 |
| D6 | 滚动：键 64/128 边界、拖动 Δy/80 夹 [0,9]、`*_scroll` 仅拖动 | L5533-5565 / L6207-6230 | ⏳ | 待 ex8 复核 |
| D7 | 点格 → 正文页（13 帧防误触） | L5619-5622 | ✅ | `work/_shots_extra/diary_page4.png` |
| D8 | 正文 = 81 张预渲染图，按 `page/text_base` 选帧 | L5775 | ✅ | 同上（`text:tex#002/0003`） |
| D9 | 正文翻页 512/256 + flick，`prev`/`next` 16 帧 | L5750-5816 | ✅ | 页脚 L/R 键 + 日志 |
| D10 | 返回 → 回 MEMORY（不回 EXTRA 菜单） | L6767-6771 | ✅ | 验收返回栈项 |

## 五、EXTRA 菜单与全局

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| G1 | 进 EXTRA 不选中任何一行 | L6645-6646 | ✅ | `work/_ux/hub2.png` |
| G2 | 点一行即选中并展开该页 | L6645 起 | ✅ | 验收标签项 |
| G3 | 收起后选中保持（由 `m_extra_status.mode` 决定） | L3058 / L6645 | ⚠️ | 与规格 §6 记录有出入，见 §七 |
| G4 | 面板 `show`/`hide` 过渡（31 帧，无跳帧） | motionpanel L4991 | ✅ | 逐帧录屏 `work/_ux/ent6` |
| G5 | 顶部工具条只属于 ADV，不在 EXTRA/标题出现 | 原版无此 UI | ✅ | `work/_shots_extra/diary_page4.png`（无 bar） |
| G6 | 新存档四页全空 = 原版行为? | 待取证 | ⏳ | 待 ex8 结论 |

## 六、可复跑命令

```powershell
python tools/accept_start.py     # 21 项行为（瘦包固定 1 项 FAIL: BGM 无音频）
python tools/verify_start.py     # 1:1 逐像素（标题卡/菜单）
python tools/shot_extra.py       # 四页截图 + 2x2 对照图
```

## 七、已知差异 / 不知道（不算完成，但不阻塞）

1. **收起后"红色选中是否保持"**：规格 §6 说脚本把 `page=-1`、每次进菜单 `focus` 清零；但用户实机观察"取消后红色选中不变"。
   两者可以同时成立（**菜单行高亮**由 `m_extra_status.mode` 保持，**面板内焦点/页码**被清零）。我们按用户观察实现菜单行保持，面板状态重置 —— 与脚本不冲突，待逐帧再核。
2. **全新存档的解锁态**（G6）：`isCgOpen/isMusicOpen/isMovieOpen/isCgView` 的初值来源未完全对齐（`unlocks.json` 只导出了部分位图）。
3. **BGM 循环长度**：`config/musicdata.psb` 不在提取目录。
4. **键位数值 ↔ 物理键**：脚本只有位值，无名字（`cancel` 例外：`bind:"B"`）。
