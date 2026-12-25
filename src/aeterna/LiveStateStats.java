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
   // refreshes whose cost was measured (only while the profiler runs or the Entity States HUD is shown: LiveStateStats.timed)
   public static long timedRefreshes;
   public static volatile boolean hudTimed;
   public static boolean timed;
   public static long refreshNs;
   public static long refreshAllocBytes;
   public static long maxRefreshNs;
   public static long itemHits;
   public static long itemMisses;
   public static long itemDynamic;
   public static long lightHits;
   public static long lightMisses;
   public static long nameHits;
   public static long nameMisses;
   // name refreshes caused by EngineerClient's own inputs alone (a claim, a setting): the staleness replay audit A1 closed
   public static long nameEcRefreshes;
   public static final long[] fallbacks = new long[FB_NAMES.length];
   // Project J pose-only refresh
   public static long allocSamples;
   private static int allocSampleCounter;
   public static long canCacheMemoHits;
   public static long canCacheMemoMisses;
   public static long canCacheMemoMismatches;
   // replay gate (RenderStateCache.replayGate): per live refresh, was the extracted state equal to last frame's
   public static long replaySame;
   public static long replayChanged;
   // changed, and ageInTicks was the only differing field: what a proof that the renderer ignores ageInTicks would unlock
   public static long replayAgeChanged;
   public static long replayUnkeyable;
   // submit replayable while the full state differed (age / walk / wiggle only, SubmitProfile); profiles refused (full key)
   public static long replaySubmitSame;
   public static long profileRefused;
   public static long replayOff;
   // live refreshes of a class ReplayRoute sent to vanilla (no compare)
   public static long replayRouted;
   public static long replayGateNs;
   public static long replayShadowFrames;
   public static long replayShadowMismatches;
   // second extract of one entity in one frame (sleeping first-person local player): served vanilla's fresh state
   public static long secondExtracts;
   // live armor stands that came to rest and were handed to the hologram path
   public static long hologramHandoffs;
   public static long poseShadowChecks;
   public static long poseShadowMismatches;
   // "type.fieldPath" -> times a pose shadow found it different from a fresh vanilla extract (measured per-frame field set)
   public static final java.util.Map<String, long[]> POSE_SHADOW_FIELDS = new java.util.TreeMap<>();
   // verifier lightCoords mismatches per cause (RenderStateCache.LV_NAMES; only while /aeterna verify is on)
   public static final long[] LIGHT_VERIFY = new long[RenderStateCache.LV_NAMES.length];

   // Last HUD window (deltas between two window() calls).
   public static double winRefreshesPerFrame;
   public static double winUsPerRefresh;
   public static double winBytesPerRefresh;
   public static double winMaxUs;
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
      timedRefreshes++;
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

   static void noteReplayGate(long ns) {
      replayGateNs += ns;
   }

   /** Replay gate line for the Entity States HUD / prof (cumulative). */
   public static String replayLine() {
      long n = replaySame + replaySubmitSame + replayChanged + replayAgeChanged;
      return String.format(Locale.ROOT,
         "Replay gate %s/%s: same %d submit %d changed %d age %d unkeyable %d off %d routed %d refused %d | replayed %d | %.2fus/check | shadow %d mism %d | 2nd %d holo %d",
         RenderStateCache.replayUnchanged ? "on" : "OFF", RenderStateCache.submitStaticKey ? "on" : "OFF", replaySame, replaySubmitSame, replayChanged,
         replayAgeChanged, replayUnkeyable, replayOff, replayRouted, profileRefused, SubmitReplay.replayed, n == 0L ? 0.0 : replayGateNs / 1000.0 / n,
         replayShadowFrames, replayShadowMismatches, secondExtracts, hologramHandoffs);
   }

   public static String replayJson() {
      long n = replaySame + replaySubmitSame + replayChanged + replayAgeChanged;
      return String.format(Locale.ROOT,
         "{\"on\": %s, \"submitKey\": %s, \"shadow\": %s, \"same\": %d, \"submitSame\": %d, \"refused\": %d, \"replayed\": %d, \"changed\": %d, \"ageChanged\": %d, \"unkeyable\": %d, \"off\": %d, \"routed\": %d, \"checkAvgUs\": %.3f, "
            + "\"shadowFrames\": %d, \"shadowMismatches\": %d, \"secondExtracts\": %d, \"hologramHandoffs\": %d}",
         RenderStateCache.replayUnchanged, RenderStateCache.submitStaticKey, RenderStateCache.replayShadow, replaySame, replaySubmitSame, profileRefused,
         SubmitReplay.replayed, replayChanged, replayAgeChanged, replayUnkeyable, replayOff, replayRouted,
         n == 0L ? 0.0 : replayGateNs / 1000.0 / n, replayShadowFrames, replayShadowMismatches, secondExtracts, hologramHandoffs);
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
      long tr = delta(14, timedRefreshes);
      long ns = delta(2, refreshNs);
      long bytes = delta(3, refreshAllocBytes);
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
      winUsPerRefresh = tr == 0L ? 0.0 : ns / 1000.0 / tr;
      winBytesPerRefresh = tr == 0L ? 0.0 : (double)bytes / tr;
      winMaxUs = winMaxNs / 1000.0;
      winMaxNs = 0L;
      winItemPct = pct(ih, im);
      winLightPct = pct(lh, lm);
      winNamePct = pct(nh, nm);
   }

   public static String toJson(long[] start) {
      long[] now = snapshot();
      StringBuilder sb = new StringBuilder(512);
      sb.append(String.format(Locale.ROOT,
         "{\"frames\": %d, \"refreshes\": %d, \"refreshAvgUs\": %.3f, \"refreshMaxUs\": %.1f, \"allocBytesPerRefresh\": %.1f, "
            + "\"itemModel\": {\"hits\": %d, \"misses\": %d, \"dynamicModels\": %d}, \"equipCopies\": {\"hitsTotal\": %d, \"missesTotal\": %d}, "
            + "\"light\": {\"hits\": %d, \"misses\": %d}, \"nameTag\": {\"hits\": %d, \"misses\": %d, \"ecInputRefreshes\": %d, \"ecInputChanges\": %d}, "
            + "\"poseOnly\": {\"on\": %s, \"shadow\": %s, \"canCacheMemoHits\": %d, \"canCacheMemoMisses\": %d, \"canCacheMemoMismatches\": %d, "
            + "\"shadowChecks\": %d, \"shadowMismatches\": %d, \"allocSamples\": %d, \"allocSampleEvery\": %d, \"promoted\": \"%s\", \"shadowFields\": %s}, "
            + "\"config\": {\"reuseEntityStates\": %s, \"appearanceCache\": %s, \"recheckTicks\": %d}, \"replayGate\": %s, \"fallbacks\": {",
         now[0] - start[0], now[1] - start[1],
         now[1] == start[1] ? 0.0 : (now[2] - start[2]) / 1000.0 / (now[1] - start[1]),
         maxRefreshNs / 1000.0,
         now[1] == start[1] ? 0.0 : (double)(now[3] - start[3]) / (now[1] - start[1]),
         now[6] - start[6], now[7] - start[7], now[12] - start[12], EquipmentCopies.hits, EquipmentCopies.misses,
         now[8] - start[8], now[9] - start[9], now[10] - start[10], now[11] - start[11], nameEcRefreshes, RenderStateCache.ecTagInputChanges,
         RenderStateCache.poseOnlyRefresh, RenderStateCache.poseShadow, canCacheMemoHits, canCacheMemoMisses, canCacheMemoMismatches,
         poseShadowChecks, poseShadowMismatches, allocSamples, Tunables.liveAllocSampleEvery, RenderStateCache.promotedSummary(), poseShadowFieldsJson(),
         Aeterna.reuseEntityStates, Aeterna.entityAppearanceCache, Aeterna.entityStateRecheckTicks, replayJson()
      ));
      for (int i = 0; i < FB_NAMES.length; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(FB_NAMES[i]).append("\": ").append(now[13 + i] - start[13 + i]);
      }
      sb.append("}, \"lightVerify\": {\"unkeyableProbeClasses\": ").append(LightProbeKey.unkeyableProbeClasses)
         .append(", \"unkeyableRendererClasses\": ").append(LightProbeKey.unkeyableRendererClasses);
      for (int i = 0; i < LIGHT_VERIFY.length; i++) {
         sb.append(", \"").append(RenderStateCache.LV_NAMES[i]).append("\": ").append(LIGHT_VERIFY[i]);
      }
      return sb.append("}}").toString();
   }

   public static long[] snapshot() {
      long[] s = new long[13 + FB_NAMES.length];
      s[0] = frames;
      s[1] = refreshes;
      s[2] = refreshNs;
      s[3] = refreshAllocBytes;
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
      frames = refreshes = timedRefreshes = refreshNs = refreshAllocBytes = maxRefreshNs = 0L;
      itemHits = itemMisses = itemDynamic = 0L;
      lightHits = lightMisses = nameHits = nameMisses = 0L;
      allocSamples = canCacheMemoHits = canCacheMemoMisses = canCacheMemoMismatches = poseShadowChecks = poseShadowMismatches = 0L;
      POSE_SHADOW_FIELDS.clear();
      java.util.Arrays.fill(LIGHT_VERIFY, 0L);
      java.util.Arrays.fill(fallbacks, 0L);
      java.util.Arrays.fill(prev, 0L);
      winMaxNs = 0L;
   }
}
