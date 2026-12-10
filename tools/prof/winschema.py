"""winschema.py - key -> value-type inventory of windows.jsonl (1 line per ~1 s window) for one or more dumps.

Answers: "which fields do the per-second window lines carry in this build, and of what shape?"
dict/list types are suffixed with their size, e.g. dict[12]; unparsable lines are reported, not fatal.

example:
  python -I tools/prof/winschema.py 1209-231850
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='winschema.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    D = proflib.resolve_dir(a)
    for n in proflib.split_ids(a.names):
        p = os.path.join(D, f"aeterna-prof-{n}.windows.jsonl")
        with open(p, encoding='utf-8') as fh:
            lines = fh.read().splitlines()
        print(f"== {n}: {len(lines)} lines")
        keys = {}
        for ln in lines:
            try:
                o = json.loads(ln)
            except Exception as e:
                print("  bad line", e)
                continue
            for k, v in o.items():
                t = type(v).__name__
                if isinstance(v, dict):
                    t += f"[{len(v)}]"
                if isinstance(v, list):
                    t += f"[{len(v)}]"
                keys.setdefault(k, set()).add(t)
        for k, ts in keys.items():
            print(f"   {k}: {sorted(ts)}")


if __name__ == '__main__':
    main()
