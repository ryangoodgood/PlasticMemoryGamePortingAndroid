> 来源：`work/_spec_config_help.md`（2026-10-23 只读取证稿，原样迁入；正文未改一字）。
> 判定口径同全项目：每条结论带 `override.nut:行号` 或 psb/json 字段，查不到的写「不知道（脚本里没有）」。


# 原版标题主菜单 CONFIG / HELP 入口 实现规格（只读取证）

取证范围：`work/script_src/` 下 `override.nut`、`application.nut`、`main.nut`、`system.nut`、`savesystem.nut`、`motionpanel.nut`、`envplayer.nut`、`sound.nut`；
素材 `Android/assets/motion/{pm_title,config,pm_help}.json`；配置 `Android/assets/unlocks.json`。
行号均指上述文件。脚本没写的写"不知道（脚本里没有）"，不推测。

## 0. 一句话结论

CONFIG = **脚本驱动的 4 页签自绘面板**（`motion/config.psb`，对象 `CONFIG`，逻辑类 `MyConfigModeFunction`）；
HELP = **纯预渲染单页**（`motion/pm_help.psb`，对象 `help_title`/`help`，脚本零内容/零分页逻辑）。
两者入口都是 `pm_title.psb` 里 `TITLEMENU` 面板的按钮，不是独立菜单，也不是系统 UI。

## 1. 入口链路（标题主菜单 → CONFIG / HELP）

### 1.1 框架派发（基类）

| 步骤 | 位置 | 说明 |
|---|---|---|
| 启动 | `main.nut:57` | `this.gameMain(args, ::init != null ? ::init.root : null)` |
| 主循环 | `application.nut:718` | `function main( args )` |
| 初始状态 | `application.nut:739` / `:78` | `local cur = this.firstState;`，`firstState = null`（override 未改） |
| 标题循环 | `application.nut:601` | `function titleLoop( cur, arg )` |
| 首次进标题 | `application.nut:609-617` | `case null/title/title0/title1:` → `cur = this.titleMenu(cur, arg)` |
| 命令派发 | `application.nut:578-590` | `titleCommand`：`local funcname = "title_" + cur;`（`:580`），`if (funcname in this)` 反射调用，否则抛异常（`:588`） |
| 未知命令回落 | `application.nut:669-679` | `default:` → `scene = this.titleCommand(cur, arg);`；`scene == null` 时 `arg = cur; cur = this.cmdTitleState;` |
| 标题态常量 | `application.nut:79-80` | `cmdTitleState = "title"`、`endTitleState = "title"` |
| 返回值归一 | `application.nut:552-576` | `convTitleResult`：只有 array 才包装 scene，其余 `return ret`（`:575`） |

`MyApplication.titleMenu` 覆写为 `function titleMenu( arg, cur )`（`override.nut:6519`）——**形参名与基类调用顺序相反**（基类按 `titleMenu(cur, arg)` 调，`application.nut:617`）。

### 1.2 标题画面 → 主菜单

| 步骤 | 位置 | 说明 |
|---|---|---|
| 标题画面 | `override.nut:6548-6552` | `temp.open("motion/pm_title.psb", {chara="TITLE", motion="show"/"normal", focus=0}, this.TitleScreenUIFunc(this))` |
| 标记已进过标题 | `override.nut:6555` | `this.m_focus_initial = 1;` |
| 主菜单 | `override.nut:6571` | `function title_main_menu( arg )` |
| 资产/初始态 | `override.nut:6574-6575` | `_chara = "TITLEMENU"`；`_motion = m_next_mode == 0 ? "show3" : "show4"` |
| 首次进场 | `override.nut:6577-6585` | `if (m_focus_initial == 1) { _motion = "show"; ... fork(thread_title_menu) }` |
| 开面板 | `override.nut:6588-6592` | `this.m_next_func = temp.open("motion/pm_title.psb", {chara=_chara, motion=_motion, focus=0}, this.TitleMenuFunction(this, !this.isIslaRouteEnd()));` |
| 复位 | `override.nut:6594` | `this.m_focus_initial = 0;` |
| 回传命令 | `override.nut:6524-6534` | `if (arg == "title")` 且 `cur == "main_menu"`/`"extra"` 且 `m_next_func != null` → `return this.m_next_func;` |

要点：`title_main_menu` **没有 return**（`override.nut:6571-6606`），它把面板关闭值存进 `m_next_func`；下一次经 `cmdTitleState`（`application.nut:676`）回到 `title` 时由 `override.nut:6528` 当命令串返回，于是 `cur = "config"` / `"help"` / `"main_menu"`… 再进 `titleCommand`。

### 1.3 CONFIG / HELP 按钮在 pm_title.json 里

`motioninfo` 的 `cond: mplayer.chara=="TITLEMENU"` 段（从上往下第 8～14 项）：

```
{"exp":"decideButton(0)","layer":"bt_01_lay","name":"newgame",  "type":"button"}
{"exp":"decideButton(1)","layer":"bt_02_lay","name":"continue", "type":"button"}
{"exp":"decideButton(2)","layer":"bt_03_lay","name":"extra",    "type":"button"}
{"exp":"decideButton(3)","layer":"bt_04_lay","name":"config",   "type":"button"}   ← CONFIG
{"exp":"decideButton(4)","layer":"bt_05_lay","name":"help",     "type":"button"}   ← HELP
{"exp":"decideButton(5)","layer":"bt_06_lay","name":"isla_room","type":"button"}   + "disable":"isDisableIsla()"
{"exp":"decideButton(10)","layer":"bt_10_lay","name":"load",     "type":"button"}
{"exp":"decideButton(11)","layer":"bt_11_lay","name":"quickload","type":"button"}
```

