"""Sends what a shop spends to its own Fi, the app that keeps its receipts and books.

Nothing goes there until an admin connects it with a one-time link that they make in Fi. This server sends, and not the phones, so
it happens once however many phones a shop has. Each record has an id in Fi that follows from its id here. Fi changes the
record with that id instead of adding another, so a lost answer, another try or a second connection never makes a second one.

An expense is one receipt there. A purchase is one invoice, less what went back to the supplier, and its payments are
written on it. They are never records of their own, or the same money would count twice. What is cancelled here goes there.

Sales are not sent, because all that Fi has in receipts is spending. An admin can send the sums of a day, week or month,
which Fi keeps apart from them.
"""

import hashlib
import json
import uuid
from datetime import datetime
from urllib.parse import parse_qs, urlsplit
from zoneinfo import ZoneInfo

import frappe
import requests
from frappe.utils import add_to_date, now_datetime
from frappe.utils.password import remove_encrypted_password

from mii import erpnext
from mii.erpnext import Rejected, Unreachable

KINDS = ("expense", "purchase")
USES = {*KINDS, "return", "method"}  # a change of any of these can change what Fi should have
OURS = uuid.UUID("6b0f3c0e-5a43-4c8e-9d1f-0d2a8c5b7e20")  # what the ids in Fi are made from; never change it
GONE = "gone"
BATCH = 60
HOW = {"CASH": "Cash", "MOBILE": "Mobile money", "BANK": "Bank or card"}
SUMS = {
	"charged": "charged", "tax": "taxAmount", "sales": "sales", "salesWithoutCost": "salesWithoutCost", "costOfGoods": "costOfGoods", "grossProfit": "grossProfit",
	"expenses": "expenses", "stockLosses": "stockLosses", "leftAfterExpenses": "leftAfterExpenses", "received": "received", "owed": "owed", "stockValue": "stockValue",
	"cashDifference": "cashDifference",
}  # fmt: skip


class Site:
	"""One Fi, spoken to with one user's key."""

	def __init__(self, url, key=None, secret=None):
		self.url = url
		self.session = requests.Session()
		self.session.trust_env = False
		self.session.headers["Accept"] = "application/json"
		if key:
			self.session.headers["Authorization"] = f"token {key}:{secret}"
		self.session.mount("https://", erpnext.PublicAdapter())

	def call(self, method, missing_ok=False, **body):
		host = urlsplit(self.url).hostname
		try:
			r = self.session.post(f"{self.url}/api/method/fi.api.{method}", json=body, timeout=(10, 40), allow_redirects=False)
		except requests.RequestException:
			raise Unreachable(f"{host} does not answer. Check the address.") from None
		if r.status_code == 401:
			raise Unreachable("Fi did not accept this connection. Make a new link in Fi and connect again.")
		if r.status_code in (429, 502, 503, 504) or 300 <= r.status_code < 400:
			raise Unreachable(f"{host} is not ready ({r.status_code}).")
		try:
			answer = r.json()
		except ValueError:
			raise Unreachable("That address does not answer like Fi.") from None
		if missing_ok and r.status_code == 404 and answer.get("exc_type") == "DoesNotExistError":
			return None
		if not r.ok:
			raise Rejected(erpnext._reason(answer) or f"Fi answered with error {r.status_code}.")
		return answer.get("message")


def read_link(text):
	"""The address and the one-time code in a link that Fi made, as `fi://link?site=...&code=...` or a web address."""
	parts = urlsplit((text or "").strip() if isinstance(text, str) else "")
	asked = {k: v[0] for k, v in parse_qs(parts.query).items()}
	code, site = asked.get("code", ""), asked.get("site") or f"{parts.scheme}://{parts.netloc}"
	if not code.isalnum() or len(code) > 100:
		raise Rejected("Paste the whole link from Fi.")
	there = urlsplit(site if "://" in site else "https://" + site)
	local = frappe.conf.get("mii_test_fi")  # only ever set on a developer's own machine
	if local and site == local:
		return site, code
	if there.scheme != "https" or not there.hostname or "." not in there.hostname or there.username:
		raise Rejected("This link does not lead to a Fi on the internet.")
	return f"https://{there.hostname}" + (f":{there.port}" if there.port else ""), code


