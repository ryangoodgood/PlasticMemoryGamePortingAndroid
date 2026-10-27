# Android 存档：PC 格式落地说明（规格 + 实现 + 证据）

> 工作区 <工作区>　**最后更新 2026-10-27，HEAD `8466080`（EX52，全量包 `pm-player-full-EX52.apk`）**
> 初稿写于 HEAD `987daf2`（EX48）之上、随 EX49 `8ef535a` 一起落地；§6.1 的实测就是 EX49 当轮（包 `pm-player-full-EX49.apk`）。
> 关联文件：`work/pc_save_format.md`（PC 格式实测定版，本次直接沿用，不重复推导）、
>          `Android/src/.../PcSave.kt`（字节层）、`Android/src/.../GameSave.kt`（字段映射）、
>          `Android/tools/make_saveindex.js`（索引资产生成器）。

## 0. 一句话

Android 侧**不新增任何自有存档格式**：目录、文件名、二进制结构、字段宽度、缩略图尺寸全部照抄 PC；
文件写到 `context.getExternalFilesDir(null)/save/`（= `/sdcard/Android/data/com.plamemo.player/files/save/`），
不再用 `getFilesDir()`（/data/data，用户拿不到）。

---

## 1. PC 存档目录 / 文件（实测 + 脚本）

PC 版 PACKMODE=1（页面模式），配置见 `work/_m2.txt:70-85`：
SAVEDATA_PACKMODE=1, SAVEDATA_PAGESIZE=6, SAVEDATA_PAGE_COUNT=10,
SAVEDATA_AUTO_PAGE_COUNT=10, SAVEDATA_CROSS_PAGE_COUNT=0, THUMBNAIL_WIDTH/HEIGHT=178/100。

| 路径 | 大小 | 内容 | 脚本/数据证据 |
|---|---|---|---|
| `save/0000/savedata_00.bin` | **67,725** | systemdata：config(162) + sysflag(5) + titledata0(67,558) | savesystem.nut:224-238（systemBackup = addSegment(systemStruct,1)） |
| `save/0001/savedata_00.bin` | **385,026** = 6 × 64,171 | 手动存档第 0 页，6 个 gamedata0 | savesystem.nut:3043-3054（page = no/6，slot = no%6） |
| `save/0001/savedata_01.bin` | 同上 | 手动存档第 1 页 | 同上；doLoad 用 setPage(no/pageSize)（:3105-3111） |
| `save/0001/savedata_10.bin` … `savedata_19.bin` | 同上 | **自动存档**第 0..9 页（共 60 个轮转槽） | savesystem.nut:3219-3269（no + dataCount，dataCount = 10×6 = 60） |

* 目录名 0000 / 0001 = BackupManager 的 segment 序号（addSegment 的 group）：0000 = 系统数据，
  0001 = 游戏数据。**不是**“每个槽一个目录”。（用户描述与实测不同，以实测为准；见 §7 第 1 条。）
* 文件里**没有**头/校验/尾/加密：裸结构体顺序拼接（storeSave 直接 clear + storeStruct，
  savesystem.nut:2901-2928）。
* 空槽 = 整条 64,171 B 全 0（isSaveDataEnable：storage 为空且 year==0，savesystem.nut:3100-3103）。

---

## 2. gamedata0 = 64,171 B（一个槽）

字段顺序 = JSON 键名字母序（`assets/config/backup.psb.m.json`，原 `GUI/资源/config/backup.psb.m.json`）。
偏移/宽度由解析器实测（`work/pc_save_format.md` §3.1，72 条 PC 存档验收）。

| off | size | type | 字段 | 本移植写入来源 |
|---:|---:|---|---|---|
| 0 | 21 | utf8[20] | arg | 空（[G] sceneArg，本移植没有） |
| 21 | 21 | utf8[20] | cur | 空（[G] sceneCur） |
| 42 | 4 | int32 | fileNo | 0（PC 实测恒 0） |
| 46 | 196 | struct flags0 | flags | Flow.game / Flow.str / Flow.sys 见 §4 |
| 242 | 10,050 | history[50] | history | 0 条（[A] Android 没有逐行 flags 快照） |
| 10,292 | 4 | int32 | historyCount | 0 |
| 10,296 | 28 | 7×int32 | hour,mday,min,mon,playTime,point,sec | [G] getSaveData：本地时间 + playTime + curPoint |
| 10,324 | 73 | utf8[72] | start | storage + target（[G] savesystem.nut:2924） |
| 10,397 | 33 | utf8[32] | storage | 场景文件名（如 pm01_04.txt） |
| 10,430 | 41 | utf8[40] | target | 标签（如 *start） |
| 10,471 | 162 | utf16[80] | text | 当前台词，有说话人时 【名】正文（[G] createSaveText :5410-5419） |
| 10,633 | 53,400 | bytes | thumbnail | 178×100 RGB24，captureFrame 缩图（[G] storeSave :2906-2926） |
| 64,033 | 4 | int32 | timeOrigin | -1（PC 实测恒 -1） |
| 64,037 | 130 | utf16[64] | title | 场景标题（[G] curSceneInfo.title） |
| 64,167 | 4 | int32 | year | 本地年（[G] getSaveData） |

