"""Time boundaries, explicit media provenance, frame indexing and cuts."""
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from PIL import Image, ImageDraw

from annotator import imports, media, movie, scenes
from annotator.catalog import Catalog, describe
from annotator.store import uid
from capture_format import sha


def raw(key, at=None, duration=0, **metadata):
    return dict(id=key, taken=at, count=2 if duration else 1, duration=duration*1_000_000,
                timeline=[0, duration*500_000], **metadata)


class TimeGroups(unittest.TestCase):
    def test_gap_and_overlapping_long_clip(self):
        src = {s["id"]: s for s in [
            raw("a", "2026-12-31T20:00:00", 3600), raw("b", "2026-12-31T20:05:00"),
            raw("c", "2026-12-31T21:29:59"), raw("d", "2026-12-31T21:59:59"),
            raw("e", "2026-12-31T22:00:00", 0, table="A"),
            raw("f", "2026-12-31T22:00:02", 0, table="B"), raw("g"), raw("h")
        ]}
        plan = scenes.organize(src, zone="+08:00")
        groups = [scenes.find(plan, k, 0)["scene"] for k in "abcdefgh"]
        self.assertEqual(groups[:3], [groups[0]]*3)
        self.assertNotEqual(groups[2], groups[3])
        self.assertEqual(groups[3], groups[4])
        self.assertNotEqual(groups[4], groups[5])
        self.assertEqual(groups[6], groups[7])
        self.assertNotEqual(groups[6], groups[5])

    def test_cross_day_split_move_merge_and_reimport(self):
        src = {"a": raw("a", "2026-12-31T23:55:00", 1200), "b": raw("b", "2027-01-01T00:01:00")}
        p = scenes.organize(src, zone="+08:00")
        self.assertEqual(len(p["groups"]), 2)
        first = scenes.find(p, "a", 0)["scene"]
        second = scenes.find(p, "b", 0)["scene"]
        split = scenes.change(src, p, dict(kind="split", source="a", start=1, scene=first))
        last = scenes.find(split, "a", 1)["scene"]
        self.assertNotEqual(first, last)
        updated = scenes.organize(src, split, minutes=90)
        self.assertEqual(scenes.find(updated, "a", 1)["scene"], last)
        moved = scenes.change(src, updated, dict(kind="move", scene=last, target=second, source="a", start=1, end=2))
        self.assertEqual(scenes.find(moved, "a", 1)["scene"], second)
        merged = scenes.change(src, moved, dict(kind="merge", scene=second, target=first))
        self.assertEqual(scenes.find(merged, "b", 0)["scene"], first)
        with self.assertRaises(ValueError):
            scenes.change(src, split, dict(kind="move", scene=first, target=second, source="a", start=0, end=2))

    def test_no_fake_date(self):
        src = {"a": raw("a")}
        plan = scenes.organize(src)
        self.assertIsNone(plan["parts"][0]["begin"])
        fixed = scenes.change(src, plan, dict(kind="time", source="a", at="2026-12-31T23:55", zone="+08:00"))
        self.assertTrue(fixed["parts"][0]["begin"].endswith("+08:00"))
        with self.assertRaises(ValueError):
            scenes.organize(src, minutes=-1)


