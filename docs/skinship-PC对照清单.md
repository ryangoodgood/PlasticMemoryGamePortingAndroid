# アイラの部屋（skinship）PC ↔ Android 全量对照与缺口清单

> 2026-11-04。PC 侧代码：`work/script_src/override.nut`
> - `SkinshipFunction`：**10125–12876**
> - `CostumeSelectFunction`：**12877–14057**（标题的 COSTUME 独立模式）
>
> 数据：`GUI/资源/config/skinship_{param,text,lot,mouth}.psb`、`isla_timeline.psb`、`motion/pm_skinship.psb`。
> Android 侧：`StageRenderer.kt`（GL 房间 UI）、`MainActivity.kt`（交互/语音）、`assets_eluna/webgl/index.html`（角色/帘子/气泡）。

## 0. 结论

主房间已经能玩：4 件引擎、15/15 套换装、待机轮换、7 条跟手、8 区触摸、气泡/语音/口型、
双指相机缩放/平移、R/L 位移、帘子 + PSV 音效、好感度三张数据脸、左下长按退出。

当前没有阻塞项；剩余的是近似/范围外：

1. **8 区命中**：矩形近似，不是 `emt.contains` 精确形状；
2. **相机**：zoom 下限 0.92（防背景黑边），不能到 PC 的 0.505；
3. **角色独立上下移动**：当前是相机版 B（角色+背景一起），不是 PC 键盘 `islaMoveKey`；
4. **mask / 窗口层级、costume-only、fromAdv 日历、DLC**：当前入口不需要或 N/A。

> **进度（2026-11-05，EX113）**：15/15 套衣服（ad 实机验证）；P0-1..9 全部完成；P1 计数 15、
> 帘子 SE（PSV HE-VAG）、左下长按退出、三张数据脸好感度均已完成。最终包
> **1,513,467,808 B / MD5 `3F39B208…`**。

## 1. 界面对象覆盖（`pm_skinship` 的 38 个 object）

| 对象 | PC 作用 | Android 现状 |
|---|---|---|
| `Day` / `week` | 日历：日期数字 + 星期 | ❌ 没画（只有 `fromAdv` 剧情入口用；当前房间是标题入口） |
| `bt_costumeselectmode` / `bt_skinshipmode` | R / L 按钮 | ✅ 随 mode 面板画出；按压/焦点态未单独做 |
| `cal_base_onoff` / `cal_base_skinship` / `cal_base_uniform` / `cal_skinship_onoff` | 日历/好感度底图与开关 | ⚠️ 只做了自定义「好感度调节」脸+条；日历那几层没画 |
| `circle` | 圆环/底光 | ❓ 没单独核对（可能含在 mode 数据里） |
| `close_button` | 关闭按钮 `on`/`decide` | ⚠️ 画了 `on`；没有 `decide` 按住动画，点了直接退 |
| `costume_select_mode` | 换装面板（15 格/窗口/L） | ✅ |
| `costume_select_only` | 标题专用换装模式 | ❌ 未接（`CostumeSelectFunction`） |
| `cursor` | 换装格上的手形光标 | ⚠️ 只在「换装名 popup」时画了一次；没有 hover/焦点跟随 |
| `curtain` | 换装帘子（show/normal/hide） | ✅ 页面 `#curtain`（800×508 原图）；不是 GL 对象 |
| `fukidashi` | 对话气泡（show/normal/hide） | ⚠️ 页面 CSS 白气泡；没用原版气泡九宫格皮 |
| `getUniformNo` | 「獲得衣装数」数字 | ⚠️ 数据层画了，但 `number` 变量没设 → 恒 0 |
| `icon_uniform01..15` | 15 个衣装格 | ✅ 面板数据画出；解锁/锁定状态变量没设 |
| `mask` | 面板遮罩（`mask_on`） | ❌ `mask_on` 没设 |
| `skinship_mode` | 房间模式面板（R/好感度/关闭） | ✅ |
| `swipe_effect` | 滑动特效 | ❌ |
| `touch_cursor` | 触摸手指光标 | ❌ |
| `touch_effect` | 点击星光/闪光 | ✅ 星屑 + 3 个加法闪光 |
| `win_costume_select` | 换装窗口 | ⚠️ 面板数据里画了；变量/优先级没核对 |
| 其余（`cal_*`、`mask` 等） | 日历/好感度/遮罩 | ⚠️ 部分随 mode 数据画出，未逐层核对 |

## 2. 行为覆盖

