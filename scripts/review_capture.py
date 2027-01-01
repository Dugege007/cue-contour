#!/usr/bin/env python3
"""Validate a locally exported CueContour batch, then build an offline frame inspector."""
import argparse
import csv
import json
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

import capture_color
import capture_depth
from capture_format import geometry, require, sha, stats, strict_json
from rerun_capture import Replay, run

FILES = {"original.mp4", "preview-ar.mp4", "manifest.json", "frames.jsonl", "ar.jsonl", "events.jsonl",
         "calibration.json", "imu.csv", "audio.jsonl", "camera.jsonl"} | capture_depth.DEPTH


def valid_id(value):
    return isinstance(value, str) and len(value) == 36 and str(UUID(value)) == value


def package_index(package):
    require(package.getinfo("batch.json").file_size < 8*1024**2, "索引过大")
    batch = strict_json(package.read("batch.json"))
    require(batch.get("schemaMajor") == 1 and valid_id(batch.get("exportId")), "不支持的批次")
    ids = [clip["clipId"] for clip in batch["clips"]]
    require(ids and len(ids) == len(set(ids)) and all(map(valid_id, ids)), "片段编号重复或无效")
    fields = ("setId", "part", "parts", "totalClips")
    if any(k in batch for k in fields):
        require(valid_id(batch.get("setId")) and
                all(type(batch.get(k)) is int for k in fields[1:]) and
                1 <= batch["part"] <= batch["parts"] and 2 <= batch["parts"] and
                len(ids) + batch["parts"]-1 <= batch["totalClips"], "分包索引无效")
    return batch


def ordered_parts(files):
    """Only open files the user listed. Do not infer paths from an untrusted manifest."""
    parts = []
    for file in files:
        with zipfile.ZipFile(file) as z:
            info = package_index(z)
            require("setId" in info, "多个输入必须来自同一组分包")
            parts.append((info, file))
    parts.sort(key=lambda item: item[0]["part"])
    base = parts[0][0]
    require(len(parts) == base["parts"] and len({p["exportId"] for p,_ in parts}) == len(parts) and
            all(p["part"] == i and all(p[k] == base[k] for k in ("setId", "parts", "totalClips"))
                for i,(p,_) in enumerate(parts,1)), "分包重复、缺失或不属于同一组")
    clips = [item["clipId"] for p,_ in parts for item in p["clips"]]
    require(len(clips) == len(set(clips)) == base["totalClips"], "分包片段重复或总数不符")
    return parts


def unpack(source, output, expected_part=None):
    """Validate the allowlist, clip ownership, digests and bounds before invoking a decoder."""
    with zipfile.ZipFile(source) as package:
        entries = package.infolist()
        names = {item.filename for item in entries}
        require(len(entries) == len(names) <= 250000, "ZIP 成员重复或过多")
        require({"checksums.sha256", "batch.json"} <= names, "缺少批次索引或校验清单")
        require(sum(item.file_size for item in entries) + 16*1024**2 < shutil.disk_usage(output).free, "解包空间不足")
        require(package.getinfo("checksums.sha256").file_size < 64*1024**2, "索引过大")
        batch = package_index(package)
        require(expected_part is None or batch == expected_part, "分包索引发生变化")
        ids = [clip["clipId"] for clip in batch["clips"]]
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
                    parts[2] in FILES, "未知或越界路径")
            require((package.getinfo(name).external_attr >> 28) != 10, "不接受符号链接")
        for name in sorted(names):
            item = package.getinfo(name)
            require(not item.is_dir() and not item.flag_bits & 1, "不接受目录或加密成员")
            target = output / name
            if expected_part is not None and name in {"batch.json", "checksums.sha256"}:
                target = output / "parts" / f'{batch["part"]:03}' / name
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
            capture_depth.validate_members(meta, members,
                                           not meta.get("rawOnly") and bool(meta.get("options", {}).get("batch")))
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


def stream_info(file):
    command = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-show_streams", "-print_format", "json", str(file)]
    command[-1:-1] = ["-f", "mov", "-enable_drefs", "0"]
    streams = strict_json(subprocess.check_output(command))["streams"]
    video = [s for s in streams if s["codec_type"] == "video"]
    audio = [s for s in streams if s["codec_type"] == "audio"]
    require(len(video)==1 and len(audio)<=1, "音视频轨道数不符")
    v = video[0]
    angle = next((float(x["rotation"]) for x in v.get("side_data_list", []) if "rotation" in x),0)
    require(angle % 90 == 0, "不支持非直角的轨道旋转")
    return {"width":v["width"],"height":v["height"],"rotation":int(-angle)%360,
            "channels":audio[0]["channels"] if audio else 0,
            "sampleRate":int(audio[0]["sample_rate"]) if audio else 0,
            **capture_color.metadata(v)}


