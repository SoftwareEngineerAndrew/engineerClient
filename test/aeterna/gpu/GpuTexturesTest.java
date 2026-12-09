package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.oit.OitStage;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GpuTexturesTest {
   @Test
   void bindsOnlyWhatThisFramesPrepareResolved() {
      FakeType type = new FakeType();
      GpuPassState state = new GpuPassState();
      GpuTextures.newFrame();
      long missed = GpuTextures.missed;

      assertFalse(state.bindTextures(null, type, type));
      assertEquals(missed + 1, GpuTextures.missed);
      assertEquals(0, type.lookups);

      GpuTextures.resolve(type);
      GpuTextures.resolve(type);
      assertEquals(1, type.lookups);
      assertTrue(state.bindTextures(null, type, type));

      GpuTextures.newFrame();
      state.reset();
      assertFalse(state.bindTextures(null, type, type));
      assertEquals(1, type.lookups);
   }

   private static final class FakeType implements RenderTypePrepareAccess {
      long resolved = -1L;
      int lookups;

      @Override
      public void aeterna$resolveTextures(long frame) {
         if (frame != this.resolved) {
            this.lookups++;
            this.resolved = frame;
         }
      }

      @Override
      public boolean aeterna$bindTextures(RenderPass pass, long frame) {
         return frame == this.resolved;
      }

      @Override
      public String aeterna$name() {
         return "fake";
      }

      @Override
      public boolean aeterna$hasOit() {
         return false;
      }

      @Override
      public boolean aeterna$usesDefaultDynamicTransform() {
         return true;
      }

      @Override
      public java.util.function.Consumer<Matrix4f> aeterna$layeringModifier() {
         return null;
      }

      @Override
      public RenderPipeline aeterna$resolvePipeline(OitStage oitStage) {
         return null;
      }

      @Override
      public GpuBufferSlice aeterna$writeDynamicTransforms(Matrix4f modelView) {
         return null;
      }
   }
}
