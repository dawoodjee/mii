"""Copies a shop's sales to the shop's own ERPNext.

Items, customers and payment methods are only added when they are missing, and never changed, except that a payment method
without an account for the company gets the company's default one: ERPNext needs it for the invoice. A sale becomes a submitted Sales Invoice, and money that came later becomes a Payment Entry. Both carry the
sale's id and a fingerprint of its contents, so ERPNext itself tells what has already arrived. A lost answer can then
never make a second invoice, and a corrected sale replaces the old invoice.

Stock is not touched yet: the invoices do not update it.
"""

import hashlib
import ipaddress
import json
import re
from datetime import datetime
from urllib.parse import quote, urlsplit
from zoneinfo import ZoneInfo

import frappe
import requests
from frappe.utils import add_to_date, now_datetime, strip_html
from requests.adapters import HTTPAdapter
from urllib3.connection import HTTPSConnection
from urllib3.connectionpool import HTTPSConnectionPool

CURRENCY = "ZMW"
UNPAID = "unpaid"
ORDER = ("customer", "item", "method", "sale")
TYPES = {"CASH": ("Cash", "default_cash_account"), "MOBILE": ("Phone", "default_bank_account"), "BANK": ("Bank", "default_bank_account")}
BATCH = 60  # records in one run; the rest follow in the next
MAX_WAIT = 6 * 60  # minutes between tries of a record that keeps failing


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

	def find(self, doctype, filters, fields=("name",), limit=20):
		params = {"filters": json.dumps(filters), "fields": json.dumps(list(fields)), "limit_page_length": limit}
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
	return re.sub(r"\s+", " ", strip_html(text)).strip()[:300]


def check(url, key, secret):
	"""Signs in, and answers with the companies that can be used."""
	site = Site(clean_url(url), key, secret)
	user = site.call("GET", "/api/method/frappe.auth.get_logged_user").get("message")
	if not user or user == "Guest":
		raise Unreachable("ERPNext did not accept the API key and secret.")
	companies = site.find("Company", [], ("name", "default_currency"), 50)
	usable = [c["name"] for c in companies if c["default_currency"] == CURRENCY]
	if not usable:
		raise Rejected(f"None of the companies there uses {CURRENCY}." if companies else "This user cannot see any company there.")
	return site.url, usable


# What each record becomes


