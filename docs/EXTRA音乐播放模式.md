# EXTRA MUSIC 播放模式（PC 4 态 / 手机三图标）

> 2026-10-28　EX60。对应代码：`StageRenderer` 的 `musicRepeat / extraMusicRepeatSet / extraMusicAutoNext / musicRepeatRects / extraHit`，
> `MainActivity` 的 `scheduleExtraMusicEnd / onExtraMusicEnd / musicRepeat` 分支。
> 数据：`assets/config/musicdata.json`（由 `GUI/资源/config/musicdata.psb.m.json` 复制）。

## 一、PC 的 4 个状态

`override.nut:4424 MyMusicModeFunction.MainLoop()`：

```squirrel
case 2048:                       // motionpanel.nut:1056 Y = 2048
    this.changeMusicRepeat();
    if (this.isMusicPlaying()) this.setPlayingIcon();
```

`changeMusicRepeat()`（override.nut:4678）：

```squirrel
this.musicRepeat = (this.musicRepeat + 1) % 4;
_panel.setVariable("repeat", this.musicRepeat);
```

| 值 | 含义 | 面板 |
|---|---|---|
| 0 | 不循环（播完停） | cursor 无选中 |
| 1 | 全部循环 | REPEAT ALL |
| 2 | 单曲循环 | REPEAT |
| 3 | 随机 | RANDOM |

- 初值 0（system.nut:1348），第一次按 Y 才到 1；PC 每次进 MUSIC 都是新 `MyMusicModeFunction`，所以重进又回 0。
- 切换模式**不重启当前曲**：override 的 `_updateMusicRepeat()` 是空实现（:4674），只影响“这首播完时”。
- 播完判据是 `m_loop_count`（每首帧数，来自 `musicdata.psb`），不是 AudioTrack 回调；
  `MainLoop` 每帧减 `System.getPassedFrame()`，到 0 后：
  - 模式 2：重置 `m_loop_count`，继续同一首；
  - 其它：`stopSound()`。
- `stopSound()/onStopSound()`（:4687 / :4727）：
  - 0 → `cleanUpIcon()`，停；
  - 1 → `nextMusic()`（下一首未锁曲，绕回）；
  - 2 → `stopMusic(); startMusic()`（同一首）；
  - 3 → `randomMusic()`（随机未锁曲，避开当前）。
- `nextMusic/randomMusic` 都跳过未解锁曲（`isMusicOpen`）；可播曲 < 2 时退化成重播当前。

## 二、Android 的做法（EX60）

### 状态与三图标

- `StageRenderer.musicRepeat` 0..3；`drawScreen` 把它传给 `pm_extra_music` 的 `repeat` 参数
  （以前写死 1，所以永远显示 REPEAT ALL）。
- 进 MUSIC 页时重置 0（照 PC 新建对象）。
- 三个图标（`repeat` 对象里的 base1/base2/base3，图标 0004/0006/0008）**分别可选 1/2/3**；
  **点当前已选中的图标 → 0（不循环）**，这样 3 个图标也能到第 4 态。
- 命中矩形不是手写坐标：`musicRepeatRects()` 用 `MotionDoc.parts("music","normal",…)` 取实际画出来的
  0004/0006/0008 部件中心与尺寸，各边再扩 10px（用户要求“范围大一点”）。

### 音频行为

- `assets/config/musicdata.json` = PC 的 52 个循环帧数（9817, 7481, …）。
- 点一首曲起播后 `scheduleExtraMusicEnd(index)`：`frames * 1000 / 60` 毫秒后触发 `onExtraMusicEnd`。
- 到点按当前模式：
  - 0：`extraMusicStop()` + `AudioPlayer.stopBgm(200)`；
  - 2：重新排一次同样的 timer（AudioTrack 本身在 loop，单曲不断）；
  - 1/3：`extraMusicAutoNext(random)` 选下一首未锁曲（并滚到该行），`stopBgm(200)` 后解码/播放新曲，再排 timer。
- 切模式只改状态和图标，**不立刻切歌**；到点才按新模式（与 PC 一致）。
- 离开 MUSIC 页/收起/再点当前曲停止时取消 timer。

## 三、EX61 模拟器实测

- **已实测**（默认 AVD `Medium_Phone_API_37.0`，2400×1080）：
  - 点左/中/右三个图标分别得到 1/2/3；点当前图标回 0；截图见 `_ex53/music2.png`、`music3.png`、`music4.png`。
  - 日志：`music repeat rects: (256,29 139x33) | (385,29 102x33) | (475,29 111x33)`，
    `extra tap 288,41 → music-repeat:1`，`music repeat: tap icon=1 0 → 1`。
  - 点第一首后 `bgm start`、`music repeat: timer idx=0 163616ms mode=0`。
- **修的关键**：repeat 命中必须排在左侧四行 `tab:N` **之前**。以前排在后面，repeat 图标和左侧标签条命中区重叠，点击先被 `tab` 吃掉，所以“完全点不到”。EX61 把这段提前，并在每次命中时打 `music repeat rects`。
- **没验到的**：163 s 的到点自动接播（1/3）没有真的等完；模式 0/2 的分支只按代码走。
- 定时用 PC 的帧数；实际 BGM 解码长度与 PC 帧数不完全一致时，以 PC 帧数为准。
- 模式 1/3 换曲是 `stopBgm(200)` + 解码，会有淡出/解码间隙；PC 同步换，不完全无缝。

## 四、怎么验

```bash
adb shell am start -n com.plamemo.player/.MainActivity --ei extra 1
# 点 MUSIC → 点顶部三个 repeat 图标
adb logcat -s Plamemo | findstr "music repeat"
```

期望日志：
```
extra: music repeat = 1（0=off 1=all 2=single 3=random）
music repeat: tap icon=2 1 → 2
music repeat: timer idx=12 124683ms mode=2
music repeat: 到点 → 2 单曲循环（AudioTrack 本身在 loop）
```
