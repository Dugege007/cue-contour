"""One colour transform for offline display, replay and independently labelled crops."""
from dataclasses import dataclass
import subprocess

from capture_format import require

COLOR_FIELDS = {"transfer":"color_transfer", "primaries":"color_primaries",
                "matrix":"color_space", "range":"color_range", "pixelFormat":"pix_fmt"}


def metadata(stream):
    return {name:stream.get(key,"unknown") for name,key in COLOR_FIELDS.items()}


def hdr(meta):
    return meta.get("transfer") in ("arib-std-b67","smpte2084")


@dataclass(frozen=True)
class Conversion:
    name: str
    filters: str = ""
    transfer: str = "bt709"


def conversion(meta):
    """Never interpolate container values in a filter graph. Leave ordinary SDR alone."""
    transfer = meta.get("transfer")
    if hdr(meta):
        # HLG is scene-relative. 700 is a fixed development setting for this rendition,
        # not phone brightness, measured metadata or the SDR reference white.
        hlg = transfer == "arib-std-b67"
        npl = 700 if hlg else 100
        return Conversion("hlg_mobius_700_bt709_v1" if hlg else "pq_mobius_100_bt709_v1",
                          f"zscale=transfer=linear:npl={npl},format=gbrpf32le,zscale=primaries=bt709,"
                          "tonemap=tonemap=mobius:desat=1.5,"
                          "zscale=transfer=bt709:matrix=bt709:range=tv,format=yuv444p")
    if meta.get("primaries") == "smpte432" and transfer == "iec61966-2-1":
        # Display P3 still has a standard-range transfer. Map gamut in linear light only.
        return Conversion("display_p3_srgb_v1",
                          "zscale=transfer=linear,format=gbrpf32le,zscale=primaries=bt709,"
                          "zscale=transfer=iec61966-2-1:matrix=bt709:range=tv,format=yuv444p","iec61966-2-1")
    return Conversion("none")


def pixel_filters(meta):
    """Map the source to the upright RGB input, before any crop or resize."""
    plan = conversion(meta)
    turns = {0:"null",90:"transpose=clock",180:"hflip,vflip",270:"transpose=cclock"}
    require(type(meta.get("rotation")) is int and meta["rotation"] in turns, "轨道方向不受支持")
    return ([plan.filters] if plan.filters else []) + [turns[meta["rotation"]]]


def verify_proxy(meta, decoded, times, actual, plan):
    require(plan.filters and plan.name == conversion(meta).name, "校色方案不一致")
    for key in ("width","height","rotation","channels","sampleRate"):
        require(decoded[key] == meta[key],"校色副本尺寸、方向或声音不符")
    require(decoded["transfer"] == plan.transfer and decoded["primaries"] == decoded["matrix"] == "bt709"
            and decoded["range"] == "tv", "校色副本的色彩标记不符")
    require(times and len(actual)==len(times) and all(abs(a-b)<=12 for a,b in zip(actual,times)),
            "校色副本无法对应原片帧，停止叠加")


def render(source, destination, plan):
    """Write a separate SDR playback file. No decoding of its pixels for the detector."""
    require(plan.filters and not destination.exists(), "校色副本已存在或无需转换")
    command = ["ffmpeg","-nostdin","-v","error","-xerror","-n","-copyts","-noautorotate",
               "-protocol_whitelist","file","-f","mov","-enable_drefs","0","-i",str(source),
               "-map","0:v:0","-map","0:a:0?","-map_metadata","-1","-map_chapters","-1",
               "-vf",plan.filters+",format=yuv420p","-c:v","libx264","-threads:v","4","-crf","16",
               "-preset","veryfast","-bf","0","-color_primaries","bt709","-color_trc",plan.transfer,
               "-colorspace","bt709","-color_range","tv","-enc_time_base:v","1:1000000",
               "-fps_mode:v","passthrough","-video_track_timescale","1000000","-movie_timescale","1000000",
               "-avoid_negative_ts","disabled","-movflags","+faststart","-c:a","copy","-f","mp4",str(destination)]
    subprocess.run(command,check=True)
