# R37 PC 侧分析：触摸/长按/拖出特效状态机（帧级）+ 渲染层序/混合/颜色目标 + EX674 验收口径

- 作者：pc-fx-analyst（**只读** PC 逻辑与 App 源码；未改任何 App 代码；改动仅在 `work/flat_review/` 下脚本/图/本文件）；时间 2026-12-30 02:13–03:20；基线：main @ f5bb06b（EX673 已合并）；PC 源：`work/script_src/override.nut`（11155-11348、11736-11762、14117-14342、12278-12302、12063-12091、12184/12555）、`assets/motion/pm_skinship.json`、`assets/motion/pm_skinship/tex#001-texture.png`、`third_party/eluna/crates/eluna/src/emote.rs`（2980-3008/3271/3495-3504）、`work/_ring_report.md` §C.2（混合表字节级）。
- App 侧对照：**writer 的 EX674 WIP 进行中**（02:20 读时 git diff：MainActivity +2、StageRenderer +23（仅诊断）；02:35 再读：MainActivity +62、StageRenderer +215，已含离屏中心环合成、出区定时器、拖尾跟手改动）。本文件 §A6/§B5/§B6 的 App 行号以 **02:35 读到的 WIP** 为准（随后续提交会漂移）；PC 侧结论不受影响。
- 方法与可复现证据（全部在 `work/flat_review/`）：`pc_fx_sim.py`（按 PC 混合表 + 真实图标 + easing 曲线逐像素模拟 PC / EX673 / WIP / EXACT）、`pc_fx_sim_glow.py`（band/glow/core 数值表）、`pc_fx_sim_writer.py`（WIP vs EXACT）、`pc_fx_sim_alpha.py`（场景衰减）、`pc_fx_sim_ring2.py`（rainbow ring_2 颜色）、`pc_fx_icon_stats.py`（图标像素统计）、对比图 `pc_sim*_*.png`、图标 `pc_fx_icon_*.png`。
- 模型校验（重要）：同一模型算 EX673（组 alpha=maxOpa）在 tap 冻结 t=2 / 白制服上环带均值 = **(214,232,246)**（白 240）、蓝像素探针 (205,225,242)，与 EX673 真机实测 **(208,230,248)**（r85_tap_body_t2；探针 r85_color2.py）在 8-bit/图标采样/背景差内吻合 ⇒ overlay 模型可信；PC 侧 = 同一图标采样 + 字节级混合表 row0/row1 + MODULATE2X（§B2），无额外假设。

## 0. 结论速览（与 R36/R37 的差异已标 ⚠）

1. ⚠ **PC 拖出原部位后拖尾继续跟手（不冻结）**：`motSwEff.setCoord(_pos)`（override.nut:11226）在 11200 `if (this.touchName != null)` 块内，与 11173/11185 的 `if(_tname != touchName){areaOutCt+=...} else {areaKeepCt+=...}` **同级**（都在 11168 `if(getTouching)` 内）→ 出区 0–29f 每帧照常 setCoord/setSample；到 **areaOutCt≥30 那帧** 才 touchName=null + `motSwEff.visible=false`（整个对象立即隐藏，不留在最后位置）+ posSampler.resetMode + isTracking=false。R37 reviewer §③ "PC 出区不跟手（setCoord 冻结）→ 钉边缘 0.5s" **不成立**；R36 §① "不移动的长按也会起拖尾" **也不成立**（modeFix 要位移，§A3）。
2. PC 中心环**没有**"不透明背景层"：0060 图标 = 空心软环（中心 r<22 alpha=0；r22–33 蓝色光晕 alpha≈0.07–0.34；r33–38 环带 alpha≈0.88、色≈(175,212,244) 浅蓝白；r38–43 外晕 alpha≈0.22）。真正 alpha=1 的像素只占图标 15%，且在环带上。**"蓝晕/填充"= 环带+光晕 + 三层叠加**，不是实心盘。
3. PC 三环 = L0 0060 **normal**（只按 a0 衰减场景）+ L1/L2 **ADD**（字节级混合表 row1：颜色 ADD/ONE/SRCALPHA；**alpha = ADD/ONE/ZERO ⇒ 不改 dst alpha**）→ ADD 层只加光、不遮场景、不产生 alpha 盘。用户看到的"中心环背景层不透明盖住四散环"= EX673 的 `saveLayer alpha=maxOpa` 组 alpha 近似：Canvas `PorterDuff.ADD` 把 L1/L2（尤其 L2 小内环 0081 在 L0 几乎透明的中心处）的 alpha 也累加、饱和到 1，整组 ×maxOpa 后成 0.3–0.63 的淡色 alpha 罩；星/彩虹又在同组里再 ×maxOpa（彩虹有效 alpha 0.18–0.30、星 0.08–0.10；PC：彩虹=自身 0.28–0.63、星 0.188），颜色还被 g² 压淡。
4. 颜色目标（真实图标逐像素，**不是**把 R 压到 177）：touch t0/t2/t4 环带均值 over 白240：PC **(243,254,255)/(250,253,254)/(254,255,255)**，EX673 **(220,237,250)/(214,232,246)/(208,225,241)**；over 深底 (40,55,80)：PC **(205,232,250)/(189,227,241)/(156,205,244)**，EX673 **(151,181,211)/(108,134,162)/(83,110,142)**。⇒ 真正缺的是 **G/B 没到 255（欠饱和、发灰白）**、暗底严重偏暗；R 方向不是"再压低"。lead 的 (177,255,255) 是"蓝色光晕 (52,142,245) 满 alpha 叠 3 层、背景 S_R≈235"的锚点值：纯白上 (183,255,255)、黑上 (89,255,255)；而图标 opaque 核是 (208,235,252) → 叠完是纯白 (255,255,255)。两者都真实，只是像素类别不同（§B4）。
5. 正确合成（**EXACT**）：中心环像素 = `(premul=min(255, ΣC_i·a_i), alpha=a0)`，a0 = **normal 层**的 alpha，Σ 含 normal+ADD 全部预乘色，**premul 不 clamp 到 a0** → 以 SRC_OVER 贴回 overlay 后 `out = Σ + S·(1−a0)`，与 PC 逐通道等价（白/深/人物全中；§B6 数值表 EXACT 列 = PC 列）。writer WIP 的离屏合成（premul=min(A,N+B)，且 L0 缺失时 A=加法 alpha）over 白已接近（(239,248,248) vs PC (243,254,255)），但**暗底发灰、L2 小内环变成 0.59 衰减的蓝灰罩**（PC 该处衰减=0、纯加色）→ 建议按 §B6 改 3 处（极简 diff）；**03:10 复核追加见文末（writer 已改为 getPixels/setPixels、2× 已补，但仍 clamp + A 回退；纯加色区仍有蓝灰环）**。
6. 四散 rainbow（ring_2）本身是 normal 层：PC 在暗底仍亮（0082 age10：PC (180,145,202) vs EX673 (110,100,141)）；EX673 主要是 ×g 的锅；其次 **ring_2 L1 的 `color:-1` 在 PC = MODULATE2X 2× 提亮**（normal alpha，不是加法），FxRuntime 现在 1×（白底 (201,146,245) vs PC (239,199,249)）→ 需补 2×（§B6 P2）。WIP 已把星/彩虹移出中心组、按自身 opa 画 ✓。
7. 层序：PC touch=[L0,L1,L2,星]、release=[L0,L1,L2,星,L4,L5]（priority 数组首元素=最前）；**rainbow 确实在中心环之上**；整体 release 在 touch 之上（motSwEff 8 > motEff 6）。EX673/WIP 层序无 bug；拖尾 SurfaceView `setZOrderOnTop(true)` 在（SkinshipDragFxView.kt:37；MA 8883-8889 add+bringToFront），r86 持握截图可见拖尾在角色/场景之上 → **"被盖"不是 z 序**。
8. ③ 长按拖出：PC 期望 = 出区后 **0–0.5s 拖尾跟手**（含手指停住：停在手指所在处继续发，最多 0.5s）→ **0.5s 到点隐藏/停发**（不看手指是否移动）；30f 内回区继续跟手、areaKeepCt 从原值续累；出区 UP = 无 release/无 fuki、拖尾隐藏；出区不可能新 kick。App WIP 的 MainActivity **代码**已是"出区仍调 `skinshipDragFx(pdF)`（跟手）+ 500ms 定时器"（1248-1290、7584-7605）✓，但 **1249 与 7584-7586 注释仍写"冻结在最后入区点（PC 不调 setCoord）"必须改**；其余残差见 §A6。

---

## A. PC 触摸/长按/拖动/松手特效完整状态机

