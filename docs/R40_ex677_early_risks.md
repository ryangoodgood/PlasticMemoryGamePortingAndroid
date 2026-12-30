# R40 早期风险/范围：EX677（全部对齐 PC + 舍弃 Android 额外状态；仅 PC 格式可玩）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 14:23-15:00；基线 temp/ex677-pc-parity @ main 7d45034（EX676 已并入 main：f2679c6 + M1 f0f565b + M2 迭代 4d3cb82/f067b4d/b8f6a7f；EX676 遗留：PixelCopy 选项缩略图待平板实测；R39 我未终签）；writer 尚未 WIP（14:23 工作树干净）。
- 用户 14:22：语义差异清单全部对齐 PC + 舍弃 Android 额外状态（仅 PC 格式可玩）+ 安装平板。
- 结论：范围很大（= item4 1-19 + 额外状态清理）；最大风险 G（config 持久化迁 save/0000）与 A（去 onPause/场景自动存 + autoSaveMode）；B 需重做 M1 的 BACK 语义；D 的回想跳转缺功能待 analyst 确认；E 含每帧 O(n²) 性能坑；C PixelCopy 平板待验。

## A) autoSaveMode / 去 onPause / 场景/事件/日程自动存
- PC 事实：configDefaults（assets/config/save_index.json，51 项）含 autoSaveMode=1、autoSaveSelect/Scene/Event=0。envplayer 3271-3335：INVOLVE_AUTOSAVE_MODE=true → 只按 getConfig("autoSaveMode",-1) switch：0→0、1→1（仅 select）、2→1|2、3→1|2|4；其他/缺省→0+三个布尔位。设置 UI 只切 0/1（override 2600-2622 getAutoSaveMode/setAutoSaveMode；CONFIG 行 override 2516-2517；SR 5501 已有 autoSaveMode 行）→ 正常用户只有 0/1；2/3 仅手改 config 可达，但解码/触发须按 PC 支持。
- 触发：select=EnvSelectDialog.onMotionStop("show") 且 firstFlag（967-975→5162-5169；条件 (startPoint==null||curPoint>startPoint)&&mode&1）；scene=行 obj==1 且 firstScene && 同 startPoint 条件 && mode&2（6036-6040）；event=doText flag&8 且 !curEvent && mode&4（4843-4855）；execAutoSave 仅 isNormalPlay()（sceneMode==0；3387/7183-7186）→ 标题/换装/肌肤接触不存；菜单 QUICKSAVE=cmdAutoSave（confirm YESNO_QSAVE 默认 no→execAutoSave 自动槽轮转）；schedule select 属 select 类（type=schedule；canCommand=false/canHide=false）：PC 13_04/14_00 自动档含日程 UI（capture 20）→ mode&1 时日程首显也自动存。
- Android 现况（7d45034）：选项首显自动存（EX676；startPoint 哨兵/point=1/text 空）；无 autoSaveMode 解码（选项总是存）；scene-end 无 sel 仍 autoSavePc（5473）；onPause/onStop autoSavePc(advance=false)（10153/10114/10122，选项点已跳过）；schedule pick 3448、schedall 3351、schedule_day 9732；quickSavePc 写 quickdata（PC 入口不可达）；菜单 QUICKSAVE=cmdAutoSavePc（待核是否 confirm/写 quickdata）；无 event 自动存。
- 风险/建议：
  1) config 迁移：autoSaveMode 等 51 项 config 现在持久化在 SP plamemo_config（cfg.*）（MA 2104-2125 cfgSource/cfgSink）；EX677 必须改读/写 save/0000 config，否则 CONFIG/自动存开关失效。危险点：SR 初始化 cfgBackup 循环（5860）会回调 cfgSink 把备份默认值写一遍；若 cfgSink 直接写 save/0000 → 启动即覆盖 PC config。必须：cfgSource 只读 0000 config（类型/1ULP 按 configDefaults 51 项）；cfgSink 只改内存+置 dirty；写盘只在 CONFIG 关闭/存档/标题 sysSave（或仅用户改动后）；读 PC 档后 cfgVal 重载（applyConfigValue 同步 textSpeed→msPerChar=(1-t)*50、autoSpeed→autoWaitMs=(1-a)*2000；默认 0.6/0.4→20ms/1200 ✓）。
  2) 自动存按 mode：select（envselect + schedule 首显；schedule 现无 show 时机点→需在日程面板显示完成时存，缩略图=日程 UI）；scene 仅 mode&2 且 firstScene+startPoint 条件（场景第一行 obj==1 处，非场景尾；缩略图纯舞台；此时屏上可能仍上一场/转场→抓图风险）；event 仅 mode&4（Android 行 flag&8 映射字段待核；PC 在清 msg 前，但 capture 9 不含 msg；Android PixelCopy 会含屏上 msgwin→需纯舞台方案）；默认 mode=1→scene/event 不触发。
  3) 去掉：onPause/onStop autoSavePc（PC 无挂起写）；scene-end autoSave（改 scene 首行 mode&2）；schedule pick/schedall/schedule_day（PC 只在正常存档写 flags；schedule_day 改动待下次 auto/manual 才落盘→强杀丢当日选择，PC 同）；pick 已不存 ✓。
  4) 回归：去 onPause/onStop + 去逐行 resume 后，强杀/切后台只保留上次选项自动档/手动档/QUICKSAVE；默认 mode=1 时两选项之间（长文本）可能回退到上一选项点（PC 同）；title CONTINUE 子菜单=LOAD 手动页+QUICK LOAD 自动页（PC 14520-14536；Android 4845-4862 已有）→ 只有自动档的玩家从 CONTINUE→QUICK LOAD 读；autoSaveMode=0（CONFIG 关）→ 无自动档/QUICKLOAD 空/强杀回退上次手动（PC 同）；验收覆盖。
  5) 菜单 QUICKSAVE：PC 有 confirm YESNO_QSAVE（默认 No）；Android cmdAutoSavePc 待核；EX677 对齐→默认弹确认（UX 变化，PC 对齐）；quickdata 路可保留字段/不写（item4 15）。
  6) QUICKLOAD 页 0 已核=物理页（非逻辑最新 6）：override doAutoLoad(no)=doLoad(no+dataCount=60) 绝对槽；getFilePage(type=1,page)=page*6+i 绝对；MyQuickLoad.fileStart：point=autopoint-1，<0 时探 doAutoLoad(59)→page=9 否则 0；pageNo=point/pageSize；motFcs=point%pageSize（override 7890-7924）→ writer/现实现（page=(autopoint-1)/6 + apNext==0 探 59）正确；analyst R39 页0=最新逻辑6个 不成立（doAutoLoad(0)=最旧物理槽）。仅缺 QUICKLOAD 焦点=(autopoint-1)%6；翻页后焦点行为待核（motFcs 仅 onPreInit）。

