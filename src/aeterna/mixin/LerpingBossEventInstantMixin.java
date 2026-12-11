package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

// L13 (opt-in, default off): vanilla getProgress eases from the last shown value to targetPercent over 100 ms of wall time
// (javap 26.3: Util.getMillis - setTime, / 100f, clamp, lerp). Instant Boss Bar shows the server's value on the frame it arrives.
@Mixin(LerpingBossEvent.class)
abstract class LerpingBossEventInstantMixin {
   @Shadow public float targetPercent;

   @ModifyReturnValue(method = "getProgress", at = @At("RETURN"))
   private float aeterna$instant(float eased) {
      if (io.github.aeterna.latency.InstantBossBar.enabled && eased != this.targetPercent) {
         io.github.aeterna.latency.InstantBossBar.framesSooner++;
         return this.targetPercent;
      }
      return eased;
   }
}
