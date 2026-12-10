# ADR revert-miss rate: pairs that can't be solutions (beam > 4 blocks from the creeper's middle), formed while watched, split by
# before/after the room's 4th solution beam. kept/(kept+reverted) = how often a wrong link's revert is missing from the data.
import json,sys,collections,math
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
S=set()
for l in open(sys.argv[2]):
    a,b=l.strip().split('|'); S.add(frozenset((tuple(map(int,a.split(','))),tuple(map(int,b.split(','))))))
D=frozenset(((5,73,24),(8,80,8)))
C=(15.5,76.85,15.5)
def dist(k):
    a,b=sorted(k); a=[v+.5 for v in a]; b=[v+.5 for v in b]
    d=[b[i]-a[i] for i in range(3)]; L=sum(x*x for x in d)
    t=max(0,min(1,sum((C[i]-a[i])*d[i] for i in range(3))/L)) if L else 0
    return math.dist(C,[a[i]+t*d[i] for i in range(3)])
far=collections.Counter(); ages=collections.Counter(); per=collections.defaultdict(lambda:[0,0,0,0])
for l in open(sys.argv[1]):
    r=json.loads(l)
    if r['how']!='decoy': continue
    ps=sorted(r['pairs'],key=lambda p:p['t'])
    n=0; t4=None
    for p in ps:
        k=frozenset((tuple(p['a']),tuple(p['b'])))
        if k in S and p['rev'] is None:
            n+=1
            if n==4: t4=p['t']; break
    for p in ps:
        k=frozenset((tuple(p['a']),tuple(p['b'])))
        if len(k)!=2 or k==D or k in S or not p['watched']: continue
        after=t4 is not None and p['t']>t4
        kept=p['rev'] is None
        st=per[k]; st[(2 if after else 0)+(0 if kept else 1)]+=1
        if dist(k)>4:
            far[('after' if after else 'before','kept' if kept else 'reverted')]+=1
            if not kept: ages[p['rev']]+=1
print('far (>4) wrong links:',dict(far))
for w in ('before','after'):
    k=far[(w,'kept')]; v=far[(w,'reverted')]
    print(f'  {w} completion: miss rate {k}/{k+v} = {k/max(1,k+v):.3f}')
print('revert ages of far pairs:',sorted(ages.items()))
print('\nnon-strong pairs (dist, before kept/reverted, after kept/reverted):')
for k,(bk,br,ak,ar) in sorted(per.items(),key=lambda x:dist(x[0])):
    if bk+br+ak+ar>=2 or dist(k)<3.5: print(f'  {dist(k):5.2f} before {bk}/{br} after {ak}/{ar}',sorted(k))
