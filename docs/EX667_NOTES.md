# EX667 实施记录（temp/ex667-fix；2026-12-29 晚）

debug lite：**最终 MD5 4D8B64427CDEF2849C023EBD439322A0 / 442,082,119**（R29 ④ 方案 B 回退版；commit 见下）。历史：31cac7a=R29 前版 C1F72D643C6D3F8B1022F5333724A930（keepPoseMain，④ 有中性回归，不可合并）；C89B2FD2（hold16 对照）；39884CC1（B 回退初步，无 diag）。
分支：temp/ex667-fix（从 main caaf3ce 切；未动 main/docs/reviewer）。

## ① 长按后误拖（PC 11300）
- MainActivity：新增 skinReactConsumed；DOWN 在房间角色区且 skinReacting → endSkinReaction("touch") + skinTouchZone=null + skinReactConsumed=true + log `skinship: reaction consumed touch ...`；MOVE 在房间分支前 `if (skinReactConsumed) return true`（不进 flick/petting/拖尾/角色/背景相机分支）；UP 在 swallowUp 后 `if (skinReactConsumed) { clear; skinTouchZone=null; skinHoldGen++; log ...; return true }`；CANCEL 清标记；新 DOWN 重置标记。
- touch_effect：DOWN 的 startSkinshipTouchFx 在 reaction 分支之前执行 → reaction-DOWN 同样播（PC 11290-11296）✓。多指：skinTouchInvalid 仅在 WebView 路径设置（GL 房间路径不设），consumed 在 MOVE/UP 最先判 → 无冲突；UP 吞时 skinHoldGen++ 冗余防御。
- 背景 z==null 且 reacting：PC 也 endReaction，flat 仍只 z!=null（Lead 定：记录不本轮改）。
- 证据：emulator `log_r74_item1.txt`；tablet `log_r74_tablet1.txt`：hold 5.6s → kick pending → release fuki pme_001 → 0.5s 内 quick press+move 300ms：`touch fx at 480,137` → `reaction consumed touch` → `reaction-consumed touch UP swallowed`；无 flick down/modeFix、无 drag start/end off、无 hold pending/fuki/swipe；随后 tap：flick down + fuki pme_001 正常 ✓。

## ② 帘子全屏停
- watchFlatSuitSwitch：show 满轮询 / switch 轮询 / 首轮 10→5ms；hidden WebView changeSuit 从 switch start 延到 switch 完成（失败/回退分支先补发；回滚 note 分支保持发 curCode）；hold 33→16→**0**（见下）。
- 实测（tablet，C1F72D…）：show done 313ms(full=1) → switch total 201ms（inflateParse 112+eval 30+tex 56）→ suit switch done at 533 → hide start 534 → **hide start−show done=221ms**；ab：show done 324 → switch 196 → done 541 → hide 542 → **218ms**。较 EX666 的 249ms 降 28–31ms；较 hold16 版（234ms）降 13–16ms。
- hold=0 依据：flat switch 已含 create（load+eval+tex=create）；hide 起点=switch 完成后下一 GL 帧=PC case3（create 后下一帧）；显式再 hold 16ms 等于多等一帧。全屏停≈请求帧(~16)+switch(193–201)+检测(≤5)。
- 目标 180–200 未达（switch 本身 193–201 为主项；再压需 GL 同帧触发 switch=把请求帧 16ms 省掉，涉及 FER/StageRenderer 跨层，未做，记录）。允许阈值：switch>170 时 ≤220：ab 218 ✓；ac 221（超 1ms，测量抖动）。
- hide 350/SE 一次/500 淡入/圆圈/fallback/poseFreeze 到 hide done 未改；show 期无 flat switch（日志：show done 之后才 flat: load）✓。hidden changeSuit 延后：`hidden WebView changeSuit(ac) sent after switch done`。
- 证据：`log_r74_tablet1.txt`（hold16 版）、`log_r74_tablet3.txt`（hold0 版）。

