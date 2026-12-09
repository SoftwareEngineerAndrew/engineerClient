"""Per entity type histogram of server-tick gaps ("n") between consecutive movement packets of one entity.

Client-tick gaps ("t") add network/tick-phase jitter (a 2-tick cadence shows as 1/2/3); the server cadence is what
vanilla's updateInterval models, so "n" is used.

Usage: python3 -I measure_packet_intervals.py <lossless capture dir>...
Prints MobPacketIntervals.java map entries (POS: move/teleport/position sync, HEAD: rotate_head), gaps 1..10 ticks.
"""
import gzip
import json
import os
import sys
from collections import defaultdict

MAX_GAP = 10
MIN_SAMPLES = 200
POS = {"minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:move_entity_rot",
       "minecraft:teleport_entity", "minecraft:entity_position_sync"}
HEAD = {"minecraft:rotate_head"}


def entity_id(f):
    for key in ("entityId", "id"):
        if key in f:
            return f[key]
    return None


def scan(path, hists):
    types = {}
    last = {"POS": {}, "HEAD": {}}
    parts = sorted(n for n in os.listdir(path) if n.startswith("part") and n.endswith(".jsonl.gz"))
    for part in parts:
        with gzip.open(os.path.join(path, part), "rt", errors="replace") as fh:
            for line in fh:
                try:
                    d = json.loads(line)
                except ValueError:
                    continue
                if not isinstance(d, dict) or d.get("k") != "in":
                    continue
                p = d.get("p")
                f = d.get("f") or {}
                if p == "minecraft:add_entity":
                    types[f.get("id")] = f.get("type")
                    for m in last.values():
                        m.pop(f.get("id"), None)
                    continue
                if p == "minecraft:login" or p == "minecraft:respawn":
                    types.clear()
                    for m in last.values():
                        m.clear()
                    continue
                kind = "POS" if p in POS else "HEAD" if p in HEAD else None
                if kind is None:
                    continue
                eid = entity_id(f)
                etype = types.get(eid)
                if etype is None:
                    continue
                t = d["n"]
                prev = last[kind].get(eid)
                last[kind][eid] = t
                if prev is None or t == prev:
                    continue
                gap = t - prev
                if 1 <= gap <= MAX_GAP:
                    hists[kind][etype][gap - 1] += 1


def main():
    hists = {"POS": defaultdict(lambda: [0] * MAX_GAP), "HEAD": defaultdict(lambda: [0] * MAX_GAP)}
    for path in sys.argv[1:]:
        scan(path, hists)
    for kind in ("POS", "HEAD"):
        print(kind)
        for etype in sorted(hists[kind]):
            h = hists[kind][etype]
            if sum(h) >= MIN_SAMPLES:
                print('      Map.entry("%s", new int[]{%s}),' % (etype, ", ".join(map(str, h))))


if __name__ == "__main__":
    main()
