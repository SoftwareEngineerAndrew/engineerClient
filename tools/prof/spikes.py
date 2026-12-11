"""Slow-frame stacks from a frame watch file (aeterna-frames-*.txt): what ran inside each spike (N18).

usage: py -I tools/prof/spikes.py <aeterna-frames file | MMdd-HHmmss> [topn] [--min-ms X] [--frames N]

Line format (src/aeterna/FrameWatch.java):
  F,epochMs,frame,lengthMs,extract=..,world=..,hud=..,tick=..,present=..,hudRebuilt=..,gc=..,<ctx>
  S,epochMs,frame,lengthMs,offsetMs,<ctx>,<stack: Class.method;... top frame first>   (offset -1 = no sample)
Each sample is weighted by the time until the next sample of its frame (the last one: until the frame's end); a stack walk
takes far longer than the poll period, so counting samples x poll would undercount (1207-161406: 26 ms frames, ~1 ms of samples).

Prints the worst frames (phases + their top self frames and top mod frames), then the session ranking of
self frames and of the first mod frame under the top (who is responsible), both in sampled ms.
"""
import collections
import os
import re
import sys

MOD_PREFIXES = ("io.github.aeterna.", "com.engineerclient.", "com.adm.", "com.devgineerclient.", "org.polyfrost.", "net.caffeinemc.",
                "ca.fxco.", "dev.isxander.", "me.fallenbreath.", "net.fabricmc.fabric.")
GAME_DIR = os.path.join(os.environ.get("APPDATA", ""), "PrismLauncher", "instances", "Skyblock Performance 26.3 TEST", "minecraft")


def resolve(arg):
    if os.path.isfile(arg):
        return arg
    p = os.path.join(GAME_DIR, "aeterna-frames-" + arg + ".txt")
    if os.path.isfile(p):
        return p
    sys.exit("no frames file for " + arg)


def first_mod(frames):
    for f in frames:
        if f.startswith(MOD_PREFIXES):
            return f
    return "(vanilla only)"


def main():
    args = [a for a in sys.argv[1:]]
    min_ms = 0.0
    show = 15
    if "--min-ms" in args:
        i = args.index("--min-ms"); min_ms = float(args[i + 1]); del args[i:i + 2]
    if "--frames" in args:
        i = args.index("--frames"); show = int(args[i + 1]); del args[i:i + 2]
    if not args:
        sys.exit(__doc__)
    path = resolve(args[0])
    topn = int(args[1]) if len(args) > 1 else 8
    poll_us = 250.0
    frames = {}
    samples = collections.defaultdict(list)
    with open(path, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            if line.startswith("#"):
                m = re.search(r"poll (\d+)us", line)
                if m:
                    poll_us = float(m.group(1))
                continue
            if line.startswith("F,"):
                parts = line.rstrip("\n").split(",")
                key = (parts[1], parts[2])
                kv = dict(p.split("=", 1) for p in parts[4:11] if "=" in p)
                frames[key] = {"len": float(parts[3]), "phases": kv, "ctx": ",".join(parts[11:])}
            elif line.startswith("S,"):
                parts = line.rstrip("\n").split(",", 6)
                if len(parts) < 7 or parts[4] == "-1":
                    continue
                stack = parts[6].split(";") if parts[6] else []
                samples[(parts[1], parts[2])].append((float(parts[4]), stack))
    sample_ms = poll_us / 1000.0

    def weighted(k):
        sts = sorted(samples.get(k, []), key=lambda t: t[0])
        end = frames[k]["len"] if k in frames else (sts[-1][0] + sample_ms if sts else 0.0)
        out = []
        for i, (off, st) in enumerate(sts):
            nxt = sts[i + 1][0] if i + 1 < len(sts) else end
            out.append((max(0.0, nxt - off), st))
        return out
    worst = sorted((k for k in frames if frames[k]["len"] >= min_ms), key=lambda k: -frames[k]["len"])
    self_total = collections.Counter()
    mod_total = collections.Counter()
    print(f"{path}: {len(frames)} slow frames, {sum(len(v) for v in samples.values())} samples, poll {poll_us:.0f} us, time-weighted")
    for k in worst:
        for w, st in weighted(k):
            if st:
                self_total[st[0]] += w
                mod_total[first_mod(st)] += w
    for k in worst[:show]:
        f = frames[k]
        ph = " ".join(f"{n}={f['phases'].get(n, '?')}" for n in ("extract", "world", "hud", "tick", "present", "gc"))
        print(f"\n## frame {k[1]} {f['len']:.2f} ms [{f['ctx']}] {ph} hudRebuilt={f['phases'].get('hudRebuilt', '')}")
        sts = weighted(k)
        if not sts:
            print("   (no samples: frame ended before the look-after point or between polls)")
            continue
        first = min(off for off, _ in samples[k])
        c_self = collections.Counter()
        c_mod = collections.Counter()
        for w, st in sts:
            if st:
                c_self[st[0]] += w
                c_mod[first_mod(st)] += w
        print(f"   (first sample at {first:.2f} ms)")
        for name, w in c_self.most_common(topn):
            print(f"   self {w:6.2f} ms  {name}")
        for name, w in c_mod.most_common(3):
            print(f"   mod  {w:6.2f} ms  {name}")
    print("\n## session: self frames in slow frames (sampled ms)")
    for name, w in self_total.most_common(topn * 2):
        print(f"   {w:8.2f}  {name}")
    print("\n## session: first mod frame under the top (sampled ms)")
    for name, w in mod_total.most_common(topn * 2):
        print(f"   {w:8.2f}  {name}")


if __name__ == "__main__":
    main()
