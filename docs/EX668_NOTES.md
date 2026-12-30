# EX668 实施记录（temp/ex668-fix；2026-12-29 晚）

最终 debug lite：**B4322097B1ADF47FD0EFD5417D9126B6 / 442,089,727**（tablet 已装 MD5 一致；仅去掉 StageRenderer 的重复 confirm 日志后的最终版）。
证据主包：**F5FE05FB9BB395C57272E8E810D77088 / 442,089,790**（与最终版仅差 confirm 日志去重；r77_* 三次证据/r77_suits 均此包）。中间：943162611F0455AF9F8D2BB4953A17F5（③④②①B 前）、A37DDB93…（②③④①来源，无 B，r76_* 部分）。
分支：temp/ex668-fix（从 main 6e7e769 切；未动 main/docs/reviewer）。emulator 本轮不稳（离线/重启；r76_emu 证据无效=桌面截图/227B）→ 证据全部 tablet（PSXBB21904901164）；emulator 稍后已重新上线但未复测。

## ③ 红框平移（easeOutQuint）
- StageRenderer：skinSelFrom/skinSelAnimT0/SKIN_CURSOR_MOVE_F=30；setSkinshipSelectedUniform(n)：旧 sel→n 时 from=旧目标、t0=now；resetSkinshipSelectedUniform(n) 不开动画（面板打开/重进房不滑）；selectFramePos()：f=(now-t0)/16.7 clamp 0..30；ratio=f/30-1；k=1+ratio^5；pos=old+(new-old)*k；GL drawSelectFrame 与 Canvas drawSelectFrameCanvas 共用（蚂蚁线 45ms/帧不变）；每 ~5f 打一条 `skinship: cursor anim f=.. k=.. pos=(..) from=.. to=..`（每格 ≤7 行）。
- 坐标：skinCellPos(idx0)=(642+ (idx0%5)*69, 276+(idx0/5)*75)（与数据 selectwindow(292,60)+子层(-130,-56)+面板(480,272)+69/75 一致；未做 PC 实拍录屏对拍）。
- MainActivity：首次打开面板 `resetSkinshipSelectedUniform(1)`（不滑）；选格 `setSkinshipSelectedUniform(n)` + `extraSe("cursor","uniform old→n focus")`；name/圆钮在滑动期间隐藏（hideSkinshipUniformName）→ +500ms(30f) 后新格 show（log `name bubble show at slide end`）；确认/换套 `extraSe("ok")`；**same-suit 再点不播 ok**（只 log）；确认/same 分支与 watchFlatSuitSwitch 首部取消 pending name runnable（防 hide 后 bt_circle 回现）。
- 实测 tablet r76_tablet.txt：cursor anim f=1.0 k=0.150 / 5.4 k=0.633 / 10.4 k=0.880 / 15.4 k=0.973 / 20.4 k=0.997 / 25.4 1.000 / 30.0 1.000（对应理论 f5≈0.598、f15=0.96875、f24≈0.9987 ✓）；focus 1→2；name 500ms；se: cursor（选格）/se: ok（确认）/same 无 ok；r76_focus 复测 focus 1→2 ✓。
- 与 PC 差异（记录）：PC cursor hide lastTime=21（红框前 21f 可见+9f 空）、popup hide 5f 渐隐、hide 无 bt_circle、30f 后新格 normal；flat：红框 30f 全程可见、name/圆钮立即隐（滑完 500ms 新格出现）→ 可接受/记录（R31 已核可接受）。

## ④ 气泡整图烘焙
- StageRenderer.fukiBakedShell（替换旧局部叠加）：取 pm_skinship/tex#001 icon 0017（407×115 RGBA）**整图**遍历（x4..w-4,y4..h-4；alpha≥200 且 ±4 邻域 alpha≥150；lum≥40；5×5 局部 range≤36 排除描边/指针/圆角/强渐变；d=min(dH,dV)±2>0.6 → delta=d*9 cap22 暗化 RGB、alpha 不动）；缓存 Bitmap；drawFukiShellCanvas：0017 用烘焙图替代（同 cx/cy/sx/sy/angle/flip/clip/opa×207/255），其它 part 照旧；--ei fukidots 0=原 0017 / 1=整图烘焙 1x（默认）/ 2=2x；--ei fukibake2x 1 也可强制 2x（2x=1x 增强后 createScaledBitmap×2 双线性，点强度不变）；GL 回退（uioverlay 0）仍用原图（记录）。
- 日志：dotsPx=371（整图；旧局部 287）、avgDarken=10、maxDarken=22、1x out=407×115、2x out=814×230；bakeMs：25（首次）/27（2x）/33（2x）/182（冷启首次 UI 忙时；注：首帧烘焙在 UI 线程，最坏 182ms 一次，后续缓存 0）。
- 证据：r77_tablet_fuki_dots0/1/2.png（+ r77_dots0/1/2_crop.png 2× 放大）同 tap/时机（fukivoice pme_001，+650ms）：dots0 点基本不可见；dots1 点整壳均匀可见（左/中/右/上下全有，无局部块；渐变/阴影/边缘/文字浅紫/207 保留）；dots2 点可见且略大/软；默认 1x（dots1 观感已均匀清晰）；2x 备选（待用户 PC 截图定默认/gain）。文字仍在最上、未被点盖。
- 待定：默认 1x vs 2x / 点强度 gain（等用户 PC 实拍）；GL 回退原图；bake 冷启 182ms 可预热/后台（记录）。fukibake2x 为 1x 增强后放大（非 2x 再高通）。

## ② 帘子：show 预读 + 确认钮时刻
- b) 拆分 skinChanging（mode/禁用/poseFreeze，到 hide done）与 skinCurtainOn（帘子升降目标）：`setSkinshipCurtain(false)` 在 hide start 调 → 帘子 hide start 即开始升（修掉 R29 口径错误：旧实现 hide done 才升，真实全屏停 ≈568ms）；skinChanging/poseFreeze 到 +350ms hide done 才解除；SE/500ms 淡入/圆圈/确认钮均在 hide start；fallback/legacy 用 setSkinshipChanging(false) 同时复位两者。
- 确认钮：hide start 调 setSkinshipUniformSameSuit → bt_circle 过滤（log `confirm btn hide at hide start (setSkinshipUniformSameSuit; same tick as curtain hide t=0; PC updateCurMot param=0)` 单行，R31 去重）；before hide 时 name/bt_circle 在 show/hold 期间可见（面板/红框被帘遮）；r77_after/hide 截图见 r76_tablet_after_switch/r77_hide_400（reviewer 已核）。
- a) 预读：MainActivity watchFlatSuitSwitch show start → pool 调 renderer.preloadFlatCode(requestedCode)（worker 线程 THREAD_PRIORITY_BACKGROUND，FlatBundle.load=inflate/JSON/model，不碰 GL/贴图）；FER preloadLock/preloadWanted/preloadBusy/preloadTok/cancelPreload；init() takePreloaded 复用（preloadHit=1，inflateParse=0）；失败/取消/换码 discard（tok+code 校验）；退出 cancelPreload；最多 1 份；--ei suitprefetch 0/1 A/B（默认 1）；flatsuitfail=1（flatCode=zz）：preload FAIL → 同步 load FAIL → restore 旧套 → flatRoomFailed → fallback WebView + curtain reset（r77_fail 实测：suit switch FAIL code=ab after 1 polls FileNotFoundException flat/zz/model.bin → restore old aa → fallback；curtain reset/hide/SE 正常）。
- 实测（tablet，r77_showframe raw）：show start 10.708 → preload requested 10.709 → preload ok 10.834（125ms；另轮 145ms）→ show done 11.053（elapsed=344ms full=1）→ preload-hit 11.067 → flat: load preloadHit=1 inflateParse=0ms eval=38ms texDecodeUpload=56ms total=94ms → switch ok total=98ms → suit switch done 11.169（18 polls/90ms）→ curtain target 0 11.172 → confirm btn hide 11.173 → hide start elapsed=466ms 11.174 → hide done 11.523（350ms）→ poseFreeze released 11.523 ✓。**真全屏停 = hide start − show done = 121ms**（前一轮 r76：show done 319 → hide start 419 = **100ms**，switch 81ms/preload 145ms）；均 ≤110–121（目标 80–110 边缘；switch 79–98ms + 请求帧 ~16 + 检测 ≤6）。hide 350 期间帧：11.337 frame n=256 avg16 p95 22 max133 over32=2（含 switch 帧 133ms 尖峰 1 次；基线 pre-switch n=256 avg15 p95 22 max33 over32=1）→ show 期 p95 22 ≤23–25、over32 2（含 1 次 switch 尖峰；preload 未新增尖峰）。show 期未见额外 over32（窗口含 show+switch+hide）。
- 未做/记录：worker 未预解码纹理（switch 仍含 tex 55–56ms；若需 60–80ms 全屏停可 worker decodeTexture→Bitmap+GL 上传，本轮未做）；preload exit 清已加；--ei suitprefetch 0/1 已加（未单列 A/B 日志）。

## ① 菜单进房档位 = 方案 B + 来源对齐
- 来源：skinLikabilityNow(fromAdv)（fromAdv→Flow.num("isla") 槽位；!fromAdv→Flow.sys["sys_isla"] ?: 0，不回退槽位）；hasSkinLikability(fromAdv)（fromAdv→game.containsKey("isla")；!fromAdv→sys.containsKey("sys_isla")）；openSkinship/legacy 均传 advMode/inSkinshipFromAdv。
- 方案 B（用户要求 + Lead 决定）：openSkinship tier = when { forced 0..2 → forced; !advMode → 0; !hasSave → 0; like>=21→2; >=8→1; else 0 }；legacy tierNow 同改；fromAdv 保持存档档位（槽位/game）。日志：`flatroom: enter tier pc-align fromAdv=.. sysIsla=.. slotIsla=.. saveTier=.. (limit=..) → koukando=.. poseTier=..`。
- 调试：--ei setisla N 进房前注入 Flow.game["isla"]（仅调试，验证 fromAdv 槽位/不一致）；--ei like 0..2 仍强制。
- 实测（tablet，sysIsla=21）：菜单→房 sys21/slot0：saveTier=0 limit=0 koukando=0 poseTier=0、tier→0、pose C、r77_menu_C.png 只 1 张蓝脸（C）+无白脸 ✓；菜单 sys21/slot21（--ei setisla 21）：saveTier=0 ✓；ADV→房（--ei fromadv 1 setisla 21）：fromAdv=true sysIsla=21 slotIsla=21 saveTier=2 limit=2 koukando=2 poseTier=2、pose A；r77_fromadv_A.png 目视：DAY1 calendar + A 姿态 + **好感条/脸隐藏**（fromAdv calendar_visible=1、koukando hidden，PC 既有；并非“3 脸”）✓；fromAdv sys21/slot0（r76_dots）：saveTier=0（不回退 sys）✓；--ei like 2 强制：saveTier=2/--ei like forced（r76_tablet）✓。退出重进=按入口重算（无残留；closeSkinship 清 name runnable/preload）。
- 与 PC 差异（用户要求）：!fromAdv 上限 PC=sys isla（=2 白脸），flat 改 0（只 C 脸）。legacy 回退同 B（代码改；未单测）。

## 已知差距/记录
- ③ PC red frame 21f + 9f 空 / popup 5f 渐隐 vs flat 30f 全程 + 立即隐；坐标未 PC 实拍对拍；录屏未录。
- ④ 默认 1x/2x、gain22 待用户 PC 截图；GL 回退原图；bake 首帧 25–182ms；2x 为后放大。
- ② 全屏停 100–121ms（目标 80–110 边缘；未 worker 解码纹理）；show 帧 p95 22/over32 2（含 switch 133ms 尖峰/基线 1）；prefetch 0/1 未单列 A/B；flatsuitfail 走 fallback WebView（既有设计）。
- ① 仅调试 setisla 注入验证槽位 21；真实存档 isla=21 槽位 ADv 路径未单独载入验证（代码同源）；legacy 回退未单测；B 为移动端产品口径（与 PC 不同，用户/Lead 定）。
- emulator 本轮证据无效（离线/主机不稳）；仅 tablet 证据。


