# R39 早期风险/规格：EX676（①选项点缩略图 ②history 重复追加 ③手动档 60 ④语义差异清单）

- 复核者：flat-reviewer（只读）；时间 2026-12-30 10:10-11:35；基线：temp/ex676-save @ c208ba9（工作树干净；writer 尚未 WIP）；只读核现状 + 给 Lead/writer 预警；writer commit 后做 R39 终审（代码+证据+回归）。
- 结论摘要：③ 手动 60 的 10 页×6 框架已在（LOAD/SAVE/quick 都走 page）；最大风险在 ① 缩略图捕获合同/时序（选项条 + 无消息窗/菜单 + 不闪 + 防竞态）与 ② history 相邻去重偏离 PC；③ 要找残留 page=0/6 旧路径；④ 补 PC 语义清单。

## A) ① 选项点存档/缩略图（先定合同再改）
- PC：自动存档在选项面板首次显示：envplayer 5162-5170 onFirstSelectShow：(startPoint==null || curPoint>startPoint) && (autoSaveMode&1) → execAutoSave（3385-3401）→ doAutoSave(null, getSaveData(), getSaveScreenCapture(), false)；捕获=屏幕层 priority 11（envplayer 1184-1186/2607-2612）→ 含选项条、不含消息窗/菜单/面板；实证 PC 缩略图 _thumb_*_savedata_10/17_4x = 场景+选项条（无消息窗/菜单），savedata_00=纯场景；另 auto scene（firstScene & curPoint>startPoint & mode&2，6036-6038）与 event（mode&4，4847-4849）；菜单 QUICKSAVE=cmdAutoSave（override 391-399，autopoint 轮转槽）。
- Android 现状：pickChoice（MA 3485-3512）：先 closeChoices()（3487）→ 再 exp（3497-3501）→ 再 autoSavePc()（3502）：a) 时机在关面板/选后不是首显；b) exp 已执行（如 f.costume）→ 存档烘入选项副作用、读档重选再 apply（PC 首显未执行 exp）→ 语义差；c) autoSavePc 默认 thumb=lastThumbRgb（旧图，非当前选项帧）；d) PC 有 curPoint>startPoint 且每选项只存一次，Android 每 pick 无条件；e) autoSavePc/quickSavePc/手动/场景自动/onPause 取图各异（lastThumbRgb vs captureSaveThumb 优先 lastCrispThumb）。
- 捕获管线风险（别只补一条入口）：
  1) lastCrispThumb 来自 captureMenuSnapshot（SR 2733-2790，开菜单抓帧 178×100 盒平均）与 captureFrame；captureThumb("slot0") 在 saveFlags 里 li%20==12 周期抓（MA 6134）→ lastThumbRgb 可能来自 20 行前/菜单/选项/面板帧。
  2) GL 读回含 GL 画的一切：消息窗 drawMsgWin（1305-1311）、选项 drawScreen(pm_envselect)（1318-1321/8320）、面板 panelOverAdv（saveload/backlog）、dialog（1329）、titlePanel（1316）、autoSkipBadge（1309）；而 hideUIForCapture 只挡 sysMenu（SR 1313）→ 老路径图非纯场景；captureSaveThumb fallback（MA 6280-6283）设 true→captureFrame→立刻恢复，而 captureFrame 只登记异步 cb（下一 GL 帧才 readPixels）→ 疑竞态（GL 画时已 false）；captureFrame 单 cb，周期 captureThumb 会覆盖存档 capture。
  3) “临时隐藏 UI 再抓”会闪一帧（EX445/EX543 旧坑；lastCrispThumb 就是为不闪）→ 建议 capture 用 FBO 离屏帧（sceneFbId 960×544 已有）按 mode 画隐藏态/选项态后 readPixels，屏正常画；单 capture 队列带 (mode, cb)。
  4) 建议统一 capture 合同：选项自动存=场景+选项条（showLen 之后或 pick 前），hide 消息窗+sysmenu+saveload/backlog 面板+dialog+titlePanel+skip badge（选项用 panelOverAdv=true（7827）→ 仅保留 pm_envselect）；手动存（SAVE 面板）/菜单 QUICKSAVE/场景自动=纯场景（hide 全部+选项）；消息窗 PC 缩略图无 → 必须 hide；手动/快速面板的 panelThumbRgb 也应走同一 FBO 合同（当前 lastCrispThumb 主路径不可靠）。
  5) 入口清单（防漏）：选项首显自动存；场景切换自动存（MA 5416）；菜单 QUICKSAVE（cmdAutoSavePc 6757+）；系统菜单 SAVE（openSavePanel→doSaveAt）；title 无 SAVE；onPause/onStop 的 autoSavePc(advance=false)（PC 无此挂起写入，diff 记）；旧 quickdata（cmdQuickSave 脚本无调用者）。
