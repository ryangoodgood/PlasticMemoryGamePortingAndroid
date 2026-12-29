# R26 复核：EX665 第 4 批（temp/pc-align-3，60233e3）—— 口型 4 点 + R25 P2；EX665（1–4 批）合并结论

- 复核者：flat-reviewer（只读）；时间 2026-12-29 05:30–05:55；对象：commit 60233e3（接 d869526；temp/pc-align-3；debug lite A4BFB4A1/440,156,773；5 文件 +192−19：StageRenderer/FlatEmoteRenderer/FlatEval/MainActivity/FxRuntime；r67i/j/k 脚本、log_r67_lip/lip_mesh/final/accept2、crash r67_lip/lip_mesh/final=0；截图 r67_lip_A..E、r67_mesh_talk0/100/300/400/500）。
- 结论：① PC SkinVoice 采样语义与 PC 14065-14103 逐条件一致（首帧立即 mlist[0]、帧计数、end || itvl>5 || |Δ|>1.0、end→0、prev 仅发送时更新、itvl 仅发送时清零、idx≥max−1→end）；② ev==null 已不丢（live pending 单槽最新 + 首 tick flush；flatlive=0 记 stored）；③ 口パク/口_種類 type3 + face_mouth 确认 flat 既有实现已支持（本轮仅加诊断日志，未改渲染）；数据口径更正已验证：悲しみ=0→口_基礎、口_哀=20（@m20 上目不安=20、@o1 motion_01=20）；④ mesh 5 档 + 真实台词日志与模型数据/插值逐项吻合（t=face_talk×12；frame/icon/mt/dev 全对）；R25 P2① 闭合（stopSkinshipDragFx→resetDrag；r67k release 只 103 draws 无残留）、P2② 部分闭合（fuki 不再盖 FX；close 仍在 FX 下=记录）。
- EX665（1–4 批，e778527+ce89a82+d869526+60233e3）可合并 main（附已知差距/未闭合清单）；无 P1。合并前可选 P3：口型 emit 调用频率/首 17f show 期（见 §4 观察）；其余均记录级。accept 7/7（log_r67_accept2.txt）、crash 全 0。

## 1. ① 采样：PC 14065-14103 对照（StageRenderer emitFukiTalk 12328-12367）
| PC（override.nut 14065-14103） | flat（12328-12367） | 判定 |
|---|---|---|
| _mouth=mlist; _idx=0; _max=vfrm; _end=false; _itvl=0 | fukiMouthVals=arr; fukiMouthLast=0; maxIdx=arr.size−1; itvl=0; ended=false | ✓（pmal_005 mlist=251 → end idx=250；pmal_001 end 271→mlist=272；与 vfrm 对应） |
| 首：setVariable(face_talk, _mouth[0]); _prev=_mouth[0]（立即） | 首：prev=arr[0]; sink(arr[0])；日志 talk first idx=0；len<=1 特判 end 0 | ✓（时刻见 §4 观察①） |
| loop: suspend; _itvl+=passedFrame; _idx+=passedFrame | while (!ended && last<frameNow){ last++; itvl++ }，frameNow=age/16.7 | ✓ 60fps 等价（jank 差异见 §4 观察③） |
| if _idx>=_max−1 { _idx=_max−1; _end=true } | end = last>=maxIdx；idx=min(last,maxIdx) | ✓ |
| _val=_mouth[_idx]; _diff=_val−_prev | v=arr[idx]; d=\|v−prev\| | ✓ |
| if (_end \|\| _itvl>5 \|\| \|_diff\|>1.0) { setVariable(end?0:_val); _itvl=0; _prev=_val } | if (end \|\| itvl>5 \|\| d>1.0) { sent = end?0:v; sink(sent); prev=v; itvl=0; if end ended=true } | ✓（end 时 prev 仍更新为 arr[maxIdx] ✓ 与 PC _val 一致） |
- 日志核对：pmal_005 first idx0 frame18 v0.28 → 首调用 frameNow=18 时 while 重放 idx1..18：send idx1(d2.29>1)、idx2(d1.03>1)、idx8(itvl6>5)、idx11(itvl3,d1.20)、idx16(itvl5,d1.09) ✓ 条件全对；末尾 idx=250 frame=255 v=0.76 sent=0.00 itvl=5 d=0.01 → end→0 ✓；pmal_001 end idx=271；pmcl_003 248；pmcl_004 236；pme_008 104 ✓（idx=max−1；end 必发 0 且 mouth close 日志 ✓）。
- stopFukiTalk(why)（12319-12327）：无论 wasActive 都 sink(0) + 清 mlist/状态；调用点：hide start（voice stop/endReaction）、hide done、room reset/enter、exit room（MA 9312）、换装 flat（MA 9060）/legacy（MA 3965）✓；退出实测：pmal_005 句中 back → talk zero (exit room; idx=60) + talk v=0.00 (mouth close) ✓；showSkinshipFuki/setFukiMouthCsv 复位采样器（fukiMouthStarted=false 等；mlist 新句）✓。
- 结论：① 采样条件/首帧/end→0/exit/switch 复位 = PC 对齐 ✓（时刻/jank 细节见 §4 观察①②③，记录级）。

