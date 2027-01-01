"""Run the trusted local JVM replay tool on decoded frames. Never execute an archive member."""
import csv
import json
import math
import re
import shutil
from contextlib import closing
import subprocess
import tempfile
from dataclasses import dataclass
from pathlib import Path

import capture_format as lib


def check(test, message):
    if not test:
        raise ValueError(message)


@dataclass(frozen=True)
class Replay:
    jar: Path
    motion: bool = False
    numbers: bool = False
    refine: bool = False
    follow: bool = True
    profile: str = "STUDY"


def dimensions(meta):
    w, h = meta["width"], meta["height"]
    check(type(w) is int and type(h) is int and 16 <= min(w,h) and max(w,h) <= 4096
          and w*h <= 4096*2160, "超出复算分辨率范围")
    if meta["rotation"] % 180:
        w, h = h, w
    scale = min(1, 800/max(w,h))
    return w, h, int(w*scale+.5), int(h*scale+.5)


def mapped_lens(cal, row, meta):
    """Only accept the same rear axis-aligned transform as TrackingLens. No fitted AR poses as inputs."""
    k = cal.get("intrinsics")
    m = row.get("sensorToBuffer")
    crop = row.get("crop")
    if not k or not m or not crop or len(k) < 4 or len(m) != 9 or len(crop) != 5:
        return []
    if (cal.get("mirrored") is not False or m[6:] != [0,0,1] or abs(m[1])+abs(m[3]) > 1e-6 or
            m[0] <= 0 or m[4] <= 0 or crop[2:] != [meta["width"],meta["height"],meta["rotation"]]):
        return []
    w,h,sw,sh = dimensions(meta)
    x = k[2]*m[0]+m[2]-crop[0]
    y = k[3]*m[4]+m[5]-crop[1]
    a, b = k[0]*m[0], k[1]*m[4]
    turn = crop[4]
    if turn == 90:
        x,y,a,b = w-y,x,b,a
    elif turn == 180:
        x,y = w-x,h-y
    elif turn == 270:
        x,y,a,b = y,h-x,b,a
    a,b = a*sw/w, b*sh/h
    if not (b > 0 and .25 <= a/max(sw,sh) <= 3.5 and .95 <= a/b <= 1.05
            and .25 <= x/w <= .75 and .25 <= y/h <= .75):
        return []
    return [a,b,x*sw/w,y*sh/h]


def usable_motion(meta, cal, frames, wanted):
    if not wanted:
        return "disabled"
    if (meta.get("imuSync") != "realtime_not_verified" or meta.get("clock") != "REALTIME"
            or cal.get("clock") != "REALTIME" or cal.get("mirrored") is not False
            or cal.get("orientation") not in (0,90,180,270)):
        return "unsupported_clock_or_axes"
    if not frames:
        return "no_captures"
    prev = -1
    for row in frames:
        t, arrival = row.get("captureNs"), row.get("receivedNs")
        if not (row.get("paired") and type(t) is int and type(arrival) is int and prev < t <= arrival
                and row.get("crop",[])[2:] == [meta["width"],meta["height"],meta["rotation"]]):
            return "mismatch_or_invalid_exposure"
        prev = t
    return "candidate"


def readings(folder):
    result, last = [], {}
    with (folder/"imu.csv").open(encoding="utf-8",newline="") as inp:
        for sample in csv.DictReader(inp):
            key = sample["sensor"]
            if key not in ("gyro","gravity"):
                continue
            t, received = int(sample["tNs"]), int(sample["receivedNs"])
            v = [float(sample[p]) for p in "xyz"]
            if (not last.get(key,-1) < t <= received or not all(map(math.isfinite,v))
                    or max(map(abs,v)) > 200):
                return []
            result.append((t,key,received,v))
            last[key] = t
    return sorted(result)


