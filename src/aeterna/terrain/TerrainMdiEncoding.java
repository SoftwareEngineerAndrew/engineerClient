package io.github.aeterna.terrain;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkMultiDrawIndexedInfoEXT;

/**
 * Pure byte layout of the terrain multi-draw-indirect path (project K), shared by the renderer, the shadow verifier and the
 * headless tests. Nothing here touches the GPU or Sodium classes.
 *
 * Per pass the renderer writes, into one mapped ring buffer:
 *  - region pages: std140 {@code ivec4 u_RegionDrawData[PAGE_IVEC4S]} (the patched vertex shader's u_RegionDrawInfo block). Slot s of
 *    a page = 2 ivec4: [floatBits(offsetX), floatBits(offsetY), floatBits(offsetZ), currentTime] [regionId, 0, 0, 0] = exactly the
 *    20 bytes Sodium pushed as push constants per region (vec3 u_RegionOffset, int u_CurrentTime, uint u_RegionID);
 *  - VkDrawIndexedIndirectCommand records: Sodium's per-region commands, unchanged, with instanceCount 1 and firstInstance = the
 *    region's slot in its page (the shader reads gl_InstanceIndex, which includes firstInstance on Vulkan).
 */
public final class TerrainMdiEncoding {
   private TerrainMdiEncoding() {
   }

   // Vulkan spec minimum of maxUniformBufferRange (16384 bytes, guaranteed on every device): one bound page of region data.
   public static final int PAGE_BYTES = 16384;
   public static final int SLOT_BYTES = 32;
   public static final int SLOTS_PER_PAGE = PAGE_BYTES / SLOT_BYTES;
   public static final int PAGE_IVEC4S = PAGE_BYTES / 16;

   public static final int CMD_BYTES = VkDrawIndexedIndirectCommand.SIZEOF;
   public static final int SRC_MULTIDRAW_BYTES = VkMultiDrawIndexedInfoEXT.SIZEOF;

   // Source batch layouts (Sodium MultiDrawBatch subclasses on Vulkan)
   public static final int FORMAT_MULTIDRAW_EXT = 0; // VKMultiDrawBatch: VkMultiDrawIndexedInfoEXT {firstIndex, indexCount, vertexOffset}
   public static final int FORMAT_INDIRECT = 1; // VKIndirectDrawBatch: VkDrawIndexedIndirectCommand

   public static int srcStride(int format) {
      return format == FORMAT_MULTIDRAW_EXT ? SRC_MULTIDRAW_BYTES : CMD_BYTES;
   }

   public static int srcIndexCount(long src, int format, int i) {
      return format == FORMAT_MULTIDRAW_EXT
         ? MemoryUtil.memGetInt(src + (long)i * SRC_MULTIDRAW_BYTES + VkMultiDrawIndexedInfoEXT.INDEXCOUNT)
         : MemoryUtil.memGetInt(src + (long)i * CMD_BYTES + VkDrawIndexedIndirectCommand.INDEXCOUNT);
   }

   public static int srcFirstIndex(long src, int format, int i) {
      return format == FORMAT_MULTIDRAW_EXT
         ? MemoryUtil.memGetInt(src + (long)i * SRC_MULTIDRAW_BYTES + VkMultiDrawIndexedInfoEXT.FIRSTINDEX)
         : MemoryUtil.memGetInt(src + (long)i * CMD_BYTES + VkDrawIndexedIndirectCommand.FIRSTINDEX);
   }

   public static int srcVertexOffset(long src, int format, int i) {
      return format == FORMAT_MULTIDRAW_EXT
         ? MemoryUtil.memGetInt(src + (long)i * SRC_MULTIDRAW_BYTES + VkMultiDrawIndexedInfoEXT.VERTEXOFFSET)
         : MemoryUtil.memGetInt(src + (long)i * CMD_BYTES + VkDrawIndexedIndirectCommand.VERTEXOFFSET);
   }

