package mii

import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import kotlin.math.roundToInt

private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private fun percent(part: Int, of: Int) = if (of == 0) "–" else "${(part * 100.0 / of).roundToInt()}%"

private fun money(amount: Double, code: String): String {
    val sign = CURRENCIES.firstOrNull { it.code == code }?.sign ?: "$code "
    val whole = amount.roundToInt().toString().reversed().chunked(3).joinToString(",").reversed()
    return sign + whole
}

/** A price keeps its cents. */
private fun price(amount: Double, code: String): String {
    val cents = (amount * 100).roundToInt()
    return money((cents / 100).toDouble(), code) + if (cents % 100 == 0) "" else "." + (cents % 100).toString().padStart(2, '0')
}

/** One bar for each row, with its value written next to it, so nothing depends on reading a length or a colour. */
private fun Element.bars(rows: List<Triple<String, Double, String>>, most: Double = rows.maxOfOrNull { it.second } ?: 0.0) = el("table", "bars") {
    for ((name, value, text) in rows) el("tr") {
        el("th", text = name) { setAttribute("scope", "row") }
        el("td", "bar") { el("i") { style.width = if (most > 0) "${value / most * 100}%" else "0" } }
        el("td", "amount", text)
    }
}

private fun Element.part(title: String, about: String, build: HTMLElement.() -> Unit) = el("section", "part") {
    setAttribute("aria-label", title)
    el("h2", text = title)
    el("p", "note", about)
    build()
}

fun Element.insights(all: dynamic, period: Int, choose: (Int) -> Unit) {
    el("h1", text = "Insights")
    val shops = all.shops as Int
    el("p", "note", "Only shops that agreed to it, all together: ${some(shops, "shop")} now.")
    if (shops == 0) {
        el("p", text = "There is nothing to show yet. A shop is counted once it has chosen a plan that allows it.")
        return
    }
    if (shops < 10) el("p", "note", "With so few shops, one of them can change every number here.")

    part("Do shops stay?", "Shops that still sold this long after their first sale.") {
        bars(list(all.stay).map {
            val of = it.of as Int
            val part = it.shops as Int
            Triple("${it.days} days", if (of == 0) 0.0 else part * 1.0 / of, if (of == 0) "Too early" else "${percent(part, of)}, $part of $of")
        }, 1.0)
    }
    part("Where do they get stuck?", "How many shops got to each step.") {
        bars(list(all.stuck).map { Triple(it.step as String, (it.shops as Int).toDouble(), "${it.shops}") }, shops.toDouble())
    }
    part("What do shops that stay use?", "Of the shops that made a sale, how many sold in the last 14 days. It shows what goes together, not what causes it.") {
        el("div", "wide-table") {
            el("table", "grid-table") {
                el("tr") { for (h in listOf("Feature", "Shops using it", "Still selling", "Still selling without it")) el("th", text = h) { setAttribute("scope", "col") } }
                for (f in list(all.features).sortedByDescending { it.with as Int }) el("tr") {
                    el("th", text = f.name as String) { setAttribute("scope", "row") }
                    el("td", text = "${f.with}")
                    el("td", text = percent(f.with_still as Int, f.with as Int))
                    el("td", text = percent(f.without_still as Int, f.without as Int))
                }
            }
        }
    }

    el("div", "row period") {
        el("h2", text = "In the last")
        el("div", "pills") {
            for ((days, title) in listOf(30 to "30 days", 90 to "90 days", 0 to "All time")) button(title, if (days == period) "pill on" else "pill") { choose(days) }.setAttribute("aria-pressed", "${days == period}")
        }
    }
    val s = all.selling
    val sales = s.sales as Int
    if (sales == 0) el("p", "note", "No sales in this time.")
    else {
        val code = s.currency as String
        el("p", text = "${some(sales, "sale")}, ${money(s.average as Double, code)} on average.")
        part("Busiest hours", "Sales by the hour they were closed.") {
            val hours = list(s.hours).map { it as Int }
            val first = hours.indexOfFirst { it > 0 }
            val last = hours.indexOfLast { it > 0 }
            bars((first..last).map { Triple("${it.toString().padStart(2, '0')}:00", hours[it].toDouble(), "${hours[it]}") })
        }
        part("Busiest days", "Sales by the day of the week.") {
            bars(list(s.days).mapIndexed { i, n -> Triple(DAYS[i], (n as Int).toDouble(), "$n") })
        }
        part("How customers pay", (s.waited as Double?).let { if (it == null) "The share of all sales." else "The share of all sales. Half of the late payments came within ${some(maxOf(1, it.roundToInt()), "day")}." }) {
            bars(list(s.paid).map { Triple(it.name as String, (it.sales as Int) * 1.0 / sales, percent(it.sales as Int, sales)) }, 1.0)
        }
        part("What sells", "Sales by category, in $code.") {
            bars(list(s.categories).map { Triple(it.name as String, it.amount as Double, money(it.amount as Double, code)) })
        }
        part("Usual prices", "The middle price of items that at least ${s.enough} shops sell under the same name.") {
            val prices = list(s.prices)
            if (prices.isEmpty()) el("p", text = "No item is sold by that many shops yet.")
            else el("div", "wide-table") {
                el("table", "grid-table") {
                    el("tr") { for (h in listOf("Item", "Usual price", "From", "To", "Shops")) el("th", text = h) { setAttribute("scope", "col") } }
                    for (p in prices) el("tr") {
                        el("th", text = p.item as String) { setAttribute("scope", "row") }
                        for (x in listOf(p.price, p.low, p.high)) el("td", text = price(x as Double, code))
                        el("td", text = "${p.shops}")
                    }
                }
            }
        }
    }
    part("What fails", "How often something failed, by version and kind of phone.") {
        val rows = list(all.failures)
        if (rows.isEmpty()) el("p", text = "Nothing counted in this time.")
        else el("div", "wide-table") {
            el("table", "grid-table") {
                el("tr") { for (h in listOf("Version", "Phone", "Failed", "Screens opened", "Shops")) el("th", text = h) { setAttribute("scope", "col") } }
                for (f in rows) el("tr") {
                    el("th", text = (f.version as String).ifEmpty { "Before 0.10.0" }) { setAttribute("scope", "row") }
                    el("td", text = (f.device as String).ifEmpty { "–" })
                    for (n in listOf(f.failed, f.used, f.shops)) el("td", text = "$n")
                }
            }
        }
    }
}