依据：`Android/assets/motion/pm_title.json` → `motioninfo`。

### 1.4 键位与焦点 → 结果字符串

| 内容 | 位置 |
|---|---|
| 焦点范围 | `override.nut:1818` `m_focus_max = 4`；`:1832` 解锁 Isla 后 `= 5` |
| 上下键 | `override.nut:1879-1897` `case 64` 减 / `case 128` 加（循环） |
| 决定 / 取消 | `override.nut:1899-1905` `case 1` → `m_decide`；`case 2` → `m_cancel` |
| 决定分发 | `override.nut:1941` → `decideFunc()`（`:1949`） |
| 触摸/按钮分发 | `override.nut:2108` `decideButton(_focus)`；`>= 10` 减 10（`:2110-2113`），模式 1 先 `cancelFunc()`（`:2114-2121`），同值再点走 `decideFunc()`（`:2140`） |
| 结果映射 | `override.nut:2047-2071`：`0→"start"`、`2→"extra"`、**`3→"config"`**、**`4→"help"`**、`5→"isla_room"`；模式 1：`0→"load"`、`1→"quickload"` |
| 取消结果 | `override.nut:2041-2043` `_result = "title"` |
| 提交 | `override.nut:2101-2104` `_panel.onProcess(_result); this.setMotion("hide"/"hide2")` |

面板返回值链路：`onProcess(result)` 存 `this.result`（`motionpanel.nut:5553-5555`）→ `open()` 的 `return this.result`（`motionpanel.nut:5644`）。
按钮触发：`onMotionButton` 执行 `exp` 得 `ret`（`motionpanel.nut:4390`），`if (ret == null || ret)` 才继续做 motion + `onProcess(button.result)`（`motionpanel.nut:4403`、`4447-4450`）。

### 1.5 两个入口函数

```
override.nut:6635  function title_config( arg )
override.nut:6637      this.openConfig();
override.nut:6638      return "main_menu";

override.nut:6845  function openConfig( arg = null )
override.nut:6847      this.openMenuPanel("motion/config.psb", "CONFIG", ::MyConfigModeFunction(), true);

override.nut:6776  function title_help( arg )
override.nut:6778      this.printf("title_help %s\n", arg);
override.nut:6779      this.openHelp(true);
override.nut:6780      return "main_menu";
```
依据 `override.nut:6635-6639`、`6845-6848`、`6776-6781`。

`openMenuPanel( storage, chara, context=null, checkConfig=false )`（`application.nut:340-396`）：面板是 `this.menupanel`，在 `setup()` 建 `::MotionPanelLayer(screen, ::defaultMotionInfo)` 并 `setPriority(26)`（`application.nut:335-338`）；`chara` 为字符串时包成 `{chara=chara, focus=0}`（`:354-357`）；`checkConfig==true` 时先 `this.changeConfig = false` → `open()` → 有改动则 `this.sysSave()`，有 player 再 `this.player.updateConfig()`（`:362-375`）。
**只有 CONFIG 传 `true`**（`override.nut:6847`）；LOAD/QUICKLOAD/EXTRA 系列都是默认 `false`（`override.nut:6852`、`6864`、`6684`、`6717`…）。

## 2. 界面资产

### 2.1 主菜单里这两个"入口"

| 项 | 值 | 依据 |
|---|---|---|
| 包 | `motion/pm_title.psb` | `override.nut:6588` |
| 对象 | 标题画面 `TITLE`/`TITLE_BG`；主菜单 `TITLEMENU` + `TITLE_MENU_BASE`（提供标签层） | `override.nut:6540`、`2211-2217`、`6574`；`pm_title.json` → `object` 键 `TITLE,TITLEMENU,TITLE_BG,TITLE_MENU_BASE,bt_ISLA,bt_MENU,bt_START,bt_TITLE` |
| 初始 motion | `show3`（`m_next_mode==0`）/`show4`；首次进场 `show` | `override.nut:6575`、`6579` |
| 可用 state | `hide, hide2, hide3, normal, normal2, show, show2, show3, show4` | `pm_title.json` → `object.TITLEMENU.motion` |
| 面板变量 | `param` = 焦点序号、`select` = 0/2/4 | `override.nut:1855`、`1857-1864`、`1928-1937`、`2127-2136` |

CONFIG/HELP 的**文字标签是预渲染图层，不是文本对象**。`pm_title.json` → `object.TITLEMENU.motion.show.layerIndexMap`：

```
{"tmenu_bg":0,"isla":1,"new game":2,"continue ":3,"extra":4,"config":5,"help ":6,"cursor":7,...}
```
注意 **`"help "` 与 `"continue "` 的标签名末尾带空格**（实现按字面匹配）。顶层次序（`motion.show`）：`tmenu_bg, isla, new game, continue , extra, config, help , bg, base, bt_01_lay … bt_06_lay`。
→ 可见顺序 `new game / continue / extra / config / help / isla`，与 §1.4 的 0～5 号焦点一一对应。

### 2.2 CONFIG 界面资产

