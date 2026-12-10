# Lossless: sounds (select/link) and guardian removals at lanterns that were prismarine at that moment. What does a hit on a
# standing beam do? Read-only.
import json,sys,math,re,collections
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
RX=re.compile(r'\[(-?\d+), (-?\d+), (-?\d+), \\?"minecraft:(prismarine|sea_lantern)\\?"\]')
tot=collections.Counter()
for line in open(sys.argv[1],encoding='utf-8'):
    r=json.loads(line); state={}; hist=[]
    for n,k,p in r['ev']:
        if k=='blk' and p[1] in('minecraft:prismarine','minecraft:sea_lantern'):
            hist.append((n,tuple(p[0]),p[1][10]))
        elif k=='sbu':
            for m in RX.finditer(p if isinstance(p,str) else json.dumps(p)): hist.append((n,(int(m[1]),int(m[2]),int(m[3])),m[4][0]))
    hist.sort()
    hi=0
    for n,k,p in r['ev']:
        while hi<len(hist) and hist[hi][0]<n:
            state[hist[hi][1]]=hist[hi][2]; hi+=1
        if k=='snd' and p[0] in(88,126) and p[2]=='HOSTILE':
            pos=tuple(int(math.floor(v)) for v in p[3:6])
            st=state.get(pos,'?')
            tot[(p[0],st)]+=1
            if st=='p':
                after=[(h[0]-n,h[2]) for h in hist if h[1]==pos and 0<=h[0]-n<=40]
                print(r['cap'][-6:],n,'SND',p[0],'at prismarine',pos,'next changes',after[:4])
print(dict(tot))