## 2. ② ev==null / flatlive=0 / pending（FER setTalk/flushPendingTalk）
- live & eval==null：pendingTalk（单槽，最新值覆盖；日志 talk pending，前 4 条）+ 首 tick（draw 内 drainFlatOps 后 flushPendingTalk）apply 最新值（日志 pending applied on first tick）；eval 就绪后 setTalk 直接 applyTalk。首句不丢 ✓；eval 未就绪期间本就无渲染，首 tick 用最新 pending + frameNow 重放 idx → 与 PC 对齐（证据：log_r67_lip_mesh 4 条 pending；log_r67_final B first idx=0 v=2.61 mlist=105 frame=22 → end idx=104 frame=104 ✓）。
  - 注：commit 描述“pendingTalk 队列”实为单槽最新值（不逐值回放）；行为合理（未就绪期无画面，回放旧值反而错），建议文档改称“单槽最新 pending”。记录。
- flatlive=0 静态：eval 不保留/不重算 → setTalk 记 talk stored（前 4 条；文档已记“口型仅 live”）；证据：log_r67_final C 4 条 stored；log_r67_lip_mesh mesh 只来自 flattalk 覆盖（tick 0/60 各一行 → 静态单帧求值）✓ 与设计一致。
- 调试：--ei flattalk X（X/100 → face_talk 覆盖）、--ei flatmouth N；FER setTalkOverride 同时写 talkOv/mouthOv 与 ev 的 override；FlatEval refreshEv 注入（802-815）✓；不影响默认路径（NaN/-1）✓。

## 3. ③ face_mouth×口パク + 数据口径 + ④ mesh
- 数据核对（我抽模型 model.bin）：口パク 树 = layer 1 → face_mouth(param=1) → 口_種類(type=3, parameterize=1)；即参数 1=face_mouth 选择 8 口型 state ✓；FlatEval 既有 type3/parameterize 处理（本轮仅在 1787+ 加日志，未改渲染）→ flat 既有实现已支持变量绑定层+type3 子层 ✓（R21 §9.4 的“需核”项闭合为“已实现”）。
- face_mouth 值（model 实测）：表情_びっくり=10、微笑み=30、笑顔=30、真剣=10、悲しみ=0、通常=0、上目不安=20、照れ困り=44、困惑=44、照れ=44、ショック=40、興奮=42、感嘆=0；motion_01（@o1）=20 ✓。
- 设备日志（log_r67_lip）：@m27 びっくり(10)→口_怒；@m38 感嘆(0)→口_基礎；@m1 微笑み(30)→口_笑（同句 @m27→@m38→@m1 三切 ✓）；@m2 笑顔→口_笑；@m3 真剣(10)→口_怒；@m13 照れ困り(44)→口_特殊3；@m9 困惑(44)→口_特殊3；@m20 上目不安(20)→口_哀；@m4 悲しみ(0)→口_基礎；@o1 motion_01(20)→口_哀 ✓。
  → 数据口径更正确认：悲しみ→face_mouth 0→口_基礎（不是口_哀）；口_哀=face_mouth 20（上目不安 @m20；motion_01 @o1 也设 20）。我 R21 §9.4 的验收映射（“悲しみ→口_哀”）有误，已在 R21 §11 更正（验收表：笑顔/微笑み→口_笑；真剣/びっくり→口_怒；通常/悲しみ/感嘆→口_基礎；上目不安→口_哀；照れ/困惑/照れ困り→口_特殊3；ショック→口_特殊1；興奮→口_特殊2；@o1→口_哀）。
