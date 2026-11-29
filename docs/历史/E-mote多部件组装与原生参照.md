# 角色是 4 个 PSB：组装层、原生参照与三条渲染路线

> 状态：**调查完成，结论明确**（本轮无代码提交；所有结论均来自实测日志/脚本行号/文件）。
> 一句话：房间里的角色是 **4 个 PSB 一起加载**（时间线根 + 身体 + 头 + 头部差分），
> 游戏在脚本里拼名字后一次性交给引擎；我们之前只加载 3 件，**缺"时间线根"**，这就是原包三件渲染空白的根因。

> **2026-11-04 更正（重要）**：上面这句「我们之前只加载 3 件，缺时间线根」**只适用于原生 SDK 的三件对照**。
> 实际合并包 `merge_full` 以 `driver.json` 为基底，而 `driver.json` 与根包 JSON **逐字节相同**
> （SHA256 `E2EA…DC94`，2,276,421 B）⇒ **合并包已经含时间线根**，不要再按「补根 / 重新合并 4 件」排期。
> 详见 [下一阶段施工计划.md](下一阶段施工计划.md) §一。

---

## 1. 组装层：游戏代码里写得明明白白

| 证据 | 位置 |
|---|---|
| 角色由哪几件组成 | `override.nut:10515` `cosPsbPartList = ["体のみ", "頭のみ", "頭部差分aのみ"]` |
| 拼名字 + 一次性加载 | `override.nut:12304` `createEmtObj()`：`_name = "pm_emt_isl_timeline_タイムラインのみ.psb"`，再 `+= ":" + format("pm_emt_isl_%s_%s.psb", cosSuf, part)` |
| 加载即摆姿势 | `override.nut:12319` `loadImage({ storage = _name, options = { timeline = _tlTbl[0] } })` |
| 引擎侧的"数组"入口 | `basicpicture.nut:1578-1582` `::Emote(owner, this._motion.data.data)`（单个/数组两个重载） |
| 服装 15 套 | `cosSufList = ["aa".."an"]`，每套都是这 4 件 |

**拼接顺序（游戏实际顺序）**：

```
pm_emt_isl_timeline_タイムラインのみ.psb      ← 时间线根（我们以前没有！）
pm_emt_isl_aa_体のみ.psb                      ← 身体
pm_emt_isl_aa_頭のみ.psb                      ← 头
pm_emt_isl_aa_頭部差分aのみ.psb                ← 头部差分（表情/眼）
```

## 2. 原始文件在哪

| 文件 | 路径 | 大小 |
|---|---|---|
| 时间线根 | `work\_e0\info\motion\pm_emt_isl_timeline_タイムラインのみ.psb.m` | 468,176 |
| 身体 aa | `work\_e0\info\motion\pm_emt_isl_aa_体のみ.psb.m` | 9,015,376 |
| 头 aa | `work\_e0\info\motion\pm_emt_isl_aa_頭のみ.psb.m` | 17,503,344 |
| 头部差分 a | `work\_e0\info\motion\pm_emt_isl_aa_頭部差分aのみ.psb.m` | 1,479,088 |

后三件与 `work/rt1/data/{body,head,diff}.psb` 尺寸完全一致（我们早已有），**只缺第一件**。

## 3. 时间线事实（推翻了两个旧假设）

- 原版 4 件合并后：**main 115 条**（`表情_*` 全系列 + `motion_00..05` + `sample_*`）+ **diff 72 条**（含 `待機ループ00/01/02`、`歩行ループ`、`走行ループ`）。
- **2026-11-04 更正**（原写："根包里没有 `好感度X待機ポーズNN`；我们合并包里的 19 条是自造的，
  把 `face_eye_open` 推到 4.5，是眼睛消失/脸拉长的来源"）：根包 JSON 里**就有** 19 条
  （A/B/C × 00..04；`timelineControl` 共 **239 条**），`driver.json` 与根包 JSON 逐字节相同
  （SHA256 `E2EA…DC94`）⇒ 这 19 条是**原数据，不是自造**；A00/B00/C00 的 `face_eye_open`=4.5/2/0 也是原值。
  "眼睛消失/脸拉长"要按 §6.1 的眼部状态与渲染路径查，不能归因于"自造姿势"。
- **权威参数**（`GUI/资源/config/skinship_param.psb.m.json`）：

```json
"StandbyTimeline": { "good": [["好感度A待機ポーズ00","待機ループ02"], ...], ... },
"StandbyWait": [300, 420, 540],
"ZoomDef": [0.70, 1.00], "ZoomMin": [0.505,0.955], "ZoomMax": [1.0,1.07],
"StartOffsetX": [-130.0,-52.0], "StartOffsetY": [224.0,79.08],
"MeshDivRatio": 0.5
```

