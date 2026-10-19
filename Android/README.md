# Android 移植工程 · 总纲

> 2026-10-18。**本目录是 Android 移植的唯一施工入口**；分析结论仍在 `../docs/`。
> 目标：独立 APK，不依赖 ExaGear / Winlator。目标机：平板 10.4（BAH3-W59）· Kirin 820 · Mali-G57 MP6 · **4GB RAM** · 2000×1200。

## 一、架构定案（2026-10-18）

```
┌─ 原生（Kotlin + GLES）────────────────────────────────┐
│  舞台合成 / 立绘差分 / CG / 转场 / 动画                 │
│  文字排版 / 消息窗 / 名字底板（由 pm_main 图层时间线驱动）│
│  情绪符号 ← 离线烘焙的 PNG 序列（运行时无 E-mote）       │
│  影片(SurfaceTexture) / 音频(Oboe) / 存档 / 菜单 / 图鉴   │
└──────────────────────────┬────────────────────────────┘
                           │ 模式切换（进入/退出即销毁）
┌──────────────────────────▼────────────────────────────┐
│  skinship 模块（独立 Activity + WebView）                │
│    FreeMote-SDK WebGL + pm_emt_isl_* 模型 + 物理          │
│    skinship_param / text / lot / mouth / isla_timeline   │
└─────────────────────────────────────────────────────────┘
```

**三条边界**：

1. **主线不跑人物 E-mote** —— 立绘是 image 包的静态差分图。
2. **运行时真正的 E-mote 只有 skinship 一处** —— 关在独立 WebView 里，慢/崩都不影响主线。
3. **motion 包全用 E-mote 的 PSB 格式**，但 UI 类（`pm_main`/`pm_dialog`/`pm_backlog`/`config`）只是**图层时间线**，原生写个简单播放器即可，不需要网格变形。

## 二、已核实的关键数据

| 项 | 数值 | 出处 |
|---|---|---|
| 场景 / 剧本文件 | 716 / 183 | `../docs/Android流程清单.md` |
| 指令种类 | **8** 种 | 同上 |
| 条件表达式 | **6 条** | 同上 |
| 语句形状 | **7 种 / 8 个函数** | 同上 |
| 选项场景 | 163 | 同上 |
| 特殊选择场景 | 69（okigae/schedule/skinship 各 23） | 同上 |
| 主线引用 motion 包 | **仅 `emotion.mtn`**（1021 个 imageFile 取值中 1 个） | 本轮实测 |
| 情绪符号 | 1 个模型 × **PM_EM001–008** | 本轮实测 |
| 宿主 API | **249** 个被脚本调用 | `../docs/Android宿主接口清单.md` |
| 资产 | 原始 1,229 MB → 目标 **470–640 MB** | `../docs/Android资产清单.md` |

## 三、目录约定

```
Android/
├── README.md            ← 本文件（总纲）
├── src/README.md        ← **用 Android Studio 打开的是 `src/` 这一层**（Gradle 工程根）
├── 施工流程.md          ← P0–P10 逐步流程与验收
├── 架构说明.md          ← 三层区分 / 边界 / 数据流
├── assets_manifest.json ← 【产物】资产索引（自动生成）
├── tools/
│   ├── paths.json        ← ffmpeg / FreeMote / PSV / PC 路径
│   ├── make_manifest.js  ← 生成资产索引
│   ├── pipeline.js       ← ★ P1 资产管线（Node，推荐）
│   ├── pipeline.ps1      ← 同上的 PowerShell 版（PS5.1 编码有坑，仅备用）
│   └── minify_json.js    ← 剧本安全压缩
├── logic/
│   ├── flow.js           ← ★ 流程引擎（无 DOM / 无 Squirrel VM）
│   ├── flow.test.js      ← 716 场景校验 + 走一条结局
│   ├── stage.js          ← ★ 舞台状态层（解析/指令/动画/口型）
│   └── stage.test.js     ← 44,111 行全量 buildStage
├── assets/               ← 【产物】webp / scenario / voice / sound
├── src/                  ← Android 工程（Gradle 骨架已建，待编译）
└── FreeMote-SDK-3.8-beta.1/  ← 第三方（仅 Windows 构建工具用，不随 APK 分发）
```

## 四、阶段总览（详见 施工流程.md）

| 阶段 | 内容 | 人日 |
|---|---|---|
| P0 | 骨架 + 工具链 + 内存基线 | 5–8 |
| P1 | 资产管线（WebP/Opus/minify/manifest） | 5–8 |
| P2 | 原生渲染核心（图层/变换/差分/CG） | 15–22 |
| P3 | 原生文字（字库/排版/消息窗/名字底板） | 10–15 |
| P4 | 逻辑层（提取编辑器纯逻辑） | 10–15 |
| P5 | 流程引擎 + 播放循环 + 转场/动画 | 10–15 |
| P6 | 音频 + 影片 + 存档 | 10–15 |
| P7 | 菜单 / 图鉴 / 日记 / 回想 | 10–15 |
| P8 | 情绪符号离线烘焙 + 播放 | 3–5 |
| P9 | skinship WebView 模块 | 10–16 |
| P10 | 适配 / 性能 / 打包 | 5–8 |
| **合计** | | **83–137 人日（17–27 周）** |

