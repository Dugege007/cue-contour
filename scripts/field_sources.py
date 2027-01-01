"""Match replay sample numbers and phone draw submissions to a frozen pixel grid."""
import csv
import math
from pathlib import Path
import tempfile
from contextlib import closing

from capture_color import conversion
from capture_format import require, strict_json
from rerun_capture import decode, dimensions
from review_capture import stream_info
from field_plan import integer, read

MODES = "ABCD"


def rows(path):
    with path.open("rb") as stream:
        for line in stream:
            yield strict_json(line)


def graphics(view, size, rotation, replay=None):
    """Rotate the actual submitted strokes into the upright movie (rotation can change mid-clip)."""
    if not view:
        return {"dots": [],"rails": [],"local": False,"edges": 0}
    diff = (rotation-view["rotation"])%360
    w,h = size
    require(diff in (0,90,180,270),"画面方向未知")

    def pixel(x,y):
        u,v = x/view["width"],y/view["height"]
        for _ in range(diff//90):
            u,v = 1-v,u
        return u*w,v*h

    def pt(x,y):
        return pixel(x/16,y/16)

    rails, dots = [],[]
    for line in view["rails16"]:
        vertices = [pt(x,y) for x,y in zip(line[::2],line[1::2])]
        rails.extend(zip(vertices,vertices[1:]))
    details = view.get("balls")
    if details is not None:
        require(len(details)==len(view["circles16"]), "手机球弧与明细数量不符")
    ids = view.get("identities",{}).get("rows",[])
    by_track = {item["track"]: item for item in ids}
    require(len(ids)==len(by_track), "同一个跟踪对象有两份号码记录")
    label = view.get("labelTrack")
    for i,(u,v,r,_) in enumerate(view["circles16"]):
        x,y = pt(u,v)
        radius = r/16*(w if diff%180==0 else h)/view["width"]
        dot = {"x":x,"y":y,"radius":radius}
        if details:
            item = details[i]
            key = item.get("track")
            dot.update(track=key,xMm=item["xMm"],yMm=item["yMm"])
            if key in by_track:
                dot["status"] = by_track[key]
            if label is not None and key == label:
                require("label" in view and key in by_track,"实际标签缺对应对象")
                value = int(view["label"]["text"].split()[1])
                require(value==by_track[key]["number"] and by_track[key]["state"] in ("CONFIRMED","INFERRED"),
                        "手机实际标签与该球身份不一致")
                dot["focus"] = value
        dots.append(dot)
    if label is not None:
        require(sum("focus" in d for d in dots)==1, "现场标签无唯一目标")
    if replay:
        # Carry identity evidence only to the exact circle it came from. A baseline without tracks still has dots.
        assigned = set()
        for item in replay["subjects"]:
            matches = [j for j,d in enumerate(dots) if abs(d["x"]-item["x"])<=.04 and
                       abs(d["y"]-item["y"])<=.04 and abs(d["radius"]-item["radius"])<=.04]
            require(len(matches)==1 and matches[0] not in assigned and integer(item["track"],1,2**63-1),
                    "复算明细无法对应唯一球弧")
            assigned.add(matches[0])
            dots[matches[0]].update(item)
    status = replay or view
    return {"dots":dots,"rails":rails,"local":status.get("local",False),"edges":status.get("edges",0),
            "noLabelId":"label" in view and label is None}


def replay_frames(folder, take):
    folder = Path(folder)
    report = read(folder.parent.parent/"report.json")
    info = next(item for item in report["clips"] if item["clipId"]==folder.name)
    wanted = {pt["sample"] for pt in take["points"]}
    selection, times = {}, []
    for i,row in enumerate(rows(folder/"rerun.jsonl")):
        require(integer(row["sample"],i,i) and integer(row["ptsUs"],0 if i==0 else times[-1]+1,2**63-1),
                "复算视频时刻乱序或重复")
        times.append(row["ptsUs"])
        if i in wanted:
            mark = row["mark"]
            require(mark or not row["subjects"],"无画面却有号码")
            if mark:
                require([mark["width"],mark["height"]]==take["size"],"复算坐标画幅变化")
            selection[i] = graphics(mark,take["size"],mark["rotation"] if mark else 0,row)
    require(len(times)==info["samples"] and selection.keys()==wanted, "漏掉检查时刻")
    return times,selection,info


def submissions(folder,take,times):
    """Only submitted phone graphics can enter this branch. Ignore unpublished analyses."""
    folder = Path(folder)
    manifest = folder/"manifest.json"
    meta = read(manifest) if manifest.exists() else None
    if not meta or meta.get("rawOnly"):
        return None
    wanted = {pt["sample"] for pt in take["points"]}
    refs, delays, result = {},[],{}
    with (folder/"timeline.csv").open(encoding="utf-8",newline="") as stream:
        count = 0
        for count,row in enumerate(csv.DictReader(stream),1):
            i = count-1
            require(i<len(times) and int(row["sample"])==i and int(row["pts_us"])==times[i], "现场与复算时刻不同")
            if row["draw_delay_ms"]:
                delay = float(row["draw_delay_ms"])
                require(math.isfinite(delay),"提交时间无效")
                delays.append(delay)
            if i in wanted:
                if row["draw"]=="1":
                    refs[int(row["source"])] = i
                else:
                    result[i] = graphics(None,take["size"],0)
    require(count==len(times),"现场与复算样本数不同")
    for view in rows(folder/"ar.jsonl"):
        if view["sourceId"] in refs:
            i = refs.pop(view["sourceId"])
            result[i] = graphics(view,take["size"],meta["rotation"])
    require(not refs and result.keys()==wanted, "提交图元不完整")
    return result,delays



def manual_patches(folder, take, times, jar, settings):
    """A second, isolated pass at the manually labelled times; no tracker, inferred labels or donors."""
    jar = jar.resolve(strict=True)
    require(jar.is_file() and folder.resolve() not in jar.parents,"必须使用本机自建的测量工具")
    video = folder/"original.mp4"
    meta = stream_info(video)
    require(settings.get("transfer") == meta.get("transfer") and
            settings.get("toSdr") == conversion(meta).name, "取色与冻结时使用的转换不同，请用同一转换重新生成开发组")
    w,h,sw,sh = dimensions(meta)
    require([sw,sh]==take["size"],"原片与标注画幅不同")
    points = [p for p in take["points"] if p["balls"]]
    if not points:
        return
    with tempfile.TemporaryDirectory() as temp:
        specs = Path(temp)/"regions.tsv"
        indices = [p["sample"] for p in points]
        with specs.open("x",encoding="ascii") as dest:
            for pt in points:
                fields = [pt["sample"]]
                for item in pt["balls"]:
                    fields.extend([item["x"]*w/sw,item["y"]*h/sh,item["r"]*w/sw])
                dest.write("\t".join(map(str,fields))+"\n")
        args = ["java","-Xmx1024m","-cp",str(jar),"io.github.dugege007.cuecontour.core.ReplayPatches",
                str(w),str(h),str(specs)]
        pipe = decode(video,meta,args,Path(temp)/"selected.txt",[times[i] for i in indices],indices)
        with closing(pipe):
            count = 0
            for count,line in enumerate(pipe,1):
                point = points[count-1]
                record = strict_json(line)
                require(record["sample"]==point["sample"] and len(record["patches"])==len(point["balls"]),
                        "取样位置或返回数量不一致")
                yield point,record["patches"]
            require(count==len(points),"手标取样数量不符")
