# EXTRA / CONFIG / HELP —— 未完成任务与进度

> 最后更新：2026-10-23（对应提交 `4eae7d5` + revert 之后的包：`out/pm-player-*20261023.apk` 16:37）
> 这份文档只记「还没做 / 做到哪」，历史实现细节见 `docs/EXTRA面板移植.md`、`docs/EXTRA移植完成度.md`、
> `docs/spec/EXTRA_ALBUM_MUSIC_规格.md`、`docs/spec/EXTRA_MOVIE_MEMORY_规格.md`、`docs/spec/CONFIG_HELP_规格.md`
> （若文件名不同，以 `docs/spec/` 目录实际文件为准），以及各轮工作笔记 `work/_ex*_notes.md`。

---

## 一、当前一句话状态

**EXTRA 六个面板、CONFIG、HELP 的界面本体与主要交互已完成并通过验收（21 项里仅「瘦包无音频的 BGM 出声」失败）。**
剩下的都是**过渡动画的细节**与**一处音乐生命周期**，共 4 项，全部列在下面第二节。

---

## 二、未完成任务清单（按建议实施顺序）

### ① 点 CG 时先把蓝色焦点框移到该格，再打开 【未单独做：与 ② 同源】
- **期望**：点 ALBUM 的某个格子 → **蓝框先落到该格**（可见一帧以上）→ 再开始淡出到黑、显示 CG。
- **现状**：`MainActivity.dispatchExtra` 里已经调了 `renderer.extraSetPageFocus(i)`，但**同一帧**就启动转场，
  蓝框来不及被看见（视觉上等于"没移动"）。
- **落点**：`Android/.../MainActivity.kt` 的 `dispatchExtra`（`when (tab)` 的 `0 ->` 分支）；`StageRenderer.extraSetPageFocus`。
- **做法建议**：`extraSetPageFocus(i)` 之后延迟 N 帧（用 GL 帧计数，`frameCount` 差，**不要用毫秒**）再 `startFade { … }`；
  N 的取值从数据里 `cursor_*`/`over` 的关键帧推（不要拍脑袋），推不出就先用 1 帧并注明"暂定"。
- **验收**：逐帧像素证明"蓝框在该格出现 ≥1 帧 → 才变黑"。

### ② 四个面板格子的「按下闪一下」（press）不可见 【代码在，但有 bug】
- **期望**：点格子/行时，该格先闪一下（原版 `MotionButton.onPress`，`motionpanel.nut:1206-1217`：`setSelect(4)`）。
- **现状**：`StageRenderer.extraPressCell()` / `tickPress()` / `extraPanelVars` 里 `"bt_NN::select" = 4f` 都已实现，
  三个根因（`work/_ex25_notes.md` §1.3–1.5 已逐条实测）：
  ① **`color` 位从来没实现**（决定性）：press 的 13 帧里唯一在变的是"白色副本"层的 `color` 位
     （`{"color":-1,"mask":512}`，`0x200` = color 位），渲染器只解析出 `hasColor/bmExplicit` 却**不拿它算混合**
     ⇒ 13 帧逐帧像素完全一样（实测整行均值 225.73 恒定，`work/_ex25_shots/bug_before_row1_seq.png`）。
  ② **"13 帧"数的是墙钟**：`framesSince()`（`StageRenderer.kt:1342`）= `ms/16.7`，60 fps 下 13 帧 = **217 ms**
     （**不是 13 ms** —— 旧文档「≈13 毫秒」是误判）；掉到 45 fps 时这 217 ms 只画得出约 9 帧，
     数据里第 3 段（t=8..11 的第二次闪）被截掉（实测相位串 `1111 0000 1`）。
  ③ **首帧差一帧**：`extraPressCell` 在 UI 线程写值，可能落在 GL「算完 vars、还没采样」之间 ⇒ 多一帧 `press=1 add=0`。
