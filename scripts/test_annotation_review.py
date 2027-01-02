"""Reopen, multi-view corrections and exclusion safety with generated input only."""
import tempfile
import unittest
from pathlib import Path

from PIL import Image

from annotator import media
from annotator.review import Review
from annotator.store import uid
from capture_format import sha


def series(folder, book):
    """Eight synthetic views with a suggested ten and a separate physical two in the first."""
    entries = []
    for index in range(8):
        p = folder / f"{index}.png"
        pic = Image.new("RGB", (320, 200), (0, 110+index, 73))
        exif = Image.Exif()
        exif[36867] = f"2026:12:31 15:24:0{index}"
        pic.save(p, exif=exif)
        source = media.inspect_file(p)
        source.update(game="game", set="kit", series="shared")
        rows = [dict(origin="旧手标", circle=[160, 100, 25], n=10, entity="a", game="game")]
        if index == 0:
            rows.append(dict(origin="旧手标", circle=[40, 50, 20], n=2, entity="b", game="game"))
        entries.append((source, {0: rows}))
    book.import_batch(entries, seed=True)
    return entries


class Workflow(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.library = self.root/"work"
        self.book = Review(self.library)
        self.addCleanup(lambda: self.book.close())
        self.raw = series(self.root, self.book)
        self.ten = [o["id"] for o in self.all() if o.get("suggested") == 10]
        self.two = next(o["id"] for o in self.all() if o.get("suggested") == 2)
        self.a, self.b, self.c = self.ten[:3]

    def all(self):
        return self.book.snapshot()["items"]

    def cmd(self, key, act, **props):
        return dict(type=act, item=key, op=uid(), epoch=self.book.epoch(), library=self.book.library_id, **props)

    def submit(self, key, act, **props):
        self.book.transact(self.cmd(key, act, **props))
        return self.book.summary(key)

    def reopen(self):
        self.book.close()
        self.book = Review(self.library)

    def test_one_of_eight_reassign_and_restore(self):
        before = self.all()
        self.assertEqual(len(self.ten), 8)
        cmd = self.cmd(self.c, "move", target=self.two)
        preview = self.book.preview(cmd)
        self.assertEqual(preview["ids"], [self.c])
        self.assertEqual(self.all(), before)
        self.book.transact(cmd)
        self.assertEqual(sum(o.get("suggested") == 10 for o in self.all()), 7)
        self.assertEqual(sum(o.get("suggested") == 2 for o in self.all()), 2)
        self.assertEqual(self.book.summary(self.c)["circle"], [160, 100, 25])
        self.reopen()
        self.assertEqual(self.submit(self.c, "undo")["suggested"], 10)
        self.assertEqual(self.submit(self.c, "redo")["suggested"], 2)
        with self.assertRaisesRegex(ValueError, "同一帧"):
            self.submit(self.a, "move", target=self.two)
        for src, _ in self.raw:
            self.assertEqual(src["digest"], sha(Path(src["path"])))

    def test_atomic_entity_lock_and_interleaving(self):
        self.submit(self.b, "lock")
        cmd = dict(scope="entity", n=9, kind="STRIPE")
        before = self.all()
        with self.assertRaisesRegex(ValueError, "锁定"):
            self.submit(self.a, "classify", **cmd)
        self.assertEqual(before, self.all())
        self.submit(self.b, "lock")
        self.submit(self.a, "classify", **cmd)
        self.assertEqual(sum(o["n"] == 9 for o in self.all()), 8)
        self.submit(self.c, "edit", circle=[140, 110, 20])
        with self.assertRaisesRegex(ValueError, "后续改动"):
            self.submit(self.a, "undo")
        self.submit(self.c, "undo")
        self.submit(self.a, "undo")
        self.assertEqual(sum(o["n"] == 9 for o in self.all()), 0)
        self.submit(self.a, "redo")
        self.assertEqual(sum(o["n"] == 9 for o in self.all()), 8)
        self.assertIsNone(self.book.summary(self.two)["n"])

    def test_separate_navigation_history_and_restart(self):
        self.submit(self.a, "edit", circle=[160, 100, 25.5], nav={"item": self.a})
        self.submit(self.b, "edit", circle=[161, 101, 25], nav={"item": self.b})
        self.reopen()
        self.assertEqual(self.book.snapshot()["nav"]["item"], self.b)
        self.assertEqual(self.submit(self.a, "undo")["circle"], [160, 100, 25])
        self.assertEqual(self.book.summary(self.b)["circle"], [161, 101, 25])
        self.assertEqual(self.submit(self.a, "redo")["circle"], [160, 100, 25.5])
        self.assertFalse(any(o["confirmed"] for o in self.all()))

    def test_preview_same_identity_and_late_proposal(self):
        planned = self.cmd(self.b, "classify", newBall=True, n=2, kind="SOLID")
        preview = self.book.preview(planned)["items"][0]
        self.book.transact(planned)
        self.assertEqual(self.book.summary(self.b)["ball"], preview["ball"])
        self.submit(self.b, "confirm", fields=["kind", "circle"])
        before = self.book.summary(self.b)
        # A later run appends another candidate for this picture without editing the cut.
        src, _ = self.raw[1]
        self.book.import_batch([(src, {0: [dict(origin="电脑复算", circle=[161, 100, 27])]})], seed=True)
        self.assertEqual(before, self.book.summary(self.b))
        self.assertEqual(len(self.book.samples(before["frame"])), 1)
        self.assertEqual(len(self.book.details(before["frame"])["proposals"]), 2)

    def test_unchanged_initiator_can_undo_whole_batch(self):
        self.submit(self.a, "classify", n=10, kind="STRIPE")
        self.submit(self.a, "confirm", fields=["kind"])
        first = self.book.summary(self.a)
        self.submit(self.a, "classify", n=10, kind="STRIPE", scope="entity")
        self.assertEqual(sum(o["n"] == 10 for o in self.all()), 8)
        self.assertEqual(self.book.summary(self.a)["confirmed"], first["confirmed"])
        self.submit(self.a, "undo")
        self.assertEqual(sum(o["n"] == 10 for o in self.all()), 1)
        self.assertEqual(self.book.summary(self.a)["confirmed"], first["confirmed"])

    def test_parent_and_child_removals_survive_restart(self):
        fid = self.book.summary(self.a)["frame"]
        self.submit(self.a, "remove", reason="重复")
        self.submit(self.two, "removeFrame", reason="整帧过曝")
        self.reopen()
        with self.assertRaisesRegex(ValueError, "先恢复"):
            self.submit(self.a, "restore")
        with self.assertRaisesRegex(ValueError, "先恢复"):
            self.submit(uid(), "create", frame=fid, circle=[280, 120, 15])
        self.submit(self.two, "restoreFrame")
        self.assertFalse(self.book.summary(self.two)["parent"])
        self.assertEqual(self.book.summary(self.a)["removed"]["reason"], "重复")
        self.assertFalse(self.book.summary(self.b)["parent"])
        self.assertFalse(self.submit(self.a, "restore")["removed"])
        for o in self.all():
            self.assertFalse(o.get("nonBall"))

    def test_remove_empty_frame_reimport_and_history(self):
        raw = self.root / "empty.png"
        Image.new("RGB", (80, 60), "#48936c").save(raw)
        src = media.inspect_file(raw)
        entry = (src, {0: [dict(origin="旧手标", circle=[30, 20, 5], n=4)]})
        self.book.import_batch([entry])
        frame = media.frame_info(src)["id"]
        key = self.book.frame_key(frame)
        self.submit(key, "excludeEmpty", frame=frame, reason="模糊")
        self.reopen()
        self.assertEqual(self.book.import_batch([entry], seed=True)["cuts"], 0)
        self.assertFalse(self.book.samples(frame))
        with self.assertRaisesRegex(ValueError, "先恢复"):
            self.submit(uid(), "create", frame=frame, circle=[30, 20, 5])
        self.submit(key, "excludeEmpty", frame=frame, restore=True)
        self.assertEqual(self.book.import_batch([entry], seed=True)["cuts"], 1)
        with self.assertRaisesRegex(ValueError, "已有切图"):
            self.submit(key, "undo")
        self.assertEqual(len(self.book.samples(frame)), 1)
        self.assertEqual(src["digest"], sha(raw))

    def test_restore_collision_checked_even_on_undo(self):
        self.submit(self.a, "remove", reason="模糊")
        key = uid()
        self.submit(key, "create", frame=self.book.summary(self.a)["frame"], circle=[40, 32, 5])
        self.submit(key, "move", target=self.b)
        for method in ["restore", "undo"]:
            with self.assertRaisesRegex(ValueError, "同一帧"):
                self.submit(self.a, method)
        self.assertTrue(self.book.summary(self.a)["removed"])

    def test_mixed_sets_and_numbers(self):
        self.submit(self.a, "classify", kind="STRIPE", n=10)
        with self.assertRaisesRegex(ValueError, "同帧"):
            self.submit(self.two, "classify", kind="STRIPE", n=10)
        y = self.submit(self.two, "classify", kind="STRIPE", n=10, newBall=True, mixed=True, set="other")
        self.assertIn("mixed", y["quality"])
        self.assertNotEqual(y["ball"], self.book.summary(self.a)["ball"])
        with self.assertRaisesRegex(ValueError, "同一实物"):
            self.submit(self.b, "classify", kind="SOLID", n=2)
        self.submit(self.b, "classify", kind="SOLID", n=2, newBall=True)
        self.submit(self.c, "classify", kind="STRIPE", n=10)
        self.submit(self.c, "confirm", fields=["number"], evidence="visibleDigit")
        self.assertEqual(set(self.book.summary(self.c)["confirmed"]), {"number"})
        self.assertFalse(self.submit(self.c, "quality", flags=["unreadable"])["confirmed"])

    def test_confirmation_and_invalidation(self):
        with self.assertRaises(ValueError):
            self.submit(self.b, "confirm", fields=["number"], evidence="visibleDigit")
        o = self.submit(self.b, "confirm", fields=["circle"])
        self.assertEqual(set(o["confirmed"]), {"circle"})
        self.submit(self.b, "classify", kind="STRIPE", n=None)
        self.submit(self.b, "confirm", fields=["kind"])
        self.assertEqual(set(self.book.summary(self.b)["confirmed"]), {"kind", "circle"})
        self.submit(self.b, "quality", flags=["uncertain"])
        with self.assertRaises(ValueError):
            self.submit(self.b, "confirm", fields=["circle"])
        self.submit(self.b, "quality", flags=["clear"])
        self.submit(self.b, "confirm", fields=["circle"])
        o = self.submit(self.b, "edit", circle=[160.5, 100, 25.125])
        self.assertNotIn("circle", o["confirmed"])
        self.assertEqual(o["lastCircle"], [160, 100, 25])
        self.assertIn("circle", self.submit(self.b, "undo")["confirmed"])
        self.submit(self.b, "move", target=self.two)
        self.assertEqual(set(self.book.summary(self.b)["confirmed"]), {"circle"})
        self.assertFalse(self.submit(self.b, "nonBall")["confirmed"])
        with self.assertRaises(ValueError):
            self.submit(self.b, "confirm", fields=["circle"])

    def test_independent_evidence_and_batch(self):
        self.submit(self.a, "classify", kind="CUE", n=0, newBall=True)
        with self.assertRaises(ValueError):
            self.submit(self.a, "confirm", fields=["number"], evidence="visibleDigit")
        self.submit(self.a, "confirm", fields=["number"], evidence="distinctive")
        with self.assertRaises(ValueError):
            self.submit(self.two, "classify", kind="STRIPE", n=8)
        self.submit(self.two, "classify", kind="BLACK", n=8)
        with self.assertRaises(ValueError):
            self.submit(self.two, "confirm", fields=["number"], evidence="otherPhoto")
        self.submit(self.two, "confirm", fields=["number"], evidence="otherPhoto", note="image 3")
        self.submit(self.b, "optOut", scope="selection", selected=[self.b, self.c], value=True)
        self.assertEqual(sum(o["optOut"] for o in self.all()), 2)
        self.submit(self.c, "undo")
        self.assertEqual(sum(o["optOut"] for o in self.all()), 0)


if __name__ == "__main__":
    unittest.main()
