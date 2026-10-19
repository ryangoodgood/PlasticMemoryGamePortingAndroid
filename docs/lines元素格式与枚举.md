# `lines` 元素格式与枚举

> **适用**：Plastic Memories（可塑性记忆）PC 移植版 · 引擎 **M2 / E-mote / KaledoADV**
> **数据来源**：`GUI/资源/scenario/` 下 **182 个官方 `*.scn.m.json`**（715 个场景）+ 反编译源码 `work/script_src/`（39 个 `.nut`）
> **最后更新**：2026-10-08
>
> 本文专讲 `scenes[].lines` —— 它的**四种元素形态**、节点元组**每个槽**的含义、以及元素内部用到的**全部枚举值**。
> 演出/立绘几何细节见 [docs/剧本命令与参数参考.md](剧本命令与参数参考.md)；本文与之重叠处只给结论表 + 源码出处。
>
> **更正既有文档的 4 处**（本文所有结论均可复现，见 §9）：
> 1. 节点元组有 **两种长度（5 / 8）**，不是统一 8 元；
> 2. **`F3` 被引擎读取**（`envplayer.nut:3864`），不是"运行时不读"；
> 3. **`F5` 被引擎读取**（`envplayer.nut:6069 / 3895 / 3831 / 3870 / 3901 / 7464`），不是"引擎不直接读"；
> 4. `spCount` **= 该场景节点元组总数**（含首尾 2 个序言节点），`715/715` 场景精确成立。

---

## 0. 速查：六条最重要的

| 规则 | 内容 |
|---|---|
| **`lines` 是扁平混合流** | 4 种形态混排：裸整数 / 裸字符串 / 节点元组 / 指令元素 |
| **节点元组长度 = 5 或 8** | **`F3 === null` → 长度 5；`F3` 是数字 → 长度 8**（`23,043/23,043` + `4,707/4,707` 无例外） |
| **裸整数与 TEXT 节点 1:1 配对** | 裸整数**恒等于紧随其后那个节点元组的 `F2`**（23,043/23,043） |
| **指令元素 = 字符串头 + 键值对** | `["envupdate","update",…,"wait",{…}]`，**长度恒为奇数** |
| **`F5` = 源行号，会被引擎读** | `this.curLine = obj[4]`（`envplayer.nut:6069`），是 `goToLine` 定位的键 |
| **裸字符串是解锁登记** | `case "string": setSystemFlag(整串, true)`（`envplayer.nut:6061`）⇒ 按前缀翻译成 `setFileReaded(X)`；**但 `filelist` 里没有的载荷是空操作**（见 §2.3） |

---

## 1. 语料规模与统计方法（可复现）

本文所有数字来自**同一次单遍扫描**，方法固定：

%%%
语料：<工作区>\GUI\资源\scenario\scenario\*.scn.m.json
      过滤掉 *.resx.json → 182 个剧本文件
解析：JSON.parse（只读，绝不回写 —— 见下方「禁止事项」）
遍历：对每个 scene 的 lines 数组，
      ① 逐元素按 typeof / Array.isArray + typeof(el[0]) 分类；
      ② 对"以字符串开头"的数组额外按 [name, key, value, …] 拆键值对；
      ③ 对 JSON 中出现的每个对象恰好访问一次（visit(o)），收集 class/showmode/trans/redraw/action 等。
%%%

| 量 | 值 |
|---|---|
| 剧本文件 | **182** |
| 场景 `scenes[]` | **715** |
| `lines` 元素总数 | **67,110** |
| 有 `texts` 的场景 | **404**（另 311 个纯演出场景无此键） |
| `texts` 行总数 | **23,043**（**全部 6 元**，无 7 元、无多语言数组） |
| `nexts` 所在的场景 | 612 |

> ⚠️ **禁止事项**：统计脚本**只读不写**。本仓库的剧本 JSON 用 Tab 缩进且含 `233.33333333333337`、`51.5151515151515` 这类长浮点，
> `JSON.parse` → `JSON.stringify` 往返会**重排键序、改写缩进、把浮点写成 `233.33333333333334`**。任何扫描不得回写原文件。

---

## 2. `lines` 是扁平混合流 —— 四种元素形态

### 2.1 总表（182 剧本 / 715 场景 / 67,110 个元素）

| # | 形态 | 判据 | 数量 | 占比 | 该跳过的说明 |
|---|---|---|---|---|---|
| **A** | **裸整数** | `typeof el === "number"` | **23,043** | 34.3% | 文本号；与紧随的 TEXT 节点 1:1 |
| **B** | **裸字符串** | `typeof el === "string"` | **2,284** | 3.4% | 存档扫描会读它 |
| **C** | **节点元组** | `Array.isArray(el) && typeof el[0] === "number"` | **27,750** | 41.4% | 长度 5 或 8，见 §2.4 |
| **D** | **指令元素** | `Array.isArray(el) && typeof el[0] === "string"` | **14,033** | 20.9% | 见 §2.5 |
| | | | **67,110** | | |

**形态 C 再分（两种长度 × 两种 F2）**

| 长度 | `F2` 是数字（TEXT 节点） | `F2` 是对象 `{data,env}`（OBJ 节点） | 小计 |
|---|---|---|---|
| **8** | **20,833** | **2,210** | 23,043 |
| **5** | **2,210** | **2,497** | 4,707 |
| 小计 | 23,043 | **4,707** | 27,750 |

> 数字上的巧合：`len5 总数 = 4,707 = OBJ 总数`、`len5|NUM = 2,210 = len8|OBJ`。**这只是巧合，不要据此推断规则**；
> 真正的规则是 §3.1 的「`F3` 是否为 null」。

### 2.2 形态 A：裸整数（23,043）

%%%
…, 1, [2,1,2,null,2119,192,null,null], 2, [3,2,3,null,2126,192,null,null], …
%%%

| 事实 | 实测 |
|---|---|
| **值 = 紧随节点元组的 `F2`** | **23,043 / 23,043 精确相等**（无一例外） |
| 裸整数**前一个元素** | 恒不是 `number` 头（即不会出现"两个裸整数连排"） |
| 裸整数**后一个元素** | 恒是节点元组：`len8` 20,833 + `len5` 2,210 = 23,043 |
| 与 TEXT 节点总数 | 23,043 = 23,043，**1:1** |
| 取值区间 | `1 … texts.length`；`max(F2) === texts.length` 在 **404/404** 场景成立 |

**引擎怎么读**（`envplayer.nut:6024-6059`，主执行循环 `sceneMain()`）：

