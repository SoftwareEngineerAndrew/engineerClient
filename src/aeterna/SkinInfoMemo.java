package io.github.aeterna;

import com.google.common.cache.LoadingCache;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * P05: PlayerSkinRenderCache keys its skin futures by ResolvableProfile.equals in a Guava LoadingCache, hashing the whole profile
 * on every head drawn (HUB 12-20 us/frame). This memo sits at the cache read itself (renderInfoCache.getUnchecked in lookup and
 * createLookup, 26.3 javap: its only readers), so EVERY caller (item heads, skull blocks, head layers, mannequins, glyphs) goes
 * through it, and keeps each RESOLVED future by profile identity.
 *
 * Exact against vanilla's expireAfterAccess(CACHE_DURATION): vanilla's entry lives until CACHE_DURATION after the last access by
 * anyone (equal profiles share it); the memo's Entry is shared by every equal instance the same way and answers until CACHE_DURATION
 * after its last render-thread use by any of them (every hit refreshes it), and off-thread reads
 * go straight to Guava (touching it, as in vanilla). While drawn, Guava is touched at most every CACHE_DURATION / 2; if Guava still
 * expired first, the memo answers the resolved future exactly as vanilla would and the touch's re-resolve is background work only
 * (guavaReloads). Unresolved / failed / empty futures are never kept. Each profile object's alias expires CACHE_NS after its own last
 * sight, each Entry CACHE_NS after its last use (prune: every add, at most each TOUCH_NS or when the map doubled). Cleared with
 * ItemAppearanceCache (disconnect, resource / model reload, engine off).
 */
public final class SkinInfoMemo {
   public static volatile boolean enabled = true;

   // derived from vanilla's own expiry, not tuned
   static final long CACHE_NS = PlayerSkinRenderCache.CACHE_DURATION.toNanos();
   static final long TOUCH_NS = CACHE_NS / 2;

   private static final class Entry {
      Object future;
      // Guava's last answer seen at a touch: a re-resolve is counted once, not at every later touch
      Object lastGuava;
      long lastUseNs;
      long guavaTouchNs;
   }

   // one per profile OBJECT: its own last sight, so a dead object is dropped CACHE_NS after it was last drawn even while an equal
   // profile keeps the shared Entry alive (audit 3: aliases used to live as long as their Entry)
   private static final class Alias {
      final Entry entry;
      long lastSeenNs;

      Alias(Entry entry) {
         this.entry = entry;
      }
   }

   private static final IdentityHashMap<Object, Alias> MEMO = new IdentityHashMap<>();
   private static final java.util.HashMap<Object, Entry> BY_VALUE = new java.util.HashMap<>();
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

   static final int MISS = 0, HIT = 1, HIT_TOUCH = 2;

   /** MISS once vanilla would have expired the entry (CACHE_NS after the last use), HIT_TOUCH when Guava is due a touch. */
   static int decide(long now, long lastUseNs, long guavaTouchNs) {
      if (now - lastUseNs >= CACHE_NS) {
         return MISS;
      }
      return now - guavaTouchNs >= TOUCH_NS ? HIT_TOUCH : HIT;
   }

   /** renderInfoCache.getUnchecked(key) in lookup / createLookup (PlayerSkinRenderCacheMemoMixin). */
   @SuppressWarnings("rawtypes")
   public static Object getUnchecked(LoadingCache cache, Object key) {
      if (!enabled || !Minecraft.getInstance().isSameThread()) {
         return cache.getUnchecked(key);
      }
      return answer(cache, key, System.nanoTime());
   }

   /**
    * One Entry per EQUAL profile (vanilla keys by equals, so its access time is shared by every equal instance); MEMO maps each
    * instance to it by identity, BY_VALUE finds it by equals only when an instance is first seen or Guava has no resolved answer.
    */
   @SuppressWarnings("rawtypes")
   static Object answer(LoadingCache cache, Object key, long now) {
      Alias a = MEMO.get(key);
      if (a != null) {
         a.lastSeenNs = now;
         Entry e = a.entry;
         int d = decide(now, e.lastUseNs, e.guavaTouchNs);
         if (d != MISS) {
            return hit(cache, key, e, now, d == HIT_TOUCH);
         }
      }
      misses++;
      Object f = cache.getUnchecked(key);
      Entry shared = BY_VALUE.get(key);
      if (shared != null && decide(now, shared.lastUseNs, shared.guavaTouchNs) != MISS) {
         // vanilla's entry is still alive (an equal instance used it within CACHE_DURATION): vanilla answers its future; a different
         // future from Guava means Guava expired first (memo hits don't touch it) and is re-resolving in the background
         noteGuava(shared, f);
         shared.lastUseNs = now;
         alias(key, shared, a, now);
         return shared.future;
      }
      if (resolved(f)) {
         if (shared == null) {
            shared = new Entry();
            BY_VALUE.put(key, shared);
            stored++;
         }
         shared.future = f;
         shared.lastGuava = f;
         shared.lastUseNs = now;
         shared.guavaTouchNs = now;
         alias(key, shared, a, now);
      }
      return f;
   }