- **修法**（`9b651d8` 里已做过、随后被 revert，可用 `git show 9b651d8` 整段搬回；细节 `work/_ex25_notes.md` §1.4–1.5）：
  - `MotionDoc.Content`/`Part` 补 `color: Int`（只在 `mask` 的 0x200 位存在时读；**不插值**，整段沿用段首帧判定，
    这正是"4 帧亮 / 4 帧灭"的节拍）；
  - `StageRenderer.blendFor()`：`!bmExplicit && hasColor && color == -1` → **17（加法）**；
    22 个灰色 tint 帧（`0x666666FF`/`0x999999FF`）**不在此列**，保持原样；
  - press 的 13 帧改成**数渲染帧**（`pressFrame0 = frameCount` 在 GL 线程锁存，`tickPress` 比 `frameCount`）；
    锁存只发生在 `extraPanelVars` 调用的那个函数里，探针只读不锁（根因 ③）；
  - 新增 `--ei celldbg 1` 按格取证探针（打印该格真进部件表的部件 + `blendFor()` 后的实际混合）。
- **数据依据**：album/movie 的 `thumbnail/press`、music 的 `bt_panel/press`、memory 的 `bt_memory/press`；
  闪层只在前 **13 帧**（`t=0..12`）；**不能用 `lastTime`**（album/movie 是 74，t=13 之后是 over 收尾）。
- **与 ① 的关系**：press 里的 `waku_b` 层就是蓝框本身（`album#000/album_movie_active`、`opa:200`、`t=0..12`），
  所以 press 一旦能看见，蓝框天然在该格出现 13 帧、之后才开始转场 ⇒ **① 与 ② 同源**，② 修好后只需确认
  `extraSetPageFocus(i)` 在 press 之前调用（顺序已在 `dispatchExtra` 里）。
- **验收**：四类格子各一次逐帧像素（ALBUM 格 / MOVIE 格 / DIARY 格 / MUSIC 行），
  判据是 13 帧分成 **4 亮 / 4 暗 / 4 亮 / 1 暗**、加法相位比中间亮 **+3.0 ~ +8.0**、日志相位串 `1111000011110`
  （EX25 已跑出这组数：ALBUM +7.97/+6.76、MUSIC +7.61/+7.62、MOVIE +4.99/+5.68、DIARY +3.63/+2.96）。

### ③ MUSIC：关闭右侧容器后应暂停播放 【未做（实现被回滚）】
- **期望**：关闭容器**动画播完之后**暂停 BGM；**重新打开时该行显示"未播放"**。
- **现状**：点 BGM 会播放，但收起容器后**继续放**。
- **已被回滚的实现**（在 `9b651d8` 里，可直接照搬）：
  - `StageRenderer` 的 `hideDone` 分支里（约 L2334-2346）设 `musicSel = -1`，并通过 `onExtraPageClosed` 回调宿主；
  - `MainActivity` 顶部接 `renderer.onExtraPageClosed = { pkg -> … }` → `AudioPlayer.stopBgm(500)`（500 ms 淡出）；
  - 出处：`override.nut:4867`（`stopMusic()` 在 `setMotion("hide")` 之前）+ `system.nut:1620-1625`（`musicObj.stop(500)`）。
- **我们与脚本的差异**：脚本是"淡出与 hide 同时开始"，用户要求"动画结束后才停"⇒ 挂在收尾那一拍，笔记需注明此差异。
- **验收**：日志 `music: 容器关闭完成 → 暂停 BGM`；重开截图该行不再显示播放态。

### ④ 退出 CG 应为「进入 CG 的反向逐帧」 【未做（上一版会导致卡死，已回滚）】
- **期望**：关 CG 时 **CG 逐渐变黑（≈32 帧）→ 然后 EXTRA 面板逐渐出现**，与进入时镜像。
- **现状**：关闭只做贴图淡出（31 帧，`done()` override.nut:3888-3897），没有"黑 → 面板出现"这一段。
- **规格已查清（2026-10-23 只读取证，`work/_r26_spec_cgclose.md` §2–§4）**：
  - **黑不是新来的，它一直在**：`cgview/show` 把 `base`（32×32 全黑 icon × 30×17 × 32 px = **960×544 纯黑**）
    从 `opa:0` 拉到 **255 并保持**；关闭时是 `cgview/hide`（`lastTime=31`）把它 255→0，**面板就是这一段露出来的**。
  - **必须两拍顺序执行**（共 63 帧 ≈1.05 s @60fps）：
    A) 贴图 `fade_out` **32 帧**（每帧 −8，`override.nut:3854-3871`，`done()` :3888-3897），此时黑满；
    B) 再播 `cgview/hide` **31 帧**（t=0 黑 255 → t=30 黑 0）。
    **绝不能并行**——现在实现就是并行（`drawExtraCg` 里 `cgview/hide` 与贴图淡出同帧起播），所以面板提前透出。
  - **面板不重播 `show`**：`execCgView`（`override.nut:6692-6710`）只是 new 一个面板叠上去，
    ALBUM 被嵌套 `open()` 冻结在"点格子那一帧" ⇒ 关闭后**页码/焦点/选中都不变**，只有 `setupPanel()`
    刷掉 NEW 角标（`:3581-3594`）。重播 show 或重置状态都是错的。
