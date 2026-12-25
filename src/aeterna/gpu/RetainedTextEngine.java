package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.gui.Font.GlyphVisitor;
import net.minecraft.client.gui.Font.PreparedText;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Retained name tags / world text. One GPU mesh per (text layout, display mode), built once from the cached PreparedText with an
 * identity pose; every frame a name tag only adds a 112-byte instance record (its submit pose + light) and draws the mesh with
 * the {@link RetainedPipelines} twin of the vanilla text pipeline. Nothing about the mesh depends on light, position, camera
 * angle or time, so a light change, a moving hologram or a camera turn never rebuilds or re-uploads it (the legacy path
 * re-captured on every light change and then waited {@code Tunables.nametagGpuSettleNs} before uploading).
 *
 * <p>Draw order = the legacy HologramGpuBatchManager order (vanilla TextFeatureRenderer: every tag's background slice, then the
 * glyph slices; within a pass grouped by pipeline / render type, back to front inside a group), in the TRANSLUCENT, OIT (when
 * improved transparency is on and the type has an OIT set) or SEE_THROUGH pass (depth-less text) — the phase is decided per
 * frame, so toggling improved transparency never strands a mesh in the wrong pass.
 */
public final class RetainedTextEngine {
   // A/B: Item & Name Tag Engine > Retained Name Tags (off = legacy NameTagReplay CPU replay / settle-then-upload GPU path).
   public static volatile boolean enabled = true;
   // Shadow: every retained draw also bakes the tag on the CPU the vanilla way and compares it with mesh x instance.
   public static volatile boolean shadowVerify = false;

   // --- reasons (index into REASON_NAMES): why a text submit did / did not take the retained path. Render thread.
   public static final int R_DRAWN = 0;
   public static final int R_BUILT = 1;
   public static final int R_OFF = 2;
   public static final int R_NOT_LEVEL = 3;
   public static final int R_NO_LAYOUT = 4;
   public static final int R_SCRAMBLED = 5;
   public static final int R_OUTLINE = 6;
   public static final int R_NON_QUAD = 7;
   public static final int R_NO_TWIN = 8;
   public static final int R_EMPTY = 9;
   public static final int R_UPLOAD_FAIL = 10;
   public static final int R_VERIFY_ACTIVE = 11;
   // a twin of the type (any OIT stage) did not compile this shader reload (RetainedPipelines)
   public static final int R_TWIN_FAILED = 12;
   public static final int REASON_COUNT = 13;
   public static final String[] REASON_NAMES = {
      "drawn", "built", "off", "notLevelPass", "noLayout", "scrambled", "outline", "nonQuad", "noTwin", "empty", "uploadFail", "stateVerifier",
      "twinFailed"
   };
   public static final long[] REASONS = new long[REASON_COUNT];

   public static long meshBytesLive;
   public static int meshesLive;
   public static long meshUploads;
   public static long meshUploadBytes;
   public static long meshRetires;
   public static long draws;
   public static long drawCalls;
   public static long backgroundDraws;
   public static long seeThroughDraws;
   public static long oitDraws;
   public static long translucentDraws;
   public static long missingPipelineAtDraw;
   public static long staleAtDraw;
   public static long shadowChecks;
   public static long shadowMismatches;
   public static long buildNs;
   public static long buildNsMax;
   public static long prepareNs;
   public static long executeNs;

