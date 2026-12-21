# 《可塑性记忆》Android 原生移植

把 PC 原版《Plastic Memories アイラの部屋》的剧本、E-mote 角色、界面**原样**跑在 Android 上。
包名 `com.plamemo.player`。

> 只想上手做事：读本页 5 分钟 → 再读 [docs/必读/00-项目必读.md](docs/必读/00-项目必读.md)（**三条铁律** + 出包/装机/验收命令）。
> 完整目录说明：[README-目录.md](README-目录.md)。

## 当前状态（2026-12-21）

| 项 | 值 |
|---|---|
| 最新包 | `pm-player-lite-EX651.apk`（lite debug，**430,900,814 B**，MD5 `5D557676A2DA007B1BEC1E7EA3AB3423`，banner `build EX651 dialog-close-first`） |
| 基线代码 | 应用代码 **EX651**（已提交）；文档基准见 [docs/必读/00-项目必读.md](docs/必读/00-项目必读.md) |
| 最近完成 | **日程选择模块**（日历 → 六边形地图 → 确认 → 剧本），含：日历 23 天/今日标记/过去天气泡、点 today 先移焦点再进图（PC `decideCalender` 语义）、不可选节点 `シナリオ選択不可/ng` 弹窗、确认框收完再切场（对齐 PC 阻塞式 `confirm()`）、日历气泡位置/颜色对齐 PC（灰字 `0xFF818181`）、**拖拽 60fps**（空闲 59.7 / 拖拽 59.8 fps，avg 10–14ms，over32=0） |
| 设备 | `设备A`（华为 平板 BAH3-W59，2000×1200，Android 10） |
| 验收 | `accept_skinship` **7/7 PASS**、`verify_title_p1` **10/10 PASS**、crash 空（EX647/EX651 轮双验收） |

## 目录

| 路径 | 内容 |
|---|---|
| `transplant/Android/` | **Android 工程**（`src/` Gradle 工程，`assets*` 素材，`eluna-jni/` Rust JNI，E-mote 渲染） |
| `docs/` | 文档（必读 2 篇 / 参考 6 篇 / 历史 8 篇）→ 入口 [docs/README.md](docs/README.md) |
| `work/` | 构建/校验脚本与历史工作区（gitignore）；`work/script_src/` = **PC 脚本原码（唯一语义依据）** |
| `_shots/` | 验收截图证据（按 EX 号分目录） |
| `game/` `sound/` `voice/` `test/` `out/` `口型*/` `字体(font)/` | PC 原版解包素材与中间产物（只读，gitignore） |
| `_archive/` | 历史产物（旧 APK / 旧截图 / 探针输出），可按需删 |
| `_tools/` | 外部工具（FreeMote、ghidra 等） |
| `Plastic Memories.exe` | PC 原版 exe（反汇编 / 审计用） |
| `工作记录.md` | 逐轮施工日志 |

> **已移出仓库的独立子项目**：`hifi/`（小屋网页版）、`GUI/`（剧本编辑器）、`tools/`（PC 侧工具）
> → 现位于与仓库同级的 `../其他项目/`（`<工作区>\其他项目`）。文档里对它们的引用已改为纯文本说明，不再有失效链接。

## 构建（lite 调试包）

```powershell
$env:JAVA_HOME='D:\Android Studio\jbr'
$env:GRADLE_USER_HOME='<工作区>\transplant/_r26ev/gradle-home'
$env:TEMP='<工作区>\transplant/.tmp-gradle'; $env:TMP=$env:TEMP
Set-Location '<工作区>\transplant\Android\src'
.\.\gradlew.bat assembleDebug -Plite=1 --console=plain --offline
```

- **切 lite / 全量之前必须删** `app/build/intermediates/assets*`，否则不会重新合并素材。
- 装机三件套：本地 APK MD5 = 设备 `base.apk` MD5、`logcat -s Plamemo` 看到 banner、crash buffer 为空。
- 验收：`transplant/Android/tools/accept_skinship.ps1 -Adb <adb>`、`transplant/Android/tools/verify_title_p1.ps1 -Adb <adb> -ExpectMd5 <MD5>`。
- 更多（release 出包、调试开关、看日志/取证）：[docs/必读/00-项目必读.md](docs/必读/00-项目必读.md)。

## 文档

- [docs/README.md](docs/README.md) — 文档总目录
- [docs/必读/00-项目必读.md](docs/必读/00-项目必读.md) — **先读这个**：项目是什么、当前基准、出包验收命令、三条铁律
- [docs/必读/01-现状与差距.md](docs/必读/01-现状与差距.md) — 完成度、P0、与 PC 的差距
- [docs/参考/](docs/参考/) — 引擎/剧本/存档/界面/对照审计等技术细节
- [docs/历史/](docs/历史/) — 过程留档
- [工作记录.md](工作记录.md) — 逐轮施工日志

---

`Plastic Memories` 原作版权归原厂所有；本仓库仅为个人移植/研究用途。
