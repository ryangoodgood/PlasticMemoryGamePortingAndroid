# eluna 未用公开 API 审计（Plastic Memories 安卓移植）

> 2026-10-30。只读审计，未改动任何源码。
> eluna 源码：`Android/third_party/eluna/crates/eluna/src/{sdk,api,emote,runtime}.rs`
> 我们的调用面：`Android/eluna-jni/src/{render,lib,model}.rs`、`Android/eluna-jni/src/bin/e0probe.rs`、`Android/src/app/src/main/java/com/plamemo/player/*.kt`

---

## 〇、一句话结论

**eluna 在我们项目里只当「离线抽帧器」用**（skinship 两组预渲染 PNG + 命令行探针），
**没有一处活舞台走 eluna 的实时链路**；因此它的 pass / 网格 domain / 遮罩模板 / 物理 / 眼控 / 过渡
这一整层（约 60 个公开方法）等于没接。已接入的只有「读 scene → 软件光栅画四边形」。

证据（全仓库仅 3 个调用点）：

| 调用点 | 内容 | 性质 |
|---|---|---|
| `MainActivity.kt:508` | `EmoteNative.parseModel(p)` | 调试摘要 |
| `MainActivity.kt:3093` | `EmoteNative.renderCharacter(...)` | skinship 抽帧（body+head+diff+driver） |
| `StageRenderer.kt`（全文件） | **无任何 eluna 调用**；舞台面板走自写 `MotionDoc.kt` 解析 `pm_*.psb.m.json` | Kotlin 平行实现 |

再加 `e0probe.rs`（命令行探针：`sprites` / `icons` / 摘要）与 `model.rs` 的 `summarize_here`。

---

## 一、我们实际用到的（对照基准，共 14 项）

| API | 位置 | 用在哪 |
|---|---|---|
| `EmoteRuntime::from_path` / `EmoteLoadOptions::default` | sdk.rs:295 / sdk.rs:24 | render.rs:470、600、946 |
| `play_timeline`（只 LOOP） | sdk.rs:678 | render.rs:478、603 |
| `set_motion` | sdk.rs:897 | render.rs:473 |
| `set_variable_immediate` | sdk.rs:651 | render.rs:485 |
| `variable_names` / `variable_value` | sdk.rs:907 / 911 | render.rs:613-614、model.rs:163 |
| `progress_ticks` | sdk.rs:370 | render.rs:489、608 |
| `rebuild_scene` | sdk.rs:385 | render.rs:479 |
| `scene()` / `sprites()` | sdk.rs:939 / 943 | render.rs:491、871 |
| `EmoteModelSchema::from_psb` / `build_motion_scene_at_with_resources_and_variables` | emote.rs:846 / 930 | render.rs:496、520 |
| `motion_infos` / `motion_names` | sdk.rs:889 / 880 | render.rs:498、model.rs:160 |
| `texture_sources().icons` | sdk.rs:955 | render.rs:950（仅 E0_ICON 调试）、e0probe.rs:193 |
| `composite_mask_owners` + `parent_mask_path` | emote.rs:253 / 430 | render.rs:813、817 |
| `clip_rect` | emote.rs:419 | render.rs:157、257-263 |
| `bounds` / `bounds_rect` / `division_x,y` / `sample` | sdk.rs:951、emote.rs:753/185/142 | render.rs:336、344、185-195 |
| `collect_emote_runtime_pipeline/timelines/variables` | runtime.rs:3277 / 5379 / 5492 | model.rs:6、134-137（只 print 计数） |

---

## 二、未用 API（按「不用的后果」严重程度降序）

