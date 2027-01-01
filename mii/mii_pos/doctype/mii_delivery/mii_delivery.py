from frappe.model.document import Document


class MiiDelivery(Document):
	"""That one bill was e-mailed, so that it is not sent again. Its name is made of the shop and the key that the phone gave it."""
