"""Puts the website around the app on a Frappe site with Builder: the app's files and the
landing, /pos, /privacy, /support and /terms pages, all from this repo.

This is for mii.bantoo.app. A shop that installs the mii app on its own site doesn't need it.

From the bench's sites folder, first to see what would change, then to change it:
    ../env/bin/python ../apps/mii/phone/scripts/website.py <site>
    ../env/bin/python ../apps/mii/phone/scripts/website.py <site> --put
"""
import json
import re
import shutil
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SITE_FILES, APP_FILES = REPO / "phone/site", REPO / "mii/phone_app"
ICON, SHARE = "/pos/mii-moss-192.png", "/pos/share.png"
PAGES = {
	"home": ("index", {"page_title": "Mii POS", "meta_description": "Your phone is the till. For retail and restaurants. Even offline.", "meta_image": SHARE, "favicon": ICON}),
	"pos": ("opener", {"page_title": "Mii POS", "meta_description": "Mii POS", "favicon": ICON}),
	"privacy": ("privacy", {"page_title": "Privacy"}),
	"support": ("support", {"page_title": "Mii POS support", "meta_description": "Help with Mii POS.", "meta_image": SHARE, "favicon": ICON}),
	"terms": ("terms", {"page_title": "Mii POS terms", "meta_description": "The terms for using Mii POS.", "meta_image": SHARE, "favicon": ICON}),
}


def files(public):
	"""(from, to) for every file that is missing or different. sw.js is last: it tells phones there is a new version."""
	pairs = [(f, public / "pos" / f.relative_to(APP_FILES / "pos")) for f in sorted((APP_FILES / "pos").rglob("*")) if f.is_file()]
	pairs += [(f, public / "pos" / f.name) for f in sorted(SITE_FILES.glob("*.png"))]
	pairs += [(APP_FILES / "sw.js", public / "sw.js")]
	return [(a, b) for a, b in pairs if not b.is_file() or a.read_bytes() != b.read_bytes()]


def text(file):
	"""The page's HTML, without the comment at the top that says which page it is."""
	return re.sub(r"\A<!--.*?-->\n", "", (SITE_FILES / f"{file}.html").read_text(encoding="utf-8"), flags=re.S).strip()


def html(blocks):
	return "".join((b.get("innerHTML") or "") + html(b.get("children") or []) for b in blocks)


def blocks(route, content):
	empty = {"baseStyles": {}, "mobileStyles": {}, "tabletStyles": {}, "rawStyles": {}, "attributes": {}, "customAttributes": {}, "classes": []}
	inside = {"blockId": f"mii-{route}-text", "element": "div", "blockName": "Page", "children": [], "innerHTML": content, **empty}
	return [{"blockId": f"mii-{route}", "element": "div", "blockName": "body", "originalElement": "body", "children": [inside], **empty}]


def main(site, put):
	import frappe
	from frappe.website.utils import clear_cache

	frappe.init(site, sites_path=".")
	frappe.connect()
	frappe.set_user("Administrator")
	changes = 0
	for source, to in files(Path(site) / "public"):
		changes += 1
		print("file", to)
		if put:
			to.parent.mkdir(parents=True, exist_ok=True)
			shutil.copyfile(source, to)
	for route, (file, details) in PAGES.items():
		name = frappe.db.get_value("Builder Page", {"route": route})
		doc = frappe.get_doc("Builder Page", name) if name else frappe.new_doc("Builder Page")
		content = text(file)
		same = html(json.loads(doc.blocks or "[]")).strip() == content
		if name and same and doc.published and not doc.draft_blocks and all(doc.get(k) == v for k, v in details.items()):
			continue
		changes += 1
		print("page", "/" + route)
		if put:
			doc.update({"route": route, "published": 1, "draft_blocks": None, **details})
			if not same:
				doc.blocks = json.dumps(blocks(route, content))
			doc.save()
	settings = frappe.get_single("Builder Settings")
	if settings.home_page != "home":
		changes += 1
		print("home page: home, now", settings.home_page or "not set")
		if put:
			settings.home_page = "home"
			settings.save()
	if put and changes:
		frappe.db.commit()
		clear_cache()
	print("Everything is already as in the repo." if not changes else "Done." if put else "Nothing changed yet: add --put.")


if __name__ == "__main__":
	main(sys.argv[1], "--put" in sys.argv[2:])
