"""Frame-accurate offline video access. Never derive a frame index from nominal fps."""
from collections import OrderedDict
import datetime as dt
import json
import re
import subprocess
import threading

import cv2
import numpy as np

from calibration_media import DEMUX, profile
from capture_color import conversion, pixel_filters
from capture_format import require


def read_index(path):
    src, meta, _ = profile(path, DEMUX[path.suffix.lower()])
    w, h = meta["width"], meta["height"]
    require(1 <= w <= 8192 and 1 <= h <= 8192 and w*h <= 8192*4320, "视频画幅超限")
    command = ["ffprobe", "-v", "error", "-select_streams", "V:0", "-show_frames",
               "-show_entries", "frame=best_effort_timestamp_time,width,height,duration_time:"
               "frame_side_data=:format_tags=creation_time,com.apple.quicktime.creationdate",
               "-of", "json", *src]
    result = subprocess.run(command, capture_output=True, check=True, timeout=900)
    require(not result.stderr.strip(), "视频解码检测到损坏帧")
    data = json.loads(result.stdout)
    times = []
    last = 0
    for frame in data["frames"]:
        require((frame["width"], frame["height"]) == (w, h), "视频中途切换画幅，请按原片分段核对")
        require("best_effort_timestamp_time" in frame, "缺少展示时刻，不能精确定位帧")
        pts = round(float(frame["best_effort_timestamp_time"]) * 1_000_000)
        require(not times or times[-1] < pts, "视频帧时刻重复或乱序")
        times.append(pts)
        last = max(0, round(float(frame.get("duration_time", 0))*1_000_000))
    require(times, "视频中无可读画面")
    tags = data.get("format", {}).get("tags", {})
    raw = tags.get("com.apple.quicktime.creationdate")
    at = {}
    if raw:
        try:
            when = dt.datetime.fromisoformat(raw.replace("Z", "+00:00"))
            at = dict(taken=when.isoformat(), timeFrom="视频拍摄时间", inferred=when.tzinfo is None)
        except ValueError:
            pass
    if not at and tags.get("creation_time"):
        # Generic container creation can also mean a later export. Require explicit verification.
        at["timeHint"] = tags["creation_time"]
    if meta["rotation"] % 180:
        w, h = h, w
    return dict(size=[w, h], timeline=times, count=len(times), duration=times[-1]-times[0]+last,
                info=dict(meta, transform=conversion(meta).name), pixels=None, **at)


def _read(source, path, frame, seek):
    meta = source["info"]
    pts = frame["pts"]
    fmt = DEMUX[path.suffix.lower()]
    flags = ["-protocol_whitelist", "file", "-f", fmt]
    if fmt == "mov":
        flags += ["-enable_drefs", "0"]
    if seek:
        flags += ["-seek_timestamp", "1", "-ss", f"{(pts-150000)/1000000:.6f}"]
    selector = f"gte(pts\\,{pts-2})" if seek else f"eq(n\\,{frame['sample']})"
    graph = ["settb=1/1000000", "select="+selector, "showinfo", *pixel_filters(meta)]
    cmd = ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "info", "-xerror", "-copyts",
           "-noautorotate", "-threads", "3", *flags, "-i", str(path), "-map", "0:V:0", "-an", "-sn", "-dn",
           "-vf", ",".join(graph), "-fps_mode", "passthrough", "-frames:v", "1", "-pix_fmt", "rgb24",
           "-f", "rawvideo", "pipe:1"]
    proc = subprocess.run(cmd, capture_output=True, timeout=240)
    actual = re.search(rb"showinfo[^\n]*?\bn:\s*0\s+pts:\s*(-?\d+)", proc.stderr)
    w, h = frame["size"]
    if proc.returncode or not actual or abs(int(actual[1])-pts) > 1 or len(proc.stdout) != w*h*3:
        return None
    pixels = np.frombuffer(proc.stdout, dtype=np.uint8).reshape(h, w, 3)
    return cv2.cvtColor(pixels, cv2.COLOR_RGB2BGR)


def decode(source, path, frame):
    require(source["timeline"][frame["sample"]] == frame["pts"], "原视频帧时刻不符")
    result = None
    if frame["pts"] > 200000:
        result = _read(source, path, frame, True)
    if result is None:
        result = _read(source, path, frame, False)
    require(result is not None, "无法核对解码帧和实际时刻，已停止套用球框")
    return result


class PixelCache:
    """Deduplicate concurrent decodes, bounded by uncompressed bytes rather than file count."""
    def __init__(self, limit=160*1024*1024):
        self.limit = limit
        self.guard = threading.Lock()
        self.locks = [threading.Lock() for _ in range(8)]
        self.cache = OrderedDict()
        self.size = 0

    def read(self, source, frame):
        from . import media
        path = media.verify_source(source)
        key = (source["digest"], frame["sample"], source["decoder"], source["info"]["transform"])
        with self.locks[hash(key) % len(self.locks)]:
            with self.guard:
                if key in self.cache:
                    self.cache.move_to_end(key)
                    return self.cache[key]
            if source["mode"] == "video":
                image = decode(source, path, frame)
            else:
                image = media.decode(source, frame)
            digest = media.pixel_hash(image)
            require(not frame.get("pixels") or frame["pixels"] == digest, "像素与原记录不符")
            value = (image, digest)
            with self.guard:
                self.cache[key] = value
                self.size += image.nbytes
                while self.size > self.limit:
                    self.size -= self.cache.popitem(last=False)[1][0].nbytes
            return value
