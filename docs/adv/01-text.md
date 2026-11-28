# ADV 文本显示 + 消息窗状态机：PC 语义逐条核对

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