   public static final RetainedInstanceStream INSTANCES = new RetainedInstanceStream("AeternaRetainedText");
   private static final List<Mesh> LIVE = new ArrayList<>(256);
   private static final List<DrawItem> FRAME = new ArrayList<>(256);
   private static final List<DrawItem> POOL = new ArrayList<>(256);
   private static final List<SliceDraw> PASS = new ArrayList<>(512);
   private static final List<SliceDraw> SLICE_POOL = new ArrayList<>(512);
   private static final Comparator<DrawItem> BACK_TO_FRONT = (a, b) -> Double.compare(b.distSq, a.distSq);
   private static final Comparator<SliceDraw> GROUP_ORDER = (a, b) -> HologramGpuBatchManager.compareSliceOrder(
      a.pipelineHash, a.renderTypeHash, a.slabHash, a.order, b.pipelineHash, b.renderTypeHash, b.slabHash, b.order
   );
   private static final Matrix4f IDENTITY = new Matrix4f();
   private static final List<ByteBufferBuilder> BUILD_BUFFERS = new ArrayList<>(4);
   private static final Capture CAPTURE = new Capture();
   // one transform block per render type per pass; grown, never capped (a capped table re-wrote every type past 16 once per slice)
   private static @Nullable GpuBufferSlice[] TYPE_TRANSFORMS = new GpuBufferSlice[16];
   private static @Nullable RenderType[] TYPE_KEYS = new RenderType[16];
   private static final StableSort FRAME_SORT = new StableSort();
   private static final StableSort PASS_SORT = new StableSort();
   // P08: PASS is enqueued in FRAME (back-to-front) order, so GROUP_ORDER's stable sort is a stable grouping by its first three keys
   private static final GroupStableSort<SliceDraw> PASS_GROUP_SORT = new GroupStableSort<>();
   private static final GroupStableSort.Keys<SliceDraw> PASS_KEYS = new GroupStableSort.Keys<>() {
      @Override
      public int a(SliceDraw d) {
         return d.pipelineHash;
      }

      @Override
      public int b(SliceDraw d) {
         return d.renderTypeHash;
      }

      @Override
      public int c(SliceDraw d) {
         return d.slabHash;
      }

      @Override
      public int order(SliceDraw d) {
         return d.order;
      }
   };
   public static volatile boolean groupSort = true;
   public static long groupSortChecks;
   public static long groupSortMismatches;
   private static int typeTransformCount;

   private static int poolIndex;
   private static int slicePoolIndex;
   private static int phaseMask;
   private static boolean prepared;
   private static boolean frameUseOit;
   private static @Nullable GpuBufferSlice frameInstances;
   private static int maxIndexCount;

   private RetainedTextEngine() {
   }

   public static boolean isActive() {
      return enabled && Aeterna.enabled;
   }

   // ---------------------------------------------------------------- mesh

   public static final class Mesh {
      final Slice[] slices;
      final int bytes;
      boolean retired;
      int liveIndex = -1;
      // GpuVertexSlabPool.closeEpoch at the last check that found every slice open (closing is permanent, so open holds until a bump)
      long openEpoch = -1L;

      Mesh(Slice[] slices, int bytes) {
         this.slices = slices;
         this.bytes = bytes;
      }

      public boolean isRetired() {
         if (this.retired) {
            return true;
         }
         long epoch = GpuVertexSlabPool.closeEpoch;
         if (epoch == this.openEpoch) {
            return false;
         }
         for (Slice s : this.slices) {
            if (s.alloc.isClosed()) {
               return true;
            }
         }
         this.openEpoch = epoch;
         return false;
      }

      public void retire() {
         if (!this.retired) {
            this.retired = true;
            for (Slice s : this.slices) {
               s.alloc.release();
            }
            unlink(this);
            meshesLive--;
            meshBytesLive -= this.bytes;
            meshRetires++;
         }
      }

      public int sliceCount() {
         return this.slices.length;
      }
   }

   static final class Slice {
      final RenderType renderType;
      final RenderTypePrepareAccess access;
      final boolean seeThrough;
      final int vertexCount;
      final int indexCount;
      final GpuVertexSlabPool.Allocation alloc;
      // R1: slab-wide bind + vertex offset (draws from one slab share the bind)
      final GpuBufferSlice bindSlice;
      final int baseVertex;
      // CPU copy for shadow verify only (null otherwise)
      final byte @Nullable [] local;
      final VertexFormat format;
      @Nullable OitStage cachedStage;
      boolean cachedValid;
      @Nullable CompiledRenderPipeline cachedPipeline;

      Slice(RenderType renderType, int vertexCount, GpuVertexSlabPool.Allocation alloc, byte[] local, boolean keepLocal) {
         this.renderType = renderType;
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.seeThrough = renderType.pipeline().getDepthStencilState() == null;
         this.vertexCount = vertexCount;
         this.indexCount = PrimitiveTopology.QUADS.indexCount(vertexCount);
         this.alloc = alloc;
         this.local = keepLocal ? local : null;
         this.format = renderType.format();
         // the stride of the uploaded bytes themselves
         int stride = GpuVertexSlabPool.Allocation.exactStride(local.length, vertexCount);
         this.bindSlice = alloc.bindSlice(stride);
         this.baseVertex = alloc.baseVertex(stride);
      }
   }

