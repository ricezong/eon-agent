#!/usr/bin/env python3
"""Rough SVG self-check for agent-engine teaching figures (STYLE.md §9).

Checks per file:
  1. XML parses.
  2. viewBox width 960-1000, width/height match.
  3. every text font-size >= 13.
  4. texts with data-box stay inside that node rect (conservative width estimate).
  5. free texts stay inside canvas.
  6. text-text bbox overlap area == 0 (pairwise, > 1 px^2 flagged).
  7. node-node partial overlap == 0 (full containment allowed).
  8. flow segments do not cross node interiors (group containers skipped).
  9. flow segments do not cross text bboxes.
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

NS = "{http://www.w3.org/2000/svg}"
EPS = 0.5

CJK_EXTRA = set("→←↑↓·—…①②③④⑤⑥「」『』“”‘’")


def char_w(ch, fs):
    o = ord(ch)
    if 0x4E00 <= o <= 0x9FFF or 0x3000 <= o <= 0x303F or 0xFF00 <= o <= 0xFFEF:
        return fs
    if ch in CJK_EXTRA:
        return fs
    return fs * 0.62


def text_bbox(t):
    x = float(t.get("x", "0"))
    y = float(t.get("y", "0"))
    fs = float(t.get("font-size", "13"))
    s = "".join(t.itertext())
    w = sum(char_w(c, fs) for c in s)
    anchor = t.get("text-anchor", "start")
    if anchor == "middle":
        x0 = x - w / 2
    elif anchor == "end":
        x0 = x - w
    else:
        x0 = x
    return (x0, y - fs * 0.82, x0 + w, y + fs * 0.22, s, fs)


def inter_area(a, b):
    x0 = max(a[0], b[0]); y0 = max(a[1], b[1])
    x1 = min(a[2], b[2]); y1 = min(a[3], b[3])
    if x1 <= x0 or y1 <= y0:
        return 0.0
    return (x1 - x0) * (y1 - y0)


def contains(outer, inner, tol=1.0):
    return (outer[0] - tol <= inner[0] and outer[1] - tol <= inner[1]
            and outer[2] + tol >= inner[2] and outer[3] + tol >= inner[3])


def seg_rect_hit(p, q, r):
    """True if open segment pq intersects rect interior shrunk by 2px."""
    x0, y0, x1, y1 = r[0] + 2, r[1] + 2, r[2] - 2, r[3] - 2
    if x1 <= x0 or y1 <= y0:
        return False
    # Liang-Barsky clipping
    dx = q[0] - p[0]; dy = q[1] - p[1]
    t0, t1 = 0.0, 1.0
    for pv, qv in ((-dx, p[0] - x0), (dx, x1 - p[0]), (-dy, p[1] - y0), (dy, y1 - p[1])):
        if abs(pv) < 1e-9:
            if qv < 0:
                return False
        else:
            t = qv / pv
            if pv < 0:
                t0 = max(t0, t)
            else:
                t1 = min(t1, t)
            if t0 > t1:
                return False
    return 0.0 < t0 < 1.0 or 0.0 < t1 < 1.0 or (t0 == 0.0 and t1 == 1.0)


def seg_bbox_hit(p, q, b, pad=1.0):
    return seg_rect_hit(p, q, (b[0] - pad, b[1] - pad, b[2] + pad, b[3] + pad))


def parse_path(d):
    """Return list of segments for M/L/H/V (absolute only, as used in figures)."""
    toks = d.replace(",", " ").split()
    i, x, y = 0, 0.0, 0.0
    segs = []
    while i < len(toks):
        c = toks[i]
        if c in ("M", "L"):
            x, y = float(toks[i + 1]), float(toks[i + 2])
            i += 3
        elif c == "H":
            x = float(toks[i + 1]); i += 2
        elif c == "V":
            ny = float(toks[i + 1]); i += 2
            segs.append(((x, y), (x, ny)))
            y = ny
        else:
            raise ValueError("unsupported path token: " + c)
    return segs


def check(path):
    errors = []
    root = ET.parse(path).getroot()
    vb = root.get("viewBox", "").split()
    W, H = float(vb[2]), float(vb[3])
    if not (960 <= W <= 1000):
        errors.append(f"viewBox width {W} outside 960-1000")
    if float(root.get("width", "0")) != W or float(root.get("height", "0")) != H:
        errors.append("width/height mismatch with viewBox")

    rects = {}
    groups = set()
    for r in root.iter(NS + "rect"):
        rid = r.get("id")
        if not rid:
            continue
        cls = r.get("class", "")
        box = (float(r.get("x")), float(r.get("y")),
               float(r.get("x")) + float(r.get("width")),
               float(r.get("y")) + float(r.get("height")))
        rects[rid] = box
        if "group" in cls.split():
            groups.add(rid)

    texts = []
    for t in root.iter(NS + "text"):
        b = text_bbox(t)
        if b[5] < 13:
            errors.append(f"font-size {b[5]} < 13: {b[4][:30]}")
        if not (0 <= b[0] and b[2] <= W and 0 <= b[1] and b[3] <= H):
            errors.append(f"text outside canvas: {b[4][:40]!r} bbox={tuple(round(v,1) for v in b[:4])}")
        db = t.get("data-box")
        if db:
            if db not in rects:
                errors.append(f"data-box {db} has no rect")
            elif not contains(rects[db], b):
                errors.append(f"text overflows {db}: {b[4][:40]!r} "
                              f"bbox={tuple(round(v,1) for v in b[:4])} rect={rects[db]}")
        texts.append((b, db))

    # text-text overlaps
    for i in range(len(texts)):
        for j in range(i + 1, len(texts)):
            a, b = texts[i][0], texts[j][0]
            if inter_area(a, b) > 1.0:
                errors.append(f"text overlap: {a[4][:24]!r} vs {b[4][:24]!r}")

    # node-node partial overlaps
    ids = list(rects)
    for i in range(len(ids)):
        for j in range(i + 1, len(ids)):
            a, b = rects[ids[i]], rects[ids[j]]
            if inter_area(a, b) > 1.0 and not (contains(a, b) or contains(b, a)):
                errors.append(f"node overlap: {ids[i]} vs {ids[j]}")

    # flow vs nodes / texts
    flows = [p for p in root.iter(NS + "path") if "flow" in p.get("class", "").split()]
    for p in flows:
        for seg in parse_path(p.get("d", "")):
            hit_ids = [rid for rid, r in rects.items() if rid not in groups and seg_rect_hit(seg[0], seg[1], r)]
            if hit_ids:
                errors.append(f"flow {p.get('d')} crosses nodes {hit_ids}")
            for b, _ in texts:
                if seg_bbox_hit(seg[0], seg[1], b):
                    errors.append(f"flow {p.get('d')} crosses text {b[4][:30]!r}")

    node_count = len(rects)
    print(f"{Path(path).name}: {int(W)}x{int(H)}, nodes={node_count}, texts={len(texts)}, "
          f"flows={len(flows)}, errors={len(errors)}")
    for e in errors:
        print("  - " + e)
    return errors


def main():
    files = sys.argv[1:]
    if not files:
        files = sorted(str(p) for p in Path(".").glob("docs/assets/1[234]-*.svg"))
    total = 0
    for f in files:
        total += len(check(f))
    print(f"TOTAL ERRORS: {total}")
    sys.exit(1 if total else 0)


if __name__ == "__main__":
    main()
