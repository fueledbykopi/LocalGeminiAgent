package com.localgemini.agent.nativebridge

interface SdProgressCallback {
    fun onProgress(stage: String, completed: Int, total: Int)
}

object StableDiffusionBridge {
    init {
        System.loadLibrary("localgemini_native")
    }

    external fun isNativeEngineCompiled(): Boolean
    external fun getLastError(): String
    external fun cancelGeneration()
    external fun loadModel(modelPath: String, nThreads: Int, maxRamMb: Int): Boolean
    external fun unloadModel()
    external fun generateRgb(
        prompt: String,
        negativePrompt: String,
        width: Int,
        height: Int,
        steps: Int,
        cfgScale: Float,
        seed: Long,
        progressCallback: SdProgressCallback?
    ): ByteArray?
}
