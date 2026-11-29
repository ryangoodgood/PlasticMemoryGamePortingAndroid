# ADV 语义与推进

> 由以下文档合并（原文见 git 历史）：
- ADV语义对齐.md
- adv/01-text.md
- adv/02-flow.md
- adv/03-render.md
- adv/05-ring-breakpoints.md

> 合并日期 2026-11-29；目录见 [README.md](../README.md)。

## 来源：ADV语义对齐.md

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
> [文本与消息窗](02-ADV语义与推进.md) · [推进/转场/音频](02-ADV语义与推进.md) · [画面构成](02-ADV语义与推进.md)
>
> 最近更新：2026-11-19（EX457）

---

## 1. 一页结论：先修什么

| 优先级 | 问题 | 证据 | 影响面 |
|---|---|---|---|
| **P0** | **音频 SE 全线不对** — **✅ 已修（EX458/459）** | `stage.js` 加 `pushAudio()` 统一「类型:名字」（停 = `lse!:名字`）+ 连续去重；运行侧 `AudioPlayer.playLoopSe/stopLoopSe`（幂等）。烘焙后 `se 270 / lse 288 / lse! 6961 / lse2 5 / lse2! 402`；实机日志 `lse play lse:PMSE_A005`。仍待补：`sound_info` 缺条目、`xpos/ypos` 的 MoveAction 平滑 | 一次性 SE 324 条被烘焙丢掉；循环 SE 当一次性播（其中 7,169+414 条是「停」） |
| **P0** | **高身材 CG/bg 被纵向压扁** — **✅ 已修（EX458/459）** | `drawStage1to1()` 按原始像素 1:1 画（`(960-w)/2 + xpos, ypos`），超出由舞台裁掉；平移量来自 `action.xpos/ypos`（`pm_ev030a` 带 `ypos:-300` ⇒ 正是「先看一部分再平移」），烘焙出 `bgxy`/`cgxy` | 15 张高度≠544（最惨 960×1188） |
| **P0** | **SKIP 慢 8~40×** — **✅ 已修（EX458/459）** | SKIP 走 `revealNow() → cutTransitions() → next()`（一帧一行），实测 12s 40 → 191/473 ≈12.5 行/秒；`skipAll` 接 `cfg.skipMode` | 固定 80ms/行且先等打字机 |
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


## 来源：adv/01-text.md

> 范围：打字机 / 文本排版 / 文本标记 / MSGWIN 状态机（含 key_wait、装饰环、NAME 条）/ 颜色描边
> 方法：只读。PC 侧读 `work/script_src/*.nut`（Squirrel 源码）+ `Android/assets/motion/pm_main.json`（PSB 解出）+ `Android/assets/*.json`（数据表）+ 183 个 `Android/assets/scenario/*.scn.m.json`（剧本原文）；我方读 `StageRenderer.kt` / `MainActivity.kt` / `MotionDoc.kt` / `Android/tools/bake_script.js`；参照图用 `_shots/`、`work/_pcfx/`、`work/_pcburst*/`。
> 每条结论都带 `文件:行号` 或数据片段，三栏标注：**①已对齐 / ②不一致·存疑 / ③需要什么证据**。

---

## 0. 结论速览

| # | 条目 | 判定 | 一句话 |
|---|---|---|---|
| 1 | chStep = (1-textSpeed)*50 | ① | 公式、6 档量化、逐字间隔都一致 |
| 2 | 速度档位 6 档 | ① | slider_limit(_,6) → 0/0.2/…/1.0 → 50/40/30/20/10/0 ms |
| 3 | 点击"整句瞬显" | ① | PC textSkipMode=1，我方 revealAll，都只作用本句 |
| 4 | revealAll vs revealed() | ①语义 / ②一处边界 | 前者=命令，后者=谓词；PC 对应 textSkipMode / do-while 退出 + currentWait |
| 5 | 行高 msgLineH=36、字号 24 | ① | 数据 lineHeight:36 / fontSize:24，与 ui_meta 同源 |
| 6 | 文本区 720×96 @(120,430) | ① | 由 coord[0,206] ± (zx45,zy6)*16/2 算出，见 §2.2 |
| 7 | 每行最大字数 | ① | 720/24 = 30 字/行 |
| 8 | 行数上限 | **②** | 我方 floor(96/36)=2；PC 的 TEXT_IGNORE={over=true} 口径下第 3 行很可能要画 —— 16 条文本会丢第三行 |
| 9 | 换行 / 反斜杠n | ① | 数据里 215 条是字面反斜杠+n（两字符），我方 replace 正确 |
| 10 | 引号/括号缩放 | ①（不存在） | 数据没有括号缩放标记，PC 也没有相关选项被本作启用 |
| 11 | 行首禁则（日文禁則） | **②** | PC 的 BasicRender **恒定**注入 68 个行頭禁則 + 19 个行末禁則；我方 wrapText 完全没有 |
| 12 | indent（首行缩进） | **②** | 全库 23,057 条 flag 全是 128 位 → indent=1；我方 Kotlin **零命中** |
| 13 | %C / %NN 等标记 | ①ADV / ②弹窗 | ADV 正文 23,057 条一个标记都没有；弹窗的 %C×72、%80×1 是观感还原，语法本身仍未证 |
| 14 | ruby 注音 | ①（不涉及） | 引擎有能力（rubysize/rubyoffset/findRubyFont），本作数据 0 处使用 |
| 15 | $S/$R/$E/$NS 替换 | ①弹窗 / ②$R、$E 未做 | text.nut:28-55；我方只做了 $S、%d |
| 16 | MSGWIN show/normal/hide | ① | msgon(time>0?show:normal)、msgoff(time>0?hide) 全对上 |
| 17 | msgoff 时序 | **②** | 我方 bake **完全丢弃** msgoff/msgon 命令，只按"有没有字"推断显隐 |
| 18 | MSGFADETIME=500 | ① | PC 只拿它当"要不要播 show/hide"的开关；动画长度由 22f/11f 决定 |
| 19 | key_wait 锚点 | ①数值 / ②层级 | 笔位+(12,13) 对；但 PC 是 setCoord 换掉实例层，不是逐帧跟踪 |
| 20 | key_wait 时机 | ① | waitKey → msgWait(mode) → setVariable("wait")；只由 waiton 参数 0/1 显隐驱动 |
| 21 | key_wait 相位 | ① | 嵌套实例随窗建立就连播（70f loop），我方 waitEpoch 同口径 |
| 22 | 装饰环 ring1/ring2 | **②我方这条代码是死的** | normal 的 layer[] 里没有 ring1/ring2，只有 layerIndexMap 留槽 ⇒ 按 label 找环永不命中 |
| 23 | NAME 条显示条件 | ① | name != null && != "" && != " "；我方 speaker.isNotEmpty()（少一个单空格） |
| 24 | NAME 条档位 | ①/② | namelength=mblen → NAMEWIN/normal 参数（0..11）；我方按码点数 coerceIn(3,11) |
| 25 | 文字颜色 | ① | msgColor=-131844 与 PSB motioninfo.message.color 是同一个数 |
| 26 | 描边/阴影 | ① | PC TEXT_SHADOW=false，正文 elm 无 shadow 字段 ⇒ 无描边；我方也不画 |
| 27 | 自动模式停留 | **②** | PC 是 max(语音结束, 打完字+autoWait)；我方是 语音结束 + autoWait（多等一段） |

---

## 1. 打字机

### ① 已对齐

**1.1 每字毫秒的口径** —— 引擎唯一的定义处：

```
envplayer.nut:3227   this.chStep = (1.0 - this.getConfig("textSpeed", 1.0)) * 50.0;
envplayer.nut:4908   local diffTime = this.chStep * this.actSkipSpeed;
envplayer.nut:3374   local _actSkipSpeed = this.isSkip() ? this.skipSpeed : 1.0;
```

（`system.nut:931` 是 CONFIG 页"示例文字"重算的一模一样的式子，两处并存不是笔误。）

我方：`StageRenderer.kt:141-142` 注释与 `MainActivity.kt:1899-1905`

```
val ts = cfg.optDouble("textSpeed", 0.6)
val ms = Math.round((1.0 - ts) * 50.0).coerceIn(0L, 50L)   // 20ms @0.6
renderer.setMsPerChar(ms)
```

✅ 同一条公式、同一个 0..50 区间、同样允许 0（= 整句瞬显）。

**1.2 速度档位 0..5（6 档）** —— 不是连续滑条，是 6 个量化点：

```
override.nut:2528-2532   if (_partstype == "sliderText") { parts.limitfunc <- "slider_limit_6state"; parts.diff <- 1.0 / 5; }
override.nut:2365-2374   function slider_limit(_val,_num){ local tmp = _val*(_num-1)+0.5; return tmp.tointeger()/(_num-1); }
                         function slider_limit_6state(_val){ return this.slider_limit(_val, 6.0); }
```

⇒ textSpeed ∈ {0, 0.2, 0.4, 0.6, 0.8, 1.0} ⇒ chStep ∈ {50,40,30,20,10,0} ms/字（+0.5 四舍五入到最近档，`override.nut:2367`）。

我方：`StageRenderer.kt:3834` 注释写的就是这 6 档；`MainActivity.kt:3833-3839` 的 setConfigValue("textSpeed") 直接 (1-v)*50，不再量化 —— 因为写进来的本来就是 6 档值（`GameSave.kt:142` 存 config 原值）。

**1.3 逐字显示的判据** —— 我方 `StageRenderer.kt:1116-1119`：

```
val shown = if (revealAll || msPerChar <= 0L) body else {
    val n = ((SystemClock.uptimeMillis() - revealStart) / msPerChar).toInt()
    body.take(n.coerceIn(0, body.length))
}
```

revealStart 每句重置（`:195`  revealStart = uptimeMillis(); revealAll = false），与 PC 每条文本重设 startTick（`envplayer.nut:4942`）同口径。

### ② 不一致 / 存疑

**1.4 revealAll 和 revealed() 的区别（任务点名）**

| | 定义 | 谁置真/怎么算 | PC 对应物 |
|---|---|---|---|
| revealAll | 一次性**命令**（`:136`） | 只由 revealNow()（`:230`）置真，即"玩家点了一下" | textSkipMode = 1（`envplayer.nut:4982`，skipToPage 时是 2） |
| revealed() | **谓词**「这句已经打完」（`:232-237`） | revealAll ‖ msPerChar<=0 ‖ now-revealStart >= body.length*msPerChar | 打字 do…while(dispnum<maxnum) 退出（`:4986`）+ currentWait |

两个已知边界差：

- 我方 body.length 把换行符也算一拍（换行也占 20 ms），PC 的 getRenderCount() 是**可见字数**（`motionpanel.nut:2360-2363`）⇒ 每条含显式换行的文本慢 1 拍（约 20 ms），可忽略但口径不同。
- PC 点一下不是置永久标志：textSync() 返回真 → textSkipMode=1 → 循环里 dispnum=maxnum（`:4948`），**下句自动归 0**（`:4989-4999`）。我方 revealAll 在 setLine 里清 —— 等价。

**1.5 跳过（skip）速度** —— PC skipSpeed 默认 0（`envplayer.nut:3269`）⇒ diffTime = chStep*0 = 0 ⇒ 跳过时**整句瞬时出**；且 textSkipMode 分支 dispnum=maxnum（`:4948`）也是瞬时。我方跳过是"每句 80 ms"（`MainActivity.kt:2098`  `val wait = if (skipMode) 80L else autoWaitMs`）⇒ 我方跳读比 PC 慢（12.5 句/秒 vs 每帧一句）。

**1.6 语音同步（voiceSync）** —— PC allTime = voiceSync ? vwait : -1（`envplayer.nut:4909`）后交给 msg.write(_text, diffTime, allTime, …)，即把整句时长拉伸到语音长度。默认 getConfig("voiceSync", 0) = 关（`:3229`），所以默认不影响；我方没有实现这条（只有单一速率）。

**1.7 自动模式的"停留"起点与总时长** —— 这条是真差：

```
envplayer.nut:4752  function waitKey( linemode = null, waitvoice = false )
envplayer.nut:4759      local time = this.autoWait * this.actSkipSpeed;
envplayer.nut:4766      local endTick = this.getCurrentTick() + time;     ← 先算死
envplayer.nut:4773      if (waitvoice) { … this.voice.getAllPlaying() … }  ← 再等语音
envplayer.nut:4787          local time = endTick - this.getCurrentTick();  ← 语音已消耗的时间要扣掉
```

⇒ PC 的翻页时刻 = **max(语音结束, 打字结束 + autoWait)**；语音比 autoWait 长时，语音一结束立刻翻。

我方 `MainActivity.kt:2082,2095-2099`：

```
if (exo != null || waitingChoice) { autoRevT0 = 0L; … return }   // 语音期间计时器不复位→清零
if (!renderer.revealed()) { autoRevT0 = 0L; … return }
if (autoRevT0 == 0L) autoRevT0 = now
if (now - autoRevT0 >= wait) { next(); }
```

