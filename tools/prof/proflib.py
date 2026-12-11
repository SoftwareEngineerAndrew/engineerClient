"""proflib - shared helpers for the tools/prof analysis scripts (Python stdlib only).

Path resolution (every script takes the flags; the env var applies when the flag is absent):
  --dir      / AETERNA_PROF_DIR  : instance .minecraft dir holding the aeterna-prof-<id>.* dumps
  --tsv-dir  / AETERNA_PROF_TSV  : cache dir for the JfrAgg TSVs (default tools/prof/.cache, git-ignored)
  --java     / AETERNA_PROF_JAVA : java launcher that runs jfrtool/JfrAgg.java (needs a JDK >= the one that wrote the .jfr)

short() / is_mod() / group_of() live here so every script normalises frames and buckets contexts identically.
Diagnostics go to stderr as tagged key=val lines ([PROF][...]) so stdout stays the report itself.
"""
import functools
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import time
from collections import Counter, defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
ENV_DIR, ENV_TSV, ENV_JAVA = "AETERNA_PROF_DIR", "AETERNA_PROF_TSV", "AETERNA_PROF_JAVA"
DEFAULT_DIR = "C:/Users/jonah/AppData/Roaming/PrismLauncher/instances/Skyblock Performance 26.3 TEST/minecraft"
DEFAULT_TSV_DIR = os.path.join(HERE, ".cache")
DEFAULT_JAVA = "C:/Program Files/Java/jdk-27.0.1.1/bin/java.exe"
JFRAGG = os.path.join(HERE, "jfrtool", "JfrAgg.java")
# ProfJfr samples the thread that ran /aeterna prof start; newer dumps name it in jfr-summary config.renderThread.
DEFAULT_THREAD = "Render thread"
DUMP_ID = re.compile(r"\d{4}-\d{6}")

# Piped stdout on Windows is cp1252: never crash a report on a stray non-ASCII name.
for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(errors="backslashreplace")
    except (AttributeError, ValueError):
        pass


