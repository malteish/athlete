#!/usr/bin/env python3
"""Explains distance differences for a GPX track without revealing where it was recorded.

Usage: python3 scripts/gpx-distance-report.py track.gpx

Prints only totals and counts: no coordinates, no timestamps, no place names. Uses the standard library only.

Lines:
- every point: sum of the distances between consecutive points within each <trkseg>, the way most track
  viewers measure a track.
- segments joined: the same, plus the straight lines between the end of one <trkseg> and the start of the
  next (viewers that join segments).
- Athlete: what Athlete counts, i.e. distance grows only once the position has moved a minimum step from the
  last counted point, and nothing is counted between segments. Shown for several minimum steps; Athlete
  uses 5 m.
"""

import math
import sys
import xml.etree.ElementTree as ET
from datetime import datetime

EARTH_RADIUS_M = 6_371_008.8


def haversine(a, b):
    p1, p2 = math.radians(a[0]), math.radians(b[0])
    dp, dl = p2 - p1, math.radians(b[1] - a[1])
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(h)))


def parse_time(text):
    if text is None:
        return None
    return datetime.fromisoformat(text.strip().replace("Z", "+00:00")).timestamp()


def load(path):
    segments = []
    for seg in ET.parse(path).getroot().iter():
        if not seg.tag.endswith("trkseg"):
            continue
        points = []
        for pt in seg:
            if not pt.tag.endswith("trkpt"):
                continue
            t = next((c.text for c in pt if c.tag.endswith("time")), None)
            points.append((float(pt.get("lat")), float(pt.get("lon")), parse_time(t)))
        if points:
            segments.append(points)
    return segments


def every_point(seg):
    return sum(haversine(a, b) for a, b in zip(seg, seg[1:]))


def anchored(seg, min_step):
    total, anchor = 0.0, seg[0]
    for p in seg[1:]:
        moved = haversine(anchor, p)
        if moved >= min_step:
            total += moved
            anchor = p
    return total


def km(m):
    return f"{m / 1000:7.3f} km"


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    segments = load(sys.argv[1])
    if not segments:
        sys.exit("No track points found.")
    points = [p for s in segments for p in s]
    timed = all(p[2] is not None for p in points)

    within = sum(every_point(s) for s in segments)
    between = sum(haversine(a[-1], b[0]) for a, b in zip(segments, segments[1:]))

    print(f"Segments:            {len(segments)}")
    print(f"Points:              {len(points)}")
    sizes = sorted(len(s) for s in segments)
    print(f"Points per segment:  min {sizes[0]}, median {sizes[len(sizes) // 2]}, max {sizes[-1]}")
    print(f"Single-point segments (count nothing): {sum(1 for n in sizes if n == 1)}")
    print()
    print(f"Every point:         {km(within)}")
    print(f"Segments joined:     {km(within + between)}   (gaps between segments: {km(between)})")
    for step in (0, 2, 5, 10, 20):
        mark = "  <- Athlete" if step == 5 else ""
        print(f"Athlete, step {step:2d} m:  {km(sum(anchored(s, step) for s in segments))}{mark}")

    if timed:
        print()
        moving = sum(s[-1][2] - s[0][2] for s in segments)
        gaps = [b[0][2] - a[-1][2] for a, b in zip(segments, segments[1:])]
        print(f"Time inside segments: {moving / 60:6.1f} min")
        print(f"Time between segments: {sum(gaps) / 60:5.1f} min in {len(gaps)} gaps"
              + (f", longest {max(gaps):.0f} s" if gaps else ""))
        steps = [b[2] - a[2] for s in segments for a, b in zip(s, s[1:])]
        if steps:
            buckets = [("<= 1.5 s", -math.inf, 1.5), ("1.5-5 s", 1.5, 5), ("5-15 s", 5, 15), ("> 15 s", 15, math.inf)]
            print("Spacing of consecutive points: " + ", ".join(
                f"{name}: {sum(1 for d in steps if lo < d <= hi)}" for name, lo, hi in buckets))
        # Speed between consecutive points; a sawtooth of jitter shows up as many short, fast steps.
        speeds = sorted(haversine(a, b) / (b[2] - a[2]) for s in segments for a, b in zip(s, s[1:]) if b[2] > a[2])
        if speeds:
            q = lambda f: speeds[min(len(speeds) - 1, int(f * len(speeds)))]
            print(f"Point-to-point speed: median {q(0.5) * 3.6:.1f} km/h, 90 % {q(0.9) * 3.6:.1f} km/h, "
                  f"99 % {q(0.99) * 3.6:.1f} km/h")


if __name__ == "__main__":
    main()
