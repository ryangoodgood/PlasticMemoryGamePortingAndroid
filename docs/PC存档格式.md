# PC 版存档格式（实测定版）

> 结构定义：`GUI/资源/config/backup.psb.m.json`（引擎 `::Struct(backupData,"gamedata0")` 的 PSB 结构）
> 交叉证据：`work/script_src/savesystem.nut`（`storeSave` / `showUnreadScene` / `autopoint` 轮转）
> 解析器：**`Android/tools/pcsave.js`**（node，零依赖）；完整报告：`work/pc_save_format.md`
> 用于：判断「Android 侧能不能导入 PC 存档 / 图鉴已读进度」。**本文只写结论与偏移，推导过程在报告里。**

## 一、文件与条目

```
save/0000/savedata_00.bin        67,725 B   ← 设置 + 全局解锁 + 已读表（systemdata，quickdata 是空的）
save/0001/savedata_00/01.bin    385,026 B   ← 手动存档页 = 6 × gamedata0
save/0001/savedata_10..19.bin   385,026 B   ← 自动存档页 ×10（各 6 条）
```

| 结论 | 值 |
|---|---|
| `gamedata0`（一条存档） | **64,171 B**，含 53,400 B 缩略图，**没有头/校验/尾** |
| `systemdata` | **67,725 B** = config(162) + sysflag(5) + titledata0(67,558) |
| 缩略图 | **178 × 100 RGB24** 裸数据（53,400 = 178×100×3），在 `text` 之后 |
| 场景键 | `storage + target` 直接拼（无分隔符），如 `pm01_04.txt*start` |
| 每文件条数 | 6（`gamepage0 = 6`） |

## 二、类型码 → 宽度（表驱动，全部实测）

| 码 | 含义 | 宽度 | 备注 |
|---|---|---|---|
| 1 | bool | 1 | |
| 2 | int8 | 1 | `costume` / `schedule_day` / `true_end` |
| 3 | int16 | 2 | `readed` 的 select/text |
| 4 | int32 | 4 | 时间/计数/`playTime`/`point` |
| 5 | float32 | 4 | config 里的速度/音量 |
| 6 | utf8 | **N+1** | 末尾恒有 NUL（`start` 是 73 不是 72） |
| 7 | utf16le | **(N+1)×2** | `text` 162、`title` 130 |
| 8 | 内嵌结构 | 自身 | `flags0` / `quickdata` |
| 9 | 位数组 | **ceil(N/8)** | `rdfile[9,400]` = 50 B（400 个 bool 按位打包） |
| 10 | 字节数组 | N | 缩略图 |
| 16 | 结构数组 | count × 结构 | `history[50]` / `rdscene[800]` |

## 三、`gamedata0` 偏移表（64,171 B）

```
off      size  end     type              field
     0    21      21  utf8[20]          arg          (全 0)
    21    21      42  utf8[20]          cur          (全 0)
    42     4      46  int32             fileNo
    46   196     242  struct flags0     flags
   242 10050   10292  array[50]         history
 10292     4   10296  int32             historyCount (0..50)
 10296     4   10300  int32             hour
 10300     4   10304  int32             mday
 10304     4   10308  int32             min
 10308     4   10312  int32             mon
 10312     4   10316  int32             playTime     (秒)
 10316     4   10320  int32             point
 10320     4   10324  int32             sec
 10324    73   10397  utf8[72]          start        "pm00_01.txt*start"
 10397    33   10430  utf8[32]          storage
 10430    41   10471  utf8[40]          target
 10471   162   10633  utf16[80]         text
 10633 53400   64033  bytes             thumbnail    178×100 RGB24
 64033     4   64037  int32             timeOrigin    (恒 -1)
 64037   130   64167  utf16[64]         title
 64167     4   64171  int32             year          (2026)
```

## 四、`flags0` 与 `systemdata`

- `flags0`（196 B）：`isla` / `eru` / `kaduki` / `michiru` / `sherry` / `costume` + `sc1_00 … sc5_03` + `schedule_*` + `true_end` + `clear_scn` + `okigae_next` / `skinship_next` / `to_skinship`。
  ✅ **已解出（2026-10-18）**：`sc1_*/sc2_*/sc3_*/sc5_*` 是 **69 项日程场景状态，每项 4 bit**
  （32/4 = 8 项一个 int32，字段名 `sc<章>_<项号/8>`，项号 = 日程标签 `2-18` 的 NN）。
  取值：**0 未开启 / 1 开过没打 / 2 本次新开 / 3 本週目通关 / 5 前週目通关 / 15 初始哨兵**。
  `costume_00` 是 **15 套服装解锁位（1 bit/套）**；`flags0.costume`(int8) 才是当前穿着。
  完整位表、证据链、排除的假设见 `work/flags0_bits.md`，可执行解码：`node Android/tools/flags0_decode.js <存档>`。
  名字在 `.nut` 里「0 命中」是假象 —— 它是 `format("%s_%02d", name, index/8)` 拼出来的（`override.nut:7265 getArrayFlag`）。
