package io.github.aeterna.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import io.github.aeterna.Aeterna;
import io.github.aeterna.SubmitProfile;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.GpuTextures;
import io.github.aeterna.gpu.GpuVertexSlabPool;
import io.github.aeterna.gpu.RenderTypePrepareAccess;
import io.github.aeterna.gpu.RetainedItemEngine;
import io.github.aeterna.mixin.PoseStackPoseAccessor;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Animated (glinted) GUI atlas cells, redrawn every frame like vanilla but without re-running the feature pipeline. 26.3 glint is
 * single-pass (item.fsh GLINT: same vertices, UV0 x the type's TextureMat), so a cell's vertices only change with its submit.
 * Vanilla's item submit still runs every frame (every hook on the submit side holds) into {@link Capture}; when it holds only
 * solid, uniform-type item quads with STANDARD foil, the bytes vanilla's ItemFeatureRenderer would write (same putBakedQuad, same
 * inputs) are kept on the GPU per cell and drawn in the batch pass the way PreparedRenderType.draw draws them, with this frame's
 * DynamicTransforms. Other item submits go on to the batch storage unchanged; anything but item submits is drawn by vanilla
 * (unbatched drawToSlot); another mod's mixin on a skipped stage turns the replay off.
 */
public final class GuiGlintReplay {
   private static final String SUBMIT_ITEM = "submitItem(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;III[I"
      + "Lnet/minecraft/client/resources/model/geometry/ItemQuads;Lnet/minecraft/client/renderer/item/ItemStackRenderState$FoilType;)V";
   // the stages a replayed cell skips (submit records, feature prepare/execute, staged upload, prepared draw)
   static final Map<String, Set<String>> SKIPPED = Map.of(
      "net/minecraft/client/renderer/SubmitNodeStorage", Set.of(SUBMIT_ITEM),
      "net/minecraft/client/renderer/SubmitNodeCollection", Set.of(SUBMIT_ITEM),
      "net/minecraft/client/renderer/feature/ItemFeatureRenderer", Set.of("buildGroup", "prepareSubmit", "prepareMainSubmit", "getLayerColorSafe"),
      "net/minecraft/client/renderer/feature/RenderTypeFeatureRenderer", Set.of("getVertexBuilder", "prepareGroup", "executeGroup"),
      "net/minecraft/client/renderer/feature/RenderTypeFeatureRenderer$Group", Set.of("getVertexBuilder", "getOrAddDraw"),
      "net/minecraft/client/renderer/feature/FeatureRenderDispatcher", Set.of("prepareFrame", "prepareFrameWithContext", "renderAllFeatures"),
      "net/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame", Set.of("begin", "executeSolid", "executePhase"),
      "net/minecraft/client/renderer/rendertype/RenderType", Set.of("prepare"),
      "net/minecraft/client/renderer/rendertype/PreparedRenderType", Set.of("draw", "drawFromBuffer", "drawFromBufferOit"),
      "net/minecraft/client/renderer/StagedVertexBuffer", Set.of("appendDraw", "getVertexBuilder", "finishLastVertexBuilder", "upload",
         "uploadDrawsToBuffers", "getExecuteInfo", "requestIndexCount")
   );
   // MixinItemVertexBuilderReuse: returns the builder vanilla's getVertexBuilder returns for the same submit and type.
   // MixinEmptyFeaturePhaseFrame: skips executing phases that have no groups.
   static final Set<String> ALLOWED = Set.of(
      "org.polyfrost.polydium.mixin.client.perf.MixinItemVertexBuilderReuse",
      "org.polyfrost.polydium.mixin.client.perf.MixinEmptyFeaturePhaseFrame"
   );
   private static final String LABEL = "AeternaGuiGlint";

   private static @Nullable Boolean gate;
   private static String gateState = "unchecked";
   private static @Nullable ByteBufferBuilder buildBuffer;
   private static final QuadInstance BUILD_INSTANCE = new QuadInstance();

   public final Capture capture = new Capture();
   private final int cellsPerRow;
   private final Cell[] cells;
   @SuppressWarnings("unchecked")
   private final ArrayList<Cell>[] queue = new ArrayList[] {new ArrayList<Cell>(), new ArrayList<Cell>()};
   private int maxIndexCount;

   public GuiGlintReplay(int textureSize, int slotTextureSize) {
      this.cellsPerRow = Math.max(1, textureSize / Math.max(1, slotTextureSize));
      this.cells = new Cell[this.cellsPerRow * this.cellsPerRow];
   }

