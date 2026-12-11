package io.github.aeterna;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import org.jspecify.annotations.Nullable;

// Mob Smoothness:
// - Smooth (0): vanilla stepped interpolation
// - Server Rate (1): steps tuned per type from MobPacketIntervals
// - Render Time (2): continuous wall-clock interpolation toward each packet target from arrival, eliminating dead tick phase
public final class MobInterpolation {
   public static final int MODE_VANILLA = 0;
   public static final int MODE_SERVER_RATE = 1;
   public static final int MODE_RENDER_TIME = 2;
   // vanilla ClientPacketListener.handleRotateMob: entity.lerpHeadTo(yHeadRot, 3)
   public static final int VANILLA_HEAD_STEPS = 3;

   public static volatile int mode = MODE_VANILLA;

   public static long handlersCreated;
   public static long handlersRetargeted;
   public static long headLerps;
   public static long headLerpsRetargeted;
   public static long applyPasses;
   public static long applyHandlersChanged;

   // Render-Time metrics & "first frame drawn within epsilon of target" across ALL modes
   public static long rtRetargets;
   // drawn states placed on the glide (was: per-frame writes into the entity, which broke walk animation and at-rest checks)
   public static long rtFramesSynced;
   // Render Time glide sample (main thread): written by Handler.aeterna$rtPeek, read right after
   public static double sampleX;
   public static double sampleY;
   public static double sampleZ;
   public static long rtAdaptiveHits;

   // Render Time diagnosis (owner, cp21: "still updates entity locations at 20 Hz"). What each drawn entity-frame of an eligible mob
   // got, set by Handler.aeterna$rtPeek: GLIDE = moving on the glide; PARKED = glide reached its target, waiting for the next packet;
   // IDLE = no glide (standing, or the tick ended it); SNAPPED = teleported off the glide; INELIGIBLE = not a Render Time entity.
   public static final int PEEK_GLIDE = 0, PEEK_PARKED = 1, PEEK_IDLE = 2, PEEK_SNAPPED = 3, PEEK_INELIGIBLE = 4;
   public static final String[] PEEK_NAMES = {"glide", "parked", "idle", "snapped", "ineligible"};
   public static int peekResult;
   public static final long[] rtFrames = new long[5];
   // packet arrival minus the previous glide's planned end, in power-of-two ms bins (bin i = [2^(i-1), 2^i) ms, bin 0 = < 1 ms,
   // last = >= 256 ms incl. a mob that stood still and moved again). late = it stood at its target that long, early = glide cut short.
   public static final int LATE_BINS = 10;
   public static final long[] rtLateBins = new long[LATE_BINS];
   public static final long[] rtEarlyBins = new long[LATE_BINS];
   public static long rtLateSumNs, rtEarlySumNs, rtLateMaxNs;

   public static void recordGlideRestart(long lateNs) {
      if (lateNs >= 0L) {
         rtLateBins[lateBin(lateNs)]++;
         if (lateNs < (256L << 20)) {
            rtLateSumNs += lateNs;
         }
         rtLateMaxNs = Math.max(rtLateMaxNs, lateNs);
      } else {
         rtEarlyBins[lateBin(-lateNs)]++;
         rtEarlySumNs -= lateNs;
      }
   }

   static int lateBin(long ns) {
      long ms = ns / 1_000_000L;
      return ms <= 0L ? 0 : Math.min(LATE_BINS - 1, 64 - Long.numberOfLeadingZeros(ms));
   }

   private static long sum(long[] a) {
      long s = 0L;
      for (long v : a) {
         s += v;
      }
      return s;
   }

