package com.gamex.devicetester.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowInsetsControllerCompat

/** Light / dark / follow-system appearance, saved across launches. */
object ThemeManager {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun mode(c: Context): Int = prefs(c).getInt("theme_mode", SYSTEM)

    fun setMode(c: Context, mode: Int) {
        prefs(c).edit().putInt("theme_mode", mode).apply()
        apply(mode)
    }

    fun apply(mode: Int) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
    }
}

/**
 * Performance profile. "Lite" is chosen on low-end phones (low RAM, few/slow cores): continuous
 * decorative animations are paused or run at 30 fps so the UI stays smooth.
 */
object Perf {
    @JvmStatic
    var lite = false
        private set

    fun init(c: Context) {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ramGb = mem.totalMem / (1024.0 * 1024.0 * 1024.0)
        val cores = Runtime.getRuntime().availableProcessors()
        val ghz = com.gamex.devicetester.core.DeviceInfo.maxCpuFreqGhz() ?: 2.0
        lite = am.isLowRamDevice || ramGb < 3.5 || cores <= 4 || ghz < 1.9
    }

    /** Schedules the next frame: display refresh rate normally, ~30 fps in lite mode. */
    fun nextFrame(v: android.view.View) {
        if (lite) v.postInvalidateDelayed(33) else v.postInvalidateOnAnimation()
    }
}

/** Switches the window to the display's highest refresh rate (e.g. 120 Hz) at the current resolution. */
fun android.app.Activity.useHighestRefreshRate(): Int {
    @Suppress("DEPRECATION")
    val d = windowManager.defaultDisplay
    val cur = d.mode
    val best = d.supportedModes
        .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
        .maxByOrNull { it.refreshRate } ?: cur
    val attrs = window.attributes
    attrs.preferredDisplayModeId = best.modeId
    attrs.preferredRefreshRate = best.refreshRate
    window.attributes = attrs
    return best.refreshRate.toInt()
}

/** Every screen extends this so the palette and system bars match the current theme. */
abstract class ThemedActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        useHighestRefreshRate()
        Palette.dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        window.statusBarColor = Palette.BG
        window.navigationBarColor = Palette.BG
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !Palette.dark
            isAppearanceLightNavigationBars = !Palette.dark
        }
    }
}
