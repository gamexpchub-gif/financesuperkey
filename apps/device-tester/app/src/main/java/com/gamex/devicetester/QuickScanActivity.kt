package com.gamex.devicetester

import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.biometric.BiometricManager
import com.gamex.devicetester.core.DeviceInfo
import com.gamex.devicetester.ui.HoloBackground
import com.gamex.devicetester.ui.MATCH
import com.gamex.devicetester.ui.Palette
import com.gamex.devicetester.ui.PhoneArtView
import com.gamex.devicetester.ui.ProgressRing
import com.gamex.devicetester.ui.PulseLogo
import com.gamex.devicetester.ui.ThemedActivity
import com.gamex.devicetester.ui.WRAP
import com.gamex.devicetester.ui.brandTitle
import com.gamex.devicetester.ui.circleButton
import com.gamex.devicetester.ui.dp
import com.gamex.devicetester.ui.dpf
import com.gamex.devicetester.ui.gradientBg
import com.gamex.devicetester.ui.iconBadge
import com.gamex.devicetester.ui.label
import com.gamex.devicetester.ui.lpMatchWrap
import com.gamex.devicetester.ui.pill
import com.gamex.devicetester.ui.roundedBg
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.CRC32
import kotlin.math.sqrt

/**
 * One-tap automatic scan: checks ~14 subsystems without any touch in about 20 seconds and
 * gives an instant health score. Interactive tests (speaker, touch…) stay in the Full Test.
 */
class QuickScanActivity : ThemedActivity() {

    private enum class St { OK, WARN, FAIL }
    private data class Step(val icon: String, val title: String, val run: () -> Pair<St, String>)