   /** Overlay line: where Render Time mobs spend their frames, and how packets land against the glide end. */
   public static String renderTimeLine() {
      long f = Math.max(1L, rtFrames[PEEK_GLIDE] + rtFrames[PEEK_PARKED] + rtFrames[PEEK_IDLE] + rtFrames[PEEK_SNAPPED]);
      long late = sum(rtLateBins), early = sum(rtEarlyBins);
      long lateCounted = late - rtLateBins[LATE_BINS - 1];
      return String.format(Locale.ROOT, "RT frames glide %.0f%% parked %.0f%% idle %.0f%% snap %.0f%% | pkt late %d (avg %.1fms, max %.0f) early %d (avg %.1fms)",
         100.0 * rtFrames[PEEK_GLIDE] / f, 100.0 * rtFrames[PEEK_PARKED] / f, 100.0 * rtFrames[PEEK_IDLE] / f, 100.0 * rtFrames[PEEK_SNAPPED] / f,
         late, lateCounted == 0L ? 0.0 : rtLateSumNs / 1e6 / lateCounted, rtLateMaxNs / 1e6, early, early == 0L ? 0.0 : rtEarlySumNs / 1e6 / early);
   }

   // prof section renderTime (ProfSections.registerCounters: this session + since launch). Bins: late/early arrival vs glide end.
   public static final String[] RT_COUNTERS = {"retargets", "framesSynced", "adaptiveHits", "frameGlide", "frameParked", "frameIdle",
      "frameSnapped", "frameIneligible", "late<1ms", "late1-2", "late2-4", "late4-8", "late8-16", "late16-32", "late32-64", "late64-128",
      "late128-256", "late>=256", "early<1ms", "early1-2", "early2-4", "early4-8", "early8-16", "early16-32", "early32-64", "early64-128",
      "early128-256", "early>=256", "lateSumUs", "earlySumUs"};

   public static long[] rtCounters() {
      long[] v = new long[RT_COUNTERS.length];
      v[0] = rtRetargets;
      v[1] = rtFramesSynced;
      v[2] = rtAdaptiveHits;
      System.arraycopy(rtFrames, 0, v, 3, 5);
      System.arraycopy(rtLateBins, 0, v, 8, LATE_BINS);
      System.arraycopy(rtEarlyBins, 0, v, 8 + LATE_BINS, LATE_BINS);
      v[8 + 2 * LATE_BINS] = rtLateSumNs / 1000L;
      v[9 + 2 * LATE_BINS] = rtEarlySumNs / 1000L;
      return v;
   }

   public static String rtExtraJson() {
      return String.format(Locale.ROOT, "\"mode\": \"%s\", \"lateMaxMsSinceLaunch\": %.3f", modeName(mode), rtLateMaxNs / 1e6);
   }
   public static long arrivalSamples;
   public static long arrivalTotalNs;
   public static long arrivalMaxNs;

   // type -> {vanillaPos, pos, head}
   private static final Map<EntityType<?>, int[]> RESOLVED = new IdentityHashMap<>();
   private static long appliedKey = Long.MIN_VALUE;

   public interface Handler {
      int aeterna$vanillaSteps();

      int aeterna$steps();

      void aeterna$setSteps(int steps);

      boolean aeterna$rtPeek(long nowNs);

      void aeterna$rtCheckArrival(double x, double y, double z, long nowNs, double epsSq);
   }

   private MobInterpolation() {
   }

   private static boolean active() {
      return mode != MODE_VANILLA && Aeterna.enabled;
   }

   public static boolean isRenderTimeMode() {
      return mode == MODE_RENDER_TIME && Aeterna.enabled;
   }

   public static boolean renderTimeEligible(@Nullable Entity entity, int vanillaSteps) {
      return entity != null && vanillaSteps > 1 && !(entity instanceof Display) && !(entity instanceof LocalPlayer)
         && entity.level().isClientSide() && !entity.isPassenger();
   }

   public static boolean renderTimeActive(@Nullable Entity entity, int vanillaSteps) {
      return isRenderTimeMode() && renderTimeEligible(entity, vanillaSteps);
   }

   public static int priorPosTicks(String entityId, int vanillaSteps) {
      Integer p = MobPacketIntervals.AGENT_T_POS_PRIOR.get(entityId);
      if (p == null) {
         return vanillaSteps;
      }
      return Math.max(1, Math.min(vanillaSteps, p));
   }

   public static int renderTimePriorPos(Entity entity, int vanillaSteps) {
      return priorPosTicks(id(entity.getType()), vanillaSteps);
   }

