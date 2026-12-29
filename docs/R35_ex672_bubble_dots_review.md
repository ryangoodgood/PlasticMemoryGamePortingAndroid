# R35 复核/验收：EX672 对话框气泡 = 原 0017 + PC 交错点阵（用户 PC 实机截图独立核 + WIP 复核）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 01:15–02:45；对象：temp/ex672-fix 工作树 WIP（HEAD e7ec33c；M MainActivity + StageRenderer +140−36 未提交；writer 01:17 编辑；尚无 r84 证据）；证据：用户 PC 截图 work/flat_impl/pc_bubble_user.png（1087×249）/ pc_bubble_user_2x.png；writer 分析图（fukidashi_pc_0017.png、_fuki_0017_contrast4x.png、stagger_preview_263/2083.png、stagger_compare_pc.png）；我 PIL 独立探针（tex#001 0017、PC 截图点阵、ExConsole 源码）。

## ① 用户 PC 截图独立核（确认 Lead 量化 + 修正/补充）
- PC 显示尺度：气泡壳宽 screen ≈1076 px（x 4..1080）/ 407 = 2.644× → PC 全屏 2560×1440（1440/544=2.647）✓；非 960×544 1:1（R33 的“PC 默认 1:1”仅指窗口模式；用户实机为 1440p 全屏 2.647×；仍不影响结论：PC 上点阵是引擎额外画的，不是 0017）。
- 点阵实测（pc_bubble_user.png，我探针）：
  - 行距 dy = 10.5–10.8 screen px → stage dy≈4.0（10.6/2.644）✓；
  - 同行 dx = 21.0–21.6 screen → stage dx≈8.0–8.2 ✓；
  - 相邻行错位 ≈ 10.7 screen → stage stagger≈4.0（半格）✓；
  - 点足迹：簇 ~4 px screen（亮区 4×4–5×5）→ stage ≈1.5–1.9 px → 半径 r≈0.75–1.0 stage px ✓（Lead r≈1 px）；
  - 强度：干净区点中心比底色暗中位 6.6 / p90 10.5 / 样本 7–12 灰阶（个别 17 为文字/边缘误检）；RGB 中心暗化 R6.7/G6.4/B6.4 → 中性黑点（非彩色）；alpha ≈ 0.03–0.045（11/255≈0.0431 与之吻合）✓（Lead 8–10 灰阶/alpha≈0.045 合理；随底亮度 6–12）✓；
  - 覆盖：点阵行从气泡顶区到接近底边、列从 x≈18 到 ~1060，整壳内部全覆盖；文字带内仍有 136 个点簇（字符间/上/下）→ 点阵在文字之下（文字压在上面）；壳外（场景）无点 → 点被壳/Console 矩形限制 ✓；
  - 与 0017 两行关系：0017 稀疏行 stage y≈61–63 与 93–95 → screen（按壳映射）约 y≈187 与 ~249 之后（用户裁切 249 高，底行被裁）；row y≈187 处 x≈123+84.6k 与 0017 稀疏 x=45+32k 相位一致（45→screen≈123）；即 PC = 0017 自带两点行 + 密交错点阵叠加（两点行对比仅 1.5–3 级，在密点阵+2.64× 下很淡；视觉由密点阵主导）。
- 0017 自身核（PIL）：无密交错点阵（对 dx8/dy4/stagger4、dx8/dy4/stagger0、dx10/dy5 等相位统计对比仅 ~5.4–6.5 级且由渐变主导，无格点相位调制）；确实只有两行稀疏点（y≈61–63：x=45+32k 共 11 点，比邻暗 ~1.5 级；y≈93–95：~2.5–3.0 级）→ 与 _fuki_0017_contrast4x.png 目视一致（两行点+渐变带，无密格）；0017 内部 RGB≈235–242、alpha=255（不透明浅灰；透明观感来自 207/255 叠加）→ 密点阵不在 0017。
- 来源确认（ExConsole/Console 推断成立）：override.nut 14344：class this.ExConsole extends ::Console；构造仅 ::Console.constructor(owner, data, rect.w, rect.h) + font/color/space/coord（14350-14380）——ExConsole 只配文字/字体/颜色/位置，点阵/窗体背景由引擎原生 ::Console 绘制（script_src 中无任何 dot 绘制代码；::Console 是原生类）；Console 的 rect/pos 来自 motFuki 的 レイヤ1 shape（12578-12594：_getter=getLayerGetter("レイヤ1"); shape.type==3 → _rect=w/h, _pos=left/top；レイヤ1 帧：coord [0,18,0]、zx 23、zy 4、mask 98；type1 area 层）→ ExConsole 窗口（含密点阵背景）覆盖气泡文本区/整壳内部 → PC 视觉 = 0017（形状/渐变/阴影/两行稀疏点 + 207）+ ExConsole 密交错点阵（黑、alpha≈0.043、dx8/dy4/stagger4/r≈1）+ ExConsole 文字（0xFF303030，独立、不透明）→ 点阵不受 207 影响（在 0017 之上另画）；文字在最上。
- 结论：Lead 量化基本正确（dx=8、dy=4、stagger=4、r≈1、alpha≈0.045、整壳覆盖；黑点；点下文字上面）；补充：PC 尺寸 2.644×（1440p 全屏）而非 1:1；实测暗化 6–12 级（随底亮度）；0017 两行仍在（稀疏、被密点阵+放大压淡）；密点阵=ExConsole/::Console 窗体背景（非 0017、非烘焙）；因此 EX672 方案（原 0017 + 合成交错点阵 overlay）=正确建模 PC。

