"""The e-mails with bills and receipts: how they look, and who may send how many.

All of it is set up once, for the whole server, on Mii Settings. What a shop, a customer or a phone calls itself only ever
arrives as plain text in the places that a template has for it, and every e-mail ends with the line that says it came from Mii.
"""

import re

import frappe
from frappe import _
from frappe.utils import add_to_date, cint, escape_html, now_datetime
from frappe.utils.html_utils import sanitize_html

SUBJECT = "Your {what} from {shop}"
BODY = "<p>Hello {{customer}},</p>\n<p>{{message}}</p>\n<p>{}: {{total}}</p>\n<p>The PDF with your {{what}} is attached.</p>\n<p>{{shop}}</p>"
TEMPLATES = {
	"bill_subject": SUBJECT, "bill_message": BODY.format("To pay"),
	"receipt_subject": SUBJECT, "receipt_message": BODY.format("Paid"),
}  # fmt: skip
PLACES = ("customer", "shop", "message", "total", "what")
FOOTER = '<hr style="border: 0; border-top: 1px solid #e0e8da; margin: 24px 0 12px"><p style="color: #5a6656; font-size: 12px">{shop} sent this with <a href="https://mii.bantoo.app" style="color: #3d7a43">Mii POS</a>.</p>'

LIMITS = {"shop_limit": 200, "total_limit": 2000}  # e-mails in a day
MOST = {"shop_limit": 1000, "total_limit": 50_000}
FIRST_DAY = 20  # from a shop that is new, because anyone can start one


def settings():
	return frappe.get_cached_doc("Mii Settings")


def _account():
	"""The Email Account that was chosen, or None for the default one of the site."""
	name = settings().email_account
	return name if name and frappe.db.get_value("Email Account", name, "enable_outgoing") else None


def can_send():
	"""Whether this server has an account to send from and is not told to stop."""
	if settings().email_paused:
		return False
	return bool(_account() or frappe.db.exists("Email Account", {"enable_outgoing": 1, "default_outgoing": 1}) or frappe.conf.get("mail_server"))


def sender():
	account = _account() or frappe.db.get_value("Email Account", {"enable_outgoing": 1, "default_outgoing": 1})
	return frappe.db.get_value("Email Account", account, "email_id") if account else _("the address in the site's configuration")


def left(team):
	"""How many e-mails this shop may still send today, and why not more."""
	yesterday = add_to_date(now_datetime(), days=-1)
	recent = {"creation": (">", yesterday)}
	most = {field: cint(settings().get(field)) or usual for field, usual in LIMITS.items()}
	shop = most["shop_limit"]
	if frappe.db.get_value("Mii Team", team, "creation") > yesterday:
		shop = min(shop, FIRST_DAY)
	mine = shop - frappe.db.count("Mii Delivery", {"team": team, **recent})
	everyone = most["total_limit"] - frappe.db.count("Mii Delivery", recent)
	if everyone < mine:
		return everyone, "This server has sent all the e-mails it may in one day. Send the rest tomorrow."
	return mine, f"{shop} e-mails went out in one day, which is the most. Send the rest tomorrow."


def fill(template, values, html=True):
	"""Puts the values in their places, once: what looks like a place in a value stays as it is."""
	return re.sub(r"\{(\w+)\}", lambda m: _text(values[m[1]], html) if m[1] in values else m[0], template)


def _text(value, html):
	return "<br>".join(escape_html(line) for line in str(value).strip().splitlines()) if html else str(value)


def compose(paid, values, **templates):
	"""The subject and the HTML of one e-mail. [templates] are used instead of the stored ones, to look at them first."""
	kind = "receipt" if paid else "bill"
	subject, message = (templates.get(part) or settings().get(f"{kind}_{part}") or TEMPLATES[f"{kind}_{part}"] for part in ("subject", "message"))
	return " ".join(fill(subject, values, html=False).split()), fill(message, values) + fill(FOOTER, values)


def send(to, paid, values, pdf):
	subject, message = compose(paid, values)
	account = _account()
	frappe.sendmail(
		recipients=[to], subject=subject, message=message, attachments=[{"fname": f"{values['what']}.pdf", "fcontent": pdf}],
		delayed=True, add_unsubscribe_link=0, **({"sender": frappe.get_cached_doc("Email Account", account).default_sender} if account else {}),
	)  # fmt: skip


def checked(field, text):
	"""A template as it may be stored. An empty one means the usual one."""
	text = (text or "").strip()
	if field.endswith("subject"):
		text = " ".join(text.split())
	else:
		text = sanitize_html(text, always_sanitize=True, disallowed_tags=["form", "input", "button", "textarea", "select", "meta", "link"]).strip()
		if not re.sub(r"<[^>]*>|&nbsp;|\s", "", text) and "<img" not in text:
			text = ""
	for place in re.findall(r"\{(\w+)\}", text):
		if place not in PLACES:
			frappe.throw(_("{0} is not known. Use {1}.").format("{" + place + "}", ", ".join("{" + p + "}" for p in PLACES)))
	if field.endswith("message") and re.search(r"<[^>]*\{\w+\}[^>]*>", text):
		frappe.throw(_("A place like {0} can only be in the text, not inside a tag or a link's address.").format("{customer}"))
	return text or TEMPLATES[field]


SAMPLE = {"customer": "Mary Banda", "shop": "Corner Shop", "message": "Thank you for shopping with us.", "total": "ZMW 1,250.00"}


def sample(kind, subject, message):
	"""How an e-mail looks with these templates, before they are stored."""
	paid = kind == "receipt"
	kind = "receipt" if paid else "bill"
	subject, message = compose(paid, SAMPLE | {"what": kind}, subject=checked(f"{kind}_subject", subject), message=checked(f"{kind}_message", message))
	return {"subject": subject, "message": message}
