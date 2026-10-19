# 可塑性记忆 · 移植施工书（渲染 / 执行内核 + 引擎层）

> **这份文档给实现者看，不是给策划看**。两部分：
> **第一部分（§0–§8）= 原生渲染器与执行内核的施工规格** —— 编辑器已经跑通的逻辑，抽成可照抄的公式与顺序；
> **第二部分（§9–§12）= 引擎层** —— 哪些引擎文件解包/反编译到了什么程度、格式怎么解、引擎怎么跑、每个脚本负责什么、哪些还没解。

> 面向 `Android移植计划.md` 的**方案 2（JS 逻辑 + 原生 GLES 渲染）**。本文把**编辑器里已经跑通**的渲染与执行逻辑抽成规格：
> 原生渲染器照**第 0–4 章**实现就能和 PC 端逐帧对齐；**第 5 章**是两边共用的执行内核（可与渲染完全解耦）；
> **第 6 章**是当前卡点清单（**渲染还没搞好**）与验收方法；**第 7 章**给出 M2/M3 的对应关系。
>
> 所有「编辑器实现」指向 `GUI/剧本编辑器.html` 里的函数，可直接对照抄；行号会随改动漂，**函数名稳定**。
> 相关文档：`Android流程清单.md`（场景/选项/路线）、`Android宿主接口清单.md`（249 个原生 API）、`Android资产清单.md`（转码预算）、
> `docs/游戏剧本运行逻辑.md`（给外部人看的无标识符版逻辑）、`docs/引擎原生层反汇编笔记.md`（原生公式出处）。

## 目录

| 部分 | 章 | 内容 |
|---|---|---|
| **一·规格** | §0–§2 | 坐标 / 绘制顺序 / **立绘缩放与锚点公式** |
| | §3–§4 | 背景与 CG / **差分合成（三种模式）** |
| | §5 | 消息窗位图排版 |
| | §6 | 执行内核（状态机 / 指令 / 动画 / 播放头 / 推进 / 存档） |
| | §7 | **渲染卡点清单（8 条）+ 逐帧对齐方法** |
| | §8 | 里程碑映射（M2 / M3） |
| **二·引擎** | §9 | **引擎文件解包状态与格式**（8 包 + exe + 未解项） |
| | §10 | **实现原理**（三层 / 启动链 / 主循环 / 对象 / 动作 / 渲染 / 消息窗 / 存档 / 解锁 / 音频口型） |
| | §11 | **41 个脚本逐个职责** |
| | §12 | 未解与风险（`$lip` / `leveloffset` / F3·F5 / delayrun …） |
| 附 | — | 编辑器函数 → 本文小节对照 |

---

# 第一部分 · 规格（渲染与执行内核）

## 0. 坐标、画布与缩放

| 项 | 值 | 说明 |
|---|---|---|
| 逻辑分辨率 | **960 × 544** | 引擎可见区。所有公式都在这个坐标系里 |
| 画布原点 | 左上角，**y 轴向下** | 与 Canvas/SDL/GLES 一致 |
| 中心线 | x = 480，y = 272 | 立绘横向居中、锚点底边都从这里出发 |
| 到屏幕 | 只做一次等比缩放 + letterbox | 不要在 960×544 内部再乘设备像素比 |
| 抗锯齿 | 纹理线性采样 + 位置取整 | 框体图元必须 round（编辑器 `drawMsgWin` 里就是 Math.round） |

> ⚠ 常见错误：把 544 当「屏幕底」来贴底边。**引擎不是贴底**，用的是**锚点公式**（见 §2.4）。

---

## 1. 绘制顺序（固定三层 + 消息窗）

| 顺序 | 层 | 内容 | 排序键 | 备注 |
|---|---|---|---|---|
| 1 | **背景层** | `class` = stage / layer（含 bg2） | `zpos` **降序** | 全屏拉伸，吃相机平移 |
| 2 | **立绘层** | `class` = character | `order` **升序**，同 order 再按 `zpos` **升序** | 编辑器 `renderStage` 的 chars 排序 |
| 3 | **事件插图** | `class` = event（CG） | `zpos` **降序** | **画在立绘之后**：引擎里 CG 的 level 高于立绘 |
| 4 | **消息窗** | 位图字体 + 窗口图元 | 恒定最上 | 引擎 `absoluteBase = 1000` |

编辑器实现：`renderStage()` 先把 `st.objs` 按 class 分三桶、各自 sort，再依次绘制。

---

## 2. 立绘：位置 / 缩放 / 锚点（**核心公式，照抄**）

### 2.1 缩放因子链

```text
sc = SPRITE_SCALE × 预设缩放(pre.s) × 手工微调(fx.s) × camScale(zpos) × (100 / resolution) × (zoomx / 100)
```

| 因子 | 取值 | 出处 |
|---|---|---|
| SPRITE_SCALE | 1（编辑器常量；引擎整体缩放只在窗口化时用） | `var SPRITE_SCALE` |
| 预设缩放 | 立绘预设（POS_PRESET）里那个名字的 s；没有则 1 | `presetOf(posName)` |
| 手工微调 | 编辑器拖拽产生的修正，运行时要**恒等于 1 / 0**（那是编辑期的东西） | —— |
| camScale(zpos) | **100 / (100 + zpos)** | 见 §2.2 |
| resolution | 立绘 json 里 `imageFile.options.resolution`；缺省 100 ⇒ 因子 1 | `resScaleOf()` |
| zoomx | 剧本 `zoomx` 属性，**百分比**（100 = 原大） | `zoomOf()` |

### 2.2 纵深 → 缩放（引擎公式）

```text
camScale(d) = offsetz / (offsetz + cameraz - (calczpos + offsetz_obj))   × 100
其中 offsetz = -100（常量）、cameraz = 0（常量）、offsetz_obj = 0（剧本不设）
⇒ camScale(d) = 100 / (100 + d)        # d = zpos
```

