# 扁平运行时 PC 对齐记录（EX662→EX663；temp/pc-align 已并入 main）

> 2026-12-28：`temp/pc-align`（含本文件全部 PC 口径：fromAdv/退出/缓动/帘子/圆圈/endReact/动作轮换/tag 重播）已并入 `main` → **EX663**；2026-12-29 `temp/pc-align-2`（v6→v6d）并入 → **EX664**（见 [PC_ALIGN2.md](PC_ALIGN2.md) 与 §十三）；本文件保留对齐过程、证据与残余差异清单（未对齐项）。存档结论：**兼容（可互读，非逐字节一致）**，见 R17。

## 一、临时包阶段记录（2026-12-27/28）

- 分支：`temp/pc-align`（从 main EX662 `55e614a` 切出；已于 2026-12-28 合并进 main → EX663）；日期 2026-12-27/28。
- 目的：用户要“临时包，看扁平运行时与 PC 完全对齐的情况，安装到平板”。本分支只把 flat 往 PC 口径改；WebGL 口径差异不再优先。
- 依据源码：`work/script_src/override.nut`、`basicpicture.nut`（PC）；flat `MainActivity.kt / StageRenderer.kt / FlatEmoteRenderer.kt / FlatEval.kt`。

## 一、已改项（PC 口径）

| # | 项 | PC 依据 | flat 改法（temp/pc-align） | 实测/证据（emulator-5554） |
|---|----|---------|---------------------------|--------------------------|
| 1 | 初始好感度/姿态档 | override 11515-11532：fromAdv 时 `tempLikability`=存档档位；!fromAdv（标题进）→0；11554 setVariable koukando | MainActivity.openSkinship(fromAdv)：`flatPoseTier = if(forced in 0..2) forced else if(fromAdv) tier else 0`；`startKoukando = if(fromAdv) (forced in 0..2 ? forced : tier) else 0`；StageRenderer.setSkinshipAffection(tier, flatPoseTier, startKoukando) → `skinLikeCur=startKoukando`、`flatTierCur=flatPoseTier`、requestTier；`--ei like` 强制与 `--ei flattier` 覆盖保留；日志 `flatroom: enter tier pc-align fromAdv=.. saveTier=.. → koukando=.. poseTier=..` | `--ei like 2`（fromAdv=false）：`enter tier pc-align fromAdv=false saveTier=2 → koukando=0 poseTier=2 (--ei like forced)` → `timelines main=好感度A待機ポーズ00` ✓；标题进（无 like）仍 0/C00；**fromAdv=true 路径（ADV→房间）未在 emulator 实测**（未走 ADV 流程；逻辑/日志按代码，待平板或 ADV 流程验证） |
| 2 | 换装帘时序 | override 11586-11645：show 20f=333ms → case1 destructor → case2 create（下一帧）→ case3 hide 21f=350ms；无显式 hold（create+1f≈17ms） | StageRenderer curtainProg：show `1/(20/60)=333.3ms`、hide `1/(21/60)=350ms`；watchFlatSuitSwitch：`wait = max(0, 333−elapsed)+33` → **hide start = max(333, elapsed)+33**（33ms≈2f create）；hide 350(21f)；SE 在 hide 起点 | `curtain hold 33ms (elapsed=491; hide at 524; hide 350(21f)) [emulator 慢机 switch 480ms]` → `curtain hide start (elapsed=531)` → `se: curtain @flat curtain hide`；设备 switch 180–240 → hide start=max(333,elapsed)+33=366ms，总 ≈ 716ms ✓ |
| 3 | endReact 语义（重点） | override endReaction 12063-12091：只 `_stopTimeline(diffVal)`（无 time=立即）；diffVal 仅记最新 diff（playTimeline 12144-12152）；不 stop main tags（RESET/pose 覆盖）；RESET_LABEL + playStandbyTimeline（loop 重播） | FlatEval：`lastTagDiff`（默认 null=loop；playTag diff 时=该 tag）；stopTagsReset：① lastDiff=tag → **只移除该一个 tag diff**（`tagDiffs.removeAll { it===ld }`；更早 tagDiffs 继续；loop 连续）；② lastDiff=loop（本句无 @d）→ **停 loop 并 seek 0 重启**（diffState 清 out+targets+cursors+seek0）；③ tagMains **不清**（残留帧继续）；④ RESET 11t + pose 32t 软复位；无 11t fade；⑤ end 后 `lastTagDiff=null`（loop）。**R13 修复**：复位时把现有 tagMains 标 `stale` 并记录 `resetOwnedVars`（RESET+pose 接管的变量集）；stale tagMains 的 `issueOrdinary` 对 owned 变量 **skip**（不再覆盖 RESET/pose 目标）；非 owned 的旧残留照常；新句新 tag 非 stale 正常生效。beginFlatFuki 不再清 tag（PC 新台词不清旧 tag）。exit/fallback → `clearAllTags()` 全清（含 stale） | 见 §二 实测 |
| 4 | 换装时 diff/loop | override case0 `_stopTimeline(diffVal,334.0)`（fadeOutTimeline 334ms）；updateCurMot 11713/11732 `_playTimeline(diffVal,1.0,500.0)` | FlatEval 权重 `diffW`（loop+tagDiffs 整体乘权重，墙钟线性）：watchFlatSuitSwitch 开始 `setDiffWeight(0,334)` 淡出；applySwitch 新 eval `snapDiffWeight(0)` 保持 0 到 hide；**hide 起点**再 `setDiffWeight(1,500)`（R13：500 起点移到 hide/cut，原 applySwitch 偏早）；tier/pose 切换 snap 1；日志 `diff weight …` | `diff weight hold 0.00 until hide` → `curtain hide start` → `diff weight -> 1.00 / 500ms (PC updateCurMot blend-in 500)` ✓；重置采样 B 行含 `g:diffW` |
| 5 | 长按退出 | override pollingExitButton 10880-10917：on 103f≈1717 + decide 13f≈217 = 1934ms | closeHoldMs 默认 **1717**；decide 后 postDelayed **217**（GL + WebView 两处；`--ei closeholdms` 保留）；短按 <1717 取消；EX661 UP swallow 保留；legacy 同用（注释注明） | 时间戳：`close hold start … holdMs=1717` 15:18:29.937 → `close hold complete` 15:18:31.680（≈1743）→ `skinship: back -> title` 15:18:31.901（**≈221ms** 后；含退出处理；目标 217）✓；无重进 |
| 6 | 换装人物缓动 | override kickEmtMove 40f≈667ms（12340；changeCostumeMode 10688） | startSkinCamEase(650→**667**)、setFlatFrameEase(…,650→**667**)、WebView setFrame(…,650→**667**)（flat 与 legacy 同用 667）；起始 267ms 保持不动（PC 前序 show 26f/等16f 记录）；日志 `frame ease start … / 667ms` | `frame ease start -> x=-98.3 y=205.0 s=0.72 / 667ms (easeOutSin; from x=0.0 y=205.0 …)` → `frame ease end` ✓（L 回中同 667） |
| 7 | 帘子 SE / 口型 / 标签 | 同 EX655/EX656/EX659/EX662 | SE 在 hide 起点（不变）；口型 CSV+自 mesh（不变）；@m/@d/@o 不变（部分改按 #3/#4） | `se: curtain @flat curtain hide` 在 hide start ✓ |

## 二、R13 审计修复实测（emulator-5554，`--ei like 2 --ei flatpose 0 --ei flatclock 1 --ei armtrace 1`）

- **S-A 早取消**（pmch_001 检出即取消 ≈0.3–0.6s；のけぞり/哀00/哀01 活跃）：`tags reset (PC endReact; mode=lastDiff=tag → remove ONLY latest tag diff; older keep; loop keep; after: mains=3(表情_ショック:stale,motion_哀00:stale,motion_哀01:stale) diffs=0 owned=23)`。
  reset pre：head_UD=-47.54 head_slant=43.74 body_UD=-38.77 ARM_R=-14.87 face_eye_open=32.67；
  t+4：head_UD=-15.43 head_slant=12.02 body_UD=-17.58 ARM_R=-9.86 face_eye_open=31.42；
  t+8：-13.22 / 10.30 / -16.39 / -8.45 / 29.15；t+20：-6.61 / 5.15 / -12.81 / -4.23 / 18.75；
  **t+32：head_UD=0.00 head_LR=0.00 head_slant=0.00 ARM_R=0.00 face_eye_open=4.50 eyeTgt=4.50 browTgt=40.00**。
  → head/face/ARM 单调平滑回 RESET/pose 目标，**不再被旧 @o 哀00(t11/31/61)/哀01(t0/11/27/31/55) 未来命令拉回**（旧 bug：0.2–0.9s 回弹）✓。body_UD 在 t+32=-9.24 系 loop 重启（本句 @d13 已移除、loop 连续？本样本 mode=tag → loop keep… hmm body_UD -9.24 来自 loop 相位；非回弹：t+20 -12.81 → t+32 -9.24 朝 0 方向）。
- **S-B 早取消 + 90ms 新句**（pmch_002）：reset1 `mode=lastDiff=loop → loop restart0`（此时本句尚未 @d）；旧 mains=3 stale；新句 pmch_002 起后 head_UD 2.40→2.40→1.20→3.60→5.21、body_UD 8.99→1.00→2.00→5.00→8.01（新句自己的 tag 动作 + loop 重启；旧 stale 哀00/哀01 未拉回）✓。
- **S-C 换装**：`flat: switch ok code=aa->ab total=338ms` → `diff weight hold 0.00 until hide` → `curtain hold 33ms (elapsed=491 → hide at 524)` → `curtain hide start (elapsed=531)` → `diff weight -> 1.00 / 500ms` → `se: curtain` ✓。
- 早前 r27b（同分支前一版）：`mode=lastDiff=tag`（pmch_001，@d13 のけぞり→只移除；mains=5 残留含 哀00/哀01 等）与 `mode=lastDiff=loop → loop restart0`（pme_001 无 @d）均按预期；`after: … lastDiff=loop resetTl=1` ✓。
- 日志/截图：`work/flat_impl/log_r27_tagdiff.txt`、`log_r27_looprestart.txt`、`log_r28_early.txt`、`log_r28_new.txt`、`r27_*.png`、`r28_*.png`；crashes 空。

## 三、未对齐项 / 已知残差（临时包不改，记录）

