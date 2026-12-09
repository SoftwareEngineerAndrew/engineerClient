package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.gpu.SodiumStagingPool;
import io.github.aeterna.gpu.StagedBufferWarmPool;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class WaveCRegressionTest {
   private static GpuBuffer fakeBuffer(long size, AtomicBoolean closedOut) {
      return (GpuBuffer)Proxy.newProxyInstance(
         GpuBuffer.class.getClassLoader(),
         new Class<?>[] {GpuBuffer.class},
         (proxy, method, args) -> switch (method.getName()) {
            case "size" -> size;
            case "isClosed" -> closedOut.get();
            case "close" -> {
               closedOut.set(true);
               yield null;
            }
            default -> null;
         }
      );
   }

   // legacy mode only (HUD wave: peak-demand retention is the default; pinned in test/aeterna/gui/HudWaveCTest)
   @Test
   void stagedBufferWarmPoolRetainsPastSixtyFramesAndRespectsWallClockTtlAndCaps() {
      boolean saved = io.github.aeterna.gui.HudWaveStats.warmPoolPeak;
      io.github.aeterna.gui.HudWaveStats.warmPoolPeak = false;
      try {
         legacyWarmPool();
      } finally {
         io.github.aeterna.gui.HudWaveStats.warmPoolPeak = saved;
      }
   }

   private static void legacyWarmPool() {
      StagedBufferWarmPool pool = new StagedBufferWarmPool();
      long t0 = 1_000_000_000L;

      AtomicBoolean c256 = new AtomicBoolean();
      AtomicBoolean c512 = new AtomicBoolean();
      GpuBuffer b256 = fakeBuffer(262_144L, c256);
      GpuBuffer b512 = fakeBuffer(524_288L, c512);

      pool.offer(b256, t0);
      pool.offer(b512, t0);
      assertEquals(2, pool.count());

      // Surviving well past Polydium's 60-frame eviction window (~5s < 10s TTL) keeps both alive.
      for (int i = 0; i < 200; i++) {
         pool.evictExpired(t0 + 5_000_000_000L);
      }
      assertFalse(c256.get());
      assertFalse(c512.get());
      assertSame(b256, pool.acquireBestFit(262_144, 262_144 * 4));
      assertEquals(1, pool.count());

      // Idle past 10s TTL evicts and closes remaining buffer.
      pool.evictExpired(t0 + StagedBufferWarmPool.IDLE_TTL_NS);
      assertTrue(c512.get());
      assertEquals(0, pool.count());
      assertEquals(0L, pool.totalBytes());

      // Byte cap (16 MiB) evicts oldest FIFO entries when exceeded.
      AtomicBoolean c4a = new AtomicBoolean();
      AtomicBoolean c4b = new AtomicBoolean();
      AtomicBoolean c4c = new AtomicBoolean();
      AtomicBoolean c4d = new AtomicBoolean();
      AtomicBoolean c4e = new AtomicBoolean();
      long fourMiB = 4L * 1024L * 1024L;
      pool.offer(fakeBuffer(fourMiB, c4a), t0);
      pool.offer(fakeBuffer(fourMiB, c4b), t0);
      pool.offer(fakeBuffer(fourMiB, c4c), t0);
      pool.offer(fakeBuffer(fourMiB, c4d), t0);
      assertFalse(c4a.get());
      pool.offer(fakeBuffer(fourMiB, c4e), t0);
      assertTrue(c4a.get());
      assertFalse(c4e.get());

      pool.closeAll();
      assertTrue(c4b.get() && c4c.get() && c4d.get() && c4e.get());
   }

   @Test
   void sodiumStagingPoolReusesMatchingSizeAndClosesMismatches() {
      SodiumStagingPool.closeAll();

      AtomicBoolean c32a = new AtomicBoolean();
      GpuBuffer b32 = fakeBuffer(32_000_000L, c32a);
      assertTrue(SodiumStagingPool.tryReleasePooled(b32));
      assertFalse(c32a.get());

      GpuBuffer acquired = SodiumStagingPool.tryAcquirePooled(32_000_000L);
      assertNotNull(acquired);
      assertSame(b32, acquired);
      assertNull(SodiumStagingPool.tryAcquirePooled(32_000_000L));

      AtomicBoolean c32b = new AtomicBoolean();
      GpuBuffer b32b = fakeBuffer(32_000_000L, c32b);
      assertTrue(SodiumStagingPool.tryReleasePooled(b32b));
      // Requesting a different size discards and closes the mismatched cached buffer.
      assertNull(SodiumStagingPool.tryAcquirePooled(64_000_000L));
      assertTrue(c32b.get());

      SodiumStagingPool.closeAll();
   }

   @Test
   void textLayoutAndHologramSettleUseWallClockWindows() {
      long t0 = 10_000_000_000L;
      // Same generation within 5s TTL stays cached across arbitrary frame counts.
      assertFalse(TextLayoutCache.isSlotExpired(1, 1, t0, t0 + 4_999_999_999L, io.github.aeterna.Tunables.textIdleTtlNs));
      assertTrue(TextLayoutCache.isSlotExpired(1, 1, t0, t0 + io.github.aeterna.Tunables.textIdleTtlNs, io.github.aeterna.Tunables.textIdleTtlNs));
      assertTrue(TextLayoutCache.isSlotExpired(1, 2, t0, t0 + 1_000L, io.github.aeterna.Tunables.textIdleTtlNs));

      // NameTagReplay requires 250ms settle window before promoting to GPU slabs.
      assertFalse(NameTagReplay.isSettledForGpu(0L, t0 + 1_000_000_000L));
      assertFalse(NameTagReplay.isSettledForGpu(t0, t0 + 100_000_000L));
      assertTrue(NameTagReplay.isSettledForGpu(t0, t0 + io.github.aeterna.Tunables.nametagGpuSettleNs));
   }
}
