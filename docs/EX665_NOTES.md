# EX665（temp/pc-align-3，从 main d7600fd）：第 1 批 — flick 拉伸 + 微动默认关 + 帘子 hide-done resume

- 分支 `temp/pc-align-3`（main d7600fd 切出；main 未动）；debug lite **`4DB9F2D506D058F61615AEB8A760304F / 02:53:40 / 440,127,964`**。
- 改动文件：FlatEval.kt（7 条 flick diff + per-diff 动态权重）、FlatEmoteRenderer.kt（flick tracking / pollFlick / 阈值）、StageRenderer.kt（转发）、MainActivity.kt（人物起手 flick / 微动开关 / hold modeFix / 出区 30f / 帘子 hide-done resume / flickThresholds）。

## ① flick 拉伸（人物起手才生效；PC pollingTracking 11916-11978 / PosSampler 14117-14325 / tchMulList 10325-10370 / _playTimeline 1923-1942）
- **FlatEval**：新增 7 条 flick diff（頭部フリック左右/上下/傾き、身体フリック左右/上下/傾き、フリック特殊変形）`beginFlickDiffs()`（幂等；从 0 播；播完 `seekTimeline(0)` 重启=PC 下一帧 playTimeline(name,3)+blend 0→ratio）；`setFlickWeights(FloatArray(7))`；`refreshEv()`：`ev[k]+=v*flickW[i]`（可负；**不乘 diffW、不占 tagDiffs/lastTagDiff/endReaction**）；`stepOne()` 推进 + finished 重启；日志 `flick diffs begin (7 条; …)`、`flickDebug`。
- **FlatEmoteRenderer**：`flickTouchDown(zone,x,y)`（baseTouchPos=DOWN 舞台坐标；isTracking=0）/ `flickTouchMove`（移动 > moveTh → modeFix=true, isTracking=true, delayTouchPos=baseTouchPos；粘滞）/ `flickTouchUp`（清 touchName/isTracking/modeFix；dtl 每帧 -=/6 衰减）；`pollFlick(ev)` 每帧（GL，stepOne 之前）：`delayRatio=10/passedFrame`；tracking：`delay += (last-delay)/delayRatio`，`rad=atan2(dy,dx)`，`sqrMag < swDist² → mag=sqrMag/swDist²`，`dtl=(cos·mag,sin·mag)`，`ofs=head?1:3 + (|deg|∈[45,135) ? 1 : 0)`；否则 `dtl -= dtl/6`；`tchMulCrnt[i] += (row[i]-cur)/delayRatio`（TCH_MUL 5×7 = PC 10325-10370）；`w = dtl.x*cur[0], dtl.y*cur[1], dtl.x*cur[2], dtl.x*cur[3], dtl.y*cur[4], dtl.x*cur[5], dtl.y*cur[6]`。日志 `flick down / modeFix / flick track=… ofs=… dtl=… w=[…]`（限流）+ `flick release` + `flick decay done`。
- **MainActivity**：`flickThresholds()` 按 **R21 §5 口径**：设备宽度 cm = `2.54*view.width/xdpi` 分档 `<10/<16/<20/≥20` → move 舞台 px `10/5/4/4`（×skinshipCameraScale），swipe 舞台 px `120/60/48/48`；**modeFix 与松手 act 共用**（release act = isModeFix）。人物起手 DOWN：`flatFlickDown`；MOVE：`flatFlickMove`；UP 同区：`modeFix` ? fuki act=1 + `startSkinshipSwipeFx` + `skinship: swipe …` : fuki act=0 + `skinship: tap …`；不同区：不 fuki/不特效 + `release outside zone`。背景起手仍走相机拖动（char 分支 return 早于 `wantDrag`，不置 `skinDragging`）。
- **出区 30f**：MOVE 中 `zNow==null||zNow!=skinTouchZone` 累计 500ms → `touchName=null / isTracking=0`（`flatFlickUp`）+ 停拖尾；出区后本次触摸不再恢复（PC touchName=null 后同手势不再采样）。
- **hold 300f 必须 modeFix**：5s 到点若未 modeFix → `skinHoldPending=true`（`hold 300f reached but !modeFix → kick pending`），MOVE 中一旦 modeFix → `fireSkinHoldKick`（lotReaction(1)+swipe_release_effect）；已 modeFix 则直接 fire（`hold 300f → swipe react … (modeFix)`）。
- **实测**（emulator 2400×1080@~420dpi → 宽 ~14.5cm → idx1：moveTh=5.0 / swDist=60.0 stage）：`input swipe 1200 304 1200 460 900`（头→下 156 设备 px）：`flick down zone=head at 480,153 baseTouchPos=(480,153) isTracking=0 (moveTh=5.0 swDist=60.0 stage)` → `modeFix=true → isTracking=1 … at 480,169`（移动 ~16 舞台 px）→ `flick track=1 ofs=2 dtl=(0,0.624) w=[0,0.608,0,0,-0.122,0,0.061]`（head+竖直 90°→ofs=2 ✓）→ 松手 `flick release (… mulOfs=2)` + `swipe fx at 480,231 stars=60` + `skinship: swipe head d=0,78 modeFix=1` → 衰减 `track=0 dtl=0.279→0.031→…→0`（weights→0）✓；crash=0。

