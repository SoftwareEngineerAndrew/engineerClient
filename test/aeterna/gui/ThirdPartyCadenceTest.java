package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.Tunables;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Third-party HUD layer cadence (ThirdPartyCadence): off = exactly the old once-per-tick rule; static and tick-aligned content
// stay once a tick (tick-aligned pays at most one probe per probe interval); content moving between ticks goes per frame and
// comes back when it settles / turns volatile / the layer goes idle. Plus the cleanup-wave Tunables defaults and their wiring.
final class ThirdPartyCadenceTest {
   private static final int FRAMES_PER_TICK = 3; // 60 fps
   private static final int PROBE = 20;
   private static final int QUIET = 20;

   interface Content {
      // does the frame-f-of-tick-t capture see different content than the previous capture?
      boolean changed(int tick, int frame, int capturesSoFar);
   }

   // drives the cadence the way RetainedHudCache does (layer.lastTick = tick of the last capture); returns captures
   private static int run(ThirdPartyCadence c, boolean adaptive, int ticks, Content content, boolean volatileContent, int[] perTick) {
      boolean hasContent = false;
      int lastTick = Integer.MIN_VALUE;
      int captures = 0;
      for (int t = 0; t < ticks; t++) {
         for (int f = 0; f < FRAMES_PER_TICK; f++) {
            if (!c.wantsCapture(adaptive, hasContent, t, lastTick, false, QUIET)) {
               continue;
            }
            boolean changed = !hasContent || content.changed(t, f, captures);
            hasContent = true;
            lastTick = t;
            captures++;
            if (perTick != null) {
               perTick[t]++;
            }
            if (adaptive) {
               c.onCapture(t, changed, volatileContent, PROBE);
            }
         }
      }
      return captures;
   }

