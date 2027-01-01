"""What the shops that agreed to be analysed show together: whether they stay, where they get stuck, what they use and how they sell.

Every shop here comes from plans.analysed(). None of these answers names a shop, a customer or a member of staff.
"""

from collections import Counter, defaultdict
from datetime import datetime
from statistics import median
from zoneinfo import ZoneInfo

import frappe
from frappe.utils import add_days, get_system_timezone, nowdate

from mii import plans
from mii.erpnext import UNPAID

DAY = 24 * 60 * 60 * 1000
STAYS = (7, 30, 90)
RECENT = 14  # a shop that sold in the last this many days is still selling
ENOUGH = 3  # shops that have to sell an item before its price is called usual
FEATURES = ("Taxes", "Barcodes", "Shifts", "Stock counts", "Named customers", "Unpaid sales", "More than one phone", "ERPNext")


def all_of(days=0):
	now = datetime.now().timestamp() * 1000
	shops = plans.analysed()
	every = [(shop, sale, amount) for shop, sale, amount in plans.sales(shops, 0)]
	return {"shops": len(shops), **use(shops, every, now), "selling": selling(shops, [x for x in every if not days or x[1]["closedAt"] >= now - days * DAY]), "failures": failures(shops, days)}


def use(shops, every, now):
	times = defaultdict(list)
	for shop, sale, _amount in every:
		times[shop.name].append(sale["closedAt"])
	phones = Counter(frappe.get_all("Mii Phone", {"team": ("in", list(shops) or [""]), "removed": 0}, pluck="team"))
	kinds = _kinds(shops)
	return {"stay": stay(times, now), "stuck": stuck(shops, times, phones, kinds), "features": features(shops, every, times, phones, kinds, now)}


def stay(times, now):
	"""Of the shops whose first sale is long enough ago, how many still sold that many days later."""
	rows = []
	for days in STAYS:
		old = [t for t in times.values() if now - min(t) >= days * DAY]
		rows.append({"days": days, "of": len(old), "shops": sum(max(t) - min(t) >= days * DAY for t in old)})
	return rows


def stuck(shops, times, phones, kinds):
	"""How many shops got to each step. A step counts by itself, so a shop can miss one and have the next."""
	zone = ZoneInfo(get_system_timezone())
	sold_on = {name: {datetime.fromtimestamp(t / 1000, zone).date() for t in at} for name, at in times.items()}
	return [
		{"step": "Shares its shop", "shops": len(shops)},
		{"step": "Has an item", "shops": sum("item" in kinds[s] for s in shops)},
		{"step": "Made a sale", "shops": len(times)},
		{"step": "Sold on 5 days", "shops": sum(len(days) >= 5 for days in sold_on.values())},
		{"step": "Has a second phone", "shops": sum(phones[s] > 1 for s in shops)},
	]


def _kinds(shops):
	"""What each shop has, by its kinds of records, with "barcode" for an item that has one."""
	found = defaultdict(set)
	if not shops:
		return found
	rows = frappe.db.sql("select distinct team, kind from `tabMii Record` where gone = 0 and team in %s", (tuple(shops),))
	coded = frappe.db.sql(
		"select distinct team, 'barcode' from `tabMii Record` where gone = 0 and kind = 'item' and team in %s and json_value(data, '$.barcode') != ''", (tuple(shops),)
	)
	for team, kind in rows + coded:
		found[team].add(kind)
	return found


