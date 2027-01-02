"""Single writer, immutable events and per-observation undo/redo stacks."""
import contextlib
import copy
import datetime
import json
import re
import secrets
import sqlite3
import threading
from pathlib import Path

from capture_format import require

from . import media

SCHEMA = """
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE sources (id TEXT PRIMARY KEY, data TEXT NOT NULL);
CREATE TABLE frames (id TEXT PRIMARY KEY, data TEXT NOT NULL);
CREATE TABLE proposals (id TEXT PRIMARY KEY, frame TEXT NOT NULL, data TEXT NOT NULL);
CREATE INDEX by_frame ON proposals(frame);
CREATE TABLE items (id TEXT PRIMARY KEY, rev INTEGER NOT NULL, data TEXT, past TEXT, future TEXT);
CREATE TABLE events (id TEXT PRIMARY KEY, epoch INTEGER UNIQUE NOT NULL, request TEXT NOT NULL,
                     before TEXT NOT NULL, after TEXT NOT NULL, created TEXT NOT NULL);
PRAGMA user_version=1;
"""
ID = re.compile(r"[A-Za-z0-9_-]{8,80}")


def pack(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True, allow_nan=False)


def uid():
    return secrets.token_hex(12)


def public(source):
    return {k: v for k, v in source.items() if k not in {"path", "stat", "timeline"}}


def initial(frame, oid, circle, proposal=None):
    circle = media.geometry(circle, frame["size"])
    return dict(id=oid, frame=frame["id"], circle=circle, proposal=proposal, crop={"margin": 1.5},
                window=media.crop_window(circle, {}, frame["size"]), confirmed={}, quality=[],
                kind="UNKNOWN", n=None, ball=None, removed=None, parent=None, optOut=False)


def valid_id(value):
    require(isinstance(value, str) and ID.fullmatch(value), "无效的记录编号")
    return value