## 五、验证闸门（不过就退）

| # | 闸门 | 不过的退路 |
|---|---|---|
| ① | 情绪符号能否用 Windows DLL 烘焙 | 情绪符号也开常驻 WebView |
| ② | FreeMote-SDK WebGL 能否吃本作 3.8 模型 | skinship 改原生（+33–54 人日） |
| ③ | 4GB 内存基线：470MB 图片按需加载是否 OOM | 加大降采样/分章打包 |
| ④ | 原生渲染在 Mali-G57 上 ≥30fps | 降分辨率/减图层 |

## 六、参考文档（`../docs/`）

| 文档 | 用途 |
|---|---|
| `Android移植计划.md` | 原始计划（含工期与难点） |
| `Android流程清单.md` | 剧本驱动层规格 + 流程算法 |
| `Android宿主接口清单.md` | 249 个宿主 API |
| `Android资产清单.md` | 包结构 / 转码预算 |
| `E-mote原生层施工方案.md` | 备用（若 WebView 方案失败） |
| `eluna审计报告.md` / `E-mote与授权分析.md` | 选型依据 |
| `引擎原生层反汇编笔记.md` | 存档路径 / getCalczpos / 原生实现 |

## 七、进度快照（2026-10-18 第三轮：渲染 / 文字 / 音频对齐编辑器）

> 本轮做法：先通读 `../GUI/剧本编辑器.html` 的渲染与执行核心（`buildStage` / `evalAnim` / `applyCmd` /
> `drawChar` / `drawMsgWin` / `renderStage`），把「编辑器已经和游戏逐像素对齐」的结论逐条搬进烘焙器与渲染器，
> 每改一处都留可重跑的证据。

### 7.1 修掉的 5 个真问题

| # | 问题 | 影响面（全库实测） | 依据 / 修法 |
|---|---|---|---|
| 1 | **文本号 off-by-one**：烘焙取 `texts[r.outer]`，而引擎与编辑器都取 `texts[outer-1]` | **每个场景丢掉第一句**，且每句正文是下一句的 | 改回 `-1`；烘焙行数 22,677 → **23,082**（= 23,057 条 TEXT 节点 + 25 条影片伪行，**完全对上**） |
| 2 | **CG 画在立绘下面** | 119 行同时有 CG 与立绘 | 引擎 `classlist` 里 `event` 的 `level=4`；顺序改为 背景→立绘→CG→消息窗 |
| 3 | **背景只认名为 `bg` 的对象** | 丢掉 `layer=0`(628) / `layer=1`(19) / `bg2`(97) | 背景改成数组：`stage`/`layer` 全收、按 `zpos` 降序（224 行是多层） |
| 4 | **BGM / SE 从来没响过**：`applyNodeData` 先判 `p.name !== undefined`，而 bgm/se 条目本身就带 name ⇒ 后面两条分支是死代码 | 892 行 BGM 事件、7,579 条 SE 事件 | `logic/stage.js` 改成先按 `c[0]` 归音频；烘焙出 `bgm`/`se`，运行时用 `sound_body.bin`（ATRAC9）播 |
| 5 | **字距与换行**：字形画在 `pen + bearing(=a)`；正文里的字面 `\n` 不转真换行；行数不裁 | 210 行含字面 `\n`（会画出两个字形）；每字整体左偏 2px | 编辑器已用实机 A/B 否掉 `pen+a`（`ADV_USE_A=false`）⇒ 改画在 `pen`；`setLine` 里转真换行；`maxLines = floor(96/36) = 2` |
| 6 | **立绘全隐**（2026-10-18 实机报「立绘没显示」）：把快照里的**静态 `visvalue` 当透明度**用，而快照存的是动画**起点 0** | **23,332 次绘制里 18,478 次 alpha=0** | 编辑器 `objAlpha()` 静态浏览一律按 1（只有播动画才看 visvalue）⇒ 烘焙侧改为 `alpha = 100`，出场仍用 `trans.time` / visvalue 动画淡入 |
| 7 | **读档后没有 BGM**：BGM 事件只写在「换曲那一行」，从中途恢复就再也碰不到 | 实测从第 57 行恢复：voice 正常、BGM 全程无 | 读档时回扫本场景 `bgmBefore(li)`，并把当前 BGM 写进存档（`bgm` 键） |

附带两处：立绘底图源高改用整张贴图高（原用 `crop.h`，2 条 `マーシャ` 会被纵向压 10px）；
名字底板档位按**码点**数取（原按 UTF-16 长度）、名字在框内垂直居中。

### 7.2 新增的能力

- **BGM**：换曲才切（`bgm` 只在文件名变化时出现），`AudioTrack` 流式循环（不用静态缓冲 —— 立体声 3 分钟就是 34 MB）
- **SE**：最多 4 条并发
- **存档 = 位置 + 全部流程状态**：`{game, sys, readed, medals, routeEnd}` 一起进 SharedPreferences
  （原来只存 `scene + li`，读档后分支条件全变默认值）。`setScnEnd / setRouteEnd / setFileReaded / giveMedal / unlockCostume`
  以前是「认出来就 return」，现在**真记录并持久化** —— 路线结局、图鉴、日记都靠它们。
  每行都会存（进程被系统冻结/杀死时 `onPause` 不一定跑得到），当前 BGM 也在里面。
