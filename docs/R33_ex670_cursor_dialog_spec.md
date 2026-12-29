# R33 复核/规格：EX670 ①红框平移起点（PC fcsCur 口径+连点）+ ②PC 对话框背景独立核（给用户解释）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 00:45–01:40；对象：branch temp/ex670-fix @ dc514d6（docs EX669 收尾；EX669 已合并 c617625）+ 工作树 WIP（M MainActivity/StageRenderer；EX670 ① 已动手：面板重开保留焦点 + 日志；未提交）；PC 源 work/script_src/override.nut（房间=SkinshipFunction L10125-12877；另 CostumeSelectFunction L12877+ 为另一上下文，fcsCur=4 初始化，勿混用）、motionpanel.nut、skinship_param、pm_skinship.json/tex#001；证据：我 PIL 探针 tex#001 icon 0017。

## ① 红框平移起点：PC fcsCur 准确口径（已核）
### PC 数据结构与生命周期（SkinshipFunction，房间用；非 CostumeSelectFunction）
- 入口：::SkinshipFunction(false)（override 6887，pm_skinship 上下文）→ constructor（10461-10469）：mode=2（房间）；cosStatList=[]；fcsCur=1；crntCos=fcsCur=1（当前套=aa/第1格）→ 每次进房/退房重进都是新实例 → fcsCur=1、crntCos=1（退房重进焦点回 1）。
- 首次打开面板：changeCostumeMode（10664-10714，mode==2→…→mode=0）末尾 MotionPanelLayer.show({chara="costume_select_mode", focus=fcsCur})（10709-10712）→ 面板以 fcsCur 为焦点打开（不重置 1）；costume 模式初始化（11686-11699）updateCurMot(true) → motCur.play("show",1)（pop 动画；old=null，无滑动）；pollingCurMot（11771-11820）mode==0：motCur.motion=="show" && !playing → _panel.initMotionFocus(fcsCur) + updateCurMot(false,null) → 落在 fcsCur。
- 焦点变化（选格）：面板 focus 变 → cbFocusChange(_old,_new)（11877-11914）：old=上一次焦点（=上一步目标，非动画中间位置）；updateCurMot(false,_old)（motCur 先摆回旧格：setCoord(旧格 top/left)+play normal）；curParams.b=旧格 top/left；c=新−旧；t=0；d=curMoveFrame(30)；curEaseStat=1；sysse.play("cursor")；fcsCur=_new；_new==null → fcsCur=_old。
- 滑动：pollingCurMot case1：if motion != normal_blank → motCur.play("hide")（hide 21f：蚂蚁线 7 层 0–20f 继续走；popup 5f 渐隐；bt_circle 不画/隐）；case2：easeOutQuint（11647-11672）：t+=passed clamp d；ratio=t/d−1；quint=ratio^5；pos=c*(quint+1)+b（t=0=旧格，t=d=新格；前快后慢）；setTop/Left motCur（只有 motCur：cursor 对象含 蚂蚁线 1..7+popup+uniform_name(嵌套)+bt_circle，整组→名字/圆钮随动）；end → updateCurMot()（新格 normal + popup/name/圆钮按 param）+ curEaseStat=0；t=21–30 蚂蚁线 hide 播完→空 9f（无红框）；t=30 新格 normal。
- 连点/中途：cbFocusChange 的 _old 永远=上一次焦点（上一步 fcsCur 目标）；updateCurMot(false,_old) 先把 motCur 瞬回旧格 → 视觉：先落回上一次焦点（旧目标），再从旧目标滑向新（不是从动画半途起滑）；fcsCur 每次 cbFocusChange 末尾立刻=_new。
- 确认/同格（decideCostume 12630-12658）：_focus=_panel._motionFocus；若 _focus==_idx && !isPressExit && cosStat==1 && crntCos!=_focus → mode=3；chgStep=0；nextCos=_focus；disableUIButton(true)；sysse.play("ok")；随后总是 updateCurMot(false,null)（motCur 摆到 focus 格；若滑动中=瞬到目标）+ fcsCur=_focus + curEaseStat=0（取消滑动）；same-suit（crntCos==focus）→ 不进 mode3、不播 ok（仅 updateCurMot/fcsCur/curEaseStat=0）。
- 换套 changeCostume（11586-11645）：case0 停 diff+motChg.show；case1(!playing)：motChg.normal、destructor 旧 objEmt、crntCos=nextCos；case2 createEmtObj(crntCos)+updateCurMot(false,null)（fcsCur=确认格=crntCos → param=0 圆钮关；帘全盖内）；case3 hide；case4 hide done → mode=0（面板，焦点=确认格）；fcsCur 不被重置。
- 关面板（L/返回房间）：mode 回 2；pollingCurMot else 分支（mode!=0 && mode!=3 && !isCurOff）→ motCur.play("normal_blank")+stop+visible=false+isCurOff=true（cursor 隐藏）；fcsCur 保持（最后焦点/确认格）；重开面板 changeCostumeMode 再传 focus=fcsCur → 选格未确认关→重开：焦点=最后 focus；换套后关→重开：焦点=确认格 ✓。
- 首开/重开：都不滑（首开 show pop；重开 updateCurMot(true)/show→normal 落 fcsCur）；PC 面板重开保留 fcsCur ✓。
### 结论表（PC 口径）
| 场景 | PC 焦点 |
|---|---|
| 首次打开面板（进房后） | fcsCur=1（cell1=当前套 aa）；不滑 |
| 换套后重开（关 L→再点 R，或换套完成后面板仍在） | fcsCur=确认格（如 cell2=ab）；当前套=该格 → 无圆钮、name=该套 |
| 选格未确认→关 L→重开 | fcsCur=最后 focus（选中的格） |
| 退房→重进 | 新 SkinshipFunction → fcsCur=1、crntCos=1（cell1） |
| 连点/中途 | from=_old=上一步焦点（目标）→ 先落回旧目标再滑；f=0 位置=旧格 |
| 确认（<500ms 中途） | curEaseStat=0 取消滑动、cursor 瞬到 focus 格；ok 一次 |
| same-suit 再点 | 无 ok、无换套；cursor 在 focus 格 |
### flat WIP 对照（diff：MA +19−5、SR +4−1 仅日志）
- MA hit==costume（3953-3970）：去掉 reset 1；sel=skinSelUniform.coerce(1,15)；取消 pending name runnable；resetSkinshipSelectedUniform(sel)（不滑）；selSame=(SUIT_ORDER[sel-1]==skinSuit)；showSkinshipUniformName(sel,skinCellX,skinCellY,selSame)；log "panel open keep focus sel=… (PC fcsCur; no slide; same=…)" ✓；openSkinship（7254-7258）：resetSkinshipTransientState + skinSelUniform=1 + 取消 pending nr ✓；SR resetSkinshipTransientState（12023-12027）skinSelUniform=1/skinSelFrom=-1/animT0=0 ✓；closeSkinship（9473-9474）取消 nr ✓；SR WIP 仅加日志（cursor focus 含 from old target/skinSelUniform；cursor anim start f=0 pos=from 格）✓。
- 对照结论：flat WIP 与 PC 口径一致（首开 1、换套后重开=确认格、未确认关→重开=最后 focus、退房重进=1；连点 from=旧目标；name/圆钮 500ms 只最后出；confirm/same 取消 nr）✓；仍有一处 PC 差异（小）：PC decideCostume 会 curEaseStat=0 取消滑动（cursor 瞬到 focus 格）；flat 确认分支目前不清 skinSelFrom/animT0 → 若在 500ms 内确认/同格再点，红框会继续滑到目标格（虽在帘下/很快被盖）→ 建议 confirm 与 same 分支加 renderer.resetSkinshipSelectedUniform(n)（取消滑动=snap 到目标格）；另 L 关面板未显式取消 pending nr（被 !skinCostume 抑制不画 + 重开取消，无害；建议顺手取消）。
- 记录差异：PC 中点先落回旧目标（flat f=0 pos=from 等效）；PC 红框 hide 21f 可见+9f 空、popup 5f 渐隐 vs flat 30f 全程/立即隐（沿用 R31 记录）；PC 首开 motCur show 21f pop（flat name 直接出现）；flat 变量=skinSelUniform 目标格；PC 面板关闭后 cursor 隐藏（flat name 由 skinCostume 门控同效）。
## ① 验收规格（新包/新 commit；每次 force-stop 干净启动；留 log+截图/录屏）
1. 面板首开（进房后点 R）：log panel open keep focus sel=1；红框 cell1；name=当前套（aa，same=1 无圆钮）；无 cursor focus 日志（不滑）。
2. 换套（选 cell2=ab → 确认 → 帘/回面板）：确认后红框=cell2、name=ab、无圆钮；关 L→再点 R 重开：log sel=2、红框=cell2、无圆钮、name=ab。
3. 选格未确认（点 cell3）→ 关 L（<500ms 或 >500ms）→ 重开 R：log sel=3、红框=cell3、name=cell3 套、圆钮按 same（cell3!=ab → 有）。
4. 退房（长按 close）→ 重进房 → 点 R：log sel=1、红框=cell1、无圆钮（当前套 aa）。
5. 点击新格 from=点击前选中（旧目标）：点 cell3（原 focus=2）：log cursor focus 2→3（from=2）；cursor anim start f=0 pos=(cell2=(711,276))；f=30 到 cell3=(780,276)；f=0 位置必=from 格。
6. 连点 1→2→3→4→1（每 100ms）：每步 cursor focus from=上一步目标、f=0 pos=上一步格；name/圆钮只最后 +500ms 出（name bubble show 日志仅 1 次；无 runnable 错位/旧 nr 覆盖）；重复 3 轮。
7. 中途回点：点 3 → 200ms 点 2：from=3、f=0 pos=cell3 → 滑向 cell2；最终 focus=2。
8. 同格确认（选格后 <500ms 再点同格）：ok 一次、立即换套（无等待 500ms）；建议红框 snap 到目标格（若已加 reset）；换套中/后无 name 重显/圆钮回现。
9. 确认不同套 / same-suit 再点（无 ok、无换套）/ 中途确认 / 确认后重开（focus=确认格）/ 确认后 same 再点。
10. 回归：选格滑 30f/500ms、name 500ms、SE cursor/ok/same 无 ok、首开不滑、无滑动时 name 立即（换套后同格 same）、exit 重进；accept 7/7、crash 0；EX668/EX669 项不回归。