## B) 选项点开菜单（≡/历史）与 M1 suppressMsgWin/BACK/TITLE/LOAD
- PC：普通选项（pm_envselect）selectCommands：key12→cmdSysMenu、historyKey→cmdHistory（override 107-117）；schedule/okigae/skinship（423-468 canHide=false,canCommand=false）不可；开菜单 enterMsgMode(hideSelect=true)→selectPanel.hide()，关 cancelMsgMode→selectPanel.show()（首显 auto-save 已发生→firstFlag=false 不再存；若 show 未完就开菜单，恢复后 onMotionStop("show") 再触发一次 auto-save（firstFlag 仍 true））；BACK 不在 selectCommands（doSelect cancel 默认 0）→ PC 对 BACK 无动作；选项点手动档可达（开菜单 select 隐、msg 已 msgoff）→ capture 9 纯舞台；数据 point=1、text 空；读回选项重显、startPoint=curPoint → 不自动存。
- Android 现况：choicesOpen 时 ≡ 隐藏（updateSysBtn 5125-5128 等）；EX676 M1：BACK 在选项点=closeChoices+恢复 msgwin（与 PC BACK 无动作不一致）；选项点手动存被 doSaveAt/saveSlot 的 lines==0 拦截（7239 等）→ PC 可达的选项点手动存 Android 不可达。
- 建议：普通选项（仅 pm_envselect；schedule 自定义屏/room 不算）允许 ≡ 与 BACK（Android BACK=PC Del/menu 等价键）：打开菜单/历史时隐藏选项面板（保留 items/waitingChoice/choiceT0 状态或以状态机 hidden）、msgwin 保持隐藏、暂停 optionSave pending；关闭菜单（非退出）→恢复选项且不重复自动存（若 pending 被打断→重调度 560ms 自动存一次，对齐 PC firstFlag/show-stop）；菜单 TITLE/LOAD/QUICKLOAD→选项永久关闭+恢复 msgwin+取消 pending；BACK 在选项点建议=开菜单（PC Del 等价；PC BACK 无动作须 notes 说明）；菜单→BACKLOG→关回菜单→关菜单恢复选项；选项点手动存：放开 doSaveAt/saveSlot 的 lines==0 拦截（choiceNode：point=1、text=""、缩略图=纯舞台；不要选项条）；读回选项手动档不自动存（startPoint=1=curPoint）✓；M1 状态机：suppressMsgWin 仅在离开选项恢复（pick/TITLE/LOAD/退出/clearScreen/loadScene/新游戏）；选项隐藏+菜单期间保持 hidden；BACK-at-choice 走菜单不再直接恢复；msgwin 再现时下一句 show 正常。
- 风险：选项显示状态机（hidden/restore）与 choiceRects/hover/press/close 动画/panelOverAdv/screenState；菜单快照 lastCrispThumb 必须在“选项已隐藏”帧抓（否则含选项条污染手动/QUICKSAVE）；schedule/房间 ≡ 也需按 PC 隐藏/禁用（现 schedule 时 waitingChoice=true 但 choicesOpen=false→≡ 可能可见；room/skinship sysBtn 待核）。

