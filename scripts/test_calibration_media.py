"""Check the calibration decoder independently of the JVM detector."""
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from PIL import Image, ImageCms

import calibration_media as media
import calibrate_stripes as calibration


class InputColorTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def test_icc_and_exif_are_applied_without_overwriting_the_source(self):
        path = self.root / "turn.jpg"
        original = Image.new("RGB", (21, 13), (200, 25, 15))
        exif = original.getexif()
        exif[274] = 6
        icc = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
        original.save(path, icc_profile=icc, exif=exif)
        before = path.read_bytes()
        info = {}
        (index, photo), = calibration.frames(path, 1, info)
        self.assertEqual((index, photo.shape), (0, (21, 13, 3)))
        self.assertEqual(info["transform"], "photo_icc_srgb_v1")
        self.assertEqual(info["sourceOrientation"], 6)
        self.assertEqual(len(info["iccSha256"]), 64)
        self.assertGreater(photo[2, 2, 2], 175)
        self.assertLess(photo[2, 2, 0], 25)
        self.assertEqual(path.read_bytes(), before)

    def test_invalid_icc_cannot_silently_supply_training_pixels(self):
        path = self.root / "invalid.png"
        Image.new("RGB", (12, 18)).save(path, icc_profile=b"broken")
        with self.assertRaises(ValueError):
            list(calibration.frames(path, 3))
        old = {}
        Image.new("RGB", (12, 18)).save(path)
        list(calibration.frames(path, 3, old, legacy_decode=True))
        self.assertEqual(old, {"transform":"opencv_legacy"})

    def decoded(self, payload, code=0, declared=3):
        meta = {"width":2, "height":1, "rotation":90, "transfer":"arib-std-b67", "primaries":"bt2020"}
        with patch.object(media, "profile", return_value=(["-i","input.mp4"],meta,declared)), \
                patch.object(media, "presentation_count", return_value=3) as recount, \
                patch.object(media.subprocess, "Popen") as process:
            child = process.return_value.__enter__.return_value
            child.stdout = io.BytesIO(payload)
            child.wait.return_value = child.poll.return_value = code
            info = {}
            frames = list(calibration.frames(self.root/"input.mp4", 2, info))
            command = process.call_args.args[0]
            self.assertEqual(info["transform"],media.conversion(meta).name)
            self.assertEqual(recount.called,declared != 3)
            self.assertIn("-noautorotate",command)
            self.assertIn(media.conversion(meta).filters+",transpose=clock",command[command.index("-vf")+1])
            return frames

    def test_sample_indexes_rotation_and_rgb_order(self):
        frames = self.decoded(bytes(range(12)))
        self.assertEqual([n for n,_ in frames],[0,2])
        self.assertEqual(frames[0][1].shape,(2,1,3))
        self.assertEqual(frames[1][1][0,0].tolist(),[8,7,6])

    def test_container_sample_count_can_differ_from_presented_frames(self):
        frames = self.decoded(bytes(range(12)),declared=5)
        self.assertEqual(len(frames),2)

    def test_extraction_rejects_partial_frame_missing_frame_or_codec_error(self):
        for length,code in ((11,0),(6,0),(12,1)):
            with self.subTest(length=length,code=code), self.assertRaises(ValueError):
                self.decoded(bytes(range(length)),code)
        with self.assertRaises(ValueError):
            list(calibration.frames(self.root/"input.mp4",0))
