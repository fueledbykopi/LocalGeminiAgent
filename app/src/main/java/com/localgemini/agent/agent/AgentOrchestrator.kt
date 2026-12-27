package com.localgemini.agent.agent

import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.ai.ReasoningParser
import com.localgemini.agent.data.ChatMessage
import com.localgemini.agent.data.ReasoningLevel
import org.json.JSONArray
import org.json.JSONObject

enum class AgentMode {
    AUTO_AGENT,
    CODING_AGENT,
    IMAGE_GEN
}

data class AgentStep(
    val toolName: String,
    val summary: String,
    val outputPreview: String
)

data class AgentResult(
    val finalText: String,
    val reasoningText: String = "",
    val steps: List<AgentStep>,
    val generatedImagePath: String = ""
)

/**
 * Antigravity-style ReAct Agent Loop optimized for small open-source LLMs (0.6B - 7B)
 * with configurable Reasoning (Off / Low / Medium / High) and clean <think> separation.
 */
class AgentOrchestrator {

    private val toolRegex = Regex("<tool>\\s*(\\{[\\s\\S]*?\\})\\s*</tool>")

    suspend fun run(
        userPrompt: String,
        history: List<ChatMessage>,
        mode: AgentMode,
        reasoningLevel: ReasoningLevel = LocalGeminiApp.instance.prefs.reasoningLevel,
        onStepUpdate: (List<AgentStep>) -> Unit,
        onStreamUpdate: (answerText: String, reasoningText: String, isThinking: Boolean) -> Unit
    ): AgentResult {
        val steps = mutableListOf<AgentStep>()
        var imagePath = ""

        // Direct Image Generation shortcut (saves RAM & skips LLM completely)
        if (mode == AgentMode.IMAGE_GEN || userPrompt.startsWith("/img ") || userPrompt.startsWith("/image ")) {
            val cleanPrompt = userPrompt.removePrefix("/img ").removePrefix("/image ").trim()
            val imgSize = LocalGeminiApp.instance.prefs.sdImageSize
            steps += AgentStep("generate_image", "Memuat SD (${imgSize}×${imgSize}, RAM Swap + Run-Once)...", "")
            onStepUpdate(steps.toList())
            val res = LocalGeminiApp.instance.aiRuntime.generateImageToFile(
                prompt = cleanPrompt,
                width = imgSize,
                height = imgSize
            ) { stage, completed, total ->
                val progressLabel = if (total > 0) "$stage ($completed/$total)" else stage
                steps[0] = AgentStep("generate_image", "Memproses: $progressLabel", "")
                onStepUpdate(steps.toList())
            }
            return if (res.isSuccess) {
                val file = res.getOrThrow()
                steps[0] = AgentStep("generate_image", "Gambar selesai (${imgSize}×${imgSize})", file.name)
                onStepUpdate(steps.toList())
                val text = "Gambar berhasil dibuat untuk prompt:\n> $cleanPrompt"
                onStreamUpdate(text, "", false)
                AgentResult(text, "", steps, file.absolutePath)
            } else {
                val err = "Gagal membuat gambar: ${res.exceptionOrNull()?.message}"
                steps[0] = AgentStep("generate_image", "Gagal", err)
                onStepUpdate(steps.toList())
                onStreamUpdate(err, "", false)
                AgentResult(err, "", steps, "")
            }
        }

        val conversation = mutableListOf<Pair<String, String>>()
        conversation += "system" to buildSystemPrompt(mode, reasoningLevel)

        // Keep recent history compact for 4-6GB RAM context budget
        for (m in history.takeLast(6)) {
            if (m.role == "user" || m.role == "assistant") {
                conversation += m.role to m.content.take(1200)
            }
        }
        conversation += "user" to userPrompt

        val accumulatedReasoning = StringBuilder()
        var lastAnswer = ""
        val maxIterations = 5

        for (iter in 1..maxIterations) {
            val turnRaw = StringBuilder()
            val response = LocalGeminiApp.instance.aiRuntime.generateText(
                messages = conversation,
                reasoningLevel = reasoningLevel
            ) { token ->
                turnRaw.append(token)
                val parsed = ReasoningParser.parse(turnRaw.toString())
                val combinedReasoning = joinReasoning(accumulatedReasoning.toString(), parsed.reasoning)
                val cleanVisible = parsed.answer.replace(toolRegex, "")
                if (!parsed.answer.contains("<tool>")) {
                    onStreamUpdate(cleanVisible, combinedReasoning, parsed.isCurrentlyThinking)
                } else {
                    onStreamUpdate(cleanVisible.substringBefore("<tool>").trim(), combinedReasoning, parsed.isCurrentlyThinking)
                }
            }

            val parsedFinalTurn = ReasoningParser.parse(response)
            if (parsedFinalTurn.reasoning.isNotBlank()) {
                if (accumulatedReasoning.isNotEmpty()) accumulatedReasoning.append("\n\n---\n\n")
                accumulatedReasoning.append(parsedFinalTurn.reasoning)
            }
            lastAnswer = parsedFinalTurn.answer

            // Only parse <tool> from outside <think> so internal brainstorming never fires unintended tools
            val match = toolRegex.find(parsedFinalTurn.answer) ?: break

            val rawJson = match.groupValues[1]
            val toolOutcome = executeToolJson(rawJson, steps, onStepUpdate)
            if (toolOutcome.generatedImagePath.isNotEmpty()) {
                imagePath = toolOutcome.generatedImagePath
            }

            conversation += "assistant" to parsedFinalTurn.answer
            conversation += "user" to "<tool_result name=\"${toolOutcome.toolName}\">\n${toolOutcome.output}\n</tool_result>\nLanjutkan menjawab user secara ringkas dan jelas."
        }

        val cleanedFinal = lastAnswer.replace(toolRegex, "").trim().ifEmpty {
            if (imagePath.isNotEmpty()) "Gambar berhasil dibuat." else lastAnswer
        }

        return AgentResult(
            finalText = cleanedFinal,
            reasoningText = accumulatedReasoning.toString().trim(),
            steps = steps,
            generatedImagePath = imagePath
        )
    }

