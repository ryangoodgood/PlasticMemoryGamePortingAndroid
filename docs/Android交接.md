# Android 原生播放器 · 交接文档

> 一页说明：**现在能做什么、怎么跑、哪里是坑、还差什么**。
> 文档分工：本页=工程交接 · `docs/开始流程现状.md`=开始流程权威现状 · `docs/README.md`=文档索引 · `工作记录.md`=逐轮日志（1–184）。
> 生成于 2026-10-18（第 25 轮），2026-10-20 增补开始流程复刻；APK 1,158 MB / bake 8.58 MB。

## 一、一句话现状

> **2026-10-20 起，开始界面的渲染方式换了**：不再用离线烘焙的静态部件表，而是**运行时直接解释原始 `pm_*.psb.m.json`**（`MotionDoc.kt` + 无损 PNG 图集）。验收口径也升级成 **1:1 逐像素**（`work/verify_start.py`）：
>
> | 画面 | MAE / 255 |
> |---|---|
> | 主菜单（光标停 CONFIG，与原版同状态） | **0.779** |
> | 主菜单（光标停 NEW GAME） | 1.895 |
> | 标题卡（摩天轮相位 0） | **2.350** |
>
> 复跑：`python work/verify_start.py`（内部会 `wm size 960x670` 让 Surface 正好 960×544，跑完复原）。

《可塑性记忆》PC 版的**原生（Kotlin + GLES2）播放器**已经能完整播放：716 场景 / 23,082 行台词，
背景（多层）、立绘（差分脸、flipx、淡入淡出、小幅移动）、CG、情绪符号（含旋转）、消息窗（367 ms 淡入 + 名字板 83 ms）、
整帧转场（含灰度遮罩与 blacktrans）、语音 / BGM / SE（ATRAC9 直解）、逐行自动存档 + 3 个手动槽位 + 缩略图、
**PC 版开始流程的原生复刻**（启动弹窗 → PM_boot 影片 → 标题卡「Press START」→ 主菜单 → EXTRA 面板 → CG/音楽/影片/回想，见 `docs/开始流程现状.md`）、
图鉴（CG 184 / BGM 52 / 影片 20 / 日记 69）、回想（含语音重播）、**PC 存档导入（位置 + 已读/解锁/日程）**。

## 二、目录地图

| 路径 | 是什么 | 备注 |
|---|---|---|
| `Android/src` | **Android Studio 打开的就是这里**（`app` 模块） | `assets` 在工程外，由 `app/build.gradle` 指过去 |
| `Android/assets` | 烘焙产物 + 素材（8.6 GB 级） | `script/*.json` 每场景一个；`emo.json` / `unlocks.json` / `filelist.json` / `schedule.json` / `resume.json` |
| `Android/logic` | 编辑器同源的 JS（`stage.js` / `flow.js`） | **烘焙和探针都用它**，不要在 Node 里手搓解析 |
| `Android/tools` | 烘焙 / 校验 / 转换 / 回归脚本 | 见 §四 |
| `Android/app/src/main/java/com/plamemo/player` | `MainActivity`（流程+音频+存档）、`StageRenderer`（GL）、`GalleryActivity`、`Flow`、`AudioPlayer`、`Atrac9` | |
| `GUI/资源` | 反编译出来的剧本 / 配置 / 图（只读，别改） | 剧本源：`scenario/*.scn.m.json` |
| `docs` | 逆向与移植文档 | `现状总览.md` 是总入口 |

## 三、构建与运行

```powershell
$env:JAVA_HOME='D:\Android Studio\jbr'      # Java 25
cd Android\src
.\gradlew.bat :app:assembleDebug --console=plain --offline
# 产物：Android/src/app/build/outputs/apk/debug/app-debug.apk（约 1.16 GB，3 ABI）
```

装到模拟器（`emulator-5554`，x86_64，Android 17，1080×2400）：

```powershell
$adb='<用户目录>\AppData\Local\Android\Sdk\platform-tools\adb.exe'
& $adb install -r Android\src\app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n com.plamemo.player/.MainActivity
```

**调试跳转**（都走 `am start` 的 extras；带这些 extras 会自动跳过标题界面）：

