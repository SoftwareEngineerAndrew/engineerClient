package adm.mixin;

import adm.features.clutter.Clutter;
import adm.features.screens.AdmEntityState;
import adm.features.screens.SkullCache;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.SkullBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntityRenderer.class)
public class HurtFlashMixin {

    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
        at = @At("TAIL")
    )
    private void adm$onExtractLivingState(LivingEntity entity, LivingEntityRenderState state, float partialTick, CallbackInfo ci) {
        if (Clutter.hidesHurtFlash()) state.hasRedOverlay = false;
        int id = entity.getId();
        ((AdmEntityState) state).adm$setEntityId(id);
        if (state.wornHeadType != SkullBlock.Types.PLAYER && state.headItem.isEmpty()) {
            SkullCache.clearLastWornSkull(id);
        }
    }
}
