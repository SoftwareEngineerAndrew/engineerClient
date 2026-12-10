package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

// /aeterna prof auto analysis: randomized blocks with known effects are recovered (flat and nested under parents); leak columns
// catch a child that is not really gated; cluster SEs cover drift shared by a slow segment; unfocused/load blocks never enter
// fits; output shapes are the ones tools/prof/ab_report.py reads.
final class AbAnalysisTest {
   private static final String[] FACTORS = {"m/a", "m/b", "m/c", "m/d", "m/e", "m/f"};
   private static final double[] EFFECT = {-5.0, 0.0, 3.0, 0.0, -1.5, 8.0};
   private static final String[] METRICS = {"frameUs", "gpuUs"};
   private static final String[] COVS = {"entities", "players"};

   private static AbAnalysis.Spec spec(String[] ids, int[][] anc, boolean[] slow) {
      return new AbAnalysis.Spec(ids, anc, slow, METRICS, COVS, AbHarness.CTX_NAMES, AbHarness.CTX_LOAD);
   }

   private static AbAnalysis.Spec flatSpec() {
      int[][] anc = new int[FACTORS.length][];
      Arrays.fill(anc, new int[0]);
      return spec(FACTORS, anc, new boolean[FACTORS.length]);
   }

   private static double gaussian(SplittableRandom r) {
      double u1 = r.nextDouble();
      double u2 = r.nextDouble();
      return Math.sqrt(-2.0 * Math.log(Math.max(u1, Double.MIN_VALUE))) * Math.cos(2.0 * Math.PI * u2);
   }

   private static AbBlock block(int i, int ctx, boolean focused, boolean[] on, double[] m, double[] cov, int seg) {
      return new AbBlock(i, i * 500.0, ctx, ctx == AbHarness.CTX_HUB ? "none|Hub" : "none|DungeonClear", focused, null, 600, 200, 350.0, on, m, cov, seg,
         false, Double.NaN);
   }

   private static List<AbBlock> blocks(int n, long seed) {
      SplittableRandom r = new SplittableRandom(seed);
      List<AbBlock> out = new ArrayList<>();
      for (int i = 0; i < n; i++) {
         boolean[] on = new boolean[FACTORS.length];
         int ctx = r.nextInt(4) == 0 ? AbHarness.CTX_HUB : AbHarness.CTX_DC;
         double ents = 100.0 + r.nextDouble() * 200.0;
         double y = (ctx == AbHarness.CTX_HUB ? 900.0 : 500.0) + 0.5 * ents;
         for (int f = 0; f < on.length; f++) {
            on[f] = r.nextBoolean();
            if (on[f]) {
               y += EFFECT[f];
            }
         }
         y += (r.nextDouble() - 0.5) * 20.0;
         out.add(block(i, ctx, true, on, new double[]{y, Double.NaN}, new double[]{ents, 5.0}, i / 10));
      }
      // blocks that must never be fitted: unfocused, and the load context (wild values would wreck the fit)
      out.add(block(n, AbHarness.CTX_DC, false, new boolean[FACTORS.length], new double[]{1e9, 0.0}, new double[]{0.0, 0.0}, n / 10));
      out.add(new AbBlock(n + 1, 0.0, AbHarness.CTX_LOAD, "LevelLoadingScreen|Unknown", true, null, 10, 0, 350.0, new boolean[FACTORS.length],
         new double[]{1e9, 0.0}, new double[]{0.0, 0.0}, n / 10, false, Double.NaN));
      // a tainted block (e.g. a Terrain Draw tripwire fallback inside it) is focused and in a fit context, but never fitted
      out.add(new AbBlock(n + 2, 0.0, AbHarness.CTX_DC, "none|DungeonClear", true, "terrainTripwire", 600, 200, 350.0, new boolean[FACTORS.length],
         new double[]{1e9, 0.0}, new double[]{0.0, 0.0}, n / 10, false, Double.NaN));
      return out;
   }

