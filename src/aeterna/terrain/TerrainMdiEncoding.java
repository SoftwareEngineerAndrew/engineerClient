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
}
