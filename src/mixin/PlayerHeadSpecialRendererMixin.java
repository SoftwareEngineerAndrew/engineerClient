package adm.mixin;

import adm.features.screens.HypixelItems;
import adm.features.screens.HypixelPack;
import adm.features.screens.SkullCache;
import com.engineerclient.render.PackDisabler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.core.component.DataComponentType;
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

    @WrapOperation(
        method = "extractArgument(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;get(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;"
        )
    )
    private Object adm$fallbackSkullProfile(ItemStack stack, DataComponentType<?> type, Operation<Object> original) {
        Object value = original.call(stack, type);
        if (type == DataComponents.PROFILE
            && value == null
            && HypixelPack.fallsBackToVanilla()
            && !stack.isEmpty()
            && !stack.is(Items.PLAYER_HEAD)) {
            return HypixelItems.resolveSkullProfile(stack);
        }
        return value;
    }

    @Inject(
        method = "extractArgument(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache$RenderInfo;",
        at = @At("RETURN"),
        cancellable = true
    )
    private void adm$cacheSkullInfo(ItemStack stack, CallbackInfoReturnable<PlayerSkinRenderCache.RenderInfo> cir) {
        ResolvableProfile profile = stack.get(DataComponents.PROFILE);
        if (profile == null && HypixelPack.fallsBackToVanilla() && !stack.isEmpty() && !stack.is(Items.PLAYER_HEAD)) {
            profile = HypixelItems.resolveSkullProfile(stack);
        }
        profile = PackDisabler.profile(stack, profile);
        if (profile == null) return;
        String itemKey = SkullCache.itemCacheKey(stack);
        if (SkullCache.isPendingCustom(this.playerSkinRenderCache, profile)) {
            PlayerSkinRenderCache.RenderInfo prev = SkullCache.getLastItemInfo(itemKey);
            cir.setReturnValue(prev != null ? prev : SkullCache.pendingSentinel(this.playerSkinRenderCache));
            return;
        }
        PlayerSkinRenderCache.RenderInfo info = cir.getReturnValue();
        if (info != null && itemKey != null) {
            SkullCache.setLastItemInfo(itemKey, info);
        }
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