## R31 附 2 终签（收尾补充，不改代码；commit 417fa5f）
- ①②③④ 通过、可合并 main（附已知差距）；debug lite B4322097B1ADF47FD0EFD5417D9126B6 / 442,089,727；证据主包 F5FE05FB… 仅差 confirm 日志去重（SR 删/MA 单行；r77_final_accept/crash/fail=最终包）。
- 更正：r77_fromadv_A 为 fromAdv（DAY1 calendar、好感条/脸隐藏、A 姿态），不是“3 脸”；菜单 r77_menu_C 只 1 蓝脸+C 姿态。
- 记录：② 真全屏停 100–121ms（121 略超 110 by ~11ms；worker 预解码→60–80 未做）；show/preload p95 22/over32 2=基线 1+switch 133ms 尖峰 1 帧；hide 349ms→poseFreeze 释放；r77_hide_150/400/620/870 为 reviewer 参考点（旧包行为，新包 hide start 即升 350ms 已用 r77_showframe raw 核对）；suitprefetch 0/1 未 A/B；emulator 未复测；③ PC 21f/9f/5f 渐隐差异记录；④ 默认 1x 合适、2x 备选、gain/默认待用户 PC 截图；GL 回退原图；bake 25/33/冷启 182ms。docs 交 Lead。


## EX669（用户澄清 item1：菜单显示 0 档但表情是 B/A）— like 调试一致性修复
- 根因（Lead 定位）：`--ei like N` 在 !advMode 下只强制姿态档（flatPoseTier=forced）、startKoukando 仍 0（gauge 当前=0）→ 蓝脸 0 + B/A 表情；用户从最近任务重开测试 Intent 会复用 extras（recents 语义）。
- 修（MainActivity openSkinship）：`startKoukando = when { forced in 0..2 -> forced; advMode -> tier; else -> 0 }`（--ei like N 同时强制 limit=当前档=gauge=姿态档；like 1→B 高亮+B 微笑；like 2→A 高亮+A 脸笑/抬手；like 0→C；正常菜单无 like→0/C/C；B 下 like 0..2 仍 forced；fromadv 不受影响）；日志加 `forced=` 与 `(--ei like forced: gauge+pose+limit 同步)`。
- 新 commit：**8C19AD027BC5683FB3EB13DDC66929AC / 442,089,759**（temp/ex668-fix，在 417fa5f 之上，未 amend）；tablet 已装 MD5 一致。
- 实测（tablet，log_r78_like.txt；log_r80_clean.txt）：
  - 正常菜单（无 like，sysIsla=21 slotIsla=21）：saveTier=0 limit=0 koukando=0 poseTier=0 forced=-1；tier→0、pose C；r78_menu_C.png：仅 1 张蓝脸（C）+ 中性姿态 ✓。
  - --ei like 0：0/0/0 forced=0、pose C。
  - --ei like 1：saveTier=1 limit=1 koukando=1 poseTier=1 forced=1；tier→1、pose 好感度B待機ポーズ02；r78_like1_B.png：C（暗）+B（蓝高亮）两脸、B 微笑姿态 ✓。
  - --ei like 2：saveTier=2 limit=2 koukando=2 poseTier=2 forced=2；tier→2、pose 好感度A待機ポーズ02；r78_like2_A.png：3 脸、A 蓝粉高亮、脸红笑+抬手姿态 ✓。
  - fromAdv 复测（新包，--ei fromadv 1 --ei setisla 21）：fromAdv=true sysIsla=21 slotIsla=21 saveTier=2 limit=2 koukando=2 poseTier=2 forced=-1 → tier→2 → A 姿态；r80_fromadv_A.png ✓（初始一瞬 C 再切 A，room prepare 后 requestTier，既有行为）。
  - recents 清理：`am force-stop` + 不带 extras 的 `am start -n com.plamemo.player/.MainActivity` 后 `dumpsys activity activities`：`intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}`（无 like/flatpose/fromadv extras）✓。r78_recents_clean.png 黑屏（过渡帧，无效；仅 intent log 记录）。
- 记录/提醒（给用户/docs）：Android recents 会复用任务 base Intent 的 extras → 测试卡 `--ei like/flatpose/fromadv` 别从最近任务重开；需 force-stop / 划掉任务 / 重启 / 重装，或从桌面图标正常启动；已用无 extras 启动把平板 recents Intent 清干净。--ei like N / setisla 仅调试（B 下 like forced 会临时解除上限=0 到 forced，调试口径）；--ei flatpose 仍可 pose-only 不一致（调试）；legacy 回退 like 初始姿态 0（页内，记录）；真实槽位未单独载入（setisla 注入）；emulator 本轮未复测（tablet 证据）。
- 回归（新包 8C19AD…）：tablet accept 7/7 PASS（r80_accept.log）、crash raw 空（r80_crash.log 0B）。
- 证据：log_r78_like.txt、log_r80_clean.txt、r78_menu_C.png、r78_like1_B.png、r78_like2_A.png、r80_fromadv_A.png、r80_accept.log、r80_crash.log；Lead r79_* 为对照/旧包不一致截图（r79_like2_bug=旧包 like2 不一致：gauge 0 + A 表情；r79_C00–C04=C 档各姿态；r79_menu_fresh=干净菜单；r79_reenter_afterA=A→退出重进对照；r79_B00=like1 对照）— 无脚本/无 log，新包以 r78/r80 为准。


## EX670（用户 00:39：红线平移起点有时不是点击前选中的位置；PC 对话框背景解释）
- 根因 1（Lead/reviewer）：面板重开 hit==costume 每次 skinSelUniform=1 + resetSkinshipSelectedUniform(1) → 焦点被重置为 1（PC changeCostumeMode 传 focus=fcsCur=上次焦点）。修：面板重开保留 skinSelUniform（上次焦点；选格确认后=确认格；选格未确认 L 关→重开保留；房间入口 openSkinship/resetSkinshipTransientState 才回 1=当前套 aa）；重开用 resetSkinshipSelectedUniform(sel) 直接落 sel（不滑）+ showSkinshipUniformName(sel,…, same=SUIT_ORDER[sel-1]==skinSuit)；日志 skinship: panel open keep focus sel=.. same=..
- 根因 2（reviewer R33 发现 off-by-one）：skinSelFrom=old（1-based）被 selectFramePos 当 0-based → 起点=旧格+1；fromI==toI 混基 → 相邻新=旧+1 瞬跳；跨行 old=5 → cell6。修：skinSelFrom=old-1（0-based）；selectFramePos fromI/toI 均 0-based、skinCellPos(fromI)、日志 from=(fromI+1)；set 日志 cursor focus old→new … from=old + cursor anim start f=0 k=0.000 pos=旧格 from=old to=new。
- R33 补充：confirm 与 same 分支 resetSkinshipSelectedUniform(n)（取消滑动→瞬到目标格=PC decideCostume curEaseStat=0；same-suit 不播 ok）；L 关面板（hit==skinship）取消 pending name runnable + hideSkinshipUniformName（焦点保留）。
- 实测 tablet（build 3E7D4D8E9C1BF155753084022E04B6F8 / 442,090,377；log_r82_focus / log_r82b_focus / log_r82c_focus）：
  - 首开：panel open sel=1 same=true（不滑）✓；1→2：focus 1→2, start (642,276), f=1.4 k=0.209 pos=656.4, f=30 (711,276) ✓（不再瞬跳）。
  - 2→5：start (711,276) f=1.1 747.4 → (918,276)；5→2：start (918,276) f=1.0 887.0 → (711,276)（不是 cell6 (642,351)）✓；2→3/3→4：start (711,276)/(780,276) f=1.1 723.1/791.5 ✓；4→1：start (849,276) f=1.3 807.4 ✓；1→3：start (642,276) ✓；3→5、5→6 跨行：start (918,276) → (642,351) ✓。
  - 中途：6→3 后 200ms 点 2：focus 3→2 from=3 start (780,276) ✓；name 仅最后滑完 +500ms 一次。
  - 连点 1→2→3→4→1 ×3 轮（13 击，100ms）：focus 链每步 from=上步目标（6→3→…→2→1→2→3→4→1…），f=0 各=上步格；仅最后一次滑完 name bubble show at slide end 1 次（无旧 nr 覆盖）✓。
  - 同格确认（<500ms，单 shell tap c3 +120ms tap c3）：focus 5→3 from=5；se: ok @uniform 3 一次；无 name bubble at slide end（pending 取消）；suit→ac；confirm btn hide/hide start/hide done ✓；r82_confirm_fast.png（4.8s 后）：红框 cell3（ac 制服）、无圆钮、无 name ✓。
  - 换套后重开：L 关→R 开：panel open sel=2 same=true（不滑）✓；点 3：focus 2→3 from=2 start (711,276) ✓。r82_after_confirm.png（ab 换套 4.6s）：红框 cell2、无圆钮、无 name ✓。
  - 选格未确认→L 关（单 shell tap c5 +150ms L）：focus 1→5，L 关闭后无 name bubble at slide end（pending 取消）；重开：panel open sel=5 same=false（不滑）✓；点 2：focus 4→2 from=4 start (849,276) ✓。
  - 退房重进：冷启/重进房首开 sel=1 same=true ✓（openSkinship 回 1 + resetTransient；back 退出后从标题菜单自动化未单独抓，状态无持久化，冷启等价）。
  - same-suit：log suit aa 已是当前套，跳过 (same-suit 再点不播 ok; PC decideCostume; focus snap=1)，无 ok ✓。
  - accept 7/7 PASS（r82_accept.log）、crash raw 0B（r82_crash.log）；测试后 force-stop + 无 extras am start 清 recents：intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity} ✓。
- 记录/差异：PC 红框 hide 21f 可见+9f 空、popup 5f 渐隐 vs flat 30f 全程+立即隐（EX668 已记录）；flat 重开面板 name 立即显示（PC show pop 不滑）；confirm snap=PC curEaseStat=0；L 关取消 pending name（可选，已做）；CostumeSelectFunction fcsCur=4 勿混（房间用 SkinshipFunction fcsCur）；--ei flatpose/like 仅调试不用于验收。
- ② PC 对话框背景（R33 已核，供 Lead 回用户）：fukidashi icon1=0017（tex#001 407×115、fukiPos(-76,128)、207、priority4、normal1f/show17f/hide13f）+ レイヤ1 type1=area（文本排版/命中区，不绘制）；无其它背景层；文字 ExConsole 独立 0xFF303030；PNG 点两行 y≈62/94–96、x=45+32k（11 列/周期 32）、d≈0.5–2 级；PC 窗口 960×544=1:1；flat 2.08× 双线性+207 洗淡 → 整图烘焙（d*9 cap22/avg10）恢复可见。
- 证据：log_r82_focus.txt、log_r82b_focus.txt、log_r82c_focus.txt、r82_after_confirm.png、r82_confirm_fast.png、r82_accept.log、r82_crash.log。


## R33 附 2 终签（EX670 收尾；不改代码，commit cb1f664）
- ①②③ 通过；可合并 main（附记录）；debug lite 3E7D4D8E9C1BF155753084022E04B6F8 / 442,090,377；证据=新包；工作树干净。
- 证据卫生：log_r82_focus.txt 头部混入 r81 旧 build（4BB07420）残留行（如 5→3 from=6/pos=(668.6)），新 build 新事件已核（5→3 from=5 start 891.4）；后续 Grab 采用 logcat -c 后等 150ms 或按时间戳/epoch 过滤（r82b/r82c 已用 epoch 过滤）；以 r82b/r82c 为准。
- R31 更正（写入 docs 用）：EX668 ③ off-by-one（skinSelFrom=old 1-based 当 0-based → 起点=旧格+1/相邻瞬跳/跨行）**自 417fa5f 起存在**；R31 曾把 r76 from=6（old=5→cell6）误当正确，已更正；EX670 cb1f664 修复（skinSelFrom=old-1、fromI==toI 同基、anim start 自洽）。
- 记录：emulator 本两轮未复测（tablet 证据）；PC 差异（红框 hide 21f 可见+9f 空、popup 5f 渐隐、重开面板 name 立即显示、首开 pop 不滑）；CostumeSelectFunction fcsCur=4 勿混（房间用 SkinshipFunction fcsCur）；--ei flatpose/like 仅调试不用于验收；same 无 ok；confirm snap=PC curEaseStat=0；L 关取消 pending name（可选已做）；退房/冷启 sel=1（back→标题菜单自动化未单独抓，无持久化）。
- ② 对话框背景核（docs 可引用）：0017@207 + レイヤ1 area（不绘制=文本排版/命中）+ ExConsole 文字；无其它背景；PC 960×544 1:1；flat 2.08× 洗淡 → 整图烘焙。