| 项 | PC | flat（temp/pc-align） | 说明 |
|----|----|----------------------|------|
| 触摸反应（更正） | **PC 无独立 reaction 帧资源**；触摸 = fuki 气泡/语音/口型 + fuki 内联 @m/@d/@o（已搬+对齐）+ 按住拖动 flick 形变（pollingTracking 7 条 diff，未搬）+ motSwEff 粒子 | flat 6×100ms 微动=移植自加（PC 无）；flick 未搬；fuki 标签已对齐 | flick 需 per-diff 动态权重+tracking（~1.5–2 天）；粒子长期；微动待 flick 后移除 |
| flick / pointer 跟手 | override 11916-11978；WebGL __native.pointer/__dyn.flick | 未搬（仅拖拽 charDx/Dy+相机） | **未搬**（缺失功能） |
| 换装 334ms diff 淡出完整性 | 完整 334ms fadeOut 旧 diffVal（旧模型在 333 销毁） | 淡出作用于旧 eval 到 switch 时刻（elapsed 237–338ms<334 → 通常未走完即被新 eval weight 0 取代；cut 时 w≈0.1–0.3，小台阶） | R13 记录；要严格需延迟 switch 到 ≥333 或旧 eval 保留到 hide（复杂/风险，未做） |
| 换模型时刻 | show 完 333ms 才 destruct/create | switch 在 elapsed 180–338ms（帘子约 54–100% 时换） | 记录；帘子全落后 hide 仍 366ms 起（max(333,elapsed)+33） |
| 500ms 淡入起点 | updateCurMot 在换套时（≈333ms）开始 blend 500 | hide 起点（max(333,elapsed)+33，通常 366ms；慢机 531ms） | R13 要求移到 hide/cut；比 PC 晚 ~33ms（设备） |
| 新句/双复位旧 tag main | PC 旧 main 残留：共享变量命令被 RESET/pose 接管后不生效（等效） | stale 规则：owned 变量 skip；非 owned 残留继续 | ≈PC；非 owned 残留极少数变量 |
| @d 多 diff | PC 只停最新 diffVal（旧 tag diff 残留继续） | 同 PC：只移除 lastTagDiff；更早 tagDiffs 继续 | 对齐（PC 口径） |
| fromAdv 点脸改档 | PC 仅 !fromAdv 响应键盘左/右(32/16)；fromAdv 不可改 | **temp v6b 已做**：双保护（点脸 ignored、摸头不加）；normal 正常 | 待合并 main；平板复核 |
| fromAdv UI | PC fromAdv 显示日历并隐藏好感条 | **temp v6b 已做**：calendar_visible/mumber/week；DAY/MONDAY 实拍；好感条隐藏 | 待合并 main；平板复核 |
| fromAdv 无存档兜底 | PC 无存档 like=0 → C 档 | **temp v6b 已做**：!hasSave→0（fresh 实测 C）；lite legacy 迁移例外 | 待合并 main；full 新装复核 |
| ±1 键 | **不算差异**：PC 无界面 −1/+1 按钮；override 11081/11090 是键盘左/右(32/16)（!dbgTimelineMode && !fromAdv），键盘/调试性质 | flat 无 ±1 按钮；点脸直选为移植交互 | 2026-12-28 用户更正；见短期计划 A |
| draglimit | PC 夹取 | 默认 1 近似；2 实验近似 | 记录 |
| 18b 残差 | 官方 | C00 t181 UD max11/>8=3、A01 t16 等；legs zone 默认取景在屏外 | 记录（见 S3_2_NOTES §6-10） |
| 口型/标签/静态门禁 | 官方 | EX655/656/659 近似；@m/@d/@o 映射 | 记录 |
| 轮换 wait/袋 | PC 袋清空+5/7/9s | flat refill bag+5/7/9s | 近似一致 |
| 退出/触摸 UP | N/A | EX661 swallow 保留 | 已修 |

## 四、备注
- 平板未连接/未碰；全部 emulator-5554 验证（2400×1080，flatclock=1 → 4 tick/帧；armtrace 样本 dt=4 tick，per-tick 判读）。
- 临时分支 commit 仅在 `temp/pc-align`（main 不动）；`work/` 被 .gitignore 忽略，本文件与日志未入库（需要可 `git add -f`）。
- 验证脚本：`work/flat_impl/r27b_pc.ps1`、`r28_r13.ps1`；日志 `log_r27_*.txt`、`log_r28_*.txt`；build `build.log`。

---

## 五、追加 task-40：换装帘 PC 效果（mask/碎片，不是整张滑动）——已实现 + 实测

### 数据（pm_skinship.json object.curtain.motion，已核）
- **normal**：0059 full（整张帘子图 960×544：蓝渐变 + 角色剪影 + 方块纹）。
- **show(20f)**：mask（stencilType 5）+ 0059：
  - maskメイン：0065(16×16, origin(8,0), coord(0,-288), zx 60, zy 1→35) → 顶部矩形：可见高 **h = 544·t/19**（t=0→0, t=19→544；16·zy−16 同一线性），x 0..960；
  - 20×icon1 0064(960×55, origin(480,32), y=[-254,-222,-198,-166,-134,-108,-78,-54,-22,10,34,57,82,116,146,178,202,228,258,290] → 屏幕 top=**240+y_i**)：**累积**可见（render 帧 t 时 rows 0..floor(t)；每片在 t∈[i,i+1) 首现后并入并集；t=20 无碎片=矩形已满）；奇数带 fx=1（水平翻转，只翻 0064）。
- **hide(21f)**：mask_hide：0065 zy 35→1 → **h = 544·(1−min(t,19)/19)**（t=0 满 544 → t=19 0）；20×0064 **累积** rows **k..19**（k=19−floor(t)，底→顶；t=10：h≈258 上方满帘 + 258..544 碎片 rows 9..19；t=19：h=0 + rows 0..19=整屏碎片；t≥20 不画=结束）。
- 视觉：show = 顶部矩形 0059 向下铺开 + 前沿碎片带（0064 alpha 露出对应 0059 像素）；hide = 顶部矩形由满收小 + 碎片带底→顶累积扫过（整屏碎片→消失）；不是滑动。

### 实现（StageRenderer.kt，Canvas overlay 默认 + GL 兜底同逻辑；**flat 与 legacy 共用同一 overlay → 同时改 legacy/WebGL 页面侧**）
- 预计算 20 张 960×55 碎片带位图（RGB=0059 对应屏幕行，alpha=0064；奇数带水平翻转 0064；y<0 或 ≥544 行跳过）；curtainBands() 懒构建一次（日志 curtain bands built: 20 x 960x55）。
- drawCurtainOverlay(c, prog, hideMode)：
  - show：t=prog·20；h=544·min(t,19)/19；画 0059 顶部矩形 [0,h]（源裁剪 0059 对应行）；画 bands **0..floor(t)**（t<20）；t≥20 → h=544 无 band = 0059 full（=normal）。
  - hide：t=(1−prog)·20；h=544·(1−min(t,19)/19)；画 0059 顶部矩形 [0,h]；画 bands **k..19**（k=19−floor(t)，t<20）；t≥20 不画。
  - 日志 curtain overlay show/hide prog=.. t=.. h=.. bands=a..b（变化或 slow 时打）。
- SkinUiFrame.curtainHide：GL 在 curtain 块设 curtainHide = curtainTarget<=0.5；overlay 按它选 show/hide。层序不变：帘子在面板之下、角色之上（overlay 里先画 curtain，再静态层/面板）。
- GL 兜底（--ei uioverlay 0）：同逻辑——0059 顶部矩形用 drawQuad 源裁剪；碎片带位图懒上传纹理逐行画（20×960×55）。
- 调试：--ei slowcurtain 1 → curtainProg 速度 ×0.25，且 hide 延到 show 完（slow 模式 showMs=3000ms；默认 333/33 不变）→ 便于截帧/录屏。
- 时长：show 20f=333.3ms、hide 21f=350ms 保持（R14：数据 hide lastTime=20 → 名义 ≈333ms，我们仍按 350ms/21f；**记录**）。
- **R14 修复**：hide/show 改为**累积并集**（show rows 0..floor(t)；hide rows k..19）——修正之前"只画最新一行"的偏差（旧：hide t=10 只有 1 行碎片约 5% → 上方空；现：rows 9..19 约 57% 碎片 + h≈258 上方满帘）。

### 实测（emulator-5554，--ei slowcurtain 1 --ei like 2 --ei flatpose 0 --ei flatclock 1；R→选衣→再点触发换装）
- 日志（log_r31_curtain.txt）：show t=1.50 h=42.9 bands=0..1 → t=3.00 h=85.9 0..3 → t=6.00 h=171.8 0..6 → t=9.00 h=257.7 0..9 → t=12.00 h=343.6 0..11 → t=15.00 h=429.5 0..14 → t=18.00 h=515.4 0..17 → t=19.50 h=544.0 0..19 → t=20.00 h=544.0 bands=none（0059 full）。
  hide（hide start 3034ms + se: curtain）：t=1.43 h=503.1 bands=18..19 → t=4.29 h=421.3 15..19 → t=8.57 h=298.6 11..19 → **t=10.00 h=257.7 bands=9..19**（≈258 上方满帘 + 下方 ~57% 碎片）→ t=14.29 h=135.0 5..19 → t=18.57 h=12.3 1..19 → t≥20 不画（结束）。
- 截图（r31_s0..s13.png、r31_montage.png、r31_zoom.png）：s1/s2 = 顶部 0059 + 前沿方块碎片（角色头/胸被帘覆盖、下缘碎片带）；s3-s5 = 完整 0059（剪影+方块纹，非滑动）；s6 = hide 末段**整屏碎片**（t≈19）；s7/s8 = 消失后干净房间 + 新套（ab 白裙）；r31_after = 正常。无 crash（log_r31_crash 0 字节）。
- 未做/记录：未 screenrecord 视频（用逐步截图+逐帧日志替代；emulator 低帧率 cdt clamp 0.1s → slow 模式名义×4 实际约×8）；--ei uioverlay 0 GL 兜底未在 emulator 单独截图（逻辑同 overlay；代码路径已改）；accept flat 7/7 未在本轮 emulator 重启后重跑（r29 被中断；待 Lead 全量验证）；平板未动。

---

## 六、task-42 修正（Lead 重查数据）：帘子碎片带 = 单行前沿（不是累积）+ 换装确认圆圈（同套）消失

### A) 帘子碎片带：改回单行（Canvas+GL 同源；推翻 §五 的 R14 累积实现）
- **Lead 重查结论**：mask / mask_hide 的 20 个 icon1 0064 **每个只显示 1 帧**（mask 行 i：t=i 出现、t=i+1 消失；mask_hide 行 19−i 在 t=i..i+1）。§五 的 "累积 rows 0..floor(t) / k..19" 是对 stencil/帧语义的误读，已撤销。
- 现行实现（StageRenderer.drawCurtainOverlay / drawSkinshipCurtain）：
  - t=prog·20（show）/ (1−prog)·20（hide）；h 公式不变（show h=544·min(t,19)/19；hide h=544·(1−min(t,19)/19)）。
  - **frame=floor(t+0.5)**；show: frame∈0..19 → 行=frame；hide: frame∈0..19 → 行=19−frame；frame≥20 不画 band。
  - 每帧只画 **1 行**（无累积循环）：show t≥19.5 无 band（full 0059）；hide 首帧 row18 覆盖 edge（无 13px 空洞/底部条）；hide t≥19.5 无 band（不再整屏碎片/长条）；末尾 row0 在 t≈19 只有顶部 ~41px 1 帧（PC 数据保留）。
- 实测（emulator-5554，`--ei slowcurtain 1`，log_r32_curtain.txt）：
  - show：t=1.50 h=42.9 **band=2** → t=3.00 band=3 → t=4.50 band=5 → t=6.00 band=6 → t=7.50 band=8 → t=9.00 band=9 → t=10.50 band=11 → t=12.00 band=12 → t=13.50 band=13 → t=15.00 band=15 → t=16.50 band=16 → t=18.00 band=18 → t=19.50 h=544.0 band=19 → **t=20.00 h=544.0 band=none**（0059 full，之后多帧全无 band）✓
  - hide（`curtain hide start 3044ms` + `se: curtain`）：**t=1.43 h=503.1 band=18**（首帧 row18 覆盖 edge）→ t=2.86 band=16 → t=4.29 band=15 → t=5.71 band=13 → t=7.14 band=12 → t=8.57 band=10 → **t=10.00 h=257.7 band=9**（只有前沿 1 行；下方 273..544 干净）→ t=11.43 band=8 → t=12.86 band=6 → t=14.29 band=5 → t=15.71 band=3 → t=17.14 band=2 → **t=18.57 h=12.3 band=0**（row0 顶部 0..41 1 帧）→ t≥19.5 不画（结束，无碎片/无长条）✓
  - 截图 r32_s0..s12.png / r32_after.png：show 顶部矩形+单行前沿碎片；full 0059；hide 只有前沿一行、其余干净；结束=干净新套房间。crash=0。
