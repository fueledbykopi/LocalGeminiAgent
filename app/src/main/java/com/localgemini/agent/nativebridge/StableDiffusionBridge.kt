package com.localgemini.agent.nativebridge

object StableDiffusionBridge {
    init {
        System.loadLibrary("localgemini_native")
    }

    external fun isNativeEngineCompiled(): Boolean
    external fun loadModel(modelPath: String, nThreads: Int): Boolean
    external fun unloadModel()
    external fun generateRgb(
        prompt: String,
        negativePrompt: String,
        width: Int,
        height: Int,
        steps: Int,
        cfgScale: Float,
        seed: Long
    ): ByteArray?
}