| 功能 | PC | Android 现状 |
|---|---|---|
| 待机 A/B/C × 00..04、5/7/9 s、`待機ループ02` | ✅ | ✅ 平板实测 |
| 7 条 フリック 跟手（5×7 倍率） | ✅ | ✅ |
| 触摸命中 | 8 区：`hit_head/body/legs_l/r/arm_la/ra/lb/rb`（`touchList` 10160，`checkTouch` 12278） | ✅ EX92 近似 8 区：头 / 左臂 / 右臂 / 身体 / 腿（矩形分带，不是 PC 的 hit shape） |
| 触摸台词（bad/normal/good × 部位） | ✅ `skinship_text` | ✅ 基础 3 区 |
| 台词逐字显示 | ✅ `printText` 12093，`ExConsole` 速度 `(tlen+1)*24/vfrm` | ✅ 2026-11-04（EX91）气泡按字显示；`@s/@r` 变速暂忽略 |
| 内联命令 `@m/@d/@o` + 口型 | ✅ `ExConsole` 回调 `playTimeline` 12144；`voice.play(..., mlist=tblMouth[voice], tlen, vfrm)` 12595；`skinship_mouth` 99 条 | ✅ EX91 页面版 → **EX250 接回原生 overlay 路径**：`StageRenderer.parseFuki` + `__dyn.tag()`，`@s/@r` 也按 `24*16.67/(n/100)` 接速度；`face_talk` 逐帧 |
| special 套装台词 | ✅ `spCosList` 6/7/8/11/12/13/14（浴衣/水着/护士/着ぐるみ/女仆/旗袍/网球），`lotReaction` 12231–12243，`skinship_text.special` | ✅ EX92：head/arm 实测 `src=special suit=ag v=pmd_001` |
| 反应抽选概率 | ✅ `skinship_lot.tbl_cmn/tbl_sp` + `lotExec` | ✅ EX92：common / special / normal 三路，按 tbl_cmn/tbl_sp 权重 |
| 滑动（swipe）台词 | ✅ `_act=1`、`_actOfs=3`（tier0 swipe=2），用同一套 text 的后半段 | ✅ EX92：>40 舞台 px 判 swipe；实测 `act=1 src=normal ... pmab_004` |
| 语音 | ✅ `SkinVoiceBase` | ✅ 基础句已能播（`pmar_001` 3.9 s） |
| 换装 7 套 | ✅ | ✅ aa/ab/ac/af/ag/ai/ao |
| 帘子 | ✅ `curtain` 20/21 帧 | ✅ 0.5 s 下 → 0.9 s 停 → 0.55 s 上 |
| R/L 人物+背景位移 | ✅ 16 帧后 40 帧 easeOutSin | ✅ 267 ms 后 650 ms 缓动 |
| 缩放 | ✅ `islaZoomKey` + `KeyZoomStep` | ⚠️ 双指 0.72–1.53；键盘步进没有（触屏不需要） |
| 角色移动 | ✅ `islaMoveKey` 12436 + `KeyMoveStep`/`MoveMin/Max` | ❌ 不能拖动/移动角色 |
| BGM | ✅ `bgmList`：mode0 `pm_bgm021`、mode2 `pm_bgm027`（10379/10650/10702） | ✅ EX92（全量）：进房 `pm_bgm027`、R `pm_bgm021`、L/退房恢复；瘦包无 sound 包 |
| 昼夜背景 | ✅ `loadEmtBgData` 10757：`!fromAdv && 7<=hour<19` → noon，否则夜 | ✅ EX92：20 点实测夜背景 `skinship_bg.png` |
| 日历 | ✅ `calendar_visible/mumber/week`（`fromAdv` 入口） | ❌ 当前标题入口只走好感度；接剧情入口才需要 |
| 好感度 | ✅ `koukando`/`koukando_limit`；PC 键盘 **←/→（pad 32/16）**~~Z/X~~（2026-11-08 更正，见 [键位清单.md](键位清单.md)） | ✅ 触屏映射成「摸一下 +1」，脸/条按 0..limit；**没有 -1**（PC 的 ←） |
| 触摸光标 | ✅ `touch_cursor` + `updateTchCur` 10943 | ⚠️ EX93 页面 DOM 白圈跟随手指（近似，不是原版 touch_cursor 贴图） |
| 滑动特效 | ✅ `swipe_effect` + `swipe_release_effect` 11215/11743 | ⚠️ EX93 页面 DOM 蓝色拖尾（近似，不是原版 swipe_effect 九帧） |
| 关闭按钮 `on/decide` | ✅ `pollingExitButton` 10880 | ✅ EX94：固定右上角「抜ける」；tap → `decide` 13 帧 → 260ms 后退回标题（原数据 `close_button/on` t=0 是隐藏的，按 0,0 也点不到，已修） |
| 衣装计数/图标状态 | ✅ `setCosIconVar` 11558、`setCosCtVar` 11567（主要 debug/costume-only 调） | ✅ EX95：隐藏数据数字层（0040–0055），按包围盒自绘 **15**（allSeen）；图标默认全解锁；DLC 未判 |
| DLC 判定 | ✅ `check_dlc(1)` → `cosList[14]=0`（网球 ao）11502 | ❌ 没判，ao 始终可用 |
| costume 持久化 | ✅ `crntCos`/system flags | ❌ 重进房回 aa |
| fromAdv/日程 | ✅ `tempDay=schedule_day+1`、`sel_skin` | ❌ 没有剧情入口/日程 |
| costume-only 模式 | ✅ `CostumeSelectFunction` 12877–14057 | ❌ 未接 |
| isla_timeline / tblMouth / skinship_lot | ✅ `config/*` 加载 | ⚠️ `isla_timeline`（webgl/data）+ `skinship_mouth` 已入包并接上；`skinship_lot` 已入包但抽选还没接 |

