# ADV 推进流程 / 转场 / AUTO·SKIP / 已读 / 音频时序 —— 与 PC 语义逐条核对

> **只读核对**：本轮没有改动任何 Kotlin / docs / 数据文件，只新增本文件。
> PC 行号全部取自 `work/script_src/*.nut`；数据取自 `GUI/资源/scenario/*.scn.m.json`（PSB 解出，183 个文件 / 716 个 scene / 23,057 条 texts）与烘焙产物 `Android/assets/script/*.json`（716 个文件 / 23,082 行）。
> "我们"的行号取自 `Android/src/app/src/main/java/com/plamemo/player/{MainActivity.kt,StageRenderer.kt,AudioPlayer.kt,Flow.kt}`（当前工作区版本）。
> 三栏口径：**① 已对齐** = 语义一致（可以不改）；**② 不一致 / 存疑** = 有证据表明行为不同，或证据不足以判定；**③ 需要什么证据** = 要把这一条钉死还差哪一步。

---

## 0. 结论速览（按"值不值得动手"排序）

| # | 结论 | PC 依据 | 我们的实现 | 判定 |
|---|---|---|---|---|
| A | **一次性 SE 全丢**：324 条 `new se` + `replay{filename}` 事件没进 JSON；**循环 SE 全按一次性播**：烘出的 7,579 条 `se` 全是 `lse/lse2`，其中 7,528 条是 `state=0`（=停） | `world.nut:1849-1863`、scenario 数据 | `bake_script.js:121-126` + `MainActivity.kt:3766-3772`、`6922-6929` | **② 不一致（最严重）** |
| B | **转场 `tr` 只烘出 1,724/23,082 行**：23,057 行里 5,066 行（22%）之前有 `@trans time>0`，但烘出的 `tr=0` ⇒ 硬切；55 行的 `tr` 取到了"立绘自己 3 s 的位移动作时长"而不是 `@trans.time` | `envsystem.nut:388-441`、`envenv.nut:682-699` | `bake_script.js:189-192`、`StageRenderer.kt:162-180`、`762-786` | **② 不一致** |
| C | **SKIP 速度差一个数量级**：PC `actSkipSpeed=skipSpeed`（默认 0 ⇒ 文字/动效时间 ×0 = 瞬显、无转场、清消息窗）；我们固定 80 ms/行 + **仍要等打字机走完** | `envplayer.nut:3372-3383`、`3227`、`3269`、`7158-7181` | `MainActivity.kt:2095-2099`、`2084-2090` | **② 不一致** |
| D | **AUTO 不等语音**：PC 默认 `voiceWaitMode=0` ⇒ 先等语音播完，再起 `autoWait` 计时 | `envplayer.nut:4771-4782`、`4836`、`3229-3232` | `MainActivity.kt:2079-2102`（无语音判据） | **② 不一致** |
| E | **AUTO/SKIP 在系统菜单开着时继续翻行**：PC 的 `cmdSysMenu` 是**阻塞**调用，ADV 循环整个停住 | `envplayer.nut:7378-7407`、`7000-7065` | `MainActivity.kt:2079-2102`（只判 `exo`/`waitingChoice`） | **② 不一致** |
| F | **已读判定偏一行**：PC `isReaded(tx) = getReaded >= tx+2`；我们 `tx < readed` | `envplayer.nut:3405-3408`、`6042-6052` | `MainActivity.kt:3742-3751` | **② 不一致** |
| G | **场景读完不做整场已读**：PC 到场景末尾 `setReaded(len+3)` | `envplayer.nut:5814-5825` | 只有逐行 `tx+1`（`MainActivity.kt:3747-3751`） | **② 不一致** |
| H | **后台不停表**：`revealed()`/`autoRevT0`/转场都走 `SystemClock.uptimeMillis()`；`onPause` 只存档，不停 AUTO/SKIP/音频 ⇒ 切后台后剧情自己在走 | PC 是帧驱动（`envplayer.nut:2402-2409`） | `MainActivity.kt:6962-6968`、`StageRenderer.kt:236` | **② 不一致** |
| I | **blacktrans 一律画黑**：486 条 blacktrans 命令里 74 条 `bgcolor=-1`（=0xFFFFFFFF，按 `BackLayer` 的 `ARGB2RGBA` 应是**白**） | `envsystem.nut:262-269` | `StageRenderer.kt:812-815` | **② 存疑（需实机）** |
| J | **非台词行被折叠**：`@wait`（235 处）、`@fade`（11）、`@delayrun`（13）、`@stopaction`（54）都不进 JSON | `envplayer.nut:6401-6426` | `bake_script.js:56`（`if (r.kind !== "TEXT") continue`） | **② 不一致（少一拍）** |

---

## 1. 点击推进（点击区域 / 中途点击 / 长按·双击 / BACK / 系统菜单）

### ① 已对齐

1. **"文字没打完点一下 = 整句显示；打完了再点 = 下一行"** —— 两侧同构。
   - PC：打字循环在 `doText` 的 `do{...}while(dispnum<maxnum)` 里（`envplayer.nut:4945-4986`），每帧调 `this.textSync()`（`:4980`）→ `checkClick()`（`:7097-7100`）；命中就把 `textSkipMode` 置 1（`:4982`）= 本行剩余瞬显。循环退出后（`:4989-4994` 把 `textSkipMode` 清 0）才走行末 `waitKey`（`:5010-5042`），**同一个点击不会连带翻行**。
   - 我们：`tap()` 先判 `renderer.revealed()`，未揭示就 `revealNow()` 并 `return`（`MainActivity.kt:3548-3554`），第二次点击才 `next()`（`:3620-3626`）。
   - 结论：一致，连"一次点击只做一件事"都一致。
2. **点击键 = 左键 + 右键都算点击**（PC `checkClick` 是 `selectKey || cancelKey`，`envplayer.nut:7097-7100`；`selectKey=ENTERKEY=1`、`cancelKey=2`，`envplayer.nut:1114-1115` + `spec.nut:1`）。我们只有一个"点舞台"入口（`MainActivity.kt:882` `tapAt()`），等价于合并了两个键。
3. **点在按钮/面板上不算翻行** —— PC 靠 `checkCommand()` 先于 `checkClick()`（`textSync` `:7138-7156`）与 `msg._work()`（`:7078-7085`）；我们把面板判定放在 `tapAt` 最前面（`MainActivity.kt:2444-2621`，顺序：skinship → saveload → EXTRA → title → 剧本 `tap()`），并在触摸层先吃掉面板点击（`:322-352`）。
4. **拖动 vs 点击**：PC `dragdiff=5`（`motionpanel.nut:1111`）只对**按钮**生效；我们在 `ACTION_UP` 里对**所有**点击统一用 `PV_DRAG_DIFF`（`MainActivity.kt:845-859`），位移超阈值就当拖动丢弃。触屏上必要，但比 PC 多了一层"手指飘 5 舞台 px 点击作废"。

### ② 不一致 / 存疑