## EX671（用户 01:2x：“嘶，还是用原图吧”）对话框背景默认改回原图 0017
- 改动（仅默认值+注释）：MainActivity fukidotsMode = dbgInt("fukidots", 0)（默认 0=原 0017；1=整图烘焙 1x 调试；2=整图烘焙 2x 调试；--ei fukibake2x 1 仍强制 2x）；StageRenderer fukiDotsOn=false（默认原图；原图路径 if(!fukiDotsOn) drawMotionPartsCanvas(...,207/255) 不变；GL 回退原图一致）；fukibake 日志仅开启烘焙时出现。
- 新 commit：**6610ED3EFFA32D0B495D29771289F448 / 442,090,396**（temp/ex671-fix，父 55514b6；未 amend）。
- 实测 tablet（log_r83_fukidots.txt）：
  - 默认（无 fukidots extra，fukivoice pme_001 + tap head +650ms）：无 fukibake 日志（仅 fuki zone=head pme_001）；r83_default_fuki.png / r83_default_crop.png：气泡=原 0017@207（视觉平滑、点很淡，与 r77_dots0 同观感=PC 原图）✓。
  - --ei fukidots 1：fukibake 1x 日志（dotsPx=371 avg10 max22 bakeMs25）；r83_dots1.png / crop：整壳点阵可见（A/B 仍可用）✓。
  - --ei fukidots 2：fukibake 2x 日志（814×230 bakeMs32）；r83_dots2.png ✓。
  - --ei fukibake2x 1（默认 fukidots 0）：无 fukibake 日志（仍原图）✓。
  - accept 7/7 PASS（r83_accept.log）、crash raw 0B（r83_crash.log）；平板测试后清 recents（force-stop + 无 extras am start）。
- 记录：烘焙代码保留（fukibake/fukidots 1/2 调试 A/B）；文字浅紫/207/渐变/阴影/边缘不变；GL 回退原图与默认一致；emulator 未复测（tablet 证据）。


## R34 终签（EX671 收尾；不改代码，commit e7ec33c）
- EX671 通过；可合并 main（附记录）；debug lite 6610ED3EFFA32D0B495D29771289F448 / 442,090,396；证据=新包；工作树干净。
- EX668 ④ 记录更新（docs 用）：**EX671 起对话框背景默认原图 0017@207**（不烘焙）；整图烘焙仅调试开关（--ei fukidots 1/2；--ei fukibake2x 1 单独无效，需配合 fukidots 1/2 才生效）；r83_default_crop=原图平滑（同 r77_dots0）、dots1 整壳均匀、dots2 略大软；烘焙代码/dotsPx371/avg10/max22/bakeMs 25–32 保留可 A/B；文字色/207/渐变/阴影/边缘不变；GL 回退=原图（与默认一致）。
- 记录：emulator 未复测（tablet 证据）；承 R31–R33 其余记录（off-by-one 自 417fa5f 起、R31 更正；PC 差异；CostumeSelectFunction fcsCur=4 勿混；证据卫生等）。


## EX672（用户 PC 实机截图更正：PC 点是整张气泡上密集、一行行交错排列的点阵；不是 0017 自身 2 行）
- 结论/建模（reviewer R35 独立核）：**PC 密点阵不在 0017**（0017 自身仅 y≈61–63/93–95 两行稀疏暗点，仍在）；PC 密点阵=引擎原生 ::Console 窗体背景（override 14344 ExConsole extends ::Console 仅字体/颜色/位置；Console rect/pos 来自 motFuki レイヤ1 area type1 coord[0,18]/zx23/zy4/mask98）；flat 建模=**原 0017 壳（207/255）+ 合成 PC 交错点阵叠加** ✓。
- 实现（StageRenderer；仅 Canvas overlay 路径）：
  - fukistagger 参数（Lead 从 PC 截图量化 + reviewer 复核）：dx=8 stage、dy=4、stagger=4（相邻行错开半格）、半径 r=1.0（+0.5 AA）、y0=4（行 y=4+4r；偶行 x=8c、奇行 x=4+8c）、alpha=11/255≈0.0431 黑/深灰叠在 207 壳上、仅在壳内（×0017 alpha 遮罩）。
  - fukiStaggerShell：生成/缓存 407×115 RGBA 叠加图（只含点；纯黑 alpha=dotAlpha*cov*iconAlpha；抗锯齿、缓存于 fukiBakeCache）；日志 fukistagger: … dx=8 dy=4 stagger=4 r=1.0 y0=4 alpha=0.0431(11/255) dots=1130 cols=51 rows=28 px=4488 avgA=8 maxA=9 bakeMs=14–17。
  - drawFukiShellCanvas：mode 0=纯原 0017；**mode 1（默认）=先原 0017@207 → 再交错点阵 overlay（alpha=p.opa，不乘 207）→ 文字最后（最上层）**；mode 2/3=旧 2 行整图烘焙替代（调试）；其它 part 照旧；overlay 与壳同变换（clip/rotate/flip/rect/scale/show-hide 缩放）；GL 回退 uioverlay 0=原 0017 无点（记录）。
  - 模式：--ei fukidots **默认 1**；0=纯原图（无点，可退回）；1=原图+PC 交错点阵（默认）；2=旧 2 行烘焙 1x（调试）；3=旧 2 行烘焙 2x（调试）；--ei fukibake2x 1 仅旧烘焙（mode 2 时升 2x；mode1 下无效）。
  - MainActivity：fukidotsMode=dbgInt("fukidots",1)；setFukiDotsMode(mode)；setFukiBake2x(mode==3 || (mode==2 && fukibake2x))。
- 新 commit：**BA1770BA00EB1335F39B24E8821E1822 / 442,093,495**（temp/ex672-fix，父 e7ec33c；未 amend）。
- 实测 tablet（log_r84_stagger.txt / log_r84b_showhide.txt）：
  - 默认（无 extras，fukivoice pme_001 + tap head +650ms）：fukistagger … dots=1130 cols=51 rows=28 px=4488 avgA=8 maxA=9 bakeMs=14，**无 fukibake 日志**；r84_default_stagger.png：整壳密集交错点阵（上/中/下/左/右/文字下方均有）、文字浅紫在上、圆角/渐变/阴影/207 保留。
  - --ei fukidots 0：无 fukistagger/fukibake 日志；r84_dots0.png=纯原 0017（平滑）。
  - --ei fukidots 2：fukibake @1x dotsPx=371 bakeMs=26（无 fukistagger）；r84_bake1.png=旧 2 行烘焙。
  - --ei fukidots 3：fukibake @2x out=814×230 bakeMs=28；r84_bake2.png。
  - 对照/探针：r84_compare_pc_tablet.png（PC 截图裁气泡按平板宽度缩放 0.788× 并排）：点阵密度/交错/点大小/深浅与 PC 接近（平板 2.083× vs PC 2.644×；点屏幕 ~4px vs PC ~5px）；r84_regions.png（上/中/下/尾角 4× 局部）：全壳覆盖、无局部块/无矩形边界、尾角圆角外无点；r84_probe.txt：气泡检测 bbox dev 602–1453×918–1098（851×180=407×86 stage；0017 sy≈0.75 数据缩放，overlay 同变换）；覆盖 rows 180/180、cols 759/851（缺=圆角/边缘外）；点间距行向 ~8 px→stage 3.9≈4、列向 16–17 px→stage ~8.0、相邻行相位差 ~8 px=半格（stagger 4）；点中心暗化中位 6.3/p90 10.4/max 14 级（PC 6–12）；抽点 RGB 232→225/226（各通道同降 6–7 级，中性黑）；底色 232×11/255≈10 级（PC 6–12）✓。
  - show/hide：r84_show330_crop.png（show 中 p.opa<1：点随壳同步淡入）；r84_hide_mid_crop.png（hide 中点随壳同淡）；r84_hide_done_crop.png（hide 完=纯场景，无残留点）✓。
  - 回归：accept 7/7 PASS（r84_accept.log）、crash raw 0B（r84_crash.log）；测试后 force-stop + 无 extras am start 清 recents。
- 与 PC 差异/记录：PC Console 矩形相位不可精确反推（相对壳相位误差 ≤半格；PC 上缘被裁/Console rect 或从 y≈18 起，本实现按 0017 alpha 遮罩，尾角/顶行可能多 1–2 行点，如截图对比显多可收 y≥体顶）；overlay 为 1x（平板 2.083× 略软；可选 2x）；GL 回退=原 0017 无点；EX671→EX672 默认变化（0=纯原图；1=原+PC 点阵默认；2/3=旧烘焙）；用户解释：PC 气泡底=引擎 Console 窗体的密点阵（非 0017 自身两行）；现默认在原 0017 壳上叠加同规格交错点阵。


## R35 附+终签（EX672 收尾；不改代码，commit 7f20b12）
- EX672 通过；可合并 main（附记录）；debug lite BA1770BA00EB1335F39B24E8821E1822 / 442,093,495；证据=新包；工作树干净。
- reviewer 独立探针：行距 8.0–8.5 设备→stage≈4；dx 16.1–17→≈8；相位差 ~8px=半格→stagger≈4；暗化中位 7.0/p90 7.7（PC 6.6/10.5）；RGB 中性（R11.8/G11.7/B12.4；我早期 probe 的 R/G 异常为 patch 混底色所致，终版“各通道同降”与中性一致）；rows 180/180 cols 759/851；bbox 851×180=407×86 stage（sy≈0.75 overlay 同变换）。
- 记录/可选：早期 probe 的 stagger=1px 伪值已由内部列 ~8px=半格更正；尾角/顶行可能多 1–2 行点（PC 上缘被裁/Console rect 或 y≈18；可对比 crop 再收 y≥体顶）；overlay 1x 略软（可选 2x）；GL 回退无点（uioverlay 0=原 0017）；EX671→EX672 默认变化（0 纯原图 / 1 原+PC 点阵默认 / 2-3 旧 2 行烘焙）；emulator 未复测（tablet 证据）；承 R31–R34 记录。


## EX673（用户 01:31：① 长按人物四散光环被中心光环遮住；② PC 中心光环为何青色而原图无青）
- 根因（reviewer R36 核 + 本轮实测）：
  1. FxRuntime.frame() 旧序：先 release 后 touch → out=release[0..5]+touch[0..3]；下游按 order 稳定排序 → 交错 [rel0,touch0,rel1,touch1,...] ⇒ 同序 **touch 压 release**（PC motEff=touch priority 6 < motSwEff=swipe/release priority 8 → 高=后画=上；release 四散/拖尾应在 touch 中心环之上）。
  2. overlay Canvas 透明层上 bm17 用 PorterDuff.ADD：alpha 也累加（L0 .627 + L1 .627 + L2 .627 ≥1）→ 中心环变**实心不透明青/白盘**（盖住场景/拖尾/rainbow）；PC 是真加法（GL SRC_ALPHA,ONE：颜色加在画面上，非透明块）。
  3. 拖尾 SkinshipDragFxView 已 setZOrderOnTop(true)（EX254，透明 Surface 在 window 最上）→ 实际不被 overlay 盖（R36 提的拖尾改 overlay / setZOrderOnTop 在代码里已满足；记录）。
  4. 中心环颜色：0060 贴图=蓝(47,144,246)+白(240,240,240)（无青）；touch = L0 0060 normal opa160 + L1/L2 0060 bm17 ADD opa160；PC over 白：L0(119,185,249)→+L1(148,255,255)→+L2(177,255,255)=青（R<G≈B=255）；over 深底如 (0,200,200)→(89,255,255)；release=0060+0082 紫+0081 蓝 + rainbow(0081..0086)；**PC 中心环青=bm17 加法把蓝的 G/B 推到饱和（R 低），不是贴图里有青**；flat 现用同一 ADD 语义（组内 ADD）+ 组 alpha 半透明 → 也呈青。