⇒ 我方 = **语音结束 + autoWait**（叠加）。默认 autoWait=1200 ms、多数语音 >2 s，每句会多停约 1.2 s。

**1.8 textSkipMode = 2（跳整页）** 我方没有"页"概念（一句 = 一页），skipToPage 永远等价于 1。数据 flag 只有 192/200/208/216（bit0/bit1 全 0 ⇒ 每句都是独立"页"），所以**没有实际影响**。

### ③ 需要什么证据

- 1.7 的量级确认：一条 PC 带语音的台词，量"语音结束 → 下一句出现"的间隔（抓帧设施 `work/_pcfull` 已存在，挑一条语音较长的段落逐帧看翻页帧号）。若确认 ≤1 帧，则我方需把 autoRevT0 的起算改到 waitKey 入口（即 revealed() 那一刻）而不是语音结束。
- 1.5：`--es skip 1` 下每句 80 ms 的间隔是否要压到 0（PC 口径），需要 PC 侧 skip 实测帧率或一段录像。

---

## 2. 文本排版

### 2.1 字号/行高的唯一来源

```
pm_main.json → object.MSGWIN.motioninfo 里的两个 text 元素（FreeMote 导出，与 Android/assets/motion/pm_main.json 同文件）
  {"color":-131844,  "filter":"textFilter","fontSize":24,"lineHeight":36,"name":"message","shape":"message","type":"text"}
  {"color":-9542556, "filter":"nameFilter","fontSize":16,                 "name":"name",   "shape":"name",   "type":"text"}
```

这两条就是 MotionTextInfo 的 fontSize / lineHeight / color 来源（`motionpanel.nut:2022-2036`；缺省值 TEXT_SIZE=16、lineHeight=fontSize*1.5、TEXT_COLOR=0xFFFFFFFF 在 `motionpanel.nut:5751-5763`，数据把 24/36 显式写死，缺省不参与）。

我方：`StageRenderer.kt:159-160` bodySize=24 / nameSize=16；`:1088` `val lineH = ui.optInt("msgLineH", 36)`；`ui_meta.json` 里 msgSize:24 / msgLineH:36 / msg.info.lineHeight:36 / info.fontSize:24 —— **三处同一个数**。

### ① 已对齐

**2.1 msgLineH 是"行距(pitch)"而不是"行盒"**：

```
basicrender.nut:30-34
  this.setDefault({ fontsize = toint(size*scale),
                    rubysize = toint(rubysize*scale),
                    linespacing = toint((lineheight - size) * this._scale) });
```

⇒ 引擎把 lineHeight 当**行距**用，额外行间距 = 36−24 = 12。我方直接用 by + 1 + idx*36（`StageRenderer.kt:1126`）逐行推进 —— 与 pitch=36 完全等价。✅

**2.2 文本区矩形是算出来的（能反证整条坐标链）**

```
MSGWIN/normal.layer "message" : type=1(text), shape=2, content = {"coord":[0,206,0],"mask":98,"zx":45,"zy":6}
MSGWIN/normal.layer "name"    : type=1(text), shape=3, content = {"coord":[-302,130,0],"mask":98,"zx":14,"zy":1}
```

zx/zy 是"文本区宽/高 ÷ 16"（16 = 引擎基准字号 TEXT_SIZE），coord 是**区中心**（舞台中心 480,272）：

| 层 | zx*16 × zy*16 | 中心 | 左上 | ui_meta.json |
|---|---|---|---|---|
| message | 45*16=720 × 6*16=96 | (480+0, 272+206)=(480,478) | (120, 430) | msg {x:120,y:430,w:720,h:96} ✅ |
| name | 14*16=224 × 1*16=16 | (480−302, 272+130)=(178,402) | (66, 394) | nm {x:66,y:394,w:224,h:16} ✅ |

⇒ 我方 bx/by/bw/bh（`StageRenderer.kt:1089-1092`，读 ui_meta）与 PC 的 getMotionLayerShape(mplayer,"message").left/top（`override.nut:14628-14647`）**是同一个矩形**。

**2.3 每行最大字数 = 30**（720/24）。我方 wrapText(fontCodes, shown, bw)（`:1123`）逐字用 width 字段累加，而不是固定 24 px —— 与 PC 用真字距一致（字距口径见 `:1288-1295` 的 advOf）。

**2.4 换行处理**：数据侧 215 条是**字面反斜杠+n 两个字符**（不是真换行）：

```
扫描 183 个 scenario json，23,057 条 texts：
  含真换行             : 0 条
  含字面反斜杠+n(2字符) : 215 条（2 段 208 条 / 3 段 7 条）
  含控制字符(<0x20)     : 0 条
```

我方 `StageRenderer.kt:194` `body = text.replace("\n", "
")`，wrapText 在 `:1306` 按换行硬断。✅

**2.5 引号/括号缩放：本作不存在。** 数据里只有 4 处《》（书名号，见 §3.1），没有注音标记、没有全半角混排标记。

### ② 不一致 / 存疑

**2.6 行首禁则（日文禁則）完全没做 —— 本节最大一条**

PC 的每一次文本渲染都带着禁則表（不是我方以为的"可选"）：

```
basicrender.nut:3-6（源码里是 \x00NN 形式的 UTF-8 字节；解出来是）
  following(68 字，行頭禁則，不许出现在行首)：
    %),:;]}。，、．：；゛゜ヽヾゝゞ々’”）〕］｝〉》」』】°′″℃￠％‰　!.?・？！ー
    ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ
  leading(19 字，行末禁則，不许留在行尾)：
    反斜杠 $ ( [ { ‘ “ （ 〔 ［ ｛ 〈 《 「 『 【 ￥ ＄ ￡
  begin(10 字) = 「『（‘“〔［｛〈《    end(10 字) = 」』）’”〕］｝〉》
basicrender.nut:10-15（每个 BasicRender 构造都执行一次，**不可关**）
  ::TextRender.setOption({ following=…, leading=…, begin=…, end=… });
basicrender.nut:159-161（每个文本对象都走这条创建路径）
  function createRender(size, rubysize, lineheight, scale, baseScale) { return ::BasicRender(...); }
```

即：**连 ADV 正文都有行首/行末禁則**（可选的只是 word_break 那个 textOption，而 ADV 的 message 元素没写 textOption ⇒ TEXT_OPTION={}，`motionpanel.nut:5762`）。

我方：`StageRenderer.kt:1297-1314` wrapText 只有"宽度超了就断"，**没有任何禁則**；弹窗那条 wrapDialogText（`:2770-2793`）注释写着"简单禁则：行首不放 。，、」…（往前挪一个字）"，但**函数体里没有实现**（`:2779-2790` 就是纯逐字累加，注释是过期残留）。

影响面估算：全库 1,593 条需要折行（>30 字），断点落在 following 集上的比例按 6~8% 估，约 100+ 条会出现"行首是标点"。注意 following 里有 ASCII 的 % ) , : ; ] } 与 ! . ?，中文 。，、 同样在内（U+3002/U+FF0C/U+3001）。

**2.7 行数上限 / 溢出怎么办 —— 注释与数据方向相反**

PC 默认：

```
motionpanel.nut:5759-5761   TEXT_IGNORE = { over = true };
motionpanel.nut:2040-2048   if (ignore != null) foreach(name,value in ignore) this.textOption["ignore_"+name] <- value;
```

⇒ 默认 ignore_over = true。而 ignore_over* 一族在 BasicRender.setOption 里的用法（`basicrender.nut:110-127`）是"缩放适配时才置位"（fitMode&1 → ignore_overx），语义倾向是"**不要因为溢出就丢字**"。若如此，PC 会把超 96 px 的行也画出来（或裁在 shape 外）。

我方是硬裁：`StageRenderer.kt:1122` `val maxLines = maxOf(1, (bh / lineH).toInt())` = 2，`:1124-1126` `if (idx >= maxLines) break`。

数据侧会踩到这条的地方（按 30 字/行估算）：

```
行数分布：1 行 21,448 条 / 2 行 1,593 条 / 3 行 16 条
3 行样例（全在这 16 条里）：
  pm01_01  我心一阵跳 \n 从那里到隔壁公寓还有相当大的距离 \n 掉下去怎么办？   ← 7 条显式 3 段之一
  pm1-04   根据说明文，据说因为MAJOLMU是以前作为药草被使用的…（67 字）
  pm01_03  所谓弗郎贝，是指在使用平底锅烹饪时…（63 字）
```

几何上第 3 行**是放得下的**：行距 36 → 第 3 行顶 = 430+72 = 502，字高 24 → 底 526 ≤ 544（窗板 412..544，见 §4.4）。所以 floor(96/36)=2 这个算法本身就保守了一行，正确写法应是"最后一行顶 + 字高 ≤ 高"：3 行满足、4 行不满足。

**2.8 indent（首行缩进）没实现 —— 全库 100% 文本都带 indent=1**：

```
envplayer.nut:107   ret.indent <- flag & 128 ? (flag & 256 ? -1 : 1) : 0;
envplayer.nut:4910  this.msg.write(_text, diffTime, allTime, text.indent);
scan(183 json, 23,057 条): flag ∈ {192, 200, 208, 216} —— 全部含 128 位 ⇒ indent 全 = +1
```

（对得上 `docs/现状总览.md:360` "缩进启用 23,043 次 / 100% 恒开"。）

我方：在 `Android/src/app/src/main/java/com/plamemo/player/*.kt` 里 grep indent = **0 次**；bake 那边 `bake_script.js:159` 的 `t: t[2] || ""` 也没带 indent。⇒ 首行是否右移一个字（24 舞台 px ≈ 50 设备 px）、以及"缩进一级"是首行缩进还是整段悬挂，目前**完全缺失**。

**2.9 word_break 差异**：ADV 正文没开 word_break（数据没写 textOption）⇒ PC 逐字可断，与我方一致 ✅。弹窗那边数据显式开了（pm_dialog 的 textOption.word_break=true，见 `StageRenderer.kt:2702` 注释），我方弹窗逐字断 —— 只是"整词优先"没做，但注释自称做了（同 2.6 的过期注释）。

### ③ 需要什么证据

1. **禁則行为（追い出し vs ぶら下げ）**：TextRender::render 的排版实现已被上一轮定位到 0x410220（`docs/进度总览.md:2637` "impl = 0x40edb0 → 实际排版是 0x410220"），把 following/leading 两个字符串的 VA（0x69a8c8 一带，同文档 `:2640`）当数据流起点做一次静态追踪即可判定；或更省事：挑一条"第 30 字是句号"的台词，PC 抓帧看句号落在行尾还是被挤到下一行（`work/_pcfull` 现成）。
2. **第 3 行是否要画**：挑 pm01_01 的"我心一阵跳 … 掉下去怎么办？"（3 段显式换行，最短最好定位）抓一张 PC 帧即可定论。
3. **indent=1 的几何含义**：同一条 PC 帧里量首行左边缘与文本区左边缘（120）的像素差：=0 ⇒ 只是标点挤压预留；≈24 ⇒ 首行缩进一字；≈12 ⇒ 半字。我方 `_shots/ex441/mark_after.png` 实测首行白色像素最左列 = 244 设备 px ⇒ 244×960/2000 ≈ 117 舞台 px，说明**我方现在是 0 缩进**。

---

## 3. 文本标记（tag）

### 3.1 ADV 正文：数据里根本没有标记

```
扫描 183 个 scenario json 的 23,057 条 texts：
  百分号共 3 处，全是真百分号（"返还现金30%"、"100%是的"、"0.1%的可能性"）
  "%166;"×2（pm3-24 / pm5-02）：是汉化时 &#166; 被吃掉 "&#" 的残留，不是标记
  《》×4：书名号（《恋爱宝典》《皮克马里昂》《哈啊～快来快来》《海女》）
  控制字符 0；竖线 0；ruby 标记 0
```

⇒ **ADV 正文不需要任何标记解析**。PC 侧 textFilter 也是恒等函数（`envplayer.nut:4734-4737`  `return text;`），nameFilter 只做语音别名（`:4729-4732` → `application.nut:269-277 getVoiceAlias`；本作 `work/voice_info.psb.m.json` 里 alias 字段 0 处 ⇒ 恒等）。

### 3.2 弹窗 / 系统文本（%C、%NN、$S/$R/$E）

数据（`Android/assets/systemtext.json`，72 键）：

| 记号 | 次数 | 我方实现 |
|---|---|---|
| %C | 72（每条开头） | 剥掉开头两字符（`StageRenderer.kt:2414`）+ 当居中标记（splitAlignTag `:2743-2748`） |
| $S | 17 | `:2415` `t.replace("$S", sub)`，sub=dataName()（`:2442-2446`） |
| $R | 7 | **未处理**（会原样显示 $R） |
| $E | 2 | **未处理** |
| $NS | 0 | — |
| %80 | 1（YESNO_TITLE 第三行） | stripSizeTag 按 80% 字号画（`:2750-2768`） |
| %% | 1（DIALOG_NO_HDD_SPACE） | pcFormat 先折成字面 %（`:2406-2410`） |
| %d | 2 | pcFormat(s, num)（`:2408`） |

