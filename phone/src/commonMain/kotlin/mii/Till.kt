package mii

data class User(val id: String, val name: String, val salt: String, val pinHash: String)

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
        if (WALK_IN !in shop.customers) {
            setRules(Rules(usualCurrency(device.zone)))
            save(shop.copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"))))
        }
    }

    private suspend fun load() {
        val rows = device.sql((SHOP_TABLES + "user").map { Sql(it, "SELECT * FROM $it") })
        shop = shopFrom(rows)
        users = rows.last().map { User(it[0] as String, it[1] as String, it[2] as String, it[3] as String) }
        val (settings, pending, revs) = device.sql(listOf("setting", "sync_pending", "sync_rev").map { Sql(it, "SELECT * FROM $it") })
        val setting = settings.associate { it[0] as String to it[1] as String }
        team = setting["token"]?.let { Team(setting["shop"] ?: "", setting["phone"] ?: "", it) }
        forgot = setting["forgot"]
        rules = Rules(setting["currency"] ?: HOME_CURRENCY, setting["erpnext"].orEmpty().contains("items"), setting["erpnext"].orEmpty().contains("stock"))
        currency = rules.currency
        sync = syncFrom(pending, revs, setting["cursor"], device::fromJson)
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
        shop = next
        sync = state
    }

    private fun setting(name: String, value: String) = Sql("setting", "INSERT OR REPLACE INTO setting VALUES (?,?)", listOf(name, value))

    private suspend fun setRules(new: Rules) {
        if (new == rules) return
        val erpnext = listOfNotNull("items".takeIf { new.items }, "stock".takeIf { new.stock }).joinToString(",")
        device.sql(listOf(setting("currency", new.currency), setting("erpnext", erpnext)))
        rules = new
        currency = new.currency
    }

    /** Chooses the currency, which can only be done before the first sale. */
    suspend fun chooseCurrency(code: String) = setRules(team?.let { server.shopCurrency(it, code) } ?: Rules(code))

    /** Agrees to the plan [title] for the whole shop. */
    suspend fun choosePlan(title: String) = setRules(server.choosePlan(checkNotNull(team), title, user?.name ?: ""))

    // Users

    suspend fun addUser(name: String, pin: String): User {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Enter a name" }
        require(users.none { it.name.equals(clean, ignoreCase = true) }) { "$clean is already a user" }
        requirePin(pin)
        val id = device.newId()
        val new = User(id, clean, id, device.hashPin(pin, id))
        device.sql(listOf(Sql("user", "INSERT INTO user VALUES (?,?,?,?)", listOf(new.id, new.name, new.salt, new.pinHash))))
        users = users + new
        return new
    }

    suspend fun setPin(old: User, pin: String) {
        requirePin(pin)
        val salt = device.newId()
        val new = old.copy(salt = salt, pinHash = device.hashPin(pin, salt))
        device.sql(listOf(Sql("user", "UPDATE user SET salt = ?, pin_hash = ? WHERE id = ?", listOf(new.salt, new.pinHash, new.id))))
        users = users.map { if (it.id == new.id) new else it }
    }

    suspend fun removeUser(who: User) {
        device.sql(listOf(Sql("user", "DELETE FROM user WHERE id = ?", listOf(who.id))))
        users = users - who
    }

    /** Adds the first user of this phone, who can start at once. */
    suspend fun addFirstUser(name: String, pin: String) { user = addUser(name, pin) }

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
    suspend fun pay(shown: Sale, methodId: String): Sale? {
        val current = shop.sales[shown.id]
        if (current == null || !current.isOpen || current.lines != shown.lines) return null
        save(shop.pay(current.id, methodId, device.now(), user?.name ?: ""))
        return current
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
                screen.paidTwice("Another phone recorded ${formatMoney(s.total)} for $name as ${next.methodLabel(s)}. Paid twice?")
            }
            if (answer.forgetUsers != null && answer.forgetUsers != forgot) forgetUsers(answer.forgetUsers)
        }
        return answer.more || (out.isNotEmpty() && waiting(shop, sync).isNotEmpty())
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
    private val clearSharing = listOf("sync_pending", "sync_rev").map { Sql(it, "DELETE FROM $it") } + Sql("setting", "DELETE FROM setting WHERE name <> 'currency'")

    /** Starts sharing this shop under [name]. */
    suspend fun startSharing(name: String, phone: String) = enterTeam(server.startTeam(name, phone, currency))

    /** Joins a shop with a code from another phone or a recovery code. What this phone already has is added to it. */
    suspend fun joinSharing(code: String, phone: String) = enterTeam(server.joinTeam(code, phone, currency.takeIf { shop.sales.isNotEmpty() }))

    private suspend fun enterTeam(new: Team) {
        device.sql(clearSharing)
        forgot = null
        sync = SyncState()
        store(shop, SyncState().noting(Shop(), shop), listOf(setting("shop", new.shop), setting("phone", new.phone), setting("token", new.token)))
        team = new
        sharer.soon(0)
    }

    suspend fun leaveTeam() {
        sharer.stop()
        device.sql(clearSharing)
        rules = Rules(rules.currency)
        forgot = null
        sync = SyncState()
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
    }
}

private fun requirePin(pin: String) = require(Regex("\\d{4}").matches(pin)) { "The PIN must be 4 digits" }