1. **长按 = AUTO 在 PC 有，我们没有。** `longAutoKey = ENTERKEY`（`envplayer.nut:2582`），`playStatus==0` 时按住超过 `LONGAUTO_DELAY=30`（`:2584`）就 `startAuto()`（`:6949-6964`）。注意 `:6949-6964` 用的是**全局** `::getCurrentTick()`（原生，脚本里没有定义），而 `EnvPlayer.getCurrentTick()`（`:2375-2378`）是按 ms 累加的（`:2404`）——两者单位不一定相同，所以"30"是 30 ms 还是 30 帧（0.5 s）**无法从脚本静态判定**。
   我们没有长按自动：`setOnLongClickListener`（`MainActivity.kt:900-917`）挂的是"清除当前进度"确认框，而且它**永远不会触发** —— `setOnTouchListener` 末尾无条件 `return true`（`:885`）吃掉了事件，View 自己的 `onTouchEvent`/长按判定根本没跑。⇒ 既是"缺功能"，也是一处**死代码**（危险在于万一哪天改回 `false`，长按舞台就弹清档框）。
2. **双击 = 回想在 PC 有，我们没有。** `historyKey = upperExtraKey = 2048`（`override.nut:3`、`spec.nut:2`），而 `autoKey` 也被改成 2048（`override.nut:155`），同一个位有两种含义：
   - `playStatus==0`（停止）时：`checkSkip()` 的 `case 0` 命中 `autoKey` → `startAuto()` 并 `return true`（`envplayer.nut:6943-6947`），**同帧不会再走 `checkCommand()`**；
   - `playStatus==1`（AUTO 中）时：`case 1` 只处理 `skipKey`（`:6927-6934`），`autoKey` 落到 `checkCommand()` → `playCommands` 的 `historyKey` → `cmdHistory`（`override.nut:90-94`）。
   ⇒ "按一下 V 开 AUTO、AUTO 中再按 V 开回想"是**同一个键的两段语义**，不是时间窗判定。
   我们的"回想"是顶栏常驻按钮（`MainActivity.kt:991`），AUTO 是另一个（`:989`）。功能都有，交互不同。
3. **BACK 的语义与 PC 不同（移植层重映射，不是 bug）。** PC 没有"BACK 键"：ADV 里 `cancelKey(2)` 兼**推进文本**与取消 AUTO/SKIP（`envplayer.nut:7099`、`2633`）；"回标题"是系统菜单 TITLE 项 → `cmdToTitle`（`:7188-7199`）→ `confirm(YESNO_TITLE,"no")` → `exitGame("totitle")`。
   我们把系统 BACK 直接接成 `cmdToTitle` 的等价物（`MainActivity.kt:2286-2299` 弹 `YESNO_TITLE`，默认焦点在"否"），并按面板层级逐层消费（`:2122-2301`）。**副作用**：触屏上没有"顺手取消 AUTO/SKIP"的入口（PC 是右键）——只能再点一次顶栏按钮（`:989-990`）。
4. **`@clickskip` / `@waitclick` / `@beginskip` 本作未使用**（全库命令首词统计里没有）⇒ 这三条 PC 语义**不需要**移植。证据见 §7-3。

### ③ 需要什么证据才能定

- **长按阈值**：要确定 `LONGAUTO_DELAY=30` 的单位，只能实测 PC（按住左键 100 ms 松开，看 `onPlayMode` 是否变 1），或反汇编原生 `::getCurrentTick` 看单位。在此之前**不要照抄 30**。
- **`@fade` 的 11 处到底是什么**：数据形如 `["fade",[{"handler":"MoveAction","time":1000,"value":50}]]`（`pm01_08.txt`），但脚本里**没有 `tag_fade`**（`doTag` 找不到 handler 会打 `不明タグ:fade`，`envplayer.nut:4501`）。需 PC 跑到该处看日志，才能确定它是死标签还是被 `onTag`/`delayrun` 消费。

---

## 2. 场景推进（next / jump / exitGame / 行号 / *start / 已读标记）

### ① 已对齐

1. **`storage*label` 的拆分**：PC `getStorage` 取 `*` 之前、`getLabel` 取 `*` 起（`envplayer.nut:3432-3464`）；我们 `Flow.keyOf(s,g) = s + "|" + (g ?: "*start")`（`Flow.kt:62`）、`Flow.fileName` 把特殊字符换 `_`（`:64`），一个 scene 一个 JSON。**数据侧已核对：716 个 scene ↔ 716 个 JSON，全部对得上；所有 `next`/`select` 的 `target` 都是同文件里真实存在的 scene 标签（0 个悬空）** ⇒ `|`-拼接模型完备。
2. **`*start` 的解析**：PC `findScene(label)` 在 `label==""` 时返回 `scenes[0]`（`envplayer.nut:228-244`）；**183 个 scn 的第一个 scene 标签全部是 `*start`（0 例外）** ⇒ "空 → `*start`"与"`*start` → scenes[0]"在本作等价，`Flow.keyOf` 的默认值正落在这点上。
3. **`nexts` 求值顺序**：PC 顺序遍历、第一个 eval 为真者胜（`envplayer.nut:5278-5311`）；我们 `nextKeyOf` 同样顺序取第一个 `e` 为空或 `Flow.evalCond(e)` 成立者（`MainActivity.kt:1975-1983`）。
4. **换场景不停 BGM**：PC `clearInfo()` 只清 scene/文本/动作，不碰音乐（`envplayer.nut:3586-3606`）；我们 `loadScene` 只 `resetStage()`（`MainActivity.kt:1985-2015`、`StageRenderer.kt:2979-2986`），BGM 只在"换曲/stop"时动（`:3756-3765`），读档/中途进入用 `bgmBefore(li)` 补最近一次换曲（`:2002-2005`、`:2018-2027`）。对齐，且 `bgmBefore` 是对 PC"envupdate 每行都重放同一首但不重启"的合理补偿。
5. **`exitGame` 的类型机**：PC `exitGame(type)` → `interrupt()` → 抛 `GameStateException`（`envplayer.nut:2344-2347`、`2324-2342`），`Application.main` 按 `restart/totitle/totitle2/exit/quit` 分派（`application.nut:812-880+`）。我们只有"回标题"一条（`backToTitleFromGame`，`MainActivity.kt:6687`）；本作 `@exit` 未出现在命令统计里，影响面极小。

### ② 不一致 / 存疑

1. **已读判定偏一行（F）**。PC：显示前 `setReaded(curTextId)`、显示后 `setReaded(curTextId+1)`（`envplayer.nut:6042-6051`）；`isReaded(tx) = getReaded >= tx+2`（`:3405-3408`）；`setReaded` 只增不减（`savesystem.nut:900-913`）。⇒ 一条台词要等**下一条也显示过**才判已读（读到最后一条时它自己仍算"未读"）。
   我们：`curIsRead = tx < rdInfo[1]`，并把 `rdInfo[1]` 写成 `tx+1`（`MainActivity.kt:3742-3751`）⇒ 刚读完就算已读。**差一条**。可观察后果：SKIP 停止点（`:2084`）、状态栏【已读】（`:3752`）、将来"已读字色"的分界。
