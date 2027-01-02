"""Sends to a Fi that only exists here. With the fi app on the test site, the same goes through its real methods too."""

import unittest
from unittest.mock import patch

import frappe
from frappe.tests import IntegrationTestCase

from mii import api, erpnext, fi, manage
from mii.test_api import as_phone, change

AT = 1798000000000  # 23 December 2026
LINK = "fi://link?site=https%3A%2F%2Ffi.example.com&code=abc123"
SUMS = dict.fromkeys([*fi.SUMS, "itemsWithoutCost"], 0) | {"sales": 10050, "grossProfit": 4000, "cashDifference": -500, "itemsWithoutCost": 2}


class FakeFi:
	"""Keeps what it is sent, as Fi does: by id."""

	def __init__(self, user="mary@example.com", features=("business_reports",)):
		self.user, self.features, self.codes = user, list(features), {"abc123"}
		self.receipts, self.reports, self.calls, self.down, self.refuse, self.lose = {}, {}, [], False, None, False

	def __call__(self, site, method, missing_ok=False, **body):
		self.calls.append(method)
		if self.down:
			raise erpnext.Unreachable("fi.example.com does not answer.")
		if self.refuse:
			raise erpnext.Rejected(self.refuse)
		answer = getattr(self, method)(**body)
		if self.lose:
			raise erpnext.Unreachable("The answer got lost.")
		return answer

	def redeem_device_link(self, code):
		if code not in self.codes:
			raise erpnext.Unreachable("Fi did not accept this connection.")
		return {"user": self.user, "company_name": "Mii Ltd", "api_key": "k", "api_secret": "s", "features": self.features}

	def me(self):
		return {"features": self.features}

	def upload_receipt(self, payload, device):
		self.receipts[payload["id"]] = payload

	def delete_receipt(self, client_id):
		self.receipts.pop(client_id, None)

	def save_business_report(self, payload):
		self.reports[payload["id"]] = payload


class WithFi(IntegrationTestCase):
	def setUp(self):
		self.fi = FakeFi()
		for p in (patch.object(fi.Site, "call", lambda site, *a, **k: self.fi(site, *a, **k)), patch.object(fi, "soon"), patch.object(erpnext, "soon"), patch.object(frappe.db, "commit")):
			p.start()
			self.addCleanup(p.stop)
		self.a = api.start(shop="Fi test", phone="Till")["token"]
		self.team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.a)}, "team")
		self.revs, self.tag = {}, frappe.generate_hash(length=6)
		self.put("method", "c", type="CASH", network="", number="")
		self.put("method", "m", type="MOBILE", network="Airtel", number="0977123456")

	def put(self, kind, id, **doc):
		id += self.tag if kind != "method" else ""
		c = change(id, self.revs.get((kind, id), 0), kind=kind, change=frappe.generate_hash(length=8), **doc)
		self.revs[kind, id] = as_phone(self.a, api.sync, changes=[c])["accepted"][0]["rev"]
		return id

	def expense(self, id="e", **values):
		return self.put("expense", id, **{"category": "Transport", "note": "Taxi", "amount": 2550, "at": AT, "owner": "Mary", "method": "c", "cancelled": False, **values})

	def purchase(self, id="p", **values):
		line = {"code": "Coke", "name": "Coke", "uom": "Nos", "qty": 10, "cost": 900}
		return self.put("purchase", id, **{"supplier": "Shoprite", "reference": "77", "at": AT, "owner": "Mary", "method": "unpaid", "cancelled": False, "lines": [line], "installments": [], **values})

	def connect(self, link=LINK, **values):
		return as_phone(self.a, api.connect_fi, **{"link": link, "expenses": True, "purchases": True, "past": True, "zone": "Africa/Lusaka", **values})

	def send(self):
		fi.send(self.team)
		return as_phone(self.a, api.fi_status)

	@property
	def there(self):
		return sorted((r["merchant"], r["total"], r["documentType"]) for r in self.fi.receipts.values())