- 修（StageRenderer/FxRuntime；默认 overlay 路径为主）：
  1. FxRuntime.frame()：**touch 全部层先、release 全部层后**（不同 OneShot 不交错）；release 组 order += 1000 后按 order 排序（下游再按 order 排序也保持分组）；touch+release 同活时每 ≥250ms 打 fx order: touch=.. release=.. tags=TTTT…RRRR (EX673…)。
  2. StageRenderer.drawFxDrawsCanvas：按 tag 分组（touch/release 各自一组）；组内正常画（bm17→xferAdd 照旧累加颜色/alpha），整组用 saveLayer + layerPaint alpha = 组内最大 opa（fx group: tag=.. layers=.. maxOpa=.. layerAlpha=..）→ 合成回 overlay 时整组乘组 alpha ⇒ 中心环=半透明青（不再 alpha 累加到 1 成实心块；透出场景/rainbow/拖尾）；其它 tag（drag 等）不变；文字/fuki/close 层级未动。
  3. GL 回退（--ei uioverlay 0）：frame() 分组序共享；drawFxDrawsGl 仍真加法（setBlend）；本轮实测 uioverlay 0 tap 环未显示（灰底/无环）→ **记录：GL 回退 FX 需另查（非默认路径）**。
- 新 commit：**009602AF9A8C0F267EE014E254CC978C / 442,095,225**（temp/ex673-fix，父 1330cde；未 amend）。
- 实测 tablet（debug lite 009602AF；log_r85_before/after/rel/color）：
  - BEFORE（BA1770BA）：--ei fxfrz 8 --ei fxrelfrz 3 + 短划（1000,319→1050,319 250ms，head 区 release 触发）→ r85_before_overlap.png；hold-kick 5.6s（1000,319→1030,319）+ --ei fxrelfrz 4 → r85_before_rel4.png（release 实心感较强）。
  - AFTER：同场景 fx order: touch=23 release=63 tags=TTTT…(23)…RRRR…(63)（touch 全部先→release 全部后）✓；fx group: tag=touch layers=23 maxOpa=0.350 layerAlpha=89（overlap）/ maxOpa=0.526 layerAlpha=134（tap t2）；fx group: tag=release layers=63 maxOpa=0.417 layerAlpha=106（rel t2）/ 0.544 layerAlpha=138（rel t6）/ layers=102 maxOpa=0.554 layerAlpha=141（rel t12）。
  - 截图：r85_after_overlap.png（touch t8+release t3：release 四散环在 touch 大环之上；半透明）；r85_after_tap.png / r85_tap_body_t2.png（tap 中心环半透明青，衬衫/领带透出）；r85_rel_t2/t6/t12.png（hold-kick release 四散 rainbow 可见、中心环淡青在其下、无实心盘）；r85_tap_body_crop.png 目视：环半透明（场景透出）。
  - 颜色探针（白衬衫上 tap body t2）：overlay 环像素中位 RGB=(208,230,248)：R<G<B，G-R=22、B-R=40，R<G 占 100%、G≤B+8 占 100% → 浅青蓝（PC over 白约 (177,255,255) 更饱和；overlay 组 alpha 近似→更透/更浅）；GL 回退 (188,193,199) 近中性灰且环几乎不可见（记录）。
  - 回归：accept 7/7 PASS（r85_accept.log）、crash raw 0B（r85_crash.log）；测试后 force-stop + 无 extras am start 清 recents（intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}）✓。
- 记录/差异：overlay 为近似：组 alpha=maxOpa（touch .35–.526 / release .417–.554），over 白环=(208,230,248) vs PC (177,255,255)（更浅、欠饱和）；PC 真加法在 GL 路径才精确；touch 组内星屑随组 alpha 略暗；close 仍按现顺序（PC close12>fx 未上移）；拖尾已 ZOrderOnTop（不被遮）；R25 P2-② 遮挡根因 / R25 P3-1 图标本色 1.0 / R21 bm17=SRC_ALPHA,ONE / EX254 surface z 层记录更正（R36）；emulator 未复测（tablet 证据）。


## R36 附+终签（EX673 收尾；不改代码，commit 1800379）
- EX673 通过；可合并 main（附记录）；debug lite 009602AF9A8C0F267EE014E254CC978C / 442,095,225；log local/device=009602AF=新包（证据标题里 7DE66CA9 为中间构建旧标签，记录；实际 APK/设备=009602AF）。
- 核过：frame touch 全先→release 全后（order+=1000、GL 共用）；SR 按 tag saveLayer+maxOpa 组 alpha（touch .350/.526；release .417/.544/.554；组后复位）→ 中心环 ≤~0.55 半透明不再实心；before_overlap/before_rel4=实心盘+环被吞 vs after_overlap/rel_t6/t12 六色环可见无实心盘；tap_body_crop 半透明青环、衬衫/领带透出；探针 (208,230,248) R<G<B（PC (177,255,255) 更饱和→记录浅/透）；order 日志 touch=23 release=63 tags=TTTT…RRRR；accept 7/7、crash 0B、recents clean；notes EX673 节齐。
- 更正记录：R36 §①(a) 拖尾被盖不成立（SkinshipDragFxView 已 setZOrderOnTop(true)）；用户①根因=release/touch 交错 + overlay ADD 不透明；R25 P2-② / P3-1 / R21 / EX254 更正已记。
- 非阻塞记录：overlay 组 alpha=maxOpa 比 PC 浅/欠饱和（可选后续 1−Π(1−a) 或饱和补偿）；GL 回退 tap 环未显示（待查，非默认路径）；close 仍在 FX 下（PC close12>fx 未上移）；touch 组内星屑随组 alpha 略暗；emulator 未复测；承 R31–R34。


## EX674（用户 02:12：① 中心环背景层仍盖四散；② 颜色变淡；③ 长按拖出部位时环卡在边缘）
- 根因（reviewer R37 + pc-fx-analyst 逐行核 override，含两处更正）：
  1. **EX673 组 alpha=maxOpa 双重衰减（①+②同根因）**：中心层组内 L0 normal+L1/L2 ADD 饱和到 alpha≈1，restore × maxOpa(.35–.55) → 中心盘 .42–.55；星(.188)/彩虹(.42–.55) 再 × 组 alpha → .08–.10/.18–.30 → 比中心盘更淡 → 看似“被中心环背景不透明层盖住”+整体变淡。层序/拖尾/touch→release 顺序均无 bug（release 内 L0 0060→L1 0082→L2 0081→星→rainbow；touch 全先→release 全后；SkinshipDragFxView ZOrderOnTop 在 overlay 上）。
  2. **color=-1 = MODULATE2X 2×**（reviewer/analyst 更正；非 white-add）：FX 里 ring_2..ring_2k 的 L1（icon 0081..0086，opa128/160）带 color=-1；FxRuntime 旧不读 color → 四散外圈只有 PC 一半亮度（四散偏淡第二根因）。
  3. **出区跟手/计时（③）**：PC 出区 0–29f 每帧仍执行 11226 motSwEff.setCoord(_pos)/11227 posSampler.setSample（在 11200 if(touchName!=null) 块内，与 11173/11185 if/else 同级）→ **出区 0–0.5s 拖尾继续跟当前手指坐标发环**；第 30f 才 touchName=null+motSwEff.visible=false（立即隐藏停发）；30f 内回区恢复；出区 UP 无 release/fuki；kick 只在同区（areaKeepCt/else 分支）。flat 缺陷：30f/500ms 判定只在 ACTION_MOVE（手指停住=无 MOVE → 永不触发 → 无限期钉边缘发环、不清拖尾、不 flickUp、skinCharOut 不置）；且 hold 5s kick 计时 DOWN 起 wall-clock，不随出区取消。
- 修（commit 新分支 temp/ex674-fix）：
  A. FxRuntime.frame()（EX673 已有）：touch 全部先→release 全部后（order += 1000 + sort）；log fx order tags=TTT…RRR。
  B. **中心环离屏合成（analyst 最终口径）**：rings（child=touch_effect/swipe_release_effect）按 bm==17 分 N(普通层)/B(加法层)；N 画入 bitmapN（SRC_OVER）、B 画入 bitmapB（ADD）；getPixels 读（非预乘）→ 逐像素 A=N.alpha（L0 缺失 t≥10 时 A=0，不回退 bAl）、premul=min(255, N+B)（**不钳到 A**，允许 premul>A）→ 小端 IntBuffer 直写预乘像素：**(A<<24)|(b<<16)|(g<<8)|r**（内存 R,G,B,A；直接写 ARGB 会 R/B 互换→青环变黄环，已实测修正）→ copyPixelsFromBuffer → drawBitmap SRC_OVER。星/彩虹不进组，之后按自身 opa/顺序单独画（不乘组 alpha）。log fx center: tag/rings/others/a0。
  C. **ring_2 L1 2×**：Draw 加 hasColor/color（Part 已有）；Canvas color=-1 → ColorMatrixColorFilter diag=2（alpha 不变）；GL uColor×(2,2,2)；log fxL 项带 2x 标记；L0 1× 不变。
  D. **出区**：首次出区 postDelayed(skinPetOutThreshMs=--ei petoutms 默认 500)（手指停住也触发）；到点仍 out 且未回区 → left-char：skinCharOut=true / skinPetting=false / skinHeldTrail=false / stopSkinshipDragFx() / flatFlickUp() / skinModeFix=false / skinHoldPending=false / **skinHoldGen++（取消 hold→kick）** / log；回区/UP/CANCEL/closeSkinship 取消 runnable；**出区 0–0.5s 仍用当前手指坐标调 skinshipDragFx(pdF) 跟手发环**（不再只在 inZone）；kick 条件加 inZone；UP 出区（skinCharOut 或 zUp2 null）无 release/fuki。
  E. 诊断：--ei fxlayers 1（debug）打每层 tag/order/icon/bm/opa/child/pos[+2x]（compact 分块）与 fx center/fx group；不改行为。
- 实测 tablet（debug lite **9E4FDBA07979B1E6B0B7FD4F4C7DEC22 / 442,098,711**；log_r87_final4 / log_r87_rel / log_r87_final3 等）：
  - 中心青环颜色（tap body t2，a0=.456/L1 .500/L2 .526）：白衬衫上环 core 中位 (202,240,255)（G−R=38；PC 公式 t2 over 白=(208,255,255)）；EX673 旧 (201,226,246)（G−R=25）→ 更青更亮；深窗上环 core (193,255,255) 且目视亮青白（公式 over 深(60,90,120)=(102,255,255) ≈ PC (89–99,255,255)；probe 区域混入亮背景仅作参考）；旧 EX673 为实心浅蓝盘。
  - 截图：r87_tap_body_crop.png（白衬衫：半透明青白环，衬衫/领带透出、无白雾盘）；r87_tap_dark_crop.png（深窗：亮青环+星屑）；r87_rel_t6.png（release t6：中心半透明淡青环在四散之下、粉/黄/青/绿彩虹环（L1 2× 更亮）与星可见、无实心盘）；r87_rel_t2/t12.png；r87_overlap_crop.png（touch t8+release t3：release 四散在 touch 环上）。
  - 四散 2×：fxL log ring_2 第二笔带 2x（如 0082 0.478 无 2x + 0.559,2x）；r87_rel_t6 彩虹环比 EX673 明显亮。
  - 出区（r87_dragout_1..5.png + log）：DOWN head(480,137)→MOVE(518,156 modeFix)→MOVE(624,253 出区) 后：tag=drag 粒子坐标在手指处（627,220 / 654,303 / 666,242 / 676,247 / 633,262 …；r87_dragout_1_crop 可见环在手指处+旧环在头）；出区 0–0.5s 跟手发环 ✓；0.5s 定时到点 log left char 30f (timer 500ms; no MOVE) → stopSkinshipDragFx/flatFlickUp/modeFix=0/skinHoldGen++；此后帧无环；UP 出区 log release outside zone (down=head up=null; no fuki/effect) 无 release/fuki ✓。
  - 层序：fx order tags=TTTT…(23)…RRRR…(63) ✓；release 内 L0 0060→L1 0082→L2 0081→星→彩虹。
  - 回归：accept 7/7 PASS（r87_accept.log）、crash raw 0B（r87_crash.log）；测试后 force-stop + 无 extras am start 清 recents（intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}）✓。