   @Test
   void pooledFitRecoversEffectsAndIgnoresUnfocusedAndLoadBlocks() {
      List<AbBlock> b = blocks(800, 3L);
      AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(b, flatSpec(), 0);
      assertNotNull(mf);
      assertEquals(800, mf.fit().n, "unfocused + load blocks excluded");
      assertEquals(1, mf.dummies(), "DC reference + HUB dummy");
      assertEquals(80, mf.fit().clusters, "one cluster per segment of 10 blocks");
      for (AbAnalysis.Effect e : AbAnalysis.effects(mf, FACTORS.length)) {
         assertTrue(Math.abs(e.effect() - EFFECT[e.factor()]) < 4.5 * e.se(), FACTORS[e.factor()] + " " + e.effect() + " +- " + e.se());
         // fast factors (redrawn every block, independent noise): the cluster SE estimates the same quantity as the model SE
         assertTrue(e.seCluster() > 0.6 * e.se() && e.seCluster() < 1.6 * e.se(), e.seCluster() + " vs " + e.se());
      }
      // the covariate (0.5 us per entity) is recovered too
      int covCol = 1 + FACTORS.length + AbAnalysis.leakColumns(flatSpec()) + mf.dummies();
      assertEquals(0.5, mf.fit().beta[covCol], 0.05);
   }

   // p -> c -> g (g's ancestors: c, p), x independent
   private static final String[] NEST_IDS = {"m/p", "m/c", "m/g", "m/x"};
   private static final int[][] NEST_ANC = {{}, {0}, {1, 0}, {}};

   private static List<AbBlock> nestedBlocks(int n, long seed, double bp, double bc, double bg, double bx, boolean cActsAlways) {
      SplittableRandom r = new SplittableRandom(seed);
      List<AbBlock> out = new ArrayList<>();
      for (int i = 0; i < n; i++) {
         boolean[] on = new boolean[4];
         for (int f = 0; f < 4; f++) {
            on[f] = r.nextBoolean();
         }
         double y = 500.0;
         if (on[0]) {
            y += bp;
         }
         if (on[1] && (on[0] || cActsAlways)) {
            y += bc;
         }
         if (on[2] && on[1] && on[0]) {
            y += bg;
         }
         if (on[3]) {
            y += bx;
         }
         y += gaussian(r) * 4.0;
         out.add(block(i, AbHarness.CTX_DC, true, on, new double[]{y, Double.NaN}, new double[]{150.0, 5.0}, i / 8));
      }
      return out;
   }

   @Test
   void nestedCodingRecoversChildEffectsLeaksAreZeroAndDefaultsSumTheSubtree() {
      AbAnalysis.Spec s = spec(NEST_IDS, NEST_ANC, new boolean[4]);
      assertEquals(2, AbAnalysis.leakColumns(s), "c and g have ancestors");
      AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(nestedBlocks(1600, 11L, -20.0, 6.0, -3.0, 2.0, false), s, 0);
      assertNotNull(mf);
      double[] truth = {-20.0, 6.0, -3.0, 2.0};
      for (AbAnalysis.Effect e : AbAnalysis.effects(mf, 4)) {
         assertTrue(Math.abs(e.effect() - truth[e.factor()]) < 4.5 * e.se(), NEST_IDS[e.factor()] + " " + e.effect() + " +- " + e.se());
      }
      for (int f : new int[]{1, 2}) {
         int col = mf.leakCol()[f];
         assertTrue(col > 0);
         assertTrue(Math.abs(mf.fit().beta[col]) < 4.5 * mf.fit().se[col], "leak of a gated child is zero: " + mf.fit().beta[col]);
      }
      assertEquals(-1, mf.leakCol()[0]);
      assertEquals(-1, mf.leakCol()[3]);
      // turning p off from the defaults also silences c and g
      double[] dp = AbAnalysis.effectAtDefaults(mf, s, 0);
      assertTrue(Math.abs(dp[0] - (-20.0 + 6.0 - 3.0)) < 4.5 * dp[1], "p at defaults " + dp[0] + " +- " + dp[1]);
      double[] dc = AbAnalysis.effectAtDefaults(mf, s, 1);
      assertTrue(Math.abs(dc[0] - (6.0 - 3.0)) < 4.5 * dc[1], "c at defaults " + dc[0] + " +- " + dc[1]);
      assertTrue(AbAnalysis.hasDescendants(s, 0) && AbAnalysis.hasDescendants(s, 1));
      assertFalse(AbAnalysis.hasDescendants(s, 2) || AbAnalysis.hasDescendants(s, 3));
      // a leaf's contrast is its own coefficient and SEs
      double[] dg = AbAnalysis.effectAtDefaults(mf, s, 2);
      assertEquals(mf.fit().beta[3], dg[0], 1e-9);
      assertEquals(mf.fit().se[3], dg[1], 1e-9);
      assertEquals(mf.fit().seCluster[3], dg[2], 1e-9);
   }

