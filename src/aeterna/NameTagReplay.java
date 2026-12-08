package io.github.aeterna;

import com.mojang.blaze3d.vertex.*;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.gpu.*;
import io.github.aeterna.mixin.*;
import java.lang.invoke.*;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.*;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit;
import net.minecraft.client.renderer.rendertype.RenderType;
import java.lang.Math;
import org.joml.*;
import org.jspecify.annotations.Nullable;

public final class NameTagReplay {
   public static long replayed, built;
   public static final boolean IFAST_LOADED = FabricLoader.getInstance().isModLoaded("immediatelyfast");
   private static final ArrayList<Part> CAPTURE_BUFFER = new ArrayList<>(8);
   private static final Matrix3f SCRATCH_DELTA = new Matrix3f();
   private static @Nullable ArrayList<Part> capturing;
   private static @Nullable Entry capturingEntry;
   private static float captureX, captureY, captureZ;
   private static boolean failed, ifastDirty;
   private static @Nullable RenderType pendingType;
   private static @Nullable BufferBuilder pendingBuilder;
   private static int pendingStart, lastCacheCount, lastCacheNext;
   private static @Nullable Object lastReplayRenderer;
   private static @Nullable GlyphVisitor lastReplayGlyph, ifastDirtyGlyph;
   private static final @Nullable RenderType[] LAST_TYPES = new RenderType[4];
   private static final @Nullable BufferBuilder[] LAST_BUFFERS = new BufferBuilder[4];

   private NameTagReplay() {}
   public static boolean isCapturing() { return capturing != null; }

   public static void noteDirectWrite() {
      lastReplayRenderer = lastReplayGlyph = null; lastCacheCount = lastCacheNext = 0;
      Arrays.fill(LAST_TYPES, null); Arrays.fill(LAST_BUFFERS, null);
   }

   private static boolean visitLayout(boolean useLayouts, TextLayoutCache.@Nullable Layout layout, GlyphVisitor glyphRenderer) {
      if (useLayouts && layout != null && layout.text != null) { layout.text.visit(glyphRenderer); return true; }
      return false;
   }

   public static boolean tryVisit(Object renderer, Submit submit, Text text, Font font, GlyphVisitor glyphRenderer) {
      capturing = null; capturingEntry = null;
      boolean useLayouts = Aeterna.nameTagLayouts, useReplay = Aeterna.nameTagReplay;
      if (!Aeterna.enabled || (!useLayouts && !useReplay)) { clearIfastIfDirty(glyphRenderer); return false; }
      if (!useReplay) { clearIfastIfDirty(glyphRenderer); return visitLayout(true, TextLayoutCache.layoutFor(text, font, true), glyphRenderer); }

      TextLayoutCache.Layout layout = TextLayoutCache.layoutFor(text, font, useLayouts && text.outlineColor() == 0);
      if (layout == null) { clearIfastIfDirty(glyphRenderer); return false; }

      Entry entry = layout.replay; Matrix4fc pose = submit.pose(); int light = submit.lightCoords(); DisplayMode mode = submit.displayMode();
      if (entry.light == light && entry.mode == mode) {
         boolean linearSame = VertexReplay.sameLinear9(entry.linear, pose);
         if ((entry.status == VertexReplay.Status.READY || entry.status == VertexReplay.Status.CHECKING) && !StateVerifier.active) {
            Matrix3f delta = linearSame ? null : (entry.hasInverse && computeDelta(SCRATCH_DELTA, entry.invLinear, pose) ? SCRATCH_DELTA : null);
            if (((linearSame && entry.status == VertexReplay.Status.READY) || (!linearSame && delta != null))
               && ((entry.status == VertexReplay.Status.READY && tryGpuReplay(entry, pose.m30(), pose.m31(), pose.m32(), delta))
                  || replay((RenderTypeFeatureRendererInvoker)renderer, glyphRenderer, entry, delta, pose.m30(), pose.m31(), pose.m32()))) {
               replayed++; return true;
            }
         }
         if (linearSame) {
            built++; clearIfastIfDirty(glyphRenderer);
            if (entry.status == VertexReplay.Status.ANIMATED) return visitLayout(useLayouts, layout, glyphRenderer);
            CAPTURE_BUFFER.clear(); capturing = CAPTURE_BUFFER; capturingEntry = entry;
            captureX = pose.m30(); captureY = pose.m31(); captureZ = pose.m32(); failed = false; pendingBuilder = null; pendingType = null;
            if (useLayouts && layout.text != null) { try { layout.text.visit(glyphRenderer); } finally { finishVisit(); } return true; }
            return false;
         }
      }
      entry.reset(pose, light, mode); built++; clearIfastIfDirty(glyphRenderer);
      return visitLayout(useLayouts, layout, glyphRenderer);
   }