point 不是行号：是剧本 lines 里数组元素 obj[0] 的标记（[G] envplayer.nut:3803-3840 goToPoint、
:5456 point = this.curPoint）。本移植用 `assets/config/save_index.json` 的 points（由
make_saveindex.js 从 `GUI/资源/scenario/*.scn.m.json` 现算）做 **tx ↔ point** 双向映射；
已用 72 条 PC 存档核对：67 条可解析的 point **全部**与 pcsave.js 的 texts[] 下标一致。
保存时 point = points[sceneKey][tx]；读档时 tx = indexOf(point)，再用 tx 找本地 lines 下标。

---

## 3. systemdata = 67,725 B

| off | size | 内容 | 证据 |
|---:|---:|---|---|
| 0 | 162 | config（51 项设置） | schema config；默认值 = `GUI/资源/config/config.psb.m.json` 的 init |
| 162 | 5 | sysflag：checkETC(1B) + playTime(int32) | schema sysflag |
| 167 | 4 | title0.autopoint（自动存档轮转指针 0..59） | [G] savesystem.nut:3227-3234 |
| 171 | 4 | title0.lastSave | [G] setLastSave :3155-3161（= no+1） |
| 175 | 64,171 | title0.quickdata（一份 gamedata0，QUICKLOAD 用） | [G] doQuickSave :3163-3200 |
| 64,346 | 50 | title0.rdfile：400 位 = `scenario/filelist.scn` 下标 | [G] setFileReaded :1012-1044 |
| 64,396 | 3,200 | title0.rdscene：800 × readed{select:int16,text:int16} | [G] setReaded/setSelectReaded :900-947 |
| 67,596 | 129 | title0.sysflag（= sysflag0，全局解锁） | schema sysflag0 |

---

## 4. flags 映射（哪条是脚本原文，哪条是我们补的）

| 存档字段 | 写什么 | 依据 |
|---|---|---|
| flags0.*（int） | Flow.game[同名] | [G] f.xxx 标志，脚本原名（sc1_00/isla/michiru/…） |
| flags0.*（utf8） | Flow.str[同名] | [G] f.clear_scn="1-01"（override.nut 等） |
| flags0.costume_00 | Flow.sys[costume_N] 打包成 32 位位图 | [G] setArrayFlag("costume", i, 1, 1)，override.nut:7103-7117 |
| sysflag0.scn_end_00..03 | Flow.sys[scnEnd_N] / sys_scn_end_XX 打包 | [G] setArraySystemFlag("scn_end", id, 1, 1)，override.nut:7093-7096 |
| sysflag0.costume_00 | 同 costume 位图 | [G] mergeSysFlag override.nut:7013-7091 |
| sysflag0.isla | max(旧, Flow.game[isla]) | [G] mergeSysFlag :7084-7090 |
| sysflag0.route_end | Flow.routeEnd | [G] setRouteEnd override.nut:7098-7101 |
| rdfile | Flow.readed 名字 → filelist 下标 | [G] setFileReaded |
| rdscene | sceneReaded[key] = [select, text] | [G] setReaded / setSelectReaded |
| history | **0 条** | [A] 本移植没有每行 flags 快照；PC 字段保留但为空 |
| medal | **不写** | PC 的 backup.psb 里**没有** medal 结构；本移植留在 SharedPreferences |
| BGM | **不写** | [G] PC 格式里没有 BGM 字段；读档后由 MainActivity.bgmBefore(li) 按行回扫 |
| 行号（li） | **不写** | PC 只有 point；本移植存 point 再反解 tx→li |

config 首次写入用 PC 默认值（config.psb init），随后用本移植设置覆盖 bgmVolume/seVolume/sysseVolume/
voiceVolume/textSpeed/autoSpeed；其余键原样保留（读旧 systemdata 时）。

---

## 5. Android 落地

