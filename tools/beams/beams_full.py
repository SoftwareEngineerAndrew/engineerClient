import gzip, json, os, sys, time, math
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
BASE = r"C:\Users\jonah\Documents\SkyblockData\dungeon-recorder-data-2026-10-16\recordings"
out_path = sys.argv[1]
caps = [os.path.join(BASE, s, c) for s in sorted(os.listdir(BASE)) if os.path.isdir(os.path.join(BASE, s))
        for c in sorted(os.listdir(os.path.join(BASE, s)))]
t0 = time.time(); found = 0
out = open(out_path, "w", encoding="utf-8")
for ci, c in enumerate(caps):
    has_room = False
    self_id = None
    me = {}            # n -> pos (first me line per server tick)
    ev = []            # (n, kind, payload)
    room_n = []        # n of room lines naming Creeper Beams
    cur_room = None
    try:
        parts = sorted(x for x in os.listdir(c) if x.startswith("part") and x.endswith(".jsonl.gz"))
        for part in parts:
            with gzip.open(os.path.join(c, part), "rb") as fh:
                for line in fh:
                    if line.startswith(b'{"k":"me"'):
                        i = line.find(b'"n":'); j = line.find(b',', i)
                        n = int(line[i + 4:j])
                        if n not in me:
                            k = line.find(b'"pos":['); e = line.find(b']', k)
                            try: me[n] = [float(v) for v in line[k + 7:e].split(b',')]
                            except Exception: pass
                        continue
                    if line.startswith(b'{"k":"room"'):
                        d = json.loads(line); cur_room = d.get("name")
                        if cur_room == "Creeper Beams": has_room = True; room_n.append(d.get("n"))
                        ev.append((d.get("n"), "room", cur_room))
                        continue
                    if b'"minecraft:login"' in line and b'"k":"in"' in line:
                        d = json.loads(line); self_id = d["f"].get("playerId"); ev.append((d.get("n"), "login", self_id)); continue
                    if b'"k":"in"' in line:
                        if b'"minecraft:sound"' in line and b'elder_guardian' in line:
                            d = json.loads(line); f = d["f"]
                            ev.append((d["n"], "snd", [round(f["pitch"] * 63), f["volume"], f.get("source"), f["x"] / 8, f["y"] / 8, f["z"] / 8, d.get("t")]))
                        elif b'"minecraft:block_update"' in line and (b'sea_lantern' in line or b'"minecraft:prismarine"' in line):
                            d = json.loads(line); f = d["f"]
                            ev.append((d["n"], "blk", [f["pos"], f["blockState"], d.get("t")]))
                        elif b'"minecraft:section_blocks_update"' in line and (b'sea_lantern' in line or b'prismarine' in line):
                            d = json.loads(line); ev.append((d["n"], "sbu", json.dumps(d["f"])[:600]))
                        elif b'"minecraft:add_entity"' in line and (b'minecraft:arrow' in line or b'minecraft:creeper' in line or b'minecraft:guardian' in line or b'"minecraft:player"' in line):
                            d = json.loads(line); f = d["f"]
                            ev.append((d["n"], "add", [f["id"], f["type"].split(":")[1], round(f["x"], 2), round(f["y"], 2), round(f["z"], 2), f.get("data"), [round(v, 3) for v in f.get("movement") or []], d.get("t")]))
                        elif b'"minecraft:remove_entities"' in line:
                            d = json.loads(line); ev.append((d["n"], "rm", d["f"].get("entityIds")))
                        elif (b'"minecraft:system_chat"' in line or b'"minecraft:player_chat"' in line) and (b'PUZZLE' in line or b'eam' in line or b'antern' in line):
                            d = json.loads(line); ev.append((d["n"], "chat", json.dumps(d["f"])[:300]))
                    elif b'"k":"out"' in line and (b'"minecraft:use_item"' in line or b'"minecraft:swing"' in line or b'"minecraft:player_action"' in line or b'"minecraft:use_item_on"' in line):
                        d = json.loads(line); f = d["f"]
                        p = d["p"].split(":")[1]
                        ev.append((d["n"], "out", [p, f.get("yRot"), f.get("xRot"), f.get("pos"), f.get("action"), d.get("cancelled"), d.get("t")]))
    except Exception as ex:
        print(f"ERR {os.path.basename(c)} {ex!r}", flush=True)
    if has_room:
        found += 1
        # keep only the window around Creeper Beams activity
        act = [n for n, k, p in ev if n is not None and (k == "snd" or k == "blk" or k == "sbu")]
        lo = min(room_n + act) - 200 if act else min(room_n) - 200
        hi = max(room_n + act) + 200 if act else max(room_n) + 200
        win = [(n, k, p) for n, k, p in ev if n is not None and lo <= n <= hi]
        mes = {n: p for n, p in me.items() if lo <= n <= hi}
        out.write(json.dumps({"cap": os.path.basename(c), "self": self_id, "lo": lo, "hi": hi, "room_n": [min(room_n), max(room_n)], "ev": win, "me": mes}) + "\n")
        out.flush()
        print(f"[{ci+1}/{len(caps)}] {os.path.basename(c)} events={len(win)} t={time.time()-t0:.0f}s", flush=True)
    elif ci % 25 == 0:
        print(f"[{ci+1}/{len(caps)}] scanning t={time.time()-t0:.0f}s found={found}", flush=True)
print(f"done in {time.time()-t0:.0f}s, found {found}", flush=True)
