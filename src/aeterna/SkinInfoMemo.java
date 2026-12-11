package io.github.aeterna;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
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
 * each RESOLVED answer by profile identity (one identity-map read per head).
 *
 * Exact against vanilla's expireAfterAccess(CACHE_DURATION): vanilla answers resolved until CACHE_DURATION after the LAST draw, so
 * the memo answers until CACHE_DURATION after its last use (lastUseNs, refreshed by every hit). While a head is drawn, Guava is
 * touched (one fall-through call) at most every CACHE_DURATION / 2 so its entry normally outlives the memo's; if Guava still
 * expired first (a head hidden right after a touch, shown again later), the memo keeps answering the resolved skin exactly as
 * vanilla would and the touch re-resolves in the background (counted guavaReloads: work vanilla would not do, never a visible
 * difference). Unresolved profiles (default skin) are never kept. Client thread only; cleared on world swap / model reload.
 */
public final class SkinInfoMemo {
   public static volatile boolean enabled = true;

   // derived from vanilla's own expiry, not tuned
   static final long CACHE_NS = PlayerSkinRenderCache.CACHE_DURATION.toNanos();
   static final long TOUCH_NS = CACHE_NS / 2;

   private static final class Entry {
      PlayerSkinRenderCache.RenderInfo info;
      long lastUseNs;
      long guavaTouchNs;
   }

   private static final IdentityHashMap<ResolvableProfile, Entry> MEMO = new IdentityHashMap<>();
   private static long lastPruneNs;
   // geometric size trigger (twice the size after the last prune): identity keys grow with every new profile instance a server sends
   private static int pruneAtSize = 1;

   public static long hits;
   public static long misses;
   public static long touches;
   public static long guavaReloads;
   public static long stored;
   public static long pruned;

   private SkinInfoMemo() {
   }

   /** The item-head getOrDefault call site (PlayerHeadProfileCaptureMixin): the memo's answer, else vanilla's. */
   public static PlayerSkinRenderCache.RenderInfo answer(
      PlayerSkinRenderCache cache, ResolvableProfile profile, Operation<PlayerSkinRenderCache.RenderInfo> original
   ) {
      if (!enabled || !Minecraft.getInstance().isSameThread()) {
         return original.call(cache, profile);
      }
      Entry e = MEMO.get(profile);
      long now = System.nanoTime();
      int d = e == null ? MISS : decide(now, e.lastUseNs, e.guavaTouchNs);
      if (d == MISS) {
         misses++;
         return original.call(cache, profile);
      }
      hits++;
      e.lastUseNs = now;
      if (d == HIT_TOUCH) {
         touches++;
         e.guavaTouchNs = now;
         // keeps vanilla's entry alive while drawn. Guava still holding it resolved -> getOrDefault's orElse hook calls store()
         // (refreshing the entry); not resolved -> Guava had expired and is re-resolving in the background
         storedDuringTouch = false;
         original.call(cache, profile);
         if (!storedDuringTouch) {
            guavaReloads++;
         }
      }
      return e.info;
   }

   private static boolean storedDuringTouch;

   static final int MISS = 0, HIT = 1, HIT_TOUCH = 2;

   /** MISS once vanilla would have expired the entry (CACHE_NS after the last use), HIT_TOUCH when Guava is due a touch. */
   static int decide(long now, long lastUseNs, long guavaTouchNs) {
      if (now - lastUseNs >= CACHE_NS) {
         return MISS;
      }
      return now - guavaTouchNs >= TOUCH_NS ? HIT_TOUCH : HIT;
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
      e.lastUseNs = now;
      e.guavaTouchNs = now;
      storedDuringTouch = true;
   }

   /** HeadProfiles: true when this profile's drawn skin is a memoized resolved one (loaded, no lookup needed). */
   public static boolean resolved(ResolvableProfile profile) {
      Entry e = MEMO.get(profile);
      return e != null && System.nanoTime() - e.lastUseNs < CACHE_NS;
   }

   // drop what vanilla would have expired: at most once per TOUCH_NS, or when the map doubled since the last prune
   private static void prune(long now) {
      if (now - lastPruneNs < TOUCH_NS && MEMO.size() < pruneAtSize) {
         return;
      }
      lastPruneNs = now;
      for (Iterator<Entry> it = MEMO.values().iterator(); it.hasNext(); ) {
         if (now - it.next().lastUseNs >= CACHE_NS) {
            it.remove();
            pruned++;
         }
      }
      pruneAtSize = Math.max(1, MEMO.size()) * 2;
   }

   public static void clear() {
      MEMO.clear();
      pruneAtSize = 1;
   }

   static int size() {
      return MEMO.size();
   }

   public static final String[] COUNTERS = {"hits", "misses", "touches", "guavaReloads", "stored", "pruned"};

   public static long[] counters() {
      return new long[] {hits, misses, touches, guavaReloads, stored, pruned};
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"enabled\": %b, \"size\": %d, \"pruneAtSize\": %d, \"touchSec\": %d", enabled, MEMO.size(), pruneAtSize,
         TOUCH_NS / 1_000_000_000L);
   }

   public static String line() {
      return String.format(Locale.ROOT, "Skin memo %s hit %d miss %d touch %d reload %d size %d", enabled ? "on" : "off", hits, misses, touches,
         guavaReloads, MEMO.size());
   }
}
