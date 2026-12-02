"""Summarize valid frames from an Android dumpsys gfxinfo framestats capture."""

import argparse
import csv
import json
import math
from collections import Counter
from pathlib import Path
from statistics import median


PROFILE_MARKER = "---PROFILEDATA---"
TIMESTAMP_LIMIT = (1 << 63) - 1
REQUIRED_COLUMNS = ("Flags", "IntendedVsync", "FrameCompleted")


def summarize(capture: str) -> dict:
    windows = {}
    ignored = Counter()
    window = None
    columns = None
    reading = False
    for raw_line in capture.splitlines():
        line = raw_line.strip()
        if line.startswith("Window: "):
            window = line.removeprefix("Window: ").strip()
        elif line == PROFILE_MARKER:
            reading = not reading
            columns = None
        elif reading and line.startswith("Flags,"):
            header = next(csv.reader([line]))
            if not all(name in header for name in REQUIRED_COLUMNS):
                raise ValueError("A frame profile is missing required timestamps")
            columns = tuple(header.index(name) for name in REQUIRED_COLUMNS)
        elif reading and columns is not None and line.strip():
            if window is None:
                raise ValueError("A frame profile is missing its window name")
            valid = windows.setdefault(window, [])
            row = next(csv.reader([line]))
            if len(row) <= max(columns):
                raise ValueError(f"Incomplete frame row in {window}")
            flags, intended, completed = (int(row[index]) for index in columns)
            if flags == 0 and 0 < intended <= completed < TIMESTAMP_LIMIT:
                valid.append((completed - intended) / 1_000_000)
            else:
                ignored[window] += 1

    if reading:
        raise ValueError("A frame profile is missing its closing marker")
    return {
        name: {
            "valid_frames": len(durations),
            "ignored_frames": ignored[name],
            "median_ms": round(median(durations), 3) if durations else None,
            "p95_ms": round(sorted(durations)[math.ceil(len(durations) * 0.95) - 1], 3) if durations else None,
        }
        for name, durations in windows.items()
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", nargs="+", type=Path)
    args = parser.parse_args()
    result = {}
    for path in args.captures:
        summary = summarize(path.read_text(encoding="utf-8"))
        if not any(window["valid_frames"] for window in summary.values()):
            parser.error(f"{path} does not contain measured frames")
        result[str(path)] = summary
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
