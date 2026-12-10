"""jpat.py - how much render-thread CPU per frame is spent under frames matching a regex, per dump and context group.

Answers: "how expensive is <feature> per frame in each context, and in which methods?"
For each dump: per group, est. us/frame of samples whose stack contains a frame whose short name ('Class.method')
matches REGEX, plus the 6 heaviest matching frames (inclusive us/frame each). Groups with no hit are omitted.
us/frame are calibrated per dump by default (proflib.calibrate, printed at the top); --raw = 1 sample per
executionPeriodMs (the scratch-era numbers).

example:
  python -I tools/prof/jpat.py 1208-172616,1209-231850 'RetainedHudCache|computeFingerprint'
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import re  # noqa: E402
from collections import defaultdict  # noqa: E402

import proflib  # noqa: E402
from proflib import short  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jpat.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('runs', help="dump id(s), comma separated (each reported separately)")
    ap.add_argument('regex', help="regex matched against short frame names 'Class.method'")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    proflib.add_calib_args(ap)
    a = ap.parse_args(argv)
    d, tdir = proflib.resolve_dir(a), proflib.resolve_tsv_dir(a)
    runs = proflib.split_ids([a.runs])
    rx = re.compile(a.regex)
    proflib.print_calibration(runs, d, tdir, a.raw, a.java)
    for n in runs:
        secctx, frames, ts = proflib.load_windows(d, n)
        hit = defaultdict(int)
        which = defaultdict(lambda: defaultdict(int))
        for w, g, st in proflib.iter_samples(n, d, tdir, secctx, ts, a.java, a.raw):
            m = [short(f) for f in st.split(';') if rx.search(short(f))]
            if m:
                hit[g] += w
                for f in set(m):
                    which[g][f] += w
        print(f"== {n}")
        for g in sorted(frames, key=lambda x: -frames[x]):
            if g == 'ALL':
                continue
            if hit[g]:
                # name breaks ties: set() order is hash-seeded, so the scratch version reordered equal values per run
                top = sorted(which[g].items(), key=lambda x: (-x[1], x[0]))[:6]
                print(f"   {g:7} frames={frames[g]:7d}  {hit[g]/frames[g]*1000:7.2f} us/frame   " + ", ".join(f"{k}={v/frames[g]*1000:.2f}" for k, v in top))


if __name__ == '__main__':
    main()
