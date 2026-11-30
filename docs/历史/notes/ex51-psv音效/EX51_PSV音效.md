# EX51 · EXTRA 三音效换成 PSV 原始音源（HE-VAG，不是 ATRAC9）

结论先说：**PSV 的 `syssearc` 里存的不是 ATRAC9，是 VAGp / HE-VAG ADPCM**。
所以"拼 RIFF/AT9 头再喂 Atrac9.decode"这条路走不通（也不该走）——ATRAC9 的头拼上去，
libavcodec 会在第一帧就报错。真实链路是：PSB 里的 VAGp 裸 ADPCM → HE-VAG 解码 → PCM16 WAV。

## 1. 数据链路（每一层都实测过）

```
transplant/Android/psv/sound_body.bin                                 102,474,571 B（PSV 的 sound 大包）
  └ sound_info.psb.m.json: "syssearc": [102436287, 37936]   ← 一整段 PSB 容器（PSB\0, ver=2, hdr=40）
      └ PSB 里 4 条 VAGp（HE-VAG ADPCM）：PMSE_Z003_Cursor / PMSE_Z002_Cancel / PMSE_Z001_OK / PMSE_Z006_okigae
          · 每条 = 0x30 字节头（"VAGp"、0x04 版本 0x00020001、+0x0C 数据字节数、+0x10 采样率、+0x20 名字[16]）
          · 数据从 +0x30 起：16 B / 帧，1 头字节（shift/index/flag）+ 14 B（28 个 4 bit 码）→ 28 样本/帧
```

四个条目首尾严格相接（最后一个条目末尾正好等于 37936），没有对齐填充。
PSB 的 7 个 chunk 偏移：offsets=40 / names=658 / strings=668 / chunk_offsets=824 / chunk_lengths=835 /
entries=848 / extra=436；strings 里还有 `./data/sysse/PMSE_Z00x.wav`、`sound_archive`、`vita`（平台自证）。

## 2. 参数表（光标 / 确认 / 取消 + 未用的 okigae）