## B) ② history
- PC：addHistory（envplayer 4076-4175）只在 loadNextScene（5762）开头：无条件 append 离场场景；先按 historyRemoveMap（3900-3960）删早先条目并重排 historyLines；cap historyMax（3930-3940，50）；DONT_REMOVE_SELECT=false → 超限 erase(0) 最旧；保存只存 historyCount+{scene,selidx,flags}（getSaveData 5434-5480/setSaveData 5482+ 待细读），load 后重建。
- Android：pushSceneHistory（MA 3254-3266）：相邻同 key → dedupe 只更新 selIdx（PC 会再 append）；无 historyRemoveMap；cap 50 removeAt(0)。
- 影响：回环/重复场景 Android 条数/backlog 与 PC 不同；load→save：GameSave.gamedata 只写 sceneHist（不含 curHistEntry），adopt 后 curHistEntry=null → 静态看 load→save 不应 +1，但需实测旧 PC 23/36/5 条档（load→立即存→historyCount/字段/逐字节）；而“离开同场景”会因 dedupe 少一条（PC 会 +1）→ 即 EX667 后动态漏/错；按 PC 无条件 append 改（并确认回环/50/旧档保真）。
- 需补：PC historyRemoveMap 内容/来源与 Android 等价配置；curSelectIdx 是否入档；PC historyLines/textCount/select load 重建规则。
## C) ③ 手动 60（框架已在，找残留 6/页0）
- 已具备：applyLoadPage（7169-7186）10 页环绕（manual 0-9/quick 10-19）、L/R 命中（SR 15322-15335）、横滑（15341-15353）、refreshSlotThumbs(page)/pushSaveLoadTexts(page) 读 readPage(page)、onLoadSlotTap/onSaveSlotTap(page,slot)→doSaveAt→putSlot(page,slot)（7142）、openLoadPanel/openSavePanel(page) setScreenParam(page)。
- 残留/核实：a) pcSlotInfo(i)（6302-6307）写死 page0 且 i==0→autoSlotOrNull、i≥1→readSlot(0,i-1)（与面板口径不一致）→ 查调用者；b) 旧 saveSlot(i)/loadSlot(i)（6324/6564）写死 page0（--ei saveslot/saveafter 等 debug？查调用者）；c) --ei savepanel 1 --ei savepage N（2218-2226）开的是 LOAD/quick 页，不是 SAVE 页；d) 打开 SAVE/LOAD 恒从 page 0（PC 是否从 lastSave 页/记忆页开？查 PC lastSave/PageSaveLoad m_page；doSaveAt 写 lastSave 但 openSavePanel 未用）；e) 键盘 L/R 翻页/swipe 是否都接（tap L/R 已接；查 onKeyDown saveLoad、saveLoadSwipe 调用点、slOpenAt 防误触）；f) 槽 55..60=page9 slot6=savedata_09 idx5（abs=page*6+slot+1=60）；g) QUICKLOAD 面板（page 10..19、lastQuickPageOffset）编号/页显示；h) 面板页号显示（setScreenParam/screenPar/1/10）与 SAVE 翻页后写盘页一致（doSaveAt 用 page 参数还是 loadPage？见 7127-7168 细读）。
- 验收矩阵：title LOAD（p0→L/R/滑动→p9 环绕）、sysmenu SAVE（p9 存 55..60→重开/读档）、sysmenu LOAD、QUICKLOAD（10..19+lastQuickPageOffset）、键盘 L/R、savepage=9、savedata_09.bin idx5 + lastSave=60。
## D) ④ 差异清单待补
- select/scene/event auto 触发与 curPoint>startPoint 条件、autoSaveMode 默认（读 envplayer 3265-3335 待核）、autopoint/QUICKSAVE vs quickdata、捕获层优先权（含选项/不含消息窗菜单面板）、缩略图 178×100 盒平均 RGB24、槽布局（manual 00-09/auto 10-19、no=page*6+slot、lastSave）、history 规则（append/removeMap/50/DONT_REMOVE_SELECT/只存 3 字段/load 重建）、选项 auto 时机与 exp 顺序、curSelIdx 入档、onPause 挂起写入（Android 额外）、面板页记忆/lastSave 光标、QUICKLOAD 页自动定位。
## 建议 writer 顺序
① 定 FBO capture 合同+入口矩阵（选项首显自动存、exp 不前移；手动/QUICKSAVE/场景自动纯场景；hide 消息窗；防闪/防竞态单 capture 队列）；② history 改 PC 无条件 append+查/补 removeMap+load→save 实测；③ 逐条查 C(a–h)。WIP/commit 后我做 R39 终审（代码+证据+回归），给通过/需修。