### A1 对象与优先级（创建）
- `override.nut:11736-11748`（mode==2 房间创建）：`motEff = MotionPicture; chara="touch_effect"; setPriority(6)`；`motSwEff = MotionPicture; chara="swipe_effect"; setPriority(8); setZoom(1.4,1.4)`；11722 `motFuki=4`；11762 `motExitBtn=12`；房间面板层 6（6883）；人物层 5（12326）。→ 层序：fuki(4) < touch_effect(6) < swipe_effect/swipe_release_effect(8) < close(12)（数值大=后画=在上；motExitBtn 12 压住所有可证）。
- posSampler：10647-10648 进房/模式切换时 `PosSampler()`、`setZoom(listOfsBase[0].zoom)`；10692-10695 换装面板 `motSwEff.visible=false`；10699-10700 `mode=0; posSampler=null`。
- 脚本从不逐帧驱动动画：只 `play(...)` / `visible` / `setCoord`；帧推进由 MotionPicture 自己按 60fps 走。

### A2 checkInputTouch（11155-11348）逐行结构（已逐字符核缩进）
```text
no==0 && objEmt!=null && mode==2:
  _passedFrame = System.getPassedFrame()          # 60fps 下的帧增量（掉帧按累计帧）
  _kickReaction = false                           # 局部，每帧重置（11164）
  if touchName != null:                           # 11166 本次手势已命中某部位
    if getTouching(input):                        # 11168 手指仍按着
      _pos = getMovePos(input)                    # 11170 当前手指位置（舞台坐标）
      _tname = checkTouch(_pos.x,_pos.y)          # 11171 当前点命中部位（hit_head/…；null=不在任何部位）
      if _tname != touchName:                     # 11173 出区（拖到别的部位：头→身体也算）
        areaOutCt += _passedFrame                 # 11175
        if areaOutCt >= 30:                       # 11177 30f≈500ms
          touchName=null; motSwEff.visible=false; posSampler.resetMode(); isTracking=false   # 11179-11182
      else:                                       # 11185 同区
        areaOutCt = 0                             # 11187
        if !isReaction: areaKeepCt += _passedFrame; if areaKeepCt>=300: _kickReaction=true   # 11189-11197
      if touchName != null:                       # 11200 出区 0–29f 仍进入！kick 后/反应中也进入
        if isReaction:                            # 11202 反应中
          if !isTextEmpty() || fukiStat<3 || voice.getPlaying(): return true   # 11204-11206 早退（不 setCoord/setSample）
          else:
            endReactWaitCt += _passedFrame        # 11210
            if endReactWaitCt > endReactWait:     # 40 → 41f≈683ms
              endReaction(); motSwEff.play("swipe_effect"); motSwEff.visible=true; baseTouchPos=_pos   # 11214-11217
            else: return true
        motSwEff.setCoord(_pos.x,_pos.y)          # 11226 ★出区/同区都执行（跟手）
        posSampler.setSample(_pos.x,_pos.y)       # 11227 ★同理
        if posSampler.isModeFix():                # 11229 粘滞：位移达标后保持到 resetMode
          if !isTracking: isTracking=true; delayTouchPos=clone baseTouchPos      # 11231-11235
          if !motSwEff.visible || motSwEff.motion != "swipe_effect":             # 11237
            motSwEff.play("swipe_effect",1); motSwEff.visible=true               # 11239-11240
          if _kickReaction:                       # 11243 只有同区且本帧才可能为 true
            lotReaction(1); swipeDeg=[]; motSwEff.play("swipe_release_effect"); _kickReaction=false; areaKeepCt=0   # 11245-11249
      res = true
    elif getReleased(input):                      # 11256 松手帧（getTouching=false）
      _pos = posSampler.getLastPos()              # 11258 ★最后采样点（=最后按着那帧的 _pos，不是 UP 事件坐标）
      _tname = checkTouch(_pos.x,_pos.y)          # 11259
      if _tname == touchName:                     # 11261 松手时仍在同区
        if posSampler.isModeFix():                # 11263
          if !isReaction: lotReaction(1); swipeDeg=[]; motSwEff.play("swipe_release_effect")   # 11265-11270
        else: lotReaction(0)                      # 11272-11274 tap 反应
      elif motSwEff: motSwEff.visible = false     # 11277-11280 出区/不同区松手：只隐藏；无 release/fuki/lotReaction
      touchName=null; posSampler.resetMode(); isTracking=false; res=true   # 11282-11285
  elif getTouched(input):                         # 11288 DOWN 帧（touchName==null）
    if motEff: motEff.play("touch_effect",1); motEff.visible=true; motEff.setCoord(_pos)   # 11290-11296
    if isReaction: endReaction()                  # 11298-11301 反应中按下=只结束反应，本次手势不设 touchName（吞掉）
    else:
      _pos=getMovePos(input); _tname=checkTouch(_pos)   # 11304-11305
      if _tname != null:                          # 11307 命中部位
        touchName=_tname; posSampler.setSample(_pos); swipeStat=0; swipeDeg=[]; baseTouchPos=_pos; areaOutCt=0; areaKeepCt=0   # 11309-11316
        # 未命中：touchName 保持 null → 本手势无拖尾/无 posSampler/无 kick；touch_effect 仍播
  elif isReaction && fukiStat>=3: ... toStandbyWaitCt ... endReaction()   # 11326-11337 未按住时反应超时收尾
  if getTouching: touchPos = _pos                 # 11340-11344
```
- `checkTouch`（12278-12302）：遍历 `touchList`，`emt.contains(tname,x,y)` 命中第一个；`hit_arm_la/lb→hit_arm_l`、`hit_arm_ra/rb→hit_arm_r`；未命中 null。**拖到头以外（另一部位或人物外）= `_tname != touchName` = 出区**（"头→身体外"同一条路径）。
- `getMovePos/getTouching/getTouched/getReleased`（11350-11403）：触摸模式直接转 `input.*`；否则模拟量。`getTouching`=手指按着，`getTouched`=按下边沿，`getReleased`=抬起边沿。
- `lotReaction`（12184+，`isReaction=true` 在 12555）：抽 fuki 并开始反应（文字/语音/口型）；`endReaction`（12063-12091）清文本/停语音/复位表情/`isReaction=false; fukiStat=4; endReactWaitCt=0`。

### A3 modeFix 判定（PosSampler，14117-14342）
- 构造（14143-14185）：设备宽 cm = 2.54×widthPx/dpi；分档 <10 / <16 / <20 / ≥20 cm → idx 0..3（vita 固定 1）；`moveDist=[10,5,4,4]` 舞台px、`swipeDist=[120,60,48,48]`（给 checkSwipe/甩动，**与 modeFix 无关**）；`mSqrMvDist=moveDist²`、`mSqrSwDist=swipeDist²`；`mMode=0`。
- `setSample(x,y)`（14188-14224）：写 128 项环形 buffer（带 `frm=getPassedFrame()`）；mode0 → `mBasePos=(x,y)`、mode=1；mode1 → `checkDistance(mBasePos, cur, mSqrMvDist×mZoom)`，`sqrMag ≥ 阈` → `mMoveDeg=atan2`、**mode=2**；mode2 不再变。
- `isModeFix() = (mMode==2)`（14313-14316）；`resetMode()`：mode=0、mSwipeExist=null（14318-14322）；`getLastPos() = buffer[mIdx]`（14292-14295）。
- **modeFix = 本次触摸中手指离按下点位移 ≥ moveDist×√mZoom 后粘滞为真**。mZoom = `listOfsBase[0].zoom`（10648）→ R22 已核 = ZoomDef[0] = 0.7 ⇒ 有效阈值 = `[10,5,4,4]×√0.7 = 8.37 / 4.18 / 3.35 / 3.35 舞台px`。flat 用 `[10,5,4,4]×0.83666` 同口径。
- **推论：长按不动（位移 < 阈值）→ modeFix 永远 false → `swipe_effect` 拖尾不会启动**（11237 在 isModeFix 分支内）；只有 touch_effect 中心环 + 星。R36 §① "不移动的长按也会起拖尾" 错（R21 §5.2 "长按不动不发射" 对）。**kick（hold 300f）也必须先 modeFix**：长按不动 5s 不 kick；若 5s 后再移动 → modeFix 那帧才 kick（`_kickReaction` 只在同区 else 分支置位，11243 在 modeFix 分支处理）。

### A4 PC 帧级行为表（输入 → 帧 → touchName / 计数 / motSwEff / 其它）

记 T=按下帧，f=passedFrame（60fps≈1/帧）。

