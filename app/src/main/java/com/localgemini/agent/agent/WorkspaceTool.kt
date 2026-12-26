package com.localgemini.agent.agent

import com.localgemini.agent.LocalGeminiApp
import java.io.File
import java.util.concurrent.TimeUnit

object WorkspaceTool {

    private val rootDir: File
        get() = LocalGeminiApp.instance.workspaceDir

    private fun resolveSafe(relPath: String): File {
        val cleaned = relPath.trim().removePrefix("/")
        val target = File(rootDir, cleaned).canonicalFile
        val rootCanonical = rootDir.canonicalFile
        require(target.path.startsWith(rootCanonical.path)) {
            "Akses ditolak: path di luar workspace."
        }
        return target
    }

    fun listFiles(relPath: String = ""): String {
        val dir = if (relPath.isBlank()) rootDir else resolveSafe(relPath)
        if (!dir.exists()) return "Folder tidak ditemukan: $relPath"
        val files = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList()
        if (files.isEmpty()) return "(Workspace kosong)"
        return files.joinToString("\n") { f ->
            if (f.isDirectory) "[DIR]  ${f.name}/" else "[FILE] ${f.name} (${f.length()} B)"
        }
    }

    fun readFile(relPath: String, maxChars: Int = 3500): String {
        val file = resolveSafe(relPath)
        if (!file.exists() || !file.isFile) return "File tidak ditemukan: $relPath"
        val content = file.readText()
        return if (content.length > maxChars) content.take(maxChars) + "\n... [truncated]" else content
    }

    fun writeFile(relPath: String, content: String): String {
        val file = resolveSafe(relPath)
        file.parentFile?.mkdirs()
        file.writeText(content)
        return "Berhasil menulis ${content.length} karakter ke $relPath"
    }

    fun editFile(relPath: String, target: String, replacement: String): String {
        val file = resolveSafe(relPath)
        if (!file.exists()) return "File tidak ditemukan: $relPath"
        val oldText = file.readText()
        if (!oldText.contains(target)) return "Teks target tidak ditemukan di $relPath"
        val newText = oldText.replace(target, replacement)
        file.writeText(newText)
        return "Berhasil memperbarui $relPath"
    }

    fun deleteFile(relPath: String): String {
        val file = resolveSafe(relPath)
        if (!file.exists()) return "File tidak ditemukan: $relPath"
        val ok = file.deleteRecursively()
        return if (ok) "Berhasil menghapus $relPath" else "Gagal menghapus $relPath"
    }

    fun runShell(command: String, timeoutSec: Long = 10L): String {
        return try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(rootDir)
                .redirectErrorStream(true)
            val proc = pb.start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return "[Timeout] Perintah dihentikan setelah ${timeoutSec}s."
            }
            val output = proc.inputStream.bufferedReader().readText().take(2500)
            "Exit code: ${proc.exitValue()}\n$output".trim()
        } catch (e: Exception) {
            "Shell error: ${e.message}"
        }
    }
}
