# Creeper Beams solution list, derived offline. Inputs: the ADR room-coordinate mine (multi-player runs, block changes lossy) and
# the lossless per-room pairs (beams_ll_rooms.txt). Party members' uploads of one run are merged (start within 120 s, same pair
# sequence).
#
# Evidence counts only links formed BEFORE the room's 4th solution beam: after it the server no longer reliably turns a wrong
# pair back (3 of the 4 non-solution links formed after the 4th beam in the multi-player data stayed; the lossless capture d9fc31
# kept (9,81,20)-(24,74,6) after completion, which the old derivation counted as proof). The 4th beam is found with the list
# itself, iterated to a fixed point.
#
# The recorder's revert-miss rate is measured leave-one-out on pairs proven wrong by a SECOND revert (one revert dropped per pair,
# so the pair's selection as "wrong" doesn't bias the rate). Each unrefuted pair gets pWrong = P(wrong | kept k times, never
# reverted) = prior*m^k / (prior*m^k + (1-prior)), prior = the share of seen pairs that are wrong. A pair kept before completion
# in a lossless capture (recorder in range, nothing missed) is pWrong 0. Solution = pWrong <= MAX_P_WRONG; any revert = wrong;
# the rest unseen (never refused at runtime). The runtime solver picks, among the most beams that fit, the set with the least risk.
import json,sys,collections,re,datetime
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
adr_path,ll_path,out_path=sys.argv[1],sys.argv[2],sys.argv[3]
DECOY=frozenset(((5,73,24),(8,80,8)))
MAX_P_WRONG=0.01
def pk(a,b): return frozenset((tuple(a),tuple(b)))
rows=[json.loads(l) for l in open(adr_path)]
rows=[r for r in rows if r['how']=='decoy']
def start(r): return datetime.datetime.strptime(r['id'][:15],'%Y%m%d-%H%M%S')
def seq(r): return [pk(p['a'],p['b']) for p in sorted(r['pairs'],key=lambda p:p['t'])]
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
# ADR links per room: (t, key, kept, watched)
adr=[[(p['t'],pk(p['a'],p['b']),p['rev'] is None,p['watched']) for p in sorted(r['pairs'],key=lambda p:p['t'])] for r in kept_rows]
# lossless links per room: (t, key, kept, True)
RX=re.compile(r'^\s+(\d+) \[\((\d+), (\d+), (\d+)\), \((\d+), (\d+), (\d+)\)\] \w+ rev=(None|\d+),(None|\d+)')
ll=[]
for line in open(ll_path,encoding='utf-8'):
    if line.startswith('###'): ll.append([]); continue
    m=RX.match(line)
    if m and ll: ll[-1].append((int(m[1]),pk(m.group(2,3,4),m.group(5,6,7)) if False else frozenset((tuple(map(int,m.group(2,3,4))),tuple(map(int,m.group(5,6,7))))),m[8]=='None',True))
lanterns=collections.Counter()
for room in adr+ll:
    for _,k,_,_ in room:
        if len(k)==2:
            for e in k: lanterns[e]+=1

def split(rooms,valid):
    # per pair: [kept_before, rev_before, kept_after, rev_after]; per pair the list of before-completion outcomes
    st=collections.defaultdict(lambda:[0,0,0,0]); before=collections.defaultdict(list)
    for room in rooms:
        n=0; done=False
        for t,k,kept,watched in room:
            if len(k)!=2 or k==DECOY: continue
            if watched:
                st[k][(2 if done else 0)+(0 if kept else 1)]+=1
                if not done: before[k].append(kept)
            if not done and k in valid and kept:
                n+=1
                done=n>=4
    return st,before

valid=set()
for k,c in collections.Counter(k for room in adr for _,k,kept,w in room if kept and w).items():
    if c>=20 and k!=DECOY: valid.add(k)
for it in range(10):
    st,before=split(adr,valid)
    lst,_=split(ll,valid)
    # leave-one-out miss rate on pairs with >= 2 reverts before completion
    km=rm=0
    for k,o in before.items():
        revs=o.count(False)
        if revs<2: continue
        km+=o.count(True); rm+=revs-1
    miss=km/max(1,km+rm)
    seen={k for k in set(st)|set(lst) if st[k][0]+st[k][1]+lst[k][0]+lst[k][1]>0}
    refuted={k for k in seen if st[k][1]+st[k][3]+lst[k][1]+lst[k][3]>0}
    prior=len(refuted)/max(1,len(seen))
    def p_wrong(k):
        if k in refuted: return 1.0
        if lst[k][0]>=1: return 0.0
        w=prior*miss**st[k][0]
        return w/(w+(1-prior))
    new={k for k in seen if p_wrong(k)<=MAX_P_WRONG}
    if new==valid: break
    valid=new
print('iterations',it+1,'rooms',len(kept_rows),'merged',merged,'miss',round(miss,4),'missLinks',km+rm,'prior',round(prior,4))
def row(k):
    a,b=sorted(k)
    return [*a,*b,st[k][0],st[k][1],lst[k][0],lst[k][1],st[k][2]+lst[k][2],st[k][3]+lst[k][3],round(p_wrong(k),6)]
V=sorted((row(k) for k in valid),key=lambda r:(r[12],-r[6]-100*r[8],r[:6]))
W=sorted((row(k) for k in refuted),key=lambda r:r[:6])
M=sorted((row(k) for k in seen-valid-refuted),key=lambda r:r[:6])
out={
 'source':f'derived offline from {len(kept_rows)} multi-player Creeper Beams rooms ({merged} party duplicates merged) and the lossless captures; '
          'evidence = links formed before the room\'s 4th solution beam only (after it a wrong pair may stay); '
          f'revert miss rate {miss:.3f} leave-one-out on {km+rm} links of pairs reverted twice or more; prior wrong share {prior:.3f}; '
          f'solution = never reverted and pWrong <= {MAX_P_WRONG} (kept before completion in a lossless capture = 0); wrong = seen turning back; maybe = the rest. '
          'Rows: x,y,z,x,y,z,keptBefore,revBefore,llKeptBefore,llRevBefore,keptAfter,revAfter,pWrong',
 'rooms':len(kept_rows),'missRate':round(miss,4),'missRateLinks':km+rm,'priorWrong':round(prior,4),'maxPWrong':MAX_P_WRONG,
 'decoy':[[5,73,24,8,80,8]],
 'lanterns':[list(e) for e in sorted(lanterns)],
 'valid':V,'wrong':W,'maybe':M,
}
json.dump(out,open(out_path,'w'),separators=(',',':'))
print('valid',len(V)); [print('  ',r) for r in V]
print('wrong',len(W),'maybe',len(M))
print('maybe with evidence:',[r for r in M if r[6]>0 or r[8]>0])
