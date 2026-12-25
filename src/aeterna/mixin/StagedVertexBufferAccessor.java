package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Project J: the draw slot a model submit's buffer belongs to (= the slot vanilla's getVertexBuilder just selected).
@Mixin(StagedVertexBuffer.class)
public interface StagedVertexBufferAccessor {
   @Accessor("lastBuildingDraw")
   StagedVertexBuffer.@Nullable Draw aeterna$lastBuildingDraw();

   @Accessor("lastVertexBuilder")
   @Nullable BufferBuilder aeterna$lastVertexBuilder();
}
