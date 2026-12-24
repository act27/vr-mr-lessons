"""Use self-contained plots so malformed input fails without requiring a JDK."""

import itertools
import json
from pathlib import Path
import re
import shutil
import subprocess
import unittest

from scripts import build_handbook as book


def draw_bounds(template, motion, gaps, fingers, axes):
    """Run only the pure plot math. Capture SVG coordinates instead of manipulating a browser."""
    code = re.search(r"function plot\(.+?(?=function at\()",template,re.S)[0]
    runner = r'''
const data=JSON.parse(require("fs").readFileSync(0,"utf8"));
const colors=["a","b","c"];
const root={clientHeight:202,clientWidth:630,replaceChildren(){}};
const $=()=>root;
let points=0,cursors=0,plots=0,ticks=0;
function check(x,y){
 if(!(x>=38 && x<=root.clientWidth-14 && y>=23 && y<=169))
  throw Error("out of bounds: "+x+" / "+y);
}
function mark(node,what,attrs,label){
 if(/NaN|Infinity/.test(JSON.stringify(attrs)+label))throw Error("non-finite mark");
 if(what==="polyline"){
  for(const pair of attrs.points.split(" ")){
   check(...pair.split(",").map(Number));
   ++points;
  }
 }
 if(what==="circle"){check(attrs.cx,attrs.cy);++cursors;}
 if(what==="text" && label.endsWith(" ms")) ++ticks;
}
function verify(mode,rows){
 for(const width of [230,720]){
  root.clientWidth=width;
  for(const index of [0,rows.length-1]){
   const p=points;
   plot("test",rows,index,...data.axes[mode],mode);
   if(points-p!==3*rows.length)throw Error("dropped samples");
   ++plots;
  }
 }
}
for(const run of Object.values(data.motion)){
 verify("stop",run.p.filter(row=>row[0]<3000));
 verify("reverse",run.p.filter(row=>row[0]>3000));
}
for(const run of Object.values(data.gaps))verify("gap",run.p);
for(const rows of Object.values(data.fingers))verify("finger",rows);
for(const mode of Object.keys(data.axes)){
 const value=(data.axes[mode][0]+data.axes[mode][1])/2;
 verify(mode,[[250,value,value,value,"UNKNOWN","OVERLAP",0,0]]);
}
if(cursors!==3*plots || ticks!==plots)throw Error("marker or axis missing");
console.log(JSON.stringify({plots,points,cursors,ticks}));
'''
    data = dict(motion=motion, gaps=gaps, fingers=fingers, axes=axes)
    run = subprocess.run(["node", "-e", code + runner], input=json.dumps(data).encode(), capture_output=True)
    if run.returncode:
        raise ValueError(run.stderr.decode())
    return json.loads(run.stdout)


def times(hz, *windows):
    for tick in range(4 * hz + 1):
        t = tick * 1000 / hz
        if any(start <= t <= end for start, end in windows):
            yield f"{t:.2f}"


class ReplayFormatTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.movement, cls.gaps, cls.curls = [], [], []
        for hz, fps, phase, lead in itertools.product(
                (30, 45, 60), (72, 90, 120), ("0.00", "0.37"), (0, 6, 12, 18)):
            for t in times(fps, (1720, 2220), (3280, 3720)):
                cls.movement.append(f"p,{t},346.67,336,335.70")
            cls.movement.append(f"{hz}/{fps},{phase},{lead},16,12,5,6,0,10,11")
        for fps in (72, 90, 120):
            for t in times(fps, (150, 500)):
                cls.gaps.append(f"r,{fps},{t},80,63.64,13.33,.657")
            cls.gaps.append(f"gap fps={fps} path=0 maxStepMm=63.64->13.33 "
                            "to3mmMs=22.22->55.56 minAlpha=0.657")
        for hz, scene in itertools.product((30, 45, 60), range(3)):
            for t in times(hz, (0, 650)):
                cls.curls.append(f"f,{hz},{scene},{t},0,80,0,UNKNOWN,OVERLAP,2,20")

    def test_complete_matrix_and_shared_axes(self):
        movement = book.read_motion(self.movement)
        gaps = book.read_gaps(self.gaps)
        fingers = book.read_fingers(self.curls)
        self.assertEqual((len(movement), len(gaps), len(fingers)), (72, 3, 9))
        movement["30/72/0.00/0"]["p"][0][1] = 495.11
        axes = book.axis_limits(movement, fingers, gaps)
        self.assertLess(axes["stop"][0], 335.70)
        self.assertGreater(axes["stop"][1], 495.11)
        for name, bounds in axes.items():
            self.assertGreater(bounds[1], bounds[0], name)
        one = book.axis_limits({}, {"45/0": [[0, 0, 0, 0]]}, {})
        self.assertLess(one["finger"][0], 0)
        self.assertGreater(one["finger"][1], 0)

    @unittest.skipUnless(shutil.which("node"), "验证 SVG 绘图函数需要本地 Node.js")
    def test_all_action_plots_and_singletons(self):
        motion = book.read_motion(self.movement)
        gaps = book.read_gaps(self.gaps)
        fingers = book.read_fingers(self.curls)
        template = Path(book.__file__).with_name("handbook.template.html").read_text(encoding="utf-8")
        result = draw_bounds(template, motion, gaps, fingers, book.axis_limits(motion, fingers, gaps))
        # Two motion windows, gap, finger and four one-sample controls.
        # Test both endpoints and both plot widths.
        self.assertEqual(result["plots"], (72 * 2 + 3 + 9 + 4) * 2 * 2)

    def test_missing_reordered_nonfinite_and_orphan_rows(self):
        for read, data, col in ((book.read_motion, self.movement, 1),
                                (book.read_gaps, self.gaps, 2),
                                (book.read_fingers, self.curls, 3)):
            nonfinite = data[0].split(",")
            nonfinite[col + 1] = "inf"
            attempts = {
                "truncated": data[1:],
                "swapped": [data[1], data[0], *data[2:]],
                "duplicate time": [data[0], data[0], *data[2:]],
                "orphan": data + [data[0]],
                "missing column": [data[0].rsplit(",", 1)[0], *data[1:]],
                "extra column": [data[0] + ",12", *data[1:]],
                "infinite": [",".join(nonfinite), *data[1:]],
                "missing group": data[:-1],
            }
            for name, bad in attempts.items():
                with self.subTest(reader=read.__name__, problem=name), self.assertRaises(ValueError):
                    read(bad)

    def test_label_mismatch_and_wrong_action_coverage(self):
        for replacement in ("r,999,", "r,90,"):
            with self.assertRaises(ValueError):
                book.read_gaps([line.replace("r,72,", replacement) for line in self.gaps])
        for first in ("r,90,152.78,80,63,14,.657", "r,72,152.78,80,63,14,1.01"):
            with self.assertRaises(ValueError):
                book.read_gaps([first, *self.gaps[1:]])
        with self.assertRaises(ValueError):
            book.read_fingers([s.replace("f,45,1,", "f,45,9,") for s in self.curls])
        with self.assertRaises(ValueError):
            book.read_motion(["p,1722.22,346.67" if line.startswith("p,") else line
                              for line in self.movement])
        with self.assertRaises(ValueError):
            book.read_motion([line.replace("30/72,0.00,0,", "30/90,0.00,0,")
                              for line in self.movement])
        # Still strictly increasing with the expected number of samples.
        with self.assertRaises(ValueError):
            book.read_motion([self.movement[0].replace("1722.22", "1600.00"), *self.movement[1:]])