## ② writer EX672 WIP 复核（temp/ex672-fix；未提交；+140−36）
- 设计（MA/SR）：fukidotsMode = dbgInt("fukidots", 1)；默认 1 = 原 0017 + PC 交错点阵；0=纯原图（无点）；2=旧 2 行烘焙 1x；3=旧 2 行烘焙 2x；--ei fukibake2x 1 仅 mode 2 配合（mode 3 自带 2x）。setFukiDotsMode 同时设 fukiDotsOn= mode≥2、fukiStaggerOn= mode==1。
- 点阵（fukiStaggerShell）：407×115 RGBA overlay：行 y=4+4r；偶行 x=8c、奇行 x=4+8c（半格交错）；r=1.0 + 0.5 AA；alpha = 11/255 × 圆覆盖 × (0017 alpha/255) → 仅壳内（alpha 遮罩）；纯黑；缓存（fukiBakeCache key @stagger）；日志 fukistagger：dx/dy/stagger/r/y0/alpha/dots/cols/rows/px/avgA/maxA/bakeMs。
- 绘制（drawFukiShellCanvas）：mode 0 → 原路径（原 0017，207/255）；mode 1 → 先原 0017（drawMotionPartsCanvas，207/255）→ 再 overlay（drawFukiShellBitmap，alpha=p.opa，不乘 207）；mode 2/3 → 旧烘焙图替代 0017（失败回退原图），无 overlay；其它 part 照旧；文字仍由 drawFukiCanvas 在壳之后画（上层）✓；clip/rotate/flip/ox/oy/sx/sy 变换与壳一致 ✓；show/hide 淡入淡出：overlay alpha 随 p.opa（与壳同步缩放/淡出）✓；核对：overlay 在壳后/文字前 ✓；壳内遮罩 ✓；show/hide 跟随 ✓；alpha 不乘 207 ✓（PC 点在 207 壳之上独立）。
- 合理性：overlay 黑 alpha=0.043 叠在“0017@207 底”上：点暗化 ≈ 0.043 × 底亮(≈200–230) ≈ 8.6–9.9 级 ✓ 与 PC 实测 6–12 一致；平板 2.083× 双线性下 2×2 级点 → 屏幕 ~4 px 点、中心暗 ~9 级（PC 2.644× ~5 px 点）→ 观感匹配 ✓（stagger_compare_pc 目视 writer 预览 vs PC 很接近）。
- 小项/记录（不阻塞）：
  1) 相位：WIP x 相位 0/4、Y0=4（相对 icon 顶）；PC 相对壳的绝对相位无法从裁切图精确反推（差 ≤半格 4 stage px 视觉不可辨）→ 记录/C 可对比 crop 微调（若 crop 对比显偏移则调 Y0/X 相位）。
  2) 尾角（tail）区域：WIP 按 0017 alpha 遮罩 → 尾角也带点；PC Console 矩形可能不含尾角（レイヤ1 coord[0,18]）→ 顶行/尾角点数可能多 1–2 行；PC 截图上缘被裁难以判定 → 记录/可选：叠加 y≥体顶（或按 console rect）；不阻塞（目视整壳点阵为主）。
  3) 2x overlay：当前 overlay 1x 位图经 2.083× 双线性 → 点略软；PC 为实时点阵更锐；如需更锐可另烘 2× overlay（可选，非必须）。
  4) 记录映射更新：fukidots 0=纯原图（无点）/1=原+交错点阵（默认）/2=旧烘焙 1x/3=旧烘焙 2x；fukibake2x 仅 mode2 配合；GL 回退（uioverlay 0）=原 0017 无点（记录）；用户“还是用原图吧”=不要烘焙增强 → EX672 默认不再烘焙（保留原 0017 + PC 真实密点阵）；若要完全无点（纯 0017）可 --ei fukidots 0。
  5) EX671→EX672 默认变化需在 notes/docs 说明（用户可见：气泡从“平滑无点”变为“原图+PC 密点阵”）；给用户解释见 §③。
