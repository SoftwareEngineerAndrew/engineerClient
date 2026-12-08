package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.TextLayoutCache; import net.minecraft.client.gui.Font; import net.minecraft.client.renderer.SubmitNodeCollection; import net.minecraft.network.chat.*; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;

@Mixin(SubmitNodeCollection.class)
abstract class SubmitNodeCollectionMixin {
   @WrapOperation(method = "submitNameTag", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Font;width(Lnet/minecraft/network/chat/FormattedText;)I"))
   private int aeterna$keepWidth(Font font, FormattedText text, Operation<Integer> orig) {
      if (!(text instanceof Component name)) return orig.call(font, text);
      int cached = TextLayoutCache.cachedWidth(name);
      if (cached >= 0) return cached;
      int w = orig.call(font, text);
      TextLayoutCache.storeWidth(name, w);
      return w;
   }
}
