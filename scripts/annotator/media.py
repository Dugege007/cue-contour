"""Only the launcher or native chooser may register files. Web clients use IDs."""
import datetime as dt
import hashlib
import math
import os
from pathlib import Path

import cv2
import numpy as np
from PIL import Image

from calibration_media import DEMUX, PHOTOS, still
from capture_format import require, sha


def number(n):
    return type(n) in (int, float) and math.isfinite(n)


def geometry(value, size):
    require(isinstance(value, list) and len(value) == 3 and all(map(number, value)), "圆心和半径必须是有效数字")
    x, y, r = value
    w, h = size
    require(0 <= x < w and 0 <= y < h, "圆心需要在图内")
    require(0.5 <= r <= min(w, h) / 2, "直径超出图像范围")
    return value


def bounds(circle, crop):
    if crop.get("rect"):
        return crop["rect"]
    x, y, radius = circle
    d = radius * crop.get("margin", 1.5)
    return [x - d, y - d, x + d, y + d]


def crop_window(circle, crop, size):
    w, h = size
    require(type(crop) is dict and set(crop) <= {"rect", "margin"}, "裁框格式无效")
    if "rect" in crop:
        r = crop["rect"]
        require(type(r) is list and len(r) == 4 and all(map(number, r)) and len(crop) == 1, "需要四条边")
        l, t, right, b = r
        require(-w <= l < right <= 2*w and -h <= t < b <= 2*h and right-l >= 1 and b-t >= 1,
                "裁框无效，请检查四条边")
    else:
        require(number(crop.get("margin", 1.5)) and 1 <= crop.get("margin", 1.5) <= 10, "留边倍率须在 1 到 10 之间")
    l, t, right, b = bounds(circle, crop)
    win = [max(0, math.floor(l)), max(0, math.floor(t)), min(w, math.ceil(right)), min(h, math.ceil(b))]
    require(win[0] < win[2] and win[1] < win[3], "裁框没有覆盖图像")
    return win


def stat_key(path):
    st = path.stat()
    return [st.st_size, st.st_mtime_ns, st.st_ctime_ns, st.st_ino]


def pixel_hash(image):
    return hashlib.sha256(np.ascontiguousarray(image)).hexdigest()


def photo_time(path):
    with Image.open(path) as photo:
        exif = photo.getexif()
        tags = exif.get_ifd(34665) if 34665 in exif else exif
        raw = tags.get(36867)
        offset = tags.get(36881)
    if not raw:
        return {}
    try:
        at = dt.datetime.strptime(str(raw).strip(), "%Y:%m:%d %H:%M:%S")
        if offset:
            at = dt.datetime.fromisoformat(at.isoformat() + str(offset).strip())
        return dict(taken=at.isoformat(), timeFrom="EXIF 拍摄时间", inferred=not bool(offset))
    except ValueError:
        return {"timeError": "拍摄时间格式无法核实"}


def read_photo(path):
    info = {}
    with Image.open(path) if path.suffix.lower() not in {".heic", ".heif"} else _heif(path) as raw:
        require(raw.width * raw.height <= 64000000 and min(raw.size) > 0, "照片过大或无效")
        require(raw.getexif().get(274, 1) in range(1, 9), "照片方向未知")
    image = still(path, info)
    return image, info


def _heif(path):
    try:
        import pillow_heif
    except ImportError as exc:
        raise ValueError("HEIC 照片需安装 pillow-heif") from exc
    pillow_heif.register_heif_opener()
    return Image.open(path)


def inspect_file(path, mode="photo"):
    path = Path(path).resolve(strict=True)
    require(path.is_file() and path.suffix.lower() in (PHOTOS | set(DEMUX)), "不支持的素材类型")
    before = stat_key(path)
    digest = sha(path)
    source = dict(id=digest[:24], name=path.name, digest=digest, mode=mode, path=os.fspath(path),
                  stat=before, count=1, decoder=1, timeFrom="时间待核", taken=None)
    if path.suffix.lower() in DEMUX:
        from .movie import read_index
        require(mode == "photo", "局部切图必须是图片")
        source.update(mode="video", **read_index(path))
    else:
        image, info = read_photo(path)
        source.update(size=list(image.shape[1::-1]), info=info, pixels=pixel_hash(image))
        if mode == "photo":
            source.update(photo_time(path))
    require(before == stat_key(path), "读取中原件发生变化，请重新选择")
    return source


def frame_id(source_id, sample):
    return f"{source_id}.{sample}"


def frame_info(source, sample=0):
    require(type(sample) is int and 0 <= sample < source["count"], "帧号超出范围")
    return dict(id=frame_id(source["id"], sample), source=source["id"], sample=sample,
                pts=source["timeline"][sample] if "timeline" in source else None,
                size=source["size"], pixels=source["pixels"])


def verify_source(source):
    path = Path(source["path"])
    require(path.is_file(), "原件缺失，请从原位置恢复，或重新选择相同原件")
    current = stat_key(path)
    if source["stat"] != current:
        require(sha(path) == source["digest"], "原件已被替换，拒绝沿用原标注")
    return path


def decode(source, frame):
    path = verify_source(source)
    image, info = read_photo(path)
    require(info == source["info"] and list(image.shape[1::-1]) == frame["size"], "原件画幅或色彩处理已变化")
    require(pixel_hash(image) == frame["pixels"], "解码像素已变化，请核对原件与解码版本")
    return image


def encoded(image, window=None, thumb=False):
    if window:
        x, y, r, b = window
        image = image[y:b, x:r]
    if thumb:
        scale = min(1, 220 / max(image.shape[:2]))
        if scale < 1:
            h, w = image.shape[:2]
            image = cv2.resize(image, (max(1, round(w*scale)), max(1, round(h*scale))),
                               interpolation=cv2.INTER_AREA)
    ok, buf = cv2.imencode(".png", image, [cv2.IMWRITE_PNG_COMPRESSION, 1])
    require(ok, "无法生成预览")
    return buf.tobytes()
