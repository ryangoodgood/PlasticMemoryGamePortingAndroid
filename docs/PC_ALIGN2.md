# task-46（temp/pc-align-2，v6 WIP）：fromADV / 存档 / 时序 / flick 评估 —— 完成与未完成清单

- 分支：`temp/pc-align-2`（从 main c26e8ce 切出；main 未动）；commit 见 log；debug lite `4317A4C4973B771FBDA4A8D4C8D251CA / 23:24:26 / 440,120,166`。
- 本轮完成（代码 + 构建 + emulator 验证）：**A2 / A3 / A4(代码) / B1**、**ring 103f**、kick 核对结论（不改）；A5 用 `--ei fromadv 1` 调试验证（真实 ADV 流程未走）；其余（B2/B3/B5/B6、C 其余、D、E）见下「未做/记录」。

## A) fromADV
- **A2 fromAdv 禁点脸/摸头改档（已做+实测）**：MainActivity tapAt `tier:` 分支 `if (inSkinshipFromAdv) log ignored else select...`；StageRenderer.selectSkinshipAffection / bumpSkinshipAffection 内 `skinFromAdv` 早退（双保险）。实测（`--ei fromadv 1`）：点脸 → 仅 `affection face ignored (fromAdv; PC: 仅 !fromAdv 才响应改档)`，无 tier 变化；摸头 fuki 正常（`fuki zone=head … good/hit_head v=pmah_001`、`flat: react start`）；normal（`--ei like 2`）点脸 `affection face -> 0 (limit=2) (flatroom tier→0)` + `tier -> 0 … in-place switch` 正常。
- **A3 fromAdv 日历 + 隐藏好感条（已做+实测）**：PC setCalendarVar 11539-11556；StageRenderer 新增 `skinFromAdv/skinCalendarDay`（`setSkinshipFromAdv`/`setSkinshipCalendarDay`），`gaugeParams` fromAdv → `calendar_visible=1, mumber=tempDay, week=tempDay%7`；!fromAdv → `koukando_visible=1, koukando, koukando_limit`。源码数据链：`skinship_mode/normal` 的 `normal` 层（src cal_skinship_onoff → cal_base_onoff[param calendar_visible] + cal_base_skinship[Day(mumber)/week(week)]）与 `koukando_onoff` 层（src 好感度調節）由 MotionDoc.parts 参数展开 → **无需额外绘制**。实测（`--ei fromadv 1`，`r46_fromadv.png`）：左上显示 **DAY 1 / MONDAY** 日历徽章、**好感脸/刻度隐藏**（对比 `r46_fresh.png` 正常显示蓝脸+刻度）✓；`r46_fromadv2.png` 点脸后仍为日历、无好感条；day 来源 `ScheduleStore.currentDay()`（PC tempDay=schedule_day+1，1..23）。
- **A4 无存档兜底 2→0（代码已改；设备分支未触发）**：`!hasSave -> 0`（openSkinship tier 计算）+ `!hasSave2 -> 0`（另一处）。⚠️ emulator 上 `pm clear` + 删外部 files 后仍走 `migrate: SP + unlocks.json → save/0000`（`seen bits … isla=21`）→ `hasSave=true`、`saveTier=2`，未能构造真正无存档；需新装设备/彻底清空 legacy（unlocks.json/SP 迁移源）验证或代码审计。
- **A5 fromAdv=true 日志**：`--ei fromadv 1` 调试 extra（`advMode = fromAdv || extra`）；日志 `flatroom: enter tier pc-align fromAdv=true saveTier=.. → koukando=.. poseTier=.. calendarDay=1 (calendar_visible=1, koukando hidden)`；真实 ADV/日程进房流程未跑（emulator 无 ADV 流程；`--ei fromadv 1` 为等价 fromAdv 验证）。