   public static int resolveCadenceTicks(int gapCount, int gap0, int gap1, int priorTicks, int vanillaSteps) {
      if (gapCount >= 2 && gap0 >= 1 && gap1 >= 1) {
         return Math.max(1, Math.min(vanillaSteps, Math.max(gap0, gap1)));
      }
      return Math.max(1, Math.min(vanillaSteps, priorTicks));
   }

   public static double progress(long nowNs, long startNs, long durationNs) {
      if (durationNs <= 0L || nowNs <= startNs) {
         return nowNs <= startNs ? 0.0 : 1.0;
      }
      double u = (double)(nowNs - startNs) / (double)durationNs;
      return u >= 1.0 ? 1.0 : u;
   }

   public static double lerpCoord(double a, double b, double u) {
      return a + (b - a) * u;
   }

   public static float rotLerpDeg(float a, float b, double u) {
      return Mth.rotLerp((float)u, a, b);
   }

   public static boolean withinEpsilon(double x, double y, double z, double tx, double ty, double tz, double epsSq) {
      double dx = x - tx;
      double dy = y - ty;
      double dz = z - tz;
      return dx * dx + dy * dy + dz * dz <= epsSq;
   }

   public static void recordTargetArrival(long latencyNs) {
      if (latencyNs < 0L) {
         return;
      }
      arrivalSamples++;
      arrivalTotalNs += latencyNs;
      if (latencyNs > arrivalMaxNs) {
         arrivalMaxNs = latencyNs;
      }
   }

   // after extraction (fresh or reused state): a gliding Render Time entity is drawn at the glide's position for this frame.
   // Everything the dispatcher submits (body, name tag, shadow, hitbox) is relative to state.x/y/z, so it all moves together.
   public static void onAfterExtract(@Nullable Entity entity, @Nullable EntityRenderState state, long nowNs) {
      if (entity == null || state == null || entity instanceof Display) {
         return;
      }
      InterpolationHandler handler = entity.getInterpolation();
      if (!(handler instanceof Handler h)) {
         return;
      }
      if (isRenderTimeMode()) {
         boolean glide = h.aeterna$rtPeek(frameNs(nowNs));
         rtFrames[peekResult]++;
         if (glide) {
            state.x = sampleX;
            state.y = sampleY;
            state.z = sampleZ;
            rtFramesSynced++;
         }
      }
      double eps = Tunables.mobInterpEpsilon;
      h.aeterna$rtCheckArrival(state.x, state.y, state.z, nowNs, eps * eps);
   }

   // every entity of a frame sampled at the same instant: the frame start
   private static long frameNs(long fallback) {
      long f = FrameClock.frameStartNs();
      return f != 0L ? f : fallback;
   }

   // where an entity is drawn this frame: the renderer's lerp(pt, xOld, x), or the Render Time glide. Mod overlays (boxes,
   // highlights, lines) read this so they stay on the body they mark.
   public static double renderX(Entity e, float pt) {
      return glide(e) ? sampleX : Mth.lerp(pt, e.xOld, e.getX());
   }

   public static double renderY(Entity e, float pt) {
      return glide(e) ? sampleY : Mth.lerp(pt, e.yOld, e.getY());
   }

   public static double renderZ(Entity e, float pt) {
      return glide(e) ? sampleZ : Mth.lerp(pt, e.zOld, e.getZ());
   }

   public static net.minecraft.world.phys.Vec3 renderPos(Entity e, float pt) {
      return glide(e) ? new net.minecraft.world.phys.Vec3(sampleX, sampleY, sampleZ)
         : new net.minecraft.world.phys.Vec3(Mth.lerp(pt, e.xOld, e.getX()), Mth.lerp(pt, e.yOld, e.getY()), Mth.lerp(pt, e.zOld, e.getZ()));
   }

   private static boolean glide(Entity e) {
      return isRenderTimeMode() && !(e instanceof Display) && e.getInterpolation() instanceof Handler h
         && h.aeterna$rtPeek(frameNs(System.nanoTime()));
   }

