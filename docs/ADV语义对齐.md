# ADV 主线 × PC 语义对齐表（EX457 审计轮）

> **这份文档回答一件事**：ADV 主线（文本显示、消息窗状态机、推进与转场、AUTO/SKIP、已读、音频、画面构成）
> 现在和 PC 版**差在哪**、**哪些已经对上了**、**还剩哪些没定论、需要什么证据**。
> 每条结论都带证据：PC 侧 `脚本:行号`、我方 `Kotlin:行号`、或数据计数 / 实机日志。
>
> **证据基座**（本轮统一口径，可复算）：
> · PC 脚本 ``work/script_src/*.nut`（Squirrel 源码）｜原始剧本 ``GUI/资源/scenario/*.scn.m.json`（**183 文件 / 716 scene / 23,057 texts**）
> · 烘焙产物 ``Android/assets/script/*.json`（716 文件 / 23,082 行）｜烘焙器 ``Android/tools/bake_script.js` + ``Android/logic/stage.js`
> · 动线数据 ``Android/assets/motion/*.json`｜图像元数据 ``Android/assets/image_meta.json`
>
> **三份原始报告**（逐条三栏、约 1,400 行，本文是它们的汇总与结论）：
> [文本与消息窗](adv/01-text.md) · [推进/转场/音频](adv/02-flow.md) · [画面构成](adv/03-render.md)
>
> 最近更新：2026-11-19（EX457）

---

## 1. 一页结论：先修什么

| 优先级 | 问题 | 证据 | 影响面 |
|---|---|---|---|
| **P0** | **音频 SE 全线不对**：一次性 SE 324 条被烘焙丢掉（`stage.js:82-104/146-153` 只认 `["new",name,cls]`）；循环 SE 7,579 条全按一次性播，其中 **7,169+414 条其实是「停」事件**（`world.nut:1849-1863` 是 `loop:1` 常驻、`state=0` 才停） | 我方 `MainActivity.kt:3766-3772` → `AudioPlayer.playSe`（`AudioPlayer.kt:163-168`，无循环轨） | 环境音不循环；该停的地方反而响一遍 |
| **P0** | **高身材 CG / bg 被纵向压扁**：15 张图高度 ≠544（`pm_ev030a` **960×1188**、`pm_ev081a` 1020、`pmbg0327aa` 1145…），我们按 uv 整张铺 960×544 | 我方 `StageRenderer.kt:745-751`；PC = 1:1 + 舞台容器 clip（`envsystem.nut:43-51`） | 成段剧情形变（pm01_03#19-27、pm01_08#21-25…），最惨 2.18× |
| **P0** | **SKIP 慢 8~40×**：PC `actSkipSpeed=skipSpeed`（默认 **0.0**）⇒ 每字 `diffTime=chStep*0=0`、转场停、清消息窗、每帧一行 | PC `envplayer.nut:3269/3372-3383/4908/7158-7181/3145-3156`；我方固定 80ms/行且先等打字机（`MainActivity.kt:2098/2095`） | 快进几乎不可用 |
| P1 | **AUTO 不等语音**：PC `voiceWaitMode=0` 先 `for(voice.getAllPlaying() && isAuto())` 再起 `autoWait` | PC `envplayer.nut:4771-4782`；我方只看 `revealed()`（`MainActivity.kt:2082/2095-2099`） | 语音被下一句压掉 |
| P1 | **后台不停表**：计时全走 `SystemClock.uptimeMillis`，`onPause` 只存档 | PC 帧驱动 `mainTick += getDiffTick*1000/60`（`envplayer.nut:2402-2409`）；我方 `StageRenderer.kt:175/236`、`MainActivity.kt:2096` | 切后台回来"剧情自己走完" |
| P1 | **系统菜单不停 ADV**：PC `cmdSysMenu` 是阻塞命令（期间 `env.pauseMus` + enterMsgMode） | PC `envplayer.nut:7000-7065`；我方 `MainActivity.kt:3416-3419` 只是状态位 | AUTO 在菜单后继续翻行 |
| P1 | **第三行被丢**：`maxLines=floor(96/36)=2`，但第 3 行顶 502+24=526 仍在窗板内 | 我方 `StageRenderer.kt:1122-1126` | **16 条**文本（7 条是显式 3 段换行）静默丢行 |
| P1 | **行首禁则缺失**：PC 的 `BasicRender` 每次都注入 **68 个行頭禁則 + 19 个行末禁則** | PC `basicrender.nut:3-6,10-15`；我方 `wrapText`（`StageRenderer.kt:1297-1314`）零禁则 | 标点落在行首 |
| P1 | **indent 未实现**：全库 23,057 条 flag 全含 128 位 ⇒ `indent=+1` | PC `envplayer.nut:107,4910`；我方 Kotlin `grep indent` **0 次** | 首行缩进缺失 |
| P1 | **msgoff/msgon 未实现**：Kotlin 与 bake 都 0 处，窗显隐只按"有没有字"推断 | 数据里确有 `["msgoff"]`（pm00_01 第 6 行）；我方 `StageRenderer.kt:788` | 窗显隐时机与 PC 不同 |
| P1 | **已读偏一行**：PC `isReaded(tx)=getReaded>=tx+2` | PC `envplayer.nut:3405-3408`（`6042-6051` 显示前 setReaded(tx)、显示后 tx+1）；我方 `MainActivity.kt:3742-3751` | 最后读的一条仍算未读 |
| P1 | **blacktrans 形态可能整个错**：PC `btLayer` 优先级 **10000000** 全不透明，只淡"被盖住的旧抓屏" | PC `envsystem.nut:262-269/469-492`；我方三角 alpha（`StageRenderer.kt:752-760,812-815`） | 12 行 bt + 486 处数据观感 |
| P1 | **trans 只烘出 1,724/23,082 行**：5,066 行"有 `@trans` time>0 但 tr=0" ⇒ 硬切 | 烘焙 `bake_script.js:189-205`；数据 `stage.js:126/146` | 表情渐变/立绘位移全变瞬切 |
| P1 | **场景级淡入淡出缺失**：PC 进场景 500ms、跳转 1000ms、exitGame 30 帧黑幕 | PC `envplayer.nut:5647-5650/5718-5720/2324-2342`；我方 `MainActivity.kt:3628-3636`（硬切） | 换场观感硬 |
| P2 | `$R`(7 条)/`$E`(2 条) 未替换 | PC `text.nut:28-55` | 失败类弹窗显示字面 `$R` |
| P2 | 24px 正文实际是 **textfont32 缩 0.75**（PC 降序表取第一个 ≥ 请求值） | PC `fontinfo.nut:44-72` + `init.psb fontList=[32,24,16,12,8]` | advance 差 0.25px/字 ⇒ 折行偶尔差一个字 |
| P2 | **游戏内 HELP 与确认框次序反**：我们弹窗先画、HELP 后画（HELP 盖住 YESNO） | 我方 `StageRenderer.kt:806-810`；PC HELP=22 < ConfirmDialog=29（`override.nut:1794/2153/2934`、`confirmdialog.nut:4`） | 一行对调 |
| P2 | **装饰环那段代码是死的**：`normal` 的 layer[] 只有 12 层、**没有 ring1/ring2**（只有 `layerIndexMap` 留 1、2 号槽） | 我方 `StageRenderer.kt:1046-1051` 按 label 找环永不命中 ⇒ `drawMsgRings` 从不执行 | 环到底存不存在需 PC 连抓 60 帧定 |
| P2 | 长按开 AUTO（PC `longAutoKey`、`LONGAUTO_DELAY=30`）未实现；V 键同一位两义（停止时=开 AUTO、AUTO 中=开回想） | PC `envplayer.nut:2582-2584/6949-6964/6943-6947`、`override.nut:90-94` | 触屏缺入口 |

---

## 2. 已对齐（有硬证据，不必再查）

| # | 条目 | 证据 |
|---|---|---|
| 2.1 | 打字机 `chStep=(1-textSpeed)*50`；6 档量化 → 50/40/30/20/10/**0** ms | PC `envplayer.nut:3227/4908` + `override.nut:2365-2374/2528-2532` ↔ 我方 `MainActivity.kt:1899-1905`、`StageRenderer.kt:141-142` |
| 2.2 | 点击"整句瞬显"只作用本句（PC `textSkipMode=1`） | PC `envplayer.nut:4982` ↔ 我方 `revealAll`（`StageRenderer.kt:230`） |
| 2.3 | 文本区 **720×96 @(120,430)** 是**数据算出来的**（`message` 层 `coord[0,206]+zx45/zy6`，1 单位 16px） | `pm_main.json` ↔ `ui_meta.json` 逐像素一致 |
| 2.4 | 行高 36 / 正文 24px / 人名 16px；全角 advance **25**（不是 24）⇒ 每行 28 字 | `pm_main.motioninfo` |
| 2.5 | 正文色 `0xFFFDFCFC` / 人名 `0xFF6E6464`；PC `TEXT_SHADOW=false` ⇒ **无描边无阴影** | `pm_main.motioninfo`（与 `msgColor=-131844` 同数） |
| 2.6 | MSGWIN `show 22f / hide 11f`、`MSGFADETIME=500` 只当开关、`msgoff→hide` 播完不画、菜单开关收放窗 | PC ↔ 我方 `StageRenderer.kt:1000-1016/2875/2901` |
| 2.7 | `key_wait` 锚点 = 笔位 + **(12,13)**（`waiton` 的局部 coord）；相位跟窗不跟句 | PC `override.nut:14608` ↔ 我方 `StageRenderer.kt:1099-1114/1220-1257` |
| 2.8 | NAME 条 **83ms**（show 第 5 帧换 `nameon`）、显示条件 `name!=null&&!=""&&!=" "` | PC ↔ 我方 `StageRenderer.kt:1099-1114` |
| 2.9 | 点击推进语义：文字中途点击=整句、已显示完再点=下一行；AUTO 中点击立刻翻行但不退出 AUTO；碰未读停 SKIP | PC `envplayer.nut:4945-4994/5010-5042/4793-4800/6054` ↔ 我方 `MainActivity.kt:3548-3554/3620-3626/2084` |
| 2.10 | `autoWait=(1-autoSpeed)*2000`，**恒定、与字数无关**，从"打完字"起算 | PC `envplayer.nut:3228` ↔ 我方 `MainActivity.kt:3844` |
| 2.11 | 换场景不停 BGM；`state=0` 才真停；BGM 整轨 loop；系统菜单不停主 BGM | PC `envplayer.nut:3586-3606`、`world.nut:1639/1782-1793` ↔ 我方 `MainActivity.kt:1985-2015` |
| 2.12 | 图层顺序等价：PC 用 **类级 level**（event=4）+ **absoluteBase**（msgwin=1000001）+ **priority**（back 3 / base 5 / msgwin 11 / 面板 22 / 弹窗 29 / `btLayer` 10000000）三套机制 | 我方 `StageRenderer.kt:728-815` 流水线与之一一对应 |
| 2.13 | **相机双轨**：全局 camera + 每类 `cameraMode` 位掩码；stage(71) 有 bit4 无 bit8 ⇒ **bg 不随 zpos 缩放**、character(79) 有 bit8 ⇒ 真 camScale、event/layer(67/65) 两者皆无 ⇒ CG 1:1 | PC `world.nut:209-212/420-424` |
| 2.14 | **ADV 里根本不用相机**：109 scn / 77,654 对象里 `camerax/cameray/shiftx/afx/afy/resolution/absoluteBase` **一次都没出现** | 数据统计（`03-render.md` §2） |
| 2.15 | 文本区不是写死：`pm_main` 的 `message` 是 type=1 层 `coord[0,206], zx=45, zy=6` ⇒ 720×96，与 `ui_meta.json` 逐像素一致 ⇒ **行数上限 2 是数据事实**（与 2.3 同源） | 数据 |
| 2.16 | ADV 的 `bm` 只有 **17**（`MSGWIN/show` 白闪）与 **21**（`mes_ring1/2`）；`bm=19` 与 `color` 在 ADV **0 次** | 数据统计 ⇒ `bm19` 未解对 ADV 无影响 |
| 2.17 | ADV **没有** type=4 粒子（只有 pm_title/pm_skinship 有） | 数据统计 ⇒ `updateParticles` 不在 ADV 驱动是自洽的 |
| 2.18 | `storage`＋`label`（脚本里的竖线写法）与 `*start` 模型完备：183 scn 全部 `scenes[0].label=="*start"`，716 scene ↔ 716 JSON，next/select 目标 0 悬空 | 数据统计 |
| 2.19 | ADV 正文 **零标记**（`%` 只有真百分号、`%166;` 是 `&#166;` 残渣、《》是书名号）、**ruby 0 处** | 数据 23,057 条统计 ⇒ 这两块不必再投入 |

---

## 3. 待证清单（缺什么证据、怎么取）

| # | 问题 | 已知 | 需要什么证据 |
|---|---|---|---|
| 3.1 | 第 3 行要不要画 | `TEXT_IGNORE={over=true}` 倾向"不丢字"；16 条文本会受影响 | **一张 PC 帧**：pm01_01 那条 3 段换行文本，看第三行在不在 |
| 3.2 | `indent=1` 的几何含义 | 全库 100% 带 128 位 | 同一张 PC 帧量首行左缘与 120 的差（是缩进 1 字？） |
| 3.3 | 行首禁则行为（追い出し / ぶら下げ） | 68 行頭 + 19 行末字符集已解出 | PC 帧：选一行"标点该出现在行首"的文本看怎么处理 |
| 3.4 | 装饰环到底存不存在 | 数据 `normal.layer[]` 没有 ring1/ring2，代码是死的 | PC 停在台词上**连抓 60 帧**看有没有在转的环（`work/_pcfx` 的 f*.png + `ring.py` 现成） |
| 3.5 | blacktrans 是"硬切 hold"还是"淡到黑" | PC `btLayer` 全不透明、只淡旧抓屏 | PC 录屏 `pm01_01` 第 64 行 `bt:1000` 段 |
| 3.6 | `bgcolor:-1` 是不是**白**（`0xFF000000` 按位或 `-1` ⇒ `0xFFFFFFFF`） | 我方黑幕恒黑 | PC 抓 `pm00_01` 结尾 row53（time=4000）那处 |
| 3.7 | `%C` / `%NN` 真实语法 | ADV 无标记；弹窗有 %C×72、%80×1 | 断点 dump（0x410220 排版 / 0x49ca90 setText），或 PC 跑 YESNO_TITLE 量第三行字号 |
| 3.8 | 同层内"某帧没写 angle 是否沿用" | 数据里 keywait02..07 是 7 个独立层，层间没有继承 | 找别的对象里"先转再停"的层，看停下后角度是否保持 |
| 3.9 | `bm=19` 读法 | ADV 0 处；标题卡 A/B 已推翻 19→idx3（alpha MAE 2.384 < 乘算 3.095） | 断点 0x50A5C3/0x50A5DA 抓 {BLENDOP,DESTBLEND,SRCBLEND}（**对 ADV 无影响，可缓**） |
| 3.10 | 粒子 `range` | `prt.mask` bit5；本作两份粒子数据都不带这一位 | 无可见影响（**可缓**） |
| 3.11 | SE 循环的 `state` 语义细节 | `world.nut:1849-1863` 给了 loop/state 语义 | 实机确认一个环境音（如 pm01_01 里循环 SE）的启停点 |
| 3.12 | 24px 是否真是 textfont32×0.75 | `fontinfo.nut:44-72` 降序取第一个 ≥ | PC 量同一句的 advance（或抓字形边界） |

---

## 4. 修复排期建议

1. **P0 三条**（音频 SE / CG 压扁 / SKIP 速度）—— 都是"功能不可用"级别，建议下一轮一起做。
2. **P1 八条**（AUTO 等语音 / 后台 / 系统菜单阻塞 / 第三行 / 禁则 / indent / msgoff / 已读 / blacktrans / trans 烘焙 / 场景淡入）—— 按"改动面小 → 大"排：先 `HELP` 与弹窗次序（1 行）、`$R/$E`（几行）、已读偏一行（1 行），再动禁则/indent/第三行（排版层），最后动烘焙器的 `tr` 与 blacktrans（要重烘 716 个 json）。
3. **P2**（字形降表、装饰环、长按 AUTO、V 键双义）—— 等 3.4 / 3.12 的证据到位再动。

> 改动任何一条后，用 `docs/adv/02-flow.md` §9 的「最小验证清单」复核（SE 循环 / SE 一次性 / SKIP 速度 / AUTO 等语音 / 后台 / 已读各一条）。
