package mii

/** An [admin] may also change bills that are owed, buy stock, take back what was spent, and decide about users and settings. */
data class User(val id: String, val name: String, val salt: String, val pinHash: String, val admin: Boolean = true)

/** What the till tells the screens about things that nobody on this phone asked for. */
interface Screen {
    /** Something to show changed on another phone or on the server. */
    fun changed()

    /** This phone was taken out of the shop [name]. */
    fun cutOff(name: String)

    /** The users were removed on the server, so nobody is signed in any more. */
    fun usersForgotten()

    /** Another phone took money for the same sale. */
    fun paidTwice(text: String)

    /** Something that was left to happen by itself did not work out. */
    fun failed(text: String) = Unit
}

/** A backup file that was read in full, and has not replaced anything yet. */
class Backup(val shop: Shop, val currency: String)

/**
 * The till without its screens: who is signed in, the shop, how it is stored, and how it is shared. Every version of the
 * app uses this one. Whatever changes the shop has to run in [Device.inTurn] or be a block that already does.
 */
class Till(private val device: Device, private val screen: Screen) {
    val server = Server(device)
    var shop = Shop()
        private set
    var users = listOf<User>()
        private set

    /** Who is signed in. */
    var user: User? = null
        private set
    var team: Team? = null
        private set
    var rules = Rules()
        private set
    var sync = SyncState()
        private set
    val sharer = Sharer(device) { share() }

    /** What happens by itself after a payment on this phone, which is the one that knows its printer. */
    var receipts = Receipts()
        private set
    /** The links to live bills that this phone made, by sale. */
    var links = emptyMap<String, BillLink>()
        private set
    /** Receipts that still have to be e-mailed. */
    var mails = emptyList<Mail>()
        private set
    private val errands = Errands(device) { errand() }

    /** How far this device is with being set up. */
    var setup = Setup()
        private set

    val isAdmin: Boolean get() = user?.admin == true

    /** What has to happen before this device can sell. */
    val door: Door get() = when {
        users.isNotEmpty() && user == null -> Door.LOCKED
        team == null && !setup.isOld && (!setup.isDone || device.mustShare) -> Door.WELCOME
        users.isEmpty() -> Door.PERSON
        setup.needsCode -> Door.CODE
        setup.needsSync -> Door.SYNC
        else -> Door.OPEN
    }

    private fun adminOnly() = require(isAdmin) { "Only an admin can do this" }

    /** The last request from the server to remove this phone's users that was carried out. */
    private var forgot: String? = null

    /** How often each part of the app was used since the last exchange. Only counted once the shop has agreed to it. */
    private val counts = mutableMapOf<String, Int>()
    /** What is on its way to the server. */
    private var counting = emptyMap<String, Int>()

