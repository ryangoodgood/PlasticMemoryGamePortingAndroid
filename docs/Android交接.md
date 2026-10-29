# Android 原生播放器 · 交接文档

> 一页说明：**现在能做什么、怎么跑、哪里是坑、还差什么**。
> 文档分工：本页=工程交接 · `docs/开始流程现状.md`=开始流程权威现状 · `docs/README.md`=文档索引 · `工作记录.md`=逐轮日志（1–225）。
> 生成于 2026-10-18（第 25 轮），2026-10-20 增补开始流程复刻，**2026-10-27 就地更正音频/存档两处**（当时 HEAD `8466080` / EX52）；现状表见 [`进度总览.md`](进度总览.md)。
> **2026-10-29**：基准 HEAD `9f7cba3`（EX83，全量包 1,233,358,474 B）；**下一步主线 = E-mote 运行时实现**（[`E-mote路线定案与E0.md`](E-mote路线定案与E0.md) §七）；EXTRA 右侧滚动条**决定不做**。

## 一、一句话现状

> **2026-10-20 起，开始界面的渲染方式换了**：不再用离线烘焙的静态部件表，而是**运行时直接解释原始 `pm_*.psb.m.json`**（`MotionDoc.kt` + 无损 PNG 图集）。验收口径也升级成 **1:1 逐像素**（`work/verify_start.py`）：
>
> | 画面 | MAE / 255 |
> |---|---|
> | 主菜单（光标停 CONFIG，与原版同状态） | **0.779** |
> | 主菜单（光标停 NEW GAME） | 1.895 |
> | 标题卡（摩天轮相位 0） | **2.350** |
>
> 复跑：`python work/verify_start.py`（内部会 `wm size 960x670` 让 Surface 正好 960×544，跑完复原）。
>
> **解释器的逐条语义**（层类型 `type` / `priority` 反序 / `lastTime`·`loopTime` / `easing`+`ccc`·`zcc` / 预乘 alpha / `bm` / 离散参数 / 调试开关）见 **§三点五**。

《可塑性记忆》PC 版的**原生（Kotlin + GLES2）播放器**已经能完整播放：716 场景 / 23,082 行台词，
背景（多层）、立绘（差分脸、flipx、淡入淡出、小幅移动）、CG、情绪符号（含旋转）、消息窗（367 ms 淡入 + 名字板 83 ms）、
整帧转场（含灰度遮罩与 blacktrans）、语音 / BGM（ATRAC9 直解）+ **SE（两路：故事内 SE 走 ATRAC9；EXTRA 的 UI 音效是 PSV 原始 HE-VAG 解出的 WAV，EX51 `deab4b8`）**、逐行自动存档 + 手动槽位（**EX49 `8ef535a` 起是 PC 格式 `Android/data/.../save/`**）+ 缩略图、
**PC 版开始流程的原生复刻**（启动弹窗 → PM_boot 影片 → 标题卡「Press START」→ 主菜单 → EXTRA 面板 → CG/音楽/影片/回想，见 `docs/开始流程现状.md`）、
图鉴（CG 184 / BGM 52 / 影片 20 / 日记 69）、回想（含语音重播）、**PC 存档导入（位置 + 已读/解锁/日程）**。

## 三点五、运行时 PSB 解释器（`MotionDoc.kt`）

> 2026-10-20 起，开始界面不再用「离线烘焙的静态部件表」，而是**播放时直接解释** `Android/assets/motion/pm_*.json`（FreeMote 从 `pm_*.psb.m` 反编译出来的 motion 面板）。本节只写**能在代码里指到位置**的语义；界面↔数据对照、验收数字见 `docs/开始流程现状.md`，还剩的三项（胶囊/存档页/粒子）见 `docs/剩余三项施工计划.md`。

**为什么不能在烘焙阶段拍平**（`MotionDoc.kt:6-16` 的文件头注释）：开始界面几乎全是时间线 —— 状态带 `lastTime`/`loopTime`，每层 `frameList` 是关键帧要插值，`priority` 自己就是条动画（光标会插到标签前后），`type=3` 要按自己的时钟播（摩天轮 615 帧循环），`param`/`select` 直接「拖动」整条时间线。拍平一次，就永远对不上原版。