## ② 微动默认关闭（--ei reactmicro 1 才开）
- MainActivity `reactMicroOn = --ei reactmicro 1`；`playSkinshipReaction` 全部调用（人物起手 UP / 旧兜底块）加 `if (reactMicroOn)`；FlatEmoteRenderer 6×100ms `playReaction` 逻辑保留但默认不调用。
- 实测：默认 swipe/tap 无 `flat: react start`；`--ei reactmicro 1` + tap head → `flat: react start zone=head …` → `flat: react end (idle)` ✓。理由：PC 无独立 reaction（isla_timeline react=0；触摸=fuki+flick 形变）。

## ⑦ 帘子 hide-done resume（PC mode 3 = show+hold+hide）
- MainActivity watchFlatSuitSwitch hide 起点：不再立即 `setSkinshipChanging(false)`；改为 `ui.postDelayed({ setSkinshipChanging(false); log("curtain hide done (~350ms) → … standby resume") }, 350L)`（hide 期间仍冻结）；`setFlatDiffWeight(1f,500L)` / SE / sameSuit 仍在 hide 起点（500 淡入从 hide 起点，PC updateCurMot）。
- 实测（r65a）：`curtain show start` 32.633 → `frozen remaining=8314ms` 32.661 → `suit switch done` 33.377 → `curtain hide start` 33.420 → `curtain hide done` 33.771（+351ms）→ `standby rotate resumed (remaining wait 5000ms continues; not reset)` 33.789 ✓（旧：resume 在 hide start+3ms）。

## 验证 / 回归
- accept flat **PASS 7/7**（emulator-5554，`-Mode auto`）✓；crash=0（log_r65a/log_r65b）。
- skinPanT0 已在 EX664（本次未改）；`--ei fromadv` 日历/档位沿用 EX664 证据（真实 ADV 流程留 ④）。

## 未做（后续）
- R21 §5 P1 余项：按住且反应已出 `endReactWait 40f` 收尾+swipe_effect（现为 voiceMs+2500 的 toStandbyWait 近似；未按住 150f 已有）；`flick` 与 `showSkinshipFuki` 的 `act` 语义（root: release act=isModeFix ✓；legacy 兜底块仍用旧阈值，仅 skinReacting/非常规路径）；`--es fukizone` 仍保留。
- 粒子运行时（touch_effect/swipe_effect/swipe_release_effect 官方 L0-L5/拖尾/FxRuntime）与口型精化：按 R21 后续批次。
- @d40/多 diff、真实 ADV：下一批。

## 证据
- work/flat_impl/ log_r65a_crash.txt(0)、log_r65b_crash.txt(0)；console 日志见对话（r65a/r65b）；脚本 r65a.ps1、r65b.ps1。

## EX665 第 2 批（temp/pc-align-3，接 e778527）：R22 P1-a/P1-b + held endReactWait 40f + P2 + fukivoice 调试 + @d40/3-diff 实测

- debug lite **`0E855DCD7D6060B7EAB7C88120CD72F0 / 03:02:04 / 440,129,015`**；改动 MainActivity / FlatEmoteRenderer / StageRenderer。