## B) 存档
- **B1 config 缺省 + autoSpeed（已做+设备字节验证）**：`assets/config/save_index.json`（+ gitignored `assets_lite` 同步）`configDefaults` 36→51：补 15 项（PC r41 样本）：`voiceETC=1`；`autoSaveEvent/autoSaveScene/autoSaveSelect/autoStopSel/bgmDown/seDown/seDownLevel/skipStopEve/skipStopEye/skipStopMov/skipStopScn/skipStopSel/systemVoice/vibration=0`（autoSaveMode=1、bgmDownLevel=0.5 原已在 36 项）。MainActivity.saveCfg `autoSpeed` 改 double 计算 `(1.0 - autoWaitMs/2000.0).toFloat().toDouble()` → 默认 1200 → 0.4f。实测：新写 `save/0000/savedata_00.bin`（r46_android_0000.bin，67725）vs r41_android_0000.bin 前 162B（config）：**off7 autoSpeed 0xCC→0xCD（=0.40000000596 = PC 0.4f）；off100/101 voiceETC 0→1.0f（0x3F800000）；off150-152 voiceMainChar 0.6f→0.6667f（PC 2/3）**；与 PC r41 sample 值一致 ✓（其余 config 值同）。
- **B2 history scene 索引 + flags 快照 sys 位**：未改；R17 复核记录：scene=store.sceneKeys.indexOf(sceneKey)（0..715 索引空间）与 PC h[0] 是否同空间待样本；flagsOf 的 sys 派生位取实时 Flow.sys 而非快照 → 与 PC 克隆语义疑似有差；待 0001 样本/复核。
- **B3 rdscene 越界 / rdfile 251**：未改（R17：rdscene 按 sceneKeys 重建，PC >len 的非零项会被写 0；rdfile 按 251 项重建）；本轮未加保护/未验证。
- **B5 0001 样本/逐字节、B6 缩略图**：未做（0001 样本未拉；缩略图 178×100 RGB24 结构 R17 称已一致，未逐字节核对）。

## C) 时序
- **ring 102f→103f（已改）**：StageRenderer closeProg `age/102f`→`age/103f`，age clamp 102.9→103.0（PC close_button/on 103 帧=1.72s；closeHoldMs 1717 + decide 217 已有）。未单独截环满帧（代码级）。
- **kick 触发延迟（核对结论：保持 267ms，不改）**：PC `changeCostumeMode`（10664-10692）= `mode==2` → `state=4` → **16×::wait()（267ms）** → `mode=1` → `kickEmtMove(1)`；`changeSkinshipMode`（10619-10650）= `mode==0` → `state=4` → **16×wait** → `kickEmtMove(-1)`。flat 现 R/L 按下后 267ms 启动缓动 = PC 16 帧 ✓。**未找到 42f≈700ms 的前序依据**（无 26f 等待/kick 前另有 42f 的代码；如 Lead 有出处请给行号）。
- **334/500**：v4 已按 PC 口径实现（334 淡出旧 eval 到 switch、新 eval 权重 hold 0 到 hide、hide 起点 500 淡入）；本轮未重测（记录：等效/已有 r34/r35 证据）。
- **wait 墙钟 vs 帧计**：未改（flat 仍 wall ms 5000/7000/9000 = PC 300/420/540 帧@60fps；低帧率下 PC 墙钟更长、flat 固定；门控/冻结/反应已按 wall 处理；记录）。
- **tagMains/tagDiffs/stale 清理（finished+out≈0 非 loop）**：未做（记录：当前 finished tag 保留在列表/内存；同 label 再触发按 !finished 判 restart；diff 结束 out 保持终值；本轮未加清理）。
- **@d40/多 diff 实测、diff no-op**：未测（记录；数据：multi-diff 例 hit_head[2] `@m5@d45…@m29@d50…@m1@d54`，@d40 わくわく loop 在 hit_arm_l[2]；diff no-op 需同句/跨句同 diff 仍在播，r37 仅抓到 main no-op）。

