package com.localgemini.agent.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build

data class RamSnapshot(
    val totalMb: Long,
    val availableMb: Long,
    val lowMemory: Boolean
) {
    val usedMb: Long get() = (totalMb - availableMb).coerceAtLeast(0L)
    val totalGbRounded: Int get() = kotlin.math.round(totalMb / 1024f).toInt().coerceAtLeast(4)
    fun formatShort(): String = "Free: %.1f/%.1f GB".format(availableMb / 1024f, totalMb / 1024f)
}

object MemoryGuard {
    fun readRam(context: Context): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return RamSnapshot(
            totalMb = info.totalMem / (1024L * 1024L),
            availableMb = info.availMem / (1024L * 1024L),
            lowMemory = info.lowMemory
        )
    }

    /**
     * Suggests safe context window size on 4GB - 8GB RAM Android devices (incl. Oppo A38).
     */
    fun recommendedContextSize(context: Context): Int {
        val snap = readRam(context)
        return when {
            snap.availableMb < 1100 -> 1024
            snap.availableMb < 1900 -> 2048
            else -> 3072
        }
    }

    fun recommendedSdSize(context: Context): Int {
        val snap = readRam(context)
        return if (snap.totalMb <= 5000L) 384 else 512
    }

    fun deviceSummary(context: Context): String {
        val snap = readRam(context)
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return "$model • ~${snap.totalGbRounded} GB RAM (${snap.formatShort()})"
    }
}
