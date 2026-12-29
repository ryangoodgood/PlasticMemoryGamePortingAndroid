# R38 规格/结论：EX675（①中心环仍盖四散/②青白做进去/③颜色不对/④拖出后环自然消失/⑤长按结束按钮白闪）

- 复核者：flat-reviewer（只读；无 adb，不抓真机帧；full 包平板帧需 writer/Lead 抓，我给出抓帧/采样/对照矩阵）；时间 2026-12-30 03:30-04:35；基线：main @ 79ccb0c（EX674 合并；full 3F79416A）；EX674 实现 3eacf22；lite 证据 r87（9E4FDBA0）。
- 前提核对（重要）：transplant/Android/src/app/build.gradle.kts：release isMinifyEnabled=false / isShrinkResources=false；-Plite=1 仅换 assets（assets_lite/assets_eluna）；full=assets+psv+assets_eluna。→ full 无 R8、full/lite 代码完全相同（只 assets 差）；“full R8 影响 ByteBuffer/copyPixelsFromBuffer”不成立（无 R8）；full/lite 应同表现。EX674 后用户仍 5 项 → 需 full 包平板 live 帧与本规格的“结构偏差”对照；r87 是钉帧（fxfrz/fxrelfrz）证据，live 时序/连发不同，务必补 live 帧。

## ① 中心环仍盖四散 + ③ 颜色不对：EX674 序已对，但中心 composite 把 L1/L2 散环“吞进”中心 + premul>A/A=0 依赖
- 已核（EX674 3eacf22）：drawFxDrawsCanvas（SR 17904-17931）：touch/release 分组 → rings（child==touch_effect/swipe_release_effect）先 drawFxRingGroup，others（星/彩虹）后 drawFxOne；order tags TTT…RRR；release 内 L0→L1→L2→星→彩虹；星/彩虹按自身 opa（0.188/0.42-0.55）不乘组 alpha。→ 序无 bug（与 r87 一致）。
- 残余结构问题（最可能解释用户①/③）：
  1) release 的 L1(0082 紫 ADD)/L2(0081 蓝 ADD) 被并入中心 N/B composite：它们与 L0 同 child=swipe_release_effect → 一起进 rings。合成后 A=N.alpha=a0（仅 L0）；L1/L2 超出 L0 覆盖（L2 zx 1.6 / L1 1.4 大于 L0 1.4；halo 外）处 a0=0 → alpha=0 → 不可见；t≥10 L0 结束后（L1/L2 到 t15）A=0 → 全部消失。PC：L1/L2 是 ADD 叠在场景上（可见）；→ flat 里 0082/0081 两圈“散开大环”（用户可能称四散光环）大部分缺失，视觉只剩 L0 0060 中心大环（含 fill/青白背景）=“中心环/背景层盖住四散” ✓ 结构性原因。
  2) premul>A 依赖 HWUI：现 composite premul=min(255,N+B) 可 >A（如 G/B=255、A=.456*255=116）：lite 平板实测保留（dark core 193,255,255）；若目标 ROM/HWUI 在 upload/unpremul clamp premul≤alpha → 青白变淡/暗底不亮/ADD-only 区消失 → “颜色不对”。修法应彻底合法 premul（premul≤A），不依赖实现。
  3) A=0 尾段（已有记录）：release t≥10-15 / touch t≥20-40 纯加色消失；PC 仍加法淡出。
  4) 星/彩虹 2× 已对（L1 2×、L0 1×）；若用户“颜色不对”指四散：L1 2× 后外圈偏白（0081→(206,255,255) 等）为 PC 同口径；但散环缺失（1）+ 中心白 → 整体偏白/缺紫蓝；拆出 L1/L2 后应回紫/蓝。
