import hashlib
import struct
import zipfile
from io import BytesIO

import frappe
from frappe.tests import IntegrationTestCase

from mii import android, api

TEST, LIVE = android.APPS["test"], android.APPS["live"]


def _sized(data):
	return struct.pack("<I", len(data)) + data


def manifest(app, code, name):
	"""As Android's tools write it: all texts first, then the tag with its attributes."""
	texts = ["package", "versionCode", "versionName", "manifest", app, name]
	data = b"".join(struct.pack("<H", len(t)) + t.encode("utf-16-le") + b"\0\0" for t in texts)
	places, at = [], 0
	for t in texts:
		places.append(at)
		at += 4 + 2 * len(t)
	pool = struct.pack("<HHI5I", 1, 28, 28 + 4 * len(texts) + len(data), len(texts), 0, 0, 28 + 4 * len(texts), 0) + struct.pack(f"<{len(texts)}I", *places) + data
	attributes = b"".join(struct.pack("<IIIHBBI", 0, n, 0, 8, 0, kind, value) for n, kind, value in ((1, 0x10, code), (2, 0x03, 5), (0, 0x03, 4)))
	tag = struct.pack("<HHIII", 0x0102, 16, 16 + 20 + len(attributes), 1, 0) + struct.pack("<IIHHHHHH", 0, 3, 20, 20, 3, 0, 0, 0) + attributes
	return struct.pack("<HHI", 3, 8, 8 + len(pool) + len(tag)) + pool + tag


def apk(app=TEST, code=9, name="0.14.0", key=b"key"):
	"""The smallest file that has all that is read. Its signature is not a real one: phones check that, not the server."""
	to = BytesIO()
	with zipfile.ZipFile(to, "w") as z:
		z.writestr("AndroidManifest.xml", manifest(app, code, name))
	content = to.getvalue()
	if not key:
		return content
	directory = zipfile.ZipFile(BytesIO(content)).start_dir
	signer = _sized(_sized(b"digests") + _sized(_sized(key)))
	block = struct.pack("<QI", 4 + len(_sized(_sized(signer))), 0x7109871A) + _sized(_sized(signer))
	size = struct.pack("<Q", len(block) + 24)
	block = size + block + size + b"APK Sig Block 42"
	end = bytearray(content[directory:])
	struct.pack_into("<I", end, len(end) - 6, directory + len(block))
	return content[:directory] + block + bytes(end)


class TestAndroid(IntegrationTestCase):
	def setUp(self):
		frappe.set_user("Administrator")
		self.offer(test_apk=None, live_apk=None)

	def offer(self, **values):
		doc = frappe.get_doc("Mii Settings")
		doc.update(values)
		doc.save()
		return doc

	def upload(self, content, private=1, name="mii test.apk"):
		return frappe.get_doc({"doctype": "File", "file_name": name, "content": content, "is_private": private}).insert().file_url

	def ask(self, app=TEST, version=8):
		return api.android_update(app=app, version=version)

	def test_a_phone_hears_of_a_newer_one_only(self):
		self.assertEqual(self.ask(), {})
		content = apk()
		self.offer(test_apk=self.upload(content), test_notes="Faster.")
		news = self.ask()
		self.assertEqual({k: news[k] for k in ("code", "name", "notes", "size")}, {"code": 9, "name": "0.14.0", "notes": "Faster.", "size": len(content)})
		self.assertRegex(news["path"], r"^/files/mii%20test[^ ]*\.apk$")
		self.assertEqual(news["sha256"], hashlib.sha256(content).hexdigest())
		for app, version in ((TEST, 9), (TEST, "10"), (LIVE, 1), ("com.example", 1), (None, None)):
			self.assertEqual(self.ask(app, version), {})
		# Storing something else on the page changes nothing about it, and nobody can type it in.
		self.offer(test_code=99, test_sha256="x", test_notes="Better.")
		self.assertEqual(self.ask(), news | {"notes": "Better."})
		self.offer(test_apk=None)
		self.assertEqual(self.ask(), {})

	def test_each_app_has_its_own(self):
		self.offer(live_apk=self.upload(apk(LIVE, 20, "1.0", b"real")), test_apk=self.upload(apk()))
		self.assertEqual((self.ask()["name"], self.ask(LIVE)["name"]), ("0.14.0", "1.0"))
		with self.assertRaisesRegex(frappe.ValidationError, "here goes"):
			self.offer(live_apk=self.upload(apk(TEST, 30)))

	def test_what_phones_could_not_install_is_refused(self):
		self.offer(test_apk=self.upload(apk()))
		for content, why in (
			(apk(code=9, name="again"), "not higher"), (apk(code=8), "not higher"), (apk(code=10, key=b"other"), "another key"), (apk(code=10, key=None), "not signed"),
			(b"PK no zip", "not an Android app"), (apk(code=0), "no name or version"), (apk(code=10, name="<b>"), "no name or version"),
		):  # fmt: skip
			with self.assertRaisesRegex(frappe.ValidationError, why):
				self.offer(test_apk=self.upload(content))
		for url in ("https://example.com/mii.apk", "/files/../site_config.json", "/files/not-there.apk"):
			with self.assertRaisesRegex(frappe.ValidationError, "Upload the APK"):
				self.offer(test_apk=url)
		self.assertEqual(self.ask()["code"], 9)
		self.offer(test_apk=self.upload(apk(code=10)))
		self.assertEqual(self.ask()["code"], 10)
		# After a mistake the file is taken away first.
		self.offer(test_apk=None)
		self.offer(test_apk=self.upload(apk(code=9, key=b"other")))
		self.assertEqual(self.ask()["code"], 9)

	def test_the_website_gets_the_live_app_and_never_the_test_one(self):
		def download():
			frappe.local.response = frappe._dict()
			api.android_app()
			return frappe.local.response["type"], frappe.local.response["location"]

		self.offer(test_apk=self.upload(apk()))
		self.assertEqual(api.android_offer(), {})
		self.assertEqual(download(), ("redirect", "/?android=later"))
		content = apk(LIVE, 10, "0.15.0", b"real")
		url = self.offer(live_apk=self.upload(content, name="mii.apk")).live_apk
		self.assertEqual(api.android_offer(), {"name": "0.15.0", "size": len(content)})
		self.assertEqual(download(), ("redirect", url))