## 3. 缺口清单（带 PC 行号）

### P0（触摸手感，建议先做）

1. ~~**fuki 内联命令 + 口型 + 表情**：`printText` 12093 用 `ExConsole`，回调 `playTimeline` 12144；`voice.play(..., mlist=tblMouth[voice], tlen, vfrm)` 12595。~~ **✅ EX91**：页面 `parseFuki` 解析 `@m/@d/@o`，`playFukiTag` 按 `basicpicture.nut:1923` 选 main flags 1 / diff flags 3+blend 1；native 把 `skinship_mouth[voice]` 传给页面，页面逐帧 `setVariable("face_talk", ...)`。
2. ~~**逐字显示**：`fontSpd=(tlen+1)*24/vfrm`；当前一次性出全文。~~ **✅ EX91**：按字数 48 ms/字，边打边显示；`@s/@r` 变速未接。
3. ~~**special 套装台词**：`spCosList` 10175、`lotReaction` 12231；7 套专属（浴衣/水着/护士/着ぐるみ/女仆/旗袍/网球）。~~ **✅ EX92**（实测 `pmd_001`）。
4. ~~**8 区命中**：`touchList` 10160、`checkTouch` 12278；至少补腿（`hit_legs`）和左/右臂。~~ **✅ EX92**（矩形近似）。
5. ~~**抽选表 + 滑动台词**：`lotReaction` 12184–12265；`_act=1` 用 offset 3；当前只有 tap、均匀随机。~~ **✅ EX92**（common/special/normal + swipe offset）。
6. ~~**BGM**：`bgmList` 10379；进房 `pm_bgm027`、换装模式 `pm_bgm021`、退出恢复标题 BGM。~~ **✅ EX92**（全量）。
7. ~~**昼夜背景**：`loadEmtBgData` 10757；7–19 点 noon，否则夜。~~ **✅ EX92**。
8. ~~**触摸光标**：`touch_cursor` / `updateTchCur` 10943，跟随手指。~~ **✅ EX93**（DOM 白圈近似）。
9. ~~**滑动特效**：`swipe_effect` / `swipe_release_effect` 11215/11743；现在只有点击星光。~~ **✅ EX93**（DOM 蓝线近似）。

### P1（界面细节/控制）

10. ~~**角色移动**：`islaMoveKey` 12436 + `KeyMoveStep/MoveMin/Max`。~~ **✅ 相机版（B）**：**双指拖** = 相机纵向平移（角色+背景一起，`skinCamDy`）；单指拖背景已删除，单指滑动恢复给页面/GL 的 フリック。

