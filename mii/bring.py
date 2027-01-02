"""Brings what a shop's ERPNext has to its phones: items with their prices, customers, payment methods and stock.

ERPNext decides about what came from there: a change on a phone is put back at the next look. Only an item's photo and
whether it is hidden belong to the phones. What a shop added on a phone stays as it is.
"""

import hashlib
import json
import time
from datetime import datetime

import frappe

from mii import api, erpnext

MAX_ITEMS = 2000
MAX_CUSTOMERS = 1000  # the ones that changed last
TYPES = {"Phone": "MOBILE"}  # everything else that is not the plain Cash is shown like a bank


def everything(books):
	items = _items(books)
	if books.link.items:
		_check_size(books, items)
		_barcodes(books, items)
		taxes = _taxes(books, items)
		customers = books.site.find("Customer", [["disabled", "=", 0]], ("name", "customer_name"), MAX_CUSTOMERS, "modified desc")
		methods = _methods(books)
		with Records(books.team) as records:
			_put_taxes(records, taxes)
			_put_items(records, items)
			_put_customers(records, customers)
			_put_methods(records, methods)
	if books.link.warehouse:
		stock(books, {i["name"] for i in items if i["is_stock_item"]}, every=True)


class Records:
	"""The shop's records, held so that no phone changes them meanwhile, and each change with its own revision."""

	def __init__(self, team):
		self.team = team

	def __enter__(self):
		api._begin()
		self.seq, self.size = api.lock(self.team)
		self.start = self.seq
		return self

	def __exit__(self, kind, *_):
		if kind is None and self.seq != self.start:
			frappe.db.sql("update `tabMii Team` set seq = %s, size = %s where name = %s", (self.seq, self.size, self.team))
		if not frappe.in_test:
			# Lets go of the lock before the next request to ERPNext, so that the phones do not wait for it.
			frappe.db.commit() if kind is None else frappe.db.rollback()  # nosemgrep

	def of(self, kind, where="", **values):
		# [where] is always written in this file, and the values go separately.
		rows = frappe.db.sql(  # nosemgrep
			f"select name, kind, record_id, rev, data, applied, erpnext_name, stopped from `tabMii Record` where team = %(team)s and kind = %(kind)s {where}",
			{"team": self.team, "kind": kind, **values}, as_dict=True,
		)  # fmt: skip
		for r in rows:
			r.doc = json.loads(r.data)
		return {r.record_id: r for r in rows}

	def put(self, kind, id, doc, old=None, there=None, stopped=0):
		"""Writes a record if it differs. [there] is its name in ERPNext."""
		if old and old.doc == doc and old.erpnext_name == there and old.stopped == stopped:
			return
		data = json.dumps(doc, separators=(",", ":"), ensure_ascii=False)
		name = api._record_name(self.team, kind, id)
		if not old or old.doc != doc:
			self.seq += 1
			self.size += len(data) - (len(old.data) if old else 0)
			row = frappe._dict(name=name, kind=kind, record_id=id, rev=self.seq, data=data, applied=old.applied if old else "{}")
			api._save(self.team, row, new=not old)
			frappe.db.sql("update `tabMii Record` set pulled = %s where name = %s", (self.seq, name))
		frappe.db.sql("update `tabMii Record` set erpnext_name = %s, stopped = %s where name = %s", (there, stopped, name))


def _id(name):
	return "E-" + hashlib.sha256(name.encode()).hexdigest()[:24]


def _items(books):
	"""What can be sold there. With a price list, only what has a price in it."""
	wanted = [["disabled", "=", 0], ["is_sales_item", "=", 1], ["has_variants", "=", 0]]
	items = books.site.find("Item", wanted, ("name", "item_name", "item_group", "stock_uom", "is_stock_item"), 0)
	if not books.link.items:
		return items
	filters = [["price_list", "=", books.link.price_list], ["selling", "=", 1]]
	fields = ("item_code", "uom", "price_list_rate", "valid_from", "valid_upto", "customer", "batch_no")
	today = datetime.now(books.zone).strftime("%Y-%m-%d")
	prices = {}
	for p in sorted(books.site.find("Item Price", filters, fields, 0), key=lambda p: str(p["valid_from"] or "")):
		if p["customer"] or p["batch_no"] or str(p["valid_from"] or "") > today or (p["valid_upto"] and str(p["valid_upto"]) < today):
			continue
		prices[p["item_code"], p["uom"] or None] = p["price_list_rate"]
	for i in items:
		i["price"] = prices.get((i["name"], i["stock_uom"]), prices.get((i["name"], None)))
	return [i for i in items if i["price"] is not None]


