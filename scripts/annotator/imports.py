"""Read user-selected media and known, verifiable local sidecars. No automatic search for originals."""
import csv
import re
import subprocess
from pathlib import Path

from calibration_media import DEMUX, PHOTOS
from capture_format import require, sha, strict_json
from field_plan import verify_marks
from field_sources import graphics, rows

from . import media


def child(root, relative):
    parts = str(relative).replace("\\", "/").split("/")
    require(parts and all(p not in ("", ".", "..") and ":" not in p for p in parts),
            "请把清单与相对路径引用的素材一起放入同一目录")
    result = root.joinpath(*parts).resolve(strict=True)
    require(root.resolve() in result.parents, "伴随文件超出选定目录")
    return result


def document(path):
    require(path.stat().st_size <= 64*1024*1024, "单份清单过大")
    return strict_json(path.read_text(encoding="utf-8-sig"))


def projection(src, size):
    w, h = src["size"]
    x, y = size
    require(x > 0 and y > 0 and abs(x*h-y*w) <= max(w, h), "画幅比例不符，不能映射旧球框")
    return w/x, h/y


def replay(src, folder, info, add, take=None):
    """A decoder sample number, its exact presentation time and the source hash must all match."""
    rerun = child(folder, "rerun.jsonl")
    size = info["rerun"]["visualSize"]
    sx, sy = projection(src, size)
    audit = sha(rerun)
    total = 0
    for i, row in enumerate(rows(rerun)):
        require(i < src["count"] and row["sample"] == i and
                abs(row["ptsUs"]-src["timeline"][i]) <= 1, "复算样本号或实际帧时刻不符")
        total += 1
        mark = row.get("mark")
        if not mark:
            continue
        require([mark["width"], mark["height"]] == size and mark["rotation"] in (0, 90, 180, 270),
                "复算画幅或方向发生变化")
        for j, dot in enumerate(graphics(mark, size, mark["rotation"])["dots"]):
            add(i, dict(origin="电脑复算", circle=[dot["x"]*sx, dot["y"]*sy, dot["radius"]*sx],
                        original=mark["circles16"][j], visualSize=size, version=audit))
    require(total == src["count"], "复算序列与原片长度不符")
    if not take:
        return
    require(take["size"] == size, "人工点与复算坐标系不同")
    verify_marks(take, {}, total)
    src.update({k: take[k] for k in ("venue", "table", "game", "set", "series", "split") if k in take})
    for point in take["points"]:
        for ball in point["balls"]:
            raw = [ball[k] for k in ("x", "y", "r")]
            add(point["sample"], dict(origin="旧手标", circle=[raw[0]*sx, raw[1]*sy, raw[2]*sx],
                                      original=raw, visualSize=size, n=ball["n"], entity=ball["id"],
                                      game=take["game"], split=take["split"], version=audit))


def submitted(src, folder, add):
    times = src["timeline"]
    refs = {}
    with child(folder, "timeline.csv").open(encoding="utf-8", newline="") as stream:
        count = 0
        for count, row in enumerate(csv.DictReader(stream), 1):
            i = count-1
            require(i < len(times) and int(row["sample"]) == i and int(row["pts_us"]) == times[i],
                    "现场标记与原片时间不符")
            if row["draw"] == "1":
                refs[int(row["source"])] = i
        require(count == len(times), "现场索引长度不符")
    pens = {e["sourceId"]: e["penPx"] for e in rows(child(folder, "events.jsonl")) if e["event"] == "DRAW"}
    rotation = src["info"]["rotation"]
    for view in rows(child(folder, "ar.jsonl")):
        ref = view["sourceId"]
        if ref not in refs:
            continue
        i = refs.pop(ref)
        scale = src["size"][int((rotation-view["rotation"]) % 180 != 0)] / view["width"]
        for j, dot in enumerate(graphics(view, src["size"], rotation)["dots"]):
            x, y, r = dot["x"], dot["y"], dot["radius"]
            item = dict(origin="现场检测", circle=[x, y, r], original=view["circles16"][j],
                        arc=[x, y, r+scale*pens[ref]], sourceId=ref, repeated=bool(view["circles16"][j][3]))
            add(i, item)
    require(not refs, "部分现场帧没有对应图元")


def review(folder, report, take=None):
    key = folder.name
    info = next((v for v in report["clips"] if v["clipId"] == key), None)
    require(info, "清单缺少对应片段")
    src = media.inspect_file(child(folder, "original.mp4"))
    digest = report.get("originalSha256")
    if not digest:
        manifest = document(child(folder, "manifest.json"))
        digest = manifest["sha256"]["original.mp4"]
    require(src["digest"] == digest and info["samples"] == src["count"], "原片摘要或帧数不符")
    src["name"] = folder.parent.parent.name + " · " + key[:8]
    src["clip"] = key
    proposals = {}
    rejected = 0

    def add(i, p):
        nonlocal rejected
        try:
            media.geometry(p["circle"], src["size"])
        except ValueError:
            if p["origin"] == "旧手标":
                raise
            rejected += 1
            return
        proposals.setdefault(i, []).append(p)

    if "rerun" in info:
        replay(src, folder, info, add, take)
    else:
        require(not take, "现场计划缺少对应复算索引")
    if (folder/"timeline.csv").exists() and (folder/"ar.jsonl").exists():
        submitted(src, folder, add)
    if rejected:
        src["warning"] = f"跳过 {rejected} 个越界候选"
    return src, proposals


