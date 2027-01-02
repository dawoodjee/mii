"""Connects a shop to the shop's own ERPNext, on another server or on this same site.

A sale becomes a submitted Sales Invoice, and money that came later becomes a Payment Entry. Both carry the sale's id and
a fingerprint of its contents, so ERPNext itself tells what has already arrived. A lost answer can then never make a
second invoice, and a corrected sale replaces the old invoice.

Items, customers and payment methods that ERPNext does not have yet are added there, and never changed, except that a
payment method without an account for the company gets the company's default one: ERPNext needs it for the invoice.

Two things are only done when the shop asks for them. With "items", ERPNext decides what is sold and for how much: see
bring.py. With a warehouse, each sale also takes its items out of ERPNext's stock, and the phones show what is left there.
"""

import hashlib
import ipaddress
import json
import re
from datetime import datetime
from urllib.parse import quote, urlsplit
from zoneinfo import ZoneInfo, available_timezones

import frappe
import requests
from frappe.utils import add_to_date, cint, now_datetime, strip_html
from requests.adapters import HTTPAdapter
from urllib3.connection import HTTPSConnection
from urllib3.connectionpool import HTTPSConnectionPool

from mii import tax

UNPAID = "unpaid"
ORDER = ("customer", "item", "method", "sale")
TYPES = {"CASH": ("Cash", "default_cash_account"), "MOBILE": ("Phone", "default_bank_account"), "BANK": ("Bank", "default_bank_account")}
BATCH = 60  # records in one run; the rest follow in the next
MAX_WAIT = 6 * 60  # minutes between tries of a record that keeps failing
FRESH = 4  # minutes until ERPNext is asked for news again
NOT_IN_HUNDREDTHS = {"BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"}  # have three decimals, and Mii has two


class Unreachable(Exception):
	"""ERPNext did not answer, or did not let us in. Nothing else will work either until that is fixed."""


class Rejected(Exception):
	"""ERPNext refused one document, and said why."""


class PublicOnly(HTTPSConnection):
	"""Refuses addresses inside the server's own network, whatever name they hide behind."""

	def _new_conn(self):
		sock = super()._new_conn()
		if not ipaddress.ip_address(sock.getpeername()[0]).is_global:
			sock.close()
			raise OSError("not a public address")
		return sock


class PublicPool(HTTPSConnectionPool):
	ConnectionCls = PublicOnly


class PublicAdapter(HTTPAdapter):
	def init_poolmanager(self, *args, **kwargs):
		super().init_poolmanager(*args, **kwargs)
		self.poolmanager.pool_classes_by_scheme = {"https": PublicPool}


def clean_url(text):
	"""The address of the site, whatever page of it was pasted."""
	text = (text or "").strip()
	parts = urlsplit(text if "://" in text else "https://" + text)
	local = frappe.conf.get("mii_test_erpnext")  # only ever set on a developer's own machine
	if local and text == local:
		return text
	if parts.scheme != "https" or not parts.hostname or "." not in parts.hostname or parts.username:
		raise Rejected("Enter the address of your ERPNext, like https://shop.example.com")
	return f"https://{parts.hostname}" + (f":{parts.port}" if parts.port else "")


