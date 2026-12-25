import frappe
from frappe.model.document import Document

from mii import manage


class MiiRecord(Document):
	"""Deleting one here deletes it on the phones too. See mii/manage.py."""

	def on_trash(self):
		manage.check_one(self)

	def after_delete(self):
		manage.delete_one(self)


def on_doctype_update():
	frappe.db.add_index("Mii Record", ["team", "rev"])
