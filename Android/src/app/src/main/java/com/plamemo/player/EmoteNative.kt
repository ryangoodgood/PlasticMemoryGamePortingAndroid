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

    init {
        loaded = try {
            System.loadLibrary("eluna_jni")
            true
        } catch (t: Throwable) {
            loadError = t.toString()
            false
        }
    }

    /** 加载失败时的原因（成功则 null）。 */
    fun loadError(): String? = loadError

    fun isLoaded(): Boolean = loaded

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
}
