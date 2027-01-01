import tempfile
import unittest
from pathlib import Path

import rerun_capture as replay
from capture_format import geometry


class ReplayTest(unittest.TestCase):
    def setUp(self):
        self.meta = dict(height=720,width=1280,rotation=90,clock="REALTIME",imuSync="realtime_not_verified")
        self.cal = dict(clock="REALTIME",mirrored=False,orientation=90,intrinsics=[1000,1000,620,310,0])
        self.frame = dict(paired=True,captureNs=10,receivedNs=12,crop=[0,0,1280,720,90],
                          sensorToBuffer=[1,0,10,0,1,20,0,0,1])
        self.mark = dict(width=450,height=800,rotation=90,rails16=[],rack16=[],
                         circles16=[[1600,3200,144,1]],diagnostics={"untrusted":123})
        self.label = dict(style=1,inferred=True,text="推断 3 号",x=220,y=101,size=14)

    def test_discard_diagnostics_and_reject_false_labels(self):
        copy = geometry(dict(self.mark,label=dict(self.label,extra="device")),self.meta)
        self.assertNotIn("diagnostics",copy)
        self.assertEqual(copy["label"], self.label)
        for bad in [dict(label=dict(self.label,inferred=False)),dict(label=dict(self.label,text="推断 0 号")),
                    dict(label=dict(self.label,x=900)),dict(label=dict(self.label,size=300)),
                    dict(rack16=[1]),dict(rails16=[[1,2,3]]),dict(circles16=[[3,4,-1,0]]),
                    dict(circles16=[[3,4,8,True]]),dict(rotation=0),dict(width=8)]:
            with self.subTest(item=bad), self.assertRaises(ValueError):
                geometry(dict(self.mark,**bad),self.meta)

    def test_known_intrinsics_rotate_scale_and_unknown_axis_is_ignored(self):
        self.assertEqual(replay.dimensions(self.meta),(720,1280,450,800))
        self.assertEqual(replay.mapped_lens(self.cal,self.frame,self.meta), [625,625,243.75,393.75])
        self.assertEqual(replay.mapped_lens(dict(self.cal,mirrored=True),self.frame,self.meta), [])
        self.assertEqual(replay.mapped_lens(self.cal,dict(self.frame,sensorToBuffer=[]),self.meta), [])
        self.assertTrue(replay.hdr({"transfer":"arib-std-b67"}))
        self.assertFalse(replay.hdr({"transfer":"bt709"}))
        with self.assertRaises(ValueError):
            replay.table_profile({"table":{"widthMm":1260}},"STUDY")

    def test_imu_requires_supported_rotation_nonfuture_stamps_and_order(self):
        candidate = replay.usable_motion
        self.assertEqual(candidate(self.meta,self.cal,[self.frame],True),"candidate")
        self.assertEqual(candidate(self.meta,self.cal,[self.frame],False),"disabled")
        for row in [dict(paired=False),dict(captureNs=13),dict(receivedNs=9),dict(crop=[0,0,1280,720,270])]:
            self.assertNotEqual(candidate(self.meta,self.cal,[dict(self.frame,**row)],True),"candidate")
        self.assertNotEqual(candidate(self.meta,self.cal,[self.frame,self.frame],True),"candidate")
        self.assertNotEqual(candidate(self.meta,{},[self.frame],True),"candidate")

    def test_time_mapping_tracks_delivery_and_falls_back_as_one_clip(self):
        rows = [self.frame,dict(self.frame,captureNs=31,receivedNs=33)]
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            csv = root/"imu.csv"
            header = "tNs,receivedNs,sensor,x,y,z\n"
            csv.write_text(header+"8,11,gyro,0,0,1\n11,17,gyro,0,0,1\n29,34,gyro,0,0,1\n",encoding="ascii")
            status,rotation,t = replay.prepare(root/"clock",root,self.meta,rows,[14,31],self.cal,True)
            self.assertEqual((status,rotation,t),("realtime_experiment_unverified",0,[10,31]))
            kinds = [line.split(",")[0] for line in (root/"clock").read_text().splitlines()]
            self.assertEqual(kinds,["gyro","F","gyro","F"])
            csv.write_text(header+"8,11,gyro,0,0,1\n8,17,gyro,0,0,1\n",encoding="ascii")
            _,rotation,t = replay.prepare(root/"other",root,self.meta,rows,[14,31],self.cal,True)
            self.assertEqual((rotation,t),(-1,[0,17000]))

    def test_actual_decoded_times_required_and_ambiguous_ball_pairs_skipped(self):
        lines = [b"[Parsed_showinfo_2 @ 01] n:   0 pts: 0 pts_time:0",
                 b"[Parsed_showinfo_2 @ 01] n:   1 pts: 1234 pts_time:0.001234"]
        replay.validate_decoded(lines,[0,1234])
        for wrong in [[0],[0,1237],[0,1234,4444]]:
            with self.assertRaises(ValueError):
                replay.validate_decoded(lines,wrong)
        self.assertEqual(replay.circle_delta(self.mark,self.mark),[0])
        extra = dict(self.mark,circles16=self.mark["circles16"]*2)
        self.assertEqual(replay.circle_delta(extra,self.mark),[])
        self.assertEqual(replay.circle_delta(None,self.mark),[])
