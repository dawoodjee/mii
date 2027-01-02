"""What the person who runs the server can do with a shop: let a phone in, and delete test data.

Nothing is lost at once. A deleted record stays in its row, with what it held in `before`, and can be put back. The phones
get the deletion like any other change, so it disappears from them too.
"""

import json
from collections import Counter

import frappe
from frappe import _
from frappe.utils import cint

from mii import api, erpnext, fi, mail, tax

WALK_IN = "walk-in"
# The kinds that sales point to, and the field of a sale that does.
USED_BY_SALES = {
	"item": lambda sale: {line["code"] for line in sale["lines"]},
	"customer": lambda sale: {sale["customer"]},
	"method": lambda sale: {sale["method"], *(p["method"] for p in [*(sale.get("payments") or []), *(sale.get("installments") or [])])},
}
# What goes when all the stock goes, apart from the counts and movements themselves.
STOCK_PAPERS = ("purchase", "count", "loss", "return", "photo")
WORDS = {"sale": "sale", "item": "item", "customer": "customer", "method": "payment method", "opening": "stock count", "move": "stock movement", "tax": "tax", "shift": "shift", "purchase": "purchase", "expense": "petty cash expense", "count": "count of several items", "loss": "stock loss", "return": "return to a supplier", "supplier": "supplier", "photo": "photo of a purchase", "cash": "cash movement"}


def _allowed():
	frappe.only_for("System Manager")


def _docs(team, *kinds):
	"""The records of these kinds that are there now, by kind and id."""
	rows = frappe.db.sql(
		"select name, kind, record_id, rev, data from `tabMii Record` where team = %s and kind in %s order by rev", (team, kinds), as_dict=True
	)
	docs = {kind: {} for kind in kinds}
	for r in rows:
		r.doc = json.loads(r.data)
		if not r.doc.get("deleted") and (r.kind != "sale" or r.doc["lines"]):
			docs[r.kind][r.record_id] = r
	return docs


@frappe.whitelist(methods=["POST"])
def join_code(team: str):
	"""Lets a new phone into a shop whose phones are all lost."""
	_allowed()
	if frappe.db.get_value("Mii Team", team, "removed"):
		frappe.throw(_("This shop is deleted. Put it back first."))
	return api.new_code(frappe.get_doc("Mii Team", team).name)


@frappe.whitelist(methods=["POST"])
def shop_data(team: str):
	"""What there is to choose from, apart from the sales. [upto] is the last revision, so nothing newer is deleted unseen."""
	_allowed()
	upto = frappe.db.get_value("Mii Team", team, "seq")
	docs = _docs(team, "sale", *USED_BY_SALES)
	used = {kind: Counter(id for r in docs["sale"].values() for id in uses(r.doc)) for kind, uses in USED_BY_SALES.items()}
	picks = {
		kind: sorted(({"id": id, "name": _name(r), "sales": used[kind][id]} for id, r in docs[kind].items() if id != WALK_IN), key=lambda x: x["name"].lower())
		for kind in USED_BY_SALES
	}  # fmt: skip
	phones = frappe.get_all("Mii Phone", {"team": team, "removed": 0}, ["name as id", "phone_name as name", "last_seen as seen"], order_by="creation")
	return {**picks, "sales": len(docs["sale"]), "phones": phones, "upto": upto}


def _chosen(team, picks, upto, with_sales):
	"""The records to delete, sales first, and the picked ones that stay because a sale that stays needs them.

	[picks] has ids by kind, or "all". For sales it has the revision that was shown with each id, so a sale that a phone
	changed since is left alone. [with_sales] deletes every sale that has a picked record too.
	"""
	docs = _docs(team, *WORDS)
	shown = lambda r: r.rev <= upto  # noqa: E731
	wanted = picks.get("sale") or {}
	sales = {id: r for id, r in docs["sale"].items() if (shown(r) if wanted == "all" else wanted.get(id) == r.rev)}
	picked = {}
	for kind, uses in USED_BY_SALES.items():
		ids = picks.get(kind) or []
		picked[kind] = {id: r for id, r in docs[kind].items() if id != WALK_IN and shown(r) and (ids == "all" or id in ids)}
		if with_sales:
			sales |= {id: r for id, r in docs["sale"].items() if shown(r) and uses(r.doc) & picked[kind].keys()}
	chosen, kept = list(sales.values()), []
	staying = [r.doc for id, r in docs["sale"].items() if id not in sales]
	for kind, uses in USED_BY_SALES.items():
		needed = set().union(*(uses(s) for s in staying))
		for id, r in picked[kind].items():
			(kept if id in needed else chosen).append(r)
	items = {r.record_id for r in chosen if r.kind == "item"}
	for kind in ("opening", "move"):
		chosen += [r for r in docs[kind].values() if (picks.get("stock") and shown(r)) or r.doc["code"] in items]
	if picks.get("stock"):
		chosen += [r for kind in STOCK_PAPERS for r in docs[kind].values() if shown(r)]
	for kind in ("shift", "tax", "expense", "supplier", "cash"):
		ids = picks.get(kind) or []
		chosen += [r for id, r in docs[kind].items() if shown(r) and (ids == "all" or id in ids)]
	return chosen, kept


