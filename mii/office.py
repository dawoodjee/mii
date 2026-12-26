"""What the management app at /manage asks for. It is for whoever runs the site: every call here needs the System Manager role.

It shows a shop's plan, phones and payments, and never what a shop sells: a shop on Private was promised that. What shops
sell is only in the insights, for those that agreed, and all together.
"""

import frappe
from frappe import _
from frappe.utils import add_days, cint, date_diff, get_datetime, getdate, now_datetime, nowdate

from mii import insight, manage, plans

SOON = 14  # days before a plan ends that it is brought up


def _allowed():
	frappe.only_for("System Manager")


def may_manage():
	return "System Manager" in frappe.get_roles()


def _shops(team=None):
	teams = frappe.get_all(
		"Mii Team", {"name": team} if team else {}, ["name", "team_name", "creation", "plan", "analysed", "paid_until", "founder", "removed", "currency"], order_by="creation desc"
	)
	phones = {}
	for p in frappe.get_all("Mii Phone", {"removed": 0, **({"team": team} if team else {})}, ["team", "last_seen"]):
		phones.setdefault(p.team, []).append(p.last_seen)
	return [_shop(t, phones.get(t.name, [])) for t in teams]


def _shop(t, phones):
	seen = [at for at in phones if at]
	return {
		"id": t.name, "name": t.team_name, "since": str(getdate(t.creation)), "currency": t.currency, "phones": len(phones), "seen": _ago(max(seen)) if seen else None,
		"plan": t.plan, "status": _status(t), "until": None if _for_good(t) else str(t.paid_until or "") or None, "founder": bool(t.founder), "analysed": t.analysed or plans.NOTHING,
	}  # fmt: skip


def _for_good(t):
	return bool(t.paid_until) and str(t.paid_until) >= plans.FOR_GOOD


def _status(t):
	"""deleted, none (no plan yet), free, waiting (chosen but not paid), ended or paid."""
	if t.removed:
		return "deleted"
	if not t.plan:
		return "none"
	if t.analysed == plans.EVERYTHING:
		return "free"
	if not t.paid_until:
		return "waiting"
	return "paid" if getdate(t.paid_until) >= getdate(nowdate()) else "ended"


def _ago(at):
	return max(0, int((now_datetime() - get_datetime(at)).total_seconds()))


@frappe.whitelist(methods=["POST"])
def today():
	"""What needs a look, and how many shops there are."""
	_allowed()
	shops = [s for s in _shops() if s["status"] != "deleted"]
	week = 7 * 24 * 60 * 60
	ending = [s for s in shops if s["status"] == "paid" and s["until"] and date_diff(s["until"], nowdate()) <= SOON]
	stopped = frappe.get_all("Mii ERPNext", {"problem": ("is", "set")}, ["name", "problem"])
	names = {s["id"]: s["name"] for s in shops}
	return {
		"shops": len(shops), "new": sum(s["since"] > str(add_days(getdate(nowdate()), -7)) for s in shops), "active": sum(s["seen"] is not None and s["seen"] <= week for s in shops),
		"phones": sum(s["phones"] for s in shops), "paid": sum(s["status"] == "paid" for s in shops), "free": sum(s["status"] == "free" for s in shops),
		"none": sum(s["status"] == "none" for s in shops), "ask": plans.is_on(), "places": cint(frappe.db.get_single_value("Mii Plans", "places")), "places_left": plans.places_left(),
		"waiting": [s for s in shops if s["status"] == "waiting"], "ending": ending, "ended": [s for s in shops if s["status"] == "ended"],
		"erpnext": [{"id": e.name, "name": names[e.name], "problem": e.problem} for e in stopped if e.name in names],
		"how_to_pay": bool((frappe.db.get_single_value("Mii Plans", "how_to_pay") or "").strip()),
	}  # fmt: skip


@frappe.whitelist(methods=["POST"])
def shops():
	_allowed()
	return _shops()


@frappe.whitelist(methods=["POST"])
def shop(team: str):
	_allowed()
	found = _shops(team)
	if not found:
		frappe.throw(_("This shop is not here any more"))
	phones = frappe.get_all("Mii Phone", {"team": team, "removed": 0}, ["name", "phone_name", "last_seen", "device", "app_version", "creation"], order_by="creation")
	# Only kept for shops that agreed to it, and forgotten when they change to a plan without it.
	told = found[0]["analysed"] != plans.NOTHING and found[0]["status"] in ("free", "paid")
	link = frappe.db.get_value("Mii ERPNext", team, ["url", "company", "problem"], as_dict=True)
	return {
		**found[0],
		"list": [{"id": p.name, "name": p.phone_name, "seen": _ago(p.last_seen) if p.last_seen else None, "about": " ".join(w for w in (p.device, p.app_version) if w) if told else ""} for p in phones],
		"agreed": [{"plan": a.plan, "who": a.who, "at": str(a.at)[:16], "words": a.words} for a in frappe.get_all("Mii Agreement", {"team": team}, ["plan", "who", "at", "words"], order_by="creation desc", limit=20)],
		"payments": payments(team),
		"erpnext": {"site": link.url or "", "company": link.company or "", "problem": link.problem or ""} if link else None,
		"deleted": [
			{"id": d.name, "what": d.what, "at": str(d.creation)[:16], "whole": bool(d.whole_shop)}
			for d in frappe.get_all("Mii Deletion", {"team": team, "status": "Can be put back"}, ["name", "what", "creation", "whole_shop"], order_by="creation desc")
		],
	}  # fmt: skip