class Site:
	"""One ERPNext site, spoken to with one user's API key."""

	def __init__(self, url, key, secret):
		self.url = url
		self.session = requests.Session()
		self.session.trust_env = False
		self.session.headers.update({"Authorization": f"token {key}:{secret}", "Accept": "application/json"})
		if url != frappe.conf.get("mii_test_erpnext"):
			self.session.mount("https://", PublicAdapter())
		else:
			self.session.headers["Host"] = "test.localhost"
		self.known = {}

	def call(self, method, path, params=None, body=None):
		try:
			r = self.session.request(method, self.url + path, params=params, json=body, timeout=(10, 40), allow_redirects=False)
		except requests.RequestException:
			raise Unreachable(f"{urlsplit(self.url).hostname} does not answer. Check the address.") from None
		if r.status_code == 401:
			raise Unreachable("ERPNext did not accept the API key and secret.")
		if r.status_code in (429, 502, 503, 504) or 300 <= r.status_code < 400:
			raise Unreachable(f"{urlsplit(self.url).hostname} is not ready ({r.status_code}).")
		try:
			answer = r.json()
		except ValueError:
			raise Unreachable("That address does not answer like an ERPNext site.") from None
		if not r.ok:
			raise Rejected(_reason(answer) or f"ERPNext answered with error {r.status_code}.")
		return answer

	def find(self, doctype, filters, fields=("name",), limit=20, order=None):
		"""The documents that fit. No limit is written as 0."""
		params = {"filters": json.dumps(filters), "fields": json.dumps(list(fields)), "limit_page_length": limit}
		if order:
			params["order_by"] = order
		return self.call("GET", f"/api/resource/{quote(doctype)}", params)["data"]

	def get(self, doctype, name):
		return self.call("GET", f"/api/resource/{quote(doctype)}/{quote(name, safe='')}")["data"]

	def add(self, doctype, **doc):
		return self.call("POST", f"/api/resource/{quote(doctype)}", body=doc)["data"]

	def change(self, doctype, name, **values):
		return self.call("PUT", f"/api/resource/{quote(doctype)}/{quote(name, safe='')}", body=values)["data"]

	def delete(self, doctype, name):
		self.call("DELETE", f"/api/resource/{quote(doctype)}/{quote(name, safe='')}")

	def ensure(self, doctype, filters, make):
		"""The name of the document that fits, added first if there is none. Asks only once in a run."""
		key = (doctype, json.dumps(filters))
		if key not in self.known:
			found = self.find(doctype, filters, limit=1)
			self.known[key] = (found[0] if found else self.add(doctype, **make()))["name"]
		return self.known[key]


class Here(Site):
	"""The ERPNext on this same site, used directly and with the rights of the Frappe user who connected it."""

	def __init__(self, user):
		if not frappe.db.get_value("User", user, "enabled"):
			raise Unreachable(f"The user {user} is not active any more. Connect this shop again in Mii Settings.")
		self.user = user
		self.known = {}

	def _do(self, work):
		"""Does one thing the way a request to another site would: as that user, and either wholly or not at all."""
		before, messages = frappe.session.user, frappe.local.message_log
		# In a background job, with the rights of the System Manager who connected the shop, and set back below.
		frappe.set_user(self.user)  # nosemgrep
		frappe.local.message_log = []
		try:
			answer = work()
			# Each thing sent stands by itself, as with a request to another site: a later refusal must not undo it.
			frappe.db.commit()  # nosemgrep
			return answer
		except (frappe.ValidationError, frappe.PermissionError, frappe.DoesNotExistError, frappe.NameError) as e:
			frappe.db.rollback()
			said = " ".join(m.get("message") or "" for m in frappe.local.message_log) or str(e) or "You are not allowed to do this."
			raise Rejected(_with_hint(_plain(said), type(e).__name__)) from None
		finally:
			frappe.set_user(before)  # nosemgrep
			frappe.local.message_log = messages

	def find(self, doctype, filters, fields=("name",), limit=20, order=None):
		return self._do(lambda: frappe.get_list(doctype, filters=filters, fields=list(fields), limit_page_length=limit, order_by=order))

	def get(self, doctype, name):
		def work():
			doc = frappe.get_doc(doctype, name)
			doc.check_permission("read")
			return doc.as_dict()

		return self._do(work)

	def add(self, doctype, **doc):
		return self._do(lambda: frappe.get_doc({"doctype": doctype, **doc}).insert().as_dict())

	def change(self, doctype, name, **values):
		def work():
			doc = frappe.get_doc(doctype, name)
			doc.update(values)
			return doc.save().as_dict()

		return self._do(work)

	def delete(self, doctype, name):
		self._do(lambda: frappe.delete_doc(doctype, name, ignore_missing=False))


def is_here():
	"""True when ERPNext is installed on this same site."""
	return "erpnext" in frappe.get_installed_apps()


def _plain(text):
	return re.sub(r"\s+", " ", strip_html(text)).strip()[:300]


def _reason(answer):
	"""The words ERPNext would have shown on its own screen."""
	texts = []
	for m in json.loads(answer.get("_server_messages") or "[]"):
		try:
			m = json.loads(m)
		except ValueError:
			pass
		texts.append(m.get("message", "") if isinstance(m, dict) else str(m))
	text = " ".join(texts) or (answer.get("exception") or "").split(":", 1)[-1]
	return _with_hint(_plain(text), answer.get("exc_type"))


def _with_hint(text, problem):
	if problem == "NegativeStockError":
		text += " Receive it there with a time before the sale, or tick Allow Negative Stock on the item."
	return text


