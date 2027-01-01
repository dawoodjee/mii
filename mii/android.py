"""The Android app that this server offers to phones that have an older one.

Whoever runs the server puts the APK on Mii Settings. Everything a phone is told about it is read from that file, so nobody
types a version or a checksum, and a file that phones could not install over the app they have is refused. The phone checks it
all again itself (phone/native/ui, Updating.kt and Updates.kt), and its owner has to agree before Android installs it.
"""

import hashlib
import re
import struct
import zipfile
from io import BytesIO
from urllib.parse import quote

import frappe
from frappe import _

# The fields on Mii Settings begin with this, and each app only ever gets its own.
APPS = {"test": "com.adawoodjee.mii.test", "live": "com.adawoodjee.mii"}
WHAT_IS_READ = ("name", "code", "size", "sha256", "signer")
MAX_APK = 150_000_000  # bytes; also in Updating.kt


class NotAnApp(Exception):
	pass


def newer(app, version):
	"""What a phone with this version of this app should know, or nothing."""
	which = next((w for w, name in APPS.items() if name == app), None)
	if not which:
		return {}
	settings = frappe.get_cached_doc("Mii Settings")
	get = lambda field: settings.get(f"{which}_{field}")  # noqa: E731
	if not get("apk") or not get("code") or get("code") <= version:
		return {}
	return {"code": get("code"), "name": get("name"), "notes": get("notes") or "", "path": quote(get("apk")), "size": get("size"), "sha256": get("sha256")}


def publish(settings):
	"""Before Mii Settings are stored: reads each file that was added."""
	before = settings.get_doc_before_save() or frappe._dict()
	for which, app in APPS.items():
		field = f"{which}_apk"
		if not settings.get(field):
			# Without a file the next one may have any version and any key: this is how a mistake is taken back.
			settings.update({f"{which}_{what}": None for what in WHAT_IS_READ})
			continue
		if settings.get(field) == before.get(field):
			settings.update({f"{which}_{what}": before.get(f"{which}_{what}") for what in WHAT_IS_READ})
			continue
		file, content = _uploaded(settings.get(field))
		try:
			about = read(content)
		except NotAnApp as e:
			frappe.throw(_("{0} can't be offered. {1}").format(file.file_name, e))
		if about["app"] != app:
			frappe.throw(_("{0} is the app {1}, and here goes {2}.").format(file.file_name, about["app"], app))
		if before.get(f"{which}_code") and before.get(field):
			if about["code"] <= before.get(f"{which}_code"):
				frappe.throw(_("Version code {0} is not higher than {1}, which phones are offered now.").format(about["code"], before.get(f"{which}_code")))
			if about["signer"] != before.get(f"{which}_signer"):
				frappe.throw(_("{0} is signed with another key than the version before it, so no phone could install it.").format(file.file_name))
		if file.is_private:
			# Phones have no login, so they get a copy that needs none.
			file = frappe.get_doc({"doctype": "File", "file_name": file.file_name, "content": content, "is_private": 0}).insert(ignore_permissions=True)
		settings.update({field: file.file_url, **{f"{which}_{what}": about[what] for what in WHAT_IS_READ}})


def _uploaded(url):
	name = frappe.db.get_value("File", {"file_url": url, "is_folder": 0}) if re.match(r"/(private/)?files/", url) else None
	if not name:
		frappe.throw(_("Upload the APK here. A link to another place does not work."))
	file = frappe.get_doc("File", name)
	with open(file.get_full_path(), "rb") as f:
		return file, f.read(MAX_APK + 1)


def read(content):
	"""The name, version and signer of an APK."""
	if len(content) > MAX_APK:
		raise NotAnApp("It is too large.")
	try:
		with zipfile.ZipFile(BytesIO(content)) as apk:
			manifest = apk.getinfo("AndroidManifest.xml")
			if manifest.file_size > 5_000_000:
				raise NotAnApp("It is not an Android app.")
			about = _manifest(apk.read(manifest))
			directory = apk.start_dir
	except (zipfile.BadZipFile, KeyError, IndexError, struct.error, UnicodeDecodeError, NotImplementedError, RuntimeError):
		raise NotAnApp("It is not an Android app.") from None
	app, code, name = (about.get(k) for k in ("package", "versionCode", "versionName"))
	if not isinstance(app, str) or not isinstance(name, str) or not re.fullmatch(r"[\w.+-]{1,30}", name) or not isinstance(code, int) or code < 1:
		raise NotAnApp("It has no name or version.")
	try:
		signer = _signer(content, directory)
	except (IndexError, struct.error):
		signer = None
	if not signer:
		raise NotAnApp("It is not signed.")
	return {"app": app, "code": code, "name": name, "size": len(content), "sha256": hashlib.sha256(content).hexdigest(), "signer": signer}


def _manifest(data):
	"""The attributes of the first tag in a compiled AndroidManifest.xml. Each part begins with its kind, the size of its head and its size."""
	strings, at = [], struct.unpack_from("<H", data, 2)[0]
	while at + 8 <= len(data):
		kind, head, size = struct.unpack_from("<HHI", data, at)
		if size < 8:
			break
		if kind == 0x0001:  # all the texts
			count, _styles, flags, start = struct.unpack_from("<4I", data, at + 8)
			places = struct.unpack_from(f"<{count}I", data, at + head)
			strings = [_string(data, at + start + place, flags & 0x100) for place in places]
		elif kind == 0x0102:  # the beginning of a tag
			first, each, count = struct.unpack_from("<3H", data, at + head + 8)
			found = {}
			for i in range(count):
				_space, name, _raw, _size, _zero, type_, value = struct.unpack_from("<IIIHBBI", data, at + head + first + i * each)
				found[strings[name]] = strings[value] if type_ == 0x03 else value
			return found
		at += size
	return {}


def _string(data, at, utf8):
	if not utf8:
		length = struct.unpack_from("<H", data, at)[0]
		if length & 0x8000:
			length, at = (length & 0x7FFF) << 16 | struct.unpack_from("<H", data, at + 2)[0], at + 2
		return data[at + 2 : at + 2 + length * 2].decode("utf-16-le")
	for _again in range(2):  # how many characters, and then how many bytes
		length, at = data[at], at + 1
		if length & 0x80:
			length, at = (length & 0x7F) << 8 | data[at], at + 1
	return data[at : at + length].decode()


def _signer(content, directory):
	"""The SHA-256 of the certificate the APK is signed with, from the block that Android reads (signature scheme 2 or 3)."""
	if content[directory - 16 : directory] != b"APK Sig Block 42":
		return None
	size = struct.unpack_from("<Q", content, directory - 24)[0]
	at, end, blocks = directory - size, directory - 24, {}
	while at < end:
		length, id = struct.unpack_from("<QI", content, at)
		blocks[id] = content[at + 12 : at + 8 + length]
		at += 8 + length
	block = blocks.get(0xF05368C0) or blocks.get(0x7109871A)  # 3 comes before 2
	if not block:
		return None
	signed = _part(_part(_part(block)))  # of all signers the first, and of that one what is signed
	certificates = _part(signed, after=1)  # after the digests
	return hashlib.sha256(_part(certificates)).hexdigest()


def _part(data, after=0):
	"""Each part begins with its length. Returns the one [after] that many others."""
	at = 0
	for _skip in range(after):
		at += 4 + struct.unpack_from("<I", data, at)[0]
	length = struct.unpack_from("<I", data, at)[0]
	return data[at + 4 : at + 4 + length]