### R22 P1 修复
- **P1-a release 守卫**：同区松手 `modeFix && skinReacting` → 不抽新台词、不播 release（`skinship: release while isReaction && modeFix → no fuki/no release (PC 11263-11273)`）；!modeFix 或 !isReaction 仍照常。
- **P1-b modeFix 阈值 ×√0.7**：`moveStage=[10,5,4,4][idx]×0.83666`（去掉 ×skinshipCameraScale；PC mZoom=ZoomDef[0]=0.7；idx1→4.18 舞台 px）；`swStage=120/60/48/48` 不乘 zoom。
- **P2**：hold kick 用当前手指点（`skinTouchCurX/Y` 随 MOVE 更新）；出区 30f 日志；`flatFlickResetBase`=PC 11217。

### R21 §5 P1：held endReactWait 40f（补完）
- showSkinshipFuki 记录 `skinFukiDoneAt = now + max(ms, voiceMs)`（文本/语音结束近似）；MOVE 人物起手：`skinReacting && now>=done` → `endReactWait` 计时；**>40f（41f≈683ms）** → `endSkinReaction("held40f")` + `skinHeldTrail=true` + `flatFlickResetBase(pos)` + 日志 `held endReactWait 40f expired → endReaction + swipe_effect (motSwEff.play(swipe_effect), baseTouchPos=pos)`；之后按住期间 `skinshipDragFx(pos)` 跟手（swipe_effect 循环）；`endSkinReaction` 清 `skinFukiDoneAt/skinEndReactAt`。反应中冻结 flickMove（PC 11202-11206 early-return；delay 继续收敛）。
- 实测 r65c：`input swipe 1200 304 1200 360 9000` → `hold 300f → swipe react head (modeFix)` → fuki → `held endReactWait 40f start (wait 683ms=41f)` → `react end (held40f)` → `held endReactWait 40f expired → endReaction + swipe_effect (… baseTouchPos=pos) at 480,174` → 9s 松手（!isReaction、modeFix）→ 正常 `fuki act=1` + `swipe fx` + `skinship: swipe head d=0,28 modeFix=1` ✓。
- 不动长按 6s：`hold 300f reached but !modeFix → kick pending` → 松手 `fuki act=0 … v=pmch_001` + `skinship: tap head d=0,0 modeFix=0`（无 kick）✓。

### @d40 / 多 diff 实测（Lead 建议的 `--es fukivoice` 调试）
- 新增 `--es fukivoice pmcl_003|pmch_003`：`findFukiByVoice` 递归扫描 skinship_text 按 voice 直选条目（绕过 lot 抽签；日志 `fukivoice=… 强制选中（绕过 lot 抽签）`、`src=debug-voice`）；`--es fukizone` 仍用于 zone 日志。
- **@d40**（`--es fukizone arm_l --es fukivoice pmcl_003 --ei like 0`，tap 头，3s 后再 tap 取消）：`fuki zone=arm_l act=0 src=debug-voice bad/hit_arm_l v=pmcl_003 ms=4150` → `fuki tag diff=40 at char 0` → `playTag main 表情_悲しみ start from 0` → `playTag diff わくわく not playing → start from 0` → `tag diff=40 -> わくわく (diff)`；取消（DOWN endReaction touch）→ `tags reset (… mode=lastDiff=tag → remove ONLY latest tag diff; older tagDiffs keep; loop keep; tagMains keep; … after: mains=1(motion_01:stale) diffs=0() lastDiff=loop)` → d40 loop 为唯一 tag diff 被移除、**loop keep** ✓（日志 `log_r65_d40.txt`）。
- **3-diff**（`--es fukizone head --es fukivoice pmch_003 --ei like 0`，tap 头，3.6s 后 tap 取消）：`v=pmch_003 ms=5867 charMs=244` → `tag diff=45 at char 0` → `playTag diff びっくり（小） start from 0`；`tag diff=50 at char 5` → `playTag diff うつむき start from 0`；`tag diff=54 at char 9` → `playTag diff ぶりっこ start from 0`（3 diff 同句并存）；期间 `tag prune finished-zero diffs=1`（已播完且 out≈0 的旧 diff 被清，任务-48 清理）；取消 → `tags reset (… after: mains=0() diffs=1(うつむき) lastDiff=loop)` → **只移除 latest（ぶりっこ d54），旧 diff うつむき 继续** ✓（日志 `log_r65_multidiff.txt`）。
- 结论：@d40/多 diff 的「只停 latest、旧 diff 继续 / loop 继续」在设备上抓到并符合 PC 语义。

