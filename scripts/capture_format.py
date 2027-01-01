"""Shared checks for the local inspector and the independent replay pipeline."""
import hashlib
import json
import math
import re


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


def sha(path):
    h = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def stats(numbers):
    if not numbers:
        return None
    values = sorted(numbers)
    return {"n": len(values), "median": values[len(values)//2],
            "p95": values[math.ceil(.95*len(values))-1], "max": values[-1]}



def geometry(view, meta):
    """Whitelist only numeric strokes and the fixed label vocabulary. Do not embed diagnostic data."""
    w,h,r = view["width"],view["height"],view["rotation"]
    require(type(r) is int and r in (0,90,180,270) and type(w) is type(h) is int and
            0 < max(w,h) <= 16384 and min(w,h)>0, "图元画幅无效")
    x, y = meta["width"],meta["height"]
    if r%180:
        x,y = y,x
    sx,sy = x/w,y/h
    require(abs(sx-sy)*min(w,h) <= max(sx,sy)+1e-6, "图元尺寸与底图比例不一致")

    def coords(a):
        return isinstance(a,list) and len(a)%2==0 and all(type(v) is int and -32768 <= v <= 131072 for v in a)

    lines,rack,balls = view["rails16"],view["rack16"],view["circles16"]
    require(isinstance(lines,list) and len(lines)<=4096 and all(
        coords(p) and 4 <= len(p) <= 8192 for p in lines), "线段无效")
    require(coords(rack) and len(rack)<=64, "球堆坐标无效")
    require(isinstance(balls,list) and len(balls)<=32 and all(
        coords(p) and len(p)==4 and p[2]>0 and p[3] in (0,1) for p in balls), "球弧无效")
    require(lines or rack or balls,"无图元的绘制记录")
    clean = {key:view[key] for key in ("width","height","rotation","rails16","rack16","circles16")}
    if "label" in view:
        label = view["label"]
        require(balls and label["style"]==1 and re.fullmatch(r"(读到|沿用|推断) ([1-9]|1[0-5]) 号",label["text"]) and
                label["inferred"] is label["text"].startswith("推断") and
                all(type(label[q]) in (float,int) for q in ("x","y","size")) and
                0 <= label["x"] <= w and 0 <= label["y"] <= h and 5 <= label["size"] <= 60,
                "号码标签或来源不合法")
        clean["label"] = {k:label[k] for k in ("style","text","inferred","x","y","size")}
    return clean
