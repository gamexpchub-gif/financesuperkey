package com.gamex.devicetester.tests

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.gamex.devicetester.core.BaseTestActivity
import com.gamex.devicetester.ui.Checklist
import com.gamex.devicetester.ui.KeyValueList
import com.gamex.devicetester.ui.MATCH
import com.gamex.devicetester.ui.Palette
import com.gamex.devicetester.ui.actionButton
import com.gamex.devicetester.ui.card
import com.gamex.devicetester.ui.dp
import com.gamex.devicetester.ui.dpf
import com.gamex.devicetester.ui.label
import com.gamex.devicetester.ui.lpMatchWrap
import com.gamex.devicetester.ui.roundedBg

/**
 * Proximity (call) sensor test that works on real AND virtual/ultrasonic sensors:
 *  • listens to both the normal and the wake-up proximity sensor,
 *  • enables "call mode" (PROXIMITY_SCREEN_OFF_WAKE_LOCK) which many OEM / virtual sensors need
 *    before they report anything — exactly like during a phone call,
 *  • decides NEAR / FAR adaptively from the values the sensor really reports,
 *  • also accepts the display switching off in call mode as proof the sensor fired.
 * Passes after a full far → near → far cycle.
 */
class ProximityTestActivity : BaseTestActivity(), SensorEventListener {

    private lateinit var sm: SensorManager
    private val sensors = ArrayList<Sensor>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var dm: DisplayManager? = null

    private lateinit var big: TextView
    private lateinit var meter: ProgressBar
    private lateinit var raw: TextView
    private lateinit var checks: Checklist
    private lateinit var kv: KeyValueList

    private var events = 0
    // Per-sensor learning (some phones expose several proximity channels with different scales)
    private val farRefs = HashMap<Sensor, Float>()
    private val distincts = HashMap<Sensor, HashSet<Float>>()
    private lateinit var log: TextView
    private val logLines = ArrayDeque<String>()
    private val t0 = SystemClock.elapsedRealtime()
    private var lastNear: Boolean? = null
    private var nearSeen = false
    private var cycles = 0
    private var screenOffSeen = false
    private var startedAt = 0L
    private var noDataHinted = false
    private var via = "sensor"

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val st = dm?.getDisplay(displayId)?.state ?: return
            if (st == Display.STATE_OFF && wakeLock?.isHeld == true) {
                screenOffSeen = true
                via = "call-mode screen-off"
                addLog("display OFF (call mode) → NEAR")
                onNearFar(true)
            } else if (st == Display.STATE_ON && screenOffSeen) {
                onNearFar(false)
            }
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (isFinishing) return
            if (events == 0 && !noDataHinted && SystemClock.elapsedRealtime() - startedAt > 4000) {
                noDataHinted = true
                checks.set("Live data stream", Checklist.RUNNING, "Waiting…")
                setStatus("No data yet — this phone may use a virtual proximity sensor. Call mode is ON: cover the top, the screen should turn off.", Palette.SKIP)
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun currentNote(): String {
        val s = sensors.firstOrNull()
        return "Near/far cycles: $cycles via $via" + (s?.let { " • ${it.name} (${it.vendor})" } ?: "")
    }

    override fun onCreateTest(savedInstanceState: Bundle?) {
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        // Standard + wake-up proximity, every listed proximity sensor, and OEM custom ones
        // (e.g. Xiaomi "proximity_tp", Samsung/Oppo vendor types) found by name.
        sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { sensors += it }
        sm.getDefaultSensor(Sensor.TYPE_PROXIMITY, true)?.let { if (it !in sensors) sensors += it }
        sm.getSensorList(Sensor.TYPE_PROXIMITY).forEach { if (it !in sensors) sensors += it }
        sm.getSensorList(Sensor.TYPE_ALL).forEach { sn ->
            val n = (sn.name + " " + sn.stringType).lowercase()
            if (sn !in sensors && ("proximity" in n || "prox" in n) && "light" !in n) sensors += sn
        }

        setInstruction("Cover the TOP of the phone (near the earpiece / front camera) with your palm for 1 second, then remove it. Call mode is on, so the screen may turn off while covered — that is correct.")

        val col = scrollColumn()
        big = label("FAR", 46f, Palette.TEXT, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(26), 0, dp(10))
        }
        val bigCard = card().apply { gravity = Gravity.CENTER_HORIZONTAL }
        bigCard.addView(big, lpMatchWrap())
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        bigCard.addView(label("Distance", 12f, Palette.MUTED).apply { gravity = Gravity.CENTER }, lpMatchWrap())
        bigCard.addView(meter, LinearLayout.LayoutParams(MATCH, dp(14)).apply {
            topMargin = dp(4)
            bottomMargin = dp(6)
        })
        raw = label("", 12f, Palette.MUTED).apply { gravity = Gravity.CENTER }
        bigCard.addView(raw, lpMatchWrap())
        col.addView(bigCard, lpMatchWrap(bottom = dp(12)))

        checks = Checklist(this).add("Sensor detected", "Live data stream", "Call mode (screen-off lock)", "Near detection", "Far / release detection")
        col.addView(checks, lpMatchWrap(bottom = dp(12)))

        val infoCard = card()
        kv = KeyValueList(this)
        infoCard.addView(kv)
        col.addView(infoCard, lpMatchWrap(bottom = dp(12)))

        col.addView(label("Live sensor log", 13f, Palette.ACCENT, true), lpMatchWrap(bottom = dp(4)))
        log = label("waiting for sensor events…", 11f, Palette.MUTED).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg(Palette.CARD_ALT, dpf(12f))
        }
        col.addView(log, lpMatchWrap(bottom = dp(12)))

