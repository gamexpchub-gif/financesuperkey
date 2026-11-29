package com.gamex.devicetester.core

/** IMEI helpers: checksum, fake detection and extraction from OCR / barcode text. */
object ImeiUtil {
    private val knownFake = setOf(
        "000000000000000", "111111111111111", "123456789012345", "012345678901237",
        "004999010640000", "353918050000000", "358673013795895", "352005048247251",
    )

    fun luhn(imei: String): Boolean {
        if (imei.length != 15 || !imei.all { it.isDigit() }) return false
        var sum = 0
        for (i in 0 until 15) {
            var d = imei[14 - i] - '0'
            if (i % 2 == 1) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
        }
        return sum % 10 == 0
    }

    fun isFake(imei: String): Boolean = imei in knownFake || imei.toSet().size <= 2

    fun isValid(imei: String): Boolean = luhn(imei) && !isFake(imei)

    /** Finds every checksum-valid IMEI in free text (OCR output, barcode payload…). */
    fun extract(text: String): List<String> {
        val out = LinkedHashSet<String>()
        // Numbers that may contain spaces / dashes / slashes, e.g. "35 209900 176148 1"
        Regex("(?<!\\d)\\d[\\d \\-/]{13,22}\\d(?!\\d)").findAll(text).forEach { m ->
            val digits = m.value.filter { it.isDigit() }
            when {
                digits.length == 15 && isValid(digits) -> out += digits
                digits.length == 30 -> {
                    val a = digits.substring(0, 15)
                    val b = digits.substring(15)
                    if (isValid(a)) out += a
                    if (isValid(b)) out += b
                }
            }
        }
        // Plain 15-digit runs
        Regex("(?<!\\d)\\d{15}(?!\\d)").findAll(text).forEach { m ->
            if (isValid(m.value)) out += m.value
        }
        return out.toList()
    }
}
