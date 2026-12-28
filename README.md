# 《可塑性记忆》Android 原生移植

把 PC 原版《Plastic Memories アイラの部屋》的剧本、E-mote 角色、界面**原样**跑在 Android 上。
包名 `com.plamemo.player`。

## 当前状态

- 应用代码 **EX666**（**`main`** = 扁平 native 运行时，**PC 口径**；2026-12-27 由 `feat/flat-emote-runtime` 改名；原 `main` `8d3e023` 改名 **`webgl`** 分支保留官方 WebGL/双轨旧版；2026-12-28 临时包 `temp/pc-align` 已并入 `main`）（房间扁平 native 运行时 S3-2e..j：18b A/B/C 档控制、18d 触摸/拖拽/相机/星屑/台词/换装 15 套、默认 webdefer/release 默认 flatroom、回退；S3-2k/l 修双指缩放/换装缓动/帘子时长/退出长按；S3-2m 补 flat 口型 face_talk + 帘子 SE；S3-2n（EX656）flat 台词内联 @m/@d/@o；S3-2o/p（EX658）P0 星屑并发崩溃 + 软复位 + 口型；S3-2q（EX659）软复位收尾 + 口型自 mesh；S3-2r（EX660）默认进房 C 档 / 退出无残留 / 换装首帧连续 / 手臂跳变；S3-2s（EX661）长按退出松手 UP 落回 ISLA 徽章导致又进房（roomTouchActive+swallowUp）；S3-2t（EX662）扁平数据向 PC/WebGL 对齐（换装帘 hold 180→100；endReact tag diff 11t 淡出→立即停=WebGL；三者差异表见 docs）；S3-2t（EX662）数据向 PC/WebGL 对齐；**S3-2u（EX663）PC 口径并入 main**：fromAdv 档位=存档档、长按退出 1717+217=1934、换装缓动 667、换装帘 PC mask/碎片（单行前沿、show→切套→hide）、确认圆圈换套后消失、endReact PC 语义（只停最新 diff/无 @d 时 loop 重启/旧 main 不回弹）、待机轮换 PC 口径（初始随机、5 池 3 抽/refill 排除 prev、init 可重复、fuki/tier/换装立即新随机、面板冻结）、tag 同 label 不重播、diff 500 淡入；存档与 PC 兼容可互读（非逐字节一致）；**EX664（S3-2v）temp/pc-align-2 并入 main**：fromAdv 禁点脸/摸头+日历/隐藏好感条、无存档兜底 0、configDefaults 51+autoSpeed 0.4f、ring 103f、面板 16f 排程、门控仅帘子、tag prune、B2/B3 存档改进（已知差距见 docs/PC_ALIGN §十三）；**EX665（S3-2w）EX665 批次并入 main**：flick 拉伸绑人物长按/拖（背景仍相机）、微动默认关、触摸状态机（modeFix/30f/40f/释守卫）、FxRuntime 官方粒子（touch/swipe/release）、口型帧计数+0 必发/face_mouth 层、帘子 hide-done resume、真实 ADV 入口、@d40/多 diff 实证；**EX666（S3-2x）EX665 性能修正 + 平板验证**：flick 衰减归零/停止空闲 7-diff 评估与日志刷屏、FxRuntime 同龄粒子 parts 缓存、FX 绘制复用 Rect/RectF；平板（BAH3-W59）装 EX666 全量：accept flat 7/7、-Suits 15/15、60fps（idle/touch/drag avg 15ms p95 18–19 over32=0）、MD5 匹配；**EX666 全量 release 包已出**，未发布（未打新 release tag））
- 旧 WebGL 主线基线包（`webgl` 分支 / EX652）：`pm-player-full-EX652.apk`（全量 debug，**1,617,544,678 B**，MD5 `CB3EB707B0C4152E60CC1537F3F02E5E`）
- 最新构建（main / EX666）：**pm-player-full-EX666.apk**（全量 release，**1,621,389,942 B**，MD5 9411676C0A62779267D353F9D713EEAD；含 EX665 + 性能修正；平板 BAH3-W59 已装且设备 MD5 匹配、accept flat 7/7、-Suits 15/15、60fps；emulator full clean 58.8fps；debug lite 441,230,689 B / BC459A4BB6FCA49E49E8A012FD09F6A2）；EX665 1,621,389,569 B / 5F417D23…；EX664 1,621,363,505 B / 25607BC2…；EX663 1,621,361,350 B / 7FABE1D5…；EX662 1,621,351,519 B / 3FE2FD82…；EX656 1,621,347,840 B / A2A18BA1…（已验收）
- 验收（EX656 全量 release，平板 2000×1200 已验；EX658–EX661 平板复验待补；EX661 已装平板待用户验收）：默认（flat+webdefer）`accept_skinship` **7/7 PASS**、`-Suits` **15/15 PASS**；legacy `--ei flatroom 0` **7/7 PASS**；`verify_title_p1` **10/10 PASS**（含包身份）；crash 空。固定 pose 帧率：C00 **59.8–60.0fps** / A01 59.6 / B01 58.6，p95 17–20ms，over32 0–1/256；房间 PSS **224MB**（webdefer 不建 WebView；双轨 570MB+WebView 277MB）；启动 flat ready 1.76–1.87s。18b 图像 A00/B00≤0.52、C01≤0.76、A01 t10 .84/t20 1.70/t32–40 1.47–1.57/t121 .74（t16 3.52 异常与全 tick 慢振荡记录）；C00 final 6 帧 t0 EB7558B78323/t41 9DEACC0DE24A/t117 20E0928ED334/t121 733CBA734376/t121n F0468C013687/t181 38AF8D4BE2D2（t181 max11/>8 3px/>24 0，gate 调 max≤12/>8≤5）；15 套静态/房间全覆盖；官方回退（flatroom 0 / zz / webfail）通过；S3-2k/l：pinchtest 真实双指 zoom 1.0→1.276、换装 650ms 缓动（cam ease 1.276→1.0 + frame ease -135.4）、帘子落满 330+保持 180 再收 350（~0.86s）、长按退出 1800ms→title（短按取消）；S3-2m：口型 `flatroom: talk` 值=skinship_mouth CSV（fuki 结束 mouth close）、legacy/zz 仍 setVar、帘子 `se: curtain @flat curtain hide` 同 legacy；S3-2n：台词内联 @m/@d/@o 已落 flat（pmch_001 → 表情_ショック(main)/のけぞりR00(diff)/motion_哀00(main)/motion_哀01(main)；pme_002 old7→motion_喜00(main)；结束 tags reset→standby wait(fuki end)）；S3-2o：P0 星屑 CME 修复（skinFxLock；emulator 24 次混合 stress crash=0）；S3-2p/2q：软复位 + 口型自 mesh；S3-2r/2s（EX660/EX661）：默认进房 C 档、退出 overlay 清干净、换装首帧折入 drag、手臂跳（fadingDiffs 保留/loop 不重启）、长按退出松手 UP 吞掉（roomTouchActive+swallowUp；长按 2800/R 面板退出后无 title hit/isla/openSkinship/timelines main；短按 700 取消仍在房；正常点 ISLA 进房）；emulator accept flat 7/7；**EX661 已装平板（2026-12-27 22:32，base MD5 一致）待用户验收；EX660/EX661 平板 accept/verify 未跑**；未实测 am @o7/@d40 loop/多 diff 重叠、手臂/口型 legacy 逐帧对照
- 最近完成：房间扁平运行时 **S3-2p**（EX658：软复位+口型三档，`12908c3`；EX657 P0 星屑 CME `5322211`）；S3-2n（EX656：flat 台词 @m/@d/@o 表情/差分/动作，`0314fce`）；S3-2m（EX655：flat 口型 face_talk + 帘子 SE，`cb943f3`）；S3-2l（Round7：帘子落满+保持、GL 长按退出，`7efa996`）；S3-2k（Round6：共享 ScaleGestureDetector/GL pinch、换装缓动解耦，`5db8c47`）；S3-2j（Round5：默认 webdefer+release 默认 flatroom+overlay 解耦+fuki offset，提交 `89f831f`）；S3-2i 18d-3（`734dfbe`/`fd9715b`）；S3-2h 18d-2b（`1f04ebb`）；S3-2g 18d-2a（`b13cbc3`）；S3-2f 18d-1（`e8c2e07`）；S3-2e 18b+scale_x（`543a4d3`/`fbbc322`）；S3-2d 18e-opt P1（`f69cdc7`）；S3-2c 18e-opt 第一版（`a4b1cce`）；S3-2b 18e 最小增量（`5229f2c`）；S3-1/S3-2a（`1365548`）；S2.3 眨眼/type0（`025d23f`）；S2.2 物理（`3c4cfce`）；S2.1 时间线/差分/mesh（`3af8669`）；S1 首帧（`e8cb336`）；帧率 60% 阈值/充电广播/温控；换装过渡 5.34s→3.40s；多 player 预加载兜底 0.655s；扁平包无损打包（15 套 7.77MB）与 native 加载探针（单套 197ms）；白鹭版只读审查与后续任务登记

