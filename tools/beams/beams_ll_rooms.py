# Lossless captures: every Beams room's formed pairs in room coordinates (decoy-fit rotation), revert age, sounds near the
# pair, and the room's chat (puzzle solved / failed lines) and chest blocks: what ends the puzzle, and do links after it revert.
import json,sys,re,math,collections
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
ROT={'NORTH':(15,15),'SOUTH':(-15,-15),'WEST':(15,-15),'EAST':(-15,15)}
DECOY={(5,73,24),(8,80,8)}
STRONG=set()
for l in open(sys.argv[2]):
    a,b=l.split('|'); STRONG.add(frozenset((tuple(map(int,a.split(','))),tuple(map(int,b.split(','))))))
def to_north(x,y,z,rot): return {'NORTH':(-x,y,-z),'WEST':(z,y,-x),'SOUTH':(x,y,z),'EAST':(-z,y,x)}[rot]
def cell(c): return round((c+185)/32)*32-185
RX=re.compile(r'\[(-?\d+), (-?\d+), (-?\d+), "minecraft:(prismarine|sea_lantern|chest|trapped_chest|air)"\]')
for line in open(sys.argv[1],encoding='utf-8'):
    r=json.loads(line); ev=r['ev']
    ch=[]; chat=[]; snd=[]
    for n,k,p in ev:
        if k=='blk':
            b=p[1].replace('minecraft:','')
            if b in('prismarine','sea_lantern','chest','trapped_chest'): ch.append((n,tuple(p[0]),b))
        elif k=='sbu':
            for m in RX.finditer(p if isinstance(p,str) else json.dumps(p)):
                ch.append((n,(int(m[1]),int(m[2]),int(m[3])),m[4]))
        elif k=='chat':
            s=p if isinstance(p,str) else json.dumps(p)
            if re.search(r'PUZZLE|Creeper|[Bb]eam|chest',s): chat.append((n,s[:140]))
        elif k=='snd' and p[0] in(88,126) and p[2]=='HOSTILE':
            snd.append((n,'SEL' if p[0]==88 else 'LINK',tuple(int(math.floor(v)) for v in p[3:6])))
    lan=[c for c in ch if c[2] in('prismarine','sea_lantern') and 66<=c[1][1]<=90 and -201<=c[1][0]<=-8 and -201<=c[1][2]<=-8]
    cells=collections.Counter((cell(c[1][0]),cell(c[1][2])) for c in lan if c[2]=='prismarine')
    if not cells: continue
    (cx,cz),_=cells.most_common(1)[0]
    lan=sorted(c for c in lan if cell(c[1][0])==cx and cell(c[1][2])==cz)
    turns=[(n,p) for n,p,b in lan if b=='prismarine']; backs=[(n,p) for n,p,b in lan if b=='sea_lantern']
    used=set(); pairs=[]
    for i,(t1,p1) in enumerate(turns):
        if i in used: continue
        mates=[j for j,(t2,p2) in enumerate(turns) if j!=i and j not in used and abs(t2-t1)<=2 and p2!=p1]
        if len(mates)!=1: continue
        j=mates[0]; used|={i,j}; t2,p2=turns[j]; tf=max(t1,t2)
        rb=[t for t,p in backs if p==p1 and t>tf]; rb2=[t for t,p in backs if p==p2 and t>tf]
        pairs.append((tf,p1,p2,(rb[0]-tf) if rb else None,(rb2[0]-tf) if rb2 else None))
    def rel(p,rot):
        dx,dz=ROT[rot]; return to_north(p[0]-(cx+dx),p[1],p[2]-(cz+dz),rot)
    best=None
    for rr in ROT:
        sc=sum(1 for p in pairs if frozenset((rel(p[1],rr),rel(p[2],rr))) in STRONG)+10*sum(1 for p in pairs if {rel(p[1],rr),rel(p[2],rr)}==DECOY)
        if best is None or sc>best[0]: best=(sc,rr)
    rot=best[1]
    last=max(n for n,k,p in ev)
    print('###',r['cap'][-6:],'cell',(cx,cz),'rot',rot,'pairs',len(pairs),'captureEnd',last)
    for tf,p1,p2,ra,rb in pairs:
        k=frozenset((rel(p1,rot),rel(p2,rot)))
        st='DECOY' if set(k)==DECOY else 'STRONG' if k in STRONG else 'other'
        near=[(n-tf,s) for n,s,pos in snd if abs(n-tf)<=3 and (pos==p1 or pos==p2)]
        print(f'   {tf} {sorted(k)} {st} rev={ra},{rb} snd={near}')
    for n,p,b in ch:
        if b in('chest','trapped_chest'): print('   ',n,'CHEST',p,rel(p,rot))
    for n,s in chat: print('   ',n,'CHAT',s)
