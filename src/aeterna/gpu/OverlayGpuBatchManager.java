package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * Retained world-space overlays (EngineerClient boxes, lines, tracers). Modelled on HologramGpuBatchManager.
 *
 * Static layers: tessellated once per content change (owner's zero-alloc key) into vertices relative to an integer origin,
 * uploaded once through GpuVertexSlabPool, drawn every frame inside PreparedFrame with only one DynamicTransforms write per
 * layer: ModelViewMat = camera rotation (+ the source render type's layering), ModelOffset = origin - camera (the overlay
 * shaders add it before projecting, so fog/line widths see camera-relative positions exactly like the old CPU path),
 * ColorModulator = per-layer tint, TextureMat column 3 = tracer start (camera-relative look point).
 *
 * Entity-following boxes: one unit cube per variant, instanced with a 32-byte record (min, size, rgba, width) per box per frame.
 *
 * Variant v = V_LINE | V_DEPTH | V_OPAQUE (same bits as BoxBatch kinds): one old-path RenderType each; its phase comes from
 * GpuPassPhase.classify (depth) or SEE_THROUGH (no depth: old path drew those through NoDepthSubmit in the see-through pass).
 * Render thread only.
 */
public final class OverlayGpuBatchManager {
   public static final int VARIANTS = 8;
   public static final int V_LINE = 1;
   public static final int V_DEPTH = 2;
   public static final int V_OPAQUE = 4;

   public static final int INSTANCE_STRIDE = 32;
   public static final VertexFormat INSTANCE_FORMAT = VertexFormat.builder(1)
      .addAttribute("InstMin", com.mojang.renderpearl.api.GpuFormat.RGB32_FLOAT)
      .addAttribute("InstSize", com.mojang.renderpearl.api.GpuFormat.RGB32_FLOAT)
      .addAttribute("InstColor", com.mojang.renderpearl.api.GpuFormat.RGBA8_UNORM)
      .addAttribute("InstWidth", com.mojang.renderpearl.api.GpuFormat.R32_FLOAT)
      .build();

   // Why something can't take the GPU path this frame (owner then draws it on the old CPU path). Index into REFUSAL_NAMES.
   public static final int R_NONE = 0;
   public static final int R_DISABLED = 1;
   public static final int R_UNREGISTERED = 2;
   public static final int R_PIPELINE = 3;
   public static final int R_CLASSIC_SORT = 4;
   public static final int R_STALE = 5;
   public static final int R_NO_FRAME = 6;
   public static final int R_AUTO_OFF = 7;
   public static final int R_OFF_THREAD = 8;
   public static final int R_TINT_OPAQUE = 9;
   public static final int R_NO_INSTANCING = 10;
   public static final int R_UPLOAD_FAIL = 11;
   public static final int REASON_COUNT = 12;
   public static final String[] REFUSAL_NAMES = {
      "none", "disabled", "unregistered", "pipeline", "classicSort", "stale", "noFrame", "autoOff", "offThread", "tintOpaque",
      "noInstancing", "uploadFail"
   };

   private static final Logger LOG = LoggerFactory.getLogger("Aeterna/Overlay");
   private static final int MAX_MODIFIERS = 4;
   private static final Variant[] VARIANT = new Variant[VARIANTS];
   // distinct layering modifiers of the source render types; slot 0 = none
   private static final List<@Nullable Consumer<Matrix4f>> MODIFIERS = new ArrayList<>(MAX_MODIFIERS);

   static {
      MODIFIERS.add(null);
   }

   private static final List<Layer> LIVE_LAYERS = new ArrayList<>(64);
   private static final List<Layer> FRAME_LAYERS = new ArrayList<>(64);

   // per-frame instances (relative to the frame origin = camera block)
   private static final ByteBuffer[] INST_STAGE = new ByteBuffer[VARIANTS];
   private static final int[] INST_COUNT = new int[VARIANTS];
   private static final int[] INST_OFFSET = new int[VARIANTS];
   private static final @Nullable GpuBufferSlice[] INST_SLICE = new GpuBufferSlice[VARIANTS];
   private static final int[] INST_TRANSFORM = new int[MAX_MODIFIERS];
   private static final @Nullable GpuBufferSlice[] INST_FRAME_TRANSFORMS = new GpuBufferSlice[MAX_MODIFIERS];
   private static @Nullable Object instAlloc;
   private static @Nullable ByteBuffer instUpload;

   // unit cubes (instancing): CPU bytes from the tessellator, uploaded lazily (re-uploaded after a pool close)
   private static @Nullable ByteBuffer lineCubeBytes;
   private static @Nullable ByteBuffer quadCubeBytes;
   private static int lineCubeVertices;
   private static int quadCubeVertices;
   private static @Nullable Object cubeAlloc;
   private static @Nullable GpuBufferSlice lineCubeSlice;
   private static @Nullable GpuBufferSlice quadCubeSlice;

   // pooled DynamicTransforms records (mutable matrices inside immutable records; rewritten every frame, never mid-frame)
   private static TSlot[] tslots = new TSlot[0];
   private static DynamicGpuData.Transform[] exactTransforms = new DynamicGpuData.Transform[0];

   private static @Nullable Object activeLevel;
   private static int epoch;
   private static int pipelineEpoch;
   private static int frameId;
   // GameRenderer.render frame (GpuTextures.frame) of the last beginFrame / prepareFrame: queued state never outlives its frame
   private static long beginRenderFrame = -1L;
   private static long preparedRenderFrame = -2L;
   private static boolean frameOpen;
   private static boolean preparedThisFrame;
   private static boolean improvedTransparency;
   private static double camX;
   private static double camY;
   private static double camZ;
   private static float lookX;
   private static float lookY;
   private static float lookZ;
   private static int originX;
   private static int originY;
   private static int originZ;
   private static int queuedPhaseMask;
   private static int executedPhaseMask;
   private static int lastQueuedMask;
   private static int lastExecutedMask;
   private static boolean lastPrepared;
   private static int consecutiveUndrawn;

   // switches (World Overlays module)
   public static volatile boolean enabled = true;
   public static volatile boolean instancingEnabled = true;
   // frames in a row with queued-but-never-executed phases before the GPU path turns itself off (guessed; module setting + overlay)
   public static volatile int autoOffAfterUndrawnFrames = 3;
   public static volatile boolean autoOff;
   // tripwire log lines per kind per second (guessed; module setting "Log Lines/s" + overlay); the rest counted in tripLogsSuppressed
   public static volatile int logsPerSecond = 20;
   private static final int LOG_KINDS = 6;
   private static final int LOG_UNDRAWN = 0;
   private static final int LOG_STALE_QUEUED = 1;
   private static final int LOG_STALE_FRAME = 2;
   private static final int LOG_STALE_DRAW = 3;
   private static final int LOG_UPLOAD = 4;
   private static final int LOG_OFF_THREAD = 5;
   private static final int[] LOG_USED = new int[LOG_KINDS];
   private static long logWindowNs;
   public static long tripLogsSuppressed;
   // scratch/staging buffer reallocations (initial sizes are structural, not tuning: their only effect is how often this grows)
   public static long bufferGrows;

   // stats (monotonic; readers diff windows)
   public static long frames;
   public static long framesWithDraws;
   public static long uploads;
   public static long uploadBytes;
   public static long drawCalls;
   public static long instanceDraws;
   public static long instances;
   public static long instanceBytes;
   public static long transformsWritten;
   public static long layersQueued;
   public static long worldSwaps;
   public static long clears;
   public static long freedBytes;
   public static long releases;
   public static final long[] REFUSALS = new long[REASON_COUNT];
   // tripwires
   public static long tripStaleQueued;
   public static long tripStaleAtDraw;
   public static long tripUndrawnFrames;
   public static long tripUploadFailures;
   public static long tripOffThread;
   public static long tripDuplicateQueue;
   public static long tripMissingPipelineAtDraw;
   public static long tripTransformFailures;
   public static long tripStaleFrame;
   public static int lastUndrawnMask;
   // warmup: first resolution of each overlay pipeline after a pipeline cache change
   public static long warmupPipelines;
   public static long warmupNsTotal;
   public static long warmupNsMax;
   public static @Nullable String warmupSlowest;
   public static int retainedBytes;

   private OverlayGpuBatchManager() {
   }

   /**
    * GPU memory + thread seam: GpuVertexSlabPool in game, a recording fake in headless tests (world-swap / tripwire bookkeeping).
    * Handles are opaque (GpuVertexSlabPool.Allocation in game).
    */
   public interface Backend {
      Object allocate(String pool, int bytes);

      void write(Object handle, ByteBuffer data, int bytes);

      @Nullable GpuBufferSlice slice(Object handle, int offset, int length);

      void release(Object handle);

      boolean isClosed(Object handle);

      boolean onRenderThread();
   }

   static final class SlabBackend implements Backend {
      @Override
      public Object allocate(String pool, int bytes) {
         return GpuVertexSlabPool.allocate(pool, bytes);
      }

      @Override
      public void write(Object handle, ByteBuffer data, int bytes) {
         GpuVertexSlabPool.Allocation alloc = (GpuVertexSlabPool.Allocation)handle;
         data.position(0).limit(bytes);
         RenderSystem.getDevice().createCommandEncoder().writeToBuffer(alloc.slice(0, bytes), data);
      }

      @Override
      public GpuBufferSlice slice(Object handle, int offset, int length) {
         return ((GpuVertexSlabPool.Allocation)handle).slice(offset, length);
      }

      @Override
      public void release(Object handle) {
         ((GpuVertexSlabPool.Allocation)handle).release();
      }

      @Override
      public boolean isClosed(Object handle) {
         return ((GpuVertexSlabPool.Allocation)handle).isClosed();
      }

      @Override
      public boolean onRenderThread() {
         return RenderSystem.isOnRenderThread();
      }
   }

   static Backend backend = new SlabBackend();

   // per-kind per-second budget for tripwire lines (a broken invariant can fire every frame at thousands of fps)
   private static boolean logAllowed(int kind) {
      long now = System.nanoTime();
      if (now - logWindowNs >= 1_000_000_000L) {
         logWindowNs = now;
         java.util.Arrays.fill(LOG_USED, 0);
      }
      if (LOG_USED[kind] < logsPerSecond) {
         LOG_USED[kind]++;
         return true;
      }
      tripLogsSuppressed++;
      return false;
   }

   // -- registration (client init, before the first resource reload so the pipelines are precompiled)

   public static void registerVariant(
      int v,
      RenderType source,
      RenderPipeline retained,
      @Nullable OitPipelineSet retainedOit,
      @Nullable RenderPipeline instanced,
      @Nullable OitPipelineSet instancedOit,
      boolean seeThrough
   ) {
      RenderTypePrepareAccess access = (RenderTypePrepareAccess)(Object)source;
      Consumer<Matrix4f> modifier = access.aeterna$layeringModifier();
      int slot = MODIFIERS.indexOf(modifier);
      if (slot < 0) {
         if (MODIFIERS.size() >= MAX_MODIFIERS) {
            throw new IllegalStateException("[Overlay] more than " + MAX_MODIFIERS + " distinct layering transforms");
         }
         MODIFIERS.add(modifier);
         slot = MODIFIERS.size() - 1;
      }
      VARIANT[v] = new Variant(v, source, access, retained, retainedOit, instanced, instancedOit, seeThrough, slot);
      LOG.info(
         "[Overlay][Register] variant={} source={} retained={} oit={} instanced={} seeThrough={} layering={} stride={} topology={}",
         variantName(v), access.aeterna$name(), retained.getLocation(), retainedOit != null, instanced != null ? instanced.getLocation() : "none",
         seeThrough, slot, VARIANT[v].stride, VARIANT[v].topology
      );
   }

   public static void setUnitCubes(ByteBuffer lineCube, int lineVertices, ByteBuffer quadCube, int quadVertices) {
      lineCubeBytes = copyDirect(lineCube);
      quadCubeBytes = copyDirect(quadCube);
      lineCubeVertices = lineVertices;
      quadCubeVertices = quadVertices;
   }

   public static String variantName(int v) {
      return ((v & V_LINE) != 0 ? "line" : "quad") + ((v & V_DEPTH) != 0 ? "+depth" : "+esp") + ((v & V_OPAQUE) != 0 ? "+opaque" : "+translucent");
   }

   public static boolean isRegistered(int v) {
      return VARIANT[v] != null;
   }

   public static @Nullable RenderType sourceOf(int v) {
      Variant var = VARIANT[v];
      return var == null ? null : var.source;
   }

   public static int strideOf(int v) {
      Variant var = VARIANT[v];
      return var == null ? 0 : var.stride;
   }

   // RenderSystem.setCurrentPipelineCache (resource reload): compiled pipelines must be looked up again
   public static void onPipelineCacheChanged() {
      pipelineEpoch++;
   }

   // -- frame lifecycle

   // RenderExtractEvent start (LevelRenderEvents.COLLECT_SUBMITS, before any owner draws). lookX/Y/Z = tracer start
   // relative to the camera (old drawTracer: camera pos + Vec3.directionFromRotation(xRot, yRot)).
   public static void beginFrame(
      @Nullable Level level, double cameraX, double cameraY, double cameraZ, float startX, float startY, float startZ, boolean improved
   ) {
      // previous frame: anything queued whose phase never ran was invisible
      if (lastPrepared) {
         int undrawn = lastQueuedMask & ~lastExecutedMask;
         lastUndrawnMask = undrawn;
         if (undrawn != 0) {
            tripUndrawnFrames++;
            consecutiveUndrawn++;
            if (logAllowed(LOG_UNDRAWN)) {
               LOG.warn(
                  "[Overlay][Tripwire] kind=undrawn phases={} queued={} executed={} consecutive={} total={}",
                  phaseNames(undrawn), phaseNames(lastQueuedMask), phaseNames(lastExecutedMask), consecutiveUndrawn, tripUndrawnFrames
               );
            }
            int limit = autoOffAfterUndrawnFrames;
            if (!autoOff && limit > 0 && consecutiveUndrawn >= limit) {
               autoOff = true;
               LOG.error(
                  "[Overlay][Fallback] kind=autoOff reason=undrawn phases={} frames={} -> every overlay back on the CPU path until World Overlays is toggled",
                  phaseNames(undrawn), consecutiveUndrawn
               );
            }
         } else {
            consecutiveUndrawn = 0;
         }
      }
      lastPrepared = false;
      syncLevel(level);
      frameId++;
      beginRenderFrame = GpuTextures.frame();
      frames++;
      frameOpen = true;
      preparedThisFrame = false;
      improvedTransparency = improved;
      camX = cameraX;
      camY = cameraY;
      camZ = cameraZ;
      lookX = startX;
      lookY = startY;
      lookZ = startZ;
      originX = floorInt(cameraX);
      originY = floorInt(cameraY);
      originZ = floorInt(cameraZ);
      FRAME_LAYERS.clear();
      queuedPhaseMask = 0;
      executedPhaseMask = 0;
      for (int v = 0; v < VARIANTS; v++) {
         INST_COUNT[v] = 0;
         INST_SLICE[v] = null;
      }
      resolveVariants();
   }

   private static void resolveVariants() {
      for (int v = 0; v < VARIANTS; v++) {
         Variant var = VARIANT[v];
         if (var == null) {
            continue;
         }
         if (var.resolveEpoch != pipelineEpoch) {
            var.resolve();
            var.resolveEpoch = pipelineEpoch;
         }
         var.phase = null;
         var.staticRefusal = R_NONE;
         var.instRefusal = R_NONE;
         if (!improvedTransparency && var.source.sortOnUpload()) {
            var.staticRefusal = R_CLASSIC_SORT;
            var.instRefusal = R_CLASSIC_SORT;
            continue;
         }
         GpuPassPhase phase = var.seeThrough ? GpuPassPhase.SEE_THROUGH : GpuPassPhase.classify(var.source, improvedTransparency);
         if (phase == null) {
            var.staticRefusal = R_CLASSIC_SORT;
            var.instRefusal = R_CLASSIC_SORT;
            continue;
         }
         var.phase = phase;
         boolean oit = phase == GpuPassPhase.OIT;
         if (oit ? !allPresent(var.cRetainedOit) : var.cRetained == null) {
            var.staticRefusal = R_PIPELINE;
         }
         if (var.instanced == null || ((var.index & V_LINE) != 0 ? lineCubeBytes == null : quadCubeBytes == null)) {
            var.instRefusal = R_NO_INSTANCING;
         } else if (oit ? !allPresent(var.cInstancedOit) : var.cInstanced == null) {
            var.instRefusal = R_PIPELINE;
         }
      }
   }

   private static boolean allPresent(@Nullable CompiledRenderPipeline[] stages) {
      for (int i = 0; i < stages.length; i++) {
         if (stages[i] == null) {
            return false;
         }
      }
      return true;
   }

   public static void syncLevel(@Nullable Level level) {
      syncWorld(level);
   }

   // identity of the level (Object: headless tests swap plain objects)
   static void syncWorld(@Nullable Object level) {
      if (level != activeLevel) {
         int layers = LIVE_LAYERS.size();
         int bytes = retainedBytes;
         clearAll();
         activeLevel = level;
         worldSwaps++;
         LOG.info(
            "[Overlay][WorldSwap] layersFreed={} bytesFreed={} epoch={} level={}", layers, bytes, epoch,
            level instanceof Level l ? l.dimension() : String.valueOf(level)
         );
      }
   }

   // world swap, disconnect, toggle-off, RP reload: every retained layer + per-frame instance data released; layers rebuild on next draw
   public static void clearAll() {
      for (int i = LIVE_LAYERS.size() - 1; i >= 0; i--) {
         Layer layer = LIVE_LAYERS.get(i);
         freedBytes += layer.bytes;
         releaseAlloc(layer);
      }
      LIVE_LAYERS.clear();
      FRAME_LAYERS.clear();
      if (instAlloc != null) {
         backend.release(instAlloc);
         instAlloc = null;
      }
      if (cubeAlloc != null) {
         backend.release(cubeAlloc);
         cubeAlloc = null;
         lineCubeSlice = null;
         quadCubeSlice = null;
      }
      for (int v = 0; v < VARIANTS; v++) {
         INST_COUNT[v] = 0;
         INST_SLICE[v] = null;
      }
      retainedBytes = 0;
      queuedPhaseMask = 0;
      executedPhaseMask = 0;
      frameOpen = false;
      preparedThisFrame = false;
      lastPrepared = false;
      epoch++;
      clears++;
   }

   // -- layers

   public static Layer createLayer(int owner, String name) {
      return new Layer(owner, name);
   }

   public static boolean isLive(Layer layer) {
      Object alloc = layer.alloc;
      return alloc != null && !backend.isClosed(alloc) && layer.epoch == epoch;
   }

   /**
    * Replaces the layer's geometry. data: [0, totalBytes) holds every variant's vertices; offsets/vertexCounts per variant
    * (vertex format = the variant's retained pipeline binding 0); order = variant draw order (first appearance in the batch).
    * Returns R_NONE or the refusal reason (layer left empty).
    */
   public static int upload(
      Layer layer,
      ByteBuffer data,
      int totalBytes,
      int[] offsets,
      int[] vertexCounts,
      byte[] order,
      int orderLen,
      int[] runVariant,
      int[] runStart,
      int[] runCount,
      int runLen,
      int ox,
      int oy,
      int oz,
      boolean hasTracer
   ) {
      if (!backend.onRenderThread()) {
         tripOffThread++;
         if (logAllowed(LOG_OFF_THREAD)) LOG.error("[Overlay][Tripwire] kind=offThread op=upload owner={} layer={} thread={}", layer.owner, layer.name, Thread.currentThread().getName());
         return R_OFF_THREAD;
      }
      releaseAlloc(layer);
      LIVE_LAYERS.remove(layer);
      layer.variantMask = 0;
      layer.orderLen = 0;
      if (totalBytes <= 0) {
         return R_NONE;
      }
      Object alloc;
      try {
         alloc = backend.allocate("EcOverlay", totalBytes);
         backend.write(alloc, data, totalBytes);
      } catch (Throwable t) {
         tripUploadFailures++;
         if (logAllowed(LOG_UPLOAD)) LOG.error("[Overlay][Tripwire] kind=uploadFail owner={} layer={} bytes={} error={}", layer.owner, layer.name, totalBytes, t.toString());
         return R_UPLOAD_FAIL;
      } finally {
         data.clear();
      }
      layer.alloc = alloc;
      layer.bytes = totalBytes;
      layer.epoch = epoch;
      layer.originX = ox;
      layer.originY = oy;
      layer.originZ = oz;
      layer.hasTracer = hasTracer;
      int mask = 0;
      int slots = 0;
      for (int v = 0; v < VARIANTS; v++) {
         int n = vertexCounts[v];
         layer.vertices[v] = n;
         layer.slices[v] = null;
         if (n > 0) {
            Variant var = VARIANT[v];
            if (var == null) {
               continue;
            }
            mask |= 1 << v;
            slots |= 1 << var.modifierSlot;
            layer.slices[v] = backend.slice(alloc, offsets[v], n * var.stride);
         }
      }
      int len = 0;
      for (int i = 0; i < orderLen; i++) {
         int v = order[i];
         if ((mask & (1 << v)) != 0) {
            layer.order[len++] = (byte)v;
         }
      }
      layer.orderLen = len;
      layer.ensureRuns(runLen);
      int runs = 0;
      for (int i = 0; i < runLen; i++) {
         int v = runVariant[i];
         Variant var = VARIANT[v];
         if ((mask & (1 << v)) == 0 || var == null) {
            continue;
         }
         layer.runVariant[runs] = v;
         layer.runCount[runs] = runCount[i];
         layer.runSlices[runs] = backend.slice(alloc, offsets[v] + runStart[i] * var.stride, runCount[i] * var.stride);
         runs++;
      }
      layer.runLen = runs;
      layer.variantMask = mask;
      layer.slotMask = slots;
      layer.uploads++;
      LIVE_LAYERS.add(layer);
      retainedBytes += totalBytes;
      uploads++;
      uploadBytes += totalBytes;
      return R_NONE;
   }

   public static void release(Layer layer) {
      if (layer.alloc != null) {
         releaseAlloc(layer);
         LIVE_LAYERS.remove(layer);
         releases++;
      }
      layer.variantMask = 0;
      layer.orderLen = 0;
   }

   private static void releaseAlloc(Layer layer) {
      Object alloc = layer.alloc;
      if (alloc != null) {
         backend.release(alloc);
         layer.alloc = null;
         retainedBytes = Math.max(0, retainedBytes - layer.bytes);
      }
      layer.bytes = 0;
      for (int v = 0; v < VARIANTS; v++) {
         layer.slices[v] = null;
      }
      for (int i = 0; i < layer.runLen; i++) {
         layer.runSlices[i] = null;
      }
      layer.runLen = 0;
   }

   // R_NONE when the layer will be drawn this frame; else why not (caller draws the old path)
   public static int refusal(Layer layer, int tint) {
      if (!enabled) {
         return R_DISABLED;
      }
      if (autoOff) {
         return R_AUTO_OFF;
      }
      if (!frameOpen) {
         return R_NO_FRAME;
      }
      if (!backend.onRenderThread()) {
         return R_OFF_THREAD;
      }
      int mask = layer.variantMask;
      boolean translucentTint = (tint >>> 24) != 0xFF;
      for (int v = 0; v < VARIANTS; v++) {
         if ((mask & (1 << v)) == 0) {
            continue;
         }
         Variant var = VARIANT[v];
         if (var == null) {
            return R_UNREGISTERED;
         }
         if (var.staticRefusal != R_NONE) {
            return var.staticRefusal;
         }
         if (translucentTint && (v & V_OPAQUE) != 0) {
            return R_TINT_OPAQUE;
         }
      }
      return R_NONE;
   }

   // per-variant check before uploading (an empty layer has no mask yet); same rules as refusal()
   public static int variantRefusal(int variantMask) {
      if (!enabled) {
         return R_DISABLED;
      }
      if (autoOff) {
         return R_AUTO_OFF;
      }
      if (!frameOpen) {
         return R_NO_FRAME;
      }
      for (int v = 0; v < VARIANTS; v++) {
         if ((variantMask & (1 << v)) == 0) {
            continue;
         }
         Variant var = VARIANT[v];
         if (var == null) {
            return R_UNREGISTERED;
         }
         if (var.staticRefusal != R_NONE) {
            return var.staticRefusal;
         }
      }
      return R_NONE;
   }

   /** Queues the layer for this frame. R_NONE = drawn by the GPU path; anything else = caller must draw the old path. */
   public static int queue(Layer layer, int tint) {
      int r = refusal(layer, tint);
      if (r == R_NONE && !isLive(layer)) {
         r = R_STALE;
         tripStaleQueued++;
         if (logAllowed(LOG_STALE_QUEUED)) {
            LOG.warn(
               "[Overlay][Tripwire] kind=staleQueued owner={} layer={} layerEpoch={} epoch={} allocClosed={} total={}",
               layer.owner, layer.name, layer.epoch, epoch, layer.alloc == null || backend.isClosed(layer.alloc), tripStaleQueued
            );
         }
      }
      if (r != R_NONE) {
         REFUSALS[r]++;
         layer.lastRefusal = r;
         return r;
      }
      if (layer.queuedFrame == frameId) {
         tripDuplicateQueue++;
         return R_NONE;
      }
      if (layer.variantMask == 0) {
         return R_NONE;
      }
      layer.queuedFrame = frameId;
      layer.tint = tint;
      layer.lastRefusal = R_NONE;
      FRAME_LAYERS.add(layer);
      layersQueued++;
      for (int v = 0; v < VARIANTS; v++) {
         if ((layer.variantMask & (1 << v)) != 0) {
            queuedPhaseMask |= VARIANT[v].phase.bit();
         }
      }
      return R_NONE;
   }

   // -- instances (entity-following boxes, rebuilt every frame)

   public static int instanceRefusal(int v) {
      if (!enabled) {
         return R_DISABLED;
      }
      if (!instancingEnabled) {
         return R_NO_INSTANCING;
      }
      if (autoOff) {
         return R_AUTO_OFF;
      }
      if (!frameOpen) {
         return R_NO_FRAME;
      }
      Variant var = VARIANT[v];
      if (var == null) {
         return R_UNREGISTERED;
      }
      return var.instRefusal;
   }

   // caller checked instanceRefusal(v) == R_NONE this frame
   public static void addInstance(int v, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int argb, float width) {
      int n = INST_COUNT[v];
      ByteBuffer b = INST_STAGE[v];
      int need = (n + 1) * INSTANCE_STRIDE;
      if (b == null || b.capacity() < need) {
         ByteBuffer grown = ByteBuffer.allocateDirect(Math.max(need, 64 * INSTANCE_STRIDE) * 2).order(ByteOrder.nativeOrder());
         if (b != null) {
            for (int i = 0; i < n * INSTANCE_STRIDE; i++) {
               grown.put(i, b.get(i));
            }
         }
         INST_STAGE[v] = grown;
         b = grown;
         bufferGrows++;
      }
      int o = n * INSTANCE_STRIDE;
      b.putFloat(o, (float)(minX - originX));
      b.putFloat(o + 4, (float)(minY - originY));
      b.putFloat(o + 8, (float)(minZ - originZ));
      b.putFloat(o + 12, (float)(maxX - minX));
      b.putFloat(o + 16, (float)(maxY - minY));
      b.putFloat(o + 20, (float)(maxZ - minZ));
      b.put(o + 24, (byte)(argb >> 16));
      b.put(o + 25, (byte)(argb >> 8));
      b.put(o + 26, (byte)argb);
      b.put(o + 27, (byte)(argb >>> 24));
      b.putFloat(o + 28, width);
      INST_COUNT[v] = n + 1;
      queuedPhaseMask |= VARIANT[v].phase.bit();
   }

   public static int instanceCount(int v) {
      return INST_COUNT[v];
   }

   // -- prepare (FeatureRenderDispatcher.prepareFrameWithContext, level frame, outside any render pass)

   public static void prepareFrame() {
      long now = GpuTextures.frame();
      if (!frameOpen || beginRenderFrame != now) {
         // no beginFrame in this GameRenderer frame (extract skipped): nothing queued earlier may draw with stale transforms
         if (preparedRenderFrame != now) {
            if (queuedPhaseMask != 0 || !FRAME_LAYERS.isEmpty()) {
               tripStaleFrame++;
               if (logAllowed(LOG_STALE_FRAME)) {
                  LOG.warn("[Overlay][Tripwire] kind=staleFrame queued={} layers={} total={} (prepare without a beginFrame this frame: dropped)", phaseNames(queuedPhaseMask), FRAME_LAYERS.size(), tripStaleFrame);
               }
            }
            frameOpen = false;
            preparedThisFrame = false;
            queuedPhaseMask = 0;
            FRAME_LAYERS.clear();
            for (int v = 0; v < VARIANTS; v++) {
               INST_COUNT[v] = 0;
               INST_SLICE[v] = null;
            }
         }
         return;
      }
      preparedRenderFrame = now;
      frameOpen = false;
      preparedThisFrame = true;
      lastPrepared = true;
      lastQueuedMask = queuedPhaseMask;
      lastExecutedMask = 0;
      int instTotal = 0;
      for (int v = 0; v < VARIANTS; v++) {
         instTotal += INST_COUNT[v];
      }
      if (FRAME_LAYERS.isEmpty() && instTotal == 0) {
         lastQueuedMask = 0;
         queuedPhaseMask = 0;
         return;
      }
      framesWithDraws++;
      if (instTotal > 0 && !prepareInstances(instTotal)) {
         // instances could not be uploaded: those phases stay empty this frame (caller already chose the GPU path; counted, loud)
         for (int v = 0; v < VARIANTS; v++) {
            INST_COUNT[v] = 0;
         }
      }
      if (!writeFrameTransforms()) {
         FRAME_LAYERS.clear();
         for (int v = 0; v < VARIANTS; v++) {
            INST_COUNT[v] = 0;
         }
         queuedPhaseMask = 0;
         lastQueuedMask = 0;
         return;
      }
      sizeIndexBuffers();
   }

   private static boolean prepareInstances(int instTotal) {
      try {
         if (cubeAlloc == null || backend.isClosed(cubeAlloc)) {
            uploadCubes();
         }
         int total = instTotal * INSTANCE_STRIDE;
         ByteBuffer up = instUpload;
         if (up == null || up.capacity() < total) {
            up = ByteBuffer.allocateDirect(Math.max(total, 4096) * 2).order(ByteOrder.nativeOrder());
            instUpload = up;
            bufferGrows++;
         }
         up.clear();
         int offset = 0;
         for (int v = 0; v < VARIANTS; v++) {
            int n = INST_COUNT[v];
            INST_OFFSET[v] = offset;
            if (n == 0) {
               continue;
            }
            ByteBuffer src = INST_STAGE[v];
            for (int i = 0, bytes = n * INSTANCE_STRIDE; i < bytes; i++) {
               up.put(offset + i, src.get(i));
            }
            offset += n * INSTANCE_STRIDE;
         }
         if (instAlloc != null) {
            backend.release(instAlloc);
            instAlloc = null;
         }
         Object alloc = backend.allocate("EcOverlayInst", total);
         backend.write(alloc, up, total);
         up.clear();
         instAlloc = alloc;
         for (int v = 0; v < VARIANTS; v++) {
            int n = INST_COUNT[v];
            INST_SLICE[v] = n == 0 ? null : backend.slice(alloc, INST_OFFSET[v], n * INSTANCE_STRIDE);
         }
         instances += instTotal;
         instanceBytes += total;
         return true;
      } catch (Throwable t) {
         tripUploadFailures++;
         if (logAllowed(LOG_UPLOAD)) LOG.error("[Overlay][Tripwire] kind=uploadFail op=instances count={} error={}", instTotal, t.toString());
         return false;
      }
   }

   private static void uploadCubes() {
      ByteBuffer lines = lineCubeBytes;
      ByteBuffer quads = quadCubeBytes;
      if (lines == null || quads == null) {
         return;
      }
      int lineBytes = lines.capacity();
      int quadBytes = quads.capacity();
      int quadOffset = align(lineBytes, 64);
      int total = quadOffset + quadBytes;
      ByteBuffer up = ByteBuffer.allocateDirect(total).order(ByteOrder.nativeOrder());
      for (int i = 0; i < lineBytes; i++) {
         up.put(i, lines.get(i));
      }
      for (int i = 0; i < quadBytes; i++) {
         up.put(quadOffset + i, quads.get(i));
      }
      Object alloc = backend.allocate("EcOverlayCube", total);
      backend.write(alloc, up, total);
      cubeAlloc = alloc;
      lineCubeSlice = backend.slice(alloc, 0, lineBytes);
      quadCubeSlice = backend.slice(alloc, quadOffset, quadBytes);
      uploads++;
      uploadBytes += total;
      LOG.info("[Overlay][Upload] kind=unitCubes lineVerts={} quadVerts={} bytes={}", lineCubeVertices, quadCubeVertices, total);
   }

   private static boolean writeFrameTransforms() {
      int count = 0;
      for (int i = 0, n = FRAME_LAYERS.size(); i < n; i++) {
         Layer layer = FRAME_LAYERS.get(i);
         for (int s = 0; s < MODIFIERS.size(); s++) {
            layer.transformIndex[s] = (layer.slotMask & (1 << s)) != 0 ? count++ : -1;
         }
      }
      int instSlots = 0;
      for (int v = 0; v < VARIANTS; v++) {
         if (INST_COUNT[v] > 0) {
            instSlots |= 1 << VARIANT[v].modifierSlot;
         }
      }
      for (int s = 0; s < MODIFIERS.size(); s++) {
         INST_TRANSFORM[s] = (instSlots & (1 << s)) != 0 ? count++ : -1;
      }
      if (count == 0) {
         return true;
      }
      ensureSlots(count);
      Matrix4f base = RenderSystem.getModelViewStack();
      for (int i = 0, n = FRAME_LAYERS.size(); i < n; i++) {
         Layer layer = FRAME_LAYERS.get(i);
         for (int s = 0; s < MODIFIERS.size(); s++) {
            int t = layer.transformIndex[s];
            if (t >= 0) {
               tslots[t].set(base, MODIFIERS.get(s), layer.originX - camX, layer.originY - camY, layer.originZ - camZ, layer.tint, lookX, lookY, lookZ);
            }
         }
      }
      for (int s = 0; s < MODIFIERS.size(); s++) {
         int t = INST_TRANSFORM[s];
         if (t >= 0) {
            tslots[t].set(base, MODIFIERS.get(s), originX - camX, originY - camY, originZ - camZ, -1, lookX, lookY, lookZ);
         }
      }
      if (exactTransforms.length != count) {
         exactTransforms = new DynamicGpuData.Transform[count];
      }
      for (int i = 0; i < count; i++) {
         exactTransforms[i] = tslots[i].record;
      }
      GpuBufferSlice[] slices;
      try {
         slices = count == 1
            ? new GpuBufferSlice[]{RenderSystem.getDynamicUniforms().writeTransform(exactTransforms[0])}
            : RenderSystem.getDynamicUniforms().writeTransforms(exactTransforms);
      } catch (Throwable t) {
         tripTransformFailures++;
         LOG.error("[Overlay][Tripwire] kind=transformWriteFail count={} error={}", count, t.toString());
         return false;
      }
      transformsWritten += count;
      for (int i = 0, n = FRAME_LAYERS.size(); i < n; i++) {
         Layer layer = FRAME_LAYERS.get(i);
         for (int s = 0; s < MODIFIERS.size(); s++) {
            int t = layer.transformIndex[s];
            layer.frameTransforms[s] = t >= 0 ? slices[t] : null;
         }
      }
      for (int s = 0; s < MODIFIERS.size(); s++) {
         int t = INST_TRANSFORM[s];
         INST_FRAME_TRANSFORMS[s] = t >= 0 ? slices[t] : null;
      }
      return true;
   }

   private static void ensureSlots(int count) {
      if (tslots.length >= count) {
         return;
      }
      TSlot[] grown = new TSlot[Math.max(count, tslots.length * 2)];
      System.arraycopy(tslots, 0, grown, 0, tslots.length);
      for (int i = tslots.length; i < grown.length; i++) {
         grown[i] = new TSlot();
      }
      tslots = grown;
      bufferGrows++;
   }

   private static void sizeIndexBuffers() {
      int maxLines = 0;
      int maxQuads = 0;
      for (int i = 0, n = FRAME_LAYERS.size(); i < n; i++) {
         Layer layer = FRAME_LAYERS.get(i);
         for (int v = 0; v < VARIANTS; v++) {
            int verts = layer.vertices[v];
            if (verts == 0 || (layer.variantMask & (1 << v)) == 0) {
               continue;
            }
            int idx = VARIANT[v].topology.indexCount(verts);
            if (VARIANT[v].topology == PrimitiveTopology.LINES) {
               maxLines = Math.max(maxLines, idx);
            } else {
               maxQuads = Math.max(maxQuads, idx);
            }
         }
      }
      for (int v = 0; v < VARIANTS; v++) {
         if (INST_COUNT[v] > 0) {
            if ((v & V_LINE) != 0) {
               maxLines = Math.max(maxLines, PrimitiveTopology.LINES.indexCount(lineCubeVertices));
            } else {
               maxQuads = Math.max(maxQuads, PrimitiveTopology.QUADS.indexCount(quadCubeVertices));
            }
         }
      }
      if (maxLines > 0) {
         AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.LINES);
         seq.requestIndexCount(maxLines);
         seq.resizeToRequestedIndexCount();
      }
      if (maxQuads > 0) {
         AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
         seq.requestIndexCount(maxQuads);
         seq.resizeToRequestedIndexCount();
      }
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (queuedPhaseMask & phase.bit()) != 0 && beginRenderFrame == GpuTextures.frame();
   }

   // -- execute (PreparedFrame execute* of the level frame, inside the pass)

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      if (!preparedThisFrame || (queuedPhaseMask & phase.bit()) == 0 || preparedRenderFrame != GpuTextures.frame()) {
         return;
      }
      executedPhaseMask |= phase.bit();
      lastExecutedMask = executedPhaseMask;
      int stage = oitStage == null ? -1 : oitStage.ordinal();
      for (int i = 0, n = FRAME_LAYERS.size(); i < n; i++) {
         Layer layer = FRAME_LAYERS.get(i);
         Object alloc = layer.alloc;
         if (alloc == null || backend.isClosed(alloc)) {
            tripStaleAtDraw++;
            if (logAllowed(LOG_STALE_DRAW)) {
               LOG.warn("[Overlay][Tripwire] kind=staleAtDraw owner={} layer={} phase={} (released between queue and draw)", layer.owner, layer.name, phase);
            }
            continue;
         }
         if (phase == GpuPassPhase.SEE_THROUGH) {
            // item order, a draw per run (= the old strictly ordered NoDepthSubmit)
            for (int k = 0; k < layer.runLen; k++) {
               int v = layer.runVariant[k];
               Variant var = VARIANT[v];
               GpuBufferSlice transforms = layer.frameTransforms[var.modifierSlot];
               GpuBufferSlice vertices = layer.runSlices[k];
               if (var.phase != phase) {
                  continue;
               }
               if (var.cRetained == null || transforms == null || vertices == null) {
                  tripMissingPipelineAtDraw++;
                  continue;
               }
               int indexCount = var.topology.indexCount(layer.runCount[k]);
               passState.bindPipeline(pass, var.cRetained);
               passState.bindDynamicTransforms(pass, transforms);
               AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(var.topology);
               passState.bindIndexBuffer(pass, seq.getBuffer(indexCount), seq.type());
               passState.bindVertexBuffer(pass, vertices);
               pass.drawIndexed(indexCount, 1, 0, 0, 0);
               drawCalls++;
               layer.draws++;
            }
            continue;
         }
         for (int k = 0; k < layer.orderLen; k++) {
            int v = layer.order[k];
            Variant var = VARIANT[v];
            if (var.phase != phase) {
               continue;
            }
            CompiledRenderPipeline cp = stage >= 0 ? var.cRetainedOit[stage] : var.cRetained;
            GpuBufferSlice transforms = layer.frameTransforms[var.modifierSlot];
            GpuBufferSlice vertices = layer.slices[v];
            if (cp == null || transforms == null || vertices == null) {
               tripMissingPipelineAtDraw++;
               continue;
            }
            int indexCount = var.topology.indexCount(layer.vertices[v]);
            passState.bindPipeline(pass, cp);
            passState.bindDynamicTransforms(pass, transforms);
            AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(var.topology);
            passState.bindIndexBuffer(pass, seq.getBuffer(indexCount), seq.type());
            passState.bindVertexBuffer(pass, vertices);
            pass.drawIndexed(indexCount, 1, 0, 0, 0);
            drawCalls++;
            layer.draws++;
         }
      }
      for (int v = 0; v < VARIANTS; v++) {
         int n = INST_COUNT[v];
         GpuBufferSlice inst = INST_SLICE[v];
         Variant var = VARIANT[v];
         if (n == 0 || inst == null || var == null || var.phase != phase) {
            continue;
         }
         boolean line = (v & V_LINE) != 0;
         GpuBufferSlice cube = line ? lineCubeSlice : quadCubeSlice;
         CompiledRenderPipeline cp = stage >= 0 ? var.cInstancedOit[stage] : var.cInstanced;
         GpuBufferSlice transforms = INST_FRAME_TRANSFORMS[var.modifierSlot];
         if (cp == null || cube == null || transforms == null) {
            tripMissingPipelineAtDraw++;
            continue;
         }
         PrimitiveTopology topology = line ? PrimitiveTopology.LINES : PrimitiveTopology.QUADS;
         int indexCount = topology.indexCount(line ? lineCubeVertices : quadCubeVertices);
         passState.bindPipeline(pass, cp);
         passState.bindDynamicTransforms(pass, transforms);
         AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(topology);
         passState.bindIndexBuffer(pass, seq.getBuffer(indexCount), seq.type());
         passState.bindVertexBuffer(pass, cube);
         pass.setVertexBuffer(1, inst);
         pass.drawIndexed(indexCount, n, 0, 0, 0);
         instanceDraws++;
         drawCalls++;
      }
   }

   // -- introspection (HUD / prof)

   public static int liveLayerCount() {
      return LIVE_LAYERS.size();
   }

   public static int frameLayerCount() {
      return FRAME_LAYERS.size();
   }

   public static int epoch() {
      return epoch;
   }

   public static int frameId() {
      return frameId;
   }

   public static boolean improvedTransparency() {
      return improvedTransparency;
   }

   public static String phaseNames(int mask) {
      if (mask == 0) {
         return "none";
      }
      StringBuilder sb = new StringBuilder();
      for (GpuPassPhase p : GpuPassPhase.values()) {
         if ((mask & p.bit()) != 0) {
            if (sb.length() > 0) {
               sb.append('|');
            }
            sb.append(p.name());
         }
      }
      return sb.toString();
   }

   // one line per variant: phase this frame (or refusal) for both paths
   public static String describeVariants() {
      StringBuilder sb = new StringBuilder(256);
      for (int v = 0; v < VARIANTS; v++) {
         Variant var = VARIANT[v];
         if (v > 0) {
            sb.append(' ');
         }
         sb.append(v).append('=');
         if (var == null) {
            sb.append("unreg");
            continue;
         }
         sb.append(var.phase == null ? "-" : var.phase.name());
         if (var.staticRefusal != R_NONE) {
            sb.append("!s:").append(REFUSAL_NAMES[var.staticRefusal]);
         }
         if (var.instRefusal != R_NONE) {
            sb.append("!i:").append(REFUSAL_NAMES[var.instRefusal]);
         }
      }
      return sb.toString();
   }

   static int floorInt(double d) {
      double f = Math.floor(d);
      return f >= Integer.MAX_VALUE ? Integer.MAX_VALUE : f <= Integer.MIN_VALUE ? Integer.MIN_VALUE : (int)f;
   }

   static int align(int v, int a) {
      return (v + a - 1) / a * a;
   }

   private static ByteBuffer copyDirect(ByteBuffer src) {
      int n = src.limit();
      ByteBuffer dst = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder());
      for (int i = 0; i < n; i++) {
         dst.put(i, src.get(i));
      }
      return dst;
   }

   static @Nullable CompiledRenderPipeline resolveTimed(@Nullable RenderPipeline pipeline) {
      if (pipeline == null) {
         return null;
      }
      long t0 = System.nanoTime();
      CompiledRenderPipeline compiled;
      try {
         compiled = RenderSystem.getCompiledPipelineNullable(pipeline);
      } catch (Throwable t) {
         compiled = null;
         LOG.error("[Overlay][Warmup] pipeline={} error={}", pipeline.getLocation(), t.toString());
      }
      long ns = System.nanoTime() - t0;
      warmupPipelines++;
      warmupNsTotal += ns;
      if (ns > warmupNsMax) {
         warmupNsMax = ns;
         warmupSlowest = pipeline.getLocation().toString();
      }
      if (compiled == null) {
         LOG.error("[Overlay][Fallback] kind=pipelineMissing pipeline={} us={} -> variant stays on the CPU path until the next resource reload", pipeline.getLocation(), ns / 1000);
      } else {
         LOG.info("[Overlay][Warmup] pipeline={} us={} epoch={}", pipeline.getLocation(), ns / 1000, pipelineEpoch);
      }
      return compiled;
   }

   static final class Variant {
      final int index;
      final RenderType source;
      final RenderTypePrepareAccess access;
      final RenderPipeline retained;
      final @Nullable OitPipelineSet retainedOit;
      final @Nullable RenderPipeline instanced;
      final @Nullable OitPipelineSet instancedOit;
      final boolean seeThrough;
      final int modifierSlot;
      final PrimitiveTopology topology;
      final int stride;
      @Nullable CompiledRenderPipeline cRetained;
      @Nullable CompiledRenderPipeline cInstanced;
      final @Nullable CompiledRenderPipeline[] cRetainedOit = new CompiledRenderPipeline[OitStage.values().length];
      final @Nullable CompiledRenderPipeline[] cInstancedOit = new CompiledRenderPipeline[OitStage.values().length];
      int resolveEpoch = -1;
      @Nullable GpuPassPhase phase;
      int staticRefusal;
      int instRefusal;

      Variant(
         int index,
         RenderType source,
         RenderTypePrepareAccess access,
         RenderPipeline retained,
         @Nullable OitPipelineSet retainedOit,
         @Nullable RenderPipeline instanced,
         @Nullable OitPipelineSet instancedOit,
         boolean seeThrough,
         int modifierSlot
      ) {
         this.index = index;
         this.source = source;
         this.access = access;
         this.retained = retained;
         this.retainedOit = retainedOit;
         this.instanced = instanced;
         this.instancedOit = instancedOit;
         this.seeThrough = seeThrough;
         this.modifierSlot = modifierSlot;
         this.topology = retained.getPrimitiveTopology();
         VertexFormat format = retained.getVertexFormatBinding(0);
         this.stride = format == null ? 0 : format.getVertexSize();
      }

      void resolve() {
         this.cRetained = resolveTimed(this.retained);
         this.cInstanced = resolveTimed(this.instanced);
         OitStage[] stages = OitStage.values();
         for (int i = 0; i < stages.length; i++) {
            this.cRetainedOit[i] = this.retainedOit == null ? null : resolveTimed(this.retainedOit.getPipeline(stages[i]));
            this.cInstancedOit[i] = this.instancedOit == null ? null : resolveTimed(this.instancedOit.getPipeline(stages[i]));
         }
      }
   }

   static final class TSlot {
      final Matrix4f mv = new Matrix4f();
      final Matrix4f tex = new Matrix4f();
      final Vector4f color = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
      final Vector3f offset = new Vector3f();
      final DynamicGpuData.Transform record = new DynamicGpuData.Transform(this.mv, this.color, this.offset, this.tex);

      void set(Matrix4f base, @Nullable Consumer<Matrix4f> modifier, double ox, double oy, double oz, int tint, float sx, float sy, float sz) {
         this.mv.set(base);
         if (modifier != null) {
            modifier.accept(this.mv);
         }
         this.offset.set((float)ox, (float)oy, (float)oz);
         this.color.set(((tint >> 16) & 0xFF) / 255.0F, ((tint >> 8) & 0xFF) / 255.0F, (tint & 0xFF) / 255.0F, (tint >>> 24) / 255.0F);
         this.tex.identity().setTranslation(sx, sy, sz);
      }
   }

   public static final class Layer {
      public final int owner;
      public final String name;
      int originX;
      int originY;
      int originZ;
      @Nullable Object alloc;
      final int[] vertices = new int[VARIANTS];
      final @Nullable GpuBufferSlice[] slices = new GpuBufferSlice[VARIANTS];
      final byte[] order = new byte[VARIANTS];
      int orderLen;
      int variantMask;
      int slotMask;
      int epoch = -1;
      int bytes;
      boolean hasTracer;
      int queuedFrame = -1;
      int tint = -1;
      final int[] transformIndex = new int[MAX_MODIFIERS];
      final @Nullable GpuBufferSlice[] frameTransforms = new GpuBufferSlice[MAX_MODIFIERS];
      int[] runVariant = new int[0];
      int[] runCount = new int[0];
      @Nullable GpuBufferSlice[] runSlices = new GpuBufferSlice[0];
      int runLen;
      public long uploads;
      public long draws;
      public int lastRefusal;

      Layer(int owner, String name) {
         this.owner = owner;
         this.name = name;
      }

      public int bytes() {
         return this.bytes;
      }

      void ensureRuns(int n) {
         if (this.runVariant.length < n) {
            int cap = Math.max(n, this.runVariant.length * 2);
            this.runVariant = java.util.Arrays.copyOf(this.runVariant, cap);
            this.runCount = java.util.Arrays.copyOf(this.runCount, cap);
            this.runSlices = java.util.Arrays.copyOf(this.runSlices, cap);
         }
      }

      public int runCount() {
         return this.runLen;
      }

      public int variantMask() {
         return this.variantMask;
      }

      public int vertices(int v) {
         return this.vertices[v];
      }

      public int originX() {
         return this.originX;
      }

      public int originY() {
         return this.originY;
      }

      public int originZ() {
         return this.originZ;
      }

      public boolean hasTracer() {
         return this.hasTracer;
      }
   }
}