**完整进度 → [docs/进度.md](docs/进度.md)**（模块完成度 / 最近完成 / 已知差距）

> 提交与文档规则见 [docs/规则.md](docs/规则.md)。

## 发布

- **v0.1 全量包**（2026-12-24）：[GitHub Releases v0.1](https://github.com/ryangoodgood/PlasticMemoryGamePortingAndroid/releases/tag/v0.1)
  - `pm-player-full-v0.1.apk`：全量 release，**1,612,660,105 B**，MD5 `D2D2D261DF2A45C7103520F774DD02BF`
  - 基于 EX651（旧 WebGL 主线，现 `webgl` 分支）；含全部 20 个影片与完整语音/音效；release 变体使用本地调试签名，可直接覆盖同签名测试包；`main` 扁平运行时尚未打新 release tag

## 特点

- **双轨渲染**：`main` 默认 = 扁平 native 运行时（flatroom + webdefer，角色/背景/界面均原生 GLES + overlay Canvas；失败/`flatroom 0` 可回退 WebView）；`webgl` 分支 = 官方 E-mote 3.9（WebGL/wasm，透明 WebView）+ 原生 GLES 背景/界面
- 舞台固定 **960×544**（PC 逻辑尺寸），按设备分辨率等比缩放
- 数据驱动：motion / 剧本 / 存档格式尽量与 PC 原版一致，**PC 存档可读可写**

## 模块

| 模块 | 状态 |
|---|---|
| ADV 主线（文本/选项/语音/快进/自动） | 🐞 有 bug 未修复 |
| 标题界面 | ✅ |
| 系统菜单 / CONFIG / HELP | ⬜ 未检查 |
| SAVE / LOAD / QUICK | ✅ |
| 弹窗（YESNO / NOTIFY） | ✅ |
| EXTRA（ALBUM / MOVIE / MEMORY / DIARY） | 🟡 |
| skinship（アイラの部屋） | 🚧 正在重构 |
| 日程选择（日历 / 六边形地图） | 🐞 有 bug 未修复 |
| 音频 | 🟡 |
| 存档兼容 | ✅ |

> 状态口径（2026-12-27 用户确认）：**ADV 主线**、**日程选择** = **有 bug 未修复**；**系统菜单 / CONFIG / HELP** = **未检查**；**skinship** = **正在重构**。
> 分支：**`main`** = 扁平 native 运行时（原 `feat/flat-emote-runtime`）；**`webgl`** = 官方 WebGL / 双轨旧版（原 `main`，`8d3e023`）。历史进度里出现的 `feat/flat-emote-runtime` 均指现 `main`。
> PC / WebGL / flat 差异（EX662 时点）见 [docs/PC_WEBGL_FLAT_ALIGN.md](docs/PC_WEBGL_FLAT_ALIGN.md)；EX663 起 `main` 扁平为 PC 口径，PC 对齐记录/残余差异见 [docs/PC_ALIGN.md](docs/PC_ALIGN.md)，待办见 [docs/短期计划.md](docs/短期计划.md)。

## 目录

| 路径 | 内容 |
|---|---|
| `transplant/Android/` | **Android 工程**（`src/` Gradle 工程，`assets*` 素材，`eluna-jni/` Rust JNI） |
| `transplant/Android/tools/` | 构建 / 校验 / 烘焙脚本（**本机保留，gitignore，不入库**） |
| `docs/` | [进度.md](docs/进度.md)（当前进度）+ [README.md](docs/README.md)（索引） |
| `work/` | 构建/校验脚本与工作区（gitignore）；`work/script_src/` = PC 脚本原码（语义依据） |
| `game/` `sound/` `voice/` `test/` `out/` | PC 原版解包素材与中间产物（只读，gitignore） |
| `_shots/` `_archive/` `_tools/` | 验收截图证据 / 历史产物 / 外部工具（gitignore） |
| `Plastic Memories.exe` | PC 原版 exe（反汇编审计用） |

> 独立子项目（小屋网页版 hifi、剧本编辑器 GUI、PC 工具）与过程文档已移出本仓库；构建/校验脚本（`transplant/Android/tools/`、`work/`）与本地 SDK 配置（`local.properties`）仅保留在本机，不随仓库提交。

## 构建（lite 调试包）

```powershell
$env:JAVA_HOME='<JDK 路径>'
$env:GRADLE_USER_HOME='<工作区>\transplant/_r26ev/gradle-home'
$env:TEMP='<工作区>\transplant/.tmp-gradle'; $env:TMP=$env:TEMP
Set-Location '<工作区>\transplant\Android\src'
.\.\gradlew.bat assembleDebug -Plite=1 --console=plain --offline
```

- **切 lite / 全量之前必须删** `app/build/intermediates/assets*`，否则不会重新合并素材。
- 装机三件套：本地 APK MD5 = 设备 `base.apk` MD5、`logcat -s Plamemo` 看到 banner、crash buffer 为空。
- 验收脚本：`transplant/Android/tools/accept_skinship.ps1`、`verify_title_p1.ps1`（本机文件，不入库）。

---

`Plastic Memories` 原作版权归原厂所有；本仓库仅为个人移植/研究用途。