---

## 附：EX676 WIP 早期审（10:10-10:45 工作树；未提交）—— ① 选项自动档 2 个 blocker + 3 风险（已告 writer/Lead）

- 状态：temp/ex676-save @ c208ba9；工作树 M MainActivity.kt + StageRenderer.kt（writer WIP，约 10:10-10:45 读；行号漂移）；未 commit。
- **B1（blocker，已确认）startPoint / PC point 在“选项节点”失效**：
  - PC 样本（savedata_10 全 6 槽解出）：point=**1**、storage pm3-03.txt/pm01_01.txt、target *dummyselect1、start pm00_01.txt*start、text=**空串**；60 个自动档全在 *dummyselect1 / sel_sche_*（0 文本行选项节点）。
  - Android 数据：save_index.json 里 *dummyselect1 的 points=[]（pointAt 恒 0）；baked script script/pm01_01.txt__dummyselect1.json = **lines 0、sel 2**（sel0 t=满才不是无能的 s=pm01_01.txt g=*selectA1 j=1）。
  - WIP 现状：sceneStartPc fresh=0、loaded=pointAt(落点)=0；curPointPc()=pointAt(末行/0)=0 → **fresh 正常玩到选项：0<=0 → skip → 不存**（PC 正常玩会存）；loaded 也 skip（这个对）。autoSavePc 6738 的 lines.length()==0 直接 return null → 0 行选项节点即使不 skip 也写不出（日志 page=-1/auto fail）。→ 现安卓**选项点自动档在 PC 的 60 个自动档场景（选项节点）根本写不出**（旧 pickChoice 同样被拦；用户 ① 的“选项点缩略图”前提）。
  - 修：① fresh/nexts → startPoint=null（-1 或 Boolean；不要用 0）；条件 if (sceneStartPc >= 0 && curPc <= sceneStartPc) skip；② 选项节点 curPoint/写盘 point=**1**（PC 样本；curPointPc 对选项节点取 1，读档 loaded startPoint=存档 point/1）；③ autoSavePc 放开 waitingChoice/optionsOpen 时 lines==0；④ 选项自动档写盘按 PC：point=1、**text=空串**（makeGamedata 现传 saveText(curWho,curText) 会写末行台词）、title=场景 title、start=playStartKey；否则 Android→PC 读档/继续语义不同（point 0 vs 1、text 非空）。
