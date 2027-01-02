"""Sends sales to a real ERPNext: this same test site, over HTTP.

The site needs ERPNext with a company that uses ZMW, a running web server, and in its site_config.json
"mii_test_erpnext": "http://127.0.0.1:8000". Without that only the address checks run.
"""

import time
import unittest
from unittest.mock import patch

import frappe

from mii import api, erpnext, manage
from mii.test_api import as_phone

AT = 1798000000000
DAY = 86_400_000
HERE = frappe.conf.get("mii_test_erpnext") if getattr(frappe.local, "conf", None) else None


class TestAddress(unittest.TestCase):
	def test_only_public_https_addresses(self):
		self.assertEqual(erpnext.clean_url(" shop.example.com/app/home?x=1 "), "https://shop.example.com")
		for bad in ("http://shop.example.com", "https://localhost", "https://me:pw@shop.example.com", "", None, "file:///etc/passwd"):
			with self.assertRaises(erpnext.Rejected):
				erpnext.clean_url(bad)

	def test_a_name_that_leads_inside_is_refused(self):
		with patch("urllib3.util.connection.create_connection") as connect:
			for inside in ("127.0.0.1", "10.0.0.5", "169.254.169.254", "172.18.0.2", "::1"):
				connect.return_value.getpeername.return_value = (inside, 443)
				with self.assertRaises(erpnext.Unreachable):
					erpnext.Site("https://shop.example.com", "k", "s").call("GET", "/")
				connect.return_value.sendall.assert_not_called()


