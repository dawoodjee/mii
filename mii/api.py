"""What a phone running Mii POS can ask the server.

Phones are not Frappe users. Each one gets its own token when it starts or joins a team, and sends it with every
request. Only a hash of the token is kept here. That is why these methods are open to guests: each one asks `_me()` first, except
`start`, which only makes something new, `join`, which needs a code, those about the Android app, and those for reports sent as a link. All of them are limited
in how often they answer.
"""

import base64
import binascii
import hashlib
import json
import re
import secrets
import time
from datetime import UTC, datetime
from functools import wraps
from zoneinfo import available_timezones

import frappe
from frappe.rate_limiter import rate_limit
from frappe.utils import add_days, cint, convert_utc_to_system_timezone, now_datetime

from mii import android, erpnext, fi, mail, plans, tax

KINDS = {"customer", "item", "sale", "opening", "move", "method", "tax", "shift", "purchase", "expense", "count", "loss", "return", "supplier", "photo", "cash"}
MAX_CHANGES = 200
PAGE = 100  # with a photo on every item this is 3 MB, which a slow connection can still take
MAX_PAGE = 4_000_000  # characters; the photos of purchases are larger, so fewer of them go at once
MAX_RECORD = 300_000  # characters; an item's photo is about 30,000
MAX_TEAM = 200_000_000
CODE_SECONDS = 600
RECOVERY_LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"  # without the ones that look alike
RECOVERY_LENGTH = 16
REPORT_DAYS = 30
MAX_REPORT = 300_000  # characters; a month with 500 different items is about 60,000
LINK_LETTERS = "23456789abcdefghjkmnpqrstuvwxyz"
MAX_BILLS = 50  # in one request
MAX_PDF = 300_000  # bytes; a bill with 100 different items is about 20,000
DELIVERY_DAYS = 90


class Refused(Exception):
	"""A request that cannot be done, with words for the person holding the phone."""

	def __init__(self, reason, message):
		super().__init__(message)
		self.reason = reason


def answers(method):
	"""Turns Refused into an answer that the app can show, and leaves nothing half done."""

	# The rate limit counts by the function's full name, which wraps() keeps. Without it all the methods share one count.
	@wraps(method)
	def run(**kwargs):
		frappe.db.savepoint("mii_request")
		try:
			return method(**kwargs)
		except Refused as refused:
			frappe.db.rollback(save_point="mii_request")
			return {"error": refused.reason, "message": str(refused)}

	return run


def _hash(token):
	return hashlib.sha256(token.encode()).hexdigest()


def _name(value, what):
	value = value.strip() if isinstance(value, str) else ""
	if not value or len(value) > 100:
		raise Refused("name", f"Enter {what}")
	return value


def _add_phone(team, phone):
	token = secrets.token_urlsafe(32)
	doc = frappe.get_doc({"doctype": "Mii Phone", "team": team, "phone_name": phone, "token_hash": _hash(token)})
	doc.insert(ignore_permissions=True)
	return doc.name, token


def _me():
	"""The phone that is asking."""
	token = frappe.get_request_header("X-Mii-Phone") or ""
	phone = token and frappe.db.get_value(
		"Mii Phone", {"token_hash": _hash(token), "removed": 0}, ["name", "team", "phone_name", "forget_users"], as_dict=True
	)
	if not phone or frappe.db.get_value("Mii Team", phone.team, "removed"):
		raise Refused("removed", "This phone is no longer part of the shop")
	return phone


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=10, seconds=3600)
@answers
def start(shop: str | None = None, phone: str | None = None, currency: str | None = None, **_):
	"""Makes a new team, with this phone as its first."""
	team = frappe.get_doc({"doctype": "Mii Team", "team_name": _name(shop, "the shop's name"), "currency": _currency(currency or "ZMW")})
	team.insert(ignore_permissions=True)
	me, token = _add_phone(team.name, _name(phone, "a name for this phone"))
	return {"token": token, "phone": me, "shop": team.team_name}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def invite(**_):
	"""A code that lets one more phone in. It works once, for ten minutes."""
	return new_code(_me().team)


def new_code(team):
	code = f"{secrets.randbelow(10**8):08d}"
	frappe.cache.set_value(f"mii-invite:{code}", team, expires_in_sec=CODE_SECONDS)
	return {"code": code, "seconds": CODE_SECONDS}