class Library:
    def __init__(self, directory):
        self.directory = Path(directory).resolve()
        root = Path(__file__).resolve().parents[2]
        require(root != self.directory and root not in self.directory.parents, "工作库须在项目目录以外")
        self.directory.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        path = self.directory / "annotations.sqlite3"
        self.db = sqlite3.connect(path, isolation_level=None, check_same_thread=False, timeout=4)
        version = self.db.execute("PRAGMA user_version").fetchone()[0]
        if not version:
            self.db.executescript("BEGIN IMMEDIATE;\n" + SCHEMA)
            self.setting("library", uid())
            self.db.commit()
        elif version != 1:
            self.db.close()
            raise ValueError("工作库版本不匹配，请使用对应版本打开")
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA synchronous=FULL")
        self.library_id = self.get("library")

    def close(self):
        with self.lock:
            self.db.close()

    @contextlib.contextmanager
    def write(self):
        with self.lock:
            self.db.execute("BEGIN IMMEDIATE")
            try:
                yield
                self.db.commit()
            except BaseException:
                self.db.rollback()
                raise

    def get(self, key, default=None):
        row = self.db.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
        return json.loads(row[0]) if row else default

    def setting(self, key, value):
        self.db.execute("INSERT OR REPLACE INTO settings VALUES (?,?)", (key, pack(value)))

    def epoch(self):
        return self.get("epoch", 0)

    def record(self, table, key, required=True):
        assert table in {"sources", "frames", "proposals"}
        row = self.db.execute(f"SELECT data FROM {table} WHERE id=?", (key,)).fetchone()
        require(row or not required, "找不到对应原图、帧或候选")
        return json.loads(row[0]) if row else None

    def entries(self, table, suffix="", args=()):
        assert table in {"sources", "frames", "proposals"}
        return [json.loads(row[0]) for row in self.db.execute(f"SELECT data FROM {table} {suffix}", args)]

    def register(self, source, proposals=()):
        sid = source["id"]
        with self.write():
            existing = self.record("sources", sid, False)
            if existing:
                require(existing["digest"] == source["digest"], "相同编号的原件不同")
                return False
            frame = media.frame_info(source)
            self.db.execute("INSERT INTO sources VALUES (?,?)", (sid, pack(source)))
            self.db.execute("INSERT INTO frames VALUES (?,?)", (frame["id"], pack(frame)))
            for proposal in proposals:
                self.propose(frame, proposal)
            self.setting("epoch", self.epoch()+1)
        return True

    def propose(self, frame, proposal):
        obj = dict(proposal, id=uid(), frame=frame["id"])
        media.geometry(obj["circle"], frame["size"])
        self.db.execute("INSERT INTO proposals VALUES (?,?,?)", (obj["id"], frame["id"], pack(obj)))
        return obj

    def details(self, fid):
        with self.lock:
            frame = self.record("frames", fid)
            return dict(frame, proposals=self.entries("proposals", "WHERE frame=?", (fid,)))

    def item(self, key):
        row = self.db.execute("SELECT data,rev,past,future FROM items WHERE id=?", (key,)).fetchone()
        if not row:
            return None, 0, [], []
        data, rev, past, future = row
        return json.loads(data), rev, json.loads(past), json.loads(future)

    def summary(self, key):
        data, rev, past, future = self.item(key)
        return dict(data or {"id": key, "hidden": True}, rev=rev, undo=bool(past), redo=bool(future))

    def snapshot(self):
        with self.lock:
            return dict(library=self.library_id, epoch=self.epoch(), nav=self.get("nav", {}),
                        sources=list(map(public, self.entries("sources"))),
                        frames=self.entries("frames"),
                        items=[self.summary(k) for k, in self.db.execute("SELECT id FROM items ORDER BY rowid")])

    def samples(self, fid):
        rows = self.db.execute("SELECT data FROM items WHERE json_extract(data, '$.frame')=?", (fid,))
        return [json.loads(row[0]) for row in rows]

    def locate(self, fid, oid=None):
        with self.lock:
            frame = self.record("frames", fid)
            source = self.record("sources", frame["source"])
            window = None
            if oid:
                item = self.item(oid)[0]
                require(item and item["frame"] == fid, "选图已改变")
                window = item["window"]
            return source, frame, window

    def remember(self, nav):
        require(isinstance(nav, dict) and len(pack(nav)) <= 4096 and
                all(v is None or type(v) in (str, int, bool) for v in nav.values()), "无效的浏览位置")
        self.setting("nav", nav)

    def changes(self, command):
        key = valid_id(command["item"])
        action = command["type"]
        item, rev, _, _ = self.item(key)
        if action == "create":
            require(not rev, "此切图已经存在")
            frame = self.record("frames", command["frame"])
            proposal = self.record("proposals", command["proposal"]) if command.get("proposal") else None
            if proposal:
                require(proposal["frame"] == frame["id"], "候选不在当前帧")
                require(not any((s["proposal"] or {}).get("id") == proposal["id"]
                                for s in self.samples(frame["id"])), "已切过此候选，请回到对应切图")
            require(not proposal or "circle" in proposal, "中心提示没有半径，请先补球")
            circle = proposal["circle"] if proposal else command["circle"]
            return {key: initial(frame, key, circle, proposal)}
        require(item and action == "edit", "无效的编辑动作")
        frame = self.record("frames", item["frame"])
        new = copy.deepcopy(item)
        new["circle"] = media.geometry(command.get("circle", item["circle"]), frame["size"])
        new["crop"] = command.get("crop", item["crop"])
        new["window"] = media.crop_window(new["circle"], new["crop"], frame["size"])
        if new["circle"] != item["circle"]:
            new["confirmed"].pop("circle", None)
        if new["crop"] != item["crop"] or new["window"] != item["window"]:
            new["confirmed"].pop("number", None)
            new["confirmed"].pop("kind", None)
        return {key: new}

    def history(self, key, undo):
        _, _, past, future = self.item(key)
        stack = past if undo else future
        require(stack, "已经没有可撤销或重做的步骤")
        target = stack[-1]
        row = self.db.execute("SELECT before,after FROM events WHERE id=?", (target,)).fetchone()
        changes = json.loads(row[0 if undo else 1])
        for other in changes:
            _, _, past, future = self.item(other)
            same = past if undo else future
            require(same and same[-1] == target, "关联图片已有后续改动，请先处理该图")
        return changes, target

    def validate(self, changes):
        """Check cross-item invariants, including commands produced by undo/redo."""

    def transact(self, cmd):
        """Commit navigation, all changes and their receipt in the same SQLite transaction."""
        op = valid_id(cmd["op"])
        with self.write():
            receipt = self.db.execute("SELECT request FROM events WHERE id=?", (op,)).fetchone()
            if receipt:
                require(json.loads(receipt[0]) == cmd, "操作编号重复且内容不同")
                return {"duplicate": True, **self.snapshot()}
            require(cmd["library"] == self.library_id and cmd["epoch"] == self.epoch(),
                    "有更新的工作库记录，已保留本次草稿，请重新核对")
            key = valid_id(cmd["item"])
            if "rev" in cmd:
                require(cmd["rev"] == self.item(key)[1], "当前图已有更新，未覆盖")
            action = cmd["type"]
            if action in ("undo", "redo"):
                changes, target = self.history(key, action == "undo")
            else:
                changes, target = self.changes(cmd), None
            if action != "edit":
                self.validate(changes)
            before = {}
            for oid, data in changes.items():
                old, rev, past, future = self.item(oid)
                before[oid] = old
                if action == "undo":
                    future.append(past.pop())
                elif action == "redo":
                    past.append(future.pop())
                elif data != old:
                    past.append(op)
                    future.clear()
                self.db.execute("INSERT INTO items VALUES (?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET "
                                "rev=excluded.rev, data=excluded.data, past=excluded.past, future=excluded.future",
                                (oid, rev+1, pack(data), pack(past), pack(future)))
            require(target or all(changes[k] != before[k] for k in changes), "没有需要保存的更改")
            epoch = self.epoch()+1
            self.setting("epoch", epoch)
            if "nav" in cmd:
                self.remember(cmd["nav"])
            stamp = datetime.datetime.now(datetime.timezone.utc).isoformat()
            self.db.execute("INSERT INTO events VALUES (?,?,?,?,?,?)",
                            (op, epoch, pack(cmd), pack(before), pack(changes), stamp))
            return dict(epoch=epoch, items=[self.summary(oid) for oid in changes])
