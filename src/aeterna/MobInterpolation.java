package io.github.aeterna;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;

// Mob Smoothness. Server Rate: a type's glide (Stepped/Linear handler steps, head lerp) = the server gap its packets come at
// (MobPacketIntervals), never longer than vanilla. Shorter than the real gap arrives early and waits (stop-go); longer queues
// steps and trails the real position. Display entities keep the server's length. Client-side only: no packet changes.
public final class MobInterpolation {
   public static final int MODE_VANILLA = 0;
   public static final int MODE_SERVER_RATE = 1;
   // vanilla ClientPacketListener.handleRotateMob: entity.lerpHeadTo(yHeadRot, 3)
   public static final int VANILLA_HEAD_STEPS = 3;

   public static volatile int mode = MODE_VANILLA;

   public static long handlersCreated;
   public static long handlersRetargeted;
   public static long headLerps;
   public static long headLerpsRetargeted;
   public static long applyPasses;
   public static long applyHandlersChanged;

   // type -> {vanillaPos, pos, head}
   private static final Map<EntityType<?>, int[]> RESOLVED = new IdentityHashMap<>();
   private static long appliedKey = Long.MIN_VALUE;

   public interface Handler {
      int aeterna$vanillaSteps();

      int aeterna$steps();

      void aeterna$setSteps(int steps);
   }

   private MobInterpolation() {
   }

   private static boolean active() {
      return mode == MODE_SERVER_RATE && Aeterna.enabled;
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
         r = new int[]{
            vanillaPos,
            stepsFor(MODE_SERVER_RATE, MobPacketIntervals.POS.get(id), vanillaPos),
            stepsFor(MODE_SERVER_RATE, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS)
         };
         RESOLVED.put(type, r);
      }
      return r;
   }

   public static int positionSteps(Entity entity, int vanillaSteps) {
      if (!active() || vanillaSteps <= 1 || entity instanceof Display || !entity.level().isClientSide()) {
         return vanillaSteps;
      }
      return resolved(entity.getType(), vanillaSteps)[1];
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

   public static int onHandlerCreated(Entity entity, int vanillaSteps) {
      handlersCreated++;
      int s = positionSteps(entity, vanillaSteps);
      if (s != vanillaSteps) {
         handlersRetargeted++;
      }
      return s;
   }

   private static long configKey() {
      long k = active() ? 1L : 0L;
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
         active() ? "serverRate" : "vanilla", seen, changed, Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples);
   }

   public static List<String> typeLines() {
      List<String> out = new ArrayList<>();
      java.util.TreeSet<String> ids = new java.util.TreeSet<>(MobPacketIntervals.POS.keySet());
      ids.addAll(MobPacketIntervals.HEAD.keySet());
      for (String id : ids) {
         EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.parse(id));
         int vanillaPos = type.updateInterval();
         int m = active() ? MODE_SERVER_RATE : MODE_VANILLA;
         int pos = stepsFor(m, MobPacketIntervals.POS.get(id), vanillaPos);
         int head = stepsFor(m, MobPacketIntervals.HEAD.get(id), VANILLA_HEAD_STEPS);
         out.add(String.format(Locale.ROOT, "%s pos %d>%d (%dms) head %d>%d (%dms)",
            id.substring(id.indexOf(':') + 1), vanillaPos, pos, pos * 50, VANILLA_HEAD_STEPS, head, head * 50));
      }
      return out;
   }

   public static String statusLine() {
      return String.format(Locale.ROOT, "Mob Smoothness %s%s | handlers %d (retargeted %d) heads %d (%d) | applied %dx changed %d",
         mode == MODE_SERVER_RATE ? "Server Rate" : "Smooth (vanilla)", mode == MODE_SERVER_RATE && !active() ? " [engine off]" : "",
         handlersCreated, handlersRetargeted, headLerps, headLerpsRetargeted, applyPasses, applyHandlersChanged);
   }

   public static String json() {
      StringBuilder sb = new StringBuilder(512);
      sb.append(String.format(Locale.ROOT,
         "{\"mode\": \"%s\", \"active\": %s, \"minShare\": %.3f, \"minSamples\": %d, \"source\": \"%s\", \"handlersCreated\": %d, "
            + "\"handlersRetargeted\": %d, \"headLerps\": %d, \"headLerpsRetargeted\": %d, \"applyPasses\": %d, \"applyHandlersChanged\": %d, \"types\": [",
         mode == MODE_SERVER_RATE ? "serverRate" : "vanilla", active(), Tunables.mobIntervalMinShare, Tunables.mobIntervalMinSamples,
         MobPacketIntervals.SOURCE, handlersCreated, handlersRetargeted, headLerps, headLerpsRetargeted, applyPasses, applyHandlersChanged));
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
