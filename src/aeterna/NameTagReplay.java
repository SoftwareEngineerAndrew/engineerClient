package io.github.aeterna;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.mixin.BufferBuilderAccessor;
import io.github.aeterna.mixin.RenderTypeFeatureRendererInvoker;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.gui.Font.GlyphVisitor;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.joml.Matrix3f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

public final class NameTagReplay {
   public static long replayed;
   public static long built;
   public static final boolean IFAST_LOADED = FabricLoader.getInstance().isModLoaded("immediatelyfast");
   private static final ArrayList<NameTagReplay.Part> CAPTURE_BUFFER = new ArrayList<>(8);
   private static final Matrix3f SCRATCH_DELTA = new Matrix3f();
   private static @Nullable ArrayList<NameTagReplay.Part> capturing;
   private static NameTagReplay.@Nullable Entry capturingEntry;
   private static boolean capturingDeterministic;
   private static float captureX;
   private static float captureY;
   private static float captureZ;
   private static boolean failed;
   private static @Nullable RenderType pendingType;
   private static @Nullable BufferBuilder pendingBuilder;
   private static int pendingStart;
   private static @Nullable Object lastReplayRenderer;
   private static @Nullable GlyphVisitor lastReplayGlyph;
   private static final int CONSUMER_CACHE_SIZE = 4;
   private static final @Nullable RenderType[] LAST_TYPES = new RenderType[CONSUMER_CACHE_SIZE];
   private static final @Nullable BufferBuilder[] LAST_BUFFERS = new BufferBuilder[CONSUMER_CACHE_SIZE];
   private static int lastCacheCount;
   private static int lastCacheNext;
   private static boolean ifastDirty;
   private static @Nullable GlyphVisitor ifastDirtyGlyph;

   private NameTagReplay() {
   }

   public static boolean isCapturing() {
      return capturing != null;
   }

   public static void noteDirectWrite() {
      lastReplayRenderer = null;
      lastReplayGlyph = null;
      lastCacheCount = 0;
      lastCacheNext = 0;
      Arrays.fill(LAST_TYPES, null);
      Arrays.fill(LAST_BUFFERS, null);
   }

