package io.github.aeterna.mixin;

import io.github.aeterna.HintHolder;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.residency.SkullBlockResident;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Submit.class)
abstract class ModelSubmitMixin implements HintHolder {
   @Unique
   private VertexReplay.@Nullable Hint aeterna$hint;

   @Unique
   private @Nullable Object aeterna$costSlot;

   @Unique
   private @Nullable SkullBlockResident aeterna$skull;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$takeHint(CallbackInfo ci) {
      this.aeterna$hint = VertexReplay.pending;
      this.aeterna$costSlot = io.github.aeterna.ReplayRoute.owner;
      this.aeterna$skull = VertexReplay.pendingSkull;
   }

   @Override
   public VertexReplay.@Nullable Hint aeterna$hint() {
      return this.aeterna$hint;
   }

   @Override
   public @Nullable SkullBlockResident aeterna$skull() {
      return this.aeterna$skull;
   }

   @Override
   public @Nullable Object aeterna$costSlot() {
      return this.aeterna$costSlot;
   }
}