    /** Opens the storage, and makes it ready on a new phone or after an update. */
    suspend fun open() {
        val version = (device.sql(listOf(Sql("schema", "PRAGMA user_version")))[0][0][0] as Number).toInt()
        migrate(version).let { if (it.isNotEmpty()) device.sql(it) }
        load()
        device.sql(listOf(setupSetting(setup)))
        if (WALK_IN !in shop.customers) {
            setRules(Rules(usualCurrency(device.zone)))
            save(shop.copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"))))
        }
        wake()
    }

    private suspend fun load() {
        val rows = device.sql((SHOP_TABLES + "user").map { Sql(it, "SELECT * FROM $it") })
        shop = shopFrom(rows)
        users = rows.last().map { User(it[0] as String, it[1] as String, it[2] as String, it[3] as String, (it[4] as Number).toInt() == 1) }
        val (settings, pending, revs) = device.sql(listOf("setting", "sync_pending", "sync_rev").map { Sql(it, "SELECT * FROM $it") })
        val setting = settings.associate { it[0] as String to it[1] as String }
        team = setting["token"]?.let { Team(setting["shop"] ?: "", setting["phone"] ?: "", it) }
        forgot = setting["forgot"]
        // Whoever used this device before there was a setup goes on as before.
        val used = users.isNotEmpty() || team != null || shop.items.isNotEmpty() || shop.sales.isNotEmpty()
        setup = setting["setup"]?.let(::setupFrom) ?: Setup(isOld = used)
        rules = Rules(setting["currency"] ?: HOME_CURRENCY, setting["erpnext"].orEmpty().contains("items"), setting["erpnext"].orEmpty().contains("stock"), email = setting["email"] == "1")
        currency = rules.currency
        sync = syncFrom(pending, revs, setting["cursor"], device::fromJson)
        receipts = receiptsFrom(setting["receipts"])
        val (made, waiting) = device.sql(listOf("bill_link", "mail").map { Sql(it, "SELECT * FROM $it") })
        links = made.map { BillLink(it[0] as String, it[1] as String, it[2] as String, it[3] as String, it[4] as String, (it[5] as Number).toLong(), it[6] as String) }.associateBy { it.saleId }
        mails = waiting.map { Mail(it[0] as String, it[1] as String, (it[2] as String).split(" "), it[3] as String, (it[4] as Number).toLong()) }
    }

    fun stamp() = Stamp(device.newId(), device.now(), user?.name ?: "")

    suspend fun save(next: Shop) {
        store(next, if (team == null) sync else sync.noting(shop, next))
        if (team != null) sharer.soon()
    }

    /** Stores the shop and what is left to share in one go, so that the two always match. */
    private suspend fun store(next: Shop, state: SyncState, more: List<Sql> = emptyList()) {
        val sql = changes(shop, next) + syncChanges(sync, state, device::toJson) + more
        if (sql.isNotEmpty()) device.sql(sql)
        // Not at each tap: whoever looks at the bill need not see every one of them.
        if (links.keys.any { shop.sales[it] != next.sales[it] }) errands.soon(1_500)
        shop = next
        sync = state
    }

    private fun setting(name: String, value: String) = Sql("setting", "INSERT OR REPLACE INTO setting VALUES (?,?)", listOf(name, value))

    private fun setupSetting(new: Setup) = setting("setup", new.text())

    private suspend fun setSetup(new: Setup) {
        if (new == setup) return
        device.sql(listOf(setupSetting(new)))
        setup = new
    }

    private suspend fun setRules(new: Rules) {
        if (new == rules) return
        val erpnext = listOfNotNull("items".takeIf { new.items }, "stock".takeIf { new.stock }).joinToString(",")
        device.sql(listOf(setting("currency", new.currency), setting("erpnext", erpnext), setting("email", if (new.email) "1" else "0")))
        rules = new
        currency = new.currency
    }

    /** Chooses the currency, which can only be done before the first sale. */
    suspend fun chooseCurrency(code: String) = setRules(team?.let { server.shopCurrency(it, code) } ?: Rules(code))

    /** Agrees to the plan [title] for the whole shop. */
    suspend fun choosePlan(title: String) = setRules(server.choosePlan(checkNotNull(team), title, user?.name ?: ""))

    // Users

    /** Fails when nobody could be added with this [name] and [pin]. */
    fun checkUser(name: String, pin: String) {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Enter a name" }
        require(users.none { it.name.equals(clean, ignoreCase = true) }) { "$clean is already a user" }
        requirePin(pin)
    }

    suspend fun addUser(name: String, pin: String, admin: Boolean = false): User {
        if (users.isNotEmpty()) adminOnly()
        checkUser(name, pin)
        val clean = name.trim()
        val id = device.newId()
        // Without an admin nobody could ever add one.
        val new = User(id, clean, id, device.hashPin(pin, id), admin || users.none { it.admin })
        device.sql(listOf(Sql("user", "INSERT INTO user VALUES (?,?,?,?,?)", listOf(new.id, new.name, new.salt, new.pinHash, if (new.admin) 1 else 0))))
        users = users + new
        return new
    }

    private suspend fun change(new: User, sql: Sql) {
        device.sql(listOf(sql))
        users = users.map { if (it.id == new.id) new else it }
        if (user?.id == new.id) user = new
    }

    /** Everyone may change their own PIN. Somebody else's would let them in as that person. */
    suspend fun setPin(old: User, pin: String) {
        if (old.id != user?.id) adminOnly()
        requirePin(pin)
        val salt = device.newId()
        val new = users.first { it.id == old.id }.copy(salt = salt, pinHash = device.hashPin(pin, salt))
        change(new, Sql("user", "UPDATE user SET salt = ?, pin_hash = ? WHERE id = ?", listOf(new.salt, new.pinHash, new.id)))
    }

    private fun keepsAdmin(without: User) = require(users.any { it.admin && it.id != without.id }) { "Make someone else an admin first" }

    suspend fun setAdmin(who: User, yes: Boolean) {
        adminOnly()
        if (!yes) keepsAdmin(who)
        change(users.first { it.id == who.id }.copy(admin = yes), Sql("user", "UPDATE user SET admin = ? WHERE id = ?", listOf(if (yes) 1 else 0, who.id)))
    }

    suspend fun removeUser(who: User) {
        adminOnly()
        keepsAdmin(who)
        device.sql(listOf(Sql("user", "DELETE FROM user WHERE id = ?", listOf(who.id))))
        users = users.filter { it.id != who.id }
    }

    /** Adds the first user of this phone, who can start at once. */
    suspend fun addFirstUser(name: String, pin: String) {
        user = addUser(name, pin, admin = true)
        // So that the others in the shop see whose device it is. It works without, as with a server that can't do this yet.
        val team = team ?: return
        if (!setup.isOld) device.start({}) { server.namePhone(team, "${name.trim()}'s ${device.name ?: "computer"}") }
    }

    /** Signs [who] in if the PIN is right. */
    suspend fun signIn(who: User, pin: String): Boolean {
        val right = device.hashPin(pin, who.salt) == who.pinHash
        if (right) user = who
        return right
    }

    fun signOut() { user = null }

    // Selling

    /**
     * Closes the sale as it was [shown] when the payment was chosen. Null when another phone has added to it or closed it
     * in the meantime, and then nothing is recorded.
     */
    suspend fun pay(shown: Sale, methodId: String): Sale? = close(shown, if (methodId == UNPAID) shown.total else 0) { pay(it, methodId, device.now(), user?.name ?: "") }

    /** The same for a sale that was paid in one or several ways. */
    suspend fun pay(shown: Sale, paid: List<Payment>): Sale? = close(shown) { pay(it, paid, device.now(), user?.name ?: "") }

    private suspend fun close(shown: Sale, owed: Money = 0, how: Shop.(String) -> Shop): Sale? {
        val current = shop.sales[shown.id]
        if (current == null || !current.isOpen || current.lines != shown.lines) return null
        // Over a customer's limit, an admin decides.
        if (!isAdmin) shop.overLimit(current.customerId, owed)?.let { throw IllegalArgumentException(it) }
        save(shop.how(current.id))
        return current
    }

    /** Closes a sale of which only a part is paid now. */
    suspend fun payPart(shown: Sale, paid: List<Payment>): Sale? = close(shown, shown.total - paid.sumOf { it.amount }) { payPart(it, paid, device.now(), user?.name ?: "", device.newId()) }

    /** Records money for a bill that was [shown] as owed, all of it or a part. False when another phone changed or settled it in the meantime. */
    suspend fun settle(shown: Sale, paid: List<Payment>, id: String = device.newId()): Boolean {
        val current = shop.sales[shown.id]
        if (current == null || !current.isUnpaid || current.lines != shown.lines || current.installments != shown.installments) return false
        save(shop.settle(shown.id, paid, device.now(), user?.name ?: "", id))
        return true
    }

    /** Takes one amount for all that a customer owes. Returns what undoes it. */
    suspend fun payBills(customerId: String, amount: Money, methodId: String): String = stamp().let { save(shop.payBills(customerId, amount, methodId, it)); it.id }

    suspend fun undoPayment(id: String) = save(shop.undoPayment(id))

    /** Takes back a payment that was recorded by mistake. */
    suspend fun cancelInstallment(saleId: String, id: String) { adminOnly(); save(shop.cancelInstallments(saleId) { it.id == id }) }

    suspend fun saveCredit(customerId: String, limit: Money?, days: Int?) { adminOnly(); save(shop.saveCredit(customerId, limit, days)) }

    /** Changes a bill that is still owed. False when another phone changed or settled it in the meantime. */
    suspend fun editBill(shown: Sale, lines: List<Line>): Boolean {
        adminOnly()
        val current = shop.sales[shown.id]
        if (current == null || !current.isUnpaid || current.lines != shown.lines) return false
        save(shop.editBill(shown.id, lines, stamp()))
        return true
    }

    // Buying and spending

    suspend fun buy(supplier: String, reference: String, lines: List<PurchaseLine>, methodId: String) {
        adminOnly()
        require(!rules.stock) { "ERPNext keeps the stock. Receive it there." }
        save(shop.buy(supplier, reference, lines, methodId, stamp()))
    }

    suspend fun cancelPurchase(id: String) { adminOnly(); save(shop.cancelPurchase(id)) }

    suspend fun payPurchase(id: String, methodId: String, amount: Money = shop.leftOf(shop.purchases.getValue(id))) { adminOnly(); save(shop.payPurchase(id, methodId, stamp(), amount)) }

    suspend fun paySupplier(name: String, amount: Money, methodId: String) { adminOnly(); save(shop.paySupplier(name, amount, methodId, stamp())) }

    suspend fun cancelSupplierPayment(id: String) { adminOnly(); save(shop.cancelSupplierPayment(id)) }

    suspend fun saveSupplier(old: String, name: String, phone: String, email: String, note: String) {
        adminOnly()
        save(shop.saveSupplier(old, Supplier(shop.supplier(old)?.id ?: device.newId(), name, phone, email, note)))
    }

    suspend fun returnGoods(purchaseId: String, lines: List<PurchaseLine>, methodId: String) { adminOnly(); stockIsHere(); save(shop.returnGoods(purchaseId, lines, methodId, stamp())) }

    suspend fun cancelReturn(id: String) { adminOnly(); stockIsHere(); save(shop.cancelReturn(id)) }

    suspend fun attach(purchaseId: String, image: String) { adminOnly(); save(shop.attach(purchaseId, image, stamp())) }

    suspend fun detach(photoId: String) { adminOnly(); save(shop.detach(photoId)) }

    // Counting

    private fun stockIsHere() = require(!rules.stock) { "ERPNext keeps the stock. Change it there." }

    /** Starts a count, or keeps what was entered so far. Anyone may count. */
    suspend fun saveCount(count: Count) { stockIsHere(); save(shop.saveCount(count, device.now())) }

    /** An admin approves their own count at once. Everyone else's waits for one. */
    suspend fun finishCount(count: Count) {
        stockIsHere()
        val kept = shop.saveCount(count, device.now())
        save(if (isAdmin) kept.approveCount(count.id, user?.name ?: "", device.now()) else kept.sendCount(count.id))
    }

    suspend fun approveCount(id: String) { adminOnly(); stockIsHere(); save(shop.approveCount(id, user?.name ?: "", device.now())) }

    suspend fun returnCount(id: String) { adminOnly(); save(shop.returnCount(id)) }

    /** Anyone may drop a count of their own that nobody approved yet. */
    suspend fun cancelCount(id: String) {
        val count = shop.counts.getValue(id)
        if (count.isOver || count.owner != user?.name) adminOnly()
        save(shop.cancelCount(id, user?.name ?: "", device.now()))
    }

    suspend fun lose(code: String, qty: Int, reason: String, note: String) { stockIsHere(); save(shop.lose(code, qty, reason, note, stamp())) }

    suspend fun cancelLoss(id: String) { adminOnly(); stockIsHere(); save(shop.cancelLoss(id)) }

    suspend fun saveLow(code: String, low: Int?, orderQty: Int) { adminOnly(); save(shop.saveLow(code, low, orderQty)) }

    /** Anyone at the till may take petty cash out, because they answer for the drawer. Only an admin can take it back. */
    suspend fun spend(category: String, note: String, amount: Money, methodId: String) = save(shop.spend(category, note, amount, methodId, stamp()))

    suspend fun cancelExpense(id: String) { adminOnly(); save(shop.cancelExpense(id)) }

    /** Puts cash in the drawer of whoever is signed in, or with less than 0, takes it out. */
    suspend fun moveCash(amount: Money, why: String, note: String) = save(shop.moveCash(amount, why, note, stamp()))

    /** As long as their shift is open, people can correct their own mistake. */
    suspend fun cancelCash(id: String) {
        val move = shop.cash.getValue(id)
        if (shop.openShift(user?.name ?: "")?.let { move in shop.cashMoves(it) } != true) adminOnly()
        save(shop.cancelCash(id))
    }

    // Fi, which keeps the books. The server sends to it, so that it happens once and not from each phone.

    private fun shared(): Team { adminOnly(); return requireNotNull(team) { "Share this shop first" } }

    suspend fun fiStatus(): Fi = server.fiStatus(shared())

    /** [link] is the one-time link from Fi. With [past], what is here already goes there too. */
    suspend fun fiConnect(link: String, expenses: Boolean, purchases: Boolean, past: Boolean): Fi {
        require(link.isNotBlank()) { "Paste the link from Fi" }
        return server.fiConnect(shared(), link.trim(), expenses, purchases, past)
    }

    suspend fun fiUse(expenses: Boolean, purchases: Boolean): Fi = server.fiUse(shared(), expenses, purchases)

    suspend fun fiRetry(): Fi = server.fiRetry(shared())

    suspend fun fiDisconnect(): Fi = server.fiDisconnect(shared())

    /** Sends the sums of a day, week or month to Fi. Sent again, they replace what is there. */
    suspend fun fiReport(span: Span) {
        val team = shared()
        require(!rules.stock) { "ERPNext keeps the stock and what it cost. Use its reports." }
        require(span.period != Period.ALL) { "Choose a day, a week or a month" }
        server.fiReport(team, span.period.name.lowercase(), device.dateTime(span.from).first, device.dateTime(span.until - 1).first, shop.finances(span).toFi())
    }

    // Bills that go out

    suspend fun setReceipts(new: Receipts) {
        adminOnly()
        device.sql(listOf(setting("receipts", new.text())))
        receipts = new
    }

    fun billOf(sale: Sale): Bill = shop.bill(sale, team?.shop ?: "", device::dateTime)

    private fun shownOf(sale: Sale) = device.toJson(billOf(sale).toDoc())

    /** The link that is there for this sale and still works. */
    fun linkOf(sale: Sale): BillLink? = links[sale.id]?.takeIf { it.isFor(sale) && device.now() - it.at < LINK_TIME }

    /**
     * The link to this sale's bill, which this phone keeps up to date from now on. The server only gets the bill locked, as
     * with a report. Null when this phone can't lock it.
     */
    suspend fun liveLink(sale: Sale): BillLink? {
        linkOf(sale)?.let { errands.soon(0); return it }
        val secret = device.newId().replace("-", "")
        val shown = shownOf(sale)
        val sealed = device.seal(shown, secret) ?: return null
        val made = server.keepReport(sealed, secret)
        val link = BillLink(sale.id, sale.customerId, made.id, secret, made.stop, device.now(), shown)
        device.sql(listOf(Sql("bill_link", "INSERT OR REPLACE INTO bill_link VALUES (?,?,?,?,?,?,?)", link.row())))
        links = links + (sale.id to link)
        errands.soon(1_500) // the sale may have changed while the link was made
        return link
    }

    suspend fun stopLink(link: BillLink) {
        server.stopReport(link.id, link.stop)
        drop(link)
    }

    private suspend fun drop(link: BillLink) {
        device.sql(listOf(Sql("bill_link", "DELETE FROM bill_link WHERE sale = ? AND id = ?", listOf(link.saleId, link.id))))
        if (links[link.saleId]?.id == link.id) links = links - link.saleId
    }

    /** Has the server e-mail these. What could not be sent for lack of a connection can be given again: nobody gets it twice. */
    suspend fun email(letters: List<Letter>): List<Posted> {
        val team = checkNotNull(team) { "Share this shop first" }
        val done = mutableListOf<Posted>()
        for (some in letters.chunked(10)) try {
            done += server.emailBills(team, some)
        } catch (e: Refused) {
            done += some.map { Posted(it.key, false, e.message ?: "That did not work", e.reason in setOf("offline", "server", "busy")) }
        }
        return done
    }

    /** E-mails the receipt of a sale that was just paid, once there is a connection and nobody has undone it. */
    suspend fun mailReceipt(sale: Sale) {
        val mail = Mail("paid-${sale.id}-${sale.paidAt}", sale.customerId, listOf(sale.id), usualMessage(BillState.PAID), device.now())
        device.sql(listOf(Sql("mail", "INSERT OR REPLACE INTO mail VALUES (?,?,?,?,?)", listOf(mail.key, mail.customerId, mail.sales.joinToString(" "), mail.message, mail.at))))
        mails = mails.filter { it.key != mail.key } + mail
        errands.soon(UNDO_TIME)
    }

    private suspend fun drop(mail: Mail) {
        device.sql(listOf(Sql("mail", "DELETE FROM mail WHERE id = ?", listOf(mail.key))))
        mails = mails.filter { it.key != mail.key }
    }

    /** The app is on the screen again, or the connection came back. */
    fun wake() { if (links.isNotEmpty() || mails.isNotEmpty()) errands.soon(0) }

    /** Does what is left for the server. One thing that fails does not keep the others from happening. */
    private suspend fun errand(): Int? {
        var problem: Refused? = null
        for (link in links.values.toList()) try { bringUpToDate(link) } catch (e: Refused) { problem = e }
        var next: Int? = null
        for (mail in mails) try {
            send(mail)?.let { next = minOf(it, next ?: it) }
        } catch (e: Refused) {
            problem = e
        }
        problem?.let { throw it }
        return next
    }

    private suspend fun bringUpToDate(link: BillLink) {
        val sale = shop.sales[link.saleId]
        // Joined with another bill, or given to somebody else: whoever has the link must not see that one.
        if (sale == null || !link.isFor(sale)) return stopLink(link)
        if (device.now() - link.at > LINK_TIME) return drop(link)
        val shown = shownOf(sale)
        if (shown == link.shown && sale.customerId == link.customerId) return
        if (shown != link.shown) try {
            server.changeReport(link.id, link.stop, device.seal(shown, link.secret) ?: return)
        } catch (e: Refused) {
            if (e.reason == "gone") return drop(link)
            throw e
        }
        val new = link.copy(customerId = sale.customerId, shown = shown, at = device.now())
        if (links[link.saleId]?.id != link.id) return // stopped meanwhile
        device.sql(listOf(Sql("bill_link", "INSERT OR REPLACE INTO bill_link VALUES (?,?,?,?,?,?,?)", new.row())))
        links = links + (link.saleId to new)
    }

    /** Returns how long to wait before another try, or null when this one is over. */
    private suspend fun send(mail: Mail): Int? {
        val waited = device.now() - mail.at
        val sales = mail.sales.mapNotNull { shop.sales[it] }
        if (team == null || sales.size < mail.sales.size || sales.any { it.parts.isEmpty() || it.customerId != mail.customerId }) { drop(mail); return null }
        if (waited < UNDO_TIME) return (UNDO_TIME - waited).toInt()
        val name = shop.customers[mail.customerId]?.name ?: "the customer"
        val problem = if (!sales.all { sync.hasSale(it.id) } || Key("customer", mail.customerId) in sync.pending) "It was not shared with the server." else {
            val done = email(listOf(Letter(mail.key, mail.customerId, mail.sales, mail.message, billOf(sales.single()).asPdf(name)))).single()
            if (done.sent) { drop(mail); return null }
            if (!done.wait) { drop(mail); screen.failed("No receipt went to $name. ${done.problem}"); return null }
            done.problem
        }
        // Soon at first, as a sale is shared within seconds, and then without hurry.
        if (waited < MAIL_TIME) return if (waited < 60_000) 5_000 else 60_000
        drop(mail)
        screen.failed("No receipt went to $name. $problem")
        return null
    }

    // Sharing

    /** Counts that a part of the app was used, if the shop agreed to that. */
    fun note(what: String) {
        if (team != null && rules.plan.counts) counts[what] = (counts[what] ?: 0) + 1
    }

    private fun use(): Doc? {
        if (!rules.plan.counts) { counts.clear(); counting = emptyMap(); return null }
        counting = counts.filterValues { it > 0 }
        if (counting.isEmpty()) return null
        return mapOf("device" to (device.name ?: "Other"), "version" to APP_VERSION, "counts" to counting)
    }

    /** Sends and receives once. True when there is more to do straight away. */
    private suspend fun share(): Boolean {
        val team = team ?: return false
        var out = emptyList<Outgoing>()
        // Each half waits its turn between the taps. The request itself does not, so a slow connection never holds up selling.
        device.inTurn {
            val (ready, changes) = prepare(shop, sync, 25, device::newId)
            store(shop, ready)
            out = changes
        }
        val answer = try {
            server.exchange(team, sync.cursor, out, use())
        } catch (e: Refused) {
            if (e.reason == "removed") device.inTurn { leaveTeam(); screen.cutOff(team.shop) }
            throw e
        }
        device.inTurn {
            if (this.team != team) return@inTurn
            for ((what, n) in counting) counts[what] = (counts[what] ?: 0) - n
            counting = emptyMap()
            val old = shop
            val (next, state) = settle(shop, sync, answer.accepted, answer.records, answer.cursor, device::newId)
            store(next, state)
            val before = rules
            answer.rules?.let { setRules(it) }
            if (rules != before || changedRecords(old, next).isNotEmpty()) screen.changed()
            old.paidDifferentlyIn(next).firstOrNull()?.let { s ->
                val name = next.customers[s.customerId]?.name
                if (s.over > 0) screen.paidTwice("${formatMoney(s.received)} was taken from $name for a bill of ${formatMoney(s.total)}. Two phones took money?")
                else screen.paidTwice("Another phone recorded ${formatMoney(s.total)} for $name as ${next.methodLabel(s)}. Paid twice?")
            }
            if (answer.forgetUsers != null && answer.forgetUsers != forgot) forgetUsers(answer.forgetUsers)
        }
        val more = answer.more || (out.isNotEmpty() && waiting(shop, sync).isNotEmpty())
        // Everything is here and there, so from now on this device can sell without a connection.
        if (!more && setup.needsSync) device.inTurn {
            if (this.team == team) setSetup(setup.copy(needsSync = false, isDone = true))
            screen.changed()
        }
        return more
    }

    /** Someone removed the users in Mii Settings on the server. Items and sales stay, and the next person adds themselves. */
    private suspend fun forgetUsers(request: String) {
        device.sql(listOf(Sql("user", "DELETE FROM user"), setting("forgot", request)))
        forgot = request
        users = emptyList()
        user = null
        screen.usersForgotten()
    }

    /** The shop's currency stays: its amounts do not change by sharing them. */
    private val clearSharing = listOf("sync_pending", "sync_rev").map { Sql(it, "DELETE FROM $it") } + Sql("mail", "DELETE FROM mail") +
        Sql("setting", "DELETE FROM setting WHERE name NOT IN ('currency', 'receipts', 'setup')")

    /** Starts sharing this shop under [name]. */
    suspend fun startSharing(name: String, phone: String) = enterTeam(server.startTeam(name, phone, currency), made = true)

    /** Registers a new shop from this device, with its first person. What is already on the device becomes part of it. */
    suspend fun register(name: String, retail: Boolean, currency: String, who: String, pin: String) {
        // Before the server makes a shop that nobody could get into.
        if (users.isEmpty()) checkUser(who, pin)
        if (shop.sales.isEmpty() && team == null) setRules(Rules(currency))
        if (receipts.retail != retail) receipts.forRetail(retail).let { device.sql(listOf(setting("receipts", it.text()))); receipts = it }
        startSharing(name, device.name ?: "Computer")
        if (users.isEmpty()) addFirstUser(who, pin)
    }

    /** The recovery code of the shop was written down. */
    suspend fun codeKept() = setSetup(setup.copy(needsCode = false))

    /** Joins a shop with a code from another phone or a recovery code. What this phone already has is added to it. */
    suspend fun joinSharing(code: String, phone: String) = enterTeam(server.joinTeam(code, phone, currency.takeIf { shop.sales.isNotEmpty() }))

    private suspend fun enterTeam(new: Team, made: Boolean = false) {
        // Who could sell already just goes on, while the rest arrives.
        val next = if (setup.isOld || door == Door.OPEN) setup else setup.copy(needsCode = made, needsSync = true)
        device.sql(clearSharing)
        forgot = null
        sync = SyncState()
        mails = emptyList()
        store(shop, SyncState().noting(Shop(), shop), listOf(setting("shop", new.shop), setting("phone", new.phone), setting("token", new.token), setupSetting(next)))
        setup = next
        team = new
        sharer.soon(0)
    }

    suspend fun leaveTeam() {
        sharer.stop()
        val next = setup.copy(needsCode = false, needsSync = false)
        device.sql(clearSharing + setupSetting(next))
        setup = next
        rules = Rules(rules.currency)
        forgot = null
        sync = SyncState()
        mails = emptyList()
        team = null
    }

    /** Puts a copy of a report on the server, locked, and returns the link to it. Null when this phone can't lock it. */
    suspend fun linkTo(report: Summary): ReportLink? {
        val secret = device.newId().replace("-", "")
        val sealed = device.seal(device.toJson(report.toDoc()), secret) ?: return null
        return server.keepReport(sealed, secret)
    }

    // Backup

    suspend fun backup(): String {
        val rows = device.sql(SHOP_TABLES.map { Sql(it, "SELECT * FROM $it") })
        return device.toJson(
            mapOf("app" to "Mii POS", "version" to 1, "currency" to currency, "erpnext" to erpnextDocs(shop, device::dateTime), "tables" to SHOP_TABLES.zip(rows).toMap()),
        )
    }

    /** Reads the file fully, so that a bad file can never replace good data. */
    fun readBackup(text: String): Backup = try {
        val data = device.fromJson(text)
        val tables = data["tables"] as Map<*, *>
        Backup(shopFrom(SHOP_TABLES.map { t -> (tables[t] as List<*>?).orEmpty().map { it as List<*> } }), data["currency"] as String? ?: HOME_CURRENCY)
    } catch (e: Throwable) {
        throw IllegalArgumentException("That file is not a Mii POS backup")
    }

    suspend fun restore(backup: Backup) {
        save(backup.shop)
        setRules(Rules(backup.currency))
        // A phone may go on with it alone. Where a shop has to be shared, it is registered next.
        if (team == null && !setup.isOld && !device.mustShare) setSetup(setup.copy(isDone = true))
    }
}

private const val DAY = 86_400_000L

/** The server drops a link after this much time without a change. */
private const val LINK_TIME = REPORT_DAYS * DAY

/** As long as a payment can be undone with one tap, its receipt does not leave. */
private const val UNDO_TIME = 10_000

/** A receipt that could not be e-mailed for this long is of no use any more. */
private const val MAIL_TIME = 3 * DAY

/** A walk-in who gets a name is still the same person. */
private fun BillLink.isFor(sale: Sale) = customerId == sale.customerId || customerId == WALK_IN

private fun BillLink.row() = listOf(saleId, customerId, id, secret, stop, at, shown)

private fun requirePin(pin: String) = require(Regex("\\d{4}").matches(pin)) { "The PIN must be 4 digits" }