2. **场景读完不做整场已读（G）**。PC 在场景末尾 `setReaded(curSceneId, texts.len()+3)`（`envplayer.nut:5820`；无 texts 时 `2`，`:5824`）——"走完一个场景 = 整场标已读"。我们只有逐行累加 `tx+1`，**分支里没显示过的行永远不算已读** ⇒ 二周目 SKIP 会在那次没走的分支处停下，PC 不会。
3. **`nexts` 的 `type` 字段被烘焙丢弃**。PC `doNext` 里 `type==1` 是"离开场景"（`onExit(type)` 后 `return null`，`envplayer.nut:5300-5306`），区别于 `type==0` 的跳转（`:5292-5298`）。烘焙只留 `{e,s,g}`（`bake_script.js:238`）。这类条目集中在 diary（138 条 `{"e":"","s":"","g":"*start"}`），我们靠 `keyOf("","*start")="|*start"` + `endScene` 的 `nk.startsWith("|") → "RETURN"`（`MainActivity.kt:3628-3636`）"看起来像"退出，但**没有真正的场景收尾**（PC 会 `onExit` + `clearQuit` + return 0 → Application 收场景、写 sysSave）。目前 EXTRA 日记页走自己的播放器所以没炸；主线若出现 type=1 就会卡在 `RETURN`。
4. **行号推进口径不同（不是错误，但要写进文档）**：PC 在**原始行流**上 `cur++`（`envplayer.nut:6024`），一行可能是 tag/对象/文本；我们在**烘焙行**上 `li++`（`MainActivity.kt:3620-3626`），一行 = 一条 TEXT（+25 条伪影片行）。所以 `li` 与 PC 的 `line`/`point` 不能直接互换，只能靠 `tx`（texts 下标）对齐——`liForTx()`/`txNow()`（`:4089-4102`）就是这个转换器。改行号相关逻辑时别把它们当同一套坐标。
5. **`exitGame` 的 30 帧黑场没有**：PC 任何 `exitGame` 都先 `interrupt()` 做 30 帧（≈500 ms）黑幕淡出再抛异常（`envplayer.nut:2324-2342`），回想/跳转另配 `systemTransition({time=1000})`（`:5718-5720`）；我们 `endScene` 直接 `loadScene(nk)`（`MainActivity.kt:3628-3636`），**场景之间没有任何淡入淡出**（只有行内 `tr`）。

### ③ 需要什么证据才能定

- **已读 +2 的用意**：需要一份**真实 PC 存档**的 `rdscene` 明细 + 当时进度截图（停在某场景第 5 句存档，看 `rdscene[该场景]` 是 5 还是 6）。`PcSave.kt` / `docs/存档字段表.md` 已有解析器，缺的是"存档 + 画面"这一对证据。若确认 PC 就是"最后一条不算已读"，则 F 项按 PC 修；若按直觉改，应在文档里显式写"此处与 PC 有意不同"。
- **type=1 的真实处理**：需要 PC 跑一遍 `pm1-0x.txt|*diary_*` 的结束（看日志 `scene end cur:` 与是否写 sysSave），确认它走 `onExit` 而不是被别的分支截住。

---

## 3. 转场（blacktrans / trans / fade 的时序与叠加）

### 3.1 PC 的机制（先把量钉死）

| 量 | PC 出处 | 语义 |
|---|---|---|
| `@trans` 表 | `envenv.nut:654-673`（begin 段）、`:682-699`（end 段） | 命令行上的 `trans` 表；`time` 是**整屏**交叉淡出总时长（ms），`method=="universal"` 才走遮罩 |
| `time` 来源 | `envsystem.nut:395` | `transitionTime = getint(trans,"time",0) * calcTransitionSpeed(option)`；基类 `calcTransitionSpeed` 恒 1.0（`:378-381`） |
| 淡出曲线 | `envsystem.nut:469-491` | 每帧 `transcaptured.opacity = 255*(1 - tick/time)`，到点 `stopTransition()` —— **旧帧整屏淡出**，不是逐层淡入 |
| 遮罩 | `envsystem.nut:403-420` | `setOpacityMap(rule, vague 默认 64)` + `opacityMapSmoothing=true` + `setOpacityMapRepeat(1,1)`；`vague` 是边缘软度 |
| blacktrans | `envsystem.nut:251-282` + `envenv.nut:659-668/686-693` | `begin` 段建 `BackLayer(color = 0xFF000000\|bgcolor, priority=10000000)` → `startTransition(begin.time)` → 更新对象 → `doAfter()` → `blackTransEnd`：`startTransition(end.time)` 再 `hideBlackLayer()` |
| blacktrans 总时长 | 数据 | **486 条命令，`time == begin.time + end.time` 全部成立（486/486）**，且 `begin==end`（750/1000/1250/500/1500/1750/2000/400 各档全对称） |
| blacktrans 颜色 | 数据 | `bgcolor` 只有两种：`-16777216`(0xFF000000 黑) 与 `-1`(0xFFFFFFFF) |
| `method` 取值 | 数据 | `""`(1066) / `"crossfade"`(1921) / `"universal"`(274)；另有 `speed`/`sync`/`back`/`msgoff` 修饰键 |
| `fade`（另一套） | `envsystem.nut:262-269`、`envplayer.nut:538-585` | 消息窗显隐：`msgon/msgoff` 播 `show`/`hide` 动作，`MSGFADETIME=500`（`:2537`）；`enterMsgMode` 里 `msgoff(500)`（`:3054`） |
| 标题/面板的"黑罩" | `override.nut:3835-3871` | 每帧 8/255 ⇒ 约 32 帧（这才是我们 `startFade` 的原型） |

### ① 已对齐

1. **整帧转场的模型**：PC 是"抓屏 → 旧帧 `255*(1-t)` 盖在新画面上"（`envsystem.nut:485`）；我们把「上一行的整台舞台」存下来按 `1-t` 重画一遍（`StageRenderer.kt:762-786`），并且**语义方向正确**（旧帧在最上、新内容在下）。烘焙侧也是这么理解的（`bake_script.js:186-188` 的注释）。
2. **遮罩的用法**：PC `method=="universal"` 才用 `rule`，其余一律整屏淡出（`envsystem.nut:403-432`）；我们只有 `maskName` 非空才绑遮罩纹理（`StageRenderer.kt:766-774`），公式 `a *= clamp((uProgress - m)*255/max(uVague,1), 0, 1)`（`:331-334`）是"按遮罩灰度做腐蚀"的标准近似，方向与 `setOpacityMap` 一致。
3. **blacktrans 的"前半压黑、后半露新"**：我们 `btT<0.5` 时把旧舞台整份画在最上（`StageRenderer.kt:753-760`），黑幕 alpha 走 `btT*2` / `(1-btT)*2` 的三角（`:812-815`），与「486/486 都对称」的数据吻合。
4. **遮罩纹理的取用**：`rule` 只在这一行真的换图时才被烘焙（现在因为 `tr` 的空缺而"多余但无害"，见 ②-2）。

### ② 不一致 / 存疑

