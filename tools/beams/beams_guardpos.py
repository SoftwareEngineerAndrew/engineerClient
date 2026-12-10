# Where does a beam's guardian stand relative to its lantern? For each guardian add, the nearest lantern block that turned to
# prismarine within 3 ticks; print the offset histogram (guardian pos - lantern block min corner).
import json, sys, math, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
off = collections.Counter(); far = 0; n_g = 0
for line in open(sys.argv[1], encoding="utf-8"):
    r = json.loads(line)
    ev = r["ev"]
    turned = [(n, tuple(p[0])) for n, k, p in ev if k == "blk" and p[1] == "minecraft:prismarine"]
    for n, k, p in ev:
        if k != "add" or p[1] != "guardian": continue
        n_g += 1
        g = (p[2], p[3], p[4])
        best = None
        for m, pos in turned:
            if abs(m - n) > 3: continue
            d = math.dist(g, (pos[0] + .5, pos[1] + .5, pos[2] + .5))
            if best is None or d < best[0]: best = (d, pos)
        if best is None or best[0] > 3: far += 1; continue
        pos = best[1]
        off[(round(g[0] - pos[0], 3), round(g[1] - pos[1], 3), round(g[2] - pos[2], 3))] += 1
print("guardians", n_g, "no lantern within 3 blocks/3 ticks", far)
for k, v in off.most_common(12): print(v, k)
