package mii

/** A currency with 1/100 units. [sign] uses only letters that a PDF reader's own fonts have. [zones] are time zones where it is the usual one. */
class Currency(val code: String, val sign: String, val name: String, vararg val zones: String)

val CURRENCIES = listOf(
    Currency("ZMW", "K", "Zambian kwacha", "Africa/Lusaka"),
    Currency("USD", "$", "US dollar", "America/New_York", "America/Chicago", "America/Denver", "America/Los_Angeles", "America/Phoenix", "Africa/Harare"),
    Currency("EUR", "€", "Euro", "Europe/Paris", "Europe/Berlin", "Europe/Madrid", "Europe/Rome", "Europe/Amsterdam", "Europe/Brussels", "Europe/Dublin", "Europe/Lisbon", "Europe/Vienna"),
    Currency("GBP", "£", "British pound", "Europe/London"),
    Currency("AED", "AED ", "UAE dirham", "Asia/Dubai"),
    Currency("BWP", "P", "Botswana pula", "Africa/Gaborone"),
    Currency("CDF", "FC", "Congolese franc", "Africa/Kinshasa", "Africa/Lubumbashi"),
    Currency("ETB", "Br", "Ethiopian birr", "Africa/Addis_Ababa"),
    Currency("GHS", "GHS ", "Ghanaian cedi", "Africa/Accra"),
    Currency("INR", "Rs", "Indian rupee", "Asia/Kolkata", "Asia/Calcutta"),
    Currency("KES", "KSh", "Kenyan shilling", "Africa/Nairobi"),
    Currency("MWK", "MK", "Malawian kwacha", "Africa/Blantyre"),
    Currency("MZN", "MT", "Mozambican metical", "Africa/Maputo"),
    Currency("NAD", "N$", "Namibian dollar", "Africa/Windhoek"),
    Currency("NGN", "NGN ", "Nigerian naira", "Africa/Lagos"),
    Currency("PKR", "PKR ", "Pakistani rupee", "Asia/Karachi"),
    Currency("RWF", "RF", "Rwandan franc", "Africa/Kigali"),
    Currency("SAR", "SAR ", "Saudi riyal", "Asia/Riyadh"),
    Currency("TZS", "TSh", "Tanzanian shilling", "Africa/Dar_es_Salaam"),
    Currency("UGX", "USh", "Ugandan shilling", "Africa/Kampala"),
    Currency("ZAR", "R", "South African rand", "Africa/Johannesburg"),
)

const val HOME_CURRENCY = "ZMW"

/** What the shop's amounts are in. Every amount on screen and on paper is written with it, so there is one for the whole app. */
var currency = HOME_CURRENCY

/** One that is not in the list, from the shop's ERPNext, is written with its code. */
val moneySign: String get() = CURRENCIES.firstOrNull { it.code == currency }?.sign ?: "$currency "

/** What a new shop in this time zone most likely uses. It can choose another until its first sale. */
fun usualCurrency(zone: String): String = CURRENCIES.firstOrNull { zone in it.zones }?.code ?: HOME_CURRENCY

/**
 * What a phone has to know about its shop besides the records. With [items], ERPNext decides what is sold and for how much;
 * with [stock], it also says how many are left. With [email], the server may e-mail bills for this shop.
 */
data class Rules(val currency: String = HOME_CURRENCY, val items: Boolean = false, val stock: Boolean = false, val plan: Plan = Plan(), val email: Boolean = false)

/**
 * What the shop pays, and what may be done with its data in return. The server says so with every exchange. [ask] is true
 * when the shop still has to choose, and [counts] when it agreed that the use of the app is counted.
 */
data class Plan(val name: String? = null, val ask: Boolean = false, val waiting: Boolean = false, val until: String? = null, val counts: Boolean = false)
