package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import io.github.aeterna.mixin.PoseStackPoseAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo;
import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Retained held / dropped / displayed items. One GPU mesh per (quad list, tint colors), written once by vanilla's own
 * VertexConsumer.putBakedQuad with an identity pose and light 0, so it holds exactly the model-local vertices. Everything vanilla
 * bakes per draw (pose, normal matrix, light, overlay) is an instance record, and the render type is picked at draw time: a
 * STANDARD-foil (enchanted) item draws the same mesh with the item's glint type (26.3 glint is single-pass: same vertices, the
 * glint UV comes from UV0 x the type's TextureMat). Draws of the same mesh + type are merged into one instanced draw.
 *
 * <p>vs the legacy ItemGpuBatchManager item path: no light / overlay / foil in the mesh key (a torch-lit sword no longer
 * re-uploads), no {@code Tunables.itemLegacyMinVertices} floor, translucent / OIT / glint items included, and the vertex shader
 * rebuilds the world-space normal and fog distance (the legacy path drew local-space vertices through vanilla shaders, so a
 * rotated item's lighting and fog used local-space values).
 */
public final class RetainedItemEngine {
   // A/B: Item & Name Tag Engine > Retained Items (off = legacy ItemGpuBatchManager item path).
   public static volatile boolean enabled = true;
   // A/B: enchanted (STANDARD foil) items through the retained mesh (off = they go to the CPU path, counted).
   public static volatile boolean glint = true;
   // Shadow: every retained draw also bakes the item the vanilla way on the CPU and compares it with mesh x instance.
   public static volatile boolean shadowVerify = false;

   public static final int R_DRAWN = 0;
   public static final int R_BUILT = 1;
   public static final int R_OFF = 2;
   public static final int R_NOT_PASS = 3;
   public static final int R_STATIC_HINT = 4;
   public static final int R_SPECIAL_FOIL = 5;
   public static final int R_GLINT_OFF = 6;
   public static final int R_NON_UNIFORM = 7;
   public static final int R_SORTED = 8;
   public static final int R_NO_TWIN = 9;
   public static final int R_UPLOAD_FAIL = 10;
   public static final int R_EMPTY = 11;
   public static final int R_VERIFY_ACTIVE = 12;
   public static final int R_TWIN_FAILED = 13;
   public static final int REASON_COUNT = 14;
   // off = retained engine switched off (legacy path ran); notPass = submit outside the level / hand frame; staticHint = baked into
   // a static region by VertexReplay instead; specialFoil = pose-dependent glint decal; mixedOrAnimated = quads of mixed render types or an animated sprite (ItemGpuBatchManager.inspectQuadList);
   // classicSort = a sorted translucent type GpuPassPhase leaves to vanilla; twinFailed = a twin of the type (any OIT stage) did not
   // compile this shader reload (RetainedPipelines, reason in the reload log / prof twinShaders).
   public static final String[] REASON_NAMES = {
      "drawn", "built", "off", "notPass", "staticHint", "specialFoil", "glintOff", "mixedOrAnimated", "classicSort", "noTwin", "uploadFail",
      "empty", "stateVerifier", "twinFailed"
   };
   public static final long[] REASONS = new long[REASON_COUNT];

   public static long meshUploads;
   public static long meshUploadBytes;
   public static long meshEvictions;
   public static long formatRebuilds;
   public static long meshBytesLive;
   public static long glintDraws;
   public static long instancedDraws;
   public static long drawCalls;
   public static long runInstances;
   public static long missingPipelineAtDraw;
   public static long staleAtDraw;
   public static long shadowChecks;
   public static long shadowMismatches;
   public static long buildNs;
   public static long buildNsMax;
   public static long executeNs;

   public static final RetainedInstanceStream LEVEL_INSTANCES = new RetainedInstanceStream("AeternaRetainedItems");
   public static final RetainedInstanceStream HAND_INSTANCES = new RetainedInstanceStream("AeternaRetainedHandItems");

   private static final MeshKey LOOKUP = new MeshKey();
   private static final LinkedHashMap<MeshKey, Mesh> MESHES = new LinkedHashMap<>(256, 0.75F, true);
   public static long capPressure;
   private static int frame;
   private static final PoseStack.Pose IDENTITY = new PoseStack().last();
   private static final QuadInstance BUILD_INSTANCE = new QuadInstance();
   private static ByteBufferBuilder buildBuffer;

   private static final List<Draw> SOLID = new ArrayList<>(128);
   private static final List<Draw> OIT = new ArrayList<>(64);
   private static final List<Draw> TRANSLUCENT = new ArrayList<>(64);
   // allocation-free stable sorts (ArrayList.sort's TimSort allocates a merge buffer per call of 32+ elements)
   private static final StableSort SOLID_SORT = new StableSort();
   private static final StableSort OIT_SORT = new StableSort();
   private static final StableSort TRANSLUCENT_SORT = new StableSort();
   private static final List<Draw> POOL = new ArrayList<>(256);
   private static int poolIndex;
   private static int phaseMask;
   private static boolean prepared;
   private static boolean handFrame;
   private static boolean frameUseOit;
   private static int maxIndexCount;
   private static @Nullable GpuBufferSlice frameInstances;
   private static final @Nullable RenderType[] TYPE_KEYS = new RenderType[16];
   private static final @Nullable GpuBufferSlice[] TYPE_TRANSFORMS = new GpuBufferSlice[16];
   private static int typeTransformCount;

   // merge order for SOLID / OIT: by render type then mesh, so identical items form one instanced draw
   private static final Comparator<Draw> GROUP = (a, b) -> {
      int c = Integer.compare(System.identityHashCode(a.renderType), System.identityHashCode(b.renderType));
      return c != 0 ? c : Integer.compare(a.mesh.id, b.mesh.id);
   };
   private static final Comparator<Draw> BACK_TO_FRONT = (a, b) -> Double.compare(b.distSq, a.distSq);

   private RetainedItemEngine() {
   }

   public static boolean isActive() {
      return enabled && Aeterna.enabled;
   }

   // ---------------------------------------------------------------- mesh

   static final class MeshKey {
      List<BakedQuad> quads;
      int[] tints;
      int hash;

      MeshKey set(List<BakedQuad> quads, int[] tints) {
         this.quads = quads;
         this.tints = tints;
         this.hash = System.identityHashCode(quads) * 31 + Arrays.hashCode(tints);
         return this;
      }

      MeshKey copy() {
         MeshKey k = new MeshKey();
         k.quads = this.quads;
         k.tints = this.tints.clone();
         k.hash = this.hash;
         return k;
      }

      @Override
      public boolean equals(Object o) {
         return o instanceof MeshKey k && k.quads == this.quads && Arrays.equals(k.tints, this.tints);
      }

      @Override
      public int hashCode() {
         return this.hash;
      }
   }

   public static final class Mesh {
      private static int nextId;
      final int id = nextId++;
      final GpuVertexSlabPool.Allocation alloc;
      // R1: slab-wide bind + vertex offset (draws from one slab share the bind)
      final GpuBufferSlice bindSlice;
      final int baseVertex;
      final int vertexCount;
      final int indexCount;
      // CPU copy for shadow verify only (null otherwise)
      final byte @Nullable [] local;
      final int bytes;
      final VertexFormat format;
      boolean retired;
      int usedFrame = Integer.MIN_VALUE;

      Mesh(GpuVertexSlabPool.Allocation alloc, int vertexCount, byte[] local, VertexFormat format) {
         this.alloc = alloc;
         // the stride of the uploaded bytes themselves
         int stride = GpuVertexSlabPool.Allocation.exactStride(local.length, vertexCount);
         this.bindSlice = alloc.bindSlice(stride);
         this.baseVertex = alloc.baseVertex(stride);
         this.vertexCount = vertexCount;
         this.indexCount = PrimitiveTopology.QUADS.indexCount(vertexCount);
         this.local = shadowVerify ? local : null;
         this.bytes = local.length;
         this.format = format;
      }

      boolean isRetired() {
         return this.retired || this.alloc.isClosed();
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            this.alloc.release();
            meshBytesLive -= this.bytes;
         }
      }
   }

   /** Model-local vertices exactly as vanilla's putBakedQuad writes them for identity pose, light 0, no overlay. */
   public static void writeLocal(VertexFormat format, List<BakedQuad> quads, int[] tints, BufferBuilder out) {
      QuadInstance qi = BUILD_INSTANCE;
      qi.setLightCoords(0);
      qi.setOverlayCoords(0);
      for (int i = 0, n = quads.size(); i < n; i++) {
         BakedQuad quad = quads.get(i);
         qi.setColor(layerColor(tints, quad.materialInfo()));
         out.putBakedQuad(IDENTITY, quad, qi);
      }
   }

   // = ItemFeatureRenderer.getLayerColorSafe(int[], MaterialInfo)
   public static int layerColor(int[] tints, MaterialInfo material) {
      if (!material.isTinted()) {
         return -1;
      }
      int layer = material.tintIndex();
      return layer >= 0 && layer < tints.length ? tints[layer] : -1;
   }

   private static @Nullable Mesh build(List<BakedQuad> quads, int[] tints, RenderType renderType) {
      long t0 = System.nanoTime();
      if (buildBuffer == null) {
         buildBuffer = new ByteBufferBuilder(8192);
      }
      VertexFormat format = renderType.format();
      BufferBuilder builder = new BufferBuilder(buildBuffer, PrimitiveTopology.QUADS, format);
      writeLocal(format, quads, tints, builder);
      MeshData md = builder.build();
      if (md == null) {
         REASONS[R_EMPTY]++;
         return null;
      }
      byte[] local;
      int count;
      try {
         count = md.drawState().vertexCount();
         ByteBuffer vb = md.vertexBuffer();
         local = new byte[vb.remaining()];
         vb.get(vb.position(), local);
      } finally {
         md.close();
      }
      GpuVertexSlabPool.Allocation alloc;
      try {
         alloc = GpuVertexSlabPool.allocate("AeternaRetainedItem", local.length);
         GpuRetainedPool.uploadSegments(alloc.buffer, alloc.byteOffset, List.of(local));
      } catch (Throwable t) {
         REASONS[R_UPLOAD_FAIL]++;
         Aeterna.LOG.error("[Retained][Item][UploadFail] bytes={} error={}", local.length, t.toString());
         return null;
      }
      meshUploads++;
      meshUploadBytes += local.length;
      meshBytesLive += local.length;
      REASONS[R_BUILT]++;
      long ns = System.nanoTime() - t0;
      buildNs += ns;
      buildNsMax = Math.max(buildNsMax, ns);
      return new Mesh(alloc, count, local, format);
   }

   // ---------------------------------------------------------------- submit

   /**
    * Takes an item submit (true = queued, vanilla skipped) or counts why not. {@code renderType} = the uniform item render type of
    * the quad list for this foil (ItemGpuBatchManager.resolveUniformItemRenderType), null when not uniform.
    */
   public static boolean tryItem(ItemFeatureRenderer.Submit submit, @Nullable RenderType renderType, boolean handPass) {
      FoilType foil = submit.foilType();
      if (foil == FoilType.SPECIAL) {
         REASONS[R_SPECIAL_FOIL]++;
         return false;
      }
      if (foil == FoilType.STANDARD && !glint) {
         REASONS[R_GLINT_OFF]++;
         return false;
      }
      if (renderType == null || renderType.primitiveTopology() != PrimitiveTopology.QUADS) {
         REASONS[R_NON_UNIFORM]++;
         return false;
      }
      GpuPassPhase phase = GpuPassPhase.classify(renderType, frameUseOit);
      if (phase != GpuPassPhase.SOLID && phase != GpuPassPhase.OIT && phase != GpuPassPhase.TRANSLUCENT) {
         REASONS[R_SORTED]++;
         return false;
      }
      if (RetainedPipelines.twinFor(renderType.pipeline()) == null) {
         REASONS[R_NO_TWIN]++;
         return false;
      }
      if (!RetainedPipelines.usable((RenderTypePrepareAccess)(Object)renderType)) {
         REASONS[R_TWIN_FAILED]++;
         return false;
      }
      List<BakedQuad> quads = submit.quads();
      Mesh mesh = MESHES.get(LOOKUP.set(quads, submit.tintLayers()));
      // the glint and plain item types share the ENTITY format; a type with another format (modded) gets its own build
      if (mesh == null || mesh.isRetired() || mesh.format != renderType.format()) {
         if (mesh != null) {
            if (!mesh.isRetired()) {
               formatRebuilds++;
            }
            MESHES.remove(LOOKUP);
            mesh.retire();
         }
         mesh = build(quads, submit.tintLayers(), renderType);
         if (mesh == null) {
            return false;
         }
         MESHES.put(LOOKUP.copy(), mesh);
         trim();
      }
      mesh.usedFrame = frame;
      if (handPass && phase == GpuPassPhase.OIT) {
         phase = GpuPassPhase.TRANSLUCENT;
      }
      PoseStack.Pose pose = submit.pose();
      if (shadowVerify) {
         shadowVerify(mesh, quads, submit.tintLayers(), pose, submit.lightCoords(), submit.overlayCoords());
      }
      Draw d = obtain();
      d.mesh = mesh;
      d.renderType = renderType;
      d.access = (RenderTypePrepareAccess)(Object)renderType;
      d.pose.set(pose.pose());
      d.normal.set(pose.normal());
      d.normalize = !((PoseStackPoseAccessor)(Object)pose).aeterna$trustedNormals();
      d.light = submit.lightCoords();
      d.overlay = submit.overlayCoords();
      d.distSq = (double)d.pose.m30() * d.pose.m30() + (double)d.pose.m31() * d.pose.m31() + (double)d.pose.m32() * d.pose.m32();
      d.phase = phase;
      (phase == GpuPassPhase.SOLID ? SOLID : phase == GpuPassPhase.OIT ? OIT : TRANSLUCENT).add(d);
      phaseMask |= phase.bit();
      maxIndexCount = Math.max(maxIndexCount, mesh.indexCount);
      if (foil == FoilType.STANDARD) {
         glintDraws++;
      }
      REASONS[R_DRAWN]++;
      return true;
   }

   // Least recently drawn first; a mesh queued this render frame is never retired (it would vanish for a frame): over the cap
   // until older meshes exist.
   static void trim() {
      int cap = Math.max(1, Tunables.itemMeshCap);
      if (MESHES.size() <= cap) {
         return;
      }
      Iterator<Mesh> it = MESHES.values().iterator();
      while (MESHES.size() > cap && it.hasNext()) {
         Mesh m = it.next();
         if (m.usedFrame == frame) {
            capPressure++;
            return;
         }
         it.remove();
         m.retire();
         meshEvictions++;
      }
   }

   // ---------------------------------------------------------------- frame (level frame, then hand frame, in one render frame)

   public static void beginFrame(boolean hand) {
      if (!hand) {
         frame++;
      }
      SOLID.clear();
      OIT.clear();
      TRANSLUCENT.clear();
      poolIndex = 0;
      phaseMask = 0;
      prepared = false;
      handFrame = hand;
      maxIndexCount = 0;
      frameInstances = null;
      (hand ? HAND_INSTANCES : LEVEL_INSTANCES).beginFrame();
      net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
   }

   public static void endHandFrame() {
      SOLID.clear();
      OIT.clear();
      TRANSLUCENT.clear();
      poolIndex = 0;
      phaseMask = 0;
      prepared = false;
      handFrame = false;
   }

   public static void onWorldSwap() {
      endHandFrame();
   }

   public static void clearAll() {
      for (Mesh m : MESHES.values()) {
         m.retire();
      }
      MESHES.clear();
      endHandFrame();
      POOL.clear();
      LEVEL_INSTANCES.close();
      HAND_INSTANCES.close();
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (phaseMask & phase.bit()) != 0;
   }

   public static void prepareFrame() {
      if (prepared || phaseMask == 0 || !isActive()) {
         return;
      }
      prepared = true;
      RetainedInstanceStream stream = handFrame ? HAND_INSTANCES : LEVEL_INSTANCES;
      SOLID_SORT.sort(SOLID, GROUP);
      OIT_SORT.sort(OIT, GROUP);
      TRANSLUCENT_SORT.sort(TRANSLUCENT, BACK_TO_FRONT);
      // instance records in final draw order, so each run of one mesh + type is a contiguous instance range
      writeInstances(stream, SOLID);
      writeInstances(stream, OIT);
      writeInstances(stream, TRANSLUCENT);
      frameInstances = stream.upload();
      if (maxIndexCount > 0) {
         AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
         seq.requestIndexCount(maxIndexCount);
         seq.resizeToRequestedIndexCount();
      }
      resolve(SOLID);
      resolve(OIT);
      resolve(TRANSLUCENT);
   }

   private static void writeInstances(RetainedInstanceStream stream, List<Draw> list) {
      for (int i = 0, n = list.size(); i < n; i++) {
         Draw d = list.get(i);
         d.instance = stream.add(d.pose, d.normal, d.normalize, d.light, d.overlay, -1);
      }
   }

   private static void resolve(List<Draw> list) {
      RenderType last = null;
      for (int i = 0, n = list.size(); i < n; i++) {
         RenderType rt = list.get(i).renderType;
         if (rt != last) {
            GpuTextures.resolve(list.get(i).access);
            last = rt;
         }
      }
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage stage, RenderPass pass, GpuPassState passState) {
      if (!prepared || !hasPhase(phase) || frameInstances == null || !isActive()) {
         return;
      }
      List<Draw> list = phase == GpuPassPhase.SOLID ? SOLID : phase == GpuPassPhase.OIT ? OIT : phase == GpuPassPhase.TRANSLUCENT ? TRANSLUCENT : null;
      if (list == null || list.isEmpty()) {
         return;
      }
      long t0 = System.nanoTime();
      typeTransformCount = 0;
      Matrix4f baseMv = RenderSystem.getModelViewStack();
      AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      GpuBufferSlice instances = frameInstances;
      int n = list.size();
      int i = 0;
      while (i < n) {
         Draw first = list.get(i);
         int run = 1;
         while (i + run < n) {
            Draw next = list.get(i + run);
            if (next.mesh != first.mesh || next.renderType != first.renderType || next.instance != first.instance + run) {
               break;
            }
            run++;
         }
         i += run;
         Mesh mesh = first.mesh;
         if (mesh.isRetired()) {
            staleAtDraw++;
            continue;
         }
         CompiledRenderPipeline compiled = RetainedPipelines.compiledTwin(first.access.aeterna$resolvePipeline(stage));
         if (compiled == null) {
            missingPipelineAtDraw++;
            continue;
         }
         passState.bindPipeline(pass, compiled);
         if (!passState.bindTextures(pass, first.renderType, first.access)) {
            continue;
         }
         passState.bindDynamicTransforms(pass, typeTransforms(first, baseMv));
         passState.bindIndexBuffer(pass, seq.getBuffer(mesh.indexCount), seq.type());
         passState.bindVertexBuffer(pass, mesh.bindSlice);
         passState.bindInstanceBuffer(pass, instances);
         pass.drawIndexed(mesh.indexCount, run, 0, mesh.baseVertex, first.instance);
         drawCalls++;
         runInstances += run;
         if (run > 1) {
            instancedDraws++;
         }
      }
      executeNs += System.nanoTime() - t0;
   }

   // One DynamicTransforms block per render type per pass: ModelViewMat = the frame's model view (+ layering), TextureMat = the
   // type's texturing (the glint scroll). The item's pose is in the instance.
   private static GpuBufferSlice typeTransforms(Draw d, Matrix4f baseMv) {
      for (int i = 0; i < typeTransformCount; i++) {
         if (TYPE_KEYS[i] == d.renderType) {
            return TYPE_TRANSFORMS[i];
         }
      }
      GpuBufferSlice slice = d.access.aeterna$usesDefaultDynamicTransform()
         ? RenderSystem.getDynamicUniforms().writeTransform(FrameMatrixPool.copy(baseMv))
         : d.access.aeterna$writeDynamicTransforms(baseMv);
      if (typeTransformCount < TYPE_KEYS.length) {
         TYPE_KEYS[typeTransformCount] = d.renderType;
         TYPE_TRANSFORMS[typeTransformCount] = slice;
         typeTransformCount++;
      }
      return slice;
   }

   private static Draw obtain() {
      if (poolIndex < POOL.size()) {
         return POOL.get(poolIndex++);
      }
      Draw d = new Draw();
      POOL.add(d);
      poolIndex++;
      return d;
   }

   private static final class Draw {
      Mesh mesh;
      RenderType renderType;
      RenderTypePrepareAccess access;
      final Matrix4f pose = new Matrix4f();
      final Matrix3f normal = new Matrix3f();
      boolean normalize;
      int light;
      int overlay;
      double distSq;
      GpuPassPhase phase;
      int instance;
   }

   public static int meshCount() {
      return MESHES.size();
   }

   // ---------------------------------------------------------------- CPU emulation of the item twin (TwinShaders ITEM) + shadow verify

   /** item twin aeterna_light: = LightCoordsUtil.lightCoordsWithEmission(light, emission) given the mesh's UV2. */
   public static int emulateLight(int light, int meshUv2) {
      if (meshUv2 == 0) {
         return light;
      }
      int u = light & 0xFFFF;
      int v = light >>> 16;
      int eu = (meshUv2 & 0xFFFF) >> 4;
      int ev = (meshUv2 >>> 16) >> 4;
      return (Math.max((u >> 4) & 15, eu) << 4) | (Math.max((v >> 4) & 15, ev) << 4) << 16;
   }

   /** item twin normal: normal matrix x local, normalize when untrusted, BufferBuilder.normalIntValue quantization. */
   public static byte quantizeNormal(float c) {
      return (byte)((int)(Math.clamp(c, -1.0F, 1.0F) * 127.0F) & 0xFF);
   }

   /** What the item twin feeds the rasterizer for this mesh + instance, as the vertex bytes vanilla would have baked. */
   public static byte[] emulate(byte[] local, VertexFormat format, int count, Matrix4fc pose, Matrix3fc normal, boolean normalize, int light, int overlay) {
      int stride = format.getVertexSize();
      byte[] out = Arrays.copyOf(local, count * stride);
      ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder());
      int pos = format.getElement("Position").offset();
      var uv1 = format.getElement("UV1");
      var uv2 = format.getElement("UV2");
      var nrm = format.getElement("Normal");
      Vector3f p = new Vector3f();
      Vector3f n = new Vector3f();
      for (int i = 0; i < count; i++) {
         int v = i * stride;
         pose.transformPosition(b.getFloat(v + pos), b.getFloat(v + pos + 4), b.getFloat(v + pos + 8), p);
         b.putFloat(v + pos, p.x).putFloat(v + pos + 4, p.y).putFloat(v + pos + 8, p.z);
         if (uv1 != null) {
            b.putInt(v + uv1.offset(), overlay);
         }
         if (uv2 != null) {
            b.putInt(v + uv2.offset(), emulateLight(light, b.getInt(v + uv2.offset())));
         }
         if (nrm != null) {
            int o = v + nrm.offset();
            normal.transform(b.get(o) / 127.0F, b.get(o + 1) / 127.0F, b.get(o + 2) / 127.0F, n);
            if (normalize) {
               n.normalize();
            }
            b.put(o, quantizeNormal(n.x)).put(o + 1, quantizeNormal(n.y)).put(o + 2, quantizeNormal(n.z));
         }
      }
      return out;
   }

   private static final QuadInstance SHADOW_INSTANCE = new QuadInstance();
   private static ByteBufferBuilder shadowBuffer;
   private static int shadowLogs;

   static boolean shadowVerify(Mesh mesh, List<BakedQuad> quads, int[] tints, PoseStack.Pose pose, int light, int overlay) {
      if (mesh.local == null) {
         return true;
      }
      shadowChecks++;
      if (shadowBuffer == null) {
         shadowBuffer = new ByteBufferBuilder(8192);
      }
      BufferBuilder builder = new BufferBuilder(shadowBuffer, PrimitiveTopology.QUADS, mesh.format);
      QuadInstance qi = SHADOW_INSTANCE;
      qi.setLightCoords(light);
      qi.setOverlayCoords(overlay);
      for (int i = 0, n = quads.size(); i < n; i++) {
         BakedQuad quad = quads.get(i);
         qi.setColor(layerColor(tints, quad.materialInfo()));
         builder.putBakedQuad(pose, quad, qi);
      }
      boolean ok;
      MeshData md = builder.build();
      if (md == null) {
         ok = mesh.vertexCount == 0;
      } else {
         try {
            ByteBuffer vb = md.vertexBuffer();
            byte[] baked = new byte[vb.remaining()];
            vb.get(vb.position(), baked);
            boolean normalize = !((PoseStackPoseAccessor)(Object)pose).aeterna$trustedNormals();
            byte[] expect = emulate(mesh.local, mesh.format, mesh.vertexCount, pose.pose(), pose.normal(), normalize, light, overlay);
            ok = md.drawState().vertexCount() == mesh.vertexCount
               && io.github.aeterna.VertexReplay.sameVertices(expect, baked, mesh.format, mesh.vertexCount, 0.0F, 0.0F, 0.0F);
         } finally {
            md.close();
         }
      }
      if (!ok) {
         shadowMismatches++;
         if (shadowLogs++ < 32) {
            Aeterna.LOG.warn("[Retained][Item][ShadowMismatch] vertices={} light={} overlay={} pose=({},{},{})",
               mesh.vertexCount, light, overlay, pose.pose().m30(), pose.pose().m31(), pose.pose().m32());
         }
      }
      return ok;
   }

   public static String summary() {
      return String.format(java.util.Locale.ROOT,
         "meshes %d %dKB evict %d fmt %d | drawn %d built %d glint %d | calls %d inst %d merged %d | shadow %d/%d",
         MESHES.size(), meshBytesLive / 1024, meshEvictions, formatRebuilds, REASONS[R_DRAWN], REASONS[R_BUILT], glintDraws, drawCalls, runInstances,
         instancedDraws, shadowMismatches, shadowChecks);
   }
}
