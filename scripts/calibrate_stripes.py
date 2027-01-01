"""Offline colour calibration against the Kotlin detector. See docs/CALIBRATION.md."""
import argparse
import csv
from collections import Counter, defaultdict
from fractions import Fraction
import hashlib
import json
from pathlib import Path
import re
import subprocess

import cv2
import numpy as np

import calibration_media as media


def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            checksum.update(block)
    return checksum.hexdigest()


def save_json(path, obj):
    with path.open("x", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)


def frames(path, step, details=None, legacy_decode=False):
    if step < 1:
        raise ValueError("Use a positive step")
    details = {} if details is None else details
    if not legacy_decode:
        if path.suffix.lower() in media.PHOTOS:
            yield 0, media.still(path,details)
        elif path.suffix.lower() in media.DEMUX:
            yield from media.video(path,step,details)
        else:
            raise ValueError(f"Unsupported input: {path.name}")
        return
    details["transform"] = "opencv_legacy"
    yield from legacy_frames(path,step)


def legacy_frames(path, step):
    if path.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp"):
        image = cv2.imdecode(np.fromfile(path, np.uint8), cv2.IMREAD_COLOR)
        if image is None:
            raise ValueError(f"Unreadable photo: {path.name}")
        yield 0, image
        return
    if path.suffix.lower() not in (".mp4", ".mov", ".mkv", ".avi", ".m4v", ".webm"):
        raise ValueError(f"Unsupported input: {path.name}")
    video = cv2.VideoCapture(str(path))
    try:
        i = 0
        while video.grab():
            if i % step == 0:
                ok, image = video.retrieve()
                if not ok:
                    raise ValueError(f"Undecodable frame {i}: {path.name}")
                yield i, image
            i += 1
        if not i:
            raise ValueError(f"Unreadable video: {path.name}")
    finally:
        video.release()


def sample(source, dest, step, legacy_decode=False):
    if step < 1 or source.resolve() in (dest.resolve(), *dest.resolve().parents):
        raise ValueError("Use a positive step and a new directory outside the input tree")
    dest.mkdir(parents=True, exist_ok=False)
    groups, sources, seen, records = {}, set(), {}, []
    for split in ("train", "holdout"):
        root = source / split
        for scene in sorted(root.iterdir()):
            key = scene.name.casefold()
            if not scene.is_dir() or not re.fullmatch(r"[a-z0-9_-]{1,48}", key) or key in groups:
                raise ValueError("Use distinct anonymous scene IDs across both sets")
            if not any(scene.iterdir()):
                raise ValueError(f"Empty scene: {key}")
            groups[key] = split
            for path in sorted(scene.iterdir()):
                sha = digest(path)
                if sha in sources:
                    raise ValueError("Duplicate source file")
                sources.add(sha)
                decode = {}
                for index, image in frames(path, step, decode, legacy_decode):
                    # Keep full frame geometry. Match the importer's power-of-two downsampling limit.
                    while max(image.shape[:2]) > 2560:
                        image = cv2.resize(image, None, fx=.5, fy=.5, interpolation=cv2.INTER_AREA)
                    ok, data = cv2.imencode(".png", image)
                    if not ok:
                        raise ValueError("PNG encoding failed")
                    fingerprint = hashlib.sha256(data).hexdigest()
                    if fingerprint in seen:
                        if seen[fingerprint] != key:
                            raise ValueError("Duplicate frame across scenes")
                        continue
                    seen[fingerprint] = key
                    name = f"{len(records):06}"
                    with (dest / f"{name}.png").open("xb") as f:
                        f.write(data)
                    records.append(dict(frame=name, split=split, scene=key, source=sha,
                                        index=index, sha256=fingerprint, decode=decode))
    if {item["split"] for item in records} != {"train", "holdout"}:
        raise ValueError("Both training and held-out frames are required")
    save_json(dest / "frames.json", records)
    print(f"Saved {len(records)} distinct frames from {len(sources)} sources")


def measure(folder, cp, profile):
    records = json.loads((folder / "frames.json").read_text(encoding="utf-8"))
    lines, scenes, sources, hashes = [], {}, {}, set()
    for i, item in enumerate(records):
        name, group, split = item["frame"], item["scene"], item["split"]
        if (name != f"{i:06}" or split not in ("train", "holdout") or
                scenes.setdefault(group.casefold(), split) != split or
                sources.setdefault(item["source"], group) != group or
                item["sha256"] in hashes or digest(folder / f"{name}.png") != item["sha256"]):
            raise ValueError("Changed or overlapping data")
        hashes.add(item["sha256"])
        xy = item.get("corners", [])
        if len(xy) not in (0, 8) or not all(np.isfinite(float(v)) for v in xy):
            raise ValueError(f"Use eight finite pixel coordinates for {name}")
        lines.append(" ".join([name] + [str(float(v)) for v in xy]))
        item["balls"] = []
    output = subprocess.run(["java", "-Xmx768m", "-cp", cp,
                             "io.github.dugege007.cuecontour.core.StripeStudy", str(folder), profile],
                            input="\n".join(lines) + "\n", text=True, stdout=subprocess.PIPE, check=True)
    header, *rows = output.stdout.splitlines()
    thresholds = list(map(int, header.split("\t")[1].split(",")))
    if thresholds != list(range(17, 31)):
        raise ValueError("Detector schema mismatch")
    for row in rows:
        name, status, *fields = row.split("\t")
        item = records[int(name)]
        if status == "ball":
            x, y, predictions = fields
            item["balls"].append([float(x), float(y), predictions])
        else:
            item["status"] = status
            item["detected"] = int(fields[0]) if fields else 0
    print("Frames:", dict(Counter(item["status"] for item in records)))
    return records


