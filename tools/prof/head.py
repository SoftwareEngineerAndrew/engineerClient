"""head.py - one-paragraph overview of every prof session in the dump dir (or of the given dump ids).

Answers: "what sessions exist and what did each look like overall?" - per summary.json: schema, duration, frames,
GPU-measured / dropped frames, GPU + driver, mods, frame-time stats, CPU phase averages, GC/alloc, GPU memory & sync.

examples:
  python -I tools/prof/head.py
  python -I tools/prof/head.py 1208-172616 1209-231850
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import glob  # noqa: E402
import json  # noqa: E402

import proflib  # noqa: E402


def r(x, n=2):
    return round(x, n) if isinstance(x, float) else x


def main(argv=None):
    ap = argparse.ArgumentParser(prog='head.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('names', nargs='*', help="dump ids to show (default: every aeterna-prof-*.summary.json in --dir)")
    proflib.add_dir_arg(ap)
    a = ap.parse_args(argv)
    proflib.pop_legacy_dir(a)
    D = proflib.resolve_dir(a)
    if a.names:
        files = [proflib.prof_path(D, n, 'summary.json') for n in proflib.split_ids(a.names)]
    else:
        files = sorted(glob.glob(os.path.join(D, "aeterna-prof-*.summary.json")))
    for p in files:
        with open(p, encoding='utf-8') as fh:
            d = json.load(fh)
        n = os.path.basename(p).replace("aeterna-prof-", "").replace(".summary.json", "")
        m = d["meta"]
        f = d["frameTimesMs"]
        print(f"== {n} schema={d.get('schemaVersion')} dur={r(m['durationSec'],1)}s frames={m['totalFrames']} gpuMeas={m['gpuMeasuredFrames']} dropped={m['droppedGpuFrames']} gpu={m['gpu']} drv={m['driver']}")
        print("   mods:", m.get("mods"))
        print("   frame:", {k: r(v) for k, v in f.items()})
        print("   cpu:", {k: r(v, 3) for k, v in d["cpuPhasesAvgMs"].items()})
        print("   gc:", d["gcAndAlloc"])
        print("   sync:", {k: r(v, 2) for k, v in d["gpuMemoryAndSync"].items()})
        if "frameTimesMsAll" in d:
            # since 2026-12-11 "frame" counts focused frames only; all frames (alt-tabbed included) here
            print("   frameAll:", {k: r(v) for k, v in d["frameTimesMsAll"].items()}, "unfocused:", d.get("unfocusedFrames"))
        g = d.get("gpuTimeline")
        if g:
            # P1 probe: average microseconds per metric, split by frames the render thread waited on vs not
            print("   gpuTimeline cal:", g["calibration"], {k: g[k] for k in ("records", "noGpu", "uncalibrated", "noPresent", "offThreadSubmits", "staleSlots")})
            for c in ("waited", "notWaited"):
                print(f"     {c}:", {m: (v["n"], v["avgUs"]) for m, v in g[c].items() if v["n"]})


if __name__ == '__main__':
    main()