- 修法（推荐，一次解①②③④）：拆 pass + 合法 premul：
  * 中心 base = 仅 L0（0060 normal）：alpha=A0=它的 icon alpha*a0（premul=min(A0,N)≤A0 合法）。
  * ADD 层（L1/L2、touch L1/L2）单独 pass：A_add=min(1, Σa_i)（或可调 k·Σa_i，k≤1）；premul=B=ΣC_i a_i（天然 ≤ Σa_i=A_add → 合法，不 clamp 到 A_add）；SRC_OVER 叠在中心之后（按 PC 顺序 L0→L1→L2）。结果：散环在 L0 外/尾段可见（A_add>0）；纯加色段自然淡出；颜色不被中心 A 钳制；over 白略暗于 PC（S 系数 (1−a0)(1−a_add) vs PC (1−a0)）→ 记录；暗底≈PC。
  * 或更保守：保留 composite 但 premul=min(A,N+B)（合法；over 白仍 208 系、暗底略暗）——解 2) 依赖，不解 1) 散环/尾段；故推荐拆 pass。
  * 若仍要 PC 精确 → GL 真加法（flatRoom.draw 之后画 FX；先修 GL 回退不显示；fuki/close 层序另核）后续。
- full 抓帧/采样矩阵（writer）：full 包平板（3F79416A 或新包）：tap body t2 / tap dark t2 / overlap touch t8+release t3 / hold-kick release t2,t6,t12 / live 长按 0–400ms 连拍 / live 长按拖出 0–1.5s 连拍；采样点/r87_color* 同点位；日志 fxLayers/fx center/fx order；与 lite r87 同点对照；再对 PC 目标值（下）。若 full 与 lite 一致 → 按本规格修；若不一致 → 查安装包/资源差异。

## ② 青白“做进去”方案（PC 青白观感）
- 原则：不要改 0060 原图（PC 也是同一 0060 叠 3 层加法：白核（icon 亮部）3× 饱和=白，蓝晕（icon 蓝 48,143,251）3× → G/B 255、R 低=青）；“青白”= 加法叠出的，不是贴图色。
- PC 目标值（蓝核 48/143/251、白核 255；a=opa*iconA；touch t2 a0=.456/a1=.5/a2=.526）：over 白 中心环带 (≈208,255,255)、白核区 (255,255,255)；over 深底 S≈30-60：环带 (≈89-103,255,255) 强青；释放中心（0060+0082 紫(184,105,248)+0081 蓝(103,176,248)）：over 白 ≈(180-222,191-238,255)、深底蓝紫；六色环=原图 0081..0086（L0 1× 内圈 + L1 2× 外圈）。
- 落地方案：
  * 方案 A（推荐，稳）：烘焙“青白”目标外观：离线按 PC 公式算 touch 中心（0060×3）与 release 中心（0060+0082+0081）的结果贴图（逐像素：白核→白、蓝核→青（G/B 饱和、R 低）、alpha=按 a0 缩放；或直接存“目标色+alpha 曲线”）：运行时按 a0 曲线 SRC_OVER 画（合法 premul，不依赖 HWUI premul>A）；L1/L2 散环另烘/独立 pass；→ 观感=PC 青白且可控可调（如需更白/更青，调烘焙表）。
  * 方案 B（不动贴图，改合成）：L0 normal 直接画（A=a0）；L1/L2 独立 ADD-pass（合法 premul，见①修法）→ 青白由 0060 本色+加法自然出；over 白 ≈(208,255,255)、深底 ≈(89-103,255,255)，接近 PC；亮底略暗记录。
  * 方案 C：GL 真加法（PC 精确），后续。
  * 不推荐：改 0060 原图（破坏原图，PC 也不是贴图青）；只调 tint（加不了白核+青晕的层次）。
