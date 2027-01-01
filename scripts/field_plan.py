"""Local field protocol. Keep annotations, footage, reports and fitted colours outside the repository."""
import hashlib
import json
import math
import os
import re
from pathlib import Path

from capture_format import require, sha, strict_json

PARTS = ("development", "calibration", "holdout")
GROUPS = ("venue", "table", "set", "game", "series")
LABELS = GROUPS + ("id", "layout", "device", "lighting", "cloth", "take", "mode")
COHORT = ("never", "return", "transfer", "direct", "other")
FILES = ("original.mp4", "rerun.jsonl", "manifest.json", "frames.jsonl", "ar.jsonl", "events.jsonl",
         "calibration.json", "imu.csv", "camera.jsonl", "timeline.csv", "difference.csv")
NEEDED = FILES[:2]


def save(path, data):
    with path.open("x", encoding="utf-8") as dest:
        json.dump(data, dest, ensure_ascii=False, indent=2, allow_nan=False)
        dest.write("\n")


def read(path):
    return strict_json(path.read_text(encoding="utf-8-sig"))


def identifier(value):
    return isinstance(value, str) and re.fullmatch("[A-Za-z0-9][A-Za-z0-9_-]{0,47}", value)


def integer(value, low=0, high=10**9):
    return type(value) is int and low <= value <= high


def scalar(value, low=0, high=10**6):
    return type(value) in (float, int) and low <= value <= high and math.isfinite(value)


def digest(value):
    data = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)
    return hashlib.sha256(data.encode("utf-8")).hexdigest()


def relative(folder, parent):
    try:
        return os.path.relpath(folder.resolve(),parent.resolve())
    except ValueError:
        return str(folder.resolve())


def draft(reviews, path):
    """Make an editable template. Fill every physical grouping from independent observations."""
    takes = []
    for review in reviews:
        for info in read(review/"report.json")["clips"]:
            rerun = info["rerun"]
            folder = review/"clips"/info["clipId"]
            require(folder.resolve().parent == (review/"clips").resolve(), "片段目录错误")
            row = dict.fromkeys(LABELS)
            row.update(id=f"S{len(takes)+1:03d}", split="development", size=rerun["visualSize"],
                       reviews={"current": relative(folder, path.parent)},
                       points=[])
            takes.append(row)
    save(path, {"schema": 1, "purpose": "explore", "versions": ["current"], "radiusFraction": .6,
                "limits": {"minTargets": None, "minGain": None, "maxWrong": None, "maxDelayMs": None},
                "takes": takes})


def inspect(folder):
    folder = folder.resolve(strict=True)
    require(folder.parent.name == "clips", "请指定电脑检查页对应的片段子目录")
    report = folder.parent.parent/"report.json"
    doc = read(report)
    matches = [r for r in doc["clips"] if r["clipId"] == folder.name]
    require(len(matches) == 1, "回放报告缺少唯一片段")
    info = matches[0]
    run = info["rerun"]
    require(integer(info["samples"], 1) and type(run["numbers"]) is bool, "须逐帧复算")
    hashes = {name: sha(folder/name) for name in FILES if (folder/name).is_file()}
    require(all(name in hashes for name in NEEDED), "原片或复算数据缺失")
    if "manifest.json" in hashes:
        manifest = read(folder/"manifest.json")
        require(manifest["clipId"] == folder.name and manifest["sha256"]["original.mp4"] == hashes["original.mp4"],
                "原画与手机清单不匹配")
        for name in hashes.keys() & manifest["sha256"].keys():
            require(hashes[name] == manifest["sha256"][name], "手持记录在解包后改变")
        require(all(name in hashes for name in manifest["sha256"] if name in FILES), "手机记录缺失")
    else:
        require(doc["originalSha256"] == hashes["original.mp4"], "原画与检查报告不匹配")
    config = {name: run[name] for name in ("toolSha256", "profile", "numbers", "refine", "follow",
                                         "transfer", "toSdr", "visualSize", "motion")}
    require(re.fullmatch("[a-f0-9]{64}",config["toolSha256"]), "复算版本缺少摘要")
    return {"sha": hashes, "report": sha(report), "samples": info["samples"], "config": config}


def verify_marks(take, targets, samples):
    w,h = take["size"]
    require(integer(w,1,8192) and integer(h,1,8192), "标注画幅无效")

    def inside(item):
        return scalar(item["x"],0,w) and scalar(item["y"],0,h)

    prev = -1
    points = take["points"]
    require(isinstance(points,list) and (points or take.get("failure")), "缺预先指定的检查时刻")
    for point in points:
        require(integer(point["sample"],prev+1,samples-1) and identifier(point["phase"])
                and identifier(point["angle"]) and type(point["complete"]) is bool, "检查点时刻、角度或范围错误")
        prev = point["sample"]
        require(isinstance(point["balls"],list) and len(point["balls"])<=32, "手标圆须分帧记录且每帧最多 32 个")
        seen = set()
        for item in point["balls"]:
            key = item["id"]
            n = item["n"]
            require(identifier(key) and key not in seen and (n is None or integer(n,0,15)), "目标重复或球号无效")
            seen.add(key)
            if n is not None:
                identity = (take["game"],key)
                require(targets.setdefault(identity,n) == n, "同局实物球真值前后不一致")
            require(inside(item) and item["x"]<w and item["y"]<h and scalar(item["r"],.5,min(w,h)/2)
                    and item["cohort"] in COHORT, "球的真值位置、尺度或观察组无效")
            if "gapMm" in item:
                require(item.get("straight") is True and scalar(item["gapMm"]), "净距只能使用独立尺量的直库")
        pairs = set()
        for pair in point.get("pairs", []):
            ids = frozenset((pair["a"],pair["b"]))
            require(len(ids)==2 and ids <= seen and ids not in pairs and scalar(pair["mm"],1,4000),
                    "尺量球心距离对应错误")
            pairs.add(ids)
        require(all(inside(p) for p in point.get("nose", [])), "库鼻测点不在画面内")