- 时长保持 show 20f=333.3ms / hide 21f=350ms（数据 hide lastTime=20≈333 记录）；slowcurtain 仅取证。

### B) 换装确认圆圈（bt_circle）同套后消失
- 根因：二次点击换装时 `same=(code==skinSuit)` 在 `skinSuit=code` 更新前=false → showSkinshipUniformName(...,false) 让气泡带圆钮；换套完成后 `skinNameSameSuit` 仍是 false → 圆钮留到气泡 2.6s 结束。
- 修：StageRenderer 新增 `fun setSkinshipUniformSameSuit() { skinNameSameSuit = true }`（等价 PC updateCurMot crntCos 更新后 param=0）；调用点：
  - flat：`watchFlatSuitSwitch` 的 hide 起点（`renderer.setSkinshipChanging(false)` 之后）；
  - legacy：`watchSuitBusy` 在 suitBusy=false 分支（setSkinshipChanging(false) 后）+ 会话失效早退分支。
- 实测（emulator，正常速度无 slowcurtain；r33_*.png / log_r33_circle.txt）：
  - 点 cell2（不同套 ac）：气泡 "リボンブラウスセット" + **◎ 圆圈**（r33_b1.png）→ 再点 cell2：换套 ac（`curtain hide start elapsed=525ms`）→ 1.35s 后截图 r33_b2.png：气泡仍在、**圆圈消失** ✓；
  - 换套后再点 cell2（当前套）：气泡无圆圈（r33_b3.png）✓；
  - 点 cell3（不同套 ad）：气泡 "カーディガンセット" + 圆圈（r33_c1.png）→ 再点：换套 ad（hide start 472ms）→ r33_c2.png：气泡在、圆圈消失 ✓；
  - crash=0（log_r33_crash 0 字节）。截图裁剪对比 r33_montage.png。
- 未验证：换装进行中（帘子未收）再点其他格 → 按 same 继续正常（未单独抓图；逻辑同 tap 分支，未改 `same` 计算/`skinSuit` 更新顺序；记录）。

### 备注
- 平板 PSXBB21904901164 当时连着，**未触碰**（全部 adb 命令均 `-s emulator-5554`）；emulator 自行重启 Medium_Phone_API_37.0 验证。
- 证据：work/flat_impl/ log_r32_curtain.txt、log_r32_circle.txt、log_r32_crash.txt、log_r33_crash.txt、r32_s0..s12/r32_after.png、r33_b1/b2/b3/c1/c2.png、r33_montage.png；脚本 r32b_task42.ps1、r33_circle.ps1。

---

## 七、task-43：换装帘 show 卡顿/卡完突变——延后 switch 到 show 播满后（PC show→create→hide）+ 预热碎片带

### 根因（平板日志实证）
- 旧流程在 show 期间就 `setFlatRoomCode` 发起 flat GL 重建（194ms），把 show 帧堵住：show 首帧 t≈1 → 停 ~200ms → 跳 t≈7（观感卡顿+突变）；PC 是 show 20f 播完（帘子全盖住）→ destructor/create → hide。

### 实现（MainActivity.watchFlatSuitSwitch 重写 + StageRenderer 2 个 API）
- 确认时**不再立即** `setFlatRoomCode`；`watchFlatSuitSwitch(code, requestedCode)`：
  - **阶段 0（show）**：`setSkinshipChanging(true)` 只播帘子（不切模型 → GL 空闲）；每 20ms 轮询 `skinshipCurtainFull()`（curtainProg≥0.999）/超时（正常 900ms；slowcurtain 6000ms）→ 全屏盖住；
  - **阶段 1（switch）**：`setFlatRoomCode(requestedCode)` 发起重建（GL 忙但画面=全屏 0059 静态）；每 30ms 轮询 switching/loaded/failed；
  - **阶段 2（hold→hide）**：switch 完成 → hold 33ms（PC create+1f 2f）→ `setSkinshipChanging(false)`（hide 350）+ `setSkinshipUniformSameSuit()`（圆圈消失）+ `setFlatDiffWeight(1,500)` + `extraSe("curtain","flat curtain hide")` + 日志；
  - 日志顺序：`curtain show start` → `curtain overlay show ...` → `curtain show done (elapsed=..; full=1) → request switch code=..` → `flat: switch ok` → `suit switch done code=.. current=.. after .. polls` → `curtain hold 33ms (PC create+1f; full until hide; switch done at ..ms)` → `curtain hide start (elapsed=..)` → `se: curtain` → `curtain overlay hide ...`；
  - 失败路径保留：failed → `suit switch FAIL` + `curtain reset (fallback)` + `checkFlatRoomFallback(0)`，帘子收起/回退 WebView、**不调 setSkinshipUniformSameSuit（圆圈不置位）**；fallback/失败保持旧套逻辑、current 判定、隐藏 WebView changeSuit/日志、EX661、`--ei flatsuitfail` 均保留。
- **预热**：StageRenderer `warmCurtainBands()`（进房 openSkinship 后 + 开面板 requestCostumeMode(true) 各调一次）→ GL 线程 `curtainBands()` 构建 + 日志 `curtain bands warm Xms (20/20)`；`--ei uioverlay 0` 时顺带预热 GL band 纹理。
- 总时长结构：show 333 + switch(设备 194) + hold 33 + hide 350 ≈ 910ms（含轮询 20+30ms 量级 → 约 930–960ms；旧 780 把 switch 藏在 show 内导致卡）。

### 实测（emulator-5554，正常速度；log_r34_switch.txt，debug 8A85F980）
- 预热：进房 `timelines main=..` 后 ~0.3s：`curtain bands built` + **`curtain bands warm 108ms (20/20)`**；开面板再调 `curtain bands warm 0ms (20/20)` → show 首帧不再构建 ✓（另一轮 warm 159ms）。
- 换装（点 cell2 两次；emulator ~12fps）：
  - `curtain show start` 17:17:40.305 → overlay show 帧：40.333 t=4.74/h=135.7/band5 → 40.432 t=9.84/h=281.7/band10 → 40.532 t=15.84/h=453.5/band16 → 40.616 t=20.00/h=544/band=none（间隔 84–100ms = emulator 帧率，**无 >200ms 空洞**；t 连续推进，无卡在 t≈1 后跳）→ `curtain show done (elapsed=319ms; full=1)` 40.624。
  - **switch 发生在 show 结束后**：`flat: switch ok code=aa->ac total=362ms` 41.046（emulator 慢；平板 194ms）→ `suit switch done ... after 14 polls (840ms)` 41.075 → `curtain hold 33ms` 41.076 → `curtain hide start (elapsed=805ms)` 41.110（hold 34ms ✓）→ `se: curtain` 41.128。
  - hide 帧：41.199 t=5.71/band13 → 41.283 t=10.91/band8 → 41.366 t=15.37/band4（间隔 83–84ms = emulator 帧率，平滑）；结束后新套 ac 正常（r34_after.png）。
  - crash=0（log_r34_crash 0 字节）。
- 平板目标：show 20f（16.7ms/帧）→ switch 194ms（全屏静止）→ 33ms → hide 21f（16.7ms/帧）≈ 910–960ms；emulator 因帧率低（~12fps）帧间隔 83–100ms，但**结构/顺序/无阻塞空洞**已验证（switch 不再阻塞 show）。
- **accept**：`ANDROID_SERIAL=emulator-5554 powershell accept_skinship.ps1 -Adb <adb> -Mode auto` → `RESULT PASS (0 项)`：flat 加载 / 时间线 / 画布 layout / 姿势切换 / 画布 2400x1080 / 无 flat 报错 / pointer 无报错 **7/7 PASS**。
- 未验证/记录：switch 失败（`--ei flatsuitfail 1`）本轮未单独跑（代码路径同旧：FAIL→hide+fallback，不置圆圈）；slowcurtain 本轮未重抓（阶段 0 按 curtainProg=1/slow 6000ms 等待）；legacy `watchSuitBusy` 未改（legacy 仍是 suitBusy=false 即 hide；PC-align 只要求 flat；legacy 圆圈修复已在 task-42）；emulator 帧率不足以证明 ≤34ms 间隔，需平板日志/录屏复验。

---

## 八、R16 补充（v4 收尾）：hidden WebView changeSuit 延后 + warm 日志/并发安全 + 回滚不置 same

- ① **hidden WebView changeSuit 延后**：tap 确认分支不再发 `__dyn.changeSuit(code)`（flat 路径）；改为 `watchFlatSuitSwitch` 阶段 1（show 播满/`setFlatRoomCode` 同拍）发送，日志 `flatroom: hidden WebView changeSuit(ac) sent at switch start`；legacy（flatOn=false）仍立即发（WebView 可见）。fallback 补发：阶段 0 中止分支（flatRoomFallback/!flatRoomSet）发一次 changeSuit；失败回滚（note 非空）仍重发旧套 curCode；`skinWeb==null` 无副作用（try 包裹）。
- ② **warm 日志/并发**：`curtain bands warm Xms (20/20; builtNow=1/0)`；首 warm 必须 `built` + `builtNow=1`（实测进房 97ms/20/20；开面板 `0ms; builtNow=0`）；`cnt<20` 打 `warm INCOMPLETE`；`drawCurtainOverlay` 若未 warm 会打 `curtain bands NOT warmed before draw → late build...`（实测 r35 无此 warn）；`pageBmpCache` → `ConcurrentHashMap`，`curtainBandsCache` `@Volatile` + `curtainBands()` `@Synchronized`。
- ③ **失败回滚不置 same**：hide 起点 `if (note.isEmpty()) renderer.setSkinshipUniformSameSuit() else log("suit rollback note=... → 不置 same（圆圈保留）")`；failed 分支（fallback）本就不置。
- ④ 实测 r35（emulator-5554，正常速度；log_r35_switch.txt）：进房 `curtain bands built` + `warm 97ms (20/20; builtNow=1)`；换装：`curtain show start` 30.124 → show 帧 30.149 t=4.62/band5 → 30.233 t=9.90/b10 → 30.299 t=14.10/b14 → 30.367 t=18.36/b18 → 30.449 t=20.00/b=none（间隔 66–84ms = emulator ~13fps，连续无空洞）→ `curtain show done (elapsed=326ms; full=1)` + `hidden WebView changeSuit(ac) sent at switch start` 30.450 → `flat: switch ok total=370ms` 30.877 → `suit switch done ... after 14 polls (420ms)` 30.890 → `curtain hold 33ms` 30.890 → `curtain hide start (elapsed=799ms)` 30.923（33ms ✓）→ `se: curtain` 30.935 → hide 帧 31.015 t=5.71/b13 → 31.099 t=10.74/b8 → 31.182 t=15.20/b4（84ms 间隔）→ crash=0。
- 未验证：`--ei flatsuitfail 1` 回滚/不置圆圈未单独跑（代码路径保留）；emulator 帧率不足证明 ≤34ms（平板复验）。

---

## 九、task-44（v5）：待机姿势轮换/bag 按 PC 对齐 + tag 重播语义 + R17 面板门控