| # | API | 位置(文件:行) | 作用 | 我们是否调用 | 不用的后果 | 接入难度 |
|---|---|---|---|---|---|---|
| 1 | `EmoteDrawPass` + `draw_frame_info.pass` | emote.rs:445、449 | 原生 StepFrame 的绘制分段（Normal / Filtered / …），决定同一层进哪个合成缓冲 | **否**（只拿去打日志，render.rs:926） | 只能硬编码 `skip = vec!["■追加パーツ"]`（render.rs:789）绕开 Filtered pass：额头的渐变/影层被整块丢弃，**脸上硬边、补光缺失**；换个模型这行常量立即失效 | 中 |
| 2 | `EmoteMeshPatch.domain`（及 `control_points` 的归一化基准） | emote.rs:98；结构 95-102 | 网格控制点相对**整张画布**归一化（body 的 domain = [-344,-456,688,912]） | **否**（render.rs:189-191 注释明说未实现，按 sprite 自身四边形采样） | 网格一律按 identity 解释，**身体/衣服一旦走 mesh 就整体放大走形**，所以现在只能不细分；domain 不解决，全身 mesh 化永远做不了 | 中 |
| 3 | stencil 全组：`stencil_type` / `phase` / `composite_item` / `wipe_enabled` / `wipe_reverse` / `wipe_scale` / `wipe_bias` / `stencil_composite_mask_layer_list` / `stencil_composite_target_paths` / `stencil_parent_path` / `inherit_mask` | emote.rs:420-438、406 | 模板缓冲语义：遮罩阶段（写/测/合成）、擦除动画、父子遮罩链、复合遮罩图层表 | **否**（只用 `parent_mask_path` + `composite_mask_owners` 一层） | 遮罩被近似成**二值裁剪**（render.rs:284-297）：半透明边缘锯齿；眼白外溢/眼珠被裁只能靠膨胀挽救（render.rs:967-1009，还要环境变量才开）；多层遮罩链与 wipe 转场全无 | 高 |
| 4 | 物理组：`set_physics_enabled` / `reset_physics` / `evaluate_physics_for_current_scene` | sdk.rs:809 / 813、runtime.rs:1227 | 胸(bust)/发(hair)/风的弹簧-阻尼求解，写回变量后重建场景 | **部分**：runtime 默认开（runtime.rs:1162）且 `progress_ticks` 会跑（sdk.rs:415-417），但 ①t=0 静态路径完全绕过（render.rs:519）②从不给外力、从不 reset | 待機 只有时间线位移、没有惯性跟随；skinship 抽帧循环显得「僵」。每帧白算物理又不清零，**帧间相位不连续** | 中低 |
| 5 | 眼控：`EyeControl`（`blink_interval_min/max`、`blink_frame_count`、`blink_enabled`、`edge`、`node`）+ `emote_variable("face_eye_open")` | runtime.rs:428-436、3498；sdk.rs:556 | 眼皮图路由 + 眨眼定时 + 视线参数（graph 控制，runtime.rs:1483-1498） | **否**：不传任何眼参数，静态建场景也不经 eye graph | 眼睛**不眨、不看人**；`face_eye_open` 这类表情参数没有入口，表情差分只能换整张 PSB | 中 |
| 6 | `set_selector_option` + `SelectorControl` / `SelectorOption` | sdk.rs:793、runtime.rs:368-380、1331 | 参数型枚举切换（开关/差分/服装），off_value↔on_value 带过渡 | **否** | 任何「参数级」变化只能重建 runtime + 重传纹理，**切换闪一帧且多几十毫秒**；表情/饰件组合被压成「预渲染 N 张图」 | 低 |
| 7 | 过渡组：`fade_in_timeline` / `fade_out_timeline` / `set_timeline_blend_ratio` / `stop_timeline` / `set_timeline_time` / `playing_timeline_info` | sdk.rs:700 / 690 / 710 / 730 / 723 / 743 | 时间线交叉淡入淡出、任意时刻定位、查询混合比 | **否**（只用 `play_timeline(LOOP)` 硬切） | 表情/动作切换是**硬切**，没有 E-mote 的 blend 观感；也不能把新表情叠在待機上混合 | 低 |
| 8 | 网格合并：`EmoteMeshPatch::combined_with` / `interpolate` / `control_bounds` + `mesh_combine` / `mesh_sync_child_mask,coord,angle,zoom,shape` | emote.rs:160 / 185 / 210；字段 399-404 | 父网格合并子层、子层按 mask/coord/angle/zoom/shape 同步父变形 | **否**（`combined_with` 在我们的代码里一次都没出现） | 父子网格不合并：头发/饰件/文字不跟父层弯，**接缝裂开**；这也是 diary 翻页只能整层四边形的原因 | 高 |
| 9 | 差分：`diff_timeline_labels` / `set_variable_diff` / `get_variable_diff` / `variable_diff_value` | sdk.rs:739 / 665 / 927、runtime.rs:1503 | E-mote diff 时间线（叠加层，带 module/name 命名空间） | **否** | 差分只能靠外部 `diff.psb` + `diff_tex.png` 硬挂（lib.rs:124-135），挂点写成常数 (0,348)（lib.rs:131-132）；头一动就整块错位 | 高 |
| 10 | `chara_profile_labels/value` / `chara_height` / `is_chara_profile_available` | sdk.rs:1120-1141、1176-1215 | 从 PSB 的 `charaProfile` 读身高与角色元数据 | **否** | 缩放/挂点全靠反向拟合的魔数：`StageRenderer.kt:5538-5582`（0.70 / 224）、`lib.rs:132`（348）。换角色就漂 | 低 |
| 11 | 纹理/图集：`texture_sources()`（width/height/format/compress/bit_count）、`EmoteTextureIcon`（left/top/origin_x/origin_y/resolution/attr）、`texture_bytes(resource_index)` | sdk.rs:955、emote.rs:59-81、sdk.rs:1070 | 图集页元数据与按资源号取原始纹理字节 | **部分**：`icons` 只用于 E0_ICON 调试（render.rs:946-963）与 e0probe.rs:193；`texture_bytes` 完全未用 | ①生产路径不按 icon 取 UV，靠 sprite 自带 uv → 换页/合图就错位；②`origin/resolution` 未用，非 1:1 图集缩放算不对；③纹理必须离线导出成 `*_tex.png` 再读盘（`MainActivity.kt:3062-3063` 就是在拷 `diff.psb`/`diff_tex.png`） | 低 |
| 12 | `camera_runtime` / `camera_runtimes` / `camera_runtime_for_scope` / `EmoteCameraRuntimeState`（fov/eye/target/screen_offset） | sdk.rs:1051-1063、emote.rs:270-275、527-535 | 场景内相机与视差（头/身 3D 微动） | **否** | 没有透视与视差：skinship 的呼吸感/前瞻缺失；`StageRenderer` 只能手写 `zoom=0.70` 近似 | 高 |
| 13 | 变换组：`set_coord` / `set_scale` / `set_rot` / `set_transform_order_mask` / `EmoteTransformMode`（POSITION/PHYSICS ↔ TRANSLATE/SCALE 位） | sdk.rs:818 / 822 / 826 / 860；api.rs:56-68、sdk.rs:32-46 | 整体位移/缩放/旋转，以及「位置或物理量与缩放量」的换算顺序 | **否**（`transform_order` 字段读了不解释，emote.rs:411） | 缩放时位置漂移（translate↔scale 顺序错），只能对每个 sprite 手乘偏移 | 低 |
| 14 | 显隐/过渡：`emote_show` / `emote_hide` / `emote_trans` / `apply_new_options` / `EmoteShowOptions` 等 | sdk.rs:471 / 498 / 567 / 453（选项 86-136） | 带时间、等待、灰度、颜色、zindex 的整模型过渡 | **否** | 淡入淡出/整体位移/灰度全手写；多角色（layer/page/zindex）管理没有，一个 runtime 只能挂一个模型 | 中 |
| 15 | 外力/风/尺度：`start_wind` / `stop_wind` / `set_outer_force` / `set_outer_rot` / `set_bust_scale` / `set_hair_scale` / `set_parts_scale` | sdk.rs:852 / 856 / 830 / 842 / 875 / 865 / 870 | 风场（speed/pow_min/pow_max）、外力脉冲、胸/发/部件整体尺度 | **否** | 剧情「风吹」演出做不了；头发只在时间线里动；换装/成长需要改尺度时无接口 | 中 |
| 16 | `instant_variables` | runtime.rs:347 | 标记「瞬时变量」（不插值、当帧直写） | **否** | 只能对所有变量统一 `set_variable_immediate`（render.rs:485），真实瞬时语义（当帧生效、不进队列）拿不到，瞳孔/口型有 1 帧滞后 | 中 |
| 17 | `composite_mask_sources_by_key` | emote.rs:258 | 同一 owner 的多组 native key → 多组遮罩来源 | **否**（只按 owner 字符串匹配，render.rs:817） | 复合遮罩（眼白+轮廓+耳）只能取第一组；同 owner 不同帧不同来源时对不上 —— 正是「左眼消失」一类 bug 的温床（render.rs:842-843 有兜底注释） | 高 |
| 18 | `feedback_history` / `EmoteFeedbackRuntimeState`（timespan/decay_factor/screen_bounds/active） | emote.rs:354 / 539-546 | 反馈残影（表情切换的拖尾/残像） | **否**（只在 render.rs:368、875 参与过滤） | 没有残像过渡，表情变化是「啪」一下；这也是为什么我们只能靠多抽帧来补观感 | 中 |
| 19 | `is_animating` / `is_modified` / `clear_modified` | sdk.rs:781 / 785 / 789、runtime.rs:1507-1530 | 脏标记：这一帧是否还需重算/重绘 | **否** | 实时化后每帧全量重建（`progress_ticks` 无条件 rebuild，sdk.rs:370-372），做不了「静止就省电」 | 低 |
| 20 | API 日志：`start_record_api_log` / `stop_record_api_log` / `start_replay_api_log` / `replay_api_log_once` / `api_log` / `set_api_log` | sdk.rs:1079-1120、runtime.rs:1544-1585 | 把 SDK 调用序列录成文本，之后原样回放 | **否** | 回归只能比像素，没有可回放的 golden trace；排查「某帧为什么变」时无法复现调用序列 | 低 |
| 21 | `emote_runtime_parity_report` | sdk.rs:238-276 | 引擎自报「已确认/部分/缺失」能力矩阵 | **否** | 能力边界靠人记；接新特性前无法先看引擎实现了哪一段（本次审计就是人肉读了 2800 行） | 低 |
| 22 | `from_bytes` | sdk.rs:303 | 直接从内存字节加载（不落盘） | **否** | 必须先解包到磁盘：`MainActivity.kt:3062-3106` 把 `body.psb`/`head.psb`/`diff.psb`/`*_tex.png` 全拷到 filesDir，首启多一次 IO 与数十 MB 占用 | 低 |
| 23 | `EmoteLoadOptions{motion,timeline,autoplay_timeline}` | sdk.rs:24-28 | 加载即指定动作/时间线/自动播放 | **否**（全用 `default()`） | 每次都要 load→set_motion→play→progress 四步；autoplay 语义（原生「加载即播首条」）从未验证 | 低 |
| 24 | `set_mesh_division_ratio` / `set_smoothing` / `set_queuing` / `set_color_rgba` / `set_grayscale` / `set_as_original_scale` / `state_value` | sdk.rs:608 / 601 / 615 / 622 / 629 / 636 / 643 | 细分度、平滑、命令排队、整体颜色/灰度、原始尺度、状态量查询 | **否** | mesh 细分度写死（直接用 `division_x/y`，render.rs:185-186），粗糙度不可调；整体调色/灰度只能靠 GPU 后处理 | 低 |
| 25 | 变量自省：`variable_frame_count` / `variable_frame_label_at/value_at` / `variable_values` / `timeline_total_frame_count` / `is_loop_timeline` / `main_timeline_labels` / `active_motion` | sdk.rs:915-935、751-755、735、893 | 查帧标签/帧值/循环长度/主时间线名单 | **否** | UI 与调试拿不到「这段几帧、循环点在哪」，`StageRenderer.kt` 里大量常数（`PRESS_FLASH_FRAMES`、0.70/224）就是这样长出来的 | 低 |
| 26 | `set_ground_correction_hook` + `EmoteGroundCorrectionRequest` | sdk.rs:438、emote.rs:553 | 脚底/接地纠正的宿主回调 | **否**（sdk 内部传 `self.ground_correction_hook`，默认值我们未确认） | 放弃该扩展点：贴地/多层骨架纠正完全依赖默认实现，「脚陷进地板」类问题没有接管处 | 中 |
| 27 | `reset_all_variables` / `reset_variable_to_default` / `set_variable_timed` | sdk.rs:804、runtime.rs:1264 / 660 | 变量复位与带时长的插值写 | **部分**（只用 immediate） | 动作切换后上一段表情变量残留，我们靠 driver 变量覆盖，等于手搓复位 | 低 |

