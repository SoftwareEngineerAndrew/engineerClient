package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

// /aeterna prof auto math: exact OLS/WLS, column dropping, weight-scale invariance, closed forms.
final class AbRegressionTest {
   private static double gaussian(SplittableRandom r) {
      double u1 = r.nextDouble();
      double u2 = r.nextDouble();
      return Math.sqrt(-2.0 * Math.log(Math.max(u1, Double.MIN_VALUE))) * Math.cos(2.0 * Math.PI * u2);
   }

   @Test
   void recoversKnownEffectsWithinStandardErrors() {
      SplittableRandom r = new SplittableRandom(42L);
      int n = 1200;
      int factors = 12;
      int k = 1 + factors + 2 + 2;
      double[] truth = new double[k];
      truth[0] = 400.0;
      for (int i = 0; i < factors; i++) {
         truth[1 + i] = (i % 3 == 0) ? 0.0 : (i - 6) * 1.5;
      }
      truth[1 + factors] = 120.0;
      truth[2 + factors] = -60.0;
      truth[3 + factors] = 0.8;
      truth[4 + factors] = 4.0;
      double[] x = new double[n * k];
      double[] y = new double[n];
      double[] w = new double[n];
      for (int row = 0; row < n; row++) {
         int o = row * k;
         x[o] = 1.0;
         for (int i = 0; i < factors; i++) {
            x[o + 1 + i] = r.nextDouble() < 0.5 ? 1.0 : 0.0;
         }
         int ctx = r.nextInt(3);
         x[o + 1 + factors] = ctx == 1 ? 1.0 : 0.0;
         x[o + 2 + factors] = ctx == 2 ? 1.0 : 0.0;
         x[o + 3 + factors] = 50.0 + 200.0 * r.nextDouble();
         x[o + 4 + factors] = 30.0 * r.nextDouble();
         w[row] = 100.0 + 300.0 * r.nextDouble();
         double mean = 0.0;
         for (int j = 0; j < k; j++) {
            mean += truth[j] * x[o + j];
         }
         y[row] = mean + gaussian(r) * 20.0 * Math.sqrt(250.0 / w[row]);
      }
      AbRegression.Fit fit = AbRegression.fit(x, n, k, y, w);
      assertNotNull(fit);
      assertEquals(n, fit.n);
      assertEquals(k, fit.p);
      for (int j = 0; j < k; j++) {
         assertTrue(fit.kept[j]);
         double z = (fit.beta[j] - truth[j]) / fit.se[j];
         assertTrue(Math.abs(z) < 4.5, "column " + j + " beta " + fit.beta[j] + " truth " + truth[j] + " se " + fit.se[j]);
      }
      // a balanced binary factor's SE is about 2 sigma / sqrt(n)
      double expected = 2.0 * 20.0 / Math.sqrt(n);
      assertEquals(expected, fit.se[1], expected * 0.25);
      assertEquals(20.0, fit.sigma, 2.0);
      assertTrue(fit.r2 > 0.9);
   }

   @Test
   void dropsConstantZeroAndCollinearColumnsKeepsTheRest() {
      SplittableRandom r = new SplittableRandom(7L);
      int n = 300;
      int k = 6;
      double[] x = new double[n * k];
      double[] y = new double[n];
      double[] w = new double[n];
      for (int row = 0; row < n; row++) {
         int o = row * k;
         double f = r.nextDouble() < 0.5 ? 1.0 : 0.0;
         double g = r.nextDouble() < 0.5 ? 1.0 : 0.0;
         x[o] = 1.0;
         x[o + 1] = f;
         x[o + 2] = 1.0; // constant: collinear with the intercept
         x[o + 3] = f; // duplicate of column 1
         x[o + 4] = 0.0; // never varies
         x[o + 5] = g;
         y[row] = 10.0 + 3.0 * f - 2.0 * g + gaussian(r) * 0.1;
         w[row] = 1.0;
      }
      AbRegression.Fit fit = AbRegression.fit(x, n, k, y, w);
      assertNotNull(fit);
      assertTrue(fit.kept[0]);
      assertTrue(fit.kept[1]);
      assertFalse(fit.kept[2]);
      assertFalse(fit.kept[3]);
      assertFalse(fit.kept[4]);
      assertTrue(fit.kept[5]);
      assertEquals(3, fit.p);
      assertEquals(n - 3, fit.dof);
      assertTrue(Double.isNaN(fit.beta[2]) && Double.isNaN(fit.se[3]));
      assertEquals(3.0, fit.beta[1], 0.05);
      assertEquals(-2.0, fit.beta[5], 0.05);
   }