## C) 缩略图 5 触发 + PixelCopy 平板实测
- PC 5 类：① 选项/日程 select 首显自动档=场景+选项/日程 UI（schedule capture 20；无 msg/菜单/面板）；② 手动（SAVE 面板）=纯舞台（开菜单时 select/msg 隐；capture 9）；③ 菜单 QUICKSAVE=纯舞台（菜单 22/26 排除、msg 隐）；④ 场景自动（mode&2，首行前）=纯舞台（capture 9）；⑤ 事件自动（mode&4，flag&8）=纯舞台（capture 9；execAutoSave 在清 msg 前，但 msg 1000000 在 capture 之上被排除）；quickdata 不可达。
- Android 现况：选项自动档=PixelCopy(SurfaceView) 当前呈现帧→裁 stageRect→rgbOf（+亮度检查 fallback 到 last full-scene thumb，绝不写黑）；手动/QUICKSAVE=lastCrispThumb（菜单快照纯舞台；HUD 入口无菜单时旧缓存/fallback）；场景/onPause/日程=pick 时旧 lastThumbRgb。
- 风险：a) 默认 mode=1→④⑤ 仅手改 config 才触发（实现要能测）；④ 场景首行时屏上可能上一场/转场/黑→PixelCopy 抓错/黑；⑤ 事件行屏上有上句 msgwin→PixelCopy 含 msgwin≠PC（capture 9 无 msg；需临时隐 msg 或纯舞台）；b) 日程首显：PixelCopy 当前屏=日程 UI（若已在屏）✓，但需确认 msgwin 已隐；c) 选项码 PixelCopy 平板实测（Lead 用 EX676 full 先测）：真机可用→呈现帧（GL 场景+选项；HUD overlay/debug 文本不在 SurfaceView）；若黑/失败→fallback 到 last full-scene thumb 会丢选项条（用户①②失败）→需备选默认开 FBO 读 sceneFbId 正常帧或保存时同步 PixelCopy；实测前不建议 5 触发全押 PixelCopy；d) HUD 存档/QUICK SAVE（PC 无 HUD 按钮）：无菜单时 lastCrispThumb 可能旧场景/为空→应取当前帧纯舞台（PixelCopy 需隐 msg）否则 PC 手动=当前舞台对不上；至少记录；e) 亮度 fallback 阈值/旧帧内容（可能过亮但错场景）记录；f) 平板分辨率/方向/stageRect 裁剪实测。
- 验收：平板 5 类缩略图 vs PC 样本（10_00/17_00/13_04/14_00；00_00/01/03；QUICKSAVE；手改 config 测 scene/event）+ 实拍对照（无黑带/无 msg/无菜单/无选项污染纯舞台）+ 盒平均口径（rgbOf 现 16:9 裁+双线性，非盒平均；PC/EX553 盒平均；建议修或记录）。

