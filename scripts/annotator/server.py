"""Authenticated loopback transport. No filesystem paths from HTTP requests."""
import contextlib
import hmac
from http.client import HTTPConnection, HTTPException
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

from . import imports, media
from .catalog import describe
from .store import Library, pack, valid_id

ROOT = Path(__file__).parent
ASSETS = {
    "/": ("index.html", "text/html; charset=utf-8"),
    "/work.css": ("work.css", "text/css; charset=utf-8"),
    "/app.js": ("app.js", "text/javascript; charset=utf-8"),
    "/canvas.js": ("canvas.js", "text/javascript; charset=utf-8"),
    "/session.js": ("session.js", "text/javascript; charset=utf-8"),
    "/materials.js": ("materials.js", "text/javascript; charset=utf-8"),
    "/review.js": ("review.js", "text/javascript; charset=utf-8"),
    "/widgets.js": ("widgets.js", "text/javascript; charset=utf-8"),
}


def choose(directory):
    script = """
import json, tkinter, sys
from tkinter import filedialog
root = tkinter.Tk()
root.withdraw()
root.attributes("-topmost", True)
if sys.argv[1]=="directory":
    path = filedialog.askdirectory(parent=root, mustexist=True, title="选择素材目录 · 仅当前层")
    files = [path] if path else []
else:
    files = filedialog.askopenfilenames(parent=root, title="选择照片、视频或标注清单", filetypes=[
        ("本机素材", "*.jpg *.jpeg *.png *.webp *.heif *.heic *.mp4 *.mov *.avi *.mkv *.m4v *.webm *.json"),
        ("清单", "*.json"), ("所有文件", "*")])
print(json.dumps(list(files)))
root.destroy()
"""
    proc = subprocess.run([sys.executable, "-B", "-c", script, "directory" if directory else "files"], capture_output=True, check=True)
    return [Path(s) for s in json.loads(proc.stdout)]


def proof(key, challenge):
    return hmac.digest(key.encode(), challenge.encode(), "sha256").hex()


def existing_url(book, port):
    """Reopen this workbench only after the loopback listener proves it owns this session."""
    key = book.get("running")
    if not key:
        return None
    challenge = secrets.token_hex(16)
    conn = HTTPConnection("127.0.0.1", port, timeout=2)
    try:
        conn.request("GET", "/ready/" + challenge)
        response = conn.getresponse()
        if response.status == 200 and hmac.compare_digest(response.read(128), proof(key, challenge).encode()):
            return f"http://127.0.0.1:{port}/#{key}"
    except (OSError, HTTPException):
        return None
    finally:
        conn.close()
    return None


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
        self.batch = None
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
            if hasattr(book, "pixels"):
                return book.pixels(req["frame"], req.get("item"), bool(req.get("thumb")))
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
                self.batch = None
                paths = choose(bool(req.get("directory")))
                entries, issues = imports.prepare(paths, req.get("mode", "photo"))
                ticket = secrets.token_hex(16)
                with self.guard, book.lock:
                    require(self.checked(client), "编辑窗口已切换")
                    self.batch = (client, ticket, entries)
                    return dict(ticket=ticket, **describe(entries, issues, book.entries("sources")))
            finally:
                self.choosing = False
        with self.guard:
            require(self.checked(client), "编辑权已切换")
            if route == "import":
                require(self.batch and self.batch[:2] == (client, req["ticket"]), "请重新预览素材")
                entries = self.batch[2]
                indexes = req["selected"]
                require(indexes and all(type(i) is int and 0 <= i < len(entries) for i in indexes),
                        "请选择待导入素材")
                stats = book.import_batch([entries[i] for i in sorted(set(indexes))],
                                          bool(req.get("seed")), bool(req.get("changed")))
                self.batch = None
                return {"stats": stats, **book.snapshot()}
            if route == "arrange":
                return book.arrange(req["action"], req["preview"], req["epoch"])
            if route == "detect":
                return book.detect(req["frame"], req.get("low"), req.get("high"))
            if route == "preview":
                return book.preview(req["command"])
            if route == "save":
                cmd = req["command"]
                try:
                    return book.transact(cmd)
                except ValueError as error:
                    # Rejected operations do not change the working set. Keep stale or
                    # unacknowledged writes in the recovery journal for explicit resolution.
                    if cmd["epoch"] != book.epoch() or cmd["library"] != book.library_id:
                        raise
                    return {"rejected": str(error)}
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
        if self.headers.get("Host") == self.server.host and self.path.startswith("/ready/") and len(self.path) == 39:
            return self.respond(proof(self.server.token, self.path[7:]).encode(), mime="text/plain")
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
