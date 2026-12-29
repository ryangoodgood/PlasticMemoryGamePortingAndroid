# R36 复核/规格：EX673 长按四散光环被中心光环遮住 + PC 中心光环青色解释（PC 层序/加法模型 + flat 根因 + fix 方案/验收）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 01:45–04:30；基线：main @ 1330cde（EX672 收尾；EX673 WIP 未开始，工作树干净）；PC 源（已核）：override.nut 11155-11310（checkInputTouch）、11686-11750（motEff/motSwEff/motFuki 创建与 priority）、pm_skinship.json（touch_effect/swipe_effect/swipe_release_effect 层数据）、tex#001 图标像素（我 PIL 提取 0060/0081–0086）；flat 源：FxRuntime.kt（frame 合并/startRelease/appendParticleDraws order）、StageRenderer.kt（overlay 顺序 14398-14448、drawFxDrawsCanvas 14260-14292、drag surface 9899-9908）、SkinshipDragFxView.kt（SurfaceView/EX254）、MainActivity.kt（视图添加 8820-8872、hold/petting/kick/release 调用）、MotionDoc/R25/R21 记录。
- 结论：① 根因=三处叠加：(a) 拖尾（swipe_effect 六色环）画在独立 SurfaceView（EX254），其 surface 默认在 window 内容层之下 → UiOverlay 上的 touch_effect 中心环/其它 overlay 内容盖在拖尾之上（PC：motSwEff(8) > motEff(6) → 拖尾在中心环之上）；(b) FxRuntime.frame 把 release 与 touch 按 order 交错 [rel0,touch0,rel1,touch1,rel2,touch2,rel3,touch3,rel4,rel5]（稳定排序 release 先、touch 后）→ 同 order 时 touch 在 release 之上（PC：motSwEff 整组(8)在 motEff(6) 之上）；release 的 rainbow（rel4/5）仍在最上，所以“四散 rainbow 被中心遮”只在 trail 拖尾/四散环 或 release L0–L2 中心环被 touch 0060 覆盖 的意义上成立；(c) overlay 上 PorterDuff.ADD 累加 alpha（L0 normal a + L1/L2 ADD a → alpha=min(1,3a)≥1 at a≥1/3）→ 中心环/中心环区变不透明实心圆盘（青/白），既盖住下方（拖尾 surface/场景/角色）又丢失 PC 的“加法透出场景”语义。② PC 中心青不是原图：0060 原图=蓝+白（mean 171,211,246；彩色部分 126,182,239；无青）；touch_effect = L0 0060 normal 160 + L1/L2 同一 0060 图标 bm17 ADD 160 → 3×0060 加法：G/B 先饱和、R 落后 → 环边缘 a≈0.3–0.45 呈青 (199,241,255)/(247,255,255)；原图无青，青=加法叠出来的。

## ① PC 层序与输入/特效口径（已核）
- 对象/优先级（live SkinshipFunction）：motFuki(4, fukidashi 11722) < motEff(6, touch_effect 11740) < motSwEff(8, swipe_effect 11747) < motExitBtn/close(12, 11762)；面板层=6（R25 记录）。
- 输入（checkInputTouch 11155-11310）：
  - DOWN：motEff.play("touch_effect",1)+visible+coord（touch_effect 41f；L0 0060 opa160 normal；L1 0060 bm17 opa160；L2 0060 bm17 opa160；L3 星屑 type4 opa48）。
  - 按住/拖动（touchName != null，getTouching）：areaKeepCt 累加；posSampler.modeFix 后：motSwEff.play("swipe_effect",1)+visible（11237-11241）→ 不移动的长按也会起拖尾（swipe_effect：レイヤ2/レイヤ4 type4 → ring_2..k 六色小环（0081..0086 轮转/随机），每 1.5f 发射、v1.5、z0.3–0.8、23f；=用户“四散光环”）。areaKeepCt≥300（5s）→ _kickReaction=true；modeFix 分支：lotReaction(1)+swipeDeg=[]+motSwEff.play("swipe_release_effect")（11243-11250；替换 swipe_effect=拖尾 emitter 失效→旧拖尾立即不画）；UP 同区 modeFix 且 !isReaction → lotReaction(1)+swipe_release_effect（11256-11270）。
  - 所以 PC：长按/拖动全程：拖尾（motSwEff 8）在 touch 中心环（motEff 6）之上；kick/release 后：release 效果（motSwEff 8）也在 touch 之上；fuki(4) 在 touch 之下；close(12) 在 swEff 之上。
