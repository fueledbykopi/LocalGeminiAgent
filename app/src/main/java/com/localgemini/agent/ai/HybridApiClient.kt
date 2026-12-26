package com.localgemini.agent.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible streaming client for Hybrid Mode (Ollama, vLLM, Groq, OpenRouter, etc.).
 */
class HybridApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    fun streamChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Pair<String, String>>,
        onToken: (String) -> Unit
    ): String {
        cancelled = false
        val msgArray = JSONArray()
        for ((role, content) in messages) {
            msgArray.put(JSONObject().apply {
                put("role", role)
                put("content", content)
            })
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", msgArray)
            put("temperature", 0.4)
            put("stream", true)
        }

        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))

        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        val full = StringBuilder()
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = "[Hybrid API Error ${resp.code}] ${resp.body?.string()?.take(300)}"
                onToken(err)
                return err
            }
            val body = resp.body ?: return ""
            BufferedReader(InputStreamReader(body.byteStream())).use { reader ->
                while (!cancelled) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    try {
                        val json = JSONObject(data)
                        val delta = json.getJSONArray("choices")
                            .getJSONObject(0)
                            .optJSONObject("delta")
                        val token = delta?.optString("content", "") ?: ""
                        if (token.isNotEmpty()) {
                            full.append(token)
                            onToken(token)
                        }
                    } catch (_: Exception) {
                        // Ignore non-content SSE chunks
                    }
                }
            }
        }
        return full.toString()
    }
}
