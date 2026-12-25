package io.github.aeterna;

import io.github.aeterna.prof.AeternaProfiler;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Locale;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Measures the overlap between Polydium's entity render-state reuse (MixinEntityStateReuse: redirects the allocation in
 * EntityRenderer.createRenderState(Entity,float) to a state kept on the entity, for slimes/sheep/villagers/items/armor
 * stands, inside LevelExtractor.extractVisibleEntities) and RenderStateCache (cancels LevelExtractor.extractEntity at HEAD on
 * a hit, so Polydium's redirect never runs for that entity that frame).
 * Counters (render thread):
 * - hitsHeldByPolydium: our cache hit while Polydium's holder references the very same state object (its work is superseded);
 * - missesPolydiumState: our miss fell through to vanilla and the state that came back is the one Polydium holds (it acted);
 * - verifierSelfCompares: StateVerifier's fresh extraction returned our cached object (Polydium recycled it: the check compares
 *   the state with itself and mutates our cached state at the verifier's partial tick).
 * Probe only runs while profiling or the Entity States HUD is on (one MethodHandle call per extracted entity).
 */
public final class PolydiumProbe {
   private PolydiumProbe() {}

   private static final @Nullable Class<?> HOLDER;
   private static final @Nullable MethodHandle STATE;
   public static final boolean AVAILABLE;
   public static volatile boolean overlay;

   public static long hits;
   public static long hitsHeldByPolydium;
   public static long misses;
   public static long missesPolydiumState;
   public static long verifierChecks;
   public static long verifierSelfCompares;

   static {
      Class<?> holder = null;
      MethodHandle state = null;
      try {
         holder = Class.forName("org.polyfrost.polydium.client.perf.EntityStateReuse$Holder", false, PolydiumProbe.class.getClassLoader());
         Method m = holder.getMethod("polydium$reusedState");
         state = MethodHandles.publicLookup().unreflect(m).asType(MethodType.methodType(Object.class, Object.class));
      } catch (Throwable ignored) {
         holder = null;
         state = null;
      }
      HOLDER = holder;
      STATE = state;
      AVAILABLE = holder != null && state != null;
      if (AVAILABLE && io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[AETERNA][POLYDIUM] entity state reuse detected: overlap probe available");
      }
   }

   public static boolean on() {
      return AVAILABLE && (overlay || AeternaProfiler.active);
   }

   private static @Nullable Object held(Entity entity) {
      MethodHandle mh = STATE;
      if (mh == null || !HOLDER.isInstance(entity)) {
         return null;
      }
      try {
         return (Object)mh.invokeExact((Object)entity);
      } catch (Throwable t) {
         return null;
      }
   }

   public static void onHit(Entity entity, Object state) {
      if (!on()) return;
      hits++;
      if (held(entity) == state) hitsHeldByPolydium++;
   }

   public static void onMiss(Entity entity, Object state) {
      if (!on()) return;
      misses++;
      if (held(entity) == state) missesPolydiumState++;
   }

   // Tripwire (any mod, probe on or off): the verifier's fresh side must never be the cached object while it constructs fresh
   // states (StateVerifier.freshConstruct); with the switch off it is expected under Polydium (counted, logged once).
   public static long verifierSelfComparesWhileFresh;

   public static void onVerify(Object cached, Object fresh) {
      if (cached == fresh && StateVerifier.freshConstruct && ++verifierSelfComparesWhileFresh <= 20) {
         Aeterna.LOG.error("[AETERNA][VERIFY][Tripwire] kind=selfCompare state={} n={} polydium={} -> the verifier's fresh state is the cached one; the check is meaningless",
            cached.getClass().getSimpleName(), verifierSelfComparesWhileFresh, AVAILABLE);
      }
      if (!on()) return;
      verifierChecks++;
      if (cached == fresh) verifierSelfCompares++;
   }

   public static String describe() {
      if (!AVAILABLE) return "polydium -";
      return String.format(Locale.ROOT, "poly hit-held %d/%d miss-poly %d/%d vself %d/%d (fresh %s, trip %d)%s",
         hitsHeldByPolydium, hits, missesPolydiumState, misses, verifierSelfCompares, verifierChecks, StateVerifier.freshConstruct ? "new" : "OLD",
         verifierSelfComparesWhileFresh, on() ? "" : " (probe off)");
   }

   public static String toJson() {
      return String.format(Locale.ROOT,
         "{\"available\": %s, \"probing\": %s, \"hits\": %d, \"hitsHeldByPolydium\": %d, \"misses\": %d, \"missesPolydiumState\": %d, \"verifierChecks\": %d, \"verifierSelfCompares\": %d,"
            + " \"verifierFreshConstruct\": %s, \"verifierFreshBuilt\": %d, \"verifierFreshViaDispatcher\": %d, \"verifierSelfComparesWhileFresh\": %d}",
         AVAILABLE, on(), hits, hitsHeldByPolydium, misses, missesPolydiumState, verifierChecks, verifierSelfCompares,
         StateVerifier.freshConstruct, StateVerifier.freshBuilt, StateVerifier.freshViaDispatcher, verifierSelfComparesWhileFresh);
   }
}
