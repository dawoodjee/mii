"""What the person who runs the server can do with a shop: let a phone in, and delete test data.

Nothing is lost at once. A deleted record stays in its row, with what it held in `before`, and can be put back. The phones
get the deletion like any other change, so it disappears from them too.
"""

import json

import frappe
from frappe.utils import cint

from mii import api, erpnext

MAX_LISTED = 500
WALK_IN = "walk-in"
# The kinds that sales point to, and the field of a sale that does.
USED_BY_SALES = {
	"item": lambda sale: {line["code"] for line in sale["lines"]},
	"customer": lambda sale: {sale["customer"]},
	"method": lambda sale: {sale["method"]},
}
WORDS = {"sale": "sale", "item": "item", "customer": "customer", "method": "payment method", "opening": "stock count", "move": "stock correction"}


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


def _total(sale):
	return sum(line["rate"] * line["qty"] for line in sale["lines"])


def _status(sale):
	if sale["closedAt"] is None:
		return "Open"
	return "Unpaid" if sale["method"] == erpnext.UNPAID and sale["settledAt"] is None else "Paid"


@frappe.whitelist(methods=["POST"])
def join_code(team):
	"""Lets a new phone into a shop whose phones are all lost."""
	_allowed()
	if frappe.db.get_value("Mii Team", team, "removed"):
		frappe.throw("This shop is deleted. Put it back first.")
	return api.new_code(frappe.get_doc("Mii Team", team).name)


@frappe.whitelist(methods=["POST"])
def find_sales(team, start=None, end=None, person=None, status=None):
	"""The sales that fit, newest first. [start] and [end] are milliseconds, as the phones write them."""
	_allowed()
	docs = _docs(team, "sale", "customer")
	found, people = [], set()
	for id, r in docs["sale"].items():
		s = r.doc
		people.add(s["owner"])
		at = s["closedAt"] or s["openedAt"]
		if (start and at < cint(start)) or (end and at >= cint(end)) or (person and s["owner"] != person) or (status and _status(s) != status):
			continue
		customer = docs["customer"].get(s["customer"])
		found.append({
			"id": id, "rev": r.rev, "at": at, "person": s["owner"], "customer": customer.doc["name"] if customer else "",
			"items": ", ".join(f"{line['qty']} {line['name']}" for line in s["lines"]), "total": _total(s), "status": _status(s),
		})  # fmt: skip
	found.sort(key=lambda s: -s["at"])
	return {"sales": found[:MAX_LISTED], "count": len(found), "people": sorted(people)}


def _chosen(team, sales, kinds):
	"""The records to delete, sales first. A sale that a phone changed since it was shown is left alone.

	Items, customers and payment methods only go when none of the sales that stay needs them.
	"""
	docs = _docs(team, *WORDS)
	chosen = [r for id, r in docs["sale"].items() if sales.get(id) == r.rev]
	gone = {r.record_id for r in chosen}
	staying = [r.doc for id, r in docs["sale"].items() if id not in gone]
	for kind, uses in USED_BY_SALES.items():
		if kind in kinds:
			needed = {WALK_IN}.union(*(uses(s) for s in staying))
			chosen += [r for id, r in docs[kind].items() if id not in needed]
	items = {r.record_id for r in chosen if r.kind == "item"}
	for kind in ("opening", "move"):
		chosen += [r for r in docs[kind].values() if "stock" in kinds or r.doc["code"] in items]
	return chosen


def _in_words(chosen):
	counts = {kind: sum(r.kind == kind for r in chosen) for kind in WORDS}
	parts = [f"{n} {WORDS[kind]}{'' if n == 1 else 's'}" for kind, n in counts.items() if n]
	total = sum(_total(r.doc) for r in chosen if r.kind == "sale")
	return ", ".join(parts) + (f" (sales of K{total / 100:,.2f})" if counts["sale"] else "")


def _names(chosen):
	"""What the items, customers and payment methods are called, because these can be new ones that nobody bought yet."""
	return [
		r.doc.get("name") or " ".join(filter(None, [r.doc.get("network"), r.doc.get("number")])) or "Cash"
		for r in chosen if r.kind in USED_BY_SALES
	]  # fmt: skip


def _selection(sales, kinds):
	sales, kinds = frappe.parse_json(sales) or {}, frappe.parse_json(kinds) or []
	if not isinstance(sales, dict) or not isinstance(kinds, list):
		frappe.throw("Choose what to delete")
	return sales, set(kinds)


