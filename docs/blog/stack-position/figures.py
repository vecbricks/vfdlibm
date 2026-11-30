#!/usr/bin/env python3
#
# Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License. You may obtain a copy of the
# License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
# is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
# express or implied. See the License for the specific language governing permissions and
# limitations under the License.
"""Writes the figures of the post "The same machine code, two speeds" into img/.

It reuses ../figures.py's drawing (its Fig class, sizes and colours), writing here instead:

    python3 figures.py

Every data figure reads only committed files, and asserts what it draws:

- ../../../bench/results/tanh-epyc7763-2026-11-29.txt and tanh-epyc9v45-2026-11-29.txt: the
  scalar loop and the vector arm of tanh as it was, before its non-finite lanes were blends;
- ../../../bench/results/tanh-pair-<host>-2026-11-30.txt for the five hosts: the merged code
  against the code before it, and tanh-pair-epyc7763-2026-11-29.txt, the first form of the fix;
- data/frame-position-sweep-off*-launch*.txt and data/frame-position-counters.txt:
  frame-position.c's sweeps and counters (collect.sh collects them).

The page-boundary figure is a diagram whose numbers (4096, 768, 32, 64) are the program's.
"""

import math
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import figures as base  # noqa: E402  (the first post's figures.py, for its drawing)

base.OUT = HERE / "img"
base.OUT.mkdir(exist_ok=True)
DATA = HERE / "data"
RESULTS = HERE.parent.parent.parent / "bench" / "results"
Fig, M, IW, W = base.Fig, base.M, base.IW, base.W
BLUE_F, BLUE_S, BLUE_T = base.BLUE_F, base.BLUE_S, base.BLUE_T
ORANGE_F, ORANGE_S, ORANGE_T = base.ORANGE_F, base.ORANGE_S, base.ORANGE_T
GREY, INK, LINE = base.GREY, base.INK, base.LINE
MIXED = "#f4bf8c"

HOSTS = [("epyc7763", "AMD EPYC 7763", "AVX2, 256 bits"),
         ("epyc9v45", "AMD EPYC 9V45", "AVX-512, 512 bits"),
         ("xeon8573c", "Intel Xeon 8573C", "AVX-512, 512 bits"),
         ("xeon6973p", "Intel Xeon 6973P-C", "AVX-512, 512 bits"),
         ("neoversen2", "Arm Neoverse N2", "NEON/SVE, 128 bits")]


# --- data -------------------------------------------------------------------------------------

def first_run(text):
    """The first run's part of a results file with a run and its re-run."""
    i = text.find("\n# Run 2 of 2 of this file:")
    return text if i < 0 else text[:i]


def minimum_rows(path):
    """{(row, inputs): minimum ns/op} from the file's min/avg/max table (the first run's)."""
    rows = {}
    for line in first_run(path.read_text()).splitlines():
        m = re.match(r"# TanhBenchmark\.(\w+)\s+(common|mixed)\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)\s*$", line)
        if m:
            rows.setdefault((m[1], m[2]), float(m[3]))
    return rows


def pair_rows(path):
    """{(row, inputs): (median %, best %, base median, head median)} of a pair file."""
    rows = {}
    for line in path.read_text().splitlines():
        m = re.match(r"^\s*([+-][\d.]+)%\s+([+-][\d.]+)%\s+([\d.]+)\s+([\d.]+)\s+ns/op\s+[\d.]+\s+"
                     r"TanhBenchmark\.(\w+) inputs=(common|mixed)", line)
        if m:
            rows.setdefault((m[5], m[6]), (float(m[1]), float(m[2]), float(m[3]), float(m[4])))
    return rows


def sweep(off):
    """[(page offset, ratio)] over the two launches of one sweep."""
    pts = []
    for launch in (1, 2):
        text = (DATA / f"frame-position-sweep-off{off}-launch{launch}.txt").read_text()
        assert "# array address modulo 32 in this launch: 16\n" in text, "a launch at another alignment"
        for line in text.splitlines():
            if line.startswith("#") or not line.strip():
                continue
            p, o, ns, r = line.split()
            pts.append((int(o), float(r)))
    return pts