   @Test
   void offIsTheOldOncePerTickRule() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      int[] per = new int[200];
      int caps = run(c, false, 200, (t, f, n) -> true, false, per);
      assertEquals(200, caps);
      for (int n : per) {
         assertEquals(1, n);
      }
      assertEquals(ThirdPartyCadence.MODE_TICK, c.mode());
      // the pure rule itself is unchanged (RetainedArchitectureTest pins it too)
      assertTrue(c.wantsCapture(false, false, 10, 10, false, QUIET));
      assertFalse(c.wantsCapture(false, true, 10, 10, false, QUIET));
      assertTrue(c.wantsCapture(false, true, 11, 10, false, QUIET));
      assertTrue(c.wantsCapture(false, true, 10, 10, true, QUIET));
   }

   @Test
   void staticContentStaysOnceATickWithoutProbes() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      int caps = run(c, true, 400, (t, f, n) -> false, false, null);
      // the very first capture is a change (empty -> content): one probe, unchanged
      assertEquals(400 + 1, caps);
      assertEquals(1, c.probeCaptures);
      assertEquals(0, c.probeChanged);
      assertEquals(0, c.enters);
      assertEquals(ThirdPartyCadence.MODE_TICK, c.mode());
   }

   @Test
   void tickAlignedContentNeverGoesPerFrameAndProbesAtMostOncePerInterval() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      // changes exactly once per tick (on the tick's first capture), never in between
      int[] per = new int[400];
      int caps = run(c, true, 400, (t, f, n) -> f == 0, false, per);
      assertEquals(0, c.enters, "tick-aligned content must stay on the tick cadence");
      assertEquals(400 / PROBE, c.probeCaptures, "one probe per probe interval");
      assertEquals(400 + 400 / PROBE, caps);
      for (int n : per) {
         assertTrue(n <= 2);
      }
   }

   @Test
   void contentMovingBetweenTicksGoesPerFrameThenSettles() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      int[] per = new int[200];
      // moves every frame for 50 ticks, then still
      run(c, true, 200, (t, f, n) -> t < 50, false, per);
      assertEquals(1, c.enters);
      assertEquals(1, c.probeChanged);
      // per frame while moving (after the probe of tick 0)
      for (int t = 1; t < 50; t++) {
         assertEquals(FRAMES_PER_TICK, per[t], "tick " + t);
      }
      // settles after QUIET quiet ticks, then once a tick again
      assertEquals(1, c.exits[ThirdPartyCadence.EXIT_QUIET]);
      assertEquals(ThirdPartyCadence.MODE_TICK, c.mode());
      for (int t = 50 + QUIET + 1; t < 200; t++) {
         assertEquals(1, per[t], "tick " + t);
      }
      assertTrue(c.intraTickChanges >= 49L * (FRAMES_PER_TICK - 1));
   }

   @Test
   void volatileContentNeverEntersAndLeavesFrameModeAtOnce() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      run(c, true, 100, (t, f, n) -> true, true, null);
      assertEquals(0, c.enters, "a volatile capture's 'changed' carries no information");
      assertEquals(0, c.probeCaptures);

      ThirdPartyCadence d = new ThirdPartyCadence();
      d.wantsCapture(true, false, 0, Integer.MIN_VALUE, false, QUIET);
      d.onCapture(0, true, false, PROBE);
      assertTrue(d.wantsCapture(true, true, 0, 0, false, QUIET), "probe pending");
      d.onCapture(0, true, false, PROBE);
      assertEquals(ThirdPartyCadence.MODE_FRAME, d.mode());
      d.onCapture(0, true, true, PROBE);
      assertEquals(ThirdPartyCadence.MODE_TICK, d.mode());
      assertEquals(1, d.exits[ThirdPartyCadence.EXIT_VOLATILE]);
   }

   @Test
   void idleOffAndResetLeaveFrameMode() {
      ThirdPartyCadence c = new ThirdPartyCadence();
      run(c, true, 5, (t, f, n) -> true, false, null);
      assertEquals(ThirdPartyCadence.MODE_FRAME, c.mode());
      c.idle(5);
      assertEquals(ThirdPartyCadence.MODE_TICK, c.mode());
      assertEquals(1, c.exits[ThirdPartyCadence.EXIT_IDLE]);

      run(c, true, 5, (t, f, n) -> true, false, null);
      // run restarts ticks at 0 (as after a reset/world swap)
      c.reset();
      run(c, true, 5, (t, f, n) -> true, false, null);
      assertEquals(ThirdPartyCadence.MODE_FRAME, c.mode());
      assertFalse(c.wantsCapture(false, true, 5, 5, false, QUIET));
      assertEquals(ThirdPartyCadence.MODE_TICK, c.mode());
      assertTrue(c.exits[ThirdPartyCadence.EXIT_OFF] >= 1);
   }

   @Test
   void cleanupWaveTunablesDefaults() {
      assertEquals(4.0, Tunables.DEF_HUD_SLOW_REBUILD_MS);
      assertEquals(4_000_000L, Tunables.hudSlowRebuildNs);
      assertEquals(20, Tunables.DEF_HUD_THIRD_PARTY_PROBE_TICKS);
      assertEquals(20, Tunables.DEF_HUD_THIRD_PARTY_QUIET_TICKS);
      assertEquals(0.06, Tunables.DEF_ZOOM_EASE_TIME_CONST_S);
      assertEquals(0.5, Tunables.DEF_ZOOM_SNAP_GAP_S);
      assertEquals(1e-3, Tunables.DEF_ZOOM_CONVERGE_EPS);
      assertEquals(1.25, Tunables.DEF_ZOOM_SCROLL_STEP);
      assertEquals(0.8, 1.0 / Tunables.DEF_ZOOM_SCROLL_STEP, "zoom-out step was the literal 0.8");
      assertEquals(50.0, Tunables.DEF_ZOOM_SCROLL_MAX);
      assertEquals(1 << 21, Tunables.DEF_POV_POOL_VERTICES);
      assertEquals(8, Tunables.DEF_POV_MAX_POOLS);
      assertEquals(60_000L, Tunables.DEF_POV_IDLE_MS);
      assertEquals(2_000L, Tunables.DEF_POV_CROWDED_IDLE_MS);
      assertEquals(1_000L, Tunables.DEF_POV_IDLE_SWEEP_MS);
      assertEquals(64, Tunables.DEF_POV_DECODES_IN_FLIGHT);
      assertEquals(2, Tunables.DEF_POV_DECODE_WORKERS);
      assertEquals(2048, Tunables.DEF_POV_ROOM_ADJACENCY_CAP);
      // settings round-trip: the Tuning sliders store ms / thousandths / K vertices and convert back exactly
      assertEquals(Tunables.DEF_ZOOM_EASE_TIME_CONST_S, Tunables.DEF_ZOOM_EASE_TIME_CONST_S * 1000.0 / 1000.0);
      assertEquals(Tunables.DEF_ZOOM_CONVERGE_EPS, Tunables.DEF_ZOOM_CONVERGE_EPS * 1000.0 / 1000.0);
      assertEquals(Tunables.DEF_POV_POOL_VERTICES, Tunables.DEF_POV_POOL_VERTICES / 1024 * 1024);
      // 8 x 32 MB = 256 MB cap, as before
      assertEquals(256L << 20, (long)Tunables.DEF_POV_MAX_POOLS * Tunables.DEF_POV_POOL_VERTICES * 16);
      assertTrue(HudWaveStats.adaptiveThirdParty);
      assertEquals(HudWaveStats.COUNT, HudWaveStats.NAMES.length);
      // overlay / prof strings format (argument counts) and carry the new values
      assertTrue(Tunables.toJson().contains("\"hudSlowRebuildMs\": 4.000"), Tunables.toJson());
      assertTrue(Tunables.toJson().contains("\"povMaxPools\": 8"));
      assertTrue(Tunables.toJson().contains("\"zoomScrollMax\": 50.0"));
      assertTrue(Tunables.describeHud().contains("slow>4.0ms modHud probe/20t quiet 20t"), Tunables.describeHud());
      assertTrue(Tunables.describeHooks().contains("pov pools 8x2048Kv idle 60s/2s"), Tunables.describeHooks());
   }

   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = ThirdPartyCadenceTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   private static boolean readsTunable(ClassNode c, String method, String field) {
      for (MethodNode m : c.methods) {
         if (method != null && !m.name.equals(method)) {
            continue;
         }
         for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof FieldInsnNode f && f.owner.equals("io/github/aeterna/Tunables") && f.name.equals(field)) {
               return true;
            }
         }
      }
      return false;
   }

   private static boolean hasLdc(ClassNode c, String method, Object value) {
      for (MethodNode m : c.methods) {
         if (!m.name.equals(method)) {
            continue;
         }
         for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof LdcInsnNode l && value.equals(l.cst)) {
               return true;
            }
         }
      }
      return false;
   }

   @Test
   void guessedNumbersAreReadFromTunables() throws Exception {
      ClassNode rhc = node("io/github/aeterna/gui/RetainedHudCache");
      assertTrue(readsTunable(rhc, "captureEngineerLayer", "hudSlowRebuildNs"));
      assertFalse(hasLdc(rhc, "captureEngineerLayer", 4_000_000L), "4 ms slow-rebuild literal is gone");
      assertTrue(readsTunable(rhc, "beginMainHudFrame", "hudThirdPartyQuietTicks") || readsTunable(rhc, null, "hudThirdPartyQuietTicks"));
      assertTrue(readsTunable(rhc, null, "hudThirdPartyProbeTicks"));

      ClassNode zoom = node("com/adm/features/impl/render/ZoomEase");
      assertTrue(readsTunable(zoom, "fov", "zoomEaseTimeConstS"));
      assertTrue(readsTunable(zoom, "fov", "zoomSnapGapS"));
      assertTrue(readsTunable(zoom, "fov", "zoomConvergeEps"));
      assertFalse(hasLdc(zoom, "fov", 0.06), "0.06 literal is gone");

      ClassNode pool = node("com/engineerclient/pov/PiecePool");
      for (FieldNode f : pool.fields) {
         assertFalse(f.name.equals("MAX_POOLS") || f.name.equals("IDLE_MS") || f.name.equals("CROWDED_IDLE_MS") || f.name.equals("IN_FLIGHT")
            || f.name.equals("POOL_VERTICES"), "PiecePool." + f.name + " is a Tunable now");
      }
      assertTrue(readsTunable(pool, null, "povMaxPools"));
      assertTrue(readsTunable(pool, null, "povIdleMs"));
      assertTrue(readsTunable(pool, null, "povCrowdedIdleMs"));
      assertTrue(readsTunable(pool, null, "povDecodesInFlight"));
      assertTrue(readsTunable(pool, null, "povPoolVertices"));
      assertTrue(readsTunable(pool, null, "povIdleSweepMs"));
      assertTrue(readsTunable(pool, null, "povRoomAdjacencyCap"));
      assertTrue(readsTunable(pool, null, "povDecodeWorkers"));
   }
}