### 回归
- **accept flat 7/7 PASS**（`log_r65_accept.txt` 归档）；crash=0（log_r65c/log_r65d）。

### 未做（下一批）
- R21 ② FxRuntime / release L0-L5 修正 / 拖尾官方化 / touch 对齐（touch 主体现行近似保留；`--ei fx2 0` A/B 未做）；③ 口型 4 点；④ 真实 ADV 由 Lead 实测走通（`--es scene sel_skin_01.ks --ei fastboot 1 --ei skinship 1` → `loadScene → 进房间 fromAdv`，日志 `enter tier pc-align fromAdv=true saveTier=2 → koukando=2 poseTier=2 calendarDay=1`；截图 r66_realadv.png）；剩余：flick 视觉截图/out 日志（head_LR=30 已 log `left char 30f`）、swipeDist/swipeDeg/checkSwipe 未搬（记录）、legacy 兜底旧阈值（记录）。

## EX665 第 3 批（temp/pc-align-3）：FxRuntime 官方粒子/特效运行时（release L0-L5 + 拖尾 + touch）
- commit：本批；debug lite **775E5540C3BCDA16C4BAA9662E2C78DD / 440,153,095 B**（Emulator-5554 已装；accept flat 7/7 PASS log_r67_accept.txt；crash=0 log_r67_crash/ab/gl_crash=0）。
- 改动文件：**新增 FxRuntime.kt**；MotionDoc.kt（Layer/Part 补 particleInheritOpacity / particleFlyDirection / particleAccelRatio；emitterPart 透传）；StageRenderer.kt（fxRt 接入 touch/release/drag；SkinUiFrame.fxDraws；drawFxDrawsCanvas/Gl；setBlend(forceMul19)；GL 兜底关 scissor）；MainActivity.kt（--ei fx2/fxfrz/fxrelfrz/fxdragfrz/fxspread/fxlife/fxvel/fxchild/fxdel/fxdbg；拖尾改 modeFix 后启动 = PC 11237）。
- 口径：R21 §1–§3/§9 + **R24（eluna emote.rs:6126-6767 逐行）**；与 R21 §9.2 差异：出生偏移=particle=1 圆盘 (cosθ,sinθ)·sqrt(rand)·16 ×emitter zoom（touch 16px / swipe·release 22.4px），prt.range 是方向角抖动（数据 0）；flyDir1=沿偏移径向飞；粒子旋转=rand(amin,amax)；zoom 只乘 sprite 层与粒子出生偏移（speed/child 不乘 1.4，--ei fxvel / fxchild 可调 %）；inheritOpacity 仅 !=0 才乘母层 opa（star=48/255=0.188，L0/L4/L5 opa200 不继承，L1=1.0）；content 空/type0 ⇒ 该 emitter 粒子不画不回收（--ei fxlife 1 切回按 child 寿命跑完）；deleteOutside=屏 960×544 四边扩 5%（--ei fxdel 可配）+ has_entered 闩锁；maxNum 淘汰最老；trigger=1 边沿 N=floor(rand)；trigger=0 首颗 1.5f、每颗独立；bm 16 alpha/17 add/19 DST_COLOR 乘算/20 滤色，color=-1 当白不改 blend（ring_2 L1=bm16 白）。
- 实现：FxRuntime 持有 touch/release OneShot + drag DragState（UI 线程 start/dragEmit，GL 线程 frame()，Choreographer dragTick/dragDraws）；sprite 层用 MotionDoc.parts（occ/zcc 曲线）；child 逐粒子按 age 调 parts；每发射器 maxNum/出屏/内容门控；绘制表按层序（emitter 取历史最大 idx；release 0→5 升序 = 背→前）与创建序稳定排序；overlay Canvas（ADD/MULTIPLY）与 GL（drawQuad + setBlend(bm, forceMul19=true)）双路；钉帧模式首帧从 0 以 0.5f 预演到目标帧（t=0/t=10 边沿真实触发）。
- 实测（emulator-5554；r67a/e/f 脚本；log_r67_release.txt / log_r67_touch.txt / log_r67_ab.txt）：
  - release（--ei fxrelfrz N；输入 swipe 1200 304→1200 460 900ms，release@480,231）：
    t=0：frame draws=63 {swipe_release_effect:3, star:20, ring 40} + burst L3 star n=20 atT=0、L5 rainbow n=20 atT=0（ring_2..2k 六色随机）；
    t=10：draws=103 {sprite:3, star:20, L5 40, L4 40} + burst L4 order=4 n=20 atT=10 birth=10（离屏/位置 480,231）；
    t=15：draws=102 {sprite:2, star:20, rings 80}；t=20：draws=80 {star:20, rings 60}（L5 age20 只余 L0 层）；t=30：**L5 content ended t=21 → hidden**、L3 content ended t=30 → hidden、draws=20 仅 L4（age20）；截图 r67_release_t0/10/15/20/30.png（t0 三环 0060/0082/0081；t10 20 彩环铺满脸/胸；t20 星+彩环；t30 仅极淡 L4）。
  - A/B：--ei fxrelfrz 21 默认 draws=40（L5 hidden）/ --ei fxlife 1 draws=60（L5 续跑 age21）→ r67_release_t21_default/fxlife1.png；--ei fxspread 0 → spread=zero(A/B)（r67_release_t21_spread0.png）；--ei fx2 0 旧近似：日志 touch fx: burst n=20…、skinship: swipe fx at 480,231 stars=60（r67_fx2_0_touch.png 等）；--ei uioverlay 0：GL 路 draws=103 同口径（r67_gl_release_t10.png；GL 路 FX 在 flat 角色之下，属 uioverlay 0 已知限制，overlay 路在角色之上）。
  - 拖尾（fxdbg 1，长按头区滑动 4.5s）：drag t=10.6 ring=7 flash=7 → t=17.7 11/11 → t=25.7 16/17 → 稳态 ring≈15-16 flash≈17-18（emitted≈2×t，removed 随寿命 23/26 回收；出屏/上限逻辑生效）；截图 r67_drag_liveA/B/C.png（沿手指六色环+闪光；liveC 松手后 release 彩环+气泡）；--ei fxdragfrz 15 → r67_drag_frz15.png（六色环围手指）。拖尾只在 modeFix 后启动（PC 11237），长按不动不发射。
  - touch（--ei fxfrz N，按住头 2.5s）：t=0/10/20 draws=23 {touch_effect:3, star:20}（三环 0060 + 20 星 0.188/ApplyZoom×s/bm17→16@10f）；t=30 draws=2、t=40 draws=1（星 21f 已收、L1/L2 依次到 0）；截图 r67_touch_t0/10/20/30/40.png（t0 三环明显）。
  - 回归：accept flat 7/7 PASS（log_r67_accept.txt）；crash r67_crash/r67_ab_crash/r67_gl_crash=0。