## ② PC 对话框背景：独立核（给用户解释；Lead 清单核对）
- PC 侧（已核）：motFuki（SkinshipFunction init 11721-11724）：chara="fukidashi"；setPriority(4)；setCoord(fukiPos.x,fukiPos.y)；setOpacity(207)；fukiPos=skinship_param FukiPosX=-76.0 / FukiPosY=128.0 ✓（我核 json）。
- fukidashi 对象（pm_skinship.json）：normal/show/hide；仅 2 层：icon1（type0 绘制）+ レイヤ1（type1=area 命中/文本排版区，不绘制）；icon1=tex#001 icon 0017（left=1,top=604,407×115，origin 203,55），帧坐标 [75.6,54.0]；normal lastTime=1（静态）；show 17f 淡入；hide 13f 淡出；无其它背景贴图/图层；文字由 ExConsole 独立绘制（12110-12118，setColor(4281348144)=0xFF303030 不透明深灰；位置=_レイヤ1 shape 的 rect/pos，12578-12594）→ 文字不受 207 透明影响、在壳之上。
- 文案修正 1：レイヤ1 type1 是 area（命中+文本排版矩形，不绘制），不是可见“文本区层”；PC 可见背景只有 icon 0017 一张。
- 点阵（我 PIL 独立探针 tex#001 icon 区域 407×115）：两行点：y≈61–64 与 93–96（图标局部坐标；≈writer 62/96），x≈45+32k（k=0..10，11 列，周期 32）；局部对比 d≈0.5–2.0 级（核心 1–2 级）✓；其余强局部极小（d 可达 ~50）来自壳的描边/装饰/边缘（x≈110–130,y≈4–11 等），不是点阵；点像素量级 ≈22 点×~16px ≈ 350（与 flat 探针 dotsPx=371 吻合）。
- PC 显示尺度：窗口/舞台 960×544（envplayer 1129-1130 width=960,height=544；init SCWIDTH/SCHEIGHT=960/544）；envsystem（26-27,97）envscale=min(bounds/960,bounds/544) → 默认窗口 960×544 = 1:1（无重采样；若窗口放大则线性插值，点更淡）→ 0017 在 PC 1:1 呈 1–2 级点（仍很淡；用户 PC 可见与此一致）。
- 解释：PC 对话框背景=0017 原图整张（含自带两行 22 点点阵）@207/255 + 独立不透明深灰文字（0xFF303030）；渐变/阴影/边缘/圆角/透明全来自 0017 自身。
- flat 差异与烘焙原因（已核/已实现）：flat 舞台 960×544 → 设备 2000×1200 = 2.083× Canvas drawBitmap 双线性 + alpha 207/255 → 1–2 级点在 2.08× 混采样下被抹到 ~0.5–1 级（几乎不可见）→ 用户此前“PC 有点/手机没有”；EX668④ 改为整图烘焙（取 0017 整张→全图像素局部高通→只把原有暗点按原位置暗化 delta=d*9 cap22：avg10/max22；alpha/渐变/阴影/边缘/圆角/紫字不动；不裁内区、不发明、不叠层）→ 默认 1x 烘焙（dotsPx=371）；2x 备选；--ei fukidots 0=原 0017（RAW 最贴 PC 原图但点上 2.08× 后几乎不可见）；GL 回退原图。
- 给用户的一句话解释：手机版没有换掉对话框图片——底图就是 PC 的原图 0017（连同它自带的两行小点、渐变、阴影）；PC 以 1:1 显示，所以原图自带的小点能看到；手机屏把 960 宽放大 2.08 倍，原图 1–2 级的点被双线性洗掉，所以我们把同一张原图整张烘焙（只把原有的点按原位加深，其它像素不动）再整张画出来，这就是“直接把整张图片放上来”的落地；如果更想要 PC 原样（点很淡/几乎看不见），可切 --ei fukidots 0。
- Lead 清单核对结论：motFuki.fukidashi ✓；icon1 0017 tex#001 407×115 ✓；レイヤ1 type1=文本排版/命中区（不绘制；修正措辞）；normal/show/hide ✓；无其它背景 ✓；setOpacity(207) ✓；fukiPos=(-76,128) ✓（FukiPosX/Y）；priority 4 ✓（motFuki=4；motCur=11690 priority 4——记录，非关键）；文字 ExConsole 0xFF303030 ✓ 独立不透明；点两行 y≈62/94–96、x 周期 32 ✓、对比 1–2 级 ✓；PC 1:1（默认窗口 960×544）✓；flat 2.08×+207 洗淡 ✓。无重大遗漏。
- 备注（记录）：fukidashi show/hide 17f/13f（淡入/淡出）与 flat fuki show/hide（EX665 已对齐 17/13f？）作为背景淡入淡出已有；motFuki 只影响壳（207）不影响文字；若用户要“整张原图完全不增强”=fukidots 0。