- `calczpos` 是**沿 link 链累加**的纵深（反汇编 `getCalczpos` 0x421420：自身 0x130 + 父 0x218 链）。**剧本里 link 恒为 null** ⇒ `calczpos = zpos`，**直接用 zpos 即可**。
- 依据：`world.nut:209 getZorder()`；见 `引擎原生层反汇编笔记.md` §5.1。
- 反例：`zpos = 0` ⇒ 1.0；`51.5` ⇒ 0.66；`233.3` ⇒ 0.30；`-60` ⇒ 2.5。

### 2.3 尺寸

```text
cutW = crop.w  （立绘 json 的 crop.w；没有 crop 才用贴图宽）
sw = cutW × sc
sh = 贴图高 × sc
```

### 2.4 落位：**锚点底边**（不是贴屏幕底）

```text
ch        = 画布高（立绘 json 的 j.h；没有则贴图高）
afy       = imageFile.options.afy；缺省 floor(ch / 2)
bottom    = 272 + (ch - afy) × sc + (ypos + 微调dy) × sc
dx        = 480 + (xpos + 微调dx) × sc - sw / 2
dy        = bottom - sh
```

- `272 = 544/2`：**以画面中线为基准**。`afy` 是该图锚点相对画布顶的距离。
- 编辑器实现：`spriteBottomY()`（有 `ANCHOR_ON` 旧/新两套，**只用新那套**）。
- 调试技巧：编辑器舞台栏有「缩放读数」，把一帧的 sc / bottom / 横Δ 打出来，和原生对表即可定位偏差来源。

### 2.5 相机平移（吃所有场景层）

```text
PANX = -(cameraoffsetx + camerax)   # cameraoffsetx 恒 0
PANY = -(cameraoffsety + cameray)
dx += PANX ; dy += PANY             # 背景 / 立绘 / CG 都吃，消息窗不吃
```

- 依据：`world.nut:360-362`。数据里 `camerax` 118 处 / `cameray` 116 处（68 个场景），多为 `RandomAction` 抖动（±6px / 40ms / 3s）。
- **静态预览时该值为 0**（随机抖动在 t=0 返回基准），别把抖动当成画面偏移。

### 2.6 翻转 / 旋转 / 缩放的对象属性

| 属性 | 语义 | 实现 |
|---|---|---|
| `flipx` | 原生**布尔**字段（反汇编 `getFlipx` = 字节 0x134），数据 13 处 | 绕**图心**水平镜像：translate(2·cx, 0) + scale(-1, 1) |
| `rotate` | 旋转（编辑器按**度**，引擎矩阵用弧度） | 绕图心 rotate |
| `zoomx` / `zoomy` | **百分比**缩放（getZoomx = 字段 × 100） | 已并入 §2.1 的 sc |

---

## 3. 背景层与事件插图

```text
drawFull(file, PANX, PANY, 960, 544)   # 直接拉伸铺满，不乘 sc
alpha = visvalue / 100                 # 只在播放时套；静态恒 1
```

- 背景 / CG **不参与** §2 的 sc 链（它们的 resolution 是 100、也没有锚点），**只吃相机平移**。
- CG 数据里偶尔带 `rect`（局部大图），编辑器目前按全屏画；原生要按 `rect` 裁剪后再铺。
- 编辑器实现：`drawOne()` → `drawPart()`。

---

## 4. 立绘差分合成（三种模式 + 格子公式）

立绘 = **底图整图** + 一块**差分图集**里的某一格。引擎是「挖洞后分块贴」，等价于「整图 + 差分覆盖」——因为差分是不透明方块。

### 4.1 图集格子定位（必抄）

```text
格子宽 = diff.w + 2，格子高 = diff.h + 2        # 每格带 2px 间隙
hc = max(1, floor(贴图高 / 格子高))                # 一列几格
列 = floor(idx / hc)，行 = idx % hc                # 列优先
源 x = base + 格子宽 × 列 + 1
源 y = 格子高 × 行 + 1
```

### 4.2 三种模式（按 json 里有哪些键决定）

| 模式 | 判据 | 画法 |
|---|---|---|
| **A 眼口分离** | 有 `eyemap` 或 `lipmap` | 先眼差分、**后口差分**（口盖在上，等价引擎 eyereg.exclude） |
| **B 整脸差分** | 有 `facemap` + `diff` | 按 `facemap[face]` 取一格画 |
| **C 单块差分** | 只有 `diff` | 源坐标固定 (diffBase+1, 1) |

名字 → 格号：`face` 串按 `:` 分段，逐段试 `v + mi.eye` / `v + mi.lip`（mi.eye > 0 时加后缀），命中 `eyemap` / `lipmap` 得格号；都没命中再试整串。

差分目标坐标（**注意减去 crop 原点**）：

```text
dx2 = dx + (diff.x - crop.x) × sc
dy2 = dy + (diff.y - crop.y) × sc
w2  = 格子宽 × sc ;  h2 = 格子高 × sc
```

- 编辑器实现：`drawChar()` + `cellRect()`。**这一段最容易错位**：+2 的间隙、+1 的偏移、减去 crop 原点，三处任一处错一个像素就会看起来「脸歪了」。

---

## 5. 消息窗（位图字体排版）

### 5.1 数据从哪来

| 项 | 来源 |
|---|---|
| 窗口图元 / 文本区 / 行高 / 字号 | `pm_main`（`image/pm_main.psb.m.json` 的 motioninfo） |
| 窗口底图 | `pm_dialog` 的纹理页 |
| 字形 | `font/textfont24`（正文）、`font/textfont16`（人名），各含 json + 图集 |

