# docs/ 文档目录 · 唯一入口

> 最后整理：2026-11-09，对应 **EX192**（代码）/ 全量包仍停 **EX147**。
> 项目：Android 移植版「Plastic Memories アイラの部屋」。
> 角色：官方 E-mote 3.9（WebGL/wasm）+ 透明 WebView；背景/UI 由原生 GLES 画。
> 本文只保留“当前状态 + 去哪看”，旧过程在 [skinship迭代日志.md](skinship迭代日志.md)、[../工作记录.md](../工作记录.md)。

## 0. 先看这几份

| 文档 | 作用 |
|---|---|
| [进度总览.md](进度总览.md) | 一页表：已做 / 未做 / 已知差异，带证据 |
| [skinship-PC对照清单.md](skinship-PC对照清单.md) | skinship 整个界面逐项 PC→Android 对照，P0/P1/P2 |
| [../工作记录.md](../工作记录.md) | 逐轮施工日志，最新 **460** |
| [未解决问题与工具位置.md](未解决问题与工具位置.md) | **剩余问题 + 工具/脚本绝对路径**；§1.0 = **六项收尾状态**（2026-11-09 EX192：①②③④ + ⑥方框已修，⑥瞬移待复验） |
| [层序与引擎迁移.md](层序与引擎迁移.md) | **UI 为什么被角色挡住 + 三条出路 + 引擎身份（不是 KiriKiri）** |
| [键位清单.md](键位清单.md) | **PC 原作全部可触发键位 108 条（file:line）+ 我们端缺口 + 触屏映射建议** |
| [下一阶段施工计划.md](下一阶段施工计划.md) | **执行规格**：P0/P1 做法 + 验收 + 待拍板；§十 = 2026-11-09 用户验收未过项的待办 |


## 1. 当前包

| 项 | 值 |
|---|---|
| 文件 | `pm-player-full-EX147.apk` |
| 大小 | 1,513,104,759 B（1.51 GB） |
| MD5 | `E50DEFE989E53D5030E491AD0DD9DEDF` |
| 内容 | movie 603.7 MB / voice 331 MB / sound 97.7 MB / webgl 约 270 MB |

## 2. 当前完成度（2026-11-05）

### 2.1 房间 / 角色

- 15/15 套衣服全部打包（aa + ab..ao，含 ad/ae/ah/aj/ak/al/am/an）；ad 已实机切换验证。
- 官方 4 件直载：`driver/body/head/diff`，239 条时间线，5 姿势轮换 5/7/9 s。
- 待机、跟手 フリック、表情/口型、眼 blink、好感度表情、双指相机缩放在位。
- 相机 B：背景和角色共用 zoom/dy；**双指** pinch/拖 = 相机缩放/纵向平移；单指不再做相机，滑动恢复。
- 相机 zoom 0.92–1.53（0.92 时背景 1.09×0.92 刚好铺满），dy 按背景溢出量 clamp。

### 2.2 skinship UI

- fuki：`@m/@d/@o`、`face_talk` 口型、逐字显示。
- special 7 套、`skinship_lot` 三路抽选 + swipe offset、8 区（矩形近似）。
- BGM `pm_bgm027` / R `pm_bgm021`，7–18 点 noon 否则夜背景。
- touch_cursor 白圈 + swipe_effect 拖尾（页面 DOM）。
- 衣装计数 15（隐藏数据 0040–0055 数字层，自绘）。
- 进房播数据 `skinship_mode/show`（21 帧）：日历/好感度从 x-568 滑到 -392、R 按钮 t=13..18 淡入。
- 换装帘是数据素材整屏 `curtain.png`（960×544），从上方拉下再拉上（0.5s / 停 0.9s / 0.55s）；帘子在 GL 里画在**面板之下**（换装界面与 L 保持可见，页面角色在换装期间隐藏）；按钮走数据 `select`（off/on），换装期间 L 为 off 半透明。
- 背景按 PC 规则 7..18 点用 `pm_skinship_bg_noon`，其余用 `pm_skinship_bg`。
- 退出：默认隐藏；**按住左下角**才显示固定按钮 + **数据素材细线进度环**（素材 `0096`+`0093` 拼成整圆，shader 角度裁切匀速扫，103 帧 ≈1.72s），1.8 s 后退标题；松手立即隐藏。
  文字「抜ける」用数据帧的 `ox/oy`（锚点偏移）落在 X 下方，层序 环→X→文字。