| 项 | 值 | 依据 |
|---|---|---|
| 包 / 对象 | `motion/config.psb` + **`CONFIG`** | `override.nut:6847`（第二参即 chara）；`config.json` → `object.CONFIG` |
| 初始 motion | **脚本未指定** → 默认 `"show"` | `motionpanel.nut:5586-5589` |
| 可用 state | `hide, normal, show, trans_1to2 … trans_4to3`（12 个转场） | `config.json` → `object.CONFIG.motion` |
| 帧长 | `show=46`、`normal=4`、`hide=26`、`trans_*=30` | `config.json` → `CONFIG.motion.<name>.lastTime` |
| 上下文类 | `::MyConfigModeFunction()`，定义 `override.nut:2225` | `override.nut:6847` |
| 包内其它对象 | `btn_basic/_ , btn_sound/_ , btn_text/_ , btn_voice/_ , btn_off, btn_on, btn_slider_bar/_frame/_knob, btn_slider_chr_bar/_frame, btn_kidoku_off/_on, toggle_off_on, toggle_kidoku_off_on, toggle_left_pane, left_pane_state, slider, slider_chr, guide, gui_text, cursor_<项名>…, right_pane_basic/_sound/_text/_voice` | `config.json` → `object` 键全集 |
| 左页签层 | `left_pane` 子层序 `basic, text, sound, voice` | `config.json` → `CONFIG.motion.show.layer[label=left_pane].children[].label` |
| 选中态 | `left_pane_state.motion` = `sel_basic, sel_sound, sel_text, sel_voice` | `config.json` → `object.left_pane_state.motion` |
| 页签转场 | `trans_NtoM` 在右窗 `right_pane` 内切 `<x>_hide`/`<x>_show` 子层 | `config.json` → `trans_*.layer[label=right_pane].children[].label` |

**CONFIG 是自制面板**（不是系统 UI）：光标、滑条、开关、页签全是 `config.psb` 里的对象，显示哪个/是否可用由脚本 `genBtnDef` 生成的按钮定义与 `getTabPositon()` 表达式驱动。
存疑提示：12 个 `trans_NtoM` 在导出 JSON 里 `right_pane` 子层标签**完全相同**（都是 `text_show,basic_hide`），差异只在帧数据；实现按 `m_tab` 选 `trans_<from+1>to<to+1>` 即可（`override.nut:2325`），别靠子层名区分方向。

### 2.3 HELP 界面资产

| 项 | 值 | 依据 |
|---|---|---|
| 包 | `motion/pm_help.psb` | `override.nut:6905` |
| 对象 | 标题进入 → **`help_title`**；游戏内 → **`help`** | `override.nut:6895-6900` |
| 初始 motion | 未指定 → 默认 `show` | `motionpanel.nut:5586-5589` |
| 可用 state | `help{hide 21, normal 1, show 31}`；`help_title{hide 13, normal 1, show 16}` | `pm_help.json` → `object.<name>.motion.<state>.lastTime` |
| 纹理 | 单张 `pm_help/tex-texture.png`（213,608 B）；另有 `assets_lite/webp/motion/pm_help.psb.m/tex-texture.webp` | 目录实测 |
| 面板实例 | `this.MotionPanelLayer()` 新建，`setPriority(22+1)` = 23 | `override.nut:6894`、`6902` |

**关键否定结论**：`pm_help.json` 全文 `"text"` 出现 0 次、`page` 0 次、`getfunc`/`setfunc` 0 次、`bind` 仅 1 处。
→ HELP 没有文本对象、没有分页参数、没有脚本回调，只有一张预渲染图。

## 3. CONFIG 的每一项

### 3.1 表格来源（菜单表写在 PSB 里，不在 .nut 里）

`Android/assets/motion/config.json` → `motioninfo` 前 4 项：

```
MenuButtonList   [[cursor_QSEnable, cursor_TouchEnable],
                  [cursor_MessageSpeed, cursor_AutoWaitTime, cursor_SkipMode],
                  [cursor_VoiceVol, cursor_BGMVol, cursor_SEVol, cursor_MovieVol, cursor_SyncEnable, cursor_SkipEnable],
                  [cursor_MainVoice1Vol..cursor_MainVoice9Vol, null, cursor_SubMVoiceVol, cursor_SubFVoiceVol]]   Count:4
MenuPartsList    [[toggle_QSEnable, toggle_TouchEnable],
                  [sliderText_MessageSpeed, sliderText_AutoWaitTime, toggle_SkipMode],
                  [sliderSound_VoiceVol, sliderSound_BGMVol, sliderSound_SEVol, sliderSound_MovieVol, toggle_SyncEnable, toggle_SkipEnable],
                  [sliderVoice_MainVoice1Vol..9Vol, null, sliderVoice_SubMVoiceVol, sliderVoice_SubFVoiceVol]]     Count:4
VariableNameList [[autoSaveMode, useTouchScreen],
                  [textSpeed, autoSpeed, skipMode],
                  [voiceVolume, bgmVolume, seVolume, movieVolume, voiceSync, voiceCut],
                  [voiceMainChar1..voiceMainChar9, null, voiceSubMChar, voiceSubFChar]]                            Count:4
```

`motioninfo` 末尾 4 个生成表达式（这就是 `genBtnDef` 的调用点，`_cols` 分别为 1/1/1/2）：

