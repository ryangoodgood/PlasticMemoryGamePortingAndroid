# R39 PC 侧只读研究（EX676）：选项点存档/缩略图、history、手动 60、语义差异清单

- 作者：pc-fx-analyst（只读；不改 App 代码）；时间 2026-12-30 10:08–10:45；基线：main @ c208ba9（EX675 收尾）；App 对照 = 当前工作树 EX676 WIP（MainActivity +118 / StageRenderer +59，10:10 读；行号会漂移）。
- PC 源：`work/script_src/`：envplayer.nut（1112-7600 = EnvPlayer/ScenePlayer）、override.nut（MyPlayer 71+）、savesystem.nut、system.nut、envsystem.nut、selectdialog.nut、pm_saveload.json（motioninfo）。
- 样本：`game/Plastic Memories/save`（PC 原档：0000/savedata_00.bin 系统档；0001/savedata_00.bin 手动页 0；0001/savedata_10..19.bin 自动页）；缩略图导出 `work/_savetmp/png/0001_savedata_XX_YY.png`；结构用 `node transplant/Android/tools/pcsave.js <save> --schema transplant/Android/assets/config/backup.psb.m.json --json --no-scenario`（本次输出 `work/_savetmp/_ex676_pc.json`，PS 重定向为 UTF-16，已转存 `_ex676_pc.clean.json`）。
- 本次核到的事实与 **Lead 前提的 3 处更正** 见 §0。

## 0. 结论速览（含对 Lead 前提的更正）

1. **捕获层不是 priority 11**：`getCapturePriority() = isSelectCapture() ? 20 : 9`（envplayer.nut:1174-1182）。11 是 `getMsgPriority()` 在 `innerMsgwin==false` 时的值（2610-2613）；本作玩家是 `ScenePlayer(app, true, false)`（override.nut:154）→ **消息窗 priority = 1000000**。所以"9/20 的捕获层排除消息窗"成立，但数值是 9/20（不是 11），消息窗是 1000000（不是 11）。`_bl_bg_report.md` B.2 已记同样结论。实测：手动/自动缩略图都**不含消息窗**（§A.2/§A.4 样本）。
2. **手动存档不是 snap 重渲染**：本作手动存/读/QUICKSAVE 全部走 `getSaveScreenCapture()`（override.nut:7651、system.nut:656）→ `::EnvPlayerBase.getScreenCapture(screen, priority)`（envsystem.nut:294-305）→ 捕获层（priority 9；选项不可隐藏时 20）。`capture.snap()` 重渲染只有三处：跨存档导入（savesystem.nut:1691/1728/1739 用 `getSnapPlayer()`）与"旧档无 thumbnail 时兜底补图"（system.nut:693-721）。**结果相同**（手动档=纯场景），但机制是"capture 9 只包含 <9 的环境层"。
3. **选项点手动存档 PC 可达**：普通选项（pm_envselect）在选项面板激活时，命令集是 `selectCommands`（override.nut:107-117）：**key 12 → cmdSysMenu、historyKey → cmdHistory**；`selectCanCommand = !("canCommand" in seltype) || seltype.canCommand`（5856）默认 true → `checkSelectCommand`（7092-7094）放行。打开系统菜单时 `_checkCommand` → `enterMsgMode(hideSelect=true)`（7041-7048）→ `canHideSelect()` 为真（pm_envselect 的 seltype 无 canHide → `selectCanHide=true`，5855 默认）→ `selectPanel.hide()`（3057-3060，阻塞播 hide）；关菜单时 `cancelMsgMode` → `selectPanel.show()` 恢复（3068-3071）。⇒ **选项点能开 ≡/菜单/历史并手动存/读；此时选项面板已被隐藏，手动档缩略图 = 纯场景**（capture 9）。日程/换装/肌肤接触选择（type=schedule/okigae/skinship）在 override.choiceSelect 里显式 `canHide=false, canCommand=false`（override.nut:423-468）→ 那三个面板**不能**开菜单/历史。
   → 所以"选项条只进自动档"结论不变；但 Android 现在 `choicesOpen()` 时隐藏 ≡ 与 PC **不一致**（PC 普通选项点 ≡ 可用，只是会先隐藏选项面板）。可标"记录/后续"，不影响缩略图合同。
