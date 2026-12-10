"""pkgs.py - package-level inclusive samples and Mixin handler mod ids for one JfrAgg TSV.

Answers: "which mods / packages are on the render thread's stacks at all, and whose Mixin handlers show up?"
packages = first 3 package segments, counted once per sample (inclusive), top 45; mixin ids = the mod id segment of
handler$/wrap*/modify*/redirect*/localvar* method names, top 20. Raw sample counts (not us/frame).

examples:
  python -I tools/prof/pkgs.py 1209-231850
  python -I tools/prof/pkgs.py path/to/cpu-1209-231850.tsv
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
from collections import Counter  # noqa: E402

import proflib  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='pkgs.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('tsv', help="TSV path, or a dump id (-> cached cpu-<id>.tsv, built if missing)")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    a = ap.parse_args(argv)
    path = a.tsv
    if not os.path.exists(path) and proflib.DUMP_ID.fullmatch(proflib.norm_id(path)):
        path, _ = proflib.ensure_tsv(proflib.norm_id(path), proflib.resolve_dir(a), proflib.resolve_tsv_dir(a), java=a.java)
    pk = Counter()
    mixin = Counter()
    for w, _, st in proflib.iter_tsv(path):
        seen = set()
        for f in st.split(';'):
            cls, _, m = f.rpartition('.')
            parts = cls.split('.')
            p = '.'.join(parts[:3])
            if p not in seen:
                pk[p] += w
                seen.add(p)
            if '$' in m and ('handler$' in m or 'wrap' in m.lower() or 'modify' in m.lower() or 'redirect' in m.lower() or 'localvar' in m.lower()):
                mid = m.split('$')
                if len(mid) > 2:
                    mixin[mid[2]] += w
    print("packages (inclusive samples):")
    for k, v in pk.most_common(45):
        print(f"  {v:7d} {k}")
    print("mixin handler mod ids:")
    for k, v in mixin.most_common(20):
        print(f"  {v:7d} {k}")


if __name__ == '__main__':
    main()