| # | 场景 | 帧/条件 | touchName | areaOut / areaKeep | posSampler | motSwEff（coord / visible / motion） | motEff / 其它 |
|---|---|---|---|---|---|---|---|
| 1 | DOWN 命中部位 | T（getTouched） | =tname | 0/0 | mode=1, base=down | 不变（通常 visible=false） | motEff.play("touch_effect",1)+visible+coord=down；41f 单次 |
| 2 | DOWN 未命中（背景/人物外） | T | null | — | — | 不变 | 仅 touch_effect；无 trail/kick/fuki |
| 3 | DOWN 时 isReaction | T | **保持 null**（本次手势吞掉） | — | — | 不变 | motEff 播；endReaction()；UP 不抽 fuki/不 release |
| 4 | 长按不动（<阈值） | T+1… | =tname | 0 / 累加 | mode=1（永不变） | 不变（不播、不可见） | 无 trail；areaKeepCt≥300 只置局部 _kickReaction，但只在 modeFix 分支消费 → **不 kick** |
| 5 | 首次移动过阈值 | 帧 k | =tname | 0 / 累加 | setSample→mode=2 | **本帧**：setCoord(finger)；!visible 或 motion!="swipe_effect" → play("swipe_effect",1)+visible=true；此后每帧跟手 | isTracking=true（首帧）；delayTouchPos=baseTouchPos |
| 6 | 同区持续按住+移动 | 帧 k+… | =tname | 0 / 累加（≥300→本帧 kick） | mode=2 | 每帧 setCoord(finger)；motion=swipe_effect 循环 60f 持续发射（ring_2 每 1.5f 1 颗 + flash 每 1.5f 1 颗，随手指） | — |
| 7 | 按住同区达 300f 且 modeFix（kick） | 帧 m | =tname | **reset 0** | mode=2 | 本帧 setCoord(finger) 后：lotReaction(1)；swipeDeg=[]；**play("swipe_release_effect")**（coord=当前手指；旧拖尾 emitter content 失效→旧拖尾立即不画） | fuki/voice 起；isReaction=true |
| 8 | 拖出原部位（含拖到别的部位） | 出区第 1…29 帧 | **仍 =tname** | areaOutCt 累加；areaKeepCt **暂停**（不累加、不置 kick） | 仍每帧 setSample(finger)（modeFix 粘滞） | **仍每帧 setCoord(finger) → 拖尾跟手**（含手指停在区外：停在手指处继续发环）；非反应时若 motion 不是 swipe_effect 会重播 swipe_effect（kick 后见 #9） | touch_effect 独立照放（固定 DOWN 点，不跟手，41f）；isTracking 不变 |
| 9 | 拖出且 kick 后（isReaction、文本/语音未完） | 出区帧 | =tname | areaOutCt 累加 | setSample **跳过**（11204-11206 早退） | setCoord **跳过** → release 环停在 kick 位置不动；拖尾不恢复 | release 效果按 31f 播；文字/语音结束→held 41f 后 endReaction+play swipe_effect+baseTouchPos（见 #12） |
| 10 | 出区第 30 帧（areaOutCt≥30） | 帧 n | **null** | — | resetMode（mode=0） | **visible=false（整个对象立即隐藏；旧拖尾粒子一并不可见）**；isTracking=false | 本手势不再恢复（touchName null，需新 DOWN）；touch_effect 仍照放 |
| 11 | 出区 0–29f 内回区 | 帧 | =tname | areaOutCt=0；areaKeepCt 从暂停值续累 | 持续 setSample | 持续 setCoord（拖尾未中断、不重播） | 与没出过区等效（仅 areaOutCt 归零） |
| 12 | 按压中反应结束（文本空+语音停，按钮仍按住） | endReactWaitCt>40（41f≈683ms） | =tname | 同区照常 | 同区 | endReaction()；**play("swipe_effect")+visible=true**；baseTouchPos=当前 pos；随后 setCoord(pos) → 拖尾在当前位置恢复 | fuki 收尾；之后继续 #6 |
| 13 | 同区 UP 且 modeFix 且 !isReaction | UP 帧 | →null | — | resetMode | coord 保持最后按着帧位置；**play("swipe_release_effect")**（31f：L0 0060 0–10f、L1 0082 0–15f、L2 0081 0–15f、星 20 颗 t0、L4/L5 20+20 颗） | lotReaction(1)（fuki）；isTracking=false |
| 14 | 同区 UP 且 !modeFix | UP 帧 | →null | — | resetMode | 不动（不会可见） | lotReaction(0)（tap 反应）；**无 release** |
| 15 | 同区 UP 且 modeFix 且 isReaction | UP 帧 | →null | — | resetMode | 不播 release（保持当前）；coord 停最后 | 不抽新 fuki（PC 11263-11273）；反应自己收尾 |
| 16 | 出区 UP（含出区 0–29f 的 UP） | UP 帧 | →null | — | resetMode | **visible=false**（无 release） | **无 fuki、无 lotReaction**（lastPos 在区外 → 11261 不成立） |
| 17 | 出区≥30f 后 UP（touchName 已 null） | UP 帧 | null | — | — | 已隐藏 | getReleased 分支不进入（getTouching/getReleased 只在 touchName!=null 内）→ 什么都不做 |
| 18 | 换装/退出 | 10692-10695 | — | — | — | visible=false；退出时 posSampler=null | — |

要点（对 ③ 直接相关）：
- **出区 = 跟手**：0–29f `motSwEff.setCoord(当前手指)` + `posSampler.setSample(当前手指)`；不是"钉在最后入区点"。真正的"冻结"只发生在 **isReaction 文本/语音播放中**（11204-11206 早退 → setCoord/setSample 都跳过）；以及 **出区≥30f 后直接隐藏**（不会留在最后位置）。
- **隐藏是对象级**：`motSwEff.visible=false` 让整支 MotionPicture（含已发射的 23f/26f 粒子）立刻不画（不是等粒子寿命）。
- **30f 只看帧累计**（areaOutCt += passedFrame），与手指是否还在动无关 → 手指停在区外也必然 0.5s 内隐藏；**30f 内回区**：areaOutCt 归零、拖尾一直跟手、areaKeepCt 续累；**30f 后回区**：touchName 已 null，本次手势不再恢复（新 DOWN 才重来），也不会有 fuki/release。
- **kick 条件**：同区按住 && !isReaction && areaKeepCt≥300 && **modeFix**；出区期间 areaKeepCt 暂停、不会新 kick；出区≥30f 后更不可能。kick 后 isReaction=true：出区 → release 环冻结在 kick 位置、30f 隐藏；同区移动 → release 环仍在 kick 位置（不跟手）；语音/文字结束 + 按住 41f → 拖尾从当前手指位置恢复（#12）；UP → 不重复 release/fuki（#15）。
- **松手 release 位置** = `posSampler.getLastPos()`（最后采样点）判定同区；实际播放坐标 = motSwEff 的 coord = 最后按着帧的 `_pos`（与 lastPos 同一值）。UP 事件的原始坐标不参与。

### A5 R36/R37 需更正的条目
1. R36 §① "不移动的长按也会起拖尾" → **错**：modeFix 需位移（§A3）；长按不动只播 touch_effect、无 trail、不 kick。
2. R37 §③ "PC 出区不跟手（setCoord 冻结）→ 拖尾钉边缘 0.5s；UP 出区无 release" → 后半对、前半**错**：0–29f 跟手；0.5s 到点**隐藏**（不是停在边缘）。PC 没有"钉边缘"阶段；"钉边缘"是 App 旧实现（出区不更新坐标）的现象。→ 修法应是"**出区继续跟手 + 帧/定时器 0.5s 隐藏**"，不是"冻结 0.5s"。
3. R37 §② 选项 (a) 的 "over 深底 ≈(99,255,255)" → 对 clamped 方案不成立：A=a0=0.627、premul=min(A,Σ) 时 G/B 上限 = A×255 + S×(1−A)；S=(40,55,80) 下 = (103,180,190)（PC (103,255,255)）。即 (a) 在暗底 G/B 会掉到 ~180；WIP 现在正是这个口径（§B5/B6）。
4. R37 §③ "flat 500ms 只在 MOVE 判定" → 对 **EX673** 成立；**WIP 已加定时器**（7584-7605）且出区仍调 drag（1288）→ 代码已按跟手+定时器改；但 1249/7584-7586 注释仍是旧口径（"冻结/PC 不调 setCoord"），必须改成"跟手；PC 11226 在 11200 块内"。
5. R36 附 ② "overlay 近似 only 更浅/更透" 只适用于"颜色被 g² 压淡"；"更透"不成立（EX673 环带实际更不透明：衰减 0.38→0.63，§B5）。

### A6 App WIP 对照（02:35 版本）与残差

