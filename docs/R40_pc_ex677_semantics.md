# R40 PC 只读研究（EX677）：语义差异全部对齐 PC + 舍弃 Android 额外状态

- 作者：pc-fx-analyst（只读，不改代码）；时间 2026-12-30 14:23–15:35；基线：main @ 7d45034（EX676 收尾）；App 对照 = 当前工作树（writer 已开始 EX677 A：curEvent/event 自动存 100-101/3203/5655/6842-6848）。
- PC 源：work/script_src（envplayer/override/savesystem/envsystem/system/selectdialog/motionpanel）+ pm_saveload.json + PC 样本档 + 烘焙脚本 transplant/Android/assets/script（716 个，fl=PC text.flag）。
- 编号说明：Lead 提到的「D④/E/G」在 docs/work 里未找到带编号的 EX677 方案文档（只有 EX668_NOTES B8 与 R39 评审）；本文件按 Lead 消息 1)-8) 分节，并在 §8 给出 SP 删除清单（G 语义）与 D/E 建议；请 Lead 自行对上编号。

## 0. 结论速览（先看这几条）
1. **autoSaveMode 解析**（envplayer 3271-3334）：canAutoSave()=autoDataCount>0；INVOLVE_AUTOSAVE_MODE=true（2557）→ switch(getConfig("autoSaveMode",-1))：0→0；1→1；2→1|2；3→1|2|4；**default（缺省/-1/其它）→ 从布尔 autoSaveSelect(bit1)/autoSaveScene(bit2)/autoSaveEvent(bit4)**（3295-3311）。样本 config：autoSaveMode=1，三布尔=0 → **mode=1（仅选项）**。若某 PC 档缺 autoSaveMode 且三布尔=0 → mode=0（全关）。
2. **四类触发**：select 首显（bit1，onFirstSelectShow 5162-5169，条件 (startPoint==null||curPoint>startPoint)）；scene（bit2，sceneMain 6015-6040：读整型行 obj==1 时、firstScene(=脚本首场景，本作 179 个脚本首 label 全为 *start)、同 startPoint 条件）；event（bit4，doText 4843-4860：text.flag&8 && !curEvent，无 startPoint 条件，场景载入清 curEvent）；系统菜单 QUICKSAVE=cmdAutoSave（override 391-399，无 startPoint 条件，旋转自动槽）。**默认只 bit1 生效**。
3. **选项点可开菜单（仅 pm_envselect）**：selectCommands（override 107-117）= key12→cmdSysMenu、historyKey→cmdHistory；canCommand 默认 true；schedule/okigae/skinship canCommand=false（override 431/446/461）→ 不可。开菜单时 enterMsgMode(hideSelect) → EnvSelectDialog.hide()=playWait("hide")（950-953，**不置 visible=false**，select 循环继续等结果）→ select 仍在但内容隐藏；菜单关/取消/SAVE/CONFIG/HELP/QUICK*/历史返回 → cancelMsgMode → canHideSelect() 仍 true（visible 仍 true）→ selectPanel.show()=playWait("show")（955-958）→ **选项恢复**。LOAD/TITLE 走 exitGame 换玩家 → 选项随玩家消失；读档落在选项点→显示选项（startPoint=curPoint → 不再自动存）。
4. **缩略图**：手动/QUICKSAVE/场景自动/事件自动 capture=9 → 纯舞台（msg=1000000 永远排除；菜单 22/26、弹窗 29 > 9）；选项首显：pm_envselect 实测=舞台+选项条（10_00/17_00），schedule（capture=20，canHide=false）实测=舞台+日程面板（13_04/14_00）；infobase(19) 仅 capture=20 且可见时可能入图（样本无）；**无消息窗/菜单/面板**。
5. **history**：读档后 scene 未知 → setSaveData 跳过（不追加）→ 下次存丢弃（historyCount 缩）；**未知 flags 保留**（restoreFlag 克隆全部键 5393-5408；getSaveData clone this.flags 5457；历史 entry flags 同样全量 5494-5495）；空 hist → 存 history=[]、historyCount=0（5436-5459，**不保留旧记录**）。读档→存不 +1；离开→+1；回跳（goToHistory→getHistoryInfo(pos,true)→resizeHistory）截断。
6. **PC 正常 UI 无任何回想回跳**（更正 R40 初版；reviewer 核 746e724 结论一致）：①cmdPrev（7276-7290）只在 openDebugMenu（7409-7437，调试菜单）里调用，play/sysmenu/selectCommands 都没有；②cmdHistory（7364-7376）的 typeof pos=="integer" 分支**不可达**：openHistory→openCommandPanel(pm_backlog, MyHistoryModeFunction)；面板点行=切光标+historyVoice（override 648-661，只播语音）；exitProc（1118-1138）只清文本并返回 true；pm_backlog.json 的退出按钮 result:"" → openHistory 返回字符串/null 非整数；③historyJump（system 216-232）全脚本**无调用者**，pm_backlog.json 也无 jump 绑定/YESNO_JUMP；④goToHistory 只在主循环捕获 HistoryJumpException（5680）时调用，而该异常只由 interruptHistoryJump(pos) 抛出，其调用者仅 cmdPrev/interruptPrevJump（6551/7287，同样只从调试菜单）。⇒ 回跳仅调试菜单可达；Android 不做 = 对齐/不适用。
7. **QUICKLOAD 初始页（更正 R39 的不准确说法）**：PC MyQuickLoadModeFunction.fileStart（override 7870-7939）：type=1 且 page==null 时 point=autopoint-1（<0 时探 doAutoLoad(59)：可读→point=59 否则 0）；**pageNo=point/6；motFcs=point%6**；页内槽 = getFilePage(1,pageNo) → doAutoLoad(page*6+i)（逻辑序：0=最新）。⇒ PC 打开的是「(autopoint-1)/6」逻辑页（autopoint=15 → 页 2 = 逻辑 12..17），**不是**逻辑页 0；这是 PC 自身口径（疑似物理/逻辑混用），对齐 PC 就照做。Android latestAutoPageOffset = (autopoint-1)/6 与 PC 一致 ✓；R39 里建议的"页0=逻辑最新6"**撤回**。
8. **medal**：PC 备份 schema 根键 = config/flags0/gamedata0/gamehead0/gamepack0/gamepackhead0/gamepage0/history0/readed/sysflag/sysflag0/systemdata/titledata0/tusdata0/tuspack0 —— **无 medal**；savesystem 227 this.medal = "medal" in root ? root.medal : null → null；859-875 全空操作；MedalSystem 仅平台插件（3490 "MedalSystem" in ::getroottable()，Steam/PSN 奖杯）→ **PC 本地存档不存 medal**。Android 舍弃 SP 后仅内存可接受（PC 本机也不持久化；代价：清数据/重装丢奖杯，而 PC 平台账号不丢）→ 记录；可选从 sysflag/rdfile 重算（Flow.kt 已有 md18/md22/md23/md28/md30 派生）。
9. **新装 PC**：无 0000/savedata_00.bin → 系统档默认（config.psb 默认；rdfile=0/rdscene=0/sysflag=0/quickdata 空/autopoint=0/lastSave=0）→ LOAD/QUICKLOAD 全空、Gallery 全锁、只能 NEW GAME。Android 包内已无 unlocks.json；loadUnlocks（2986-3033）只兼容旧文件；fresh=1 跳过 → 对齐。**风险**：旧设备升级舍弃 SP 后，readchoice 已读色丢失（旧档无 rdscene.select 位）→ 可接受或一次性迁移。

