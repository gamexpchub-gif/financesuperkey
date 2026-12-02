package com.gamex.devicetester.tests

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import com.gamex.devicetester.core.BaseTestActivity
import com.gamex.devicetester.ui.KeyValueList
import com.gamex.devicetester.ui.Palette
import com.gamex.devicetester.ui.actionButton
import com.gamex.devicetester.ui.card
import com.gamex.devicetester.ui.dp
import com.gamex.devicetester.ui.dpf
import com.gamex.devicetester.ui.label
import com.gamex.devicetester.ui.lpMatchWrap
import com.gamex.devicetester.ui.roundedBg

/** SIM slots, carrier, network generation and signal. Passes when a SIM is registered on a network. */
class SimNetworkActivity : BaseTestActivity() {
    private lateinit var kv: KeyValueList
    private lateinit var tm: TelephonyManager
    private var note = ""
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    override fun currentNote(): String = note

    override fun onCreateTest(savedInstanceState: Bundle?) {
        tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        setInstruction("Insert a SIM card. The app checks SIM slots, operator, network type (2G/3G/4G/5G) and signal. Use 'Test call' to check calling & the earpiece/mic on a real call.")
        val col = scrollColumn()
        val c = card()
        kv = KeyValueList(this)
        c.addView(kv)
        col.addView(c, lpMatchWrap(bottom = dp(12)))
        col.addView(actionButton("📞 Test call (opens dialer)") {
            safeStart(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")))
        }, lpMatchWrap(bottom = dp(8)))
        col.addView(actionButton("Show IMEI (*#06#)", Palette.CARD_ALT) {
            safeStart(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode("*#06#"))))
        }, lpMatchWrap())
        withPermissions(Manifest.permission.READ_PHONE_STATE) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun refresh() {
        val perm = hasPermission(Manifest.permission.READ_PHONE_STATE)
        kv.set("Phone type", when (tm.phoneType) {
            TelephonyManager.PHONE_TYPE_GSM -> "GSM"
            TelephonyManager.PHONE_TYPE_CDMA -> "CDMA"
            TelephonyManager.PHONE_TYPE_SIP -> "SIP"
            else -> "None (no telephony)"
        })
        val slots = if (Build.VERSION.SDK_INT >= 30) tm.activeModemCount else tm.phoneCount
        kv.set("SIM slots", if (slots >= 2) "$slots (Dual SIM)" else slots.toString())
        val state = tm.simState
        val stateText = when (state) {
            TelephonyManager.SIM_STATE_READY -> "Ready"
            TelephonyManager.SIM_STATE_ABSENT -> "No SIM"
            TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN required"
            TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK locked"
            TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "Network locked (carrier lock!)"
            TelephonyManager.SIM_STATE_NOT_READY -> "Not ready"
            TelephonyManager.SIM_STATE_PERM_DISABLED -> "Permanently disabled"
            TelephonyManager.SIM_STATE_CARD_IO_ERROR -> "Card error (slot fault?)"
            TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "Card restricted"
            else -> "Unknown"
        }
        kv.set("SIM state", stateText, if (state == TelephonyManager.SIM_STATE_READY) Palette.PASS else Palette.FAIL)
        kv.set("SIM operator", tm.simOperatorName.ifEmpty { "—" })
        val netOp = tm.networkOperatorName
        kv.set("Registered network", netOp.ifEmpty { "Not registered" }, if (netOp.isNotEmpty()) Palette.PASS else Palette.FAIL)
        kv.set("Country", tm.networkCountryIso.uppercase().ifEmpty { "—" })
        kv.set("Roaming", if (tm.isNetworkRoaming) "Yes" else "No")

        var netType = "—"
        if (perm) {
            try {
                netType = networkTypeName(tm.dataNetworkType)
                kv.set("Data network", netType)
                if (Build.VERSION.SDK_INT >= 26) kv.set("Mobile data", if (tm.isDataEnabled) "Enabled" else "Disabled")
            } catch (e: SecurityException) {
                kv.set("Data network", "permission needed")
            }
            try {
                val subs = SubscriptionManager.from(this).activeSubscriptionInfoList
                if (subs.isNullOrEmpty()) {
                    kv.set("Active SIMs", "none")
                } else {
                    subs.forEach { s -> kv.set("SIM ${s.simSlotIndex + 1}", "${s.carrierName} (${s.displayName})", Palette.PASS) }
                }
            } catch (e: Exception) {
                // permission or OEM restriction
            }
        } else {
            kv.set("Data network", "allow phone permission for details", Palette.MUTED)
        }

        var level = -1
        if (Build.VERSION.SDK_INT >= 28) {
            val ss = tm.signalStrength
            if (ss != null) {
                level = ss.level
                val dbm = if (Build.VERSION.SDK_INT >= 29) ss.cellSignalStrengths.firstOrNull()?.dbm else null
                kv.set("Signal", "${"▂▄▆█".take(level.coerceIn(0, 4))} $level/4" + (dbm?.let { " ($it dBm)" } ?: ""))
            }
        }
        note = "${tm.simOperatorName.ifEmpty { netOp }}, $netType" + if (level >= 0) ", signal $level/4" else ""
        if (state == TelephonyManager.SIM_STATE_READY && netOp.isNotEmpty()) {
            autoPass(note, 2500)
        } else if (state == TelephonyManager.SIM_STATE_ABSENT) {
            setStatus("Insert a SIM card to test (or Skip)", Palette.SKIP)
        }
    }

    private fun networkTypeName(t: Int): String = when (t) {
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA, TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN, TelephonyManager.NETWORK_TYPE_GSM -> "2G"
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.NETWORK_TYPE_IWLAN -> "4G LTE"
        20 -> "5G NR"
        else -> "Unknown / none"
    }
}