- swipe_release_effect（31f；priority [5,4,3,2,1,0] → 0 最里 5 最前）：L0 0060 normal opa160；L1 0082 bm17 ADD opa160（0082 紫 mean 184,105,248）；L2 0081 bm17 ADD opa160（0081 蓝 103,176,248）；L3 星屑（レイヤ1 type4 opa48）；L4/L5 rainbow_circle（六色环 0081 蓝/0082 紫/0083 粉/0084 橙/0085 绿/0086 青绿；t10/t? 起 20 颗/层）。→ “中心光环”=L0/L1/L2 大环（集合色=0060+0082+0081 加法）；“四散光环”=L4/L5 六色小环（以及长按期拖尾的六色小环）。
- flat 现状（根因）：
  1) 拖尾 surface 在 overlay 之下：MainActivity 8820-8872：先 add UiOverlay（bringToFront）→ 后 add SkinshipDragFxView（SurfaceView，EX254，bringToFront）；SurfaceView 的 surface 默认位于 window 内容层（普通 View：overlay/WebView）之下 → overlay 上绘制的 fxDraws（touch/release）、fuki、close 等都在拖尾之上；SkinshipDragFxView.drawOnce → drawSkinshipDragFxSurface → drawFxDrawsCanvas（dragDraws，在独立 surface）。→ 长按/拖动：touch 中心环（overlay）盖住拖尾（surface），与 PC swEff(8)>eff(6) 相反 ✓ 用户所见根因。
  2) 帧合并交错：FxRuntime.frame()：release 先 eval 加入 out，touch 后加入；out.sortBy { it.order }（稳定）→ [rel0, touch0, rel1, touch1, rel2, touch2, rel3, touch3, rel4, rel5]；同 order touch 压 release → release 的 L0/L1/L2 中心环在 touch 中心环之下（PC 整组 release 在 touch 之上）；rainbow(4/5) 仍在最上。
  3) ADD 语义：drawFxDrawsCanvas：blendFor(p)==17 → xferAdd=PorterDuff.Mode.ADD（对透明 overlay Canvas）。L0 normal(a) → premul rgb=C0*a, alpha=a；L1 ADD → rgb+=C1*a, alpha+=a；L2 ADD → rgb+=C2*a, alpha+=a → 最终 premul rgb=ΣC_i*a、alpha=min(1,Σa)；a=opa160/255×图标 alpha：图标主体 alpha≈1 → a≈0.627 → Σ=1.88→alpha=1 不透明；颜色 unpremul=ΣC_i（clamp）→ touch: 3×0060≈(512,632,737)→clamp 白→实际受 icon alpha；flat 计算示例（a=0.35/0.45，S=30）：touch=(179,221,255)α=1 / (230,255,255)α=1；release=(160,172,255)α=1 / (206,221,255)α=1 → 色相接近青/蓝紫，但全部不透明（PC：S+ΣC_i a 无 alpha → 场景透出、发光）。→ (c) 不透明覆盖（也盖住拖尾/场景）+ 与 PC 加法差异。
- ② PC 颜色计算（PIL 图标像素 + SRC_ALPHA,ONE 模型；S=30 暗底）：
  - 图标：0060 mean(171,211,246)/彩色(126,182,239)=蓝白；0081 蓝(103,176,248)；0082 紫(184,105,248)；0083 粉(249,104,177)；0084 橙(250,182,103)；0085 绿(174,251,104)；0086 青绿(104,251,181)。
  - touch（0060+0060+0060 加法）：3×0060=(512,632,737)→比值 R:G:B=0.69:0.86:1（彩色部分 0.53:0.76:1）；a=0.35 → (199,241,255)；a=0.45 → (247,255,255)；a≥0.55 → (255,255,255)。→ 环边缘/中 alpha=青（R<G≈B），中心/高 alpha 近白 ✓ 用户“PC 中心光环青色”。
  - release 中心环（0060+0082+0081）：和=(511,534,751)→ R:G:B≈0.68:0.71:1；a=0.35 → (180,191,255)；a=0.45 → (222,238,255) → 蓝紫/淡青蓝；rainbow 六色即原图六色（含 0086 青绿；原图唯一带青=0086）。
  - 原图 0060 无青（蓝+白）✓；青=加法叠出。