## 1) autoSaveMode 全部触发
- 配置：见 §0-1。updateConfig 在 config 改动后调用；autoSaveMode 初值 0（3211），每次 updateConfig 重算。
- **select（bit1）**：EnvSelectDialog.onMotionStop("show") && firstFlag（967-976）→ onFirstSelectShow（5162-5170）：条件 (startPoint==null||curPoint>startPoint)&&(autoSaveMode&1) → execAutoSave()（3385-3403：if (isNormalPlay()) doAutoSave(null, getSaveData(), getSaveScreenCapture(), false)）。firstFlag=seltype.first（5232 getval(seltype,"first",true)；EnvSelectDialog.select 961-965）：okigae/skinship 显式 first=false（override 437/452）→ **不触发**；schedule 无 first → true → **触发**（样本 13[4]..19 全部 sel_sche_* 自动档=日程面板缩略图，共 23 槽 ✓）；pm_envselect 无 first → true。
- **scene（bit2）**：sceneMain（6015-6090）：读整型行 obj==1（text id 1）时（6033-6040）：firstScene && (startPoint==null||curPoint>startPoint) && (autoSaveMode&2) → execAutoSave()，**在 doText 之前**；firstScene = scenario.label == scnStorage.scenes[0].label（3651；179 个 PC 脚本首场景全 *start）→ Android 对应 sceneKey.endsWith("|*start")；curPoint = 该场景首个 array 行的 obj[0]（6068；loadNextScene 5790 先置 0，restore(cont=true) 不设 curPoint）；startPoint 语义同 §0-2。触发时机 Android 对应：loadScene 进入 *start 场景、**第一条 text（tx==0 的首个 text 行）显示前**；条件再加"本次落点不是该 *start 场景（读档/回跳落点则 curPoint==startPoint → 不存）"。capture=9 → 纯舞台；此时屏上无选项；msg 可能带上一场景内容（下一条 doText 才 msgon/clear）但 priority 1000000 排除；infobase(19)、skip 角标 > 9 排除。默认 mode=1 → 不触发；若实现须 gate config.autoSaveMode&2。
- **event（bit4）**：doText（4831-4860）：flag=text.flag（=texts[i][4]；convertSceneText 105-106）；if (flag&8){ if(!curEvent){ if(autoSaveMode&4) execAutoSave(); cancelPlayMode(8);} curEvent=true } else curEvent=false；curEvent 在场景载入清 false（3555/3601）。Android 烘焙脚本每行 "fl" = 该 flag（例：fl 216=0xD8、200=0xC8；全 716 脚本 23082 行中 **2069 行 fl&8，分布 90 个场景**）→ **可做**：触发=连续 fl&8 段的第一行（(fl&8) && !prevTextFl8），场景载入清 prev（writer 已加 curEvent 100-101/3203/5655/6842-6848，方向对）。capture=9 → 纯舞台（doText 入口在 msgon/msg.clear 之前，上一句 msg 在屏但被 1000000 排除；无选项）。默认 mode=1 → 不触发；gate mode&4。
- **SM QUICKSAVE**：系统菜单 QUICKSAVE → override 14531-14532 cmdAutoSave() → 391-399：confirm("YESNO_QSAVE","no")（默认否；确认框 29 > 9 不入图）→ infodlg=ConfirmDialog(); execAutoSave(); infodlg=null → 旋转自动槽；无 startPoint 条件；capture=9 → 纯舞台（菜单 22/26 排除、msg 已隐）；isNormalPlay 门。
- **onPause/onStop**：PC **无**（全脚本无挂起存档；::suspend 只是渲染让帧）。Android onPause/onStop → autoSavePc(advance=false) = 额外（写 autopoint 槽不推进；且选项点会写 choiceNode point=1/text="" 旧 thumb——R39 记录）→ 按"舍弃额外"建议删；若保留须标 extra。
- **schedule sel_sche**：走 select 自动存（上面）；capture=20（canHide=false → isSelectCapture=true）→ 舞台+日程面板；样本 13_04/14_00 等 ✓。
- **quickdata**：cmdQuickSave（7227-7233）无调用者 → 不触发。

