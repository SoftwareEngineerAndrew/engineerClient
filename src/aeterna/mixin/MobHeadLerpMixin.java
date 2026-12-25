package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.MobInterpolation;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// Mob Smoothness: the head-turn length of a rotate_head packet (vanilla's constant 3). Only the client-side lerp length changes;
// the packet is handled at the same moment with the same target.
@Mixin(ClientPacketListener.class)
abstract class MobHeadLerpMixin {
   @ModifyArg(
      method = "handleRotateMob",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;lerpHeadTo(FI)V"),
      index = 1
   )
   private int aeterna$headSteps(int steps, @Local Entity entity) {
      return MobInterpolation.headSteps(entity, steps);
   }
}
