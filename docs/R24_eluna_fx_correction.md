# R24 备忘：eluna 源码更正 R21 粒子口径（FX 实现/复核清单）—— 2026-12-29

- 来源：Lead/writer2 指认官方参照实现 transplant/Android/third_party/eluna/crates/eluna/src/emote.rs:6126-6767（particle_rng 6126-6151、particle_motion_timing/finished 6174-6200、remap 6220-6264、**spawn_particle_instance 6266-6433**、**particle_spawn_count 6445-6487**、particle_child_context 6508-6555、**apply_particle_specialized_pass 6582-6767**）；我独立逐行核过，以下为可直接实现的最终口径（覆盖 R21 §1/§3/§9.2/§9.3 相应句；R21 §9.4/§9.5 口型结论不变，见 §7）。
- 证据：eluna 行号（下文）；数据表 R21 §1 / _fx_dump.txt；PC 侧脚本 override（motSwEff zoom1.4、坐标/时机）仍以 R21 §3.2/§5 为准。
- 标记：与 R21 原文冲突的写“更正”；eluna 未覆盖/待对拍的写“待核”。

## 1. 出生偏移（更正 R21 §9.2“偏移 0”）
- spawn_particle_instance 6274-6322：
  - motion：random_index(motion_list)（6274）→ **每次 spawn 在 particleMotionList 均匀随机选一个子 motion**（六色 ring_2..2k 随机、非轮转）。
  - particle=1：azimuth=rand(0,2π)；tri_volume=false：radius=rand^0.5 × **16** → local=(cos·r, sin·r)；tri_volume=true：radius=rand^(1/3)×16 球面（6284-6298）。
  - particle=2：local.x/y=rand(−16,16)（tri_volume 时 z 同）（6300-6306）。本数据全部 particle=1（swipe L1 flash particle=0，偏移 0）。
  - transformed = emitter.transform 线性 × local（6310）→ **偏移随发射器 transform 缩放/旋转**：motSwEff zoom=1.4 → **swipe_effect（L0）与 swipe_release_effect（L3/L4/L5）圆盘半径 16×1.4 = 22.4 舞台 px**；touch_effect（zoom 1.0）→ **16 舞台 px**；L1 flash particle=0 → 0。
  - position = emitter.raw_position（层世界坐标：setCoord 触点/手指/发射器位置）+ transformed（coordinate 0 → x,y；coordinate 1 → x,z）。
- 建议：flat 统一用“发射器点 + 圆盘 sqrt(rand)·R”生成出生点（touch R=16；swipe/release R=22.4）；保留 --ei fxspread 0 做“点出生”A/B（默认 1=官方圆盘）。旧 16px 盘用在 swipe/release 偏小 1.4；page spread=0 仅当 A/B。
## 2. 速度方向 / prt.range（更正 R21“range=半径”“L4/L5/swipe L0 全向靠 a”）
- 6324-6332：speed=rand(vmin,vmax)；direction_deg：
  - fly_direction==1 → atan2(transformed.y, transformed.x) = **沿出生偏移方向径向向外**（touch L3、swipe L0、release L3/L4/L5 都是 1 → 全向靠圆盘偏移方向，不需要 a）；
  - ==2 → 上述 +180°（反向）；且 **flyDir=2 时 speed 被覆盖**：按 child lastTime 反解“走完出生偏移距离”（6354-6370：accel==1 → speed=distance/(last/60)/60；accel>0 → ln(accel)·distance/(accel^T−1)/60），并跳过 ApplyZoomToVelocity（6397）；**本数据无 flyDir=2**；
  - 其他（0）→ emitter 角度（emitter.transform atan2）→ **swipe L1 flash=0：方向=发射器角度、v=0 → 原地不动**（每 1.5f 在手指处生成一颗静态闪光）。
  - spread=rand(−range, range) 加到 direction_deg（6330-6331）→ **prt.range=方向角抖动（±度）**，不是半径；本数据 mask31/22/23 无 range 位 → range=0（无抖动）。
- 速度量纲：raw px/帧（stage）；p1 叠加见 §4。
## 3. 粒子旋转（更正 R21“a 是速度方向”）
- 6384-6395：angle_random=rand(amin,amax) → **粒子精灵自身旋转**（rotation(angle) 在 child context 6513-6514/6536-6541）；inherit_angle==1 才把 direction_deg 叠进去（flip_x 时 +180；flip_x≠flip_y 时 angle_random 取负 6385-6389）；**本数据 inheritAngle=0 全不叠加** → angle=rand(amin,amax)：
  - touch L3 / release L3：a 0..360 → **随机旋转**（星点随机朝向）；
  - ring_2..k / ring_flash_base / L4/L5 / swipe L0：无 a → amin=amax=0 → 旋转 0。
