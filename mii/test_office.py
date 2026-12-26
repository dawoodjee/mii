"""The management app's side of the server."""

import time
import unittest

import frappe
from frappe.utils import add_days, nowdate

from mii import api, insight, manage, office, pages, plans
from mii.test_api import as_phone

DAY = insight.DAY


class TestOffice(unittest.TestCase):
	def setUp(self):
		frappe.set_user("Administrator")
		plans.first_plans()
		site = frappe.get_single("Mii Plans")
		site.ask_shops, site.places = 1, 0
		for p in site.plans:
			p.price = "" if p.analysed == plans.EVERYTHING else "$250"
		site.save()
		self.tag = frappe.generate_hash(length=6)
		self.now = int(time.time() * 1000)

	def tearDown(self):
		frappe.set_user("Administrator")
		frappe.db.rollback()
		frappe.db.set_single_value("Mii Plans", "ask_shops", 0)
		frappe.db.commit()

	def shop(self, name, plan=None):
		token = api.start(shop=f"{name} {self.tag}", phone="Till")["token"]
		team = frappe.db.get_value("Mii Team", {"team_name": f"{name} {self.tag}"})
		if plan:
			as_phone(token, api.choose_plan, plan=plan, who="Adam")
		return token, team

	def put(self, token, kind, id, **doc):
		as_phone(token, api.sync, changes=[{"kind": kind, "id": id, "rev": 0, "change": frappe.generate_hash(length=8), "doc": doc}])

	def sell(self, token, id, days_ago, method="cash", customer="walk-in", settled=None, name="Coke", rate=1500):
		at = self.now - int(days_ago * DAY)
		line = {"code": "c", "name": name, "uom": "Nos", "rate": rate, "qty": 2}
		self.put(token, "sale", id, customer=customer, openedAt=at, owner="Adam", closedAt=at, method=method, settledAt=settled and self.now - int(settled * DAY), lines=[line])

	def test_only_a_system_manager_may_ask(self):
		_token, team = self.shop("Closed")
		calls = [
			lambda: office.today(), lambda: office.shops(), lambda: office.shop(team), lambda: office.subscribers(), lambda: office.pay(team, "$1"), lambda: office.undo_payment("x"),
			lambda: office.cut_off("x"), lambda: office.delete_shop(team), lambda: office.put_back("x"), lambda: office.insights(), lambda: office.settings(), lambda: office.save_settings("x"),
		]  # fmt: skip
		self.assertEqual(len(calls), sum(getattr(f, "__module__", "") == "mii.office" and f in frappe.whitelisted for f in vars(office).values() if callable(f)))
		frappe.set_user("Guest")
		for call in calls:
			self.assertRaises(frappe.PermissionError, call)

	def test_the_page_is_only_for_who_may_use_it(self):
		self.assertFalse(pages.ManageApp("manage/../hooks.py").can_render())
		self.assertFalse(pages.ManageApp("manage/index.html").can_render())
		self.assertTrue(pages.ManageApp("manage/manage.css").can_render())
		page = pages.ManageApp("manage")
		self.assertTrue(page.can_render())
		frappe.set_user("Guest")
		self.assertIn("/login", page.render().headers["Location"])
		user = frappe.get_doc({"doctype": "User", "email": f"{self.tag}@example.com", "first_name": "Cook", "send_welcome_email": 0}).insert(ignore_permissions=True)
		frappe.set_user(user.name)
		self.assertEqual(page.render().status_code, 403)

	def test_a_payment_starts_the_plan_and_can_be_undone(self):
		token, team = self.shop("Payer", "Private")
		frappe.db.set_single_value("Mii Plans", "places", frappe.db.count("Mii Team", {"founder": 1}) + 1)
		self.assertIn(team, [s["id"] for s in office.today()["waiting"]])
		self.assertRaises(frappe.ValidationError, office.pay, team, " ")
		self.assertRaises(frappe.ValidationError, office.pay, team, "$1", None, add_days(nowdate(), -1))
		shop = office.pay(team, "K25,000", "MP" + self.tag)
		self.assertEqual((shop["status"], shop["until"], shop["founder"], shop["payments"][0]["amount"]), ("paid", None, True, "K25,000"))
		self.assertEqual(office.today()["places_left"], 0)
		_other, late = self.shop("Late")
		frappe.db.set_single_value("Mii Plans", "places", 0)
		as_phone(_other, api.choose_plan, plan="Private", who="Late")
		self.assertRaises(frappe.ValidationError, office.pay, late, "K25,000", "MP" + self.tag)  # the same reference twice
		first = shop["payments"][0]["id"]
		second = office.pay(team, "K1", "", add_days(nowdate(), 3))["payments"][0]["id"]
		self.assertIn(team, [s["id"] for s in office.today()["ending"]])
		self.assertRaises(frappe.ValidationError, office.undo_payment, first)
		self.assertEqual(office.undo_payment(second)["until"], None)
		shop = office.undo_payment(first)
		self.assertEqual((shop["status"], shop["founder"]), ("waiting", False))
		self.assertTrue(as_phone(token, api.sync)["settings"]["waiting"])
		self.assertRaises(frappe.ValidationError, office.undo_payment, first)

	def test_a_shop_shows_no_sales_and_can_be_deleted_and_put_back(self):
		token, team = self.shop("Quiet", "Private")
		self.sell(token, "s", 1, name="Secret stew")
		shop = office.shop(team)
		self.assertNotIn("Secret stew", frappe.as_json(shop))
		self.assertEqual((shop["agreed"][0]["who"], shop["list"][0]["name"]), ("Adam", "Till"))
		self.assertRaises(frappe.ValidationError, office.delete_shop, team, "wrong")
		shop = office.delete_shop(team, f"Quiet {self.tag}")
		self.assertEqual((shop["status"], shop["deleted"][0]["whole"]), ("deleted", True))
		self.assertEqual(office.put_back(shop["deleted"][0]["id"])["status"], "waiting")
		self.assertEqual(office.cut_off(shop["list"][0]["id"])["list"], [])
		self.assertTrue(manage.join_code(team)["code"])

	def test_settings_are_saved_unless_someone_else_did(self):
		s = office.settings()
		offers = [{"title": "Private", "price": "$1,000", "support": "Same day."}, {"title": "Not there", "price": "$5"}]
		new = office.save_settings(s["modified"], "Pay to 1", "a@example.com", "100", offers, 1)
		self.assertEqual((new["how_to_pay"], new["places"], new["ask"], len(new["plans"])), ("Pay to 1", 100, True, 3))
		self.assertEqual({p["title"]: p["price"] for p in new["plans"]}, {"Free": "", "No names": "$250", "Private": "$1,000"})
		self.assertRaises(frappe.ValidationError, office.save_settings, s["modified"])

	def test_the_insights_only_know_shops_that_agreed(self):
		before, month = office.insights(), office.insights(30)
		hidden, _team = self.shop("Hidden", "Private")
		self.sell(hidden, "s", 40)
		self.assertEqual(office.insights()["shops"], before["shops"])

		token, team = self.shop("Open", "Free")
		self.put(token, "tax", "vat", name="VAT", rate=1600, included=True, usual=True, disabled=False)
		self.put(token, "item", "c", name="Coke", group="Drinks", barcode="123")
		self.put(token, "method", "mtn", type="MOBILE", network="MTN", number="1", title="A")
		self.sell(token, "a", 40)
		self.sell(token, "b", 5, method="mtn", customer="mary", settled=2)
		all = office.insights()
		self.assertEqual(all["shops"], before["shops"] + 1)
		change = lambda rows, name, key, field: next(r[field] for r in rows if r[key] == name)  # noqa: E731
		for days, still in ((7, 1), (30, 1), (90, 0)):
			for field in ("of", "shops"):
				self.assertEqual(change(all["stay"], days, "days", field) - change(before["stay"], days, "days", field), still)
		for step, there in (("Has an item", 1), ("Made a sale", 1), ("Sold on 5 days", 0), ("Has a second phone", 0)):
			self.assertEqual(change(all["stuck"], step, "step", "shops") - change(before["stuck"], step, "step", "shops"), there, step)
		for name, there in (("Taxes", 1), ("Barcodes", 1), ("Named customers", 1), ("Unpaid sales", 1), ("Shifts", 0), ("ERPNext", 0)):
			self.assertEqual(change(all["features"], name, "name", "with_still") - change(before["features"], name, "name", "with_still"), there, name)
		self.assertEqual(all["selling"]["sales"] - before["selling"]["sales"], 2)
		self.assertEqual(office.insights(30)["selling"]["sales"] - month["selling"]["sales"], 1)
		self.assertNotIn(self.tag, frappe.as_json(all))
		self.assertNotIn("mary", frappe.as_json(all).lower())
		self.assertEqual(frappe.db.get_value("Mii Team", team, "plan"), "Free")

	def test_a_price_is_usual_once_enough_shops_have_it(self):
		name = f"Stew {self.tag}"
		for n, rate in enumerate((5000, 6000, 9000)):
			token, _team = self.shop(f"Cook {n}", "Free")
			self.sell(token, "s", 1, name=name if n else name.upper(), rate=rate)
			found = [p for p in office.insights()["selling"]["prices"] if p["item"] == name.lower()]
			self.assertEqual(bool(found), n == 2)
		self.assertEqual((found[0]["price"], found[0]["low"], found[0]["high"], found[0]["shops"]), (60, 50, 90, 3))

	def test_failures_are_counted_by_version_and_phone(self):
		token, _team = self.shop("Broken", "Free")
		for version in ("1", "2"):
			as_phone(token, api.sync, use={"device": "Kind " + self.tag, "version": version, "counts": {"error": 2, "Sell": 5}})
		rows = [r for r in office.insights()["failures"] if r["device"] == "Kind " + self.tag]
		self.assertEqual(sorted((r["version"], r["failed"], r["used"], r["shops"]) for r in rows), [("1", 2, 5, 1), ("2", 2, 5, 1)])
