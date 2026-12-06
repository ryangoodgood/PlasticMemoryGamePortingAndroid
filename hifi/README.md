# 小屋（アイラの部屋）网页版 · 可行性验证

> 结论：**可行**。这套页面本来就是标准 Web 页面（E-mote 3.9 WebGL），Android 端只是用 WebView 加载它、
> 再用原生补了「语音解码 / 台词气泡 / 换装 UI」。抽成 .html 不需要改页面本体，只需要补一个静态站点 + 一层薄壳。

## 目录

```
hifi/
├── index.html   # 外壳：iframe 载入角色页 + 右侧控制面板（15 套换装、反应、气泡）
├── serve.js     # 本地静态服务器（必须走 http，不能 file://）
├── webgl/       # → 软链接到 transplant/Android/assets_eluna/webgl（同一份资源，不占双份空间）
└── README.md    # 本文件
```

## 怎么跑

```powershell
cd <工作区>
node hifi\serve.js 8080
# 浏览器打开 http://127.0.0.1:8080/
```

- **必须用 HTTP**：页面用 `fetch/XHR` 加载 `.psb`、`.json`，`file://` 下会被同源策略拦掉。
- 直接看角色页：<http://127.0.0.1:8080/webgl/index.html?s=0.36&dx=0&dy=-70&tier=0>

## 为什么能直接跑（依据）

| 检查项 | 结果 |
|---|---|
| 页面引用的资源路径 | 全部**相对路径**（`driver/`、`data/`），没有 `appassets.local` 之类绝对地址 |
| 引擎 | `driver/FreeMoteDriver.js`(1.2 MB) + `driver/emoteplayer.js`(39 KB) 纯 JS，**没有独立 .wasm 文件** |
| 数据 | `webgl/data/ems4/*.psb`（15 套衣服 × body/head/diff = 46 个文件，**259 MB**）+ `isla_timeline.json`/`hit_zones.json` 等小文件 |
| 页面 API | 页面自己定义 `window.__native`（给原生调）、`window.__dyn`（换装/拖动/相机/气泡），**不依赖原生注入对象** |
| 实测 | 本地起 `serve.js` 后 `/`、`/webgl/index.html`、`driver/*.js`、`data/*.psb` 全部 200；页面 DOM 可直接加载 |

## 和 Android 版的差距（网页版**暂时没有**的）

1. **语音**：Android 端用原生解码 `.at9`（`libatrac9dec`）+ AudioTrack 播放；网页版要自己解 at9 或预转 mp3/ogg。
2. **台词气泡文字**：文字内容由原生按剧本选词后 `__dyn.fuki(text)` 喂进来；网页版没有剧本驱动，气泡是空的。
3. **换装 UI / 好感度档位**：原生 UI 调用 `__dyn.changeSuit(code)` / `__dyn.setTier(n)`；网页版用右侧面板代替。
4. **画面合成**：Android 版是「GL 背景 + 透明 WebView 角色 + overlay」，网页版只有 WebView 这一层，所以背景是透明的（外壳里用深色底）。

## 体积与裁剪

- 全量：约 **261 MB**（其中 `ems4/` 259 MB）。
- 只想看一套衣服：保留 `data/ems4/{driver_ems,ab_body_ems,ab_head_ems,ab_diff_ems}.psb`（约 18 MB）+ `data/` 下的小文件，能跑到 ~20 MB。
- 发布成静态站：把 `transplant/Android/assets_eluna/webgl/` **实体复制**到 `hifi/webgl/`（现在是 junction，不加进 git），然后任意静态服务器/对象存储即可。

## 如果要做成"正式网页版"

1. 语音：批量把 `voice/` 下的 `.at9` 转成 `.ogg/.mp3`（一次性脚本），页面里用 `<audio>` 播；
2. 台词：把 `pm_skinship` 的台词表导成 JSON，写一个和 Android 端一样的选词/定时器逻辑；
3. 换装 UI：把右侧面板做成和游戏内一致的样式；
4. 触摸：`__native.touch(x,y)` 已经暴露，鼠标事件转过去即可（外壳里没接，避免和 iframe 手势冲突）。

## 正式版能力（2026-12-06 追加）

### 台词 + 语音（已接入）

- `dialog.js`：从 Android 端移植的选词/播放逻辑
  - 台词表 `data/skinship_text.json`（bad/normal/good × hit_head/hit_arm_l/... ，共 **99 条语音**）
  - 口型 `data/skinship_mouth.json` → 传给页面 `__dyn.fuki(text, ms, mouth, vfrm, charMs)`
  - 命中 `data/hit_zones.json`（模型空间 `[l,t,r,b]`，8 个部位，按 `order` 先命中先算）
  - 语音 `audio/<id>.wav`（**注意：workspace 里的 `.at9.wav` 其实是标准 16-bit PCM WAV**，
    RIFF/fmt=1/48000Hz/mono，**不需要解码**，直接 `<audio>` 播）
- 交互：点角色不同部位触发不同台词；右侧面板可切 bad/normal/good 档位、开/关自动说话。
- 语音/数据是**生成物**（`work/_web_assets.js` 从 `transplant/Android/assets` 和 `voice/` 拷出来），
  已在 `.gitignore` 里忽略，换机器要重跑一次。

### 单文件 .html（已支持）

```powershell
node hifi/build_single.js                        # 默认：suit=af（最小一套）+ 内嵌 12 条语音 → 28 MB
node hifi/build_single.js --suit=ab --voices=all # 全套 15 套里选一套 + 99 条语音（约 60 MB）
node hifi/build_single.js --voices=none          # 只内嵌模型，无语音（约 22 MB）
```

