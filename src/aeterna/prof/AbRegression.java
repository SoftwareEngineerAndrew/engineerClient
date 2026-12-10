package io.github.aeterna.prof;

import java.util.Arrays;

/**
 * Weighted least squares for the /aeterna prof auto harness (pure math, no game classes; pinned by AbRegressionTest).
 * Normal equations solved by a Cholesky factorisation that drops a column when what is left of it after the earlier columns
 * falls to rounding level (zero variance, or an exact combination of earlier columns), so column order decides which of a
 * collinear set survives:
 * callers put the intercept first, then factors, then context dummies, then covariates. No ridge: estimates are exact OLS.
 * Var(e_i) = sigma^2 / w_i, so scaling every weight by a constant changes nothing.
 * Two standard errors per coefficient:
 *  - se: the model SE (independent rows). Right for factors re-randomized every row.
 *  - seCluster: cluster-robust (CR1 sandwich) over the caller's cluster ids. Needed for factors held fixed across many rows
 *    (slow factors): rows sharing an assignment also share slow drift, which the model SE would count as independent evidence.
 */
public final class AbRegression {
   private AbRegression() {}

   public static final class Fit {
      public final int n;
      public final int p;
      public final int k;
      public final boolean[] kept;
      public final double[] beta;
      public final double[] se;
      public final double[] seCluster;
      /** residual SD of a row of average weight */
      public final double sigma;
      public final double r2;
      public final int dof;
      /** clusters with at least one usable row (seCluster is NaN below 2) */
      public final int clusters;
      // (X'WX)^-1 over kept columns (dropped rows/cols are 0), sigma^2, per-cluster score sums: transient, for contrast()
      private final double[] ainv;
      private final double sigma2;
      private final double[] scores;
      private final double crScale;

      Fit(int n, int p, int k, boolean[] kept, double[] beta, double[] se, double[] seCluster, double sigma, double r2, int clusters, double[] ainv,
         double sigma2, double[] scores, double crScale) {
         this.n = n;
         this.p = p;
         this.k = k;
         this.kept = kept;
         this.beta = beta;
         this.se = se;
         this.seCluster = seCluster;
         this.sigma = sigma;
         this.r2 = r2;
         this.dof = n - p;
         this.clusters = clusters;
         this.ainv = ainv;
         this.sigma2 = sigma2;
         this.scores = scores;
         this.crScale = crScale;
      }

      /**
       * Linear combination c'beta with its model and cluster-robust SEs ({estimate, se, seCluster}). A column the fit dropped
       * makes the estimate NaN when c uses it.
       */
      public double[] contrast(double[] c) {
         double est = 0.0;
         for (int i = 0; i < k; i++) {
            if (c[i] != 0.0) {
               if (!kept[i]) {
                  return new double[]{Double.NaN, Double.NaN, Double.NaN};
               }
               est += c[i] * beta[i];
            }
         }
         // a = Ainv c
         double[] a = new double[k];
         for (int i = 0; i < k; i++) {
            double s = 0.0;
            for (int j = 0; j < k; j++) {
               s += ainv[i * k + j] * c[j];
            }
            a[i] = s;
         }
         double q = 0.0;
         for (int i = 0; i < k; i++) {
            q += c[i] * a[i];
         }
         double se = dof > 0 ? Math.sqrt(Math.max(0.0, sigma2 * q)) : Double.NaN;
         double seC = Double.NaN;
         if (clusters >= 2 && dof > 0) {
            double m = 0.0;
            for (int g = 0; g < clusters; g++) {
               double t = 0.0;
               int o = g * k;
               for (int i = 0; i < k; i++) {
                  t += a[i] * scores[o + i];
               }
               m += t * t;
            }
            seC = Math.sqrt(crScale * m);
         }
         return new double[]{est, se, seC};
      }
   }

   /** Same as {@link #fit(double[], int, int, double[], double[], int[])} with every row its own cluster (heteroskedasticity-robust SE). */
   public static Fit fit(double[] x, int rows, int k, double[] y, double[] w) {
      int[] cl = new int[rows];
      for (int r = 0; r < rows; r++) {
         cl[r] = r;
      }
      return fit(x, rows, k, y, w, cl);
   }

