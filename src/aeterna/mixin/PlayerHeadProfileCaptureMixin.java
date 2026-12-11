package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.HeadProfiles;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.world.item.component.ResolvableProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// HeadProfiles' capture: the profile vanilla's head renderer hands the skin cache, after every hook on extractArgument's
// ItemStack.get. Required (like ItemRootCaptureMixin): without it no Aeterna item cache can tell a loaded skin from the default.
// 26.3 javap: extractArgument(ItemStack) reads PROFILE into a local, then getOrDefault(local) is its only cache call.
@Mixin(PlayerHeadSpecialRenderer.class)
abstract class PlayerHeadProfileCaptureMixin {
   @WrapOperation(
      method = "extractArgument(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/PlayerSkinRenderCache;getOrDefault(Lnet/minecraft/world/item/component/ResolvableProfile;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;"
      )
   )
   private PlayerSkinRenderCache.RenderInfo aeterna$captureHeadProfile(
      PlayerSkinRenderCache cache, ResolvableProfile profile, Operation<PlayerSkinRenderCache.RenderInfo> original
   ) {
      HeadProfiles.onExtract(cache, profile);
      // P05: a memoized resolved skin is exactly what getOrDefault would return (SkinInfoMemo keeps vanilla's expiry)
      PlayerSkinRenderCache.RenderInfo memo = io.github.aeterna.SkinInfoMemo.get(profile);
      return memo != null ? memo : original.call(cache, profile);
   }
}
