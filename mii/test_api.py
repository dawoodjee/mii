import base64
from unittest.mock import patch

import frappe
from frappe.tests import IntegrationTestCase

from mii import api, mail, manage, tax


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

	def test_of_two_phones_that_scan_a_code_at_once_one_gets_in(self):
		code = as_phone(self.a, api.invite)["code"]
		team = frappe.cache.get_value(f"mii-invite:{code}", expires=True)
		self.assertTrue(team)
		# The second one has read the code already when the first one uses it up.
		with patch.object(type(frappe.cache), "get_value", lambda *args, **kwargs: team):
			self.assertEqual([api._use_invite(code), api._use_invite(code)], [team, None])

	def test_a_phone_names_itself_once_it_is_known_who_uses_it(self):
		self.assertEqual(as_phone(self.b, api.name_phone, name=" Mary's Android "), {})
		self.assertEqual([p["name"] for p in as_phone(self.a, api.phones)["phones"]], ["Till", "Mary's Android"])
		self.assertEqual(as_phone(self.b, api.name_phone, name="")["error"], "name")
		self.assertEqual(as_phone("made-up", api.name_phone, name="Mine")["error"], "removed")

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

	def test_an_older_version_of_the_app_keeps_contacts_and_split_payments(self):
		self.sync(self.a, 0, change("john", kind="customer", name="John", phone="0977", email="j@example.com"))
		self.sync(self.b, 0, change("john", kind="customer", rev=1, change="b", name="Johnny"))
		self.assertEqual(self.sync(self.a, 1)["records"][0]["doc"], {"name": "Johnny", "phone": "0977", "email": "j@example.com"})
		parts = [{"method": "cash", "amount": 1000}, {"method": "airtel", "amount": 500}]
		line = {"code": "Coke", "name": "Coke", "uom": "Nos", "rate": 1500, "qty": 1}
		sale = {"customer": "john", "lines": [line], "closedAt": 5, "settledAt": None, "method": "cash", "tax": 0}
		self.sync(self.a, 2, change("S", kind="sale", **sale, payments=parts))
		self.sync(self.b, 2, change("S", kind="sale", rev=3, change="b", **sale, owner="Mary"))
		self.assertEqual(self.sync(self.a, 3)["records"][0]["doc"]["payments"], parts)
		# Paid in another way on the old phone: what was split before is no longer true.
		self.sync(self.b, 4, change("S", kind="sale", rev=4, change="c", **sale | {"method": "airtel"}))
		self.assertNotIn("payments", self.sync(self.a, 4)["records"][0]["doc"])

	def test_purchases_and_expenses_are_shared_and_described(self):
		buy = {"supplier": "Shoprite", "reference": "7", "at": 5000, "owner": "Mary", "method": "cash", "cancelled": False, "lines": [{"code": "Coke", "name": "Coke", "uom": "Nos", "qty": 24, "cost": 900}]}
		spent = {"category": "Transport", "note": "Taxi", "amount": 5000, "at": 6000, "owner": "Mary", "method": "cash", "cancelled": True}
		self.assertEqual(len(self.sync(self.a, 0, change("p", kind="purchase", **buy), change("e", kind="expense", **spent))["accepted"]), 2)
		self.assertEqual([r["doc"] for r in self.sync(self.b)["records"]], [buy, spent])
		team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.a)}, "team")
		what = frappe.get_all("Mii Record", {"team": team}, pluck="what", order_by="rev")
		self.assertEqual(what, ["216.00, Mary: Shoprite 24 Coke", "50.00, Cancelled, Mary: Transport Taxi"])

	def test_an_older_version_of_the_app_keeps_part_payments_and_limits(self):
		part = [{"id": "p1", "method": "cash", "amount": 500, "at": 7, "by": "Mary", "cancelled": False}]
		sale = {"customer": "john", "lines": [{"code": "Coke", "name": "Coke", "uom": "Nos", "rate": 1500, "qty": 1}], "openedAt": 4, "owner": "Mary", "closedAt": 5, "settledAt": None, "method": "unpaid", "tax": 0}
		buy = {"supplier": "Shoprite", "reference": "", "at": 5000, "owner": "Mary", "method": "unpaid", "cancelled": False, "lines": []}
		self.sync(
			self.a, 0, change("S", kind="sale", **sale, payments=[], installments=part), change("P", kind="purchase", **buy, installments=part),
			change("john", kind="customer", name="John", limit=5000, days=14), change("Coke", low=5, orderQty=24),
		)  # fmt: skip
		self.sync(
			self.b, 0, change("S", rev=1, change="b", kind="sale", **sale | {"method": "airtel", "settledAt": 9}, payments=[]), change("P", rev=2, change="b", kind="purchase", **buy | {"cancelled": True}),
			change("john", rev=3, change="b", kind="customer", name="John B"), change("Coke", rev=4, change="b", price=2),
		)  # fmt: skip
		docs = [r["doc"] for r in self.sync(self.a, 4)["records"]]
		self.assertEqual([docs[0]["installments"], docs[1]["installments"]], [part, part])
		self.assertEqual((docs[2]["limit"], docs[2]["days"], docs[3]["low"], docs[3]["orderQty"]), (5000, 14, 5, 24))
		team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.a)}, "team")
		self.sync(self.a, 8, change("S2", kind="sale", **sale, installments=part))
		self.assertIn("Partly paid", frappe.db.get_value("Mii Record", {"team": team, "record_id": "S2"}, "what"))

	def test_counts_losses_suppliers_and_photos_are_shared_in_pages_a_phone_can_take(self):
		count = {"owner": "Mary", "madeAt": 5000, "at": None, "state": "WAITING", "note": "", "decidedBy": "", "decidedAt": None, "lines": [{"code": "Coke", "qty": 0, "at": 5000}]}
		loss = {"code": "Coke", "name": "Coke", "qty": 2, "reason": "Expired", "note": "", "cost": 900, "at": 6000, "owner": "Mary", "cancelled": False}
		back = {"purchase": "P", "supplier": "Metro", "at": 6000, "owner": "Mary", "method": "unpaid", "cancelled": False, "lines": [{"code": "Coke", "name": "Coke", "uom": "Nos", "qty": 1, "cost": 900}]}
		self.sync(self.a, 0, change("C", kind="count", **count), change("L", kind="loss", **loss), change("R", kind="return", **back), change("Metro", kind="supplier", name="Metro", phone="", email="", note=""))
		team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.a)}, "team")
		what = frappe.get_all("Mii Record", {"team": team}, pluck="what", order_by="rev")
		self.assertEqual(what, ["Waiting, Mary: 0 Coke", "2 Coke, Mary: Expired", "9.00, Mary: Metro 1 Coke", "Metro"])
		for i in range(6):
			self.sync(self.a, 4, change(f"F{i}", kind="photo", of="P", image="x" * 90_000, at=7000))
		with patch.object(api, "MAX_PAGE", 200_000):
			seen, cursor, more = [], 0, True
			while more:
				page = self.sync(self.b, cursor)
				self.assertLessEqual(sum(len(r["doc"].get("image", "")) for r in page["records"]), 200_000)
				seen += [r["id"] for r in page["records"]]
				cursor, more = page["cursor"], page["more"]
		self.assertEqual(seen, ["C", "L", "R", "Metro", *(f"F{i}" for i in range(6))])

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
		self.assertEqual(api.read_report(id=kept["id"]), {"sealed": "AAAA/+8=", "version": 0})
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


	def test_a_live_bill_changes_behind_its_link(self):
		kept = api.keep_report(sealed="AAAA")
		id, stop = kept["id"], kept["stop"]
		frappe.db.set_value("Mii Report", id, "expires", frappe.utils.add_days(frappe.utils.now_datetime(), 1))
		self.assertEqual(api.change_report(id=id, stop=stop, sealed="BBBB"), {"version": 1})
		self.assertEqual(api.read_report(id=id), {"sealed": "BBBB", "version": 1})
		self.assertEqual(api.read_report(id=id, have=1), {"same": True, "version": 1})
		self.assertEqual(api.read_report(id=id, have="0")["sealed"], "BBBB")
		self.assertGreater(frappe.db.get_value("Mii Report", id, "expires"), frappe.utils.add_days(frappe.utils.now_datetime(), 29))
		for wrong in ({"stop": "other"}, {"stop": None}, {"id": None}, {"id": "nothere"}):
			self.assertEqual(api.change_report(**{"id": id, "stop": stop, "sealed": "CCCC"} | wrong)["error"], "gone")
		self.assertEqual(api.change_report(id=id, stop=stop, sealed="<b>")["error"], "report")
		api.stop_report(id=id, stop=stop)
		self.assertEqual(api.change_report(id=id, stop=stop, sealed="CCCC")["error"], "gone")