def freeze(plan_file, out):
    require(out.resolve().parent == plan_file.resolve().parent, "冻结文件须与计划放在同一目录")
    plan = read(plan_file)
    versions = plan["versions"]
    require(plan["schema"] == 1 and plan["purpose"] in ("independent","explore") and plan["takes"]
            and versions and len(versions)==len(set(versions)) and all(identifier(v) and v!="phone" for v in versions)
            and scalar(plan["radiusFraction"],.1,1), "方案版本、用途或配对半径无效")
    independent = plan["purpose"]=="independent"
    require(plan["limits"].keys()=={"minTargets","minGain","maxWrong","maxDelayMs"}, "预设门槛字段缺失")
    if independent:
        lim = plan["limits"]
        require(integer(lim["minTargets"],1) and scalar(lim["minGain"],0,1) and scalar(lim["maxWrong"],0,1)
                and scalar(lim["maxDelayMs"],0,10000), "须先声明有效样本量、最低收益、错号及延迟上限")
    used, digests, locks, targets, groups, settings, layouts = set(),set(),{},{},{},{},{}
    parts = set()
    for take in plan["takes"]:
        split, key = take["split"],take["id"]
        require(split in PARTS and (independent or split=="development"), "探索只可使用开发组")
        require(key not in used and all(identifier(take[k]) for k in LABELS), "填齐匿名分组，检查重复编号")
        used.add(key)
        parts.add(split)
        for name in GROUPS:
            require(groups.setdefault((name,take[name]),split)==split, "场地、桌、球套、球局或同系列跨组 " + name)
        for other in take.get("sharedSets", []):
            require(identifier(other) and groups.setdefault(("set",other),split)==split, "混合球套跨组")
        if take.get("failure"):
            require(identifier(take["failure"]) and not take["reviews"], "失败样本须说明原因且不挂接复算")
            verify_marks(take,targets,10**9)
            continue
        layouts.setdefault(take["venue"],set()).add(take["layout"])
        require(set(take["reviews"]) == set(versions), "各版本必须使用同一批目标")
        locks[key] = {}
        common = None
        for name in versions:
            data = inspect(plan_file.parent/take["reviews"][name])
            cfg = data["config"]
            require(name!=versions[0] or cfg["numbers"], "主对照须用 --numbers 复算，纯位置基线可排在后面")
            require(cfg["visualSize"] == take["size"], "复算画幅与真值不符")
            setting = tuple(cfg[k] for k in ("toolSha256","numbers","refine","follow"))
            require(settings.setdefault(name,setting)==setting, "同一版本出现多份算法或配置")
            origin = {k:v for k,v in data["sha"].items() if k not in ("rerun.jsonl","difference.csv","timeline.csv")}
            identity = (origin,data["samples"],cfg["profile"],cfg["transfer"],cfg["toSdr"])
            if common is None:
                common = identity
                raw = origin["original.mp4"]
                require(raw not in digests, "原片重复，多个版本应列在同一条记录")
                digests.add(raw)
            require(common == identity, "对照版本必须同源、同样本数、同台型和颜色转换")
            locks[key][name] = data
        verify_marks(take,targets,common[1])
    if independent:
        require(parts==set(PARTS) and all(len(items)>=2 for items in layouts.values()) and
                all(any(t["split"]==p and not t.get("failure") for t in plan["takes"]) for p in PARTS),
                "独立复验需要开发、校准、留出三组，每处至少两个独立布局")
    content = {"plan": plan,"artifacts": locks}
    save(out,dict(content,sha256=digest(content)))
    return digest(content)


def open_split(path, split, expected):
    locked = read(path)
    mark = locked.pop("sha256")
    require(mark == digest(locked) and (expected is None or expected == mark), "冻结内容或指定摘要不符")
    plan = locked["plan"]
    if plan["purpose"]=="independent":
        require(expected == mark, "独立复验须带冻结时另存的 --sha256")
    else:
        require(split=="development", "探索计划不得进入留出复验")
    takes = [t for t in plan["takes"] if t["split"]==split]
    require(takes,"本分区无样本")
    for take in takes:
        for name,folder in take["reviews"].items():
            require(inspect(path.parent/folder)==locked["artifacts"][take["id"]][name],
                    "原片、程序配置或复算记录在冻结后改变")
    return mark, plan, takes
