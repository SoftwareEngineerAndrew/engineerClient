package io.github.aeterna.mixin;

import io.github.aeterna.gui.RetainedHudCache;
import java.util.function.Supplier;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

// retainedHud: expand only GUI ring buffers (3 -> 12 slots for 5 layers + main x 2 in-flight) instead of all world/staging rings
@Mixin(MappableRingBuffer.class)
abstract class MappableRingBufferHudMixin {
   @Unique
   private boolean aeterna$isGuiRing;

   @Unique
   private static boolean aeterna$checkGuiRing(Supplier<String> nameSupplier) {
      if (nameSupplier == null) {
         return false;
      }
      String name = nameSupplier.get();
      if (name == null) {
         return false;
      }
      return name.contains("GUI") || name.contains("Gui") || name.contains("DynamicTransforms") || name.contains("Projection");
   }

   @ModifyConstant(method = "<init>", constant = @Constant(intValue = 3))
   private int aeterna$expandGuiRingInit(int original, Supplier<String> nameSupplier, int usage, int size) {
      boolean gui = aeterna$checkGuiRing(nameSupplier);
      this.aeterna$isGuiRing = gui;
      return gui ? RetainedHudCache.RING_BUFFER_SLOTS : original;
   }

   @ModifyConstant(method = {"rotate", "close"}, constant = @Constant(intValue = 3))
   private int aeterna$expandGuiRingOps(int original) {
      return this.aeterna$isGuiRing ? RetainedHudCache.RING_BUFFER_SLOTS : original;
   }
}