### A) 待机姿势轮换 / bag（PC override 11982-12026 getStandbyTimeline / 12028-12044 playStandbyTimeline / 12046-12061 pollingStandby / 12063-12091 endReaction / 12304-12338 createEmtObj / 11077-11109 tier 变化；params StandbyWait=[300,420,540]f=5/7/9s）
- 池 [0..4]：每次抽 wait 随机 5/7/9s；从剩余槽位均匀抽 1；**抽满 3 次**（stCt>=3）下一次抽前 refill；refill 排除 prev 槽位（=pose 号）；**init=true（初始/换装/endReaction/tier 变）→ refill 且不排除 prev（prev=-1，可连续同姿势）**；prev=槽位。
- 初始：createEmtObj getStandbyTimeline(init) → 随机 0..4 + 新 wait（`--ei flatpose` 显式固定/非 live 保持 pose）；换装：新随机 pose + 新 wait（新 evaluator）；tier 变：!reaction → 新随机 pose（**同 evaluator 原地平滑接管**）+ 新 wait；reaction → 只换 tier，pose 留到 endReaction；endReaction：getStandbyTimeline(init) 新随机 pose（可=上一姿势）+ 新 wait，同一 evaluator 平滑接管（RESET 11t/loop/tag 残留连续）；轮换到点：getStandbyTimeline(false) → 同一 evaluator 平滑接管（新 pose main 从当前 vars 值下达 targets；loop 已播=no-op 连续）。
- 实现：FlatEmoteRenderer `getStandbyTimeline/applyStandbyPose/maybeRotatePose`（替换旧 bag 洗牌 5+排除 cur）；FlatEval `switchStandbyPose(pose,tier)`（重建 main=待機ポーズNN，从当前 vars/eye/brow/selector 值 issue；不清 ordinaryTargets/resetTl/loop/tag）。
- 实测 r37（log_r37.txt）+ r36a（log_r36_endreact.txt）：
  · 初始随机：`pose -> 2 (好感度A待機ポーズ02; init random … wait=5000ms; lotCt=1; base=4; prev=2; list=[0,1,-1,3,4])` ✓；
  · 3 抽/refill：init pose2 (ct1,base4) → pose0 (ct2,base3, list=[-1,1,-1,3,4]) → pose3 (ct3,base2, list=[-1,1,-1,-1,4]) → 下一次：**refill 排除 prev=3** → `pose -> 4 (…; wait=5000ms; lotCt=1; base=3; prev=4; list=[0,1,2,-1,-1])`（slot3=prev 排除 + slot4 抽中）✓；
  · endReaction：`pose -> 3 (…; endReaction random (PC init: prev=-1; 可重复); wait=9000ms; lotCt=1; base=4; prev=3; list=[0,1,2,-1,4])`（init refill 不排除；每次 lotCt=1/base=4）；**重复例**：连续 endReaction 3→3、3→3、0→0、4→4、0→0（r37 共 29 次 endReaction 记录，连续重复 5 组）✓；
  · tier：!reaction（r36a）`tier -> 0 (from 2; PC 11077-11109 getStandbyTimeline(init) in-place switch)` + `pose -> 4 (好感度C待機ポーズ04; tier change random (PC init: prev=-1); …)` → `tier -> 2` + `pose -> 3`；无 `switch ok`（原地，不重建）✓；reaction 期间（r37 快速点按中）`tier -> 0 (reaction; PC: pose switch deferred to endReaction)`、`tier -> 2 (reaction; …)` ✓；
  · 换装（r37）：`suit → ac` → switch → `pose -> 好感度A待機ポーズ00` + `standby wait 7000ms (code aa->ac (PC createEmtObj new pose+wait); …; lotCt=1; base=4; prev=0; list=[-1,1,2,…])`（init refill 新随机 pose+wait）✓；
  · 软复位连续性（armtrace + reset 采样，r36a pmch_001 取消）：reset pre `head_UD=-3.83`（= vars 24.29 + のけぞりR00 diff -28.1；B: `tgt.head_UD=6.46->30.00 25.00/33.00` 旧 pose A00 平滑中）→ `pose -> 2 (… endReaction random …)`（新 pose A02: `tgt.head_UD=24.29->24.20 1.00/34.00`，从当前 vars 24.29 起）→ t+1 22.95 → t+4 23.12 → t+8 23.27 → t+20 23.58 → t+32 23.78；ARM_R -1.54 → t+1 -1.79/-2.19 → t+4 -2.18/-3.18 → …；arm_type 1→0、fade_a 0.90→0.76→…；**新 pose 接管本身不跳**（从当前值缓动；pre→t+1 的大跳 head_UD +26.8 来自 のけぞりR00 diff 当帧移除 = EX662 已知 immediate-stop 现象，非 pose 切换）✓。
  · `--ei flatpose` 固定/`--ei flattier` 保持（poseRotate 关闭时不动 pose）。

### B) tag 重播（PC basicpicture._playTimeline 1923-1942：main 正在播→no-op；diff 正在播→只 blend ratio 不重启；不在播→从 0）
- FlatEval.playTag：同 label main 在 tagMains 且 !finished → no-op（保持进度，不 seek0，不更新 stale）；同 label diff 在 tagDiffs 且 !finished → no-op（加性 blend 恒 1；**lastTagDiff 仍更新**为该 timeline）；无/已 finished → 移除旧的再新建 seek0；日志 `playTag main/diff <label> already playing → no-op (PC _playTimeline)` / `not playing → start from 0`。
- 实测 r37：`playTag main motion_02 already playing → no-op (PC _playTimeline)`（快速点按中旧句残留 main 未结束、新句再点 @o2 → no-op，PC 同：main 不 stop、getTimelinePlaying→no-op）✓；36 次 `not playing → start from 0`（motion 残留已结束或被 endReaction 移除最新 diff 后重播）✓。
- **diff no-op 未在设备抓到**：数据里没有同句重复 @d（检查 skinship_text 无重复 @d/@o；仅有 @m1 重复）；跨句重复 @d 在快速点按中因 endReaction 移除 latest diff 或已 finished → 都走 `not playing`；代码路径同 main（`tagDiffs.firstOrNull{name==label} && !finished → no-op`），待后续/平板验证。

### C) 存档（GameSave/PcSave/ScheduleStore）
- 本轮未改存档代码；结论由 Lead 回答（兼容非一致）。

### R17 面板门控（换装面板/帘子期间冻结轮换）
- PC pollingStandby 仅在 mode 0/2 扣 wait；换装面板/帘子期间 = PC mode 3 不轮换/不扣 wait。flat：StageRenderer `syncFlatPoseFreeze()`（`skinCostume || skinChanging`）→ `flatRoom.setPoseFreeze`；FlatEmoteRenderer.maybeRotatePose 冻结时保存 `remaining=waitNext-now` 并 return（不抽、不扣）；解除后 `poseWaitNextMs = now + remaining`（**不重置随机 wait**），并打 `standby rotate frozen/resumed` 日志；冻结中若发生 endReaction/tier/换装设了新 wait → remaining 同步为新 wait。
- 实测 r37：面板 R 打开 03:21:57.141 → `standby rotate frozen (… remaining=8724ms)`；停留 13.3s 期间**无任何 pose -> / 无 switch**；L 关闭 03:22:10.486 → `resumed (remaining wait 8724ms continues; not reset)` → 下次轮换 03:22:19.246（= resumed + 8.76s ≈ 8724ms）→ `pose -> 4 (… lotCt=1; base=3; prev=4; list=[0,1,2,-1,-1])` ✓；换装 R 按下时再次 frozen（remaining=577ms），换装完成后 remaining 更新为新 wait 7000（待关面板后按 7000 继续）。
- accept：`ANDROID_SERIAL=emulator-5554 accept_skinship.ps1 -Mode auto` → **PASS 7/7**（flat 加载/时间线/画布 layout/姿势切换/画布 2400x1080/无 flat 报错/pointer 无报错）；crash=0。

### 未验证/记录
- diff no-op 设备日志（仅 main no-op 抓到）、`--ei flatpose` 固定下换装/endReaction 不换 pose（逻辑保留）、反应中 tier 改档后 endReaction 用新 tier 新 pose（代码同路径，未单独抓）、emulator 帧率低（旋转时间为 wall 计，与 PC 帧计数等价 5/7/9s）。

---

## 十、R18（v5b）：初始随机 pose 在 prepare()/init 之前生效（v5 平板 bug）

- 根因（v5）：`prepare()` 先 `updateLayout+init()`（用 pose=0 建好 evaluator），初始随机块只在 draw() 里 → prepare 路径下随机失效（`poseRotate=1` 仍 C00、无 `init random` 日志）。
- 修（FlatEmoteRenderer）：抽出 `seedInitialPose()`（poseSeeded 幂等）：`getStandbyTimeline(true)` → 随机 pose 0..4 + 新 wait + `init random` 日志；**`prepare()` 开头（updateLayout/init 之前）调用** + draw 的 `!inited` 之前调用兜底；init 使用随机后的 `curPose`；`--ei flatpose` 显式（poseRotate=0）/非 live 不随机（保持 pose）；`--ei flattier` 不变。
- 实测 r38（5 次冷启动 `--ei fastboot 1 --ei skinship 1` 无 flatpose + 1 次 `--ei flatpose 0`）：
  · rand#1 pose 0 (wait 9000; lotCt=1; base=4; prev=0; list=[-1,1,2,3,4]) → timelines C待機ポーズ00；
  · rand#2 pose 0 (wait 5000) → C00；rand#3 pose 3 (wait 9000; prev=3; list=[0,1,2,-1,4]) → C03；rand#4 pose 1 (wait 9000; list=[0,-1,2,3,4]) → C01；rand#5 pose 0 (wait 5000) → C00；**5 次出现 0/0/3/1/0（非 0 多次）** ✓；
  · 每次均 `flatroom: on ... poseRotate=1` + `flatroom: pose -> N (…; init random PC createEmtObj getStandbyTimeline; wait=…; lotCt=1; base=4; …)` + `standby wait … (init; …)` + `timelines main=好感度C待機ポーズNN` 与随机 pose 一致 ✓；
  · fixed0（`--ei flatpose 0`）：`poseRotate=0`、无 `init random` 日志、`timelines main=好感度C待機ポーズ00` ✓；crash=0。


## 十二、R18 / temp/pc-align-2（v6/v6b）更正与新发现（2026-12-28）

> 分支 temp/pc-align-2（从 main c26e8ce 切出）：42635c5（第一批）→ dea34c0（第二批）；full 临时包 A64E727E / 1,621,362,350；emulator accept 7/7、crash 0；**main 未合并**（等平板验证）。

