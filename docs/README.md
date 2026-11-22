# docs/ 文档目录 · 唯一入口

> 最后整理：**2026-11-22**，对应 **EX541**（history 场景快照 / 读档重建回想 / 跳回；EX540 AUTO-SKIP 角标；EX539 快进每帧一行）；未完成清单 = [下一阶段施工计划.md](下一阶段施工计划.md) §九十九，**执行计划 = §一百（E0/E1/E4/E5 已收口）**；当前装机是 **lite 构建**（`app-debug.apk` **432,483,345 B**，banner `build EX541 history-snapshot`），最近的全量包 = `pm-player-full-EX537.apk`（**1,612,706,319 B** / `4044A21A2F68EB5B5B5FC9524BE9255C`）。
> 项目：Android 移植版「Plastic Memories アイラの部屋」。
> 角色：官方 E-mote 3.9（WebGL/wasm）+ 透明 WebView；背景/UI 由原生 GLES + overlay Canvas 画。
> 本页只保留“当前状态 + 去哪看”。过程在 [../工作记录.md](../工作记录.md)（逐轮），早期排查在 [skinship迭代日志.md](skinship迭代日志.md)。

## 0. 先看这几份

| 文档 | 作用 | 状态 |
|---|---|---|
| [进度总览.md](进度总览.md) | 一页表：已做 / 未做 / 已知差异，带证据（条目 **1…366**；365 = EX540（AUTO/SKIP 角标），**366 = EX541（history 快照 + 回想重建 + 跳回）**） | **现行** |
| [ADV语义对齐.md](ADV语义对齐.md) | **ADV 主线 × PC 语义对齐表**：一页结论（P0/P1/P2）+ 已对齐 19 条 + 待证 12 条；原始四份报告在 [adv/](adv/)（01 文本 / 02 推进 / 03 画面 / **04 装饰环**） | **现行** |
| [未解决问题与工具位置.md](未解决问题与工具位置.md) | 剩余问题 + 工具/脚本绝对路径 | **现行** |
| [下一阶段施工计划.md](下一阶段施工计划.md) | 执行规格：做什么 / 怎么验收 / 待拍板；**§一百 = 2026-11-22 未完成目标计划 v3（E0–E9 十批 + 起点核对 + 八条待拍板，11.5–14.5 人日）**，§九十九 是清单索引；§六十一 = 11-20 的排期 v2（D0–D10，未开工项已并入 §一百）；§二十 是 11-18 那一版 | **现行** |
| [验收清单_EX269_2026-11-12.md](验收清单_EX269_2026-11-12.md) | EX269 那一轮的人眼验收项（6 P0 + 6 回归） | **归档**（EX270/271/272 的 6a/6b/6c 已并入正文；当前验收看 §2b 与 进度总览 末尾） |
| [skinship-PC对照清单.md](skinship-PC对照清单.md) | skinship 整界面逐项 PC→Android 对照（P0/P1/P2） | **现行** |
| [层序与引擎迁移.md](层序与引擎迁移.md) | 为什么 UI 要画在 overlay（GL 永远在 WebView 之下） | 现行（原理） |
| [键位清单.md](键位清单.md) | PC 原作 108 条键位（file:line）+ 我们端缺口 | 现行（参考） |
| [弹窗文案表.md](弹窗文案表.md) | `YESNO_*`/`DIALOG_*` 全 65 条：文案、脚本调用点、我们是否已用（2026-11-14 自动生成） | **现行** |
| [文案待翻译_2026-11-16.md](文案待翻译_2026-11-16.md) | 只剩日文的那 5 条盘点（EX387）→ 已按用户译文落地（EX395） | **已定案** |
| [存档与CONTINUE差距.md](存档与CONTINUE差距.md) | 存档 + CONTINUE 现状与差距清单（P0 存档面板/槽位文字、P1 确认框、P2 快速读写、P3 字段） | **现行** |
| [存档面板_现状与计划.md](存档面板_现状与计划.md) | **本批主文档**：LOAD 面板已完成清单（带证据）+ 下一步 P0/P1/P2 计划 + 验证方式 + 关键结论存档（EX359 后） | **现行** |
| [存档字段表.md](存档字段表.md) | **存档的唯一字段手册**：systemdata/gamedata0 每个字段的偏移/类型/**语义/谁读/谁写** + 默认值 + 缺口 + 字节 round-trip 证据（EX362） | **现行** |
| [巡检_整体_2026-11-15.md](巡检_整体_2026-11-15.md) | 整体巡检（子代理，EX363/364）：60 条场景矩阵、P0/P1/P2、崩溃与异常日志摘录、未验证清单 | **现行**（P1 已修） |
| [复核_主页面_2026-11-15.md](复核_主页面_2026-11-15.md) | 主页面复核（子代理，源码/数据层）：启动→标题→菜单逐项对 PC，P1=6/P2=9 + 8 项待设备取证 | **现行**（P1 已修，P2 待排） |
| [../工作记录.md](../工作记录.md) | 逐轮施工日志，最新 **767** = EX541（history 快照）；上一条 766 = EX540（AUTO/SKIP 角标） | **现行** |

## 1. 当前包

| 项 | 值 |
|---|---|
| 全量包 | `pm-player-full-EX537.apk`，**1,612,706,319 B**，MD5 `4044A21A2F68EB5B5B5FC9524BE9255C`（= E0 基线收口：EX536 源码 + banner 一行；9/9 + 7/7）。上一版 `pm-player-full-EX477.apk`（1,609,915,863 B / `FE723AE6230730AD067360159B76BCF7`）；**EX478–EX536 没有出过全量包** |
| 运行日志 | `/data/data/com.plamemo.player/cache/app.log`（8 MB 滚动，`app.log.1` 备份；**最近 200 条**另存 `cache/recent.log`，崩溃时的栈也写进 app.log）；取：`adb shell run-as com.plamemo.player cat cache/app.log > log.txt`。**EX462 起 release 包不可调试** ⇒ 对 release 包这条会报 `run-as: package not debuggable`，改用 `adb logcat -d -s Plamemo`（或装 debug 包） |
| 日常调试 | `Android/src/app/build/outputs/apk/debug/app-debug.apk`（与全量同源；切换 lite/full 时；`-Plite=1`；**切模式前要删 `app/build/intermediates/assets*`**，否则不重新合并；本机 sandbox 下 ninja 会卡死，加 `-x "buildCMakeDebug[armeabi-v7a]" -x "buildCMakeDebug[arm64-v8a]" -x "buildCMakeDebug[x86_64]"`） |
| 设备 | 当前接线：`设备A` BAH3-W59，2000×1200，Android 10（验收脚本默认跑它）；手机 vivo V2548A 是 1260×2800 / 120Hz 的高刷样机（§49） |
| 历史包 | **2026-11-17 起执行「只留最近 3 个 + 里程碑」**：现留 `pm-player-full-EX477/EX476/EX475/EX473` + 里程碑 `EX396`（全量体积口径拐点）、`pm-player-lite-EX395` **共 6 个 ≈7.9 GiB**；EX425 起每出一包按同一规则轮换（EX493 出包时删 EX473）。保留理由见 [下一阶段施工计划.md](下一阶段施工计划.md) §19.4；旧包可从 git tag 重建（`git tag --list` 现有 **243** 个，**EX318–EX440 缺 123 个** → 待补，见 §六十一 D0），但工具链变更后不保证字节一致。`.gitignore` 里 `**/*.apk` 不入库。装全量包前先看 `/data` 余量。 |

## 2. アイラの部屋：当前行为速查（skinship 侧最后一次改动 = EX279，之后未动）

| 项 | 现状 | 证据 |
|---|---|---|
| 取景 | **s=0.72 / dy=205**（PC 原特写：头贴顶、到裙摆）；`--ei frame 1` 全身 0.38/-52，`--ei frame 2` 半身像 0.45/205 | 日志 `model transform s=1.440 coord=0,410` |
| 拖动范围 | 横 **±40%** 屏宽、上 **-80%**、下 **+5%** 屏高；夹的是**合成位移**（`CAM_Y + charDy`），所以缩放/捏合平移不改变边界 | `index.html` `dragChar` / `_limitVerticalSum`；实测下拖到底 cy=470、上拖到底 cy=-550 |
| 拖动跟手 | 纯增量（`skinDragLastX/Y` + 页面 `charDx/charDy`），换手/多指重建基准；拖动中不累积“缓动期”的位移 | 工作记录 472–486 |
| 点按特效 | **非 UI 按下**即播星屑 + touch_effect 圈。入口唯一（`startSkinshipTouchFx`）；**星屑在页面画**（`__dyn.starFx`，前 10 帧加法才能点亮角色，默认透明度 = 数据 0.188），**3 层光环在 overlay 画**（`zx/zy`/`opa` 全按数据，已用 PC 录屏逐帧核对）。开关：`--ei uifx 0` 退回 overlay 星屑、`--ei fxopa N` 星屑亮度、`--ei fxring N` 环亮度、`--ei fxfrz N` 钉帧做 A/B | `startSkinshipTouchFx`、`index.html` 的 `starFx`、`paintSkinshipPanel` 的 `fxFlash` |
| 甩动 | 拖动结束**不再**播 swipe 爆炸（用户 2026-11-10 要求取消） | 工作记录 486 |
| 退出键 | 左下长按 1.8 s：数据素材细线环 **0°→359.9° 匀速**（不能画满 360，Skia 会退化导致整环消失），X 在环心（`SKIN_CLOSE_FIX_X=-0.5` / `FIX_Y=-0.5`） | 工作记录 476/478/480/482 |
| 换装面板 | R 开 / L 关；动画/650 ms 缓动/换装帘期间**禁止拖人**（`skinshipCostumeBusy()` 含 `skinPanT0`、`skinChanging`、`skinEnterT0`）；**进/出面板时位置与缩放走同一条 650 ms easeOutSin**（PC `kickEmtMove`：左移 130 且 zoom→1.0），见 492 / EX223；**按 R 时先播 `skinship_mode/hide`**（PC `MotionPanelLayer.hide()`，`override.nut:10664-10709`）：好感度 coord **-392→-568** 滑出左边界，16 帧≈270 ms，之后才播换装面板 show；**收起时接着播 `skinship_mode/show`**（PC `override.nut:10709`）：coord **-568→-392** 滑入、R 在 t=13..18 淡入，21 帧≈350 ms，衔接无空白帧；`--ei panelfx 0` 关掉收起后的滑入（退回直接画） | 工作记录 526 / EX270；日志 `affmove koukandobase @-88→88`；`_shots/ex269/slide_evidence.png` |
| 进房复位 | `resetSkinshipTransientState()` + `openSkinship()` 清全部一次性状态（退出环/换装/缓动/入场/气泡/命中变换/手势）；WebView 回调带 `skinSessionGen` | 工作记录 474/476/484 |
| 背景 | PC 规则 `7..19 点` 用 noon 版，其余夜景；进房复位 `bgOfsY/bgZoom` | 日志 `bg noon=true/false` |
| 进房过渡 | 标题**淡出 28 帧** → 黑等页面 `__native.ready()`（≤6s）→ **黑 5 帧 + 淡入 14 帧**（PC 录屏 30fps 换算成 60fps）；黑幕**只画一层**（GL 只在 hold 期兜底） | 工作记录 505–509 / EX245 |
| 台词气泡 | 壳用 `pm_skinship/fukidashi`；**横纵都跟人物坐标**（`__native.charOffset()` → 90ms 轮询，夹在舞台内）；文字**首行钉死**、折行往下长；台词档位跟**当前好感度**（点三张脸即刻生效）；**消失时文字与壳同步缩小 + 淡出**（`--ei fukifrz N` 钉 hide 帧） | 工作记录 515–519 / EX250 |
| 说话期间 | **禁止拖动/捏合**（WebView 层吞 MOVE/多指），点一下=结束反应；**换装模式点人物不说话** | 工作记录 516 |
| 取消反应 | 停掉这句台词登记过的全部 `@o`/`@d` 时间线（日志 `fuki tag stop … playing=0`）+ reset 表情 + 换待机姿势；**不再有 2.5s 后的第二次 reset**（页面占位 `reactToTouch` 已停用） | 工作记录 520 / EX251 |
| 拖动拖尾 | `swipe_effect`：**全部读数据**（发射 `60/f`、环主层/外圈与闪 L0/L1 的 zx/opa 关键帧、寿命/z/速度）。**SurfaceView**（`SkinshipDragFxView`，ZOrderOnTop + 透明 + Choreographer）画在 WebView 之上；六色图标按 `source[tex#001].icon` 表重裁；`--ei dragfx 0` 关 | 工作记录 521/524–528 / EX252/EX262 |
| 换装名气泡 | **随面板一起出来（EX272）**：面板 show 之前（滑出那 16 帧）不画；面板滑入期间按 `selectwindow` 的实时位移（coord 668→292，0..20 帧）平移，落位=格子上方；2.6 s 计时锚在“面板开始滑入”；点其它格立刻在该格出气泡 | `_shots/ex269/bubble_seq.png` |
| 好感度默认 | 进房当前值/左侧刻度**默认 0（最低）**；**解锁上限按存档 `isla`（系统位优先，PC `getSysFlags`）**：>=21→2、>=8→1；`--ei like N` 可强制 | EX261 / EX277；日志 `skinship: isla=21 → 好感度上限 2` |
| 对话口型 | 读 `config/skinship_mouth.psb.m.json[voice]` 的逐帧 `face_talk`，按 PC 每 5 帧/差值>1 下发 | EX260；CDP 实测 4.57→4.62→1.87→2.24 |
| 台词内联动作 | **已做（EX250）**：按 PC `ExConsole.parseTag` 解析 `@mNN`/`@dNN`/`@oNN`（mien/diff/old）与 `@sNN`/`@r`（打字速度），逐字显示到该位置时回调页面 `__dyn.tag()` 播 `isla_timeline`；标签不再显示 | logcat `fuki tag mien=56 at char 4`；截图 `_shots/ex250/fuki_tag_mien56.png` |

## 2b. EXTRA / CG / HELP 速查（EX269–EX299 这一轮的结论）

| 项 | 现状 | 证据 |
|---|---|---|
| 左侧选项卡对齐 | `bt_music` 六帧带帧级 `ox`（红 2 / over 灰 1），引擎把 `ox` 当**锚点偏移**从锚点里减掉 ⇒ 红字落 57、灰 59。修法：对 MUSIC 两版字模（icon 0007/0008）**清掉 `hasOxy`**，四个绘制出口都要过（`drawExtraBasePanel` / `drawScreen` ②分支 / `drawMotionParts` / `drawMotionPartsCanvas`）。灰色四行**一律不动**（数据本来对齐 PC） | EX289/290；`work/_tab_report.md`；`--ei lblox 0` 可回退 |
| ♪NOW PLAYING | `bt_panel/playing → playing_lay(-306) → nowplaying`，而 `nowplaying` 是 **type=3、src/icon 全空、层名=同对象状态名**的实例 —— 以前直接跳过（只剩 ‖ 图标）。现在按层名实例化；全库同类 14 处（config 按钮 on/out、`bt_memory/onunread` 的 NEW） | EX291；`--ei musicforce 1` 免放音截图；`--ei nploop 40` 去静止半拍 |
| 动画插值规则 | 引擎源码 `third_party/eluna/crates/eluna/src/emote.rs:3749-3808`：**只有当前帧 `type==3` 且下一帧非 0 才插值**；`type==2` 是关键帧（保持）。以前一律线性插值 ⇒ 字母变三角波 | EX293 |
| CG 鉴赏手势 | 1:1 点按=退出；缩小/放大 点按=复位；横甩：图未超屏幕时切变体（**门槛 60 舞台 px**，`cgFlickPx`），超出时平移（**`CG_PAN_SLOP=18` 设备 px** 内仍算点击）。无屏幕控件（EX294 加过又按用户要求撤掉） | EX295/296 |
| HELP 进入 | 与 EXTRA 同一条曲线：`startFade` **32 帧淡到黑** → 黑里切面板 → **面板画出第一帧即撤黑**（让 `help_title/show` 的 16 帧 opa 0→255 露出来） | EX297/298；`--ei helppanel 1` 直通 |
| HELP 退出 | 点任意位置 = 返回键同一条路（播 `help_title/hide` 13f → 回标题菜单）；`onTitlePanelClosed` 不再要求 `titleMode` | EX298/299 |
| 菜单/EXTRA 字体位置 | 四行文字层：未选中在舞台 x=56、选中红字 x=58（+斜体字模差异）；`--ei lbldbg 1` 逐帧打 `cx/ox/lx/opa` | EX280–EX290 的排查过程在 `工作记录` 533–542 |
| EXTRA 进入默认选中 | 进菜单（`extraEnterMenu(keepSel=false)`）= **ALBUM 红字选中、不打开容器**（`extraSel=0` + `changeCursor` 的 `select=2,0,0,0`），说明条显示 ALBUM 那句；收起容器（`keepSel=true`）仍保持原选中、不清实例时钟 | EX308；日志 `changeCursor focus=0` / `extra guide: comment=0`，截图 `_shots/ex308/enter_default.png` |
| 两条蓝条共用 | EXTRA 的 `comment`(0..3) 与 CONFIG 的 `guide`(0/1)+`type`(0..27) 走同一个私有状态机 `GuideBar(tag, clearFirst)`：统一「索引→参数值 / 序号变化先清零再下一帧喂 / 转场期隐藏」；绘制仍各自数据驱动（BG 面板 prm vs `layerVars[guide::*]`），因为两套对象树和参数名完全不同 | EX308；`tickExtraGuide()` / `tickCfgGuide(visible)` |
| CONFIG 打开耗时（结论） | 墙钟 **30~32f / 521~528ms**、帧均 16.4~17.6ms（EXTRA 32f/518ms）；逐帧 `drawMotionParts` **0~1ms**、无掉帧/无上传尖峰 ⇒ 慢在**动画本身 520ms**，不在渲染（本轮只诊断未改） | EX311；`--ei slowdbg 1` |
| CONFIG 滑条交互 | **点哪调哪 + 按住拖动**：按下落在滑条框内 → `frac=(x-L)/(R-L)` 量化到 6/7/11 档并立即写值，MOVE 实时跟手、UP 结束；几何复用 `cfgRowAtPoint`。识别范围左右**不对称内缩**：`CFG_SLIDER_INSET_L=10` / `CFG_SLIDER_INSET_R=24`（舞台 px，右端约 12% 宽）⇒ 距右边缘 ~61 设备 px 即满档（实测 11/11），左端内侧 1/11、中间 6/11 | EX310/EX314；日志 `config drag <var> x=… → 0.5 (6/11)` |
| CONFIG 关闭帧数 | **按数据 1:1 播 26 帧**（`titlePanelBack(0f)` = 用 `stateLastTime`），实测 435ms ≈26.1 帧。EX316 的 26→31 等比放慢已撤：那让**每帧位移只有数据的 84%**，看起来比 EXTRA 慢半拍 | EX318；`--ei cfganim 1` 打 `t=` |
| CONFIG 收起 / 展开的曲线 | **与 EXTRA 完全同一条曲线 + 同一时长**：`panelEase(pr)` 是 `pm_extra_album/album/show` 的 `list_lay` 用的那张 `easing[0]`（10 节点 + 二阶导原样嵌入；u=0.1→0.444、0.2→0.625、0.5→0.875，强 ease-out），位移 `CFG_PANEL_SLIDE=744` 舞台 px、**不淡出**；**展开 / 收起 / 换页签后滑入全是 15 帧**（EX320 把 31/7 统一成 15）。注意 `config` 包自己的 `easing[0]` 是**另一条**（u=0.2 只走 0.51），EX319 取错表所以"看着像但总差点" | EX319/EX320；`--ei cfganim 1` → 收起 246ms |
| 首帧蓝框（选中框闪一下再缩） | 真因：**没被选中的行也在喂 `out`**，而 `out` 第 0 帧是全亮（`レイヤ1` 153→-389、`cursorbase` 15 帧淡出）。改 `cfgLayerVars`：加「上次是否焦点 + out 播到何时」（`CFG_CURSOR_OUT_FRAMES=16`），**只在真失去焦点时播一次 out**，没选过的行喂 `0(off)`。EX311 的 2 帧门闩、EX316 的静态终态都已删（只是把 flash 推后一帧） | EX318；`work/_cfgfix/e1_*.png` / `f1_row0.png` / `f2_row2_early.png` |
| 滑条皮肤 + 填充（原版做法） | 皮肤**全部来自数据**：`0071`(203×35)/`0072`(142×35) = 蓝胶囊边框 + **整排灰色刻度**（未使用）+ **底部一排蓝色虚线**；`0073`(159×15)/`0074`(97×15) = **蓝色**刻度条。填充 = **原版 mask**：蓝条画在 `slider/slider/mask`(type=7) 的 children 里，窗宽 `zx×32`（5×32=160 ≈ 159；VOICE 3.1×32=99.2 ≈ 97）、窗心 `coord.x` 从 **−155 → 0** 随参数 `value` 线性滑（脚本只 `setVariable("value", pos)`，override.nut:974）；采样器对连续参数自动 `t = value`（`ParamSpec.frameOf`），所以 `p.clip` 由数据给。**渲染侧不再自算 clip**（EX313–EX317 那套 `barRect × value` 已删） | EX319；`--ei cfgdbg 1` → `cfgBar … clip=662,114.8,160,22.4`（value 0.4）；`_cfgfix/q_drag.png` |
| 滑条"选中态"（**点一次常亮** + 内圈） | 点/拖某根滑条 → 喂 `select=1(on)` 并**保持**（`cfgLitRow`）：胶囊与刻度按 MODULATE2X **提亮 1.2×**，内圈用数据里的 `gauge_sound_ring`(0075)（摘到末尾画在最上、只一遍）。熄灯（点/拖别的行、蓝框消失、收起/关闭、换页签）播 `out` 的 **12 帧**：内圈 `opa` 渐隐 + **color 逐通道插值**（1.2× → 1.0×）所以是"慢慢变暗"而不是跳变 | EX328/EX330；`_cfgfix/x330_out_grid.png`（243.3→233.3→217.7） |
| 胶囊外沿"灰点" | 真因是**贴图 1px 抗锯齿毛边 + 2.08 倍线性放大的采样网格**：外沿有一列 alpha≈0.3 的像素，放大后时有时无，压在蓝色选中条上就显成一串深色小点（白底看不出来）。修法：解码 `config/tex#000` 后把 0071/0072 矩形内 **alpha<64 清零**（`cleanCapsuleFringe`，需可变位图） | EX325；`_cfgfix/dots_probe.txt`（逐像素采样） |
| 引擎 `color` 语义 | **MODULATE2X**：有效倍数 = **2 × c/255**（中性 `0x808080FF` ⇒ 1.0）。依据 `third_party/eluna/crates/eluna/src/emote.rs:3495-3504`（`bm` 高 4 位 0x10 = MODULATE2X、四角顶点色默认 0x808080FF）。⇒ `0x99`=1.2×亮、`0x66`=0.8×略暗、`0xFF`=2×打亮到白。以前按 0..1 直接乘 ⇒ 带 color 的部件整体偏暗（滑条发紫、缩略图过黑） | EX324；`--ei` 无开关，直接生效 |
| 滑条随面板平移 | 面板收缩时部件 `cx` 会挪，但滑条的**裁剪窗**（type=7 mask 给的 `p.clip`，舞台坐标）不会自己动 ⇒ "条留在原地被面板带走"。现在同位移平移到 `q.clip[0]`（每个部件 copy 一份再改，因为同一 mask 下是共享引用） | EX321；50ms 抓帧 `_cfgfix/y3_collapse_50.png`（四条滑条整体跟着面板） |
| TEXT 页示例文字（逐字） | 原版 `onMain → updateTextCount()`（override.nut:2878）+ `calcTextCount()`（system.nut:928）：`chStep=(1-textSpeed)*50` ms/字、`autoWait=(1-autoSpeed)*2000` ms，**0 逐字 → 1 整句停留 → 2 空白 → 循环**；只在 TEXT 页且焦点在行上出字。文字 = `motioninfo` 的 type=text 元素 **"今日から俺たちパートナーだね。よろしく、アイラ"**（23 字，fontSize 24），画在 `txt_speed_win`（650×79 蓝窗）里、标签下面 | EX321；`_cfgfix/r1_typing.png`（120ms 打到第 22 字） |
| 打开曲线 | **线性等速**：实测 EXTRA `pm_extra_album/show` 的 `list_lay` 是 t=0..15 静止（屏外）+ t=15..30 等速滑 880→108 ⇒ 可见段线性；CONFIG 滑入与 `CONFIG/show` 的 46→31 压缩都用线性，总 31 帧 | EX315 |
| 选中行蓝框 & 刻度条 | 行内 z 序固定 **`cursorbase`(0070) → `cursor_highlight`(0069) → 刻度条(0073/0074) → 文字**：实心蓝盖掉 0070 的虚线边框；刻度条 `clip=null` 且最后画 ⇒ 静止/选中/拖动三态都完整可见（原来被 `slider` 的 mask 裁到只剩 5px） | EX313/EX314；`_shots/ex314/sel_zoom4x.png` |
| 滑条右端识别 | `CFG_SLIDER_INSET_L=10` / `CFG_SLIDER_INSET_R=24`（舞台 px）：距右边缘 ~61 设备 px 即满档（实测 11/11），左端内侧 1/11、中间 6/11 | EX314 |
| CONFIG 底部引导条 | 蓝条（`nav_ガイド帯`）**level 1/2 都画、不随面板收起**；文字由 `guide`/`type` 两个参数驱动（`gui_text/normal` 的 `type` 0..27 = 27 条引导 + 1 空）。序号照 PC `changeNaviMsg`：页签栏 = tab+1，行焦点 = 光标+5/7/10/16（用 `MenuButtonList` 原始下标）；序号变化先清 0 再下一帧喂（走数据 `on` 的滑入）；`trans_XtoY` 的 30 帧期间隐藏。**EX310**：换字**不再用渲染侧 alpha**（EX309 那版把数据滑入盖掉了），改回 PC 两帧顺序并保持 guide=1，让 `gui_text/on` 自己播 20 帧：文字 x 16→6 从右往左滑、`index_triangle` 闪；换字时 `resetInstancesUnder("guidetext")` 重置实例时钟（否则它在末帧、滑入被跳过） | EX307/EX310；`--ei guidedbg 1` 逐帧打 `guide trace … g0@59.0 o0 → 49.0 o255`，截图 `_shots/ex310/guide_*` |
| CONFIG 两级模型 | **级别 1 = 自创「无面板」**：只画左列四页签（背景/竖线/未选圈/已选红字+短长线），右面板与底部导航带不画；**级别 2 = 右面板开着**。进 CONFIG 落级别 1；级别 1 点页签 = 选中（数据 `over`/`out` 照播）+ 拉起右面板 `ok`；级别 2 点左列：**行上有蓝框时先只收回焦点**（蓝框播 out 淡掉、面板不动、SE `cursor`），再点一次才收起回级别 1（选中不变、`cancel`）；BACK 同语义（级别 2 收起 / 级别 1 才关面板）。**展开 / 收起 / 换页签后滑入统一 15 帧**（EX320），位移 744（滑出屏）+ 曲线 `panelEase`（= EXTRA 那张 `easing[0]`，不再淡入淡出）。命中仍用 EX305 口径（列右缘=字模右缘，行带=相邻中点） | EX306；对照表 `work/_cfg_extra_parity.md` §7，截图 `_shots/ex306/` |
| 系统菜单选中态（EX538） | **粉色**：聚焦行是 `bt_<行>/on`（粉字 + 粉点 + 长红线 + 引导条换句），不是自带 `over`（数据里没有）。实现 = `partsWithVars` 的 `layerState` 强制 `on` + 换焦 `resetInstancesUnder`（`on` 的 `backlog_on` t=0 是 opa:0、t=15 才满）；`openSysMenu` 默认聚焦第 0 行（以前末尾被 `sysMenuSel=-1` 覆盖） | EX538；`_shots/ex538/menu_sel0.png` / `menu_sel3.png`；`--ei syssel N` 可强制焦点 |
| 系统菜单底板（EX538 口径） | PC `openSysMenu`（override.nut:206-232）＝ 抓屏 → **120×68** 缩略 → `boxBlur(0.5,1.5)`（绑定后半径 **(0,1)** = 纵向 3 行均值）→ `adjustGamma(2.0)`（LUT `pow(i/255,1/γ)·255`，**提亮**）→ `adjustLevel(32,224,32,224,32,224)`（输入=输出 ⇒ **恒等**）→ 8× 放大 → 15 帧淡入。我们以前 gamma 写成 `pow(v,2)`（压暗）、level 拉成 `(v-32)/192·255`（拉对比） | EX538；exe 反汇编 `0x4556d0`/`0x454820`；旧口径 `--ei snapold 1` |
| AUTO / SKIP 角标（EX540） | `pm_autoskip` 的 `AUTOSKIP`：`auto`（`bt_auto/on`，71f）/ `skip`（`bt_skip/on`，81f，含 `skip回転/rotate` 31f 循环）；画在消息窗右上角外侧（包围盒对齐，k=0.75），状态由 `scheduleAuto()`/长按开关/未读停止同步 | EX540；`_shots/ex540/badge1.png` / `badge2.png`；`--ei badges 1\|2` |

## 2c. 常用调试开关（`adb shell am start ... --ei <key> <v>`）

| 开关 | 作用 |
|---|---|
| `--ei skinship 1` | 跳过开场直接进アイラの部屋 |
| `--ei extra 1 [--ei extratab 1..4]` | 直接进 EXTRA（1=ALBUM 2=MUSIC 3=MOVIE 4=DIARY） |
| `--ei helppanel 1` | 直接走"标题 → HELP"转场（含淡黑曲线） |
| `--ei cgzoom N` | CG 打开时的初始缩放百分比（捏合没法用 adb 模拟，截图/回归用） |
| `--ei musicforce 1` | 强点"正在播放"（免真放音截 ♪NOW PLAYING） |
| `--ei nploop N` | ♪ 循环周期覆盖（默认用数据的 81 帧；40 = 连续弹） |
| `--ei lbldbg 1` | 逐帧打印左侧四行文字层的 `cx/ox/lx/opa` |
| `--ei lblox 0` | 关掉 MUSIC 红字的 `ox` 修正（EX288 行为，对照用） |
| `--ei lblshift N` / `--ei lblred N` | 已删除（EX289 起不再需要） |
| `--ei panelfx 0` | 关掉"收起换装面板后播 skinship_mode/show" |
| `--ei frame 1/2` | 全身 / 旧特写取景 |
| `--ei uioverlay 0` | 房间 UI 退回 GL（A/B 用） |
| `--ei affmove 1` / `--ei texfail 1` / `--ei linedbg 1` / `--ei musicdbg 1` / `--ei animdbg 1` | 逐帧取证：好感度块落点 / 纹理失败注入 / 长红线 / MUSIC 槽位 / 实例时钟 |
| `--ei panelfx 0`、`--ei uifx 0`、`--ei dragfx 0`、`--ei fxopa N`、`--ei fxring N` | skinship 特效开关（见 §2） |
| `--ei occ 0` / `--ei occdbg 1` | 关掉"不透明度走 `occ` 曲线"（EX300，默认开）/ 逐条打印带 `occ` 的 content 的 `idx/f/of/opa`（上限 60 条） |
| `--ei gridflick N` | ALBUM 网格页横扫翻页门槛（舞台 px；默认 **60**，`120` = 脚本 `FlickControl(120)` 原值） |
| `--ei swipetrig N` | MUSIC/MEMORY 竖滑"滚一行"的最小位移（舞台 px；默认 0 = `scale/6`，旧口径填 15/20） |
| `--ei memdbg 1` | 打印 MEMORY 滚动预填行的下标与命中数（`memory prefill: move=… base=… filled=n/7`，EX301 取证） |
| `--ei titledbg 1` | 打印 MEMORY 底部标题条的落点（`memBar stt=… :: Comment/tex#002/00NN@cx,cy`，EX302 取证） |
| `--ei cfgdbg 1` | 打印 CONFIG 面板全部部件（`cfgPart … label@cx,cy(宽x高)`，EX303 量左列页签宽度用） |
| `--ei cfgpanel 1` | 直接走「标题 → CONFIG」转场，落在**级别 1（只有左列）**（EX305/EX306；免去跳 boot 卡 + 点菜单两步，截图/命中测试用） |
| `--ei cfgtab 0..3` | 配合 `cfgpanel`：直接以**级别 2** 打开 BASIC/TEXT/SOUND/VOICE（EX307；逐页截图/选项位置核对用） |
| `--ei cfghit 1` | CONFIG 行命中**只报不改**：`config hit (x,y) → row=/slot=/col=/var=`（EX308 逐格核对 VOICE 2 列 × 6 行用） |
| `--ei guidedbg 1` | CONFIG 换字后逐帧打引导文字/三角的 cx 与 opa（`guide trace`；EX310 取证） |
| `--ei slowdbg 1` | 逐帧打 `drawMotionParts` 的耗时/部件数/面板进度（`cfgSlow f=… parts=… draw=…ms`；EX311 打开慢诊断） |
| `--ei cfganim 1` | 逐帧打 `cfgAnim f=… st=… t=… p=… open=… closing=…`（EX318；核对收起 15 帧 / 关闭 26 帧用） |
| `--ei cfgfrz N` | 把 CONFIG 面板收起/关闭**钉在第 N 帧**（EX318；对照 EXTRA 的帧序截图用，-1 = 正常） |
| `--ei dlgprobe 1` | 打印弹窗按钮的命中框（`dialog rects: yes=329,316 146x38 …`，EX360） |
| `--ei yesnotest 1` | 12 s 后直接弹一个 `YESNO_INIT` 确认框（免去进 CONFIG + 长按引导条两步，EX360 验收用） |
| `--ei yesnotest 2` | 同上，并在弹窗出来后 **2 s 自动点「是」**（EX397；配 `dlgfrz` 取证退场） |
| `--ei dlgfrz N` | 把弹窗**退场**钉在第 N 帧（EX397/EX398；`6` = 窗口未缩、`20` = 窗口 1.05×、`26` = 缩到 0.7 并淡到 0.33 —— 按钮应跟着一起走） |
| `--ei dlgprobe 1` | 额外打 `dlgHide t=… parts= rebuiltBtn= winSy=`（EX398；查"按钮到底有没有画出来"） |
| `--ei btnfont 0` | 弹窗「是/否」回退到图集贴图（EX400 起**默认是字体重画**；贴图版边缘会被采样吃掉） |
| `--ei prad N` | 粒子出生半径（舞台 px；默认 -1 = 按源码"点出生 + 随机方向"；`12` 可再加一圈出生散布） |
| `--ei isladbg 1` | 逐帧打标题菜单里 ISLA 徽章的部件（`isla dbg n= param= sel= off= :: base/0017 opa=…`） |
| `--es saveselftest 1` | 存档读→写 round-trip 自检：`save selftest: system=OK p0=OK …`（EX362） |
| `--es seedprobe 1` | 把「全新安装种子」写成 `save/0000/seed_probe.bin`（不碰真实存档；EX362） |
| `--ei savepanel 1 [--ei savepage N]` | 3 s 后直接开 **SAVE** 面板（第 N 页，0 基；EX363） |
| `--ei quicksave 1` | 6 s 后走一次快速存档（自动页 + `title0.quickdata`；EX363） |
| `--ei slotdlg 1` | 「存档」按钮退回旧的系统 `AlertDialog`（对照用；EX363） |
| `--ei twotap 1` | 标题菜单两段式（PC 口径：第一下只移焦点 + `cursor`，第二下才决定 + `ok`；EX371） |
| `--es slfake "文本"` | 存档面板 6 格标题临时替换成该文本（验折行用，不写盘；EX378） |
| `--ei selslot N --ei selval M` | 强制存档面板第 N 格（0..5）的 `select` = M（0/2/4 = off/over/press；EX382） |
| `--ei jptext 1` | 关掉弹窗汉化 override，回到 PC 原文 + `セーブデータ`/`システムデータ`（对照用；EX395） |
| `--ei loadpanel 2 --ei loadpage N` | 直接开 **QUICKLOAD** 面板的第 N 页（1 = LOAD；EX383） |
| `--ei gtpad N` | 字形顶部额外高度（舞台 px，默认 0；EX376/377 调"顶部被裁"用） |
| `--ei pxdbg 1` | 逐帧打标题粒子的发射器坐标/出生框/是否生成（`pxdbg st=card t=… em=1 [レイヤ1@480.0,366.0 e=25.6x192.0 trig=1 opa=1.0] … spawn=true n=9`）+ `px burst` / `pxdrawn quads=`（EX412） |
| `--ei pxbm N` | 强制粒子混合做可见性 A/B：`-1` = 按数据（默认）、`0` = alpha、`17` = 加法。**`0` 会露出贴图的黑底方块**，只用于反证"粒子确实画在卡片上面"（EX412） |
| ~~`--ei crashdlg 1`~~ | **EX422 已删**（"下次启动弹窗"整套移除）；崩溃提示只在崩溃当拍由 `CrashActivity` 显示 |
| `--ei crashtest N` | N 秒后在 **GL 线程故意抛未捕获异常**，验收崩溃页用（默认 0 = 关；EX421） |
| `--ei msgwin 0` | 消息窗退回烘焙 atlas（默认走 `pm_main/MSGWIN` motion；EX423） |
| `--ei msgwinrings 0` | 关掉消息窗自带装饰环的旋转（默认开；EX423） |
| `--ei bm21 0` | `bm=21` 用 alpha 而非加法（A/B 用；EX423） |
| `--ei msgdbg N` | 消息窗逐帧部件表/等待标记/环角度（`ang=`/`ring ang`）日志，**打满 N 帧自停**（默认 0 = 不打；EX424/425/439） |
| `--ei bm21 0/1/2` | 装饰环混合 A/B：`0`=alpha、`1`=REVSUBTRACT（过黑）、`2`=`dst*(1-a)`（默认；EX438e） |
| `--ei ringlight 0..100` | 装饰环强度百分比（**EX494 起默认 30**；实测 70 时环把亮像素压 123/255，见 [下一阶段施工计划.md](下一阶段施工计划.md) §63.5） |
| `--ei ringclip 0` | 关掉装饰环的"面板 alpha 遮罩"（EX428；A/B 用，默认开） |
| `--ei ringring 0` | 关掉消息窗的两条装饰环（**默认开**，EX487；管线 = stencil 模板 + `bm=21` REVSUBTRACT） |
| `--ei panel60 1` | 标题面板按 60fps 解释帧数（**EX493 起默认就是 60fps**，本开关保留兼容） |
| `--ei panel30 1` | 标题面板退回 30fps（EX493 新增的对照开关；CONFIG 打开 1533ms，A/B 用） |
| `--ei blpanel 1` | 1.5s 后直接开 BACKLOG 面板（10 条合成数据：1/2 行、有/无名字、有/无语音；EX493）。**注意**：这个模式下舞台内的触摸会被上层吃掉，只能截图看版面 |
| `--ei oldbacklog 1` | BACKLOG 退回原生 `ListView`（默认走 `pm_backlog` 面板；EX452） |
| `--ei prof 1` | 逐帧耗时分解 `scene(bg/char/cg) / win / panel / post / total / blit / texMiss`（EX465） |
| `--ei nodraw 1` | 只清屏不画（判「帧时间耗在绘制还是等垂直同步」；EX466） |
| `--ei fbo 0` | 关掉 FBO→屏幕的专用着色器（A/B；EX465） |
| `--ei ondemand 1` | 静止时跳过 `requestRender`（ADV 待机收益≈0；EX468） |
| `--ei nohz 1` / `--ei hz N` | 关掉刷新率自适应控制器 / 固定档位（EX476–477） |
| `--ei sysmenu 1` | 3 s 后自动打开系统菜单（验收入场动画 + 对话窗收起；EX425） |
| `--ei sysfrz N` | 把系统菜单入场动画钉在第 N 帧（配 `sysmenu 1`；EX426，逐帧对位用） |
| `--ei syswipe 1` | 打开 EX426 那版「左上角原点」的入场擦除（默认回退到 EX425 口径；EX427 A/B 用） |
| `--ei pxbox N` | **EX414 已删**（出生框回退到胶囊×0.8/×1.2）；保留 `--ei pxbm N` 做混合 A/B |
| `--ei bootwait N` | 卡片出图后**推迟 N ms 才撤影片层**（`screencap` 拍"影片层还在、卡片已就绪"那一窗用；EX414） |
| `--ei qsconfirm 1` | 系统菜单 QUICK SAVE 先弹 `YESNO_QSAVE`（PC 由 `CONFIRM_QSAVE` 控制，默认不弹；EX441） |
| `--ei qlpanel 1` | 系统菜单 QUICK LOAD 回到旧的"自动存档 10 页面板"（默认按 PC `cmdQuickLoad` 直接读 `title0.quickdata` + `YESNO_QLOAD`；EX441） |
| `--ei cfgbarfix 0` | 关掉"CONFIG 选中行只把**底边**拉到 0070 的底边"（默认开；那条 2px 灰线就是两层底边差出来的，EX444） |
| `--ei helpdbg 1` | 逐帧打印 HELP 掩膜矩形（`advhelp st=… t=… mask=x,y wxh`），诊断"从哪个角扩散/收起"用 |
| `--ei bljump 1` | 回想里点一行 = **跳回那一句**（默认关：点行仍只重播语音；跳回会并回该场景的 flags 快照并撤掉系统菜单；EX541） |
| `--ei badges 1\|2` | 强制显示 AUTO / SKIP 角标（1=AUTO、2=SKIP；默认跟 `autoMode`/`skipMode` 走；EX540） |
| `--ei helpfade 0` | 关掉游戏内 HELP 的 ~10 帧透明度渐变（EX446 加的；默认开） |
| `--ei snapold 1` | 系统菜单模糊底板退回 EX528 旧口径（gamma 压暗 + level 32..224 拉对比；EX538 起默认按 PC 的 `pow(i/255,1/γ)` + 恒等 level + 纵向 3 行均值） |
| `--ei paneldbg 1` | 打印整屏面板部件表（`sysParts n=… :: 层/tex/icon@cx,cy`），⑥ 定位 `backlog_on` 用 |

**标题 P1 验收脚本**（EX367，锁屏会自动 ABORT）：
`powershell -ExecutionPolicy Bypass -File Android\tools\verify_title_p1.ps1 -Adb <adb路径> -ExpectMd5 8F982D009A5AB47FF913F6302F0B2A89`
覆盖 5 项：菜单 BACK→卡片 / CONTINUE 展开态 BACK→收起 / 标题 SE / 游戏内 BACK→YESNO_TITLE / LOAD 返回保持子层。
## 2d. ADV 消息窗速查（EX423–EX440 收口；汇总见进度总览 294）

| 项 | 现状 | 证据 |
|---|---|---|
| 文字标记 | `%C` 居中 / `%L` 左 / `%R` 右；`%NN` = 字号百分比（`wcstol`→÷100→×基础字号）；`%;` = 恢复基础字号；`%%` 属 printf 层（先由 `pcFormat()` 折成 `%`） | 反编译 `work/ghidra/FUN_00402bb0.c`（`case 0x25`）；引擎 0x402F5A / 0x403084 / 0x403331-0x40334D |
| 窗消失 | `winStart==0`（连续对话）判成 `normal`，不再画 `show@0` 的透明态 | 日志 `msgwin normal t=0 n=11`（修前是 `show t=0 n=6` 刷屏） |
| 装饰环角度 | **按数据关键帧**：`mes_ring1` 696 帧 0→180→360（正）、`mes_ring2` 601 帧 0→270→180→90→0（**反**） | `ring ang t1=… a1=+9.5 / t2=… a2=-11.0` 日志 |
| 装饰环混合/暗度 | `bm=21` 默认 `dst*(1-a)`；暗度 `ringlight=70`；画在面板之上，用面板 alpha 遮罩裁在窗内 | `_shots/ex438/{modes_r,light}.png`；像素差：窗上方 max=0 |
| 沙漏等待 | 位置 = **笔位 + (12,13)**（PC 的 `setCoord` 打在 `normal` 的 `key_wait` 实例层，它嵌套的 `waiton` 再带 [12,13]）；相位**跟窗不跟句**（`waitEpoch` = 窗出现时刻）；角度走帧上的 `acc:2` ⇒ easing[2]（起手 ≈28°/帧、收尾 ≈1.1°/帧，不是匀速） | `override.nut:14591/14608`、`pm_main.json` 2268、`envplayer.nut:538-558`；日志 `wf=0 ang=23.0 / wf=5 ang=93.0`（EX441） |
| 已知未证 | `bm`→混合表索引的换算（`bm&0x0F` 读出的 idx5 是"不画"）只有"族"级证据 | 进度总览 289/294 |
| 系统面板（Del 屏） | 8 行动作按 PC：HELP 走游戏内对象 `help`（type=7 掩膜**从舞台左上角**长到整屏，31 帧揭幕 / 21 帧收起）；开子层时菜单**不关**、子层关掉回到菜单；TITLE 弹 `YESNO_TITLE`；CONFIG 退出改过值才弹 `DIALOG_SAVING` 并 sysSave | `override.nut:6892-6907`、`14497-14555`、`application.nut:340-376`；`_shots/ex442/`（EX442） |

## 3. 已知差异 / 未做

- 8 区命中：数据 `hit_*` 矩形 + 页面 transform 反解；**EX301 起按下会取一张 120×72 alpha 掩膜**判"点空隙"（不再靠包围盒兜底），矩形全 miss 时取最近区；姿态变化仍会略偏（逐帧形状要 A6-B 的 eluna 采样）。
- 相机**双轨**（角色 0.72..1.43 / 背景 0.955..1.07），dy 模型单位 `-392..336`。
- 气泡位置按角色包围盒近似（PC 取 `fukidashi` shape 矩形）；**PC 的气泡是固定位置**，我们按用户要求改成跟随人物（有意偏离）。
- ~~`swipe_effect`（拖动特效）`adb screencap` 抓不到~~ **2026-11-13 更正（EX301）**：实测 `screencap` **抓得到**那一层（证据 `_shots/ex301/tr1.png`/`tr2.png`：光点压在角色脸侧与 R 按钮之上）。`--ei dragfx 0` 仍可关。
- ~~R/L 进换装/移动时白闪~~ **已修并用户复验通过（EX269 修，2026-11-13 确认）**：逐帧日志定位到 press 结束后 `icon1/0019` 以 `opa=255` 弹一帧；改为按 icon 0018/0019 隐藏 900 ms（不再按坐标，避免误删面板右列）。过程见 EX263–EX266 三次失败与 [验收清单_EX269_2026-11-12.md](验收清单_EX269_2026-11-12.md) 第 1 项。
- 好感度 **−1** 不做（2026-11-12 用户决定），只保留三张脸切档。
- CONFIG/HELP 面板触摸已修（EX206），但 **YESNO_INIT 确认框**在当前入口没有触发路径。
- ~~EXTRA 横甩翻页未验证~~ **2026-11-13 查清**：`extraNav` 只对 ALBUM(0)/MUSIC(1)/MEMORY(3)/DIARY 正文有分支，**MOVIE(2) 脚本本来就没有翻页** ⇒ 日志里那条 `无匹配方向(tab=2 diary=-1)` 是**正确忽略**，不是 bug。ALBUM 横扫翻页门槛同时从 120 降到 60 舞台 px（EX300，见 §2c）。
- ~~左侧选项卡红字左偏 / 过渡重影 / 点击跳变~~ **已修**（EX289–EX293：帧级 `ox` + 按层名实例化 + 类型插值规则），见 §2b。
- ~~HELP 进入黑屏速度不对 / 退出黑屏~~ **已修**（EX297–EX299），见 §2b。
- ~~CG 放大复位没有入口~~ **已改为手势**（EX295/296）：无屏幕控件，见 §2b。
- **CONFIG 属"自造实现"的三处**（有意偏离数据，均有记录）：① 滑条填充按 `value` 自算 `clip`，不用数据 `slider/slider` 的 type=7 mask（那是跟随 knob 的窗口，`coord -155`）；② 滑条未使用刻度用同图 `opa=0.30` 的暗底表达，因为包里没有灰刻度贴图；③ 滑条外框用 `0077` 干净胶囊顶替自带虚线的 `0071/0072`。
- **CONFIG 引导条序号依赖数据表**：`{+5,+7,+10,+16}` 偏移与 `MenuButtonList` 原始下标（VOICE 第 10 项是 `null` 占位）绑定，换语言/改表要同步，否则会喂错一条引导文字。
- **CONFIG 静止/选中态没有滑条外框那一层**的"虚线刻度"细节：现在外框是 0077（无虚线），如果以后要还原原美术的虚线刻度，需要裁贴图/加遮罩（属美术取舍，需拍板）。

## 4. 专题文档

### skinship（现行）
- [skinship-官方引擎集成.md](skinship-官方引擎集成.md)：4 件加载、时间线、换装、相机、sysse 的实现与证据。
- [skinship渲染现状.md](skinship渲染现状.md)：渲染能力 / 动感参数 / 限制。
- [skinship-PC对照清单.md](skinship-PC对照清单.md)：逐项对照。

### skinship（归档，只作历史参考，**别按它改代码**）
- [skinship迭代日志.md](skinship迭代日志.md)：10-31 ~ 11-01 排查过程（EX223 之前的旧行为）。
- [skinship审查报告.md](skinship审查报告.md)：早期审查（EX25 前后）。
- [E2b_skinship接入.md](E2b_skinship接入.md)：E2 阶段接入记录。
- [剩余三项施工计划.md](剩余三项施工计划.md)：11-10 的计划，三项均已收口，仅存档。
- [归档_skinship六项验收_2026-11-09.md](归档_skinship六项验收_2026-11-09.md)：六项验收的原始记录。

### 开始 / EXTRA / 存档 / 标题
- [开始流程现状.md](开始流程现状.md)、[开始界面验收.md](开始界面验收.md)
- [EXTRA系统.md](EXTRA系统.md)（`EXTRA_*.md` 四份是空壳，可忽略）
- [存档系统.md](存档系统.md)、[存档PC格式与Android落地.md](存档PC格式与Android落地.md)
- [标题界面复刻.md](标题界面复刻.md) —— 文末有 **「补记（2026-11-17 / EX402–EX411）」**：粒子发射器口径、三道"别乱生"门禁、START 粒子、ISLA 命中、启动影片→卡片时序（以补记为准）

### 数据 / 格式 / 引擎
- [lines元素格式与枚举.md](lines元素格式与枚举.md)、[剧本命令与参数参考.md](剧本命令与参数参考.md)、[游戏剧本运行逻辑.md](游戏剧本运行逻辑.md)
- [源码结论.md](源码结论.md)、[E-mote多部件组装与原生参照.md](E-mote多部件组装与原生参照.md)

### 工程 / 审计
- [Android交接.md](Android交接.md)、[Android渲染与剧本执行内核.md](Android渲染与剧本执行内核.md)
- [现状总览.md](现状总览.md)（PC 编辑器总览；§九 是 10-18 快照 —— **已被进度总览取代**，只作格式参考）
- [审计_eluna未用API.md](审计_eluna未用API.md)、[审计_未用参数.md](审计_未用参数.md)、[审计_未用素材.md](审计_未用素材.md)、[审计_项目死代码.md](审计_项目死代码.md)

## 5. 维护规则

1. 现状型文档（本页、进度总览、未解决问题、PC 对照）**就地改**，不写“以后改成”。
2. 每轮改动至少同步：`进度总览.md` 追加一条 → 对应专题 → `../工作记录.md` 追加一条（带 EX 编号）。
   并在本页 §0 更新"条目 1…N"与工作记录编号（两个数字最容易忘）。
3. 旧结论不删，用 `~~删除线~~` + **YYYY-MM-DD 更正**。
4. 证据优先：文件:行 / 日志 / 提交号 / tag，才写“已做”；否则写“未验证”。
5. 每轮收尾跑检查器：
   `node work/_docpipe2.js docs`（表格列数）、`node work/_doclink.js`（链接可解析，必须 0 broken）。