- 注：旋转在出生时定一次，积分期不再变（6650-6663 只更新 position/velocity/age；inherit_velocity=2 才 remap/delta angle，本数据 0）。
## 4. zmin/zmax（随机缩放）、ApplyZoomToVelocity、Inherit、Accel
- zoom=rand(zmin,zmax)（6396；倒挂合法）→ 粒子缩放（child linear=rotation×scale(zoom) 6513-6541；child 的 icon/zx/zy 帧再乘）；**z 不是深度/生死插值**。
- apply_zoom_to_velocity（6397-6411；flyDir!=2 才做）：1 → velocity×zoom；2 → ÷zoom；其他不动。**在 speed 之后**：touch/release L3 flyDir=1+ApplyZoom1 → speed×s（s∈1..2）；release L4 ApplyZoom0 → v=3.0 固定；release L5 ApplyZoom2 → v=0.75/s。swipe L0 ApplyZoom0 → v=1.5；L1 v=0。
- inherit_velocity（6412-6416）：仅 ==1 时把 emitter 位移/dt 加到 velocity；**本数据全 0** → 粒子出生后不随手指移动（旧粒子留世界坐标；手指跟手只影响新粒子出生点）→ 与 R21 §3.2 一致。
- inherit_opacity（6429）：**仅 != 0 → opacity=emitter.opacity，否则 1.0**。
  - 更正 R21“200/255 继承”：**本数据只有 star 发射器实际继承**：touch L3 / release L3：inherit=1，emitter.opacity=48/255=0.188 ✓；swipe L1 inherit=1 但内容 opa 缺省 255 → 1.0；**swipe L0（opa200, inherit=0）、release L4/L5（opa200, inherit=0）→ opacity=1.0（母层 200 不乘给粒子！）**；其余 inherit=0 → 1.0。flat 现“母层 opa 200 继承/全按 1 画”要按此改：L0/L4/L5=1.0，star=0.188。
- accel：velocity *= accel^(delta/60)（6654-6661；accel=1 不变 → 本数据全 1 可忽略）；position += velocity·delta（6652）；age += delta（6662）。
## 5. 发射节拍 / trigger / maxNum / deleteOutside（更正/补充 R21 §9.3）
- particle_spawn_count 6445-6487：
  - emitter 不可见 → initialized=false、count=0（6470-6453）。
  - trigger==1：**边沿**（emitter.particle_triggered，新内容帧装上那帧）→ N=floor(rand(fmin,fmax))（touch/release L3/L4/L5：20）；否则 0。
  - trigger==0（swipe_effect L0/L1）：首次 initialized 时 countdown += rand(60/fmax, 60/fmin)；每帧 countdown−=delta；while ≤0 发 1 颗并 countdown += rand(60/fmax, 60/fmin)（**每颗间隔独立随机**）；fmin=fmax=40 → 首颗 1.5f、间隔 1.5f ✓。
  - fmin/fmax≤0 → 0。
- maxNum（6682-6687）：0 → 清空；len>max → drain 最老（本数据 60/50/20）。
- **deleteOutside（6733-6764）**：需 screen_rect（particle_screen_rect 6489-6496 = type-10 Feedback::screenBounds / 宿主屏幕矩形）与 child 实际包围盒；**has_entered_screen 闩锁**：inside（严格矩形相交）→ latch=true；已 latch 且 outside → 删除并回滚该帧绘制；出生就在屏外 → 保留。**Lead/writer2 的“离开屏 5% 扩边”在 eluna 本函数未体现（严格 rect）；屏矩形/扩边由宿主或 writer2 口径定，实现保留可配并记录**。touch L3 delete=0 → 不删（飞满 21f）；swipe L0/L1、release L4/L5 delete=1。
- **“content 空 → 粒子不推进/不绘制”**（6582-6616）：每帧只处理 specialized_frame.particle 存在的发射器；type0/内容空（或发射器不可见）时 **continue：该 emitter 的粒子既不积分也不进绘制**（runtime 保留，若内容再出现如 loop 可继续）。
  - **据此答复 R21 §9.3“PC release 31f 后粒子清/留”**：不是“按寿命跑完”——按 eluna：release L3 内容止于 t=30（f1 time=30 type0）→ 粒子自 30f 起不画；L4 止于 t=31；L5 止于 **t=21**（f1 time=21 type0；其环寿命 23 → 实际提前 2f 被隐藏）；对象 31f 后静默。touch L3 内容止于 t=40（星 21f 早已结束，无感）。swipe_effect loop（loopTime=0, lastTime=60）：内容连续 → 连续发射/正常回收。
  - 建议 flat：emitter 内容为空/类型 0 的帧 → 跳过该 emitter 的粒子更新与绘制（粒子保留）；不要无条件按寿命跑完；保留 --ei fxlife 1 做“按寿命”A/B（默认 eluna 语义）。
