# R29 复核：EX667 五项（temp/ex667-fix，31cac7a）—— R28 实施；① ② ③ ⑤ 通过，④ 需修

- 复核者：flat-reviewer（只读）；时间 2026-12-29 23:40–00:20；对象：commit 31cac7a（temp/ex667-fix，父 main caaf3ce；6 代码文件 +346−71；debug lite C1F72D643C6D3F8B1022F5333724A930 / 442,082,755；tablet accept 7/7 r74_tablet_accept.log、Suits 15/15 r74_tablet_suits.log、crash 空；EX667_NOTES 11KB；r74_* 证据）。
- 结论：① ② ③ ⑤a ⑤b ⑤c 通过/可接受；④ 需修（当前不可合并）。④ keepPoseMain 在同姿势且旧 main 仍在播时：RESET 清空 ordinaryTargets 并把共享变量压到 0，旧 main 在途目标丢失；若旧 main 已过最后关键帧（A01 t34 后 / 无后续关键帧）→ 不再下发任何目标 → 姿态/表情停在 0（中性：head_UD/face_eye_open/face_eyebrow/face_mouth/body 全 0），直到下一次 pose 切换（等待 5–9s 或点脸/再点），实测 tablet2 0.68s+、emulator 同（后被点脸打断）→ 用户可见“人物掉回基础姿势/表情变通常”回归。修复建议见 §④（A：keepPoseMain 保留 ordinaryTargets + RESET 只下非 main-owned 变量；B：保守回退 keepPoseMain 恢复重播）。修 ④（+ keep 样本/回归）后即可合并。

## ① 长按后误拖（通过）
- 代码：DOWN 1017 重置 skinReactConsumed；1085 命中 reaction → endSkinReaction("touch")+skinTouchZone=null+skinReactConsumed=true；1228 MOVE 首行 if (skinReactConsumed) return；1483-1489 UP if (skinReactConsumed){ false; skinHoldGen++; return }；touch_effect（startSkinshipTouchFx）位于 reaction 分支之前 → reaction-DOWN 仍播（PC 11290-11296）✓。
- 证据（r74_tablet1）：hold 5.6s → kick pending → release tap fuki pme_001 → fuki begin → touch fx at 480,137（reaction-DOWN 播 ✓）→ talk zero → reaction consumed touch → pose->0（endReaction random；same-as-old=0）→ standby wait 9000 → reaction-consumed touch UP swallowed → 随后 tap：touch fx + flick down + fuki ✓；consumed 手势内无 flick down/modeFix、无 drag start/end off、无 hold pending/fuki/swipe/release。emulator 同（log_r74_item1）。旧 flick down/hold 行属第一次 hold ✓。
- 多指/关闭：skinTouchInvalid 仅 WebView 路径设置（GL 房间不设）→ 与 consumed 无冲突；close/UI 分支在 z 判定之前 → 不受影响；UP 吞 skinHoldGen++ ✓；新 DOWN 重置 ✓；背景 z==null 且 reacting 未改（PC 任意位置 DOWN 也 endReaction；flat 仅 z!=null）→ 记录/Lead 定，本轮角色区已修 ✓。
- 判定：通过；回归：普通 tap/hold-kick/背景相机拖动/close 正常（tablet1/2/3 + accept/Suits）。

