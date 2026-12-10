"""jdrill.py - drill below one root method: what its samples spend time in, baseline dump(s) vs a new dump.

Answers: "X got slower in DC - which callee / leaf / mod frame under X moved?"
Each sample's stack is cut at the FIRST (root-most) frame whose short name matches PATTERN (regex on 'Class.method');
samples without a match are ignored. Values are est. us/frame = samples x ms-per-sample / group frames, calibrated
per dump by default (proflib.calibrate, printed at the top); --raw = 1 sample per executionPeriodMs (scratch numbers).

mode:
  inc     inclusive: every frame below the root (once per sample)
  child   direct child of the root ('<self>' = sample ended in the root)
  child2  first two frames below the root ('A > B')
  inner   innermost mod frame below the root (mod = class simple name seen on a mod-package frame in these TSVs)
  self    leaf frame
Prints the root's own us/frame, the top increases, then the 12 biggest decreases.

example:
  python -I tools/prof/jdrill.py 1208-172616,1208-174745 1209-231850 DC '^GameRenderer\\.render$' child 30
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import re  # noqa: E402
from collections import defaultdict  # noqa: E402

import proflib  # noqa: E402
from proflib import short  # noqa: E402

MODCLS = set()


def is_mod_s(f):
    return '$engineerclient$' in f or f.split('.')[0] in MODCLS


def load_drill(n, root_pat, mode, d, tsv_dir, java=None, raw=False):
    secctx, frames, ts = proflib.load_windows(d, n)
    agg = defaultdict(lambda: defaultdict(int))
    rootTot = defaultdict(int)
    rp = re.compile(root_pat)
    for w, g, st in proflib.iter_samples(n, d, tsv_dir, secctx, ts, java, raw):
        fr = [short(f) for f in st.split(';')]
        idx = next((i for i, f in enumerate(fr) if rp.search(f)), None)
        if idx is None:
            continue
        sub = fr[idx + 1:]
        for gg in (g, 'ALL'):
            rootTot[gg] += w
            if mode == 'inc':
                for f in set(sub):
                    agg[gg][f] += w
            elif mode == 'child':
                agg[gg][sub[0] if sub else '<self>'] += w
            elif mode == 'child2':
                agg[gg][' > '.join(sub[:2]) if sub else '<self>'] += w
            elif mode == 'inner':
                i = next((f for f in reversed(sub) if is_mod_s(f)), None)
                agg[gg][i or '<no mod frame below>'] += w
            elif mode == 'self':
                agg[gg][sub[-1] if sub else '<self>'] += w
    return frames, agg, rootTot


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jdrill.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('base', help="baseline dump id(s), comma separated (pooled)")
    ap.add_argument('new', help="new dump id")
    ap.add_argument('group', help="one context group: DC HUB DH PI CLICK SCREEN LOAD OTHER ALL (BOSS once windows carry ctxGroup)")
    ap.add_argument('pattern', help="regex matched against short frame names 'Class.method' (first match = root)")
    ap.add_argument('mode', choices=('inc', 'child', 'child2', 'inner', 'self'), help="attribution below the root")
    ap.add_argument('topn', nargs='?', type=int, default=40, help="rows of biggest increases (default 40)")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    proflib.add_calib_args(ap)
    a = ap.parse_args(argv)
    d, tdir = proflib.resolve_dir(a), proflib.resolve_tsv_dir(a)
    base = proflib.split_ids([a.base])
    new = proflib.norm_id(a.new)
    g, pat, mode, topn = a.group, a.pattern, a.mode, a.topn
    # mod class simple names for 'inner' mode: collect from the raw TSVs
    if mode == 'inner':
        for n in base + [new]:
            path, status = proflib.ensure_tsv(n, d, tdir, java=a.java)
            if status != 'cached':
                proflib.note(f"[PROF][TSV] id={n} {status}")
            for _, _, st in proflib.iter_tsv(path):
                for f in st.split(';'):
                    cls = f.rpartition('.')[0]
                    if cls.startswith(proflib.MOD_PREFIX):
                        MODCLS.add(short(f).split('.')[0])
    proflib.print_calibration(base + [new], d, tdir, a.raw, a.java)
    B = [load_drill(n, pat, mode, d, tdir, a.java, a.raw) for n in base]
    N = load_drill(new, pat, mode, d, tdir, a.java, a.raw)
    bf = sum(b[0][g] for b in B)
    nf = N[0][g]
    if not bf or not nf:
        raise SystemExit(f"no window frames for group {g} (base frames={bf}, new frames={nf})")
    brt = sum(b[2][g] for b in B) / bf * 1000
    nrt = N[2][g] / nf * 1000
    print(f"## group={g} root~/{pat}/ mode={mode}  root base={brt:.2f}us new={nrt:.2f}us per frame")
    keys = set(N[1][g])
    for b in B:
        keys.update(b[1][g])
    rows = []
    for k in keys:
        bv = sum(b[1][g].get(k, 0) for b in B) / bf * 1000
        nv = N[1][g].get(k, 0) / nf * 1000
        rows.append((nv - bv, bv, nv, k))
    rows.sort(reverse=True)
    for dl, bv, nv, k in rows[:topn]:
        print(f"{dl:8.2f} {bv:7.2f} {nv:7.2f}  {k}")
    print("  -- decreases:")
    for dl, bv, nv, k in sorted(rows)[:12]:
        print(f"{dl:8.2f} {bv:7.2f} {nv:7.2f}  {k}")


if __name__ == '__main__':
    main()
