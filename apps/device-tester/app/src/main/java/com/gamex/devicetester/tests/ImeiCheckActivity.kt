package com.gamex.devicetester.tests

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.gamex.devicetester.core.BaseTestActivity
import com.gamex.devicetester.core.ImeiUtil
import com.gamex.devicetester.ui.Checklist
import com.gamex.devicetester.ui.Palette
import com.gamex.devicetester.ui.actionButton
import com.gamex.devicetester.ui.card
import com.gamex.devicetester.ui.dp
import com.gamex.devicetester.ui.dpf
import com.gamex.devicetester.ui.label
import com.gamex.devicetester.ui.lpMatchWrap
import com.gamex.devicetester.ui.roundedBg
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Automatic IMEI detection + validation + blacklist check.
 *  • Detect: direct read (Android ≤ 9), OCR of a *#06# screenshot, or live barcode/label scan.
 *  • Validate: Luhn checksum, known fake IMEIs, duplicate IMEI, phone vs box match.
 *  • Blacklist: sends the official BTRC NEIR (BD) / CEIR (IN) SMS and reads the reply automatically.
 */
class ImeiCheckActivity : BaseTestActivity() {

    private lateinit var imei1: EditText
    private lateinit var imei2: EditText
    private lateinit var checks: Checklist
    private lateinit var verdict: TextView
    private var phoneImeis: List<String> = emptyList()
    private var boxImeis: List<String> = emptyList()
    private var source = ""
    private var waitingScreenshot = false
    private var smsReceiver: BroadcastReceiver? = null
    private var pendingService: Pair<String, String>? = null
    private var blacklist = ""