11. ~~**键盘缩放**：`islaZoomKey` 12466。~~ **N/A（触屏）**：双指 pinch 已覆盖。
12. ~~**衣装计数/解锁图标**：`setCosIconVar` 11558、`setCosCtVar` 11567；先确认 PC 房间是否也显示 0（这两个函数主要在 debug/costume-only 调）。~~ **✅ EX95**（自绘 15；图标默认全解锁）。
12b. **15 套衣服**：**✅ EX99**：`PACKAGED_SUITS` = aa..ao 全 15；缺的 8 套从 `work/_archive/probes/_e0/info/motion` 补转，ad 已实机切换。
13. ~~**帘子音效**：`sysse.play("curtain")` 11627。~~ **✅ EX97（PSV）**：PSV `syssearc` 是 **VAGp / HE-VAG ADPCM**（不是 AT9），用 EX51 的 `decode_hevag()` 解出 4 条 PSV WAV：cursor 4,916 / ok 36,388 / cancel 12,196 / **curtain 75,812**（48 kHz mono PCM16）；帘子 hide 时播 `curtain`。实测 `se: curtain 48000Hz/1ch @page curtain hide`、close `se: cancel 48000Hz/1ch`。
14. ~~**关闭按钮 on/decide**：`pollingExitButton` 10880。~~ **✅ EX113**：默认隐藏；**左下角按住**才显示固定按钮 + 页面 SVG **细线进度弧**（2px 白线 + 深色描边，圆心 X 86,452，1.72s 顺时针一圈），1.8s 后退出；松手立即隐藏。X 只按 `batsu_button` bbox 对齐，文字出现不再上移。
14b. **好感度三档**：**✅ EX113**：左上角三张数据脸 `icon_warui/hutsuu/yoi`；B/A 按 `isla>=8/21` 解锁，点脸切换；不再自绘 C/B/A。
15. ~~**mask/窗口层级**：`mask_on` 11581；`win_costume_select` 的 mask 未核对。~~ **N/A**：`mask` 是 `mask/show` 黑色遮罩（图标 0065，coord 0,-272，zx60/zy34）；PC 在 mode2 把 `maskStat=0`，早期已确认「PC skinship 没有那层剪影」。
16. ~~**costume-only 模式**：`CostumeSelectFunction` 12877–14057。~~ **N/A（不在房间）**：这是标题菜单的独立 COSTUME 屏。
17. ~~**存档**：`crntCos`、`cosStatList`、`tempLikability`/`isla`；当前 costume 不持久化。~~ **N/A**：PC 构造时 `crntCos = fcsCur = 1`（10467），每次进房从第 1 套开始；`isla` 上限已按 Flow 读。
18. ~~**日历/fromAdv**：`setCalendarVar` 11539；只有剧情入口才显示日期，当前标题入口不需要，但接剧情要补。~~ **N/A（当前入口）**：房间从标题进，`fromAdv=false`，PC 也走 koukando。
19. ~~**数据入包**：`skinship_mouth`（146 KB）→ `assets/config`、`isla_timeline`（3.5 KB）→ `webgl/data`、`skinship_lot`（354 B）→ `assets/config`。~~ **✅ EX92**：三个都已接。

### P2（保真/工程）

20. ~~**DLC ao 判定**：`check_dlc(1)` 11502；没有 DLC 时网球应锁。~~ **N/A/可选**：Android 包已带 ao；按 DLC 锁会主动移除已有内容，保留 15。
21. ~~**allSeen/系统衣装 flag**：`getSysFlags` 11453。~~ **✅**：计数按 allSeen=15 显示（EX95）。
22. ~~**UI 优先级**：`setUIMotPri` 11577。~~ **N/A**：当前绘制顺序目视与 PC 一致。
23. **autoVoiceFlip / endReactionWait / toStandbyWait** 的细节（当前待机等待已按 5/7/9 s，结束反应时序可再对）。
24. **debug 窗口/键盘映射**：`DbgWeekWindow/DbgCostumeWindow/DbgLikabilityWindow`、`dispKeyAssign`——调试用，不需要。
25. **touchEnable 配置**：`useTouchScreen`；Android 恒触摸，可忽略。

## 4. 触屏端不需要照搬

- ~~键盘 Z/X 好感度~~、方向键/WASD 移动、~~鼠标滚轮缩放~~、手柄 analog：已有触摸/捏合替代。
  （2026-11-08 更正：好感度是 **←/→**（pad 32/16）；「鼠标滚轮缩放」在 33 个 .nut 里 `getMouseWheel` **0 次**、无出处，按存疑处理 —— 见 [键位清单.md](键位清单.md) §6）
- `Dbg*` 调试窗口、`dispKeyAssign`、`debugMode`。
- `fromAdv` 日历：当前房间从标题进，PC 也走 `koukando`；只有以后接剧情入口才需要。
- `checkTouchPanelEnable`：Android 恒 true。

## 5. 建议顺序

1. ~~**fuki 内联命令 + 口型 + 逐字**~~ ✅ EX91；下一项从 special/抽选/滑动开始
2. **special + 抽选表 + 滑动台词**（内容量最大）
3. ~~**8 区命中**（腿/左右臂）~~ ✅ EX92
4. ~~**BGM + 昼夜背景**（氛围）~~ ✅ EX92
5. ~~**触摸光标 + 滑动特效**~~ ✅ EX93；剩 mask + 关闭动画 + 衣装计数
6. **移动 / 存档 / fromAdv 日历 / costume-only**

