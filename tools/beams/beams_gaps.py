# Lossless: gaps between consecutive select/link sounds per room, and whether a volley ever made two (one-hit-per-N-ticks gate?).
# Solo = no other player within 40 blocks of the room at the time. Read-only.
import json,sys,math,collections
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
gaps=collections.Counter(); pairs=collections.Counter(); seqs=[]
for line in open(sys.argv[1],encoding='utf-8'):
    r=json.loads(line)
    snd=[(n,p[0],tuple(int(math.floor(v)) for v in p[3:6])) for n,k,p in r['ev'] if k=='snd' and p[0] in(88,126) and p[2]=='HOSTILE']
    outs=[(n,p) for n,k,p in r['ev'] if k=='out']
    for a,b in zip(snd,snd[1:]):
        g=b[0]-a[0]
        if g<=40: gaps[g]+=1; pairs[(a[1],b[1],min(g,12))]+=1
        if g<10: seqs.append((r['cap'][-6:],a,b))
print('gap histogram (ticks, <=40):',sorted(gaps.items()))
print('kinds by gap (<12 bucketed):',sorted(pairs.items()))
print('close pairs (<10 ticks):')
for s in seqs[:30]: print(' ',s)
