package com.adm.mixin.mixins;

import com.engineerclient.render.Visibility;
import com.adm.features.impl.dungeon.Highlight;
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers;
import com.engineerclient.misc.Zpew;
import com.adm.features.impl.render.PlayerSize;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity> {

    @ModifyReturnValue(method = "shouldRender", at = @At("RETURN"))
    private boolean onRender(boolean shown, T entity, Frustum culler, double camX, double camY, double camZ, float partialTicks) {
        // legit Zpew: own model drawn at camera, never culled from old pos
        if (entity == Minecraft.getInstance().player && Zpew.cameraPos() != null) return true;
        if (!shown) return false;

        return !com.engineerclient.culling.EntityVisibilityBridge.shouldHideForRenderer(entity);
    }

    // Player Size: both nameTagAttachment reads (score line, name line) get the raised position. The state is never written, so a
    // reused state can't compound the raise frame after frame, and a replayed entity (SubmitReplay re-runs submitNameDisplay) gets it too.
    @ModifyExpressionValue(
            method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;nameTagAttachment:Lnet/minecraft/world/phys/Vec3;", opcode = Opcodes.GETFIELD)
    )
    private Vec3 ec$playerSizeNameTag(Vec3 attachment, @Local(argsOnly = true) EntityRenderState state) {
        return state instanceof AvatarRenderState avatar ? PlayerSize.nameTag(avatar, attachment) : attachment;
    }

    @ModifyReturnValue(method = "getNameTag", at = @At("RETURN"))
    private Component ec$compactDamage(Component name, T entity) {
        return com.engineerclient.misc.HighlightLook.tagName(entity, Visibility.damageName(entity, name));
    }

    @Unique
    private static boolean shouldHideDeadEntity(Entity entity) {
        return Visibility.INSTANCE.hidesDeathAnimation() && entity instanceof LivingEntity living && living.isDeadOrDying();
    }

    @Unique
    private static boolean shouldHideDyingArmorStand(Entity entity) {
        if (!Visibility.INSTANCE.hidesDyingArmorStands() || !(entity instanceof ArmorStand armorStand)) return false;
        return armorStand.level().getEntity(armorStand.getId() - 1) instanceof LivingEntity living && living.isDeadOrDying();
    }
}