4. **autoSaveMode 默认 = 1（仅"选项首显"）**：PC 随档 config（0000/savedata_00.bin）：`autoSaveMode=1, autoSaveSelect=0, autoSaveScene=0, autoSaveEvent=0`（pc_save_format.md §8.1）。`INVOLVE_AUTOSAVE_MODE=true`（2557）→ 只按 `getConfig("autoSaveMode",-1)` 走 switch：case 1 → `autoSaveMode=1`（3275-3293）；三个布尔位只在 autoSaveMode 缺省(-1/未设)时才用（3298-3311）。设置界面也只切 0/1（override.nut:2602-2620）。**本作实际：只有 select 位（bit0）**。PC 全 60 个自动槽样本全部停在 `*dummyselect1`（pm*_* 与 sel_sche_*.ks）→ 与"仅选项自动存"一致（§A.5）。⇒ Android 在场景尾（5452）无条件 `autoSavePc()` 会写入 PC 不会写的自动槽（改变 autopoint/QUICKLOAD 页内容）；建议默认只在"选项首显"存（或在档里写 autoSaveMode=1 并遵守）。
5. **history**：PC 只在 `loadNextScene` 开头 **无条件 append**（5760-5763；storeHistory 恒 true：3431/3657）；`historyRemoveList` 仅初始化为 `[]`、只被 initHistory 读（3933/3944）→ `historyRemoveMap` 恒空 → 删除逻辑死；`DONT_REMOVE_SELECT=false` 常量（2554）→ 该分支永不进。同场景回环/重复进入 → 每次离开都追加一条（无去重）。上限 = `history` 数组长 = **50**（getHistoryMax 638-641 = getDataBase().history.len()），超了 `erase(0)` 再重排 historyLines（4139-4171）。读档 `setSaveData` 恢复 history 到 `histories`（5489-5513），**当前场景不在史**；读档→立即存→再读→再存：historyCount 不变（不 +1）；读档后离开当前场景→存：+1（该场景入史）。回想跳转 `goToHistory` 会 `getHistoryInfo(pos,true)` → `resizeHistory` 截断目标之后（4294-4317/4408）再跳，之后照常追加 → 不会因回跳无限堆。
6. **手动 60**：10 页×6 = 60（savedata_00..09.bin；样本只有 00 页有档）。SAVE/LOAD 打开页 = `(lastSave-1)/6`（`fileStart` 7601-7627 / 835-862；`getLastSave()=lastSave-1` 1123-1131；`setLastSave(no)=no+1` 3155-3161、1348）；焦点槽 = `(lastSave-1)%6`（`getMotionFocus` 7632-7640，`onPreInit` 里 `initMotionFocus(motFcs)`）。无 lastSave → 页 0。**样本 lastSave=7 → getLastSave=6 → 页 1/焦点 0**（对应 savedata_01.bin；样本目录 0001 下只剩 00 与 10..19，01 缺 → 打开会是空白页；记录说明，非解析错）。QUICKLOAD 面板（pm_saveload typemap QUICKLOAD=1）= 自动档 type=1：**打开页 0 = 最新 6 个**（`getFilePage(1,page)` → `doAutoLoad(page*6+i,true)`，doAutoLoad no=0 最新：`(autopoint-no-1+60)%60`，1278-1315/3271-3288）；L/R（`filePageDown(true)/filePageUp(true)`，loop=true，pm_saveload.json motioninfo）翻 0..9 页。PC **没有额外"记忆页"**：每次 open 由 `onStart → fileStart(savemap[chara], typemap[chara])` 重算（type 0 用 lastSave；type 1 页 0）。QUICKSAVE（系统菜单）= `cmdAutoSave`（override 391-399）→ `execAutoSave`（旋转自动槽+confirm YESNO_QSAVE），**不是** quickdata；`cmdQuickSave`（quickdata，envplayer 7227-7233）全脚本无调用者（系统菜单 QUICKSAVE 映射在 override 14531-14532 → cmdAutoSave）。⇒ quickdata 在本作实际不可达。
7. **onPause/onStop 自动存：PC 没有**。脚本里无 onPause/挂起写入（`::suspend` 是渲染让帧，不是存档）。Android `onPause/onStop → autoSavePc(advance=false)` 是移动端额外行为（覆盖当前 autopoint 槽但不推进），写入的槽 PC 不会写 → 改动自动档内容/QUICKLOAD 页序（兼容但语义多一条）。建议保留（移动端防丢档）但写进 item4；若要严格 PC 可加开关/只在非选项点写。
8. **选项自动存的截图时机/内容**：`onFirstSelectShow` 在 `EnvSelectDialog.onMotionStop("show")` 且 firstFlag 时触发（967-975）→ `execAutoSave`（5162-5169）→ 条件 `(startPoint==null or curPoint>startPoint) && (autoSaveMode&1)`；此时屏上 = 舞台 + 选项面板（**消息窗已被 `tag_msgoff()` 隐藏**：5859-5861 `if (!("msgoff" in seltype) || seltype.msgoff) tag_msgoff()`；本作 selectInfo 只有 `{}` 或 `{type:schedule/okigae/skinship}` → 恒走 msgoff）；系统菜单/面板不在屏。⇒ 自动缩略图 = **场景+选项/日程 UI，无消息窗/菜单/面板** ✓（与样本 10_00/17_00/13_04 一致）。
9. **startPoint 条件（容易漏）**：`startPoint` 在 load 后 = `curPoint`（5629）、回想跳转后 = `curPoint`（5682）、outline/redraw 跳转（5695/5710）；`doNext` 处理 `nexts` 时清 null（5282）。⇒ **读档/回跳到选项点后，选项首显时 curPoint==startPoint → 不自动存**（避免一读档就吃一个自动槽/覆盖）；正常推进（经 nexts 换场景）后 startPoint=null → 自动存。Android WIP `showChoices` 无条件 autoSavePc → 读档到选项点会立刻再存一格/推进 autopoint，**需加跳过**（见 §E）。
10. **PICK 前 exp 顺序**：PC：选项首显 auto-save（选之前）→ 玩家选 → `set curSelectIdx/setSelectReaded`（5894-5898）→ **`exec(exp)`**（5900-5912）→ 若 next 带 storage/target 直接跳；否则 `doNext(nexts)` → 其 exp（5922-5934）→ `loadNextScene`（先 addHistory 当前场景）→ load。⇒ Android 现在：showChoices 存档 → pickChoiceProceed：closeChoices/curSelIdx/readchoice/exp/跳转 ✓ 顺序对。