| 输出名 | PSV 条目 | sound_body 绝对偏移 | VAG 数据偏移 | 数据字节 | 帧数 | 样本数 | 采样率 | 声道 | 时长 | 峰值 | RMS |
|---|---|---|---|---|---|---|---|---|---|---|---|
| cursor.wav | PMSE_Z003_Cursor | 102437135 | 102437183 | 1392 | 87 | 2436 | 48000 | 1 | 50.75 ms | 5701 (−15.2 dBFS) | 2354 (−22.9 dBFS) |
| ok.wav | PMSE_Z001_OK | 102442095 | 102442143 | 10384 | 649 | 18172 | 48000 | 1 | 378.58 ms | 9177 (−11.1 dBFS) | 1397 (−27.4 dBFS) |
| cancel.wav | PMSE_Z002_Cancel | 102438575 | 102438623 | 3472 | 217 | 6076 | 48000 | 1 | 126.58 ms | 8896 (−11.3 dBFS) | 1913 (−24.7 dBFS) |
| （未使用） | PMSE_Z006_okigae | 102452527 | 102452575 | 21648 | 1353 | 37884 | 48000 | 1 | 789.25 ms | 16002 (−6.2 dBFS) | 2804 (−21.4 dBFS） |

每条的头字节统计：index 全部 ≤127（0 次越界）、shift 全部 ≤12、flag 只在最后两帧出现 1（loop start）
和 7（loop end）各一次 ⇒ **单声道**（立体声交错会看到两组 flag），且是"整段放完不循环"的样本。

## 3. 解码方法（HE-VAG）

逐样本移植 vgmstream `src/coding/psv_decoder.c` 的 `decode_hevag()`：

```
index = ((frame[0] >> 4) & 0xF) | (frame[1] & 0xF0)     # 7 bit → 128 行系数表
shift = frame[0] & 0xF
flag  = frame[1] & 0xF                                  # >=7 的帧整帧输出 0（尾帧）
code  = signed4(nibble) << 12 >> shift                  # 偶数样本取低 nibble
sample = code + h1*c0 + h2*c1 + h3*c2 + h4*c3           # 4 阶历史，系数为浮点
out   = clamp16(sample); h4..h1 <<= 1; h1 = sample      # 历史保存**未截断**值
```

系数表 128×4 由 vgmstream 原文件抓下（`_ex51/hevag_coefs.json`）。

## 4. pm_bgm048 回归（ATRAC9 那条链路本身是对的，只是不适用于 syssearc）

BGM 条目在 PSB 里**已经是完整的 RIFF/WAVE + ATRAC9**，PSB 头固定 540 B：

| 条目 | entry[off,+len] | RIFF 偏移 | fmt | 声道/采样率 | blockAlign | extradata(12B) | data | 帧数 | 时长 |
|---|---|---|---|---|---|---|---|---|---|
| pm_bgm001 | [7426590,+2455108] | 540 | 0xFFFE | 2 / 48000 | 320 | `01000000fe7409f000000000` | 2454400 | 7670 | 163.63 s |
| pm_bgm048 | [95448858,+1701188] | 540 | 0xFFFE | 2 / 48000 | 320 | 同上 | 1700480 | 5314 | 113.37 s |
| pm_bgm050 | [99839078,+2595200] | 540 | 0xFFFE | 2 / 48000 | 320 | 同上 | 2594560 | 8108 | 172.97 s |

- 三个条目都满足 `540 + (RIFF size + 8) == entry 长度`（pm_bgm048：540 + 1700648 = 1701188 ✓）。
- pm_bgm001 的 `riff_total = 2454568` 与真机日志 `decoded pm_bgm001 riff@540 bytes=2454568 pcm=15708160`
  **逐字节对上** ⇒ 抽出/封装规则正确，不是只为这三个凑的。
- "封装"这一步对 BGM 是恒等操作（已经带 RIFF 头）；本机没有 ffmpeg/adb（native 库只有 arm/arm64），
  所以重现解码只能靠上面这条真机日志 + 结构校验，没在 PC 上跑 libavcodec。

## 5. 与 PC（XWMA/WMA v2）版的对比

PC 侧真源：`GUI/资源/sound/syssearc-resources/{cursor,ok,cancel}.xwma.xwma`，全部 **WMA v2，
44.1 kHz 单声道，48 kbps CBR，blockAlign 2230 B（≈371.7 ms/块）**。

| 音 | PC 数据字节 / 块数 | PSV 时长 → 需要的块数 | 结论 |
|---|---|---|---|
| cursor | 2230 / 1 块 | 50.75 ms → 305 B → 1 块 | ✓ |
| cancel | 2230 / 1 块 | 126.58 ms → 760 B → 1 块 | ✓ |
| ok | 4460 / 2 块 | 378.58 ms → 2272 B → **2 块** | ✓ |
| (curtain/okigae) | 6690 / 3 块 | 789.25 ms → 4736 B → **3 块** | ✓ |

四条全部对上 ⇒ 解出来的时长可信（同时反证 48 kHz / 单声道 / 28 样本每帧没搞错）。
音质层面：PSV 是 48 kHz HE-VAG 有损（约 4 bit/样本 ≈ 192 kbps 等效），PC 是 44.1 kHz WMA 48 kbps；
PSV 版频谱上限更高、噪声底更低，且**不用转码**（直接解 PCM），比走 WMA 转一遍更接近原始。
旧的三个 wav 其实是 `work/gen_sysse_wav.js` 用正弦**合成**的占位（不是 PC WMA 转出来的），
长度/音色都与真源无关，已全部覆盖。

## 6. 落盘

- 覆盖：`transplant/Android/src/app/src/main/assets/sound/sysse/{cursor,ok,cancel}.wav`
  （48 kHz / 16 bit / 单声道 / fmt=1，MainActivity.loadSysSeWav 只认这个）
- 原始样本：`transplant/Android/assets/sound/sysse/{cursor,ok,cancel}.vag`（VAGp 头 + 数据，逐字节原样）
  ＋ `psv_sysse.json`（偏移/帧数/时长/峰值，供以后运行时解码）
- 复现脚本：`_ex51/psv_sysse2wav.py`（可重跑，幂等）；试听：`_ex51/preview_*.wav`
- Kotlin：**只改了注释**（MainActivity.kt 那段说"PSV 是裸 AT9"的话是错的）；
  `build.gradle.kts` 的 noCompress 加了 `"vag"`。UI 逻辑/播放通道（AudioPlayer.playSe）零改动。