## ② 帘子全屏停（通过/可接受，218–221ms）
- 代码：poll 首轮 40→5、show 满 20→5、switch 30→5ms；hidden WebView changeSuit 从 switch start 延到 switch 完成（note.isEmpty 正常路径；failed 分支 fallback 前补发 code；note 回滚分支发 curCode）；hold 33→16→0（switch done 即 run hideNow：setSkinshipChanging(false)、hide 350、SE、500 淡入、圆圈、poseFreeze 到 hide done 均未改）。
- 证据（log_r74_tablet3，hold0 版）：ac：show done elapsed=313 full=1 → flat: load inflateParse=112ms eval=30ms texDecodeUpload=56ms total=198ms → switch ok total=201ms → suit switch done after 38 polls (190ms) → hidden WebView changeSuit(ac) sent after switch done（延后 ✓）→ hold 0ms → hide start elapsed=534 → 全屏停=534−313=221ms；ab：show done=324 → switch 196 → hide start 542 → 218ms（原 249）。show 期间无 flat: switch ✓（show done 之后才 load）。失败/回退/回滚补发代码核过 ✓；legacy 路径不变 ✓。
- 评估：218–221ms 接受：PC=create（阻塞，不可测）+~2f；flat=请求帧(~16)+switch(196–201，其中 inflateParse 112 为主)+检测(≤5)；≈PC create + ~16ms → 与 PC 同量级（目标 180–200 未达，差 ~20ms；再压只能把 inflateParse 提前到 show 期后台预读（抢 CPU 风险）或 GL 同帧触发省 16ms，未做 → 列已知差距/下一批可选）。表 ac 221 超 220 允许 1ms → 接受/记录（建议允许 218–222 或复测一次）。
- hold0 安全性：switch 已完成（含 create）→ hide 起点=switch 后下一 GL 帧=PC case3 ✓；SE 在 hide 起点一次 ✓；hide 350 ✓；500 淡入在 hide 起点 ✓；圆圈同旧 ✓；poseFreeze 到 hide done ✓；无提前切（full=1 时 curtainProg≥0.999=20 带全盖；show done 313–324 略早于 PC 20f=333（≈19f）：full=1 时不提前切视觉 → 可接受；建议核 curtainProg 步进/记一条：show 20f 按 1/(20/60) 但实测 full 在 313–324，或起始帧计入；非阻塞）。
- 判定：通过/可接受；余项：180–200 未达（记录）、show 时长 313–324 核对（记录）、失败回退路径未重跑（代码核过；建议 --ei flatsuitfail 1 补一次）。

