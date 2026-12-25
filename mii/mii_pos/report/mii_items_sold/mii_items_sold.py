"""What sells, over all the shops that agreed to be analysed."""

from frappe.utils import cint

from mii import plans

COLUMNS = ["Item::220", "Category::140", "Shops:Int:80", "Quantity:Int:100", "Currency::80", "Amount:Float:120", "Average price:Float:120"]


def execute(filters=None):
	shops, sold = plans.analysed(), {}
	groups = plans.categories(shops)
	for shop, s, _ in plans.sales(shops, cint((filters or {}).get("days"))):
		for line in s["lines"]:
			group = groups.get((shop.name, line["code"]), "")
			of = sold.setdefault((line["name"].strip().casefold(), shop.currency), {"name": line["name"], "group": group, "shops": set(), "qty": 0, "amount": 0})
			of["shops"].add(shop.name)
			of["qty"] += line["qty"]
			of["amount"] += line["rate"] * line["qty"] / 100
	rows = [[of["name"], of["group"], len(of["shops"]), of["qty"], currency, of["amount"], of["amount"] / of["qty"]] for (_, currency), of in sold.items()]
	return COLUMNS, sorted(rows, key=lambda r: -r[3])
