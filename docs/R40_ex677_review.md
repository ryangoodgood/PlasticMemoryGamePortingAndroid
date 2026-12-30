# R40 终审（初判）：EX677（746e724；temp/ex677-pc-parity）—— 代码审基本通过 + 2 小修 + 1 记录修正；H 未闭合，暂不终签

- 复核者：flat-reviewer（只读）；时间 2026-12-30 15:15-15:45；对象 746e724（链 7d45034→8f54960→dc97cb7→1553971→7f594d6→cb8ef0a→746e724；lite 1A31F876/442,109,560）；证据 r92–r109；writer H 仍在跑（accept/crash/recents/EX675 回归/full 未出）。
- 结论：代码审主体通过（B/F/E/C/G/readchoice/autoSave 触发/删除/⑧ 记录）；**需修 2 小项（M1 event curEvent 多块；M2 autoSaveModePc 读 cfgRaw+非法值）+ M6 回跳措辞修正**；H 证据未闭合 → 暂不终签。

## 一、通过项（已独立核代码+数据+证据）
- B：choicesOpen=choiceT0>0 && !choiceClosing && !choicesHiddenByMenu；openSysMenuWithChoices（4978-4986）：sysMenuOpen/schedule/kinship 守卫、hide choices+menuFromChoice、每次注册 onSysMenuClosed→onMenuClosedAfterChoice；onMenuClosedAfterChoice（4988-5002）：menuFromChoice && waitingChoice && choicesHiddenByMenu && !backlog/saveLoad/titlePanel → restore + pending 重调度（removeCallbacks+seq+++560ms 一次）；finishChoicesForLeave（5004-5015）取消 pending/seq++/hidden=false/menuFromChoice=false/closeChoices/waitingChoice=false/clearScreen/msgwin 恢复；optionThumbRun（6287-6312）：hidden 时 runnable 直接返回（pending 保留）、callback 遇 hidden 走 defer（6307-6309，保留 pending 不写）、仅离开 cancel；onBackPressed：sysmenu 分支（3766 closeSysMenuNow），hidden 时 choicesOpen=false 可到达；titlePanel/backlog/saveLoad 在前；onPause/onStop 不写。平板证据：r93_menu/r93_afterback（≡→菜单→BACK→恢复；日志 back: sysmenu open→close + restore）；r93b BACK-at-choice 首次不经 ≡ 也恢复；pending 打断 349ms→关菜单→reschedule seq=2→25.547 写 1 格 idx=3（不 0 不 2）；已存再开关菜单不重存；选项点手动 SAVE 字段（r93_p0/r96_p0：point=1/text=''/target *dummyselect1/historyCount/start）；读回选项档 skip（r97/r104 curPoint=1 <= startPoint=1）；r104 QUICKLOAD 后 sysmenu 残留已修、首击 skipNextUp 泄漏已修；load 落选项 GL 线程崩溃已修（ui.post）；r100/r104 back_at_choice/restored 截图。
- F：applyPanelFocus（6371-6384）：手动页==lastSavePage→(lastSave-1)%6；quick 页→quickLoadFocus()=point%6（point=autopoint-1；<0 探 59→59 否则 0）；非 lastSave 页→0；clear+setSelect(2 over)；r97（page1 focus=2）/r104（quick focus）✓。
- readchoice：showChoices 用 sceneReaded[sceneKey].select 位按 idx 映射 readKey（3404-3406）；pick 只写 select 位+writeSystemData（3427-3432）；SP readchoice 删 ✓。
- autoSaveMode/触发：autoSaveModePc（6171-6184；0..3 直读/缺或非法→布尔位/均无→1=PC configDefaults）；option gate bit1（6295）；scene auto（6733-6748）：bit2、*start、firstLi==0、ls>0、point=首行/文本=首行、占位+PixelCopy patch、startPoint skip；event（6751-6759）：fl&8 && !curEvent、bit4；schedule（6761-6772）：620ms、waitingChoice+scheduleFallbackScene、skip、bit1、PixelCopy 当前屏；onPause/onStop 不写（10100-10130）；默认 mode1 仅选项存（r92/r93/r95c 只 1 格；场景/event 未触发）；r109 m0/m2/m3 产物在（结果待 writer 汇总）；QUICKSAVE 确认框 r98_qsave_dialog ✓。
- E：去 400/takeLast(8)/3 行截断；buildBacklogRows（3146-3190）：sceneHist 全 50 场景（文本行/sel 场景一行）+ 当前场景 lines[0..li]（li>=0 且 ls>0，0 行不抛）；selectHistoryText（3193-3208）=「選択肢:」+ sel[selIdx].t / nextKey 反查 / 「選択中」= analyst R40 §5-4；SR：blTops 前缀和（blLayout O(n)）、blRowTop O(1)、blVisibleRange 二分、draw/tap/center 只看可见、blWrap O(n)、行高 30*lines+35 动态；证据 50 场景 811 行/18 selRows/46+15ms（r94b）、23 条 1798 行/79+19ms（r94）、滑块/select 行截图、崩溃修（li/max）；数据 maxLines=2（t 最大 67 字符；无 >3 行数据）；旧 --ei oldbacklog 也走 buildBacklogRows（5286+）✓。
- C：选项=PixelCopy 当前屏（r92 mean=120.3；r92_tab_opt_thumb_4x）；手动/QUICKSAVE=lastCrispThumb：SR 4321-4325 drawSysMenu 在 menuSnapHold>0 时直接 return（旧 menuSnapTex 不再进快照）→ r93f_thumb_s4/r96_manual_thumb_4x 纯舞台清晰；scene/event/schedule=当前屏 PixelCopy+Patch；亮度兜底保留。
- G：cfgRaw 51 键（schema config 51==configDefaults 51，全 0..1；类型按 schema）；loadCfgRaw/reloadConfigFromSystem（5909-5938）；cfgSource/cfgSink 只内存（2112-2115）；启动 configInit/configApplySaved 不触发 cfgSink（5669-5730；Y 恢复默认才 5857-5859）；CONFIG 关 dirty→sysSave→writeSystemData(rawCfg)（720-730/6262-6266）+ GameSave.system(rawCfg)（193-194）；旧 0000 缺 autoSaveMode→1；证据 r105_pc_sys/r105_pc_rt/r106_sys_after_close 同 MD5 cf626dbf469a（开/关 CONFIG 不改值字节不变 ✓）；r108b 改值后写盘 hash 不同（20ca82308ebf）；r109 m0/m2/m3。
- 删除：全 kt 无 getSharedPreferences/无 SP/resume/cleanTitle/readchoice/plamemo_config/settings/saveFlags/flagsJson/loadSlotSp/markLoadedPointer 残留（仅注释）；旧 SP 档回退/legacy migrate/unlocks 导入删；--ei fresh 清 save/；showSlots/slotDlg/oldbacklog/savepanel/savepage/saveslot 均调试口且 PC 格式；medals 仅内存（analyst R40 §0-8：PC 本地档无 medal ✓）；GalleryActivity 仍读 assets/unlocks.json、按钮保留（记录）；onPause/onStop 无写；crash 修（r95e/r100/r104）。
- ⑧ 缺功能措辞（见 M6）：PC cmdPrev 仅调试菜单；回跳正常 UI 不可达；Android 不做=对齐（记录）。