def prepare(folder, cp, profile):
    records = measure(folder, cp, profile)
    review = folder / "review"
    review.mkdir()
    with (folder / "labels.csv").open("x", encoding="utf-8", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["frame", "ball", "class"])
        for item in records:
            name = item["frame"]
            if not item["balls"]:
                continue
            image = cv2.imdecode(np.fromfile(folder / f"{name}.png", np.uint8), cv2.IMREAD_COLOR)
            for i, (x, y, _) in enumerate(item["balls"], 1):
                writer.writerow([name, i, ""])
                cv2.drawMarker(image, (round(x), round(y)), (255, 255, 0), cv2.MARKER_CROSS, 6)
                pos = (min(image.shape[1] - 28, round(x) + 5), max(18, round(y) - 6))
                for width, color in [(4, (0, 0, 0)), (1, (255, 255, 255))]:
                    cv2.putText(image, str(i), pos, cv2.FONT_HERSHEY_SIMPLEX, .55, color, width)
            ok, annotated = cv2.imencode(".png", image)
            if not ok:
                raise ValueError(f"Review encoding failed for frame {name}")
            annotated.tofile(review / f"{name}.png")
    save_json(folder / "predictions.json", {"profile": profile, "records": records})


def loss(samples, threshold):
    counts, wrong = Counter(), Counter()
    for scene, truth, predictions in samples:
        if truth == "IGNORE":
            continue
        counts[scene, truth] += 1
        if predictions[threshold - 17] != truth:
            wrong[scene, truth] += 1
    # Give both classes equal influence. Long videos cannot dominate a class across scenes.
    rates = defaultdict(list)
    for key in counts:
        rates[key[1]].append(Fraction(wrong[key], counts[key]))
    if set(rates) != {"S", "T"}:
        raise ValueError("Both SOLID and STRIPE labels are required in each split")
    error = sum(sum(values) / len(values) for values in rates.values()) / 2
    return error, {f"{g}/{k}": [wrong[g, k], n] for (g, k), n in sorted(counts.items())}


def choose(samples, baseline):
    # The held-out predictions only veto a single frozen choice, never select a runner-up.
    train = samples["train"]
    winner = min(range(17, 31), key=lambda p: (loss(train, p)[0], abs(baseline - p), p))
    result = {"candidate": winner, "baseline": baseline}
    for split in ("train", "holdout"):
        data = samples[split]
        base, before = loss(data, baseline)
        new, after = loss(data, winner)
        result[split] = dict(ignored=sum(row[1] == "IGNORE" for row in data),
                             before=before, after=after, error=[float(base), float(new)])
        if split == "holdout":
            result["accepted"] = new < base and all(after[k][0] <= before[k][0] for k in before)
    return result


def fit(folder, cp, current=None):
    if (folder / "report.json").exists() or (folder / "stripe_calibration.txt").exists():
        raise ValueError("Existing result. Keep this run and reserve new data for another test")
    existing = json.loads((folder / "predictions.json").read_text(encoding="utf-8"))
    records = measure(folder, cp, existing["profile"])
    if existing["records"] != records:
        raise ValueError("Changed scene, detector or predictions. Repeat review")
    samples = defaultdict(list)
    with (folder / "labels.csv").open(encoding="utf-8-sig", newline="") as f:
        labels = csv.reader(f)
        if next(labels, None) != ["frame", "ball", "class"]:
            raise ValueError("Invalid labels header")
        for item in records:
            for i, (_, _, predictions) in enumerate(item["balls"], 1):
                row = next(labels, [])
                if (len(row) != 3 or row[:2] != [item["frame"], str(i)] or
                        row[2] not in ("SOLID", "STRIPE", "IGNORE")):
                    raise ValueError(f"Check label for {item['frame']}, ball {i}")
                truth = {"SOLID": "S", "STRIPE": "T", "IGNORE": "IGNORE"}[row[2]]
                samples[item["split"]].append((item["scene"], truth, predictions))
        if next(labels, None) is not None:
            raise ValueError("Unexpected extra label")
    baseline = 23
    if current:
        match = re.fullmatch(r"cuecontour-stripe-v1 ([0-9]{2})\n?", current.read_text(encoding="ascii"))
        if not match or int(match[1]) not in range(17, 31):
            raise ValueError("Invalid comparison profile")
        baseline = int(match[1])
    result = choose(samples, baseline)
    winner = result["candidate"]
    result.update(labels_sha256=digest(folder / "labels.csv"),
                  predictions_sha256=digest(folder / "predictions.json"))
    save_json(folder / "report.json", result)
    if not result["accepted"]:
        raise ValueError("No safe held-out improvement. Keep the original profile")
    with (folder / "stripe_calibration.txt").open("x", encoding="ascii", newline="\n") as f:
        f.write(f"cuecontour-stripe-v1 {winner}\n")
    print(f"Candidate {winner}% saved for review. No application files were changed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    extract = actions.add_parser("sample")
    extract.add_argument("source", type=Path)
    extract.add_argument("dest", metavar="folder", type=Path)
    extract.add_argument("--step", type=int, default=30, help="every Nth video frame")
    extract.add_argument("--legacy-decode", action="store_true",
                         help="reproduce older OpenCV frames only (ignores HDR and embedded profiles)")
    for command in ("prepare", "fit"):
        cmd = actions.add_parser(command)
        cmd.add_argument("folder", type=Path)
        cmd.add_argument("--cp", required=True, help="JVM test classpath")
        if command == "prepare":
            cmd.add_argument("--profile", choices=["STUDY", "HUACAI"], default="STUDY")
        else:
            cmd.add_argument("--current", type=Path, help="deployed comparison profile (default 23%%)")
    args = vars(parser.parse_args())
    action = args.pop("action")
    try:
        {"sample": sample, "prepare": prepare, "fit": fit}[action](**args)
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
