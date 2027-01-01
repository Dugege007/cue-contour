"""Archive validation uses tiny deterministic fixtures. The decoder is exercised separately on Android exports."""
import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import review_capture as capture


def encoded(value):
    return json.dumps(value, separators=(",", ":")).encode()


def lines(*values):
    return b"".join(encoded(row)+b"\n" for row in values)


def digest(data):
    return hashlib.sha256(data).hexdigest()


class CaptureTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.id = str(uuid4())
        self.batch = {"schemaMajor": 1, "exportId": str(uuid4()),
                      "clips": [{"clipId": self.id, "channels": 0, "ar": True}]}
        self.meta = {"schemaMajor": 1, "clipId": self.id, "channels": 0, "width": 640,
                     "height": 480, "complete": True, "options": {}, "rotation": 0, "style": 1,
                     "summary": {"samples": 2, "paired": 2, "events": 2, "marks": 1}}
        self.rows = [{"sourceId": 1, "sample": 0, "ptsUs": 0, "paired": True, "draw": True},
                     {"sourceId": 2, "paired": False, "draw": False},
                     {"sourceId": 3, "sample": 1, "ptsUs": 80000, "paired": True, "draw": False}]
        self.parts = {"original.mp4": b"fixture", "ar.jsonl": lines(
            {"sourceId": 1, "style": 1, "state": "TRACKING", "width": 320, "height": 240,
             "rotation": 0, "rails16": [[0, 0, 192, 32]], "rack16": [], "circles16": []}),
            "events.jsonl": lines({"event": "DRAW", "timeNs": 12345, "penPx": 3, "sourceId": 1},
                                  {"event": "CLEAR", "timeNs": 10012345})}

    def run_check(self, extra=None, corrupt=False, wrong_size=False):
        name = str(uuid4())
        src = self.root / (name + ".zip")
        dest = self.root / name
        parts = dict(self.parts, **{"frames.jsonl": lines(*self.rows)})
        sizes = {k: len(v) for k, v in parts.items()}
        if wrong_size:
            sizes["original.mp4"] += 2
        self.meta.update({"sizes": sizes, "sha256": {k: digest(v) for k, v in parts.items()}})
        parts["manifest.json"] = encoded(self.meta)
        members = {"clips/" + self.id + "/" + k: v for k, v in parts.items()}
        members["batch.json"] = encoded(self.batch)
        members.update(extra or {})
        with zipfile.ZipFile(src, "w") as package:
            for k, value in members.items():
                package.writestr(k, value+b" " if corrupt and k.endswith(".mp4") else value)
            package.writestr("checksums.sha256", "".join(digest(v)+"  "+k+"\n" for k, v in members.items()))
        with patch.object(capture, "probe", return_value=[0, 80000]):
            result = capture.review(src, dest)
        return result["clips"][0], dest / "clips" / self.id

    def test_gap_is_not_a_video_sample(self):
        info, path = self.run_check()
        self.assertEqual((info["samples"], info["noVideo"], info["authorized"]), (2, 1, 1))
        self.assertIn("1,80000,3,", (path / "timeline.csv").read_text(encoding="utf-8"))
        self.assertIn('"events":[[0.0,0],[10.0,null]]', (path / "review.html").read_text(encoding="utf-8"))
        self.assertTrue((path.parent.parent / "report.json").exists())
        self.assertIn("clips/"+self.id+"/review.html",(path.parent.parent/"index.html").read_text("utf-8"))

    def test_ordinary_graphics_need_no_developer_status(self):
        self.parts["ar.jsonl"] = self.parts["ar.jsonl"].replace(b'"state":"TRACKING",', b"")
        info, _ = self.run_check()
        self.assertEqual(info["authorized"], 1)
        self.assertEqual(info["imu"], {})

    def test_paths_rejected_before_extraction(self):
        for path in ("../x.mp4", "clips/"+self.id+"/../../x.mp4", "clips/"+self.id+"/C:\\x.mp4"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.run_check(extra={path: b"x"})
        self.assertFalse((self.root / "x.mp4").exists())

    def test_digest_size_and_missing_files(self):
        with self.assertRaises(ValueError):
            self.run_check(corrupt=True)
        with self.assertRaises(ValueError):
            self.run_check(wrong_size=True)
        del self.parts["events.jsonl"]
        with self.assertRaises(ValueError):
            self.run_check()

    def test_unknown_version_foreign_id_or_duplicate(self):
        self.meta["schemaMajor"] = 9
        with self.assertRaises(ValueError):
            self.run_check()
        self.meta.update(schemaMajor=1, clipId=str(uuid4()))
        with self.assertRaises(ValueError):
            self.run_check()
        self.meta["clipId"] = self.id
        self.batch["clips"] *= 2
        with self.assertRaises(ValueError):
            self.run_check()

    def test_unmatched_source_stale_mark_or_pts_rejected(self):
        for key, value in [("ptsUs", 81200), ("draw", True), ("sourceId", 1), ("sample", 0), ("paired", False)]:
            before = self.rows[2][key]
            self.rows[2][key] = value
            with self.subTest(case=key), self.assertRaises(ValueError):
                self.run_check()
            self.rows[2][key] = before

    def test_data_parser_does_not_accept_ambiguous_numbers(self):
        for raw in ('{"x":1,"x":2}', '[NaN]', '{"x":1e500}', '[Infinity]'):
            with self.assertRaises(ValueError):
                capture.strict_json(raw)

    def test_reject_extra_private_material(self):
        self.parts["imu.csv"] = b""
        with self.assertRaises(ValueError):
            self.run_check()

    def test_raw_copy_prohibits_sidecars_and_no_synthetic_events_are_added(self):
        self.meta["rawOnly"] = True
        self.batch["clips"][0]["ar"] = False
        with self.assertRaises(ValueError):
            self.run_check()
        with self.assertRaises(ValueError):
            capture.review(self.root/"unused.mp4",self.root/"standalone",movie=True)
        with patch.object(capture,"probe",return_value=[0,14000]):
            capture.analyze(self.root,meta=self.meta)
        self.assertIn('"events":[]',(self.root/"review.html").read_text("utf-8"))
        self.assertFalse((self.root/"timeline.csv").exists())

    def test_no_overwrite(self):
        with self.assertRaises(FileExistsError):
            capture.review(self.root / "file.zip", self.root)


if __name__ == "__main__":
    unittest.main()
