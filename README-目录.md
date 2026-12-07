# 目录说明（2026-11-29 整理）

> 一句话：**根目录只留"还在用的"，历史产物一律进 `_archive/`**。
> 构建命令、验收脚本、文档规范见 [docs/README.md](docs/README.md)。

## 一、根目录（长期保留）

| 路径 | 是什么 | 备注 |
|---|---|---|
| `transplant/Android/` | Android 工程（`src/` 是 Gradle 工程，`assets*` 是素材） | 出包看 `docs/README.md` §0 |
| `hifi/` | **小屋（アイラの部屋）网页版/HiFi**：`index.html` + `serve.js` + `build_single.js`（单文件打包，15 套内嵌）；`webgl/` 软链到 `transplant/Android/assets_eluna/webgl`（不占双份空间） | `node hifi/serve.js 8080` → http://127.0.0.1:8080/ ；说明见 `hifi/README.md` |
| `GUI/` | **剧本编辑器（GUI 子项目）**：`剧本编辑器.html` + `资源/` + `备份/` + `doc/` | 编辑器文档 = `GUI/doc/编辑器.md` |
| `docs/` | 文档，**共 17 篇**（进度总览 417 条） —— `必读/`（2 篇，先读）、`参考/`（6 篇技术细节）、`历史/`（7 篇过程）；独立子项目文档在各自目录 | 入口 = `docs/README.md`；改动后跑 `node work/_docpipe2.js` + `_doclink.js` |
| `工作记录.md` | 逐轮施工日志（最新 **819**） | 每轮追加一行 |
| `work/` | 构建/校验脚本与历史工作区（gitignore） | `work/script_src` = PC 脚本原码；`work/_archive` = 旧证据 |
| `_shots/` | 本轮及近几轮的证据截图（按 EX 号分目录） | 文档里引用的图都在这里 |
| `Plastic Memories.exe` | PC 原版 exe（反汇编/审计用） | 审计报告都引它，别删 |
| `transplant/_r26ev/gradle-home` | Gradle 依赖缓存（18 GB，构建必需） | 换机器要重建 |
| `_tools/` | 外部工具（FreeMote、ghidra 等） | |

## 二、游戏原始素材（只读，不要动）

`game/`、`GUI/`、`sound/`、`voice/`、`口型成果/`、`口型条目/`、`口型音频源/`、`字体(font)/`、`test/`、`out/`
—— PC 版解包出来的素材与中间产物，`transplant/Android/assets*` 是从这里挑出来打包的。

## 三、`_archive/`（历史产物，可按需整目录删除）

| 子目录 | 内容 | 体积 |
|---|---|---|
| `_archive/apks/` | 旧的全量包 EX396/473/475/476/477、lite EX395 | ~9 GB |
| `_archive/shots/` | 根目录与 `work/` 下的旧证据截图（`_ex47_shots`、`_ex51`…`_ex53`、`_chk*` 等） | ~4 GB |
| `_archive/probes/` | 根目录散落的解包产物（`voice_body.bin`、`merge1.psb`、`_keyscan.py`…） | ~0.5 GB |
| `_archive/notes/` | 历史笔记（病毒排查报告等） | 小 |
| `_archive/junk/` | 误建的 `%SystemDrive%` 目录（Windows 缓存碎片） | 1 MB |

**可以放心删**：`_archive/apks/`（源码能重建、git 有 tag）、`_archive/shots/`（旧截图，文档里引用的是 `_shots/` 下的）。

## 四、可清理的临时物（删了会自动重建）

| 路径 | 说明 |
|---|---|
| `transplant/.tmp-gradle/` | 构建时 `TEMP/TMP` 指向这里（约 0.8 GB） |
| `transplant/Android/src/app/build/` | 构建产物（下次 `assembleDebug` 重建） |
| `transplant/Android/src/.gradle/`、`transplant/Android/src/.kotlin/` | 编译会话缓存 |

## 五、`work/` 里还剩什么（按用途）

| 目录 | 用途 |
|---|---|
| `script_src/` | PC 版 Squirrel 脚本原码（`override.nut` / `envplayer.nut` / `savesystem.nut`…），审计的唯一依据 |
| `_archive/shots/`、`_archive/probes/` | 旧证据与探针输出（本轮整理时集中到这里） |
| `freemote/`、`nutcracker/`、`ghidra/`、`psv_sysse/` | 解包/反编译工具与配置 |
| `rt1/`、`merge_full/`、`ems*/`、`decomp/` | 素材解包工作区（大，别删，重建很慢） |
| `lips*/`、`scenario_*`、`scn_test/`、`tcctest/` | 口型/剧本的中间成果 |
| `_accept/` | 验收脚本的临时输出 |

## 六、收尾检查（整理后已验证）

- `node work/_docpipe2.js` → 0 个 `!!`
- `node work/_doclink.js` → 可解析 384 个链接、坏链 **0**
- 文档里指向旧证据目录的 61 处路径已改成 `_archive/...`（15 个文件）
## 七、本次整理的台账（2026-11-29）

| 动作 | 数量 | 说明 |
|---|---|---|
| 旧 APK → `_archive/apks/` | 6 个 | EX396/473/475/476/477 全量 + lite EX395（约 8.7 GB） |
| 旧证据/探针目录 → `work/_archive/` | 43 个 | 23 个 `_ex*_shots` + 20 个 `_cap*`/`_dyn`/`_e0`/`_cfgfix`… |
| 旧单轮脚本 → `work/_archive/probes/` | 168 个 | `_exNN_*.py/js/ps1`、`_e0cmp.py`、`_pcfx/` |
| 根目录散落产物 → `_archive/probes/` | 9 个 | `voice_body.bin`、`merge1.psb`、`_keyscan.py`… |
| 误建目录 → `_archive/junk/` | 1 个 | `%SystemDrive%`（Windows 缓存碎片） |
| 有价值小文件 → `docs/历史/notes/` | 3 处 | 病毒排查报告、`ex51-psv音效/`、卡牌切换待办 |
| 删除 | 1 个 | `transplant/.tmp-gradle/`（844 MB，构建时自动重建） |
| 文档路径同步 | 61 处 / 15 文件 | 指向 `work/_ex*_shots` 等旧路径 → `_archive/...` |
| 脚本路径同步 | 11 处 / 10 脚本 | `work/` 下仍保留的旧脚本 |

**根目录条目**：整理前 **51** 个 → 现在 **26** 个（21 目录 + 5 文件：`Android` `docs` `work` `_shots` `_archive` `transplant/_r26ev` `transplant/_avd` `_tools` `game` `GUI` `sound` `voice` `test` `out` `tools` `口型*` `字体(font)` `.git` `.dsh` … + `README-目录.md` `.gitignore` `工作记录.md` `Plastic Memories.exe`）。**2026-12-07 注**：`Android/`、`_r26ev/`、全量包等已迁入 `transplant/`（EX560/EX573），全量包在 `transplant/pm-player-full-EX537.apk`。
**可再释放**：`_archive/`（8.7 GB）、`transplant/_avd/`（14 GB，只用于模拟器）、`_shots/` 里 EX500 以前的轮次（~1 GB）。
