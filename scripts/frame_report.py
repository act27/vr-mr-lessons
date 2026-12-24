"""离线分析单一时间线上的逐帧间隔。无第三方依赖，输入格式见 references/真机验收.md。"""

import argparse
import csv
import io
import json
import math
import sys
from collections import defaultdict
from pathlib import Path


REQUIRED = ("run", "phase", "frame", "target_hz", "interval_ms")
OPTIONAL = ("cpu_ms", "gpu_ms")


def number(raw, field, positive=False):
    value = float(raw)
    if not math.isfinite(value) or value < 0 or (positive and value == 0):
        raise ValueError(f"{field} 需要有限{'正数' if positive else '非负数'}")
    return value


def distribution(values):
    """Nearest rank, including ties. Empty channels are not zero-time samples."""
    if not values:
        return None
    data = sorted(values)
    n = len(data)
    result = {"n": n, "max_ms": data[-1]}
    for pct in (50, 95, 99):
        result[f"p{pct}_ms"] = data[(pct * n + 99) // 100 - 1]
    return result


class SegmentStats:
    def __init__(self, hz):
        self.hz = hz
        self.budget = 1000 / hz
        if not math.isfinite(self.budget):
            raise ValueError("target_hz 太小，周期超出范围")
        self.samples = defaultdict(list)
        self.over = self.streak = self.longest = self.segments = 0
        self.start = None

    def append(self, row, frame, continuous, tolerance):
        if not continuous:
            self.segments += 1
            self.streak = 0
        interval = number(row["interval_ms"], "interval_ms", positive=True)
        self.samples["interval_ms"].append(interval)
        for name in OPTIONAL:
            if row.get(name):
                self.samples[name].append(number(row[name], name))
        if interval > self.budget + tolerance:
            self.over += 1
            self.streak += 1
            if self.streak > self.longest:
                self.longest = self.streak
                self.start = frame - self.streak + 1
        else:
            self.streak = 0

    def report(self):
        n = len(self.samples["interval_ms"])
        return {
            "target_hz": self.hz,
            "budget_ms": self.budget,
            "segments": self.segments,
            "over_count": self.over,
            "over_pct": 100 * self.over / n,
            "longest_over": self.longest,
            "longest_start": self.start,
            "interval": distribution(self.samples["interval_ms"]),
            "cpu": distribution(self.samples["cpu_ms"]),
            "gpu": distribution(self.samples["gpu_ms"]),
        }


def analyze(stream, tolerance=0.0):
    tolerance = number(tolerance, "tolerance_ms")
    reader = csv.DictReader(stream, strict=True)
    fields = reader.fieldnames or []
    if len(set(fields)) != len(fields) or not set(REQUIRED).issubset(fields):
        raise ValueError("表头重复或缺少字段，必需 " + ",".join(REQUIRED))
    groups, previous = {}, {}
    missing = defaultdict(int)
    for raw in reader:
        try:
            if None in raw or None in raw.values():
                raise ValueError("列数与表头不一致")
            row = {k: v.strip() for k, v in raw.items()}
            run, phase = row["run"], row["phase"]
            if not run.isprintable() or not phase.isprintable() or not run or not phase:
                raise ValueError("run 和 phase 需要非空可打印代号")
            frame = int(row["frame"])
            if frame < 0:
                raise ValueError("frame 需要非负整数")
            hz = number(row["target_hz"], "target_hz", positive=True)
            key = run, phase, hz
            continuous = False
            if run in previous:
                last_frame, last_key = previous[run]
                if frame <= last_frame:
                    raise ValueError("同一次 run 的 frame 必须严格递增")
                missing[run] += frame - last_frame - 1
                continuous = frame == last_frame + 1 and key == last_key
            previous[run] = frame, key
            if key not in groups:
                groups[key] = SegmentStats(hz)
            groups[key].append(row, frame, continuous, tolerance)
        except (ValueError, OverflowError) as exc:
            raise ValueError(f"CSV 第 {reader.line_num} 行：{exc}") from exc
    if not groups:
        raise ValueError("没有逐帧数据")
    return {
        "tolerance_ms": tolerance,
        "missing_frame_ids_by_run": {run: missing[run] for run in previous},
        "groups": [
            {"run": run, "phase": phase, **stats.report()}
            for (run, phase, _), stats in groups.items()
        ],
    }


def demo():
    """相同分布，两个排列。仅为合成测试，不来自设备。"""
    content = io.StringIO()
    writer = csv.writer(content)
    writer.writerow(REQUIRED + OPTIONAL)
    for run in ("A", "B"):
        for i in range(1, 501):
            slow = 201 <= i <= 210 if run == "A" else i % 50 == 0
            writer.writerow([run, "combat", i, 90, 20 if slow else 11, 5, 14 if slow else 7])
    content.seek(0)
    return content


def table(result):
    print(f"逐帧间隔（ms），超预算容差 {result['tolerance_ms']:g} ms。不能推算实际合成掉帧。")
    print("run\tphase\t目标Hz\t预算\t样本\t分段\tp50\tp95\tp99\t最大\t超预算\t最长连续@起帧\tCPU p95(n)\tGPU p95(n)")
    for row in result["groups"]:
        dist = row["interval"]
        channels = [
            f"{ch['p95_ms']:.2f}({ch['n']})" if ch else "—"
            for ch in (row["cpu"], row["gpu"])
        ]
        start = row["longest_start"]
        print(row["run"], row["phase"], f"{row['target_hz']:g}", f"{row['budget_ms']:.3f}",
              dist["n"], row["segments"],
              *(f"{dist[k]:.2f}" for k in ("p50_ms", "p95_ms", "p99_ms", "max_ms")),
              f"{row['over_count']}({row['over_pct']:.2f}%)",
              f"{row['longest_over']}@{start}" if start is not None else "0",
              *channels, sep="\t")
    for run, count in result["missing_frame_ids_by_run"].items():
        if count:
            print(f"注意：{run} 内部缺 {count} 个帧号，未补值，连续统计已断开。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", nargs="?", type=Path, help="UTF-8 逐帧 CSV")
    parser.add_argument("--demo", action="store_true", help="用合成 A/B 序列演示")
    parser.add_argument("--json", action="store_true", help="输出 JSON")
    parser.add_argument("--tolerance-ms", default=0.0, type=float, help="超预算比较的容差，默认 0")
    args = parser.parse_args()
    if args.demo == bool(args.csv):
        parser.error("请提供 CSV 文件或单独使用 --demo")
    try:
        with (demo() if args.demo else args.csv.open(encoding="utf-8-sig", newline="")) as data:
            result = analyze(data, args.tolerance_ms)
        result["synthetic_demo"] = args.demo
        if args.json:
            print(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False))
        else:
            if args.demo:
                print("合成示例，非真机数据")
            table(result)
    except (OSError, ValueError, csv.Error) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    main()
