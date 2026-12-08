package io.github.aeterna.mixin;
import io.github.aeterna.LayoutHolder; import net.minecraft.network.chat.MutableComponent; import org.spongepowered.asm.mixin.*;

@Mixin(MutableComponent.class)
abstract class MutableComponentMixin implements LayoutHolder {
   @Unique private Object aeterna$layoutSlot;
   @Override public Object aeterna$layoutSlot() { return this.aeterna$layoutSlot; }
   @Override public void aeterna$setLayoutSlot(Object s) { this.aeterna$layoutSlot = s; }
}
