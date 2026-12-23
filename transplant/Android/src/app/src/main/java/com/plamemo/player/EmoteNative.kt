package com.plamemo.player

/**
 * eluna 的 JNI 入口（`libeluna_jni.so`，源码在 `Android/eluna-jni`）。
 *
 * 只暴露两件事：
 *  - [parseModel]：解析一个 PSB，返回多行摘要（层数 / 帧 / mesh / 时间线 / 控制器 / 运行时状态）。
 *  - [abi]：返回 so 的架构与大栈大小，用来排查「装错架构」。
 *
 * ⚠ 解析固定在 **64 MB 栈**的线程上跑（Rust 侧 `on_big_stack`）。
 * 层树深度 29，默认 1 MB 栈会直接 overflow；Android 的 JNI 线程栈更小，
 * 所以不要在别处再调 eluna 的解析入口。
 */
object EmoteNative {
    private var loadError: String? = null
    private var loaded = false
    private var abiInfo: String? = null

    init {
        // 握手（审查项 5）：不只是 loadLibrary；立刻调一次 abi()，确认 so 的四个 external 入口
        // 都能解析、大栈标记符合预期。签名/ABI 漂移会在 init 这里变成 loaded=false，而不是首次解析时崩。
        loaded = try {
            System.loadLibrary("eluna_jni")
            val a = abi()
            // 硬校验：大栈 64MB + JNI 协议 2 + EMG 几何格式 2；任何一项不符就在 init 拒绝加载
            if (!a.contains("big_stack_mb=64") || !a.contains("proto=2") || !a.contains("emg=2"))
                throw IllegalStateException("unexpected abi: " + a)
            abiInfo = a
            AppLog.i("PMEmote", "eluna jni handshake: " + a)
            true
        } catch (t: Throwable) {
            loadError = t.toString()
            false
        }
    }

    /** 加载失败时的原因（成功则 null）。 */
    fun loadError(): String? = loadError

    fun isLoaded(): Boolean = loaded

    /** init 握手通过后的 abi 串（arch/os/big_stack_mb），加载失败为 null。 */
    fun abiInfo(): String? = abiInfo

    external fun abi(): String

    external fun parseModel(path: String): String

    /**
     * 把「体のみ + 頭のみ」合成成一张 PNG，返回渲染日志。
     * 日志里有 `canvas=WxH origin=(x,y)`，用来把画布摆到模型坐标系里。
     */
    external fun renderCharacter(
        bodyPsb: String,
        headPsb: String,
        bodyTex: String,
        headTex: String,
        outPng: String,
        scale: Float,
        ticks: Float,
        timeline: String,
        timelineHead: String,
        driverPsb: String,
        driverTimeline: String,
        diffPsb: String,
        diffTex: String,
        /**
         * 表情变量表，形如 "face_eye_open=36;face_mouth=0"。
         * PC 是四件套共享同一套变量来驱动表情/眼控，这里透传给原生层。
         */
        varsSpec: String,
    ): String

    /**
     * 一次渲一串连续帧（`prefix_from.png` … `prefix_{to-1}.png`），同一线程里连着渲，
     * 复用解析缓存。日志里每帧一行 `F<n> canvas=WxH origin=(x,y)`。
     */
    /** 导出一帧的三角形几何（EMG2），给 GL 实时绘制用。 */
    external fun exportGeometry(
        bodyPsb: String,
        headPsb: String,
        bodyTex: String,
        headTex: String,
        outBin: String,
        ticks: Float,
        timeline: String,
        timelineHead: String,
        driverPsb: String,
        driverTimeline: String,
        diffPsb: String,
        diffTex: String,
        varsSpec: String,
    ): String

    /**
     * 一次导出一串几何帧（`prefix_0.bin`…）：**runtime 跨帧复用**，physics 才会累积出发丝/衣摆惯性。
     * 单线程调用（序列必须在同一线程里推进）。
     */
    external fun exportGeometrySequence(
        bodyPsb: String,
        headPsb: String,
        bodyTex: String,
        headTex: String,
        outPrefix: String,
        count: Int,
        step: Float,
        timeline: String,
        timelineHead: String,
        driverPsb: String,
        driverTimeline: String,
        diffPsb: String,
        diffTex: String,
        varsSpec: String,
    ): String

    external fun renderCharacterRange(
        bodyPsb: String,
        headPsb: String,
        bodyTex: String,
        headTex: String,
        outPrefix: String,
        from: Int,
        to: Int,
        step: Float,
        scale: Float,
        timeline: String,
        timelineHead: String,
        driverPsb: String,
        driverTimeline: String,
        diffPsb: String,
        diffTex: String,
        varsSpec: String,
    ): String
}
