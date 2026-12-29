# R37 复核/补丁规格：EX674 ①中心环“不透明背景层”盖四散 ②颜色变淡 ③长按拖出部位环卡边缘（独立核 + PC 帧级口径 + 修法/验收）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 02:13–02:55；基线：main @ f5bb06b（EX673 合并）；EX673 实现 1800379；诊断包 D719A3C3（=EX673+fxlayers only；log_r86_evidence.txt、r86_overlap_touch8_rel3.png、r86_drag_hold_20s/29s.png、r86_drag_after_release.png）；PC 源：override.nut 11155-11310（checkInputTouch）、touch_effect/swipe_effect/swipe_release_effect 数据、tex#001 图标像素（0060/0081/0082 等，PIL 核）；flat 源：FxRuntime.frame/evalOneShotAt/appendParticleDraws/evalDrag/dragEmit/dragStop；StageRenderer.drawFxDrawsCanvas(17736-17803)/drawFxDrawsGl/skinshipDragFx/stopSkinshipDragFx(9759-9800)；MotionDoc.parts 顺序（priority/rank/back→front）；SkinshipDragFxView.kt:37 setZOrderOnTop(true)；MainActivity 1036-1120/1242-1310/1347-1369/1574-1600。
- 备注：pc-fx-analyst 的 R37_pc_fx_logic.md 我写本文件时尚未落盘（work/flat_review 02:18 前无该文件）；本文件独立成稿，结论与该路可并行互校。

## ① 用户①“中心环图层依旧盖住四散环”：根因不是层序、不是拖尾 z、不是 touch 组；是 EX673 组 alpha=maxOpa 的“双重衰减 + 中心 alpha 饱和”
- 先排除三项：
  1) **层序（已正确）**：PC release priority [5,4,3,2,1,0]；MotionDoc.rank 0=最前、parts 返回 back→front（areaObject 1589-1595 反向取 order；sortedChildren rank 降序）→ **parts=[L0,L1,L2,L3,L4,L5]（L0 最里、L5 最前）**；FxRuntime 赋 order=parts idx（L0=0,L1=1,L2=2,星=3,L5=4/5,L4=4/5；r67 日志 burst: star order=3、rainbow order=4 ✓）；EX673 frame()：touch 全部先→release 全部后（release order+=1000；r86 fx order: touch=23 release=63 tags=TTT…RRR ✓）；组内 order 升序 → **release 绘制序：L0 0060(normal)→L1 0082(ADD)→L2 0081(ADD)→星 L3→彩虹 L5/L4**，**彩虹在中心环之上**（r67/数据/代码一致）；touch 组（L0/L1/L2 全 0060 + 星）整体在 release 之下 ✓。**层序无 bug。**
  2) **拖尾 z（已满足）**：SkinshipDragFxView.kt:37 已有 setZOrderOnTop(true)（EX254；MA 8839-8846 加在 rootView 最上）→ 拖尾 surface 在 window 内容层（overlay 普通 View）之上；r86 S3 日志 overlay FX 列表 n=23 仅 touch（drag 走独立 surface，不在 overlay 列表）；r86_drag_hold 可见拖尾环在角色/场景之上 → **拖尾不被 overlay 中心环盖**（R36 附更正维持）；r86_overlap 里 overlay 上的“中心盘”与拖尾无关。
  3) **touch 组压 release 组**：EX673 已改 touch 全先→release 全后；r86 日志 tags=TTTT…RRRR ✓。
