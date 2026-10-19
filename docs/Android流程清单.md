# Android 流程清单（剧本驱动层规格）

> 2026-10-16。用于实现「不依赖 Squirrel VM 的流程引擎」。数据来自 `GUI/资源/scenario/*.scn.m.json` 全量统计。

## 一、总览

| 项 | 数量 |
|---|---|
| 剧本文件 | 183（`pm_*` 108 / `sel_*` 69 / 资源表 6） |
| 场景 | **716**（全部有 `label`） |
| 有 `nexts` 的场景 | 613（其中 **71 个多出口 = 条件分支**） |
| 有 `selects` 的场景 | **163**（选项，文本已是中文） |
| 特殊选择场景 | 69（`okigae` / `schedule` / `skinship` 各 23） |
| 无出口场景 | 9（结局或返回型） |
| 返回型 `nexts`（storage 为空） | **138**（日记读完回原处） |

## 二、场景结构

```
scene = {
  label, title, firstLine, spCount,
  lines:  [ 元素... ],       // 演出指令流
  texts:  [ 台词... ],       // 仅文本场景有
  nexts:  [ { storage, target, eval? } ],
  selects:[ { render, selidx, storage, target, text } ],
  selectInfo: {} | {type:"okigae"|"schedule"|"skinship"},
  preevals:  ["语句"], postevals: ["语句"]
}
```

## 三、指令集（只有 8 种）

| 指令 | 次数 | 实现 |
|---|---|---|
| `envupdate` | 12,026 | 舞台更新（含 update/trans/wait/pretrans/msgoff/stop/msgchange 子操作） |
| `delayrun` | 876 | **延后执行**（需把播放头喂进状态机） |
| `msgoff` | 649 | 关消息窗 |
| `wait` | 235 | 等待 |
| `meswinload` | 179 | 空操作（仅加载消息窗） |
| `stopaction` | 54 | 清全部动画 |
| `sysmovie` | 25 | 播影片（不画内容） |
| `l` | 1 | 语义未查 |

节点元组：**4,715** 个（`{data, env}` 快照节点 + 文本节点）。

## 四、流程算法（可直接实现）

```
function step(scene, flags):
  // 1) 出口
  if scene.selects.length > 0:
      choice = showChoices(scene.selects)     // render/selidx/text
      return goto(choice.storage, choice.target)
  for n in scene.nexts:                        // 顺序即优先级
      if n.eval == null: return goto(n.storage, n.target ?? "*start")
      if evalCond(n.eval, flags): return goto(n.storage, n.target ?? "*start")
  return END                                    // 9 个无出口场景
```

**返回语义**：`nexts` 里 `storage` 为空（138 条）⇒ 弹出调用栈回到进入点。必须维护 `sceneStack`。

## 五、条件表达式：全部只有 6 条

```
f.michiru >= f.kaduki && f.michiru >= f.sherry && f.michiru >= f.eru
f.kaduki >= f.sherry && f.kaduki >= f.eru
f.sherry >= f.eru
f.schedule_day >= 22
f.isla >= 21 && f.true_end == 1
f.isla >= 8
```

需要支持的语法：属性读取 `f.X`、比较 `>=` `==`、逻辑 `&&`。**就这些。**

## 六、语句：215 条不同写法，但只有 7 种形状

| 形状 | 条数 | 例子 |
|---|---|---|
| `F(N)` | 125 | `setScnEnd(0)` / `unlockCostume(9)` / `giveMedal("md02")` |
| `f.X="S"` | 69 | `f.clear_scn="1-01"` |
| `F("S")` | 11 | `setFileReaded("pm_bgm050")` |
| `f.X = f.X + N` | 6 | `f.sherry = f.sherry + 1` |
| `F()` | 2 | `initFlag0()` |
| `f.X=N` | 2 | `f.true_end=1` |
| 其它等价写法 | — | 空格差异等 |

## 七、函数白名单（只需实现这 6 个）

