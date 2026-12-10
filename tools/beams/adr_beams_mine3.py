# Creeper Beams pairs in room coordinates from the multi-player ADR runs. Rotation: the one that maps the room-entry decoy onto
# (5,73,24)/(8,80,8), else ADR's own Beams rotation. Per formed pair: rel ends, revert age (None = stayed), and whether the room was
# still being recorded 40+ ticks after it formed (a missed revert can't fake "stayed" then). Read-only, script-only.
import json, lzma, gzip, os, sys, random, math, collections
from concurrent.futures import ProcessPoolExecutor
ROOT = "C:/Users/jonah/Documents/SkyblockData"
ROT = {'NORTH': (15, 15), 'SOUTH': (-15, -15), 'WEST': (15, -15), 'EAST': (-15, 15)}
DECOY = {(5, 73, 24), (8, 80, 8)}
def to_north(x, y, z, rot):
    return {'NORTH': (-x, y, -z), 'WEST': (z, y, -x), 'SOUTH': (x, y, z), 'EAST': (-z, y, x)}[rot]
def open_run(rid):
    p = os.path.join(ROOT, "runs", rid + ".jsonl.gz")
    try:
        with open(p, "rb") as f: h = f.read(6)
    except OSError: return None
    if h.startswith(b"\xfd7zXZ"): return lzma.open(p, "rt", encoding="utf-8", errors="replace")
    if h.startswith(b"\x1f\x8b"): return gzip.open(p, "rt", encoding="utf-8", errors="replace")
    return None
def cell(c): return round((c + 185) / 32) * 32 - 185
def mine(rid):
    fh = open_run(rid)
    if fh is None: return None
    pal = {}; adr_rot = None; ev = []; last_t = 0
    try:
        with fh:
            for line in fh:
                if line.startswith('{"k":"pal"'):
                    o = json.loads(line); pal[o['i']] = o['s']
                elif adr_rot is None and line.startswith('{"k":"room') and '"Beams"' in line and line.startswith('{"k":"rooms'):
                    o = json.loads(line)
                    for e in o['r']:
                        if e[0] == 'Beams' and e[3] in ROT: adr_rot = e[3]
                elif line.startswith('{"k":"blocks"'):
                    o = json.loads(line); t = x = y = z = 0
                    for i, d in enumerate(o['d']):
                        if i == 0: t, x, y, z = d[0], d[1], d[2], d[3]
                        else: t += d[0]; x += d[1]; y += d[2]; z += d[3]
                        s = pal.get(d[4])
                        if (s == 'minecraft:prismarine' or s == 'minecraft:sea_lantern') and 66 <= y <= 90 and -201 <= x <= -8 and -201 <= z <= -8:
                            ev.append((t, x, y, z, s[10]))
                if line.startswith('{"k":"'):
                    i = line.find('"t":')
                    if 0 < i < 40:
                        j = i + 4; k = j
                        while k < len(line) and (line[k].isdigit()): k += 1
                        if k > j: last_t = max(last_t, int(line[j:k]))
    except Exception as ex:
        return {'id': rid, 'err': str(ex)[:120]}
    if adr_rot is None or not ev: return None
    cells = collections.Counter((cell(e[1]), cell(e[3])) for e in ev if e[4] == 'p')
    if not cells: return None
    (cx, cz), _ = cells.most_common(1)[0]
    ev = sorted(e for e in ev if cell(e[1]) == cx and cell(e[3]) == cz)
    turns = [(t, (x, y, z)) for t, x, y, z, s in ev if s == 'p']
    backs = [(t, (x, y, z)) for t, x, y, z, s in ev if s == 's']
    used = set(); pairs = []
    for i, (t1, p1) in enumerate(turns):
        if i in used: continue
        mates = [j for j, (t2, p2) in enumerate(turns) if j != i and j not in used and abs(t2 - t1) <= 2 and p2 != p1]
        if len(mates) != 1: continue
        j = mates[0]; used |= {i, j}; t2, p2 = turns[j]
        tf = max(t1, t2)
        rb = [t for t, p in backs if p == p1 and t > tf]; rb2 = [t for t, p in backs if p == p2 and t > tf]
        rev = (rb[0] - tf) if rb and rb2 and abs(rb[0] - rb2[0]) <= 2 else None
        pairs.append([tf, p1, p2, rev])
    def rel(p, rot):
        dx, dz = ROT[rot]
        return to_north(p[0] - (cx + dx), p[1], p[2] - (cz + dz), rot)
    rot = adr_rot; how = 'adr'
    for rr in ROT:
        if any({rel(p[1], rr), rel(p[2], rr)} == DECOY for p in pairs): rot = rr; how = 'decoy'; break
    later = [e[0] for e in ev]
    out = [{'t': tf, 'a': rel(a, rot), 'b': rel(b, rot), 'rev': rev,
            'watched': any(t >= tf + 40 for t in later) or last_t >= tf + 40} for tf, a, b, rev in pairs]
    return {'id': rid, 'rot': rot, 'how': how, 'adr': adr_rot, 'pairs': out}
if __name__ == '__main__':
    n = int(sys.argv[1]); seed = int(sys.argv[2]); out_path = sys.argv[3]
    rows = json.load(open(os.path.join(ROOT, "runs.json"), encoding="utf-8"))
    cands = [r['id'] for r in rows if r['id'][:6] in ('202609', '202610', '202611', '202612')]
    random.seed(seed); random.shuffle(cands)
    done = 0; withb = 0; errs = 0
    with open(out_path, 'w', encoding='utf-8') as out, ProcessPoolExecutor(max_workers=max(2, (os.cpu_count() or 4) - 2)) as ex:
        for res in ex.map(mine, cands[:n], chunksize=16):
            done += 1
            if res is None: continue
            if 'err' in res: errs += 1; continue
            withb += 1
            out.write(json.dumps(res) + '\n')
            if withb % 250 == 0: print('runs', done, 'beams', withb, 'errs', errs, flush=True)
    print('DONE runs', done, 'beams', withb, 'errs', errs, flush=True)
