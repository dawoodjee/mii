"""What a shop pays, and what may be done with its data in return.

This is off until "Ask shops to choose a plan" is ticked in Mii Plans, so on somebody's own site nothing is asked or
analysed. Where it is on, a shop is only analysed after someone there has chosen a plan, and only as far as that plan says.
Everything that analyses shops has to ask `analysed` which ones it may use.
"""

import json
from datetime import UTC, datetime, timedelta

import frappe
from frappe import _
from frappe.utils import cint, getdate, now_datetime, nowdate

from mii import tax

EVERYTHING, NO_NAMES, NOTHING = "Everything", "Everything but names", "Nothing"
WORDS = {
	EVERYTHING: "We analyse all you share: sales, items, prices, the names of customers and staff, and how you use the app.",
	NO_NAMES: "We analyse your sales, items and how you use the app, but no names of customers or staff.",
	NOTHING: "We analyse nothing. We only store your data so that your phones can share it.",
}
FIRST = (
	("Free", EVERYTHING, "Help by email, when we have time."),
	("No names", NO_NAMES, "Help by email within two working days."),
	("Private", NOTHING, "Help by email or WhatsApp within one working day."),
)
FOR_GOOD = "2099-12-31"  # what is kept for a shop that paid once
COUNTS = {"Sell", "Items", "Stock", "Report", "More", "pdf", "text", "excel", "receipt", "print", "whatsapp", "email", "link", "split", "purchase", "expense", "error"}


def first_plans():
	"""Something to start from. The prices are for whoever runs the site to fill in."""
	site = frappe.get_single("Mii Plans")
	if not site.plans:
		for title, analysed, support in FIRST:
			site.append("plans", {"title": title, "analysed": analysed, "support": support})
		site.flags.ignore_mandatory = True
		site.save(ignore_permissions=True)


def is_on():
	return bool(cint(frappe.db.get_single_value("Mii Plans", "ask_shops")))


def places_left():
	"""How many more shops can have a paid plan, or None if there is no limit. A shop has a place once its payment is recorded."""
	places = cint(frappe.db.get_single_value("Mii Plans", "places"))
	return max(0, places - frappe.db.count("Mii Team", {"founder": 1})) if places else None


def _closed(team):
	return not frappe.db.get_value("Mii Team", team, "founder") and places_left() == 0


def state(team):
	"""What the phones of a shop have to know: its plan, whether to ask for one, and what is analysed now."""
	if not is_on():
		return {"plan": None, "ask": False, "analysed": NOTHING}
	t = frappe.db.get_value("Mii Team", team, ["plan", "analysed", "paid_until"], as_dict=True)
	paid = t.analysed == EVERYTHING or bool(t.paid_until and getdate(t.paid_until) >= getdate(nowdate()))
	waiting = bool(t.plan and not paid)
	# Who chose a paid plan and was too late to pay for it is asked again too.
	late = waiting and not t.paid_until and _closed(team)
	# Who stops paying is asked again. Nothing is analysed meanwhile, because nobody agreed to that.
	return {
		"plan": t.plan, "ask": not t.plan or late or bool(t.paid_until and not paid), "analysed": t.analysed if t.plan and paid else NOTHING,
		"waiting": waiting and not late, "paid_until": str(t.paid_until) if t.paid_until and t.analysed != EVERYTHING and str(t.paid_until) < FOR_GOOD else None,
	}  # fmt: skip


def offered(team):
	left, founder = places_left(), frappe.db.get_value("Mii Team", team, "founder")
	closed = left == 0 and not founder
	site = frappe.get_cached_doc("Mii Plans")
	return {
		"how_to_pay": site.how_to_pay or "", "contact": site.contact or "", "places_left": None if founder else left,
		"plans": [
			{"title": p.title, "price": p.price or "", "free": p.analysed == EVERYTHING, "privacy": WORDS[p.analysed], "support": p.support or ""}
			for p in site.plans
			if p.analysed == EVERYTHING or (p.price and not closed)
		],
	}  # fmt: skip