def counters():
    """{(launch, 'slow'|'fast'): {event: count}} of frame-position-counters.txt."""
    out, key = {}, None
    for line in (DATA / "frame-position-counters.txt").read_text().splitlines():
        m = re.match(r"## launch (\d), array at page offset in \[(\d+), (\d+)\]", line)
        if m:
            key = (int(m[1]), "slow" if int(m[2]) > 2000 else "fast")
            out[key] = {}
            continue
        m = re.match(r"(cycles|ls_[\w.]+)\s+(\d+)\s*$", line)
        if m and key:
            out[key][m[1]] = int(m[2])
    return out


# --- figures ----------------------------------------------------------------------------------

def fig_symptom():
    cols = {}
    for h in ("epyc7763", "epyc9v45"):
        r = minimum_rows(RESULTS / f"tanh-{h}-2026-11-29.txt")
        cols[h] = {i: r[("scalarStrictMath", i)] / r[("finishPreferred", i)] for i in ("common", "mixed")}
    assert 0.9 < cols["epyc7763"]["common"] < 1.0 and cols["epyc9v45"]["common"] > 2.9, cols
    f = Fig("symptom", "The same code, a different machine",
            "tanh's vector arm against a plain loop of StrictMath.tanh, by minimum time: before the fix.",
            "On the AMD EPYC 7763 (AVX2) the vector arm of tanh ran at "
            f"{cols['epyc7763']['common']:.2f} times the scalar loop's speed on common data and "
            f"{cols['epyc7763']['mixed']:.2f} on mixed data; on the AMD EPYC 9V45 (AVX-512) it ran at "
            f"{cols['epyc9v45']['common']:.2f} and {cols['epyc9v45']['mixed']:.2f}.")
    y = f.header()
    f.rect(M, y, 22, 14, ORANGE_S, ORANGE_S, rx=3, sw=0)
    f.text(M + 30, y + 13, "common data (no lane is special)", size=15)
    f.rect(M + 270, y, 22, 14, MIXED, MIXED, rx=3, sw=0)
    f.text(M + 300, y + 13, "mixed data", size=15)
    y += 40
    top = 3.4
    x0 = M + 150
    bw = IW - 150 - 56
    one = x0 + bw / top
    for h, label, isa in HOSTS[:2]:
        f.text(M, y + 22, label, size=16, weight=700)
        f.text(M, y + 40, isa, size=14, fill=GREY)
        for k, (inputs, col) in enumerate((("common", ORANGE_S), ("mixed", MIXED))):
            v = cols[h][inputs]
            f.rect(x0, y + 4 + k * 22, max(2, bw * v / top), 17, col, col, rx=3, sw=0)
            f.text(x0 + bw * v / top + 8, y + 18 + k * 22, f"{v:.2f}×", size=15, weight=700)
        y += 62
    f.add(f'<line x1="{one:.1f}" y1="{y - 130:.1f}" x2="{one:.1f}" y2="{y - 4:.1f}" stroke="{INK}" '
          f'stroke-width="2" stroke-dasharray="5 4"/>')
    f.text(one, y + 14, "1× = the scalar loop's speed", size=14, weight=700, anchor="middle")
    y += 40
    y = f.caption(y, "The scalar loop's minimum time over the vector arm's, per row, from one run each "
                     "(tanh-epyc7763-2026-11-29.txt and tanh-epyc9v45-2026-11-29.txt): the vector arm "
                     "at the host's preferred species, 256 bits on the first, 512 on the second. "
                     "Below 1× the vector code is slower than not using vectors at all.")
    f.write(y)