- **B2（blocker，已确认）autoSavePc 的 lines.length()==0 拦掉选项节点**（同上 6738）；即使 B1 修好仍写不出 → 必须放开 (lines>0 || waitingChoice) 类条件。
- **R1 选项捕获帧可能闪消息窗**：PC 选项首显前 tag_msgoff()（envplayer 5859-5862 → msgoff(500)）→ 选项期间无消息窗；Android showChoices 没隐藏消息窗；而 capHide 只在捕获帧隐藏消息窗 → 若 Android 选项正常画面仍有消息窗（很可能：drawMsgWin 只看 body/speaker/suppressMsgWin），会出现 1 帧消息窗闪没（用户对闪敏感；EX445/EX561 旧坑）。应：先按 PC 在选项显示时隐藏消息窗（msgoff 500ms 或直接隐；捕获帧也就无闪、缩略图无消息窗 ✓）——不要只在捕获帧隐藏；或离屏二次绘制不闪。写前请抓一张 live 选项帧确认消息窗是否可见。
- **R2 纯场景 FBO（capM=1）在正常 ADV 帧隐藏消息窗/角标 → 1 帧闪**：仅 lastCrispThumb==null 时走（HUD 存档/快速存在从未开过菜单时）；且 HUD 存档/QUICK SAVE 在 lastCrispThumb 非空时用的是上次开菜单的菜单快照（captureSaveThumb 仍优先 lastCrispThumb）→ 菜单后换场景再 HUD 存 = 旧场景缩略图（PC 手动=当前舞台；PC 无 HUD 按钮）。至少 item4；能改则 HUD 路径走 FBO 纯场景并处理不闪/不旧图。
- **R3**：a) FBO 在 useFbo=false（--ei fbo 0 / skinship / flatroom）读默认 FB 整屏 surfW×surfH → rgbOf 盒平均含黑边/比例错 → 需按 stageRectPx 裁；b) capM=2 保留 panelOverAdv 依赖 screenMotion==pm_envselect（选项时 panelOverAdv=true）；c) schedule：PC 自动档含日程 UI（13_04/14_00 = sel_sche_* 日程面板+立绘，capture 20）；Android openScheduleFallback 不进 showChoices、autoSavePc 在日程 pick（3445）用旧 lastThumbRgb → 缩略图非日程 UI、时机在 pick、无 startPoint 守卫 → item4 必列；d) 手动/QUICKSAVE=lastCrispThumb 菜单快照=纯舞台 ✓（PC 手动=纯舞台一致）。
- **其余 WIP 核对**：history 去 dedupe→无条件 append ✓；removeMap 死/50 erase(0) 与 analyst 一致 ✓；adopt→curHistEntry=null、gamedata 只写 sceneHist → load→save 静态不 +1（需实测 23 条 PC 档：load→立即存→historyCount/字段/逐字节）；SAVE/LOAD 打开页 lastSave/6 ✓（需核 lastSave 写 index+1 与焦点 (last-1)%6、QUICKLOAD 页 0 最新 6 槽 vs 物理页）；onPause/onStop 保留 ✓；scene-end 改“带 sel 不存/无 sel 照存”（行为变化；PC 默认 mode=1 不存 → item4 写清）；item4 ①-⑨ 工作树/notes 尚未见（只 analyst R39）→ 提交前须补 EX676 notes 节 + item4 ①-⑨（含 R2/日程/point/text/startPoint）。
- 证据矩阵（writer 后续）：① 正常玩到 dummyselect 选项→自动档新增一格（autopoint+1、point=1、text 空、缩略图=场景+选项条、无消息窗）；② 读 PC 10_00 → 进选项不存（autopoint 不变、skip 日志）；③ 手动/QUICKSAVE 缩略图纯舞台；④ history：PC 23 条档 load→save 不 +1 + 回环同场景重复进（无 dedupe）；⑤ 手动 60：page9 槽 55..60 写/读、savedata_09、lastSave=60、QUICKLOAD 页；⑥ 连拍无闪（选项 560ms 附近/手动/quick）。