## ③ 对话框
- 用户澄清：文字颜色不改 → 已把 0.188 回退为原 0.61/0.61/0.94（4 处：drawTextRunCanvas + drawSkinshipFuki GL 3 处）；表面对照见 r74_tablet_dots0/1（文字=浅紫原色）。0xFF303030 证据（override 12111）保留在 notes/文档，不改代码。
- 气泡背景：PC 207/255 与 flat 一致；0017 底图自带灰白渐变+规则点阵（高 115 内 y≈62（x=46+32k）与 y≈96（x≈64/77+32k），原图点对比仅 1–2 级灰度），平板 2.08× 双线性+207 半透明把点洗没。
- 实现 A（保守）：StageRenderer.fukiDotOverlay：从 motionPageBitmap("pm_skinship","tex#001") 取 0017 区域，在壳体内区（x 14..w-12, y 0.34h..h-10）做局部高通 d=min(dH,dV)（±2px，阈值 0.8），d 越大叠深灰（0x1C1C1C）alpha=((d-0.5)*22).coerceIn(0,64)；缓存 Bitmap；drawFukiDotsCanvas 按 shell part 同变换（cx/cy/sx/sy/angle/flip/opa）叠在 shell 之后，alpha 再乘 207/255；不发明新图案、不动渐变/阴影/文字。--ei fukidots 0/1（默认 1）。GL 回退（uioverlay 0）未加 overlay（记录）。
- 证据：tablet `r74_tablet_dots1.png`（默认开）/`r74_tablet_dots0.png`（A/B 关）+`*_crop2.png` 放大对照：开时壳内下缘可见规则小点两行，关时基本平滑；日志 `fukidots: overlay pm_skinship/tex#001/0017 407x115 dotsPx=287`。仅 overlay/Canvas 路生效。

## ④ 档位→动作（PC 11077-11109 / 11982-12044 / 12063-12091；_playTimeline 1923-1942）
- 核对：getStandbyTimeline（init refill prev=-1、非 init refill 排除 prev、5/7/9s、lotCt>=3、base/prev/list）与 PC 一致；playStandbyTimeline 表：bad→C / normal→B / good→A、loop 恒 待機ループ02（skinship_param.StandbyTimeline/StandbyWait=[300,420,540]）✓；reaction 中 tier 改 defer 到 endReaction 用新 tier ✓（实测 tier -> 0 (reaction; deferred) → endReaction pose 好感度C待機ポーズ02）；rotation 用当前 tier ✓；同 tier 再点不切（requestTier t==curTier 不请求；实测第二次点 A 无 tier 日志）✓。
- 真实不一致（已修）：PC _playTimeline 同 label 且 main 正在播 → no-op（不重建/不 seek0/不重发 targets）；旧 flat 总重建+seek0（且 stopTagsReset 先 seek0）。
  - FlatEval.switchStandbyPose 返回 Int（0 fail / 1 重播 / 2 同 label main 仍在播 → 只更新 tierNow/poseNow，保留 main；若 main 已 finished 仍从 0 重播=PC 播完 playTimeline）；新增 currentMainLabel()/mainPlaying()/mainElapsed()。
  - FlatEval.stopTagsReset(keepPoseMain)：true 时不清 main elapsed/cursors/targets、不 seekOrdinary(main,0)（RESET 11t 仍照常；loop/tag diff 照旧）。
  - FER.endFlatReaction：先 getStandbyTimeline(true) 得 np，再判 keepPoseMain=(label==mainLabel && mainPlaying)；stopTagsReset(keepPoseMain)；applyStandbyPose 复用 np；日志 tag reset 打 pose main KEPT/keepPoseMain=1 np=..；pose 行打 same-as-old-pose/mainNoop/mainElapsed=el0->el1。新 wait 照 PC（getStandbyTimeline 已设 stWaitMs，applyStandbyPose resetWait）。
  - 旧 main 续播（换新姿势时 PC 旧 main 继续播完、flat 丢弃/重建）→ 列已知差距。
- 证据：emulator `log_r74_item4.txt`（12 次 endReaction：2 次 same-as-old-pose=1/mainNoop=1/keepPoseMain=1、mainElapsed=7.00->7.00 / 6.00->6.00、wait 7000）、`log_r74_defer2.txt`（reaction 中切档→endReaction 新档 C02）；tablet `log_r74_tablet2.txt`（C→A→A；10 次 endReaction 2 次 same-as-old=1、1 次 keepPoseMain=1 mainElapsed=59.00->59.00）✓。

