package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import io.github.aeterna.HintHolder;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.mixin.BufferBuilderAccessor;
import io.github.aeterna.mixin.RenderTypeFeatureRendererInvoker;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.object.skull.SkullModelBase;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo;
import net.minecraft.util.Unit;
import net.minecraft.world.level.Level;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

// moving items (held, worn skulls, bobbing drops) bypass static residency: verts from vanilla ItemFeatureRenderer captured once,
// inverted to item-local space, uploaded; later frames draw buffer w/ per-frame pose
public final class ItemGpuBatchManager {
   // Legacy item path floor; live value Tunables.itemLegacyMinVertices (the retained engine has none).
   public static final int MIN_DYNAMIC_GPU_VERTICES = io.github.aeterna.Tunables.DEF_ITEM_LEGACY_MIN_VERTICES;
   private static final VarHandle FLOAT_NATIVE = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.nativeOrder());
   // A/B: quad-list info cache evicts its least recently used quarter when full (off = old clear-everything at the cap).
   public static volatile boolean quadListLru = true;
   public static long quadListHits;
   public static long quadListMisses;
   public static long quadListEvictions;
   public static long quadListClears;
   private static long quadListTick;
   private static final int[] EMPTY_INTS = new int[0];
   private static final Key LOOKUP_KEY = new Key();
   private static final IdentityHashMap<List<BakedQuad>, QuadListInfo> QUAD_LIST_CACHE = new IdentityHashMap<>(256);

   private static final LinkedHashMap<Key, ItemMesh> MESH_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<Key, ItemMesh> eldest) {
         if (this.size() > Math.max(1, io.github.aeterna.Tunables.itemMeshCap)) {
            eldest.getValue().retire();
            return true;
         }
         return false;
      }
   };

   private static final List<DrawItem> SOLID_DRAWS = new ArrayList<>(128);
   private static final List<DrawItem> OIT_DRAWS = new ArrayList<>(64);
   private static final List<DrawItem> TRANSLUCENT_DRAWS = new ArrayList<>(64);
   // allocation-free stable sorts (ArrayList.sort's TimSort allocates a merge buffer per call of 32+ elements)
   private static final StableSort TRANSLUCENT_SORT = new StableSort();
   private static final StableSort SOLID_SORT = new StableSort();
   private static final List<DrawItem> POOL_ITEMS = new ArrayList<>(128);
   private static final int[] MAX_INDEX_BY_TOPOLOGY = new int[PrimitiveTopology.values().length];
   private static final Matrix4f SCRATCH_INV_POSE = new Matrix4f();
   private static final Matrix3f SCRATCH_INV_NORM = new Matrix3f();
   private static final Vector3f SCRATCH_VEC = new Vector3f();

   private static final Comparator<DrawItem> SOLID_ORDER = (a, b) -> {
      int p = Integer.compare(System.identityHashCode(a.pipeline), System.identityHashCode(b.pipeline));
      if (p != 0) {
         return p;
      }
      int r = Integer.compare(System.identityHashCode(a.mesh.renderType), System.identityHashCode(b.mesh.renderType));
      return r != 0 ? r : Integer.compare(System.identityHashCode(a.mesh), System.identityHashCode(b.mesh));
   };
   private static final Comparator<DrawItem> BACK_TO_FRONT = (a, b) -> Double.compare(b.distSq, a.distSq);

   private static @Nullable Level activeLevel;
   private static int framePhaseMask;
   private static boolean preparedThisFrame;
   private static boolean frameUseOit;
   // SubmitNodeStorage of GameRenderer.renderItemInHand; cf GpuRegionBatchManager.activeLevelStorage
   private static @Nullable Object activeHandStorage;
   private static boolean preparingHandFrame;
   private static int activePoolIndex;

   private static @Nullable BufferBuilder captureBuilder;
   private static @Nullable RenderType captureRenderType;
   private static @Nullable Pose capturePose;
   private static @Nullable Key pendingKey;
   private static int captureStartVertex;

   public static long meshUploads;
   public static long itemHits;
   public static long itemDraws;

   private ItemGpuBatchManager() {
   }

   public static void syncLevel(@Nullable Level level) {
      if (level != activeLevel) {
         onWorldSwap();
         activeLevel = level;
      }
   }

   public static void onWorldSwap() {
      RetainedItemEngine.onWorldSwap();
      SOLID_DRAWS.clear();
      OIT_DRAWS.clear();
      TRANSLUCENT_DRAWS.clear();
      activePoolIndex = 0;
      activeLevel = null;
      framePhaseMask = 0;
      preparedThisFrame = false;
      activeHandStorage = null;
      preparingHandFrame = false;
      clearCapture();
   }

   public static void clearAll() {
      RetainedItemEngine.clearAll();
      for (ItemMesh mesh : MESH_CACHE.values()) {
         mesh.retire();
      }
      MESH_CACHE.clear();
      SOLID_DRAWS.clear();
      OIT_DRAWS.clear();
      TRANSLUCENT_DRAWS.clear();
      QUAD_LIST_CACHE.clear();
      POOL_ITEMS.clear();
      activePoolIndex = 0;
      activeLevel = null;
      framePhaseMask = 0;
      preparedThisFrame = false;
      activeHandStorage = null;
      preparingHandFrame = false;
      clearCapture();
   }

   public static boolean isHandPassActive() {
      return preparingHandFrame;
   }

   public static boolean isActiveHandStorage(@Nullable Object storage) {
      return storage != null && storage == activeHandStorage;
   }

   public static boolean setPreparingHandFrame(boolean preparing) {
      boolean previous = preparingHandFrame;
      preparingHandFrame = preparing;
      return previous;
   }

   public static void beginHandPass(@Nullable Object storage) {
      RetainedItemEngine.beginFrame(true);
      activeHandStorage = storage;
      preparingHandFrame = false;
      if (!SOLID_DRAWS.isEmpty()) {
         SOLID_DRAWS.clear();
      }
      if (!OIT_DRAWS.isEmpty()) {
         OIT_DRAWS.clear();
      }
      if (!TRANSLUCENT_DRAWS.isEmpty()) {
         TRANSLUCENT_DRAWS.clear();
      }
      activePoolIndex = 0;
      framePhaseMask = 0;
      preparedThisFrame = false;
      Minecraft mc = Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
      Arrays.fill(MAX_INDEX_BY_TOPOLOGY, 0);
      clearCapture();
   }

   public static void endHandPass() {
      RetainedItemEngine.endHandFrame();
      activeHandStorage = null;
      preparingHandFrame = false;
      if (!SOLID_DRAWS.isEmpty()) {
         SOLID_DRAWS.clear();
      }
      if (!OIT_DRAWS.isEmpty()) {
         OIT_DRAWS.clear();
      }
      if (!TRANSLUCENT_DRAWS.isEmpty()) {
         TRANSLUCENT_DRAWS.clear();
      }
      activePoolIndex = 0;
      framePhaseMask = 0;
      preparedThisFrame = false;
      clearCapture();
   }

   public static @Nullable RenderType resolveUniformItemRenderType(List<BakedQuad> quads, boolean glint) {
      QuadListInfo info = QUAD_LIST_CACHE.get(quads);
      long tick = ++quadListTick;
      if (info == null) {
         quadListMisses++;
         info = inspectQuadList(quads);
         int cap = Math.max(4, io.github.aeterna.Tunables.itemQuadListCap);
         if (QUAD_LIST_CACHE.size() >= cap) {
            if (quadListLru) {
               evictOldestQuarter(cap);
            } else {
               quadListEvictions += QUAD_LIST_CACHE.size();
               quadListClears++;
               QUAD_LIST_CACHE.clear();
            }
         }
         QUAD_LIST_CACHE.put(quads, info);
      } else {
         quadListHits++;
      }
      info.lastUse = tick;
      return glint ? info.glintType : info.normalType;
   }

   // drops every entry older than the cap/4-th most recent use: O(n) once per cap/4 misses, never a full flush
   private static void evictOldestQuarter(int cap) {
      long newest = quadListTick;
      long cutoff = newest - (cap - cap / 4);
      int before = QUAD_LIST_CACHE.size();
      QUAD_LIST_CACHE.values().removeIf(i -> i.lastUse <= cutoff);
      if (QUAD_LIST_CACHE.size() >= cap) {
         // all recent (cap distinct lists inside the window): fall back to dropping the oldest by sort
         long[] uses = new long[QUAD_LIST_CACHE.size()];
         int k = 0;
         for (QuadListInfo i : QUAD_LIST_CACHE.values()) {
            uses[k++] = i.lastUse;
         }
         Arrays.sort(uses);
         long c2 = uses[uses.length / 4];
         QUAD_LIST_CACHE.values().removeIf(i -> i.lastUse <= c2);
      }
      quadListEvictions += before - QUAD_LIST_CACHE.size();
   }

   private static QuadListInfo inspectQuadList(List<BakedQuad> quads) {
      if (quads.isEmpty()) {
         return new QuadListInfo(null, null);
      }
      MaterialInfo first = quads.getFirst().materialInfo();
      if (first.sprite().isAnimated()) {
         return new QuadListInfo(null, null);
      }
      RenderType normal = first.itemRenderType();
      RenderType glint = first.itemGlintRenderType();
      for (int i = 1, n = quads.size(); i < n; i++) {
         MaterialInfo mat = quads.get(i).materialInfo();
         if (mat.sprite().isAnimated()) {
            return new QuadListInfo(null, null);
         }
         if (normal != null && mat.itemRenderType() != normal) {
            normal = null;
         }
         if (glint != null && mat.itemGlintRenderType() != glint) {
            glint = null;
         }
      }
      if (normal == null && glint == null) {
         return new QuadListInfo(null, null);
      }
      return new QuadListInfo(normal, glint);
   }

   public static void beginFrame() {
      RetainedItemEngine.beginFrame(false);
      SOLID_DRAWS.clear();
      OIT_DRAWS.clear();
      TRANSLUCENT_DRAWS.clear();
      activePoolIndex = 0;
      framePhaseMask = 0;
      preparedThisFrame = false;
      Minecraft mc = Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
      Arrays.fill(MAX_INDEX_BY_TOPOLOGY, 0);
      clearCapture();
   }

   public static boolean shouldRetainDynamicMesh(@Nullable GpuPassPhase phase, int vertexCount) {
      return shouldRetainDynamicMesh(phase, vertexCount, false);
   }

   public static boolean shouldRetainDynamicMesh(@Nullable GpuPassPhase phase, int vertexCount, boolean isHandPass) {
      return phase == GpuPassPhase.SOLID && (isHandPass || vertexCount >= io.github.aeterna.Tunables.itemLegacyMinVertices);
   }

   public static boolean isCapturing() {
      return captureBuilder != null;
   }

   public static void resetStats() {
      meshUploads = 0L;
      itemHits = 0L;
      itemDraws = 0L;
   }

   public static boolean tryBeginItem(Object renderer, ItemFeatureRenderer.Submit submit) {
      clearCapture();
      if (!Aeterna.enabled) {
         return false;
      }
      if (!GpuRegionBatchManager.isLevelPassActive() && !preparingHandFrame || StateVerifier.active) {
         if (RetainedItemEngine.isActive()) {
            RetainedItemEngine.REASONS[StateVerifier.active ? RetainedItemEngine.R_VERIFY_ACTIVE : RetainedItemEngine.R_NOT_PASS]++;
         }
         return false;
      }
      if (!RetainedItemEngine.enabled) {
         RetainedItemEngine.REASONS[RetainedItemEngine.R_OFF]++;
      }
      VertexReplay.Hint hint = ((HintHolder)(Object)submit).aeterna$hint();
      // non-animated hint -> VertexReplay (SubmitReplay bakes into static RegionCell); animated (mob held weapons) -> GPU
      if (hint != null && !VertexReplay.isAnimatedHint(hint)) {
         if (RetainedItemEngine.isActive()) {
            RetainedItemEngine.REASONS[RetainedItemEngine.R_STATIC_HINT]++;
         }
         return false;
      }
      // prepareMainSubmit only ever sees outlineColor == 0 (ItemFeatureRenderer.prepareSubmit routes outlines elsewhere)
      if (RetainedItemEngine.isActive()) {
         RenderType retainedType = submit.foilType() == FoilType.SPECIAL
            ? null
            : resolveUniformItemRenderType(submit.quads(), submit.foilType() == FoilType.STANDARD);
         return RetainedItemEngine.tryItem(submit, retainedType, preparingHandFrame);
      }
      if (submit.outlineColor() != 0 || submit.foilType() == FoilType.SPECIAL) {
         return false;
      }

      List<BakedQuad> quads = submit.quads();
      if (!preparingHandFrame && quads.size() * 4 < io.github.aeterna.Tunables.itemLegacyMinVertices) {
         return false;
      }
      boolean glint = submit.foilType() == FoilType.STANDARD;
      RenderType renderType = resolveUniformItemRenderType(quads, glint);
      if (renderType == null || renderType.primitiveTopology() != PrimitiveTopology.QUADS) {
         return false;
      }
      if (GpuPassPhase.classify(renderType, frameUseOit) != GpuPassPhase.SOLID) {
         return false;
      }

      LOOKUP_KEY.setItem(quads, renderType, submit.foilType(), submit.tintLayers(), submit.lightCoords(), submit.overlayCoords());
      return tryHitOrArmCapture(renderer, renderType, submit.pose());
   }

   public static boolean tryBeginModel(Object renderer, ModelFeatureRenderer.Submit<?> submit) {
      clearCapture();
      if (!Aeterna.enabled
         || !GpuRegionBatchManager.isLevelPassActive()
         || StateVerifier.active) {
         return false;
      }
      HintHolder holder = (HintHolder)(Object)submit;
      if (holder.aeterna$hint() != null || holder.aeterna$skull() != null) {
         return false;
      }
      if (submit.uvMapping() != null || submit.sheetedDecalPose() != null) {
         return false;
      }
      RenderType renderType = submit.renderType();
      if (renderType.isOutline() || renderType.primitiveTopology() != PrimitiveTopology.QUADS) {
         return false;
      }
      if (GpuPassPhase.classify(renderType, frameUseOit) != GpuPassPhase.SOLID) {
         return false;
      }
      Object state = submit.state();
      if (state != Unit.INSTANCE && !(state instanceof Float) && !(state instanceof SkullModelBase.State)) {
         return false;
      }

      LOOKUP_KEY.setModel(submit.model(), state, renderType, submit.tintedColor(), submit.lightCoords(), submit.overlayCoords());
      return tryHitOrArmCapture(renderer, renderType, submit.pose());
   }

   private static boolean tryHitOrArmCapture(Object renderer, RenderType renderType, Pose pose) {
      ItemMesh mesh = MESH_CACHE.get(LOOKUP_KEY);
      if (mesh != null && !mesh.retired && !mesh.allocation.isClosed()) {
         queueDraw(mesh, pose.pose());
         itemHits++;
         return true;
      }

      VertexConsumer consumer = ((RenderTypeFeatureRendererInvoker)renderer).aeterna$getVertexBuilder(renderType);
      if (consumer instanceof BufferBuilder builder) {
         BufferBuilderAccessor acc = (BufferBuilderAccessor)builder;
         if (acc.aeterna$building() && acc.aeterna$elementsToFill() == 0) {
            captureBuilder = builder;
            captureRenderType = renderType;
            capturePose = pose;
            pendingKey = LOOKUP_KEY.copy();
            captureStartVertex = acc.aeterna$vertices();
         }
      }
      return false;
   }

   public static void endCapture() {
      BufferBuilder builder = captureBuilder;
      RenderType renderType = captureRenderType;
      Pose pose = capturePose;
      Key key = pendingKey;
      int startVertex = captureStartVertex;
      clearCapture();

      if (builder == null || renderType == null || pose == null || key == null) {
         return;
      }
      BufferBuilderAccessor acc = (BufferBuilderAccessor)builder;
      int count = acc.aeterna$vertices() - startVertex;
      if (count <= 0 || acc.aeterna$elementsToFill() != 0) {
         return;
      }

      boolean useOit = Minecraft.getInstance().gameRenderer.useImprovedTransparency();
      GpuPassPhase phase = GpuPassPhase.classify(renderType, useOit);
      if (!shouldRetainDynamicMesh(phase, count, preparingHandFrame)) {
         return;
      }
      VertexFormat format = acc.aeterna$format();
      int posOffset = VertexReplay.positionOffset(format);
      if (posOffset < 0) {
         return;
      }
      int normalOffset = VertexReplay.normalOffset(format);

      Matrix4fc poseMat = pose.pose();
      float det = poseMat.determinant();
      if (!Float.isFinite(det) || Math.abs(det) <= 1.0E-8F) {
         return;
      }
      SCRATCH_INV_POSE.set(poseMat).invert();
      SCRATCH_INV_NORM.set(pose.normal()).invert();
      if (!Float.isFinite(SCRATCH_INV_POSE.m00()) || !Float.isFinite(SCRATCH_INV_NORM.m00())) {
         return;
      }

      int stride = format.getVertexSize();
      int totalBytes = count * stride;
      byte[] captured = new byte[totalBytes];
      VertexReplay.copyLast(acc, count, captured, 0);

      byte[] local = toItemLocal(captured, stride, posOffset, normalOffset, count, SCRATCH_INV_POSE, SCRATCH_INV_NORM);

      GpuVertexSlabPool.Allocation alloc = GpuVertexSlabPool.allocate("AeternaItem", totalBytes);
      GpuRetainedPool.uploadSegments(alloc.buffer, alloc.byteOffset, List.of(local));
      meshUploads++;

      int indexCount = PrimitiveTopology.QUADS.indexCount(count);
      ItemMesh mesh = new ItemMesh(alloc, renderType, phase, indexCount, stride);
      ItemMesh prev = MESH_CACHE.put(key, mesh);
      if (prev != null) {
         prev.retire();
      }
   }

   private static void clearCapture() {
      captureBuilder = null;
      captureRenderType = null;
      capturePose = null;
      pendingKey = null;
      captureStartVertex = 0;
   }

   private static void queueDraw(ItemMesh mesh, Matrix4fc pose) {
      DrawItem item = obtainItem();
      item.mesh = mesh;
      item.modelMatrix.set(pose);
      item.distSq = (double)pose.m30() * pose.m30() + (double)pose.m31() * pose.m31() + (double)pose.m32() * pose.m32();

      GpuPassPhase effectivePhase = (preparingHandFrame && mesh.phase == GpuPassPhase.OIT)
         ? GpuPassPhase.TRANSLUCENT
         : mesh.phase;
      framePhaseMask |= effectivePhase.bit();
      int topoOrd = PrimitiveTopology.QUADS.ordinal();
      if (mesh.indexCount > MAX_INDEX_BY_TOPOLOGY[topoOrd]) {
         MAX_INDEX_BY_TOPOLOGY[topoOrd] = mesh.indexCount;
      }
      if (effectivePhase == GpuPassPhase.TRANSLUCENT) {
         TRANSLUCENT_DRAWS.add(item);
      } else if (effectivePhase == GpuPassPhase.OIT) {
         OIT_DRAWS.add(item);
      } else {
         SOLID_DRAWS.add(item);
      }
   }

   public static void prepareFrame() {
      RetainedItemEngine.prepareFrame();
      if (preparedThisFrame || !Aeterna.enabled || framePhaseMask == 0) {
         return;
      }
      preparedThisFrame = true;
      int maxIdx = MAX_INDEX_BY_TOPOLOGY[PrimitiveTopology.QUADS.ordinal()];
      if (maxIdx > 0) {
         AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
         seqIdx.requestIndexCount(maxIdx);
         seqIdx.resizeToRequestedIndexCount();
      }
      TRANSLUCENT_SORT.sort(TRANSLUCENT_DRAWS, BACK_TO_FRONT);
      resolveTextures(SOLID_DRAWS);
      resolveTextures(OIT_DRAWS);
      resolveTextures(TRANSLUCENT_DRAWS);
   }

   private static void resolveTextures(List<DrawItem> draws) {
      for (int i = 0, n = draws.size(); i < n; i++) {
         GpuTextures.resolve(draws.get(i).mesh.access);
      }
   }

   // The retained item engine draws in the same passes (level and hand frames), so it rides on this manager's hooks.
   public static boolean hasPhase(GpuPassPhase phase) {
      return (framePhaseMask & phase.bit()) != 0 || RetainedItemEngine.hasPhase(phase);
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      RetainedItemEngine.executePhase(phase, oitStage, pass, passState);
      if (!Aeterna.enabled || (framePhaseMask & phase.bit()) == 0) {
         return;
      }
      List<DrawItem> list = phase == GpuPassPhase.TRANSLUCENT
         ? TRANSLUCENT_DRAWS
         : (phase == GpuPassPhase.OIT ? OIT_DRAWS : SOLID_DRAWS);
      if (list.isEmpty()) {
         return;
      }
      if (!preparedThisFrame) {
         return;
      }

      if (phase != GpuPassPhase.TRANSLUCENT) {
         for (int i = 0, n = list.size(); i < n; i++) {
            DrawItem item = list.get(i);
            ItemMesh mesh = item.mesh;
            CompiledRenderPipeline compiled = mesh.cachedPipeline;
            if (compiled == null || mesh.cachedOitStage != oitStage) {
               RenderPipeline pipeline = mesh.access.aeterna$resolvePipeline(oitStage);
               compiled = pipeline == null ? null : RenderSystem.getCompiledPipeline(pipeline);
               mesh.cachedPipeline = compiled;
               mesh.cachedOitStage = oitStage;
            }
            item.pipeline = compiled;
         }
         SOLID_SORT.sort(list, SOLID_ORDER);
      }

      int maxQuadIdx = MAX_INDEX_BY_TOPOLOGY[PrimitiveTopology.QUADS.ordinal()];
      if (maxQuadIdx <= 0) {
         return;
      }
      AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      boolean indexBound = false;

      Matrix4f baseMv = RenderSystem.getModelViewStack();

      DynamicTransformBatcher.begin();
      for (int i = 0, n = list.size(); i < n; i++) {
         DrawItem item = list.get(i);
         ItemMesh mesh = item.mesh;
         if (mesh.retired) {
            item.batchSlot = -1;
            continue;
         }
         item.mvCopy.set(baseMv).mul(item.modelMatrix);
         item.batchSlot = mesh.usesDefaultDynamic ? DynamicTransformBatcher.add(item.mvCopy) : -1;
      }
      GpuBufferSlice[] batchedSlices = DynamicTransformBatcher.upload();

      for (int i = 0, n = list.size(); i < n; i++) {
         DrawItem item = list.get(i);
         ItemMesh mesh = item.mesh;
         // only ItemMesh.retire() closes buffer, clearAll() clears lists; retired check guards mid-frame LRU eviction from MESH_CACHE
         if (mesh.retired) {
            continue;
         }
         RenderTypePrepareAccess access = mesh.access;
         CompiledRenderPipeline compiled;
         if (phase != GpuPassPhase.TRANSLUCENT) {
            compiled = item.pipeline;
            if (compiled == null) {
               continue;
            }
         } else {
            compiled = mesh.cachedPipeline;
            if (compiled == null || mesh.cachedOitStage != oitStage) {
               RenderPipeline pipeline = access.aeterna$resolvePipeline(oitStage);
               if (pipeline == null) {
                  continue;
               }
               compiled = RenderSystem.getCompiledPipeline(pipeline);
               mesh.cachedPipeline = compiled;
               mesh.cachedOitStage = oitStage;
            }
         }
         passState.bindPipeline(pass, compiled);
         if (!passState.bindTextures(pass, mesh.renderType, access)) {
            continue;
         }

         GpuBufferSlice dynamicSlice = item.batchSlot >= 0
            ? batchedSlices[item.batchSlot]
            : access.aeterna$writeDynamicTransforms(item.mvCopy);
         passState.bindDynamicTransforms(pass, dynamicSlice);

         if (!indexBound) {
            passState.bindIndexBuffer(pass, seqIdx.getBuffer(maxQuadIdx), seqIdx.type());
            indexBound = true;
         }
         passState.bindVertexBuffer(pass, mesh.bindSlice);
         pass.drawIndexed(mesh.indexCount, 1, 0, mesh.baseVertex, 0);
         itemDraws++;
      }
   }

   public static byte[] toItemLocal(
      byte[] src,
      int stride,
      int posOffset,
      int normalOffset,
      int vertexCount,
      Matrix4fc invPose,
      Matrix3f invNormal
   ) {
      int totalBytes = vertexCount * stride;
      byte[] dst = new byte[totalBytes];
      System.arraycopy(src, 0, dst, 0, totalBytes);
      for (int i = 0; i < vertexCount; i++) {
         int base = i * stride;
         int p = base + posOffset;
         SCRATCH_VEC.set((float)FLOAT_NATIVE.get(dst, p), (float)FLOAT_NATIVE.get(dst, p + 4), (float)FLOAT_NATIVE.get(dst, p + 8));
         invPose.transformPosition(SCRATCH_VEC);
         FLOAT_NATIVE.set(dst, p, SCRATCH_VEC.x);
         FLOAT_NATIVE.set(dst, p + 4, SCRATCH_VEC.y);
         FLOAT_NATIVE.set(dst, p + 8, SCRATCH_VEC.z);

         if (normalOffset >= 0) {
            int n = base + normalOffset;
            SCRATCH_VEC.set(dst[n] / 127.0F, dst[n + 1] / 127.0F, dst[n + 2] / 127.0F);
            invNormal.transform(SCRATCH_VEC);
            float len = SCRATCH_VEC.length();
            if (len > 1.0E-6F) {
               SCRATCH_VEC.div(len);
            }
            dst[n] = packSnorm8(SCRATCH_VEC.x);
            dst[n + 1] = packSnorm8(SCRATCH_VEC.y);
            dst[n + 2] = packSnorm8(SCRATCH_VEC.z);
         }
      }
      return dst;
   }

   private static byte packSnorm8(float v) {
      int q = Math.round(Math.max(-1.0F, Math.min(1.0F, v)) * 127.0F);
      return (byte)q;
   }

   private static DrawItem obtainItem() {
      if (activePoolIndex < POOL_ITEMS.size()) {
         DrawItem item = POOL_ITEMS.get(activePoolIndex++);
         item.pipeline = null;
         return item;
      }
      DrawItem item = new DrawItem();
      POOL_ITEMS.add(item);
      activePoolIndex++;
      return item;
   }

   private static final class Key {
      boolean isItem;
      List<BakedQuad> quads = List.of();
      @Nullable Object model;
      @Nullable Object modelState;
      float skullAnim;
      float skullYRot;
      float skullXRot;
      @Nullable RenderType renderType;
      FoilType foilType = FoilType.NONE;
      int[] tints = EMPTY_INTS;
      int tint;
      int light;
      int overlay;
      int hash;

      void setItem(List<BakedQuad> quads, RenderType renderType, FoilType foilType, int[] tints, int light, int overlay) {
         this.isItem = true;
         this.quads = quads;
         this.model = null;
         this.modelState = null;
         this.renderType = renderType;
         this.foilType = foilType;
         this.tints = tints;
         this.tint = 0;
         this.light = light;
         this.overlay = overlay;
         int h = 1;
         for (int i = 0, n = quads.size(); i < n; i++) {
            h = 31 * h + System.identityHashCode(quads.get(i));
         }
         h = 31 * h + foilType.ordinal();
         h = 31 * h + Arrays.hashCode(tints);
         h = 31 * h + light;
         h = 31 * h + overlay;
         this.hash = h;
      }

      void setModel(Object model, Object state, RenderType renderType, int tint, int light, int overlay) {
         this.isItem = false;
         this.quads = List.of();
         this.model = model;
         this.renderType = renderType;
         this.foilType = FoilType.NONE;
         this.tints = EMPTY_INTS;
         this.tint = tint;
         this.light = light;
         this.overlay = overlay;
         int h = System.identityHashCode(model);
         h = 31 * h + System.identityHashCode(renderType);
         if (state instanceof SkullModelBase.State skull) {
            this.modelState = null;
            this.skullAnim = skull.animationPos;
            this.skullYRot = skull.yRot;
            this.skullXRot = skull.xRot;
            h = 31 * h + Float.floatToRawIntBits(this.skullAnim);
            h = 31 * h + Float.floatToRawIntBits(this.skullYRot);
            h = 31 * h + Float.floatToRawIntBits(this.skullXRot);
         } else {
            this.modelState = state;
            this.skullAnim = 0.0F;
            this.skullYRot = 0.0F;
            this.skullXRot = 0.0F;
            h = 31 * h + Objects.hashCode(state);
         }
         h = 31 * h + tint;
         h = 31 * h + light;
         h = 31 * h + overlay;
         this.hash = h;
      }

      Key copy() {
         Key k = new Key();
         k.isItem = this.isItem;
         k.quads = this.isItem ? List.copyOf(this.quads) : List.of();
         k.model = this.model;
         k.modelState = this.modelState;
         k.skullAnim = this.skullAnim;
         k.skullYRot = this.skullYRot;
         k.skullXRot = this.skullXRot;
         k.renderType = this.renderType;
         k.foilType = this.foilType;
         k.tints = this.tints.length == 0 ? EMPTY_INTS : this.tints.clone();
         k.tint = this.tint;
         k.light = this.light;
         k.overlay = this.overlay;
         k.hash = this.hash;
         return k;
      }

      @Override
      public int hashCode() {
         return this.hash;
      }

      @Override
      public boolean equals(Object obj) {
         if (!(obj instanceof Key o)) {
            return false;
         }
         if (this.hash != o.hash
            || this.isItem != o.isItem
            || this.light != o.light
            || this.overlay != o.overlay) {
            return false;
         }
         if (this.isItem) {
            if (this.foilType != o.foilType || !Arrays.equals(this.tints, o.tints)) {
               return false;
            }
            int n = this.quads.size();
            if (n != o.quads.size()) {
               return false;
            }
            for (int i = 0; i < n; i++) {
               if (this.quads.get(i) != o.quads.get(i)) {
                  return false;
               }
            }
            return true;
         }
         return this.model == o.model
            && this.renderType == o.renderType
            && this.tint == o.tint
            && this.skullAnim == o.skullAnim
            && this.skullYRot == o.skullYRot
            && this.skullXRot == o.skullXRot
            && Objects.equals(this.modelState, o.modelState);
      }
   }

   private static final class ItemMesh {
      final GpuVertexSlabPool.Allocation allocation;
      // R1: slab-wide bind + vertex offset (draws from one slab share the bind)
      final GpuBufferSlice bindSlice;
      final int baseVertex;
      final RenderType renderType;
      final RenderTypePrepareAccess access;
      final boolean usesDefaultDynamic;
      final GpuPassPhase phase;
      final int indexCount;
      @Nullable CompiledRenderPipeline cachedPipeline;
      @Nullable OitStage cachedOitStage;
      boolean retired;

      ItemMesh(GpuVertexSlabPool.Allocation allocation, RenderType renderType, GpuPassPhase phase, int indexCount, int stride) {
         this.allocation = allocation;
         // the stride the bytes were uploaded with
         this.bindSlice = allocation.bindSlice(stride);
         this.baseVertex = allocation.baseVertex(stride);
         this.renderType = renderType;
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.usesDefaultDynamic = this.access.aeterna$usesDefaultDynamicTransform();
         this.phase = phase;
         this.indexCount = indexCount;
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            this.allocation.release();
         }
      }
   }

   private static final class QuadListInfo {
      final @Nullable RenderType normalType;
      final @Nullable RenderType glintType;
      long lastUse;

      QuadListInfo(@Nullable RenderType normalType, @Nullable RenderType glintType) {
         this.normalType = normalType;
         this.glintType = glintType;
      }
   }

   public static int quadListCount() {
      return QUAD_LIST_CACHE.size();
   }

   public static int legacyMeshCount() {
      return MESH_CACHE.size();
   }

   private static final class DrawItem {
      ItemMesh mesh;
      @Nullable CompiledRenderPipeline pipeline;
      final Matrix4f modelMatrix = new Matrix4f();
      final Matrix4f mvCopy = new Matrix4f();
      double distSq;
      int batchSlot = -1;
   }
}