1. **`tr` 覆盖面严重不足（B）**。烘焙只从"**图片真的换了**"的对象取 `trans.time` 再取 max（`bake_script.js:186-192`）：
   ```
   const trMs = Math.max(0, ...bgL.map(x=>x[2]||0), ...cgL.map(x=>x[2]||0), ...chars.map(c=>c[10]||0));
   if (trMs > 0) out.tr = trMs;
   ```
   而 PC 的整屏转场只取决于 `@trans.time`。**复算（口径同 `stage.js:166-200` 的 parseStream）**：
   - 数据里非 blacktrans 的 `@trans` 命令 **5,976 条**（`time>0`；300 ms 占 5,025、1000 ms 870）；
   - 烘出的 `tr` 只有 **1,724 行**；
   - 逐行比对：**5,066 行**"前面有 `@trans time>0` 但 `tr` 缺失"；**55 行** `tr != @trans`。
   典型（`pm01_01.txt|*start tx=48`）：源行 `[…タカオ…,"trans":{"method":"crossfade","time":300}], "trans",{"method":"crossfade","time":300}` → 烘出行里 `alpha=100、animMs=0、无 tr` ⇒ **PC 做 300 ms 交叉淡化（表情渐变），我们硬切**。这类"表情/位置变化 + `@trans`"极多（全库 `trans` 9,623 处，见 `bake_script.js:67` 注释）。
   55 例失配（`pm01_01.txt|*start tx=8`）：`@trans=1000` 而立绘自己的 `trans.time=3000`（那条 bg 带 3 s 的 ypos 移动）⇒ 我们拿 3000 当整帧淡出，**旧画面会在新画面上压 3 秒**。
2. **`rule`/`vague` 的生成与 `tr` 不一致**：`rule` 出现在 **9,714 行**（42%），`tr` 只有 1,724 行。烘焙取的是"遍历到第一个 `method=="universal"` 的对象"的 rule（`bake_script.js:198-205`），**与这一行到底换没换图无关**。现在遮罩只在 `transMs>0` 时生效（`StageRenderer.kt:762-774`），多余 rule 无害；但一旦按 (1) 修 `tr`，这批 rule 就会**变成真遮罩** —— 修 `tr` 必须同时收紧 rule 的取用条件。
3. **blacktrans 的 50/50 拆分目前安全，但属"碰巧"**：`StageRenderer.kt:753` 用 `btT<0.5` 切前后半段、`:813` 让黑幕 alpha 走三角；数据 486/486 都 `begin==end` 所以对。**若出现不对称 begin/end，我们的时序就是错的**（只会画黑，不按 begin/end 各自时长走）。
4. **blacktrans 只画黑，数据里 74 处是 `-1`**（I）。`envsystem.nut:264`：`color = 4278190080 | getint(elm,"bgcolor",0)` ⇒ `-1` → `0xFFFFFFFF` → `BackLayer` 的 `FillRect` 是**纯白**；`0xFF000000` → 纯黑。我们恒 `drawSolid(0,0,0,a)`（`StageRenderer.kt:814`）。74 处里有代表性的是 `pm00_01.txt|*start` 结束前那一处（row 53，`bgcolor:-1, time:4000`，紧跟 `@wait 1500`）——如果那不是白闪，就说明 `-1` 在这套引擎里另有含义（例如被当成"未指定"）。
5. **blacktrans 与 `@trans` 的叠加顺序**：PC 是 `begin 淡出 → 更新对象 → doAfter → end 淡出`，黑层全程最上（priority 10,000,000）。我们是"前半段把**旧舞台整份**画在最上、再用黑幕把旧舞台一起压黑；后半段露新舞台"（`StageRenderer.kt:752-760`、`812-815`）。视觉等价（旧→黑→新），但**新旧舞台是"两份快照"而不是"抓屏"**：旧行若还有在播的动作/口型，PC 抓到的是一张**静态图**，我们重画的是**还在动的旧对象**（`prevStageChars` 继续按当前时间画）。理论差异，实测几乎看不出。
6. **`@trans` 里的 `msgoff` 被忽略**：PC 转场期间可以把消息窗一起淡掉（`trans.msgoff`，数据出现 30 次），并且 `envUpdate` 开头就 `tag_msgoff()`（`envenv.nut:641-644`）。我们的 `msgoff` 只体现在"这一行没文字 ⇒ 不画窗"（`StageRenderer.kt:788-790`），**转场期间上一句的文字一直挂在窗里**。`pm01_01|*start row 845` 就是这种（`msgoff:1` + blacktrans 3000）。
7. **场景切换的淡入淡出缺失**（同 §2-⑤）：PC `main()` 进场景 `systemTransition({time=transtime=500})`（`envplayer.nut:5647-5650`），回想/跳转 1000（`:5718-5720`），`exitGame` 30 帧黑幕（`:2324-2342`）；我们全没有，`resetStage()` 是**硬切**（`StageRenderer.kt:2979-2986`）。`transtime` 是读档数据字段（`saveData.transtime`，默认 500）。

### ③ 需要什么证据才能定

- **黑 vs 白**：PC 跑到 `pm00_01` 结尾那处 `bgcolor:-1` 的 blacktrans 抓 1 帧；或看 `ARGB2RGBA` 的原生实现（脚本里没有定义）。这条**必须实测**，不要靠 `0xFFFFFFFF=白` 的推理直接改。
- **`tr` 修正后的回归面**：需要"逐行 `@trans` vs 屏幕差分"的实测样本（`pm01_01` tx=48 前后各 1 s 录屏），确认 PC 那里确实是 300 ms 渐变而不是硬切。有它才能安全地把 `tr` 的取用条件从"换图"改成"`@trans` 有效"。
- **`vague` 的实际软度**：`setOpacityMap` 是原生实现，`vague=64`/`300` 的软边宽度只能靠截图量（`map18` 转场做两帧 A/B）。

---

## 4. AUTO / SKIP

### 4.1 PC 的状态机（三张表先钉死）