- **真正根因 = EX673 的组 alpha 语义**（drawFxDrawsCanvas 17742-17800）：组内先画 L0 normal（alpha 置 a0≤0.627·iconA）+ L1/L2 ADD（rgb 加、alpha 加）→ **环带/光晕区 alpha 累加饱和到 1**（layer premul=ΣC_i·a_i、layerAlpha=min(1,Σa)=1）；整组 restore 时 × paint.alpha=**maxOpa（组内所有层 opa 的最大值，实测 touch 0.350–0.526 / release 0.417–0.554；由彩虹/星/层曲线决定，不是 L0 的 a0）**：
  - **中心盘**：alpha = layerAlpha(饱和=1) × maxOpa ≈ **0.42–0.55** → 浅色半透明/近实心填充盘（“中心环背景层”）；且其 rgb 被 maxOpa 缩放。
  - **彩虹（L4/L5）/星（L3）**：自身 d.opa（彩虹 ≈0.42–0.55、星 0.188）**再 × maxOpa** → 彩虹有效 alpha ≈ **0.18–0.30**、星 ≈ **0.08–0.10**。
  - → 中心盘 alpha（0.42–0.55）**大于**彩虹（0.18–0.30）/星（0.08–0.10）：即使彩虹在绘制序上位，**透过率/亮度被组 alpha 二次压到比中心盘更淡** → 视觉上就是“中心环的浅色背景层盖住四散环”+“颜色变淡” ✓（用户①+②同一根因）。**“中心环背景层”= release L0 0060(normal)+L1 0082(ADD)+L2 0081(ADD)（同形状 87×86 环+光晕+内部淡蓝填充；见下）三层叠加在 flat overlay 被组 alpha 压成的填充；PC 对应同三层，但为真加法、无 alpha 盘。** touch 组对应 touch_effect L0/L1/L2（全 0060，同结构）。
  - 图标结构（PIL 核，0060/0081/0082 alpha 分布完全相同：非空 3223 px、opaque>200 872、mid 1140、low 1211；0060 径向：r20–30 内部填充 meanA≈28、色≈(48,143,251)；r30–36 meanA≈174；r36–42 meanA≈148；r42–48 halo meanA≈4）→ 三层叠加的“盘”来自环带/光晕（不同 zx/zcc 旋转）与内部淡填充；PC 上是加法青/紫蓝光，flat 上成 alpha 盘。
  - 记录更正：R36 附“overlay 近似 only 更浅/更透”只对中心环色成立；EX673 验收仅查环色 R<G<B，未查“四散/星 vs 中心相对 alpha”与彩虹亮度 → 漏掉本缺陷；R36 附应补：组 alpha=maxOpa 是错误口径。

## ② 正确组 alpha / 合成公式（PC 目标 vs EX673 现 vs 修法）
- PC 真加法（GL SRC_ALPHA,ONE；每像素，S=场景）：
  - 中心：out = S·(1-a0) + C0·a0 + C1·a1 + C2·a2（a_i = layer_opa × iconA_i；C0=0060 蓝白、C1=0082 紫、C2=0081 蓝；clamp 255）
  - 星/彩虹（normal 层，独立）：各自 SRC_OVER 叠在上面，**不被任何组 alpha 衰减**（星 0.188；彩虹 d.opa≈0.42–0.55）
  - 目标色（蓝核 (47,144,246)、opa160、a≈0.627）：**over 白 ≈(177–183,255,255)**（writer 177；我按均值/蓝核 183 区间）、**over 深底 ≈(89,255,255)**；release 中心（0060+0082 紫(184,105,248)+0081 蓝(103,176,248)）over 白 ≈(180–222,191–238,255) 蓝紫；星=0061 白星 bm17→16@10f；彩虹六色=0081..0086 原色（蓝/紫/粉/橙/绿/青绿）。
- EX673 现（组 alpha=maxOpa 同时缩放 rgb+alpha，且内层 alpha 饱和）：
  - 中心：over 白 (208,230,248)（实测）R<G<B 浅青蓝（欠饱和）；彩虹/星被二次衰减（0.18–0.30 / 0.08–0.10）→ 过淡（②）。
