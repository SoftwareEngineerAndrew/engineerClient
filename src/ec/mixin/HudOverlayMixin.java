package com.engineerclient.mixin;

import adm.ec.features.player.ItemAbilityCooldown;
import adm.ec.features.player.PlayerDisplay;
import com.engineerclient.render.Visibility;
import com.engineerclient.skyblock.ItemTweaks;
import net.minecraft.world.item.ItemStack;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.contextualbar.ContextualBar;
import net.minecraft.client.gui.contextualbar.ExperienceBar;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public class HudOverlayMixin {
    @WrapWithCondition(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
    private boolean ec$effects(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta) {
        return Visibility.drawsEffectHud();
    }

    @WrapWithCondition(method = "extractCameraOverlays", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractVignette(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V"))
    private boolean ec$vignette(Hud self, GuiGraphicsExtractor graphics, Entity camera) {
        return Visibility.drawsVignette();
    }

    // vanilla requests 0.3 (lines) bg first, then 0.4 (title)
    @ModifyExpressionValue(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getBackgroundColor(F)I", ordinal = 0))
    private int ec$sidebarBody(int color) {
        return Visibility.sidebarBack(color, false);
    }

    @ModifyExpressionValue(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getBackgroundColor(F)I", ordinal = 1))
    private int ec$sidebarTitle(int color) {
        return Visibility.sidebarBack(color, true);
    }

    @ModifyArg(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V"), index = 5)
    private boolean ec$sidebarShadow(boolean shadow) {
        return Visibility.sidebarShadow(shadow);
    }

    @Inject(method = "extractItemHotbar", at = @At("HEAD"), cancellable = true)
    private void ec$hideHotbar(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
        if ((PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_HOTBAR) != 0) ci.cancel();
    }

    @Inject(method = "extractArmor", at = @At("HEAD"), cancellable = true)
    private static void ec$hideArmor(GuiGraphicsExtractor graphics, Player player, int yHeart, int rows, int rowHeight, int x, CallbackInfo ci) {
        if ((PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_ARMOR) != 0) ci.cancel();
    }

    @Inject(method = "extractHearts", at = @At("HEAD"), cancellable = true)
    private void ec$hideHearts(GuiGraphicsExtractor graphics, Player player, int x, int y, int height, int regen, float maxHealth, int health, int lastHealth, int absorption, boolean blinking, CallbackInfo ci) {
        if ((PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_HEARTS) != 0) ci.cancel();
    }

    @Inject(method = "extractFood", at = @At("HEAD"), cancellable = true)
    private void ec$hideFood(GuiGraphicsExtractor graphics, Player player, int y, int x, CallbackInfo ci) {
        if ((PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_FOOD) != 0) ci.cancel();
    }

    @WrapWithCondition(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractExperienceLevel(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V"))
    private boolean ec$hideXpLevel(GuiGraphicsExtractor graphics, Font font, int level) {
        return (PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_XP) == 0;
    }

    @WrapWithCondition(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
    private boolean ec$hideXpBarBg(ContextualBar bar, GuiGraphicsExtractor graphics, DeltaTracker delta) {
        return !(bar instanceof ExperienceBar && (PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_XP) != 0);
    }

    @WrapWithCondition(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
    private boolean ec$hideXpBarState(ContextualBar bar, GuiGraphicsExtractor graphics, DeltaTracker delta) {
        return !(bar instanceof ExperienceBar && (PlayerDisplay.vanillaHideMask() & PlayerDisplay.MASK_XP) != 0);
    }

    @ModifyVariable(method = "setOverlayMessage", at = @At("HEAD"), argsOnly = true)
    private Component ec$playerDisplayActionBar(Component message) {
        return PlayerDisplay.INSTANCE.filterOverlayMessage(message);
    }

    @Inject(method = "extractSlot", at = @At("TAIL"))
    private void ec$hotbarBowBadge(GuiGraphicsExtractor graphics, int x, int y, DeltaTracker delta, Player player, ItemStack stack, int seed, CallbackInfo ci) {
        ItemTweaks.drawHotbarBadge(graphics, stack, x, y);
        ItemAbilityCooldown.drawHotbarText(graphics, stack, x, y);
    }
}
