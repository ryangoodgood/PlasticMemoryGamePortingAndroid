# R27 复核：EX666 性能修正（main 2355836）—— flick 空闲归零/停日志、flickOn 跳相位、Fx parts 缓存、FX Rect 复用；平板/emulator 证据评估

- 复核者：flat-reviewer（只读）；时间 2026-12-29 05:40–06:05；对象：main 2355836（父 0b6c193 = EX665 合并 commit；4 代码文件 14/11/18/7 行 + docs；full 9411676C/1,621,389,942；debug lite BC459A4B/441,230,689；平板 BAH3-W59 已装）。
- 结论：**4 项修改正确、低风险、无行为回归（量化偏差 ≤0.06°/≤0.003°，肉眼不可见）；可接受。** 证据：**功能/回归（Suits 15/15、accept 7/7、平板截图、crash 0）够**；**“EX666 60fps”数字方向充分但原始 perf 日志未归档（只在 PC_ALIGN §十五）→ 建议补档后完全够**；**“非 EX665 卡顿”：平板当时 EX663 → 非 EX665（采信安装史）；emulator=旧实例/宿主态（重启同包同一 EX665 即 6–8ms/58.8fps）→ 支持，但旧实例根因未定位（记录）**。无 P1/P2 需改代码；P3：注释/小疑点/归档。

## 1. pollFlick（FlatEmoteRenderer 143-171）
- 实现：释放后 dtl 每帧 -=/6 且 |dtl|<0.002 归零（147-148）；mul 低通（row[ofs]，delayRatio=10/passed，PC 同）并 |mul|<0.002 归零（152-155）；w=flickWOut 复用（156-160）；active=flickTracking || dtl!=0（162）；flickLogN 仅 active 时每 12 帧打；由 active→false 且 flickLogN>0 时打一次 flick decay done（168-171）。
- 与 PC 对照：PC pollingTracking 由 10877 每帧调用（mode 0/2），isTracking=false 时 dtl -=/6（11959-11961，无归零）；tchMulCrnt 每帧向 row[ofs] 低通（11967-11970，无归零、不重置；构造时 clone tchMulList[0]=全 0 行 → flat FloatArray(7)=0 初始一致）；7 条 flick timeline 每帧 _playTimeline 重放（11972-11978）。flat：pollFlick 在 live draw 里无条件每帧调用（1488）→ **dtl=0 后 mul 仍每帧低通向 row（与 PC 一致）**；只是 active=false 后停日志、FlatEval 跳评估。
- 偏差量化：dtl 归零→w ≤ 0.002*|mul| ≤ 0.002 → out ≤ 30*0.002 = **0.06°/通道**；mul 归零→w ≤ |dtl|*0.002 → ≤0.002 → out ≤ 0.06°；即阈值截断对可见姿态的影响 ≤0.06°（不可见）。PC dtl 渐近永不 0（w→0 但非 0）；flat 约 33 帧（0.55s）后 w=0 → 视觉等效。新起手：DOWN 不重置 dtl/mul（PC 亦不重置）；DOWN→modeFix 前 tracking=false → 旧 dtl 继续衰减（PC 同）；modeFix 时 dtl 按新 base 重算 ✓。
- active 判定变更：旧条件含 mul.any!=0 → 释放后 mul 向 row 收敛为非 0（row1/3/4 有非零）→ **永久 active** → 每 12 帧 flick track 日志 + FlatEval 永久评估 7 条 diff + 每帧 FloatArray(7)；EX666 后正常 idle。**注意：pollFlick 的 per-frame 计算（7 次低通 + setFlickWeights 拷贝）仍在**，仅去掉日志/7-diff 评估/分配；量级微秒，合理。
- 别名/线程：flickWOut 每次被 setFlickWeights 逐元素拷贝进 FlatEval.flickW（不存引用）→ 安全；pollFlick/setFlickWeights/refreshEv/flickDebug 均 GL 线程；无跨线程。flickLogN 归零后下次 active 重新计数（日志降为每 12 帧一次，正常）✓。flick decay done 仅一次（flickLogN>0 才打并归 0）✓。
- 判定：**正确 ✓**（行为偏差 ≤0.06°；记录）。

