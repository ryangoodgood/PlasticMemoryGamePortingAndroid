# 小屋（アイラの部屋）网页版 · 可行性验证

> 结论：**可行**。这套页面本来就是标准 Web 页面（E-mote 3.9 WebGL），Android 端只是用 WebView 加载它、
> 再用原生补了「语音解码 / 台词气泡 / 换装 UI」。抽成 .html 不需要改页面本体，只需要补一个静态站点 + 一层薄壳。

## 目录

```
web/
├── index.html   # 外壳：iframe 载入角色页 + 右侧控制面板（15 套换装、反应、气泡）
├── serve.js     # 本地静态服务器（必须走 http，不能 file://）
├── webgl/       # → 软链接到 transplant/Android/assets_eluna/webgl（同一份资源，不占双份空间）
└── README.md    # 本文件
```

## 怎么跑

```powershell
cd <工作区>
node web\serve.js 8080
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
- 发布成静态站：把 `transplant/Android/assets_eluna/webgl/` **实体复制**到 `web/webgl/`（现在是 junction，不加进 git），然后任意静态服务器/对象存储即可。

## 如果要做成"正式网页版"

1. 语音：批量把 `voice/` 下的 `.at9` 转成 `.ogg/.mp3`（一次性脚本），页面里用 `<audio>` 播；
2. 台词：把 `pm_skinship` 的台词表导成 JSON，写一个和 Android 端一样的选词/定时器逻辑；
3. 换装 UI：把右侧面板做成和游戏内一致的样式；
4. 触摸：`__native.touch(x,y)` 已经暴露，鼠标事件转过去即可（外壳里没接，避免和 iframe 手势冲突）。
