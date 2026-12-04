package io.github.aeterna.mixin;

import io.github.aeterna.FastHashHolder;
import net.minecraft.client.model.object.skull.SkullModelBase.State;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(State.class)
abstract class SkullStateHashMixin implements FastHashHolder {
   @Shadow
   public float animationPos;

   @Shadow
   public float yRot;

   @Shadow
   public float xRot;

   @Override
   public int aeterna$idHash() {
      int h = this.animationPos == 0.0F ? 0 : Float.floatToRawIntBits(this.animationPos);
      h = 31 * h + (this.yRot == 0.0F ? 0 : Float.floatToRawIntBits(this.yRot));
      return 31 * h + (this.xRot == 0.0F ? 0 : Float.floatToRawIntBits(this.xRot));
   }
}
