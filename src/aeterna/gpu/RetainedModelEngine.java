package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import io.github.aeterna.Aeterna;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.Tunables;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.mixin.BufferBuilderAccessor;
import io.github.aeterna.mixin.PoseStackPoseAccessor;
import io.github.aeterna.mixin.StagedDrawInvoker;
import io.github.aeterna.mixin.StagedVertexBufferAccessor;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.StagedVertexBuffer;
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
 * <p>Meshes. Each distinct part geometry gets one model-local mesh per vertex format, written by vanilla's {@code Cube.compile} body
 * ({@link #writeLocal}, never a replacing writer's) with an identity pose, light 0, no overlay and color -1. Meshes are
 * baked when a {@link ModelPart} is constructed (resource reload: every baked layer definition; {@code ModelPart.<init>} hook), not
 * when an entity is first seen; identical geometry of different parts shares one mesh (content key). All meshes of a format live in one
 * {@link ModelMeshArena} (one vertex buffer, coalescing free ranges, fenced reuse). Meshes baked at construction are pinned (bounded
 * by the game's model set); meshes a frame had to bake (models built while the engine was off, parts a mod added after
 * construction) are "late" and kept in an LRU capped by {@link Tunables#entityPartMeshCap}: eviction happens only when a late mesh
 * is added above the cap, removes the least recently drawn mesh not drawn in the frame being prepared, allocates nothing, and logs
 * only on cap-pressure transitions.
 *
 * <p>Records. Per model submit, vanilla's own {@code setupAnim} has posed the parts; the engine walks the part tree exactly like
 * {@code ModelPart.render} (same visible / skipDraw / empty checks, same {@code translateAndRotate} on the same PoseStack, so every
 * part pose matrix equals vanilla's) and stores one instance record per drawn part (pose, normal matrix, light, overlay, tint) in
 * the frame's instance stream, in submission order. Every visited part is validated in that same walk (its class, its cubes'
 * classes, its mesh): a part with no usable mesh rolls the whole submit back to vanilla (counted), so parts added after the model
 * was built can't crash or draw wrong.
 *
 * <p>Order. A record is attached to vanilla's own draw slot ({@code StagedVertexBuffer.Draw}) and drawn from
 * {@code RenderTypeFeatureRenderer.executeGroup} where vanilla draws that slot. With Exact Submission Order (default) the slot keeps
 * vanilla's exact primitive order: records form runs of consecutive equal-mesh records; a run remembers how many vanilla vertices
 * the slot held when it started; at draw time vanilla's vertex ranges and the runs are interleaved exactly as submitted (vanilla's
 * own draw of the slot is replaced by the same ranges drawn with the same state). So coplanar fragments resolve exactly as in
 * vanilla, opaque and blended alike. The runs of a slot are one multi-draw-indirect call when the device supports it.
 *
 * <p>Equivalence (what is and isn't exact). The twin vertex shader is generated from the live core/entity / rendertype_outline
 * source ({@link TwinShaders}) and feeds the pack's main() the same inputs Cube.compile would bake: bit-identical for the
 * vanilla cube writer with trusted normals (positions in JOML's operation order, precise); with Sodium's writer positions differ by
 * float rounding (measured at runtime by the position probe, on the HUD); untrusted normals are normalized on the GPU (within sqrt
 * precision). Anything the engine can't reproduce goes to vanilla for that submit, counted by reason; the shadow mode compares every
 * taken submit with a vanilla compile and rolls mismatches back (that model instance then stays on vanilla).
 */
public final class RetainedModelEngine {
   // A/B: Entity Engine > Instanced Entity Models (off = vanilla compile for every model submit).
   public static volatile boolean enabled = true;
   // A/B: blended types drawn without OIT instanced too. Off = those submits stay on vanilla's path.
   public static volatile boolean orderedBlended = true;
   // Shadow: every taken submit is also compiled the vanilla way and compared (costly).
   public static volatile boolean shadowVerify = false;
   // A/B: vanilla's exact primitive order inside every slot (runs interleaved with vanilla's vertex ranges). Off = the old order:
   // a slot's records drawn before its vanilla vertices, opaque slots grouped by mesh (changes the winner of exactly coplanar
   // fragments), blended slots flushed to vanilla once vanilla wrote into them.
   public static volatile boolean exactOrder = true;
   // A/B: a slot's runs as one multi-draw-indirect call (device permitting). Off = one drawIndexed per run (same output).
   public static volatile boolean multiDrawIndirect = true;
   // A/B: part meshes baked when a part is constructed (resource reload). Off = baked when first drawn (old behaviour).
   public static volatile boolean bakeAtConstruction = true;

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
   public static final int R_SHADER_PATCH = 17;
   public static final int R_ORDERED_MIXED = 18;
   public static final int R_DEVICE = 19;
   public static final int R_MESH_PENDING = 20;
   public static final int REASON_COUNT = 21;
   // otherFrame = a GUI / hand / off-screen frame (only the level frame is instanced); wrappedBuffer = uv-mapped or crumbling
   // (sheeted decal) submit, or the buffer is not the slot's builder; capturing = VertexReplay / legacy item capture armed;
   // sorted = classic transparency sorts this draw's quads on upload; blendedOrder = blended non-OIT slot with Ordered Blended off;
   // customCube = a mod's ModelPart / Cube subclass (in the drawn tree); meshFail = the cube writer threw (retried after a reload);
   // meshColor = the cube writer didn't write the white color the tint multiply needs (retried after a reload); shadowDenied = this
   // model instance failed a shadow compare earlier; shadowMismatch = rolled back this frame by the shadow; shaderPatch = the pack's
   // entity / outline vertex shader couldn't be transformed into a twin (reason on the HUD); notCompiled = the twin failed to compile
   // this shader reload; orderedMixed = old order only: blended
   // slot vanilla already wrote into; device = no non-zero firstInstance; meshPending = the mesh upload failed (retried on the next
   // arena event: eviction, reload, release).
   public static final String[] REASON_NAMES = {
      "instanced", "off", "otherFrame", "offThread", "stateVerifier", "capturing", "wrappedBuffer", "topology", "noTwin", "notCompiled",
      "sorted", "blendedOrder", "customCube", "meshFail", "meshColor", "shadowDenied", "shadowMismatch", "shaderPatch", "orderedMixed",
      "device", "meshPending"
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
   public static long indirectCalls;
   public static long indirectCommands;
   public static long instancedDraws;
   public static long runInstances;
   public static long orderedRuns;
   public static long vanillaRangeDraws;
   public static long interleavedSlots;
   public static long meshBuilds;
   public static long meshBuildBytes;
   public static long dedupeHits;
   public static long pinnedMeshes;
   public static long lateMeshesBuilt;
   public static long latePartResolves;
   public static long meshEvictions;
   public static long capPressureEvents;
   public static long capPressureFrames;
   public static long meshBytesLive;
   public static long childSnapshots;
   // parts queued at construction / drains that baked something new / drains that only found already-baked meshes
   public static long partsQueued;
   public static long bakeDrains;
   public static long bakeDrainsNoNew;
   public static long bakeNsLast;
   public static long bakeNsTotal;
   public static long sinkAborts;
   // records written back into an order-sensitive slot the vanilla way (old order only)
   public static long flushedRecords;
   public static long flushedSlots;
   public static long prepareNs;
   public static long executeNs;
   public static long buildNs;
   public static long buildNsMax;
   // fallback: a frame whose instance / mesh upload failed is drawn from vanilla-compiled vertices with vanilla's pipelines
   public static long fallbackFrames;
   public static long fallbackRecords;
   // EQUAL-depth (decal / glint) submits that went to vanilla: the instanced base under them is exact only when posExact
   public static long equalDepthVanilla;
   // tripwires
   public static long staleAtDraw;
   public static long missingPipelineAtDraw;
   public static long lostSlots;
   public static long orderMispredicts;
   public static long uploadFailures;
   public static long finishNotReached;
   public static long shadowChecks;
   public static long shadowMismatches;
   public static int peakRecordsPerFrame;
   public static int lastFrameRecords;
   public static int lastFrameSlots;
   public static int lastFrameCommands;
   // generation of "every part mesh a model's ModelSet validated is still live" (bumped by eviction / arena events)
   public static int meshGen;
   // bake failures (deterministic) are retried when this changes (resource reload)
   public static int bakeGen;

   // device capability (probed once when first active)
   private static boolean deviceProbed;
   private static int deviceReason = -1;
   private static boolean deviceMdi;
   private static int deviceMaxIndirect = 1;
   public static String deviceCapabilities = "not probed";
   // position probe: active cube writer vs the twin's position math (JOML order), on real cubes
   public static String positionProbe = "not run";
   public static boolean positionExact;
   private static boolean positionProbed;

   public static final RetainedInstanceStream INSTANCES = new RetainedInstanceStream("AeternaRetainedModels");
   public static final RetainedCommandStream COMMANDS = new RetainedCommandStream("AeternaRetainedModelCommands");

   private static final IdentityHashMap<VertexFormat, ModelMeshArena> ARENAS = new IdentityHashMap<>();
   private static final IdentityHashMap<VertexFormat, Mesh> EMPTY = new IdentityHashMap<>();
   private static final HashMap<MeshKey, Mesh> DEDUPE = new HashMap<>(4096);
   private static final IdentityHashMap<RenderType, Integer> TYPE_INFO = new IdentityHashMap<>();
   private static final PoseStack.Pose IDENTITY = new PoseStack().last();
   private static final List<WeakReference<ModelPart>> PENDING_PARTS = new ArrayList<>();
   private static final List<WeakReference<ModelPart>> DRAIN = new ArrayList<>();
   private static @Nullable VertexFormat @Nullable [] twinFormats;
   private static @Nullable ByteBufferBuilder buildBuffer;
   private static @Nullable ByteBufferBuilder shadowBuffer;
   private static int shadowLogs;
   private static boolean gpuHeld;
   // LRU of late meshes (head = most recently drawn)
   private static @Nullable Mesh lruHead;
   private static @Nullable Mesh lruTail;
   public static int lateMeshes;
   private static boolean capPressure;
   private static int capPressureSinceFrame;

   // frame state
   private static int frameId;
   private static boolean preparing;
   private static boolean framePrepared;
   private static boolean frameUseOit;
   private static boolean fallbackFrame;
   private static boolean mdiFrame;
   private static @Nullable StagedVertexBuffer stagedBuffer;
   private static @Nullable StagedVertexBufferAccessor staged;
   private static @Nullable GpuBufferSlice frameInstances;
   private static @Nullable GpuBufferSlice frameCommands;
   private static int maxIndexCount;
   private static final List<Slot> SLOTS = new ArrayList<>(64);
   private static final List<Slot> SLOT_POOL = new ArrayList<>(64);
   private static int slotPoolIndex;
   private static Record[] RECORDS = new Record[256];
   private static int recordCount;
   private static StagedVertexBuffer.@Nullable Draw emptyDraw;

   private RetainedModelEngine() {
   }

   public static boolean isActive() {
      return enabled && Aeterna.enabled;
   }

   // ---------------------------------------------------------------- meshes

   /** Content key of a mesh: format + the exact bytes the cube writer produced. */
   static final class MeshKey {
      final VertexFormat format;
      final byte[] bytes;
      final int hash;

      MeshKey(VertexFormat format, byte[] bytes) {
         this.format = format;
         this.bytes = bytes;
         this.hash = System.identityHashCode(format) * 31 + Arrays.hashCode(bytes);
      }

      @Override
      public int hashCode() {
         return this.hash;
      }

      @Override
      public boolean equals(Object o) {
         return o instanceof MeshKey k && k.format == this.format && k.hash == this.hash && Arrays.equals(k.bytes, this.bytes);
      }
   }

   public static final class Mesh {
      private static int nextId;
      final int id = nextId++;
      final VertexFormat format;
      final byte[] local;
      final int vertexCount;
      final int indexCount;
      final @Nullable MeshKey key;
      @Nullable ModelMeshArena arena;
      // arena range start (vertices), -1 = none yet
      int firstVertex = -1;
      boolean uploaded;
      boolean pinned;
      boolean retired;
      int lastUsedFrame;
      @Nullable Mesh lruPrev;
      @Nullable Mesh lruNext;

      Mesh(VertexFormat format, byte[] local, @Nullable MeshKey key) {
         this.format = format;
         this.local = local;
         this.vertexCount = local.length / format.getVertexSize();
         this.indexCount = PrimitiveTopology.QUADS.indexCount(this.vertexCount);
         this.key = key;
      }

      public int vertexCount() {
         return this.vertexCount;
      }

      public byte[] local() {
         return this.local;
      }

      /** Usable by this frame's draw: not evicted and uploaded, or uploadable by the frame's flush. */
      boolean drawable() {
         return !this.retired && (this.vertexCount == 0 || this.uploaded || this.arena == null || !this.arena.failed);
      }
   }

   /** Per part: one retained mesh per vertex format, failures (with the bake generation they happened in), a permanent deny. */
   static final class PartMeshes {
      VertexFormat[] formats = new VertexFormat[2];
      @Nullable Mesh[] meshes = new Mesh[2];
      int[] fail = new int[2];
      int[] failGen = new int[2];
      int size;
      int denyReason = BUILD_OK;

      int index(VertexFormat format) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               return i;
            }
         }
         if (this.size == this.formats.length) {
            this.formats = Arrays.copyOf(this.formats, this.size * 2);
            this.meshes = Arrays.copyOf(this.meshes, this.size * 2);
            this.fail = Arrays.copyOf(this.fail, this.size * 2);
            this.failGen = Arrays.copyOf(this.failGen, this.size * 2);
         }
         this.formats[this.size] = format;
         this.fail[this.size] = BUILD_OK;
         this.failGen[this.size] = Integer.MIN_VALUE;
         return this.size++;
      }

      @Nullable Mesh get(VertexFormat format) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               return this.meshes[i];
            }
         }
         return null;
      }
   }

   /** Per model root part (shared by every Model wrapping it): the mesh generation each format was last fully validated in, and a permanent deny (custom classes, shadow). */
   static final class ModelSet {
      VertexFormat[] formats = new VertexFormat[2];
      int[] liveGen = new int[2];
      int size;
      int denyReason = BUILD_OK;

      int index(VertexFormat format) {
         for (int i = 0; i < this.size; i++) {
            if (this.formats[i] == format) {
               return i;
            }
         }
         if (this.size == this.formats.length) {
            this.formats = Arrays.copyOf(this.formats, this.size * 2);
            this.liveGen = Arrays.copyOf(this.liveGen, this.size * 2);
         }
         this.formats[this.size] = format;
         this.liveGen[this.size] = Integer.MIN_VALUE;
         return this.size++;
      }
   }

   /**
    * Model-local vertices of a part's cubes for identity pose, light 0, no overlay, white: vanilla Cube.compile's body run here, so a
    * writer that replaces compile can't change the mesh. Sodium's writer caches face normals per normal matrix in statics that start
    * as (identity, all zero): a bake before any other cube draw got zero normals (instanced parts lit by ambient only).
    */
   public static void writeLocal(List<ModelPart.Cube> cubes, BufferBuilder out) {
      Vector3f normal = new Vector3f();
      Vector3f position = new Vector3f();
      org.joml.Matrix4f pose = IDENTITY.pose();
      for (int i = 0, n = cubes.size(); i < n; i++) {
         for (ModelPart.Polygon polygon : cubes.get(i).polygons) {
            Vector3f nv = IDENTITY.transformNormal(polygon.normal(), normal);
            float nx = nv.x();
            float ny = nv.y();
            float nz = nv.z();
            for (ModelPart.Vertex vertex : polygon.vertices()) {
               Vector3f p = pose.transformPosition(vertex.worldX(), vertex.worldY(), vertex.worldZ(), position);
               out.addVertex(p.x(), p.y(), p.z(), -1, vertex.u(), vertex.v(), 0, 0, nx, ny, nz);
            }
         }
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

   /** A mod's ModelPart / Cube subclass may override render / compile in ways the walk can't see. */
   static boolean foreignClasses(ModelPart part, List<ModelPart.Cube> cubes) {
      if (part.getClass() != ModelPart.class) {
         return true;
      }
      for (int c = 0, n = cubes.size(); c < n; c++) {
         if (cubes.get(c).getClass() != ModelPart.Cube.class) {
            return true;
         }
      }
      return false;
   }

   private static ModelMeshArena arenaFor(VertexFormat format) {
      ModelMeshArena a = ARENAS.get(format);
      if (a == null) {
         a = new ModelMeshArena(format);
         ARENAS.put(format, a);
      }
      return a;
   }

   private static Mesh emptyMesh(VertexFormat format) {
      Mesh m = EMPTY.get(format);
      if (m == null) {
         m = new Mesh(format, new byte[0], null);
         m.pinned = true;
         m.uploaded = true;
         EMPTY.put(format, m);
      }
      return m;
   }

   /**
    * Makes sure {@code part} has a usable mesh for {@code format}; BUILD_OK or a reason. {@code pin}: baked ahead of time (model
    * construction) = never evicted; otherwise a late mesh in the capped LRU. Render thread.
    */
   static int resolve(ModelPart part, VertexFormat format, boolean pin) {
      ModelPartAccess acc = (ModelPartAccess)(Object)part;
      PartMeshes pm = (PartMeshes)acc.aeterna$partMeshes();
      if (pm == null) {
         pm = new PartMeshes();
         acc.aeterna$setPartMeshes(pm);
      }
      if (pm.denyReason != BUILD_OK) {
         return pm.denyReason;
      }
      List<ModelPart.Cube> cubes = acc.aeterna$cubes();
      if (foreignClasses(part, cubes)) {
         pm.denyReason = R_CUSTOM_CUBE;
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[EntityModel][Deny] reason=customCube part={} cubes={}", part.getClass().getName(), cubes.isEmpty() ? "-" : cubes.get(0).getClass().getName());
         }
         return R_CUSTOM_CUBE;
      }
      int fi = pm.index(format);
      Mesh existing = pm.meshes[fi];
      if (existing != null && !existing.retired) {
         if (pin && !existing.pinned) {
            pin(existing);
         }
         return BUILD_OK;
      }
      if (pm.fail[fi] != BUILD_OK && pm.failGen[fi] == bakeGen) {
         return pm.fail[fi];
      }
      long t0 = System.nanoTime();
      if (buildBuffer == null) {
         buildBuffer = new ByteBufferBuilder(4096);
      }
      byte[] local;
      try {
         local = bakeLocal(cubes, format, buildBuffer);
      } catch (Throwable t) {
         pm.fail[fi] = R_MESH_FAIL;
         pm.failGen[fi] = bakeGen;
         Aeterna.LOG.error("[EntityModel][MeshFail] stage=bake format={} error={} -> retried after the next resource reload", format, t.toString());
         return R_MESH_FAIL;
      }
      Mesh mesh;
      if (local == null) {
         mesh = emptyMesh(format);
      } else if (!allWhite(local, format)) {
         pm.fail[fi] = R_MESH_COLOR;
         pm.failGen[fi] = bakeGen;
         return R_MESH_COLOR;
      } else {
         mesh = intern(format, local, pin);
      }
      pm.meshes[fi] = mesh;
      pm.fail[fi] = BUILD_OK;
      if (!pin) {
         latePartResolves++;
      }
      long ns = System.nanoTime() - t0;
      buildNs += ns;
      buildNsMax = Math.max(buildNsMax, ns);
      return BUILD_OK;
   }

   private static Mesh intern(VertexFormat format, byte[] local, boolean pin) {
      MeshKey key = new MeshKey(format, local);
      Mesh m = DEDUPE.get(key);
      if (m != null) {
         dedupeHits++;
         if (pin && !m.pinned) {
            pin(m);
         }
         return m;
      }
      m = new Mesh(format, local, key);
      m.arena = arenaFor(format);
      m.arena.add(m);
      m.lastUsedFrame = frameId;
      DEDUPE.put(key, m);
      meshBuilds++;
      meshBuildBytes += local.length;
      meshBytesLive += local.length;
      if (pin) {
         m.pinned = true;
         pinnedMeshes++;
      } else {
         lruPushFront(m);
         lateMeshes++;
         lateMeshesBuilt++;
         evictOnGrowth();
      }
      return m;
   }

   private static void pin(Mesh m) {
      if (!m.pinned) {
         lruUnlink(m);
         lateMeshes--;
         m.pinned = true;
         pinnedMeshes++;
      }
   }

   // ---------------------------------------------------------------- LRU (late meshes only; intrusive, zero allocation)

   private static void lruPushFront(Mesh m) {
      m.lruPrev = null;
      m.lruNext = lruHead;
      if (lruHead != null) {
         lruHead.lruPrev = m;
      }
      lruHead = m;
      if (lruTail == null) {
         lruTail = m;
      }
   }

   private static void lruUnlink(Mesh m) {
      if (m.lruPrev != null) {
         m.lruPrev.lruNext = m.lruNext;
      } else if (lruHead == m) {
         lruHead = m.lruNext;
      }
      if (m.lruNext != null) {
         m.lruNext.lruPrev = m.lruPrev;
      } else if (lruTail == m) {
         lruTail = m.lruPrev;
      }
      m.lruPrev = null;
      m.lruNext = null;
   }

   /** A drawn mesh: most recently used. O(1). */
   static void touch(Mesh m) {
      m.lastUsedFrame = frameId;
      if (!m.pinned && lruHead != m) {
         lruUnlink(m);
         lruPushFront(m);
      }
   }

   /**
    * Only when a late mesh was just added above the cap: evict least recently drawn late meshes until back at the cap, never one drawn
    * in the frame being prepared (its records still reference it; GPU reads of earlier frames are covered by the arena's fence).
    * If the tail was drawn this frame, every late mesh was (LRU order): cap pressure, counted, logged once per episode.
    */
   static void evictOnGrowth() {
      int cap = Tunables.entityPartMeshCap;
      while (lateMeshes > cap) {
         Mesh t = lruTail;
         if (t == null) {
            break;
         }
         if (t.lastUsedFrame >= frameId) {
            capPressureEvents++;
            if (!capPressure) {
               capPressure = true;
               capPressureSinceFrame = frameId;
               Aeterna.LOG.warn("[EntityModel][CapPressure] kind=start cap={} lateMeshes={} frame={}: every late mesh is drawn this frame, nothing evictable (raise Part Mesh Cap)",
                  cap, lateMeshes, frameId);
            }
            return;
         }
         evict(t);
      }
   }

   private static void evict(Mesh m) {
      lruUnlink(m);
      if (m.key != null) {
         DEDUPE.remove(m.key);
      }
      if (m.arena != null) {
         m.arena.remove(m);
      }
      m.retired = true;
      meshBytesLive -= m.local.length;
      meshEvictions++;
      lateMeshes--;
      meshGen++;
   }

   /** Cap-pressure episode ends on the first frame start that is back under the cap (logged once, with its length). */
   private static void capPressureFrameStart() {
      if (!capPressure) {
         return;
      }
      if (lateMeshes > Tunables.entityPartMeshCap) {
         capPressureFrames++;
         return;
      }
      capPressure = false;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][CapPressure] kind=end frames={} lateMeshes={} cap={}", frameId - capPressureSinceFrame, lateMeshes, Tunables.entityPartMeshCap);
      }
   }

   public static int meshCount() {
      return DEDUPE.size();
   }

   // ---------------------------------------------------------------- bake at construction

   /** ModelPart.<init> RETURN (any thread): queued if it has cubes, baked at the next level frame start on the render thread. */
   public static void onPartConstructed(ModelPart part) {
      if (!bakeAtConstruction || ((ModelPartAccess)(Object)part).aeterna$cubes().isEmpty()) {
         return;
      }
      synchronized (PENDING_PARTS) {
         PENDING_PARTS.add(new WeakReference<>(part));
         partsQueued++;
      }
   }

   /** The binding-0 formats of every entity / outline twin (what a part can be drawn with). */
   static @Nullable VertexFormat @Nullable [] twinFormats() {
      if (twinFormats == null) {
         ArrayList<VertexFormat> out = new ArrayList<>(2);
         for (Map.Entry<RenderPipeline, RenderPipeline> e : RetainedPipelines.twinsView().entrySet()) {
            var vsh = e.getValue().getShaders().get(ShaderType.VERTEX);
            if (RetainedPipelines.ENTITY_VSH.equals(vsh) || RetainedPipelines.OUTLINE_VSH.equals(vsh)) {
               VertexFormat f = e.getKey().getVertexFormatBinding(0);
               if (f != null && !out.contains(f)) {
                  out.add(f);
               }
            }
         }
         if (out.isEmpty()) {
            return null;
         }
         twinFormats = out.toArray(new VertexFormat[0]);
      }
      return twinFormats;
   }

   private static void drainPendingParts() {
      VertexFormat[] formats = twinFormats();
      if (formats == null) {
         return;
      }
      synchronized (PENDING_PARTS) {
         if (PENDING_PARTS.isEmpty()) {
            return;
         }
         DRAIN.addAll(PENDING_PARTS);
         PENDING_PARTS.clear();
      }
      long t0 = System.nanoTime();
      long builds0 = meshBuilds;
      long dedupe0 = dedupeHits;
      int parts = 0;
      int failed = 0;
      ModelPart probeRoot = null;
      for (int p = 0, pn = DRAIN.size(); p < pn; p++) {
         ModelPart part = DRAIN.get(p).get();
         if (part == null) {
            continue;
         }
         parts++;
         for (VertexFormat f : formats) {
            if (resolve(part, f, true) != BUILD_OK) {
               failed++;
            }
         }
         // parents are constructed after their children (PartDefinition.bake): the last part drained is a root
         probeRoot = part;
      }
      DRAIN.clear();
      long ns = System.nanoTime() - t0;
      bakeNsLast = ns;
      bakeNsTotal += ns;
      long newMeshes = meshBuilds - builds0;
      if (newMeshes == 0 && failed == 0) {
         bakeDrainsNoNew++;
      } else {
         bakeDrains++;
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[EntityModel][Bake] parts={} formats={} newMeshes={} dedupeHits={} failures={} ms={} pinned={} late={} totalMeshes={}",
               parts, formats.length, newMeshes, dedupeHits - dedupe0, failed, String.format(Locale.ROOT, "%.2f", ns / 1e6), pinnedMeshes, lateMeshes,
               DEDUPE.size());
         }
      }
      if (!positionProbed && probeRoot != null) {
         probePositions(probeRoot);
      }
   }

   /**
    * Runtime measurement: the active cube writer (vanilla or Sodium) on a real model's cubes under deterministic sample poses vs the
    * twin's position math ({@link #emulate}, = JOML order). Exact = an instanced base and a vanilla-path EQUAL-depth decal over it
    * produce the same depth.
    */
   static void probePositions(ModelPart root) {
      positionProbed = true;
      VertexFormat format = com.mojang.blaze3d.vertex.DefaultVertexFormat.ENTITY;
      ByteBufferBuilder scratch = new ByteBufferBuilder(1 << 14);
      ByteBufferBuilder scratchB = new ByteBufferBuilder(1 << 14);
      long compared = 0;
      long differing = 0;
      int maxUlp = 0;
      try {
         Random r = new Random(0x5EED);
         List<ModelPart> all = root.getAllParts();
         for (int s = 0; s < 8; s++) {
            PoseStack ps = new PoseStack();
            ps.translate(r.nextFloat() * 20f - 10f, r.nextFloat() * 4f, r.nextFloat() * 20f - 10f);
            ps.mulPose(new org.joml.Matrix4f().rotationXYZ(r.nextFloat() * 6f, r.nextFloat() * 6f, r.nextFloat() * 6f));
            ps.scale(-0.9375f, -0.9375f, 0.9375f);
            for (ModelPart part : all) {
               List<ModelPart.Cube> cubes = ((ModelPartAccess)(Object)part).aeterna$cubes();
               if (cubes.isEmpty() || foreignClasses(part, cubes)) {
                  continue;
               }
               byte[] local = bakeLocal(cubes, format, scratchB);
               if (local == null) {
                  continue;
               }
               BufferBuilder b = new BufferBuilder(scratch, PrimitiveTopology.QUADS, format);
               for (ModelPart.Cube c : cubes) {
                  c.compile(ps.last(), b, 0, 0, -1);
               }
               MeshData md = b.build();
               if (md == null) {
                  continue;
               }
               byte[] vanilla;
               try {
                  ByteBuffer vb = md.vertexBuffer();
                  vanilla = new byte[vb.remaining()];
                  vb.get(vb.position(), vanilla);
               } finally {
                  md.close();
               }
               int count = local.length / format.getVertexSize();
               byte[] twin = emulate(local, format, count, ps.last().pose(), ps.last().normal(), false, 0, 0, -1);
               ByteBuffer vb = ByteBuffer.wrap(vanilla).order(ByteOrder.nativeOrder());
               ByteBuffer tb = ByteBuffer.wrap(twin).order(ByteOrder.nativeOrder());
               int pos = format.getElement("Position").offset();
               for (int v = 0; v < Math.min(count, vanilla.length / format.getVertexSize()); v++) {
                  for (int c = 0; c < 3; c++) {
                     int o = v * format.getVertexSize() + pos + c * 4;
                     int ulp = Math.abs(Float.floatToRawIntBits(vb.getFloat(o)) - Float.floatToRawIntBits(tb.getFloat(o)));
                     compared++;
                     if (ulp != 0) {
                        differing++;
                        maxUlp = Math.max(maxUlp, ulp);
                     }
                  }
               }
            }
         }
         positionExact = compared > 0 && differing == 0;
         positionProbe = String.format(Locale.ROOT, "%s (%d/%d coords differ, max %d ulp, tree of %s)", compared == 0 ? "no data" : positionExact ? "exact" : "NOT exact",
            differing, compared, maxUlp, all.size() + " parts");
      } catch (Throwable t) {
         positionProbe = "failed: " + t;
      } finally {
         scratch.close();
         scratchB.close();
      }
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][PositionProbe] {} -> EQUAL-depth decals over instanced parts are {}", positionProbe,
            positionExact ? "exact on either path" : "exact only when the decal is instanced too (equalDepthVanilla counts the others)");
      }
   }

   // Validates the model for this format: every part of allParts has a drawable mesh. O(1) while the mesh generation is unchanged.
   private static int ensure(Model<?> model, VertexFormat format) {
      ModelPartAccess root = (ModelPartAccess)(Object)model.root();
      ModelSet set = (ModelSet)root.aeterna$modelSet();
      if (set == null) {
         set = new ModelSet();
         root.aeterna$setModelSet(set);
      }
      if (set.denyReason != BUILD_OK) {
         return set.denyReason;
      }
      int i = set.index(format);
      if (set.liveGen[i] == meshGen) {
         return BUILD_OK;
      }
      List<ModelPart> parts = model.allParts();
      for (int p = 0, n = parts.size(); p < n; p++) {
         ModelPart part = parts.get(p);
         if (((ModelPartAccess)(Object)part).aeterna$cubes().isEmpty()) {
            if (part.getClass() != ModelPart.class) {
               set.denyReason = R_CUSTOM_CUBE;
               return R_CUSTOM_CUBE;
            }
            continue;
         }
         int r = resolve(part, format, false);
         if (r == R_CUSTOM_CUBE) {
            set.denyReason = R_CUSTOM_CUBE;
         }
         if (r != BUILD_OK) {
            return r;
         }
         Mesh mesh = ((PartMeshes)((ModelPartAccess)(Object)part).aeterna$partMeshes()).get(format);
         if (mesh == null || !mesh.drawable()) {
            return R_MESH_PENDING;
         }
      }
      set.liveGen[i] = meshGen;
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
      // old order only: order-sensitive slot vanilla wrote into this frame (no records allowed after that)
      boolean vanillaOwned;
      @Nullable VertexFormat format;
      // runs of consecutive equal-mesh records, in submission order
      Mesh[] runMesh = new Mesh[16];
      int[] runFirst = new int[16];
      int[] runLen = new int[16];
      // slot's vanilla vertex count when the run started (exact order); 0 in the old order
      int[] runVanilla = new int[16];
      int[] runFallbackVertex = new int[16];
      int runCount;
      int cmdFirst;
      StagedVertexBuffer.@Nullable Draw fallbackDraw;
      int fallbackEnd;
      long[] sortKeys = new long[16];
      Mesh[] sortMesh = new Mesh[16];
      int[] sortFirst = new int[16];
      int[] sortLen = new int[16];

      void addRecord(Mesh mesh, int inst, int vanillaBefore) {
         int last = this.runCount - 1;
         if (last >= 0 && this.runMesh[last] == mesh && this.runFirst[last] + this.runLen[last] == inst && this.runVanilla[last] == vanillaBefore) {
            this.runLen[last]++;
            return;
         }
         if (this.runCount == this.runMesh.length) {
            int n = this.runCount * 2;
            this.runMesh = Arrays.copyOf(this.runMesh, n);
            this.runFirst = Arrays.copyOf(this.runFirst, n);
            this.runLen = Arrays.copyOf(this.runLen, n);
            this.runVanilla = Arrays.copyOf(this.runVanilla, n);
            this.runFallbackVertex = Arrays.copyOf(this.runFallbackVertex, n);
         }
         this.runMesh[this.runCount] = mesh;
         this.runFirst[this.runCount] = inst;
         this.runLen[this.runCount] = 1;
         this.runVanilla[this.runCount] = vanillaBefore;
         this.runCount++;
      }

      /** Old order, opaque slots: runs regrouped by mesh id (stable), as the old per-frame record sort did. */
      void sortRunsByMesh() {
         int n = this.runCount;
         if (n < 2) {
            return;
         }
         if (this.sortKeys.length < n) {
            this.sortKeys = new long[this.runMesh.length];
            this.sortMesh = new Mesh[this.runMesh.length];
            this.sortFirst = new int[this.runMesh.length];
            this.sortLen = new int[this.runMesh.length];
         }
         for (int i = 0; i < n; i++) {
            this.sortKeys[i] = ((long)this.runMesh[i].id << 32) | i;
         }
         Arrays.sort(this.sortKeys, 0, n);
         for (int i = 0; i < n; i++) {
            int k = (int)this.sortKeys[i];
            this.sortMesh[i] = this.runMesh[k];
            this.sortFirst[i] = this.runFirst[k];
            this.sortLen[i] = this.runLen[k];
         }
         System.arraycopy(this.sortMesh, 0, this.runMesh, 0, n);
         System.arraycopy(this.sortFirst, 0, this.runFirst, 0, n);
         System.arraycopy(this.sortLen, 0, this.runLen, 0, n);
      }
   }

   static final class Record {
      Mesh mesh;
      List<ModelPart.Cube> cubes;
      // full copy of vanilla's Pose at compile time (pose, normal, trustedNormals): fallbacks recompile from it bit-exactly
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
      s.runCount = 0;
      s.vanillaOwned = false;
      s.fallbackDraw = null;
      s.fallbackEnd = 0;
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

   private static void probeDevice() {
      deviceProbed = true;
      try {
         var info = RenderSystem.getDevice().getDeviceInfo();
         var f = info.features();
         deviceReason = f.nonZeroFirstInstance() ? BUILD_OK : R_DEVICE;
         deviceMdi = f.drawIndirect() && f.multiDrawIndirect() && !info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues();
         deviceMaxIndirect = Math.max(1, info.limits().maxDrawIndirectDrawCount());
         deviceCapabilities = String.format(Locale.ROOT, "%s | firstInstance %b drawIndirect %b multiDrawIndirect %b mdiHint %b maxIndirect %d -> %s, %s",
            info.name(), f.nonZeroFirstInstance(), f.drawIndirect(), f.multiDrawIndirect(), info.hintsAndWorkarounds().multiDrawIndirectHasKnownIssues(),
            deviceMaxIndirect, deviceReason == BUILD_OK ? "instancing ok" : "NO instancing (firstInstance)", deviceMdi ? "MDI ok" : "per-run draws");
      } catch (Throwable t) {
         deviceReason = R_DEVICE;
         deviceCapabilities = "probe failed: " + t;
      }
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][Capability] {}", deviceCapabilities);
      }
   }

   /** FeatureRenderDispatcher.prepareFrameWithContext of the level frame (before vanilla's prepare). Returns the previous state. */
   public static boolean beginPrepare(@Nullable StagedVertexBuffer buffer, boolean level) {
      boolean previous = preparing;
      if (!level) {
         preparing = false;
         return previous;
      }
      FencedRing.pollRetired();
      frameId++;
      frames++;
      SLOTS.clear();
      slotPoolIndex = 0;
      recordCount = 0;
      framePrepared = false;
      fallbackFrame = false;
      mdiFrame = false;
      frameInstances = null;
      frameCommands = null;
      maxIndexCount = 0;
      INSTANCES.beginFrame();
      COMMANDS.beginFrame();
      stagedBuffer = buffer;
      staged = (StagedVertexBufferAccessor)buffer;
      Minecraft mc = Minecraft.getInstance();
      frameUseOit = mc != null && mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency();
      boolean active = buffer != null && isActive();
      if (!active) {
         if (gpuHeld) {
            releaseGpu();
         }
         preparing = false;
         return previous;
      }
      if (!deviceProbed) {
         probeDevice();
      }
      gpuHeld = true;
      capPressureFrameStart();
      drainPendingParts();
      flushArenas();
      preparing = true;
      return previous;
   }

   public static void restorePreparing(boolean previous) {
      preparing = previous;
   }

   private static boolean flushArenas() {
      boolean ok = true;
      for (ModelMeshArena a : ARENAS.values()) {
         boolean wasFailed = a.failed;
         if (!a.flush()) {
            ok = false;
            if (!wasFailed) {
               meshGen++;
            }
         }
      }
      return ok;
   }

   /**
    * Right before vanilla uploads the frame's staged vertex buffer (FeatureRenderDispatcher.prepareFrameWithContext): meshes baked
    * this frame are uploaded, the frame's instance records and indirect commands are written once. If anything fails, every slot's
    * records are compiled the vanilla way into extra staged draws (vanilla's upload still ahead) and drawn from there with vanilla's
    * pipelines in the same order: the frame looks like vanilla instead of losing its instanced entities.
    */
   public static void finishRecords() {
      if (!preparing || framePrepared) {
         return;
      }
      finish(true);
   }

   private static void finish(boolean canFallback) {
      long t0 = System.nanoTime();
      framePrepared = true;
      if (recordCount == 0) {
         prepareNs += System.nanoTime() - t0;
         return;
      }
      boolean ok = flushArenas();
      // tripwire: every run's mesh must be in its arena's current buffer now
      for (int s = 0, sn = SLOTS.size(); ok && s < sn; s++) {
         Slot slot = SLOTS.get(s);
         for (int k = 0; k < slot.runCount; k++) {
            Mesh m = slot.runMesh[k];
            if (m.retired || !m.uploaded || m.firstVertex < 0 || m.arena == null || m.arena.buffer() == null) {
               staleAtDraw++;
               ok = false;
               break;
            }
         }
      }
      if (ok) {
         frameInstances = INSTANCES.upload();
         if (frameInstances == null) {
            uploadFailures++;
            ok = false;
         }
      }
      if (ok) {
         for (int s = 0, sn = SLOTS.size(); s < sn; s++) {
            Slot slot = SLOTS.get(s);
            if (!exactOrder && !slot.ordered) {
               slot.sortRunsByMesh();
            }
            slot.cmdFirst = COMMANDS.count();
            for (int k = 0; k < slot.runCount; k++) {
               COMMANDS.add(slot.runMesh[k].indexCount, slot.runLen[k], 0, slot.runMesh[k].firstVertex, slot.runFirst[k]);
            }
         }
         lastFrameCommands = COMMANDS.count();
         mdiFrame = false;
         if (multiDrawIndirect && deviceMdi) {
            frameCommands = COMMANDS.upload();
            // a failed command upload only costs API calls: the runs are drawn one by one, same output
            mdiFrame = frameCommands != null;
         }
         if (maxIndexCount > 0) {
            AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seq.requestIndexCount(maxIndexCount);
            seq.resizeToRequestedIndexCount();
         }
      } else if (canFallback && stagedBuffer != null) {
         fallbackAll();
      } else {
         lostSlots += SLOTS.size();
         Aeterna.LOG.error("[EntityModel][Lost] records={} slots={} frame={}: upload failed after vanilla's staged upload, these instanced parts are not drawn this frame",
            recordCount, SLOTS.size(), frameId);
      }
      prepareNs += System.nanoTime() - t0;
   }

   private static boolean fallbackLogged;

   private static void fallbackAll() {
      StagedVertexBuffer sb = stagedBuffer;
      fallbackFrame = true;
      fallbackFrames++;
      fallbackRecords += recordCount;
      if (!fallbackLogged) {
         fallbackLogged = true;
         Aeterna.LOG.error("[EntityModel][UploadFallback] kind=start records={} slots={} frame={}: drawn from vanilla-compiled vertices with vanilla's pipelines this frame (no frame lost)",
            recordCount, SLOTS.size(), frameId);
      }
      for (int s = 0, sn = SLOTS.size(); s < sn; s++) {
         Slot slot = SLOTS.get(s);
         if (slot.runCount == 0) {
            continue;
         }
         StagedVertexBuffer.Draw draw = sb.appendDraw(slot.format, PrimitiveTopology.QUADS);
         BufferBuilder b = (BufferBuilder)sb.getVertexBuilder(draw);
         BufferBuilderAccessor ba = (BufferBuilderAccessor)b;
         slot.fallbackDraw = draw;
         for (int k = 0; k < slot.runCount; k++) {
            slot.runFallbackVertex[k] = ba.aeterna$vertices();
            for (int i = slot.runFirst[k], end = i + slot.runLen[k]; i < end; i++) {
               compileRecord(RECORDS[i], b);
            }
         }
         slot.fallbackEnd = ba.aeterna$vertices();
      }
   }

   private static void compileRecord(Record r, BufferBuilder builder) {
      List<ModelPart.Cube> cubes = r.cubes;
      for (int c = 0, n = cubes.size(); c < n; c++) {
         cubes.get(c).compile(r.pose, builder, r.light, r.overlay, r.color);
      }
   }

   /** After vanilla's prepare of the level frame (after its staged upload). */
   public static void endPrepare() {
      if (!preparing) {
         return;
      }
      if (!framePrepared) {
         // the pre-upload hook didn't run: no vanilla fallback possible any more (tripwire)
         finishNotReached++;
         finish(false);
      }
      preparing = false;
      if (fallbackFrame) {
         fallbackRecordsLastFrame = recordCount;
      } else if (fallbackLogged && fallbackRecordsLastFrame >= 0) {
         fallbackLogged = false;
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[EntityModel][UploadFallback] kind=end frame={} (uploads succeed again)", frameId);
         }
         fallbackRecordsLastFrame = -1;
      }
      lastFrameRecords = recordCount;
      lastFrameSlots = SLOTS.size();
      peakRecordsPerFrame = Math.max(peakRecordsPerFrame, recordCount);
      slotsUsed += SLOTS.size();
   }

   private static int fallbackRecordsLastFrame = -1;

   /** World swap / reload / visual config change: per-frame state only. Meshes are geometry, not world state: they stay. */
   public static void clearAll() {
      SLOTS.clear();
      slotPoolIndex = 0;
      recordCount = 0;
      framePrepared = false;
      preparing = false;
      frameInstances = null;
      frameCommands = null;
      TYPE_INFO.clear();
   }

   /** Engine off / Aeterna disabled: GPU buffers retired (fenced); CPU mesh copies kept, re-uploaded in one write when back on. */
   public static void releaseGpu() {
      for (ModelMeshArena a : ARENAS.values()) {
         a.releaseGpu();
      }
      INSTANCES.close();
      COMMANDS.close();
      gpuHeld = false;
      meshGen++;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][Release] kind=gpu meshes={} (CPU copies kept)", DEDUPE.size());
      }
   }

   /** RenderSystem.setCurrentPipelineCache (resource reload): twins recompiled, so type decisions and bake failures are retried. */
   public static void onPipelineCacheChanged() {
      TYPE_INFO.clear();
      bakeGen++;
      meshGen++;
      twinFormats = null;
      for (ModelMeshArena a : ARENAS.values()) {
         a.clearFailure();
      }
      synchronized (PENDING_PARTS) {
         PENDING_PARTS.removeIf(w -> w.get() == null);
      }
   }

   // ---------------------------------------------------------------- submit (ModelFeatureRenderer.prepareModel -> renderToBuffer)

   private static final int TYPE_EQUAL_DEPTH = 1 << 8;

   // cached per render type until the next pipeline cache swap / clearAll: low byte = reason (0xFF = instancable), bit 8 = EQUAL depth
   private static int typeInfo(RenderType rt) {
      Integer cached = TYPE_INFO.get(rt);
      if (cached != null) {
         return cached;
      }
      int r = computeTypeReason(rt);
      RenderPipeline p = ((RenderTypePrepareAccess)(Object)rt).aeterna$resolvePipeline(null);
      boolean equal = p != null && p.getDepthStencilState() != null && p.getDepthStencilState().depthTest() == CompareOp.EQUAL;
      int info = (r & 0xFF) | (equal ? TYPE_EQUAL_DEPTH : 0);
      TYPE_INFO.put(rt, info);
      if (r != BUILD_OK && io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][Type] {} -> vanilla ({})", ((RenderTypePrepareAccess)(Object)rt).aeterna$name(), REASON_NAMES[r]);
      }
      return info;
   }

   private static int typeReason(RenderType rt) {
      int r = typeInfo(rt) & 0xFF;
      return r == 0xFF ? BUILD_OK : r;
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

   // decided once per pipeline cache (RetainedPipelines): never compiles
   private static int twinReason(@Nullable RenderPipeline source) {
      return switch (RetainedPipelines.state(source)) {
         case RetainedPipelines.STATE_OK -> BUILD_OK;
         case RetainedPipelines.STATE_SHADER_PATCH -> R_SHADER_PATCH;
         case RetainedPipelines.STATE_NOT_COMPILED -> R_NOT_COMPILED;
         default -> R_NO_TWIN;
      };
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
         fallback(reason, model, rt);
         return true;
      }
      StagedVertexBufferAccessor sa = staged;
      StagedVertexBuffer.Draw draw = sa.aeterna$lastBuildingDraw();
      Slot slot = slotFor(draw, rt);
      if (!exactOrder && slot.ordered && slot.vanillaOwned) {
         // old order: vanilla already wrote into this order-sensitive slot; records would draw before its vertices
         count(R_ORDERED_MIXED, model);
         return true;
      }
      int vanillaNow = exactOrder ? ((ModelSlotHolder)draw).aeterna$vertexCount() + ((BufferBuilderAccessor)sa.aeterna$lastVertexBuilder()).aeterna$vertices() : 0;
      int startRec = recordCount;
      int startRuns = slot.runCount;
      int lastLen = startRuns > 0 ? slot.runLen[startRuns - 1] : 0;
      int startMaxIndex = maxIndexCount;
      VertexFormat format = rt.format();
      sinkFormat = format;
      sinkSlot = slot;
      sinkLight = light;
      sinkOverlay = overlay;
      sinkColor = color;
      sinkVanilla = vanillaNow;
      abortReason = BUILD_OK;
      boolean walked = walk(model.root(), poseStack, DUCK_TREE, RECORD_SINK);
      sinkSlot = null;
      if (!walked || shadowVerify && !shadowMatches(model, poseStack, light, overlay, color, format, startRec)) {
         // roll back: this submit draws the vanilla way
         recordCount = startRec;
         INSTANCES.truncate(startRec);
         slot.runCount = startRuns;
         if (startRuns > 0) {
            slot.runLen[startRuns - 1] = lastLen;
         }
         maxIndexCount = startMaxIndex;
         ModelSet set = (ModelSet)((ModelPartAccess)(Object)model.root()).aeterna$modelSet();
         int r;
         if (!walked) {
            sinkAborts++;
            r = abortReason == BUILD_OK ? R_MESH_FAIL : abortReason;
            if (r == R_CUSTOM_CUBE && set != null) {
               set.denyReason = R_CUSTOM_CUBE;
            }
         } else {
            r = R_SHADOW_MISMATCH;
            if (set != null) {
               set.denyReason = R_SHADOW_DENIED;
            }
         }
         fallback(r, model, rt);
         return true;
      }
      for (int i = startRec; i < recordCount; i++) {
         verticesAvoided += RECORDS[i].mesh.vertexCount;
      }
      records += recordCount - startRec;
      count(R_INSTANCED, model);
      return false;
   }

   private static void fallback(int reason, Model<?> model, RenderType rt) {
      count(reason, model);
      if (reason != R_OFF_THREAD && (typeInfo(rt) & TYPE_EQUAL_DEPTH) != 0) {
         equalDepthVanilla++;
      }
      noteVanillaWrite(rt);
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
      slot.format = rt.format();
      holder.aeterna$setModelSlot(slot);
      SLOTS.add(slot);
      return slot;
   }

   /**
    * Old order only: a submit is about to be compiled by vanilla into its draw slot. In an order-sensitive slot the slot's records
    * would draw before every vanilla vertex, so they are written into the slot's buffer the vanilla way first and the slot becomes
    * vanilla-owned for the frame. With exact order this is a no-op: the slot's vanilla vertex count at each run is the order.
    */
   public static void noteVanillaWrite(RenderType rt) {
      StagedVertexBufferAccessor sa = staged;
      if (exactOrder || !preparing || sa == null || !RenderSystem.isOnRenderThread()) {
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
      if (slot.runCount > 0) {
         flushToVanilla(slot, builder);
      }
   }

   /** Old order only: before VertexReplay replays a submit's cached vertices into an order-sensitive slot holding records. */
   public static void beforeReplay(Object renderer, RenderType rt) {
      if (exactOrder || !preparing || !orderMatters(rt.hasBlending(), rt.forceSolidModelPhase(), frameUseOit) || !RenderSystem.isOnRenderThread()) {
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
      if (o instanceof Slot slot && slot.frame == frameId && !slot.vanillaOwned && slot.runCount > 0) {
         slot.vanillaOwned = true;
         flushToVanilla(slot, builder);
      }
   }

   static void flushToVanilla(Slot slot, BufferBuilder builder) {
      int n = 0;
      for (int k = 0; k < slot.runCount; k++) {
         for (int i = slot.runFirst[k], end = i + slot.runLen[k]; i < end; i++) {
            compileRecord(RECORDS[i], builder);
            verticesAvoided -= RECORDS[i].mesh.vertexCount;
            n++;
         }
      }
      flushedRecords += n;
      flushedSlots++;
      slot.runCount = 0;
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
      if (deviceReason != BUILD_OK) {
         return R_DEVICE;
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
         // P01 step 1: why this sorted draw's order could matter (measurement only)
         TranslucentOrderStats.sorted(rt);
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

   /** Receives each part ModelPart.render would compile, with the exact Pose it would compile it with; false aborts the walk. */
   public interface PartSink {
      boolean part(ModelPart part, List<ModelPart.Cube> cubes, PoseStack.Pose pose);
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
   private static int sinkVanilla;
   // why the last walk aborted (BUILD_OK = not aborted)
   static int abortReason = BUILD_OK;

   // Validates every drawn part in the same walk that records it: a part with no drawable mesh (added after the model was built,
   // evicted, failed) is resolved now; if that fails the walk aborts and the whole submit rolls back to vanilla.
   private static final PartSink RECORD_SINK = (part, cubes, pose) -> {
      PartMeshes pm = (PartMeshes)((ModelPartAccess)(Object)part).aeterna$partMeshes();
      Mesh mesh = pm == null ? null : pm.get(sinkFormat);
      if (mesh == null || mesh.retired) {
         int r = resolve(part, sinkFormat, false);
         if (r != BUILD_OK) {
            abortReason = r;
            return false;
         }
         mesh = ((PartMeshes)((ModelPartAccess)(Object)part).aeterna$partMeshes()).get(sinkFormat);
         if (mesh == null) {
            abortReason = R_MESH_FAIL;
            return false;
         }
      } else if (pm.denyReason != BUILD_OK) {
         abortReason = pm.denyReason;
         return false;
      }
      if (!mesh.drawable()) {
         abortReason = R_MESH_PENDING;
         return false;
      }
      if (mesh.vertexCount == 0) {
         return true;
      }
      touch(mesh);
      Record r = obtainRecord();
      r.mesh = mesh;
      r.cubes = cubes;
      r.pose.set(pose);
      r.light = sinkLight;
      r.overlay = sinkOverlay;
      r.color = sinkColor;
      int inst = INSTANCES.add(pose.pose(), pose.normal(), r.normalize(), sinkLight, sinkOverlay, sinkColor);
      sinkSlot.addRecord(mesh, inst, sinkVanilla);
      maxIndexCount = Math.max(maxIndexCount, mesh.indexCount);
      return true;
   };

   /**
    * = ModelPart.render: visible, empty, push, translateAndRotate, compile unless skipDraw, children, pop. Returns false (pose stack
    * balanced) when the sink refused a part or a part is a mod's ModelPart subclass (its render may differ: abortReason customCube).
    */
   public static boolean walk(ModelPart part, PoseStack poseStack, PartTree tree, PartSink sink) {
      if (part.getClass() != ModelPart.class) {
         abortReason = R_CUSTOM_CUBE;
         return false;
      }
      if (!part.visible) {
         return true;
      }
      List<ModelPart.Cube> cubes = tree.cubes(part);
      ModelPart[] kids = tree.children(part);
      if (cubes.isEmpty() && kids.length == 0) {
         return true;
      }
      poseStack.pushPose();
      part.translateAndRotate(poseStack);
      boolean ok = part.skipDraw || cubes.isEmpty() || sink.part(part, cubes, poseStack.last());
      for (int i = 0; ok && i < kids.length; i++) {
         ok = walk(kids[i], poseStack, tree, sink);
      }
      poseStack.popPose();
      return ok;
   }

   // ---------------------------------------------------------------- execute (RenderTypeFeatureRenderer.executeGroup, per vanilla draw slot)

   private static StagedVertexBuffer.Draw emptyDraw() {
      StagedVertexBuffer.Draw d = emptyDraw;
      if (d == null) {
         d = StagedDrawInvoker.aeterna$create(com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION, PrimitiveTopology.QUADS, null);
         emptyDraw = d;
      }
      return d;
   }

   /**
    * Draws the slot's instanced runs where vanilla draws the slot. Returns the draw vanilla should execute next: {@code draw} itself
    * (its whole vertex range follows the runs, which is exactly the submission order when every run came before any vanilla vertex),
    * or an empty draw when vanilla's vertices were interleaved with runs and the engine drew both, range by range, in order.
    */
   public static StagedVertexBuffer.Draw executeSlot(StagedVertexBuffer.Draw draw, @Nullable OitStage stage, RenderPass pass, PreparedRenderType prepared) {
      Object o = ((ModelSlotHolder)draw).aeterna$modelSlot();
      if (!(o instanceof Slot slot) || slot.frame != frameId || slot.runCount == 0) {
         return draw;
      }
      if (!framePrepared || (!fallbackFrame && frameInstances == null)) {
         lostSlots++;
         return draw;
      }
      long t0 = System.nanoTime();
      RenderPipeline source = stage == null ? prepared.pipeline() : (prepared.oitPipelineSet() == null ? null : prepared.oitPipelineSet().getPipeline(stage));
      // tripwire: the prepare-time order decision must match the pass this slot actually executes in
      boolean blended = source != null && hasBlending(source);
      if (slot.ordered != (blended && stage == null) && orderMispredicts++ < 16) {
         Aeterna.LOG.warn("[EntityModel][OrderMispredict] type={} ordered={} blended={} stage={}", prepared.name(), slot.ordered, blended, stage);
      }
      boolean split = false;
      for (int k = 0; k < slot.runCount; k++) {
         if (slot.runVanilla[k] > 0) {
            split = true;
            break;
         }
      }
      // everything this slot needs is resolved before anything is drawn (never half a slot)
      CompiledRenderPipeline vanillaPipe = split || fallbackFrame ? RenderSystem.getCompiledPipelineNullable(source) : null;
      CompiledRenderPipeline twinPipe = fallbackFrame ? null : RetainedPipelines.compiledTwin(source);
      StagedVertexBuffer sb = stagedBuffer;
      StagedVertexBuffer.ExecuteInfo vanillaInfo = split && sb != null ? sb.getExecuteInfo(draw) : null;
      StagedVertexBuffer.ExecuteInfo fbInfo = fallbackFrame && sb != null && slot.fallbackDraw != null ? sb.getExecuteInfo(slot.fallbackDraw) : null;
      Mesh first = slot.runMesh[0];
      GpuBuffer arena = fallbackFrame || first.arena == null ? null : first.arena.buffer();
      if ((split || fallbackFrame) && vanillaPipe == null || split && vanillaInfo == null && ((ModelSlotHolder)draw).aeterna$vertexCount() > 0
         || fallbackFrame && fbInfo == null || !fallbackFrame && (twinPipe == null || arena == null)) {
         missingPipelineAtDraw++;
         return draw;
      }
      if (split) {
         interleavedSlots++;
      }
      int vanillaTotal = ((ModelSlotHolder)draw).aeterna$vertexCount();
      int bound = 0; // 0 none, 1 vanilla state on the slot's vertices, 2 twin state, 3 vanilla state on the fallback vertices
      int v = 0;
      int k = 0;
      while (k < slot.runCount) {
         int before = slot.runVanilla[k];
         if (before > v) {
            if (bound != 1) {
               bindVanilla(pass, vanillaPipe, prepared, vanillaInfo);
               bound = 1;
            }
            drawVanillaRange(pass, vanillaInfo, v, before);
            v = before;
         }
         int end = k + 1;
         while (end < slot.runCount && slot.runVanilla[end] == before) {
            end++;
         }
         if (fallbackFrame) {
            if (bound != 3) {
               bindVanilla(pass, vanillaPipe, prepared, fbInfo);
               bound = 3;
            }
            drawVanillaRange(pass, fbInfo, slot.runFallbackVertex[k], end < slot.runCount ? slot.runFallbackVertex[end] : slot.fallbackEnd);
         } else {
            if (bound != 2) {
               bindTwin(pass, twinPipe, prepared, arena);
               bound = 2;
            }
            drawRuns(pass, slot, k, end);
         }
         k = end;
      }
      executeNs += System.nanoTime() - t0;
      if (!split) {
         return draw;
      }
      if (v < vanillaTotal) {
         if (bound != 1) {
            bindVanilla(pass, vanillaPipe, prepared, vanillaInfo);
         }
         drawVanillaRange(pass, vanillaInfo, v, vanillaTotal);
      }
      return emptyDraw();
   }

   private static void bindState(RenderPass pass, CompiledRenderPipeline pipeline, PreparedRenderType prepared) {
      pass.setPipeline(pipeline);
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
   }

   // = PreparedRenderType.draw's state for vanilla's vertices (or the fallback's)
   private static void bindVanilla(RenderPass pass, CompiledRenderPipeline pipeline, PreparedRenderType prepared, StagedVertexBuffer.ExecuteInfo info) {
      bindState(pass, pipeline, prepared);
      pass.setVertexBuffer(0, info.vertexBuffer().slice());
      pass.setIndexBuffer(info.indexBuffer(), info.indexType());
   }

   // vertices [from, to) of a sequential-index (unsorted QUADS) staged draw
   private static void drawVanillaRange(RenderPass pass, StagedVertexBuffer.ExecuteInfo info, int from, int to) {
      if (to <= from) {
         return;
      }
      pass.drawIndexed(PrimitiveTopology.QUADS.indexCount(to - from), 1, info.firstIndex() + PrimitiveTopology.QUADS.indexCount(from), info.baseVertex(), 0);
      vanillaRangeDraws++;
   }

   private static void bindTwin(RenderPass pass, CompiledRenderPipeline pipeline, PreparedRenderType prepared, GpuBuffer arena) {
      bindState(pass, pipeline, prepared);
      pass.setVertexBuffer(0, arena.slice());
      pass.setVertexBuffer(1, frameInstances);
      AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      pass.setIndexBuffer(seq.getBuffer(maxIndexCount), seq.type());
   }

   private static void drawRuns(RenderPass pass, Slot slot, int from, int to) {
      for (int k = from; k < to; k++) {
         runInstances += slot.runLen[k];
         if (slot.runLen[k] > 1) {
            instancedDraws++;
         }
         if (slot.ordered) {
            orderedRuns++;
         }
      }
      if (mdiFrame && frameCommands != null) {
         int cmd = slot.cmdFirst + from;
         int left = to - from;
         while (left > 0) {
            int n = Math.min(left, deviceMaxIndirect);
            pass.drawIndexedIndirect(frameCommands.slice((long)cmd * RetainedCommandStream.CMD_BYTES, (long)n * RetainedCommandStream.CMD_BYTES), n);
            indirectCalls++;
            indirectCommands += n;
            cmd += n;
            left -= n;
         }
      } else {
         for (int k = from; k < to; k++) {
            Mesh mesh = slot.runMesh[k];
            pass.drawIndexed(mesh.indexCount, slot.runLen[k], 0, mesh.firstVertex, slot.runFirst[k]);
            drawCalls++;
         }
      }
   }

   // indexed: the list is a fastutil unmodifiable ReferenceArrayList, whose for-each allocated two iterators per executed slot
   // (1210-154018 JFR renderAllocSites: ReferenceArrayList$1 via ReferenceLists$UnmodifiableList.listIterator)
   private static boolean hasBlending(RenderPipeline pipeline) {
      java.util.List<com.mojang.renderpearl.api.pipeline.ColorTargetState> targets = pipeline.getColorTargetStates();
      for (int i = 0, n = targets.size(); i < n; i++) {
         com.mojang.renderpearl.api.pipeline.ColorTargetState cts = targets.get(i);
         if (cts != null && cts.blendFunction().isPresent()) {
            return true;
         }
      }
      return false;
   }

   // ---------------------------------------------------------------- CPU emulation of the twin vertex shader + shadow verify

   /**
    * What the twin shader feeds the pack's main() for this part mesh + instance, as the vertex bytes the cube writer would bake:
    * position in JOML's order (= the shader's precise expression), normal through the normal matrix (normalized like
    * PoseStack.Pose.transformNormal when untrusted) and quantized like BufferBuilder, white x tint, instance light / overlay.
    */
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

   private static boolean shadowMatches(Model<?> model, PoseStack poseStack, int light, int overlay, int color, VertexFormat format, int startRec) {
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
            Aeterna.LOG.warn("[EntityModel][ShadowMismatch] model={} format={} vertices vanilla={} retained={} light={} overlay={} color={} -> model instance denied",
               model.getClass().getName(), format, bakedCount, expect.length / Math.max(1, format.getVertexSize()), light, overlay, Integer.toHexString(color));
         }
      }
      return ok;
   }

   // ---------------------------------------------------------------- reporting

   public static String arenaSummary() {
      StringBuilder sb = new StringBuilder();
      for (ModelMeshArena a : ARENAS.values()) {
         if (sb.length() > 0) {
            sb.append(" | ");
         }
         sb.append(String.format(Locale.ROOT, "%s %d meshes %d/%dk verts %d holes %d fencedFrees %d grows%s",
            a.format.toString().replace("VertexFormat", ""), a.memberCount(), a.usedVertices() / 1000, a.capacityVertices() / 1000, a.freeRanges(),
            a.fencedFreesWaiting(), a.grows, a.failed ? " UPLOAD-FAILED" : ""));
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }

   public static String arenaJson() {
      StringBuilder sb = new StringBuilder("[");
      for (ModelMeshArena a : ARENAS.values()) {
         if (sb.length() > 1) {
            sb.append(", ");
         }
         sb.append(String.format(Locale.ROOT,
            "{\"format\": \"%s\", \"meshes\": %d, \"pending\": %d, \"usedVertices\": %d, \"capacityVertices\": %d, \"freeRanges\": %d, \"fencedFreesWaiting\": %d, "
               + "\"grows\": %d, \"uploads\": %d, \"uploadBytes\": %d, \"uploadFailures\": %d, \"deferredFrees\": %d, \"fencedFreesApplied\": %d, \"failed\": %b}",
            a.format.toString().replace("\"", "'"), a.memberCount(), a.pendingCount(), a.usedVertices(), a.capacityVertices(), a.freeRanges(), a.fencedFreesWaiting(),
            a.grows, a.uploads, a.uploadBytes, a.uploadFailures, a.deferredFrees, a.fencedFreesApplied, a.failed));
      }
      return sb.append(']').toString();
   }

   public static boolean capPressureNow() {
      return capPressure;
   }

   public static boolean mdiActive() {
      return multiDrawIndirect && deviceMdi;
   }

   /** Draw calls the instanced runs recorded, on either path: per-run drawIndexed (drawCalls) or multi-draw indirect (indirectCalls). */
   public static long apiDrawCalls() {
      return drawCalls + indirectCalls;
   }

   public static String summary() {
      return String.format(Locale.ROOT,
         "meshes %d (%d pinned %d late) %dKB built %d evict %d | records %d (last %d slots %d) | calls %d mdi %d/%d inst %d merged %d ordered %d | shadow %d/%d",
         DEDUPE.size(), pinnedMeshes, lateMeshes, meshBytesLive / 1024, meshBuilds, meshEvictions, records, lastFrameRecords, lastFrameSlots, drawCalls,
         indirectCalls, indirectCommands, runInstances, instancedDraws, orderedRuns, shadowMismatches, shadowChecks);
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