## 2) 选项点开菜单：状态机与各路径
- 命令集：选项面板激活时 EnvSelectDialog.checkCommand → checkSelectCommand（978-981）→ selectCanCommand && _checkCommand(selectCommands)（7092-7094）；selectCanCommand = !("canCommand" in seltype) || seltype.canCommand（5856）→ pm_envselect true；schedule/okigae/skinship false。
- selectCommands（override 107-117）：key 12 → cmdSysMenu；historyKey → cmdHistory（eval getHistoryLines()>0）。hide/hideSelect 未写 → 默认 true（7041-7042）。
- _checkCommand（7039-7064）流程：onExecuteCommand/prepareCommand → stopAllVoice → env.pauseMus(); enterMsgMode(hideSelect) → func(key) → 若返回非 null exitGame(ret) → cancelMsgMode(); env.restartMus()。
  - enterMsgMode（3042-3062）：msgMode=true；doHideFace；env.pauseMotion(true)；msgWinState→msgoff(500)；if (hideSelect && canHideSelect()) selectPanel.hide()。canHideSelect=selectPanel!=null && visible && selectCanHide（5157-5160）；EnvSelectDialog.hide()=playWait("hide")（950-953）——**不置 visible=false**（MotionPanelLayer.hide 才置 false，但被 EnvSelectDialog 覆盖）→ hide 后 canHideSelect() 仍 true。
  - cancelMsgMode（3064-3083）：canHideSelect() → selectPanel.show()=playWait("show")（955-958）；msgWinState→msgon；pauseMotion(false)；doShowFace；msgMode=false。
- cmdSysMenu（7378-7407）：do { arg=openSysMenu(arg); switch(arg){save→cmdSave; load→cmdLoad; config→cmdConfig; history/backlog→cmdHistory} } while(arg!=null && arg!="close")；openSysMenu（206-239）：首次 open 抓 getScreenCapture()（capture 9；此帧 select 已 hide、msg 已 msgoff → 舞台）→ RawImage 120×68 → boxBlur/gamma/level → 层 21 淡入；openCommandPanel(pm_systemmenu.psb,"SystemMenu",on,focus=arg)。菜单关闭 cbSysmenuClose（14487-14495）销毁 sysmenuBg → 下次开菜单重抓。
- 各路径选项状态（普通选项点）：
  - 关菜单（取消/≡ close/ESC）→ _checkCommand 尾部 cancelMsgMode → select.show() → **选项恢复显示**（不重新截图/不重算；curSelIdx 不变；面板循环继续等选择）。BACK 在 PC 无（Android 特有）；PC 等价 = ≡(key12) 或历史键。
  - SAVE（菜单→SAVE→pm_saveload 存）→ 期间 select 隐藏、msg 隐藏；手动档 capture=9 → **纯场景**；SAVE 关闭 → cmdSysMenu 循环重开菜单（focus=arg）直至 close → cancelMsgMode → 选项恢复。
  - LOAD（菜单→LOAD→选槽）→ cmdLoad（7354-7362）：openLoad 返回 scene → exitGame("restart", scene) → 玩家退出/重建 → 选项消失；新玩家读档 → 若落在选项点则显示选项（且 startPoint=curPoint → 不自动存）。
  - TITLE（菜单→TITLE）→ 14547-14548 cmdToTitle（7188-7199）：confirm YESNO_TITLE → exitGame("totitle") → 选项随玩家消失。
  - QUICKLOAD（菜单→QUICKLOAD）→ openQuickLoad（6862-6872）→ 选槽 load → exitGame；若 cancel 返回 null → cancelMsgMode → 选项恢复。
  - QUICKSAVE/CONFIG/HELP/BACKLOG（菜单内）→ 返回菜单/游戏 → 最终 cancelMsgMode → 选项恢复（BACKLOG 若跳转→goToHistory，见 §4；否则恢复）。
  - 退出/结束 → exitGame。
- 不可开菜单的 choice：type=schedule（override 455-468）、okigae（423-439）、skinship（440-454）→ canCommand=false（selectCommands 不生效）；且 okigae/skinship first=false（无自动存）。
- Android 对齐建议（writer）：choicesOpen 时（仅 pm_envselect）允许 ≡/BACK：**先隐藏选项面板（不 close/不取消），打开菜单；菜单关闭恢复选项**；LOAD/TITLE/新游戏/回标题/退出时 closeChoices + 恢复 msgwin（解 R39 M1）；schedule 面板不可开菜单。最小改动：把"隐藏选项"做成 renderer 的 hide/show（或临时 flag 隐藏 drawChoices，不动 waitingChoice/choiceRows）；pick 逻辑不变。