def connect(team, link, expenses, purchases, past, zone):
	"""Uses the link up, and keeps the key that Fi gives for it. The same Fi again goes on where it was."""
	url, code = read_link(link)
	try:
		said = Site(url).call("redeem_device_link", code=code)
	except Unreachable as e:
		raise Unreachable("This link was used already, or is older than 10 minutes. Make a new one in Fi.") if "did not accept" in str(e) else e from None
	if not isinstance(said, dict) or not said.get("api_key") or not said.get("api_secret"):
		raise Rejected("That address does not answer like Fi.")
	old = frappe.db.get_value("Mii Fi", team, ["url", "account", "since"], as_dict=True)
	same = bool(old and (old.url, old.account) == (url, said["user"]))
	now = int(datetime.now().timestamp() * 1000)
	if not same:
		forget(team)
	doc = frappe.get_doc("Mii Fi", team) if same else frappe.get_doc({"doctype": "Mii Fi", "team": team})
	doc.update({
		"url": url, "account": said["user"], "title": said.get("company_name") or said.get("full_name") or "", "api_key": said["api_key"], "api_secret": said["api_secret"],
		"time_zone": zone, "expenses": int(expenses), "purchases": int(purchases), "reports": int("business_reports" in (said.get("features") or [])),
		"since": 0 if past else old.since if same else now, "connected": 1, "seen": 0, "problem": None,
	})  # fmt: skip
	doc.save(ignore_permissions=True)
	soon(team)


def disconnect(team):
	"""Forgets the key. What was sent stays in Fi, and is remembered so that connecting the same Fi again adds nothing twice."""
	if frappe.db.exists("Mii Fi", team):
		doc = frappe.get_doc("Mii Fi", team)
		doc.update({"connected": 0, "api_key": None, "api_secret": None, "problem": None})
		doc.save(ignore_permissions=True)
		remove_encrypted_password("Mii Fi", team, "api_secret")


def forget(team):
	frappe.db.delete("Mii Fi Posting", {"team": team})
	if frappe.db.exists("Mii Fi", team):
		frappe.delete_doc("Mii Fi", team, ignore_permissions=True, force=True)


def id_there(*of):
	return str(uuid.uuid5(OURS, "/".join(of))).upper()


# What each record becomes