   public static boolean tryVisit(Object renderer, Submit submit, Text text, Font font, GlyphVisitor glyphRenderer) {
      capturing = null;
      capturingEntry = null;
      if (!Aeterna.enabled || (!Aeterna.nameTagLayouts && !Aeterna.nameTagReplay)) {
         clearIfastIfDirty(glyphRenderer);
         return false;
      }

      boolean useLayouts = Aeterna.nameTagLayouts;
      boolean useReplay = Aeterna.nameTagReplay;
      if (!useReplay) {
         clearIfastIfDirty(glyphRenderer);
         TextLayoutCache.Layout layout = TextLayoutCache.layoutFor(text, font, true);
         if (layout != null && layout.text != null) {
            layout.text.visit(glyphRenderer);
            return true;
         }
         return false;
      }

      TextLayoutCache.Layout layout = TextLayoutCache.layoutFor(text, font, useLayouts && text.outlineColor() == 0);
      if (layout == null) {
         clearIfastIfDirty(glyphRenderer);
         return false;
      }

      NameTagReplay.Entry entry = layout.replay;
      Matrix4fc pose = submit.pose();
      int light = submit.lightCoords();
      DisplayMode mode = submit.displayMode();
      if (entry.matchesBase(light, mode)) {
         boolean linearSame = entry.matchesLinear(pose);
         if ((entry.status == VertexReplay.Status.READY || entry.status == VertexReplay.Status.CHECKING) && !StateVerifier.active) {
            if (linearSame) {
               if (entry.status == VertexReplay.Status.READY) {
                  if (tryGpuReplay(entry, pose.m30(), pose.m31(), pose.m32(), null)) {
                     replayed++;
                     return true;
                  }
                  if (replay((RenderTypeFeatureRendererInvoker)renderer, glyphRenderer, entry, null, pose.m30(), pose.m31(), pose.m32())) {
                     replayed++;
                     return true;
                  }
               }
            } else if (entry.hasInverse && computeDelta(SCRATCH_DELTA, entry.invLinear, pose)) {
               if (entry.status == VertexReplay.Status.READY
                  && tryGpuReplay(entry, pose.m30(), pose.m31(), pose.m32(), SCRATCH_DELTA)) {
                  replayed++;
                  return true;
               }
               if (replay((RenderTypeFeatureRendererInvoker)renderer, glyphRenderer, entry, SCRATCH_DELTA, pose.m30(), pose.m31(), pose.m32())) {
                  replayed++;
                  return true;
               }
            }
         }
         if (linearSame) {
            float x = pose.m30();
            float y = pose.m31();
            float z = pose.m32();
            built++;
            clearIfastIfDirty(glyphRenderer);
            if (entry.status == VertexReplay.Status.ANIMATED) {
               if (useLayouts && layout.text != null) {
                  layout.text.visit(glyphRenderer);
                  return true;
               }
               return false;
            }

            CAPTURE_BUFFER.clear();
            capturing = CAPTURE_BUFFER;
            capturingEntry = entry;
            capturingDeterministic = useLayouts && layout.text != null && !StateVerifier.active;
            captureX = x;
            captureY = y;
            captureZ = z;
            failed = false;
            pendingBuilder = null;
            pendingType = null;

            if (useLayouts && layout.text != null) {
               try {
                  layout.text.visit(glyphRenderer);
               } finally {
                  finishVisit();
               }
               return true;
            }
            return false;
         }
      }

      // Capture immediately on reset (frame 1) so camera rotation on frame 2 never locks nametags in SEEN forever.
      entry.reset(pose, light, mode);
      built++;
      clearIfastIfDirty(glyphRenderer);
      CAPTURE_BUFFER.clear();
      capturing = CAPTURE_BUFFER;
      capturingEntry = entry;
      capturingDeterministic = useLayouts && layout.text != null && !StateVerifier.active;
      captureX = pose.m30();
      captureY = pose.m31();
      captureZ = pose.m32();
      failed = false;
      pendingBuilder = null;
      pendingType = null;
      if (useLayouts && layout.text != null) {
         try {
            layout.text.visit(glyphRenderer);
         } finally {
            finishVisit();
         }
         return true;
      }
      return false;
   }

   public static void finishVisit() {
      ArrayList<NameTagReplay.Part> parts = capturing;
      NameTagReplay.Entry entry = capturingEntry;
      boolean deterministic = capturingDeterministic;
      capturing = null;
      capturingEntry = null;
      capturingDeterministic = false;
      pendingBuilder = null;
      pendingType = null;
      if (parts == null || entry == null) {
         return;
      }

      if (failed) {
         entry.status = VertexReplay.Status.ANIMATED;
         entry.parts = null;
         parts.clear();
         return;
      }

      List<NameTagReplay.Part> was = entry.parts;
      float dx = captureX - entry.x;
      float dy = captureY - entry.y;
      float dz = captureZ - entry.z;
      boolean same = was != null && sameParts(was, parts, dx, dy, dz);
      if (entry.status == VertexReplay.Status.READY) {
         StateVerifier.checkVertices(
            "replayed name tag vertices", same, () -> "name tag parts " + (was == null ? "-" : was.size()) + " -> " + parts.size()
         );
      }

      // Non-scrambled TextLayoutCache layouts produce deterministic glyph geometry -> promote SEEN directly to READY
      // on frame 1 with invLinear computed so camera rotation on frame 2 replays immediately instead of missing forever.
      VertexReplay.Status nextStatus = (same || (deterministic && entry.status == VertexReplay.Status.SEEN))
         ? VertexReplay.Status.READY
         : (entry.status == VertexReplay.Status.SEEN ? VertexReplay.Status.CHECKING : VertexReplay.Status.ANIMATED);
      entry.status = nextStatus;
      if (nextStatus == VertexReplay.Status.ANIMATED) {
         entry.parts = null;
         entry.hasInverse = false;
      } else {
         entry.parts = parts.size() == 1 ? List.of(parts.get(0)) : new ArrayList<>(parts);
         entry.x = captureX;
         entry.y = captureY;
         entry.z = captureZ;
         if (nextStatus == VertexReplay.Status.READY || nextStatus == VertexReplay.Status.CHECKING) {
            entry.computeInverse();
            if (nextStatus == VertexReplay.Status.READY && entry.firstReadyNs == 0L) {
               entry.firstReadyNs = TextLayoutCache.frameNowNs();
            }
         } else {
            entry.hasInverse = false;
            entry.firstReadyNs = 0L;
         }
      }
      parts.clear();
   }

