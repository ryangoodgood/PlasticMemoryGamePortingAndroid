# third_party/eluna —— eluna 源码副本（仅 crates/eluna）

> 用途：让 Android/eluna-jni 的交叉编译**可复现**（不依赖开发者机器上的 D:\dev\eluna）。

## 来源

| 项 | 值 |
|---|---|
| 上游 | xmoezzz/eluna（Rust，E-mote/PSB 逆向实现） |
| 取得方式 | **GitHub 直连被 reset** ⇒ 走 gh-proxy.com 下 tarball（codeload.github.com/xmoezzz/eluna/tar.gz/refs/heads/main），2026-10-29 |
| 版本 | 无 git 元数据（tarball），包版本 eluna_rs 0.1.0 |
| 复制范围 | **只有 crates/eluna**（eluna_player 是 winit/wgpu 预览器，Android 用不到；psb_extract 是 CLI 工具，暂不纳入） |
| 大小 | 约 654 KB（源码） |

## 许可

- Cargo.toml 声明 **MPL-2.0**；**上游仓库里没有 LICENSE 文件**（[eluna审计报告](../../../../docs/历史/审计与巡检.md) 已记这条风险）。
- 因此这里只做「保留声明 + 记录来源」：不改作者信息、不声称原创；若上游补 LICENSE，直接放进来即可。
- 本项目对它的修改见下一节，全部以补丁形式留档（不藏改动）。

## 本副本相对上游的改动

只有 1 个补丁：**Android/patches/eluna-psb-size0-array.patch** —— 让数组的长度/元素类型码允许 **0 字节**（0x0C）。

原因：本作（E-mote 3.8 / PSB v3）的模型里有 `0d 00 0c` 这种数组头，上游把范围写成 0x0D..0x14，遇到它会报 InvalidArrayType(12)，
导致**全部** PSB 解析失败（实测 5 个）。细节与复现见 [E0_基线](../../../../docs/历史/E体系与早期方案.md) §6.2。

## 怎么用

    Android/third_party/eluna/crates/eluna/   ← 被 Android/eluna-jni 以 path 依赖引用

升级上游时：重新取 tarball 覆盖本目录 → 重新打上面的补丁 → 跑 Android/eluna-jni 的 cargo ndk 构建与设备验证
（判据见 [E-mote路线定案与E0](../../../../docs/历史/E体系与早期方案.md) §7.3）。

## 第二个补丁（2026-10-30）

**Android/patches/eluna-base-object.patch** —— 基对象选择改成按「对象是否真有非空 motion」判定。
原因：本作把身体/头/脸拆成不同 PSB，头与脸的对象名是 head_parts / face_parts，
而它们的 metadata.base.chara 还写着模板值 all_parts（空 motion），上游因此拿到 0 条 motion，
画不出头。细节与实测见 [docs/E2_软件光栅与拼装.md](../../../../docs/历史/E体系与早期方案.md) §三。

（补丁 1 = eluna-psb-size0-array.patch，见上。）

## 第三个改动（2026-10-31，调试用，未提交上游）

两处都**只在设置环境变量时生效**，正式包行为不变：

| 环境变量 | 位置 | 作用 |
|---|---|---|
| `E0_MESHDBG` + `E0_MESHDBG_PATH` | `src/emote.rs`（`travel_layer_at` 的 mesh 传播处） | 打印每层的「自身 patch / 累积 patch」第 3 行 4 个 x 与 domain，用来查 mesh 链到底怎么叠 |
| `E0_MESH_NEAREST` | 同上 | 子层只继承**最近**一层 mesh（覆盖而非 `combined_with` 累加） |

发现（[skinship渲染现状](../../../../docs/历史/skinship.md) §四）：身体 `■腕LA` 的链上有两层各自 +0.28 的位移（`act_sp` 与 `ARM_L`），
按 `dst += src - identity` 累加后变成 +0.644（≈0.64×151 px 横移），袖子被压没；改用 NEAREST 后身体与关掉 mesh 几乎一致，
说明**累加把同一处形变算了两遍**。头部链的累积量都很小（|x|≤0.2），所以累加在头上看不出问题。
结论：身体网格仍默认关；NEAREST 留作对照开关，等拿到引擎真值再定。
## 第四个改动（2026-10-31，只加字段，默认行为不变）

- `MeshChainEntry` 由 `pub(crate)` 改 `pub`（字段也 pub），并在 `lib.rs` 导出。
- `EmoteStaticSprite` 新增 `pub mesh_chain: Vec<MeshChainEntry>`：`build_sprite` 里取 `ctx.mesh_chain`，
  即祖先链上**未折叠**的 (patch, 该层世界矩阵) 条目。渲染器据此可做引擎式的世界空间逐层 warp。
- 实测结论（渲染器侧 `E0_MESH_CHAIN=1`）：这些 patch 近似平移，逐层 warp ≈ 位移相加，
  手臂仍外翻 ⇒ 问题不在「怎么叠」，而在「哪些层该叠到 sprite 四边形上」，见
  [skinship渲染现状](../../../../docs/历史/skinship.md) §四之二。
## 第五个改动（2026-10-31，**行为修复**）：icon-pivot 少加半个宽高

`emote.rs` 的 `build_sprite()` 里，`meshTransform == 0` 分支原本是

```rust
let center_x = ox - icon.origin_x;
```

icon 的 `(origin_x, origin_y)` 是 **pivot**（图标里那个像素对齐到层坐标），四边形中心应为
`ox - origin_x + width*0.5`。原来少了 `+w/2`，整块往左上偏半个尺寸。

本作 head 45 + body 29 + diff 2 个 sprite 里**只有 2 个命中该分支**：左眼白 `shirome(0074)` 与 `目影L`，
恰好造成「左眼白比左虹膜偏 (-19,-10) → 开遮罩后虹膜被裁成一条缝」。修好后两眼同心，
与官方驱动（FreeMoteViewer）一致。细节见 [skinship渲染现状](../../../../docs/历史/skinship.md) §四之五。