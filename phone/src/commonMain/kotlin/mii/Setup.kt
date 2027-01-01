package mii

/**
 * How far this device is with being set up, which it is only once. A device that had Mii before there was a setup is [isOld]
 * and is never stopped by it: its sales were made under other rules.
 */
data class Setup(val isOld: Boolean = false, val isDone: Boolean = false, val needsCode: Boolean = false, val needsSync: Boolean = false) {
    fun text(): String = listOfNotNull("old".takeIf { isOld }, "done".takeIf { isDone }, "code".takeIf { needsCode }, "sync".takeIf { needsSync }, "new".takeIf { this == Setup() }).joinToString(",")
}

fun setupFrom(text: String): Setup = text.split(",").let { Setup("old" in it, "done" in it, "code" in it, "sync" in it) }

/** What stands between whoever opens Mii and the till. */
enum class Door {
    /** Nobody is signed in. */
    LOCKED,
    /** Join a shop, register one, or bring one back. */
    WELCOME,
    /** There is a shop, and nobody yet who sells in it here. */
    PERSON,
    /** The recovery code of a shop that was just registered was not kept yet. */
    CODE,
    /** What the shop has is not all here yet. */
    SYNC,
    OPEN,
}

/** An invitation in a QR code is a link, so that the camera of a phone without Mii leads to where it gets Mii. */
fun inviteLink(server: String, code: String): String = "$server/pos#join=${code.filter { it.isDigit() }}"

private val DIGITS = Regex("""\d{8}""")

/**
 * The code in what was scanned, or null when it is no invitation at all. Fails when it is for a shop on another server than
 * [server], because this app would ask the wrong one and say that the code is old.
 */
fun inviteIn(scanned: String, server: String): String? {
    val text = scanned.trim()
    if (DIGITS.matches(text)) return text
    val code = text.substringAfter("#join=", "").takeIf { DIGITS.matches(it) } ?: return null
    val from = text.substringBefore("/pos#join=")
    require(from.substringAfter("//").equals(server.substringAfter("//"), ignoreCase = true)) { "That shop is on ${from.substringAfter("//").take(60)}, and this is ${server.substringAfter("//")}." }
    return code
}

/** The sales that only this device has, without the open ones of walk-ins, which stay here until they are paid or get a name. */
fun unsyncedSales(shop: Shop, state: SyncState): Int = waiting(shop, state).count { it.key.kind == "sale" }

/** Open sales without a name. They are on no other device. */
fun heldSales(shop: Shop): Int = shop.openSales.count { it.customerId == WALK_IN }

/** What is in a backup, in a few lines, to see whether it is the right one before it is restored. [day] writes the day of a time. */
fun Backup.about(day: (Long) -> String): List<String> {
    fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"
    val closed = shop.sales.values.filter { !it.isOpen }
    val sign = CURRENCIES.firstOrNull { it.code == currency }?.sign ?: "$currency "
    val total = sign + formatMoney(closed.sumOf { it.total }).removePrefix(moneySign)
    return listOfNotNull(
        "${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")}",
        if (closed.isEmpty()) null else "$total sold, last on ${day(closed.maxOf { it.closedAt!! })}",
        (shop.sales.size - closed.size).takeIf { it > 0 }?.let { "${count(it, "sale")} still open" },
    )
}

/** The small drawings on the first pages, as the path of an SVG of 24 by 24. */
object Sign {
    const val SCAN = "M3 9V4h5 M16 4h5v5 M21 15v5h-5 M8 20H3v-5 M8 12h8"
    const val SHOP = "M3 10l2-6h14l2 6 M4 10v10h16V10 M3 10q2 5 6 0q3 5 6 0q4 5 6 0 M10 20v-5h4v5"
    const val KEY = "M9 14a5 5 0 1 1 3 3l-6 5H2v-4z M16 8h.1"
    const val FILE = "M4 3h10l6 6v12H4z M14 3v6h6 M12 17v-5m-3 3 3-3 3 3"
}
