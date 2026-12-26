package com.engineerclient.mixin;

import adm.ec.features.player.PlayerSize;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
public abstract class PlayerSizeMixin {
    @Inject(method = "scale(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V", at = @At("TAIL"))
    private void ec$playerSize(AvatarRenderState state, PoseStack poseStack, CallbackInfo ci) {
        if (!PlayerSize.INSTANCE.getEnabled()) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = level.getEntity(state.id);
        if (!(entity instanceof Player player)) return;
        PlayerSize.ScaleVec s = PlayerSize.INSTANCE.scaleFor(player.getUUID(), player.getName().getString());
        if (s.getX() != 1f || s.getY() != 1f || s.getZ() != 1f) {
            poseStack.scale(s.getX(), s.getY(), s.getZ());
        }
    }
}