| extra | 作用 |
|---|---|
| `--es scn pm01_07.txt --es lbl start --ei li 15` | 跳到某场景某行（`lbl` 不要带 `*`） |
| `--es scene "pm01_07.txt\|*start" --ei li 15` | 同上，一次给完整键（注意 shell 的 `\|`） |
| `--ei fadems 3000` | 把转场拉长，方便截中途帧 |
| `--ei trms 3000` | 同上，只作用于整帧转场 |
| `--ei skip 1` | 开「跳过」（只跳已读） |
| `--ei skipall 1` | 开「跳过」且**不看已读**（长跑回归用） |
| `--ei backlog 1` | 推 8 句后自动打开回想（截图用） |
| `--ei saveslot 1` / `--ei loadslot 1` | 存/读槽位 1 |
| `--es emoname PM_EM002` | 把某个情绪符号钉在台上（对落位） |
| `--ei notitle 1` | 强制跳过标题 |

## 四、数据管线（改数据后**必须**跑 verify）

```powershell
node Android\tools\bake_script.js     # 剧本 → assets/script/*.json（716 场景 / 23,082 行）
node Android\tools\bake_emo.js        # 情绪符号关键帧 → emo.json
node Android\tools\make_unlocks.js    # PC systemdata → 已读/解锁/日程（unlocks.json）
node Android\tools\make_filelist.js   # 图鉴名单（filelist.json）
node Android\tools\make_schedule.js   # 日程 69 条（schedule.json）
node Android\tools\make_resume.js     # PC 存档槽位 → 起点（resume.json）
node Android\tools\verify_bake.js     # 闸门：缺图/缺音频/缺字/口型覆盖率；**exit code 非 0 就是有问题**
```

回归脚本：

```powershell
powershell -ExecutionPolicy Bypass -File Android\tools\smoke_adb.ps1 -Scene 'pm01_01.txt|*start' -Taps 30
powershell -ExecutionPolicy Bypass -File Android\tools\soak_adb.ps1 -Taps 40
```

产物落在 `work/_smoke/*.png|*.log`（单场景）与 `work/_soak/*.log`（多场景）。

## 五、已知偏差（都是**有意的**取舍，不是 bug）

| 现象 | 原因 | 影响面 |
|---|---|---|
| 转场时旧画面淡出、**新文字已经出来** | 引擎是「抓整屏」连消息窗一起淡；我们只淡舞台 | 1,724 行有转场 |
| 消息窗动画只做「隐藏→显示」，隐藏是瞬切 | 引擎 `MSGWIN/hide` 数据长得不一样 | 切场景时 |
| 情绪符号落位用 `0.75 + Y 翻转` 近似 | 没拿到 PC 逐像素基准 —— **需要你在 PC 上截一张同场景图 A/B**；`?` 会掉进消息窗 | 1,141 处 |
| `zoomx` 当静态处理 | 数据里它是 SinAction **颤动**（1,013 处），公式没取证 | 紧张场面少一点抖动 |
| 服装不换装（只在图鉴列 15 套 + 解锁状态） | 服装资源在 E-mote motion 里，这一版不做网格渲染 | `sel_okig_*` 场景 |
| 影片一览按 `assets/movie` 真实文件列 | `filelist` 的 `pm_mv00x` 与文件名对不上 | 图鉴影片页 |
| 口型覆盖率 89.3% | 7,675/8,591 行有 `vols/vn`，其余数据里就没有 | 部分台词不动嘴 |

## 六、静默失败清单（排查先看这几条）

1. **`assembleDebug` 失败只看尾巴会漏** —— 用 `Select-String '^e:|BUILD SUCCESSFUL'`；
2. **`pm clear` 后立刻 `am start` 会静默不启动**（进程都没有、日志空）—— 隔 2–3 秒；
3. **`glReadPixels` 放在会被提前 `return` 的函数里**（如 `drawEmos`）→ 回调永不触发、日志干净；
4. **`WHEN_DIRTY` 下不 `requestRender()`** → 同上；
5. **`JSONArray.getString()` 遇到对象会强转成字符串**（不报错）→ 名字全不匹配；
6. **抓图抓在「刚切场景」那一帧** → 缩略图全黑；
7. **`adb shell input tap` 用设备像素**（2400×1080），别拿缩略图（1960×882）当尺子；
8. **一条 pwsh 里塞长等待**（>120 s）会被中断，设备停在半路 → 拆开或放后台 job；
9. **不要用 PowerShell 改源码**：`Get-Content -Raw` 在 PS 5.1 下按 ANSI 读，写回 UTF-8 会把中文注释变乱码、并吞掉部分换行（`//` 注释吃掉下一行代码）。改文件只用 edit/write 工具（本项目没有 git，坏了只能重写）。

