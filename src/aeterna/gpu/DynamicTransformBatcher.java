package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.util.Arrays;
import net.minecraft.client.renderer.DynamicGpuData;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Batches DynamicTransforms UBO uploads per retained render phase into a single
 * DynamicGpuData.writeTransforms(...) call so RenderPearl/Vulkan maps and flushes
 * the staging ring once per phase instead of once per draw (eliminating 100-350
 * map/unmap calls per frame in worldSubmit).
 */
public final class DynamicTransformBatcher {
   private static final Vector4fc WHITE = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
   private static final Vector3fc NO_OFFSET = new Vector3f(0.0F, 0.0F, 0.0F);
   private static final Matrix4fc IDENTITY_TEX = new Matrix4f();
   private static final GpuBufferSlice[] EMPTY_SLICES = new GpuBufferSlice[0];

   private static DynamicGpuData.Transform[] staging = new DynamicGpuData.Transform[64];
   private static int count;

   private DynamicTransformBatcher() {
   }

   public static void begin() {
      count = 0;
   }

   public static int add(Matrix4fc modelView) {
      int idx = count++;
      if (idx >= staging.length) {
         staging = Arrays.copyOf(staging, staging.length << 1);
      }
      staging[idx] = new DynamicGpuData.Transform(modelView, WHITE, NO_OFFSET, IDENTITY_TEX);
      return idx;
   }

   public static GpuBufferSlice[] upload() {
      int n = count;
      count = 0;
      if (n <= 0) {
         return EMPTY_SLICES;
      }
      if (n == 1) {
         DynamicGpuData.Transform single = staging[0];
         staging[0] = null;
         return new GpuBufferSlice[]{RenderSystem.getDynamicUniforms().writeTransform(single)};
      }
      DynamicGpuData.Transform[] exact = Arrays.copyOf(staging, n);
      Arrays.fill(staging, 0, n, null);
      return RenderSystem.getDynamicUniforms().writeTransforms(exact);
   }
}