## 3) 缩略图各路径（capture 内容/排除层）
| 路径 | capture priority | 内容 | 排除 |
|---|---|---|---|
| 手动 SAVE | 9（菜单已开：msg 已 msgoff、select hide、菜单 22/26>9、弹窗 29>9） | **纯舞台**（env base 5；bg/立绘/CG） | msg(1000000)、菜单、弹窗、infobase(19)、标题、选项（已 hide） |
| 系统菜单 QUICKSAVE | 9（ConfirmDialog 29 排除） | 纯舞台 | 同上 |
| 场景自动（bit2） | 9 | 纯舞台（msg 即使带上一句也不入；无选项） | msg、infobase(19)、菜单/弹窗 |
| 事件自动（bit4） | 9 | 纯舞台（doText 入口，上一句 msg 不入） | 同上 |
| 选项首显（pm_envselect） | 9（selectCanHide=true → isSelectCapture=false） | 舞台+选项条（pm_envselect）— 样本 10_00/10_01/10_05/11_00/17_00 | msg（tag_msgoff 5859-5861 已隐藏 + 1000000）、菜单/面板/弹窗 |
| 选项首显（schedule） | 20（canHide=false → isSelectCapture=true） | 舞台+日程日历面板 — 样本 13_04/14_00/14_01… | msg（msgoff+1000000）、菜单/面板/弹窗 |
| 选项首显（okigae/skinship） | — | 不触发（first=false） | — |
| 加载/QUICKLOAD/标题 | 无 capture | — | — |
- 说明：capture=20 是"<20"→ 含 infobase(19)（AUTO/SKIP 角标，若当时可见）；capture=9 不含 infobase。selectPanel 脚本默认 priority 99999999 却实测进图（脚本数值与渲染排序细节不自洽，样本为准）。
- 样本：13_04/14_00 = sel_sche_*（type=schedule）→ 日历 + 立绘；10_00 = pm3-03*dummyselect1 两选项条；17_00 = pm2-20*dummyselect1 两选项条。
- 场景自动触发时屏幕：text 行（无选项）；消息窗状态=上一句（若跨场景进入则可能是上一场景最后一句的窗口；同脚本 *start 从标题/NEW GAME 进则无）→ 但一律被 1000000 排除。
- R2（Android 手动/QUICKSAVE 用 lastCrispThumb 旧菜单快照）：PC 手动/QUICKSAVE 是**当场** getScreenCapture（capture 9），非菜单快照 → 旧场景缩略图是 Android 偏差；对齐=存档瞬间抓当前舞台（FBO 纯场景/当场捕获）。
- 附：菜单糊底（openSysMenu 212-232）是每次开菜单重抓当前舞台（cbSysmenuClose 14487-14495 销毁）→ 与存档缩略图无关；backlog 复用同一张。

## 4) history（首行 flag / 未知回写 / 空 hist / 回跳）
- setHistoryFlag = historyFlags = clone this.flags（4054-4057）；调用点：loadNextScene 末尾 5801（在 restore(line0,cont=true) 5796 与 doPreEvals 5800 之后）；main 5630（读档后 preEvals 之后）；goToHistory 4434（回跳之后）；outline 相关 5695/5710 之后无。
- 首行生效顺序（PC）：loadNextScene → addHistory(旧场景) → loadScene(next)（_loadScene 设 curSceneId/curSceneSelect/curSelectIdx=-1/curEvent 等 3648-3660）→ onLoadScene → cur=0;curPoint=0;curLine=0;getLine(0) → **restore(obj[1], cont=true)**（restore 3696-3700：仅 env.syncObject(obj)；不 msgoff/不清 msg/不 afterimage/quake）→ **doPreEvals()**（scenario.preevals 逐条 doEval，5732-5740）→ **setHistoryFlag()** → 之后 sceneMain 才逐行执行（array 行 restore 是 cont=false 的 onRestore，仅在 goToPoint/goToText；sceneMain 的 array 行只设 curPoint/curLine 或 doTag）。
  - 行 state 的 data 里**没有 flag 命令**：扫描 PC scenario 行 data 类型 = character/bgm/stage/se/loopse/event/layer（无 flag/eval）→ 首行 flags 唯一来源 = **场景级 preevals**（PC scenario JSON 里 scenes[i].preevals，如 pm01_01 scenes[3] "f.michiru= f.michiru + 1"、scenes[4] postevals setFileReaded、scenes[5] postevals setScnEnd(1)）。
  - postevals 在 doNextScene 开头（5745-5750）执行（=离开场景时、addHistory 之前），但 addHistory 用快照 historyFlags → **不改变离开场景 entry 的 flags**；其效果进入下一场景的快照（下一场景 pre + load 后 setHistoryFlag）。
  - f 的语义（5319-5329）：f.sys_xxx → setSystemFlag；f.xxx → setFlag（this.flags 动态表）；exec/eval 解析见 1426-1460。
  - Android 对齐现状：loadScene 先跑 post（3314-3315，afterScene）、pre（3184-3185），**pre 后**创建 HistEntry 快照（3187-3189）✓ 等价；读档 adopt 后 curHistEntry=null → 下个 loadScene 用当前 Flow 建 ✓（PC 5630 同）。**注意**：Android 的 entry 快照只存 game/str/liveCostumeBits → 写 flags 时用 flagsOf(store,...) 重建；PC entry.flags = 全量 flags 克隆（含未知键/字符串）→ 见下。