## 待补/复核清单（WIP→commit）
- 新 commit+debug MD5；日志/截图：panel open keep focus（首开/换套后重开/未确认重开/退房重进）、cursor focus from + cursor anim start f=0 pos=from、连点 1→2→3→4→1（3 轮）、中途回点、同格确认/确认中途/same-suit、L 关+重开；accept 7/7、crash 0；notes/docs：fcsCur 口径、flat 差异（30f vs 21f+9f、popup、confirm snap 建议、L 关 pending nr）、CostumeSelectFunction 勿混用、PC 对话框背景解释文案。
- 建议 writer：confirm/same 分支加 resetSkinshipSelectedUniform(n) 取消滑动（贴 PC curEaseStat=0）；L 关（requestCostumeMode(false)）顺手取消 pending nr（可选）。
- R33 = 规格/PC 口径；WIP/commit 后我复核签收（预期可合并）。

---

## 附：EX670 根因补充（重要）—— 红线起点 off-by-one（EX668 ③ 遗留，R31 漏检/误签）+ r81 证据

### 结论：用户 ① 有两个叠加根因
- 根因 A（Lead 已定位）：面板每次打开都重置 skinSelUniform=1 → 换套后重开/未确认关→重开时 from=1（不是点击前选中）。WIP 已修（keep focus + 入口回 1）。
- 根因 B（新发现，仍在 WIP 中！）：selectFramePos 的 from 索引 off-by-one——skinSelFrom 存的是 1-based 旧格（setSkinshipSelectedUniform: skinSelFrom=old，old=1..15），但 selectFramePos 当 0-based 用：fromI=skinSelFrom；skinCellPos(fromI) → 起点=旧格+1（old=1→cell2；old=3→cell4；old=5→cell6=下一行第一格=跨行跳！）；且比较 fromI == toI 是 1-based 旧 vs 0-based 新 → 当新格=旧格+1（相邻右/下）时判定相等→直接返回目标格、完全无滑动（1→2、2→3、3→4 全部瞬跳）；old=15 时 fromI=15→coerce 14=cell15（仅此特例对且 new=15 被等值短路）；from=0 不出现。
- r81 实证（log_r81_focus.txt，build 4BB07420…；r81a.ps1）：1→2 无 cursor anim f= 采样（瞬跳）；3→1 采样 from=4→to=1（起点 cell4=(849,276)，应 cell3=(780,276)）；1→3 采样 from=2→to=3（起点 cell2=(711,276)，应 cell1=(642,276)）；2→5 采样 from=3（起点 cell3，应 cell2）；5→3 采样 from=6（起点 cell6=(642,351)=下一行，应 cell5=(918,276)）；r81 的 “anim start f=0 pos” 日志按 old−1 算（correct 期望）但与实际 fromI 不一致（自相矛盾：start 说 pos=cell5，采样 from=6）。
- R31 更正（我漏检/误签）：R31 §③ 把 r76 “cursor focus 5→2、from=6、f=1.0 pos=(652.3,339.8)” 当作 “cell6=(642,351)→cell2 (711,276) ✓ 公式”；实际 old=5=cell5=(918,276)，r76 的 from=6 正是本 off-by-one（起点 cell6=下一行），R31 未能识别，且 R31 附 2 的“位置公式正确”一并更正为：公式/时长对，但 from 索引 off-by-one + 相邻短路。EX668 ③ 的“红框起点”在 417fa5f 起即有此 bug（用户 EX670 ① 的另一半根因）。
### 修复（建议，最小）
- 统一 0-based：setSkinshipSelectedUniform 里 skinSelFrom = old - 1；selectFramePos：val fromI = skinSelFrom；if (fromI < 0 || fromI == toI || skinSelAnimT0 == 0L) return tp；val fp = skinCellPos(fromI.coerceIn(0,14))；日志 from=(fromI+1) 不变；anim start 日志 fp0 = skinCellPos(fromI)（=旧格=old 的格）；reset 仍 -1；确认/same 分支加 resetSkinshipSelectedUniform(n)（取消滑动=PC curEaseStat=0，snap 到目标格）；L 关面板可顺手清 pending nr（可选）。
- 修后验收（关键用例；应见 cursor anim f= 采样且 from=旧格）：1→2（from=1，cell1=(642,276) 起滑，不得瞬跳）；2→3（from=2，cell2=(711,276) 起滑）；3→4；5→2（from=5，起点 cell5=(918,276)，不得从 cell6=下一行起）；5→3（from=5）；2→5（from=2）；1→3（from=1）；4→1（from=4）；跨行 5→6（from=5 cell5 → cell6）；相邻/跨行/回跳均 30f 滑；f=0 pos=旧格、f=30=新格；连点 1→2→3→4→1（100ms）：每步 from=上一步目标且 f=0=上步格、name/圆钮仅最后 +500ms；中途回点 3→2：from=3；<500ms 同格确认：ok 一次、红框 snap 目标格（若加 reset）、无 name 重显/圆钮回现；确认中途/换套后重开/未确认关→重开/退房重进（首开=1）。
- 记录：r81a.ps1 的 step2 “中途中点 cell3” 实际因上一步 focus 已是 2 → 第二击成了确认（suit→ab）+ 之后才点 cell3（且相邻 2→3 无滑），需修后重测真正“点击后 <180ms 再点另一格”的中途场景。
- 给 Lead/用户解释：① 红线起点不对 = 两处：a) 重开面板被重置到第1格（已修）；b) 起点格算成“旧格+1”（相邻时干脆瞬跳，跨行时跳到下一行）——修 b 后起点=点击前选中格。
- R33 正文 §① “flat WIP 对照/结论：与 PC 口径一致、公式正确” 以此附更正；WIP/commit 复核以本附为准。