**入口与数据流**：`parts(obj, state, elapsed, params, selectFor)`（`MotionDoc.kt:421-426`）→ 递归 `sample()` → 返回**从后到前**的 `Part` 列表；渲染器 `drawMotionParts()` 按 `Part` 的 `tex/icon/cx/cy/sx/sy/opa/angle/bm` 逐张贴（`StageRenderer.kt:1618-1651`）。装载在 `init`（`MotionDoc.kt:86-107`）：`source/*` 页、`object/*/motion` 状态、顶层 `easing` 收进三张表；`icon(page, icon)` 取 `left/top/width/height/originX/originY`（`:139-149`）。

### 3.5.1 层类型 `type`（实测）

| `type` | 语义 | 代码位置 / 证据 |
|---|---|---|
| **0** | 普通层：按 `frameList` 找当前 content 段并插值 → 产出一个部件 | `MotionDoc.kt:314-385`（`sample()` 主循环） |
| **1** | `area`：**只用于命中，不画** | `MotionDoc.kt:317`（`if (L.type == 1) continue`）、`hitRects()` `:429-445` |
| **2** | 容器：自身可以完全没有 content，靠 `children` 向下递归 | `MotionDoc.kt:336-339`、`sampleLayers()` `:388-402`；`TITLEMENU/show` 的 `bt_01_lay`…`bt_06_lay` 实测都是 type 2 |
| **3** | **嵌套另一个对象的状态**：`src` = 对象名、`icon` = 状态名，用自己的时钟递归 `sample()` | 判定 `:366`、递归 `:367-372`；`TITLEMENU/show` 的 `isla`/`base` 实测都是 type 3 |
| **4** | 粒子发射器：自己不出图，产出一个 `emitter` 部件交给渲染器模拟 | `MotionDoc.kt:341-365` → `StageRenderer.kt:1653-1716` |
| **7** | 掩膜层：`pm_title.json` 里 4 个（`TITLEMENU/show2`、`TITLEMENU/hide3`、`TITLE_MENU_BASE/show2`、`TITLE_MENU_BASE/hide2` 的 `レイヤ1`）；**代码没有对应分支**，按普通层走，渲染器不实现掩膜 | 数据实测 + `工作记录.md` 第 199 条末段 |

⚠️ **容器/嵌套不是按 `type` 数字分派的**：容器靠 `children` 非空（`:336`），嵌套靠 `src` 命中 object 表且不以 `tex#` 开头（`:366`）。`type=2`/`type=3` 只是数据里与这两种形态一一对应，代码里没有 `type == 2` / `type == 3` 的分支。

### 3.5.2 绘制顺序 `priority`：`content` **首元素在最前**，所以要反序画

- `priority` 本身是动画（`time` + `content`）。`orderAt()` 取 `time <= t` 的**最后一条**（`MotionDoc.kt:261-278`）。
- `content` 是层下标数组，**首元素 = 最前面**；绘制循环因此必须反序：`for (oi in order.size - 1 downTo 0)`（`MotionDoc.kt:313-314`，注释就写在 `:313` 上）。
- 数据里没有 `priority` 时用 `IntArray(n){ n - 1 - it }`（`:277`），即声明顺序的**最后一层在最前**。
- 证据链：反序前离线 MAE 30.8、反序后 11.4（`工作记录.md` 第 186 条第 ② 点）。

### 3.5.3 `lastTime` / `loopTime`

- `lastTime` = 状态长度（帧，60 fps），缺省 **1.0**；`loopTime` 缺省 **-1.0**（`MotionDoc.kt:169-173`）。
- **`loopTime = -1`：播一次，到 `lastTime` 停住**（不做取模）。
- **`loopTime >= 0`：循环起点**，其中 `loopTime = 0` 表示整段循环。回绕在 `MotionDoc.kt:301-311`：`tt >= lastTime` 时 `tt = from + ((tt - from) % (lastTime - from))`，`from = loopTime<=0 ? 0 : loopTime`。
- 不做取模的后果（当时实测）：摩天轮（615 帧）与光标脉动（61 帧）过 `lastTime` 后**完全静止**（连拍 6 帧「不同像素 = 0」）；补上后每帧约 **1.3 万像素**在变（`工作记录.md` 第 187 条第 ③ 点）。
- ⚠️ **「起点」是本项目的实现，不是已证实的引擎语义**：`bt_START/on`（lastTime=101、loopTime=40）按「起点」实现时，两层加法闪光（t=20–32）只会出现一次，而录屏里胶囊亮度是周期性的。这条分歧已登记在 `docs/剩余三项施工计划.md` §一.1.2，待 `--ei tfreeze` 逐相位实测定论；在那之前别把本节当原版语义引用。

### 3.5.4 缓动：顶层 `easing` + 帧上的 `ccc` / `zcc`