   /** No other mod's mixin on a stage a replayed cell skips; worked out once, logged. */
   public static boolean gateOpen() {
      Boolean g = gate;
      if (g == null) {
         String blocker = null;
         try {
            for (Map.Entry<String, Set<String>> e : SKIPPED.entrySet()) {
               String m = SubmitProfile.foreignMixin(e.getKey(), e.getValue(), ALLOWED);
               if (m != null) {
                  blocker = m + " on " + e.getKey();
                  break;
               }
            }
         } catch (Throwable t) {
            blocker = t.toString();
         }
         g = blocker == null;
         gate = g;
         gateState = g ? "open" : "closed: " + blocker;
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[GUI][GLINT_REPLAY] gate {}", gateState);
         }
      }
      return g;
   }

   public static String gateState() {
      return gateState;
   }

   // ---------------------------------------------------------------- per drawToSlot

   /** The collector for the item's submit. */
   public Capture begin() {
      this.capture.reset();
      return this.capture;
   }

   public static final int REPLAYED = 0;
   // the recorded item submits went to the batch storage, as they would have without the capture
   public static final int DEFERRED = 1;
   // the capture holds other submits too: prepare and draw it the vanilla way
   public static final int VANILLA = 2;

   /** After the submit: queue the cell for replay in {@code group}'s pass, or hand the submits on. */
   public int end(int x, int y, int group, SubmitNodeCollector batch) {
      Capture c = this.capture;
      if (c.passThrough || !c.storageEmpty()) {
         c.forwardRecorded();
         GuiWaveStats.inc(GuiWaveStats.ATLAS_GLINT_FALLBACK);
         return VANILLA;
      }
      RenderType type = uniformType(c.recs, c.count);
      int index = x + y * this.cellsPerRow;
      Cell cell = null;
      if (type != null && index >= 0 && index < this.cells.length) {
         cell = this.cells[index];
         if (cell == null) {
            cell = new Cell();
            this.cells[index] = cell;
         }
         if (!cell.matches(c, type)) {
            if (cell.rebuild(c, type)) {
               GuiWaveStats.inc(GuiWaveStats.ATLAS_GLINT_BUILT);
            } else {
               cell = null;
            }
         }
      }
      if (cell == null) {
         c.forwardTo(batch);
         GuiWaveStats.inc(GuiWaveStats.ATLAS_GLINT_FALLBACK);
         return DEFERRED;
      }
      c.count = 0;
      this.queue[group].add(cell);
      this.maxIndexCount = Math.max(this.maxIndexCount, cell.indexCount);
      GuiWaveStats.inc(GuiWaveStats.ATLAS_GLINT_REPLAYED);
      return REPLAYED;
   }

   /**
    * The one render type every quad is drawn with (vanilla's ItemFeatureRenderer.prepareMainSubmit choice), or null when the
    * submits are not a glint replay: no STANDARD foil, SPECIAL foil (pose-dependent decal), outline, translucent quads (sorted
    * phase), mixed types, non-quad topology or upload sorting.
    */
   static @Nullable RenderType uniformType(List<Rec> recs, int count) {
      RenderType type = null;
      boolean standard = false;
      for (int i = 0; i < count; i++) {
         Rec r = recs.get(i);
         if (r.outline != 0 || r.foil == FoilType.SPECIAL || !r.quads.translucent().isEmpty()) {
            return null;
         }
         standard |= r.foil == FoilType.STANDARD;
         List<BakedQuad> solid = r.quads.solid();
         for (int q = 0, n = solid.size(); q < n; q++) {
            BakedQuad.MaterialInfo m = solid.get(q).materialInfo();
            RenderType t = r.foil == FoilType.STANDARD ? m.itemGlintRenderType() : m.itemRenderType();
            if (type == null) {
               type = t;
            } else if (t != type) {
               return null;
            }
         }
      }
      if (!standard || type == null || type.primitiveTopology() != PrimitiveTopology.QUADS || type.sortOnUpload()) {
         return null;
      }
      return type;
   }

   // ---------------------------------------------------------------- batch flush

   public int queued(int group) {
      return this.queue[group].size();
   }

   /** Before the group's pass opens: textures, this frame's transforms (glint TextureMat), index storage. */
   public void prepare(int group) {
      ArrayList<Cell> q = this.queue[group];
      if (q.isEmpty()) {
         return;
      }
      Matrix4f modelView = RenderSystem.getModelViewMatrixCopy();
      RenderType last = null;
      GpuBufferSlice transforms = null;
      for (int i = 0, n = q.size(); i < n; i++) {
         Cell cell = q.get(i);
         if (cell.type != last) {
            last = cell.type;
            GpuTextures.resolve(cell.access);
            transforms = cell.access.aeterna$writeDynamicTransforms(modelView);
         }
         cell.transforms = transforms;
      }
      RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      seq.requestIndexCount(this.maxIndexCount);
      seq.resizeToRequestedIndexCount();
   }

   // = PreparedRenderType.draw for each cell; the render-type scissor is off here (only cells that fit theirs are batched)
   public void draw(RenderPass pass, int group) {
      ArrayList<Cell> q = this.queue[group];
      RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      for (int i = 0, n = q.size(); i < n; i++) {
         Cell cell = q.get(i);
         pass.setPipeline(RenderSystem.getCompiledPipeline(cell.type.pipeline()));
         RenderSystem.bindDefaultUniforms(pass);
         pass.setUniform("DynamicTransforms", cell.transforms);
         pass.setVertexBuffer(0, cell.slice);
         if (!cell.access.aeterna$bindTextures(pass, GpuTextures.frame())) {
            GpuTextures.missed++;
            continue;
         }
         pass.setIndexBuffer(seq.getBuffer(cell.indexCount), seq.type());
         pass.drawIndexed(cell.indexCount, 1, 0, 0, 0);
      }
   }

   public void clearQueue() {
      this.queue[0].clear();
      this.queue[1].clear();
      this.maxIndexCount = 0;
   }

   public void close() {
      clearQueue();
      for (int i = 0; i < this.cells.length; i++) {
         if (this.cells[i] != null) {
            this.cells[i].release();
            this.cells[i] = null;
         }
      }
   }

   // ---------------------------------------------------------------- capture

   /** One submitItem call, as vanilla's SubmitNodeCollection would turn it into an ItemFeatureRenderer.Submit. */
   static final class Rec {
      final PoseStack.Pose pose = new PoseStack.Pose();
      @Nullable ItemDisplayContext context;
      int light;
      int overlay;
      int outline;
      int[] tints = new int[0];
      ItemQuads quads = ItemQuads.EMPTY;
      FoilType foil = FoilType.NONE;

      void set(PoseStack.Pose pose, @Nullable ItemDisplayContext context, int light, int overlay, int outline, int[] tints, ItemQuads quads, FoilType foil) {
         this.pose.set(pose);
         this.context = context;
         this.light = light;
         this.overlay = overlay;
         this.outline = outline;
         this.tints = tints;
         this.quads = quads;
         this.foil = foil;
      }

      void copyFrom(Rec o) {
         set(o.pose, o.context, o.light, o.overlay, o.outline, o.tints.clone(), o.quads, o.foil);
      }

      // every input of the bytes vanilla writes for it: pose (incl. normal handling), light, overlay, colours, quads
      boolean sameAs(Rec o) {
         return this.foil == o.foil
            && this.light == o.light
            && this.overlay == o.overlay
            && this.outline == o.outline
            && this.context == o.context
            && sameQuads(this.quads, o.quads)
            && Arrays.equals(this.tints, o.tints)
            && this.pose.pose().equals(o.pose.pose())
            && this.pose.normal().equals(o.pose.normal())
            && trusted(this.pose) == trusted(o.pose);
      }

      private static boolean trusted(PoseStack.Pose p) {
         return ((PoseStackPoseAccessor)(Object)p).aeterna$trustedNormals();
      }
   }

   static boolean sameQuads(ItemQuads a, ItemQuads b) {
      if (a == b) {
         return true;
      }
      if (!a.translucent().isEmpty() || !b.translucent().isEmpty()) {
         return false;
      }
      List<BakedQuad> x = a.solid();
      List<BakedQuad> y = b.solid();
      if (x.size() != y.size()) {
         return false;
      }
      for (int i = 0, n = x.size(); i < n; i++) {
         if (x.get(i) != y.get(i)) {
            return false;
         }
      }
      return true;
   }

   /**
    * The collector a captured cell's item submit goes to. Item submits are recorded instead of stored; the first submit of anything
    * else (every SubmitNodeStorage path goes through order) stores the recorded ones first and everything from then on, so the
    * storage holds what vanilla's would, in vanilla's order, for the vanilla draw.
    */
   public static final class Capture extends SubmitNodeStorage {
      final ArrayList<Rec> recs = new ArrayList<>(4);
      int count;
      boolean passThrough;
      private final PoseStack scratch = new PoseStack();

      void reset() {
         this.count = 0;
         this.passThrough = false;
      }

      // a prepare drains phases but keeps their collection until the next drain finds it empty
      public boolean storageEmpty() {
         for (SubmitNodeCollection c : this.getSubmitsPerOrder().values()) {
            for (FeatureRenderPhase<?> p : c.allPhases()) {
               if (!p.isEmpty()) {
                  return false;
               }
            }
         }
         return this.seeThrough().isEmpty();
      }

      @Override
      public void submitItem(
         PoseStack poseStack, ItemDisplayContext context, int light, int overlay, int outline, int[] tints, ItemQuads quads, FoilType foil
      ) {
         if (this.passThrough) {
            super.submitItem(poseStack, context, light, overlay, outline, tints, quads, foil);
            return;
         }
         if (this.count == this.recs.size()) {
            this.recs.add(new Rec());
         }
         this.recs.get(this.count++).set(poseStack.last(), context, light, overlay, outline, tints, quads, foil);
      }

      @Override
      public SubmitNodeCollection order(int order) {
         forwardRecorded();
         return super.order(order);
      }

      void forwardRecorded() {
         if (this.passThrough) {
            return;
         }
         this.passThrough = true;
         for (int i = 0; i < this.count; i++) {
            Rec r = this.recs.get(i);
            this.scratch.last().set(r.pose);
            super.submitItem(this.scratch, r.context, r.light, r.overlay, r.outline, r.tints, r.quads, r.foil);
         }
         this.count = 0;
      }

      void forwardTo(SubmitNodeCollector target) {
         for (int i = 0; i < this.count; i++) {
            Rec r = this.recs.get(i);
            this.scratch.last().set(r.pose);
            target.submitItem(this.scratch, r.context, r.light, r.overlay, r.outline, r.tints, r.quads, r.foil);
         }
         this.count = 0;
      }
   }

   // ---------------------------------------------------------------- cell

   private static final class Cell {
      final ArrayList<Rec> recs = new ArrayList<>(2);
      int count;
      @Nullable RenderType type;
      RenderTypePrepareAccess access;
      GpuVertexSlabPool.@Nullable Allocation alloc;
      GpuBufferSlice slice;
      int indexCount;
      @Nullable GpuBufferSlice transforms;

      boolean matches(Capture c, RenderType t) {
         if (this.alloc == null || this.alloc.isClosed() || this.type != t || this.count != c.count) {
            return false;
         }
         for (int i = 0; i < this.count; i++) {
            if (!this.recs.get(i).sameAs(c.recs.get(i))) {
               return false;
            }
         }
         return true;
      }

      // the bytes ItemFeatureRenderer.prepareMainSubmit writes for these submits into a draw of type t
      boolean rebuild(Capture c, RenderType t) {
         release();
         if (buildBuffer == null) {
            buildBuffer = new ByteBufferBuilder(8192);
         }
         BufferBuilder builder = new BufferBuilder(buildBuffer, PrimitiveTopology.QUADS, t.format());
         QuadInstance qi = BUILD_INSTANCE;
         for (int i = 0; i < c.count; i++) {
            Rec r = c.recs.get(i);
            qi.setLightCoords(r.light);
            qi.setOverlayCoords(r.overlay);
            List<BakedQuad> solid = r.quads.solid();
            for (int q = 0, n = solid.size(); q < n; q++) {
               BakedQuad quad = solid.get(q);
               qi.setColor(RetainedItemEngine.layerColor(r.tints, quad.materialInfo()));
               builder.putBakedQuad(r.pose, quad, qi);
            }
         }
         MeshData md = builder.build();
         if (md == null) {
            return false;
         }
         byte[] bytes;
         int vertices;
         try {
            vertices = md.drawState().vertexCount();
            ByteBuffer vb = md.vertexBuffer();
            bytes = new byte[vb.remaining()];
            vb.get(vb.position(), bytes);
         } finally {
            md.close();
         }
         try {
            GpuVertexSlabPool.Allocation a = GpuVertexSlabPool.allocate(LABEL, bytes.length);
            GpuRetainedPool.uploadSegments(a.buffer, a.byteOffset, List.of(bytes));
            this.alloc = a;
         } catch (Throwable e) {
            Aeterna.LOG.error("[GUI][GLINT_REPLAY] upload failed bytes={} error={}", bytes.length, e.toString());
            return false;
         }
         this.slice = this.alloc.slice(0, bytes.length);
         this.indexCount = PrimitiveTopology.QUADS.indexCount(vertices);
         this.type = t;
         this.access = (RenderTypePrepareAccess)(Object)t;
         while (this.recs.size() < c.count) {
            this.recs.add(new Rec());
         }
         for (int i = 0; i < c.count; i++) {
            this.recs.get(i).copyFrom(c.recs.get(i));
         }
         this.count = c.count;
         return true;
      }

      void release() {
         if (this.alloc != null) {
            this.alloc.release();
            this.alloc = null;
         }
         this.type = null;
         this.count = 0;
      }
   }
}