   private static void alias(Object key, Entry e, Alias old, long now) {
      if (old == null || old.entry != e) {
         Alias a = new Alias(e);
         a.lastSeenNs = now;
         MEMO.put(key, a);
      }
      prune(now);
   }

   private static void noteGuava(Entry e, Object guava) {
      if (guava != e.future && guava != e.lastGuava) {
         guavaReloads++;
      }
      e.lastGuava = guava;
   }

   @SuppressWarnings("rawtypes")
   private static Object hit(LoadingCache cache, Object key, Entry e, long now, boolean touch) {
      hits++;
      e.lastUseNs = now;
      if (touch) {
         touches++;
         e.guavaTouchNs = now;
         // keeps vanilla's entry alive while drawn
         noteGuava(e, cache.getUnchecked(key));
         // audit 4: with every lookup a hit nothing is aliased, so the touch (once per TOUCH_NS per drawn profile) runs the prune:
         // dead aliases / profiles go within TOUCH_NS of expiring instead of waiting for the next first sight
         prune(now);
      }
      return e.future;
   }

   // completed normally with a present RenderInfo (Optional.empty() is a shared constant: no allocation)
   private static boolean resolved(Object f) {
      return f instanceof CompletableFuture<?> cf && cf.isDone() && !cf.isCompletedExceptionally()
         && cf.getNow(null) instanceof Optional<?> o && o.isPresent();
   }

   /** HeadProfiles: true when this profile's skin is a memoized resolved one (loaded, no lookup needed). */
   public static boolean resolved(ResolvableProfile profile) {
      Alias a = MEMO.get(profile);
      return a != null && decide(System.nanoTime(), a.entry.lastUseNs, a.entry.guavaTouchNs) != MISS;
   }

   // drop what vanilla would have expired: at most once per TOUCH_NS, or when the map doubled since the last prune. Runs from every
   // first sight (alias) and every Guava touch (hit), so it runs at least once per TOUCH_NS while anything is drawn
   private static void prune(long now) {
      if (now - lastPruneNs < TOUCH_NS && MEMO.size() < pruneAtSize) {
         return;
      }
      lastPruneNs = now;
      for (Iterator<Entry> it = BY_VALUE.values().iterator(); it.hasNext(); ) {
         if (now - it.next().lastUseNs >= CACHE_NS) {
            it.remove();
            pruned++;
         }
      }
      MEMO.values().removeIf(a -> now - a.lastSeenNs >= CACHE_NS || now - a.entry.lastUseNs >= CACHE_NS);
      pruneAtSize = Math.max(1, MEMO.size()) * 2;
   }

   public static void clear() {
      MEMO.clear();
      BY_VALUE.clear();
      pruneAtSize = 1;
   }

   static int size() {
      return MEMO.size();
   }

   static int profiles() {
      return BY_VALUE.size();
   }

   public static final String[] COUNTERS = {"hits", "misses", "touches", "guavaReloads", "stored", "pruned"};

   public static long[] counters() {
      return new long[] {hits, misses, touches, guavaReloads, stored, pruned};
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"enabled\": %b, \"size\": %d, \"profiles\": %d, \"pruneAtSize\": %d, \"touchSec\": %d", enabled, MEMO.size(), BY_VALUE.size(), pruneAtSize,
         TOUCH_NS / 1_000_000_000L);
   }

   public static String line() {
      return String.format(Locale.ROOT, "Skin memo %s hit %d miss %d touch %d reload %d size %d", enabled ? "on" : "off", hits, misses, touches,
         guavaReloads, MEMO.size());
   }
}