- R25/R21 记录需更新：
  - R25 P2-②“z 序微差：flat overlay 顺序…fxDraws” → 升级为可见遮挡根因：拖尾 surface 在 overlay 下（swEff 应在 eff 上）+ release/touch 交错（touch 压 release 同 order）+ ADD 不透明；R25 的“fuki(4)<eff(6)<swEff(8)<close(12)”中 flat 实际：fuki < touch/release（overlay）但 trail 在 overlay 下；close 仍在 fx 下（PC close 12 在 swEff 上，flat 未做，记录）。
  - R25 P3-1“color 缺省 0.5 灰待核”：由 PC 青色反推 +=图标本色（color=white 乘）（若 0.5 灰，3×0060 变 2×0060，a=0.4 → (155,187,215) 偏蓝不青）→ flat 按白 1.0 正确；更新记录。
  - R21 bm17→ONE/ONE：按 Lead/PC 真加法 SRC_ALPHA,ONE 计算（src=C*a）；若引擎 ONE/ONE 且 src 已预乘则等价；记录（PC 录屏/eluna 待核，保留）。
  - EX665/R25“drag 独立 surface/overlay 近似”记录：EX254 拖尾 surface 的 z 层缺陷（在 overlay 下）需更正。
## ② fix 方案（建议）
- P1 层序（必须）：
  - (a) 拖尾在 touch 中心环之上（=PC swEff 8 > eff 6）：二选一：① 拖尾改在 UiOverlay 上画（onDraw 里 fxDraws 之后 drawFxDrawsCanvas(c, fxRt.dragDraws())；拖动期间 invalidate overlay；独立 surface 保留可开关/fallback）；② 最小改动：SkinshipDragFxView.setZOrderOnTop(true)（surface 在 window 之上 → 拖尾在 overlay/fx/fuki/close 之上；PC close(12)>swEff(8) 的小差需记录；注意 WebView 回退/黑色透明与 bringToFront 行为，需实测）。推荐 ①（层序可控，可与 release 分组统一）；若性能顾虑（overlay 重绘：静态层缓存仍在→仅多贴缓存+~35 draws；拖动期 invalidate）按实测帧率决定。
  - (b) release 组整体在 touch 组之上：FxRuntime.frame 输出带 group（touch=0/release=1，或两组 list）；StageRenderer 按 (group, order) 排：touch0..3 → release0..5（PC eff(6)<swEff(8)）；不再交错；若 trail 也在 overlay：顺序 touch → release →（release 活跃时 trail 已清=R25 P2① 已实现 startRelease drag=null）→ trail 单独在 touch 之上（release 活跃时无 trail）。
  - (c) 可选（贴 PC close 12 在 swEff 8 上）：把 close ring/btn/text 移到 fxDraws 之后（PC 完整顺序：fuki(4) → eff(6) → swEff(8) → close(12)）；若怕影响 EX665 已接受观感可记录/后续。建议本轮做（改动小、顺序更准）。
- P2 ADD 语义（建议本轮做最小近似）：
  - 目标：中心/释放环呈加法色（青/蓝紫）但不实心不透明、场景/拖尾仍透出；PC 精确 = S+ΣC_i a_i（overlay 无法对场景做真加法——SurfaceFlinger 普通合成 SRC_OVER）。
  - 推荐最小近似：分组预合成 + 封顶 alpha：对同一 effect 的 normal+ADD 层先在离屏/临时 layer 按 PC 顺序合成出 premul RGB=ΣC_i a_i；组 alpha 取 A=1−Π(1−a_i) 或 max(a_i) 或 clamp(Σa, ≤上限 如 0.8)（三者取实测最像 PC 的；避免 Σ→1）；再以 SRC_OVER 贴到 overlay → 结果为 S*(1−A)+ΣC_i a_i：暗场景下 ≈ PC（S 小）；亮场景略暗于 PC（记录）；不再出现 alpha=1 实心圆盘；颜色保持青/蓝紫。
  - 备选：ADD 层每层 paint.alpha 按层数分摊（a/3）→ 不饱和但颜色变暗（ΣC_i*a/3=平均色×a）→ 不如分组预合成；不推荐。
  - 彻底（可选/后续）：flat 模式官方 FX 走 GL 真加法（GL_SRC_ALPHA,ONE，画在角色之后；层序 fuki/close 需一并处理）——复杂，记录为后续；WebView 回退保持 overlay 近似。
  - 记录：overlay 近似与 PC 真加法差异（S 系数 (1−A)）；R25 P2-②/P3-1/R21 记录更新。