   /**
    * Copies {@code count} Sodium commands at {@code src} (layout {@code format}) to indirect records at {@code dst}, firstInstance = slot.
    * The (indexCount, firstIndex, vertexOffset) triple is copied bit for bit: offsets in Sodium's commands are absolute within the
    * region's arena buffers, which is why regions sharing an arena can share one draw.
    */
   public static void writeCommands(long src, int format, int count, long dst, int slot) {
      if (format == FORMAT_INDIRECT) {
         MemoryUtil.memCopy(src, dst, (long)count * CMD_BYTES);
         for (int i = 0; i < count; i++) {
            long d = dst + (long)i * CMD_BYTES;
            MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.INSTANCECOUNT, 1);
            MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.FIRSTINSTANCE, slot);
         }
         return;
      }
      for (int i = 0; i < count; i++) {
         long s = src + (long)i * SRC_MULTIDRAW_BYTES;
         long d = dst + (long)i * CMD_BYTES;
         MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.INDEXCOUNT, MemoryUtil.memGetInt(s + VkMultiDrawIndexedInfoEXT.INDEXCOUNT));
         MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.INSTANCECOUNT, 1);
         MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.FIRSTINDEX, MemoryUtil.memGetInt(s + VkMultiDrawIndexedInfoEXT.FIRSTINDEX));
         MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.VERTEXOFFSET, MemoryUtil.memGetInt(s + VkMultiDrawIndexedInfoEXT.VERTEXOFFSET));
         MemoryUtil.memPutInt(d + VkDrawIndexedIndirectCommand.FIRSTINSTANCE, slot);
      }
   }

   // = DefaultChunkRenderer.render's push constants, same float conversion (getCameraTranslation: int subtraction, then int -> float)
   public static void writeSlot(long page, int slot, float x, float y, float z, int currentTime, int regionId) {
      long a = page + (long)slot * SLOT_BYTES;
      MemoryUtil.memPutInt(a, Float.floatToRawIntBits(x));
      MemoryUtil.memPutInt(a + 4L, Float.floatToRawIntBits(y));
      MemoryUtil.memPutInt(a + 8L, Float.floatToRawIntBits(z));
      MemoryUtil.memPutInt(a + 12L, currentTime);
      MemoryUtil.memPutInt(a + 16L, regionId);
      MemoryUtil.memPutInt(a + 20L, 0);
      MemoryUtil.memPutInt(a + 24L, 0);
      MemoryUtil.memPutInt(a + 28L, 0);
   }

   public static int cmdIndexCount(long cmd) {
      return MemoryUtil.memGetInt(cmd + VkDrawIndexedIndirectCommand.INDEXCOUNT);
   }

   public static int cmdInstanceCount(long cmd) {
      return MemoryUtil.memGetInt(cmd + VkDrawIndexedIndirectCommand.INSTANCECOUNT);
   }

   public static int cmdFirstIndex(long cmd) {
      return MemoryUtil.memGetInt(cmd + VkDrawIndexedIndirectCommand.FIRSTINDEX);
   }

   public static int cmdVertexOffset(long cmd) {
      return MemoryUtil.memGetInt(cmd + VkDrawIndexedIndirectCommand.VERTEXOFFSET);
   }

   public static int cmdFirstInstance(long cmd) {
      return MemoryUtil.memGetInt(cmd + VkDrawIndexedIndirectCommand.FIRSTINSTANCE);
   }

   public static long alignUp(long v, long alignment) {
      return (v + alignment - 1L) / alignment * alignment;
   }

   /** Bytes one pass needs in the ring: region pages (each aligned to the device's uniform offset alignment) then the commands. */
   public static long passBytes(int regions, int commands, int uboAlignment) {
      int pages = pages(regions);
      return (long)pages * alignUp(PAGE_BYTES, uboAlignment) + (long)commands * CMD_BYTES + uboAlignment;
   }

   public static int pages(int regions) {
      return (regions + SLOTS_PER_PAGE - 1) / SLOTS_PER_PAGE;
   }

   // split causes, = TerrainDrawStats.S_*
   public static final int SPLIT_GEOMETRY = 0;
   public static final int SPLIT_INDEX = 1;
   public static final int SPLIT_PAGE = 2;
   public static final int SPLIT_DRAW_LIMIT = 3;
   public static final int SPLIT_RING_GAP = 4; // direct encoding: next region's commands are not right after the previous ones in Sodium's ring

   /** Upper bound of {@link #plan}'s group count (size the group arrays with it). */
   public static int maxGroups(int regionCount, int commandCount, int maxDrawsPerCall) {
      return regionCount + commandCount / Math.max(1, maxDrawsPerCall) + 1;
   }

   /**
    * Groups regions (already in Sodium's draw order, region i's commands at [sum of earlier counts, + cmdCounts[i])) into draws:
    * a group is a run of consecutive regions with the same geometry buffer, the same index buffer (identity; null = shared) and the
    * same region page, at most {@code maxDrawsPerCall} commands. Only consecutive regions merge, so the concatenated groups issue
    * every command in exactly Sodium's order. Returns the group count; {@code splits[cause]} counts every group after the first.
    */
   public static int plan(int regionCount, Object[] geoms, @org.jspecify.annotations.Nullable Object[] indexes, int[] cmdCounts, int maxDrawsPerCall,
                          int[] gStart, int[] gCount, int[] gPage, Object[] gGeom, @org.jspecify.annotations.Nullable Object[] gIndex, long[] splits) {
      int groups = 0;
      int cmd = 0;
      int limit = Math.max(1, maxDrawsPerCall);
      for (int i = 0; i < regionCount; i++) {
         int page = i / SLOTS_PER_PAGE;
         int left = cmdCounts[i];
         while (left > 0) {
            int cause = -1;
            if (groups > 0) {
               int g = groups - 1;
               if (gGeom[g] != geoms[i]) {
                  cause = SPLIT_GEOMETRY;
               } else if (gIndex[g] != indexes[i]) {
                  cause = SPLIT_INDEX;
               } else if (gPage[g] != page) {
                  cause = SPLIT_PAGE;
               } else if (gCount[g] >= limit) {
                  cause = SPLIT_DRAW_LIMIT;
               }
            }
            if (groups == 0 || cause >= 0) {
               if (cause >= 0) {
                  splits[cause]++;
               }
               gStart[groups] = cmd;
               gCount[groups] = 0;
               gPage[groups] = page;
               gGeom[groups] = geoms[i];
               gIndex[groups] = indexes[i];
               groups++;
            }
            int g = groups - 1;
            int take = Math.min(left, limit - gCount[g]);
            gCount[g] += take;
            cmd += take;
            left -= take;
         }
      }
      return groups;
   }

   // ------------------------------------------------------------------------------------------------------------------------------
   // Mid-pass recovery (audit B2). Region r's commands are [sum of earlier counts, + cmdCounts[r]); a group starting at command c
   // belongs to the region holding c. Sodium's loop issues one MultiDrawBatch.draw per drawn region in the same order, so "resume at
   // region r" = suppress Sodium's first r draws. mid = the group started inside r (a draw-limit split): r's earlier commands were
   // already drawn and are drawn again (counted as a partial-region redraw).

   /** (region << 1) | mid for the region holding command {@code firstCmd}; regionCount << 1 when past the end. */
   public static int resumePoint(int firstCmd, int[] cmdCounts, int regionCount) {
      int start = 0;
      for (int r = 0; r < regionCount; r++) {
         int end = start + cmdCounts[r];
         if (firstCmd < end) {
            return r << 1 | (firstCmd > start ? 1 : 0);
         }
         start = end;
      }
      return regionCount << 1;
   }

   // ------------------------------------------------------------------------------------------------------------------------------
   // Direct encoding (audit P1). Sodium's VK_INDIRECT prepare() already copies every batch's VkDrawIndexedIndirectCommand records
   // into its own mapped "Indirect ring buffer" (VKIndirectDrawBatch.prepare -> offset). The direct MDI draws those ring slices as
   // they are. What Sodium pushed per region becomes:
   //  - firstInstance = the region's Sodium id (RenderRegion.getId, a pooled compact int that never changes while the region lives),
   //    stamped once into the batch's own command array (Sodium's put() never writes firstInstance; its constructor sets 0), so
   //    Sodium's copy carries it;
   //  - region table: a texel buffer of ivec4 per id = (originX, originY, originZ, creationTime - base), written once when the id is
   //    first drawn by that region;
   //  - per pass push constants: ivec4 (camera.intX, camera.intY, camera.intZ, now - base).
   // The shader then computes u_RegionOffset = vec3(origin - cameraInt) (the same int subtraction then int -> float as
   // DefaultChunkRenderer.getCameraTranslation), u_CurrentTime = now - creation (= Math.toIntExact(now - creationTime) for one
   // `now` per pass) and u_RegionID = gl_InstanceIndex.

   public static final int TABLE_ENTRY_BYTES = 16;
   public static final int PUSH_BYTES = 16;
   /** Vulkan spec minimum of maxTexelBufferElements (65536, guaranteed on every device): the largest region id the table can hold. */
   public static final int TABLE_MAX_ENTRIES = 65536;

   public static void writeTableEntry(long addr, int originX, int originY, int originZ, int creationRel) {
      MemoryUtil.memPutInt(addr, originX);
      MemoryUtil.memPutInt(addr + 4L, originY);
      MemoryUtil.memPutInt(addr + 8L, originZ);
      MemoryUtil.memPutInt(addr + 12L, creationRel);
   }

   public static void writePush(long addr, int camX, int camY, int camZ, int nowRel) {
      MemoryUtil.memPutInt(addr, camX);
      MemoryUtil.memPutInt(addr + 4L, camY);
      MemoryUtil.memPutInt(addr + 8L, camZ);
      MemoryUtil.memPutInt(addr + 12L, nowRel);
   }

   /** The shader's u_RegionOffset component bits from a table entry + push constants (int subtraction, then int -> float). */
   public static int directOffsetBits(int origin, int cameraInt) {
      return Float.floatToRawIntBits((float)(origin - cameraInt));
   }

   /** The shader's u_CurrentTime from push constants + table entry. */
   public static int directTime(int nowRel, int creationRel) {
      return nowRel - creationRel;
   }

   /** Sodium's push-constant float bits: DefaultChunkRenderer.getCameraTranslation(origin, cameraInt). */
   public static int sodiumOffsetBits(int origin, int cameraInt) {
      float f = origin - cameraInt;
      return Float.floatToRawIntBits(f);
   }

   /** Millis relative to the table base, or {@link Long#MIN_VALUE} when it does not fit an int (the table must rebase). */
   public static long relMillis(long millis, long base) {
      long d = millis - base;
      return d == (int)d ? d : Long.MIN_VALUE;
   }

   /** Writes firstInstance = {@code slot} into commands [from, to) of a VkDrawIndexedIndirectCommand array. */
   public static void stampFirstInstance(long pCommands, int from, int to, int slot) {
      for (int i = from; i < to; i++) {
         MemoryUtil.memPutInt(pCommands + (long)i * CMD_BYTES + VkDrawIndexedIndirectCommand.FIRSTINSTANCE, slot);
      }
   }

   /**
    * The direct encoding's draws: a group is a run of consecutive regions (Sodium's draw order) with the same geometry buffer, the same
    * index buffer (identity; null = shared) and commands that follow each other in Sodium's ring (offset[i] == previous end), at most
    * {@code maxDrawsPerCall} commands. gOffset = byte offset of the group's first command in Sodium's ring, gFirstCmd = its command
    * index in pass order (for {@link #resumePoint}). Returns the group count; {@code splits[cause]} counts every group after the first.
    */
   public static int planDirect(int regionCount, Object[] geoms, @org.jspecify.annotations.Nullable Object[] indexes, int[] cmdCounts,
                                long[] ringOffsets, int maxDrawsPerCall, long[] gOffset, int[] gCount, int[] gFirstCmd, Object[] gGeom,
                                @org.jspecify.annotations.Nullable Object[] gIndex, long[] splits) {
      int groups = 0;
      int cmd = 0;
      int limit = Math.max(1, maxDrawsPerCall);
      for (int i = 0; i < regionCount; i++) {
         int left = cmdCounts[i];
         long at = ringOffsets[i];
         while (left > 0) {
            int cause = -1;
            if (groups > 0) {
               int g = groups - 1;
               if (gGeom[g] != geoms[i]) {
                  cause = SPLIT_GEOMETRY;
               } else if (gIndex[g] != indexes[i]) {
                  cause = SPLIT_INDEX;
               } else if (gOffset[g] + (long)gCount[g] * CMD_BYTES != at) {
                  cause = SPLIT_RING_GAP;
               } else if (gCount[g] >= limit) {
                  cause = SPLIT_DRAW_LIMIT;
               }
            }
            if (groups == 0 || cause >= 0) {
               if (cause >= 0) {
                  splits[cause]++;
               }
               gOffset[groups] = at;
               gCount[groups] = 0;
               gFirstCmd[groups] = cmd;
               gGeom[groups] = geoms[i];
               gIndex[groups] = indexes[i];
               groups++;
            }
            int g = groups - 1;
            int take = Math.min(left, limit - gCount[g]);
            gCount[g] += take;
            cmd += take;
            left -= take;
            at += (long)take * CMD_BYTES;
         }
      }
      return groups;
   }
}
