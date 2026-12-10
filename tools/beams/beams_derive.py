# Creeper Beams solution list, derived offline. Inputs: the ADR room-coordinate mine (multi-player runs, block changes lossy) and
# the lossless per-room pairs (beams_ll_rooms.txt). Party members' uploads of one run are merged (start within 120 s, same pair
# sequence). Evidence per pair: kept / reverted, before / after the room's 4th solution beam. The ADR drops some reverts: the
# miss rate is measured on pairs that can't be solutions (beam > 4 blocks off the creeper). A pair is a solution when it was
# never seen turning back and was seen staying either in a lossless capture (recorder in range) or often enough in ADR that a
# wrong pair would show a revert with >= 99% odds. Any revert = wrong. Everything else: unseen (never refused at runtime).
import json,sys,math,collections,re,datetime
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
adr_path,ll_path,out_path=sys.argv[1],sys.argv[2],sys.argv[3]
DECOY=frozenset(((5,73,24),(8,80,8)))
C=(15.5,76.85,15.5)
CONF=0.01
def dist(k):
    a,b=sorted(k); a=[v+.5 for v in a]; b=[v+.5 for v in b]
    d=[b[i]-a[i] for i in range(3)]; L=sum(x*x for x in d)
    t=max(0,min(1,sum((C[i]-a[i])*d[i] for i in range(3))/L)) if L else 0
    return math.dist(C,[a[i]+t*d[i] for i in range(3)])
def pk(p): return frozenset((tuple(p['a']),tuple(p['b'])))
rows=[json.loads(l) for l in open(adr_path)]
rows=[r for r in rows if r['how']=='decoy']
def start(r): return datetime.datetime.strptime(r['id'][:15],'%Y%m%d-%H%M%S')
def seq(r): return [pk(p) for p in sorted(r['pairs'],key=lambda p:p['t'])]
rows.sort(key=start)
kept_rows=[]; merged=0
for r in rows:
    s=seq(r); dup=False
    for q in reversed(kept_rows):
        if (start(r)-start(q)).total_seconds()>120: break
        sq=seq(q); m=min(len(s),len(sq))
        if m>=2 and s[:m]==sq[:m]:
            dup=True; merged+=1
            if len(s)>len(sq): kept_rows[kept_rows.index(q)]=r
            break
    if not dup: kept_rows.append(r)
# strong = solution pairs by count (bootstrap for the completion tick), refined below
cnt=collections.Counter()
for r in kept_rows:
    for p in r['pairs']:
        if p['rev'] is None and p['watched']: cnt[pk(p)]+=1
strong={k for k,c in cnt.items() if c>=20 and k!=DECOY}
st=collections.defaultdict(lambda:[0,0,0,0])  # kept_before, rev_before, kept_after, rev_after
far=collections.Counter(); lanterns=collections.Counter()
for r in kept_rows:
    ps=sorted(r['pairs'],key=lambda p:p['t']); n=0; t4=None
    for p in ps:
        if pk(p) in strong and p['rev'] is None:
            n+=1
            if n==4: t4=p['t']; break
    for p in ps:
        k=pk(p)
        if len(k)!=2: continue
        for e in k: lanterns[e]+=1
        if k==DECOY or not p['watched']: continue
        after=t4 is not None and p['t']>t4
        kept=p['rev'] is None
        st[k][(2 if after else 0)+(0 if kept else 1)]+=1
        if dist(k)>4 and k not in strong: far['kept' if kept else 'rev']+=1
miss=far['kept']/max(1,far['kept']+far['rev'])
K=1
while miss**K>CONF: K+=1
# lossless pairs
ll=collections.defaultdict(lambda:[0,0])
RX=re.compile(r'^\s+\d+ \[\((\d+), (\d+), (\d+)\), \((\d+), (\d+), (\d+)\)\] \w+ rev=(None|\d+),(None|\d+)')
for line in open(ll_path,encoding='utf-8'):
    m=RX.match(line)
    if not m: continue
    a=tuple(map(int,m.group(1,2,3))); b=tuple(map(int,m.group(4,5,6))); k=frozenset((a,b))
    if k==DECOY: continue
    for e in k: lanterns[e]+=1
    ll[k][0 if m[7]=='None' else 1]+=1
valid=[]; wrong=[]; maybe=[]; conflicts=[]
for k in set(st)|set(ll):
    kb,rb,ka,ra=st[k]; lk,lr=ll[k]
    kept=kb+ka; rev=rb+ra+lr
    row=[*sorted(k)[0],*sorted(k)[1],kept,rb+ra,lk,lr]
    if rev==0 and (lk>=1 or kept>=K): valid.append(row)
    elif rev>0:
        if lk>=1: conflicts.append(row)
        wrong.append(row)
    else: maybe.append(row)
key=lambda r:(-r[6]-100*r[8],r[:6])
valid.sort(key=key); wrong.sort(key=lambda r:r[:6]); maybe.sort(key=lambda r:r[:6])
out={
 'source':f'derived offline from {len(kept_rows)} multi-player Creeper Beams rooms ({merged} party duplicates merged) and the lossless captures; '
          f'solution = never seen turning back and seen staying in a lossless capture or >= {K} times in the multi-player data '
          f'(its revert miss rate {miss:.3f} from {far["kept"]+far["rev"]} links that cannot be solutions, so a wrong pair kept {K} times has odds {miss**K:.4f}); '
          'wrong = seen turning back; maybe = seen staying too few times (treated as unseen). Rows: x,y,z,x,y,z,kept,reverted,losslessKept,losslessReverted',
 'rooms':len(kept_rows),'missRate':round(miss,4),'missRateLinks':far['kept']+far['rev'],'validMinKept':K,'confidence':1-CONF,
 'decoy':[[5,73,24,8,80,8]],
 'lanterns':[list(e) for e in sorted(lanterns)],
 'valid':valid,'wrong':wrong,'maybe':maybe,
}
json.dump(out,open(out_path,'w'),separators=(',',':'))
print('rooms',len(kept_rows),'merged',merged,'miss',round(miss,4),'n',far['kept']+far['rev'],'K',K)
print('valid',len(valid)); [print('  ',r,round(dist(frozenset((tuple(r[:3]),tuple(r[3:6])))),2)) for r in valid]
print('wrong',len(wrong),'maybe',len(maybe),'conflicts',conflicts)
print('maybe:',[(r,round(dist(frozenset((tuple(r[:3]),tuple(r[3:6])))),2)) for r in maybe])
print('lanterns',len(lanterns))