class Sources(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.book = Catalog(self.root/"db")
        self.addCleanup(self.book.close)
        self.src = self.root/"one.png"
        self.image = Image.new("RGB", (321, 181), "#166555")
        draw = ImageDraw.Draw(self.image)
        draw.ellipse([115, 65, 165, 115], fill="#fff")
        draw.ellipse([166, 65, 216, 115], fill="#ffa356")
        self.image.save(self.src)
        self.source = media.inspect_file(self.src)
        self.fid = media.frame_id(self.source["id"], 0)

    def change(self, action, oid, **kw):
        return self.book.transact(dict(library=self.book.library_id, op=uid(), type=action, item=oid,
                                       epoch=self.book.epoch(), **kw))["items"]

    def test_selected_recut_batch_and_identity(self):
        self.book.register(self.source, [dict(circle=[140, 90, 25]), dict(circle=[191, 90, 25])])
        self.assertFalse(self.book.register(self.source))
        a, b = self.book.details(self.fid)["proposals"]
        oid = uid()
        self.change("create", oid, frame=self.fid, proposal=b["id"])
        self.assertEqual(len(self.book.snapshot()["items"]), 1)
        cut = self.change("edit", oid, crop={"rect": [164, 63, 219, 118]})[0]
        self.assertEqual(cut["circle"], b["circle"])
        self.assertEqual(cut["window"], [164, 63, 219, 118])
        import io
        result = Image.open(io.BytesIO(self.book.pixels(self.fid, oid)))
        self.assertEqual(result.tobytes(), self.image.crop(tuple(cut["window"])).tobytes())
        self.change("create", uid(), frame=self.fid, circle=a["circle"])
        self.assertEqual(len(self.book.samples(self.fid)), 2)
        self.assertEqual(self.source["digest"], sha(self.src))
        with self.assertRaises(ValueError):
            self.change("edit", oid, crop={"rect": [48, 72, 44, 90]})

    def test_cut_preview_history(self):
        self.book.register(self.source, [dict(circle=[140, 90, 25]), dict(circle=[191, 90, 25])])
        cuts = [dict(item=uid(), proposal=p["id"]) for p in self.book.details(self.fid)["proposals"]]
        self.change("batch", cuts[0]["item"], frame=self.fid, cuts=cuts)
        self.change("undo", cuts[1]["item"])
        self.assertFalse(self.book.samples(self.fid))
        self.change("redo", cuts[0]["item"])
        self.assertEqual(len(self.book.samples(self.fid)), 2)

    def test_unknown_direction_broken_file_and_replacement(self):
        self.book.register(self.source)
        damaged = self.root/"bad.png"
        damaged.write_bytes(b"invalid photo")
        other = self.root/"other"
        other.mkdir()
        self.image.transpose(Image.Transpose.FLIP_LEFT_RIGHT).save(other/"one.png")
        exif = Image.Exif()
        exif[274] = 17
        self.image.save(self.root/"unknown.jpg", exif=exif)
        entries, issues = imports.prepare([damaged, other, self.root/"unknown.jpg", self.root/"lost.jpg"])
        self.assertEqual(len(issues), 3)
        self.assertEqual(describe(entries, issues, [self.source])["files"][0]["state"], "同名异件")
        with self.assertRaises(ValueError):
            self.book.import_batch(entries)
        self.book.import_batch(entries, allow_changed=True)
        self.assertEqual(len(self.book.snapshot()["sources"]), 2)
        with self.assertRaises(ValueError):
            imports.child(other, "../one.png")

    def test_projection_and_mapping(self):
        self.image.crop((120, 70, 160, 110)).save(self.root/"local.png")
        entry = dict(file="local.png", original="one.png", sha256=sha(self.src), sample=0, size=list(self.image.size),
                     rect=[120, 70, 160, 110], circle=[19, 20, 15])
        pack = list(imports.mapping(self.root, dict(crops=[entry])))
        self.assertEqual(self.book.import_batch(pack, seed=True)["cuts"], 1)
        self.assertEqual(self.book.snapshot()["items"][0]["circle"], [139, 90, 15])
        self.assertEqual(self.book.import_batch(pack, seed=True)["cuts"], 0)
        entry["rect"] = [2, 2, 42, 42]
        with self.assertRaises(ValueError):
            list(imports.mapping(self.root, dict(crops=[entry])))
        with self.assertRaises(ValueError):
            imports.projection(self.source, [640, 480])

    def test_local_blind_and_reference(self):
        local = self.root/"crop.png"
        self.image.crop((120, 70, 160, 110)).save(local)
        ref = self.root/"reference.png"
        self.image.crop((100, 70, 160, 110)).save(ref)
        for path, mode in [(local, "cropLocal"), (ref, "reference"), (self.src, "blind")]:
            entries, errors = imports.prepare([path], mode)
            self.assertFalse(errors)
            self.book.import_batch(entries)
        a, b = self.book.snapshot()["items"]
        self.assertTrue(a["optOut"] and b["optOut"])
        with self.assertRaises(ValueError):
            self.change("edit", b["id"], circle=[10, 10, 8])
        self.change("edit", a["id"], circle=[10, 10, 8])
        with self.assertRaises(ValueError):
            self.book.detect(self.fid)
        with self.assertRaises(ValueError):
            self.book.register(self.source)
        self.assertTrue(self.change("create", uid(), frame=self.fid, circle=[1, 1, 4])[0]["blind"])

    def test_find_and_edit_without_overwrite(self):
        self.book.register(self.source)
        before = self.change("create", uid(), frame=self.fid, circle=[12, 10, 5])[0]
        found = self.book.detect(self.fid, 40, 58)
        self.assertGreater(found["count"], 0)
        self.assertEqual(before, self.book.summary(before["id"]))
        self.assertEqual(len(self.book.detect(self.fid, 40, 58)["details"]["proposals"]), found["count"])

    def test_manual_time_revert_and_no_overwrite(self):
        self.book.register(self.source)
        old = self.book.snapshot()
        req = dict(kind="time", source=self.source["id"], at="2026-12-28T20:10", zone="+08:00")
        preview = self.book.arrange(req, True, self.book.epoch())
        self.assertEqual(old, self.book.snapshot())
        self.assertTrue(preview["parts"][0]["begin"])
        self.book.arrange(req, False, self.book.epoch())
        after = self.book.arrange(dict(kind="revert"), False, self.book.epoch())
        self.assertEqual(after["plan"], old["plan"])
        self.assertEqual(after["sources"], old["sources"])

    @unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "requires FFmpeg")
    def test_video_seek_pts_and_rotation(self):
        for i, (size, rate, rotate) in enumerate([("192x116", 25, 0), ("208x138", 30, 90)]):
            path = self.root / f"sample{i}.mp4"
            cmd = ["ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi",
                   "-i", f"testsrc2=size={size}:rate={rate}:duration=0.8", "-vf",
                   "setpts=if(lt(N\\,6)\\,N\\,N+2)/FRAME_RATE/TB", "-fps_mode", "vfr", "-c:v", "mpeg4", str(path)]
            subprocess.run(cmd, check=True)
            if rotate:
                turned = self.root/"turned.mp4"
                help_text = subprocess.check_output(["ffmpeg", "-hide_banner", "-h", "full"])
                rotate_args = (["-display_rotation:v:0", "90", "-i", str(path)] if b"-display_rotation" in help_text
                               else ["-i", str(path), "-metadata:s:v:0", "rotate=90"])
                subprocess.run(["ffmpeg", "-nostdin", "-v", "error", *rotate_args, "-c", "copy", str(turned)],
                               check=True)
                path = turned
            src = media.inspect_file(path)
            self.assertEqual(src["size"], [138, 208] if rotate else [192, 116])
            times = src["timeline"]
            self.assertGreater(times[6]-times[5], times[4]-times[3])
            f = media.frame_info(src, 8)
            self.assertEqual(media.pixel_hash(movie.decode(src, path, f)),
                             media.pixel_hash(movie._read(src, path, f, False)))
            with self.assertRaises(ValueError):
                movie.decode(src, path, dict(f, pts=times[7]))
            self.book.register(src)
            self.book.pixels(f["id"])
            item = self.change("create", uid(), frame=f["id"], circle=[55, 64, 13])[0]
            follow = media.frame_info(src, 9)
            self.book.pixels(follow["id"])
            replacement = self.change("create", uid(), frame=follow["id"], circle=[55, 64, 13])[0]
            self.change("replace", replacement["id"], **{"from": item["id"], "remove": True})
            self.assertTrue(self.book.summary(item["id"])["removed"])
            self.change("undo", replacement["id"])
            self.assertFalse(self.book.summary(item["id"])["removed"])
            fake = self.root/"rerun.jsonl"
            fake.write_text(json.dumps(dict(sample=1, ptsUs=0, mark=None))+"\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                imports.replay(src, self.root, {"rerun": {"visualSize": src["size"]}}, lambda *_: None)


if __name__ == "__main__":
    unittest.main()