   /** Phase of a slice this frame (= HologramGpuBatchManager.uploadMesh's rule, evaluated per frame). */
   static GpuPassPhase phaseOf(boolean seeThroughType, boolean hasOit, boolean useOit) {
      if (seeThroughType && HologramGpuBatchManager.seeThroughPhase) {
         return GpuPassPhase.SEE_THROUGH;
      }
      return useOit && hasOit ? GpuPassPhase.OIT : GpuPassPhase.TRANSLUCENT;
   }

   /** Mesh-cache slot for a display mode: the ONLY key besides the layout (light, pose and overlay are per instance). */
   public static int meshSlot(DisplayMode mode) {
      return mode.ordinal();
   }

   /** Builds the local-space mesh of {@code text} in {@code mode}; null + reason counted when it can't be retained. */
   public static @Nullable Mesh build(PreparedText text, DisplayMode mode) {
      long t0 = System.nanoTime();
      Capture c = CAPTURE;
      c.begin(mode);
      try {
         text.visit(c);
      } catch (Throwable t) {
         c.failed = true;
         Aeterna.LOG.warn("[Retained][Text][BuildFail] error={}", t.toString());
      }
      int n = c.partCount;
      if (c.failed || n == 0) {
         c.abort();
         REASONS[c.failed ? R_NON_QUAD : R_EMPTY]++;
         return null;
      }
      List<Slice> slices = new ArrayList<>(n);
      int total = 0;
      for (int i = 0; i < n; i++) {
         BufferBuilder builder = c.builders[i];
         RenderType rt = c.types[i];
         MeshData mesh = builder.build();
         if (mesh == null) {
            continue;
         }
         try {
            int count = mesh.drawState().vertexCount();
            ByteBuffer vb = mesh.vertexBuffer();
            byte[] local = new byte[vb.remaining()];
            vb.get(vb.position(), local);
            if (RetainedPipelines.twinFor(rt.pipeline()) == null) {
               REASONS[R_NO_TWIN]++;
               releaseAll(slices);
               c.abort();
               noteNoTwin(rt);
               return null;
            }
            GpuVertexSlabPool.Allocation alloc;
            try {
               alloc = GpuVertexSlabPool.allocate("AeternaRetainedText", local.length);
               GpuRetainedPool.uploadSegments(alloc.buffer, alloc.byteOffset, List.of(local));
            } catch (Throwable t) {
               REASONS[R_UPLOAD_FAIL]++;
               Aeterna.LOG.error("[Retained][Text][UploadFail] bytes={} error={}", local.length, t.toString());
               releaseAll(slices);
               c.abort();
               return null;
            }
            slices.add(new Slice(rt, count, alloc, local, shadowVerify));
            total += local.length;
         } finally {
            mesh.close();
         }
      }
      c.abort();
      if (slices.isEmpty()) {
         REASONS[R_EMPTY]++;
         return null;
      }
      Mesh m = new Mesh(slices.toArray(Slice[]::new), total);
      m.liveIndex = LIVE.size();
      LIVE.add(m);
      meshesLive++;
      meshBytesLive += total;
      meshUploads++;
      meshUploadBytes += total;
      REASONS[R_BUILT]++;
      long ns = System.nanoTime() - t0;
      buildNs += ns;
      buildNsMax = Math.max(buildNsMax, ns);
      return m;
   }

   private static void unlink(Mesh m) {
      int i = m.liveIndex;
      if (i < 0) {
         return;
      }
      Mesh last = LIVE.remove(LIVE.size() - 1);
      if (last != m) {
         LIVE.set(i, last);
         last.liveIndex = i;
      }
      m.liveIndex = -1;
   }

   private static void releaseAll(List<Slice> slices) {
      for (Slice s : slices) {
         s.alloc.release();
      }
   }

   private static final java.util.Set<String> NO_TWIN_LOGGED = new java.util.HashSet<>();

   private static void noteNoTwin(RenderType rt) {
      if (!io.github.aeterna.Tunables.devLogging) return;
      String name = ((RenderTypePrepareAccess)(Object)rt).aeterna$name();
      if (NO_TWIN_LOGGED.size() < 64 && NO_TWIN_LOGGED.add(name)) {
         Aeterna.LOG.info("[Retained][Text][NoTwin] renderType={} pipeline={} -> legacy path", name, rt.pipeline().getLocation());
      }
   }