def probe(file, meta):
    received = stream_info(file)
    require(all(received[key]==meta[key] for key in ("width","height","rotation","channels")), "音轨、尺寸或旋转不符")
    if received["channels"]:
        require(received["sampleRate"] == meta["sampleRate"], "声音声明不符")
    meta.update({k:received[k] for k in capture_color.COLOR_FIELDS})
    command = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-select_streams", "v:0",
               "-show_frames", "-show_entries", "frame=best_effort_timestamp_time:frame_side_data=:side_data=", "-of", "json", str(file)]
    command[-1:-1] = ["-f", "mov", "-enable_drefs", "0"]
    frames = strict_json(subprocess.check_output(command))["frames"]
    times = [round(float(frame["best_effort_timestamp_time"])*1e6) for frame in frames]
    require(times and all(b > a for a, b in zip(times, times[1:])), "视频帧 PTS 无效或重复")
    return times


def records(file):
    with file.open(encoding="utf-8") as inp:
        for line in inp:
            yield strict_json(line)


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

STAGE_COLUMNS = ("analysis_result","measured_pose","prepare_ms","queue_ms","table_ms",
                 "follow_ms","ready_ms","publish_ms","receive_to_publish_ms","analysis_long_edge_px")


def analysis_stages(row, view, full):
    """Only device elapsed-realtime timestamps are comparable, even if the lens clock is unknown."""
    trace = view.get("analysis")
    if trace is None:
        return [None] * len(STAGE_COLUMNS)
    require(full and type(trace) is dict, "普通录像不应附加开发计时")
    result, pose = trace.get("result"), trace.get("measured")
    for name in (result, pose or "UNKNOWN"):
        require(type(name) is str and re.fullmatch("[A-Z_]{1,48}", name), "分析诊断状态无效")
    require(pose is None or type(pose) is str and pose, "定位状态无效")
    edge = trace.get("longEdge")
    require(edge is None or type(edge) is int and 1 <= edge <= 16384, "分析尺寸无效")
    stages = [trace.get(k) for k in ("preparedNs","workNs","tableNs","followNs")]
    checkpoints = [row.get("receivedNs"), *stages, view.get("readyNs"), view.get("publishedNs")]
    visited = [t for t in checkpoints if t is not None]
    require(type(checkpoints[0]) is int and None not in checkpoints[-2:] and
            all(type(t) is int and 0 <= t < 2**63 for t in visited) and visited == sorted(visited),
            "分析计时缺失或顺序异常")
    require(all(before is not None or after is None for before,after in zip(stages,stages[1:])),
            "分析阶段不连续")
    require(not row.get("draw") or result in {"LOCAL","READY"}, "未送显的画面存在绘制记录")
    if result in {"LOCAL","READY"}:
        require(None not in stages and pose, "完整分析缺少计时")
    def millis(a, b):
        return None if a is None or b is None else round((b-a)/1e6, 4)
    return [result, pose, *[millis(a,b) for a,b in zip(checkpoints,checkpoints[1:])],
            millis(checkpoints[0],checkpoints[-1]), edge]


def stage_summary(analysis):
    counts = Counter(a[0] for a in analysis if a[0])
    if not counts:
        return None
    active = [a for a in analysis if a[0] and a[0] not in {"BUSY","INACTIVE"}]
    return {"counts":dict(counts), "longEdges":dict(Counter(a[-1] for a in active if a[-1])),
            "timing":{col:stats([r[i] for r in active if r[i] is not None])
                      for i,col in enumerate(STAGE_COLUMNS) if col.endswith("_ms")}}