- **JNI 回传声道数** `nativeLastChannels()`（语音单声道、BGM 立体声，混用会把立体声当单声道放）
- **口型（lip-sync）**：烘焙带 `vols`（60fps 三态）+ `vn`（角色名）；语音开播时开播放头，
  按 60fps 换嘴型后缀（`口_通常` → `口_通常1/2`）。**实测 8,591 条带 vols 的台词里 7,675 条会真的动嘴（89.3%）**，
  差的 916 条是「台上没有这个角色」（旁白/立绘已收），与引擎行为一致。
- **`flipx` 镜像**：51 个立绘实例（アイラ 12 处为主）；用负 u 宽度实现，只翻自身 UV。
- **纹理 LRU**：160 MB 预算，超了按访问序 `glDeleteTextures` —— 原来缓存**永不释放**，
  一张 1024×1024 RGBA 就是 4 MB，4GB 机型玩十几分钟必 OOM。
- **立绘退场淡出**：上一行在台上、这一行没了的人 —— **651 行 / 801 条**，时长取该行 `trans.time`
  （300 ms 515 条、500 ms 241 条，实测分布）。⚠ 只对「`showmode` 去掉可见位」的**隐藏**做淡出；
  `del` 是**硬切**（PC 侧实测 1,056 次里只有 3 次带转场，见 `work/pc_side_report.md` §2）。
- **情绪符号（emo）**：`emotion.mtn` **不是 E-mote 网格**，是「图集格 + 关键帧」的纯时间线。
  `tools/bake_emo.js` 把 8 个 label 压成 **19 个贴图层 / 60 个关键帧 / 2.7 KB**；
  运行时按 60fps 取「≤ 当前帧的最后一个关键帧」，画 256×128 图集里的格子。
  落位 `px = 480 + (xpos + coord.x − ox·zx)·0.75`、`py = 272 − (ypos + coord.y − oy·zy)·0.75`
  （PSB 画布 1280×720 → 960×544 的 0.75；class=layer 的 cameraMode 带 flipy 所以 y 取反）。
  ⚠ 这个 0.75+翻转是**按实机观感校准的**（1:1 时「?」会掉进消息窗），PC 侧报告里把它列为未解项，等你对屏再定。
  **`angle` 旋转**已支持（顶点着色器里加 `uRot/uPivot`，绕图标中心转；PM_EM007 有 6 处角度）。
  调试：`--es emoname PM_EM002` 会把某个符号钉在固定帧上，方便截图比对。
- **BGM 停止**：`replay.state = 0` 是真「停」（**427 处**），以前当成「没变化」所以音乐一直放下去。
  注意 `update.state` 的 0 是**空操作**，别拿错字段（`world.nut:1684-1701`）。
- **转场（trans）**：改成**整帧淡出**，与引擎一致（`envsystem.nut:485` 是「抓屏 → 旧帧 `opacity=255*(1-t)`」，
  不是逐层淡入）。烘焙出 `tr`（**1,724 行**，时长 300 ms 524 / 500 ms 445 / 1000 ms 614 …），
  渲染器把**上一行的整台舞台**（背景 + 立绘 + CG）按 `1−t` 盖在新画面上。
  ✅ **灰度遮罩已实现**（`method=universal`，引擎 `setOpacityMap`）：烘焙时把 `rule`/`vague` 一起写进行里
  （全库 universal **17,610** 处，落地到烘焙行 **9,714** 行带 rule：`map18` 7,884 / `map01` 1,374 / `map501b` 312 / `map27` 74 …），
  渲染器在片元着色器里按**屏幕坐标**采样遮罩图 `webp/image/<rule>.psb.m/<rule>.webp`，
  `alpha = clamp((progress - mask) * 255 / vague, 0, 1)`，于是旧帧按遮罩图案**擦除**而不是整体淡出
  （`map18` 是竖条纹，截图中能明显看出逐条替换）。
  ✅ **blacktrans 也做了**：它是 `trans` 里的字段（`{bgcolor:-1, blacktrans:1, msgoff:1, time:"2000"}`，全库 **2,272 处**，
  time 1000–3000 ms），挂在**命令行**上（`envupdate/pretrans`），所以烘焙时用 `pendingBt` 推给下一条 TEXT 行（落地 **368 行**）。
  渲染：前一半让旧舞台**不透明盖住新画面**、黑幕 0→1；后一半露新画面、黑幕 1→0；
  黑幕画在消息窗**之上**（数据里同时带 `msgoff:1`，正好等价于「这段时间不显示对话框」）。
  ⚠ 还没做：
  旧帧里的**消息窗**没有一起淡（引擎的抓屏会带上），所以会看到「旧画面渐隐、新文字已出」——这是有意的取舍。

### 7.3 一键验收

