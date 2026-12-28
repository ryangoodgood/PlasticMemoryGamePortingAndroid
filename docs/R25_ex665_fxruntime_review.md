# R25 复核：EX665 第 3 批（temp/pc-align-3，d869526）—— FxRuntime 官方粒子/特效运行时（按 R24 §8 / eluna 口径逐项核）

- 复核者：flat-reviewer（只读）；时间 2026-12-29 04:40–05:15；对象：commit d869526（接 53a009d；temp/pc-align-3；debug lite 775E5540/440,153,095；4 文件 +851−10：FxRuntime.kt(681 新)+StageRenderer(145)+MainActivity(20)+MotionDoc(15)；r67 脚本 a–h、log_r67_release/touch/ab/accept、crash 全 0；r67_* 截图 24 张已归档）。
- 结论：FxRuntime 实现与 eluna emote.rs:6126-6767 / R24 §8 / R21 §1-§3 逐项一致；日志计数可完全对账（见 §2）；生命周期/内存/线程无泄漏；r67 截图与日志自洽；无 P1 阻塞项。剩余为可接受近似/未闭合（见 §4）；口型未做（本批未动 FER/FlatEval，R21 §9.4/§9.5 结论不变，待下一批）。
- **合并建议：可装；EX665 第 3 批可合并（P2/近似记录即可）**——若时间允许，建议合并前顺手做 P2-①（release/kick/出区清旧拖尾粒子，1–2 行）与 P2-②（fuki/close 与 FX 的 z 序），不做也不阻塞，列入已知差距。