   private static ByteBufferBuilder buildBuffer(int i) {
      while (BUILD_BUFFERS.size() <= i) {
         BUILD_BUFFERS.add(new ByteBufferBuilder(4096));
      }
      return BUILD_BUFFERS.get(i);
   }

   /** Glyph visitor writing into private buffers, one part per render-type run (= the legacy capture's part split). */
   private static final class Capture implements GlyphVisitor {
      DisplayMode mode = DisplayMode.NORMAL;
      final RenderType[] types = new RenderType[16];
      final BufferBuilder[] builders = new BufferBuilder[16];
      int partCount;
      boolean failed;

      void begin(DisplayMode mode) {
         this.mode = mode;
         this.partCount = 0;
         this.failed = false;
      }

      // Drains every builder still building (its bytes would otherwise prefix the next mesh built on the same buffer).
      void abort() {
         for (int i = 0; i < this.partCount; i++) {
            BufferBuilder b = this.builders[i];
            if (b != null && ((io.github.aeterna.mixin.BufferBuilderAccessor)b).aeterna$building()) {
               MeshData md = b.build();
               if (md != null) {
                  md.close();
               }
            }
            this.types[i] = null;
            this.builders[i] = null;
         }
         this.partCount = 0;
      }

      @Override
      public void acceptRenderable(TextRenderable renderable) {
         if (this.failed) {
            return;
         }
         RenderType rt = renderable.renderType(this.mode);
         if (rt.primitiveTopology() != PrimitiveTopology.QUADS) {
            this.failed = true;
            return;
         }
         int n = this.partCount;
         BufferBuilder builder;
         if (n > 0 && this.types[n - 1] == rt) {
            builder = this.builders[n - 1];
         } else {
            if (n == this.types.length) {
               this.failed = true;
               return;
            }
            builder = new BufferBuilder(buildBuffer(n), PrimitiveTopology.QUADS, rt.format());
            this.types[n] = rt;
            this.builders[n] = builder;
            this.partCount = n + 1;
         }
         renderable.render(IDENTITY, builder, 0, false);
      }
   }

   // ---------------------------------------------------------------- frame

   public static void beginFrame() {
      FRAME.clear();
      PASS.clear();
      poolIndex = 0;
      slicePoolIndex = 0;
      phaseMask = 0;
      prepared = false;
      frameInstances = null;
      maxIndexCount = 0;
      INSTANCES.beginFrame();
      net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
   }

   public static void clearAll() {
      while (!LIVE.isEmpty()) {
         LIVE.get(LIVE.size() - 1).retire();
      }
      FRAME.clear();
      PASS.clear();
      POOL.clear();
      SLICE_POOL.clear();
      poolIndex = 0;
      slicePoolIndex = 0;
      phaseMask = 0;
      prepared = false;
      frameInstances = null;
      INSTANCES.close();
   }

   /** Record-time check: every slice's type has compiled twins in the current pipeline cache (else the tag takes the CPU path). */
   public static boolean drawable(Mesh mesh) {
      for (Slice s : mesh.slices) {
         if (!RetainedPipelines.usable(s.access)) {
            REASONS[R_TWIN_FAILED]++;
            return false;
         }
      }
      return true;
   }

   /** Queues one name tag: its submit pose + light; the mesh never changes for either. */
   public static void queue(Mesh mesh, Matrix4fc pose, int light) {
      DrawItem item = obtain();
      item.mesh = mesh;
      item.instance = INSTANCES.add(pose, null, false, light, 0, -1);
      item.distSq = (double)pose.m30() * pose.m30() + (double)pose.m31() * pose.m31() + (double)pose.m32() * pose.m32();
      FRAME.add(item);
      for (Slice s : mesh.slices) {
         phaseMask |= phaseOf(s.seeThrough, s.access.aeterna$hasOit(), frameUseOit).bit();
         maxIndexCount = Math.max(maxIndexCount, s.indexCount);
      }
      REASONS[R_DRAWN]++;
      draws++;
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (phaseMask & phase.bit()) != 0;
   }