def choose(team, phone, title, who):
	"""Notes who agreed to what, in the words they saw. A paid plan starts once the payment is recorded."""
	plan = next((p for p in frappe.get_cached_doc("Mii Plans").plans if p.title == title), None)
	if not plan or (plan.analysed != EVERYTHING and (not plan.price or _closed(team))):
		return False
	now = frappe.db.get_value("Mii Team", team, ["plan", "analysed", "paid_until"], as_dict=True)
	over = now.paid_until and getdate(now.paid_until) < getdate(nowdate())
	if (now.plan, now.analysed) != (plan.title, plan.analysed) or over:
		frappe.db.set_value("Mii Team", team, {"plan": plan.title, "analysed": plan.analysed, "paid_until": None})
	words = f"{plan.title}, {plan.price or 'free'}. {WORDS[plan.analysed]} {plan.support or ''}".strip()
	frappe.get_doc({"doctype": "Mii Agreement", "team": team, "phone": phone, "who": who[:140], "at": now_datetime(), "plan": plan.title, "words": words}).insert(ignore_permissions=True)
	if plan.analysed != EVERYTHING:
		frappe.db.delete("Mii Usage", {"team": team})
	return True


def note_use(me, use):
	"""Adds up how often the parts of the app were used today. A shop that is not analysed has none of this kept."""
	if not isinstance(use, dict) or state(me.team)["analysed"] == NOTHING:
		return
	device, version = (str(use.get(k) or "")[:40] for k in ("device", "version"))
	frappe.db.set_value("Mii Phone", me.name, {"device": device, "app_version": version}, update_modified=False)
	for what, n in (use.get("counts") or {}).items():
		if what in COUNTS and 0 < cint(n) < 10_000:
			one = {"team": me.team, "day": nowdate(), "what": what, "device": device, "version": version}
			row = frappe.db.get_value("Mii Usage", one)
			if row:
				frappe.db.sql("update `tabMii Usage` set times = times + %s where name = %s", (cint(n), row))
			else:
				frappe.get_doc({"doctype": "Mii Usage", **one, "times": cint(n)}).insert(ignore_permissions=True)


@frappe.whitelist(methods=["POST"])
def paid(team: str, until: str | None = None):
	"""Records that a shop paid for its plan, up to and including this day. Without a day it paid once."""
	frappe.only_for("System Manager")
	doc = frappe.get_doc("Mii Team", team)
	if not doc.plan or doc.analysed == EVERYTHING:
		frappe.throw(_("This shop has not chosen a paid plan."))
	# One at a time, so that the last place is not given twice.
	frappe.db.sql("select value from tabSingles where doctype = 'Mii Plans' and field = 'places' for update")
	if _closed(team):
		frappe.throw(_("All founder places are taken. Give this shop its money back, or raise the number in Mii Plans."))
	founder = doc.founder or places_left() is not None
	frappe.db.set_value("Mii Team", team, {"paid_until": getdate(until or FOR_GOOD), "founder": int(founder)})


# For the reports


def analysed(with_names=False):
	"""The shops that may be analysed now, by id. Once its last phone stops sharing, a shop is not analysed any more."""
	sharing = frappe.get_all("Mii Phone", {"removed": 0}, pluck="team", distinct=True, order_by=None)
	shops = frappe.get_all("Mii Team", {"removed": 0, "plan": ("is", "set"), "name": ("in", sharing or [""])}, ["name", "team_name", "currency", "creation"])
	allowed = {EVERYTHING} if with_names else {EVERYTHING, NO_NAMES}
	return {s.name: s for s in shops if state(s.name)["analysed"] in allowed}


def sales(shops, days):
	"""The closed sales of these shops in the last days, oldest first."""
	if not shops:
		return
	since = (datetime.now(UTC) - timedelta(days=days or 36500)).timestamp() * 1000
	rows = frappe.db.sql("select team, data from `tabMii Record` where kind = 'sale' and gone = 0 and team in %s order by rev", (tuple(shops),))
	for team, data in rows:
		s = json.loads(data)
		if s["closedAt"] is not None and s["closedAt"] >= since:
			yield shops[team], s, tax.total(s) / 100


def categories(shops):
	"""The category of each item, by shop and item code."""
	if not shops:
		return {}
	rows = frappe.db.sql("select team, record_id, data from `tabMii Record` where kind = 'item' and team in %s", (tuple(shops),))
	return {(team, code): json.loads(data).get("group") or "" for team, code, data in rows}
