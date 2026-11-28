# 装饰环：动态断点操作步骤（x32dbg，直接断在游戏 exe 上）

> 目的：定环的最终不透明度是 1.0 还是 0.5（父层 meswin 的 opa=128 有没有乘进子层继承）。
> 地址都是 Plastic Memories.exe 的（ImageBase 0x400000）——引擎静态链进 exe，
> 游戏目录里没有 emotedriver.dll（那是 SDK 参考副本，地址不能搬）。
## 0. 准备

- 调试器：x32dbg（32 位 D3D9 游戏）
- 目标：Plastic Memories.exe（game/Plastic Memories/）
- 地址写法：模块+偏移，避免 ASLR，例如 Plastic Memories.exe+0x1097A7
- 前提：先进到有对话框的对话场景（窗在 normal、环在转），否则代码不执行

## 1. 没有断点的那一条（父层 opa）

exe 里没定位到不透明度乘法点：DLL 的 0x10044420 在 exe 里对应位置未找到，
17 处 mulss xmm?,[reg+0x14] 都排查过、不在 255.0f 引用点附近，说明 exe 里继承字段不在 +0x14。
这条改用改数据（见第 3 节）。
## 2. 可以打的断点（模板代数取证）

| # | 目的 | exe 地址（模块+偏移） | 读什么 |
|---|---|---|---|
| 1 | Clear 的清屏值 C | +0x1097A7（Clear 调用点） | [esp+0x18]=Stencil，[esp+0xC]=Flags 应为 4 |
| 2 | 三趟 STENCILREF | +0x109830 / +0x109A80 / +0x109C00 | REF 压栈点 +0x109A3B / +0x109BBE / +0x109CA7 |
| 3 | FUNC 与 PASS | +0x109A28 / +0x109BAB / +0x109C74 | FUNC=3 EQUAL；PASS/ZFAIL = 7 INCR / 8 DECR / 1 KEEP |
| 4 | stencil 还是离屏掩膜 | +0x109842（mov eax,[esi+0x6E0]） | eax：0=stencil，1=离屏 |

三处与 SDK 版不同，不能照搬 DLL 的偏移与常量：

- device 从 [edi+4] 变成 [esi+8]
- 掩膜选择器从 +0x270 变成 +0x6E0
- D3DRS：STENCILPASS=0x37、STENCILZFAIL=0x36、STENCILFUNC=0x38、STENCILREF=0x39
- 那个 Stencil 值不是形参，是调用者的栈槽（函数只有 1 个形参，ret 4）
## 3. 定父层 opa 计不计入：改数据（推荐）

判据干净的原因：bm=21 是 REVSUBTRACT，减的是固定量 T 乘 alpha_eff，与面板自身亮度无关。

做法：把 pm_main.json 里 MSGWIN/normal 的 meswin 层 opa 从 128 改成 255（show 状态里同一层也改）。

判读：环的变暗量翻倍，说明父层 opa 计入（环=0.5）；不变，说明不计入（环=1.0）。

只往大改：128 改 64 会让 mask alpha 掉到 0.663*64/255=0.166，小于 0.25，模板 ALPHAREF=0x40 失效、环整片消失。

重打包用现成的 work/merge_full/_mkvar.py（改 JSON 再 PsBuild -p ems -v 3）。

这条必须用引擎跑才有意义（游戏里或 FreeMoteViewer 里）；改我们自己的 Android 渲染器只能验证我们自己的实现。

## 4. FreeMoteViewer 路线（引擎真值，不需要游戏框架）

环是纯动线数据（MSGWIN/normal 加两个 children），只要有宿主把这一状态播起来就能看引擎怎么画：

- 查看器：<工作区>/pack/FreeMoteViewer.exe
- 数据：<工作区>/work/_archive/probes/_e0/info/motion/pm_main.psb.m（4,263,216 B）

注意 pm_main.psb 在同目录是个文件夹（PsbDecompile 的输出），二进制是 .psb.m。
本机试启动过一次没起来（进程不存在），需确认是否缺 .NET Framework 或参数格式。

## 5. 参考

- [04-ring.md](04-ring.md)：A–J 全部原始证据（反汇编、特征码、未定位项）
- docs/下一阶段施工计划.md 第五十八到六十节：已落地与已撤回的改动