def _use_invite(code):
	"""The team that a code is for. Of two phones that scan it at the same moment, only the one that deletes it gets in."""
	key = f"mii-invite:{code}"
	team = frappe.cache.get_value(key, expires=True)
	deleted = frappe.cache.delete(frappe.cache.make_key(key))
	frappe.cache.delete_value(key)
	return team if deleted else None


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def name_phone(name: str | None = None, **_):
	"""A phone joins before anyone has said who uses it, so it can change its own name, and only that."""
	me = _me()
	frappe.db.set_value("Mii Phone", me.name, "phone_name", _name(name, "a name for this phone"))
	return {}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def recovery(**_):
	"""A code to keep in a safe place. It brings the shop back on a new phone when all its phones are lost.

	It does not expire and works more than once. A new one replaces the old one, and only its hash is kept here.
	"""
	team = _me().team
	code = "".join(secrets.choice(RECOVERY_LETTERS) for _ in range(RECOVERY_LENGTH))
	frappe.db.set_value("Mii Team", team, {"recovery_hash": _hash(code), "recovery_made": now_datetime()})
	return {"code": code}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=20, seconds=3600)
@answers
def join(code: str | int | None = None, phone: str | None = None, currency: str | None = None, **_):
	"""Lets a phone in. One that brings its own sales also says what currency they are in."""
	phone = _name(phone, "a name for this phone")
	code = "".join(c for c in str(code or "").upper() if c.isalnum())
	if len(code) == RECOVERY_LENGTH:
		team = frappe.db.get_value("Mii Team", {"recovery_hash": _hash(code), "removed": 0})
	else:
		team = _use_invite(code)
	if not team or frappe.db.get_value("Mii Team", team, "removed"):
		raise Refused("code", "That code is wrong or too old. Ask for a new one.")
	theirs = frappe.db.get_value("Mii Team", team, "currency")
	if currency and currency != theirs:
		raise Refused("currency", f"This phone has sales in {currency}, and that shop uses {theirs}.")
	me, token = _add_phone(team, phone)
	return {"token": token, "phone": me, "shop": frappe.db.get_value("Mii Team", team, "team_name")}


def _currency(code):
	if not isinstance(code, str) or not (len(code) == 3 and code.isascii() and code.isupper()) or code in erpnext.NOT_IN_HUNDREDTHS:
		raise Refused("currency", "Mii can't work with this currency")
	return code


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def set_currency(currency: str | None = None, **_):
	"""Only for a shop without sales, because their amounts would then mean something else."""
	team = _me().team
	if frappe.db.exists("Mii ERPNext", team):
		raise Refused("currency", "The currency comes from ERPNext")
	if erpnext.has_sales(team):
		raise Refused("currency", "This shop already has sales, so its currency stays")
	frappe.db.set_value("Mii Team", team, "currency", _currency(currency))
	return _settings(team)