class Records:
	"""The records of a shop that Fi should know about."""

	def __init__(self, link):
		self.link, self.zone = link, ZoneInfo(link.time_zone)
		self.currency, self.shop = frappe.db.get_value("Mii Team", link.team, ["currency", "team_name"])
		rows = frappe.db.sql("select kind, record_id, data from `tabMii Record` where team = %s and kind in %s", (link.team, tuple(USES)), as_dict=True)
		self.docs = {kind: {} for kind in USES}
		for r in rows:
			self.docs[r.kind][r.record_id] = json.loads(r.data)
		self.returns = {}
		for r in self.docs["return"].values():
			if not r.get("cancelled") and not r.get("deleted"):
				self.returns.setdefault(r["purchase"], []).append(r)

	def date(self, at):
		return datetime.fromtimestamp(at / 1000, self.zone).strftime("%Y-%m-%d")

	def how(self, method):
		"""The kind of payment only. The shop's own numbers stay here."""
		return HOW.get(self.docs["method"].get(method, {}).get("type"), "Other")

	def all(self):
		"""What Fi should have, by kind and id, or None for what is cancelled."""
		for kind in KINDS:
			for id, doc in self.docs[kind].items() if self.link.get(f"{kind}s") else ():
				yield kind, id, doc["at"], None if doc.get("cancelled") or doc.get("deleted") else getattr(self, kind)(id, doc)

	def _record(self, kind, id, at, **values):
		return {
			"id": id_there(kind, id), "scope": "business", "status": "extracted", "confidenceScore": 1, "currency": self.currency, "transactionDate": self.date(at), **values,
		}  # fmt: skip

	def expense(self, id, e):
		amount = e["amount"] / 100
		return self._record(
			"expense", id, e["at"], documentType="receipt", merchant=e["category"], category=e["category"], total=amount, paymentMethod=self.how(e["method"]),
			notes="\n".join(t for t in (e.get("note"), f"Petty cash, from {self.shop}") if t), lineItems=[_line(e.get("note") or e["category"], 1, e["amount"])],
		)  # fmt: skip

	def purchase(self, id, p):
		back = self.returns.get(id, [])
		total = _sum(p["lines"])
		net = total - sum(_sum(r["lines"]) for r in back)
		if net <= 0 and back:
			return None  # all of it went back
		lines = [_line(x["name"], x["qty"], x["cost"]) for x in p["lines"]] + [_line(f"Returned: {x['name']}", -x["qty"], x["cost"]) for r in back for x in r["lines"]]
		paid = [(i["at"], i["method"], i["amount"]) for i in p.get("installments") or [] if not i.get("cancelled")]
		rest = 0 if p["method"] == erpnext.UNPAID else total - sum(x[2] for x in paid)
		if rest > 0:
			paid.append((p["at"], p["method"], rest))
		paid.sort(key=lambda x: x[0])
		ways = list(dict.fromkeys(self.how(x[1]) for x in paid))
		said = [f"Invoice {p['reference']}"] if p.get("reference") else []
		said.append(f"Paid {_money(sum(x[2] for x in paid))} of {_money(total)}" if paid else "Not paid yet")
		said += [f"{self.date(at)}: {self.how(method)} {_money(amount)}" for at, method, amount in paid]
		if back:
			said.append(f"Goods for {_money(total - net)} went back")
		return self._record(
			"purchase", id, p["at"], documentType="invoice", merchant=p.get("supplier") or "Supplier", category="Stock", total=net / 100,
			paymentMethod=" + ".join(ways) or "Not paid yet", notes="\n".join([*said, f"Stock, from {self.shop}"]), lineItems=lines,
		)  # fmt: skip


def _sum(lines):
	return sum(x["qty"] * x["cost"] for x in lines)


def _money(hundredths):
	return f"{hundredths / 100:,.2f}"


def _line(text, qty, each):
	return {"description": text, "quantity": qty, "unitPrice": each / 100, "amount": qty * each / 100}


def _digest(payload):
	return GONE if payload is None else hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


# Sending


def soon(team):
	"""Sends what is new after this request, in the background. Does nothing for a shop without Fi."""
	if frappe.db.get_value("Mii Fi", team, "connected") and not frappe.db.get_value("Mii Team", team, "removed"):
		frappe.enqueue("mii.fi.send", team=team, job_id=f"mii-fi-{team}", deduplicate=True, enqueue_after_commit=True, timeout=600)


def send_all():
	"""Every few minutes, for what failed or was left over."""
	for team in frappe.get_all("Mii Fi", {"connected": 1}, pluck="name"):
		soon(team)


def _is_news(link, upto):
	if not link.seen:
		return True
	return bool(frappe.db.sql("select 1 from `tabMii Record` where team = %s and rev > %s and rev <= %s and kind in %s limit 1", (link.team, link.seen, upto, tuple(USES))))