| PC 行为 | WIP 现状（行号） | 判定/残差 |
|---|---|---|
| 出区 0–29f 拖尾跟手 | MA 1287-1289：`if (skinModeFix && skinPetting && !skinReacting) renderer.skinshipDragFx(pdF[0],pdF[1])`（不再要求 inZone）；1249/7584-7586 注释仍写"冻结/PC 不调 setCoord" | 代码 ✓、**注释 ✗ 需改** |
| 出区 30f（500ms）隐藏，与是否移动无关 | MA 1251-1256 出区首次 postDelayed(skinPetOutRun, skinPetOutThreshMs=500)；7589-7605 到点：skinCharOut=true / skinPetting=false / skinHeldTrail=false / stopSkinshipDragFx（fxRt.dragStop+resetDrag→粒子清空=PC 隐藏）/ flatFlickUp / skinModeFix=false / skinHoldPending=false / skinHoldGen++；UP/CANCEL/回区/退房均 removeCallbacks（1048/1271/1483/1601/1643/9529） | ✓（±1 帧可接受）；`--ei petoutms` 可调 |
| 30f 内回区继续跟手、areaKeepCt 续累 | inZone 分支 1269-1273 清 skinPetOutAt/移除定时器；1249-1290 拖尾未中断 | ✓（hold 计时不暂停 → 见下） |
| 出区 UP：无 fuki/无 release | UP 1594：`zUp2 = if (skinCharOut) null else zone(up)`；1604 `zDown!=null && zUp2==zDown` 才 fuki/release；else 只 log "release outside zone"（1627-1629）；1603 stopDragFx | ✓（出区<500ms 时 zUp2=区外点≠zDown → 同路径 ✓） |
| 出区≥30f 后回区不再恢复 | skinCharOut 保持 true → 1274 `if (!skinCharOut)` 跳过；UP zUp2=null → 不 fuki | ✓ |
| 出区不能新 kick | 1281 加 `inZone &&`；定时器/left-char 时 skinHoldGen++；`fireSkinHoldKick` 只在 modeFix+inZone 触发 | ✓ |
| kick 后出区：release 冻结、30f 隐藏；同区移动不跟手；语音完+41f 恢复 trail | WIP：kick → fireSkinHoldKick（8659）stopDrag+startSwipeFx(kick pos)+fuki(1)；反应中 MOVE 1243 块仍执行，但 1287/1307 的 drag 在 skinReacting 时被排除（1311 stopDragFx）→ 无拖尾；release 是独立 runner、位置固定 kick 点；30f 定时器到点 stopSkinshipDragFx（只清 drag，不清 release）→ **PC 的 30f 会把 release 环也一起隐藏（motSwEff 同一对象），WIP 的 release 环会继续播完** | 差异（小）：出区 30f 时是否同时隐藏 release 环。PC：是。WIP 若要贴 PC：left-char 时若 release 正在播也停/隐（如 fxRt 加 cancelRelease/隐藏）。记录/可选 |
| 出区期间区域计数只暂停、hold 300f 不暂停 | WIP：hold 定时器 5000ms 自 DOWN（1106-1117）固定，只看 `gen==skinHoldGen && skinTouchZone==z && !skinReacting`；出区 <500ms 又回来时 PC kick 时点=5s+出区时长，WIP=5s（最多早 0.5s） | 残差（小，记录；可选：从 hold 起点扣出区累计） |
| 出区期间 flatFlickMove 仍更新 modeFix | 1279 `if (!skinReacting) flatFlickMove(pdF)`（同/出区都调）✓ PC 11227 setSample 也照做 | ✓ |
| UP release 位置=最后按着点（不是 UP 坐标） | WIP 1615 `startSkinshipSwipeFx(pb2[0],pb2[1])`=UP 点；PC=最后采样点（≈上一帧手指） | 残差几 px（记录） |
| 拖尾 surface 在上 | SkinshipDragFxView.kt:37 `setZOrderOnTop(true)`；MA 8883-8889 add rootView+bringToFront；r86_drag_hold_29s 可见环在头发/脸之上 | ✓（"被盖"非 z 序，§B5） |

---

## B. PC 渲染：层序、混合、颜色

### B1 层序与 priority 语义（已核）
- **state 内 priority 数组**：`priority[{time,type,content:[...]}]` 的 content 是**扁平层下标、按"最前→最里"排列**（数组首元素=最前=最后画）。证据：MotionDoc.kt:821-868（EX12-B：album/normal [22..0] 中 panel_lay(0) 必须最下，反了"整块底板盖住缩略图"；实测）；`layerIndexMap` 只是同名 label 的实例索引（touch {"icon1":2,"レイヤ1":3}、release {"icon1":2,"rainbow_circle":5,"レイヤ1":3}），**不参与排序**（pc_side_report.md:286/307 同向）。
- `touch_effect/touch_effect`：层 0/1/2 = 0060 三环，层 3 = 星发射器；`priority=[3,2,1,0]` ⇒ 最前=层3（星）→ 绘制序（后→前反推）：**L0 0060 → L1 0060 → L2 0060 → 星**。
- `swipe_effect/swipe_release_effect`：层 0/1/2 = 0060/0082/0081，层 3 星，层 4/5 rainbow_circle；`priority=[5,4,3,2,1,0]` ⇒ **L0 0060 → L1 0082 → L2 0081 → 星 L3 → L4 → L5**（rainbow 最前）。→ **rainbow 确实在中心环之上**；touch 整组在 release 整组之下（motEff 6 < motSwEff 8）。
- `swipe_effect/swipe_effect`（拖尾，loop 60）：`priority=[1,0]` → L0 环发射器 → L1 flash 发射器（flash 在最上）。
- `ring_2`：`priority=[1,0]` → L0 彩色环（normal）→ L1 提亮层（color=-1，MODULATE2X 2×，normal）→ L1 在最上。
- `ring_flash_base`：`priority=[1,0]` → L0 0086（bm19 乘算族）→ L1 0086（bm17 加法）。
- MotionPicture 之间：数值大=在上（§A1）。
- **App 层序现状**：MotionDoc.parts 返回 back→front（orderAt 反着取，sample 985-990）；FxRuntime 用 parts 下标当 order（L0..L5）；frame()：touch 先 → release 后（release order +=1000）；WIP drawFxDrawsCanvas：touch/release 内先 rings（L0..L2）→ others（星、rainbow 按 order 4/5）→ **层序 = PC**。r86 日志 tags=TTT…RRR ✓、release 列表 0:0060(1000) / 1:0082(1001) / 2:0081(1002) / 3:0061(1003) / 4:ring(1004) … ✓。

### B2 混合语义（字节级；`work/_ring_report.md` §C.2 + `emote.rs`）
- PC 用表（`Plastic Memories.exe` @0x6A3AC8 / RVA 0x2A3AC8：6 行×6 dword；列序 [BLENDOP, DESTBLEND, SRCBLEND, BLENDOPALPHA, DESTBLENDALPHA, SRCBLENDALPHA]；emotedriver.dll 8×3 版前 6 行逐值相同；索引 = **bm & 0xFF0F**（低 4 位选行；0x10 位只切 MODULATE2X 纹理路径，不参与选行））：

| bm | 行 | 颜色方程 C' | alpha 方程 A' | 本作用途 |
|---|---|---|---|---|
| 16（缺省 0x10） | row0 = (ADD, INVSRCALPHA, SRCALPHA, ADD, INVSRCALPHA, SRCALPHA) | C_src·a + C_dst·(1−a) | a + A_dst·(1−a) | 普通 alpha：touch/release 的 L0（0060）、星 t≥10、ring_2 两层 |
| **17** | row1 = (ADD, **ONE**, SRCALPHA, ADD, **ONE**, **ZERO**) | **C_src·a + C_dst** | **A_dst（不变！）** | **加法**：touch L1/L2、release L1/L2、星 t<10、ring_flash L1 |
| 19 | row3 = (ADD, INVSRCALPHA, DESTCOLOR, ADD, ONE, ZERO) | C_src·C_dst + C_dst·(1−a) | A_dst | 乘算族：ring_flash L0（拖尾 flash） |
| 20 | row4 = (ADD, ONE, INVDESTCOLOR, ADD, ONE, ZERO) | C_src·(1−C_dst) + C_dst | A_dst | 滤色（本数据 FX 无） |
| 21 | row5 = (REVSUBTRACT, ONE, SRCALPHA, ADD, ONE, ZERO) | C_dst − C_src·a | A_dst | 减色（FX 无；meswin 环） |

- **关键推论**：
  1. **bm17 加法只改颜色、不动 dst alpha**；在 PC 的不透明后缓冲上等价于 C_out = C_scene + C_src·a（不遮场景、不产生 alpha 盘）。overlay 的正确对应：alpha 只由 normal 层（row0）决定，加法层贡献 0 alpha。
  2. **MODULATE2X / color**（`emote.rs:2980-3008, 3271, 3495-3504`；`StageRenderer.kt:16936-16954` 已按此实现普通部件）：bm 高半字节 0x10 ⇒ 纹理色 × 顶点色 ×2；顶点色中性值 0x80（128）；**无 color 字段**时：`(bm&0xF0)==0` → 白 0xFFFFFFFF（有效 ×1）；否则（0x10/0x11/0x13）→ 0x808080FF（0.5）→ **×2 后有效 = 1.0（原色）**。→ R25 P3-1 的"无 color+bm17 可能 0.5 灰、亮减半"**解除**：有效色 = 纹理原色（R36/EX673 按白 1.0 正确）。**color:-1（0xFFFFFFFF）** ⇒ 2.0×（打亮，饱和到 255），**不是加法**；本数据 FX 里只有 **ring_2 L1** 用它（t4/t10 帧 color:-1、bm 缺省 16）→ ring_2 L1 = 同图标 2× 提亮的 normal 层。（EX25 把 EXTRA 面板 press 的 color=-1 当加法是那几处的经验近似；与引擎/本处不同，勿混用。）
  3. 图标采样是 8-bit sRGB 固定管线的逐层 clamp；加法饱和在每层后（我的模拟同口径）。

