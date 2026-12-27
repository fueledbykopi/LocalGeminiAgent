package com.localgemini.agent.nativebridge

interface TokenBytesCallback {
    fun onTokenBytes(utf8Bytes: ByteArray)
}

object LlamaBridge {
    init {
        System.loadLibrary("localgemini_native")
    }

    external fun isNativeEngineCompiled(): Boolean
    external fun loadModel(modelPath: String, nCtx: Int, nThreads: Int, kvQuant8: Boolean): Boolean
    external fun unloadModel()
    external fun clearKvCache()
    external fun stopGeneration()
    external fun generateUtf8(
        promptUtf8: ByteArray,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        callback: TokenBytesCallback?
    ): ByteArray

    fun generate(
        prompt: String,
        maxTokens: Int,
        temperature: Float = 0.6f,
        topP: Float = 0.9f,
        topK: Int = 40,
        repeatPenalty: Float = 1.1f,
        onToken: (String) -> Unit
    ): String {
        val outBytes = generateUtf8(
            promptUtf8 = prompt.toByteArray(Charsets.UTF_8),
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            topK = topK,
            repeatPenalty = repeatPenalty,
            callback = object : TokenBytesCallback {
                override fun onTokenBytes(utf8Bytes: ByteArray) {
                    val text = String(utf8Bytes, Charsets.UTF_8)
                    if (text.isNotEmpty()) onToken(text)
                }
            }
        )
        return String(outBytes, Charsets.UTF_8)
    }
}