## 2. FlatEval flickOn（249/308-313/752/1123）
- 数据核（我抽 model.bin）：7 条 flick diff timeline = 頭部フリック左右/上下/傾き、身体フリック左右/上下/傾き、フリック特殊変形；均 diff=1、lastTime=-1、loopBegin=0 loopEnd=1，变量帧 t0=30、t1=None → **out=30 常量**（loop 0..1 内恒 30）；PC 每帧重放（11972-11978）→ 相位无关 ✓。
- flickOn：setFlickWeights 里 7 权重任一 |w|>1e-4 → on；refreshEv 叠加与 progressTimeline 推进均加 flickOn 门（752/1123）；off 时 ftl.out 保持 30、再开启 progress/out 仍 30 → **跳相位不改结果 ✓（数据前提成立）**；关闭时贡献 0；阈值 1e-4 → out ≤ 30e-4 = **0.003°** 边界差 ✓ 不可见。
- 其它影响：flick diff 独立于 tagDiffs/lastTagDiff/endReaction（752 直接加 ev）；off 时跳过不改变 diffs 计数/clamp/物理；main/tag diff 推进独立；ftl.finished→seek(0) 在开启时照常（1125-1126）✓；线程 GL 同线程 ✓。
- **假设/风险**：仅当 flick diff out 恒定时安全；若未来数据改成非恒定帧，跳相位会错 → 建议加注释（P3）；当前 7 条全常量 ✓。
- 判定：**正确 ✓**。

## 3. FxRuntime parts 缓存（evalOneShotAt 331-333、dragDraws 197-199、appendParticleDraws 569-597）
- 作用域：partCache 为**每次调用局部 HashMap**（每 OneShot 求值/每次 dragDraws 各建一个）→ 不跨帧、不跨 OneShot、无共享字段 → 线程安全 ✓（evalOneShotAt 的 cache 只用于该 OneShot 的 20–60 颗粒子；release 与 touch 分开调用各自 cache）。
- key = childObj|childState|floatToIntBits(age)：同龄同色共享；release L3 star 20 颗同 state → 1 次 parts（原 20）；L4/L5 各 20 颗、6 色 state → 各 ≤6 次（原 20/20）；touch 20 星 → 1 次；drag 稳态 2 颗/1.5f → 基本无共享（无害）。合计 release 60→约 8–13 次 parts/帧 ✓。
- 语义等价：MotionDoc.parts 输出只依赖 (obj,state,t)+当帧变量；同帧变量固定；child 为 star/ring/flash 帧（无变量层）→ 同 key 同输出 ✓；缓存列表**只读**：appendParticleDraws 仅读 q.icon/tex/sx/sy/opa/bm/angle/label 等并复制到 Draw（Draw 不持有 Part/mesh 引用）→ 不会被下游修改 ✓；异常：parts throw → getOrPut 不落库 + 外层 catch → emptyList（退化与旧一致）✓。
- 内存/性能：每帧一个 HashMap + 每粒子 1 个 key 字符串（小）；省下 parts 的 synchronized 采样 + 列表/Part 分配（release 峰 60→8–13）→ 合理；Draw 仍每帧分配（103 个，未改；可后续池化，P3）。
- 判定：**正确、线程安全、无共享可变数据 ✓**；建议注释“缓存列表只读”（P3）。

## 4. FX Rect 复用（StageRenderer 13852-13853、17466-17474）
- fxSrcRect/fxDstRect 为 StageRenderer 字段，仅 drawFxDrawsCanvas 使用；drawBitmap(bmp, src, dst, paint) 在调用时立即拷贝矩形 → 顺序复用安全 ✓。
- 线程：drawFxDrawsCanvas 调用方 = SkinshipDragFxView.onDraw（69，UI 线程）→ drawSkinshipDragFxSurface(9908)；及 overlay 绘制（14154）→ 均 UI 线程；GL 回退走 drawFxDrawsGl（14910/17478），不用这两个 rect → **无并发** ✓。约束：drawFxDrawsCanvas 必须保持只在 UI 线程（与 canvasPaint 同前提）；建议注释（P3）。
- 量化：release 峰 103 draws/帧 × 2 对象（Rect+RectF）= 206 alloc/帧 → 0；仍 alloc Draw×103（未改）→ 合理。
- 判定：**正确、线程安全（UI 单线程）✓**。