PC 的替换处只有一处：

```
text.nut:28-55   $E → format("%08x", error)；$S → dialog；$R → result；$NS → KB/MB（本作 0 处）
```

⚠ $R/$E 所在 9 条键全是"读/存失败"类（DIALOG_LOAD_FAILED / YESNO_SAVE_RETRY / TUS_* 等）。真机走到这些分支会显示字面 $R。**这是可以立刻补的缺口**。

**%C/%NN 的语法仍未证**（docs 里 EX430–EX434 已排除法走完：整个 .text 段没有任何与文本相关的 cmp 0x25，%C 也不在 printf 转换符区间）。当前 %C=居中 是观感还原（72/72 条都以它开头），%80=80% 字号 是用户口径。本轮没有新证据能推翻也没有新证据能坐实。

### ③ 需要什么证据

- 动态手段唯一：在 0x410220（排版）与 0x49ca90（setText）下断点 dump 传入字符串，看 %C 是否还在、%80 是否变成"控制字节+参数"。（上一轮已确认本机没有调试器，需要用户点头装 x64dbg，或用 PC 版跑到 YESNO_TITLE 逐帧量第三行字号。）
- $R/$E 的值域：`savesystem.nut:2643` 一带传 result 的地方可直接静态读出来（不需要 PC 运行）。

---

## 4. 消息窗状态机（MSGWIN）

### 4.1 PC 的四个显隐入口（全在 Squirrel 里，可逐行对）

```
envplayer.nut:538-558  msgon(time=0, wait=true):
     if (!currentShow) { currentShow=true; doClear(); updateTransparency(); updateMsg(); visible=true;
                         motion = time > 0 ? "show" : "normal";  playWait(motion) / play(motion) }
envplayer.nut:560-585  msgoff(time=0, wait=true):
     if (currentShow) { currentShow=false; updateTransparency(); updateMsg();
                        if (time>0) { wait ? (playWait("hide"); visible=false) : play("hide") }
                        else visible=false; }
envplayer.nut:2537     MSGFADETIME = 500;
envplayer.nut:6347-6394 tag_msgwin / tag_msgon / tag_msgoff:
     tag_msgon:  if(!msgWinState){ msgWinState=true; time=getint(elm,"time",MSGFADETIME); msgon(time) }
     tag_msgoff: if(msgWinState){ msgWinState=false; time=…; msgoff(time) }
envplayer.nut:3052-3076 enterMsgMode → msgoff(MSGFADETIME)；cancelMsgMode → msgon(MSGFADETIME)
```

关键：**time 不传给 play** —— 它只决定"播 show 还是 normal / 播 hide 还是立刻 visible=false"。动画长度由数据 `MSGWIN/show = 22 帧`、`MSGWIN/hide = 11 帧` 决定（pm_main.json → object.MSGWIN.motion.show.lastTime=22 / hide.lastTime=11）。

### ① 已对齐

**4.2 我方 show/normal/hide 三态与 PC 同构**（`StageRenderer.kt:1000-1016`）：

```
if (msgWinHideT0 != 0L) {                    // MSGWIN/hide 播完之前只画 hide，之后 return（不画）
    val hl = md.stateLastTime("MSGWIN","hide").let { if (it > 0f) it else 11f }
    if (he >= hl) return
    drawMotionParts("pm_main", md.parts("MSGWIN","hide",he,…), …); return
}
val st = if (showLen > 0f && el < showLen) "show" else "normal"
```

✅ 与 msgon(time>0→show) / msgoff(time>0→hide→之后 visible=false) 一一对应；11 帧、22 帧都从 stateLastTime 取（`:1001,1007`），不写死。

**4.3 "窗从无到有才播 show"** —— PC 是 if (!msgWinState) 一次性（`:6374`）；我方是 hadWindow = body.isNotEmpty() || speaker.isNotEmpty()（`:193,199`）：只有上一句没有窗口时才 winStart = now。✅ 同构。

**4.4 系统菜单开/关 → 窗收起/重现** —— PC enterMsgMode/cancelMsgMode（`:3052-3076`）↔ 我方 openSysMenu() 置 msgWinHideT0（`:2875`）、drawSysMenu() 关完清 0 并重设 winStart（`:2901-2902`）。✅

**4.5 key_wait 锚点** —— PC 只有两处调用，公式完全一样：

```
override.nut:14608 / 14670（updateWaitState / onMotionStop(MSGWIN/show)）
  _mot.setCoord(this.msgAreaLeft + _render.getRenderCurX(), this.msgAreaTop + _render.getRenderCurY());
override.nut:14640-14644
  msgAreaLeft/Top = getMotionLayerShape(_panel.mplayer, "message").left/top
```

⚠ setCoord 作用在 normal 里那个**名叫 key_wait 的实例层**（coord=[360,272]），它嵌套 MSGWIN/waiton，而 waiton 的 wait 层自带 coord=[12,13]：

```
pm_main.json → object.MSGWIN.motion.normal.layer["key_wait"].frameList[0].content
  {"coord":[360,272,0],"icon":"waiton","mask":524290,"src":"MSGWIN"}
pm_main.json → object.MSGWIN.motion.waiton.layer[0].frameList[1].content
  {"coord":[12,13,0],"icon":"key_wait","mask":524290,"motion":{"timeOffset":1},"src":"MSGWIN"}
```

⇒ 屏上位置 = 笔位 + (12,13)（setCoord 把 (360,272) 整个**替换**掉，不是叠加）。我方 `StageRenderer.kt:1220-1221,1255-1257`：

```
WAIT_OFF_X = 12f; WAIT_OFF_Y = 13f
val dx = caretX - 480f + WAIT_OFF_X;  val dy = caretY - 272f + WAIT_OFF_Y
```

✅ 数值正确（(480,272)+(360,272)+(12,13)=(852,557)，与 normal 里那个离屏实例一致；我方取 key_wait 状态时该状态原点就是舞台中心，所以 −480/−272 是对的）。

**4.6 key_wait 的时机** —— PC：waitKey() 一进门就 msgWait(linemode?1:2)（`envplayer.nut:4754-4757`），msgWait → setWait(mode, curReaded)（`:3037-3040`）→ setVariable("wait", currentWait)（`:665-670`）→ 数据 waiton 的 wait 参数（0..1）选帧：t=0 → opa:0（看不见）、t=1 → 可见且 timeOffset:1。

我方：revealed() 才画（`:1226`），判据 = 打字走完或点过。✅ 与 currentWait != 0 等价（`:1209-1210` 注释已写过这层）。并且我方 baseParts 里那个嵌套 key_wait 层因为不传 wait 参数，MotionDoc 取 ps.lo=0 → opa:0 ⇒ **不会双画**（`MotionDoc.kt:923-942`、`:1476-1500` 的参数→帧号映射）。

**4.7 key_wait 的相位** —— 数据 key_wait.lastTime=70, loopTime=0（循环），PC 的嵌套实例随窗建立就连播；wait 只切显隐、不重启动画。我方 waitEpoch 只在"窗从无到有"和"菜单关完重现"时重置（`:205`、`:2902`）。✅ 这正是 EX441 修的那条。

**4.8 NAME 条显示条件** —— PC：

```
envplayer.nut:479   this.setVariable("nameVisible", name != null && name != "" && name != " ");
override.nut:14579  同一判据 + this.setVariable("namelength", _len)  （_len = currentName.mblen()，:14584-14585）
pm_main.json        MSGWIN/show.layer["show"] = 嵌套实例：t=5 icon 从 "show_onoff"(NAMEWIN) 切到 "nameon"(MSGWIN)，
                    nameon 的参数是 nameVisible（0..1）⇒ 显隐是离散两帧，没有淡入
```

我方 `StageRenderer.kt:1099-1114`：speaker.isNotEmpty() 才画底板+名字，底板档位 speaker.codePointCount(...).coerceIn(3,11)（`:1102`），名字晚 83 ms 出现（winT(83)，`:1100` —— 对应 show 第 5 帧，数据确实在 t=5 才换 nameon）。✅ 主判据一致（差一个"名字是单个空格也算空"的边角）。

档位数据对得上：`pm_main.json → object.NAMEWIN.motion.normal.parameter = [{id:"namelength", rangeBegin:0, rangeEnd:11, division:11, discretization:1}]`，档位动作 normal3…normal11 里 name土台 的 coord 从 [-2,0]（3 字）漂到 [109,0]（11 字），nametag 恒 [38,-1] —— 与 `ui_meta.tiers` 里 3..11 两个部件、每升一档右移 14 px 的写法一致。

### ② 不一致 / 存疑

**4.9 msgoff / msgon 这条命令我方整条链路都没有**：

```
grep -c "msgoff" Android/src/app/src/main/java/com/plamemo/player/*.kt = 0
grep -c "msgoff|msgon" Android/tools/*.js = 0
```

数据侧确实有：`pm00_01.txt.scn.m.json` 第 6 行就是 ["msgoff"]（后面接 CG 黑场）。而 bake_script.js 只对 sysmovie / blacktrans / TEXT 三类做了特判（`:43-56`），msgoff 被当普通 CMD 跳过。

我方现在的显隐判据 = body.isNotEmpty() || speaker.isNotEmpty()（`StageRenderer.kt:788`）⇒ **PC 已经 msgoff 关窗、但上一句文本还在 body 里时，我方仍然把窗画着**。受影响的是"CG 演出中不带台词的段落"。

**4.10 key_wait 的"逐帧跟踪 vs 一次性 setCoord"** —— PC 只在 setWait（开始等待那一刻）和 MSGWIN/show 播完时设一次坐标（`override.nut:14591,14649`），打字过程中标记位置不更新（那时它通常还隐藏）。我方每帧重算 caret（`:1239-1242`）—— 结果一致（因为我方只在 revealed() 后才画），但有一个 1 px 级差异：caretY = by + li*lineH（`:1242`）没算 drawTextRun 那个 +1f（`:1126`）。噪声级，可顺手对齐。

**4.11 装饰环 ring1/ring2 —— 我方这段代码是死的（重要）**

数据事实（本轮新查；`Android/assets/motion/pm_main.json` 与 `work/_archive/probes/_e0/info/motion/pm_main.psb.m.json` 同为 262,777 B，同一份 FreeMote 输出）：

```
object.MSGWIN.motion.normal.layer[] 实际只有 12 层：
  meswin, テキストwin, fuchi_up_left, fuchi_down_left, fuchi_up_right, fuchi_down_right,
  triangle_left, triangle_right, name, message, key_wait, show      ← 没有 ring1 / ring2
但 object.MSGWIN.motion.normal.layerIndexMap 里有：
  {"meswin":0, "mes_ring1":1, "mes_ring2":2, "テキストwin":3, … , "key_wait":12, "show":13}
（hide 的 layerIndexMap 同样留了 mes_ring1:2 / mes_ring2:3 的空槽）
```

⇒ 两条环在**绘制顺序**上确实占 1、2 号位（底板 meswin 之后、文字板 テキストwin 之前），但图层实体在 mes_ring1 / mes_ring2 这两条**独立 motion** 里：

```
MSGWIN/mes_ring1: lastTime=696, loopTime=0, 1 层 "ring1", icon "0012", bm=21(加法)
   t=0 {angle 缺省=0}   t=348 {angle:180, coord:[1,1]}   t=695 {angle:360}   t=696 {结束}
MSGWIN/mes_ring2: lastTime=601, loopTime=0, 1 层 "ring2", icon "0013", bm=21
   t=0 {}   t=150 {angle:270}   t=300 {angle:180}   t=450 {angle:90}   t=600 {angle:0}
```

（两环转速不同：ring1 180°/348f≈0.517°/f 正向匀速；ring2 每 150 帧 −90° ⇒ 反向匀速。）

PC 侧**没有任何脚本播这两条 motion**：在 `work/script_src/*.nut` 里 grep mes_ring / waiton / nameon = **0 次**（它们完全由原生层的 type=3 嵌套机制驱动，Squirrel 只 setVariable）。PC 只 play("show")/play("normal")/play("hide")（`envplayer.nut:547,555,572,577`），所以**若原生层不自动播"未被子实例引用的 motion"，原版屏上就根本没有这两个环**。

我方 `StageRenderer.kt:1046-1051` 却在 baseParts 里找 label == "ring1"/"ring2" 的部件 —— baseParts 来自 normal/show，而这两条状态里**没有这两个 label** ⇒ ringParts 恒空 ⇒ drawMsgRings 从不执行（`:1077` 的 if (ringParts.isNotEmpty())）。同一段注释（`:1019` "normal 自带的两个装饰环（ring1@251,433 / ring2@439,588，opa=0.5）"）与数据**不符**。

