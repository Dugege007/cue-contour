#!/usr/bin/env python3
"""Prepare and score private CueContour field checks from validated phone clips or original MP4s."""
import argparse
import csv
import json
import math
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path

from capture_format import require, stats, sha
from field_metrics import Metrics, evaluate
from field_plan import PARTS, draft, freeze, open_split, save
from field_sources import MODES, replay_frames, submissions, manual_patches

DIMS = ("id","venue","set","device","lighting","cloth","take","mode","angle","phase")
BANDS = ("SOLID","STRIPE")


def prototypes(patches):
    """Equal weight per physical ball within a set. This is a development artefact only."""
    result = {}
    for n,objects in sorted(patches.items()):
        values = []
        for samples in objects.values():
            x = statistics.mean(math.cos(math.radians(h[0])) for h in samples)
            y = statistics.mean(math.sin(math.radians(h[0])) for h in samples)
            values.append((x,y,statistics.median(v[1] for v in samples),statistics.median(v[2] for v in samples)))
        x,y,s,v = [statistics.mean(column) for column in zip(*values)]
        result[n] = {"sets":len(values),"samples":sum(map(len,objects.values())),
                     "h":math.degrees(math.atan2(y,x))%360,"s":s,"v":v,"concentration":math.hypot(x,y)}
    return result


def training(take, point, readings, patches):
    for truth,dot in zip(point["balls"],readings):
        n = truth["n"]
        p = dot.get("paint")
        if not n or n==8 or not p:
            continue
        h,s,v,band,quality,color,white = p
        if band==BANDS[int(n>8)] and quality>=.5 and color>=.18 and s>=.18:
            patches[n][take["set"]].append((h,s,v))


def comparison(result, plan):
    groups = result["all"]["numbers"]
    checks = {}
    for a,b in zip(MODES,MODES[1:]):
        old,new = groups[a],groups[b]
        gain = None if not new["targets"] else new["coverage"]-old["coverage"]
        row = {"coverageGain":gain,"wrongDifference":new["wrong"]-old["wrong"],"decision":"exploratory"}
        if plan["purpose"]=="independent":
            lim = plan["limits"]
            if new["targets"]<lim["minTargets"] or not new["given"]:
                row["decision"] = "insufficient"
            elif (gain<lim["minGain"] or new["wrongRate"]>lim["maxWrong"]
                  or new.get("cueShown",0)):
                row["decision"] = "outside_limits"
            else:
                row["decision"] = "needs_independent_review"
        checks[b+"-vs-"+a] = row
    return checks


def outcomes(collection):
    output = {name:metric.report() for name,metric in sorted(collection.items())}
    worst = {}
    for level in ("venue","set"):
        for method in output.get("all",{}).get("numbers",{}):
            rows = [(data["numbers"][method]["coverage"],name) for name,data in output.items()
                    if name.startswith(level+"/") and data["numbers"][method]["targets"]]
            if rows:
                score,group = min(rows)
                worst[f"{level}/{method}"] = {"group":group,"coverage":score}
    return {"all":output.pop("all",{}),"by":output,"lowestCoverage":worst}