## 5. 证据评估（平板/emulator）
- **已归档可核**（work/flat_impl）：r69_tablet_suits.log（平板 -Suits 15/15 PASS + 15 套互不相同）；r70_tablet_accept_flat.log（平板 flat 7/7 PASS，设备 2000×1200）；xtab_drag.png（平板 2000×1200 拖拽中截图；我目视：人物 flick 姿态 + fuki 气泡，画面正常，无残留/错位）。
- **未找到原始日志**（work/flat_impl 自 04:20 起新增仅 r69/r70/xtab_drag；无 perf/crash 文件）：平板 perf 数字（EX663 基线 idle 15/18；EX666 idle 15/18 max20、2×swipe 15/19 max27、3.5s drag 15/18–19 max19、over32=0；flat live draw 7–8ms；release emitted=60 removed=40 alive=20 hidden=2；flick decay done）与 emulator 旧/新实例数字（36–70ms → 6–8ms/58.8fps/over32=0）**只在 docs/PC_ALIGN §十五**；crash 0 也无归档 crash 文件 → **建议补档**（perf frame 行、设备 MD5 校验输出、crash buffer；可命名 r71_tablet_perf.log / r72_emu_perf.log / r73_crash.log；不改代码）。
- **“EX666 60fps”**：平板 avg 15ms、p95 18–19ms、over32=0 ≈ 60fps，且与 EX663 基线 idle 15/18 持平 → 支持“60fps 且无回归”；Suits 15/15 + accept 7/7 支持功能回归。→ **方向充分；补 perf 原始日志后完全够**。
- **“非 EX665 卡顿”**：平板在用户反馈时仍装 EX663（7fabe1d5…，2026-12-28 11:36；未装 EX664/EX665，据 docs）→ 平板的“卡”非 EX665 引起（采信安装史；我无 adb 无法独立核设备安装时间）；
- **emulator 旧实例慢**：同一份 EX665 全量旧实例（~1.5h/多次安装）36–70ms；重启后同包 idle 6ms/10ms、2×swipe+release 6–7/12、3.5s drag 7–8/13、over32=0、fps 58.8 → **支持“旧实例/宿主资源拖慢、非 EX665 固有帧开销”**（fresh 同包即 60fps）；**根因未定位**（宿主/emulator 状态；EX665 旧 idle 噪声=日志 5 行/s+7 diff 评估+FloatArray 分配，量级微秒，不足以解释 36–70ms；EX666 已消除）→ 记录；建议后续长稳/GC 采样时先冷启并记录宿主负载。
- **小疑点（请 writer 确认，不阻塞）**：release done "hidden=2"：按我 R25 读码，L5(t21)/L3(t30)/L4(t31) 三个 emitter content-end 各应 hiddenLogged++ → 预期 3；请对日志核（可能计数口径/某 emitter 未入 emitters/日志截断）；不影响性能结论。
- **回归**：EX666 仅 4 处小改；flick 数值未改（仅阈值/门控，偏差 ≤0.06°/0.003°）；Fx parts 输出等价；Rect 等价；flick 衰减/切换/空闲专项日志（dtl→0、无 idle 日志）建议随 perf 日志补一条（r65/r66 回归未重跑？Suits 15/15 不含 flick 观感）→ 可选；PC 录屏对拍仍属未闭合（承 R26）。

## 6. 结论 / 建议
- **EX666 可接受（通过）**：正确性/回归/线安全/分配收益均 OK；无 P1/P2 需改代码。
- P3（记录/可选）：① 注释：flick diff out 恒定前提、partCache 只读、drawFxDrawsCanvas 仅 UI 线程；② 补归档 perf 原始日志 + crash 0 + 设备 MD5 校验（emulator 旧/新、平板 EX663/EX666）；③ hidden=2 小疑点核对；④ Draw 对象池化/长稳 GC 测试（长期）；⑤ flick 衰减/空闲专项日志或截图（可选）。
- 明确回答：**平板证据**：功能/回归充分（Suits/accept/截图）；60fps 数字支持但原始 perf 日志缺档（补档后充分）；**非 EX665**：平板（当时 EX663）成立；emulator 为旧实例/宿主态（fresh 同包 60fps），根因未定位。

---