## D) history 四项
1) 首行 flags 时机：PC 快照=进入场景 preEvals 之后：main 5597/5615 doPreEvals→5629-5630 startPoint/setHistoryFlag；loadNextScene 5800-5801 doPreEvals→setHistoryFlag；addHistory 5762 先于下一场景 preEvals→离场场景用其进入时快照。Android：loadScene 3178 pre→3186 curHistEntry 快照；链式 3165-3168 先 push 上一场景再处理下一场景 ✓；adopt 后当前场景不建 entry→离开时新建（load 后 pre 已跑）✓。静态对齐；需核 PC 回想跳转后 setHistoryFlag（4434）与 load 后 5630；若实现 jump 需在对应处重快照；实测旧 PC 23/36/5 条档 load→离开→存，逐条 flags/selidx/scene 对照。
2) 未知 id/flags：PC setSaveData（5489-5513）：h.scene 无 sceneInfo→跳过；flags restoreFlag 只认 flags0 schema（196B）→未知忽略；Android：GS 326 sceneKeys.getOrNull(id) ?: continue（跳过；循环 minOf(cnt,arr.size) 与 PC 同丢）；flags：GS 329-331 全键塞进 game/str（未知进内存），写回 flagsOf 138-147 只写 schema 字段→未知丢弃（PC 同）；需核 PC restoreFlag 对缺键/字符串/非数值行为；合成档（id=999/未知 flag/缺 flags）对照 PC 重写结果。
3) 空 hist=0：Android GameSave.gamedata 76-92 hist 空则保留旧记录（不写 0）→改恒写 historyCount=hs.size 与 history=hs（空）；PC getSaveData 恒写 histories；风险小（读 PC 档 hist 非空）；测试：空历史场景存→覆盖旧槽→historyCount=0/history=[]，再读无回想。
4) 回跳截断 / PC prev-jump：PC cmdHistory（7364-7376）：pos=openHistory(); if typeof pos=="integer" → interruptHistoryJump(pos) → main 5680 goToHistory(e.pos)（4379-4415：getHistoryInfo(pos,true)→resizeHistory（4046-...）截断目标之后、重算 historyLines→恢复历史 flags 快照→跳到该 scene/point）；cmdPrev（前选择）只在 debug menu（openDebugMenu 7426）→ prev-jump 不算缺功能；真正待核=MyHistoryModeFunction 是否有返回整数 pos 的动作（点行=仅 voice 647-662；override 475-560 待读）→ 若有→Android 缺“回想跳转+截断”功能（决定实现/记录）；若恒 null→PC 死代码，不实现截断。

