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

	def find(self, person=None):
		return {id: r.rev for id, r in manage._docs(self.team, "sale")["sale"].items() if not person or r.doc["owner"] == person}

	def delete(self, sales=None, confirm="Test shop", **how):
		return manage.delete(self.team, *self.how(sales, how), confirm=confirm)

	def preview(self, sales=None, **how):
		return manage.preview(self.team, *self.how(sales, how))

	def how(self, sales, how):
		more = [how.pop("with_sales", 0), how.pop("users", 0), how.pop("phones", None)]
		return ({"sale": sales or {}, **how}, manage.shop_data(self.team)["upto"], *more)

	def test_one_record_deleted_in_the_list_leaves_the_phones_too(self):
		at = lambda id: frappe.db.get_value("Mii Record", {"team": self.team, "record_id": id})  # noqa: E731
		self.assertEqual(frappe.db.get_value("Mii Record", at("test2"), "what"), "30.00, Unpaid, Tester: 2 Coke")
		before, cursor = self.docs(), self.sync()["cursor"]
		for id in ("walk-in", "Coke", "john", "o1"):
			self.assertRaises(frappe.ValidationError, frappe.delete_doc, "Mii Record", at(id))
		frappe.delete_doc("Mii Record", at("test1"))
		news = {r["id"]: r["doc"] for r in self.sync(cursor)["records"]}
		self.assertTrue(news.pop("test1")["deleted"])
		self.assertEqual([d["qty"] for d in news.values()], [2]) # its stock
		self.assertRaises(frappe.ValidationError, frappe.delete_doc, "Mii Record", at("test1"))
		frappe.delete_doc("Mii Record", at("john"))
		self.assertEqual(frappe.get_all("Mii Record", {"team": self.team, "gone": 1}, pluck="what", order_by="rev"), ["30.00, Paid, Tester: 2 Bread", "John"])
		first, second = frappe.get_all("Mii Deletion", {"team": self.team}, pluck="name", order_by="creation")
		copies = lambda: frappe.db.count("Deleted Document", {"deleted_doctype": "Mii Record", "deleted_name": at("test1")})  # noqa: E731
		self.assertEqual(copies(), 1)
		manage.put_back(first)
		self.assertEqual(copies(), 0)
		manage.put_back(second)
		after = self.docs()
		self.assertEqual({id: after[id] for id in before}, before)
		self.assertFalse(frappe.db.exists("Mii Record", {"team": self.team, "gone": 1}))
		frappe.delete_doc("Mii Record", at("test1"))
		manage.delete_for_good(frappe.get_last_doc("Mii Deletion", {"status": "Can be put back"}).name, "Test shop")
		self.assertFalse(frappe.db.exists("Deleted Document", {"deleted_doctype": "Mii Record", "deleted_name": at("test1")}))

	def test_only_the_chosen_goes_and_can_be_put_back(self):
		before, cursor = self.docs(), self.sync()["cursor"]
		chosen = self.find(person="Tester")
		kinds = {"item": "all", "customer": ["john", "walk-in"], "method": ["cash"]}
		plan = self.preview(chosen, **kinds)
		self.assertEqual(plan["what"], "2 sales, 1 item, 1 customer, 1 stock count (sales of 60.00)")
		self.assertEqual((plan["names"], plan["kept"], plan["more_sales"]), (["Bread", "John"], ["Coke", "Cash"], 0))
		self.assertEqual(self.docs(), before)
		deletion = self.delete(chosen, **kinds)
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
		deletion = self.delete(chosen)
		self.assertEqual((self.stock("Tea"), self.stock("Pie")), (10, 8))  # the pies were counted after the sale
		manage.put_back(deletion)
		self.assertEqual((self.stock("Tea"), self.stock("Pie")), (8, 8))
		self.delete(self.find(person="Mary"))
		self.assertEqual(self.stock("Tea"), 10)
		# A phone sold more on it meanwhile, so the sale comes back and takes its items again.
		rev = next(r["rev"] for r in self.sync()["records"] if r["id"] == "tea")
		cursor = self.sync()["cursor"]
		self.sync(0, sale("tea", rev, owner="Mary", code="Tea"))
		self.assertEqual(self.stock("Tea"), 8)
		self.assertEqual(sum(r["kind"] == "move" for r in self.sync(cursor)["records"]), 1)
		# With all stock records gone there is nothing to give back to.
		self.delete(self.find(), stock="all")
		self.assertFalse([r for r in self.sync()["records"] if r["kind"] in ("opening", "move") and not r["doc"].get("deleted")])

	def test_an_item_goes_with_the_sales_that_have_it_if_asked(self):
		data = manage.shop_data(self.team)
		self.assertEqual([(i["name"], i["sales"]) for i in data["item"]], [("Bread", 1), ("Coke", 2)])
		self.assertEqual(([c["name"] for c in data["customer"]], data["sales"], len(data["phones"])), (["John"], 3, 1))
		self.assertEqual((self.preview(item=["Coke"])["count"], self.preview(item=["Coke"])["kept"]), (0, ["Coke"]))
		plan = self.preview(item=["Coke"], with_sales=1)
		self.assertEqual((plan["what"], plan["more_sales"], plan["kept"]), ("2 sales, 1 item, 1 stock count (sales of 60.00)", 2, []))
		self.delete(item=["Coke"], with_sales=1)
		self.assertEqual(list(self.find()), ["test1"])

	def test_everything_goes_except_what_came_after_the_page_was_opened(self):
		upto = manage.shop_data(self.team)["upto"]
		everything = {kind: "all" for kind in ("sale", "item", "customer", "method", "stock")}
		self.sync(0, sale("new", owner="Mary"), change("m9", kind="move", code="Coke", qty=-2, at=1000))
		self.assertEqual(manage.preview(self.team, everything, upto)["kept"], ["Coke", "Cash"])
		before = self.docs()
		deletion = manage.delete(self.team, everything, upto, confirm="Test shop")
		left = {id for id, doc in self.docs().items() if not doc.get("deleted")}
		self.assertEqual(left, {"walk-in", "Coke", "cash", "new", "m9"})
		manage.put_back(deletion)
		self.assertEqual(self.docs(), before)

	def test_users_go_from_the_phones_that_stay_and_a_phone_can_be_cut_off(self):
		b = api.join(code=as_phone(self.a, api.invite)["code"], phone="Waiter")["token"]
		waiter = next(p["id"] for p in manage.shop_data(self.team)["phones"] if p["name"] == "Waiter")
		self.assertIsNone(self.sync()["forget_users"])
		self.assertEqual(self.preview(users=1, phones=[waiter])["what"], "all users on 1 phone, 1 phone cut off")
		deletion = self.delete(users=1, phones=[waiter, "not a phone"])
		self.assertEqual(self.sync()["forget_users"], deletion)
		self.assertEqual(as_phone(b, api.sync)["error"], "removed")
		self.assertRaises(frappe.ValidationError, manage.put_back, deletion)
		c = api.join(code=as_phone(self.a, api.invite)["code"], phone="New")["token"]
		self.assertIsNone(as_phone(c, api.sync)["forget_users"])
		self.assertRaises(frappe.ValidationError, self.delete)

	def test_what_a_phone_changed_meanwhile_is_left_alone(self):
		chosen = self.find(person="Tester")
		self.sync(0, sale("test1", chosen["test1"], owner="Tester", customer="walk-in"))
		self.assertEqual(self.preview(chosen)["count"], 1)
		deletion = self.delete(chosen)
		self.assertEqual(sorted(self.find()), ["real", "test1"])
		# Made again on a phone after the deletion: putting back does not overwrite it.
		rev = next(r["rev"] for r in self.sync()["records"] if r["id"] == "test2")
		self.sync(0, sale("test2", rev, owner="Mary"))
		self.assertEqual(manage.put_back(deletion), 0)
		self.assertEqual(self.docs()["test2"]["owner"], "Mary")

	def test_it_needs_the_shops_name_and_a_system_manager(self):
		chosen = self.find()
		self.assertRaises(frappe.ValidationError, self.delete, chosen, "Another")
		frappe.set_user("Guest")
		for method, args in ((manage.shop_data, [self.team]), (manage.delete, [self.team, {"sale": chosen}]), (manage.join_code, [self.team]), (manage.delete_shop, [self.team, "Test shop"]), (manage.put_back, ["x"]), (manage.delete_for_good, ["x", "Test shop"]), (manage.preview, [self.team])):  # fmt: skip
			self.assertRaises(frappe.PermissionError, method, *args)
		frappe.set_user("Administrator")
		self.assertEqual(self.find(), chosen)

	def test_for_good_keeps_no_copy(self):
		deletion = self.delete(self.find(person="Tester"), stock="all")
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

	def test_purchases_go_with_the_stock_and_petty_cash_by_itself(self):
		buy = {"supplier": "", "at": 1, "owner": "Mary", "method": "airtel", "cancelled": False, "lines": [{"code": "Coke", "name": "Coke", "qty": 2, "cost": 5}]}
		self.sync(
			0, change("p1", kind="purchase", **buy), change("P-p1-0", kind="move", code="Coke", qty=2, at=1),
			change("x1", kind="expense", category="Food", note="", amount=5, at=1, owner="Mary", method="cash", cancelled=False),
			change("airtel", kind="method", type="MOBILE", network="Airtel", number="1"),
			sale("split", owner="Mary", payments=[{"method": "cash", "amount": 1000}, {"method": "airtel", "amount": 2000}]),
		)  # fmt: skip
		self.assertEqual(self.preview({}, method=["airtel"])["kept"], ["Airtel 1"])  # the split sale needs it
		self.assertEqual(self.preview({}, expense="all")["what"], "1 petty cash expense")
		self.assertIn("1 purchase", self.preview({}, stock="all")["what"])
		deletion = self.delete({}, stock="all", expense="all")
		gone = {r["id"] for r in self.sync()["records"] if r["doc"].get("deleted")}
		self.assertTrue({"p1", "P-p1-0", "x1"} <= gone)
		manage.put_back(deletion)
		self.assertFalse([r for r in self.sync()["records"] if r["doc"].get("deleted")])

	def test_shifts_and_taxes_can_be_deleted(self):
		self.sync(0, change("t", kind="tax", name="VAT", rate=1600), change("s", kind="shift", owner="Adam"))
		self.assertEqual(self.preview(shift="all")["what"], "1 shift")
		deletion = self.delete(shift="all", tax="all")
		self.assertTrue(self.docs()["t"]["deleted"] and self.docs()["s"]["deleted"])
		manage.put_back(deletion)
		self.assertEqual(self.docs()["t"], {"name": "VAT", "rate": 1600})
