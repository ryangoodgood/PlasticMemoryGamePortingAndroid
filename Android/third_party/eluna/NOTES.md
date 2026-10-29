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

- Cargo.toml 声明 **MPL-2.0**；**上游仓库里没有 LICENSE 文件**（[eluna审计报告](../../../docs/eluna审计报告.md) 已记这条风险）。
- 因此这里只做「保留声明 + 记录来源」：不改作者信息、不声称原创；若上游补 LICENSE，直接放进来即可。
- 本项目对它的修改见下一节，全部以补丁形式留档（不藏改动）。

## 本副本相对上游的改动

只有 1 个补丁：**Android/patches/eluna-psb-size0-array.patch** —— 让数组的长度/元素类型码允许 **0 字节**（0x0C）。

原因：本作（E-mote 3.8 / PSB v3）的模型里有 `0d 00 0c` 这种数组头，上游把范围写成 0x0D..0x14，遇到它会报 InvalidArrayType(12)，
导致**全部** PSB 解析失败（实测 5 个）。细节与复现见 [E0_基线](../../../docs/E0_基线.md) §6.2。

## 怎么用

    Android/third_party/eluna/crates/eluna/   ← 被 Android/eluna-jni 以 path 依赖引用

升级上游时：重新取 tarball 覆盖本目录 → 重新打上面的补丁 → 跑 Android/eluna-jni 的 cargo ndk 构建与设备验证
（判据见 [E-mote路线定案与E0](../../../docs/E-mote路线定案与E0.md) §7.3）。

## 第二个补丁（2026-10-30）

**Android/patches/eluna-base-object.patch** —— 基对象选择改成按「对象是否真有非空 motion」判定。
原因：本作把身体/头/脸拆成不同 PSB，头与脸的对象名是 head_parts / face_parts，
而它们的 metadata.base.chara 还写着模板值 all_parts（空 motion），上游因此拿到 0 条 motion，
画不出头。细节与实测见 [docs/E2_软件光栅与拼装.md](../../../docs/E2_软件光栅与拼装.md) §三。

（补丁 1 = eluna-psb-size0-array.patch，见上。）