```bash
node Android/tools/bake_script.js      # 716 场景 / 23,082 行 / 7.99 MB
node Android/tools/bake_emo.js         # 情绪符号：8 label / 60 关键帧 / 2.7 KB
node Android/tools/verify_bake.js      # 缺图 0 / 音频索引缺失 0 / 正文缺字 1（吖，字库本身没有）
cd Android/src && ./gradlew :app:assembleDebug
```

**三个 ABI 都要**（`build.gradle.kts` 的 `abiFilters`）：`arm64-v8a` / `armeabi-v7a` 给真机，
**`x86_64` 给模拟器**。x86_64 那套 FFmpeg 静态库用 `Android/tools/build_atrac9.bat` 补（见 `BUILD_ATRAC9.md`）。
缺 x86_64 时 `Atrac9.available = false`：能玩、能看、能存档，**只是没声音**（不会崩）。

> `verify_bake.js` 逐行检查每个背景/CG/立绘文件是否真在 `assets/webp/` 里、每个 `bgm`/`se`/`v` 是否在索引里、
> 正文与说话人的每个字是否在字库中 —— **退出码非 0 就是有硬错误**。

### 7.3b 消息窗动画（2026-10-18）

PC 版的对话框是 `pm_main` 里 `MSGWIN/show` 的 E-mote 时间线（`mes_ring1`/`mes_ring2` 两个环形子动效）。
完整照搬要跑 E-mote 的帧插值与遮罩；先做一个同调性的近似：

- **整窗淡入 + 上浮 10 px**（**367 ms = 22 帧 @60fps**，按引擎 `MSGWIN/show` 的 lastTime），
  **名字板晚 83 ms**（show 的第 5 帧才出现）；
- **只在「窗口从无到有」时播一次** —— 连续对话每句都重播会看到框在抖；
- 正文逐字显示（28 ms/字）与窗口动画并行。

真要还原环形动效，下一步是在 `bake_ui.js` 里按帧采样 `MSGWIN/show` 的 type-0 图元（12 层 × 38 帧，体量很小），
再让渲染器按时间插值 —— 数据够，风险是遮罩语义没吃透。

### 7.3c PC 存档 → 从 PC 的进度开始（2026-10-18）

`point` 已解出（子代理，见 `../docs/PC存档格式.md` §五）：它是 `curPoint` 标签，
换算文本序号 = **该 point 元素之前最后一个整数元素的值**（0 基 `texts` 下标）。

```bash
# 从 PC 存档的某个槽位生成起点（写进 assets/resume.json）
node Android/tools/make_resume.js --file "game/Plastic Memories/save/0001/savedata_00.bin" --slot 1
# 输出: scene=pm01_08.txt|*start  li=221 (matchedBy=tx, verified=true)

cd Android/src && ./gradlew :app:assembleDebug     # resume.json 随 assets 进包
```

App 在**首次启动（没有本地存档）**时读 `assets/resume.json` 并直接落到那一行；之后仍按原逻辑逐行自动存档。
实测两例（`pm.clear` 后冷启动）：

| 槽位 | 存档 scene / point | 生成 | 实机 |
|---|---|---|---|
| slot 0 | `pm01_04.txt*start` / 4 | `li=0, tx=0, verified=true` | 状态栏 `pm01_04.txt 1/397`，正文「早晨的闹钟格外响亮…」一致 |
| slot 1 | `pm01_08.txt*start` / 265 | `li=221, tx=221, verified=true` | 状态栏 `pm01_08.txt 222/256`，正文「然后几天后。」一致 |

**已读 / 解锁表**（`save/0000/savedata_00.bin` = `systemdata`）：

~~~bash
node Android/tools/make_unlocks.js     # → assets/unlocks.json
#  readedFiles=193  scenes=620  flags=19  rdsceneNonZero=620  beyondSceneList=0
~~~

- `rdfile`（400 位位图）→ **193 个已读资源名**（事件 CG / BGM / 影片）；
- `rdscene`（800 × `{select:int16, text:int16}`）→ **620 个场景的已读文本数**，
  下标 ↔ `scenelist.list[i]`，实测 **0 条越界**（716 个场景，800 槽里只有 716 可能被用）；
- `sysflag0` → **19 个全局解锁位**（`diary_00` / `movie_00` / `scn_end_00..02` / `costume_00` / `isla` …）；
  其中 `sc1_*/sc2_*/sc3_*/sc5_*` 按 **4 bit/项** 解成 **69 项日程状态**（0 未开启 / 1 开过没打 / 2 本次新开 / 3 本週目通关 / 5 前週目通关 / 15 哨兵），
  写进 `unlocks.json` 的 `schedule`；依据见 `work/flags0_bits.md`（`override.nut:7265 getArrayFlag`，字段名是 `format` 拼的，
  所以「在 `.nut` 里搜不到」是假象）。

App 启动时导入（只在本地为空时导一次），并把「这一句读过没有」显示在左上角：
`pm01_04.txt 1/397 【已读】`（`tx < rdscene[key].text`）。

⚠ 仍未导入：`flags0` 的剧情标志（`sc*_*` 是打包位域，位含义未解）。