- 记录/局限：overlay 透明层无法对场景纯加色：release t≥10 / touch t≥20 后 L0 缺失 → A=0 纯加色区在 overlay 消失（PC 仍可见；GL 真加法才精确）；release 环 core over 深底公式 (102,255,255)≈PC 但 HWUI 对 premul>A 保留正常（未截断）；星 bm17 直接 ADD 叠 overlay alpha 略增（≈0.1，PC 同形态）；hold 5s kick 计时仍 DOWN 起 wall-clock（出区已 skinHoldGen++ 取消；PC areaKeepCt 仅同区累计——记录/可选）；GL 回退（uioverlay 0）FX 仍未显示（FX 在 GL 组先于 flatRoom.draw 被角色盖住；本轮未改，记录：把 FX 挪到 flatRoom.draw 之后即可、fuki/close 层级另核）；emulator 未复测；配套 R37/R37_pc_fx_logic.md。


## R37 附 2 终签（EX674 收尾；不改代码，commit 3eacf22）
- EX674 通过；可合并 main（附记录）；debug lite 9E4FDBA07979B1E6B0B7FD4F4C7DEC22 / 442,098,711；log final4/rel=9E4FDBA0=新包；证据=新包；工作树干净。
- 核过：中心合成（bm==17 分 N/B、A=N.alpha、premul=min(255,N+B) 不钳 A、LE 写 R,G,B,A 序正确；out=S(1−A)+premul → A=a0 时=PC 式；星/彩虹不进组后画不衰减；order T…R、release L0→L1→L2→星→彩虹）；2×（Canvas ColorMatrix diag=2 alpha 不变 / GL uColor 2×；仅 color=-1→ring_2..2k L1；L0 1×；log 2x + rel_t6 更亮）；出区（inZone；500ms timer；0–0.5s 无 inZone 限制调 dragFx=跟手；stop/flickUp/modeFix=0/gen++/取消；kick 仅 inZone；UP 出区无 release/fuki；dragout_1_crop 手指处环 ✓、2/3/5 无残留）；颜色 core (202,240,255) G−R=38 vs PC 公式 (208,255,255) ✓、dark (193,255,255) ✓；accept 7/7、crash 0B、recents clean；notes EX674 节齐。
- 记录（非阻塞）：纯加色尾段 A=0→overlay 消失（release t≥10–15 / touch t≥20–40；可后续 A=min(1,aadd) 近似或 GL）；over 白 G 低 ~15；星 bm17 ADD alpha ≈+0.1；GL 回退 FX 未显示待查；hold 5s wall-clock（out>0.5s 已 gen++ 取消；可选 in-zone 累计）；release 位置 UP 坐标 vs PC 最后采样点；证据包中间构建日志建议清理（只留 final4/rel）；emulator 未复测；承 R31–R36。


## EX675（用户 03:29 对 EX674 的 5 项反馈：①中心仍盖四散 ②要青白 ③颜色不对 ④拖出别瞬间清空环 ⑤长按结束按钮白闪）
- 复现（FULL EX674 3F79416A 平板；full 忽略 --ei 调试 extras → 由标题→ISLAの部屋进房（tap 242,917）；r88_*/log_r88_full1/2）：
  ⑤ **白闪实锤**：full 长按 kick 期间抓帧 r88_kick_0…7：kick#0（~5s kick/松手瞬间）**档位脸整张变白、R 按钮同步变亮**（R_mean 108.9→104.2、R_white .112→.101、tier_white .078→.006；Lead _ex675d f2 独立统计 tier 白 26.3→53.5%）；其余帧正常。根因（Lead/Reviewer 定位+本轮吻合）：**canvasPaint.colorFilter 泄漏**——drawFxOne 对 ring_2 L1（color=-1）设 2× filter 后不重置；drawFxRingGroup/drawFxDrawsCanvas 结束不清；overlay 与 SkinshipDragFxView 跨线程共享 canvasPaint → 下一帧静态 UI/按钮 ×2 画白，随后某次非 2× FX 置 null 恢复 → 闪 1 帧。与 over/press/skinship_mode 重播无关。
  ①/③ **根因（R38）**：EX674 中心 composite A=a0(仅 L0) 且 L1 0082 紫/L2 0081 蓝 ADD 与 L0 一起进 composite → 超出 L0 纹理处 / L0 结束（release t≥10 / touch t≥20）a0=0 → alpha=0 **0082/0081 散环不可见**，只剩 0060 中心大环 → 用户“中心背景层盖四散/颜色不对（紫蓝散环缺失、整体偏白）”。
  ④：出区/UP 走 stopSkinshipDragFx()（dragStop+resetDrag）→ **瞬间清空全部拖尾环**；用户要求停发后已有粒子自然淡出。
  ②：青白=PC 加法结果（0060 蓝白贴图 L0 normal+L1/L2 ADD 叠加：over 白≈(208,255,255) 白核/青边，深≈(102,255,255)）；非贴图自带青。
- 修（commit temp/ex675-fix）：
  ①/③ **拆 pass + 按 N 遮罩（R38 附修正）**：rings 按 bm==17 分 N(普通层)/B(ADD 层)；N 画 bitmapN（SRC_OVER）、B 画 bitmapB（ADD）；逐像素（getPixels 非预乘）：
      - N.alpha>0（Pass1，后画）：A=a0=N.alpha；premul=min(255,N+B)（不钳到 A；=EX674/PC 式 S(1-a0)+ΣCa；over 白≈(208,255,255)/深≈(102,255,255)）→ 写 LE R,G,B,A 缓冲；
      - N.alpha==0（Pass2，先画，**masked-B 按 N 遮罩防重叠区 B 双计**）：A_add=B.alpha；premul=B（合法 ≤A_add）→ 0082/0081 散环在 L0 之外与 t≥10 尾段可见、按自身 alpha 自然淡出；over 亮底 S(1-A_add)+B 略暗于 PC（记录）。
      - 先画 masked-B 再画 Pass1（不重叠）；星/彩虹不进组、之后按自身 opa 顺序画（2× 保留）。
  ② **青白**：中心（N 存在区）用上述 unclamped N+B 合法像素写出 PC 式青白（白核→白、蓝晕→青；不依赖烘焙、不改 0060）；over 白环 core (199,240,255)（PC 公式 (208,255,255)，G 低 ~15/R 低 ~9 记录）；深窗亮青环；touch 三层同 0060 纹理 → 全环区统一。
  ④ **自然消失**：stopSkinshipDragFx(clearParticles: Boolean = true)；出区 left-char（timer/MOVE）/UP 出区/CANCEL 用 **false** → 仅 fxRt.dragStop()（emit=false、保留 particles；dragActive 仍 true）→ drag surface 继续 tick/绘制，粒子按 ring_2 occ 寿命（≤23f≈0.38s）自然淡尽；空后 CLEAR；resetDrag 仅新 DOWN（on-char DOWN 调 resetSkinshipDragFx）/切房/退出；release 仍立即清（startRelease 清 drag；记录）。PC visible=false 为整对象立即隐藏——按用户口径做自然淡出（记录差异）。
  ⑤ **colorFilter 泄漏**：2× 改用局部 fxPaintOne（overlay 与 drag surface 共享 canvasPaint 永不设 colorFilter）；drawFxOne 结束清 fxPaintOne.colorFilter/xfermode；drawFxRingGroup/drawFxDrawsCanvas 末尾复位 canvasPaint（alpha=255/xfermode=null/colorFilter=null）；drawMotionPartsCanvas / paintSkinUiStatic / drawStarsCanvas 入口显式 canvasPaint.colorFilter=null。
  （附带保留 --ei fxlayers 诊断、fx center/order 日志。）
- 实测 tablet（debug lite **88BC886B458C8A21B6405ECC870011AE / 442,099,123**；full 忽略 extras 故调试项用 lite；full/lite 代码同、release minify/shrink=false 无 R8）：
  - ① 中心不盖四散：r89_overlap.png（+crop）：touch t8 大环上 release 四散（2× 彩虹环）可见、中心半透明青白无白雾盘；r89_rel_t6_crop.png：中心淡青环+粉/黄/青/绿彩虹环+星可见；r89_rel_t12_crop.png：L0 结束后 0082/0081 以 A≈.082 淡出（极淡，记录）；fx order tags=TTT…RRR、release L0→L1→L2→星→彩虹。
  - ②/③ 颜色：tap body t2 白衬衫环 core (199,240,255) G−R=42（PC 公式 t2 (208,255,255)；EX674 (202,240,255) 同量级）；tap dark t2 环 core (190,252,255)（区域混亮底，目视 r89_tap_dark_crop 亮青环）；实测 log fx center a0=.456（touch t2）/.350（release t2）/.108（t6）；release t12 rings=2（0082+0081，ADD-only masked-B）。
  - ④ 拖出：r89_out_1..7 + log_r89_ui_dragout：出区 0–0.5s 跟手（r89_out_1 环在手指+头）；timer 到点 log left char 30f (timer 500ms)→ stopSkinshipDragFx(false)；随后 fxL tag=drag **n=29**（旧粒子仍在，继续淡出，非瞬间清空）；约 0.38s 后无环；UP 出区 release outside no fuki/effect。
  - ⑤ UI 白闪：r89_ui_1..7（长按拖动 2.2s 松手连拍）tier/R 统计**全程基线**：R_mean=104.2/R_white=.101、tier_mean=110.0/tier_white=.006（无闪帧；方法：设备端连续 screencap ≈0.12s 间隔 + 区域白像素占比）；2× 仍生效（彩虹环亮、fxL 带 2x）。
  - 回归：accept 7/7 PASS（r89_accept.log）、crash raw 0B（r89_crash.log）；force-stop+无 extras am start 清 recents（intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}）✓。
- 复现附加观察/记录：
  - full 长按拖动 4s 连拍 r88_holddrag_1..9：c2/c3 拖尾环在头可见；c4 无环；c5 意外出现系统桌面、c6 黑、c7 回房（crash buffer 空、app.log 无 FATAL；疑似系统手势/窗口切换干扰，未能复现于其它轮次；记录待查，与 ①② 无直接关联）；c1..c4 期间未见白闪/异常盘。
  - full 启动流程含 boot movie → title card → title menu（约 12–15s）；调试脚本进房用标题 ISLA 徽章 tap(242,917)→enter tier fromAdv=false。
  - 证据包 r88_*/r89_*、log_r88_*/log_r89_*；EX674 旧结论更新：EX674 的 A=0 纯加色局限已由 masked-B pass 解决；over 白 G 低 ~15 仍在。
- 待 Lead/Reviewer：full 新包（Lead 构建）复核 ⑤+①②③④；GL 回退 FX 未显示（仍待查）；hold 5s wall-clock（记录）；emulator 未复测。