- 好感度：按 PC 变量链画（`koukando_visible/koukando/koukando_limit` → 面板实例 → `normal`），**只显示当前那一张脸 + 刻度点**；点三个槽位选档，`isla` 未解锁的档不生效（EX117）。
- sysse 四条全部 **PSV HE-VAG**：cursor 4,916 / ok 36,388 / cancel 12,196 / curtain 75,812 B（48 kHz mono PCM16）。

### 2.3 音频

| 内容 | 来源/格式 |
|---|---|
| 语音、普通音效、BGM | PSV `voice_body.bin` / `sound_body.bin`，RIFF/WAVE + **ATRAC9**，运行时 `Atrac9` 解码 |
| sysse | PSV `syssearc` VAGp / **HE-VAG**，`_ex51/psv_sysse2wav.py` 解成 PCM |
| 帘子 SE | PSV `PMSE_Z006_okigae` → `curtain.wav` |

## 3. 已知差异 / 未做

- 8 区命中：用 body/head PSB 的 `hit_*` 形状（8 个矩形，模型坐标）+ 页面 `__native.transform()` 反解，已不是分带近似；姿态变化时矩形略偏。
- 相机是**双轨**（EX114）+ **dy 模型单位**（EX116）：角色 0.72..1.43、背景 0.955..1.07；dy clamp `-392..336`，落屏乘 scale（`ofs.y*zoom` 口径）。
- 角色独立上下移动（PC `islaMoveKey`）没做；触屏只保留相机平移。
- 触摸光标已按 PC 去掉（`useTouchScreen` 为真时 PC 恒隐 `touch_cursor`）；滑动特效改用素材 `0060/0081/0082`（`webgl/data/fx/`）。
- 气泡位置贴角色包围盒（PC 取 `fukidashi/レイヤ1` 的 shape 矩形），是近似。
- mask / 窗口层级、costume-only 标题模式、fromAdv 日历、DLC 判定：经源码核对为当前入口不需要或 N/A（DLC 锁的是 `an` テニスウェア，且 PC 非 vita 恒不锁）。

## 4. 专题文档

### skinship
- [skinship-官方引擎集成.md](skinship-官方引擎集成.md)：4 件加载、时间线、换装、相机、sysse 的实现与证据。
- [skinship渲染现状.md](skinship渲染现状.md)：渲染能力/动感参数/限制。
- [skinship-PC对照清单.md](skinship-PC对照清单.md)：逐项对照。
- [skinship迭代日志.md](skinship迭代日志.md)：10-31~11-01 排查过程归档。
- [skinship审查报告.md](skinship审查报告.md)：早期审查。

### 开始 / EXTRA / 存档
- [开始流程现状.md](开始流程现状.md)、[开始界面验收.md](开始界面验收.md)
- [EXTRA系统.md](EXTRA系统.md)
- [存档系统.md](存档系统.md)
- [标题界面复刻.md](标题界面复刻.md)

### 数据 / 格式 / 引擎
- [lines元素格式与枚举.md](lines元素格式与枚举.md)
- [剧本命令与参数参考.md](剧本命令与参数参考.md)
- [游戏剧本运行逻辑.md](游戏剧本运行逻辑.md)
- [源码结论.md](源码结论.md)
- [E-mote多部件组装与原生参照.md](E-mote多部件组装与原生参照.md)

### 工程 / 审计
- [Android交接.md](Android交接.md)
- [Android渲染与剧本执行内核.md](Android渲染与剧本执行内核.md)
- [现状总览.md](现状总览.md)（PC 编辑器总览；§九 是 10-18 快照）
- [审计_eluna未用API.md](审计_eluna未用API.md)、[审计_未用参数.md](审计_未用参数.md)、[审计_未用素材.md](审计_未用素材.md)、[审计_项目死代码.md](审计_项目死代码.md)

## 5. 维护规则

1. 现状型文档（本页、进度总览、PC 对照、集成）**就地改**，不写“以后改成”。
2. 每轮功能至少同步：进度总览 → 对应专题 → `../工作记录.md` 追加一条。
3. 旧结论不删，用 `~~删除线~~` + **YYYY-MM-DD 更正**。
4. 证据优先：能指到文件:行 / 日志 / 提交号才写“已做”；否则写“未验证 / 不知道”。
5. 检查器：
   `node work/_docpipe2.js docs`（表格列数）
   `node work/_doclink.js`（链接可解析）