## 1. 按 R24 §8 清单逐项核（FxRuntime.kt 行号）
| R24 §8 项 | 实现 | 判定 |
|---|---|---|
| 出生圆盘 particle=1 16×zoom（touch16 / swipe·release22.4）；particle=2 ±16；spread 0 A/B | 500-509：mode1 (cosθ,sinθ)*sqrt(rand)*16、mode2 rand*32−16；offX/offY=lx*zoom；spreadForce==0 → 0（--ei fxspread 0）；position=ex+off（ex/ey=发射器点：触点/手指） | ✓（fxspread 默认 disk16×zoom；r67 ab C 日志 spread=zero(A/B)） |
| flyDir1 径向 / 0 发射器角 / 2 反向+反解 | 512-526：1→atan2(offY,offX)（offset 0 时随机角）；2→+180 且 speed=offLen/(childLife/60)/60、跳过 ApplyZoom；0→0°（emitter transform 旋转=0；本数据 flyDir0 仅 L1 flash 且 v=0 → 无影响；若未来 flyDir0+v>0 需用 emitter 角度：记录） | ✓（数据范围）；0 简化记录 |
| 旋转 rand(amin,amax) | 535：rot=amin+rand*(amax-amin)；inheritAngle 未实现（数据全 0；记录）；D.angle=pt.angle+q.angle；出生定一次（位置解析式无旋转变化） | ✓（数据范围） |
| speed raw v（不乘 zoom）；fxvel | 510 speed0=rand(vmin,vmax)；520 ×velScale(默认 1.0)；不乘 zoom ✓（eluna 口径） | ✓；--ei fxvel 可调 A/B |
| ApplyZoom L3×s / L4 固定 / L5÷s | 530-533：flyDir!=2 时 1→vx,vy*=s；2→/=s；L4 applyZoom0 → 3.0 固定；L5 applyZoom2 → 0.75/s | ✓ |
| child 尺寸×s（不乘 zoom）；fxchild | 589-591：d.cx=px+(q.cx−480)*childScale*pt.s；d.sx=q.sx*pt.s*childScale；childScale 默认 1.0（--ei fxchild） | ✓（默认 eluna：不乘 zoom）；×1.4 待核 |
| 寿命=child lastTime（star21/ring23/flash26） | 496 childLife=stateLastTime（缺省48）；540 pt.life；576 age>=life 移除；child 帧按 age 走 MotionDoc.parts | ✓（数据；child 缺省 48 仅兜底） |
| child 渲染：icon/bm/opa/zx/zy/occ/zcc | 583-598：doc.parts(childObj,childState,age)（occ/zcc 曲线由 parts 处理）→ icon/tex/sx/sy/opa/bm/angle；d.opa=q.opa*pt.opa；d.angle=pt.angle+q.angle；bm=normBm(q.bm) | ✓；child 层 content-end 自动生效（见 §2 t20/t30 对账） |
| inheritOpacity 仅 !=0 → star 0.188、其余 1.0 | 537：opaMul=if (p.pInheritOpacity!=0) p.opa else 1f；MotionDoc Part.opa=emitter content opa/255；L3=48/255=0.188；L0/L4/L5 inherit=0→1.0；L1 inherit=1 但 opa 缺省 255→1.0 | ✓（r67 日志 particleOpa=0.188/1） |
| trigger=1 边沿 N=floor(fmin+rand(fmax−fmin))（20；L4 t10/L5 t0/L3 t0/touch t0） | 378-398：cyc/firedCycle（loop 重武装支持）；n=(fmin+rand*(fmax−fmin)).toInt()；birth=pTriggerAt（或 cyc*period）；burst 日志 | ✓（r67 burst 日志 L4 atT=10 birth=10） |
| trigger=0 首颗 1.5f、每颗独立 | 399-413：period=60/avg(fmin,fmax)（40/40=1.5）；nextBirth=t+period；while t>=nextBirth → birth=nextBirth、nextBirth+=period；每颗间隔为固定 period，非 eluna 的独立 rand(60/fmax,60/fmin)——本数据 fmin=fmax 无差；建议未来加随机（记录，P3） | ✓（数据范围）；独立随机 P3 |
| maxNum 淘汰最老（60/50/20）；0=清空 | 543-560（maxN<=0→clear；超 max → 移除最老、evicted 计数）；r67 日志 evicted=0 正常 | ✓ |
| deleteOutside 屏+has_entered 5% 可配 | 579-582/620-622/603-618：inScreen=舞台 960×544 四边各扩 delMargin（默认 0.05，--ei fxdel）+ entered 闩锁；L0/L1/L4/L5=1、L3=0；用粒子点 vs eluna 用 child 包围盒 overlap（strict）→ 近似（记录/保留可配） | ✓ 近似（记录） |
| content 空/type0 → 该 emitter 不画不回收（release L3 t30/L4 t31/L5 t21；fxlife 1 A/B） | 284-327：activeKeys=当前帧 parts 的 emitter；gate=!lifeMode；appendParticleDraws(..., if(gate) activeKeys else null)：activeKeys 非空时 if (pt.emitterKey !in activeKeys) continue（不 age/不删/不画 ✓ 保留 runtime）；content ended 日志；fxlife=1 gate 关 → 按寿命跑完（A/B） | ✓（r67 ab A/B 对账见 §2） |
| bm 16/17/19(DST_COLOR,ONE_MINUS_SRC_ALPHA)/20；color=-1 当白 | FxRuntime 662 normBm：低 4 位 1→17、3→19、4→20、其它→16；StageRenderer 17371+ drawFxDrawsCanvas：17→xferAdd、19→xferMul、20→xferAdd（Canvas 无 screen，注释）；GL drawFxDrawsGl/setBlend(forceMul19)：17→SRC_ALPHA,ONE；19→DST_COLOR,ONE_MINUS_SRC_ALPHA；color 不参与（-1=白） | ✓ bm 表；color 缺省/Canvas 混合=近似（见 §4） |
| 层序/创建序 | 328 out.sortBy{order}；order=parts idx（MotionDoc priority：EX12-B 已验首元素=最前，parts 返回 back→front）；371-376 emitter idx 取历史最大（L5 4→5、L4=4 同步已有粒子）；同 emitter 内同 order 稳定排序（插入=创建序=serial 升序=老先） | ✓（r67 日志：release t0 order 序列 sprites→star→ring；t10 activeEmitters L3@3, rainbow@5, rainbow@4） |
| 双路 overlay + GL；GL 限制；钉帧；fx2 0 A/B | SR：fxDraws→overlay(14083) 或 GL(14841 drawFxDrawsGl)；drag 独立 drawSkinshipDragFxSurface(9894：official→dragDraws→canvas；旧路保留)；钉帧：frzTouch/frzRelease/frzDrag + release/touch 预热 0.5f 步进（269-277）+ 冻结日志；fx2=0→旧路径（startSkinshipTouchFx/SwipeFx/dragFxTick 原样）+ resetAll | ✓（r67g/h：fx2/fxlife/fxspread/GL 截图；钉帧 release t0/10/15/20/30、touch t0..40、drag_frz15） |
| 事件/zoom | touch_effect zoom1.0；release/swipe zoom1.4（offset 22.4）；MainActivity：DOWN→startTouch；release（同区 swipe/kick）→startRelease(up/当前点)；拖尾改 modeFix 后启动（1241-1254 删除无条件、+modeFix&&同区&&petting&&!reacting）；stopDragFx→dragStop（停发射保留粒子）；resetAll（exit/clear snapshot/setFx2 false） | ✓（r67 touch/release/drag 日志；drag 稳态 ring≈15-16/flash≈17-18 ≈ 23/1.5、26/1.5 ✓） |