   @Test
   void leakColumnFlagsAChildThatActsWithItsParentOff() {
      AbAnalysis.Spec s = spec(NEST_IDS, NEST_ANC, new boolean[4]);
      AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(nestedBlocks(1600, 13L, -20.0, 6.0, 0.0, 0.0, true), s, 0);
      assertNotNull(mf);
      int col = mf.leakCol()[1];
      double leak = mf.fit().beta[col];
      assertTrue(Math.abs(leak - 6.0) < 4.5 * mf.fit().se[col], "leak estimates c's effect with p off: " + leak);
      assertTrue(Math.abs(leak / mf.fit().seCluster[col]) > 6.0, "and is unmistakable");
   }

   @Test
   void clusterSeCoversDriftSharedBySlowSegmentsAndModelSeDoesNot() {
      // one slow factor (redrawn per segment of 10 blocks) and one fast factor, both with zero effect; each segment shares a
      // drift term far larger than the per-block noise, as a scene does in game
      AbAnalysis.Spec s = spec(new String[]{"m/slow", "m/fast"}, new int[][]{{}, {}}, new boolean[]{true, false});
      int reps = 300;
      double[] est = new double[reps];
      double sumSe = 0.0;
      double sumSeC = 0.0;
      double sumSeFast = 0.0;
      double sumSeCFast = 0.0;
      double[] estFast = new double[reps];
      for (int rep = 0; rep < reps; rep++) {
         SplittableRandom r = new SplittableRandom(1000L + rep);
         List<AbBlock> b = new ArrayList<>();
         boolean slow = false;
         double drift = 0.0;
         for (int i = 0; i < 400; i++) {
            if (i % 10 == 0) {
               slow = r.nextBoolean();
               drift = gaussian(r) * 30.0;
            }
            boolean fast = r.nextBoolean();
            double y = 500.0 + drift + gaussian(r) * 5.0;
            b.add(block(i, AbHarness.CTX_DC, true, new boolean[]{slow, fast}, new double[]{y, Double.NaN}, new double[]{150.0, 5.0}, i / 10));
         }
         AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(b, s, 0);
         assertNotNull(mf);
         assertEquals(40, mf.fit().clusters);
         est[rep] = mf.fit().beta[1];
         sumSe += mf.fit().se[1];
         sumSeC += mf.fit().seCluster[1];
         estFast[rep] = mf.fit().beta[2];
         sumSeFast += mf.fit().se[2];
         sumSeCFast += mf.fit().seCluster[2];
      }
      double sd = sd(est);
      double meanSe = sumSe / reps;
      double meanSeC = sumSeC / reps;
      assertTrue(meanSeC > 0.8 * sd && meanSeC < 1.2 * sd, "cluster SE " + meanSeC + " vs empirical " + sd);
      assertTrue(meanSe < 0.5 * sd, "model SE " + meanSe + " understates the slow factor's real spread " + sd);
      double sdFast = sd(estFast);
      assertTrue(sumSeFast / reps > 0.8 * sdFast && sumSeFast / reps < 1.25 * sdFast, "fast model SE " + sumSeFast / reps + " vs " + sdFast);
      assertTrue(sumSeCFast / reps > 0.75 * sdFast && sumSeCFast / reps < 1.3 * sdFast, "fast cluster SE " + sumSeCFast / reps + " vs " + sdFast);
   }

