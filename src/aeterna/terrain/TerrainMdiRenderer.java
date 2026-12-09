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
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import io.github.aeterna.gpu.GpuTextures;
import java.util.Iterator;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch;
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
 * in the same order (translucent: Sodium's reversed back-to-front region order, per-region index order untouched). Each region's
 * commands are copied unchanged into one indirect buffer with firstInstance = the region's slot; the slot holds the 20 bytes Sodium
 * pushed as constants. Consecutive regions that share their arena buffers (geometry, and index for indexed translucent) are one draw;
 * a change of arena starts a new draw in place, so the GPU sees the same draws in the same order.
 *
 * Any unsupported situation sends the pass back to Sodium's own code for that frame (counted per reason, never a crash).
 */
public final class TerrainMdiRenderer {
   private TerrainMdiRenderer() {
   }

   /** Returned for Sodium's shouldDraw array when this path drew the pass: Sodium's body sees "nothing to draw". */
   public static final boolean[] HANDLED = new boolean[DefaultTerrainRenderPasses.ALL.length];

   // --- capability probe (once)
   private static boolean probed;
   private static int capabilityReason;
   private static int uboAlign = 256;
   private static int maxDrawsPerCall = 65535;

   // --- ring: region pages + indirect commands of every MDI pass of a frame (3 buffers, fenced per frame)
   private static @Nullable MappableRingBuffer ring;
   private static GpuBufferSlice.@Nullable MappedView view;
   private static @Nullable GpuBuffer ringBuffer;
   private static long ringBase;
   private static long ringSize;
   private static long cursor;
   private static long rotatedFrame = -1L;
   private static long lastUseFrame = -1L;

   // --- per pass scratch (grown, never shrunk)
   private static RenderRegion[] regions = new RenderRegion[64];
   private static MultiDrawBatch[] batches = new MultiDrawBatch[64];
   private static GpuBuffer[] geoms = new GpuBuffer[64];
   private static @Nullable GpuBuffer[] indexes = new GpuBuffer[64];
   private static int[] formats = new int[64];
   private static int[] cmdCounts = new int[64];
   private static int[] times = new int[64];
   private static float[] offsets = new float[64 * 3];
   private static int[] gStart = new int[16];
   private static int[] gCount = new int[16];
   private static int[] gPage = new int[16];
   private static Object[] gGeom = new Object[16];
   private static @Nullable Object[] gIndex = new Object[16];
   private static @Nullable GpuBuffer lastVertexBuffer;
   private static @Nullable GpuBufferSlice lastVertexSlice;

   // --- old path measurement (DefaultChunkRenderer.render body)
   private static int oldPass = -1;
   private static long oldStartNs;
   private static int oldRegions;
   private static long oldCmds;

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
      @Nullable GpuBuffer sharedIndexBuffer
   ) {
      long t0 = passStartNs;
      CompiledRenderPipeline compiled = TerrainMdiPipelines.compiled(sodiumPipeline);
      if (compiled == null) {
         return fallback(passIndex, TerrainMdiPipelines.lastMissReason, t0);
      }
      boolean indexed = renderPass.isTranslucent() && indexedRenderingEnabled;
      int regionCount;
      int commandCount;
      int groupCount;
      long pageOffset;
      long pageStride = TerrainMdiEncoding.alignUp(TerrainMdiEncoding.PAGE_BYTES, uboAlign);
      long cmdOffset;
      try {
         // 1. Sodium's loop, same order, same filters: which regions draw, with which batch and buffers
         regionCount = 0;
         commandCount = 0;
         long now = System.currentTimeMillis();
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
            int format;
            if (batch instanceof VKMultiDrawBatch) {
               format = TerrainMdiEncoding.FORMAT_MULTIDRAW_EXT;
            } else if (batch instanceof VKIndirectDrawBatch) {
               format = TerrainMdiEncoding.FORMAT_INDIRECT;
            } else {
               return fallback(passIndex, TerrainDrawStats.R_BATCH_TYPE, t0);
            }
            if (!(batch instanceof io.github.aeterna.mixin.SodiumBatchCommandsAccessor)) {
               return fallback(passIndex, TerrainDrawStats.R_BATCH_TYPE, t0);
            }
            long age = now - region.getCreationTime();
            if ((int)age != age) {
               return fallback(passIndex, TerrainDrawStats.R_TIME_OVERFLOW, t0);
            }
            ensureRegionCapacity(regionCount + 1);
            regions[regionCount] = region;
            batches[regionCount] = batch;
            geoms[regionCount] = resources.getGeometryBuffer();
            indexes[regionCount] = indexed ? resources.getIndexBuffer() : null;
            formats[regionCount] = format;
            times[regionCount] = (int)age;
            // = DefaultChunkRenderer.getCameraTranslation: int subtraction, then the int -> float conversion
            offsets[regionCount * 3] = region.getOriginX() - camera.intX;
            offsets[regionCount * 3 + 1] = region.getOriginY() - camera.intY;
            offsets[regionCount * 3 + 2] = region.getOriginZ() - camera.intZ;
            cmdCounts[regionCount] = batch.size;
            commandCount += batch.size;
            regionCount++;
         }
         if (regionCount == 0) {
            // every batch emptied since prepare(): Sodium would bind its pipeline and draw nothing
            TerrainDrawStats.emptyPasses[passIndex]++;
            return true;
         }

         // 2. ring space: pages (uniform-aligned) then commands
         int pages = TerrainMdiEncoding.pages(regionCount);
         long need = TerrainMdiEncoding.passBytes(regionCount, commandCount, uboAlign);
         reserve(need);
         pageOffset = TerrainMdiEncoding.alignUp(cursor, uboAlign);
         cmdOffset = pageOffset + pages * pageStride;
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
            int n = cmdCounts[i];
            TerrainMdiEncoding.writeCommands(((io.github.aeterna.mixin.SodiumBatchCommandsAccessor)batches[i]).aeterna$commands(), formats[i], n,
               ringBase + cmdOffset + (long)cmd * TerrainMdiEncoding.CMD_BYTES, slot);
            cmd += n;
         }
         ensureGroupCapacity(TerrainMdiEncoding.maxGroups(regionCount, commandCount, maxDrawsPerCall));
         groupCount = TerrainMdiEncoding.plan(regionCount, geoms, indexes, cmdCounts, maxDrawsPerCall, gStart, gCount, gPage, gGeom, gIndex,
            TerrainDrawStats.splits);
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
      int binds = 0;
      try {
         GpuBuffer rb = ringBuffer;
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
         int boundPage = -1;
         GpuBuffer boundGeom = null;
         GpuBuffer boundIndex = null;
         for (int g = 0; g < groupCount; g++) {
            if (gPage[g] != boundPage) {
               boundPage = gPage[g];
               pass.setUniform(TerrainMdiPipelines.REGION_UNIFORM, rb.slice(pageOffset + boundPage * pageStride, TerrainMdiEncoding.PAGE_BYTES));
               binds++;
            }
            if (gGeom[g] != boundGeom) {
               boundGeom = (GpuBuffer)gGeom[g];
               pass.setVertexBuffer(0, vertexSlice(boundGeom));
               binds++;
            }
            if (indexed && gIndex[g] != boundIndex) {
               boundIndex = (GpuBuffer)gIndex[g];
               pass.setIndexBuffer(boundIndex, IndexType.INT);
               binds++;
            }
            pass.drawIndexedIndirect(rb.slice(cmdOffset + (long)gStart[g] * TerrainMdiEncoding.CMD_BYTES, (long)gCount[g] * TerrainMdiEncoding.CMD_BYTES), gCount[g]);
         }
      } catch (Throwable t) {
         // state of the pass is unknown: never retry this session's MDI, let Sodium (re)draw this pass now
         TerrainDrawStats.tripwireDisabled = true;
         noteException("submit", t);
         Aeterna.LOG.error("[TerrainDraw][Tripwire] kind=submitFailed pass={} groups={} -> MDI disabled until Terrain Draw is toggled; Sodium redraws this pass",
            TerrainDrawStats.PASS_NAMES[passIndex], groupCount);
         return fallback(passIndex, TerrainDrawStats.R_EXCEPTION, t0);
      }
      long ns = System.nanoTime() - t0;
      TerrainDrawStats.mdiPasses[passIndex]++;
      TerrainDrawStats.mdiDraws[passIndex] += groupCount;
      TerrainDrawStats.mdiCommands[passIndex] += commandCount;
      TerrainDrawStats.mdiRegions[passIndex] += regionCount;
      TerrainDrawStats.mdiBinds[passIndex] += binds;
      TerrainDrawStats.mdiNs[passIndex] += ns;
      TerrainDrawStats.lastFrameMdiDraws += groupCount;
      for (int i = 0; i < regionCount; i++) {
         regions[i] = null;
         batches[i] = null;
         geoms[i] = null;
         indexes[i] = null;
      }
      return true;
   }

   /**
    * Cheap per-pass checks before Sodium's pipeline is even looked up. True = the MDI path may run ({@link #tryRender} next); false
    * after counting the fallback (Sodium's body is then timed from here).
    */
   public static boolean gateOrFallback(int passIndex, boolean indexed, @Nullable GpuBuffer sharedIndexBuffer) {
      long t0 = System.nanoTime();
      passStartNs = t0;
      int reason = gate(indexed, sharedIndexBuffer);
      if (reason >= 0) {
         fallback(passIndex, reason, t0);
         return false;
      }
      return true;
   }

   private static long passStartNs;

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

   private static boolean fallback(int passIndex, int reason, long t0) {
      if (reason >= 0) {
         TerrainDrawStats.noteFallback(passIndex, reason);
         if (reason != TerrainDrawStats.R_OFF && reason != TerrainDrawStats.R_COMPILING && TerrainDrawStats.logAllowed()) {
            Aeterna.LOG.warn("[TerrainDraw][Fallback] pass={} reason={} count={} pipelines={}", TerrainDrawStats.PASS_NAMES[passIndex],
               TerrainDrawStats.REASON_NAMES[reason], TerrainDrawStats.fallbacksByPass[passIndex][reason], TerrainMdiPipelines.describe());
         }
      }
      for (int i = 0; i < regions.length && regions[i] != null; i++) {
         regions[i] = null;
         batches[i] = null;
         geoms[i] = null;
         indexes[i] = null;
      }
      // Sodium's body is timed from here (the decision is part of its cost now)
      oldPass = passIndex;
      oldStartNs = t0;
      oldRegions = 0;
      oldCmds = 0L;
      return false;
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
      if (backend == DrawBackend.OPENGL) {
         capabilityReason = TerrainDrawStats.R_GL_BACKEND;
      } else if (!f.drawIndirect() || !f.multiDrawIndirect() || !f.nonZeroFirstInstance()) {
         capabilityReason = TerrainDrawStats.R_DEVICE;
      } else if (info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues()) {
         capabilityReason = TerrainDrawStats.R_DEVICE_HINT;
      }
      TerrainDrawStats.capabilities = String.format(java.util.Locale.ROOT,
         "%s | %s %s | sodium %s | drawIndirect %b multiDrawIndirect %b firstInstance %b drawParams %b extMultiDraw %b | maxIndirect %d uboAlign %d | mdiHint %b -> %s",
         info.backendName(), info.name(), info.driverInfo(), backend.getName(), f.drawIndirect(), f.multiDrawIndirect(), f.nonZeroFirstInstance(),
         f.shaderDrawParameters(), f.multiDrawDirectInterleaved(), l.maxDrawIndirectDrawCount(), l.minUniformOffsetAlignment(),
         info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues(), capabilityReason < 0 ? "supported" : TerrainDrawStats.REASON_NAMES[capabilityReason]);
      Aeterna.LOG.info("[TerrainDraw][Capability] {}", TerrainDrawStats.capabilities);
   }

   /** The module's switch changed: re-probe and clear the tripwire. */
   public static void reset() {
      probed = false;
      TerrainDrawStats.tripwireDisabled = false;
   }

   // --- ring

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
         Aeterna.LOG.info("[TerrainDraw][Ring] kind=grow fromKB={} toKB={} usedKB={} needKB={}", ringSize / 1024L, size / 1024L, cursor / 1024L, bytes / 1024L);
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
   }

   private static void ensureGroupCapacity(int n) {
      if (n <= gStart.length) {
         return;
      }
      int cap = Math.max(n, gStart.length * 2);
      gStart = java.util.Arrays.copyOf(gStart, cap);
      gCount = java.util.Arrays.copyOf(gCount, cap);
      gPage = java.util.Arrays.copyOf(gPage, cap);
      gGeom = java.util.Arrays.copyOf(gGeom, cap);
      gIndex = java.util.Arrays.copyOf(gIndex, cap);
   }

   // --- shadow verification: Sodium's would-be draws (decoded from its own batches) vs. what the indirect buffer + pages hold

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
      TerrainDrawStats.shadowCommands += cmd;
      long ns = System.nanoTime() - t0;
      TerrainDrawStats.shadowNs += ns;
      if (mismatch != null) {
         TerrainDrawStats.shadowMismatches++;
         TerrainDrawStats.lastShadowMismatch = TerrainDrawStats.PASS_NAMES[passIndex] + ": " + mismatch;
         Aeterna.LOG.error("[TerrainDraw][Shadow] kind=mismatch pass={} regions={} groups={} detail={} total={}", TerrainDrawStats.PASS_NAMES[passIndex],
            regionCount, groupCount, mismatch, TerrainDrawStats.shadowMismatches);
      } else if (TerrainDrawStats.logAllowed() && TerrainDrawStats.shadowChecks <= 3L) {
         Aeterna.LOG.info("[TerrainDraw][Shadow] kind=ok pass={} regions={} groups={} commands={} us={}", TerrainDrawStats.PASS_NAMES[passIndex],
            regionCount, groupCount, cmd, ns / 1000L);
      }
   }

   // --- old path instrumentation (DefaultChunkRenderer.render body, only reached when this path fell back)

   public static void noteOldDraw(MultiDrawBatch batch) {
      oldRegions++;
      oldCmds += batch.size;
   }

   public static void noteOldEnd(boolean indexed) {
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