- 未知 scene：setSaveData 5496-5511：getSceneInfo(h.scene)==null → 跳过、不追加、不增 historyLines → 下次 getSaveData 只写 this.histories → 未知 entry 被丢弃、historyCount 缩水。Android 应：adopt 时同样跳过未知 sceneKey（indexOf<0 即跳，现有 GameSave 79-80 写时跳但 adopt 会先 addAll 全部？→ adopt 应过滤）。
- 未知 flags：restoreFlag（5393-5408）先 clear 再把 saveFlags **全部键**拷入；getSaveData flags = clone this.flags（5457）；history entry 的 flags = restoreFlag(f, h.flags)（5494-5495）→ 未知 flag 名**全保留**并回写。Android 现状：gamedata.flags = flagsOf(store) 整体替换（GameSave 94）→ 未知 flag 键会被丢；建议：以 base 的 flags map 为底、只覆盖已知键（或把未知键并回），history entry 同理（低优先，记录）。
- 空 hist：getSaveData 5436-5459 总是写 history=hdata（可能 []）与 historyCount=hdata.len()（0）→ **不保留旧记录**。Android GameSave 76-92 在 hist 为空时保留 base 旧 history/historyCount → 与 PC 相反；应对齐：始终用 sceneHist 重建（空→[]/0）。
- 回想回跳（**仅调试菜单可达；正常 UI 不可达——已更正**）：cmdHistory（7364-7376）里 pos=openHistory()→面板返回 ""（pm_backlog.json 退出按钮 result:""）→ typeof pos=="integer" 恒 false → interruptHistoryJump 不调用；historyJump（system 216-232，含 confirm YESNO_JUMP）无调用者。仅 cmdPrev（7276-7290，openDebugMenu 7409-7437 调试菜单）→ interruptPrevJump 或 interruptHistoryJump(pos) 抛出 HistoryJumpException → 主循环 5680 → goToHistory（4379-4435）：getHistoryInfo(pos, true)（clear=true → resizeHistory 4294-4317 截断该条之后）→ 加载目标场景/goToPoint/goToText → setHistoryFlag(4434)。回跳后不 addHistory；之后离开照常 append → 不膨胀。historyLines 由 resizeHistory 重算（4046-4052：historyLines=start）。
- 「回上一个选项/previous jump」：cmdPrev（7276-7290）→ canPrevJump（3173-3188）→ interruptPrevJump（6551-6589）：取最后一个 h[5]（含选项的史条目）→ interruptHistoryJump(h[2]-histories[0][2])；否则 canPrevToStart → exitGame("restart", sceneStart)。**cmdPrev 唯一调用者 = openDebugMenu（7409-7437，调试菜单项「前の選択肢」）**；playCommands/hideCommands/selectCommands/sysmenuMotList 都没有 → PC 正常游玩无此 UI → Android 不做=对齐（记录为"仅调试菜单"）。
- 回想面板入口（正常 UI，仅打开面板，不是回跳）：historyKey（override 91-94/102-105/113-116：play/hide/select 三套命令）+ sysmenu BACKLOG（14519-14521）→ openHistory（241-244）→ pm_backlog；面板内点行=语音、B/退出=关闭，无回跳。
- Android 现状：pushSceneHistory（3262-3267）无条件 append+cap50；loadScene 3160-3165/3172-3175；adopt 3277-3299；回跳截断=**不适用**（PC 正常 UI 无回跳；若 Android 回想点行有跳转，那是额外功能，建议跟随 PC 不做/标 extra；若保留则按 PC goToHistory 口径截断 sceneHist）。

## 5) 回想 BACKLOG（12 行窗口 / 总行 / 按需重建 / 行高 / 当前场景 / 性能）
- 常量（override 475-506）：HISTORY_BUF_MAX=12（12 个行对象 text01..text12 循环复用）；HISTORY_LINE_NUM=12；BUF_HEIGHT=380；BUF_TOP_MAX=510；BUF_BTM_MIN=-130；MSG_HEIGHT_DEFAULT=65；MSG_FONT_SIZE=20；MSG_LINE_HEIGHT=30；CURSOR_ADDHEIGHT=35；LOG 区域 offset(-430,-198) w=874 h=420；TEXT 色；EASING 表。
- 总行：envplayer getStoreHistoryLines（4175-4185）= historyLines - histories[0][2]；getHistoryLines（4187-4190）= 上面 + curTextId → **已入史场景的全部 textCount 之和 + 当前场景已读文本数（curTextId）**。当前位置按行号 pos 0..getHistoryLines()-1。
- 定位：getHistoryInfo(pos, clear)（4219-4323）：pos += histories[0][2]；hcache 快查；findHistoryInfo 二分（4192-4217，用 h[2]=start、h[4]=textCount）→ 命中场景条目：
  - 非 select 场景（h[5] false）：idx = pos - start + 1 → getTextData(scene, idx, true) → 返回文字；
  - select 场景（h[5] true）：**一行**：h[6]（selidx）≥0 → 取 selects[selidx] 文本；否则由下一场景 id（histories[i+1] 或 curSceneId）反查哪个选项 target 等于它 → 取该选项文本；再否则「選択中」；文本前缀 SELECT_HISTORY_PREFIX（"選択肢:"）→ 即回想里选项场景显示「選択肢: <所选选项>」/「選択肢: 選択中」，**不显示选项场景的台词**（h[4] textCount 是它在行数里的占位，≥1）。
  - getHistoryData(pos)（4325-4372）：pos>=store lines → 当前场景 getTextInfo(pos-lines+1)（当前场景按 text id）；否则 getHistoryInfo → getTextData/info.idx。
