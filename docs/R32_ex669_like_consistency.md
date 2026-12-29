# R32 复核：EX669 item1 澄清——调试 like 与档位/gauge 不一致 + recents 复用（WIP 复核 + 验收规格）

- 复核者：flat-reviewer（只读）；时间 2026-12-29 22:55–23:10；对象：temp/ex668-fix 工作树 WIP（HEAD 417fa5f；M MainActivity.kt +6−2，未提交；writer 测试中 r79_* 截图；r79 无 log/脚本归档）；证据：r79_menu_fresh.png（标题实时）、r79_B00.png、r79_like2_bug.png、r79_C00–C04.png、r79_reenter_afterA.png；代码 MainActivity 7281-7331；Android Intent/recents 语义。
- 结论：根因=调试开关 --ei like N 在 !advMode 下只强制 flatPoseTier、startKoukando 仍 0（gauge 0 + B/A 表情）；正常无 like 运行时 0/C 正确（EX668-B）；用户从最近任务重开/复用测试 Intent（带 --ei like/flatpose/fromadv/flattier/setisla）会看到该现象。WIP 修复（startKoukando: forced in 0..2 → forced，即 forced 同时强制 limit/当前档/gauge/姿态）方向正确；待 commit+log/截图补证后签收。正常菜单仍只有 C 脸（B 未受影响）。

## ① openSkinship 组合核对（代码，WIP 后）
- 代码（MA 7281-7313）：advMode=inSkinshipFromAdv；like=skinLikabilityNow(advMode)；hasSave=hasSkinLikability(advMode)；tier=when{forced 0..2→forced；!advMode→0；!hasSave→0；like≥21→2；≥8→1；else 0}；flatPoseTier=when{forced→forced；advMode→tier；else 0}；startKoukando=when{forced→forced（WIP 改）；advMode→tier；else 0}；setSkinshipAffection(tier, flatPoseTier, startKoukando)（limit/当前/姿态）。
- 组合表（修复后）：
| 场景 | limit(tier) | 当前档 k | 姿态档 | gauge | 备注 |
|---|---|---|---|---|---|
| 菜单（!advMode）无 like，sys isla 任意/无 | 0（B） | 0 | 0 | C 高亮，仅 C 脸 | 正常用户路径 ✓（r77_menu_C；不回归） |
| 菜单 + like 0 | 0 | 0 | 0 | C/C/C | 调试；与无 like 同 |
| 菜单 + like 1 | 1 | 1 | 1 | B 高亮 + B 姿态（C/B 两脸） | 修复后一致（旧：gauge 0 + pose B ✗） |
| 菜单 + like 2 | 2 | 2 | 2 | A 高亮 + A 姿态（3 脸） | 修复后一致（旧：gauge 0 + pose A ✗） |
| fromAdv 无 like（槽位 isla=21） | 2 | 2 | 2 | 好感条隐藏（DAY1+calendar）；A 姿态/上限2 | 不变 ✓（r77_fromadv_A） |
| fromAdv + like N | N | N | N | 隐藏；N 姿态 | 不变（原 advMode&&forced→forced 同）✓ |
| 无 like、菜单、无 isla | 0 | 0 | 0 | C | 无存档兜底 ✓ |
- 旧代码不一致点（根因确认）：!advMode 时 flatPoseTier=forced 但 startKoukando=0 → gauge 0（C 高亮）+ B/A 姿态；且 tier=forced → limit=forced（3 脸/2 脸）但当前档 0 → “三档按钮 0 档但表情其他档”正是此组合 ✓。WIP 把 startKoukando 与 flatPoseTier/limit 统一为 forced → 三者一致 ✓。
- 注意/记录：--ei flatpose（姿势索引）/ --ei flattier / --ei fromadv / --ei like / --ei setisla 均为调试开关；flatpose 仍可“只固定姿势”造成 gauge/pose 不一致（调试语义，非正常路径）；legacy（WebView 回退）路径：tierNow forced→forced、skinTier=tierNow，但页内初始 poseTier 固定 0（legacy 官方页行为）→ like 1/2 在 legacy 回退下可能 gauge=B/A + 初始 C 姿（仅调试/回退路径，record）；flatroom 主路径已一致。
- 回归：正常菜单无 like → tier=0（!advMode→0 在 like 前）；flatPoseTier=0；startKoukando=0 → 仍只 C 脸、C 姿态（B 保留）✓（须新包复测截图）。