## E) 回想 50 场景 / 去 400 cap / 去 3 行截断
- PC：histories 50 场景全量；backlog 行=各场景 text 行（缓冲窗口 HISTORY_BUF_MAX 懒加载）；行高随行数增长（>3 行继续长）；点行=语音（无跳转）；滑块/滚动。
- Android：history 行表在 MA 5641 if (history.size>400) removeAt(0)（400 cap）；adopt 3295 takeLast(8)（读档只重建最近 8 场景行）；SR BL_MAX_LINES（7370 注释：超 3 行截断加省略号；高 28/58/86=1/2/3 行）；openBacklog 全量建 backlogRows2（7332）；drawBacklogRows（7701+）逐行 blRowTop(i)（7410-7420 从 0 累加→每帧 O(n²)）；滚动/滑块 O(n) sum。
- 风险：去 400/50 场景后行数数百~1000+：a) openBacklog 全量 text layout 耗时（测）；b) 每帧 O(n²)+全行循环→掉帧（必须预计算前缀和/只画可见窗口/懒建）；c) >3 行：换行/行高/行底（0002/0003/0004=1/2/3 行；4+ 行 PC 怎么画需核）/语音命中/滑块/高亮；d) adopt 全 50 重建或懒加载（推荐懒建，避免读 PC 档卡顿）；e) 数据探针：真实台词 wrap 后最大行数（text 上限 80 字符；PC 对话框 3 行窗口→实际台词可能≤3 行？若全≤3 则仅清理；若 4 行存在必须处理行底/高度）。
- 验收：23 条 PC 档/50 场景极限档/>3 行长行；打开/滚动/滑块/语音/高亮/关闭帧时间与内存；无 400 截断/无省略号；读档后行重建。

## F) lastSave 焦点
- PC：SAVE/LOAD 打开 page=(lastSave-1)/6（lastSave 1 基；无 lastSave=0→页0/焦点0）；motFcs=(lastSave-1)%6→onPreInit initMotionFocus(motFcs)（override 7601-7640；焦点=该槽 over/高亮态）；QUICKLOAD 页=(autopoint-1)/6（apNext==0 探 59→页9 否则页0），motFcs=(autopoint-1)%6；翻页后焦点行为待核（motFcs 仅 onPreInit）。
- Android：缺焦点；实现：openLoad/openSave/openQuickLoad 设 loadPage 后 setSaveSlotSelect(focusSlot, 2f over)（视觉对齐 pm_saveload select 态，需对照 PC 截图）；空槽也聚焦（PC 无条件）；翻页/关闭 clearSaveSlotSelect；press/hover/点击反馈不冲突；验收：lastSave=7→页1 焦点0；存 55..60→lastSave=60→页9 焦点5；QUICKLOAD 焦点=(autopoint-1)%6（apNext==0→5）。

