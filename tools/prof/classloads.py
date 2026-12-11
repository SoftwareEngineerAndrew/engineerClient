"""N04: render-thread class loads from prof JFR summaries -> candidate preload list.

usage: py -I tools/prof/classloads.py <summary.json> [more summaries...] [--out list.txt]
Reads each *.jfr-summary.json's renderClassLoads.events, merges by class, and prints the classes ranked by total load ms
with how many sessions loaded them and the first trigger seen. --out writes the class names (one per line, ranked) for
review before anything is shipped as preload data.
"""
import json, sys
from collections import defaultdict

def main(argv):
    out = None
    if '--out' in argv:
        i = argv.index('--out'); out = argv[i + 1]; argv = argv[:i] + argv[i + 2:]
    agg = defaultdict(lambda: [0.0, 0, None, None])  # ms, sessions, trigger, loader
    for p in argv:
        with open(p, encoding='utf-8') as f:
            o = json.load(f)
        seen = set()
        for ev in o.get('renderClassLoads', {}).get('events', []):
            a = agg[ev['class']]
            a[0] += ev['ms']
            if ev['class'] not in seen:
                a[1] += 1; seen.add(ev['class'])
            a[2] = a[2] or ev.get('trigger'); a[3] = a[3] or ev.get('loader')
    rows = sorted(agg.items(), key=lambda kv: -kv[1][0])
    print(f'{len(rows)} classes, {sum(r[1][0] for r in rows):.1f} ms total over {len(argv)} session(s)')
    for name, (ms, n, trig, loader) in rows[:200]:
        print(f'{ms:8.3f} ms  x{n}  {name}  [{loader}]  <- {trig}')
    if out:
        with open(out, 'w', encoding='utf-8') as f:
            f.write('\n'.join(name for name, _ in rows) + '\n')

if __name__ == '__main__':
    main(sys.argv[1:])
