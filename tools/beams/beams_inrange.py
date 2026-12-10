# Lossless: was the recorder still receiving the room's block updates after a link (any block update in the cell, and the
# player's distance to the room center), so a missing revert really means the pair stayed. Read-only, one capture.
import gzip,json,os,sys,math
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
BASE=r"C:\Users\jonah\Documents\SkyblockData\dungeon-recorder-data-2026-10-16\recordings"
cap=sys.argv[1]; t0=int(sys.argv[2]); t1=int(sys.argv[3]); cx=int(sys.argv[4]); cz=int(sys.argv[5])
for s in sorted(os.listdir(BASE)):
    d=os.path.join(BASE,s)
    if not os.path.isdir(d): continue
    for c in sorted(os.listdir(d)):
        if not c.endswith(cap): continue
        cd=os.path.join(d,c); blocks=0; lastblk=None; mepos={}
        for part in sorted(x for x in os.listdir(cd) if x.startswith('part') and x.endswith('.jsonl.gz')):
            with gzip.open(os.path.join(cd,part),'rb') as fh:
                for line in fh:
                    i=line.find(b'"n":')
                    if i<0: continue
                    j=i+4; k=j
                    while k<len(line) and line[k:k+1].isdigit(): k+=1
                    if k==j: continue
                    n=int(line[j:k])
                    if n<t0 or n>t1: continue
                    if line.startswith(b'{"k":"me"') and (n-t0)%40==0 and n not in mepos:
                        a=line.find(b'"pos":['); e=line.find(b']',a)
                        try: p=[float(v) for v in line[a+7:e].split(b',')]; mepos[n]=round(math.dist((p[0],p[2]),(cx,cz)),1)
                        except Exception: pass
                    elif b'"k":"in"' in line and (b'block_update' in line or b'section_blocks_update' in line):
                        o=json.loads(line); f=o['f']; p=f.get('pos')
                        if p and abs(p[0]-cx)<=16 and abs(p[2]-cz)<=16: blocks+=1; lastblk=(n,p,f.get('blockState','')[:40])
                        elif not p:
                            sec=f.get('sectionPos') or f.get('section')
                            if sec and abs(sec[0]*16+8-cx)<=24 and abs(sec[2]*16+8-cz)<=24: blocks+=1; lastblk=(n,'sec',str(sec))
        print('blocks in cell',blocks,'last',lastblk); print('player dist to room center every 40 ticks:',sorted(mepos.items()))
        sys.exit(0)