def _settings(team):
	"""What all the phones of a shop have to know about it."""
	link = frappe.db.get_value("Mii ERPNext", team, ["items", "warehouse"], as_dict=True) or frappe._dict()
	return {"currency": frappe.db.get_value("Mii Team", team, "currency"), "items": bool(link.get("items")), "stock": bool(link.warehouse), "email": may_email(team)} | plans.state(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def plans_offered(**_):
	"""The plans to choose from, and the shop's own."""
	team = _me().team
	return plans.offered(team) | {"now": plans.state(team)}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def choose_plan(plan: str | None = None, who: str | None = None, **_):
	me = _me()
	if not plans.is_on() or not plans.choose(me.team, me.name, plan, _name(who, "your name")):
		raise Refused("plan", "This plan is not offered any more")
	return _settings(me.team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def phones(**_):
	me = _me()
	rows = frappe.get_all(
		"Mii Phone", {"team": me.team, "removed": 0}, ["name", "phone_name", "last_seen"], order_by="creation"
	)
	made = frappe.db.get_value("Mii Team", me.team, "recovery_made")
	return {"recovery": _seconds_ago(made), "phones": [{"id": r.name, "name": r.phone_name, "me": r.name == me.name, "seen": _seconds_ago(r.last_seen)} for r in rows]}


def _seconds_ago(at):
	return None if at is None else max(0, int((now_datetime() - at).total_seconds()))


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def remove_phone(phone: str | None = None, **_):
	"""Cuts off a phone of the same team, or this one."""
	me = _me()
	if not frappe.db.exists("Mii Phone", {"name": str(phone or ""), "team": me.team}):
		raise Refused("phone", "That phone is not part of the shop")
	frappe.db.set_value("Mii Phone", phone, "removed", 1)
	return {"removed": phone}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def sync(cursor: int | str = 0, changes: list | str | None = None, use: dict | None = None, **_):
	"""Takes in a phone's changes, and answers with what is new to it.

	A change is accepted only if it started from the latest revision. Otherwise the answer has the latest version, and
	the phone joins the two and sends the result.
	"""
	me = _me()
	changes = [_checked(me.team, c) for c in _list(changes)]
	cursor = cint(cursor)

	# Holding the team's row makes the phones take turns, so revisions become visible in the order they were given.
	# A phone that has read up to a revision can then never miss an earlier one.
	# The transaction has to begin with the lock: it reads the data as it was at its first ordinary read, and a read
	# from before the lock would not see what the phone ahead in the queue has just written.
	_begin()
	seq, size = lock(me.team)
	accepted, refused, start_seq = {}, [], seq
	have = _records("name in %(names)s", names=[c["name"] for c in changes]) if changes else {}
	for c in changes:
		old = have.get(c["name"])
		if (old.rev if old else 0) != c["rev"]:
			refused.append(c["name"])
			continue
		if old:
			c["data"] = _with_what_is_new(c["kind"], json.loads(old.data), c["data"])
		seq += 1
		size += len(c["data"]) - (len(old.data) if old else 0)
		applied = json.loads(old.applied) if old else {}
		applied[me.name] = c["change"]
		row = frappe._dict(c, rev=seq, applied=json.dumps(applied))
		_save(me.team, row, new=not old)
		if old and c["kind"] == "sale" and json.loads(old.data).get("deleted"):
			seq = take_again(me.team, c["record_id"], seq) # sold on this phone after all
		have[c["name"]] = row
		accepted[c["name"]] = row
	if size > MAX_TEAM:
		raise Refused("full", "The shop's storage is full")
	if seq != start_seq:
		frappe.db.sql("update `tabMii Team` set seq = %s, size = %s where name = %s", (seq, size, me.team))
		erpnext.soon(me.team)
		fi.soon(me.team)

	page = _records("team = %(team)s and rev > %(cursor)s order by rev limit %(limit)s", team=me.team, cursor=cursor, limit=PAGE)
	more = len(page) == PAGE
	sent = 0
	for i, r in enumerate(list(page.values())):
		sent += len(r.data)
		if i and sent > MAX_PAGE:
			page, more = dict(list(page.items())[:i]), True
			break
	plans.note_use(me, use)
	news = {name: have[name] for name in refused if name in have} | page
	frappe.db.sql("update `tabMii Phone` set last_seen = %s where name = %s", (now_datetime(), me.name))
	return {
		"accepted": [{"kind": r.kind, "id": r.record_id, "rev": r.rev} for r in accepted.values()],
		"records": [
			{"kind": r.kind, "id": r.record_id, "rev": r.rev, "doc": json.loads(r.data), "yours": json.loads(r.applied).get(me.name)}
			for r in news.values()
			if r.name not in accepted
		],
		"forget_users": me.forget_users,
		"settings": _settings(me.team),
		"cursor": max(r.rev for r in page.values()) if more else seq,
		"more": more,
	}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def erpnext_status(**_):
	"""How the shop's ERPNext is doing, and what it refused."""
	return _erpnext_status(_me().team)


def _erpnext_status(team):
	link = frappe.db.get_value(
		"Mii ERPNext", team, ["url", "company", "problem", "last_sent", "seen", "items", "price_list", "warehouse"], as_dict=True
	)
	if not link:
		return {"connected": False, "here": erpnext.is_here()}
	seq = frappe.db.get_value("Mii Team", team, "seq")
	postings = {"team": team, "status": ("!=", "Sent")}
	failed = frappe.get_all("Mii Posting", postings | {"status": "Failed"}, ["kind", "record_id", "error"], order_by="rev", limit=20)
	return {
		"connected": True, "url": link.url, "company": link.company, "problem": link.problem,
		"items": bool(link.get("items")), "price_list": link.price_list, "stock": bool(link.warehouse), "warehouse": link.warehouse,
		"sent": _seconds_ago(link.last_sent), "waiting": frappe.db.count("Mii Posting", postings) or int(seq > link.seen),
		"failed": [{"kind": f.kind, "id": f.record_id, "error": f.error} for f in failed],
	}  # fmt: skip


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=20, seconds=3600)
@answers
def connect_erpnext(url: str | None = None, key: str | None = None, secret: str | None = None, company: str | None = None, zone: str | None = None, **_):
	"""Connects the shop to its own ERPNext. With several companies there and none named, answers with their names."""
	me = _me()
	key, secret = (v.strip() if isinstance(v, str) else "" for v in (key, secret))
	if not key or not secret:
		raise Refused("erpnext", "Enter the API key and the API secret")
	if zone not in available_timezones():
		raise Refused("erpnext", "This phone's time zone is not known")
	try:
		url, companies, clock = erpnext.check(url, key, secret)
		if company not in companies:
			if len(companies) > 1:
				return {"companies": list(companies)}
			company = next(iter(companies))
		link_erpnext(me.team, company, companies[company], url=url, api_key=key, api_secret=secret, time_zone=clock or zone)
	except (erpnext.Unreachable, erpnext.Rejected) as e:
		raise Refused("erpnext", str(e)) from None
	return _erpnext_status(me.team)


def link_erpnext(team, company, currency, **how):
	erpnext.check_currency(team, company, currency)
	_forget_erpnext(team)
	frappe.get_doc({"doctype": "Mii ERPNext", "team": team, "company": company, **how}).insert(ignore_permissions=True)
	frappe.db.set_value("Mii Team", team, "currency", currency)
	erpnext.soon(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def use_erpnext(items: bool | int | None = None, price_list: str | None = None, stock: bool | int | None = None, warehouse: str | None = None, **_):
	"""Turns on or off that ERPNext decides the items and prices, or that sales come out of its stock.

	With several price lists or warehouses there and none named, answers with their names.
	"""
	team = _me().team
	if not frappe.db.exists("Mii ERPNext", team):
		raise Refused("erpnext", "ERPNext is not connected")
	try:
		choices = share_erpnext(team, items, price_list, stock, warehouse)
	except (erpnext.Unreachable, erpnext.Rejected) as e:
		raise Refused("erpnext", str(e)) from None
	return choices or _erpnext_status(team)


def share_erpnext(team, items=None, price_list=None, stock=None, warehouse=None):
	link = frappe.get_doc("Mii ERPNext", team)
	new = {}
	if items is not None or stock is not None:
		books = erpnext.Books(link)
	if items is not None:
		if cint(items):
			lists = erpnext.price_lists(books.site, books.company["default_currency"])
			if price_list not in lists:
				if not lists:
					raise erpnext.Rejected(f"ERPNext has no selling price list in {books.company['default_currency']}.")
				if len(lists) > 1:
					return {"price_lists": lists}
				price_list = lists[0]
			new |= {"items": 1, "price_list": price_list}
		else:
			new |= {"items": 0, "price_list": None}
	if stock is not None:
		if cint(stock):
			places = erpnext.warehouses(books.site, link.company)
			if warehouse not in places:
				if not places:
					raise erpnext.Rejected(f"{link.company} has no warehouse there.")
				if len(places) > 1:
					return {"warehouses": places}
				warehouse = places[0]
			# ERPNext's balance of this moment is right as it is, so only sales from now on are taken from it.
			new |= {"warehouse": warehouse, "stock_from": link.stock_from if link.warehouse else int(time.time() * 1000)}
		else:
			new |= {"warehouse": None, "stock_from": 0}
	if new:
		frappe.db.set_value("Mii ERPNext", team, new | {"brought": None})
		erpnext.soon(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def retry_erpnext(**_):
	"""Tries everything that failed again now."""
	team = _me().team
	frappe.db.set_value("Mii Posting", {"team": team, "status": "Failed"}, {"next_try": None})
	frappe.db.set_value("Mii ERPNext", {"team": team}, "brought", None)
	erpnext.soon(team)
	return _erpnext_status(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def disconnect_erpnext(**_):
	"""Forgets the key. What ERPNext already has stays there."""
	_forget_erpnext(_me().team)
	return {"connected": False}


def _forget_erpnext(team):
	frappe.db.delete("Mii Posting", {"team": team})
	if frappe.db.exists("Mii ERPNext", team):
		frappe.delete_doc("Mii ERPNext", team, ignore_permissions=True, force=True)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def fi_status(**_):
	"""How the shop's Fi is doing, and what it refused."""
	return _fi_status(_me().team)


def _fi_status(team):
	link = frappe.db.get_value("Mii Fi", team, ["connected", "url", "title", "account", "expenses", "purchases", "reports", "problem", "last_sent"], as_dict=True)
	if not link or not link.connected:
		return {"connected": False}
	kinds = ("in", [kind for kind in fi.KINDS if link[f"{kind}s"]] or ["none"])
	failed = frappe.get_all("Mii Fi Posting", {"team": team, "kind": kinds, "status": "Failed"}, ["kind", "record_id", "error"], order_by="creation", limit=20)
	return {
		"connected": True, "site": link.url, "name": link.title or link.account, "expenses": bool(link.expenses), "purchases": bool(link.purchases),
		"reports": bool(link.reports), "problem": link.problem, "sent": _seconds_ago(link.last_sent),
		"waiting": frappe.db.count("Mii Fi Posting", {"team": team, "kind": kinds, "status": ("!=", "Sent")}),
		"failed": [{"kind": f.kind, "id": f.record_id, "error": f.error} for f in failed],
	}  # fmt: skip


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=20, seconds=3600)
@answers
def connect_fi(
	link: str | None = None, expenses: bool | int = False, purchases: bool | int = False, past: bool | int = False, zone: str | None = None, **_
):  # fmt: skip
	"""Connects the shop to its own Fi, with a one-time link that someone signed in there has made."""
	team = _me().team
	if zone not in available_timezones():
		raise Refused("fi", "This phone's time zone is not known")
	try:
		fi.connect(team, link, cint(expenses), cint(purchases), cint(past), zone)
	except (erpnext.Unreachable, erpnext.Rejected) as e:
		raise Refused("fi", str(e)) from None
	return _fi_status(team)


def _with_fi():
	team = _me().team
	if not frappe.db.get_value("Mii Fi", team, "connected"):
		raise Refused("fi", "Fi is not connected")
	return team


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def use_fi(expenses: bool | int = False, purchases: bool | int = False, **_):
	"""Chooses what goes to Fi from now on. What is there stays there."""
	team = _with_fi()
	frappe.db.set_value("Mii Fi", team, {"expenses": cint(expenses), "purchases": cint(purchases), "seen": 0})
	fi.soon(team)
	return _fi_status(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def retry_fi(**_):
	"""Tries everything that failed again now."""
	team = _with_fi()
	frappe.db.set_value("Mii Fi Posting", {"team": team, "status": "Failed"}, {"next_try": None})
	fi.soon(team)
	return _fi_status(team)


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def disconnect_fi(**_):
	"""Forgets the key. What Fi already has stays there."""
	fi.disconnect(_me().team)
	return {"connected": False}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=60, seconds=3600)
@answers
def send_fi_report(period: str | None = None, to: str | None = None, sums: dict | str | None = None, **more):
	"""Sends the sums of a day, week or month to Fi. They are worked out on the phone, which has all the records."""
	team, start = _with_fi(), more.get("from")
	sums = frappe.parse_json(sums)
	if period not in ("day", "week", "month") or not all(isinstance(d, str) and re.fullmatch(r"20\d\d-\d\d-\d\d", d) for d in (start, to)):
		raise Refused("fi", "Choose a day, a week or a month")
	if not isinstance(sums, dict) or not all(type(sums.get(k)) is int for k in (*fi.SUMS, "itemsWithoutCost")):
		raise Refused("fi", "The server does not understand this version of the app")
	try:
		fi.send_report(team, period, start, to, sums)
	except (erpnext.Unreachable, erpnext.Rejected) as e:
		raise Refused("fi", str(e)) from None
	return _fi_status(team)


def lock(team):
	"""The team's last revision and its size. Everyone else who wants to change its records waits until this is done."""
	return frappe.db.sql("select seq, size from `tabMii Team` where name = %s for update", team)[0]


def returned(sale):
	"""How the ids begin of the records that put a deleted sale's items back in stock."""
	return f"B-{sale}-"


def take_again(team, sale, seq):
	"""The deleted sale is there again, so what it took leaves the stock again. Returns the last revision."""
	start = returned(sale)
	rows = frappe.db.sql(
		"select name, data from `tabMii Record` where team = %s and kind = 'move' and left(record_id, %s) = %s", (team, len(start), start), as_dict=True
	)
	for r in rows:
		doc = json.loads(r.data)
		if doc["qty"]:
			seq += 1
			data = json.dumps(doc | {"qty": 0}, separators=(",", ":"), ensure_ascii=False)
			frappe.db.sql("update `tabMii Record` set rev = %s, data = %s where name = %s", (seq, data, r.name))
	return seq


def _begin():
	if not frappe.in_test:
		# Whoever waited for the lock has to see what the other one saved, which takes a new transaction.
		frappe.db.commit()  # nosemgrep
	frappe.db.savepoint("mii_request")


def _list(changes):
	changes = json.loads(changes) if isinstance(changes, str) else changes or []
	if not isinstance(changes, list) or len(changes) > MAX_CHANGES:
		raise Refused("changes", "Too many changes at once")
	return changes


def _with_what_is_new(kind, old, data):
	"""A phone with an older version of the app leaves out what it does not know yet. That stays as it was."""
	new = json.loads(data)
	if kind in ("item", "customer"):
		new = {k: old[k] for k in ("tax", "barcode", "low", "orderQty", "phone", "email", "limit", "days") if k in old and k not in new} | new
	elif kind in ("purchase", "opening"):
		new = {k: old[k] for k in ("installments", "count", "made") if k in old and k not in new} | new
	elif kind == "sale":
		# What was paid in parts stays. The phones work out what such a phone took on top of it.
		if "installments" not in new and old.get("installments"):
			new["installments"] = old["installments"]
		# How a sale was paid in several ways is only still true if that phone did not record another payment.
		if "payments" not in new and old.get("payments") and all(old.get(k) == new.get(k) for k in ("closedAt", "method", "settledAt")):
			new["payments"] = old["payments"]
		if "tax" not in new:
			taxes = {(line["code"], line["rate"]): line["tax"] for line in old.get("lines", []) if line.get("tax")}
			new["lines"] = [line | ({"tax": taxes[line["code"], line["rate"]]} if (line["code"], line["rate"]) in taxes else {}) for line in new["lines"]]
	else:
		return data
	return json.dumps(new, separators=(",", ":"), ensure_ascii=False)


def _checked(team, c):
	if not isinstance(c, dict):
		raise Refused("record", "The server does not understand this version of the app")
	kind, id, doc, change = c.get("kind"), c.get("id"), c.get("doc"), c.get("change")
	data = json.dumps(doc, separators=(",", ":"), ensure_ascii=False)
	if kind not in KINDS or not isinstance(doc, dict) or not isinstance(change, str) or len(change) > 60:
		raise Refused("record", "The server does not understand this version of the app")
	if not isinstance(id, str) or not 0 < len(id) <= 140 or len(data) > MAX_RECORD:
		raise Refused("record", f"This {kind} is too large to share")
	return {"kind": kind, "record_id": id, "rev": cint(c.get("rev")), "change": change, "data": data, "name": _record_name(team, kind, id)}


def _record_name(team, kind, id):
	return hashlib.sha256(json.dumps([team, kind, id]).encode()).hexdigest()[:40]


def _records(where, **values):
	# [where] is always written in this file. What a phone sent is only ever in [values].
	rows = frappe.db.sql(  # nosemgrep
		f"select name, kind, record_id, rev, data, applied from `tabMii Record` where {where}", values, as_dict=True
	)
	return {r.name: r for r in rows}


def _when(at):
	return convert_utc_to_system_timezone(datetime.fromtimestamp(at / 1000, UTC)).replace(tzinfo=None)


def about(kind, data):
	"""What the list of records shows of one. A phone may send anything, so what does not fit is left empty."""
	doc = json.loads(data)
	what, at = "", None
	try:
		if kind in ("purchase", "return"):
			what = f"{sum(line['cost'] * line['qty'] for line in doc['lines']) / 100:,.2f}{', Cancelled' if doc['cancelled'] else ''}, {doc['owner']}: {doc['supplier']} " + ", ".join(f"{line['qty']} {line['name']}" for line in doc["lines"])
			at = _when(doc["at"])
		elif kind == "expense":
			what = f"{doc['amount'] / 100:,.2f}{', Cancelled' if doc['cancelled'] else ''}, {doc['owner']}: {doc['category']} {doc['note']}".strip()
			at = _when(doc["at"])
		elif kind == "count":
			what = f"{doc['state'].capitalize()}, {doc['owner']}: " + ", ".join(f"{line['qty']} {line['code']}" for line in doc["lines"])
			at = _when(doc["at"] or doc["madeAt"])
		elif kind == "loss":
			what = f"{doc['qty']} {doc['name']}{', Cancelled' if doc['cancelled'] else ''}, {doc['owner']}: {doc['reason']} {doc['note']}".strip()
			at = _when(doc["at"])
		elif kind == "cash":
			what = f"{doc['amount'] / 100:,.2f}{', Cancelled' if doc['cancelled'] else ''}, {doc['owner']}: {doc['why']} {doc['note']}".strip()
			at = _when(doc["at"])
		elif kind == "photo":
			what, at = "Photo of a purchase", _when(doc["at"])
		elif kind == "sale":
			what = ", ".join(f"{line['qty']} {line['name']}" for line in doc["lines"])
			status = "Open" if doc["closedAt"] is None else "Paid" if doc["method"] != erpnext.UNPAID or doc["settledAt"] is not None else "Partly paid" if tax.received(doc) else "Unpaid"
			what = f"{sum(line['rate'] * line['qty'] for line in doc['lines']) / 100:,.2f}, {status}, {doc['owner']}: {what}"
			at = _when(doc["closedAt"] or doc["openedAt"])
		else:
			what = str(doc.get("name") or " ".join(w for w in (doc.get("network"), doc.get("number")) if w) or doc.get("type") or doc.get("code") or "")
	except (KeyError, TypeError, ValueError, OverflowError, OSError):
		pass
	return {"what": what[:140], "at": at, "gone": int(bool(doc.get("deleted") or (kind == "sale" and not doc.get("lines"))))}


def describe(name, kind, data):
	"""Keeps what the list shows in step with the record. [data] is what a deleted one held."""
	a = about(kind, data)
	frappe.db.sql("update `tabMii Record` set what = %s, at = %s, gone = %s where name = %s", (a["what"], a["at"], a["gone"], name))


def _save(team, r, new):
	at = now_datetime()
	if new:
		frappe.db.sql(
			"""insert into `tabMii Record` (name, creation, modified, owner, modified_by, team, kind, record_id, rev, data, applied)
			values (%s, %s, %s, 'Guest', 'Guest', %s, %s, %s, %s, %s, %s)""",
			(r.name, at, at, team, r.kind, r.record_id, r.rev, r.data, r.applied),
		)
	else:
		frappe.db.sql(
			"update `tabMii Record` set modified = %s, rev = %s, data = %s, applied = %s, deletion = null, `before` = null where name = %s",
			(at, r.rev, r.data, r.applied, r.name),
		)
	describe(r.name, r.kind, r.data)


# Reports that were sent as a link. The phone locks a report before it sends it here, and the key is only in the link, behind
# the #, which browsers do not send. So this server can't read them. Whoever has the link can, until the report expires or its
# phone stops it. A shop does not have to share its sales for this. The bill of one sale goes the same way, and its phone locks
# it again whenever the sale changes.


def _sealed(text):
	if not isinstance(text, str) or not re.fullmatch(r"[A-Za-z0-9+/]+={0,2}", text):
		raise Refused("report", "The server does not understand this version of the app")
	if len(text) > MAX_REPORT:
		raise Refused("report", "This report is too large for a link")


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=240, seconds=3600)
@answers
def keep_report(sealed: str | None = None, **_):
	_sealed(sealed)
	id, stop = "".join(secrets.choice(LINK_LETTERS) for _ in range(12)), secrets.token_urlsafe(24)
	doc = frappe.get_doc({"doctype": "Mii Report", "sealed": sealed, "stop_hash": _hash(stop), "expires": add_days(now_datetime(), REPORT_DAYS)})
	doc.insert(ignore_permissions=True, set_name=id)
	return {"id": id, "stop": stop}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=2400, seconds=3600)
@answers
def change_report(id: str | None = None, stop: str | None = None, sealed: str | None = None, **_):
	"""Puts the bill as it is now behind a link that is there already. Only the phone that made the link can do that."""
	_sealed(sealed)
	mine = isinstance(id, str) and isinstance(stop, str) and {"name": id, "stop_hash": _hash(stop), "expires": (">", now_datetime())}
	version = mine and frappe.db.get_value("Mii Report", mine, "version", for_update=True)
	if version is None or version is False:
		raise Refused("gone", "This link is no longer here.")
	frappe.db.set_value("Mii Report", id, {"sealed": sealed, "version": version + 1, "expires": add_days(now_datetime(), REPORT_DAYS)})
	return {"version": version + 1}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=6000, seconds=3600)