```
"@function(...){ return genBtnDef(MenuButtonList, MenuPartsList, VariableNameList, 1, 0); }"   ← 页签0
"@function(...){ return genBtnDef(MenuButtonList, MenuPartsList, VariableNameList, 1, 1); }"   ← 页签1
"@function(...){ return genBtnDef(MenuButtonList, MenuPartsList, VariableNameList, 1, 2); }"   ← 页签2
"@function(...){ return genBtnDef(MenuButtonList, MenuPartsList, VariableNameList, 2, 3); }"   ← 页签3，2 列
```
`genBtnDef( _buttonlistall, _partslistall, _varlistall, _cols, _menuno )` 定义在 `override.nut:2394`。
（`grep genBtnDef` 在 .nut 里只有定义没有调用——调用点在数据侧，别误判为死代码。）

页签数 `m_tabmax = 4`（`override.nut:2227`）；页面 toggle `pageSelect` 的 `max:3`、`loop:1`、`orientation:1`、`getfunc=getTabPositon()`、`setfunc=setTabPosition(state2)`（`config.json` → `motioninfo` 的 `"pageSelect"` 项）。

### 3.2 每项明细

变量名一律拼成 `cf.<VariableName>`（`override.nut:2499` `valuename = this.format("cf.%s", _varname)`）；`cf` = `GetSet(getConfig, setConfig)`（`application.nut:166`）。

| 页签 | 光标对象 | 部件名（parts） | cf 变量 | 类型 / 档位 | 特殊读写 |
|---|---|---|---|---|---|
| 0 basic | `cursor_QSEnable` | `toggle_QSEnable` | `cf.autoSaveMode` | 开关 0/1 | 覆写 `getfunc=getAutoSaveMode()` / `setfunc=setAutoSaveMode(v)`（`override.nut:2514-2518`；实现 `2600-2622` 按 0/1 写 `autoSaveMode`） |
| 0 basic | `cursor_TouchEnable` | `toggle_TouchEnable` | `cf.useTouchScreen` | 开关 0/1 | 仅 `spec=="vita"` 真生效（`savesystem.nut:2142-2148`） |
| 1 text | `cursor_MessageSpeed` | `sliderText_MessageSpeed` | `cf.textSpeed` | 滑条 **6 档**，步进 1/5 | —（`override.nut:2528-2532`） |
| 1 text | `cursor_AutoWaitTime` | `sliderText_AutoWaitTime` | `cf.autoSpeed` | 滑条 **6 档**，1/5 | 覆写 `getAutoWaitTime()` = `1.0-autoSpeed`；`setAutoWaitTime(v)` 写 `autoSpeed = 1.0-v`（`override.nut:2556-2560`；实现 `2579-2587`） |
| 1 text | `cursor_SkipMode` | `toggle_SkipMode` | `cf.skipMode` | 开关 0/1 | valuename 改成 **`"!cf.skipMode"`**（取反显示，`override.nut:2509-2512`） |
| 2 sound | `cursor_VoiceVol` | `sliderSound_VoiceVol` | `cf.voiceVolume` | 滑条 **11 档**，步进 1/10 | —（`override.nut:2533-2537`） |
| 2 sound | `cursor_BGMVol` | `sliderSound_BGMVol` | `cf.bgmVolume` | 滑条 11 档，1/10 | — |
| 2 sound | `cursor_SEVol` | `sliderSound_SEVol` | `cf.seVolume` | 滑条 11 档，1/10 | 覆写 `getSEVolume()` / `setSEVolume(v)`，**同时写 `seVolume` 与 `sysseVolume`**（`override.nut:2562-2566`；实现 `2589-2598`） |
| 2 sound | `cursor_MovieVol` | `sliderSound_MovieVol` | `cf.movieVolume` | 滑条 11 档，1/10 | — |
| 2 sound | `cursor_SyncEnable` | `toggle_SyncEnable` | `cf.voiceSync` | 开关 0/1 | 消费者 `envplayer.nut:3229` |
| 2 sound | `cursor_SkipEnable` | `toggle_SkipEnable` | `cf.voiceCut` | 开关 0/1 | 消费者 `envplayer.nut:3230` |
| 3 voice | `cursor_MainVoice1Vol`…`9Vol` | `sliderVoice_MainVoice1Vol`…`9Vol` | `cf.voiceMainChar1`…`9` | 滑条 **7 档**，步进 1/6 | 每角色语音音量（`override.nut:2538-2542`） |
| 3 voice | `cursor_SubMVoiceVol` | `sliderVoice_SubMVoiceVol` | `cf.voiceSubMChar` | 滑条 7 档，1/6 | — |
| 3 voice | `cursor_SubFVoiceVol` | `sliderVoice_SubFVoiceVol` | `cf.voiceSubFChar` | 滑条 7 档，1/6 | — |
| 3 voice | （`null` 占位） | `null` | `null` | — | 第 10 位是空的，见 `VariableNameList[3][9]=null` |

档位量化：`slider_limit(_val,_num)` = `tointeger(_val*(_num-1)+0.5)/(_num-1)`（`override.nut:2365-2369`）；`slider_limit_6state`（`:2371`）/`_7state`（`:2376`）/`_11state`（`:2381`）；`diff` 同步为 `1/5`、`1/6`、`1/10`（`override.nut:2531`、`2536`、`2541`）。
→ 取值集合：`sliderText` = {0, .2, .4, .6, .8, 1.0}；`sliderVoice` = {0, 1/6 … 1.0}；`sliderSound` = {0, .1 … 1.0}。