### B3 图标结构（`tex#001-texture.png`；`pc_fx_icon_stats.py`、`pc_fx_icons.py`、`pc_fx_icon_*.png`）

| icon | 尺寸/原点 | 结构 |
|---|---|---|
| 0060 | 87×86, origin(44,45) | 空心软环：r<22 **alpha≈0（中心透明）**；r22–28 α≈0.07 蓝 (48,143,251)；r28–33 α≈0.34 蓝 (50,143,247)；**r33–38 α≈0.88 环带，色 (175,212,244) 浅蓝白（opaque 像素多在此；a>0.9 的 807px 均值 (208,235,252)）**；r38–43 α≈0.22 蓝晕 (76,142,215)；r>43 α≈0.03 外晕。可见像素 2414/7482=32%；蓝色像素（R<80）1370 个均值 (52,142,244) α≈0.29；亮像素（R>200）524 个 = (234,251,255) α=1.0 |
| 0081 蓝 / 0082 紫 / 0083 粉 / 0084 橙 / 0085 绿 / 0086 青绿 | 同尺寸/原点(43,44) | 与 0060 **同一 alpha 分布**（仅颜色不同）：(103,176,248) / (184,105,248) / (249,104,177) / (250,182,103) / (174,251,104) / (104,251,181)（a>0.5 均值）；opaque 核偏亮（如 0081 (121,188,251)、0082 (197,123,251)） |
| 0061 星 | 15×15, origin(7,7) | 黄白小星 (246,250,192)，a>0.05 45px，r<10 |

- **结论**：PC 的 0060 **不是实心蓝盘**，也**没有**不透明背景层；"蓝晕" = r22–33/38–43 的低 alpha 蓝色光晕 + 三层叠加；"中心环看起来是一整片"在 PC 来自 3 层 0060 的叠加（t0：L0/L1 同尺寸大环 + L2 小内环；t2 起三环几乎同尺寸）。

### B4 PC 颜色目标（公式 + 数值）
**公式**（逐像素，按绘制序；S=场景/背景；a_i = opa_i(t)×iconAlpha_i(pixel)；C_i=图标色；C_i 可含 2×）：
- touch：`out = S·(1−a0) + C0·a0 + C1·a1 + C2·a2`，再叠星（t<10 加法：+C·a；t≥10 normal：C·a+out·(1−a)）。
- release：`out = S·(1−a0) + C0·a0 + C1·a1 + C2·a2`（C0=0060、C1=0082 紫、C2=0081 蓝），再叠星、再叠 L4/L5 rainbow（normal：C_r·a_r + out·(1−a_r)；a_r 含 ring_2 L0+L1，L1 2×）。
- **场景衰减/alpha 输出**：只有 normal 层：touch/release 中心 = a0（=L0 opa × iconAlpha0：环带 0.3–0.63，光晕 0.02–0.1，中心/内环=0）；ADD 层 0；rainbow = 自身 a（L0+L1 合成 0.28–0.63 峰值）；星 0.188×iconA。
- **锚点值**（lead/R36 的 (177,255,255)）：若把像素当作"蓝色光晕色 (52,142,245) 且 iconAlpha=1、3 层 opa=.627"：over 白 255 → (183,255,255)；over 黑 → (89,255,255)；R = 88 + 0.373·S_R → S_R=235 时 **177**。即 (177,255,255) = 蓝光晕像素在近白底上的 PC 值。但真实图标 iconAlpha=1 处颜色是 (208,235,252)（浅蓝白）→ 3 层叠完 = **纯白 (255,255,255)**；蓝色光晕只出现在 iconAlpha 0.2–0.65 的光晕带。→ **真实 PC 像素是"白核 + 青蓝光晕"**：over 白：核心 (255,255,255)、光晕 (208,250,255)~(241,255,255)；over 深底：核心 (240,253,255)、光晕 (59,113,180)~(140,197,227)。
- **数值表**（`pc_fx_sim_glow.py`；core=L0 alpha>0.9，glow=L0 alpha 0.25–0.65；白=240、深=(40,55,80)、发色=(232,228,242)）：

| 时刻/像素 | 背景 | PC | EX673（maxOpa 组） | WIP（A=a0 / premul≤A） | **EXACT**（A=a0 / premul≤255） |
|---|---|---|---|---|---|
| touch t0 glow | 白240 | **(208,250,255)** | (181,208,238) | (208,243,243) | =PC |
| touch t0 core | 白240 | **(253,255,255)** | (240,251,255) | (248,249,249) | =PC |
| touch t0 glow | 深底 | **(59,113,180)** | (46,83,130) | (59,106,124) | =PC |
| touch t0 core | 深底 | **(240,253,255)** | (178,205,227) | (173,179,189) | =PC |
| touch t2 glow | 白240 | **(247,250,253)** | (197,221,243) | (237,240,242) | =PC |
| touch t2 core | 白240 | **(254,255,255)** | (224,237,245) | (246,246,246) | =PC |
| touch t2 glow | 深底 | **(140,197,227)** | (80,112,150) | (75,90,112) | =PC |
| touch t2 core | 深底 | **(214,239,249)** | (121,142,163) | (135,144,158) | =PC |
| touch t4 glow | 白240 | **(241,255,255)** | (206,223,240) | (236,242,242) | =PC |
| touch t4 core | 深底 | **(171,218,249)** | (90,116,146) | (114,124,140) | =PC |
| touch t8 glow | 白240 | **(249,252,254)** | (230,235,240) | (238,241,241) | =PC |
| touch t8 core | 深底 | **(77,99,126)** | (52,69,95) | (77,95,115) | =PC |
| release t0 glow | 白240 | **(233,232,254)** | (196,193,240) | (231,230,243) | =PC |
| release t0 core | 深底 | **(235,228,252)** | (163,153,214) | (171,177,188) | =PC |
| release t2 glow | 深底 | **(81,89,163)** | (53,63,106) | (67,81,105) | =PC |
| release t2 core | 深底 | **(155,158,225)** | (82,90,129) | (112,123,140) | =PC |
| release t3 core | 深底 | **(111,118,162)** | (62,74,104) | (93,106,126) | =PC |

- 环带均值（`pc_fx_sim_table.py`）：touch t0 白：PC (243,254,255) / EX673 (220,237,250) / WIP (239,248,248)；t2：PC (250,253,254) / EX673 (214,232,246) / WIP (242,245,246)；t4：PC (254,255,255) / EX673 (208,225,241) / WIP (244,244,244)。深底：PC (205,232,250)/(189,227,241)/(156,205,244)，EX673 (151,181,211)/(108,134,162)/(83,110,142)。release t0 白：PC (247,247,254) / EX673 (221,211,249)；深底 PC (206,202,246) / EX673 (142,135,200)。
- **rainbow（ring_2，0082/0085/0083，age=10）**（`pc_fx_sim_ring2.py`）：2× 时 PC：白 (239,199,249)/(237,249,201)/(249,200,238)，深 (180,145,202)/(179,195,154)/(190,145,191)；**1×**：白 (201,146,245)/(194,247,145)/(246,146,197)，深 (142,92,198)/(135,193,98)/(187,91,150)；EX673（×g=0.5 且 2×）：白 (239,219,244)/(238,244,220)/(244,220,239)，深 (110,100,141)/(109,125,117)/(115,100,135)。→ **EX673 在暗底把彩虹压掉约 40%**；WIP 移出组后=自身（好），但 1× 会偏暗/偏饱和；**补 2× 后 = PC**。
- 星：0061 (246,250,192)；PC 有效 alpha = 0.188×iconA（t<10 加法加色、不改 alpha；t≥10 normal）；EX673 实际 0.188×g（0.08–0.12）；WIP 单独画（0.188；ADD 时 alpha 略加 → §B6 残差）。