| 概念 | 字段 / 公式 | 出处 |
|---|---|---|
| 运行态 | `playStatus`：0=停 / 1=AUTO / 2=SKIP | `envplayer.nut:6728-6776` |
| 判定 | `isSkip() = !isSystemSkipDisable() && (skipMode==2 \|\| forceSkip==2 \|\| forceSkip==1&&curReaded \|\| clickSkipEnabled&&playStatus==2&&canSkip())`；`isAuto() = !isSkip() && playStatus==1` | `:3201-3209` |
| 可跳性 | `canSkip() = curReaded \|\| allSkip` | `:3168-3171` |
| 显示态 | `playMode` 0/1/2/3（3=全跳）→ `onPlayMode` 切 `pm_autoskip` 徽标 | `:3123-3166` |
| 自动等待 | `autoWait = (1-autoSpeed)*2000`；SKIP 用 `actSkipSpeed = skipSpeed`（默认 0.0） | `:3228`、`3269`、`3372-3383` |
| 每行等待 | `waitKey`：`time = autoWait*actSkipSpeed`，`<=0` 按 1 ms；AUTO 段**先等语音**再等 `time` | `:4752-4816`（尤其 `4752-4764`、`4771-4803`） |
| 停止条件 | `cancelSkipFlag`（默认 2）＋配置位 `skipStopSel(4)/Eve(8)/Mov(16)/Eye(32)/Scn(64)`；`cancelAutoFlag`（默认 0）＋`autoStopSel(4)` | `:2538-2539`、`3234-3261`、`3095-3116` |
| 碰到未读就停 | 每显示完一条：`if (!canSkip()) cancelPlayMode(2)` | `:6054-6057` |
| 跳过时清消息窗 | 进 `playMode` 2/3 时 `msg.doClear()` | `:3145-3156` |
| 跳过时无转场 | `beginEnvTrans`：`skipMode==2` → `stopTransition()`（snap） | `:7158-7181` |
| 长按开 AUTO | `longAutoKey=ENTERKEY`、`LONGAUTO_DELAY=30` | `:2582-2584`、`:6949-6964` |
| 左键点掉等待 | AUTO 等待里 `click` 一命中就 break（= 立刻翻行，AUTO 不停） | `:4793-4800` |
| 停止键 | `autoCancelKey = autoKey\|cancelKey`（`:2633`）、`skipCancelKey = skipKey\|cancelKey`（`:2628`） | 同上 |
| 键位 | `autoKey=2048`（V 键 = Y 位）、`skipKey=256(E/Ctrl=R)`、`forceUnreadSkipKey=512(Q=L)`、`cancelKey=2(B)` | `override.nut:155-157`、`spec.nut:1-3` |

### ① 已对齐

1. **`autoWait` 公式与默认值**：`(1-autoSpeed)*2000`（`envplayer.nut:3228`），我们 `autoWaitMs = round((1-autoSpeed)*2000)` 且 `coerceIn(0,2000)`（`MainActivity.kt:3844`），默认 0.4 → 1200 ms（`:101`）。**并且与 PC 一样是"恒定值、与文字长度无关"** —— 这点很容易误判：PC 的每字时间只决定"打字多久"，`autoWait` 是打完后的**固定停留**；只有 CONFIG 预览动画才把它当 `textTime+100+autoWait` 相加（`system.nut:928-935`）。
2. **"停留从打完字开始算"**：PC 先退出打字循环（`envplayer.nut:4986`）再 `waitKey`（`:5010-5042`），计时在 `waitKey` 入口（`:4759`）。我们 EX441 已改成从 `revealed()` 起算（`MainActivity.kt:2095-2099`），`scheduleAuto` 只"上膛"（`:2104-2109`）。对齐。
3. **AUTO 中点一下 = 立刻翻行、AUTO 不退出**：PC `:4793-4800`（click 只 break 等待，`playStatus` 不变）；我们 `tap()` → `next()`，`autoMode` 不动（`MainActivity.kt:3548-3553`、`3620-3626`）。对齐。
4. **"碰到未读就停 SKIP"**：PC `sceneMain` 末尾 `cancelPlayMode(2)`（`envplayer.nut:6054`）；我们 `if (skipMode && !autoMode && !curIsRead && !skipAll) skipMode=false`（`MainActivity.kt:2084-2090`）。形状对齐（数值受 §2-②F 影响）。
5. **进游戏复位 AUTO/SKIP**：PC `clearStatus()` 清 `autoMode/playStatus/skipMode/forceSkip`（`envplayer.nut:3608-3615`，`clear()` 调，`:3628`）；我们 `exitTitleForGame` 显式清（`MainActivity.kt:4391-4394`）。对齐（EX441 修过）。
6. **面板/选项停 SKIP**：PC `cancelPlayMode(4)`（选择支，`:5851`）、`isSystemSkipDisable()=msgMode||curSceneSelect`（`:3196-3199`）；我们 `waitingChoice` 时 `autoRunnable` 直接 return（`:2082`）。对齐。

### ② 不一致 / 存疑

