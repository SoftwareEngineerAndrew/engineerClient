package io.github.aeterna.prof;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure analysis of an A/B run (no game classes; AbAnalysisTest drives it with synthetic blocks).
 * Model per metric, weighted by counted ms:
 *   y = b0 + sum(effect_f * nested_f) + sum(leak_c * leakCol_c) + context dummies (pooled only) + covariates
 *   nested_f  = on_f AND every ancestor of f on       (effect_f: f's effect while its parents are on, i.e. as shipped)
 *   leakCol_c = on_c AND some ancestor of c off       (only for factors with ancestors; must fit to zero, else the parent link is wrong)
 * effectAtDefaults_f = change from turning f on with everything else at its default (on): effect_f plus, for every descendant
 * d, effect_d - leak_d (switching f off also silences its descendants).
 * Standard errors: se (model) and seCluster (CR1 by slow segment); t uses seCluster when there are at least 2 clusters, since
 * slow factors are constant inside a segment and share its drift. Unfocused and tainted blocks and the load context never enter a fit.
 */
final class AbAnalysis {
   private AbAnalysis() {}

   record Spec(String[] factorIds, int[][] ancestors, boolean[] slow, String[] metricNames, String[] covNames, String[] ctxNames, int ctxLoad) {
      int factors() {
         return factorIds.length;
      }
   }

   record Effect(int factor, double effect, double se, double seCluster, double t) {}

   /** leakCol[f] = column of f's leak term, or -1 when f has no ancestors. */
   record MetricFit(String ctx, int metric, AbRegression.Fit fit, int k, int[] leakCol, int dummies, int[] dummyCtx) {}

   static boolean usable(AbBlock b, Spec s) {
      return b.focused() && b.taint() == null && b.ctx() != s.ctxLoad();
   }

   static int leakColumns(Spec s) {
      int n = 0;
      for (int[] a : s.ancestors()) {
         if (a.length > 0) {
            n++;
         }
      }
      return n;
   }

   /** Pooled fit of one metric (context dummies against the most frequent context). Null when nothing is usable. */
   static MetricFit fitPooled(List<AbBlock> blocks, Spec s, int metric) {
      int g = s.ctxNames().length;
      int[] count = new int[g];
      for (AbBlock b : blocks) {
         if (usable(b, s)) {
            count[b.ctx()]++;
         }
      }
      int ref = -1;
      for (int c = 0; c < g; c++) {
         if (count[c] > 0 && (ref < 0 || count[c] > count[ref])) {
            ref = c;
         }
      }
      if (ref < 0) {
         return null;
      }
      int d = 0;
      int[] dummyCtx = new int[g];
      for (int c = 0; c < g; c++) {
         if (c != ref && count[c] > 0) {
            dummyCtx[d++] = c;
         }
      }
      return fit(blocks, s, metric, -1, dummyCtx, d, "pooled");
   }

   /** Fit of one metric inside one context; null when the context has no more usable blocks than columns. */
   static MetricFit fitContext(List<AbBlock> blocks, Spec s, int metric, int ctx) {
      if (!contextFittable(blocks, s, ctx)) {
         return null;
      }
      return fit(blocks, s, metric, ctx, new int[0], 0, s.ctxNames()[ctx]);
   }

   static boolean contextFittable(List<AbBlock> blocks, Spec s, int ctx) {
      int n = 0;
      for (AbBlock b : blocks) {
         if (usable(b, s) && b.ctx() == ctx) {
            n++;
         }
      }
      return n > 1 + s.factors() + leakColumns(s) + s.covNames().length;
   }

   static boolean allOn(boolean[] on, int[] idx) {
      for (int a : idx) {
         if (!on[a]) {
            return false;
         }
      }
      return true;
   }

   private static MetricFit fit(List<AbBlock> blocks, Spec s, int metric, int onlyCtx, int[] dummyCtx, int dummies, String label) {
      int f = s.factors();
      int l = leakColumns(s);
      int c = s.covNames().length;
      int k = 1 + f + l + dummies + c;
      int[] leakCol = new int[f];
      int next = 1 + f;
      for (int i = 0; i < f; i++) {
         leakCol[i] = s.ancestors()[i].length > 0 ? next++ : -1;
      }
      int rows = 0;
      for (AbBlock b : blocks) {
         if (usable(b, s) && (onlyCtx < 0 || b.ctx() == onlyCtx)) {
            rows++;
         }
      }
      double[] x = new double[rows * k];
      double[] y = new double[rows];
      double[] w = new double[rows];
      int[] cluster = new int[rows];
      int r = 0;
      for (AbBlock b : blocks) {
         if (!usable(b, s) || (onlyCtx >= 0 && b.ctx() != onlyCtx)) {
            continue;
         }
         int o = r * k;
         x[o] = 1.0;
         boolean[] on = b.on();
         for (int i = 0; i < f; i++) {
            boolean parents = allOn(on, s.ancestors()[i]);
            x[o + 1 + i] = on[i] && parents ? 1.0 : 0.0;
            if (leakCol[i] >= 0) {
               x[o + leakCol[i]] = on[i] && !parents ? 1.0 : 0.0;
            }
         }
         for (int i = 0; i < dummies; i++) {
            x[o + 1 + f + l + i] = b.ctx() == dummyCtx[i] ? 1.0 : 0.0;
         }
         for (int i = 0; i < c; i++) {
            double v = b.cov()[i];
            x[o + 1 + f + l + dummies + i] = Double.isFinite(v) ? v : 0.0;
         }
         y[r] = b.m()[metric];
         w[r] = b.w();
         cluster[r] = b.seg();
         r++;
      }
      AbRegression.Fit fit = AbRegression.fit(x, rows, k, y, w, cluster);
      return fit == null ? null : new MetricFit(label, metric, fit, k, leakCol, dummies, dummyCtx);
   }

   static double tOf(double e, double se, double seCluster, int clusters) {
      double use = clusters >= 2 ? seCluster : se;
      return use > 0.0 ? e / use : Double.NaN;
   }

   static List<Effect> effects(MetricFit mf, int factors) {
      AbRegression.Fit fit = mf.fit();
      List<Effect> out = new ArrayList<>(factors);
      for (int i = 0; i < factors; i++) {
         int col = 1 + i;
         double e = fit.beta[col];
         out.add(new Effect(i, e, fit.se[col], fit.seCluster[col], tOf(e, fit.se[col], fit.seCluster[col], fit.clusters)));
      }
      return out;
   }

   /** {estimate, se, seCluster} of the change from turning factor f on with every other factor at its default (on). */
   static double[] effectAtDefaults(MetricFit mf, Spec s, int f) {
      double[] c = new double[mf.k()];
      c[1 + f] = 1.0;
      for (int d = 0; d < s.factors(); d++) {
         if (contains(s.ancestors()[d], f)) {
            c[1 + d] += 1.0;
            c[mf.leakCol()[d]] -= 1.0;
         }
      }
      return mf.fit().contrast(c);
   }

   static boolean hasDescendants(Spec s, int f) {
      for (int[] a : s.ancestors()) {
         if (contains(a, f)) {
            return true;
         }
      }
      return false;
   }

   private static boolean contains(int[] a, int v) {
      for (int x : a) {
         if (x == v) {
            return true;
         }
      }
      return false;
   }

   private static void appendSe(StringBuilder sb, double e, double se, double seC, int clusters) {
      sb.append(",\"se\":").append(num(se)).append(",\"seCluster\":").append(num(seC)).append(",\"t\":").append(num(tOf(e, se, seC, clusters)));
   }

   static String fitJson(MetricFit mf, Spec s) {
      AbRegression.Fit fit = mf.fit();
      int f = s.factors();
      StringBuilder sb = new StringBuilder(256 + f * 160);
      sb.append("{\"n\":").append(fit.n).append(",\"p\":").append(fit.p).append(",\"dof\":").append(fit.dof).append(",\"clusters\":").append(fit.clusters)
         .append(",\"tUses\":\"").append(fit.clusters >= 2 ? "seCluster" : "se").append("\",\"sigma\":").append(num(fit.sigma))
         .append(",\"r2\":").append(num(fit.r2)).append(",\"intercept\":").append(num(fit.beta[0])).append(",\"effects\":[");
      boolean first = true;
      StringBuilder dropped = new StringBuilder();
      for (int i = 0; i < f; i++) {
         int col = 1 + i;
         if (!fit.kept[col]) {
            if (dropped.length() > 0) {
               dropped.append(',');
            }
            dropped.append('"').append(esc(s.factorIds()[i])).append('"');
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         double e = fit.beta[col];
         sb.append("{\"factor\":\"").append(esc(s.factorIds()[i])).append("\",\"slow\":").append(s.slow()[i]).append(",\"effect\":").append(num(e));
         appendSe(sb, e, fit.se[col], fit.seCluster[col], fit.clusters);
         if (hasDescendants(s, i)) {
            double[] d = effectAtDefaults(mf, s, i);
            sb.append(",\"effectAtDefaults\":{\"effect\":").append(num(d[0]));
            appendSe(sb, d[0], d[1], d[2], fit.clusters);
            sb.append('}');
         }
         sb.append('}');
      }
      sb.append("],\"dropped\":[").append(dropped).append("],\"leaks\":[");
      first = true;
      for (int i = 0; i < f; i++) {
         int col = mf.leakCol()[i];
         if (col < 0 || !fit.kept[col]) {
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         double e = fit.beta[col];
         sb.append("{\"factor\":\"").append(esc(s.factorIds()[i])).append("\",\"effect\":").append(num(e));
         appendSe(sb, e, fit.se[col], fit.seCluster[col], fit.clusters);
         sb.append('}');
      }
      sb.append(']');
      int base = 1 + f + leakColumns(s);
      if (mf.dummies() > 0) {
         sb.append(",\"contexts\":{");
         for (int i = 0; i < mf.dummies(); i++) {
            int col = base + i;
            if (i > 0) {
               sb.append(',');
            }
            sb.append('"').append(s.ctxNames()[mf.dummyCtx()[i]]).append("\":{\"coef\":").append(num(fit.beta[col])).append(",\"se\":")
               .append(num(fit.se[col])).append(",\"seCluster\":").append(num(fit.seCluster[col])).append('}');
         }
         sb.append('}');
      }
      sb.append(",\"covariates\":{");
      for (int i = 0; i < s.covNames().length; i++) {
         int col = base + mf.dummies() + i;
         if (i > 0) {
            sb.append(',');
         }
         sb.append('"').append(s.covNames()[i]).append("\":{\"coef\":").append(num(fit.beta[col])).append(",\"se\":").append(num(fit.se[col]))
            .append(",\"seCluster\":").append(num(fit.seCluster[col])).append('}');
      }
      return sb.append("}}").toString();
   }

   /** results object: {"pooled":{"n","metrics":{...}},"byContext":{"DC":{...}}} */
   static String resultsJson(List<AbBlock> blocks, Spec s) {
      StringBuilder sb = new StringBuilder(1 << 16);
      sb.append("{\"pooled\":");
      appendGroup(sb, blocks, s, -1);
      sb.append(",\"byContext\":{");
      boolean first = true;
      for (int c = 0; c < s.ctxNames().length; c++) {
         if (c == s.ctxLoad() || !contextFittable(blocks, s, c)) {
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         sb.append('"').append(s.ctxNames()[c]).append("\":");
         appendGroup(sb, blocks, s, c);
      }
      return sb.append("}}").toString();
   }

   private static void appendGroup(StringBuilder sb, List<AbBlock> blocks, Spec s, int ctx) {
      int n = 0;
      for (AbBlock b : blocks) {
         if (usable(b, s) && (ctx < 0 || b.ctx() == ctx)) {
            n++;
         }
      }
      sb.append("{\"n\":").append(n).append(",\"metrics\":{");
      boolean first = true;
      for (int m = 0; m < s.metricNames().length; m++) {
         MetricFit mf = ctx < 0 ? fitPooled(blocks, s, m) : fitContext(blocks, s, m, ctx);
         if (mf == null) {
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         sb.append('"').append(s.metricNames()[m]).append("\":").append(fitJson(mf, s));
      }
      sb.append("}}");
   }

   static String blockJsonLine(AbBlock b, Spec s) {
      StringBuilder sb = new StringBuilder(320 + s.metricNames().length * 16);
      sb.append("{\"kind\":\"block\",\"i\":").append(b.index()).append(",\"seg\":").append(b.seg()).append(",\"segFlip\":").append(b.segFlip())
         .append(",\"sinceSlowMs\":").append(num(b.sinceSlowMs())).append(",\"tMs\":").append(num(b.tMs())).append(",\"ctx\":\"")
         .append(s.ctxNames()[b.ctx()]).append("\",\"ctxKey\":\"").append(esc(b.ctxKey())).append("\",\"focused\":").append(b.focused())
         .append(",\"taint\":").append(b.taint() == null ? "null" : "\"" + esc(b.taint()) + "\"")
         .append(",\"frames\":").append(b.frames()).append(",\"settleFrames\":").append(b.settleFrames()).append(",\"w\":").append(num(b.w()))
         .append(",\"on\":\"");
      for (boolean v : b.on()) {
         sb.append(v ? '1' : '0');
      }
      sb.append("\",\"m\":{");
      for (int i = 0; i < s.metricNames().length; i++) {
         if (i > 0) {
            sb.append(',');
         }
         sb.append('"').append(s.metricNames()[i]).append("\":").append(num(b.m()[i]));
      }
      sb.append("},\"cov\":{");
      for (int i = 0; i < s.covNames().length; i++) {
         if (i > 0) {
            sb.append(',');
         }
         sb.append('"').append(s.covNames()[i]).append("\":").append(num(b.cov()[i]));
      }
      return sb.append("}}").toString();
   }

   static String num(double v) {
      return Double.isFinite(v) ? String.format(Locale.ROOT, "%.6g", v) : "null";
   }

   static String esc(String s) {
      StringBuilder sb = null;
      for (int i = 0; i < s.length(); i++) {
         char ch = s.charAt(i);
         if (ch == '"' || ch == '\\' || ch < 0x20) {
            if (sb == null) {
               sb = new StringBuilder(s.length() + 8).append(s, 0, i);
            }
            if (ch == '"' || ch == '\\') {
               sb.append('\\').append(ch);
            } else {
               sb.append(String.format(Locale.ROOT, "\\u%04x", (int)ch));
            }
         } else if (sb != null) {
            sb.append(ch);
         }
      }
      return sb == null ? s : sb.toString();
   }
}