## A. 缩略图与捕获（逐条证据）

### A.1 捕获 API 与层
- `envplayer.getScreenCapture()`（1184-1187）：`_capture` 未被任何脚本入口设置（entryCapture 无调用者）→ `::EnvPlayerBase.getScreenCapture(screen, getCapturePriority())`。
- `envsystem.getScreenCapture(screen, priority)`（294-305）：`::Capture(screen, bounds.w, bounds.h)` + `setPriority(priority)` + `visible=true` + `::suspend()`（渲染一帧冻结）+ `visible=false`；返回 Capture。
- **Capture = 冻结它下面（priority 更小）已画好的层**：`_bl_bg_report.md` B.2（3 个用例：转场 capture 2 冻旧 env 1 / 新 env 5；残影 capture 放 `getMsgPriority()-1`；菜单底板 9 / 选项在场 20）。`Capture.storeThumbnail(data,w,h,scale)`（_blur_disasm.md §2）把冻结画面盒平均降采样到 178×100 RGB24（样本已核：整幅舞台，不是裁剪）。
- 层优先级（本作）：env base 5（旧/转场 1，envsystem 347-350）、infobase 19（override 160）、sysmenuBg 21（override 223）、命令面板 22（envplayer 2721）、menupanel 26（application 337）、弹窗 29（confirmdialog 4）、**消息窗 1000000**（innerMsgwin=true，envplayer 2610-2613 + override 154）、selectPanel 默认 99999999（doSelect 5225；seltype 无 priority）——*注*：pm_envselect 选项（capture 9）实测进缩略图，与"select=99999999 且在 capture 之上"在脚本数值上不自洽；本作脚本 selectInfo 无 priority、无 canHide；结论以样本为准：**选项 UI 进自动缩略图**（若将 selectPanel 视作 13 或引擎对 MenuPanel 有另算，不影响合同）。schedule/okigae/skinship（isSelectCapture=true → capture 20）同样实测进图。
- ⇒ 实际包含关系：capture 9 = 舞台（bg/立绘/CG）+ 选项 UI（实测）——不含 msg(1000000)/菜单/面板；capture 20 = 舞台 + 可能的 infobase(19)（skip/auto 角标；样本里无）+ 全屏选择面板。菜单/面板永远 > 9/20（22/26/29）。**手动档**：先开菜单（enterMsgMode 隐 msg + hideSelect 隐选项）→ capture 9 → 舞台 only。

### A.2 样本核对（PC 原档）
- 手动：`0001/savedata_00.bin[0..5]`：只有 [0] pm01_04.txt*start（point 4，text=「早晨的闹钟…」）、[1] pm01_08.txt*start（point 265，text=「然后几天后。」）、[3] pm01_01.txt*dummy1（point 2，text=「艾拉将…」）非空；**三张缩略图均纯场景**（`_savetmp/png/0001_savedata_00_00/01/03.png`；[1][3] 的 text 非空仍无消息窗）→ 与"capture 9 不含 msg(1000000)，且开菜单前 msgoff"一致。
- 自动：`0001/savedata_10..19.bin` 60 槽全部非空且全部 `*dummyselect1`：pm*_*（如 10[0] pm3-03、10[1..4] pm01_01、17[0] pm2-20、11[0..3] pm01_03 dummyselect1..4）与 sel_sche_*.ks（13[4] 起）；缩略图：
  - `10_00` = pm3-03*dummyselect1：两选项条「向服务员说明」「自己捡」；
  - `10_01` = pm01_01*dummyselect1：「满才不是无能的」「难道满其实是很温柔的人？」；
  - `10_05`/11_00 等同上；`17_00` = pm2-20*dummyselect1：「感谢香月」「担心不喝有没有事」；
  - `13_04`/`14_00` = sel_sche_*（type=schedule）→ 日程日历面板 + 立绘；
  - **无一张自动缩略图含消息窗/菜单/面板/标题**。
