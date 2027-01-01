import frappe
from frappe import _
from frappe.model.document import Document
from frappe.utils import cint

from mii import android, mail

# What is chosen on the page to delete data is only for that one time.
NOT_STORED = ("team", "all_sales", "with_sales", "stock", "shifts", "expenses", "taxes", "users")


class MiiSettings(Document):
	def onload(self):
		"""Shows what is used where nothing was stored yet, as after an update."""
		self.update({field: self.get(field) or usual for field, usual in (mail.TEMPLATES | mail.LIMITS).items()})

	def validate(self):
		self.update(dict.fromkeys(NOT_STORED))
		for field in mail.TEMPLATES:
			self.set(field, mail.checked(field, self.get(field)))
		for field, most in mail.MOST.items():
			self.set(field, cint(self.get(field)) or mail.LIMITS[field])
			if not 0 < self.get(field) <= most:
				frappe.throw(_("{0} can be from 1 to {1}.").format(_(self.meta.get_label(field)), most))
		android.publish(self)
