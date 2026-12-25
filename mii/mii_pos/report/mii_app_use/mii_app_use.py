"""How often the parts of the app are used, by the shops that agreed to be analysed."""

import frappe
from frappe.utils import add_days, cint, nowdate

from mii import plans

COLUMNS = ["Part::160", "Shops:Int:80", "Times:Int:100"]


def execute(filters=None):
	shops, days = plans.analysed(), cint((filters or {}).get("days"))
	if not shops:
		return COLUMNS, []
	since = add_days(nowdate(), -days) if days else "2000-01-01"
	return COLUMNS, frappe.db.sql(
		"select what, count(distinct team), sum(times) from `tabMii Usage` where team in %s and day >= %s group by what order by 3 desc",
		(tuple(shops), since), as_list=True,
	)  # fmt: skip