@unittest.skipUnless(HERE, "needs mii_test_erpnext in the site config")
class TestSending(unittest.TestCase):
	def setUp(self):
		user = frappe.get_doc("User", "Administrator")
		self.secret = frappe.generate_hash(length=15)
		user.api_key = user.api_key or frappe.generate_hash(length=15)
		user.api_secret = self.secret
		user.save()
		self.key = user.api_key
		self.company = frappe.get_all("Company", {"default_currency": "ZMW"}, pluck="name")[0]
		self.set_bank(frappe.db.get_value("Company", self.company, "default_cash_account"))
		self.token = api.start(shop="ERPNext test", phone="Till")["token"]
		self.tag = frappe.generate_hash(length=6)
		self.revs = {}
		self.put("customer", "walk-in", name="Walk-in")
		self.put("customer", "m", name="Mary & Co")
		self.put("item", "Coke", name="Coke", group="Drinks", uom="Nos", price=1500, image="", disabled=False)
		self.put("item", "Chicken & Chips", name="Chicken & Chips", group="Food", uom="Plate", price=4550, image="", disabled=False)
		self.put("method", "c", type="CASH", network="", title="", number="", disabled=False)
		self.put("method", "a", type="MOBILE", network="Airtel", title="Mii", number=self.tag, disabled=False)

	def tearDown(self):
		self.set_bank(None)
		if team := getattr(self, "team", None):
			api._forget_erpnext(team)
		frappe.db.commit()

	def set_bank(self, account):
		frappe.db.set_value("Company", self.company, "default_bank_account", account)
		frappe.clear_cache()
		frappe.db.commit()

	def phone(self, method, **kwargs):
		answer = as_phone(self.token, method, **kwargs)
		frappe.db.commit()
		return answer

	def put(self, kind, id, **doc):
		change = {"kind": kind, "id": id, "rev": self.revs.get((kind, id), 0), "change": frappe.generate_hash(length=8), "doc": doc}
		self.revs[kind, id] = self.phone(api.sync, changes=[change])["accepted"][0]["rev"]

	def sale(self, name, **values):
		lines = [self.line("Coke", 2, 1500), self.line("Chicken & Chips", 1, 4550)]
		self.put("sale", name + self.tag, **{
			"customer": "walk-in", "openedAt": AT, "owner": "Adam", "closedAt": AT, "method": "c", "settledAt": None, "lines": lines, **values
		})  # fmt: skip

	def line(self, code, qty, rate):
		return {"code": code, "name": code, "uom": "Nos", "rate": rate, "qty": qty}

	def connect(self, **values):
		return self.phone(api.connect_erpnext, **{"url": HERE, "key": self.key, "secret": self.secret, "zone": "Africa/Lusaka", "company": self.company, **values})

	def send(self):
		self.team = frappe.get_all("Mii Phone", {"token_hash": api._hash(self.token)}, pluck="team")[0]
		erpnext.send(self.team)
		frappe.db.commit()
		return self.phone(api.erpnext_status)

	def invoices(self, name):
		frappe.db.commit()
		fields = ["docstatus", "grand_total", "outstanding_amount", "customer"]
		return [tuple(d.values()) for d in frappe.get_all("Sales Invoice", {"remarks": ("like", f"Mii POS {name}{self.tag} %")}, fields, order_by="creation")]

	def test_sales_arrive_once_and_corrections_replace_them(self):
		self.sale("paid")
		self.sale("owed", customer="m", method="unpaid")
		self.sale("open", closedAt=None, method=None)
		self.assertTrue(self.connect()["connected"])
		status = self.send()
		self.assertEqual((status["waiting"], status["problem"]), (0, None))
		self.assertEqual(self.invoices("paid"), [(1, 75.5, 0, "Walk-in")])
		self.assertEqual(self.invoices("owed"), [(1, 75.5, 75.5, "Mary & Co")])
		self.assertEqual(self.invoices("open"), [])

		# All the answers got lost: nothing is made twice.
		frappe.db.set_value("Mii Posting", {"team": self.team}, "status", "Waiting")
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual(len(self.invoices("paid")), 1)

		self.sale("owed", customer="m", method="a", settledAt=AT + DAY)
		self.sale("paid", lines=[self.line("Coke", 5, 1500)])
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual(self.invoices("owed"), [(1, 75.5, 0, "Mary & Co")])
		self.assertEqual([(i[0], i[1]) for i in self.invoices("paid")], [(2, 75.5), (1, 75)])
		payment = frappe.get_all("Payment Entry", {"reference_no": ("like", f"Mii POS owed{self.tag} %"), "docstatus": 1}, ["paid_amount", "posting_date"])
		self.assertEqual([(p.paid_amount, str(p.posting_date)) for p in payment], [(75.5, "2026-12-24")])

		self.sale("owed", customer="m", closedAt=None, method=None)
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual([i[0] for i in self.invoices("owed")], [2])

		# Test data deleted on the server takes its invoice back, and does not remove or make items there.
		sale = {id: r.rev for id, r in manage._docs(self.team, "sale")["sale"].items() if r.doc["method"] != erpnext.UNPAID or r.doc["settledAt"]}
		manage.delete(
			self.team, {"sale": sale, "item": "all", "customer": "all", "method": "all"}, manage.shop_data(self.team)["upto"],
			confirm=frappe.db.get_value("Mii Team", self.team, "team_name"),
		)  # fmt: skip
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual([i[0] for i in self.invoices("paid")], [2, 2])

	def test_a_sale_paid_in_several_ways(self):
		parts = [{"method": "c", "amount": 5000}, {"method": "a", "amount": 2550}]
		self.sale("split", payments=parts)
		self.sale("late", customer="m", method="unpaid")
		self.connect()
		self.assertEqual(self.send()["failed"], [])
		invoice = lambda: frappe.get_doc("Sales Invoice", {"remarks": ("like", f"Mii POS split{self.tag} %"), "docstatus": 1})  # noqa: E731
		self.assertEqual([(p.mode_of_payment, p.amount) for p in invoice().payments], [("Cash", 50), (f"Airtel {self.tag}", 25.5)])
		self.assertEqual(self.invoices("split"), [(1, 75.5, 0, "Walk-in")])

		self.sale("late", customer="m", settledAt=AT + DAY, payments=parts)
		later = lambda: sorted(frappe.get_all("Payment Entry", {"reference_no": ("like", f"Mii POS late{self.tag} %"), "docstatus": 1}, pluck="paid_amount"))  # noqa: E731
		for _ in range(2):
			self.assertEqual(self.send()["failed"], [])
			self.assertEqual(self.invoices("late"), [(1, 75.5, 0, "Mary & Co")])
			self.assertEqual(later(), [25.5, 50])
			frappe.db.set_value("Mii Posting", {"team": self.team}, "status", "Waiting")

		# One half was lost on the way, and the other is not made again.
		lost = frappe.get_doc("Payment Entry", {"reference_no": ("like", f"Mii POS late{self.tag} %"), "docstatus": 1, "paid_amount": 50})
		lost.cancel()
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(later(), [25.5, 50])

		# Corrected to a single payment.
		self.sale("late", customer="m", settledAt=AT + DAY, payments=[])
		self.sale("split", payments=[], method="a")
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(later(), [75.5])
		self.assertEqual([(p.mode_of_payment, p.amount) for p in invoice().payments], [(f"Airtel {self.tag}", 75.5)])

	def test_a_bill_paid_in_parts(self):
		came = [{"id": "p1", "method": "c", "amount": 5000, "at": AT + DAY, "by": "Mary", "cancelled": False}]
		self.sale("parts", customer="m", method="unpaid", installments=came)
		self.connect()
		later = lambda: sorted(frappe.get_all("Payment Entry", {"reference_no": ("like", f"Mii POS parts{self.tag} %"), "docstatus": 1}, pluck="paid_amount"))  # noqa: E731
		for _ in range(2):
			self.assertEqual(self.send()["failed"], [])
			self.assertEqual(self.invoices("parts"), [(1, 75.5, 25.5, "Mary & Co")])
			self.assertEqual(later(), [50])
			frappe.db.set_value("Mii Posting", {"team": self.team}, "status", "Waiting")
		# Two phones took the rest. The invoice is paid once, and what is too much stays the customer's.
		came += [{"id": id, "method": "a", "amount": 2550, "at": AT + 2 * DAY, "by": "Mary", "cancelled": False} for id in ("p2", "p3")]
		self.sale("parts", customer="m", settledAt=AT + 2 * DAY, installments=came)
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(self.invoices("parts"), [(1, 75.5, 0, "Mary & Co")])
		self.assertEqual(later(), [25.5, 25.5, 50])
		came[2]["cancelled"] = True
		self.sale("parts", customer="m", settledAt=AT + 2 * DAY, installments=came)
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(later(), [25.5, 50])

	def test_what_failed_is_told_and_goes_once_it_is_fixed(self):
		self.set_bank(None)
		self.sale("bank", method="a")
		self.sale("cash")
		self.connect()
		status = self.send()
		self.assertEqual({f["error"] for f in status["failed"]}, {f"In ERPNext, open the company {self.company} and choose its Default Bank Account."})
		self.assertEqual(len(self.invoices("cash")), 1)
		self.set_bank(frappe.db.get_value("Company", self.company, "default_cash_account"))
		self.assertEqual(self.send()["waiting"], 2)  # not due yet
		self.phone(api.retry_erpnext)
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual(self.invoices("bank"), [(1, 75.5, 0, "Walk-in")])

	def test_a_tax_that_would_change_the_total_is_noticed(self):
		self.sale("tax")
		self.connect()
		add = erpnext.Site.add
		with patch.object(erpnext.Site, "add", lambda site, doctype, **doc: add(site, doctype, **doc) | {"grand_total": 87.58}):
			status = self.send()
		self.assertIn("87.58 instead of 75.50", status["failed"][0]["error"])
		self.assertEqual(self.invoices("tax"), [])

	def taxed(self, name, *taxes, qty=1, **values):
		"""A sale of an item of 45.50 for each of these taxes, or None for an item without one."""
		lines = [self.line("Chicken & Chips" if i else "Coke", qty, 4550) | ({"tax": t} if t else {}) for i, t in enumerate(taxes)]
		self.sale(name, lines=lines, tax=0, **values)

	def books(self, name):
		"""What the submitted invoice of this sale wrote to each kind of account."""
		frappe.db.commit()
		invoice = frappe.get_value("Sales Invoice", {"remarks": ("like", f"Mii POS {name}{self.tag} %"), "docstatus": 1})
		rows = frappe.db.sql(
			"""select a.root_type, a.account_type, sum(g.credit - g.debit) from `tabGL Entry` g join tabAccount a on a.name = g.account
			where g.voucher_no = %s and g.is_cancelled = 0 group by a.root_type, a.account_type""",
			invoice,
		)  # fmt: skip
		return {("Tax" if type == "Tax" else root): round(sum, 2) for root, type, sum in rows if root != "Asset"}

	def test_the_tax_of_a_sale_goes_to_the_tax_account(self):
		inside, on_top = ({"name": "VAT", "rate": 1600, "included": i} for i in (True, False))
		self.put("tax", "t", name="VAT", rate=1600, included=True, usual=True, disabled=False)
		self.taxed("in", inside, inside)
		self.taxed("top", on_top, on_top)
		self.taxed("mixin", inside, None)
		self.taxed("mixtop", on_top, None)
		self.taxed("two", on_top, on_top | {"rate": 750}, qty=3)
		self.taxed("none", None)
		self.taxed("owed", on_top, customer="m", method="unpaid")
		self.connect()
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(self.books("in"), {"Income": 78.45, "Tax": 12.55})
		self.assertEqual(self.books("top"), {"Income": 91, "Tax": 14.56})
		self.assertEqual(self.books("mixin"), {"Income": 84.72, "Tax": 6.28})
		self.assertEqual(self.books("mixtop"), {"Income": 91, "Tax": 7.28})
		self.assertEqual(self.books("two"), {"Income": 273, "Tax": 21.84 + 10.24})
		self.assertEqual(self.books("none"), {"Income": 45.5})
		self.assertEqual(self.invoices("top"), [(1, 105.56, 0, "Walk-in")])
		self.assertEqual(self.invoices("owed"), [(1, 52.78, 52.78, "Mary & Co")])
		self.assertEqual(frappe.db.count("Sales Invoice", {"remarks": ("like", f"Mii POS %{self.tag} %")}), 7) # no drafts are left

	def test_a_wrong_key_is_refused_and_a_lost_one_is_told(self):
		self.assertEqual(self.connect(secret="wrong")["error"], "erpnext")
		self.assertFalse(self.phone(api.erpnext_status)["connected"])
		self.sale("key")
		self.connect()
		with patch.object(erpnext.Site, "call", side_effect=erpnext.Unreachable("ERPNext did not accept the API key and secret.")):
			status = self.send()
		self.assertEqual((status["problem"], status["failed"]), ("ERPNext did not accept the API key and secret.", []))
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual(len(self.invoices("key")), 1)
		self.assertNotIn(self.secret, frappe.as_json(status))
		self.assertFalse(self.phone(api.disconnect_erpnext)["connected"])