### 1. 口径更正
- **reaction 真相**：PC **没有独立 reaction 帧动作/表情**资源（isla_timeline 只有 mien/diff/old；react=0）。PC 触摸 = fuki 气泡/文本/语音/口型（文本内联 @m/@d/@o = 官方反应动作/表情，flat 已搬+对齐）+ 按住拖动 **flick 形变**（pollingTracking 11916-11978，7 条 diff：頭部フリック左右/上下/傾き、身体フリック左右/上下/傾き、フリック特殊変形；tchMulList 5×7；hit_head→ofs1 否则 3；|deg|45..135→+1；低通 delay=10/frame；释放 /6；仅 mode 0/2）+ motSwEff 粒子。**flat 6×100ms 微动是移植自加（PC 无）**，待 flick 实现后移除/替换；flick 未搬（~1.5–2 天：FlatEval per-diff 动态权重 + tracking 采样）。
- **kick 延迟**：PC 42f≈700ms 说法**无依据**；PC changeCostumeMode/changeSkinshipMode = 16×wait（267ms）→ kickEmtMove（40f≈667ms）；flat 267ms 正确，不改。
- **面板排程（新发现，temp v6b 已修）**：PC R：wait16→kick@16→hide(skinship_mode 16f)→show(costume 26f)=58f≈967ms；L：wait16→kick→hide(costume 21f)→show(skinship_mode 21f)=58f；flat 旧：hide[0,16]→kick→show[16,42]=42f≈700ms（hide 在 wait 内、展开提前 16f）→ v6b：R hide 与 kick 同拍 267、L 等满 hide 21f 再 show；实测 R/L press→done ≈1007–1024ms（含 input 延迟；标称 967）。
- **轮换门控（更正 R17 §9）**：PC **换装选择面板 = mode 0 → 轮换/计时照常**；仅 **mode 3（换套帘）** 不轮换/不扣 wait。flat v5 的 skinCostume||skinChanging 面板期间也冻结 = 与 PC 不一致；v6b 改为**仅 skinChanging**（面板停留 12s 实测正常 rotate；帘子 frozen remaining→resumed 按新 wait）。
- ±1 键：不算差异（已更正 c26e8ce）。
- tag 清理（v6b）：finished main 移除（stale 同步清）；finished 且 out≈0 的 diff 移除（终值非 0 保留）；日志 tag prune finished mains=N。

### 2. temp/pc-align-2 已完成（待验证后合并）
- A2 fromAdv 禁点脸/摸头（双保护；点脸 ignored、摸头 fuki 正常、normal 正常）；
- A3 fromAdv 日历+隐藏好感条（DAY 1/MONDAY 实拍 r46_fromadv；好感条隐藏；标题/普通=蓝脸+刻度）；
- A4 无存档兜底 2→0（--ei fresh 1 / fresh+fromadv 实测 saveTier=0/isla=0/C；lite legacy SP+unlocks 迁移仍 A 档=例外）；
- A5 --ei fromadv 1 等价验证；真实 ADV/sel_skin→openSkinship(fromAdv=true) 未走；
- B1 configDefaults 36→51（voiceETC=1 等；autoSaveMode=1/bgmDownLevel=0.5 原有）+ autoSpeed double→0.4f（0x3ECCCCCD）；字节核对 autoSpeed/voiceETC/voiceMainChar=PC；旧 SP voiceVolume 2/3 覆盖 0.6 例外（记录）；
- ring 102f→103f；面板 16f 排程；轮换门控仅帘子；inSkinshipFromAdv=advMode；tag prune。

### 3. 仍未做（合并前/后续）
- 真实 ADV 流程实机验收；A4 full 新装/清档复核；
- B2 history scene 索引/flags 快照；B3 rdscene 越界/rdfile 251；B5 0001 样本/逐字节回写；B6 缩略图真机；
- @d40/多 diff 设备实测（数据已定位：hit_arm_l[2] @d40 わくわく loop；hit_head[2] @d45/@d50/@d54；r48b 28/30 次未命中坐标）；
- 旧 SP voiceVolume 2/3→0.6 迁移（或记录）；
- D flick/pointer（~1.5–2 天）；E 星屑/圈/拖尾官方粒子、口型精化、18b/物理/legs/draglimit（长期）。


## 十三、EX664 已知差距（R19/R20；v6d 已并入 main）

> temp/pc-align-2 = 42635c5 -> dea34c0 -> ad0382d -> b8cae0d；merge e600569（EX664，full 25607BC2 / 1,621,363,505）；emulator accept 7/7（r52）、crash 0；平板离线未装。详细过程 [PC_ALIGN2.md](PC_ALIGN2.md)。

**已做**：A2 fromAdv 禁点脸/摸头；A3 fromAdv 日历/隐藏好感条；A4 无存档 0（fresh 实测 C）；A5 --ei fromadv 1 等价；B1 configDefaults 51+autoSpeed 0.4f；B2 PC 旧 history 读→写保真+快照；B3 rdscene/rdfile 越界保留；B5 PC 0001 读→写 slot1-5 零字节差、history[0..22] 全同、pcsave --check problems=[]；ring 103f；面板 16f 排程；门控仅帘子；skinPanT0；tag prune。

**已知差距（不得称逐字节无损/缩略图已验/纯 Android 存档已验）**：
- B2 costume 分轨：PC flags0/history.costume_00=game 位、sysflag0=sys 位；Android flagsOf=game|Flow.sys 合并 -> slot0 0x9->0x7fff（slot3 0x660f 未重存保留）；新历史 cbits=live sys；selidx 恒 0（PC -1/0/1）；Flow 分轨未做。
- B2 A 入史时机：PC 离开场景才入史；Android 进场景即入史 -> 含当前（PC+1）；load->save 可能再追加当前（+1 漂移，未验证/未修 guard）；PC 旧 history 逐条保真。
- B2 B start：PC=本周目起始场景；Android=storage+target（当前）-> PC 读 Android 档丢本周目起点。
- B2 C playTime：PC=槽 playTime+本次；Android=0000 sysflag 基准+本次（B5 6637->33864，旧档载入跳变/串档）。
- B6 缩略图：loadslot+saveafter 路径全 0（无菜单抓帧缓存 -> hideUIForCapture -> capture 2400x1080 -> 900ms 无回调）；PC 旧档重存缩略图变空；正常菜单 SAVE 未验。
- B3：rdscene/rdfile 越界保留为代码级；未 saveSystem 0000 逐字节。
- 纯 Android 自造 0001：saveslot 在 fastboot/room sceneKey 空未生成；仅 PC-load->save 路径。
- @d40/多 diff 设备未抓（数据/逻辑已核：pmcl_003 @d40 loop；pmch_003 @d45/@d50/@d54；tagDiffs additive/作者 loop/endReact 只停 lastTagDiff=PC）；r51d 各 16 次未命中。
- -Suits 15/15：脚本坐标偏移（emulator 2400x1080）FAIL，非代码回退；ad-hoc 真坐标 14 次切换全 PASS；正式 15/15 待平板/修脚本。
- 未实机：真实 ADV/sel_skin（仅 --ei fromadv 1）；旧 SP voiceVolume 2/3 未迁移；skinPanT0 未量测；平板未装 v6b-v6d。
- D/E 长期：flick/pointer（~1.5-2 天；PC 无独立 reaction，flat 6x100ms 微动自加待 flick 后移除）；星屑/圈/拖尾官方粒子、口型精化、18b/物理/legs/draglimit。


## 十四、EX665（temp/pc-align-3 1–4 批，2026-12-29；已并入 main）

> `e778527`（flick/微动/触摸/帘子）→ `ce89a82`（P1 + 40f/出区/fukivoice/@d40 实证）→ `d869526`（FxRuntime）→ `60233e3`（口型 + R25 P2）；main `60233e3`；full `5F417D2343B663FA2AB5F6A92CB49765` / 1,621,389,569 B；debug `A4BFB4A1DF20D4BFF9C026916E3436FA`；emulator debug accept 7/7（log_r67_accept2）、crash 0；full 安装 emulator MD5 匹配 + 启动正常（r68_full.png）；平板 unauthorized 未装。详见 [EX665_NOTES.md](EX665_NOTES.md)、[R24](R24_eluna_fx_correction.md)、[R25](R25_ex665_fxruntime_review.md)、[R26](R26_ex665_lip_review.md)、R22/R23。

### 已做
- **flick 绑人物长按/拖**（背景起手仍相机）：7 条 flick diff per-diff 动态权重；PC pollingTracking 全套（base/delay 低通 10/passedFrame、dtl=cos/sin·mag、ofs=head→1 否则 3 + |deg|45..135→+1、tchMulCrnt 5×7、释放 /6）；阈值 `10/5/4/4 × √0.7 = 8.37/4.18/3.35/3.35` 舞台 px（R22 更正 mZoom=0.7）；modeFix 与松手 act 共用；不占 diffVal/lastTagDiff/tagDiffs/endReaction。
- **微动 6×100ms 默认关**（`--ei reactmicro 1` 才开；18d-2a 自加，PC 无）。
- **触摸状态机**：hold 300f 必须 modeFix（未 modeFix 挂起，modeFix 后 fire）；出区 30f 清 touchName/isTracking/拖尾；松手 `modeFix && skinReacting` 不重复 fuki/release；**held endReactWait 40f**（>41f≈683ms → endReaction + swipe_effect 跟手、base=当前点、反应中冻 flick）；未按住 150f=2.5s。
- **FxRuntime 官方粒子**（R24 eluna `emote.rs:6126-6767` 口径）：touch_effect/swipe_effect/swipe_release_effect；sprite=MotionDoc.parts；粒子 trigger1 边沿 N=20 / trigger0 首颗 1.5f；出生 particle=1 圆盘 sqrt(rand)*16×zoom（touch 16 / swipe·release 22.4）、particle=2 ±16；flyDir1 径向/0 发射器角；旋转 rand(amin,amax)；speed raw（`fxvel`）、child×s（`fxchild`）；寿命=child lastTime；inheritOpacity 仅≠0 → star 0.188、L0/L1/L4/L5=1.0；maxNum/出屏 5% 闩锁（`fxdel`）；**content 空 ⇒ 不画不回收**（release L5 t21/L3 t30/L4 t31；`fxlife 1` A/B）；bm 16/17/19(DST_COLOR,ONE_MINUS_SRC_ALPHA)/20；color=-1 当白；层序/创建序；overlay+GL 双路；`--ei fx2 0` 旧近似；release draws 63/103/102/80/20、touch 23/23/23/2/1、drag 六色+flash 1.5f/颗。
- **口型**：PC SkinVoice 帧计数（首帧 immediate、`end||itvl>5|||Δ|>1.0`、end→0 必发、prev 仅发送更新、itvl 仅发送清零）；hide start/done、reset/enter、退出、换装(flat+legacy) stopFukiTalk 必发 0；ev==null live **单槽 latest pending** + 首 tick 按 frameNow 重放；face_mouth×口パク变量绑定层+type3 已实现（日志核对 @m27→口_怒、@m1/2→口_笑、@m3→口_怒、@m13/9→口_特殊3、@m20→口_哀、@m4/38→口_基礎；**悲しみ=0→口_基礎；口_哀=20@上目不安/@o1 motion_01**）；mesh t=face_talk×12 逐档（0/1/3/4/5→t0/12/36/48/60；icon 0016/0017、frame 插值、mesh null identity）核对；`--ei flatlive 0` 静态口型仅 live（stored）；`--ei flattalk/flatmouth` 调试。
- **帘子 hide-done resume**（+351ms；remaining 不重置）；**R25 P2**：release/kick/出区/UP 清旧拖尾（fxRt.resetDrag）、overlay 气泡→FX。
- **真实 ADV 入口**：`--es scene sel_skin_01.ks` → loadScene → openSkinship(fromAdv=true)（ADV 尾 `to_skinship`→sel_skin_XX 同路径）；`fromAdv=true saveTier=2 → koukando=2 poseTier=2 calendarDay=1`；r66_realadv.png=DAY 1/MONDAY+无好感条。整段日程 UI 到日终未走（备注）。
- **@d40/多 diff 实证**（`--es fukivoice`）：@d40 arm_l pmcl_003 → わくわく loop；取消 `after: diffs=0() lastDiff=loop`（loop keep）；pmch_003 → d45 びっくり(小)/d50 うつむき/d54 ぶりっこ 三 diff 并存；取消 `after: diffs=1(うつむき)`（只移 latest，旧 diff 继续；finished-zero prune）。