### 3.3 改动写到哪里

**脚本不读也不写 `unlocks.json`**（全仓 `grep unlocks` 在 `script_src` 零命中）。

| 层 | 位置 | 内容 |
|---|---|---|
| motion 取/设值 | `override.nut:2499`、`2511`、`2516-2517`、`2558-2559`、`2564-2565` | 表达式 `cf.<name>` / `getfunc` / `setfunc` |
| GetSet 绑定 | `application.nut:166` | `this.cf = this.GetSet(this.getConfig.bindenv(this), this.setConfig.bindenv(this));` |
| 写入口 | `application.nut:221-225` | `setConfig(name, value)` → `::SaveSystem.setConfig(...)` + `this.changeConfig = true` |
| 实际存储 | `savesystem.nut:697-710` → `2745-2767` | `setConfig` 先 `_setConfig` 再 `onConfigUpdate(name)`；`_setConfig` 写 `this.config[name]`（bool 型强制转 bool，`:2754-2756`） |
| 表来源 | `savesystem.nut:217`、`224-226` | `::loadData("config/backup.psb")` → `::Struct(backupData,"systemdata")` → `this.config = this.systemStruct.root.config`（`:226`） |
| 落盘时机 | `application.nut:362-375` | `checkConfig=true`：开前清 `changeConfig`，关后若变过 → `this.sysSave()` |
| 落盘实现 | `savesystem.nut:1424-1444` → `doSystemSave(false)` | 系统存档段（含 `config`），**不是**独立配置文件 |
| 默认值来源 | `savesystem.nut:483` | `this.configInit = this.convertPSBValue(data.root.init)`（同来自 `config/backup.psb` 的 `init`） |

→ 结论：**写到 savedata 的系统存档段 `systemStruct.root.config`；默认值来自 `config/backup.psb` 的 `init` 段。** `unlocks.json` 的 `config` 段是移植侧另存的一份（只有 7 键，见 §7），脚本从不使用。

### 3.4 页签与导航

| 功能 | 位置 | 说明 |
|---|---|---|
| 当前页签 | `override.nut:2283-2286` | `getTabPositon()` 返回 `m_tab` |
| 设置页签 | `override.nut:2288-2293` | `setTabPosition(_val)` → `m_tab_prev=m_tab; m_tab=_val; changePage()` |
| 翻页 | `override.nut:2295-2311` | `nextPage()`/`prevPage()`，循环 |
| 切页动画 | `override.nut:2313-2330` | `if (m_tab != m_tab_prev) setMotion(this.motion = this.format("trans_%dto%d", m_tab_prev+1, m_tab+1));`（`:2325`），并 `m_guide_visible = false` |
| 越界保护 | `override.nut:2317-2321` | 越界只打日志并 return |
| 页签按钮 | `config.json` → `motioninfo` `"pageSelect"` | `layer:"left_pane,left_toggle"`、`max:3`、`loop:1`、`orientation:1`、`togglekey:0`、`bindfunc{A:"moveCursorToRight()", L:"prevPage()", R:"nextPage()", Y:"setDefaultValue()"}` |
| 进页签 | `config.json` `onStart` | `@function(motion){moveFocusToTab(MenuButtonList, MenuPartsList, getTabPositon());}`；实现 `override.nut:2624-2645` |
| 退页签 | `config.json` `onStop` | `@function(motion){restoreFocusToMenu();}`；实现 `override.nut:2647-2656` |
| 焦点变化 | `config.json` `onFocusChange` | `@function(old,new){ForcusChange(old,new);}`；实现 `override.nut:2658-2735`（`_new==0` → 在页签上；`select` 0/1/2/3/4 切换） |
| 每帧 | `config.json` `onMain` | `@function(){updateTextCount();}`；实现 `override.nut:2878-2907` |

每项按钮的通用绑定（`override.nut:2488-2493`、`2548-2554`）：

```
bindfunc.A = toggle 项 ? setButtonToggle("<parts>") : moveFocusButtonOn("<parts>","<btn>")
bindfunc.Y = "setDefaultValue()"      bindfunc.L = "prevPage()"      bindfunc.R = "nextPage()"
dir_parts  = {UP, DOWN, LEFT, RIGHT, B = "pageSelect"}
disable    = "getTabPositon()!=<页签号>"      ← 非当前页签的控件禁用（override.nut:2480、2500）
```
滑条项额外 `dir_parts{UP,DOWN}` + `parts.bindfunc{A,B,Y,L,R}`（`override.nut:2544-2554`）；开关项 `loop=1, nofocus=1`（`override.nut:2520-2522`）。

### 3.5 引导条（底部提示）

`changeNaviMsg()`（`override.nut:2332-2363`）算 `m_guide`，`updateGuide()`（`override.nut:2852-2876`）写到 `guide` 层变量 `type`/`guide`（`getLayerMotion("guide")`，`:2854`）。
`在页签上 = m_tab+1`（1..4）；`页签0 = cursor+5`（5..6）；`页签1 = cursor+7`（7..9）；`页签2 = cursor+10`（10..15）；`页签3 = cursor+16`（16..27）。→ 引导条共 **27 种**状态（4 页签 + 2 + 3 + 6 + 12）。

### 3.6 速度预览文本

