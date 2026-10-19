# Android 资产清单与转码预算

> 2026-10-16。数据来源：`game/Plastic Memories/windata/` 原始包 + `GUI/资源/`（已解包）。

## 一、原始包（16 个文件 + movie）

| 包 | body | info | 说明 |
|---|---|---|---|
| config | 0.1 MB | 0.0 | 36 条配置表（含 skinship_*、schedule、moviemode、replaymode） |
| font | 22.3 MB | 0.0 | 位图字库（6 字号 × 10,788 字形） |
| image | **448.9 MB** | 0.1 | 背景/立绘/CG/差分 |
| motion | 23.5 MB | 0.0 | E-mote 模型 + UI 动效 |
| scenario | 3.7 MB | 0.0 | 183 个剧本 JSON |
| script | 0.5 MB | 0.0 | 41 个 Squirrel 脚本 |
| sound | 51.9 MB | 0.0 | BGM/SE（164 个 xWMA） |
| voice | **349.8 MB** | 0.2 | 语音（xWMA） |
| movie/ | **328.2 MB** | — | 19 个 MP4（H.264 + AAC） |
| **合计** | **≈ 1,229 MB** | | |

## 二、解包后（`GUI/资源/`，不含 voice 与 movie）

| 目录 | 文件数 | 体积 | 主要扩展名 |
|---|---|---|---|
| config | 36 | 0.2 MB | json |
| font | 26 | 38.9 MB | png:14 / json:12 |
| image | **3,255** | **462.0 MB** | json:2,170 / png:1,085 |
| motion | 294 | 153.7 MB | json:168 / png:126 |
| scenario | 366 | 75.8 MB | json |
| script | 41 | 1.9 MB | .nut 文本 |
| sound | 494 | 51.8 MB | json:330 / xwma:164 |
| **合计** | 4,512 | **784.3 MB** | |

> 注意：motion 解包后从 23.5 MB 涨到 153.7 MB（PSB 里是压缩纹理，导出成 PNG 后膨胀）。

## 三、目标格式与体积预算

| 资产 | 现状 | 目标 | 目标体积 | 手段 |
|---|---|---|---|---|
| image | 462.0 MB PNG | **WebP q80** | **120–180 MB** | 有损压缩；立绘差分可再用索引去重 |
| motion | 153.7 MB PNG | WebP q90 | 50–70 MB | E-mote 纹理对质量敏感，用高质量 |
| scenario | 75.8 MB JSON | **minify JSON / MessagePack** | 20–30 MB | 去掉缩进；或二进制化 |
| sound | 51.8 MB xWMA | **Opus 96–128 kbps** | 15–25 MB | 离线转码 |
| voice | 349.8 MB xWMA | **Opus 48–64 kbps 单声道** | **60–100 MB** | 语音为主，可用低码率 |
| movie | 328.2 MB MP4 | 原样 或 重编码 | 328 MB / 150–200 MB | 已经是 H.264+AAC，可直接播 |
| font | 38.9 MB | 原样（可裁未用字形） | 20–30 MB | 只保留剧本用到的字形 |
| **合计** | ≈ 1,460 MB | | **≈ 470–640 MB** | |

## 四、分发形态（关键）

| 项 | 结论 |
|---|---|
| APK 是否内置资源 | ❌ **绝不**。资源全部由用户自备 |
| APK 体积目标 | **< 30 MB**（只有代码 + UI + 空壳） |
| 资源导入方式 | SAF 让用户选自己的 `Plastic Memories` 目录；App 内就地解密解包 |
| 或：离线转换 | 提供 PC 端转换脚本，用户自己跑，产出 assets 目录再拷进手机 |
| 解密密钥 | **不内置**。让用户输入，或从用户自己的 exe 里读 |

## 五、转码流水线（PC 端，一次性）

```
windata/*_body.bin + *_info.psb.m
   │  FreeMote / eluna psb_extract（密钥用户自带）
   ▼
解包目录（json + png + xwma + mp4）
   │  image/motion png → WebP（质量 80/90）
   │  scenario json → minify
   │  sound/voice xwma → Opus（ffmpeg）
   ▼
assets/  （≈ 470–640 MB）
```

## 六、验收

- 随机抽 20 个条目，与 `GUI/资源/` 的原始 PNG 做 SSIM/肉眼比对；
- 语音抽 10 条，确认时长与波形一致、无爆音；
- 剧本 minify 后，`JSON.parse` 成功且字段数与原文一致；
- 总目录体积落在预算区间。