   public static void finishVisit() {
      ArrayList<Part> parts = capturing; Entry entry = capturingEntry;
      capturing = null; capturingEntry = null; pendingBuilder = null; pendingType = null;
      if (parts == null || entry == null) return;
      if (failed) { entry.status = VertexReplay.Status.ANIMATED; entry.parts = null; parts.clear(); return; }

      List<Part> was = entry.parts;
      boolean same = was != null && sameParts(was, parts, captureX - entry.x, captureY - entry.y, captureZ - entry.z);
      if (entry.status == VertexReplay.Status.READY) StateVerifier.checkVertices("replayed name tag vertices", same, () -> "name tag parts " + (was == null ? "-" : was.size()) + " -> " + parts.size());
      VertexReplay.Status nextStatus = VertexReplay.nextStatus(entry.status, same);
      entry.status = nextStatus;
      if (nextStatus == VertexReplay.Status.ANIMATED) { entry.parts = null; entry.hasInverse = false; }
      else {
         entry.parts = parts.size() == 1 ? List.of(parts.get(0)) : new ArrayList<>(parts);
         entry.x = captureX; entry.y = captureY; entry.z = captureZ;
         if (nextStatus != VertexReplay.Status.SEEN) {
            entry.computeInverse();
            if (nextStatus == VertexReplay.Status.READY && entry.firstReadyNs == 0L) entry.firstReadyNs = TextLayoutCache.frameNowNs();
         } else { entry.hasInverse = false; entry.firstReadyNs = 0L; }
      }
      parts.clear();
   }

   public static void beginWrite(RenderType renderType, VertexConsumer consumer) {
      if (capturing == null) return;
      if (consumer instanceof BufferBuilder b && ((BufferBuilderAccessor)b).aeterna$building()
         && renderType.primitiveTopology() == PrimitiveTopology.QUADS && ((BufferBuilderAccessor)b).aeterna$elementsToFill() == 0) {
         pendingType = renderType; pendingBuilder = b; pendingStart = ((BufferBuilderAccessor)b).aeterna$vertices();
      } else { failed = true; pendingBuilder = null; }
   }

   public static void endWrite() {
      List<Part> parts = capturing; BufferBuilder builder = pendingBuilder; RenderType renderType = pendingType; pendingBuilder = null;
      if (parts == null || builder == null || renderType == null) return;
      BufferBuilderAccessor buffer = (BufferBuilderAccessor)builder;
      int end = buffer.aeterna$vertices(), count = end - pendingStart;
      if (count < 0 || buffer.aeterna$elementsToFill() != 0) { failed = true; return; }
      int size = buffer.aeterna$vertexSize();
      Part part = parts.isEmpty() ? null : parts.getLast();
      if (part == null || part.renderType != renderType || part.builder != builder || part.end != pendingStart || !renderType.canConsolidateConsecutiveGeometry()) {
         parts.add(part = new Part(renderType, buffer.aeterna$format(), builder, pendingStart, size));
      }
      if (count > 0) {
         int offset = part.vertexCount * size, needed = offset + count * size;
         if (needed > part.data.length) part.data = Arrays.copyOf(part.data, Math.max(needed, part.data.length * 2));
         VertexReplay.copyLast(buffer, count, part.data, offset); part.vertexCount += count;
      }
      part.end = end;
   }

   private static boolean sameParts(List<Part> a, List<Part> b, float dx, float dy, float dz) {
      int n = a.size();
      if (n != b.size()) return false;
      for (int i = 0; i < n; i++) {
         Part pa = a.get(i), pb = b.get(i);
         if (pa.renderType != pb.renderType || pa.format != pb.format || pa.vertexCount != pb.vertexCount
            || !VertexReplay.sameVertices(pa.data, pb.data, pa.format, pa.vertexCount, dx, dy, dz)) return false;
      }
      return true;
   }

   public static boolean computeDelta(Matrix3f dst, Matrix3f invLinear, Matrix4fc pose) {
      dst.set(pose.m00(), pose.m01(), pose.m02(), pose.m10(), pose.m11(), pose.m12(), pose.m20(), pose.m21(), pose.m22()).mul(invLinear);
      return Float.isFinite(dst.m00) && Float.isFinite(dst.m11) && Float.isFinite(dst.m22);
   }

