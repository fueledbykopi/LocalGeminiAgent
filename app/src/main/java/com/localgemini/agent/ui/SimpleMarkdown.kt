package com.localgemini.agent.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Zero-dependency, zero-WebView native Markdown renderer for minimal RAM usage.
 */
object SimpleMarkdown {

    private val codeBlockBg = Color.parseColor("#111318")
    private val codeTextColor = Color.parseColor("#80CBC4")
    private val headingColor = Color.parseColor("#64B5F6")

    fun render(raw: String): CharSequence {
        if (raw.isEmpty()) return ""
        val sb = SpannableStringBuilder()
        val lines = raw.split("\n")
        var inCodeBlock = false

        for ((idx, line) in lines.withIndex()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                if (inCodeBlock) {
                    val lang = trimmed.removePrefix("```").trim()
                    if (lang.isNotEmpty()) {
                        val start = sb.length
                        sb.append("[$lang]\n")
                        sb.setSpan(ForegroundColorSpan(headingColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                continue
            }

            val start = sb.length
            if (inCodeBlock) {
                sb.append("  ").append(line)
                sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(codeBlockBg), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(codeTextColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (trimmed.startsWith("### ") || trimmed.startsWith("## ") || trimmed.startsWith("# ")) {
                val clean = trimmed.replace(Regex("^#+\\s+"), "")
                sb.append(clean)
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(headingColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                appendInline(sb, line)
            }

            if (idx < lines.lastIndex) sb.append("\n")
        }
        return sb
    }

    private fun appendInline(sb: SpannableStringBuilder, line: String) {
        var i = 0
        while (i < line.length) {
            if (i + 1 < line.length && line[i] == '*' && line[i + 1] == '*') {
                val end = line.indexOf("**", i + 2)
                if (end != -1) {
                    val s = sb.length
                    sb.append(line.substring(i + 2, end))
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            if (line[i] == '`') {
                val end = line.indexOf('`', i + 1)
                if (end != -1) {
                    val s = sb.length
                    sb.append(line.substring(i + 1, end))
                    sb.setSpan(TypefaceSpan("monospace"), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(codeBlockBg), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(codeTextColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }
            sb.append(line[i])
            i++
        }
    }
}
