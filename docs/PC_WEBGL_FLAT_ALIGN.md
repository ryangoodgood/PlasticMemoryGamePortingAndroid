# PC / WebGL / flat 运行时对齐核对表（EX662 时点）

> 注：本文是 EX662 时点快照（当时 flat 向 WebGL 对齐）。2026-12-28 起 `main`=EX663 已改为 **PC 口径**（见 [PC_ALIGN.md](PC_ALIGN.md)）；下方“PC vs WebGL 分歧/未改”仍可作参考。

- 日期：2026-12-27（EX662，基于 EX661 commit `161e35f` + 本次改动）
- 目的：用户“webGL 与 PC 一致，把扁平运行时的数据向 PC/WebGL 对齐，有三者不一样的地方跟我说”。
- 范围：只做 Lead 指定的两处对齐（A①换装帘 hold、A②endReact tag diff 立即停）；其余只列清单**不改**。
- 环境：emulator-5554（2400×1080，横屏）；平板 PSXBB 未连接/未碰。实测命令带 `--ei like 2 --ei flatpose 0 --ei flatclock 1 --ei armtrace 1`。
- 源码：PC `work/script_src/override.nut`、`basicpicture.nut`；WebGL `transplant/Android/assets_eluna/webgl/index.html`；flat `transplant/Android/src/app/src/main/java/com/plamemo/player/{MainActivity,FlatEval,FlatEmoteRenderer,StageRenderer}.kt`。

---

## 一、本次已对齐的两处（A）

| # | 项 | PC | WebGL | flat（EX662 后） | 差异 / 处理 | 证据 |
|---|----|----|-------|------------------|-------------|------|
| A① | 换装帘 hold / hide 起点 | `changeCostume`：`case0` `motChg.play("show")`（20f≈333ms）；`case1` 等 show 完 → `objEmt.destructor()`；`case2` 下一帧 `createEmtObj()`；`case3` 下一帧 `sysse.play("curtain")` + `motChg.play("hide")`（21f≈350ms）。**无显式 hold**（create+1 帧≈17ms 后 hide） | `changeSuitInner`：`await sleep(330)` → 预加载/swap 模型 → `await sleep(100)` → return（`suitBusy=false`；原生 `watchSuitBusy` 首次 120ms/每 100ms 轮询 → 置 changing=false → overlay hide 350ms）；hide 起点 ≈ 330 + load/swap + 100 + poll 抖动(0~100ms) | `watchFlatSuitSwitch`：show 330（curtainProg 1/0.33）→ 等 switch 完成（设备 180~240ms，emulator 更久）→ **hold = max(0, 330−elapsed)+100** → hide 350。**hide start = max(330, elapsed)+100**；设备总 ≈ 780ms（330+100+350）。实测 emulator：elapsed=505 → hold=100 → hide start=606ms（= max(330,505)+100）✓，hide 350；SE `se: curtain @flat curtain hide` 在 hide 起点 | **已对齐 WebGL（hold 180→100）**；PC 的 create+1f（≈350~366ms hide start）无显式 hold，比 flat/WebGL 早约 80~100ms；WebGL 的 poll 粒度（首 120/每 100）使 hide 起点再晚 0~100ms。PC 差异只记录不改 | PC：override.nut 11586-11645（case0 11590、case1/case2 11602-11623、case3 11624-11629）；WebGL：index.html 706-737（sleep330 732 前、sleep100 732）；flat：MainActivity.kt 8829-8880（wait/日志 8870-8871，hide start 8876）；帘子 330/350：StageRenderer.kt 14302-14313；`flatroom: curtain hold … / curtain hide start`（r25_curtain.ps1 实测） |
| A② | endReact 时 fuki tag diff | `endReaction`（12063-12091）：`if (diffVal != "") _stopTimeline(diffVal)` —— **无 time → 立即停**；`diffVal` 只在 `playTimeline(_type="diff", _idx)` 12144-12152 里更新为**最新** diff 标签 ⇒ PC **只停最新一个 diff**，更早的 diff timeline 不停（残留）。随后 `_playTimeline("motion_表情_頭部_身体初期化",1)` + `getStandbyTimeline`/`playStandbyTimeline` | `endReact()`（1392-1404）：`stopTagTimelines()`（793-805）停**全部** `_tagMains`+`_tagDiffs`（`player.stopTimeline`，立即、无淡出）；`playDiff(LOOP,1.0,0)`（0ms）；`playTimeline(RESET_LABEL,1)`；`playPose(n)`；袋清空/wait 重置 | EX659/660 曾做 11 tick 淡出（`fadingDiffs`）→ **EX662 改为立即停全部**：`tagMains.clear(); tagDiffs.clear(); fadingDiffs.clear(); diffFadeT=0`（`stopTagsReset`）；`fadingDiffs` 机制保留但默认不启用；**loop diff（待機ループ02）保持连续不重置**（EX660）；RESET_LABEL 11t + pose main 32t 软复位保留 | **已对齐 WebGL（停全部立即）**；PC 只停最新 diffVal → 旧 diff 继续播（PC 差异，只记录不改）。注：去掉淡出后，diff 活跃时取消/结束会出现与 WebGL 同源的 diff 分量当帧归 0（见 §三 实测，不掩盖） | PC：override.nut 12063-12091（_stopTimeline(diffVal) 12075-12078）、12144-12152（diffVal 记录）；basicpicture.nut 1944-1956（_stopTimeline→fadeOutTimeline，time=0 立即）；WebGL：index.html 793-805（stopTagTimelines）、1392-1404（endReact）；flat：FlatEval.kt 1189-1218（stopTagsReset；tagDiffs.clear() 1199）、FlatEmoteRenderer.kt 96-115（endFlatReaction/log）；实测日志 `tagDiff stop IMMEDIATE [WebGL endReact parity]` |