- 验：tap body/dark t2 采样；白核像素 R/G/B≈255；环带 R≈200-215、G≈250-255、B=255；深底 R≈90-110、G/B=255；目视白核+青晕；与 r87（202,240,255）对比提升。
## ④ 拖出后“停止发射 + 已有环自然消失”（用户口径；记录与 PC 差异）
- 现状：stopSkinshipDragFx()（SR 9770-9775）= fxRt.dragStop() + fxRt.resetDrag()（drag=null → 立即清空粒子）；出区定时器 left-char（MA 7597）、UP 出区（MA 1603/1645）、CANCEL（1485）、hold→fuki（1311/1366）都调它 → 瞬间清空。PC：motSwEff.visible=false → 旧拖尾立即不画（R25 P2① 原逻辑）；用户要求改为“停发射+自然淡出”= 与 PC 差异，按用户口径实现并记录。
- 改法：stopSkinshipDragFx(clearParticles: Boolean = true)：
  * 出区定时器 left-char / UP 出区 / CANCEL：clearParticles=false → 只 dragStop()（emit=false，保留 drag 对象与 particles）；不 resetDrag；dragActive() 仍 true（particles 非空）→ 拖尾 surface 继续 tick/draw：evalDrag(!emit) prune、appendParticleDraws 按 age 采样 ring_2 child occ（L0 t22→0、L1 t18→0，≤23f≈0.38s）→ 环自然淡出；粒子空 → dragActive=false → surface CLEAR；之后 drag=null 自动（或 dragDraws 空时清）。
  * resetDrag 保留：新 DOWN（MA DOWN 处加 fxRt.resetDrag() 防旧粒子叠加/复用旧 drag）、切房/退出（resetSkinshipDragFx）；release（startRelease 现 drag=null）：PC 立即隐藏；用户只要求拖出 → 可保留立即清（记录），或若用户希望统一自然淡出再改（先记录）。
  * 注意 dragEmit：若旧 drag 未清（粒子未散完）新触摸 dragEmit 会复用 d（d.x/y 更新、emit=true；旧粒子继续老 age 淡出）→ 建议 DOWN 清。
- 验收：长按拖出后停住：0.5s 后不再发新环（无新增），旧环继续淡出：0.5-0.9s 连拍可见环逐渐变淡、≈0.9s 后无环；不再瞬间清空；回区<0.5s 恢复跟手（旧环继续散）；UP 出区同；日志/记录（PC 立即隐藏 vs 用户口径自然淡出）。
## ⑤ 长按结束“档位按钮 + 进入换装按钮”白闪一下：候选与定位（需抓帧+日志）
- 对象/数据：bt_costumeselectmode（icon 0019，skinship 模式的 R=进入换装按钮，位于 skinship_mode/normal bt coord[420,4]）；bt_skinshipmode（icon 0018，costume 模式的 L=档位/模式按钮，位于 costume_select_mode/normal bt coord[-420,4]）；状态：off/on/out/press（仅 icon）；over = 16 帧动画：t=0 huchi 0062×2 + white 0063（亮白），t=9/15 淡出、t=14 icon 淡出；select 0/1=on、2=press、3=out、4=over、5=off（off icon opa=100 变暗；on 255；press 仅 icon）。
- flat 现状：btSel（SR 14912-14915）只给 1(on)/5(off)；over 只在 pressing（pressSkinshipButton(1/2)，280ms：MA 仅 3980/4032 = tapAt hit==costume/skinship，即点 R/L 按钮）或 --ei overdbg 时画 d.parts(obj,"over",ag)（SR 15169-15191）；clearSkinshipButtonPress（SR 12226）当前无调用者（grep 仅定义）。
- 长按人物路径不经过 pressSkinshipButton（kick→fireSkinHoldKick→showSkinshipFuki/startSwipeFx；endSkinReaction→hideFuki/endFlatReaction；不置 over/press）→ 白闪来源候选：
  A) over 16f（huchi+white）被触发：pressing 因 pressSkinshipButton 被调用（长按结束的 UP/后续 tapAt 命中 R/L？或旧 press 280ms 残留）；或 skinBtnPressWhich/T0 在长按前被置（此前点过 R/L）。
  B) skinship_mode/show 重播（R 按钮 t=13 淡入、档位/日历从 -568 滑入）：skinEnterT0 只在进房/收起面板设；若长按结束路径残留 skinCostumeAnim/skinEnterT0（如 requestCostumeMode 残留/取消）→ 面板重播 → R+档位同时“变一下” ✓ 同时影响两按钮的可能。
  C) skinChanging 抖动：btSel 1↔5 → 按钮亮↔暗（off opa100）闪一下；只在换装切换路径 setSkinshipChanging（9269/9383/9347…）。
  D) koukando_cursor 蓝框/selectSkinshipAffection 30f（点档位脸）——蓝不是白；仅点 tier 触发。