def check(url, key, secret):
	"""Signs in, and answers with the companies there and the time zone."""
	site = Site(clean_url(url), key, secret)
	user = site.call("GET", "/api/method/frappe.auth.get_logged_user").get("message")
	if not user or user == "Guest":
		raise Unreachable("ERPNext did not accept the API key and secret.")
	return site.url, companies(site), _clock(site)


def _clock(site):
	"""The time zone ERPNext works in. Sales are written in it, or they would seem to be from before their stock arrived."""
	try:
		zone = (site.call("GET", "/api/method/frappe.client.get_time_zone").get("message") or {}).get("time_zone")
	except Rejected:
		return None  # an older Frappe
	return zone if zone in available_timezones() else None


def companies(site):
	"""The currency of each company this user can see."""
	found = site.find("Company", [], ("name", "default_currency"), 50)
	if not found:
		raise Rejected("This user cannot see any company there.")
	return {c["name"]: c["default_currency"] for c in found}


def check_currency(team, company, currency):
	"""Prices and sales are bare numbers on the phones, so they can't move to another currency once there are sales."""
	ours = frappe.db.get_value("Mii Team", team, "currency")
	if currency in NOT_IN_HUNDREDTHS:
		raise Rejected(f"Mii can't work with {currency} yet, because it has three decimals.")
	if ours != currency and has_sales(team):
		raise Rejected(f"{company} uses {currency}, and this shop already has sales in {ours}.")


def has_sales(team):
	return bool(frappe.db.exists("Mii Record", {"team": team, "kind": "sale", "gone": 0}))


def warehouses(site, company):
	filters = [["company", "=", company], ["is_group", "=", 0], ["disabled", "=", 0]]
	return [w["name"] for w in site.find("Warehouse", filters, limit=100, order="name asc")]


def price_lists(site, currency):
	return [p["name"] for p in site.find("Price List", [["selling", "=", 1], ["enabled", "=", 1], ["currency", "=", currency]], limit=100, order="name asc")]


# What each record becomes


