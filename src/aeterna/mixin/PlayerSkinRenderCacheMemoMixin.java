package io.github.aeterna.mixin;

import com.google.common.cache.LoadingCache;
import io.github.aeterna.SkinInfoMemo;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// P05 (SkinInfoMemo): every read of the skin-future cache (lookup @5, createLookup @5; createLookup's other getUnchecked is the
// default-skin cache and passes straight through) answered by profile identity. Allocation-free Redirect, every caller covered.
@Mixin(PlayerSkinRenderCache.class)
abstract class PlayerSkinRenderCacheMemoMixin {
   @Shadow @Final private LoadingCache<?, ?> renderInfoCache;

   @SuppressWarnings("rawtypes")
   @Redirect(method = {"lookup", "createLookup"}, at = @At(value = "INVOKE", target = "Lcom/google/common/cache/LoadingCache;getUnchecked(Ljava/lang/Object;)Ljava/lang/Object;", remap = false))
   private Object aeterna$memo(LoadingCache cache, Object key) {
      return cache == this.renderInfoCache ? SkinInfoMemo.getUnchecked(cache, key) : cache.getUnchecked(key);
   }
}