`config.json` → `motioninfo`：`{"fontSize":24,"layer":"layer","name":"text","shape":"text_speed","text":["今日から俺たちパートナーだね。よろしく、アイラ",0],"type":"text"}`。
打字机效果由 `MyConfigModeFunction.updateTextCount`（`override.nut:2878-2907`）驱动，只在**页签 1（text）且不在页签栏上**才显示（`if (m_on_tab || m_tab != 1) m = 0;`，`:2892-2895`）；逐字数沿用 `ConfigModeFunction.calcTextCount`（`system.nut:928-970`，`chStep/autoWait` 见 `:931-932`）。

## 4. HELP 的内容从哪来

| 问题 | 答案 | 依据 |
|---|---|---|
| 预渲染图 / 文本 / 分页 | **预渲染图**，单页，无分页 | `pm_help.json`：`"text"`=0、`page`=0、`getfunc`=0、`setfunc`=0、`bind`=1 |
| 图像 | `pm_help/tex-texture.png`（211 KB，唯一一张） | `Android/assets/motion/pm_help/` |
| 图层 | `help_title.motion.normal.layer[0].label = "pm_help"`；`help` 的 `normal`/`show` 用 `レイヤ1` | `pm_help.json` → `object.help*.motion.*.layer[].label` |
| 变体差异 | `help`（游戏内）show 31 / hide 21 帧；`help_title`（标题进入）show 16 / hide 13 帧 | `pm_help.json` → `lastTime` |
| 内容文本文件 | 不知道（脚本里没有）。脚本只传包名和对象名 | `override.nut:6892-6907` |

`openHelp` 原文（`override.nut:6892-6907`）：

```
function openHelp( fromTitle = false )
{
    local _temp = this.MotionPanelLayer();
    local _char = "help";
    if (fromTitle) { _char = "help_title"; }
    _temp.setPriority(22 + 1);
    _temp.open({ chara = _char }, "motion/pm_help.psb");
    _temp = null;
}
```
三点注意：① `this.MotionPanelLayer()` **无参构造**（`motionpanel.nut:5769`：`screen=null, defaultMotionInfo=null`）；
② `open({chara=_char},"motion/pm_help.psb")` **不传 context** → 无 delegate，`exp` 只能用全局函数；
③ `open()` 同步阻塞（`motionpanel.nut:5625-5629` do-while），返回值被丢弃，`_temp = null` 后图层释放。

游戏内同函数不同参：`decideMode` 的 `case "HELP": this.openHelp();`（`override.nut:14543-14545`，`fromTitle` 默认 false → 对象 `help`）；`case "CONFIG": this.cmdConfig();`（`override.nut:14539-14541`）→ `envplayer.nut:7344-7347` → `this.openConfig();`。

## 5. 输入与退出

### 5.1 CONFIG

| 输入 | 行为 | 依据 |
|---|---|---|
| B（取消） | 按钮 `pushB`：`bind:"B"`, `exp:"pushB()"`, `layer:"pushB"`, `motion:"hide"`, `result:""` | `config.json` → `motioninfo` 末项 |
| B 的两段行为 | `pushB()`（`override.nut:2244-2281`）：在页签栏上 → `return true`（**关闭**）；在某一项上 → 先 `moveCursorMotionFocus(dir_parts.B)` 回页签并 `m_on_tab=true`，再 `return false`（**不关闭**） | `override.nut:2248-2280` |
| 关闭判定 | `onMotionButton`：`ret == null || ret` 才继续 → `ret == false` 直接中止，不播 motion、不提交 result | `motionpanel.nut:4403`、`4447-4450` |
| 关闭结果 | `result: ""`（空字符串），**不是** `"cancel"` | `config.json` → `pushB.result` |
| 触摸返回 | 同 B（按钮层 `pushB`） | 同上 |
| 恢复默认 | **Y 键**：`bindfunc.Y = "setDefaultValue()"`（页签 toggle 与每项部件都绑了） | `config.json` `pageSelect.bindfunc.Y`；`override.nut:2490`、`2551` |
| 恢复默认实现 | `setDefaultValue()`（`override.nut:2737-2760`）→ `::Application.askInitConfig()`（`:2739`）→ `SaveSystem.askInitConfig()`（`savesystem.nut:735-742`）→ `confirm("YESNO_INIT","no")` → `initConfig()`（`savesystem.nut:712-733`）→ `redraw()`（`:2740`） |
| 确认文案 | `systemtext.json` → `YESNO_INIT` = `%C設定を初期化しますか？` | `Android/assets/systemtext.json` |
| 重置范围 | **全部配置项**（遍历 `configInit` 覆盖所有 key），不是当前页签或当前项 | `savesystem.nut:727-730` |
| 另有硬件复位 | `resetConfig()`（`savesystem.nut:2769-2777`）会 `systemStruct.clear()`+`gstruct.clear()`，**CONFIG 面板不用它** | `savesystem.nut:2769` |
| 调试 | X 键 → `pushX()` 打印页签/光标列表 | `override.nut:2909-2928` |

### 5.2 HELP

`pm_help.json` → `motioninfo` **只有一项**：

```
{ "bind":"B", "exp":"sysse.play(\"cancel\")", "layer":"", "motion":"hide",
  "name":"cancel", "result":"cancel", "type":"button" }
```