PDF = base64.b64encode(b"%PDF-1.4 test").decode()


class TestEmail(IntegrationTestCase):
	"""Nothing leaves here: what would go to the mail server is caught."""

	def setUp(self):
		self.token = api.start(shop="Mary & Sons", phone="Till", currency="ZMW")["token"]
		self.team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.token)}, "team")
		line = {"code": "Coke", "name": "Coke", "uom": "Nos", "rate": 150000, "qty": 1}
		sale = lambda who, **more: {"customer": who, "lines": [line], "openedAt": 1, "closedAt": 1, "method": "unpaid", "settledAt": None, "tax": 0, **more}  # noqa: E731
		as_phone(self.token, api.sync, changes=[
			change("john", kind="customer", name="John <b>", email="john@example.com"), change("jane", kind="customer", name="Jane", email=""),
			change("bad", kind="customer", name="Bad", email="a@example.com, b@example.com"),
			change("S1", kind="sale", **sale("john")), change("S2", kind="sale", **sale("john")), change("S3", kind="sale", **sale("jane")), change("S4", kind="sale", **sale("bad")),
			change("S5", kind="sale", **sale("john", method="cash")),
		])  # fmt: skip
		self.sent = []
		self.set_up(**mail.TEMPLATES, **mail.LIMITS, email_account=None, email_paused=0)
		self.can_send = patch.object(mail, "can_send", lambda: True)
		for target in (self.can_send, patch.object(frappe, "sendmail", lambda **mail: self.sent.append(mail))):
			target.start()
			self.addCleanup(target.stop)

	def bill(self, key="k1", customer="john", sales=("S1",), pdf=PDF, message="Here is\nyour <bill>."):
		return {"key": key, "customer": customer, "sales": list(sales), "message": message, "pdf": pdf}

	def email(self, *bills):
		return as_phone(self.token, api.email_bills, bills=list(bills))

	def test_each_customer_gets_their_own(self):
		answer = self.email(self.bill(sales=("S1", "S2")), self.bill("k2", "jane", ("S3",)), self.bill("k3", "bad", ("S4",)), self.bill("k4", sales=("S5",)))
		self.assertEqual([r["sent"] for r in answer["results"]], [True, False, False, True])
		self.assertIn("no e-mail address", answer["results"][1]["message"])
		self.assertEqual([m["recipients"] for m in self.sent], [["john@example.com"], ["john@example.com"]])
		self.assertEqual([m["subject"] for m in self.sent], ["Your bills from Mary & Sons", "Your receipt from Mary & Sons"])
		text = self.sent[0]["message"]
		self.assertIn("Hello John &lt;b&gt;,", text)
		self.assertIn("Here is<br>your &lt;bill&gt;.", text)
		self.assertIn("To pay: ZMW 3,000.00", text)
		self.assertIn("Paid: ZMW 1,500.00", self.sent[1]["message"])
		self.assertEqual(self.sent[0]["attachments"], [{"fname": "bills.pdf", "fcontent": b"%PDF-1.4 test"}])

	def test_a_bill_that_is_partly_paid_asks_for_the_rest(self):
		line = {"code": "Coke", "name": "Coke", "uom": "Nos", "rate": 150000, "qty": 1}
		part = [{"id": "p", "method": "cash", "amount": 50000, "at": 2, "by": "M", "cancelled": False}, {"id": "q", "method": "cash", "amount": 9, "at": 2, "by": "M", "cancelled": True}]
		as_phone(self.token, api.sync, changes=[change("S6", kind="sale", customer="john", lines=[line], openedAt=1, closedAt=1, method="unpaid", settledAt=None, tax=0, installments=part)])
		self.assertTrue(self.email(self.bill(sales=["S6"]))["results"][0]["sent"])
		self.assertIn("1,000.00", self.sent[0]["message"])

	def test_a_lost_answer_does_not_send_twice(self):
		for _ in range(2):
			self.assertTrue(self.email(self.bill())["results"][0]["sent"])
		self.assertEqual(len(self.sent), 1)
		# The key only counts within the shop that gave it.
		self.assertEqual(frappe.db.count("Mii Delivery", {"team": self.team}), 1)

	def test_one_that_fails_can_go_later_and_does_not_hold_up_the_others(self):
		real = frappe.sendmail
		with patch.object(frappe, "sendmail", side_effect=[ValueError("down"), None]):
			results = self.email(self.bill("k1"), self.bill("k2"))["results"]
		self.assertEqual([(r["sent"], r.get("wait")) for r in results], [(False, True), (True, None)])
		self.assertIs(frappe.sendmail, real)
		self.assertTrue(self.email(self.bill("k1"))["results"][0]["sent"])
		self.assertEqual(len(self.sent), 1)

	def test_nobody_gets_the_bill_of_someone_else(self):
		for wrong in (self.bill(customer="jane"), self.bill(sales=("S1", "S3")), self.bill(sales=("S9",)), self.bill(customer="nobody"), self.bill(sales=()), self.bill(sales=(None,))):
			self.assertFalse(self.email(wrong)["results"][0]["sent"])
		for pdf in ("", None, "no base64!", base64.b64encode(b"<html>").decode(), base64.b64encode(b"%PDF-" + b"x" * 300_000).decode()):
			self.assertFalse(self.email(self.bill(pdf=pdf))["results"][0]["sent"])
		other = api.start(shop="Other", phone="Till")["token"]
		self.assertFalse(as_phone(other, api.email_bills, bills=[self.bill()])["results"][0]["sent"])
		self.assertEqual(self.sent, [])

	def set_up(self, **values):
		doc = frappe.get_doc("Mii Settings")
		doc.update(values)
		doc.save()
		return doc

	def test_every_shop_may_but_not_without_end(self):
		self.assertTrue(as_phone(self.token, api.sync)["settings"]["email"])
		self.set_up(shop_limit=2)
		results = self.email(*[self.bill(f"k{i}") for i in range(3)])["results"]
		self.assertEqual([r["sent"] for r in results], [True, True, False])
		for bills in (None, [], "x", ["x"], [self.bill()] * 51):
			self.assertEqual(as_phone(self.token, api.email_bills, bills=bills)["error"], "email")
		self.assertEqual(as_phone("made-up", api.email_bills, bills=[self.bill()])["error"], "removed")
		# A shop that misuses it can be stopped, and only that one.
		manage.stop_email(self.team)
		self.assertEqual(self.email(self.bill("k9"))["error"], "email")
		self.assertFalse(as_phone(self.token, api.sync)["settings"]["email"])
		other = api.start(shop="Other", phone="Till")["token"]
		self.assertTrue(as_phone(other, api.sync)["settings"]["email"])

	def test_a_new_shop_and_all_shops_together_have_a_limit_too(self):
		self.set_up(shop_limit=200, total_limit=2000)
		self.assertEqual(mail.left(self.team)[0], mail.FIRST_DAY)
		frappe.db.set_value("Mii Team", self.team, "creation", "2026-01-01")
		self.assertEqual(mail.left(self.team)[0], 200)
		self.set_up(total_limit=frappe.db.count("Mii Delivery") + 1)
		results = self.email(self.bill("k1"), self.bill("k2"))["results"]
		self.assertEqual([r["sent"] for r in results], [True, False])
		self.assertIn("This server", results[1]["message"])
		for field in mail.MOST:
			for wrong in (-1, mail.MOST[field] + 1):
				self.assertRaises(frappe.ValidationError, self.set_up, **{field: wrong})

	def test_the_server_decides_once_for_all_whether_it_sends(self):
		self.can_send.stop()
		try:
			frappe.db.set_value("Email Account", {"enable_outgoing": 1}, {"enable_outgoing": 0, "default_outgoing": 0})
			with patch.dict(frappe.local.conf, {"mail_server": None}):
				self.assertFalse(mail.can_send())
			with patch.dict(frappe.local.conf, {"mail_server": "localhost"}):
				self.assertTrue(mail.can_send())
				self.set_up(email_paused=1)
				self.assertEqual(self.email(self.bill())["error"], "email")
				self.assertIsNone(manage.email_state()["from"])
		finally:
			self.can_send.start()

	def test_the_templates_are_used_and_always_end_with_mii(self):
		self.set_up(bill_subject="{shop}: {total}", bill_message="<h1>{customer}</h1><script>alert(1)</script><p onclick='x()'>{message} {what}</p>", receipt_message=" ")
		self.assertTrue(self.email(self.bill(message="{shop} <b>"))["results"][0]["sent"])
		(sent,) = self.sent
		self.assertEqual(sent["subject"], "Mary & Sons: ZMW 1,500.00")
		self.assertIn("<h1>John &lt;b&gt;</h1><p>{shop} &lt;b&gt; bill</p>", sent["message"])
		self.assertIn('Mary &amp; Sons sent this with <a href="https://mii.bantoo.app"', sent["message"])
		self.assertEqual(frappe.db.get_single_value("Mii Settings", "receipt_message"), mail.TEMPLATES["receipt_message"])
		for wrong in ("<p>{secret}</p>", '<a href="https://example.com/{customer}">x</a>'):
			self.assertRaises(frappe.ValidationError, self.set_up, bill_message=wrong)
			self.assertRaises(frappe.ValidationError, manage.preview_email, "bill", "", wrong)
		seen = manage.preview_email("receipt", "Thanks, {customer}", "")
		self.assertEqual(seen["subject"], "Thanks, Mary Banda")
		self.assertIn("Paid: ZMW 1,250.00", seen["message"])
		self.assertIn("Mii POS</a>", seen["message"])
		self.assertEqual(len(self.sent), 1)
		with self.set_user("test@example.com"):
			for method, args in ((manage.preview_email, ("bill",)), (manage.stop_email, (self.team,)), (manage.email_state, ())):
				self.assertRaises(frappe.PermissionError, method, *args)

	def test_a_real_queue_takes_it(self):
		patch.stopall()
		looks = patch("frappe.email.email_body.inline_style_in_html", lambda html, **_: html)  # needs built files, which a test site has not
		looks.start()
		self.addCleanup(looks.stop)
		account = {"doctype": "Email Account", "email_account_name": "Mii test", "email_id": "till@example.com", "enable_outgoing": 1, "default_outgoing": 1, "smtp_server": "localhost", "awaiting_password": 1}
		frappe.db.set_value("Email Account", {"default_outgoing": 1}, "default_outgoing", 0)
		doc = frappe.get_doc(account)
		doc.flags.ignore_validate = True
		doc.insert(ignore_permissions=True)
		self.assertTrue(self.email(self.bill("queue"))["results"][0]["sent"])
		queued = frappe.get_last_doc("Email Queue")
		self.assertIn("Mii POS", queued.message)
		self.assertEqual([r.recipient for r in queued.recipients], ["john@example.com"])
		self.assertEqual(queued.status, "Not Sent")
		self.assertIn("bill.pdf", queued.message)
		# Another account than the default one can be chosen for Mii alone.
		other = frappe.get_doc(account | {"email_account_name": "Mii bills", "email_id": "bills@example.com", "default_outgoing": 0})
		other.flags.ignore_validate = True
		other.insert(ignore_permissions=True)
		self.set_up(email_account="Mii bills")
		self.assertEqual(manage.email_state()["from"], "bills@example.com")
		self.assertTrue(self.email(self.bill("other"))["results"][0]["sent"])
		self.assertEqual(frappe.get_last_doc("Email Queue").email_account, "Mii bills")
