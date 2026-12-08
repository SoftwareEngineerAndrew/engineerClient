package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.Aeterna;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Skips CPU translucent quad sorting on text RenderTypes (text_polygon_offset, text_grayscale_polygon_offset,
// text_grayscale_see_through). Gated off in AeternaMixinPlugin when ImmediatelyFast is installed.
@Mixin(RenderTypes.class)
abstract class RenderTypesTextSortMixin {
   @WrapOperation(
      method = {"lambda$static$30", "lambda$static$31", "lambda$static$33"},
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/rendertype/RenderSetup$RenderSetupBuilder;sortOnUpload()Lnet/minecraft/client/renderer/rendertype/RenderSetup$RenderSetupBuilder;"
      ),
      require = 0
   )
   private static RenderSetup.RenderSetupBuilder aeterna$skipTextSortOnUpload(
      RenderSetup.RenderSetupBuilder builder, Operation<RenderSetup.RenderSetupBuilder> original
   ) {
      return Aeterna.enabled ? builder : original.call(builder);
   }
}
