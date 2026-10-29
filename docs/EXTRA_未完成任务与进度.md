# EXTRA / CONFIG / HELP —— 未完成任务与进度

> 最后更新：**2026-10-27（HEAD `8466080` / EX52）** —— 原稿写于 2026-10-23 晚（EX26–EX27）。
> 本轮只做两件事：① 给 §一 的"没有已知的未完成项"补上 EX28–EX52 的边界（左列/UI 音效/容差/存档）；② 修 §三 那行自相矛盾的"CG 关闭缺反向逐帧"。
> 这份文档只记「还没做 / 做到哪」，历史实现细节见 `docs/EXTRA面板移植.md`、`docs/EXTRA移植完成度.md`、
> `docs/spec/EXTRA_ALBUM_MUSIC_规格.md`、`docs/spec/EXTRA_MOVIE_MEMORY_规格.md`、`docs/spec/CONFIG_HELP_规格.md`
> （若文件名不同，以 `docs/spec/` 目录实际文件为准），以及各轮工作笔记 `work/_ex*_notes.md`。

---

## 一、当前一句话状态

**EXTRA 六个面板、CONFIG、HELP 的界面本体与主要交互已完成并通过验收（21 项里仅「瘦包无音频的 BGM 出声」失败）。
最后那 4 项过渡/生命周期细节也已在 EX26 全部做完**（press 闪烁、蓝框先移、MUSIC 关容器停播、退 CG 反向两拍），
逐项证据写在第二节每条的「结果」里。**EXTRA 面板本身没有已知的未完成项**；剩下的是「不知道」级别的机制
（胶囊闪光"每秒重复"的来源、粒子回收、`zcc` 未接、父容器缩放未建模），记在 `docs/开始流程现状.md` §六、[`源码结论.md`](源码结论.md) §六 与 `工作记录.md`。

> **2026-10-27 补充（EX28–EX52，HEAD `8466080`）** —— 本节原写"没有已知的未完成项"，范围只到 **EXTRA 面板本体（EX27）**。
> 之后 25 个提交又修了三类，并暴露了新的边界，**都不属于面板本体**：
> ① **左列交互**：EX46–EX48 曾改成"点另一行直接换页"，EX50 `953235b` 按用户要求**回退**成"先收起容器（`hide` 31 帧）再 open"；
>    EX52 `8466080` 给左列加 **12 舞台 px 滑动容差**（引擎 `dragdiff=5` 是 PC 鼠标判据，真机抖动 6.8 px 就会把点击吞掉）。
> ② **UI 音效**：EX50 接入 cursor/ok/cancel，EX51 `deab4b8` 换成 **PSV 原始 HE-VAG** 解出的 WAV（不是 ATRAC9）。
> ③ **BGM 状态机**：EX43 → EX47 → EX48 收敛成"按目标页判"，并修掉 MUSIC 停止的 `ConcurrentModificationException`。
> ④ **不属于 EXTRA 的线**：存档（EX49 PC 格式落地）与它未接的 `history`/`medal`/`quickdata`/原版存档 UI —— 见
>    [`存档PC格式与Android落地.md`](存档PC格式与Android落地.md) 与 [`进度总览.md`](进度总览.md) §二。

---

> **2026-10-29 决定**：EXTRA 的**右侧滚动条（DIARY/MEMORY 滑块拖动）不做** —— 列表本身已可纵向拖动/甩动（EX24 `2042a66`、EX33 `032183d`、EX34 `12b8bc3`），滑块只剩视觉冗余，不记为缺项。
> 出处记在 [`进度总览.md`](进度总览.md) §二 第 14 行与 `工作记录` 252。**除这一条外，本文的未做项没有变化**（同一天的另一定案是主线转到 E-mote 运行时，见 [`E-mote路线定案与E0.md`](E-mote路线定案与E0.md) §七）。

---

## 二、本轮收尾清单（4 项，**已全部完成**）

### ① 点 CG 时先把蓝色焦点框移到该格，再打开 【✅ 已解决（EX26，随 ② 一起）】

> **结果**：press 一旦能看见，蓝框天然先在该格出现 13 帧。实测（ALBUM 60 fps 录屏）：press 窗口 = 第 114..126 帧，
> 整屏均值 153.9~154.4 **全程不降**，变黑从第 143 帧才开始 ⇒ 蓝框可见 13 帧、**比变黑早 17 帧**。没有加任何延迟代码。
- **期望**：点 ALBUM 的某个格子 → **蓝框先落到该格**（可见一帧以上）→ 再开始淡出到黑、显示 CG。
- **现状**：`MainActivity.dispatchExtra` 里已经调了 `renderer.extraSetPageFocus(i)`，但**同一帧**就启动转场，
  蓝框来不及被看见（视觉上等于"没移动"）。