### 5.2 框体

```text
k = 窗口缩放（动效画布 → 舞台像素，编辑器 loadMsgWin 里算出）
for i in 0..nParts:
    drawImage(img, sx, sy, sw, sh,
              round(x*k), round(y*k), round(w*k), round(h*k))   # alpha = a
nParts = 旁白 ? partsWin : parts.length     # 旁白不画名字台
```

### 5.3 文字区与行数

```text
txt = 具名 shape 给出的文本矩形（mw.txt），再 × k
fk     = (mw.fontSize / fontBody.size) × k
nk     = (mw.nameSize / fontName.size) × k
lineH  = mw.lineHeight × k
maxLines = max(1, floor(txt.h / lineH))
```

### 5.4 断行与绘制

- **断行**：逐字累加 fontAdv(字形, k)，超过文本区宽就换行；**非 BMP 字符合成一个字**；不可见字（控制符 / 落单代理）**不计宽**；只认**真换行符**。
- **正文预处理**：正文里写的是「字面反斜杠 + n」（官方 215 条），**必须先换成真换行符**再断行（编辑器 dispText()）。
- **绘制**：每个字形取 22p 字库的**整格** (x, y, w, h)，画到 (pen, 行顶 + LEAD)，pen += w；LEAD = 1（固定常量）。
- **颜色**：用窗口颜色给字库图集染色（编辑器 fontTinted()）。
- **名字底板**：按**名字字数**选 9 档之一（3…11 字），**档位一变就要重建窗口缓存**（编辑器 plateTierOf()）。

### 5.5 引擎侧的显示判定（别用「累积 msgoff」一刀切）

```text
1) 文本行 ⇒ 恒画（引擎开始对话会隐式显示对话框）
2) 第一句台词【之前】的行 ⇒ 恒不画
3) 其余非文本行 ⇒ 按 msgoff 的累积状态
```

官方数据里 2.2% 的台词正是「msgoff → 一段演出 → 紧接着说话」的形状，照第 2 条一刀切会把这 504 行画成无窗。

---

## 6. 剧本执行内核（与渲染完全解耦）

这一章可以**原样用 JS**、也可以用 Kotlin 重写；只要 buildStage(row) 的输出（对象表 + 动作表）一致，渲染结果就一致。

### 6.1 解析：元素流有四种形态

| 形态 | 数据形状 | 含义 |
|---|---|---|
| **TEXT** | 数字 + 8 元数组 | 台词节点（数字 = 台词序号，回指 texts[i]） |
| **OBJ** | [F1, {data,env}, …]（5 元或 8 元） | 画面状态节点（自带配方 data） |
| **CMD** | [命令名, …] | 独立指令（envupdate / msgoff / msgon / wait / meswinload / stopaction / sysmovie / delayrun / l） |
| **STR** | 裸字符串 | 资源登记（cg_* / bgm_* / movie_*） |

命令归属规则：**指令属于它后面那个节点**（编辑器分组 = 乙·前置）。

### 6.2 累积状态机

```js
buildStage(row):                      // 从头扫到 row，把所有元素跑一遍
  st = { objs:{}, bgm:null, se:[], trans:null, movie:null, msgoff:false }
  for i in 0..row:
    OBJ  -> applyNodeData(node.data, st)          // 画面状态节点的配方
    CMD  -> applyCmd(cmd, st)                     // 指令
    TEXT -> applyNodeData(texts[i][5].data, st)   // 台词自带的配方
  return st
```

**关键语义**：

- 配方（data / env）是**部分属性补丁**，不是完整快照 ⇒ **叠加在累积状态上**（不是替换）。
- 对象生命周期：[new, 名字, 类] 建、[del, 名字] 删、[init, 0] 清空、带 class 的对象条目会**隐式创建**。
- showmode 是**位域**：bit0 = 可见，bit1 = 走转场。四档：0 隐藏立刻 / 1 显示立刻 / 2 隐藏转场 / 3 显示转场（交叉淡变）。

### 6.3 指令解释（8 种，编辑器 applyCmd）

| 指令 | 对状态的影响 |
|---|---|
| envupdate | 依次处理 update / pretrans（建删对象 + 改参数）、trans（记转场）、wait（忽略）、msgoff / msgchange |
| msgoff | msgoff = true（关消息窗） |
| msgon | msgoff = false |
| stopaction | 清掉**所有对象**的动作表（画面停在基准值） |
| wait / meswinload / l | 对状态无影响（wait 只影响时序） |
| sysmovie | 记 movie 并关窗 |
| delayrun | **未实现**（要把播放头喂进状态机才能按时序执行，见 §7 缺口） |

### 6.4 参数与动画（单位坑，务必照抄）

```js
applyParam(对象):
  action 是数组，逐条：
    null            -> 清空该对象全部动作
    整数            -> 停动作
    [属性, 数组]    -> 记成动画序列 list，基准值记 0
    [属性, 数字/串] -> 直接写值（串 = 字符串属性）

evalAnim(list, t, base):      // t 的单位是【帧】
  每步 dur = time × 0.06      // MS_TO_FRAME = 60/1000
  普通步：线性/缓动插值（accel 有 accel / acdec / 2 等五种曲线）
  SinAction   ：base + 幅度 × sin(2π × 毫秒 / cycle)，幅度 = (value|vibration) × mag
  RandomAction：每 waittime 毫秒取一次 ±幅度（确定性伪随机），持续 time
```

> 两个坑：**cycle / waittime 是毫秒，t 是帧**（相位要 ÷ 0.06 换回毫秒）；**动画属性的基准值对 zoom 类不是 0 而是 100**。
### 6.5 播放头