### B5 为什么 EX673 偏淡 + 被"盖"（已量化）
- EX673（saveLayer alpha=g，g=组内所有 draw 的 opa 最大值；r86 日志：touch 0.350 / release 0.417–0.554）：
  - 组内：L0 normal（premul C0a0，alpha a0）→ L1/L2 ADD（premul += C_i·a_i；**alpha += a_i**，Canvas ADD 连 alpha 一起加）→ layer alpha = min(1, a0+a1+a2)=1（环带/光晕）；restore ×g：out = g·Σ + S·(1 − g·min(1,Σa))。
  - **颜色 = g·Σ**（Σ 已含 a_i=opa×iconA）→ 相对 PC 的 Σ 再乘 g≈0.35–0.63 → 淡；白底 R = g·Σ_R + (1−g)·240（200–240；比 PC 低/高不定），**G/B 达不到 255**（EX673 实测 (208,230,248)：G 230/B 248 vs PC G/B 255）→ 发灰白。
  - **衰减（alpha 盘）**：A_eff = g·min(1,Σa)。环带 t0：PC 0.38（a0 均值）→ EX673 **0.63**（多 0.25 遮罩）；**L2 小内环**（A0≈0 处）：PC **0.00**（纯加色）→ EX673 **0.37–0.38**（t0）/0.16–0.21（t4）→ 环内多出一圈 0.2–0.4 的淡蓝"内环/底盘"；r86_overlap 截图头顶那团蓝白雾就是它（touch t8 三环半径 24–30 舞台px + release 大环）。
  - **四散/星二次衰减**：也在同组 → 有效 alpha = 自身×g：rainbow 0.28–0.63 → **0.18–0.30**；星 0.188 → **0.08–0.10**；叠在 0.3–0.6 的淡罩上 → 视觉上"被中心环的背景盖住"（绘制序在其下，但亮度被压掉一半多，且中心罩把它洗白）。
  - **ring_2 L1 2× 未做**：FxRuntime 只传 icon/bm，无 color → 1×；ring_2 的 L1 白提亮层变弱 → 彩虹偏淡/偏饱和（§B4）。
  - **z 序不是原因**：SkinshipDragFxView.kt:37 `setZOrderOnTop(true)`（EX254）；MA 8883-8889 加在 rootView 最上并 bringToFront；拖尾在独立 Surface，不进 overlay FX 列表（r86 日志 overlay 仅 touch/release）；r86_drag_hold 截图可见拖尾环在角色/头发之上。
- 其它方案数值（均已模拟）：
  - S1（组 alpha=L0 opa，其余同 EX673）：颜色仍 g·Σ（t0 同 EX673；t2 白 (217,233,245) vs PC (250,253,254)）→ **只解决四散/星不衰减，不解决中心淡**；R37 §②(a) 的预期"贴 PC"只对白底/蓝核成立。
  - S2（不做组、ADD 直接叠 overlay）：alpha 被 ADD 累加饱和 → 环带完全挡住场景；白底 (191,225,249) vs PC (250,253,254)，暗底接近 PC；不推荐。
  - S7/S7b（组 alpha=a0 + 组内 L0 按 opa=1 + ADD 层按 opa_i/a0 提亮）：白/暗环带接近 PC（t2 白 (247,251,254)），但 **L2 小内环**处 L0 几乎透明而 ADD 提亮 → 衰减=g≈0.46–0.63 vs PC 0（白底内环 (214,227,241) vs PC (245,247,247)）→ 仍有内环罩；不推荐。
  - **EXACT（=WIP 框架 + 3 处修改）**：表里每格 = PC。原理：A=a0（normal 层 alpha，缺失=0）；premul=min(255, N+B)（premul 允许 > A）→ SRC_OVER 贴回 → out = premul + S·(1−A) = Σ + S·(1−a0) = PC 的 clamp 后结果。

### B6 可落地的正确合成（推荐顺序）

**方案 1（推荐，改动最小）：把 WIP 的离屏中心环合成改成 EXACT。** 现状（StageRenderer.kt 02:35 WIP；行号会漂移）：
- 17854-17855：把 `rings[0]` 当 N（L0 normal）、`rings[1..]` 当 B（加法）→ **应按 `d.bm==17` 分类**（release t≥10 / touch t≥20 后 L0 不存在，rings[0] 就是加法层 L1；现在会把它当 normal，A=a1 → 又产生 0.2–0.3 的淡罩）。
- 17866：`val A = if (al > 0) al else (if (bAl > 255) 255 else bAl)` → **改成 `val A = al`（normal 层 alpha 合成，缺失=0）**；不要把加法 alpha 当 A（否则 L2 内环 A≈0.6 → 白底内环 (161,201,240) vs PC 白；暗底/白底都错）。
- 17868-17870：`var r = nR + bR; if (r > A) r = A` → **改成 `if (r > 255) r = 255`**（G/B 同理；premul 允许 > A）。
- 17873 之后：`bn.copyPixelsFromBuffer(...)` 后建议 `bn.notifyPixelsChanged()`（确保 HWUI 重传纹理）；再 `c.drawBitmap(bn, ...)`（Paint：alpha=255、xfermode=null、SRC_OVER）。
- 预期：out = Σ + S(1−a0) = PC（§B4 EXACT 列）；L2 内环 t0 白底 = 白（PC ✓）、深底 = 亮蓝；release t10–15（无 L0）= 纯加色、不遮场景。
- **必须真机验证的假设**：HWUI/Skia 画 ARGB_8888 位图时是否保留"premul RGB > alpha"（不截断/不重新预乘）。验证法：冻结 tap t2，让环带落在**深色背景**上（如头左侧窗外/暗部）：若亮点处 G/B 达 ~230–255（PC 值）→ 未被截断；若变成灰 (173,179,189)/(135,144,158) 这类 → 被截断。**若被截断**：回退 clamp 版并至少把 A 改成 max(a0, maxPremul/255)（保证加色可见；白底会略暗），或转方案 2；两版留 `--ei fxfx 0/1` A/B。
- 另：`others`（星、rainbow）已按自身 opa 画 ✓。**rainbow 2×**：FxRuntime.Draw 增加 tint2x（或 hasColor/color，来自 MotionDoc.Part.hasColor && color==-1）；drawFxOne 里 Paint.colorFilter = ColorMatrixColorFilter（RGB 对角 2×、alpha 1×；normal 层）→ ring_2 L1 1×→2×；drag 表面同样处理。**星加色**：t<10 的星 bm17 目前 xferAdd 直接叠 overlay（alpha 也 +≈0.1）；可接受并记录（暗/白底差几个 8-bit 级；中间调 ≈ −10）。若要精确：把加色星也画进加法位图（B）或另做 alpha-0 小位图。
- 颜色采样验收见 §C。

**方案 2（PC 精确，改动稍大）：FX 走 GL 真混合。** GL 混合已按表实现（`setBlend`：17→SRC_ALPHA,ONE；19→DST_COLOR,ONE_MINUS_SRC_ALPHA；16→SRC_ALPHA,ONE_MINUS_SRC_ALPHA；`drawFxDrawsGl` 用 d.opa、bm）。现在 `uioverlay 0` 看不到 FX 的**根因已定位**：`drawFrameInner` 先 `drawScreen()`（1127；`drawSkinship()` 末尾 15232-15236 画 FX）→ 后 `flatRoom?.draw()`（1159）→ **flat 角色把 GL FX 整块盖住**（r85_gl_tap_body_t2 完全没有环 ✓）。修：把 FX 的 GL 绘制移到 `flatRoom.draw()` 之后（在 1159 后，若 `fxOfficial && !skinUiOverlayOn` 则 `fxRt.frame()` + `drawFxDrawsGl`，并去掉/条件化 15232-15236 的 GL 分支）。代价/差异：overlay 其余内容（fuki、close、面板）会在 GL FX 之上 → PC 是 fuki(4) < FX(6/8) < close(12)：close ✓（上）、fuki ✗（上，PC 在下；仅触点落在气泡区域时可见，气泡在下方 370–591×350–381）；面板（6）在 FX 上（PC swEff 8 在面板上；但触点在面板区时 mode 1 无 FX，影响小）。若以后要"PC 精确 + 层序全对"，把 fuki 也搬到 GL 或单独层。**选方案 2 则 overlay 的 fxDraws 不再画（避免双份）**。

**方案 3（最小、不推荐单独用）：只改 EX673 的 g + 把星/彩虹移出组**（=S1+others）：颜色仍淡（t2 白 (217,233,245)）、内环罩仍在（0.29–0.42）→ 用户①②大概率仍不满意。仅作 EXACT 被截断时的保底。

**不推荐**：S2（ADD 直叠，遮挡场景）；S7/S7b（内环罩）；把 ADD 层当 normal 叠（衰减场景）。