    private fun joinReasoning(prev: String, curr: String): String = when {
        prev.isBlank() -> curr
        curr.isBlank() -> prev
        else -> "$prev\n\n---\n\n$curr"
    }

    private data class ToolOutcome(
        val toolName: String,
        val output: String,
        val generatedImagePath: String = ""
    )

    private suspend fun executeToolJson(
        rawJson: String,
        steps: MutableList<AgentStep>,
        onStepUpdate: (List<AgentStep>) -> Unit
    ): ToolOutcome {
        return try {
            val obj = JSONObject(rawJson)
            val name = obj.optString("name", "")
            val args = obj.optJSONObject("args") ?: JSONObject()

            val stepIndex = steps.size
            steps += AgentStep(name, "Menjalankan $name...", "")
            onStepUpdate(steps.toList())

            var generatedImg = ""
            val output = when (name) {
                "web_search" -> {
                    val q = args.optString("query", "")
                    if (!LocalGeminiApp.instance.prefs.webSearchEnabled) {
                        "Web search sedang dimatikan di Pengaturan."
                    } else {
                        WebSearchTool.search(q)
                    }
                }
                "fetch_url" -> WebSearchTool.fetchUrl(args.optString("url", ""))
                "list_files" -> WorkspaceTool.listFiles(args.optString("path", ""))
                "read_file" -> WorkspaceTool.readFile(args.optString("path", ""))
                "write_file" -> WorkspaceTool.writeFile(
                    args.optString("path", ""),
                    args.optString("content", "")
                )
                "edit_file" -> WorkspaceTool.editFile(
                    args.optString("path", ""),
                    args.optString("target", ""),
                    args.optString("replacement", "")
                )
                "delete_file" -> WorkspaceTool.deleteFile(args.optString("path", ""))
                "run_shell" -> WorkspaceTool.runShell(args.optString("command", ""))
                "generate_image" -> {
                    val prompt = args.optString("prompt", "")
                    val res = LocalGeminiApp.instance.aiRuntime.generateImageToFile(prompt)
                    if (res.isSuccess) {
                        val f = res.getOrThrow()
                        generatedImg = f.absolutePath
                        "Gambar berhasil disimpan di ${f.name}"
                    } else {
                        "Gagal generate gambar: ${res.exceptionOrNull()?.message}"
                    }
                }
                else -> "Tool tidak dikenal: $name"
            }

            steps[stepIndex] = AgentStep(
                toolName = name,
                summary = "$name selesai",
                outputPreview = output.take(180)
            )
            onStepUpdate(steps.toList())
            ToolOutcome(name, output, generatedImg)
        } catch (e: Exception) {
            ToolOutcome("error", "Format tool JSON tidak valid: ${e.message}")
        }
    }

