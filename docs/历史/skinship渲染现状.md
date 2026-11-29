# skinship 渲染现状（E-mote / アイラの部屋）

> ⚠️ **2026-11-04 起：角色改走「原版 4 件（driver/body/head/diff）+ 官方引擎自己装配」**，见
> [skinship-官方引擎集成.md](skinship-官方引擎集成.md) §11；本文的合并包/几何导出描述只对回退有意义。
>
> ⚠️ **2026-11-03 起：角色渲染已改走「官方 E-mote 3.9 引擎（WebGL/wasm）+ 透明 WebView」**
> 路线，见 [skinship-官方引擎集成.md](skinship-官方引擎集成.md)。本文描述的 **eluna 预导出几何**
> 那条路作为回退保留（`MainActivity.USE_WEBGL_CHARACTER = false`），内容仍有效，但不再默认启用。
>
> **状态型文档**：只写「现在是什么样」。历史排查与证据在 [skinship迭代日志.md](skinship迭代日志.md)，
> 设计取舍在 [A方案-几何渲染与动感.md](A方案-几何渲染与动感.md)。
> **最后更新：2026-11-01（第 341 轮：好感度条改成「点阵 + 脸做刻度针」，平板实测；底条看不见的根因＝数据自带的 type=7 裁剪窗在 limit=0 时为空）**

## 一、一句话结论

角色的动态效果已经跑通，且**全部由模型变量驱动真实形变**（不是贴图位移）：
待机会呼吸起伏、发丝带滞后拖尾；被触摸会仰头缩身（惊讶）或低头偏头（害羞），1.2 s 后自动回待机。
渲染走 eluna 导出几何 + GLES 逐三角形，**分辨率无关**，进房间 1.6 s 可交互，反复进出内存稳定在 ~70 MB。

## 二、当前能力（逐项可验证）

| 能力 | 状态 | 依据 |
|---|---|---|
| 身体 + 头 + 差分的合成 | ✅ | 三个 PSB 按 z 交错导出，单帧 64 批次 / 5546 三角 |
| 几何 → GLES 绘制 | ✅ | logcat `geometry: parts=3 masks=3 draws=64 tris=5546` |
| 预乘 alpha 混合 | ✅ | 修之前脸颊是灰褐色块，修之后是淡粉腮红（与 CPU 参考图一致） |
| 帧间顶点插值 | ✅ | 16 帧 → 60 fps；`frame: avg=14ms p95=16ms` |
| 待机真形变 | ✅ | 帧 0 vs 帧 4：`moved=27/64 maxDelta=10.91 px` |
| 触摸反应（分区） | ✅ | `react play: zone=head / arm`，连点不卡 |
| 反应形体变形 | ✅ | `react` 帧 0 vs 帧 4：`moved=29/64 maxDelta=14.50 px` |
| 自动复位 | ✅ | 反应后 1.2 s 截图回到待机（闭嘴微笑） |
| 进房间耗时 | ✅ | `idle10 用时 1613~1653 ms`（只等第 0 帧） |
| 内存 | ✅ | 进出 4 次后 `TOTAL 69,999 KB`（修泄漏前 283 MB → 561 MB） |
| 反复进出 | ✅ | 无残留状态、无 FATAL |
| 手臂只画一套 | ✅ | `selector_defaults`：`fade_a..fade_e` 按 `arm_type` 选（默认 0 号） |
| 头部网格变形 | ✅ | `use_mesh` 默认对 part>0 开；关掉就是尖刺头发 |
| 左眼对称 | ✅ | eluna icon-pivot 补 `+w/2,+h/2`（只有 `shirome(0074)` 与 `目影L` 命中该分支） |
| 身体网格 | ❌ 默认关 | `combined_with` 把同一处形变叠加两次（`act_sp`+`ARM_L` ≈ 97 px 横移）；官方 t=0 真值也是袖子笔直 |
| **好感度条**（PC 左上角 `好感度調節`） | ✅ 平板实测（limit 0 与 2 都看过） | 底条是 **limit+1 个点的点阵**（点距 54，按 limit 裁切），**脸做刻度针**停在当前值那一点上（数据 `normal` 的 icon_warui 层 t=0/1/2 → coord −54/0/+54），脸同时换 `icon_warui/hutsuu/yoi`。上限 = 存档 `isla`（>=21→2、>=8→1），当前值摸一下 +1（PC 由键盘 Z/X 改，override.nut:11077-11109） |
| **触摸特效**（`touch_effect`） | ✅ 模拟器可见 | 闪光（数据里 3 个加法图标）+ **12 颗星屑**（`touch_effect/star`，寿命取数据 lastTime=21）；证据 ui_touch_fx_emulator.png（触点一团白光） |
| **换装名**（`cursor/uniform_name`） | 🟡 上屏、位置是移动端适配 | 点格子后 2.6 s 显示在换装面板下沿（数据按参数 `costume=0..14` 选层）。证据 ui_costume_name_emulator.png |
| **待机动态** | ✅ 平板实测 | 逐帧导出 + **每 4 帧发布**（不再等 15 帧全好）；16 帧几何缓存在 `files/eluna/geo_cache`（key=资产长度+姿势）⇒ 重进房 `geometry cache hit: frames=16`，1698 ms 就是全帧 |
| **待机姿势按档位** | ✅ | skinship_param.psb 的 `StandbyTimeline`：bad→好感度C、normal→好感度B、good→好感度A 的 `待機ポーズ0N`（原先写死 B） |
| **换装名气泡（外壳+名字）** | ✅ 平板实测 | 画 `cursor/normal`：光标层 + `popup`(0016 壳) + `uniform_name` 实例(−109,+12)；锚在点击的格子上（顶排放下方） |
| **换装模式开合动画** | ✅ 平板实测 | 面板：数据 `costume_select_mode/show`（26 帧，selectwindow 668→292）与 `hide`（21 帧）；平移：PC `kickEmtMove` → 人物 x 0→StartOffsetX[0]=−130、背景 −52（40 帧 easeOutSin，×0.75 到舞台）⇒ 实测红瞳质心 −97 舞台px |
| **lite 包能进房间** | ✅ 修好 | `-Plite=1` 原来不带 `motion/pm_skinship*` ⇒ 进房间**全黑**（日志 `motion load fail pm_skinship`）；已把 6 项资源加进 `Android/assets_lite/motion/`（+4.8 MB） |