### 已知差距 / 未闭合（不得称“官方逐帧一致/口型已对拍”）
- **FxRuntime 近似**：overlay 的 bm17 加法/bm19 乘算只能叠 overlay 已画或同层（不能点亮角色/场景）；GL 真混合但 FX 在 flat 角色之下（`uioverlay 0` 仅 A/B）；**color 缺省（无 color+bm17）白 vs 0.5 灰待核**（若 0.5 灰则 touch L1/L2、release L0-L2 环偏亮约 2×）；**child/速度是否×1.4 待录屏对拍**（默认按 eluna 不乘，`fxchild/fxvel` 可调）；出屏删点+5% vs eluna 子包围盒 strict；trigger=0 固定 avg、flyDir0=0°（本数据无差）；inheritAngle/tri_volume 未实现（数据全 0）；rapid re-tap 覆盖旧 OneShot；PC 录屏逐帧对拍未做；平板 60fps/GC 性能未测（release 峰 103 draws + 60 parts/帧；emulator 正常）；legacy/fallback 仍旧近似（FxRuntime 仅 flatroom）。
- **口型**：`flatlive=0` 静态无口型（口型仅 live）；fuki show 17f 不 emit → 首值约滞后 17f（PC 帧 0 起）；mesh 未与官方录屏逐帧对拍；pose 切换基准=仅随 face_talk 时钟（采样器不复位）；“语音停”以 endReaction/hide 近似；close 层仍在 FX 下（PC close 12 最上）；emulator 房间帧 ~10–20fps 导致 emit 调用间隙（真机 60fps 每帧；采样按 frameNow 重放等价）。
- **验证/环境**：full release 无 canvas 日志 → `accept_skinship.ps1` 需 debug lite（full 仅 MD5/启动/截图验证）；平板 unauthorized/离线未装 EX665、60fps 未验；`-Suits` 正式 15/15 待平板/修脚本；PC 录屏对拍（flick/粒子/口型）未做；`swipeDist/swipeDeg/checkSwipe` 未搬（记录）；legacy 兜底旧阈值/旧近似（`fx2 0`）；save 既有差距（costume 分轨/入史+1/start/playTime/B6 缩略图/纯 Android 0001）未动；旧 SP voiceVolume 未迁移；skinPanT0 未量测；物理/18b/legs/draglimit 入短期。


## 十五、EX666：EX665 性能修正 + 平板验证（2026-12-29）

> 用户反馈“改完后有点卡”。main 追加性能 commit（FlatEmoteRenderer/FlatEval/FxRuntime/StageRenderer）；full `9411676C0A62779267D353F9D713EEAD` / 1,621,389,942 B；debug lite `BC459A4BB6FCA49E49E8A012FD09F6A2` / 441,230,689；平板 BAH3-W59 已装且设备 MD5 匹配。

### 定位
- **同一份 EX665 全量**：emulator 旧实例（运行 ~1.5h、多次安装/测试后）idle `frame avg 36–70ms / p95 105–112ms / over32=100+`、`fps 呈现 10–14`；**重启 emulator 后同一包** idle `avg 6ms p95 10ms`、2×swipe+release `avg 6–7ms p95 12ms`、3.5s drag `avg 7–8ms p95 13ms`、`over32=0`、`fps 呈现 58.8` → **旧 emulator 实例/宿主拖慢**，不是 EX665 固有帧开销。
- **平板当时仍是 EX663**（`7fabe1d5…`，2026-12-28 11:36 装），未装 EX664/EX665；因此当时平板上的“卡”不是 EX665 引起。

### 低风险性能修正（不改变行为口径）
- `FlatEmoteRenderer.pollFlick`：dtl/mul 衰减 <0.002 直接归零（原 /6 永不归零）；`active` 只看 `flickTracking || dtl!=0`（释放后 `flickMulCur` 会继续向 row[ofs] 收敛为非 0，旧条件导致永久 active）→ 停止 `flick track` 每 12 帧永久日志、`FlatEval` 空闲仍评估 7 条 flick diff；`flickWOut` 复用避免每帧 `FloatArray(7)`。
- `FlatEval`：`flickOn`（7 权重 |w|≤1e-4 时跳过 7 条 flick 推进/评估；flick diff out 为常量，跳相位不改变结果）。
- `FxRuntime`：`evalOneShotAt`/`dragDraws` 同帧内按 `(childObj,childState,age)` 缓存 `MotionDoc.parts`（release L3/L4/L5 各 20 颗同龄 → 20 次 parts → 1 次/色；touch 20 星 → 1 次）；`appendParticleDraws` 增加可选 cache 参数。
- `StageRenderer.drawFxDrawsCanvas`：复用 `fxSrcRect/fxDstRect`（原每 draw 新建 `Rect/RectF`，release 峰 103 draws/帧）。

### 平板实测（BAH3-W59；2000×1200 横屏；EX666 全量）
- **EX663 基线**（装前）：idle `avg 15ms p95 18ms max 24`；2×swipe `avg 15ms p95 18ms over32=0`。
- **EX666**：idle `avg 15ms p95 18ms max 20`；2×swipe `avg 15ms p95 19ms max 27 over32=0`；3.5s 人物拖拽（flick+swipe_effect 拖尾）`avg 15ms p95 18ms max 19 over32=0`；`flat: live draw=7–8ms`；release `fxreport release done t=35.09 emitted=60 removed=40 alive=20 hidden=2`；`flick decay done`；crash 0。
- **`-Suits` 15/15 PASS**（平板，正式；`r69_tablet_suits.log`）；**`accept flat` 7/7 PASS**（平板，正式；`r70_tablet_accept_flat.log`）；设备 base.apk MD5=`9411676c…` 与本地一致。
- 结论：EX666 在平板 60fps 稳定；触摸/拖尾/release 无 jank（over32=0）。

- **R27 复核**：4 项修改正确/低风险/无行为回归（flick 偏差 ≤0.06°/≤0.003°；parts 缓存局部只读；Rect 仅 UI 线程）→ 通过。
- **证据归档**：`r71_tablet_perf.log`（=`r71_tablet_perf_ex666.txt`，平板 raw：frame/live/fxreport/flick decay）、`r72_tablet_md5.txt`、`r73_tablet_crash.txt`、`r72_emu_perf.log`（24KB，fresh emulator-5554 + EX666 full，local=9411676C=device 9411676c；冷启+预热 run2 raw）、`r73_crash.log`（平板/emulator crash raw 空 + crash=0/FATAL/ANR=0）。
- **emulator fresh 复测（EX666 full，预热 run2）**：idle `avg 7–8ms p95 16–17ms max 23–26 over32=0`、`fps 呈现 59.0–59.1 / 逻辑 60.0–60.1`；2×swipe+release `avg 9–11ms p95 21–23ms max 43ms over32=4–6`（该 256 帧窗口含 release 峰，`fps 呈现 51.6`）；3.5s drag `avg 10–13ms p95 20–23ms max 27–36 over32=0–1`；`flat: live draw 5.5–8ms`；release done / flick decay done / touch done；crash=0。**与 §十五早先 fresh 记录（6–8ms/58.8fps/over32=0）方向一致，release/drag 窗口有宿主/时间差异（本次 over32 最高 6），raw 如实保留**；旧实例 36–70ms 的 raw 未归档（进程退出无法复现，仅保留 §十五 数字）。
- **`hidden=2` 已核（非计数错误）**：`MotionDoc.sample` 对非循环状态把 `t≥lastTime` 钳到 `lastTime−0.001`；`swipe_release_effect.lastTime=31`。L5 空帧 t=21(<31)→hidden#1（实测 t=21.4/21.0）；L3 空帧 t=30→hidden#2（t=30.5/31.0）；L4 终止空帧正好 t=31=lastTime→被钳到 30.999，内容一直“在”到 OneShot 结束→不 content-end。L4 粒子 t=10 生、child life 23→t=33 removed 20；L3 星 t=21 removed 20；L5 环 t=21 被 gate 冻结 alive 20 ⇒ `emitted=60 removed=40 alive=20 hidden=2` 自洽（平板/emulator 两处一致，endT=33）；观感 t≈31 起 L4 环已不可见（`ring_2` L1 止 t=19、L0 t=22 opa→0 → **t=31 仅约 2.8% 环、t≥32 不可见**），“31f 后静默”成立。若要 hidden=3/严格 t=31 截断可在 FxRuntime 把 t≥lastTime 当 emitter 缺席（纯日志/回收口径、无视觉变化）；为保 EX666 APK 身份（full 9411676C/lite BC459A4B）本轮不改，记下一批。
- **证据限制（R27 §7/§8；2026-12-29 19:42 平板重连已补 r71b）**：平板 `r71_tablet_perf.log` 含 release/flick 窗口（avg 15 p95 19 max 22–23 over32=0）；**`r71b_tablet_idle_drag.log` 已补**（平板 EX666，MD5 9411676c… 匹配）：idle `avg 15 p95 18 max 20 over32=0`、`fps 呈现 60.0 / 逻辑 60.0`；3.5s 人物拖拽 `avg 15 p95 18 max 22 over32=0`、`flat live draw 8.3ms`；EX663 基线 15/18 仍为 docs/实测口径（无 raw）；emulator 冷启首轮 idle avg 11–12ms p95 24–28 over32 1–3 fps 49–55（冷启偏慢），预热 run2 如上；旧实例 36–70ms raw 未存（进程退出，仅 §十五 数字）。
- **P3 待下一批**：3 条注释（flick diff out 恒定前提、partCache 局部只读、drawFxDrawsCanvas 仅 UI 线程）已记 EX665_NOTES，改动需重建→APK MD5 变；Draw 池化/长稳 GC 长期。

### 仍未闭合（承 §十四/R26）
- 平板逐项复验：面板 16f 排程、门控 12s、fromADV 真实日程、口型逐帧、flick 观感/PC 录屏对拍；平板 perf 仅在 room idle/touch/drag/release 采样（`frame` 256 窗口），未做长时间 GC/热稳定测试；emulator 旧实例慢的原因未定位到具体宿主资源（重启即恢复）。
- Fx/口型/存档/验证其余差距同 §十四、[短期计划.md](短期计划.md) §G/§I。

## 十六、EX667（2026-12-29 晚，main 5a8e69d = 31cac7a + 5a8e69d）

用户五项：① 长按人物结束后快速长按误入拖动；② 帘子落下来停止时间长；③ 人物说话时对话框 PC 不是纯白（后澄清：气泡背景有灰色规则半透明点；文字色不改）；④ 档位变化时切换动作逻辑不一样；⑤ 补未做代码。R28 规格（`work/flat_review/R28_ex667_spec.md`）→ 实现 → R29 复核（`work/flat_review/R29_ex667_review.md`；① ② ③ ⑤a ⑤b ⑤c 通过，④ 首次需修 → 方案 B 回退后通过）→ 可合并。

