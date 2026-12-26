package mii

/** An item with this instead of a tax is sold without any. */
const val NO_TAX = "-"

/**
 * A tax that the shop charges, such as VAT. [rate] is in hundredths of a percent, so 16% is 1600. With [included] the
 * prices have it in them already, otherwise it comes on top. The [usual] one is on every item that does not say otherwise.
 */
data class Tax(
    val id: String,
    val name: String,
    val rate: Int,
    val included: Boolean = true,
    val usual: Boolean = false,
    val disabled: Boolean = false,
) {
    val label: String get() = "$name ${formatRate(rate)}"

    fun onLine() = LineTax(name, rate, included)
}

/** The tax as it was when the item was sold. A later change of the shop's taxes must not change old sales. */
data class LineTax(val name: String, val rate: Int, val included: Boolean) {
    val label: String get() = "$name ${formatRate(rate)}"

    /** The tax on this much, or in it, rounded once for the whole sale. */
    fun on(amount: Money): Money = if (included) amount - divide(amount * 10_000, 10_000L + rate) else divide(amount * rate, 10_000)
}

/** Rounds halves up. Amounts here are never negative. */
private fun divide(a: Long, b: Long): Long = (a + b / 2) / b

fun formatRate(rate: Int): String = "${rate / 100}" + (rate % 100).let { if (it == 0) "" else "." + it.toString().padStart(2, '0').trimEnd('0') } + "%"

/** Reads "16", "16%" or "7.5". Returns null for anything else, and for more than 100. */
fun parseRate(text: String): Int? {
    val clean = text.trim().removeSuffix("%").trim()
    if (!Regex("""\d{1,3}(\.\d{1,2})?""").matches(clean)) return null
    val parts = clean.split(".")
    return (parts[0].toInt() * 100 + (parts.getOrNull(1)?.padEnd(2, '0')?.toInt() ?: 0)).takeIf { it <= 10_000 }
}

val Shop.activeTaxes: List<Tax> get() = taxes.values.filter { !it.disabled }.sortedWith(compareBy({ !it.usual }, { it.label.lowercase() }, { it.id }))

val Shop.usualTax: Tax? get() = activeTaxes.firstOrNull { it.usual }

/** The tax a new sale of this item gets. */
fun Shop.taxOf(item: Item): Tax? = when (item.tax) {
    NO_TAX -> null
    "" -> usualTax
    else -> taxes[item.tax]?.takeIf { !it.disabled }
}

/**
 * Adds or changes a tax. The first one is the usual one, and there is only one usual one at a time. Prices either have
 * tax in them or they don't, so that goes for all taxes. Items in open sales keep the tax they were added with.
 */
fun Shop.saveTax(tax: Tax): Shop {
    val clean = tax.copy(name = tax.name.trim(), usual = !tax.disabled && (tax.usual || activeTaxes.none { it.usual && it.id != tax.id }))
    require(clean.name.isNotEmpty()) { "Enter a name, like VAT" }
    require(clean.rate in 1..10_000) { "Enter the rate, like 16" }
    require(activeTaxes.none { it.id != clean.id && !clean.disabled && it.label.equals(clean.label, ignoreCase = true) }) { "${clean.label} is already set up" }
    val others = taxes.mapValues { (_, other) -> other.copy(included = clean.included, usual = other.usual && !clean.usual) }
    return copy(taxes = others + (clean.id to clean))
}

/** How much of each tax is in these sales, the largest first. */
fun taxesIn(sales: List<Sale>): List<Pair<LineTax, Money>> =
    sales.flatMap { it.taxes }.groupBy({ it.first }, { it.second }).map { (tax, sums) -> tax to sums.sum() }.sortedByDescending { it.second }

/** Spaces and commas both separate barcodes. */
fun cleanBarcodes(text: String): String = text.split(' ', ',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ")

/** An American 12-digit code is the same as a 13-digit one with a zero in front, and scanners give either. */
internal fun sameBarcode(a: String, b: String) = a.equals(b, ignoreCase = true) || (isNumber(a) && isNumber(b) && minOf(a.length, b.length) == 12 && a.padStart(13, '0') == b.padStart(13, '0'))

private fun isNumber(text: String) = text.all { it in '0'..'9' }