class Books:
	"""Writes one shop's records into one company of its ERPNext."""

	def __init__(self, link):
		self.link = link
		self.site = Here(link.user) if link.user else Site(link.url, link.api_key, link.get_password("api_secret"))
		self.team, self.zone = link.team, ZoneInfo(link.time_zone)
		self.company = self.site.get("Company", link.company)
		self._usual_tax = self._tax_account = None
		self.touched = set()  # the items whose stock changed in ERPNext in this run

	def name_there(self, kind, id):
		"""What ERPNext calls a customer or payment method that came from there."""
		return frappe.db.get_value("Mii Record", {"team": self.team, "kind": kind, "record_id": id}, "erpnext_name")

	def record(self, kind, id):
		data = frappe.db.get_value("Mii Record", {"team": self.team, "kind": kind, "record_id": id}, "data")
		if data is None:
			raise Rejected(f"The {kind} of this sale has not arrived yet.")
		return json.loads(data)

	def date(self, at):
		"""A phone's milliseconds as the date and time on ERPNext's clock."""
		t = datetime.fromtimestamp(at / 1000, self.zone)
		return t.strftime("%Y-%m-%d"), t.strftime("%H:%M:%S.%f")

	def send(self, kind, id):
		# What was deleted here on purpose is not made again there. A sale takes its invoice back instead.
		if kind != "sale" and self.record(kind, id).get("deleted"):
			return ""
		return getattr(self, kind)(id)

	def customer(self, id):
		if known := self.name_there("customer", id):
			return known
		name = self.record("customer", id)["name"]
		return self.site.ensure("Customer", [["customer_name", "=", name]], lambda: {"customer_name": name, "customer_type": "Individual"})

	def item(self, code):
		def make():
			i = self.record("item", code)
			group, uom = i["group"] or "Products", i["uom"] or "Nos"
			self.site.ensure("UOM", [["name", "=", uom]], lambda: {"uom_name": uom})
			self.site.ensure("Item Group", [["name", "=", group]], lambda: {"item_group_name": group, "parent_item_group": self.top_group()})
			barcodes = [{"barcode": b} for b in i.get("barcode", "").split()]
			return {"item_code": code, "item_name": i["name"], "item_group": group, "stock_uom": uom, "is_stock_item": 1, "barcodes": barcodes}

		name = self.site.ensure("Item", [["item_code", "=", code]], make)
		# Added on a phone: its price goes along once, and from then on ERPNext decides.
		if self.link.price_list and (price := self.record("item", code)["price"]):
			wanted = {"item_code": name, "price_list": self.link.price_list}
			self.site.ensure("Item Price", [[k, "=", v] for k, v in wanted.items()], lambda: {**wanted, "price_list_rate": price / 100})
		return name

	def top_group(self):
		return self.site.find("Item Group", [["is_group", "=", 1]], limit=1)[0]["name"]

	def method(self, id):
		return self.payment(id)[0]

	def payment(self, id):
		"""The name of the payment method there, and the account its money goes to in this company."""
		m = self.record("method", id)
		type, default = TYPES[m["type"]]
		name = self.name_there("method", id) or method_name(m)
		key = ("account", name)
		if key not in self.site.known:
			there = self.site.find("Mode of Payment", [["name", "=", name]])
			rows = self.site.get("Mode of Payment", name).get("accounts") or [] if there else []
			account = next((r["default_account"] for r in rows if r["company"] == self.company["name"]), None)
			if not account:
				account = self.company.get(default)
				if not account:
					what = "Cash" if type == "Cash" else "Bank"
					raise Rejected(f"In ERPNext, open the company {self.company['name']} and choose its Default {what} Account.")
				rows.append({"company": self.company["name"], "default_account": account})
				if there:
					self.site.change("Mode of Payment", name, accounts=rows)
				else:
					self.site.add("Mode of Payment", mode_of_payment=name, type=type, enabled=1, accounts=rows)
			self.site.known[key] = account
		return name, self.site.known[key]

	def sale(self, id):
		"""Makes ERPNext match the sale: one right invoice, or none while the sale is open or gone."""
		s = self.record("sale", id)
		wanted = bool(s["lines"]) and s["closedAt"] is not None
		came = [p for p in s.get("installments") or [] if not p.get("cancelled")] if wanted else []
		later = wanted and (s["settledAt"] is not None or bool(came))
		method = s["method"] if wanted and not later and s["method"] != UNPAID else None
		parts = _parts(s) if wanted and s["method"] != UNPAID and not came else []
		# A sale that was paid in one way keeps the mark that it always had, so nothing is sent again.
		split = [[p, amount] for p, amount in parts] if len(parts) > 1 else None
		mark = _mark(id, [s["customer"], s["closedAt"], split if split and method else method, s["lines"]])

		found = self.site.find("Sales Invoice", [["remarks", "like", f"{_mark(id)}%"], ["docstatus", "<", 2]], ("name", "remarks", "docstatus", "update_stock"))
		right = next((d["name"] for d in found if wanted and d["remarks"] == mark and d["docstatus"] == 1), None)
		payments = self.site.find("Payment Entry", [["reference_no", "like", f"{_mark(id)}%"], ["docstatus", "<", 2]], ("name", "reference_no", "docstatus"))
		missing = dict(self.later_marks(id, right, s, parts)) if later and right else {}
		for p in payments:
			if p["reference_no"] in missing and p["docstatus"] == 1:
				del missing[p["reference_no"]]
			else:
				self.undo("Payment Entry", p)
		for d in found:
			if d["name"] != right:
				self.undo("Sales Invoice", d)
		if not wanted:
			return ""
		if not right:
			# Older sales were counted there already, unless a corrected one had taken its items out of the stock.
			from_stock = bool(self.link.warehouse) and (s["closedAt"] >= cint(self.link.stock_from) or any(d["update_stock"] for d in found))
			right = self.invoice(s, parts if method else [], mark, from_stock)
			missing = dict(self.later_marks(id, right, s, parts)) if later else {}
		for paid_mark, (method, amount, at) in missing.items():
			self.pay_later(right, paid_mark, method, amount, at)
		return right

	def later_marks(self, id, invoice, s, parts):
		"""What marks each payment that came later, with the payment."""
		came = [p for p in s.get("installments") or [] if not p.get("cancelled")]
		if not came:
			for method, amount in parts:
				yield _mark(id, [invoice, method, s["settledAt"]] + ([amount] if len(parts) > 1 else [])), (method, amount if len(parts) > 1 else None, s["settledAt"])
			return
		for p in came:
			yield _mark(id, [invoice, p["id"], p["method"], p["amount"]]), (p["method"], p["amount"], p["at"])
		# A phone with a version before 0.19 took the rest without saying so.
		rest = tax.total(s) - sum(p["amount"] for p in came)
		if s["method"] != UNPAID and rest > 0:
			yield _mark(id, [invoice, "rest", s["method"], rest]), (s["method"], rest, s["settledAt"] or s["closedAt"])

	def undo(self, doctype, d):
		if d.get("update_stock"):
			self.touched.update(i["item_code"] for i in self.site.get(doctype, d["name"])["items"])
		if d["docstatus"] == 1:
			self.site.change(doctype, d["name"], docstatus=2)
		else:
			self.site.delete(doctype, d["name"])

	def invoice(self, s, parts, mark, from_stock):
		date, time = self.date(s["closedAt"])
		total, taxes = tax.total(s) / 100, tax.of(s)
		doc = {
			"company": self.company["name"], "customer": self.customer(s["customer"]), "currency": self.company["default_currency"],
			"set_posting_time": 1, "posting_date": date, "posting_time": time, "due_date": date,
			"update_stock": int(from_stock), "ignore_pricing_rule": 1, "disable_rounded_total": 1, "remarks": mark,
			"items": [
				{"item_code": self.item(line["code"]), "item_name": line["name"], "qty": line["qty"], "rate": line["rate"] / 100}
				for line in s["lines"]
			],
		}
		if self.link.price_list:
			doc["selling_price_list"] = self.link.price_list
		if from_stock:
			doc["set_warehouse"] = self.link.warehouse
			for item in doc["items"]:
				item["warehouse"] = self.link.warehouse
		if parts:
			sums = {}
			for method, amount in parts:
				there = self.payment(method)
				sums[there] = sums.get(there, 0) + amount
			doc |= {"is_pos": 1, "payments": [{"mode_of_payment": name, "account": account, "amount": amount / 100} for (name, account), amount in sums.items()]}
		# As a draft first, so that a tax or price rule in ERPNext can never change the total unnoticed.
		draft = self.draft(doc, self.tax_rows(taxes), total, taxes)
		if not draft and (taxes or self.has_taxes()):
			draft = self.draft(doc, self.exact_rows(taxes), total, taxes)
		if not draft:
			raise Rejected(f"ERPNext makes the total {self.wrong:.2f} instead of {total:.2f}. Set up the same sales tax there and in Mii.")
		try:
			self.site.change("Sales Invoice", draft["name"], docstatus=1)
		except Rejected:
			self.site.delete("Sales Invoice", draft["name"])
			raise
		if from_stock:
			self.touched.update(line["code"] for line in s["lines"])
		return draft["name"]

	def draft(self, doc, rows, total, taxes):
		"""The invoice, not submitted yet, or None if ERPNext works out another total or tax."""
		draft = self.site.add("Sales Invoice", **doc, taxes=rows)
		wanted = sum(t["amount"] for t in taxes) / 100
		# One side may round a tax that is in the prices the other way. The total is the same then.
		if abs(draft["grand_total"] - total) < 0.005 and (not rows or rows[0]["charge_type"] == "Actual" or abs(draft["total_taxes_and_charges"] - wanted) < 0.015):
			return draft
		self.wrong = draft["grand_total"]
		self.site.delete("Sales Invoice", draft["name"])
		return None

	def usual_tax(self):
		"""The rows of the company's default sales tax, if it is one that Mii can work with: a share of the price."""
		if self._usual_tax is None:
			self._usual_tax = []
			try:
				default = self.site.find("Sales Taxes and Charges Template", [["company", "=", self.company["name"]], ["is_default", "=", 1], ["disabled", "=", 0]], limit=1)
				rows = self.site.get("Sales Taxes and Charges Template", default[0]["name"])["taxes"] if default else []
			except Rejected:
				rows = []  # this user may not see taxes
			if rows and all(r["charge_type"] == "On Net Total" for r in rows) and len({r["included_in_print_rate"] for r in rows}) == 1 and sum(r["rate"] for r in rows) > 0:
				self._usual_tax = [{k: r[k] for k in ("charge_type", "account_head", "rate", "description", "included_in_print_rate", "cost_center")} for r in rows]
		return self._usual_tax

	def has_taxes(self):
		return any(not json.loads(d).get("deleted") for d in frappe.get_all("Mii Record", {"team": self.team, "kind": "tax"}, pluck="data"))

	def tax_rows(self, taxes):
		"""The tax as ERPNext would write it, right as long as all items have the same one. Where they don't, ERPNext may know that itself."""
		if not taxes:
			return []
		main = max(taxes, key=lambda t: t["amount"])
		usual = self.usual_tax()
		if usual and round(sum(r["rate"] for r in usual) * 100) == main["rate"] and bool(usual[0]["included_in_print_rate"]) == main["included"]:
			return usual
		return [self.tax_row(main, charge_type="On Net Total", rate=main["rate"] / 100, included_in_print_rate=int(main["included"]))]

	def exact_rows(self, taxes):
		"""The tax as amounts, for a mix of taxes. One that is in the prices is taken out of the income again."""
		rows = []
		for t in taxes:
			amount = t["amount"] / 100
			rows.append(self.tax_row(t, charge_type="Actual", tax_amount=amount))
			if t["included"]:
				rows.append(self.tax_row(t, charge_type="Actual", tax_amount=-amount, account_head=self.company["default_income_account"]))
		# Without a row, ERPNext would add its own tax.
		return rows or [self.tax_row({"name": "No tax", "rate": 0}, charge_type="Actual", tax_amount=0)]

	def tax_row(self, t, **values):
		return {"account_head": self.tax_account(t["name"]), "description": f"{t['name']} {t['rate'] / 100:g}%", "cost_center": self.company.get("cost_center"), **values}

	def tax_account(self, name):
		"""Where the tax goes: to the account of the default sales tax, or else to one for taxes, added if there is none."""
		if usual := self.usual_tax():
			return usual[0]["account_head"]
		if not self._tax_account:
			ours = [["company", "=", self.company["name"]], ["account_type", "=", "Tax"], ["root_type", "=", "Liability"], ["disabled", "=", 0]]
			found = self.site.find("Account", [*ours, ["is_group", "=", 0]], ("name", "account_name"), order="creation asc")
			group = found or self.site.find("Account", [*ours, ["is_group", "=", 1]], limit=1)
			if not group:
				raise Rejected(f"In ERPNext, add an account of the type Tax for {self.company['name']}.")
			same = [a for a in found if a["account_name"].casefold() == name.casefold()]
			self._tax_account = (same or found or [self.site.add("Account", account_name=name, parent_account=group[0]["name"], company=self.company["name"], account_type="Tax")])[0]["name"]
		return self._tax_account

	def pay_later(self, invoice, mark, method, part, at):
		"""Records money that came after the invoice: all of it, or [part] of it in hundredths. What is too much stays the customer's."""
		name, account = self.payment(method)
		i = self.site.get("Sales Invoice", invoice)
		date, _ = self.date(at)
		amount = i["grand_total"] if part is None else part / 100
		left = min(amount, i["outstanding_amount"])
		self.site.add(
			"Payment Entry", docstatus=1, payment_type="Receive", company=self.company["name"], posting_date=date,
			mode_of_payment=name, party_type="Customer", party=i["customer"], paid_from=i["debit_to"], paid_to=account,
			paid_amount=amount, received_amount=amount, source_exchange_rate=1, target_exchange_rate=1,
			reference_no=mark, reference_date=date,
			references=[{"reference_doctype": "Sales Invoice", "reference_name": invoice, "allocated_amount": left}] if left > 0 else [],
		)  # fmt: skip