## 2. 日志计数对账（我逐条核，全部自洽）
- release t0：3 sprite（L0/L1/L2 opa160）+ star 20×1 + 环 20（L5）×2 层 = 3+20+40 = **63** ✓（alive 40 = 20 star + 20 ring；activeEmitters L3@3 + rainbow@4(实为 L5)）。
- t10：3 sprite + 20 star + 40 ring（L4 20 + L5 20）×2 层 = 3+20+80 = **103** ✓（alive 60；L4 burst atT=10 birth=10）。
- t15：2 sprite（L0 已 t11 结束）+ 20 + 80 = **102** ✓。
- t20：sprites 全结束（L1/L2 t16）；star 20×1；L5 20 颗 age20 → child ring_2..k 的 L1 内容 t19 结束 → 每粒子 1 层 = 20；L4 20 颗 age10 → 2 层 = 40 → 20+20+40 = **80** ✓（byChild ring 合计 60 ✓ alive 60）。
- t30：仅 L4 20 颗 age20 → 1 层 = **20** ✓（L5 content ended t21、L3 t30、L4 t31；对象 31f 后静默）✓。
- t21 A/B：默认 40（L4 age11 → 2 层 ×20；L5 content ended t21 隐藏；star age21=life 移除）✓；fxlife=1 60（+L5 age21 → 1 层 ×20）✓。
- touch：t0/t10/t20 **23**（3 rings 0060 + 20 star）；t30 **2**（L0 内容 t21 结束，L1/L2 在；star 21f 结束）；t40 **1**（L2 到 t41）✓。
- 结论：draws 计数同时验证了：emitter content-end 门控（L5 t21/L3 t30/L4 t31）、child 层 content-end（ring L1 t19）、child 寿命（star21/ring23/flash26）、maxNum、trigger 边沿（L4 t10）、层序（L5 4→5）——与 eluna 口径一致。

## 3. 生命周期 / 内存 / 线程 / 性能
- 生命周期：OneShot 完成（t>maxNeed+1.5 且 (particles 空 || gate)）→ frame() 置 null（155/160）；maxNeed=max(endT, pTriggerAt+childLife)（306-312）；exit/clear snapshot/setFx2(false) → resetAll（touch/release/drag=null）；resetDrag 在 resetSkinshipDragFx；drag 粒子按寿命/出屏/emit 停后自然清空；content-ended emitter 粒子保留在 OneShot 内随 OneShot 一起释放 → 无泄漏。
- 内存：每 spawn 一个 Particle；burst 20×3、drag 稳态 ~33；Draw 对象 103/帧（release 高峰 ~0.6s）+ 每粒子每帧 doc.parts(child) 分配（60 次/帧）+ parts 内部 Part 分配 → 短时 GC 压力中等；可接受；若平板掉帧可缓存 child parts/复用 Draw（P3 优化，未做）。
- 线程：FxRuntime 全部入口 synchronized(lock)；frame() GL 线程、dragEmit/dragStop/tick 来自 UI/触控、dragDraws overlay UI、resetAll 等；lock 内调用 doc.parts（其内部 sampleLock 同样串行）→ 无反向持锁点（overlay 只用 doc.icon/motionPageBitmap）→ 无死锁；锁内做采样略增 UI 抖动（低风险）。
- 性能：未量测——r67 日志无 frame/GC 采样；release 103 draws（Canvas drawBitmap×103/帧 + 60 parts）与 drag 稳态 ~35 draws 在 emulator 正常（截图/日志无卡顿报告），但平板 60fps 未验（列未闭合）；建议平板装后看 frame p95/GC；必要时 --ei fx2 0 对比/降级或用缓存。
- 日志量：fxreport 只在 start/burst/emitter cfg/content ended/帧（钉帧/冻结或 fxdbg）/done 打；正常游玩每 burst 2-4 行 + cfg（每 emitter 每实例 1 次）；每次 tap 会新 OneShot → cfg 日志每 tap 3 行（release 3 emitter + touch 1）→ 长期日志略多；可接受（P3：cfg 只打首次或 fxdbg 1）。

