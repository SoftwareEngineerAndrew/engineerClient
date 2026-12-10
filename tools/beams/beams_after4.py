# What the server sends around a Beams room's 4th and 5th beam: block changes in the room cell (any block), chat, and entity
# adds/removes near the room. Lossless, 1-3 captures.
import json,sys,re,math
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
cap=sys.argv[2]; lo=int(sys.argv[3]); hi=int(sys.argv[4]); cx=int(sys.argv[5]); cz=int(sys.argv[6])
RX=re.compile(r'\[(-?\d+), (-?\d+), (-?\d+), "minecraft:([a-z_]+)"\]')
def incell(x,z): return abs(x-cx)<=16 and abs(z-cz)<=16
for line in open(sys.argv[1],encoding='utf-8'):
    r=json.loads(line)
    if cap not in r['cap']: continue
    for n,k,p in r['ev']:
        if not(lo<=n<=hi): continue
        if k=='blk':
            x,y,z=p[0]
            if incell(x,z): print(n,'BLK',tuple(p[0]),p[1].replace('minecraft:',''))
        elif k=='sbu':
            s=p if isinstance(p,str) else json.dumps(p)
            ms=[m for m in RX.finditer(s) if incell(int(m[1]),int(m[3]))]
            if ms: print(n,'SBU',[(int(m[1]),int(m[2]),int(m[3]),m[4]) for m in ms][:12])
        elif k=='chat':
            s=p if isinstance(p,str) else json.dumps(p)
            m=re.search(r'"t": "([^"]*)"',s); print(n,'CHAT',(m[1] if m else s)[:120])
        elif k=='snd' and p[0] in (88,126):
            print(n,'SND',p[0],[math.floor(v) for v in p[3:6]])
        elif k=='add':
            if len(p)>4 and isinstance(p[2],(int,float)) and incell(p[2],p[4]): print(n,'ADD',p[1],p[0],p[2:5])
        elif k=='snd':
            if len(p)>5 and incell(p[3],p[5]): print(n,'snd',p[0],p[1],p[2],[round(v,1) for v in p[3:6]])
    break
