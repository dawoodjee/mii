"""Serves the phone app at /pos, so that installing this app on a site is all it takes.

The files come from `npm run build`. They cannot be under /assets: the app has to answer for /pos itself to work without
internet, and a browser only allows that to a worker that comes from the top of the site.
"""

import mimetypes
from pathlib import Path

from frappe.website.page_renderers.base_renderer import BaseRenderer
from werkzeug.wrappers import Response

FOLDER = Path(__file__).parent / "phone_app"
TYPES = {".js": "application/javascript", ".wasm": "application/wasm", ".webp": "image/webp"}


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
		kind = TYPES.get(self.file.suffix) or mimetypes.guess_type(self.file)[0] or "application/octet-stream"
		response = Response(self.file.read_bytes(), mimetype=kind)
		# A phone keeps its own copy, and has to see a new version at once.
		response.headers["Cache-Control"] = "no-cache"
		response.headers["X-Content-Type-Options"] = "nosniff"
		return response
