package io.github.aeterna.mixin;

import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullRenderStateHolder;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SkullBlockRenderState.class)
abstract class SkullBlockStateMixin implements SkullRenderStateHolder {
   @Unique
   private @Nullable SkullBlockResident aeterna$skullResident;

   @Override
   public @Nullable SkullBlockResident aeterna$skullResident() {
      return this.aeterna$skullResident;
   }

   @Override
   public void aeterna$setSkullResident(@Nullable SkullBlockResident resident) {
      this.aeterna$skullResident = resident;
   }
}
