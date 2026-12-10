"""jfrschema.py - shape of aeterna-prof-<id>.jfr-summary.json (keys, types, sizes, first list item) to depth 3.

Answers: "what does ProfJfr's off-thread JFR summary contain in this build?" (sampling config, render-thread totals,
GC, top alloc sites/classes, CPU self/inclusive/first-mod-frame tables, locks, parks, slow compiles, VM ops).

example:
  python -I tools/prof/jfrschema.py 1209-231850
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def walk(v, path="", depth=0):
    if depth > 2:
        return
    if isinstance(v, dict):
        for k, x in v.items():
            t = type(x).__name__
            extra = f"[{len(x)}]" if isinstance(x, (list, dict)) else (f"={x}" if not isinstance(x, str) or len(x) < 80 else f"(str {len(x)})")
            print("  " * (depth + 1) + f"{k}: {t}{extra}")
            if isinstance(x, dict):
                walk(x, path + "." + k, depth + 1)
            if isinstance(x, list) and x and isinstance(x[0], dict):
                print("  " * (depth + 2) + "item0: " + json.dumps(x[0])[:300])


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jfrschema.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    D = proflib.resolve_dir(a)
    for n in proflib.split_ids(a.names):
        p = os.path.join(D, f"aeterna-prof-{n}.jfr-summary.json")
        with open(p, encoding='utf-8') as fh:
            d = json.load(fh)
        print("==", n)
        walk(d)


if __name__ == '__main__':
    main()
