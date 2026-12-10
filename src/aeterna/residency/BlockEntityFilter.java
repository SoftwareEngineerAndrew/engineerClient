package io.github.aeterna.residency;

import com.engineerclient.culling.CullState;
import com.engineerclient.culling.EntityCulling;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Minecraft;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.SortedSet;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Per-section block entity lists, filtered once per visibility/residency change instead of deciding per block entity per frame
 * inside a cancellable tryExtractRenderState HEAD inject (a CallbackInfoReturnable and an Objects.equals(profile) per block
 * entity per frame). Dropped from the list:
 * - block entities in dungeon tiles the portal solver hides (EntityCulling, key = visible tile mask),
 * - GPU-retained skulls whose region cell has their mesh uploaded (drawn by the retained batch),
 * - skulls with a valid cached extract state; their cached states are appended to the frame directly.
 * What vanilla still extracts is exactly the rest; OBE's own filter (it removes baked block entities from the section list in
 * place) runs first, our copy is never handed back to it.
 *
 * Inputs of the decision and where they change: CullState.visibleTiles/dungeonCullActive (read per use), Aeterna switches,
 * StateVerifier, RenderStateCache epoch, region uploads (read per use), and {@link #bump} for everything event-driven: skull
 * resident tag/promote/invalidate, block entity state/data/removal, destruction progress, skull animation, light change.
 *
 * <p>Light (C4-1): a cached / GPU-retained skull keeps the light coords vanilla extracted it with. Vanilla re-reads them on
 * every extract; the only thing they read that no other bump covers is the light engine's visible section data, which changes
 * exclusively in LayerLightSectionStorage.swapSectionMap (ClientLevel.update, every frame BEFORE extraction). LightSectionSwapMixin
 * hands over the two sets that swap publishes (changedSections = data changed, sectionsAffectedByLightUpdates = what vanilla
 * re-meshes terrain for), residents are indexed by section, each indexed section is probed in them, and each resident there whose coords moved is invalidated and the
 * filter bumped in that same frame, so the frame's extraction already re-reads the new light (vanilla timing, zero lag). The old
 * Tunables.skullLightRecheck 10-tick sweep (up to 500 ms late) is gone. Shadow (lightShadow): every tick re-read every tracked
 * resident and count/log/repair coords the events missed (must stay 0).
 * A/B: caching off = rebuild every use (same decisions, old cost). Shadow: rebuild anyway and count differences (missed event).
 */
public final class BlockEntityFilter {
   private BlockEntityFilter() {}

   // same channel as Aeterna.LOG, without pulling Aeterna's config init into this class (headless tests)
   private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Aeterna");

   public static boolean caching = true;
   public static boolean shadow = false;

   // event version; reasons counted separately for the overlay
   private static long version;
   public static final String[] BUMP_REASONS = {"tag", "promote", "invalidate", "beState", "beData", "beRemoved", "destroy", "animation", "light", "unload"};
   public static final int BUMP_TAG = 0, BUMP_PROMOTE = 1, BUMP_INVALIDATE = 2, BUMP_BE_STATE = 3, BUMP_BE_DATA = 4, BUMP_BE_REMOVED = 5,
      BUMP_DESTROY = 6, BUMP_ANIMATION = 7, BUMP_LIGHT = 8, BUMP_UNLOAD = 9;
   public static final long[] BUMPS = new long[BUMP_REASONS.length];

   // stats (monotonic)
   public static long passThroughs, uses, rebuilds, reuses, input, kept, culled, retainedSkipped, cachedAppended, shadowChecks, shadowMismatches, lightChecks, evictions;

   // the only bumps a section without skulls depends on (crumbling, unload); every other reason is about skulls
   private static long baseVersion;

   public static void bump(int reason) {
      version++;
      if (reason == BUMP_DESTROY || reason == BUMP_UNLOAD) {
         baseVersion++;
      }
      BUMPS[reason]++;
   }

   // Everything a decision reads that is not announced by bump(); one reused instance (no allocation per use).
   static final class Inputs {
      boolean cullActive;
      long tiles;
      boolean skulls;
      boolean retainSkulls;
      int epoch;
      long uploads;
   }

   private static final Inputs LIVE = new Inputs();

   static Inputs liveInputs() {
      Inputs in = LIVE;
      in.cullActive = EntityCulling.dungeonCullActive && CullState.visibleTiles != 0L;
      in.tiles = in.cullActive ? CullState.visibleTiles : 0L;
      in.skulls = Aeterna.enabled && !StateVerifier.active;
      in.retainSkulls = io.github.aeterna.ModCompat.shouldRetainSkullBlocks();
      in.epoch = RenderStateCache.currentEpoch();
      in.uploads = GpuRegionBatchManager.cellUploads;
      return in;
   }

   // test seam: unit tests feed fixed inputs instead of the live engine state
   static java.util.function.Supplier<Inputs> inputSource = BlockEntityFilter::liveInputs;
   private static Inputs cur = LIVE;

   // Per section: one without skulls only reads tiles + crumbling, so skull bumps, epochs and cell uploads don't rebuild it
   static long key(boolean skullSection) {
      Inputs in = cur;
      long k = skullSection ? version : baseVersion;
      k = k * 0x100000001B3L + in.tiles;
      if (!skullSection) {
         return k * 0x100000001B3L + (in.cullActive ? 1 : 0);
      }
      k = k * 0x100000001B3L + ((in.cullActive ? 1 : 0) | (in.skulls ? 2 : 0) | (in.retainSkulls ? 8 : 0));
      k = k * 0x100000001B3L + in.epoch;
      k = k * 0x100000001B3L + in.uploads;
      return k;
   }

   private static final class Entry {
      Object source;
      int sourceSize;
      long key = Long.MIN_VALUE;
      final ArrayList<BlockEntity> list = new ArrayList<>(8);
      BlockEntity[] array = new BlockEntity[0];
      final ArrayList<SkullBlockRenderState> cached = new ArrayList<>(2);
      int culledCount;
      long lastUse;
      // holds a skull (decided at the last rebuild; true until the first one so a fresh entry always rebuilds)
      boolean skulls = true;
   }

   private static final IdentityHashMap<Object, Entry> ENTRIES = new IdentityHashMap<>(256);
   private static long useClock;
   private static final ArrayList<BlockEntity> SHADOW = new ArrayList<>(64);
   private static final ArrayList<SkullBlockRenderState> SHADOW_CACHED = new ArrayList<>(8);

   /** Vanilla path: OBE-filtered section list in, our filtered copy out; cached skull states appended when appendCached. */
   public static List<BlockEntity> filter(List<BlockEntity> source, @Nullable Long2ObjectMap<? extends SortedSet<?>> destruction, List<BlockEntityRenderState> out, boolean appendCached) {
      if (source == null || source.isEmpty()) {
         return source;
      }
      if (passThrough()) {
         return source;
      }
      Entry e = entry(source, source.size());
      long k = key(e.skulls);
      if (e.key != k || !caching) {
         rebuild(e, k, source, null, source.size(), destruction);
      } else {
         reuses++;
         if (shadow) shadowCheck(e, source, null, source.size(), destruction);
      }
      finishUse(e, out, appendCached);
      return e.list;
   }

   /** Sodium path: section array in, filtered array out. */
   public static BlockEntity @Nullable [] filter(BlockEntity @Nullable [] source, @Nullable Long2ObjectMap<? extends SortedSet<?>> destruction, List<BlockEntityRenderState> out) {
      if (source == null || source.length == 0) {
         return source;
      }
      if (passThrough()) {
         return source;
      }
      Entry e = entry(source, source.length);
      long k = key(e.skulls);
      if (e.key != k || !caching) {
         rebuild(e, k, null, source, source.length, destruction);
         e.array = e.list.toArray(e.array.length == e.list.size() ? e.array : new BlockEntity[e.list.size()]);
      } else {
         reuses++;
         if (shadow) shadowCheck(e, null, source, source.length, destruction);
      }
      finishUse(e, out, true);
      return e.array;
   }

   // nothing can be dropped (no room culling, Aeterna skull paths off): vanilla's own list, no lookup, no copy
   private static boolean passThrough() {
      Inputs in = cur = inputSource.get();
      if (in.cullActive || in.skulls) {
         return false;
      }
      passThroughs++;
      return true;
   }

   private static Entry entry(Object source, int size) {
      uses++;
      Entry e = ENTRIES.get(source);
      if (e == null) {
         e = new Entry();
         e.source = source;
         ENTRIES.put(source, e);
      } else if (e.sourceSize != size) {
         e.key = Long.MIN_VALUE; // OBE removed entries from the section list in place
      }
      e.sourceSize = size;
      e.lastUse = useClock;
      return e;
   }

   private static void finishUse(Entry e, List<BlockEntityRenderState> out, boolean appendCached) {
      CullState.frameEntitiesCulled += e.culledCount;
      if (appendCached && out != null) {
         for (int i = 0, n = e.cached.size(); i < n; i++) {
            out.add(e.cached.get(i));
         }
         cachedAppended += e.cached.size();
      }
   }

   private static void rebuild(Entry e, long key, @Nullable List<BlockEntity> list, BlockEntity @Nullable [] array, int n,
                               @Nullable Long2ObjectMap<? extends SortedSet<?>> destruction) {
      rebuilds++;
      e.key = key;
      decide(list, array, n, destruction, e.list, e.cached);
      e.culledCount = lastCulled;
      boolean skulls = false;
      for (int i = 0; i < n && !skulls; i++) {
         skulls = (list != null ? list.get(i) : array[i]) instanceof SkullBlockEntity;
      }
      if (skulls != e.skulls) {
         e.skulls = skulls;
         e.key = key(skulls);
      }
   }

   private static int lastCulled;

   private static void decide(@Nullable List<BlockEntity> list, BlockEntity @Nullable [] array, int n, @Nullable Long2ObjectMap<? extends SortedSet<?>> destruction,
                              ArrayList<BlockEntity> keep, ArrayList<SkullBlockRenderState> cached) {
      keep.clear();
      cached.clear();
      int culledHere = 0;
      Inputs in = cur;
      boolean cullActive = in.cullActive;
      boolean skulls = in.skulls;
      int epoch = in.epoch;
      for (int i = 0; i < n; i++) {
         BlockEntity be = list != null ? list.get(i) : array[i];
         input++;
         // a block being broken always goes through vanilla (crumbling overlay), as the old per-entity hook did
         boolean crumbling = destruction != null && hasProgress(destruction, be);
         if (!crumbling && cullActive && !CullState.INSTANCE.keepsBlock(be.getBlockPos().getX(), be.getBlockPos().getZ())) {
            culledHere++;
            culled++;
            continue;
         }
         if (!crumbling && skulls && be instanceof SkullBlockEntity skull && be instanceof SkullResidentHolder holder) {
            SkullBlockResident r = holder.aeterna$skullResident();
            if (r != null && skull.getAnimation(0.0F) == 0.0F && skull.getAnimation(1.0F) == 0.0F && skull.getBlockState() == r.lastBlockState) {
               boolean retainThis = ModCompat.shouldRetainSkullBlock(skull);
               if (r.mode == SkullBlockResident.Mode.RETAINED_GPU && retainThis
                  && r.cell != null && r.cell.holds(r)) {
                  retainedSkipped++;
                  continue;
               }
               if (r.cachedExtractState != null && r.cachedExtractEpoch == epoch && !retainThis
                  && !ModCompat.isBakedByObe(skull)) {
                  cached.add(r.cachedExtractState);
                  continue;
               }
            }
         }
         keep.add(be);
         kept++;
      }
      lastCulled = culledHere;
   }

   private static boolean hasProgress(Long2ObjectMap<? extends SortedSet<?>> destruction, BlockEntity be) {
      SortedSet<?> s = destruction.get(be.getBlockPos().asLong());
      return s != null && !s.isEmpty();
   }

   private static void shadowCheck(Entry e, @Nullable List<BlockEntity> list, BlockEntity @Nullable [] array, int n, @Nullable Long2ObjectMap<? extends SortedSet<?>> destruction) {
      shadowChecks++;
      long in0 = input, k0 = kept, c0 = culled, r0 = retainedSkipped;
      decide(list, array, n, destruction, SHADOW, SHADOW_CACHED);
      input = in0; kept = k0; culled = c0; retainedSkipped = r0; // shadow work is not real work
      if (!SHADOW.equals(e.list) || !SHADOW_CACHED.equals(e.cached)) {
         shadowMismatches++;
         if (shadowMismatches <= 20) {
            LOG.warn("[AETERNA][BEFILTER][SHADOW] cached list stale: kept {} -> {} cached {} -> {} (an input changed without a bump)",
               e.list.size(), SHADOW.size(), e.cached.size(), SHADOW_CACHED.size());
         }
      }
   }

   // --- residents holding a cached/retained skull: lifecycle list + per-section index for light events

   private static final ArrayList<SkullBlockResident> TRACKED = new ArrayList<>(64);
   private static final Long2ObjectOpenHashMap<ArrayList<SkullBlockResident>> BY_SECTION = new Long2ObjectOpenHashMap<>(64);
   // BY_SECTION's keys as a dense list: a light swap probes these (O(kept sections)) instead of walking its own change sets.
   // fastutil's forEach walks the whole backing table and clear() never shrinks it, so after the dungeon-load light burst
   // (~410k changed sections) that walk cost ~1.4 us every frame with nothing to find (R7).
   private static final LongArrayList SECTION_KEYS = new LongArrayList(64);
   // swaps with both sets empty (skipped), swaps probed, section keys probed, probe time, most sections kept at once
   public static long lightSwapsEmpty, lightSwapsProbed, lightProbeNs, lightMaxTrackedSections;

   // light event stats (monotonic): swaps seen (client storage only), indexed sections probed in a non-empty swap, sections noted,
   // sections holding residents, residents re-read, residents whose coords moved (invalidated), off-thread swaps refused, shadow
   // sweep checks / missed events (lightChecks, declared with the other stats above, = residents re-read on light events)
   public static long lightSwaps, lightProbes, lightSectionsSeen, lightSectionHits, lightInvalidations, lightOffThread, lightEventNs;
   public static long lightShadowChecks, lightShadowMisses;
   // Shadow: re-read every tracked resident each tick and count coords the light events missed (repaired + logged). Debug.
   public static boolean lightShadow = false;

   public static void track(SkullBlockResident r) {
      if (!r.tracked) {
         r.tracked = true;
         TRACKED.add(r);
         ArrayList<SkullBlockResident> list = BY_SECTION.get(r.sectionKey);
         if (list == null) {
            list = new ArrayList<>(4);
            BY_SECTION.put(r.sectionKey, list);
            SECTION_KEYS.add(r.sectionKey);
            if (SECTION_KEYS.size() > lightMaxTrackedSections) {
               lightMaxTrackedSections = SECTION_KEYS.size();
            }
         }
         list.add(r);
      }
   }

   private static void untrack(int trackedIndex) {
      SkullBlockResident r = TRACKED.get(trackedIndex);
      r.tracked = false;
      int last = TRACKED.size() - 1;
      TRACKED.set(trackedIndex, TRACKED.get(last));
      TRACKED.remove(last);
      ArrayList<SkullBlockResident> list = BY_SECTION.get(r.sectionKey);
      if (list != null) {
         int i = list.indexOf(r);
         if (i >= 0) {
            int l = list.size() - 1;
            list.set(i, list.get(l));
            list.remove(l);
         }
         if (list.isEmpty()) {
            BY_SECTION.remove(r.sectionKey);
            int k = SECTION_KEYS.indexOf(r.sectionKey);
            if (k >= 0) {
               int lastKey = SECTION_KEYS.size() - 1;
               SECTION_KEYS.set(k, SECTION_KEYS.getLong(lastKey));
               SECTION_KEYS.removeLong(lastKey);
            }
         }
      }
   }

   static boolean live(SkullBlockResident r) {
      return r.mode == SkullBlockResident.Mode.RETAINED_GPU || r.mode == SkullBlockResident.Mode.SETTLING || r.cachedExtractState != null;
   }

   // sections the current light swap publishes that hold residents (deduplicated; render thread only, reused)
   private static final LongOpenHashSet PENDING_SET = new LongOpenHashSet(64);
   private static final LongArrayList PENDING = new LongArrayList(64);
   // test seam: headless tests have no Minecraft instance
   static java.util.function.BooleanSupplier renderThread = () -> Minecraft.getInstance().isSameThread();
   /** Anything to check? (LightSectionSwapMixin skips walking the swap's section sets when no skull is kept.) */
   public static boolean wantsLightSections() {
      return !BY_SECTION.isEmpty();
   }

   /**
    * HEAD of a client light swap: note every indexed section in either set it publishes. Probes the sets per indexed section, never
    * walks them: vanilla only clear()s them and fastutil's clear keeps the table, so a walk costs their session high-water
    * capacity every frame, even empty.
    */
   public static void noteLightSections(LongSet changed, LongSet affected) {
      boolean c = !changed.isEmpty();
      boolean a = !affected.isEmpty();
      if (!c && !a) {
         return;
      }
      for (int i = 0, n = SECTION_KEYS.size(); i < n; i++) {
         long key = SECTION_KEYS.getLong(i);
         lightProbes++;
         if (c && changed.contains(key) || a && affected.contains(key)) {
            noteLightSection(key);
         }
      }
   }

   private static void noteLightSection(long sectionKey) {
      lightSectionsSeen++;
      notePending(sectionKey);
   }

   private static void notePending(long sectionKey) {
      if (BY_SECTION.containsKey(sectionKey) && PENDING_SET.add(sectionKey)) {
         PENDING.add(sectionKey);
      }
   }

   /**
    * Light swap HEAD (LightSectionSwapMixin): notes every kept skull's section this swap publishes, i.e. (changed U affected)
    * intersected with the kept sections, exactly the set the old walk of both change sets produced. O(kept sections), zero alloc;
    * nothing at all when no skull is kept or both sets are empty.
    */
   public static void noteLightSwap(LongSet changed, LongSet affected) {
      int n = SECTION_KEYS.size();
      if (n == 0) {
         return;
      }
      boolean c = !changed.isEmpty();
      boolean a = !affected.isEmpty();
      if (!c && !a) {
         lightSwapsEmpty++;
         return;
      }
      long t0 = System.nanoTime();
      lightSwapsProbed++;
      lightSectionsSeen += changed.size() + affected.size();
      for (int i = 0; i < n; i++) {
         long k = SECTION_KEYS.getLong(i);
         if (c && changed.contains(k) || a && affected.contains(k)) {
            notePending(k);
         }
      }
      lightProbes += n;
      lightProbeNs += System.nanoTime() - t0;
   }

   // test seam: the dense key list mirrors BY_SECTION exactly
   static boolean sectionKeysMatchIndex() {
      if (SECTION_KEYS.size() != BY_SECTION.size()) {
         return false;
      }
      for (int i = 0; i < SECTION_KEYS.size(); i++) {
         if (!BY_SECTION.containsKey(SECTION_KEYS.getLong(i))) {
            return false;
         }
      }
      return true;
   }

   /**
    * The swap published: re-read light for every resident in the noted sections, exactly what vanilla's extract reads
    * (LightCoordsUtil.getLightCoords(level, pos)), invalidate those whose coords moved. Runs before this frame's extraction.
    */
   public static void flushLightSections(@Nullable Level level) {
      probeLevel = level;
      try {
         flushPending(LIVE_PROBE);
      } finally {
         probeLevel = null;
      }
   }

   /** What vanilla's extract would read for this resident now; SKIP = not this level / removed (test seam). */
   interface LightProbe {
      int SKIP = Integer.MIN_VALUE;

      int read(SkullBlockResident r);
   }

   private static @Nullable Level probeLevel;
   private static final LightProbe LIVE_PROBE = r -> {
      Level l = probeLevel;
      if (l == null || r.skull.isRemoved() || r.skull.getLevel() != l) {
         return LightProbe.SKIP;
      }
      return LightCoordsUtil.getLightCoords(l, r.skull.getBlockPos());
   };

   static void flushPending(LightProbe probe) {
      lightSwaps++;
      if (PENDING.isEmpty()) {
         return;
      }
      if (!renderThread.getAsBoolean()) {
         // client light runs in ClientLevel.update on the render thread; anything else would race the resident index
         lightOffThread++;
         if (lightOffThread <= 20) {
            LOG.error("[AETERNA][BEFILTER][LIGHT_OFF_THREAD] thread={} sections={} (client light swap off the render thread; skull light events dropped)",
               Thread.currentThread().getName(), PENDING.size());
         }
         PENDING.clear();
         PENDING_SET.clear();
         return;
      }
      long t0 = System.nanoTime();
      for (int p = 0, pn = PENDING.size(); p < pn; p++) {
         ArrayList<SkullBlockResident> list = BY_SECTION.get(PENDING.getLong(p));
         if (list == null) {
            continue;
         }
         lightSectionHits++;
         for (int i = 0, n = list.size(); i < n; i++) {
            SkullBlockResident r = list.get(i);
            if (!live(r)) {
               continue; // dropped from the index by the next tick's lifecycle pass
            }
            int light = probe.read(r);
            if (light == LightProbe.SKIP) {
               continue;
            }
            lightChecks++;
            if (light != r.lastLightCoords) {
               lightInvalidations++;
               r.invalidate();
               bump(BUMP_LIGHT);
            }
         }
      }
      PENDING.clear();
      PENDING_SET.clear();
      lightEventNs += System.nanoTime() - t0;
   }

   /**
    * Per client tick (MinecraftLatencyMixin, tick RETURN): resident lifecycle (drop residents that no longer hold a cached /
    * retained skull from the list and the section index), the light shadow sweep when on, and section-list eviction. The name is
    * historical (it used to be the 10-tick light sweep); the call site is owned by another change, rename together.
    */
   public static void tickLight(@Nullable Level level, long gameTime) {
      useClock++;
      if (level == null) {
         return;
      }
      for (int i = TRACKED.size() - 1; i >= 0; i--) {
         SkullBlockResident r = TRACKED.get(i);
         if (!live(r) || r.skull.isRemoved() || r.skull.getLevel() != level) {
            untrack(i);
            continue;
         }
         if (lightShadow) {
            lightShadowChecks++;
            int light = LightCoordsUtil.getLightCoords(level, r.skull.getBlockPos());
            if (light != r.lastLightCoords) {
               lightShadowMisses++;
               if (lightShadowMisses <= 20) {
                  LOG.warn("[AETERNA][BEFILTER][LIGHT_SHADOW] missed light change pos={} kept={} now={} (no light swap reported this section)",
                     r.skull.getBlockPos(), r.lastLightCoords, light);
               }
               r.invalidate();
               bump(BUMP_LIGHT);
            }
         }
      }
      // drop entries for section lists/arrays not used for a while (rebuilt sections hand out new lists)
      if ((useClock & 63L) == 0L && !ENTRIES.isEmpty()) {
         Iterator<Entry> it = ENTRIES.values().iterator();
         while (it.hasNext()) {
            if (useClock - it.next().lastUse > 40L) {
               it.remove();
               evictions++;
            }
         }
      }
   }

   public static void onUnload() {
      ENTRIES.clear();
      for (int i = 0; i < TRACKED.size(); i++) {
         TRACKED.get(i).tracked = false;
      }
      TRACKED.clear();
      BY_SECTION.clear();
      SECTION_KEYS.clear();
      PENDING.clear();
      PENDING_SET.clear();
      bump(BUMP_UNLOAD);
   }

   public static int entryCount() {
      return ENTRIES.size();
   }

   public static int trackedCount() {
      return TRACKED.size();
   }

   public static int indexedSectionCount() {
      return BY_SECTION.size();
   }

   public static String describe(long[] from) {
      return String.format(Locale.ROOT, "BE lists %d (%d skulls in %d sections) | uses %d rebuild %d reuse %d | in %d kept %d culled %d gpu %d cachedSt %d | shadow %s %d/%d"
            + " | light swaps %d probes %d sec %d hit %d read %d inval %d %.0fus offThread %d shadow %s miss %d/%d",
         ENTRIES.size(), TRACKED.size(), BY_SECTION.size(), uses - from[0], rebuilds - from[1], reuses - from[2], input - from[3], kept - from[4], culled - from[5],
         retainedSkipped - from[6], cachedAppended - from[7], shadow ? "on" : "off", shadowMismatches, shadowChecks,
         lightSwaps, lightProbes, lightSectionsSeen, lightSectionHits, lightChecks, lightInvalidations, lightEventNs / 1000.0, lightOffThread,
         lightShadow ? "on" : "off", lightShadowMisses, lightShadowChecks);
   }

   public static void snapshot(long[] out) {
      out[0] = uses; out[1] = rebuilds; out[2] = reuses; out[3] = input; out[4] = kept; out[5] = culled; out[6] = retainedSkipped; out[7] = cachedAppended;
   }

   public static String bumpsLine() {
      StringBuilder sb = new StringBuilder(96).append("BE bumps");
      for (int i = 0; i < BUMP_REASONS.length; i++) {
         if (BUMPS[i] != 0L) sb.append(' ').append(BUMP_REASONS[i]).append(' ').append(BUMPS[i]);
      }
      return sb.toString();
   }

   public static String toJson() {
      StringBuilder sb = new StringBuilder(512);
      sb.append(String.format(Locale.ROOT,
         "{\"caching\": %s, \"shadow\": %s, \"entries\": %d, \"trackedSkulls\": %d, \"uses\": %d, \"rebuilds\": %d, \"reuses\": %d, \"input\": %d, \"kept\": %d, "
            + "\"culled\": %d, \"retainedSkipped\": %d, \"cachedAppended\": %d, \"shadowChecks\": %d, \"shadowMismatches\": %d, \"lightChecks\": %d, \"evictions\": %d, "
            + "\"light\": {\"indexedSections\": %d, \"swaps\": %d, \"sectionsSeen\": %d, \"sectionHits\": %d, \"invalidations\": %d, \"eventUs\": %.1f, "
            + "\"offThread\": %d, \"shadow\": %s, \"shadowChecks\": %d, \"shadowMisses\": %d, \"swapsEmpty\": %d, \"swapsProbed\": %d, \"probes\": %d, "
            + "\"probeUs\": %.1f, \"maxTrackedSections\": %d}, \"bumps\": {",
         caching, shadow, ENTRIES.size(), TRACKED.size(), uses, rebuilds, reuses, input, kept, culled, retainedSkipped, cachedAppended, shadowChecks, shadowMismatches,
         lightChecks, evictions, BY_SECTION.size(), lightSwaps, lightSectionsSeen, lightSectionHits, lightInvalidations, lightEventNs / 1000.0, lightOffThread,
         lightShadow, lightShadowChecks, lightShadowMisses, lightSwapsEmpty, lightSwapsProbed, lightProbes, lightProbeNs / 1000.0, lightMaxTrackedSections));
      for (int i = 0; i < BUMP_REASONS.length; i++) {
         if (i > 0) sb.append(", ");
         sb.append('"').append(BUMP_REASONS[i]).append("\": ").append(BUMPS[i]);
      }
      sb.append("}, \"cellBudget\": {\"buildsPerFrame\": ").append(io.github.aeterna.Tunables.skullCellBuildsPerFrame)
         .append(", \"uploadKbPerFrame\": ").append(io.github.aeterna.Tunables.skullCellUploadKbPerFrame)
         .append(", \"hideRemoved\": ").append(io.github.aeterna.gpu.GpuRegionBatchManager.hideRemovedSpans)
         .append(", \"staleCellDraws\": ").append(io.github.aeterna.gpu.GpuRegionBatchManager.staleCellDraws)
         .append(", \"hiddenCellFrames\": ").append(io.github.aeterna.gpu.GpuRegionBatchManager.hiddenCellFrames)
         .append(", \"deferredBuilds\": ").append(io.github.aeterna.gpu.GpuRegionBatchManager.deferredBuilds)
         .append(", \"maxDirtyVisible\": ").append(io.github.aeterna.gpu.GpuRegionBatchManager.maxDirtyVisible);
      return sb.append("}}").toString();
   }
}
