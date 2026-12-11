package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.SkinInfoMemo;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.item.component.ResolvableProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// P05 (SkinInfoMemo): records getOrDefault's resolved answers by profile identity. Hits are answered at the item-head call site
// (PlayerHeadProfileCaptureMixin's existing WrapOperation), not by a HEAD inject whose callback info would allocate per head.
@Mixin(PlayerSkinRenderCache.class)
abstract class PlayerSkinRenderCacheMemoMixin {
   // the resolved answer (orElse(null): null while loading, then vanilla falls back to the default skin)
   @ModifyExpressionValue(method = "getOrDefault", at = @At(value = "INVOKE", target = "Ljava/util/Optional;orElse(Ljava/lang/Object;)Ljava/lang/Object;"))
   private Object aeterna$memoStore(Object resolved, @Local(argsOnly = true) ResolvableProfile profile) {
      SkinInfoMemo.store(profile, (PlayerSkinRenderCache.RenderInfo)resolved);
      return resolved;
   }
}
