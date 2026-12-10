package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// ReplayRoute: the routing rule, switching both ways from measured costs, allocation-free measuring, and that a route only picks
// between the gate and the gate-off (vanilla) path.
class ReplayRouteTest {
   @AfterEach
   void restore() {
      ReplayRoute.enabled = true;
      Tunables.replayRouteWindow = Tunables.DEF_REPLAY_ROUTE_WINDOW;
   }

   @Test
   void netIsTheExpectedSavingPerGatedEntity() {
      // in-game ArmorStand (prof 1209-231552, submit only): h = 1171276 / 2370414, m = 178650 / 2370414
      double h = 1171276.0 / 2370414.0;
      double m = 178650.0 / 2370414.0;
      double net = ReplayRoute.net(349.0, h, m, 541.0, 105.5, 680.3);
      assertEquals(h * (541.0 - 105.5) - 349.0 - m * (680.3 - 541.0), net, 1e-9);
      assertTrue(net < 0.0, "the gate loses there: " + net);
      assertEquals(-1040.0, ReplayRoute.net(1040.0, 0.0, 0.0, 800.0, 0.0, 0.0), 1e-9, "never replayed: the whole compare is lost");
      assertEquals(0.0, ReplayRoute.net(100.0, 0.5, 0.0, 300.0, 100.0, 0.0), 1e-9, "break-even");
   }

   // one timed frame of a class: gated entities, compare ns each, then submits by kind with their submit + prepare ns each
   private static void frame(ReplayRoute r, int gated, long gateNs, int plain, long plainNs, int record, long recordNs, int replay, long replayNs) {
      for (int i = 0; i < gated && r.rateMeasured; i++) {
         r.gated(gateNs);
      }
      submits(r, StateKey.SUB_PLAIN, plain, plainNs);
      submits(r, StateKey.SUB_RECORD, record, recordNs);
      submits(r, StateKey.SUB_REPLAY, replay, replayNs);
   }

   private static void submits(ReplayRoute r, int kind, int n, long ns) {
      for (int i = 0; i < n; i++) {
         ReplayRoute.Slot slot = ReplayRoute.acquire(r);
         ReplayRoute.submitted(slot, kind, ns / 2);
         ReplayRoute.prepared(slot, ns - ns / 2);
      }
   }

   // next frame: fold + decide what the last frame measured, then this frame's flags (every frame sampled)
   private static void next(ReplayRoute r, boolean probe) {
      if (r.measuring) {
         r.fold();
      }
      r.decide();
      r.frame(true, probe);
   }

   @Test
   void switchesToVanillaWhenTheGateLosesAndBackWhenItWins() {
      ReplayRoute r = new ReplayRoute("Test");
      for (int f = 0; f < 3; f++) {
         next(r, false);
         assertTrue(r.gateRuns);
      }
      assertTrue(r.rateMeasured, "steady after the warmup frames");
      for (int f = 0; f < 40; f++) {
         // 100 entities: compare 350 ns, half replayed at 100 ns, 5 recorded at 700, the rest vanilla at 540
         frame(r, 100, 350, 45, 540, 5, 700, 50, 100);
         next(r, false);
      }
      assertFalse(r.gate, "net = 0.5 * 440 - 350 - 0.05 * 160 < 0");
      assertEquals(1L, r.toVanilla);
      assertEquals(0.5 * 440 - 350 - 0.05 * 160, r.net, 1e-6);
      // routed to vanilla: no gate outside probes; vanilla cost still measured on sampled frames
      next(r, false);
      assertFalse(r.gateRuns);
      assertFalse(r.rateMeasured);
      assertTrue(r.measuring);
      // unchanged costs on vanilla frames and probes: stays vanilla
      for (int f = 0; f < 40; f++) {
         frame(r, 0, 0, 100, 540, 0, 0, 0, 0);
         next(r, f % 8 < 4);
         if (r.rateMeasured) {
            frame(r, 100, 350, 45, 540, 5, 700, 50, 100);
         }
      }
      assertFalse(r.gate);
      // the compare gets cheaper (100 ns): only a probe can see it
      for (int f = 0; f < 40; f++) {
         next(r, false);
         frame(r, 0, 0, 100, 540, 0, 0, 0, 0);
      }
      assertFalse(r.gate);
      int probeFrames = 0;
      while (!r.gate && probeFrames < 40) {
         next(r, true);
         assertTrue(r.gateRuns, "probe");
         probeFrames++;
         if (r.rateMeasured) {
            frame(r, 100, 100, 45, 540, 5, 700, 50, 100);
         } else {
            frame(r, 0, 0, 100, 540, 0, 0, 0, 0);
         }
      }
      assertTrue(r.gate, "net = 0.5 * 440 - 100 - 0.05 * 160 > 0");
      assertEquals(1L, r.toGate);
      assertTrue(probeFrames > ReplayRoute.WARMUP + 1);
   }