- 存档 `text` 字段：自动档（选项点）为空串（choices 时 `createSaveTextForSelect` 得到 null 或空 → 不改 saveText；样本全空）；手动档为当前台词（【】前缀规则见 pc_save_format §7）。

### A.3 手动/快速/自动各条路（capture 与目标）

| 触发 | 调用链 | capture | 目标 |
|---|---|---|---|
| 手动存（SAVE 面板点槽） | `myFileExec`（override 7642-7665）/ `fileExec`（system 647-671）→ `gameSave(fileInfo, getSaveData(), getSaveScreenCapture(), false)` → `doSave(index,data,capture)` → `storeSave` | getScreenCapture：priority 9（select 已 hide；msg 已 msgoff；菜单 26>9 排除）→ **舞台** | `0001/savedata_{page:02d}.bin` slot=index%6；index=page*6+slot；同时 `setLastSave(index)`（=index+1） |
| 系统菜单 QUICKSAVE | `cmdAutoSave`（override 391-399，confirm YESNO_QSAVE）→ `execAutoSave` | 9 → 舞台（菜单 22/26 排除；msg 隐） | 自动槽 `autopoint`（0..59 → savedata_10..19，slot=no%6），写后 `autopoint=(no+1)%60`；失败回滚 |
| 选项首显 自动存 | `EnvSelectDialog.onMotionStop("show")`（967-975）→ `onFirstSelectShow`（5162-5169）→ `execAutoSave` | 9（pm_envselect）/20（schedule 等）→ **舞台+选项 UI** | 同上自动槽；条件 `(startPoint==null or curPoint>startPoint) && autoSaveMode&1`（默认 autoSaveMode=1） |
| 场景自动存（bit1） | `sceneMain` 行 obj==1（6031-6040）→ `execAutoSave` | 9 → 舞台 | 自动槽；条件 `firstScene && (startPoint==null or curPoint>startPoint) && autoSaveMode&2`（默认位=0 → 不触发） |
| 事件自动存（bit2） | `doText` flag&8 且 !curEvent（4843-4855）→ `execAutoSave` | 9 → 舞台（msg 1000000 排除；且 execAutoSave 在清 msg 之前） | 自动槽；条件 `autoSaveMode&4`（默认 0 → 不触发）；无 startPoint 条件 |
| quickdata（QUICK SAVE 真入口?） | `cmdQuickSave`（7227-7233）→ `doQuickSave(data, getSaveScreenCapture(), false)` | 9 → 舞台 | `0000/savedata_00.bin title0.quickdata`（单槽）；**全脚本无调用者**；系统菜单 QUICKSAVE 走的是 cmdAutoSave（override 14531） |
| 跨存档导入 | `savesystem` 1675-1741：`snap=getSnapPlayer()`；`storeSave(store,data,snap,...)` | **capture.snap 重渲染**（envsystem 517-629：按 save 的 scene/point 重建 env 状态） | 仅 TUS 导入；本作单机无 |
| 旧档补图 | system.nut 693-721：info 无 thumbnail → `snapplayer.snap(image, sceneName, point)` | 重渲染纯场景 | 仅显示兜底 |

### A.4 为什么消息窗不进
- 结构：msg 层 priority **1000000**（ScenePlayer innerMsgwin=true；override 154）→ 永远在 capture(9/20) 之上 → 不进。
- 时机：开系统菜单时 `enterMsgMode` → `msgoff(500)` 阻塞隐藏（envplayer 3042-3062；override 7041-7048）；选项首显前 `tag_msgoff()`（5859-5861）同样隐藏。两者叠加，无论哪条路，抓帧时消息窗都不在。
- 选项条进图：选项面板可见且（按样本）在 capture 之下；`tag_msgoff` 只关消息窗，不关选项。

### A.5 autoSaveMode / 触发与轮转
- 默认值见 §0-4（mode=1）；`execAutoSave` 仅 `isNormalPlay()`（sceneMode==0，3387/7183-7186）→ 标题/换装/肌肤接触（sceneMode≠0）不存。
- 轮转：`doAutoSave(null,...)`：no=autopoint（0..59，非法归 0）→ 写 `doSave(no + dataCount=60)` → 物理页 10+no/6、slot no%6；autopoint=(no+1)%60；失败回滚 autopoint（3219-3269）。最新 = (autopoint-1+60)%60；`doAutoLoad(0)` 取最新。
- Android 额外：`onPause/onStop → autoSavePc(advance=false)`、`autoSavePc` 场景尾/select 后；PC 无。建议：默认只保留"选项首显"（与 PC 默认一致）+ 保留 onPause 额外但写 notes；场景尾 autoSave 去掉或仅当将来可配 autoSaveMode&2。

