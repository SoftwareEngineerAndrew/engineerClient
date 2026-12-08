package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.residency.EntityResident;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

// Rigid moving/bobbing/Y-rotating entities (skull/item stands, ItemDisplays): mesh captured once entity-local, VRAM-dedup by content hash, drawn w/ per-frame DynamicTransforms (no CPU VertexReplay).
public final class RigidGpuBatchManager {
   private static final int PHASE_COUNT = GpuPassPhase.values().length;
   private static final int MAX_UNREFERENCED_MESHES = 256;
   private static final VarHandle FLOAT_NATIVE = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.nativeOrder());
   private static final Int2ObjectOpenHashMap<List<RigidMesh>> MESH_CACHE = new Int2ObjectOpenHashMap<>(256);
   private static final ArrayDeque<RigidMesh> UNREFERENCED_LRU = new ArrayDeque<>(MAX_UNREFERENCED_MESHES);
   private static final List<EntityResident> VISIBLE_RIGID = new ArrayList<>(128);
   private static final List<RigidDrawItem> DRAW_QUEUE = new ArrayList<>(256);
   private static final int[] MAX_INDEX_BY_TOPOLOGY = new int[PrimitiveTopology.values().length];

   private static final Comparator<RigidDrawItem> SOLID_ORDER = (a, b) -> {
      int p = Integer.compare(System.identityHashCode(a.pipeline), System.identityHashCode(b.pipeline));
      if (p != 0) {
         return p;
      }
      int r = Integer.compare(System.identityHashCode(a.slice.renderType), System.identityHashCode(b.slice.renderType));
      if (r != 0) {
         return r;
      }
      return Integer.compare(System.identityHashCode(a.mesh), System.identityHashCode(b.mesh));
   };

   private static @Nullable Level activeLevel;
   private static int meshEpoch = 1;
   private static int worldEpoch = 1;
   private static int framePhaseMask;
   private static final List<RigidDrawItem> POOL_DRAW_ITEMS = new ArrayList<>(128);
   private static int activePoolIndex;
   private static boolean preparedThisFrame;
   private static double camX;
   private static double camY;
   private static double camZ;
   private static float partialTick = 1.0F;

   public static long meshUploads;
   public static long meshHits;
   public static long rigidDraws;

   private RigidGpuBatchManager() {
   }

   public static int activeMeshCount() {
      int count = 0;
      for (List<RigidMesh> bucket : MESH_CACHE.values()) {
         count += bucket.size();
      }
      return count;
   }

   public static int visibleRigidCount() {
      return VISIBLE_RIGID.size();
   }

   public static void syncLevel(@Nullable Level level) {
      if (level != activeLevel) {
         onWorldSwap();
         activeLevel = level;
      }
   }

   public static int currentWorldEpoch() {
      return worldEpoch;
   }

   public static void onWorldSwap() {
      worldEpoch++;
      UNREFERENCED_LRU.clear();
      for (List<RigidMesh> bucket : MESH_CACHE.values()) {
         for (int i = 0, n = bucket.size(); i < n; i++) {
            RigidMesh m = bucket.get(i);
            m.refCount = 0;
            if (!m.isClosed()) {
               UNREFERENCED_LRU.addLast(m);
            }
         }
      }
      while (UNREFERENCED_LRU.size() > MAX_UNREFERENCED_MESHES) {
         RigidMesh oldest = UNREFERENCED_LRU.pollFirst();
         if (oldest != null && oldest.refCount == 0) {
            evictMesh(oldest);
         }
      }
      VISIBLE_RIGID.clear();
      DRAW_QUEUE.clear();
      activePoolIndex = 0;
      activeLevel = null;
      framePhaseMask = 0;
      preparedThisFrame = false;
   }

   public static void clearAll() {
      meshEpoch++;
      worldEpoch++;
      for (List<RigidMesh> bucket : MESH_CACHE.values()) {
         for (int i = 0, n = bucket.size(); i < n; i++) {
            bucket.get(i).retire();
         }
      }
      MESH_CACHE.clear();
      UNREFERENCED_LRU.clear();
      VISIBLE_RIGID.clear();
      DRAW_QUEUE.clear();
      POOL_DRAW_ITEMS.clear();
      activePoolIndex = 0;
      activeLevel = null;
      framePhaseMask = 0;
      preparedThisFrame = false;
   }

   public static void resetStats() {
      meshUploads = 0L;
      meshHits = 0L;
      rigidDraws = 0L;
   }

   public static void beginFrame(double cameraX, double cameraY, double cameraZ, float pt) {
      camX = cameraX;
      camY = cameraY;
      camZ = cameraZ;
      partialTick = pt;
      VISIBLE_RIGID.clear();
      framePhaseMask = 0;
      preparedThisFrame = false;
      Arrays.fill(MAX_INDEX_BY_TOPOLOGY, 0);
   }

   public static void markVisible(EntityResident resident) {
      if (resident.rigidMesh == null) {
         return;
      }
      if (resident.rigidMesh.isClosed()) {
         resident.invalidateGeometry();
         return;
      }
      VISIBLE_RIGID.add(resident);
   }

   public static void prepareFrame() {
      if (preparedThisFrame || !Aeterna.enabled || !Aeterna.gpuRetained || VISIBLE_RIGID.isEmpty()) {
         return;
      }
      preparedThisFrame = true;
      for (int i = 0, n = VISIBLE_RIGID.size(); i < n; i++) {
         RigidMesh mesh = VISIBLE_RIGID.get(i).rigidMesh;
         if (mesh == null || mesh.isClosed()) {
            continue;
         }
         framePhaseMask |= mesh.phaseMask;
         for (CompiledSlice slice : mesh.slices) {
            GpuTextures.resolve(slice.access);
         }
         for (int t = 0; t < MAX_INDEX_BY_TOPOLOGY.length; t++) {
            if (mesh.maxIndexByTopology[t] > MAX_INDEX_BY_TOPOLOGY[t]) {
               MAX_INDEX_BY_TOPOLOGY[t] = mesh.maxIndexByTopology[t];
            }
         }
      }

      PrimitiveTopology[] topologies = PrimitiveTopology.values();
      for (int t = 0; t < topologies.length; t++) {
         int needed = MAX_INDEX_BY_TOPOLOGY[t];
         if (needed > 0) {
            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(topologies[t]);
            seqIdx.requestIndexCount(needed);
            seqIdx.resizeToRequestedIndexCount();
         }
      }
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (framePhaseMask & phase.bit()) != 0;
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained || !hasPhase(phase) || VISIBLE_RIGID.isEmpty()) {
         return;
      }

      int phaseOrdinal = phase.ordinal();
      int phaseBit = phase.bit();
      DRAW_QUEUE.clear();
      activePoolIndex = 0;

      for (int i = 0, n = VISIBLE_RIGID.size(); i < n; i++) {
         EntityResident resident = VISIBLE_RIGID.get(i);
         RigidMesh mesh = resident.rigidMesh;
         if (mesh == null || (mesh.phaseMask & phaseBit) == 0 || mesh.isClosed()) {
            continue;
         }
         int start = mesh.phaseStart[phaseOrdinal];
         int end = mesh.phaseEnd[phaseOrdinal];
         for (int s = start; s < end; s++) {
            CompiledSlice slice = mesh.slices[s];
            RenderTypePrepareAccess access = slice.access;
            CompiledRenderPipeline compiled = slice.cachedPipeline;
            if (compiled == null || slice.cachedOitStage != oitStage) {
               RenderPipeline pipeline = access.aeterna$resolvePipeline(oitStage);
               if (pipeline == null) {
                  continue;
               }
               compiled = RenderSystem.getCompiledPipeline(pipeline);
               slice.cachedPipeline = compiled;
               slice.cachedOitStage = oitStage;
            }
            RigidDrawItem item = obtainDrawItem();
            item.resident = resident;
            item.mesh = mesh;
            item.slice = slice;
            item.pipeline = compiled;
            DRAW_QUEUE.add(item);
         }
      }

      if (DRAW_QUEUE.isEmpty()) {
         return;
      }

      if (phase != GpuPassPhase.TRANSLUCENT && DRAW_QUEUE.size() > 1) {
         DRAW_QUEUE.sort(SOLID_ORDER);
      }

      Matrix4f baseMv = RenderSystem.getModelViewStack();

      DynamicTransformBatcher.begin();
      for (int i = 0, n = DRAW_QUEUE.size(); i < n; i++) {
         RigidDrawItem item = DRAW_QUEUE.get(i);
         EntityResident resident = item.resident;
         Entity e = resident.entity;
         float tx = (float)(Mth.lerp(partialTick, e.xOld, e.getX()) - camX);
         float ty = (float)(Mth.lerp(partialTick, e.yOld, e.getY()) - camY);
         float tz = (float)(Mth.lerp(partialTick, e.zOld, e.getZ()) - camZ);
         item.mvCopy.set(baseMv).translate(tx, ty, tz);

         if (resident.rigidAllowYaw) {
            float curYaw = e instanceof LivingEntity living
               ? Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot)
               : Mth.rotLerp(partialTick, e.yRotO, e.getYRot());
            float dYaw = resident.rigidCaptureYaw - curYaw;
            if (Math.abs(dYaw) > 1.0E-3F) {
               item.mvCopy.rotateY((float)Math.toRadians(dYaw));
            }
         }
         item.batchSlot = item.slice.usesDefaultDynamic ? DynamicTransformBatcher.add(item.mvCopy) : -1;
      }
      GpuBufferSlice[] batchedSlices = DynamicTransformBatcher.upload();

      for (int i = 0, n = DRAW_QUEUE.size(); i < n; i++) {
         RigidDrawItem item = DRAW_QUEUE.get(i);
         RigidMesh mesh = item.mesh;
         CompiledSlice slice = item.slice;
         RenderTypePrepareAccess access = slice.access;
         CompiledRenderPipeline compiledPipeline = item.pipeline;

         passState.bindPipeline(pass, compiledPipeline);
         if (!passState.bindTextures(pass, slice.renderType, access)) {
            continue;
         }

         GpuBufferSlice dynamicSlice = item.batchSlot >= 0
            ? batchedSlices[item.batchSlot]
            : access.aeterna$writeDynamicTransforms(item.mvCopy);
         passState.bindDynamicTransforms(pass, dynamicSlice);

         AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(slice.topology);
         passState.bindIndexBuffer(pass, seqIdx.getBuffer(slice.indexCount), seqIdx.type());

         GpuBufferSlice vSlice = slice.cachedVertexSlice != null
            ? slice.cachedVertexSlice
            : mesh.allocation.slice(slice.byteOffset, slice.byteLength);
         passState.bindVertexBuffer(pass, vSlice);
         pass.drawIndexed(slice.indexCount, 1, 0, 0, 0);
         rigidDraws++;
      }
      DRAW_QUEUE.clear();
   }

   // Camera-relative capture bytes -> entity-local around (entityX, entityY, entityZ).
   public static byte[] toEntityLocal(
      byte[] src,
      VertexFormat format,
      int vertexCount,
      double captureCamX,
      double captureCamY,
      double captureCamZ,
      double entityX,
      double entityY,
      double entityZ
   ) {
      return toEntityLocal(src, format, vertexCount, captureCamX, captureCamY, captureCamZ, entityX, entityY, entityZ, 0.0F);
   }

   // Camera-relative capture bytes -> canonical entity-local around (entityX, entityY, entityZ) un-rotated by canonicalYawDeg around +Y.
   public static byte[] toEntityLocal(
      byte[] src,
      VertexFormat format,
      int vertexCount,
      double captureCamX,
      double captureCamY,
      double captureCamZ,
      double entityX,
      double entityY,
      double entityZ,
      float canonicalYawDeg
   ) {
      int posOffset = VertexReplay.positionOffset(format);
      int normalOffset = VertexReplay.normalOffset(format);
      byte[] out = src.clone();
      double sx = captureCamX - entityX;
      double sy = captureCamY - entityY;
      double sz = captureCamZ - entityZ;
      boolean hasYaw = Math.abs(canonicalYawDeg) > 1.0E-4F;
      if (sx == 0.0 && sy == 0.0 && sz == 0.0 && !hasYaw) {
         return out;
      }
      double rad = hasYaw ? Math.toRadians(canonicalYawDeg) : 0.0;
      float cos = hasYaw ? (float)Math.cos(rad) : 1.0F;
      float sin = hasYaw ? (float)Math.sin(rad) : 0.0F;
      int stride = format.getVertexSize();
      for (int i = 0; i < vertexCount; i++) {
         int base = i * stride;
         int p = base + posOffset;
         float x = (float)((double)(float)FLOAT_NATIVE.get(out, p) + sx);
         float y = (float)((double)(float)FLOAT_NATIVE.get(out, p + 4) + sy);
         float z = (float)((double)(float)FLOAT_NATIVE.get(out, p + 8) + sz);
         if (hasYaw) {
            float rx = x * cos + z * sin;
            float rz = -x * sin + z * cos;
            x = rx;
            z = rz;
            if (normalOffset >= 0) {
               int n = base + normalOffset;
               float nx = out[n] / 127.0F;
               float nz = out[n + 2] / 127.0F;
               float rnx = nx * cos + nz * sin;
               float rnz = -nx * sin + nz * cos;
               out[n] = (byte)Math.round(Math.max(-1.0F, Math.min(1.0F, rnx)) * 127.0F);
               out[n + 2] = (byte)Math.round(Math.max(-1.0F, Math.min(1.0F, rnz)) * 127.0F);
            }
         }
         FLOAT_NATIVE.set(out, p, x);
         FLOAT_NATIVE.set(out, p + 4, y);
         FLOAT_NATIVE.set(out, p + 8, z);
      }
      return out;
   }

   public static @Nullable RigidMesh acquireMesh(List<RegionDrawSlice> slices) {
      if (slices.isEmpty()) {
         return null;
      }
      int hash = computeHash(slices);
      List<RigidMesh> bucket = MESH_CACHE.get(hash);
      if (bucket != null) {
         for (int i = 0, n = bucket.size(); i < n; i++) {
            RigidMesh existing = bucket.get(i);
            if (!existing.isClosed() && existing.matches(slices)) {
               if (existing.refCount == 0) {
                  UNREFERENCED_LRU.remove(existing);
               }
               existing.retain();
               meshHits++;
               return existing;
            }
         }
      }

      RigidMesh created = buildMesh(hash, slices);
      if (created == null) {
         return null;
      }
      MESH_CACHE.computeIfAbsent(hash, k -> new ArrayList<>(2)).add(created);
      meshUploads++;
      return created;
   }

   public static void releaseMesh(@Nullable RigidMesh mesh, int residentWorldEpoch) {
      if (mesh == null || residentWorldEpoch != worldEpoch) {
         return;
      }
      releaseMesh(mesh);
   }

   public static void releaseMesh(@Nullable RigidMesh mesh) {
      if (mesh == null) {
         return;
      }
      if (mesh.release()) {
         if (mesh.epoch != meshEpoch || mesh.isClosed()) {
            evictMesh(mesh);
            return;
         }
         UNREFERENCED_LRU.addLast(mesh);
         while (UNREFERENCED_LRU.size() > MAX_UNREFERENCED_MESHES) {
            RigidMesh oldest = UNREFERENCED_LRU.pollFirst();
            if (oldest != null && oldest.refCount == 0) {
               evictMesh(oldest);
            }
         }
      }
   }

   private static void evictMesh(RigidMesh mesh) {
      List<RigidMesh> bucket = MESH_CACHE.get(mesh.hash);
      if (bucket != null) {
         bucket.remove(mesh);
         if (bucket.isEmpty()) {
            MESH_CACHE.remove(mesh.hash);
         }
      }
      mesh.retire();
   }

   private static int computeHash(List<RegionDrawSlice> slices) {
      int h = 1;
      for (int i = 0, n = slices.size(); i < n; i++) {
         RegionDrawSlice s = slices.get(i);
         h = 31 * h + s.phase().ordinal();
         h = 31 * h + System.identityHashCode(s.renderType());
         h = 31 * h + s.topology().ordinal();
         h = 31 * h + System.identityHashCode(s.format());
         h = 31 * h + s.vertexCount();
         h = 31 * h + hashVertexAttributes(s.format(), s.vertexCount(), s.localBytes());
      }
      return h;
   }

   static int hashVertexAttributes(VertexFormat format, int vertexCount, byte[] data) {
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      int normalOffset = VertexReplay.normalOffset(format);
      return hashVertexAttributesRaw(stride, posOffset, normalOffset, vertexCount, data);
   }

   // Package-private pure helper for unit testing without VertexFormat initialization.
   static int hashVertexAttributesRaw(int stride, int posOffset, int normalOffset, int vertexCount, byte[] data) {
      int h = 1;
      for (int v = 0; v < vertexCount; v++) {
         int base = v * stride;
         for (int b = 0; b < stride; b++) {
            if ((posOffset >= 0 && b >= posOffset && b < posOffset + 12)
               || (normalOffset >= 0 && b >= normalOffset && b < normalOffset + 3)) {
               continue;
            }
            h = 31 * h + data[base + b];
         }
      }
      return h;
   }

   static boolean matchVertexBytes(VertexFormat format, int vertexCount, byte[] a, byte[] b) {
      if (a.length != b.length) {
         return false;
      }
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      int normalOffset = VertexReplay.normalOffset(format);
      return matchVertexBytesRaw(stride, posOffset, normalOffset, vertexCount, a, b);
   }

   static boolean matchVertexBytesRaw(int stride, int posOffset, int normalOffset, int vertexCount, byte[] a, byte[] b) {
      if (a.length != b.length || a.length < vertexCount * stride) {
         return false;
      }
      for (int v = 0; v < vertexCount; v++) {
         int base = v * stride;
         if (posOffset >= 0) {
            int p = base + posOffset;
            float ax = (float)FLOAT_NATIVE.get(a, p);
            float bx = (float)FLOAT_NATIVE.get(b, p);
            float ay = (float)FLOAT_NATIVE.get(a, p + 4);
            float by = (float)FLOAT_NATIVE.get(b, p + 4);
            float az = (float)FLOAT_NATIVE.get(a, p + 8);
            float bz = (float)FLOAT_NATIVE.get(b, p + 8);
            if (Math.abs(ax - bx) > 5.0E-4F || Math.abs(ay - by) > 5.0E-4F || Math.abs(az - bz) > 5.0E-4F) {
               return false;
            }
         }
         if (normalOffset >= 0) {
            int n = base + normalOffset;
            if (Math.abs(a[n] - b[n]) > 2 || Math.abs(a[n + 1] - b[n + 1]) > 2 || Math.abs(a[n + 2] - b[n + 2]) > 2) {
               return false;
            }
         }
         for (int k = 0; k < stride; k++) {
            if ((posOffset >= 0 && k >= posOffset && k < posOffset + 12)
               || (normalOffset >= 0 && k >= normalOffset && k < normalOffset + 3)) {
               continue;
            }
            if (a[base + k] != b[base + k]) {
               return false;
            }
         }
      }
      return true;
   }

   private static @Nullable RigidMesh buildMesh(int hash, List<RegionDrawSlice> input) {
      List<RegionDrawSlice> sorted = new ArrayList<>(input);
      sorted.sort(Comparator.comparingInt(s -> s.phase().ordinal()));

      int cursor = 0;
      List<byte[]> segments = new ArrayList<>(sorted.size() * 2);
      CompiledSlice[] compiled = new CompiledSlice[sorted.size()];
      int[] phaseStart = new int[PHASE_COUNT];
      int[] phaseEnd = new int[PHASE_COUNT];
      int[] maxIdx = new int[PrimitiveTopology.values().length];
      int phaseMask = 0;

      for (int i = 0, n = sorted.size(); i < n; i++) {
         RegionDrawSlice slice = sorted.get(i);
         int pad = (16 - (cursor & 15)) & 15;
         if (pad > 0) {
            segments.add(new byte[pad]);
            cursor += pad;
         }
         byte[] bytes = slice.localBytes();
         int idxCount = slice.topology().indexCount(slice.vertexCount());
         segments.add(bytes);
         compiled[i] = new CompiledSlice(slice.phase(), slice.renderType(), slice.topology(), cursor, bytes.length, idxCount);
         cursor += bytes.length;
         phaseMask |= slice.phase().bit();
         int topoOrd = slice.topology().ordinal();
         if (idxCount > maxIdx[topoOrd]) {
            maxIdx[topoOrd] = idxCount;
         }
         int pOrd = slice.phase().ordinal();
         if (phaseEnd[pOrd] == 0) {
            phaseStart[pOrd] = i;
         }
         phaseEnd[pOrd] = i + 1;
      }

      if (cursor <= 0) {
         return null;
      }
      GpuVertexSlabPool.Allocation allocation = GpuVertexSlabPool.allocate("AeternaRigid", cursor);
      GpuRetainedPool.uploadSegments(allocation.buffer, allocation.byteOffset, segments);
      for (CompiledSlice slice : compiled) {
         slice.cachedVertexSlice = allocation.slice(slice.byteOffset, slice.byteLength);
      }
      return new RigidMesh(hash, meshEpoch, allocation, compiled, input, phaseMask, phaseStart, phaseEnd, maxIdx);
   }

   private static RigidDrawItem obtainDrawItem() {
      if (activePoolIndex < POOL_DRAW_ITEMS.size()) {
         return POOL_DRAW_ITEMS.get(activePoolIndex++);
      }
      RigidDrawItem item = new RigidDrawItem();
      POOL_DRAW_ITEMS.add(item);
      activePoolIndex++;
      return item;
   }

   public static final class RigidMesh {
      final int hash;
      final int epoch;
      final GpuVertexSlabPool.Allocation allocation;
      final CompiledSlice[] slices;
      final List<RegionDrawSlice> sourceSlices;
      final int phaseMask;
      final int[] phaseStart;
      final int[] phaseEnd;
      final int[] maxIndexByTopology;
      int refCount = 1;
      volatile boolean retired;

      RigidMesh(
         int hash,
         int epoch,
         GpuVertexSlabPool.Allocation allocation,
         CompiledSlice[] slices,
         List<RegionDrawSlice> sourceSlices,
         int phaseMask,
         int[] phaseStart,
         int[] phaseEnd,
         int[] maxIndexByTopology
      ) {
         this.hash = hash;
         this.epoch = epoch;
         this.allocation = allocation;
         this.slices = slices;
         this.sourceSlices = List.copyOf(sourceSlices);
         this.phaseMask = phaseMask;
         this.phaseStart = phaseStart;
         this.phaseEnd = phaseEnd;
         this.maxIndexByTopology = maxIndexByTopology;
      }

      boolean isClosed() {
         return this.retired || this.epoch != meshEpoch || this.allocation.isClosed();
      }

      void retain() {
         this.refCount++;
      }

      boolean release() {
         if (this.refCount <= 0) {
            return false;
         }
         return --this.refCount <= 0;
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            this.allocation.release();
         }
      }

      boolean matches(List<RegionDrawSlice> other) {
         if (this.sourceSlices.size() != other.size()) {
            return false;
         }
         for (int i = 0, n = other.size(); i < n; i++) {
            RegionDrawSlice a = this.sourceSlices.get(i);
            RegionDrawSlice b = other.get(i);
            if (a.phase() != b.phase()
               || a.renderType() != b.renderType()
               || a.topology() != b.topology()
               || a.format() != b.format()
               || a.vertexCount() != b.vertexCount()
               || !matchVertexBytes(a.format(), a.vertexCount(), a.localBytes(), b.localBytes())) {
               return false;
            }
         }
         return true;
      }
   }

   static final class CompiledSlice {
      final GpuPassPhase phase;
      final RenderType renderType;
      final RenderTypePrepareAccess access;
      final boolean usesDefaultDynamic;
      final PrimitiveTopology topology;
      final int byteOffset;
      final int byteLength;
      final int indexCount;
      @Nullable GpuBufferSlice cachedVertexSlice;
      @Nullable CompiledRenderPipeline cachedPipeline;
      @Nullable OitStage cachedOitStage;

      CompiledSlice(
         GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology, int byteOffset, int byteLength, int indexCount
      ) {
         this.phase = phase;
         this.renderType = renderType;
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.usesDefaultDynamic = this.access.aeterna$usesDefaultDynamicTransform();
         this.topology = topology;
         this.byteOffset = byteOffset;
         this.byteLength = byteLength;
         this.indexCount = indexCount;
      }
   }

   static final class RigidDrawItem {
      EntityResident resident;
      RigidMesh mesh;
      CompiledSlice slice;
      CompiledRenderPipeline pipeline;
      final Matrix4f mvCopy = new Matrix4f();
      int batchSlot = -1;
   }
}