   public static void beginWrite(RenderType renderType, VertexConsumer consumer) {
      if (capturing != null) {
         if (consumer instanceof BufferBuilder builder
            && ((BufferBuilderAccessor)builder).aeterna$building()
            && renderType.primitiveTopology() == PrimitiveTopology.QUADS
            && ((BufferBuilderAccessor)builder).aeterna$elementsToFill() == 0) {
            pendingType = renderType;
            pendingBuilder = builder;
            pendingStart = ((BufferBuilderAccessor)builder).aeterna$vertices();
         } else {
            failed = true;
            pendingBuilder = null;
         }
      }
   }

   public static void endWrite() {
      List<NameTagReplay.Part> parts = capturing;
      BufferBuilder builder = pendingBuilder;
      RenderType renderType = pendingType;
      pendingBuilder = null;
      if (parts != null && builder != null && renderType != null) {
         BufferBuilderAccessor buffer = (BufferBuilderAccessor)builder;
         int end = buffer.aeterna$vertices();
         int count = end - pendingStart;
         if (count >= 0 && buffer.aeterna$elementsToFill() == 0) {
            int size = buffer.aeterna$vertexSize();
            NameTagReplay.Part part = parts.isEmpty() ? null : parts.getLast();
            if (part == null
               || part.renderType != renderType
               || part.builder != builder
               || part.end != pendingStart
               || !renderType.canConsolidateConsecutiveGeometry()) {
               part = new NameTagReplay.Part(renderType, buffer.aeterna$format(), builder, pendingStart, size);
               parts.add(part);
            }

            if (count > 0) {
               int offset = part.vertexCount * size;
               int needed = offset + count * size;
               if (needed > part.data.length) {
                  part.data = Arrays.copyOf(part.data, Math.max(needed, part.data.length * 2));
               }

               VertexReplay.copyLast(buffer, count, part.data, offset);
               part.vertexCount += count;
            }

            part.end = end;
         } else {
            failed = true;
         }
      }
   }

   private static boolean sameParts(List<NameTagReplay.Part> a, List<NameTagReplay.Part> b, float dx, float dy, float dz) {
      int n = a.size();
      if (n != b.size()) {
         return false;
      }

      for (int i = 0; i < n; i++) {
         NameTagReplay.Part pa = a.get(i);
         NameTagReplay.Part pb = b.get(i);
         if (pa.renderType != pb.renderType
            || pa.format != pb.format
            || pa.vertexCount != pb.vertexCount
            || !VertexReplay.sameVertices(pa.data, pb.data, pa.format, pa.vertexCount, dx, dy, dz)) {
            return false;
         }
      }

      return true;
   }

   public static boolean computeDelta(Matrix3f dst, Matrix3f invLinear, Matrix4fc pose) {
      dst.set(
         pose.m00(), pose.m01(), pose.m02(),
         pose.m10(), pose.m11(), pose.m12(),
         pose.m20(), pose.m21(), pose.m22()
      );
      dst.mul(invLinear);
      return Float.isFinite(dst.m00) && Float.isFinite(dst.m11) && Float.isFinite(dst.m22);
   }

