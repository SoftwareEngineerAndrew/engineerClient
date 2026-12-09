package io.github.aeterna;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

// Counters for live entity states (cached state object re-extracted in place every frame) and their appearance cache.
// Cumulative totals feed /aeterna prof; window() snapshots feed the Entity States HUD.
public final class LiveStateStats {
   public static final int FB_DISABLED = 0;
   public static final int FB_PICK = 1;
   public static final int FB_CAMERA = 2;
   public static final int FB_RENDERER = 3;
   public static final int FB_CAN_CACHE = 4;
   public static final String[] FB_NAMES = {"disabled", "crosshairPick", "cameraEntity", "rendererOrSkin", "canCache"};

   public static long frames;
   public static long refreshes;
   public static long refreshNs;
   public static long refreshAllocBytes;
   public static long maxRefreshNs;
   public static long equipHits;
   public static long equipMisses;
   public static long itemHits;
   public static long itemMisses;
   public static long itemDynamic;
   public static long lightHits;
   public static long lightMisses;
   public static long nameHits;
   public static long nameMisses;
   public static final long[] fallbacks = new long[FB_NAMES.length];
   // Project J pose-only refresh
   public static long allocSamples;
   private static int allocSampleCounter;
   public static long canCacheMemoHits;
   public static long canCacheMemoMisses;
   public static long canCacheMemoMismatches;
   public static long poseShadowChecks;
   public static long poseShadowMismatches;
   // "type.fieldPath" -> times a pose shadow found it different from a fresh vanilla extract (measured per-frame field set)
   public static final java.util.Map<String, long[]> POSE_SHADOW_FIELDS = new java.util.TreeMap<>();

   // Last HUD window (deltas between two window() calls).
   public static double winRefreshesPerFrame;
   public static double winUsPerRefresh;
   public static double winBytesPerRefresh;
   public static double winMaxUs;
   public static int winEquipPct = -1;
   public static int winItemPct = -1;
   public static int winLightPct = -1;
   public static int winNamePct = -1;
   public static long winItemDynamic;
   public static long winFallbacks;
   private static long winMaxNs;
   private static final long[] prev = new long[16];

   private static final com.sun.management.@Nullable ThreadMXBean THREADS = threads();

   private LiveStateStats() {
   }

   private static com.sun.management.@Nullable ThreadMXBean threads() {
      try {
         if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()) {
            if (!bean.isThreadAllocatedMemoryEnabled()) {
               bean.setThreadAllocatedMemoryEnabled(true);
            }
            return bean;
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("[Aeterna][LiveState] thread allocation counter unavailable: {}", t.toString());
      }
      return null;
   }

   public static long allocBytes() {
      com.sun.management.ThreadMXBean bean = THREADS;
      return bean == null ? 0L : bean.getCurrentThreadAllocatedBytes();
   }

   // true on 1 of Tunables.liveAllocSampleEvery refreshes: the JNI allocation probe is taken only then
   static boolean allocSampleDue() {
      int every = Math.max(1, Tunables.liveAllocSampleEvery);
      if (++allocSampleCounter >= every) {
         allocSampleCounter = 0;
         return true;
      }
      return false;
   }

   static void notePoseShadowField(String key) {
      long[] c = POSE_SHADOW_FIELDS.get(key);
      if (c == null) {
         c = new long[1];
         POSE_SHADOW_FIELDS.put(key, c);
      }
      c[0]++;
   }

   public static String poseShadowFieldsJson() {
      StringBuilder sb = new StringBuilder("{");
      for (java.util.Map.Entry<String, long[]> e : POSE_SHADOW_FIELDS.entrySet()) {
         if (sb.length() > 1) {
            sb.append(", ");
         }
         sb.append('"').append(e.getKey().replace("\\", "\\\\").replace("\"", "\\\"")).append("\": ").append(e.getValue()[0]);
      }
      return sb.append('}').toString();
   }

   // bytes < 0 = not sampled; a sample stands for Tunables.liveAllocSampleEvery refreshes (estimate)
   static void noteRefresh(long ns, long bytes) {
      refreshes++;
      refreshNs += ns;
      if (bytes >= 0L) {
         allocSamples++;
         refreshAllocBytes += bytes * Math.max(1, Tunables.liveAllocSampleEvery);
      }
      if (ns > maxRefreshNs) {
         maxRefreshNs = ns;
      }
      if (ns > winMaxNs) {
         winMaxNs = ns;
      }
   }

   static void fallback(int reason) {
      fallbacks[reason]++;
   }

   private static long delta(int slot, long now) {
      long d = now - prev[slot];
      prev[slot] = now;
      return d;
   }

   private static int pct(long hits, long misses) {
      long total = hits + misses;
      return total == 0L ? -1 : (int)(100L * hits / total);
   }