## 7. 追加（2026-12-29 13:25）：writer2 R27 后续核对（证据归档 / hidden=2 / 未改代码）
- 状态：main 现 560bae3（docs: R27 通过+证据归档）；工作树仅 docs/PC_ALIGN.md、短期计划.md 有 M（Lead）；r71_tablet_perf.log、r72_emu_perf.log（24KB）、r73_crash.log、r72_emu_perf.ps1/r72b_emu_perf.ps1、r72_tablet_md5.txt、r73_tablet_crash.txt 已归档；代码/APK 身份未变（full 9411676C / lite BC459A4B）。
- **hidden=2 核对：确认正确（非计数错误），我独立核过**：
  - MotionDoc L980：非循环状态（loopTime<0）且 t>=lastTime → 钳到 lastTime−0.001。swipe_release_effect lastTime=31。
  - L5 空帧 t=21(<31) → t≥21 sample null → hidden#1；L3 空帧 t=30(<31) → hidden#2；**L4 终止空帧正好 t=31=lastTime → t≥31 钳到 30.999 → 仍取到 t=10 的 prt 内容 → 一直 active 到 OneShot 结束 → 不 hidden**。
  - 粒子账：L3 star 生 t0 寿 21 → t≥21 removed 20；L4 环生 t10 寿 23 → t≥33 removed 20；L5 环生 t0、t≥21 被 gate 冻结（不回收）→ alive 20 ⇒ emitted=60 / removed=40 / alive=20 / hidden=2；endT=max(31, 0+21, 0+23, 10+23=33)=33 → done t>34.5（日志 34.73/34.79/34.85/35.03/35.39 均 hidden=2 endT=33 ✓ 平板+emulator 一致）。
  - 视觉“31f 后静默”：ring_2（swipe_effect）数据：L1 止于 t=19；L0 t4 opa128(0.502) → t22 opa0 → **age21（t=31）L0 opa≈0.028、age22（t=32）=0** → L4 环在 t=31 仅 ~2.8% 不透明度、t≥32 不可见 → “31f 后静默”成立 ✓。
  - 若改 hidden=3/严格 t≥lastTime 视作 emitter 缺席：**视觉≈无变化**（t=31 仅 1 帧 ~3% 环，t≥32 已 0）；属日志/回收口径 → 可作为下一批顺手项，不必为本批重建 APK（保住 full/lite MD5 身份）✓。
- **证据归档核对**：
  - r71_tablet_perf.log（3.3KB）：**平板 release/flick 窗口 raw**：frame n=256 avg=15ms p95=19ms max=22–23ms **over32=0**（多条）；flat live draw 6.8–8.3ms；release done hidden=2 endT=33；flick decay done ✓。→ 平板 release/flick 窗口 60fps raw 已档 ✓（**idle/drag 窗口的 15/18、15/18–19 数字仍仅在 PC_ALIGN §十五，r71 未含** → 建议补一截或接受 docs；小缺口）。
  - r72_emu_perf.log（24KB）：emulator fresh + EX666 full；**local=9411676C… 与 device base.apk=9411676c… 一致** ✓；冷启首轮：idle avg 11–12ms p95 24–28ms over32 1–3 fps 49.0–55.5（宿主冷启动偏慢）；**预热 run2：A2 idle avg 7ms p95 16ms over32=0，fps 59.0–59.1/逻辑 60.0–60.1 ✓**；**B2 2×swipe+release：avg 11ms p95 23ms over32=6，fps 51.6/逻辑 60.0**（release 窗口有峰，如实保留）；C2 3.5s drag：avg 12ms p95 23ms over32=0，fps 52.4/逻辑 60.0；flat live draw 5.5–8ms；release done/flick decay done/touch done/content ended 行在；crash=0、app.log FATAL/ANR=0 ✓。
  - r73_crash.log：平板 crash raw（仅 banner，0 行）+ emulator crash raw（空）+ crash=0/FATAL/ANR=0；r72_tablet_md5.txt（local/device 一致）✓。
  - 旧实例 36–70ms 的 raw 未归档（进程已退出，无法复现；仅 §十五 数字）→ 记录。
- **证据评估更新**：
  - **EX666 60fps**：平板（目标设备）release/flick 窗口 raw avg15/p95 19/over32=0 + Suits 15/15 + accept 7/7 → **充分**（idle/drag raw 可补，小缺口）；emulator fresh 预热：idle 严格 60fps（59.0–59.1/over32=0）；**2×swipe+release 窗口 51.6fps/over32=6**（emulator 宿主/CPU 限制；本次与 §十五 的 58.8/over32=0 有宿主/时段差异，writer 已如实保留 raw）→ “EX666 60fps” 应以**平板**为准，emulator 为“基本 60fps、release 窗口有峰”如实记；不影响接受结论（代码改动本身不引入帧成本；emulator 峰为环境/释放粒子成本，fresh 旧/新包未做严格 A/B）。
  - **非 EX665 卡顿**：平板当时 EX663 ✓；emulator 旧实例（36–70ms）→ fresh 同包 idle 59fps → 旧实例/宿主态；本次 fresh 亦见 release 窗口峰（over32=6）→ 更支持“emulator 环境/释放峰”而非 EX665 固有；旧实例 raw 缺档 + 无 emulator EX663 基线 → 仍为“支持、根因未定位”（记录）。
