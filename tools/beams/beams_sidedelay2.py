# Lossless: ownerless (side) arrow spawn delay after the nearest earlier main arrow (owner = a player), and distance between the
# spawns. Every capture with arrows, all rooms. Read-only.
import json,sys,math,collections
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
dt=collections.Counter(); far=collections.Counter(); n_side=0; unmatched=0; dd=[]
for line in open(sys.argv[1],encoding='utf-8'):
    r=json.loads(line); ev=r['ev']
    mains=[]
    for n,k,p in ev:
        if k!='add' or p[1]!='arrow': continue
        pos=(p[2],p[3],p[4])
        if p[5] not in (0,None,p[0]):
            mains.append((n,pos))
            continue
        if p[5]!=p[0]: continue
        n_side+=1
        best=None
        for mn,mp in reversed(mains):
            if n-mn>11: break
            d=math.dist(pos,mp)
            if d<=8.0: best=(n-mn,d); break
        if best is None: unmatched+=1; continue
        dt[best[0]]+=1; dd.append(best[1])
dd.sort()
print('side arrows',n_side,'unmatched within 20t/3.5b',unmatched)
print('delay histogram',sorted(dt.items()))
print('distance p50 %.2f p99 %.2f max %.2f'%(dd[len(dd)//2],dd[int(len(dd)*.99)],dd[-1]))
