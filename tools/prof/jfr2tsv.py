"""jfr2tsv.py - build (or reuse) the collapsed-stack TSV for prof dumps by running jfrtool/JfrAgg.java.

Answers: "turn aeterna-prof-<id>.jfr into cpu-<id>.tsv" - one line per (second, stack):
weight<TAB>secondSinceRecordingStart<TAB>root;...;leaf. The j* scripts call the same code automatically when a TSV is
missing or older than its .jfr; run this to pre-build, force a rebuild, or export alloc samples / other threads.

After building, the TSV total is checked against the dump's jfr-summary (renderThread.cpuSamples for cpu,
renderThread.sampledAllocMB for alloc) and the result is printed as OK / MISMATCH.

examples:
  python -I tools/prof/jfr2tsv.py 1209-231850
  python -I tools/prof/jfr2tsv.py 1208-172616,1208-174745 1209-231850
  python -I tools/prof/jfr2tsv.py all
  python -I tools/prof/jfr2tsv.py latest --mode alloc
  python -I tools/prof/jfr2tsv.py 1209-231850 --thread "*" --force
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402

import proflib  # noqa: E402


def check(d, n, mode, thread, path):
    js = proflib.jfr_summary(d, n)
    if thread is not None or js is None:
        return "check: skipped (" + ("no jfr-summary" if js is None else "non-default thread") + ")"
    rt = js.get('renderThread') or {}
    tot = sum(w for w, _, _ in proflib.iter_tsv(path))
    # ProfJfr counts every render-thread event; JfrAgg skips events without a stack trace. So tsv <= summary always:
    # equal -> OK, less -> DIFF (stackless events, shown so it is never silent), more -> MISMATCH (wrong thread/file).
    if mode == 'cpu' and 'cpuSamples' in rt:
        ref = rt['cpuSamples']
        ok = 'OK' if tot == ref else (f"DIFF {tot - ref} ({100.0 * (tot - ref) / max(1, ref):.3f}%): stackless samples "
                                      f"skipped by JfrAgg" if tot < ref else 'MISMATCH')
        return f"check: tsv samples={tot} jfr-summary renderThread.cpuSamples={ref} -> {ok}"
    if mode == 'alloc' and 'sampledAllocMB' in rt:
        mb = tot / 1048576.0
        ref = rt['sampledAllocMB']
        half_ulp_of_print = 0.05 + 1e-9   # summary prints %.1f
        ok = 'OK' if abs(mb - ref) <= half_ulp_of_print else (f"DIFF {mb - ref:+.1f} MB: stackless samples skipped by "
                                                               f"JfrAgg" if mb < ref else 'MISMATCH')
        return f"check: tsv sampledAllocMB={mb:.1f} jfr-summary renderThread.sampledAllocMB={ref} -> {ok}"
    return "check: skipped (jfr-summary has no matching total)"


def main(argv=None):
    ap = argparse.ArgumentParser(prog='jfr2tsv.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('ids', nargs='+', help="dump ids (comma/space separated, e.g. 1209-231850), 'all' (every .jfr in --dir) "
                                           "or 'latest' (newest .jfr)")
    ap.add_argument('--mode', choices=('cpu', 'alloc', 'native'), default='cpu',
                    help="cpu = jdk.ExecutionSample (default), alloc = jdk.ObjectAllocationSample (weight = bytes), "
                         "native = jdk.NativeMethodSample (ProfJfr does not enable it, so normally empty)")
    ap.add_argument('--thread', default=None,
                    help="thread to keep (default: the dump's render thread from jfr-summary, else 'Render thread' -> "
                         "<mode>-<id>.tsv); '*' = all threads with the thread name as root frame -> <mode>-<id>@ALL.tsv")
    ap.add_argument('--force', action='store_true', help="rebuild even when a fresh TSV is cached")
    proflib.add_dir_arg(ap)
    proflib.add_tsv_args(ap)
    a = ap.parse_args(argv)
    d, tdir = proflib.resolve_dir(a), proflib.resolve_tsv_dir(a)
    ids = proflib.split_ids(a.ids)
    if ids == ['all']:
        ids = proflib.list_ids(d, 'jfr')
    elif ids == ['latest']:
        ids = proflib.list_ids(d, 'jfr')[-1:]
    if not ids:
        raise SystemExit(f"no .jfr dumps found in {d}")
    rc = 0
    for n in ids:
        path, status = proflib.ensure_tsv(n, d, tdir, mode=a.mode, thread=a.thread, force=a.force, java=a.java)
        c = check(d, n, a.mode, a.thread, path)
        if 'MISMATCH' in c:
            rc = 1
        print(f"{n} {a.mode}: {status} -> {path}\n   {c}")
    return rc


if __name__ == '__main__':
    sys.exit(main())