def look(link):
	"""Compares what Fi should have with what was sent. Answers with what to send, by the name of its posting."""
	upto = frappe.db.get_value("Mii Team", link.team, "seq")
	postings = {(p.kind, p.record_id): p for p in frappe.get_all("Mii Fi Posting", {"team": link.team}, ["name", "kind", "record_id", "wanted", "sent", "status"], limit=0)}
	if not _is_news(link, upto) and all(p.status == "Sent" for p in postings.values()):
		return {}
	out = {}
	for kind, id, at, payload in Records(link).all():
		digest, old = _digest(payload), postings.get((kind, id))
		if not old and (payload is None or at < link.since):
			continue
		values = {"wanted": digest, "status": "Sent" if old and old.sent == digest else "Waiting", "tries": 0, "next_try": None, "error": None}
		if not old:
			old = frappe.get_doc({"doctype": "Mii Fi Posting", "team": link.team, "kind": kind, "record_id": id, "client_id": id_there(kind, id), **values}).insert(ignore_permissions=True)
		elif old.wanted != digest:
			frappe.db.set_value("Mii Fi Posting", old.name, values)
		out[old.name] = payload
	frappe.db.set_value("Mii Fi", link.name, "seen", upto)
	frappe.db.commit()  # nosemgrep
	return out


def send(team):
	"""Goes on for what comes in meanwhile: soon() does not start a second one while this one works."""
	for _ in range(5):
		if not _send_some(team):
			return


def _send_some(team):
	"""One round. True if there was something to send and Fi could be reached."""
	link = frappe.get_doc("Mii Fi", team) if frappe.db.get_value("Mii Fi", team, "connected") else None
	if not link:
		return False
	payloads = look(link)
	due = frappe.get_all("Mii Fi Posting", {"team": team, "status": ("!=", "Sent")}, ["name", "client_id", "wanted", "tries", "next_try"], order_by="creation", limit=0)
	due = [p for p in due if p.name in payloads and (not p.next_try or p.next_try <= now_datetime())][:BATCH]
	if not due:
		return False
	problem = None
	try:
		site = Site(link.url, link.api_key, link.get_password("api_secret"))
		for p in due:
			_send_one(site, p, payloads[p.name])
	except (Unreachable, Rejected) as e:
		problem = str(e)
	frappe.db.set_value("Mii Fi", team, {"problem": problem} if problem else {"problem": None, "last_sent": now_datetime()})
	frappe.db.commit()  # nosemgrep
	return not problem


def _send_one(site, p, payload):
	# From here on nobody knows what Fi has, until it answers.
	frappe.db.set_value("Mii Fi Posting", p.name, "sent", None)
	frappe.db.commit()  # nosemgrep
	try:
		if payload is None:
			site.call("delete_receipt", missing_ok=True, client_id=p.client_id)
		else:
			site.call("upload_receipt", payload=payload, device="Mii POS")
		values = {"status": "Sent", "sent": p.wanted, "error": None, "next_try": None}
	except Rejected as e:
		wait = min(5 * 2**p.tries, erpnext.MAX_WAIT)
		values = {"status": "Failed", "error": str(e), "tries": p.tries + 1, "next_try": add_to_date(now_datetime(), minutes=wait)}
	frappe.db.set_value("Mii Fi Posting", p.name, values)
	frappe.db.commit()  # nosemgrep


def send_report(team, period, start, end, sums):
	"""Sends the sums of a day, week or month at once. The same time again replaces them."""
	link = frappe.get_doc("Mii Fi", team)
	site = Site(link.url, link.api_key, link.get_password("api_secret"))
	if not link.reports:
		if "business_reports" not in (site.call("me") or {}).get("features", []):
			raise Rejected("This Fi can't take reports yet. Update Fi on its server first.")
		frappe.db.set_value("Mii Fi", team, "reports", 1)
	shop, currency = frappe.db.get_value("Mii Team", team, ["team_name", "currency"])
	payload = {"id": id_there("report", team, period, start), "business": shop, "source": "Mii POS", "period": period, "fromDate": start, "toDate": end, "currency": currency}
	payload |= {there: sums[here] / 100 for here, there in SUMS.items()}
	site.call("save_business_report", payload=payload | {"itemsWithoutCost": sums["itemsWithoutCost"]})
