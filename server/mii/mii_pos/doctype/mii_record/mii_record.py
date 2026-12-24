import frappe
from frappe.model.document import Document


class MiiRecord(Document):
	pass


def on_doctype_update():
	frappe.db.add_index("Mii Record", ["team", "rev"])
