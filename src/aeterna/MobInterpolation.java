package io.github.aeterna;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import org.jspecify.annotations.Nullable;

/**
 * Mob Smoothness. AGENTS.md "Server Invisibility": render-only.
 * <ul>
 * <li>Smooth (0): vanilla.</li>
 * <li>Server Rate (1): a mob is DRAWN reaching each packet's position in the per-type step count measured from MobPacketIntervals
 * instead of vanilla's updateInterval steps. The real entity and its interpolation handler stay exactly vanilla (crosshair picks
 * and collision pushes read them). The drawn position comes from a shadow: a vanilla interpolation handler of the same class on
 * a Marker entity that is never added to the level, created with the tuned steps and fed the same three calls vanilla makes on
 * the real handler (interpolateTo, applyPredictedMovement, interpolate: AbstractInterpolationHandlerMixin), so it runs vanilla's
 * own queue / catch-up algorithm. It is drawn only while the real entity still has exactly the position and old position recorded
 * at its last tick (any teleport / snap / cancel in between draws vanilla's lerp), and is resynced to the real entity when they
 * disagree at a tick (both idle at different positions, or different targets).</li>
 * </ul>
 * Render Time (wall-clock glide written into the real entity) was removed (owner, 2026-12-10: never smooth, and it moved the
 * real entity). Head yaw keeps Server Rate's tuned lerpHeadTo steps (MobHeadLerpMixin): another entity's head yaw is read only
 * by its renderer and body-turn, never by picking, collision or any packet.
 */
public final class MobInterpolation {
   public static final int MODE_VANILLA = 0;
   public static final int MODE_SERVER_RATE = 1;
   // vanilla ClientPacketListener.handleRotateMob: entity.lerpHeadTo(yHeadRot, 3)
   public static final int VANILLA_HEAD_STEPS = 3;

   public static volatile int mode = MODE_VANILLA;
   // bumped when the mode or a rule constant changes: a shadow from an older epoch is resynced before its next use
   public static int epoch;

   public static long handlersCreated;
   public static long headLerps;
   public static long headLerpsRetargeted;
   public static long shadowsCreated;
   public static long shadowFeeds;
   public static long shadowResyncs;
   public static long drawnFrames;
   // shadow present but the real entity moved since its tick (teleport / snap): drawn at vanilla's lerp that frame
   public static long drawnFallbacks;

   // drawn position (main thread): written by Handler.aeterna$drawnAt, read right after
   public static double sampleX;
   public static double sampleY;
   public static double sampleZ;

   public static long arrivalSamples;
   public static long arrivalTotalNs;
   public static long arrivalMaxNs;

   // type -> {vanillaPos, pos, head}
   private static final Map<EntityType<?>, int[]> RESOLVED = new IdentityHashMap<>();
   private static long appliedKey = Long.MIN_VALUE;

   public interface Handler {
      /** The shadow's lerped position at pt into sampleX/Y/Z; false = draw vanilla's lerp. */
      boolean aeterna$drawnAt(float pt);

      void aeterna$checkArrival(double x, double y, double z, long nowNs, double epsSq);

      /** Shadow handlers only: the protected interpolateTo the real handler just ran. */
      void aeterna$shadowFeed(net.minecraft.world.entity.PositionPath path, float yRot, float xRot);

      void aeterna$markShadow();

      void aeterna$setShadowSteps(int steps);

      /** Current target without allocating (vanilla's target() copies it); null = idle. */
      net.minecraft.world.phys.@Nullable Vec3 aeterna$activeTarget();

      /** Target of the most recent interpolation step (after prediction deltas). */
      net.minecraft.world.phys.@Nullable Vec3 aeterna$lastStepTarget();

      void aeterna$setLastStepTarget(net.minecraft.world.phys.@Nullable Vec3 target);

      /** Whether a step ran since the last call; clears the flag. */
      boolean aeterna$takeStepped();
   }

   private MobInterpolation() {
   }

   public static boolean active() {
      return mode == MODE_SERVER_RATE && Aeterna.enabled;
   }

   public static boolean eligible(@Nullable Entity entity, int vanillaSteps) {
      return entity != null && vanillaSteps > 1 && !(entity instanceof Display) && !(entity instanceof LocalPlayer)
         && entity.level().isClientSide() && !entity.isPassenger();
   }

