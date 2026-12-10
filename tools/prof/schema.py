"""schema.py - top-level shape of any JSON file (keys -> type / size, one nesting level), e.g. a summary.json.

Answers: "which sections does this summary.json have and how big is each?" Arguments are JSON paths; a bare dump id
means that dump's summary.json in --dir.

examples:
  python -I tools/prof/schema.py 1209-231850
  python -I tools/prof/schema.py "C:/.../aeterna-prof-1209-231850.jfr-summary.json"
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def desc(v, depth=0, maxdepth=2):
    t = type(v).__name__
    if isinstance(v, dict):
        if depth >= maxdepth:
            return f"dict[{len(v)}]"
        return "{" + ", ".join(f"{k}: {desc(x, depth+1, maxdepth)}" for k, x in list(v.items())[:40]) + (" ..." if len(v) > 40 else "") + "}"
    if isinstance(v, list):
        return f"list[{len(v)}]" + (f" of {desc(v[0], depth+1, maxdepth)}" if v else "")
    if isinstance(v, str):
        return f"str({len(v)})"
    return t


def main(argv=None):
    ap = argparse.ArgumentParser(prog='schema.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('paths', nargs='+', help="JSON file paths or dump ids (-> <id>.summary.json)")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    D = proflib.resolve_dir(a)
    for p in a.paths:
        if not os.path.exists(p) and proflib.DUMP_ID.fullmatch(p):
            p = proflib.prof_path(D, p, 'summary.json')
        with open(p, encoding='utf-8') as fh:
            d = json.load(fh)
        print("=====", p.split('/')[-1].split('\\')[-1])
        for k, v in d.items():
            print(f"  {k}: {desc(v, 0, 1)}")


if __name__ == '__main__':
    main()