### B7 残差/未证
- PC 侧无触摸特效实拍录屏对照（PC 数值来自数据+字节级混合表+图标像素重建；EX673 一侧已用真机 (208,230,248) 校验模型）。若要 100% 锁死，建议 PC 端录一段"点角色/长按拖动/松手"高码率屏录，对 t0/t2/t4 环带与 rainbow 做同探针。
- 拖尾（swipe_effect）在独立 SurfaceView（透明 overlay）：ring_2 为 normal 层（2× 后 = 自身 alpha）✓ 可精确；ring_flash L0 是 bm19（DST_COLOR 乘算族）→ 透明 surface 上无法对场景做 DST_COLOR（现 xferMul 在透明底≈source）；L1 是 ADD→加 alpha → 拖尾 flash 只能近似（观感小、记录）。若 FX 全搬 GL（方案 2）则拖尾也可 GL 精确。
- 粒子速度/child 是否 ×1.4（R24 已按"不乘"）；ring 出屏删/5% 扩边；release 31f 后粒子清留（R21 §9.3 未证）——不影响本轮 ①②③。
- close(12) 在 overlay 里画在 fxDraws 之前 → 仍被 FX 压（PC close 在 swEff 上）；记录/后续。
- 性能：WIP 每帧 2 张中心环位图（bw×bh，最大约 400×400~700×700 设备像素）绘制 + 两次 copyPixelsTo/FromBuffer + 逐像素循环（count=bw×bh；t0 三环 bbox 可能 ~400×400=160k → 2 张 → 320k 次迭代）→ 约 1–4ms/帧；需记 fps/p95（EX666 口径）。EXACT 不改这个成本；可在 `--ei fxfx` 诊断里打耗时。

---

## C. 给 EX674 的验收口径（可逐项测；writer 改完 + commit 后）

### C1 长按/拖动/拖出/回区/松手/kick（对象：MainActivity + FxRuntime；PC 口径见 §A4）
1) **长按不动（1–2s）**：只有 touch_effect 中心环+星；**无 swipe_effect 拖尾**（日志 `fxreport drag start` 不出现；fxdragfrz 无 draw；拖尾 Surface 无环）；5s 长按不动**不 kick**（无 swipe 台词/无 release）。移动超过 modeFix 阈值（R22 口径）后才开始拖尾。
2) **按住拖动**：拖尾环随手指（手指到哪环到哪，`fxreport drag ... pos=` 跟手）；中心 touch 环固定在按下点（touch_effect coord 不跟手，41f 后消失）。
3) **拖出原部位（头→身体外/身体）**：
   - 0–0.5s：拖尾**继续跟手**（手指移到哪、拖尾环发在哪；手指停住 → 停在手指处继续发）；不得卡在"离开瞬间/部位边缘"。判定：拖出后继续移动 50–100 设备px（未到 0.5s），拖尾 draw 的 pos 应跟随；停住不动时拖尾 pos=最后手指点（不是最后入区点）。
   - 到 0.5s（±1 帧）：拖尾**消失/停发**（日志 left char 30f/timer；之后 `fxreport drag` 无新粒子、Surface 清空）；即使手指不动也停。
   - 0.5s 内回区：拖尾不中断、继续跟手（不重播/不闪断）；areaKeepCt 续累。
   - 0.5s 后回区：本次手势不恢复拖尾；UP 不抽 fuki/不播 release（log "release outside zone"）。
4) **出区后松手**（<0.5s 或 ≥0.5s）：无 fuki、无 release（`fxreport release start` 不出现）、拖尾隐藏/清空；touch 中心环照放（与手势无关）。
5) **同区松手**（modeFix）：lotReaction(1) fuki + release（在最后按着点；=up 点 ±1 帧位移）；拖尾已停/清（旧拖尾不残留，PC 旧拖尾立即不画）。
6) **kick（同区按住 5s 且 modeFix）**：fuki act=1 + release 在手指；拖尾立即停/清；kick 后出区：release 环停在 kick 点（不跟手），0.5s 后隐藏（WIP 若保留 release runner 则评估是否按 PC 一起停——§A6 残差）；语音/文字结束后按住 41f → 拖尾从当前手指恢复；UP → 不重复 release/fuki；出区期间不新 kick（hold 计时最多早 0.5s，记录）。
7) **反应中按下**：只结束反应、本次手势不抽 fuki/不 release（PC 11300）；touch_effect 仍播。
8) 证据：logcat（skinship: left char 30f (timer/MOVE)、fxreport drag/release、fx order、fx center）、录屏/连续截图（出区 0.2s / 0.45s / 0.55s 三帧：环在手指处 → 环在手指处 → 消失）、`--ei petoutms` 可调验证定时器。

### C2 层序（用户①）
- 松手/overlap 帧（tap-release 与 hold-kick、touch+release 共存）：**四散六色环（L4/L5 rainbow）与星绘制在中心环之后**、不被中心环的罩/白雾盖住（截图：六色环清楚可辨；中心区无实心盘/无蓝白雾罩）；拖尾环在中心环之上（Surface 最上，EX254）。
- 抓帧：`--ei fxrelfrz 0/2/3/6/12`（release）、`--ei fxfrz 0/2/4/8/12/20`（touch）、overlap、hold-kick；每帧对照 PC 目标（§B4）。
- 日志：`fx order tags=TTT…RRR`；`fx center: ... rings=3 others=...`；release 层列表 1000:0060,1001:0082,1002:0081,1003:0061,1004:ring… ✓。
- 判定"无实心盘"：环内中心区（r<12 舞台）衰减≈0（同帧删/加 FX 对比背景亮度，或颜色探针：中心区背景像素保持原样）；L2 内环处（t0/t2）白底应为"加亮/白"、深底应为亮蓝（不是蓝灰环）。

### C3 颜色（用户②；核心目标值）
- 采样口径（同 r85_color2.py）：tap 在**白色制服**（stage≈(480,345) → dev (1000,720)），annulus r8–95 设备px，取 `B−R>10 & lum>150` 中位；并加**深底**样本（触点放在暗背景可达处，或取环落在暗背景上的像素：`B−R>10`）：记录均值/中位。
- 目标（真实图标模型，环带均值）：over 白240：touch t0 **(243,254,255)**、t2 **(250,253,254)**、t4 **(254,255,255)**；over 深底：t0 **(205,232,250)**、t2 **(189,227,241)**、t4 **(156,205,244)**；release t0 白 **(247,247,254)** / 深 **(206,202,246)**，t2 白 **(249,252,255)** / 深 **(141,146,217)**，t3 白 **(244,246,251)** / 深 **(105,113,163)**。
- 判定阈值（建议）：白/人物底：**G、B 中位 ≥ 248（应到 250–255）**，R 在 PC±20 内；深底：G、B 与 PC 差 ≤25，**不再出现灰/暗**（WIP 现 dark core (173,179,189) vs PC (240,253,255) → 直接判负）；环带/中心背景可见（非实心）。
- 基线对照：EX673 实测 (208,230,248)（白）；模拟 EX673 t2 (214,232,246)。修后应到 (250,253,254) 附近（WIP 白 (242,245,246) 接近；EXACT (250,253,254)）。
- rainbow：单环/松手 t6–t12 六色环颜色 = 原图六色（蓝/紫/粉/橙/绿/青绿）且**暗底亮度≈PC**（0082 age10 深底：PC (180,145,202)、EX673 (110,100,141)、1× (142,92,198)、2× (180,145,202)）；白底 G 明显更高（2×：199 vs 1×：146）→ 据此判 2× 是否生效。星 0.188×iconA（白/暗与 PC 差 ≤15）。
- 若 EXACT 的 raw premul 被截断：深底会显示 clamped 值（灰/暗）→ 按 §B6 处理并在 notes 记录"暗底欠饱和"；不能声称"PC 精确"。
- 探针：沿用 `work/flat_impl/r85_color2.py` + 新增暗底探针；截图命名 r87_*。

### C4 回归/其它
- z 序复核：`SkinshipDragFxView.kt:37` `setZOrderOnTop(true)` 仍在；MA 8883-8889 add+bringToFront；拖动中拖尾在 overlay/中心环之上（截一张"拖尾环穿过中心环"的帧）；overlay FX 列表不含 drag。
- fuki 仍在 FX 之下（overlay 顺序 fuki→fxDraws）；close 记录；legacy `--ei fx2 0` 不变；`--ei uioverlay 0`（GL）若顺手修了方案 2 则验收 GL tap 环出现且为 PC 色（否则记录"GL 回退不显示，已知"）；accept 7/7、crash 0B、recents clean；fps/p95（EX666 口径）不退；拖尾帧率。
- 文档：R25 P2-②/③、R36 附、R37 §③ 更正（出区跟手、30f 隐藏、不钉边缘；bm17 alpha=dst；0060 无实心盘；EX673 maxOpa=g² 双重衰减+内环罩；2× 缺失）；notes 记录方案选择/残差（fuki/close 位置、flash bm19、星加色、hold 计时、release 位置、raw premul 假设、PC 无实拍）。