- **正确 overlay 近似公式**（可表示的精确式）：中心 ADD 集合：**A = a0（L0 层自身 alpha=opa×iconA，随 occ 曲线；release t0=0.627→t10=0；touch t0=0.627→t20=0）；premul = min(A, C0·a0 + C1·a1 + C2·a2)（逐通道 clamp 到 A）；alpha=A**；星/彩虹不进组、各自 alpha 原样 SRC_OVER。结果 over 白 = S·(1-A)+min(A,Σ) → (183,255,255)（R=95+88=183；G/B=255）≈PC；over 深底 ≈(99,255,255)（量级一致）；**与 PC 差异**：PC 在 Σ>A 且 S<255 时因 clamp 255 更亮（最多 A·(255-S)），over 白一致。
  - 实现选项：
    a) **离屏小 Bitmap/像素合成（推荐本轮，精确）**：对中心组（effect 局部区 ~400–600 px 方）先画 L0 normal + L1/L2 ADD（得 premul Σ 与 alpha）→ 逐像素/或两步：需把 alpha 重写为 a0 & rgb clamp 到 a0；Kotlin 循环（getPixels/setPixels 或直接复用两缓冲）约数 ms；再 SRC_OVER 贴 overlay；星/彩虹另画（不进组）。无离屏像素循环也可：
    b) **简化近似（若性能/复杂度优先）**：中心组 saveLayer alpha = **a0（L0 的 d.opa，不是 maxOpa）**（组内照旧）；星/彩虹移出组按自身 alpha 画。则中心 over 白 ≈(150,255,255)（R 低 ~27–33，更青/略暗；over 深底 ≈66 vs 89）、alpha≈a0（0.63→0.25 随曲线）；四散/星不再二次衰减（修①②主诉）；记录比 PC 略欠饱和。
    c) **真加法（PC 精确）**：flat 模式官方 FX 走 GL 真加法（SRC_ALPHA,ONE），画在角色之后；当前 GL 回退（uioverlay 0）FX 不显示（tap 环近灰）疑因 FX 画在角色之前/被角色盖或顺序问题 → 先查 drawFxDrawsGl 调用位置；层序：fuki(4)<FX(6/8)<close(12)：GL FX 会被 overlay fuki/close 盖 → 需迁移/记录；列后续或本轮若改动可控则采用。
  - 另：release t10 后 L0 结束（t10–15 仅 L1/L2 ADD，无 base）：A 取值（无 base）建议 A=max(a1,a2) 或小常数（≤0.3）并记录；影响小（此时环已淡）。
  - touch 组同公式（L0 0060 normal + L1/L2 0060 ADD + 星 0061；星不进组）。
  - touch+release 共存：各自组独立公式、顺序 touch→release；PC 结果=release 叠在 touch 结果上 ✓。
  - 数值对照（目标/现/建议）：
    * 中心 over 白：PC (177–183,255,255)；EX673 (208,230,248)；建议 (a) (183,255,255) / (b) (150,255,255)。
    * 中心 over 深底：PC (89,255,255)；EX673 中心 rgb 被 maxOpa 缩放（更暗/更淡）；建议 (a) ≈(99,255,255)/(b) ≈(66,255,255)。
    * 彩虹：PC alpha=自身 d.opa（0.42–0.55）；EX673 0.18–0.30；建议=自身（不衰减）。
    * 星：PC 0.188；EX673 0.08–0.10；建议 0.188。

## ③ 用户③“长按拖动拖出部位时环卡在边缘位置”：PC 帧级口径 + flat 缺陷（帧级出区计时缺失）
- PC（checkInputTouch 11168-11285，每帧调用；getTouching 时取当前 _pos）：
  - 出区判定：checkTouch(_pos) != touchName → areaOutCt += _passedFrame（帧累计，与是否继续移动无关）；**不执行 in-zone 分支** → **不调用 motSwEff.setCoord**（11226 在 in-zone else 分支）→ 拖尾对象坐标**冻结在最后入区位置**（不跟手；环按 trigger=0 在冻结坐标继续发，=“边缘环”）；同时 **areaKeepCt 不累加**（长按 300f 暂停）。
  - **areaOutCt ≥ 30（0.5s，≈30 帧）**：touchName=null、**motSwEff.visible=false**（拖尾立即隐藏/不再发）、posSampler.resetMode、isTracking=false → 本手势不再恢复（touchName null；要新 DOWN 才重新开始）；touch_effect（motEff，中心环/星）不受出区影响，自然放完 41f。
  - 30f 内回区：areaOutCt=0、恢复 setCoord（拖尾立刻跟手）、areaKeepCt 继续；若 motSwEff 不可见/非 swipe_effect → play("swipe_effect",1)（循环重启）。
  - UP：released 分支 _pos = posSampler.getLastPos()（最后入区采样点）；若 checkTouch(_pos)==touchName（同区）→ modeFix && !isReaction：lotReaction(1)+swipe_release_effect（release 在最后入区位置）；否则（出区/不同区）→ motSwEff.visible=false：**无 release、无 fuki、无 lotReaction**；touchName=null。
  - → **PC 帧级预期表**：出区 0–29f：拖尾**停在边缘**、环继续在边缘发（≤0.5s）；第 30f：**立即隐藏/停发**；期间回区：立刻跟手继续；UP 出区：无松手环/无台词/无反应；touch 中心环独立照放。**（PC 本身不跟手——用户若期望“跟手”需解释 PC 也是先钉边缘 0.5s 再消失；flat 的 bug 是“永久钉边缘”。）**