## 三、管线（一句话版）

```
eluna 求值 → 导出 EMG2 几何 → JNI → Kotlin 解析 → GLES 逐三角形
                                   ├─ 预乘混合（GL_ONE, GL_ONE_MINUS_SRC_ALPHA）
                                   ├─ 帧间顶点插值（16 帧 → 60 fps）
                                   └─ 合成呼吸/摆动/头滞后惯性
```

逐帧产出：待机 16 帧、`react` 6 帧、`react_head` 6 帧，全部后台并行导出（3 线程）。
细节与取舍见 [A方案-几何渲染与动感.md](A方案-几何渲染与动感.md)。

## 四、动感参数（可直接调）

```kotlin
// 待机 16 帧，一个正弦周期（gi/16*2π）
head_UD = 8.0·sin(ph)            head_LR = 3.5·sin(2ph)
body_UD = 7.5 + 2.0·sin(ph+0.6)
hair_LR = 6.0·sin(ph-0.9)        hair_UD = 3.0·sin(ph-1.2)   // 相位滞后 = 惯性拖尾

// 反应 6 帧（k 从 1 衰减到 0）
被吓到: head_UD = -13k, head_LR = 2k,  hair_LR = 9k,  hair_UD = -5k
害羞:   head_UD =  6k, head_LR = -7k, hair_LR = -6k

// 合成层（舞台像素，叠在几何之上）
body dy = 0.30·bob,  head dy = 0.60·bob,  head dx = 0.40·sway,  倾角 = 0.004·sway
// 头部比身体滞后 130 ms；触摸反应期间幅度 ×(1 + 2.2·衰减)
```

> ⚠ 不要给部件设 `face_eye_open`：`set_variable_immediate()` 会触发 0-delta 管线求值，把眼控输出覆盖掉。

## 五、已知限制（都定位到了具体函数）