def fig_sweep():
    p8, p0 = sweep(8), sweep(0)
    allp = p8 + p0
    slow = [o for o, r in allp if r > 1.05]
    assert min(slow) == 3344 and max(slow) == 4080, (min(slow), max(slow))
    quiet = max(r for o, r in allp if o < 3328)
    assert quiet < 1.02, f"a slow position below the straddle: {quiet}"
    quiet_pct = f"{100 * (quiet - 1):.1f}"
    top = max(r for o, r in allp)
    f = Fig("frame-sweep", "Moving a frame down the stack",
            "One C kernel, no JVM: its time at 128 page offsets, 32 bytes apart, each measured four times.",
            f"The kernel's time is within {quiet_pct}% of the fastest at every position whose 768-byte "
            f"array fits in its page, and up to {100 * (top - 1):.0f}% slower at every position where "
            "it reaches past the page's end, from page offset 3344 to 4080.")
    y = f.header()
    cx0, cx1 = M + 44, M + IW - 8
    cy0, cy1 = y + 12, y + 210          # the plot's top and bottom
    lo, hi = 1.0, 1.2

    def px(o):
        return cx0 + (cx1 - cx0) * o / 4096

    def py(r):
        return cy1 - (cy1 - cy0) * (r - lo) / (hi - lo)

    f.rect(px(3328), cy0, px(4096) - px(3328), cy1 - cy0, ORANGE_F, ORANGE_F, rx=0, sw=0)
    for r in (1.0, 1.05, 1.1, 1.15, 1.2):
        f.add(f'<line x1="{cx0}" y1="{py(r):.1f}" x2="{cx1}" y2="{py(r):.1f}" stroke="{LINE}" stroke-width="1"/>')
        f.text(cx0 - 6, py(r) + 5, f"{r:.2f}", size=14, fill=GREY, anchor="end")
    for o in (0, 1024, 2048, 3072, 4096):
        f.text(px(o), cy1 + 20, str(o), size=14, fill=GREY, anchor="middle")
    for o, r in sorted(set(p0)):
        f.add(f'<circle cx="{px(o):.1f}" cy="{py(r):.1f}" r="3.2" fill="none" stroke="{BLUE_S}" stroke-width="1.4"/>')
    for o, r in sorted(set(p8)):
        f.add(f'<circle cx="{px(o):.1f}" cy="{py(r):.1f}" r="2.2" fill="{ORANGE_S}"/>')
    f.text(px(1600), py(1.02) - 4, "fits in the page: 1.00", size=15, fill=GREY, anchor="middle")
    f.text(px(3712), py(1.19), "the array reaches", size=14, weight=700, fill=ORANGE_T, anchor="middle")
    f.text(px(3712), py(1.19) + 16, "the next page", size=14, weight=700, fill=ORANGE_T, anchor="middle")
    f.text((cx0 + cx1) / 2, cy1 + 42, "page offset of the array's first byte (bytes)", size=15, anchor="middle")
    y = cy1 + 62
    f.add(f'<circle cx="{M + 8}" cy="{y}" r="3.2" fill="none" stroke="{BLUE_S}" stroke-width="1.4"/>')
    f.text(M + 20, y + 5, "slots at 16 mod 32", size=14)
    f.add(f'<circle cx="{M + 190}" cy="{y}" r="2.2" fill="{ORANGE_S}"/>')
    f.text(M + 202, y + 5, "slots at 24 mod 32", size=14)
    y += 28
    y = f.caption(y, "Ratio to the fastest position, the minimum of seven passes, two launches of "
                     "each variant pinned to one Zen 5 core (data/frame-position-sweep-off*-launch*.txt). "
                     "Both variants and both launches show the same positions slow: "
                     f"{len(set(slow))} page offsets, the band between 3344 and 4080; every other "
                     f"position is within {quiet_pct}% of the fastest.")
    f.write(y)