- PLAY_T：帧计数；PLAY_MAX：本块动作的最长时长（playMaxOf 按动作序列算）。
- 只有「命令块」播放时才让 propAt 跟着播放头走（PLAY_ANIM）；文本卡只播口型（PLAY_LIP）。
- 口型：vols[帧] 直接就是嘴形格号（**恒等映射**）；帧号公式 floor(毫秒 × 60 / 1000)，vols 长度 = 帧数 + 2。

### 6.6 台词推进

| 方式 | 判据 |
|---|---|
| 等玩家点击 | 默认 |
| 超时自动 | 台词标志位 bit2（用语音长度或设定时间） |
| 等语音 | 标志位 bit5 |
| 事件自动存档 | 标志位 bit3 |

排版相关：bit0 = 换行（同窗加一行、不翻页）、bit1 = 续行、bit6 = 翻页清窗（官方 100% 置位，**但只在没有换行时检查**）。

### 6.7 登记与解锁

裸字符串登记 ⇒ 查 filelist（179 个剧本里 2,284 条 / 268 个取值）；**查得到才真解锁**，查不到是空操作。**不影响播放**。详见 `docs/解锁系统.md`。

### 6.8 存档 / 读档

- 存档只记**进度点**（节点号 + 标签），**不记画面**。
- 读档 = 回到那个节点 + 用它的配方重建：读档/跳转走**整份替换 + 删掉不在配方里的对象**；进入新场景只**同步对象集合**；场景预览先清空。
- ⇒ 存档里的进度点必须与节点一一对应，**不要自己发明行号**。

---

## 7. 当前卡点：渲染还没搞好 —— 按这个顺序做

这一章是**施工清单**，每条都写清「症状 / 原因 / 怎么做 / 怎么验收」。建议**从上往下做**，前 4 条不通，后面全是白搭。

### 7.1 纹理解码与图集（第一块砖）

| 项 | 内容 |
|---|---|
| 症状 | 黑屏 / 花屏 / 立绘只有半张 |
| 数据 | `GUI/资源/image/<条目>.psb.m.json` + 同目录 `<条目>.psb.m/<条目>.png`（1,085 个条目 / 462 MB） |
| 要做 | ① 读 json 拿 `imageList`（多页纹理）、`crop`、`eyemap/lipmap/diff/diffbase/facemap`；② PNG 解码成纹理；③ 多页纹理要能选页 |
| 编辑器参照 | `imgInfo()` 读 meta、`imgURL()` 拿 PNG |
| 验收 | 单张背景铺满 960×544 且不花 |

### 7.2 立绘合成（差分三模式）

| 项 | 内容 |
|---|---|
| 症状 | 脸歪 / 表情错位 / 半张表情 |
| 原因 | §4 里**三处偏移**：格子 +2 间隙、源坐标 +1、目标坐标减 crop 原点 |
| 要做 | 严格照 §4.1 的格子公式与 §4.2 的三模式；口差分**画在眼之上** |
| 编辑器参照 | `drawChar()` / `cellRect()` |
| 验收 | 同一角色、同一 face 串，编辑器与原生**逐像素**重叠 |

### 7.3 缩放与采样

| 项 | 内容 |
|---|---|
| 症状 | 立绘大小不对 / 边缘糊 / 抖动 |
| 要做 | sc 用 §2.1 的完整链；GLES **线性采样**；绘制坐标 **round**；不要在 960×544 之上再乘设备比 |
| 编辑器参照 | `renderStage()` 里的 sc 计算 + `drawChar(..., sc)` |
| 验收 | 编辑器「缩放读数」里的 sc 与原生打印一致（误差 < 1e-3） |

### 7.4 位图字体度量（原生没有 measureText）

| 项 | 内容 |
|---|---|
| 症状 | 断行位置不同 / 文字挤在一起 / 溢出行数不同 |
| 原因 | Canvas 的 measureText 在原生不存在，必须**自己算字宽** |
| 要做 | 从 `font/textfont24` 的 json 建**字形宽度表**（键 = 码点，值 = 前进宽度 width）；断行 = 逐个字符累加；**不可见字符不计宽**；非 BMP 合成一字 |
| 编辑器参照 | `fontAdv()` / `fontWrap()` |
| 验收 | 给同一句长台词，两边断行结果的**行数与每行首尾字**完全相同 |

### 7.5 消息窗图元（9 宫格拼装）

| 项 | 内容 |
|---|---|
| 症状 | 窗口边框缺块 / 错位 / 名字台压不住 |
| 要做 | 图元按 json 给的 (x,y,w,h) 与 alpha 逐块画，坐标 **round**；旁白不画名字台（`partsWin`）；名字底板按字数选档 |
| 编辑器参照 | `drawMsgWin()` / `loadMsgWin()` / `plateTierOf()` |
| 验收 | 与编辑器同帧截图比对，边框严丝合缝 |

### 7.6 变换顺序（相机 × 对象）

| 项 | 内容 |
|---|---|
| 症状 | 相机一动全体偏、flip 之后位置翻倍错 |
| 要做 | 照 `world.nut:352-400` 的顺序：先相机 rotate → scale → translate（cmtx），再 `mtx.multiply(cmtx)`，最后对象自身的 translate/scale/flip |
| 验收 | 有 `camerax` 抖动的场景（68 个里挑一个）播放时，整屏抖动量与编辑器一致（±6px） |

### 7.7 大图内存

| 项 | 内容 |
|---|---|
| 症状 | 进场景 OOM / 卡顿 / 花屏 |
| 原因 | image 包解包后 462 MB；一个场景可能引用十几张大图 |
| 要做 | 按需加载 + **上限缓存（LRU）**；用 `crop` 只解需要的区域；纹理页按 `imageList` 分页加载 |
| 验收 | 连续走 3 个场景不 OOM，纹理缓存命中率 > 80% |

### 7.8 逐帧对齐方法（先做这个，再谈优化）