@answers
def read_report(id: str | None = None, have: int | str | None = None, **_):
	"""[have] is the version that the page shows already. A page that stays open asks for the next one every few seconds."""
	here = isinstance(id, str) and {"name": id, "expires": (">", now_datetime())}
	version = here and frappe.db.get_value("Mii Report", here, "version")
	if version is None or version is False:
		raise Refused("gone", "This is no longer here.")
	if have is not None and cint(have) == version:
		return {"same": True, "version": version}
	return {"sealed": frappe.db.get_value("Mii Report", id, "sealed"), "version": version}


@frappe.whitelist(allow_guest=True, methods=["POST"])
@answers
def stop_report(id: str | None = None, stop: str | None = None, **_):
	"""Deletes the report. One that is gone already is fine too."""
	if isinstance(id, str) and isinstance(stop, str):
		frappe.db.delete("Mii Report", {"name": id, "stop_hash": _hash(stop)})
	return {}


def delete_old_reports():
	frappe.db.delete("Mii Report", {"expires": ("<", now_datetime())})
	frappe.db.delete("Mii Delivery", {"creation": ("<", add_days(now_datetime(), -DELIVERY_DAYS))})


# Bills by e-mail, set up once for all shops on Mii Settings (mii/mail.py). This server's address could be misused to send
# anything to anyone. So each bill only goes to the address that the shop has for that customer, the words around it are not
# the phone's to choose, there is a limit for each shop and for all of them together, and a shop that misuses it can be stopped.