## G) Android 额外状态删除清单（完整性 + 破坏风险）
- 现状清单：SP plamemo_config（CONFIG 值 cfg.*；MA 2104-2125 cfgSource/cfgSink；旧配置迁移；4927 CONFIG 打开读 SP）；SP settings（msPerChar/autoWaitMs；5969/5976 put、6964 get；由 applyConfigValue 换算）；SP save（flags 6189/6197/6173 saveFlags/loadFlags/applyFlags；onPause/onStop 写；readchoice 7095/3525；cleanTitle 2051/2664/5545/6783/9764/10138/10142；scene/li/bgm 5544-5546；旧槽 slotN_* 旧回退）；filesDir/session/resume.json（writeResume/readResume 6652-6685；5544-5546/9763/10114/10122）；assets unlocks.json 导入（loadUnlocks 2986-3069；迁移 2422-2431；2994 注释 assets 现已无 unlocks）；GalleryActivity 仍读 assets/unlocks.json ×3（60-70/163-180/968）+ gallery_pc.json；Gallery 按钮 MA 1945（title overlay 是否仍显示待核）；Flow.readed/medals（medals 由 checkRouteMedals 运行时算；SP flags 旧存；GS 不持久化 medals）；--ei fresh 清 SP；HUD ≡/存档/QUICK SAVE。
- 删除风险/替代：
  1) config（最高危）：删 SP 前必须迁 save/0000 config；否则 CONFIG 全失效/回默认/覆盖 PC config（启动 cfgBackup→cfgSink 写盘坑）；保留：音量、textSpeed、autoSpeed、voice levels、autoSaveMode、useTouchScreen 等 SR 行对应 PC 键；类型/1ULP 按 configDefaults；读 PC 档后 cfgVal 重载；CONFIG 关闭/标题落盘以保功能。
  2) resume/cleanTitle/SP scene+li/bgm/flags：删后无逐行/挂起恢复；冷启动恒标题（PC 同）；--ei fresh 改清 save/；清理 pendingScene/pendingLi/readResume/writeResume 调用点；强杀丢进度（PC 同，A 已述）。
  3) readchoice SP：删后全部改 rdscene.select 位；现 showChoices 只 OR 当前场景位、readKey 跨场景/无跳转项 text 键可能冲突→建议按 sceneKey+idx 判已读（直接用 sceneReaded[sceneKey] bit）；写盘已有；验收：PC 档 select 位→已读橙；选后重进/重启仍橙；SP 清空不丢。
  4) 旧 SP 存档回退（loadSlot/loadSlotSp/showSlots/slotN_*）：删后旧 Android SP 档不可读（用户接受）；title/LOAD 只认 save/0001；--ei saveslot/loadslot/slotdlg 调试口改/删；不留死代码致空槽/崩溃。
  5) unlocks 导入/迁移：删后新装=seed PC 默认 0000；老装（无 0000 只有 SP/unlocks）若删迁移→解锁回默认（用户接受但需确认老装已有 0000；EX362 后存档会写）；建议保留一次性迁移或明确接受；GalleryActivity：按钮保留必须改读 save/0000（rdfile/rdscene/sysflag），否则删按钮/Activity（PC EXTRA GL 已覆盖；assets 无 unlocks 现状下本残缺）；medals 确认无 UI 依赖 SP（若依赖补由 sysflag 推导）。
  6) SP settings：删后由 config textSpeed/autoSpeed 换算并启动 applyConfigValue 同步；默认 20ms/1200 ✓；别再双写。
  7) 其它：--ei fresh 清 save/；cleanTitle/resume UI 删；SP flags 序列化（6173-6215）若删确认无引用；只 grep 到 save/plamemo_config/settings 三类 SP；保留 --ei/--es 调试与 HUD（触屏 UI，语义按 B/C）。
## H) 验收矩阵（建议）
- A 自动存：默认 config=1→选项存 1 格（point=1/text 空/选项缩略图/autopoint+1/endScene 不存）；读 PC 选项档→不新增（skip）；场景尾/onPause/onStop/切后台/强杀→不写自动槽；config=0→选项不存；手改 config=2→场景首行存（纯舞台）；config=3→+事件行存；CONFIG 改 autoSaveMode→重启生效；读 PC 档后开关显示正确；title CONTINUE→QUICK LOAD 页/槽；菜单 QUICKSAVE 确认/自动槽轮转；日程选择自动档含日程 UI/时机首显/mode=0 不存。
- B 选项菜单：≡ 可见；点≡→选项隐+菜单；关→选项恢复无二次存；菜单 TITLE/LOAD→msgwin 正常；BACK 选项=菜单再 BACK=关回选项；选项点手动存有效（point=1/text 空/纯舞台缩略图）、读回选项重现不自动存；读档落选项开/关菜单不存；schedule/房间 ≡ 不开；lastCrispThumb 纯舞台。
- C 缩略图（平板）：选项（场景+选项条/无 msg/菜单/黑带）、日程（日程 UI+立绘）、手动（纯舞台；HUD 与菜单）、QUICKSAVE（纯舞台）、scene/event（config2/3）；fallback 检查；盒平均口径；vs PC 样本+实拍。
- D 历史：旧 PC 23/36/5 档 load→存=原；离开→+1；回环追加；空→0；合成未知 id/flags=PC；jump 若实现：截断/flags 恢复/不自动存/再离开 +1。
- E 回想：23 条/50 场景打开帧时间、滚动/滑块/语音/高亮；>3 行行（若存在）；无 400/无省略号；读档重建；关闭。
- F 焦点：lastSave=7→页1 焦点0；存 55..60→lastSave=60→页9 焦点5；QUICKLOAD 焦点；翻页/关闭/重开；空槽；与 hover/press 不冲突。
- G 移除：全新安装→seed PC 0000/CONFIG 默认/改 CONFIG 重启保留/存档读档自动存已读橙 ISLA EXTRA 正常；清 SP/删 resume/unlocks 后不崩不丢 PC 数据；旧 SP 档不可读（预期）；Gallery/medals 处置；accept 7/7/crash/recents/full 平板安装。
- 回归：EX675/EX676 已签项复跑；title/EXTRA/room/skinship/日程/换装 不受 config/SP 移除影响；onPause 行为变化写 notes/回用户。