def fig_counters():
    c = counters()
    assert len(c) == 4 and all(len(v) == 5 for v in c.values()), c
    rows = [("cycles", "cycles (the time)"),
            ("ls_misal_loads.ma4k", "loads that cross a 4 KiB page"),
            ("ls_misal_loads.ma64", "loads that cross a 64-byte cache line"),
            ("ls_bad_status2.stli_other", "store-to-load forwarding failures"),
            ("ls_stlf", "store-to-load forwards that worked")]
    slow = {e: sum(c[(l, "slow")][e] for l in (1, 2)) / 2 for e, _ in rows}
    fast = {e: sum(c[(l, "fast")][e] for l in (1, 2)) / 2 for e, _ in rows}
    assert slow["ls_misal_loads.ma4k"] > 1000 * fast["ls_misal_loads.ma4k"]
    assert abs(slow["ls_bad_status2.stli_other"] / fast["ls_bad_status2.stli_other"] - 1) < 0.01

    def short(v):
        for div, unit in ((1e9, "G"), (1e6, "M"), (1e3, "K")):
            if v >= div:
                return f"{v / div:.2f} {unit}" if div >= 1e9 else f"{v / div:.1f} {unit}"
        return f"{v:.0f}"

    f = Fig("counters", "What moved, and what did not",
            "The same kernel at a fast and at a slow frame position, with the CPU's own counters.",
            "At the slow position the kernel took "
            f"{100 * (slow['cycles'] / fast['cycles'] - 1):.0f}% more cycles and made "
            f"{slow['ls_misal_loads.ma4k'] / 1e6:.0f} million page-crossing loads against "
            f"{fast['ls_misal_loads.ma4k']:.0f}; its store-to-load forwarding failures and forwards "
            "did not change.")
    y = f.header()
    for e, label in rows:
        ratio = slow[e] / fast[e]
        moved = ratio > 1.02
        if moved:
            f.rect(M - 6, y - 4, IW + 12, 52, ORANGE_F, ORANGE_F, rx=6, sw=0)
        f.text(M, y + 15, label, size=15, weight=700 if moved else 400)
        f.text(M, y + 38, "fast", size=14, fill=GREY)
        f.text(M + 100, y + 38, short(fast[e]), size=15, mono=True, anchor="end")
        f.text(M + 150, y + 38, "slow", size=14, fill=GREY)
        f.text(M + 250, y + 38, short(slow[e]), size=15, mono=True, anchor="end")
        if ratio >= 1000:      # the fast side is a count of a few thousand: it varies between launches
            txt = "over " + f"{10 ** int(math.log10(ratio)):,}×".replace(",", " ")
        else:
            txt = f"{ratio:.2f}×"
        f.text(M + IW, y + 38, txt, size=17, mono=True, weight=700, fill=ORANGE_T if moved else GREY,
               anchor="end")
        y += 62
    y = f.caption(y, "perf stat over 30,000 calls of the kernel (data/frame-position-counters.txt), the "
                     "mean of two launches, the array starting at page offset 0xf10 (slow) or 0x510 "
                     "(fast), AMD Zen 5. K, M and G are thousands, millions and billions of events. "
                     f"The kernel is slower by {100 * (slow['cycles'] / fast['cycles'] - 1):.0f}%; "
                     "the loads that cross a page or a line rose, and forwarding did not change.")
    f.write(y)