**标题界面（2026-10-18）**：启动先到标题（Plastic Memories / 剧本播放器 · Android），
四个按钮：**继续**（有本地存档时）/ **从 PC 存档开始**（本地为空但有 resume.json）/ **新游戏** / **图鉴** / **退出**。
之前是一进 App 就直接播剧情，没有入口。调试跳转（scn/scene/emoname/skip）或 `--ei notitle 1` 会跳过标题。
「继续」的取位顺序：本地存档 → `assets/resume.json`（PC 起点）→ 序章；「新游戏」清档 + `Flow.resetAll()`。

**图鉴（2026-10-18）**：`GalleryActivity` —— CG 一览（184 张，4 列 16:9 网格，未解锁显示「？」、点开可**左右翻页**）/
BGM 一览（52，**点一下直接播**，正在播的那首标 `▮▮ …（播放中）`，再点停止）/ 影片一览（**20 部，直接列 `assets/movie` 里真实存在的 mp4**，点一下 ExoPlayer 播）。
名单来自 `assets/filelist.json`（`node Android/tools/make_filelist.js` 生成；就是 `scenario/filelist.scn.m.json` 的 244 条），
解锁状态取 `Flow.readed`（PC `rdfile` 193 位 + 本机 `setFileReaded`）。缩略图直接读
`webp/image/<名字>.psb.m/<名字>.webp`（CG 条目名与 image 条目同名，已核对 `pm_ev001a`）。入口在顶栏「图鉴」。

> ⚠ 影片有个坑：`filelist` 里的 `pm_mv001..007` 和 `assets/movie` 下的真实文件名（`END01/END02/END03/op/PM_MV001…`）**对不上**，
> 所以影片一览不用 filelist，直接列 assets 目录；BGM 则相反 —— `filelist` 的 `pm_bgm001..052` 与 sound 索引完全一致，能对上。

**存档槽位（2026-10-18）**：顶栏「存档」→ 4 个槽位（**自动 + 1/2/3**），列表显示场景 + 台词预览 + 时间；
点手动槽位可选「保存到此处 / 读取此处」。槽位里存的是 `scene / li / bgm / 台词预览 / 时间 / flags`（flags 与自动存档同一套 JSON，
所以读档后分支条件、已读表、勋章都会一起回来）。读档会停掉当前 BGM/语音并把槽位的 BGM 重新排上。
调试：`--ei saveslot 1` / `--ei loadslot 1`。

**标题背景**：用固定事件 CG `webp/image/pm_ev001a.psb.m/pm_ev001a.webp`（960×544）撑满 + 60% 黑幕，
菜单叠在上面。⚠ 一开始想用「上次玩到哪」的自动缩略图当背景，结果那是一帧**全黑**画面（刚切场景时截的），
所以标题固定用 CG；顺带把自动缩略图的抓取点从 `li % 20 == 0` 挪到 `== 12`，避开切场景那一帧。

**槽位缩略图**：保存时会截当前 GL 画面 —— `StageRenderer.captureFrame()` 在 **`onDrawFrame` 最末尾**
`glReadPixels` 读整帧（GL 原点在左下，要垂直翻转）→ 居中裁 16:9 → 320×180 PNG 写到 `filesDir/slot<N>.png`，
菜单里以 160×90 显示（空槽是深色块）。**自动存档也留一张**（`filesDir/slot0.png`，每 20 行抓一次）。
⚠ 两个坑：① `glReadPixels` 必须在本帧画完、buffer 交换之前；② 第一次我把这段放进了 `drawEmos()` 末尾，
而 `drawEmos` 在没有情绪符号时会**提前 return**，于是回调永远不来、日志里一片安静 —— 挪到 `onDrawFrame` 结尾才对。

**换装**：图鉴第 5 页，15 套（资源名 `cos_aa`…`cos_ao`），解锁位来自 `sysflag0.costume_00` 的 **1 bit/套**
（本机 `0x7fff` = 全解锁 15/15；`0`/`3` 是默认装）。没有立绘资源（服装在 E-mote motion 里），所以只列名字与状态。

**日记（日程）**：图鉴第 4 页，69 条（`node Android/tools/make_schedule.js` 从 `config/schedule.psb.m.json` 生成 `assets/schedule.json`），
每条显示 `2-18 满・扎克的茶话会【前週目通关】`，状态就是上面 `sysflag0` 解出来的 4 bit。
⚠ 这些日程场景本身**没有正文**（`*diary_*` 场景只有 BGM 指令，81 个里只有 6 个有台词），所以点开只显示名字 + 状态。

**回想（2026-10-18）**：顶栏「回想」打开**全屏列表**（原来是 AlertDialog 里一整块文本）——
名字金色、正文白色、打开自动滚到最新一条、标题显示条数；**有语音的行前面标「▶」，
点一下重播那句语音**（走和正文同一条解码管线，只是不驱动口型）。历史存 `(说话人, 正文)` 而不是拼好的字符串，
所以说话人不再混进正文里。调试：`--ei backlog 1` 会推进 8 句后自动打开（截图用）。

**文字速度 / 自动间隔（2026-10-18）**：照引擎公式从 PC 配置取 —— `envplayer.nut:3227/3228`
`chStep = (1 - textSpeed) * 50`、`autoWait = (1 - autoSpeed) * 2000`；
`make_unlocks.js` 把 `config` 段写进 `unlocks.json`（本机 `textSpeed=0.6`、`autoSpeed=0.4`），App 启动时读到
**20 ms/字、自动等待 1200 ms**（logcat `speed: msPerChar=20 autoWait=1200`）。原来是写死 28 ms/800 ms。

