"""离线查询、检查 VR / MR 经验库。仅用 Python 3.10+ 标准库，不写回文件。"""

import argparse
import re
import sys
from collections import Counter
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
INDEX = Path("references/实战索引.md")
FIELD = Path("references/VR-MR开发经验.md")
HANDS = Path("references/PICO手部诊断.md")
TITLE = re.compile(r"^### XR-(\d+) (.+)$", re.M)
ANCHOR = re.compile(r'<a id="([^"]+)"></a>')
LINK = re.compile(r"\[([^\]\n]*)\]\(([^)\n]+)\)")
FENCE = re.compile(r"^```[^\n]*\n.*?^```[ \t]*$", re.M | re.S)
DATE = re.compile(r"^> (\d{4}-\d\d-\d\d) 查阅", re.M)


# Keep the player vocabulary local to relevant symptoms. In particular,
# a locomotion teleport is not a global synonym for a tracking dropout.
ALIASES = {"手模型": "手模", "手套": "手模", "骨骼": "骨架", "跟踪": "追踪"}
HINTS = {
    8: "丢手 复位 误抓 重复触发",
    13: "首次加载 冷启动 启动卡顿",
    14: "转头漂移 单眼 眼动高清区",
    20: "换手 抓取交接",
    24: "手模型不动 骨架 蒙皮",
    29: "掉帧 整场卡顿 帧率高仍卡",
    32: "首次加载卡顿",
    34: "重开变慢 内存",
    51: "瞬移 落点 迷路",
    68: "共享锚点 棋盘错位",
    84: "裸手追踪 遮挡误抓",
    92: "投掷 抛出",
    127: "手模型掉帧 手模卡住 卡住瞬移 手势识别 识别帧率 低频 手追 卡顿 四点对照",
    128: "手模型掉帧 手模卡住 卡住瞬移 积压 手追卡顿",
    129: "手模型掉帧 手模卡住 卡住瞬移 单点丢失 局部冻结",
    130: "骨架覆盖 蒙皮不动",
    132: "低频输入 阶梯感",
    134: "手模型掉帧 手模卡住 卡住瞬移 丢手 恢复跳变 误抛",
    135: "手势识别 识别帧率 误抓 误触",
    136: "丢手 误抓 误松 重复抓取",
    137: "丢手 侧手 遮挡",
    139: "手势识别 识别帧率 食指 中指 重叠 误弯",
    140: "手势识别 识别帧率 食指 中指 重叠 误弯 骨架映射",
    141: "食指 中指 重叠 误弯 局部保护",
}
# A tag means the entry includes this kind of evidence, not that every
# hypothesis in it has been confirmed. Never infer testing from a negation.
EVIDENCE = {
    "玩家反馈": {14, 16, 127, 139},
    "合成回放": {1, 2, 3, 6, 8, 9, 10, 16, 20, 24, 28, 134, 141},
    "模拟器对照": {1, 2, 8, 10, 11, 13, 14, 15, 16, 20, 21, 22, 24, 25, 26, 27, 28},
    "真机记录": {3, 13, 14, 19, 25, 26, 27},
}
PLATFORMS = {
    "PICO Spatial SDK": {15, 19, 21, 22, 24, 25, 26, 27, 28, 118, 119},
    "WebXR / Three.js": {17, 18}, "Cocos Creator": {120, 121}, "Unity": {122},
    "Unreal": {123}, "Godot / OpenXR": {124}, "visionOS": {125}, "Android XR": {126},
}
TOPIC_PATHS = {"OpenXR运行时": "OpenXR", "WebXR与浏览器": "WebXR / Three.js",
               "PICO手部诊断": "PICO Spatial SDK"}


def normalize(value):
    value = value.lower()
    for old, new in ALIASES.items():
        value = value.replace(old, new)
    return value


def index_topics(index):
    topic = ""
    result = {}
    for line in index.splitlines():
        if line.startswith("## "):
            link = LINK.search(line)
            topic = Path(link[2]).stem if link else ""
        elif line.startswith("- [XR-") and topic:
            result[line] = topic
    return result