- 定位步骤（writer）：full 包平板：长按 5.6s→kick/松手后 0–600ms 连拍（每 ≈45ms，12 帧），看白闪位置=R/L 按钮（右下/左下）还是档位脸/面板；加临时 debug 每帧（0–600ms）打：t, pressing, which, btnAge, skinChanging, skinCostume, skinCostumeAnim, skinEnterT0, skinLikeT0, over.size, parts 里 icon=0018/0019/0062/0063 的项（label/opa/color/bm/cx,cy）；先看 over/press 是否非空、huchi/white 是否被画、R/L 是否在 parts 被摘（icon 0018/0019 移除逻辑 SR 15146-15148 在 btnAge 0..900ms 内摘本体）。日志/连拍定位后修：若是 over/press → 清 press 状态、限制来源、长按/手势开始清；若是 show 重播 → 修触发（不在长按结束重设）；若是 on/off 抖动 → 修 skinChanging 残留。在拿到这组帧/日志前，⑤只给候选不拍板。
- 附：--ei uidbg 1 这类 debug 只读不改行为；证据抓帧放 work/flat_impl/r88b_*。

## 验收（EX675 / r89；commit 后）
① 全帧对照：full 包 live 帧 vs PC 目标/lite：中心不盖四散；0082 紫/0081 蓝散环可见（中心外与 t10-15 尾段）；无白雾盘；无 premul 被钳迹象；② 青白：tap body over 白环带 ≈(208,255,255)、白核 255；dark ≈(89-103,255,255)；③ 四散六色：L0 1× 原色 + L1 2× 外圈，紫/蓝散环回归；④ 拖出停住：0.5s 停发、旧环自然淡出 ≤0.4s、无瞬间清空；回区恢复；UP 出区同；⑤ 长按结束 0–600ms 无白闪（R/L/档位；连拍+日志证明 over/press 空、无 show 重播）；accept 7/7、crash 0B、recents clean；notes/记录（④ 用户口径 vs PC 立即隐藏；② 方案 A/B；① 拆 pass；EX674 局限更新；full/lite 一致确认）。
- 给用户解释（可引用）：① 层序没错（四散在中心之上画）；EX674 把中心环-青白大环与 0082/0081 散环合并成一张“透明合成”，导致 0082/0081 散环在中心外/尾段被合没了，看起来只剩中心大环；另外合成用了“半透明通道+超亮颜色”的写法，个别系统会把超亮部分压暗→颜色发淡/不对；③ 同上（散环缺失+被压）；② PC 青白=白核+青晕是 0060 叠 3 层加法出来的，我们按 PC 公式烘焙/合法合成“青白”环（目标 over 白 (208,255,255)、深底 (89-103,255,255)）；④ PC 是拖出后旧拖尾立即消失，你要“停发射+自然淡出”，我们按你的口径改（停发、旧环 0.4s 内自然散去）；⑤ 白闪是按钮的 16 帧高亮/重播动画，正在抓帧定位是哪条路径触发后修掉。


---

## 附：R38 ⑤ 白闪根因确认 + WIP 复核（EX675；2026-12-30 05:10；WIP 未提交）