- 顶层 `easing` 是**自然三次样条**表：每条 `[{p,x,y}]`，`x`/`y` 是归一化采样点，**`p` 是各节点的二阶导数 M**（首尾恒为 0，正是自然样条的边界条件）。校验：4 条曲线代进三对角方程 `h[i-1]M[i-1] + 2(h[i-1]+h[i])M[i] + h[i]M[i+1] = 6(s[i]-s[i-1])`，**全部内部节点相对误差 0.0000**（`MotionDoc.kt:21-30` 的注释；核对过程见 `工作记录.md` 第 200 条）。`pm_title.json` 实测 **4 条**，键名就是 `p`/`x`/`y`。
- 求值 `easeAt(idx, u)`：`h = x[i+1]-x[i]`、`a = (x[i+1]-u)/h`、`b = (u-x[i])/h`、`s = a·y[i] + b·y[i+1] + ((a³-a)·M[i] + (b³-b)·M[i+1])·h²/6`（`MotionDoc.kt:118-130`）。
- **`ccc` = 这一段用第几条曲线**（帧 content 上的整数）。段首帧有 `ccc >= 0` → `easeAt(ccc, f)`；否则走 `easeFor` 实验钩子（默认空 `:249`）→ **线性**（`MotionDoc.kt:325-332`）。**没有 `ccc` 的段仍然线性**，不是全局改。
- **`zcc` = 同一套索引，但作用在缩放通道：已解析、未接入**（`Content.zcc` `:40-41`；读取 `:238`；求值处只用 `ccc`）。接上会改卡片胶囊与徽章，没有参考可验证，故意不动（`工作记录.md` 第 200 条）。
- ⚠️ 现状的坑：`ccc` 只在顶层 `sample()` 的段里生效，**children 的段插值仍是线性**（`sampleLayers()` `:397-400` 没有 ccc 分支）。

### 3.5.5 预乘 alpha（一行代码决定整屏亮度）

图集必须 `BitmapFactory.Options().apply { inPremultiplied = false }`（`StageRenderer.kt:1588-1595`）。ARGB_8888 解码默认给的是「内存中预乘 alpha」的位图，而着色器按直通 alpha 写（`color.rgb * uColor` + `SRC_ALPHA` 混合），alpha 就被乘了两遍 → **整屏偏暗、白色罩层变成一圈灰环**。改前/后：卡片 MAE **38.85 → 5.11**、菜单 **4.56 → 4.02**（`工作记录.md` 第 187 条第 ① 点）。

### 3.5.6 `bm` 混合：实测映射

| `bm` | 混合方程 | 说明 |
|---|---|---|
| **17** | `GL_SRC_ALPHA, GL_ONE`（加法） | 光标/星屑/胶囊的发光层 |
| **19** | `GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA`（普通 alpha） | 网格：贴图本身「浅灰 + 半透明」，用普通 alpha 才是原版那种很淡的格线（早先按「裸正片叠底」实现会把目标 alpha 一起乘掉 → Surface 变透明 → 整屏黑） |
| 其它（数据里只有 0） | 同 19（`setBlend()` 的 `else` 分支） | 绝大多数层 |

实现在 `setBlend()`（`StageRenderer.kt:1806-1821`）。**数据实测**：`pm_title.json` 里 `bm` 的取值只有 `0`(×6) / `17`(×28) / `19`(×6)；`pm_dialog.json` 只有 `0`(×21)；`pm_saveload.json` 与 `pm_extra_panel.json` 根本不写 `bm`。`setBlend()` 必须**无条件**调用（`:1812`）：舞台/文字/转场也会改混合，靠缓存跳过会让标题屏继承到错误的方程。

### 3.5.7 离散参数 `param` / `select` / `disable`：默认值必须给

`drawTitleMotion()` 每帧都传 `params = mapOf("param" to titleParam, "select" to 0, "disable" to 0)`（`StageRenderer.kt:1734-1739`）。少给一个，包装层就会被时间轴推到 `t >= 1` 的 `opa:0` 帧 —— 菜单左下角的 アイラ 图章就是这样丢的（`工作记录.md` 第 187 条第 ② 点）。

| 参数 | 语义 | 默认值 | 不给的后果 |
|---|---|---|---|
| `param` | 菜单项游标（`TITLE_MENU_BASE/normal` 的 `parameter`，0..5） | `titleParam`（`--ei mparam N`，缺省 0） | 光标停在数据缺省位置 |
| `select` | 按钮四态（`bt_*/select` 的 `parameter`，0..4 → off/on/over/out/press） | **0**（off） | 按钮被推到别的态（on/over） |
| `disable` | 控件禁用（`bt_*/bt` 的 `parameter`，0..1；=1 时切到 `opa:0` 那一帧） | **0**（不禁用） | 包装层落到 `opa:0` 帧，件消失 |

