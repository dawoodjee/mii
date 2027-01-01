"""Serves the phone app at /pos, reports and bills sent as a link at /r/ and /b/, and the management app at /manage, so that installing this app on a site is all it takes.

The files come from `npm run build`. They cannot be under /assets: the app has to answer for /pos itself to work without
internet, and a browser only allows that to a worker that comes from the top of the site.
"""

import mimetypes
import re
from pathlib import Path

import frappe
from frappe import _
from frappe.website.page_renderers.base_renderer import BaseRenderer
from werkzeug.wrappers import Response

FOLDER = Path(__file__).parent / "phone_app"
MANAGE = Path(__file__).parent / "manage_app"
TYPES = {".js": "application/javascript", ".mjs": "application/javascript", ".wasm": "application/wasm", ".webp": "image/webp"}


class PhoneApp(BaseRenderer):
	def __init__(self, path, http_status_code=None):
		super().__init__(path=path, http_status_code=http_status_code)
		self.file = None
		if path == "pos":
			self.file = FOLDER / "opener.html"
		elif path == "sw.js" or path.startswith("pos/"):
			file = (FOLDER / path).resolve()
			self.file = file if file.is_relative_to(FOLDER.resolve()) else None

	def can_render(self):
		return self.file is not None and self.file.is_file()

	def render(self):
		return _send(self.file)


def _send(file):
	kind = TYPES.get(file.suffix) or mimetypes.guess_type(file)[0] or "application/octet-stream"
	response = Response(file.read_bytes(), mimetype=kind)
	# A phone keeps its own copy, and has to see a new version at once.
	response.headers["Cache-Control"] = "no-cache"
	response.headers["X-Content-Type-Options"] = "nosniff"
	return response


class ManageApp(BaseRenderer):
	"""The management app. Its files hold nothing secret, but the page is only for whoever may use it (mii/office.py)."""

	def can_render(self):
		if self.path == "manage":
			return (MANAGE / "index.html").is_file()
		return self._file() is not None

	def _file(self):
		if not self.path.startswith("manage/"):
			return None
		file = (MANAGE / self.path.removeprefix("manage/")).resolve()
		return file if file.is_relative_to(MANAGE.resolve()) and file.is_file() and file.suffix != ".html" else None

	def render(self):
		if self.path != "manage":
			return _send(self._file())
		if frappe.session.user == "Guest":
			return Response(status=302, headers={"Location": "/login?redirect-to=/manage", "Cache-Control": "no-store"})
		if "System Manager" not in frappe.get_roles():
			return Response(_("Only a System Manager of this site can open this page."), status=403, mimetype="text/plain")
		page = (MANAGE / "index.html").read_text(encoding="utf-8").replace("{{ csrf }}", frappe.utils.escape_html(frappe.sessions.get_csrf_token()))
		headers = {"Cache-Control": "no-store", "X-Frame-Options": "SAMEORIGIN", "X-Content-Type-Options": "nosniff"}
		return Response(page, mimetype="text/html", headers=headers)


class SharedReport(BaseRenderer):
	"""A report that was sent as a link: /r/<id>#<key>, or a bill at /b/<id>#<key>. The page is the same for each, because the server can't read them.

	It is a part of the phone app. Its files have their own address, so that an older app on this phone can't answer for them.
	"""

	def can_render(self):
		return self._file().is_file()

	def _file(self):
		folder = (FOLDER / "pos").resolve()
		if not self.path.startswith("r/files/"):
			page = re.fullmatch(r"([rb])/[a-z0-9]{8,20}", self.path)
			return folder / {"r": "report.txt", "b": "bill.txt"}[page[1]] if page else folder
		file = (folder / self.path.removeprefix("r/files/")).resolve()
		return file if file.is_relative_to(folder) and file.suffix != ".txt" else folder

	def render(self):
		file = self._file()
		if file.suffix != ".txt":
			return _send(file)
		response = Response(file.read_bytes(), mimetype="text/html")
		response.headers.update({
			"Cache-Control": "no-cache", "X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY", "X-Robots-Tag": "noindex",
			# The key is in the address of this page, so nothing from elsewhere may run here or be told where it was.
			"Referrer-Policy": "no-referrer",
			"Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'",
		})  # fmt: skip
		return response