- flat 现状（MA 1242-1310/1347-1369；FxRuntime dragEmit/evalDrag/dragStop/resetDrag；SR 9759-9800）：
  - 出区（MOVE 检测 zNow null/!=zone）：记 skinPetOutAt/skinPetOutMs；**不调用 skinshipDragFx → d.x/d.y 冻结**（=PC 钉边缘）；drag.emit 仍 true；drag surface 每帧 evalDrag 用冻结坐标继续 spawn（=PC 边缘环）✓；出区不调用 dragEmit 所以不跟手（=PC 同）✓。
  - **缺陷：30f/500ms 出区判定只在 ACTION_MOVE 回调里执行**（skinPetOutMs = now - skinPetOutAt; if ≥500 → stop…，MA 1249-1258/1354-1362）→ **手指拖出后停在边缘不动 → 无新 MOVE → 计时永不检查 → 永不触发**：不停发、不清拖尾、不 flickUp、modeFix 不复位、skinCharOut 不置 → 拖尾**无限期**钉在边缘持续发环 ✓（user③）；PC 按帧计时 0.5s 必隐藏。
  - 相关差异：hold 5s kick 计时（MA 1105-1116 postDelayed 5000 从 DOWN 起，不随出区暂停）：PC areaKeepCt 只在入区累计（出区暂停），且出区 30f 后 touchName=null → 不可能 kick；flat 出区 500ms 后若继续 MOVE 才置 skinCharOut/modeFix=false，但 hold runnable 5s 到时 gen/zone 未变仍可能 fire → 回区 modeFix 后 fireSkinHoldKick（PC 不会）→ 建议出区 30f 触发时 skinHoldGen++ 取消 hold，并对齐“出区暂停/取消”。
  - 另：PC 同区 UP 的 release 位置=最后入区采样点（posSampler.getLastPos）；flat 用 UP 坐标 pb2（差几 px，记录/可选对齐）。
- **修法（推荐）**：出区改**帧级/定时器**：首次检测到出区（MOVE 发现 out 时，或更稳：改在 Choreographer/拖尾 tick 里每帧用最新触摸坐标判 zone）→ 记录 out 起点并 ui.postDelayed(500)（或每帧累加 elapsed）；500ms 到点仍 out → 执行现 left-char 逻辑（skinCharOut=true、skinPetting=false、stopSkinshipDragFx()（清拖尾=PC hide）、flatFlickUp()、skinModeFix=false、skinHoldGen++、log）；回区（zNow==zone）→ reset out & cancel runnable；UP/CANCEL → cancel；±1 帧可接受（目标 ≈500ms/30f）。出区 0–0.5s 的“钉边缘+继续发”保持（PC 一致）。另可加 debug 开关（--ei petoutms 500）便于冻结验收。验收见④。

## ④ 验收（writer r87；commit 后；并附 PC 对照）
1) ①释放帧（冻结 fxrelfrz t2/t6/t12 + 实拍 hold-kick）：**四散六色环与星在中心环之上且亮度≈PC**（彩虹 alpha≈自身 0.42–0.55、星≈0.188；不被组 alpha 衰减；crop 与 PC 对照/或数值：彩虹环心 alpha/亮度、中心盘不再压过彩虹）；中心环半透明青、无“白雾/实心盘”；日志：新组 alpha 口径（如 A=a0；或离屏合成）与层列表；可加 fxLayers 诊断对照。
2) 颜色：over 白中心环 ≈(177–183,255,255)（若实现 b 近似则记录 (150,255,255) 差）；over 深底 ≈(89,255,255)；RGB 中性偏青 R<G≈B；星/彩虹 alpha 不被衰减（数值或目视）；touch 环同修。
3) ③长按拖出后**停住不动**：≤0.5s 内拖尾钉边缘继续发（PC 一致）；**0.5s 后边缘拖尾消失/停发**（不再无限卡边缘）；日志 left char 30f/out；回区 <0.5s：拖尾恢复跟手；>0.5s：不恢复（PC 同）；UP 出区：无 release/fuki/反应；回区 UP：release 在合理位置；出区 30f 后 hold kick 不再触发（与 PC 对齐）；touch 中心环照放。
4) 层序回归：touch 组先→release 组后；release 内 L0/L1/L2→星→彩虹（彩虹最上）；fuki 在 FX 下；close 记录；拖尾 surface 最上；legacy/GL 回退记录（GL FX 不显示另查）；accept 7/7、crash 0B、recents clean；notes/R25/R36 记录更正（组 alpha=maxOpa 错误口径→A=a0 或离屏合成；R36 附 ② 注记；EX673 验收漏项）。
- 给用户解释（可引用）：① 不是“中心环贴在四散上面”——层序是对的（四散六色环在中心环之上画）；问题是 EX673 的“整组一起调透明度”把四散环/星也乘了一次组透明度（0.42–0.55），它们实际只剩 0.18–0.30 / 0.08–0.10，比中心环那层浅色（0.42–0.55）还淡，看起来就像被中心环的浅色背景盖住；② 同时中心环颜色被组透明度压淡（over 白 (208,230,248) vs PC (177,255,255)）。③ 长按拖出人物后手指停住：PC 是拖尾停在边缘 0.5s 后消失；手机版因为“离开计时只在手指移动时才检查”，停住就永远不消失、一直卡在边缘。修：四散/星不再乘组透明度、中心环按自身 normal 层透明度做底+加法色（或改真加法）；出区计时改成帧级 0.5s。


