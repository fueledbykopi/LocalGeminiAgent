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
 * Zero-dependency, zero-WebView, zero-Regex-allocation native Markdown renderer for minimal RAM & CPU usage.
 */
object SimpleMarkdown {

    private val codeBlockBg = Color.parseColor("#111318")
    private val codeTextColor = Color.parseColor("#80CBC4")
    private val headingColor = Color.parseColor("#64B5F6")
    private val headingPrefixRegex = Regex("^#+\\s+")

    fun render(raw: String): CharSequence {
        if (raw.isEmpty()) return ""
        // Ultra-fast zero-allocation path when plain text has no markdown syntax
        if (!raw.contains('`') && !raw.contains("**") && !raw.contains('#')) {
            return raw
        }

        val sb = SpannableStringBuilder()
        val lines = raw.split('\n')
        var inCodeBlock = false

        for (idx in lines.indices) {
            val line = lines[idx]
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                if (inCodeBlock) {
                    val lang = trimmed.removePrefix("```").trim()
                    if (lang.isNotEmpty()) {
                        val start = sb.length
                        sb.append('[').append(lang).append("]\n")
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
                val clean = headingPrefixRegex.replaceFirst(trimmed, "")
                sb.append(clean)
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(headingColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                appendInline(sb, line)
            }

            if (idx < lines.lastIndex) sb.append('\n')
        }
        return sb
    }

    private fun appendInline(sb: SpannableStringBuilder, line: String) {
        var i = 0
        val len = line.length
        while (i < len) {
            val ch = line[i]
            if (ch == '*' && i + 1 < len && line[i + 1] == '*') {
                val end = line.indexOf("**", i + 2)
                if (end != -1) {
                    val s = sb.length
                    sb.append(line, i + 2, end)
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            if (ch == '`') {
                val end = line.indexOf('`', i + 1)
                if (end != -1) {
                    val s = sb.length
                    sb.append(line, i + 1, end)
                    sb.setSpan(TypefaceSpan("monospace"), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(codeBlockBg), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(codeTextColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }
            sb.append(ch)
            i++
        }
    }
}
