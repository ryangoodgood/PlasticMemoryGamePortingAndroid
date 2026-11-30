# 用 Android Studio 打开这一层（`Android/src`）

> 这个目录**就是** Gradle 工程根（`settings.gradle.kts` / `gradlew` / `app/` 都在这）。
> **不要**打开上一层 `Android/`，更不要打开工作区根 —— 那两处都没有 Gradle 工程，
> Android Studio 只能当普通文件夹看，Run / 模拟器按钮是灰的。

## 三步跑起来

1. Android Studio → **File → Open** → 选 `<工作区>\Android\src`（就是本目录）。
2. 首次会自动 Gradle Sync（JDK 用 Studio 自带的 JBR，工程里 `misc.xml` 已写 `jbr-25`）。
3. 右上角运行配置选 **app** → 设备选你的模拟器（Rabbit 1 / Medium_Phone_API_37.0）→ **Run**。

命令行等价：

```bat
cd /d <工作区>\Android\src
.\gradlew.bat :app:assembleDebug --offline
:: 产物 app\build\outputs\apk\debug\app-debug.apk
```

## 素材不在本目录里（这是有意的）

`app/build.gradle.kts` 用相对路径把外面两棵素材树并进 assets：

```kotlin
sourceSets["main"].assets.srcDirs("src/main/assets", "../../assets", "../../psv")
```

| 路径 | 内容 | 大小 |
|---|---|---|
| `Android/assets/` | `webp/` 图片 · `script/` 烘焙剧本 · `movie/` 影片 · 三个 `*_meta.json` | ~710 MB |
| `Android/psv/` | `voice_body.bin` + 索引（ATRAC9）· `sound_body.bin` + 索引 | ~430 MB |

所以：**动素材要回到 `Android/assets`、`Android/psv`**；本目录只放代码。
这也解释了为什么 APK 有 1.1 GB —— 影片 604 MB 原样打包。

## 改了剧本数据要重新烘焙

```bat
cd /d <工作区>
node Android\tools\bake_script.js    :: 716 场景 → Android/assets/script/*.json
node Android\tools\verify_bake.js    :: 缺图 / 音频索引 / 缺字 / 口型覆盖率，退出码非 0 即有硬错误
```

## 常见坑

| 现象 | 原因 |
|---|---|
| Run 按钮灰 | 打开的是 `Android/` 或工作区根 ⇒ 重开本目录 |
| 装完没声音 | 模拟器是 x86_64 而 APK 缺这个 ABI ⇒ `Android/tools/BUILD_ATRAC9.bat` 补 `cpp/ffmpeg/x86_64/lib` 后重打 |
| 路径含中文报错 | `gradle.properties` 里已有 `android.overridePathCheck=true`，别删 |
| 改了 `bake_script.js` 但画面没变 | 只改了烘焙器，没跑 `bake_script.js`；或没重新 Build APK |
| 改了代码但装上去还是旧行为 | ① 先看构建输出里有没有 `BUILD SUCCESSFUL`——**只看 tail 会漏掉 FAILED**；② 确认 APK 时间戳变了；③ 想知道某段代码有没有进包，解压 APK 后在**所有** `classes*.dex` 里搜字符串（项目代码常在 `classes3.dex`，不是 `classes.dex`） |
| `am start` 传场景没生效 | 热启动只把 intent 投给已有实例；用 `am start -S`，或依赖 `onNewIntent`。场景键里的 `\|` 会被 device shell 当管道 ⇒ 用 `--es scn pm01_07.txt --es lbl start` 分两段传 |