---

## 附：R37 复核更正 + 终签意见（2026-12-30 02:55；WIP build 8A63FF9A，commit 待）

### 更正 1（R37 §③ PC 出区口径——我原写法错误，按原始缩进复核后更正）
- 我原写“出区不调 setCoord → 拖尾冻结”**错误**。按 override.nut 原始缩进复核（我逐行数 tab 深度）：11200 的 if (this.touchName != null) 为 **depth 6，与 11173 的 if/else 同级**（不在 else 分支内）→ 出区 0–29f（areaOutCt<30、touchName 仍非 null）**每帧仍执行 11226 motSwEff.setCoord(_pos) / 11227 posSampler.setSample**；11237 modeFix 下保持/必要时重启 swipe_effect（visible 且 motion==swipe_effect 则不重启）→ **PC 出区继续跟手、环在手指处继续发**；出区分支只累加 areaOutCt、**不累 areaKeepCt**（_kickReaction 只在同区 else 分支置 11189-11197）；areaOutCt≥30 → touchName=null + motSwEff.visible=false + resetMode/isTracking=false（整体隐藏；之后 setCoord 不再执行）；30f 内回区 → areaOutCt=0、继续跟手（无重启跳变）；UP：_pos=posSampler.getLastPos()（最后采样点），同区(=touchName) → modeFix && !isReaction 放 release；出区/不同区 → motSwEff.visible=false：无 release/fuki/lotReaction；touch_effect（motEff）独立自然放完 41f。**正确口径：PC 出区 0–0.5s 跟手发环；0.5s 隐藏；回区恢复；出区 UP 无 release/fuki；kick 仅同区（areaKeepCt 仅同区累计）**。Lead/analyst 更正成立。
- flat WIP 已按此改（我核 MA 现行）：出区 0–0.5s 仍调 skinshipDragFx(pdF)（1287-1289 **不再要求 inZone**；注释 1276-1278）；首次 out → skinPetOutAt + postDelayed(skinPetOutRun, 500)；回区/UP/CANCEL/DOWN 取消并清 out 计时；到点/移动超时 → skinCharOut=true、skinPetting=false、skinHeldTrail=false、stopSkinshipDragFx、flatFlickUp、modeFix=false、skinHoldPending=false、skinHoldGen++、log；kick 仅 if (inZone && skinHoldPending && ...)（1281）✓；出区 UP：release outside zone ... no fuki/effect ✓（r87 log）。

### 更正 2：color = -1 的 bm/color 字节语义（独立核）→ MODULATE2X 2×，不是 white-add；flat 官方 FX 未读 color → 四散偏淡的独立第二根因
- 字节语义（引擎口径，已有多处源码/反汇编证据）：
  - bm 编码：低 4 位 = D3D 混合方程（0=normal/16；1=ADD/17；3=MULTIPLY/19；4=SCREEN/20）；高 4 位 0x10 = **MODULATE2X**；**缺省 bm=0x10（normal + MODULATE2X）**。
  - color = 四角顶点色，中性值 0x808080FF（0.5）→ 有效倍数 = **2 × c/255**；每通道独立；**0xFFFFFFFF（= -1）→ 2.0× 提亮（RGB×2，GPU 每通道 clamp）**；0x999999=1.2×；0x666666=0.8×。（依据：StageRenderer.kt 16936-16954 EX324/EX444，eluna emote.rs:3495-3504 反汇编；MotionDoc.kt 798-815 EX330 factor=c/127.5 中性 0x80=1.0×；StageRenderer 17744-17751/17949-17952 EX444：CONFIG color=-1 是 2× 不是加法。）
  - **EX25 的“color=-1 且没写 bm → 按加法画”是数据驱动近似**（pm_title 7/7、无引擎读点证据；MotionDoc 88-95；blendFor 17726-17748/17952）；EX444 已证引擎语义是 MODULATE2X 2×（灰字×2 饱和到白），对白闪只是观感近似。**FX 范围不能套 white-add**。