   private static boolean replay(
      RenderTypeFeatureRendererInvoker renderer,
      GlyphVisitor glyphRenderer,
      NameTagReplay.Entry entry,
      @Nullable Matrix3f delta,
      float targetX,
      float targetY,
      float targetZ
   ) {
      List<NameTagReplay.Part> parts = entry.parts;
      if (parts == null) {
         return false;
      }

      float dx = targetX - entry.x;
      float dy = targetY - entry.y;
      float dz = targetZ - entry.z;
      for (int i = 0, n = parts.size(); i < n; i++) {
         NameTagReplay.Part part = parts.get(i);
         RenderType renderType = part.renderType;
         VertexConsumer consumer = null;
         boolean consolidate = renderType.canConsolidateConsecutiveGeometry();
         if (consolidate) {
            consumer = getCachedConsumer(renderer, glyphRenderer, renderType);
         }
         if (consumer == null) {
            consumer = renderer.aeterna$getVertexBuilder(renderType);
            updateCachedConsumer(renderer, glyphRenderer, renderType, consumer, consolidate);
         }
         if (!(consumer instanceof BufferBuilder builder)
            || !((BufferBuilderAccessor)builder).aeterna$building()
            || ((BufferBuilderAccessor)builder).aeterna$format() != part.format
            || ((BufferBuilderAccessor)builder).aeterna$elementsToFill() != 0) {
            if (i == 0) {
               entry.status = VertexReplay.Status.ANIMATED;
               entry.parts = null;
               entry.hasInverse = false;
               return false;
            }

            Aeterna.LOG.warn("Name tag buffer changed type mid-replay ({}); demoting this nametag to vanilla", consumer.getClass().getName());
            entry.status = VertexReplay.Status.ANIMATED;
            entry.parts = null;
            entry.hasInverse = false;
            return true;
         }

         if (part.vertexCount > 0) {
            if (delta == null) {
               VertexReplay.replay((BufferBuilderAccessor)builder, part.data, part.vertexCount, part.positionOffset, dx, dy, dz);
            } else {
               VertexReplay.replayTransformed(
                  (BufferBuilderAccessor)builder,
                  part.data,
                  part.vertexCount,
                  part.positionOffset,
                  entry.x,
                  entry.y,
                  entry.z,
                  delta,
                  targetX,
                  targetY,
                  targetZ
               );
            }
         }
      }

      return true;
   }

   private static @Nullable VertexConsumer getCachedConsumer(RenderTypeFeatureRendererInvoker renderer, GlyphVisitor glyphRenderer, RenderType renderType) {
      if (lastReplayRenderer == renderer && lastReplayGlyph == glyphRenderer) {
         for (int i = 0; i < lastCacheCount; i++) {
            if (LAST_TYPES[i] == renderType) {
               BufferBuilder builder = LAST_BUFFERS[i];
               if (builder != null && ((BufferBuilderAccessor)builder).aeterna$building()) {
                  return builder;
               }
               return null;
            }
         }
      }
      return null;
   }

   private static void updateCachedConsumer(
      RenderTypeFeatureRendererInvoker renderer, GlyphVisitor glyphRenderer, RenderType renderType, VertexConsumer consumer, boolean consolidate
   ) {
      if (IFAST_LOADED && IfastGlyphCacheSync.AVAILABLE) {
         ifastDirty = true;
         ifastDirtyGlyph = glyphRenderer;
      }

      if (lastReplayRenderer != renderer || lastReplayGlyph != glyphRenderer) {
         lastReplayRenderer = renderer;
         lastReplayGlyph = glyphRenderer;
         lastCacheCount = 0;
         lastCacheNext = 0;
         Arrays.fill(LAST_TYPES, null);
         Arrays.fill(LAST_BUFFERS, null);
      }

      if (consolidate && consumer instanceof BufferBuilder builder) {
         for (int i = 0; i < lastCacheCount; i++) {
            if (LAST_TYPES[i] == renderType) {
               LAST_BUFFERS[i] = builder;
               return;
            }
         }
         int slot = lastCacheCount < CONSUMER_CACHE_SIZE ? lastCacheCount++ : (lastCacheNext++ & (CONSUMER_CACHE_SIZE - 1));
         LAST_TYPES[slot] = renderType;
         LAST_BUFFERS[slot] = builder;
      } else {
         noteDirectWrite();
      }
   }