1. 打开编辑器，选一行**静止画面**（没有动画的 OBJ/文本行），勾上舞台栏的「缩放读数」；
2. 编辑器会打印每个立绘的 sc / bottom / 横Δ / 最终 (dx,dy,w,h)（`CHAR_RECTS` 里有结构化的同一份数据）；
3. 原生渲染同一行，把同样的数打印出来，**逐个对表**；
4. 全对之后再打开动画（PLAY_ANIM）对帧；
5. 最后拿手机上 ExaGear 跑通的画面做**肉眼 + 像素**对照（这是现成的真值）。

---

## 8. 里程碑映射（对 `Android移植计划.md` 的 M2 / M3）

| 里程碑 | 本文对应 | 交付判据 |
|---|---|---|
| **M2 引擎核心：场景解释 + 舞台渲染** | §0–§4（坐标/顺序/立绘/背景/CG）+ §6.1–6.3（解析 + 状态机 + 指令） | 任选 3 个场景，**静态画面**与编辑器逐像素一致 |
| **M3 流程引擎 + 可玩** | §5（消息窗）+ §6.4–6.8（动画/播放头/推进/登记/存档）+ `Android流程清单.md` | 从标题把第一章连续读到尾（含选项、语音、口型、转场、存档） |

**建议顺序**：7.1 → 7.2 → 7.3 → 7.8（对齐一帧）→ 7.4 → 7.5（消息窗）→ 7.6（相机）→ 7.7（内存）。
前四条做完就能「看见画面」，这是当前最缺的一步。


---

# 第二部分 · 引擎层（文件、格式、原理）

> 这一部分回答四件事：**哪些引擎文件已经解包/反编译到位**（§9）、**引擎是怎么跑的**（§10）、
> **每个脚本负责什么**（§11）、**哪些还没解出来**（§12）。
> 依据一律标注出处：脚本行号以 `work/script_src/*.nut` 为准，原生地址以反汇编为准。

## 9. 引擎文件：解包状态与格式

### 9.1 原始包（game/Plastic Memories/windata/ 共 16 个文件 + movie）

| 包 | body | info | 外壳 | 已解包到 | 说明 |
|---|---|---|---|---|---|
| config | 0.1 MB | 0.0 | MDF | GUI/资源/config/（18 条） | 各类配置表（skinship / schedule / moviemode / replaymode …） |
| font | 22.3 MB | 0.0 | MDF | GUI/资源/font/（6 条） | 位图字库，6 字号 × 10,788 字形 |
| image | **448.9 MB** | 0.1 | MDF | GUI/资源/image/（1,085 条 + 1,085 张 PNG） | 背景 / 立绘 / CG / 差分图集 |
| motion | 23.5 MB | 0.0 | MDF | GUI/资源/motion/（84 条） | E-mote 模型 + UI 动效 + 名字底板 |
| scenario | 3.7 MB | 0.0 | MDF | GUI/资源/scenario/（183 个 json） | 179 个剧本 + 4 张资源表 |
| script | 0.5 MB | 0.0 | MDF | GUI/资源/script/（41 条）→ 源码在 work/script_src/ | **引擎本体（Squirrel 脚本）** |
| sound | 51.9 MB | 0.0 | **已脱壳（裸 PSB）** | GUI/资源/sound/（165 条） | BGM / SE，每条是 sound_archive 定义 + 内嵌 xWMA |
| voice | **349.8 MB** | 0.2 | **已脱壳** | test/voice/（14,565 条目录）+ out/（脱壳产物） | 语音，每条一个 .xwma |
| movie/ | 328.2 MB | — | 无外壳（MP4） | 原地 | 19 个 H.264 + AAC 影片 |
| Plastic Memories.exe | 3.2 MB | — | PE（i386） | **不是包**，只能反汇编 | 原生引擎：PSB/MDF 读取、Squirrel VM、渲染 / 音频宿主 |

### 9.2 MDF 外壳（除 sound / voice 外，每个条目都包了一层）

```text
偏移 0  mdf\0                    # 签名
偏移 4  原始(解压后)长度 uint32 LE
偏移 8  zlib 数据（78 9C fast / 78 DA optimal），整段被 MT19937 加密
```

- **key = 38757621acf82**；**seed = key + 文件名**（所以文件名不能改）；**key 长度 = 131**。
- 工具：test/FreeMote/PsbDecompile.exe（-k 38757621acf82 -l 131）可直读；但它的 **info-psb 通道有缺陷**（14,530 条里 71 条解密错），voice 因此改成**逐条切片 + EmtConvert mpack 解密**（见 work/run_all.ps1）。
- 打包工具曾**不截断**文件 ⇒ body 尾部可能留残留数据（voice 有 35.6 MB），按索引切完丢弃即可。

### 9.3 script 包 = 引擎本体（41 条）

- 每条是一个**自研容器**：魔数 FA FA 52 49 51 53（= RIQS），内部用 TRAP 段落标记、以 LIAT（TAIL 的反写）收尾；字符串标签固定 10 00 00 08（低字节 = Squirrel 的 OT_STRING）。**M2 改过标准 Squirrel 的序列化格式**。
- 39 条正本 + 2 条 .nut.m.bak（debug / init 的**原版**：正本被移植者换成了明文源码）。
- 反编译：NutCracker（SydMontague 分支）编译成 **32 位**（work/nutcracker/NutCracker32.exe）。**39/39 已全部拿到源码**（work/script_src/）：33 条反编译 + 3 条正本即明文 + 3 条真空脚本（include / startup / title，函数体只有一条 RETURN）+ 2 条 .orig.nut（原版 .bak 反编译）。

### 9.4 原生层（exe）