        col.addView(actionButton("📞 Test on a real call (opens dialer)", Palette.CARD_ALT) {
            safeStart(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")))
        }, lpMatchWrap())

        if (sensors.isEmpty()) {
            checks.set("Sensor detected", Checklist.FAIL, "✕ Not found")
            big.text = "NOT FOUND"
            setStatus("No proximity sensor reported. The screen will not turn off during calls. Try a real call to confirm, then Fail.", Palette.FAIL)
        } else {
            val s = sensors.first()
            checks.set("Sensor detected", Checklist.OK, if (sensors.size > 1) "✓ ${sensors.size} channels" else "✓ OK")
            kv.set("Sensor", s.name)
            kv.set("Vendor", s.vendor)
            kv.set("Max range", "${s.maximumRange} cm")
            kv.set("Resolution", "${s.resolution}")
            kv.set("Channels", sensors.joinToString("\n") {
                "${it.name} (${if (it.type == Sensor.TYPE_PROXIMITY) "std" else "oem ${it.type}"}${if (it.isWakeUpSensor) ", wake-up" else ""})"
            })
            val virtual = s.vendor.contains("elliptic", true) || s.name.contains("virtual", true) ||
                s.name.contains("ultrasound", true) || s.name.contains("ultrasonic", true)
            if (virtual) kv.set("Technology", "Virtual / ultrasonic", Palette.SKIP)
        }

        // Call mode: many OEM & virtual proximity sensors only report while this lock is held.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            try {
                wakeLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "gx:proximity").apply {
                    setReferenceCounted(false)
                    acquire(10 * 60 * 1000L)
                }
                checks.set("Call mode (screen-off lock)", Checklist.OK, "✓ Active")
            } catch (e: Exception) {
                checks.set("Call mode (screen-off lock)", Checklist.FAIL, "Unavailable")
            }
        } else {
            checks.set("Call mode (screen-off lock)", Checklist.FAIL, "Not supported")
        }

        dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        dm?.registerDisplayListener(displayListener, handler)

        // Register for the whole test (not just while resumed): in call mode the display turns
        // off, and some phones pause the activity at that moment.
        for (s in sensors) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        startedAt = SystemClock.elapsedRealtime()
        handler.post(watchdog)
        if (sensors.isNotEmpty()) setStatus("Cover the top of the phone…", Palette.TEXT)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values[0]
        events++
        if (events == 1) checks.set("Live data stream", Checklist.OK, "✓ Streaming")
        val maxR = e.sensor.maximumRange.takeIf { it > 0f } ?: 5f
        val distinct = distincts.getOrPut(e.sensor) { HashSet() }
        if (distinct.size < 20) distinct += v
        val farRef = maxOf(farRefs[e.sensor] ?: -1f, v)
        farRefs[e.sensor] = farRef
        // Binary sensors report 2–4 fixed values (e.g. 0/5, 3/5, 0/1, 0/8): anything below the far
        // value is NEAR. Continuous (ultrasonic/ToF) sensors need a 40% drop to count as NEAR.
        val binary = distinct.size <= 4
        val near = when {
            v <= 0f -> true
            farRef <= 0f -> true
            binary -> v < farRef
            else -> v < farRef * 0.6f
        }
        raw.text = String.format("Raw %.2f  •  far ref %.2f  •  max %.1f  •  %s", v, farRef, maxR, if (binary) "binary" else "analog")
        meter.progress = ((v / maxOf(farRef, 0.01f)) * 100).toInt().coerceIn(0, 100)
        addLog(String.format("%5.1fs  %-14s %6.2f  %s", (SystemClock.elapsedRealtime() - t0) / 1000f,
            e.sensor.name.take(14), v, if (near) "NEAR" else "far"))
        via = "sensor"
        onNearFar(near)
    }

    private fun addLog(line: String) {
        logLines.addFirst(line)
        while (logLines.size > 8) logLines.removeLast()
        log.text = logLines.joinToString("\n")
    }

    private fun onNearFar(near: Boolean) {
        if (lastNear == near) return
        big.text = if (near) "NEAR" else "FAR"
        big.setTextColor(if (near) Palette.SKIP else Palette.TEXT)
        holo?.hot = near
        if (near) {
            nearSeen = true
            checks.set("Near detection", Checklist.OK)
            if (!isTestDone()) setStatus("NEAR detected ✓ — now remove your hand", Palette.SKIP)
        } else if (nearSeen) {
            checks.set("Far / release detection", Checklist.OK)
        }
        if (lastNear == true && !near) {
            cycles++
            autoPass()
        }
        lastNear = near
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        handler.removeCallbacks(watchdog)
        sm.unregisterListener(this)
        dm?.unregisterDisplayListener(displayListener)
        try {
            wakeLock?.release()
        } catch (e: Exception) {
            // already released
        }
        super.onDestroy()
    }
}
