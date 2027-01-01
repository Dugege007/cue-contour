"""Small DEPTH16 samples include ambiguous and unmatched camera callback times."""
import json
import struct
import tempfile
import unittest
from pathlib import Path

from capture_depth import camera, measurements, validate_members, DEPTH


class DepthTest(unittest.TestCase):
    def setUp(self):
        staging = tempfile.TemporaryDirectory()
        self.addCleanup(staging.cleanup)
        self.root = Path(staging.name)
        (self.root/"depth").mkdir()
        self.pix = struct.pack("<HHHH", 90, 0, 0x2003, 0xe009)
        self.data = self.root/"depth/D0001.bin"
        self.data.write_bytes(self.pix*2)
        self.reading = {"seq": 1, "clipId": "c", "width": 2, "height": 2, "pixelStride": 2, "rowStride": 4,
                        "inputPixelStride": 2, "inputRowStride": 8, "offset": 0, "length": 8, "captureNs": 4,
                        "receivedNs": 5, "format": "DEPTH16", "file": "D0001.bin", "byteOrder": "LE",
                        "usable": 2, "highestConfidence": 1, "sourceId": 1, "sameImageTimeSourceId": 1}
        self.next = dict(self.reading, offset=8, seq=2, captureNs=10, receivedNs=11, sameImageTimeSourceId=2)
        del self.next["sourceId"]
        self.calibration = {"depthStatus": "paired_session", "depthSize": "2x2"}
        self.meta = {"clipId": "c", "cameraRecords": 2, "cameraMatches": 1,
                     "depth": {"format": "DEPTH16", "distanceUnit": "mm", "registered": False,
                               "distanceAxis": "unknown", "stored": 2, "timeMatched": 1,
                               "validPixels": 4, "sameImageTime": 2}}
        self.record = {"seq": 1, "clipId": "c", "timestampNs": 4, "receivedNs": 6}
        self.frames = [{"sourceId": 1, "captureNs": 4, "sample": 0, "camera": self.record},
                       {"sourceId": 2, "captureNs": 10, "sample": 1}]

    def read(self, **changes):
        (self.root/"depth/index.jsonl").write_text(json.dumps(self.reading)+"\n"+json.dumps(dict(self.next, **changes)))
        return measurements(self.root,self.meta,self.frames,self.calibration)

    def callbacks(self, time):
        (self.root/"camera.jsonl").write_text(json.dumps(self.record)+"\n"+
                                               json.dumps(dict(self.record, seq=2, timestampNs=time)))
        return camera(self.root,self.meta,self.frames)

    def test_equal_image_times_do_not_establish_a_metadata_match(self):
        self.assertEqual(1, self.callbacks(9)["matched"])
        self.assertEqual(1, self.read()["videoSamplesWithMetadata"])
        self.assertIn("2,10,2,,,2,1,8", (self.root/"depth.csv").read_text())

    def test_wrong_offset_stride_lens_or_stamps(self):
        for item in [dict(file="../bin"), dict(captureNs=4), dict(seq=8), dict(sourceId=2), dict(inputRowStride=3),
                     dict(clipId="d"), dict(length=4), dict(offset=7), dict(sameImageTimeSourceId=1),
                     dict(highestConfidence=2), dict(byteOrder="BE"), dict(usable=0)]:
            with self.subTest(item=item), self.assertRaises(ValueError):
                self.read(**item)
        self.calibration["depthStatus"] = "exclusive_or_unknown"
        with self.assertRaises(ValueError):
            self.read()

    def test_truncation_duplicate_times_and_untrusted_registration(self):
        with self.assertRaises(ValueError):
            self.callbacks(4)
        self.meta["depth"]["registered"] = True
        with self.assertRaises(ValueError):
            self.read()
        self.meta["depth"]["registered"] = False
        self.data.write_bytes(self.pix)
        with self.assertRaises(ValueError):
            self.read()

    def test_no_hidden_depth_in_public_movie_or_incomplete_sidecar(self):
        validate_members({}, set(), False)
        validate_members(self.meta, DEPTH | {"camera.jsonl"}, True)
        for full, members in [(True, DEPTH), (True, {"camera.jsonl"}), (False, DEPTH), (False, set())]:
            with self.assertRaises(ValueError):
                validate_members(self.meta, members, full)