def _in_words(chosen, users=0, phones=0):
	counts = {kind: sum(r.kind == kind for r in chosen) for kind in WORDS}
	parts = [f"{n} {WORDS[kind]}{'' if n == 1 else 'es' if kind == 'tax' else 's'}" for kind, n in counts.items() if n]
	total = sum(tax.total(r.doc) for r in chosen if r.kind == "sale")
	if users:
		parts.append(f"all users on {users} phone{'' if users == 1 else 's'}")
	if phones:
		parts.append(f"{phones} phone{'' if phones == 1 else 's'} cut off")
	return ", ".join(parts) + (f" (sales of {total / 100:,.2f})" if counts["sale"] else "")


def _name(r):
	return r.doc.get("name") or " ".join(w for w in (r.doc.get("network"), r.doc.get("number")) if w) or "Cash"


def _names(records):
	return [_name(r) for r in records if r.kind in USED_BY_SALES]


def _selection(picks, phones):
	picks, phones = frappe.parse_json(picks) or {}, frappe.parse_json(phones) or []
	if not isinstance(picks, dict) or not isinstance(phones, list) or not all(isinstance(p, str) for p in phones):
		frappe.throw(_("Choose what to delete"))
	return picks, phones


def _phones(team, phones):
	"""Those of these phones that are part of the shop, and all the others that are."""
	there = frappe.get_all("Mii Phone", {"team": team, "removed": 0}, pluck="name")
	return [p for p in there if p in phones], [p for p in there if p not in phones]


@frappe.whitelist(methods=["POST"])
def preview(team: str, picks: str | dict | None = None, upto: int | str = 0, with_sales: int | str = 0, users: int | str = 0, phones: str | list | None = None):
	"""What [delete] would delete, in words."""
	_allowed()
	picks, phones = _selection(picks, phones)
	chosen, kept = _chosen(team, picks, cint(upto), cint(with_sales))
	sales = [r for r in chosen if r.kind == "sale"]
	wanted = picks.get("sale") or {}
	gone, stay = _phones(team, phones)
	users = len(stay) if cint(users) else 0
	return {
		"what": _in_words(chosen, users, len(gone)), "count": len(chosen) + users + len(gone), "names": _names(chosen), "kept": _names(kept),
		"more_sales": 0 if wanted == "all" else sum(r.record_id not in wanted for r in sales),
		"copy": len(chosen), "users": users, "phones": len(gone), "erpnext": bool(sales and frappe.db.exists("Mii ERPNext", team)),
	}  # fmt: skip


def _confirmed(team, confirm):
	name = frappe.db.get_value("Mii Team", team, "team_name")
	if not name or (confirm or "").strip() != name:
		frappe.throw(_("Type the shop's name exactly to confirm"))


@frappe.whitelist(methods=["POST"])
def delete(
	team: str, picks: str | dict | None = None, upto: int | str = 0, with_sales: int | str = 0, users: int | str = 0, phones: str | list | None = None,
	confirm: str | None = None,
):  # fmt: skip
	"""Deletes what was picked, here and on every phone.

	Users and their PINs are only on the phones. [users] tells every phone that stays to forget its own.
	"""
	_allowed()
	_confirmed(team, confirm)
	picks, phones = _selection(picks, phones)
	return _delete(team, picks, cint(upto), cint(with_sales), cint(users), phones)


def _delete(team, picks, upto, with_sales=0, users=0, phones=()):
	seq, size = api.lock(team)
	chosen, _kept = _chosen(team, picks, upto, with_sales)
	gone, stay = _phones(team, phones)
	users = stay if users else []
	if not chosen and not gone and not users:
		frappe.throw(_("There is nothing to delete"))
	deletion = _note(team, _in_words(chosen, len(users), len(gone)), status="Can be put back" if chosen else "Gone for good")
	for p in gone:
		frappe.db.set_value("Mii Phone", p, "removed", 1)
	for p in users:
		frappe.db.set_value("Mii Phone", p, "forget_users", deletion)
	for r in chosen:
		seq += 1
		# Phones with an older version of the app don't know "deleted". They hide an item or method that is not in use.
		gone = r.doc | {"deleted": True} | ({"lines": []} if r.kind == "sale" else {}) | ({"disabled": True} if "disabled" in r.doc else {})
		data = json.dumps(gone, separators=(",", ":"), ensure_ascii=False)
		size += len(data) - len(r.data)
		frappe.db.sql(
			"update `tabMii Record` set rev = %s, data = %s, `before` = %s, deletion = %s, gone = 1 where name = %s", (seq, data, r.data, deletion, r.name)
		)
	seq, size = _give_back(team, deletion, chosen, seq, size)
	_done(team, seq, size)
	return deletion


