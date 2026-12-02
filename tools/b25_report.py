#!/usr/bin/env python3
"""Summarise a537 byte 25 per riding session from a REDLINE frame log.

Input: the app's diag/frames.log (lines like "MM-DD HH:MM:SS.mmm RX  a5 37 ...").
A new session starts after a gap of more than 120 s between RX a537 frames.
For each session it prints the first, quartile and last byte-25 values, the
odometer span and the top speed, so warm-up and cool-down are easy to see.

Usage: python3 tools/b25_report.py <frames.log> [--year 2026]
"""
import argparse
import re
from collections import Counter
from datetime import datetime

LINE = re.compile(r"(\d\d-\d\d \d\d:\d\d:\d\d\.\d+) RX\S*\s+(.*)")
GAP_S = 120


def frames(path, year):
    for line in open(path, errors="replace"):
        m = LINE.match(line)
        if not m:
            continue
        b = m.group(2).split()
        if len(b) < 30 or b[0].lower() != "a5" or b[1] != "37":
            continue
        raw = [int(x, 16) for x in b[:30]]
        ts = datetime.strptime(f"{year}-{m.group(1)}", "%Y-%m-%d %H:%M:%S.%f")
        speed = bytes(raw[2:5]).decode("ascii", "replace")
        odo = bytes(raw[5:11]).decode("ascii", "replace")
        yield ts, int(speed) if speed.isdigit() else None, odo, raw[25], raw[26], raw[27]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("log")
    ap.add_argument("--year", default=str(datetime.now().year))
    a = ap.parse_args()
    rows = list(frames(a.log, a.year))
    if not rows:
        print("no RX a537 frames found")
        return
    print(f"frames: {len(rows)}")
    print("bytes 26-27:", Counter((r[4], r[5]) for r in rows).most_common(3))
    print(f"byte 25 range: {min(r[3] for r in rows)}..{max(r[3] for r in rows)}")
    sessions, cur = [], [rows[0]]
    for prev, r in zip(rows, rows[1:]):
        if (r[0] - prev[0]).total_seconds() > GAP_S:
            sessions.append(cur)
            cur = []
        cur.append(r)
    sessions.append(cur)
    prev_end = None
    for s in sessions:
        v = [r[3] for r in s]
        q = lambda f: v[int(f * (len(v) - 1))]
        rest = f"{(s[0][0] - prev_end).total_seconds() / 60:.0f} min" if prev_end else "-"
        top = max((r[1] for r in s if r[1] is not None), default=None)
        print(f"{s[0][0]:%m-%d %H:%M} n={len(s):3d} rest_before={rest:>8} odo={s[0][2]}->{s[-1][2]} "
              f"top_kmh={top} b25 first={v[0]} q25={q(.25)} mid={q(.5)} q75={q(.75)} last={v[-1]}")
        prev_end = s[-1][0]


if __name__ == "__main__":
    main()