- ④ mesh（数据+日志逐项）：
  - 口_笑 state（face_parts.motion）layer 笑：frames t0 icon0016 mesh、t12 icon0017 mesh、t36 icon0017、t60 icon0017；t61 type0。口_基礎 t0 0003 / t12..60 0011；口_哀 0014→0015；口_怒 0012→0013；口_特殊3 0007→0008 ✓。
  - --ei flatmouth 30 --ei flattalk X：0→t0 frame0 icon0016 dev0.00（闭）；100→t12 frame1->2@0.00 icon0017 dev0.24；300→t36 frame2->3@0.00 dev0.08；400→t48 frame2->3@0.50 dev0.04（(48−36)/(60−36)=0.50 ✓）；500→t60 frame3 icon0017 dev0.00（开/identity ✓）；「t=face_talk×12」由日志 t 与 face_talk 逐项验证 ✓。
  - 真实台词：口_笑 t=18.36（face_talk=1.53）frame1->2@0.26（(18.36−12)/24=0.265 ✓）；t=25.32（2.11）@0.55（13.32/24=0.555 ✓）；t=22.44（1.87）@0.43（10.44/24=0.435 ✓）；t=13.56（1.13）@0.07（1.56/24=0.065 ✓）；口_基礎 t=9.12 frame0 icon0003 dev0.00；t=41.40 frame2->3@0.23（(41.4−36)/24=0.225 ✓）icon0011 dev0.07；t=53.04 @0.71（17.04/24=0.71 ✓）；口_怒 t=26.16（2.18）frame1->2@0.59（14.16/24=0.59 ✓）icon0013 dev0.12 ✓。
  - 结论：口型 mesh 从 face_talk→t=face_talk×12→口_* state 帧/插值/icon/ownChain 全链数据一致（数值可复算）；未与官方录屏逐帧对拍（未闭合记录）；pose 切换基准=口型只随 face_talk 时钟（采样器不复位）——与 PC（face_talk 变量一直生效、口型只看变量）一致，记录。

## 4. 观察（记录级 / 可选 P3；不阻塞合并）
1) emitFukiTalk 调用稀疏：日志显示 send 的“frame=调用时 frameNow”不均匀：idx22@frame24 → idx28@frame47（23 帧空档）→ idx52@52 → idx58@59 → idx64@66…。因 while 按 frameNow 逐帧重放，idx/值/条件与 PC 等价；但下发时刻可滞后（idx28 应 frame28→frame47 才发）。根因疑为 emitFukiTalk 只在 fuki 绘制时调用（overlay/GL 重绘节流或 fuki 阶段），若空档期画面本来未刷新则无感，否则口型会成块跳。建议：确认 emit 驱动频率（fuki/overlay 是否每帧重绘；或把 emitFukiTalk 挂到 live 每帧/独立计时），并记录；非阻塞。
2) 首 17f（show 期）不驱动口型：emit 在 st=="show" 时 return（13653/13746），首 send 在 frame18/22；PC 在 voice 帧 0 即 set face_talk=mlist[0]（show 17f 内口型已动）。flat 首调用时 frameNow=18 已重放到 idx16（≈PC frame16，滞后约 2f 的发送点）→ show 期（约 0.3s）口型不动/后跳；可接受（气泡展开期），如要严格：show 期间也 emit（位置/字数未显但 face_talk 可先走）。
3) jank 帧差异：PC 的 _idx/_itvl 按 passedFrame 整步跳；flat 逐 1 帧模拟循环 → 60fps 等价；掉帧时 flat 可能多发送一次/更平滑；记录。
4) pending 为单槽最新（非队列）——commit 文案建议改；行为合理（未就绪期无画面）。
5) z 序：P2② 已把 FX 移到 fuki 之后 → fuki 不再盖 FX ✓；close 仍在 FX 下（PC close(12) > swEff(8)）→ 记录（R25 P2② 余项）。
6) 口型初始/结束：stopFukiTalk 同时清 mlist；hide done 再发 0（幂等）；新句 reset 后首帧立即 mlist[0] ✓；退出/换装/重置均 0 ✓（实测 exit idx=60、切换日志）。

## 5. R25 P2 闭合核对
- P2①（release/kick/出区清旧拖尾）：StageRenderer 9736 stopSkinshipDragFx 加 fxRt.resetDrag()（release/kick/areaOut/UP 共用）；r67_final A：drag start→release start→release frame t=10 draws=103（无 drag 残留帧、无 drag 日志后续）✓；fx2=0 旧近似仍按寿命跑完（未改）✓ → 闭合。
- P2②（fuki/close 与 FX z 序）：overlay 顺序改为 气泡→FX（drawFukiCanvas 在 drawFxDrawsCanvas 前）；close 仍在 FX 下 → 部分闭合（fuki 项 ✓；close 项记录；PC close 12 应最上）；不影响功能/观感（重叠罕见）。

