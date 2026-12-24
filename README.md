# 《可塑性记忆》Android 原生移植

把 PC 原版《Plastic Memories アイラの部屋》的剧本、E-mote 角色、界面**原样**跑在 Android 上。
包名 `com.plamemo.player`。

## 当前状态

- 应用代码 **EX652**（`main`）+ 工作分支 **`feat/flat-emote-runtime`**（房间扁平 native 运行时，S3-2b 半闭/房间合成/15 套静态/18e 最小实时通过，性能待优化，未合并）
- EX652 基线包：`pm-player-full-EX652.apk`（全量 debug，**1,617,544,678 B**，MD5 `CB3EB707B0C4152E60CC1537F3F02E5E`）
- 工作分支最新构建：`app-debug.apk`（lite debug，**439,982,456 B**，MD5 `A7E37C3AF3629CB97365E646A114260B`；S3-2b 18e 用，未发布）
- 验收：EX652 基线 `accept_skinship` **7/7 PASS**、`verify_title_p1` **10/10 PASS**、crash 空；预加载版 accept 7/7；S3-1 半闭眼 0.30–0.50；S3-2a flatroom ab 整帧 0.199、aa 0.767；15 套静态全出图；S3-2b 18e：C00 5/5 逐字节回归、flatroom 静态逐字节、live tick=frame 且与 flatview 同 tick 对齐；**性能未达标**（SwiftShader ≈208ms/帧，eval 65–124/geom 67–125/mask+draw 194–544ms），优化中；分支全量包未重建，未重跑 7/7/10/10
- 最近完成：房间扁平运行时 **S3-2b**（18e 最小实时增量 `roomLive`：begin/stepOne/evaluateScene，C00 逐字节回归、live tick 对齐，提交 `5229f2c`；性能优化中）；S3-1/S3-2a（`1365548`）；S2.3 眨眼/type0（`025d23f`）；S2.2 物理（`3c4cfce`）；S2.1 时间线/差分/mesh（`3af8669`）；S1 首帧（`e8cb336`）；帧率 60% 阈值/充电广播/温控；换装过渡 5.34s→3.40s；多 player 预加载兜底 0.655s；扁平包无损打包（15 套 7.77MB）与 native 加载探针（单套 197ms）；白鹭版只读审查与后续任务登记

**完整进度 → [docs/进度.md](docs/进度.md)**（模块完成度 / 最近完成 / 已知差距）

> 提交与文档规则见 [docs/规则.md](docs/规则.md)。

## 发布

- **v0.1 全量包**（2026-12-24）：[GitHub Releases v0.1](https://github.com/ryangoodgood/PlasticMemoryGamePortingAndroid/releases/tag/v0.1)
  - `pm-player-full-v0.1.apk`：全量 release，**1,612,660,105 B**，MD5 `D2D2D261DF2A45C7103520F774DD02BF`
  - 基于 EX651；含全部 20 个影片与完整语音/音效；release 变体使用本地调试签名，可直接覆盖同签名测试包

## 特点

- **双轨渲染**：角色 = 官方 E-mote 3.9（WebGL/wasm，透明 WebView）；背景/界面/文字 = 原生 GLES + overlay Canvas
- 舞台固定 **960×544**（PC 逻辑尺寸），按设备分辨率等比缩放
- 数据驱动：motion / 剧本 / 存档格式尽量与 PC 原版一致，**PC 存档可读可写**

## 模块

| 模块 | 状态 |
|---|---|
| ADV 主线（文本/选项/语音/快进/自动） | ✅ 可玩 |
| 标题界面 | ✅ |
| 系统菜单 / CONFIG / HELP | ✅ |
| SAVE / LOAD / QUICK | ✅ |
| 弹窗（YESNO / NOTIFY） | ✅ |
| EXTRA（ALBUM / MOVIE / MEMORY / DIARY） | 🟡 |
| skinship（アイラの部屋） | 🟡 官方 WebGL 可用 + 多 player 预载 0.655s；扁平 native S3-2b：半闭/房间合成/15 套静态/18e 最小实时通过；A/B/C 档控制、性能（60fps）、触摸/相机、换装、7/7+10/10 未完成 |
| 日程选择（日历 / 六边形地图） | ✅ |
| 音频 | 🟡 |
| 存档兼容 | ✅ |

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