    private fun buildSystemPrompt(mode: AgentMode, reasoningLevel: ReasoningLevel): String {
        val modeGuide = if (mode == AgentMode.CODING_AGENT) {
            "Fokus pada tugas coding: baca file workspace terlebih dahulu sebelum mengedit, tulis kode bersih dan langsung bisa dijalankan."
        } else {
            "Jawab dalam bahasa user dengan ringkas, akurat, dan terstruktur."
        }

        val reasoningGuide = when (reasoningLevel) {
            ReasoningLevel.OFF ->
                "Mode Cepat: Langsung berikan jawaban akhir yang jelas tanpa blok <think>."
            ReasoningLevel.LOW ->
                "Mode Reasoning Low: Pikirkan singkat (2-4 poin inti) di dalam tag <think>...</think> sebelum memberikan jawaban akhir."
            ReasoningLevel.MEDIUM ->
                "Mode Reasoning Medium: Analisis masalah langkah demi langkah secara terstruktur di dalam tag <think>...</think>, lalu berikan jawaban akhir yang jelas di luar tag."
            ReasoningLevel.HIGH ->
                "Mode Deep Reasoning High: Lakukan analisis mendalam, cek edge-case dan verifikasi logika di dalam tag <think>...</think> sebelum menulis jawaban akhir yang rapi di luar tag."
        }

        return """
Kamu adalah LocalGemini Agent, asisten AI dan coding agent di Android.
$modeGuide
$reasoningGuide

Kamu punya akses ke tools berikut. Jika butuh tool, keluarkan HANYA satu blok di luar <think>:
<tool>{"name":"NAMA_TOOL","args":{...}}</tool>

Daftar tools:
- web_search: {"query":"..."} -> cari info terbaru di internet
- fetch_url: {"url":"..."} -> baca teks dari halaman web
- list_files: {"path":""} -> lihat daftar file di workspace
- read_file: {"path":"main.py"} -> baca isi file workspace
- write_file: {"path":"main.py","content":"..."} -> buat/timpa file
- edit_file: {"path":"main.py","target":"...","replacement":"..."} -> edit sebagian file
- run_shell: {"command":"..."} -> jalankan perintah shell lokal di folder workspace
- generate_image: {"prompt":"..."} -> buat gambar AI secara lokal

Jika tidak butuh tool, langsung jawab user tanpa tag <tool>.
        """.trimIndent()
    }

    companion object {
        fun serializeSteps(steps: List<AgentStep>): String {
            if (steps.isEmpty()) return ""
            val arr = JSONArray()
            for (s in steps) {
                arr.put(JSONObject().apply {
                    put("tool", s.toolName)
                    put("summary", s.summary)
                    put("preview", s.outputPreview)
                })
            }
            return arr.toString()
        }

        fun parseSteps(json: String): List<AgentStep> {
            if (json.isBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    AgentStep(
                        toolName = o.optString("tool"),
                        summary = o.optString("summary"),
                        outputPreview = o.optString("preview")
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