   private static boolean replay(RenderTypeFeatureRendererInvoker renderer, GlyphVisitor glyphRenderer, Entry entry,
      @Nullable Matrix3f delta, float targetX, float targetY, float targetZ) {
      List<Part> parts = entry.parts;
      if (parts == null) return false;
      float dx = targetX - entry.x, dy = targetY - entry.y, dz = targetZ - entry.z;
      for (int i = 0, n = parts.size(); i < n; i++) {
         Part part = parts.get(i); RenderType renderType = part.renderType; boolean consolidate = renderType.canConsolidateConsecutiveGeometry();
         VertexConsumer consumer = consolidate ? getCachedConsumer(renderer, glyphRenderer, renderType) : null;
         if (consumer == null) { consumer = renderer.aeterna$getVertexBuilder(renderType); updateCachedConsumer(renderer, glyphRenderer, renderType, consumer, consolidate); }
         if (!(consumer instanceof BufferBuilder b) || !((BufferBuilderAccessor)b).aeterna$building()
            || ((BufferBuilderAccessor)b).aeterna$format() != part.format || ((BufferBuilderAccessor)b).aeterna$elementsToFill() != 0) {
            if (i > 0) Aeterna.LOG.warn("Name tag buffer changed type mid-replay ({}); demoting this nametag to vanilla", consumer.getClass().getName());
            entry.status = VertexReplay.Status.ANIMATED; entry.parts = null; entry.hasInverse = false;
            return i > 0;
         }
         if (part.vertexCount > 0) {
            if (delta == null) VertexReplay.replay((BufferBuilderAccessor)b, part.data, part.vertexCount, part.positionOffset, dx, dy, dz);
            else VertexReplay.replayTransformed((BufferBuilderAccessor)b, part.data, part.vertexCount, part.positionOffset, entry.x, entry.y, entry.z, delta, targetX, targetY, targetZ);
         }
      }
      return true;
   }

   private static @Nullable VertexConsumer getCachedConsumer(RenderTypeFeatureRendererInvoker renderer, GlyphVisitor glyphRenderer, RenderType renderType) {
      if (lastReplayRenderer == renderer && lastReplayGlyph == glyphRenderer) {
         for (int i = 0; i < lastCacheCount; i++) if (LAST_TYPES[i] == renderType) {
            BufferBuilder b = LAST_BUFFERS[i]; return b != null && ((BufferBuilderAccessor)b).aeterna$building() ? b : null;
         }
      }
      return null;
   }

   private static void updateCachedConsumer(RenderTypeFeatureRendererInvoker renderer, GlyphVisitor glyphRenderer, RenderType renderType, VertexConsumer consumer, boolean consolidate) {
      if (IFAST_LOADED && IfastGlyphCacheSync.AVAILABLE) { ifastDirty = true; ifastDirtyGlyph = glyphRenderer; }
      if (lastReplayRenderer != renderer || lastReplayGlyph != glyphRenderer) { noteDirectWrite(); lastReplayRenderer = renderer; lastReplayGlyph = glyphRenderer; }
      if (consolidate && consumer instanceof BufferBuilder builder) {
         for (int i = 0; i < lastCacheCount; i++) if (LAST_TYPES[i] == renderType) { LAST_BUFFERS[i] = builder; return; }
         int slot = lastCacheCount < 4 ? lastCacheCount++ : (lastCacheNext++ & 3);
         LAST_TYPES[slot] = renderType; LAST_BUFFERS[slot] = builder;
      } else noteDirectWrite();
   }

   private static void clearIfastIfDirty(GlyphVisitor glyphRenderer) {
      if (!ifastDirty) return;
      ifastDirty = false;
      if (ifastDirtyGlyph == glyphRenderer && IFAST_LOADED && IfastGlyphCacheSync.AVAILABLE) {
         try { IfastGlyphCacheSync.SET_TYPE.invokeExact(glyphRenderer, (RenderType)null); IfastGlyphCacheSync.SET_CONSUMER.invokeExact(glyphRenderer, (VertexConsumer)null); }
         catch (Throwable t) { throw new AssertionError(t); }
      }
      ifastDirtyGlyph = null;
   }