顺带纠一条历史结论：`_shots/ex423/ring9_cmp.png` 被引用来当"PC 参照图里环整片盖在场景上"（`StageRenderer.kt:1183-1186` 注释），但那张图**上下两半都是我们自己的两版**（画面里有我方的 NAME 条与文字排版），不是 PC。PC 侧"圈"目前唯一确凿的抓帧是 `work/_pcfx/ring_zoom.png`（9 格序列）：那是**点击光圈**（随鼠标位置出现、扩张、消失），并且 `work/_pcfx/ringcount.py` 已把它定位到 pm_skinship.json 的 swipe_effect / touch_effect，与 MSGWIN 无关。

**4.12 NAME 文字画在哪一层 —— PC 里有两个候选文本层**

| 层 | 数据 | 算出位置 |
|---|---|---|
| MSGWIN/normal.layer["name"] | type=1, shape=3, coord[-302,130], zx14 zy1 | 224×16 @(66,394)（= ui_meta.nm） |
| NAMEWIN/normal{n}.layer["レイヤ1"] | type=1, coord[146,-1], zx10 zy1 | 160×16 @(约 144,394) |

PC 取哪个取决于 getText("name") 在哪个 panel 里先命中（`envplayer.nut:469-487 writeName` 只对命中的那个 setText）。我方固定按前者（ui_meta.nm，`StageRenderer.kt:1104-1112`），实测观感 OK，但"两个都画"的可能性没被排除。

### ③ 需要什么证据

- **4.9**：msgoff 的可见后果 —— 找一段"先 msgoff 再长时间 CG 演出"的剧情（pm00_01 第 6 行就是），PC 抓帧看窗是否消失；同时量 tag_msgoff → msgoff(500) 到窗完全消失的帧数（11 帧 ⇒ 183 ms）。
- **4.11**：唯一能定论的是 **PC 的 ADV 画面里到底有没有环**。抓帧设施已有（`work/_pcfx` 的 f*.png 序列 + ring.py 差分脚本），需要一次"停在台词上连抓 60 帧"的 PC 采集：若 60 帧里环角度在变 ⇒ 原生层确实自动播 mes_ring1/2，我方应把它们**插到 1、2 号槽位就地画**（layerIndexMap 已给出顺序）；若不变/不存在 ⇒ 应删掉 drawMsgRings 这条死路径并把注释改对。
- **4.12**：PC 帧量 NAME 条左边缘/宽度（224 vs 160），以及 3 字 vs 11 字时底板右移多少（数据是 111 px）。

---

## 5. 文本颜色 / 描边 / 阴影

### ① 已对齐

**5.1 取色来源** —— PC **不读 UI 表**，读"文本层元素自己的 color"：

```
envplayer.nut:419-461  _setDefaultColor(text, readed):
     color = readed ? getval(text.elm,"readedColor") : null
     if (color == null) color = getval(text.elm, "color")
     if (shadowcolor == null) shadowcolor = getval(text.elm, "shadowColor")
     text.setTextDefault({color=…, shadowcolor=…})
envplayer.nut:3361-3370 setMsgDefaultColor() → msg.setDefaultColor(readedTextColor && curReaded)
envplayer.nut:463-467  setDefaultColor(readed) → 对 "name" 与 "message" 各来一次
```

而这个 text.elm 就是 PSB motioninfo 里的 text 元素 —— **数值与我方 ui_meta.json 完全一致**：

| 元素 | PSB motioninfo | ui_meta.json | 解出来的 RGB |
|---|---|---|---|
| message | "color":-131844 | msgColor:-131844 | 0xFFFDFCFC → (253,252,252) 近白 |
| name | "color":-9542556 | nmColor:-9542556 | 0xFF6E6464 → (110,100,100) 深灰 |

我方 `StageRenderer.kt:1084-1085,1093-1095,1111`：

```
val mc = ui.optInt("msgColor", -131844); val nc = ui.optInt("nmColor", -9542556)
mr = ((mc shr 16) and 0xFF)/255f …   // 按 ARGB 直取
```

✅ 同一个数、同一种通道序（与 PC 一致：白字压深蓝窗板 / 深灰字压浅色名字板 —— 实拍 `_shots/ex441/mark_after.png`：窗板取样 RGB(47,57,79)、正文纯白）。

**5.2 readedColor**：ui_meta / motioninfo 的 message、name 元素**都没有 readedColor 字段** ⇒ _setDefaultColor 回落 color（`:435-438`）。所以我方"不区分已读/未读颜色"**与 PC 等价** ✅。

**5.3 描边/阴影：PC 也是关的**

```
motionpanel.nut:5752-5755  TEXT_SHADOW = false; TEXT_SHADOWCOLOR = 4278190080(0xFF000000); TEXT_SHADOWDIFF = 1;
motionpanel.nut:2028-2036  shadow/shadowcolor/shadowdiff 缺省取上面三个；message/name 元素没写 shadow ⇒ false
```

⇒ 无描边、无阴影。我方 drawTextRun（`:1325-1403`）只传 (r,g,b,a)，没有描边 pass ✅。**"加描边/阴影"不应作为对齐项**。

**5.4 对齐/居中**：ADV 正文**左对齐、不水平居中**（PC 的 message 层没有 align 选项，textOption 为空）。我方同样固定左端 bx（`:1126`）✅。弹窗那边才用 %C 居中（§3.2）。

### ② 不一致 / 存疑

**5.5 透明度**：PC 有 updateTransparency() → setVariable("transparency"/"opacity", config)（`envplayer.nut:395-399`）。数据侧 MSGWIN 的 motion 里没有名为 transparency/opacity 的参数（normal.parameter = []）⇒ 这两项在本作数据里**不生效**。我方也没实现 ✅（结论一致，原因不同：PC 是"设了没人用"，我方是"没设"）。

### ③ 需要什么证据

- 5.1 只剩一个未证点：PSB 的 color 是 ARGB 还是 ABGR。当前两种解释对 0xFFFDFCFC（近灰白）与 0xFF6E6464（近灰）**数值几乎不变**，截图分不出；要证需要一条"纯红/纯蓝"的文本元素（本作没有）⇒ **不必再证**。

---

## 6. 建议的落地顺序（按证据充分 + 影响面排序）

| 优先级 | 动作 | 依据 | 风险 |
|---|---|---|---|
| P0 | maxLines 由 floor(bh/lineH) 改成"最后一行顶+字高 ≤ bh"（96 → 3 行） | §2.7 的几何推导 + 16 条 3 行数据 | 只影响这 16 条；第 3 行底 526 仍在窗板内 |
| P0 | 补 $R / $E 替换（9 条失败类弹窗） | text.nut:28-55 + systemtext.json 计数 | 低 |
| P1 | 自动模式停留改成 max(语音结束, 打完+autoWait) | envplayer.nut:4759-4800（endTick 先算） | 中（会明显变快，需真机复验观感） |
| P1 | 行首禁則（至少 following 那 68 字） | basicrender.nut:3-6 | 中（断点位置会变；需 PC 帧验证追い出し还是ぶら下げ） |
| P1 | msgoff/msgon 进 bake（场景级窗开关） | envplayer.nut:6347-6394 + ["msgoff"] 数据 | 中（要改数据管线，bake 重跑） |
| P2 | 装饰环：先证明 PC 有没有，再决定"插到 1/2 号槽"或"删路径+改注释" | §4.11 | 高（现在是死代码，但注释在误导后续轮次） |
| P2 | indent=1 落地 | §2.8 | 中（要先知道几何含义） |
| P3 | 跳过速度 80 ms → 0 | §1.5 | 低 |

---

## 7. 本轮新增/更正的事实（可直接进文档）

1. **文本区矩形可由数据算出**：message 层 coord[0,206] + zx45/zy6 ⇒ 720×96 @(120,430)；name 层 coord[-302,130] + zx14/zy1 ⇒ 224×16 @(66,394)。与 ui_meta.json 逐位吻合（§2.2）。zx/zy = 区域尺寸 ÷ 16（引擎 TEXT_SIZE）。
2. **PC 有全量禁則表且不可关**：BasicRender.following/leading/begin/end 四个字符集已解出（68/19/10/10 字，basicrender.nut:3-6、:10-15）。
3. **normal 的 layer[] 里没有 ring1/ring2，只有 layerIndexMap 留了 1、2 号槽** ⇒ 我方"就地旋转 normal 自带环"的写法从未命中（§4.11）。mes_ring1=696f（0→180→360）、mes_ring2=601f（0→−90→−180→−270→−360），两者都 bm=21。
4. **waiton 的局部位移是 (12,13)，且 timeOffset=1** ⇒ key_wait 可见时从自己第 1 帧起算，屏上位置 = 笔位+(12,13)（§4.5）。
5. **MSGWIN/show 的第 5 帧才把名字板从 show_onoff 换成 nameon** ⇒ 我方 winT(83) 的 83 ms 有数据依据（§4.8）。
6. **数据量**：23,057 条 ADV 文本 / flag 只有 {192,200,208,216} / 最长 67 字 / 215 条含字面反斜杠+n / 0 处标记 / 0 处 ruby / 16 条需要 3 行（§2.7、§3.1）。
7. **PC 的"圈"参考图是误引**：_shots/ex423/ring9_cmp.png 两半都是我方画面；PC 侧真正有圈的抓帧（work/_pcfx/ring_zoom.png）是**点击光圈**，属于 pm_skinship 的 touch_effect（§4.11）。
8. **msgoff/msgon 在我方管线里完全不存在**（Kotlin 0 处、bake 0 处），窗的显隐完全由"有没有字"推断（§4.9）。


## 来源：adv/02-flow.md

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


## 来源：adv/03-render.md

> **范围**：ADV 主线一屏画面的**构图**语义（不覆盖文本推进、不覆盖 EXTRA/小屋的 UI 细节）。
> **口径**：每条都带证据 —— `脚本.nut:行号` / `数据片段` / `Kotlin:行号`；分三栏 **✅已对齐 / ⚠️不一致·存疑 / ❓待证**，并在每节末尾标"我们代码里在哪实现的"。
> **只读**：本轮没有改任何 Kotlin / docs / 数据；本文件是本轮唯一产物。
> **旁证**：`work/pc_side_report.md`（PC 侧只读探索，§6 情绪符号、§8 未解）、`docs/剧本命令与参数参考.md` §11.1（图层顺序）、`docs/未解决问题与工具位置.md` §1.1 #21/#22。

---

## 0. 一页结论

| # | 主题 | 结论 | 状态 |
|---|---|---|---|
| 1 | 图层顺序 | bg → 立绘 → 情绪符号 → CG → 消息窗 → 系统菜单/面板 → 弹窗；PC 用「类级 level + absoluteBase + priority」三层机制，我们用一条手写流水线，**顺序等价** | ✅（1 处细节：HELP 与弹窗相对次序反了） |
| 2 | 舞台 960×544 | PC `init.psb` 的 `SCWIDTH/SCHEIGHT` 与 ours 的 `uStage(960,544)` 一致 | ✅ |
| 3 | 立绘坐标/zoom | PC 公式 `sc = camScale(zpos)×(100/resolution)×(zoomx/100)`，在**烘焙期**算好；ours 完全照抄（`bake_script.js`） | ✅ |
| 4 | 相机（双轨） | PC 有全局 env.camera + 每类 `cameraMode` 位掩码；**剧本数据里 0 处相机动作**（只 zpos/zoomx/rotate），所以 ADV 不实现相机在语义上是安全的；但 `zoomx/zoomy` 的 SinAction 颤动（**70 个对象 / 140 个键对**）与 `rotate`（**3 个对象**）被丢了 | ⚠️ |
| 5 | bg 的 parallax | PC 的"视差"= 透视除法 + `zorder2/zorder` 补偿；bg **不入** z 缩放（bit8 缺），ours 恒 1:1 **语义相同** | ✅（未逐像素验证） |
| 6 | CG 960×544 全屏铺 | 55/57 张 CG 是 960×544；**另有 10 张 CG + 5 张 bg 高 583~1188**，ours 把整张 uv 拉进 960×544 ⇒ 纵向压扁；PC 是 1:1 居中 + 舞台裁剪 | ⚠️ **本轮新发现的实质差异** |
| 7 | 情绪符号（class=layer，emotion.mtn） | 触发条件 = `redraw.imageFile.file` 以 `.mtn` 结尾 + `showmode&1`；8 个 label，一次播完停住；ours 用 `emo.json` 逐帧采样 | ✅（两处口径待标定：0.75 vs 0.7556、flipy 原点） |
| 8 | type=4 粒子 | ADV 的 motion 包（pm_main/pm_dialog/pm_backlog/pm_help/pm_saveload/pm_select）**一个发射器都没有**；只有 pm_title（2）与 pm_skinship（6）有。ADV 分支不驱动粒子 = 自洽 | ✅ |
| 9 | 字形 | 图集选型、字号 24/16、行高 36、字距取 `width` 字段、颜色取 motioninfo —— 全部对齐；但 PC 的 `findFont` 实际会**用 textfont32 缩到 24**（反直觉），且我们**没有禁则（kinsoku）** | ⚠️ |
| 10 | 混合 | ADV 里只出现 `bm=17`（2 个对象、MSGWIN/show 的 0015）与 `bm=21`（18 处环）；**`bm=19` 与 `color` 在 ADV 出现 0 次** | ✅ |
| 11 | keywait 子层角度 | 数据里 7 个独立层（keywait02..07），`angle:179` 只写在第 7 层 t=30；**层与层之间没有继承**（`mask` 是"本帧写了哪些属性"位）。ours 逐帧读 `angle`（缺省 0）。真正没定的是"同层内缺字段要不要沿用上一帧" | ❓ |
| 12 | blacktrans | PC = `BackLayer(10000000)` 盖死 + 抓屏淡出 + 等 time + 撤黑；ours = 三角 alpha 淡入淡出 + 重画旧舞台。"淡到黑"vs"瞬黑 hold"两者观感差别大 | ❓ |