## 6. 子 motion 播放/绘制（补充 R21 §3.1）
- child context（6508-6555）：base_location=particle.position；opacity_multiplier=particle.opacity；linear=rotation(angle)·scale(zoom)；**child 在 particle 坐标系内跑自己的帧**（age_ticks 作为 child 时间；child 帧的 icon/zx/zy/opa/bm/color/occ/zcc 全部照常）；坐标=emitter.coordinate（本数据 0）。
- child 结束（6188-6200）：child lastTime 且非 loop（loopTime≥0 且 <last 才算 loop；star 21 / ring_2 23 / ring_flash_base 26 均 loopTime=-1）→ age≥last 回收；child 缺 timing → 立即结束。
- 绘制顺序（6518-6525）：**同一 emitter 内按 serial（创建顺序）追加在 emitter 的 draw_index/native_draw_key 槽**；emitter 之间按层序（touch L3；swipe L0/L1；release L3/L4/L5）。flat：每 emitter 按出生顺序画（老的先），emitter 层序与数据 layer 序一致（priority [5,4,3,2,1,0] → L5..L0 反序？release priority [5,4,3,2,1,0]：L5 最先? 注意 priority content [5,4,3,2,1,0] 表示层序 5→0? 数据 priority 数组是绘制顺序；eluna 用 native_draw_key/layer 顺序；flat 按数据 priority 即可）。
- **1.4 对 child 尺寸/速度的作用（待核）**：eluna spawn 的 speed 用 raw v（不乘 emitter zoom）；child context 也只乘 particle zoom（不乘 emitter transform）→ eluna 里 motSwEff zoom1.4 只影响出生偏移半径（16→22.4，及 z 偏移）；但 PC MotionPicture.setZoom(1.4) 通常缩放整个对象（含粒子子层/速度？）。**R21 §3.1 原“速度与 child 绘制统一 ×1.4”应降级为待核**：writer2/录屏对拍（swipe 环是否比 touch 环大 1.4/更快）；实现保留 zoom 因子可调（默认按 eluna：offset×1.4、speed/child 不乘；若录屏证伪再开）。
## 7. 口型结论复核（不受影响）
- eluna emote.rs 全文无 talkLabel/face_talk/mouthControl/mouth 口型实现（grep 仅 type3/注释/测试无关命中）→ **R21 §9.4/§9.5 口型结论仍按模型数据 + PC 源**，不因 eluna 更正改变：
  - face_mouth：126 表情_* timeline 设值（笑顔/微笑み→30、真剣→10、通常/悲しみ→0、興奮→42、照れ/困惑→44、ショック→40…）；flat ctrlMouths begin_frame 立即整数已接（FlatEval 1442-1446）；口型层选择= face_parts 8 口型 state + 口パク(layers: 1 / face_mouth(label=变量) / 口_種類(type 3 子层引用))；selector=arm_type、parts=物理 → 不控口型；需核 flat 是否实现变量绑定层 + type3 子层引用；验收按 §9.4。
  - 静态门禁：flatroom 默认 live=1；FER.setTalk ev==null 丢 talk；建议 ev==null 也写 FlatEval.talkVal/pending；flatlive=0 要口型需 refreshEv+evaluateScene/rebuild 或文档写“仅 live”；采样/0 必发按 §9.5。
  - （若后续 writer2 在 eluna 其它文件找到 talk/mouth 实现，再补；目前无。）
## 8. 复核 writer2 Fx 提交时的检查清单（对照 eluna）
1) 出生圆盘：touch 半径 16、swipe/release 22.4（emit transform×1.4；或 offset×zoom 参数化）；粒子点=发射器位置（触点/手指）；--ei fxspread 0 可回点出生。
2) 方向：flyDir1 径向向外（L0/L3/L4/L5）；L1 flash flyDir0+speed0 原地；无 flyDir2（若实现保留公式）；range 抖动=0。
3) 旋转：star a0..360 随机旋转；环/闪 0；不随速度方向。
4) 速度：vmin..vmax（px/帧）；ApplyZoom：L3 ×s、L4 不乘、L5 ÷s；accel=1 忽略；无 inheritVelocity。
5) 缩放：zmin..zmax 随机（倒挂）；child 绘制=rotation(angle)×scale(zoom)×child 自身帧；1.4 仅偏移（speed/child 是否 1.4 按待核结果）。
6) 节拍：trigger1 边沿 N=20（L4 t=10、L3/L5 t=0、touch t=0）；L0/L1 间隔 1.5f 首颗 1.5f；maxNum 淘汰最老；child 寿命 star21/ring23/flash26。
7) opacity：star 0.188（48/255）；L0/L1/L4/L5=1.0（母层 200 不继承；L1 inherit=1 但 opa=255）；L1 flash 1.0。
8) deleteOutside：L0/L1/L4/L5=1（进入后离开屏删除；屏矩形+5%/strict 按实现口径记录）；L3=0。
9) content 空/type0：该 emitter 粒子停止更新+不绘制（release L3 t=30/L4 t=31/L5 t=21；对象 31f 后静默）；保留 fxlife A/B。
10) child 随机选 motion_list（六色随机）；同 emitter 内按创建序绘制、emitter 按数据 priority/layer 序。
11) 事件/zoom：touch_effect zoom1.0；swipe_effect/swipe_release zoom1.4 仅偏移；坐标 960×544 中心→stage；bm 仍按 R21 §9.1（16/17/19/20/18-21）+ color 待核；日志/截图验收（release t0/10/15/20/30；drag 连续；touch 三环+星；口型按 §9.4/§9.5）。