## R38 附 2 终签（EX675 收尾；不改代码，commit 13af460）
- EX675 通过；可合并 main（附记录）；debug lite 88BC886B458C8A21B6405ECC870011AE / 442,099,123；log local/device=88BC886B ✓；工作树干净。
- 核过：masked-B（nAl>0→N+B unclamped/B=0；nAl==0→B-only premul≤bAl；B 先 N 后不重叠无 B 双计）✓；⑤ 局部 fxPaintOne+canvasPaint 仅 null+入口/末尾复位、2× 仍生效 ✓；④ stop(false) 路径（DOWN resetSkinshipDragFx；出区 timer/MOVE、CANCEL、UP 出区 false；同区 UP true）✓；实证：r89_overlap/rel_t6/rel_t12 目视四散 2× 可见、中心青白无白雾盘；tap dark 白核+青蓝晕；tap white core (199,240,255) vs PC (208,255,255)；reviewer 独立统计 r89_ui_1..7 档位脸区全部 155.3/26.3%=基线（无闪帧）、R 区同值；out#1 手指环→timer→fxL drag n=29→后续无环（≤0.38s 淡尽）；UP 出区无 fuki/effect；accept 7/7、crash 0B、recents clean；notes EX675 节齐。
- 记录（非阻塞）：④ 可选补 stop 后 ~0.15s 残环帧；release 仍立即清（PC aligned）；over 白 G 低 ~15；masked-B 亮底略暗；0082/0081 t≥10 极淡；premul>A 依赖 HWUI；**full 长按拖动 4s 连拍 r88_holddrag_5..7 桌面/黑/回房异常待查**（crash 空/无 FATAL/他轮未复现；建议 full 实测抓 logcat/window 事件）；GL 回退 FX 未显示待查；hold 5s wall-clock；release 位置；emulator 未复测；承 R31–R37。


## EX676（用户 10:05 四项；分支 temp/ex676-save @ c208ba9；commit f2679c6；emulator AVD Medium_Phone_API_37.0 = 本轮实测机；平板锁屏无法解锁 → full 复核待 Lead/用户）
- ① 选项缩略图（PC 口径：手动=capture(9) 纯舞台；自动/快速档=getSaveScreenCapture；选项自动档 onFirstSelectShow(5162-5170) 首显 show 完存一次，条件 (startPoint==null||curPoint>startPoint) && autoSaveMode&1；PC 自动档样本 10_00/17_00：0 行选项节点 *dummyselect1、point=1、text=空、target=*dummyselect1；gamedata0 无 options 字段，靠 storage/target/point 重放到选项）：
  - 修：StageRenderer captureSceneFbo(keepChoices,cb)：FBO(960×544) 或非 FBO 整屏（按 stageRectPx 裁舞台）读回；捕获帧按 capM 隐藏 msgwin/sysMenu/titlePanel/saveload/backlog/dialog/help/badge/blacktrans；keepChoices=2 保留 pm_envselect；=1 纯场景。
  - MainActivity：showChoices → setMsgWinHidden(true)（PC tag_msgoff；屏上正常态即无消息窗，捕获同态不闪）→ openChoices → 560ms（show 30f≈500ms 播完）后 optionThumbRun：若 sceneStartPc>=0 && curPointPc()<=sceneStartPc → skip（读档落在选项点不存）；否则 captureSceneThumb(true)（场景+选项）→ autoSavePc(rgb)（单次写盘）；pickChoice 取消未完成自动存、不再 autoSavePc（不烘 exp）；选后 setMsgWinHidden(false)。
  - sceneStartPc：loadScene 进入场景 = 读档落点 point（pendingLoadedPoint，loadSlot/loadSlotPage/loadAuto/quickload/quickdata 设）否则 -1（null：fresh/nexts）；curPointPc：0 行选项节点=1，否则 pointAt(末行 tx)。
  - autoSavePc：允许 0 行选项节点（lines==0 && waitingChoice/sel>0）；choiceNode 时 pointOverride=1、textOverride=""；makeGamedata/GameSave.gamedata 支持覆写。
  - endScene：场景尾带 sel 或 next 是 0 行选项节点 → 不存（由选项首显存一格；避免一次选项两格）；普通场景切换仍存（Android 额外，item4）。
  - 手动/QUICKSAVE：lastCrispThumb 主路径（纯场景）；无缓存 fallback 改 captureSceneThumb(false) FBO 纯场景。
  - 实测（emulator；r91 首测 build 9C70B272，在 endScene 门/crop 之前的 89BB511C 复测见下）：skip 至 pm01_04 选项（pm01_04|*start → *dummyselect1 0 行节点）：log choices open n=2 → option autosave: show 30f done → capture scene+options & write (curPoint=1 > startPoint=-1) → captureSceneFbo req mode=2 → PcSave auto savedata_10.bin idx=1 scene=pm01_04.txt|*dummyselect1 → option autosave: write page=10 idx=1 point=1 thumb=scene+options；savedata_10 slot1 解码：storage=pm01_04.txt target=*dummyselect1 point=1 text=空 start=pm01_04.txt|*start historyCount=1（离开 *start 入史）autopoint=2；缩略图 r91_emudata_10_s1_4x.png = 立绘+两条选项条（与 PC 10_00/17_00 同构；首测含黑边因 fbo=false 读整屏 → 已改 crop stageRectPx，复测见下）；r91_choice_live.png 实拍选项屏=场景+两条选项条、无消息窗/无菜单（R1 ✓）。
  - 待复测/未做（最新 89BB511C）：crop 后缩略图无黑边（r91c/d 复测）；endScene 门后一次选项只占 1 格；读 PC 10_00 档→不新增自动槽/autopoint 不变；手动 60（savepage=9/savedata_09/lastSave=60）实测；history 23 条 load→save 实测（静态：gamedata 只写 sceneHist，adopt 后不 push，不 +1）。
- ② history：去 pushSceneHistory last-same dedupe → 无条件 append（回环/重复进同场景也追加）；cap 50 removeAt(0)；adopt 置 curHistEntry=null、loadScene 不 push（读档→存/读→存 不 +1）；PC 23/36/5 条档 load→save 实测待跑；historyRemoveMap 本作空不实现；回跳截断（PC getHistoryInfo clear→resizeHistory）未实现（记录）。
- ③ 手动档 60：静态核已完整 10×6（PcSave.MANUAL_PAGES=10/AUTO=10、PAGE_SIZE=6、AUTO_START=60、savedata_%02d、applyLoadPage 10 页环绕、onSaveSlotTap/onLoadSlotTap(page,slot)、doSaveAt(page,slot,absSlot)、putSlot(page,slot)、refreshSlotThumbs(page)/pushSaveLoadTexts(page)、QUICKLOAD 10..19）→ 修 PC 口径：openLoadPanel/openSavePanel 默认 page=-1 → lastSavePage()=((lastSave-1)/6)（title LOAD/系统菜单 SAVE/LOAD/游戏内存档按钮传 -1；显式 page 调试照旧）；QUICKLOAD 初始页=(autopoint-1)/6（apNext==0 探 slot59 可读→页9 否则页0）——PC PACKMODE=1（savedata_10..19 每页 6 槽）下 MyQuickLoad.fileStart 7905-7923 即此口径；analyst 的页0=最新逻辑 6 槽属 PACKMODE=0 路径，本作不适用（记录）。残留：pcSlotInfo 无调用者（死代码 page0）；saveSlot/loadSlot 旧 1..6 调试口写死 page0（仅 --ei saveslot/loadslot/slotdlg）；--ei savepage 确实开 SAVE 页（MA 2227-2230）；焦点预选（PC motFcs=(last-1)%6 / quick=point%6）未做；lastSave 写 absSlot=page*6+slot+1（=PC setLastSave no+1）✓；实测待跑。
- ④ 语义清单（精简；Lead 结合 analyst R39 汇总；【建议】）：
  1) autoSaveMode 位（PC 实档 default=1 仅 select；2=+scene 3=+event）：Android 无存档位，选项总是存；scene-end 无 sel 仍存、onPause/onStop 挂起写 advance=false 仍写（PC 无挂起写）→ Android 额外【请用户定：是否按 PC 关掉 scene/onPause 自动存】。
  2) 选项自动档时机：show 完(≈500ms) 一次；curPoint>startPoint（读档落选项不存）已做；exp 在选后（不烘）✓。
  3) 选项点手动档：PC 普通选项可开菜单（key12→cmdSysMenu，先 hide select/msg）→ 手动=纯场景；Android ≡ 在 choicesOpen 隐藏→选项点手动不可达【记录/可选】。
  4) 缩略图：选项自动=场景+选项 ✓；手动/QUICKSAVE=纯场景（lastCrispThumb/FBO fallback）；场景自动/onPause 仍 lastThumbRgb（可能旧帧/含消息窗；PC 场景自动=新场景首屏 capture；event/日程档 PC 13_04/14_00 含日程 UI，Android openScheduleFallback pick 时用旧 lastThumbRgb、无 startPoint 守卫）【需一致：后续可改】。
  5) history：removeMap 空；无条件 append/cap50/读档不 +1 ✓；回跳截断未做；adopt 只重建 8 场景回想（PC 全 50/按需）【记录】；backlog 400 行 vs PC 50 场景/3 行截断【记录】。
  6) playTime：本轮已拆：gamedata=槽基准+会话；systemdata sysflag.playTime=全局累计（sysPlaySeconds：启动读全局基+会话）→ 对齐 PC【已对齐】。
  7) rdscene.select：本轮选项选择写 sceneReaded[sceneKey].select |= 1<<idx 并入 systemdata（writeSystemData），SP readchoice 保留兼容；showChoices 按 select 位补 choiceReadSet【已对齐 PC setSelectReaded】。
  8) curSelIdx/history.selidx（离开场景时当前所选，未选 -1）✓；当前场景不入史 ✓。
  9) 手动档打开页=lastSave/6 ✓；焦点预选未做（记录）；QUICKLOAD 页=(autopoint-1)/6+apNext==0 探 59 ✓。
  10) 空 hist 覆盖旧槽：Android hist 空时保留旧记录（不写 0）；PC 按当前 history 写（0）【待用户定/记录】。
  11) 读档重建 sceneHist：adopt 全部 hist、回想只重放 takeLast(8)（当前场景到最后读点）；PC 全 50/按需【记录】。
  12) Android SP 额外：resume 续玩/cleanTitle/medal/readchoice（兼容）/BGM 恢复；PC 无等价【可不必/记录】。
  13) quickdata：cmdQuickSave 无 UI 调用者（PC 同 QUICKSAVE=cmdAutoSave）；quickdata 兼容读保留【可不必】。
  14) 其它（已对齐/记录）：timeOrigin=-1、cur/arg 保留不覆盖（jump 不走 cur/arg）、未知字段保留、rdscene/rdfile 位保留（rdfile 400 位、rdscene 800 项）、config 1ULP/voiceETC、scene id 映射、单行 3 行截断、emulator 实测（平板未测）。