**「跳过」只跳已读**：有了 `rdscene` 之后，跳过模式碰到没读过的台词就自己停
（引擎 `skipMode` 就是这个语义）。调试：`--ei skip 1` 直接开跳过；日志会打
`skip stop: unread at <场景> #<行>`。实测 `pm00_01.txt|*start #0`（该场景不在 rdscene 里）立即停下。

**立绘小幅移动（xpos MoveAction）**：数据里最常见的写法是 `[{"time":0,"value":"@-15"},{"time":500,"value":"@"}]`
—— 先瞬移 −15 px，再用 500 ms 滑回原位（角色「退半步」）。烘焙成 `c[13] = [t0,d0,t1,d1,…]`
（**time 是「这一段走完要多久」**，所以关键点时刻 = 前面各段之和，不是把 time 当绝对时刻），
渲染器按播放头在相邻关键点之间线性插值，叠到 `dx` 上。落地 **2,368 条立绘**（全库 xpos MoveAction 8,882 处）。

**选择支**（2026-10-18 实测）：`pm01_01.txt|*dummyselect1` 渲染出两个选项，点第一个后跳到 `*selectA1`
（状态栏 `pm01_01.txt 1/8`，画面换成满的单人特写，带【已读】标记）。

### 7.3h 标题界面复刻（2026-10-19）

原版开始流程的界面**不是自己设计的**，而是从 `webp/motion/pm_title.psb.m`（10 页图集）解出来的：
`GUI/资源/motion/pm_title.psb.m.json` 里 8 个对象、若干状态（normal/over/press/select/hide/show），
部件 = `{ src: 'tex#00N', icon: '0001', coord: [x,y,z], zx, zy, opa }`，坐标以屏幕中心为原点。

| 工具 | 作用 |
|---|---|
| `Android/tools/bake_title.js` | 递归展开嵌套状态 → `assets/title.json`（20 个状态的部件表 `[page,u,v,w,h,x,y,dw,dh,a]`） |
| `Android/tools/preview_title.py` | 用 Pillow 按表拼图，**先验证解析正确再写 Kotlin** |

验证：拼出的 `work/_smoke/title_preview_card.png`（Press START 卡片）与 `title_preview_menu.png`（主菜单）
与原版截图 `Android/屏幕截图 2026-10-19 194637.png` / `194625.png` 肉眼一致（logo 195,56 / 胶囊 370,351 / 剪影 0,444 / NEW GAME 140,54 / CONFIG 237,373 / HELP 308,461）。
**App 端已实现（第 2 轮）**：`StageRenderer.setTitle("card"|"menu"|"…")` 按部件表用 GLES2 贴图；
卡片 → 点击 → **上移 0.40 s** → 菜单**从下滑入 0.34 s**；`titleHit()` 取**面积最小**的部件做命中（背景铺满全屏，不这样永远命中背景）；
`new game` 清档进序章、`continue` 继续、`extra` 图鉴、`config` 设置。截图：`work/_smoke/gl_card3.png` / `gl_menu.png` / `newgame_started.png`。

注意：`drawQuad` 的 uv 参数是**像素**，不是 0..1。

细节见 `docs/标题界面复刻.md`。
### 7.3g PC 风格开始界面（2026-10-19）

布局照 PC 的标题界面：左上 wordmark（`PLASTIC MEMORIES` + 副标题），左侧竖排菜单（每项左边一条金色竖条），
背景用事件 CG `pm_ev001a` 铺满 + 60% 暗幕。菜单项与去向：

| 菜单项 | 去向 |
|---|---|
| 继续游戏 | 本地存档 → `resume.json` → 序章（有存档/有起点才可点） |
| 开始新游戏 | 清档 + `Flow.resetAll()`，从序章开始 |
| 读取存档 | 4 槽位面板（自动 + 1/2/3，带缩略图） |
| CG 鉴赏 / 音楽鉴赏 / 影片鉴赏 / 回想（日记） | 打开 `GalleryActivity` 并落到对应页（`putExtra("tab", 0..3)`） |
| 设置 | 面板：**文字速度**（慢/标准/快 = 40/20/12 ms 每字）+ **BGM / 音效 / 语音音量**（0/25/50/60/75/100%），点一行循环取值、立刻生效并存进 `SharedPreferences("settings")` |
| 退出 | finish |

鉴赏数据改成**以 PC 配置为准**（`node Android/tools/make_gallery.js` → `assets/gallery_pc.json`）：

| 页 | PC 数据源 | 结构 |
|---|---|---|
| CG 鉴赏 | `config/cgmode.psb` | **89 组 / 185 张**，按组展示（原先是 184 张平铺） |
| 音楽 | `config/musicmode.psb` | 52 首 |
| 影片 | `config/moviemode.psb` | 8 部（`op` + `PM_MV001..004/010..012`，文件都存在） |
| 回想（日记） | `config/replaymode.psb` | 81 条 `[id, 剧本, 场景]`，标题取自 `scenelist`；**其中 6 条结局日记有正文**（`A02_01a` / `A04_01a..e`），列表标「📖 N 句」，点开是**可滚动阅读器**；其余 75 条只有 BGM，点一条从该场景开头重播（封面图曾试过，对话框里 ScrollView 只显示封面、正文被裁，已回退，见代码 TODO） |