- **⚠️ 已知坑（务必避免重犯）**：
  - 被回滚的 `9b651d8` 版本用"**黑保持到面板可画（判据）**"实现，结果**关闭 CG 直接卡死**：
    脚本里的等待**只有帧数驱动**（`fade_out` 的 `::sync()` 一帧一次；`open()` 的 `do{work()}while(_motionWork||getMotionPlaying)`
    等 hide 播完），**没有任何就绪回调**；而关闭时 ALBUM 的 `work()` 已被冻结 ⇒ 判据永不成立，
    安全超时又是帧计数、渲染停下来就永远等不到。重做时：**判据只用帧数**，超时用墙钟并带兜底放行。
  - **数据坑**：真正的 motion 数据在 `Android/assets/motion/pm_extra_cgview/pm_extra_cgview.json`；
    根目录同名 `assets/pm_extra_cgview.json` 是 `{w,h,states,textBoxes}` 另一套格式（只有 1 帧），别拿错。
- **验收**：进入/退出两条亮度曲线**对称**（同帧数、同方向）；关闭**两拍顺序**（先 32 帧图→黑、后 31 帧黑→面板）；
  关闭后**不得卡死**（连点两次返回也要当场收尾）；关闭后**页码/焦点/选中不变**（只有 NEW 角标被刷新）。

---

## 三、已确认完成（不需要再动）

| 模块 | 状态 | 备注 |
|---|---|---|
| EXTRA 菜单（左侧标签板 + 进出场 `BG/show`24 / `hide`31） | ✅ | 淡出到黑 → 菜单渐显 |
| ALBUM / MUSIC / MOVIE / DIARY 四个页面板 | ✅ | 含滚动、选中态、NEW 角标、翻页、未解锁门 |
| CG 查看器（打开 / 横甩换变体 / 关闭 / 进转场） | ✅ | 关闭动画即 `done()`；缺的是"反向逐帧"（见 ④） |
| MOVIE 播放（点格子开播 / 单击停播） | ✅ | 淡出到黑 → 直接播放（不淡入） |
| CONFIG（四页签、四页条目、改值写回、YESNO_INIT 确认框、点按页签/行/滑条） | ✅ | 见 `docs/spec` 与 `work/_ex1*_notes.md` |
| HELP（`help_title` 单张预渲染图） | ✅ | 脚本里无分页、唯一按钮是 `bind:"B"` |
| 转场骨架（四阶段黑罩 32 帧 = 8/255 每帧，出处 override.nut:3835-3871） | ✅ | `startFade/hold/releaseFade`；CONFIG 停黑 48 帧实测 |
| 验收 `tools/accept_start.py` | ✅ 20/21 | 唯一失败：瘦包不含音频资源 ⇒ 「MUSIC 点第 1 行 → BGM 出声」 |

---

## 四、约定（改这块代码前必读）

1. **一切从脚本/数据来**：每条实现都要能指出行号或 JSON 字段；查不到就写"不知道"，不许编。
2. **帧数一律用 GL 帧计数**（`frameCount` 差），**不要**用 `uptimeMillis` 折算 —— ②就是因此失效的。
3. **转场超时必须用墙钟**，且必须有兜底放行，绝不能出现"永久黑屏/卡死"（④踩过）。
4. **素材改动由主代理统一做并入库**，子代理不许动 `Android/assets*`；`tools/`、`docs/` 也不许改。
5. 瘦包（`-Plite=1`）不含 `assets/movie/` 与音频 ⇒ BGM/MOVIE 只能验时序，画面要用全量包。
6. `assets_lite/` 与 `assets/` 是两份，素材改动要**同时**同步（否则瘦包看不到效果）。