@dataclass(frozen=True)
class Lesson:
    number: int
    title: str
    body: str
    file: Path
    topic: str = ""
    stamp: str = ""
    guide: str = ""

    @property
    def key(self):
        return f"XR-{self.number:02d}"

    @property
    def target(self):
        return f"{self.file.name}#{self.key.lower()}"

    @property
    def entry(self):
        return f"- [{self.key} {self.title}]({self.target})"


    @property
    def platform(self):
        for name, numbers in PLATFORMS.items():
            if self.number in numbers:
                return name
        if self.file == FIELD:
            return "PICO / 多路径" if "PICO" in self.body else "跨平台"
        return TOPIC_PATHS.get(self.file.stem, "跨平台")

    @property
    def evidence(self):
        base = "项目记录" if self.file == FIELD else "公开资料"
        return [base, *(label for label, ids in EVIDENCE.items() if self.number in ids)]

    @property
    def hints(self):
        return HINTS.get(self.number, "")

    def search_fields(self):
        # Serialize these same normalized fields and weights for the offline page.
        meta = " ".join([self.topic, self.file.stem, self.platform, *self.evidence, self.stamp])
        return [[weight, normalize(value)] for weight, value in (
            (14, self.hints), (10, self.title), (4, LINK.sub(r"\1", self.body + "\n" + self.guide)), (1, meta)
        ) if value]


def documents(root):
    files = [root / name for name in ("README.md", "CONTRIBUTING.md", "SKILL.md")]
    files += sorted((root / "references").glob("*.md"))
    files += sorted((root / "examples").rglob("*.md"))
    return {p.relative_to(root): FENCE.sub("", p.read_text(encoding="utf-8-sig"))
            for p in files if p.is_file()}


def preface(text):
    """Intro before the first numbered entry, without title or file navigation."""
    before = re.split(r'^<a id="xr-', text, maxsplit=1, flags=re.M)[0]
    return "\n\n".join(p for p in before.strip().split("\n\n")
                        if not p.startswith(("# ", "[返回专题索引]")))


def parse(docs):
    records = []
    topics = index_topics(docs.get(INDEX, ""))
    for file, text in docs.items():
        if file.parent != INDEX.parent or file == INDEX:
            continue
        batches = list(DATE.finditer(text))
        for m in TITLE.finditer(text):
            end = re.search(r'^<a id="|^#{1,3} |^> \d{4}-\d\d-\d\d 查阅', text[m.end():], re.M)
            body = text[m.end():m.end()+end.start() if end else None].strip()
            n, title = int(m[1]), m[2].strip()
            if file == FIELD:
                entry = Lesson(n, title, body, file).entry
                dates = re.findall(r"(?<!\d)\d{4}-\d\d-\d\d(?!\d)", body)
                stamp = "记录 " + max(dates) if dates else "未单列日期"
                topic = topics.get(entry, "项目记录")
            else:
                batch = next((b for b in reversed(batches) if b.start() < m.start()), None)
                stamp = "查阅 " + batch[1] if batch else "查阅日期待补"
                topic = file.stem
            guide = preface(text) if file == HANDS and n == 127 else ""
            records.append(Lesson(n, title, body, file, topic, stamp, guide))
    return sorted(records, key=lambda item: item.number)


def prose(text):
    # Inline code often contains deliberately incomplete examples of links.
    return re.sub(r"`[^`\n]+`", "", text)


def sources(docs):
    return sorted({url for text in docs.values() for _, url in LINK.findall(prose(text))
                   if url.startswith("https://")})