## B. history（PC 行为，已核）
- 唯一入口：`loadNextScene` 开头 `if (this.storeHistory) this.addHistory()`（5754-5763）；`storeHistory` 恒 true（3431/3657）；addHistory 内 `curSceneId != null` 守卫（4078）。
- 无条件 append（4127-4137）：`[curSceneId, historyFlags, historyLines, curSceneName, textCount, curSceneSelect, curSelectIdx]`；无去重、无 last-same 逻辑。`historyRemoveList=[]`（3933）无写入者（全脚本 grep 仅 3933/3944）；`historyRemoveMap={}` 仅由该空表填（3944-3959）→ `if (curSceneName in historyRemoveMap)` 永不成立（4080）；`DONT_REMOVE_SELECT=false`（2554）→ 4141 分支永不进。
- 上限：`historyMax = app.getHistoryMax() = getDataBase().history.len() = 50`（savesystem 638-641；envplayer 2640）；超限 `erase(0)` + 重算 historyLines（4139-4171）。无"保留 select 不淘汰"（DONT_REMOVE_SELECT 死码）。
- 快照时机：`historyFlags = clone this.flags`（setHistoryFlag 4054-4057），调用点：场景载入后 `loadNextScene` 末尾（5801，在 doPreEvals 后）、读档 main 里（5630，在 preEvals 后）、回想跳转后（4434）、跳转处（5630/5801）→ **进入场景那一刻的 flags**（含字符串）；Android 进入场景 pre 之后快照 ✓ 对齐。
- `curSelectIdx`：`_loadScene` 置 -1（3656）；选中后设 selidx（5894-5897）；历史 entry 的 selidx 在离开时取当前值（4135）；读档恢复 h.selidx（5508）。
- 读档：`setSaveData` 把 `history[i] = {scene, selidx, flags}` 逐个 append 到 histories（5489-5513；scene 有效才加；historyLines 按 getSceneInfo.textCount 重算）→ **当前场景不在史**。`main()` 不调 addHistory；`loadScene/loadSceneLine` 是"进入"不是"离开"。
- 读档→存：historyCount = histories.len()（getSaveData 5434-5479）→ 不 +1。读档后离开当前场景 → addHistory(当前) → +1。回环/重复进同一场景 → 每次离开都 +1（无去重），受 50 上限淘汰。
- 回想跳转：`goToHistory` → `getHistoryInfo(pos, true)`（4408；clear=true → `resizeHistory(i, start)` 4294-4317）截断该条之后；之后离开照常 append → 不膨胀。
- 空 hist：historyCount=0 时 setSaveData 循环 0 次；histories=[]（clear 后）；当前场景离开再入。
- Android 现状（WIP）：`pushSceneHistory`（3262-3267）已改**无条件 append + cap 50 removeAt(0)**（R39 注释）；`loadScene` 离开时入史（3160-3165）、链式（3172-3175）；`adoptSceneHistory`（3277-3299）读档后 curHistEntry=null、sceneHist=hist（当前不入史）；读档→存 不 +1 ✓；但：
  1) `adoptSceneHistory` 只重建最近 **8** 个场景的回想行（3285 `takeLast(8)`）→ 读 PC 档后回想只显示最近 8 场景（PC 全 50；条目本身仍 50，仅显示行重建受限）→ item4 记录/可选改按需加载。
  2) `sceneHist` 条目 sceneKey 映射 `store.sceneKeys.indexOf(e.sceneKey)`（GameSave 79）与 PC `curSceneId` 同一索引空间需持续保证（73 条 PC 档已对；PC 的 scene id 来自 scenario_info；Android sceneKeys 来自同一表）。
  3) 读档后**未推进**直接开菜单存档：Android 不写 hist（sceneHist 未变）✓；但回跳（backlog jump）Android 是否截断 sceneHist？若 Android 的回想回跳走自己的 loadScene（不是 PC goToHistory 的 resizeHistory），需核——PC 回跳截断；Android 若不等价需记录（item4：rdscene.select / readchoice 等）。
  4) 当前场景 flags 快照：Android 3187 创建 entry 在 pre 之后 ✓；load 时 adopt 后 curHistEntry=null → 下一个 loadScene 才创建（用当前 Flow）——PC load 后 setHistoryFlag（5630）同样在当前 Flow；✓。
- 建议对齐口径：保持 WIP（无条件 append、离开入史、cap 50 erase(0)、读档 adopt 不入史）；不需要实现 historyRemoveMap / DONT_REMOVE_SELECT；把"8 场景回想重建"在 notes 记为显示限制（或改成按 50 场景懒加载）。