- 模型的 `screenSize` 是 **800×1080**，所以 `ZoomDef 0.70` 的实际观感是"头到腰出画"的半身。

## 4. 三条渲染路线（实测结论）

### 4.1 原生 SDK 3.9.7p3（PC）— ✅ 完全可用
- 驱动：`FreeMote.NET`（托管封装）+ 自建 D3D9 窗口；`EmoteCreate` → `CreatePlayer(4 files)` → `Update/Draw`。
- **D3D9 虚表索引（实测）**：`Present=17`、`GetBackBuffer=18`、`StretchRect=34`、`SetRenderTarget=37`、`GetRenderTarget=38`、`Clear=43`。
- **交换链固定 640×480**：窗口比它大就会被拉伸/裁切 —— 之前"脸拉长、眼睛消失"就是 900×800 窗口放大了 640×480 画面。
- **颜色**：PSB 的平台标记决定纹理字节序（`ems` vs `win`）。给原生喂 `ems` 包会 R/B 互换；用 `PsBuild -p win` 重打包即正确。
- 结果：4 件原版数据 → 完整、睁眼、可动画（`motion_00..05` + `待機ループ00/01/02`，逐帧差 2–5%）。

### 4.2 eluna（平板）— ⚠️ 能解析、能渲染单件，缺 graft
- `e0probe` 解析原版：**239 时间线 / 60 变量 / controls 里 physics=8 / RUNTIME_LOAD=OK**。
- 单件渲染正确（body 244×688、head 494×424）。
- **多件合成缺 graft 变换**：头部需要整体上移约 **200–260 模型单位**；而`頭部同期UD/SL/LR`、`全身変形基礎` 等锚点在静止姿态下的世界坐标**全是 (-5,29)**，数据里取不到这个位移——它是引擎"合并对象树"时生成的。

### 4.3 WebView（wasm 3.9）— ✅ 2026-11-04 已跑通（原 `❌` 结论作废）
- ~~4 件用 `PsBuild port -p ems` 与 `PsbDecompile -raw + PsBuild -p ems` 两条路都转过；仍 abort `template ... [win]`。~~
  **2026-11-04 更正**：不是"吃不了"——4 件各自 `PsbDecompile -t Motion` + `PsBuild -p ems` 后可以加载；
  之前 abort 是喂了未转 spec 的原件。多文件玩家默认只注册 115+72，把根的 **239 条 `timelineControl`**
  按 label **并集**补进 body/head/diff 后注册 **150+89**；引擎自己装配、脸随头俯仰。见 [skinship-官方引擎集成.md](skinship-官方引擎集成.md) §11。

## 5. 待办（按优先级）

1. **量出 graft**：用原生 SDK 渲染"4 件合并"与"单件"同 scale 两帧，测差值 → 得到引擎真实的每部件挂载变换（测出来的数，不是估的）；
2. 把 graft 写进 eluna（或在 eluna 里实现对象树合并），交叉编译 aarch64 验证**零偏移**；
3. ~~若 Android 端要改用原版数据：先解决 wasm 的 `template` spec，或直接走 eluna 路径。~~
   **2026-11-04：wasm 已直载原版 4 件跑通，不需要 eluna。**

> **2026-11-04 口径**：以上三条**只在切回原版 4 件、或做「真实换装按套加载 4 件」时才需要**；
> **当前 Android 已走原版 4 件**（见 integration §11），graft 只对 eluna 单文件渲染有意义。
>
> **2026-11-04 结论（wasm 已跑通，graft 不需要量）**：wasm 引擎在
> `promiseLoadDataFromURL([driver, body, head, diff])` 时会**自己装配**；4 件各自 `PsBuild -p ems` 后即可加载。
> 之前 abort 是 spec=win；之后只注册 187 条是**多文件取交集** —— 把根的 239 条 `timelineControl` 补到
> body/head/diff 后注册 **150+89=239**，脸/眼/嘴随头俯仰、`フリック`/待机姿势全可用。
> 所以「量 graft / 写进 eluna」只对 **eluna 单文件渲染**有意义，Android 的 wasm 路线不需要。
> 细节见 [skinship-官方引擎集成.md](skinship-官方引擎集成.md) §11。

## 6. 环境与备份

- Rust **1.99.1** + `aarch64-linux-android` target 已装；`cargo` 在 `<用户目录>\.cargo\bin`。
- 合并包相关产物备份：`E:\emotework\backup_20261103_2300\`（merge_full.json / resx / merge_full.psb / merge_win.psb / build_merge.py）。
- 平板（设备A）：测试结束已 `force-stop com.plamemo.player` 并熄屏（`mWakefulness=Asleep`）。