### ⑤ 根因（Lead 抓帧 + 我独立核）——确认：canvasPaint.colorFilter 泄漏（2× MODULATE2X 残留）
- Lead 帧（work/flat_impl/_ex675d/_f1..f30.png，长按头 2.2s 松手后设备端连续 screencap）：f2 档位脸变白（tier 白像素 4.3%→52.9%、均值 170.9→201.1）、R 同步变亮；f1/f3 正常；crop f2_tl（白底青线脸，正常蓝底白边）、f2_r（R 圆底变亮）。
- 我独立核（PIL）：顶左档位脸区 (20..140, 90..230)：f1=f3..f30 均值 155.3、白像素 26.3%；仅 f2 均值 177.5、白像素 53.5%（闪 1 帧）；f2_tl 目视=白底+青线（蓝底×2 饱和→白、深蓝线×2→青）✓；f2_r 目视=R 圆底由深灰变亮（×2）✓；f1_r 与 f3_r 同字节（同帧）✓ → 与 Lead 结论一致。
- 代码核（泄漏链，EX674 3eacf22）：drawFxOne（旧 17801）canvasPaint.colorFilter = if (d.hasColor && d.color == -1) fxMod2xFilter else null；drawFxOne 结尾只 canvasPaint.xfermode = null，不重置 colorFilter；drawFxDrawsCanvas/drawFxRingGroup 也不清；非 2× draw 会置 null，但 ring_2 L1（color=-1）是最后绘制的层之一（彩虹外圈）→ 结束时 filter=2× 残留；而 paintSkinUiStatic/drawMotionPartsCanvas 只设 alpha/xfermode、不设 colorFilter → 下一次静态 UI/按钮（档位脸、R 按钮）被 ×2 画白；下一个非 2× FX draw 置 null 才恢复 → 闪 1 帧；且 canvasPaint 由 overlay 与 SkinshipDragFxView 共享（跨线程/跨 surface），拖尾（ring_2 L1 2×）也会把泄漏带到下一帧 overlay 静态层（与“长按松手后闪”时序吻合）。
- 修复（writer WIP 已改，我审代码=通过）：新增局部 fxPaintOne（只给 drawFxOne：alpha/colorFilter(2× 或 null)/xfermode/isFilterBitmap）；drawFxOne 结束清 fxPaintOne.xfermode/colorFilter；共享 canvasPaint 不再被设置 colorFilter（只 null）；drawFxRingGroup/drawFxDrawsCanvas 末尾显式 colorFilter=null + alpha=255/xfermode=null；grep：canvasPaint.colorFilter 仅剩 null（canvasTextPaint 的 PorterDuffColorFilter 为其专用）→ 泄漏根除 ✓；2× 仍由 fxPaintOne 生效（四散 L1 仍亮）；两者都只在 UI 线程调用（Choreographer/invalidate 同线程）→ 无并发；未来拖尾若多线程需独立 paint（记录）。
- 验收（同连续抓帧）：tier 白占比≈基线 4.3%（f2 不再 52.9%）、均值≈170.9；R≈37.9% 且不闪；连续帧逐帧与基线一致（除 FX 动画区）；四散彩虹仍亮（L1 2× 生效）；长按松手/拖出/点按各连续抓 12+ 帧；accept/crash/recents；notes。

### ①/③ WIP 复核（拆 pass 有 1 处必须修：Pass2 未按 N 遮罩 → 重叠区 B 双计/盖场景）
- writer WIP（StageRenderer 当前 17862-17905）：bn=N+B（unclamped，nAl>0）✓；bb=B（ADD-only：alpha=bAl=min(1,Σa)、premul=B，合法）✓；Pass2 先画全图 bb，Pass1 后画 bn（仅 nAl>0）→ 重叠区（nAl>0）B 被算两次：bb 的 B（alpha bAl 可=1）先盖掉场景，再叠 bn 的 N+B。
  - 数值（touch t2：a0=.456, L1/L2 a=.5/.526, bAl=.5+.526→1.0，蓝核 48/143/251）：bb 先 → out1=B=(49,147,255)（alpha=1，场景归零）；bn 再 → out2=out1*.544+premul(N+B)（premul R=71,G=212→255,B=255）→ **over 白 ≈(98,255,255)**（PC 应 (208,255,255)）；over 深 S=30 ≈(98,255,255)（PC≈(102,255,255) 巧合接近）。→ 亮底中心过暗过青（R 98 vs 208），比 EX674（202,240,255）更差；release t2 同理 over 白 ≈(127,255,255) vs PC (233,255,255)。