def audit(root, docs):
    """Check the repository's inline links, explicit anchors and numbered cards."""
    root = root.resolve()
    errors = []
    records = parse(docs)
    index = docs.get(INDEX, "").splitlines()
    for required in (INDEX, FIELD, Path("SKILL.md")):
        if required not in docs:
            errors.append(f"缺少 {required}")
    counts = Counter(r.number for r in records)
    if not counts:
        errors.append("没有编号条目")
    expected = 1
    for number, count in sorted(counts.items()):
        if count > 1:
            errors.append(f"重复 XR-{number:02d}")
        if number != expected:
            errors.append(f"编号不连续，期待 XR-{expected:02d}，实际 XR-{number:02d}")
        expected = number + 1
    for r in records:
        text = docs[r.file]
        header = f'<a id="{r.key.lower()}"></a>\n\n### {r.key} {r.title}\n'
        if header not in text or not r.body:
            errors.append(f"{r.key} 锚点、标题或正文异常")
        if index.count(r.entry) != 1:
            errors.append(f"{r.key} 索引条目与标题或路径不一致")
        if r.file != FIELD:
            if not re.search(r"^依据[ \u3000]+.*?\]\(https://", r.body, re.M):
                errors.append(f"{r.key} 缺少依据链接")
    expected_anchors = {(r.file, r.key.lower()) for r in records}
    anchors = {k: ANCHOR.findall(prose(v)) for k, v in docs.items()}
    for file, text in docs.items():
        if file != FIELD and (first := TITLE.search(text)):
            try:
                if DATE.search(text, 0, first.start()) is None:
                    raise ValueError("未在首条之前注明查阅日期")
                for stamp in DATE.findall(text):
                    date.fromisoformat(stamp)
            except ValueError:
                errors.append(f"{file} 缺少有效查阅日期")
        for anchor, count in Counter(anchors[file]).items():
            if count != 1 or (anchor.startswith("xr-") and (file, anchor) not in expected_anchors):
                errors.append(f"{file} 多余或重复的锚点 #{anchor}")
        for _, url in LINK.findall(prose(text)):
            dest = urlsplit(url)
            if dest.scheme == "https" and dest.hostname:
                continue
            if dest.scheme or dest.netloc or "\\" in dest.path or dest.path.startswith("/"):
                errors.append(f"{file} 需要相对路径或 HTTPS 链接 {url}")
                continue
            path = (root / file.parent / unquote(dest.path) if dest.path else root / file).resolve()
            if not path.is_relative_to(root) or not path.is_file():
                errors.append(f"{file} 无效路径 {url}")
            elif dest.fragment and unquote(dest.fragment) not in anchors.get(path.relative_to(root), []):
                errors.append(f"{file} 无效锚点 {url}")
    expected_rows = {r.entry for r in records}
    for row in index:
        if row.startswith("- [XR-") and row not in expected_rows:
            errors.append(f"有过期索引 {row}")
    return errors


def find(records, terms, *, topic="", platform="", evidence=""):
    words = [normalize(t) for term in terms for t in term.split()]
    if not words and not (topic or platform or evidence):
        return []
    ranked = []
    for r in records:
        if (topic and topic != r.topic or platform.lower() not in r.platform.lower()
                or evidence and evidence not in r.evidence):
            continue
        fields = r.search_fields()
        score = 0
        for word in words:
            if re.fullmatch(r"xr-[0-9]+", word):
                if word[3:].lstrip("0") != str(r.number):
                    break
                score += 100
            else:
                weight = next((w for w, text in fields if word in text), 0)
                if not weight:
                    break
                score += weight
        else:
            ranked.append((-score, r.number, r))
    return [r for _, _, r in sorted(ranked, key=lambda item: item[:2])]

def main():
    cli = argparse.ArgumentParser(description=__doc__)
    sub = cli.add_subparsers(dest="command", required=True)
    sub.add_parser("check", help="检查编号、锚点、索引、依据与本地链接")
    sub.add_parser("sources", help="输出已引用的 HTTPS 链接，按完整地址去重")
    query = sub.add_parser("find", help="按编号或多个关键词查找，空格表示同时满足")
    query.add_argument("terms", nargs="*")
    query.add_argument("--topic", default="", help="按完整技术专题名筛选，如 PICO手部诊断")
    query.add_argument("--platform", default="", help="按运行路径筛选，如 PICO、WebXR")
    query.add_argument("--evidence", default="", help="证据类型包括项目记录、公开资料、玩家反馈、合成回放、模拟器对照和真机记录")
    query.add_argument("--full", action="store_true", help="打印完整条目")
    query.add_argument("--limit", type=int, default=8)
    args = cli.parse_args()
    docs = documents(ROOT)
    if args.command == "sources":
        print(*sources(docs), sep="\n")
        return 0
    records = parse(docs)
    if args.command == "check":
        errors = audit(ROOT, docs)
        if errors:
            print(*errors, sep="\n", file=sys.stderr)
            return 1
        urls = sources(docs)
        hosts = {urlsplit(x).hostname for x in urls}
        print(f"通过。{len(records)} 条经验，{len(urls)} 个外部链接，{len(hosts)} 个主机名。"
              "仅检查本地结构，未联网验证原文或真机效果。")
        return 0
    if args.limit < 1:
        cli.error("--limit 至少为 1")
    matches = find(records, args.terms, topic=args.topic, platform=args.platform, evidence=args.evidence)
    if not matches:
        print("无匹配条目。可减少关键词或直接查 XR 编号。")
        return 1
    for r in matches[:args.limit]:
        print(f"{r.key} {r.title}  references/{r.target}")
        print("  " + " · ".join([r.topic, r.platform, *r.evidence, r.stamp]))
        if r.guide:
            print("  四点对照见 references/PICO手部诊断.md 开头，使用 --full 展开")
            if args.full:
                print(r.guide, end="\n\n")
        if args.full:
            print(r.body, end="\n\n")
    return 0


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
