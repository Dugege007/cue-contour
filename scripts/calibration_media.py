"""Read optional field-calibration inputs without dropping the phone's colour profile."""
import hashlib
import io
import json
import subprocess

import cv2
import numpy as np

from capture_color import conversion, metadata, pixel_filters
from capture_format import require

PHOTOS = {".png", ".jpg", ".jpeg", ".webp", ".heic", ".heif"}
DEMUX = {".mp4":"mov", ".mov":"mov", ".m4v":"mov", ".mkv":"matroska", ".webm":"matroska", ".avi":"avi"}


def still(path, details):
    try:
        from PIL import Image, ImageCms, ImageOps
    except ImportError as err:
        raise ValueError("校色读图需要 Pillow。复核旧结果可显式使用 --legacy-decode") from err
    if path.suffix.lower() in {".heic", ".heif"}:
        try:
            import pillow_heif
        except ImportError as err:
            raise ValueError("HEIC/HEIF 读图需要 pillow-heif") from err
        pillow_heif.register_heif_opener()
    with Image.open(path) as raw:
        icc = raw.info.get("icc_profile")
        details["sourceOrientation"] = raw.getexif().get(274,1)
        image = ImageOps.exif_transpose(raw)
        if icc:
            try:
                prof = ImageCms.ImageCmsProfile(io.BytesIO(icc))
                image = ImageCms.profileToProfile(image.convert("RGB") if image.mode == "RGBA" else image,
                                                  prof, ImageCms.createProfile("sRGB"), outputMode="RGB")
            except (ImageCms.PyCMSError, OSError, ValueError) as exc:
                raise ValueError(f"无法读取照片色彩配置 {path.name}") from exc
            details.update(transform="photo_icc_srgb_v1", iccSha256=hashlib.sha256(icc).hexdigest())
        else:
            # Do not label an unknown colour space as calibrated. HEIF can carry nclx instead of ICC.
            nclx = raw.info.get("nclx_profile") or {}
            require(nclx.get("color_primaries") in (None,1,2) and
                    nclx.get("transfer_characteristics") in (None,1,2,13),
                    f"照片有尚未处理的色彩标记，请使用已转 sRGB 的副本 {path.name}")
            image = image.convert("RGB")
            details.update(transform="photo_unprofiled_v1")
        return cv2.cvtColor(np.asarray(image),cv2.COLOR_RGB2BGR)


def profile(path, fmt):
    flags = ["-protocol_whitelist","file","-f",fmt]
    if fmt == "mov":
        flags += ["-enable_drefs","0"]
    src = flags + ["-i",str(path.resolve())]
    try:
        data = json.loads(subprocess.check_output(
            ["ffprobe","-v","error","-select_streams","V:0","-show_streams","-of","json",*src]))
    except FileNotFoundError as err:
        raise ValueError("视频校色抽帧需要 ffprobe 和 ffmpeg。仅复核旧结果时使用 --legacy-decode") from err
    require(len(data["streams"]) == 1, f"无法确定视频轨 {path.name}")
    stream = data["streams"][0]
    angle = next((float(v["rotation"]) for v in stream.get("side_data_list", []) if "rotation" in v),0)
    require(angle % 90 == 0, "不支持非直角旋转")
    meta = dict(width=stream["width"],height=stream["height"],rotation=int(-angle)%360,**metadata(stream))
    count = str(stream.get("nb_frames",""))
    return src,meta,int(count) if count.isdigit() and int(count) else None


def presentation_count(src):
    # A MOV sample table can include packets which never produce a displayed frame.
    # Recount only exceptional inputs, and do not accept a file with reported decoder errors.
    result = subprocess.run(["ffprobe","-v","error","-select_streams","V:0","-count_frames",
                             "-show_entries","stream=nb_read_frames","-of","json",*src],
                            check=True,capture_output=True)
    require(not result.stderr.strip(), "视频重查时发现损坏帧")
    count = json.loads(result.stdout)["streams"][0].get("nb_read_frames")
    require(str(count).isdigit(), "无法独立复核解码帧数")
    return int(count)


def video(path, step, details):
    require(type(step) is int and 1 <= step <= 10**9, "无效抽帧间隔")
    src,meta,expected = profile(path,DEMUX[path.suffix.lower()])
    details.update(meta,transform=conversion(meta).name)
    w,h = meta["width"],meta["height"]
    require(1 <= w <= 8192 and 1 <= h <= 8192 and w*h <= 8192*4320, "视频尺寸超出限制")
    if meta["rotation"] % 180:
        w,h = h,w
    # 'n' counts decoder output frames, independent of variable-rate presentation times.
    graph = [f"select=not(mod(n\\,{step}))", *pixel_filters(meta)]
    cmd = ["ffmpeg","-nostdin","-v","error","-xerror","-noautorotate",*src,"-map","0:V:0",
           "-an","-sn","-dn","-vf",",".join(graph),"-fps_mode","passthrough","-pix_fmt","rgb24",
           "-f","rawvideo","pipe:1"]
    size = w*h*3
    i = 0
    with subprocess.Popen(cmd,stdout=subprocess.PIPE) as movie:
        try:
            while True:
                pixels = movie.stdout.read(size)
                if not pixels:
                    break
                require(len(pixels) == size, f"视频帧不完整 {path.name}")
                image = np.frombuffer(pixels,np.uint8).reshape(h,w,3)
                yield i*step,cv2.cvtColor(image,cv2.COLOR_RGB2BGR)
                i += 1
            require(movie.wait() == 0 and i > 0, f"视频解码失败 {path.name}")
            if expected is not None and i != (expected+step-1)//step:
                actual = presentation_count(src)
                require(i == (actual+step-1)//step, f"抽帧数与实际解码帧数不符 {path.name}")
                details.update(declaredFrames=expected, decodedFrames=actual)
        finally:
            if movie.poll() is None:
                movie.kill()
                movie.wait()