| 项 | 值 |
|---|---|
| 格式 | PE32（i386），ImageBase 0x400000，**无 ASLR**，入口 0x60a2e8 |
| 注册机制 | 引擎把原生 API 以**名字字符串**注册：call 0x40c1f0，参数 = {名字, 函数指针} |
| 已编目 | **7,544 条名字**，其中 **1,157 条带实现地址** → work/native_api.tsv |
| 已定位 | 画面属性访问器整族 0x420b40–0x4213d0；getCalczpos 0x421420（link 链递归）；initPerspective 0x41ee70；updateAffine 0x422b50；getZoomx / setZoomx 0x420c30 / 0x420c40（字段 ÷ 100）；getFlipx 0x420ba0（字节 0x134）；存档族 addSegment / getSegment / setFileId / autosave / singleload … |
| 反查手法 | 字符串 → push imm32 引用点 → 注册点里的 movl $impl,-0x18(%ebp) → objdump -d --start-address / --stop-address |
| 详细 | **docs/引擎原生层反汇编笔记.md**（含用户对存档路径改动的还原） |

### 9.5 还没解 / 解不了的

| 项 | 状态 |
|---|---|
| $lip（口型目标） | 数据里 31,620 处（命令内 6,627），但 **exe 无 lip 相关 API、脚本源码 0 命中** ⇒ 消费点未定（疑在已裁剪的 E-mote 原生层） |
| leveloffset | **死字段**：1,998 处、值全为空串，源码 0 命中、无原生访问器 |
| 节点 F3 / F5 / firstLine | 被引擎读取，但**生成规则未解** ⇒ 任何重排都是猜的，**不要动** |
| 原生渲染的精确系数 | 只解到**顺序**（rotate→scale→translate→multiply）与关键常量，逐项系数未全部确证 |
| 影片播放 | sysmovie 只置状态、不画；MP4 需原生 MediaCodec / ExoPlayer |
## 10. 实现原理：引擎怎么跑

### 10.1 三层

```text
原生 exe        ── PSB/MDF 解码、Squirrel VM、渲染、音频、输入、存档 IO
   ↑ 注册 7,544 个名字（1,157 个有实现）
Squirrel 脚本   ── 引擎逻辑：主循环 / 场景解释 / 舞台对象 / 动作系统 / 消息窗 / 存档
   ↑ 读
数据            ── scenario 的 PSB JSON：lines 元素流 + texts 台词 + 场景元数据
```

⇒ 要在 Android 上复刻，原生层只需要实现 **§9.4 里「脚本真正会调」的 249 个 API**（清单见 Android宿主接口清单.md）；其余 500 多个是调试 / 滤镜 / 系统信息，可后补。

### 10.2 启动链

```text
main.nut      : 读命令行 → include(script/include.nut)、spec.nut、util.nut、init.nut …
init.nut      : getScreenBounds() → ::BASEWIDTH / ::BASEHEIGHT（960×544 的来源）
spec.nut      : 平台差异（spec_win / spec_vita / …）
envplayer.nut : ★ 主循环 sceneMain()
```

### 10.3 主循环（envplayer.nut:6065 sceneMain）

按**元素类型**分派（envplayer.nut:6061）：

| 元素 | 引擎动作 |
|---|---|
| 字符串（裸登记） | setSystemFlag(obj, true) → 存档系统按前缀翻译成「解锁资源 / 发勋章」 |
| 指令（CMD） | 走对应 tag_* 处理（msgoff / msgon / wait / stopaction / sysmovie …） |
| 节点（TEXT / OBJ） | 只更新 curPoint / curLine，**不重放画面**（画面靠指令累积） |

⇒ **播放 = 指令累积；读档 = 单节点配方重建**。这两条路在引擎里是**两套代码**，实现时必须都做（见 docs/现状总览.md §四）。
### 10.4 对象模型（脚本层）

| 脚本 | 类 | 职责 |
|---|---|---|
| basiclayer.nut | BasicLayer | 最基础层：可见性、层级、变换 |
| baselayer.nut | BaseLayer | 加 visvalue → 不透明度（_setInnerOpacity(_opacity × _visvalue / 100)） |
| basicpicture.nut | BasicPicture | **立绘**：图集差分（eyemap / lipmap / facemap / diff）、锚点、烘焙合成 |
| basepicture.nut | — | 图元 / 纹理基类 |
| world.nut | EnvGraphicLayer 等 | **舞台世界**：calcMatrix（矩阵）、getZorder（纵深→缩放）、updateProperty（动作解释）、createLayer / assignLink / updateAfter |
| envenv.nut | EnvEnv | 环境对象管理：envUpdate / objUpdate / 建删改名 / 相机 / 转场 |

每个对象 = 一个 Squirrel 实例，带：action 表（属性 → 值 / 动画）、anims、link（父对象，纵深链）、变换矩阵、showmode（位域）。

### 10.5 动作系统（action.nut）

```text
ActionElm（一条动作）= { name, value, time, accel, handler, … }
  ↓ 每帧
handler.doAction(target, now, stopFlag)  →  target.setValue(...)
```

| handler | 语义 | 关键参数 |
|---|---|---|
| MoveAction | 线性 / 缓动插值到 value | time（毫秒）、accel（曲线） |
| SinAction / CosAction | **围绕基准振荡** | cycle（毫秒）、vibration × mag = 幅度 |
| RandomAction | 每 waittime 毫秒取一次 ±幅度 | vibration × mag、waittime、time |
| wait | **占时间轴**（后续段起点整体后移） | time |
| PathAction / SquareAction | 路径 / 方波（剧本里极少） | — |

**accel 曲线**（basicpicture.nut:1114-1118）：accel = t²、acdec = t²(3−2t)、acCos = (1−cos πt)/2 等；本作实际只用到 -1（2,735 次）、acdec（2,250）、1（1,154）。
### 10.6 渲染（world.nut:268-400 calcMatrix）

