"""Serves APKs to the TV so its stock browser can install them."""
import errno
from html import escape
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import shutil
import socket
from urllib.parse import urlsplit

from tvlib.release import launcher_apk

ROOT = Path(__file__).resolve().parents[1]
APPS = {
    "/2": ("TV Bro", "TVBro.apk", "apps/TVBro.apk"),
    "/3": ("Apple Music", "AppleMusic.apk", "apps/AppleMusic.apk"),
    "/4": ("SmartTube", "SmartTube.apk", "apps/SmartTube.apk"),
}


class Packages(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.respond(False)

    def do_GET(self):
        self.respond(True)

    def respond(self, send_body):
        route = urlsplit(self.path).path
        if route == "/":
            rows = ["<li><a href='%s'>%s</a></li>" % (url, escape(title))
                    for url, (title, _, path) in sorted(APPS.items()) if (ROOT / path).is_file()]
            body = ("<!doctype html><html lang='en'><meta charset='utf-8'>"
                    "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    "<title>My TV</title><style>body{background:#101117;color:#eee;"
                    "font:1.4em sans-serif;margin:6%}li{margin:.7em 0}a{color:#a9bcff}"
                    "a:focus{outline:3px solid #fff}</style><h1>My TV</h1>"
                    "<p>Pick an app and confirm the install on the TV.</p>"
                    "<ol>" + "".join(rows) + "</ol></html>").encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            if send_body:
                self.wfile.write(body)
            return
        item = APPS.get(route)
        if not item or not (ROOT / item[2]).is_file():
            self.send_error(404)
            return
        with (ROOT / item[2]).open("rb") as apk:
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Disposition", 'attachment; filename="%s"' % item[1])
            self.send_header("Content-Length", str((ROOT / item[2]).stat().st_size))
            self.end_headers()
            if send_body:
                try:
                    shutil.copyfileobj(apk, self.wfile)
                except (BrokenPipeError, ConnectionResetError):
                    pass


def local_address():
    """The address of this computer in the home network (no packet is sent)."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(("192.0.2.1", 9))
            return probe.getsockname()[0]
        except OSError:
            return None


def main():
    addr = local_address()
    if not addr or addr.startswith("127."):
        raise SystemExit("Connect this computer to the same home network as the TV.")
    try:
        server = ThreadingHTTPServer((addr, 8058), Packages)
    except OSError as error:
        if error.errno != errno.EADDRINUSE:
            raise
        server = ThreadingHTTPServer((addr, 0), Packages)
    APPS["/1"] = ("My TV", "MyTV.apk", launcher_apk())
    with server:
        print("Open http://%s:%d in the TV's browser" % server.server_address, flush=True)
        print("After installing, close this window or press Ctrl+C.", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