1. **SKIP 的速度（C）**：
   - PC：`actSkipSpeed = isSkip() ? skipSpeed : 1.0`（`envplayer.nut:3372-3383`）；`skipSpeed` 来自配置（`getConfig("skipSpeed", 0.0)`，`:3269`；配置键确实存在，见 `Android/assets/config/backup.psb.m.json` 的 `"skipSpeed": [5]`）。默认 **0** ⇒ 每字 `diffTime = chStep*0 = 0`（`:4908`）、动画 `effectSpeed = drawSpeed*0 = 0`（`:3379-3380）⇒ 文字**瞬显**、动效**瞬完**；`waitKey` 在 SKIP 下第一轮就 cancel（`:4807-4811`）⇒ **等效每帧一行**（60 行/秒）。
   - 我们：`skipMode` 是纯布尔（`MainActivity.kt:116`、`:990`），每行固定 `80L`（`:2098`），而且 `if (!renderer.revealed())` **先等打字机打完**（`:2095`；`revealed()` 见 `StageRenderer.kt:232-237`，`body.length*msPerChar`）。默认 20 ms/字、一行 30 字 ⇒ **每行 ~600+80 ms**，比 PC 慢 **约 8~40 倍**。
   - 同理 PC 的"SKIP 时无转场"（`envplayer.nut:7158-7181`）与"清消息窗"（`:3145-3156`）我们都没有：SKIP 时 `tr` 照样播（一行 1000 ms 的转场会把 80 ms 的翻行拖住）。
2. **`skipMode` 配置（既读/全部）没接线**：PC `allSkip = getConfig("skipMode",0)!=0`（`envplayer.nut:3233`），CONFIG 的 `toggle_SkipMode` **取反显示、存原值**（`override.nut:2509-2512`；我们滑条/开关已按这个实现，`StageRenderer.kt:4118-4157`）。
   我们 `skipAll` 只在启动时由调试 extra 置位：`skipAll = intent?.getIntExtra("skipall",0)==1`（`MainActivity.kt:1314`）。**CONFIG 里那个开关拨了不影响 SKIP 行为**（它只写进存档 config，见 `saveCfg()` `:4104-4108`、`GameSave.kt:143`）⇒ "全部跳过"在触屏上**没有可达入口**。
3. **AUTO 不等语音（D）**：PC `wvoice = voiceWaitMode==0 || …`（`envplayer.nut:4836`），默认 `voiceWaitMode=0`（`:3231`）⇒ `waitKey` 的 AUTO 分支先 `for(...; voice.getAllPlaying() && isAuto(); ...)`（`:4775-4782`）**等到语音播完**再起 `autoWait`。
   我们 `autoRunnable` 只看 `renderer.revealed()`（`:2095`），没有"语音还在播"的判据；`AudioPlayer.playVoice` 也不暴露播放状态（`AudioPlayer.kt:146-152` 只返回时长）⇒ 长语音会被 `autoWait` 提前打断（默认 1200 ms 后翻行，语音还在响）。
4. **系统菜单与 AUTO/SKIP 并发（E）**：PC 打开系统菜单是**阻塞**命令（`_checkCommand` → `func(key)` → `cmdSysMenu` → `openSysMenu` 循环，`envplayer.nut:7000-7065`、`7378-7407`），期间 `env.pauseMus()`（`:7047`）、`enterMsgMode()`（`:7048`，含 `pauseMotion(true)` `:3050`）；关掉才 `restartMus()`（`:7063`）。ADV 完全停住。
   我们 `renderer.openSysMenu()` 只是状态位（`MainActivity.kt:3416-3419`），`autoRunnable` 不知道菜单开着 ⇒ **AUTO 开着打开系统菜单/存档面板，剧情会在菜单后面继续翻行**（BGM/语音也跟着切）。
5. **`rule`/`vague` 与 SKIP 的交互**：PC 在 SKIP 时直接 `stopTransition`，遮罩不会出现；我们 SKIP 时遮罩照走（同 C-3）。
6. **AUTO/SKIP 的视觉标识**：PC 用 `pm_autoskip.psb` 的 E-mote 徽标（`override.nut:165-167`、`infobase` priority 19、`playMode` 0/1/2/3 切状态，`envplayer.nut:3123-3166`）。我们用顶栏两个按钮的 alpha（`:989-990`）+ 3 秒自动隐藏（`:2113-2115`）。不是 bug，但验收截图对不上。

### ③ 需要什么证据才能定

- **`skipSpeed` 的默认值**：`backup.psb.m.json` 只存"类型码"（`"skipSpeed": [5]`），**没有默认值**。要钉死"默认 0"，需要一份 PC 首次启动生成的 config（`title0.savedata` 或 `save/0000` 的 config 段），或 PC 实机量"SKIP 行/秒"（≈60 行/s 就是 0）。
- **`voiceWaitMode` 的默认值**：同上，需要 PC 实机（AUTO 放一句长语音，看是否等语音结束才翻行）。
- **SKIP 停止点**：F 项改完后，用"读档 → SKIP → 停在哪一行"与 PC 同一存档对照，才能确认 `+2` 与 `+1` 哪个对。

---

## 5. 音频（BGM / SE / 语音 / 循环 / 淡入淡出）

### 5.1 PC 的机制

| 项 | PC 出处 | 语义 |
|---|---|---|
| BGM 播放 | `world.nut:1621-1645` | **仅当 filename/loop/volume 变了才重播**（`:1624` 的 `change` + `:1637`）；`music.play(filename, loop?-1:0, volume, start, {pan,fade,pitch}, time)` |
| BGM 停止/更新 | `world.nut:1662-1682` | `replay.state==0` → `stop(time)`；`state==1` → `play(...)`；`update.state==1/2` → `restart/pause`（`:1684-1701`） |
| 换曲时长 | `world.nut:1665` | `time = trans.time * actSkipSpeed`（来自对象自己的 trans，数据里 0 或 1000/4000 等） |
| 换"场景组"的 BGM | `application.nut:760-767` | `scene.stopbgm`（默认 true）→ `this.stopBGM()`：「进入一个 scene 组」时停 BGM，不是每个场景 |
| 系统菜单的 BGM | `envplayer.nut:7047` → `world.nut:1782-1793` | `sysPause(all=false)`：**名为 `bgm` 的那一轨不暂停**，其它 music 对象才暂停；`restartMus()` 恢复（`:1795-1803`） |
| 语音播放 | `envplayer.nut:2033-2100` | 先 `voice.stop(VOICESTOPFADE)`（**100 ms**，`:1127`）再播；音量 `getVoiceVolume(name)*100`；带 `vols/labels` 时开 `_working` 口型线程（`:780-881`） |
| 语音闪避 | `envplayer.nut:2137-2165` | `onVoiceStart/Stop` 把 BGM 压到 `voiceBgmVolume`、SE 组压到 `voiceSeVolume`（受 `bgmDown/seDown` 控制，`:2001-2005`） |
| 语音与推进 | `envplayer.nut:4903-4906`、`5099-5106` | 先播语音再 `msg.write`；行末 `voiceCut\|\|isSkip` → `stopAllVoice()`，否则只 `stopVoiceTarget()`（**不清语音**，等下一条语音自然淡出） |
| SE（一次性） | `world.nut:1849-1863` + 数据 `["new","se","se"] + {name:"se",replay:{filename,time:0,…}}` | 对象创建即播一次；`skipFlag` 时跳过（`:1833`） |
| SE（循环） | 数据 `lse/loopse` + `EnvSoundObject` | `loop:1` 常驻；`replay.state=0` 停、`=1` 播 |
| SE 音量 | 数据每条 replay 自带 `volume:30/50/70/80` | 逐条不同，不是全局音量 |

### ① 已对齐

1. **BGM 只在"换曲"时切，`state=0` 是真停**：`bake_script.js:206-214` 已按 `world.nut:1684-1701` 区分（`replay.state` 才是开关，`update.state` 的 0 是空操作），我们 `show()` 里 `bgmStop` → `stopBgm()`，`bgm != curBgm` 才 `decodeAndPlayBgm`（`MainActivity.kt:3756-3765`）。**全链路对齐**（含"同一首重复出现不重启"）。
2. **换场景不停 BGM、进游戏停 BGM**：PC 见 5.1（`clearInfo` 不停 / `Application.main` 的 stopbgm）；我们 `loadScene` 不动 BGM（`:1985-2015`），`startGameNew` 里 `curBgm=""; stopBgm(); stopVoice()`（`:3509`）。对齐。
3. **系统菜单不停主 BGM**：PC `sysPause(all=false)` 不暂停名为 `bgm` 的那轨；我们 sysmenu 打开路径（`:3416-3419`）不碰音频。对齐（动机不同但结果相同）。
4. **循环点**：PC `music.play(filename, -1, …, start=null)` ⇒ 整轨循环（数据 `start` 恒 null）；我们用 `crossfadeLoopInPlace` 做 8 ms 首尾交叉后整轨循环（`AudioPlayer.kt:175-184`）。对齐。
5. **新行开始就停上一条语音**：PC 靠 `playVoice` 开头的 `voice.stop(100)`（`:2039`）；我们 `if (v.isEmpty()) stopVoice()`（`:3776-3778`）+ `playVoice` 内部先 `stopVoice()`（`AudioPlayer.kt:147`）。**"有语音的行"这条对齐**（"无语音的行"见 ②-5）。

### ② 不一致 / 存疑

1. **一次性 SE 全丢（A-1）**。数据写法：
   ```
   ["envupdate","update",[["new","se","se"],{"name":"se","replay":{"filename":"PMSE_E001","start":null,"time":0,"volume":50}}]]
   ```
   （`pm01_01.txt.scn.m.json` row 310）。`stage.js:146-153` 只把 `["new",name,cls]` 建对象、普通对象走 `applyParam`（`stage.js:82-104`，只认 name/class/showmode/redraw/trans/action），**`replay` 被忽略**；`bake_script.js` 的 `se` 只来自 `st.se`（`stage.js:121-126`，只收 `bgm/se/lse/lse2` 且带 replay 的**数组**条目）。
   全库统计：**324 条** `{name:"se", replay:{filename:PMSE_*}}`，其中 0 条进 JSON；烘出行里 `se` 字段 **7,579 条全部是 `lse:`/`lse2:` 前缀**（`se:` 前缀 0 条）⇒ **剧情音效（开门/脚步/提示）在 Android 上完全不响**。
2. **循环 SE 全按一次性播，而且"停"的事件也会发声（A-2）**。`stage.js:126` 是 `st.se.push(k+":"+p.replay.filename)`，**不看 `replay.state`**；数据里 `lse` 绝大多数是 `state:0`（=停）：`lse` 播放 **298** 条、停止 **7,169** 条；`lse2` 播放 8 / 停止 414。我们 `show()` 里 `seArr` 一律 `substringAfter(':')` → `decodeAndPlaySe`（`MainActivity.kt:3766-3772`）→ `AudioPlayer.playSe` 一次性播放（`AudioPlayer.kt:163-168`）⇒ 环境音**不循环**（响一遍就没），而且在 PC 要停环境音的时刻我们会**再放一遍**同一个音。
3. **解码延迟把音频整体后移**：`pool.execute` 里解码（`MainActivity.kt:3764`、`3770`、`3786`），ATRAC9 解码几百 ms（`decodeAndPlayBgm` 注释 `:6865-6870` 也承认）。PC 是内存里直接播。⇒ 换场景 BGM 晚 100~500 ms 起，语音同理。属性能差异，但会体现在验收里。
4. **语音与文字的相对时序**：PC 先 `playVoice`（同步、立即出声）再 `msg.write`（开始打字）；我们相反且语音异步 ⇒ **第一个字比语音早**。修法：先起播/先解码再 `setLine`，但会牺牲翻行速度。
5. **"下一条没有语音时"是否停语音**：PC 只有 `playVoice` 时才 `stop`（`envplayer.nut:2039`）；下一条**没有** `voice` 时既不 `playVoice` 也不 `stopAllVoice`（行末只 `stopVoiceTarget`，`:5105`）⇒ **PC 的语音会跨行继续播**。我们 `if (v.isEmpty()) stopVoice()`（`MainActivity.kt:3776-3778`）⇒ 一翻行就断。这是**有意的取舍**（触屏更符合直觉），但要写进文档。
6. **没有语音闪避（duck）**：PC `onVoiceStart` 把 BGM 乘 `bgmDownLevel`（`envplayer.nut:2003`）。`AudioPlayer` 只有三个总线音量（`AudioPlayer.kt:48-62`），不随语音起停改 BGM ⇒ "语音被 BGM 盖住"时会很明显。
7. **BGM 逐条音量被忽略**：数据 `replay.volume` 恒 50（少数 30/70/80），PC 会作用到这一轨（`world.nut:1639` 第 3 参数）。我们只用配置 `bgmVolume`（`AudioPlayer.kt:57`）。影响小（全是 50）。
8. **BGM 淡入淡出与 PC 不同**：
   - PC 换曲：「B»music.play(…, time=trans.time)`（`world.nut:1665`）⇒ 按数据里的 0/1000/4000 交叉；
   - 我们：`playBgm` 里先 `stopBgm()`（`AudioPlayer.kt:197`）→ `fadeOutAndRelease` 默认 40 ms（`:106`），**新曲没有淡入** ⇒ 急停+硬起；
   - PC 停曲：`stop(time)` 的时间同样来自 `trans.time`（`:1665`、`:1675`），数据里有 4000 ms 的淡出（`pm00_01` 的 `PM_BGM001`）；我们 `MainActivity.kt:3759` 走 `AudioPlayer.stopBgm()`（默认时长几十 ms）⇒ **本该 4 秒淡出的地方几十 ms 就掐了**。
