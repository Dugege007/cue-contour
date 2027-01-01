#!/usr/bin/env python3
"""Validate a locally exported CueContour batch, then build an offline frame inspector."""
import argparse
import csv
import hashlib
import json
import math
import re
import shutil
import subprocess
import sys
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

FILES = {"original.mp4", "preview-ar.mp4", "manifest.json", "frames.jsonl", "ar.jsonl", "events.jsonl",
         "calibration.json", "imu.csv", "audio.jsonl", "depth/index.jsonl"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def strict_json(data):
    def fields(pairs):
        obj = dict(pairs)
        require(len(obj) == len(pairs), "重复的 JSON 字段")
        return obj

    def invalid(value):
        raise ValueError("非法数字 " + value)

    def decimal(value):
        num = float(value)
        require(math.isfinite(num), "数字超出范围")
        return num

    return json.loads(data, object_pairs_hook=fields, parse_constant=invalid, parse_float=decimal)


def valid_id(value):
    return isinstance(value, str) and len(value) == 36 and str(UUID(value)) == value


def sha(path):
    h = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def unpack(source, output):
    """Validate the allowlist, clip ownership, digests and bounds before invoking a decoder."""
    with zipfile.ZipFile(source) as package:
        entries = package.infolist()
        names = {item.filename for item in entries}
        require(len(entries) == len(names) <= 250000, "ZIP 成员重复或过多")
        require({"checksums.sha256", "batch.json"} <= names, "缺少批次索引或校验清单")
        require(sum(item.file_size for item in entries) + 16*1024**2 < shutil.disk_usage(output).free, "解包空间不足")
        require(package.getinfo("batch.json").file_size < 8*1024**2 and
                package.getinfo("checksums.sha256").file_size < 64*1024**2, "索引过大")
        batch = strict_json(package.read("batch.json"))
        require(batch.get("schemaMajor") == 1 and valid_id(batch.get("exportId")), "不支持的批次")
        ids = [clip["clipId"] for clip in batch["clips"]]
        require(ids and len(ids) == len(set(ids)) and all(map(valid_id, ids)), "片段编号重复或无效")
        sums = {}
        for line in package.read("checksums.sha256").decode("utf-8").splitlines():
            digest, sep, name = line.partition("  ")
            require(sep and name not in sums and re.fullmatch("[0-9a-f]{64}", digest), "校验清单无效")
            sums[name] = digest
        require(set(sums) == names - {"checksums.sha256"}, "清单与 ZIP 不一致")
        expected = set(ids)
        for name in names - {"checksums.sha256", "batch.json"}:
            parts = name.split("/", 2)
            require(len(parts) == 3 and parts[0] == "clips" and parts[1] in expected and
                    (parts[2] in FILES or re.fullmatch(r"depth/D[0-9]{1,12}\.bin", parts[2])), "未知或越界路径")
            require((package.getinfo(name).external_attr >> 28) != 10, "不接受符号链接")
        for name in sorted(names):
            item = package.getinfo(name)
            require(not item.is_dir() and not item.flag_bits & 1, "不接受目录或加密成员")
            target = output / name
            target.parent.mkdir(parents=True, exist_ok=True)
            require(output.resolve() in target.resolve().parents, "越界路径")
            with package.open(name) as src, target.open("xb") as dst:
                shutil.copyfileobj(src, dst, 256*1024)
            if name in sums:
                require(sha(target) == sums[name], "文件摘要不符 " + name)
        for item in batch["clips"]:
            prefix = "clips/" + item["clipId"] + "/"
            meta = strict_json((output / prefix / "manifest.json").read_bytes())
            require(meta.get("schemaMajor") == 1 and meta["clipId"] == item["clipId"], "跨片段或版本错误")
            members = {q[len(prefix):] for q in names if q.startswith(prefix)} - {"manifest.json"}
            require("original.mp4" in members and set(meta["sizes"]) == set(meta["sha256"]) == members, "片段文件不完整")
            for file in members:
                require(meta["sizes"][file] == package.getinfo(prefix+file).file_size and
                        sums[prefix+file] == meta["sha256"][file], "片段摘要或尺寸不符")
            require(item["channels"] == meta["channels"] and (not meta.get("mutedCopy") or
                    (meta["channels"] == 0 and "audio.jsonl" not in members)), "静音声明不一致")
            require(meta["channels"] in (0, 1, 2) and meta["rotation"] in (0, 90, 180, 270), "声道或方向无效")
            if meta.get("rawOnly"):
                require(members == {"original.mp4"} and not item.get("ar"), "原片包含多余的资料")
            else:
                require(meta.get("complete") and meta.get("style") == 1, "回放资料不完整或样式不支持")
                require({"ar.jsonl", "frames.jsonl", "events.jsonl"} <= members, "缺少回放流")
                batch_id = meta["options"].get("batch", {}).get("id")
                require(item.get("batchId") == batch_id, "采集批次错配")
                if batch_id:
                    require(("audio.jsonl" in members) == (meta["channels"] > 0), "声音记录缺失或多余")
                    require(valid_id(batch_id) and {"calibration.json", "imu.csv"} <= members, "缺少全数据流")
                else:
                    require(not ({"imu.csv", "calibration.json", "audio.jsonl"} & members), "普通片段含额外传感器资料")
        return batch


def probe(file, meta):
    command = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-show_streams", "-print_format", "json", str(file)]
    command[-1:-1] = ["-f", "mov", "-enable_drefs", "0"]
    streams = strict_json(subprocess.check_output(command))["streams"]
    video = [s for s in streams if s["codec_type"] == "video"]
    audio = [s for s in streams if s["codec_type"] == "audio"]
    require(len(video) == 1 and len(audio) == int(meta["channels"] > 0), "音视频轨道数不符")
    if audio:
        require(audio[0]["channels"] == meta["channels"] and int(audio[0]["sample_rate"]) == meta["sampleRate"], "声音声明不符")
    v = video[0]
    require((v["width"], v["height"]) == (meta["width"], meta["height"]), "视频尺寸不符")
    angle = next((int(x["rotation"]) for x in v.get("side_data_list", []) if "rotation" in x), 0)
    require((-angle) % 360 == meta["rotation"], "轨道旋转不符")
    command = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-select_streams", "v:0",
               "-show_frames", "-show_entries", "frame=best_effort_timestamp_time", "-of", "json", str(file)]
    command[-1:-1] = ["-f", "mov", "-enable_drefs", "0"]
    frames = strict_json(subprocess.check_output(command))["frames"]
    times = [round(float(frame["best_effort_timestamp_time"])*1e6) for frame in frames]
    require(times and all(b > a for a, b in zip(times, times[1:])), "视频帧 PTS 无效或重复")
    return times