---

## 附 2：R33 终签（commit cb1f664；2026-12-30 02:05）—— ①②③ 通过；**可合并 main**

- 对象：temp/ex670-fix **cb1f664**（父 dc514d6；MainActivity + StageRenderer +30−9；工作树干净）；debug lite **3E7D4D8E9C1BF155753084022E04B6F8 / 442,090,377**（tablet 已装同包；证据=新包）；证据：log_r82_focus/log_r82b_focus/log_r82c_focus、r82_confirm_fast.png、r82_after_confirm.png、r82_accept.log（7/7）、r82_crash.log（0B）；recents 已清（intent 无 extras）。
- **① 通过（off-by-one 修复核对）**：代码：setSkinshipSelectedUniform skinSelFrom=old-1（0-based）；selectFramePos fromI=skinSelFrom、fromI==toI 同基、skinCellPos(fromI)、toI=(uniform-1)；日志 from=fromI+1；anim start fp0=skinCellPos(old-1)（=实际起点，自洽）；reset 仍 -1。实测（log_r82_focus/log_r82b 新事件；注意 log_r82_focus 混入 r81 旧 build 残留行——5→3 from=6/pos=(668.6) 为旧行，新事件 5→3 from=5 pos f=1.3=(891.4,276) ✓；建议后续 Grab 前 logcat -c 等 150ms 或按时间戳过滤=证据卫生小项）：1→2 from=1 start (642,276) 有 anim ✓；2→3 from=2 start (711,276) ✓；3→4 from=3 start (780,276) ✓；4→5 from=4 start ~(849) ✓；5→2 from=5 start (918,276) 采样 from=5 f=1.7 pos=(866.3,276) → f=30 (711,276)，**不是 cell6=(642,351)** ✓；5→3 from=5 start (918) 采样 f=1.3 (891.4) ✓；2→5 from=2 start (711) ✓；1→3 from=1 start (642) ✓；4→1 from=4 start (849) ✓；5→6 跨行 from=5 start (918,276)→(642,351) ✓（r82b）；相邻 1→2/2→3/3→4/4→5 均不再瞬跳（有 anim 采样）✓；每步 f=0=旧格、f=30=新格、easeOutQuint 采样一致。
- **② 通过**：连点 13 击（1→2→3→4→1 等）：focus 链每步 from=上步目标、f0 各=上步格；name bubble show 仅最后 1 次（无旧 nr 覆盖）✓；中途 6→3 后 200ms 点 2：focus 3→2 from=3 start (780,276) ✓；同格确认 <500ms（focus 5→3 后 +120ms 再点 3）：se ok @uniform 3 一次、无 name at slide end、suit→ac、confirm btn hide/hide start/hide done；r82_confirm_fast.png 我目视：红框 cell3（ac 制服）、无圆钮、无 name ✓（confirm/same 分支 resetSkinshipSelectedUniform(n) 取消滑动=snap 目标格，贴 PC curEaseStat=0）✓；same-suit 无 ok ✓；L 关面板取消 pending nr + hideSkinshipUniformName（选 4 未确认→L 关→无 name show→重开 sel=4? 实测 sel=5 same=false 不滑→点 2 from=4 start (849,276) ✓）；换套后重开：L 关→R 开 panel open sel=2 same=true 不滑；点 3 from=2（r82_after_confirm.png 我目视：红框 cell2（ab 制服）、无圆钮、无 name）✓；退房重进/冷启：首开 sel=1 same=true 不滑 ✓。
- **③ 通过（PC 背景解释，按 R33 附已核）**：fukidashi=icon1（0017 tex#001 407×115、fukiPos(-76,128)、207、priority4、normal1f/show17f/hide13f）+ レイヤ1 type1=area（文本排版/命中，不绘制）；无其它可见背景；文字 ExConsole 独立 0xFF303030；点两行 y≈62/94–96、x=45+32k（11 列/周期 32）、仅 0.5–2 灰阶；PC 960×544=1:1 所以原图点可见；flat 2.08× 双线性+207 洗淡 → 整图烘焙（d*9 cap22/avg10）恢复可见；给用户解释文案见 R33 §②。notes EX670 节已含根因 1/2、r82 证据、PC 差异、CostumeSelectFunction 勿混、--ei flatpose/like 仅调试。
- **回归/记录**：r82_accept 7/7 PASS；r82_crash 0B；recents clean（intent 无 extras）✓；emulator 未复测（记录）；PC 差异记录（红框 21f+9f 空/popup 5f 渐隐/flat 30f+立即隐；重开 name 立即显示；首开 PC show pop）；r82_focus 混入 r81 旧行（证据卫生，新事件已核）；R31 更正（EX668 ③ 红框起点 off-by-one 自 417fa5f 起存在；R31 误签→本附/前附已更正）写入 notes/docs；承 R31/R32 其余未闭合。
- **最终判定：EX670（cb1f664；debug lite 3E7D4D8E9C1BF155753084022E04B6F8 / 442,090,377）—— ①②③ 通过；可合并 main（附上述记录）。** R33 正文+附+附 2 为完整审查链。