def account_words(books, account):
	"""An account's name without its number and the company's letters: "VAT" for "2310 - VAT - MR"."""
	return books.site.get("Account", account)["account_name"]


def _parts(s):
	"""What was paid through each method, in hundredths. Only a sale that was paid in several ways says so itself."""
	parts = [(p["method"], p["amount"]) for p in s.get("payments") or []]
	total = tax.total(s)
	return parts if len(parts) > 1 and sum(amount for _, amount in parts) == total else [(s["method"], total)]


def method_name(m):
	"""What a payment method set up on a phone is called in ERPNext."""
	return "Cash" if m["type"] == "CASH" else " ".join(w for w in (m["network"], m["number"]) if w)


def _mark(id, contents=None):
	"""What is written on a document in ERPNext to know it again."""
	text = "" if contents is None else hashlib.sha256(json.dumps(contents, sort_keys=True).encode()).hexdigest()[:12]
	return f"Mii POS {id} {text}"


# Sending


def soon(team):
	"""Sends what is new after this request, in the background. Does nothing for a shop without ERPNext."""
	if frappe.db.exists("Mii ERPNext", team) and not frappe.db.get_value("Mii Team", team, "removed"):
		frappe.enqueue("mii.erpnext.send", team=team, job_id=f"mii-erpnext-{team}", deduplicate=True, enqueue_after_commit=True, timeout=600)


