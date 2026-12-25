package io.github.aeterna.terrain;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.jspecify.annotations.Nullable;

/**
 * Audit B2/B3: everything a terrain MDI pass will bind is checked BEFORE its first draw, so a pass is either fully MDI or fully
 * Sodium's. The checks are the ones RenderPearl's FrontendRenderPass / Vulkan backend would otherwise fail on mid-pass (closed or
 * null buffers, missing usage bits, unaligned / out-of-range indirect slices, closed pipeline or textures). Pure: no device needed,
 * so the rules are pinned headless. Returns -1 when fine, else a TerrainDrawStats reason (detail in {@link #lastDetail}).
 */
public final class TerrainMdiValidation {
   private TerrainMdiValidation() {
   }

   /** Detail of the last failed check (a constant string: no allocation on the hot path). */
   public static String lastDetail = "-";

   public static int pipeline(@Nullable CompiledRenderPipeline compiled) {
      if (compiled == null || compiled.isClosed()) {
         lastDetail = "compiled twin pipeline null/closed";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      return -1;
   }

   /** u_Globals / u_SectionTimeInfo / the shared quad index buffer / u_LightTex / u_BlockTex as DefaultChunkRenderer.render binds them. */
   public static int passBindings(@Nullable GpuBuffer uniformBuffer, @Nullable GpuBuffer sectionTimeInfo, boolean indexed,
                                  @Nullable GpuBuffer sharedIndex, @Nullable GpuTextureView lightmap, @Nullable GpuTextureView atlas) {
      if (uniformBuffer == null || uniformBuffer.isClosed() || (uniformBuffer.usage() & GpuBuffer.USAGE_UNIFORM) == 0) {
         lastDetail = "u_Globals buffer null/closed/not uniform";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      if (sectionTimeInfo == null || sectionTimeInfo.isClosed() || (sectionTimeInfo.usage() & GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER) == 0) {
         lastDetail = "u_SectionTimeInfo null/closed/not texel";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      if (!indexed) {
         if (sharedIndex == null) {
            lastDetail = "shared index buffer null";
            return TerrainDrawStats.R_NO_SHARED_INDEX;
         }
         int r = indexBuffer(sharedIndex, "shared index buffer");
         if (r >= 0) {
            return r;
         }
      }
      if (lightmap == null || lightmap.isClosed()) {
         lastDetail = "u_LightTex view null/closed";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      if (atlas == null || atlas.isClosed()) {
         lastDetail = "u_BlockTex view null/closed";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      return -1;
   }

   public static int geometry(@Nullable GpuBuffer geometry) {
      if (geometry == null || geometry.isClosed() || (geometry.usage() & GpuBuffer.USAGE_VERTEX) == 0) {
         lastDetail = "region geometry buffer null/closed/not vertex";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      return -1;
   }

   /** B3: an indexed translucent region must have its own index buffer (Sodium binds resources.getIndexBuffer() per region). */
   public static int regionIndex(@Nullable GpuBuffer index) {
      if (index == null) {
         lastDetail = "region index buffer null (indexed translucent)";
         return TerrainDrawStats.R_NO_REGION_INDEX;
      }
      return indexBuffer(index, "region index buffer");
   }

   private static int indexBuffer(GpuBuffer index, String what) {
      if (index.isClosed() || (index.usage() & GpuBuffer.USAGE_INDEX) == 0) {
         lastDetail = what + " closed/not index";
         return TerrainDrawStats.R_INVALID_BINDING;
      }
      return -1;
   }

   /** An indirect slice [offset, offset + count * 20) of {@code buffer}: indirect usage, 4-byte aligned, in range (FrontendRenderPass rules). */
   public static int indirectSlice(@Nullable GpuBuffer buffer, long offset, int count, int reasonOnFail) {
      if (buffer == null || buffer.isClosed() || (buffer.usage() & GpuBuffer.USAGE_INDIRECT_PARAMETERS) == 0) {
         lastDetail = "indirect buffer null/closed/no indirect usage";
         return reasonOnFail;
      }
      if (offset < 0L || (offset & 3L) != 0L || count <= 0 || offset + (long)count * TerrainMdiEncoding.CMD_BYTES > buffer.size()) {
         lastDetail = "indirect slice out of range/misaligned";
         return reasonOnFail;
      }
      return -1;
   }

   /** The direct encoding's region table texel buffer. */
   public static int table(@Nullable GpuBuffer table, int maxId) {
      if (table == null || table.isClosed() || (table.usage() & GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER) == 0) {
         lastDetail = "region table null/closed/not texel";
         return TerrainDrawStats.R_DIRECT_TABLE;
      }
      if ((long)(maxId + 1) * TerrainMdiEncoding.TABLE_ENTRY_BYTES > table.size()) {
         lastDetail = "region table smaller than the largest region id";
         return TerrainDrawStats.R_DIRECT_TABLE;
      }
      return -1;
   }
}