## 4. 需修 / 可接受近似 / 未闭合
- **P1 需修：无。**
- **P2（建议顺手做，1-2 行，可不阻塞）**：
  1) release/kick/出区后旧拖尾粒子：flat 的 drag 粒子独立于 release/touch（dragDraws 独立追加），stopDragFx 只停发射、已有粒子继续按寿命画（≤26f）；eluna/PC：motSwEff 切到 swipe_release_effect（或 visible=false）后旧 emitter content 失效 → 旧拖尾粒子立即不画。建议 startRelease 时清 drag（或 dragStop(clear=true) 用于 release/kick/areaOut；保留 A/B）；视觉差异=松手后拖尾环比 PC 多留 ~0.3-0.4s。
  2) z 序微差：PC fuki(4) < motEff(6)=面板(6) < motSwEff(8) < close(12) < curtain；flat overlay 顺序=面板→close/name→fxDraws(14083)→fuki→curtain → fuki 盖 FX、close 被 FX 盖（PC 反）；重叠罕见，建议把 fxDraws 插在 close 之后/curtain 之前、fuki 之后（或记录）。
- **可接受近似（记录，不阻塞）**：
  - overlay Canvas 混合：17→ADD 仅叠加到 overlay 已画/透明像素（不能点亮角色/场景）；19→MULTIPLY 仅与本层已画内容相乘（对场景无效）；GL 路真混合但 FX 画在 flat 角色之下（uioverlay=0 仅 A/B/核图用，r67_gl_release_t10 已证）。→ 默认 overlay 下星星/环的加法发光与 flash 的乘算压暗弱于 PC（star 0.188 很淡；环 bm17 只有 release L1/L2 从 t0 带 bm17 且多数为 alpha 过渡）→ 观感可接受；彻底解需同 surface 加法/乘法或后合成（长期）。
  - deleteOutside：粒子点+5% 扩边（vs eluna child 包围盒 overlap+strict rect；--ei fxdel 可配；出生屏外保留+has_entered 闩锁 ✓ 一致）。
  - trigger=0 间隔固定 avg（本数据 fmin=fmax 无差）；flyDir0 用 0°（本数据 v=0 无差）；inheritAngle/inheritVelocity/tri_volume 未实现（本数据全 0）；rapid re-tap/re-release 覆盖旧 OneShot（eluna runtime 保留语义未定，记录）。
  - color=-1 当白（数据只 -1 ✓）。
- **未闭合（待核/待做）**：
  1) color 缺省（无 color + bm17）：emote.rs 片段提示高半字节≠0 时默认 0.5 灰 → 若成立，touch L1/L2、release L0-L2 的 bm17 层（无 color）亮度应为白的一半（flat 现按白 → 偏亮 ~2×）；待 writer2/PC 录屏或 emote.rs 逐行确认（R24 已列）；影响：环亮度。
  2) child 尺寸/速度是否 ×1.4：默认按 eluna 不乘（speed raw、child 只用 particle zoom）；--ei fxchild/--ei fxvel 可对拍；需 PC 录屏 swipe 环 vs touch 环大小/速度确认（若 PC 明显 1.4× 则默认改 140/140）。
  3) PC 录屏逐帧对拍（release 环数/亮度/位置；drag 六色；touch 环 0060 与星淡度 0.188）——本批只有 emulator 截图；建议与 _pc_particle.md 录屏观感比对。
  4) 平板 60fps/GC 性能（release 峰 103 draws + parts/粒子每帧；未量测）。
  5) 口型 4 点（R21 §9.4/§9.5；本批未动 FER/FlatEval；面型-口型联动/静态门禁/采样待下一批）。
  6) legacy/fallback（WebView 回退）路径仍用旧近似 FX（FxRuntime 仅 flatroom）；--ei fx2 0 旧路保留（A/B）→ 记录。
  7) r67 截图目视（我已看 r67_release_t10：脸部/胸口密集彩环+气泡 嗯嗯？；r67_touch_t0：额头 3 环+淡星）与日志一致；release 其余帧/GL 图未逐张目视（仅 t10/t0）→ 可选补看。

## 5. 结论 / 合并
- EX665 第 3 批（d869526）通过；可装/可合并（无 P1）：FxRuntime 口径=eluna（R24）逐项核对一致；日志/截图自洽；生命周期/内存/线程 OK；accept 7/7 归档（log_r67_accept.txt）、crash 0。
- 建议：合并 EX665 时 P2-①（清旧拖尾）与 P2-②（z 序）可顺手做/或列已知差距；color 缺省/child×1.4/PC 录屏对拍/平板性能列未闭合（不阻塞）；口型为 EX665 最后一批（R21 §9.4/§9.5），完成后整批 EX665 可合并；或 1–3 批先合、口型再合。
- 证据：r67_* 截图 24 张；log_r67_release/touch/ab/accept；r67a–h 脚本；crash 0；debug lite 775E5540；git d869526（temp/pc-align-3，main d7600fd）。