- FX 数据里 color=-1 的帧（我全扫 touch_effect/swipe_effect 对象）：(hasColor,color,bm) 统计：(False,None,17):13、(False,None,None):43、(True,-1,None):16、(False,None,19):2；带 color=-1 的只有：**swipe_effect/ring_2..ring_2k 的 L1（t4 与 t10，icon 0081..0086，opa128/160）** + swipe_effect/ring（t15/25，0060）+ ring_s（t7/17，0060）——后两者（ring/ring_s）不被 FX 粒子引用（无 FX 发射器指向它们；记录）；ring_2..k L1 是关键。
- 引擎口径 → ring_2 L1（color=-1，bm 缺省=0x10）应画 **normal + RGB×2（clamp）**（不是加法；L0 无 color → 1×；两层 normal 叠：L0 1× + L1 2× 在 L0 之上）。
- flat 现状：**FxRuntime 完全不读 color**（Draw 无 color 字段；evalOneShotAt 只取 bm=normBm(p.bm)）→ ring_2 L1 按 1× normal 画；WIP 只改 MA+SR（+62 / +215−61），FxRuntime 未动 → **2× 未实现** → 四散环外层亮度只有 PC 的一半（叠加 R37 组 alpha 修复后仍偏淡）→ 用户②“颜色变淡”的第二根因（第一根因=EX673 组 alpha 双重衰减，WIP 中心合成已修）。
- **修法（必补）**：FxRuntime.Draw 增加 hasColor/color（从 MotionDoc.Part 取；p.hasColor/p.color 已在 Part 316）；drawFxDrawsCanvas：对 hasColor && color==-1（0xFFFFFFFF）或通用 color!=0：按 factor=2*c/255 做 **RGB 乘算（clamp 255，alpha 不变）**：Canvas 用 ColorMatrixColorFilter（diag=factor，scale>1 自动 clamp）或对 -1 直接 diag=2；GL 用 uColor 乘（GL 可 >1 由 framebuffer clamp）；先只处理 ring_2 L1（color=-1）即可；L0 无 color 保持 1×。
- 验：ring_2 L1 2×（与 L0 同 icon 的环外圈明显更亮/更白）；对照 PC：四散环亮度/叠加后与 PC 观感一致（crop/采样；PC 无录屏可对比则按口径 + 饱和度/亮度提升记录）；日志可打 color 因子；更新 R21/R25 “color=-1 当白/白加法”与 EX25 记录：引擎语义 = MODULATE2X 2×（EX25 白闪近似保留仅限 pm_title 旧路径；FX 用 2×）。

### WIP（8A63FF9A）复核（中心合成 + 出区）——通过（待补 color 2× + 证据 + commit）
- 中心合成（SR drawFxRingGroup/drawFxOne，17769-17900）：N=L0 normal、B=L1/L2 ADD；逐像素 A=a0（无 L0 时 min(1,aadd)）、premul=min(A, N+B)、alpha=A → SRC_OVER 回 overlay；星/彩虹不进组、后画不衰减；与 R37 §②(a) 完全一致 ✓。r87 log：fx center: tag=touch rings=3 others=20 a0=0.456（tap t2：L0 0.456/L1 0.500/L2 0.526/星 0.188）；tag=release rings=3 others=60 a0=0.269（overlap t3：L0 0.269/L1 0.350/L2 0.350）；touch t8 a0=0.205；order tags T…R ✓；EX673 maxOpa 已废 ✓。
- 出区：见更正 1；r87 log：skinship: left char 30f (timer 500ms; no MOVE) → touchName=null; isTracking=0; stopSkinshipDragFx; flatFlickUp; modeFix=0; skinHoldGen++ (cancel hold/kick) lastIn=(518,156)；release outside zone (down=head up=null; no fuki/effect) ✓；r87 截图：overlap 无白盘、彩虹可见；tap 中心环青亮、星可见；dragout_1（~0.2s out）环可见、dragout_2/3/5（≥0.9s out）无环无残留 ✓。
- 待补/记录：
  1) **必补**：color=-1 MODULATE2X 2×（见更正 2）。
  2) 跟手证据：r87_dragout_1 环仍集中在头/颈（≈最后入区点）而非出区手指处（1300,560 device=stage 624,269）——与现行 MA 1287-1289（出区也调 dragFx）不一致，可能该帧来自改前构建或 motionevent 未生效；请补 1 帧：出区后 <0.5s 手指已远离（出区位置在身体/背景）→ 环应在手指处；或打 drag 坐标日志；另可加 --ei petoutms 调试。
  3) hold/kick 仅同区：WIP hold 5s 仍 DOWN 起 wall-clock（出区 <0.5s 时可能 5s 在区外早 fire；PC areaKeepCt 仅同区累计）；已做 out>0.5s → skinHoldGen++ 取消 ✓；建议：hold 计时改 in-zone 累计或 out 期间暂停/重置（可选，记录）；另 UP 同区 release 位置 flat 用 UP 坐标 vs PC 最后采样点（小差，记录）。
  4) commit + 新证据 + notes：更正 R37 §③；color=-1 2×；组 alpha=maxOpa 废；EX25/EX444/R21/R25 记录；R36 附注；emulator 未复测；承 R31–R36。