* 目录：PcSave.Store.root = File(getExternalFilesDir(null) ?: filesDir, "save")
  → 真机/模拟器：`/sdcard/Android/data/com.plamemo.player/files/save/`
* 目录结构（与 PC 完全一致）：
  save/0000/savedata_00.bin、save/0001/savedata_00.bin、save/0001/savedata_10.bin…
* 手动槽：面板 pm_saveload 的 6 格 ↔ save/0001/savedata_00.bin 的 slot 0..5
  （PC 共 60 个手动槽，本移植面板只有 6 格，先用第 0 页）。
* 自动存档：autopoint 轮转 0..59，写 save/0001/savedata_(10+ap/6).bin 的 ap%6，
  并把 autopoint = (ap+1)%60 写回 systemdata；触发点 = 场景结束 / 选择支 / onPause
  （对应脚本 autoSaveMode 的 bit1 / bit0，savesystem.nut:6036-6045、5164-5166）。
* 缩略图：存档时 captureFrame → 16:9 裁剪 → 178×100 → RGB24 写进 gamedata0；
  读档/面板用同一份 RGB24 还原 Bitmap（PcSave.Store.thumbnailBitmap）。
* 旧 SharedPreferences 存档仍保留（自动读档的回退），手动槽位已切到 PC 格式；两者不混目录。

### 关键实现位置

| 内容 | 位置 |
|---|---|
| 结构定义/宽度/读写 | PcSave.kt：Schema.size/write/read、TYPES |
| 目录/文件/分页 | PcSave.kt：Store.gameFile/systemFile/readPage/putSlot/writeSystem |
| 字段映射 | GameSave.kt：gamedata/system/apply/applySystem |
| 槽位/自动存档/缩略图 | MainActivity.kt：saveSlot/loadSlot/autoSavePc/refreshSlotThumbs/captureSaveThumb |
| 索引数据 | assets/config/save_index.json（make_saveindex.js 生成：rdfile 251 项、scenes 716、points 27,772 个标记、config 默认值） |

---

## 6. 验证

1. adb shell ls -l /sdcard/Android/data/com.plamemo.player/files/save/0000 /sdcard/Android/data/com.plamemo.player/files/save/0001
2. 文件大小必须是 67,725 / 385,026；savedata_00.bin 里 storage/target/point/text 可用
   node Android/tools/pcsave.js <pull 下来的文件> --json 反解（PC 解析器直接认）。
3. 用 --ei saveslot 1 触发一次保存，adb pull 后用 pcsave.js --offsets gamedata0 对字段。

### 6.1 本轮实测（emulator-5554，2026-10-26）

```
$ adb shell ls -l .../files/save/0000 .../files/save/0001
0000: savedata_00.bin                67725   2026-10-26 16:23
0001: savedata_00.bin               385026   2026-10-26 16:23   ← 手动槽 1（我们写的）
0001: savedata_10.bin               385026   2026-10-26 16:25   ← 自动存档（onPause 触发）
```

* 日志：`PcSave: root=/storage/emulated/0/Android/data/com.plamemo.player/files/save
  gamedata=64171 system=67725`（尺寸与 PC 完全相同）
* 写：`--ei saveslot 1` → `PcSave slot 1 ... scene=pm01_04.txt|*start tx=20 point=29`；
  pull 回来后用 **PC 的 pcsave.js** 解析：
  `title="「不苟言笑」" text="【满】你快滚出去！" storage=pm01_04.txt target=*start
  point=29 date=2026-10-26T16:23:35 thumbnail 178x100 非全 0`，
  且 pcsave.js 的 `pointMapping` 输出 `ok=true textIndex=20 matchText=true`。
