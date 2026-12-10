"""jbuckets.py - render-thread Java CPU per frame split into subsystem buckets, baseline dump(s) vs a new dump.

Answers: "where did the per-frame Java CPU go between build A and build B, by subsystem, per context?"
Each sample goes to ONE bucket. Default (first match): walking its stack from the root, the first frame whose short
name matches any bucket regex decides. --deepest: the leaf-most matching frame decides instead, so work nested inside
another bucket (e.g. world overlays drawn from inside the entity pass) is charged to the inner bucket; compare both
when a change seems to vanish. Bucket order breaks ties within one frame; no match -> 'other'. TOTAL = all samples
of the group, so it depends on neither the regexes nor the attribution mode. Values: est. us/frame = samples x
ms-per-sample / group frames, calibrated per dump by default (proflib.calibrate, printed at the top); --raw = 1
sample per executionPeriodMs (the scratch-era numbers). Rows below 0.05 us/frame on both sides are hidden.

examples (the first is the raw sanity check: DC TOTAL 105.00 -> 163.27, HUB 250.06 -> 414.33):
  python -I tools/prof/jbuckets.py 1208-172616,1208-174745 1209-231850 DC,HUB,DH --raw
  python -I tools/prof/jbuckets.py 1208-172616,1208-174745 1209-231850 DC,HUB,DH --deepest
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import re  # noqa: E402
from collections import defaultdict  # noqa: E402

import proflib  # noqa: E402
from proflib import short  # noqa: E402

BUCKETS = [
    ("entityCull",     r"prefilterEntities|fastEntityVisible|SpatialVisibilityCache\.|EntityCulling\.|EntityCullPredicate"),
    ("entityExtract",  r"reuseOrExtract|engineerclient\$aeterna\$reuse$|RenderStateCache\.|LevelExtractor\.extractEntit|EntityRenderDispatcher\.extractEntity"),
    ("entitySubmit",   r"^LevelRenderer\.submitEntities$"),
    ("blockEntities",  r"submitBlockEntities|BlockEntityRenderDispatcher\.submit|extractBlockEntit"),
    ("featurePrepare", r"^FeatureRenderDispatcher\.prepareFrame$"),
    ("featureExecute", r"^FeatureRenderDispatcher\$PreparedFrame\.execute"),
    ("terrain",        r"SodiumWorldRenderer|DefaultChunkRenderer|TerrainMdi|RenderSectionManager|ChunkBuild"),
    ("particles",      r"ParticleEngine|ParticleGroup|ParticleRenderer"),
    ("worldOverlays",  r"WorldOverlay|RenderWorldLast|BoxBatch|RenderEvent|EventBus\$RenderInvoker|EventBus\$InvokerFactory"),
    ("hudKeys",        r"computeFingerprint|computeVanillaKeys"),
    ("hud",            r"beginRetainedHud|RetainedHudCache\.|^Hud\.extractRenderState$|endRetainedHud"),
    ("screen",         r"^Screen\.extractRenderStateWithTooltipAndSubtitles$|AdmClickGui\.extractRenderState|AbstractContainerScreen\.extractRenderState|ChatScreen\.extractRenderState"),
    ("guiRender",      r"^GuiRenderer\.render$|^GuiRenderer\.prepare"),
    ("packets",        r"processQueuedPackets"),
    ("clientTick",     r"^Minecraft\.tick$"),
    ("levelUpdate",    r"^ClientLevel\.update$"),
    ("pick",           r"^Minecraft\.pick$"),
    ("present",        r"present|Swapchain|acquire|Present"),
]
CB = [(n, re.compile(p)) for n, p in BUCKETS]


def bucket_of(sf, memo={}):
    b = memo.get(sf, 0)
    if b == 0:
        b = memo[sf] = next((nm for nm, rx in CB if rx.search(sf)), None)
    return b


def run(n, d, tsv_dir, java=None, raw=False, deepest=False):
    secctx, frames, ts = proflib.load_windows(d, n)
    agg = defaultdict(lambda: defaultdict(int))
    for w, g, st in proflib.iter_samples(n, d, tsv_dir, secctx, ts, java, raw):
        b = 'other'
        fr = st.split(';')
        for f in (reversed(fr) if deepest else fr):
            hit = bucket_of(short(f))
            if hit:
                b = hit
                break
        agg[g][b] += w
        agg['ALL'][b] += w
    return frames, agg


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jbuckets.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('base', help="baseline dump id(s), comma separated (pooled)")
    ap.add_argument('new', help="new dump id")
    ap.add_argument('groups', help="comma separated groups: DC HUB DH PI CLICK SCREEN LOAD OTHER ALL (BOSS once windows carry ctxGroup)")
    proflib.add_dir_arg(ap)
    ap.add_argument('--deepest', action='store_true', help="attribute each sample to its leaf-most bucket match (default: root-most)")
    proflib.add_tsv_args(ap)
    proflib.add_calib_args(ap)
    a = ap.parse_args(argv)
    d, tdir = proflib.resolve_dir(a), proflib.resolve_tsv_dir(a)
    base = proflib.split_ids([a.base])
    new = proflib.norm_id(a.new)
    groups = a.groups.split(',')
    proflib.print_calibration(base + [new], d, tdir, a.raw, a.java)
    if a.deepest:
        print("attribution: --deepest (leaf-most matching frame decides the bucket)")
    B = [run(n, d, tdir, a.java, a.raw, a.deepest) for n in base]
    N = run(new, d, tdir, a.java, a.raw, a.deepest)
    names = [b for b, _ in BUCKETS] + ['other']
    for g in groups:
        bf = sum(b[0][g] for b in B)
        nf = N[0][g]
        if not bf or not nf:
            print("skip", g)
            continue
        print(f"\n== {g}: est. Java us/frame (base={'+'.join(base)} frames={bf}, new frames={nf})")
        tb = tn = 0
        for nm in names:
            bv = sum(b[1][g][nm] for b in B) / bf * 1000
            nv = N[1][g][nm] / nf * 1000
            tb += bv
            tn += nv
            if bv > 0.05 or nv > 0.05:
                print(f"   {nm:15} {bv:7.2f} -> {nv:7.2f}  ({nv-bv:+7.2f})")
        print(f"   {'TOTAL':15} {tb:7.2f} -> {tn:7.2f}  ({tn-tb:+7.2f})")


if __name__ == '__main__':
    main()
