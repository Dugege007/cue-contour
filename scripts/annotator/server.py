"""Authenticated loopback transport. No filesystem paths from HTTP requests."""
import contextlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import secrets
import sqlite3
import subprocess
import sys
import threading
import time
from pathlib import Path

from capture_format import require, strict_json

from . import media
from .store import Library, pack, valid_id

ROOT = Path(__file__).parent
ASSETS = {
    "/": ("index.html", "text/html; charset=utf-8"),
    "/work.css": ("work.css", "text/css; charset=utf-8"),
    "/app.js": ("app.js", "text/javascript; charset=utf-8"),
    "/canvas.js": ("canvas.js", "text/javascript; charset=utf-8"),
    "/session.js": ("session.js", "text/javascript; charset=utf-8"),
    "/widgets.js": ("widgets.js", "text/javascript; charset=utf-8"),
}


def choose():
    script = """
import json, tkinter
from tkinter import filedialog
root = tkinter.Tk()
root.withdraw()
root.attributes("-topmost", True)
files = filedialog.askopenfilenames(parent=root, title="选择原图", filetypes=[
    ("照片", "*.jpg *.jpeg *.png *.webp *.heif *.heic")])
print(json.dumps(list(files)))
root.destroy()
"""
    proc = subprocess.run([sys.executable, "-B", "-c", script], capture_output=True, check=True)
    return [Path(s) for s in json.loads(proc.stdout)]


class Workbench(ThreadingHTTPServer):
    daemon_threads = False
    request_queue_size = 24

    def __init__(self, book: Library, port=0, idle=0):
        self.book = book
        self.token = secrets.token_urlsafe(32)
        self.guard = threading.RLock()
        self.client = None
        self.touched = self.activity = time.monotonic()
        self.idle = idle
        self.choosing = False
        super().__init__(("127.0.0.1", port), Handler)
        self.host = f"127.0.0.1:{self.server_port}"
        self.origin = "http://" + self.host
        self.url = self.origin + "/#" + self.token

    def service_actions(self):
        if self.idle and not self.choosing and time.monotonic()-self.activity > self.idle:
            self.idle = 0
            threading.Thread(target=self.shutdown, daemon=True).start()

    def checked(self, client, claim=False):
        with self.guard:
            now = time.monotonic()
            self.activity = now
            if claim and (not self.client or now-self.touched > 75 and not self.choosing):
                self.client = client
            if self.client == client:
                self.touched = now
                return True
            return False

    def handle_api(self, route, req):
        client = valid_id(req["client"])
        book = self.book
        writable = self.checked(client, route == "open")
        if route == "takeover":
            with self.guard:
                require(not self.choosing, "另一窗口正在选择文件，请先结束选择")
                self.client = client
                self.touched = time.monotonic()
                return {"writable": True, **book.snapshot()}
        if route == "open":
            return {"writable": writable, **book.snapshot()}
        if route == "ping":
            return {"writable": writable}
        if route == "image":
            source, frame, window = book.locate(req["frame"], req.get("item"))
            pixels = media.decode(source, frame)
            return media.encoded(pixels, window, req.get("thumb"))
        if route == "frame":
            return book.details(req["frame"])
        require(writable, "此窗口为只读，请回到先打开的窗口")
        if route == "release":
            with self.guard:
                if self.client == client:
                    self.client = None
            return {}
        if route == "choose":
            with self.guard:
                require(not self.choosing, "已打开文件选择器")
                self.choosing = True
            try:
                paths = choose()
                if paths and self.checked(client):
                    book.register(media.inspect_file(paths[0]))
                return book.snapshot()
            finally:
                self.choosing = False
        with self.guard:
            require(self.checked(client), "编辑权已切换")
            if route == "save":
                return book.transact(req["command"])
            if route == "nav":
                with book.write():
                    book.remember(req["nav"])
                return {}
            if route == "close":
                self.client = None
                threading.Thread(target=self.shutdown, daemon=True).start()
                return {}
        raise ValueError("无效的操作")


class Handler(BaseHTTPRequestHandler):
    server_version = "CueContour"

    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def respond(self, value, status=200, mime=None):
        if mime is None:
            if isinstance(value, bytes):
                mime = "image/png"
            else:
                mime = "application/json; charset=utf-8"
                value = pack(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(value)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'self'; "
                         "connect-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data:; "
                         "base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
        self.end_headers()
        with contextlib.suppress(OSError):
            self.wfile.write(value)

    def do_GET(self):
        if self.headers.get("Host") != self.server.host or self.path not in ASSETS:
            return self.respond({}, 404)
        file, mime = ASSETS[self.path]
        self.respond((ROOT / file).read_bytes(), mime=mime)

    def do_POST(self):
        if (self.headers.get("Host") != self.server.host or self.headers.get("Origin") != self.server.origin
                or not self.path.startswith("/api/") or self.headers.get_content_type() != "application/json"
                or not hmac.compare_digest(self.headers.get("X-Session", "").encode(), self.server.token.encode())):
            return self.respond({"error": "会话无效，请从本机启动器重新打开"}, 403)
        try:
            length = int(self.headers.get("Content-Length", -1))
            require(0 < length <= 1_048_576, "请求大小无效")
            body = strict_json(self.rfile.read(length))
            require(type(body) is dict, "请求格式无效")
            value = self.server.handle_api(self.path[5:], body)
        except (ValueError, FileNotFoundError) as err:
            message = "找不到原件或解码工具" if isinstance(err, OSError) else str(err)
            return self.respond({"error": message}, 400)
        except (sqlite3.Error, OSError) as err:
            return self.respond({"error": f"本机读写失败，请检查文件与可用空间 ({type(err).__name__})"}, 503)
        except (KeyError, IndexError, OverflowError, TypeError, AttributeError, RecursionError):
            return self.respond({"error": "请求缺少有效字段"}, 400)
        except Exception as err:
            return self.respond({"error": f"本机处理失败 ({type(err).__name__})"}, 500)
        self.respond(value)