   /** Tuned steps the shadow uses; vanillaSteps = no shadow (drawn = real). */
   public static int drawnSteps(Entity entity, int vanillaSteps) {
      if (!active() || !eligible(entity, vanillaSteps)) {
         return vanillaSteps;
      }
      return resolved(entity.getType(), vanillaSteps)[1];
   }

   /**
    * Whether the shadow handler diverged from the real one at the end of a tick and must resync. Compares interpolation TARGETS,
    * never positions: both handlers get the same feeds and prediction deltas, so their targets are bit-identical while in step,
    * whereas their final positions differ by each one's own lerp rounding (no tolerance needed or used).
    * {@code selfActive}/{@code shadowActive}: current target (null = idle). {@code selfLast}/{@code shadowLast}: target of each
    * one's most recent interpolation step. {@code realMovedOther}: the real entity went idle or moved without its own step
    * (teleport, snap, cancel).
    */
   public static boolean shouldResyncShadow(net.minecraft.world.phys.@Nullable Vec3 selfActive, net.minecraft.world.phys.@Nullable Vec3 shadowActive,
      net.minecraft.world.phys.@Nullable Vec3 selfLast, net.minecraft.world.phys.@Nullable Vec3 shadowLast, boolean realMovedOther) {
      if (selfActive == null) {
         return shadowActive != null || realMovedOther || !java.util.Objects.equals(selfLast, shadowLast);
      }
      if (shadowActive != null) {
         return !selfActive.equals(shadowActive);
      }
      // the shadow runs fewer steps, so it normally parks at the target while the real entity is still on its way
      return !selfActive.equals(shadowLast);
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

   // after extraction (fresh or reused state). Everything the dispatcher submits (body, name tag, shadow, hitbox) is relative to
   // state.x/y/z, so it all moves together.
   public static void onAfterExtract(@Nullable Entity entity, @Nullable EntityRenderState state, float pt, long nowNs) {
      if (entity == null || state == null || entity instanceof Display) {
         return;
      }
      InterpolationHandler handler = entity.getInterpolation();
      if (!(handler instanceof Handler h)) {
         return;
      }
      if (active() && h.aeterna$drawnAt(pt)) {
         state.x = sampleX;
         state.y = sampleY;
         state.z = sampleZ;
         drawnFrames++;
      }
      double eps = Tunables.mobInterpEpsilon;
      h.aeterna$checkArrival(state.x, state.y, state.z, nowNs, eps * eps);
   }

   // where an entity is drawn this frame: the renderer's lerp(pt, xOld, x), or Server Rate's shadow. Mod overlays (boxes,
   // highlights, lines) read this so they stay on the body they mark.
   public static double renderX(Entity e, float pt) {
      return drawn(e, pt) ? sampleX : Mth.lerp(pt, e.xOld, e.getX());
   }

   public static double renderY(Entity e, float pt) {
      return drawn(e, pt) ? sampleY : Mth.lerp(pt, e.yOld, e.getY());
   }

   public static double renderZ(Entity e, float pt) {
      return drawn(e, pt) ? sampleZ : Mth.lerp(pt, e.zOld, e.getZ());
   }

   public static net.minecraft.world.phys.Vec3 renderPos(Entity e, float pt) {
      return drawn(e, pt) ? new net.minecraft.world.phys.Vec3(sampleX, sampleY, sampleZ)
         : new net.minecraft.world.phys.Vec3(Mth.lerp(pt, e.xOld, e.getX()), Mth.lerp(pt, e.yOld, e.getY()), Mth.lerp(pt, e.zOld, e.getZ()));
   }

   private static boolean drawn(Entity e, float pt) {
      return active() && !(e instanceof Display) && e.getInterpolation() instanceof Handler h && h.aeterna$drawnAt(pt);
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
         r = new int[]{vanillaPos, stepsFor(MODE_SERVER_RATE, MobPacketIntervals.POS.get(id), vanillaPos),
            stepsFor(MODE_SERVER_RATE, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS)};
         RESOLVED.put(type, r);
      }
      return r;
   }

