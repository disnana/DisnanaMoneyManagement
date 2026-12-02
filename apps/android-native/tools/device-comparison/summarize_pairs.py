"""Summarize matched Android benchmark samples without mixing runs or unmatched observations."""

import argparse
import csv
import json
import math
from pathlib import Path
from statistics import median


VARIANTS = ("expo", "native")
FRAME_STAGES = (
    "slow_frame_total_ms", "slow_frame_before_input_ms", "slow_frame_input_to_traversal_ms",
    "slow_frame_traversal_to_draw_ms", "slow_frame_draw_to_sync_ms", "slow_frame_after_sync_ms",
)


def rows(path):
    with path.open(encoding="utf-8", newline="") as file:
        return list(csv.DictReader(file))


def summarize(samples, field, divisor=1):
    groups = {variant: {} for variant in VARIANTS}
    for row in samples:
        variant = row["variant"]
        if variant not in groups:
            raise ValueError(f"Unknown benchmark variant {variant!r}")
        pair = int(row["pair"])
        values = groups[variant]
        if pair in values:
            raise ValueError(f"Duplicate {variant} observation for pair {pair}")
        raw = row.get(field)
        value = float(raw) / divisor if raw else None
        values[pair] = value if row["status"] == "ok" and value is not None and math.isfinite(value) else None
    matching = sorted(pair for pair, value in groups["expo"].items()
                      if value is not None and groups["native"].get(pair) is not None)
    result = {"pairs": matching}
    for variant, values in groups.items():
        observed = [values[pair] for pair in matching]
        result[variant] = {"median": median(observed), "min": min(observed), "max": max(observed)} if observed else None
    return result


def build_summary(evidence):
    manifest = json.loads((evidence / "manifest.json").read_text(encoding="utf-8"))
    launches = rows(evidence / "samples.csv")
    tabs = rows(evidence / "tabs.csv")
    launch_summary = {}
    for phase in ("cold", "same_process"):
        samples = [row for row in launches if row["phase"] == phase]
        launch_summary[phase] = {
            "first_draw_from_adb_marker_ms": summarize(samples, "content_first_frame_ms"),
            "first_draw_os_ms": summarize(samples, "content_os_displayed_ms"),
            "pss_mib": summarize(samples, "pss_kib", 1024),
            "rss_mib": summarize(samples, "rss_kib", 1024),
            "cpu_after_launch_percent": summarize(samples, "idle_cpu_percent"),
        }
    tab_summary = []
    for visit, source, target in sorted({(int(row["visit"]), row["from_tab"], row["to_tab"]) for row in tabs}):
        selection = [row for row in tabs if (int(row["visit"]), row["from_tab"], row["to_tab"]) == (visit, source, target)]
        tab_summary.append({
            "visit": visit, "from": source, "to": target,
            "frame_p95_ms": summarize(selection, "p95_ms"),
            "frame_count": summarize(selection, "frames"),
            "profiled_frame_count": summarize(selection, "sampled_frames"),
            "slowest_profiled_frame": {field: summarize(selection, field) for field in FRAME_STAGES},
        })
    return {
        "mode": manifest["mode"], "fixture": manifest["fixture"], "device": manifest["device"],
        "builds": {variant: manifest["apps"][variant]["build"] for variant in VARIANTS},
        "launch": launch_summary, "tabs": tab_summary,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path)
    args = parser.parse_args()
    print(json.dumps(build_summary(args.evidence), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
