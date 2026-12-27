from unittest.mock import patch

import frappe
from frappe.tests import IntegrationTestCase

from mii import api, tax


def as_phone(token, method, **kwargs):
	"""Calls the method the way a request from that phone would."""
	with patch.object(frappe, "get_request_header", lambda name, default=None: token if name == "X-Mii-Phone" else default):
		return method(**kwargs)


def change(id, rev=0, change="c1", kind="item", **doc):
	return {"kind": kind, "id": id, "rev": rev, "change": change, "doc": doc or {"name": id}}


class TestApi(IntegrationTestCase):
	def setUp(self):
		self.a = api.start(shop="Test shop", phone="Till")["token"]
		code = as_phone(self.a, api.invite)["code"]
		self.b = api.join(code=f"{code[:4]} {code[4:]}", phone="Waiter")["token"]
		self.code = code

	def sync(self, token, cursor=0, *changes):
		return as_phone(token, api.sync, cursor=cursor, changes=list(changes))

	def test_a_change_reaches_the_other_phone_once(self):
		sent = self.sync(self.a, 0, change("Coke", price=1500), change("Fanta"))
		self.assertEqual([(r["id"], r["rev"]) for r in sent["accepted"]], [("Coke", 1), ("Fanta", 2)])
		self.assertEqual((sent["records"], sent["cursor"]), ([], 2))
		got = self.sync(self.b)
		self.assertEqual([r["id"] for r in got["records"]], ["Coke", "Fanta"])
		self.assertEqual(got["records"][0]["doc"], {"price": 1500})
		self.assertIsNone(got["records"][0]["yours"])
		self.assertEqual(self.sync(self.b, got["cursor"])["records"], [])

	def test_a_change_from_an_old_version_is_refused_with_the_latest(self):
		self.sync(self.a, 0, change("Coke", price=1))
		self.sync(self.b, 0, change("Coke", rev=1, change="b1", price=2))
		late = self.sync(self.a, 2, change("Coke", rev=1, change="a2", price=3))
		self.assertEqual(late["accepted"], [])
		self.assertEqual([(r["rev"], r["doc"], r["yours"]) for r in late["records"]], [(2, {"price": 2}, "c1")])
		self.assertEqual([r["rev"] for r in self.sync(self.a, 2, change("Coke", rev=2, change="a3", price=3))["accepted"]], [3])

	def test_sending_the_same_change_again_does_nothing(self):
		self.sync(self.a, 0, change("Coke"))
		again = self.sync(self.a, 0, change("Coke"))
		self.assertEqual((again["accepted"], again["records"][0]["yours"], again["cursor"]), ([], "c1", 1))

	def test_teams_do_not_see_each_other(self):
		self.sync(self.a, 0, change("Coke"))
		other = api.start(shop="Other", phone="Till")["token"]
		self.assertEqual(self.sync(other)["records"], [])
		self.assertEqual(self.sync(other, 0, change("Coke"))["accepted"][0]["rev"], 1)
		stranger = as_phone(other, api.phones)["phones"][0]["id"]
		self.assertEqual(as_phone(self.a, api.remove_phone, phone=stranger)["error"], "phone")

	def test_a_code_works_once(self):
		self.assertEqual(api.join(code=self.code, phone="Again")["error"], "code")
		self.assertEqual(api.join(code="", phone="Again")["error"], "code")

	def test_a_removed_or_unknown_phone_gets_nothing(self):
		waiter = next(p["id"] for p in as_phone(self.a, api.phones)["phones"] if not p["me"])
		as_phone(self.a, api.remove_phone, phone=waiter)
		for token in (self.b, "", None, "made-up"):
			for method in (api.sync, api.phones, api.invite, api.remove_phone):
				self.assertEqual(as_phone(token, method)["error"], "removed")

	def test_many_records_come_in_pages(self):
		with patch.object(api, "PAGE", 3):
			self.sync(self.a, 0, *[change(f"I{i}") for i in range(7)])
			seen, cursor, more = [], 0, True
			while more:
				page = self.sync(self.b, cursor)
				cursor, more = page["cursor"], page["more"]
				seen += [r["id"] for r in page["records"]]
		self.assertEqual(seen, [f"I{i}" for i in range(7)])

	def test_an_older_version_of_the_app_does_not_undo_taxes_and_barcodes(self):
		vat = {"name": "VAT", "rate": 1600, "included": False}
		line = {"code": "Coke", "name": "Coke", "uom": "Nos", "rate": 1500, "qty": 1}
		bread = line | {"code": "Bread"}
		self.sync(self.a, 0, change("Coke", tax="-", barcode="123"), change("s", kind="sale", lines=[line | {"tax": vat}, bread], tax=240, closedAt=None))
		self.sync(self.b, 0, change("Coke", rev=1, price=2), change("s", rev=2, kind="sale", lines=[line | {"qty": 2}, bread], closedAt=None))
		coke, sale = (r["doc"] for r in self.sync(self.a, 2)["records"])
		self.assertEqual(coke, {"tax": "-", "barcode": "123", "price": 2})
		self.assertEqual([(line["qty"], line.get("tax")) for line in sale["lines"]], [(2, vat), (1, None)])
		self.assertEqual(tax.total(sale | {"lines": sale["lines"][:1]}), 3480)
		# A phone that knows taxes can take them off.
		self.sync(self.a, 4, change("Coke", rev=3, tax="", barcode=""), change("s", rev=4, kind="sale", lines=[line], tax=0, closedAt=None))
		self.assertNotIn("tax", self.sync(self.b, 4)["records"][1]["doc"]["lines"][0])

	def test_a_bad_request_changes_nothing(self):
		good = change("Coke")
		for bad in (change("x", kind="user"), change("x" * 200), change("x", name="y" * api.MAX_RECORD), {"kind": "item"}, "text"):
			self.assertEqual(self.sync(self.a, 0, good, bad)["error"], "record")
		self.assertEqual(self.sync(self.a, 0, *[good] * 201)["error"], "changes")
		self.assertEqual(self.sync(self.b)["records"], [])
		with patch.object(api, "MAX_TEAM", 5):
			self.assertEqual(self.sync(self.a, 0, good)["error"], "full")

	def test_methods_are_counted_apart_for_the_rate_limit(self):
		names = [m.__qualname__ for m in (api.start, api.invite, api.join, api.phones, api.remove_phone, api.sync)]
		self.assertEqual(names, ["start", "invite", "join", "phones", "remove_phone", "sync"])

	def test_token_is_not_kept(self):
		self.assertFalse(frappe.db.exists("Mii Phone", {"token_hash": self.a}))

	def test_a_report_can_be_read_until_it_is_stopped_or_too_old(self):
		kept = api.keep_report(sealed="AAAA/+8=")
		self.assertRegex(kept["id"], r"^[a-z0-9]{12}$")
		self.assertEqual(api.read_report(id=kept["id"]), {"sealed": "AAAA/+8="})
		api.stop_report(id=kept["id"], stop="something else")
		self.assertIn("sealed", api.read_report(id=kept["id"]))
		api.stop_report(id=kept["id"], stop=kept["stop"])
		self.assertEqual(api.read_report(id=kept["id"])["error"], "gone")
		old = api.keep_report(sealed="AAAA")["id"]
		frappe.db.set_value("Mii Report", old, "expires", "2020-01-01")
		self.assertEqual(api.read_report(id=old)["error"], "gone")
		api.delete_old_reports()
		self.assertFalse(frappe.db.exists("Mii Report", old))
		for wrong in (None, "", "<script>", "A" * 300_001):
			self.assertEqual(api.keep_report(sealed=wrong)["error"], "report")
		for wrong in (None, "", "%"):
			self.assertEqual(api.read_report(id=wrong)["error"], "gone")