## D) flick/pointer（未做；评估）
- PC 触摸表现：**无独立 reaction 帧动作**（isla_timeline react=0；kickFuki/pollingFuki 只是 fuki 气泡+语音）；触摸反馈 = `pollingTracking` 11916-11978 的 7 条 flick diff 动态形变（isla_timeline diff 末尾：頭部フリック左右/上下/傾き、身体フリック左右/上下/傾き、フリック特殊変形）。
- 机制（待搬）：`tchMulList`（10325-10360，4 组）；mag/sqrMag、mSqrSwDist、atan2、hit_head→ofs1 否则 3、|deg| 45..135 → +1；`dtlBrend` 低通（delay=10/passedFrame）；释放 /6 衰减；每帧给 7 条 diff 设 **blend ratio（0..1 动态）**，不是 0/1 → 需要 FlatEval **per-diff 权重**（当前 tagDiffs 加性 blend 恒 1）→ 结构改动（TagDiff{timeline, weight}）+ 每帧 blend 更新 + 淡入/释放曲线 + 与 tag diff 共存/清理。
- 工期评估：**约 1.5–2 天**（数据/参数核对 0.5d + FlatEval per-diff 权重 + renderer tracking 采样/低通 0.5d + emulator/平板对拍调参 0.5d）。本轮未硬做。
- **现有 6×100ms 微动（flat: react start zone=head/body）是移植自加、非 PC**；若做 flick 形变应移除（否则 tap 仍有 PC 无的抖动）；本轮未做 flick → 暂保留微动（否则触摸无任何形变）；记录，待 flick 实现时替换。

## E) 本轮不做（记录）
星屑/圈/拖尾官方粒子、口型精化、18b 残差/物理/legs/draglimit。

## 验证记录
- emulator-5554（Medium_Phone_API_37.0 自启）：`--ei fromadv 1` → 日历 DAY 1/MONDAY + 好感条隐藏 + 点脸 ignored + 摸头 fuki 正常；normal like2 → 点脸改档正常；`r46_android_0000.bin` config 字节对齐 PC；**accept flat 7/7 PASS**（`ANDROID_SERIAL=emulator-5554`）；crash=0（log_r46_crash/log_r46d_crash r46e 0 字节）。
- 证据：work/flat_impl/ r46_fresh.png、r46_fromadv.png、r46_fromadv2.png、r46_montage.png、r46_nosave.png、r46_android_0000.bin、log_r46_crash.txt；脚本 r46b.ps1、r46c.ps1、r46d.ps1、r46e.ps1。
---

## 十一、task-48 第二批（temp/pc-align-2）：门控更正 / 面板 16f 排程 / A2/A4 收尾 / tag 清理 + 未做清单

- 基于 42635c5；本批改动：StageRenderer（freeze 只看 skinChanging；R/L 面板排程日志；close hide 满 21f 再 show）、MainActivity（inSkinshipFromAdv=advMode；requestCostumeMode 280→267）、FlatEval（tag 清理）。

### ① 门控更正（R18 复核）：仅 skinChanging 冻结（换装选择面板=mode 0 照常轮换/计时）
- `syncFlatPoseFreeze() { flatRoom?.setPoseFreeze(skinChanging) }`（去掉 skinCostume）；注释更新（面板=mode 0；帘子=PC mode 3）。
- 实测 r48a：R 开面板后停留 12s → `pose -> 3 (… standby rotate …)` 正常轮换、**无 frozen** ✓；随后点 cell 换装：`curtain show start` → `frozen (… remaining=4707ms)` → switch（`pose 2->3`, 新 wait 9000）→ `curtain hide start` → `resumed (remaining wait 9000ms continues; not reset)` ✓（帘子期间冻结；关闭/换装后按新 wait 继续）。

### ② 面板 16f 排程（PC 58f≈967ms）
- PC：R = wait16(16f=267ms) → kick@267 → hide(skinship_mode 16f) → show(costume_select_mode 26f) = 58f；L = wait16 → kick(-1) → hide(costume_select_mode 21f) → show(skinship_mode 21f) = 58f。
- 改：MainActivity `requestCostumeMode(..., 267)`（原 280）；R：setSkinshipCostume(true) 与 kick 同拍（267）→ hide 16f → show 26f（StageRenderer 原已如此）；L：StageRenderer 收起分支去掉 EX270 提前切 show（hide 内容 ~17f 空），**等满 21f 才 show**（hide 末尾空帧与 PC 一致）；日志 `costume: open anim done` / `costume: close hide done` / `costume: close show done`。
- 实测 r48a（emulator，含输入/loop 延迟）：
  · R：tap 15.399 → `costume open anim start`+`frame ease start` 15.701（+302ms；标称 267+输入延迟）→ `costume: open anim done` 16.423（start+722ms≈43f；标称 42f=700）；R 按下一刻→done ≈1024ms（标称 267+700=967+延迟）。
  · L：tap 35.009 → close start/kick 35.286（+277ms）→ `close hide done (animT=22.6f)` 35.663（+377ms≈21f+）→ `close show done` 36.016（+353ms≈21f）→ total ≈1007ms（标称 267+350+350=967+延迟）✓。

