"""Non-destructive segmentation. Each source is partitioned into half-open sample ranges."""
import datetime as dt
import re
from copy import deepcopy

from capture_format import require
from .store import uid

FIELDS = ("venue", "table", "set", "game")


def local_zone():
    off = dt.datetime.now().astimezone().strftime("%z")
    return off[:3]+":"+off[3:]


def timezone(zone):
    require(isinstance(zone, str) and re.fullmatch(r"[+-](?:0\d|1[0-4]):[0-5]\d", zone), "时区应为 ±HH:MM")
    return dt.datetime.fromisoformat("2000-01-01T00:00:00"+zone).tzinfo


def moment(src, i, zone):
    raw = src.get("manualTime") or src.get("taken")
    if not raw:
        return None
    when = dt.datetime.fromisoformat(raw)
    if when.tzinfo is None:
        when = when.replace(tzinfo=timezone(src.get("zone", zone)))
    if not i:
        return when
    us = src["duration"] if i == src["count"] else src["timeline"][i]-src["timeline"][0]
    return when + dt.timedelta(microseconds=us)


def key_at(src, i, zone):
    at = moment(src, i, zone)
    return (at is None, at.timestamp() if at else 0, src["id"], i)


def label(value, fallback=""):
    require(isinstance(value, str) and len(value.strip()) <= 100, "名称最长 100 个字符")
    return value.strip() or fallback


def segment(src, start, end, scene, zone):
    first = moment(src, start, zone)
    last = moment(src, end, zone) if src["count"] > 1 else first
    return dict(source=src["id"], start=start, end=end, scene=scene,
                startPts=src["timeline"][start] if "timeline" in src else None,
                begin=first.isoformat() if first else None, finish=last.isoformat() if last else None)


def check(plan, sources):
    modes = {}
    for sid, src in sources.items():
        end = 0
        for part in sorted([p for p in plan["parts"] if p["source"] == sid], key=lambda p: p["start"]):
            require(part["scene"] in plan["groups"] and part["start"] == end < part["end"],
                    "分段存在重复、遗漏或未知场景")
            blind = bool(src.get("blind"))
            require(modes.setdefault(part["scene"], blind) == blind, "盲标素材请单独保留在独立场景")
            end = part["end"]
        require(end == src["count"], "分段没有覆盖全部帧")
    return plan


def organize(sources, old=None, minutes=None, zone=None):
    old = old or {}
    minutes = old.get("minutes", 30) if minutes is None else minutes
    require(type(minutes) is int and 1 <= minutes <= 1440, "间隔须为 1 至 1440 分钟")
    zone = zone or old.get("zone") or local_zone()
    timezone(zone)
    groups = {k: deepcopy(g) for k, g in old.get("groups", {}).items() if g.get("manual")}
    previous = {part["source"]: part["scene"] for part in old.get("parts", [])}
    parts = [segment(sources[p["source"]], p["start"], p["end"], p["scene"], zone)
             for p in old.get("parts", []) if p["scene"] in groups]
    fixed = {p["source"] for p in parts}
    pending = sorted((s for s in sources.values() if s["id"] not in fixed), key=lambda s:key_at(s, 0, zone))
    day = last = scene = None
    facts = {}
    counter = {}
    for src in pending:
        at = moment(src, 0, zone)
        date = at.date().isoformat() if at else None
        conflict = any(facts.get(k) and src.get(k) and facts[k] != src[k] for k in FIELDS)
        if (not scene or conflict or date != day or facts.get("blind") != bool(src.get("blind")) or
                (at and last and (at-last).total_seconds() >= minutes*60)):
            scene = previous.get(src["id"])
            if not scene or scene in groups:
                scene = uid()
            day = date
            counter[day] = counter.get(day, 0)+1
            default = f"时段 {counter[day]:02d}" if day else "时间待核"
            groups[scene] = dict(id=scene, name=src.get("table") or src.get("sceneName") or default, manual=False)
            last, facts = None, {}
        facts["blind"] = bool(src.get("blind"))
        facts.update({k: src[k] for k in FIELDS if src.get(k)})
        groups[scene].update(facts)
        parts.append(segment(src, 0, src["count"], scene, zone))
        if at:
            finish = moment(src, src["count"], zone) if src["count"] > 1 else at
            last = max(last, finish) if last else finish
    return check(dict(parts=parts, groups=groups, minutes=minutes, zone=zone), sources)


def find(plan, sid, sample):
    return next((p for p in plan["parts"] if p["source"] == sid and p["start"] <= sample < p["end"]), None)


def change(sources, old, action):
    plan = deepcopy(old)
    kind, zone = action["kind"], plan["zone"]
    parts, groups = plan["parts"], plan["groups"]
    if kind == "auto":
        return organize(sources, old, action["minutes"], action["zone"])
    if kind == "time":
        src = sources[action["source"]]
        stamp = action.get("at")
        if stamp:
            parsed = dt.datetime.fromisoformat(stamp)
            require(1900 <= parsed.year <= 2200, "拍摄日期超出范围")
            timezone(action["zone"])
            src.update(manualTime=parsed.isoformat(), zone=action["zone"])
        else:
            src.pop("manualTime", None)
            src.pop("zone", None)
        return organize(sources, old)
    if kind == "new":
        key = uid()
        groups[key] = dict(id=key, manual=True, name=label(action["name"], "新场景"))
        return plan
    current = action["scene"]
    require(current in groups, "所选场景已改变")
    groups[current]["manual"] = True
    if kind == "rename":
        g = groups[current]
        g["name"] = label(action["name"], g["name"])
        for k in FIELDS:
            if k in action:
                g[k] = label(action[k])
        return plan
    require(kind in ("split", "merge", "move"), "未知分段操作")
    target = action.get("target")
    if target:
        require(target in groups and target != current, "请选择另一个场景")
        groups[target]["manual"] = True
    else:
        require(kind != "merge", "合并需要目标场景")
        target = uid()
        groups[target] = dict(id=target, manual=True, name=label(action.get("name", ""), "新时段"))
    if kind == "merge":
        for p in parts:
            if p["scene"] == current:
                p["scene"] = target
        del groups[current]
        return check(plan, sources)
    start, sid = action["start"], action["source"]
    require(type(start) is int, "起始帧无效")
    origin = find(plan, sid, start)
    require(origin and origin["scene"] == current, "起始帧不在此时段")
    end = origin["end"] if kind == "split" else action["end"]
    require(type(end) is int and start < end <= origin["end"], "帧区间越过场景边界")
    src = sources[sid]
    if kind == "split":
        pivot = key_at(src, start, zone)
        earlier = start > origin["start"]
        for p in parts:
            if p is not origin and p["scene"] == current:
                if key_at(sources[p["source"]], p["start"], zone) >= pivot:
                    p["scene"] = target
                else:
                    earlier = True
        require(earlier, "这是时段的第一帧，可以改名或移到其他场景")
    parts.remove(origin)
    for a, b, group in ((origin["start"], start, current), (start, end, target), (end, origin["end"], current)):
        if a < b:
            parts.append(segment(src, a, b, group, zone))
    return check(plan, sources)
