package mii

/** What the numbers of a country start with, by the currency that is used there. Currencies of several countries are not here. */
private val CALLING = mapOf(
    "ZMW" to "260", "GBP" to "44", "AED" to "971", "BWP" to "267", "CDF" to "243", "ETB" to "251", "GHS" to "233", "INR" to "91", "KES" to "254",
    "MWK" to "265", "MZN" to "258", "NAD" to "264", "NGN" to "234", "PKR" to "92", "RWF" to "250", "SAR" to "966", "TZS" to "255", "UGX" to "256", "ZAR" to "27",
)

/**
 * A phone number as WhatsApp wants it: only digits, with the country in front. A number without a country is taken for one
 * of the shop's own country. Null when that can't be known, because a guess could send a bill to a stranger.
 */
fun whatsappNumber(text: String): String? {
    val clean = text.trim()
    if (clean.any { it !in "0123456789+ -()./" } || clean.lastIndexOf('+') > 0) return null
    val digits = clean.filter { it in '0'..'9' }
    val full = when {
        clean.startsWith("+") -> digits
        digits.startsWith("00") -> digits.drop(2)
        else -> {
            val country = CALLING[currency] ?: return null
            when {
                digits.startsWith("0") -> country + digits.drop(1)
                digits.length in 7..10 -> country + digits
                digits.startsWith(country) -> digits
                else -> return null
            }
        }
    }
    return full.takeIf { it.length in 9..15 && !it.startsWith("0") }
}

/** Enough to catch a slip of the finger. Only the mail server knows whether an address is real. */
fun isEmail(text: String): Boolean = text.length <= 140 && Regex("""[^\s@,;<>"]+@[^\s@,;<>"]+\.[^\s@,;<>".]{2,}""").matches(text)
