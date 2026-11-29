package com.gamex.devicetester.core

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import kotlin.math.sqrt

/**
 * Classifies the phone's performance from real hardware (CPU clock, cores, RAM, display
 * refresh rate and a short CPU benchmark). Stronger phones get denser / harder tests.
 */
object PerfTier {
    data class Tier(val name: String, val cols: Int, val score: Int, val detail: String)

    fun detect(c: Context): Tier {
        var score = 0
        val ghz = DeviceInfo.maxCpuFreqGhz() ?: 0.0
        score += when {
            ghz >= 3.0 -> 3
            ghz >= 2.5 -> 2
            ghz >= 2.0 -> 1
            else -> 0
        }
        val cores = Runtime.getRuntime().availableProcessors()
        if (cores >= 8) score += 1

        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ram = DeviceInfo.marketingRam(mem.totalMem)
        score += when {
            ram >= 8 -> 2
            ram >= 6 -> 1
            else -> 0
        }

        val d = (c.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        val hz = d?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60f
        score += when {
            hz >= 115f -> 2
            hz >= 85f -> 1
            else -> 0
        }

        // ~150 ms single-thread benchmark
        val t0 = SystemClock.elapsedRealtime()
        var ops = 0L
        var x = 1.0
        while (SystemClock.elapsedRealtime() - t0 < 150) {
            for (k in 0 until 1000) x = sqrt(x * 1.0000001 + k)
            ops += 1000
        }
        val mops = ops / 150.0 / 1000.0
        if (mops > 60) score += 1
        if (x < 0) score-- // keeps the loop from being optimised away

        val (name, cols) = when {
            score >= 7 -> "Flagship" to 15
            score >= 5 -> "Performance" to 13
            score >= 3 -> "Mid-range" to 11
            else -> "Entry" to 9
        }
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
        val detail = String.format("%s • %d cores • %.1f GHz • %d GB • %.0f Hz", soc, cores, ghz, ram, hz)
        return Tier(name, cols, score, detail)
    }
}
