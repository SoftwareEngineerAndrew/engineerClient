"""winctx.py - per-context aggregates from windows.jsonl (screen|area), one row per dump.

Answers: "per context, how many windows, ~fps, draws/frame, alloc KB/frame, GPU ms/frame and CPU phase us/frame?"
fps ~ frames per window (windows are ~1 s); phase us/frame come from the window phaseMs map (phases < 0.05 ms per
window are not written by the profiler, so small phases read low). UNFOCUSED = windows where the game was not focused.

example:
  python -I tools/prof/winctx.py 1208-172616 1209-231850
  python -I tools/prof/winctx.py 1209-231850 --ctx "AdmClickGui|Hub,none|Hub"
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import json  # noqa: E402
from collections import defaultdict  # noqa: E402

import proflib  # noqa: E402

PH = ["packets", "levelUpdate", "rendererUpdate", "pick", "extractGui", "guiRender", "texturesTick", "tasks"]
CTXS = ["none|DungeonClear", "none|Hub", "none|DungeonHub", "none|PrivateIsland", "AdmClickGui|Hub",
        "ContainerScreen|DungeonClear", "ChatScreen|DungeonClear", "ContainerScreen|Hub", "ContainerScreen|DungeonHub"]


def main(argv=None):
    ap = argparse.ArgumentParser(prog='winctx.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='+', help="dump ids")
    ap.add_argument('--ctx', default=','.join(CTXS), help="comma separated 'screen|area' keys to print (default: %(default)s)")
    ap.add_argument('--phases', default=','.join(PH), help="comma separated phaseMs keys (default: %(default)s)")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    D = proflib.resolve_dir(a)
    names = proflib.split_ids(a.names)
    ph = a.phases.split(',')
    res = {}
    for n in names:
        p = os.path.join(D, f"aeterna-prof-{n}.windows.jsonl")
        agg = defaultdict(lambda: defaultdict(float))
        with open(p, encoding='utf-8') as fh:
            for l in fh:
                o = json.loads(l)
                if o.get("type") != "win":
                    continue
                c = o.get("ctx", "?")
                parts = c.split("|")
                c2 = parts[0] + "|" + parts[-1]
                x = agg[c2]
                x["win"] += 1
                x["frames"] += o["frames"]
                x["draws"] += o.get("draws", 0)
                x["allocMB"] += o.get("allocMB", 0)
                x["gpuMsTot"] += o.get("gpuAvgMs", 0) * o["frames"]
                if o.get("focused") is False:
                    x["unfocusedWin"] += 1
                for k in ph:
                    x[k] += o.get("phaseMs", {}).get(k, 0.0)
        res[n] = agg
    for c in a.ctx.split(','):
        print(f"== {c}")
        for n in names:
            x = res[n].get(c)
            if not x:
                print(f"   {n}: -")
                continue
            f = x["frames"]
            fps = f / x["win"]
            line = f"   {n}: win={int(x['win'])} fps~{fps:.0f} draws/f={x['draws']/f:.1f} allocKB/f={x['allocMB']*1024/f:.1f} gpu/f={x['gpuMsTot']/f:.3f}"
            line += " | " + " ".join(f"{k}={x[k]*1000/f:.1f}us" for k in ph)
            if x["unfocusedWin"]:
                line += f" UNFOCUSED={int(x['unfocusedWin'])}"
            print(line)


if __name__ == '__main__':
    main()