def send_all():
	"""Every few minutes, for what failed or was left over."""
	for team in frappe.get_all("Mii ERPNext", pluck="name"):
		soon(team)


def look(link):
	"""Notes which records are new or changed since the last look."""
	new = frappe.db.sql(
		"select kind, record_id, rev, data, pulled from `tabMii Record` where team = %s and rev > %s order by rev limit 500",
		(link.team, link.seen), as_dict=True,
	)  # fmt: skip
	for r in new:
		if r.kind not in ORDER or r.pulled == r.rev:
			continue  # not for ERPNext, or it just came from there
		old = frappe.db.get_value("Mii Posting", {"team": link.team, "kind": r.kind, "record_id": r.record_id})
		values = {"rev": r.rev, "status": "Waiting", "tries": 0, "next_try": None, "error": None}
		if old:
			frappe.db.set_value("Mii Posting", old, values)
		elif r.kind != "sale" or json.loads(r.data).get("closedAt") is not None:
			frappe.get_doc({"doctype": "Mii Posting", "team": link.team, "kind": r.kind, "record_id": r.record_id, **values}).insert(ignore_permissions=True)
	if new:
		link.seen = new[-1].rev
		frappe.db.set_value("Mii ERPNext", link.name, "seen", link.seen)
		frappe.db.commit()  # nosemgrep
	return len(new) == 500


