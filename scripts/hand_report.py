"""只读 HandTrace 计时数据。每个文件限单手、单阶段、单会话。"""

import argparse
import csv
import io
import json
import math
import sys
from pathlib import Path

COLUMNS = "time_ns,event,seq,root_ok,tips_ok,ready,wrote,visible,step_mm".split(",")
REPEATS = ["palm_same", "index_same", "middle_same"]
PATH = ["processed_seq", "display_seq", "display_mode"]
MODES = ("HIDDEN", "FADE", "HOLD", "FOLLOW", "PREDICT", "CATCH_UP")


def stats(numbers):
    if not numbers:
        return None
    data = sorted(numbers)
    n = len(data)
    return {"n": n, "p50": data[(n-1)//2], "p95": data[(95*n+99)//100-1], "max": data[-1]}


def intervals(times):
    delta = [b-a for a, b in zip(times, times[1:])]
    span = times[-1] - times[0] if times else 0
    return {"count": len(times), "mean_hz": len(delta)*1000/span if span else None,
            "interval_ms": stats(delta)}


def read(stream):
    reader = csv.DictReader(stream, strict=True)
    if reader.fieldnames not in (COLUMNS, COLUMNS + REPEATS, COLUMNS + PATH, COLUMNS + REPEATS + PATH):
        raise ValueError("需要 HandTrace 原始列名与顺序")
    events = []
    for row in reader:
        try:
            if None in row or None in row.values():
                raise ValueError("列数不一致")
            t, kind, seq = int(row["time_ns"]), row["event"], int(row["seq"])
            if t < 0 or seq < -1 or (kind == "sample" and seq < 0):
                raise ValueError("时间或序号无效")
            if kind not in ("sample", "frame", "press", "release", "cancel"):
                raise ValueError("事件类型无效")
            used = {"sample": COLUMNS[3:6], "frame": COLUMNS[6:8]}.get(kind, ())
            if any(row[c] not in (("0", "1") if c in used else ("",)) for c in COLUMNS[3:8]):
                raise ValueError("事件字段缺失或无效")
            allowed = ("", "0", "1") if kind == "sample" else ("",)
            if any(row.get(c, "") not in allowed for c in REPEATS):
                raise ValueError("位置重复标记无效")
            if PATH[0] in row:
                if kind == "frame":
                    if any(int(row[c]) < -1 for c in PATH[:2]) or row[PATH[-1]] not in MODES:
                        raise ValueError("掌根路径字段无效")
                elif any(row[c] for c in PATH):
                    raise ValueError("仅应用帧可带掌根路径")
            if row["step_mm"]:
                value = float(row["step_mm"])
                if kind != "frame" or row["visible"] != "1" or value < 0 or not math.isfinite(value):
                    raise ValueError("仅可见帧允许非负有限步幅")
            events.append((t, kind, seq, row))
        except ValueError as exc:
            raise ValueError(f"第 {reader.line_num} 行：{exc}") from exc
    # Producer and scene thread may append in a different order within one tick.
    events.sort(key=lambda e: (e[0], e[1] != "sample"))
    return events


def longest_gap(times, start, end):
    # Include silence at both ends, especially loss with no recovery.
    points = [start, *(t for t in times if start < t < end), end]
    return max(b - a for a, b in zip(points, points[1:]))


def position_stats(events, column, used_at_peak):
    """Exact equality between adjacent deliveries. Never an estimate of camera Hz."""
    compared = same = 0
    first = previous = previous_seq = end = None
    longest = 0
    at_peak = None
    for ns, kind, seq, row in events:
        if kind != "sample":
            continue
        value = row[column]
        if value and (previous is None or seq != previous_seq + 1):
            raise ValueError("位置对照缺少相邻的上一包")
        if value:
            compared += 1
        if seq == used_at_peak and value:
            at_peak = {"same": value == "1",
                       "prior_repeat_ms": (previous - first) / 1e6 if first is not None else 0}
        if value == "1":
            same += 1
            if first is None:
                first = previous
            if end is None or ns-first > longest:
                longest, end = ns-first, ns
        else:
            first = None
        previous, previous_seq = ns, seq
    return {"compared": compared, "same": same, "longest_ms": longest / 1e6 if compared else None,
            "end_ms": end / 1e6 if end is not None else None, "peak_source": at_peak}


def frame_path(row, seq, seen, t, last):
    """Read the visual target's lineage. Host writes and visibility are independent."""
    if "display_mode" not in row:
        return None
    processed, display = int(row["processed_seq"]), int(row["display_seq"])
    mode = row["display_mode"]
    if mode not in MODES or (display == -1) != (mode == "HIDDEN"):
        raise ValueError("掌根显示路径与显示来源不一致")
    if (processed >= 0 and seq > processed) or display > seq:
        raise ValueError("取出、接受与显示的来源顺序无效")
    if mode in {"FOLLOW", "PREDICT", "CATCH_UP"} and seq != display:
        raise ValueError("跟随、预测或追赶的目标必须来自最后接受的掌根")
    result = {"display_mode": mode}
    for key, source in (("processed", processed), ("accepted", seq), ("display", display)):
        if source != -1:
            if source not in seen or source < last.get(key, -1):
                raise ValueError("掌根引用了未交付或倒序的序号")
            last[key] = source
        result[key + "_seq"] = source if source >= 0 else None
        result[key + "_age_ms"] = t - seen[source] if source >= 0 else None
    return result


def analyze(stream):
    seen, frames, writes, ages, first_use, steps = {}, [], [], [], [], []
    good_roots, good_tips = [], []
    used = set()
    edges = {"press": 0, "release": 0, "cancel": 0}
    roots, tips, ready, backlog, no_source, repeated, hidden = 0, 0, 0, 0, 0, 0, 0
    skipped_run = max_skipped = 0
    peak = None
    previous_write_counts = None
    previous_frame_count = 0
    previous = newest = -1
    last_visible = False
    events = read(stream)
    last_path = {}
    sources = {"processed": [], "accepted": [], "display": []}
    modes = dict.fromkeys(MODES, 0)
    for ns, kind, seq, row in events:
        t = ns / 1e6
        if kind == "sample":
            if seq <= newest:
                raise ValueError("交付序号重复或倒序，请检查多线程发布与会话边界")
            seen[seq] = t
            newest = seq
            if row["root_ok"] == "1":
                good_roots.append(t)
            if row["tips_ok"] == "1":
                good_tips.append(t)
            roots += row["root_ok"] == "1"
            tips += row["tips_ok"] == "1"
            ready += row["ready"] == "1"
        elif kind == "frame":
            frames.append(t)
            path = frame_path(row, seq, seen, t, last_path)
            if path is not None:
                modes[path["display_mode"]] += 1
                for source, values in sources.items():
                    age = path[source + "_age_ms"]
                    if age is not None:
                        values.append(age)
            visible = row["visible"] == "1"
            hidden += not visible
            if row["step_mm"] and last_visible:
                step = float(row["step_mm"])
                steps.append(step)
                # Keep the first tied maximum. Snapshot before this frame updates
                # the write counters so the preceding stall cannot disappear.
                if peak is None or step > peak["step_mm"]:
                    counts = None
                    if previous_write_counts is not None:
                        counts = dict(zip(("sample", "root_ok", "tips_ok", "ready"),
                                          (n - last for n, last in zip(
                                              (len(seen), roots, tips, ready), previous_write_counts))))
                    peak = {
                        "at_ms": t, "step_mm": step, "frame_interval_ms": t - frames[-2],
                        "used_seq": seq if seq >= 0 else None,
                        "palm_path": path,
                        "write_interval_ms": t - writes[-1] if writes else None,
                        "preceding_unwritten_frames": skipped_run, "wrote": row["wrote"] == "1",
                        "deliveries_since_frame": len(seen) - previous_frame_count,
                        "since_previous_write": counts,
                        "used_age_ms": t - seen[seq] if seq in seen else None,
                        "same_delivery": seq == previous if seq >= 0 and previous >= 0 else None,
                    }
            last_visible = visible
            previous_frame_count = len(seen)
            if row["wrote"] == "1":
                writes.append(t)
                previous_write_counts = (len(seen), roots, tips, ready)
                skipped_run = 0
            else:
                skipped_run += 1
                max_skipped = max(max_skipped, skipped_run)
            if seq == -1:
                no_source += 1
            else:
                if seq not in seen:
                    raise ValueError("场景使用了未交付的序号，请检查时钟、缺行或不同会话")
                age = t - seen[seq]
                ages.append(age)
                if seq not in used:
                    first_use.append(age)
                used.add(seq)
                backlog += seq != newest
                repeated += seq == previous
            previous = seq
        else:
            if seq not in seen and not (kind == "cancel" and seq == -1):
                raise ValueError("手势边沿引用了未交付的序号")
            edges[kind] += 1
    if not frames:
        raise ValueError("缺少应用帧，请按帧记录，包括未写骨架的帧")
    return {
        "deliveries": intervals(list(seen.values())),
        "frames": intervals(frames),
        "writes": intervals(writes),
        "gaps_ms_in_frame_window": {
            name: longest_gap(times, frames[0], frames[-1])
            for name, times in (("sample", seen.values()), ("root", good_roots),
                                ("tips", good_tips), ("write", writes))
        },
        "root_ok": roots, "tips_ok": tips, "ready": ready,
        "distinct_used": len(used), "same_id_again": repeated,
        "no_source": no_source, "older_than_latest": backlog,
        "first_use_ms": stats(first_use), "age_ms": stats(ages),
        "longest_without_write_frames": max_skipped, "hidden_frames": hidden,
        "visible_step_mm": stats(steps),
        "max_step_at_ms": peak["at_ms"] if peak is not None else None,
        "max_step_context": peak,
        "palm_path": {
            "modes": modes,
            **{k + "_age_ms": stats(times) for k, times in sources.items()},
        } if PATH[0] in events[0][3] else None,
        "position_repeats": {
            col: position_stats(events, col, (
                peak["palm_path"]["display_seq"] if peak["palm_path"] else peak["used_seq"]
            ) if peak else None) for col in REPEATS
        } if REPEATS[0] in events[0][3] else None,
        "edges": edges,
    }


def demo():
    data = io.StringIO()
    writer = csv.writer(data)
    writer.writerow(COLUMNS)
    for i in range(91):
        t = round(i * 1e9 / 90)
        seq = i // 3
        if i % 3 == 0:
            ok = int(not 10 <= seq <= 12)
            writer.writerow([t, "sample", seq, 1, ok, ok, "", "", ""])
        wrote = int(not 30 <= i <= 38)
        step = "" if i == 0 else 50 if i == 39 else 5 if wrote else 0
        writer.writerow([t, "frame", seq, "", "", "", wrote, 1, step])
    data.seek(0)
    return data


def summary(result):
    def fmt(x):
        return "未知" if x is None else f"{x:.2f}"

    def describe(dist):
        if not dist:
            return "无样本"
        return " / ".join(fmt(dist[k]) for k in ("p50", "p95", "max")) + f"（n={dist['n']}）"

    print("间隔和年龄单位为 ms，按 p50 / p95 / 最大值排列。交付不等于相机采样。")
    for label, name in (("交付", "deliveries"), ("应用帧", "frames"), ("骨架写入", "writes")):
        s = result[name]
        print(f"{label} {s['count']} 次，首末事件间 {fmt(s['mean_hz'])} Hz，间隔 {describe(s['interval_ms'])}")
    print("应用帧窗口内最长间隔（含首尾，ms）",
          {k: fmt(v) for k, v in result["gaps_ms_in_frame_window"].items()})
    print("掌根可用 / 任务指尖可用 / 系统捏合就绪",
          result["root_ok"], result["tips_ok"], result["ready"])
    print("记录来源数 / 连续沿用 / 无来源 / 早于最新",
          result["distinct_used"], result["same_id_again"], result["no_source"], result["older_than_latest"])
    print("来源首次记录年龄", describe(result["first_use_ms"]))
    path = result["palm_path"]
    if path is None:
        print("逐帧来源年龄（旧格式，无法区分取出、接受和显示）", describe(result["age_ms"]))
    else:
        for label, key in (("取出", "processed"), ("接受", "accepted"), ("显示目标", "display")):
            print(label + "来源年龄", describe(path[key + "_age_ms"]))
        print("掌根显示路径帧数", path["modes"])
    print("最长连续未写帧数 / 隐藏帧数", result["longest_without_write_frames"], result["hidden_frames"])
    print("连续可见帧的步幅 mm", describe(result["visible_step_mm"]), "最大值所在 ms", fmt(result["max_step_at_ms"]))
    p = result["max_step_context"]
    if p is not None:
        print("最大步幅所在帧距上帧 / 上次写入 / 记录来源（ms）",
              fmt(p["frame_interval_ms"]), fmt(p["write_interval_ms"]), fmt(p["used_age_ms"]))
        print("此前连续未写帧数 / 距上帧交付数 / 本帧写入",
              p["preceding_unwritten_frames"], p["deliveries_since_frame"], "是" if p["wrote"] else "否")
        if p["palm_path"]:
            state = p["palm_path"]
            print("掌根显示路径", state["display_mode"], "取出 / 接受 / 显示目标来源年龄（ms）",
                  *(fmt(state[k + "_age_ms"]) for k in ("processed", "accepted", "display")))
        counts = p["since_previous_write"]
        if counts is not None:
            print("上次写入后至该帧的交付 / 掌根可用 / 指尖可用 / 系统就绪",
                  counts["sample"], counts["root_ok"], counts["tips_ok"], counts["ready"])
    if result["position_repeats"] is not None:
        print("相邻交付位置完全相同，仅作线索。静止或量化也会重复。")
        for label, key in zip(("掌根", "食指尖", "中指尖"), REPEATS):
            r = result["position_repeats"][key]
            detail = f"{label} 重复 {r['same']} / 可比 {r['compared']}"
            if r["same"]:
                detail += f"，最长 {fmt(r['longest_ms'])} ms，结束于 {fmt(r['end_ms'])} ms"
            print(detail)
            if r["peak_source"] is not None:
                flag = "相同" if r["peak_source"]["same"] else "变化"
                print(f"  最大步幅来源位置{flag}，此前连续重复 {fmt(r['peak_source']['prior_repeat_ms'])} ms")
    print("手势边沿", result["edges"])


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("csv", nargs="?", type=Path)
    cli.add_argument("--demo", action="store_true")
    cli.add_argument("--json", action="store_true")
    args = cli.parse_args()
    if args.demo == bool(args.csv):
        cli.error("请指定一个 CSV 或单独使用 --demo")
    try:
        with (demo() if args.demo else args.csv.open(encoding="utf-8-sig", newline="")) as f:
            result = analyze(f)
        result["synthetic_demo"] = args.demo
        if args.json:
            print(json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2))
        else:
            if args.demo:
                print("合成示例故意让局部关节点缺失阻塞全手写入，未使用设备数据。")
            summary(result)
    except (ValueError, OSError, csv.Error, OverflowError) as exc:
        cli.error(str(exc))


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    main()
