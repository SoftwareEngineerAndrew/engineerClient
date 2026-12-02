# Puts alldata's approach radii (whole blocks from the site block's corner) and its own kind and way in into the bundled secrets pack.
# python3 corner.py <alldata>/data/secrets-site-table.json src/resources/assets/engineerclient/dungeonpack/packs/secrets.json.gz
import gzip, json, sys

table = json.load(open(sys.argv[1]))["designs"]
pack = json.loads(gzip.open(sys.argv[2]).read())
ways = {"start": "s", "discovery": "d", "approach": "a", "use": "u"}
for name, design in pack["designs"].items():
    known = {(tuple(s["p"]), s["id"]): s for s in table.get(name, [])}
    for site in design["sites"]:
        s = known.get((tuple(site["p"]), site["id"]))
        if not s:
            continue
        before = dict(site)
        site["t"], site["s"] = s["kind"], ways[s["way"]]
        if site["s"] != "a":
            site.pop("r", None)
        elif s.get("r") and "corner" in s.get("rsrc", ""):
            site["r"] = s["r"]
        if site["t"] == "lockedChest" and "lever" not in site and len(design["levers"]) == 1:
            site["lever"] = design["levers"][0]["p"]
        if (before["t"], before["s"]) != (site["t"], site["s"]):
            print(name, before, "->", site)
with open(sys.argv[2], "wb") as f:
    f.write(gzip.compress(json.dumps(pack, separators=(",", ":"), ensure_ascii=False).encode(), 9, mtime=0))