def fig_boundary():
    f = Fig("page-boundary", "Why a position can matter",
            "A diagram, zoomed on a page's end: the same array of 24 slots of 32 bytes, 8 bytes in, at two positions.",
            "A 4 KiB page ends at byte 4096. An array whose 24 slots of 32 bytes start 8 bytes into it, "
            "at page offset 3296, ends inside the page. One at page offset 3856 has slots in the next "
            "page, and the slot from byte 4088 to 4119 crosses the boundary itself.")
    y = f.header()
    lo, hi = 3200, 4700
    x0, x1 = M + 4, M + IW - 4
    scale = (x1 - x0) / (hi - lo)
    edge = x0 + (4096 - lo) * scale
    top = y + 4
    f.text(edge - 8, top + 12, "page n", size=15, fill=GREY, anchor="end")
    f.text(edge + 8, top + 12, "page n + 1", size=15, fill=GREY)

    def band(label, start, yy):
        f.text(M, yy - 8, label, size=15, weight=700)
        f.rect(x0, yy, x1 - x0, 40, "#ffffff", "#c9c9c9", rx=4, sw=1.5)
        crossing = None
        for j in range(24):
            a = start + 8 + j * 32      # the slots start 8 bytes into the array (-DOFF=8)
            if a < 4096 < a + 32:
                crossing = (a, j)
            fill = ORANGE_S if a < 4096 < a + 32 else (BLUE_F if a + 32 <= 4096 else "#cfd9ee")
            stroke = ORANGE_T if a < 4096 < a + 32 else BLUE_S
            f.rect(x0 + (a - lo) * scale + 0.3, yy + 5, 32 * scale - 0.6, 30, fill, stroke, rx=1,
                   sw=1.8 if a < 4096 < a + 32 else 0.7)
        return crossing

    yy = top + 44
    band("array at 3296: inside the page", 3296, yy)
    yy += 78
    crossing = band("array at 3856: into the next page", 3856, yy)
    assert crossing == (4088, 7), crossing
    for by in (top + 44, yy):
        f.add(f'<line x1="{edge:.1f}" y1="{by - 2:.1f}" x2="{edge:.1f}" y2="{by + 42:.1f}" stroke="{INK}" '
              f'stroke-width="2" stroke-dasharray="5 4"/>')
    f.add(f'<line x1="{edge:.1f}" y1="{top + 16:.1f}" x2="{edge:.1f}" y2="{top + 38:.1f}" stroke="{INK}" '
          f'stroke-width="2" stroke-dasharray="5 4"/>')
    f.add(f'<line x1="{edge:.1f}" y1="{yy + 42:.1f}" x2="{edge:.1f}" y2="{yy + 58:.1f}" stroke="{INK}" '
          f'stroke-width="2" stroke-dasharray="5 4"/>')
    f.text(edge, yy + 72, "byte 4096: the page's end", size=15, weight=700, anchor="middle")
    f.text(edge, yy + 92, "the orange slot, bytes 4088 to 4119,", size=14, fill=ORANGE_T, weight=700,
           anchor="middle")
    f.text(edge, yy + 110, "has 8 bytes in one page and 24 in the next", size=14, fill=ORANGE_T, weight=700,
           anchor="middle")
    y = yy + 130
    y = f.caption(y, "Scale: 1,500 bytes across; the slots start 8 bytes into the array, as in the counters' "
                     "run (frame-position.c compiled with -DOFF=8). Each square is one 32-byte vector slot; "
                     "the orange one is a single vector access whose bytes lie in two pages, and in two "
                     "64-byte cache lines. The variant with 16-aligned slots shows the same slow positions. "
                     "AMD's Zen 5 optimization guide says that operations misaligned across a 4 Kbyte "
                     "boundary 'will in some cases incur additional significant penalties' (section 2.6.2).")
    f.write(y)


def fig_fix():
    data, counted = {}, {}
    for h, label, isa in HOSTS:
        r = pair_rows(RESULTS / f"tanh-pair-{h}-2026-11-30.txt")
        data[h] = {i: r[("finishPreferred", i)][0] for i in ("common", "mixed")}
        counted[h] = {i: abs(r[("finishPreferred", i)][0]) >= 10 and abs(r[("finishPreferred", i)][1]) >= 10
                      and (r[("finishPreferred", i)][0] > 0) == (r[("finishPreferred", i)][1] > 0)
                      for i in ("common", "mixed")}
    assert data["epyc7763"]["common"] > 50 and data["neoversen2"]["common"] < 0, data
    f = Fig("fix", "What the fix did, on five CPUs",
            "tanh with its infinities and NaNs as blends, against the code before: the change in time, by pair.",
            "Common data: " + ", ".join(f"{lab} {data[h]['common']:+.1f}%" for h, lab, _ in HOSTS) +
            ". Mixed data: " + ", ".join(f"{lab} {data[h]['mixed']:+.1f}%" for h, lab, _ in HOSTS) + ".")
    y = f.header()
    f.rect(M, y, 22, 14, ORANGE_S, ORANGE_S, rx=3, sw=0)
    f.text(M + 30, y + 13, "common data", size=15)
    f.rect(M + 150, y, 22, 14, MIXED, MIXED, rx=3, sw=0)
    f.text(M + 180, y + 13, "mixed data (some rare lanes)", size=15)
    y += 36
    lo, hi = -10.0, 60.0
    x0, x1 = M + 150, M + IW - 40
    zero = x0 + (x1 - x0) * (0 - lo) / (hi - lo)
    y_top = y

    def px(v):
        return x0 + (x1 - x0) * (v - lo) / (hi - lo)

    for h, label, isa in HOSTS:
        f.text(M, y + 20, label, size=15, weight=700)
        f.text(M, y + 38, isa, size=13, fill=GREY)
        for k, (inputs, col) in enumerate((("common", ORANGE_S), ("mixed", MIXED))):
            v = data[h][inputs]
            a, b = sorted((px(0), px(v)))
            f.rect(a, y + 4 + k * 20, max(2, b - a), 15, col, col, rx=2, sw=0)
            tx = px(max(v, 0)) + 7
            f.text(tx, y + 17 + k * 20, f"{v:+.1f}%" + (" ●" if counted[h][inputs] else ""), size=14,
                   weight=700)
        y += 54
    f.add(f'<line x1="{zero:.1f}" y1="{y_top - 4:.1f}" x2="{zero:.1f}" y2="{y - 6:.1f}" stroke="{INK}" '
          f'stroke-width="2"/>')
    f.text(zero, y + 12, "no change", size=14, weight=700, anchor="middle")
    f.text(zero + 60, y + 12, "faster →", size=14, fill=GREY, anchor="start")
    f.text(zero - 60, y + 12, "← slower", size=14, fill=GREY, anchor="end")
    y += 38
    y = f.caption(y, "Median of five alternating rounds of the code before against the code after, at the "
                     "host's preferred species (the row finishPreferred), from the pair files "
                     "tanh-pair-<host>-2026-11-30.txt. A dot marks a change of 10% or more by both the "
                     "median and the best round, the pair's rule; the other changes are no direction "
                     "by that rule. No preferred-species row is slower by 10%.")
    f.write(y)