@frappe.whitelist(methods=["POST"])
def preview(team, sales=None, kinds=None):
	"""What [delete] would delete, in words."""
	_allowed()
	sales, kinds = _selection(sales, kinds)
	chosen = _chosen(team, sales, kinds)
	return {
		"what": _in_words(chosen), "names": _names(chosen), "count": len(chosen), "changed": len(sales) - sum(r.kind == "sale" for r in chosen),
		"erpnext": bool(frappe.db.exists("Mii ERPNext", team)),
	}  # fmt: skip


def _confirmed(team, confirm):
	name = frappe.db.get_value("Mii Team", team, "team_name")
	if not name or (confirm or "").strip() != name:
		frappe.throw("Type the shop's name exactly to confirm")


@frappe.whitelist(methods=["POST"])
def delete(team, sales=None, kinds=None, confirm=None):
	"""Deletes the chosen sales and the chosen kinds of other records, here and on every phone."""
	_allowed()
	_confirmed(team, confirm)
	sales, kinds = _selection(sales, kinds)
	seq, size = api.lock(team)
	chosen = _chosen(team, sales, kinds)
	if not chosen:
		frappe.throw("There is nothing to delete")
	deletion = _note(team, _in_words(chosen))
	for r in chosen:
		seq += 1
		# Phones with an older version of the app don't know "deleted". They hide an item or method that is not in use.
		gone = r.doc | {"deleted": True} | ({"lines": []} if r.kind == "sale" else {}) | ({"disabled": True} if "disabled" in r.doc else {})
		data = json.dumps(gone, separators=(",", ":"), ensure_ascii=False)
		size += len(data) - len(r.data)
		frappe.db.sql(
			"update `tabMii Record` set rev = %s, data = %s, `before` = %s, deletion = %s where name = %s", (seq, data, r.data, deletion, r.name)
		)
	seq, size = _give_back(team, deletion, chosen, seq, size)
	_done(team, seq, size)
	return deletion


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
def delete_shop(team, confirm=None):
	"""Cuts off every phone of a shop and hides it. The phones keep what they have."""
	_allowed()
	_confirmed(team, confirm)
	api.lock(team)
	if frappe.db.get_value("Mii Team", team, "removed"):
		frappe.throw("This shop is already deleted")
	frappe.db.set_value("Mii Team", team, "removed", 1)
	return _note(team, "The whole shop: " + (_in_words([r for kind in _docs(team, *WORDS).values() for r in kind.values()]) or "empty"), whole_shop=1)


def _note(team, what, **more):
	return frappe.get_doc({"doctype": "Mii Deletion", "team": team, "what": what, **more}).insert(ignore_permissions=True).name


def _done(team, seq, size):
	frappe.db.sql("update `tabMii Team` set seq = %s, size = %s where name = %s", (seq, size, team))
	erpnext.soon(team)


def _open_deletion(name):
	d = frappe.get_doc("Mii Deletion", name, for_update=True)
	if d.status != "Can be put back":
		frappe.throw(f"This is already {d.status.lower()}")
	return d


@frappe.whitelist(methods=["POST"])
def put_back(deletion):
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
		frappe.db.sql("update `tabMii Record` set rev = %s, data = %s, `before` = null, deletion = null where name = %s", (seq, r.before, r.name))
		if r.kind == "sale":
			seq = api.take_again(team, r.record_id, seq)
	d.db_set("status", "Put back")
	_done(team, seq, size)
	return len(rows)


@frappe.whitelist(methods=["POST"])
def delete_for_good(deletion, confirm=None):
	"""Empties what a deletion kept. For a whole shop, everything of it goes."""
	_allowed()
	team = frappe.db.get_value("Mii Deletion", deletion, "team")
	_confirmed(team, confirm)
	api.lock(team)
	d = _open_deletion(deletion)
	frappe.db.sql("update `tabMii Record` set `before` = null, deletion = null where deletion = %s", deletion)
	d.db_set("status", "Gone for good")
	if d.whole_shop:
		for doctype in ("Mii Record", "Mii Phone", "Mii Posting", "Mii ERPNext", "Mii Deletion"):
			frappe.db.delete(doctype, {"team": team})
		frappe.db.delete("Mii Team", {"name": team})
	return True