def _check_size(books, items):
	if len(items) > MAX_ITEMS:
		raise erpnext.Rejected(f"{books.link.price_list} has prices for {len(items):,} items, and Mii takes up to {MAX_ITEMS:,}. Use a shorter price list.")


def _barcodes(books, items):
	there = {}
	found = books.site.find("Item", [["Item Barcode", "barcode", "is", "set"]], ("name", "barcodes.barcode", "barcodes.idx"), 0)
	for b in sorted(found, key=lambda b: b["idx"]):
		there.setdefault(b["name"], []).append(b["barcode"])
	for i in items:
		i["barcode"] = " ".join(there.get(i["name"], []))


def _taxes(books, items):
	"""The taxes there, and which one each item has. None when ERPNext has no usual sales tax: then the phones decide.

	Mii has one tax on an item. Where ERPNext splits it, such as into CGST and SGST, it is their sum.
	"""
	rows = books.usual_tax()
	if not rows:
		return None
	name = " + ".join(erpnext.account_words(books, r["account_head"]) for r in rows)
	included = bool(rows[0]["included_in_print_rate"])
	today = datetime.now(books.zone).strftime("%Y-%m-%d")

	def template(doctype):
		"""The item tax template that goes for each of these today."""
		found = {}
		fields = ("name", "taxes.item_tax_template", "taxes.tax_category", "taxes.valid_from", "taxes.minimum_net_rate")
		for t in books.site.find(doctype, [["Item Tax", "item_tax_template", "is", "set"]], fields, 0):
			since = str(t["valid_from"] or "")
			if not t["tax_category"] and not t["minimum_net_rate"] and since <= today and since >= found.get(t["name"], ("",))[0]:
				found[t["name"]] = (since, t["item_tax_template"])
		return {k: v[1] for k, v in found.items()}

	by_item, by_group = template("Item"), template("Item Group")
	above = {g["name"]: g["parent_item_group"] for g in books.site.find("Item Group", [], ("name", "parent_item_group"), 0)} if by_group else {}

	def of_group(group):
		seen = set()
		while group and group not in by_group and group not in seen:
			seen.add(group)
			group = above.get(group)
		return by_group.get(group)

	def rate(template):
		if template not in known:
			own = {t["tax_type"]: t["tax_rate"] for t in books.site.get("Item Tax Template", template)["taxes"]} if template else {}
			known[template] = round(sum(own.get(r["account_head"], r["rate"]) for r in rows) * 100)
		return known[template]

	known = {}
	usual = rate(None)
	taxes = {_id("tax"): {"name": name, "rate": usual, "included": included, "usual": True, "disabled": False}}
	for i in items:
		own = rate(by_item.get(i["name"]) or of_group(i["item_group"]))
		i["tax"] = "" if own == usual else _id(f"tax {own}") if own else "-"
		if own and own != usual:
			taxes[i["tax"]] = {"name": name, "rate": own, "included": included, "usual": False, "disabled": False}
	return taxes


def _put_taxes(records, taxes):
	"""With taxes from ERPNext, those that were set up on a phone are no longer used."""
	old = records.of("tax")
	for id, r in old.items():
		if id not in (taxes or {}) and not r.doc.get("deleted") and (taxes or id.startswith("E-")):
			records.put("tax", id, r.doc | {"usual": False, "disabled": True}, r, r.erpnext_name)
	for id, doc in (taxes or {}).items():
		if id not in old or not old[id].doc.get("deleted"):
			records.put("tax", id, doc, old.get(id), doc["name"])


def _put_items(records, items):
	old = records.of("item")
	by_code = {code.casefold(): code for code in old}
	there = set()
	for i in items:
		code = by_code.get(i["name"].casefold(), i["name"])
		there.add(code)
		r = old.get(code)
		if r and r.doc.get("deleted"):
			continue
		was = r.doc if r else {"image": "", "disabled": False}
		doc = {k: was[k] for k in ("low", "orderQty") if k in was} | {
			"name": i["item_name"] or i["name"], "group": i["item_group"], "uom": i["stock_uom"], "price": round(i["price"] * 100),
			"image": was["image"], "disabled": was["disabled"] and not r.stopped,
			"tax": i.get("tax", was.get("tax", "")), "barcode": i["barcode"],
		}  # fmt: skip
		records.put("item", code, doc, r, i["name"])
	_stop(records, "item", old, there)


def _stop(records, kind, old, there):
	"""Hides what came from ERPNext and is gone there. What a phone added and ERPNext never had stays."""
	for id, r in old.items():
		if r.erpnext_name and id not in there and not r.doc.get("deleted"):
			records.put(kind, id, r.doc | {"disabled": True}, r, r.erpnext_name, 1 if r.stopped or not r.doc["disabled"] else 0)