def _only(r):
	return {"sale": {r.record_id: r.rev}} if r.kind == "sale" else {r.kind: [r.record_id]}


def check_one(r):
	"""Whether one record may be deleted from the list of records."""
	_allowed()
	if r.gone:
		frappe.throw(_("This is already deleted. The phones still have to hear about it."))
	if r.kind in ("opening", "move", *STOCK_PAPERS):
		frappe.throw(_("Stock can only be deleted as a whole, or with its item, in Mii Settings."))
	if r.record_id == WALK_IN:
		frappe.throw(_("Every shop needs its walk-in customer."))
	chosen, kept = _chosen(r.team, _only(r), r.rev, 0)
	if kept or not chosen:
		frappe.throw(_("A sale needs this {0}. Delete the sale first, or use Mii Settings.").format(_(WORDS[r.kind])))


def delete_one(r):
	"""Goes on after Frappe has deleted a record: the phones only follow a record that is there and says that it is deleted."""
	api._save(r.team, r, new=True)
	_delete(r.team, _only(r), r.rev)


def _give_back(team, deletion, chosen, seq, size):
	"""Puts what the deleted sales took back in stock.

	The time is the sale's own, so a stock count made after the sale stays right. Where the counts and corrections of an
	item go too, there is nothing to give back to.
	"""
	gone = {r.doc["code"] for r in chosen if r.kind in ("opening", "move")} | {r.record_id for r in chosen if r.kind == "item"}
	for r in chosen:
		if r.kind != "sale":
			continue
		for i, line in enumerate(r.doc["lines"]):
			if line["code"] in gone:
				continue
			seq += 1
			id = f"{api.returned(r.record_id)}{deletion}-{i}"
			data = json.dumps({"code": line["code"], "qty": line["qty"], "at": r.doc["openedAt"]}, separators=(",", ":"), ensure_ascii=False)
			size += len(data)
			api._save(team, frappe._dict(name=api._record_name(team, "move", id), kind="move", record_id=id, rev=seq, data=data, applied="{}"), new=True)
	return seq, size


@frappe.whitelist(methods=["POST"])
def delete_shop(team: str, confirm: str | None = None):
	"""Cuts off every phone of a shop and hides it. The phones keep what they have."""
	_allowed()
	_confirmed(team, confirm)
	api.lock(team)
	if frappe.db.get_value("Mii Team", team, "removed"):
		frappe.throw(_("This shop is already deleted"))
	frappe.db.set_value("Mii Team", team, "removed", 1)
	return _note(team, "The whole shop: " + (_in_words([r for kind in _docs(team, *WORDS).values() for r in kind.values()]) or "empty"), whole_shop=1)


@frappe.whitelist(methods=["POST"])
def stop_email(team: str, on: int | str = 1):
	"""Stops this server from e-mailing the bills of a shop that misuses it, or lets it again."""
	_allowed()
	frappe.db.set_value("Mii Team", team, "email_stopped", int(bool(cint(on))))


@frappe.whitelist(methods=["POST"])
def email_state():
	"""The address that e-mails come from, or nothing if none are sent."""
	_allowed()
	return {"from": mail.sender() if mail.can_send() else None}


@frappe.whitelist(methods=["POST"])
def preview_email(kind: str, subject: str | None = None, message: str | None = None):
	_allowed()
	return mail.sample(kind, subject, message)


def _note(team, what, **more):
	return frappe.get_doc({"doctype": "Mii Deletion", "team": team, "what": what, **more}).insert(ignore_permissions=True).name


def _done(team, seq, size):
	frappe.db.sql("update `tabMii Team` set seq = %s, size = %s where name = %s", (seq, size, team))
	erpnext.soon(team)
	fi.soon(team)


def _open_deletion(name):
	d = frappe.get_doc("Mii Deletion", name, for_update=True)
	if d.status != "Can be put back":
		frappe.throw(_("This is already {0}").format(_(d.status).lower()))
	return d


def _drop_copies(names):
	"""Frappe keeps its own copy of a record that was deleted from the list. The one in the record's row is enough."""
	if names:
		frappe.db.delete("Deleted Document", {"deleted_doctype": "Mii Record", "deleted_name": ["in", names]})