### 反向一条：用了且用对了

| API | 位置 | 说明 |
|---|---|---|
| `clip_rect` | emote.rs:419 → render.rs:157、257-263 | 矩形裁剪按模型坐标判定，语义正确，不必再动 |

---

## 三、结构性结论（比单条 API 更重要）

1. **实时链路整体缺席。** `StageRenderer.kt` 一次 eluna 都没调，`MotionDoc.kt` 用 Kotlin 重写了一遍「层树 + 帧 + icon + mesh」。所以上表 1/3/4/5/6/7/8 在**活舞台**上的后果是 100%，而不是「抽帧差一点」。
2. **抽帧链路也只用了「建场景 + 画四边形」。** `render.rs:519-521` 直接 `schema.build_motion_scene_at_with_resources_and_variables`，绕开 `ElunaPlayer::step` —— 那才是 eye/transition/loop 控制器的执行处（runtime.rs:2071、2098、2103）。这解释了「控制器都解析出来了（model.rs:143-152 能 print 计数）却一个都不生效」。
3. **有替代品的地方，替代品都是常数拟合。** 身高→`0.70/224`（StageRenderer.kt:5538-5582）；diff 挂点→`(0,348)`（lib.rs:131-132）；Filtered pass→`skip "■追加パーツ"`（render.rs:789）。这三处都能被 #1/#9/#10 换成数据驱动。

