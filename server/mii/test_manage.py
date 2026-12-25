import frappe
from frappe.tests import IntegrationTestCase

from mii import api, manage
from mii.test_api import as_phone, change


def sale(id, rev=0, owner="Adam", customer="walk-in", method="cash", at=1000, code="Coke", **more):
	line = {"code": code, "name": code, "uom": "Nos", "rate": 1500, "qty": 2}
	doc = {"customer": customer, "openedAt": at, "owner": owner, "closedAt": at, "method": method, "settledAt": None, "lines": [line]}
	return change(id, rev, kind="sale", change=f"{id}-{rev}", **(doc | more))


class TestManage(IntegrationTestCase):
	def setUp(self):
		frappe.set_user("Administrator")
		self.a = api.start(shop="Test shop", phone="Till")["token"]
		self.team = frappe.db.get_value("Mii Phone", {"token_hash": api._hash(self.a)}, "team")
		self.sync(
			0, change("walk-in", kind="customer", name="Walk-in"), change("john", kind="customer", name="John"),
			change("Coke", name="Coke", disabled=False), change("Bread", name="Bread", disabled=False),
			change("cash", kind="method", type="CASH", disabled=False), change("o1", kind="opening", code="Coke", qty=5),
			change("o2", kind="opening", code="Bread", qty=5),
			sale("real"), sale("test1", owner="Tester", at=5000, code="Bread", customer="john"), sale("test2", owner="Tester", method="unpaid", at=6000),
		)  # fmt: skip

	def sync(self, cursor=0, *changes):
		return as_phone(self.a, api.sync, cursor=cursor, changes=list(changes))

	def docs(self):
		return {r["id"]: r["doc"] for r in self.sync()["records"]}

	def find(self, **how):
		return {s["id"]: s["rev"] for s in manage.find_sales(self.team, **how)["sales"]}

	def test_sales_are_found_by_period_person_and_status(self):
		self.assertEqual(list(self.find()), ["test2", "test1", "real"])
		self.assertEqual(list(self.find(person="Tester", status="Paid")), ["test1"])
		self.assertEqual(list(self.find(start=5000, end=6000)), ["test1"])
		self.assertEqual(list(self.find(status="Unpaid")), ["test2"])
		self.assertEqual(manage.find_sales(self.team)["people"], ["Adam", "Tester"])

	def test_only_the_chosen_goes_and_can_be_put_back(self):
		before, cursor = self.docs(), self.sync()["cursor"]
		chosen = self.find(person="Tester")
		kinds = ["item", "customer", "method"]
		self.assertEqual(manage.preview(self.team, chosen, kinds)["what"], "2 sales, 1 item, 1 customer, 1 stock count (sales of K60.00)")
		self.assertEqual(manage.preview(self.team, chosen, kinds)["names"], ["Bread", "John"])
		self.assertEqual(self.docs(), before)
		deletion = manage.delete(self.team, chosen, kinds, "Test shop")
		news = {r["id"]: r["doc"] for r in self.sync(cursor)["records"]}
		self.assertEqual(set(news), {"test1", "test2", "Bread", "john", "o2", back := f"B-test2-{deletion}-0"})
		self.assertEqual(news.pop(back), {"code": "Coke", "qty": 2, "at": 6000})
		self.assertTrue(all(d["deleted"] for d in news.values()))
		self.assertEqual((news["test1"]["lines"], news["Bread"]["disabled"]), ([], True))
		self.assertEqual(list(self.find()), ["real"])
		manage.put_back(deletion)
		after = self.docs()
		self.assertEqual(after.pop(back)["qty"], 0)
		self.assertEqual(after, before)
		self.assertRaises(frappe.ValidationError, manage.put_back, deletion)

	def stock(self, code):
		"""What a phone works out: the last count, and what moved since."""
		docs = {kind: [r["doc"] for r in self.sync()["records"] if r["kind"] == kind and r["doc"]["code"] == code] for kind in ("opening", "move")}
		count = max(docs["opening"], key=lambda d: d["at"])
		return count["qty"] + sum(d["qty"] for d in docs["move"] if d["at"] >= count["at"])

	def test_the_stock_of_a_deleted_sale_comes_back(self):
		self.sync(
			0, change("c1", kind="opening", code="Tea", qty=10, at=1), change("c2", kind="opening", code="Pie", qty=8, at=9000),
			change("Tea", name="Tea", disabled=False), change("Pie", name="Pie", disabled=False),
			sale("tea", owner="Mary", code="Tea"), change("m1", kind="move", code="Tea", qty=-2, at=1000),
			sale("pie", owner="Mary", code="Pie"), change("m2", kind="move", code="Pie", qty=-2, at=1000),
		)  # fmt: skip
		self.assertEqual((self.stock("Tea"), self.stock("Pie")), (8, 8))
		chosen = self.find(person="Mary")
		deletion = manage.delete(self.team, chosen, None, "Test shop")
		self.assertEqual((self.stock("Tea"), self.stock("Pie")), (10, 8))  # the pies were counted after the sale
		manage.put_back(deletion)
		self.assertEqual((self.stock("Tea"), self.stock("Pie")), (8, 8))
		manage.delete(self.team, self.find(person="Mary"), None, "Test shop")
		self.assertEqual(self.stock("Tea"), 10)
		# A phone sold more on it meanwhile, so the sale comes back and takes its items again.
		rev = next(r["rev"] for r in self.sync()["records"] if r["id"] == "tea")
		cursor = self.sync()["cursor"]
		self.sync(0, sale("tea", rev, owner="Mary", code="Tea"))
		self.assertEqual(self.stock("Tea"), 8)
		self.assertEqual(sum(r["kind"] == "move" for r in self.sync(cursor)["records"]), 1)
		# With all stock records gone there is nothing to give back to.
		manage.delete(self.team, self.find(), ["stock"], "Test shop")
		self.assertFalse([r for r in self.sync()["records"] if r["kind"] in ("opening", "move") and not r["doc"].get("deleted")])

	def test_what_a_phone_changed_meanwhile_is_left_alone(self):
		chosen = self.find(person="Tester")
		self.sync(0, sale("test1", chosen["test1"], owner="Tester", customer="walk-in"))
		self.assertEqual(manage.preview(self.team, chosen)["changed"], 1)
		deletion = manage.delete(self.team, chosen, None, "Test shop")
		self.assertEqual(sorted(self.find()), ["real", "test1"])
		# Made again on a phone after the deletion: putting back does not overwrite it.
		rev = next(r["rev"] for r in self.sync()["records"] if r["id"] == "test2")
		self.sync(0, sale("test2", rev, owner="Mary"))
		self.assertEqual(manage.put_back(deletion), 0)
		self.assertEqual(self.docs()["test2"]["owner"], "Mary")

	def test_it_needs_the_shops_name_and_a_system_manager(self):
		chosen = self.find()
		self.assertRaises(frappe.ValidationError, manage.delete, self.team, chosen, None, "Another")
		frappe.set_user("Guest")
		for method, args in ((manage.find_sales, [self.team]), (manage.delete, [self.team, chosen, None, "Test shop"]), (manage.join_code, [self.team]), (manage.delete_shop, [self.team, "Test shop"]), (manage.put_back, ["x"]), (manage.delete_for_good, ["x", "Test shop"]), (manage.preview, [self.team])):  # fmt: skip
			self.assertRaises(frappe.PermissionError, method, *args)
		frappe.set_user("Administrator")
		self.assertEqual(self.find(), chosen)

	def test_for_good_keeps_no_copy(self):
		deletion = manage.delete(self.team, self.find(person="Tester"), ["stock"], "Test shop")
		manage.delete_for_good(deletion, "Test shop")
		self.assertFalse(frappe.db.sql("select 1 from `tabMii Record` where team = %s and `before` is not null", self.team))
		self.assertRaises(frappe.ValidationError, manage.put_back, deletion)
		self.assertEqual(list(self.find()), ["real"])

	def test_a_whole_shop_goes_and_comes_back(self):
		before = self.docs()
		deletion = manage.delete_shop(self.team, "Test shop")
		self.assertEqual(self.sync()["error"], "removed")
		self.assertRaises(frappe.ValidationError, manage.join_code, self.team)
		manage.put_back(deletion)
		self.assertEqual(self.docs(), before)
		manage.delete_for_good(manage.delete_shop(self.team, "Test shop"), "Test shop")
		for doctype in ("Mii Record", "Mii Phone", "Mii Deletion"):
			self.assertFalse(frappe.db.exists(doctype, {"team": self.team}))
		self.assertFalse(frappe.db.exists("Mii Team", self.team))

	def test_a_lost_shop_comes_back_with_its_recovery_code_or_from_here(self):
		self.assertIsNone(as_phone(self.a, api.phones)["recovery"])
		first = as_phone(self.a, api.recovery)["code"]
		code = as_phone(self.a, api.recovery)["code"]
		self.assertIsNotNone(as_phone(self.a, api.phones)["recovery"])
		self.assertEqual(api.join(code=first, phone="New")["error"], "code")
		for given in (code, f"{code[:4]}-{code[4:8]} {code[8:]}".lower(), manage.join_code(self.team)["code"]):
			token = api.join(code=given, phone="New")["token"]
			self.assertEqual(len(as_phone(token, api.sync)["records"]), 10)
		self.assertEqual(api.join(code="A" * 16, phone="New")["error"], "code")
		manage.delete_shop(self.team, "Test shop")
		self.assertEqual(api.join(code=code, phone="New")["error"], "code")