## ⑤a FxRuntime 严格 t≥lastTime
- FxRuntime.evalOneShotAt：stateEnd=doc.stateLastTime(obj,state)；strictEnd = !lifeMode && t>=stateEnd-0.0001 → parts=emptyList()（emitter/sprites 全缺席）；日志 `fxreport <tag> state end t=.. >= lastTime=..`；OneShot 记 prevActive（上一非 strict 帧 active keys）→ strict 首帧 pruneKeys=prevActive（刚结束的 emitter：不画但按 child 寿命回收）；L5（t21 早于 state end）保持 gate 冻结 alive；hidden 计数 → 3。--ei fxlife 1 保留旧行为 A/B（hidden=0 removed=40 alive=20）。
- 实测 emulator `log_r74_5a.txt`：live release `done t=37.485 emitted=60 removed=40 alive=20 hidden=3 endT=33`；frozen t=30 `frame t=30 draws=20 byChild={ring_2...} aliveParticles=40`；frozen t=31 `frame t=31 draws=0 byChild={} aliveParticles=40 activeEmitters=` + state end log；touch：`touch done emitted=20 removed=20 alive=0 hidden=1 endT=41`（L3；无视觉差）。视觉：t31 L4 环 ~2.8%，t32 0。
- 注意 R28 §5.1 期望 removed=40/alive=20 与“gate 冻结”字面不同：本实现按 Lead 口径（L4 刚结束者 prune-by-life → t33 removed=20；L5 早结束冻结 alive=20）→ 仍 removed=40/alive=20 ✓。

## ⑤b 3 条 P3 注释
- FlatEval.flickOn：7 条 flick diff out=30 常量（loop 0..1、t0=30/t1=None；PC 每帧重放）→ 跳相位安全；若数据变非恒定必须取消门控。
- FxRuntime.partCache（eval/drag）：本帧局部、列表只读、Draw 不持有 Part/mesh、异常不落库。
- StageRenderer.drawFxDrawsCanvas：仅 UI 线程（SkinshipDragFxView.onDraw/overlay；GL 走 drawFxDrawsGl 不调用）。

## ⑤c B2 存档（PC 0001 往返，emulator）
- history：入史时机改为“离开场景”（loadScene 里 pushSceneHistory：当前 curHistEntry 在切场景/链式场景时 push；去重 guard last.sceneKey==离开 key → 只更新 last.selIdx 不增 count；上限 50）；进入场景快照（pre 之后）=game/str + 本局 costume 位；load 后 current 不入史（adoptSceneHistory 清 curHistEntry）；旧 5457 进场景即 add 删除。
- selidx：curSelIdx 重置 -1（场景开始），pickChoice 时 = 所选行号 idx（PC next.selidx；实测 0/1）；入史写入。
- start：playStartKey 新游戏空→loadScene 首场景置；读档=save.start（GameSave.lastStart；空→loadScene 首场景）；makeGamedata 传 startKey；不再写当前场景。
- playTime：gamePlayBaseSec/playSessionT0；新游戏 0；读档=slot playTime；playSeconds()=base+本次；game & sysflag 同值；不再用 0000 sysflag 作基（playBaseSec 仅日志）。
- costume 分轨（最小）：GameSave.flagsOf costume_00=game 位 only（不再 OR Flow.sys）；liveCostumeBits=Flow.game costume_00；apply 读档 costume_00 → Flow.game（不再写 Flow.sys）；sysflag costume_00 仍只由 mergeSysFlag/系统读装配。
- 实测（`log_r74_b2.txt`/`log_r74_b2_new.txt`，emulator）：push PC 0001+0000 → loadslot 1 → saveafter 1：historyCount 23、history[0..22] 全同（scene/selidx/flags，costume_00 全 9）、start=pm00_01.txt*start、playTime=6641=6637+4s、slot flags.costume_00=9（非 0x7fff）、cur/arg/fileNo/timeOrigin/storage/target/point 同、slots 1–5 与 PC 字节相同、slot0 非允许字段仅 date/playTime；systemdata 差异仅 path/config.voiceVolume(SP)/sysflag.playTime=6641(同槽)/lastSave/rdscene 合并（记录）。新游戏首场景存：historyCount=0、start=pm01_01.txt*start、playTime=7、costume_00=9。
- 允许差异照 R28 §5.3/§7：costume sysflag 观感（未结局不跨周目）、thumbnail、date、config SP、rdscene 合并、historyLines/hasSelect/outline remove 未实现等。

## 未闭合/已知差距
- ② 全屏停 218–221ms（switch 196–201 为主；180–200 需 GL 同帧触发 switch，未做）。
- ① 背景/UI DOWN 在 reacting 时 PC 也 endReaction：未改（Lead 定记录）。
- ③ GL 回退路径无点阵增强；点阵强度可再按 PC 实拍精调（B）。
- ④ 换新姿势时旧 main 续播 vs flat 丢弃（记录）；--ei flattier/pose 调试路径不套同 label no-op。
- ⑤c history 行号簿记/hasSelect/outline remove 规则未实现；costume 分轨后“未结局换装不跨周目”与旧行为不同（PC 对齐；文档说明）。
- 平板 60fps/长稳未重测（EX666 已测；本轮只功能/accept）。