## ② recents 复用 extras（Android Intent 语义 + 操作提醒）
- 机制：am start -n ... --ei like 2 启动后，该 Intent（含 extras）成为 task 的 base Intent。从最近任务（recents）卡片重开 / 系统恢复 task 会复用原 Intent（含 extras）→ like/flatpose/fromadv 等仍在；按 Home 后再点桌面图标、若 task 仍在 → 通常只是把现有 task 调起（原 Activity 实例/extras 保留）；只有 划掉最近任务（swipe away）/ 强行停止（force-stop）/ 重启 / 卸载重装 才会清除；am force-stop 后再 am start 无 extras 才是干净启动（writer 的 Launch 已这样做）。→ 用户/验收人若从最近任务重开我们带 --ei like 的测试 task，会看到“0 档 + 其他档表情”，与用户所见吻合。
- 操作提醒（写 docs/给用户）：验收前请 设置→应用→强行停止（或划掉最近任务），再从桌面图标正常启动；不要从最近任务卡片重开测试卡；测试机不要留带 --ei like / flatpose / fromadv / flattier / setisla 的任务；正常用户从桌面图标启动无 extras（除非系统恢复旧测试 task）。
- 是否代码问题：不是（Android 标准行为）；可选：BuildConfig.DEBUG 门控 like/fromadv/flatpose/setisla（当前 debug lite 验收需要，建议 docs 记录+用户提醒即可；正式包发布可加 DEBUG 门控）。
- 记录：--ei like 是唯一造成“gauge 0 + 其他档表情”的开关；修复后 like 三者一致，但如用户从 recents 重开旧测试卡（旧包），仍是旧行为 → 需新包安装后清 task。

## ③ 修复验收（待新 commit/新包实测）
- 代码：WIP 仅 MA +6−2（startKoukando forced→forced；log 加 forced= 与“gauge+pose+limit 同步”）；无其它改动（diff 核过）→ 风险低。
- 验收（平板，新包，每次 am force-stop 后干净 Launch；记录 log + 截图）：
  1) 正常菜单无 like（sys isla=21）：enter tier fromAdv=false sysIsla=21 slotIsla=0 saveTier=0 (limit=0) → koukando=0 poseTier=0；tier→0；pose C；gauge 仅 C 蓝脸、无白脸；C 姿态（如 r77_menu_C / r79_menu_fresh 入口）✓。
  2) --ei like 1（!advMode）：log saveTier=1 (limit=1) → koukando=1 poseTier=1 forced=1；gauge B 高亮（C/B 两脸）、B 姿态/微笑；K 与姿态一致。
  3) --ei like 2（!advMode）：saveTier=2 limit=2 → koukando=2 poseTier=2 forced=2；gauge A 高亮（3 脸）、A 姿态（抬手/脸红笑）一致。
  4) --ei like 0：0/0/0；C/C 中性；仅 C 脸。
  5) B（菜单）下 like forced 仍生效：like 1/2 时 limit=forced（白脸/三脸按 forced）→ 记录：调试 like 在菜单下也临时解除 B 上限限制（仅调试，正式无 like 时 B 仍 0）。
  6) fromAdv（--ei fromadv 1 + setisla 21）：saveTier=2/k=2/pT=2、A 姿态、DAY1、好感条隐藏 ✓（不变）；fromAdv 无 like 按槽位。
  7) 退出→重进（同一 like 启动）：按入口重算（正常）。
  8) 从 recents 重开带 like 的 task → 仍 like 生效（预期，Android 语义）→ 提醒用户清 task；从桌面干净启动 → 0/C。
- 证据现状：r79 截图（无 r79 log/脚本）：r79_menu_fresh=标题（干净启动起点）；r79_B00 目视=顶左蓝脸+1 点、站姿微笑（疑 like1：B 一致）；r79_like2_bug 目视=顶左蓝脸+3 点（limit2）+ 站姿笑/红晕（非 A 抬手）→ 旧包 like2 gauge/pose 不一致证据（需 writer 标注哪张旧包/新包）；r79_C00–C04= C 档各姿态；r79_reenter_afterA= 退出重进（A→菜单）后姿态/档位（需 writer 标注）。→ 待补：新包 ③ 的 like0/1/2 干净跑 log+截图（r80）、正常菜单复测（r80_menu_C）、fromAdv 复测、commit+MD5+accept/crash；r79 各图配文字说明/新 log。
- ④ 正常菜单仍只 C 脸：由 ① 组合保证（!advMode→0 在 like 前）→ 新包复测截图确认（r77_menu_C 已证 EX668 行为；本次改动不影响无 like 路径）。

