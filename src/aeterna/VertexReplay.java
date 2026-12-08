package io.github.aeterna;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.*;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.mixin.*;
import io.github.aeterna.residency.SkullBlockResident;
import java.lang.invoke.*;
import java.nio.ByteOrder;
import java.util.*;
import net.minecraft.client.model.object.skull.SkullModelBase.State;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.Unit;
import java.lang.Math;
import org.joml.*;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

public final class VertexReplay {
   private static final float POSITION_TOLERANCE = 1.0E-4F;
   private static final int MAX_POOL = 512;
   public static long replayed, built;
   private static final HashMap<Key, Entry> entries = new HashMap<>(4096);
   private static HashMap<Key, Entry> prevSeen = new HashMap<>(1024), currSeen = new HashMap<>(1024);
   private static final Entry LRU_HEAD = new Entry();
   private static final ArrayDeque<Entry> ENTRY_POOL = new ArrayDeque<>(MAX_POOL);
   private static final Key LOOKUP_KEY = new Key();
   private static int frame, lastPositionOffset, captureBefore;
   private static final boolean DEBUG_HINT = Boolean.getBoolean("aeterna.debugHint");
   private static long hintHits, hintWrong;
   private static final VarHandle FLOATS = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.nativeOrder());
   private static final Map<VertexFormat, int[]> USED_RANGES = new IdentityHashMap<>();
   private static final Map<VertexFormat, Integer> POSITION_OFFSETS = new IdentityHashMap<>();
   private static @Nullable VertexFormat lastRangesFormat, lastPositionFormat;
   private static int @Nullable [] lastRanges;
   public static @Nullable Hint pending;
   public static @Nullable SkullBlockResident pendingSkull;

   private static @Nullable Entry captureEntry;
   private static @Nullable Key captureKey;
   private static @Nullable BufferBuilderAccessor captureBuffer;
   private static @Nullable SkullBlockResident captureSkull;
   private static float captureX, captureY, captureZ;

   private VertexReplay() {}

   public static void newFrame() {
      frame++;
      if (!NameTagReplay.IFAST_LOADED) NameTagReplay.noteDirectWrite();
      if (DEBUG_HINT && frame % 600 == 0) Aeterna.LOG.info("Vertex hints: {} hits, {} disagree with the normal lookup; {} replayed, {} built", hintHits, hintWrong, replayed, built);
      HashMap<Key, Entry> nextCurr = prevSeen; prevSeen = currSeen; currSeen = nextCurr;
      if (!currSeen.isEmpty()) { for (Entry e : currSeen.values()) poolIfUnused(e); currSeen.clear(); }
      for (Entry e = LRU_HEAD.lruNext, next; e != LRU_HEAD && e.lastFrame < frame - 1; e = next) {
         next = e.lruNext; unlinkLru(e); entries.remove(e.key); poolIfUnused(e);
      }
   }

   private static void poolIfUnused(Entry e) { if (!e.hasHint && ENTRY_POOL.size() < MAX_POOL) { e.releaseToPool(); ENTRY_POOL.push(e); } }
   public static void clear() { entries.clear(); LRU_HEAD.lruNext = LRU_HEAD.lruPrev = LRU_HEAD; prevSeen.clear(); currSeen.clear(); ENTRY_POOL.clear(); }

   private static void linkLruTail(Entry e) {
      e.inEntries = true; Entry tail = LRU_HEAD.lruPrev; e.lruPrev = tail; e.lruNext = LRU_HEAD; tail.lruNext = e; LRU_HEAD.lruPrev = e;
   }
   private static void unlinkLru(Entry e) { e.lruPrev.lruNext = e.lruNext; e.lruNext.lruPrev = e.lruPrev; e.lruPrev = e.lruNext = null; e.inEntries = false; }
   private static void promoteSeenEntry(Key key, Entry entry) { entry.inSeen = false; entries.put(key, entry); linkLruTail(entry); }

   public static boolean beginModel(Object renderer, Submit<?> submit) {
      captureEntry = null; captureSkull = null;
      if (!Aeterna.enabled || !Aeterna.vertexReplay || ItemGpuBatchManager.isCapturing() || submit.uvMapping() != null || submit.sheetedDecalPose() != null) return false;
      HintHolder hh = (HintHolder)(Object)submit; Hint hint = hh.aeterna$hint();
      if (isAnimatedHint(hint)) return false;
      SkullBlockResident skull = hh.aeterna$skull();
      if (hint == null && skull == null && Aeterna.submitReplay && ModCompat.HAS_BLOCK_ENTITY_MESHING_MOD) return false;
      Object st = submit.state();
      if (!(st == Unit.INSTANCE || st instanceof Float || st instanceof State || (st instanceof SubmitHolder sh && sh.aeterna$staticPose()))) return false;
      captureSkull = skull;
      return beginDraw((RenderTypeFeatureRendererInvoker)renderer, submit.renderType(), st, submit.model(),
         submit.lightCoords(), submit.overlayCoords(), submit.tintedColor(), null, submit.pose(), hint);
   }

   public static boolean beginBlockModel(Object renderer, net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit submit) {
      captureEntry = null; captureSkull = null;
      if (!Aeterna.enabled || !Aeterna.vertexReplay || submit.sheetedDecalPose() != null || submit.modelParts().isEmpty()) return false;
      return beginDraw((RenderTypeFeatureRendererInvoker)renderer, submit.renderType(), submit.modelParts(), null,
         submit.lightCoords(), submit.overlayCoords(), submit.tintColor(), submit.tintLayers(), submit.pose(), ((HintHolder)(Object)submit).aeterna$hint());
   }

   public static boolean beginItem(Object renderer, net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit submit) {
      captureEntry = null; captureSkull = null;
      if (!Aeterna.enabled || !Aeterna.vertexReplay || ItemGpuBatchManager.isCapturing()) return false;
      Hint hint = ((HintHolder)(Object)submit).aeterna$hint();
      if ((hint == null && Aeterna.submitReplay) || isAnimatedHint(hint)) return false;
      List<BakedQuad> quads = submit.quads();
      if (quads.isEmpty() || submit.foilType() == FoilType.SPECIAL) return false;
      RenderType renderType = ItemGpuBatchManager.resolveUniformItemRenderType(quads, submit.foilType() == FoilType.STANDARD);
      return renderType != null && beginDraw((RenderTypeFeatureRendererInvoker)renderer, renderType, quads, null,
         submit.lightCoords(), submit.overlayCoords(), 0, submit.tintLayers(), submit.pose(), hint);
   }

   private static boolean beginDraw(RenderTypeFeatureRendererInvoker renderer, RenderType renderType, Object source,
      @Nullable Object model, int light, int overlay, int tint, int @Nullable [] tints, Pose pose, @Nullable Hint hint) {
      if (renderType.primitiveTopology() != PrimitiveTopology.QUADS) return false;
      int slot = hint == null ? -1 : hint.find(source, model, renderType, light, overlay, tint, tints, pose);
      Key key; Entry entry;
      if (slot >= 0) {
         key = hint.keys[slot]; entry = hint.entries[slot];
         if (entry.lastFrame >= frame - 1 && entry.inSeen) { (entry.seenFrame == frame ? currSeen : prevSeen).remove(key); promoteSeenEntry(key, entry); }
         if (entry.lastFrame < frame - 1) LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
         else if (DEBUG_HINT) {
            hintHits++; LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
            if (!LOOKUP_KEY.equals(key) || entries.get(LOOKUP_KEY) != entry) hintWrong++;
         }
      } else {
         LOOKUP_KEY.set(source, model, renderType, light, overlay, tint, tints, pose);
         entry = entries.get(LOOKUP_KEY);
         if (entry != null && entry.lastFrame < frame - 1) { if (entry.inEntries) unlinkLru(entry); entries.remove(LOOKUP_KEY); entry = null; }
         if (entry == null) {
            entry = prevSeen.remove(LOOKUP_KEY);
            if (entry == null) entry = currSeen.remove(LOOKUP_KEY);
            if (entry != null) promoteSeenEntry(entry.key, entry);
         }
         key = entry != null ? entry.key : null;
      }

      if (entry != null && entry.lastFrame >= frame - 1) {
         if (slot < 0 && hint != null) { entry.hasHint = true; hint.add(entry.key, entry); }
         if (entry.inEntries && entry.lastFrame != frame && LRU_HEAD.lruPrev != entry) { unlinkLru(entry); linkLruTail(entry); }
         entry.lastFrame = frame;
         if (entry.status == Status.ANIMATED) { built++; return false; }

         Matrix4f matrix = pose.pose(); float x = matrix.m30(), y = matrix.m31(), z = matrix.m32();
         if (renderer.aeterna$getVertexBuilder(renderType) instanceof BufferBuilder builder) {
            BufferBuilderAccessor buffer = (BufferBuilderAccessor)builder;
            if (!buffer.aeterna$building()) { built++; return false; }
            if (entry.status == Status.READY && entry.format == buffer.aeterna$format() && !StateVerifier.active) {
               replay(buffer, entry.data, entry.vertexCount, entry.positionOffset, x - entry.x, y - entry.y, z - entry.z);
               replayed++;
               SkullBlockResident skull = captureSkull; captureSkull = null;
               if (skull != null && entry.key != null && entry.key.renderType != null) {
                  tryPromoteSkull(skull, entry.key.renderType, entry.format, entry.vertexCount, entry.data,
                     SpatialVisibilityCache.camX() + (double)x - (double)entry.x,
                     SpatialVisibilityCache.camY() + (double)y - (double)entry.y,
                     SpatialVisibilityCache.camZ() + (double)z - (double)entry.z);
               }
               return true;
            }
            built++; captureEntry = entry; captureKey = key; captureBuffer = buffer;
            captureBefore = buffer.aeterna$vertices(); captureX = x; captureY = y; captureZ = z;
            return false;
         }
         built++; return false;
      }

      entry = ENTRY_POOL.pollFirst();
      if (entry == null) entry = new Entry(LOOKUP_KEY.copy(), frame); else { LOOKUP_KEY.copyInto(entry.key); entry.reset(frame); }
      currSeen.put(entry.key, entry);
      if (slot >= 0) { entry.hasHint = true; hint.entries[slot] = entry; hint.keys[slot] = entry.key; }
      else if (hint != null) { entry.hasHint = true; hint.add(entry.key, entry); }
      built++; return false;
   }

   public static void endCapture() {
      Entry entry = captureEntry; SkullBlockResident skull = captureSkull; captureSkull = null;
      if (entry == null) return;
      BufferBuilderAccessor buffer = captureBuffer; Key key = captureKey;
      captureEntry = null; captureBuffer = null; captureKey = null;

      int count = buffer.aeterna$vertices() - captureBefore;
      byte[] data = count > 0 && buffer.aeterna$elementsToFill() == 0 ? new byte[count * buffer.aeterna$vertexSize()] : null;
      if (data == null) { entry.status = Status.ANIMATED; entry.data = null; entry.format = null; return; }
      copyLast(buffer, count, data, 0);

      VertexFormat format = buffer.aeterna$format();
      float dx = captureX - entry.x, dy = captureY - entry.y, dz = captureZ - entry.z;
      boolean same = entry.data != null && entry.format == format && entry.vertexCount == count && entry.nonPositionRanges != null
         && sameVertices(entry.data, data, entry.vertexSize, entry.positionOffset, entry.nonPositionRanges, count, dx, dy, dz);
      if (entry.status == Status.READY) { Entry was = entry; StateVerifier.checkVertices("replayed vertices", same, () -> describe(key, was, data, format, count, dx, dy, dz)); }
      Status nextStatus = nextStatus(entry.status, same);
      entry.status = nextStatus;
      if (nextStatus == Status.ANIMATED) { entry.data = null; entry.format = null; entry.vertexSize = 0; entry.nonPositionRanges = null; return; }

      int posOff = positionOffset(format);
      entry.data = data; entry.vertexCount = count; entry.format = format;
      entry.vertexSize = format.getVertexSize(); entry.positionOffset = posOff; entry.nonPositionRanges = nonPositionRanges(format, posOff);
      entry.x = captureX; entry.y = captureY; entry.z = captureZ;
      entry.captureCamX = SpatialVisibilityCache.camX(); entry.captureCamY = SpatialVisibilityCache.camY(); entry.captureCamZ = SpatialVisibilityCache.camZ();
      if (nextStatus == Status.READY && skull != null) tryPromoteSkull(skull, key.renderType, format, count, data, entry.captureCamX, entry.captureCamY, entry.captureCamZ);
   }

   private static void tryPromoteSkull(SkullBlockResident skull, RenderType rt, VertexFormat fmt, int count, byte[] data, double cx, double cy, double cz) {
      if (Aeterna.gpuRetained && skull.mode != SkullBlockResident.Mode.RETAINED_GPU && ModCompat.shouldRetainSkullBlock(skull.skull)) {
         skull.tryPromoteFromVertexEntry(rt, rt.primitiveTopology(), fmt, count, data, cx, cy, cz);
      }
   }

   static Status nextStatus(Status cur, boolean same) { return same ? Status.READY : (cur == Status.SEEN ? Status.CHECKING : Status.ANIMATED); }

   static void copyLinear9(Matrix4fc m, float[] l) {
      l[0] = m.m00(); l[1] = m.m01(); l[2] = m.m02(); l[3] = m.m10(); l[4] = m.m11(); l[5] = m.m12(); l[6] = m.m20(); l[7] = m.m21(); l[8] = m.m22();
   }
   static boolean sameLinear9(float[] l, Matrix4fc m) {
      return l[0] == m.m00() && l[1] == m.m01() && l[2] == m.m02() && l[3] == m.m10() && l[4] == m.m11() && l[5] == m.m12() && l[6] == m.m20() && l[7] == m.m21() && l[8] == m.m22();
   }

   public static void copyLast(BufferBuilderAccessor buffer, int count, byte[] data, int offset) {
      int size = buffer.aeterna$vertexSize();
      MemoryUtil.memCopy(buffer.aeterna$vertexPointer() - (long)(count - 1) * size, data, offset, count * size);
   }

   private static long reserveAndCopy(BufferBuilderAccessor buffer, byte[] data, int count, int size) {
      int totalBytes = count * size; long target = buffer.aeterna$buffer().reserve(totalBytes);
      MemoryUtil.memCopy(data, target, 0, totalBytes); return target;
   }

   private static void finishReplay(BufferBuilderAccessor buffer, long target, int count, int size) {
      buffer.aeterna$setVertices(buffer.aeterna$vertices() + count);
      buffer.aeterna$setVertexPointer(target + (long)(count - 1) * size);
      buffer.aeterna$setElementsToFill(0);
   }

   static void replay(BufferBuilderAccessor buffer, byte[] data, int count, int posOffset, float dx, float dy, float dz) {
      int size = buffer.aeterna$vertexSize(); long target = reserveAndCopy(buffer, data, count, size);
      if (dx != 0.0F || dy != 0.0F || dz != 0.0F) {
         for (long i = 0, p = target + posOffset; i < count; i++, p += size) {
            MemoryUtil.memPutFloat(p, MemoryUtil.memGetFloat(p) + dx);
            MemoryUtil.memPutFloat(p + 4L, MemoryUtil.memGetFloat(p + 4L) + dy);
            MemoryUtil.memPutFloat(p + 8L, MemoryUtil.memGetFloat(p + 8L) + dz);
         }
      }
      finishReplay(buffer, target, count, size);
   }

   static void replayTransformed(BufferBuilderAccessor buffer, byte[] data, int count, int posOffset,
      float ox, float oy, float oz, Matrix3f d, float nx, float ny, float nz) {
      int size = buffer.aeterna$vertexSize(); long target = reserveAndCopy(buffer, data, count, size);
      float p00 = d.m00, p01 = d.m01, p02 = d.m02, p10 = d.m10, p11 = d.m11, p12 = d.m12, p20 = d.m20, p21 = d.m21, p22 = d.m22;
      for (long i = 0, p = target + posOffset; i < count; i++, p += size) {
         float vx = MemoryUtil.memGetFloat(p) - ox, vy = MemoryUtil.memGetFloat(p + 4L) - oy, vz = MemoryUtil.memGetFloat(p + 8L) - oz;
         MemoryUtil.memPutFloat(p, p00 * vx + p10 * vy + p20 * vz + nx);
         MemoryUtil.memPutFloat(p + 4L, p01 * vx + p11 * vy + p21 * vz + ny);
         MemoryUtil.memPutFloat(p + 8L, p02 * vx + p12 * vy + p22 * vz + nz);
      }
      finishReplay(buffer, target, count, size);
   }

   public static boolean sameVertices(byte[] a, byte[] b, VertexFormat format, int count, float dx, float dy, float dz) {
      int pos = positionOffset(format);
      return sameVertices(a, b, format.getVertexSize(), pos, nonPositionRanges(format, pos), count, dx, dy, dz);
   }

   public static boolean sameVertices(byte[] a, byte[] b, int size, int position, int[] ranges, int count, float dx, float dy, float dz) {
      if (dx == 0.0F && dy == 0.0F && dz == 0.0F && Arrays.equals(a, 0, count * size, b, 0, count * size)) return true;
      for (int i = 0; i < count; i++) {
         int v = i * size, px = v + position;
         if (Math.abs((float)FLOATS.get(a, px) + dx - (float)FLOATS.get(b, px)) > POSITION_TOLERANCE
            || Math.abs((float)FLOATS.get(a, px + 4) + dy - (float)FLOATS.get(b, px + 4)) > POSITION_TOLERANCE
            || Math.abs((float)FLOATS.get(a, px + 8) + dz - (float)FLOATS.get(b, px + 8)) > POSITION_TOLERANCE) return false;
         for (int r = 0; r < ranges.length; r += 2) if (!Arrays.equals(a, v + ranges[r], v + ranges[r + 1], b, v + ranges[r], v + ranges[r + 1])) return false;
      }
      return true;
   }

   private static int[] nonPositionRanges(VertexFormat format, int position) {
      if (format == lastRangesFormat && lastRanges != null) return lastRanges;
      int[] ranges = USED_RANGES.computeIfAbsent(format, f -> {
         int size = f.getVertexSize(); boolean[] used = new boolean[size];
         for (VertexFormatElement el : f.getElements()) {
            int bytes = el.name().equals("Normal") ? 3 : el.format().blockSize();
            for (int o = el.offset(), end = Math.min(size, o + bytes); o < end; o++) if (o < position || o >= position + 12) used[o] = true;
         }
         int[] tmp = new int[size]; int idx = 0, start = -1;
         for (int o = 0; o < size; o++) {
            if (used[o] && start < 0) start = o;
            else if (!used[o] && start >= 0) { tmp[idx++] = start; tmp[idx++] = o; start = -1; }
         }
         if (start >= 0) { tmp[idx++] = start; tmp[idx++] = size; }
         return Arrays.copyOf(tmp, idx);
      });
      lastRangesFormat = format; lastRanges = ranges;
      return ranges;
   }

   private static String describe(@Nullable Key key, Entry entry, byte[] fresh, VertexFormat format, int count, float dx, float dy, float dz) {
      StringBuilder out = new StringBuilder().append(key == null ? "?" : key.source.getClass().getSimpleName())
         .append(" model ").append(key == null || key.model == null ? "-" : key.model.getClass().getSimpleName())
         .append(" type ").append(key == null ? "-" : key.renderType)
         .append(" vertices ").append(entry.vertexCount).append(" -> ").append(count)
         .append(" format same ").append(entry.format == format).append(" shift ").append(dx).append(',').append(dy).append(',').append(dz);
      if (entry.data != null && entry.format == format && entry.vertexCount == count) {
         int size = format.getVertexSize(), pos = positionOffset(format); byte[] pa = entry.data; int[] ranges = nonPositionRanges(format, pos);
         for (int i = 0; i < count; i++) {
            int v = i * size;
            for (int ax = 0; ax < 3; ax++) {
               int o = pos + ax * 4; float a = (float)FLOATS.get(pa, v + o), b = (float)FLOATS.get(fresh, v + o), d = ax == 0 ? dx : (ax == 1 ? dy : dz);
               if (Math.abs(a + d - b) > POSITION_TOLERANCE) return out.append(" first difference at vertex ").append(i).append(" position byte ").append(o).append(": ").append(a).append(" vs ").append(b).toString();
            }
            for (int r = 0; r < ranges.length; r += 2) for (int o = ranges[r]; o < ranges[r + 1]; o++) {
               if (pa[v + o] != fresh[v + o]) return out.append(" first difference at vertex ").append(i).append(" byte ").append(o).append(": ").append(pa[v + o]).append(" vs ").append(fresh[v + o]).toString();
            }
         }
      }
      return out.toString();
   }

   public static int positionOffset(VertexFormat format) {
      if (format != lastPositionFormat) {
         lastPositionOffset = POSITION_OFFSETS.computeIfAbsent(format, f -> { var e = f.getElement("Position"); return e == null ? 0 : e.offset(); });
         lastPositionFormat = format;
      }
      return lastPositionOffset;
   }
   public static int normalOffset(VertexFormat format) { var e = format.getElement("Normal"); return e == null ? -1 : e.offset(); }
   private static int fastHash(Object o) { return o instanceof FastHashHolder h ? h.aeterna$idHash() : (o instanceof Float f ? f.hashCode() : System.identityHashCode(o)); }
   private static boolean sameTints(int @Nullable [] a, int @Nullable [] b) {
      return a == b || (a != null && b != null && a.length == b.length && (a.length == 0 || (a.length == 1 ? a[0] == b[0] : Arrays.equals(a, b))));
   }

   private static final class Entry {
      final Key key; Status status = Status.SEEN; byte @Nullable [] data;
      int vertexCount, vertexSize, positionOffset, lastFrame, seenFrame;
      @Nullable VertexFormat format; int @Nullable [] nonPositionRanges;
      float x, y, z; double captureCamX, captureCamY, captureCamZ;
      boolean inSeen = true, inEntries, hasHint; @Nullable Entry lruPrev, lruNext;

      Entry() { this.key = null; this.inSeen = false; this.lruPrev = this.lruNext = this; }
      Entry(Key key, int frame) { this.key = key; this.lastFrame = this.seenFrame = frame; }
      void reset(int frame) {
         status = Status.SEEN; data = null; vertexCount = vertexSize = positionOffset = 0; format = null; nonPositionRanges = null;
         x = y = z = 0.0F; captureCamX = captureCamY = captureCamZ = 0.0; lastFrame = seenFrame = frame;
         inSeen = true; inEntries = hasHint = false; lruPrev = lruNext = null;
      }
      void releaseToPool() { data = null; format = null; vertexSize = 0; nonPositionRanges = null; inEntries = false; lruPrev = lruNext = null; if (key != null) key.clearRefs(); }
   }

   public static boolean isAnimatedHint(@Nullable Hint hint) {
      if (hint == null) return false;
      for (int i = 0; i < hint.size; i++) if (hint.entries[i] != null && hint.entries[i].status == Status.ANIMATED) return true;
      return false;
   }

   public static @Nullable List<ReadySnapshot> readySnapshots(@Nullable Hint hint, Matrix4f callPose, double callCamX, double callCamY, double callCamZ) {
      if (hint == null || hint.size <= 0) return null;
      List<ReadySnapshot> out = new ArrayList<>(hint.size);
      for (int i = 0; i < hint.size; i++) {
         Entry e = hint.entries[i];
         if (e == null || e.status != Status.READY || e.data == null || e.format == null || e.key == null || e.key.renderType == null) return null;
         out.add(new ReadySnapshot(e.key.renderType, e.format, e.vertexCount, e.data,
            callCamX + (double)callPose.m30() - (double)e.x, callCamY + (double)callPose.m31() - (double)e.y, callCamZ + (double)callPose.m32() - (double)e.z));
      }
      return out;
   }

   public record ReadySnapshot(RenderType renderType, VertexFormat format, int vertexCount, byte[] data, double camX, double camY, double camZ) {}

   public static final class Hint {
      private static final int MAX = 4;
      final Key[] keys = new Key[MAX]; final Entry[] entries = new Entry[MAX]; int size;
      int find(Object source, @Nullable Object model, RenderType renderType, int light, int overlay, int tint, int @Nullable [] tints, Pose pose) {
         int sv = source instanceof SubmitHolder sh ? sh.aeterna$poseVersion() : 0; State skull = source instanceof State s ? s : null;
         for (int i = 0; i < size; i++) if (keys[i].matches(source, sv, skull, model, renderType, light, overlay, tint, tints, pose)) return i;
         return -1;
      }
      void add(Key key, Entry entry) { if (size < MAX) { keys[size] = key; entries[size] = entry; size++; } }
   }

   private static final class Key {
      private Object source; private boolean isSkull; private float skullAnim, skullYRot, skullXRot;
      private int sourceVersion, light, overlay, tint, hash; private @Nullable Object model; private RenderType renderType;
      private int @Nullable [] tints; private final float[] linear = new float[18];

      void set(Object source, @Nullable Object model, RenderType renderType, int light, int overlay, int tint, int @Nullable [] tints, Pose pose) {
         int sv, h;
         if (source instanceof State skull) {
            this.source = skull.getClass(); this.isSkull = true; this.skullAnim = skull.animationPos; this.skullYRot = skull.yRot; this.skullXRot = skull.xRot; sv = 0;
            h = 31 * (31 * (skullAnim == 0.0F ? 0 : Float.floatToRawIntBits(skullAnim)) + (skullYRot == 0.0F ? 0 : Float.floatToRawIntBits(skullYRot)))
               + (skullXRot == 0.0F ? 0 : Float.floatToRawIntBits(skullXRot));
         } else {
            this.source = source; this.isSkull = false; sv = source instanceof SubmitHolder sh ? sh.aeterna$poseVersion() : 0; h = fastHash(source);
         }
         this.sourceVersion = sv; this.model = model; this.renderType = renderType; this.light = light; this.overlay = overlay; this.tint = tint; this.tints = tints;
         copyLinear9(pose.pose(), linear);
         Matrix3f n = pose.normal();
         linear[9] = n.m00(); linear[10] = n.m01(); linear[11] = n.m02(); linear[12] = n.m10(); linear[13] = n.m11(); linear[14] = n.m12(); linear[15] = n.m20(); linear[16] = n.m21(); linear[17] = n.m22();
         h = 31 * (31 * (31 * (31 * (31 * (31 * h + sv) + (model == null ? 0 : fastHash(model))) + fastHash(renderType)) + light) + overlay) + tint;
         int th = tints == null ? 0 : 1; if (tints != null) for (int t : tints) th = 31 * th + t;
         h = 31 * h + th; for (int i = 0; i < 18; i++) h = 31 * h + Float.floatToIntBits(linear[i]);
         this.hash = h;
      }

      Key copy() { Key c = new Key(); copyInto(c); return c; }
      void copyInto(Key d) {
         d.source = source; d.isSkull = isSkull; d.skullAnim = skullAnim; d.skullYRot = skullYRot; d.skullXRot = skullXRot;
         d.sourceVersion = sourceVersion; d.model = model; d.renderType = renderType; d.light = light; d.overlay = overlay; d.tint = tint;
         d.tints = tints == null || tints.length == 0 ? tints : tints.clone(); System.arraycopy(linear, 0, d.linear, 0, 18); d.hash = hash;
      }
      void clearRefs() { source = null; model = null; renderType = null; tints = null; isSkull = false; }
      @Override public int hashCode() { return hash; }

      boolean matches(Object src, int sv, @Nullable State skull, @Nullable Object mdl, RenderType rt, int lt, int ov, int tnt, int @Nullable [] tnts, Pose pose) {
         if (sourceVersion != sv || model != mdl || renderType != rt || light != lt || overlay != ov || tint != tnt) return false;
         if (isSkull) { if (skull == null || source != skull.getClass() || skullAnim != skull.animationPos || skullYRot != skull.yRot || skullXRot != skull.xRot) return false; }
         else if (source != src && !(source instanceof Float && source.equals(src))) return false;
         if (!sameTints(this.tints, tnts) || !sameLinear9(linear, pose.pose())) return false;
         Matrix3f n = pose.normal();
         return linear[9] == n.m00() && linear[10] == n.m01() && linear[11] == n.m02() && linear[12] == n.m10() && linear[13] == n.m11()
            && linear[14] == n.m12() && linear[15] == n.m20() && linear[16] == n.m21() && linear[17] == n.m22();
      }

      @Override public boolean equals(Object o) {
         if (!(o instanceof Key k) || k.hash != hash || k.isSkull != isSkull || k.sourceVersion != sourceVersion
            || k.model != model || k.renderType != renderType || k.light != light || k.overlay != overlay || k.tint != tint) return false;
         if (isSkull) { if (k.source != source || k.skullAnim != skullAnim || k.skullYRot != skullYRot || k.skullXRot != skullXRot) return false; }
         else if (k.source != source && !(source instanceof Float && source.equals(k.source))) return false;
         return sameTints(k.tints, tints) && Arrays.equals(k.linear, linear);
      }
   }

   enum Status { SEEN, CHECKING, READY, ANIMATED }
}