---

## 二、其余不一致清单（B：只列，不改；待用户/Lead 决定）

| # | 项 | PC | WebGL | flat（现状） | 差异 / 说明 | 证据 |
|---|----|----|-------|--------------|-------------|------|
| B1 | 换装时当前 diff 的处理 | `changeCostume case0`：`_stopTimeline(diffVal, 334.0)` → `basicpicture._stopTimeline` 1944-1956 → `fadeOutTimeline(name, 334/1000*60)`，即 **334ms 淡出**当前 diffVal | 无 334ms fade；换装期间不 stop diff（fuki/动作照常；`suitBusy` 期间页面暂停输入？）；endReact 时统一立即停 | 无 334ms fade；换装期间 fuki/动作继续（同 WebGL）；endReact 立即停（A②） | PC 有 334ms diff 淡出；WebGL/flat 无。未改 | PC：override.nut 11590-11593、basicpicture.nut 1944-1956；WebGL：index.html 706-737；flat：MainActivity watchFlatSuitSwitch / FlatEval stopTagsReset |
| B2 | 长按退出总时长 | on 103f≈1717ms + decide 13f≈217ms → **≈1934ms** 退出（`pollingExitButton`：key 按住→play("on")；!playing→play("decide")；while playing sync；exitSkinship） | 原生 `closeHoldMs=1800` + decide 后 260ms → **2060ms** | 同 WebGL：1800 + 260 = **2060ms** | PC 1934 vs WebGL/flat 2060（+126ms）。未改（closeHoldMs 可 `--ei closeholdms` 覆盖；decide 13f≈217 vs flat 260ms 延迟） | PC：override.nut 10880-10917；flat：MainActivity.kt 7179（closeHoldMs=1800）、8720/1062（decide 后 postDelayed 260 closeSkinship）；StageRenderer closeProg age/102f（≈103 帧）14438 |
| B3 | 换装 kickEmtMove 缓动 | 40 帧 ≈ **667ms**（override 12340 kickEmtMove；changeCostumeMode 10688 调 kickEmtMove(1)） | 650ms（index 注释 149；setFrame(...,650)） | 650ms（setFrameEase(…,650) + startSkinCamEase(650)） | PC 667 vs WebGL/flat 650（−17ms）。未改 | PC：override.nut 12340、10688；WebGL：index.html 149/504；flat：MainActivity.kt 3770-3794、FlatEmoteRenderer.kt 621 |
| B4 | 帘子 show/hide 时长 | show 20f≈**333ms** / hide 21f≈**350ms**（override 注释/时间轴） | 330 / 350（原生 overlay；与 PC 注释同拍） | 330 / 350（StageRenderer curtainProg 1/0.33、1/0.35） | PC 333 vs WebGL/flat 330（−3ms）；hide 一致。未改 | PC：override.nut 11586-11645；WebGL：index.html 710-711 附近注释；flat：StageRenderer.kt 14302-14313 |
| B5 | 初始进房好感度/姿态档 | `tempLikability` = 存档档位（isla≥21→2、≥8→1、否则 0；override 11517-11531、11554 setVariable koukando）；左侧刻度=当前档 | 初始 poseTier = **0**（index 289 tier=0；476-486 setTier；进房后 koukando 由原生同步） | EX660 起：默认 koukando 0 → **C00**（flatTierCur=flatPoseTier；`--ei like` 强制/ `--ei flattier` 覆盖仅调试）；bump/点脸同步 | **已对齐 WebGL（0）**；PC 读存档档位（无存档兜底：原生 hasSave=false→tier=2 仅影响解锁上限，不影响姿态档）。PC 差异记录（若要严格 PC：进房用存档档位初始化 koukando） | PC：override.nut 11517-11531、11554；WebGL：index.html 289、476-486；flat：MainActivity.kt 7032 附近、StageRenderer.setSkinshipAffection（约 11880）、bumpSkinshipAffection |
| B6 | 回房/换装后 diff blend | `changeCostume` 里 `_playTimeline(this.diffVal, 1.0, 500.0)` → **500ms** blend（override 11713/11732） | `endReact → playDiff(LOOP_LABEL,1.0,0)` → **0ms** | loop diff 保持连续（0ms；EX660 不重置） | PC 500ms diff 淡入 vs WebGL/flat 0ms。未改 | PC：override.nut 11713、11732；WebGL：index.html 1392-1404；flat：FlatEval.stopTagsReset（loop keep） |
| B7 | reaction 表现 | 官方 reaction（skinReact/react_head 帧动作 + 表情，override 相关；PC 原生时间线） | 页面 playTimeline react（index reactStart/end 等） | **微动**：6 帧×100ms 加性抖动（head_UD+6k / head_LR−7k / hair_LR−6k / face_cheek=1；body：head_UD−13k / head_LR+2k / hair_LR+9k / hair_UD−5k），结束回 idle；无官方 reaction 帧动作/表情 | flat 近似，非官方帧。未改（18d 起 known gap） | flat：FlatEmoteRenderer.kt 55-75（playReaction）、FlatEval.kt refreshEv 反应块；WebGL：index.html reactStart/end（458 附近）、playPose/playTimeline；PC：override.nut 11916+（reaction） |
| B8 | flick / pointer 跟手 | `override.nut 11916-11978` フリック/ポインタ 跟手（拖动时角色形变/指针反馈） | 页面 `__native.pointer` / `__dyn.flick` 实现（index 819-834 等） | **未搬**：拖动=charDx/Dy + GL 相机；无 flick 变形/指针动画；保留拖尾 Surface 特效 | flat 缺 flick/pointer 动画（known gap）。未改 | PC：override.nut 11916-11978；WebGL：index.html pointer/flick 段（~819+、~8720 调用）；flat：FlatEmoteRenderer.dragBy/effOx/effOy、MainActivity GL 监听拖拽 |
| B9 | @d40 loop / 多 diff 叠加与停止 | `playTimeline(diff)` 可叠加但只记最新 `diffVal`；endReaction 只停最新（旧 diff 残留）；loop diff（待機ループ02/わくわく @d40 loop 0..80）由引擎循环 | 多 diff 叠加（`playDiff` 不 stop 旧）；`stopTagTimelines` 结束停**全部**；@d40 loop 由 player 循环 | tagDiffs 全部叠加不 stop 旧 + authored loop 循环 + endReact 停全部（=WebGL）；loop diff 保持连续 | **flat=WebGL**；PC “只停最新 diff”差异见 A②；未改 | PC：override.nut 12144-12152、12075-12078；WebGL：index.html 585-593（playDiff）、793-805；flat：FlatEval.playTag 1154+、progressTimeline authored loop、stopTagsReset |
| B10 | 拖拽边界 draglimit | PC 拖拽夹取（override 相关；见 18d 记录） | 页面 applyCharOffset/dragChar 夹取（index 504+、__dyn.dragChar） | `--ei draglimit` 默认 1：x ±40% 屏宽、y 上 −80%/下 +5%；2：中心在 15%..85% / 10%..90%（实验近似）；0：不夹 | 默认 1 与 WebGL 夹取接近（非逐像素一致）；2 为近似。未改 | flat：FlatEmoteRenderer.dragBy（约 660-678）；WebGL：index.html 504+ applyCharOffset；PC：override draglimit（18d 记录） |
| B11 | 结束轮换 wait / 袋 | `endReaction → getStandbyTimeline(_init=true)`：袋重置（prev=−1 允许立刻重复）、wait 重随机 5/7/9s、新 pose | `endReact`：`bag=[]; bagCt=0; prevBagIdx=-1; bagBase=5`；`nextPoseAt=now+{5000,7000,9000}`；新 pose | EX660：`resetPoseRotation("fuki end")`：refill bag（0..4 洗牌）+ wait 5/7/9s（≈WebGL；flat 用 refill 而不是清空，避免立刻重复当前 pose）+ 新 pose 由 maybeRotatePose 下轮选 | 近似一致（flat refill vs WebGL 清空；实际都避免连续同 pose）。未改 | PC：override 12063-12091（getStandbyTimeline）；WebGL：index.html 1392-1404；flat：FlatEmoteRenderer.kt 184（resetPoseRotation）、endFlatReaction |
| B12 | 帘子收起 SE | case3 `sysse.play("curtain")`，与 hide 同拍 | 页面 `console.log("curtain:se")` → 原生 `extraSe("curtain","page curtain hide")`，hide 起点 | `extraSe("curtain","flat curtain hide")` 在 hide 起点（EX655） | 一致（flat=WebGL=PC）。未改 | PC：override.nut 11624-11629；WebGL：index.html 736 附近；flat：MainActivity.kt 8878 附近 |
| B13 | 口型 face_talk & 嘴型 | PC SkinVoice 逐帧 setVariable("face_talk")；口型形状由官方引擎（图标+mesh 参数 face_talk 0..5→口_笑/口_基礎 帧 0..60） | 页面 talk(list) 逐帧 face_talk；官方 emote 引擎 | EX655：skinship_mouth CSV → setTalk → FlatEval @Volatile+下一 tick 注入；EX659：口型 8 层（口_笑/口_基礎/口_哀/口_怒/口_特殊1..4，meshSyncChildMask=0）自身 mesh 入 ownChain（之前被忽略→只有闭/开 2 icon） | flat 近似官方（talk 值/时间映射同数据；mesh 自绘与官方引擎可能有像素差；talk=0 时无 mesh 帧，静态门禁不受影响）。未改 | PC：override 相关 SkinVoice；WebGL：index.html 819-834（talk）；flat：FlatEval.refreshEv 口型注入、interpolate（EX658/659）、几何 mesh ownChain（EX659） |
| B14 | 口型表情（@m 表情）/ 差分 / 动作标签 | PC playTimeline(mien/old) + diffVal；@m 表情 main；@d diff；@o main；stop 见 A②/B9 | playFukiTag：mien/old→playTimeline(label,1)；diff→playDiff(label,1,0)；stopTagTimelines 全停 | EX656：isla_timeline.json 映射；main 并行/同 label 重启；diff 叠加（不 stop 旧）+ authored loop；stop 全停立即（A②） | 对齐 WebGL；PC “只停最新 diff” 差异同 A②/B9。未改 | PC：override 12144-12152；WebGL：index.html 748-810；flat：FlatEval.playTag 1154+、FlatEmoteRenderer tag 队列 |
| B15 | 换装期间角色显示/重建 | destructor → 下一帧 createEmtObj（旧模型销毁，新模型创建；帘子遮住） | swap/hide 旧 player、显示新 player（预加载直接用）；帘子遮住 | live evaluator 重新 init/switch（同 code 复用 bundle；换套加载新 bundle）；帘子遮住；隐藏 WebView 同步 changeSuit | 都靠帘子遮；flat 无“销毁”只重建；无用户可见差异预期（帘子 hold 100 已对齐）。未改 | PC：override.nut 11602-11623；WebGL：index.html 709-735；flat：FlatEmoteRenderer.applySwitch/init、watchFlatSuitSwitch |
| B16 | 进房/退出触摸 UP 归属 | N/A（PC 鼠标） | N/A（WebGL 页面由原生触摸层） | 原生层：EX661 修（roomTouchActive→swallowUp，退出 UP 不再落标题 ISLA 徽章） | 原生交互差异（非三方数据）；已修 | MainActivity GL/WebView 监听、closeSkinship（EX661，commit 161e35f） |
| B17 | 静态/物理/18b 已知残差 | PC 官方引擎 | 官方 emote | flat：C00 t181 UD 残差 max11/>8=3；A01 t16 等 18b 残差；legs zone 默认取景在屏外（`--ei frame 1` 可达）；bubble/帘子/星屑为原生 overlay 自绘 | 已知残差/实现差异（此前轮次已记录）。未改 | 见 work/flat_impl/S3_2_NOTES.md §6-§10、work/flat_review/ 各轮报告 |

