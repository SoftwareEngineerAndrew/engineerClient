package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.TextLayoutCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SubmitNodeCollection.class)
abstract class SubmitNodeCollectionMixin {
   @WrapOperation(
      method = "submitNameTag",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Font;width(Lnet/minecraft/network/chat/FormattedText;)I")
   )
   private int aeterna$keepWidth(Font font, FormattedText text, Operation<Integer> original) {
      if (text instanceof Component name) {
         int cached = TextLayoutCache.cachedWidth(name);
         if (cached >= 0) {
            return cached;
         }

         int width = original.call(font, text);
         TextLayoutCache.storeWidth(name, width);
         return width;
      }

      return original.call(font, text);
   }
}