- 未闭合/记录：① GL 兜底路（uioverlay 0）FX 在 flat 角色之下（既有 GL UI 同层限制；默认 overlay 在角色之上）；② bm19 在 Canvas overlay 只能与本层已画内容相乘（透明层上≈source），GL 路才是真 DST_COLOR；③ color 缺省 bm17 白 vs 0.5 灰待核（按白）；④ deleteOutside 5% 扩边为宿主口径（--ei fxdel 可配）；⑤ 拖尾 child 尺寸是否该 ×1.4 待录屏对拍（默认按 eluna 不乘，--ei fxchild 140 可 A/B）；⑥ 口型 4 点 → 下一批。

## EX665 第 4 批（temp/pc-align-3）：口型 4 点（PC SkinVoice 帧计数/0 必发/ev==null pending/口パク层绑定核对/mesh 逐帧）+ R25 P2
- commit：本批；debug lite **A4BFB4A1DF20D4BFF9C026916E3436FA / 440,156,773 B**（emulator-5554 已装；accept flat 7/7 PASS log_r67_accept2.txt；crash=0 log_r67_lip_crash/log_r67_lip_mesh_crash/log_r67_final_crash=0）；脚本 r67i/r67j/r67k.ps1。
- 改动文件：StageRenderer.kt（PC SkinVoice 采样器重写：帧计数/首帧 immediate/end→0/触发条件；stopFukiTalk 在 hide start、hide done、reset/enter、exit room、换装(flat/legacy) 必发 0；R25 P2① stopDragFx 清拖尾；P2② overlay FX 挪到 fuki 之后）、FlatEmoteRenderer.kt（ev==null→pendingTalk 队列 + live 首 tick flush；live=0 静态记 talk stored；--ei flattalk/flatmouth 覆盖）、FlatEval.kt（talkOverride/mouthOverride；口型诊断日志：mouth layer / mouth mesh）、MainActivity.kt（closeSkinship→stopFukiTalk("exit room")、watchFlatSuitSwitch/legacy→stopFukiTalk("costume switch")、--ei flattalk/flatmouth）。
- ① ev==null 不丢 talk：FER.setTalk 在 eval==null 且 live 时写 pendingTalk，live 首 tick（draw 内 drainFlatOps 后）flushPendingTalk → applyTalk；非 live（--ei flatlive 0 静态）eval 不保留/不重算 → 日志 "talk stored ... (flatlive=0 静态：不重算场景 → 口型仅 live；文档已记)"（R21 §9.5 允许的最小方案；文档写明口型仅 live）。
- ② 采样（PC SkinVoice 14065-14103 / R21 §4.1）：帧计数 = age/16.7；未开始 → 立即 mlist[0]（talk first idx=0 v=.. last=arr[0]/itvl=0）；此后按帧 _itvl++/_idx++；idx≥max-1 → end；条件 = end || _itvl>5 || |val-_prev|>1.0 才下发（end 下发 0；_prev 只在下发时更新；_itvl 只在下发时清零；每句日志限 60 行）。日志：talk first / talk send idx=.. v=.. d=.. itvl=.. / talk end idx=.. sent=0.00 / talk zero (原因) / FER talk v=.. 与 talk v=0.00 (mouth close)。
  - 实测（log_r67_lip.txt）：pmal_005（mlist 251 帧）talk first idx=0 v=0.28 frame=18 → send idx=1 v=3.12 d=2.35 → ... → talk end idx=250 frame=255 v=0.76 sent=0.00 itvl=5 d=0.01 → FER talk v=0.00 (mouth close)；pmal_001 mlist=272 → end idx=271 sent 0；pmcl_003 mlist=249 → end idx=248；pmcl_004 mlist=239 → end idx=236；pme_008 mlist=105 → end idx=104 sent 0。
  - 退出必发：pmal_005 句中按 back → talk zero (exit room; idx=60; PC end/voice-stop → face_talk=0) + FER talk v=0.00；hide start/hide done/costume 均有 stopFukiTalk 路径（代码 + r67k B/C 证据）。
