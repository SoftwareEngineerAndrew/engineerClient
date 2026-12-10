"""cmp1.py - GPU passes and frame phases from summary.json, one row per dump, for several dumps.

Answers: "did a GPU pass or a CPU frame phase change between these sessions?" (rows keyed by the LAST dump's passes
and phases; '-' = absent in that dump).

example:
  python -I tools/prof/cmp1.py 1208-174745 1209-231850
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def r(x, n=2):
    return round(x, n) if isinstance(x, float) else x


def main(argv=None):
    ap = argparse.ArgumentParser(prog='cmp1.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids (the last one defines the rows)")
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
    print("### gpuPasses entry keys:", list(next(iter(data[names[-1]]["gpuPasses"].values())).keys()))
    for p in data[names[-1]]["gpuPasses"]:
        print(f"-- {p}")
        for n in names:
            e = data[n]["gpuPasses"].get(p)
            if e:
                print(f"   {n}: " + " ".join(f"{k}={r(v)}" for k, v in e.items()))
    print("\n### framePhases (entry keys):", list(next(iter(data[names[-1]]["framePhases"].values())).keys()) if "framePhases" in data[names[-1]] else None)
    for ph in data[names[-1]].get("framePhases", {}):
        row = f"{ph:22}"
        for n in names:
            e = data[n].get("framePhases", {}).get(ph)
            row += "  " + (" ".join(f"{k}={r(v,4)}" for k, v in e.items()) if e else "-")
        print(row)


if __name__ == '__main__':
    main()