---

## 1. 图层顺序

### 1.1 PC 的层级从**三条**独立机制来（别只看其中一条）

**(a) 类级 `level`** —— `GUI/资源/scenario/classlist.scn.m.json`：

| 类 | `initProps.level` | `cameraMode` | 其它 |
|---|---|---|---|
| `stage`（bg） | 无 | 71 | zorderMove 1 / zorderZoom 0 |
| `character`（立绘） | 无 | 79 | zorderMove 1 / zorderZoom 1 |
| `emotion` | 无（但 `initProps.order = 3`、`parent = character`） | 79 | — |
| `event`（CG） | **4** | 67 | — |
| `effect` / `movie` | **5** | 65 / 67 | — |
| `layer`（剧本里的 emotion.mtn / layer=0/1） | 无 | 65 | — |
| `msgwin` | 无 | 80 | `absoluteBase=1000001`、`exclusive=1`、`resetProps.zoom=70` |

⇒ `event.level=4` > 默认层 ⇒ **CG 恒在立绘之上**；`msgwin.absoluteBase=1000001` ⇒ **消息窗恒最上**。
（同结论见 `docs/剧本命令与参数参考.md:722-736`，出处同为 classlist。）

**(b) 屏幕层的 `priority`**（引擎 LayerFolder 的 z 序）—— `work/script_src/envsystem.nut`：

| 层 | priority | 出处 |
|---|---|---|
| 转场时旧舞台 `transbase` | 1 | `envsystem.nut:347` |
| 抓屏 `transcapture` | 2 | `envsystem.nut:366` |
| 背景底色 `BackLayer` | 3 | `envsystem.nut:99` |
| 舞台容器 `base`（960×544，clip） | 5 | `envsystem.nut:101, 350` |
| 残影 `afterfolder` / `capture` | 9 / 10 | `envsystem.nut:195, 208` |
| 抓屏绘制 `transcaptured` | 10 | `envsystem.nut:370` |
| **消息窗** `MotionPanelLayer` | **11** | `envplayer.nut:161-164 getMsgPriority()=11` → `envplayer.nut:1254-1259` |
| `infobase` | 19 | `override.nut:160` |
| 系统菜单底 / 标题上层 | 21 | `override.nut:2219, 6489` |
| 面板（config/help/extra） | 22（标题上的 help 为 23） | `override.nut:1794, 2153, 2934, 6902` |
| 菜单面板 menupanel | 26 | `application.nut:337` |
| **确认框** `ConfirmDialog` | **29** | `confirmdialog.nut:4, 92-104` |
| 文本框 textbase | 32 | `application.nut:215` |
| loading | 100 | `motionpanel.nut:5577` |
| **blacktrans 黑幕** `btLayer` | **10000000** | `envsystem.nut:266` |

**(c) 同层内的 `order` / `zpos`**：立绘按 `order↑` 再 `zpos↑`，bg/CG 按 `zpos↓`（`bake_script.js:85-86, 151`）。

### 1.2 ours 的绘制顺序（唯一入口 `StageRenderer.drawFrameInner`）

| 步 | 画什么 | 行号 |
|---|---|---|
| 清屏（纯黑） | `glClearColor(0,0,0,1)` + `uStage=960×544` | `StageRenderer.kt:631-634` |
| ① 背景 | 旧图 `(1-bgT)` 垫底 → `bgFiles` 逐层 | `728-737` |
| ② 立绘 | 先 `goneChars`（退场），再 `chars` | `739-740` |
| ②' 情绪符号 | `drawEmos()`（class=layer，画在立绘之后） | `742` |
| ③ CG | 旧图 `(1-cgT)` → `cgFiles` | `744-751` |
| ③'' blacktrans 前半段 | 旧舞台整幅重画（盖住新画面） | `752-760` |
| ③' 整帧转场 | 旧舞台按 `globalAlpha=1-t` + 可选遮罩 | `762-786` |
| ④ 消息窗 | `drawMsgWin()`（无纹理时退化为色块） | `788-790` |
| ④' 系统菜单 | `drawSysMenu()` | `792` |
| ④'' CONFIG/HELP 叠在 ADV 上 | `drawTitlePanel()` | `795` |
| ④''' 从系统菜单开的 SAVE/LOAD | `drawScreen()` | `797-801` |
| ④'''' 游戏内确认框 | `drawDialog()` | `806-808` |
| ④''''' 游戏内 HELP（type=7 揭幕） | `drawAdvHelp()` | `810` |
| ③''' blacktrans 黑幕 | `drawSolid` 全屏三角 alpha | `812-815` |

### ✅ 已对齐

1. **bg → 立绘 → CG → 消息窗** 四段与 PC 的 `stage(level 默认) < character < event(4) < msgwin(absoluteBase)` 等价；类注释就是这么写的（`StageRenderer.kt:42-50`）。
2. 消息窗之上依次是系统菜单(21) → 面板(22/26) → 弹窗(29) → 黑幕(10000000)，与 `envsystem/override` 的 priority 单调递增一致（ours `788→792→795/797→806→812`）。
3. blacktrans 黑幕盖在消息窗之上 —— PC 的 `btLayer` 是 10000000 且挂在 base 内，同样盖住 msgwin(11)；`envenv.nut:659-693` 里 `msgoff=1` 与黑幕同时出现，ours `812-815` 在黑幕前不撤窗，口径一致。
4. 情绪符号画在立绘之后 —— 剧本里它挂 `class:"layer"`（`work/pc_side_report.md:272`），与立绘同为默认 level，靠"后创建/后插入"压在角色上；ours 固定画在 `chars` 之后，效果相同。

### ⚠️ 不一致 / 存疑

1. **游戏内 HELP 与确认框相对次序反了**：ours 先画 `drawDialog()`（`806-808`）再画 `drawAdvHelp()`（`810`）⇒ HELP 盖在 YESNO 之上；PC 是 HELP = 22、ConfirmDialog = 29 ⇒ **框在 HELP 之上**。
   影响面：只在"HELP 揭幕/收起期间又弹确认框"这一拍可见（用户路径：游戏内 CONFIG/HELP）。
2. **`goneChars` 是自造概念**：PC 没有"gone 列表"，退场立绘是同一对象继续跑自己的 `dispTrans/trans`（`classlist.scn.m.json` character.`trans.time=300`），且 `visvalue` 是 0→100 的动画。ours 用"上一行快照 + `(1-ease)` 淡出"近似（烘焙 `bake_script.js:147-151` 排序、`MainActivity.kt:3679-3696` 组 gone），**位置不跟随后续 xpos 动画**。
3. **`msgwin` 的 `resetProps.zoom=70` 我们没解释也没用**（`classlist.scn.m.json`）：`EnvMessage` 自己的 `getMsgScale()` 是 1.0（`envplayer.nut:166-169`），两者谁生效未查到。ours 按数据 1:1 画（`ui_meta.json → msg {120,430,720,96}`，与 `pm_main` 的 type=1 层 `coord[0,206] zx45 zy6` × 16px 完全吻合），**实测多轮截图对得上**，所以这个 70 大概率是别的语义；但没有证据。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| HELP(22) / 弹窗(29) 次序 | 一张 PC 截图：游戏内 HELP 揭幕中弹 YESNO | PC 实机跑到那一拍截屏；或反汇编 `MotionPanelLayer::setPriority` 的排序函数确认是升序 |
| 退场立绘的动画曲线 | PC 录屏逐帧：一个 `visvalue 0←100` 的退场立绘 | PC 录 60fps，量 alpha 曲线（线性 or ease） |
| `msgwin.zoom=70` | `EnvMessage` 构造函数实际传给 `MotionPanelLayer` 的 scale | Ghidra 断点 `MotionPanelLayer::setScale`，看调用者传的参数 |

---

## 2. 位置 / 缩放 / 舞台 / 相机 / CG

### 2.1 舞台 960×544

- PC：`GUI/资源/config/init.psb.m.json → root.constant = {SCWIDTH:960, SCHEIGHT:544, TARGET_SYSTEM:"VITA"}`；
  舞台容器 `EnvLayerFolder` 也把 `width=960, height=544` 写死（`envsystem.nut:26-27`）并按它做 clip（`43-51`）。
- ours：`GLES20.glUniform2f(uStage, 960f, 544f)`（`StageRenderer.kt:634`）；`EnvLayerFolder` 对应的就是 FBO 960×544（`onDrawFrame` 里 `fboOn` 分支，`598-616`）。

### 2.2 立绘落位与 zoom（PC 公式 → ours 烘焙）

PC 侧没有"像素矩形"，只有 `xpos/ypos/zpos/order/zoomx/afy/resolution`；落位由引擎矩阵算（`world.nut:268-425`）。
ours 在**烘焙期**按同一套公式一次性算成矩形（`Android/tools/bake_script.js`）：

```js
// bake_script.js:16
const camScale = d => { const den = -100 - d; return den === 0 ? 1 : (-100 / den); };
// bake_script.js:94-107
const s  = camScale(zof(o)) * (100 / res) * (zoom / 100);   // res=resolution 缺省 100
const sw = cutW * s, sh = fullH * s;
const bot = 272 + (ch - anchorY) * s + by * s;              // by = ypos，anchorY = afy（缺省 ch/2）
const dx  = 480 + bx * s - sw / 2;                          // bx = xpos
const dy  = bot - sh;
```

- `camScale(d) = -100/(-100-d)` 与 PC `getZorder() = cameraoffsetz / (cameraoffsetz + cameraz − (calczpos+offsetz)) × 100`（`world.nut:209-212`）+ `mtx.scale(zorder/100)`（`world.nut:420-424`）**逐项同源**；`cameraoffsetz=-100`（`envplayer.nut:1120`）。
- 实例：`pm01_01` 的 `ザック` `zpos=51.515…` ⇒ `camScale=0.660`，烘出来 `sw=232, sh=376`（`Android/assets/script/pm01_01.txt__start.json` 第 100 行 `["ザック_…","目_笑顔:口_笑顔",364,223,232,376,232,376,"ザック",0,500,349,0,[0,-15,0,-15,500,0]]`）。

### 2.3 相机：PC 是**双轨**，不是一条

**轨 A —— 全局 `env.camera`**（`world.nut:719-1075`）：`camerax/cameray/cameraz/camerazoom/camerarotate/zoomx/zoomy/zcenterx/zcentery/shiftx/shifty/cameraoffsetx/y/z`，默认全部 0 / 100（`world.nut:740-763`）。

**轨 B —— 每个图层的 `cameraMode` 位掩码**（`world.nut:268-425`，取值见 classlist）：

| 位 | 含义 | 代码 |
|---|---|---|
| 1 | 吃 `shiftx/shifty` + `zoomx/zoomy`（绕 zcenter 缩放） | `world.nut:292-301, 314-324` |
| 2 | 吃 `camerax/cameray`（+ `cameraox/oy`） | `world.nut:278-287, 331-390` |
| 4 | 走**透视**分支（`initPerspective` + `translate(...,z)`），并受 `cameraok` 可见性裁剪 | `world.nut:326-371` |
| 8 | 按 `zorder/100` 直接缩放（真·近大远小） | `world.nut:420-424` |
| 16 | 吃 `msglayoffx/offy`，且随消息窗显隐 | `world.nut:303-307, 437-440` |
| 32 | 吃地震 `qx/qy` | `world.nut:309-311` |
| 64 | `flipy`（Y 轴取反） | `world.nut:393-405` |

关键推论（**这是"bg 不动、角色动"的真正机制**）：

