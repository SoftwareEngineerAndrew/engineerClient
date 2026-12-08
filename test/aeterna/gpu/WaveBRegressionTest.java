package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.VertexReplay;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

final class WaveBRegressionTest {
   @Test
   void poolSizeClassesRoundToPowerOfTwoWithinBucketBounds() {
      assertEquals(4096, GpuRetainedPool.poolAllocSize(1));
      assertEquals(4096, GpuRetainedPool.poolAllocSize(4096));
      assertEquals(8192, GpuRetainedPool.poolAllocSize(4097));
      assertEquals(262144, GpuRetainedPool.poolAllocSize(262144));
      assertEquals(4194304, GpuRetainedPool.poolAllocSize(4000000));
      assertEquals(4194304 + 4096, GpuRetainedPool.poolAllocSize(4194305));

      assertEquals(0, GpuRetainedPool.bucketIndexForExactSize(4096));
      assertEquals(6, GpuRetainedPool.bucketIndexForExactSize(262144));
      assertEquals(10, GpuRetainedPool.bucketIndexForExactSize(4194304));
      assertEquals(-1, GpuRetainedPool.bucketIndexForExactSize(2048));
      assertEquals(-1, GpuRetainedPool.bucketIndexForExactSize(4096 * 3));
      assertEquals(-1, GpuRetainedPool.bucketIndexForExactSize(8388608));
   }

   @Test
   void rigidMeshCanonicalizesYawAndMatchesWithinFloatTolerance() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      int normalOffset = VertexReplay.normalOffset(format);

      // Canonical vertex at yaw = 0
      float baseX = 0.5F;
      float baseY = 1.25F;
      float baseZ = -0.35F;
      float baseNx = 1.0F;
      float baseNz = 0.0F;

      byte[] bytesA = makeEntityVertex(stride, posOffset, normalOffset, baseX, baseY, baseZ, baseNx, 0.0F, baseNz, 0xF000F0, 0.25F, 0.5F);
      byte[] localA = RigidGpuBatchManager.toEntityLocal(bytesA, format, 1, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0F);

      // Simulate same vertex captured on entity rotated by yaw = 137.5 deg and shifted in world
      float yawDeg = 137.5F;
      double rad = Math.toRadians(-yawDeg);
      float cos = (float)Math.cos(rad);
      float sin = (float)Math.sin(rad);
      float rotX = baseX * cos + baseZ * sin;
      float rotZ = -baseX * sin + baseZ * cos;
      float rotNx = baseNx * cos + baseNz * sin;
      float rotNz = -baseNx * sin + baseNz * cos;

      double camX = 123.456;
      double camY = 70.25;
      double camZ = -412.75;
      double entX = 130.0;
      double entY = 69.0;
      double entZ = -400.0;
      byte[] bytesB = makeEntityVertex(
         stride,
         posOffset,
         normalOffset,
         (float)(rotX + entX - camX),
         (float)(baseY + entY - camY),
         (float)(rotZ + entZ - camZ),
         rotNx,
         0.0F,
         rotNz,
         0xF000F0,
         0.25F,
         0.5F
      );
      byte[] localB = RigidGpuBatchManager.toEntityLocal(bytesB, format, 1, camX, camY, camZ, entX, entY, entZ, yawDeg);

      assertEquals(
         RigidGpuBatchManager.hashVertexAttributes(format, 1, localA),
         RigidGpuBatchManager.hashVertexAttributes(format, 1, localB)
      );
      assertTrue(RigidGpuBatchManager.matchVertexBytes(format, 1, localA, localB));

      // Different light coord must NOT match
      byte[] diffLight = makeEntityVertex(stride, posOffset, normalOffset, baseX, baseY, baseZ, baseNx, 0.0F, baseNz, 0xA000A0, 0.25F, 0.5F);
      assertFalse(RigidGpuBatchManager.matchVertexBytes(format, 1, localA, diffLight));