```text
mtx = 对象自身变换（translate / scale / flip）
if 有相机:
    cmtx.rotate(camerarotate)
    if camerazoom != 100: cmtx.scale(z, z)
    cmtx.translate(-(cameraoffsetx + camerax), -(cameraoffsety + cameray))
    mtx.multiply(cmtx)                    # ★ 先相机、再乘对象
    mtx.translate(-cox, -coy, z)
if cameraMode & 64: mtx.flipy()
mtx.multiply(AffineLayer.calcMatrix(smtx))
```

- 纵深 → 缩放：getZorder() = offsetz / (offsetz + cameraz − (calczpos + offsetz_obj)) × 100；offsetz = -100、cameraz = 0 ⇒ **100 / (100 + zpos)**。
- showmode 四档：0 隐藏立刻 / 1 显示立刻 / 2 隐藏转场 / 3 显示转场；**3 是新建一层做交叉淡变**（world.nut:1508），不是拉不透明度。
- 绘制顺序由 getZorder + order + absoluteBase 决定；**消息窗 absoluteBase = 1000** 恒在最上。
### 10.7 消息窗（脚本层 override.nut + envplayer.nut）

- 文本先进缓冲区：**addMsgBuf / delMsgBuf**（override.nut），一行一个 buffer。
- **redrawText**（envplayer.nut:3754 / 3796）负责「要一起重绘的行」：bit1 续行时向前回溯；bit0 换行时不清窗；bit6 翻页才清窗。
- 开始对话时**隐式显示**窗口（所以 msgoff 之后紧接着说话照样有窗，官方 504 行属此类）。
- 窗口本体与图元来自 pm_main 的 MSGWIN 定义 + pm_dialog 底图（原生绘制），排版参数见本文 §5。

### 10.8 存档（savesystem.nut + envplayer.nut）

- **写**：getSaveData()（envplayer.nut:5434-5480）只存 storage / target（curLabel）/ **point = curPoint（节点号 F1）** / flags / history / playTime / start / cur / arg —— **没有画面状态**。
- **读**：main()（:5538-5621）→ 标签型存档走 goToPoint(point)（:3803-3840）→ 命中 F1 == point 的那个节点 → **restore(obj[1])** 用它自带的配方重建。
- 三种套法：读档 / 跳转 = **整份替换 + 删掉不在配方里的对象**；进入新场景 = **只同步对象集合**（syncObject）；场景预览 = 先清空再只建 layer 类。
- 段管理：BackupManager（原生）提供 addSegment / getSegment / getSegmentId / setFileId；PC 版把整包存档改成了分文件（见 引擎原生层反汇编笔记.md §2）。

### 10.9 登记与解锁（savesystem.nut）

```text
裸字符串 → setSystemFlag(名字, true)
        → 按前缀翻译：movie_ / bgm_ / cg_ → setFileReaded(名字)
                      md<数字>        → giveMedal(数字)
        → 查 fileIdMap = IdMap(scenario/filelist.scn)，查不到则静默跳过
```

⇒ **查得到才真解锁**；「显示了 CG 却没登记」的剧本也照常运行（登记与播放无关）。详见 docs/解锁系统.md。

### 10.10 音频、语音与口型

- 音频定义 = sound_archive（id / spec / version + 每条 voice 的 channelList / file / loop / quality），音频体是 **xWMA**；Android 侧用 MediaCodec 解 ADPCM 或先转 PCM。
- 语音条目：texts[i][3] 数组（声音名 + labels + time）；**帧号公式 floor(毫秒 × 60 / 1000)**，vols 长度 = 帧数 + 2；labels[0] 触发 vlstart、labels[2] 触发 vlstop。
- 口型：vols 逐帧值**恒等映射**到嘴形格号（0 / 1 / 2 → 口_通常 / 口_通常1 / 口_通常2）。

- E-mote（情绪符号 / 换装 / 日程）：不在脚本层，走 motion 包 + **eluna 原生层**，接口契约见 docs/E-mote原生层施工方案.md（游戏侧只需 11 个调用）。
## 11. 脚本职责表（41 个，逐个）

> 源码在 `work/script_src/`；大小是**源码**字节数（不是 PSB）。带 ★ 的是理解引擎的必读三份：`envplayer` / `world` / `envenv`。

