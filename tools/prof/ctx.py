"""ctx.py - summary.json byContext side by side for several dumps, then each dump's contexts by frame count.

Answers: "how did each context (screen|area) behave per dump - frames, fps, frame/GPU times?"

example:
  python -I tools/prof/ctx.py 1208-172616 1209-231850
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='ctx.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    if not a.names:
        ap.error("need at least one dump id")
    D = proflib.resolve_dir(a)
    names = proflib.split_ids(a.names)
    data = {}
    for n in names:
        with open(os.path.join(D, f"aeterna-prof-{n}.summary.json"), encoding='utf-8') as fh:
            data[n] = json.load(fh)
    # byContext schema
    first = data[names[0]]["byContext"]
    k0 = next(iter(first))
    print("byContext entry keys:", first[k0])
    ctxs = []
    for n in names:
        for c in data[n]["byContext"]:
            if c not in ctxs:
                ctxs.append(c)
    print(f"{'context':32}" + "".join(f"{n:>34}" for n in names))
    for c in ctxs:
        row = f"{c:32}"
        for n in names:
            e = data[n]["byContext"].get(c)
            if e is None:
                row += f"{'-':>34}"
                continue
            row += f"{str({k: (round(v,2) if isinstance(v,float) else v) for k,v in e.items()}):>34}"[:34]
        print(row)
    print()
    for n in names:
        print(n)
        for c, e in sorted(data[n]["byContext"].items(), key=lambda x: -x[1].get('frames', 0)):
            print("   ", c, e)


if __name__ == '__main__':
    main()