## 已知差距/操作提醒（docs 记录）
- 调试开关：--ei like/flatpose/fromadv/flattier/setisla 仅调试；正式验收/用户请 force-stop 或划掉最近任务后从桌面图标正常启动；不要从最近任务重开测试卡（recents 复用原 Intent extras 是 Android 语义，非本应用 bug）。
- --ei flatpose 可造成 pose 与 gauge 不一致（只固定姿势索引）→ 同上，仅调试；--ei like 已修三者一致（forced=limit=当前=gauge=姿态）。
- legacy（WebView 回退）下 like forced 的初始姿态仍 0（页内行为），仅调试/回退记录。
- 承 R31/R32 其余未闭合照旧（② 121ms、④ 默认 1x/gain 待 PC 截图、emulator 未复测等）。
- 合并建议：WIP 修复正确、风险低；等新 commit + ③ 验收 log/截图（like0/1/2 + 正常菜单 + fromAdv）→ 可合并 main（R32 结论：可合并，附上述记录；当前待补证）。

---

## 附：R32 实测补证（2026-12-29 22:55；log_r78_like.txt / r78_menu_C,l ike1_B,like2_A.png；WIP build local MD5 8C19AD027BC5683FB3EB13DDC66929AC device=local）
- **① 无 like 菜单（sys=21, slot=21）**：enter tier fromAdv=false sysIsla=21 slotIsla=21 saveTier=0 (limit=0) → koukando=0 poseTier=0 forced=-1；pose→C02；tier→0；aff parts n=3（clip=17,52,32,32，光标 x=34=C 位）→ **仅 C 脸**；r78_menu_C.png 目视：顶左只 1 张蓝 C 脸（无白脸）+ C 姿态（半睁眼/中性/垂手）✓ **B 保留**。
- **like 0**：saveTier=0 → koukando=0 poseTier=0 forced=0；pose C01；aff 同 normal（1 脸）→ C/C 中性 ✓。
- **like 1**：saveTier=1 (limit=1) → koukando=1 poseTier=1 forced=1；pose B02；tier→1；aff n=2（clip w96、光标 x=88=B 位）；r78_like1_B.png 目视：顶左黄色 B 脸（笑）+ 白点 + B 姿态（微笑/垂手）→ **gauge B + pose B 一致** ✓（旧：gauge 0 + B 姿态 ✗ 已修）。
- **like 2**：saveTier=2 (limit=2) → koukando=2 poseTier=2 forced=2；pose A02；tier→2；aff n=2（clip w160、光标 x=142=A 位）；r78_like2_A.png 目视：顶左粉 A 脸（闭眼笑/脸红）+ 白点 + A 姿态（A02：垂手/脸红/闭眼笑）→ **gauge A + pose A 一致** ✓（旧：gauge 0 + A 姿态 ✗ 已修）。
- **fromAdv**：r77_fromadv_A 仍成立（fromadv1+setisla21 → 2/2/2/A+DAY1+好感条隐藏）；本次 diff 不改 advMode 分支（原 advMode&&forced→forced 与现 forced→forced 在 advMode 下等价）✓。
- **recents**：r78 日志 clean launch：intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}（无 extras）→ 干净启动无 like ✓；r78_recents_clean.png 为黑屏过渡帧（无效截图；仅 log 记录，小项）。→ 用户在 recents 里重开旧测试 task 才会带 like；操作提醒（force-stop/划掉任务→桌面图标）写入 docs。
- **待补**：新 commit + debug lite MD5（WIP build 8C19AD02…；commit 后包）+ accept/crash 回归 + EX668/EX669_NOTES 记录（like 一致性修/调试开关提醒/recents 语义）+ 新包上再确认一次 normal/like1/like2（若 commit 后未改代码则 r78 证据可用；仅需注明包 MD5）。
- 判定更新：**① ③ ④ 实测通过（WIP build）、② 语义+记录通过**；R32 结论=**可合并 main（附记录/提醒）**，待 commit 后签。

---

## 附 2：R32 终签（commit ca2a1bb；2026-12-29 23:35）—— ①②③④ 通过；**可合并 main**

