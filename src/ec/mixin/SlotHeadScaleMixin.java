package com.engineerclient.mixin;

import com.engineerclient.skyblock.ItemTweaks;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3x2fStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Around the delegate call: the caller's stack/x/y are the call's. Injects, not a wrapped call: a wrap boxed its six arguments per
// item drawn (hotbar live slots draw every frame).
@Mixin(GuiGraphicsExtractor.class)
public class SlotHeadScaleMixin {
    private static final String ITEM = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;III)V";
    private static final String DELEGATE = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V";

    @Shadow @Final private Matrix3x2fStack pose;
    @Unique private boolean ec$headScaled;

    @Inject(method = ITEM, at = @At(value = "INVOKE", target = DELEGATE))
    private void ec$headScale(LivingEntity owner, ItemStack stack, int x, int y, int seed, CallbackInfo ci) {
        ec$headScaled = ItemTweaks.smallHead(stack);
        if (!ec$headScaled) return;
        // 14px not 16, centred in slot
        pose.pushMatrix();
        pose.translate(x * 0.125f + 1f, y * 0.125f + 1f);
        pose.scale(0.875f);
    }

    @Inject(method = ITEM, at = @At(value = "INVOKE", target = DELEGATE, shift = At.Shift.AFTER))
    private void ec$headScaleEnd(LivingEntity owner, ItemStack stack, int x, int y, int seed, CallbackInfo ci) {
        if (!ec$headScaled) return;
        ec$headScaled = false;
        pose.popMatrix();
    }
}