def note(msg):
    print(msg, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- frame names / context groups

MOD_PREFIX = ("io.github.aeterna", "com.adm", "com.engineerclient", "adm.")
MIX = re.compile(r'\$[a-z]{2,4}\d{3}\$')          # Mixin handler uid, e.g. handler$bgg000$engineerclient$x
MXB = re.compile(r'\$mixinextras\$bridge\$\d+')
HEX = re.compile(r'0x[0-9a-f]{8,}')
LAM = re.compile(r'\$\$Lambda[/\.0-9a-zA-Z\$]*')


@functools.lru_cache(maxsize=None)
def is_mod(f):
    cls, _, m = f.rpartition('.')
    return cls.startswith(MOD_PREFIX) or '$engineerclient$' in m


@functools.lru_cache(maxsize=None)
def short(f):
    """'pkg.Class.method' -> 'Class.method' with Mixin uids / hex addresses / lambda suffixes stripped."""
    cls, _, m = f.rpartition('.')
    m = MIX.sub('$', m)
    m = MXB.sub('', m)
    c = cls.split('.')[-1]
    c = HEX.sub('0x?', c)
    c = LAM.sub('$$Lambda', c)
    return c + '.' + m


_AREA = {'DungeonClear': 'DC', 'Hub': 'HUB', 'DungeonHub': 'DH', 'PrivateIsland': 'PI'}
# BOSS only appears once window lines carry the game's own ctxGroup (group_of() has no boss mapping)
GROUPS = ('DC', 'BOSS', 'HUB', 'DH', 'PI', 'CLICK', 'SCREEN', 'LOAD', 'OTHER')


def group_of(ctx):
    """windows.jsonl ctx 'screen|<n>|area' -> DC/HUB/DH/PI/CLICK/SCREEN/LOAD/OTHER."""
    s, *_, area = ctx.split('|')
    if s == 'none':
        return _AREA.get(area, 'OTHER')
    if s == 'AdmClickGui':
        return 'CLICK'
    if s in ('ContainerScreen', 'ChatScreen', 'InventoryScreen'):
        return 'SCREEN'
    if s == 'LevelLoadingScreen':
        return 'LOAD'
    return 'OTHER'


# ---------------------------------------------------------------- paths / CLI

def norm_id(s):
    """Accept '1209-231850' or any path/filename containing 'aeterna-prof-1209-231850'."""
    m = re.search(r'aeterna-prof-(\d{4}-\d{6})', s)
    return m.group(1) if m else s


def split_ids(items):
    out = []
    for it in items:
        out.extend(norm_id(x) for x in it.split(',') if x)
    return out


def prof_path(d, n, suffix):
    return os.path.join(d, f"aeterna-prof-{n}.{suffix}")


def add_dir_arg(ap):
    ap.add_argument('--dir', default=None, metavar='DIR',
                    help=f"instance .minecraft dir with the aeterna-prof-* dumps (env {ENV_DIR}; default: {DEFAULT_DIR})")


def add_tsv_args(ap):
    ap.add_argument('--tsv-dir', default=None, metavar='DIR',
                    help=f"JfrAgg TSV cache dir (env {ENV_TSV}; default: {DEFAULT_TSV_DIR}). Missing/stale TSVs are "
                         f"generated from the dump's .jfr automatically")
    ap.add_argument('--java', default=None, metavar='JAVA',
                    help=f"java launcher for jfrtool/JfrAgg.java (env {ENV_JAVA}; default: {DEFAULT_JAVA} if present, "
                         f"else java on PATH)")


def resolve_dir(a):
    return getattr(a, 'dir', None) or os.environ.get(ENV_DIR) or DEFAULT_DIR


def resolve_tsv_dir(a):
    return getattr(a, 'tsv_dir', None) or os.environ.get(ENV_TSV) or DEFAULT_TSV_DIR


def java_exe(explicit=None):
    for c in (explicit, os.environ.get(ENV_JAVA)):
        if c:
            return c
    if os.path.exists(DEFAULT_JAVA):
        return DEFAULT_JAVA
    return shutil.which('java') or 'java'


def pop_legacy_dir(a, attr='names'):
    """Scratch-era helpers took the dump dir as the first positional arg; keep accepting that form."""
    names = getattr(a, attr)
    if names and not DUMP_ID.fullmatch(norm_id(names[0])) and os.path.isdir(names[0]):
        if a.dir is None:
            a.dir = names[0]
        note(f"[PROF][ARGS] first positional arg is a directory -> used as --dir ({names[0]})")
        setattr(a, attr, names[1:])


def list_ids(d, suffix):
    ids = []
    for p in glob.glob(os.path.join(d, f"aeterna-prof-*.{suffix}")):
        m = re.search(r'aeterna-prof-(\d{4}-\d{6})\.' + re.escape(suffix) + '$', os.path.basename(p))
        if m:
            ids.append((os.path.getmtime(p), m.group(1)))
    return [n for _, n in sorted(ids)]


# ---------------------------------------------------------------- dump metadata

@functools.lru_cache(maxsize=None)
def _json_or_none(p):
    try:
        with open(p, encoding='utf-8') as fh:
            return json.load(fh)
    except (OSError, ValueError):
        return None


def jfr_summary(d, n):
    return _json_or_none(prof_path(d, n, 'jfr-summary.json'))


def summary(d, n):
    return _json_or_none(prof_path(d, n, 'summary.json'))


def render_thread(d, n):
    return ((jfr_summary(d, n) or {}).get('config') or {}).get('renderThread') or DEFAULT_THREAD


def period_ms(d, n):
    """ms of CPU one ExecutionSample stands for = ProfJfr EXECUTION_PERIOD_MS, read from the dump's jfr-summary config.
    Dumps without a jfr-summary fall back to 1 ms (the period every dump so far was recorded with); the fallback is
    reported in the [PROF][COVERAGE] line so it is never silent."""
    v = ((jfr_summary(d, n) or {}).get('config') or {}).get('executionPeriodMs')
    if isinstance(v, (int, float)) and not isinstance(v, bool) and v > 0:
        return (int(v) if float(v).is_integer() else float(v)), 'jfr-summary'
    return 1, 'ASSUMED-no-jfr-summary'


def session_start_ms(d, n):
    """Wall-clock ms of the session start (window 't' counts from it): JfrAgg's time base. None for dumps before cp22."""
    v = ((summary(d, n) or {}).get('meta') or {}).get('sessionStartEpochMs')
    return v if isinstance(v, int) and not isinstance(v, bool) and v > 0 else None


def session_sec(d, n):
    return ((summary(d, n) or {}).get('meta') or {}).get('durationSec')


# ---------------------------------------------------------------- JFR -> TSV cache

def tsv_name(n, mode='cpu', thread=None):
    """cpu-<id>.tsv is the render thread; other threads get cpu-<id>@<slug>.tsv ('*' -> @ALL)."""
    if thread is None:
        return f"{mode}-{n}.tsv"
    slug = 'ALL' if thread == '*' else (re.sub(r'[^A-Za-z0-9]+', '_', thread).strip('_') or 'thread')
    return f"{mode}-{n}@{slug}.tsv"


def ensure_tsv(n, d, tsv_dir, mode='cpu', thread=None, force=False, java=None):
    """Return (tsv_path, status). Runs JfrAgg when the TSV is missing, older than the .jfr, or force=True.
    thread=None -> the dump's render thread, cached as <mode>-<id>.tsv. Writes <tsv>.tmp then renames, so an
    interrupted run never leaves a partial TSV that would later be trusted as cached."""
    out = os.path.join(tsv_dir, tsv_name(n, mode, thread))
    jfr = prof_path(d, n, 'jfr')
    have_jfr = os.path.exists(jfr)
    if not force and os.path.exists(out):
        if not have_jfr:
            return out, 'cached (no .jfr next to it to check staleness)'
        if os.path.getmtime(out) >= os.path.getmtime(jfr):
            return out, 'cached'
    if not have_jfr:
        raise SystemExit(f"[PROF][TSV] id={n} no {os.path.basename(out)} in {tsv_dir} and no {jfr} to build it from")
    os.makedirs(tsv_dir, exist_ok=True)
    th = thread if thread is not None else render_thread(d, n)
    tmp = out + '.tmp'
    cmd = [java_exe(java), JFRAGG, jfr, tmp, mode, th]
    start_ms = session_start_ms(d, n)
    if start_ms is not None:
        cmd.append(str(start_ms))
    else:
        note(f"[PROF][TSV] id={n} no meta.sessionStartEpochMs (dump before cp22): seconds counted from the first sample, APPROXIMATE")
    note(f"[PROF][TSV] id={n} mode={mode} thread='{th}' building {os.path.basename(out)} via {cmd[0]}")
    t0 = time.time()
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0 or not os.path.exists(tmp):
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise SystemExit(f"[PROF][TSV] id={n} JfrAgg failed rc={r.returncode}\n{(r.stderr or r.stdout)[-3000:]}")
    os.replace(tmp, out)
    return out, f"generated in {time.time() - t0:.1f}s: {r.stdout.strip()}"


def iter_tsv(path):
    """Raw TSV lines -> (weight:int, sec:int, stack:str)."""
    with open(path, encoding='utf-8') as fh:
        for line in fh:
            w, s, st = line.rstrip('\n').split('\t', 2)
            yield int(w), int(s), st


# ---------------------------------------------------------------- windows <-> samples

def load_windows(d, n):
    """windows.jsonl -> (secctx, frames, ts). Window 't' is the whole second at flush, so it covers TSV second t-1.
    frames[group] and frames['ALL'] sum the window frame counts. The group is the game's own 'ctxGroup' when the window
    line carries one (AbHarness.ctxGroup: the same groups as A/B blocks, incl. BOSS), else group_of(ctx) derived here;
    [PROF][CTXGROUP] on stderr counts both sources and every window where the two disagree."""
    secctx = {}
    frames = defaultdict(int)
    ts = []
    src = Counter()
    disagree = Counter()
    with open(prof_path(d, n, 'windows.jsonl'), encoding='utf-8') as fh:
        for l in fh:
            if not l.strip():
                continue
            o = json.loads(l)
            if o.get('type') != 'win':
                continue
            g = o.get('ctxGroup')
            ctx = o.get('ctx')
            if isinstance(g, str) and g:
                src['game'] += 1
                if isinstance(ctx, str) and '|' in ctx:
                    dg = group_of(ctx)
                    if dg != g:
                        disagree[(ctx, g, dg)] += 1
            else:
                g = group_of(ctx)
                src['derived'] += 1
            secctx[o['t'] - 1] = g
            frames[g] += o['frames']
            frames['ALL'] += o['frames']
            ts.append(o['t'])
    if src['game']:
        ex = "; ".join(f"{c}: game={g} derived={dg} x{k}" for (c, g, dg), k in disagree.most_common(4))
        note(f"[PROF][CTXGROUP] id={n} windows={src['game'] + src['derived']} fromGame={src['game']} "
             f"derived={src['derived']} disagree={sum(disagree.values())}" + (f" e.g. {ex}" if ex else ""))
    return secctx, frames, ts


# ---------------------------------------------------------------- sample -> ms calibration
#
# JFR's ExecutionSample does not deliver one sample per executionPeriodMs: on this machine the render thread gets
# ~0.45-0.52 samples per ms of Java time. calibrate() measures it per session: the summary's own wall timers wrap exactly
# these methods (MinecraftLatencyMixin: Minecraft.tick -> cpuPhasesAvgMs.tick; GameRendererMixin: GameRenderer.extract ->
# extractWorld + extractGui + hudCapture, which AeternaProfiler.recordExtractTotalNs splits exclusively), so samples whose
# stack holds the method, divided by that timer's session total, = samples per ms. cpuPhasesAvgMs is averaged over
# meta.totalFrames, so avg x totalFrames = total ms.

CALIB_REGIONS = (
    ('tick', 'net.minecraft.client.Minecraft.tick', ('tick',)),
    ('extract', 'net.minecraft.client.renderer.GameRenderer.extract', ('extractWorld', 'extractGui', 'hudCapture')),
)
# GameRenderer.renderLevel is mostly native Vulkan submission (not sampled by ExecutionSample): shown, never used.
CALIB_INFO = (
    ('renderLevel', 'net.minecraft.client.renderer.GameRenderer.renderLevel', ('worldSubmit',)),
)
CALIB_VERSION = 1


def calibrate(n, d, tsv_dir, java=None):
    """Render-thread samples per ms of Java time for dump n (cached as <tsv_dir>/calib-<id>.json, keyed by the TSV and
    summary.json mtimes). Returns dict: k (samples/ms), msPerSample, spreadPct (max-min of the used regions / k),
    regions [{region, marker, timers, samples, wallMs, samplesPerMs, used}], source ('calibrated' or 'NOMINAL ...')."""
    path, status = ensure_tsv(n, d, tsv_dir, java=java)
    if status != 'cached':
        note(f"[PROF][TSV] id={n} {status}")
    sp = prof_path(d, n, 'summary.json')
    stamp = [CALIB_VERSION, os.path.getmtime(path), os.path.getsize(path), os.path.getmtime(sp) if os.path.exists(sp) else None]
    cpath = os.path.join(tsv_dir, f"calib-{n}.json")
    c = _json_or_none(cpath)
    if c and c.get('stamp') == stamp:
        return c
    regions = CALIB_REGIONS + CALIB_INFO
    cnt = {name: 0 for name, _, _ in regions}
    markers = [(name, ';' + frame + ';') for name, frame, _ in regions]
    for w, _, st in iter_tsv(path):
        s2 = ';' + st + ';'
        for name, mk in markers:
            if mk in s2:
                cnt[name] += w
    sm = summary(d, n) or {}
    frames = (sm.get('meta') or {}).get('totalFrames')
    cp = sm.get('cpuPhasesAvgMs') or {}
    used_names = {r[0] for r in CALIB_REGIONS}
    rows = []
    for name, frame, keys in regions:
        wall = sum(cp[k] for k in keys) * frames if frames and all(k in cp for k in keys) else None
        rows.append({'region': name, 'marker': frame, 'timers': '+'.join(keys), 'samples': cnt[name], 'wallMs': wall,
                     'samplesPerMs': cnt[name] / wall if wall else None, 'used': name in used_names})
    use = [r for r in rows if r['used'] and r['samplesPerMs']]
    if use:
        k = sum(r['samples'] for r in use) / sum(r['wallMs'] for r in use)
        ratios = [r['samplesPerMs'] for r in use]
        spread = 100.0 * (max(ratios) - min(ratios)) / k
        source = 'calibrated'
    else:
        pm, psrc = period_ms(d, n)
        k, spread = 1.0 / pm, None
        source = f"NOMINAL 1 sample = executionPeriodMs ({psrc}): no summary timers or no marker samples"
    c = {'stamp': stamp, 'id': n, 'k': k, 'msPerSample': 1.0 / k, 'spreadPct': spread, 'regions': rows, 'source': source}
    try:
        with open(cpath, 'w', encoding='utf-8') as fh:
            json.dump(c, fh, indent=1)
        _json_or_none.cache_clear()
    except OSError as e:
        note(f"[PROF][CALIB] id={n} could not cache {cpath}: {e}")
    return c


def calib_line(c):
    """'1209-231850: 0.473 samples/ms -> 1 sample = 2.114 ms (tick 0.48 = 1601/3321ms, extract ...; spread 4.1%)'."""
    parts = []
    for r in c['regions']:
        if r['samplesPerMs'] is None:
            parts.append(f"{r['region']} n/a")
        else:
            parts.append(f"{r['region']}{'' if r['used'] else '[info, unused]'} {r['samplesPerMs']:.3f} = "
                         f"{r['samples']}/{r['wallMs']:.0f}ms")
    sp = f"; spread {c['spreadPct']:.1f}%" if c['spreadPct'] is not None else ""
    return (f"{c['id']}: {c['k']:.4f} samples/ms -> 1 sample = {c['msPerSample']:.3f} ms [{c['source']}] "
            f"({', '.join(parts)}{sp})")


def add_calib_args(ap):
    ap.add_argument('--raw', action='store_true',
                    help="uncalibrated: 1 sample = executionPeriodMs (1 ms so far), the scratch-era numbers. Default is "
                         "calibrated: 1 sample = 1/k ms with k measured per dump by calibrate()")


def sample_scale(n, d, tsv_dir, raw, java=None):
    """(ms per sample, label) for dump n: nominal executionPeriodMs when raw, else the per-session calibration."""
    if raw:
        pm, src = period_ms(d, n)
        return pm, f"raw periodMs={pm}({src})"
    c = calibrate(n, d, tsv_dir, java=java)
    return c['msPerSample'], f"calibrated msPerSample={c['msPerSample']:.4f}({c['source'].split(':')[0]})"


def iter_samples(n, d, tsv_dir, secctx, ts, java=None, raw=False):
    """Render-thread CPU samples of dump n -> (weight, group, raw_stack). weight = ms of Java time the sample stands
    for: samples x msPerSample (calibrated) or samples x executionPeriodMs (raw; identical to the plain sample count at
    the 1 ms period), so '/ frames * 1000' gives us/frame. Seconds with no window line fall into OTHER (never into a
    real group); their share is printed as [PROF][COVERAGE] because they inflate OTHER/ALL per-frame numbers."""
    path, status = ensure_tsv(n, d, tsv_dir, java=java)
    if status != 'cached':
        note(f"[PROF][TSV] id={n} {status}")
    scale, label = sample_scale(n, d, tsv_dir, raw, java)
    tot = unm = 0
    for w, s, st in iter_tsv(path):
        w *= scale
        g = secctx.get(s)
        if g is None:
            g = 'OTHER'
            unm += w
        tot += w
        yield w, g, st
    tr = f"{min(ts)}..{max(ts)}" if ts else "none"
    pct = 100.0 * unm / tot if tot else 0.0
    note(f"[PROF][COVERAGE] id={n} windows={len(ts)} tRange={tr} sessionSec={session_sec(d, n)} {label} "
         f"sampleMs={tot:.1f} unmappedMs={unm:.1f} unmappedPct={pct:.2f} -> counted as OTHER (no frames), inflates OTHER/ALL")


def print_calibration(ids, d, tsv_dir, raw, java=None):
    """Calibrated mode: one stdout line per dump with k and the per-region ratios. Raw mode prints nothing to stdout so
    --raw output stays identical to the scratch-era scripts; the [PROF][COVERAGE] stderr line still names the scale."""
    if raw:
        return
    print("calibration (us/frame below = samples / k / frames; --raw for 1 sample = executionPeriodMs):")
    for n in dict.fromkeys(ids):
        print("   " + calib_line(calibrate(n, d, tsv_dir, java=java)))
