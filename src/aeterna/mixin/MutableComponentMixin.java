package io.github.aeterna.mixin;

import io.github.aeterna.LayoutHolder;
import io.github.aeterna.TextLayoutCache;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(MutableComponent.class)
abstract class MutableComponentMixin implements LayoutHolder {
   @Unique
   private Object aeterna$layoutSlot;

   // set once a cached name-tag width covers this component (TextLayoutCache.storeWidth walks the measured tree)
   @Unique
   private boolean aeterna$observed;

   @Override
   public Object aeterna$layoutSlot() {
      return this.aeterna$layoutSlot;
   }

   @Override
   public void aeterna$setLayoutSlot(Object slot) {
      this.aeterna$layoutSlot = slot;
   }

   @Override
   public void aeterna$markObserved() {
      this.aeterna$observed = true;
   }

   // The two in-place mutators (26.3: every withStyle / withColor / withoutShadow overload calls setStyle, append(String) calls
   // append(Component)). An edit of an observed component invalidates the cached widths (replay audit B4); construction-time
   // edits of unobserved components cost one field read. Argument pass-through: no CallbackInfo allocation on this hot path.
   @ModifyVariable(method = "setStyle", at = @At("HEAD"), argsOnly = true, require = 1)
   private Style aeterna$styleEdited(Style style) {
      if (this.aeterna$observed) {
         TextLayoutCache.observedComponentMutated();
      }
      return style;
   }

   @ModifyVariable(method = "append(Lnet/minecraft/network/chat/Component;)Lnet/minecraft/network/chat/MutableComponent;", at = @At("HEAD"), argsOnly = true, require = 1)
   private Component aeterna$appended(Component sibling) {
      if (this.aeterna$observed) {
         TextLayoutCache.observedComponentMutated();
      }
      return sibling;
   }
}