   public static int renderTimePriorTicksHead(String entityId, int vanillaSteps) {
      Integer p = MobPacketIntervals.AGENT_T_HEAD_PRIOR.get(entityId);
      return p == null ? vanillaSteps : Math.max(1, Math.min(vanillaSteps, p));
   }

   // The longest gap within 1..vanillaSteps that carries at least minShare of those packets: every common cadence is covered.
   public static int stepsFromHistogram(int[] hist, int vanillaSteps, double minShare, int minSamples) {
      if (hist == null || vanillaSteps <= 1) {
         return vanillaSteps;
      }
      int span = Math.min(vanillaSteps, hist.length);
      long total = 0L;
      for (int g = 1; g <= span; g++) {
         total += hist[g - 1];
      }
      if (total < minSamples || total == 0L) {
         return vanillaSteps;
      }
      for (int g = span; g >= 1; g--) {
         if (hist[g - 1] >= minShare * total) {
            return g;
         }
      }
      return vanillaSteps;
   }

   public static int stepsFor(int mode, int @org.jspecify.annotations.Nullable [] hist, int vanillaSteps) {
      return mode == MODE_SERVER_RATE
         ? stepsFromHistogram(hist, vanillaSteps, Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples)
         : vanillaSteps;
   }

   private static String id(EntityType<?> type) {
      return BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
   }

   private static int[] resolved(EntityType<?> type, int vanillaPos) {
      int[] r = RESOLVED.get(type);
      if (r == null || r[0] != vanillaPos) {
         String id = id(type);
         int pos = mode == MODE_RENDER_TIME
            ? priorPosTicks(id, vanillaPos)
            : stepsFor(MODE_SERVER_RATE, MobPacketIntervals.POS.get(id), vanillaPos);
         int head = mode == MODE_RENDER_TIME
            ? renderTimePriorTicksHead(id, VANILLA_HEAD_STEPS)
            : stepsFor(MODE_SERVER_RATE, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS);
         r = new int[]{vanillaPos, pos, head};
         RESOLVED.put(type, r);
      }
      return r;
   }

   public static int positionSteps(Entity entity, int vanillaSteps) {
      if (!active() || vanillaSteps <= 1 || entity instanceof Display || !entity.level().isClientSide()) {
         return vanillaSteps;
      }
      if (mode == MODE_RENDER_TIME) {
         return priorPosTicks(id(entity.getType()), vanillaSteps);
      }
      return resolved(entity.getType(), vanillaSteps)[1];
   }

   public static int headSteps(Entity entity, int vanillaSteps) {
      headLerps++;
      if (!active() || vanillaSteps != VANILLA_HEAD_STEPS) {
         return vanillaSteps;
      }
      int s = mode == MODE_RENDER_TIME
         ? renderTimePriorTicksHead(id(entity.getType()), VANILLA_HEAD_STEPS)
         : resolved(entity.getType(), entity.getType().updateInterval())[2];
      if (s != vanillaSteps) {
         headLerpsRetargeted++;
      }
      return s;
   }

   public static int onHandlerCreated(Entity entity, int vanillaSteps) {
      handlersCreated++;
      int s = positionSteps(entity, vanillaSteps);
      if (s != vanillaSteps) {
         handlersRetargeted++;
      }
      return s;
   }

   private static long configKey() {
      long k = Aeterna.enabled ? mode : MODE_VANILLA;
      k = k * 31L + Double.doubleToLongBits(Tunables.mobIntervalMinShare);
      return k * 31L + Tunables.mobIntervalMinSamples;
   }

   // on every settings change (AeternaModule.syncToEngine): re-applies to loaded entities only when the mode or a rule constant changed
   public static void sync() {
      long key = configKey();
      if (key == appliedKey) {
         return;
      }
      appliedKey = key;
      RESOLVED.clear();
      Minecraft mc = Minecraft.getInstance();
      ClientLevel level = mc.level;
      if (level == null) {
         return;
      }
      int changed = 0;
      int seen = 0;
      for (Entity entity : level.entitiesForRendering()) {
         // Display: the server sets the length (Display.setPosRotInterpolationDuration -> setInterpolationLength), never ours
         InterpolationHandler handler = entity instanceof Display ? null : entity.getInterpolation();
         if (handler instanceof Handler h) {
            seen++;
            int want = positionSteps(entity, h.aeterna$vanillaSteps());
            if (want != h.aeterna$steps()) {
               h.aeterna$setSteps(want);
               changed++;
            }
         }
      }
      applyPasses++;
      applyHandlersChanged += changed;
      Aeterna.LOG.info("[MobSmooth][Apply] mode={} handlers={} changed={} minShare={} minSamples={}",
         modeName(active() ? mode : MODE_VANILLA), seen, changed, Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples);
   }

