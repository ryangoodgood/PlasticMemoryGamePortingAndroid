# 《可塑性记忆》Android 原生移植

把 PC 原版《Plastic Memories アイラの部屋》的剧本、E-mote 角色与界面原样跑在 Android 上。包名 `com.plamemo.player`。

## 当前状态

- 应用代码 **EX693 · v0.2**（`main` = 扁平 native 运行时，PC 口径；旧 WebGL/双轨版在 `webgl` 分支）。
- 最新全量发布包：**`pm-player-full-v0.2.apk`**（1,817,706,697 B，MD5 `F01372DA5E5C9918AAF478A7613A05C3`）；平板已装且 base.apk MD5 匹配，`accept_skinship` flat 7/7 PASS、crash 0、recents 干净。
- 进度、验证证据与已知差距见 **[docs/进度.md](docs/进度.md)**；文档索引见 **[docs/README.md](docs/README.md)**。
- 发布标签：**`v0.2`**（EX693，2026-12-31）；历史 `v0.1`（EX651，旧 WebGL 基线，2026-12-24）。

## 模块状态

| 模块 | 状态 |
|---|---|
| ADV 主线（文本/选项/语音/快进/自动） | 🐞 有 bug 未修复 |
| 标题界面 | ✅ |
| 系统菜单 / CONFIG / HELP | ⬜ 未检查 |
| SAVE / LOAD / QUICK | ✅ |
| 弹窗（YESNO / NOTIFY） | ✅ |
| EXTRA（ALBUM / MOVIE / MEMORY / DIARY） | 🟡 |
| skinship（アイラの部屋） | 🟡 已重构（扁平 native 运行时，v0.2；继续对齐 PC） |
| 日程选择（日历 / 六边形地图） | 🐞 有 bug 未修复 |
| 音频 | ✅ |
| 存档兼容（PC 存档可读可写） | ✅ |

> 状态口径为 2026-12-31（v0.2 / EX693；ADV 主线与日程仍已知有 bug、系统菜单未检查，按用户反馈保留）；EX668–EX693 的修复、PC 对齐与实测记录见 [docs/进度.md](docs/进度.md)。

## 特点

- **扁平 native 运行时**：房间/角色/背景/界面走原生 GLES + overlay Canvas，失败时可回退 WebView（`--ei flatroom 0`）。
- 舞台固定 **960×544**（PC 逻辑尺寸），按设备分辨率等比缩放。
- 数据驱动：motion / 剧本 / 存档格式与 PC 原版对齐，PC 存档互读。

## 目录

| 路径 | 内容 |
|---|---|
| `transplant/Android/` | Android 工程（`src/` Gradle、`assets*` 素材、`eluna-jni/` Rust JNI） |
| `docs/` | [进度.md](docs/进度.md)（当前进度/验证/差距）+ [规则.md](docs/规则.md)（提交/文档/脱敏）+ [README.md](docs/README.md)（索引） |
| `work/` | 构建/校验脚本与工作区（gitignore）；`work/script_src/` = PC 脚本原码 |
| `game/` `sound/` `voice/` 等 | PC 原版解包素材与中间产物（只读，gitignore） |
| `_archive/` | 历史产物（旧 APK/旧截图/探针；gitignore） |
| `pm-player-full-v0.2.apk` | 当前全量发布包（v0.2，EX693；另有 v0.1 发布包） |

> 施工记录、审查报告、PC 对齐/计划等过程文档不入库，放本机 `../文档-内部/`（见 [docs/README.md](docs/README.md)）。构建/验收脚本在本机 `transplant/Android/tools/`、`work/`（gitignore）。

## 构建与验收

```powershell
$env:JAVA_HOME='<JDK 路径>'
$env:GRADLE_USER_HOME='<工作区>\transplant/_r26ev/gradle-home'
$env:TEMP='<工作区>\transplant/.tmp-gradle'; $env:TMP=$env:TEMP
Set-Location '<工作区>\transplant\Android\src'
.\gradlew.bat assembleDebug -Plite=1 --console=plain --offline   # 全量：assembleRelease
```

- 切 lite / 全量前删 `app/build/intermediates/assets*`，否则不会重新合并素材。
- 装机核对：本地 APK MD5 = 设备 base.apk MD5；`logcat -s Plamemo` 有 banner；crash buffer 为空。
- 验收：`accept_skinship.ps1`（flat 7/7）、`verify_title_p1.ps1`（10/10，含包身份）。

---

`Plastic Memories` 原作版权归原厂所有；本仓库仅为个人移植/研究用途。