- **终签意见**：中心合成 + 出区跟手/0.5s 隐藏/回区/UP/kick 仅同区 = **通过（WIP 复核）**；**color=-1 2×（四散偏淡第二根因）为必改项**；补 2) 帧证据 + commit + r87 证据包后我出 R37 终签（当前不签“完成”）。给用户解释（更正版）：② 颜色变淡两因：EX673 整组 alpha 把四散/星也压暗（已修：中心环离屏合成 A=a0；星/彩虹不再进组）；另 PC 的四散环外层是 2× 提亮（color=-1→MODULATE2X，RGB×2），手机没做（1×）→ 偏淡；③ PC 出区 0–0.5s 其实跟手发环、0.5s 后整体隐藏；手机旧版“0.5s 计时只在手指移动时检查”→ 停住就永远卡边缘；已改帧级 0.5s 定时器 + 跟手 + 回区恢复 + 出区 UP 无特效 + kick 仅同区；① 层序无错，是组 alpha 双重衰减（已改中心合成）。


---

## 附 2：R37 终签（commit 3eacf22；2026-12-30 03:20）—— 通过；可合并 main（附记录）

- 对象：temp/ex674-fix 3eacf22（父 f5bb06b；FxRuntime +6 / MainActivity +63 / StageRenderer +240−62，合计 +247−62；未 amend；工作树干净）；debug lite 9E4FDBA07979B1E6B0B7FD4F4C7DEC22 / 442,098,711（log_r87_final4 local/device=9E4FDBA0=新包 ✓；rel log 头 build 9E4FDBA0 ✓；中间构建 38C8A438/D4C0C8D3/7C562324/8A63FF9A/76B74F17 日志共存=开发过程，终验以 final4+rel 为准；证据包建议只留终构建 crop/日志，记录）。
- 代码核对（通过）：
  1) 中心合成（SR drawFxRingGroup 17819-17894）：rings=child==touch_effect/swipe_release_effect；按 bm==17 分 N（normal→bitmapN SRC_OVER）/B（ADD→bitmapB）；getPixels 非预乘读 → A=N.alpha（L0 缺失时 A=0，不回退 bAl）、premul=min(255, N×nA + B×bA)（不钳到 A）；小端 IntBuffer 写 (A<<24)|(b<<16)|(g<<8)|r → copyPixelsFromBuffer → drawBitmap bn SRC_OVER ✓。数学核：out=S(1−A)+premul（Skia 对 premul 直接混合；premul>A 有效）→ 当 A=a0：= S(1−a0)+min(255,ΣC_i a_i) = PC 式（Σ>255 时与 PC clamp 255 一致）✓；R/B 写序正确（实测青环颜色对，非黄环）✓；星/彩虹不进组，之后按自身 opa/child 单独画（不乘组 alpha）✓；EX673 maxOpa 组 alpha 已废 ✓。
  2) color=-1 2×（SR 17769-17776/17801、17961-17964；FxRuntime 70-73/342/668）：Draw 加 hasColor/color；Canvas ColorMatrixColorFilter diag=2（alpha 行 1 → 不变）；GL uColor×(2,2,2)；仅 hasColor && color==-1 触发（FX 数据仅 ring_2..2k L1）；L0 无 color=1× ✓；log fxL 带 2x ✓。与 R37 更正 2 一致（MODULATE2X 2× normal，非 white-add）✓。
  3) 出区（MA 1245-1312）：inZone 判定；首次 out → postDelayed(skinPetOutRun, 500；--ei petoutms)；0–0.5s 仍调 skinshipDragFx(pdF)（无 inZone 限制）→ 跟手发环；到点/移动超时 → skinCharOut=true、skinPetting=false、skinHeldTrail=false、stopSkinshipDragFx、flatFlickUp、modeFix=false、skinHoldPending=false、skinHoldGen++、log；回区/UP/CANCEL/DOWN/close 取消 runnable；kick 仅 inZone（1281）；UP 出区无 release/fuki ✓；注释“冻结”→“跟手”更正 ✓。
  4) 诊断 --ei fxlayers 1（debug；不改行为）✓。
