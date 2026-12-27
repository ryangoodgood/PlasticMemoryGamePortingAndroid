# PC 口径临时包（temp/pc-align）改动与未对齐项

- 分支：`temp/pc-align`（从 main EX662 `55e614a` 切出；**不改 main**）；日期 2026-12-27/28；debug lite `E6BD1864…`（最终以消息 md5 为准）。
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
| reaction 表现 | 官方 reaction 帧动作+表情 | 6×100ms 微动近似（EX656 起未变） | **未搬**（缺失功能，非 timing） |
| flick / pointer 跟手 | override 11916-11978；WebGL __native.pointer/__dyn.flick | 未搬（仅拖拽 charDx/Dy+相机） | **未搬**（缺失功能） |
| 换装 334ms diff 淡出完整性 | 完整 334ms fadeOut 旧 diffVal（旧模型在 333 销毁） | 淡出作用于旧 eval 到 switch 时刻（elapsed 237–338ms<334 → 通常未走完即被新 eval weight 0 取代；cut 时 w≈0.1–0.3，小台阶） | R13 记录；要严格需延迟 switch 到 ≥333 或旧 eval 保留到 hide（复杂/风险，未做） |
| 换模型时刻 | show 完 333ms 才 destruct/create | switch 在 elapsed 180–338ms（帘子约 54–100% 时换） | 记录；帘子全落后 hide 仍 366ms 起（max(333,elapsed)+33） |
| 500ms 淡入起点 | updateCurMot 在换套时（≈333ms）开始 blend 500 | hide 起点（max(333,elapsed)+33，通常 366ms；慢机 531ms） | R13 要求移到 hide/cut；比 PC 晚 ~33ms（设备） |
| 新句/双复位旧 tag main | PC 旧 main 残留：共享变量命令被 RESET/pose 接管后不生效（等效） | stale 规则：owned 变量 skip；非 owned 残留继续 | ≈PC；非 owned 残留极少数变量 |
| @d 多 diff | PC 只停最新 diffVal（旧 tag diff 残留继续） | 同 PC：只移除 lastTagDiff；更早 tagDiffs 继续 | 对齐（PC 口径） |
| fromAdv 点脸改档/好感条/日历 | PC tempLikability 与日历/好感-1 联动 | 临时包：point 脸可改 koukando（flatTierCur 同步）；无日历/无 −1 | reviewer B 记录，不阻塞 |
| fromAdv 无存档兜底 | PC 存档档位（无存档→?） | 无 like/无 fromAdv → 0；fromAdv → tier（tier 计算同 EX660：!hasSave→2） | 记录 |
| draglimit | PC 夹取 | 默认 1 近似；2 实验近似 | 记录 |
| 18b 残差 | 官方 | C00 t181 UD max11/>8=3、A01 t16 等；legs zone 默认取景在屏外 | 记录（见 S3_2_NOTES §6-10） |
| 口型/标签/静态门禁 | 官方 | EX655/656/659 近似；@m/@d/@o 映射 | 记录 |
| 轮换 wait/袋 | PC 袋清空+5/7/9s | flat refill bag+5/7/9s | 近似一致 |
| 退出/触摸 UP | N/A | EX661 swallow 保留 | 已修 |

## 四、备注
- 平板未连接/未碰；全部 emulator-5554 验证（2400×1080，flatclock=1 → 4 tick/帧；armtrace 样本 dt=4 tick，per-tick 判读）。
- 临时分支 commit 仅在 `temp/pc-align`（main 不动）；`work/` 被 .gitignore 忽略，本文件与日志未入库（需要可 `git add -f`）。
- 验证脚本：`work/flat_impl/r27b_pc.ps1`、`r28_r13.ps1`；日志 `log_r27_*.txt`、`log_r28_*.txt`；build `build.log`。