- 按需/性能：initArray（1140-1166）只建 historyLines 个轻量 {height:65,fixed:false,lines:1} + 12 个缓冲槽；**不预取文本**；可见行由 addMsgBuf(num)（1168-1275）逐行 getHistoryData(num) → 设文本 → 量 render.getRenderLines() → 行数 → height=30*lines+35（fixed=true 缓存）；只有 12 槽在屏/复用 → 总开销 O(可见行)，每行只量一次。滚动/惯性/滑条（getScroll、setSliderPos、setHistoryPosition、setSliderJump）。
- 行高/折行：**不截断**；按 LOG_WIDTH=874、字号 20、行高 30 自动折行；高度按实际行数（多行越高）。当前场景行：getHistoryLines 含 curTextId（读到第几句就有几行），无 select 行直到它离开场景入史。
- Android 现状：SR backlog = 可滚动变高行（BlRow：7315-7731，含 h/lines/scroll/voice/sel）；数据源 = MainActivity history: List<Triple<s,t,v>>（当前场景行在显示时 add 5636；adopt 只重建最后 8 场景 3299-3309；**无 select 伪行**；无「当前场景按 text id 取」的独立来源——已显示行直接入 history，等价）。⇒ 差距：①adopt 仅 8 场景（应 50）；②无「選択肢: …」行；③读档后回想的"当前场景"行只到读档句（PC 同：getHistoryLines=已存+curTextId ✓ 但 PC 的已存场景含全部 50；Android 存了 50 条 sceneHist 却只重建 8）。
- 全 50 场景重建合理方案（建议）：
  1) 打开回想的瞬间，**按 sceneHist 顺序**建 index：每场景 {sceneKey, textCount, hasSel, selIdx, selTarget?}。textCount 来源：烘焙脚本 lines 中 text 行数（或 PC rdscene.text 值；建议用烘焙脚本直接数，与 PC scenario_info.textCount 对齐：注意 select 场景在 PC 计 ≥1，而烘焙 sel 场景 lines=[] → 需给 select 场景 textCount=1）；hasSel = 烘焙脚本 sel 非空；selIdx = entry.selIdx；selTarget = 烘焙 sel[selIdx].s|g（或由"下一场景 key"匹配）。
  2) 总行 = Σ textCount + curTextId；行号 pos → 场景（前缀和/二分）→ 局部 idx；**按需**：BlRow 只存 {kind: text|select|current, sceneKey, idx/pos, name, text, voice}；文本/换行测量推迟到该行进入可视窗（SR 已有 BlRow.lines/h 计算；可保留"开面板时全量建字符串但不量行高"，或懒加载 + 滚动时补）。若求稳：开面板时建全部行（50 场景最多约 3–5k 行，字符串切片/查表 < 50ms；行高测量按现有 SR 若是逐行 measure 可能 100ms+，建议只测可见）。
  3) 存场景行文本：取烘焙 lines[tx] 的 t/s/v（完整文本，不截断；PC 也是全文）。当前场景行：tx = 0..curTx（已读），与现有运行期 add 一致；读档后 curTx=lastLoadedTx → 只到读档句（PC 同）。
  4) select 行：文案「選択肢: <sel 文本>」；无 selIdx（-1）时按下一场景 key 匹配选项；匹配不到「選択肢: 選択中」。
  5) voice/name：行 name=s、text=t、voice=v；select 行 name 空、voice 空。
  6) 清掉 takeLast(8) 与"读档只重建 8 场景"的限制；回跳截断时同步截 sceneHist（§4）。
  7) 性能上限：若担心 50 场景全量，可先取最近 N 场景 + 滚动到顶再加载更早，但 PC 行号/滑条是全量 → 建议全量 index+懒行。

## 6) lastSave 焦点 motFcs / SAVE/LOAD 各入口
- SAVE/LOAD（手动，type=0）：fileStart（override 7581-7630；system 822-862）：page=null → last=getLastSave()（=lastSave-1，0 基槽号 0..59；无/0 → null）→ pageNo=last/6（clamp pageMax=9）；lastPageNo=pageNo。
- 焦点：getMotionFocus（override 7632-7640）→ last=getLastSave() 非 null 时 motFcs = last % 6；pm_saveload onPreInit（pm_saveload.json）：setWordBreak(); getMotionFocus(); _panel.initMotionFocus(motFcs) → initMotionFocus（motionpanel 4063-4094）把焦点设到第 motFcs 个按钮（面板自身 focus 视觉=高亮/光标）。无 lastSave → motFcs 保持 0（焦点槽 0）。
- QUICKLOAD（type=1）：fileStart（override 7870-7939）：point=autopoint-1（<0 → 探 doAutoLoad(59)，可读 point=59 否则 0）；pageNo=point/6；motFcs=point%6；其 getMotionFocus 为空（7941-7943）→ 焦点 = (autopoint-1)%6。
- 入口：标题 CONTINUE 子层：LOAD → title_load（6608-6619）→ openLoad（pm_saveload LOAD）；QUICK LOAD → title_quickload（6621-6633）→ openQuickLoad（QUICKLOAD）；系统菜单：SAVE → openSave（386-389，pm_saveload SAVE）；LOAD → cmdLoad（7354-7362）→ openLoad；QUICKSAVE → cmdAutoSave（confirm→execAutoSave，不进面板）；QUICKLOAD → openQuickLoad（6862-6872）；BACKLOG → openHistory（241-244）；CONFIG → openConfig（6845-6848）；TITLE → cmdToTitle（7188-7199）；HELP → openHelp。所有面板 onStart → fileStart(savemap[chara], typemap[chara])（pm_saveload.json motioninfo）。
- 「NEW」标记：fileGetNew（system 606-614）：getLastSave()==index（按当前页 index 比较）→ 脚本内未找到调用者（可能仅面板数据/旧逻辑）；不强制。
- Android 对齐：SAVE/LOAD 打开页已 = (last-1)/6 ✓；**焦点槽 (lastSave-1)%6 未做**（R39 记录）→ 开面板时设初始 focus；QUICKLOAD 焦点 = (autopoint-1)%6 未做；QUICKLOAD 初始页 = (autopoint-1)/6 已与 PC 一致 ✓（见 §0-7）。