### EX676 缩略图捕获迭代记录（emulator；最终代码状态 f067b4d / lite 927295F26F35503E509718310E95D259 / 442,106,575）
- ① f2679c6：非 FBO 帧内读默认帧缓冲 + stageRect 裁 → 带选项但黑带/偏暗（r91e_cmp：缩略图 vs 实拍舞台裁切 MAE 66.7）。
- ② B88EE204（强制 FBO 单帧）：960x544 fromFbo=true 但黑底无背景（r91e_cmp 上）。③ f0f565b：强制 FBO + 1 帧预热（未验证）。
- ④ 4d3cb82（deferred read：下一帧开头读上一帧缓冲）：实测黑（mean≈7；r91l_cmp；默认帧缓冲 swap 后不保留）。
- ⑤ f067b4d（PixelCopy(SurfaceView) 当前呈现帧 → 裁 stageRect → rgbOf；不动渲染/不隐藏屏上内容/不写 lastCrispThumb）：**代码已编译并装 emulator，但 r91m/r91n/r91o 三轮未触发**（emulator 导航时序：tap 中心 → 命中 title card/menu bg；长按 skipall 未进 NEW GAME；最后 emulator 自身进入 Android Updating 竖屏界面不稳定）→ 无 PixelCopy 日志/result，未验证；期望输出=实屏（r91k_choice_live.png 的选项屏：场景+两条选项条；裁 [247,1,1905,1079] → 178x100）。
- 已实测（与缩略图无关、多 build 一致）：fresh 选项自动档只写 1 格 + 字段同 PC 10_00（point=1/text=''/target=*dummyselect1/historyCount=1/autopoint 推进；endScene 门 next 选项节点不存/pick 不存）；选项屏无消息窗无菜单（r91k_choice_live.png）；accept PASS 0 项（r91_accept.log，f0f565b）；crash 0B（r91_crash.log）。
- 未测：PixelCopy 缩略图；读 PC 10_00 不新增自动槽/autopoint 不变；history 23 条 load→save 不+1/回环追加；手动 60（savepage=9/savedata_09/lastSave=60/重开页；仅 --ei savepanel 1 --ei savepage 9 日志 page=10/10）；连拍无闪；playTime/rdscene.select 读回；M1 BACK→TITLE→消息窗；full 新包/平板。
- 后续建议：优先在平板（真机默认帧缓冲行为与 emulator 不同）用 PixelCopy 版复核；若仍异常，备选：强制 fboOn 默认开（EX326 原设计）+ 读 sceneFbId 正常帧；或保存时同步 PixelCopy 到 bitmap 再写档（当前已是异步 PixelCopy→rgbOf）。
## EX677（PC 语义对齐 + 舍弃 Android 额外状态；分支 temp/ex677-pc-parity @ 7d45034；平板解锁可用）
- 平板实测（debug lite CB4E3323B3846356CBBB8749AE05C8C6 / 442,112,517；commit 8f54960；fastboot+skip+skipall → pm01_04 选项）：选项自动档（默认 autoSaveMode=1 仅 select）：只 1 次自动写（savedata_10 idx=1，point=1/text=''/target=*dummyselect1/start/historyCount=1；autopoint 推进）✓；PixelCopy 缩略图 2000x1200 rgb=53400 mean=120.3（r92_t0.png 实拍选项屏=厨房+立绘+两条选项条、无消息窗；Lead r92_tab_opt_thumb_4x.png 干净）✓；endScene 旧自动存已去（仅选项一格）✓；场景自动未触发（mode=1）✓。
- B（选项点 ≡）：正常 jump 选项 ≡ 可见（r92_t0 右上角）✓；点 ≡ → 菜单打开且选项面板/消息窗隐藏（r92_menu_at_choice.png：菜单+模糊底，无选项条/无消息窗）✓；**BACK 关菜单待核**：按 BACK 后 3s 截图仍是菜单（日志再次 sysmenu open done）→ 可能 onBackPressed 在菜单开着时重新走 toggle/打开；下一块修（BACK at sysmenu 应 closeSysMenuNow 并 restore choices）。
- 本轮已写（8f54960）：A：autoSaveModePc（config.autoSaveMode 0..3，缺省回退 autoSaveSelect/Scene/Event，默认 1）；选项自动存 gate bit1；onPause/onStop/回标题挂起写去掉；endScene 旧自动存去掉；场景自动（新场景首行，bit2，point=首行/文本=首行，占位+PixelCopy patch）；event 自动（fl&8 且 !curEvent，bit4，每场景一次；烘焙 fl=192/200/208/216，200/216 含 bit8）；日程自动（openScheduleFallback 620ms 后 PixelCopy 当前屏含日程 UI，bit1+startPoint）；日程 pick / schedall 自动存去掉（schedall 调试保留）；B：choiceMenuAllowed=items.any{jump}；hideChoicesForMenu（drawChoices 跳过）；openSysMenuWithChoices；onSysMenuClosed→restoreChoicesAfterMenu；finishChoicesForLeave（TITLE 确认/loadScene 入口）；updateSysBtn 允许选项点 ≡；C：选项/日程/场景/event 自动档缩略图=PixelCopy 当前屏→裁 stageRect→rgbOf；手动/QUICKSAVE 仍 lastCrispThumb；D：gamedata 总是按 sceneHist 写（空=0/[]）；未知 scene id/flags 保留（HistEntry rawSceneId/rawFlags；写档原样回写 + 已知字段覆盖）；快照已在 pre 之后（烘焙无首行独立 flag 字段，pre 含 initFlag0 等 → 视作对齐，记录）；F：refreshSlotThumbs→applyPanelFocus（page==lastSavePage ? (lastSave-1)%6 : 0，setSaveSlotSelect(focus,2f)）；loadPage 已用 lastSavePage。
- 未做/待做（下一块）：B 的 BACK-at-sysmenu 修复 + 选项点手动 SAVE 纯舞台缩略图验证（lastCrispThumb 需确认菜单快照帧无选项条/无 msgwin）+ 关菜单恢复选项验证；F 平板实测；D 23 条/未知/空 hist 注入实测；E 回想重构（去 400/takeLast(8)/3 行截断、50 场景重建/懒建、行前缀和/只画可见、行高动态）；G 舍弃 Android 额外状态（SP save/settings/plamemo_config、cleanTitle/resume/resume.json/unlocks.json/SP 旧档/loadSlotSp/legacy migrate、config 从 0000 读、medal 内存化、Gallery 读 0000）；H 其余验证（autoSaveMode 0/2/3、event、手动/quick 缩略图、60 槽、清 SP、accept）。
- 未测/风险：autoSaveMode 0/2/3 与 scene/event 自动未实测（需手改 0000 config.autoSaveMode）；日程自动未实测；B restore 未验证；D/F 未验证；E/G 未做；SP 未清（当前仍依赖 SP）；full 未建。

### EX677 进展（写者 ex677-writer；2026-12-30 14:33–15:20；分支 temp/ex677-pc-parity；平板 PSXBB21904901164）
- **提交链**：8f54960(block1)→dc97cb7(block2)→**1553971**(block3=writer2 的 B 修正 + 本写者未提交的 B/E 改动一并入档)→7f594d6(block3b 清理)→cb8ef0a(block3c E 崩溃修复+select 日志+手动缩略图纯舞台修复)→**G 提交=见下**。
- **B 平板实测（新 lite 装后）**：① ≡→菜单→BACK→选项恢复 ✓（r93_menu/r93_afterback；log back: sysmenu open→close + choices: restore after menu close；无二次写）；② BACK-at-choice 首次→菜单 ✓（r93b_back_at_choice.png），再 BACK→恢复 ✓（r93b_back2_restored.png 与 r93_afterback 同字节）；③ pending 打断（choice open 20.058 → BACK 20.407=349ms 开菜单；菜单期间无写；关菜单→restore→rescheduled seq=2→25.547 写 1 格 savedata_10 idx=3，autopoint 推进）✓；已存过再开关菜单不重存 ✓；④ 选项点手动 SAVE：字段 ✓ point=1/text=''/target=*dummyselect1/historyCount=1/start（r93_p0.bin 解码）— 但当时缩略图**糊**（见 C）。
- **C 修复（r93 实拍）**：选项点手动档缩略图=旧 menuSnapTex 糊图 → 根因 captureMenuSnapshot 抓帧那帧 drawSysMenu 把旧 menuSnapTex 铺在屏上（EX562 防亮度突变）→ 快照把旧糊底拍进 lastCrispThumb（旧场景/糊图；手动/QUICKSAVE/读档后都受影响）。修：drawSysMenu menuSnapHold>0 时什么都不画（refreshBackdrop=false 从回想回菜单路径不变）。**修后** r93f_thumb_s4_4x.png / r96_manual_thumb_4x.png = 纯舞台清晰图（无选项条/无消息窗/无糊）✓。
- **E 回想（已入 1553971，本写者实现）**：去 400 cap / 去 adopt takeLast(8) / 去 BL_MAX_LINES 3 行截断；buildBacklogRows() 在打开瞬间按 sceneHist（全 50 场景）+ 当前场景 lines[0..li] 重建：
  - 普通场景=文本行（t 非空；name/text/voice 原样）；select 场景=**一行**「選択肢:+所选选项」（selIdx≥0 取 sel[selIdx].t；否则按下一场景 key 反查选项 target；再否则「選択肢:選択中」；PC SELECT_HISTORY_PREFIX 无空格，取自 envplayer.nut:2552 bytes=選択肢:）；不显示选项场景台词；
  - 当前场景=已读文本行（含读档落点句；PC getHistoryLines=已存+curTextId）；当前 select 场景未入史不出行（PC 同）；
  - 未知场景 skip；打开时 log backlog rows build: scenes=.. rows=.. selRows=.. ms=.. select=[..]。
  - SR：blTops 前缀和（blLayout O(n) 一次；blRowTop=blTops[i]+scroll O(1)）+ blTotalH/blMaxBlockH；blVisibleRange(win) 二分可见区间→ drawBacklogRows 只画可见、tap/窗中心只看可见；blWrap 逐 codepoint 宽度前缀和 O(n)（旧 O(n²)）；行高动态 30*lines+35 不截断。
  - **平板证据**：注入 PC savedata_10.bin（hist 50, 当前 pm3-03 select）→ --ei loadslot 1：history adopt: scenes=50；BACKLOG：backlog rows build: scenes=50 rows=811 selRows=18 ms=46 ... select=[dummyselect1=選択肢:skinship | dummyselect1=選択肢:to_next | dummyselect1=選択肢:cos_ad | dummyselect1=選択肢:当然啦 | ...]；backlog layout: rows=811 ms=15 totalH=53825 maxLines=2。**811 行 = 独立按 PC history+烘焙剧本算出的期望**（18 个 select 场景各 1 行 + 其余文本行，当前 select 不加行）✓。23 条档（pm01_04 start，当前 li=0）：scenes=23 rows=1798 ms=79 + layout rows=1798 ms=19 maxLines=2（1797 场景行+当前 1 行）✓；滑块拖动（r94_backlog23_slider/selrow4）、2 行动态行高（r94_backlog23_selrow3.png）✓。
  - 修 E 崩溃：50 场景档当前场景为 0 行 select 节点 → li.coerceIn(0, ls.length()-1) 空区间 IllegalArgumentException（r94b 首跑 FATAL；修后 crash 0）。
  - 未测：23 条档 select 行**截图目视**（50 场景档日志已给 select 文本）；>3 行动态行高（数据 t 最大 67 字符 → 实测 maxLines=2）；滚动帧耗时 prof；--ei oldbacklog 1 旧列表。
