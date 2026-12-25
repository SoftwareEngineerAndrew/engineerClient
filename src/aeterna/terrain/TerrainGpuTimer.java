package io.github.aeterna.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/**
 * Audit P3: GPU time of every terrain layer draw, per draw mode (Sodium's per-region loop, MDI copy, MDI direct) and pass, so the MDI
 * win is measured instead of claimed. Two RenderPass.writeTimestamp calls bracket the layer's commands inside the render pass
 * (Vulkan: vkCmdWriteTimestamp2 at ALL_COMMANDS, so the delta covers the layer's draws). Own query pool (the profiler's
 * GpuTimestampRing keeps one pass-level pair open, which these would nest inside), same rotation rule: SLOTS frames of pairs,
 * harvested non-blocking when a slot comes round again (3 frames later). Render thread only.
 */
public final class TerrainGpuTimer {
   private TerrainGpuTimer() {
   }

   /** = GpuTimestampRing.SLOTS: more frames than RenderPearl keeps in flight, so a slot's queries are done before its reset. */
   public static final int SLOTS = 4;

   private static @Nullable GpuQueryPool pool;
   private static int pairsPerSlot;
   private static double nanosPerTick = 1.0;
   private static boolean failed;
   private static int slot;
   private static final int[] PAIRS_USED = new int[SLOTS];
   private static int[][] pairMode = new int[SLOTS][0];
   private static int[][] pairPass = new int[SLOTS][0];
   private static int openPair = -1;
   private static int openSlot = -1;

   /** Opens a pair before a layer's first command. No-op while timing is inactive or a pair is already open. */
   public static void begin(RenderPass pass, int mode, int passIndex) {
      if (!TerrainDrawStats.gpuTimingActive || openPair >= 0 || !ensurePool()) {
         return;
      }
      int pair = PAIRS_USED[slot];
      if (pair >= pairsPerSlot) {
         TerrainDrawStats.gpuOverflow++;
         return;
      }
      try {
         pass.writeTimestamp(pool, (slot * pairsPerSlot + pair) * 2);
         pairMode[slot][pair] = mode;
         pairPass[slot][pair] = passIndex;
         openPair = pair;
         openSlot = slot;
      } catch (Throwable t) {
         fail("begin", t);
      }
   }

   /** Re-labels the open pair (the gate opened it as Sodium's; the MDI path then drew the layer). */
   public static void relabel(int mode) {
      if (openPair >= 0) {
         pairMode[openSlot][openPair] = mode;
      }
   }

   /** Drops the open pair (nothing was recorded for the layer); its query slot is reused by the next begin. */
   public static void cancel() {
      openPair = -1;
      openSlot = -1;
   }

   /** Closes the open pair after the layer's last command. */
   public static void end(RenderPass pass) {
      if (openPair < 0) {
         return;
      }
      int pair = openPair;
      int s = openSlot;
      openPair = -1;
      openSlot = -1;
      if (pool == null || s != slot) {
         return;
      }
      try {
         pass.writeTimestamp(pool, (s * pairsPerSlot + pair) * 2 + 1);
         PAIRS_USED[s] = pair + 1;
      } catch (Throwable t) {
         fail("end", t);
      }
   }

   /** Once per frame (Sodium's rotate, outside any render pass): advance, harvest the slot coming round (3 frames old). */
   public static void rotate() {
      openPair = -1;
      openSlot = -1;
      if (pool == null) {
         return;
      }
      if (pairsPerSlot != Math.max(1, Tunables.terrainGpuTimerPairs)) {
         close("pairsChanged");
         return;
      }
      slot = (slot + 1) % SLOTS;
      int pairs = PAIRS_USED[slot];
      PAIRS_USED[slot] = 0;
      if (pairs == 0) {
         return;
      }
      try {
         OptionalLong[] v = pool.getValues(slot * pairsPerSlot * 2, pairs * 2);
         accumulate(v, pairMode[slot], pairPass[slot], pairs, nanosPerTick, TerrainDrawStats.gpuNs, TerrainDrawStats.gpuSamples);
      } catch (Throwable t) {
         TerrainDrawStats.gpuDropped += pairs;
      }
   }

   /** Pure (pinned headless): adds each finished pair's delta to ns[mode][pass] / samples[mode][pass]; returns pairs dropped. */
   public static int accumulate(OptionalLong[] v, int[] modes, int[] passes, int pairs, double nanosPerTick, long[][] ns, long[][] samples) {
      int dropped = 0;
      for (int i = 0; i < pairs; i++) {
         OptionalLong a = v[i * 2];
         OptionalLong b = v[i * 2 + 1];
         if (a == null || b == null || a.isEmpty() || b.isEmpty() || b.getAsLong() < a.getAsLong()) {
            dropped++;
            continue;
         }
         ns[modes[i]][passes[i]] += Math.round((b.getAsLong() - a.getAsLong()) * nanosPerTick);
         samples[modes[i]][passes[i]]++;
      }
      TerrainDrawStats.gpuDropped += dropped;
      return dropped;
   }

   private static boolean ensurePool() {
      if (pool != null) {
         return true;
      }
      if (failed) {
         return false;
      }
      try {
         GpuDevice device = RenderSystem.getDevice();
         float period = device.getDeviceInfo().timestampPeriod();
         if (!(period > 0.0f) || Float.isInfinite(period)) {
            failed = true;
            TerrainDrawStats.gpuStatus = "unavailable (timestampPeriod " + period + ")";
            Aeterna.LOG.warn("[TerrainDraw][Gpu] kind=unavailable timestampPeriod={}", period);
            return false;
         }
         pairsPerSlot = Math.max(1, Tunables.terrainGpuTimerPairs);
         pool = device.createTimestampQueryPool(SLOTS * pairsPerSlot * 2);
         nanosPerTick = period;
         pairMode = new int[SLOTS][pairsPerSlot];
         pairPass = new int[SLOTS][pairsPerSlot];
         java.util.Arrays.fill(PAIRS_USED, 0);
         slot = 0;
         TerrainDrawStats.gpuPoolCreates++;
         TerrainDrawStats.gpuStatus = "ok (" + SLOTS + " slots x " + pairsPerSlot + " pairs, " + period + " ns/tick)";
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[TerrainDraw][Gpu] kind=poolCreated slots={} pairs={} nsPerTick={}", SLOTS, pairsPerSlot, period);
         }
         return true;
      } catch (Throwable t) {
         fail("create", t);
         return false;
      }
   }

   private static void fail(String where, Throwable t) {
      failed = true;
      TerrainDrawStats.gpuStatus = "failed at " + where + ": " + t;
      Aeterna.LOG.error("[TerrainDraw][Gpu] kind=failed where={} -> GPU timing off until Terrain Draw is toggled", where, t);
      close("failed");
      failed = true;
   }

   /** Frees the pool (disconnect, switch change, Tunables change). */
   public static void close(String why) {
      openPair = -1;
      openSlot = -1;
      GpuQueryPool p = pool;
      pool = null;
      java.util.Arrays.fill(PAIRS_USED, 0);
      if (p != null) {
         try {
            p.close();
         } catch (Throwable ignored) {
         }
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[TerrainDraw][Gpu] kind=poolClosed why={}", why);
         }
      }
   }

   /** Module switch changed: allow a retry after a failure. */
   public static void reset() {
      failed = false;
   }
}
