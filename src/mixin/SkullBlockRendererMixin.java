package adm.mixin;

import adm.features.screens.SkullCache;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.object.skull.SkullModelBase;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SkullBlockRenderer.class)
public class SkullBlockRendererMixin {
    @Shadow @Final private PlayerSkinRenderCache playerSkinRenderCache;
    @org.spongepowered.asm.mixin.Unique private boolean adm$pending;

    @Inject(method = "resolveSkullRenderType", at = @At("HEAD"), cancellable = true)
    private void adm$holdOrSkipPendingWorldSkull(SkullBlock.Type type, SkullBlockEntity entity, CallbackInfoReturnable<RenderType> cir) {
        this.adm$pending = false;
        if (type == SkullBlock.Types.PLAYER && entity != null) {
            ResolvableProfile profile = entity.getOwnerProfile();
            if (SkullCache.isPendingCustom(this.playerSkinRenderCache, profile)) {
                this.adm$pending = true;
                cir.setReturnValue(SkullCache.getLastBlockSkull(entity.getBlockPos().asLong()));
            }
        }
    }

    @Inject(method = "resolveSkullRenderType", at = @At("RETURN"))
    private void adm$recordResolvedWorldSkull(SkullBlock.Type type, SkullBlockEntity entity, CallbackInfoReturnable<RenderType> cir) {
        if (!this.adm$pending && type == SkullBlock.Types.PLAYER && entity != null) {
            RenderType rt = cir.getReturnValue();
            if (rt != null) {
                SkullCache.setLastBlockSkull(entity.getBlockPos().asLong(), rt);
            }
        }
    }

    @Inject(method = "submitSkull", at = @At("HEAD"), cancellable = true)
    private static void adm$cancelNullRenderType(
        float anim,
        PoseStack pose,
        SubmitNodeCollector collector,
        int light,
        SkullModelBase model,
        RenderType renderType,
        int outline,
        ModelFeatureRenderer.CrumblingOverlay crumbling,
        CallbackInfo ci
    ) {
        if (renderType == null) ci.cancel();
    }
}
