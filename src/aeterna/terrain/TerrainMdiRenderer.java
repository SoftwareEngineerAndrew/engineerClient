package io.github.aeterna.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import io.github.aeterna.gpu.GpuTextures;
import java.nio.ByteBuffer;
import java.util.Iterator;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.gpu.device.context.VKIndirectContext;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Terrain drawn as one multi-draw-indirect per pass (project K), replacing DefaultChunkRenderer.render's per-region loop of
 * setVertexBuffer + pushConstants + MultiDrawBatch.draw (+ setIndexBuffer for translucent).
 *
 * Input is exactly what Sodium's loop consumes: the same render lists through the same iterator (so the dungeon chunk-culling filter,
 * which removes sections when the lists are built, applies identically), the same cached per-region batches Sodium's prepare() filled,
 * in the same order (translucent: Sodium's reversed back-to-front region order, per-region index order untouched). Consecutive regions
 * that share their arena buffers (geometry, and index for indexed translucent) are one draw; a change of arena starts a new draw in
 * place, so the GPU sees the same draws in the same order.
 *
 * Two encodings (A/B switch TerrainDrawStats.directEnabled, audit P1):
 *  - direct (default, needs Sodium's VK_INDIRECT backend, which Polydium forces): Sodium's prepare() already copied every batch into
 *    its own indirect ring; those ring slices are drawn as they are. firstInstance = Sodium's region id (stamped once into the batch's
 *    command array at prepare time), the region's origin/creation time come from TerrainRegionTable (written once per region), camera
 *    and time from 16 bytes of push constants per pass. No per-frame command copy, no per-frame region data.
 *  - copy (the previous encoding): each region's commands copied into our ring with firstInstance = its slot in a per-pass region
 *    page holding the 20 bytes Sodium pushed.
 *
 * Audit B2: everything a pass binds is validated before its first draw (TerrainMdiValidation), so any unsupported situation sends the
 * WHOLE pass to Sodium's own code for that frame (counted per reason, never a crash). A draw that still throws mid-pass trips the
 * tripwire and Sodium resumes the pass from the first region MDI had not drawn (its earlier draws suppressed), so nothing is drawn
 * twice and nothing is missing. MDI then stays off until the cause can be gone: the renderer is rebuilt (world swap, F3+A, video
 * settings), resources reload, or the device capabilities change. Never on a toggle (a toggle used to re-arm it, and an A/B run
 * flipping One Call Per Layer re-enabled a path that had just failed); the A/B block it fired in is tainted, not fitted.
 */
public final class TerrainMdiRenderer {
   private TerrainMdiRenderer() {
   }

   /** Returned for Sodium's shouldDraw array when this path drew the pass: Sodium's body sees "nothing to draw". */
   public static final boolean[] HANDLED = new boolean[DefaultTerrainRenderPasses.ALL.length];

   // --- capability probe (once)
   private static boolean probed;
   private static int capabilityReason;
   private static boolean directCapable;
   private static int uboAlign = 256;
   private static int maxDrawsPerCall = 65535;

   // --- copy encoding ring: region pages + indirect commands of every MDI pass of a frame (3 buffers, fenced per frame)
   private static @Nullable MappableRingBuffer ring;
   private static GpuBufferSlice.@Nullable MappedView view;
   private static @Nullable GpuBuffer ringBuffer;
   private static long ringBase;
   private static long ringSize;
   private static long cursor;
   private static long rotatedFrame = -1L;
   private static long lastUseFrame = -1L;

   // --- per pass scratch (grown, never shrunk; object slots cleared after every pass: B6)
   private static RenderRegion[] regions = new RenderRegion[64];
   private static MultiDrawBatch[] batches = new MultiDrawBatch[64];
   private static GpuBuffer[] geoms = new GpuBuffer[64];
   private static @Nullable GpuBuffer[] indexes = new GpuBuffer[64];
   private static int[] formats = new int[64];
   private static int[] cmdCounts = new int[64];
   private static int[] times = new int[64];
   private static float[] offsets = new float[64 * 3];
   private static long[] ringOffs = new long[64];
   private static int[] ids = new int[64];
   private static int collectedCommands;
   private static int collectedMaxId;
   private static int[] gStart = new int[16];
   private static int[] gCount = new int[16];
   private static int[] gPage = new int[16];
   private static long[] gOffset = new long[16];
   private static int[] gFirstCmd = new int[16];
   private static Object[] gGeom = new Object[16];
   private static @Nullable Object[] gIndex = new Object[16];
   private static int groupsUsed;
   private static @Nullable GpuBuffer lastVertexBuffer;
   private static @Nullable GpuBufferSlice lastVertexSlice;
   private static final ByteBuffer PUSH = MemoryUtil.memAlloc(TerrainMdiEncoding.PUSH_BYTES);

   // --- prepare() state (direct encoding)
   private static long prepareEpoch;
   private static boolean directWanted;
   private static long prepareNow;

   // --- old path measurement (DefaultChunkRenderer.render body) + mid-pass resume
   private static int oldPass = -1;
   private static long oldStartNs;
   private static int oldRegions;
   private static long oldCmds;
   private static int resumeSuppress;
   private static long passStartNs;

   // ================================================================================================================ prepare (P1)

   /** DefaultChunkRenderer.prepare HEAD (no render pass open): a new prepare epoch; is the direct encoding wanted this frame? */
   public static void onPrepareBegin() {
      prepareEpoch++;
      TerrainDrawStats.prepareEpochs++;
      directWanted = computeDirectWanted();
      if (directWanted) {
         prepareNow = System.currentTimeMillis();
         TerrainRegionTable.onPrepareBegin(prepareNow);
      }
   }

   private static boolean computeDirectWanted() {
      if (!TerrainDrawStats.mdiEnabled || !TerrainDrawStats.directEnabled || TerrainDrawStats.tripwireDisabled || TerrainDrawStats.irisActive) {
         return false;
      }
      if (!RenderSystem.isOnRenderThread()) {
         return false;
      }
      if (!probed) {
         probe();
      }
      return capabilityReason < 0 && directCapable;
   }

   /**
    * DefaultChunkRenderer.prepare, right before Sodium's batch.prepare(drawContext) copies the batch into its indirect ring: stamp
    * firstInstance (region id while the direct encoding is wanted, Sodium's own 0 otherwise, so the old paths see Sodium's exact bytes),
    * mark the batch prepared this epoch and make sure the region table describes the region.
    */
   public static void onPrepareBatch(RenderRegion region, MultiDrawBatch batch) {
      if (!(batch instanceof TerrainIndirectBatch ib)) {
         return;
      }
      ib.aeterna$setPreparedEpoch(prepareEpoch);
      int id = region.getId();
      boolean usable = directWanted && id >= 0 && id < TerrainMdiEncoding.TABLE_MAX_ENTRIES;
      stamp(ib, usable ? id : 0, batch.size);
      if (usable) {
         TerrainRegionTable.sync(region, id, prepareNow);
      }
   }

   /** Package-visible for the headless stamp test. Only commands that are not stamped with {@code want} yet are written. */
   static void stamp(TerrainIndirectBatch ib, int want, int size) {
      int cur = ib.aeterna$stamp();
      int done = ib.aeterna$stampedCount();
      if (cur == want) {
         // 0 = Sodium's constructor value for the whole capacity; put() never writes firstInstance
         if (want == 0 || size <= done) {
            return;
         }
         TerrainMdiEncoding.stampFirstInstance(ib.aeterna$commands(), done, size, want);
         TerrainDrawStats.stampWrites += size - done;
         ib.aeterna$setStamp(want, size);
         return;
      }
      int to = Math.max(done, size);
      TerrainMdiEncoding.stampFirstInstance(ib.aeterna$commands(), 0, to, want);
      TerrainDrawStats.stampWrites += to;
      TerrainDrawStats.stampRestamps++;
      ib.aeterna$setStamp(want, want == 0 ? 0 : to);
   }

   // ================================================================================================================ render entry

   /**
    * Cheap per-pass checks before Sodium's pipeline is even looked up. True = the MDI path may run ({@link #tryRender} next); false
    * after counting the fallback (Sodium's body is then timed from here). Opens the layer's GPU timestamp pair (P3).
    */
   public static boolean gateOrFallback(int passIndex, boolean indexed, @Nullable GpuBuffer sharedIndexBuffer, RenderPass pass) {
      long t0 = System.nanoTime();
      passStartNs = t0;
      TerrainGpuTimer.begin(pass, TerrainDrawStats.M_SODIUM, passIndex);
      int reason = gate(indexed, sharedIndexBuffer);
      if (reason >= 0) {
         fallback(passIndex, reason, t0);
         return false;
      }
      return true;
   }

   private static int gate(boolean indexed, @Nullable GpuBuffer sharedIndexBuffer) {
      if (!TerrainDrawStats.mdiEnabled) {
         return TerrainDrawStats.R_OFF;
      }
      if (TerrainDrawStats.tripwireDisabled) {
         return TerrainDrawStats.R_DISABLED_BY_TRIPWIRE;
      }
      if (!RenderSystem.isOnRenderThread()) {
         if (TerrainDrawStats.logAllowed()) {
            Aeterna.LOG.error("[TerrainDraw][Tripwire] kind=offThread thread={}", Thread.currentThread().getName());
         }
         return TerrainDrawStats.R_OFF_THREAD;
      }
      if (!probed) {
         probe();
      }
      if (capabilityReason >= 0) {
         return capabilityReason;
      }
      if (TerrainDrawStats.irisActive) {
         return TerrainDrawStats.R_IRIS;
      }
      if (!indexed && sharedIndexBuffer == null) {
         return TerrainDrawStats.R_NO_SHARED_INDEX;
      }
      return -1;
   }

   /**
    * DefaultChunkRenderer.render, where it reads shouldDraw (before its pipeline / uniforms / per-region loop). True = drawn here,
    * Sodium's body must see nothing to draw. False = Sodium draws the pass (reason counted).
    */
   public static boolean tryRender(
      int passIndex,
      RenderPipeline sodiumPipeline,
      ChunkRenderListIterable renderLists,
      TerrainRenderPass renderPass,
      CameraTransform camera,
      boolean indexedRenderingEnabled,
      RenderPass pass,
      GpuSampler terrainSampler,
      GpuBufferSlice uniformData,
      GpuBuffer sectionTimeInfo,
      @Nullable GpuBuffer sharedIndexBuffer,
      DrawContext drawContext
   ) {
      long t0 = passStartNs;
      boolean direct = TerrainDrawStats.directEnabled;
      if (direct && !directCapable) {
         TerrainDrawStats.directUnavailablePasses++;
         direct = false;
      }
      boolean indexed = renderPass.isTranslucent() && indexedRenderingEnabled;
      return direct
         ? renderDirect(passIndex, sodiumPipeline, renderLists, renderPass, camera, indexed, pass, terrainSampler, uniformData, sectionTimeInfo, sharedIndexBuffer, drawContext, t0)
         : renderCopy(passIndex, sodiumPipeline, renderLists, renderPass, camera, indexed, pass, terrainSampler, uniformData, sectionTimeInfo, sharedIndexBuffer, t0);
   }

   // ================================================================================================================ copy encoding

   private static boolean renderCopy(int passIndex, RenderPipeline sodiumPipeline, ChunkRenderListIterable renderLists, TerrainRenderPass renderPass,
                                     CameraTransform camera, boolean indexed, RenderPass pass, GpuSampler terrainSampler, GpuBufferSlice uniformData,
                                     GpuBuffer sectionTimeInfo, @Nullable GpuBuffer sharedIndexBuffer, long t0) {
      // B1: never throws; a failure marks the twin failed (not retried until a reload) and the pass goes to Sodium
      CompiledRenderPipeline compiled = TerrainMdiPipelines.compiled(sodiumPipeline, TerrainMdiPipelines.V_COPY);
      if (compiled == null) {
         return fallback(passIndex, TerrainMdiPipelines.lastMissReason, t0);
      }
      int regionCount;
      int commandCount;
      int groupCount;
      long pageOffset;
      long pageStride = TerrainMdiEncoding.alignUp(TerrainMdiEncoding.PAGE_BYTES, uboAlign);
      long cmdOffset;
      try {
         int reason = TerrainMdiValidation.pipeline(compiled);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         // 1. Sodium's loop, same order, same filters: which regions draw, with which batch and buffers (validated, B2/B3)
         int n = collect(renderLists, renderPass, camera, indexed, false, System.currentTimeMillis(), 0L);
         if (n < 0) {
            return invalid(passIndex, -1 - n, t0);
         }
         regionCount = n;
         commandCount = collectedCommands;
         if (regionCount == 0) {
            return emptyPass(passIndex, pass);
         }
         reason = passBindings(indexed, uniformData, sectionTimeInfo, sharedIndexBuffer, renderPass);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }

         // 2. ring space: pages (uniform-aligned) then commands
         int pages = TerrainMdiEncoding.pages(regionCount);
         long need = TerrainMdiEncoding.passBytes(regionCount, commandCount, uboAlign);
         reserve(need);
         pageOffset = TerrainMdiEncoding.alignUp(cursor, uboAlign);
         cmdOffset = pageOffset + pages * pageStride;
         reason = TerrainMdiValidation.indirectSlice(ringBuffer, cmdOffset, commandCount, TerrainDrawStats.R_INVALID_BINDING);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         cursor = cmdOffset + (long)commandCount * TerrainMdiEncoding.CMD_BYTES;
         TerrainDrawStats.ringBytes += cursor - pageOffset;

         // 3. slots + commands (Sodium's, unchanged, firstInstance = slot), then groups: a new draw only where the bound arena, the
         //    region page or the draw-count limit changes (TerrainMdiEncoding.plan)
         int cmd = 0;
         for (int i = 0; i < regionCount; i++) {
            int page = i / TerrainMdiEncoding.SLOTS_PER_PAGE;
            int slot = i - page * TerrainMdiEncoding.SLOTS_PER_PAGE;
            TerrainMdiEncoding.writeSlot(ringBase + pageOffset + page * pageStride, slot,
               offsets[i * 3], offsets[i * 3 + 1], offsets[i * 3 + 2], times[i], regions[i].getId());
            int k = cmdCounts[i];
            TerrainMdiEncoding.writeCommands(((io.github.aeterna.mixin.SodiumBatchCommandsAccessor)batches[i]).aeterna$commands(), formats[i], k,
               ringBase + cmdOffset + (long)cmd * TerrainMdiEncoding.CMD_BYTES, slot);
            cmd += k;
         }
         ensureGroupCapacity(TerrainMdiEncoding.maxGroups(regionCount, commandCount, maxDrawsPerCall));
         groupCount = TerrainMdiEncoding.plan(regionCount, geoms, indexes, cmdCounts, maxDrawsPerCall, gStart, gCount, gPage, gGeom, gIndex,
            TerrainDrawStats.splits);
         groupsUsed = Math.max(groupsUsed, groupCount);
         for (int g = 0; g < groupCount; g++) {
            gOffset[g] = cmdOffset + (long)gStart[g] * TerrainMdiEncoding.CMD_BYTES;
            gFirstCmd[g] = gStart[g];
         }
         TerrainDrawStats.mdiPageWrites[passIndex] += pages;
      } catch (Throwable t) {
         noteException("prepare", t);
         return fallback(passIndex, TerrainDrawStats.R_EXCEPTION, t0);
      }

      // 4. shadow: re-derive Sodium's draw list from its batches and compare with the bytes the GPU will read
      int every = TerrainDrawStats.shadowEveryFrames;
      if (every > 0 && GpuTextures.frame() % every == 0L) {
         shadowCheck(passIndex, regionCount, groupCount, pageOffset, pageStride, cmdOffset, indexed ? null : sharedIndexBuffer, camera);
      }

      // 5. submit: Sodium's pipeline-level state, then one indirect draw per group
      GpuBuffer rb = ringBuffer;
      return submit(passIndex, TerrainDrawStats.M_COPY, compiled, indexed, pass, renderPass, terrainSampler, uniformData, sectionTimeInfo,
         sharedIndexBuffer, regionCount, groupCount, commandCount, rb.slice(), pageOffset, pageStride, t0);
   }

   // ================================================================================================================ direct encoding (P1)

   private static boolean renderDirect(int passIndex, RenderPipeline sodiumPipeline, ChunkRenderListIterable renderLists, TerrainRenderPass renderPass,
                                       CameraTransform camera, boolean indexed, RenderPass pass, GpuSampler terrainSampler, GpuBufferSlice uniformData,
                                       GpuBuffer sectionTimeInfo, @Nullable GpuBuffer sharedIndexBuffer, DrawContext drawContext, long t0) {
      CompiledRenderPipeline compiled = TerrainMdiPipelines.compiled(sodiumPipeline, TerrainMdiPipelines.V_DIRECT);
      if (compiled == null) {
         return fallback(passIndex, TerrainMdiPipelines.lastMissReason, t0);
      }
      int regionCount;
      int commandCount;
      int groupCount;
      GpuBufferSlice sodiumRing;
      long ringAddr;
      long now;
      int nowRel;
      try {
         int reason = TerrainMdiValidation.pipeline(compiled);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         // Sodium's own indirect ring, as its VKIndirectDrawBatch.draw reads it (mappedView.slice().slice(offset, bytes))
         if (!(drawContext instanceof VKIndirectContext ctx) || ctx.mappedView == null) {
            TerrainMdiValidation.lastDetail = "draw context is not VK_INDIRECT / no mapped view";
            return invalid(passIndex, TerrainDrawStats.R_DIRECT_CONTEXT, t0);
         }
         sodiumRing = ctx.mappedView.slice();
         reason = TerrainMdiValidation.indirectSlice(sodiumRing.buffer(), sodiumRing.offset(), 1, TerrainDrawStats.R_DIRECT_CONTEXT);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         ringAddr = MemoryUtil.memAddress(ctx.mappedView.data());
         if (TerrainRegionTable.buffer() == null || TerrainRegionTable.base() == Long.MIN_VALUE) {
            TerrainMdiValidation.lastDetail = "region table not created yet (no prepare with the direct encoding wanted)";
            return invalid(passIndex, TerrainDrawStats.R_DIRECT_TABLE, t0);
         }
         now = System.currentTimeMillis();
         long rel = TerrainMdiEncoding.relMillis(now, TerrainRegionTable.base());
         if (rel == Long.MIN_VALUE) {
            return fallback(passIndex, TerrainDrawStats.R_TIME_OVERFLOW, t0);
         }
         nowRel = (int)rel;
         int n = collect(renderLists, renderPass, camera, indexed, true, now, sodiumRing.length());
         if (n < 0) {
            return invalid(passIndex, -1 - n, t0);
         }
         regionCount = n;
         commandCount = collectedCommands;
         if (regionCount == 0) {
            return emptyPass(passIndex, pass);
         }
         reason = TerrainMdiValidation.table(TerrainRegionTable.buffer(), collectedMaxId);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         reason = passBindings(indexed, uniformData, sectionTimeInfo, sharedIndexBuffer, renderPass);
         if (reason >= 0) {
            return invalid(passIndex, reason, t0);
         }
         ensureGroupCapacity(TerrainMdiEncoding.maxGroups(regionCount, commandCount, maxDrawsPerCall));
         groupCount = TerrainMdiEncoding.planDirect(regionCount, geoms, indexes, cmdCounts, ringOffs, maxDrawsPerCall, gOffset, gCount, gFirstCmd,
            gGeom, gIndex, TerrainDrawStats.splits);
         groupsUsed = Math.max(groupsUsed, groupCount);
         TerrainMdiEncoding.writePush(MemoryUtil.memAddress(PUSH), camera.intX, camera.intY, camera.intZ, nowRel);
         PUSH.clear();
      } catch (Throwable t) {
         noteException("prepareDirect", t);
         return fallback(passIndex, TerrainDrawStats.R_EXCEPTION, t0);
      }

      int every = TerrainDrawStats.shadowEveryFrames;
      if (every > 0 && GpuTextures.frame() % every == 0L) {
         shadowCheckDirect(passIndex, regionCount, groupCount, ringAddr, indexed ? null : sharedIndexBuffer, camera, now, nowRel);
      }
      return submit(passIndex, TerrainDrawStats.M_DIRECT, compiled, indexed, pass, renderPass, terrainSampler, uniformData, sectionTimeInfo,
         sharedIndexBuffer, regionCount, groupCount, commandCount, sodiumRing, 0L, 0L, t0);
   }

   // ================================================================================================================ shared steps

   /**
    * Sodium's loop, same order and filters, every binding validated (B2/B3). Returns the region count (commands in collectedCommands),
    * or -1 - reason. Fills the scratch arrays for the copy (format/time/offset) or direct (ring offset/id) encoding.
    */
   private static int collect(ChunkRenderListIterable renderLists, TerrainRenderPass renderPass, CameraTransform camera, boolean indexed,
                              boolean direct, long now, long sodiumRingLength) {
      int regionCount = 0;
      int commandCount = 0;
      int maxId = 0;
      Iterator<ChunkRenderList> it = renderLists.iterator(renderPass.isTranslucent());
      while (it.hasNext()) {
         RenderRegion region = it.next().getRegion();
         SectionRenderDataStorage storage = region.getStorage(renderPass);
         if (storage == null) {
            continue;
         }
         RenderRegion.DeviceResources resources = region.getResources();
         if (resources == null) {
            continue;
         }
         MultiDrawBatch batch = region.getCachedBatch(renderPass);
         if (batch.isEmpty()) {
            continue;
         }
         GpuBuffer geometry = resources.getGeometryBuffer();
         int reason = TerrainMdiValidation.geometry(geometry);
         if (reason >= 0) {
            return -1 - reason;
         }
         GpuBuffer index = null;
         if (indexed) {
            index = resources.getIndexBuffer();
            reason = TerrainMdiValidation.regionIndex(index);
            if (reason >= 0) {
               return -1 - reason;
            }
         }
         ensureRegionCapacity(regionCount + 1);
         if (direct) {
            if (!(batch instanceof TerrainIndirectBatch ib)) {
               return -1 - TerrainDrawStats.R_BATCH_TYPE;
            }
            if (ib.aeterna$preparedEpoch() != prepareEpoch) {
               return -1 - TerrainDrawStats.R_DIRECT_NOT_PREPARED;
            }
            int id = region.getId();
            if (id < 0 || id >= TerrainMdiEncoding.TABLE_MAX_ENTRIES) {
               return -1 - TerrainDrawStats.R_DIRECT_REGION_ID;
            }
            // id 0 = Sodium's own firstInstance: every command already holds it
            if (ib.aeterna$stamp() != id || (id != 0 && ib.aeterna$stampedCount() < batch.size)) {
               return -1 - TerrainDrawStats.R_DIRECT_STAMP;
            }
            if (!TerrainRegionTable.owns(id, region)) {
               return -1 - TerrainDrawStats.R_DIRECT_TABLE;
            }
            long off = ib.aeterna$ringOffset();
            if (off < 0L || (off & 3L) != 0L || off + (long)batch.size * TerrainMdiEncoding.CMD_BYTES > sodiumRingLength) {
               return -1 - TerrainDrawStats.R_DIRECT_RING_RANGE;
            }
            ringOffs[regionCount] = off;
            ids[regionCount] = id;
            maxId = Math.max(maxId, id);
         } else {
            int format;
            if (batch instanceof VKMultiDrawBatch) {
               format = TerrainMdiEncoding.FORMAT_MULTIDRAW_EXT;
            } else if (batch instanceof VKIndirectDrawBatch) {
               format = TerrainMdiEncoding.FORMAT_INDIRECT;
            } else {
               return -1 - TerrainDrawStats.R_BATCH_TYPE;
            }
            if (!(batch instanceof io.github.aeterna.mixin.SodiumBatchCommandsAccessor)) {
               return -1 - TerrainDrawStats.R_BATCH_TYPE;
            }
            long age = now - region.getCreationTime();
            if ((int)age != age) {
               return -1 - TerrainDrawStats.R_TIME_OVERFLOW;
            }
            formats[regionCount] = format;
            times[regionCount] = (int)age;
            // = DefaultChunkRenderer.getCameraTranslation: int subtraction, then the int -> float conversion
            offsets[regionCount * 3] = region.getOriginX() - camera.intX;
            offsets[regionCount * 3 + 1] = region.getOriginY() - camera.intY;
            offsets[regionCount * 3 + 2] = region.getOriginZ() - camera.intZ;
         }
         regions[regionCount] = region;
         batches[regionCount] = batch;
         geoms[regionCount] = geometry;
         indexes[regionCount] = index;
         cmdCounts[regionCount] = batch.size;
         commandCount += batch.size;
         regionCount++;
      }
      collectedCommands = commandCount;
      collectedMaxId = maxId;
      return regionCount;
   }

   private static int passBindings(boolean indexed, GpuBufferSlice uniformData, GpuBuffer sectionTimeInfo, @Nullable GpuBuffer sharedIndex,
                                   TerrainRenderPass renderPass) {
      GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
      GpuTextureView atlas = renderPass.getAtlas();
      return TerrainMdiValidation.passBindings(uniformData == null ? null : uniformData.buffer(), sectionTimeInfo, indexed, sharedIndex, lightmap, atlas);
   }

   /**
    * Records the pass. Everything bound here was validated, so a throw is a broken invariant: tripwire (MDI off until toggled), and
    * Sodium's own body resumes the pass from the first region whose draw was not issued (B2).
    */
   private static boolean submit(int passIndex, int mode, CompiledRenderPipeline compiled, boolean indexed, RenderPass pass, TerrainRenderPass renderPass,
                                 GpuSampler terrainSampler, GpuBufferSlice uniformData, GpuBuffer sectionTimeInfo, @Nullable GpuBuffer sharedIndexBuffer,
                                 int regionCount, int groupCount, int commandCount, GpuBufferSlice indirect, long pageOffset, long pageStride, long t0) {
      int binds = 0;
      int drawsIssued = 0;
      int g = 0;
      try {
         pass.setPipeline(compiled);
         binds++;
         if (!indexed) {
            pass.setIndexBuffer(sharedIndexBuffer, IndexType.INT);
            binds++;
         }
         pass.setUniform("u_Globals", uniformData);
         pass.setUniform("u_SectionTimeInfo", sectionTimeInfo);
         pass.setUniform("u_LightTex", Minecraft.getInstance().gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
         pass.setUniform("u_BlockTex", renderPass.getAtlas(), terrainSampler);
         binds += 4;
         if (mode == TerrainDrawStats.M_DIRECT) {
            pass.setUniform(TerrainMdiPipelines.TABLE_UNIFORM, TerrainRegionTable.buffer());
            pass.pushConstants(PUSH);
            binds += 2;
         }
         int boundPage = -1;
         GpuBuffer boundGeom = null;
         GpuBuffer boundIndex = null;
         for (g = 0; g < groupCount; g++) {
            if (mode == TerrainDrawStats.M_COPY && gPage[g] != boundPage) {
               boundPage = gPage[g];
               pass.setUniform(TerrainMdiPipelines.REGION_UNIFORM, ringBuffer.slice(pageOffset + boundPage * pageStride, TerrainMdiEncoding.PAGE_BYTES));
               binds++;
            }
            if (gGeom[g] != boundGeom) {
               boundGeom = (GpuBuffer)gGeom[g];
               pass.setVertexBuffer(0, vertexSlice(boundGeom));
               binds++;
            }
            // B3: validated non-null in collect(), so this always binds the region's own index arena
            if (indexed && gIndex[g] != boundIndex) {
               boundIndex = (GpuBuffer)gIndex[g];
               pass.setIndexBuffer(boundIndex, IndexType.INT);
               binds++;
            }
            pass.drawIndexedIndirect(indirect.slice(gOffset[g], (long)gCount[g] * TerrainMdiEncoding.CMD_BYTES), gCount[g]);
            drawsIssued++;
         }
      } catch (Throwable t) {
         midPassFailure(passIndex, mode, regionCount, groupCount, g, drawsIssued, t, t0);
         return false;
      }
      long ns = System.nanoTime() - t0;
      TerrainDrawStats.mdiPasses[passIndex]++;
      TerrainDrawStats.mdiDraws[passIndex] += groupCount;
      TerrainDrawStats.mdiCommands[passIndex] += commandCount;
      TerrainDrawStats.mdiRegions[passIndex] += regionCount;
      TerrainDrawStats.mdiBinds[passIndex] += binds;
      TerrainDrawStats.mdiNs[passIndex] += ns;
      if (mode == TerrainDrawStats.M_DIRECT) {
         TerrainDrawStats.directPasses[passIndex]++;
         TerrainDrawStats.directDraws[passIndex] += groupCount;
         TerrainDrawStats.directNs[passIndex] += ns;
      }
      TerrainDrawStats.lastFrameMdiDraws += groupCount;
      TerrainGpuTimer.relabel(mode);
      TerrainGpuTimer.end(pass);
      clearScratch(regionCount);
      return true;
   }

   private static void midPassFailure(int passIndex, int mode, int regionCount, int groupCount, int failedGroup, int drawsIssued, Throwable t, long t0) {
      TerrainDrawStats.tripwireDisabled = true;
      TerrainDrawStats.tripwireTrips++;
      tripCapabilities = TerrainDrawStats.capabilities;
      // the frames around a failed pass are not either arm's cost
      io.github.aeterna.prof.AbHarness.taint("terrainTripwire");
      noteException("submit", t);
      int resume = 0;
      boolean partial = false;
      if (drawsIssued > 0 && failedGroup < groupCount) {
         int rp = TerrainMdiEncoding.resumePoint(gFirstCmd[failedGroup], cmdCounts, regionCount);
         resume = rp >> 1;
         partial = (rp & 1) != 0;
         TerrainDrawStats.midPassFailures++;
         if (partial) {
            TerrainDrawStats.partialRegionRedraws++;
         }
      }
      Aeterna.LOG.error("[TerrainDraw][Tripwire] kind=submitFailed pass={} mode={} groups={} failedGroup={} drawsIssued={} resumeRegion={} partialRegion={} midPassTotal={}"
            + " -> MDI off until the renderer is rebuilt (world swap, F3+A), resources reload or the device capabilities change (never on a toggle);"
            + " Sodium draws the rest of this pass (regions before resumeRegion suppressed)",
         TerrainDrawStats.PASS_NAMES[passIndex], TerrainDrawStats.MODE_NAMES[mode], groupCount, failedGroup, drawsIssued, resume, partial,
         TerrainDrawStats.midPassFailures);
      fallback(passIndex, TerrainDrawStats.R_EXCEPTION, t0);
      resumeSuppress = resume;
   }

   /** Every batch emptied since prepare(): Sodium would bind its pipeline and draw nothing. */
   private static boolean emptyPass(int passIndex, RenderPass pass) {
      TerrainDrawStats.emptyPasses[passIndex]++;
      // nothing recorded between the timestamps: drop the pair instead of logging a zero sample under Sodium's mode
      TerrainGpuTimer.cancel();
      return true;
   }

   /** A pre-draw validation failed (B2): the whole pass goes to Sodium; the detail is logged rate-limited. */
   private static boolean invalid(int passIndex, int reason, long t0) {
      if (reason == TerrainDrawStats.R_INVALID_BINDING || reason == TerrainDrawStats.R_NO_REGION_INDEX) {
         TerrainDrawStats.lastInvalidBinding = TerrainDrawStats.PASS_NAMES[passIndex] + ": " + TerrainMdiValidation.lastDetail;
      }
      return fallback(passIndex, reason, t0);
   }

   private static boolean fallback(int passIndex, int reason, long t0) {
      if (reason >= 0) {
         TerrainDrawStats.noteFallback(passIndex, reason);
         if (reason != TerrainDrawStats.R_OFF && reason != TerrainDrawStats.R_COMPILING && TerrainDrawStats.logAllowed()) {
            Aeterna.LOG.warn("[TerrainDraw][Fallback] pass={} reason={} count={} detail={} pipelines={}", TerrainDrawStats.PASS_NAMES[passIndex],
               TerrainDrawStats.REASON_NAMES[reason], TerrainDrawStats.fallbacksByPass[passIndex][reason], TerrainMdiValidation.lastDetail,
               TerrainMdiPipelines.describe());
         }
      }
      clearScratch(regions.length);
      // Sodium's body is timed from here (the decision is part of its cost now)
      oldPass = passIndex;
      oldStartNs = t0;
      oldRegions = 0;
      oldCmds = 0L;
      resumeSuppress = 0;
      return false;
   }

   /** B6: no Sodium region / batch / arena buffer reference outlives the pass (a world swap must not keep them alive). */
   private static void clearScratch(int regionCount) {
      for (int i = 0; i < regionCount && i < regions.length && (regions[i] != null || batches[i] != null || geoms[i] != null); i++) {
         regions[i] = null;
         batches[i] = null;
         geoms[i] = null;
         indexes[i] = null;
      }
      for (int g = 0; g < groupsUsed; g++) {
         gGeom[g] = null;
         gIndex[g] = null;
      }
      groupsUsed = 0;
   }

   private static void noteException(String where, Throwable t) {
      TerrainDrawStats.exceptions++;
      TerrainDrawStats.lastException = where + ": " + t;
      if (TerrainDrawStats.logAllowed()) {
         Aeterna.LOG.error("[TerrainDraw][Exception] where={} total={}", where, TerrainDrawStats.exceptions, t);
      }
   }

   private static void probe() {
      probed = true;
      capabilityReason = -1;
      DrawBackend backend = DrawBackend.BACKEND;
      DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
      var f = info.features();
      var l = info.limits();
      uboAlign = Math.max(4, l.minUniformOffsetAlignment());
      maxDrawsPerCall = Math.max(1, l.maxDrawIndirectDrawCount());
      directCapable = backend == DrawBackend.VK_INDIRECT;
      if (backend == DrawBackend.OPENGL) {
         capabilityReason = TerrainDrawStats.R_GL_BACKEND;
      } else if (!f.drawIndirect() || !f.multiDrawIndirect() || !f.nonZeroFirstInstance() || !f.shaderDrawParameters()) {
         // B4: shaderDrawParameters is what makes RenderPearl define RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE (GlslCompiler);
         // without it both twins' vertex shaders #error. nonZeroFirstInstance = drawIndirectFirstInstance (firstInstance = slot / id).
         capabilityReason = TerrainDrawStats.R_DEVICE;
      } else if (info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues()) {
         capabilityReason = TerrainDrawStats.R_DEVICE_HINT;
      }
      TerrainDrawStats.capabilities = String.format(java.util.Locale.ROOT,
         "%s | %s %s | sodium %s | drawIndirect %b multiDrawIndirect %b firstInstance %b drawParams %b extMultiDraw %b | maxIndirect %d uboAlign %d | mdiHint %b -> %s | direct %s",
         info.backendName(), info.name(), info.driverInfo(), backend.getName(), f.drawIndirect(), f.multiDrawIndirect(), f.nonZeroFirstInstance(),
         f.shaderDrawParameters(), f.multiDrawDirectInterleaved(), l.maxDrawIndirectDrawCount(), l.minUniformOffsetAlignment(),
         info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues(), capabilityReason < 0 ? "supported" : TerrainDrawStats.REASON_NAMES[capabilityReason],
         directCapable ? "possible (VK_INDIRECT ring)" : "unavailable (needs Sodium's VK_INDIRECT backend; copy encoding runs)");
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Capability] {}", TerrainDrawStats.capabilities);
      }
      if (tripCapabilities != null && !tripCapabilities.equals(TerrainDrawStats.capabilities)) {
         clearTripwire("capabilitiesChanged");
      }
   }

   // capabilities string when the tripwire fired: a re-probe clears it only if the device changed
   private static @Nullable String tripCapabilities;

   /** The cause of a tripwire may be gone: MDI is tried again (logged and counted; a lasting cause trips it again, safely). */
   static void clearTripwire(String cause) {
      if (!TerrainDrawStats.tripwireDisabled) {
         return;
      }
      TerrainDrawStats.tripwireDisabled = false;
      TerrainDrawStats.tripwireClears++;
      TerrainDrawStats.tripwireLastClear = cause;
      tripCapabilities = null;
      Aeterna.LOG.warn("[TerrainDraw][Tripwire] kind=cleared cause={} trips={} clears={}", cause, TerrainDrawStats.tripwireTrips,
         TerrainDrawStats.tripwireClears);
   }

   /** The module's switch changed: re-probe (a tripwire clears only if the capabilities changed), allow GPU timing again; MDI off frees its GPU memory. */
   public static void reset(boolean mdiOn) {
      probed = false;
      TerrainGpuTimer.reset();
      if (!mdiOn) {
         closeRing();
         TerrainRegionTable.close();
      }
   }

   /** B6: DefaultChunkRenderer.delete (every Sodium renderer teardown: world swap, reload, disconnect). */
   public static void onRendererDeleted() {
      TerrainDrawStats.rendererDeletes++;
      clearTripwire("rendererDeleted");
      prepareEpoch++;
      TerrainRegionTable.clearOwners();
      clearScratch(regions.length);
      lastVertexBuffer = null;
      lastVertexSlice = null;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Lifecycle] kind=rendererDeleted total={} (region table owners + scratch references dropped; ring/table buffers kept for the next renderer)",
            TerrainDrawStats.rendererDeletes);
      }
   }

   /** B6: disconnect (no level): free every GPU resource this path holds (ring, region table, GPU timer pool). */
   public static void onDisconnect() {
      TerrainDrawStats.disconnectFrees++;
      closeRing();
      TerrainRegionTable.close();
      TerrainGpuTimer.close("disconnect");
      clearScratch(regions.length);
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Lifecycle] kind=disconnect total={} (ring, region table, GPU timer pool freed)", TerrainDrawStats.disconnectFrees);
      }
   }

   // ================================================================================================================ copy ring

   private static void reserve(long bytes) {
      if (ring != null && cursor + bytes <= ringSize) {
         lastUseFrame = GpuTextures.frame();
         return;
      }
      long initial = Math.max(1L, Tunables.terrainMdiRingInitialKb) * 1024L;
      long grown = ring == null ? initial : (long)(ringSize * Math.max(1.0, Tunables.terrainMdiRingGrowFactor));
      long size = TerrainMdiEncoding.alignUp(Math.max(grown, cursor + bytes), 4096L);
      if (ring != null) {
         // buffers already referenced by recorded draws stay alive: GpuBuffer.close defers destruction past this submission
         TerrainDrawStats.ringGrows++;
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[TerrainDraw][Ring] kind=grow fromKB={} toKB={} usedKB={} needKB={}", ringSize / 1024L, size / 1024L, cursor / 1024L, bytes / 1024L);
         }
         closeRing();
      }
      int intSize = (int)Math.min(Integer.MAX_VALUE, size);
      ring = new MappableRingBuffer(() -> "EngineerClient terrain MDI ring",
         GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_INDIRECT_PARAMETERS, intSize);
      ringSize = intSize;
      mapCurrent();
      lastUseFrame = GpuTextures.frame();
      if (cursor + bytes > ringSize) {
         throw new IllegalStateException("ring " + ringSize + " < " + bytes);
      }
   }

   private static void mapCurrent() {
      GpuBuffer b = ring.currentBuffer();
      ringBuffer = b;
      view = b.map(false, true);
      ringBase = MemoryUtil.memAddress(view.data());
      cursor = 0L;
   }

   private static void closeRing() {
      if (view != null) {
         view.close();
         view = null;
      }
      if (ring != null) {
         ring.close();
         ring = null;
      }
      ringBuffer = null;
      ringBase = 0L;
      ringSize = 0L;
      cursor = 0L;
      lastVertexBuffer = null;
      lastVertexSlice = null;
   }

   /** DefaultChunkRenderer.rotate (prepareRender, no render pass open): once per frame, the ring moves to its next fenced buffer. */
   public static void onSodiumRotate() {
      long frame = GpuTextures.frame();
      if (frame == rotatedFrame) {
         return;
      }
      if (rotatedFrame >= 0L && frame != rotatedFrame + 1L && lastUseFrame > rotatedFrame) {
         TerrainDrawStats.framesWithoutRotate += frame - rotatedFrame - 1L;
      }
      rotatedFrame = frame;
      lastVertexBuffer = null;
      lastVertexSlice = null;
      TerrainGpuTimer.rotate();
      if (cursor > TerrainDrawStats.ringMaxFrameBytes) {
         TerrainDrawStats.ringMaxFrameBytes = cursor;
      }
      TerrainDrawStats.lastFrameMdiDraws = 0;
      TerrainDrawStats.lastFrameOldDraws = 0;
      if (ring == null || cursor == 0L) {
         return;
      }
      view.close();
      view = null;
      ring.rotate();
      mapCurrent();
      TerrainDrawStats.ringRotations++;
   }

   private static GpuBufferSlice vertexSlice(GpuBuffer buffer) {
      if (buffer != lastVertexBuffer || lastVertexSlice == null) {
         lastVertexBuffer = buffer;
         lastVertexSlice = buffer.slice();
      }
      return lastVertexSlice;
   }

   private static void ensureRegionCapacity(int n) {
      if (n <= regions.length) {
         return;
      }
      int cap = Math.max(n, regions.length * 2);
      regions = java.util.Arrays.copyOf(regions, cap);
      batches = java.util.Arrays.copyOf(batches, cap);
      geoms = java.util.Arrays.copyOf(geoms, cap);
      indexes = java.util.Arrays.copyOf(indexes, cap);
      formats = java.util.Arrays.copyOf(formats, cap);
      cmdCounts = java.util.Arrays.copyOf(cmdCounts, cap);
      times = java.util.Arrays.copyOf(times, cap);
      offsets = java.util.Arrays.copyOf(offsets, cap * 3);
      ringOffs = java.util.Arrays.copyOf(ringOffs, cap);
      ids = java.util.Arrays.copyOf(ids, cap);
   }

   private static void ensureGroupCapacity(int n) {
      if (n <= gStart.length) {
         return;
      }
      int cap = Math.max(n, gStart.length * 2);
      gStart = java.util.Arrays.copyOf(gStart, cap);
      gCount = java.util.Arrays.copyOf(gCount, cap);
      gPage = java.util.Arrays.copyOf(gPage, cap);
      gOffset = java.util.Arrays.copyOf(gOffset, cap);
      gFirstCmd = java.util.Arrays.copyOf(gFirstCmd, cap);
      gGeom = java.util.Arrays.copyOf(gGeom, cap);
      gIndex = java.util.Arrays.copyOf(gIndex, cap);
   }

   // ================================================================================================================ shadow verification

   // copy encoding: Sodium's would-be draws (decoded from its own batches) vs. what the indirect buffer + pages hold
   private static void shadowCheck(int passIndex, int regionCount, int groupCount, long pageOffset, long pageStride, long cmdOffset,
                                   @Nullable GpuBuffer sharedIndex, CameraTransform camera) {
      long t0 = System.nanoTime();
      TerrainDrawStats.shadowChecks++;
      int g = 0;
      int cmd = 0;
      String mismatch = null;
      outer:
      for (int i = 0; i < regionCount; i++) {
         MultiDrawBatch batch = batches[i];
         long src = ((io.github.aeterna.mixin.SodiumBatchCommandsAccessor)batch).aeterna$commands();
         int format = formats[i];
         RenderRegion region = regions[i];
         // Sodium: setVertexBuffer(geometry), setIndexBuffer(region index | shared), push (offset, time, id), then its commands
         GpuBuffer expGeom = geoms[i];
         GpuBuffer expIndex = indexes[i] != null ? indexes[i] : sharedIndex;
         // recomputed here from the region and camera, as DefaultChunkRenderer.getCameraTranslation does
         int expX = Float.floatToRawIntBits((float)(region.getOriginX() - camera.intX));
         int expY = Float.floatToRawIntBits((float)(region.getOriginY() - camera.intY));
         int expZ = Float.floatToRawIntBits((float)(region.getOriginZ() - camera.intZ));
         for (int k = 0; k < batch.size; k++, cmd++) {
            while (g < groupCount && cmd >= gStart[g] + gCount[g]) {
               g++;
            }
            if (g >= groupCount || cmd < gStart[g]) {
               mismatch = "command " + cmd + " outside every group (groups " + groupCount + ")";
               break outer;
            }
            long c = ringBase + cmdOffset + (long)cmd * TerrainMdiEncoding.CMD_BYTES;
            int slot = TerrainMdiEncoding.cmdFirstInstance(c);
            long s = ringBase + pageOffset + gPage[g] * pageStride + (long)slot * TerrainMdiEncoding.SLOT_BYTES;
            Object actIndex = gIndex[g] != null ? gIndex[g] : sharedIndex;
            if (gGeom[g] != expGeom) {
               mismatch = "region " + region.getId() + " cmd " + k + ": vertex buffer differs";
            } else if (actIndex != expIndex) {
               mismatch = "region " + region.getId() + " cmd " + k + ": index buffer differs";
            } else if (TerrainMdiEncoding.cmdInstanceCount(c) != 1) {
               mismatch = "region " + region.getId() + " cmd " + k + ": instanceCount " + TerrainMdiEncoding.cmdInstanceCount(c);
            } else if (TerrainMdiEncoding.cmdIndexCount(c) != TerrainMdiEncoding.srcIndexCount(src, format, k)
               || TerrainMdiEncoding.cmdFirstIndex(c) != TerrainMdiEncoding.srcFirstIndex(src, format, k)
               || TerrainMdiEncoding.cmdVertexOffset(c) != TerrainMdiEncoding.srcVertexOffset(src, format, k)) {
               mismatch = String.format(java.util.Locale.ROOT, "region %d cmd %d: range (%d,%d,%d) vs sodium (%d,%d,%d)", region.getId(), k,
                  TerrainMdiEncoding.cmdIndexCount(c), TerrainMdiEncoding.cmdFirstIndex(c), TerrainMdiEncoding.cmdVertexOffset(c),
                  TerrainMdiEncoding.srcIndexCount(src, format, k), TerrainMdiEncoding.srcFirstIndex(src, format, k), TerrainMdiEncoding.srcVertexOffset(src, format, k));
            } else if (MemoryUtil.memGetInt(s + 16L) != region.getId()) {
               mismatch = "region " + region.getId() + " cmd " + k + ": slot " + slot + " holds region " + MemoryUtil.memGetInt(s + 16L);
            } else if (MemoryUtil.memGetInt(s) != expX || MemoryUtil.memGetInt(s + 4L) != expY || MemoryUtil.memGetInt(s + 8L) != expZ) {
               mismatch = String.format(java.util.Locale.ROOT, "region %d cmd %d: slot %d offset (%s,%s,%s) vs sodium (%s,%s,%s)", region.getId(), k, slot,
                  Float.intBitsToFloat(MemoryUtil.memGetInt(s)), Float.intBitsToFloat(MemoryUtil.memGetInt(s + 4L)), Float.intBitsToFloat(MemoryUtil.memGetInt(s + 8L)),
                  Float.intBitsToFloat(expX), Float.intBitsToFloat(expY), Float.intBitsToFloat(expZ));
            } else if (MemoryUtil.memGetInt(s + 12L) != times[i]) {
               mismatch = "region " + region.getId() + " cmd " + k + ": slot " + slot + " time " + MemoryUtil.memGetInt(s + 12L) + " vs " + times[i];
            }
            if (mismatch != null) {
               break outer;
            }
         }
      }
      if (mismatch == null && cmd != (groupCount == 0 ? 0 : gStart[groupCount - 1] + gCount[groupCount - 1])) {
         mismatch = "command total " + cmd + " vs groups end " + (gStart[groupCount - 1] + gCount[groupCount - 1]);
      }
      finishShadow(passIndex, TerrainDrawStats.M_COPY, regionCount, groupCount, cmd, t0, mismatch);
   }

   /**
    * Direct encoding (P1 shadow): for every command, what the GPU will read (Sodium's ring at the group's offset) vs. the old encoding's
    * inputs (Sodium's batch commands, Sodium's push-constant formula for this region and camera): same (indexCount, firstIndex,
    * vertexOffset), instanceCount 1, firstInstance = region id, the region table entry = the region's origin/creation, and the shader's
    * offset/time from table + push constants bit-equal to the 20 bytes Sodium would push.
    */
   private static void shadowCheckDirect(int passIndex, int regionCount, int groupCount, long ringAddr, @Nullable GpuBuffer sharedIndex,
                                         CameraTransform camera, long now, int nowRel) {
      long t0 = System.nanoTime();
      TerrainDrawStats.shadowChecks++;
      TerrainDrawStats.directShadowChecks++;
      int g = 0;
      int cmd = 0;
      String mismatch = null;
      outer:
      for (int i = 0; i < regionCount; i++) {
         MultiDrawBatch batch = batches[i];
         long src = ((TerrainIndirectBatch)batch).aeterna$commands();
         RenderRegion region = regions[i];
         int id = ids[i];
         long entry = TerrainRegionTable.mirrorEntry(id);
         if (entry == 0L) {
            mismatch = "region " + id + ": no table entry";
            break;
         }
         int ox = MemoryUtil.memGetInt(entry);
         int oy = MemoryUtil.memGetInt(entry + 4L);
         int oz = MemoryUtil.memGetInt(entry + 8L);
         int creationRel = MemoryUtil.memGetInt(entry + 12L);
         if (ox != region.getOriginX() || oy != region.getOriginY() || oz != region.getOriginZ()) {
            mismatch = String.format(java.util.Locale.ROOT, "region %d: table origin (%d,%d,%d) vs region (%d,%d,%d)", id, ox, oy, oz,
               region.getOriginX(), region.getOriginY(), region.getOriginZ());
            break;
         }
         if (TerrainMdiEncoding.directOffsetBits(ox, camera.intX) != TerrainMdiEncoding.sodiumOffsetBits(region.getOriginX(), camera.intX)
            || TerrainMdiEncoding.directOffsetBits(oy, camera.intY) != TerrainMdiEncoding.sodiumOffsetBits(region.getOriginY(), camera.intY)
            || TerrainMdiEncoding.directOffsetBits(oz, camera.intZ) != TerrainMdiEncoding.sodiumOffsetBits(region.getOriginZ(), camera.intZ)) {
            mismatch = "region " + id + ": shader offset bits differ from Sodium's push constants";
            break;
         }
         long sodiumTime = now - region.getCreationTime();
         if (TerrainMdiEncoding.directTime(nowRel, creationRel) != sodiumTime) {
            mismatch = "region " + id + ": shader time " + TerrainMdiEncoding.directTime(nowRel, creationRel) + " vs Sodium " + sodiumTime;
            break;
         }
         GpuBuffer expIndex = indexes[i] != null ? indexes[i] : sharedIndex;
         long regionAt = ringAddr + ringOffs[i];
         for (int k = 0; k < batch.size; k++, cmd++) {
            while (g < groupCount && cmd >= gFirstCmd[g] + gCount[g]) {
               g++;
            }
            if (g >= groupCount || cmd < gFirstCmd[g]) {
               mismatch = "command " + cmd + " outside every group (groups " + groupCount + ")";
               break outer;
            }
            long c = ringAddr + gOffset[g] + (long)(cmd - gFirstCmd[g]) * TerrainMdiEncoding.CMD_BYTES;
            Object actIndex = gIndex[g] != null ? gIndex[g] : sharedIndex;
            if (c != regionAt + (long)k * TerrainMdiEncoding.CMD_BYTES) {
               mismatch = "region " + id + " cmd " + k + ": group reads ring offset " + (c - ringAddr) + ", Sodium copied it to " + (ringOffs[i] + (long)k * TerrainMdiEncoding.CMD_BYTES);
            } else if (gGeom[g] != geoms[i]) {
               mismatch = "region " + id + " cmd " + k + ": vertex buffer differs";
            } else if (actIndex != expIndex) {
               mismatch = "region " + id + " cmd " + k + ": index buffer differs";
            } else if (TerrainMdiEncoding.cmdInstanceCount(c) != 1) {
               mismatch = "region " + id + " cmd " + k + ": instanceCount " + TerrainMdiEncoding.cmdInstanceCount(c);
            } else if (TerrainMdiEncoding.cmdFirstInstance(c) != id) {
               mismatch = "region " + id + " cmd " + k + ": firstInstance " + TerrainMdiEncoding.cmdFirstInstance(c);
            } else if (TerrainMdiEncoding.cmdIndexCount(c) != TerrainMdiEncoding.srcIndexCount(src, TerrainMdiEncoding.FORMAT_INDIRECT, k)
               || TerrainMdiEncoding.cmdFirstIndex(c) != TerrainMdiEncoding.srcFirstIndex(src, TerrainMdiEncoding.FORMAT_INDIRECT, k)
               || TerrainMdiEncoding.cmdVertexOffset(c) != TerrainMdiEncoding.srcVertexOffset(src, TerrainMdiEncoding.FORMAT_INDIRECT, k)) {
               mismatch = String.format(java.util.Locale.ROOT, "region %d cmd %d: ring (%d,%d,%d) vs batch (%d,%d,%d)", id, k,
                  TerrainMdiEncoding.cmdIndexCount(c), TerrainMdiEncoding.cmdFirstIndex(c), TerrainMdiEncoding.cmdVertexOffset(c),
                  TerrainMdiEncoding.srcIndexCount(src, TerrainMdiEncoding.FORMAT_INDIRECT, k), TerrainMdiEncoding.srcFirstIndex(src, TerrainMdiEncoding.FORMAT_INDIRECT, k),
                  TerrainMdiEncoding.srcVertexOffset(src, TerrainMdiEncoding.FORMAT_INDIRECT, k));
            }
            if (mismatch != null) {
               break outer;
            }
         }
      }
      if (mismatch == null && cmd != (groupCount == 0 ? 0 : gFirstCmd[groupCount - 1] + gCount[groupCount - 1])) {
         mismatch = "command total " + cmd + " vs groups end " + (gFirstCmd[groupCount - 1] + gCount[groupCount - 1]);
      }
      if (mismatch != null) {
         TerrainDrawStats.directShadowMismatches++;
      }
      finishShadow(passIndex, TerrainDrawStats.M_DIRECT, regionCount, groupCount, cmd, t0, mismatch);
   }

   private static void finishShadow(int passIndex, int mode, int regionCount, int groupCount, int cmd, long t0, @Nullable String mismatch) {
      TerrainDrawStats.shadowCommands += cmd;
      long ns = System.nanoTime() - t0;
      TerrainDrawStats.shadowNs += ns;
      if (mismatch != null) {
         TerrainDrawStats.shadowMismatches++;
         TerrainDrawStats.lastShadowMismatch = TerrainDrawStats.PASS_NAMES[passIndex] + "/" + TerrainDrawStats.MODE_NAMES[mode] + ": " + mismatch;
         if (TerrainDrawStats.logAllowed()) {
            Aeterna.LOG.error("[TerrainDraw][Shadow] kind=mismatch pass={} mode={} regions={} groups={} detail={} total={}", TerrainDrawStats.PASS_NAMES[passIndex],
               TerrainDrawStats.MODE_NAMES[mode], regionCount, groupCount, mismatch, TerrainDrawStats.shadowMismatches);
         }
      } else if (io.github.aeterna.Tunables.devLogging && TerrainDrawStats.logAllowed() && TerrainDrawStats.shadowChecks <= 6L) {
         Aeterna.LOG.info("[TerrainDraw][Shadow] kind=ok pass={} mode={} regions={} groups={} commands={} us={}", TerrainDrawStats.PASS_NAMES[passIndex],
            TerrainDrawStats.MODE_NAMES[mode], regionCount, groupCount, cmd, ns / 1000L);
      }
   }

   // ================================================================================================================ old path instrumentation

   /**
    * MultiDrawBatch.draw in Sodium's body (only reached when this path fell back). False = suppressed: after a mid-pass MDI failure the
    * first regions were already drawn by MDI (B2 resume), so Sodium must not draw them again.
    */
   public static boolean noteOldDraw(MultiDrawBatch batch) {
      if (resumeSuppress > 0) {
         resumeSuppress--;
         TerrainDrawStats.resumedSuppressedDraws++;
         return false;
      }
      oldRegions++;
      oldCmds += batch.size;
      return true;
   }

   public static void noteOldEnd(boolean indexed, RenderPass pass) {
      if (resumeSuppress != 0) {
         Aeterna.LOG.error("[TerrainDraw][Tripwire] kind=resumeMismatch left={} -> Sodium's loop drew fewer regions than MDI had collected", resumeSuppress);
         resumeSuppress = 0;
      }
      TerrainGpuTimer.end(pass);
      int p = oldPass;
      if (p < 0) {
         return;
      }
      oldPass = -1;
      TerrainDrawStats.oldPasses[p]++;
      TerrainDrawStats.oldDraws[p] += oldRegions;
      TerrainDrawStats.oldCommands[p] += oldCmds;
      // DefaultChunkRenderer.render: setPipeline + (shared index) + 4 setUniform, then per region setVertexBuffer + pushConstants (+ setIndexBuffer)
      TerrainDrawStats.oldBinds[p] += 5L + (indexed ? 0L : 1L) + (long)oldRegions * (indexed ? 3L : 2L);
      TerrainDrawStats.oldNs[p] += System.nanoTime() - oldStartNs;
      TerrainDrawStats.lastFrameOldDraws += oldRegions;
   }
}