def features(shops, every, times, phones, kinds, now):
	"""For each feature: how many shops use it, and how many of those that do and that don't still sell."""
	unpaid = {shop.name for shop, sale, _amount in every if sale["method"] == UNPAID or sale.get("settledAt")}
	named = {shop.name for shop, sale, _amount in every if sale["customer"] != "walk-in"}
	linked = set(frappe.get_all("Mii ERPNext", pluck="name"))
	uses = {
		"Taxes": lambda s: "tax" in kinds[s], "Barcodes": lambda s: "barcode" in kinds[s], "Shifts": lambda s: "shift" in kinds[s],
		"Stock counts": lambda s: "opening" in kinds[s], "Named customers": lambda s: s in named, "Unpaid sales": lambda s: s in unpaid,
		"More than one phone": lambda s: phones[s] > 1, "ERPNext": lambda s: s in linked,
	}  # fmt: skip
	# A shop that never sold says nothing about whether a feature makes shops stay.
	sold = set(times)
	still = {s for s, at in times.items() if now - max(at) <= RECENT * DAY}
	rows = []
	for name in FEATURES:
		using = {s for s in sold if uses[name](s)}
		rest = sold - using
		rows.append({"name": name, "with": len(using), "with_still": len(using & still), "without": len(rest), "without_still": len(rest & still)})
	return rows


def selling(shops, every):
	"""How shops sell. Amounts are only given for the currency that most shops use, because they can't be added up."""
	zone = ZoneInfo(get_system_timezone())
	currencies = Counter(s.currency for s in shops.values())
	currency = currencies.most_common(1)[0][0] if currencies else None
	hours, days, amounts, paid, waited = Counter(), Counter(), [], Counter(), []
	categories, prices, group = Counter(), defaultdict(lambda: defaultdict(list)), plans.categories(shops)
	types = _methods(shops)
	for shop, sale, amount in every:
		at = datetime.fromtimestamp(sale["closedAt"] / 1000, zone)
		hours[at.hour] += 1
		days[at.weekday()] += 1
		paid["Unpaid" if sale["method"] == UNPAID else "Several ways" if sale.get("payments") else types.get((shop.name, sale["method"]), "Cash")] += 1
		if sale.get("settledAt"):
			waited.append((sale["settledAt"] - sale["closedAt"]) / DAY)
		if shop.currency != currency:
			continue
		amounts.append(amount)
		for line in sale["lines"]:
			categories[group.get((shop.name, line["code"])) or "No category"] += line["rate"] * line["qty"] / 100
			prices[" ".join(line["name"].lower().split())][shop.name].append(line["rate"] / 100)
	usual = [
		{"item": name, "shops": len(by), "price": median(median(p) for p in by.values()), "low": min(median(p) for p in by.values()), "high": max(median(p) for p in by.values())}
		for name, by in prices.items() if len(by) >= ENOUGH
	]  # fmt: skip
	return {
		"sales": len(every), "currency": currency, "average": sum(amounts) / len(amounts) if amounts else 0,
		"hours": [hours[h] for h in range(24)], "days": [days[d] for d in range(7)],
		"paid": [{"name": n, "sales": c} for n, c in paid.most_common()], "waited": median(waited) if waited else None, "settled": len(waited),
		"categories": [{"name": n, "amount": a} for n, a in categories.most_common(8)],
		"prices": sorted(usual, key=lambda x: (-x["shops"], x["item"]))[:20], "enough": ENOUGH,
	}  # fmt: skip


def _methods(shops):
	if not shops:
		return {}
	words = {"CASH": "Cash", "MOBILE": "Mobile money", "BANK": "Bank or card"}
	rows = frappe.db.sql(
		"select team, record_id, json_value(data, '$.type') from `tabMii Record` where kind = 'method' and team in %s", (tuple(shops),)
	)
	return {(team, id): words.get(kind, "Cash") for team, id, kind in rows}


def failures(shops, days=0):
	"""How often something failed, by version of the app and kind of phone, next to how often the app was used there."""
	if not shops:
		return []
	rows = frappe.db.sql(
		"""select version, device, sum(if(what = 'error', times, 0)), sum(if(what = 'error', 0, times)), count(distinct team)
		from `tabMii Usage` where team in %s and day >= %s group by version, device order by 3 desc, 4 desc limit 30""",
		(tuple(shops), add_days(nowdate(), -days) if days else "2000-01-01"),
	)
	return [{"version": v or "", "device": d or "", "failed": int(f), "used": int(u), "shops": n} for v, d, f, u, n in rows]