- 实测/证据核对（通过）：
  - 颜色（用户②）：tap body t2 白衬衫环 core 中位 (202,240,255) G−R=38（PC 公式 over 白 (208,255,255) G−R=47；EX673 旧 (201,226,246) G−R=25）→ 更青更亮、接近 PC ✓；tap dark t2 core (193,255,255) 亮青环（公式 over 深 (102,255,255)；probe 混亮背景仅参考）→ 目视 r87_tap_dark_crop = 亮青蓝环+星、无白雾盘 ✓；r87_tap_body_crop 半透明青白环、衬衫/领带透出 ✓；release 彩虹（r87_rel_t6 目视：粉/黄/青/绿彩虹环+星明显、中心淡青环在下、无实心盘）✓；2× 日志（ring_2 第二笔 2x）+目视更亮 ✓。
  - ①层序/遮挡：fx order tags=TTT…RRR；release 内 L0 0060→L1 0082→L2 0081→星→彩虹；r87_overlap_crop（touch t8+release t3：release 四散在 touch 环上、无白盘）✓；星/彩虹不再被组 alpha 压 → “中心浅色层盖四散”消失 ✓。
  - ③出区：r87_dragout_1_crop 目视：出区手指处（右肩外，约 stage (571,274)）有绿/青环、旧环在头/脸渐散 → 0–0.5s 跟手 ✓；log left char 30f (timer 500ms; no MOVE) → stop/flickUp/modeFix=0/skinHoldGen++；dragout_2/3/5 无环无残留 ✓；log release outside zone (down=head up=null; no fuki/effect) ✓；kick 仅 inZone ✓。
  - 回归：accept 7/7 PASS；crash 0B；recents clean（intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}）✓；notes EX674 节（L163-181）含根因/修/实测/局限/更正 ✓。
- 记录/已知局限（非阻塞；docs/给用户）：
  1) 纯加色尾段 overlay 不可见：release t≥10（L0 结束后 L1/L2 到 t15）、touch t≥20（L1 到 t30、L2 到 t40）→ A=0 → 该段中心环/加色层在 overlay 消失（PC 仍可见 5f / 20f 加法淡出）。为 R37(a) 记录的 overlay 固有限制（GL 真加法才精确）；若用户反馈“环尾段提前消失/闪断”，可改 A=min(1,aadd) 近似（out=S(1−A)+min(255,B)，亮底略暗）或 GL 真加法；本轮记录。
  2) overlay 近似 vs PC 加法：over 白 (202,240,255) vs 公式 (208,255,255)（G 低 ~15，稍欠饱和）；over 深底视背景；记录。
  3) 星 bm17 直接 ADD 叠 overlay → alpha 略增（≈0.1）；星 opacity 0.188 不再被组衰减 ✓（记录）。
  4) GL 回退（uioverlay 0）FX 仍未显示（FX 在 GL 组先于 flatRoom.draw 被角色盖；analyst 建议挪到 flatRoom.draw 之后；fuki/close 层级另核）→ 记录待查（非默认路径）。
  5) hold 5s 仍 DOWN 起 wall-clock（出区<0.5s 时可能区外/提前 fire；PC areaKeepCt 仅同区累计；out>0.5s 已 skinHoldGen++ 取消）→ 记录/可选 in-zone 累计；UP 同区 release 位置 flat 用 UP 坐标 vs PC 最后采样点（小差，记录）。
  6) 证据包中间构建日志共存（见上）；emulator 未复测（tablet 证据）；承 R31–R36 其余记录（R36 §①(a)/R25/R21/EX25/EX444 更正已入 notes）。
- 给用户解释（定稿，可引用）：① 不是中心环贴在四散上面——层序一直对（四散六色环在中心环之上画）；EX673 的“整组一起调透明度”把四散环/星也乘了组透明度（0.42–0.55 再乘 → 实际只剩 0.18–0.30 / 0.08–0.10），比中心那层浅色还淡，看起来像被盖住；现在中心环单独离屏合成（透明度按底层 0060 自身 alpha、加法只加颜色），星/彩虹按自己的透明度画在中心之上 → 四散清楚、中心半透明青。② 变淡两因：组 alpha 双重衰减（已修）+ PC 四散外圈是 2× 提亮（ring_2 第二层 color=-1 → MODULATE2X 2×）我们原来 1×（已补，彩虹更亮）；中心环 over 白 (202,240,255) ≈ PC (208,255,255)。③ PC 出区 0–0.5s 其实还跟手发环、0.5s 后整体隐藏；手机旧版 0.5s 计时只在手指移动时检查→停住就永远卡边缘；现已帧级 500ms 定时器 + 出区跟手 + 回区恢复 + 出区松手无特效/台词 + 长按 kick 仅同区。
- 最终判定：EX674（3eacf22；debug lite 9E4FDBA07979B1E6B0B7FD4F4C7DEC22 / 442,098,711）—— 通过；可合并 main（附记录）；无需修（局限记录如上，可选后续：纯加色尾段近似、GL 回退 FX、hold in-zone 累计、证据清理）。承 R31–R36；docs/full/合并/回用户由 Lead 出。
