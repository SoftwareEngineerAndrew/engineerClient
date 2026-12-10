"""winsample.py - print ONE representative window line (first busy window of a context), truncated, per dump.

Answers: "what does a real window line look like right now?" Big nested fields (drv, wo, terrainDraw, gui) are printed
separately, cut at 800 chars; the main line is cut at 1500 chars.

example:
  python -I tools/prof/winsample.py 1208-172616
  python -I tools/prof/winsample.py 1209-231850 --ctx-suffix Hub --min-frames 500
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(prog='winsample.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids")
    ap.add_argument('--ctx-suffix', default='DungeonClear', help="window ctx must end with this (default DungeonClear)")
    ap.add_argument('--min-frames', type=int, default=1000,
                    help="window must have more frames than this, to skip load/transition seconds (default 1000)")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    D = proflib.resolve_dir(a)
    for n in proflib.split_ids(a.names):
        p = os.path.join(D, f"aeterna-prof-{n}.windows.jsonl")
        with open(p, encoding='utf-8') as fh:
            lines = [json.loads(l) for l in fh.read().splitlines()]
        print(f"== {n}")
        # pick the first busy window of the requested context
        for o in lines:
            if o.get('ctx', '').endswith(a.ctx_suffix) and o.get('frames', 0) > a.min_frames:
                small = {k: v for k, v in o.items() if k not in ('chunkBuild', 'nameTagsItems', 'entityInstancing', 'wo', 'drv')}
                print(json.dumps(small)[:1500])
                for k in ('drv', 'wo', 'terrainDraw', 'gui'):
                    if k in o:
                        print(f"  {k}:", json.dumps(o[k])[:800])
                break


if __name__ == '__main__':
    main()