## 二、需修（小）/记录修正
- M1（小修，event）：curEvent 只在 loadScene 清（3035）、非 fl&8 行不清 → 每场景仅首块存。PC doText：flag&8 且 !curEvent 存，else curEvent=false（每块首行存）。数据：90 场景含 fl&8，16 场景多块、最多 5 块（全 716 脚本）→ mode3 少存。修：fl&8 行（无论 mode）置 curEvent=true；非 fl&8 行 curEvent=false；测多块场景（mode3）。
- M2（小修，autoSaveModePc）：现读盘（readSystem）非 cfgRaw → CONFIG 改 autoSaveMode 后到 sysSave 前不生效（多无感；sysSave 异步/失败时偏差）；建议 cfgRawReady 时读 cfgRaw（读档后已 reload）。另显式非法值（非 0..3 且无布尔位）：PC default 分支→0；Android→1 → 区分“缺键→1”与“非法→0+布尔”。
- M6（记录修正，⑧）：PC 正常 UI 无回跳：MyHistoryModeFunction 点行=voice；exitProc return true；无整数/_result → cmdHistory 整数分支不可达；goToHistory 仅 main e.pos（cmdPrev 调试菜单 / interruptPrevJump）→ Android 点行=voice only = 对齐；notes “缺功能（记录）：PC 回想回跳”应改为“PC 回跳仅调试菜单/正常 UI 不可达；不做=对齐（记录）”；analyst R40 §4 “回跳入口（正常 UI）”与源码不符（R39 回跳截断不适用）→ 请 analyst/Lead 确认改 notes/item4。
- M4（记录）：scene/event 自动缩略图=PixelCopy 当前屏：event 行时可能含上句消息窗；scene 首行帧可能上一场/转场/黑→兜底旧图；PC capture 9 纯舞台 → mode2/3 手改档如实记录（默认 mode1 不触发）；schedule（默认 mode1 可达）捕获帧=日程 UI（应无消息窗；记录）。
- M5（记录）：HUD 手动/QUICKSAVE 无菜单→lastCrispThumb 旧/空→fallback PixelCopy 当前屏（可能含消息窗）；PC 手动只走菜单=纯舞台 → 记录（非阻塞）。
- M7（记录）：Gallery 仍读 assets/unlocks.json（包内无→全锁；按钮保留；PC EXTRA 不依赖）→ 记录不阻塞；medal 仅内存（PC 本地不存；重装丢，记录）；旧设备 readchoice 已读色丢（旧档无 rdscene.select；记录/可接受）。
- M8（记录/可选）：stale 注释（MA 140“存在 SharedPreferences(settings)”；GameSave 400-402；SR 5558/10446/10463/10491/10574/10837/10878 仍提 unlocks.json/plamemo_config）→ 顺手改。
- M9（确认）：schedule BACK 现=无动作（openSysMenuWithChoices 被 schedule 守卫拦；okigae/skinship choices 的 BACK=关选项+恢复 msgwin）；与“维持原关面板”核对 schedule 期望（若要关日程/回日历需补分支）；≡ 已隐藏 ✓。
- M3（记录/待 H）：scene 自动 text/point 细节（PC 在 doText 之前：text=旧 saveText?；Android text=首行/point=首行）→ mode2 实测与 PC 核对。