拖动机制：`sample()` 里命中的参数值**直接替换时间轴位置** `tt`（`MotionDoc.kt:294-300`），上限取 `parameter` 的 `division`（`:161-168`）。`select` 还能**按对象**覆盖（`selectFor` `:291-293`；渲染器给 `bt_ISLA` 传 2，`StageRenderer.kt:1780`）—— 悬停/按下是每个 `bt_*` 各自的状态，一个全局 `select` 会把所有按钮一起点亮。

### 3.5.8 调试开关（都在 `MainActivity.kt`，逐个确认存在）

| extra | 作用 | 代码 |
|---|---|---|
| `--ei fastboot 1` | 跳过两个启动弹窗与 `PM_bootMV`，直达卡片 | `MainActivity.kt:345-346` |
| `--ei noop 1` | 禁掉自动 OP（截图用） | `:307` |
| `--ei tfreeze N` | 把 motion 时钟钉在第 N 帧（逐帧对位） | `:312` → `StageRenderer.kt:1557`，用点 `:1732` |
| `--ei mparam N` | 指定光标位置（0..5） | `:310` → `StageRenderer.kt:1551` |
| `--ei subf N` | 把 CONTINUE 子层展开动画钉在第 N 帧（配 `tfreeze` 用） | `:314` → `StageRenderer.kt:1057` |
| `--ei particles 1` | 打开 `type=4` 粒子（默认关） | `:311` → `StageRenderer.kt:1666` |
| `--ei opa0 1` | 实验开关：把 `opa:0` 当「未设置」（默认关；已实测**更差**） | `:315` → `StageRenderer.kt:1562` → `MotionDoc.kt:227-228` |
| `--es mskip X` / `--es monly X` | 按 label 前缀跳过某一层 / 只画某一层（隔离用） | `:308-309` → `StageRenderer.kt:1554-1564`，用点 `:1633-1634` |
| `--es mscreen pm_saveload --es mstate save` | 直接显示任意 motion 面板（对位/截图） | `:292-305` |

**验收基线**见 §一 的表（`work/verify_start.py`）。`docs/开始流程现状.md` §一点五 记的是本轮重算的一组读数，与 §一 是同指标的不同批次（菜单 CONFIG 见过 0.775 / 0.778 / 0.779 / 0.781 / 0.784，NEW GAME 见过 1.895 / 1.909 / 1.910 / 1.912；卡片一直 **2.350**）。

## 二、目录地图

| 路径 | 是什么 | 备注 |
|---|---|---|
| `Android/src` | **Android Studio 打开的就是这里**（`app` 模块） | `assets` 在工程外，由 `app/build.gradle` 指过去 |
| `Android/assets` | 烘焙产物 + 素材（8.6 GB 级） | `script/*.json` 每场景一个；`emo.json` / `unlocks.json` / `filelist.json` / `schedule.json` / `resume.json` |
| `Android/logic` | 编辑器同源的 JS（`stage.js` / `flow.js`） | **烘焙和探针都用它**，不要在 Node 里手搓解析 |
| `Android/tools` | 烘焙 / 校验 / 转换 / 回归脚本 | 见 §四 |
| `Android/app/src/main/java/com/plamemo/player` | `MainActivity`（流程+音频+存档）、`StageRenderer`（GL）、`GalleryActivity`、`Flow`、`AudioPlayer`、`Atrac9` | |
| `GUI/资源` | 反编译出来的剧本 / 配置 / 图（只读，别改） | 剧本源：`scenario/*.scn.m.json` |
| `docs` | 逆向与移植文档 | `现状总览.md` 是总入口 |

## 三、构建与运行

```powershell
$env:JAVA_HOME='D:\Android Studio\jbr'      # Java 25
cd Android\src
.\gradlew.bat :app:assembleDebug --console=plain --offline
# 产物：Android/src/app/build/outputs/apk/debug/app-debug.apk（约 1.16 GB，3 ABI）
```

装到模拟器（`emulator-5554`，x86_64，Android 17，1080×2400）：

```powershell
$adb='<用户目录>\AppData\Local\Android\Sdk\platform-tools\adb.exe'
& $adb install -r Android\src\app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n com.plamemo.player/.MainActivity
```