   @Test
   void aCostlierVanillaPathBringsTheGateBackWithoutAProbe() {
      ReplayRoute r = new ReplayRoute("Test");
      for (int f = 0; f < 40; f++) {
         next(r, false);
         frame(r, 100, 350, 45, 540, 5, 700, 50, 100);
      }
      next(r, false);
      assertFalse(r.gate);
      // the draw path changes: vanilla 1400 ns per entity, measured on every sampled vanilla frame
      for (int f = 0; f < 40 && !r.gate; f++) {
         frame(r, 0, 0, 100, 1400, 0, 0, 0, 0);
         next(r, false);
      }
      assertTrue(r.gate);
      assertEquals(1L, r.toGate);
   }

   @Test
   void profJsonParses() {
      ReplayRoute r = new ReplayRoute("Json");
      for (int f = 0; f < 10; f++) {
         next(r, false);
         frame(r, 10, 100, 5, 500, 1, 700, 4, 100);
      }
      com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(r.json()).getAsJsonObject();
      assertEquals("gate", o.get("route").getAsString());
      assertTrue(o.get("netNs").isJsonPrimitive());
      com.google.gson.JsonParser.parseString(ReplayRoute.summaryJson());
      assertTrue(new ReplayRoute("Fresh").json().contains("\"netNs\": null"));
   }

   @Test
   void keepsTheRouteUntilEveryTermItNeedsIsMeasured() {
      ReplayRoute r = new ReplayRoute("Test");
      for (int f = 0; f < 10; f++) {
         next(r, false);
         // compares and replays, nothing submitted plainly yet: V unknown
         frame(r, 10, 5000, 0, 0, 0, 0, 10, 100);
      }
      assertTrue(r.gate);
      assertTrue(Double.isNaN(r.net));
   }

   @Test
   void switchedOffGatesEveryClass() {
      ReplayRoute r = new ReplayRoute("Test");
      r.gate = false;
      ReplayRoute.enabled = false;
      next(r, false);
      assertTrue(r.gateRuns);
   }

   private static long allocated() {
      return ((com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
   }

   @Test
   void measuringAllocatesNothing() {
      ReplayRoute r = new ReplayRoute("Alloc");
      ReplayRoute.register(r);
      for (int f = 0; f < 200_000; f++) {
         ReplayRoute.newFrame(f);
         frame(r, 50, 300, 20, 500, 5, 700, 25, 100);
      }
      // the allocation probe itself allocates (792 B a call on this JDK): measured on an empty span and taken off
      long probe = -allocated() + allocated();
      long b0 = allocated();
      for (int f = 200_000; f < 400_000; f++) {
         ReplayRoute.newFrame(f);
         frame(r, 50, 300, 20, 500, 5, 700, 25, 100);
      }
      assertEquals(0L, allocated() - b0 - probe);
   }

   // Timing cost per entity-frame at the default sampling: 2 nanoTime calls each for the compare and the submit, and for the prepare
   // of each submit (4 per entity, armor stand body + head + hands), on 1 frame in replayRouteSampleEvery. It must stay well under the
   // cheapest compare the route can remove (ReplayGateCostTest: ~150 ns for a name-only armor stand).
   @Test
   void timingOverheadIsSmall() {
      double nanoTime = ReplayRoute.nanoTimeNs();
      double perEntityFrame = (2 + 2 + 2 * 4) * nanoTime / Tunables.DEF_REPLAY_ROUTE_SAMPLE_EVERY;
      System.out.printf(java.util.Locale.ROOT, "[ReplayRoute] nanoTime %.1f ns, timing overhead %.2f ns per entity-frame%n", nanoTime, perEntityFrame);
      assertTrue(perEntityFrame < 10.0, perEntityFrame + " ns");
   }

   private static ClassNode node(Class<?> c) throws java.io.IOException {
      ClassNode n = new ClassNode();
      try (java.io.InputStream in = c.getResourceAsStream(c.getSimpleName() + ".class")) {
         new ClassReader(in.readAllBytes()).accept(n, 0);
      }
      return n;
   }

   private static List<String> calls(ClassNode c, String method) {
      List<String> out = new java.util.ArrayList<>();
      for (MethodNode m : c.methods) {
         if (m.name.equals(method)) {
            for (AbstractInsnNode i : m.instructions) {
               if (i instanceof MethodInsnNode call) {
                  out.add(call.name);
               }
            }
         }
      }
      return out;
   }

   // a vanilla-routed class takes the gate-off path (Replay Unchanged Entities off): nothing compared, flags cleared, pose version
   // bumped, so SubmitReplay neither replays nor records and the submit runs the vanilla way
   @Test
   void vanillaRouteIsTheGateOffPath() throws Exception {
      List<String> gate = calls(node(RenderStateCache.class), "replayGate");
      assertEquals(2L, gate.stream().filter("submitVanilla"::equals).count(), "replay off and routed to vanilla");
      assertEquals(1L, gate.stream().filter("gateCompare"::equals).count());
      List<String> vanilla = calls(node(RenderStateCache.class), "submitVanilla");
      assertEquals(List.of("aeterna$setStaticPose", "aeterna$setSubmitStatic", "aeterna$bumpPoseVersion"), vanilla);
   }
}
