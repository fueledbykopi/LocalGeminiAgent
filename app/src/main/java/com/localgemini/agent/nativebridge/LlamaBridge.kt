package com.localgemini.agent.nativebridge

interface TokenCallback {
    fun onToken(token: String)
}

object LlamaBridge {
    init {
        System.loadLibrary("localgemini_native")
    }

    external fun isNativeEngineCompiled(): Boolean
    external fun loadModel(modelPath: String, nCtx: Int, nThreads: Int): Boolean
    external fun unloadModel()
    external fun stopGeneration()
    external fun generate(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        callback: TokenCallback?
    ): String
}