   /**
    * @param x row-major design, rows * k (the caller supplies the intercept column)
    * @param w row weights; rows with w <= 0 or a non-finite y are skipped
    * @param cluster cluster id per row (any ints; rows of one id share a slow assignment)
    * @return null when no row is usable; otherwise beta/se are NaN for dropped columns and se is NaN when dof <= 0
    */
   public static Fit fit(double[] x, int rows, int k, double[] y, double[] w, int[] cluster) {
      double[] a = new double[k * k];
      double[] b = new double[k];
      int n = 0;
      double sw = 0.0;
      double swy = 0.0;
      for (int r = 0; r < rows; r++) {
         double wr = w[r];
         double yr = y[r];
         if (!(wr > 0.0) || !Double.isFinite(yr)) {
            continue;
         }
         n++;
         sw += wr;
         swy += wr * yr;
         int o = r * k;
         for (int i = 0; i < k; i++) {
            double xi = x[o + i];
            if (xi == 0.0) {
               continue;
            }
            double wxi = wr * xi;
            b[i] += wxi * yr;
            int ai = i * k;
            for (int j = 0; j <= i; j++) {
               a[ai + j] += wxi * x[o + j];
            }
         }
      }
      if (n == 0) {
         return null;
      }

      // lower-triangular L over kept columns, stored in place by original index
      double[] l = new double[k * k];
      boolean[] kept = new boolean[k];
      int p = 0;
      for (int j = 0; j < k; j++) {
         double ajj = a[j * k + j];
         double d = ajj;
         for (int m = 0; m < j; m++) {
            if (kept[m]) {
               double v = l[j * k + m];
               d -= v * v;
            }
         }
         // what is left of the column after removing earlier columns is at rounding level (k * eps of its own weighted
         // norm, the usual rank tolerance; relative, so column units do not matter): zero variance or collinear -> drop
         if (!(d > k * Math.ulp(1.0) * ajj)) {
            continue;
         }
         kept[j] = true;
         p++;
         double ljj = Math.sqrt(d);
         l[j * k + j] = ljj;
         for (int i = j + 1; i < k; i++) {
            double s = a[i * k + j];
            for (int m = 0; m < j; m++) {
               if (kept[m]) {
                  s -= l[i * k + m] * l[j * k + m];
               }
            }
            l[i * k + j] = s / ljj;
         }
      }

      // forward then back substitution over kept columns
      double[] z = new double[k];
      for (int i = 0; i < k; i++) {
         if (!kept[i]) {
            continue;
         }
         double s = b[i];
         for (int m = 0; m < i; m++) {
            if (kept[m]) {
               s -= l[i * k + m] * z[m];
            }
         }
         z[i] = s / l[i * k + i];
      }
      double[] beta = new double[k];
      Arrays.fill(beta, Double.NaN);
      for (int i = k - 1; i >= 0; i--) {
         if (!kept[i]) {
            continue;
         }
         double s = z[i];
         for (int m = i + 1; m < k; m++) {
            if (kept[m]) {
               s -= l[m * k + i] * beta[m];
            }
         }
         beta[i] = s / l[i * k + i];
      }

      // residuals -> SSE, R^2, and per-cluster score sums u_g = sum_r w_r e_r x_r (clusters renumbered densely)
      int[] dense = new int[rows];
      int clusters = 0;
      java.util.HashMap<Integer, Integer> ids = new java.util.HashMap<>();
      double ybar = swy / sw;
      double sse = 0.0;
      double sst = 0.0;
      double[] res = new double[rows];
      for (int r = 0; r < rows; r++) {
         double wr = w[r];
         double yr = y[r];
         if (!(wr > 0.0) || !Double.isFinite(yr)) {
            dense[r] = -1;
            continue;
         }
         Integer g = ids.get(cluster[r]);
         if (g == null) {
            g = clusters++;
            ids.put(cluster[r], g);
         }
         dense[r] = g;
         double pred = 0.0;
         int o = r * k;
         for (int i = 0; i < k; i++) {
            if (kept[i]) {
               pred += x[o + i] * beta[i];
            }
         }
         double e = yr - pred;
         res[r] = e;
         sse += wr * e * e;
         double dv = yr - ybar;
         sst += wr * dv * dv;
      }
      double[] scores = new double[clusters * k];
      for (int r = 0; r < rows; r++) {
         int g = dense[r];
         if (g < 0) {
            continue;
         }
         double we = w[r] * res[r];
         int o = r * k;
         int so = g * k;
         for (int i = 0; i < k; i++) {
            if (kept[i]) {
               scores[so + i] += we * x[o + i];
            }
         }
      }
      int dof = n - p;
      double sigma2 = dof > 0 ? sse / dof : Double.NaN;

      // L^-1 (lower), then Ainv = L^-T L^-1 over kept columns
      double[] inv = new double[k * k];
      for (int c = 0; c < k; c++) {
         if (!kept[c]) {
            continue;
         }
         for (int i = c; i < k; i++) {
            if (!kept[i]) {
               continue;
            }
            double s = i == c ? 1.0 : 0.0;
            for (int m = c; m < i; m++) {
               if (kept[m]) {
                  s -= l[i * k + m] * inv[m * k + c];
               }
            }
            inv[i * k + c] = s / l[i * k + i];
         }
      }
      double[] ainv = new double[k * k];
      for (int i = 0; i < k; i++) {
         if (!kept[i]) {
            continue;
         }
         for (int j = 0; j <= i; j++) {
            if (!kept[j]) {
               continue;
            }
            double s = 0.0;
            for (int m = i; m < k; m++) {
               if (kept[m]) {
                  s += inv[m * k + i] * inv[m * k + j];
               }
            }
            ainv[i * k + j] = s;
            ainv[j * k + i] = s;
         }
      }

      double[] se = new double[k];
      double[] seCluster = new double[k];
      Arrays.fill(se, Double.NaN);
      Arrays.fill(seCluster, Double.NaN);
      // CR1: G/(G-1) * (n-1)/(n-p), the standard small-sample correction of the cluster sandwich
      double crScale = clusters >= 2 && dof > 0 ? (clusters / (double)(clusters - 1)) * ((n - 1) / (double)dof) : Double.NaN;
      if (dof > 0) {
         for (int j = 0; j < k; j++) {
            if (!kept[j]) {
               continue;
            }
            se[j] = Math.sqrt(Math.max(0.0, sigma2 * ainv[j * k + j]));
            if (clusters >= 2) {
               double m = 0.0;
               for (int g = 0; g < clusters; g++) {
                  double t = 0.0;
                  int so = g * k;
                  int ao = j * k;
                  for (int i = 0; i < k; i++) {
                     t += ainv[ao + i] * scores[so + i];
                  }
                  m += t * t;
               }
               seCluster[j] = Math.sqrt(crScale * m);
            }
         }
      }
      double meanW = sw / n;
      double sigma = dof > 0 ? Math.sqrt(sigma2 / meanW) : Double.NaN;
      double r2 = sst > 0.0 ? 1.0 - sse / sst : Double.NaN;
      return new Fit(n, p, k, kept, beta, se, seCluster, sigma, r2, clusters, ainv, sigma2, scores, crScale);
   }
}