@frappe.whitelist(methods=["POST"])
def put_back(deletion: str):
	"""Undoes a deletion, here and on every phone. What a phone has made again since then stays as it is."""
	_allowed()
	team = frappe.db.get_value("Mii Deletion", deletion, "team")
	seq, size = api.lock(team)
	d = _open_deletion(deletion)
	if d.whole_shop:
		frappe.db.set_value("Mii Team", team, "removed", 0)
	rows = frappe.db.sql("select name, kind, record_id, data, `before` from `tabMii Record` where deletion = %s order by rev", deletion, as_dict=True)
	for r in rows:
		seq += 1
		size += len(r.before) - len(r.data)
		frappe.db.sql("update `tabMii Record` set rev = %s, data = %s, `before` = null, deletion = null, gone = 0 where name = %s", (seq, r.before, r.name))
		if r.kind == "sale":
			seq = api.take_again(team, r.record_id, seq)
	_drop_copies([r.name for r in rows])
	d.db_set("status", "Put back")
	_done(team, seq, size)
	return len(rows)


@frappe.whitelist(methods=["POST"])
def delete_for_good(deletion: str, confirm: str | None = None):
	"""Empties what a deletion kept. For a whole shop, everything of it goes."""
	_allowed()
	team = frappe.db.get_value("Mii Deletion", deletion, "team")
	_confirmed(team, confirm)
	api.lock(team)
	d = _open_deletion(deletion)
	_drop_copies(frappe.get_all("Mii Record", {"team": team} if d.whole_shop else {"deletion": deletion}, pluck="name"))
	frappe.db.sql("update `tabMii Record` set `before` = null, deletion = null where deletion = %s", deletion)
	d.db_set("status", "Gone for good")
	if d.whole_shop:
		for doctype in ("Mii Record", "Mii Phone", "Mii Posting", "Mii ERPNext", "Mii Fi Posting", "Mii Fi", "Mii Deletion", "Mii Usage", "Mii Agreement", "Mii Delivery"):
			frappe.db.delete(doctype, {"team": team})
		frappe.db.delete("Mii Team", {"name": team})
	return True


@frappe.whitelist(methods=["POST"])
def erpnext_here(team: str):
	"""How a shop is connected to the ERPNext on this site, and what there is to choose from."""
	_allowed()
	link = frappe.db.get_value("Mii ERPNext", team, ["user", "url", "company", "items", "price_list", "warehouse"], as_dict=True)
	if not erpnext.is_here():
		return {"here": False, "link": link}
	try:
		site = erpnext.Here(frappe.session.user)
		return {
			"here": True, "link": link,
			"companies": [
				{"name": name, "currency": currency, "price_lists": erpnext.price_lists(site, currency), "warehouses": erpnext.warehouses(site, name)}
				for name, currency in erpnext.companies(site).items()
			],
		}  # fmt: skip
	except erpnext.Rejected as e:
		frappe.throw(str(e))


@frappe.whitelist(methods=["POST"])
def connect_here(team: str, company: str, price_list: str | None = None, warehouse: str | None = None):
	"""Connects a shop to the ERPNext on this site, with the rights of whoever does it. That needs no API key."""
	_allowed()
	if not erpnext.is_here():
		frappe.throw(_("ERPNext is not installed on this site."))
	team = frappe.get_doc("Mii Team", team).name
	try:
		site = erpnext.Here(frappe.session.user)
		companies = erpnext.companies(site)
		if company not in companies:
			frappe.throw(_("Choose a company."))
		old = frappe.db.get_value("Mii ERPNext", team, ["user", "company"], as_dict=True)
		if not old or not old.user or old.company != company:
			api.link_erpnext(team, company, companies[company], user=frappe.session.user, url=frappe.utils.get_url(), time_zone=frappe.utils.get_system_timezone())
		else:
			frappe.db.set_value("Mii ERPNext", team, "user", frappe.session.user)
		for name, there in ((price_list, erpnext.price_lists(site, companies[company])), (warehouse, erpnext.warehouses(site, company))):
			if name and name not in there:
				frappe.throw(_("{0} does not belong to {1}.").format(name, company))
		api.share_erpnext(team, items=int(bool(price_list)), price_list=price_list, stock=int(bool(warehouse)), warehouse=warehouse)
	except (erpnext.Unreachable, erpnext.Rejected) as e:
		frappe.throw(str(e))


@frappe.whitelist(methods=["POST"])
def disconnect_erpnext(team: str):
	"""Forgets the connection. What ERPNext already has stays there."""
	_allowed()
	api._forget_erpnext(team)