## ③ 对话框（通过：fukidots 方案 A + 文字色按用户回退）
- 文字色：回退 0.61/0.61/0.94 共 4 处（drawFukiCanvas 1 + drawSkinshipFuki GL 3）✓（截图 dots0/1 文字=原浅紫）；PC 0xFF303030 证据留在 notes → 记为用户选择/已知差异（与 PC 深灰不同），docs 写清。
- fukidots（方案 A，默认开，--ei fukidots 0/1）：fukiDotOverlay 从 motionPageBitmap(pm_skinship,tex#001) 取 0017 区域（407×115），壳体内区（x14..w−12,y0.34h..h−10）做局部高通 d=min(dH,dV)（±2px）阈值 0.8 → a=((d−0.5)*22).coerce(0,64)，色 0x1C1C1C；只提取 0017 自身暗点、不发明新图案、不动渐变/阴影/文字 ✓；缓存 fukiDotCache（HashMap key pkg/tex/icon，仅 UI 线程：drawFukiCanvas 在 overlay onDraw 调用；GL 的 drawSkinshipFuki 不调用 → 无并发）；构建一次（getPixels 407×115 + ~30k 像素，ms 级）；每帧 +1 drawBitmap（点 overlay，runCatching 保护）；绘制顺序=气泡 207 → 点 → 文字（文字在后，不被点盖）✓；点层用 shell part 的 cx/cy/sx/sy/angle/flip/opa（opa×207/255）→ 随 show/hide 缩放/淡出 ✓；点像素按 207 叠加（与气泡同透明）✓。
- 证据：日志 fukidots overlay ... dotsPx=287；截图 r74_tablet_dots1_crop2 vs dots0_crop2（我目视：dots1 壳内下缘两行规则小点可见；dots0 基本平滑）✓；A/B 生效 ✓。GL 回退（uioverlay=0）无点 → 记录缺口。
- 风险/备注：原图点对比 1–2 级 → 叠后约 12–20 级（~10× 增强），可能比 PC 实际更明显；用户 PC 截图待 → B 可调 gain（22）/cap（64）或默认关；点距/位置来自 0017 自身（y≈62/96、x 间距 32）→ 无需发明；性能：一次构建 + 每帧 1 draw（可忽略）；cache 仅 1 key → 无风险。
- 判定：通过；未闭合：B（PC 截图精调）、GL 无点、用户文字色=已知差异。

## ④ 档位→动作（需修：keepPoseMain 同姿势 → 姿态/表情停中性）
- no-op 语义核对 ✓：FlatEval.switchStandbyPose 返回 Int：newLabel==mainLabel && mainState!=null && !finished → 只更新 tierNow/poseNow 返回 2（不重建/不 seek0/不重发 targets）= PC basicpicture._playTimeline 1923-1942（main 正在播 → 无操作）；main 已 finished → 返回 1 从 0 重播（=PC playTimeline(name,1)）✓；tier 变 label 必异 → 不命中；flattier/flatpose 调试不套 ✓；main.finished ↔ PC getTimelinePlaying 合理。
- 主流程核对 ✓：getStandbyTimeline（init refill/prev=-1/5-7-9s/lotCt>=3/排除 prev）与 PC 11982-12026 一致；playStandbyTimeline=main+待機ループ02（共享 loop，tier 变不重启）✓；reaction 中切档只换 tier、endReaction 用新档+init 随机 ✓（defer2：reaction 中切档 → endReaction C02 ✓）；rotation 当前档 ✓；tablet2 C→A→A 日志与公式一致（tier→2/pose→4/wait 9000/lotCt=1/base=4/prev=4/list=[0,1,2,3,-1]）✓；emulator 12 次 endReaction 2 次 same/keep、tablet 10 次 2 次 same/1 keep（mainElapsed 59→59）✓。
- 问题（实测 bug）：keepPoseMain 时 stopTagsReset：ordinaryTargets = HashMap() 仍清空；main 不 seek/不重发；RESET 11t 仍对全部 23 个 RESET 变量下 0 目标。RESET 变量 23 个 vs pose 变量 19 个：重叠 19 个（head_UD/LR/slant、body_UD/LR/slant、face_eye_UD/LR/open/eyebrow/mouth/tears/cheek、act_sp、arm_type、ARM_R/L、fade_v/w）；RESET 独有仅 4 个（move_UD、move_LR、face_eye_hi、face_talk）。→ keep 时共享 19 变量被 RESET 压向 0；旧 main 的在途目标已被清空；后续只有在下一关键帧才可能再下发目标。若旧 main 已过其最后关键帧（如 A01：关键帧 t0=24/t34=26.4/t65=None；keep 时 elapsed=59 → 已过 t34；后续无命令 → t65 直接结束）→ 不再下发任何目标 → 共享变量停 0。
  - tablet2 实证（keep 块 L1318-1354）：A01 keep（mainElapsed 59→59）：pre head_UD=-20.59 face_eye_open=20.00 face_eyebrow=7.50 face_mouth=30.00 → t+1 (-18.81,18.18,6.82,0) → t+4 (-13.33,12.73,4.77,0) → t+8 (-5.77,5.45,2.05,0) → t+14/t+20/t+26/t+32/t+40 全 0.00 → 直到 L1343-1347 用户点好感度脸 tier→0 → pose→4 才恢复（t+50 head_UD=-3.15、t+64=-7.02）。即同姿势 keep 后人物停在 0=中性（无待機ポーズ；head_UD 0 vs -20.6、face_eye_open 0 vs 20、face_eyebrow 0 vs 7.5、face_mouth 0=口_基礎 vs 30=笑）至少 0.68s（若无人操作将停到 wait 5–9s 或下一次 endReaction/rotation）。
  - emulator 实证（log_r74_item4 keep 块 L294-314）：A03 keep：pre head_UD=9.03 → t+1 8.21 → t+4 5.75 → t+8 4.30（持续下降；后因点脸 tier→0 中断）。
  - 旧行为（EX666，无 keepPoseMain）：同姿势从 0 重播 → 姿态 t0 与末值仅差 ~1–2°（A04 head_UD 15.8→17.6；C01 15.84→14.4）→ 轻微回摆但不会掉中性。
- 结论：keepPoseMain 需修；当前对“同姿势+旧 main 仍在播”（endReaction 抽同姿势 1/5 且距上次 pose 切换 <52–65f）会把角色打到中性/表情变通常并停留数秒——比旧行为更明显，属用户可感知回归。
- 修复建议：
  - A（贴 PC，推荐）：keepPoseMain 时：① 不清 ordinaryTargets（保留旧 main 在途目标；main.finished 后目标完成→保持末值）；② RESET 只对非 main 拥有的变量下 0（RESET 独有：move_UD/move_LR/face_eye_hi/face_talk；共享变量交给旧 main 继续/保持）；③ resetOwnedVars 仍加入 main.vars（stale tag main 不抢共享变量，同旧逻辑）；④ 其余（loop restart、tag diff、resetTl/RESET 独有 11t、tagMains keep、RNG/新 wait/日志）不变。预期：共享变量沿 pose 曲线继续/保持（无回 0、无中性）；RESET-only 4 变量 11t 回 0（与 PC RESET 对它们的作用一致）。PC 等价性：no-op ✓、旧 main 保持 ✓；PC 在多 main 叠加（RESET 后播 + 旧 pose 仍播）时共享变量逐帧谁胜/结束时是否回摆，NUT 不可证（若 PC 是 RESET 后播 → 压 12f 再回旧 pose，flat 修后无此 12f 回摆 → 记差异，待 PC 录屏/eluna 核）；但无论如何不会停中性。
  - B（最省/最稳）：回退 keepPoseMain（同姿势恢复从 0 重播）→ 回到 EX666 行为（±1–2° 回摆，无中性），把“同姿势 no-op 精确对齐”列已知差距；改动最小、风险最低，可本轮合并。
  - 不推荐 C（仅当距下一关键帧很近才 keep）：仍可能 0 回摆。
- 验收（修后）：① keepPoseMain=1 时 reset t+1..40：head_UD/face_eye_open/face_eyebrow/face_mouth/body_* 应保持 pose 当前值或沿 pose 目标变化，不得全部 0.00；t+40 后仍为 A/B/C 待機ポーズ值（head_UD≈pose 值、face_mouth=pose 口型、face_eye_open/eyebrow=pose 值）；② 视觉无中性态（录屏/截图对比 keep 前后）；③ 非 keep 路径（新姿势 4/5）保持原样（keepPoseMain=0，reset 采样与旧一致：回 pose 目标）；④ tier 变/rotation/换装不命中 keep；⑤ tablet+emulator 各抓到 ≥1 次 keep（脚本 12 次 endReaction 或重复快速 tap-cancel；日志 same-as-old-pose=1/mainNoop=1/keepPoseMain=1）；⑥ 回归 accept/Suits/① ② ③ ⑤c。

## ⑤a FxRuntime 严格 t≥lastTime（通过）
- 代码：stateEnd=doc.stateLastTime(obj,state)；strictEnd=(!lifeMode && stateEnd>0 && t>=stateEnd−0.0001) → parts=emptyList()（emitter/sprites 全缺席；warm/钉帧同样生效）；os.prevActive/pruneKeys：strict 首帧 pruneKeys=prevActive（此前仍 active 的 emitter：release=L4）→ 不画但按 child 寿命回收；更早 content-end 的（L5 t21）不在 pruneKeys → 冻结 alive；appendParticleDraws 增加 pruneKeys 分支（age>=life → removed）。日志 state end。
- 证据（log_r74_5a）：release start … L5 content ended t=21.377 → state end t=33.054 → L3/L4 content ended → done t=37.485 emitted=60 removed=40 alive=20 hidden=3 endT=33 ✓；frozen t=30 draws=20（L4 L0）/ t=31 draws=0 ✓；touch state end → done emitted=20 removed=20 alive=0 hidden=1 ✓；fxlife=1 旧 A/B 保留 ✓。
- 核对：与 R28 §5.1 期望一致（hidden 2→3；removed=40/alive=20）；视觉：t=31 少画 1 帧 ~2.8% 环（ring_2 L0 age21；L1 止 t19）→ ≈无变化；计数自洽（L3 星 t21 removed20；L4 环 t33 removed20；L5 冻结 alive20）。注：严格化仅对“末帧有效”的状态有 1 帧差；FX 数据 release/touch 末帧均 type0 → 无差；未来数据注意。
- 判定：通过。

## ⑤b 3 条注释（通过）
- FlatEval.flickOn：7 条 flick diff out=30 常量（loop 0..1、t0=30/t1=None；PC 每帧重放）→ 跳相位安全；数据变非恒定须取消门控 ✓；FxRuntime.partCache（覆盖 eval 与 drag 两处）：本帧局部、列表只读、Draw 不持有 Part/mesh、异常不落库 ✓；StageRenderer.drawFxDrawsCanvas：仅 UI 线程（SkinshipDragFxView.onDraw/overlay；GL 走 drawFxDrawsGl 不调用）✓。

## ⑤c B2 存档 + costume 分轨（通过，附 1 项确认）
- 代码：history 改为离开场景 push（loadScene 里 pushSceneHistory；curHistEntry=进入快照；去重 last.sceneKey==leaving → 只更新 last.selIdx 不增；上限 50；adopt 清 curHistEntry/selIdx；当前场景不入史）；selidx：curSelIdx 场景开始 -1、pickChoice=idx、入史写入；start：playStartKey（新游戏空→首场景置；读档=GameSave.lastStart；写档 startKey；不再写当前场景）；playTime：gamePlayBaseSec（新游戏 0；读档=slot playTime）+ session；game 与 sysflag 同值；costume 分轨：liveCostumeBits=Flow.game costume_00；flagsOf costume_00=game 位 only（+snapshot 兜底）；apply 读档 costume_00 → Flow.game（不写 Flow.sys）；sysflag 仍 merge-only（applySystem/mergeSysFlag）✓。
- 独立比对（我解 r74_pc.json / r74_and.json，utf-16）：6 槽 historyCount [23,36,0,5,0,0] 两端相同；slot0（loadslot→save）：start 同 pm00_01.txt*start；history 23 条逐条 scene/selidx/flags 全同；selidx 集合 [-1,0,1] 同；playTime PC 6637 → Android 6641（+4s=本次 ✓）；slot1（36 条）/slot3（5 条）未动槽全同；PC 解析 Android 0001 通过（无 problems）；新游戏首场景（r74_b2_new）：history=0、start=首场景（pm01_01.txt|*start）、playTime=7、costume_00=9 ✓；允许差异（thumbnail/date/config SP/sysflag.playTime/lastSave/rdscene 合并/未实现 historyLines/hasSelect/outline remove）照 R28/R17 记录 ✓。
- 需确认（不阻塞通过）：换装可选列表 & gallery/EXTRA 各读 game 还是 sys（我未逐行核这两处读数）——验收：解锁 A 套（不结局）→ 进房换装面板 A 可选（应读 game/本局）；结局后 gallery/新周目可选（sys/merge）；读 PC 档（game 位 9、sys 位可能更多）→ 换装面板可选=game 位（PC 同）；若发现面板读 sys → 分轨后本局解锁不进面板，需改读 game。ScheduleStore.mergeSysFlag 用 game|sys → sys ✓；Flow.unlockCostume 写 game ✓。

## 回归/证据/合并建议
- 证据：tablet accept 7/7（r74_tablet_accept.log）、Suits 15/15（r74_tablet_suits.log）、crash 空；r74_* 归档齐（tablet1/2/3、item1/4/5a、b2、defer、b2_new、JSON、脚本、截图 dots0/1+crop）；EX667_NOTES 11KB。
- 合并建议：当前 需修 ④；其余 ① ② ③ ⑤a ⑤b ⑤c 可接受。④ 修 A 或 B 后：tablet+emulator 各抓 ≥1 次 keep 样本（reset 采样不再全 0）+ 回归 accept/Suits/① ② ③ ⑤c → 可合并 main（附已知差距）。若选 B（回退 keepPoseMain）改动最小、可立即合并并把“同姿势 no-op 精确对齐”列差距。
- 已知差距/记录（合并时写 docs）：② 全屏停 218–221ms（目标 180–200 未达：switch 196–201 含 inflateParse 112；可后续 show 期后台预读/同帧触发省 16ms；show full 313–324≈19f 核对）；③ fukidots 方案 A（PC 截图待精调 gain22/cap64；GL 回退无点；文字色=用户选择保留浅紫 vs PC 0xFF303030）；④ 修后残余：旧 main 续播（换新姿势时 PC 续播 vs flat 丢弃）、PC 多 main（RESET 后播+旧 pose）共享变量逐帧语义待 PC 录屏/eluna、keep 与 RESET 共享 12f 回摆是否 PC 有；① 背景 z==null reacting（PC 任意位置 endReaction；flat 仅 z!=null）；⑤c 换装/gallery 读取来源确认、historyLines/hasSelect/outline remove 未实现；承 R26/R28 其余未闭合（flatlive=0、mesh 官方录屏、bm19/color/1.4/GL/PC 录屏、平板长稳等）。

---

## 附：R29 ④ 回退复核（2026-12-29 21:20，commit 5a8e69d；最终结论：可合并）
- 对象：temp/ex667-fix 新 commit **5a8e69d**（非 amend；父 31cac7a；diff 31cac7a..HEAD 仅 FlatEval.kt + FlatEmoteRenderer.kt 两文件 +22−33；① ② ③ ⑤ 未动 ✓）；新 debug lite **4D8B64427CDEF2849C023EBD439322A0 / 442,082,119**（tablet+emulator 同包）。
- **FlatEval 回退核对 ✓**：switchStandbyPose 恒 build/seek0 从 0 重播（返回 1/0，无 2）；stopTagsReset() 无参、总是清 ordinaryTargets / main.elapsed=0 / 清 cursors+targets / seekOrdinary(main,0) 重播；RESET 照旧 11t + 共享变量由 pose（从 0 重发）覆盖 → 与 EX666 行为一致；注释明确 R29 方案 B 与已知差距 ✓。
- **FER 同步核对 ✓**（R29 WIP 阻断项已解）：endFlatReaction 恢复顺序 stopTagsReset() → getStandbyTimeline(true) → applyStandbyPose；L215 无参调用 ✓；keepPoseMain / noop / r==2 分支与日志全部移除（grep：无 KEPT / main kept / mainNoop / keepPoseMain=1 / r==2 于逻辑与日志；仅 FlatEval 注释提及与旧词 tagMains keep）；诊断保留：tags reset 行加 mainElapsedBeforeReset、pose 行 same-as-old-pose=1 + replay=1 + mainElapsed；tier 变日志只保留 np!=oldPose 分支（不再有 r==2 分支）✓。
- **keep 样本复核**（log_r75_tablet_item4 / log_r75_emu_item4）：
  - tablet：10 次 endReaction、2 次 same-as-old-pose=1；keep 样本 1（C03）：pre head_UD=5.77 eye=-0.71 mouth=10 → t+1 6.55/-0.64/0 → t+8 8.90 → t+20 11.54 → t+32 13.67 → t+40 14.90 → t+50 15.80（沿 C03 pose 曲线/保持；**无全 0 中性**）；样本 2：t+40 eye=5.00 eyebrow=40 mouth=30 cheek=1 head_UD=16.34 → t+50 17.60（pose 保持）✓；无 keep 中性复现（对比 31cac7a 的 t+14..t+40 全 0.00）。
  - emulator：8 次 endReaction、3 次 same-as-old=1；keep 样本：t+1 head_UD=22.86 → t+8 24.04 → t+20 20.89（沿 pose 目标；非 0）✓；mainElapsedBeforeReset 48/47 正常（回退前旧 main 的 elapsed 记录；applyStandbyPose 的 mainElapsed=0.00→0.00 因 reset 后读取，诊断用 BeforeReset 更准 → 记录）。
  - 与 EX666 同：同姿势从 0 重播 ±1–2° 回摆、无中性 ✓；非 keep 路径（新姿势 4/5）、tier 变、rotation、换装行为与 31cac7a 相同（diff 仅 ④ 相关）✓。
- **回归**：r75_tablet_accept.log = flat 7/7 PASS ✓；r75_tablet_suits.log = -Suits 15/15 PASS（PASS 行齐）✓；crash 空 / app.log FATAL/ANR 0（未单独落 r75_crash 文件 → 小项建议随手存）；emulator final room+fuki 正常；①②③⑤c 未动 ✓。
- 残余/记录：--ei flatsuitfail 1 回退注入未加（可选；fallback 逻辑未改）；PC _playTimeline 同 label no-op 与“换新姿势时旧 main 续播”未对齐（=方案 B 已知差距；同姿势 ±1–2° 回摆）；② 仍 218/221ms（R29 §② 结论不变）；r75 crash raw 归档小项；其余未闭合照 R29 §合并建议。
- **最终判定：④ 回退复核通过；EX667（31cac7a + 5a8e69d，temp/ex667-fix；debug lite 4D8B64…）可合并 main（附已知差距）**；① ② ③ ⑤a ⑤b ⑤c 维持通过/可接受；④ 改为“已回退=EX666 行为 + 已知差距”。

---

## 附 2：R29 收尾确认（2026-12-29 21:45；无代码改动，commit 仍 5a8e69d）
- r75_crash.log 已补档（我核：tablet PSXBB21904901164 + emulator-5554 crash raw 空；crash_nonempty_lines=0；applog_FATAL_or_ANR_lines=0）✓ → R29 附节“crash raw 未落文件”小项闭合。
- mainElapsed 读取时机：apply 行 mainElapsed=0.00→0.00 因 stopTagsReset 先 seek0；旧 main elapsed 以 tags reset 行 mainElapsedBeforeReset 为准（已记 notes）→ 记录闭合（诊断口径）。
- ⑤c 换装面板/gallery 读 game/sys 确认（我核）：换装面板 15 格全可选、不读 costume 位做门控（SUIT_ORDER 直接映射；MainActivity 无 costume 解锁门控）→ 无“面板读 sys”问题；gallery 用静态 unlocks.json（GalleryActivity L62-70/963+；未随存档 costume 位变化）→ 既有设计、非本轮改动；Flow.getSysArrayFlag="costume" 读 sys_costume_00（跨周目）、getGameArrayFlag 读 game costume_00（本局）；initFlag0（ScheduleStore 230-235）：新游戏从 sys 拷 game（默认 i=0/3 置 1 = 初始两套，PC 同）；mergeSysFlag（264-268）：game|sys → sys（结局）；写侧改动（flagsOf/liveCostumeBits/apply/history）只动本局 game 位 → 解锁 A 不结局：game 有、sys 无（PC 对齐；不跨周目）；结局 merge 后 sys 有；新周目 initFlag0 拷回 → 跨周目 ✓。
  - 记录（既有差距，非 EX667）：gallery/EXTRA 的换装解锁显示=静态 unlocks.json（不随存档 sys 变），PC 用 sysflag costume（跨周目）→ 既有差异不在本轮范围；换装面板无解锁门控（15 格全可选）与 PC 是否一致未单列（既有）。
- 可选未做（记录）：--ei flatsuitfail 1 回退注入；③ fukidots B（等用户 PC 截图）；PC 同 label no-op/旧 main 续播精确对齐（已知差距）。
- **最终结论不变：EX667（31cac7a + 5a8e69d，temp/ex667-fix；debug lite 4D8B64427CDEF2849C023EBD439322A0 / 442,082,119）可合并 main（附已知差距）**；① ② ③ ⑤a ⑤b ⑤c 通过/可接受；R29 所有未闭合/记录项见 R29 正文与附节；docs 由 Lead 按 EX667_NOTES + R29 更新。