---

## 附：Lead 决定后的审点（EX677；2026-12-30 15:10；供 R40 终审逐项核）

- 决定：C=PixelCopy 当前屏（平板已验证 r92_tab_opt_thumb_4x mean=120.3）；手动=lastCrispThumb（平板再验纯舞台）；场景自动=PixelCopy 纯舞台（先隐 msg，首行应用后下一帧抓）；日程自动=PixelCopy 当前屏（含日程面板，先隐 msg）；保留亮度兜底。B：BACK=PC Del→开菜单（隐选项/msg、暂停 optionSave；关菜单恢复选项+pending 被打断重调度 560ms 一次；≡ 同；BACK 不再关选项；菜单→TITLE/LOAD 关选项+恢复 msgwin+取消 pending；schedule/okigae/kinship 不可开菜单、≡ 隐、BACK 维持原关面板）。Gallery 改读 0000 或暂留 assets 注记，不阻塞。老装迁移/旧 SP 档/unlocks 导入/resume.json 全删。scene/event 自动档仅手改 config，做逻辑+当前屏捕获；event flag&8 无字段则不做并记。回想跳转等 analyst，存在且 Android 无→先记录缺功能。性能：前缀和/只画可见/懒建+耗时。G 最后分步删并每步回归。
- 我补充核到的 PC/数据事实（writer 实现请按此，避免偏）：
  1) **PC scene 自动存不是“任意场景首行”**：firstScene = scenario.label == scnStorage.scenes[0].label（envplayer 3651）→ 仅**该剧本文件第一个场景**（通常 *start）；触发在场景行 obj==1（text id 1 首句，6036）且 (startPoint==null||curPoint>startPoint) && mode&2。Android 映射：场景 target==文件首 label（*start 一类，需核非 *start 文件）/首句（baked 行 i 或首文本行）；别做成“每个场景进入都存”。缩略图=纯舞台（PC capture 9）；Android PixelCopy 当前屏在首行应用后下一帧抓，若首行带 tr/bt 转场→可能抓到转场/黑→亮度兜底（可能落旧图，记录）。
  2) **event flag&8 字段存在**：baked script 行有 fl（13068/13071 行）→ fl&8 可判；PC doText flag&8 & !curEvent（4843-4855，在清 msg 前，capture 9 无 msg）；Android 若做：先隐 msg 再 PixelCopy（会有 1 帧 msgwin 隐去→仅 mode3 可达，记录）；行数/语义请用数据核（fl&8 行计数）。
  3) **回想 >3 行数据风险低**：baked 文本 t 最大长度 67 字符（全 716 脚本 13071 行，>72 字符 0 行；24 字/行→≤3 行）→ 去 3 行截断对现有数据基本无 4 行行；仍按 PC 动态行高实现即可，4+ 行行底若出现再处理（记录）。
  4) **回想行数规模**：13071 文本行/716 场景，平均 18 行/场景；50 场景≈900 行（大场景可更多）→ 必须预计算 blRowTop 前缀和（现 O(n²)/帧）+ 只画可见窗口；adopt 全 50 重建若卡→懒建（打开/滚动时建）并记耗时；滑块/滚动/语音命中用前缀和。
  5) **手动/QUICKSAVE 的 HUD 入口**（PC 无 HUD 按钮）：无菜单时 lastCrispThumb 可能是上次开菜单的旧场景/为空 → 会存错场景/空缩略图；请定义：HUD 手动/快存改用 PixelCopy 当前纯舞台（先隐 msg）或记录/限制（PC 手动只走菜单）；至少不得写旧场景图当当前档缩略图。
  6) **选项点手动/QUICKSAVE**：PC 可达（开菜单 select 隐/msg 隐→capture 9 纯舞台）；Android doSaveAt/saveSlot 的 lines==0 拦截要放开 choiceNode（point=1、text=""），缩略图=lastCrispThumb（需“先隐选项再 arm 菜单快照”=纯舞台）；读回选项手动档不自动存（startPoint=1）；菜单 QUICKSAVE 在选项点也走 choiceNode 覆写+轮转+confirm。
  7) **G config 迁移回归**：迁移后 CONFIG 打开/关闭不改值 → save/0000 config 逐字节不变（1ULP/类型，PC config 51 项含 autoSaveMode/autoSaveSelect|Scene|Event）；启动 cfgBackup→cfgSink 不得写盘；读 PC 档→cfgVal/开关显示 PC 值；CONFIG 改 autoSaveMode→重启生效；清 SP 后默认=configDefaults（autoSaveMode=1、textSpeed=0.6→20ms、autoSpeed=0.4→1200ms、音量/voice 默认）；旧 0000 缺 autoSaveMode→补 1；readchoice→rdscene.select 按 sceneKey+idx（SP 清空后已读橙不丢；PC 档 select 位读回）；--ei 调试口（fresh/savepanel/savepage/saveslot/quicksave/backlog）与新状态不冲突；accept_skinship.ps1 仍 7/7（若脚本依赖 SP/旧 debug 口需同步）。
  8) **F 焦点**：先对照 PC 截图确认焦点视觉=over 还是 on（pm_saveload select 态；空槽也聚焦）；翻页后焦点行为（PC motFcs 仅 onPreInit）；QUICKLOAD apNext==0→point=59→页9 焦点5 vs 不可读→point=0 页0 焦点0；焦点与 hover/press/点击反馈不冲突；关闭/重开不残留。
  9) **B 状态机核**：选项隐藏期间 choicesOpen() 假但 waitingChoice 真（advance/auto/next 仍被挡）；updateSysBtn ≡ 在普通选项显示、schedule/room 隐藏；BACK/≡ 在选项点→隐选项+开菜单；菜单快照帧=纯舞台（先隐选项再 arm menuSnap）；菜单→BACKLOG（Android 现 closeSysMenuNow+openBacklog(fromMenu)）关闭后回菜单→关菜单恢复选项；菜单→TITLE/LOAD/QUIT→选项永久关+恢复 msgwin+取消 pending；关菜单恢复选项不二次存；pending 被打断（560ms 时菜单开着）→恢复后重调度一次；已存过（pending=false）→永不二次存；读 PC 选项档（startPoint skip）→菜单开/关后仍不存；退出到标题/新游戏/读档后无 stale 选项恢复（choiceT0/hidden/items 清理）；msgwin 恢复只在离开选项（M1）；菜单快照不能含选项条。
  10) **R39/EX676 状态**：M2 PixelCopy 平板已验（Lead r92_tab_opt_thumb_4x）；R39 仍未终签（缺：读 PC 10_00 不新增/autopoint 不变、23 条 load→save、手动 60、连拍无闪、accept/crash/recents）→ 请 Lead 定：EX676 余项并入 EX677 回归一并终签，或先补测后我签 R39。EX677 改动 B/C/G 会覆盖 EX676 的选项缩略图/菜单/自动存口径 → R40 终审按 EX677 最终态核 EX676 验收项。