   private static final class IfastGlyphCacheSync {
      static final MethodHandle SET_TYPE, SET_CONSUMER; static final boolean AVAILABLE;
      static {
         MethodHandle st = null, sc = null; boolean ok = false;
         if (IFAST_LOADED) {
            try {
               Class<?> cls = Class.forName("net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer");
               var lookup = MethodHandles.privateLookupIn(cls, MethodHandles.lookup());
               st = lookup.findVarHandle(cls, "immediatelyFast$lastRenderType", RenderType.class).toMethodHandle(VarHandle.AccessMode.SET).asType(MethodType.methodType(void.class, GlyphVisitor.class, RenderType.class));
               sc = lookup.findVarHandle(cls, "immediatelyFast$lastVertexConsumer", VertexConsumer.class).toMethodHandle(VarHandle.AccessMode.SET).asType(MethodType.methodType(void.class, GlyphVisitor.class, VertexConsumer.class));
               ok = true; Aeterna.LOG.info("Enabled ImmediatelyFast GlyphRenderer cache sync");
            } catch (Throwable t) { Aeterna.LOG.warn("ImmediatelyFast detected but GlyphRenderer cache fields were not found", t); }
         }
         SET_TYPE = st; SET_CONSUMER = sc; AVAILABLE = ok;
      }
   }

   static final class Entry {
      VertexReplay.Status status = VertexReplay.Status.SEEN; final float[] linear = new float[9]; final Matrix3f invLinear = new Matrix3f();
      boolean hasInverse, gpuFailed; int light; @Nullable DisplayMode mode; float x, y, z; long firstReadyNs; @Nullable List<Part> parts; HologramGpuBatchManager.@Nullable HologramMesh gpuMesh;
      void retireGpu() { if (gpuMesh != null) { HologramGpuBatchManager.retireMesh(gpuMesh); gpuMesh = null; } gpuFailed = false; firstReadyNs = 0L; }
      void computeInverse() {
         float[] l = linear; invLinear.set(l[0], l[1], l[2], l[3], l[4], l[5], l[6], l[7], l[8]);
         float det = invLinear.determinant();
         if (Float.isFinite(det) && Math.abs(det) > 1.0E-12F) { invLinear.invert(); hasInverse = Float.isFinite(invLinear.m00) && Float.isFinite(invLinear.m11) && Float.isFinite(invLinear.m22); }
         else hasInverse = false;
      }
      void reset(Matrix4fc pose, int light, DisplayMode mode) {
         VertexReplay.copyLinear9(pose, linear); this.light = light; this.mode = mode; this.status = VertexReplay.Status.SEEN; this.parts = null; this.hasInverse = false; retireGpu();
      }
   }

   static final long GPU_SETTLE_NS = 250_000_000L;
   static boolean isSettledForGpu(long firstReadyNs, long nowNs) { return firstReadyNs != 0L && nowNs - firstReadyNs >= GPU_SETTLE_NS; }

   private static boolean tryGpuReplay(Entry entry, float targetX, float targetY, float targetZ, @Nullable Matrix3f delta) {
      if (!Aeterna.gpuRetained || !GpuRegionBatchManager.isLevelPassActive() || entry.gpuFailed) return false;
      HologramGpuBatchManager.HologramMesh mesh = entry.gpuMesh;
      if (mesh == null || mesh.isRetired()) {
         if (!isSettledForGpu(entry.firstReadyNs, TextLayoutCache.frameNowNs())) return false;
         List<Part> parts = entry.parts;
         if (parts == null || parts.isEmpty()) { entry.gpuFailed = true; return false; }
         List<HologramGpuBatchManager.PartSource> sources = new ArrayList<>(parts.size());
         for (int i = 0, n = parts.size(); i < n; i++) { Part p = parts.get(i); sources.add(new HologramGpuBatchManager.PartSource(p.renderType, p.format, p.positionOffset, p.vertexCount, p.data)); }
         mesh = HologramGpuBatchManager.uploadMesh(sources, entry.x, entry.y, entry.z, Minecraft.getInstance().gameRenderer.useImprovedTransparency());
         if (mesh == null) { entry.gpuFailed = true; return false; }
         entry.gpuMesh = mesh;
      }
      HologramGpuBatchManager.queueDraw(mesh, targetX, targetY, targetZ, delta);
      return true;
   }

   private static final class Part {
      final RenderType renderType; final VertexFormat format; final int positionOffset; final BufferBuilder builder; int end, vertexCount; byte[] data;
      Part(RenderType rt, VertexFormat fmt, BufferBuilder b, int end, int vs) {
         this.renderType = rt; this.format = fmt; this.positionOffset = VertexReplay.positionOffset(fmt); this.builder = b; this.end = end; this.data = new byte[vs * 16];
      }
   }
}