产物 `hifi/skinship_single.html`：**模型/数据/语音全部 base64 内嵌**，运行时用 Blob URL 喂给引擎的
XHR/fetch，因此**双击本地文件（file://）也能跑**，不依赖服务器。

- 已验证：7 个 script 块语法全过、**0 个外部引用**、体积 28.1 MB；
- 未验证：浏览器实际渲染（本机无浏览器自动化环境）。
- 体积构成：一套模型 ≈ 15 MB（driver 0.43 + body 5.5 + head 8.6 + diff 0.47，取最小一套 af）、
  语音 12 条 ≈ 4.9 MB。

### 真机实测（2026-12-06，vivo V2548A / Android 16 / vivo 浏览器）

| 方式 | 结果 |
|---|---|
| HTTP（PC 起服务 + `adb reverse tcp:8080 tcp:8080`） | ✅ 角色渲染 + 自动台词气泡正常（"艾露那种的，体型比较好吗？…真的吗？"） |
| **`file://` 直接打开单文件**（推送到 `/sdcard/Download/skinship_single.html`） | ✅ **同样渲染 + 台词气泡正常**（"嗯？肚子饿了吗？那，出去买点吃的吧"）⇒ 真的"单个 .html 双击就能看" |

- 竖屏下气泡会盖住角色（页面是按 16:9 设计的）⇒ **建议横屏**打开。
- 语音受浏览器**自动播放策略**限制：首次需要点一下页面（任意触摸）解锁音频；之后 `<audio>` 才能播。
- 单文件再生成：`node hifi/build_single.js --suit=af --voices=12`（当前产物 28.1 MB，7 段 script 语法全过、0 外部引用）。

## 2026-12-06 追加：15 套内嵌 + 换装选择器 + 竖屏取景（EX571）

### 15 套衣服内嵌 —— 可以，26 MB

```powershell
node hifi/build_single.js                                  # 15 套 + 99 条语音 → 26.0 MB
node hifi/build_single.js --suits=aa --voices=12 --voice-rate=8000 --out=skinship_phone.html   # 手机轻量版 3.9 MB
```

为什么能这么小：PSB 里是**未压缩像素**，gzip 后只剩 5~12%（15 套原始 259.4 MB → gzip 13.5 MB）；
语音在打包时按整数倍**降采样到 8kHz**（38 MB → 6.3 MB → gzip 4.9 MB），运行时用 `DecompressionStream('gzip')` 解压成 Blob URL 喂给引擎。

| 产物 | 内容 | 大小 | 用途 |
|---|---|---|---|
| `hifi/skinship_single.html` | **15 套 + 99 语音** | 26.0 MB | HTTP / 电脑浏览器 |
| `hifi/skinship_phone.html` | 1 套 + 12 语音 | 3.9 MB | 手机 `file://` 双击 |

### ⚠️ 手机浏览器的 file:// 限制（实测 vivo V2548A / vivo 浏览器）

| 文件大小 | file:// 打开 |
|---|---|
| 3.9 MB / 5.4 MB | ✅ 正常 |
| 10.9 MB / 12 MB / 19.5 MB / 26 MB | ❌ 「文件太大，无法打开！」 |

⇒ 手机上想"双击就看 15 套"做不到（浏览器限制，不是我们的问题）；**手机用轻量版或 HTTP**，
电脑浏览器直接打开 26 MB 单文件没问题。

### 换装选择器（已做，真机可见）

左下角/左上角「换装（15 套）」→ 弹窗 15 格（1. 私服 aa … 15. ドレス an）+ 好感度档位 bad/normal/good。
未内嵌的套数会置灰并标注「未内嵌」。

### 竖屏 / 横屏取景（自动判断）

| 方向 | s | dy |
|---|---|---|
| 竖屏（手机默认） | 0.95 | 110 |
| 横屏 | 0.72 | 205 |

气泡 CSS 覆盖：`font-size:clamp(15px,4.0vmin,24px)`、`max-width:min(320px,78vw)`（比原来小一圈）。

### 已知问题（待修）

1. **点选换装后衣服没真正换**：页面 `__dyn.changeSuit(code)` 在网页环境里没生效（Android 端可用），需查它请求的资源名/前置条件；
2. 语音首次要**点一下页面**解锁（浏览器自动播放策略）；
3. 手机浏览器 file:// 大文件限制（见上表）。

## 2026-12-06 追加：语音音质提升（EX572）

上一版把语音降到 **8 kHz** 确实糊了。现在按用途分三档，默认 **24 kHz**：

| 产物 | 语音 | 单文件 | 用途 |
|---|---|---|---|
| `hifi/skinship_hifi.html` | **48 kHz 原始 PCM**（无损） | **58.4 MB** | 电脑/局域网，音质与原版一致 |
| `hifi/skinship_single.html` | **24 kHz**（带宽 12 kHz） | **38.7 MB** | 默认推荐；HTTP / 电脑 |
| `hifi/skinship_phone.html` | 16 kHz，8 条 | **4.3 MB** | 手机 `file://` 双击（浏览器限 <≈6 MB） |

```powershell
node hifi/build_single.js                          # 24k 默认（38.7 MB）
node hifi/build_single.js --voice-rate=48000 --out=skinship_hifi.html   # 48k 无损（58.4 MB）
node hifi/build_single.js --suits=aa --voices=8 --voice-rate=16000 --out=skinship_phone.html  # 手机版
```

降采样也改进了：从"直接抽点"改成**居中窗（2×factor）求均值**的低通，混叠更少、齿音更干净。
已校验内嵌 WAV 头：main=24000 Hz、light=16000 Hz、hifi=48000 Hz。

> 另：workspace 里 `voice/*.at9.wav` 本来就是 48 kHz/16-bit PCM，所以 48k 档就是**原音**，没有任何二次编码损失。