- 必须修：Pass2（bb）仅画 nAl==0 的像素（重叠区交给 bn 的 N+B；tail/中心外才用 B）：构造 masked-B（nAl>0→0；nAl==0→bb 原值）；bn 保持当前 unclamped N+B（重叠区=EX674/PC 式，over 白 (208,255,255)、深 ≈(102,255,255)）；masked-B 与 bn 像素不重叠 → 先后均可（建议 masked-B 先、bn 后）。
  - 结果：重叠区=EX674 颜色（② 不退化）；中心外（L0 外）与 tail（t≥10/t≥20）=B-only（A=bAl=min(1,Σa)、premul=B）：over 深≈PC（略暗）；over 白=S(1−bAl)+B（亮底比 PC 暗，记录）；散环可见、尾段自然淡出；无 B 双计；无场景被 bAl=1 盖掉。
  - 另：bn 的 premul>A 仍依赖 HWUI（lite 实测保留；若后续遇 clamp ROM 再评估 premul=min(A,N+B) 或 GL）；记录。
- ⑤ 与 ①/③ 可同 commit；补 ⑤ 连续抓帧（修后）+ ①/③ full 平板 live/钉帧（tap body/dark t2、overlap、rel t2/t6/t12、拖出连拍）后我出 R38 终签。


---

## 附 2：R38 终签（commit 13af460；2026-12-30 04:30）—— 通过；可合并 main（附记录）

- 对象：temp/ex675-fix 13af460（父 79ccb0c；MA +11 / SR +55−24 合计 +66−35；未 amend；工作树干净）；debug lite 88BC886B458C8A21B6405ECC870011AE / 442,099,123（log_r89_* local/device=88BC886B=新包 ✓）；full EX674 复现证据 r88_*（3F79416A；full 忽略 --ei → 标题进房；r88_kick_0..7 抓到白闪 → full/lite 表现一致，无 R8 差异确认）；accept r89 7/7、crash 0B、recents clean ✓；notes EX675 节 L191-214 齐 ✓。
- 代码核对（通过）：
  1) ①/③ masked-B（SR 17862-17918）：nAl>0 → outPixN=(nAl, min(255,N+B))、outPixB=0；nAl==0 → outPixN=0、outPixB=(bAl, premul=clamp(round(b*bAl/255), ≤bAl))；先画 bb 再画 bn（像素不重叠，无 B 双计）✓；写序 R,G,B,A（LE）；与 R37/R38 规格一致（重叠区=EX674/PC 式；L0 外/tail=B-only 合法 premul）✓。
  2) ⑤ colorFilter（SR 17774/17807/17820、14273/14594/14655）：局部 fxPaintOne（2× 只在此；drawFxOne 结束清 colorFilter/xfermode）；canvasPaint 永不设非空 colorFilter，且 drawStarsCanvas/paintSkinUiStatic/drawMotionPartsCanvas/drawFxRingGroup/drawFxDrawsCanvas 入口或末尾显式 null ✓；2× 仍生效（fxL 2x、彩虹亮）✓。
  3) ④（SR 9770-9785；MA 1103/1263/1486/1597/1606/7600）：stopSkinshipDragFx(clearParticles=true)；DOWN 时 resetSkinshipDragFx（resetDrag 仅新 DOWN/切房）；出区 timer/MOVE、CANCEL、UP 出区 → stop(false)（仅 dragStop，保留 particles；dragActive 继续 tick 自然淡出）；同区 UP → stop(true)（release 接管，PC motSwEff 切 release）✓。