9. **SE 的 `skipFlag`**：PC 类 `se` 有 `skipFlag:1`（`classlist.scn.m.json`：`{"name":"se","skipFlag":1,"track":5,"type":"sound"}`），SKIP 时不播（`world.nut:1833`）。我们 `MainActivity.kt:3766-3772` 无条件播。

### ③ 需要什么证据才能定

- **一次性 SE 的期望**：PC 在 `pm01_01` 开头（`PMSE_E001` 那条）的录音/录屏，确认是"一声短音效"还是别的。目前只能从数据（`new se` + `time:0` + 缺省 loop）推断。
- **`lse` 停止事件的正确表现**：PC 录屏（含环境音起、停），确认 `state=0` 是"立刻静音"还是"淡出"（`EnvSoundObject.stop(time)` 的 time 恒 0 ⇒ 硬停，但 `MultiSound.stop` 是原生，未验证）。
- **BGM 淡出时长**：PC 换曲/停曲的 `trans.time` 在数据里有；需确认 `music.play(…, time)` 的 `time` 真被当成淡入淡出（`SimpleSound` 原生），而不是被忽略。量一段 PC 录屏"旧曲消失用了多久"即可。

---

## 6. 后台 / 恢复（打字机 / AUTO / 环）

### ① 已对齐

1. **`onPause` 落盘**：PC 在场景结束/系统存档时写 `save/0000`（`application.nut:773-776`、`:844-848`）；我们在 `onPause` 里写位置 + BGM + flags + 自动存档（`MainActivity.kt:6962-6968`）——比 PC 更保险。
2. **`onDestroy` 收音频**：`bgmSeq.incrementAndGet()` + `stopAll()`（`:6970-6981`），避免解码回来的 `playBgm` 打到已销毁的 Activity。

### ② 不一致 / 存疑

1. **PC 是帧驱动，时间只在画帧时前进**：`EnvPlayer.suspend()` 每帧 `mainTick += ::getDiffTick()*1000/60`（`envplayer.nut:2402-2409`），所有等待/转场/打字都以 `this.getCurrentTick()` 为基准 ⇒ **窗口不在前台、没人 suspend 时这些计时全部冻结**。
   我们全用 `SystemClock.uptimeMillis()`（`StageRenderer.kt:175`、`220`、`236`、`753`；`MainActivity.kt:2077`、`2096`）⇒ 切后台 30 s 回来：打字机**已"打完"**；AUTO `autoRevT0` 是后台时记的 ⇒ **立刻翻行**；`btT/transMs` 已走完（这个反而无害）；口型 `lipStart` 同样过期。是否需要"重置"取决于产品意图：PC 是"恢复即冻结在离开那一刻"，我们是"恢复即快进到按墙钟应有的位置"。
2. **AUTO 在后台继续推进剧情（H）**：`autoRunnable` 用 `Handler.postDelayed`（`MainActivity.kt:2100`、`2109`），`onPause` 后主线程仍会投递消息（进程未被冻结/未进 Doze 时）⇒ **AUTO/SKIP 开着切后台，剧情会一直翻行**（同时 `pool` 还在解码播放 BGM/语音）。这是本轮最值得先修的后台问题（修法：`onPause` 里 `ui.removeCallbacks(autoRunnable)` + 恢复时 `scheduleAuto()`；或给 `autoRunnable` 加 `isResumed` 判据）。
3. **音频不停**：`onPause` 没有 `stopBgm/stopVoice`，也没有 AudioFocus 请求（`AudioPlayer.kt:79-82` 只设 usage/contentType）⇒ 切到别的应用后 BGM 继续响。PC 侧由系统/窗口决定（脚本里没有 pause 钩子，`pauseMus` 只用于菜单）。
4. **消息窗"环"的相位**：PC 的 `key_wait` 是 MSGWIN 里一条常驻嵌套 motion，窗从无到有才建实例（`envplayer.nut:538-558`），`wait` 变量只切 `waiton` 的 0/1 两帧；我们 `waitEpoch` 只在"窗从无到有"时记（`StageRenderer.kt:198-205`，注释已写明依据）。**但 `waitEpoch` 也是 `uptimeMillis`** ⇒ 后台回来相位会跳（PC 不会）。属 (1) 的子项。