## C. 手动 60 / 页面（PC 事实）
- 60 = 10 页×6：`getSaveDataPageCount(0)` = dataCount/6 = 10（PACKMODE 1；save_impl_notes §1）；`savedata_00..09.bin`（样本只有 00 有档）。手动页/槽：`getFilePage(0,page)` index=page*6+i → `doLoad(index,header)`（1278-1315）→ slot = index。
- SAVE/LOAD 打开页：`fileStart(saveMode, type=0, page=null)`：page=null 且 type==0 → `last = getLastSave()`（= lastSave-1，0 基槽号 0..59）→ `pageNo = last / 6`；clamp `pageMax`；`getMotionFocus → motFcs = last % 6`；`onPreInit` 调 `initMotionFocus(motFcs)`（pm_saveload.json motioninfo；override 7601-7640）。无 lastSave（lastSave=0 → getLastSave null）→ 页 0/焦点 0。
- 翻页：pm_saveload 面板按钮 `bind L/R → filePageDown(true)/filePageUp(true)`（loop=true 环绕 0..pageMax）；`myFileExec` 点槽用当前页 index；PC 没有额外键盘 L/R 处理（按钮绑定即 L/R 键位）；Android 的 L/R 键盘 + 横滑翻页是等价/额外。
- QUICKLOAD 面板（type=1）：页 0 = 最新 6 个自动档（**逻辑顺序**，非物理页）；L/R 环绕 0..9；无"记忆页"。QUICKSAVE 不进入面板（直接 confirm 写自动槽）。
- 样本 lastSave=7 → 页 1/焦点 0（savedata_01 缺 → 空白页；记录）。
- Android 现状（WIP 已核）：
  - `lastSavePage()`（7060-7065）=(lastSave-1)/6 ✓；SAVE/LOAD 传 -1 → lastSavePage（7105-7108、6961-6963、5155-5156）✓；
  - `writeSystemData(lastSave = absSlot)`（7217）——注意 PC 存 `lastSave = 槽号+1`（1 基）；需核 `doSaveAt(page,slot,absSlot)` 的 `absSlot` 是 0 基（page*6+slot）还是 1 基；若是 0 基则与 PC 的 1 基差 1（PC lastSave=7 ↔ 槽 index 6；lastSavePage 按 (last-1)/6 反推）。**必须写 槽号+1**。
  - 焦点槽：PC = (lastSave-1)%6；Android 未搜到对应实现（`openSaveLoad("SAVE")/setScreenParam` 只设页）→ 需核：开 SAVE/LOAD 面板时 focus 高亮到 lastSave 槽（PC 的 motFcs）。
  - `openQuickLoadPanel`（7067-7091）用 `latestAutoPageOffset()`（autopoint-1 所在**物理页**）。**与 PC 页 0 的槽集合不同**（autopoint%6≠0 时）：PC 页 0 = 逻辑 0..5 = `(autopoint-1..autopoint-6)%60`（跨物理页、按逻辑倒序）；Android 页 0 = autopoint 所在物理页 6 槽。样本 autopoint=15：PC 逻辑最新 6 = 物理 14,13,12,11,10,9（跨页 1/0）；Android 定位物理页 1 = 物理 12..17（含 15,16,17 不含 9,10,11）→ 集合/顺序不同。**建议**：QUICKLOAD 页 0 按逻辑索引取（页 k 对应逻辑 6k..6k+5，映射回物理槽）；或至少页 0 显示逻辑最新 6 个。
  - `--ei savepage` 等调试口：MA 2227-2233（savepanel 1 → openSavePanel(pg)；quicksave 1 → autoSavePc），`--ei saveslot` 1..6 → saveSlot(n)（2371）是旧 1 基调试口 → 需核 `saveSlot(i)`（6379-6394：写 `saveStore.putSlot(0, i-1, ...)`？`writeSystemData(lastSave = i)` 是 1 基 i 还是 0 基）与 `loadSlot(i)` 口径；避免调试口把 lastSave 写错位。
  - 键盘 L/R / swipe：Android `applyLoadPage`（926/1751/4177）已覆盖；验收矩阵见 Lead 清单。

## D. 语义差异清单（PC 行为 / Android 现状 / 互读 / 建议）