| 输入 | 行为 | 依据 |
|---|---|---|
| B / 触摸 | 播 `hide`（`help_title` 13 帧 / `help` 21 帧），放系统 SE `cancel`，`onProcess("cancel")` 关闭 | 同上；`motionpanel.nut:4437-4450` |
| 翻页（上/下/左右） | **无**。没有翻页按钮、页变量或 `prev`/`next` 绑定 | `pm_help.json` 全文仅 1 个 `bind` |
| A / 决定键 | **无绑定** | 同上 |
| 返回值 | `"cancel"`，被 `openHelp` 丢弃 | `override.nut:6906` |
| 返回后去哪 | `title_help` 返回 `"main_menu"` → 主菜单重开 | `override.nut:6780`；`application.nut:799-802` |

### 5.3 关闭后如何回主菜单

`title_config`/`title_help` 都返回 `"main_menu"`（`override.nut:6638`、`6780`）→ `convTitleResult` 对非 array 原样返回（`application.nut:552-576`）→ `titleLoop` 里 `typeof cur != "table"` 时 `scene` 仍为 null，`while (scene == null)` 退出（`application.nut:682`）→ 主循环 `typeof scene == "string"` 分支 `cur = "main_menu"`（`application.nut:796-806`），且 `scene == "main_menu"` 时 `stopbgm = false`（`:799-802`）→ 下一轮 `titleCommand("main_menu")` → `title_main_menu`（`override.nut:6571`）。
`m_next_func` 在 `title_config`/`title_help` 里**没有清空**（对比 `title_load` 的 `this.m_next_func = null`，`override.nut:6614`、`6628`）；因回主菜单走 `title_main_menu` 而非 `titleMenu` 的 `arg=="title"` 分支，残留值会被 `override.nut:6588` 覆盖，不构成 bug。

## 6. 音量 / 速度生效链路

### 6.1 配置更新广播

`setConfig` 每次都调 `onConfigUpdate(name)`（`savesystem.nut:697-710`）→ `_onConfigUpdate(name)`（`savesystem.nut:2070-2149`）：

| 配置键 | 落到引擎 | 行号 |
|---|---|---|
| `volume` | `::Sound.setMasterVolume(...)` | `savesystem.nut:2074` |
| `bgmVolume` | `::setBgmVolume(...)` | `savesystem.nut:2079` |
| `seVolume` | `::Sound.setGroupVolume("se", ...)` | `savesystem.nut:2084` |
| `voiceVolume` | `::Sound.setGroupVolume("voice", ...)` | `savesystem.nut:2089` |
| `loopVolume` | `::Sound.setGroupVolume("loop", ...)` | `savesystem.nut:2094` |
| `movieVolume` | `::Sound.setGroupVolume("movie", ...)` | `savesystem.nut:2099` |
| `sysseVolume` | `::Sound.setGroupVolume("sysse", ...)` | `savesystem.nut:2104` |
| `sysvoVolume` | `::Sound.setGroupVolume("sysvo", ...)` | `savesystem.nut:2109` |
| `screenSize` | `::baseScreen.setZoom(...)`（下限 0.6） | `savesystem.nut:2127-2140` |
| `useTouchScreen` | `inputHub.enableFrontTouchPad(...)`（仅 vita） | `savesystem.nut:2142-2148` |

`::setBgmVolume` 是脚本侧包装：`sound.nut:3-11` → `::Sound.setGroupVolume("bgm", volume)`（`:9`）；`bgmMute` 时只记值不下发（`:7`）。

### 6.2 逐角色语音音量

`getVoiceVolume(name)`（`application.nut:290-299`）/`setVoiceVolume`（`:301-317`）按 `"voice"+name` 拼键，`name` 来自 `scenario/charvoice.scn` 的 `info.config`（`application.nut:253-257`）。→ 对应 CONFIG 页签 3 的 `voiceMainChar1…9`/`voiceSubMChar`/`voiceSubFChar`。设置后若正播该语音立即 `this.voice.setVolume(value*100)`（`application.nut:315`）。

### 6.3 文字速度 / 自动速度

**脚本里没有 `setMsPerChar` 之类引擎接口**（全仓无该符号）。速度是脚本每帧自算的：

| 量 | 位置 | 公式 |
|---|---|---|
| 逐字间隔 | `envplayer.nut:3227` | `this.chStep = (1.0 - getConfig("textSpeed", 1.0)) * 50.0;` |
| 自动等待 | `envplayer.nut:3228` | `this.autoWait = (1.0 - getConfig("autoSpeed", 1.0)) * 2000.0;` |
| 消息逐字用时 | `envplayer.nut:4908` | `local diffTime = this.chStep * this.actSkipSpeed;` |
| 面板预览 | `system.nut:931-932` | 同公式（`ConfigModeFunction.calcTextCount`） |
| 刷新入口 | `envplayer.nut:3224-3359` | `updateConfig()`：`textSpeed/autoSpeed`、`voiceSync`(3229)、`voiceCut`(3230)、`skipMode→allSkip`(3233)、`drawSpeed`(3268)、`skipSpeed`(3269)、`autoSaveMode`(3271-3334)、`screenSaver`(3336) |
| 效果速度 | `envplayer.nut:3372-3383` | `effectSpeed = drawSpeed * (isSkip() ? skipSpeed : 1.0)`（`:3379`）；`effectSpeedMag = 1/effectSpeed`（`:3380`） |
| 何时生效 | `application.nut:371-374` | 关面板时**只有存在 player 才** `this.player.updateConfig()`；标题状态下 `player == null`，实际延迟到进场景：`envplayer.nut:5547` |