## ③ 给用户的解释（PC 中心光环为什么是青色 / 原图没有青）
- 原图 0060 是蓝+白的浅蓝环（均值 RGB 171,211,246；彩色部分 126,182,239），没有任何青色像素。
- PC 的 touch_effect（中心光环）把同一个 0060 图标叠了 3 层：第 1 层普通混合（opa160），第 2、3 层是加法混合（bm17，opa160）；加法是逐通道相加：3 份浅蓝 → R 分量最低（200 左右）先不饱和，G/B（230/251）先顶到 255 → 环边缘呈青色（如 (199,241,255)），越往环中心/alpha 越高就越接近白（(247,255,255)）。
- 所以：青色=加法叠加+高光饱和出来的，不是原图颜色；PC 长按/松手的“四散光环”（六色小环 0081..0086：蓝/紫/粉/橙/绿/青绿）与中心环混在一起时，中心青环就是 3×0060 加法效果；release 的中心环是 0060+0082(紫)+0081(蓝) 加法 → 蓝紫。
- 手机版当前用 Canvas ADD 叠在透明 overlay：颜色算出来接近（青/蓝紫），但 alpha 会累加到 1（实心不透明）→ 既盖住拖尾/场景、又不像 PC 那样“发光叠加”；再叠加拖尾在 overlay 下面的层序问题 → 长按时四散拖尾被中心青环盖住。修：层序（touch→release/trail→close）+ ADD 分组封顶 alpha（或后续 GL 真加法）。
## ④ 验收（writer r85；commit 后）
1) 长按（hold 1–2s，不移动）：抓帧：中心青环（0060 加法）之上能看到六色拖尾小环（不被中心环盖）；PC 对照：swEff(8)>eff(6)；无“实心不透明青圆盘”（中心环区域应能透出下方拖尾/角色/场景；alpha 采样/目视）；同时日志 drag 活跃/overlay 重绘正常。
2) tap-release（DOWN+UP 同区 modeFix，<41f）：touch+release 同时：release 的 0060+0082+0081 中心环在 touch 0060 中心环之上、rainbow 六色环最上；无交错（日志/探针可从绘制列表顺序或抓帧频闪验证）。
3) press-drag-release：拖动中拖尾在中心之上；release 后旧拖尾清（R25 P2① 已实现）+ release 环/六色环；kick（hold 5s）：release 环+六色（touch 已结束）。
4) 颜色采样（抓帧）：中心环青 R<G≈B（近 PC (199,241,255)–(247,255,255) 区间，允许场景差）；release 中心环蓝紫；六色环颜色=原图六色；无“白盘/实心”；alpha 封顶后中心环区域背景可见（透出）。
5) 层序回归：fuki 气泡仍在 touch/release 之下（PC fuki 4<eff 6）；close 若上移：FX 不再盖 close；rainbow 仍最上；legacy（fxOfficial 0）路径不变；拖尾帧率（drag/petting 时 over32/帧率）不退化；accept 7/7、crash 0B；recents clean；notes（R25/R21 更正、PC 颜色模型、用户解释、emulator 未复测）。
- 当前：WIP 未开始（main @ 1330cde）；R36=规格/PC 口径/根因/方案；WIP/commit 后我复核签收。


---

## 附：R36 终签（commit 1800379；2026-12-30 05:45）—— 通过；可合并 main（附记录）；无需修

