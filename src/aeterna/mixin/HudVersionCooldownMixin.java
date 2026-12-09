package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Cooldown start/end (cooldown packet, local expiry in tick): bumps HudVersions.cooldowns for the hotbar layer.
// 26.3 targets verified with javap: protected void onCooldownStarted(Identifier, int); protected void onCooldownEnded(Identifier).
@Mixin(ItemCooldowns.class)
abstract class HudVersionCooldownMixin {
   @Inject(method = "onCooldownStarted(Lnet/minecraft/resources/Identifier;I)V", at = @At("HEAD"))
   private void aeterna$cooldownStarted(Identifier group, int duration, CallbackInfo ci) {
      HudVersions.bumpCooldowns();
   }

   @Inject(method = "onCooldownEnded(Lnet/minecraft/resources/Identifier;)V", at = @At("HEAD"))
   private void aeterna$cooldownEnded(Identifier group, CallbackInfo ci) {
      HudVersions.bumpCooldowns();
   }
}