   private static double sd(double[] v) {
      double m = 0.0;
      for (double x : v) {
         m += x;
      }
      m /= v.length;
      double ss = 0.0;
      for (double x : v) {
         ss += (x - m) * (x - m);
      }
      return Math.sqrt(ss / (v.length - 1));
   }

   @Test
   void allNaNMetricHasNoFitAndSmallContextsAreNotFitted() {
      List<AbBlock> b = blocks(800, 5L);
      assertNull(AbAnalysis.fitPooled(b, flatSpec(), 1), "gpuUs never measured");
      assertTrue(AbAnalysis.contextFittable(b, flatSpec(), AbHarness.CTX_DC));
      assertFalse(AbAnalysis.contextFittable(b, flatSpec(), AbHarness.CTX_PI));
      assertFalse(AbAnalysis.contextFittable(b, flatSpec(), AbHarness.CTX_LOAD), "only one load block, and load is never fitted");
   }

   @Test
   void jsonShapes() {
      List<AbBlock> b = blocks(400, 9L);
      String results = AbAnalysis.resultsJson(b, flatSpec());
      assertTrue(results.startsWith("{\"pooled\":{\"n\":400,\"metrics\":{\"frameUs\":{\"n\":400,\"p\":"));
      assertTrue(results.contains("\"clusters\":40,\"tUses\":\"seCluster\""));
      assertTrue(results.contains("\"byContext\":{\"DC\":"));
      assertTrue(results.contains("\"effects\":[{\"factor\":\"m/a\",\"slow\":false,\"effect\":"));
      assertTrue(results.contains("\"leaks\":[]"));
      assertTrue(results.contains("\"contexts\":{\"HUB\":{\"coef\":"));
      assertTrue(results.contains("\"covariates\":{\"entities\":{\"coef\":"));
      assertFalse(results.contains("\"gpuUs\""), "no fit for an unmeasured metric");
      String line = AbAnalysis.blockJsonLine(b.get(0), flatSpec());
      assertTrue(line.startsWith("{\"kind\":\"block\",\"i\":0,\"seg\":0,\"segFlip\":false,\"sinceSlowMs\":null,\"tMs\":0.00000,\"ctx\":\""), line);
      assertTrue(line.contains("\"m\":{\"frameUs\":"));
      assertTrue(line.contains("\"gpuUs\":null"));
      assertTrue(line.matches(".*\"on\":\"[01]{6}\".*"));
      assertEquals("null", AbAnalysis.num(Double.NaN));
      assertEquals("a\\\"b\\\\c\\u0001", AbAnalysis.esc("a\"b\\c\u0001"));

      AbAnalysis.Spec ns = spec(NEST_IDS, NEST_ANC, new boolean[]{true, false, false, false});
      String nested = AbAnalysis.resultsJson(nestedBlocks(400, 17L, -20.0, 6.0, -3.0, 2.0, false), ns);
      assertTrue(nested.contains("{\"factor\":\"m/p\",\"slow\":true,\"effect\":"));
      assertTrue(nested.contains("\"effectAtDefaults\":{\"effect\":"));
      assertTrue(nested.contains("\"leaks\":[{\"factor\":\"m/c\",\"effect\":"));
      assertTrue(nested.contains("{\"factor\":\"m/g\",\"effect\":"));
   }