def records(file):
    with file.open(encoding="utf-8") as inp:
        for line in inp:
            yield strict_json(line)


def stats(numbers):
    if not numbers:
        return None
    values = sorted(numbers)
    return {"n": len(values), "median": values[len(values)//2],
            "p95": values[math.ceil(.95*len(values))-1], "max": values[-1]}


def motion(dir_, clip_id):
    if not (dir_ / "imu.csv").is_file():
        return {}
    samples = defaultdict(list)
    with (dir_ / "imu.csv").open(encoding="utf-8", newline="") as src:
        for i, row in enumerate(csv.DictReader(src), 1):
            require(row["clipId"] == clip_id and int(row["seq"]) == i, "IMU 编号或归属不符")
            samples[row["sensor"]].append(int(row["tNs"]))
    result = {}
    for channel, times in samples.items():
        gaps = [round((b-a)/1e6, 4) for a, b in zip(times, times[1:])]
        result[channel] = {"count": len(times), "nonIncreasing": sum(d <= 0 for d in gaps),
                           "intervalMs": stats(gaps)}
    return result

def analyze(dir_):
    meta = strict_json((dir_ / "manifest.json").read_bytes())
    times = probe(dir_ / "original.mp4", meta)
    if (dir_ / "preview-ar.mp4").exists():
        preview = probe(dir_ / "preview-ar.mp4", meta)
        require(len(times) == len(preview) and all(abs(a-b) <= 12 for a,b in zip(times,preview)),
                "AR 视频与原片时基不同")
    result = {"clipId": meta["clipId"], "samples": len(times), "channels": meta["channels"],
              "imuSync": meta.get("imuSync", "none"), "depth": "none",
              "frameIntervalMs": stats([(b-a)/1000 for a, b in zip(times, times[1:])])}
    if meta.get("rawOnly"):
        result["rawOnly"] = True
        return result
    frames = list(records(dir_ / "frames.jsonl"))
    events = list(records(dir_ / "events.jsonl"))
    sources = [row["sourceId"] for row in frames]
    require(all(type(n) is int and n > 0 for n in sources) and sources == sorted(set(sources)),
            "源帧编号重复或顺序错误")
    known = set(sources)
    require(all((("sample" in row) == row["paired"]) and (row["paired"] or not row["draw"])
                for row in frames), "未配对底图被分配样本或绘制")
    views = {}
    for item in records(dir_ / "ar.jsonl"):
        number = item["sourceId"]
        require(number in known and number not in views and item["style"] == 1, "AR 编号未知、重复或样式未知")
        if meta["options"].get("batch") or "state" in item:
            require(re.fullmatch("[A-Z_]{1,48}", item["state"]), "分析状态无效")
        views[number] = item
    draws = {}
    for item in events:
        require(type(item["timeNs"]) is int and item["timeNs"] >= 0, "无效的显示时刻")
        if item.get("event") == "DRAW":
            number = item["sourceId"]
            require(number not in draws and number in views and 0 < item["penPx"] < 100, "无来源的绘制或重复提交")
            draws[number] = item
    stamped = [f for f in frames if "sample" in f]
    require(len(stamped) == len(times) == meta["summary"]["samples"], "索引分母不一致")
    require(len(events) == meta["summary"]["events"], "显示事件缺失")
    full = bool(meta["options"].get("batch"))
    mapped = set()
    delays, residuals, ink, accepted = [], [], [], {}
    with (dir_ / "timeline.csv").open("x", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["sample","pts_us","source","capture_ns","residual_us","draw","state","draw_delay_ms"])
        for i, (row, time) in enumerate(zip(stamped, times)):
            require(i == row["sample"] and abs(row["ptsUs"]-time) <= 12, "视频样本号或解码 PTS 不符")
            source = row.get("sourceId")
            residual = None
            if row["paired"]:
                require(type(source) is int and source > 0 and source not in mapped, "源帧重复或缺失")
                mapped.add(source)
                if full:
                    require(row["inputUs"] == row["codecUs"], "编码器未保留时间")
                    residual = abs(row["inputUs"]-time)
                    require(residual <= 12, "封装时间超出量化误差")
                    residuals.append(residual)
            lag = None
            view = views.get(source, {})
            stamp = row.get("captureNs")
            if row["draw"]:
                require(row["paired"] and source in draws and view.get("width") and view.get("height"), "绘制缺少同源图元")
                require(view["rotation"] in (0,90,180,270) and 0 < view["width"] <= 16384 and
                        0 < view["height"] <= 16384, "图元画幅无效")
                require(source not in accepted, "重复绘制底图")
                accepted[source] = i
                if full:
                    require(row.get("submitted") and row["crop"][2:4] == [meta["width"],meta["height"]] and
                            row["crop"][4] == view["rotation"], "绘制时裁剪或方向不符")
                    if meta.get("imuSync") == "realtime_not_verified" and stamp <= row["receivedNs"]:
                        lag = round((draws[source]["timeNs"]-stamp)/1e6, 4)
                        delays.append(lag)
            writer.writerow([i,time,source,stamp,residual,int(row["draw"]),view.get("state"),lag])
            ink.append([time,view.get("state",""),[draws[source]["penPx"],view] if row["draw"] else None])
    require(len(mapped) == meta["summary"]["paired"] and len(accepted) == meta["summary"]["marks"], "AR 计数不一致")
    submissions = [[e["timeNs"], accepted.get(e.get("sourceId")) if e["event"]=="DRAW" else None]
                   for e in events if e["event"] in ("DRAW","CLEAR")]
    result.update({"paired": len(mapped), "submitted": len(draws), "authorized": len(accepted),
                   "submittedInVideo": len(accepted)/len(draws) if draws else None,
                   "displayRecords": len(submissions), "noVideo": len(frames)-len(stamped),
                   "cameraMetadata": sum(bool(f.get("camera")) for f in frames),
                   "clockAnomalies": sum(f.get("captureNs",0)>f.get("receivedNs",0) for f in frames),
                   "events": dict(Counter(e["event"] for e in events)), "states": dict(Counter(v.get("state","unknown") for v in views.values())),
                   "encodeResidualUs": stats(residuals), "submitDelayMsUnverified": stats(delays),
                   "imu": motion(dir_,meta["clipId"])})
    if full:
        result["depth"] = strict_json((dir_/"calibration.json").read_bytes()).get("depthStatus","not_recorded")
        if "counts" in meta:
            require(meta["counts"] == {k:v["count"] for k,v in result["imu"].items()}, "惯性流计数不符")
    # Convert device nanoseconds to relative milliseconds before embedding numbers in JavaScript.
    if submissions:
        epoch = submissions[0][0]
        submissions = [[round((t-epoch)/1e6,3),i] for t,i in submissions]
    payload = {"frames":ink,"events":submissions,"rotation":meta["rotation"],
               "width":meta["width"],"height":meta["height"]}
    template = Path(__file__).with_name("review_capture.html").read_text(encoding="utf-8")
    encoded = json.dumps(payload,ensure_ascii=True,separators=(",",":")).replace("<",r"\u003c")
    (dir_ / "review.html").write_text(template.replace("/*FRAME_DATA*/",encoded),encoding="utf-8")
    return result


def review(source, destination):
    destination.mkdir(parents=True, exist_ok=False)
    index = unpack(source, destination)
    report = {"packageSha256": sha(source), "clips": []}
    for clip in index["clips"]:
        report["clips"].append(analyze(destination / "clips" / clip["clipId"]))
    (destination / "report.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    return report


def main():
    parser = argparse.ArgumentParser(description="离线检查 CueContour 批次和逐帧对应，需要 ffprobe")
    parser.add_argument("zip", type=Path)
    parser.add_argument("--out", required=True, type=Path, help="新的结果目录，已经存在时拒绝覆盖")
    args = parser.parse_args()
    try:
        report = review(args.zip, args.out)
        for clip in report["clips"]:
            print(clip["clipId"], "视频帧",clip["samples"], "有绘制",clip.get("authorized",0),
                  "声道",clip["channels"], "IMU",clip["imuSync"])
        print("检查完成", args.out / "report.json")
    except (OSError, AttributeError, OverflowError, ValueError, KeyError, TypeError, IndexError, subprocess.SubprocessError, zipfile.BadZipFile) as err:
        print("未通过校验，请勿使用未完成的输出。", err, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
