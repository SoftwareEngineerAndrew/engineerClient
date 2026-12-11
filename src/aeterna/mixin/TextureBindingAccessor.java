package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TranslucentOrderStats;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

// P01 step 1: reads RenderSetup$TextureBinding's record fields (package-private record, same pattern as EquipmentLayerKeyAccessor)
@Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
abstract class TextureBindingAccessor implements TranslucentOrderStats.BindingAccess {
   @Shadow @Final private Identifier location;
   @Shadow @Final private Supplier<?> sampler;

   @Override
   public Identifier aeterna$location() {
      return this.location;
   }

   @Override
   public Object aeterna$sampler() {
      return this.sampler;
   }
}
