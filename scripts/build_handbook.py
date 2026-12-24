"""从当前经验库及已编译的两套合成回放生成单文件离线手册。"""

import argparse
import json
import math
import re
import subprocess
from html import escape, unescape
from pathlib import Path

if __package__:
    from .lessons import (ALIASES, DATE, FIELD, HANDS, LINK, ROOT, audit, documents,
                          parse, preface, prose, sources)
else:
    from lessons import (ALIASES, DATE, FIELD, HANDS, LINK, ROOT, audit, documents,
                         parse, preface, prose, sources)


def inline(text):
    """Format only our link syntax, bold and code. Never carry raw markup across."""
    def plain(value):
        value = re.sub(r"\*\*([^*\n]+)\*\*", r"<b>\1</b>", escape(value))
        return re.sub(r"`([^`\n]+)`", r"<code>\1</code>", value)

    output, cursor = [], 0
    for match in LINK.finditer(text):
        output.append(plain(text[cursor:match.start()]))
        label, url = match.groups()
        if url.startswith("https://"):
            output.append(f'<a href="{escape(url)}" rel="noreferrer noopener" target="_blank">{escape(label)}</a>')
        elif re.search(r"#xr-\d+$", url):
            output.append(f'<a href="#{url.split("#")[-1]}">{escape(label)}</a>')
        else:
            path = url[3:] if url.startswith("../") else "references/" + url
            output.append(f'{escape(label)}（源码包内 <code>{escape(path)}</code>）')
        cursor = match.end()
    output.append(plain(text[cursor:]))
    return "".join(output)


def paragraphs(text):
    blocks = []
    for part in text.split("\n\n"):
        lines = part.strip().splitlines()
        if not lines:
            continue
        if len(lines) > 1 and all(line.startswith("|") for line in lines):
            headers = [cell.strip() for cell in lines[0].strip("|").split("|")]
            head = "".join(f'<th scope="col">{inline(name)}</th>' for name in headers)
            body = []
            for line in lines[2:]:
                cells = line.strip("|").split("|")
                if len(cells) != len(headers):
                    raise ValueError("对照表的列数与表头不一致")
                row = "".join(f'<td data-label="{escape(label)}">{inline(cell.strip())}</td>'
                              for label, cell in zip(headers, cells))
                body.append(f"<tr>{row}</tr>")
            blocks.append(f'<div class="matrix"><table><thead><tr>{head}</tr></thead>'
                          + "<tbody>" + "".join(body) + "</tbody></table></div>")
        elif all(line.startswith("- ") for line in lines):
            blocks.append("<ul>" + "".join(f"<li>{inline(line[2:])}</li>" for line in lines) + "</ul>")
        elif part.startswith("## "):
            blocks.append(f"<h3>{inline(part[3:])}</h3>")
        elif part.startswith("> "):
            blocks.append(f'<p class="context">{inline(part[2:])}</p>')
        else:
            blocks.append(f"<p>{inline(part)}</p>")
    return "".join(blocks)


def article(record):
    meta = " · ".join([record.topic, record.platform, *record.evidence, record.stamp])
    hint = f'<p class="context">相关搜索　{escape(record.hints)}</p>' if record.hints else ""
    parts = paragraphs(record.body)
    return (f'<details id="{record.key.lower()}" data-topic="{escape(record.topic)}">'
            f'<summary><span>{record.key}</span><strong>{escape(record.title)}</strong>'
            f'<small>{escape(record.topic)} · {escape("、".join(record.evidence))}</small></summary>'
            f'<div><p class="context">{escape(meta)}</p>{parts}{hint}</div></details>')


def introductions(docs):
    blocks = []
    for file, source in sorted(docs.items()):
        if file == HANDS or not DATE.search(source):
            continue
        label = escape(file.stem)
        blocks.append(f'<details class="method" data-intro="{label}"><summary>{label}</summary>'
                      + paragraphs(preface(source)) + "</details>")
    return "\n".join(blocks)


def extra_sources(docs, included):
    """Keep source links from the device checklist and setup guide accessible."""
    remaining = set(sources(docs)) - included
    items = []
    for file, source in docs.items():
        for label, url in LINK.findall(prose(source)):
            if url in remaining:
                link = inline(f"[{label}]({url})")
                items.append(f"<li>{escape(file.as_posix())} · {link}</li>")
                remaining.remove(url)
    if not items:
        return ""
    return (f'<details><summary>验收与接入补充原文（{len(items)}）</summary><ul>'
            + "".join(items) + "</ul></details>")


def numbers(fields):
    data = [float(s) for s in fields]
    if not all(math.isfinite(n) for n in data):
        raise ValueError("无效数字")
    return [int(n) if n.is_integer() else n for n in data]