      // Different geometry position must NOT match
      byte[] diffPos = makeEntityVertex(stride, posOffset, normalOffset, baseX + 0.05F, baseY, baseZ, baseNx, 0.0F, baseNz, 0xF000F0, 0.25F, 0.5F);
      assertFalse(RigidGpuBatchManager.matchVertexBytes(format, 1, localA, diffPos));
   }

   @Test
   void gpuPassStateDeduplicatesSamplersAndResetsOnPipelineSwitch() {
      List<String> boundCalls = new ArrayList<>();
      RenderPass pass = (RenderPass)Proxy.newProxyInstance(
         RenderPass.class.getClassLoader(),
         new Class<?>[] {RenderPass.class},
         (proxy, method, args) -> {
            if ("setUniform".equals(method.getName()) && args != null && args.length >= 1) {
               boundCalls.add(String.valueOf(args[0]));
            } else if ("setPipeline".equals(method.getName())) {
               boundCalls.add("PIPELINE");
            }
            return null;
         }
      );

      CompiledRenderPipeline p1 = (CompiledRenderPipeline)Proxy.newProxyInstance(
         CompiledRenderPipeline.class.getClassLoader(),
         new Class<?>[] {CompiledRenderPipeline.class},
         (proxy, method, args) -> null
      );
      CompiledRenderPipeline p2 = (CompiledRenderPipeline)Proxy.newProxyInstance(
         CompiledRenderPipeline.class.getClassLoader(),
         new Class<?>[] {CompiledRenderPipeline.class},
         (proxy, method, args) -> null
      );

      GpuTextureView texA = dummyView();
      GpuTextureView texB = dummyView();
      GpuTextureView overlay = dummyView();
      GpuTextureView lightmap = dummyView();
      GpuSampler sampler = dummySampler();

      GpuPassState state = new GpuPassState();
      state.bindPipeline(pass, p1);
      state.bindSampler(pass, "Sampler0", texA, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      state.bindSampler(pass, "Sampler2", lightmap, sampler);
      assertEquals(List.of("PIPELINE", "Sampler0", "Sampler1", "Sampler2"), boundCalls);

      boundCalls.clear();
      // Switching to a second texture on the same pipeline must skip Sampler1 and Sampler2!
      state.bindPipeline(pass, p1);
      state.bindSampler(pass, "Sampler0", texB, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      state.bindSampler(pass, "Sampler2", lightmap, sampler);
      assertEquals(List.of("Sampler0"), boundCalls);

      boundCalls.clear();
      // Same Sampler0 again must skip all 3 binds!
      state.bindSampler(pass, "Sampler0", texB, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      state.bindSampler(pass, "Sampler2", lightmap, sampler);
      assertTrue(boundCalls.isEmpty());

      // Pipeline switch must clear sampler cache and rebind
      state.bindPipeline(pass, p2);
      state.bindSampler(pass, "Sampler0", texB, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      assertEquals(List.of("PIPELINE", "Sampler0", "Sampler1"), boundCalls);
   }

   @Test
   void rigidWorldEpochGuardsAgainstStaleResidentRelease() {
      int before = RigidGpuBatchManager.currentWorldEpoch();
      RigidGpuBatchManager.onWorldSwap();
      int after = RigidGpuBatchManager.currentWorldEpoch();
      assertEquals(before + 1, after);
      // Should safely no-op on null or mismatched epoch
      RigidGpuBatchManager.releaseMesh(null, before);
   }

   private static byte[] makeEntityVertex(
      int stride,
      int posOffset,
      int normalOffset,
      float x,
      float y,
      float z,
      float nx,
      float ny,
      float nz,
      int light,
      float u,
      float v
   ) {
      byte[] bytes = new byte[stride];
      ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
      buf.putFloat(posOffset, x);
      buf.putFloat(posOffset + 4, y);
      buf.putFloat(posOffset + 8, z);
      // Put deterministic color/UV/light in remaining slots around pos/normal
      if (posOffset + 16 + 8 <= stride) {
         buf.putFloat(posOffset + 16, u);
         buf.putFloat(posOffset + 20, v);
      }
      if (stride >= 32) {
         buf.putInt(stride - 8, light);
      }
      if (normalOffset >= 0) {
         bytes[normalOffset] = (byte)Math.round(Math.max(-1.0F, Math.min(1.0F, nx)) * 127.0F);
         bytes[normalOffset + 1] = (byte)Math.round(Math.max(-1.0F, Math.min(1.0F, ny)) * 127.0F);
         bytes[normalOffset + 2] = (byte)Math.round(Math.max(-1.0F, Math.min(1.0F, nz)) * 127.0F);
      }
      return bytes;
   }

   private static GpuTextureView dummyView() {
      return (GpuTextureView)Proxy.newProxyInstance(
         GpuTextureView.class.getClassLoader(),
         new Class<?>[] {GpuTextureView.class},
         (proxy, method, args) -> null
      );
   }

   private static GpuSampler dummySampler() {
      return (GpuSampler)Proxy.newProxyInstance(
         GpuSampler.class.getClassLoader(),
         new Class<?>[] {GpuSampler.class},
         (proxy, method, args) -> null
      );
   }
}