def score(snapshot,split,expected,fit=None):
    require(not fit or split=="development","色彩原型只能从开发组拟合")
    mark,plan,takes = open_split(snapshot,split,expected)
    versions = plan["versions"]
    primary = versions[0]
    counter = defaultdict(Counter)
    tables = {name:defaultdict(lambda:Metrics(False)) for name in versions}
    tables["phone"] = defaultdict(lambda:Metrics(True))
    delays, clips, details = [],[],[]
    versions_used = {}
    features = []
    colors = defaultdict(lambda:defaultdict(list))
    for take in takes:
        reference = None
        streams = []
        key = take["id"]
        counted = [counter["all"],counter["device/"+take["device"]],counter["mode/"+take["mode"]]]
        for c in counted:
            c["attempts"] += 1
        for version in versions:
            if take.get("failure"):
                streams.append((version,{},None))
                continue
            folder = snapshot.parent/take["reviews"][version]
            times,data,meta = replay_frames(folder,take)
            versions_used[version] = {k:meta["rerun"][k] for k in ("toolSha256","refine","numbers","follow")}
            if reference is None:
                reference = times
                if fit:
                    for manual,readings in manual_patches(folder,take,times,fit,meta["rerun"]):
                        training(take,manual,readings,colors)
                        features.append({"take":key,"sample":manual["sample"],"readings":readings})
                phone = submissions(folder,take,times)
                if phone:
                    raw,lag = phone
                    if all(t>=0 for t in lag):
                        delays.extend(lag)
                    streams.append(("phone",raw,meta["rerun"]["profile"]))
                info = {k:meta.get(k) for k in (
                    "samples","channels","imuSync","clockAnomalies","noVideo","frameIntervalMs","camera",
                    "submitted","submittedInVideo","submitDelayMsUnverified","paired","depth","imu")}
                info.update(id=key,phoneAvailable=bool(phone),device=take["device"],mode=take["mode"])
                clips.append(info)
                for c in counted:
                    c["readable"] += 1
                    c["phoneTimelines"] += int(bool(phone))
                    c["imuUnmapped"] += int(meta.get("imuSync")=="unmapped")
                    c["samples"] += meta["samples"]
                    c["noVideo"] += meta.get("noVideo",0)
            require(reference==times,"不同版本的解码时间轴不一致")
            streams.append((version,data,meta["rerun"]["profile"]))
        if take.get("failure"):
            clips.append({"id":key,"failure":take["failure"]})
            for c in counted:
                c["failures"] += 1
        for name,data,profile in streams:
            metrics = tables[name]
            for point,result in evaluate(take,data,plan["radiusFraction"],profile):
                metrics["all"].add(result)
                for dim in DIMS:
                    value = point[dim] if dim in ("angle","phase") else take[dim]
                    metrics[dim+"/"+value].add(result)
                for truth,dot,missing in result["observations"]:
                    error = round(math.hypot(dot["x"]-truth["x"],dot["y"]-truth["y"]),4) if dot else None
                    record = [name,key,point["sample"],point["phase"],point["angle"],truth["id"],
                              truth["n"],truth["cohort"],error,dot.get("track"),dot.get("focus")]
                    for mode in list(MODES)+["status"]:
                        choice = dot.get(mode,{})
                        relevant = (name=="phone") == (mode=="status")
                        record.extend([choice.get("state",missing),choice.get("number")] if relevant else [None,None])
                    details.append(record)
    summary = {"sha256":mark,"split":split,"purpose":plan["purpose"],"capture":dict(counter),
               "versions":versions_used,"clips":clips,"submitDelayMsUnverified":stats(delays),"results":{}}
    delay = summary["submitDelayMsUnverified"]
    summary["phoneDelayCheck"] = "unverified"
    if plan["purpose"]=="independent" and delay and delay["p95"] > plan["limits"]["maxDelayMs"]:
        summary["phoneDelayCheck"] = "outside_limit_unverified"
    for name,metrics in tables.items():
        if not metrics:
            continue
        result = outcomes(metrics)
        if name!="phone":
            if versions_used.get(name,{}).get("numbers"):
                result["comparisons"] = comparison(result, plan)
            else:
                for group in [result["all"],*result["by"].values()]:
                    group["numbers"] = {}
                result["lowestCoverage"] = {}
        summary["results"][name] = result
    if fit:
        summary["developmentOnly"] = {"version":primary,"measurementJar":sha(fit),
                                      "features":features,"prototypes":prototypes(colors)}
    return summary,details


def write(out, summary, rows):
    out.mkdir(parents=True,exist_ok=False)
    save(out/"field.json", summary)
    with (out/"targets.csv").open("x",newline="",encoding="utf-8-sig") as dest:
        cols = ["version","take","sample","phase","angle","id","truth","cohort","errorPx","track","phoneLabel"]
        for name in list(MODES)+["diagnostic"]:
            cols.extend([name+"State",name+"Candidate"])
        writer = csv.writer(dest)
        writer.writerow(cols)
        writer.writerows(rows)
    for name,metrics in summary["results"].items():
        centers = metrics["all"]["counts"]
        print(name,"球心",centers["matched"],"/",centers["expected"])
        for kind,row in metrics["all"]["numbers"].items():
            print(name,kind,"目标",row["targets"],"正确",row["correct"],"错号",row["wrong"],"弃权",row["abstain"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action",required=True)
    create = sub.add_parser("draft")
    create.add_argument("reviews",nargs="+",type=Path)
    create.add_argument("--out",type=Path,required=True)
    lock = sub.add_parser("freeze")
    lock.add_argument("plan",type=Path)
    lock.add_argument("--out",type=Path,required=True)
    run = sub.add_parser("score")
    run.add_argument("snapshot",type=Path)
    run.add_argument("--out",type=Path,required=True)
    run.add_argument("--split",choices=PARTS,required=True)
    run.add_argument("--sha256")
    run.add_argument("--fit",type=Path,metavar="JAR",help="仅开发组，按手标圆从原片读取特征")
    args = parser.parse_args()
    if args.action=="draft":
        draft(args.reviews,args.out)
    elif args.action=="freeze":
        print(freeze(args.plan,args.out))
    else:
        write(args.out,*score(args.snapshot,args.split,args.sha256,args.fit))


if __name__=="__main__":
    try:
        main()
    except (ValueError, TypeError, KeyError, OSError, IndexError, StopIteration, OverflowError) as exc:
        sys.exit(f"复验未完成，检查输入、已存在的输出或缺失字段。{exc}")