def may_email(team):
	return mail.can_send() and not frappe.db.get_value("Mii Team", team, "email_stopped")


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=240, seconds=3600)
@answers
def email_bills(bills: list | str | None = None, **_):
	"""Sends each customer their own bills, one e-mail for each, and says what became of every one.

	A bill has a key. The same key never goes out twice, so a phone that lost the answer can ask again.
	"""
	team = _me().team
	if not may_email(team):
		raise Refused("email", "This server does not send e-mail for your shop now. Send the bill from your own mail app.")
	try:
		bills = json.loads(bills) if isinstance(bills, str) else bills
	except ValueError:
		bills = None
	if not isinstance(bills, list) or not 0 < len(bills) <= MAX_BILLS or not all(isinstance(b, dict) for b in bills):
		raise Refused("email", "The server does not understand this version of the app")
	# One request of the shop at a time, so that two phones together can't go over the limit.
	frappe.db.get_value("Mii Team", team, "name", for_update=True)
	shop = frappe.db.get_value("Mii Team", team, "team_name")
	left, why_no_more = mail.left(team)
	results = []
	for b in bills:
		key = b.get("key")
		frappe.db.savepoint("mii_bill")
		try:
			if not isinstance(key, str) or not 0 < len(key) <= 140:
				raise Refused("email", "The server does not understand this version of the app")
			name = _hash(json.dumps([team, key]))[:40]
			if not frappe.db.exists("Mii Delivery", name):
				if left <= 0:
					raise Refused("full", why_no_more)
				_email_bill(team, shop, name, b)
				left -= 1
			results.append({"key": key, "sent": True})
		except Refused as refused:
			frappe.db.rollback(save_point="mii_bill")
			results.append({"key": key, "sent": False, "message": str(refused)})
		except Exception:
			frappe.db.rollback(save_point="mii_bill")
			frappe.log_error("Mii could not e-mail a bill")
			results.append({"key": key, "sent": False, "message": "The server could not send this e-mail.", "wait": True})
	return {"results": results}