**设置的存储与优先级**：启动时先读 PC 配置（`unlocks.json` 的 `config`）当默认值，再用 `SharedPreferences("settings")` 里的用户值覆盖；
改设置会立刻 `renderer.setMsPerChar()` / `AudioPlayer.setVolumes()`，不用重启。

**标题 BGM**：PC 的 `TITLEBGM` 在 `override.nut:6444` 被设成 **`pm_bgm048`**（`application.nut:592 playTitleBgm`），
开始界面出现时起播（已在播就不重复），进入游戏时 `beginGame()` 会先 `stopBgm()`，避免场景没有 BGM 事件时把标题曲带进正片。

**CG 组内翻页**：点组卡片开大图，对话框底部三个按钮 **‹ 上一张 / 下一张 › / 关闭**（点翻页不关闭，自己接管 onClick）。

实测：开始界面截图 `work/_smoke/pc_title3.png`；点 CG 鉴赏 → `CG 鉴赏 已解锁 82/89 组`（`title_to_cg.png`）；
点 音楽鉴赏 → `BGM 一览 已解锁 50/52`（`title_to_music.png`）；回想页 `可重播 60/81`（`replay3.png`）。
### 7.3f 音频与卡顿改造（2026-10-19）

**爆音三处根因 + 修法**（`AudioPlayer.kt`）：

| 根因 | 修法 |
|---|---|
| 所有音轨都用默认音量 1.0，语音+BGM+SE 叠加削波 | 按 PC 配置设总线音量：**bgm 0.6 / se 0.6 / voice 0.667**（logcat `vol bgm=0.6 se=0.6 voice=0.6666667`） |
| BGM 循环点：整轨首尾被衰减 5 ms 再硬回 0 | 去掉整轨淡入淡出，改成**首尾 20 ms 交叉淡化**（循环点连续） |
| 停止时直接 stop/release，波形被截断 | 停止前**40–60 ms 线性降音量**再停，且在后台上线程做（`audio-fx`） |
| `play()` 早于首次写入（起播 underrun） | 先预写半个 buffer 再 `play()`；写线程提到 `THREAD_PRIORITY_AUDIO` |
| **卡顿时爆音**：BGM 缓冲只有 ~340 ms，一次卡顿就抽干 → underrun click | 缓冲加到 **~0.5 s**（`buf=96000B`）；出现 underrun 会打 `bgm underrun #N` |
| 每次切 BGM 都 `copyOfRange` 一份 30 MB 数组（GC 尖峰） | 交叉淡化改成**原地做**，不再复制 |
| 语音+BGM 同时响时总和 > 1.0 | 全部总线再加 **0.85 余量**（bgm 0.51 / se 0.51 / voice 0.567） |

**卡顿三处根因 + 修法**：

| 根因 | 修法 |
|---|---|
| `captureThumb` 在 GL 线程做 `glReadPixels` + PNG 压缩 | 只留在 GL 线程读像素，裁剪/缩放/PNG 压缩丢后台线程 |
| `texOf` 在绘制循环里同步 decode WebP | 两段式：后台线程只解码成 Bitmap，GL 线程每帧最多上传 2 张；并按**当前行 + 下一行**预取 |
| `stopBgm()` 里 `join(200)` 在 UI 线程 | 不再 join，改为置标志 + 后台淡出释放 |

**A/B 开关**：`--ei synctex 1` 回到老的同步解码路径；`--ei bench 1` 强制连续渲染以便看帧耗时（日志 `frame: n=.. avg=.. p95=.. max=.. over32=..`）。

### 7.3d 回归脚本（2026-10-18）

| 脚本 | 用途 |
|---|---|
| `Android/tools/smoke_adb.ps1 -Scene 'pm01_01.txt\|*start' -Taps 30` | 单场景点 N 下，出 logcat + 截图，打印 FATAL / 我方报错计数 |
| `Android/tools/soak_adb.ps1 -Scenes 'a,b,c' -Taps 30` | 多场景依次跑（**逗号分隔字符串**，不是数组），逐场景抓 log 到 `work/_soak/`，汇总 FATAL / missing / fail |
| `--ei skipall 1` | 跳过时不看已读状态，用来长跑遍历剧情（默认跳过只跳已读，见 §7.3c） |

实测：4 场景 × 40 击 → `issues=0`；`skipall` 从 `pm00_01` 跑 50 秒跨到 `pm01_01.txt 73/473`（跨场景 + 换 BGM + 双立绘），无报错。

### 7.3e 两处细节验证（2026-10-18）

- **影片事件**：`pm3-24.txt|*selectA` 第 0 行是 `sysmovie PM_MV012`，进场景即全屏播放（状态栏 `▶ PM_MV012`）；
  点一下跳过 → 立刻回到场景第 2/9 行（艾拉婚纱 CG + 「虽然感觉很害羞」）。截图 `work/_smoke/movie_event.png` / `movie_after.png`。