即：从标题改速度只改存档值，真正的 `chStep/autoWait` 刷新发生在下一局 `updateConfig()`。

## 7. 数据缺口

> **2026-10-27 注（HEAD `8466080` / EX52）**：本节两条最严重的缺口已在后续提交补掉（下表已就地标注）。
> 仍成立的：`motion/nowloading.psb`、`config/revision.psb`、`motion/pm_skinship.psb` 三条不影响 CONFIG/HELP。

以下文件被脚本引用但 `Android/assets` 与 `Android/assets_lite` 里都**不存在**（已逐一路径实测）：

| 缺失 | 被谁引用 | 影响 |
|---|---|---|
| ~~`config/backup.psb`~~ **→ 2026-10-27 更正：已有反编译真值表** | `savesystem.nut:217`、`224`、`483`、`1466` | 原文说"最严重：config 全部键/类型/`init` 默认值都来自这里、缺失 ⇒ 无据可依"。**`f2f4964` 补入了 `Android/assets/config/backup.psb.m.json`（51 个配置键的真值表）**，CONFIG 与"恢复默认"已按它实现（`GameSave.system()` 用 `configDefaults` 初始化，见 `docs/存档PC格式与Android落地.md` §4）。原 `.psb` 本体仍不在 assets，但**语义缺口已补** |
| ~~`sound/se.psb`、`sound/bgm.psb`、`voice/voice.psb`~~ **→ 2026-10-27 更正：取消音已能出声** | `sound.nut:64-66` | 原文："HELP 取消音 `sysse.play("cancel")` 放不出声；assets 下无 `sound/`…"。**现在有三条链路**：① 故事内 SE / BGM / 语音走 `Android/psv/sound_body.bin`+索引（ATRAC9）；② EXTRA 的 `cursor/ok/cancel` 走 `assets/sound/sysse/*.wav`（EX50 `953235b` 接入，EX51 `deab4b8` 换成 PSV HE-VAG 原始音源，出处 `override.nut:13/:32/:63/:3890`）；③ 瘦包（`-Plite=1`）不含 `Android/psv` 与 `Android/assets` ⇒ 仍然没声音，`logOnce` 静默跳过、不崩（`MainActivity.kt:2764`） |
| `motion/nowloading.psb` | `motionpanel.nut:5572` | CONFIG/HELP 的 `elm` 不含 `loading` 键，`_show` 不会加载，**不影响**这两个界面 |
| `config/revision.psb` | `application.nut:1016` | 仅调试版本号，且被 `if (0)` 包住（`application.nut:161-164`） |
| `motion/pm_skinship.psb` | `override.nut:6887` | `isla_room` 入口用，与 CONFIG/HELP 无关 |

其它口径差异（非缺失，但实现要注意）：

1. `Android/assets/config/` 只有 4 个文件（`cgmode.json`、`moviemode.json`、`musicmode.json`、`replaymode.json`）；脚本里的 `config/schedule.psb`（`override.nut:9032`）在 assets 里是**根目录**的 `schedule.json`，路径映射不同源。
2. `unlocks.json` 的 `config` 段**只有 7 个键**：`textSpeed=0.6`、`autoSpeed=0.4`、`drawSpeed=1`、`skipSpeed=0`、`bgmVolume=0.6`、`seVolume=0.6`、`voiceVolume≈0.6667`（依据 `Android/assets/unlocks.json` → `config`）。对比 §3.2 需要的 20 键，**缺** `volume`、`loopVolume`、`movieVolume`、`sysseVolume`、`sysvoVolume`、`autoSaveMode`、`useTouchScreen`、`skipMode`、`voiceSync`、`voiceCut`、`voiceMainChar1…9`、`voiceSubMChar`、`voiceSubFChar`；且 `drawSpeed`/`skipSpeed` **不在 CONFIG 面板里**（`VariableNameList` 无此二键），只能外部写入。
3. `config.json` 的 12 个 `trans_*` 导出结构雷同（`right_pane` 子层标签一致），按名字选转场即可。

## 8. 复刻要点（速查）

1. 主菜单 CONFIG/HELP = `TITLEMENU` 面板焦点 3/4；按钮层 `bt_04_lay`/`bt_05_lay`；标签层名 `config`/`help `（尾空格）。
2. 焦点 → 结果串：`3→"config"`、`4→"help"`、`0→"start"`、`2→"extra"`、`5→"isla_room"`（`override.nut:2047-2071`）。
3. CONFIG：`motion/config.psb` + 对象 `CONFIG` + `MyConfigModeFunction` + `checkConfig=true`（关闭即存档）。
4. CONFIG 4 页签 → 4 组 `genBtnDef(..., cols, tab)`，页签 3 是 2 列；档位：文本 6 档(1/5)、语音 7 档(1/6)、音量 11 档(1/10)。
5. 四处特殊读写：`SkipMode` 显示用 `!cf.skipMode`；`AutoWaitTime` 存 `1-autoSpeed`；`QSEnable` 直接读写 `autoSaveMode`；`SEVol` 同时写 `sysseVolume`。
6. 关闭：CONFIG 返回 `""`（B 在项上先回页签，在页签上才关）；HELP 返回 `"cancel"`（仅 B），HELP 只需一张图 + `hide` 动画，无文本/分页。
7. 恢复默认：只有 Y，等于"全部重置为 `configInit`"，带 `YESNO_INIT` 二选一确认。
