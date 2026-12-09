package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import io.github.aeterna.Aeterna;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.Tunables;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.mixin.PoseStackPoseAccessor;
import io.github.aeterna.mixin.StagedVertexBufferAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Project J: entity models drawn as GPU-instanced rigid parts.
 *
 * <p>Each {@link ModelPart} gets one bind-pose mesh per vertex format, written once by the active {@code Cube.compile} (vanilla's, or
 * Sodium's writer when Sodium is installed: whatever the game would write) with an identity pose, light 0, no overlay and color -1,
 * uploaded once. Per frame per model submit, vanilla's own {@code setupAnim} has already posed the parts (it runs in prepareModel
 * before renderToBuffer); this engine then walks the part tree exactly like {@code ModelPart.render} (same visible / skipDraw /
 * empty checks, same {@code translateAndRotate} on the same PoseStack, so every part matrix is bit-identical to vanilla's) and,
 * instead of compiling ~24 vertices per cube, stores one instance record per drawn part: pose, normal matrix, light, overlay, tint.
 *
 * <p>Ordering: a record is attached to vanilla's own draw slot ({@code StagedVertexBuffer.Draw}) that the submit's buffer belongs to
 * (vanilla already selected it via getVertexBuilder), and the slot's instanced draws are issued from
 * {@code RenderTypeFeatureRenderer.executeGroup} right where vanilla draws that slot. So the order between render types, groups and
 * phases is exactly vanilla's (armor trims after armor, eyes after bodies, glint after the base layer, outlines in the outline pass).
 * Inside one slot the records are grouped by mesh (one instanced draw per part mesh) only where the slot's order can't show: opaque
 * types (depth test) and OIT passes (order independent). Blended types drawn without OIT keep vanilla's exact primitive order
 * (consecutive equal meshes merged only); quad-sorted slots (classic transparency) stay on vanilla's path.
 *
 * <p>Anything not provably identical goes to vanilla for that submit, counted by reason; the shadow mode bakes every taken submit the
 * vanilla way too, compares it with mesh x instance (the CPU emulation of retained_entity.vsh) and, on a mismatch, rolls the submit
 * back to vanilla for that frame and denies that model class from then on (logged).
 */
public final class RetainedModelEngine {
   // A/B: Entity Engine > Instanced Entity Models (off = vanilla compile for every model submit).
   public static volatile boolean enabled = true;
   // A/B: blended types drawn without OIT (eyes, translucent armor with improved transparency off...) instanced in vanilla's exact
   // primitive order. Off = those submits stay on vanilla's path.
   public static volatile boolean orderedBlended = true;
   // Shadow: every taken submit is also compiled the vanilla way and compared (costly).
   public static volatile boolean shadowVerify = false;

   public static final int R_INSTANCED = 0;
   public static final int R_OFF = 1;
   public static final int R_OTHER_FRAME = 2;
   public static final int R_OFF_THREAD = 3;
   public static final int R_VERIFIER = 4;
   public static final int R_CAPTURING = 5;
   public static final int R_WRAPPED_BUFFER = 6;
   public static final int R_TOPOLOGY = 7;
   public static final int R_NO_TWIN = 8;
   public static final int R_NOT_COMPILED = 9;
   public static final int R_SORTED = 10;
   public static final int R_BLENDED_ORDER = 11;
   public static final int R_CUSTOM_CUBE = 12;
   public static final int R_MESH_FAIL = 13;
   public static final int R_MESH_COLOR = 14;
   public static final int R_SHADOW_DENIED = 15;
   public static final int R_SHADOW_MISMATCH = 16;
   public static final int R_UPLOAD_DISABLED = 17;
   public static final int R_ORDERED_MIXED = 18;
   public static final int REASON_COUNT = 19;
   // otherFrame = a GUI / hand / off-screen frame (only the level frame is instanced); wrappedBuffer = uv-mapped or crumbling
   // (sheeted decal) submit, or the buffer is not the slot's builder; capturing = VertexReplay / legacy item capture armed;
   // sorted = classic transparency sorts this draw's quads on upload; blendedOrder = blended non-OIT slot with Ordered Blended off;
   // customCube = a mod's Cube subclass; meshColor = the cube writer didn't write the white color the tint multiply needs;
   // shadowDenied = this model class failed a shadow compare earlier; shadowMismatch = rolled back this frame by the shadow.
   public static final String[] REASON_NAMES = {
      "instanced", "off", "otherFrame", "offThread", "stateVerifier", "capturing", "wrappedBuffer", "topology", "noTwin", "notCompiled",
      "sorted", "blendedOrder", "customCube", "meshFail", "meshColor", "shadowDenied", "shadowMismatch", "uploadDisabled", "orderedMixed"
   };
   public static final long[] REASONS = new long[REASON_COUNT];
   // per model class: submits taken / sent to vanilla (top entries on the HUD and in prof)
   public static final Map<String, long[]> BY_MODEL = new TreeMap<>();
   private static final IdentityHashMap<Class<?>, long[]> BY_MODEL_CLASS = new IdentityHashMap<>();

   // counters (render thread, cumulative)
   public static long frames;
   public static long records;
   public static long verticesAvoided;
   public static long slotsUsed;
   public static long drawCalls;
   public static long instancedDraws;
   public static long runInstances;
   public static long orderedRuns;
   public static long meshBuilds;
   public static long meshBuildBytes;
   public static long meshEvictions;
   public static long meshBytesLive;
   public static long childSnapshots;
   // records written back into an order-sensitive slot the vanilla way because a later submit in it fell back
   public static long flushedRecords;
   public static long flushedSlots;
   public static long prepareNs;
   public static long executeNs;
   public static long buildNs;
   public static long buildNsMax;
   // tripwires
   public static long staleAtDraw;
   public static long missingPipelineAtDraw;
   public static long lostSlots;
   public static long orderMispredicts;
   public static long uploadFailures;
   public static long shadowChecks;
   public static long shadowMismatches;
   public static int peakRecordsPerFrame;
   public static int lastFrameRecords;
   public static int lastFrameSlots;

   public static final RetainedInstanceStream INSTANCES = new RetainedInstanceStream("AeternaRetainedModels");

   private static final List<Mesh> ALL_MESHES = new ArrayList<>(1024);
   private static final IdentityHashMap<RenderType, Integer> TYPE_REASON = new IdentityHashMap<>();
   private static final PoseStack.Pose IDENTITY = new PoseStack().last();
   private static @Nullable ByteBufferBuilder buildBuffer;
   private static @Nullable ByteBufferBuilder shadowBuffer;
   private static int shadowLogs;

   // frame state
   private static int frameId;
   private static boolean preparing;
   private static boolean framePrepared;
   private static boolean frameUseOit;
   private static @Nullable StagedVertexBufferAccessor staged;
   private static @Nullable GpuBufferSlice frameInstances;
   private static int maxIndexCount;
   private static int uploadDisabledUntilFrame;
   private static final List<Slot> SLOTS = new ArrayList<>(64);
   private static final List<Slot> SLOT_POOL = new ArrayList<>(64);
   private static int slotPoolIndex;
   private static Record[] RECORDS = new Record[256];
   private static int recordCount;

   private RetainedModelEngine() {
   }

   public static boolean isActive() {
      return enabled && Aeterna.enabled && Aeterna.gpuRetained;
   }

   // ---------------------------------------------------------------- per-part meshes

   public static final class Mesh {
      private static int nextId;
      final int id = nextId++;
      final GpuVertexSlabPool.@Nullable Allocation alloc;
      final @Nullable GpuBufferSlice vertexSlice;
      final int vertexCount;
      final int indexCount;
      final byte[] local;
      final VertexFormat format;
      int lastUsedFrame;
      boolean retired;

      Mesh(GpuVertexSlabPool.@Nullable Allocation alloc, int vertexCount, byte[] local, VertexFormat format) {
         this.alloc = alloc;
         this.vertexSlice = alloc == null ? null : alloc.slice(0, local.length);
         this.vertexCount = vertexCount;
         this.indexCount = PrimitiveTopology.QUADS.indexCount(vertexCount);
         this.local = local;
         this.format = format;
      }

      boolean isRetired() {
         return this.retired || (this.alloc != null && this.alloc.isClosed());
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            if (this.alloc != null) {
               this.alloc.release();
            }
            meshBytesLive -= this.local.length;
         }
      }

      public int vertexCount() {
         return this.vertexCount;
      }

      public byte[] local() {
         return this.local;
      }
   }

   /** One retained mesh per vertex format for a part (ENTITY for the model, POSITION_TEX_COLOR for its outline). */
   static final class PartMeshes {
      VertexFormat[] formats = new VertexFormat[2];
      Mesh[] meshes = new Mesh[2];
      int size;

      @Nullable Mesh get(VertexFormat format) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               return this.meshes[i];
            }
         }
         return null;
      }

      void put(VertexFormat format, Mesh mesh) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               this.meshes[i] = mesh;
               return;
            }
         }
         if (this.size == this.formats.length) {
            this.formats = Arrays.copyOf(this.formats, this.size * 2);
            this.meshes = Arrays.copyOf(this.meshes, this.size * 2);
         }
         this.formats[this.size] = format;
         this.meshes[this.size] = mesh;
         this.size++;
      }
   }

   /** Per model: validation result per vertex format (-1 = ok, else a reason) and the frame its part meshes were last ensured. */
   static final class ModelSet {
      VertexFormat[] formats = new VertexFormat[2];
      int[] reason = new int[2];
      int[] ensuredFrame = new int[2];
      int size;
      boolean shadowDenied;

      int index(VertexFormat format) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               return i;
            }
         }
         if (this.size == this.formats.length) {
            this.formats = Arrays.copyOf(this.formats, this.size * 2);
            this.reason = Arrays.copyOf(this.reason, this.size * 2);
            this.ensuredFrame = Arrays.copyOf(this.ensuredFrame, this.size * 2);
         }
         this.formats[this.size] = format;
         this.reason[this.size] = Integer.MIN_VALUE;
         this.ensuredFrame[this.size] = Integer.MIN_VALUE;
         return this.size++;
      }
   }

   /** Model-local vertices of a part's cubes exactly as the active Cube.compile writes them for identity pose, light 0, no overlay, white. */
   public static void writeLocal(List<ModelPart.Cube> cubes, BufferBuilder out) {
      for (int i = 0, n = cubes.size(); i < n; i++) {
         cubes.get(i).compile(IDENTITY, out, 0, 0, -1);
      }
   }

   /** Bytes of {@link #writeLocal}; null = nothing written (every face hidden). Pure CPU (tests use it). */
   public static byte @Nullable [] bakeLocal(List<ModelPart.Cube> cubes, VertexFormat format, ByteBufferBuilder scratch) {
      BufferBuilder b = new BufferBuilder(scratch, PrimitiveTopology.QUADS, format);
      writeLocal(cubes, b);
      MeshData md = b.build();
      if (md == null) {
         return null;
      }
      try {
         ByteBuffer vb = md.vertexBuffer();
         byte[] out = new byte[vb.remaining()];
         vb.get(vb.position(), out);
         return out;
      } finally {
         md.close();
      }
   }

   /** The tint multiply (mesh color x instance color) is exact only for a white mesh: every Color byte must be 0xFF. */
   public static boolean allWhite(byte[] local, VertexFormat format) {
      VertexFormatElement color = format.getElement("Color");
      if (color == null) {
         return true;
      }
      int stride = format.getVertexSize();
      for (int v = color.offset(); v + 3 < local.length; v += stride) {
         if (local[v] != (byte)0xFF || local[v + 1] != (byte)0xFF || local[v + 2] != (byte)0xFF || local[v + 3] != (byte)0xFF) {
            return false;
         }
      }
      return true;
   }

   private static final int BUILD_OK = -1;

   // returns BUILD_OK or a reason
   private static int buildMesh(ModelPartAccess part, VertexFormat format) {
      long t0 = System.nanoTime();
      if (buildBuffer == null) {
         buildBuffer = new ByteBufferBuilder(4096);
      }
      byte[] local;
      try {
         local = bakeLocal(part.aeterna$cubes(), format, buildBuffer);
      } catch (Throwable t) {
         Aeterna.LOG.error("[EntityModel][MeshFail] stage=bake format={} error={}", format, t.toString());
         return R_MESH_FAIL;
      }
      Mesh mesh;
      if (local == null) {
         mesh = new Mesh(null, 0, new byte[0], format);
      } else {
         if (!allWhite(local, format)) {
            return R_MESH_COLOR;
         }
         int count = local.length / format.getVertexSize();
         GpuVertexSlabPool.Allocation alloc;
         try {
            alloc = GpuVertexSlabPool.allocate("AeternaModelPart", local.length);
            GpuRetainedPool.uploadSegments(alloc.buffer, alloc.byteOffset, List.of(local));
         } catch (Throwable t) {
            Aeterna.LOG.error("[EntityModel][MeshFail] stage=upload bytes={} error={}", local.length, t.toString());
            return R_MESH_FAIL;
         }
         mesh = new Mesh(alloc, count, local, format);
         meshBytesLive += local.length;
         meshBuildBytes += local.length;
      }
      mesh.lastUsedFrame = frameId;
      PartMeshes pm = (PartMeshes)part.aeterna$partMeshes();
      if (pm == null) {
         pm = new PartMeshes();
         part.aeterna$setPartMeshes(pm);
      }
      pm.put(format, mesh);
      ALL_MESHES.add(mesh);
      meshBuilds++;
      long ns = System.nanoTime() - t0;
      buildNs += ns;
      buildNsMax = Math.max(buildNsMax, ns);
      return BUILD_OK;
   }

   private static @Nullable Mesh meshOf(ModelPartAccess part, VertexFormat format) {
      PartMeshes pm = (PartMeshes)part.aeterna$partMeshes();
      return pm == null ? null : pm.get(format);
   }

   // Validates the model for this format once (cube classes), then makes sure every part with cubes has a live mesh, once per frame.
   private static int ensure(Model<?> model, VertexFormat format) {
      ModelMeshSetHolder holder = (ModelMeshSetHolder)(Object)model;
      ModelSet set = (ModelSet)holder.aeterna$meshSet();
      if (set == null) {
         set = new ModelSet();
         holder.aeterna$setMeshSet(set);
      }
      if (set.shadowDenied) {
         return R_SHADOW_DENIED;
      }
      int i = set.index(format);
      if (set.reason[i] == Integer.MIN_VALUE) {
         set.reason[i] = validate(model);
      }
      if (set.reason[i] != BUILD_OK) {
         return set.reason[i];
      }
      if (set.ensuredFrame[i] == frameId) {
         return BUILD_OK;
      }
      List<ModelPart> parts = model.allParts();
      for (int p = 0, n = parts.size(); p < n; p++) {
         ModelPartAccess part = (ModelPartAccess)(Object)parts.get(p);
         if (part.aeterna$cubes().isEmpty()) {
            continue;
         }
         Mesh mesh = meshOf(part, format);
         if (mesh == null || mesh.isRetired()) {
            int r = buildMesh(part, format);
            if (r != BUILD_OK) {
               set.reason[i] = r;
               Aeterna.LOG.warn("[EntityModel][Deny] model={} format={} reason={}", model.getClass().getName(), format, REASON_NAMES[r]);
               return r;
            }
         } else {
            mesh.lastUsedFrame = frameId;
         }
      }
      set.ensuredFrame[i] = frameId;
      return BUILD_OK;
   }

   private static int validate(Model<?> model) {
      List<ModelPart> parts = model.allParts();
      for (int p = 0, n = parts.size(); p < n; p++) {
         if (parts.get(p).getClass() != ModelPart.class) {
            // a mod's ModelPart subclass may override render / translateAndRotate in ways the walk can't see
            Aeterna.LOG.info("[EntityModel][Deny] model={} reason=customCube part={}", model.getClass().getName(), parts.get(p).getClass().getName());
            return R_CUSTOM_CUBE;
         }
         List<ModelPart.Cube> cubes = ((ModelPartAccess)(Object)parts.get(p)).aeterna$cubes();
         for (int c = 0, cn = cubes.size(); c < cn; c++) {
            if (cubes.get(c).getClass() != ModelPart.Cube.class) {
               Aeterna.LOG.info("[EntityModel][Deny] model={} reason=customCube cube={}", model.getClass().getName(), cubes.get(c).getClass().getName());
               return R_CUSTOM_CUBE;
            }
         }
      }
      return BUILD_OK;
   }

   /** Children in vanilla's iteration order; re-snapshotted when the map's size changes (a mod adding / removing a child). */
   static ModelPart[] children(ModelPartAccess part) {
      ModelPart[] arr = part.aeterna$childArray();
      Map<String, ModelPart> map = part.aeterna$children();
      if (arr == null || arr.length != map.size()) {
         arr = map.values().toArray(new ModelPart[0]);
         part.aeterna$setChildArray(arr);
         childSnapshots++;
      }
      return arr;
   }

   // ---------------------------------------------------------------- slots + records

   static final class Slot {
      int frame;
      boolean ordered;
      // order-sensitive slot vanilla wrote into this frame: no instanced records allowed (they'd draw before vanilla's vertices)
      boolean vanillaOwned;
      int[] recs = new int[32];
      int count;
      long[] keys = new long[32];
      Mesh[] runMesh = new Mesh[16];
      int[] runFirst = new int[16];
      int[] runLen = new int[16];
      int runCount;

      void add(int rec) {
         if (this.count == this.recs.length) {
            this.recs = Arrays.copyOf(this.recs, this.count * 2);
         }
         this.recs[this.count++] = rec;
      }

      void addRun(Mesh mesh, int first, int len) {
         if (this.runCount == this.runMesh.length) {
            this.runMesh = Arrays.copyOf(this.runMesh, this.runCount * 2);
            this.runFirst = Arrays.copyOf(this.runFirst, this.runCount * 2);
            this.runLen = Arrays.copyOf(this.runLen, this.runCount * 2);
         }
         this.runMesh[this.runCount] = mesh;
         this.runFirst[this.runCount] = first;
         this.runLen[this.runCount] = len;
         this.runCount++;
      }
   }

   static final class Record {
      Mesh mesh;
      List<ModelPart.Cube> cubes;
      // full copy of vanilla's Pose at compile time (pose, normal, trustedNormals): flushToVanilla recompiles from it bit-exactly
      final PoseStack.Pose pose = new PoseStack().last();
      int light;
      int overlay;
      int color;

      boolean normalize() {
         return !((PoseStackPoseAccessor)(Object)this.pose).aeterna$trustedNormals();
      }
   }

   private static Slot obtainSlot() {
      Slot s;
      if (slotPoolIndex < SLOT_POOL.size()) {
         s = SLOT_POOL.get(slotPoolIndex++);
      } else {
         s = new Slot();
         SLOT_POOL.add(s);
         slotPoolIndex++;
      }
      s.count = 0;
      s.runCount = 0;
      s.vanillaOwned = false;
      return s;
   }

   private static Record obtainRecord() {
      if (recordCount == RECORDS.length) {
         RECORDS = Arrays.copyOf(RECORDS, recordCount * 2);
      }
      Record r = RECORDS[recordCount];
      if (r == null) {
         r = new Record();
         RECORDS[recordCount] = r;
      }
      recordCount++;
      return r;
   }

   // ---------------------------------------------------------------- frame

   /** FeatureRenderDispatcher.prepareFrameWithContext of the level frame (before vanilla's prepare). Returns the previous state. */
   public static boolean beginPrepare(@Nullable StagedVertexBuffer buffer, boolean level) {
      boolean previous = preparing;
      if (!level) {
         preparing = false;
         return previous;
      }
      frameId++;
      frames++;
      SLOTS.clear();
      slotPoolIndex = 0;
      recordCount = 0;
      framePrepared = false;
      frameInstances = null;
      maxIndexCount = 0;
      INSTANCES.beginFrame();
      staged = (StagedVertexBufferAccessor)buffer;
      Minecraft mc = Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
      preparing = buffer != null && isActive();
      evictIfOverCap();
      return previous;
   }

   public static void restorePreparing(boolean previous) {
      preparing = previous;
   }

   /** After vanilla's prepare of the level frame: records in final draw order -> one instance upload; index buffer sized. */
   public static void endPrepare() {
      if (!preparing) {
         return;
      }
      preparing = false;
      long t0 = System.nanoTime();
      Record[] recs = RECORDS;
      RetainedInstanceStream stream = INSTANCES;
      for (int s = 0, sn = SLOTS.size(); s < sn; s++) {
         Slot slot = SLOTS.get(s);
         int n = slot.count;
         if (!slot.ordered && n > 1) {
            if (slot.keys.length < n) {
               slot.keys = new long[Math.max(n, slot.keys.length * 2)];
            }
            for (int i = 0; i < n; i++) {
               // mesh id, then submission order: stable grouping by mesh
               slot.keys[i] = ((long)recs[slot.recs[i]].mesh.id << 32) | i;
            }
            Arrays.sort(slot.keys, 0, n);
            for (int i = 0; i < n; i++) {
               slot.keys[i] = slot.recs[(int)slot.keys[i]];
            }
            for (int i = 0; i < n; i++) {
               slot.recs[i] = (int)slot.keys[i];
            }
         }
         slot.runCount = 0;
         Mesh runMesh = null;
         int runFirst = 0;
         int runLen = 0;
         for (int i = 0; i < n; i++) {
            Record r = recs[slot.recs[i]];
            int inst = stream.add(r.pose.pose(), r.pose.normal(), r.normalize(), r.light, r.overlay, r.color);
            if (runMesh == r.mesh && inst == runFirst + runLen) {
               runLen++;
            } else {
               if (runMesh != null) {
                  slot.addRun(runMesh, runFirst, runLen);
               }
               runMesh = r.mesh;
               runFirst = inst;
               runLen = 1;
            }
            maxIndexCount = Math.max(maxIndexCount, r.mesh.indexCount);
         }
         if (runMesh != null) {
            slot.addRun(runMesh, runFirst, runLen);
         }
      }
      lastFrameRecords = recordCount;
      lastFrameSlots = SLOTS.size();
      peakRecordsPerFrame = Math.max(peakRecordsPerFrame, recordCount);
      slotsUsed += SLOTS.size();
      if (recordCount > 0) {
         frameInstances = stream.upload();
         if (frameInstances == null) {
            uploadFailures++;
            uploadDisabledUntilFrame = frameId + Math.max(1, Tunables.entityUploadFailBackoffFrames);
            Aeterna.LOG.error("[EntityModel][UploadFail] records={} frame={}: this frame's instanced parts are lost; instancing paused for {} frames",
               recordCount, frameId, Tunables.entityUploadFailBackoffFrames);
         }
         if (maxIndexCount > 0) {
            AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seq.requestIndexCount(maxIndexCount);
            seq.resizeToRequestedIndexCount();
         }
      }
      framePrepared = true;
      prepareNs += System.nanoTime() - t0;
   }

   private static void evictIfOverCap() {
      int cap = Math.max(64, Tunables.entityPartMeshCap);
      if (ALL_MESHES.size() <= cap) {
         return;
      }
      // drop meshes unused for at least one full frame, oldest first, down to 3/4 of the cap
      int target = cap - cap / 4;
      int[] ages = new int[ALL_MESHES.size()];
      for (int i = 0; i < ages.length; i++) {
         ages[i] = ALL_MESHES.get(i).lastUsedFrame;
      }
      Arrays.sort(ages);
      int excess = ALL_MESHES.size() - target;
      int cutoff = Math.min(ages[Math.min(ages.length - 1, Math.max(0, excess - 1))], frameId - 2);
      int w = 0;
      for (int i = 0, n = ALL_MESHES.size(); i < n; i++) {
         Mesh m = ALL_MESHES.get(i);
         if (m.lastUsedFrame <= cutoff) {
            m.retire();
            meshEvictions++;
         } else {
            ALL_MESHES.set(w++, m);
         }
      }
      while (ALL_MESHES.size() > w) {
         ALL_MESHES.remove(ALL_MESHES.size() - 1);
      }
      Aeterna.LOG.info("[EntityModel][Evict] cap={} kept={} cutoffFrame={}", cap, w, cutoff);
   }

   public static void clearAll() {
      for (int i = 0, n = ALL_MESHES.size(); i < n; i++) {
         ALL_MESHES.get(i).retire();
      }
      ALL_MESHES.clear();
      TYPE_REASON.clear();
      SLOTS.clear();
      slotPoolIndex = 0;
      recordCount = 0;
      framePrepared = false;
      preparing = false;
      frameInstances = null;
      INSTANCES.close();
      // ModelSet validation records live on Model objects; bump the frame so every set re-ensures (meshes were retired above).
      frameId += 2;
   }

   public static int meshCount() {
      return ALL_MESHES.size();
   }

   // ---------------------------------------------------------------- submit (ModelFeatureRenderer.prepareModel -> renderToBuffer)

   // cached per render type until clearAll (resource reload): -1 = instancable, else a reason
   private static int typeReason(RenderType rt) {
      Integer cached = TYPE_REASON.get(rt);
      if (cached != null) {
         return cached;
      }
      int r = computeTypeReason(rt);
      TYPE_REASON.put(rt, r);
      if (r != BUILD_OK) {
         Aeterna.LOG.info("[EntityModel][Type] {} -> vanilla ({})", ((RenderTypePrepareAccess)(Object)rt).aeterna$name(), REASON_NAMES[r]);
      }
      return r;
   }

   private static int computeTypeReason(RenderType rt) {
      if (rt.primitiveTopology() != PrimitiveTopology.QUADS) {
         return R_TOPOLOGY;
      }
      RenderTypePrepareAccess access = (RenderTypePrepareAccess)(Object)rt;
      int r = twinReason(access.aeterna$resolvePipeline(null));
      if (r != BUILD_OK || !access.aeterna$hasOit()) {
         return r;
      }
      for (OitStage stage : OitStage.values()) {
         r = twinReason(access.aeterna$resolvePipeline(stage));
         if (r != BUILD_OK) {
            return r;
         }
      }
      return BUILD_OK;
   }

   private static int twinReason(@Nullable RenderPipeline source) {
      RenderPipeline twin = RetainedPipelines.twinFor(source);
      if (twin == null) {
         return R_NO_TWIN;
      }
      return RenderSystem.getCompiledPipelineNullable(twin) == null ? R_NOT_COMPILED : BUILD_OK;
   }

   /** Blended types whose order shows: not drawn in an OIT pass (mirrors SubmitNodeCollection's phase routing). */
   public static boolean orderMatters(boolean hasBlending, boolean forceSolidModelPhase, boolean useImprovedTransparency) {
      return hasBlending && !(useImprovedTransparency && !forceSolidModelPhase);
   }

   private static void count(int reason, Model<?> model) {
      REASONS[reason]++;
      long[] byModel = BY_MODEL_CLASS.get(model.getClass());
      if (byModel == null) {
         byModel = new long[2];
         BY_MODEL_CLASS.put(model.getClass(), byModel);
         String name = model.getClass().getSimpleName();
         BY_MODEL.put(name.isEmpty() ? model.getClass().getName() : name, byModel);
      }
      byModel[reason == R_INSTANCED ? 0 : 1]++;
   }

   /**
    * WrapWithCondition of {@code model.renderToBuffer(poseStack, buffer, light, overlay, color)} in prepareModel: true = vanilla compiles
    * (fallback), false = the parts were recorded as instances on the buffer's draw slot.
    */
   public static boolean renderVanilla(Model<?> model, PoseStack poseStack, VertexConsumer buffer, int light, int overlay, int color, RenderType rt) {
      if (!preparing) {
         if (isActive()) {
            count(R_OTHER_FRAME, model);
         }
         return true;
      }
      int reason = reasonFor(model, buffer, rt);
      if (reason != BUILD_OK) {
         count(reason, model);
         noteVanillaWrite(rt);
         return true;
      }
      Slot slot = slotFor(staged.aeterna$lastBuildingDraw(), rt);
      if (slot.vanillaOwned) {
         // vanilla already wrote into this order-sensitive slot: the instanced draw (issued before the slot's vertices) would misorder
         count(R_ORDERED_MIXED, model);
         return true;
      }
      int startRec = recordCount;
      int startSlot = slot.count;
      VertexFormat format = rt.format();
      traverse(model.root(), poseStack, format, slot, light, overlay, color);
      if (shadowVerify && !shadowMatches(model, poseStack, buffer, light, overlay, color, format, startRec)) {
         // roll back: this frame draws the vanilla way, the model class is denied from now on
         recordCount = startRec;
         slot.count = startSlot;
         ModelSet set = (ModelSet)((ModelMeshSetHolder)(Object)model).aeterna$meshSet();
         if (set != null) {
            set.shadowDenied = true;
         }
         count(R_SHADOW_MISMATCH, model);
         noteVanillaWrite(rt);
         return true;
      }
      for (int i = startRec; i < recordCount; i++) {
         verticesAvoided += RECORDS[i].mesh.vertexCount;
      }
      records += recordCount - startRec;
      count(R_INSTANCED, model);
      return false;
   }

   private static Slot slotFor(StagedVertexBuffer.Draw draw, RenderType rt) {
      ModelSlotHolder holder = (ModelSlotHolder)draw;
      Object o = holder.aeterna$modelSlot();
      if (o instanceof Slot s && s.frame == frameId) {
         return s;
      }
      Slot slot = obtainSlot();
      slot.frame = frameId;
      slot.ordered = orderMatters(rt.hasBlending(), rt.forceSolidModelPhase(), frameUseOit);
      holder.aeterna$setModelSlot(slot);
      SLOTS.add(slot);
      return slot;
   }

   /**
    * A submit is about to be compiled by vanilla into its draw slot. In an order-sensitive slot (blended, no OIT) the slot's instanced
    * records would draw before every vanilla vertex of the slot, so they are first written into the slot's buffer the vanilla way
    * (same Cube.compile, same saved Pose = vanilla's bytes in vanilla's order) and the slot becomes vanilla-owned for the frame.
    */
   public static void noteVanillaWrite(RenderType rt) {
      StagedVertexBufferAccessor sa = staged;
      if (!preparing || sa == null || !RenderSystem.isOnRenderThread()) {
         return;
      }
      StagedVertexBuffer.Draw draw = sa.aeterna$lastBuildingDraw();
      BufferBuilder builder = sa.aeterna$lastVertexBuilder();
      if (draw == null || builder == null || !orderMatters(rt.hasBlending(), rt.forceSolidModelPhase(), frameUseOit)) {
         return;
      }
      Slot slot = slotFor(draw, rt);
      if (slot.vanillaOwned) {
         return;
      }
      slot.vanillaOwned = true;
      if (slot.count > 0) {
         flushToVanilla(slot, builder);
      }
   }

   /**
    * Before VertexReplay may replay a submit's cached vertices (it writes them without reaching renderToBuffer): an order-sensitive slot
    * that already holds instanced records gets them written back first, so the replayed vertices land after them, as in vanilla.
    */
   public static void beforeReplay(Object renderer, RenderType rt) {
      if (!preparing || !orderMatters(rt.hasBlending(), rt.forceSolidModelPhase(), frameUseOit) || !RenderSystem.isOnRenderThread()) {
         return;
      }
      // = the getVertexBuilder vanilla / the replay calls next for this submit (idempotent: same group, same draw, same builder)
      ((io.github.aeterna.mixin.RenderTypeFeatureRendererInvoker)renderer).aeterna$getVertexBuilder(rt);
      StagedVertexBufferAccessor sa = staged;
      StagedVertexBuffer.Draw draw = sa == null ? null : sa.aeterna$lastBuildingDraw();
      BufferBuilder builder = sa == null ? null : sa.aeterna$lastVertexBuilder();
      if (draw == null || builder == null) {
         return;
      }
      Object o = ((ModelSlotHolder)draw).aeterna$modelSlot();
      if (o instanceof Slot slot && slot.frame == frameId && !slot.vanillaOwned && slot.count > 0) {
         slot.vanillaOwned = true;
         flushToVanilla(slot, builder);
      }
   }

   static void flushToVanilla(Slot slot, BufferBuilder builder) {
      for (int i = 0; i < slot.count; i++) {
         Record r = RECORDS[slot.recs[i]];
         List<ModelPart.Cube> cubes = r.cubes;
         for (int c = 0, n = cubes.size(); c < n; c++) {
            cubes.get(c).compile(r.pose, builder, r.light, r.overlay, r.color);
         }
         verticesAvoided -= r.mesh.vertexCount;
      }
      flushedRecords += slot.count;
      flushedSlots++;
      slot.count = 0;
   }

   private static int reasonFor(Model<?> model, VertexConsumer buffer, RenderType rt) {
      if (StateVerifier.active) {
         return R_VERIFIER;
      }
      if (!RenderSystem.isOnRenderThread()) {
         return R_OFF_THREAD;
      }
      if (VertexReplay.isCapturing() || ItemGpuBatchManager.isCapturing()) {
         return R_CAPTURING;
      }
      if (frameId < uploadDisabledUntilFrame) {
         return R_UPLOAD_DISABLED;
      }
      int r = typeReason(rt);
      if (r != BUILD_OK) {
         return r;
      }
      StagedVertexBufferAccessor sa = staged;
      if (sa == null || sa.aeterna$lastBuildingDraw() == null || sa.aeterna$lastVertexBuilder() != buffer) {
         return R_WRAPPED_BUFFER;
      }
      if (((ModelSlotHolder)sa.aeterna$lastBuildingDraw()).aeterna$quadSorting() != null) {
         return R_SORTED;
      }
      if (!orderedBlended && orderMatters(rt.hasBlending(), rt.forceSolidModelPhase(), frameUseOit)) {
         return R_BLENDED_ORDER;
      }
      return ensure(model, rt.format());
   }

   /** A part's cubes and children (in-game: the ModelPart duck; tests: reflection, no mixins applied there). */
   public interface PartTree {
      List<ModelPart.Cube> cubes(ModelPart part);

      ModelPart[] children(ModelPart part);
   }

   /** Receives each part ModelPart.render would compile, with the exact Pose it would compile it with. */
   public interface PartSink {
      void part(ModelPart part, List<ModelPart.Cube> cubes, PoseStack.Pose pose);
   }

   static final PartTree DUCK_TREE = new PartTree() {
      @Override
      public List<ModelPart.Cube> cubes(ModelPart part) {
         return ((ModelPartAccess)(Object)part).aeterna$cubes();
      }

      @Override
      public ModelPart[] children(ModelPart part) {
         return RetainedModelEngine.children((ModelPartAccess)(Object)part);
      }
   };

   // current submit, read by RECORD_SINK (static: no capture allocation per submit)
   private static VertexFormat sinkFormat;
   private static Slot sinkSlot;
   private static int sinkLight;
   private static int sinkOverlay;
   private static int sinkColor;

   private static final PartSink RECORD_SINK = (part, cubes, pose) -> {
      Mesh mesh = meshOf((ModelPartAccess)(Object)part, sinkFormat);
      if (mesh.vertexCount > 0) {
         Record r = obtainRecord();
         r.mesh = mesh;
         r.cubes = cubes;
         r.pose.set(pose);
         r.light = sinkLight;
         r.overlay = sinkOverlay;
         r.color = sinkColor;
         sinkSlot.add(recordCount - 1);
      }
   };

   private static void traverse(ModelPart root, PoseStack poseStack, VertexFormat format, Slot slot, int light, int overlay, int color) {
      sinkFormat = format;
      sinkSlot = slot;
      sinkLight = light;
      sinkOverlay = overlay;
      sinkColor = color;
      walk(root, poseStack, DUCK_TREE, RECORD_SINK);
      sinkSlot = null;
   }

   /** = ModelPart.render: visible, empty, push, translateAndRotate, compile unless skipDraw, children, pop. */
   public static void walk(ModelPart part, PoseStack poseStack, PartTree tree, PartSink sink) {
      if (!part.visible) {
         return;
      }
      List<ModelPart.Cube> cubes = tree.cubes(part);
      ModelPart[] kids = tree.children(part);
      if (cubes.isEmpty() && kids.length == 0) {
         return;
      }
      poseStack.pushPose();
      part.translateAndRotate(poseStack);
      if (!part.skipDraw && !cubes.isEmpty()) {
         sink.part(part, cubes, poseStack.last());
      }
      for (ModelPart child : kids) {
         walk(child, poseStack, tree, sink);
      }
      poseStack.popPose();
   }

   // ---------------------------------------------------------------- execute (RenderTypeFeatureRenderer.executeGroup, per vanilla draw slot)

   public static void executeSlot(StagedVertexBuffer.Draw draw, @Nullable OitStage stage, RenderPass pass, PreparedRenderType prepared) {
      Object o = ((ModelSlotHolder)draw).aeterna$modelSlot();
      if (!(o instanceof Slot slot) || slot.frame != frameId || slot.runCount == 0) {
         return;
      }
      if (!framePrepared || frameInstances == null) {
         lostSlots++;
         return;
      }
      long t0 = System.nanoTime();
      RenderPipeline source = stage == null ? prepared.pipeline() : (prepared.oitPipelineSet() == null ? null : prepared.oitPipelineSet().getPipeline(stage));
      // tripwire: the prepare-time order decision must match the pass this slot actually executes in
      boolean blended = source != null && hasBlending(source);
      if (slot.ordered != (blended && stage == null) && orderMispredicts++ < 16) {
         Aeterna.LOG.warn("[EntityModel][OrderMispredict] type={} ordered={} blended={} stage={}", prepared.name(), slot.ordered, blended, stage);
      }
      RenderPipeline twin = RetainedPipelines.twinFor(source);
      CompiledRenderPipeline compiled = twin == null ? null : RenderSystem.getCompiledPipelineNullable(twin);
      if (compiled == null) {
         missingPipelineAtDraw++;
         return;
      }
      pass.setPipeline(compiled);
      ScissorState scissor = prepared.scissorState();
      if (scissor.enabled()) {
         pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
      }
      RenderSystem.bindDefaultUniforms(pass);
      pass.setUniform("DynamicTransforms", prepared.dynamicTransforms());
      List<PreparedRenderType.Texture> textures = prepared.textures();
      for (int i = 0, n = textures.size(); i < n; i++) {
         PreparedRenderType.Texture t = textures.get(i);
         pass.setUniform(t.name(), t.textureView(), t.sampler());
      }
      AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      pass.setVertexBuffer(1, frameInstances);
      for (int i = 0; i < slot.runCount; i++) {
         Mesh mesh = slot.runMesh[i];
         if (mesh.isRetired() || mesh.vertexSlice == null) {
            staleAtDraw++;
            continue;
         }
         int len = slot.runLen[i];
         pass.setVertexBuffer(0, mesh.vertexSlice);
         pass.setIndexBuffer(seq.getBuffer(mesh.indexCount), seq.type());
         pass.drawIndexed(mesh.indexCount, len, 0, 0, slot.runFirst[i]);
         drawCalls++;
         runInstances += len;
         if (len > 1) {
            instancedDraws++;
         }
         if (slot.ordered) {
            orderedRuns++;
         }
      }
      executeNs += System.nanoTime() - t0;
   }

   private static boolean hasBlending(RenderPipeline pipeline) {
      for (var cts : pipeline.getColorTargetStates()) {
         if (cts != null && cts.blendFunction().isPresent()) {
            return true;
         }
      }
      return false;
   }

   // ---------------------------------------------------------------- CPU emulation of retained_entity.vsh + shadow verify

   /** What retained_entity.vsh feeds the rasterizer for this part mesh + instance, as the vertex bytes the cube writer would bake. */
   public static byte[] emulate(byte[] local, VertexFormat format, int count, Matrix4fc pose, Matrix3fc normal, boolean normalize, int light, int overlay, int color) {
      int stride = format.getVertexSize();
      byte[] out = Arrays.copyOf(local, count * stride);
      ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder());
      int pos = format.getElement("Position").offset();
      VertexFormatElement col = format.getElement("Color");
      VertexFormatElement uv1 = format.getElement("UV1");
      VertexFormatElement uv2 = format.getElement("UV2");
      VertexFormatElement nrm = format.getElement("Normal");
      Vector3f p = new Vector3f();
      Vector3f n = new Vector3f();
      for (int i = 0; i < count; i++) {
         int v = i * stride;
         pose.transformPosition(b.getFloat(v + pos), b.getFloat(v + pos + 4), b.getFloat(v + pos + 8), p);
         b.putFloat(v + pos, p.x).putFloat(v + pos + 4, p.y).putFloat(v + pos + 8, p.z);
         if (col != null) {
            // white mesh x instance color = the tint (ARGB -> RGBA8 bytes, = BufferBuilder.setColor)
            int o = v + col.offset();
            b.put(o, (byte)(color >> 16)).put(o + 1, (byte)(color >> 8)).put(o + 2, (byte)color).put(o + 3, (byte)(color >>> 24));
         }
         if (uv1 != null) {
            b.putShort(v + uv1.offset(), (short)(overlay & 0xFFFF)).putShort(v + uv1.offset() + 2, (short)(overlay >>> 16));
         }
         if (uv2 != null) {
            b.putShort(v + uv2.offset(), (short)(light & 0xFFFF)).putShort(v + uv2.offset() + 2, (short)(light >>> 16));
         }
         if (nrm != null) {
            int o = v + nrm.offset();
            normal.transform(b.get(o) / 127.0F, b.get(o + 1) / 127.0F, b.get(o + 2) / 127.0F, n);
            if (normalize) {
               n.normalize();
            }
            b.put(o, RetainedItemEngine.quantizeNormal(n.x)).put(o + 1, RetainedItemEngine.quantizeNormal(n.y)).put(o + 2, RetainedItemEngine.quantizeNormal(n.z));
         }
      }
      return out;
   }

   /** Records [from, to) emulated back to back = the bytes vanilla's traversal would have written for those parts. */
   public static byte[] emulateRecords(int from, int to) {
      int total = 0;
      for (int i = from; i < to; i++) {
         total += RECORDS[i].mesh.local.length;
      }
      byte[] out = new byte[total];
      int off = 0;
      for (int i = from; i < to; i++) {
         Record r = RECORDS[i];
         byte[] e = emulate(r.mesh.local, r.mesh.format, r.mesh.vertexCount, r.pose.pose(), r.pose.normal(), r.normalize(), r.light, r.overlay, r.color);
         System.arraycopy(e, 0, out, off, e.length);
         off += e.length;
      }
      return out;
   }

   private static boolean shadowMatches(Model<?> model, PoseStack poseStack, VertexConsumer buffer, int light, int overlay, int color, VertexFormat format, int startRec) {
      shadowChecks++;
      if (shadowBuffer == null) {
         shadowBuffer = new ByteBufferBuilder(8192);
      }
      BufferBuilder builder = new BufferBuilder(shadowBuffer, PrimitiveTopology.QUADS, format);
      model.renderToBuffer(poseStack, builder, light, overlay, color);
      MeshData md = builder.build();
      byte[] expect = emulateRecords(startRec, recordCount);
      boolean ok;
      int bakedCount = 0;
      if (md == null) {
         ok = expect.length == 0;
      } else {
         try {
            ByteBuffer vb = md.vertexBuffer();
            byte[] baked = new byte[vb.remaining()];
            vb.get(vb.position(), baked);
            bakedCount = md.drawState().vertexCount();
            ok = baked.length == expect.length && VertexReplay.sameVertices(expect, baked, format, bakedCount, 0.0F, 0.0F, 0.0F);
         } finally {
            md.close();
         }
      }
      if (!ok) {
         shadowMismatches++;
         if (shadowLogs++ < 32) {
            Aeterna.LOG.warn("[EntityModel][ShadowMismatch] model={} format={} vertices vanilla={} retained={} light={} overlay={} color={} -> model denied",
               model.getClass().getName(), format, bakedCount, expect.length / Math.max(1, format.getVertexSize()), light, overlay, Integer.toHexString(color));
         }
      }
      return ok;
   }

   // ---------------------------------------------------------------- reporting

   public static String summary() {
      return String.format(Locale.ROOT,
         "meshes %d %dKB built %d evict %d | records %d (last %d slots %d) | calls %d inst %d merged %d ordered %d | shadow %d/%d",
         ALL_MESHES.size(), meshBytesLive / 1024, meshBuilds, meshEvictions, records, lastFrameRecords, lastFrameSlots, drawCalls, runInstances,
         instancedDraws, orderedRuns, shadowMismatches, shadowChecks);
   }

   public static String topModels(int limit) {
      List<Map.Entry<String, long[]>> list = new ArrayList<>(BY_MODEL.entrySet());
      list.sort((a, b) -> Long.compare(b.getValue()[0] + b.getValue()[1], a.getValue()[0] + a.getValue()[1]));
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < list.size() && i < limit; i++) {
         if (i > 0) {
            sb.append(' ');
         }
         Map.Entry<String, long[]> e = list.get(i);
         sb.append(e.getKey()).append('=').append(e.getValue()[0]).append('/').append(e.getValue()[0] + e.getValue()[1]);
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }
}