## 三、H 未闭合（终签前需）
- 已有产物待汇总：r109 m0/m2/m3（0=无自动/QUICKLOAD 空 r109_m0_quickload_empty.png；2=*start 首行；3=event fl&8，多块见 M1）；CONFIG 往返（r105/r106/r108/r108b）；PC 0000 config 重载；旧 0000 缺 autoSaveMode→1。
- 未闭合：读 PC 10_00→进选项不新增/autopoint 不变（代码 skip + r97/r104 自存；PC 实档待测）；23 条 load→立即存不 +1 + 回环追加；空 hist 写 0/[]；未知 id/flags 合成档；手动 60（page9/55..60/lastSave=60/重开页；r97 仅 lastSave=2）；连拍无闪；EX675/676 回归（accept 7/7/crash 0B/recents/FX）；full 平板。
- 终签条件：M1/M2 修（或明确记录不改）+ M6 notes 修正 + H 上述实测 → 我出 R40 终签。


---

## 附：R40 终签（HEAD f0a5175；2026-12-30 16:25）—— 通过；可合并 main（附记录）

- 对象：temp/ex677-pc-parity @ f0a5175（链 7d45034→8f54960→dc97cb7→1553971→7f594d6→cb8ef0a→746e724→f0a5175）；f0a5175 = 仅 MainActivity +23/−15：M1 event curEvent 按 fl&8 块（非 fl 行复位；fl&8 行无论 mode 置位）+ M2 autoSaveModePc 读 cfgRaw（未就绪退回盘）、档位 1/2/3→位 1/3/7、显式非法→布尔位（缺键/cfgRaw 就绪→1）；调用点 and 1/and 2/and 4 按位掩码语义正确（此前 2/3 档 and 4 恒 0 → mode3 event 不触发，已修）。M1/M2 审=通过。
- M6 采纳：PC 正常 UI 无回想回跳（MyHistoryModeFunction 点行=voice；exitProc return true；openHistory 返回 "" 非整数 → cmdHistory 整数分支不可达；historyJump 无调用者；goToHistory 仅 cmdPrev 调试菜单/interruptPrevJump）→ Android 不做=对齐；回跳截断不适用；notes L295 + analyst R40 L73/76 已更正。
- 证据（已核）：accept flat 7/7（r110 lite f0a5175 / r113 full；r111 为旧包不计）；PC 10_00 选项档 load → option autosave: skip (curPoint=1 <= startPoint=1)、无新增自动槽、autopoint 11 不变；23 条档 load→saveafter → historyCount 23→23（非 24）、slot1 36 保留、autopoint 11 不变、lastSave=1（=PC 槽+1）；full pm-player-full-EX677.apk = 1,621,410,303 B / ADF8D6D684FCB691B8B030ACFDC95D5E，平板 MD5 匹配、title 正常（r112_full_title.png）、crash buffer 空、recents clean；G config 往返（r105_pc_sys/r105_pc_rt/r106_sys_after_close 同 MD5 cf626dbf469a = 开/关 CONFIG 字节不变；r108b 改值写盘 hash 不同；r109 m0/m2/m3）；E 50 场景 811 行/18 select 行/46+15ms、B BACK 全过（r93/r93b/r104）、C 手动纯舞台（r93f/r96）+选项 PixelCopy（r92 mean=120.3）、F 焦点（r97/r104）。
- 未闭合/记录（非阻塞，已入 notes L294；合并/docs 时保留）：
  1) 空 hist→0/[] 实测、未知 id/flags 合成档实测未逐项（代码：gamedata 恒按 sceneHist 写 0/[]；adopt 未知 scene 跳过；flags raw 保留——静态核通过）。
  2) autoSaveMode 2/3（event 多块 16 场景/最多 5 块）仅 m0/m2/m3 产物+代码，未逐块实测（M1 已按 PC 每 fl&8 块）；60 槽 page9 槽 55..60 存/读+重开页、连拍无闪（scene/event/schedule/option/manual/quick）、EX675/676 逐项回归未跑（accept flat 7/7 覆盖 flat/skinship 路径；SR 改动未触及 drawFx/星/彩虹渲染——静态核；建议后续补一次 FX 视觉回归）。
  3) M3 scene auto text/point 细节（PC doText 之前 vs Android 首行文本/point；mode2 手改档）；M4 scene/event 缩略图当前屏（上句 msg/首行转场/黑→兜底旧；mode2/3 手改档）；M5 HUD 手动/快存无菜单 fallback 当前屏（含 msg）；M7 Gallery 仍读 assets/unlocks.json（包内无→全锁，未改；PC EXTRA 不依赖）；M8 stale 注释；M9 schedule BACK 无动作（守卫拦菜单；okigae/skinship=关选项）。
  4) 旧设备 readchoice 已读色丢（旧档无 rdscene.select；记录/可接受）；medals 仅内存（PC 本地档不存；重装丢失，记录）；emulator 未用（不稳）；平板原 0000 已恢复、测试档清理。
  5) EX676/R39：其未闭合项（PC 10_00 不新增、23 条 load→save、手动纯舞台缩略图、accept、PC 选项档 skip、PixelCopy 平板 r92）已在本轮覆盖 → R39 可随 R40 一并关闭；仍余：手动 60 page9/55..60、连拍无闪（同上 2）。
- 文档/notes 同步（Lead）：notes L288 旧“缺功能（记录）…待 analyst 确认”建议改为 M6 措辞（L295 已给）；补 f0a5175 终签/未闭合清单/证据 hash；docs 同步后合并 main。
- 终判：EX677（f0a5175；lite f0a5175 / full ADF8D6D684FCB691B8B030ACFDC95D5E）—— 通过；可合并 main（附记录）；无需修（未闭合项如上，不阻塞）。承 R31–R39。