- **`msgoff`**：原始剧本里出现 **1,654** 处（`blacktrans` 原始 531 处）。它作用在「命令行之间」——
  引擎的 TEXT 行一律显示消息窗，而我们**只渲染 TEXT 行**，所以除 `blacktrans`（已用黑幕覆盖，等价于不显示窗口）外，
  `msgoff` 对本播放器没有可见影响。这条写在这里，免得以后有人以为是漏做。

### 7.4 实机 / 模拟器差异

- **模拟器（x86_64）**：2026-10-18 补了 x86_64 的 FFmpeg 静态库，音频三路都能验收；缺库时也兜底成静音而不是崩溃。
- **纹理内存**：160 MB LRU；真机 4 GB 与模拟器的分配策略不同，长时间连播看 logcat 的 GC / OOM。
- **读数带**：左上角一行「场景名 行号/总行 说话人 ♪BGM」—— 报问题时直接截它。
- **长按画布**：清档（现在会弹确认，免得误触把进度和标志一起抹掉）。
- **调试跳转**（不影响正常流程，`MainActivity.onCreate` 读 intent extras）：
  ~~~bash
  adb shell am force-stop com.plamemo.player
  adb shell "am start -n com.plamemo.player/.MainActivity --es scene 'pm01_01.txt|*start' --ei li 46"
  # --ei fadems 3000   把退场淡出拉长，方便截图看
  ~~~
  ⚠ 必须先 force-stop：热启动只会把 intent 投给已有实例，`onCreate` 不会重跑（我踩过一次，白截图三张）。
- **连点**：语音带代数守卫，解码没跑完就翻页时旧语音不会在新台词上开口。

### 7.6 PC 侧实测结论（子代理，权威依据 `../work/pc_side_report.md`）

> 6 个悬而未决的问题已逐条查证：`work/pc_side_report.md`（312 行）+ 探针 `work/_pcprobe/`。
> 下面每一条都直接改过实现，**别再按猜测改回去**。

| 问题 | 结论（带数字） | 对本工程的影响 |
|---|---|---|
| `visvalue` 语义 | 静态值只有 `0`（850 条，全是淡入起点），**非 0 非 100 的静态值 0 条**；838/838 个含静态 0 的列表都带 fade；原生 `setOpacity` 无第二个乘子 | 「静态一律 100%」成立；但 `["visvalue",0]` 必须当**淡入起点**（变更 121 的 bug 根因） |
| 退场时长 | **没有退场专用时长**。`del` = 立即（1,056 次，中途 325 次里仅 3 次带转场）；`showmode` 去可见位 + `hideact` = 淡出（**681/681 都带 trans**），时长 == 该行 `trans.time`（300×393 / 500×236） | 烘焙只对「隐藏」出 `gone`（651 行 / 801 条），`del` 硬切 |
| `trans` 三种 method | 引擎只有 **universal 一条分支**（`envsystem.nut:401-419` → `setOpacityMap`）；`crossfade` 与空串**完全等价**；机制是**抓屏后旧帧 `opacity=255*(1-t)`**，不是逐对象交叉淡入；rule 是 image 包 `map*` 的 960×544 灰度遮罩；`blacktrans` 486 处 | 我们是「逐层交叉淡入」——形似但不等价；要更真得做抓屏 + 遮罩 |
| 消息窗时间线 | **60 fps**（原生 `ms×60/1000`）。`MSGWIN/show` = 22 帧（367 ms）、`hide` 11 帧、`normal` 1 帧；`nameon`/`mes_ring*` 在 41 份源码 **0 命中**，是 pm_main 内部嵌套子动效；`show` 只在「隐藏→显示」播 | 动画时长改成 367 ms、名字板 83 ms（第 5 帧）；「只在窗口出现时播一次」的门控与引擎一致 |
| BGM `state` | `update.state` 只有 1/2，**0 没有 case**；真正决定播停的是 `replay.state`（0=stop / 1=play）。快照里两者恒等：0/0 = **4,490** | `state=0` 现在真的停（427 处 `bgmStop`），不再当「没变化」 |
| 情绪符号 | **不是 E-mote 网格**：class=layer、8 个 icon、144 个关键帧只有 `icon/coord/zx/zy/opa/angle`、0 处 vertex·bone、无 `format:emote`；实际只用 6 个 label（EM002/7/8/4/3/6） | **可以原生画**：拿图集 256×128 + 关键帧表即可，落位 `(480+xpos, 272+ypos)` 1:1 |

### 7.5 还没做（按优先级）

1. **情绪符号的落位口径**（0.75 + Y 翻转）待你实机对屏；旋转已支持
2. **转场遮罩**：引擎是「抓屏 + 灰度遮罩 + 旧帧淡出」，我们是逐层交叉淡入；`blacktrans` 486 处还没做
3. **`zoomx` / `rotate` 的动画**：只取了静态值（`flipx` 已支持）
4. **解码串行**：BGM 换曲时语音会等（ATRAC9 有全局状态，暂时同一条线程）
5. **消息窗九宫格拉伸**：现在按烘焙时的固定尺寸画，窗口放大时不会拉伸