def analyze(dir_, replay=None, meta=None, display=False):
    if meta is None:
        meta = strict_json((dir_ / "manifest.json").read_bytes())
    times = probe(dir_ / "original.mp4", meta)
    if (dir_ / "preview-ar.mp4").exists():
        preview = probe(dir_ / "preview-ar.mp4", dict(meta))
        require(len(times) == len(preview) and all(abs(a-b) <= 12 for a,b in zip(times,preview)),
                "AR 视频与原片时基不同")
    result = {"clipId": meta["clipId"], "samples": len(times), "channels": meta["channels"],
              "imuSync": meta.get("imuSync", "none"), "depth": "none",
              "frameIntervalMs": stats([(b-a)/1000 for a, b in zip(times, times[1:])])}
    result["color"] = {k:meta.get(k,"unknown") for k in capture_color.COLOR_FIELDS}
    plan = capture_color.conversion(meta)
    if (display or replay) and plan.filters:
        proxy = dir_/"preview-sdr.mp4"
        require(16<=min(meta["width"],meta["height"]) and max(meta["width"],meta["height"])<=4096 and
                meta["width"]*meta["height"]<=4096*2160,"超出校色尺寸限制")
        require(not proxy.exists(),"已有校色副本，改用新目录")
        with tempfile.TemporaryDirectory(dir=dir_) as staging:
            candidate = Path(staging)/"playback.mp4"
            capture_color.render(dir_/"original.mp4",candidate,plan)
            received = stream_info(candidate)
            checked = probe(candidate,received)
            capture_color.verify_proxy(meta,received,times,checked,plan)
            candidate.rename(proxy)
        result["color"].update(proxy=plan.name,proxySha256=sha(proxy),
                               maxPtsErrorUs=max(abs(a-b) for a,b in zip(times,checked)))
    if meta.get("rawOnly"):
        result["rawOnly"] = True
        inspect_frames(dir_,result,meta,[],[[t,"",None] for t in times],[],replay)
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
        require(type(number) is int and number in known and number not in views and item["style"] == 1,
                "AR 编号未知、重复或样式未知")
        if meta["options"].get("batch") or "state" in item:
            require(re.fullmatch("[A-Z_]{1,48}", item["state"]), "分析状态无效")
        views[number] = item
    draws = {}
    for item in events:
        require(type(item["timeNs"]) is int and item["timeNs"] >= 0, "无效的显示时刻")
        if item.get("event") == "DRAW":
            number = item["sourceId"]
            require(type(number) is int and number not in draws and number in views and
                    type(item["penPx"]) in (float,int) and 0 < item["penPx"] < 100, "无来源的绘制或重复提交")
            draws[number] = item
    stamped = [f for f in frames if "sample" in f]
    require(len(stamped) == len(times) == meta["summary"]["samples"], "索引分母不一致")
    require(len(events) == meta["summary"]["events"], "显示事件缺失")
    full = bool(meta["options"].get("batch"))
    mapped = set()
    delays, residuals, ink, accepted = [], [], [], {}
    analysis = []
    with (dir_ / "timeline.csv").open("x", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["sample","pts_us","source","capture_ns","residual_us","draw","state","draw_delay_ms",*STAGE_COLUMNS])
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
                checked = geometry(view,meta)
                require(source not in accepted, "重复绘制底图")
                accepted[source] = i
                if full:
                    require(row.get("submitted") and row["crop"][2:4] == [meta["width"],meta["height"]] and
                            row["crop"][4] == view["rotation"], "绘制时裁剪或方向不符")
                    if meta.get("imuSync") == "realtime_not_verified" and stamp <= row["receivedNs"]:
                        lag = round((draws[source]["timeNs"]-stamp)/1e6, 4)
                        delays.append(lag)
            clocks = analysis_stages(row,view,full)
            analysis.append(clocks)
            writer.writerow([i,time,source,stamp,residual,int(row["draw"]),view.get("state"),lag,*clocks])
            ink.append([time,view.get("state",""),[draws[source]["penPx"],checked] if row["draw"] else None])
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
    skipped = [f for f in frames if "sample" not in f]
    missing = Counter(f.get("reason","unknown") for f in skipped)
    require(all(type(k) is str and re.fullmatch("[a-z_]{1,48}",k) for k in missing), "跳过原因无效")
    result.update(sourceFrames=len(frames), noVideoReasons=dict(missing))
    if full:
        all_results = Counter(row[0] for row in analysis)
        for f in skipped:
            state = analysis_stages(f,views.get(f["sourceId"],{}),True)[0]
            all_results[state] += 1
        result["sourceStates"] = {k or "MISSING":n for k,n in all_results.items()}
        calibration = strict_json((dir_/"calibration.json").read_bytes())
        result["camera"] = capture_depth.camera(dir_,meta,frames)
        result["depth"] = capture_depth.measurements(dir_,meta,frames,calibration)
        if "counts" in meta:
            require(meta["counts"] == {k:v["count"] for k,v in result["imu"].items()}, "惯性流计数不符")
    # Convert device nanoseconds to relative milliseconds before embedding numbers in JavaScript.
    if submissions:
        epoch = submissions[0][0]
        submissions = [[round((t-epoch)/1e6,3),i] for t,i in submissions]
    summary = stage_summary(analysis)
    if summary:
        result["analysis"] = summary
    inspect_frames(dir_,result,meta,stamped,ink,submissions,replay,analysis if summary else None)
    return result