- WIP 判定：实现正确、参数与 PC 实测吻合、风险低；待 commit + r84 实测（默认/0/2/3、crop 对比、show/hide、accept/crash）后签收。

## ③ 给用户的解释（Lead 可引用）
- PC 气泡的真实构成：0017 原图（形状/渐变/阴影/自带两行细点，207/255）+ 引擎文本窗 ExConsole 自带的“交错小点阵”背景（黑点，约 8–10 灰阶、缩放后间隔约 21×10.5 屏幕 px、交错半格）+ 深灰文字（0xFF303030）；密点阵是 PC 引擎（Console）画的，不是 0017 里有的。
- 之前两版的问题：EX668 烘焙 = 只把 0017 自带两点行加粗（方向不对，用户看到“不均匀色块/不像原图”）；EX671 纯原图 = 去掉烘焙后 0017 只有很淡的两行点 → 手机上几乎看不到点，而 PC 真正显眼的是那层密交错点阵（我们一直没画）。
- EX672 = 原 0017（不再烘焙增强）+ 补上 PC 那层密交错点阵（位置/间距/错位/点大小/强度按用户 PC 实机截图量取：stage dx=8、dy=4、错位 4、半径≈1、黑 alpha≈0.043；只画在气泡壳内、在文字下面）。默认即此；想要“完全纯 0017（无任何点）”可 --ei fukidots 0（调试）。
## ④ R35 验收（平板 r84；commit 后）
1) 默认（无 fukidots extra，fukivoice pme_001 + tap head +650ms）：fukistagger 日志出现（dx=8 dy=4 stagger=4 r=1.0 alpha=0.0431 dots/cols/rows/px/avgA/maxA/bakeMs）；无双行烘焙 fukibake 日志；气泡=原 0017 + 密交错点阵。
2) crop 对照 PC（关键）：同 UI（pme_001 气泡）抓 tablet 气泡区域；与 pc_bubble_user.png 做同尺度并排图（PC 2.644× → 平板 2.083×；可将 PC 缩到平板尺度 ×0.788 或平板放大 ×1.269；或两者统一到 stage 407 宽/1070 宽）：目视点密度/间距/错位/点大小/强度一致；点覆盖整壳（上/中/下/左/右；尾角记录）；文字“嗯嗯”在点上（浅紫 0.61/0.61/0.94 不变）；壳渐变/阴影/边缘/207 不变。
3) 量化（可选但建议）：crop 上跑同款探针（行距≈8.3 屏 px@2.083×、同行距≈16.7、错位≈8.3、点中心暗化 ≈7–11 级、RGB 中性）；对比 PC 数值（10.6/21.4/10.7 screen@2.644× → 归一化到 stage：4/8/4）。
4) show/hide：fuki 出现/淡入与隐藏/淡出期间各抓 2–3 帧：点随壳同步淡入淡出/缩放，hide 后无点残留；fukidots 0 → 无点（crop 平滑=EX671 观感）；2/3 → 旧烘焙 A/B 仍可用（fukibake 日志）；GL 回退（uioverlay 0）→ 原 0017 无点（记录）。
5) 性能：首帧 fukistagger bakeMs（估 <10ms；日志）+ 无 over32 新增；缓存命中后无开销；accept 7/7、crash 0B；recents clean。
6) notes：EX672 节（PC 实机截图核数、ExConsole 机制、fukidots 0/1/2/3 映射、默认变化、tail/相位/2x 记录、用户解释、emulator 未复测）；docs 合并。
- 当前：WIP 未提交（01:17）；我 WIP 复核=通过（待 commit+r84 证据）；之后补签 R35 终签。


---

## 附：R35 终签（commit 7f20b12；2026-12-30 04:35）—— 通过；可合并 main