   private static void clearIfastIfDirty(GlyphVisitor glyphRenderer) {
      if (ifastDirty) {
         ifastDirty = false;
         if (ifastDirtyGlyph == glyphRenderer && IFAST_LOADED && IfastGlyphCacheSync.AVAILABLE) {
            try {
               IfastGlyphCacheSync.SET_TYPE.invokeExact(glyphRenderer, (RenderType)null);
               IfastGlyphCacheSync.SET_CONSUMER.invokeExact(glyphRenderer, (VertexConsumer)null);
            } catch (Throwable t) {
               throw new AssertionError(t);
            }
         }
         ifastDirtyGlyph = null;
      }
   }

   private static final class IfastGlyphCacheSync {
      static final MethodHandle GET_TYPE;
      static final MethodHandle SET_TYPE;
      static final MethodHandle GET_CONSUMER;
      static final MethodHandle SET_CONSUMER;
      static final boolean AVAILABLE;

      static {
         MethodHandle getType = null;
         MethodHandle setType = null;
         MethodHandle getConsumer = null;
         MethodHandle setConsumer = null;
         boolean available = false;
         if (IFAST_LOADED) {
            try {
               Class<?> glyphRendererClass = Class.forName("net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer");
               MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(glyphRendererClass, MethodHandles.lookup());
               VarHandle typeVar = lookup.findVarHandle(glyphRendererClass, "immediatelyFast$lastRenderType", RenderType.class);
               VarHandle consumerVar = lookup.findVarHandle(glyphRendererClass, "immediatelyFast$lastVertexConsumer", VertexConsumer.class);
               getType = typeVar.toMethodHandle(VarHandle.AccessMode.GET).asType(MethodType.methodType(RenderType.class, GlyphVisitor.class));
               setType = typeVar.toMethodHandle(VarHandle.AccessMode.SET).asType(MethodType.methodType(void.class, GlyphVisitor.class, RenderType.class));
               getConsumer = consumerVar.toMethodHandle(VarHandle.AccessMode.GET).asType(MethodType.methodType(VertexConsumer.class, GlyphVisitor.class));
               setConsumer = consumerVar.toMethodHandle(VarHandle.AccessMode.SET).asType(MethodType.methodType(void.class, GlyphVisitor.class, VertexConsumer.class));
               available = true;
               Aeterna.LOG.info("Enabled ImmediatelyFast GlyphRenderer cache sync");
            } catch (Throwable t) {
               Aeterna.LOG.warn("ImmediatelyFast detected but GlyphRenderer cache fields were not found", t);
            }
         }
         GET_TYPE = getType;
         SET_TYPE = setType;
         GET_CONSUMER = getConsumer;
         SET_CONSUMER = setConsumer;
         AVAILABLE = available;
      }
   }

   static final class Entry {
      VertexReplay.Status status = VertexReplay.Status.SEEN;
      private final float[] linear = new float[9];
      private final Matrix3f invLinear = new Matrix3f();
      private boolean hasInverse;
      private int light;
      private @Nullable DisplayMode mode;
      private float x;
      private float y;
      private float z;
      private @Nullable List<NameTagReplay.Part> parts;
      private HologramGpuBatchManager.@Nullable HologramMesh gpuMesh;
      private boolean gpuFailed;
      private long firstReadyNs;

      void retireGpu() {
         if (this.gpuMesh != null) {
            HologramGpuBatchManager.retireMesh(this.gpuMesh);
            this.gpuMesh = null;
         }
         this.gpuFailed = false;
         this.firstReadyNs = 0L;
      }

      private boolean matchesBase(int light, DisplayMode mode) {
         return this.light == light && this.mode == mode;
      }

