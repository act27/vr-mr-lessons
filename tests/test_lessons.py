import json
import os
import re
import shutil
import subprocess
import sys
from html import unescape
from pathlib import Path
import unittest

from scripts import build_handbook as book
from scripts.lessons import ROOT, FIELD, INDEX, audit, documents, find, parse, sources


class LibraryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.docs = documents(ROOT)
        cls.records = parse(cls.docs)
        cls.card = next(r for r in cls.records if r.number == 139)

    def test_live_library(self):
        self.assertEqual(audit(ROOT, self.docs), [])
        self.assertGreaterEqual(len(self.records), 142)
        self.assertEqual([r.number for r in self.records], list(range(1, len(self.records)+1)))
        self.assertTrue(all(r.body and "### XR-" not in r.body for r in self.records))
        self.assertNotIn("后续维护", find(self.records, ["XR-28"])[0].body)

    def test_installed_subset(self):
        subset = {k: v for k, v in self.docs.items() if k not in (Path("README.md"), Path("CONTRIBUTING.md"))}
        self.assertEqual(audit(ROOT, subset), [])

    def test_real_queries_and_exact_number(self):
        self.assertEqual(find(self.records, ["食指 中指", "重叠"])[0].number, 139)
        self.assertEqual(find(self.records, ["xr-1"])[0].file, FIELD)
        self.assertEqual(len(find(self.records, ["XR-13"])), 1)
        self.assertFalse(find(self.records, ["XR-139", "XR-140"]))
        self.assertFalse(find(self.records, ["   "]))

    def test_search_synonyms_and_non_hand_controls(self):
        for query, expected in (
                ("手模型 掉帧", [127, 128, 129, 134]), ("手套 卡住", [127, 128, 129, 134]),
                ("手模卡住", [127, 128, 129, 134]), ("卡住 瞬移", [127, 128, 129, 134]),
                ("手势识别", [127, 135, 139, 140]), ("识别 帧率", [127, 135, 139, 140]),
                ("食指 中指 重叠", [139, 140, 141]), ("掉帧", [29, 127]),
                ("投掷", [92]), ("共享锚点", [68]), ("瞬移", [51]), ("空心提示", [127])):
            with self.subTest(query=query):
                self.assertEqual([r.number for r in find(self.records, [query])][:len(expected)], expected)
        for pair in (("手模", "手模型"), ("骨骼", "骨架"), ("追踪", "跟踪")):
            self.assertEqual(*[find(self.records, [word]) for word in pair])
        selected = find(self.records, [], topic="PICO手部诊断", platform="pico", evidence="合成回放")
        self.assertIn(134, {r.number for r in selected})
        self.assertNotIn(139, {r.number for r in selected})
        self.assertEqual(find(self.records, ["重叠"], evidence="玩家反馈")[0].number, 139)

    def test_index_and_navigation_are_complete(self):
        for r in self.records:
            self.assertEqual(self.docs[INDEX].splitlines().count(r.entry), 1)
            self.assertNotEqual(r.topic, "项目记录")
        for number, headings in ((8, ["复位与冷却", "拖拽与松手", "预测与丢手恢复"]),
                                 (11, ["挂点与接触", "提示遮挡与手势示范", "模型表面与轮廓"]),
                                 (13, ["安装与连接", "构建与启动", "生命周期", "加载与首次响应"]),
                                 (14, ["面板时序", "注视区画质", "几何裁剪", "GPU 计时"])):
            r = self.records[number - 1]
            self.assertEqual(r.file, FIELD)
            for title in headings:
                self.assertIn(f"**{title}**", r.body)

    def test_pipe_encoding_even_under_gbk(self):
        for key, symbol in (("XR-131", "−"), ("XR-133", "€")):
            run = subprocess.run([sys.executable, "-B", "scripts/lessons.py", "find", key, "--full"],
                                 cwd=ROOT, env={**os.environ, "PYTHONIOENCODING": "gbk"},
                                 check=True, capture_output=True)
            self.assertIn(symbol, run.stdout.decode("utf-8"))

    def test_labels_and_batch_dates_are_local_to_a_record(self):
        self.assertIn("模拟器对照", self.records[23].evidence)
        self.assertNotIn("真机记录", self.records[23].evidence)
        self.assertIn("真机记录", self.records[18].evidence)
        docs = dict(self.docs)
        f = self.card.file
        mark = '<a id="xr-139"></a>'
        docs[f] = docs[f].replace(mark, "> 2099-02-03 查阅。内存对照。\n\n" + mark)
        rows = parse(docs)
        self.assertNotIn("内存对照", rows[137].body)
        self.assertNotEqual(rows[137].stamp, "查阅 2099-02-03")
        self.assertEqual(rows[138].stamp, "查阅 2099-02-03")
        self.assertIn("最近记录或查阅日期 2099-02-03", book.render(docs, {}, {}))
        docs[f] = docs[f].replace("2099-02-03", "2099-02-30")
        self.assertTrue(any("缺少有效查阅日期" in e for e in audit(ROOT, docs)))

    def test_in_memory_maintenance(self):
        number = self.records[-1].number + 1
        key = f"XR-{number:02d}"
        for source in (FIELD, self.card.file):
            docs = self.docs.copy()
            title = "仅供内存回归"
            header = f'<a id="{key.lower()}"></a>\n\n### {key} {title}\n\n'
            docs[source] += "\n\n" + header + "独立样本，2099-01-02，未测设备。\n"
            if source != FIELD:
                self.assertTrue(any("缺少依据" in e for e in audit(ROOT, docs)))
                docs[source] += "\n依据　[原文](https://example.org/fixture)\n"
            self.assertTrue(any("索引条目" in e for e in audit(ROOT, docs)))
            row = parse(docs)[-1]
            docs[INDEX] += "\n" + row.entry + "\n"
            self.assertEqual(audit(ROOT, docs), [])
            self.assertEqual(find(parse(docs), [key])[0].title, title)
            page = book.render(docs, {}, {})
            self.assertIn(f'<details id="{key.lower()}"', page)
            if source == FIELD:
                self.assertIn("最近记录或查阅日期 2099-01-02", page)
                count = 1 + sum(r.file == FIELD for r in self.records)
                self.assertIn(f"其中 {count} 条为项目记录", page)
            docs[source] += "\n已撤销。此前证据不足，参见 [原记录](VR-MR开发经验.md#xr-08)。\n"
            self.assertEqual(audit(ROOT, docs), [])
            docs[INDEX] += row.entry + "\n"
            self.assertTrue(any("索引条目" in e for e in audit(ROOT, docs)))
        self.assertEqual(self.records[-1].number, number - 1)

    def test_index_drift(self):
        docs = dict(self.docs)
        docs[INDEX] = docs[INDEX].replace(self.card.entry, self.card.entry.replace("伸直", "修改"))
        failures = audit(ROOT, docs)
        self.assertTrue(any("索引条目" in e for e in failures))
        self.assertTrue(any("过期索引" in e for e in failures))

    def test_duplicate_and_gap(self):
        docs = dict(self.docs)
        f = self.card.file
        docs[f] = docs[f].replace("### XR-139 ", "### XR-140 ")
        failures = audit(ROOT, docs)
        self.assertTrue(any("编号不连续" in e for e in failures))
        self.assertTrue(any("重复 XR-140" in e for e in failures))

    def test_bad_paths_and_anchors(self):
        docs = dict(self.docs)
        docs[INDEX] += "\n[甲](#missing) [乙](../../outside.md) [丙](http://example.org)\n"
        failures = "\n".join(audit(ROOT, docs))
        for problem in ("无效锚点", "无效路径", "HTTPS"):
            self.assertIn(problem, failures)

    def test_unsubstantiated_entry(self):
        docs = dict(self.docs)
        f = self.card.file
        docs[f] = re.sub(r"^> \d{4}-\d\d-\d\d 查阅", "> 2026-02-30 查阅",
                         docs[f].replace("依据　", "无来源　"), flags=re.M)
        failures = "\n".join(audit(ROOT, docs))
        self.assertIn("XR-139 缺少依据", failures)
        self.assertIn("缺少有效查阅日期", failures)

    def test_ignore_examples(self):
        docs = dict(self.docs)
        docs[INDEX] += '\n`<a id="xr-00"></a>` `[甲](#missing)` `[乙](https://example.org)`\n'
        self.assertEqual(audit(ROOT, docs), [])
        self.assertEqual(sources(self.docs), sources(docs))

    def test_handbook_is_self_contained_and_escaped(self):
        text = book.render(self.docs, {}, {})
        self.assertNotIn("@@ARTICLES@@", text)
        self.assertEqual(text.count('<details id="xr-'), len(self.records))
        self.assertNotIn("<script src=", text)
        self.assertIn("MITNC-1.0", text)
        sample = book.inline("<script>bad()</script> [坏链接](javascript:a) [查看](topic.md#xr-139)")
        self.assertNotIn("<script>", sample)
        self.assertNotIn('href="javascript:', sample)
        self.assertIn('href="#xr-139"', sample)

    def test_clickable_sources_and_prefaces(self):
        page = book.render(self.docs, {}, {})
        links = {unescape(url) for url in re.findall(r'<a href="(https://[^"]+)"', page)}
        self.assertEqual(links, set(sources(self.docs)))
        self.assertIn(f"{len(links)} 个可点击原文", page)
        self.assertIn('id="triage"', page)
        self.assertIn("A、B、C、D 一起停", page)
        self.assertIn("不从玩法脚本再启动第二套帧循环", page)
        self.assertNotIn("XR-01 至 XR-28", page)
        self.assertIn("合成回放", page)
        self.assertIn("玩家反馈", page)
        self.assertNotIn("@@", page)
        self.assertEqual(len(re.findall(r'<details id="xr-\d+"', page)), len(self.records))

    @unittest.skipUnless(shutil.which("node"), "比较离线页排序需要本地 Node.js")
    def test_offline_javascript_and_cli_rank_the_same(self):
        page = book.render(self.docs, {}, {})
        payload = json.loads(re.search(r'id="payload" type="application/json">(.*?)</script>', page, re.S)[1])
        code = re.search(r"function searchWords\(.+?(?=let page = )", page, re.S)[0]
        queries = ["手模型 掉帧", "手套 卡住", "卡住 瞬移", "识别 帧率", "手势识别", "掉帧", "食指 中指 重叠",
                   "中指 误弯", "卡顿", "丢手", "手追", "投掷", "共享锚点", "骨骼", "跟踪", "xr-01",
                   "XR-13", "XR-139 XR-140", "空心提示", "没有这种情况"]
        runner = """
const data=JSON.parse(require("fs").readFileSync(0,"utf8"));
const ordered=data.queries.map(q=>{
 const words=searchWords(q,data.aliases);
 return Object.values(data.search).map(v=>[v.number,searchScore(v,words)])
  .filter(a=>a[1]>=0).sort((a,b)=>b[1]-a[1] || a[0]-b[0]).map(a=>a[0]);
});
process.stdout.write(JSON.stringify(ordered));
"""
        result = subprocess.run(["node", "-e", code + runner], cwd=ROOT, check=True,
                                input=json.dumps(dict(payload, queries=queries)).encode(),
                                capture_output=True)
        self.assertEqual(json.loads(result.stdout), [[r.number for r in find(self.records, [q])]
                                                    for q in queries])

    def test_gap_plot_preserves_units(self):
        fixture = []
        for fps in (72, 90, 120):
            for tick in range(fps):
                t = tick * 1000 / fps
                if 150 <= t <= 500:
                    fixture.append(f"r,{fps},{t:.2f},80,63.64,13.33,.657")
            fixture.append(f"gap fps={fps} path=0 maxStepMm=63.64->13.33 to3mmMs=22.22->55.56 minAlpha=0.657")
        gaps = book.read_gaps(fixture)
        self.assertIn([300, 80, 63.64, 13.33, .657], gaps["90"]["p"])
        self.assertEqual(gaps["90"]["m"], [63.64, 13.33, 22.22, 55.56, .657])
        with self.assertRaises(ValueError):
            book.read_gaps(fixture[:-1])

    def test_incomplete_or_invalid_plot(self):
        with self.assertRaises(ValueError):
            book.read_motion(["p,0,1,2,3"])
        with self.assertRaises(ValueError):
            book.read_motion(["p,0,NaN,2,3"])
        with self.assertRaises(ValueError):
            book.read_fingers(["f,30,0,0,0,80,0,XYZ,CLEAR,2,3"])
        with self.assertRaises(ValueError):
            book.read_fingers([])