def _email_bill(team, shop, name, b):
	customer, sales, text = b.get("customer"), b.get("sales"), b.get("message") or ""
	if not isinstance(customer, str) or not isinstance(sales, list) or not sales or len(sales) > 200 or not isinstance(text, str) or len(text) > 1000:
		raise Refused("email", "The server does not understand this version of the app")
	who = _record_now(team, "customer", customer)
	if not who:
		raise Refused("email", "This customer is not shared with the server yet.")
	to = who.get("email")
	if not isinstance(to, str) or len(to) > 140 or not re.fullmatch(r"[^\s@,;<>\"]+@[^\s@,;<>\"]+\.[^\s@,;<>\".]{2,}", to):
		raise Refused("email", "This customer has no e-mail address.")
	total, owed, paid = 0, 0, True
	for id in sales:
		sale = _record_now(team, "sale", id) if isinstance(id, str) else None
		if not sale or not sale.get("lines"):
			raise Refused("email", "This bill is not shared with the server yet.")
		if sale["customer"] != customer:
			raise Refused("email", "This bill belongs to another customer.")
		is_paid = sale["closedAt"] is not None and sale["method"] != erpnext.UNPAID
		total += tax.total(sale)
		owed += 0 if is_paid else max(0, tax.total(sale) - tax.received(sale))
		paid = paid and is_paid
	try:
		pdf = base64.b64decode(b.get("pdf") or "", validate=True)
	except (binascii.Error, TypeError, ValueError):
		pdf = b""
	if not pdf.startswith(b"%PDF-") or len(pdf) > MAX_PDF:
		raise Refused("email", "This bill is too large to e-mail." if len(pdf) > MAX_PDF else "The server does not understand this version of the app")
	what = "receipt" if paid else "bill" if len(sales) == 1 else "bills"
	# The record comes first: if another request has just made the same one, nothing is sent twice.
	frappe.get_doc({"doctype": "Mii Delivery", "team": team, "customer": customer, "bills": len(sales)}).insert(ignore_permissions=True, set_name=name)
	mail.send(to, paid, {
		"customer": who.get("name") or "", "shop": shop, "message": text, "what": what,
		"total": f"{frappe.db.get_value('Mii Team', team, 'currency')} {(total if paid else owed) / 100:,.2f}",
	}, pdf)  # fmt: skip