- ③ face_mouth × 口パク（核对结果：flat 已实现 变量绑定层 + type3 子层，无需改渲染）：
  - 数据：face_parts/口パク layer[0] 1 parameterize=0(face_talk) → child face_mouth parameterize=1(face_mouth) → child 口_種類 type=3, parameterize=1(face_mouth)；FlatEval walkLayer 的 pz(Number→params[idx]) 已按 parameterize 取 params[1]=face_mouth → 口_種類 帧选 icon=口_基礎/口_怒/口_哀/口_笑/口_特殊1..4；mien 表情 timeline 的 face_mouth 命令走 issueOrdinary 的 begin_frame 立即整数（FlatEval 1442-1446）。
  - 实测（log_r67_lip.txt，真实 @m tag）：@m27 びっくり(face_mouth=10)→口_怒；@m38 感嘆(0)→口_基礎；@m1 微笑み(30)→口_笑（同句三次切换）；@m2 笑顔(30)→口_笑；@m3 真剣(10)→口_怒；@m13 照れ困り(44)→口_特殊3；@m9 困惑(44)→口_特殊3；@m20 上目不安(20)→口_哀；@m4 悲しみ(0)→口_基礎（同句 @o1=motion_01 后 face_mouth=20→口_哀）。截图 r67_lip_A_m27/B_m20/C_m4/D_m2/E_m3.png。
  - 数据口径更正：表情_悲しみ 的 face_mouth=0（→口_基礎），口_哀 对应 face_mouth=20（表情_上目不安 @m20；本句 @o1 motion_01 会设 20）。