* 读：把场景换到 pm01_08 #100，再 `loadslot 1` → 日志 `PcSave load slot 1 ...
  point=29 tx=20 li=20`，截图回到 `pm01_04.txt 21/397`「你快滚出去！」。
* PC 存档反读：把 PC 的 `game/Plastic Memories/save/0001/savedata_00.bin` 原样 push 到设备
  `save/0001/savedata_00.bin`，`loadslot 1` → `point=4 tx=0 li=0`，截图显示
  「早晨的闹钟格外响亮…」（与 PC 存档第一句一致）。
* 槽位面板：`--es mscreen pm_saveload` → 截图里 **第 1 格是我们存的画面缩略图**，
  其余 5 格是空槽底图；日志 `saveSlots SAVE/normal areas=24 drawn=1`。
* 正常启动（不带参数）仍走启动影片 → 标题，无 FATAL/Exception。


### 6.2 Android 侧属性：`android:hasFragileUserData`（2026-10-27）

PC 的 `0000/0001` 里**没有**这个属性，它是 Android 清单上的一个开关，不占存档字节：

```xml
<application android:hasFragileUserData="true" ...>
```

* 作用（API 29+）：**卸载时由系统询问是否保留应用数据**；没有它系统直接删。
* 存档目录不变：`/sdcard/Android/data/com.plamemo.player/files/save/`（`getExternalFilesDir`）。
  实测（2026-10-27，emulator-5554）：
  1. `aapt2 dump xmltree` 在 APK 里确认 `hasFragileUserData(0x0101059a)=true`；
  2. `cmd package uninstall -k com.plamemo.player` → 包被卸载，`save/0001/savedata_00.bin` 仍在；
  3. 重装后启动日志 `PcSave dir=... system=true playBase=17`，`--ei loadslot 1` 打出
     `PcSave load slot 1 pm01_04.txt|*start point=11 tx=5` ⇒ 存档真的留下来了；
  4. 系统卸载对话框（`android.intent.action.DELETE`）截图 `_ex53/uninstall.png`：
     **"Keep app data　1.01 MB" 复选框**出现在 "Uninstall this app?" 下方 —— 这就是
     `hasFragileUserData` 要求的"删除时询问是否删除数据"。
* **PC 二进制一个字节都没改** —— 把 `save/` 拷到 PC 上照样读。

### 6.3 sysflag0 写回修正（2026-10-27）

旧版 `GameSave.system()` 只映射 `scn_end_*` / `costume_00` / `isla` / `route_end`，
其余字段沿用文件旧值 ⇒ `album/movie/diary` 的 96 个已见位、`sc1..sc5` 日程状态、
`costume_00` 解锁位在写 `0000` 时**不会被更新**。修正后：

| 字段 | 写回规则 |
|---|---|
| `album_*` / `movie_*` / `diary_*` / `clear` / `sc*_*` | 取 `Flow.sys["sys_<字段>"]`，没有才保留旧值 |
| `scn_end_*` | `scnEnd_N` 位（脚本实时）× 位图，**并上** `sys_scn_end_XX`（导入的原值） |
| `costume_00` | `Flow.game.costume_00` × `sys_costume_00` × `sys_costume_N` 合并 |
| `isla` | `max(文件旧值, sys_isla, Flow.game.isla)` |
| `route_end` | 未设（Flow 里 −1）写 **0**（PC 的 int8 未设值），不是 0xFF |

实测（2026-10-27，`pm clear` 后全新启动 → 存槽 → pull）：

```
unlocks flags 19 项（costume_00=32767, isla=21, diary_00=1, movie_00=1, sc1..sc5, scn_end_00..02）
我们的 sysflag0：19 项逐值相同，0 处差异
rdfile set = 193，rdsceneReaded = 620（与 PC 存档一致）
```

> 升级路径：旧版本 SharedPreferences 里这些键存在但值为 0，`containsKey` 会跳过导入 ⇒
> 已在 `loadUnlocks` 加"只增位"补种（`costume_00 / isla / album_* / movie_* / diary_* / scn_end_* / sc*_*`），
> 避免老安装升级后把解锁写没。**未在真机升级场景实测**（本轮只测了 `pm clear` 全新安装）。



---

### 6.4 读档入口：启动读 0000 / 标题 LOAD / EXTRA（2026-10-27 EX54）

* **启动**：`MainActivity` 在 `loadFlags` 之后读 `save/0000`；
  若 `GameSave.hasGlobalState()` 为真（rdfile 有置位 / rdscene 非 0 / sysflag0 非 0 / playTime>0），
  调 `applySystemMerged`（`GameSave.applySystem` + 只增位并集）：
  - `Flow.readed` ← rdfile；`sceneReaded` ← rdscene；`Flow.sys` ← sysflag0
    （album/movie/diary 已见位、scn_end、costume、isla、route_end、sc*）；
  - **EXTRA 的 CG / BGM / MOVIE / DIARY 解锁与 NEW 角标从此以 0000 为准**；
  - 0000 全 0 时跳过（保留 SP）；**包内不再有 `unlocks.json` / `resume.json`**
    （2026-10-27 已从 `Android/assets/` 删除，APK 不再带默认存档）。
* **标题 CONTINUE 子层**：
  - `LOAD` → 打开存档列表（`save/0001/savedata_00.bin`，槽位 1–6）；
  - `QUICK LOAD` → 列出 `save/0001/savedata_10..19.bin` 里所有非空槽（按时间倒序），
    点哪条读哪条；一页都没有才退回 `titledata0.quickdata`。
    **用户确认快速存档就是 10..19 这些页，不是 quickdata。**
  - 选中后 `exitTitleForGame()`：清标题画面、切 `RENDERMODE_WHEN_DIRTY`、显示工具条，并关掉存档对话框。
* **新游戏 / 继续**：`startGameNew/Continue` 也走 `exitTitleForGame()`；
  新游戏只 `Flow.resetSlot()`（清本局 flags），**不再清 readed/sys/medals**。
* **验证（2026-10-28 00:02，Vivo V2548A，EX55）**：
  - 启动日志 `unlocks: 包内无 unlocks.json（默认存档已移除）→ 只用 save/0000/SP`；
  - `system state: rdfile=193 scenes=620 sys=131 routeEnd=0 diary=81/81`
    ⇒ 读 0000 后 **DIARY 81/81 全解锁**（PC 原档确认 81/81）；
  - 此前日志是 `diary=60/81`：原因是旧版 `assets/unlocks.json`（从一份 60/81 的 PC 存档导出）
    在启动时覆盖了 0000；已把包内默认存档删掉，并把手机 0000 恢复成 PC 原档。
    原 0000 已改名为 `save/0000/savedata_00.app.bak` 留在手机上（未删除）。
  - 标题 CONTINUE → LOAD / QUICK LOAD 的**列表代码**已编译；手机上的点击仍待验。

## 7. 不知道 / 未做（不编）

1. **目录语义**：用户说“每个槽一个目录 save/0000、save/0001”。实测 PC 是
   0000 = systemdata、0001 = 游戏数据（每文件 6 槽）；本实现照实测。若坚持每槽一目录，
   那是**新格式**，PC 版读不了，所以没做。
2. lastSave 语义：PC 实测值 7，源码只有 lastSave = no+1（:3155-3161），没有读点；我们按 no+1 写。
3. ~~flags0 里 sc1_00…sc5_03 / schedule_his_* 的位/字节语义未解~~ **2026-10-27 更正**：
   这两组**已经解出**，见 `docs/PC存档格式.md` §四与 `Android/tools/flags0_decode.js` 文件头 ——
   `sc1..sc5` = 69 项日程状态（**4 bit/项**，项号 = 日程标签 `G-NN` 的 NN，上限 sc1=16/sc2=25/sc3=25/sc5=3，
   取值 0/1/2/3/5/15），`schedule_his` = 每日日程记录（**8 bit/项**，item[day] = `schedule.psb` 的 data 下标）。
   脚本里“0 命中”是**假象**：字段名由 `format("%s_%02d", name, index/8)` 拼出（`override.nut:7245-7283 / 9527`），
   搜索固定字面量自然找不到。本移植现状：**数值原样往返，未接线**（日程 UI 未做）——
   这是“未接线”，不是“无已知语义”。
4. rdscene.select 的位号 ↔ 选项下标：PC 是 1<<n，但 n 与 scene.selects 的对应没有脚本证据；
   本移植只保存从 PC 导入/运行中已有的 select 值，不新增语义。
5. medal：backup.psb 无此结构，PC 到底存哪没确认；本移植不写。
6. quickdata（QUICKLOAD）：字段保留（64,171 B）。**2026-10-28 EX55 起**：QUICK LOAD 先列
   `save/0001/savedata_10..19.bin` 的 60 个非空槽（用户确认快速存档在这里），全空才退回
   `title0.quickdata`。**QUICK SAVE 仍未接**，不新增写入。
7. cur / arg / timeOrigin：按 [G] 写空 / -1；cur 在原生里怎么用没有脚本读点。
8. config 51 项里除 6 项外，Android 没有 UI，写的是 PC 默认值或旧值。
9. **缩略图**：2026-10-27 在 emulator-5554 上写出的 `thumbnail` 是**全 0**（尺寸/位置正确，53400 B）。
   `glReadPixels` 读默认帧缓冲在模拟器上拿到全 0（EX49 那次拿到过非 0，环境差异）；**真机未复核**。
   面板对全 0 的处理是"空槽图"，不影响读档本身。
10. **新游戏的 flags0 不跑 `initFlag0()`**：PC 新游戏会把 `costume`（当前穿着）、`costume_00` 默认套装、
    `sc1..sc5` 的哨兵值 15 等写进 flags0（`override.nut:6909-6969`）；本移植新游戏从全 0 开始，
    **只影响"全新存档的初始属性"**，从 PC 存档读入时原值会原样往返。日程/换装 UI 接上时再补。