   // Called at most a few times a second by the HUD; computes the window since the previous call.
   public static void window() {
      long f = delta(0, frames);
      long r = delta(1, refreshes);
      long ns = delta(2, refreshNs);
      long bytes = delta(3, refreshAllocBytes);
      long eh = delta(4, equipHits);
      long em = delta(5, equipMisses);
      long ih = delta(6, itemHits);
      long im = delta(7, itemMisses);
      long lh = delta(8, lightHits);
      long lm = delta(9, lightMisses);
      long nh = delta(10, nameHits);
      long nm = delta(11, nameMisses);
      winItemDynamic = delta(12, itemDynamic);
      long fb = 0L;
      for (long v : fallbacks) {
         fb += v;
      }
      winFallbacks = delta(13, fb);
      winRefreshesPerFrame = f == 0L ? 0.0 : (double)r / f;
      winUsPerRefresh = r == 0L ? 0.0 : ns / 1000.0 / r;
      winBytesPerRefresh = r == 0L ? 0.0 : (double)bytes / r;
      winMaxUs = winMaxNs / 1000.0;
      winMaxNs = 0L;
      winEquipPct = pct(eh, em);
      winItemPct = pct(ih, im);
      winLightPct = pct(lh, lm);
      winNamePct = pct(nh, nm);
   }

   public static String toJson(long[] start) {
      long[] now = snapshot();
      StringBuilder sb = new StringBuilder(512);
      sb.append(String.format(Locale.ROOT,
         "{\"frames\": %d, \"refreshes\": %d, \"refreshAvgUs\": %.3f, \"refreshMaxUs\": %.1f, \"allocBytesPerRefresh\": %.1f, "
            + "\"equip\": {\"hits\": %d, \"misses\": %d}, \"itemModel\": {\"hits\": %d, \"misses\": %d, \"dynamicModels\": %d}, "
            + "\"light\": {\"hits\": %d, \"misses\": %d}, \"nameTag\": {\"hits\": %d, \"misses\": %d}, "
            + "\"poseOnly\": {\"on\": %s, \"shadow\": %s, \"canCacheMemoHits\": %d, \"canCacheMemoMisses\": %d, \"canCacheMemoMismatches\": %d, "
            + "\"shadowChecks\": %d, \"shadowMismatches\": %d, \"allocSamples\": %d, \"allocSampleEvery\": %d, \"promoted\": \"%s\", \"shadowFields\": %s}, "
            + "\"config\": {\"reuseEntityStates\": %s, \"appearanceCache\": %s, \"recheckTicks\": %d}, \"fallbacks\": {",
         now[0] - start[0], now[1] - start[1],
         now[1] == start[1] ? 0.0 : (now[2] - start[2]) / 1000.0 / (now[1] - start[1]),
         maxRefreshNs / 1000.0,
         now[1] == start[1] ? 0.0 : (double)(now[3] - start[3]) / (now[1] - start[1]),
         now[4] - start[4], now[5] - start[5], now[6] - start[6], now[7] - start[7], now[12] - start[12],
         now[8] - start[8], now[9] - start[9], now[10] - start[10], now[11] - start[11],
         RenderStateCache.poseOnlyRefresh, RenderStateCache.poseShadow, canCacheMemoHits, canCacheMemoMisses, canCacheMemoMismatches,
         poseShadowChecks, poseShadowMismatches, allocSamples, Tunables.liveAllocSampleEvery, RenderStateCache.promotedSummary(), poseShadowFieldsJson(),
         Aeterna.reuseEntityStates, Aeterna.entityAppearanceCache, Aeterna.entityStateRecheckTicks
      ));
      for (int i = 0; i < FB_NAMES.length; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(FB_NAMES[i]).append("\": ").append(now[13 + i] - start[13 + i]);
      }
      return sb.append("}}").toString();
   }

   public static long[] snapshot() {
      long[] s = new long[13 + FB_NAMES.length];
      s[0] = frames;
      s[1] = refreshes;
      s[2] = refreshNs;
      s[3] = refreshAllocBytes;
      s[4] = equipHits;
      s[5] = equipMisses;
      s[6] = itemHits;
      s[7] = itemMisses;
      s[8] = lightHits;
      s[9] = lightMisses;
      s[10] = nameHits;
      s[11] = nameMisses;
      s[12] = itemDynamic;
      System.arraycopy(fallbacks, 0, s, 13, FB_NAMES.length);
      return s;
   }

   public static void reset() {
      frames = refreshes = refreshNs = refreshAllocBytes = maxRefreshNs = 0L;
      equipHits = equipMisses = itemHits = itemMisses = itemDynamic = 0L;
      lightHits = lightMisses = nameHits = nameMisses = 0L;
      allocSamples = canCacheMemoHits = canCacheMemoMisses = canCacheMemoMismatches = poseShadowChecks = poseShadowMismatches = 0L;
      POSE_SHADOW_FIELDS.clear();
      java.util.Arrays.fill(fallbacks, 0L);
      java.util.Arrays.fill(prev, 0L);
      winMaxNs = 0L;
   }
}