**调试跳转**（都走 `am start` 的 extras；带这些 extras 会自动跳过标题界面）：

| extra | 作用 |
|---|---|
| `--es scn pm01_07.txt --es lbl start --ei li 15` | 跳到某场景某行（`lbl` 不要带 `*`） |
| `--es scene "pm01_07.txt\|*start" --ei li 15` | 同上，一次给完整键（注意 shell 的 `\|`） |
| `--ei fadems 3000` | 把转场拉长，方便截中途帧 |
| `--ei trms 3000` | 同上，只作用于整帧转场 |
| `--ei skip 1` | 开「跳过」（只跳已读） |
| `--ei skipall 1` | 开「跳过」且**不看已读**（长跑回归用） |
| `--ei backlog 1` | 推 8 句后自动打开回想（截图用） |
| `--ei saveslot 1` / `--ei loadslot 1` | 存/读槽位 1 |
| `--es emoname PM_EM002` | 把某个情绪符号钉在台上（对落位） |
| `--ei notitle 1` | 强制跳过标题 |

## 四、数据管线（改数据后**必须**跑 verify）

```powershell
node Android\tools\bake_script.js     # 剧本 → assets/script/*.json（716 场景 / 23,082 行）
node Android\tools\bake_emo.js        # 情绪符号关键帧 → emo.json
node Android\tools\make_unlocks.js    # PC systemdata → 已读/解锁/日程（unlocks.json）
node Android\tools\make_filelist.js   # 图鉴名单（filelist.json）
node Android\tools\make_schedule.js   # 日程 69 条（schedule.json）
node Android\tools\make_resume.js     # PC 存档槽位 → 起点（resume.json）
node Android\tools\verify_bake.js     # 闸门：缺图/缺音频/缺字/口型覆盖率；**exit code 非 0 就是有问题**
```

回归脚本：

```powershell
powershell -ExecutionPolicy Bypass -File Android\tools\smoke_adb.ps1 -Scene 'pm01_01.txt|*start' -Taps 30
powershell -ExecutionPolicy Bypass -File Android\tools\soak_adb.ps1 -Taps 40
```

产物落在 `work/_smoke/*.png|*.log`（单场景）与 `work/_soak/*.log`（多场景）。

## 五、已知偏差（都是**有意的**取舍，不是 bug）

| 现象 | 原因 | 影响面 |
|---|---|---|
| 转场时旧画面淡出、**新文字已经出来** | 引擎是「抓整屏」连消息窗一起淡；我们只淡舞台 | 1,724 行有转场 |
| 消息窗动画只做「隐藏→显示」，隐藏是瞬切 | 引擎 `MSGWIN/hide` 数据长得不一样 | 切场景时 |
| 情绪符号落位用 `0.75 + Y 翻转` 近似 | 没拿到 PC 逐像素基准 —— **需要你在 PC 上截一张同场景图 A/B**；`?` 会掉进消息窗 | 1,141 处 |
| `zoomx` 当静态处理 | 数据里它是 SinAction **颤动**（1,013 处），公式没取证 | 紧张场面少一点抖动 |
| 服装不换装（只在图鉴列 15 套 + 解锁状态） | 服装资源在 E-mote motion 里，这一版不做网格渲染 | `sel_okig_*` 场景 |
| 影片一览按 `assets/movie` 真实文件列 | `filelist` 的 `pm_mv00x` 与文件名对不上 | 图鉴影片页 |
| 口型覆盖率 89.3% | 7,675/8,591 行有 `vols/vn`，其余数据里就没有 | 部分台词不动嘴 |

## 六、静默失败清单（排查先看这几条）

1. **`assembleDebug` 失败只看尾巴会漏** —— 用 `Select-String '^e:|BUILD SUCCESSFUL'`；
2. **`pm clear` 后立刻 `am start` 会静默不启动**（进程都没有、日志空）—— 隔 2–3 秒；
3. **`glReadPixels` 放在会被提前 `return` 的函数里**（如 `drawEmos`）→ 回调永不触发、日志干净；
4. **`WHEN_DIRTY` 下不 `requestRender()`** → 同上；
5. **`JSONArray.getString()` 遇到对象会强转成字符串**（不报错）→ 名字全不匹配；
6. **抓图抓在「刚切场景」那一帧** → 缩略图全黑；
7. **`adb shell input tap` 用设备像素**（2400×1080），别拿缩略图（1960×882）当尺子；
8. **一条 pwsh 里塞长等待**（>120 s）会被中断，设备停在半路 → 拆开或放后台 job；
9. **不要用 PowerShell 改源码**：`Get-Content -Raw` 在 PS 5.1 下按 ANSI 读，写回 UTF-8 会把中文注释变乱码、并吞掉部分换行（`//` 注释吃掉下一行代码）。改文件只用 edit/write 工具（本项目没有 git，坏了只能重写）。

