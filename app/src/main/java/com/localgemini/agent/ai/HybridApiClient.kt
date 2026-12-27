package com.localgemini.agent.ai

import com.localgemini.agent.data.ReasoningLevel
import okhttp3.Call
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
 * OpenAI-compatible streaming client for Hybrid Mode (Ollama, DeepSeek, OpenRouter, Groq, vLLM).
 * Supports configurable reasoning_effort and parses both delta.reasoning_content and inline <think>.
 */
class HybridApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cancelled = false

    @Volatile
    private var activeCall: Call? = null

    fun cancel() {
        cancelled = true
        activeCall?.cancel()
    }

    fun streamChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Pair<String, String>>,
        reasoningLevel: ReasoningLevel,
        temperature: Float,
        maxTokens: Int,
        sendReasoningEffort: Boolean,
        onToken: (String) -> Unit
    ): String {
        cancelled = false
        val firstTry = executeStream(
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            messages = messages,
            reasoningLevel = reasoningLevel,
            temperature = temperature,
            maxTokens = maxTokens,
            includeReasoningParam = sendReasoningEffort && reasoningLevel != ReasoningLevel.OFF,
            onToken = onToken
        )
        // Some strict OpenAI-compatible servers reject unknown `reasoning_effort` with HTTP 400;
        // transparently retry once without it so Hybrid Mode never breaks.
        if (firstTry.httpCode == 400 && sendReasoningEffort && reasoningLevel != ReasoningLevel.OFF && !cancelled) {
            return executeStream(
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                messages = messages,
                reasoningLevel = reasoningLevel,
                temperature = temperature,
                maxTokens = maxTokens,
                includeReasoningParam = false,
                onToken = onToken
            ).text
        }
        return firstTry.text
    }

    private data class StreamResult(val httpCode: Int, val text: String)

    private fun executeStream(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Pair<String, String>>,
        reasoningLevel: ReasoningLevel,
        temperature: Float,
        maxTokens: Int,
        includeReasoningParam: Boolean,
        onToken: (String) -> Unit
    ): StreamResult {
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
            put("temperature", temperature.toDouble())
            put("max_tokens", maxTokens)
            put("stream", true)
            if (includeReasoningParam) {
                put("reasoning_effort", reasoningLevel.apiEffort)
            }
        }

        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))

        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        val full = StringBuilder()
        var inApiReasoningBlock = false

        return try {
            val call = client.newCall(reqBuilder.build())
            activeCall = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string()?.take(300) ?: ""
                    if (resp.code == 400 && includeReasoningParam) {
                        return StreamResult(400, "")
                    }
                    val err = "[Hybrid API Error ${resp.code}] $errBody"
                    onToken(err)
                    return StreamResult(resp.code, err)
                }

                val body = resp.body ?: return StreamResult(resp.code, "")
                BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                    while (!cancelled) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        try {
                            val json = JSONObject(data)
                            val delta = json.optJSONArray("choices")
                                ?.optJSONObject(0)
                                ?.optJSONObject("delta") ?: continue

                            // Parse dedicated reasoning_content / reasoning field (DeepSeek, Qwen3, Ollama, OpenRouter)
                            val reasoningChunk = when {
                                !delta.isNull("reasoning_content") -> delta.optString("reasoning_content", "")
                                !delta.isNull("reasoning") -> delta.optString("reasoning", "")
                                else -> ""
                            }
                            if (reasoningChunk.isNotEmpty()) {
                                if (!inApiReasoningBlock) {
                                    inApiReasoningBlock = true
                                    full.append("<think>")
                                    onToken("<think>")
                                }
                                full.append(reasoningChunk)
                                onToken(reasoningChunk)
                            }

                            val contentChunk = if (!delta.isNull("content")) delta.optString("content", "") else ""
                            if (contentChunk.isNotEmpty()) {
                                if (inApiReasoningBlock) {
                                    inApiReasoningBlock = false
                                    full.append("</think>\n")
                                    onToken("</think>\n")
                                }
                                full.append(contentChunk)
                                onToken(contentChunk)
                            }
                        } catch (_: Exception) {
                            // Ignore non-content SSE chunks
                        }
                    }
                }
                if (inApiReasoningBlock) {
                    full.append("</think>\n")
                    onToken("</think>\n")
                }
                StreamResult(resp.code, full.toString())
            }
        } catch (e: Exception) {
            if (cancelled) return StreamResult(0, full.toString())
            val err = "[Hybrid API Error] ${e.message}"
            onToken(err)
            StreamResult(-1, err)
        } finally {
            activeCall = null
        }
    }
}
