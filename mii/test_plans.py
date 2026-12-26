"""A shop is only analysed as far as it agreed to."""

import unittest

import frappe
from frappe.utils import add_days, nowdate

from mii import api, plans
from mii.mii_pos.report.mii_app_use import mii_app_use
from mii.mii_pos.report.mii_customers import mii_customers
from mii.mii_pos.report.mii_items_sold import mii_items_sold
from mii.mii_pos.report.mii_shops import mii_shops
from mii.test_api import as_phone

AT = 1798000000000


class TestPlans(unittest.TestCase):
	def setUp(self):
		plans.first_plans()
		site = frappe.get_single("Mii Plans")
		site.ask_shops, site.places = 1, 0
		for p in site.plans:
			p.price = "" if p.analysed == plans.EVERYTHING else "K50 a month"
		site.save()
		self.tag = frappe.generate_hash(length=6)
		self.token = api.start(shop="Plans " + self.tag, phone="Till")["token"]
		self.team = frappe.db.get_value("Mii Team", {"team_name": "Plans " + self.tag})
		line = {"code": "c", "name": "Coke " + self.tag, "uom": "Nos", "rate": 1500, "qty": 2}
		sale = {"customer": "mary", "openedAt": AT, "owner": "Adam", "closedAt": AT, "method": "unpaid", "settledAt": None, "lines": [line]}
		docs = [("customer", "mary", {"name": "Mary " + self.tag}), ("item", "c", {"name": line["name"], "group": "Drinks"}), ("sale", "s", sale)]
		as_phone(self.token, api.sync, changes=[{"kind": k, "id": i, "rev": 0, "change": k, "doc": d} for k, i, d in docs])

	def tearDown(self):
		frappe.db.rollback()
		frappe.db.set_single_value("Mii Plans", "ask_shops", 0)
		frappe.db.commit()

	def settings(self, **use):
		return as_phone(self.token, api.sync, **use)["settings"]

	def choose(self, plan):
		return as_phone(self.token, api.choose_plan, plan=plan, who="Adam")

	def found(self):
		"""Which of the reports know this shop."""
		reports = {"shops": mii_shops, "items": mii_items_sold, "customers": mii_customers}
		return {name for name, r in reports.items() if self.tag in frappe.as_json(r.execute({"days": 0})[1])}

	def used(self):
		return frappe.db.get_value("Mii Usage", {"team": self.team, "what": "Report"}, "times")

	def test_nothing_is_analysed_before_the_shop_agrees(self):
		use = {"device": "iPhone", "version": "1", "counts": {"Report": 3, "Mary": 1}}
		settings = self.settings(use=use)
		self.assertEqual((settings["ask"], settings["analysed"]), (True, plans.NOTHING))
		self.assertEqual((self.found(), self.used()), (set(), None))

		self.assertFalse(self.choose("Free")["ask"])
		self.settings(use=use)
		self.settings(use=use)
		self.assertEqual((self.found(), self.used()), ({"shops", "items", "customers"}, 6))
		self.assertFalse(frappe.db.exists("Mii Usage", {"team": self.team, "what": "Mary"}))
		self.assertIn("Report", [row[0] for row in mii_app_use.execute({"days": 1})[1]])
		agreed = frappe.get_last_doc("Mii Agreement", {"team": self.team})
		self.assertEqual((agreed.who, agreed.plan), ("Adam", "Free"))
		self.assertIn("names of customers and staff", agreed.words)

	def test_a_paid_plan_is_kept_as_soon_as_it_is_chosen(self):
		self.choose("Free")
		self.settings(use={"counts": {"Report": 1}})
		settings = self.choose("No names")
		self.assertEqual((settings["ask"], settings["waiting"], settings["analysed"]), (False, True, plans.NOTHING))
		self.assertEqual((self.found(), self.used()), (set(), None))
		plans.paid(self.team, nowdate())
		self.assertEqual(self.found(), {"shops", "items"})
		plans.paid(self.team, add_days(nowdate(), -1))
		settings = self.settings()
		self.assertEqual((settings["ask"], settings["analysed"]), (True, plans.NOTHING))
		self.assertEqual(self.found(), set())
		settings = self.choose("No names")
		self.assertEqual((settings["ask"], settings["waiting"]), (False, True))
		self.choose("Private")
		plans.paid(self.team, add_days(nowdate(), 30))
		self.assertEqual((self.found(), self.settings()["analysed"]), (set(), plans.NOTHING))
		plans.paid(self.team)  # once
		settings = self.settings()
		self.assertEqual((settings["ask"], settings["waiting"], settings["paid_until"]), (False, False, None))

	def test_a_free_shop_is_analysed_until_it_stops_sharing(self):
		self.choose("Free")
		self.assertEqual(self.found(), {"shops", "items", "customers"})
		phone = frappe.db.get_value("Mii Phone", {"team": self.team})
		as_phone(self.token, api.remove_phone, phone=phone)
		self.assertEqual(self.found(), set())

	def test_the_founder_places_run_out(self):
		def offered(token):
			offers = as_phone(token, api.plans_offered)
			return offers["places_left"], [p["title"] for p in offers["plans"]]

		everything = ["Free", "No names", "Private"]
		self.assertEqual(offered(self.token), (None, everything))
		frappe.db.set_single_value("Mii Plans", "places", frappe.db.count("Mii Team", {"founder": 1}) + 1)
		late = api.start(shop="Late " + self.tag, phone="Till")["token"]
		late_team = frappe.db.get_value("Mii Team", {"team_name": "Late " + self.tag})
		self.assertEqual(offered(late), (1, everything))
		self.choose("Private")
		self.assertTrue(as_phone(late, api.choose_plan, plan="Private", who="Late")["waiting"])
		plans.paid(self.team)
		self.assertEqual(offered(late), (0, ["Free"]))
		settings = as_phone(late, api.sync)["settings"]
		self.assertEqual((settings["ask"], settings["waiting"], settings["analysed"]), (True, False, plans.NOTHING))
		self.assertEqual(as_phone(late, api.choose_plan, plan="No names", who="Late")["error"], "plan")
		self.assertRaises(frappe.ValidationError, plans.paid, late_team)
		self.assertEqual(as_phone(late, api.choose_plan, plan="Free", who="Late")["analysed"], plans.EVERYTHING)
		# Who has a place keeps it, also when changing the plan.
		self.assertEqual(offered(self.token), (None, everything))
		self.assertTrue(self.choose("No names")["waiting"])
		plans.paid(self.team)
		self.assertEqual(self.settings()["analysed"], plans.NO_NAMES)

	def test_new_terms_do_not_change_what_was_agreed(self):
		self.choose("No names")
		plans.paid(self.team, nowdate())
		site = frappe.get_single("Mii Plans")
		for p in site.plans:
			p.analysed = plans.EVERYTHING
		site.save()
		self.assertEqual(self.settings()["analysed"], plans.NO_NAMES)

	def test_a_plan_without_a_price_is_not_offered(self):
		site = frappe.get_single("Mii Plans")
		site.plans[1].price = ""
		site.save()
		self.assertEqual([p["title"] for p in as_phone(self.token, api.plans_offered)["plans"]], ["Free", "Private"])
		self.assertEqual(self.choose("No names")["error"], "plan")

	def test_a_site_that_does_not_ask_analyses_nothing(self):
		self.choose("Free")
		frappe.db.set_single_value("Mii Plans", "ask_shops", 0)
		self.assertEqual((self.found(), self.settings()["ask"]), (set(), False))
		self.assertEqual(self.choose("Free")["error"], "plan")