## 六之二、30 轮后的完成度（2026-10-18 收尾）

| 面 | 状态 | 证据 |
|---|---|---|
| 渲染 | 背景多层 / 立绘差分+flipx+淡入出+小幅移动 / CG / 情绪符号（含旋转）/ 纹理 LRU / 整帧转场 + 灰度遮罩 + blacktrans | `trans3.png`、`mask1.png`、`bt_a/bt_b.png` |
| 文字 | 双字库、字距、`\n`、2 行裁切、名字 9 档、**速度按配置 20 ms/字** | logcat `speed: msPerChar=20 autoWait=1200` |
| 流程 | 716 场景 / 23,082 行、分支、标志、已读跳过、影片事件 | `choice1/2.png`、`movie_event.png` |
| 音频 | 语音 / BGM（流式循环）/ SE 四路；口型 89.3% | `playVoice` 日志 |
| 存档 | 逐行自动 + 3 手动槽位（带缩略图）+ PC 导入（位置/已读/解锁/日程） | `slots2.png`、`resume.png` |
| 界面 | 标题（CG 背景）/ 图鉴五页 / 回想（语音重播）/ 存档菜单 | `title_bg4.png`、`costume.png`、`backlog8.png` |
| 回归 | `soak_adb.ps1` 10 场景 × N 击 → issues=0 | `work/_soak/` |

## 七、下一步建议（按价值）

1. ~~文字速度 / 自动模式~~ ✅ 已完成（`chStep`/`autoWait` 按引擎公式从 `config` 取，实测 20 ms/字 / 1200 ms）；
2. **图鉴小完善**：BGM 正在播放高亮、换装 15 套列表（数据已解出，只有名字没有立绘）；
3. **`zoomx` 颤动**：需要先从 exe 或编辑器取证 SinAction 的振幅公式；
4. **E-mote 网格渲染**：`motion_body.bin` 24 MB 已在 `game/Plastic Memories/windata/`，是最大的一块未完项（也是授权风险最高的一块）。  
   2026-10-29 已定案：运行期 eluna，FreeMote 只做离线；先跑 E0，见 [E-mote路线定案与E0.md](E-mote路线定案与E0.md)。

## 代码备份（git）

2026-10-19 起本地建库（`git init`），**只提交代码/工具/文档/截图**，素材不进仓库：

```
.gitignore 忽略：Android/assets/  game/  GUI/  out/  test/  口型*/  字体(font)/
                build/  .cxx/  .gradle/  *.apk  work/  _smoke/  _soak/
                Android/psv/  Android/64bit/  *.bin *.dll *.lib *.psb *.psb.m *.chm *.mp4 *.exe
```

首个提交：`a587df2`（3.2 MiB）—— 标题界面复刻、启动流程、文档与工具。

**远端已打通（2026-10-20）**：改用 **SSH**，不再是 HTTPS。

| 项 | 值 |
|---|---|
| remote | `git@github.com:<GitHub 用户>/pm.git`（仓库已存在，私有） |
| 认证 | `~/.ssh/id_rsa`（RSA 3072，指纹 `SHA256:MHMyNSHGF4BR/A937J6/BWqwzH7D4/rKIRxAjRXvx9c`，已加到 GitHub 账号 `<GitHub 用户>`） |
| 分支 | 本地 `main` ↔ `origin/main`（原 `master` 已改名）；远端原有一条 GitHub 自动生成的 1 行 README（`2cb29f2`），首推时被 `--force-with-lease` 覆盖 |
| 首推 | `28f0243`（3.3 MiB / 136 objects），已用 `git clone --depth 1` 回读验证 300 文件、HEAD 一致 |
| 日常 | `git push` 即可，无需再输凭据（`ssh -T git@github.com` 应回 `Hi <GitHub 用户>!`） |

> 早前那条「必须 PAT / 手动登录 / 装 gh」的记录已作废：`gh` 仍没装、`GCM 2.9.1` 也没用上，走的是 SSH。
> 之前 HTTPS 报的 `could not read Username` 是凭据层失败，与网络无关（对照测试 `ls-remote` 公开仓库正常）。
