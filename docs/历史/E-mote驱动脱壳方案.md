# E-mote 驱动「脱壳 / 取真值」方案（2026-11-02）

> 起因：需要确定 `IEmotePlayer::SetCoord(x, y)` 的锚点语义（图片左上 / 中心），
> 才能把 アイラの部屋 的角色取景从实测值换成代码推导。本文记录查到哪一步、以及三条可行路线。

## 一、已经查清的事实

| 事实 | 证据 |
|---|---|
| 脚本 `setCoord` 只是转发 | exe `0x40DC00`：`if (this+0x54) return; ecx=this+0x70; call *0x1c(vtable)`，arg 原样传，无轴翻转 |
| `setLeft/setTop` 是读-改-写 | exe `0x40DC40` / `0x40DC80`：vtable`+0x20` 读回当前 coord 再加 |
| 绑定表 | exe `.rdata` 里 `0x69AB50`→`0x40DC00`、`0x69AB5C`→`0x40DC40`、`0x69AB6C`→`0x40DC80` |
| 导出符号 | `emotedriver.dll`：`EmoteCreate`、`??_7IEmotePlayer@@6B@`(RVA 0x7c8a8)、`??_7IEmoteDevice@@6B@` |
| `emotedriver_v.dll` 的代码段叫 `.textbss`（文件里 rawsize=0） | **这不是壳**：`/INCREMENTAL` 增量链接产物，真正的代码在 `.text`（VA 0x1019b000 起），每个函数是 5 字节 `jmp` 跳板（ILT） |
| `IEmotePlayer` 虚表槽**全部指向同一个转发器** | `emotedriver_v.dll` 0x10503534 起 20 个槽 = `0x101a6c2a` → `jmp 0x1043c3b0`；`emotedriver.dll` 0x1007c8a8 同理 → `0x1005c6c3` |

结论：**文件里没有加密的代码**，所以「静态脱壳」拿不到新东西；卡点是 `IEmotePlayer` 只是个转发层
（虚表所有方法都进同一个 dispatcher，由它再去取真正的实现），要拿语义只能**运行时**看。

## 二、三条路线

### 路线 A：运行时内存 dump（传统脱壳）

1. 起游戏（或写个只 `LoadLibrary("emotedriver.dll")` + `EmoteCreate` 的最小 loader）；
2. 等模块初始化完（转发器把实现对象建好）；
3. `VirtualQuery` 遍历模块地址范围 → `ReadProcessMemory` 整块 dump → 按节表重建 PE（`SizeOfImage`、节 RVA 对齐）；
4. 用 Scylla/PEBear 修 IAT（dump 时的导入表通常被改写过）。

**对本例收益低**：dump 出来的代码和文件里一致（没有解压/解密），仍然是转发器；只有「实现对象」在堆里，
而它没有符号，只能靠特征找。

### 路线 B：运行时 hook（推荐）

1. 进程内把 `IEmotePlayer` 虚表的 `+0x1c` 槽换成自己的记录函数（MinHook/Detours，或直接改内存页属性写指针）；
2. 记录 `(this, x, y)`，同时记录 `this+0x??` 里那些「是不是中心」的关键常量；
3. 更直接：**试探法**——把同一姿势用 `(x, y)` 和 `(x − 半宽·zoom, y − 半高·zoom)` 两组值各画一次，
   看哪一组与预期位置吻合 ⇒ 一次实验就能判定锚点；
4. 同理可确认 `SetScale` 是否乘了内部基准缩放（我们实测 0.659 vs 代码 0.70，差 6%）。

成本：写一个 20~40 行的注入 DLL + 一次游戏运行。

### 路线 C：改 config 做行为对照（不需要注入）

`config/skinship_param.psb` 里的 `StartOffsetY`、`ZoomDef` 是明文可改的（FreeMote 能重新打包）：
把 `StartOffsetY` 改成一个极端值（例如 0 和 720），在 PC 上截两张图，比较角色位移是否等于 `Δy×zoom`、
以及位移方向是否与「中心」假设一致。缺点：要能重打包 PSB，且只对 y 一个维度给结论。

## 三、当前决定

- 取景仍用实测值 `zoom 0.494 / cy 299`（按中心假设算出的 0.525/310.1 会把发梢裁掉，平板截图 `_z1`）；
- 等有 PC 运行环境时走**路线 B**，一次实验即可定死锚点与内部基准缩放。


## 四、本机环境现状（2026-11-02 实测）

| 项 | 结果 |
|---|---|
| PC 版游戏 | ✅ 能跑（`game/Plastic Memories`，标题菜单出图） |
| 截图 | ✅ `CopyFromScreen` 全屏 1707×1067 可用；**`PrintWindow` 对 D3D9 只出黑图** |
| 存档 | ✅ 已从备份拷入 `save/0000`(system) + `save/0001`(slots 00/10-19)；`pcsave.js` 可解，槽位都是剧情场景，**没有一个在 アイラの部屋** |
| 备份里的 dinput8.dll | ❌ **不是 E-mote 钩子**：那是 DxWrapper 兼容层（d3d9/dsound/version/FAudio/XAudio2_7 + dxwrapper.dll/ini），dinput8 只是 5–10 KB 的转发桩 |
| C++ 编译器 | ❌ 没有：VS 18 Community 未装 VC 工具（无 `VC\Tools\MSVC`），也没 MinGW/LLVM/zig |

**结论**：路线 B 现在缺工具链（要装 VS C++ 或塞一个便携 MinGW）；路线 C 不依赖编译器，但游戏数据是打包的
（`windata/config_body.bin` + `config_info.psb.m`），要做「就地改 double」得先在里面定位 `skinship_param` 的 PSB。

两条路都还卡在同一件事上：**怎么在 PC 上进 アイラの部屋**（现有存档都不在里面，标题菜单被截断）。