| # | 项 | PC 行为（证据） | Android 现状（WIP） | 影响互读 | 建议 |
|---|---|---|---|---|---|
| 1 | 自动存触发 | 默认仅 **选项首显**（autoSaveMode=1；config 样本）+ startPoint 条件；scene/event 位默认 0；菜单 QUICKSAVE=旋转自动槽；quickdata 入口无调用者 | 选项首显（新）＋场景尾（5452）＋onPause/onStop（advance=false）＋schedule pick（3438）等；无 autoSaveMode 位；showChoices 无 startPoint 跳过 | 读 PC 档能读；写回的自动槽集合/轮转与 PC 不同（PC 只认选项点）；PC 读 Android 档可显示，但 QUICKLOAD 里会有非选项点自动档 | 需一致（默认）：默认只选项首显；场景尾去掉或 gate 到未来 autoSaveMode&2；onPause 保留但 notes；**showChoices 加"读档/回跳落点首个选项不存"** |
| 2 | 自动存缩略图 | 选项首显：场景+选项 UI（无 msg/菜单/面板）；手动/QUICKSAVE：纯场景 | FBO 捕获合同（WIP）：keepChoices=2 场景+选项；纯场景 mode1；修掉 lastThumbRgb 旧帧 | 否（缩略图非语义） | 需一致（观感/PC 对照）：按 §C 验收（10_00/17_00、00_00/01/03） |
| 3 | 手动档捕获 | capture 9（菜单已开=msg/select 已隐）→ 纯场景；**不是 snap** | FBO 纯场景（WIP）；菜单抓帧缓存优先（lastCrispThumb 路径） | 否 | 可不必逐像素；保证纯场景、无菜单/选项/msg |
| 4 | 捕获层数值 | 9 / 20；msg=1000000；菜单 22/26/29 | 注释写"priority 11" | 否 | 改注释（非 11） |
| 5 | history 追加 | 离开场景无条件 append；无 dedupe；cap 50 erase(0)；historyRemoveMap 空；DONT_REMOVE_SELECT 死 | WIP 已改无条件 append+50（3262-3267）；adopt 当前不入史 | 是（entries 数） | 需一致（WIP 已做）；补"8 场景重建"记录 |
| 6 | history 快照 | 进入场景时 flags clone（含字符串/costume_00）；selidx 离开时取；scene=数字 id；curSceneSelect=有 selects（内存态，不序列化） | 进入时 game/str/costumeBits 快照；selidx 离开；sceneKeys.indexOf | 是 | 需一致（已对齐）；scene id 空间持续核 |
| 7 | 空 hist / 读档 | historyCount=0；读档不入当前；读→存不 +1；回跳截断 | adopt 清空/curHistEntry=null；回跳? 需核 | 是 | 需一致（已做）；核回跳截断 |
| 8 | 8 vs 50 场景回想行 | 50 场景全可回想 | 读档后仅重建最后 8 场景行（3285） | 否（显示） | 可不必（记录）/可选懒加载 |
| 9 | rdscene.select / readchoice | setSelectReaded 写 rdscene.select 位（savesystem 900-947）；已读选项色来自它 | readchoice 存 SP（choiceReadSet），未写 rdscene.select | 是（已读橙色） | 需一致：选后写 rdscene.select（或双写并记录 SP 差异） |
| 10 | 文本/标题截断 | text UTF16[80]（80 字符）、title UTF16[64]；PC 存整句（含【名】） | take(80)/take(64) ✓ | 是 | 已一致；"3 行截断"是显示层（对话窗 3 行）非存档字段，记录 |
| 11 | playTime | 槽 playTime = 槽基准+会话（getSaveData 5374-5382）；systemdata.sysflag.playTime = 全局累计（独立，跨周目） | playSeconds()=gamePlayBaseSec+会话；写槽 & 写 system 同传 playSeconds()（2430/6282）→ 读 PC 档后全局累计可能被槽基准覆盖 | 是（显示/累计） | 需核/建议分开：sysflag.playTime 独立累计（加会话/加已过时长），槽写基准+会话 |
| 12 | cur/arg/timeOrigin | cur/arg 空（本作无）；timeOrigin=-1 | 不覆盖旧值/写空/-1 | 是（PC 读） | 已一致 |
| 13 | scene id / start | start=sceneStart（读档取存档 start）；scene id=场景表索引 | startKey ✓；sceneKeys 同表 | 是 | 已做；核 lastSave 1 基 |
| 14 | lastSave / 打开页 / QUICKLOAD | lastSave=槽号+1；SAVE/LOAD 页=(last-1)/6、焦点=(last-1)%6；QUICKLOAD 页 0=最新 6 逻辑 | lastSavePage ✓（核 doSaveAt absSlot 0 基→写 +1）；焦点槽需核；QUICKLOAD 用物理页（C 残留） | 是 | 需一致：lastSave 写 1 基；焦点 last%6；QUICKLOAD 页 0 逻辑最新 6 |
| 15 | quickdata | 仅 cmdQuickSave（无调用者）；系统菜单 QUICKSAVE=自动槽 | quickSavePc 只写 quickdata，QUICK LOAD 优先列自动页再退 quickdata | 是（quickdata 字段） | 可不必（本作不可达）；保留字段/旧值；Android QUICK LOAD 面板=自动页（PC QUICKLOAD 同）✓ |
| 16 | 选项点 ≡/菜单/历史 | 普通选项可开（selectCommands：key12→sysMenu、historyKey→history；打开时选项 hide、关闭 show）；schedule/okigae/skinship 不可（canCommand=false） | choicesOpen 时隐藏 ≡（与 PC 不一致） | 否（交互） | 可不必/可选：想贴 PC 则普通选项点允许 ≡（开菜单先关选项、关菜单恢复）；缩略图仍纯场景 |
| 17 | PICK 前/后 exp | 首显存（选前）→ 选中→setSelIdx/Readed→exec(exp)→跳/nexts→addHistory | 首显存→pick：close/curSelIdx/readchoice/exp/跳 ✓ | 是（副作用） | 已一致 |
| 18 | onPause/onStop | 无 | autoSavePc(advance=false) 覆盖 autopoint 槽 | 读 PC 档可；写回多一槽 | 可保留（移动额外）+ notes；或仅当非选项点/未写满时 |
| 19 | 缩略图渲染方式 | 捕获屏（非重渲染）；手动/自动同一 capture 路径（优先级 9/20） | FBO 离屏（等价）；旧档/quickdata 兼容 | 否 | 已一致（FBO 更稳） |
| 20 | 自动档 text 字段 | 选项点为空（select 时 createSaveTextForSelect） | 选项点 text? 需核 makeGamedata（应空/当前 saveText） | 是（显示） | 核：选项自动档 text 空（样本全空） |