### C5 给用户的解释（可引用）
1) ① 不是 z 序，也不是贴图里有个不透明底：PC 中心环 = 一张空心软环贴图叠 3 次（1 次普通 + 2 次加法），加法只往上加光、不会挡住后面的东西；手机版 EX673 为了不让加法把 alpha 叠满，给整组乘了一个"组透明度"（0.35–0.63），结果：①加法层自己的 alpha 也叠成了半透明罩（尤其小内环）→ 看起来像"中心环背景层不透明"；②四散环/星也被再乘一次 → 只剩一半亮度 → 像被盖住；③中心环颜色被乘两次 → 发灰白。
2) ② PC 中心环的白核会亮到纯白、青蓝光晕的 G/B 会顶到 255；手机版之前 G/B 只到 230/248 → 偏浅发灰；暗底更明显（PC 是亮青蓝，手机版几乎灰掉）。改：中心环颜色不再乘组透明度（加法颜色按实际亮度叠），只让最底那层普通环决定"透出多少背景"；四散环/星按自己的亮度画；四散环的白色提亮层恢复 PC 的 2 倍增亮。
3) ③ PC 长按拖出人物后，光圈会跟着手指走；离开约 0.5 秒后才会消失（哪怕手指停着不动，0.5 秒也会消失），不会一直卡在边缘；手机版之前因为"离开计时只在手指移动时才检查"，停住就永远不消失；现在改成定时 0.5 秒 + 拖出期间继续跟手。补充：长按不动本来就不该有拖尾（要移动超过一个小阈值才出现）。

---

## 附：证据文件（work/flat_review/）
- 本文件 `R37_pc_fx_logic.md`；PC 源行号见正文。
- 模拟/取证：`pc_fx_sim.py`（核心：layer_at/ease_at/sample_icon/raster/compose_pc/compose_overlay/compose_s7b/compose_writer）、`pc_fx_sim_glow.py`（§B4 主表）、`pc_fx_sim_table.py`（band 均值+对比图 pc_sim2_*）、`pc_fx_sim_writer.py`（WIP/EXACT vs PC 图 pc_sim3_*）、`pc_fx_sim_alpha.py`（衰减）、`pc_fx_sim_ring.py` / `pc_fx_sim_ring2.py`（ring_2 2×/1×）、`pc_fx_icon_stats.py`、`pc_fx_icons.py` + `pc_fx_icon_*.png`、`pc_fx_sim_view.py`、`pc_fx_sim_probe.py`。
- 对比图：`pc_sim3_touch_t2.png` / `pc_sim3_release_t2.png` 等 = 上排白底、下排深底；列依次 [背景 | PC | EX673 | WIP(clamp) | EXACT]；`pc_sim2_*` 列为 [背景 | PC | EX673 | S1 | S2 | S7 | S7b]。
- 运行：`<bundled python> work/flat_review/pc_fx_sim_glow.py`（PIL+numpy）。
- 另：`work/flat_impl/log_r86_layers.txt`、`r86_overlap_touch8_rel3.png`、`r86_drag_hold_29s.png` 为 writer 诊断包（EX673+fxlayers）证据，本文件引用其日志（fx order / fx center / release 层列表）。


---

## 追加（03:10 复核）：WIP 最新状态（getPixels/setPixels + 2× 已补）与"纯加色区"残留

writer 在 02:40–03:05 又改了（当前 git diff：FxRuntime +6、MainActivity +62、StageRenderer +231）：
- **已做 ✓**：FxRuntime.Draw 增加 `hasColor/color`（p.hasColor/p.color 透传，sprite + 粒子）；`drawFxOne` 对 `hasColor && color == -1` 用 `fxMod2xFilter`（ColorMatrix RGB×2）；GL 侧 `m2 = 2f`；→ **ring_2 L1 的 MODULATE2X 2× 已补**（§B4 rainbow 目标可按 2× 判）。
- **仍为 clamp 方案**：中心环合成改为 `getPixels/setPixels`（straight ARGB，避免 copyPixelsToBuffer 字节序）；逐像素：
  `A = if (nAl > 0) nAl else bAl`；`r = (nR*nAl + bR*bAl)/255; if (r > A) r = A`；`sr = r*255/A` → `setPixels`。等价于 `A = a0（L0 存在时）否则 a_add；premul = min(A, N+B)`（=本文件 WIP 列；setPixels 只会写 premul≤A，无法表达 premul>A 的加法溢出）。`rings[0]` 当 N、`rings[1..]` 当 B 的分类仍未按 `d.bm==17`（L0 消失后的 release t≥10 / touch t≥20 会把 L1 当 normal → A=a1；当前 release t10 后 ring 仍以 L1/L2 为 rings[0..1]，等于 A=a1、clamp）。
- **新发现（重要，纯加色区）**：L0 0060 的环带/光晕只到图标 r≈43；而 **L2 0081**（release zx 0.25→1.6、zoom1.4；touch zx 0.25→1.6）在 t≥2 起比 L0/L1 大，其外圈落在 L0 完全透明的区域（A0<0.05）。PC 那里 a0=0 → **纯加色**：over 白 = 白/亮（G/B=255），over 深 = 亮青蓝、不遮场景；WIP 因 A 回退到 bAl → 变成一个 0.2–0.5 的**蓝灰环**（白底变暗、深底发灰）。`pc_fx_sim_addonly.py` 数值（mask：A0<0.05 & addA>0.7 & r<110 舞台px 的像素均值）：

| 时刻 | 区域像素数 | 背景 | PC | EX673 | WIP（当前） | EXACT |
|---|---|---|---|---|---|---|
| release t2 | 881 | 白240 | (255,255,255) | (219,230,241) | **(204,223,242)** | (255,255,255) |
| release t2 | 881 | 深底 | (84,126,178) | (52,75,107) | (59,90,127) | (84,126,178) |
| release t3 | 1335 | 白240 | (254,255,255) | (225,233,241) | **(202,223,243)** | (254,255,255) |
| release t3 | 1335 | 深底 | (77,115,162) | (48,69,99) | (62,93,130) | (77,115,162) |
| release t4 | 1722 | 白240 | (254,255,255) | (229,235,240) | **(205,224,242)** | (254,255,255) |
| release t6 | 2512 | 白240 | (254,254,255) | (235,237,240) | **(216,229,241)** | (254,254,255) |
| release t6 | 2512 | 深底 | (62,90,128) | (42,60,86) | (53,79,111) | (62,90,128) |
| touch t0 | 59 | 白240 | (255,255,255) | (223,235,243) | (214,232,245) | (255,255,255) |
| touch t4 | 204 | 白240 | (255,255,255) | (234,239,242) | **(228,236,242)** | (255,255,255) |
| touch t6 | 518 | 白240 | (255,255,255) | (232,237,241) | **(225,234,241)** | (255,255,255) |
| touch t6 | 518 | 深底 | (111,138,173) | (62,80,105) | (78,98,124) | (111,138,173) |

→ 结论：WIP 在白底"中心环带"已接近 PC（band (242,245,246) vs PC (250,253,254)），但 **①纯加色区（0081/0082 外圈）仍是蓝灰环**（白底 (202–228,223–237,241–245) vs PC 白；深底亮青蓝掉成 (53–78,79–98,111–124)）；**②暗底整体仍偏灰**（t2 glow WIP (75,90,112) vs PC (140,197,227)）；**③白底 G/B 仍差 ~6–8**（245/246 vs 253/254）。这三条只有 EXACT（或 GL）能消。

**如何做到 EXACT（在 WIP 框架内，最小改动；替代 getPixels/setPixels 的那 15 行）**：
1. 分类：`add = d.bm == 17`；N = 非 add 的 rings（normal，SRC_OVER 合成出 nAl/nRGB 预乘）；B = add 的 rings（ADD 累加 bRGB/alpha）。
2. 逐像素（预乘）：`A = nAl`（**不加 bAl 回退**；L0 缺失 → A=0）；`pR = min(255, nR + bR)`（G/B 同）；**不要把 p 钳到 A**。
3. 写回要保留 premul>A：`ByteBuffer.allocateDirect(bw*bh*4).order(LITTLE_ENDIAN)` 的 IntBuffer 写 `(A shl 24) or (pR shl 16) or (pG shl 8) or pB` → `bn.copyPixelsFromBuffer(buf)` → `bn.notifyPixelsChanged()`（ARGB_8888 小端内存序 = B,G,R,A，与 int 写入一致；不要用 Float/大端）。然后照旧 `drawBitmap(bn, ..., SRC_OVER)`（blend ONE/ONE_MINUS_SRC_ALPHA → out = premul + S(1−A) = Σ + S(1−a0)）。
4. 风险与验证：HWUI 若不保留 premul>A（把位图重新预乘/钳到 alpha），则 A=0 的纯加色区会**消失**、A>0 区退化成 WIP 的 clamp 效果 → 必须先做暗底 + 白底两种 t2/t3 截图验证（对照 §B4 的 PC 值：纯加色区白底应≈(254,255,255)、深底≈(77,115,162)）。若被截断：退回 WIP（clamp+回退）并把"暗底/纯加色区偏灰"写入 notes/用户说明，或转 GL（方案 2；注意 fuki/close 顺序）。
5. 若坚持 setPixels（无法 premul>A）：A 回退建议改为 **A = max(nAl, maxChannel(B))/255**（straight C=B/A）——深底接近 PC、白底偏暗但不再是"暗蓝环"；比当前回退略好；仍是近似，记录。或者直接接受当前 WIP 并明确"暗底/纯加色区"差异。