## 四、建议接入顺序（按投入/收益）

| 序 | 做什么 | 用到的 API | 预期收益 | 难度 |
|---|---|---|---|---|
| 1 | 抽帧改走 `EmoteRuntime + progress_ticks`，每组抽帧前 `reset_physics` | #4 | skinship 抽帧立刻有惯性、帧间连续 | 中低 |
| 2 | 补 `domain` 映射 + `pass` 分段（干掉硬编码 skip） | #1 #2 | 脸部硬边消失，全身 mesh 化解锁 | 中 |
| 3 | 用 `chara_height` / `chara_profile` 替掉 0.70/224 与 348 | #10 | 换角色不漂 | 低 |
| 4 | `fade_in_timeline` / `fade_out_timeline` / `set_timeline_blend_ratio` | #7 | 表情硬切变交叉淡入 | 低 |
| 5 | `set_selector_option` 接参数型差分 | #6 | 少抽一半帧 | 低 |
| 6 | `emote_variable("face_eye_open")` + blink 定时 | #5 | 会眨眼 | 中 |
| 7 | API log 录制 + parity report 进 CI | #20 #21 | 回归有 trace、能力边界可见 | 低 |

---

## 五、核查方法与边界

- 方法：`grep "pub (fn|struct|enum|const)"` 取 eluna 四个文件的全部公开面（sdk 175 / api 41 / emote 216 / runtime 251 处），再对我们的 3 个 Rust 调用文件 + 10 个 .kt 逐名匹配（含子串去噪：`collect_emote_variables` 不算 `emote_variable`）。
- 「我们是否调用」的判据是**源码里出现的方法名**，不含间接调用；只在 `docs/` 里被讨论的按「否」记。
- 未覆盖：`psb/*`、`shader.rs`、`vertex.rs`、`reverse.rs`、`schema.rs`（非本次四个重点文件）；`inner_player` / `inner_player_mut`（逃生舱，用不到属正常）。
- 本次只读：除本文件外未创建/修改任何文件，未运行构建。
