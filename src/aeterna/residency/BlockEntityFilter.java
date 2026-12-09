package io.github.aeterna.residency;

import com.engineerclient.culling.CullState;
import com.engineerclient.culling.EntityCulling;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.Tunables;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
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
 * resident tag/promote/invalidate, block entity state/data/removal, destruction progress, skull animation, light sweep.
 * A/B: caching off = rebuild every use (same decisions, old cost). Shadow: rebuild anyway and count differences (missed event).
 */
public final class BlockEntityFilter {
   private BlockEntityFilter() {}

   public static boolean caching = true;
   public static boolean shadow = false;

   // event version; reasons counted separately for the overlay
   private static long version;
   public static final String[] BUMP_REASONS = {"tag", "promote", "invalidate", "beState", "beData", "beRemoved", "destroy", "animation", "light", "unload"};
   public static final int BUMP_TAG = 0, BUMP_PROMOTE = 1, BUMP_INVALIDATE = 2, BUMP_BE_STATE = 3, BUMP_BE_DATA = 4, BUMP_BE_REMOVED = 5,
      BUMP_DESTROY = 6, BUMP_ANIMATION = 7, BUMP_LIGHT = 8, BUMP_UNLOAD = 9;
   public static final long[] BUMPS = new long[BUMP_REASONS.length];

   // stats (monotonic)
   public static long uses, rebuilds, reuses, input, kept, culled, retainedSkipped, cachedAppended, shadowChecks, shadowMismatches, lightChecks, evictions;

   public static void bump(int reason) {
      version++;
      BUMPS[reason]++;
   }

   // Everything a decision reads that is not announced by bump(); one reused instance (no allocation per use).
   static final class Inputs {
      boolean cullActive;
      long tiles;
      boolean skulls;
      boolean gpuRetained;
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
      in.gpuRetained = Aeterna.gpuRetained;
      in.retainSkulls = Aeterna.retainSkullBlocks;
      in.epoch = RenderStateCache.currentEpoch();
      in.uploads = GpuRegionBatchManager.cellUploads;
      return in;
   }

   // test seam: unit tests feed fixed inputs instead of the live engine state
   static java.util.function.Supplier<Inputs> inputSource = BlockEntityFilter::liveInputs;
   private static Inputs cur = LIVE;

   static long key() {
      Inputs in = cur = inputSource.get();
      long k = version;
      k = k * 0x100000001B3L + in.tiles;
      k = k * 0x100000001B3L + ((in.cullActive ? 1 : 0) | (in.skulls ? 2 : 0) | (in.gpuRetained ? 4 : 0) | (in.retainSkulls ? 8 : 0));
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
      Entry e = entry(source, source.size());
      long k = key();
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
      Entry e = entry(source, source.length);
      long k = key();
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
               boolean retainThis = in.gpuRetained && ModCompat.shouldRetainSkullBlock(skull);
               if (r.mode == SkullBlockResident.Mode.RETAINED_GPU && retainThis
                  && r.cell != null && r.cell.hasUploadedGpu() && r.uploadedBuildId() == r.cell.buildId) {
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
            Aeterna.LOG.warn("[AETERNA][BEFILTER][SHADOW] cached list stale: kept {} -> {} cached {} -> {} (an input changed without a bump)",
               e.list.size(), SHADOW.size(), e.cached.size(), SHADOW_CACHED.size());
         }
      }
   }

   // --- per-tick work: light recheck for every resident holding a cached/retained skull (replaces per-frame per-skull checks)

   private static final ArrayList<SkullBlockResident> TRACKED = new ArrayList<>(64);

   public static void track(SkullBlockResident r) {
      if (!r.tracked) {
         r.tracked = true;
         TRACKED.add(r);
      }
   }

   public static void tickLight(@Nullable Level level, long gameTime) {
      useClock++;
      if (level == null) {
         return;
      }
      boolean fullbright = com.engineerclient.render.Visibility.INSTANCE.fullbright();
      for (int i = TRACKED.size() - 1; i >= 0; i--) {
         SkullBlockResident r = TRACKED.get(i);
         boolean live = r.mode == SkullBlockResident.Mode.RETAINED_GPU || r.mode == SkullBlockResident.Mode.SETTLING || r.cachedExtractState != null;
         if (!live || r.skull.isRemoved() || r.skull.getLevel() != level) {
            r.tracked = false;
            int last = TRACKED.size() - 1;
            TRACKED.set(i, TRACKED.get(last));
            TRACKED.remove(last);
            continue;
         }
         if (fullbright || gameTime < r.nextLightCheckTick) {
            continue;
         }
         lightChecks++;
         int light = LightCoordsUtil.getLightCoords(level, r.skull.getBlockPos());
         if (light != r.lastLightCoords) {
            r.invalidate();
            bump(BUMP_LIGHT);
         } else {
            r.nextLightCheckTick = gameTime + Tunables.skullLightRecheck;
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
      bump(BUMP_UNLOAD);
   }

   public static int entryCount() {
      return ENTRIES.size();
   }

   public static int trackedCount() {
      return TRACKED.size();
   }

   public static String describe(long[] from) {
      return String.format(Locale.ROOT, "BE lists %d (%d skulls) | uses %d rebuild %d reuse %d | in %d kept %d culled %d gpu %d cachedSt %d | shadow %s %d/%d | light %d",
         ENTRIES.size(), TRACKED.size(), uses - from[0], rebuilds - from[1], reuses - from[2], input - from[3], kept - from[4], culled - from[5],
         retainedSkipped - from[6], cachedAppended - from[7], shadow ? "on" : "off", shadowMismatches, shadowChecks, lightChecks);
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
            + "\"culled\": %d, \"retainedSkipped\": %d, \"cachedAppended\": %d, \"shadowChecks\": %d, \"shadowMismatches\": %d, \"lightChecks\": %d, \"evictions\": %d, \"bumps\": {",
         caching, shadow, ENTRIES.size(), TRACKED.size(), uses, rebuilds, reuses, input, kept, culled, retainedSkipped, cachedAppended, shadowChecks, shadowMismatches,
         lightChecks, evictions));
      for (int i = 0; i < BUMP_REASONS.length; i++) {
         if (i > 0) sb.append(", ");
         sb.append('"').append(BUMP_REASONS[i]).append("\": ").append(BUMPS[i]);
      }
      return sb.append("}}").toString();
   }
}
