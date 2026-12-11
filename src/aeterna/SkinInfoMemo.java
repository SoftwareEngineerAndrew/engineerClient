package io.github.aeterna;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.item.component.ResolvableProfile;
import org.jspecify.annotations.Nullable;

/**
 * P05: PlayerSkinRenderCache.getOrDefault (javap 26.3: lookup(profile).getNow(empty).orElse(null), else the default-skin cache) is a
 * Guava lookup keyed by ResolvableProfile.equals: the whole profile is hashed on every head drawn (HUB 12-20 us/frame). This keeps
 * each RESOLVED answer by profile identity (one identity-map read per head). Exactness against vanilla's expireAfterAccess
 * (CACHE_DURATION, 5 min): a memo entry lets one call fall through to vanilla every CACHE_DURATION / 2 (touching Guava, so the entry
 * vanilla would answer from never expires while it is drawn), and entries untouched for CACHE_DURATION are dropped. Unresolved
 * profiles (default skin) are never kept. Client thread only; cleared on world swap / model reload with ItemAppearanceCache.
 */
public final class SkinInfoMemo {
   public static volatile boolean enabled = true;

   // derived from vanilla's own expiry, not tuned
   static final long CACHE_NS = PlayerSkinRenderCache.CACHE_DURATION.toNanos();
   static final long TOUCH_NS = CACHE_NS / 2;

   private static final class Entry {
      PlayerSkinRenderCache.RenderInfo info;
      long touchedNs;
   }

   private static final IdentityHashMap<ResolvableProfile, Entry> MEMO = new IdentityHashMap<>();
   private static long lastPruneNs;

   public static long hits;
   public static long misses;
   public static long touches;
   public static long stored;
   public static long pruned;

   private SkinInfoMemo() {
   }

   /** Item-head getOrDefault call site: the memo's answer, or null to let vanilla answer (miss, due for a Guava touch, off, off-thread). */
   public static PlayerSkinRenderCache.@Nullable RenderInfo get(ResolvableProfile profile) {
      if (!enabled || !Minecraft.getInstance().isSameThread()) {
         return null;
      }
      Entry e = MEMO.get(profile);
      if (e == null) {
         misses++;
         return null;
      }
      long now = System.nanoTime();
      if (now - e.touchedNs >= TOUCH_NS) {
         touches++;
         return null;
      }
      hits++;
      return e.info;
   }

   /** getOrDefault's resolved answer (null = still loading / default skin: not kept). */
   public static void store(ResolvableProfile profile, PlayerSkinRenderCache.@Nullable RenderInfo info) {
      if (!enabled || info == null || !Minecraft.getInstance().isSameThread()) {
         return;
      }
      long now = System.nanoTime();
      Entry e = MEMO.get(profile);
      if (e == null) {
         e = new Entry();
         MEMO.put(profile, e);
         stored++;
         prune(now);
      }
      e.info = info;
      e.touchedNs = now;
   }

   /** HeadProfiles: true when this profile's drawn skin is a memoized resolved one (loaded, no lookup needed). */
   public static boolean resolved(ResolvableProfile profile) {
      Entry e = MEMO.get(profile);
      return e != null && System.nanoTime() - e.touchedNs < TOUCH_NS;
   }

   // at most once per TOUCH_NS, on a store: drop what vanilla's cache would have expired
   private static void prune(long now) {
      if (now - lastPruneNs < TOUCH_NS) {
         return;
      }
      lastPruneNs = now;
      for (Iterator<Entry> it = MEMO.values().iterator(); it.hasNext(); ) {
         if (now - it.next().touchedNs >= CACHE_NS) {
            it.remove();
            pruned++;
         }
      }
   }

   public static void clear() {
      MEMO.clear();
   }

   static int size() {
      return MEMO.size();
   }

   public static final String[] COUNTERS = {"hits", "misses", "touches", "stored", "pruned"};

   public static long[] counters() {
      return new long[] {hits, misses, touches, stored, pruned};
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"enabled\": %b, \"size\": %d, \"touchSec\": %d", enabled, MEMO.size(), TOUCH_NS / 1_000_000_000L);
   }

   public static String line() {
      return String.format(Locale.ROOT, "Skin memo %s hit %d miss %d touch %d size %d", enabled ? "on" : "off", hits, misses, touches, MEMO.size());
   }
}