## E. 给 writer 的最小改动建议（按 PC）
1) **showChoices 的 auto-save 加"落点跳过"**：记录 load/回跳的落点（sceneKey + 进入时 li/tx）；当选项首显且"尚未显示过任何台词行/未换场景"（即该选项就是落点）→ 不 autoSavePc（PC：curPoint==startPoint 不存）。正常推进（nexts/换场景）后清标记。否则"读档到选项点 → 立刻吃一格自动档/推 autopoint"。
2) **默认只选项首显自动存**：去掉场景尾无条件 autoSavePc（5452：PC 默认 mode=1，场景尾不存；可留 `--ei autosave` 调试开关）；onPause/onStop 保留 advance=false 并 notes；这样自动槽语义与 PC 一致、QUICKLOAD 最新 6 个=选项点。
3) **QUICKLOAD 页 0 = 最新 6 个逻辑槽**（按 autopoint 回绕，映射到物理页/槽；PC doAutoLoad(index)），不是"autopoint 所在物理页"；L/R 环绕 0..9。若保持物理页视图，至少页 0 的槽顺序/集合映射成逻辑顺序。
4) **lastSave 1 基**：`writeSystemData(lastSave = absSlot0 + 1)`；焦点槽 = (lastSave-1)%6（开 SAVE 面板时 initMotionFocus/高亮）；核 `saveSlot(i)`/`loadSlot(i)` 调试口 1 基。
5) **rdscene.select**：选中后写 sceneReaded select 位（PC setSelectReaded）——或明确记录用 SP readchoice（跨设备不随档）；与 choiceReadSet 双写更稳。
6) **sysflag.playTime**：PC 全局累计 vs 槽基准+会话分开；Android 写 system 时别用槽 playSeconds 覆盖全局（读 PC 档后尤其）。
7) **注释更正**：优先级不是 11（9/20；msg=1000000）；手动不是 snap；选项点 ≡ PC 可用（可选实现）。
8) 验证：自动档 `0001/savedata_10..19` 拉 thumbnail→PNG 与 `_savetmp/png/0001_savedata_10_00/17_00`、`13_04/14_00` 对照；手动 `00_00/01/03` 纯场景对照；读档到选项点→不再吃自动槽（日志 autopoint 不变）；读→存→读→存 historyCount 不变；离开→存 +1；回环追加；QUICKLOAD 页 0 集合（autopoint=15：物理 9..14 最新在前）；lastSave=7 时 SAVE 打开页 1/焦点 0。

## 附：证据
- PC 脚本行号见正文；样本：`game/Plastic Memories/save/0001/savedata_10.bin[0]`（pm3-03*dummyselect1）、`savedata_17.bin[0]`（pm2-20*dummyselect1）、`savedata_13.bin[4]`（sel_sche_00*dummyselect1）；缩略图 `_savetmp/png/`；系统档 `0000/savedata_00.bin`（config：autoSaveMode=1；lastSave=7；autopoint=15）。
- 本次新增：`work/_savetmp/_ex676_pc.json`（pcsave --json；PS 重定向为 UTF-16，已转 `_ex676_pc.clean.json`）。
- 相关旧记录：`work/_bl_bg_report.md` §B（capture 语义/msg 1000000）、`work/_blur_disasm.md` §2（storeThumbnail 盒平均）、`work/pc_save_format.md`、`work/save_impl_notes.md`。