### 1) 误拖（`skinReactConsumed`；对照 PC 11288-11324）
- **根因**：reaction 中 DOWN 命中 `if (skinReacting) { endSkinReaction("touch"); skinTouchZone=null }`，但手势未吞；`skinOnChar=false` → 0.5s 内快速 press+move 的 MOVE 落进背景 drag 分支（平板旧日志 `drag start (non-character; flat camera)` → `drag end off=0.0,29.6`）。
- **PC 语义**：reaction 中 DOWN 仍播 `motEff.play("touch_effect",1)`+setCoord，然后只 `endReaction()`（不建 touchName/base、不抽 fuki）；MOVE 因 touchName==null 无角色分支；UP 需 touchName!=null；PC 房间无背景相机拖动处理器 → 该手势 PC 全无动作。
- **修法**：DOWN 新按先清 `skinReactConsumed`；命中 reaction → endSkinReaction + skinTouchZone=null + `skinReactConsumed=true` + 日志 `skinship: reaction consumed touch`；MOVE 在房间分支最前 `if (skinReactConsumed) return true`；UP 首判 consumed → 清标记 + skinHoldGen++ + 吞掉；touch_effect 仍在 reaction 分支前执行（照播）。背景 z==null 且 reacting 时 PC 也 endReaction、flat 仍仅 z!=null → 记录不本轮改。
- **实测**：平板 `log_r74_tablet1.txt`：hold 5.6s → `hold 300f reached but !modeFix → kick pending` → 松手 fuki pme_001 → 0.5s 内 press+move 300ms：`touch fx at 480,137` → `reaction consumed touch` → `reaction-consumed touch UP swallowed`；无 flick down/modeFix、无 drag start/drag end off、无 hold/petting/fuki/swipe；随后 tap 正常 flick down+fuki。emulator `log_r74_item1.txt` 同。

### 2) 帘子全屏停（249 → 218–221ms）
- **旧**：show done 341ms → switch 173–210ms（7 polls×30）→ hold 33 → hide start 590ms = 全屏停 249ms。PC（11586-11645）：show 20f≈333 → case2 下一帧 createEmtObj+updateCurMot（全屏阻塞）→ case3 再下一帧 hide 21f≈350；全屏静止 ≈ create + 1–2 帧，无显式 hold。
- **修法**：首轮 40→5ms、show 满 20→5ms、switch 轮询 30→5ms；hidden WebView `changeSuit` 从 switch start 延到 switch done（失败/回退分支先补发；回滚 note 分支发 curCode）；hold 33→16→**0**（实测 hold16 全屏停 234ms > 220；flat switch 已含 create，hide 起点=switch 完成后下一 GL 帧=PC case3）。
- **实测（平板 hold0 版，`log_r74_tablet3.txt`）**：ac show done 313 full=1 → `flat: load inflateParse=112 eval=30 texDecodeUpload=56 total=198` → `switch ok total=201` → suit switch done after 38 polls (190ms) → hidden changeSuit sent after switch done → hold 0 → hide start 534 = **221ms**；ab show done 324 → switch 196 → hide start 542 = **218ms**。show 期无 `flat: switch`；hide 350/SE 一次/500 淡入/圆圈/fallback/poseFreeze 到 hide done 未破。
- **未闭合**：目标 180–200 未达（switch 196–201 为主项，余 ~16ms 为 UI→GL 请求帧；再压需 GL 同帧触发 switch 或 show 期后台预读，未做）；show done 313–324 ≈ 19f（PC 20f=333），full=1 全盖不提前切；ac 221 超 220 允许 1ms；--ei flatsuitfail 1 回退注入未加（fallback 逻辑未改）。

### 3) 气泡背景点阵（文字色按用户要求不改）
- **用户澄清**：文字颜色不改（回退 4 处到 `0.61/0.61/0.94`；PC `printText` 12110-12111 `setColor(4281348144)=0xFF303030` 深灰 → 记录为已知差异/用户选择）。
- **气泡**：PC `motFuki.setOpacity(207)`（207/255≈81%）；flat 同样 207/255。用户说的“灰色规则半透明点”= `fukidashi` icon 0017 底图**自带的灰白渐变+规则点阵**（放大 `work/flat_impl/_fuki_icon17_amp.png`：y≈62/96 两行、x 间距 32、原对比仅 1–2 级）；平板 2.08× 双线性 + 207 半透明把点洗淡 → 看起来纯白。
- **实现 A（保守）**：StageRenderer `fukiDotOverlay` 从 `motionPageBitmap("pm_skinship","tex#001")` 的 0017 区域做局部高通 `d=min(dH,dV)`（±2px，阈值 0.8）→ `a=((d-0.5)*22).coerce(0,64)` 深灰 0x1C1C1C；仅壳体内区（x14..w−12、y0.34h..h−10）、随壳变换/207、不动渐变/阴影/文字；缓存 bitmap；每帧 +1 drawBitmap；`--ei fukidots 0/1`（默认开）；日志 `fukidots: overlay ... dotsPx=287`；仅 overlay/Canvas 路（GL 回退 `uioverlay 0` 无点）。
- **实测**：`r74_tablet_dots1.png`（开）vs `r74_tablet_dots0.png`（关）+ `*_crop2.png`：开时壳内下缘两行规则小点可见、关时基本平滑；文字=原浅紫。
- **未闭合**：增强 ~10×（1–2 级→12–20 级暗化）可能比 PC 明显 → 等用户 PC 实拍调 gain(22)/cap(64) 或默认关；GL 回退无点阵。

### 4) 档位变化→动作（主流程一致；同姿势 no-op 精确对齐回退为已知差距）
- **与 PC 一致（核过）**：`likeList=[bad,normal,good]=C/B/A`；`StandbyTimeline` 每档 5 姿势、loop 全档共享 `待機ループ02`（tier 变不重启 loop）；tier 变 !reaction：`getStandbyTimeline()` 默认 init=true → refill/prev=-1/新 wait → 新档 main 从 0 播；reaction 中只换 tier，endReaction 用新档+init 随机；rotation 用当前档、排除 prev；endReaction 新随机可重复；`koukando` 只属面板。平板日志：`tier -> 2 (from 0; PC 11077-11109 getStandbyTimeline(init) in-place switch)` → `pose -> 4 (好感度A待機ポーズ04; tier change random (PC init: prev=-1); wait=9000ms; lotCt=1; base=4; prev=4; list=[0,1,2,3,-1])` 与 PC 公式一致。
- **尝试/回退**：真实窄差=同姿势且旧 main 仍在播（endReaction 抽同姿势 1/5 且距上次 pose 切换 <52f≈0.87s）：PC `_playTimeline` 同 label 时 no-op，flat 重建+seek0。首次实现 `keepPoseMain`/同 label no-op → R29 实测**中性回归**（RESET 清 ordinaryTargets+共享 19 变量压 0；旧 main 过末帧后不再下发 → head/eye/brow/mouth 停 0 ≥0.68s，直至下次切换）；**方案 B 回退**：`stopTagsReset()` 无参总是清 targets/重置 main/seek0，`switchStandbyPose` 总是 build/seek0 重播（=EX666 行为，同姿势 ±1–2° 回摆、无中性）；保留诊断 `same-as-old-pose`/`mainElapsedBeforeReset`。PC 同 label no-op 与“换新姿势时旧 main 续播”未精确对齐（需 PC 多 main 逐帧录屏/NUT），列已知差距。
- **实测**：emulator `log_r74_item4.txt`（12 次 2 次 same）、`log_r74_defer2.txt`（reaction 中切档→endReaction C02）；tablet `log_r75_tablet_item4.txt`（10 次 2 次 same=1，reset t+1..40 沿 pose、无全 0；t+40 head_UD 14.9/16.34 等）；emulator `log_r75_emu_item4.txt`（8 次 3 次 same=1）。

### 5) 补未做代码
- **⑤a FxRuntime 严格 `t>=lastTime`**：`evalOneShotAt` `stateEnd=doc.stateLastTime`；`strictEnd=(!lifeMode && stateEnd>0 && t>=stateEnd-0.0001)` → parts 空；`prevActive/pruneKeys`（strict 首帧把上一活跃 emitter（release=L4）不画但按寿命回收；L5 早结束冻结）；日志 `fxreport ... state end`；emulator `log_r74_5a.txt`：live release `done t=37.485 emitted=60 removed=40 alive=20 hidden=3 endT=33`；frozen t30 draws=20 / t31 draws=0；`--ei fxlife 1` 旧行为 A/B；touch done hidden=1。末帧有效状态才会 1 帧差（FX 无）。
- **⑤b 3 条 P3 注释**：`FlatEval.flickOn`（7 条 flick diff out=30 常量；数据变非恒定须取消门控）；`FxRuntime.partCache`（本帧局部、只读、Draw 不持有 Part/mesh）；`StageRenderer.drawFxDrawsCanvas`（仅 UI 线程；GL 走 drawFxDrawsGl）。
- **⑤c B2 存档**：history 入史改“离开场景”+去重（last.sceneKey==leaving 只更新 selIdx 不增；上限 50；load 后 adopt 清 curHistEntry；旧“进场景即 add”删除）；selidx=-1/所选 index（pickChoice 记 idx）；start=周目起点（新游戏首场景；读档=save.start；不再写当前场景）；playTime=槽基+本次（新游戏 0；读档 slot playTime；game 与 sysflag 同值）；costume 最小分轨：`GameSave.flagsOf`/`liveCostumeBits`/`apply`/history 只取 Flow.game 本局位（不 OR Flow.sys），sysflag 仅 mergeSysFlag 写（结局后跨周目，PC 对齐）。面板 15 格全可选无 costume 门控；gallery 用静态 `unlocks.json`（既有设计）。
- **实测（PC 0001 往返，emulator；`log_r74_b2.txt`/`log_r74_b2_new.txt`）**：push PC 0001+0000 → loadslot1 → saveafter1：historyCount **23**、history[0..22] 全同（scene/selidx 含 0/1/flags，costume_00 全 9）、start=**pm00_01.txt*start**、playTime=**6641**（=6637+4s）、slot0 flags.costume_00=**9**（非 0x7fff）、cur/arg/fileNo/timeOrigin/storage/target/point 同、slots1–5 与 PC 字节相同、slot0 其它差异仅 date/playTime；systemdata 差异仅 path/config.voiceVolume(SP)/sysflag.playTime=6641/lastSave/rdscene 合并；新游戏首场景：history=0、start=首场景、playTime=7、costume_00=9；pcsave --check 通过。
- **未闭合**：history 行号簿记/hasSelect/outline remove 未实现；costume 分轨后“未结局换装不跨周目”为 PC 对齐观感变化；gallery 静态 unlocks/面板无门控为既有；B4 60 槽/quickdata、B6 缩略图（普通存档路径）、纯 Android 0001、B3 0000 逐字节、旧 SP voiceVolume。

### 验收 / 包 / 证据
- **全量 EX667**：`pm-player-full-EX667.apk` **1,621,392,150 B** / `660062BDDCE5D508785D47380C7072FE`；平板 PSXBB21904901164 已装，设备 base.apk MD5 匹配；**accept flat 7/7 PASS**（`r76_tablet_accept_ex667_full.log`）；crash 0。
- **debug lite**：`4D8B64427CDEF2849C023EBD439322A0` / 442,082,119（全量 31cac7a 中间版 1,621,392,310 / C9BB1012…，R29 ④ 回退后重出 full 660062BD…）；平板 + emulator 已装同包；平板 `r75_tablet_accept.log` 7/7、`r75_tablet_suits.log` 15/15、crash 空/FATAL/ANR 0。
- **R29**：① ② ③ ⑤a ⑤b ⑤c 通过/可接受；④ 首次 keepPoseMain 中性需修 → 5a8e69d 方案 B 回退后通过；可合并（附已知差距）。
- **证据**：`work/flat_impl/EX667_NOTES.md`（含 R29 修订/附节）、`log_r74_*`/`log_r75_*`、`r74_tablet_dots0/1*.png`、`r74_*json`、`r75_crash.log`、`r76_tablet_accept_ex667_full.log`；`work/flat_review/R28_ex667_spec.md`/`R29_ex667_review.md`。