## 6. 回归 / 证据
- accept flat 7/7 PASS（log_r67_accept2.txt 归档）；crash r67_lip/lip_mesh/final=0；日志：log_r67_lip（@m 三切/多句 end→0/exit）、log_r67_lip_mesh（五档 mesh/覆盖/静态/pending）、log_r67_final（P2①/静态 stored）；截图 r67_lip_A_m27（我目视：气泡 嗯？怎么了？ + 张口 + びっくり表情，口型/气泡正常）、r67_lip_B..E、r67_mesh_talk0/100/300/400/500；脚本 r67i/j/k。
- 回归覆盖：台词（多句 end 0：pmal_005/001、pmcl_003/004、pme_008）、@m 同句多切、@o1、退出（back 句中）、换装（flat/legacy stopFukiTalk 代码）、静态 flatlive=0、拖尾清、z 序；未专项：R-L 面板/帘子（代码未动）、legacy WebView 口型（stopFukiTalk 已加；口型本体仍走旧页）。
- 代码审：60233e3 仅 5 文件 +192−19；采样仅在 StageRenderer/emit；FER pending/flush/override；FlatEval 仅 override 注入+诊断日志（未改渲染）；FxRuntime 仅 resetDrag；MainActivity 4 处 stop/override；风险低。

## 7. 合并结论：EX665（1–4 批）可合并 main（附已知差距）/ 无 P1
- 可合并：EX665 第 1–4 批（e778527 + ce89a82 + d869526 + 60233e3）整体通过；无 P1；P2 仅余 close 层 z 序（记录）；口型采样/end/exit/switch/mesh/数据口径全部核对一致；accept 7/7、crash 0。
- 合并 docs 更新：短期计划 H 项 1/2/4/5 状态（1/2 已完成、4 粒子/5 口型 本轮完成）；进度/PC_ALIGN 记 EX665（1–4 批）+ R24 eluna 口径 + @d40/多 diff + 真实 ADV 闭合 + 口型数据口径更正（悲しみ→口_基礎；口_哀=20）；已知差距/未闭合列下。
- 未闭合/已知差距（记录，不阻塞）：
  1) flatlive=0 静态无口型（文档记；默认 live）；2) 口型 mesh 未与官方录屏逐帧对拍（数据/插值已验）；3) pose 切换基准=口型只随 face_talk 时钟（与 PC 变量口径一致；记录）；4) “语音停”以 endReaction/hide 近似（PC 实际语音停回调；尾音差异）；5) close 层在 FX 下（PC close 最上）；6) R25 未闭合延续：bm19/17 Canvas 仅同层/透明底（GL 真混合但 FX 在角色下）、color 缺省 0.5 灰待核、child/速度×1.4 待核、出屏删点+5% vs 子包围盒、PC 录屏逐帧对拍、平板 60fps/GC 性能、legacy/fallback 仍旧近似、trigger=0 固定 avg、flyDir0=0°、rapid re-tap 覆盖、inheritAngle/tri_volume 未实现；7) 观察 §4：emit 稀疏/首 17f show 期不驱动/jank 整步差/pending 单槽文案。
- 证据文件：见 §6；commit 60233e3（temp/pc-align-3；main d7600fd）。

## 8. 追加（2026-12-29 06:05）：writer2 确认与补充（不改代码，commit 保持 60233e3）
- 措辞：pending 实为单槽 latest pending（commit/日志“队列/queued”表述不准确；功能=保留最新值；live 首 tick 以 frameNow 重放）。日志文本未改以免动已审 commit；合并说明/docs 按“latest pending”写。
- 观察 1 已确认：emitFukiTalk 只挂在 fuki 绘制路径（st != show）；overlay 重绘由 GL 房间帧驱动；**emulator 房间帧本身 ~10–20fps**（日志 flat live tick 87→90 跨 frame 23→40 同拍）→ 采样调用间隙 6–20f；采样器按 frameNow 逐帧重放、末次发送=当前帧 PC 等价 last-sent 值，画面只在那些帧重绘 → 无错值/块跳；真实 60fps 设备=每帧调用 → 记录级（非逻辑缺陷）。注：此也解释 R25/R26 日志中 tick 88→101 跨 130 frame 的现象（emulator 房间帧率低，非采样器问题）。
- 观察 2 已确认：show 17f 提前 return → 首个 emit 在 age≥17f；PC voice 帧 0 起已动 → 约 17f 滞后，列为已知差距（可改 show 期间也 emit；本轮不动）。
- 观察 3/4 记录；未闭合照 R26 §7 由 docs 列已知差距。
- 状态：temp/pc-align-3 @ 60233e3（工作树干净；第 3 批 d869526 + 第 4 批 60233e3）；debug lite A4BFB4A1/440,156,773 已装 emulator；accept 7/7 PASS；crash 0；**可合并 main**。
- 对 R26 §7 的补充：未闭合清单中“观察 §4”三项（1/2 已验证为 emulator 帧率/show 期设计；3/4 记录）不改结论；合并 docs 建议把“pending 单槽 latest”“show 17f 滞后（已知差距）”“emulator 房间帧 10–20fps（真机 60fps）”写入已知差距/说明。