def payments(team=None):
	rows = frappe.get_all("Mii Payment", {"team": team} if team else {}, ["name", "team", "shop", "plan", "amount", "reference", "until", "creation", "undone"], order_by="creation desc", limit=500)
	return [
		{"id": p.name, "team": p.team, "shop": p.shop, "plan": p.plan, "amount": p.amount or "", "reference": p.reference or "", "until": str(p.until) if p.until else None, "at": str(p.creation)[:16], "undone": bool(p.undone)}
		for p in rows
	]  # fmt: skip


@frappe.whitelist(methods=["POST"])
def subscribers():
	"""Who pays, and what came in. The notes of payments stay when a shop is gone, because the money did come in."""
	_allowed()
	there = [s for s in _shops() if s["plan"] and s["status"] in ("waiting", "paid", "ended")]
	return {"shops": there, "payments": payments(), "places": cint(frappe.db.get_single_value("Mii Plans", "places")), "places_left": plans.places_left()}


@frappe.whitelist(methods=["POST"])
def pay(team: str, amount: str | None = None, reference: str | None = None, until: str | None = None):
	"""Records a payment: it starts the plan, and is noted with what came in."""
	_allowed()
	amount, reference = (amount or "").strip()[:140], (reference or "").strip()[:140]
	if not amount:
		frappe.throw(_("Enter what came in"))
	if until and getdate(until) < getdate(nowdate()):
		frappe.throw(_("Paid until is in the past"))
	if reference and frappe.db.exists("Mii Payment", {"reference": reference, "undone": 0}):
		frappe.throw(_("A payment with this reference is already recorded"))
	before = frappe.db.get_value("Mii Team", team, ["paid_until", "founder", "team_name", "plan"], as_dict=True)
	plans.paid(team, until or None)
	frappe.get_doc({
		"doctype": "Mii Payment", "team": team, "shop": before.team_name, "plan": before.plan, "amount": amount, "reference": reference, "until": until or None,
		"before_until": before.paid_until, "before_founder": before.founder,
	}).insert(ignore_permissions=True)  # fmt: skip
	return shop(team)


@frappe.whitelist(methods=["POST"])
def undo_payment(payment: str):
	"""Takes back the last payment of a shop, for one that was recorded by mistake. The shop has what it had before."""
	_allowed()
	p = frappe.get_doc("Mii Payment", payment, for_update=True)
	last = frappe.get_all("Mii Payment", {"team": p.team, "undone": 0}, pluck="name", order_by="creation desc, name desc", limit=1)
	if p.undone or last != [p.name]:
		frappe.throw(_("Only the last payment of a shop can be undone"))
	if frappe.db.get_value("Mii Team", p.team, "plan") == p.plan:
		frappe.db.set_value("Mii Team", p.team, {"paid_until": p.before_until, "founder": p.before_founder})
	else:  # it chose another plan since, which has to be paid by itself
		frappe.db.set_value("Mii Team", p.team, "founder", p.before_founder)
	p.db_set("undone", 1)
	return shop(p.team)


@frappe.whitelist(methods=["POST"])
def cut_off(phone: str):
	"""Takes one phone out of its shop. It keeps what it has, and can join again with a code."""
	_allowed()
	team = frappe.db.get_value("Mii Phone", phone, "team")
	if not team:
		frappe.throw(_("This phone is not here any more"))
	frappe.db.set_value("Mii Phone", phone, "removed", 1)
	return shop(team)


@frappe.whitelist(methods=["POST"])
def delete_shop(team: str, confirm: str | None = None):
	_allowed()
	manage.delete_shop(team, confirm)
	return shop(team)


@frappe.whitelist(methods=["POST"])
def put_back(deletion: str):
	_allowed()
	team = frappe.db.get_value("Mii Deletion", deletion, "team")
	manage.put_back(deletion)
	return shop(team)


@frappe.whitelist(methods=["POST"])
def insights(days: int | str = 0):
	_allowed()
	return insight.all_of(cint(days))


@frappe.whitelist(methods=["POST"])
def settings():
	_allowed()
	site = frappe.get_single("Mii Plans")
	return {
		"ask": bool(site.ask_shops), "how_to_pay": site.how_to_pay or "", "contact": site.contact or "", "places": cint(site.places), "taken": frappe.db.count("Mii Team", {"founder": 1}),
		"plans": [{"title": p.title, "price": p.price or "", "support": p.support or "", "words": plans.WORDS[p.analysed], "free": p.analysed == plans.EVERYTHING} for p in site.plans],
		"modified": str(site.modified),
	}  # fmt: skip


@frappe.whitelist(methods=["POST"])
def save_settings(modified: str, how_to_pay: str = "", contact: str = "", places: int | str = 0, offers: str | list | None = None, ask: int | str = 0):
	"""Changes what shops are offered. A shop keeps what it agreed to."""
	_allowed()
	site = frappe.get_doc("Mii Plans", for_update=True)
	if str(site.modified) != modified:
		frappe.throw(_("Someone changed this meanwhile. Open it again first."))
	new = {o["title"]: o for o in frappe.parse_json(offers) or []}
	site.update({"how_to_pay": how_to_pay.strip(), "contact": contact.strip(), "places": max(0, cint(places)), "ask_shops": cint(ask)})
	for p in site.plans:
		if o := new.get(p.title):
			p.price, p.support = (o.get("price") or "").strip(), (o.get("support") or "").strip()
	site.save()
	return settings()