SENSOR = (30, 45, 60)
DISPLAY = (72, 90, 120)
MOTION_WINDOWS = ((1720, 2220), (3280, 3720))
GAP_WINDOW = ((150, 500),)
FINGER_WINDOW = ((0, 650),)


def check_timeline(rows, hz, windows, key):
    """Java exports milliseconds rounded to two decimals at each clock tick."""
    ticks = [i * 1000 / hz for start, stop in windows
             for i in range((start * hz + 999) // 1000, stop * hz // 1000 + 1)]
    if len(rows) != len(ticks):
        raise ValueError(f"{key} 样本数不符，期望 {len(ticks)}，实际 {len(rows)}")
    if any(abs(row[0] - time) > .005001 for row, time in zip(rows, ticks)):
        raise ValueError(f"{key} 时间顺序、频率或动作区间不符")


def read_motion(lines):
    expected = {f"{hz}/{fps}/{phase}/{lead}" for hz in SENSOR for fps in DISPLAY
                for phase in ("0.00", "0.37") for lead in (0, 6, 12, 18)}
    scenarios, points = {}, []
    for line in lines:
        if line.startswith("p,"):
            fields = line.split(",")
            if len(fields) != 5:
                raise ValueError("掌根轨迹需要时间、真值、输入和显示共四列")
            points.append(numbers(fields[1:]))
        elif re.match(r"^\d+/\d+,", line):
            rates, phase, lead, *metrics = line.split(",")
            key = f"{rates}/{phase}/{lead}"
            if key not in expected or key in scenarios or len(metrics) != 7:
                raise ValueError(f"掌根回放格式异常 {key}")
            check_timeline(points, int(rates.split("/")[1]), MOTION_WINDOWS, key)
            values = numbers(metrics)
            if min(values) < 0:
                raise ValueError(f"掌根指标不能为负数 {key}")
            scenarios[key] = {"m": values, "p": points}
            points = []
        elif points:
            raise ValueError("掌根轨迹缺少配对指标")
    if set(scenarios) != expected or points:
        raise ValueError("缺少掌根对照或存在多余轨迹")
    return scenarios


def read_gaps(lines):
    expected = {str(fps) for fps in DISPLAY}
    result, rows, group = {}, [], None
    for line in lines:
        if line.startswith("r,"):
            fields = line.split(",")
            if len(fields) != 7 or fields[1] not in expected:
                raise ValueError("缺口轨迹列数或显示频率异常")
            if group is not None and group != fields[1]:
                raise ValueError("缺口轨迹混用了不同显示频率")
            group = fields[1]
            row = numbers(fields[2:])
            if not 0 <= row[-1] <= 1:
                raise ValueError("缺口轨迹不透明度超出范围")
            rows.append(row)
        elif line.startswith("gap fps=") and " path=0 " in line:
            match = re.fullmatch(r"gap fps=(\d+) path=0 maxStepMm=([.\d]+)->([.\d]+) "
                                 r"to3mmMs=([.\d]+)->([.\d]+) minAlpha=([.\d]+)", line)
            if not match or match[1] != group or group in result:
                raise ValueError("缺口轨迹与指标组不匹配")
            check_timeline(rows, int(group), GAP_WINDOW, group)
            values = numbers(match.groups()[1:])
            if values[-1] != min(row[-1] for row in rows):
                raise ValueError("缺口轨迹和指标中的最低不透明度不一致")
            result[group] = {"p": rows, "m": values}
            rows, group = [], None
        elif rows:
            raise ValueError("缺口轨迹缺少配对指标")
    if set(result) != expected or rows:
        raise ValueError("缺少重获对照或存在多余轨迹")
    return result


def read_fingers(lines):
    expected = {f"{hz}/{scene}" for hz in SENSOR for scene in range(3)}
    cases = {}
    for line in lines:
        if not line.startswith("f,"):
            continue
        fields = line.split(",")
        if len(fields) != 11:
            raise ValueError("指姿轨迹列数异常")
        _, hz, scene, t, actual, raw, visible, state, reason, gap, depth = fields
        key = f"{hz}/{scene}"
        if key not in expected:
            raise ValueError(f"指姿分组异常 {key}")
        if state not in {"STRAIGHT", "BENT", "UNKNOWN"} or reason not in {
                "CONFIRMING", "CLEAR", "OVERLAP", "TRANSITION", "INVALID"}:
            raise ValueError("指姿枚举已变更")
        row = numbers([t, actual, raw, visible]) + [state, reason] + numbers([gap, depth])
        if not all(0 <= a <= 180 for a in row[1:4]):
            raise ValueError(f"指姿角度超出范围 {key}")
        cases.setdefault(key, []).append(row)
    if set(cases) != expected:
        raise ValueError("缺少中指对照")
    for key, rows in cases.items():
        check_timeline(rows, int(key.split("/")[0]), FINGER_WINDOW, key)
    return cases

def axis_limits(motion, fingers, gaps):
    """One labelled scale per action, shared by every parameter combination."""
    data = {"stop": [], "reverse": [], "gap": [], "finger": []}
    for run in motion.values():
        for row in run["p"]:
            data["stop" if row[0] < 3000 else "reverse"].extend(row[1:4])
    for run in (gaps or {}).values():
        for row in run["p"]:
            data["gap"].extend(row[1:4])
    for rows in fingers.values():
        for row in rows:
            data["finger"].extend(row[1:4])
    axes = {}
    for action, values in data.items():
        if not values:
            continue
        lo, hi = min(values), max(values)
        padding = max(1, (hi - lo) * .07)
        lower = 5 * math.floor((lo - padding) / 5)
        # Four equal steps, each a multiple of five degrees or millimetres.
        step = 5 * math.ceil((hi + padding - lower) / 20)
        axes[action] = [lower, lower + 4 * step]
    return axes


def run(java, cp, name):
    result = subprocess.run([java, "-cp", cp, name, "--plot"], encoding="utf8",
                            check=True, stdout=subprocess.PIPE, timeout=90)
    lines = result.stdout.splitlines()
    if not lines or not lines[-1].startswith("PASS checks="):
        raise ValueError(f"{name} 回归未通过")
    return lines


def render(docs, motion, fingers, gaps=None):
    errors = audit(ROOT, docs)
    if errors:
        raise ValueError("\n".join(errors))
    records = parse(docs)
    consent = (ROOT / "LICENSE").read_text(encoding="utf-8-sig")
    page = Path(__file__).with_name("handbook.template.html").read_text(encoding="utf-8-sig")
    articles = "\n".join(article(row) for row in records)
    guide = paragraphs(preface(docs.get(HANDS, "")))
    intros = introductions(docs)
    searchable = {r.key.lower(): {"number": r.number, "fields": r.search_fields(),
                                 "platform": r.platform, "evidence": r.evidence} for r in records}
    payload = json.dumps({"motion": motion, "fingers": fingers, "gaps": gaps,
                          "axes": axis_limits(motion, fingers, gaps),
                          "search": searchable, "aliases": ALIASES},
                         ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    included = {unescape(u) for u in re.findall(r'<a href="(https://[^"]+)"', articles + intros + guide)}
    dates = [m[1] for row in records if (m := re.search(r"(\d{4}-\d\d-\d\d)", row.stamp))]
    items = {
        "COUNT": str(len(records)), "FIELDCOUNT": str(sum(r.file == FIELD for r in records)),
        "UPDATED": max(dates, default="待补"), "ARTICLES": articles, "INTRO": intros,
        "GUIDE": guide, "EXTRA": extra_sources(docs, included),
        "DATA": payload.replace("<", "\\u003c"), "LICENSE": escape(consent),
    }
    page = re.sub(r"@@([A-Z]+)@@", lambda m: items[m[1]] if m[1] != "LINKS" else m[0], page)
    linked = {unescape(u) for u in re.findall(r'<a href="(https://[^"]+)"', page)}
    if linked != set(sources(docs)):
        raise ValueError("离线页可点击原文与资料库清单不一致")
    return page.replace("@@LINKS@@", str(len(linked)))

def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("output", type=Path, help="新 HTML 文件，不覆盖旧文件")
    cli.add_argument("--java", default="java", help="JDK 的 java 可执行文件")
    cli.add_argument("--classpath", required=True, help="已编译测试类和 PICO 依赖的类路径")
    args = cli.parse_args()
    if args.output.suffix.lower() != ".html" or args.output.exists():
        cli.error("指定一个尚不存在的 .html 文件")
    rows = run(args.java, args.classpath, "HandReplay")
    motion = read_motion(rows)
    gaps = read_gaps(rows)
    fingers = read_fingers(run(args.java, args.classpath, "PicoMiddleReplay"))
    data = render(documents(ROOT), motion, fingers, gaps).encode("utf8")
    if b"\r" in data or data.startswith(b"\xef\xbb\xbf") or not data.endswith(b"\n"):
        raise ValueError("期望新文件为 UTF-8 无 BOM、LF")
    with args.output.open("xb") as f:
        f.write(data)
    result = args.output.read_bytes()
    if result != data or result.count(b"\r\n") or result.startswith(b"\xef\xbb\xbf"):
        raise OSError("生成文件字节校验失败")
    print(f"{args.output.name}  UTF-8  BOM=0  CRLF=0  LF={result.count(bytes([10]))}  {len(data)} bytes")


if __name__ == "__main__":
    main()