- `stage`=`71`=64|4|2|1（无 bit8）⇒ 透视把它推远后，又用 `mtx.scale(zorder2/zorder)` **抵消**（`world.nut:407-419`）⇒ **bg 不随 zpos 缩放**；
- `character`=`79`=64|8|4|2|1 ⇒ 那一步 `if (!(cameraMode & 8))` 不成立 ⇒ 净效果 = `1/z` = `camScale`；
- `event/layer`=`67/65` ⇒ 既无 bit4 也无 bit8 ⇒ **CG 与情绪符号是 1:1，不缩放**（与 `work/pc_side_report.md:273` 的实测一致）。

### 2.4 bg 的 parallax

- PC 没有独立"parallax 系数"：视差来自 `cameraMode` 的 z 通道 —— 远层在透视里被除以 z、近层不除，相机平移量于是被"分层"。`zpos` 只做 z（`bake_script.js:19` / `world.nut:211`）。
- ours：ADV 分支**完全不碰相机**，bg 恒 `0,0,960,544` 满铺（`StageRenderer.kt:732-737`）。因为剧本数据里根本没有相机动作（见下），这是**语义等价的省略**，不是 bug。

**数据侧的硬证据（本轮全库扫描 109 个 `.scn.m.json`、77,654 个带 class 的对象）**：

```
action 键只出现：zpos:71695  $lip:30743  xpos:26562  order:21823  ypos:3875
                visvalue:2077  leveloffset:965  zoomx:317  zoomy:317  flipx:87  rotate:3
```

> 细分：`zoomx` 317 处（**70 个是 SinAction 数组**、247 个是常数 100）、`zoomy` 317 处（同样 70 个数组）、`rotate` 3 处。

⇒ **camerax / cameray / cameraz / shiftx / zoomx(camera) / resolution / afx / afy / absoluteBase 一次都没出现**；`leveloffset` 全为空串（`docs/Android渲染与剧本执行内核.md:474` 已定为死字段）。
⇒ 相机在 ADV 里是**恒等变换**，我们不实现它是正确的。

**但 `zoomx/zoomy/rotate` 是有内容的**：

```json
["zoomx", [{"cycle":400,"delay":null,"handler":"SinAction","time":200,"vibration":10}]]
["zoomy", [{"cycle":400,"delay":null,"handler":"SinAction","time":200,"vibration":10}]]
```

`bake_script.js:96` 读的是 `Number(o.action.zoomx ?? 100)` —— 碰上对象是 `NaN` ⇒ `|| 100` ⇒ **恒 100**，这个"颤动"被丢掉了（`docs/Android交接.md:186` 已知项）；`rotate`（全库 3 处）**完全没人读**。

### 2.5 CG 的"960×544 全屏铺"

- ours：`drawTex(f, 0,0, 1,1, 0,0, 960,544, …)` —— **整张 uv 拉伸到 960×544**（`StageRenderer.kt:745-751`）。
- PC：event 层 1:1（cameraMode 67 无缩放位），图像按 `afy/afx`（缺省 center）居中，**舞台容器裁剪**到 960×544（`envsystem.nut:43-51`）。
- 数据（`Android/assets/image_meta.json`，`iw×ih` = 解出的原图尺寸）里有 **10 张 CG + 5 张 bg 高度 ≠ 544**：

```
pm_ev011a 960x909   pm_ev030a 960x1188  pm_ev037a/b 960x583  pm_ev042a 960x636
pm_ev061a..e 960x836（5 张）          pm_ev072a/b 960x879    pm_ev081a 960x1020
pmbg0007aa/ea 960x691  pmbg0109na 960x672  pmbg0327aa 960x1145
```

⇒ 这些图在 ours 上是**纵向压扁**的（最惨 `pm_ev030a` 1188/544 = 2.18×）。这不是"差一点"的量级，是明显的形变。
（对照：`pm_ev030a` 的场景对象无 `afy/ypos`，见 `pm01_08.txt.scn.m.json` 里 `{"action":[["leveloffset",""],["zpos",-60],null],"class":"event","name":"ev","redraw":{"imageFile":{"file":"pm_ev030a"}},"showmode":1}` —— 默认居中、只能裁。）

### ✅ 已对齐

1. 舞台 960×544（`StageRenderer.kt:634` / `init.psb.m.json`）。
2. 立绘落位 + `camScale(zpos) × 100/resolution × zoomx/100` 的合式（`bake_script.js:16, 94-107` ↔ `world.nut:209-212, 420-424`）。
3. `order↑ → zpos↑` 的立绘排序、`zpos↓` 的 bg/CG 排序（`bake_script.js:85-86, 151`）。
4. bg/CG 不随 zpos 缩放（PC 靠 cameraMode 缺 bit8；ours 干脆不缩）。
5. 55/57 张 960×544 的 CG、全部 960×544 的 bg：满铺 = 正确。

### ⚠️ 不一致 / 存疑

1. **高身材 CG / bg 被拉伸**（见 2.5）—— 影响 15 张图，覆盖 `pm01_03#19-27`、`pm01_08#21-25`、`pm2-19`、`pm3-10`、`pm3-24` 等成段剧情。
2. **`zoomx/zoomy` 的 SinAction 颤动被丢**（**70 个对象、140 个键对**；另有 247 个对象的 `zoomx` 是常数 100，烘成静态缩放没问题）：紧张/发抖演出变静。公式在 `action.nut:1699 SinAction`（`docs/lines元素格式与枚举.md:899`），振幅未取证。
3. **`rotate`（3 个对象）未实现**：立绘倾斜完全丢失。
4. 相机本身不实现（安全，但一旦哪天剧本补上 `camerax`，就是整屏对不上）。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| 高身材图该"裁"还是"缩" | 一张 PC 截图：`pm_ev030a`（1188 高）那一段 | PC 实机跑到 `pm01_08` 该行截屏，比对上/中/下哪一段可见 |
| SinAction 的振幅 | `vibration:10`、`cycle:400`、`time:200` 到像素的换算 | 反汇编 `VibrateAction/TrigonoAction`（`action.nut:1509, 1647, 1699` 是脚本壳，实现在 exe）；或 PC 逐帧量头部抖动幅度 |
| rotate 的单位 | `docs/Android渲染与剧本执行内核.md:129` 说"编辑器按度、引擎矩阵用弧度" | 3 处 rotate 的数值 + 一张 PC 截图反推 |

---

## 3. 表情 / emoji（class=layer 情绪符号 + type=4 粒子）

### 3.1 class=layer 的情绪符号（`emotion.mtn`）

**PC 触发条件（三层判据）**

1. 场景对象 `redraw.imageFile.file` 以 `.mtn` 结尾（不是图片，是 motion 包条目）→ `envenv.nut:434` 的 `ext == "mtn"` 走 MotionData 分支；
2. 该帧 `showmode & 1`（`world.nut:1435 this.visible = (elm.showmode & 1) != 0`）；
3. `class` 是 `layer`/`stage`（**不是** `event`）——`work/pc_side_report.md:272` 给了实物：

```json
{"action":[null,["zpos",-33.3333],["order",0],["ypos",180],["leveloffset",""],null],
 "class":"layer","name":"layer=0",
 "redraw":{"disp":2,"imageFile":{"file":"emotion.mtn","options":{"chara":"エモーション画像","motion":"PM_EM002"}},"posName":"手前"},
 "showmode":1}
```

全库 22 处，label 用量 PM_EM002×7 / 007×6 / 008×3 / 004×3 / 003×2 / 006×1（001、005 剧本 0 次）。

**ours 的实现链**

- 烘焙：`bake_script.js:73-80` —— `/.mtn$/i` ⇒ 收 `[options.motion, xpos, ypos]` 进 `emo` 数组；`MainActivity.kt:3697-3703` 转 `EmoSpec`。
- 运行：`StageRenderer.drawEmos()`（`856-916`）：
  - 帧号 = `(now - emoStart) * 60 / 1000`（`867`），超过 `last` 锁在最后一帧（`870-871`）；
  - 每层取"≤t 的最后一个关键帧"（`878-882`）；
  - 落点 `px = 480 + (x + cx − ox·zx)·0.75`、`py = 272 − (y + cy − oy·zy)·0.75`（`894-895`）；
  - `angle` 绕图标中心旋转（`899-906`）。
  - 数据：`Android/assets/emo.json`（`atlas=emotion.psb.m/tex-texture.webp 256×128`、`srcW=1280 srcH=720`、8 label、`icons` 8 个 `[left,top,w,h,ox,oy]`）。

### 3.2 type=4 粒子

- `MotionDoc.kt:242-264`：`type=4` = 粒子发射器；`prt.mask` 的 bit0..bit5 = `trigger/f/v/a/z/range`（`MotionDoc.kt:1296-1319`）。
- 全库扫描（按 JSON 解析 `type == 4` 的层，而不是正则）：**只有 `pm_title`（2 个发射器层 / 3 条 particleMotionList）与 `pm_skinship`（6 个 / 21 条）有粒子**；`pm_main / pm_dialog / pm_backlog / pm_help / pm_saveload / pm_select / pm_systemmenu` 全是 **0**。
- ours 的粒子只在 `steady()`（标题/菜单）里驱动：`updateParticles(...)` 唯一调用点 `StageRenderer.kt:14198`；ADV 分支 `drawFrameInner` 里没有任何粒子代码。⇒ **ADV 不画粒子与数据一致**。

### 3.3 立绘"表情"（差分 face）

- 数据：`c` 数组第 2 项 `"目_笑顔:口_笑顔"`（`pm01_01#100`），走 `drawChar → drawDiff`（`StageRenderer.kt:1462-1513, 1534-1548`），格子 = `diff.w+2 / diff.h+2`、列优先、源 +1（注释指 `basicpicture.nut:1805-1811`）。
- 口型替换：`lipFace()`（`1514-1531`）按 `vols` 三态换嘴型 —— 只在"本条语音的角色"或"场上只有一个角色"时生效（`1519`）。

### ✅ 已对齐

1. 触发条件（`.mtn` + showmode&1）与 ours 的烘焙判据一致。
2. 播放语义：60fps 帧号、播一次停住（`loopTime=-1`）、取 ≤t 的最后关键帧 —— 与 `work/pc_side_report.md:302-310` 的口径一致。
3. 落位基准 `(480+xpos, 272+ypos)` 与 `class=layer` 不吃 zpos 缩放（cameraMode 65 无 bit8）。
4. type=4 粒子不在 ADV 出现，ours 不在 ADV 画 —— 无差异面。
5. 立绘表情差分格子算法有脚本出处。

### ⚠️ 不一致 / 存疑

1. **`EMO_SCALE = 0.75` 的来源是"宽比"**：`960/1280 = 0.75`，但 `544/720 = 0.7556`（`emo.json: srcW=1280, srcH=720`）。均匀缩放取 0.75 会让 y 方向累计偏 4px（720×0.0056）。`work/pc_side_report.md:355` 把这条列为未解 #1（当时建议用"47×64 还是 35×48"的 bbox 判），我们现在选了 0.75 且**没留下 A/B 证据**。
2. **`y` 取反的依据是 `cameraMode & 64 = flipy`**（`world.nut:393-405`），但 PC 的 flip 是相对**相机空间**（`mtx.flipy()` 在 multiply 前后各一次），不是相对舞台中心 y=272。ours 用 `272 − y` 是"绕舞台中心翻"，两者只在相机无平移时等价。
3. `ox/oy` 的缺省：ours 取 `icon.originX/originY`（`889-890`，数据 `icon 0000 = [113,1,55,58,28,32]`），PC 的 `originX/originY` 语义是"图集格内的图形原点"，`pc_side_report.md:306` 支持，但没有逐像素验证。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| 0.75 还是 0.7556 | 一次 PC 截图量 bbox | `pm01_07 *start` 的 PM_EM002（报告给的 bbox 47×64）→ 量出 35×48 就是 0.75 |
| flipy 的原点 | PC 内一处 ypos≠0 的情绪符号截图 | 同上场景，量相对头部/相对舞台中心哪个对 |
| 情绪符号与立绘的 z 序 | 一张"符号在角色后面"的 PC 图 | 找一帧符号和头发重叠的截图 |

---

## 4. 字形（图集 / 字号 / 行高 / 字距 / 颜色 / 汉化）

### 4.1 图集选择：PC 的 `findFont` 是"取最大够用的"，不是"取最接近的"

- `init.psb.m.json → root.fontList = ["textfont32","textfont24","textfont16","textfont12","textfont8"]`（注意：**没有 textfont48**，48 只在资源目录里存在）。
- `init.nut:430-444`：有 `init.root.fontList` 就用它，否则退回 24/16/8 三档；`FontInfo.entryFont` 按**降序**插入（`fontinfo.nut:29-41`）。
- `FontInfo.findFont(size)`（`fontinfo.nut:44-72`）：遍历降序表，**第一个 `value[0] >= size` 就 break** ⇒ 请求 24 拿到的是 **32**。

⇒ 推论：PC 的 24px 正文是用 **textfont32 图集缩放 0.75** 画的，不是 textfont24。ours 用 `textfont24` **1:1**（`MainActivity.kt:182-189`；`StageRenderer.drawTextRun`）。

