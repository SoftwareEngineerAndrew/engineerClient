package com.engineerclient.mixin;

import com.adm.features.impl.skyblock.PetDisplay;
import com.engineerclient.terminals.Terminals;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Hide Numbers part 2: numbers terminal's 1-10 are stack sizes; ADM Normal render type leaves clicked slots to vanilla ->
// drop their count decoration (panes have no durability/cooldown). Slot captured at method entry (redirect lacks it); single-thread, never stale.
@Mixin(AbstractContainerScreen.class)
public class TerminalNumberMixin {

    @Unique
    private static Slot ec$slot;

    @Inject(method = "extractSlot", at = @At("HEAD"))
    private void ec$rememberSlot(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        ec$slot = slot;
    }

    @Redirect(
        method = "extractSlot",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;itemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"
        )
    )
    private void ec$hideTerminalCount(GuiGraphicsExtractor graphics, Font font, ItemStack itemStack, int x, int y, String countText) {
        try {
            Slot slot = ec$slot;
            if (slot != null && Terminals.hidesTerminalNumber(slot)) return;
        } catch (Throwable t) {
            // never lose inventory counts over this
        }
        String text = countText;
        try {
            text = PetDisplay.countText(itemStack, countText);
        } catch (Throwable ignored) {
        }
        graphics.itemDecorations(font, itemStack, x, y, text);
    }
}
