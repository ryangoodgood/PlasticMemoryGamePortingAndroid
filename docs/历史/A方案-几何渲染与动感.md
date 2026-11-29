# A 方案：几何渲染 + 变量驱动动感（アイラの部屋）

> 面向维护者的设计说明：记录为什么这么做、踩过哪些坑、怎么验证，以及还差什么。
> 当前状态见 [skinship渲染现状.md](skinship渲染现状.md)，历史排查见 [skinship迭代日志.md](skinship迭代日志.md)。

## 一、整体链路

eluna（Rust，vendored）→ 解析 PSB（body 9 MB / head 17.5 MB / diff 1.5 MB）→ 建场 → 导出几何（EMG2）
→ JNI → Kotlin `EmoteGeometry` 解析 → `StageRenderer` VBO → GLES 逐三角形。

## 二、关键决策与理由

| 决策 | 理由 |
|---|---|
| 几何 + GLES，而不是抽帧 PNG | 分辨率无关；PNG 抽帧在 0.75 倍下仍糊，且每帧要 300+ ms 光栅 |
| 预乘 alpha 混合 | 图集是预乘的，普通 alpha 混合会把腮红/阴影压成灰褐色块（曾误判为遮罩问题） |
| 只同步导第 0 帧，其余后台 | 可交互从 9.4 s 降到 1.6 s |
| 变量扫相位替代时间线动画 | 模型自带待机时间线几乎不产生位移（三条采样路径实测都 ≈0） |
| 常驻 4 线程大栈池 | 每次 spawn 新线程会让 PSS 每次进房 +139 MB（thread_local 缓存 + malloc arena 不归还） |

## 三、踩过的坑（按代价排序）

1. glVertexAttribPointer 只吃 native-order direct buffer —— heap FloatBuffer.wrap 直接抛 IllegalArgumentException。
2. FBO 没切 viewport —— 绑了 960x544 的 FBO 但 viewport 还是屏幕尺寸，遮罩覆盖率永远是空的。
3. E0_VARS 只对 render_parts 生效 —— 用它测 export_geometry 的变量会得出「变量无效」的错误结论。
4. PNG 下线带出的回归 —— skinshipCharRect() 以 skinIdle.isEmpty() 提前返回、playSkinshipReaction() 的状态设置在 if (set.isNotEmpty()) 里，两个都让触摸失灵。
5. on_big_stack 每次 spawn 线程 —— 内存泄漏，反复进出房间能把 PSS 翻倍。

## 四、验证方法（可复用）

- 帧间位移：把两帧 EMG2 拉回桌面逐顶点算 maxDelta（>0.5 px 记一次）。比看截图可靠（截图会受菜单背景动画干扰）。
- CPU 参考图：e0probe parts 渲同姿势 PNG，作为颜色/遮罩是否正确 的基准。
- 覆盖率 dump：glReadPixels 把遮罩 FBO 读回 PNG（mask_dump_0.png）。
- 内存：dumpsys meminfo <pid>，进出房间多次看 TOTAL 是否稳定。
- 调试命令：e0probe vars / geomseq / geom / parts。

## 五、已知限制（都卡在 eluna 层）

| 限制 | 证据 | 下一步 |
|---|---|---|
| 自动眨眼不触发 | 60 帧 x 10 tick 序列里 UV 变化 = 0；blink_enabled 默认 1、逻辑存在 | 给 evaluate_eye_control 打点，看 blink_timer 是否真的在减 |
| runtime 步进在 Android 上不推动场景 | 桌面 60 帧 11.21 px / 设备 40 帧 0.04 px；reuse=22 fresh=2 证明复用成立 | 对比两个 target 的 eluna 编译特性，或在 progress_ticks 内部打点 |
| 待机时间线本身位移极小 | 三条采样路径（序列/逐帧 timeline/schema+ticks）设备端都 ≈0 | 同上；当前用变量驱动绕开 |

## 六、当前参数（可直接调）

待机 16 帧，一个正弦周期：
head_UD = 8.0*sin(ph), head_LR = 3.5*sin(2ph), body_UD = 7.5 + 2.0*sin(ph+0.6)
hair_LR = 6.0*sin(ph-0.9), hair_UD = 3.0*sin(ph-1.2)   （相位滞后 = 惯性）

反应 6 帧（k: 1→0 衰减）：被吓到 head_UD = -13k / hair_LR = 9k；害羞 head_UD = 6k / head_LR = -7k。

合成层（舞台像素）：body dy=0.30*bob，head dy=0.60*bob，head dx=0.40*sway，倾角=0.004*sway。