实测两套表的度量差（`Android/assets/font_meta.json`，格式 `[x,y,w,h,advance,a,b,page]`）：

| 字 | textfont24 | textfont32 |
|---|---|---|
| A | w19 h24 adv**20** | w25 h32 adv**27** |
| あ | w23 h24 adv**25** | w31 h32 adv**34** |
| 0 | w17 h24 adv**19** | w23 h32 adv**25** |

`27 × 0.75 = 20.25` vs `20` ⇒ 每字差 0.25px；30 字一行差 7.5px。**这正是"折行位置偶尔和 PC 差一个字"的候选原因**。

### 4.2 字号 / 行高 / 字距

- 字号与行高**来自数据**，不是猜的：`pm_main.json → motioninfo` 里
  `{"name":"name","shape":"name","fontSize":16}` / `{"name":"message","shape":"message","fontSize":24,"lineHeight":36}`；
  ours 对应 `StageRenderer.kt:158-160 bodySize=24 / nameSize=16` 与 `ui_meta.json msgLineH=36`（`1088` 读它）。
- PC 的换算：`BasicRender` 构造里 `fontsize = toint(size*scale)`、`linespacing = toint((lineheight − size)*scale)`（`basicrender.nut:30-34`），本例 `linespacing = 36−24 = 12`；面板 scale = `getMsgScale() = 1.0`（`envplayer.nut:166-169`）。
- 文本区矩形也来自数据（不是写死）：`pm_main` 的 `message` 是 **type=1 层**，`coord[0,206], zx=45, zy=6`，type=1 的 1 单位 = 16px（`MotionDoc.kt:1459`）⇒ **720×96**，中心 `(480+0, 272+206)=(480,478)` ⇒ 左上 `(120,430)`；`name` 层 `coord[-302,130], zx=14, zy=1` ⇒ 224×16 @ `(66,394)`。二者与 `ui_meta.json` 的 `msg{120,430,720,96}` / `nm{66,394,224,16}` **逐像素一致**。
  ⇒ 行数上限 `floor(96/36)=2`（`StageRenderer.kt:1122`），即**这句对话最多两行**，是数据事实。
- 字距：取字形表的 **`width`（advance）**，不是 `w`（墨迹宽）：`advOf()`（`1288-1295`）、`drawTextRun`（`1344, 1401`）。PC 侧同一字段来自引擎 `::TextRender`（脚本层只给 option，无逐字 API）——**结论靠数据自证**：`"A" w=19 width=20`、`"," w=7 width=8`、`"あ" w=23 width=25` 这种 `w≠width` 就是字距与墨迹分离的证据（`width` 才是笔位增量）。
- 中文/日文全角字在 24px 表的 advance = **25**（`あ/記/中/国` 全是 25）× `720/25 = 28.8` ⇒ **每行 28 字**；16px 表 = 17，12px 表 = 13。

### 4.3 颜色

- 正文 `color = -131844` = `0xFFFDFCFC`（rgb 253,252,252，近白）；人名 `-9542556` = `0xFF6E6464`（rgb 110,100,100，灰）。
  ours：`StageRenderer.kt:1084-1095` 把 ARGB 拆成 `mr/mg/mbl` 交给 `drawTextRun`，最终进 `uColor`（`drawGlyph:1757`）。
- **没有 shadowColor**：`pm_main` 的 `message/name` 两个 shape 都没有 `shadowColor` 键，而 PC 支持它（`envplayer.nut:419-461` 的 `readedColor/readedShadowColor/shadowColor`）。⇒ 我们不加阴影是**对的**。
- `readedColor` 也不存在 ⇒ "已读/未读不同色"这套在本作**没有**（PC 的 `_setDefaultColor` 会 fallback 到 `color`）。

### 4.4 中文替换（汉化）对 PC 语义的影响

数据口径（本轮实测 `Android/assets/script/*.json`，716 个场景 / 23,082 行）：

| 项 | 数量 | 影响 |
|---|---|---|
| 含汉字 | **22,228 行（96.3%）** | 字库必须覆盖简体；22p 版 `font_body.bin` 共 **10,788** 个码位（`font_meta.json` 六个字号都是 10,788），只缺「吖」「囧」（`docs/字库版本对比.md` §5.1） |
| 含**字面** `\n` | **215 行** | 汉化用 `\n` 当换行标记；ours `setLine` 里 `body = text.replace("\\n","\n")`（`StageRenderer.kt:194`）。若 PC 不这么解释，那 215 行会画出反斜杠+n —— 反证：PC 实机跑了这套数据 |
| 含内联标记 `%NN/%C/%L/%R/%;` | 2 行（正文） | 正文几乎不用；系统文本（`pm_dialog` 等）才是主战场，已有 `stripSizeTag/splitAlignTag`（`StageRenderer.kt:2743-2775`） |
| 全角 advance 25 ≠ 字号 24 | — | 折行按 25 算，一行 28 字；换成日文原文同理，所以**汉化本身不改变折行规则**，只改变每行字数 |

**汉化真正带来的语义缺口是两条**：

1. **没有禁则（kinsoku）**：PC 的 TextRender 有 `kinsoku_max` / `word_break` 选项（exe 选项名表，见 `docs/未解决问题与工具位置.md` #20；`pm_dialog` 的 text shape 明确写了 `"textOption":{"word_break":true}`）。ours 的 `wrapText()`（`1297-1314`）纯按宽度硬断，标点会落在行首。
2. **缺字回退到 `？`**：`drawTextRun`（`1336-1341`）缺字时退 `？` 或 `?`。

### ✅ 已对齐

1. 字号 24 / 16、行高 36，全部来自 `pm_main.motioninfo`，不是经验值。
2. 文本区 720×96 @ (120,430) 与 224×16 @ (66,394) 由 type=1 层 × 16px 推出，与 `ui_meta.json` 完全一致。
3. 字距取 `width` 字段（`w≠width` 有数据自证）。
4. 正文只有一种颜色、没有阴影、没有"已读变色"。
5. 字库 22p 版 = 游戏内实际运行的 `font_body.bin`（SHA-256 三处相同，`docs/字库版本对比.md` §0）。

### ⚠️ 不一致 / 存疑

1. **图集选型**：PC 的 `findFont` 会把 24px 文本落到 **textfont32** 上（缩放 0.75），ours 用 textfont24 1:1。视觉相似但 advance 差 0.25px/字。
2. **无禁则**：标点可以在行首；PC 有 `kinsoku_max`。
3. `drawTextRun` 的纵向基准用字形表第 6 字段 `a`（`-gl[5]`，`1349`）：24px 表全员 `a=-2`、16px `-1`、12px `0` ⇒ 24→2、16→1、12→0（大致是「字号每大 8px 多沉 1px」，但 12px 是 0 ⇒ **不是严格线性**）。这**不是** PC 的基线语义（PSB 里 `b=22=d−2` 更像基线），但效果是个常数偏移，所以只是"1~2px 的行内位置"问题。
4. `drawMsgWin` 的行起点 `by + 1f + idx*lineH`（`1126`）里那个 `+1` 与 `dyG` 叠加 = 每行共 +3px，PC 无从对照。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| textfont32 缩 24 是否成立 | 一张 PC 1:1 截图量一行墨迹宽 | PC 窗口设 960×544，量 28 个汉字的笔位总宽：700（25×28）还是 708？ |
| 禁则规则 | PC 的断行结果 | 取 20 行含标点的中长句，逐行比 PC/ours 的断点 |
| `a` 字段的真实语义 | `b=22` 是什么 | 反汇编 TextRender 的 BmpFont 解析（`work/_fc_fontA` 有全套 psb，可对照 FreeMote 的 BmpFont 规格） |

---

## 5. 混合 / blend

### 5.1 `bm` 在全库的实际分布（`Android/assets/motion/*.json`，正则 `"bm": N`）

```
pm_main.json          {"17":2, "21":18}      ← ADV 消息窗
pm_dialog.json        {"0":21}
pm_extra_memory.json  {"0":92}
pm_select.json        {"0":5}
pm_title.json         {"0":6, "17":28, "19":6}
pm_skinship.json      {"0":3, "17":21, "19":2}
其余（pm_saveload/pm_help/pm_backlog/pm_systemmenu/…）  无 bm
```

⇒ **ADV 里 `bm` 只有两种值**：`17`（加法）与 `21`（环）。`bm=19` 只在 `pm_title`(6) 与 `pm_skinship`(2)，**ADV 完全没有**。

`pm_main` 里 `bm` 的精确落点：

| 位置 | bm | icon | 语义 |
|---|---|---|---|
| `object.MSGWIN.motion.show.layer[1].frameList[0].content` | **17** | `0015` | 开窗那一下的白色加法层（`MSGWIN_org` 里同款 1 处） |
| `object.MSGWIN.motion.mes_ring1/2.layer[0].frameList[*].content` | **21** | `0012`/`0013` | 消息窗两条长循环装饰环（各 4/5 帧，共 18 处） |

### 5.2 `color` / MODULATE2X

- `pm_main.json` **没有任何 `color` 键**（本轮全树扫描：0 处）。
- `color` 只出现在 CONFIG / 四个 EXTRA 面板的 press/cursor（全库 132 帧，其中 110 个是 `color:-1` 纯白、22 个是 `0x666666FF/0x999999FF` tint）—— 注释里有完整统计：`StageRenderer.kt:14240-14245`。
- 语义：`bm` 的高 4 位 `0x10` = **MODULATE2X**，顶点色中性值 0x80，有效倍数 `2×c/255`（出处 `third_party/eluna/crates/eluna/src/emote.rs:3495-3504`，已在 `StageRenderer.kt:14248-14255` 引用）。ours 只对 CONFIG 行文字开这条（`isCfgRowOn()`，`14256-14261`），其它 `color:-1` 走 `bm=17` 加法（`blendFor()`，`14263-14271`）。
- ⇒ **对 ADV 无影响**（ADV 里没有 color 位）。

### 5.3 加法层（发光）在 ADV 的实际使用点

只有一处：**`MSGWIN/show` 的第 2 层（icon 0015、bm=17）**，即消息窗"滑上来"那一瞬间的白色高光，22 帧内消失。ours 通过 `blendFor → 17 → glBlendFunc(SRC_ALPHA, ONE)`（`14324`）实现，画在 `drawMsgWin` 的 `drawMotionParts` 里。

### ✅ 已对齐

1. `bm=17` → 加法（`StageRenderer.kt:14324`），与两次 A/B 吻合（注释 `14298-14299`）。
2. `bm=21` → 专门分支（`14306-14323`），有 `--ei bm21 0/1/2` 三档 A/B；默认"按 alpha 压暗"（`GL_ZERO/GL_ONE_MINUS_SRC_ALPHA`）。
3. 默认 `bm=16`（FreeMote `MmoBuilder.cs` 的 `DefaultFrameListContent`）→ `16&0x0F=0` → 走 alpha（`MotionDoc.kt:645-648`）。
4. `bm` 只有"帧上写了才生效"（`mask & 0x20000`），否则用默认 16 —— 与 `MotionDoc.kt:648-652` 一致。
5. `color` 也按 `mask & 0x200` 判定存在（`MotionDoc.kt:653-654`），不会把"没写"误当白副本。

### ⚠️ 不一致 / 存疑

1. `bm=21` 的方程**仍是猜的**（族实现，默认 `dst×(1−a)`）—— 见 §6.2 与 `docs/未解决问题与工具位置.md` #21。
2. `blendFor` 对"任意 `color:-1`"一律当加法（`14268`），只有 CONFIG 行文字被排除（`14267`）。这是**经验规则**，不是引擎规则（引擎看的是 `bm` 的高 4 位）。目前没在 ADV 出事，因为 ADV 无 color。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| `bm` → 8 条混合表的索引换算 | 运行期 `[edi+0x19C]/[edi+0x1A0]` 的值 | 断点 `0x50A5C3 / 0x50A5DA`（`docs/未解决问题与工具位置.md` #21 已给地址） |
| `bm=21` 真正方程 | 同上 | 同上；另可 PC 截图量环的暗度 |

---

## 6. 已知未解（三件）+ 本轮新增

### 6.1 keywait 子层角度继承

**数据事实**（`pm_main.json → object.MSGWIN.motion.key_wait`，7 个 **独立** layer，各自一条时间线）：

```
keywait07  t=0  {acc:2, icon:"0008", mask:4096}          ← 沙漏出现
keywait07  t=30 {angle:179, coord:[1,-1,0], icon:"0008", mask:18}
keywait07  t=31 (无 content) → 这一层到此为止
keywait02  t=35 {coord:[1,0,0], icon:"0003", mask:2}
keywait03  t=39 … keywait04 43 / 05 47 / 06 51
keywait07  t=55 {icon:"0008", mask:0}                    ← 又回到 0008
```