### ③ A2 小项：`--ei fromadv 1` → `inSkinshipFromAdv = advMode`
- MainActivity.openSkinship：`inSkinshipFromAdv = fromAdv || extra fromadv==1`；tier 块 `advMode = inSkinshipFromAdv`。r46b 时点脸由 StageRenderer.skinFromAdv 拦住（日志 `affection face ignored…` + `skinship affection face -> 2`）；本批后 MainActivity 也走 fromAdv 分支（`skinship affection face ignored`）；未重跑点脸（低风险，逻辑同）。

### ④ A4 实测：`--ei fresh 1`
- `--ei fresh 1 --ei fromadv 1`：`enter tier pc-align fromAdv=true saveTier=0 → koukando=0 poseTier=0 calendarDay=1 (… calendar_visible=1, koukando hidden)`；`isla=0 → 好感度上限 0`；`pose -> 2 (C待機ポーズ02 init random)`；`timelines main=C待機ポーズ02` ✓ —— hasSave=false → tier0/C。
- `--ei fresh 1`（正常）：`saveTier=0 … isla=0`；`pose -> 4 (C04)` ✓。
- 说明：不加 `--ei fresh` 时 lite 的 legacy SP/unlocks 迁移会 seed isla=21 → hasSave=true（r46 记录）；`--ei fresh 1` 即 PC 无存档路径（`freshSave` 跳过 applySystem/legacy）。

### ⑦ tag 清理（低风险，已做）
- FlatEval.stepOne：tagMains `finished` → 移除（同 label 再触发按 not playing 从 0；stale 同步清）；tagDiffs `finished` 且 out 全 ≈0（非 loop）→ 移除（终值非 0 保留残留）；日志 `flatroom: tag prune finished mains=N` / `finished-zero diffs=N`。
- 实测 r48b：`flatroom: tag prune finished mains=1` ✓（清理生效、无异常）。
- @d40/多 diff 设备实测**未抓到**：r48b head 28 次未命中 `hit_head[2]`（@d45/@d50/@d54）；arm 试 tap 坐标未命中 `hit_arm_l` 区（返回无 fuki）；数据已核（hit_head[2] 多 diff、hit_arm_l[2] @d40 わくわく loop）。待下轮用正确 arm 区坐标/更多次数抓 `tag diff=45/50/54` ×3 同句、endReaction `lastDiff=tag → remove ONLY latest; older keep; diffs=2(...)` 与 @d40 loop。

### 未做/记录（本轮）
- ⑤ A5 真实 ADV（sel_skin → openSkinship(fromAdv=true)）：未走（`--ei fromadv 1` 等价验证；`--ei fresh 1 --ei fromadv 1` 已验 fromAdv 路径）。
- ⑥ 存档：B2 history scene 索引 + flags 快照 sys 位（核对未做，R17 记录待 0001 样本）；B3 rdscene 越界保护/rdfile 251 未加；B5 0001 样本/逐字节未做；B6 缩略图未核对。
- ⑧ 旧 SP voiceVolume 2/3→0.6：未迁移/仅记录（GameSave 覆盖 voiceMain/Sub 为 2/3 与 PC 值一致；旧 SP 值若不同仍由 cfg 覆盖为 Android 当前设置，语义覆盖记录）。
- D flick/pointer、E 粒子/口型/物理/legs/draglimit：不做（见 §D/E；flick 评估 ~1.5–2 天；现有 6×100ms 微动非 PC，待 flick 替换）。
- accept 7/7 在 42635c5 跑过；本批（面板排程/tag 清理/freeze 改）后未重跑（r48b crash=0；建议 full 前跑一次）。

### 证据
- work/flat_impl/ r48_room.png、r48_panel12.png、r48_fresh_fromadv.png、r48_fresh.png、log_r48_crash.txt、log_r48b_crash.txt；脚本 r48a.ps1、r48b.ps1。

---