   @Test
   void contextGroups() {
      assertEquals(AbHarness.CTX_DC, AbHarness.ctxGroup("none", "DungeonClear"));
      assertEquals(AbHarness.CTX_BOSS, AbHarness.ctxGroup("none", "DungeonBoss"));
      assertEquals(AbHarness.CTX_BOSS, AbHarness.ctxGroup("none", "P3Sim"));
      assertEquals(AbHarness.CTX_HUB, AbHarness.ctxGroup("none", "Hub"));
      assertEquals(AbHarness.CTX_DH, AbHarness.ctxGroup("none", "DungeonHub"));
      assertEquals(AbHarness.CTX_PI, AbHarness.ctxGroup("none", "PrivateIsland"));
      assertEquals(AbHarness.CTX_OTHER, AbHarness.ctxGroup("none", "Garden"));
      assertEquals(AbHarness.CTX_CLICK, AbHarness.ctxGroup("AdmClickGui", "DungeonClear"));
      assertEquals(AbHarness.CTX_LOAD, AbHarness.ctxGroup("LevelLoadingScreen", "Unknown"));
      assertEquals(AbHarness.CTX_LOAD, AbHarness.ctxGroup("ReceivingLevelScreen", "Hub"));
      assertEquals(AbHarness.CTX_SCREEN, AbHarness.ctxGroup("ContainerScreen", "Hub"));
      assertEquals(AbHarness.CTX_NAMES.length, AbHarness.CTX_LOAD + 1);
   }

   @Test
   void metricLayoutCoversEveryPhaseCoreCounterAndGpuPass() {
      assertEquals(AbHarness.METRICS, AbHarness.METRIC_NAMES.length);
      assertEquals("frameUs", AbHarness.METRIC_NAMES[AbHarness.M_FRAME]);
      assertEquals("tickUs", AbHarness.METRIC_NAMES[AbHarness.M_CORE0]);
      for (int i = 0; i < ProfPhases.COUNT; i++) {
         assertEquals("ph." + ProfPhases.NAMES[i], AbHarness.METRIC_NAMES[AbHarness.M_PH0 + i]);
      }
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         assertEquals("gpu." + ProfPassBucket.NAMES[i], AbHarness.METRIC_NAMES[AbHarness.M_GPASS0 + i]);
      }
      // guiRenderNs is never written (no hook feeds it): a metric of it would be a column of zeros
      assertFalse(Arrays.asList(AbHarness.CORE_NAMES).contains("guiRenderUs"));
      assertEquals(0.5, AbHarness.P_ON);
   }

   @Test
   void timingTunablesAreCheckedBeforeARun() {
      assertNull(AbHarness.checkTimings(500, 150, 5000, 1500));
      assertNotNull(AbHarness.checkTimings(500, 500, 5000, 1500), "settle must be shorter than a block");
      assertNotNull(AbHarness.checkTimings(500, 150, 400, 100), "a slow hold shorter than a block never holds");
      assertNotNull(AbHarness.checkTimings(500, 150, 5000, 5000), "a slow settle as long as the hold leaves nothing to count");
      assertNull(AbHarness.checkTimings(io.github.aeterna.Tunables.DEF_AB_BLOCK_MS, io.github.aeterna.Tunables.DEF_AB_SETTLE_MS,
         io.github.aeterna.Tunables.DEF_AB_SLOW_HOLD_MS, io.github.aeterna.Tunables.DEF_AB_SLOW_SETTLE_MS), "the defaults are usable");
   }

   @Test
   void slugsAreStableAndReadable() {
      assertEquals("render_engine/reuse_entity_states", AbFactors.slug("Render Engine", "Reuse Entity States"));
      assertEquals("item_name_tag_engine/direct_name_tags", AbFactors.slug("Item & Name Tag Engine", "Direct Name Tags"));
      assertEquals("render_engine/a_b_block", AbFactors.slug("Render Engine", "A/B Block"));
   }
}