⇒ `angle:179` 只属于 **keywait07 这一层**；keywait02..06 是**另外的层**，它们自己的帧里没有 angle。**层与层之间不存在继承**（引擎的层是独立播放器，见 `MotionDoc.kt:1164` 注释与 `pm_main` 的 `layer` 结构）。

**真正没定的是"同一层内，某帧没写 angle 时要不要沿用上一帧"**：ours `contentOf()` 读 `c.optDouble("angle", 0.0)`（`MotionDoc.kt:644`）⇒ **没写就归 0**，不沿用。PC 的 `mask` 是"本帧写了哪些属性"的位域（`MotionDoc.kt:637-638` 也这么认为），但"没写的属性是保持还是清零"没有源码证据。

**需要什么证据**：PC 逐帧截图/录屏，取 keywait07 在 t=30..31 这两帧 —— 若 t=31 之后 0008 仍保持 179°（画面上是上下颠倒）就说明"沿用"；若立刻正过来就是"清零"。因为 t=31 之后这层就没了，更实操的判据是找**别的**对象里"先转再停"的层（`pm_title` / `pm_skinship` 里更多）。

ours 现状：`drawMsgWait()`（`1223-1259`）自己不打 angle，靠 `MotionDoc.parts()` 给的 `p.angle`。

### 6.2 `bm=19` 的读法

- 逆向给的 8 条混合表、索引 = `(flags & 0x0F)`：idx0=SrcAlpha/InvSrcAlpha、idx1=SrcAlpha/One（加法）、**idx3=DESTCOLOR/InvSrcAlpha（乘算族）**。
- 但 2026-10-20 的 1:1 A/B（`wm size 960x670`）**推翻**了 `19→idx3`：alpha 版标题卡 MAE 2.384、乘算版 3.095（更差），且全幅变**亮**（与"乘算应更暗"相反）。
- 结论悬着 ⇒ ours 默认 `bm19Multiply=false`（走普通 alpha），`--ei bm19 1` 可切乘算（`StageRenderer.kt:14272-14300`）。
- **对 ADV 无影响**：`pm_main` 里 `bm=19` 出现 0 次；只有 `pm_title`(6) 与 `pm_skinship`(2)。
- **需要什么证据**：同 §5 的断点，抓一次 `bm=19` 时真正下发的 `{BLENDOP, DESTBLEND, SRCBLEND}` 三元组；或者在 PC 上把同一张贴图用 alpha/乘算/加法各渲染一次做像素直方图比对。

### 6.3 粒子 `range`

- `prt.mask` 的位定义：bit0 trigger / bit1 f / bit2 v / bit3 a / bit4 z / **bit5 range**（`MotionDoc.kt:1296-1319`）。
- `prt.range` = **出生散布半径**（不是间隔）：`MotionDoc.kt:248, 263-264, 1319`；缺省 **0**（`emotedriver_d` 零化后写死，注释 `MotionDoc.kt:248`）。
- 我们的数据：`pm_title` 的 `TITLE_MENU_BASE/cursor/レイヤ1` `prt.mask=22`（0b10110）**没有 range 位** ⇒ 半径 0 ⇒ 出生点就是发射器（`StageRenderer.kt:13736-13744`）；`pm_skinship` 的 `touch_effect` `mask=31`（0b11111）**也没有 range**（`StageRenderer.kt:9826`）。
- ⇒ "range 未解"目前**不影响任何可见画面**（两个包都不带这一位），属于"将来有数据才需要"。
- **需要什么证据**：一份 `mask & 32` 的粒子数据（本作 0 处）；或反汇编 `+0x4C` 的用法确认它是"半径"还是"半径比例"。

### 6.4 本轮新增的 4 条待证

| # | 问题 | 现状 | 需要的证据 |
|---|---|---|---|
| N1 | **高身材 CG/bg 的呈现方式** | ours 拉伸到 960×544（15 张图受影响，最夸张 1188→544） | PC 截图：`pm_ev030a` 那一段显示的是**中段 544 行**（居中裁）还是别的 |
| N2 | **blacktrans 到底是"瞬黑+hold"还是"淡到黑"** | PC：`btLayer = BackLayer(base, color)` 优先级 **10000000**、全不透明（`envsystem.nut:262-269`）；随后 `startTransition` 只淡 `transcaptured`（旧抓屏，被黑幕盖住，`469-492`）。照字面读 = **瞬黑→等 time→瞬切**。ours 是三角 alpha 淡入淡出 + 前半段重画旧舞台（`StageRenderer.kt:752-760, 812-815`） | PC 录屏一行 `bt:1000` 的台词（如 `pm01_01` 第 64 行 `"bt":1000`），看是硬切还是渐变 |
| N3 | **`msgwin.resetProps.zoom = 70`** | 未使用（我们 1:1 画，多轮截图对得上） | Ghidra 断点 `MotionPanelLayer::setScale`，看 `EnvMessage` 传的 scale |
| N4 | **`trans.bgcolor`** | 数据里常见 `"bgcolor":-1`（`pm01_08` 的 ev 对象）⇒ `4278190080` 按位或 `-1` ⇒ `0xFFFFFFFF`（**白**）。ours 黑幕恒黑（`drawSolid(...,0,0,0,a)`） | PC 截图：带 `bgcolor:-1` 的 blacktrans 是白闪还是黑？ |

---

## 7. 汇总待证清单

| # | 问题 | 现在知道什么 | 还需要什么 | 优先级 |
|---|---|---|---|---|
| 1 | 高身材 CG/bg 拉伸 | 15 张图 >544 高；ours 全图压缩 | PC 截图 1 张（`pm_ev030a`） | **高**（影响成段剧情） |
| 2 | blacktrans 形态 | PC 脚本读出来是"瞬黑" | PC 录屏 1 行 | **高**（12 行 bt + 486 处 data，观感差很大） |
| 3 | textfont32 缩 24 | findFont 取最大够用 | PC 1:1 截图量笔位总宽 | 中 |
| 4 | 禁则 kinsoku | ours 硬断 | 20 行断点对比 | 中 |
| 5 | zoomx SinAction / rotate | zoom 颤动 70 对象（140 键对）/ rotate 3 对象，全丢 | PC 逐帧量幅度 | 中 |
| 6 | EMO_SCALE 0.75 vs 0.7556 | 宽度比 0.75 已用 | PC 量 bbox | 中 |
| 7 | keywait 同级层 angle 继承 | 逐帧读到 0 | 别的对象里"先转再停"的层 | 低 |
| 8 | bm=19 / bm=21 方程 | 开关就位 | 断点 0x50A5C3/0x50A5DA | 低（ADV 不涉及 19） |
| 9 | 粒子 range | 数据不带该位 | 有 range 的数据或反汇编 +0x4C | 低 |
| 10 | msgwin zoom=70 | 未用 | setScale 断点 | 低 |

---

## 8. 本轮可复跑的探针

```bash
# ① 动作键全量分布（109 个 scn / 77,654 个带 class 对象）
#   遍历 GUI/资源/scenario/*.txt.scn.m.json，取 o.action 的键对（action 是 [[k,v],…]）
node -e "..."

# ② 各 motion 包的 bm 分布
grep -o '"bm": *[0-9]*' Android/assets/motion/*.json | sort | uniq -c

# ③ textfontN 的度量对照（含 advance 与 page）
node -e "const j=require('./Android/assets/font_meta.json');console.log(j.textfont24.codes['A'],j.textfont32.codes['A'])"

# ④ 高身材图清单
node -e "const m=require('./Android/assets/image_meta.json');Object.entries(m).filter(([k,v])=>v.ih>544).forEach(([k,v])=>console.log(k,v.iw+'x'+v.ih))"
```

**关键数据文件索引**

| 文件 | 用途 |
|---|---|
| `GUI/资源/scenario/classlist.scn.m.json` | 16 个类的 `level / cameraMode / absoluteBase / msgwinMode / resetProps` |
| `GUI/资源/config/init.psb.m.json` | `SCWIDTH/SCHEIGHT`、`fontList` |
| `Android/assets/motion/pm_main.json` | 消息窗 3 个对象（MSGWIN/MSGWIN_org/NAMEWIN）、`motioninfo` 字号行高、`bm` 落点 |
| `Android/assets/ui_meta.json` | 由 pm_main 推出的 `msg/nm/tiers/win` 矩形 |
| `Android/assets/font_meta.json` | 六套图集的 `[x,y,w,h,adv,a,b,page]` |
| `Android/assets/emo.json` + `webp/motion/emotion.psb.m/tex-texture.webp` | 情绪符号 8 label + 图集 |
| `work/script_src/{envsystem,envenv,world,envplayer,fontinfo,init,basicrender}.nut` | 层序/相机/字体/黑场 |
| `work/pc_side_report.md` | 情绪符号、blacktrans、未解清单（§6/§8） |


## 来源：adv/05-ring-breakpoints.md

> 目的：定环的最终不透明度是 1.0 还是 0.5（父层 meswin 的 opa=128 有没有乘进子层继承）。
> 地址都是 Plastic Memories.exe 的（ImageBase 0x400000）——引擎静态链进 exe，
> 游戏目录里没有 emotedriver.dll（那是 SDK 参考副本，地址不能搬）。
## 0. 准备

- 调试器：x32dbg（32 位 D3D9 游戏）
- 目标：Plastic Memories.exe（game/Plastic Memories/）
- 地址写法：模块+偏移，避免 ASLR，例如 Plastic Memories.exe+0x1097A7
- 前提：先进到有对话框的对话场景（窗在 normal、环在转），否则代码不执行

## 1. 没有断点的那一条（父层 opa）

exe 里没定位到不透明度乘法点：DLL 的 0x10044420 在 exe 里对应位置未找到，
17 处 mulss xmm?,[reg+0x14] 都排查过、不在 255.0f 引用点附近，说明 exe 里继承字段不在 +0x14。
这条改用改数据（见第 3 节）。
## 2. 可以打的断点（模板代数取证）

| # | 目的 | exe 地址（模块+偏移） | 读什么 |
|---|---|---|---|
| 1 | Clear 的清屏值 C | +0x1097A7（Clear 调用点） | [esp+0x18]=Stencil，[esp+0xC]=Flags 应为 4 |
| 2 | 三趟 STENCILREF | +0x109830 / +0x109A80 / +0x109C00 | REF 压栈点 +0x109A3B / +0x109BBE / +0x109CA7 |
| 3 | FUNC 与 PASS | +0x109A28 / +0x109BAB / +0x109C74 | FUNC=3 EQUAL；PASS/ZFAIL = 7 INCR / 8 DECR / 1 KEEP |
| 4 | stencil 还是离屏掩膜 | +0x109842（mov eax,[esi+0x6E0]） | eax：0=stencil，1=离屏 |

三处与 SDK 版不同，不能照搬 DLL 的偏移与常量：

- device 从 [edi+4] 变成 [esi+8]
- 掩膜选择器从 +0x270 变成 +0x6E0
- D3DRS：STENCILPASS=0x37、STENCILZFAIL=0x36、STENCILFUNC=0x38、STENCILREF=0x39
- 那个 Stencil 值不是形参，是调用者的栈槽（函数只有 1 个形参，ret 4）
## 3. 定父层 opa 计不计入：改数据（推荐）

判据干净的原因：bm=21 是 REVSUBTRACT，减的是固定量 T 乘 alpha_eff，与面板自身亮度无关。

做法：把 pm_main.json 里 MSGWIN/normal 的 meswin 层 opa 从 128 改成 255（show 状态里同一层也改）。

判读：环的变暗量翻倍，说明父层 opa 计入（环=0.5）；不变，说明不计入（环=1.0）。

只往大改：128 改 64 会让 mask alpha 掉到 0.663*64/255=0.166，小于 0.25，模板 ALPHAREF=0x40 失效、环整片消失。

重打包用现成的 work/merge_full/_mkvar.py（改 JSON 再 PsBuild -p ems -v 3）。

这条必须用引擎跑才有意义（游戏里或 FreeMoteViewer 里）；改我们自己的 Android 渲染器只能验证我们自己的实现。

## 4. FreeMoteViewer 路线（引擎真值，不需要游戏框架）

环是纯动线数据（MSGWIN/normal 加两个 children），只要有宿主把这一状态播起来就能看引擎怎么画：

- 查看器：<工作区>/pack/FreeMoteViewer.exe
- 数据：<工作区>/work/_archive/probes/_e0/info/motion/pm_main.psb.m（4,263,216 B）

注意 pm_main.psb 在同目录是个文件夹（PsbDecompile 的输出），二进制是 .psb.m。
本机试启动过一次没起来（进程不存在），需确认是否缺 .NET Framework 或参数格式。

## 5. 参考

- [04-ring.md](03-装饰环与数据格式.md)：A–J 全部原始证据（反汇编、特征码、未定位项）
- docs/下一阶段施工计划.md 第五十八到六十节：已落地与已撤回的改动