class TestFi(WithFi):
	def test_nothing_leaves_before_it_is_connected_and_only_what_was_chosen(self):
		self.expense()
		self.purchase()
		self.assertEqual(self.send(), {"connected": False})
		self.assertEqual(self.fi.calls, [])
		self.assertEqual(self.connect(purchases=False)["name"], "Mii Ltd")
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual(self.there, [("Transport", 25.5, "receipt")])
		sent = next(iter(self.fi.receipts.values()))
		self.assertEqual((sent["transactionDate"], sent["paymentMethod"], sent["currency"]), ("2026-12-23", "Cash", "ZMW"))
		self.assertNotIn("Mary", str(sent))
		as_phone(self.a, api.use_fi, expenses=True, purchases=True)
		self.send()
		self.assertEqual(self.there, [("Shoprite", 90, "invoice"), ("Transport", 25.5, "receipt")])

	def test_a_payment_is_written_on_the_purchase_and_is_no_expense(self):
		self.connect()
		self.purchase()
		self.send()
		self.assertIn("Not paid yet", next(iter(self.fi.receipts.values()))["notes"])
		paid = [{"id": "i1", "method": "c", "amount": 4000, "at": AT + 86_400_000, "by": "Mary", "cancelled": False}]
		self.purchase(installments=paid)
		self.send()
		self.assertEqual(self.there, [("Shoprite", 90, "invoice")])
		notes = next(iter(self.fi.receipts.values()))["notes"]
		self.assertIn("Paid 40.00 of 90.00\n2026-12-24: Cash 40.00", notes)
		both = [*paid, {"id": "i2", "method": "m", "amount": 5000, "at": AT + 2 * 86_400_000, "by": "Mary", "cancelled": False}]
		id = self.purchase(installments=both, method="m")
		self.send()
		r = next(iter(self.fi.receipts.values()))
		self.assertEqual((len(self.fi.receipts), r["total"], r["paymentMethod"]), (1, 90, "Cash + Mobile money"))
		self.assertNotIn("0977123456", str(r))
		# What went back is no longer spent, whether the money came back or not.
		back = {"purchase": id, "supplier": "Shoprite", "at": AT, "owner": "Mary", "method": "c", "cancelled": False, "lines": [{"code": "Coke", "name": "Coke", "uom": "Nos", "qty": 4, "cost": 900}]}
		self.put("return", "r", **back)
		self.send()
		r = next(iter(self.fi.receipts.values()))
		self.assertEqual((r["total"], sum(x["amount"] for x in r["lineItems"])), (54, 54))
		self.put("return", "r", **back | {"cancelled": True})
		self.send()
		self.assertEqual(self.there, [("Shoprite", 90, "invoice")])

	def test_lost_answers_and_corrections_never_make_a_second_one(self):
		self.connect()
		self.expense()
		self.fi.lose = True
		self.assertEqual(self.send()["waiting"], 1)
		self.fi.lose = False
		self.assertEqual((self.send()["waiting"], len(self.fi.receipts)), (0, 1))
		calls = len(self.fi.calls)
		self.send()
		self.assertEqual(len(self.fi.calls), calls, "Nothing new, so nothing is sent")
		self.expense(amount=3000)
		self.send()
		self.assertEqual(self.there, [("Transport", 30, "receipt")])
		self.expense(amount=3000, cancelled=True)
		self.send()
		self.assertEqual(self.there, [])
		self.expense("never", cancelled=True)
		calls = len(self.fi.calls)
		self.send()
		self.assertEqual(len(self.fi.calls), calls, "What was cancelled before it was sent never was there")

	def test_a_cancellation_arrives_even_when_nobody_knows_if_the_record_did(self):
		self.connect()
		self.expense()
		self.fi.lose = True
		self.send()
		self.fi.lose = False
		self.expense(cancelled=True)
		self.assertEqual((self.send()["waiting"], self.there), (0, []))

	def test_a_refusal_is_shown_and_tried_again(self):
		self.connect()
		self.expense()
		self.fi.refuse = "Category is not allowed"
		status = self.send()
		self.assertEqual((status["waiting"], status["failed"][0]["error"]), (1, "Category is not allowed"))
		self.fi.refuse = None
		self.send()
		self.assertEqual(self.there, [], "Not before its time")
		as_phone(self.a, api.retry_fi)
		self.assertEqual((self.send()["waiting"], len(self.there)), (0, 1))

	def test_the_same_fi_again_goes_on_and_another_one_starts_anew(self):
		self.expense("old")
		self.connect(past=False)
		self.send()
		self.assertEqual(self.there, [], "What was there before stays here")
		later = fi.frappe.db.get_value("Mii Fi", self.team, "since") + 1
		self.expense("new", at=later)
		self.send()
		self.assertEqual(as_phone(self.a, api.disconnect_fi), {"connected": False})
		link = frappe.get_doc("Mii Fi", self.team)
		self.assertEqual((link.api_key, link.get_password("api_secret", raise_exception=False)), (None, None))
		self.expense("new", at=later, amount=100)
		self.send()
		self.assertEqual([r["total"] for r in self.fi.receipts.values()], [25.5])
		self.connect(past=False)
		self.send()
		self.assertEqual([r["total"] for r in self.fi.receipts.values()], [1], "The correction made meanwhile, and no second one")
		first, self.fi = self.fi, FakeFi("john@example.com")
		self.connect()
		self.send()
		self.assertEqual((len(first.receipts), len(self.fi.receipts)), (1, 2))

	def test_what_is_deleted_on_the_server_leaves_fi_and_a_shop_deleted_for_good_leaves_nothing(self):
		self.connect()
		self.expense()
		self.send()
		manage.delete(self.team, {"expense": "all"}, 10**9, confirm="Fi test")
		self.send()
		self.assertEqual(self.there, [])
		manage.delete_for_good(manage.delete_shop(self.team, "Fi test"), "Fi test")
		self.assertEqual(frappe.db.count("Mii Fi", {"team": self.team}) + frappe.db.count("Mii Fi Posting", {"team": self.team}), 0)

	def test_sums_replace_the_same_time_and_an_older_fi_says_so(self):
		report = {"period": "month", "from": "2026-12-01", "to": "2026-12-31", "sums": SUMS}
		self.assertEqual(as_phone(self.a, api.send_fi_report, **report)["error"], "fi")
		self.connect()
		self.assertTrue(as_phone(self.a, api.send_fi_report, **report)["reports"])
		as_phone(self.a, api.send_fi_report, **report | {"sums": SUMS | {"sales": 9000}})
		there = list(self.fi.reports.values())
		self.assertEqual([(r["sales"], r["cashDifference"], r["itemsWithoutCost"], r["currency"]) for r in there], [(90, -5, 2, "ZMW")])
		self.assertEqual(self.fi.receipts, {}, "Sales are no spending")
		for wrong in ({"period": "year"}, {"from": "x"}, {"sums": {"sales": 1}}, {"sums": SUMS | {"sales": "1"}}):
			self.assertEqual(as_phone(self.a, api.send_fi_report, **report | wrong)["error"], "fi")
		self.fi = FakeFi("old@example.com", features=())
		self.assertFalse(self.connect()["reports"])
		self.assertIn("Update Fi", as_phone(self.a, api.send_fi_report, **report)["message"])

	def test_only_a_whole_link_to_the_internet_connects(self):
		self.assertEqual(fi.read_link("https://fi.example.com/app/link?code=abc"), ("https://fi.example.com", "abc"))
		for bad in (None, "", "abc123", "fi://link?site=https%3A%2F%2Ffi.example.com", "fi://link?site=http%3A%2F%2Ffi.example.com&code=a", "fi://link?site=https%3A%2F%2Flocalhost&code=a", "fi://link?site=https%3A%2F%2Fme%3Apw%40fi.example.com&code=a"):
			self.assertEqual(self.connect(bad)["error"], "fi", bad)
		self.assertIn("used already", self.connect(LINK.replace("abc123", "zzz"))["message"])
		self.assertEqual(self.send(), {"connected": False})


