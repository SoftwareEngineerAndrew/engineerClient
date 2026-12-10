"""jdiff.py - per-method JFR CPU diff between baseline dump(s) and a new dump, per context group.

Answers: "which methods got more / less expensive per frame in DC / HUB / ... between build A and build B?"
Numbers are est. Java us/frame = render-thread samples x ms-per-sample / window frames of that group, where
ms-per-sample is calibrated per dump (proflib.calibrate: ~2.0-2.2 ms on this machine, printed at the top); --raw
uses the nominal executionPeriodMs (1 sample = 1 ms), i.e. the scratch-era numbers.
Baselines are pooled (samples summed, frames summed). Rows sorted by delta; then the 15 biggest decreases.

metric:
  inc    inclusive: every sample with the method anywhere on the stack
  outer  outermost (root-most) mod frame of each sample ('<no mod frame>' if none)
  inner  innermost (leaf-most) mod frame of each sample
  self   leaf frame (self time)
groups: DC HUB DH PI CLICK SCREEN LOAD OTHER ALL, BOSS once windows carry ctxGroup (proflib.load_windows; OTHER/ALL include samples in seconds that have no
window line, see the [PROF][COVERAGE] stderr line).

example:
  python -I tools/prof/jdiff.py 1208-172616,1208-174745 1209-231850 DC,HUB inc 40
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
from collections import defaultdict  # noqa: E402

import proflib  # noqa: E402
from proflib import is_mod, short  # noqa: E402


def load(n, d, tsv_dir, java=None, raw=False):
    secctx, frames, ts = proflib.load_windows(d, n)
    inc = defaultdict(lambda: defaultdict(int))
    outer = defaultdict(lambda: defaultdict(int))
    inner = defaultdict(lambda: defaultdict(int))
    self_ = defaultdict(lambda: defaultdict(int))
    tot = defaultdict(int)
    for w, g, st in proflib.iter_samples(n, d, tsv_dir, secctx, ts, java, raw):
        fr = st.split(';')
        for gg in (g, 'ALL'):
            tot[gg] += w
            for f in set(fr):
                inc[gg][short(f)] += w
            o = next((f for f in fr if is_mod(f)), None)
            outer[gg][short(o) if o else '<no mod frame>'] += w
            i = next((f for f in reversed(fr) if is_mod(f)), None)
            inner[gg][short(i) if i else '<no mod frame>'] += w
            self_[gg][short(fr[-1])] += w
    scale = proflib.sample_scale(n, d, tsv_dir, raw, java)[0]
    return dict(frames=frames, inc=inc, outer=outer, inner=inner, self=self_, tot=tot, scale=scale if raw else round(scale, 3))


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jdiff.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('base', help="baseline dump id(s), comma separated (pooled)")
    ap.add_argument('new', help="new dump id")
    ap.add_argument('groups', help="comma separated context groups, e.g. DC,HUB,ALL")
    ap.add_argument('metric', choices=('inc', 'outer', 'inner', 'self'), help="attribution, see above")
    ap.add_argument('topn', nargs='?', type=int, default=40, help="rows of biggest increases (default 40)")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    proflib.add_calib_args(ap)
    a = ap.parse_args(argv)
    d, tdir = proflib.resolve_dir(a), proflib.resolve_tsv_dir(a)
    base_names = proflib.split_ids([a.base])
    new = proflib.norm_id(a.new)
    groups = a.groups.split(',')
    metric = a.metric
    topn = a.topn
    proflib.print_calibration(base_names + [new], d, tdir, a.raw, a.java)
    B = [load(n, d, tdir, a.java, a.raw) for n in base_names]
    N = load(new, d, tdir, a.java, a.raw)
    scales = '/'.join(str(x['scale']) for x in B + [N]) if not a.raw else '/'.join(str(p) for p in sorted({x['scale'] for x in B + [N]}))
    label = f"1 sample ~ {scales} ms" if a.raw else f"calibrated, 1 sample ~ {scales} ms (base.../new)"
    for g in groups:
        bf = sum(b['frames'][g] for b in B)
        nf = N['frames'][g]
        if not bf or not nf:
            print("skip", g)
            continue
        bt = sum(b['tot'][g] for b in B)
        print(f"\n######## group={g} metric={metric} baseFrames={bf} newFrames={nf} baseSamples/frame={bt/bf*1000:.1f}us newSamples/frame={N['tot'][g]/nf*1000:.1f}us")
        keys = set(N[metric][g])
        for b in B:
            keys.update(b[metric][g])
        rows = []
        for k in keys:
            bv = sum(b[metric][g].get(k, 0) for b in B) / bf * 1000
            nv = N[metric][g].get(k, 0) / nf * 1000
            rows.append((nv - bv, bv, nv, k))
        rows.sort(reverse=True)
        print(f"{'delta_us':>9} {'base_us':>8} {'new_us':>8}  method   (est. us/frame, {label})")
        for dl, bv, nv, k in rows[:topn]:
            print(f"{dl:9.2f} {bv:8.2f} {nv:8.2f}  {k}")
        print("  ... biggest decreases:")
        for dl, bv, nv, k in sorted(rows)[:15]:
            print(f"{dl:9.2f} {bv:8.2f} {nv:8.2f}  {k}")


if __name__ == '__main__':
    main()