      private boolean matchesLinear(Matrix4fc pose) {
         float[] l = this.linear;
         return l[0] == pose.m00()
            && l[1] == pose.m01()
            && l[2] == pose.m02()
            && l[3] == pose.m10()
            && l[4] == pose.m11()
            && l[5] == pose.m12()
            && l[6] == pose.m20()
            && l[7] == pose.m21()
            && l[8] == pose.m22();
      }

      private void computeInverse() {
         float[] l = this.linear;
         this.invLinear.set(l[0], l[1], l[2], l[3], l[4], l[5], l[6], l[7], l[8]);
         float det = this.invLinear.determinant();
         if (Float.isFinite(det) && Math.abs(det) > 1.0E-12F) {
            this.invLinear.invert();
            this.hasInverse = Float.isFinite(this.invLinear.m00)
               && Float.isFinite(this.invLinear.m11)
               && Float.isFinite(this.invLinear.m22);
         } else {
            this.hasInverse = false;
         }
      }

      private void reset(Matrix4fc pose, int light, DisplayMode mode) {
         float[] l = this.linear;
         l[0] = pose.m00();
         l[1] = pose.m01();
         l[2] = pose.m02();
         l[3] = pose.m10();
         l[4] = pose.m11();
         l[5] = pose.m12();
         l[6] = pose.m20();
         l[7] = pose.m21();
         l[8] = pose.m22();
         this.light = light;
         this.mode = mode;
         this.status = VertexReplay.Status.SEEN;
         this.parts = null;
         this.hasInverse = false;
         this.retireGpu();
      }
   }

   static final long GPU_SETTLE_NS = 250_000_000L;

   static boolean isSettledForGpu(long firstReadyNs, long nowNs) {
      return firstReadyNs != 0L && nowNs - firstReadyNs >= GPU_SETTLE_NS;
   }

   private static boolean tryGpuReplay(
      NameTagReplay.Entry entry, float targetX, float targetY, float targetZ, @Nullable Matrix3f delta
   ) {
      if (!Aeterna.gpuRetained || !GpuRegionBatchManager.isLevelPassActive() || entry.gpuFailed) {
         return false;
      }
      HologramGpuBatchManager.HologramMesh mesh = entry.gpuMesh;
      if (mesh == null || mesh.isRetired()) {
         if (!isSettledForGpu(entry.firstReadyNs, TextLayoutCache.frameNowNs())) {
            return false;
         }
         List<NameTagReplay.Part> parts = entry.parts;
         if (parts == null || parts.isEmpty()) {
            entry.gpuFailed = true;
            return false;
         }
         List<HologramGpuBatchManager.PartSource> sources = new ArrayList<>(parts.size());
         for (int i = 0, n = parts.size(); i < n; i++) {
            NameTagReplay.Part p = parts.get(i);
            sources.add(new HologramGpuBatchManager.PartSource(p.renderType, p.format, p.positionOffset, p.vertexCount, p.data));
         }
         boolean useOit = net.minecraft.client.Minecraft.getInstance().gameRenderer.useImprovedTransparency();
         mesh = HologramGpuBatchManager.uploadMesh(sources, entry.x, entry.y, entry.z, useOit);
         if (mesh == null) {
            entry.gpuFailed = true;
            return false;
         }
         entry.gpuMesh = mesh;
      }
      HologramGpuBatchManager.queueDraw(mesh, targetX, targetY, targetZ, delta);
      return true;
   }

   private static final class Part {
      final RenderType renderType;
      final VertexFormat format;
      final int positionOffset;
      final BufferBuilder builder;
      int end;
      int vertexCount;
      byte[] data;

      Part(RenderType renderType, VertexFormat format, BufferBuilder builder, int end, int vertexSize) {
         this.renderType = renderType;
         this.format = format;
         this.positionOffset = VertexReplay.positionOffset(format);
         this.builder = builder;
         this.end = end;
         this.data = new byte[vertexSize * 16];
      }
   }
}
