"""Check raw Camera2 records and unregistered DEPTH16 measurements without guessing a transform."""
import csv
import sys
from array import array
from collections import Counter

from capture_format import require, strict_json

DEPTH = {"depth/index.jsonl", "depth/D0001.bin"}


def number(n, lower=0, upper=2**63-1):
    return type(n) is int and lower <= n <= upper


def validate_members(meta, members, full):
    stored = meta.get("depth", {}).get("stored", 0)
    require(number(stored, 0, 60_000), "深度数量越界")
    require((members & DEPTH) == (DEPTH if full and stored else set()), "深度文件与清单不一致")
    require(("camera.jsonl" in members) == (full and "cameraRecords" in meta), "相机参数文件与清单不一致")
    require(full or not ({"depth", "cameraRecords"} & meta.keys()), "普通片段不能声明测距或相机记录")


def camera(folder, meta, frames):
    """Use one unique stamp and its actual callback, never a nearest frame."""
    if "cameraRecords" not in meta:
        return None
    expected = meta["cameraRecords"]
    require(number(expected, 0, 1_000_000), "相机参数数量越界")
    by_time = {}
    for frame in frames:
        if "sourceId" in frame:
            stamp = frame["captureNs"]
            require(number(stamp), "底图时间戳无效")
            by_time[stamp] = None if stamp in by_time else frame
    raw = Counter()
    matched = 0
    future = 0
    count = 0
    with (folder/"camera.jsonl").open("rb") as src:
        for count, line in enumerate(src, 1):
            row = strict_json(line)
            stamp = row["timestampNs"]
            require(number(stamp) and number(row["receivedNs"]) and row["clipId"] == meta["clipId"]
                    and number(row["seq"], count, count) and count <= expected, "相机回调归属或顺序错误")
            raw[stamp] += 1
            future += stamp > row["receivedNs"]
            frame = by_time.get(stamp)
            if frame and frame.get("camera"):
                require(frame["camera"] == row, "曝光信息与回调不符")
                matched += 1
    require(count == expected and matched == meta["cameraMatches"] == sum(bool(f.get("camera")) for f in frames),
            "相机回调计数不符")
    require(all(raw[frame["captureNs"]] == 1 for frame in frames if frame.get("camera")), "重复曝光被绑定")
    return {"records": count, "matched": matched, "duplicateTimes": sum(v > 1 for v in raw.values()),
            "futureTimes": future, "unmatched": count-matched}


# Pair of counts in one addition. A DEPTH16 frame has fewer than 2**32 pixels.
COUNTS = tuple((1 + ((v < 8192) << 32)) if (v & 8191) and v >> 13 != 1 else 0 for v in range(65536))


def measurements(folder, meta, frames, calibration):
    status = calibration.get("depthStatus", "not_recorded")
    info = meta.get("depth")
    if info is None:
        require(status != "paired_session", "深度会话缺少记录")
        return status
    require(status == "paired_session" and info.get("format") == "DEPTH16" and info.get("distanceUnit") == "mm"
            and info.get("distanceAxis") == "unknown" and info.get("registered") is False, "未支持的深度标定")
    if not info["stored"]:
        return info
    exact = {}
    for f in frames:
        if "sourceId" in f:
            stamp = f["captureNs"]
            exact[stamp] = None if stamp in exact else f
    readings = []
    offset = valid_total = paired = equal = video = 0
    last = -1
    index, values = folder/"depth/index.jsonl", folder/"depth/D0001.bin"
    require(index.stat().st_size <= 64*1024**2 and 0 < values.stat().st_size <= 1024**3, "深度文件过大或为空")
    with index.open("rb") as stream, values.open("rb") as data:
        for seq, line in enumerate(stream, 1):
            row = strict_json(line)
            t, w, h = row["captureNs"], row["width"], row["height"]
            require(number(t, last+1) and number(row["receivedNs"]) and number(row["seq"], seq, seq)
                    and seq <= info["stored"] and meta["clipId"] == row["clipId"], "测距编号或时钟错配")
            last = t
            require(number(w, 1, 1280) and number(h, 1, 960)
                    and calibration.get("depthSize") == f"{w}x{h}" and row["format"] == "DEPTH16"
                    and row["file"] == "D0001.bin" and row["byteOrder"] == "LE"
                    and row["pixelStride"] == row["inputPixelStride"] == 2 and row["rowStride"] == 2*w
                    and number(row["inputRowStride"], 2*w) and row["offset"] == offset and row["length"] == 2*w*h,
                    "深度布局、偏移或尺寸不符")
            words = array("H")
            words.frombytes(data.read(2*w*h))
            require(len(words) == w*h, "深度图被截断")
            if sys.byteorder != "little":
                words.byteswap()
            high, valid = divmod(sum(map(COUNTS.__getitem__, words)), 2**32)
            require(valid == row["usable"] and high == row["highestConfidence"], "深度有效像素或置信计数不符")
            valid_total += valid
            offset += 2*w*h
            rgb = exact.get(t)
            same = rgb and rgb["sourceId"]
            source = same if rgb and rgb.get("camera", {}).get("timestampNs") == t else None
            require(row.get("sameImageTimeSourceId", same) == same and source == row.get("sourceId"),
                    "深度无唯一同步来源")
            equal += same is not None
            paired += source is not None
            sample = rgb.get("sample") if source else None
            video += sample is not None
            readings.append((seq, t, same, source, sample, valid, high, row["offset"]))
        require(data.read(1) == b"" and len(readings) == info["stored"] and info["timeMatched"] == paired
                and info.get("sameImageTime", equal) == equal and valid_total == info["validPixels"], "深度汇总不符")
    with (folder/"depth.csv").open("x", newline="", encoding="utf-8") as out:
        writer = csv.writer(out)
        writer.writerow(["seq", "captureNs", "sameImageTimeSourceId", "sourceId", "sample",
                         "usable", "highestConfidence", "offset"])
        writer.writerows(readings)
    return dict(info, videoSamplesWithMetadata=video, sameImageTime=equal)