    private lateinit var ring: ProgressRing
    private lateinit var percent: TextView
    private lateinit var caption: TextView
    private lateinit var list: LinearLayout
    private lateinit var bottom: FrameLayout
    private val rows = ArrayList<Triple<View, FrameLayout, TextView>>()
    @Volatile private var cancelled = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        val steps = steps()
        for (s in steps) addRow(s)
        Thread { runAll(steps) }.start()
    }

    override fun onDestroy() {
        cancelled = true
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi() {
        val stack = FrameLayout(this)
        stack.addView(HoloBackground(this), FrameLayout.LayoutParams(MATCH, MATCH))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stack.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(stack)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        top.addView(circleButton("‹", 44) { finish() }.apply { textSize = 26f })
        top.addView(PulseLogo(this), LinearLayout.LayoutParams(dp(40), dp(28)).apply {
            marginStart = dp(14)
            marginEnd = dp(8)
        })
        val bc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bc.addView(brandTitle(20f))
        bc.addView(label("Auto Quick Scan • no touch needed", 11f, Palette.MUTED))
        top.addView(bc, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(top, lpMatchWrap())

        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        scroll.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Ring with a spinning 3D phone in the middle
        val hero = FrameLayout(this)
        ring = ProgressRing(this)
        hero.addView(ring, FrameLayout.LayoutParams(dp(230), dp(230), Gravity.CENTER))
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        center.addView(PhoneArtView(this), LinearLayout.LayoutParams(dp(46), dp(78)))
        percent = label("0%", 30f, Palette.TEXT, true).apply { gravity = Gravity.CENTER }
        center.addView(percent, lpMatchWrap(top = dp(4)))
        hero.addView(center, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        col.addView(hero, LinearLayout.LayoutParams(MATCH, dp(240)))
        caption = label("Scanning hardware…", 15f, Palette.ACCENT, true).apply { gravity = Gravity.CENTER }
        col.addView(caption, lpMatchWrap(bottom = dp(14)))

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list, lpMatchWrap())

        bottom = FrameLayout(this).apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
        root.addView(bottom, lpMatchWrap())
    }

    private fun addRow(s: Step) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg(Palette.alpha(Palette.CARD, if (Palette.dark) 210 else 245), dpf(16f), Palette.STROKE, dp(1))
            alpha = 0.45f
        }
        val state = FrameLayout(this)
        state.addView(View(this).apply { background = roundedBg(Color.TRANSPARENT, dpf(13f), Palette.MUTED, dp(2)) },
            FrameLayout.LayoutParams(MATCH, MATCH))
        row.addView(state, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) })
        row.addView(iconBadge(s.icon, Palette.ACCENT, 36, 17f).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(10) })
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(label(s.title, 14f, Palette.TEXT, true))
        val detail = label("Waiting…", 11f, Palette.MUTED)
        tx.addView(detail)
        row.addView(tx, LinearLayout.LayoutParams(0, WRAP, 1f))
        list.addView(row, lpMatchWrap(bottom = dp(7)))
        rows += Triple(row, state, detail)
    }

    private fun setRunning(i: Int) {
        val (row, state, detail) = rows[i]
        row.alpha = 1f
        row.background = roundedBg(Palette.alpha(Palette.ACCENT, if (Palette.dark) 40 else 20), dpf(16f), Palette.ACCENT, dp(2))
        state.removeAllViews()
        state.addView(ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Palette.ACCENT)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        detail.text = "Scanning…"
        detail.setTextColor(Palette.ACCENT)
    }

    private fun setDone(i: Int, st: St, text: String) {
        val (row, state, detail) = rows[i]
        val color = when (st) {
            St.OK -> Palette.PASS
            St.WARN -> Palette.SKIP
            St.FAIL -> Palette.FAIL
        }
        row.background = roundedBg(Palette.alpha(Palette.CARD, if (Palette.dark) 210 else 245), dpf(16f), Palette.alpha(color, 120), dp(1))
        state.removeAllViews()
        val mark = label(when (st) { St.OK -> "✓"; St.WARN -> "!"; St.FAIL -> "✕" }, 13f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = roundedBg(color, dpf(13f))
            scaleX = 0.3f
            scaleY = 0.3f
            cameraDistance = dpf(6000f)
            rotationY = -180f
        }
        state.addView(mark, FrameLayout.LayoutParams(MATCH, MATCH))
        mark.animate().scaleX(1f).scaleY(1f).rotationY(0f).setDuration(380).start()
        detail.text = text
        detail.setTextColor(if (st == St.OK) Palette.MUTED else color)
    }

    private fun runAll(steps: List<Step>) {
        var score = 0.0
        var warn = 0
        var fail = 0
        steps.forEachIndexed { i, s ->
            if (cancelled) return
            ui.post { setRunning(i) }
            Thread.sleep(450)
            val (st, text) = try {
                s.run()
            } catch (e: Exception) {
                St.WARN to "Could not check (${e.javaClass.simpleName})"
            }
            score += when (st) {
                St.OK -> 1.0
                St.WARN -> 0.6
                St.FAIL -> 0.0
            }
            if (st == St.WARN) warn++
            if (st == St.FAIL) fail++
            val frac = (i + 1f) / steps.size
            ui.post {
                setDone(i, st, text)
                ring.setProgress(frac)
                percent.text = "${(frac * 100).toInt()}%"
            }
        }
        if (cancelled) return
        val health = (score * 100 / steps.size).toInt()
        getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putInt("quick_score", health).putLong("quick_time", System.currentTimeMillis()).apply()
        ui.post { showResult(health, warn, fail) }
    }

    private fun showResult(health: Int, warn: Int, fail: Int) {
        val color = when {
            health >= 90 -> Palette.PASS
            health >= 70 -> Palette.SKIP
            else -> Palette.FAIL
        }
        percent.text = "$health"
        percent.setTextColor(color)
        caption.text = when {
            fail == 0 && warn == 0 -> "Health score $health / 100 — Excellent"
            fail == 0 -> "Health score $health / 100 — $warn note(s)"
            else -> "Health score $health / 100 — $fail problem(s)"
        }
        caption.setTextColor(color)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("Done", false) { finish() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dp(8) })
        row.addView(bigButton("▶  Full Test", true) {
            FullTestActivity.start(this, emptyList())
            finish()
        }, LinearLayout.LayoutParams(0, WRAP, 1.4f))
        bottom.addView(row)
    }

    private fun bigButton(text: String, primary: Boolean, onClick: () -> Unit): TextView =
        label(text, 16f, if (primary) Color.WHITE else Palette.TEXT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = if (primary) gradientBg(intArrayOf(Palette.PURPLE, Palette.ACCENT), 28f)
            else roundedBg(Palette.CARD, dpf(28f), Palette.PURPLE, dp(2))
            isClickable = true
            setOnClickListener { onClick() }
        }

    // ---------------------------------------------------------------- checks

    private fun steps(): List<Step> = listOf(
        Step("📱", "Device identity") {
            St.OK to "${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE}"
        },
        Step("🧠", "Processor benchmark") {
            val cores = Runtime.getRuntime().availableProcessors()
            val t0 = SystemClock.elapsedRealtime()
            var ops = 0L
            var x = 1.0
            while (SystemClock.elapsedRealtime() - t0 < 600) {
                for (k in 0 until 2000) x = sqrt(x * 1.0000001 + k)
                ops += 2000
            }
            val mops = ops / 600.0 / 1000.0
            val ghz = DeviceInfo.maxCpuFreqGhz()?.let { String.format(" • %.2f GHz", it) } ?: ""
            (if (mops > 2) St.OK else St.WARN) to String.format("%d cores%s • %.1f M ops/s", cores, ghz, mops)
        },
        Step("🧮", "Memory (RAM)") {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val m = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val freePct = (m.availMem * 100 / m.totalMem).toInt()
            (if (freePct >= 15) St.OK else St.WARN) to "${DeviceInfo.marketingRam(m.totalMem)} GB • $freePct% free"
        },
        Step("💾", "Storage speed & integrity") {
            val st = StatFs(Environment.getDataDirectory().path)
            val f = File(cacheDir, "qs.bin")
            val block = ByteArray(1024 * 1024) { (it * 31).toByte() }
            val mb = 24
            val w = CRC32()
            val t0 = SystemClock.elapsedRealtimeNanos()
            FileOutputStream(f).use { o ->
                repeat(mb) { o.write(block); w.update(block) }
                o.fd.sync()
            }
            val speed = mb / ((SystemClock.elapsedRealtimeNanos() - t0) / 1e9)
            val r = CRC32()
            val buf = ByteArray(1024 * 1024)
            FileInputStream(f).use { i ->
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    r.update(buf, 0, n)
                }
            }
            f.delete()
            val ok = r.value == w.value
            val freePct = (st.availableBytes * 100 / st.totalBytes).toInt()
            when {
                !ok -> St.FAIL to "Data corruption detected!"
                freePct < 10 -> St.WARN to String.format("%d GB • only %d%% free • %.0f MB/s", DeviceInfo.marketingStorage(st.totalBytes), freePct, speed)
                else -> St.OK to String.format("%d GB • %d%% free • write %.0f MB/s", DeviceInfo.marketingStorage(st.totalBytes), freePct, speed)
            }
        },
        Step("🔋", "Battery") {
            val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val health = i?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0
            val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
            val pct = if (scale > 0) level * 100 / scale else level
            val good = health == BatteryManager.BATTERY_HEALTH_GOOD || health == BatteryManager.BATTERY_HEALTH_UNKNOWN
            when {
                !good -> St.FAIL to "Health problem reported • $pct%"
                temp > 45 -> St.WARN to String.format("$pct%% • hot %.1f°C", temp)
                else -> St.OK to String.format("$pct%% • health good • %.1f°C", temp)
            }
        },
        Step("🖥️", "Display") {
            val d = (getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(0)
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(m)
            val hz = d.supportedModes.maxOfOrNull { it.refreshRate } ?: d.refreshRate
            St.OK to String.format("%d×%d • %.0f Hz • %d dpi", m.widthPixels, m.heightPixels, hz, m.densityDpi)
        },
        Step("🧭", "Motion sensors (live data)") { motionCheck() },
        Step("📡", "Proximity & light sensors") {
            val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
            val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null
            when {
                prox && light -> St.OK to "Proximity ✓ • Light ✓ • ${sm.getSensorList(Sensor.TYPE_ALL).size} sensors total"
                prox || light -> St.WARN to "Proximity ${if (prox) "✓" else "✕"} • Light ${if (light) "✓" else "✕"}"
                else -> St.FAIL to "Proximity and light sensors missing"
            }
        },
        Step("📷", "Cameras & flash") {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = cm.cameraIdList
            var back = 0
            var front = 0
            var flash = false
            for (id in ids) {
                val ch = cm.getCameraCharacteristics(id)
                when (ch.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> back++
                    CameraCharacteristics.LENS_FACING_FRONT -> front++
                }
                if (ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) flash = true
            }
            val txt = "$back back • $front front • flash ${if (flash) "✓" else "✕"}"
            (if (back > 0 && front > 0) St.OK else if (ids.isNotEmpty()) St.WARN else St.FAIL) to txt
        },
        Step("🔊", "Audio hardware") {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
            val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.type }
            val spk = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER in outs
            val ear = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE in outs
            val mic = AudioDeviceInfo.TYPE_BUILTIN_MIC in ins
            val txt = "Speaker ${if (spk) "✓" else "✕"} • Earpiece ${if (ear) "✓" else "✕"} • Mic ${if (mic) "✓" else "✕"}"
            (if (spk && mic) St.OK else St.FAIL) to txt
        },
        Step("☝️", "Biometrics") {
            val pm = packageManager
            val fp = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            val face = Build.VERSION.SDK_INT >= 29 && pm.hasSystemFeature(PackageManager.FEATURE_FACE)
            val r = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            val enrolled = r == BiometricManager.BIOMETRIC_SUCCESS
            val txt = "Fingerprint ${if (fp) "✓" else "✕"} • Face ${if (face) "✓" else "—"} • ${if (enrolled) "enrolled" else "not enrolled"}"
            when {
                r == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> St.FAIL to "Biometric hardware unavailable"
                fp || face -> St.OK to txt
                else -> St.WARN to txt
            }
        },
        Step("🛜", "Wireless radios") {
            val wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
            val bt = try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter?.isEnabled
            } catch (e: SecurityException) {
                null
            }
            val nfcA = NfcAdapter.getDefaultAdapter(this)
            val gps = (getSystemService(Context.LOCATION_SERVICE) as LocationManager).isProviderEnabled(LocationManager.GPS_PROVIDER)
            val txt = "Wi-Fi ${onOff(wifi)} • BT ${onOff(bt)} • GPS ${onOff(gps)}" + (if (nfcA != null) " • NFC ${onOff(nfcA.isEnabled)}" else "")
            (if (wifi || bt == true) St.OK else St.WARN) to txt
        },
        Step("📶", "SIM & mobile network") {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            when (tm.simState) {
                TelephonyManager.SIM_STATE_READY -> {
                    val op = tm.networkOperatorName
                    if (op.isNotEmpty()) St.OK to "${tm.simOperatorName.ifEmpty { op }} • registered" else St.WARN to "SIM ready, no network"
                }
                TelephonyManager.SIM_STATE_ABSENT -> St.WARN to "No SIM inserted"
                TelephonyManager.SIM_STATE_NETWORK_LOCKED -> St.FAIL to "Carrier (network) locked!"
                else -> St.WARN to "SIM not ready"
            }
        },
        Step("🔐", "Security & integrity") {
            val su = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/data/adb/magisk", "/su/bin/su").any { File(it).exists() }
            val testKeys = Build.TAGS?.contains("test-keys") == true
            val adb = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
            when {
                su -> St.FAIL to "Root detected"
                testKeys -> St.FAIL to "Custom / test-keys firmware"
                adb -> St.WARN to "USB debugging is ON"
                else -> St.OK to "Not rooted • official firmware"
            }
        },
    )

    private fun onOff(b: Boolean?): String = when (b) {
        true -> "ON"
        false -> "off"
        null -> "?"
    }

    /** Listens to accelerometer + gyroscope for ~1.2 s and checks they deliver real data. */
    private fun motionCheck(): Pair<St, String> {
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val counts = IntArray(3)
        var gMag = 0.0
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        counts[0]++
                        gMag = sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
                    }
                    Sensor.TYPE_GYROSCOPE -> counts[1]++
                    Sensor.TYPE_MAGNETIC_FIELD -> counts[2]++
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        val h = Handler(Looper.getMainLooper())
        listOfNotNull(acc, gyro, mag).forEach { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_GAME, h) }
        Thread.sleep(1200)
        sm.unregisterListener(l)
        val accOk = acc != null && counts[0] > 3 && gMag in 7.0..12.5
        val txt = "Accel ${mark(acc != null, counts[0])} • Gyro ${mark(gyro != null, counts[1])} • Compass ${mark(mag != null, counts[2])}"
        return when {
            acc == null || !accOk -> St.FAIL to "$txt • gravity ${String.format("%.1f", gMag)}"
            (gyro != null && counts[1] == 0) || (mag != null && counts[2] == 0) -> St.WARN to txt
            else -> St.OK to txt
        }
    }

    private fun mark(present: Boolean, events: Int) = when {
        !present -> "—"
        events > 0 -> "✓"
        else -> "✕"
    }
}
