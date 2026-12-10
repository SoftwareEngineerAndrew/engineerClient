# Lossless: Odin's BeamsSolver scan at room entry (recorder "odin.solver" line, currentLanternPairs = table pairs with both ends
# sea lanterns) -> which lanterns a room has. Room coords via the recorder's own room line (clay + rot). Read-only, script-only.
import gzip,json,os,sys,collections
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
BASE=r"C:\Users\jonah\Documents\SkyblockData\dungeon-recorder-data-2026-10-16\recordings"
def to_north(x,y,z,rot): return {'NORTH':(-x,y,-z),'WEST':(z,y,-x),'SOUTH':(x,y,z),'EAST':(-z,y,x)}[rot]
caps=set(sys.argv[1].split(',')) if len(sys.argv)>1 and sys.argv[1] else None
for s in sorted(os.listdir(BASE)):
    d=os.path.join(BASE,s)
    if not os.path.isdir(d): continue
    for c in sorted(os.listdir(d)):
        if caps and c[-6:] not in caps: continue
        cd=os.path.join(d,c); room=None; shown=0
        try: parts=sorted(x for x in os.listdir(cd) if x.startswith('part') and x.endswith('.jsonl.gz'))
        except OSError: continue
        for part in parts:
            with gzip.open(os.path.join(cd,part),'rb') as fh:
                for line in fh:
                    if line.startswith(b'{"k":"room"') and b'"Creeper Beams"' in line:
                        o=json.loads(line)
                        if o.get('rotKnown') and o.get('clay'): room=(o['clay'],o['rot'])
                    elif room and line.startswith(b'{"k":"odin.solver"') and b'"BeamsSolver"' in line and shown<3:
                        o=json.loads(line); cp=o.get('currentLanternPairs') or {}
                        (cx,_,cz),rot=room
                        rel=lambda x,y,z: to_north(x-cx,y,z-cz,rot)
                        prs=sorted(tuple(sorted((rel(*map(int,k.split(','))),rel(*v[0])))) for k,v in cp.items())
                        prs=sorted(set(prs))
                        print(c[-6:],o['n'],'rot',rot,'pairs',len(prs),prs); shown+=1