- **P3**：3 条注释（flick diff 恒定前提/partCache 只读/drawFxDrawsCanvas 仅 UI 线程）未改（重建会变 APK MD5；已记 EX665_NOTES，下一批补）→ 接受；flick 衰减/空闲：r72 raw 含 flick down/modeFix/release→flick decay done 且空闲段无 flick track 日志 ✓（我核 r72 有 flick decay done；空闲无 flick track 需看 raw 全量——grep 仅见 decay done 行，未见空闲 flick track → 支持）；PC 录屏对拍仍属未闭合。
- **建议（给 Lead 写 docs）**：PC_ALIGN §十五/R27 的“hidden=2 待 writer 核”→ 改“已核：hidden=2 正确（L4 终止空帧在 t=31=lastTime 被 MotionDoc 非循环钳位到 30.999 → 不 content-end；L3/L5 空帧 t=30/21<31 → hidden；removed=40/alive=20 自洽；L4 环 t=31 仅 ~2.8% 不透明、t≥32 不可见）”；证据列 r71/r72/r73 + r72_tablet_md5；emulator 记“fresh 预热 idle 59.0–59.1fps/over32=0；2×swipe+release 51.6fps/over32=6（宿主/释峰，§十五 记录为 58.8/over32=0 的时段差异）；旧实例 raw 未归档”；平板 release 窗口 raw 已档（r71），idle/drag 数字仅 §十五（可补）；P3 注释/严格 t≥lastTime 截断 → 下一批。
- 结论：**R27 结论不变（EX666 通过/可接受）；hidden=2 已核正确；证据归档后“EX666 平板 60fps”充分；emulator release 窗口峰如实记录**。

## 8. 追加（2026-12-29 13:40）：R27 后续收尾确认
- writer2 收尾（未改代码/docs；docs 归 Lead）：emulator-5554 在线（EX666 full，设备 MD5=9411676c…=local 9411676C…）；**平板 PSXBB21904901164 已离线** → 平板 idle/drag raw 无法补采（r71 仅 release/flick 窗口 over32=0 + Suits/accept；平板 idle/drag 数字仅 §十五）。
- 我的 R27 §7 与 writer2 的 PC_ALIGN §十五 补丁逐条一致（hidden=2 已核正确/R27 §7 独立核；r71/r72/r73 + r72_tablet_md5 归档；emulator 预热 idle 59.0–59.1fps/over32=0、2×swipe+release 51.6fps/over32=4–6（宿主/释峰，如实）；旧实例 raw 未存记录；P3 注释 + 严格 t≥lastTime 截断留下一批）→ 无异议。
- 对“平板 idle/drag raw”：**接受 docs（平板离线）**，但记录残余证据限制（R27 结论不变）：
  1) “EX666 平板 60fps”的 **raw 证据 = r71 的 release/flick 窗口（avg15/p95 19/max22–23 over32=0）+ Suits 15/15 + accept 7/7 + xtab_drag.png**；平板 **idle/drag 数字与 EX663 基线 15/18 仍为 docs/Lead 实测口径（无 raw 归档）** → 结论“平板 60fps 且相对 EX663 无回归”为**充分但非全窗口 raw**；平板重新上线时可补 r71b_tablet_idle_drag.log（脚本改 -s PSXBB21904901164）→ 记录/可选。
  2) emulator 在线可复用（如需 >32ms 帧/GC 细节或 release 峰归因可再采；非必须）。
- 下一批建议（记录，均不阻塞 EX666/EX665）：strict t≥lastTime 截断（hidden=3；视觉≈无变化；L4 环 t31≈2.8%、t32=0）；3 条注释（flick diff 恒定前提/partCache 只读/drawFxDrawsCanvas 仅 UI 线程）；Draw 池化/长稳 GC（长期）；PC 录屏逐帧对拍（flck/粒子/口型）；flick 观感/专项日志（可选）。
- 结论：**EX666 通过/可接受；R27 收尾完成，无新增代码改动；docs 由 Lead 按 §十五 补丁 + R27 §7/§8 更新即可。**