%%%squirrel
local obj = this.getLine(this.cur++);          // 6024 逐元素取
switch(typeof obj) {
case "integer":                                 // 6033 ★ 裸整数
    if (obj == 1) { … execAutoSave() … }        // 6034-6040
    this.curTextId = obj;                       // 6042 ★ 直接当文本号
    this.setReaded(this.curSceneId, this.curTextId);
    local text = this.getTextInfo(this.curTextId);   // 6044 → convertSceneText(texts[obj-1])（3484-3495: idx--）
    if (this.canDispText(text)) this.doText(text);   // 6046-6049
    this.setReaded(this.curSceneId, this.curTextId + 1);
    …
%%%

> 索引换算在 `envplayer.nut:3488`：`idx--;` → **文本号 `n` 对应 `texts[n-1]`**。
> 同一读法还出现在 `goToText`（`3860`）、`goToLine`（`3891`）。

### 2.3 形态 B：裸字符串（2,284，268 种）

| 前缀 | 次数 | 例子 |
|---|---|---|
| `cg_` | **1,685** | `cg_アイラ.stand`(402)、`cg_emotion.mtn`(152)、`cg_ミチル.stand`(132)、`cg_カヅキ.stand`(117)、`cg_ザック.stand`(94) |
| `bgm_` | **599** | `bgm_PM_BGM025`(60)、`bgm_PM_BGM003`(46)、`bgm_PM_BGM007`(44)、`bgm_PM_BGM024`(42) |
| | **2,284** | 去重 **268** 种 |

**引擎怎么读**：

| 位置 | 代码 | 作用 |
|---|---|---|
| `envplayer.nut:6061-6063` | `case "string": this.setSystemFlag(obj, true);` | 主循环：把它当**系统标记**置位 |
| `envplayer.nut:6005-6012` | `setAllSFlag()` 遍历 `lines`，`if (typeof obj == "string") this.setSystemFlag(obj, true);` | 章节读完时批量置位 |
| `envplayer.nut:3908-3909` | `goToLine` 内同上 | 跳行时的副作用 |
| `savesystem.nut:3592-3599` | `for i in lines: if (typeof obj == "string") this.setSystemFlag(obj, true);` | 存档扫描 |
| `setSystemFlag` 本体 | `savesystem.nut:812` | — |

**语义**：形如 `cg_アイラ.stand` / `bgm_PM_BGM025`，即「**该资源已解锁**」的读书记录。
**前缀决定它进哪张已读表**（`savesystem.nut:812 setSystemFlag` 的分发）：

| 前缀 | 翻译成 | 进哪张表 |
|---|---|---|
| `movie_` + X | `setFileReaded(X)` | 影片一览 |
| `bgm_` + X | `setFileReaded(X)` | BGM 一览 |
| `cg_` + X | `setFileReaded(X)` | CG / 立绘 / 背景 / 效果 共用的已读表 |
| `md` + 数字 | `giveMedal` | 勋章 |
| 其它 | `printf("指定した変数名がありません:%s")` | —— 什么都不做 |

### ★ 但不是每条都真生效：判据是 `filelist`

`setFileReaded()`（`savesystem.nut:1012`）第一步是 `fileIdMap.getId(filename)`，而
`fileIdMap = IdMap("scenario/filelist.scn")`（`:1058`）—— **查到 −1 就整段跳过、静默什么都不做**。
`filelist` 只有 **244 条、前缀仅 `pm`/`op`**（イベントCG 184 + BGM 52 + MOVIE 8）⇒

**只有 CG / BGM / MOVIE 三类真登记得进去；立绘（`アイラ.stand`）、背景（`pmbg*`/`黒`）、效果（`vf効果*`）、
情绪符号（`emotion.mtn`）四类全是【空操作】。**

**七种登记**（编辑器 `bcTagKind()` 按载荷形态分）：立绘 1,142 / BGM 599 / CG 368 / 情绪符号 152 / 背景 12 / 效果 9 / 影片 2。

**与播放无关**：70/178 个官方剧本根本没有登记；另有 4 个「显示了 CG 却没登记」也照常运行。

> **完整版（含 `setFileReaded()` 显式登记的另一条路、日记 / 服装 / 勋章 / 进度标记）见 [[解锁系统.md](解锁系统.md)](解锁系统.md)。**

**仍未解出**：为什么把解锁标记编进 `lines` 而不是别的表 —— 现已知它就是主循环 `case "string"` 的自然结果，
但「为什么设计成随剧本流走」无源码佐证。

### 2.4 形态 C：节点元组（★ 本文两大主轴之一）

%%%
// TEXT 节点（F2 为数字）—— 一定 8 元
[4, 1, 2, null, 15, 192, null, null]
 └F1 └F2 └F3  └F4  └F5  └F6   └F7   └F8

// OBJ 节点（F2 为 {data,env}）—— 8 元（F3 有值）或 5 元（F3 为 null）
[3, {"data":[[…]], "env":{"name":"env"}}, 1, null, 11, 192, null, null]
[2, {"data":[[…]], "env":{"name":"env"}}, null, null, 6]
                                            └ 到此为止（长度 5）
%%%

判据（**不要用长度 5/8 去判 OBJ/TEXT**）：

%%%
Array.isArray(el) && typeof el[0] === "number"      → 节点元组
    typeof el[1] === "number"                       → TEXT 节点（占文本号）
    typeof el[1] === "object" && !Array.isArray(el[1]) → OBJ 节点（纯演出，不占号）
        el[1] 的键恒为 {data, env}（4,707/4,707）
%%%

### 2.5 形态 D：指令元素（★ 本文两大主轴之二）

%%%
["envupdate", "update", [ … ], "wait", {"list":[{"mode":0,"name":"env"}]}]
 └name       └key1     └val1   └key2   └val2
%%%

| 事实 | 实测 |
|---|---|
| 结构 | `[name, key1, value1, key2, value2, …]`，**长度恒为奇数** |
| 长度分布 | 1:695　3:4,399　5:7,128　7:942　9:810　11:59 |
| 分发 | `envplayer.nut:6085 this.doTag(obj)` → `4473 doTag()` |
| 组装 | `envplayer.nut:4485-4490` 把 `obj[1..]` 逐对塞进表 `elm` |
| 派发 | `envplayer.nut:4492` `local fname = "tag_" + tagname;` → 调 `this[fname](elm)` |
| 未知名字 | `envplayer.nut:4501` 打印「不明タグ:%s」并**静默跳过** |

%%%squirrel
// envplayer.nut:4473-4501
function doTag( obj ) {
    local tagname = obj[0];
    if (tagname == "") return;                       // 4477
    local elm = {}; local count = obj.len();
    for( local i = 1; i < count; i += 2 )            // 4485 ★ 步长 2
        elm[obj[i]] <- obj[i + 1];
    local fname = "tag_" + tagname;                  // 4492
    if (fname in this) { this[fname](elm); return; } // 4494-4498
    this.printf("不明タグ:%s\n", tagname);           // 4501 ★ 未知 = 空操作
}
%%%

> **注意**：`doTag` 用 `i += 2` 遍历，所以**指令元素长度必须是奇数**；多一个元素会导致错位。

### 2.6 ★ 三种「以字符串开头的数组」不要混淆

同一份 JSON 里有三种字符串头数组，**层级不同、含义完全不同**：

| 出现位置 | 形态 | 数量 | 例 |
|---|---|---|---|
| **`lines` 的直接子元素** | **指令元素（CMD）** | **14,033** | `["envupdate","update",[…],"wait",{…}]` |
| 节点元组 `F2.data` 的条目 | **演出三元组** | 由 `data` 承载 | `["bgm","bgm",{…}]`、`["bg","stage",{…}]`、`["アイラ","character",{…}]` |
| `F2.data[*][2].action[*]` 的条目 | **属性条目** | 40,086(`len2`)+6,112(`len3`) | `["zpos", 233.33333333333337]` |

**演出三元组的名称频次**（`F2.data` 内，全库 182 剧本）：

| 名称 | 类 | 次数 | | 名称 | 类 | 次数 |
|---|---|---|---|---|---|---|
| `bgm` | bgm | 4,567 | | `ev` | event | 528 |
| `bg` | stage | 2,720 | | `カヅキ` | character | 483 |
| `se` | se | 2,051 | | `ザック` | character | 468 |
| `アイラ` | character | 1,695 | | `シェリー` | character | 347 |
| `lse` | loopse | 1,081 | | `レン` | character | 338 |
| `ミチル` | character | 588 | | `エル` | character | 326 |
| | | | | `タカオ` | character | 298 |

其余：`コンスタンス`255、`ヤスタカ`177、`萌葱博士`82、`アンディ`81、`ミキジロウ`62、`マーシャ`60（以上 character）、`サキコ`42、`lse2`38(loopse)、`ソウタ`35、`サラ`31、`チェルシー`31、`bg2`10(stage)、`env`5(相机)、`ニーナ`3、`layer=0`42 / `layer=1`1 (layer)。

> 唯一 `class` 为 `layer` 的用法（43 次）**对象名带 `=`**，是「通用图层」，用来贴 `vf効果` 这类滤镜/特效图：
>
%%%json
["layer=0","layer",{"action":[["zpos",-50]],"class":"layer","name":"layer=0","redraw":{"disp":2,"imageFile":{"file":"vf効果"},"posName":null},"showmode":3,"type":null}]
%%%

三元组参数表（`createEnvObject` 的输入）见 §5.12。

---

## 3. 节点元组逐槽详解

### 3.0 全槽总表

| 槽 | 名称 | TEXT 节点 | OBJ 节点 | 引擎是否读 | 读取点 |
|---|---|---|---|---|---|
| 0 | `F1` 节点序号 | 1..spCount，连续 | 同 | ✅ | `envplayer.nut:6068`、`envsystem.nut:542/576`、`3864/3895` |
| 1 | `F2` 文本号 / `{data,env}` | 数字 | 对象 | ✅ | `envplayer.nut:6044`(经裸整数)、`3897 restore(obj[1])`、`envenv.nut` |
| 2 | `F3` 下一文本号 | 数字 20,833 / null 2,210 | 数字 2,210 / null 2,497 | ✅ | **`envplayer.nut:3864`** `obj[2] >= text` |
| 3 | `F4` | `null` 26,918 / `1` 832 | 同 | ❌ | 全库 0 命中（无 `obj[3]`） |
| 4 | `F5` 源行号 | 恒整数 | 恒整数 | ✅ | **`envplayer.nut:6069` / `3895` / `3831` / `3870` / `3901` / `7464`** |
| 5 | `F6` flag | 192/200/208/216 | 同 | ❌ | 全库 0 命中（无 `obj[5]`） |
| 6 | `F7` | 恒 `null` | 恒 `null` | ❌ | — |
| 7 | `F8` | 恒 `null` | 恒 `null` | ❌ | — |

### 3.1 ★ 长度规则：`F3 === null` ⟺ 数组长度 5

| `F3` | 长度 | 节点数 | 说明 |
|---|---|---|---|
| `null` | **5** | 4,707 | F6/F7/F8 **整个不存在** |
| 数字 | **8** | 23,043 | F6/F7/F8 全部存在 |

- `F3 === null` 的 2,210 个 TEXT 节点 **正好**是长度 5 的 TEXT 节点（2210 = 2210）；
- `F3 === null` 的 2,497 个 OBJ 节点 **正好**是长度 5 的 OBJ 节点；
- **不存在** `F3 === null` 且长度 8 的节点，也**不存在** `F3` 为数字且长度 5 的节点。

> 既有文档写的「`F3 = null` 的 2,210 条与 F6 缺失的 2,210 条完全重合」**只覆盖了 TEXT 节点**；
> 完整表述是：**`F3` 为 null 时整个尾部三槽被裁掉**，共 4,707 个节点如此。

### 3.2 `F1` —— 场景内节点序号

| 事实 | 实测 |
|---|---|
| 取值 | **1 … spCount 严格连续无跳号** |
| 连续性 | **715/715 场景** 满足 `nodes[k].F1 === k+1`；跨场景重置为 1 |
| 单调性 | 场景内严格递增（0 例逆序） |
| `spCount` | **`spCount === 节点元组总数 === max(F1)`，715/715 场景精确成立**（`spCountEq(节点数+2) = 0`） |
| 引擎用法 | `envplayer.nut:6068 this.curPoint = obj[0];`；`envsystem.nut:542/576` `obj[0] >= point` 定位；`envplayer.nut:3895` `obj[4] >= line` |

> **更正**：`spCount` 不是「`节点数 + 2`」。它是**含首尾序言在内的元组总数**。
> 说「+2」只在「把 `F1 ∈ {1,2}` 的 2 个序言节点排除后再数」这个前提下成立。

### 3.3 `F2` —— 文本号 或 `{data,env}`

**TEXT 节点**：`F2` 是整数文本号，指向 `texts[F2-1]`。

| 事实 | 实测 |
|---|---|
| 与 `texts` 行数 | `max(F2) === texts.length`，**404/404** 有 texts 的场景成立 |
| `min(F2)` | 恒为 1（无 0 起） |
| 数量 | 23,043（= `texts` 行总数，1:1） |

**OBJ 节点**：`F2` 是表，**键恒为 `data` + `env`**（4,707/4,707，无其它键组合）。

%%%
[2, {
   "data": [["bgm","bgm",{"name":"bgm","replay":{…},"update":{…}}]],   // 演出三元组列表
   "env" : {"name":"env"}                                              // 该节点的环境快照
 }, null, null, 6]
%%%

- `data`：**演出三元组列表**（§2.6 / §5.12），可为空数组 `[]`（场景首节点常见）。
- `env`：**该节点的环境状态**，供存档恢复用。`envplayer.nut:5578-5590 / 5796` 用 `restore(obj[1])`；`envsystem.nut:544/567/578` 取 `obj[1]` 或 `texts[obj-1][5]` 作为 `state`。
  `env` 的键实测只有 `name`（值恒 `"env"`，即相机）与可选 `action`。
- **OBJ 节点不占文本号**，因此「文本号 `n`」与「节点 `F1`」不是一回事。

### 3.4 `F3` —— 「下一个文本号」（★ 引擎会读）

| 事实 | 实测 |
|---|---|
| 取值 | 数字 **20,833** / `null` **2,210**（两类合计 23,043） |
| **数字时恒等于「本节点之后第一个 TEXT 节点的 `F2`」** | **20,833 / 20,833**（本节点之后无 TEXT 节点的情况为 0） |
| 连续 TEXT 节点时 | 因为中间无 OBJ，等价于 `F3 = F2 + 1`（既有文档的表述） |
| `null` 且本节点之后**无** TEXT 节点 | 1,806 |
| `null` 但本节点之后**有** TEXT 节点 | **404**（≈1.8%，原因**未解出**，见 §8） |

**引擎读取点**（这是既有文档漏掉的关键一条）：

%%%squirrel
// envplayer.nut:3842-3878  goToText( text )  —— 按文本号跳转
for( obj = this.getLine(newcur); obj != null; newcur++ )
    switch(typeof obj) {
    case "array":
        if (typeof obj[0] == "integer" && obj[2] >= text)   // 3864 ★★ 读 F3
        {
            this.restore(obj[1]);                            // 3866
            this.restoreText(this.curTextId + 1);
            this.cur = newcur;
            this.curPoint = obj[0];                          // 3869 读 F1
            this.curLine  = obj[4];                          // 3870 读 F5
            this.curReaded = this.isReaded(this.curTextId);
            return;
        }
%%%

即 `F3` 是**「到本节点为止，未来会显示到的最大文本号」**，`goToText` 用 `obj[2] >= text` 找到第一个"覆盖"目标文本号的节点。
**改剧本时如果单独改 `F2` 而不改 `F3`，回退/跳转定位会错。**

### 3.5 `F4` —— 场景边界标记

| 值 | 次数 | 位置规律（全库扫描） |
|---|---|---|
| `null` | 26,918 | 任意位置 |
| **`1`** | **832** | **仅出现在场景节点列表的「首节点」或「末节点」** |

拆分：

| 位置 | 次数 | 说明 |
|---|---|---|
| 首节点（`F1 = 1`）且 `F4 = 1` | **715 / 715** | **每个场景的第一个节点恒为 `F4 = 1`** |
| 末节点且 `F4 = 1` | **117** | 只出现在「节点数 ≥ 2」的场景 |
| 场景只有 1 个节点（首 = 末） | **238** | 已计入首节点 |
| 末节点而 `F4 ≠ 1` | 360 | — |
| **中间节点**出现 `F4 = 1` | **0** | 全库无例外 |

> 也就是说：**有 355 个场景的末节点带 `F4 = 1`**（117 + 238），另 360 个场景的末节点不带。
> 这 355 / 360 的分界**未解出**（与 `nexts` / `selects` 的存在性都不强相关：
> 末节点带 F4=1 且同场景有 nexts 的 260 例、带而没 nexts 的 95 例、不带而有 nexts 的 352 例、不带也没 nexts 的 8 例）。
> **引擎 0 命中**（39 个 .nut 全库无 `obj[3]`），所以是纯数据侧字段。

### 3.6 ★ `F5` —— 源行号（引擎真的读）

| 事实 | 实测 |
|---|---|
| 类型 | **恒为整数**（27,750 / 27,750，无 null） |
| 单调性 | **同一文件内非递减**：递增 24,294、相等 2,741、**递减 0** |
| 起始值 | 每文件首个节点多为 6（165 个文件），另有 5 / 1 / 110 / 116 等，**不固定** |
| 步长（相邻节点 F5 之差） | `4`×7,590　`2`×6,506　`5`×5,043　`0`×2,741　`3`×1,484　`6`×1,346　`7`×720　`1`×390　`8`×372　`9`×218　`10`×227　`11`×118 …（长尾至 232） |
| 场景首节点 F5 − 上一场景末节点 F5 | `0`×211　`2`×164　`3`×53　`4`×27　`5`×11　`6`×18　`7`×34　`1`×2　`8`×1　`9`×4　`10`×11　`11`×1 |

> **更正**：既有文档说的「节点间步长多为 4、场景间固定 +11」**不成立**。
> 实际是**长短不一的非递减行号**，最常见的步长是 4 / 2 / 5，场景间差值从 0 到 22 都有。

**引擎读取点（6 处，全部写进同一个字段 `curLine`）**：

| 位置 | 代码 |
|---|---|
| `envplayer.nut:6069` | `this.curLine = obj[4];`（主循环） |
| `envplayer.nut:3831` | `restore()` 内 |
| `envplayer.nut:3870` | `goToText()` 内 |
| `envplayer.nut:3895` | `if (typeof obj[0] == "integer" && obj[4] >= line)`（`goToLine` 的匹配键） |
| `envplayer.nut:3901` | `goToLine()` 内 |
| `envplayer.nut:7464` | 消息区溢出检测：`curLine = obj[4];` |

**用途链**：

%%%squirrel
// envplayer.nut:3880-3903  goToLine( line )  —— 供 nexts.target 为整数时使用
for( obj = this.getLine(newcur); obj != null; newcur++ )
    case "array":
        if (typeof obj[0] == "integer" && obj[4] >= line) { … this.curLine = obj[4]; return true; }

// envplayer.nut:3662-3669  loadSceneLine( storage, line )
this.scenario = this.scnStorage.findSceneLine(line);   // ← 用 scene.firstLine 定位场景

// envplayer.nut:5591-5597  nexts 处理
if (typeof target == "integer" || target != "" && target.charAt(0) != "*") {
    this.loadSceneLine(storage, ::toint(target));
    this.goToLine(::toint(target));
}

// envplayer.nut:246-270  findSceneLine( line )  —— 用 firstLine 切分场景
for ( local i = 0; i < count - 1; i++ )
    if (line < this.scenes[i + 1].firstLine) return this.scenes[i];
%%%

### 3.7 `F6` —— flag 位域（与 `texts[i][4]` 同源）

| 值 | 次数 | 位组成 |
|---|---|---|
| 192 | 20,136 | 128 + 64 |
| 200 | 1,938 | 192 + 8 |
| 208 | 847 | 192 + 16 |
| 216 | 122 | 192 + 16 + 8 |
| （不存在） | 4,707 | 长度 5 的节点没有 F6 槽 |

**位语义**（引擎唯一读取点 `envplayer.nut:105-107`，其余为分支测试点）：

| 位 | 值 | 含义 | 出处 |
|---|---|---|---|
| bit0 | 1 | 换行 | `envplayer.nut:3775 / 3784 / 4989 / 5040 / 5055` |
| bit1 | 2 | 续行 | `3754 / 3796 / 4880` |
| bit2 | 4 | 超时等待 | `5012` |
| bit3 | 8 | 事件（自动存档 + `cancelPlayMode(8)`） | `4843` |
| bit4 | 16 | **引擎无测试点** | — |
| bit5 | 32 | 语音等待 | `4867` |
| bit6 | 64 | 翻页清窗 | `5071` |
| bit7 | 128 | 缩进启用 | `107` |
| bit8 | 256 | 缩进方向 | `107` |

%%%squirrel
// envplayer.nut:105-107  唯一读取 texts[i][4] 的地方
local flag = array[4];
ret.flag   <- flag;
ret.indent <- flag & 128 ? (flag & 256 ? -1 : 1) : 0;
%%%

**`F6` 与 `texts[i][4]` 的实测关系**（既有文档 §14 已详述，此处只列结论）：

%%%
扫描 406 个剧本（含 work/ 下样本）/ 20,971 个文本节点：
F6 === texts[i][4]  20,075 (95.7%)；不等 896 (4.3%)
差异异或值：^16(bit4) 892　^24 3　^8 1
结论：两者是同一个 flag，唯一系统性差别是 bit4（引擎唯一不读的位）
%%%

**引擎从不读 `F6`**（39 个 .nut 全库无 `obj[5]`）：它只是编译期把位域抄进 `texts[i][4]` 时的中间产物。
编辑器规则见 [docs/剧本命令与参数参考.md](剧本命令与参数参考.md) §14。

### 3.8 `F7` / `F8` —— 恒 `null`

23,043 / 23,043（长度 8 的节点）全部为 `null`；长度 5 的节点无此槽。**含义未解出**，引擎 0 命中，按「保留位」对待，写回时原样保留。

### 3.9 场景首节点（`F1 = 1`）—— 每场景恒定形态

%%%
[1, {"data":[], "env":{"action":[null,null],"name":"env"}}, null, 1, 5]
 └F1  └F2 = OBJ（data 常为空数组）                          └F4=1 └F5 = 该场景在源文件里的首行
%%%

| 事实 | 实测 |
|---|---|
| 场景数 | 715 |
| `F1 = 1` 的节点数 | **715**（每场景恰好 1 个） |
| 其中 `F2` 是 OBJ | **715 / 715** |
| 其中 `F4 = 1` | **715 / 715** |
| 长度 | 5（469 个）/ 8（246 个）—— 即 `F3` 是否为 null |
| `F3` | 大多为 `null`；246 个有值 |

> 这解释了「`F1` 从 3 起」的印象：`F1 ∈ {1, 2}` 常被这两条**序言节点**占用，但它们**不是固定 2 条**
> （`F1 = 2` 的节点只有 477 个场景有，因为很多场景在两者之间插了 `["envupdate",…]` 指令元素）。
> 实际情况：**`F1` 恒从 1 开始连续编号**，场景里第一/第二个元素大多是序言，但不是硬性规则。

---

## 4. 指令元素（CMD）详解

### 4.1 指令名全集（182 剧本 / 14,033 个指令元素）

| 指令 | 次数 | 长度分布 | 分发函数 | 说明 |
|---|---|---|---|---|
| **`envupdate`** | **12,018** | 3:4,033 / 5:6,366 / 7:751 / 9:809 / 11:59 | `envplayer.nut:6448` → `envenv.nut:639 envUpdate()` | 环境更新（主指令） |
| **`delayrun`** | **876** | 5:684 / 7:191 / 9:1 | `envplayer.nut:6071-6082` → `entryDelay()` | 延迟执行 |
| **`msgoff`** | **647** | 1:647 | `envplayer.nut:6384 tag_msgoff` | 关消息窗 |
| **`wait`** | **234** | 3:156 / 5:78 | `envplayer.nut:6401 tag_wait` | 等待 |
| **`meswinload`** | **178** | 3:178 | ⚠️ **无 `tag_meswinload`** | **空操作**，见下 |
| **`stopaction`** | **54** | 1:47 / 3:7 | `envplayer.nut:6283 tag_stopaction` | 停止动作 |
| **`sysmovie`** | **25** | 3:25 | `envplayer.nut:6490 tag_sysmovie` | 播放影片 |
| **`l`** | **1** | 1:1 | `envplayer.nut:6521 tag_l` | 等一次按键 |
| | **14,033** | | | |

> **`meswinload` 是空操作**：`meswinload` 在 39 个反编译 `.nut` 里 **0 命中**，
> `doTag` 找不到 `tag_meswinload` → 走 `envplayer.nut:4501` 的「不明タグ」分支。
> 178 次 `["meswinload","page","both"]` 在 PC 版上**什么都不做**（数据侧可能是旧引擎/外包工具链的遗留）。

**引擎支持但官方剧本里没出现的指令**（`envplayer.nut` 中已定义 `tag_` 函数）：
`begincache`(2753)、`endcache`(2778)、`exit`(6154)、`endrecollection`(6163)、`clickskip`(6174)、
`beginskip`(6189)、`endskip`(6212)、`cancelskip`(6217)、`cancelautomode`(6226)、`waitclick`(6236)、
`wact`(6277)、`playvoice`(6288)、`stopvoice`(6310)、`waitvoice`(6316)、`quake`(6322)、
`stopquake`(6328)、`wq`(6333)、`afterimage`(6339)、`msgwin`(6347)、`msgon`(6372)、
`resetwait`(6396)、`waituntil`(6428)、`delaydone`(6453)、`delaycancel`(6458)、`td`(6463)、`eyecatch`(6516)

### 4.2 `envupdate` —— 键集合与执行顺序

| 键 | 次数（`envupdate` 内） | 类型 | 说明 |
|---|---|---|---|
| **`update`** | **11,949** | 数组 | 更新条目列表（§4.3） |
| **`trans`** | **6,460** | 表 | 转场（§5.4） |
| **`wait`** | **3,017** | 表 | `{list:[…], canskip, wait, del}`（§4.6） |
| `msgoff` | 569 | 任意（`"true"` 1,287 / `1` 360 全库） | 先关消息窗 |
| **`pretrans`** | **480** | 数组 | 转场**前**先设定 |
| **`stop`** | **72** | 数组 | `["stop", ["アイラ"]]`，停止指定对象的动作 |
| `msgchange` | 2 | 整数（恒 `0`） | 传给 `beginEnvTrans` |

> `delayrun` 内嵌的 `envupdate` 另贡献 `update` 876 / `trans` 192 / `stop` 1。

**执行顺序**（`envenv.nut:639-707 envUpdate()`，**权威**）：

%%%squirrel
function envUpdate( elm ) {
    if ("msgoff" in elm)   this.player.tag_msgoff();          // 641 ① 先关消息窗
    if ("pretrans" in elm) this.objUpdate(elm.pretrans);      // 646 ② 预置（不进转场）
    local canskip = !("wait" in elm) || !("canskip" in elm.wait) || elm.wait.canskip != 0;  // 651
    if ("trans" in elm) {
        if (typeof trans == "table" && ("blacktrans" in trans) && "begin" in trans) {
            this.player.blackTransBegin(e); this.player.beginEnvTrans(false);              // 666-667 ③a 黑场开始
        } else this.player.beginEnvTrans(msgchange);                                       // 671 ③b
    }
    if ("update" in elm)   this.objUpdate(elm.update);        // 675 ④ 真正的更新
    if ("trans" in elm) {
        if (isblack) { this.player.doAfter(); this.player.blackTransEnd(e); }              // 688-692 ⑤a
        else { this.player.doEnvTrans(trans); transWait = true; }                          // 696-697 ⑤b
    }
    this.player.updateMsg();                                  // 701
    if ("wait" in elm)     this.envWait(elm.wait, transWait); // 703-706 ⑥ 等待
}
%%%

### 4.3 `update` 数组的条目（`envenv.nut:463-536 objUpdate()`）

**① 短数组 —— 对象生命周期**（`envenv.nut:474-508`）

| 形态 | 全库次数 | 引擎 | 说明 |
|---|---|---|---|
| `["init", nostopbgm]` | **178** | `479 envInit({nostopbgm = work[1]})` | 清空所有环境对象（`nostopbgm` 为真时保留循环 BGM，`envenv.nut:624-634`） |
| `["del", 名字]` | **2,026** | `486 removeObject(work[1])` | 删除对象 |
| `["new", 名字, 类名]` | **2,289** | `490 createObject(work[1], work[2])` | 新建对象 |
| `["ren", 旧名, 新名]` | 0 | `494 renameEnvObject` | 改名（官方未用） |
| `["swp", 名A, 名B]` | 0 | `498 swapEnvObject` | 交换（官方未用） |
| `["tag", {tagname,…}]` | **1** | `502 player.onTag(work[1])` | 触发 `tag_<tagname>`（`envplayer.nut:4504-4519`）。全库唯一一次的值：`{"runLineStr":"[stopaction]","taglist":["tagname"],"tagname":"stopaction"}` → 实际触发 `tag_stopaction` |

> 上表次数按 `lines` 内**全部**生命周期短数组统计（即 `update` + `pretrans` 两处）；只数 `update` 的话是 `del` 2,023 / `new` 1,728 / `init` 178 / `tag` 1。
>
> 实测 `["init", …]` 的第 2 元素 **178/178 全是数字 `0`**（即 `nostopbgm = 0/false`）—— **官方剧本从不用 `init` 保留 BGM**。

**② 对象表 —— 对象参数**（`envenv.nut:510-518`）

%%%squirrel
else if (work.name == "env")        this.camera.objUpdate(work);      // 510-512 ★ env = 相机
else if (work.name in this.objects) this.objects[work.name].objUpdate(work);  // 514-517
%%%

对象参数表就是「`class` / `name` / `showmode` / `action` / `redraw` / `trans` / `link` / `type` / `hideact`」那一套，见 §5.1-§5.8。

### 4.4 `delayrun` —— 延迟执行

%%%
["delayrun", <延迟>, "<指令名>", "<键>", <值>, …]
              └ 数字(ms) 863 次 / 字符串 wNN 13 次
%%%

| 部分 | 说明 | 源码 |
|---|---|---|
| `obj[1]` 延迟 | 数字 = 毫秒；字符串 = 延迟标签 `"wNN"` | `envplayer.nut:6071-6082` 把 `obj[2..]` 拷成 `tag` 数组 → `entryDelay(obj[1], tag)` |
| `obj[2]` 指令名 | **实测恒为 `"envupdate"`**（876/876） | — |
| `obj[3]` 键 | `update` 863+13、`trans`/… | 实测 `update` 全部；其余 192 次的 `trans` 也经同一路径 |
| `obj[4..]` | 送给 `envUpdate` 的键值对 | — |

**标签形式 `wNN`** 是**延迟通道号**：

%%%squirrel
// envplayer.nut:4553-4574  entryDelay( label, tag )
if (typeof label == "integer") this.delaylist.append([this.entryDelayTime(label), tag]);  // 4555-4560
else {
    this.delaylist.append([label, tag]);                       // 4564
    if (label.charAt(0) == "w") this.delaych.append(::toint(label.substr(1)));   // 4569-4572 ★ 通道号
}
%%%

实测出现过的标签：`w2`(1)、`w6`(1)、`w7`(1)、`w10`(1)、`w11`(1)、`w13`(1)、`w23`(1)、`w29`(1)、`w37`(1)、`w41`(4)。
数字延迟实测 863 次，取值 `50 … 10000`，最常见 `1000`(90)、`1500`(74)、`300`(73)、`400`(41)、`500`(37)。

> `entryDelay` 内部把延迟时间**排序插入** `delaytimes`（`envplayer.nut:4536-4551`），
> 由 `updateDelay`（`4596`）按帧推进；到点后 `extractDelay`（`4576`）取出 tag 执行。

### 4.5 单指令参数

| 指令 | 形态 | 次数 | 引擎 |
|---|---|---|---|
| `["msgoff"]` | len1 | 647 | `envplayer.nut:6384` → `msgoff(getint(elm,"time",MSGFADETIME))`，`MSGFADETIME = 500`（`2537`） |
| `["wait","time","1000"]` | len3 | 156 | `envplayer.nut:6401`；若 `elm.mode == "until"` 则用 `timeOrigin + time`（`6406-6419`） |
| `["wait","time","1000","sync","true"]` | len5 | 78 | `sync` 被忽略（`tag_wait` 不读它）；`time` 取值 `"100"`…`"12000"` |
| `["stopaction"]` | len1 | 47 | `envplayer.nut:6283` → `stopAllActions(!("all" in elm) \|\| toint(elm.all) != 0)`，故无参 = 停全部 |
| `["stopaction","delayrun","4000"]` | len3 | 7 | 组装成 `{delayrun:"4000"}`，`all` 不存在 → 仍停全部 |
| `["stopaction","sync","true"]` | len3 | 1 | 同上 |
| `["sysmovie","file","PM_MV001"]` | len3 | 25 | `envplayer.nut:6490`：`cancelPlayMode(16)` + `playMovie(file)`；`file` 键也可写 `storage` |
| `["meswinload","page","both"]` | len3 | 178 | ⚠️ **无处理函数 = 空操作**（§4.1） |
| `["l"]` | len1 | 1 | `envplayer.nut:6521 tag_l` → `delayinit(); if (!isSkip()) this.waitKey();` **等一次按键**。全库唯一一次：**`pm2-05.txt/*selectA1` 的第 13 个元素** |

### 4.6 `envupdate.wait` 的结构

%%%squirrel
// envenv.nut:538-558 createWait / 560-614 envWait
foreach( e in wait.list ) { … this.objects[e.name].createWait(e.mode) … }   // 564-572
local canSkip = ::getval(wait, "canskip", true);                            // 576
… this.player.waitTime(wait.wait, canSkip) …                                // 600-603
if ("del" in wait) foreach( name in wait.del ) this.removeObject(name);     // 607-613
%%%

| 键 | 全库次数 | 说明 |
|---|---|---|
| `list` | 3,016 | 等待项数组 |
| `list` + `wait` | 1 | 额外等待固定时长 |
| `canskip` | 0（靠默认 `true`） | — |
| `del` | 0 | 引擎支持 |

**`list` 条目**（全库 4,591 项）：

| 形态 | 次数 | 含义 |
|---|---|---|
| `{"mode":1,"name":…}` | **1,813** | 等待该对象**消失**完成 |
| `null` | **1,468** | 占位，跳过 |
| `{"mode":0,"name":…}` | **1,310** | 等待该对象**出现**完成 |

`name` 取值实测：`env`(相机, mode0 887 / mode1 0)、`bg`(594/39)、`ev`(349/49)、
`アイラ`(263/136)、`ミチル`(92/35)、`カヅキ`(88/18)、`エル`(77/21)、`ザック`(65/25)、
`コンスタンス`(52/17)、`シェリー`(40/14)、`ヤスタカ`(40/5)、`レン`(35/11)、`タカオ`(33/8)、
`アンディ`(19/8)、`萌葱博士`(18/9)、`ミキジロウ`(13/4)、`マーシャ`(9/6)、`サキコ`(9/5)、
`サラ`(6/4)、`ソウタ`(4/3)、`チェルシー`(4/2)、`チヅ`(1/2)、`ニーナ`(1/1)、`bgm`(0/1)、`se`(1/0)

---

## 5. 枚举总表

### 5.1 类名（`classlist.scn.m.json`，16 类）

来源：`GUI/资源/scenario/classlist.scn.m.json` 的 `list` 与 `map`。
引擎读取：`envenv.nut:284 getClassInfo(cname)`（`envplayer.nut:1300`）→ `world.nut:1416-1421`。

| # | `name` | `type` | `cameraMode` | `flag` | `parent` | 其它关键键 | **剧本里出现过？** |
|---|---|---|---|---|---|---|---|
| 0 | `layer` | dlayer | **65** | 0 | | `zorderMove:0 zorderZoom:0` | ✅ **207** |
| 1 | `zlayer` | dlayer | **79** | — | | `zorderMove:1 zorderZoom:1` | ❌ |
| 2 | **`character`** | dlayer | **79** | 772 | | `trans/dispTrans/dressTrans/faceTrans/poseTrans = {method:"",time:300}`、`fadeValue:300`、`initProps:{originx:0,originy:0}` | ✅ **12,259** |
| 3 | `bu` | dlayer | 79 | 772 | `character` | 同 character | ❌ |
| 4 | `emotion` | dlayer | 79 | 260 | `character` | `initProps:{order:3}` | ❌ |
| 5 | `msgwin` | layer | **80** | 8196 | | `absoluteBase:1000001`、`exclusive:1`、`msgwinMode:1`、`shiftMode:0`、`initProps:{originx:-450,originy:300}`、`resetProps:{xpos:0,ypos:0,zoom:70,zpos:0}` | ❌（用 `["msgwin",…]` 指令间接控制） |
| 6 | **`stage`** | dlayer | **71** | 322 | | `trans:"normal"`、`dispTrans:"normal"`、`zorderMove:1 zorderZoom:0` | ✅ **3,464** |
| 7 | **`event`** | layer | **67** | 65 | | `initProps:{level:4}`、`trans:"normal"` | ✅ **900** |
| 8 | `effect` | layer | 65 | 0 | | `create:1`、`initProps:{level:5}`、`trans/dispTrans:{method:"",time:500}` | ❌ |
| 9 | `movie` | layer | **67** | 0 | | `initProps:{level:5}`、`trans:"normal"` | ❌（影片走 `sysmovie` 指令） |
| 10 | `bgm` | music | — | — | | `loop:1 volume:100 eventFlag:0 playTrans:"start" stopTrans:"normal" saveFlag:"true" trans:"start" volumeName:"downbgm"` | ✅（作为 data 三元组的类名） |
| 11 | `loopse` | music | — | — | | `loop:1 volume:100 volumeName:"se"` | ✅ |
| 12 | `se` | sound | — | — | | `skipFlag:1 track:5 volume:100 volumeName:"se"` | ✅ |
| 13 | `bgv` | sound | — | — | | `skipFlag:1 track:5 volume:100 volumeName:"bgv"` | ❌ |
| 14 | `base` | layer | **67** | 258 | | `initOptions:{center:1}`、`initProps:{origin:1}` | ❌ |
| 15 | `clayer` | layer | **67** | 772 | | `initOptions:{center:1}`、`initProps:{origin:1}`、`trans/dispTrans:{method:"",time:300}`、`fadeValue:300` | ❌ |

**对象参数表里实际出现的 `class` 只有 4 个**（`F2.data[*][1]` 的取值，全库 16,830 次）：

| `class` | 次数 |
|---|---|
| `character` | **12,259** |
| `stage` | **3,464** |
| `event` | **900** |
| `layer` | **207** |

> 其余 12 类在 182 个官方剧本里 **0 次**。但 **`bgm` / `loopse` / `se` 作为「对象参数表的类名」不出现** ——
> 它们只作为 `data` 三元组的第 2 元素（`["bgm","bgm",{…}]`）出现，走 `EnvMusicObject` / `EnvSoundObject` 分支（`envenv.nut:291-309`）。

**`classlist.map`**（类名 → 序号）：`layer`0 `zlayer`1 `character`2 `bu`3 `emotion`4 `msgwin`5 `stage`6 `event`7 `effect`8 `movie`9 `bgm`10 `loopse`11 `se`12 `bgv`13 `base`14 `clayer`15

### 5.2 `cameraMode` 是位域

`world.nut:1419-1420` 从 `classlist` 取出后直接赋给图层：

%%%squirrel
local classInfo = this.player.getClassInfo(elm.class);
this.targetLayer.cameraMode = this.cameraMode = classInfo.cameraMode;   // 1419
this.targetLayer.absoluteBase = ::getint(classInfo, "absoluteBase", 0); // 1420
::EnvObject.update(elm);                                                // 1428
this.targetLayer.actstart = true;                                       // 1429
%%%

| 位 | 值 | 已知作用 | 出处 | 含此位的类 |
|---|---|---|---|---|
| bit0 | 1 | （未逐一解出）默认位；`setCameraMode(null)` 回退 65 | `world.nut:198`、`292/314` | 65/67/71/79 |
| bit1 | 2 | （未解出） | `world.nut:278/331` | 67/71/79 |
| bit2 | 4 | z-order **透视缩放**：与 bit3 互斥地选择一种 z 缩放模式 | `world.nut:329/407-418` | 71/79 |
| bit3 | 8 | z-order 缩放第二种模式 | `world.nut:409/420-424` | 79 |
| bit4 | **16** | **该层可见性受"消息窗可见"约束** | **`world.nut:439`** | 80（`msgwin`） |
| bit5 | 32 | 与 bit4 组成 `qmode` 掩码 | `world.nut:309` | — |
| bit6 | **64** | **Y 轴翻转**（`getImagey` 取负、矩阵 `flipy()`） | **`world.nut:167/179/393/402`** | 全部含 cameraMode 的类 |

%%%squirrel
// world.nut:439  —— bit4 的确切语义
::AffineLayer.setVisible(visible && (this._msgvisible || !(this.cameraMode & 16)));
%%%

**实测取值**（`classlist` 全 16 项）：`65`(layer, effect)、`67`(event, movie, base, clayer)、`71`(stage)、`79`(zlayer, character, bu, emotion)、`80`(msgwin)。

> 既有文档写的「实测 character=79、stage=71、event/layer/base/movie=67、layer=65、msgwin=80」中
> **`layer` 是 65 不是 67**；`effect` 也是 65。完整表见上。

### 5.3 `showmode` —— 位域

%%%squirrel
// world.nut:1435 / :1506
this.visible = (elm.showmode & 1) != 0;          // ★ bit0 = 可见

// world.nut:1508（有 trans 时）
switch(elm.showmode) {
case 1: this.initTarget(); this.updateImage(elm); break;
case 2: this.updateImage(elm); break;
case 3: this.hideLayer = this.targetLayer;
        this.targetLayer = this.createLayer(this.hideLayer);   // 新建层做交叉淡变
        this.targetLayer.assignLink(this.hideLayer);
        this.targetLayer.visible = false;
        this.hideLayer.order--;
        this.updateImage(elm); break;
}
// world.nut:1555（转场结束后）
case 2: this.updateAfter(elm); this.hideLayer = this.targetLayer; this.targetLayer = null; break;
%%%

| 值 | 二进制 | bit0 可见 | bit1 转场 | 含义 |
|---|---|---|---|---|
| **0** | 00 | ✗ | ✗ | 隐藏·立刻 |
| **1** | 01 | ✓ | ✗ | 显示·立刻 |
| **2** | 10 | ✗ | ✓ | 隐藏·转场（淡出） |
| **3** | 11 | ✓ | ✓ | 显示·转场（交叉淡变） |

> **判可见一定要用 `(showmode & 1) != 0`，不要用 `== 3`。**

**实测分布**（对象参数表内，全库 20,230 次）：

| 类 | `showmode = 0` | `= 1` | `= 2` | `= 3` |
|---|---|---|---|---|
| `character` | 3,023 | 1,684 | 96 | 7,456 |
| `stage` | 6 | 848 | 0 | 2,610 |
| `event` | 104 | 128 | 0 | 668 |
| `layer` | 13 | 165 | 2 | 27 |
| 合计 | **3,146** | **2,825** | **98** | **10,761** |

另有 2,205 + 1,195 = **3,400** 个 `showmode` 出现在 `trans.begin` / `trans.end` 等子对象中（`showmode:2` 2,205 / `showmode:3` 1,195）。
> ⚠️ `begin`/`end` 子对象里的 `showmode` **不是**对象参数的 `showmode`，上表已排除它们。

### 5.4 `trans` 转场（全部键，全库 182 剧本）

> **计数口径**：本表「次数」= `lines` 内**全部** `trans` 对象之和 = 对象参数表内的 **9,898** 个 + `envupdate` 指令元素上的 **6,652** 个（后者含 `begin`/`end` 子对象 484×2）。
> 「取值枚举」来自可完整拆解的那部分（对象参数表的 `trans` 与其 `begin`/`end` 子对象）；两处取值集合一致，仅频次不同。

| 键 | 次数 | 取值枚举 | 说明 |
|---|---|---|---|
| `time` | 9,898 | 数字 `300`(6,417)、`1000`(977)、`500`(955)、`0`(336)、`800`(61)、`200`(39)、`400`(17)、`250`(16)、`700`(9)…；字符串 `"1000"`(281)、`"1500"`(195)、`"500"`(182)、`"2000"`(169)、`"3000"`(115)…；`null`×3 | 时长 ms |
| `method` | 8,729 | `"crossfade"` **5,537** / `""` **2,766** / `"universal"` **426** | 转场方式 |
| `sync` | 1,684 | 恒 `1` | 同步标记 |
| **`speed`** | **675** | 字符串 `"5"`(635)、`"2"`(16)、`"3"`(12)、`"6"`(4)、`"4"`(3)、`"8"`(2)、`"1.5"`、`"10"`、`"7"` 各 1 | **既有文档未收录** |
| `rule` | 426 | **转场遮罩图片名**：`"map18"`(295)、`"map01"`(94)、`"map501b"`(16)、`"map504a"`(8)、`"map27"`(5)、`"map02"`(3)、`"map501"`、`"map00"`、`"map31"`、`"map09"`… | 仅 `method:"universal"` 时用；`rule` 总数 426 ≈ `universal` 426 |
| **`back`** | **145** | 恒 `"true"` | **既有文档未收录**（推测「倒放遮罩」） |
| `msgoff` | 133 | `1`(89) / `"true"`(44) | 转场期间关消息窗 |
| `bgcolor` | 44 | `-16777216`(32，= 0xFF000000 黑) / `-1`(12，= 白) | 黑场颜色 |
| `blacktrans` | 44 | 恒 `1` | 黑场转场开关 |
| **`vague`** | **26** | `300`(16) / `"300"`(8) / `"600"`(2) | **既有文档未收录** |
| `begin` / `end` | 各 484 | 各含 `{bgcolor, method, msgoff, time}`（483 例）或 `{bgcolor, method, msgoff, rule, time}`（1 例） | 黑场转场（`blacktrans:1` + `begin` 同现，`envenv.nut:659-668 / 686-693`） |

典型形态：

%%%json
{"method":"crossfade","time":1000}
{"method":"crossfade","sync":1,"time":1000}
{"method":"universal","rule":"map18","time":1000}
{"method":"crossfade","speed":"5","time":300}
{"begin":{"bgcolor":-16777216,"method":"crossfade","msgoff":1,"time":1000},
 "bgcolor":-16777216,"blacktrans":1,
 "end":{"bgcolor":-16777216,"method":"crossfade","msgoff":1,"time":1000},
 "method":"crossfade","time":"2000"}
%%%

> **`posName` 与黑场无关**；`trans` 的 `begin`/`end` 是**子转场对象**，与 `envupdate` 的 `pretrans`/`update` 不同层级。

### 5.5 `action` —— 动作条目

**条目格式**（`world.nut:546-610 updateProperty()`）：

%%%squirrel
foreach( actinfo in actionList ) {
    if (actinfo == null)        { player.stopAction(target, true); player.delCopyValue(target); }  // 557-561
    else if (typeof actinfo == "integer") player.stopAction(target, actinfo != 0);                 // 562-566
    else {
        local name  = actinfo[0];      // 568
        local value = actinfo[1];      // 569
        if (typeof value == "array")   player.addAction(target, name, value);                      // 580
        else if (value != null) {
            if (typeof value != "string") {
                local time  = actinfo.len() > 2 ? actinfo[2] : 0;   // 586 ★ 第 3 槽 = 时间
                local accel = actinfo.len() > 3 ? actinfo[3] : 0;   // 587 ★ 第 4 槽 = 加速度
                player.setProperty(target, name, value, time, accel);
            }
            else if (value.charAt(0) == "#")                        // 599 ★ "#xxx" = 字符串属性
                player.setProperty(target, name, value.substr(1));
        }
    }
}
%%%

**实测条目形态**（全库）：

| 形态 | 次数 | 说明 |
|---|---|---|
| `null` | **5,739** | 停止全部动作 + 清拷贝值 |
| 2 元 `[属性, 值]` | **40,086** | 立即设值 |
| 3 元 `[属性, 值, 1 或 0]` | **6,112** | 第 3 槽实测**只有 `1`（5,961）与 `0`（151）** |
| 4 元 | **0** | 官方剧本**从不使用** 4 元形态 |
| 整数（如 `0`/`1`） | **0** | 引擎支持，官方未用 |

> ⚠️ 3 元形态的第 3 槽按 `world.nut:586` 是 **time**，但官方取值只有 0/1 ——
> 且 3 元**只与数组值（动画序列）同现**（`xpos`/`ypos`/`visvalue`/`zoomx`/`zoomy`/`camerax`/`cameray`）。
> 按 `world.nut:580` 的分支，数组值时**根本不读第 3 槽**。所以这 6,112 个 0/1 是**引擎不读的冗余字段**（语义未解出）。

**属性名全集**（**14 个**，全库 **51,937** 条 `action` 条目 = 46,198 条数组条目 + 5,739 条 `null`）：

| 属性 | 次数 | 值类型分布 | 含义 |
|---|---|---|---|
| `zpos` | **12,572** | number 12,570 / array 2 | 深度 |
| **`$lip`** | **9,137** | string 9,125（`"$lip<角色名>"`）/ number 12 | 口型缩放目标 |
| `xpos` | **8,013** | number 6,141 / array 1,872 | 水平位置 |
| `order` | **6,031** | 恒 number（`-2…5+`） | 叠放顺序 |
| `ypos` | **4,950** | number 2,702 / array 2,248 | 垂直位置 |
| `visvalue` | **2,479** | array 1,629 / number 850 | 可见度动画 |
| **`leveloffset`** | **1,997** | **恒空串 `""`** | 源码 0 命中，遗留字段 |
| `zoomx` | 290 | number 149 / array 141 | 横向缩放 |
| `zoomy` | 290 | number 149 / array 141 | 纵向缩放 |
| **`camerax`** | **168** | array 119 / number 49 | **相机 X**（既有文档未收录） |
| **`cameray`** | **166** | array 118 / number 48 | **相机 Y** |
| **`fade`** | **68** | number 57 / array 11 | **淡入淡出值** |
| `flipx` | 35 | number | 左右翻转 |
| `rotate` | 2 | number 1 / array 1 | 旋转 |

**`$lip` 的取值**是 `"$lip" + 角色内部名`，共 21 种：
`$lipアイラ`4,463、`$lipミチル`939、`$lipエル`758、`$lipカヅキ`712、`$lipザック`373、
`$lipシェリー`314、`$lipヤスタカ`298、`$lipコンスタンス`275、`$lipタカオ`183、`$lipレン`162、
`$lip萌葱博士`143、`$lipアンディ`103、`$lipマーシャ`78、`$lipサキコ`77、`$lipソウタ`73、
`$lipミキジロウ`59、`$lipサラ`47、`$lipチェルシー`46、`$lipチヅ`16、`$lipニーナ`6
（`$lip` 在 39 个 .nut 里 0 命中 → 由原生层处理）

### 5.6 动画序列（`value` 是数组时）—— 步（step）的键与 handler

%%%json
["ypos", [
  {"accel":1, "handler":"MoveAction", "time":500, "value":"0"},
  {"handler":"wait"}
]]
%%%

**步的键全集**（全库 47,440 次键出现；其中 `handler` 11,065 次 ⇒ 至少 11,065 个步对象）：

| 键 | 次数 | 说明 |
|---|---|---|
| `handler` | **11,065** | 动作处理器（见下表） |
| `time` | **10,311** | 时长（帧） |
| `value` | **8,700** | 目标值；可带 `@` 引用与相对量（`"@+15"`、`"@-300"`、`"@+10,@,@+10,@…"`） |
| `accel` | **6,140** | 加速度（见下表） |
| `speed` | 3,826 | 播放速度 |
| `delay` | 2,358 | 起始延迟 |
| `vibration` | 1,508 | 振动幅度（`RandomAction` 系） |
| `cycle` | 990 | 周期（`SinAction` 系） |
| `start` | 861 | 起始值 |
| `angvel` | 736 | 角速度（旋转系） |
| `waittime` | 518 | 每次振动的等待（`RandomAction`，`action.nut:1547`） |
| `mag` | 234 | 振幅（`RandomAction`） |
| `nowait` | 151 | 不等本步（`action.nut:407/419/439`） |
| `spline` | 41 | `"true"` → `PathAction` 走样条 |
| `distance` | 1 | — |

**`handler` 枚举**（全库 11,065 次，**5 种**）：

| `handler` | 次数 | 实现 | 基类 |
|---|---|---|---|
| **`MoveAction`** | **8,618** | `action.nut:1242` `class this.MoveAction extends AbsoluteActionHandler` | Absolute |
| **`SinAction`** | **990** | `action.nut:1699` `extends TrigonoAction`（`1647`）← `VibrateAction`（`1509`） | Relative |
| **`wait`** | **857** | 不是 handler 类 —— `action.nut:784 case "wait": this.addWait(getval(action,"time"), getval(action,"speed"))` | — |
| **`RandomAction`** | **518** | `action.nut:1528` `extends VibrateAction` | Relative |
| **`PathAction`** | **82** | `action.nut:1385` `extends MoveAction` | Absolute |

> **既有文档只列了 `MoveAction`/`SinAction`/`PathAction`；实测还有 `RandomAction`（518 次）与 `wait`（857 次）。**

**`action.nut` 里定义的全部 handler 类**（引擎支持但官方未用）：
`DefaultAction`(1225)、`MoveAction`(1242)、`PathAction`(1385)、`LoopMoveAction`(1452)、
`VibrateAction`(1509)、`RandomAction`(1528)、`SquareAction`(1579)、`TriangleAction`(1605)、
`TrigonoAction`(1647)、`SinAction`(1699)、`CosAction`(1713)、`FallAction`(1727)、
`RandomFlipAction`(1752)、`CopyValueAction`(1868)、`EvalAction`(1925)。
另有索引 **`"loop"`**（`action.nut:780 case "loop"` → `addLoop(loop, count)`）与 **`"wait"`**（`784`）两个**非类**的特殊 handler 名。

**`handler` 省略时**默认为 `MoveAction`：`action.nut:731-733 / 752`。
**`handler` 是字符串时**走 `::eval(action.handler)`（`action.nut:743`），因此也支持表达式。

**`accel` 枚举**（全库 6,140 次）：

| 值 | 次数 | 形式 |
|---|---|---|
| `-1` | 2,650 | 数字 |
| `"acdec"` | 2,250 | 字符串（减速） |
| `1` | 1,152 | 数字 |
| `"-1"` | 85 | 字符串 |
| `"1"` | 2 | 字符串 |
| `"2"` | 1 | 字符串 |

> 既有文档提到「源码 `basicpicture.nut:1114-1118`」——另有其它字符串常量未逐一列出，**未解出**完整名字表。

### 5.7 `redraw`

**键全集（全库只有 3 个）**：

| 键 | 次数 | 实测取值 |
|---|---|---|
| `disp` | 13,586 | **恒 `2`（13,586/13,586）** |
| `imageFile` | 13,586 | 见 §5.8 |
| `posName` | 13,586 | `null` 4,302 / 字符串 9,284 |
| `clip` | **0** | ⚠️ **官方剧本从不出现**（引擎 `world.nut:1403-1409` 支持） |

> 顺序恒为 `disp → imageFile → posName`（三个键**永远同时出现**，无一缺失）。
> `posName` **引擎 0 命中**（39 个 .nut 全库无 `posName`）→ 纯遗留字段。

**`posName` 取值枚举（25 种）**：

| 值 | 次数 | 值 | 次数 | 值 | 次数 |
|---|---|---|---|---|---|
| `null` | 4,302 | `"前"` | 2,380 | `"出右"` | 1,366 |
| `"中"` | 1,297 | `"手前"` | 1,151 | `"出左"` | 1,145 |
| `"左"` | 453 | `"右"` | 447 | `"出"` | 141 |
| `"右中"` | 119 | `"左中"` | 113 | `"奥"` | 111 |
| `"立ち上がり"` | 75 | `"消"` | 72 | `"立ち上がり遅"` | 70 |
| `"出右遅"` | 62 | `"立ち上がり速"` | 54 | `"出左遅"` | 52 |
| `"右奥"` | 45 | `"左奥"` | 37 | `"出右速"` | 30 |
| `"出左速"` | 28 | `"消右"` | 24 | `"左外"` | 8 |
| `"右外"` | 4 | | | | |

> 从命名看 `posName` 是**旧的"站位名"枚举**（前/中/手前/奥/出左/出右…），KaledoADV 旧版靠它定位，
> 本作改由 `action` 的 `xpos/ypos/zpos` 精确定位，于是 `posName` 退化成了注释。

### 5.8 `imageFile` 与 `options`

**两种形态**（`envenv.nut:369-387 evalImageFile()`）：

| 形态 | 次数 | 键 |
|---|---|---|
| 对象 | **10,718** | `file`(10,718) + `options`(6,524，可选) |
| **数组（条件选择）** | **2,868** | 每项含 `file` + `options` + 可选 `eval` |

%%%squirrel
// envenv.nut:369-387  —— ★ 取"最后一个匹配项"，不是第一个
function evalImageFile( imageFile ) {
    if (typeof imageFile == "array") {
        foreach( file in imageFile )
            if (!("eval" in file) || this.player.eval(file.eval, false)) return file;   // 373-379
        return imageFile[imageFile.length - 1];                                          // 381 ★ 兜底取最后一项
    }
    return imageFile;
}
%%%

%%%json
"imageFile": [
  {"eval":"f.costume==4","file":"pm_ev065ae_2e6b94dd…"},
  {"eval":"f.costume==5","file":"pm_ev065af_2e6b94dd…"},
  {"file":"pm_ev065ad"}
]
%%%

扩展名分支 `envenv.nut:434`：`psb` / `mtn` → E-mote；含 `movie` 键 → 影片。

**`options` 键全集**（全库 6,524 个 options）：

| 键 | 次数 | 取值枚举 | 说明 | 源码 |
|---|---|---|---|---|
| **`face`** | **6,369** | 见下表（100+ 种） | `"目_X:口_Y"` | `basicpicture.nut:1725/1746-1781` |
| **`resolution`** | **1,820** | `150`(1,025) / `66`(776) / `160`(19) | **百分比缩放**，引擎 `/100.0` | `basicpicture.nut:632-634 / 2119-2121` |
| **`chara`** | **155** | 恒 `"エモーション画像"` | E-mote 角色图 | — |
| **`motion`** | **155** | `"PM_EM003"`(45) `"PM_EM007"`(36) `"PM_EM002"`(28) `"PM_EM008"`(22) `"PM_EM004"`(14) `"PM_EM005"`(4) `"PM_EM006"`(4) `"PM_EM001"`(2) | E-mote 动效 | — |
| **`afy`** | **77** | `359`(19) `332`(18) `346.8`(16) `334.5`(14) `402`(6) `393`(2) `627`(2) | 图片锚点 Y | `basicpicture.nut:2125` |
| **`afx`** | **0** | — | ⚠️ **官方剧本从不出现**（引擎支持） | `basicpicture.nut:2124` |
| `variables` | **0** | — | 官方剧本不从 `options` 里给（`world.nut:123` 支持） | — |

> 实测规律：`afy` 按立绘固定、**`afy` 与 `afx` 从不同时出现**（0 张两者都有），且 `afy ≈ lipdiff.y`。
> 详见 [docs/剧本命令与参数参考.md](剧本命令与参数参考.md) §7.3。

**`face` 的格式与解析**：

%%%squirrel
// basicpicture.nut:1744-1781
if (_face != null) {
    local f = _face.split(":");                 // 1746  "目_通常:口_通常" → ["目_通常","口_通常"]
    foreach( v in f ) {
        local e = this._eye > 0 ? v + this._eye : v;    // 1750 带编号变体
        local l = this._lip > 0 ? v + this._lip : v;    // 1751
        if (e in eyemap)      eyeno = eyemap[e];        // 1753-1756 ★ 先查眼表
        else if (l in lipmap) lipno = lipmap[l];        // 1757-1760 ★ 再查口表
    }
    if (eyeno == null) { … 用整串 _face 再查一次 eyemap … }   // 1763-1771
    if (lipno == null) { … 用整串 _face 再查一次 lipmap … }   // 1773-1781
}
%%%

> **不是"位置对应"**：两段都会在 `eyemap` 和 `lipmap` 里各查一遍，谁命中算谁。
> 所以 `"目_微笑み:口_通常"` 这种**眼口不同名**的组合是完全合法的（实测 147 次）。

**`face` 取值（Top 30 / 全库 6,369 次，约 100 余种）**：

| 值 | 次数 | 值 | 次数 | 值 | 次数 |
|---|---|---|---|---|---|
| `目_通常:口_通常` | 1,455 | `目_笑顔:口_笑顔` | 916 | `目_微笑み:口_微笑み` | 365 |
| `目_怒り:口_怒り` | 265 | `目_苦笑:口_苦笑` | 245 | `目_困惑:口_困惑` | 240 |
| `目_悲しみ:口_悲しみ` | 223 | `目_ニヤニヤ:口_ニヤニヤ` | 195 | `目_真剣:口_真剣` | 177 |
| `目_興奮:口_興奮` | 164 | **`目_微笑み:口_通常`** | 147 | `目_不機嫌:口_不機嫌` | 116 |
| `目_泣き:口_泣き` | 113 | **`目_照れa:口_照れ`** | 106 | `目_嬉しい:口_嬉しい` | 102 |
| `目_驚き:口_驚き` | 101 | `目_焦り:口_焦り` | 98 | `目_ドヤ顔:口_ドヤ顔` | 83 |
| `目_怒り２:口_怒り２` | 78 | `目_感傷的:口_感傷的` | 68 | `目_呆れ:口_呆れ` | 66 |
| **`目_困惑:口_笑顔`** | 63 | `目_落ち込み:口_落ち込み` | 60 | `目_照れ:口_照れ` | 59 |
| `目_通常１:口_通常１` | 50 | `目_怪しむ:口_怪しむ` | 48 | `目_にやり:口_にやり` | 47 |
| `目_ショック:口_ショック` | 45 | `目_不満げ:口_不満げ` | 42 | `目_怒り１:口_怒り１` | 37 |

**眼/口标签去重后**：眼 `目_<情绪>`、口 `口_<情绪>`，情绪名集合约 60 个
（通常 / 笑顔 / 微笑み / 怒り / 怒り１ / 怒り２ / 苦笑 / 困惑 / 悲しみ / ニヤニヤ / 真剣 / 興奮 / 不機嫌 /
泣き / 照れ / 照れa / 照れb / 嬉しい / 驚き / 焦り / ドヤ顔 / 感傷的 / 呆れ / 落ち込み / 通常１ / 通常２ /
怪しむ / にやり / ショック / 不満げ / 心配 / 退屈 / 不安 / 寂しげ / 暴走１ / 恥ずかしい / 目閉じ / 激怒 / ニコニコ …）。

**立绘差分的 3 种烘焙模式**（`basicpicture.nut:1721-1930 _updatePicture()`）：

| 模式 | 触发条件 | 说明 |
|---|---|---|
| **A** | 有 `eyemap` 或 `lipmap` | 眼、口**分离差分**（最常见） |
| **B** | 有 `facemap` + `diff` | **整脸差分**（拼图式贴 5 块） |
| **C** | 只有 `diff` | 单一差分块：`dx = (diffbase ?? crop.w) + 1`、`dy = 1` |

格子定位（三模式通用，`basicpicture.nut:1805-1811`）：**列优先 + 每格 2px 间隙 + 源坐标 +1**

%%%squirrel
local dh = ediff.h + 2;                        // 格子高 = 差分高 + 2
local dw = ediff.w + 2;                        // 格子宽 = 差分宽 + 2
local hc = ::toint(this._image.height / dh);   // 一列几格
local fx = ::toint(eyeno / hc);                // 列号
local fy = eyeno % hc;                         // 行号
edx = root.eyediffbase + dw * fx + 1;
edy = dh * fy + 1;
%%%

**`options` 之外、引擎会读的字段**（`basicpicture.nut`）：
`eyemap / lipmap / eyediff / eyediffbase / lipdiff / lipdiffbase / facemap / diff / diffbase / eyereg / eyeno / lipno / faceno / _face / _faceover / _eye / _lip`

### 5.9 `msgoff` 与 `MSGWIN_TYPES`

| 位置 | 取值 | 次数 |
|---|---|---|
| `["msgoff"]` 指令元素 | — | 647 |
| `envupdate` 的 `msgoff` 键 | `"true"` 1,287 / `1` 360 | 1,647（含子对象） |

引擎只判「键是否存在」：`envenv.nut:641-644` `if ("msgoff" in elm) this.player.tag_msgoff();`（值不参与判断）。

**`MSGWIN_TYPES`**（`envplayer.nut:2532-2536`）：

%%%squirrel
MSGWIN_TYPES = [ "MSGWIN", "NOVEL", "CENTER" ];
MSGFADETIME = 500;                                  // 2537
%%%

用法 `envplayer.nut:2910-2932 setMsgType(type)`：整数按上表索引；越界回退 `"MSGWIN"`。由 `["msgwin","type",n]` 指令（`envplayer.nut:6357-6360`）触发 —— **官方剧本 0 次**。

### 5.10 `selectInfo` / `selects` / `nexts`

**`selectInfo.type`**（全库 163 个场景有 `selects`）：

| 值 | 次数 | 含义 |
|---|---|---|
| `{}`（无 `type` 键，`Object.keys = []`） | **94** | 普通选项 |
| `"okigae"` | **23** | 换装 |
| `"schedule"` | **23** | 日程 |
| `"skinship"` | **23** | 亲密接触 |

**`selects` 条目形态**：

| 键集合 | 次数 |
|---|---|
| `exp, render, selidx, text` | **345** |
| `render, selidx, storage, target, text` | **188** |
| `render, selidx, text` | **69** |

**`nexts` 是数组，每个元素是"一条候选跳转"**（`envplayer.nut:5278 doNext(nextList)`）。
全库 686 条，4 种形态：

| 形态 | 次数 | `type` | 说明 |
|---|---|---|---|
| `{storage, target, type}` | **442** | 恒 `0` | 跳到指定文件的指定标签 |
| `{evalstorage, type}` | **138** | 恒 `0` | 由变量决定文件（例 `{"evalstorage":"f.to_skinship"}`） |
| `{eval, storage, type}` | **74** | 恒 `0` | 表达式 + 文件（例 `{"eval":"f.michiru >= f.kaduki && …"}`） |
| `{storage, type}` | **32** | 恒 `0` | **无 `target` = 进入下一个剧本文件** |

> **`nexts` 是"按顺序求值的候选列表"**：`pm01_08b.txt` 一条 `nexts` 里放 4 条带 `eval` 的分支（**实测全库唯一 1 例 4 元素**）。
> `type` 在 686/686 条里**恒为 0** → 该字段目前是常量。
> `target` 为整数的路径（`envplayer.nut:5591-5597`）会走 `loadSceneLine(target)` + `goToLine(target)` —— 这是 `F5`(`obj[4]`)、`firstLine` 被读的场合。

### 5.11 `OBJ` 节点的 `data` 三元组格式

%%%json
["<对象名>", "<类名>", { …对象参数… }]
%%%

源码：`envenv.nut:105/144/192/280 createEnvObject(name, cname)`。

| 槽 | 名称 | 说明 |
|---|---|---|
| 0 | `name` | 对象名（`bg` / `bgm` / `アイラ` / `layer=0` …）。**`env` 保留给相机**（`envenv.nut:510`） |
| 1 | `class` | 类名，取 `classlist`（§5.1） |
| 2 | params | 对象参数表，见下 |

**params 的键**（按 `class` 分，全库）：

| 键 | character | stage | event | layer | 说明 |
|---|---|---|---|---|---|
| `class` | 12,259 | 3,464 | 900 | 207 | 冗余回填 |
| `name` | 12,259 | 3,464 | 900 | 207 | 冗余回填 |
| `showmode` | 12,259 | 3,464 | 900 | 207 | **必填**（§5.3） |
| `type` | 12,259 | 3,464 | 900 | 207 | **恒 `null`** |
| `action` | 12,239 | 3,461 | 897 | 202 | §5.5 |
| `redraw` | 9,140 | 3,458 | 796 | 192 | §5.7 |
| **`link`** | 7,622 | 734 | 372 | - | **恒 `null`**（引擎支持 `world.nut:1464-1481`） |
| `trans` | 6,747 | 597 | 351 | - | §5.4 |
| `hideact` | 184 | - | - | - | 隐藏旧层时的动作（`world.nut:1452/1575`） |

**其它引擎支持、剧本未用的 params 键**（`world.nut / envenv.nut`）：`replay`、`update`（bgm/se/lse 用）。
**`["init",0]` 之外**，官方剧本里 `["init", …]` 的第 2 元素恒为 `0`。

### 5.12 `texts` 行（6 元）

| 槽 | 键（`convertSceneText` 里的字段名） | 含义 |
|---|---|---|
| 0 | `name` | 说话人内部名，`null` = 旁白 |
| 1 | `disp` | **显示名覆盖**（`envplayer.nut:130`） |
| 2 | `text` | 正文 |
| 3 | `voice` | 语音数组或 `null`；数组时含 `labels/name/pan/time/type/voice/vols` |
| 4 | `flag` | **flag 位域**（§3.7），`envplayer.nut:105` |
| 5 | `state` | `{data, env}`，本句时舞台上的演出（`envplayer.nut:108`） |

%%%squirrel
// envplayer.nut:105-117
local flag = array[4];      ret.flag   <- flag;
                            ret.indent <- flag & 128 ? (flag & 256 ? -1 : 1) : 0;
                            ret.state  <- array[5];
if (array.len() > 6) ret.nowaitTime <- array[6];   // 110-112 ★ 第 7 槽可选
else                 ret.nowaitTime <- 0;          // 116
%%%

> 引擎**支持** 7 元（第 7 槽 `nowaitTime`，缺失默认 0），但**官方 182 剧本里 23,043 行全部是 6 元**（0 例 7 元）。
> 多语言形态（`[2]` 为数组、走 `parseLangTextName` `envplayer.nut:123-140`）在官方日语版里 **0 例**。

### 5.13 其它枚举常量（扫描中发现的）

| 常量 | 值 | 出处 |
|---|---|---|
| `MSGWIN_TYPES` | `["MSGWIN","NOVEL","CENTER"]` | `envplayer.nut:2532` |
| `MSGFADETIME` | `500` | `envplayer.nut:2537` |
| `DEFAULT_CANCEL_SKIP_FLAG` / `DEFAULT_CANCEL_AUTO_FLAG` | `2` / `0` | `envplayer.nut:2538-2539` |
| `CONFIRM_QSAVE` | `true` | `envplayer.nut:2540` |
| `SELECT_TEXT_FONTSIZE` / `SELECT_TEXT_RUBYSIZE` | `16` / `8` | `envplayer.nut:2541-2542` |
| `SELECT_TEXT_COLOR` / `SELECT_TEXT_SHADOWCOLOR` | `4294967295` / `4278190080` | `envplayer.nut:2548-2549` |
| `getVoiceLevel`（覆写） | `[0, 0.5]` → 口型阈值 | `override.nut:184` |
| `cameraMode` 默认 | `65` | `world.nut:9 / 61 / 198` |
| `redraw.disp` | 恒 `2` | 全库 13,586/13,586 |
| `trans.time` 默认量级 | `300`（交叉淡变出厂值，见 `classlist.trans.time = 300`） | `classlist.scn.m.json` |
| `delayrun` 时间单位 | **毫秒（ms）** | `envplayer.nut:4536-4551`（与 `timeOrigin` 同单位） |
| `trans.time` 单位 | **毫秒（ms）** | — |
| 动画 `time` 单位 | **帧**（60 fps） | [docs/剧本口型与语音条目报告.md](剧本口型与语音条目报告.md) |

---

## 6. 引擎读取点总表（哪些槽真的被读）

**`lines` 的三条遍历路径 + 它们的实际读取面**（**这是本文最该记住的表**）：

| 路径 | 位置 | 读 `lines` 的什么 |
|---|---|---|
| **主执行循环** `sceneMain()` | `envplayer.nut:6024-6089` | 元素类型三分支：`integer` → `obj` 作文本号（`6042`）；`string` → `setSystemFlag`（`6062`）；`array` → `typeof obj[0]=="integer"` 时读 **`obj[0]`(6068) 与 `obj[4]`(6069)**；`obj[0]=="delayrun"` 时读 `obj[1]`/[`2..`]（`6071-6081`）；否则 `doTag(obj)`（`6085`） |
| **按文本号定位** `goToText()` | `envplayer.nut:3852-3877` | **`obj[0]`(3864)、`obj[2]`(3864)、`obj[1]`(3866)、`obj[4]`(3870)** |
| **按行号定位** `goToLine()` | `envplayer.nut:3880-3903` | **`obj[0]`(3895)、`obj[4]`(3895/3901)、`obj[1]`(3897)** |
| 按节点号恢复演出 | `envsystem.nut:540 / 555-578` | `obj[0]`(542/576)、`obj[1]`(544/578)；另一分支经裸整数取 `texts[obj-1][5]`(563-567) |
| 存档扫描 | `savesystem.nut:3586-3603` | 只判「`lines[i]` 是不是字符串」(3596) |
| 章节读完 | `envplayer.nut:6001-6013` | 只判字符串 |
| 消息区溢出报错 | `envplayer.nut:7443-7488` | `curLine = obj[4]`(7464) → 报错里打印行号 |
| `restore()` | `envplayer.nut:3831` | `this.curLine = obj[4]` |

**逐槽结论**：

| 槽 | 引擎读？ | 证据 |
|---|---|---|
| `F1` | ✅ | `envplayer.nut:6068 / 3895 / 3864`；`envsystem.nut:542 / 576` |
| `F2` | ✅（数字经裸整数；对象经 `restore`） | `envplayer.nut:6042 / 3866 / 3897` |
| **`F3`** | ✅ | **`envplayer.nut:3864`** |
| `F4` | ❌ | 39 个 .nut 全库无 `obj[3]`；仅 `actinfo[3]`（另一结构，`world.nut:587`） |
| **`F5`** | ✅ | **`envplayer.nut:6069 / 3895 / 3901 / 3831 / 3870 / 7464`** |
| `F6` | ❌ | 全库无 `obj[5]` |
| `F7` / `F8` | ❌ | 全库无 `obj[6]` / `obj[7]` |

---

## 7. 未解出清单

| # | 项 | 卡在哪里 |
|---|---|---|
| 1 | **`F4 = 1` 的末节点判据** | 「355 个场景末节点带 `F4=1`、360 个不带」的分界找不到任何相关字段（与 `nexts`/`selects`/`texts` 存在性交叉统计均无强相关）。引擎 0 命中 → 无源码可查 |
| 2 | **`F5` 的生成规则** | 已确认它是**非递减的源行号**且被引擎当行号用，但「为什么这一句是第 2109 行」取决于原始 `.ks` 源码排版，编译规则未解出 |
| 3 | **`firstLine` 的生成规则** | `firstLine - 上一场景末节点 F5` 分布是 `0:211, 2:164, 3:53, 4:27, 5:11, 6:18, 7:34, 1:2, 8:1, 9:4, 10:11, 11:1`，**不是常数**。可确证的只有「**同一文件内严格递增**」（182/182）——这已足够让 `findSceneLine` 正确工作 |
| 4 | **`F3 = null` 但后面还有 TEXT 节点的 404 例** | 占 23,043 的 1.8%；推测与编译器的场景分段/可选分支裁剪有关，但找不到判据 |
| 5 | **`action` 3 元形态第 3 槽（0/1）** | 按 `world.nut:586` 是 `time`，但只在数组值（动画序列）时出现，而数组值分支（`world.nut:580`）**根本不读第 3 槽**。是冗余还是另有原生读取点，未解出 |
| 6 | **`["l"]` 指令** | 语义已确证（`envplayer.nut:6521` = 等一次按键），但**全库仅 1 次**（`pm2-05.txt/*selectA1` idx=13），为什么只在那里用，未知 |
| 7 | **`meswinload` 无处理函数** | 178 次全是空操作。是 PC 移植删了实现、还是数据来自别的平台版本，未知 |
| 8 | **`["tag", {tagname}]`** | 值已确证（`{"runLineStr":"[stopaction]","taglist":["tagname"],"tagname":"stopaction"}`），但**为什么全库只用 1 次**、以及 `runLineStr`/`taglist` 两个键是否被引擎使用，未解出 |
| 9 | **`leveloffset`** | 值恒为空串 `""`；39 个 .nut **0 命中** |
| 10 | **`redraw.disp`（恒 2）** | 与 `convertSceneText` 里的 `disp`（显示名）应非同物；`world.nut:1396-1413` 只读 `clip` 与 `imageFile`，**不读 `disp`、不读 `posName`** |
| 11 | **`trans.back` / `trans.vague` / `trans.speed`** | 实测存在（145 / 26 / 675 次），但本次未在源码中定位读取点，语义待查 |
| 12 | **`accel` 字符串全集** | 实测只用 `"acdec"`；源码里的其它名字表未列全 |
| 13 | **`cameraMode` bit0 / bit1 / bit5** | 已知读取点 `world.nut:278/292/309/314/331`，具体语义未逐一解出 |
| 14 | **`nexts.type`** | 686/686 恒为 `0`，无法从数据侧反推枚举 |
| 15 | **裸字符串的语义** | 已确证引擎行为（`setSystemFlag(name,true)`），但「为什么把 CG/BGM 解锁标记编进 `lines`」无源码佐证 |

---

## 8. 与既有文档的差异汇总

| 既有文档的表述 | 本文实测/源码结论 |
|---|---|
| 节点八元组（REF 与 OBJ 只差第 1 槽） | **长度由 `F3` 决定**：`F3=null` → 5 元（4,707 个），`F3` 有值 → 8 元（23,043 个）。OBJ 节点**同样两种长度都有**（5 元 2,497 / 8 元 2,210） |
| `F3` / `F5` 在运行时无读取点 | **`F3` 于 `envplayer.nut:3864`、`F5` 于 `6069/3895/3901/3831/3870/7464` 被读** |
| 引擎遍历只读 `obj[0]`/`obj[1]` | 主循环读 `obj[0]`/`obj[4]`；`goToText` 读 `obj[0]`/`obj[1]`/`obj[2]`/`obj[4]`；`goToLine` 读 `obj[0]`/`obj[1]`/`obj[4]` |
| `spCount` = 场景节点数（引擎不读） | `spCount` **= 节点元组总数 = max(F1)**，715/715 成立；引擎确实不读它 |
| 节点间步长多为 4，场景间固定 +11 | 步长 `4`×7,590 / `2`×6,506 / `5`×5,043 / `0`×2,741 …；场景间差值 `0…22` |
| `F1` 从 3 起 | `F1` **恒从 1 起连续**；`F1=1` 每场景恒有 1 个（715/715），`F1=2` 只有 477 个场景有 |
| 类 `event`/`layer`/`base`/`movie` 的 `cameraMode` = 67，`layer`=65 | 自相矛盾；正确：`layer`=65、`effect`=65、`event`/`movie`/`base`/`clayer`=67、`stage`=71、`zlayer`/`character`/`bu`/`emotion`=79、`msgwin`=80 |
| `action` handler 只有 `MoveAction`/`SinAction`/`PathAction` | 还有 **`RandomAction`（518）** 与 **`wait`（857，非类名）** |
| `action` 条目 4 元 `[名, 值, 时间, 加速]` | 官方剧本 **0 个 4 元**；实测只有 2 元（40,086）、3 元（6,112）、`null`（5,739） |
| `trans` 键 = method/rule/time/sync/msgoff/blacktrans/begin/end/bgcolor | 还有 **`speed`（675）**、**`back`（145）**、**`vague`（26）** |
| `redraw` 键 = imageFile/clip/posName/disp | 官方剧本 **无 `clip`**（0 次）；三个键 `disp/imageFile/posName` **恒同时出现**（各 13,586） |
| `nexts` 4 种形态，共 686 | 正确，但**它是数组**：`nexts: [{…}, …]`，每条是一个候选跳转；`pm01_08b.txt` 一条里有 4 条 |
| `texts` 6~7 元 | 官方 **全部 6 元**（23,043/23,043）；7 元槽 `nowaitTime` 引擎支持但数据未用 |

---

## 9. 复现方法

%%%
# 语料
<工作区>\GUI\资源\scenario\scenario\*.scn.m.json   （182 个，过滤掉 *.resx.json）
<工作区>\out\scenario\pm00_01.txt.scn.m.json        （用户改过的，未计入统计）

# 解析（只读！绝不 JSON.stringify 回写）
node -e "const j=JSON.parse(require('fs').readFileSync(p,'utf8'))"

# 元素形态判定
typeof el === 'number'                                   → 形态 A 裸整数
typeof el === 'string'                                   → 形态 B 裸字符串
Array.isArray(el) && typeof el[0] === 'number'           → 形态 C 节点元组
Array.isArray(el) && typeof el[0] === 'string'           → 形态 D 指令元素

# 节点元组长度规则自检
nodes.filter(n => (n[2] === null) !== (n.length === 5)).length  // → 0
# 裸整数配对自检
pairs.filter(([num, node]) => node[1] !== num).length           // → 0
# spCount 自检
scenes.filter(s => s.spCount !== nodeCount(s)).length           // → 0
%%%

**关键源码文件**（`work/script_src/`，39 个 `.nut`）：

| 文件 | 与本文相关的职责 |
|---|---|
| `envplayer.nut` | `lines` 的三条遍历路径、`doTag` 指令分发、全部 `tag_*`、`convertSceneText`、`findSceneLine`、`MSGWIN_TYPES`、`entryDelay` |
| `envenv.nut` | `envUpdate` / `objUpdate` / `evalImageFile` / `createEnvObject` / `envWait` / `envInit` |
| `world.nut` | `updateProperty`（`action`）、`update`/`updateImage`（`showmode`/`class`/`redraw`）、`cameraMode` 位 |
| `action.nut` | 全部动画 handler 类 |
| `basicpicture.nut` | `options.face`/`resolution`/`afx`/`afy`、三种差分烘焙模式 |
| `envsystem.nut` | 存档快照时按节点号取 `obj[1]` |
| `savesystem.nut` | 存档扫描裸字符串、`setSystemFlag` |
| `classlist.scn.m.json` | 16 个类的 `cameraMode`/`flag`/`type`/trans 默认值 |

---

*本文所有「引擎行为」条目均标注 `文件:行号`；所有计数均由 182 个官方剧本单遍扫描得出，方法与自检见 §9。*
*相关文档：[docs/剧本命令与参数参考.md](剧本命令与参数参考.md)（整体结构与演出参数）、[docs/剧本口型与语音条目报告.md](剧本口型与语音条目报告.md)（`texts[i][3]` 与口型）。*