## 十二、task-50 第三批（temp/pc-align-2）：B2 history 快照 / B3 rdscene+rdfile / ⑤ skinPanT0 / ⑥ fukizone 调试 —— 未完成项留 v6d

- 改动：GameSave（HistEntry.costumeBits + liveCostumeBits + flagsOf 快照 + history 读/写 + rdscene/rdfile 越界保留）、MainActivity（sceneHist.add 带快照；`--es fukizone` 调试）、StageRenderer（skinPanT0=skinCostumeT0）。debug lite `15461BF4C96F290055B831E38E380509 / 23:51:08 / 440,121,644`。

### ① B2 flags 快照（代码完成；**未设备验证**）
- `HistEntry` 新增 `costumeBits: Long`；`GameSave.liveCostumeBits()`（Flow.sys costume_* → 位图）；`MainActivity.sceneHist.add(... GameSave.liveCostumeBits())`；`flagsOf(store, game, str, costumeSnapshot)`：history 用录制时快照（不再 OR 写档时实时 Flow.sys）；历史读入时从 `flags.costume_00` 取快照保存 → PC 档读→写 lossless（不再混入实时 sys）。当前槽位 flags 仍用实时 Flow.sys。
- PC 样本核对：`r50_pc_0001.json` slot0 history[3]（scene6）flagsNonZero 含 `costume_00=0x9`（与 slot flags 0x9 同）；每条的 costume_00 随时间变化（当时值）语义与快照设计一致；**逐条对比/0001 重写未跑**（中断）。

### ② B3 rdscene/rdfile 越界保留（代码完成；**未逐字节验证**）
- rdscene：0..715 按 sceneReaded 重建；**716..799 保留 base 原值**（不再写 0）——需 base 里旧 rdscene 越界非零才可观测（正常 PC 档越界为 0）。
- rdfile：0..250 由 Flow.readed 重建；**251..399 保留 base 位**（PC 400 位完整；save_index.rdfile=251 项）。
- rdfile 251 完整核对：`rdfileNames.size=251`（PcSave init 日志 rdfile=251），`rdfileIndex` 仅 0..250；未发现 0..250 内漏项（代码级）；未做 0001 逐字节。

### ③ ⑤ skinPanT0（代码完成；**未量测**）
- `skinPanT0 = skinCostumeT0`（去掉 +267）→ 背景/几何 pan 与角色/相机同拍（都在 watchdog 267ms 后 kick 时刻起缓动）；未截图/时序量测（中断）；r48a 的 open/close 时长证据仍是旧 pan 定时（不影响面板 hide/show 排程）。

### ④ ⑥ @d40/多 diff（**仍未拿到**）
- 已加调试：`--es fukizone head|arm_l|...`（在 fuki 调用处强制 zone；tap 头部 1200,304 最稳）。
- 探测结论（下次用）：`--ei like N` 设的是上限；!fromAdv 进房 `startKoukando=0` → fuki 取 `skinshipAffectionValue()=0` → group=bad；`tbl_cmn.bad=[500,500]` → 50% src=common（pme_*），50% src=normal → bad/hit_head[*]/bad/hit_arm_l[*]。实测 like0 点 head 已见 `bad/hit_head[0]`（pmch_001, tag diff=13）与 `src=common`（pme_003）。
- 目标行：`bad/hit_head[2]` pmch_003 `@m5@d45诶，我睡过@m29@d50头了？　@m1@d54谢谢你提醒我`；`bad/hit_arm_l[2]` pmcl_003 `@m4@d40你好像很困了哦。@o1不用勉强自己哦`。
- 前几次未命中原因（已定位）：检测 sleep 620/700ms 太短（fuki 起点+首字 tag 需 >1s；probe2 用 1.5s 才稳定看到 tag diff=13）；r50a4（sleep 1500 + 检测 pmch_003/pmcl_003 + 等 fuki 自然结束 4~5s 后 dump）被 Lead 中断、无产物。**留 v6d**。

### ⑤ B5/B6（**未做**）
- 未用 `--ei saveslot N` 造 Android 0001（MainActivity 2209：启动 6s 后 saveSlot(n)）；未 push PC 0001 / loadslot→save；pcsave.js 反解与逐字节/selftest 未跑；缩略图未验证。留 v6d。