## 十七、EX668（2026-12-29 晚，main 417fa5f）

用户四项（22:01）：① 从菜单进入档位不是默认 0；② 帘子落下来停很久 + PC 确认按钮在帘子开始上升瞬间消失；③ 换装红色方框选中态切换时平移的曲线；④ 对话框背景仍不对，想把图片直接放上来而非不均匀色块。R30 规格（`work/flat_review/R30_ex668_spec.md`），实现，R31 复核（`work/flat_review/R31_ex668_review.md`；附 2/附 3 终签：①②③④ 通过，可合并）。

### 1) 菜单进房档位（用户 B：菜单上限也 0；来源对齐）
- **实测/根因**：标题到 ISLAの部屋（PC 0000 sys isla=21）：flat 原 `fromAdv=false saveTier=2 -> koukando=0 poseTier=0`、`tier->0`、pose C；当前档已是 0/C，与 PC 一致（PC 11453-11532：!fromAdv 读 sys isla -> likabilityMax=存档、tempLikability=0；fromAdv 读槽位/game isla、当前=上限）。用户看到的“不是 0”是上限/两张白脸（读 sys isla=21）。
- **按用户要求 B**：`!fromAdv`（菜单/标题进房）上限/当前均 0（只 C 一张脸；`r77_menu_C` 1 蓝脸+C 姿态）；`fromAdv`（ADV 进房）仍按槽位/game 档（`setisla 21` -> 2/2/2/A；`r77_fromadv_A` = DAY1 calendar + 好感条/脸隐藏 + A 姿态，不是 3 脸）；legacy 同 B。
- **来源修正**：`skinLikabilityNow(fromAdv)/hasSkinLikability(fromAdv)`：fromAdv -> `Flow.game["isla"]`（槽位）；!fromAdv -> `sys_isla?:0`（不回退槽位）；避免 sys/槽位不一致时错。
- **调试**：`--ei like 0..2` 仍强制（验收勿带）；`--ei setisla N` 仅调试（进房前注入 Flow.game[isla]；写档会带测试值，勿作产品路径）；真实槽位 isla>=21 未单独载入（setisla 同源）、legacy 未单测，记录。B 是用户选择的移动端口径，偏离 PC（PC 菜单上限=sys isla）；承 R26/R28。

### 2) 帘子全屏停 + 确认按钮（R29 口径更正：568ms -> 100-121ms）
- **R29 口径更正（重要）**：EX667 `hideNow` 只在 hide start+350ms 才 `setSkinshipChanging(false)`；`curtainTarget=if(skinChanging)`，帘子在 hide done 才升（hide 350 实际在 +884-1234ms）；`hide start-show done=218-221` 只是关确认/SE/淡入的时刻，**真实全屏静止约 568ms**，用户“停很久”的根因。R29 按 hide start 口径接受是错的。
- **EX668 修**：拆分 `skinChanging`（mode/poseFreeze，到 hide done 释放）与 `skinCurtainOn`（hide start 即升）：`setSkinshipChanging(b)` 同设两者；仅 hide start 调 `setSkinshipCurtain(false)`，hide 350ms 真实升起；hide done +350ms 释放 poseFreeze；失败/退出/legacy/reset 全走 `setSkinshipChanging(false)` + 清 `skinCurtainOn`。
- **预读**：show 起点（watchFlatSuitSwitch 同拍）worker 线程 `FlatBundle.load`（inflateParse）+ code 令牌；show 满后 `preload-hit` 只做 GL 侧（eval/纹理上传/release 旧）；show 满未就绪保持全屏等 <=400-600ms 回同步；失败/退出/连点丢弃+recycle；`--ei suitprefetch 0/1`（默认 1）；`--ei flatsuitfail 1` 实测（preload ok、switch zz FAIL -> restore 旧套 -> fallback WebView+curtain reset/SE，保持旧套）。
- **实测（平板）**：r77_showframe：`preload ok 125ms` -> `show done 344ms full=1` -> `preload-hit` -> `flat: load preloadHit=1 inflateParse=0 eval=38 texDecodeUpload=56 total=94ms` -> `switch ok total=98ms` -> `suit switch done 18 polls(90ms)` -> `curtain target 0` -> `confirm btn hide`（单行）-> `hide start elapsed=466ms` -> hide done `349ms` -> poseFreeze 释放；**真全屏停 = 121ms**（r76 前一轮 100ms）。show/preload 窗口帧 `avg16 p95 22 max133 over32=2`（133ms=switch 帧 1 次；基线 avg15/p95 22/max33/over32=1，preload 无新增尖峰；over32=基线+1 switch 帧）；hide 窗口同；vsync 60。
- **确认按钮**：PC `cursor` 的 `bt_circle`（cursor popup 子层；`param=1` 当且仅当 cosStat==1 && fcsCur!=crntCos）；确认 -> mode3/nextCos/ok -> case1 crntCos=nextCos -> **case2 create+updateCurMot，fcsCur==crntCos，param=0（圆钮关，全屏帘内，约 hide start）** -> case3 hide -> case4 hide done。flat `hideNow` 在 hide start 同拍 `setSkinshipUniformSameSuit()`（`bt_circle` 过滤；`confirm btn hide at hide start` 单行日志）；`r77_hide_400` 目视：帘已升约 1/8、红框 cell2、name 夏制服、无圆钮；hide 后红框选中格/无圆钮/name 新套；same-suit 再点不播 ok。
- **记录**：全屏停 100-121ms（目标 80-110；r77 121 略超约 11ms；worker 尚未预解码纹理，60-80 未做）；`r77_hide_*` 参考点归属（旧包/同行为）；suitprefetch 0/1 未单列 A/B；emulator 本轮不稳未复测（仅 tablet 主证）。

### 3) 红框平移（PC CursorMoveFrame=30f + easeOutQuint）
- **PC**：`cursor` motCur（normal 0051..0057 蚂蚁线 7 帧）；`cbFocusChange`（11877-11914）：旧格 `uniformNN.getLeft/getTop` -> 新格；`curParams.d=curMoveFrame`（`skinship_param.CursorMoveFrame=30f`=500ms）；`easeOutQuint`（11647-11672）：`t+=passed clamp d; ratio=t/d-1; quint=ratio^5; pos=c*(quint+1)+b`（快起步慢收尾）；`curEaseStat=1`；`sysse.play("cursor")`；滑动期间 cursor+name 播 hide、滑完（30f）才在新格 normal 出现；首次打开（old null）不滑；连点中途 from=上次目标（fcsCur）；确认打断动画（curEaseStat=0）；确认 SE=ok、选格 SE=cursor；same-suit 再点不播 ok。
- **flat**：`skinSelFrom/T0/30f`；`k=1+(f/30-1)^5`（Canvas+GL 共用）；坐标 `(642+(idx%5)*69, 276+(idx/5)*75)`（=selectwindow(292,60)+子层(-130,-56)+面板(480,272)，与 PC uniformNN 同源推导）；首开/重进不滑；连点 from 上次目标；确认/换套/watchFlatSuitSwitch 取消 pending name runnable；name+圆钮滑动期间隐藏、+500ms 新格出现；选格 `cursor`、确认 `ok`、same 无 ok。
- **实测（平板 log_r76_focus）**：f1.0 -> k0.150 pos(652.3,339.8)；5.4 -> 0.633；10.4 -> 0.880；15.4 -> 0.973；20.4 -> 0.997；25.4 -> 1.000；30 -> 1.000（cell6 642,351 -> cell2 711,276）；理论 f5=0.598/f15=0.96875/f24 约 0.9987 吻合；SE cursor/ok 次数、same 无 ok；确认分支取消 runnable（避免 hide 后圆钮回来）。
- **记录**：PC 红框 21f 可见+9f 空、popup 5f 渐隐，flat 30f 全程+立即隐（可接受，R31 核）；PC 实拍坐标/录屏未对拍。

### 4) 对话框背景：整张 0017 均匀烘焙壳图直接画
- **PC 资源核**：`pm_skinship` 的 `fukidashi` normal/show/hide 各 2 层（`icon1` type0 shell icon 0017 + `レイヤ1` type1），**无其它背景贴图**；文字=独立 ExConsole（0xFF303030，无底）；`motFuki.setOpacity(207)` 唯一透明，PC 背景=**0017 原图**（灰白渐变+自带点阵：y 约 62/96 两行、x 周期 32、对比 1-2 级）@207/255。
- **之前问题**：EX667 的 `fukidots` 只在下半/内区做局部高通叠小方块，看着是“不均匀色块”、仍不像。
- **EX668**：`fukiBakedShell` 对 **0017 整张**（407x115 RGBA，不裁内区）做整图遍历：排除边缘/文字/强渐变后 `d=min(dH,dV)*9 cap22` 只暗化点像素（alpha/渐变/阴影/边缘不动），单张壳图直接画（替代原 0017；207/clip/rotate/flip 保留；旧局部 overlay 删除）；`--ei fukidots 0=原 0017 / 1=1x 烘焙（默认）/ 2=2x`（`--ei fukibake2x`；2x=1x 增强后双线性放大）；GL 回退原图。
- **实测**：日志 `fukibake ... 1x src=407x115 out=407x115 dotsPx=371 avgDarken=10 maxDarken=22 bakeMs=25`（2x out=814x230 dotsPx=371 bakeMs=33；冷启 182ms 记录）；`r77_tablet_fuki_dots0/1/2.png` + `r77_dots0/1/2_crop.png`：dots0 平滑、dots1 整壳均匀点阵（左/中/右/上下/边缘；无局部块；渐变/阴影/边缘/圆角/浅紫文字/207 保留）、dots2 略大/软；文字在点之上；默认 1x 合适。
- **记录**：默认 1x/2x 与 gain 待用户 PC 截图定；2x 为后放大；GL 回退无烘焙；bake 冷启 182ms 一次（可预热/后台）。

### 验收 / 包 / 证据
- **全量 EX668**：`pm-player-full-EX668.apk` **1,621,394,612 B** / `22C398CF123AD951068C0ACE8212A52E`；平板已装、设备 base.apk MD5 匹配；**accept flat 7/7 PASS**（`r78_tablet_accept_ex668_full.log`）；crash 0。
- **debug lite**：`B4322097B1ADF47FD0EFD5417D9126B6` / 442,089,727（证据主包 F5FE05FB.../442,089,790 仅差 confirm 日志去重）；平板：accept 7/7（r77_accept/r77_final_accept）、-Suits 15/15（r77_suits）、crash 0B/FATAL/ANR 0。
- **R31**：①②③④ 通过；可合并（附已知差距/记录）；含 R29 ② 更正（568 -> 100-121ms）。
- **证据**：`work/flat_impl/EX668_NOTES.md`、`log_r77_showframe.txt`、`log_r77_tablet.txt`、`log_r77_fail.txt`、`log_r76_tablet.txt`、`log_r76_dots.txt`、`log_r76_focus.txt`、`r77_*`/`r76_*` png、`r78_tablet_accept_ex668_full.log`；`work/flat_review/R30_ex668_spec.md`/`R31_ex668_review.md`。
