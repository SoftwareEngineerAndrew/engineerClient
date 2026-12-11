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
   void gpuPassStateDeduplicatesSamplersAcrossPipelineSwitchUntilReset() {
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

      // N12: a pipeline switch keeps the samplers (FrontendRenderPass re-applies its stored uniforms to the new pipeline,
      // SamplerBindTest pins that); only a changed texture or a phase reset rebinds
      state.bindPipeline(pass, p2);
      state.bindSampler(pass, "Sampler0", texB, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      assertEquals(List.of("PIPELINE"), boundCalls);

      boundCalls.clear();
      state.reset();
      state.bindPipeline(pass, p2);
      state.bindSampler(pass, "Sampler0", texB, sampler);
      state.bindSampler(pass, "Sampler1", overlay, sampler);
      assertEquals(List.of("PIPELINE", "Sampler0", "Sampler1"), boundCalls);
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