   public static void prepareFrame() {
      if (prepared || FRAME.isEmpty() || !isActive()) {
         return;
      }
      long t0 = System.nanoTime();
      prepared = true;
      frameInstances = INSTANCES.upload();
      if (maxIndexCount > 0) {
         AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
         seq.requestIndexCount(maxIndexCount);
         seq.resizeToRequestedIndexCount();
      }
      FRAME_SORT.sort(FRAME, BACK_TO_FRONT);
      for (int i = 0, n = FRAME.size(); i < n; i++) {
         for (Slice s : FRAME.get(i).mesh.slices) {
            GpuTextures.resolve(s.access);
         }
      }
      prepareNs += System.nanoTime() - t0;
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage stage, RenderPass pass, GpuPassState passState) {
      if (!prepared || !hasPhase(phase) || frameInstances == null || !isActive()) {
         return;
      }
      long t0 = System.nanoTime();
      typeTransformCount = 0;
      flush(phase, stage, pass, passState, true);
      flush(phase, stage, pass, passState, false);
      executeNs += System.nanoTime() - t0;
   }

   private static void flush(GpuPassPhase phase, @Nullable OitStage stage, RenderPass pass, GpuPassState passState, boolean backgrounds) {
      PASS.clear();
      slicePoolIndex = 0;
      for (int i = 0, n = FRAME.size(); i < n; i++) {
         DrawItem item = FRAME.get(i);
         Mesh mesh = item.mesh;
         if (mesh.isRetired()) {
            staleAtDraw++;
            continue;
         }
         Slice[] slices = mesh.slices;
         if (backgrounds) {
            if (slices.length > 1) {
               enqueue(item, slices[0], phase, stage, i);
            }
         } else {
            for (int s = slices.length > 1 ? 1 : 0; s < slices.length; s++) {
               enqueue(item, slices[s], phase, stage, i);
            }
         }
      }
      int count = PASS.size();
      if (count == 0) {
         return;
      }
      if (!groupSort || !PASS_GROUP_SORT.sort(PASS, PASS_KEYS)) {
         PASS_SORT.sort(PASS, GROUP_ORDER);
      } else if (shadowVerify) {
         // the grouped order must be GROUP_ORDER-sorted (equal full keys share one item, kept in list order by both sorts)
         groupSortChecks++;
         for (int i = 1; i < count; i++) {
            if (GROUP_ORDER.compare(PASS.get(i - 1), PASS.get(i)) > 0) {
               groupSortMismatches++;
               Aeterna.LOG.warn("[Retained][Text][GroupSortMismatch] index={} count={}", i, count);
               break;
            }
         }
      }
      Matrix4f baseMv = RenderSystem.getModelViewStack();
      AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      GpuBufferSlice instances = frameInstances;
      for (int i = 0; i < count; i++) {
         SliceDraw d = PASS.get(i);
         Slice s = d.slice;
         passState.bindPipeline(pass, d.pipeline);
         if (!passState.bindTextures(pass, s.renderType, s.access)) {
            continue;
         }
         passState.bindDynamicTransforms(pass, typeTransforms(s, baseMv));
         passState.bindIndexBuffer(pass, seq.getBuffer(s.indexCount), seq.type());
         passState.bindVertexBuffer(pass, s.bindSlice);
         passState.bindInstanceBuffer(pass, instances);
         pass.drawIndexed(s.indexCount, 1, 0, s.baseVertex, d.item.instance);
         drawCalls++;
         if (backgrounds) {
            backgroundDraws++;
         }
         switch (phase) {
            case SEE_THROUGH -> seeThroughDraws++;
            case OIT -> oitDraws++;
            default -> translucentDraws++;
         }
      }
   }