def fig_price():
    first = pair_rows(RESULTS / "tanh-pair-epyc7763-2026-11-29.txt")
    final = pair_rows(RESULTS / "tanh-pair-epyc7763-2026-11-30.txt")
    a = {i: first[("finishPreferred", i)][0] for i in ("common", "mixed")}
    b = {i: final[("finishPreferred", i)][0] for i in ("common", "mixed")}
    assert a["common"] > 60 and 50 < b["common"] < 60 and b["mixed"] < 0, (a, b)
    f = Fig("price", "What it cost to stop trusting the CPU",
            "The EPYC 7763, the host that showed the problem: the first form of the fix and the one that shipped.",
            f"Common data: the first form {a['common']:+.1f}%, the final form {b['common']:+.1f}%. "
            f"Mixed data: {a['mixed']:+.1f}% and {b['mixed']:+.1f}%.")
    y = f.header()
    lo, hi = -10.0, 70.0
    x0, x1 = M + 190, M + IW - 40

    def px(v):
        return x0 + (x1 - x0) * (v - lo) / (hi - lo)

    y_top = y
    for label, sub, vals in (("first form", "infinities by a vector divide, NaNs by the CPU", a),
                             ("shipped form", "infinities as constants, NaNs by integer bits", b)):
        f.text(M, y + 20, label, size=15, weight=700)
        for k, (inputs, col) in enumerate((("common", ORANGE_S), ("mixed", MIXED))):
            v = vals[inputs]
            lo_, hi_ = sorted((px(0), px(v)))
            f.rect(lo_, y + 4 + k * 20, max(2, hi_ - lo_), 15, col, col, rx=2, sw=0)
            f.text(px(v) + (7 if v >= 0 else -7), y + 17 + k * 20, f"{v:+.1f}%", size=14, weight=700,
                   anchor="start" if v >= 0 else "end")
        f.para(M, y + 40, sub, size=12, fill=GREY, maxw=180, lh=15)
        y += 74
    f.add(f'<line x1="{px(0):.1f}" y1="{y_top - 4:.1f}" x2="{px(0):.1f}" y2="{y - 10:.1f}" stroke="{INK}" stroke-width="2"/>')
    y += 8
    y = f.caption(y, "tanh-pair-epyc7763-2026-11-29.txt (the first form, the code of an early commit) and "
                     "tanh-pair-epyc7763-2026-11-30.txt (the merged code); orange is common data, light "
                     "orange mixed data. About ten points of the first form's common-data gain are gone in "
                     "the shipped form, which changed the infinities (constants for the divide) and the NaN "
                     "lanes (integer operations) together; the files do not say which change cost them.")
    f.write(y)


if __name__ == "__main__":
    fig_symptom()
    fig_boundary()
    fig_sweep()
    fig_counters()
    fig_fix()
    fig_price()
    print("wrote", ", ".join(sorted(p.name for p in (HERE / "img").glob("*.svg"))))