---

## 三、EX662 A②（tag diff 立即停）armtrace 实测（emulator-5554，flatclock=1，4 tick/帧 → armtrace 样本 dt=4 tick；JUMP? 原始阈值行按 per-tick 判读）

命令：`am start --ei fastboot 1 --ei skinship 1 --ei like 2 --ei flatpose 0 --ei flatclock 1 --ei armtrace 1`（A 档，pmch_001 = @m7 表情_ショック + @d13 のけぞりR00 + @o18 motion_哀00 + @o19 motion_哀01）。

| 场景 | 证据文件 | 关键数据（reset tick；reset pre → t+4 → t+8 …） | 结论 |
|------|----------|------------------------------------------------|------|
| S1 自然结束（timeout，tick 588） | logs 见 `log_r26_natural.txt`（work/flat_impl） | のけぞりR00/哀00/哀01 早已结束：ARM_R/L=0、act_sp=0（t576-588）；reset 后 arm_type 1→0、fade_a 0.88→0.75→…（32t 线性）、ARM_R 保持 0；head_UD 26.83→…（main 32t）reset t+4 起渐回；无 diff 分量 | 自然结束（6.5s）时 diff 已过期 → 无 diff 跳变；main/selector 平滑 |
| S2 取消（pmch_001 后 2.5s，tick 972） | `log_r26_cancel.txt` | ARM_R/L=0、act_sp=0（t968-980）；arm_type 1→0、fade_a 0.88→…；head_UD 26.83 起 main 32t | 此时 のけぞり已结束（~100t）→ 无 diff 跳；平滑 |
| S3 双复位（1.4s 取消 + 90ms 新句；reset tick 1392 & 1512） | `log_r26_double.txt` | 第 1 次 reset：act_sp −0.69→0（diff 尾差小）、ARM 0；第 2 次 reset（新句开始前）：ARM_R/L 20.00（t1500-1512）→ 17.50→15.00→12.50→10.00→7.50（t1516-1532，2.5/tick 线性，1−ease(4/32)=0.875）→ 至 0；arm_type 1→0、fade 0.88→0.75→… | 双复位下 ARM main 32t 连续（无跳）；diff 已过期故无 diff 跳 |
| S4 **早取消（diff 活跃期）**：pmch_001 检出（~1.45s，のけぞりR00 仍活跃）立即 tap body，tick 824 | `log_r26_earlycancel.txt`、`r26_early_pre/post.png` | pre：head_UD=2.23, head_LR=−10.24, head_slant=−0.24, body_UD=12.47, ARM_R=−0.97, act_sp=−4.36（t820: ARM_R −4.61, act_sp −5.30；t824: −0.97/−4.36）；→ **t+4：head_UD=19.21（+16.98）、head_slant=−19.37、body_UD=14.54、ARM_R=−0.85、act_sp=−0.25**；t+8：16.80 / −16.60 / 10.56 / −0.73 / −0.21 | **diff 分量当帧归 0**（のけぞりR00 的 head_UD/head_slant/body_UD/act_sp/ARM_R/L）→ head/body 有 ~1 帧级跳变（+17 / −19），随后 main 32t 渐回；ARM_R 本样本小（−4.61→−0.97→…；diff ARM 分量存在时同样当帧消失）；**与 WebGL 同源**（endReact→stopTagTimelines 全立即，无淡出），这是去掉 EX659/660 11t fade 后的如实结果（不再掩盖） |
| 对照 legacy | 代码级：index.html 793-805 stopTagTimelines（player.stopTimeline 立即、无淡出）；1392-1404 endReact 调它后 playDiff(LOOP,1,0) | legacy 页面无 armtrace 内部日志；未做 screenrecord 逐帧对照（时间）；按代码与 flat 同为“diff 立即停”，若取消时 のけぞり活跃应出现同类 diff 分量跳变 | 结论：flat=WebGL；PC 只停最新 diffVal（若最新=のけぞり则同样立即停该 diff；更早 diff 会残留继续播） |