   public static int headSteps(Entity entity, int vanillaSteps) {
      headLerps++;
      if (!active() || vanillaSteps != VANILLA_HEAD_STEPS) {
         return vanillaSteps;
      }
      int s = resolved(entity.getType(), entity.getType().updateInterval())[2];
      if (s != vanillaSteps) {
         headLerpsRetargeted++;
      }
      return s;
   }

   private static long configKey() {
      long k = Aeterna.enabled ? mode : MODE_VANILLA;
      k = k * 31L + Double.doubleToLongBits(Tunables.mobIntervalMinShare);
      return k * 31L + Tunables.mobIntervalMinSamples;
   }

   // on every settings change (AeternaModule.syncToEngine): a new mode or rule constant invalidates the per-type steps and every
   // shadow (resynced to its real entity on next use). Nothing is written to real handlers.
   public static void sync() {
      long key = configKey();
      if (key == appliedKey) {
         return;
      }
      appliedKey = key;
      RESOLVED.clear();
      epoch++;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[MobSmooth][Config] mode={} epoch={} minShare={} minSamples={}",
            modeName(active() ? mode : MODE_VANILLA), epoch, Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples);
      }
   }

   public static String modeName(int m) {
      return m == MODE_SERVER_RATE ? "serverRate" : "vanilla";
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
         int pos = stepsFor(m, MobPacketIntervals.POS.get(id), vanillaPos);
         int head = stepsFor(m, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS);
         out.add(String.format(Locale.ROOT, "%s drawn pos %d>%d (%dms) head %d>%d (%dms)",
            id.substring(id.indexOf(':') + 1), vanillaPos, pos, pos * 50, VANILLA_HEAD_STEPS, head, head * 50));
      }
      return out;
   }

   public static String statusLine() {
      String label = mode == MODE_SERVER_RATE ? "Server Rate (drawn only)" : "Smooth (vanilla)";
      double avgArrMs = arrivalSamples == 0L ? 0.0 : arrivalTotalNs / 1e6 / arrivalSamples;
      return String.format(Locale.ROOT,
         "Mob Smoothness %s%s | handlers %d heads %d (%d) | shadows %d feeds %d resync %d | drawn %d fallback %d | target<-%d %.1fms max %.1fms",
         label, mode != MODE_VANILLA && !active() ? " [engine off]" : "", handlersCreated, headLerps, headLerpsRetargeted,
         shadowsCreated, shadowFeeds, shadowResyncs, drawnFrames, drawnFallbacks, arrivalSamples, avgArrMs, arrivalMaxNs / 1e6);
   }

   public static final String[] COUNTERS = {"handlersCreated", "headLerps", "headLerpsRetargeted", "shadowsCreated", "shadowFeeds",
      "shadowResyncs", "drawnFrames", "drawnFallbacks", "arrivalSamples"};

   public static long[] counters() {
      return new long[] {handlersCreated, headLerps, headLerpsRetargeted, shadowsCreated, shadowFeeds, shadowResyncs, drawnFrames,
         drawnFallbacks, arrivalSamples};
   }

   public static String json() {
      double avgArrMs = arrivalSamples == 0L ? 0.0 : arrivalTotalNs / 1e6 / arrivalSamples;
      StringBuilder sb = new StringBuilder(640);
      sb.append(String.format(Locale.ROOT,
         "{\"mode\": \"%s\", \"active\": %s, \"epoch\": %d, \"minShare\": %.3f, \"minSamples\": %d, \"targetEpsilon\": %.3f, \"source\": \"%s\", "
            + "\"handlersCreated\": %d, \"headLerps\": %d, \"headLerpsRetargeted\": %d, \"shadowsCreated\": %d, \"shadowFeeds\": %d, "
            + "\"shadowResyncs\": %d, \"drawnFrames\": %d, \"drawnFallbacks\": %d, "
            + "\"targetArrival\": {\"samples\": %d, \"avgMs\": %.3f, \"maxMs\": %.3f}, \"types\": [",
         modeName(mode), active(), epoch, Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples, Tunables.mobInterpEpsilon,
         MobPacketIntervals.SOURCE, handlersCreated, headLerps, headLerpsRetargeted, shadowsCreated, shadowFeeds, shadowResyncs,
         drawnFrames, drawnFallbacks, arrivalSamples, avgArrMs, arrivalMaxNs / 1e6));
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