    private val pickShot = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) ocrScreenshot(uri) else setStatus("No screenshot selected", Palette.SKIP)
    }

    private val scanBox = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val list = res.data?.getStringArrayListExtra(ImeiScanActivity.EXTRA_IMEIS).orEmpty()
        if (list.isEmpty()) return@registerForActivityResult
        boxImeis = list
        if (phoneImeis.isEmpty()) fill(list, "Box / label scan") else validate()
    }

    private val smsPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val svc = pendingService ?: return@registerForActivityResult
        if (r.values.all { it }) sendSms(svc.first, svc.second)
        else setStatus("SMS permission denied — use the manual SMS option", Palette.SKIP)
    }

    override fun currentNote(): String {
        val ids = listOf(imei1.text.toString().trim(), imei2.text.toString().trim()).filter { it.isNotEmpty() }
        return (if (ids.isNotEmpty()) "IMEI ${ids.joinToString(" / ")}" else "No IMEI") +
            (if (source.isNotEmpty()) " ($source)" else "") +
            (if (blacklist.isNotEmpty()) " • $blacklist" else "")
    }

    override fun onCreateTest(savedInstanceState: Bundle?) {
        setInstruction("IMEI is detected automatically where Android allows it. On Android 10+ use ⚡ Screenshot AI or 📦 Box scan — the app reads and checks everything for you.")
        passButton?.text = "✓ Clean"
        failButton?.text = "✕ Blocked"

        val col = scrollColumn()

        // IMEI fields
        val c = card()
        c.addView(label("Detected IMEI", 13f, Palette.MUTED))
        imei1 = imeiField("IMEI 1")
        imei2 = imeiField("IMEI 2 (dual SIM)")
        c.addView(imei1, lpMatchWrap(top = dp(6), bottom = dp(6)))
        c.addView(imei2, lpMatchWrap())
        col.addView(c, lpMatchWrap(bottom = dp(10)))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(actionButton("⚡ Screenshot AI") { startScreenshotFlow() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) })
        row.addView(actionButton("📦 Box scan", Palette.PURPLE) {
            scanBox.launch(Intent(this, ImeiScanActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        col.addView(row, lpMatchWrap(bottom = dp(8)))
        col.addView(actionButton("✔ Validate typed IMEI", Palette.CARD_ALT) { validate() }, lpMatchWrap(bottom = dp(12)))

        checks = Checklist(this).add("IMEI detected", "Checksum (Luhn)", "Not a known fake IMEI", "IMEI 1 ≠ IMEI 2", "Phone ↔ box match", "Blacklist status")
        col.addView(checks, lpMatchWrap(bottom = dp(12)))

        verdict = label("", 16f, Palette.TEXT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            background = roundedBg(Palette.CARD, dpf(16f), Palette.STROKE, dp(1))
            text = "Blacklist: not checked yet"
        }
        col.addView(verdict, lpMatchWrap(bottom = dp(10)))

        col.addView(label("Automatic blacklist check (official government service)", 14f, Palette.ACCENT, true), lpMatchWrap(bottom = dp(6)))
        col.addView(actionButton("🇧🇩 Auto-check BTRC NEIR (16002)") { autoBlacklist("16002", "KYD") }, lpMatchWrap(bottom = dp(8)))
        col.addView(actionButton("🇮🇳 Auto-check India CEIR (14422)", Palette.CARD_ALT) { autoBlacklist("14422", "KYM") }, lpMatchWrap(bottom = dp(8)))
        col.addView(label("The app sends one SMS (normal SMS charge may apply) and reads the official reply automatically.", 11f, Palette.MUTED))

        tryDirectRead()
    }

    private fun imeiField(hint: String) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(InputFilter.LengthFilter(15))
        typeface = Typeface.MONOSPACE
        setTextColor(Palette.TEXT)
        setHintTextColor(Palette.MUTED)
        textSize = 20f
        letterSpacing = 0.06f
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = roundedBg(Palette.CARD_ALT, dpf(12f), Palette.STROKE, dp(1))
    }

    // ------------------------------------------------------------ detection

    @SuppressLint("MissingPermission", "HardwareIds")
    @Suppress("DEPRECATION")
    private fun tryDirectRead() {
        withPermissions(Manifest.permission.READ_PHONE_STATE) { ok ->
            val list = mutableListOf<String>()
            if (ok) {
                try {
                    val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                    if (Build.VERSION.SDK_INT >= 26) {
                        val slots = if (Build.VERSION.SDK_INT >= 30) tm.activeModemCount else tm.phoneCount
                        for (s in 0 until maxOf(1, slots)) tm.getImei(s)?.let { list += it }
                    } else {
                        tm.deviceId?.let { list += it }
                    }
                } catch (e: Exception) {
                    // Android 10+: blocked for normal apps
                }
            }
            if (list.isNotEmpty()) {
                fill(list, "read directly")
            } else {
                checks.set("IMEI detected", Checklist.RUNNING, "Choose a method")
                setStatus("Android ${Build.VERSION.RELEASE} blocks direct IMEI access — tap ⚡ Screenshot AI or 📦 Box scan", Palette.SKIP)
            }
        }
    }

    private fun startScreenshotFlow() {
        waitingScreenshot = true
        setStatus("Take a screenshot of the IMEI screen (Power + Volume-down), then come back", Palette.ACCENT)
        safeStart(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode("*#06#"))))
    }

    override fun onResume() {
        super.onResume()
        if (waitingScreenshot) {
            waitingScreenshot = false
            setStatus("Select the screenshot you just took…", Palette.ACCENT)
            handler.postDelayed({
                pickShot.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, 400)
        }
    }

    private fun ocrScreenshot(uri: Uri) {
        setStatus("🤖 Reading IMEI with on-device AI…", Palette.ACCENT)
        checks.set("IMEI detected", Checklist.RUNNING, "AI reading…")
        try {
            val img = InputImage.fromFilePath(this, uri)
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(img)
                .addOnSuccessListener { t ->
                    val list = ImeiUtil.extract(t.text)
                    if (list.isEmpty()) {
                        checks.set("IMEI detected", Checklist.FAIL, "Not found")
                        setStatus("No valid IMEI found in that image — try again or use Box scan", Palette.FAIL)
                    } else {
                        fill(list, "screenshot AI")
                    }
                }
                .addOnFailureListener { e -> setStatus("AI read failed: ${e.message}", Palette.FAIL) }
        } catch (e: Exception) {
            setStatus("Could not open image: ${e.message}", Palette.FAIL)
        }
    }

    private fun fill(list: List<String>, from: String) {
        phoneImeis = list
        source = from
        imei1.setText(list.getOrNull(0) ?: "")
        imei2.setText(list.getOrNull(1) ?: "")
        validate()
    }

    // ------------------------------------------------------------ validation

    private fun validate(): Boolean {
        val a = imei1.text.toString().trim()
        val b = imei2.text.toString().trim()
        if (a.isEmpty()) {
            checks.set("IMEI detected", Checklist.FAIL, "Missing")
            return false
        }
        checks.set("IMEI detected", Checklist.OK, if (source.isNotEmpty()) "✓ $source" else "✓ typed")
        val ids = listOf(a, b).filter { it.isNotEmpty() }
        val luhn = ids.all { ImeiUtil.luhn(it) }
        checks.set("Checksum (Luhn)", if (luhn) Checklist.OK else Checklist.FAIL, if (luhn) "✓ Valid" else "✕ Invalid")
        val fake = ids.any { ImeiUtil.isFake(it) }
        checks.set("Not a known fake IMEI", if (fake) Checklist.FAIL else Checklist.OK)
        if (b.isNotEmpty()) {
            checks.set("IMEI 1 ≠ IMEI 2", if (a != b) Checklist.OK else Checklist.FAIL, if (a != b) "✓ Unique" else "✕ Same")
        } else {
            checks.set("IMEI 1 ≠ IMEI 2", Checklist.OK, "Single SIM")
        }
        if (boxImeis.isNotEmpty()) {
            val match = ids.any { it in boxImeis }
            checks.set("Phone ↔ box match", if (match) Checklist.OK else Checklist.FAIL, if (match) "✓ Match" else "✕ Mismatch")
        } else {
            checks.set("Phone ↔ box match", Checklist.PENDING, "Scan box")
        }
        val ok = luhn && !fake && (b.isEmpty() || a != b)
        setStatus(if (ok) "IMEI is genuine format ✓ — run the blacklist check" else "⚠ IMEI problem — possible fake or altered IMEI", if (ok) Palette.PASS else Palette.FAIL)
        return ok
    }

    // ------------------------------------------------------------ blacklist

    private fun autoBlacklist(number: String, keyword: String) {
        if (!validate()) {
            setStatus("Detect / enter a valid IMEI first", Palette.SKIP)
            return
        }
        pendingService = number to keyword
        smsPerms.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS))
    }

    @SuppressLint("MissingPermission")
    private fun sendSms(number: String, keyword: String) {
        val imei = imei1.text.toString().trim()
        listenForReply(number, imei)
        try {
            val sms = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            sms.sendTextMessage(number, null, "$keyword $imei", null, null)
            checks.set("Blacklist status", Checklist.RUNNING, "Waiting reply…")
            verdict.text = "📡 Request sent to $number — waiting for the official reply…"
            verdict.setTextColor(Palette.ACCENT)
            holo?.level = 1f
            handler.postDelayed({
                if (smsReceiver != null) {
                    verdict.text = "No reply yet. Check your SMS inbox for a message from $number."
                    verdict.setTextColor(Palette.SKIP)
                    checks.set("Blacklist status", Checklist.PENDING, "No reply")
                }
            }, 180_000)
        } catch (e: Exception) {
            setStatus("SMS failed (${e.message}) — opening SMS app instead", Palette.SKIP)
            safeStart(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).putExtra("sms_body", "$keyword $imei"))
        }
    }

    private fun listenForReply(number: String, imei: String) {
        smsReceiver?.let { unregisterReceiver(it) }
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
                val from = msgs.firstOrNull()?.originatingAddress.orEmpty()
                val body = msgs.joinToString("") { it.messageBody ?: "" }
                if (from.contains(number) || body.contains(imei) || from.contains("NEIR", true) || from.contains("CEIR", true) || from.contains("BTRC", true)) {
                    onReply(body)
                }
            }
        }
        ContextCompat.registerReceiver(this, r, IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION), ContextCompat.RECEIVER_EXPORTED)
        smsReceiver = r
    }

    private fun onReply(body: String) {
        smsReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                // ignore
            }
        }
        smsReceiver = null
        val b = body.lowercase()
        val blocked = listOf("block", "black", "stolen", "lost", "barred", "বন্ধ", "ব্লক").any { b.contains(it) }
        val notReg = listOf("not registered", "unregistered", "not found", "invalid", "নিবন্ধিত নয়", "অনিবন্ধিত").any { b.contains(it) }
        val reg = listOf("registered", "valid", "নিবন্ধিত", "white").any { b.contains(it) }
        when {
            blocked -> {
                blacklist = "BLACKLISTED / BLOCKED"
                verdict.text = "⛔ BLOCKED / BLACKLISTED\n\n$body"
                verdict.setTextColor(Palette.FAIL)
                checks.set("Blacklist status", Checklist.FAIL, "✕ Blocked")
                autoFail("IMEI is blocked/blacklisted", 2500)
            }
            notReg -> {
                blacklist = "NOT REGISTERED"
                verdict.text = "⚠ NOT REGISTERED in the national database\n\n$body"
                verdict.setTextColor(Palette.SKIP)
                checks.set("Blacklist status", Checklist.FAIL, "Unregistered")
                setStatus("Phone is not registered — it may stop working on the network", Palette.SKIP)
            }
            reg -> {
                blacklist = "CLEAN (registered)"
                verdict.text = "✅ CLEAN — registered & not blocked\n\n$body"
                verdict.setTextColor(Palette.PASS)
                checks.set("Blacklist status", Checklist.OK, "✓ Clean")
                autoPass(currentNote(), 2500)
            }
            else -> {
                blacklist = "reply received"
                verdict.text = "📩 Official reply:\n\n$body"
                verdict.setTextColor(Palette.TEXT)
                checks.set("Blacklist status", Checklist.RUNNING, "Read reply")
                setStatus("Read the reply above, then tap Clean or Blocked", Palette.ACCENT)
            }
        }
    }

    override fun onDestroy() {
        smsReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                // ignore
            }
        }
        super.onDestroy()
    }
}
