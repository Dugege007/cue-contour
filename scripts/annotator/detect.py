"""Optional local circle suggestions on the selected upright image. Never infer a label."""
import cv2
import numpy as np


def circles(image, low=None, high=None):
    h, w = image.shape[:2]
    scale = min(1.0, 1280/max(h, w))
    q = cv2.resize(image, (round(w*scale), round(h*scale)), interpolation=cv2.INTER_AREA) if scale < 1 else image
    sh, sw = q.shape[:2]
    low = max(3, round((low or min(w, h)*.018) * scale/2))
    high = max(low+2, round((high or min(w, h)*.18) * scale/2))
    high = min(high, min(sw, sh)//2)
    if high < low:
        return []
    gray = cv2.GaussianBlur(cv2.cvtColor(q, cv2.COLOR_BGR2GRAY), (5, 5), 1.2)
    result = cv2.HoughCircles(gray, cv2.HOUGH_GRADIENT, dp=1.12, minDist=max(5, 2*low),
                              param1=80, param2=23, minRadius=low, maxRadius=high)
    if result is None:
        return []
    selected = []
    for x, y, r in result[0][:512]:
        if x >= sw or y >= sh or r > min(sw, sh)/2:
            continue
        if any(np.hypot(x-u, y-v) < max(r, t)*.92 for u, v, t in selected):
            continue
        selected.append((float(x), float(y), float(r)))
        if len(selected) >= 64:
            break
    return [dict(origin="本机找圆", version="hough-v1", circle=[x*w/sw, y*h/sh, min(r*w/sw, min(w, h)/2)])
            for x, y, r in selected]
