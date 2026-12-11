package io.github.aeterna.mixin;

import io.github.aeterna.NameInputEpochs;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P11 (NameInputEpochs): setDirty is the funnel of every attribute value change (base value, modifiers, replaceFrom)
@Mixin(AttributeInstance.class)
abstract class AttributeDirtyEpochMixin {
   @Inject(method = "setDirty", at = @At("HEAD"))
   private void aeterna$changed(CallbackInfo ci) {
      NameInputEpochs.attributeChanged();
   }
}
