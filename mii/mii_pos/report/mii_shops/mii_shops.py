"""One line for each shop that agreed to be analysed."""

from datetime import UTC, datetime

import frappe
from frappe.utils import cint, convert_utc_to_system_timezone

from mii import plans

COLUMNS = ["Shop:Link/Mii Team:140", "Name::180", "Plan::100", "Phones:Int:80", "Sales:Int:80", "Currency::80", "Amount:Float:110", "Unpaid:Float:110", "Best seller::160", "Last sale:Datetime:160"]


def execute(filters=None):
	shops = plans.analysed()
	seen = {}
	for shop, s, amount in plans.sales(shops, cint((filters or {}).get("days"))):
		of = seen.setdefault(shop.name, frappe._dict(sales=0, amount=0, unpaid=0, sold={}, last=0))
		of.sales += 1
		of.amount += amount
		of.last = max(of.last, s["closedAt"])
		if s["method"] == "unpaid":
			of.unpaid += amount
		for line in s["lines"]:
			of.sold[line["name"]] = of.sold.get(line["name"], 0) + line["qty"]
	rows = []
	for name, shop in shops.items():
		of = seen.get(name) or frappe._dict(sales=0, amount=0, unpaid=0)
		best = max(of.sold, key=of.sold.get) if of.sold else ""
		last = convert_utc_to_system_timezone(datetime.fromtimestamp(of.last / 1000, UTC)).replace(tzinfo=None) if of.last else None
		phones = frappe.db.count("Mii Phone", {"team": name, "removed": 0})
		rows.append([name, shop.team_name, frappe.db.get_value("Mii Team", name, "plan"), phones, of.sales, shop.currency, of.amount, of.unpaid, best, last])
	return COLUMNS, sorted(rows, key=lambda r: -r[4])