def inspect_frames(dir_, result, meta, stamped, ink, submissions, replay, analysis=None):
    payload = {"frames":ink,"analysis":analysis,"events":submissions,"rotation":meta["rotation"],
               "width":meta["width"],"height":meta["height"],"rawOnly":bool(meta.get("rawOnly")),"channels":meta["channels"]}
    if "sourceFrames" in result:
        payload["coverage"] = {"sources":result["sourceFrames"], "recorded":result["samples"],
                               "submitted":result["submitted"], "paired":result["authorized"],
                               "busy":result.get("sourceStates",{}).get("BUSY")}
    if replay:
        times = [frame[0] for frame in ink]
        payload["rerun"],summary = run(replay,dir_,meta,times,stamped,ink)
        result["rerun"] = summary
        payload["motion"] = summary["motion"]
    template = Path(__file__).with_name("review_capture.html").read_text(encoding="utf-8")
    if "proxy" in result.get("color",{}):
        template = template.replace('src="original.mp4"', 'src="preview-sdr.mp4"')
        template = template.replace('<!--SDR-->', '<a href="preview-sdr.mp4">SDR 校色副本</a>')
        template = template.replace("画面按视频采样时间显示","此处显示校色副本，重算直接解码原片。画面按视频采样时间显示")
    encoded = json.dumps(payload,ensure_ascii=True,separators=(",",":")).replace("<",r"\u003c")
    (dir_ / "review.html").write_text(template.replace("/*FRAME_DATA*/",encoded),encoding="utf-8")



def catalog(destination, report):
    # Clip IDs are canonical UUIDs. No labels, paths or HTML from the package are interpolated.
    rows = []
    for i,clip in enumerate(report["clips"],1):
        identifier = clip["clipId"]
        require(valid_id(identifier),"索引片段编号非法")
        path = "clips/"+identifier+"/"
        page = "review.html" if (destination/path/"review.html").is_file() else "original.mp4"
        source = "仅原片" if clip.get("rawOnly") else f'{clip["authorized"]} 帧叠加'
        if "proxy" in clip.get("color",{}):
            source += " · 校色回放"
        data = clip.get("rerun")
        outcome = f'{data["aligned"]} 整桌 · {data["local"]} 局部' if data else "未重算"
        audio = {0:"无声",1:"单声道",2:"双声道"}.get(clip["channels"],"多声道")
        rows.append(f'<tr><td><a href="{path}{page}">{i:02} · {identifier[:8]}</a></td>'
                    f'<td>{clip["samples"]}</td><td>{audio}</td><td>{source}</td><td>{outcome}</td></tr>')
    html = """<!doctype html><html lang="zh"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>扫描录像 · 批次</title><style>
body{margin:6vh auto;max-width:980px;color:#ebf7f6;background:#091418;padding:0 16px;font:16px/1.55 system-ui}
table{border-collapse:collapse;white-space:nowrap;width:100%;font-variant-numeric:tabular-nums}
td,th{border-bottom:1px solid #304845;padding:12px;text-align:left}th,p{color:#a9c3c1}
a{color:#90ecdf}a:hover{color:#ffdb83}div{overflow:auto}h1{font-size:26px}
</style><main><h1>扫描录像 · 批次检查</h1>
<p>点击片段打开原片或逐帧检查。现场栏只统计确有绘制且匹配原片的帧。电脑重算单独统计，不能用来证明位置准确。</p>
<div><table><thead><tr><th>片段</th><th>视频帧</th><th>声音</th><th>现场</th><th>电脑重算</th></tr></thead>
<tbody>"""+"".join(rows)+"""</tbody></table></div><p><a href="report.json">打开详细报告</a></p></main></html>"""
    if report.get("set"):
        group = report["set"]
        notice = (f'第 {group["part"]} / {group["parts"]} 包，仅核对本包。整组共 {group["totalClips"]} 段。'
                  if group.get("part") else f'整组 {group["parts"]} 包，共 {group["totalClips"]} 段，已合并核对。')
        html = html.replace("</h1>", "</h1><p>"+notice+"</p>")
    (destination/"index.html").write_text(html,encoding="utf-8")