### 其他
- 本批未重跑 accept；r50a/r50a2/r50a3 crash=0；r50a4 被中断（无 crash 记录）。
- 证据：work/flat_impl/ r50_pc_0001.json（Lead 提供）、r50probe2.ps1；本批无新截图。

---

## 十三、task-51 v6d 收尾（temp/pc-align-2）：B5 0001 实测 / B6 结果 / @d40 / 回归 / 已知差距

- 基于 ad0382d；本批新增 `--ei saveafter 1`（loadslot 后 3.2s 回存同一槽；仅 B5 调试）。debug lite **`30F1FE14C568A56903F148081AD3A186 / 00:10:16 / 440,121,720`**。

### ① 已知差距（R19 方案：明确记录，不改 Flow 分轨）
- **PC**：`gamedata0.flags.costume_00` 与 `history[i].flags.costume_00` = 本局 game 位（历史=进入场景当时）；`selidx` = -1（场景起点）/0/1（选项）；`flags0.costume_00`（systemdata）= 跨周目 sys 位。
- **Android 现况**：`flagsOf()` = `game["costume_00"] | Flow.sys 合并位`（无分轨）→ 读 PC slot0（`0x9`）/slot3（`0x660f`）写回变 `0x7fff`（实测 slot0 0x9→0x7fff；slot3 未重存故字节不变保留 0x660f）；新历史 `costumeBits` = 录制时 live sys 位（→ `0x7fff`）；新历史 `selidx` 恒 0（PC 非选项场景为 -1）；新 `flags0.costume_00` 同合并位。
- **保留**：PC 旧 `history` 读→写保真（实测 23 条 scene/selidx/flags 全同，含 costume_00=0x9）；PC 旧 `flags0` 未写槽字节不变（slot3 0x660f 保留）。**Flow 分轨（game/sys costume 分离、history/新档 selidx 语义、读 PC flags0 写回不合并 live sys）后续另列**。

### ② B5：PC 0001 push → loadslot → save → 拉回 + pcsave 反解/字段 diff（已做）
- 源：`game/Plastic Memories/save/0001/savedata_00.bin`（备份 `r51_pc_0001.bin`，md5 `14AFBE1195F46418BE642C73F817ACCC`；原件未动）。
- 流程：push PC 0001+0000 → `--ei loadslot 1 --ei saveafter 1` → 日志 `PcSave load slot 1 pm01_04.txt|*start point=4 tx=0 li=0`；`PcSave slot 1 -> …/0001/savedata_00.bin idx=0 scene=pm01_04.txt|*start tx=0 point=4` → 拉回 `r51_pc_loaded_saved_0001.bin`（385026）。
- `pcsave.js --schema assets/config/backup.psb.m.json --json --no-scenario` → `r51_pc.json`/`r51_and.json`；`--check` → `"problems": []` ✓；`--png` 可解出缩略图 PNG（PC 原 slot1/3：`_01.png` 49KB / `_03.png` 37KB）。
- `pc51_diff.py` 结果：**slot1–5 字节完全一致**（未动槽 lossless）；**仅 slot0** 53425B 差异（53400 thumbnail + 25 metadata）。字段差异：
  · date：PC 2026-01-31 01:01:45 → Android 2026-12-28 16:11:06（Android 写当前时间；emulator TZ=UTC → 16:11 即本地 00:11+08；真机按本地时区；记录）
  · `flags.costume_00`：**0x9 → 0x7fff**（已知差距 ①）；`historyCount` 23 → 24；`history[0..22]` **逐条全同**（scene/selidx/flags；含 costume_00=9、selidx -1/0/1 保留）；新增 `history[23]`：scene 31、**selidx 0**、costume_00 **0x7fff**、flags 10 项（game 快照）→ 已知差距 ①
  · `start`：PC `pm00_01.txt*start`（sceneStart）→ Android `pm01_04.txt*start`（=storage+target）；`arg`/`cur` 空、`timeOrigin` -1、`storage` pm01_04.txt、`target` *start、`point` 4 均一致
  · `playTime`：6637 → 33864（Android playBase=systemdata.playTime + 本次；PC slot 存 6637；记录）；`timeOrigin`/`year` 未变
  · `thumbnail`：PC 非全 0 → Android **allZero=true**（见 B6）。
