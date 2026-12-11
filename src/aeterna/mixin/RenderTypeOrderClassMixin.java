package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TranslucentOrderStats;
import java.util.Map;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

// P01 step 1: TranslucentOrderStats' per-render-type class, re-derived when any texture's measured alpha changes
@Mixin(RenderType.class)
abstract class RenderTypeOrderClassMixin implements TranslucentOrderStats.Holder {
   @Shadow @Final private RenderSetup state;

   @Unique
   private int aeterna$orderClassEpoch;

   @Unique
   private int aeterna$orderClass;

   @Override
   public int aeterna$orderClassEpoch() {
      return this.aeterna$orderClassEpoch;
   }

   @Override
   public int aeterna$orderClass() {
      return this.aeterna$orderClass;
   }

   @Override
   public void aeterna$setOrderClass(int epoch, int cls) {
      this.aeterna$orderClassEpoch = epoch;
      this.aeterna$orderClass = cls;
   }

   @Override
   public Map<String, ?> aeterna$textureBindings() {
      return ((RenderSetupAccessor)(Object)this.state).aeterna$textures();
   }
}