class TestSharing(TestSending):
	"""A shop with its own item, price list and warehouse, so that the other tests do not disturb it."""

	test_sales_arrive_once_and_corrections_replace_them = None
	test_a_sale_paid_in_several_ways = None
	test_what_failed_is_told_and_goes_once_it_is_fixed = None
	test_a_tax_that_would_change_the_total_is_noticed = None
	test_a_wrong_key_is_refused_and_a_lost_one_is_told = None
	test_the_tax_of_a_sale_goes_to_the_tax_account = None

	def setUp(self):
		super().setUp()
		self.list = self.make("Price List", price_list_name="Mii " + self.tag, selling=1, enabled=1, currency="ZMW")
		self.shelf = self.make("Warehouse", warehouse_name="Mii " + self.tag, company=self.company)
		self.fanta = self.item("Fanta", 12.5, barcodes=[{"barcode": f"{n}{self.tag}"} for n in (1, 2)])
		self.haircut = self.item("Haircut", 40, is_stock_item=0)
		self.item("Flour", None)
		self.count(self.fanta, 10)

	def make(self, doctype, **doc):
		name = frappe.get_doc({"doctype": doctype, **doc}).insert().name
		frappe.db.commit()
		return name

	def item(self, name, price, **doc):
		code = self.make("Item", item_code=f"{name} {self.tag}", item_group="Products", stock_uom="Nos", **doc)
		if price is not None:
			self.make("Item Price", item_code=code, price_list=self.list, price_list_rate=price)
		return code

	def count(self, code, qty):
		opening = frappe.db.get_value("Account", {"company": self.company, "account_type": "Temporary"})
		doc = {"doctype": "Stock Reconciliation", "company": self.company, "purpose": "Stock Reconciliation", "expense_account": opening}
		frappe.get_doc(doc | {"items": [{"item_code": code, "warehouse": self.shelf, "qty": qty, "valuation_rate": 5}]}).insert().submit()
		frappe.db.commit()

	def there(self, code):
		frappe.db.commit()
		return frappe.db.get_value("Bin", {"item_code": code, "warehouse": self.shelf}, "actual_qty")

	def look(self):
		"""What a phone gets, and what ERPNext says after it was asked for news."""
		frappe.db.set_value("Mii ERPNext", {}, "brought", None)
		status = self.send()
		self.assertIsNone(status["problem"])
		self.records, cursor, more = {}, 0, True
		while more:
			page = self.phone(api.sync, cursor=cursor)
			self.records |= {(r["kind"], r["id"]): r for r in page["records"]}
			cursor, more = page["cursor"], page["more"]
		return status

	def shown(self, kind):
		return {id: r["doc"] for (k, id), r in self.records.items() if k == kind and not r["doc"].get("deleted")}

	def left(self, code):
		"""The balance as a phone works it out."""
		counted = [o for o in self.shown("opening").values() if o["code"] == code]
		if not counted:
			return None
		last = max(counted, key=lambda o: o["at"])
		return last["qty"] + sum(m["qty"] for m in self.shown("move").values() if m["code"] == code and m["at"] >= last["at"])

	def sell(self, name, code, qty, **values):
		at = int(time.time() * 1000)
		self.put("move", frappe.generate_hash(length=10), code=code, qty=-qty, at=at)
		self.sale(name, **{"lines": [self.line(code, qty, 1250)], "openedAt": at, "closedAt": at, **values})

	def use(self, **values):
		answer = self.phone(api.use_erpnext, **values)
		self.assertNotIn("error", answer)
		return answer

	def start(self):
		self.connect()
		self.use(items=True, price_list=self.list)
		self.use(stock=True, warehouse=self.shelf)
		return self.look()

	def test_items_prices_customers_and_methods_come_from_there(self):
		self.make("Customer", customer_name="Bwalya " + self.tag, customer_type="Individual")
		account = frappe.db.get_value("Company", self.company, "default_cash_account")
		self.make("Mode of Payment", mode_of_payment="Till " + self.tag, type="Bank", accounts=[{"company": self.company, "default_account": account}])
		self.connect()
		self.assertIn(self.list, self.phone(api.use_erpnext, items=True).get("price_lists", [self.list]))
		self.assertFalse(self.phone(api.erpnext_status)["items"])
		self.use(items=True, price_list=self.list)
		self.look()
		items = self.shown("item")
		self.assertEqual(items[self.fanta], {"name": self.fanta, "group": "Products", "uom": "Nos", "price": 1250, "image": "", "disabled": False, "tax": "", "barcode": f"1{self.tag} 2{self.tag}"})
		self.assertIn("Coke", items)  # added on the phone
		self.assertFalse([i for i in items if i.startswith("Flour")])  # has no price
		self.assertIn({"name": "Bwalya " + self.tag}, self.shown("customer").values())
		self.assertEqual([c["name"] for c in self.shown("customer").values()].count("Mary & Co"), 1)
		# A name that changed there keeps the phone number and address that a phone added.
		there = next(id for id, c in self.shown("customer").items() if c["name"] == "Bwalya " + self.tag)
		self.revs["customer", there] = self.records["customer", there]["rev"]
		self.put("customer", there, name="Bwalya " + self.tag, phone="0977", email="b@example.com")
		frappe.db.set_value("Customer", "Bwalya " + self.tag, "customer_name", "Chola " + self.tag)
		self.look()
		self.assertEqual(self.shown("customer")[there], {"name": "Chola " + self.tag, "phone": "0977", "email": "b@example.com"})
		self.assertIn("Till " + self.tag, [m["network"] for m in self.shown("method").values()])
		self.assertEqual([m["type"] for m in self.shown("method").values()].count("CASH"), 1)
		self.assertTrue(self.phone(api.sync)["settings"]["items"])
		self.assertEqual(self.shown("opening"), {})

		# Nothing new there: nothing new here.
		seq = frappe.db.get_value("Mii Team", self.team, "seq")
		self.look()
		self.assertEqual(frappe.db.get_value("Mii Team", self.team, "seq"), seq)

		# What a phone added got its price there.
		self.assertEqual(frappe.db.get_value("Item Price", {"item_code": "Chicken & Chips", "price_list": self.list}, "price_list_rate"), 45.5)

		# A new price there wins, a photo or hiding here stays, and what is no longer sold there disappears here.
		frappe.db.set_value("Item Price", {"item_code": self.fanta}, "price_list_rate", 13.75)
		frappe.db.set_value("Item", self.haircut, "disabled", 1)
		self.revs["item", self.fanta] = self.records["item", self.fanta]["rev"]
		self.put("item", self.fanta, name="Mine", group="Mine", uom="Nos", price=1, image="photo", disabled=True)
		self.look()
		fanta = self.shown("item")[self.fanta]
		self.assertEqual(fanta, {"name": self.fanta, "group": "Products", "uom": "Nos", "price": 1375, "image": "photo", "disabled": True, "tax": "", "barcode": f"1{self.tag} 2{self.tag}"})
		self.assertTrue(self.shown("item")[self.haircut]["disabled"])
		frappe.db.set_value("Item", self.haircut, "disabled", 0)
		self.look()
		self.assertFalse(self.shown("item")[self.haircut]["disabled"])
		self.assertTrue(self.shown("item")[self.fanta]["disabled"])

		self.use(items=False)
		self.assertFalse(self.phone(api.sync)["settings"]["items"])

	def test_taxes_come_from_there(self):
		abbr = frappe.db.get_value("Company", self.company, "abbr")
		group = frappe.db.get_value("Account", {"company": self.company, "account_type": "Tax", "is_group": 1})
		self.assertTrue(group)
		names = [f"{n} {self.tag}" for n in ("CGST", "SGST")]
		accounts = [self.make("Account", account_name=n, parent_account=group, company=self.company, account_type="Tax") for n in names]
		half = lambda rate: [{"tax_type": a, "tax_rate": rate} for a in accounts]  # noqa: E731
		low = self.make("Item Tax Template", title="Low " + self.tag, company=self.company, taxes=half(2.5))
		free = self.make("Item Tax Template", title="Free " + self.tag, company=self.company, taxes=half(0))
		rows = [{"charge_type": "On Net Total", "account_head": a, "rate": 9, "description": a} for a in accounts]
		default = frappe.get_all("Sales Taxes and Charges Template", {"company": self.company, "is_default": 1}, pluck="name")
		template = self.make("Sales Taxes and Charges Template", title="GST " + self.tag, company=self.company, is_default=1, taxes=rows)
		self.addCleanup(self.set_default_tax, template, default)
		rice = self.item("Rice", 100, taxes=[{"item_tax_template": low}])
		self.make("Item Group", item_group_name="Books " + self.tag, parent_item_group="All Item Groups", taxes=[{"item_tax_template": free}])
		book = self.make("Item", item_code="Book " + self.tag, item_group="Books " + self.tag, stock_uom="Nos", is_stock_item=0)
		self.make("Item Price", item_code=book, price_list=self.list, price_list_rate=30)
		self.put("tax", "mine", name="VAT", rate=1600, included=True, usual=True, disabled=False)
		self.connect()
		self.use(items=True, price_list=self.list)
		self.look()
		taxes, items = self.shown("tax"), self.shown("item")
		self.assertTrue(taxes["mine"]["disabled"])
		usual = next(t for t in taxes.values() if t["usual"])
		self.assertEqual((usual["name"], usual["rate"], usual["included"]), (" + ".join(names), 1800, False))
		self.assertEqual(taxes[items[rice]["tax"]]["rate"], 500)
		self.assertEqual((items[self.haircut]["tax"], items[book]["tax"]), ("", "-"))

		on = lambda t: {"name": t["name"], "rate": t["rate"], "included": t["included"]}  # noqa: E731
		lines = [self.line(self.haircut, 1, 4000) | {"tax": on(usual)}, self.line(rice, 1, 10000) | {"tax": on(taxes[items[rice]["tax"]])}, self.line(book, 1, 3000)]
		self.sale("gst", lines=lines, tax=1220)
		self.assertEqual(self.look()["failed"], [])
		invoice = frappe.get_doc("Sales Invoice", {"remarks": ("like", f"Mii POS gst{self.tag} %")})
		self.assertEqual((invoice.grand_total, [t.tax_amount for t in invoice.taxes]), (182.2, [6.1, 6.1]))
		self.assertTrue(invoice.taxes[0].account_head.endswith(abbr))

		# Without a default tax there, the phones decide again.
		self.set_default_tax(template, [])
		self.look()
		self.assertTrue(all(t["disabled"] for t in self.shown("tax").values()))

	def set_default_tax(self, template, default):
		frappe.db.set_value("Sales Taxes and Charges Template", template, {"is_default": 0, "disabled": 1})
		for name in default:
			frappe.db.set_value("Sales Taxes and Charges Template", name, "is_default", 1)
		frappe.db.commit()

	def test_a_sale_to_a_customer_and_method_from_there(self):
		name = self.make("Customer", customer_name="Chanda " + self.tag, customer_type="Individual")
		self.start()
		customer = next(id for id, c in self.shown("customer").items() if c["name"] == "Chanda " + self.tag)
		cash = next(id for id, m in self.shown("method").items() if m["type"] == "CASH")
		self.sell("known", self.fanta, 1, customer=customer, method=cash)
		self.assertEqual(self.look()["failed"], [])
		self.assertEqual(self.invoices("known"), [(1, 12.5, 0, name)])

	def test_stock_follows_erpnext_and_sales_leave_it(self):
		self.start()
		self.assertEqual(self.left(self.fanta), 10)
		self.assertIsNone(self.left(self.haircut))

		self.sell("one", self.fanta, 2)
		openings = len(self.shown("opening"))
		self.assertEqual(self.look()["failed"], [])
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (8, 8))
		self.assertEqual(len(self.shown("opening")), openings)

		# A correction takes the right number, once.
		one = self.shown("sale")["one" + self.tag]
		self.put("move", frappe.generate_hash(length=10), code=self.fanta, qty=-3, at=int(time.time() * 1000))
		self.sale("one", **one | {"lines": [self.line(self.fanta, 5, 1250)]})
		self.look()
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (5, 5))

		# An open sale is gone from the shelf here, though ERPNext does not know it yet.
		self.sell("open", self.fanta, 1, customer="m", closedAt=None, method=None)
		self.count(self.fanta, 20)
		self.look()
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (20, 19))

		# More than there is: ERPNext refuses it, says why, and the phones still count it as sold.
		self.sell("many", self.fanta, 50)
		status = self.look()
		self.assertEqual([f["id"] for f in status["failed"]], ["many" + self.tag])
		self.assertIn(self.fanta, status["failed"][0]["error"])
		self.assertEqual(self.invoices("many"), [])
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (20, -31))
		self.assertIn("Allow Negative Stock", status["failed"][0]["error"])
		frappe.db.set_value("Item", self.fanta, "allow_negative_stock", 1)
		self.phone(api.retry_erpnext)
		self.look()
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (-30, -31))

		self.use(stock=False)
		self.sell("after", self.fanta, 1)
		self.look()
		self.assertEqual(self.there(self.fanta), -30)

	def test_sales_from_before_do_not_leave_the_stock(self):
		self.connect()
		self.use(items=True, price_list=self.list)
		self.look()
		self.sell("old", self.fanta, 4)
		self.use(stock=True, warehouse=self.shelf)
		self.look()
		self.assertEqual(len(self.invoices("old")), 1)
		self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (10, 10))

	def test_the_erpnext_on_this_site_needs_no_key(self):
		team = self.team = frappe.get_all("Mii Phone", {"token_hash": api._hash(self.token)}, pluck="team")[0]
		there = manage.erpnext_here(team)
		self.assertIn(self.shelf, next(c for c in there["companies"] if c["name"] == self.company)["warehouses"])
		self.sale("walk", lines=[self.line("Coke", 1, 1500)])
		manage.connect_here(team, self.company, price_list=self.list, warehouse=self.shelf)
		frappe.db.commit()
		with patch("requests.Session.request", side_effect=AssertionError("not over the network")):
			self.look()
			self.sell("here", self.fanta, 2)
			self.assertEqual(self.look()["failed"], [])
			self.assertEqual(self.invoices("here"), [(1, 25, 0, "Walk-in")])
			self.assertEqual((self.there(self.fanta), self.left(self.fanta)), (8, 8))
			self.sell("late", self.fanta, 1, method="unpaid", customer="m")
			self.look()
			at = int(time.time() * 1000)
			self.sale("late", lines=[self.line(self.fanta, 1, 1250)], customer="m", method="c", openedAt=at, closedAt=at, settledAt=at)
			self.assertEqual(self.look()["failed"], [])
			self.assertEqual([i[2] for i in self.invoices("late") if i[0] == 1], [0])
			self.sell("many", self.fanta, 50)
			self.assertIn(self.fanta, self.look()["failed"][0]["error"])
		manage.disconnect_erpnext(team)
		self.assertFalse(self.phone(api.erpnext_status)["connected"])
		self.assertTrue(self.phone(api.erpnext_status)["here"])

	def test_only_with_the_rights_of_the_person_who_connected_it(self):
		clerk = f"clerk-{self.tag}@example.com"
		self.make("User", email=clerk, first_name="Clerk", send_welcome_email=0, roles=[{"role": "System Manager"}])
		with self.assertRaises(erpnext.Rejected):
			erpnext.Here(clerk).add("Sales Invoice", company=self.company, customer="x")
		self.assertEqual(frappe.session.user, "Administrator")
		frappe.set_user("Guest")
		try:
			with self.assertRaises(frappe.PermissionError):
				manage.connect_here("x", self.company)
		finally:
			frappe.set_user("Administrator")

	def test_another_currency(self):
		dollars = "Mii Dollars"
		if not frappe.db.exists("Company", dollars):
			self.make("Company", company_name=dollars, abbr="MD", default_currency="USD", country="United States")
		self.assertEqual(self.phone(api.sync)["settings"]["currency"], "ZMW")
		self.sale("kwacha")
		self.assertIn("already has sales in ZMW", self.connect(company=dollars)["message"])
		self.token = api.start(shop="Dollars", phone="Till", currency="KES")["token"]
		self.revs = {}
		self.assertEqual(self.phone(api.sync)["settings"]["currency"], "KES")
		self.assertEqual(self.phone(api.set_currency, currency="KWD")["error"], "currency")
		self.assertEqual(self.phone(api.set_currency, currency="EUR")["currency"], "EUR")
		self.assertTrue(self.connect(company=dollars)["connected"])
		self.assertEqual(self.phone(api.sync)["settings"]["currency"], "USD")
		self.assertEqual(self.phone(api.set_currency, currency="EUR")["error"], "currency")
		self.put("customer", "walk-in", name="Walk-in")
		self.put("item", "Coke", name="Coke", group="Drinks", uom="Nos", price=150, image="", disabled=False)
		self.put("method", "c", type="CASH", network="", title="", number="", disabled=False)
		self.sale("dollar", lines=[self.line("Coke", 3, 150)])
		self.assertEqual(self.send()["failed"], [])
		self.assertEqual(frappe.db.get_value("Sales Invoice", {"remarks": ("like", f"Mii POS dollar{self.tag} %")}, ["currency", "grand_total", "docstatus"]), ("USD", 4.5, 1))
		code = self.phone(api.invite)["code"]
		self.assertEqual(api.join(code=code, phone="Second", currency="ZMW")["error"], "currency")


def make_company():
	"""For the automatic tests: gives a new site the company they need."""
	from erpnext.setup.setup_wizard.setup_wizard import setup_complete

	today = frappe.utils.getdate()
	setup_complete(
		frappe._dict(
			company_name="Mii Restaurant", company_abbr="MR", currency="ZMW", country="Zambia", timezone="Africa/Lusaka", language="English",
			chart_of_accounts="Standard", fy_start_date=f"{today.year}-01-01", fy_end_date=f"{today.year}-12-31", setup_demo=0,
		)
	)  # fmt: skip
	frappe.db.set_single_value("System Settings", {"time_zone": "Africa/Lusaka", "language": "en", "country": "Zambia", "setup_complete": 1})
	add_year()
	frappe.db.commit()


def add_year():
	"""The sales of these tests have a fixed day, so its year has to be there too."""
	year = time.gmtime(AT / 1000).tm_year
	if not frappe.db.exists("Fiscal Year", {"year_start_date": f"{year}-01-01"}):
		frappe.get_doc({"doctype": "Fiscal Year", "year": str(year), "year_start_date": f"{year}-01-01", "year_end_date": f"{year}-12-31"}).insert(ignore_permissions=True)
		frappe.db.commit()
