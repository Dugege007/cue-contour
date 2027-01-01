"""Field protocol tests. Synthetic samples only verify accounting, never field performance."""
import copy
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from capture_format import sha
from field_metrics import associate, evaluate
from field_plan import LABELS, PARTS, freeze, open_split, read, save
from field_sources import graphics
from score_field import score, prototypes, write


class FieldTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root/"plan.json"
        self.locked = self.root/"freeze.json"
        self.take = dict.fromkeys(LABELS,"first")
        self.take.update(reviews={"new":"clips/id"},size=[320,180],split="development")
        self.plan = {"schema":1,"versions":["new"],"purpose":"explore","takes":[self.take],"radiusFraction":.6,
                     "limits":{"minTargets":3,"minGain":.01,"maxWrong":.02,"maxDelayMs":200}}
        self.point = {"sample":0,"phase":"far","angle":"low","complete":True,"balls":[
            {"id":"a","n":2,"cohort":"return","x":40,"y":60,"r":10,"straight":True,"gapMm":10},
            {"id":"b","n":10,"cohort":"never","x":90,"y":60,"r":10},
            {"id":"c","n":0,"cohort":"other","x":140,"y":60,"r":10},
            {"id":"d","n":None,"cohort":"other","x":210,"y":60,"r":10}],
            "pairs":[{"a":"a","b":"b","mm":100}],"nose":[{"x":45,"y":2}]}
        self.take["points"] = [self.point]
        self.dir = self.root/"clips/id"
        self.dir.mkdir(parents=True)
        (self.dir/"original.mp4").write_bytes(b"synthetic input")
        self.movie = {"width":320,"height":180,"rotation":0,"rails16":[[0,0,3200,0]],
                      "circles16":[[640,960,160,1],[2240,960,160,0],[4000,960,160,0]]}
        subject = {"track":3,"x":40,"y":60,"radius":10,"xMm":38.575,"yMm":90,
                   "A":{"state":"TENTATIVE","number":2},"B":{"state":"INFERRED","number":10},
                   "C":{"state":"CONFIRMED","number":2},"D":{"state":"CONFLICT","number":2}}
        self.row = {"sample":0,"ptsUs":10000,"mark":self.movie,"subjects":[subject],"local":False,"edges":4}
        save(self.root/"report.json",{"originalSha256":sha(self.dir/"original.mp4"),"clips":[
            {"clipId":"id","samples":1,"rerun":{"toolSha256":"a"*64,"numbers":True,"profile":"STUDY",
                "refine":False,"follow":True,"transfer":"unknown","toSdr":"none",
                "visualSize":[320,180],"motion":"disabled"}}]})
        self.log = self.dir/"rerun.jsonl"
        self.log.write_text(json.dumps(self.row)+"\n")

    def lock(self):
        save(self.source,self.plan)
        return freeze(self.source,self.locked)

    def test_denominators_cue_unknown_and_without_shown_labels(self):
        self.lock()
        data,details = score(self.locked,"development",None)
        all_ = data["results"]["new"]["all"]
        self.assertEqual(4,all_["counts"]["expected"])
        self.assertEqual(2,all_["counts"]["matched"])
        self.assertEqual(1,all_["counts"]["extra"])
        self.assertEqual(2,all_["numbers"]["A"]["targets"])
        self.assertEqual(2,all_["numbers"]["A"]["abstain"])
        self.assertIsNone(all_["numbers"]["A"]["wrongRate"])
        self.assertEqual(1,all_["numbers"]["B"]["wrongRate"])
        self.assertEqual(.5,all_["numbers"]["C"]["coverage"])
        self.assertEqual(0,all_["numbers"]["D"]["coverage"])
        self.assertEqual(1,all_["numbers"]["C"]["cohorts"]["never"]["abstain"])
        self.assertEqual(2,all_["errors"]["noseNearestInkPx"]["median"])
        self.assertAlmostEqual(0,all_["errors"]["nearestStraightGapMm"]["median"])
        self.assertNotIn("pairMm",all_["errors"])
        self.assertNotIn("phone",data["results"])
        write(self.root/"result",data,details)
        self.assertEqual(5,len((self.root/"result/targets.csv").read_text(encoding="utf-8-sig").splitlines()))
        with self.assertRaises(FileExistsError):
            write(self.root/"result",data,details)

    def test_changed_report_input_or_lock_is_not_accepted(self):
        marker = self.lock()
        with self.assertRaises(ValueError):
            open_split(self.locked,"development","b"*64)
        with self.assertRaises(ValueError):
            open_split(self.locked,"holdout",marker)
        self.log.write_text("tampered")
        with self.assertRaises(ValueError):
            score(self.locked,"development",marker)
        book = read(self.locked)
        book["plan"]["radiusFraction"] = 1
        self.locked.write_text(json.dumps(book))
        with self.assertRaises(ValueError):
            open_split(self.locked,"development",None)

    def test_freeze_rejects_repeat_and_incomplete_truth(self):
        for item in [dict(sample=3),dict(sample=-1),dict(complete=1),dict(balls=self.point["balls"]*2)]:
            self.take["points"] = [dict(self.point,**item)]
            with self.assertRaises(ValueError):
                self.source.write_text(json.dumps(self.plan))
                freeze(self.source,self.locked)
        self.take["points"] = [self.point]
        self.plan["takes"].append(dict(self.take,id="again"))
        self.source.write_text(json.dumps(self.plan))
        with self.assertRaises(ValueError):
            freeze(self.source,self.locked)

    def test_no_independent_test_with_same_set_different_venue(self):
        plan = dict(self.plan,purpose="independent",takes=[])
        for i,part in enumerate(PARTS):
            for j in (1,2):
                row = dict(self.take,id=f"v{i}_{j}",split=part,layout=f"l{j}",venue=f"v{i}",series=f"s{i}",
                           game=f"g{i}",table=f"t{i}",set=f"b{i}",reviews={"new":f"v{i}_{j}"})
                plan["takes"].append(row)
        def fixture(path):
            return {"sha":{"original.mp4":path.name},"samples":1,
                    "config":{"visualSize":[320,180],"profile":"STUDY","transfer":"x","toSdr":"x",
                              "toolSha256":"c"*64,"numbers":True,"refine":False,"follow":True}}
        with patch("field_plan.inspect",side_effect=fixture):
            for name in ("set","venue","game","series","table"):
                crossed = copy.deepcopy(plan)
                crossed["takes"][-1][name] = plan["takes"][0][name]
                self.source.write_text(json.dumps(crossed))
                with self.assertRaises(ValueError):
                    freeze(self.source,self.locked)
            self.source.write_text(json.dumps(plan))
            key = freeze(self.source,self.locked)
            with self.assertRaises(ValueError):
                open_split(self.locked,"holdout",None)
            self.assertEqual(2,len(open_split(self.locked,"holdout",key)[2]))
            with self.assertRaises(ValueError):
                score(self.locked,"calibration",key,Path("arbitrary.jar"))

    def test_partial_labels_cannot_create_false_positives_or_local_ruler_readings(self):
        self.point["complete"] = False
        self.row["local"] = True
        state = graphics(self.movie,[320,180],0,self.row)
        _,result = next(evaluate(self.take,{0:state},.6,"STUDY"))
        self.assertEqual(1,result["counts"]["unjudgedDots"])
        self.assertNotIn("extra",result["counts"])
        self.assertNotIn("nearestStraightGapMm",result["measures"])

    def test_ambiguous_detection_is_not_chosen_by_number(self):
        truth = self.point["balls"][:1]
        candidate = self.row["subjects"][0]
        found,ambiguous,extra,conflicts = associate(truth,[candidate,candidate],.6)
        self.assertEqual(({}, {0}, 0, 2),(found,ambiguous,extra,conflicts))
        self.assertEqual({},associate(truth,[dict(candidate,radius=99)],.6)[0])

    def test_phone_label_requires_actual_owner_and_rotation(self):
        mark = dict(self.movie,balls=[{"track":k,"xMm":0,"yMm":0} for k in (6,7,8)],
                    identities={"rows":[{"track":6,"state":"INFERRED","number":2}]},
                    label={"text":"推断 2 号"},labelTrack=6)
        dot = graphics(mark,[180,320],90)["dots"][0]
        self.assertAlmostEqual(120,dot["x"])
        self.assertAlmostEqual(40,dot["y"])
        self.assertEqual(2,dot["focus"])
        with self.assertRaises(ValueError):
            graphics(dict(mark,labelTrack=7),[180,320],90)
        del mark["labelTrack"]
        self.assertTrue(graphics(mark,[180,320],90)["noLabelId"])

    def test_failed_acquisition_and_scheduled_misses_are_preserved(self):
        self.plan["takes"].append(dict(self.take,id="bad",failure="camera",reviews={}))
        self.lock()
        result,_ = score(self.locked,"development",None)
        self.assertEqual(2,result["capture"]["all"]["attempts"])
        self.assertEqual(1,result["capture"]["all"]["failures"])
        self.assertEqual(.25,result["results"]["new"]["all"]["numbers"]["C"]["coverage"])

    def test_fit_uses_circular_hue_and_weights_real_sets_equally(self):
        fit = prototypes({3:{"set1":[(358,.8,.61)]*60,"set2":[(2,.6,.45)]}})
        self.assertAlmostEqual(.7,fit[3]["s"])
        self.assertGreater(fit[3]["concentration"],.99)
        self.assertAlmostEqual(0,min(fit[3]["h"],360-fit[3]["h"]))