   public static String modeName(int m) {
      return switch (m) {
         case MODE_RENDER_TIME -> "renderTime";
         case MODE_SERVER_RATE -> "serverRate";
         default -> "vanilla";
      };
   }

   public static List<String> typeLines() {
      List<String> out = new ArrayList<>();
      if (Minecraft.getInstance() == null) {
         return out;
      }
      java.util.TreeSet<String> ids = new java.util.TreeSet<>(MobPacketIntervals.POS.keySet());
      ids.addAll(MobPacketIntervals.HEAD.keySet());
      for (String id : ids) {
         EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.parse(id));
         int vanillaPos = type.updateInterval();
         int m = active() ? mode : MODE_VANILLA;
         int pos = m == MODE_RENDER_TIME ? priorPosTicks(id, vanillaPos) : stepsFor(m, MobPacketIntervals.POS.get(id), vanillaPos);
         int head = m == MODE_RENDER_TIME ? renderTimePriorTicksHead(id, VANILLA_HEAD_STEPS) : stepsFor(m, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS);
         out.add(String.format(Locale.ROOT, "%s pos %d>%d (%dms) head %d>%d (%dms)",
            id.substring(id.indexOf(':') + 1), vanillaPos, pos, pos * 50, VANILLA_HEAD_STEPS, head, head * 50));
      }
      return out;
   }

   public static String statusLine() {
      String label = switch (mode) {
         case MODE_RENDER_TIME -> "Render Time";
         case MODE_SERVER_RATE -> "Server Rate";
         default -> "Smooth (vanilla)";
      };
      double avgArrMs = arrivalSamples == 0L ? 0.0 : arrivalTotalNs / 1e6 / arrivalSamples;
      return String.format(Locale.ROOT,
         "Mob Smoothness %s%s | handlers %d (%d) heads %d (%d) | rt %d adapt %d | target<-%d %.1fms max %.1fms",
         label, mode != MODE_VANILLA && !active() ? " [engine off]" : "",
         handlersCreated, handlersRetargeted, headLerps, headLerpsRetargeted, rtRetargets, rtAdaptiveHits,
         arrivalSamples, avgArrMs, arrivalMaxNs / 1e6);
   }

   public static String json() {
      double avgArrMs = arrivalSamples == 0L ? 0.0 : arrivalTotalNs / 1e6 / arrivalSamples;
      StringBuilder sb = new StringBuilder(640);
      sb.append(String.format(Locale.ROOT,
         "{\"mode\": \"%s\", \"active\": %s, \"minShare\": %.3f, \"minSamples\": %d, \"targetEpsilon\": %.3f, \"source\": \"%s\", \"handlersCreated\": %d, "
            + "\"handlersRetargeted\": %d, \"headLerps\": %d, \"headLerpsRetargeted\": %d, \"applyPasses\": %d, \"applyHandlersChanged\": %d, "
            + "\"renderTime\": \"see section renderTime (per session)\", "
            + "\"targetArrival\": {\"samples\": %d, \"avgMs\": %.3f, \"maxMs\": %.3f}, \"types\": [",
         modeName(mode), active(), Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples, Tunables.mobInterpEpsilon,
         MobPacketIntervals.SOURCE, handlersCreated, handlersRetargeted, headLerps, headLerpsRetargeted, applyPasses, applyHandlersChanged,
         arrivalSamples, avgArrMs, arrivalMaxNs / 1e6));
      List<String> lines = typeLines();
      for (int i = 0; i < lines.size(); i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(lines.get(i)).append('"');
      }
      return sb.append("]}").toString();
   }
}