- 对象：temp/ex672-fix **7f20b12**（父 e7ec33c；MainActivity + StageRenderer **+140−36**；未 amend；工作树干净）；debug lite **BA1770BA00EB1335F39B24E8821E1822 / 442,093,495**（tablet 已装 MD5 一致；证据=新包，log local=BA1770BA…=device）；证据：log_r84_stagger、log_r84b_showhide、r84_default_stagger(+crop)、r84_dots0(+crop)、r84_bake1/bake2(+crop)、r84_compare_pc_tablet、r84_regions、r84_bubble_crop、r84_show330/hide_mid/hide_done crop、r84_probe*.txt、r84_accept.log（7/7）、r84_crash.log（0B）；EX668_NOTES EX672 节。
- 代码核对（通过）：MA fukidotsMode 默认 1（0 纯原图/1 原+交错点阵默认/2 旧烘焙1x/3 旧烘焙2x；fukibake2x 仅 mode2 配合）；SR：fukiStaggerShell（407×115；行 y=4+4r、偶 x=8c/奇 x=4+8c、r=1.0+0.5AA、alpha=11/255×cov×(0017 alpha) 只壳内、纯黑、缓存、log fukistagger）；drawFukiShellCanvas：mode0 原路径；mode1 先原 0017@207 → overlay（alpha=p.opa 不乘 207）→ 文字后画；mode2/3 旧烘焙替代；clip/rotate/flip/rect/scale/show-hide 同壳；其它 part 照旧。
- 实测核对（通过）：
  - 默认：fukistagger 日志（dx=8 dy=4 stagger=4 r=1.0 y0=4 alpha=0.0431 dots=1130 cols=51 rows=28 px=4488 avgA=8 maxA=9 bakeMs=14–17），无 fukibake；r84_default_stagger_crop 目视：整壳密集交错点阵（上/中/下/左/右/文字下方），文字浅紫在上，圆角/渐变/阴影/207 保留 ✓。
  - fukidots 0：无 fukistagger/fukibake，纯原 0017 平滑 ✓；2：fukibake 1x dotsPx=371 bakeMs=26，无 fukistagger ✓；3：fukibake 2x out=814×230 bakeMs=28 ✓。
  - **PC 对照（r84_compare_pc_tablet.png 我目视）**：PC 气泡按平板宽度缩放 0.788× 并排 → 点阵密度/交错/点大小/深浅接近（PC 2.644× 点 ~5px vs 平板 2.083× 点 ~4px）✓；r84_regions 目视：top-left/top-mid/mid/bottom-mid/tail-right 全壳覆盖、无局部块/矩形边界、圆角外无点 ✓。
  - **我独立探针（r84_default_stagger.png 气泡区）**：行距 ≈8.0–8.5 设备 px → stage ≈3.84–4.08（≈4 ✓）；同行 dx ≈16.1–17.0 → stage ≈8.0 ✓；相邻行相位差 ≈8 px=半格 → **stagger≈4 stage** ✓（writer 早期 probe “stagger diff=1px” 是首列边缘伪值；终版按内部列 ~8px=半格已更正）；点中心暗化中位 7.0/p90 7.7（PC 6.6/10.5）→ 7–10 级 ✓；**RGB 暗化 R11.8/G11.7/B12.4 中性**（纯黑点；writer 早期 R/G 异常为 patch 混底色伪值，终版“各通道同降 6–7 级”已更正）✓；覆盖 rows 180/180、cols 759/851（缺=圆角/边缘外）✓；bubble bbox 851×180 设备=407×86 stage（0017 sy≈0.75 数据缩放；overlay 同变换）✓。
  - show/hide：r84_show330_crop（show 中 p.opa<1 点随壳淡入）✓；r84_hide_mid_crop（hide 中同淡）✓；r84_hide_done_crop（hide 完纯场景无残留）✓。
  - 回归：r84_accept 7/7 PASS；r84_crash 0B；recents clean ✓；notes EX672 节齐（根因/建模/参数/模式/实测/对照/差异/默认变化）✓。
- 记录/已知差异（docs/给用户）：PC Console rect 绝对相位不可精确反推（相对壳 ≤半格；PC 上缘被裁/Console rect 或从 y≈18 起 → 本实现按 0017 alpha 遮罩，尾角/顶行可能多 1–2 行点；如 crop 对比显多可收 y≥体顶，非阻塞）；overlay 1x（平板 2.083× 点略软；可选 2x overlay）；GL 回退（uioverlay 0）=原 0017 无点；EX671→EX672 默认变化（0 纯原图/1 原+点阵默认/2/3 旧烘焙）；emulator 未复测（tablet 证据）；承 R31–R34 其余未闭合。
- **给用户解释（定稿，Lead 可引用）**：PC 气泡 = 0017 原图（形状/渐变/阴影/自带两行很淡的细点，207/255）+ PC 引擎文本窗（ExConsole/Console）自带的**密交错小点阵**（黑点、约 8–10 灰阶、缩放后间隔约 21×10.5 屏幕 px、相邻行错开半格）+ 不透明深灰文字；密点阵不是 0017 里的（0017 只有两行很淡的点）。EX668 烘焙=只把 0017 两点行加粗→“不均匀/不像原图”；EX671 纯原图=手机上只剩很淡两点、PC 真正显眼的密点阵没画→“还是不一样”；EX672=原 0017（不烘焙）+ 按用户 PC 截图量取补上密交错点阵（dx=8/dy=4/错位 4/半径≈1/黑 alpha≈0.043，只在壳内、文字下面）→ 默认即 PC 观感；想要完全纯 0017（无点）可 --ei fukidots 0。
- **最终判定：EX672（7f20b12；debug lite BA1770BA00EB1335F39B24E8821E1822 / 442,093,495）—— 通过；可合并 main（附记录）。** R35 正文+附为完整审查链。