- Android 自造 0001：`--ei saveslot 1` + `--ei fastboot 1`（无 skinship）6s 时 sceneKey 空→未生成；`--ei fastboot 1 --ei skinship 1 --ei saveslot 1` 房间内 sceneKey 空→saveSlot 早退（无 0001）。Android 0001 仅通过 PC-load→save 路径获得（上述）；纯 base=null 自造 0001 留 v6e（需在剧情场景内触发 saveslot）。

### ③ B6：缩略图（未过；阻塞/原因已定位）
- 上述保存：日志 `save thumb: 无菜单抓帧缓存 → 走 hideUIForCapture 老路径` + `capture requested 2400x1080`，但 900ms 内未回调 → `finish(lastThumbRgb=null)` → 写入全 0（`allZero=true`）。`hideUIForCapture`/`captureFrame` 在 loadslot+saveafter 路径未交付帧（待查：GL 帧回调/场景渲染模式）；PNG 解出的非零缩略图来自 PC 原 slot1/3、非本次 Android 写入。**B6 未过，留 v6e**（正常 SAVE 面板路径是否非 0 未验；`lastCrispThumb` 路径未触发）。

### ④ @d40 / 多 diff（设备仍未抓到；数据/逻辑已核）
- r51d：`--es fukizone head|arm_l` + tap 1200,304 + 检测 1.5s + 命中后等 5s，各 16 次 → 未命中 `pmch_003`（bad/hit_head[2]，@d45/@d50/@d54）与 `pmcl_003`（bad/hit_arm_l[2]，@m4@d40 loop）。
- 机制已核：`--ei like` 只设上限；!fromAdv 进房 koukando=0 → fuki `skinshipAffectionValue()=0` → group=bad；`tbl_cmn.bad=[500,500]` → 50% src=common（pme_*）；实测已见 `bad/hit_head[0]` pmch_001（tag diff=13）、`src=common` pme_003。目标行概率 ~12.5%/tap；`fukizone` 强制区未单独确认生效（tap 头部本身就是 head）。留 v6e：可先 tap 非 arm 区 + `--es fukizone arm_l` 看 `fuki zone=arm_l` 再循环。

### ⑤ 回归（v6d）
- **accept flat：PASS 7/7**（emulator-5554；`-Mode auto`）✓
- **accept -Suits：FAIL（仅 aa；ab..an 全部无 `suit switch done`）**——原因：脚本坐标按 2000×1200 无 x 黑边推导；emulator 2400×1080 有 x 偏移 247 → R tap 算成 (2200,556)（实际 R 在 (1994,556)）落空，格坐标也偏；**非代码回退**。
- **ad-hoc 15 套（真实命中坐标：R(1994,556)；格中心 stage 642+69c / 276+75r → dev 247+1.985·x）**：aa 初始 + **ab..aj（9）** + **ak,al,am,ao,an（5）** = **14 次切换全部 `suit switch done` PASS** ✓（15 套模型均可达/可切）；crash=0。`-Suits 15/15` 留平板（原脚本在 2000×1200 应可用）或修脚本坐标（v6e）。

### ⑥ 其它
- 门控/面板排程：沿用 r48a 证据（面板 12s 内轮换、帘子 frozen/resumed、R/L ≈967ms 排程日志）。`skinPanT0=skinCostumeT0` 已改，未单独量测（记录）。
- 证据：work/flat_impl/ r51_pc_0001.bin、r51_pc_loaded_saved_0001.bin、r51_pc.json、r51_and.json、pc51_diff.py、pc51_new.py、r51_png/、log_r51_crash(无)/log_r51b_crash=0、log_r51c_crash=0、log_r51d_crash=0、log_r51e_crash=0、log_r51f_crash=0、r51_room_saveslot.png；脚本 r51b.ps1、r51c.ps1、r51d.ps1、r51e_suits.ps1、r51f_suits2.ps1。
- 留 v6e：B6 缩略图（captureFrame 路径）、@d40/多 diff 设备抓取、纯 Android 自造 0001、`-Suits` 15/15（平板/修脚本坐标）、真实 ADV 流程、skinPanT0 量测、Flow 分轨（后续另列）。