- 对象：temp/ex673-fix 1800379（父 1330cde；FxRuntime +23、StageRenderer +57/−33 合计 +80−33；未 amend；工作树干净）；debug lite 009602AF9A8C0F267EE014E254CC978C / 442,095,225（log_r85_after local=009602AF… device=009602af… = 新包 ✓；注：log_r85_after 标题括号 (7DE66CA9) 为旧标签，实际 local/device=009602AF，非构建不一致）；证据：log_r85_before（BA1770BA 旧包）、log_r85_after/rel/color、r85_before_overlap、r85_before_rel4、r85_after_overlap、r85_after_tap、r85_tap_body_t2/crop、r85_rel_t2/t6/t12、r85_gl_tap_body_t2、r85_hold_release/kick_*、r85_accept.log（7/7）、r85_crash.log（0B）；EX668_NOTES EX673 节（L136-153）。
- **R36 正文更正（重要）**：R36 §① 根因 (a)“拖尾 SurfaceView 在 window 内容层之下被 overlay 盖”**不成立**——SkinshipDragFxView.kt:37 已有 setZOrderOnTop(true)（EX254；MA 7646/8839）→ 拖尾 surface 在 window 最上，全程不被 overlay/fx 盖；我 R36 的 (a) 判断错误，已在 notes 由 writer 记录（L140）并在此更正。**用户①“长按四散被中心遮”的真实根因 = (b) release/touch 交错 + (c) ADD alpha 不透明**：旧 frame：release 先求值+touch 后求值 → 稳定排序后 [rel0,touch0,…,rel3,touch3,rel4,rel5] → 同 order touch 压 release（release 的 0082/0081/0060 散环在 touch 中心环之下）；且 overlay ADD 使 L0 normal + L1/L2 ADD 的 alpha 累加到 1（a≥1/3）→ touch 中心环=**实心不透明青/白盘**，盖住 release 四散环/rainbow 与场景。旧包实证：r85_before_overlap（touch t8+release t3）=头上一块不透明浅蓝/白盘、release 环几乎被吞；r85_before_rel4（hold-kick release t4）=实心蓝白盘、rainbow 只露几颗 ✓ 与用户描述一致。
- 代码核对（通过）：
  - FxRuntime.frame：touch 先求值 → release 后求值；release 全部 order += 1000；out.sortBy order → touch 组（0..）→ release 组（1000+）；不再交错（PC motEff(6) < motSwEff(8)）；GL 路径共用 frame 序（drawFxDrawsGl 真加法不变）；log fx order: touch=N release=M tags=TTTT…RRRR ✓。
  - StageRenderer.drawFxDrawsCanvas：按连续 tag 分组；组内照旧（bm17→ADD 累加颜色/alpha、normal SRC_OVER）；组用 saveLayer(null, fxLayerPaint alpha=maxOpa) + restore → 整组 × maxOpa：touch 组 maxOpa=0.350（overlap）/0.526（tap t2）；release 组 0.417（t2）/0.544（t6）/0.554（t12, layers=102）；fxLayerPaint xfermode/colorFilter 复位、canvasPaint 组后复位 ✓；其它 tag（drag）不变；close/fuki 顺序未动（记录）。
  - 效果：组 alpha 封顶 → 中心环 alpha=maxOpa（≤~0.55）不再=1 → 半透明青；不再实心盘 ✓。
- 实测/目视核对（通过）：
  - log_r85_after：fx order touch=23 release=63 tags=TTTT…(23)…RRRR…(63) ✓；overlap 组 touch 0.350/89、tap 0.526/134；log_r85_rel release 0.417/106、0.544/138、0.554/141 ✓。
  - after 截图：r85_after_overlap（touch t8+release t3）：无实心盘、release 环在 touch 之上（半透明）；r85_rel_t6（六色环清楚可见、无实心盘）；r85_rel_t12（rainbow 六色环散开+中心淡环）；r85_after_tap（额头小半透明青环）；**r85_tap_body_crop（我目视）：胸口/领带处半透明青环，衬衫/领带/红领带可透出 ✓** → ①修复成立。
  - 颜色探针：overlay 环像素中位 RGB=(208,230,248)：R<G<B（G−R=22、B−R=40；R<G 100%、G≤B+8 100%）→ 浅青蓝；PC over 白 (177,255,255) 更饱和；overlay 近似更浅/更透（记录）。
  - 回归：accept 7/7 PASS；crash 0B；recents clean（intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}）。
