package io.github.aeterna;

import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import org.jspecify.annotations.Nullable;

// Detects monitor refresh rate; staggers per-entity animation/billboard updates -> no redundant rebuilds at high FPS, no sync spikes.
public final class RefreshRatePacer {
   private static final float DEFAULT_HZ = 60.0F;
   private static final float MIN_HZ = 30.0F;
   private static final float MAX_HZ = 1000.0F;
   private static final long REFRESH_CHECK_INTERVAL_NS = 2_000_000_000L;

   private static float detectedHz = DEFAULT_HZ;
   private static long intervalNs = (long)(1_000_000_000.0 / DEFAULT_HZ);
   private static long frameNowNs = System.nanoTime();
   private static long lastCheckNs;

   private RefreshRatePacer() {
   }

   public static void beginFrame(@Nullable Window window) {
      long now = System.nanoTime();
      frameNowNs = now;
      if (window != null && (lastCheckNs == 0L || now - lastCheckNs >= REFRESH_CHECK_INTERVAL_NS)) {
         lastCheckNs = now;
         updateRefreshRate(detectMonitorRefreshHz(window));
      }
   }

   public static float detectedHz() {
      return detectedHz;
   }

   public static long frameNowNs() {
      return frameNowNs;
   }

   public static long intervalNs() {
      return intervalNs;
   }

   public static boolean shouldUpdate(long lastUpdateNs) {
      return !Aeterna.refreshRateCap || shouldUpdate(lastUpdateNs, frameNowNs, intervalNs);
   }

   public static long nextTimestamp(int entityId, long lastUpdateNs) {
      return nextStaggeredTimestamp(entityId, lastUpdateNs, frameNowNs, intervalNs);
   }

   public static boolean shouldUpdate(long lastUpdateNs, long nowNs, long intervalNs) {
      return lastUpdateNs == 0L || nowNs - lastUpdateNs >= intervalNs;
   }

   public static long nextStaggeredTimestamp(int entityId, long lastUpdateNs, long nowNs, long intervalNs) {
      if (intervalNs <= 0L) {
         return nowNs;
      }
      if (lastUpdateNs == 0L) {
         // Deterministic per-entity phase: entities spawned together don't all rebuild same frame.
         long bucket = (entityId * 0x9E3779B9L) & 0xFFL;
         long offset = (bucket * intervalNs) >>> 8;
         return nowNs - offset;
      }
      long next = lastUpdateNs + intervalNs;
      return (nowNs - next) >= intervalNs ? nowNs : next;
   }

   static void updateRefreshRate(float hz) {
      float clamped = Math.max(MIN_HZ, Math.min(MAX_HZ, hz));
      detectedHz = clamped;
      intervalNs = (long)(1_000_000_000.0 / clamped);
   }

   private static float detectMonitorRefreshHz(Window window) {
      try {
         Monitor monitor = window.findBestMonitor();
         if (monitor != null) {
            VideoMode mode = monitor.currentMode();
            if (mode != null && mode.getRefreshRate() > 0.0F) {
               return mode.getRefreshRate();
            }
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to query monitor refresh rate; using {} Hz", detectedHz, t);
      }
      return detectedHz;
   }
}
