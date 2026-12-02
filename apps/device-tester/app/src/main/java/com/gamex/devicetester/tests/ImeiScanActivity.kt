package com.gamex.devicetester.tests

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.gamex.devicetester.core.ImeiUtil
import com.gamex.devicetester.ui.MATCH
import com.gamex.devicetester.ui.Palette
import com.gamex.devicetester.ui.ThemedActivity
import com.gamex.devicetester.ui.WRAP
import com.gamex.devicetester.ui.actionButton
import com.gamex.devicetester.ui.circleButton
import com.gamex.devicetester.ui.dp
import com.gamex.devicetester.ui.dpf
import com.gamex.devicetester.ui.label
import com.gamex.devicetester.ui.lpMatchWrap
import com.gamex.devicetester.ui.roundedBg
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import kotlin.math.sin

/** Live camera scanner: reads IMEI barcodes AND printed IMEI text from the box / SIM tray / label. */
class ImeiScanActivity : ThemedActivity() {
    companion object {
        const val EXTRA_IMEIS = "imeis"
    }

    private lateinit var previewView: PreviewView
    private lateinit var foundView: TextView
    private val found = LinkedHashSet<String>()
    private var firstFoundAt = 0L
    private val executor = Executors.newSingleThreadExecutor()
    private val barcode = BarcodeScanning.getClient()
    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var frame = 0
    @Volatile private var closing = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this)
        root.addView(previewView, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(ScanOverlay(this), FrameLayout.LayoutParams(MATCH, MATCH))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(36), dp(16), dp(12))
        }
        top.addView(circleButton("‹", 44) { finish() }.apply { textSize = 26f })
        val tt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tt.addView(label("IMEI Scanner", 20f, Color.WHITE, true))
        tt.addView(label("Point at the IMEI barcode / label on the box or SIM tray", 12f, Color.argb(210, 255, 255, 255)))
        top.addView(tt, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
        root.addView(top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(20))
            background = roundedBg(Color.argb(200, 8, 12, 32), dpf(22f))
        }
        foundView = label("Searching for IMEI…", 16f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        bottom.addView(foundView, lpMatchWrap(bottom = dp(10)))
        bottom.addView(actionButton("✓ Use detected IMEI", Palette.PASS) { deliver() }, lpMatchWrap())
        root.addView(bottom, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(12)
        })
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = try {
                future.get()
            } catch (e: Exception) {
                foundView.text = "Camera error: ${e.message}"
                return@addListener
            }
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null || closing) {
                    proxy.close()
                    return@setAnalyzer
                }
                val img = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                frame++
                // Alternate barcode and OCR frames for speed.
                if (frame % 2 == 0) {
                    barcode.process(img)
                        .addOnSuccessListener { codes -> codes.forEach { c -> c.rawValue?.let { onText(it) } } }
                        .addOnCompleteListener { proxy.close() }
                } else {
                    ocr.process(img)
                        .addOnSuccessListener { t -> onText(t.text) }
                        .addOnCompleteListener { proxy.close() }
                }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                foundView.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onText(text: String) {
        val list = ImeiUtil.extract(text)
        if (list.isEmpty()) return
        var added = false
        for (i in list) if (found.size < 2 && found.add(i)) added = true
        if (!added) return
        if (firstFoundAt == 0L) firstFoundAt = SystemClock.elapsedRealtime()
        foundView.text = found.mapIndexed { idx, s -> "IMEI ${idx + 1}:  $s ✓" }.joinToString("\n")
        foundView.setTextColor(Palette.PASS)
        if (found.size >= 2) foundView.postDelayed({ deliver() }, 700)
    }

    private fun deliver() {
        if (found.isEmpty() || closing) return
        closing = true
        setResult(RESULT_OK, Intent().putStringArrayListExtra(EXTRA_IMEIS, ArrayList(found)))
        finish()
    }

    override fun onDestroy() {
        closing = true
        executor.shutdown()
        barcode.close()
        ocr.close()
        super.onDestroy()
    }

    /** Dimmed frame with corner brackets and a moving laser line. */
    private class ScanOverlay(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val fw = w * 0.84f
            val fh = h * 0.26f
            val l = (w - fw) / 2
            val t = h * 0.36f
            p.style = Paint.Style.FILL
            p.shader = null
            p.color = Color.argb(120, 0, 0, 0)
            canvas.drawRect(0f, 0f, w, t, p)
            canvas.drawRect(0f, t + fh, w, h, p)
            canvas.drawRect(0f, t, l, t + fh, p)
            canvas.drawRect(l + fw, t, w, t + fh, p)
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = context.dpf(4f)
            p.color = Color.rgb(34, 211, 238)
            val len = fw * 0.12f
            canvas.drawLine(l, t, l + len, t, p); canvas.drawLine(l, t, l, t + len, p)
            canvas.drawLine(l + fw, t, l + fw - len, t, p); canvas.drawLine(l + fw, t, l + fw, t + len, p)
            canvas.drawLine(l, t + fh, l + len, t + fh, p); canvas.drawLine(l, t + fh, l, t + fh - len, p)
            canvas.drawLine(l + fw, t + fh, l + fw - len, t + fh, p); canvas.drawLine(l + fw, t + fh, l + fw, t + fh - len, p)
            val y = t + (sin(SystemClock.uptimeMillis() / 400.0).toFloat() * 0.5f + 0.5f) * fh
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(l, 0f, l + fw, 0f, intArrayOf(Color.TRANSPARENT, Color.rgb(239, 68, 68), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            canvas.drawRect(l, y - context.dpf(1.5f), l + fw, y + context.dpf(1.5f), p)
            com.gamex.devicetester.ui.Perf.nextFrame(this)
        }
    }
}
