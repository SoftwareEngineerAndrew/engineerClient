package io.github.aeterna;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.mixin.BufferBuilderAccessor;
import io.github.aeterna.mixin.RenderTypeFeatureRendererInvoker;
import io.github.aeterna.residency.SkullBlockResident;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.object.skull.SkullModelBase.State;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo;
import net.minecraft.util.Unit;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

public final class VertexReplay {
   private static final float POSITION_TOLERANCE = 1.0E-4F;
   private static final int MAX_POOL = 512;
   public static long replayed;
   public static long built;
   private static final HashMap<VertexReplay.Key, VertexReplay.Entry> entries = new HashMap<>(4096);
   private static HashMap<VertexReplay.Key, VertexReplay.Entry> prevSeen = new HashMap<>(1024);
   private static HashMap<VertexReplay.Key, VertexReplay.Entry> currSeen = new HashMap<>(1024);
   private static final VertexReplay.Entry LRU_HEAD = new VertexReplay.Entry();
   private static final ArrayDeque<VertexReplay.Entry> ENTRY_POOL = new ArrayDeque<>(MAX_POOL);
   private static final VertexReplay.Key LOOKUP_KEY = new VertexReplay.Key();
   private static int frame;
   private static final boolean DEBUG_HINT = Boolean.getBoolean("aeterna.debugHint");
   private static long hintHits;
   private static long hintWrong;
   private static final VarHandle FLOATS = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.nativeOrder());
   private static final Map<VertexFormat, int[]> USED_RANGES = new IdentityHashMap<>();
   private static @Nullable VertexFormat lastRangesFormat;
   private static int @Nullable [] lastRanges;
   private static final Map<VertexFormat, Integer> POSITION_OFFSETS = new IdentityHashMap<>();
   private static @Nullable VertexFormat lastPositionFormat;
   private static int lastPositionOffset;
   public static VertexReplay.@Nullable Hint pending;
   public static @Nullable SkullBlockResident pendingSkull;

   private static VertexReplay.@Nullable Entry captureEntry;
   private static VertexReplay.@Nullable Key captureKey;
   private static @Nullable BufferBuilderAccessor captureBuffer;
   private static @Nullable SkullBlockResident captureSkull;
   private static int captureBefore;
   private static float captureX;
   private static float captureY;
   private static float captureZ;

   private VertexReplay() {
   }

   public static void newFrame() {
      frame++;
      if (DEBUG_HINT && frame % 600 == 0) {
         Aeterna.LOG
            .info("Vertex hints: {} hits, {} disagree with the normal lookup; {} replayed, {} built", hintHits, hintWrong, replayed, built);
      }

      HashMap<VertexReplay.Key, VertexReplay.Entry> nextCurr = prevSeen;
      prevSeen = currSeen;
      currSeen = nextCurr;
      if (!currSeen.isEmpty()) {
         for (VertexReplay.Entry e : currSeen.values()) {
            if (!e.hasHint && ENTRY_POOL.size() < MAX_POOL) {
               e.releaseToPool();
               ENTRY_POOL.push(e);
            }
         }
         currSeen.clear();
      }

      int cutoff = frame - 1;
      for (VertexReplay.Entry e = LRU_HEAD.lruNext, next; e != LRU_HEAD; e = next) {
         next = e.lruNext;
         if (e.lastFrame >= cutoff) {
            break;
         }
         unlinkLru(e);
         entries.remove(e.key);
         if (!e.hasHint && ENTRY_POOL.size() < MAX_POOL) {
            e.releaseToPool();
            ENTRY_POOL.push(e);
         }
      }
   }

   public static void clear() {
      entries.clear();
      LRU_HEAD.lruNext = LRU_HEAD;
      LRU_HEAD.lruPrev = LRU_HEAD;
      prevSeen.clear();
      currSeen.clear();
      ENTRY_POOL.clear();
   }

   private static void linkLruTail(VertexReplay.Entry e) {
      e.inEntries = true;
      VertexReplay.Entry tail = LRU_HEAD.lruPrev;
      e.lruPrev = tail;
      e.lruNext = LRU_HEAD;
      tail.lruNext = e;
      LRU_HEAD.lruPrev = e;
   }

   private static void unlinkLru(VertexReplay.Entry e) {
      e.lruPrev.lruNext = e.lruNext;
      e.lruNext.lruPrev = e.lruPrev;
      e.lruPrev = null;
      e.lruNext = null;
      e.inEntries = false;
   }

   private static void touchLru(VertexReplay.Entry e) {
      if (LRU_HEAD.lruPrev != e) {
         e.lruPrev.lruNext = e.lruNext;
         e.lruNext.lruPrev = e.lruPrev;
         VertexReplay.Entry tail = LRU_HEAD.lruPrev;
         e.lruPrev = tail;
         e.lruNext = LRU_HEAD;
         tail.lruNext = e;
         LRU_HEAD.lruPrev = e;
      }
   }

   // A capture is armed: vanilla's vertices for the current submit must land in the buffer (RetainedModelEngine stays off it).
   public static boolean isCapturing() {
      return captureEntry != null;
   }

   public static boolean beginModel(Object renderer, Submit<?> submit) {
      captureEntry = null;
      captureSkull = null;
      // ModelFeatureRendererMixin runs ItemGpuBatchManager.tryBeginModel first; if it armed a capture, skip here
      // or we steal the draw and leave its capture dangling.
      if (!Aeterna.enabled
         || !Aeterna.vertexReplay
         || ItemGpuBatchManager.isCapturing()
         || submit.uvMapping() != null
         || submit.sheetedDecalPose() != null) {
         return false;
      }
      HintHolder hintHolder = (HintHolder)(Object)submit;
      VertexReplay.Hint hint = hintHolder.aeterna$hint();
      if (hint != null && isAnimatedHint(hint)) {
         return false;
      }
      SkullBlockResident skull = hintHolder.aeterna$skull();
      if (hint == null && skull == null && Aeterna.submitReplay && ModCompat.HAS_BLOCK_ENTITY_MESHING_MOD) {
         return false;
      }
      if (!fixedShape(submit.state())) {
         return false;
      }
      captureSkull = skull;
      return beginDraw(
         (RenderTypeFeatureRendererInvoker)renderer,
         submit.renderType(),
         submit.state(),
         submit.model(),
         submit.lightCoords(),
         submit.overlayCoords(),
         submit.tintedColor(),
         null,
         submit.pose(),
         hint
      );
   }

   public static boolean beginBlockModel(Object renderer, net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit submit) {
      captureEntry = null;
      captureSkull = null;
      if (Aeterna.enabled
         && Aeterna.vertexReplay
         && submit.sheetedDecalPose() == null
         && !submit.modelParts().isEmpty()) {
         return beginDraw(
            (RenderTypeFeatureRendererInvoker)renderer,
            submit.renderType(),
            submit.modelParts(),
            null,
            submit.lightCoords(),
            submit.overlayCoords(),
            submit.tintColor(),
            submit.tintLayers(),
            submit.pose(),
            ((HintHolder)(Object)submit).aeterna$hint()
         );
      }

      return false;
   }

   private static boolean fixedShape(Object state) {
      // staticPose = the replay gate found this frame's extracted state equal to last frame's in every field (RenderStateCache.replayGate);
      // submitStatic alone (age / walk moved) re-poses the bones at prepare, so the vertices are not fixed.
      return state == Unit.INSTANCE
         || state instanceof Float
         || state instanceof State
         || (state instanceof SubmitHolder holder && holder.aeterna$staticPose());
   }

   public static boolean beginItem(Object renderer, net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit submit) {
      captureEntry = null;
      captureSkull = null;
      if (!Aeterna.enabled || !Aeterna.vertexReplay || ItemGpuBatchManager.isCapturing()) {
         return false;
      }

      VertexReplay.Hint hint = ((HintHolder)(Object)submit).aeterna$hint();
      // With SubmitReplay active, static entity items carry a Hint; null hint = moving entity or 1st-person hand,
      // would miss every frame. Animated hints change every frame too.
      if ((hint == null && Aeterna.submitReplay) || (hint != null && isAnimatedHint(hint))) {
         return false;
      }

      List<BakedQuad> quads = submit.quads();
      if (quads.isEmpty() || submit.foilType() == FoilType.SPECIAL) {
         return false;
      }

      boolean glint = submit.foilType() == FoilType.STANDARD;
      RenderType renderType = ItemGpuBatchManager.resolveUniformItemRenderType(quads, glint);
      if (renderType == null) {
         return false;
      }
      return beginDraw(
         (RenderTypeFeatureRendererInvoker)renderer,
         renderType,
         quads,
         null,
         submit.lightCoords(),
         submit.overlayCoords(),
         0,
         submit.tintLayers(),
         submit.pose(),
         hint
      );
   }

   private static boolean beginDraw(
      RenderTypeFeatureRendererInvoker renderer,
      RenderType renderType,
      Object source,
      @Nullable Object model,
      int light,
      int overlay,
      int tint,
      int @Nullable [] tints,
      Pose pose,
      VertexReplay.@Nullable Hint hint
   ) {
      if (renderType.primitiveTopology() != PrimitiveTopology.QUADS) {
         return false;
      }

      int slot = hint == null ? -1 : hint.find(source, model, renderType, light, overlay, tint, tints, pose);
      VertexReplay.Key key;
      VertexReplay.Entry entry;
      if (slot >= 0) {
         key = hint.keys[slot];
         entry = hint.entries[slot];
         if (entry.lastFrame >= frame - 1 && entry.inSeen) {
            if (entry.seenFrame == frame) {
               currSeen.remove(key);
            } else {
               prevSeen.remove(key);
            }
            entry.inSeen = false;
            entries.put(key, entry);
            linkLruTail(entry);
         }
         if (entry.lastFrame < frame - 1) {
            // LOOKUP_KEY must be populated before falling through to allocEntry(LOOKUP_KEY, frame).
            LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
         } else if (DEBUG_HINT) {
            hintHits++;
            LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
            if (!LOOKUP_KEY.equals(key) || entries.get(LOOKUP_KEY) != entry) {
               hintWrong++;
            }
         }
      } else {
         LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
         entry = entries.get(LOOKUP_KEY);
         if (entry != null && entry.lastFrame < frame - 1) {
            if (entry.inEntries) {
               unlinkLru(entry);
            }
            entries.remove(LOOKUP_KEY);
            entry = null;
         }
         if (entry == null) {
            entry = prevSeen.remove(LOOKUP_KEY);
            if (entry == null) {
               entry = currSeen.remove(LOOKUP_KEY);
            }
            if (entry != null) {
               entry.inSeen = false;
               entries.put(entry.key, entry);
               linkLruTail(entry);
            }
         }
         key = entry != null ? entry.key : null;
      }

      if (entry != null && entry.lastFrame >= frame - 1) {
         if (slot < 0 && hint != null) {
            entry.hasHint = true;
            hint.add(entry.key, entry);
         }

         if (entry.inEntries && entry.lastFrame != frame) {
            touchLru(entry);
         }
         entry.lastFrame = frame;
         if (entry.status == VertexReplay.Status.ANIMATED) {
            built++;
            return false;
         }

         Matrix4f matrix = pose.pose();
         float x = matrix.m30();
         float y = matrix.m31();
         float z = matrix.m32();
         if (renderer.aeterna$getVertexBuilder(renderType) instanceof BufferBuilder builder) {
            BufferBuilderAccessor buffer = (BufferBuilderAccessor)builder;
            if (!buffer.aeterna$building()) {
               built++;
               return false;
            }
            if (entry.status == VertexReplay.Status.READY && entry.format == buffer.aeterna$format() && !StateVerifier.active) {
               replay(buffer, entry.data, entry.vertexCount, entry.positionOffset, x - entry.x, y - entry.y, z - entry.z);
               replayed++;
               SkullBlockResident skull = captureSkull;
               captureSkull = null;
               if (skull != null
                  && skull.mode != SkullBlockResident.Mode.RETAINED_GPU
                  && Aeterna.gpuRetained
                  && ModCompat.shouldRetainSkullBlock(skull.skull)
                  && entry.key != null
                  && entry.key.renderType != null) {
                  skull.tryPromoteFromVertexEntry(
                     entry.key.renderType,
                     entry.key.renderType.primitiveTopology(),
                     entry.format,
                     entry.vertexCount,
                     entry.data,
                     SpatialVisibilityCache.camX() + (double)x - (double)entry.x,
                     SpatialVisibilityCache.camY() + (double)y - (double)entry.y,
                     SpatialVisibilityCache.camZ() + (double)z - (double)entry.z
                  );
               }
               return true;
            }

            built++;
            captureEntry = entry;
            captureKey = key;
            captureBuffer = buffer;
            captureBefore = buffer.aeterna$vertices();
            captureX = x;
            captureY = y;
            captureZ = z;
            return false;
         }

         built++;
         return false;
      }

      entry = allocEntry(LOOKUP_KEY, frame);
      key = entry.key;
      currSeen.put(key, entry);
      if (slot >= 0) {
         entry.hasHint = true;
         hint.entries[slot] = entry;
         hint.keys[slot] = key;
      } else if (hint != null) {
         entry.hasHint = true;
         hint.add(key, entry);
      }

      built++;
      return false;
   }

   private static VertexReplay.Entry allocEntry(VertexReplay.Key src, int frame) {
      VertexReplay.Entry entry = ENTRY_POOL.pollFirst();
      if (entry == null) {
         VertexReplay.Key key = src.copy();
         return new VertexReplay.Entry(key, frame);
      }
      src.copyInto(entry.key);
      entry.reset(frame);
      return entry;
   }

   public static void endCapture() {
      VertexReplay.Entry entry = captureEntry;
      SkullBlockResident skull = captureSkull;
      captureSkull = null;
      if (entry == null) {
         return;
      }

      BufferBuilderAccessor buffer = captureBuffer;
      captureEntry = null;
      captureBuffer = null;
      VertexReplay.Key key = captureKey;
      captureKey = null;

      byte[] data = capture(buffer, captureBefore);
      if (data == null) {
         entry.status = VertexReplay.Status.ANIMATED;
         entry.data = null;
         entry.format = null;
         return;
      }

      int count = buffer.aeterna$vertices() - captureBefore;
      VertexFormat format = buffer.aeterna$format();
      float dx = captureX - entry.x;
      float dy = captureY - entry.y;
      float dz = captureZ - entry.z;
      boolean same = entry.data != null
         && entry.format == format
         && entry.vertexCount == count
         && entry.nonPositionRanges != null
         && sameVertices(entry.data, data, entry.vertexSize, entry.positionOffset, entry.nonPositionRanges, count, dx, dy, dz);
      if (entry.status == VertexReplay.Status.READY) {
         VertexReplay.Entry was = entry;
         StateVerifier.checkVertices(
            "replayed vertices", same, () -> describe(key, was, data, format, count, dx, dy, dz)
         );
      }

      VertexReplay.Status nextStatus = same
         ? VertexReplay.Status.READY
         : (entry.status == VertexReplay.Status.SEEN ? VertexReplay.Status.CHECKING : VertexReplay.Status.ANIMATED);
      entry.status = nextStatus;
      if (nextStatus == VertexReplay.Status.ANIMATED) {
         entry.data = null;
         entry.format = null;
         entry.vertexSize = 0;
         entry.nonPositionRanges = null;
      } else {
         entry.data = data;
         entry.vertexCount = count;
         entry.format = format;
         int posOff = positionOffset(format);
         entry.vertexSize = format.getVertexSize();
         entry.positionOffset = posOff;
         entry.nonPositionRanges = nonPositionRanges(format, posOff);
         entry.x = captureX;
         entry.y = captureY;
         entry.z = captureZ;
         entry.captureCamX = SpatialVisibilityCache.camX();
         entry.captureCamY = SpatialVisibilityCache.camY();
         entry.captureCamZ = SpatialVisibilityCache.camZ();
         if (nextStatus == VertexReplay.Status.READY
            && Aeterna.gpuRetained
            && skull != null
            && ModCompat.shouldRetainSkullBlock(skull.skull)
            && skull.mode != SkullBlockResident.Mode.RETAINED_GPU) {
            skull.tryPromoteFromVertexEntry(
               key.renderType,
               key.renderType.primitiveTopology(),
               format,
               count,
               data,
               entry.captureCamX,
               entry.captureCamY,
               entry.captureCamZ
            );
         }
      }
   }

   private static byte @Nullable [] capture(BufferBuilderAccessor buffer, int before) {
      int count = buffer.aeterna$vertices() - before;
      if (count > 0 && buffer.aeterna$elementsToFill() == 0) {
         byte[] data = new byte[count * buffer.aeterna$vertexSize()];
         copyLast(buffer, count, data, 0);
         return data;
      }

      return null;
   }

   public static void copyLast(BufferBuilderAccessor buffer, int count, byte[] data, int offset) {
      int size = buffer.aeterna$vertexSize();
      int totalBytes = count * size;
      long first = buffer.aeterna$vertexPointer() - (long)(count - 1) * size;
      MemoryUtil.memCopy(first, data, offset, totalBytes);
   }

   static void replay(BufferBuilderAccessor buffer, byte[] data, int count, int posOffset, float dx, float dy, float dz) {
      int size = buffer.aeterna$vertexSize();
      int totalBytes = count * size;
      long target = buffer.aeterna$buffer().reserve(totalBytes);
      MemoryUtil.memCopy(data, target, 0, totalBytes);
      if (dx != 0.0F || dy != 0.0F || dz != 0.0F) {
         long position = target + posOffset;
         for (int i = 0; i < count; i++, position += size) {
            MemoryUtil.memPutFloat(position, MemoryUtil.memGetFloat(position) + dx);
            MemoryUtil.memPutFloat(position + 4L, MemoryUtil.memGetFloat(position + 4L) + dy);
            MemoryUtil.memPutFloat(position + 8L, MemoryUtil.memGetFloat(position + 8L) + dz);
         }
      }

      buffer.aeterna$setVertices(buffer.aeterna$vertices() + count);
      buffer.aeterna$setVertexPointer(target + (long)(count - 1) * size);
      buffer.aeterna$setElementsToFill(0);
   }

   static void replayTransformed(
      BufferBuilderAccessor buffer,
      byte[] data,
      int count,
      int posOffset,
      float ox,
      float oy,
      float oz,
      Matrix3f delta,
      float nx,
      float ny,
      float nz
   ) {
      int size = buffer.aeterna$vertexSize();
      int totalBytes = count * size;
      long target = buffer.aeterna$buffer().reserve(totalBytes);
      MemoryUtil.memCopy(data, target, 0, totalBytes);

      float p00 = delta.m00, p01 = delta.m01, p02 = delta.m02;
      float p10 = delta.m10, p11 = delta.m11, p12 = delta.m12;
      float p20 = delta.m20, p21 = delta.m21, p22 = delta.m22;

      long posAddr = target + posOffset;
      for (int i = 0; i < count; i++, posAddr += size) {
         float vx = MemoryUtil.memGetFloat(posAddr) - ox;
         float vy = MemoryUtil.memGetFloat(posAddr + 4L) - oy;
         float vz = MemoryUtil.memGetFloat(posAddr + 8L) - oz;
         MemoryUtil.memPutFloat(posAddr, p00 * vx + p10 * vy + p20 * vz + nx);
         MemoryUtil.memPutFloat(posAddr + 4L, p01 * vx + p11 * vy + p21 * vz + ny);
         MemoryUtil.memPutFloat(posAddr + 8L, p02 * vx + p12 * vy + p22 * vz + nz);
      }

      buffer.aeterna$setVertices(buffer.aeterna$vertices() + count);
      buffer.aeterna$setVertexPointer(target + (long)(count - 1) * size);
      buffer.aeterna$setElementsToFill(0);
   }

   public static boolean sameVertices(byte[] a, byte[] b, VertexFormat format, int count, float dx, float dy, float dz) {
      int size = format.getVertexSize();
      int position = positionOffset(format);
      int[] ranges = nonPositionRanges(format, position);
      return sameVertices(a, b, size, position, ranges, count, dx, dy, dz);
   }

   public static boolean sameVertices(
      byte[] a, byte[] b, int size, int position, int[] ranges, int count, float dx, float dy, float dz
   ) {
      if (dx == 0.0F && dy == 0.0F && dz == 0.0F && Arrays.equals(a, 0, count * size, b, 0, count * size)) {
         return true;
      }

      for (int i = 0; i < count; i++) {
         int v = i * size;
         int px = v + position;
         if (Math.abs(getFloat(a, px) + dx - getFloat(b, px)) > POSITION_TOLERANCE
            || Math.abs(getFloat(a, px + 4) + dy - getFloat(b, px + 4)) > POSITION_TOLERANCE
            || Math.abs(getFloat(a, px + 8) + dz - getFloat(b, px + 8)) > POSITION_TOLERANCE) {
            return false;
         }

         for (int r = 0; r < ranges.length; r += 2) {
            int from = v + ranges[r];
            int to = v + ranges[r + 1];
            if (!Arrays.equals(a, from, to, b, from, to)) {
               return false;
            }
         }
      }

      return true;
   }

   static float getFloat(byte[] data, int offset) {
      return (float)FLOATS.get(data, offset);
   }

   private static int[] nonPositionRanges(VertexFormat format, int position) {
      if (format == lastRangesFormat && lastRanges != null) {
         return lastRanges;
      }

      int[] ranges = nonPositionRangesSlow(format, position);
      lastRangesFormat = format;
      lastRanges = ranges;
      return ranges;
   }

   private static int[] nonPositionRangesSlow(VertexFormat format, int position) {
      return USED_RANGES.computeIfAbsent(format, f -> {
         int size = f.getVertexSize();
         boolean[] used = new boolean[size];

         for (VertexFormatElement element : f.getElements()) {
            int bytes = element.name().equals("Normal") ? 3 : element.format().blockSize();
            int end = Math.min(size, element.offset() + bytes);

            for (int o = element.offset(); o < end; o++) {
               if (o < position || o >= position + 12) {
                  used[o] = true;
               }
            }
         }

         int count = 0;
         boolean inRange = false;
         for (int o = 0; o < size; o++) {
            if (used[o] && !inRange) {
               count++;
               inRange = true;
            } else if (!used[o]) {
               inRange = false;
            }
         }

         int[] ranges = new int[count * 2];
         int idx = 0;
         int start = -1;
         for (int o = 0; o < size; o++) {
            if (used[o]) {
               if (start < 0) {
                  start = o;
               }
            } else if (start >= 0) {
               ranges[idx++] = start;
               ranges[idx++] = o;
               start = -1;
            }
         }

         if (start >= 0) {
            ranges[idx++] = start;
            ranges[idx++] = size;
         }

         return ranges;
      });
   }

   private static String describe(VertexReplay.@Nullable Key key, VertexReplay.Entry entry, byte[] fresh, VertexFormat format, int count, float dx, float dy, float dz) {
      StringBuilder out = new StringBuilder();
      out.append(key == null ? "?" : key.source.getClass().getSimpleName())
         .append(" model ")
         .append(key == null || key.model == null ? "-" : key.model.getClass().getSimpleName())
         .append(" type ")
         .append(key == null ? "-" : key.renderType)
         .append(" vertices ")
         .append(entry.vertexCount)
         .append(" -> ")
         .append(count)
         .append(" format same ")
         .append(entry.format == format)
         .append(" shift ")
         .append(dx)
         .append(',')
         .append(dy)
         .append(',')
         .append(dz);
      if (entry.data != null && entry.format == format && entry.vertexCount == count) {
         int size = format.getVertexSize();
         int position = positionOffset(format);
         byte[] pa = entry.data;
         int[] ranges = nonPositionRanges(format, position);

         for (int i = 0; i < count; i++) {
            int v = i * size;
            for (int axis = 0; axis < 3; axis++) {
               int o = position + axis * 4;
               float a = getFloat(pa, v + o);
               float b = getFloat(fresh, v + o);
               float d = axis == 0 ? dx : (axis == 1 ? dy : dz);
               if (Math.abs(a + d - b) > POSITION_TOLERANCE) {
                  out.append(" first difference at vertex ").append(i).append(" position byte ").append(o).append(": ").append(a).append(" vs ").append(b);
                  return out.toString();
               }
            }

            for (int r = 0; r < ranges.length; r += 2) {
               for (int o = ranges[r]; o < ranges[r + 1]; o++) {
                  if (pa[v + o] != fresh[v + o]) {
                     out.append(" first difference at vertex ").append(i).append(" byte ").append(o).append(": ").append(pa[v + o]).append(" vs ").append(fresh[v + o]);
                     return out.toString();
                  }
               }
            }
         }
      }

      return out.toString();
   }

   public static int positionOffset(VertexFormat format) {
      if (format != lastPositionFormat) {
         lastPositionOffset = positionOffsetSlow(format);
         lastPositionFormat = format;
      }

      return lastPositionOffset;
   }

   private static int positionOffsetSlow(VertexFormat format) {
      return POSITION_OFFSETS.computeIfAbsent(format, f -> {
         VertexFormatElement element = f.getElement("Position");
         return element == null ? 0 : element.offset();
      });
   }

   public static int normalOffset(VertexFormat format) {
      VertexFormatElement element = format.getElement("Normal");
      return element == null ? -1 : element.offset();
   }

   private static int fastHash(Object obj) {
      if (obj instanceof FastHashHolder h) {
         return h.aeterna$idHash();
      }
      return obj instanceof Float f ? f.hashCode() : System.identityHashCode(obj);
   }

   private static int skullHash(float anim, float yRot, float xRot) {
      int h = anim == 0.0F ? 0 : Float.floatToRawIntBits(anim);
      h = 31 * h + (yRot == 0.0F ? 0 : Float.floatToRawIntBits(yRot));
      return 31 * h + (xRot == 0.0F ? 0 : Float.floatToRawIntBits(xRot));
   }

   private static boolean sameTints(int @Nullable [] a, int @Nullable [] b) {
      if (a == b) {
         return true;
      }
      if (a == null || b == null || a.length != b.length) {
         return false;
      }
      if (a.length == 0) {
         return true;
      }
      if (a.length == 1) {
         return a[0] == b[0];
      }
      return Arrays.equals(a, b);
   }

   private static final class Entry {
      final VertexReplay.Key key;
      VertexReplay.Status status = VertexReplay.Status.SEEN;
      byte @Nullable [] data;
      int vertexCount;
      @Nullable VertexFormat format;
      int vertexSize;
      int positionOffset;
      int @Nullable [] nonPositionRanges;
      float x;
      float y;
      float z;
      double captureCamX;
      double captureCamY;
      double captureCamZ;
      int lastFrame;
      int seenFrame;
      boolean inSeen = true;
      boolean inEntries;
      boolean hasHint;
      VertexReplay.@Nullable Entry lruPrev;
      VertexReplay.@Nullable Entry lruNext;

      Entry() {
         this.key = null;
         this.inSeen = false;
         this.lruPrev = this;
         this.lruNext = this;
      }

      Entry(VertexReplay.Key key, int frame) {
         this.key = key;
         this.lastFrame = frame;
         this.seenFrame = frame;
      }

      void reset(int frame) {
         this.status = VertexReplay.Status.SEEN;
         this.data = null;
         this.vertexCount = 0;
         this.format = null;
         this.vertexSize = 0;
         this.positionOffset = 0;
         this.nonPositionRanges = null;
         this.x = 0.0F;
         this.y = 0.0F;
         this.z = 0.0F;
         this.captureCamX = 0.0;
         this.captureCamY = 0.0;
         this.captureCamZ = 0.0;
         this.lastFrame = frame;
         this.seenFrame = frame;
         this.inSeen = true;
         this.inEntries = false;
         this.hasHint = false;
         this.lruPrev = null;
         this.lruNext = null;
      }

      void releaseToPool() {
         this.data = null;
         this.format = null;
         this.vertexSize = 0;
         this.nonPositionRanges = null;
         this.inEntries = false;
         this.lruPrev = null;
         this.lruNext = null;
         if (this.key != null) {
            this.key.clearRefs();
         }
      }
   }

   public static boolean isAnimatedHint(@Nullable Hint hint) {
      if (hint == null) {
         return false;
      }
      for (int i = 0; i < hint.size; i++) {
         Entry entry = hint.entries[i];
         if (entry != null && entry.status == Status.ANIMATED) {
            return true;
         }
      }
      return false;
   }

   public static @Nullable List<ReadySnapshot> readySnapshots(
      @Nullable Hint hint, Matrix4f callPose, double callCamX, double callCamY, double callCamZ
   ) {
      if (hint == null || hint.size <= 0) {
         return null;
      }
      List<ReadySnapshot> out = new java.util.ArrayList<>(hint.size);
      for (int i = 0; i < hint.size; i++) {
         Entry entry = hint.entries[i];
         if (entry == null
            || entry.status != Status.READY
            || entry.data == null
            || entry.format == null
            || entry.key == null
            || entry.key.renderType == null) {
            return null;
         }
         double effCamX = callCamX + (double)callPose.m30() - (double)entry.x;
         double effCamY = callCamY + (double)callPose.m31() - (double)entry.y;
         double effCamZ = callCamZ + (double)callPose.m32() - (double)entry.z;
         out.add(new ReadySnapshot(entry.key.renderType, entry.format, entry.vertexCount, entry.data, effCamX, effCamY, effCamZ));
      }
      return out;
   }

   public record ReadySnapshot(
      RenderType renderType,
      VertexFormat format,
      int vertexCount,
      byte[] data,
      double camX,
      double camY,
      double camZ
   ) {
   }

   public static final class Hint {
      private static final int MAX = 4;
      final VertexReplay.Key[] keys = new VertexReplay.Key[MAX];
      final VertexReplay.Entry[] entries = new VertexReplay.Entry[MAX];
      int size;

      int find(Object source, @Nullable Object model, RenderType renderType, int light, int overlay, int tint, int @Nullable [] tints, Pose pose) {
         int sv = source instanceof SubmitHolder sh ? sh.aeterna$poseVersion() : 0;
         State skull = source instanceof State s ? s : null;
         for (int i = 0; i < this.size; i++) {
            if (this.keys[i].matches(source, sv, skull, model, renderType, light, overlay, tint, tints, pose)) {
               return i;
            }
         }

         return -1;
      }

      void clear() {
         Arrays.fill(this.keys, null);
         Arrays.fill(this.entries, null);
         this.size = 0;
      }

      void add(VertexReplay.Key key, VertexReplay.Entry entry) {
         if (this.size < MAX) {
            this.keys[this.size] = key;
            this.entries[this.size] = entry;
            this.size++;
         }
      }
   }

   private static final class Key {
      private Object source;
      private boolean isSkull;
      private float skullAnim;
      private float skullYRot;
      private float skullXRot;
      private int sourceVersion;
      private @Nullable Object model;
      private RenderType renderType;
      private int light;
      private int overlay;
      private int tint;
      private int @Nullable [] tints;
      private final float[] linear = new float[18];
      private int hash;

      Key() {
      }

      void set(Object source, @Nullable Object model, RenderType renderType, int light, int overlay, int tint, int @Nullable [] tints, Pose pose) {
         int sv;
         int h;
         if (source instanceof State skull) {
            this.source = skull.getClass();
            this.isSkull = true;
            this.skullAnim = skull.animationPos;
            this.skullYRot = skull.yRot;
            this.skullXRot = skull.xRot;
            sv = 0;
            h = skullHash(this.skullAnim, this.skullYRot, this.skullXRot);
         } else {
            this.source = source;
            this.isSkull = false;
            sv = source instanceof SubmitHolder sh ? sh.aeterna$poseVersion() : 0;
            h = fastHash(source);
         }
         this.sourceVersion = sv;
         this.model = model;
         this.renderType = renderType;
         this.light = light;
         this.overlay = overlay;
         this.tint = tint;
         this.tints = tints;
         Matrix4f m = pose.pose();
         Matrix3f n = pose.normal();
         float[] l = this.linear;
         l[0] = m.m00();
         l[1] = m.m01();
         l[2] = m.m02();
         l[3] = m.m10();
         l[4] = m.m11();
         l[5] = m.m12();
         l[6] = m.m20();
         l[7] = m.m21();
         l[8] = m.m22();
         l[9] = n.m00();
         l[10] = n.m01();
         l[11] = n.m02();
         l[12] = n.m10();
         l[13] = n.m11();
         l[14] = n.m12();
         l[15] = n.m20();
         l[16] = n.m21();
         l[17] = n.m22();
         h = 31 * h + sv;
         h = 31 * h + (model == null ? 0 : fastHash(model));
         h = 31 * h + fastHash(renderType);
         h = 31 * h + light;
         h = 31 * h + overlay;
         h = 31 * h + tint;
         int tintHash = 0;
         if (tints != null) {
            int len = tints.length;
            if (len == 0) {
               tintHash = 1;
            } else if (len == 1) {
               tintHash = 31 + tints[0];
            } else {
               tintHash = 1;
               for (int i = 0; i < len; i++) {
                  tintHash = 31 * tintHash + tints[i];
               }
            }
         }
         h = 31 * h + tintHash;

         for (int i = 0; i < 18; i++) {
            h = 31 * h + Float.floatToIntBits(l[i]);
         }

         this.hash = h;
      }

      VertexReplay.Key copy() {
         VertexReplay.Key clone = new VertexReplay.Key();
         this.copyInto(clone);
         return clone;
      }

      void copyInto(VertexReplay.Key dst) {
         dst.source = this.source;
         dst.isSkull = this.isSkull;
         dst.skullAnim = this.skullAnim;
         dst.skullYRot = this.skullYRot;
         dst.skullXRot = this.skullXRot;
         dst.sourceVersion = this.sourceVersion;
         dst.model = this.model;
         dst.renderType = this.renderType;
         dst.light = this.light;
         dst.overlay = this.overlay;
         dst.tint = this.tint;
         dst.tints = this.tints == null || this.tints.length == 0 ? this.tints : this.tints.clone();
         System.arraycopy(this.linear, 0, dst.linear, 0, 18);
         dst.hash = this.hash;
      }

      void clearRefs() {
         this.source = null;
         this.isSkull = false;
         this.model = null;
         this.renderType = null;
         this.tints = null;
      }

      @Override
      public int hashCode() {
         return this.hash;
      }

      boolean matches(
         Object source, int sv, @Nullable State skull, @Nullable Object model, RenderType renderType, int light, int overlay, int tint, int @Nullable [] tints, Pose pose
      ) {
         if (this.sourceVersion != sv
            || this.model != model
            || this.renderType != renderType
            || this.light != light
            || this.overlay != overlay
            || this.tint != tint) {
            return false;
         }

         if (this.isSkull) {
            if (skull == null
               || this.source != skull.getClass()
               || this.skullAnim != skull.animationPos
               || this.skullYRot != skull.yRot
               || this.skullXRot != skull.xRot) {
               return false;
            }
         } else if (this.source != source && !(this.source instanceof Float && this.source.equals(source))) {
            return false;
         }

         if (!sameTints(this.tints, tints)) {
            return false;
         }

         Matrix4f m = pose.pose();
         float[] l = this.linear;
         if (l[0] != m.m00()
            || l[1] != m.m01()
            || l[2] != m.m02()
            || l[3] != m.m10()
            || l[4] != m.m11()
            || l[5] != m.m12()
            || l[6] != m.m20()
            || l[7] != m.m21()
            || l[8] != m.m22()) {
            return false;
         }

         Matrix3f n = pose.normal();
         return l[9] == n.m00()
            && l[10] == n.m01()
            && l[11] == n.m02()
            && l[12] == n.m10()
            && l[13] == n.m11()
            && l[14] == n.m12()
            && l[15] == n.m20()
            && l[16] == n.m21()
            && l[17] == n.m22();
      }

      @Override
      public boolean equals(Object o) {
         if (!(o instanceof VertexReplay.Key k)
            || k.hash != this.hash
            || k.isSkull != this.isSkull
            || k.sourceVersion != this.sourceVersion
            || k.model != this.model
            || k.renderType != this.renderType
            || k.light != this.light
            || k.overlay != this.overlay
            || k.tint != this.tint) {
            return false;
         }
         if (this.isSkull) {
            if (k.source != this.source || k.skullAnim != this.skullAnim || k.skullYRot != this.skullYRot || k.skullXRot != this.skullXRot) {
               return false;
            }
         } else if (k.source != this.source && !(this.source instanceof Float && this.source.equals(k.source))) {
            return false;
         }
         return sameTints(k.tints, this.tints) && Arrays.equals(k.linear, this.linear);
      }
   }

   enum Status {
      SEEN,
      CHECKING,
      READY,
      ANIMATED;
   }
}
