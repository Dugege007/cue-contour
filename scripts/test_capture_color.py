"""Colour profiles are derived from probed streams. No scene media are required."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import capture_color as C
import review_capture as R
from field_sources import manual_patches


class CaptureColorTest(unittest.TestCase):
    def setUp(self):
        self.hlg = {"transfer":"arib-std-b67","primaries":"bt2020","matrix":"bt2020nc","range":"tv",
                    "rotation":90,"channels":2,"sampleRate":48000,"width":1920,"height":1080}
        self.output = dict(self.hlg,transfer="bt709",primaries="bt709",matrix="bt709")
        self.times = [0,33001,69507,162702]

    def test_hlg_pq_and_wide_sdr_do_not_share_one_tone_curve(self):
        self.assertEqual(C.metadata({"color_transfer":"arib-std-b67"})["transfer"],"arib-std-b67")
        self.assertIn("npl=700,",C.conversion(self.hlg).filters)
        pq = C.conversion(dict(self.hlg,transfer="smpte2084"))
        self.assertIn("npl=100,",pq.filters)
        p3 = C.conversion(dict(self.hlg,transfer="iec61966-2-1",primaries="smpte432",range="pc"))
        self.assertIn("primaries=bt709",p3.filters)
        self.assertNotIn("tonemap",p3.filters)
        self.assertEqual("iec61966-2-1",p3.transfer)
        for meta in ({},self.output,{"transfer":"iec61966-2-1"},{"primaries":"smpte432"},
                     {"transfer":"arib-std-b67,drawtext"}):
            self.assertEqual("",C.conversion(meta).filters)

    def test_reject_dimensions_audio_tags_rotation_and_wrong_pts(self):
        plan = C.conversion(self.hlg)
        C.verify_proxy(self.hlg,self.output,self.times,[0,33000,69519,162701],plan)
        for field,value in [("height",1920),("rotation",270),("channels",1),("sampleRate",44100),
                            ("range","pc"),("matrix","bt2020nc"),("primaries","smpte432"),("transfer","unknown")]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                C.verify_proxy(self.hlg,dict(self.output,**{field:value}),self.times,self.times,plan)
        for bad in [[],self.times[1:],[0,33015,69507,162702],[0,33001,33001,162702]]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                C.verify_proxy(self.hlg,self.output,self.times,bad,plan)

    def test_no_overwrite_and_no_generated_sidecar_drawings(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            target = folder/"preview-sdr.mp4"
            target.write_bytes(b"untouched")
            with self.assertRaises(ValueError):
                C.render(folder/"original.mp4",target,C.conversion(self.hlg))
            self.assertEqual(b"untouched",target.read_bytes())
            source = dict(self.hlg,rawOnly=True,clipId="sample")
            with self.assertRaises(ValueError), patch.object(R,"probe",return_value=self.times):
                R.analyze(folder,meta=source,display=True)
            folder = folder/"new"
            folder.mkdir()
            def render(src,dst,plan):
                dst.write_bytes(b"checked")
            with patch.object(R,"probe",return_value=self.times), patch.object(C,"render",side_effect=render), \
                    patch.object(R,"stream_info",return_value=self.output):
                report = R.analyze(folder,meta=source,display=True)
            self.assertEqual(report["color"]["maxPtsErrorUs"],0)
            text = (folder/"review.html").read_text("utf-8")
            for part in ('href="original.mp4"','src="preview-sdr.mp4"','"events":[]'):
                self.assertIn(part,text)
            self.assertFalse((folder/"ar.jsonl").exists())

    def test_fitting_refuses_a_development_run_with_another_transform(self):
        with tempfile.TemporaryDirectory() as temp, patch("field_sources.stream_info",return_value=self.hlg):
            folder = Path(temp)
            with self.assertRaisesRegex(ValueError,"取色与冻结"):
                list(manual_patches(folder,{},[],Path(__file__),dict(self.hlg,toSdr="mobius_bt709")))

    def test_bad_proxy_never_becomes_a_playable_review(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            meta = dict(self.hlg,rawOnly=True,clipId="sample")
            with patch.object(R,"probe",side_effect=[self.times,self.times[1:]]), patch.object(C,"render"), \
                    patch.object(R,"stream_info",return_value=self.output), self.assertRaises(ValueError):
                R.analyze(folder,meta=meta,display=True)
            self.assertFalse((folder/"review.html").exists())
            self.assertFalse((folder/"preview-sdr.mp4").exists())


if __name__ == "__main__":
    unittest.main()
