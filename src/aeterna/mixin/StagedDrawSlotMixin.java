package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import io.github.aeterna.gpu.ModelSlotHolder;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

// Project J: RetainedModelEngine's instanced records ride on vanilla's draw slot (fields only, no injection).
@Mixin(StagedVertexBuffer.Draw.class)
abstract class StagedDrawSlotMixin implements ModelSlotHolder {
   @Shadow
   @Final
   private @Nullable VertexSorting quadSorting;

   @Shadow
   private int vertexCount;
   @Unique
   private @Nullable Object aeterna$modelSlot;

   @Override
   public @Nullable Object aeterna$modelSlot() {
      return this.aeterna$modelSlot;
   }

   @Override
   public void aeterna$setModelSlot(@Nullable Object slot) {
      this.aeterna$modelSlot = slot;
   }

   @Override
   public @Nullable VertexSorting aeterna$quadSorting() {
      return this.quadSorting;
   }

   @Override
   public int aeterna$vertexCount() {
      return this.vertexCount;
   }
}
