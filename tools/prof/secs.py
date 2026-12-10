"""secs.py - second range and per-second sample totals of JfrAgg TSVs (alignment sanity check).

Answers: "does the TSV span the session, and do its seconds line up with the windows (t-1)?" Prints min/max second,
number of distinct seconds, first 5 and last 3 (second, samples). Raw sample counts.

examples:
  python -I tools/prof/secs.py 1209-231850 1208-172616
  python -I tools/prof/secs.py path/to/cpu-1209-231850.tsv
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
from collections import Counter  # noqa: E402

import proflib  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='secs.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('tsvs', nargs='+', help="TSV paths, or dump ids (-> cached cpu-<id>.tsv, built if missing)")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    a = ap.parse_args(argv)
    for p in a.tsvs:
        if not os.path.exists(p) and proflib.DUMP_ID.fullmatch(proflib.norm_id(p)):
            p, _ = proflib.ensure_tsv(proflib.norm_id(p), proflib.resolve_dir(a), proflib.resolve_tsv_dir(a), java=a.java)
        c = Counter()
        for w, s, _ in proflib.iter_tsv(p):
            c[s] += w
        ks = sorted(c)
        print(p, "minSec", ks[0], "maxSec", ks[-1], "n", len(ks), "first5", [(k, c[k]) for k in ks[:5]], "last3", [(k, c[k]) for k in ks[-3:]])


if __name__ == '__main__':
    main()