| 限制 | 证据 | 卡在哪 |
|---|---|---|
| 自动眨眼不可见 | 状态机在跑（`E0_BLINKDGB` 打出 `state=closing`、`blink_frame 0→3.59`），但 16 帧几何的虹膜红像素恒定 `154~169`；细步长序列（62 帧×3 tick）也无骤降 | 眼控输出没有被场景重建消费（eluna 内部数据流） |
| 真 physics 不生效 | 桌面 60 帧序列位移 11.21 px；设备 40 帧仅 0.04 px（`reuse=22 fresh=2` 证明 runtime 复用成立） | Android target 上 runtime 按时间推进的状态不生效 |
| 待机时间线本身位移极小 | 序列 / 逐帧 timeline / schema+ticks 三条路径设备端都 ≈0 | 同上；当前用变量驱动绕开 |
| 遮罩覆盖率错位 | `mask_dump_0.png` 修 viewport 后从全空变成额头上方一个小方块 | 覆盖率几何位置不对；当前 `maskTex=0`（不影响观感） |
| 脖子/衣领接缝偏厚 | 未逐层核 | 待查 |
| **cx 已从代码推**（480 = PC 的 x=0 中心）+ 换装平移；**cy=299 / zoom=0.494 仍是实测值** | 反汇编已查（工作记录 345）：脚本 `setCoord`（exe 0x40DC00）只是把 (x,y) 原样转给 `IEmotePlayer` vtable+0x1c，**无轴翻转**；但 driver 的实现拿不到（`emotedriver_v.dll` 代码段是 .textbss、加载时才解压；另一份的虚表槽全指向 CRT 桩）。按「中心」假设算得 cy=310.1/zoom=0.525，眼位与 PC 实测只差 5 px，但上平板会把**头顶裁得更多** ⇒ 回退，6% zoom 差与 11 px cy 差记为未解 | 需要引擎真实实现（脱壳后的 driver）或 PC 实机同一姿势的精确坐标 |
| ~~好感度底条画不出来~~ **已修（341）** | 之前`koukandobase`(0101) 有 part 但屏幕上没有 | 根因：数据给底条挂了 type=7 裁剪窗，limit=0 时窗口为空 ⇒ 整条被裁光。修法：清掉数据自带 clip、自己按 `limit+1` 个点裁切；脸按 `(cur − limit/2)·54` 挪到当前点（平板实测 limit=0 → 只有脸，limit=2 → 脸在最左 +2 点，摸一下脸到中间变黄）。**坑**：裁剪必须挂在 part 自己的 `clip` 上，外面套 `applyClip` 会被 drawMotionParts 里逐部件的 `applyClip(p.clip)` 立刻取消 |
| 星屑不用数据的加法混合 | 数据里 star 的 t=0 帧是 `bm=17`（加法） | 加法画在白制服上等于看不见（第一次接通时日志有 parts、屏幕没东西），移动端改成 alpha 混合；闪光那 3 个图标仍按数据的 bm |
| 特效/名字的**图层位置**是我们补的 | 三个对象（`好感度調節`/`touch_effect`/`cursor`）在 `pm_skinship.json` 里**没有 pos**（PC 由宿主面板摆位） | 用 `placeSkinParts()` 按包围盒自行摆放：好感度条按 PC 截图对位（x4/y52/宽146），换装名放面板下沿，特效放触点 |

## 六、验证方法（复用这几招）

| 目的 | 做法 |
|---|---|
| 判断到底动没动 | 把两帧 EMG2 拉回桌面逐顶点算 `maxDelta`（>0.5 px 记一次）。比截图可靠——截图会被菜单背景动画骗 |
| 颜色/遮罩是否正确 | `e0probe parts` 渲同姿势 PNG 当 CPU 参考图 |
| 遮罩覆盖率 | `glReadPixels` 把 FBO 读回 `mask_dump_0.png` |
| 内存 | `dumpsys meminfo <pid>`，反复进出看 TOTAL 是否稳定 |
| 眨眼 | 光栅化几何后统计眼部虹膜红像素（闭眼会骤降） |

## 七、调试开关

| 开关 | 作用 |
|---|---|
| `E0_MESH=1` / `E0_NO_MESH=1` | 网格全开（会压坏袖子，仅供对照）/ 全关 |
| `E0_SELECTOR=n` | selectorControl 选第 n 个选项 |
| `E0_KEEPADDS=1` | 头部也不跳过 `■追加パーツ` |
| `E0_MESH_NEAREST=1` | 子层只继承最近一层 mesh（反证累加问题用） |
| `E0_MESHDBG=1` + `E0_MESHDBG_PATH=<片段>` | 逐层打印 mesh patch（eluna 侧） |
| `E0_NOMASK=1` / `E0_NO_EYE_MASK=1` / `E0_EYE_DILATE=N` | 遮罩相关对照 |
| `E0_ONLY=<label>` / `E0_SKIP=<labels>` | 只画 / 跳过某些层 |
| `E0_VARS=k=v;…` / `E0_TICKS=n` | 覆盖变量 / 指定时间（**只对 `render_parts` 生效**）|
| `E0_PROF=1` | 打印建场 / 光栅耗时 |
| `E0_BLINKDGB=1` | 打印眼控 blink 状态机（eluna 侧） |

> ⚠ `E0_*` 没有 `cfg` 门禁，正式包也编入；部分在逐 sprite 循环里读环境变量。

## 八、复现命令

```powershell
cargo build --release --bin e0probe      # 在 Android/eluna-jni
# exe 放工作区内写 PNG 会被拒（os error 5），先拷到工作区外
D:\dev\e3\e0probe.exe parts out.png 0.75 body.psb body_tex.png head.psb head_tex.png
# 其它子命令：vars / geom / geomseq / geomcheck / sprites / icons / hits
```

## 九、下一步（按价值排序）

1. **眨眼**：在 eluna 里给「眼控输出 → 场景重建」这段加打点，确认 `blink_frame` 写到哪个变量、场景有没有读；
2. **physics**：对比 Android / 桌面两个 target 的 eluna 编译特性，或给 `progress_ticks` 内部打点；
3. **遮罩**：dump 覆盖率与 CPU 侧 mask buffer 逐像素比，判断是画歪还是没画；
4. **脖子接缝**：`■首` z=19 与头部 z≥20 的重叠区逐层核；
5. **清理**：`E0_*` 加 `cfg` 门禁、删 PNG 抽帧死代码。