def _put_customers(records, customers):
	old = records.of("customer")
	names = {r.doc["name"].casefold() for r in old.values() if not r.doc.get("deleted")}
	for c in customers:
		r = old.get(_id(c["name"]))
		name = c["customer_name"].strip()
		if (r and (r.doc.get("deleted") or r.doc["name"] == name)) or name.casefold() in names:
			continue  # it is here already, maybe added on a phone
		names.add(name.casefold())
		records.put("customer", _id(c["name"]), (r.doc if r else {}) | {"name": name}, r, c["name"])


def _methods(books):
	"""The payment methods with an account for this company. ERPNext has several more that nobody set up."""
	mine = [["Mode of Payment Account", "company", "=", books.link.company], ["Mode of Payment Account", "default_account", "is", "set"]]
	return books.site.find("Mode of Payment", [["Mode of Payment", "enabled", "=", 1], *mine], ("name", "type"), 0)


def _put_methods(records, methods):
	old = records.of("method")
	ids = {}
	for id, r in old.items():
		if not r.doc.get("deleted"):
			ids.setdefault((r.erpnext_name or erpnext.method_name(r.doc)).casefold(), id)
	there = set()
	for m in methods:
		id = ids.get(m["name"].casefold(), _id(m["name"]))
		there.add(id)
		r = old.get(id)
		if r and r.doc.get("deleted"):
			continue
		if not r:
			cash = m["name"] == "Cash"
			doc = {"type": "CASH" if cash else TYPES.get(m["type"], "BANK"), "network": "" if cash else m["name"], "title": "", "number": "", "disabled": False}
			records.put("method", id, doc, None, m["name"])
		elif r.stopped:
			records.put("method", id, r.doc | {"disabled": False}, r, m["name"])
	_stop(records, "method", old, there)


def stock(books, codes, every=False):
	"""Makes the phones show ERPNext's balance of these items, less what they sold and ERPNext does not have yet."""
	filters = [["warehouse", "=", books.link.warehouse]]
	if not every:
		filters.append(["item_code", "in", sorted(codes)])
	there = {b["item_code"].casefold(): b["actual_qty"] for b in books.site.find("Bin", filters, ("item_code", "actual_qty"), 0)}
	if every:
		there = {code.casefold(): there.get(code.casefold(), 0) for code in codes}

	with Records(books.team) as records:
		items = {code: r for code, r in records.of("item").items() if code.casefold() in there and not r.doc.get("deleted")}
		waiting, unsure = _waiting(books)
		last = {}
		for r in records.of("opening").values():
			code = r.doc.get("code")
			if code in items and (code not in last or r.doc["at"] > last[code].doc["at"]):
				last[code] = r
		counts, latest = {}, {}
		for r in records.of("move").values():
			code = r.doc.get("code")
			if code in items:
				latest[code] = max(latest.get(code, 0), r.doc["at"])
				if code not in last or r.doc["at"] >= last[code].doc["at"]:
					counts[code] = counts.get(code, 0) + r.doc["qty"]
		own = records.of("opening", "and record_id like 'E-%%'")
		now = int(time.time() * 1000)
		for code, r in items.items():
			if code in unsure:
				continue
			balance = int(there[code.casefold()] // 1) - waiting.get(code, 0)
			if code in last and last[code].doc["qty"] + counts.get(code, 0) == balance:
				continue
			# Later than every movement the server knows, because the balance has them all.
			at = max(now, latest.get(code, 0) + 1, last[code].doc["at"] + 1 if code in last else 0)
			doc = {"code": code, "qty": balance, "orderPrice": last[code].doc["orderPrice"] if code in last else 0, "sellingPrice": r.doc["price"], "at": at, "owner": "ERPNext"}
			records.put("opening", _id(code), doc, own.get(_id(code)))


def _waiting(books):
	"""How many of each item were sold here and have not left ERPNext's stock, and the items of sales that are being corrected."""
	rows = frappe.db.sql(
		"""select r.data, p.document from `tabMii Record` r
		left join `tabMii Posting` p on p.team = r.team and p.kind = r.kind and p.record_id = r.record_id
		where r.team = %s and r.kind = 'sale' and (p.name is null or p.status != 'Sent' or p.rev != r.rev)""",
		books.team, as_dict=True,
	)  # fmt: skip
	waiting, unsure = {}, set()
	for r in rows:
		s = json.loads(r.data)
		if s.get("deleted") or (s["closedAt"] is not None and s["closedAt"] < books.link.stock_from):
			continue
		for line in s["lines"]:
			waiting[line["code"]] = waiting.get(line["code"], 0) + line["qty"]
			if r.document:
				unsure.add(line["code"])
	return waiting, unsure
