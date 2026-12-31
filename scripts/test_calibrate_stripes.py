"""Smoke test with generated images and lossless video, outside the repository."""
import argparse
import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from unittest import TestCase

import cv2
import numpy as np

import calibrate_stripes as calibration


def scene(offset):
    pixels = np.full((1280, 720, 3), (88, 140, 36), np.uint8)
    for i, margin in enumerate([14, 5, 3, 2]):
        x = 150 + i * 140
        y = 640 + offset
        cv2.circle(pixels, (x, y), 14, (36, 55, 250), -1)
        for dx in range(margin + 1, 15):
            for dy in range(-14, 15):
                if dx * dx + dy * dy <= 14 * 14:
                    pixels[y + dy, x + dx] = 255
    cv2.circle(pixels, (165, 365), 14, (10, 10, 10), -1)
    cv2.circle(pixels, (320, 365), 14, (240, 240, 240), -1)
    return pixels


def verify(cp, temp):
    check = TestCase()
    cli = [sys.executable, "-B", calibration.__file__]
    usage = subprocess.run([*cli, "fit", "--help"], check=True, capture_output=True, text=True)
    check.assertIn("23%)", usage.stdout)
    source = temp / "source"
    train, hold = source / "train" / "a", source / "holdout" / "b"
    for path in (train, hold):
        path.mkdir(parents=True)
    first = cv2.imencode(".png", scene(0))[1]
    first.tofile(train / "photo.png")
    video = cv2.VideoWriter(str(hold / "test.avi"), cv2.VideoWriter_fourcc(*"FFV1"), 30, (720, 1280))
    check.assertTrue(video.isOpened(), "OpenCV with FFV1 video writer is required for this test")
    try:
        for shift in (20, 40, 60):
            video.write(scene(shift))
    finally:
        video.release()
    work = temp / "work"
    subprocess.run([*cli, "sample", source, work, "--step", "2"], check=True)
    index = work / "frames.json"
    records = json.loads(index.read_text())
    check.assertEqual([r["index"] for r in records], [0, 0, 2])
    for item in records:
        item["corners"] = [45, 5, 675, 5, 675, 1275, 45, 1275]
    index.write_text(json.dumps(records), encoding="utf-8")
    subprocess.run([*cli, "prepare", work, "--cp", cp, "--profile", "STUDY"], check=True)
    predictions = json.loads((work / "predictions.json").read_text())
    # Labels depend only on the independently generated ball position.
    labels = work / "labels.csv"
    with labels.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["frame", "ball", "class"])
        for item in predictions["records"]:
            check.assertEqual(item["detected"], 6)
            check.assertEqual(len(item["balls"]), 4)
            for i, (x, _, _) in enumerate(item["balls"], 1):
                writer.writerow([item["frame"], i, "SOLID" if x < 380 else "STRIPE"])
    subprocess.run([*cli, "fit", work, "--cp", cp], check=True)
    report = json.loads((work / "report.json").read_text())
    check.assertEqual(report["holdout"]["error"], [.25, 0.])
    check.assertGreater(report["candidate"], 23)
    check.assertEqual((work / "stripe_calibration.txt").read_text(),
                      "cuecontour-stripe-v1 %d\n" % report["candidate"])
    print("Held-out wrong counts:", report["holdout"])
    # Negative controls. Training labels cannot rescue an independently worse result.
    with check.assertRaisesRegex(ValueError, "Both SOLID"):
        calibration.loss([("a", "T", "T" * 14)], 23)
    solid, stripe, edge = "S" * 14, "T" * 14, "T" * 7 + "S" * 7
    data = {"train": [("a", "S", edge), ("a", "T", stripe)],
            "holdout": [("b", "S", solid), ("b", "T", edge)]}
    veto = calibration.choose(data, 23)
    check.assertEqual(veto["candidate"], 24)
    check.assertFalse(veto["accepted"])
    data["holdout"] = [("b", "S", solid), ("b", "T", stripe)]
    check.assertFalse(calibration.choose(data, 23)["accepted"])
    data["holdout"] += [("b", "S", edge), ("b", "S", edge), ("c", "T", edge)]
    check.assertFalse(calibration.choose(data, 23)["accepted"])
    records[-1]["split"] = "train"
    index.write_text(json.dumps(records), encoding="utf-8")
    with check.assertRaisesRegex(ValueError, "overlapping"):
        calibration.measure(work, cp, "STUDY")
    first.tofile(hold / "copy.png")
    with check.assertRaisesRegex(ValueError, "Duplicate source"):
        calibration.sample(source, temp / "overlap", 2)
    print("Synthetic detector and rejection checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cp", required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        verify(args.cp, Path(directory))