| 文件 | KB | 职责 |
|---|---|---|
| action.nut | 35.1 | ★ 动作系统：ActionElm 与各 handler（Move / Sin / Random / Path / Square / wait）、accel 曲线 |
| application.nut | 20.5 | 应用层：startScene / startLine / gameMain、标题→游戏的状态切换 |
| baselayer.nut | 2.4 | 图层基类：visvalue → 不透明度（_setInnerOpacity） |
| basepicture.nut | 7.2 | 图元 / 纹理基类 |
| basiclayer.nut | 3.2 | 最基础层：可见性、层级、变换 |
| basicpicture.nut | 45.7 | ★ 立绘：图集差分（eyemap / lipmap / facemap / diff）、锚点 afx·afy、烘焙合成 |
| basicrender.nut | 7.4 | 渲染辅助（四边形、混合模式） |
| basictext.nut | 1.5 | 文字渲染：字形度量与绘制（fontWrap 的原理来源） |
| confirmdialog.nut | 2.1 | 确认对话框 |
| debug.nut | 12.2 | 调试窗口 DialogWindow（★ 正本即明文源码，未反编译） |
| debug.orig.nut | 24.5 | 调试窗口 DialogWindow（★ 正本即明文源码，未反编译） **原版**（.bak 反编译） |
| doublepicture.nut | 17.4 | 双层图（前景 / 后景双缓冲） |
| envenv.nut | 14.0 | ★ 环境对象管理：envUpdate / objUpdate / 建删改名 / 相机 / 转场 |
| envplayer.nut | 138.4 | ★★ 主循环 sceneMain、读档 goToPoint / restore、消息窗推进、存档写入 |
| envsystem.nut | 14.2 | 配方套用（onRestore 三种套法）、场景统计 |
| exception.nut | 1.1 | 异常处理 |
| fontinfo.nut | 1.1 | 字库信息（字号 / 度量 / 图集映射） |
| gestureinfo.nut | 6.1 | 触摸与手势 |
| include.nut | 0.4 | 空脚本（占位，函数体只有 RETURN） |
| init.nut | 9.2 | 初始化：屏幕尺寸 → ::BASEWIDTH / ::BASEHEIGHT、全局常量（★ 正本即明文） |
| init.orig.nut | 18.4 | 初始化：屏幕尺寸 → ::BASEWIDTH / ::BASEHEIGHT、全局常量（★ 正本即明文） **原版**（.bak 反编译） |
| main.nut | 1.1 | 启动：命令行参数 → include / spec / util / init → gameMain |
| motionpanel.nut | 116.3 | 动画面板（E-mote 相关 UI 与动效） |
| mydebug.nut | 14.6 | 调试输出行 |
| override.nut | 275.1 | ★ 覆盖层：addMsgBuf / delMsgBuf / redrawText —— 消息窗缓冲与重绘规则 |
| savesystem.nut | 79.9 | ★ 存档与解锁：setFileReaded / giveMedal / IdMap / filelist 查询 |
| selectdialog.nut | 1.6 | 选项对话框 |
| sound.nut | 13.7 | 音频：xWMA / sound_archive 装载与播放 |
| spec.nut | 0.4 | 平台抽象入口（按平台分派到 spec_*） |
| spec_ps3.nut | 1.0 | PS3 平台实现 |
| spec_psp.nut | 0.3 | PSP 平台实现 |
| spec_vita.nut | 0.3 | PS Vita 平台实现 |
| spec_win.nut | 0.4 | Windows 平台实现（★ 正本即明文） |
| spec_x360.nut | 0.6 | Xbox360 平台实现 |
| startup.nut | 0.4 | 空脚本（占位） |
| system.nut | 32.7 | 系统服务：文件、内存、时间 |
| text.nut | 1.2 | 系统字符串 / 错误文本 |
| title.nut | 0.4 | 空脚本（占位） |
| tus.nut | 4.2 | PS 奖杯（TUS） |
| util.nut | 12.2 | 通用工具函数 |
| world.nut | 34.9 | ★★ 舞台世界：calcMatrix（矩阵）、getZorder（纵深→缩放）、updateProperty（动作解释）、createLayer / assignLink / updateAfter、showmode 位域 |

## 12. 未解与风险（实现时要绕开或留口的）

| 项 | 现状 | 怎么办 |
|---|---|---|
| `$lip` | 数据 31,620 处（命令内 6,627）；exe 无 lip API、脚本 0 命中 ⇒ **消费点未定** | 先按「无效果」实现（不影响剧情播完），等 E-mote 层接入再补 |
| `leveloffset` | 死字段（1,998 处全空串） | 忽略，别实现 |
| `F3` / `F5` / `firstLine` | 生成规则未解 | **不要重排节点**；若必须重排，做「只读诊断 + 人工确认」 |
| `delayrun` | 未实现（876 次） | 需要把播放头喂进状态机；**首版可以只按最终态**（画面可能差一帧），后续再补 |
| `sysmovie` | 只置状态、不画 | 原生 MediaCodec / ExoPlayer 播 MP4（19 个） |
| 原生渲染系数 | 只解到顺序与关键常量 | 用 §7.8 的逐帧对齐法**校准**，不要凭感觉调 |
| 影片 / 字库 / E-mote 的授权 | —— | 见 `E-mote与授权分析.md` 与 `Android资产清单.md` §四（APK 不含资源） |

> 还有一条工程风险：**本作是汉化版**，`debug` / `init` / `spec_win` 的正本被移植者换成了**明文源码**（原版在 .nut.m.bak）。
> 实现时优先按**正本**走（那是实际在跑的），原版 `.orig.nut` 只用来对照差异。

---

## 附：编辑器函数 → 本文小节

| 编辑器函数（`GUI/剧本编辑器.html`） | 本文 | 作用 |
|---|---|---|
| `renderStage()` | §1 §2 §3 | 三层绘制主循环 |
| `camScale()` / `zoomOf()` / `resScaleOf()` | §2.1 §2.2 | 缩放因子链 |
| `spriteBottomY()` / `afyOf()` / `spriteW()` | §2.3 §2.4 | 锚点底边与尺寸 |
| `drawPart()` / `drawOne()` | §3 | 单图/整屏绘制 |
| `drawChar()` / `cellRect()` | §4 | 立绘差分合成 |
| `drawMsgWin()` / `loadMsgWin()` / `fontWrap()` / `fontAdv()` / `plateTierOf()` | §5 | 消息窗与位图排版 |
| `parseStream()` / `buildStage()` / `applyCmd()` / `applyParam()` / `applyNodeData()` | §6.1–6.3 | 解析与状态机 |
| `evalAnim()` / `propAt()` / `objAlpha()` | §6.4 | 动画求值与透明度 |
| `lipFaceOf()` / `playMaxOf()` / `resetPlay()` | §6.5 | 播放头与口型 |
| `msgWinShown()` | §5.5 | 消息窗显示判定 |

> 数据字段的逐槽位说明见 `docs/lines元素格式与枚举.md`；命令与参数含义见 `docs/剧本命令与参数参考.md`；
> 引擎侧出处（含反汇编地址）见 `docs/引擎原生层反汇编笔记.md`。
