package adm.mixin;

import adm.features.screens.HypixelItems;
import adm.features.screens.HypixelPack;
import adm.features.screens.SkullCache;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerHeadSpecialRenderer.class)
public class PlayerHeadSpecialRendererMixin {
    @Shadow @Final private PlayerSkinRenderCache playerSkinRenderCache;

    @Inject(
        method = "extractArgument(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void adm$extractSkull(ItemStack stack, CallbackInfoReturnable<PlayerSkinRenderCache.RenderInfo> cir) {
        ResolvableProfile profile = stack.get(DataComponents.PROFILE);
        if (profile == null
            && HypixelPack.fallsBackToVanilla()
            && !stack.isEmpty()
            && !stack.is(Items.PLAYER_HEAD)) {
            profile = HypixelItems.resolveSkullProfile(stack);
        }
        if (profile == null) {
            cir.setReturnValue(null);
            return;
        }
        String itemKey = SkullCache.itemCacheKey(stack);
        if (SkullCache.isPendingCustom(this.playerSkinRenderCache, profile)) {
            PlayerSkinRenderCache.RenderInfo prev = SkullCache.getLastItemInfo(itemKey);
            cir.setReturnValue(prev != null ? prev : SkullCache.pendingSentinel(this.playerSkinRenderCache));
            return;
        }
        PlayerSkinRenderCache.RenderInfo info = this.playerSkinRenderCache.getOrDefault(profile);
        if (info != null && itemKey != null) {
            SkullCache.setLastItemInfo(itemKey, info);
        }
        cir.setReturnValue(info);
    }

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void adm$hidePendingSteve(
        PlayerSkinRenderCache.RenderInfo info,
        PoseStack pose,
        SubmitNodeCollector collector,
        int light,
        int overlay,
        boolean hasFoil,
        int outlineColor,
        CallbackInfo ci
    ) {
        if (SkullCache.isPendingSentinel(info)) ci.cancel();
    }
}