   // DynamicTransforms once per render type per pass (ModelViewMat = the frame's model view + the type's layering / texturing):
   // the pose lives in the instance, so every tag of a type shares one block.
   private static GpuBufferSlice typeTransforms(Slice s, Matrix4f baseMv) {
      for (int i = 0; i < typeTransformCount; i++) {
         if (TYPE_KEYS[i] == s.renderType) {
            return TYPE_TRANSFORMS[i];
         }
      }
      // a distinct matrix per write: the dynamic uniform storage keeps the written instance for its equality dedupe until
      // DynamicGpuData.reset (FrameMatrixPool)
      GpuBufferSlice slice = s.access.aeterna$usesDefaultDynamicTransform()
         ? RenderSystem.getDynamicUniforms().writeTransform(FrameMatrixPool.copy(baseMv))
         : s.access.aeterna$writeDynamicTransforms(baseMv);
      if (typeTransformCount == TYPE_KEYS.length) {
         TYPE_KEYS = java.util.Arrays.copyOf(TYPE_KEYS, typeTransformCount << 1);
         TYPE_TRANSFORMS = java.util.Arrays.copyOf(TYPE_TRANSFORMS, typeTransformCount << 1);
      }
      TYPE_KEYS[typeTransformCount] = s.renderType;
      TYPE_TRANSFORMS[typeTransformCount] = slice;
      typeTransformCount++;
      return slice;
   }

   private static void enqueue(DrawItem item, Slice s, GpuPassPhase phase, @Nullable OitStage stage, int order) {
      if (phaseOf(s.seeThrough, s.access.aeterna$hasOit(), frameUseOit) != phase) {
         return;
      }
      if (!s.cachedValid || s.cachedStage != stage) {
         s.cachedPipeline = RetainedPipelines.compiledTwin(s.access.aeterna$resolvePipeline(stage));
         s.cachedStage = stage;
         s.cachedValid = true;
      }
      if (s.cachedPipeline == null) {
         missingPipelineAtDraw++;
         return;
      }
      SliceDraw d;
      if (slicePoolIndex < SLICE_POOL.size()) {
         d = SLICE_POOL.get(slicePoolIndex++);
      } else {
         d = new SliceDraw();
         SLICE_POOL.add(d);
         slicePoolIndex++;
      }
      d.item = item;
      d.slice = s;
      d.pipeline = s.cachedPipeline;
      d.pipelineHash = System.identityHashCode(d.pipeline);
      d.renderTypeHash = System.identityHashCode(s.renderType);
      d.slabHash = System.identityHashCode(s.alloc.buffer);
      d.order = order;
      PASS.add(d);
   }

   /** Pipelines change on resource reload: drop the compiled cache of every live slice. */
   /** Resource reload installed new compiled pipelines: every slice re-resolves its twin. */
   public static void onPipelinesReloaded() {
      for (int i = 0, n = LIVE.size(); i < n; i++) {
         for (Slice s : LIVE.get(i).slices) {
            s.cachedValid = false;
            s.cachedPipeline = null;
         }
      }
   }

   private static DrawItem obtain() {
      if (poolIndex < POOL.size()) {
         return POOL.get(poolIndex++);
      }
      DrawItem d = new DrawItem();
      POOL.add(d);
      poolIndex++;
      return d;
   }

   private static final class DrawItem {
      Mesh mesh;
      int instance;
      double distSq;
   }

   private static final class SliceDraw {
      DrawItem item;
      Slice slice;
      CompiledRenderPipeline pipeline;
      int pipelineHash;
      int renderTypeHash;
      int slabHash;
      int order;
   }

   // ---------------------------------------------------------------- shadow verify

   private static final Capture SHADOW_CAPTURE = new Capture();
   private static int shadowLogs;

   /**
    * Shadow: bakes {@code text} the vanilla way (pose + light applied on the CPU, like TextFeatureRenderer's GlyphRenderer) and
    * compares it with what the GPU computes from the mesh and the instance (pose * local position, light from the instance).
    * Counts and logs a mismatch; never draws.
    */
   public static boolean shadowVerify(Mesh mesh, PreparedText text, DisplayMode mode, Matrix4fc pose, int light) {
      for (Slice s : mesh.slices) {
         if (s.local == null) {
            return true;
         }
      }
      shadowChecks++;
      Capture c = SHADOW_CAPTURE;
      c.begin(mode);
      ShadowVisitor v = SHADOW_VISITOR;
      v.capture = c;
      v.pose.set(pose);
      v.light = light;
      boolean ok;
      try {
         text.visit(v);
         ok = !c.failed && compareShadow(mesh, c, pose, light);
      } catch (Throwable t) {
         ok = false;
      }
      c.abort();
      if (!ok) {
         shadowMismatches++;
         if (shadowLogs++ < 32) {
            Aeterna.LOG.warn("[Retained][Text][ShadowMismatch] slices={} mode={} light={} pose=({},{},{})",
               mesh.slices.length, mode, light, pose.m30(), pose.m31(), pose.m32());
         }
      }
      return ok;
   }

