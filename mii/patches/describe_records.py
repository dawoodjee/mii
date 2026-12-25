import frappe

from mii import api


def execute():
	"""Records from before 0.6.3 have nothing to show in the list yet."""
	for name, kind, data, before in frappe.db.sql("select name, kind, data, `before` from `tabMii Record` where what is null"):
		api.describe(name, kind, before or data)
		if before:
			frappe.db.set_value("Mii Record", name, "gone", 1, update_modified=False)