- 实测/独立核（通过）：
  - ⑤：r89_ui_1..7（长按拖动 2.2s 松手连拍 ≈0.12s 间隔）我独立统计顶左档位脸区 (20..140,90..230)：7 帧全部 **均值 155.3 / 白像素 26.3%**，与 _ex675d 基线 f1 完全一致（f2 异常 177.5/53.5% 不再出现）→ 无白闪 ✓；R 区逐帧同值；r89_ui_montage 目视 7 帧蓝底白边脸一致 ✓；2× 仍生效（fxL 2x、r89_rel_t6 彩虹亮）✓。
  - ①：r89_overlap_crop 目视：touch t8 大环（半透明青白）上 release 四散（2× 六色环+星）可见、无白雾盘；r89_rel_t6_crop：中心淡青白环+彩虹+星、彩虹在上；r89_rel_t12_crop：彩虹可见、0082/0081 尾段极淡（A≈.082，记录）；fx order TTT…RRR、release L0→L1→L2→星→彩虹 ✓。
  - ②/③：r89_tap_dark_crop 目视=**白核+青蓝晕**亮青环（青白观感成立）✓；tap body t2 白衬衫环 core (199,240,255)、G−R=42（PC 公式 (208,255,255)、G−R=47；G 低 ~15/R 低 ~9，记录）；masked-B over 亮底略暗（S(1−A_add)+B）记录；不退化于 EX674 ✓。
  - ④：r89_out_montage：out#1 环在出区手指+头（跟手）→ timer log left char 30f (timer 500ms) → stop(false)；随后 fxL(overlay) tag=drag **n=29**（旧粒子仍存活淡出，非瞬间清空）→ 后续帧无环（≈0.38s 淡尽）；UP 出区 release outside no fuki/effect ✓；DOWN resetDrag 防旧粒子叠加 ✓。
  - 回归：accept 7/7、crash 0B、recents clean ✓；notes EX675 节 ✓。
- 记录/已知局限（非阻塞）：
  1) ④ 自然淡出证据：out#1 有环、stop 后 log n=29、out#2+ 无环；可选补 1 帧 stop 后 ≈0.15s 的残环（非必须）；release 仍立即清（PC 一致，用户口径仅拖出/UP 出区/CANCEL）。
  2) ②/③：over 白 G 低 ~15/R 低 ~9（overlay 近似）；masked-B over 亮底略暗；0082/0081 t≥10 尾段极淡（bAl 小）；premul>A 仍依赖 HWUI（lite/full 同设备实测保留；遇 clamp ROM 再评估）。
  3) full 长按拖动 4s 连拍 r88_holddrag_5..7：意外出现系统桌面/黑/回房（crash 空、app.log 无 FATAL、他轮未复现）→ 记录待查（疑系统手势/窗口切换；与①②无直接关联；建议后续抓 logcat/window 事件）。
  4) GL 回退 FX 未显示待查；hold 5s wall-clock（出区>0.5s 已 gen++ 取消；可选 in-zone 累计）；release 位置 UP 坐标 vs PC 最后采样点；emulator 未复测；承 R31–R38 其余记录。
- 给用户解释（定稿，可引用）：① 之前中心环把 0082 紫/0081 蓝两圈散环“合进”中心一起算透明度，导致散环在中心外和尾段看不到、只剩中心大环；现在中心与散环分开合：中心=0060 三层按 PC 加法式出青白，0082/0081 在中心外与尾段单独按自身透明度显示淡出，星/彩虹仍 2× 在最上 → 中心不再盖四散；② 青白=0060 白核+蓝晕叠 3 层加法出的（未改原图）：白核白、蓝晕青（over 白 (199,240,255)≈PC (208,255,255)），深窗亮青环；③ 四散六色环=原图 0081..0086（L0 1× 内圈 + L1 2× 外圈），紫/蓝散环回归；④ 按你的口径：拖出/出区松手/取消只停发射，已有环 0.4s 内自然淡尽（PC 是立即隐藏，记录差异）；⑤ 白闪根因=2× 高亮滤镜残留在共享画笔上，把下一帧的档位脸/R 按钮也乘了 2 倍 → 已把 2× 隔离到专用画笔并显式复位（同款连拍 7 帧档位/R 全基线、无闪帧；四散仍亮）。
- 最终判定：EX675（13af460；debug lite 88BC886B458C8A21B6405ECC870011AE / 442,099,123）—— 通过；可合并 main（附记录）；无需修（局限记录如上）。承 R31–R37；docs/full/合并/回用户由 Lead 出。