- **落点**：`Android/.../MainActivity.kt` 的 `dispatchExtra`（`when (tab)` 的 `0 ->` 分支）；`StageRenderer.extraSetPageFocus`。
- **做法建议**：`extraSetPageFocus(i)` 之后延迟 N 帧（用 GL 帧计数，`frameCount` 差，**不要用毫秒**）再 `startFade { … }`；
  N 的取值从数据里 `cursor_*`/`over` 的关键帧推（不要拍脑袋），推不出就先用 1 帧并注明"暂定"。
- **验收**：逐帧像素证明"蓝框在该格出现 ≥1 帧 → 才变黑"。

### ② 四个面板格子的「按下闪一下」（press）不可见 【✅ 已修（EX26）】

> **结果**：四类 press 的 13 帧逐帧均值全部是 **4 亮 / 4 暗 / 4 亮 / 1 暗**，加法相位比中间亮 **+3.0~+8.0**，
> 日志相位串四类都是 `1111000011110`：ALBUM 165.90/157.93/164.66/159.04（+7.96/+6.72）、
> MUSIC 245.01/237.39/245.02/237.38（+7.62/+7.63）、MOVIE 210.74/205.06/210.72/205.66（+5.68/+5.66）、
> DIARY 231.98/228.35/231.31/228.62（+3.63/+2.97，+2.97 与 EX25 参考值同）。笔记 `work/_r26_press_bgm.md`。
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

### ③ MUSIC：关闭右侧容器后应暂停播放 【✅ 已做（EX26）】

> **结果**：`hide done page=pm_extra_music → musicSel=-1` + `music: 容器关闭完成 → 暂停 BGM（…stop(500)）`；
> 重开该页 5 行 `playing` 全 0、无 `‖`/`♪NOW PLAYING`。**只对 MUSIC 页生效**：脚本里 ALBUM(`:3092`)/MOVIE(`:5242`)/DIARY(`:5937`)
> 的 `shutDown()` 都不碰音乐，无条件停会把标题/EXTRA 自己的 BGM 一起掐掉（已实测：关那三页没有“暂停 BGM”日志）。
- **期望**：关闭容器**动画播完之后**暂停 BGM；**重新打开时该行显示"未播放"**。
- **现状（修复前，2026-10-23 记录）**：点 BGM 会播放，但收起容器后**继续放**。—— 已在 EX26 修掉，见上方「结果」。
- **已被回滚的实现**（在 `9b651d8` 里，可直接照搬）：
  - `StageRenderer` 的 `hideDone` 分支里（约 L2334-2346）设 `musicSel = -1`，并通过 `onExtraPageClosed` 回调宿主；
  - `MainActivity` 顶部接 `renderer.onExtraPageClosed = { pkg -> … }` → `AudioPlayer.stopBgm(500)`（500 ms 淡出）；
  - 出处：`override.nut:4867`（`stopMusic()` 在 `setMotion("hide")` 之前）+ `system.nut:1620-1625`（`musicObj.stop(500)`）。
- **我们与脚本的差异**：脚本是"淡出与 hide 同时开始"，用户要求"动画结束后才停"⇒ 挂在收尾那一拍，笔记需注明此差异。
- **验收**：日志 `music: 容器关闭完成 → 暂停 BGM`；重开截图该行不再显示播放态。

### ④ 退出 CG 应为「进入 CG 的反向逐帧」 【✅ 已做（EX26，两拍）】

> **结果**（60 fps 录屏，338 帧）：打开稳态 132.2 → **严格单调下降 32 帧** → **全黑帧（0.013/255）** →
> **严格单调上升 31 帧** → 面板稳态 186.5；63 帧 / 1124 ms，与脚本 32+31 一致。连点三次只有第一下生效（幂等，仍 63 帧收尾）、
> 连按两次返回当场强制收尾、关闭中按 HOME 停摆后回前台 3518 ms 触发墙钟兜底强制收尾（不留在黑屏）。
> 面板页码/焦点/选中**不变**（页码区 diff = 0），没重播 show。笔记 `work/_r26_cgclose.md`。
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
| CG 查看器（打开 / 横甩换变体 / 关闭 / 进转场） | ✅ | 关闭 = 进入的反向两拍（32 帧到黑 + 31 帧撤黑），已做，见 ④ 与 `docs/EXTRA移植完成度.md` G10（**2026-10-27 更正**：原文此处还写"缺的是反向逐帧"，与 ④ 自相矛盾） |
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