   @Test
   void scalingEveryWeightChangesNothing() {
      SplittableRandom r = new SplittableRandom(11L);
      int n = 200;
      int k = 4;
      double[] x = new double[n * k];
      double[] y = new double[n];
      double[] w = new double[n];
      double[] w2 = new double[n];
      for (int row = 0; row < n; row++) {
         int o = row * k;
         x[o] = 1.0;
         x[o + 1] = r.nextDouble() < 0.5 ? 1.0 : 0.0;
         x[o + 2] = r.nextDouble() < 0.5 ? 1.0 : 0.0;
         x[o + 3] = r.nextDouble() * 10.0;
         y[row] = 5.0 + x[o + 1] - x[o + 2] + 0.3 * x[o + 3] + gaussian(r);
         w[row] = 1.0 + r.nextDouble();
         w2[row] = w[row] * 1000.0;
      }
      AbRegression.Fit a = AbRegression.fit(x, n, k, y, w);
      AbRegression.Fit b = AbRegression.fit(x, n, k, y, w2);
      for (int j = 0; j < k; j++) {
         assertEquals(a.beta[j], b.beta[j], 1e-9 * Math.max(1.0, Math.abs(a.beta[j])));
         assertEquals(a.se[j], b.se[j], 1e-9 * Math.max(1.0, a.se[j]));
      }
      assertEquals(a.r2, b.r2, 1e-12);
   }

   @Test
   void singleFactorEqualsDifferenceOfMeansAndPooledVarianceSe() {
      double[] on = {10.0, 12.0, 11.0, 13.0};
      double[] off = {7.0, 9.0, 8.0};
      int n = on.length + off.length;
      int k = 2;
      double[] x = new double[n * k];
      double[] y = new double[n];
      double[] w = new double[n];
      int row = 0;
      for (double v : on) {
         x[row * k] = 1.0;
         x[row * k + 1] = 1.0;
         y[row] = v;
         w[row++] = 1.0;
      }
      for (double v : off) {
         x[row * k] = 1.0;
         y[row] = v;
         w[row++] = 1.0;
      }
      AbRegression.Fit fit = AbRegression.fit(x, n, k, y, w);
      double meanOn = 11.5;
      double meanOff = 8.0;
      assertEquals(meanOn - meanOff, fit.beta[1], 1e-12);
      assertEquals(meanOff, fit.beta[0], 1e-12);
      double sse = 0.0;
      for (double v : on) {
         sse += (v - meanOn) * (v - meanOn);
      }
      for (double v : off) {
         sse += (v - meanOff) * (v - meanOff);
      }
      double s2 = sse / (n - 2);
      assertEquals(Math.sqrt(s2 * (1.0 / on.length + 1.0 / off.length)), fit.se[1], 1e-12);
   }