- `systemdata`（67,725 B）= `config` + `sysflag` + `titledata0`，其中
  `titledata0 = {autopoint, lastSave, quickdata(一份 gamedata0), rdfile(400 位), rdscene(800 × readed), sysflag0}`；
  `sysflag0` 是**全局解锁位**：`album_00..02` / `diary_00..02` / `movie_00..02` / `scn_end_00..03` / `costume` / `clear` / `route_end` / `isla`。
  实测 `rdfile` 置位 **193/400**、`rdscene` 是 800 条已读登记 —— **这就是 PC 版的图鉴/日记进度载体**。

## 五、`point` 是什么（关键约束）

**`point` = 场景内「脚本点/行」序号（1 基计数），粒度比台词粗。**

- 证据：**67/69 ≤ 场景 `spCount`**；而「≤ `texts` 数量」只有 **5/69**（`*dummyselect1` 这类选择场景 `texts=0` 却有 `point=1`）。
- 反例：`pm01_08 *start` 的 `point=265` **超过该场景 texts 总数 256** ⇒ 绝不是台词下标。
- ⇒ Android 侧要按 `point` 复原位置，必须对齐 `.scn` 的**脚本点流**（`lines` 分组 / `spCount`），**不能**拿 `texts[i]` 当行号。
- 旁证：`savesystem.nut:3616` 的 `showUnreadScene` 打印 `%d/%d` 用的是 `getReaded(id)` 与 `scene.textCount`，与 `point` 同一套计数。

## 五之二、已实现：PC 存档 → Android 起点

`point` 的换算规则已落地成工具：

```bash
node Android/tools/pcsave.js "game/Plastic Memories/save/0001/savedata_00.bin" --json --scenario GUI/资源/scenario
#  → pointMapping: {ok, textIndex, text, matchText:true, sceneKey}

node Android/tools/make_resume.js --file "…/savedata_00.bin" --slot 1
#  → assets/resume.json {scene, li, tx, verified, save:{title,text,date,playTime}}
```

映射链：**point（curPoint 标签）→ 该标签之前最后一个整数元素 = texts 下标 → 烘焙行的 `tx` → `li`**。
App 首次启动（无本地存档）读 `assets/resume.json` 直接落到那一行。

实测（`pm clear` 冷启动）：

| 槽 | 存档 | 生成 | 实机 |
|---|---|---|---|
| 0 | `pm01_04.txt*start` point=4 | li=0 / tx=0 / verified | `pm01_04.txt 1/397`「早晨的闹钟格外响亮…」 |
| 1 | `pm01_08.txt*start` point=265 | li=221 / tx=221 / verified | `pm01_08.txt 222/256`「然后几天后。」 |

## 五之三、已实现：已读 / 解锁表导入

```bash
node Android/tools/make_unlocks.js     # 读 0000/savedata_00.bin → assets/unlocks.json
#  readedFiles=193  scenes=620  flags=19  rdsceneNonZero=620  beyondSceneList=0
```

| 表 | 内容 | 导入结果 |
|---|---|---|
| `rdfile` 400 位位图 | 位 i ↔ `filelist.list[i]`（真实条目 244） | **193 个已读资源名** 进 `Flow.readed` |
| `rdscene` 800 × `{select:int16, text:int16}` | 下标 ↔ `scenelist.list[i]`（716 条） | **620 个场景的已读文本数**；实测 **0 条越界** |
| `sysflag0` 33 项 | diary / movie / scn_end / costume / isla | **19 个非零位** 进 `Flow.sys`（前缀 `sys_`） |

验证：`pm clear` 后冷启动，logcat 有 `unlocks: files=193 scenes=620 flags=19`，
左上角读数带对已读行显示 `【已读】`（判定 `tx < rdscene[key].text`，截图见 `work/_smoke/unlocks.png`）。

**日程状态已导入**：`sysflag0` 里的 `sc*_*` 解成 69 项日程 → `assets/unlocks.json` 的 `schedule`（本机存档实测 69 项全为 5「前週目通关」），
图鉴「日记（日程）」页直接用它显示状态。**仍未导入**：换装（`costume_00` 15 位）与 `true_end`/`dummy`。

## 六、解析器

```bash
node Android/tools/pcsave.js "game/Plastic Memories/save/0001"            # 人读
node Android/tools/pcsave.js "game/Plastic Memories/save/0001" --json     # 机器可读
node Android/tools/pcsave.js "game/Plastic Memories/save/0000" --png out/ # 导缩略图
```

输出示例（手动存档 slot 0）：

```
title="「不苟言笑」"  text="早晨的闹钟格外响亮…"  scene=pm01_04.txt*start
point=4  date=2026-01-31T01:01:45  playTime=6637  historyCount=23
thumbnail=178x100 rgb24 53400B   flags: costume_00=0x9, michiru=0x1, sc1_00=0xf00f0 …
```

## 七、对 Android 的意义

| 能做 | 需要补的东西 |
|---|---|
| 读 **标题 / 正文 / 时间 / playTime / 缩略图** | 已完成（解析器可直接出） |
| 读 **全局解锁与已读表**（图鉴/日记） | ✅ 已导入到 `Flow.readed / Flow.sys`（见 §五之三） |
| **按存档跳回对应台词** | ✅ 已实现（`point → texts → 烘焙行 li`），见 §五之二 |
| 导入 `flags0` 的剧情标志 | ✅ 日程 69 项已解并导入（`schedule`）；换装 15 位已解、未接 |