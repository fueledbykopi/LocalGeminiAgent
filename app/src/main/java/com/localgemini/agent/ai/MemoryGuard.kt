package com.localgemini.agent.ai

import android.app.ActivityManager
import android.content.Context

data class RamSnapshot(
    val totalMb: Long,
    val availableMb: Long,
    val lowMemory: Boolean
) {
    val usedMb: Long get() = (totalMb - availableMb).coerceAtLeast(0L)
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
     * Suggests safe context window size on 6GB RAM Android devices.
     */
    fun recommendedContextSize(context: Context): Int {
        val snap = readRam(context)
        return when {
            snap.availableMb < 1400 -> 1024
            snap.availableMb < 2200 -> 2048
            else -> 3072
        }
    }
}