def prepare(clock, folder, meta, frames, times, cal, use_motion):
    status = usable_motion(meta,cal,frames,use_motion)
    imu = []
    angle = -1
    if status == "candidate":
        imu = readings(folder)
        if not imu or imu[-1][0] < frames[0]["captureNs"] or imu[0][0] > frames[-1]["captureNs"]:
            status = "missing_or_inconsistent_sensors"
            imu = []
        else:
            status = "realtime_experiment_unverified"
            angle = (meta["rotation"]-cal["orientation"]) % 360
    check(not frames or len(frames)==len(times), "复算样本数不符")
    stamps = []
    j = 0
    with clock.open("x",encoding="ascii",newline="") as fp:
        out = csv.writer(fp)
        for i,pts in enumerate(times):
            row = frames[i] if frames else {}
            t = row["captureNs"] if imu else (pts-times[0])*1000
            check(0 <= t <= 2**63-1, "无效重算时间")
            stamps.append(t)
            # Do not inject samples delivered after this source frame. A gap disables integration.
            while j < len(imu) and imu[j][0] <= min(t+45_000_000,row["receivedNs"]):
                ts, channel, received, xyz = imu[j]
                if received > row["receivedNs"]:
                    break
                out.writerow([channel,ts,*xyz])
                j += 1
            out.writerow(["F",t,*mapped_lens(cal,row,meta)])
    return status,angle,stamps


def validate_decoded(lines, times):
    # Read the timestamp after rotation, from the decoder that actually fed the JVM.
    sample = re.compile(rb"^\[Parsed_showinfo_\d+ @ [^\]]+\]\s+n:\s*(\d+)\s+pts:\s*(-?\d+)\s")
    index = 0
    for line in lines:
        match = sample.match(line)
        if match:
            n, pts = map(int,match.groups())
            check(n==index and index<len(times) and abs(pts-times[index])<=1, "复算实际解码时间错位")
            index += 1
    check(index==len(times), "缺少实际解码时间记录")


def hdr(meta):
    return meta.get("transfer") in ("arib-std-b67","smpte2084")


def decode(path, meta, args, audit, times, indices=None):
    flip = {0: "null",90:"transpose=clock",180:"hflip,vflip",270:"transpose=cclock"}[meta["rotation"]]
    if indices is not None:
        check(0<len(indices)<=1024 and all(type(i) is int and 0<=i<=10**9 for i in indices) and
              indices==sorted(set(indices)) and len(indices)==len(times), "标注帧筛选无效")
        flip = "select="+"+".join(f"eq(n\\,{i})" for i in indices)+","+flip
    if hdr(meta):
        # Fixed diagnostic display transform, not a measured scene calibration.
        flip += (",zscale=transfer=linear:npl=100,format=gbrpf32le,zscale=primaries=bt709,"
                 "tonemap=tonemap=mobius:desat=1.5,zscale=transfer=bt709:matrix=bt709:range=tv,format=yuv444p")
    command = ["ffmpeg","-nostdin","-hide_banner","-nostats","-v","info","-xerror","-copyts","-noautorotate","-protocol_whitelist","file",
               "-f","mov","-enable_drefs","0","-i",str(path),"-map","0:v:0","-an","-sn","-dn","-vf",
               flip+",settb=expr=1/1000000,showinfo=checksum=0","-enc_time_base:v","1:1000000",
               "-fps_mode","passthrough","-pix_fmt","rgb24","-f","rawvideo","pipe:1"]
    with audit.open("xb") as log, subprocess.Popen(command,stdout=subprocess.PIPE,stderr=log) as movie:
        try:
            with subprocess.Popen(args,stdin=movie.stdout,stdout=subprocess.PIPE) as replay:
                movie.stdout.close()
                try:
                    yield from replay.stdout
                    check(replay.wait()==0, "本地复算进程失败")
                finally:
                    if replay.poll() is None:
                        replay.terminate()
            check(movie.wait()==0, "原片解码失败")
        finally:
            if movie.poll() is None:
                movie.terminate()
    with audit.open("rb") as stream:
        validate_decoded(stream,times)


def table_profile(meta, default):
    spec = meta.get("table")
    if spec is None:
        return default
    check(spec.get("lengthMm")==2540 and spec.get("ballDiameterMm")==57.15 and
          spec.get("widthMm") in (1260,1270), "无法按已登记台型复算")
    return "HUACAI" if spec["widthMm"] == 1270 else "STUDY"