## 六之二、30 轮后的完成度（2026-10-18 收尾）

| 面 | 状态 | 证据 |
|---|---|---|
| 渲染 | 背景多层 / 立绘差分+flipx+淡入出+小幅移动 / CG / 情绪符号（含旋转）/ 纹理 LRU / 整帧转场 + 灰度遮罩 + blacktrans | `trans3.png`、`mask1.png`、`bt_a/bt_b.png` |
| 文字 | 双字库、字距、`\n`、2 行裁切、名字 9 档、**速度按配置 20 ms/字** | logcat `speed: msPerChar=20 autoWait=1200` |
| 流程 | 716 场景 / 23,082 行、分支、标志、已读跳过、影片事件 | `choice1/2.png`、`movie_event.png` |
| 音频 | 语音 / BGM（流式循环）/ SE 四路；口型 89.3% | `playVoice` 日志 |
| 存档 | 逐行自动 + 3 手动槽位（带缩略图）+ PC 导入（位置/已读/解锁/日程） | `slots2.png`、`resume.png` |
| 界面 | 标题（CG 背景）/ 图鉴五页 / 回想（语音重播）/ 存档菜单 | `title_bg4.png`、`costume.png`、`backlog8.png` |
| 回归 | `soak_adb.ps1` 10 场景 × N 击 → issues=0 | `work/_soak/` |

## 七、下一步建议（按价值）

1. ~~文字速度 / 自动模式~~ ✅ 已完成（`chStep`/`autoWait` 按引擎公式从 `config` 取，实测 20 ms/字 / 1200 ms）；
2. **图鉴小完善**：BGM 正在播放高亮、换装 15 套列表（数据已解出，只有名字没有立绘）；
3. **`zoomx` 颤动**：需要先从 exe 或编辑器取证 SinAction 的振幅公式；
4. **E-mote 网格渲染**：`motion_body.bin` 24 MB 已在 `game/Plastic Memories/windata/`，是最大的一块未完项（也是授权风险最高的一块）。

## 代码备份（git）

2026-10-19 起本地建库（`git init`），**只提交代码/工具/文档/截图**，素材不进仓库：

```
.gitignore 忽略：Android/assets/  game/  GUI/  out/  test/  口型*/  字体(font)/
                build/  .cxx/  .gradle/  *.apk  work/  _smoke/  _soak/
                Android/psv/  Android/64bit/  *.bin *.dll *.lib *.psb *.psb.m *.chm *.mp4 *.exe
```

首个提交：`a587df2`（3.2 MiB）—— 标题界面复刻、启动流程、文档与工具。

**远端已打通（2026-10-20）**：改用 **SSH**，不再是 HTTPS。

| 项 | 值 |
|---|---|
| remote | `git@github.com:<GitHub 用户>/pm.git`（仓库已存在，私有） |
| 认证 | `~/.ssh/id_rsa`（RSA 3072，指纹 `SHA256:MHMyNSHGF4BR/A937J6/BWqwzH7D4/rKIRxAjRXvx9c`，已加到 GitHub 账号 `<GitHub 用户>`） |
| 分支 | 本地 `main` ↔ `origin/main`（原 `master` 已改名）；远端原有一条 GitHub 自动生成的 1 行 README（`2cb29f2`），首推时被 `--force-with-lease` 覆盖 |
| 首推 | `28f0243`（3.3 MiB / 136 objects），已用 `git clone --depth 1` 回读验证 300 文件、HEAD 一致 |
| 日常 | `git push` 即可，无需再输凭据（`ssh -T git@github.com` 应回 `Hi <GitHub 用户>!`） |

> 早前那条「必须 PAT / 手动登录 / 装 gh」的记录已作废：`gh` 仍没装、`GCM 2.9.1` 也没用上，走的是 SSH。
> 之前 HTTPS 报的 `could not read Username` 是凭据层失败，与网络无关（对照测试 `ls-remote` 公开仓库正常）。
