"""ab_report.py - /aeterna prof auto (randomized A/B harness) report: factors ranked by |t| per context and pooled,
plus an independent WLS re-fit from the blocks file that cross-checks every in-game estimate.

Answers: "which settings measurably change frameUs (or any other metric), in which context, by how much - and do the
in-game numbers hold up when re-fitted outside the game?"

Inputs (newest .ab.json in --dir unless an id or path is given):
  aeterna-prof-<id>.ab.json          design (factors, metrics, covariates, contexts, weight, ...) + in-game results
  aeterna-prof-<id>.ab-blocks.jsonl  one line per written block: i, tMs, ctx, ctxKey, focused, frames, settleFrames,
                                     w (counted ms), on (bitstring in design.factors order, 1 = forced ON), m{}, cov{}

Model (mirrors AbAnalysis / AbRegression): metric ~ intercept + factor indicators + context dummies (pooled only;
reference = most frequent usable context, ties -> design order) + covariates, weighted least squares with weight = w
(counted ms; frames per block is an outcome, so it is never the weight). Usable block = focused and ctx != LOAD;
non-finite covariates enter as 0 like in-game; a fit uses the rows with w > 0 and a finite metric. A column is dropped
when its Cholesky pivot is not > k*ulp(1.0)*a_jj (zero variance or exact collinearity; earlier columns win).
byContext models have no context dummies and are fitted only when usable n > 1 + factors + covariates.

effect = metric(forced ON) - metric(forced OFF) with everything else held fixed; for time metrics negative = ON is
cheaper. t = effect / se. Rows with |t| >= --flag-t are marked ***; *?* = the refit disagrees about the flag. The
closing summary lists every flag and how many a run where no factor mattered would produce by chance.

Cross-check: the refit takes an independent numerical route (weighted-mean centering + unit-diagonal scaling before
Cholesky) and is compared with every in-game effect / se / t, context and covariate coefficient, n / p / dof, sigma
(convention detected), r2, intercept (reference detected) and dropped-factor set. Allowed difference = print rounding
of the in-game number (--sig-digits) + the first-order worst case of the blocks file's own %.6g rounding of y,
covariates and w, propagated exactly through the fit for that one estimate (the game fitted full-precision values)
+ --xcheck-tol x SE for floating-point differences between the two solvers. The rounding part is a bound, not a
z-score, so legitimate differences never exceed it. Verdict per table: OK / WARN (sigma, r2 or intercept
convention) / MISMATCH (estimates, n/p/dof or dropped factors).

examples:
  python -I tools/prof/ab_report.py                          newest run, metric frameUs, every scope
  python -I tools/prof/ab_report.py 1210-153012 --metric frameUs,p99Us --ctx pooled,DC --top 15
  python -I tools/prof/ab_report.py --metric all --top 5
  python -I tools/prof/ab_report.py --list-metrics
  python -I tools/prof/ab_report.py --selftest
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import argparse  # noqa: E402
import contextlib  # noqa: E402
import io  # noqa: E402
import json  # noqa: E402
import math  # noqa: E402
import random  # noqa: E402
import shutil  # noqa: E402
import tempfile  # noqa: E402
from collections import Counter  # noqa: E402

import proflib  # noqa: E402

ULP1 = math.ulp(1.0)
NAN = float('nan')
INTERCEPT = '(intercept)'
LOAD = 'LOAD'


def finite(x):
    return isinstance(x, (int, float)) and not isinstance(x, bool) and math.isfinite(x)


def round_half(v, sig):
    """Largest rounding error of v printed with %.<sig>g (AbAnalysis.num writes every number with %.6g)."""
    if not finite(v) or v == 0:
        return 0.0
    return 0.5 * 10.0 ** (math.floor(math.log10(abs(v))) - (sig - 1))


def fs(x, dp=4):
    if not finite(x):
        return 'n/a'
    ax = abs(x)
    if ax and (ax >= 1e6 or ax < 10.0 ** -dp):
        return f"{x:.3e}"
    return f"{x:.{dp}f}"


# ------------------------------------------------------------------------------------------------ statistics

def _betacf(a, b, x):
    tiny = 1e-300
    qab, qap, qam = a + b, a + 1.0, a - 1.0
    c = 1.0
    d = 1.0 - qab * x / qap
    d = 1.0 / (d if abs(d) > tiny else tiny)
    h = d
    for m in range(1, 5000):
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > tiny else tiny)
        c = 1.0 + aa / c
        c = c if abs(c) > tiny else tiny
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > tiny else tiny)
        c = 1.0 + aa / c
        c = c if abs(c) > tiny else tiny
        de = d * c
        h *= de
        if abs(de - 1.0) < 1e-15:
            break
    return h


def t_tail2(t, dof):
    """Two-sided P(|T_dof| >= |t|) (regularized incomplete beta; the normal tail once dof > 1e5, where they agree)."""
    if not finite(t) or not finite(dof) or dof <= 0:
        return NAN
    if dof > 1e5:
        return math.erfc(abs(t) / math.sqrt(2.0))
    x = dof / (dof + t * t)
    if x >= 1.0:
        return 1.0
    if x <= 0.0:
        return 0.0
    a, b = dof / 2.0, 0.5
    bt = math.exp(math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b) + a * math.log(x) + b * math.log1p(-x))
    if x < (a + 1.0) / (a + b + 2.0):
        return bt * _betacf(a, b, x) / a
    return 1.0 - bt * _betacf(b, a, 1.0 - x) / b


def chol_seq(A, tol):
    """Left-looking Cholesky that drops column k when its pivot (what is left after the kept earlier columns) is not
    > tol[k]; earlier columns win, as in AbRegression. Returns (kept, {k: L row over kept-so-far + diag}, [(k, pivot)])."""
    keep, L, drops = [], {}, []
    for k in range(len(A)):
        Ak = A[k]
        l = []
        for t, j in enumerate(keep):
            Lj = L[j]
            l.append((Ak[j] - math.sumprod(l, Lj[:t])) / Lj[t])
        piv = Ak[k] - math.sumprod(l, l)
        if not piv > tol[k]:
            drops.append((k, piv))
            continue
        l.append(math.sqrt(piv))
        L[k] = l
        keep.append(k)
    return keep, L, drops


def chol_solve(L, b):
    m = len(b)
    y = []
    for i in range(m):
        Li = L[i]
        y.append((b[i] - math.sumprod(Li[:i], y)) / Li[i])
    x = [0.0] * m
    for i in range(m - 1, -1, -1):
        s = y[i]
        for r in range(i + 1, m):
            s -= L[r][i] * x[r]
        x[i] = s / L[i][i]
    return x


def chol_invdiag(L):
    """diag((L L^T)^-1) = column sums of squares of L^-1."""
    out = []
    for j in range(len(L)):
        v = [1.0 / L[j][j]]
        for i in range(j + 1, len(L)):
            v.append(-math.sumprod(L[i][j:i], v) / L[i][i])
        out.append(math.sumprod(v, v))
    return out


class Fit:
    pass


class Model:
    """One design matrix (rows already filtered like AbRegression: w > 0, finite y). Keep/drop decisions copy the
    in-game rule on the raw normal matrix; estimates come from an independent route (weighted-mean centering + unit
    diagonal scaling) so a numerical problem in either implementation shows up as a cross-check difference."""

    def __init__(self, X, w, names, pivot_rule='own', hcov=None, hw=None, cluster=None):
        n, k = len(X), len(names)
        self.hcov, self.hw, self._pre = hcov, hw, None
        # AbRegression CR1: cluster id per row (in-game: the block's slow segment); None = no cluster SE (old blocks files)
        self.cluster = cluster
        self.n, self.k, self.names, self.w = n, k, names, w
        cols = [[r[j] for r in X] for j in range(k)]
        wcols = [[a * b for a, b in zip(w, c)] for c in cols]
        A = [[0.0] * k for _ in range(k)]
        for a in range(k):
            for b in range(a, k):
                A[a][b] = A[b][a] = math.sumprod(wcols[a], cols[b])
        if pivot_rule == 'maxdiag':
            md = max((A[j][j] for j in range(k)), default=0.0)
            tol = [k * ULP1 * md] * k
            self.tol_desc = f"k*ulp(1)*maxDiag (k={k})"
        else:
            tol = [k * ULP1 * A[j][j] for j in range(k)]
            self.tol_desc = f"k*ulp(1)*a_jj (k={k})"
        keep, _, drops = chol_seq(A, tol)
        self.dropped = {}
        for j, piv in drops:
            cj = cols[j]
            const = not cj or all(v == cj[0] for v in cj)
            self.dropped[names[j]] = 'zero variance' if const else f"collinear (pivot {piv:.3g} <= tol {tol[j]:.3g})"
        W = sum(w)
        self.W = W
        kc = [j for j in keep if j != 0]
        means = [math.sumprod(w, cols[j]) / W for j in kc]
        Z = [[v - mu for v in cols[j]] for j, mu in zip(kc, means)]
        WZ = [[a * b for a, b in zip(w, z)] for z in Z]
        m = len(kc)
        B = [[0.0] * m for _ in range(m)]
        for a in range(m):
            for b in range(a, m):
                B[a][b] = B[b][a] = math.sumprod(WZ[a], Z[b])
        sc = [math.sqrt(B[i][i]) if B[i][i] > 0 else 1.0 for i in range(m)]
        Bs = [[B[a][b] / (sc[a] * sc[b]) for b in range(m)] for a in range(m)]
        keep2, L, drops2 = chol_seq(Bs, [m * ULP1] * m)
        for i, piv in drops2:
            self.dropped[names[kc[i]]] = f"numerically singular in the refit after centering (pivot {piv:.3g}); in-game kept it"
        self.kc = [kc[i] for i in keep2]
        self.means = [means[i] for i in keep2]
        self.Z = [Z[i] for i in keep2]
        self.WZ = [WZ[i] for i in keep2]
        self.sc = [sc[i] for i in keep2]
        self.L = [L[i] for i in keep2]
        self.invdiag = chol_invdiag(self.L)
        self.p = 1 + len(self.kc)
        self.dof = n - self.p
        self.mean_of = {names[j]: mu for j, mu in zip(self.kc, self.means)}

    def _cluster_se(self, res):
        """CR1 sandwich over the slope columns, from the centered design: the slope block of (X'WX)^-1 X' u_g equals
        B^-1 sum_g w_i e_i z_i (B = Z'WZ), so profiling the intercept out changes nothing. Scale G/(G-1) * (n-1)/dof."""
        m = len(self.kc)
        if self.cluster is None or self.dof <= 0:
            return [NAN] * m, 0
        sums = {}
        for i, g in enumerate(self.cluster):
            we = self.w[i] * res[i]
            acc = sums.get(g)
            if acc is None:
                acc = sums[g] = [0.0] * m
            for a in range(m):
                acc[a] += we * self.Z[a][i]
        G = len(sums)
        if G < 2:
            return [NAN] * m, G
        scale = (G / (G - 1.0)) * ((self.n - 1.0) / self.dof)
        tot = [0.0] * m
        for u in sums.values():
            v = chol_solve(self.L, [u[a] / self.sc[a] for a in range(m)])
            for a in range(m):
                c = v[a] / self.sc[a]
                tot[a] += c * c
        return [math.sqrt(scale * t) for t in tot], G

    def _rounding_pre(self):
        """Metric-independent part of the rounding bound. a_ji = d beta_j / d y_i = (B^-1 z_i w_i)_j with B = Z'WZ; the
        derivatives below use Z'W1 = 0 and Z'Wr = 0 (weighted centering, normal equations) so centering terms vanish."""
        if self._pre is not None:
            return self._pre
        m, n, w, W = len(self.kc), self.n, self.w, self.W
        unit = [[1.0 if a == b else 0.0 for b in range(m)] for a in range(m)]
        bs = [chol_solve(self.L, unit[a]) for a in range(m)]
        binv = [[bs[a][b] / (self.sc[a] * self.sc[b]) for b in range(m)] for a in range(m)]
        rows = list(zip(*self.Z)) if m else [()] * n
        A = [[wi * math.sumprod(bj, zi) for bj in binv] for wi, zi in zip(w, rows)]
        absA = [list(map(abs, col)) for col in zip(*A)] if m else []
        absBz = [[x / wi for x, wi in zip(col, w)] for col in absA]
        cpos = [(pos, self.names[j][4:]) for pos, j in enumerate(self.kc) if self.names[j].startswith('cov:')]
        hcov = self.hcov or {}
        hx = [hcov.get(k) or [0.0] * n for _, k in cpos]
        hw = self.hw or [0.0] * n
        SA = [[math.sumprod(absA[j], h) for h in hx] for j in range(m)]
        ma = [math.sumprod(self.means, ai) for ai in A]
        c0 = [abs(wi / W - x) for wi, x in zip(w, ma)]            # d intercept / d y_i
        cw = [abs(1.0 / W - x / wi) for wi, x in zip(w, ma)]      # d intercept / d w_i per unit residual
        C0X = [math.sumprod(c0, h) for h in hx]
        mb = [math.sumprod(self.means, [binv[j][p] for j in range(m)]) for p, _ in cpos]
        # relative change of diag(B^-1)_jj: covariate rounding moves B by X'WZ + Z'WX, weight rounding by z_i z_i'
        dbinv = [(2.0 * sum(abs(binv[j][p]) * SA[j][c] for c, (p, _) in enumerate(cpos)) +
                  math.sumprod([x * x for x in absBz[j]], hw)) / binv[j][j] for j in range(m)]
        hxbar = {k: math.sumprod(w, h) / W for (_, k), h in zip(cpos, hx)}
        self._pre = (binv, absA, absBz, cpos, hx, hw, SA, c0, cw, C0X, mb, dbinv, hxbar)
        return self._pre

    def solve(self, y, hy=None):
        n, w, W = self.n, self.w, self.W
        ybar = math.sumprod(w, y) / W
        yc = [v - ybar for v in y]
        g = chol_solve(self.L, [math.sumprod(wz, yc) / s for wz, s in zip(self.WZ, self.sc)])
        coef = [gi / s for gi, s in zip(g, self.sc)]
        res = yc
        for cj, zj in zip(coef, self.Z):
            res = [r - cj * z for r, z in zip(res, zj)]
        sse = math.sumprod([a * b for a, b in zip(w, res)], res)
        sst = math.sumprod([a * b for a, b in zip(w, yc)], yc)
        ok = self.dof > 0
        s2 = sse / self.dof if ok else NAN
        f = Fit()
        f.n, f.p, f.dof, f.tol_desc = n, self.p, self.dof, self.tol_desc
        f.intercept = ybar - math.sumprod(coef, self.means)
        f.sigma_row = math.sqrt(s2 / (W / n)) if ok else NAN   # AbRegression: residual SD of a row of average weight
        f.sigma_w = math.sqrt(s2) if ok else NAN               # per unit weight (one counted ms)
        f.r2 = 1.0 - sse / sst if sst > 0 else NAN
        sec, f.clusters = self._cluster_se(res)
        f.sec = {}
        f.coef = {}
        for idx, j in enumerate(self.kc):
            se = math.sqrt(s2 * self.invdiag[idx]) / self.sc[idx] if ok else NAN
            est = coef[idx]
            f.sec[self.names[j]] = sec[idx]
            # AbAnalysis.tOf: t uses seCluster when there are at least 2 clusters (slow factors share a segment's drift)
            use = sec[idx] if f.clusters >= 2 else se
            f.coef[self.names[j]] = (est, se, est / use if finite(use) and use > 0 else NAN)
        f.dropped = dict(self.dropped)
        f.mean_of = self.mean_of
        f.rb, f.rse, f.rb_int, f.rel_s, f.rsig_row, f.rsig_w, f.rr2, f.hxbar = {}, {}, 0.0, 0.0, 0.0, 0.0, 0.0, {}
        if hy is not None:
            self._rounding_bound(f, coef, res, yc, sse, sst, hy)
        return f

    def _rounding_bound(self, f, coef, res, yc, sse, sst, hy):
        """First-order worst case of how far the blocks file's own %.6g rounding (inputs y, covariates, w; each off by
        at most half a unit in the 6th digit) can move each refit estimate away from the full-precision in-game fit.
        A bound, not a standard deviation: legitimate rounding can never exceed it, so no z-score constant is needed.
            d beta_j     <= sum_i |a_ji| hy_i + sum_k (|beta_k| sum_i |a_ji| hx_ik + |Binv_jk| sum_i w_i |r_i| hx_ik)
                            + sum_i |a_ji / w_i| |r_i| hw_i
            d SSE        <= 2 sum_i w_i |r_i| (hy_i + sum_k |beta_k| hx_ik) + sum_i r_i^2 hw_i   (envelope: beta optimal)
            d se_j / se_j <= dSSE / 2SSE + d Binv_jj / 2Binv_jj ;  d t_j <= d beta_j / se_j + |t_j| d se_j / se_j"""
        binv, absA, absBz, cpos, hx, hw, SA, c0, cw, C0X, mb, dbinv, hxbar = self._rounding_pre()
        w, W = self.w, self.W
        ar = [abs(r) for r in res]
        war = [a * b for a, b in zip(w, ar)]
        rhw = [a * b for a, b in zip(ar, hw)]
        bk = [abs(coef[p]) for p, _ in cpos]
        WRX = [math.sumprod(war, h) for h in hx]
        dsse = (2.0 * math.sumprod(war, hy) + 2.0 * math.sumprod(bk, WRX) +
                math.sumprod([r * r for r in res], hw))
        rel_s = 0.5 * dsse / sse if sse > 0 else (math.inf if dsse > 0 else 0.0)
        for pos, j in enumerate(self.kc):
            b = (math.sumprod(absA[pos], hy) + math.sumprod(absBz[pos], rhw) +
                 sum(bk[c] * SA[pos][c] + abs(binv[pos][p]) * WRX[c] for c, (p, _) in enumerate(cpos)))
            f.rb[self.names[j]] = b
            f.rse[self.names[j]] = rel_s + 0.5 * dbinv[pos]
        f.rb_int = (math.sumprod(c0, hy) + math.sumprod(cw, rhw) +
                    sum(bk[c] * C0X[c] + abs(mb[c]) * WRX[c] for c in range(len(cpos))))
        f.rel_s = rel_s
        f.rsig_w = rel_s
        f.rsig_row = rel_s + 0.5 * sum(hw) / W
        dsst = 2.0 * math.sumprod([a * abs(b) for a, b in zip(w, yc)], hy) + math.sumprod([v * v for v in yc], hw)
        f.rr2 = (dsse + sse / sst * dsst) / sst if sst > 0 else NAN
        f.hxbar = hxbar


# ------------------------------------------------------------------------------------------------ input

def coding_cols(design):
    """AbAnalysis coding: 'nested' (design.coding) = factor column on_f AND every ancestor on, plus one leak column per factor
    with ancestors (on_f AND some ancestor off, after all factor columns); anything else = plain on bits."""
    fl = design.get('factors') or []
    F = [f['id'] for f in fl]
    if design.get('coding') != 'nested':
        return F, [[] for _ in F], []
    pos = {fid: i for i, fid in enumerate(F)}
    anc = [[pos[a] for a in (f.get('parents') or []) if a in pos] for f in fl]
    leak = [i for i in range(len(F)) if anc[i]]
    return F, anc, leak


def coded_row(bits, anc, leak):
    """bits: list of 0.0/1.0 per factor -> factor columns then leak columns (AbAnalysis.fit order)."""
    par = [all(bits[a] == 1.0 for a in an) for an in anc]
    row = [1.0 if bits[i] == 1.0 and par[i] else 0.0 for i in range(len(bits))]
    row += [1.0 if bits[i] == 1.0 and not par[i] else 0.0 for i in leak]
    return row


def find_ab(arg, d):
    if arg and os.path.isfile(arg):
        return arg
    if arg:
        p = proflib.prof_path(d, proflib.norm_id(arg), 'ab.json')
        if not os.path.exists(p):
            raise SystemExit(f"[AB] no {p}")
        return p
    ids = proflib.list_ids(d, 'ab.json')
    if not ids:
        raise SystemExit(f"[AB] no aeterna-prof-*.ab.json in {d} (run /aeterna prof auto first, or pass --dir / an id)")
    return proflib.prof_path(d, ids[-1], 'ab.json')


def load_ab(path):
    with open(path, encoding='utf-8') as fh:
        doc = json.load(fh)
    bpath = path[:-len('.ab.json')] + '.ab-blocks.jsonl' if path.endswith('.ab.json') else None
    lines, bad = [], []
    if bpath and os.path.exists(bpath):
        with open(bpath, encoding='utf-8') as fh:
            for ln, line in enumerate(fh, 1):
                if not line.strip():
                    continue
                try:
                    lines.append(json.loads(line))
                except ValueError:
                    bad.append(ln)
    else:
        bpath = None
    return doc, lines, bad, bpath


class AB:
    """Blocks file mapped onto the in-game model (AbAnalysis.usable: focused and ctx != LOAD)."""

    def __init__(self, design, lines, bad, sig=6):
        self.design, self.sig = design, sig
        fl = design.get('factors') or []
        self.F, self.anc, self.leak = coding_cols(design)
        self.fmeta = {f['id']: f for f in fl}
        self.covs = list(design.get('covariates') or [])
        self.ctx_order = list(design.get('contexts') or [])
        self.metrics = list(design.get('metrics') or [])
        wname = design.get('weight')
        self.wkey = {'countedMs': 'w', 'frames': 'frames'}.get(wname) or ('w' if any('w' in b for b in lines) else 'frames')
        self.wname = wname
        self.nlines = len(lines) + len(bad)
        self.skip = Counter(badJson=len(bad))
        self.cov_nonfinite = Counter()
        self.focused_valid = 0
        self.focused_on = [0] * len(self.F)
        self.rows = []
        nF = len(self.F)
        for b in lines:
            on = b.get('on')
            if not isinstance(on, str) or len(on) != nF or set(on) - {'0', '1'}:
                self.skip['badBits'] += 1
                continue
            if b.get('focused') is False:
                self.skip['unfocused'] += 1
                continue
            self.focused_valid += 1
            for j, ch in enumerate(on):
                if ch == '1':
                    self.focused_on[j] += 1
            if b.get('ctx') == LOAD:
                self.skip['loadCtx'] += 1
                continue
            cov = b.get('cov') or {}
            for k in self.covs:
                if not finite(cov.get(k)):
                    self.cov_nonfinite[k] += 1
            self.rows.append(b)
        self.bits = [[1.0 if ch == '1' else 0.0 for ch in r['on']] for r in self.rows]
        self.ctx_count = Counter(r.get('ctx') for r in self.rows)
        self.extra_ctx = sorted(c for c in self.ctx_count if c not in self.ctx_order)
        present = [c for c in self.ctx_order if self.ctx_count[c]] + self.extra_ctx
        self.ctx_present = present
        # AbAnalysis.fitPooled: most frequent usable context, ties -> earlier in design order
        self.ref = max(present, key=lambda c: (self.ctx_count[c], -present.index(c))) if present else None

    def ctx_fittable(self, scope):
        return self.ctx_count.get(scope, 0) > 1 + len(self.F) + len(self.leak) + len(self.covs)

    def matrix(self, scope, metric):
        names = [INTERCEPT] + self.F + ['leak:' + self.F[i] for i in self.leak]
        dummies = [c for c in self.ctx_present if c != self.ref] if scope == 'pooled' else []
        names += ['ctx:' + c for c in dummies] + ['cov:' + k for k in self.covs]
        idx, X, y, w, hy, hw, cl = [], [], [], [], [], [], []
        hcov = {k: [] for k in self.covs}
        for i, r in enumerate(self.rows):
            if scope != 'pooled' and r.get('ctx') != scope:
                continue
            v = (r.get('m') or {}).get(metric)
            wt = r.get(self.wkey)
            if not finite(v) or not finite(wt) or wt <= 0:
                continue
            c = r.get('ctx')
            cov = r.get('cov') or {}
            cv = [float(cov[k]) if finite(cov.get(k)) else 0.0 for k in self.covs]
            idx.append(i)
            cl.append(r.get('seg'))
            X.append([1.0] + coded_row(self.bits[i], self.anc, self.leak) + [1.0 if c == dc else 0.0 for dc in dummies] + cv)
            y.append(float(v))
            w.append(float(wt))
            hy.append(round_half(v, self.sig))
            hw.append(round_half(wt, self.sig) if self.wkey == 'w' else 0.0)
            for k, x in zip(self.covs, cv):
                hcov[k].append(round_half(x, self.sig))
        # every row needs a segment for CR1 (blocks files before the 'seg' field: model SE only)
        return idx, X, y, w, hy, hcov, hw, names, (cl if cl and all(c is not None for c in cl) else None)

    def meta(self, fid):
        m = self.fmeta.get(fid) or {}
        s = f"{m.get('module', '?')} / {m.get('setting', '?')}, def {'ON' if m.get('default') else 'OFF'}"
        if m.get('moduleEnabled') is False:
            s += ", module off"
        if m.get('reviewed') is False:
            s += ", unreviewed"
        return s


# ------------------------------------------------------------------------------------------------ report

def print_header(path, doc, ab, bpath):
    d = ab.design
    print(f"== A/B {os.path.basename(path)}  schemaVersion={doc.get('schemaVersion')}")
    keys = ('blocks', 'blocksKept', 'blocksDropped', 'blocksUnfocused', 'loadSkips', 'seconds', 'durationSec', 'blockMs',
            'settleMs', 'pOn', 'seed', 'weight', 'fpsLimit', 'vsync', 'renderDistance')
    print("   design: " + " ".join(f"{k}={d[k]}" for k in keys if k in d))
    print(f"   factors={len(ab.F)} metrics={len(ab.metrics)} covariates={ab.covs} contexts={ab.ctx_order}")
    sk = d.get('skipped') or []
    if sk:
        print(f"   settings the harness skipped ({len(sk)}): " + "; ".join(
            f"{s.get('module')}/{s.get('setting')} ({s.get('reason')})" for s in sk))
    if 'tunables' in d:
        print("   tunables: " + json.dumps(d['tunables'], separators=(',', ':')))
    if bpath is None:
        print("   blocks file: MISSING -> in-game tables only, no refit / cross-check")
        return
    skipped = " ".join(f"{k}={v}" for k, v in sorted(ab.skip.items()) if v) or "none"
    print(f"   blocks file: {os.path.basename(bpath)} lines={ab.nlines} usable(focused, not LOAD)={len(ab.rows)} "
          f"excluded: {skipped}")
    trip = []
    if 'blocks' in d and d['blocks'] != ab.nlines:
        trip.append(f"design.blocks={d['blocks']} but the blocks file has {ab.nlines} lines")
    if 'blocksUnfocused' in d and d['blocksUnfocused'] != ab.skip['unfocused']:
        trip.append(f"design.blocksUnfocused={d['blocksUnfocused']} but {ab.skip['unfocused']} unfocused lines")
    if 'blocksKept' in d and d['blocksKept'] != ab.focused_valid:
        trip.append(f"design.blocksKept={d['blocksKept']} but {ab.focused_valid} focused lines")
    ob = [(f.get('id'), f.get('onBlocks'), ab.focused_on[j]) for j, f in enumerate(d.get('factors') or [])
          if 'onBlocks' in f and f.get('onBlocks') != ab.focused_on[j]]
    if ob:
        trip.append(f"{len(ob)} factors whose design.onBlocks != focused ON lines, e.g. " +
                    ", ".join(f"{i}: {x}!={y}" for i, x, y in ob[:4]))
    for t in trip:
        print(f"   !! TRIPWIRE {t}")
    if not ab.rows:
        return
    ws = [float(r.get(ab.wkey)) for r in ab.rows if finite(r.get(ab.wkey))]
    fr = sum(r.get('frames', 0) for r in ab.rows if finite(r.get('frames')))
    sw = sum(r.get('w', 0.0) for r in ab.rows if finite(r.get('w')))
    print(f"   weight: design.weight={ab.wname} -> block field '{ab.wkey}' mean={sum(ws)/len(ws):.2f} min={min(ws):.2f} "
          f"max={max(ws):.2f}" + (f" | counted frames per counted ms={fr / sw:.3f}" if sw else ""))
    print("   usable blocks per context: " + " ".join(f"{c}={ab.ctx_count[c]}" for c in ab.ctx_present) +
          f" | pooled reference = {ab.ref} | per-context fit needs n > {1 + len(ab.F) + len(ab.covs)}")
    if ab.extra_ctx:
        print(f"   !! contexts not in design.contexts: {ab.extra_ctx}")
    if ab.cov_nonfinite:
        print("   covariates missing/non-finite (entered as 0 like in-game): " +
              " ".join(f"{k}={v}" for k, v in ab.cov_nonfinite.items()))
    n = len(ab.rows)
    cols = [[b[j] for b in ab.bits] for j in range(len(ab.F))]
    fr_on = [sum(c) / n for c in cols]
    var = [j for j, c in enumerate(cols) if 0.0 < fr_on[j] < 1.0]
    const = [ab.F[j] for j in range(len(ab.F)) if j not in set(var)]
    best = (0.0, None, None)
    cen = {j: [x - fr_on[j] for x in cols[j]] for j in var}
    nrm = {j: math.sqrt(math.sumprod(cen[j], cen[j])) for j in var}
    for ii, j in enumerate(var):
        for l2 in var[ii + 1:]:
            r = math.sumprod(cen[j], cen[l2]) / (nrm[j] * nrm[l2])
            if abs(r) > abs(best[0]):
                best = (r, ab.F[j], ab.F[l2])
    pairs = len(var) * (len(var) - 1) // 2
    expect = math.sqrt(2.0 * math.log(pairs) / n) if pairs > 1 else NAN
    if fr_on:
        lo = min(range(len(fr_on)), key=lambda j: fr_on[j])
        hi = max(range(len(fr_on)), key=lambda j: fr_on[j])
        print(f"   design balance: mean ON share {sum(fr_on) / len(fr_on):.3f} (pOn {ab.design.get('pOn')}), lowest "
              f"{fr_on[lo]:.3f} ({ab.F[lo]}), highest {fr_on[hi]:.3f} ({ab.F[hi]}); max |corr| between factors "
              f"{abs(best[0]):.3f} ({best[1]} ~ {best[2]}), ~{fs(expect, 3)} expected for independent coin flips")
    if const:
        print(f"   !! factors never toggled in usable blocks (always dropped): {const}")


def xcheck(scope, ing, fit, ab, a):
    """Allowed |in-game - refit| = print rounding of the in-game number (half a unit in its last %.<sig>g digit)
    + first-order worst case of the blocks file's input rounding (Model._rounding_bound) + numerical tol x SE."""
    sig, tol = a.sig_digits, a.xcheck_tol
    worst = {key: [0.0, None, NAN] for key in ('effect', 'se', 'seC', 't', 'coef')}
    beyond = []
    compared = 0
    used = [0.0, None]

    def cmp(key, label, v, mine, unit, allow):
        nonlocal compared
        if v is None and not finite(mine):
            return
        if not finite(v) or not finite(mine):
            beyond.append((key, label, v, mine, NAN))
            return
        compared += 1
        dlt = abs(v - mine)
        u = unit if finite(unit) and unit > 0 else NAN
        if dlt > worst[key][0]:
            worst[key] = [dlt, label, dlt / u if finite(u) else NAN]
        lim = round_half(v, sig) + allow
        if lim > 0 and dlt / lim > used[0]:
            used[:] = [dlt / lim, f"{key} {label}"]
        if not dlt <= lim:
            beyond.append((key, label, v, mine, lim))

    ing_eff = {e.get('factor'): e for e in ing.get('effects') or []}
    structural = []
    for fid, e in ing_eff.items():
        mine = fit.coef.get(fid)
        if mine is None:
            structural.append(f"{fid}: in-game estimated it, refit dropped it ({fit.dropped.get(fid, 'not a factor')})")
            continue
        est, se, t = mine
        rb, rs = fit.rb.get(fid, 0.0), fit.rse.get(fid, 0.0)
        cmp('effect', fid, e.get('effect'), est, se, rb + tol * se)
        cmp('se', fid, e.get('se'), se, se, se * (rs + tol))
        sec = fit.sec.get(fid, NAN)
        # the cluster sandwich is built from the same residuals and B^-1 as se, so se's first-order relative rounding bound
        # (rs) is reused for it: approximate, not a strict bound (per-cluster score sums are not covered term by term)
        if finite(sec) and finite(e.get('seCluster')):
            cmp('seC', fid, e.get('seCluster'), sec, sec, sec * (rs + tol))
        use = sec if fit.clusters >= 2 else se
        tb = rb / use + abs(t) * rs + tol * (1.0 + abs(t)) if finite(use) and use > 0 and finite(t) else math.inf
        cmp('t', fid, e.get('t'), t, 1.0, tb)
    ing_drop = set(ing.get('dropped') or [])
    fit_drop = {k for k in fit.dropped if k in ab.fmeta}
    for fid in sorted(ing_drop - fit_drop):
        structural.append(f"{fid}: in-game dropped it, refit kept it")
    for fid in ab.F:
        if fid in fit.coef and fid not in ing_eff and fid not in ing_drop:
            structural.append(f"{fid}: refit estimated it, in-game wrote neither an effect nor a drop")
    for kind, pre in (('contexts', 'ctx:'), ('covariates', 'cov:')):
        for nm, e in (ing.get(kind) or {}).items():
            mine = fit.coef.get(pre + nm)
            est, se = (mine[0], mine[1]) if mine else (NAN, NAN)
            cmp('coef', pre + nm, (e or {}).get('coef'), est, se, fit.rb.get(pre + nm, 0.0) + tol * (se if finite(se) else 0.0))
    for key in ('n', 'p', 'dof'):
        if key in ing and ing[key] != getattr(fit, key):
            structural.append(f"{key}: in-game {ing[key]} vs refit {getattr(fit, key)}")
    warn = []
    sv = ing.get('sigma')
    conv = None
    if finite(sv):
        for name, val, rel in (('row of average weight', fit.sigma_row, fit.rsig_row),
                               ('per unit weight', fit.sigma_w, fit.rsig_w)):
            if finite(val) and abs(sv - val) <= round_half(sv, sig) + abs(val) * (rel + tol):
                conv = name
                break
        if conv is None:
            warn.append(f"sigma {fs(sv)} matches neither refit sigma (row of avg weight {fs(fit.sigma_row)}, per unit "
                        f"weight {fs(fit.sigma_w)})")
    rv = ing.get('r2')
    if finite(rv):
        rr2 = fit.rr2 if finite(fit.rr2) else 0.0
        lim = round_half(rv, sig) + rr2 + tol * max(0.0, 1.0 - fit.r2) + 1e-12 if finite(fit.r2) else -1.0
        if not abs(rv - fit.r2) <= lim:
            warn.append(f"r2 {fs(rv, 6)} vs refit {fs(fit.r2, 6)}")
    # The intercept depends on conventions, not on the factor effects: which context is the reference (pooled) and
    # whether covariates were centered. Every variant is derived from the one refit so the match names the convention.
    variants = {}
    cv = [(nm, c[0]) for nm, c in fit.coef.items() if nm.startswith('cov:')]
    shift = sum(b * fit.mean_of.get(nm, 0.0) for nm, b in cv)
    shift_b = sum(abs(fit.mean_of.get(nm, 0.0)) * fit.rb.get(nm, 0.0) + abs(b) * fit.hxbar.get(nm[4:], 0.0) for nm, b in cv)
    if scope == 'pooled':
        refs = {ab.ref: (0.0, 0.0)}
        refs.update({nm[4:]: (c[0], fit.rb.get(nm, 0.0)) for nm, c in fit.coef.items() if nm.startswith('ctx:')})
        for r, (off, ob) in refs.items():
            variants[f"ref={r}"] = (fit.intercept + off, fit.rb_int + ob)
            variants[f"ref={r}, covariates centered"] = (fit.intercept + off + shift, fit.rb_int + ob + shift_b)
    else:
        variants['raw'] = (fit.intercept, fit.rb_int)
        variants['covariates centered'] = (fit.intercept + shift, fit.rb_int + shift_b)
    bv = ing.get('intercept')
    imatch = []
    if finite(bv):
        num_tol = tol * (fit.sigma_row if finite(fit.sigma_row) else 0.0)
        imatch = [k for k, (v, b) in variants.items() if abs(v - bv) <= round_half(bv, sig) + b + num_tol]
        if not imatch:
            near = min(variants.items(), key=lambda kv: abs(kv[1][0] - bv))
            warn.append(f"intercept {fs(bv)} matches no reference/centering variant (closest {near[0]} = {fs(near[1][0])})")
    verdict = 'MISMATCH' if beyond or structural else ('WARN' if warn else 'OK')
    rb_se = [fit.rb[f] / fit.coef[f][1] for f in ab.F if f in fit.coef and f in fit.rb and fit.coef[f][1] > 0]
    return {'worst': worst, 'beyond': beyond, 'structural': structural, 'warn': warn, 'compared': compared,
            'used': used, 'rb_se_max': max(rb_se, default=0.0), 'rel_s': fit.rel_s, 'sigma_conv': conv,
            'intercept_match': imatch, 'verdict': verdict,
            'n': (ing.get('n'), fit.n), 'p': (ing.get('p'), fit.p), 'dof': (ing.get('dof'), fit.dof)}


def print_xcheck(xc, a):
    w = xc['worst']

    def wt(key, unit):
        d, lab, u = w[key]
        return f"{key} max|d|={fs(d, 6)}" + (f" ({fs(u, 4)} {unit})" if finite(u) else "") + (f" @{lab}" if lab else "")
    print(f"   xcheck  {wt('effect', 'SE')} | {wt('se', 'of se')} | {wt('seC', 'of seC')} | {wt('t', 't')} | {wt('coef', 'SE')} | "
          f"compared={xc['compared']} beyond-allowance={len(xc['beyond'])} -> {xc['verdict']}")
    u, ul = xc['used']
    print(f"           allowance = %.{a.sig_digits}g print rounding + input-rounding bound (effects <= "
          f"{fs(xc['rb_se_max'], 6)} SE, s <= {fs(xc['rel_s'], 6)} rel) + {a.xcheck_tol:g} SE numerical; "
          f"largest share used {fs(u, 3)}" + (f" @{ul}" if ul else ""))
    print(f"           n {xc['n'][0]}/{xc['n'][1]} p {xc['p'][0]}/{xc['p'][1]} dof {xc['dof'][0]}/{xc['dof'][1]} (in-game/refit)"
          f" | sigma convention: {xc['sigma_conv'] or 'none matched'} | intercept: "
          f"{', '.join(xc['intercept_match']) or 'no match'}")
    for s in xc['structural'][:12]:
        print(f"           !! {s}")
    for key, lab, v, mine, lim in xc['beyond'][:12]:
        print(f"           !! {key} {lab}: in-game {fs(v, 6) if finite(v) else v} vs refit {fs(mine, 6)}"
              + (f" (|d| {fs(abs(v - mine), 6)} > allowed {fs(lim, 6)})" if finite(lim) and finite(v) else ""))
    for s in xc['warn']:
        print(f"           ~~ {s}")


def print_scope(scope, metric, ing, fit, ab, a, acc):
    head = f"\n######## {scope} | {metric}"
    if ing is not None:
        head += (f" | in-game n={ing.get('n')} p={ing.get('p')} dof={ing.get('dof')} sigma={fs(ing.get('sigma'))} "
                 f"r2={fs(ing.get('r2'))} intercept={fs(ing.get('intercept'), 3)}")
    else:
        head += " | in-game: no result (showing the refit)"
    print(head)
    xc = None
    if fit is not None:
        print(f"   refit   n={fit.n} p={fit.p} dof={fit.dof} sigma(row of avg weight)={fs(fit.sigma_row)} "
              f"sigma(per unit weight)={fs(fit.sigma_w)} r2={fs(fit.r2)} intercept={fs(fit.intercept, 3)}"
              + (f" (ref ctx {ab.ref})" if scope == 'pooled' else "") + f" | drop tol {fit.tol_desc}")
        if ing is not None:
            xc = xcheck(scope, ing, fit, ab, a)
            print_xcheck(xc, a)
    rows = []
    if ing is not None:
        for e in ing.get('effects') or []:
            fid = e.get('factor')
            rows.append((fid, e.get('effect'), e.get('se'), e.get('t'), fit.coef.get(fid) if fit else None))
        dof = ing.get('dof')
    else:
        for fid in ab.F:
            if fid in fit.coef:
                rows.append((fid,) + fit.coef[fid] + (fit.coef[fid],))
        dof = fit.dof
    rows.sort(key=lambda r: -abs(r[3]) if finite(r[3]) else math.inf)
    thr = a.flag_t
    print(f"   {'rank':>4} {'t':>8} {'effect':>11} {'se':>9} {'t_refit':>8} {'d_effect':>10} flag  factor  "
          f"[module / setting, default]")
    hidden = 0
    for rank, (fid, est, se, t, mine) in enumerate(rows, 1):
        flagged = finite(t) and abs(t) >= thr
        if finite(t):
            acc['tests'] += 1
            pt = t_tail2(thr, dof) if finite(dof) else NAN
            if finite(pt):
                acc['expected'] += pt
        if flagged:
            acc['flagged'].append((metric, scope, fid, est, se, t, ab.meta(fid)))
        if rank > a.top and not flagged:
            hidden += 1
            continue
        tr = mine[2] if mine else NAN
        de = mine[0] - est if mine and finite(est) else NAN
        fl = '***' if flagged else ''
        if finite(tr) and (abs(tr) >= thr) != flagged:
            fl = '*?*'
        print(f"   {rank:>4} {fs(t, 2):>8} {fs(est):>11} {fs(se):>9} {fs(tr, 2):>8} {fs(de, 6):>10} {fl:<4}  {fid}  "
              f"[{ab.meta(fid)}]")
    if hidden:
        print(f"   ... {hidden} more with |t| < {thr:g} (--top {a.top})")
    for kind, pre in (('contexts', 'ctx:'), ('covariates', 'cov:')):
        ingd = (ing or {}).get(kind) or {}
        names = list(ingd) or ([nm[len(pre):] for nm in fit.coef if nm.startswith(pre)] if fit else [])
        if not names:
            continue
        parts = []
        for nm in names:
            e = ingd.get(nm) or {}
            mine = fit.coef.get(pre + nm) if fit else None
            if ingd:
                parts.append(f"{nm} {fs(e.get('coef'))} +- {fs(e.get('se'))}" + (f" (refit {fs(mine[0])})" if mine else ""))
            else:
                parts.append(f"{nm} {fs(mine[0])} +- {fs(mine[1])}")
        label = f"contexts vs ref {ab.ref}" if kind == 'contexts' else "covariates (per unit)"
        print(f"   {label}: " + "; ".join(parts))
    idrop = (ing or {}).get('dropped')
    rdrop = ", ".join(f"{k} ({v})" for k, v in fit.dropped.items()) if fit else "-"
    print(f"   dropped: in-game {idrop if idrop is not None else '-'} | refit {rdrop or 'none'}")
    return xc


def resolve_metrics(spec, ab, results):
    if spec == 'all':
        return list(ab.metrics)
    out = [m for m in spec.split(',') if m]
    known = set(ab.metrics) | set(((results.get('pooled') or {}).get('metrics') or {}))
    for m in out:
        if m not in known:
            print(f"   !! metric {m} is not in design.metrics (known: {', '.join(ab.metrics[:12])}...)")
    return out


def run_report(path, a):
    doc, lines, bad, bpath = load_ab(path)
    design = doc.get('design') or {}
    results = doc.get('results') or {}
    ab = AB(design, lines, bad, a.sig_digits)
    print_header(path, doc, ab, bpath)
    metrics = resolve_metrics(a.metric, ab, results)
    byc = results.get('byContext') or {}
    scopes = ['pooled'] + [c for c in ab.ctx_order if c != LOAD] + ab.extra_ctx
    scopes += [c for c in byc if c not in scopes]
    if a.ctx:
        want = a.ctx.split(',')
        scopes = [s for s in scopes if s in want]
    acc = {'tests': 0, 'expected': 0.0, 'flagged': [], 'xcheck': {}, 'skip': dict(ab.skip), 'fitted': set()}
    models = {}
    for metric in metrics:
        print(f"\n==================== metric={metric}  (effect = {metric}(forced ON) - {metric}(forced OFF); "
              f"|t| >= {a.flag_t:g} -> ***)")
        for scope in scopes:
            ing_scope = results.get('pooled') if scope == 'pooled' else byc.get(scope)
            ing = ((ing_scope or {}).get('metrics') or {}).get(metric)
            fit, why = None, None
            if not a.no_refit and bpath is not None and ab.rows:
                if scope != 'pooled' and not ab.ctx_fittable(scope):
                    why = (f"not fitted: {ab.ctx_count.get(scope, 0)} usable blocks <= 1 + factors + covariates = "
                           f"{1 + len(ab.F) + len(ab.leak) + len(ab.covs)} (in-game rule)")
                else:
                    idx, X, y, w, hy, hcov, hw, names, cl = ab.matrix(scope, metric)
                    if X:
                        key = (scope, tuple(idx))
                        if key not in models:
                            models[key] = Model(X, w, names, a.pivot_rule, hcov, hw, cl)
                        fit = models[key].solve(y, hy)
                        acc['fitted'].add(scope)
            if ing is None and fit is None:
                if ab.ctx_count.get(scope) or scope == 'pooled':
                    print(f"\n######## {scope} | {metric}: no in-game result; {why or 'no usable rows for this metric'}")
                continue
            xc = print_scope(scope, metric, ing, fit, ab, a, acc)
            if xc is not None:
                acc['xcheck'][(metric, scope)] = xc
    fl = acc['flagged']
    print(f"\n==================== FLAGGED |t| >= {a.flag_t:g}: {len(fl)} of {acc['tests']} factor tests; a run where no "
          f"factor mattered would flag ~{acc['expected']:.1f} by chance")
    for metric, scope, fid, est, se, t, meta in sorted(fl, key=lambda r: -abs(r[5])):
        print(f"   {metric:16} {scope:7} t={t:8.2f}  effect {fs(est)} +- {fs(se)}  {fid}  [{meta}]")
    if acc['xcheck']:
        verdicts = Counter(x['verdict'] for x in acc['xcheck'].values())
        print("   cross-check verdicts: " + " ".join(f"{k}={v}" for k, v in sorted(verdicts.items())) +
              (" (details under each table: !! = mismatch, ~~ = warning)" if set(verdicts) - {'OK'} else ""))
    return acc


def list_metrics(path, a):
    doc, lines, bad, bpath = load_ab(path)
    ab = AB(doc.get('design') or {}, lines, bad, a.sig_digits)
    pooled = ((doc.get('results') or {}).get('pooled') or {}).get('metrics') or {}
    print(f"== {os.path.basename(path)}: {len(ab.metrics)} metrics, {len(ab.rows)} usable blocks")
    for m in ab.metrics:
        nfin = sum(1 for r in ab.rows if finite((r.get('m') or {}).get(m)))
        f = pooled.get(m)
        print(f"   {m:28} blocks with a value={nfin:5d}  in-game pooled: " +
              (f"n={f.get('n')} r2={fs(f.get('r2'))} sigma={fs(f.get('sigma'))}" if f else "none"))
    return 0


# ------------------------------------------------------------------------------------------------ selftest

SYN_CTX = (  # name, ctxKey, share of blocks, base frameUs, entity mean, players (None = varies per block)
    ('DC', 'none|DungeonClear', 0.40, 450.0, 150.0, 5),
    ('BOSS', 'none|DungeonBoss', 0.14, 520.0, 260.0, 5),
    ('HUB', 'none|Hub', 0.28, 700.0, 300.0, None),
    ('DH', 'none|DungeonHub', 0.15, 600.0, 90.0, None),
    ('CLICK', 'AdmClickGui|Hub', 0.03, 800.0, 280.0, None),
)
SYN_SLOPE = {'entities': 0.8, 'players': 0.25, 'camRotDeg': 0.05, 'camMove': 1.5}
SYN_SIG2 = 3200.0   # Var(block mean) = SYN_SIG2 / w (w = counted ms): the model's own error assumption
SYN_CONTEXTS = ['DC', 'BOSS', 'HUB', 'DH', 'PI', 'CLICK', 'SCREEN', 'OTHER', 'LOAD']


def synth(rng, n, eff, noise=1.0, zero=(), dup=None, unfocused=0.0):
    """Blocks shaped like AbAnalysis.blockJsonLine with known effects (full precision)."""
    nf = len(eff)
    dup = dup or {}
    factors = [{'id': f'mod{j:02d}/setting_{j:02d}', 'module': f'Mod {j:02d}', 'setting': f'Setting {j:02d}',
                'default': j % 2 == 0, 'moduleEnabled': True, 'reviewed': True, 'onBlocks': 0} for j in range(nf)]
    blocks = []
    for i in range(n):
        c = rng.choices(SYN_CTX, weights=[x[2] for x in SYN_CTX])[0]
        bits = [0 if j in zero else (1 if rng.random() < 0.5 else 0) for j in range(nf)]
        for j, src in dup.items():
            bits[j] = bits[src]
        w = rng.uniform(335.0, 365.0) if rng.random() > 0.05 else rng.uniform(100.0, 300.0)
        cov = {'entities': max(0.0, rng.gauss(c[4], 40.0)),
               'players': float(c[5] if c[5] is not None else rng.randint(10, 60)),
               'camRotDeg': rng.uniform(0.0, 400.0), 'camMove': rng.uniform(0.0, 30.0)}
        mu = c[3] + sum(e for e, b in zip(eff, bits) if b) + sum(SYN_SLOPE[k] * cov[k] for k in SYN_SLOPE)
        sd = noise * math.sqrt(SYN_SIG2 / w)
        frame = mu + sd * rng.gauss(0.0, 1.0)
        m = {'frameUs': frame,
             'p99Us': 2.1 * mu + 2.0 * sd * rng.gauss(0.0, 1.0),
             'gpuUs': 180.0 + 0.1 * cov['entities'] + sd * rng.gauss(0.0, 1.0) if rng.random() > 0.02 else NAN,
             'draws': 900.0 + 40.0 * bits[2 % nf] + sd * rng.gauss(0.0, 1.0),
             'ph.xEntities': 0.3 * cov['entities'] + 6.0 * bits[0] - 4.0 * bits[1 % nf] + 0.3 * sd * rng.gauss(0.0, 1.0)}
        focused = rng.random() >= unfocused
        if focused:
            for j in range(nf):
                factors[j]['onBlocks'] += bits[j]
        blocks.append({'i': i, 'tMs': 500.0 * i, 'ctx': c[0], 'ctxKey': c[1], 'focused': focused,
                       'frames': max(1, int(w * 1000.0 / max(50.0, frame))),
                       'settleFrames': max(1, int(150000.0 / max(50.0, frame))), 'w': w,
                       'on': ''.join('1' if b else '0' for b in bits), 'm': m, 'cov': cov})
    design = {'blockMs': 500, 'settleMs': 150, 'seed': 0, 'pOn': 0.5, 'weight': 'countedMs', 'seconds': n // 2,
              'durationSec': n * 0.5, 'blocks': n, 'blocksKept': sum(b['focused'] for b in blocks), 'blocksDropped': 0,
              'blocksUnfocused': sum(not b['focused'] for b in blocks), 'loadSkips': 0, 'factors': factors,
              'skipped': [], 'metrics': list(blocks[0]['m']), 'covariates': list(SYN_SLOPE), 'contexts': SYN_CONTEXTS}
    truth = {'base': {x[0]: x[3] for x in SYN_CTX}, 'eff': list(eff), 'slope': dict(SYN_SLOPE), 'sig2': SYN_SIG2}
    return design, blocks, truth


def port_abregression_fit(xr, y, w):
    """Line-by-line Python port of AbRegression.fit (Java, raw normal equations) - the selftest's stand-in for the game."""
    k = len(xr[0])
    a = [0.0] * (k * k)
    b = [0.0] * k
    n = 0
    sw = swy = 0.0
    for r in range(len(xr)):
        wr, yr = w[r], y[r]
        if not (wr > 0.0) or not math.isfinite(yr):
            continue
        n += 1
        sw += wr
        swy += wr * yr
        x = xr[r]
        for i in range(k):
            xi = x[i]
            if xi == 0.0:
                continue
            wxi = wr * xi
            b[i] += wxi * yr
            ai = i * k
            for j in range(i + 1):
                a[ai + j] += wxi * x[j]
    if n == 0:
        return None
    l = [0.0] * (k * k)
    kept = [False] * k
    p = 0
    for j in range(k):
        ajj = a[j * k + j]
        d = ajj
        for m in range(j):
            if kept[m]:
                v = l[j * k + m]
                d -= v * v
        if not (d > k * ULP1 * ajj):
            continue
        kept[j] = True
        p += 1
        ljj = math.sqrt(d)
        l[j * k + j] = ljj
        for i in range(j + 1, k):
            s = a[i * k + j]
            for m in range(j):
                if kept[m]:
                    s -= l[i * k + m] * l[j * k + m]
            l[i * k + j] = s / ljj
    z = [0.0] * k
    for i in range(k):
        if not kept[i]:
            continue
        s = b[i]
        for m in range(i):
            if kept[m]:
                s -= l[i * k + m] * z[m]
        z[i] = s / l[i * k + i]
    beta = [NAN] * k
    for i in range(k - 1, -1, -1):
        if not kept[i]:
            continue
        s = z[i]
        for m in range(i + 1, k):
            if kept[m]:
                s -= l[m * k + i] * beta[m]
        beta[i] = s / l[i * k + i]
    ybar = swy / sw
    sse = sst = 0.0
    for r in range(len(xr)):
        wr, yr = w[r], y[r]
        if not (wr > 0.0) or not math.isfinite(yr):
            continue
        pred = 0.0
        x = xr[r]
        for i in range(k):
            if kept[i]:
                pred += x[i] * beta[i]
        res = yr - pred
        sse += wr * res * res
        dv = yr - ybar
        sst += wr * dv * dv
    dof = n - p
    sigma2 = sse / dof if dof > 0 else NAN
    se = [NAN] * k
    if dof > 0:
        inv = [0.0] * (k * k)
        for c in range(k):
            if not kept[c]:
                continue
            for i in range(c, k):
                if not kept[i]:
                    continue
                s = 1.0 if i == c else 0.0
                for m in range(c, i):
                    if kept[m]:
                        s -= l[i * k + m] * inv[m * k + c]
                inv[i * k + c] = s / l[i * k + i]
        for j in range(k):
            if not kept[j]:
                continue
            s = 0.0
            for i in range(j, k):
                if kept[i]:
                    v = inv[i * k + j]
                    s += v * v
            se[j] = math.sqrt(sigma2 * s)
    sigma = math.sqrt(sigma2 / (sw / n)) if dof > 0 else NAN
    r2 = 1.0 - sse / sst if sst > 0.0 else NAN
    return {'n': n, 'p': p, 'dof': dof, 'kept': kept, 'beta': beta, 'se': se, 'sigma': sigma, 'r2': r2}


def g6(v):
    return float(format(v, '.6g')) if finite(v) else None


def port_results(design, blocks):
    """AbAnalysis.resultsJson port: what the game would write for these (full-precision) blocks, numbers %.6g."""
    F, anc, leak = coding_cols(design)
    L = len(leak)
    covs, ctxs = design['covariates'], design['contexts']
    usable = [b for b in blocks if b['focused'] and b['ctx'] != LOAD]
    count = Counter(b['ctx'] for b in usable)
    ref = None
    for c in ctxs:
        if count[c] > 0 and (ref is None or count[c] > count[ref]):
            ref = c
    dummies = [c for c in ctxs if c != ref and count[c] > 0]

    def fitjson(rows, dums, metric):
        X = [[1.0] + coded_row([1.0 if ch == '1' else 0.0 for ch in b['on']], anc, leak) + [1.0 if b['ctx'] == d else 0.0 for d in dums] +
             [b['cov'][k] if math.isfinite(b['cov'][k]) else 0.0 for k in covs] for b in rows]
        f = port_abregression_fit(X, [b['m'][metric] for b in rows], [b['w'] for b in rows])
        if f is None:
            return None
        out = {'n': f['n'], 'p': f['p'], 'dof': f['dof'], 'sigma': g6(f['sigma']), 'r2': g6(f['r2']),
               'intercept': g6(f['beta'][0]), 'effects': [], 'dropped': []}
        for i, fid in enumerate(F):
            col = 1 + i
            if not f['kept'][col]:
                out['dropped'].append(fid)
                continue
            e, se = f['beta'][col], f['se'][col]
            out['effects'].append({'factor': fid, 'effect': g6(e), 'se': g6(se), 't': g6(e / se if se > 0.0 else NAN)})
        if dums:
            out['contexts'] = {d: {'coef': g6(f['beta'][1 + len(F) + L + i]), 'se': g6(f['se'][1 + len(F) + L + i])}
                               for i, d in enumerate(dums)}
        base = 1 + len(F) + L + len(dums)
        out['covariates'] = {k: {'coef': g6(f['beta'][base + i]), 'se': g6(f['se'][base + i])} for i, k in enumerate(covs)}
        return out

    res = {'pooled': {'n': len(usable), 'metrics': {}}, 'byContext': {}}
    for m in design['metrics']:
        fj = fitjson(usable, dummies, m) if ref else None
        if fj:
            res['pooled']['metrics'][m] = fj
    for c in ctxs:
        rows = [b for b in usable if b['ctx'] == c]
        if c == LOAD or not len(rows) > 1 + len(F) + L + len(covs):
            continue
        grp = {'n': len(rows), 'metrics': {}}
        for m in design['metrics']:
            fj = fitjson(rows, [], m)
            if fj:
                grp['metrics'][m] = fj
        res['byContext'][c] = grp
    return res


def selftest(seed):
    rng = random.Random(seed)
    ok_all = []

    def check(name, ok, detail):
        ok_all.append(bool(ok))
        print(f"[selftest] {'PASS' if ok else 'FAIL'}  {name}: {detail}", flush=True)

    # 1. Student-t tails against textbook critical values
    p1, p2, p3 = t_tail2(2.2281388519649, 10), t_tail2(4.032142983557536, 5), t_tail2(3.0, 5e4)
    # large dof: normal tail + first-order correction 2*phi(t)*(t^3+t)/(4*dof); the next term is O(1/dof^2) ~ 1e-11
    pn = math.erfc(3.0 / math.sqrt(2.0)) + 2.0 * math.exp(-4.5) / math.sqrt(2.0 * math.pi) * 30.0 / (4.0 * 5e4)
    check('Student-t tail', abs(p1 - 0.05) < 1e-7 and abs(p2 - 0.01) < 1e-7 and abs(p3 - pn) < 1e-9,
          f"P(|T10|>=2.228139)={p1:.8f} (0.05) P(|T5|>=4.032143)={p2:.8f} (0.01) P(|T5e4|>=3)={p3:.9f} "
          f"(normal+1/dof term {pn:.9f})")

    # 2. one factor: WLS = difference of weighted means, closed-form SE
    X, y, w = [], [], []
    for i in range(80):
        b = 1.0 if i % 3 else 0.0
        X.append([1.0, b])
        w.append(rng.uniform(100.0, 400.0))
        y.append(10.0 + 3.0 * b + rng.gauss(0.0, 2.0) * math.sqrt(350.0 / w[-1]))
    f = Model(X, w, [INTERCEPT, 'f']).solve(y)
    W1 = sum(wi for xi, wi in zip(X, w) if xi[1])
    W0 = sum(w) - W1
    m1 = sum(wi * yi for xi, wi, yi in zip(X, w, y) if xi[1]) / W1
    m0 = sum(wi * yi for xi, wi, yi in zip(X, w, y) if not xi[1]) / W0
    sse = sum(wi * (yi - (m1 if xi[1] else m0)) ** 2 for xi, wi, yi in zip(X, w, y))
    se = math.sqrt(sse / 78 * (1.0 / W1 + 1.0 / W0))
    est, se_f, _ = f.coef['f']
    err = max(abs(est - (m1 - m0)) / abs(m1 - m0), abs(se_f - se) / se, abs(f.intercept - m0) / abs(m0))
    check('closed-form one-factor WLS', err < 1e-10,
          f"effect {est:.10f} vs {m1 - m0:.10f}, se {se_f:.10f} vs {se:.10f}, max rel err {err:.1e}")

    # 3. noise-free recovery with a zero-variance factor, a duplicated factor and a context-constant covariate
    eff = [-15.0, 12.0, -8.0, 20.0, 1.0, -1.0, 0.5, 0.0, 0.0, 3.0, 0.0, 2.5]
    design, blocks, truth = synth(rng, 300, eff, noise=0.0, zero={10}, dup={11: 3})
    ab = AB(design, blocks, [])
    _, X, y, w, _, _, _, names, _ = ab.matrix('pooled', 'frameUs')
    f = Model(X, w, names).solve(y)
    exp = {ab.F[j]: e + (eff[11] if j == 3 else 0.0) for j, e in enumerate(eff) if j not in (10, 11)}
    for c in ab.ctx_present:
        if c != ab.ref:
            exp['ctx:' + c] = truth['base'][c] - truth['base'][ab.ref]
    for k, s in truth['slope'].items():
        exp['cov:' + k] = s
    err = max([abs(f.coef[nm][0] - v) for nm, v in exp.items()] + [abs(f.intercept - truth['base'][ab.ref])])
    dok = (set(f.dropped) == {ab.F[10], ab.F[11]} and f.dropped[ab.F[10]] == 'zero variance'
           and f.dropped[ab.F[11]].startswith('collinear'))
    check('noise-free recovery + column dropping (pooled)', err < 1e-6 and dok and f.sigma_row < 1e-6,
          f"max |estimate - truth| over {len(exp) + 1} coefficients = {err:.1e}; dropped {sorted(f.dropped)}; "
          f"duplicate absorbed ({fs(f.coef[ab.F[3]][0])} = 20 + 2.5); sigma {f.sigma_row:.1e}")
    _, X, y, w, _, _, _, names, _ = ab.matrix('DC', 'frameUs')
    f = Model(X, w, names).solve(y)
    check('per-context fit drops the context-constant covariate', f.dropped.get('cov:players') == 'zero variance',
          f"DC dropped: {f.dropped}")

    # 4. noisy replicates: estimates unbiased, SEs calibrated, sigma recovered, strong effects flagged
    eff = [-15.0, 12.0, -8.0, 20.0, 1.0, -1.0, 1.0, -1.0, 0.5, -0.5] + [0.0] * 20
    zs, sig_ratio, strong_ok, nulls, null_flags, exp_flags, fits = [], [], True, 0, 0, 0.0, 0
    unfit = set()
    for _ in range(6):
        design, blocks, truth = synth(rng, 600, eff, noise=1.0, zero={28}, dup={29: 4}, unfocused=0.03)
        ab = AB(design, blocks, [])
        for scope in ['pooled'] + [c for c in ab.ctx_present]:
            if scope != 'pooled' and not ab.ctx_fittable(scope):
                unfit.add(scope)
                continue
            _, X, y, w, _, _, _, names, _ = ab.matrix(scope, 'frameUs')
            f = Model(X, w, names).solve(y)
            fits += 1
            for j in range(28):
                est, se, t = f.coef[ab.F[j]]
                zs.append((est - eff[j]) / se)
                if j >= 10:
                    nulls += 1
                    null_flags += abs(t) >= 3.0
                    exp_flags += t_tail2(3.0, f.dof)
            if scope == 'pooled':
                sig_ratio.append(f.sigma_w / math.sqrt(SYN_SIG2))
                strong_ok &= all(abs(f.coef[ab.F[j]][2]) >= 3.0 and (f.coef[ab.F[j]][0] > 0) == (eff[j] > 0) for j in range(4))
    mz = sum(zs) / len(zs)
    sz = math.sqrt(sum((z - mz) ** 2 for z in zs) / (len(zs) - 1))
    msr = sum(sig_ratio) / len(sig_ratio)
    check('SE calibration over noisy replicates', abs(mz) < 0.15 and 0.9 < sz < 1.1,
          f"{len(zs)} z=(estimate-truth)/se over {fits} fits: mean {mz:+.3f} (0), sd {sz:.3f} (1)")
    check('sigma recovery (per unit weight)', 0.95 < msr < 1.05, f"mean refit sigma / true sigma = {msr:.4f}")
    check('strong effects flagged with the right sign; null flags at chance level',
          strong_ok and null_flags <= exp_flags + 4.0 * math.sqrt(exp_flags) + 2.0,
          f"null |t|>=3: {null_flags} of {nulls} (expected {exp_flags:.1f}); not fitted (n <= p): {sorted(unfit)}")

    # 5. end to end: port of the in-game writer -> files (%.6g, a corrupt line, a bad bitstring, unfocused blocks,
    #    one injected +0.25 discrepancy) -> run_report
    eff = [-15.0, 12.0, -8.0, 20.0, 1.0, -1.0, 1.0, 0.0, 0.0, 0.0] + [0.0] * 14
    design, blocks, truth = synth(rng, 600, eff, noise=1.0, zero={22}, dup={23: 4}, unfocused=0.03)
    results = port_results(design, blocks)
    inj = 'mod07/setting_07'
    for e in results['pooled']['metrics']['frameUs']['effects']:
        if e['factor'] == inj:
            e['effect'] = g6(e['effect'] + 0.25)
    tmp = tempfile.mkdtemp(prefix='ab_selftest_')
    try:
        base = os.path.join(tmp, 'aeterna-prof-9999-999999')
        with open(base + '.ab.json', 'w', encoding='utf-8') as fh:
            json.dump({'schemaVersion': 1, 'design': design, 'results': results}, fh)
        with open(base + '.ab-blocks.jsonl', 'w', encoding='utf-8') as fh:
            for b in blocks:
                bb = dict(b, tMs=g6(b['tMs']), w=g6(b['w']), m={k: g6(v) for k, v in b['m'].items()},
                          cov={k: g6(v) for k, v in b['cov'].items()})
                fh.write(json.dumps(bb, separators=(',', ':')) + '\n')
            fh.write('{"i": 9999, "broken\n')
            fh.write(json.dumps(dict(blocks[0], on=blocks[0]['on'][:-1]), separators=(',', ':')) + '\n')
        args = build_parser().parse_args([base + '.ab.json', '--metric', ','.join(design['metrics']), '--top', '6'])
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            acc = run_report(base + '.ab.json', args)
        out = buf.getvalue()
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    xc = acc['xcheck']
    bad = {k: v['verdict'] for k, v in xc.items() if v['verdict'] != 'OK' and k != ('frameUs', 'pooled')}
    inj_x = xc.get(('frameUs', 'pooled'), {})
    wd, wl, _ = inj_x.get('worst', {}).get('effect', [NAN, None, NAN])
    check('reader counts corrupt / bad-bitstring / unfocused lines',
          acc['skip'].get('badJson') == 1 and acc['skip'].get('badBits') == 1 and
          acc['skip'].get('unfocused') == design['blocksUnfocused'], f"excluded {acc['skip']}")
    check('refit agrees with the ported in-game fit everywhere else (incl. %.6g input rounding)', not bad and len(xc) > 10,
          f"{len(xc)} metric x scope tables cross-checked, non-OK besides the injected one: {bad or 'none'}")
    check('injected +0.25 effect discrepancy detected and located',
          inj_x.get('verdict') == 'MISMATCH' and wl == inj and abs(wd - 0.25) < 2e-3,
          f"pooled frameUs verdict {inj_x.get('verdict')}, worst effect diff {fs(wd, 6)} @ {wl}")
    conv = {v['sigma_conv'] for v in xc.values()}
    imatch = xc.get(('frameUs', 'DC'), {}).get('intercept_match', [])
    pm = xc.get(('frameUs', 'pooled'), {}).get('intercept_match', [])
    check('sigma convention + intercept reference detected', conv == {'row of average weight'} and
          'ref=DC' in pm and 'raw' in imatch,
          f"sigma conventions {conv}; pooled intercept {pm}; DC intercept {imatch}")
    flagged = {(m, s, fid) for m, s, fid, *_ in acc['flagged']}
    check('strong factors flagged in the pooled frameUs table; CLICK not fitted (n <= p)',
          all(('frameUs', 'pooled', f'mod{j:02d}/setting_{j:02d}') in flagged for j in range(4)) and 'CLICK' not in acc['fitted'],
          f"{len(acc['flagged'])} flags; fitted scopes {sorted(acc['fitted'])}")
    print("[selftest] report excerpt (pooled frameUs):")
    lines = out.splitlines()
    i0 = next((i for i, ln in enumerate(lines) if ln.startswith('######## pooled | frameUs')), 0)
    for ln in lines[i0:i0 + 10]:
        print("   | " + ln)
    # 6. nested coding (design.coding = 'nested'): a child whose effect exists only while its parent is on is recovered as
    #    its nested effect, and its leak column (child on, parent off) fits to zero
    nd = {'coding': 'nested', 'factors': [{'id': 'p'}, {'id': 'c', 'parents': ['p']}, {'id': 'x'}]}
    F6, anc6, leak6 = coding_cols(nd)
    X6, y6, w6, cl6 = [], [], [], []
    for i in range(400):
        bits = [float(rng.random() < 0.5) for _ in F6]
        X6.append([1.0] + coded_row(bits, anc6, leak6))
        y6.append(100.0 - 5.0 * bits[0] - 7.0 * bits[0] * bits[1] + 3.0 * bits[2] + 0.5 * rng.gauss(0.0, 1.0))
        w6.append(0.5 + rng.random())
        cl6.append(i // 13)
    names6 = [INTERCEPT] + F6 + ['leak:' + F6[i] for i in leak6]
    f6 = Model(X6, w6, names6, cluster=cl6).solve(y6)
    check('nested coding: child effect while parent on, leak ~0',
          abs(f6.coef['c'][0] + 7.0) < 0.3 and abs(f6.coef['leak:c'][0]) < 0.3 and abs(f6.coef['p'][0] + 5.0) < 0.3,
          f"c={f6.coef['c'][0]:.3f} (truth -7) leak:c={f6.coef['leak:c'][0]:.3f} p={f6.coef['p'][0]:.3f} (truth -5)")

    # 7. CR1 cluster SE against an independent full-design sandwich (uncentered X'WX inverted by Gauss-Jordan, scores
    #    including the intercept): the centered route must match it, and t must use it (AbAnalysis.tOf, >= 2 clusters)
    k6 = len(names6)
    A6 = [[sum(w6[r] * X6[r][a] * X6[r][b] for r in range(len(X6))) for b in range(k6)] for a in range(k6)]
    inv = [row[:] + [1.0 if i == j else 0.0 for j in range(k6)] for i, row in enumerate(A6)]
    for c in range(k6):
        piv = max(range(c, k6), key=lambda r: abs(inv[r][c]))
        inv[c], inv[piv] = inv[piv], inv[c]
        d = inv[c][c]
        inv[c] = [v / d for v in inv[c]]
        for r in range(k6):
            if r != c and inv[r][c] != 0.0:
                fct = inv[r][c]
                inv[r] = [v - fct * u for v, u in zip(inv[r], inv[c])]
    ainv = [row[k6:] for row in inv]
    beta = [sum(ainv[a][b] * sum(w6[r] * X6[r][b] * y6[r] for r in range(len(X6))) for b in range(k6)) for a in range(k6)]
    res6 = [y6[r] - sum(X6[r][j] * beta[j] for j in range(k6)) for r in range(len(X6))]
    us = {}
    for r, g in enumerate(cl6):
        u = us.setdefault(g, [0.0] * k6)
        for j in range(k6):
            u[j] += w6[r] * res6[r] * X6[r][j]
    G6, n6 = len(us), len(X6)
    sc6 = (G6 / (G6 - 1.0)) * ((n6 - 1.0) / (n6 - k6))
    worst6 = 0.0
    for j, nm in enumerate(names6):
        if j == 0:
            continue
        ref = math.sqrt(sc6 * sum(sum(ainv[j][i] * u[i] for i in range(k6)) ** 2 for u in us.values()))
        worst6 = max(worst6, abs(f6.sec[nm] - ref) / ref)
        worst6 = max(worst6, abs(f6.coef[nm][2] - f6.coef[nm][0] / ref) / max(1.0, abs(f6.coef[nm][2])))
    check('CR1 cluster SE = full-design sandwich; t uses it', f6.clusters == G6 and worst6 < 1e-9,
          f"{G6} clusters, worst relative difference {worst6:.2e}")

    n_ok = sum(ok_all)
    print(f"[selftest] {'ALL PASSED' if n_ok == len(ok_all) else 'FAILED'}: {n_ok}/{len(ok_all)} checks (seed {seed})")
    return 0 if n_ok == len(ok_all) else 1


# ------------------------------------------------------------------------------------------------ CLI

def build_parser():
    ap = argparse.ArgumentParser(prog='ab_report.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('ab', nargs='?', help="dump id (e.g. 1210-153012) or path to an .ab.json (default: newest in --dir)")
    ap.add_argument('--metric', default='frameUs', help="metric(s) from design.metrics, comma separated, or 'all' (default frameUs)")
    ap.add_argument('--ctx', default=None, help="scopes to print, comma separated: pooled and/or context names (default: all)")
    ap.add_argument('--top', type=int, default=25, help="factor rows per table; |t| >= --flag-t rows always print (default 25)")
    ap.add_argument('--flag-t', type=float, default=3.0, help="|t| threshold for *** (default 3.0)")
    ap.add_argument('--no-refit', action='store_true', help="print the in-game tables only")
    ap.add_argument('--pivot-rule', choices=('own', 'maxdiag'), default='own',
                    help="column-drop tolerance: own = k*ulp(1)*a_jj as AbRegression.java does (default); "
                         "maxdiag = k*ulp(1)*max_j a_jj")
    ap.add_argument('--sig-digits', type=int, default=6,
                    help="significant digits the game prints numbers with (AbAnalysis.num %%.6g -> 6)")
    ap.add_argument('--xcheck-tol', type=float, default=1e-3,
                    help="numerical tolerance in SE units on top of the print-rounding and input-rounding bounds: covers "
                         "the in-game fit's raw normal equations vs the refit's centered ones (default 0.001)")
    ap.add_argument('--list-metrics', action='store_true', help="list design metrics with block coverage, then exit")
    ap.add_argument('--selftest', action='store_true',
                    help="synthetic blocks with known effects: tails, closed form, exact recovery, column dropping, SE "
                         "calibration, agreement with a port of AbRegression, injected-discrepancy detection")
    ap.add_argument('--seed', type=int, default=20261210, help="selftest RNG seed (default 20261210)")
    proflib.add_dir_arg(ap)
    return ap


def main(argv=None):
    a = build_parser().parse_args(argv)
    if a.selftest:
        return selftest(a.seed)
    path = find_ab(a.ab, proflib.resolve_dir(a))
    if a.list_metrics:
        return list_metrics(path, a)
    run_report(path, a)
    return 0


if __name__ == '__main__':
    sys.exit(main())
