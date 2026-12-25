"""Who buys, only for the shops that agreed to names being analysed."""

import json

import frappe
from frappe.utils import cint

from mii import plans

COLUMNS = ["Customer::200", "Shop::180", "Sales:Int:80", "Currency::80", "Amount:Float:120", "Owes:Float:120"]


def execute(filters=None):
	shops, bought = plans.analysed(with_names=True), {}
	for shop, s, amount in plans.sales(shops, cint((filters or {}).get("days"))):
		of = bought.setdefault((shop.name, s["customer"]), [0, 0, 0])
		of[0] += 1
		of[1] += amount
		of[2] += amount if s["method"] == "unpaid" else 0
	rows = []
	for (team, id), (count, amount, owes) in bought.items():
		if id != "walk-in":
			data = json.loads(frappe.db.get_value("Mii Record", {"team": team, "kind": "customer", "record_id": id}, "data") or "{}")
			rows.append([data.get("name") or id, shops[team].team_name, count, shops[team].currency, amount, owes])
	return COLUMNS, sorted(rows, key=lambda r: -r[4])