- 对象：temp/ex668-fix **ca2a1bb**（父 417fa5f；仅 MainActivity.kt +6−2；未 amend；工作树干净）；debug lite **8C19AD027BC5683FB3EB13DDC66929AC / 442,089,759**（tablet 已装同包；证据=新包 MD5 8C19AD02…）；EX668 已在 main 2a5562b，本 commit 为 EX669 item1 小修。
- **① 通过（实测 log_r78_like + 截图）**：正常菜单无 like（sys21/slot21）：enter tier fromAdv=false sysIsla=21 slotIsla=21 saveTier=0 (limit=0) → koukando=0 poseTier=0 forced=-1；pose C02；tier→0；aff parts n=3（clip=17,52,32,32；光标 x=34=C 位）→ 仅 C 脸；r78_menu_C.png 目视：只 1 蓝 C 脸（无白脸）+ C 姿态（中性/半睁眼/垂手）✓ **B 保留**；like 0：saveTier=0/k=0/pT=0 forced=0、C01、1 脸 → C/C；like 1：saveTier=1 (limit=1)/k=1/pT=1 forced=1、pose B02、tier→1、aff clip w96/光标 x=88=B 位；r78_like1_B 目视：B 脸高亮+白点 + B 微笑姿态 → **gauge B+pose B 一致** ✓；like 2：saveTier=2 (limit=2)/k=2/pT=2 forced=2、pose A02、tier→2、aff clip w160/光标 x=142=A 位；r78_like2_A 目视：3 脸（A 高亮）+ A 姿态（脸红闭眼笑）→ **gauge A+pose A 一致** ✓（旧：gauge 0 + B/A 表情已修）。
- **② 通过（语义+记录）**：干净启动（force-stop + 无 extras am start）dumpsys Intent：intent={flg=0x10000000 cmp=com.plamemo.player/.MainActivity}（无 like/flatpose/fromadv）✓（log_r80_clean；r78_recents_clean.png=黑屏过渡帧无效，仅 log，记录）；recents 重开旧测试 task 会复用原 extras（Android 语义）→ EX668_NOTES EX669 节已写操作提醒（force-stop/划掉任务/重启/重装/桌面图标；勿从最近任务重开测试卡；平板 recents 已清）；r79_* 已标注为对照/旧包 like2 不一致截图（新包以 r78/r80 为准）。--ei flatpose 仍 pose-only（调试）、legacy 回退 like 初始姿态 0（调试）、setisla/flattier 仅调试 → 记录。
- **③ 通过**：修复=startKoukando: forced in 0..2 → forced（+ log forced=/同步说明）；limit/当前档/gauge/姿态四者 forced 统一；fromAdv 分支等价不变；B 下 like forced 生效（limit 也=forced，临时解除 B 上限；仅调试记录）；fromAdv 复测（r80）：fromadv1+setisla21 → fromAdv=true sys21/slot21 saveTier=2 limit=2 → koukando=2 poseTier=2 forced=-1、calendarDay=1、tier→2；r80_fromadv_A 目视：DAY1 + A 姿态（抬手/脸红笑）+ 好感条隐藏 ✓。**记录（既有小差距，非 EX669 引入）**：fromAdv 进房首帧先 init C 姿态（pose→C03/tier→0）再 tier→2 in-place 切 A（log_r80_clean 可见“初始一瞬 C 再切 A”；PC create 即按 tempLikability 播 A，应无 C 瞬闪）→ 既有实现/待后续（不影响菜单/EX669 结论；记录）。
- **④ 通过**：正常菜单无 like → !advMode→0（在 like 前）→ 0/C/仅 C 脸（r78_menu_C + log）✓；本次仅 +6−2，无 like 路径不变。
- **回归**：r80_accept.log 7/7 PASS；r80_crash.log 0B（新包 8C19AD02）；EX668 既有项未动（diff 仅 MA openSkinship 段）；emulator 未复测（记录）。
- **记录/提醒（docs）**：like 一致性修复（forced=limit=当前=gauge=姿态；B 下 like 临时解除上限=调试）；recents 复用原 Intent extras（Android 语义，非 bug）+ 用户操作提醒；--ei flatpose 仍可 pose-only 不一致；legacy 回退 like 初始姿态 0；setisla/flattier/fromadv 仅调试；fromAdv 初始 C→A 瞬切（既有，待后续）；r78_recents_clean 黑屏无效仅 log；emulator 未复测；承 R31 其余未闭合。
- **最终判定：EX669（ca2a1bb；debug lite 8C19AD027BC5683FB3EB13DDC66929AC / 442,089,759）—— ①②③④ 通过；可合并 main（附上述记录/操作提醒）。** R32 正文+附+附 2 为完整审查链；EX668（417fa5f）终签见 R31 附 2/附 3。