## 7) medal / unlocks.json / resume / cleanTitle / settings / 新装 / Gallery
- medal（见 §0-8）：PC 本地无存；平台奖杯（MedalSystem/Steam/PSN）→ Android 内存/派生可接受；SP 删除风险低。
- unlocks.json：PC **无**；Android 旧兼容（2986-3033；包内无文件即 no-op；fresh=1 跳过）。PC 新装=无 0000 → rdfile/rdscene/sysflag 全 0；Android 新装（无 0000、无 SP、无 unlocks）→ 全空 ✓。
- resume（SP scene/li/bgm/flags + cleanTitle）：PC **无续玩**（冷启动只认存档；CONTINUE=LOAD/QUICK LOAD；无"从上次行恢复"、无蓝屏续玩弹窗）。Android 的 resumePromptPending 只在 debug 构建弹（2051/2849）；onPause 写 writeResume/saveFlags（10114-10150）→ 正式包也写 SP 但没人读（除 debug）→ 删写点安全；删后 onPause 只剩 PC 没有的 autoSavePc(advance=false)（也建议删）。
- settings SP（settings 名：msPerChar/autoWaitMs/volBgm/volSe/volVoice）：**只写不读**（写 5969/5976/6005/6012/6990；读仅 showSettings 调试对话框 6964/7086）→ 删安全。
- plamemo_config SP（cfg.* + mig441）：**启动读回生效**（2104-2134：cfgSource→configApplySaved→applyConfigValue；mig441 迁移）→ **不能直接删**，否则设置回读丢失（启动回默认）。PC 对应：config 存在 0000/savedata_00.bin 的 config 段（textSpeed/autoSpeed/bgmVolume/seVolume/voiceVolume/sysseVolume/movieVolume/voiceETC… 162B）；改 CONFIG → sysSave 写 0000。Android 需先补"启动从 save/0000 config 应用 + 保存时写 0000"再删 SP 镜像；过渡期保留 SP 并提供从 0000 回填。→ **G 清单里唯一高风险项**。
- readchoice SP：EX676 已写 rdscene.select（pickChoice 3538-3545）+ showChoices 按 select 位补 choiceReadSet（3516-3517）；SP 仅兼容（3539 写；7216-7217 读）→ 删安全（新档已由 0000 的 rdscene.select 覆盖；旧设备一次性迁移可选：读 SP readchoice → 按 s|g 找 sceneKey/selidx → 置 rdscene.select 后写 0000 一次）。
- flags SP（save: flags JSON = game/str/readed/medals/routeEnd）：只被 resumeFromSp 的 applyFlags（2874-2875）与 readResume 读 → 随 resume 删除；否则 write 频繁（每行 saveFlags + onPause）→ 删。
- slot*_scene/bgm/flags SP：仅 readResume 旧档兜底（6766-6769）→ 删。
- cleanTitle SP：只控制 debug 续玩弹窗 → 删。
- Gallery 解锁（PC）：sysflag0 位（album/movie/diary via setArraySystemFlag 3277/3576/3588/5178/5263/5410/5950；diary_00/movie_00/costume_00/scn_end_*/sc* 等）+ rdfile（setFileReaded：BGM/CG/影片资源已读）+ rdscene（场景已读文本数；MEMORY/CG 回想 isSceneReaded 950 判据）；musicAllSeen/allSeen（roottable，来自 rdfile/全局）。新装全锁。Android 已按 rdfile/rdscene/sysflag 判（unlocks 注释 2981-2983 与其一致）✓；无独立 gallery 文件。

## 8) G：SP 删除清单与风险 / 替代；D④、E 方案建议

### 8.1 SP 清单（Android 当前 getSharedPreferences）
| SP 文件 | key | 写点 | 读点/用途 | 删？ | 风险/替代 |
|---|---|---|---|---|---|
| save | scene, li, bgm, flags, cleanTitle | 5544-5546, 5712-5713, 6189, 6668-6682, 6783, 9763-9764, 10114-10150, 2664, 5545 | resumePromptPending（2051，debug only）/readResume（6668）/resumeFromSp（2869-2885）/applyFlags（6197-6215） | **删**（含写点：writeResume/saveFlags/cleanTitle 置位；onPause 的 saveFlags/writeResume 也删） | 无正式功能（弹窗 debug-only）；删后仅剩 onPause 的 autoSavePc（也建议删，见 D①） |
| save | readchoice（StringSet） | 3539（pickChoice） | 7216-7217（lazy init choiceReadSet）；3501 choiceReadKeys；3516-3517 从 rdscene.select 补 | **删**（可选迁移一次） | 旧设备已读选项色丢失（旧档无 rdscene.select 位）；新档由 0000 rdscene.select 覆盖；迁移：SP→sceneReaded.select 写 0000 |
| save | slot{i}_scene/bgm/flags | 旧版 | 6766-6769（readResume 旧档兜底） | **删** | 随 resume 删；无影响 |
| save | medals（在 flags JSON 里，无独立 key；Flow.medals 只在 saveFlags/applyFlags 序列化） | 6183/6210 | 仅 resume | **删**（内存即可） | 奖杯不持久化：PC 本机同样不存（平台奖杯）；可选从 sysflag/readed 派生（Flow.kt md18/md22/md23/md28/md30 已有） |
| settings | msPerChar, autoWaitMs, volBgm, volSe, volVoice | 5969/5976/6005/6012/6990 | 仅 showSettings 调试框（6964/7086） | **删** | 只写不读（启动不读）→ 无功能损失；msPerChar/autoWaitMs 真正来源 = config（plamemo_config/0000 config） |
| plamemo_config | cfg.*（textSpeed/autoSpeed/音量/voiceETC…）+ mig441 | cfgSink（2108-2111）；mig 2125-2130 | cfgSource（2105-2107）→ configApplySaved（2113）→ applyConfigValue；**启动生效** | **暂不能删**（除非先补替代） | **唯一高风险**：删后重启设置回默认；替代=启动读 save/0000 的 config 段并 applyConfigValue、CONFIG 改动写 0000（PC 口径）；补好后删 SP，旧设备一次性从 SP 回填 0000 |
| （无文件） | flags JSON 里的 medals/readed/routeEnd 等 | 6183-6190 | 仅 resume | 随 resume 删 | 全局状态权威 = save/0000（applySystemMerged 2447-2451 / 6583）✓ |

