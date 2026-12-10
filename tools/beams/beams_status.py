# BEAMS tab status transitions per lossless capture (recorder "puzzles" lines). Read-only, script-only.
import gzip,json,os,sys
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
BASE=r"C:\Users\jonah\Documents\SkyblockData\dungeon-recorder-data-2026-10-16\recordings"
caps=set(sys.argv[1].split(','))
for s in sorted(os.listdir(BASE)):
    d=os.path.join(BASE,s)
    if not os.path.isdir(d): continue
    for c in sorted(os.listdir(d)):
        if c[-6:] not in caps: continue
        cd=os.path.join(d,c); last=None
        for part in sorted(x for x in os.listdir(cd) if x.startswith('part') and x.endswith('.jsonl.gz')):
            with gzip.open(os.path.join(cd,part),'rb') as fh:
                for line in fh:
                    if not line.startswith(b'{"k":"puzzles"'): continue
                    o=json.loads(line)
                    for p in o.get('puzzles',[]):
                        if p.get('name')=='BEAMS':
                            st=(p.get('status'),p.get('player'))
                            if st!=last: print(c[-6:],o['n'],st); last=st