### ③ 需要什么证据才能定

- **PC 真正的后台行为**：PC 最小化 30 s 再恢复并录屏，看"打字机是否继续/是否瞬间完成"。这决定我们是否要给 `revealed()` 换成"仅在 resumed 才累加"的时钟。
- **产品意图**：是"像 PC 一样冻结"还是"暂停并保存"？这是设计决策，不是代码事实；建议默认按 PC（冻结），因为其余时序全是 PC 语义。

---

## 7. 附：可复算的核对口径（便于复核本报告）

1. **scene/text 计数**：`GUI/资源/scenario/*.scn.m.json` → `scenes[].label`、`scenes[].texts[]`（text tuple = `[name, disp, text, voice, flag, snapshot, nowaitTime]`，`envplayer.nut:61-121`）：183 scn / 716 scene / 23,057 texts。
   `texts[].flag` 全库只有 4 个值：192(20,141) / 200(1,946) / 208(847) / 216(123)。按 `convertSceneText`（`envplayer.nut:105-117`）解码：
   - **bit1(1, line) = 0 处** ⇒ 全部是 "page" 模式（`doText` 走 else 分支 `:4876-4906`）；
   - **bit2(2, add) = 0** ⇒ 每句都 `msg.clear()`；
   - **bit4(4, nowait) = 0** ⇒ 没有"不需要点击自动过"的句子，`nowaitTime` 全 0；
   - **bit8(8, event) = 2,069** ⇒ 事件行 = 自动存档 +（配置开时）停 SKIP（`envplayer.nut:4843-4860`、`6054`）；
   - **bit64(64, clear) = 23,057 全有**，但 `msgWinState=false`（数据里没有 `msgwin` 标签），`:5071-5096` 那段空转；
   - **bit128(indent) = 23,057 全有** ⇒ 全部 `indent=1`（首行缩进未实现，属文本排版）。
2. **baked 行字段**：`Android/assets/script/*.json` 的 `lines[]` 只可能出现：`i, t, s, v, bg, c, cg, tx, rule, vague, vols, vn, se, tr, bgm, gone, bgmStop, bt, emo, mv`（次数：t/s/v/bg/c/cg=23,082；tx=23,057；rule/vague=9,714；se=6,290；tr=1,724；bgm=808；gone=651；bgmStop=427；bt=368；emo=151；mv=25）⇒ **`wait` / `msgoff` 以外的命令全部不进运行时**，这就是 §3-②(1)、§7 各种"少一拍"的总根源。
3. **命令首词计数**（全库）：`bgm=27631 bg=23885 se=13124 envupdate=12026 lse=7361 ev=3259 visvalue=2618 ypos=2511 xpos=2365 new=2299 del=2035 leveloffset=1998 msgoff=649 lse2=418 wait=235 meswinload=179 zoomx=141 zoomy=141 camerax=119 cameray=118 bg2=107 stopaction=54 sysmovie=25 delayrun=13 fade=11 env=5 zpos=2 l=1 rotate=1 tag=1`。
   - `@wait` 235 处（PC `tag_wait` → `waitTime(time, true)`，`envplayer.nut:6401-6426`；**canSkip=true**，点击可跳过、AUTO 不跳）；
   - `@msgoff` 649 处 —— 但**紧跟其后的 505 条 TEXT 全部有字**，而 PC `doText` 对文本行无条件 `tag_msgon()`（`:4878`）⇒ 对我们无害（已验证）；
   - `@fade` 11 处、脚本里**没有 `tag_fade`**（`doTag` 会打 `不明タグ:fade`，`:4501`）⇒ 疑似死标签，见 §1-③。

---

## 8. 建议的修复顺序（按收益/风险）

1. **SE 两处（A）**：① `stage.js:146-153` 把 `{name:"se",replay:{filename}}` 收成一次性 SE 事件；② `stage.js:121-126` 按 `replay.state` 区分"播/停"，输出时带前缀；③ 运行时给 `AudioPlayer` 加一条循环 SE 轨（可复用 `BgmTrack` 思路），`state=0` 时淡出。**这一条改完，环境音才第一次"对"**。
2. **SKIP 速度（C）**：`skipMode` 时 `renderer.revealNow()` + 跳过 `tr`/`bt`（对齐 `envplayer.nut:7158-7181`）+ 把 `skipAll` 接到 CONFIG 的 `skipMode`（`saveCfg`/`applyConfigValue` 已有一半）。
3. **后台停表（H）**：`onPause` 里 `ui.removeCallbacks(autoRunnable)`，并给 `revealed()`/`autoRevT0` 换"仅在 resumed 才累加"的时钟（或 `onPause` 记已揭示比例、恢复时重置 `revealStart`）。
4. **AUTO 等语音（D）**：`AudioPlayer` 暴露 `isVoicePlaying()`，`autoRunnable` 在起 `autoRevT0` 之前加一道"语音未结束"的等待（等价 `envplayer.nut:4775-4782`）。
5. **系统菜单阻塞 AUTO（E）**：`autoRunnable` 加 `if (renderer.sysMenuOpen() || renderer.saveLoadOpen()) { postDelayed(150); return }`。
6. **`tr` 补全（B）**：把 `bake_script.js:189-192` 改成"以 `@trans.time` 为主、对象 trans 为下限"，并**同步收紧 `rule`**（§3-②(2)）；先做 §3-③ 的录屏回归。
7. **已读语义（F/G）**：按 PC 改成 `readed >= tx+2` + 场景末尾 `len+3`；改前先做 §2-③ 的存档对照。
8. 其余（blacktrans 颜色、`@wait`、场景切换淡入淡出、语音闪避、BGM 淡出时长）按验收优先级排。

---

## 9. 一条"最小验证清单"（改完任一项都用它复核）

| 改动 | 最小验证 | 期望（PC 口径） |
|---|---|---|
| SE 循环 | `pm01_01` 的 `*start` 之后前 60 秒听环境音 | 环境音**持续**；PC 停它的那一句之后**静音**（而不是再响一次） |
| SE 一次性 | 到 `pm01_01` row 310 附近（`PMSE_E001`） | 一声短音效，且 SKIP 时不响 |
| SKIP 速度 | 读一个已读场景，按"跳过"数 5 秒经过的行数 | ≈60 行/秒、无转场、消息窗空 |
| AUTO 等语音 | 找一句长语音（`vols` 很长），AUTO 看是否被打断 | 语音播完 + `autoWait` 才翻行 |
| 后台 | AUTO 开着 Home 30 s 回来 | 行号不变（PC 冻结语义） |
| 已读 | 读档到某场景第 N 句，看状态栏【已读】与 SKIP 停止点 | 与 PC 同一存档一致 |

（完）
