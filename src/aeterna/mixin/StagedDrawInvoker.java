package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// Project J: one detached, permanently empty Draw. RetainedModelEngine returns it to executeGroup's getExecuteInfo when it drew a
// slot's vanilla vertex ranges itself (interleaved with instanced runs): getExecuteInfo(empty) = null = vanilla draws nothing more.
@Mixin(StagedVertexBuffer.Draw.class)
public interface StagedDrawInvoker {
   @Invoker("<init>")
   static StagedVertexBuffer.Draw aeterna$create(VertexFormat format, PrimitiveTopology topology, @Nullable VertexSorting quadSorting) {
      throw new AssertionError();
   }
}
