package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import com.engineerclient.render.VisHide;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Hide Lightning: the bolt stays in the level (VisHide) and plays its own thunder; its sky flash is the remaining picture of it.
@Mixin(LightningBolt.class)
abstract class LightningFlashMixin {
   @WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;setSkyFlashTime(I)V"))
   private boolean ec$hiddenBoltNoFlash(Level level, int ticks) {
      return !VisHide.hidden((LightningBolt)(Object)this, Visibility.entityHideMask());
   }
}