def _record_now(team, kind, id):
	"""What a record holds, or None if it is not there or deleted."""
	data = frappe.db.get_value("Mii Record", _record_name(team, kind, id), "data")
	doc = json.loads(data) if data else {}
	return None if not data or doc.get("deleted") else doc


@frappe.whitelist(allow_guest=True, methods=["POST"])
@rate_limit(limit=2400, seconds=3600)
@answers
def android_update(app: str | None = None, version: int | str | None = None, **_):
	"""The Android app that is offered on Mii Settings, if it is newer than [version]. It says nothing about the shop."""
	return android.newer(app, cint(version))


@frappe.whitelist(allow_guest=True, methods=["GET"])
@rate_limit(limit=600, seconds=3600)
def android_offer(**_):
	"""What the website says about the Android app: the version and size of Mii POS on Mii Settings, or nothing when there is none."""
	return {k: v for k, v in android.newer(android.APPS["live"], 0).items() if k in ("name", "size")}


@frappe.whitelist(allow_guest=True, methods=["GET"])
@rate_limit(limit=600, seconds=3600)
def android_app(**_):
	"""Where the website's download button goes: always to the file that is on Mii Settings now."""
	offered = android.newer(android.APPS["live"], 0)
	frappe.local.response["type"] = "redirect"
	frappe.local.response["location"] = offered["path"] if offered else "/?android=later"
