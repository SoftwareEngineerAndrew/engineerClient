package com.adm.mixin.mixins;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.adm.features.impl.render.PlayerSize;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Player Size. @ModifyVariable at HEAD (returning the argument unchanged), not @Inject: no CallbackInfo per player per frame.
@Mixin(AvatarRenderer.class)
public class AvatarRendererMixin {

    // runs before vanilla's own 0.9375 scale, as the old HEAD inject did
    @ModifyVariable(
            method = "scale(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("HEAD"),
            argsOnly = true
    )
    private PoseStack ec$playerSizeScale(PoseStack poseStack, @Local(argsOnly = true) AvatarRenderState state) {
        PlayerSize.scale(state, poseStack);
        return poseStack;
    }

    // every frame, also for a reused state (RenderStateCache re-runs extract in place): copies the player's resolved size
    @ModifyVariable(
            method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("HEAD"),
            argsOnly = true
    )
    private AvatarRenderState ec$playerSizeExtract(AvatarRenderState state, @Local(argsOnly = true) Avatar entity) {
        PlayerSize.extract(entity, state);
        return state;
    }
}