   private static final ShadowVisitor SHADOW_VISITOR = new ShadowVisitor();

   private static final class ShadowVisitor implements GlyphVisitor {
      Capture capture;
      final Matrix4f pose = new Matrix4f();
      int light;

      @Override
      public void acceptRenderable(TextRenderable renderable) {
         Capture c = this.capture;
         RenderType rt = renderable.renderType(c.mode);
         int n = c.partCount;
         BufferBuilder builder;
         if (n > 0 && c.types[n - 1] == rt) {
            builder = c.builders[n - 1];
         } else {
            if (n == c.types.length) {
               c.failed = true;
               return;
            }
            builder = new BufferBuilder(buildBuffer(8 + n), PrimitiveTopology.QUADS, rt.format());
            c.types[n] = rt;
            c.builders[n] = builder;
            c.partCount = n + 1;
         }
         renderable.render(this.pose, builder, this.light, false);
      }
   }

   private static boolean compareShadow(Mesh mesh, Capture c, Matrix4fc pose, int light) {
      if (c.partCount != mesh.slices.length) {
         return false;
      }
      for (int i = 0; i < c.partCount; i++) {
         Slice s = mesh.slices[i];
         if (c.types[i] != s.renderType) {
            return false;
         }
         io.github.aeterna.mixin.BufferBuilderAccessor acc = (io.github.aeterna.mixin.BufferBuilderAccessor)c.builders[i];
         int count = acc.aeterna$vertices();
         if (count != s.vertexCount) {
            return false;
         }
         byte[] baked = new byte[count * s.format.getVertexSize()];
         io.github.aeterna.VertexReplay.copyLast(acc, count, baked, 0);
         byte[] expect = RetainedTextEngine.emulate(s.local, s.format, count, pose, light);
         if (!io.github.aeterna.VertexReplay.sameVertices(expect, baked, s.format, count, 0.0F, 0.0F, 0.0F)) {
            return false;
         }
      }
      return true;
   }

   /**
    * CPU emulation of the text twin's rebuilt inputs (TwinShaders TEXT) as vanilla would have baked them: position = pose * local, UV2 = light.
    * Pure; pinned by the tests against Matrix4f.transformPosition.
    */
   public static byte[] emulate(byte[] local, VertexFormat format, int count, Matrix4fc pose, int light) {
      int stride = format.getVertexSize();
      byte[] out = java.util.Arrays.copyOf(local, count * stride);
      ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder());
      int pos = io.github.aeterna.VertexReplay.positionOffset(format);
      var uv2 = format.getElement("UV2");
      for (int i = 0; i < count; i++) {
         int o = i * stride + pos;
         float x = b.getFloat(o);
         float y = b.getFloat(o + 4);
         float z = b.getFloat(o + 8);
         org.joml.Vector3f p = pose.transformPosition(x, y, z, new org.joml.Vector3f());
         b.putFloat(o, p.x).putFloat(o + 4, p.y).putFloat(o + 8, p.z);
         if (uv2 != null) {
            b.putInt(i * stride + uv2.offset(), light);
         }
      }
      return out;
   }

   public static String summary() {
      return String.format(java.util.Locale.ROOT,
         "meshes %d %dKB | inst %d ring %dKB | drawn %d built %d calls %d (bg %d st %d oit %d tr %d) | shadow %d/%d | order %s grouped %d fallback %d check %d/%d | inst binds %d skipped %d | vertex binds %d skipped %d slabSlices %d | sampler binds %d",
         meshesLive, meshBytesLive / 1024, INSTANCES.count(), INSTANCES.ringCapacity / 1024 * 3, REASONS[R_DRAWN], REASONS[R_BUILT],
         drawCalls, backgroundDraws, seeThroughDraws, oitDraws, translucentDraws, shadowMismatches, shadowChecks,
         groupSort ? "grouped" : "sorted", GroupStableSort.sorts, GroupStableSort.fallbacks, groupSortMismatches, groupSortChecks,
         GpuPassState.instanceBinds, GpuPassState.instanceBindsSkipped, GpuPassState.vertexBinds, GpuPassState.vertexBindsSkipped,
         GpuVertexSlabPool.residueSlices, GpuPassState.samplerBinds);
   }
}