def circle_delta(old, new):
    """Compare mutual, unambiguous neighbours in recorded analysis pixels. This is not ground truth."""
    if not old or not new or old["rotation"] != new["rotation"]:
        return []
    sx,sy = old["width"]/new["width"],old["height"]/new["height"]
    before = [(x/16,y/16,r/16) for x,y,r,_ in old["circles16"]]
    after = [(x*sx/16,y*sy/16,r*sx/16) for x,y,r,_ in new["circles16"]]
    close = [(i,j,math.hypot(u-x,v-y)) for i,(x,y,r) in enumerate(before)
             for j,(u,v,s) in enumerate(after) if math.hypot(u-x,v-y) <= min(r,s)]
    return [d for i,j,d in close if sum(a==i or b==j for a,b,_ in close)==1]


def run(options, folder, meta, times, frames, ink):
    jar = options.jar.resolve(strict=True)
    check(jar.is_file() and folder.resolve() not in jar.parents, "重算只使用本机指定的可信工具")
    profile = table_profile(meta,options.profile)
    w,h,sw,sh = dimensions(meta)
    cal_path = folder/"calibration.json"
    cal = lib.strict_json(cal_path.read_bytes()) if cal_path.exists() else {}
    results = []
    deltas = []
    summary = {"toolSha256":lib.sha(jar),"profile":profile,"assumedTable":"table" not in meta,
               "refine":options.refine,"follow":options.follow,"numbers":options.numbers,
               "transfer":meta.get("transfer","unknown"),"toSdr":"mobius_bt709" if hdr(meta) else "none",
               "visualSize":[sw,sh],"aligned":0,"local":0,"gyroFrames":0,"gravityFrames":0,"lensFrames":0,
               "both":0,"newOnly":0,"recordedOnly":0,"neither":0}
    with tempfile.TemporaryDirectory() as work:
        clock = Path(work)/"times.csv"
        status,angle,stamps = prepare(clock,folder,meta,frames,times,cal,options.motion)
        summary["motion"] = status
        command = ["java","-Xmx1024m","-jar",str(jar),str(w),str(h),profile,str(meta["rotation"]),str(angle),
                   str(options.refine).lower(),str(options.numbers).lower(),str(options.follow).lower(),str(clock)]
        stream = decode(folder/"original.mp4",meta,command,Path(work)/"decoded.txt",times)
        with (Path(work)/"rerun.jsonl").open("x",encoding="utf-8") as log, closing(stream), \
                (Path(work)/"difference.csv").open("x",encoding="utf-8",newline="") as diff:
            out = csv.writer(diff)
            out.writerow(["sample","pts_us","source","recorded_draw","rerun_draw","recorded_circles",
                          "rerun_circles","unique_pairs","mean_delta_old_px","local","edges","gyro"])
            for i,line in enumerate(stream):
                item = lib.strict_json(line)
                check(i<len(stamps) and i==item["sample"] and stamps[i]==item["stamp"],"复算序列错配")
                item["ptsUs"] = times[i]
                old = ink[i][2][1] if ink[i][2] else None
                mark = item["mark"]
                if mark:
                    mark = lib.geometry(mark,meta)
                results.append([item["state"],item["local"],[max(1.2, max(sw,sh)/300),mark] if mark else None])
                summary["aligned"] += int(item["edges"]>0)
                summary["local"] += int(item["local"])
                for k in ("gyro","gravity","lens"):
                    summary[k+"Frames"] += int(item[k])
                summary[("both" if mark else "recordedOnly") if old else ("newOnly" if mark else "neither")] += 1
                offset = circle_delta(old,mark)
                deltas.extend(offset)
                source = frames[i].get("sourceId") if frames else None
                item["sourceId"] = source
                out.writerow([i,times[i],source,int(bool(old)),int(bool(mark)),
                              len(old["circles16"]) if old else 0, len(mark["circles16"]) if mark else 0,
                              len(offset),round(sum(offset)/len(offset),4) if offset else None,
                              int(item["local"]),item["edges"],int(item["gyro"])])
                log.write(json.dumps(item,ensure_ascii=False,separators=(",",":"))+"\n")
        check(len(times)==len(results), "解码与复算帧数不同")
        for name in ("rerun.jsonl","difference.csv"):
            with (Path(work)/name).open("rb") as inp, (folder/name).open("xb") as saved:
                shutil.copyfileobj(inp,saved)
    summary["matchedDifferenceOldPixels"] = lib.stats(deltas)
    return results, summary
