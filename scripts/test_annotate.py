"""Storage and local transport contracts. All media are created in isolated test folders."""
import json
import sqlite3
import tempfile
import threading
import unittest
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from PIL import Image

from annotator import media
from annotator.server import Workbench
from annotator.store import Library, uid
from capture_format import sha


class WorkbenchCase(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.src = self.folder / "one.png"
        Image.new("RGB", (1920, 1080), "#207451").save(self.src)
        self.source = media.inspect_file(self.src)
        self.book = Library(self.folder / "library")
        self.addCleanup(lambda: self.book.close())
        self.book.register(self.source, [dict(origin="test", circle=[960, 540, 26])])
        self.fid = media.frame_id(self.source["id"], 0)
        self.pid = self.book.details(self.fid)["proposals"][0]["id"]
        self.oid = uid()

    def cmd(self, action, key=None, **fields):
        return dict(type=action, op=uid(), item=key or self.oid, library=self.book.library_id,
                    epoch=self.book.epoch(), **fields)

    def apply(self, action, key=None, **fields):
        return self.book.transact(self.cmd(action, key, **fields))["items"][0]

    def add(self, key=None, circle=None, frame=None):
        args = dict(circle=circle) if circle else dict(proposal=self.pid)
        return self.apply("create", key, frame=frame or self.fid, **args)


class Editing(WorkbenchCase):
    def test_geometry_round_trip_and_undo(self):
        self.add()
        self.apply("edit", circle=[962, 539, 26])
        self.apply("edit", circle=[962, 539, 25.5])
        self.assertEqual(self.apply("undo")["circle"], [962, 539, 26])
        self.assertEqual(self.apply("undo")["circle"], [960, 540, 26])
        self.apply("redo")
        self.assertEqual(self.apply("redo")["circle"], [962, 539, 25.5])
        self.apply("undo")
        change = self.apply("edit", circle=[962, 539, 24], nav={"item": self.oid, "frame": self.fid})
        self.assertEqual(change["window"], [926, 503, 998, 575])
        self.assertFalse(change["redo"])
        self.assertEqual(change["proposal"]["circle"], [960, 540, 26])
        self.book.close()
        self.book = Library(self.folder / "library")
        self.assertEqual(self.book.snapshot()["nav"]["item"], self.oid)
        self.assertEqual(self.book.summary(self.oid), change)
        self.assertEqual(self.apply("undo")["circle"], [962, 539, 26])
        self.assertEqual(self.apply("redo")["circle"], [962, 539, 24])

    def test_manual_partial_invalid_and_duplicate(self):
        item = self.add(circle=[0, 1, 5])
        self.assertIsNone(item["proposal"])
        self.assertEqual(item["window"], [0, 0, 8, 9])
        for circle in [[0, 0, 0], [10, 1, .49], [0, -1, 1], [1920, 1, 1], [10, 1080, 1], [0, 1, 541],
                       [0, 1, True], [1, float("inf"), 1], [1, 1, float("nan")]]:
            with self.assertRaises(ValueError):
                self.apply("edit", circle=circle)
        self.assertEqual(self.book.summary(self.oid), item)
        self.assertTrue(self.apply("undo")["hidden"])
        self.assertTrue(self.apply("redo")["undo"])
        self.add(uid())
        with self.assertRaises(ValueError):
            self.add(uid())
        self.assertEqual(len(self.book.samples(self.fid)), 2)

    def test_receipt_revision_and_rollback(self):
        cmd = self.cmd("create", frame=self.fid, proposal=self.pid)
        wrong = self.cmd("edit", circle=[0, 0, 5])
        self.book.transact(cmd)
        self.assertTrue(self.book.transact(cmd)["duplicate"])
        for bad in [dict(cmd, item=uid()), wrong, self.cmd("edit", rev=0, circle=[6, 2, 3])]:
            with self.assertRaises(ValueError):
                self.book.transact(bad)
        before = self.book.snapshot()
        self.book.db.execute("CREATE TRIGGER fail BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT,'full'); END")
        with self.assertRaises(sqlite3.Error):
            self.apply("edit", circle=[920, 531, 30], nav={"item": self.oid})
        self.assertEqual(before, self.book.snapshot())

    def test_orientation_and_replacement(self):
        for direction in (6, 8):
            img = Image.new("RGB", (83, 39), "#275639")
            exif = Image.Exif()
            exif[274] = direction
            path = self.folder / f"rot{direction}.png"
            img.save(path, exif=exif)
            before = sha(path)
            src = media.inspect_file(path)
            self.assertEqual(src["size"], [39, 83])
            self.assertEqual(media.decode(src, media.frame_info(src)).shape[:2], (83, 39))
            self.assertEqual(before, sha(path))
            img.save(path)
            with self.assertRaises(ValueError):
                media.decode(src, media.frame_info(src))

    def test_no_implicit_migration(self):
        other = self.folder / "future"
        other.mkdir()
        db = sqlite3.connect(other / "annotations.sqlite3")
        db.execute("PRAGMA user_version=999")
        db.close()
        with self.assertRaises(ValueError):
            Library(other)

    def test_session_scope_and_second_tab(self):
        server = Workbench(self.book)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        client = uid()

        def post(route, who=client, auth=None, origin=None, **args):
            headers = {"Origin": origin or server.origin, "X-Session": auth or server.token,
                       "Content-Type": "application/json"}
            req = Request(server.origin + "/api/" + route, json.dumps(dict(client=who, **args)).encode(), headers)
            try:
                with urlopen(req, timeout=5) as response:
                    return json.load(response)
            except HTTPError as err:
                err.close()
                raise

        with self.assertRaises(HTTPError):
            post("open", auth="missing")
        with self.assertRaises(HTTPError):
            post("open", origin="http://unrelated.invalid")
        data = post("open")
        self.assertTrue(data["writable"])
        self.assertNotIn("path", data["sources"][0])
        self.assertNotIn("stat", data["sources"][0])
        other = uid()
        self.assertFalse(post("open", other)["writable"])
        with self.assertRaises(HTTPError):
            post("nav", other, nav={"item": self.oid})
        with self.assertRaises(HTTPError):
            post("image", frame=str(self.src))
        post("release")
        self.assertTrue(post("open", other)["writable"])
        self.assertTrue(post("takeover")["writable"])
        self.assertFalse(post("ping", other)["writable"])
        with self.assertRaises(HTTPError):
            post("nav", other, nav={"item": self.oid})
        self.assertTrue(post("ping")["writable"])


if __name__ == "__main__":
    unittest.main()