- **G（本写者实现，commit 见下）**：
  1) **config 从 save/0000**：cfgRaw（51 键，类型按 backup schema：I8/I32→Int、F32→Float；缺键=configDefaults；旧 0000 缺 autoSaveMode→1）；cfgSource 读 cfgRaw、cfgSink 只改 cfgRaw+内存生效**不写盘**；writeSystemData→GameSave.system(rawCfg) 把 51 键整表写回 0000（CONFIG 关闭 sysSave 落盘；未改值=读回原值 → 字节不变）；applySystemMerged/启动读完 0000 后 reloadConfigFromSystem（textSpeed→msPerChar=(1-t)*50、autoSpeed→autoWait=(1-a)*2000、音量/voice 级；默认 0.6/0.4→20/1200）；autoSaveModePc 缺 autoSaveMode 且无布尔位→1；skipAll 改读 cfgRaw.skipMode；删 SP plamemo_config 与 mig441/启动 SP 读。
  2) **readchoice→rdscene.select only**：showChoices 的 choiceReadKeys 由 sceneReaded[sceneKey].select 位按 idx 现算；删 SP readchoice/choiceReadSet；pick 只写 rdscene.select。
  3) **删 Android 额外状态**：删 save SP 全部（scene/li/bgm/flags/cleanTitle/readchoice/slot*）、settings SP、plamemo_config SP；删 resume.json（files/session+assets applyResume）、unlocks.json 导入（loadUnlocks）、flagsJson/saveFlags/loadFlags/applyFlags、writeResume/readResume/markLoadedPointer/sessionFile、loadSlotSp 回退、--ei fresh 清 save/ 目录（不再清 SP）、旧 0000 legacy migrate（只 seed）；medal 仅内存（无序列化）；标题「继续上次」debug 弹窗/resumePrompt/maybePromptResume/resumeFromSp 删（冷启动恒标题；CONTINUE=子菜单 LOAD/QUICK LOAD）。
  4) **崩溃修复（G 流程实测）**：① 面板读档落在选项点：onLoadSlotTap 的 startFade 回调在 GL 线程 → loadSlotPage→loadScene→showChoices→choices.removeAllViews() → CalledFromWrongThreadException（r95e CrashActivity）；修：ui.post { loadSlotPage(page, slot) }（黑罩 hold 等 contentReady）。② 游戏内菜单→QUICKLOAD 读档后 **sysMenuOn 残留** → BACK 先「关看不见的菜单」；修：loadSlotPage/loadSlot 读档前 closeSysMenuNow() + 读后 post updateSysBtn()。③ **QUICKLOAD 面板首击被吞**（r99–r103 取证）：QUICKLOAD 面板在 DOWN 里同步打开 → 同一手势 UP 在 downAt < slOpenAt 提前 return（EX542 防横滑）→ 1843 的 skipNextUp=false 没走到 → skipNextUp 泄漏吞掉面板上第一下点击；修：该提前 return 处补 skipNextUp=false（SAVE/LOAD 异步开面板不触发）。
  5) **F/QUICKLOAD 焦点**：applyPanelFocus：page≥10 → quickLoadFocus() = point%6（point=autopoint-1；<0 探 slot59 可读→59 否则 0）；手动页同 lastSave。实测 panel focus: page=1/10 focus=3 (quick autopoint)（autopoint=3→point=2→槽3）✓。
  - **平板 G 验收证据**：清 SP（run-as 删 3 个 xml）→ --ei fresh 1 --ei fastboot 1 --ei skipall 1：fresh=1 → 清 save/ 目录、seed: save/0000 不存在、config raw: 51 键 autoSaveMode=1 textSpeed=0.6 autoSpeed=0.4 bgmVolume=0.6 voiceVolume=0.6、config 重载(0000): 51 键（msPerChar=20 autoWait=1200）；运行后 shared_prefs 为空（无新 SP）✓（r95a）。NEW GAME 按钮从标题卡→菜单→新游戏：进 pm00_01 1/14 ✓（r95b）。选项自动档 1 格（savedata_10 idx0；r95c）。选项点手动 SAVE（r96）：save panel: 写入槽 2 ... choiceNode(text='')；解码=point=1/text=''/target=*dummyselect1/historyCount=2/start=pm00_01.txt|*start/thumbnail=纯舞台 ✓。TITLE（r97）：确认→sysSave+回标题；CONTINUE→LOAD：panel page 1/10、focus=2（lastSave=2）、槽2 标题/时间/纯舞台缩略图 ✓；读槽2：PcSave load page=0 slot=1 pm01_01.txt|*dummyselect1 point=1、config 重载(0000)、history adopt: scenes=2、choices: panel open、option autosave: skip (curPoint=1 <= startPoint=1)（读回不自动存）✓；无 crash。QUICKSAVE（r98）：YESNO_QSAVE→是→PcSave auto -> savedata_10.bin idx=1 advance=true（autopoint 1→2）✓，回菜单。QUICKLOAD（r104）：panel page 1/10、focus=(autopoint-1)%6 槽 focus；点槽→YESNO_LOAD→是→PcSave load page=10 slot=2 pm01_01.txt|*dummyselect1 point=1、load: close sysmenu (was open under panel)、choices 重显、option autosave: skip (startPoint=1) ✓；之后 BACK 正常开菜单、再 BACK 关菜单+恢复选项 ✓；crash 0。
  - 未做/未测 G：GalleryActivity 仍读 assets/unlocks.json（包内已无该文件 → 全锁；PC EXTRA 不依赖它；未改，记录不阻塞）；CONFIG 改值→0000 落盘/重启保留/开合不改值字节不变/读 PC 0000 config 重载 待测；旧 SP 档不可读（预期）。
- **H 未测**：autoSaveMode=0/2/3 手改 0000（0 无自动/QUICKLOAD 空；2 场景自动仅 *start 首行；3 event fl&8）；读 PC 选项档不新增自动槽/autopoint 不变（代码有 startPoint skip；r97 读自存选项档已验证 skip；PC 10_00 档未测）；读 PC 23 条档 load→save historyCount 不变（r94 只验证读+回想行数）；空 hist 写 0/[]；未知 flags 保留；手动 60 槽 page9 槽 55..60 存/读 + lastSave=60 + 焦点；连拍/无闪；旧 EX675/676 回归（accept_skinship 7/7、crash、recents）；full 包未建（Lead）。
- **M6 更正（R40 终签）**：PC 正常 UI **无**回想回跳（MyHistoryModeFunction 点行=voice；exitProc return true；openHistory 返回非整数 -> cmdHistory 整数分支不可达；historyJump 无调用者；goToHistory 仅 cmdPrev 调试菜单/interruptPrevJump）-> Android 不做回跳=对齐；回跳截断不适用。

## EX677 收尾补充（Lead，2026-12-30）
- 最终头 f0a5175（链 7d45034 -> 8f54960 -> dc97cb7 -> 1553971 -> 7f594d6 -> cb8ef0a -> 746e724 -> f0a5175）；f0a5175 = M1 event curEvent 按 fl&8 块（非 fl 行复位）+ M2 autoSaveModePc 读 cfgRaw、档位 1/2/3 -> 位 1/3/7、显式非法->布尔。
- 平板实测（lite f0a5175 + 注入 PC 档）：accept flat 7/7（r110 lite / r113 full）；PC 10_00 选项档 load -> option autosave: skip (curPoint=1 <= startPoint=1)、无新增自动槽、autopoint 11 不变；23 条档 load -> saveafter -> historyCount 23 -> 23（非 24）、slot1 36 保留、autopoint 11 不变、lastSave=1（=PC 槽+1）；空 hist/未知 flags/60 槽/连拍/EX675-676 回归未逐项；E 50 场景 811 行/18 select 行/46+15ms；B BACK 全过（r93/r93b）；C 手动纯舞台（r93f/r96）、选项 PixelCopy（r92 mean 120.3）；F 焦点（r97/r104）；G config 0000 往返（r105-109）。
- full pm-player-full-EX677.apk = 1,621,410,303 B / ADF8D6D684FCB691B8B030ACFDC95D5E；平板已装且 MD5 匹配、title 正常、accept 7/7（r113）、crash buffer 空、recents clean。
- 记录/未闭合：M3 scene auto text/point 细节、M4 scene/event 缩略图当前屏（含上句 msg/转场->兜底旧）、M5 HUD 手动/快存无菜单 fallback 当前屏、M7 Gallery 仍读 assets/unlocks.json（包内无 -> 全锁，未改）、M8 stale 注释、M9 schedule BACK 无动作（守卫）；autoSaveMode 2/3（event 多块）仅 m0/m2/m3 产物+代码，未逐块实测；60 槽 55..60 存/读、连拍无闪、EX675/676 回归未跑；emulator 未用（不稳）；平板原 0000 已恢复（tab_save_bak），测试档清理。
- M6 更正：PC 正常 UI 无回想回跳（MyHistoryModeFunction 点行=voice、exitProc return true、无整数 -> cmdHistory 整数分支不可达；historyJump 无调用者；goToHistory 仅 cmdPrev 调试菜单/interruptPrevJump）-> Android 不做=对齐；回跳截断不适用（analyst R40 已更正）。


## EX678（用户 16:00 左右：房间长按中心环颜色还是不对，依旧中心环背景挡住四散环）
- 根因（EX675 masked-B 遗留）：rings 分组里 N=L0 normal、B=L1/L2 ADD（touch 0060 ADD 四散；release 0082 紫/0081 蓝 ADD + 0060 + rainbow）；EX675 对 N.alpha==0 的 B-only 像素用 **A=bAl、premul=B 的 SRC_OVER**（当普通半透明层盖底）→ 中心环内/周围出现一层**淡蓝白实心盘/背景**（L2 0060 小环 + L1/L2 halo 叠在中心空区），既把底图/彩虹四散压暗又让中心变成淡盘；B-only 的 ADD 层本应 **dst + B**（不遮底）。
- 修（ce80522）：Pass2（仅 N.alpha==0）改为 **A=0、premul=B(=straight*alpha，clamp 255)**，HWUI SRC_OVER 时 out=B+dst*(1-0)=dst+B = PC ADD 同式；Pass1（N>0）不变（A=a0、premul=min(255,N+B)）。不钳 A；不依赖烘焙/贴图改动；亮底 clamp 白与 PC 同。
- 实测（平板 lite ce80522 + full）：`_ex678c/touch_frz8_crop.png`（touch t8 中心=亮青白细环+光晕，无淡盘；L2 中心空区 add 蓝光）；`_ex678c/release_frz6_crop.png`/`overlap_new3.png`（release t6/t3：细亮青白环+彩虹四散环，无 EX675 淡盘；旧 `r89_overlap_crop.png` 为旧淡盘对照）；`_ex678c/release_frz12.png`（t12 L0 结束后 0082/0081 add 极淡，与 EX675 记录同）；full 实机进房（title ISLA tap 242,917）tap/drag 连拍 `_ex678full/_ft1.png`/`_fd1.png`：中心环亮青白细环+彩虹四散明亮叠在上层，无淡盘；accept flat 7/7（r115）、crash 0、recents clean。
- full **pm-player-full-EX678.apk = 1,621,410,282 B / BFA4A7697F8E7B63D859615F478B4407**（平板已装且 MD5 匹配）；lite A033446043D32D98230792A8F3283A03 / 442,109,692。
- 记录：A=0/premul>0 的加法近似依赖 HWUI 保留 premul>A（平板软件 Canvas 实测保留；GL 回退 uioverlay=0 仍真 ADD）；亮底结果接近白/青白（PC ADD 同式 clamp）；本次无 PC 实时录屏对照，按 PC 公式与旧证据/贴图数据核对；0060 贴图本身蓝+白，青白来自 ADD 叠加（非改贴图）。


## EX679（用户 18:52 再次反馈：中心环背景依旧盖住四散环，EX678 没修好）
- 这次用**真实 PC 游戏**（game/Plastic Memories/Plastic Memories.exe，窗口 960x544；标题 ISLA 徽章进房；`_pcfx/` 记录）逐帧对照；PC 有昼/夜房（7<=hour<19 正午，否则夜；本机 19:20 后为夜；用 `TZ=UTC` 启动得到 PC 白天帧 `_pcfx/43_day_room.png`）。
- 真实 PC 帧：touch/长按 = 小细环（半径约 17-20 stage px）+ 轻微光晕，**无大蓝白光盘**；drag = 小环 + 彩虹小环拖尾；release = **小环（不放大）** + 彩虹四散，day 底上中心环很淡。旧 Android release/drag 的中心环/紫蓝环是 **1.4 倍大**、光晕成片、像背景盖住彩虹。
- **根因（EX679）**：FxRuntime.evalOneShot 把 swipe/release 的 sprite 尺寸写成 `sx = p.sx * os.zoom`（release/drag zoom=1.4）；PC 的 motSwEff.zoom **不放大 sprite 尺寸**，只作用在坐标偏移（cx/cy）与粒子出生偏移/速度；touch zoom=1 所以只有 release/drag 错 1.4 倍（touch 一直和 PC 对得上）。
- 修（ba811f0）：sprite `sx=p.sx; sy=p.sy`（不再乘 os.zoom）；`cx/cy` 偏移与 spawnParticle 仍用 zoom；EX678 的 ADD-only A=0 修复保留。验证：lite `--ei bgnoon 1 --ei fxrelfrz 6` 冻结 release t6 `_ex679/rel6_day_new.png` = 小环+彩虹、无大光晕，与真实 PC 白天 `_pcfx/pc_drag_27.png`（release t~6：小环+彩虹）一致；旧 `_ex678full/_fd1` 为大 1.4 倍环。新增 debug `--ei bgnoon 1/0`（强制正午/夜背景，验证 flat 房 noon 选择：本机 hour=19 force=1 -> 白天背景 ✓）。
- full **pm-player-full-EX679.apk = 1,621,410,377 B / C48B47489D685EEBE54D0A28A6DE1663**（平板已装且 MD5 匹配）；accept flat 7/7（r116）、crash 0、recents clean；平板在房间（夜）实测 swipe release 正常（`_ex679full/_j*`）。
- 记录：PC 实机抓帧受窗口/DPI/IME 影响（`_pcfx/*` 保留）；PC 夜房 release 中心环极淡（`pc_drag_27/28`）；手机/emulator 未复测；EX678 的 ADD-only 仍依赖 HWUI premul>A（平板已验证）。