**判断/待决**：按任务“改为立即停、不要再用 fade 掩盖”已实施并如实记录 S4 跳变。若用户不接受该跳变，可选后续方案（本次未做，需决定）：
1) 保持 PC 口径：只停最新 diff（旧 diff 残留，可能更乱）；
2) 恢复 flat 特例 11t fade（EX659/660，比 PC/WebGL 都平滑，但三方不一致）；
3) 折中：RESET 11t 对 diff 分量衰减后再移除（仅 flat，仍三方不一致）。
当前实现 = WebGL 口径（停全部立即）。

---

## 四、备注
- 换装 hold 实测（emulator，slow）：`suit switch done … after 8 polls (480ms)` → `flatroom: curtain hold 100ms (elapsed=505ms; show 330 + hold 100 → hide at 605ms; hide 350ms)` → `curtain hide start (elapsed=606ms; hide ~350ms)` → `se: curtain @flat curtain hide`；逻辑 hide start = max(330, elapsed)+100 ✓（设备上 elapsed 180~240 → hide start 430ms，总 ≈780ms；不再 860ms）。
- 本次未改项：B1~B17 全部未改（仅记录）；A①/A② 改动见 commit（`MainActivity.kt` hold 100；`FlatEval.kt` stopTagsReset 立即停；`FlatEmoteRenderer.kt` 日志文案）。
- 原始日志/截图：`work/flat_impl/log_r25_*.txt`、`log_r26_{natural,cancel,double,earlycancel}.txt`、`r25_*.png`、`r26_*.png`、`r26_early_pre/post.png`。
- 本文件位于 `work/`（.gitignore 忽略），故不在 commit 内；如需入库请 `git add -f`。