class Books:
	"""Writes one shop's records into one company of its ERPNext."""

	def __init__(self, link):
		self.site = Site(link.url, link.api_key, link.get_password("api_secret"))
		self.team, self.zone = link.team, ZoneInfo(link.time_zone)
		self.company = self.site.get("Company", link.company)

	def record(self, kind, id):
		data = frappe.db.get_value("Mii Record", {"team": self.team, "kind": kind, "record_id": id}, "data")
		if data is None:
			raise Rejected(f"The {kind} of this sale has not arrived yet.")
		return json.loads(data)

	def date(self, at):
		"""A phone's milliseconds as the date and time on the shop's clock."""
		t = datetime.fromtimestamp(at / 1000, self.zone)
		return t.strftime("%Y-%m-%d"), t.strftime("%H:%M:%S")

	def send(self, kind, id):
		# What was deleted here on purpose is not made again there. A sale takes its invoice back instead.
		if kind != "sale" and self.record(kind, id).get("deleted"):
			return ""
		return getattr(self, kind)(id)

	def customer(self, id):
		name = self.record("customer", id)["name"]
		return self.site.ensure("Customer", [["customer_name", "=", name]], lambda: {"customer_name": name, "customer_type": "Individual"})

	def item(self, code):
		def make():
			i = self.record("item", code)
			group, uom = i["group"] or "Products", i["uom"] or "Nos"
			self.site.ensure("UOM", [["name", "=", uom]], lambda: {"uom_name": uom})
			self.site.ensure("Item Group", [["name", "=", group]], lambda: {"item_group_name": group, "parent_item_group": self.top_group()})
			return {"item_code": code, "item_name": i["name"], "item_group": group, "stock_uom": uom, "is_stock_item": 1}

		return self.site.ensure("Item", [["item_code", "=", code]], make)

	def top_group(self):
		return self.site.find("Item Group", [["is_group", "=", 1]], limit=1)[0]["name"]

	def method(self, id):
		return self.payment(id)[0]

	def payment(self, id):
		"""The name of the payment method there, and the account its money goes to in this company."""
		m = self.record("method", id)
		type, default = TYPES[m["type"]]
		name = "Cash" if type == "Cash" else " ".join(filter(None, [m["network"], m["number"]]))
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
		later = wanted and s["settledAt"] is not None
		method = s["method"] if wanted and not later and s["method"] != UNPAID else None
		mark = _mark(id, [s["customer"], s["closedAt"], method, s["lines"]])

		found = self.site.find("Sales Invoice", [["remarks", "like", f"{_mark(id)}%"], ["docstatus", "<", 2]], ("name", "remarks", "docstatus"))
		right = next((d["name"] for d in found if wanted and d["remarks"] == mark and d["docstatus"] == 1), None)
		paid_mark = _mark(id, [right, s["method"], s["settledAt"]]) if later and right else None
		payments = self.site.find("Payment Entry", [["reference_no", "like", f"{_mark(id)}%"], ["docstatus", "<", 2]], ("name", "reference_no", "docstatus"))
		has_payment = False
		for p in payments:
			if p["reference_no"] == paid_mark and p["docstatus"] == 1:
				has_payment = True
			else:
				self.undo("Payment Entry", p)
		for d in found:
			if d["name"] != right:
				self.undo("Sales Invoice", d)
		if not wanted:
			return ""
		right = right or self.invoice(s, method, mark)
		if later and not has_payment:
			self.pay_later(right, s, _mark(id, [right, s["method"], s["settledAt"]]))
		return right

	def undo(self, doctype, d):
		if d["docstatus"] == 1:
			self.site.change(doctype, d["name"], docstatus=2)
		else:
			self.site.delete(doctype, d["name"])

	def invoice(self, s, method, mark):
		date, time = self.date(s["closedAt"])
		total = sum(line["rate"] * line["qty"] for line in s["lines"]) / 100
		doc = {
			"company": self.company["name"], "customer": self.customer(s["customer"]), "currency": CURRENCY,
			"set_posting_time": 1, "posting_date": date, "posting_time": time, "due_date": date,
			"update_stock": 0, "ignore_pricing_rule": 1, "disable_rounded_total": 1, "remarks": mark,
			"items": [
				{"item_code": self.item(line["code"]), "item_name": line["name"], "qty": line["qty"], "rate": line["rate"] / 100}
				for line in s["lines"]
			],
		}
		if method:
			name, account = self.payment(method)
			doc |= {"is_pos": 1, "payments": [{"mode_of_payment": name, "account": account, "amount": total}]}
		# As a draft first, so that a tax or price rule in ERPNext can never change the total unnoticed.
		draft = self.site.add("Sales Invoice", **doc)
		if abs(draft["grand_total"] - total) > 0.005:
			self.site.delete("Sales Invoice", draft["name"])
			raise Rejected(f"ERPNext makes the total {draft['grand_total']:.2f} instead of {total:.2f}. Check its default sales tax.")
		self.site.change("Sales Invoice", draft["name"], docstatus=1)
		return draft["name"]

	def pay_later(self, invoice, s, mark):
		name, account = self.payment(s["method"])
		i = self.site.get("Sales Invoice", invoice)
		date, _ = self.date(s["settledAt"])
		amount = i["grand_total"]
		self.site.add(
			"Payment Entry", docstatus=1, payment_type="Receive", company=self.company["name"], posting_date=date,
			mode_of_payment=name, party_type="Customer", party=i["customer"], paid_from=i["debit_to"], paid_to=account,
			paid_amount=amount, received_amount=amount, source_exchange_rate=1, target_exchange_rate=1,
			reference_no=mark, reference_date=date,
			references=[{"reference_doctype": "Sales Invoice", "reference_name": invoice, "allocated_amount": amount}],
		)  # fmt: skip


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
		"select kind, record_id, rev, data from `tabMii Record` where team = %s and rev > %s order by rev limit 500",
		(link.team, link.seen), as_dict=True,
	)  # fmt: skip
	for r in new:
		if r.kind not in ORDER:
			continue
		old = frappe.db.get_value("Mii Posting", {"team": link.team, "kind": r.kind, "record_id": r.record_id})
		values = {"rev": r.rev, "status": "Waiting", "tries": 0, "next_try": None, "error": None}
		if old:
			frappe.db.set_value("Mii Posting", old, values)
		elif r.kind != "sale" or json.loads(r.data).get("closedAt") is not None:
			frappe.get_doc({"doctype": "Mii Posting", "team": link.team, "kind": r.kind, "record_id": r.record_id, **values}).insert(ignore_permissions=True)
	if new:
		link.seen = new[-1].rev
		frappe.db.set_value("Mii ERPNext", link.name, "seen", link.seen)
		frappe.db.commit()
	return len(new) == 500


def send(team):
	link = frappe.get_doc("Mii ERPNext", team)
	while look(link):
		pass
	due = frappe.get_all(
		"Mii Posting", {"team": team, "status": ("!=", "Sent")}, ["name", "kind", "record_id", "rev", "tries", "next_try"], limit=0
	)
	due = sorted((p for p in due if not p.next_try or p.next_try <= now_datetime()), key=lambda p: (ORDER.index(p.kind), p.rev))
	if not due:
		return
	problem = None
	try:
		books = Books(link)
		for p in due[:BATCH]:
			_send_one(books, p)
	except (Unreachable, Rejected) as e:
		problem = str(e)
	frappe.db.set_value("Mii ERPNext", team, {"problem": problem} if problem else {"problem": None, "last_sent": now_datetime()})
	frappe.db.commit()
	if not problem and len(due) > BATCH:
		frappe.enqueue("mii.erpnext.send", team=team, timeout=600)


def _send_one(books, p):
	try:
		values = {"status": "Sent", "document": books.send(p.kind, p.record_id), "error": None, "next_try": None}
	except Rejected as e:
		wait = min(5 * 2**p.tries, MAX_WAIT)
		values = {"status": "Failed", "error": str(e), "tries": p.tries + 1, "next_try": add_to_date(now_datetime(), minutes=wait)}
	# Only if the record did not change meanwhile: then it has to go again.
	if frappe.db.get_value("Mii Posting", p.name, "rev", for_update=True) == p.rev:
		frappe.db.set_value("Mii Posting", p.name, values)
	frappe.db.commit()