- ② 颜色（定稿数值）：0060 原图=蓝核 (47,144,246)+白（我 PIL：mean (171,211,246)、彩色均 (126,182,239)），无青；touch_effect = L0 0060 normal160 + L1/L2 同 0060 bm17 ADD160（3 层）：over 白 (177,255,255)、over 深底 (89,255,255)、环中心更亮近白；release 中心环 = 0060+0082 紫(184,105,248)+0081 蓝(103,176,248) → 蓝紫（a=0.35→(180,191,255)、0.45→(222,238,255)）；rainbow 六色=原图 0081 蓝/0082 紫/0083 粉/0084 橙/0085 绿/0086 青绿（原图唯一带青=0086）。**青=3×0060 加法叠出（非贴图）**。
- 记录/已知差异（docs/给用户；非阻塞）：
  1) overlay 近似：组 alpha=maxOpa（touch .35–.526 / release .417–.554）→ 中心环比 PC 更浅/欠饱和：over 白 (208,230,248) vs PC (177,255,255)；PC 真加法仅在 GL（uioverlay 0）路径精确；可选后续：组 alpha 取 1−Π(1−a_i) 或对 ADD 颜色做饱和补偿（本轮不做，记录）。
  2) GL 回退（uioverlay 0）：tap 环未显示（r85_gl_tap_body_t2 近灰 (188,193,199)）→ 记录待查（非默认路径；R25 已知 GL FX 在角色下/被裁，归入后续）。
  3) close(12) 仍在 FX 之下（PC close 12 > swEff 8）；未上移（记录；重叠罕见）。
  4) 拖尾 ZOrderOnTop（EX254 已满足）→ 长按/拖动拖尾不被中心盖 ✓（R36 §①(a) 更正）；hold-kick 时 startRelease 清旧拖尾（R25 P2①）保持。
  5) log_r85_after 标题旧标签 (7DE66CA9)：仅标题，非构建差异（local/device=009602AF）。
  6) R25 P2-② 升级为遮挡根因（release/touch 交错 + ADD 不透明；trail 已最上非遮挡源；close 仍下）；R25 P3-1 → 图标本色 1.0（青色反推）；R21 bm17 按 SRC_ALPHA,ONE；EX254 z 层记录更正（已满足，非缺陷）。
  7) emulator 未复测（tablet 证据）；承 R31–R35 其余记录。
- **给用户解释（定稿，可引用）**：PC 中心光环看起来青，不是贴图里有青——0060 原图是蓝(47,144,246)+白的浅蓝环；PC 把同一 0060 叠了 3 层：第 1 层普通混合、第 2/3 层加法混合（各 opa160）；逐通道相加后 G/B 先顶到 255、R 仍低 → 白底上 (177,255,255)、深底上 (89,255,255) = 青，环中心更亮处接近白；原图单独看没有青。松手/长按 kick 的“中心环”=0060+紫(0082)+蓝(0081)加法 → 蓝紫；四散六色小环=原图 0081..0086（蓝/紫/粉/橙/绿/青绿）。手机版之前用 Canvas ADD 叠在透明层：alpha 也累加 → 中心环变成实心不透明青/白盘，又因为 release 与 touch 的层序交错（touch 中心环画在 release 散环上面）→ 用户看到“长按四散光环被中心光环遮住”。EX673 修：层序 touch 全部→release 全部（对齐 PC touch6 < swipe8；拖尾本来就在最上层），overlay 分组用组 alpha（取组内最大 opa）封顶 → 中心环半透明青、不再实心；四散环/六色环在中心环之上可见。差异记录：手机 overlay 近似比 PC 真加法更浅/更透（(208,230,248) vs (177,255,255)）；GL 回退路径 FX 另查。
- **最终判定：EX673（1800379；debug lite 009602AF9A8C0F267EE014E254CC978C / 442,095,225）—— 通过；可合并 main（附记录）；无需修。** 承 R31–R35；docs/full/合并/回用户由 Lead 出。
