package io.github.aeterna.mixin;

import io.github.aeterna.HeadProfiles;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.world.item.component.ResolvableProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// HeadProfiles' capture: the profile vanilla's head renderer hands the skin cache, after every hook on extractArgument's
// ItemStack.get. Required (like ItemRootCaptureMixin): without it no Aeterna item cache can tell a loaded skin from the default.
// 26.3 javap: extractArgument(ItemStack) reads PROFILE into a local, then getOrDefault(local) is its only cache call. A Redirect
// (no installed mod hooks this call; PlayerHeadMixin wraps the ItemStack.get before it): no per-head Operation allocation.
@Mixin(PlayerHeadSpecialRenderer.class)
abstract class PlayerHeadProfileCaptureMixin {
   @Redirect(
      method = "extractArgument(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/PlayerSkinRenderCache;getOrDefault(Lnet/minecraft/world/item/component/ResolvableProfile;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;"
      )
   )
   private PlayerSkinRenderCache.RenderInfo aeterna$captureHeadProfile(PlayerSkinRenderCache cache, ResolvableProfile profile) {
      HeadProfiles.onExtract(cache, profile);
      return cache.getOrDefault(profile);
   }
}