def review(source, destination, replay=None, movie=False, parts=()):
    require(not (movie and parts), "单个视频不能与分包混用")
    require(not movie or source.is_file(), "请提供本机 MP4 文件")
    if replay:
        require(replay.jar.is_file() and destination.resolve() not in replay.jar.resolve().parents,
                "复算工具应预先构建，不得来自正在解压的包")
    destination.mkdir(parents=True, exist_ok=False)
    if movie:
        require(source.suffix.lower()==".mp4","请选择 MP4 原片")
        digest = sha(source)
        clip_id = str(UUID(digest[:32]))
        folder = destination/"clips"/clip_id
        folder.mkdir(parents=True)
        copy = folder/"original.mp4"
        shutil.copyfile(source,copy)
        require(sha(copy)==digest,"原片复制不完整")
        info = dict(stream_info(copy),clipId=clip_id,rawOnly=True)
        report = {"originalSha256":digest,"clips":[analyze(folder,replay,info,display=True)]}
    else:
        if parts:
            group = ordered_parts([source, *parts])
            first = group[0][0]
            report = {"set": {k: first[k] for k in ("setId","parts","totalClips")}, "packages": [], "clips": []}
            clips = []
            for expected, path in group:
                index = unpack(path,destination,expected)
                clips.extend(index["clips"])
                report["packages"].append({"exportId": index["exportId"], "part": index["part"],
                                           "packageSha256": sha(path)})
        else:
            index = unpack(source, destination)
            report = {"packageSha256": sha(source), "clips": []}
            clips = index["clips"]
            if "setId" in index:
                report["set"] = {k: index[k] for k in ("setId","part","parts","totalClips")}
        for clip in clips:
            report["clips"].append(analyze(destination / "clips" / clip["clipId"],replay))
    (destination / "report.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    catalog(destination,report)
    return report


def main():
    parser = argparse.ArgumentParser(description="离线检查 CueContour 批次和逐帧对应，需要 ffprobe")
    parser.add_argument("zip", type=Path)
    parser.add_argument("--part", action="append", type=Path, default=[], help="追加同一组的其他 ZIP，可重复。给出后要求整组齐全")
    parser.add_argument("--out", required=True, type=Path, help="新的结果目录，已经存在时拒绝覆盖")
    parser.add_argument("--rerun", type=Path, metavar="JAR", help="用本地构建的 cue-replay.jar 独立重算，需要 ffmpeg 和 Java 17+")
    parser.add_argument("--movie", action="store_true", help="单个 MP4，复制到新目录，按色彩标记生成校色回放，可另加 --rerun 重算")
    parser.add_argument("--profile", choices=("STUDY","HUACAI"), default="STUDY",help="缺台面尺寸时假设的台型")
    parser.add_argument("--imu", action="store_true", help="仅当时基和方向足够时，试用同步惯性数据")
    parser.add_argument("--numbers", action="store_true", help="从原片同步计算 A 到 D 四组候选，写入 rerun.jsonl")
    parser.add_argument("--refine", action="store_true", help="试用近景球组约束")
    parser.add_argument("--whole-only", action="store_true", help="重算时仅使用整桌定位")
    args = parser.parse_args()
    if args.whole_only and (args.numbers or args.refine):
        parser.error("号码和球组约束需要局部跟随")
    if not args.rerun and (args.imu or args.refine or args.numbers or args.whole_only):
        parser.error("以上重算选项需要 --rerun")
    try:
        replay = Replay(args.rerun,args.imu,args.numbers,args.refine,not args.whole_only,args.profile) if args.rerun else None
        report = review(args.zip, args.out, replay, args.movie, args.part)
        if report.get("set", {}).get("part"):
            print("只核对了单个分包。可使用 --part 指定其余文件核对整组。")
        for clip in report["clips"]:
            print(clip["clipId"], "视频帧",clip["samples"], "有绘制",clip.get("authorized",0),
                  "声道",clip["channels"], "IMU",clip["imuSync"])
            if "proxy" in clip.get("color",{}):
                print("  校色副本",clip["color"]["proxy"],"最大时间差 μs",clip["color"]["maxPtsErrorUs"])
            if "rerun" in clip:
                data = clip["rerun"]
                print("  重算定位",data["aligned"],"近景跟随",data["local"],"惯性",data["motion"])
        print("检查完成", args.out / "index.html")
    except (OSError, AttributeError, OverflowError, ValueError, KeyError, TypeError, IndexError, subprocess.SubprocessError, zipfile.BadZipFile) as err:
        print("未通过校验，请勿使用未完成的输出。", err, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