| 函数 | 语义 | 落地 |
|---|---|---|
| `initFlag0()` | 初始化标志位 | 重置 flags |
| `addIsla(n)` | アイラ好感度累加 | `flags.isla += n` |
| `setScnEnd(n)` | 路线结局标记 | 写 `flags.scn_end[n]=1`，并联动 `isIslaRouteEnd`（83/85/86） |
| `setFileReaded("X")` | 显式登记资源 | 查 `filelist`，写入已读集（查不到=空操作） |
| `giveMedal("mdNN")` | 勋章 | PC 版实际无效（奖杯系统未初始化），只记录 |
| `unlockCostume(n)` | 解锁服装 | 写服装解锁集 |

**遇到白名单外的语句必须报错，不许静默** —— 这是编辑器踩过的坑。

## 七·补正（实跑后修订）

**函数白名单实际是 8 个**（原写 6 个，漏了两个）。写了原型跑通 51 个场景、11 个选项点、1 个结局，才把这两个暴露出来：

| 函数 | 全局次数 | 语义 | 落地 |
|---|---|---|---|
| `setScnEnd(n)` | 105 | `setArraySystemFlag("scn_end", n, 1, 1)` | **系统标志**（跨存档全局） |
| `addIsla(n)` | 75 | 好感度累加；≥8 发 md22、≥21 发 md23 | 游戏标志 |
| `unlockCostume(n)` | 13 | 服装 15 位数组置 1 | 游戏标志 |
| `setFileReaded("X")` | 11 | 显式登记（查 filelist） | 已读集 |
| `giveMedal("mdNN")` | 7 | 勋章（PC 版无效） | 只记录 |
| **`setRouteEnd(n)`** | **7** | **纯瞬态**：`this.m_routeEnd = n`，不落盘 | 会话内字段 |
| **`mergeSysFlag()`** | **3** | 把 costume 系统标志合并进游戏标志 | 初始化逻辑 |
| `initFlag0()` | 1 | 初始化标志 | 重置 |

### 两种标志空间（必须分开建模）

| 空间 | 读 | 写 | 生命周期 |
|---|---|---|---|
| 游戏标志 | `getFlag` / `f.X` | `setFlag` | **随存档** |
| 系统标志 | `getSystemFlag` / `getArraySystemFlag` | `setSystemFlag` / `setArraySystemFlag` | **全局、跨存档** |

⇒ 存档里必须同时保存两份；图鉴与标题菜单第 5 项依赖的是**系统标志**。

### 路线结局的「双调用」

每个路线结局场景同时调两个：

```
setScnEnd(83)    → 系统标志 scn_end[83]=1   （持久，isIslaRouteEnd 只看它）
setRouteEnd(83)  → this.m_routeEnd = 83     （瞬态，checkCharaScnEnd 用它配对）
```

`checkCharaScnEnd()` 要求**两者同时成立**才发勋章；`isIslaRouteEnd()` 只看系统标志。
7 个结局 id：102(md08) 97(md09) 107(md07) 92(md10) 83(md19) 85(md20) 86(md21)。

### 原型实跑结果

| 指标 | 结果 |
|---|---|
| 步数 | 50 |
| 访问场景 | 51 |
| 选项点 | 11 |
| 结局 | 1（pm_m01_05 · scn_end=102 · ミチル线） |
| 卡住 | 0 |
| 未识别语句 | 1 个 → `setRouteEnd`（已补） |

**结论：流程层可以在完全没有 Squirrel VM 的情况下跑通。**

## 八、特殊场景（69 个）

| 类型 | 数量 | 处理 |
|---|---|---|
| `okigae`（换装） | 23 | 换装 UI + 服装表 |
| `schedule`（日程） | 23 | 日程 UI + `schedule.psb.m.json` |
| `skinship`（亲密接触） | 23 | **E-mote 全身 + 物理 + 触摸**，见 `E-mote原生层施工方案.md` |

## 九、验证方法

1. 从 `pm00_01 *start` 起，用默认 flags 走一条路径到结局，打印每步 `storage|label`；
2. 把 6 条条件分别代入边界值（相等/大于/小于），确认选路与原版一致；
3. 统计可达场景数；不可达的应只有资源表与调试场景；
4. 与 ExaGear 实机对照任意 3 章的路线走向。
