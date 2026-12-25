"""Sends sales to a real ERPNext: this same test site, over HTTP.

The site needs ERPNext with one company that uses ZMW, a running web server, and in its site_config.json
"mii_test_erpnext": "http://127.0.0.1:8000". Without that only the address checks run.
"""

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
		self.company = frappe.get_all("Company", pluck="name")[0]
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
		return self.phone(api.connect_erpnext, **{"url": HERE, "key": self.key, "secret": self.secret, "zone": "Africa/Lusaka", **values})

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