## R29 复核后修订（④ 方案 B 回退；新 commit；debug lite 4D8B64427CDEF2849C023EBD439322A0 / 442,082,119）
- R29 ④ 问题：keepPoseMain（同姿势且 main 仍在播 → 不重播）时 stopTagsReset 仍清 ordinaryTargets、RESET 仍把 23 变量压 0（与 pose 重叠 19）；旧 main 过末关键帧后不再下发 → head_UD/face_eye_open/face_eyebrow/face_mouth/body 停 0 中性 ≥0.68s（tablet2 实证 t+14..t+40 全 0）→ 明显回归。
- 按 Lead 指示采用**方案 B（最稳）**：撤销 keepPoseMain/no-op，恢复 EX666 行为：
  - FlatEval.stopTagsReset() 无参：总是清 ordinaryTargets、重置 main（elapsed=0/cursors=-1/targets=null）并 seekOrdinary(main,0) 重播；
  - FlatEval.switchStandbyPose：总是 build/seek0 重播（不再同 label no-op；返回 Int 恒 1/0；保留 currentMainLabel/mainPlaying/mainElapsed 供诊断/未来对齐）；
  - FER.endFlatReaction：恢复 EX666 顺序 stopTagsReset() → getStandbyTimeline(true) → applyStandbyPose；tags reset 日志 + mainElapsedBeforeReset=f2(elPrev)（RESET 前旧 main elapsed；诊断）；pose 行保留 same-as-old-pose/replay=1/mainElapsed 诊断（不再有 KEPT/mainNoop/keepPoseMain 语义日志）。
  - 代价：endReaction 抽到同姿势时从 0 重播（±1–2° 回摆，EX666 行为）；PC _playTimeline 同 label no-op / 旧 main 续播的精确对齐列**已知差距**（需 PC 多 main 逐帧语义录屏/NUT 证实）。
- 验证（tablet 4D8B64…，log_r75_tablet_item4.txt）：10 次 endReaction，2 次 same-as-old-pose=1；同姿势样本 reset：pre head_UD=5.77/eye_open=-0.71/mouth=10 → t+1 6.55/-0.64/0 → t+4 7.74 → t+8 8.90 → t+14 10.32 → t+20 11.54 → t+26 12.65 → t+32 13.67 → t+40 **20.56**/eye 5.00/eyebrow 40/mouth 30/cheek 1（沿 C03 pose 目标，**无全 0 中性**）；t+50/t+64=head_UD 18.41/eye 5.00/eyebrow 40/mouth 30（pose 保持）✓。emulator（log_r75_emu_item4.txt）：8 次 endReaction 3 次 same-as-old=1；reset t+1/t+8 非 0 且沿 pose 目标（head_UD 17.79→20.55 / 16.69→19.06 / 22.86→24.04）✓。诊断：mainElapsedBeforeReset=48/47（旧 main elapsed 正常）；mainElapsed=0.00->…（RESET 后从 0 重播）。
- 回归（tablet 4D8B64…）：accept flat 7/7 PASS（r75_tablet_accept.log）；-Suits 15/15 PASS（r75_tablet_suits.log）；crash 空、app.log FATAL/ANR 0；emulator 装同包 MD5 一致、room+fuki 正常。
- 未做：R29 建议的 --ei flatsuitfail 1 回退路径注入（可选，未加；fallback 逻辑未改）。① ② ③ ⑤a ⑤b ⑤c 与 31cac7a 相同（未动）。

## R29 复核通过（附节）
- 5a8e69d 复核通过：④ 回退正确/FER 同步/样本与回归通过；EX667（31cac7a+5a8e69d）可合并 main（附已知差距）。r75 crash raw 归档 r75_crash.log（tablet+emulator crash 空、app.log FATAL/ANR 0）。
- 备注：endReaction 的 apply 行 mainElapsed=0.00->0.00 属读取时机（stopTagsReset 已先 seek0）；旧 main elapsed 以 tags reset 的 mainElapsedBeforeReset 为准（48/47 等）。
- 可选未做：--ei flatsuitfail 1 回退注入；③ fukidots B（等用户 PC 截图调 gain22/cap64）；⑤c 换装面板/gallery 读 game/sys 来源核对（reviewer 1 项确认：换装面板本局应可选、gallery 用 sys；我的改动未触碰面板/gallery 读取逻辑，仅 flagsOf/liveCostumeBits/apply/history 写侧；面板读 game 位在 PC 档载入后=存档 game 位；如需改读 game 再另开）。