def calibration(folder):
    manifest = document(child(folder, "frames.json"))
    predictions = []
    if (folder/"predictions.json").is_file():
        predictions = document(child(folder, "predictions.json"))["records"]
    expected = {p["frame"]: p for p in predictions}
    labels = {}
    if (folder/"labels.csv").is_file():
        with child(folder, "labels.csv").open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(stream):
                labels[row["frame"], int(row["ball"])] = row["class"]
    for row in manifest:
        name = row["frame"]
        require(re.fullmatch(r"\d{6,}", name), "无效的校准帧名")
        src = media.inspect_file(child(folder, name+".png"))
        require(src["digest"] == row["sha256"], "校准 PNG 已改变")
        src.update(split=row["split"], series=row["source"], legacyIndex=row["index"], sceneName=row["scene"])
        centers = []
        pred = expected.get(name)
        if pred:
            require(all(pred[k] == row[k] for k in ("source", "sha256", "split", "index")), "候选与校准图不符")
            for i, (x, y, _) in enumerate(pred.get("balls", []), 1):
                require(0 <= x < src["size"][0] and 0 <= y < src["size"][1], "旧中心点越界")
                centers.append(dict(origin="旧中心", center=[x, y], hint=labels.get((name, i))))
        yield src, {0: centers}


def mapping(folder, data):
    """A sidecar declares an unrotated, unscaled crop. Verify the mapping against the actual pixels."""
    import numpy as np
    from .movie import PixelCache
    cache = PixelCache()
    for entry in data["crops"]:
        source = media.inspect_file(child(folder, entry["original"]))
        require(source["digest"] == entry["sha256"] and entry["size"] == source["size"], "原件或方向不符")
        local = media.inspect_file(child(folder, entry["file"]), "cropLocal")
        frame = media.frame_info(source, entry["sample"])
        require(frame["pts"] == entry.get("ptsUs"), "裁切映射时刻不符")
        x, y, right, bottom = entry["rect"]
        require(all(type(v) is int for v in entry["rect"]) and
                0 <= x < right <= frame["size"][0] and 0 <= y < bottom <= frame["size"][1], "映射超出原图")
        clean = cache.read(source, frame)[0][y:bottom, x:right]
        require(np.array_equal(clean, media.decode(local, media.frame_info(local))), "原片与旧切图像素不符")
        u, v, r = media.geometry(entry["circle"], local["size"])
        circle = media.geometry([x+u, y+v, r], source["size"])
        yield source, {frame["sample"]: [dict(origin="清单映射", circle=circle, crop={"rect": entry["rect"]},
                                               legacyHash=local["digest"])]}


def selected(path, mode):
    if path.suffix.lower() != ".json":
        src = media.inspect_file(path, "photo" if mode == "blind" else mode)
        src["blind"] = mode == "blind"
        yield src, {}
        return
    require(mode == "photo", "盲标和旧切图模式仅支持直接选择媒体")
    folder, data = path.parent, document(path)
    if path.name in ("frames.json", "predictions.json"):
        yield from calibration(folder)
    elif "takes" in data:
        for take in data["takes"]:
            clip = child(folder, take["reviews"]["current"])
            require(clip.parent.name == "clips", "无法核对录像目录")
            report = document(child(clip.parent.parent, "report.json"))
            yield review(clip, report, take)
    elif "clips" in data:
        for info in data["clips"]:
            yield review(child(folder, "clips/"+info["clipId"]), data)
    elif "crops" in data:
        yield from mapping(folder, data)
    else:
        raise ValueError("请选择复算报告、现场计划、校准或切图清单")


def prepare(paths, mode="photo"):
    require(mode in ("photo", "blind", "reference", "cropLocal"), "不支持的导入方式")
    entries, issues = [], []
    for path in paths:
        path = Path(path).resolve()
        if path.is_dir():
            # Only the directly selected folder. Never walk its descendants or follow directory links.
            files = sorted(f for f in path.iterdir() if f.is_file() and f.resolve().parent == path
                           and f.suffix.lower() in PHOTOS | set(DEMUX))
            items, rejected = prepare(files, mode)
            entries.extend(items)
            issues.extend(rejected or ([] if files else [f"{path.name} · 当前层无可读媒体"]))
            continue
        try:
            entries.extend(selected(path, mode))
        except (KeyError, TypeError, IndexError, UnicodeError, AttributeError, OverflowError):
            issues.append(f"{path.name} · 清单字段不完整或不匹配")
        except FileNotFoundError:
            issues.append(f"{path.name} · 缺少原件、配套文件或视频解码工具")
        except (subprocess.SubprocessError, OSError):
            issues.append(f"{path.name} · 读取失败，请检查素材、解码器与访问权限")
        except ValueError as err:
            issues.append(f"{path.name} · {err}")
    return entries, issues