- ④ mesh 逐帧（--ei flatmouth 30 --ei flattalk X；face_talk→口_笑 state 的 layer 笑 t=face_talk*12）：log_r67_lip_mesh.txt：
  talk=0 → t=0 frame0 icon=0016 dev=0.00（闭）；talk=1 → t=12 frame1->2@mt=0.00 icon=0017 dev=0.24；talk=3 → t=36 frame2->3@mt=0.00 icon=0017 dev=0.08；talk=4 → t=48 frame2->3@mt=0.50 dev=0.04；talk=5 → t=60 frame3 icon=0017 mesh=null(identity) dev=0.00（开）。截图 r67_mesh_talk0/100/300/400/500.png（talk0 闭嘴细线 vs talk500 张嘴）。真实台词里也抓到 mesh 逐帧（口_笑 t=18.36 frame1->2@0.26 dev=0.20 / t=32.4 @0.85 dev=0.11；口_怒/口_基礎/口_哀 同理）。
  - pose 切换基准：口型 state 的 mesh 只由 face_talk 驱动（t=0..60，talk=5→60）；pose/表情切换只改 face_mouth/头身变量，不复位 talk 采样器（r67 日志 tick 87→141 表情切换后 talk 序列连续；口型 mesh 跟随当前 talk）；记录为风险点（未逐帧对拍官方录屏）。
- R25 P2：① stopSkinshipDragFx 现在同时清拖尾粒子（fxRt.resetDrag；release/kick/出区/UP 共用；旧近似 fx2=0 仍按寿命跑完）——r67k A：drag start → release start → 仅 release frame draws=103（无残留拖尾）；② overlay 绘制顺序改为 气泡→FX（fuki 不再盖 FX；close 仍在 FX 下，记录）。
- 未闭合/记录：① flatlive=0 静态无口型（文档记：口型仅 live；eval 一次性不重算）；② 口型 mesh 与官方录屏未逐帧对拍（t36..60 数据帧/插值日志已核）；③ pose 切换基准按"talk 时钟独立"记录；④ "语音实际停"用 endReaction/hide 近似（PC SkinVoice 按 voice.playing 判停）；⑤ close 层仍在 FX 之下（重叠罕见）。

## R26 复核后补充（无代码改动；commit 仍 60233e3）
- 措辞更正：pending 为**单槽 latest pending**（非队列）；commit 文案/日志 "queued/队列" 实际=保留最新值，live 首 tick 以 frameNow 重放。日志文本保留（代码未改，避免复核后变更 commit）。
- 观察 1（emitFukiTalk 稀疏）确认：口型采样只挂在 fuki 绘制路径（overlay drawFukiCanvas / GL drawSkinshipFuki，st != show 才调）；overlay 重绘由 GL 房间帧驱动（kickSkinUiIfChanged dyn=fukiText 非空 → postInvalidate），emulator 房间帧本身只有 ~10-20fps（flat live tick 同拍：日志 tick 87→90 跨 frame 23→40）→ 采样调用间隙 6-20 帧。因为采样器按 frameNow 逐帧重放、最后一次发送=当前帧 PC 等价的 last-sent 值，且画面本来只在那些帧重绘，所以发送时刻滞后不造成"错值/块跳"；真实 60fps 设备上调用=每帧。记录级。
- 观察 2（show 17f 不驱动口型）确认：drawFukiCanvas / drawSkinshipFuki 在 st=="show" 提前 return，首个 emit 在 age≥17f → 首值在 ~0.28s 到达（随后重放到当前 idx）；与 PC voice 帧 0 即开始有约 17f 滞后。记录为已知差距（可改：show 期间也 emit；本轮不改，保持 R26 通过 commit 稳定）。
- 观察 3（jank：PC 整步跳 vs flat 逐帧重放）与 4（close 仍在 FX 下）记录。
- 未闭合照 R26 §7，合并由 Lead 执行。
