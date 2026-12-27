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

    /**
     * Safe aligned (multiple of 64) Stable Diffusion resolution based on total & live free RAM.
     */
    fun recommendedSdSize(context: Context): Int {
        val snap = readRam(context)
        return when {
            snap.availableMb < 1300L -> 256
            snap.totalMb <= 5200L || snap.availableMb < 2200L -> 320
            else -> 384
        }
    }

    /**
     * Computes a safe native RAM budget in MB for stable-diffusion.cpp `max_ram` so Android LMK
     * never kills the process on 4-6GB devices (e.g. Oppo A38).
     */
    fun recommendedSdMaxRamMb(context: Context): Int {
        val snap = readRam(context)
        val budget = (snap.availableMb * 62L) / 100L
        return budget.toInt().coerceIn(768, 2560)
    }

    fun deviceSummary(context: Context): String {
        val snap = readRam(context)
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return "$model • ~${snap.totalGbRounded} GB RAM (${snap.formatShort()})"
    }
}
