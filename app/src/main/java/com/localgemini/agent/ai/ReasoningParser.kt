package com.localgemini.agent.ai

data class ParsedReasoning(
    val reasoning: String,
    val answer: String,
    val isCurrentlyThinking: Boolean
)

/**
 * Separates <think>...</think> (and <thought>...</thought>) blocks from the visible answer,
 * supporting both live streaming (unclosed tag) and finalized responses.
 */
object ReasoningParser {

    fun parse(raw: String): ParsedReasoning {
        if (raw.isEmpty()) return ParsedReasoning("", "", false)

        val thinkBuf = StringBuilder()
        val answerBuf = StringBuilder()
        var idx = 0
        var isCurrentlyThinking = false

        while (idx < raw.length) {
            val openThink = raw.indexOf("<think>", idx)
            val openThought = raw.indexOf("<thought>", idx)

            val (openPos, openTag, closeTag) = when {
                openThink != -1 && (openThought == -1 || openThink < openThought) ->
                    Triple(openThink, "<think>", "</think>")
                openThought != -1 ->
                    Triple(openThought, "<thought>", "</thought>")
                else -> Triple(-1, "", "")
            }

            if (openPos == -1) {
                answerBuf.append(raw.substring(idx))
                break
            }

            if (openPos > idx) {
                answerBuf.append(raw.substring(idx, openPos))
            }

            val contentStart = openPos + openTag.length
            val closePos = raw.indexOf(closeTag, contentStart)
            if (closePos == -1) {
                // Still actively streaming inside <think>
                val chunk = raw.substring(contentStart).trim()
                if (chunk.isNotEmpty()) {
                    if (thinkBuf.isNotEmpty()) thinkBuf.append("\n\n")
                    thinkBuf.append(chunk)
                }
                isCurrentlyThinking = true
                break
            } else {
                val chunk = raw.substring(contentStart, closePos).trim()
                if (chunk.isNotEmpty()) {
                    if (thinkBuf.isNotEmpty()) thinkBuf.append("\n\n")
                    thinkBuf.append(chunk)
                }
                idx = closePos + closeTag.length
            }
        }

        // Remove any stray dangling closing tags if model prefilled <think> externally
        val cleanAnswer = answerBuf.toString()
            .replace("</think>", "")
            .replace("</thought>", "")
            .trim()

        return ParsedReasoning(
            reasoning = thinkBuf.toString().trim(),
            answer = cleanAnswer,
            isCurrentlyThinking = isCurrentlyThinking
        )
    }
}