class TestAddress(unittest.TestCase):
	def test_a_name_that_leads_inside_is_refused(self):
		with patch("urllib3.util.connection.create_connection") as connect:
			connect.return_value.getpeername.return_value = ("127.0.0.1", 443)
			with self.assertRaises(erpnext.Unreachable):
				fi.Site("https://fi.example.com", "k", "s").call("me")
			connect.return_value.sendall.assert_not_called()


@unittest.skipUnless("fi" in frappe.get_installed_apps(), "needs the fi app on the test site")
class TestRealFi(WithFi):
	"""A few of the above, through the methods of the real Fi on this site."""

	def setUp(self):
		super().setUp()
		from fi import api as real

		class Real(FakeFi):
			def __call__(self, site, method, missing_ok=False, **body):
				before = frappe.session.user
				frappe.set_user(self.user)
				try:
					return getattr(real, method)(**body)
				except frappe.DoesNotExistError:
					if not missing_ok:
						raise
				finally:
					frappe.set_user(before)

			@property
			def receipts(self):
				return {r["id"]: r for r in frappe.get_all("Fi Receipt", {"owner": self.user}, ["client_id as id", "merchant", "total", "status", "notes"])}

			receipts = receipts.setter(lambda self, value: None)

		if not frappe.db.exists("User", "mii-fi@example.com"):
			frappe.get_doc({"doctype": "User", "email": "mii-fi@example.com", "first_name": "Mii", "send_welcome_email": 0}).insert()
		self.fi = Real("mii-fi@example.com")
		frappe.set_user("mii-fi@example.com")
		code = real.create_device_link()["code"]
		frappe.set_user("Administrator")
		self.link = LINK.replace("abc123", code)

	def test_all_of_it(self):
		self.assertTrue(self.connect(self.link)["reports"])
		self.expense()
		self.purchase()
		self.assertEqual(self.send()["waiting"], 0)
		self.expense(amount=100)
		self.purchase(cancelled=True)
		self.assertEqual(self.send()["waiting"], 0)
		self.assertEqual([(r["merchant"], r["total"], r["status"]) for r in self.fi.receipts.values()], [("Transport", 1, "Extracted")])
		report = {"period": "day", "from": "2026-12-23", "to": "2026-12-23", "sums": SUMS}
		for _ in range(2):
			self.assertTrue(as_phone(self.a, api.send_fi_report, **report)["reports"])
		self.assertEqual(frappe.get_all("Fi Business Report", {"owner": "mii-fi@example.com"}, pluck="sales"), [100.5])