   @Test
   void skipsRowsWithoutWeightOrValueAndReturnsNullWhenEmpty() {
      double[] x = {1, 1, 1, 0, 1, 1, 1, 0};
      double[] y = {5.0, 3.0, Double.NaN, 100.0};
      double[] w = {1.0, 1.0, 1.0, 0.0};
      AbRegression.Fit fit = AbRegression.fit(x, 4, 2, y, w);
      assertNotNull(fit);
      assertEquals(2, fit.n);
      assertEquals(2.0, fit.beta[1], 1e-12);
      assertTrue(Double.isNaN(fit.se[1]), "dof 0 -> no SE");
      assertNull(AbRegression.fit(x, 4, 2, new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN}, w));
   }

   // explicit (X'WX)^-1 by Gauss-Jordan, for checking the Cholesky-derived inverse and both SE formulas
   private static double[][] inverse(double[][] a) {
      int k = a.length;
      double[][] m = new double[k][2 * k];
      for (int i = 0; i < k; i++) {
         System.arraycopy(a[i], 0, m[i], 0, k);
         m[i][k + i] = 1.0;
      }
      for (int c = 0; c < k; c++) {
         int piv = c;
         for (int r = c + 1; r < k; r++) {
            if (Math.abs(m[r][c]) > Math.abs(m[piv][c])) {
               piv = r;
            }
         }
         double[] t = m[c];
         m[c] = m[piv];
         m[piv] = t;
         double d = m[c][c];
         for (int j = 0; j < 2 * k; j++) {
            m[c][j] /= d;
         }
         for (int r = 0; r < k; r++) {
            if (r != c) {
               double f = m[r][c];
               for (int j = 0; j < 2 * k; j++) {
                  m[r][j] -= f * m[c][j];
               }
            }
         }
      }
      double[][] inv = new double[k][k];
      for (int i = 0; i < k; i++) {
         System.arraycopy(m[i], k, inv[i], 0, k);
      }
      return inv;
   }

   @Test
   void contrastAndClusterSeMatchExplicitFormulas() {
      SplittableRandom r = new SplittableRandom(23L);
      int n = 90;
      int k = 4;
      double[] x = new double[n * k];
      double[] y = new double[n];
      double[] w = new double[n];
      int[] cl = new int[n];
      for (int row = 0; row < n; row++) {
         int o = row * k;
         x[o] = 1.0;
         x[o + 1] = r.nextBoolean() ? 1.0 : 0.0;
         x[o + 2] = r.nextBoolean() ? 1.0 : 0.0;
         x[o + 3] = r.nextDouble() * 5.0;
         y[row] = 3.0 + 2.0 * x[o + 1] - x[o + 2] + 0.4 * x[o + 3] + gaussian(r) * (1.0 + x[o + 1]);
         w[row] = 0.5 + r.nextDouble();
         cl[row] = row / 9;
      }
      AbRegression.Fit fit = AbRegression.fit(x, n, k, y, w, cl);
      assertNotNull(fit);
      assertEquals(10, fit.clusters);
      double[][] a = new double[k][k];
      for (int row = 0; row < n; row++) {
         for (int i = 0; i < k; i++) {
            for (int j = 0; j < k; j++) {
               a[i][j] += w[row] * x[row * k + i] * x[row * k + j];
            }
         }
      }
      double[][] ai = inverse(a);
      double sse = 0.0;
      double[][] u = new double[10][k];
      for (int row = 0; row < n; row++) {
         double pred = 0.0;
         for (int j = 0; j < k; j++) {
            pred += x[row * k + j] * fit.beta[j];
         }
         double e = y[row] - pred;
         sse += w[row] * e * e;
         for (int j = 0; j < k; j++) {
            u[cl[row]][j] += w[row] * e * x[row * k + j];
         }
      }
      double s2 = sse / (n - k);
      double scale = (10.0 / 9.0) * ((n - 1.0) / (n - k));
      double[] c = {0.0, 1.0, 1.0, 0.0};
      double[] ac = new double[k];
      for (int i = 0; i < k; i++) {
         for (int j = 0; j < k; j++) {
            ac[i] += ai[i][j] * c[j];
         }
      }
      double q = 0.0;
      for (int i = 0; i < k; i++) {
         q += c[i] * ac[i];
      }
      double meat = 0.0;
      for (double[] ug : u) {
         double t = 0.0;
         for (int i = 0; i < k; i++) {
            t += ac[i] * ug[i];
         }
         meat += t * t;
      }
      double[] got = fit.contrast(c);
      assertEquals(fit.beta[1] + fit.beta[2], got[0], 1e-12);
      assertEquals(Math.sqrt(s2 * q), got[1], 1e-9 * got[1]);
      assertEquals(Math.sqrt(scale * meat), got[2], 1e-9 * got[2]);
      for (int j = 0; j < k; j++) {
         assertEquals(Math.sqrt(s2 * ai[j][j]), fit.se[j], 1e-9 * fit.se[j]);
      }
      // cluster ids are labels: any ints with the same grouping give the same answer
      int[] relabeled = new int[n];
      for (int row = 0; row < n; row++) {
         relabeled[row] = cl[row] * 7919 - 50_000;
      }
      AbRegression.Fit g = AbRegression.fit(x, n, k, y, w, relabeled);
      for (int j = 0; j < k; j++) {
         assertEquals(fit.seCluster[j], g.seCluster[j], 1e-12 * fit.seCluster[j]);
      }
   }

   @Test
   void perRowClustersAreHeteroskedasticityRobustWhereTheModelSeIsNot() {
      // noise grows with |z|: the model SE of the slope understates its spread; the per-row sandwich does not
      int reps = 300;
      int n = 400;
      double[] est = new double[reps];
      double sumSe = 0.0;
      double sumRobust = 0.0;
      for (int rep = 0; rep < reps; rep++) {
         SplittableRandom r = new SplittableRandom(5000L + rep);
         double[] x = new double[n * 2];
         double[] y = new double[n];
         double[] w = new double[n];
         for (int row = 0; row < n; row++) {
            double z = r.nextDouble() * 2.0 - 1.0;
            x[row * 2] = 1.0;
            x[row * 2 + 1] = z;
            y[row] = 1.0 + 2.0 * z + gaussian(r) * (0.2 + 3.0 * z * z);
            w[row] = 1.0;
         }
         AbRegression.Fit fit = AbRegression.fit(x, n, 2, y, w);
         est[rep] = fit.beta[1];
         sumSe += fit.se[1];
         sumRobust += fit.seCluster[1];
      }
      double m = 0.0;
      for (double v : est) {
         m += v;
      }
      m /= reps;
      double ss = 0.0;
      for (double v : est) {
         ss += (v - m) * (v - m);
      }
      double sd = Math.sqrt(ss / (reps - 1));
      assertTrue(sumRobust / reps > 0.85 * sd && sumRobust / reps < 1.15 * sd, "robust " + sumRobust / reps + " vs empirical " + sd);
      assertTrue(sumSe / reps < 0.8 * sd, "model SE " + sumSe / reps + " vs empirical " + sd);
   }
}