def send(team):
	"""Goes on for what comes in meanwhile: soon() does not start a second one while this one works."""
	for _ in range(5):
		if not _send_and_ask(team):
			return
		link = frappe.db.get_value("Mii ERPNext", team, ["seen", "brought"], as_dict=True)
		if not link or (link.brought and link.seen >= frappe.db.get_value("Mii Team", team, "seq")):
			return


def _send_and_ask(team):
	"""One round. True if it did something and all went well.

	It saves after every step, because what ERPNext already has must not be sent again if a later step fails.
	"""
	from mii import bring

	link = frappe.get_doc("Mii ERPNext", team)
	while look(link):
		pass
	due = frappe.get_all(
		"Mii Posting", {"team": team, "status": ("!=", "Sent")}, ["name", "kind", "record_id", "rev", "tries", "next_try"], limit=0
	)
	due = sorted((p for p in due if not p.next_try or p.next_try <= now_datetime()), key=lambda p: (ORDER.index(p.kind), p.rev))
	ask = (link.items or link.warehouse) and (not link.brought or link.brought < add_to_date(now_datetime(), minutes=-FRESH))
	if not due and not ask:
		return False
	# Noted before asking, so that a wish for news that comes in meanwhile is not lost.
	if ask or not link.brought:
		frappe.db.set_value("Mii ERPNext", team, "brought", now_datetime())
	frappe.db.commit()  # nosemgrep
	problem = None
	try:
		books = Books(link)
		for p in due[:BATCH]:
			_send_one(books, p)
		if ask:
			bring.everything(books)
		elif books.touched:
			bring.stock(books, books.touched)
	except (Unreachable, Rejected) as e:
		problem = str(e)
	frappe.db.set_value("Mii ERPNext", team, {"problem": problem} if problem else {"problem": None, "last_sent": now_datetime()})
	frappe.db.commit()  # nosemgrep
	if not problem and len(due) > BATCH:
		frappe.enqueue("mii.erpnext.send", team=team, timeout=600)
	return not problem


def _send_one(books, p):
	try:
		values = {"status": "Sent", "document": books.send(p.kind, p.record_id), "error": None, "next_try": None}
	except Rejected as e:
		wait = min(5 * 2**p.tries, MAX_WAIT)
		values = {"status": "Failed", "error": str(e), "tries": p.tries + 1, "next_try": add_to_date(now_datetime(), minutes=wait)}
	# Only if the record did not change meanwhile: then it has to go again.
	if frappe.db.get_value("Mii Posting", p.name, "rev", for_update=True) == p.rev:
		frappe.db.set_value("Mii Posting", p.name, values)
	frappe.db.commit()  # nosemgrep