- 其它"额外"非 SP：onPause/onStop autoSavePc（10114-10150 附近）→ PC 无，删/保留见 D①；unlocks.json 导入路径（2986-3033）保留为兼容（无文件即 no-op；不删代码也行，删更干净）；--ei 调试口不动。
- 结论：**G 清单可直接删**：resume 全套（scene/li/bgm/flags/cleanTitle/slot*）、readchoice、medals 持久化、settings；**不能直接删**：plamemo_config（先补 0000 config 启动读取）；unlocks.json 兼容代码可留。

### 8.2 D（差异对齐）建议——按 PC 口径逐项
优先级从高到低（"全部对齐 PC"下建议都做；标注可选/记录）：
1. **自动存额外**：默认只选项首显（mode=1）；scene bit2 / event bit4 按 config.autoSaveMode 位实现并默认关闭；删 onPause/onStop autoSavePc 与场景尾 autoSavePc（PC 无）；系统菜单 QUICKSAVE=cmdAutoSave（已对）；schedule select 自动存（已对，capture 20）。
2. **选项点菜单**：普通选项 ≡/BACK 可开菜单（先 hide 选项、关菜单 restore；SAVE 纯场景；LOAD/TITLE/退出 close+恢复 msgwin）→ 同时解 R39 M1；schedule 不可开。**【可选/中优先，用户对齐意愿强则做】**
3. **空 hist 写空**（GameSave 76-92 改为始终按 sceneHist 重建）；adopt 过滤未知 scene。
4. **未知 flags 保留**（gamedata.flags 在 base 上合并覆盖；history entry flags 同理）——PC restoreFlag 全量；低风险。
5. **QUICKLOAD**：初始页/焦点按 §0-7、§6（页=(autopoint-1)/6 已对；补焦点=(autopoint-1)%6）；SAVE/LOAD 焦点=(lastSave-1)%6。
6. **回跳截断**：PC 正常 UI 无回跳（仅调试菜单）→ 不适用；Android 若现有回想点行跳转=额外功能，建议跟随 PC 不做（或标 extra；保留则按 getHistoryInfo clear=true 截断 sceneHist）。
7. **回想 50 场景 + select 伪行**（§5 方案）——功能缺口（读 PC 50 条档现只重建 8 场景）。
8. **readchoice → rdscene.select**（已做，删 SP）。
9. **手动/QUICKSAVE 缩略图当场抓**（R2：lastCrispThumb 旧菜单快照 → PC 是当场 capture 9）——对齐观感。
10. **结算字段**：playTime 拆分（已做）；lastSave 1 基（已做）；rdscene.select（已做）；cur/arg/timeOrigin（保持）；text/title 截断（保持）；history entry 中 curSceneSelect 不序列化（PC 仅内存态）。
11. **可记录不阻塞**：onPause 若保留、readchoice 旧设备、奖杯内存、菜单糊底旧图（PC 每开重抓）、QUICKLOAD 页口径 PC 自身怪癖、selectPanel 进 capture 的脚本不自洽。

### 8.3 E（舍弃 Android 额外状态）推荐方案
- **E-1（推荐，最小风险）**：①删 resume 全套 SP（写+读）与 onPause/onStop 存档；②删 readchoice SP（可选一次性迁移）；③删 medals 持久化（内存/派生）；④删 settings SP；⑤**plamemo_config 先保留**，另立小任务补"启动从 0000 config 应用 + CONFIG 写 0000"，验证后删。
- **E-2（激进，一次到位）**：E-1 ⑤也删，同时补 0000 config 读/写：启动顺序 = 读 0000 → applySystemMerged + applyConfig（config→renderer），无 0000 → config 默认（=PC 新装）；CONFIG 面板确认 → 写 0000（sysSave）。风险：改动启动/配置链，需重新验收 config 回读（EX303/EX441 旧坑：重启后回默认）；旧设备设置丢失一次。
- **E-3（保守）**：只删 resume+cleanTitle+slot*+settings+medals；保留 readchoice、plamemo_config（多两处额外状态，与"全部舍弃"目标不符）。
- 我的建议：**E-1**（本轮先删安全项 + 修 M1/差异 1-4/6-9；plamemo_config 单独小步替换，避免把配置回读链路一起改炸）。

### 8.4 验证清单（给 writer/reviewer）
- 自动存：新游戏到首个选项 → 1 格、point=1、text 空、缩略图=场景+选项（无 msg/菜单）；读 PC 10_00 档进选项 → 不新增槽/autopoint 不变；读档推进后遇到选项 → 存；scene/event 默认不触发（可临时改 config 验证）；QUICKSAVE → 纯场景；onPause 不再写自动槽（默认）。
- 选项菜单：选项点 ≡ → 选项隐藏+菜单；关菜单 → 选项恢复；选项点 SAVE → 档缩略图纯场景；选项点 TITLE/LOAD → 回标题/读档后消息窗正常（M1）；选项点 BACKLOG/历史 → 非跳转返回选项恢复；回到选项后选一个 → 正常。
- history：空 hist 档 → 存后 historyCount=0/[]；未知 scene 跳过；未知 flags 保留（可手工造）；50 场景回想行 + 選択肢 行；当前场景只到读档句；回想点行=只播语音/不跳转（PC）。
- 手动：SAVE/LOAD 打开页/焦点（lastSave=7 → 页1/焦点0）；QUICKLOAD 页/焦点（autopoint=15 → 页2/焦点2；或新档 autopoint=0 → 探 59）；60 槽存取。
- 舍弃状态：冷启动无 SP → 与 PC 新装一致（全空、只能 NEW GAME、Gallery 全锁）；有 0000 → 全局状态/解锁正常；settings 回读（若 E-2）；旧设备迁移（可选）。

